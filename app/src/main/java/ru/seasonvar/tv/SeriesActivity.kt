package ru.seasonvar.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** Карточка сериала: описание, сезоны, переводы, список серий. */
class SeriesActivity : Activity() {

    companion object {
        const val EXTRA_ITEM = "item"
    }

    private lateinit var item: Item
    private var page: SeriesPage? = null
    private var translation: Translation? = null
    private val episodes = ArrayList<Episode>()
    private lateinit var episodeAdapter: EpisodeAdapter
    private var episodesToken = 0

    private lateinit var content: View
    private lateinit var progress: ProgressBar
    private lateinit var error: TextView
    private lateinit var playBtn: TextView
    private lateinit var grid: GridView
    private lateinit var episodesProgress: ProgressBar
    private lateinit var translationsBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Http.init(this)
        setContentView(R.layout.activity_series)
        @Suppress("DEPRECATION")
        item = intent.getSerializableExtra(EXTRA_ITEM) as Item

        content = findViewById(R.id.content)
        progress = findViewById(R.id.progress)
        error = findViewById(R.id.error)
        playBtn = findViewById(R.id.play)
        grid = findViewById(R.id.episodes)
        episodesProgress = findViewById(R.id.episodesProgress)
        translationsBox = findViewById(R.id.translations)

        episodeAdapter = EpisodeAdapter(this, episodes)
        grid.adapter = episodeAdapter
        grid.setOnItemClickListener { _, _, pos, _ -> play(pos) }
        playBtn.setOnClickListener { play(currentEpisodeIndex()) }

        findViewById<TextView>(R.id.title).text = item.title
        Images.load(findViewById(R.id.poster), item.poster)

        Bg.run(this, { Parser.loadSeries(item.url) }, { showPage(it) }, { e ->
            progress.visibility = View.GONE
            error.visibility = View.VISIBLE
            error.text = getString(R.string.error, e.message ?: e.javaClass.simpleName)
        })
    }

    override fun onResume() {
        super.onResume()
        // После просмотра обновляем «Продолжить» и подсветку серии
        if (page != null) updateProgressUi()
    }

    private fun showPage(p: SeriesPage) {
        page = p
        progress.visibility = View.GONE
        content.visibility = View.VISIBLE

        findViewById<TextView>(R.id.title).text = p.title.ifEmpty { item.title }
        findViewById<TextView>(R.id.info).text = p.info.joinToString("\n")
        findViewById<TextView>(R.id.description).text = p.description
        Images.load(findViewById<ImageView>(R.id.poster), p.poster.ifEmpty { item.poster }, 600)

        // Сезоны
        val seasonsBox = findViewById<LinearLayout>(R.id.seasons)
        seasonsBox.removeAllViews()
        if (p.seasons.size > 1) {
            p.seasons.forEach { s ->
                seasonsBox.addView(chip(s.title, s.current) {
                    if (!s.current) openSeason(s)
                })
            }
        } else {
            findViewById<View>(R.id.seasonsLabel).visibility = View.GONE
            findViewById<View>(R.id.seasonsScroll).visibility = View.GONE
        }

        if (p.translations.isEmpty()) {
            findViewById<View>(R.id.translationsLabel).visibility = View.GONE
            playBtn.visibility = View.GONE
            error.visibility = View.VISIBLE
            error.text = "Для этого сериала нет доступных серий"
            return
        }

        val saved = Prefs.progressFor(this, p.url)
        val start = p.translations.firstOrNull { it.id == saved?.translationId } ?: p.translations.first()
        selectTranslation(start)
        playBtn.requestFocus()
    }

    private fun selectTranslation(t: Translation) {
        val p = page ?: return
        translation = t
        translationsBox.removeAllViews()
        p.translations.forEach { tr ->
            translationsBox.addView(chip(tr.name, tr.id == t.id) {
                if (tr.id != translation?.id) selectTranslation(tr)
            })
        }

        val token = ++episodesToken
        episodes.clear()
        episodeAdapter.notifyDataSetChanged()
        episodesProgress.visibility = View.VISIBLE
        Bg.run(this, { Parser.loadEpisodes(t) }, { list ->
            if (token != episodesToken) return@run
            episodesProgress.visibility = View.GONE
            episodes.addAll(list)
            updateProgressUi()
        }, { e ->
            if (token != episodesToken) return@run
            episodesProgress.visibility = View.GONE
            error.visibility = View.VISIBLE
            error.text = getString(R.string.error, e.message ?: "")
        })
    }

    private fun currentEpisodeIndex(): Int {
        val p = page ?: return 0
        val saved = Prefs.progressFor(this, p.url) ?: return 0
        if (saved.translationId != translation?.id) return 0
        return episodes.indexOfFirst { it.id == saved.episodeId }.coerceAtLeast(0)
    }

    private fun updateProgressUi() {
        val p = page ?: return
        val saved = Prefs.progressFor(this, p.url)
        val sameTr = saved != null && saved.translationId == translation?.id
        episodeAdapter.currentId = if (sameTr) saved?.episodeId else null
        episodeAdapter.notifyDataSetChanged()
        playBtn.text = if (saved != null && sameTr) getString(R.string.resume,
            saved.episodeTitle + if (saved.position > 30) " (${fmtTime(saved.position)})" else "")
        else getString(R.string.play)
        if (sameTr) grid.setSelection(currentEpisodeIndex())
    }

    private fun openSeason(s: Season) {
        val p = page ?: return
        val name = p.title.replace(Regex("\\s*\\d+\\s*сезон.*$"), "").trim()
        startActivity(Intent(this, SeriesActivity::class.java).putExtra(
            EXTRA_ITEM, Item(s.url, "$name ${s.title}".trim(), s.title, item.poster)
        ))
        finish()
    }

    private fun play(index: Int) {
        val p = page ?: return
        val t = translation ?: return
        if (episodes.isEmpty()) return
        val i = index.coerceIn(0, episodes.size - 1)
        val ep = episodes[i]
        val seriesItem = Item(p.url, p.title.ifEmpty { item.title }, "", item.poster.ifEmpty { p.poster })
        // Если это та же серия, на которой остановились, — продолжаем с сохранённого места
        val saved = Prefs.progressFor(this, p.url)
        val resume = if (saved != null && saved.translationId == t.id && saved.episodeId == ep.id) saved.position else 0.0
        Prefs.saveProgress(this, Prefs.Progress(seriesItem, t.id, ep.id, ep.title, resume))
        startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_ITEM, seriesItem)
            .putExtra(PlayerActivity.EXTRA_TRANSLATION, t.id)
            .putExtra(PlayerActivity.EXTRA_TRANSLATIONS, ArrayList(p.translations))
            .putExtra(PlayerActivity.EXTRA_EPISODES, ArrayList(episodes))
            .putExtra(PlayerActivity.EXTRA_INDEX, i)
            .putExtra(PlayerActivity.EXTRA_RESUME, resume))
    }
}
