package ru.seasonvar.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import kotlin.math.min

/**
 * Воспроизведение через собственный плеер сайта (Playerjs) во WebView.
 * Страница сезона открывается, всё кроме плеера убирается, плеер растягивается на весь экран,
 * а пульт управляет им через JS-API плеера. Панель с прогрессом — своя, нативная.
 */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_ITEM = "item"
        const val EXTRA_TRANSLATION = "translation"
        const val EXTRA_TRANSLATIONS = "translations"
        const val EXTRA_EPISODES = "episodes"
        const val EXTRA_INDEX = "index"
        const val EXTRA_RESUME = "resume"
        private const val KEY_VIDEO_MODE = "video_mode"

        /** Способы показать плеер. На разных ТВ-приставках видео выводится по-разному. */
        val VIDEO_MODES = arrayOf(
            "1. Совместимый (по умолчанию)",
            "2. Совместимый + аппаратный слой",
            "3. Наложение поверх страницы (старый)",
        )
    }

    private lateinit var web: WebView
    private lateinit var fullscreen: FrameLayout
    private lateinit var overlay: View
    private lateinit var overlayTitle: TextView
    private lateinit var stateView: TextView
    private lateinit var timeView: TextView
    private lateinit var bar: ProgressBar
    private lateinit var progress: ProgressBar
    private lateinit var cover: View

    private lateinit var item: Item
    private lateinit var translationId: String
    private var translations: List<Translation> = emptyList()
    private lateinit var episodes: List<Episode>
    private var index = 0
    private var resumeAt = 0.0
    private var videoMode = 0

    // Состояние плеера, обновляется опросом раз в секунду
    private var ready = false
    private var position = 0.0
    private var duration = 0.0
    private var playing = true
    private var pollCount = 0

    // Перемотка «прицелом»: копим смещение, пока жмут стрелки, и применяем после паузы
    private var seekTarget: Double? = null

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private val handler = Handler(Looper.getMainLooper())
    private val hideOverlay = Runnable { if (playing && seekTarget == null) overlay.visibility = View.GONE }
    private val revealPlayer = Runnable { onPlayerReady() }
    private val applySeek = Runnable { commitSeek() }
    private val poll = object : Runnable {
        override fun run() {
            pollState()
            handler.postDelayed(this, 1000)
        }
    }

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Http.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        item = intent.getSerializableExtra(EXTRA_ITEM) as Item
        translationId = intent.getStringExtra(EXTRA_TRANSLATION) ?: "0"
        translations = intent.getSerializableExtra(EXTRA_TRANSLATIONS) as? ArrayList<Translation> ?: emptyList()
        episodes = intent.getSerializableExtra(EXTRA_EPISODES) as? ArrayList<Episode> ?: arrayListOf()
        index = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (episodes.size - 1).coerceAtLeast(0))
        resumeAt = intent.getDoubleExtra(EXTRA_RESUME, 0.0)

        web = findViewById(R.id.web)
        fullscreen = findViewById(R.id.fullscreen)
        overlay = findViewById(R.id.overlay)
        overlayTitle = findViewById(R.id.overlayTitle)
        stateView = findViewById(R.id.state)
        timeView = findViewById(R.id.time)
        bar = findViewById(R.id.bar)
        progress = findViewById(R.id.progress)
        cover = findViewById(R.id.cover)
        videoMode = Prefs.get(this).getInt(KEY_VIDEO_MODE, 0).coerceIn(0, VIDEO_MODES.size - 1)

        setupWebView()
        web.loadUrl(Http.abs(item.url))
        handler.postDelayed(revealPlayer, 15000) // на случай, если сигнал готовности не придёт
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 1000)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        saveProgress()
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ WebView

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun setupWebView() {
        web.setBackgroundColor(android.graphics.Color.BLACK)
        if (videoMode == 1) web.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = Http.UA
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "SVTV")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                return !isSiteHost(request.url) // рекламные переходы с сайта блокируем
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (isSiteHost(Uri.parse(url))) view.evaluateJavascript(bootScript(), null)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { callback.onCustomViewHidden(); return }
                customView = view
                customCallback = callback
                fullscreen.addView(view, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullscreen.visibility = View.VISIBLE
            }

            override fun onHideCustomView() = exitCustomView()

            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
    }

    private fun isSiteHost(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return true
        val base = (Uri.parse(Http.base).host ?: "seasonvar.ru").lowercase().removePrefix("www.")
        return host == base || host.endsWith(".$base")
    }

    private fun exitCustomView() {
        val v = customView ?: return
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    private inner class Bridge {
        @JavascriptInterface
        fun ready() {
            handler.post { onPlayerReady() }
        }
    }

    private fun onPlayerReady() {
        handler.removeCallbacks(revealPlayer)
        if (ready) return
        ready = true
        progress.visibility = View.GONE
        cover.visibility = View.GONE
        if (resumeAt > 30) {
            // Продолжаем с места, где остановились (плееру нужно чуть времени, чтобы начать)
            val t = resumeAt
            handler.postDelayed({
                playerApi("'seek', $t")
                position = t
                showOverlay("Продолжаем с ${fmtTime(t)}")
            }, 1500)
        } else {
            showOverlay()
        }
    }

    /**
     * Скрывает всё, кроме плеера, выбирает нужный перевод и запускает серию через API Playerjs.
     */
    private fun bootScript(): String {
        val tr = js(translationId)
        val ep = js(episodes.getOrNull(index)?.id ?: "")
        val overlayMode = if (videoMode == 2) "true" else "false"
        // Пишем в стиле ES5: на ТВ часто стоит старый WebView
        return """
            (function(){
              if (window.__svtv) return; window.__svtv = 1;
              var TR = '$tr', EP = '$ep', OVERLAY = $overlayMode;
              try { window.open = function(){ return null; }; } catch(e) {}

              function imp(el, k, v){ el.style.setProperty(k, v, 'important'); }

              // Режим «совместимый»: убираем из вёрстки всё, кроме цепочки родителей плеера,
              // и растягиваем эту цепочку на весь экран. Без visibility, fixed и z-index.
              function isolate(){
                var el = document.getElementById('htmlPlayer');
                if (!el) return;
                var node = el;
                while (node && node !== document.documentElement) {
                  var p = node.parentElement;
                  if (!p) break;
                  var kids = p.children;
                  for (var i = 0; i < kids.length; i++) {
                    var c = kids[i];
                    if (c !== node && c.tagName !== 'SCRIPT' && c.tagName !== 'STYLE' && c.tagName !== 'LINK')
                      imp(c, 'display', 'none');
                  }
                  imp(node, 'margin', '0'); imp(node, 'padding', '0'); imp(node, 'border', '0');
                  imp(node, 'width', '100%'); imp(node, 'height', '100%');
                  imp(node, 'max-width', 'none'); imp(node, 'max-height', 'none');
                  imp(node, 'min-height', '0'); imp(node, 'float', 'none');
                  imp(node, 'transform', 'none');
                  node = p;
                }
                var h = document.documentElement, b = document.body;
                imp(h, 'height', '100%'); imp(h, 'overflow', 'hidden'); imp(h, 'background', '#000');
                imp(b, 'height', '100%'); imp(b, 'margin', '0'); imp(b, 'overflow', 'hidden'); imp(b, 'background', '#000');
                imp(el, 'display', 'block');
                window.scrollTo(0, 0);
              }

              function overlayCss(){
                var st = document.createElement('style');
                st.textContent = 'html,body{background:#000!important;overflow:hidden!important}' +
                  'body *{visibility:hidden!important}' +
                  '#htmlPlayer,#htmlPlayer *{visibility:visible!important}' +
                  '#htmlPlayer{position:fixed!important;left:0!important;top:0!important;' +
                  'width:100vw!important;height:100vh!important;z-index:2147483647!important;background:#000!important}';
                (document.head || document.documentElement).appendChild(st);
              }

              function layout(){ if (OVERLAY) return; isolate(); }
              if (OVERLAY) overlayCss();

              function activeTr(){
                var a = document.querySelector('[data-click=translate].act');
                return a ? a.getAttribute('data-translate') : null;
              }
              var stage = 0, n = 0;
              function tick(){
                n++;
                if (n > 60) { layout(); SVTV.ready(); return; }
                var p = window.player;
                if (!p || !p.api) { setTimeout(tick, 500); return; }
                layout();
                if (stage == 0) {
                  stage = 1;
                  var li = document.querySelector('[data-click=translate][data-translate="' + TR + '"]');
                  if (li && activeTr() !== TR) { li.click(); setTimeout(tick, 1500); return; }
                }
                if (stage == 1) {
                  stage = 2;
                  try { if (EP) window.player.api('play', 'id:' + EP); else window.player.api('play'); }
                  catch(e) { try { window.player.api('play'); } catch(e2) {} }
                  setTimeout(function(){ layout(); SVTV.ready(); }, 800);
                  // плеер иногда перестраивает разметку — поддерживаем раскладку
                  setInterval(layout, 3000);
                }
              }
              tick();
            })();
        """.trimIndent()
    }

    private fun js(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

    private fun playerApi(args: String) {
        web.evaluateJavascript("(function(){try{window.player.api($args);}catch(e){}})()", null)
    }

    // ------------------------------------------------------------------ состояние

    /** Раз в секунду спрашиваем у плеера время, длительность, серию и паузу. */
    private fun pollState() {
        if (!ready) return
        web.evaluateJavascript(
            "(function(){try{var p=window.player;return p.api('time')+'|'+p.api('duration')+'|'+" +
                "p.api('playlist_id')+'|'+p.api('playing');}catch(e){return '';}})()"
        ) { res ->
            val parts = res.trim('"').split('|')
            if (parts.size < 4) return@evaluateJavascript
            parts[0].toDoubleOrNull()?.let { if (seekTarget == null) position = it }
            parts[1].toDoubleOrNull()?.let { if (it > 0 && !it.isInfinite()) duration = it }
            val wasPlaying = playing
            playing = parts[3] == "true"
            // Плеер сам переключает серии по окончанию — следим, какая играет
            val i = episodes.indexOfFirst { it.id == parts[2] }
            if (i >= 0 && i != index) {
                index = i
                saveProgress()
                showOverlay()
            }
            if (wasPlaying && !playing) showOverlay()
            if (overlay.visibility == View.VISIBLE) updateOverlay()
            if (++pollCount % 10 == 0) saveProgress()
        }
    }

    private fun saveProgress() {
        val ep = episodes.getOrNull(index) ?: return
        // Почти досмотренную серию не продолжаем с конца
        val pos = if (duration > 0 && position > duration - 90) 0.0 else position
        Prefs.saveProgress(this, Prefs.Progress(item, translationId, ep.id, ep.title, pos))
    }

    // ------------------------------------------------------------------ пульт

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (first) when {
                    customView != null -> exitCustomView()
                    seekTarget != null -> cancelSeek()
                    else -> finish()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                if (first) {
                    if (seekTarget != null) {
                        commitSeek()
                    } else {
                        playerApi(if (playing) "'pause'" else "'play'")
                        playing = !playing
                        showOverlay()
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first) { playerApi("'play'"); playing = true; showOverlay() }; return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (first) { playerApi("'pause'"); playing = false; showOverlay() }; return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) seek(+1, event.repeatCount); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) seek(-1, event.repeatCount); return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                if (first) showMenu(); return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_INFO -> {
                if (first) showOverlay(); return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (first) playEpisode(index + 1); return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (first) playEpisode(index - 1); return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Перемотка: каждое нажатие сдвигает «прицел» на 10 сек, при удержании шаг растёт до 2 мин.
     * Сам переход происходит, когда кнопку отпустили на 0,8 сек (или сразу по OK).
     */
    private fun seek(dir: Int, repeat: Int) {
        if (!ready) return
        val step = min(120, 10 + repeat * 5) * dir
        val max = if (duration > 0) duration - 2 else Double.MAX_VALUE
        seekTarget = ((seekTarget ?: position) + step).coerceIn(0.0, max)
        handler.removeCallbacks(applySeek)
        handler.postDelayed(applySeek, 800)
        showOverlay()
    }

    private fun commitSeek() {
        handler.removeCallbacks(applySeek)
        val t = seekTarget ?: return
        seekTarget = null
        playerApi("'seek', $t")
        position = t
        showOverlay()
    }

    private fun cancelSeek() {
        handler.removeCallbacks(applySeek)
        seekTarget = null
        showOverlay()
    }

    // ------------------------------------------------------------------ меню плеера

    private fun showMenu() {
        val entries = ArrayList<Pair<String, () -> Unit>>()
        entries += "Серии (${index + 1} из ${episodes.size})" to { chooseEpisode() }
        if (translations.size > 1) {
            val name = translations.firstOrNull { it.id == translationId }?.name ?: translationId
            entries += "Перевод / субтитры: $name" to { chooseTranslation() }
        }
        entries += "Качество" to { chooseQuality() }
        entries += "Режим видео: ${VIDEO_MODES[videoMode].substringAfter(". ")}" to { chooseVideoMode() }
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setItems(entries.map { it.first }.toTypedArray()) { _, which -> entries[which].second() }
            .show()
    }

    private fun chooseEpisode() {
        if (episodes.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.episode_list)
            .setSingleChoiceItems(episodes.map { it.title }.toTypedArray(), index) { d, which ->
                d.dismiss()
                playEpisode(which)
            }
            .show()
    }

    private fun playEpisode(i: Int) {
        if (i !in episodes.indices) return
        index = i
        position = 0.0
        seekTarget = null
        playerApi("'play', 'id:${js(episodes[i].id)}'")
        playing = true
        saveProgress()
        showOverlay()
    }

    /** Смена перевода: грузим его список серий и перезапускаем плеер на той же серии и минуте. */
    private fun chooseTranslation() {
        val names = translations.map { it.name }.toTypedArray()
        val current = translations.indexOfFirst { it.id == translationId }
        AlertDialog.Builder(this)
            .setTitle("Перевод / субтитры")
            .setSingleChoiceItems(names, current) { d, which ->
                d.dismiss()
                val t = translations[which]
                if (t.id == translationId) return@setSingleChoiceItems
                val curEp = episodes.getOrNull(index)
                val curPos = position
                progress.visibility = View.VISIBLE
                Bg.run(this, { Parser.loadEpisodes(t) }, { list ->
                    progress.visibility = View.GONE
                    if (list.isEmpty()) {
                        Toast.makeText(this, "В этом переводе нет серий", Toast.LENGTH_SHORT).show()
                        return@run
                    }
                    val sameId = list.indexOfFirst { it.id == curEp?.id }
                    val newIndex = if (sameId >= 0) sameId else index.coerceAtMost(list.size - 1)
                    restart(t.id, ArrayList(list), newIndex, if (sameId >= 0) curPos else 0.0)
                }, {
                    progress.visibility = View.GONE
                    Toast.makeText(this, "Не удалось загрузить перевод", Toast.LENGTH_SHORT).show()
                })
            }
            .show()
    }

    /** Качество: показываем то, что отдаёт плеер сайта (часто вариант всего один). */
    private fun chooseQuality() {
        web.evaluateJavascript(
            "(function(){try{var p=window.player;return JSON.stringify({q:p.api('qualities'),c:p.api('quality')});}" +
                "catch(e){return '';}})()"
        ) { res ->
            val labels = ArrayList<String>()
            var cur = 0
            try {
                val o = org.json.JSONObject(org.json.JSONTokener(res).nextValue() as String)
                val q = o.opt("q")
                val arr = when (q) {
                    is JSONArray -> q
                    is String -> JSONArray(q)
                    else -> JSONArray()
                }
                for (i in 0 until arr.length()) labels += arr.optString(i).ifEmpty { "Вариант ${i + 1}" }
                cur = o.optString("c").toIntOrNull() ?: 0
            } catch (e: Exception) {
                // плеер не сообщил список качеств
            }
            if (labels.size <= 1) {
                Toast.makeText(this, "Для этой серии сайт отдаёт только одно качество", Toast.LENGTH_LONG).show()
                return@evaluateJavascript
            }
            AlertDialog.Builder(this)
                .setTitle("Качество")
                .setSingleChoiceItems(labels.toTypedArray(), cur.coerceIn(0, labels.size - 1)) { d, which ->
                    d.dismiss()
                    playerApi("'quality', $which")
                    showOverlay(labels[which])
                }
                .show()
        }
    }

    /** Если нет картинки — попробовать другой способ вывода видео. */
    private fun chooseVideoMode() {
        AlertDialog.Builder(this)
            .setTitle("Режим видео (если нет картинки)")
            .setSingleChoiceItems(VIDEO_MODES, videoMode) { d, which ->
                d.dismiss()
                if (which == videoMode) return@setSingleChoiceItems
                Prefs.get(this).edit().putInt(KEY_VIDEO_MODE, which).apply()
                restart(translationId, ArrayList(episodes), index, position)
            }
            .show()
    }

    /** Перезапуск плеера с другими параметрами (перевод, режим видео). */
    private fun restart(trId: String, eps: ArrayList<Episode>, i: Int, pos: Double) {
        translationId = trId
        episodes = eps
        index = i
        position = pos
        saveProgress()
        startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra(EXTRA_ITEM, item)
            .putExtra(EXTRA_TRANSLATION, trId)
            .putExtra(EXTRA_TRANSLATIONS, ArrayList(translations))
            .putExtra(EXTRA_EPISODES, eps)
            .putExtra(EXTRA_INDEX, i)
            .putExtra(EXTRA_RESUME, pos))
        finish()
    }

    // ------------------------------------------------------------------ панель

    private var overlayExtra: String? = null

    private fun showOverlay(extra: String? = null) {
        overlayExtra = extra
        updateOverlay()
        overlay.visibility = View.VISIBLE
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, 4000)
    }

    private fun updateOverlay() {
        val ep = episodes.getOrNull(index)?.title.orEmpty()
        overlayTitle.text = listOfNotNull(item.title, ep.ifEmpty { null }, overlayExtra).joinToString("  ·  ")
        val target = seekTarget
        val shown = target ?: position
        stateView.text = when {
            target != null && target >= position -> "⏩"
            target != null -> "⏪"
            playing -> "▶"
            else -> "❚❚"
        }
        bar.progress = if (duration > 0) ((shown / duration) * 1000).toInt().coerceIn(0, 1000) else 0
        timeView.text = if (duration > 0) "${fmtTime(shown)} / ${fmtTime(duration)}" else fmtTime(shown)
    }
}
