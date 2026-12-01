package ru.seasonvar.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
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
import kotlin.math.min

/**
 * Воспроизведение через собственный плеер сайта (Playerjs) во WebView.
 * Страница сезона открывается, всё кроме плеера скрывается, плеер растягивается на весь экран,
 * а пульт управляет им через JS-API плеера и HTML5-видео.
 */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_ITEM = "item"
        const val EXTRA_TRANSLATION = "translation"
        const val EXTRA_EPISODES = "episodes"
        const val EXTRA_INDEX = "index"
    }

    private lateinit var web: WebView
    private lateinit var fullscreen: FrameLayout
    private lateinit var overlay: View
    private lateinit var overlayTitle: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cover: View

    private lateinit var item: Item
    private lateinit var translationId: String
    private lateinit var episodes: List<Episode>
    private var index = 0

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private val handler = Handler(Looper.getMainLooper())
    private val hideOverlay = Runnable { overlay.visibility = View.GONE }
    private val revealPlayer = Runnable { onPlayerReady() }
    private val pollEpisode = object : Runnable {
        override fun run() {
            syncCurrentEpisode()
            handler.postDelayed(this, 15000)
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
        episodes = intent.getSerializableExtra(EXTRA_EPISODES) as? ArrayList<Episode> ?: arrayListOf()
        index = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (episodes.size - 1).coerceAtLeast(0))

        web = findViewById(R.id.web)
        fullscreen = findViewById(R.id.fullscreen)
        overlay = findViewById(R.id.overlay)
        overlayTitle = findViewById(R.id.overlayTitle)
        progress = findViewById(R.id.progress)
        cover = findViewById(R.id.cover)

        setupWebView()
        web.loadUrl(Http.abs(item.url))
        handler.postDelayed(revealPlayer, 15000) // на случай, если сигнал готовности не придёт
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        handler.postDelayed(pollEpisode, 15000)
    }

    override fun onPause() {
        handler.removeCallbacks(pollEpisode)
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
        web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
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
        if (cover.visibility == View.GONE) return
        progress.visibility = View.GONE
        cover.visibility = View.GONE
        showOverlay()
    }

    /**
     * Скрывает всё, кроме плеера, выбирает нужный перевод и запускает серию через API Playerjs.
     */
    private fun bootScript(): String {
        val tr = js(translationId)
        val ep = js(episodes.getOrNull(index)?.id ?: "")
        return """
            (function(){
              if (window.__svtv) return; window.__svtv = 1;
              var TR = '$tr', EP = '$ep';
              var st = document.createElement('style');
              st.textContent = 'html,body{background:#000!important;overflow:hidden!important}' +
                'body *{visibility:hidden!important}' +
                '#htmlPlayer,#htmlPlayer *{visibility:visible!important}' +
                '#htmlPlayer{position:fixed!important;left:0!important;top:0!important;' +
                'width:100vw!important;height:100vh!important;z-index:2147483647!important;background:#000!important}';
              (document.head || document.documentElement).appendChild(st);
              try { window.open = function(){ return null; }; } catch(e) {}
              function activeTr(){
                var a = document.querySelector('[data-click=translate].act');
                return a ? a.getAttribute('data-translate') : null;
              }
              var stage = 0, n = 0;
              function tick(){
                n++;
                if (n > 60) { SVTV.ready(); return; }
                var p = window.player;
                if (!p || !p.api) { setTimeout(tick, 500); return; }
                if (stage == 0) {
                  stage = 1;
                  var li = document.querySelector('[data-click=translate][data-translate="' + TR + '"]');
                  if (li && activeTr() !== TR) { li.click(); setTimeout(tick, 1500); return; }
                }
                if (stage == 1) {
                  stage = 2;
                  try { if (EP) window.player.api('play', 'id:' + EP); else window.player.api('play'); }
                  catch(e) { try { window.player.api('play'); } catch(e2) {} }
                  setTimeout(function(){ SVTV.ready(); }, 800);
                }
              }
              tick();
            })();
        """.trimIndent()
    }

    private fun js(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

    private fun videoJs(body: String) {
        web.evaluateJavascript(
            "(function(){var v=document.querySelector('#htmlPlayer video')||document.querySelector('video');" +
                "if(v){$body}})()", null)
    }

    // ------------------------------------------------------------------ пульт

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (first) {
                    if (customView != null) exitCustomView() else finish()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                if (first) {
                    videoJs("v.paused?v.play():v.pause();")
                    showOverlay()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first) videoJs("v.play();"); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { if (first) videoJs("v.pause();"); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) seek(+1, event.repeatCount); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) seek(-1, event.repeatCount); return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                if (first) chooseEpisode(); return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_INFO -> {
                if (first) { syncCurrentEpisode(); showOverlay() }
                return true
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

    /** Перемотка: 10 сек, при удержании кнопки шаг растёт до 60 сек. */
    private fun seek(dir: Int, repeat: Int) {
        val step = min(60, 10 + repeat * 5) * dir
        videoJs("v.currentTime=Math.max(0,Math.min((v.duration||1e9)-1,v.currentTime+($step)));")
        web.evaluateJavascript(
            "(function(){var v=document.querySelector('#htmlPlayer video')||document.querySelector('video');" +
                "return v?(v.currentTime+'|'+v.duration):'';})()"
        ) { res ->
            val parts = res.trim('"').split('|')
            val cur = parts.getOrNull(0)?.toDoubleOrNull()
            val dur = parts.getOrNull(1)?.toDoubleOrNull()
            val sign = if (dir > 0) "⏩" else "⏪"
            val time = if (cur != null) " ${fmt(cur)}" + (if (dur != null && dur > 0) " / ${fmt(dur)}" else "") else ""
            showOverlay("$sign$time")
        }
    }

    private fun fmt(sec: Double): String {
        val s = sec.toInt()
        val h = s / 3600
        val m = (s % 3600) / 60
        val ss = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }

    private fun chooseEpisode() {
        if (episodes.isEmpty()) return
        val titles = episodes.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.episode_list)
            .setSingleChoiceItems(titles, index) { d, which ->
                d.dismiss()
                playEpisode(which)
            }
            .show()
    }

    private fun playEpisode(i: Int) {
        if (i !in episodes.indices) return
        index = i
        val id = js(episodes[i].id)
        web.evaluateJavascript(
            "(function(){try{window.player.api('play','id:$id');}catch(e){}})()", null)
        saveProgress()
        showOverlay()
    }

    /** Плеер сам переключает серии по окончанию — узнаём, какая играет сейчас. */
    private fun syncCurrentEpisode() {
        web.evaluateJavascript(
            "(function(){try{return String(window.player.api('playlist_id')||'');}catch(e){return '';}})()"
        ) { res ->
            val id = res.trim('"')
            val i = episodes.indexOfFirst { it.id == id }
            if (i >= 0 && i != index) {
                index = i
                saveProgress()
            }
        }
    }

    private fun saveProgress() {
        val ep = episodes.getOrNull(index) ?: return
        Prefs.saveProgress(this, Prefs.Progress(item, translationId, ep.id, ep.title))
    }

    private fun showOverlay(extra: String? = null) {
        val ep = episodes.getOrNull(index)?.title.orEmpty()
        overlayTitle.text = listOfNotNull(item.title, ep.ifEmpty { null }, extra).joinToString("  ·  ")
        overlay.visibility = View.VISIBLE
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, 3500)
    }
}
