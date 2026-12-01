package ru.seasonvar.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.EditText
import android.widget.GridView
import android.widget.ProgressBar
import android.widget.TextView

/** Главный экран: меню разделов слева и сетка постеров справа. */
class MainActivity : Activity() {

    private enum class Section { NEW, TOP, SEARCH, HISTORY }

    private lateinit var header: TextView
    private lateinit var search: EditText
    private lateinit var grid: GridView
    private lateinit var progress: ProgressBar
    private lateinit var empty: TextView
    private lateinit var menuItems: Map<Section, TextView>

    private val items = ArrayList<Item>()
    private lateinit var adapter: PosterAdapter

    private var section = Section.NEW
    private var requestToken = 0
    private var searchQuery = ""
    private var searchPage = 1
    private var loadingMore = false
    private var endReached = false
    private var selectedView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Http.init(this)
        setContentView(R.layout.activity_main)

        header = findViewById(R.id.header)
        search = findViewById(R.id.search)
        grid = findViewById(R.id.grid)
        progress = findViewById(R.id.progress)
        empty = findViewById(R.id.empty)
        menuItems = mapOf(
            Section.NEW to findViewById(R.id.menuNew),
            Section.TOP to findViewById(R.id.menuTop),
            Section.SEARCH to findViewById(R.id.menuSearch),
            Section.HISTORY to findViewById(R.id.menuHistory),
        )

        adapter = PosterAdapter(this, items)
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ -> openSeries(items[pos]) }
        grid.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedView?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
                view?.animate()?.scaleX(1.06f)?.scaleY(1.06f)?.setDuration(120)?.start()
                selectedView = view
            }

            override fun onNothingSelected(p: AdapterView<*>?) {
                selectedView?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
                selectedView = null
            }
        }
        grid.setOnFocusChangeListener { _, has -> if (!has) grid.onItemSelectedListener?.onNothingSelected(grid) }
        grid.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                if (section == Section.SEARCH && total > 0 && first + visible >= total - 12) loadMoreSearch()
            }
        })

        menuItems.forEach { (s, v) -> v.setOnClickListener { showSection(s, focusContent = true) } }
        findViewById<TextView>(R.id.menuSettings).setOnClickListener { showSettings() }

        search.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                startSearch(search.text.toString()); true
            } else false
        }

        showSection(Section.NEW, focusContent = false)
        menuItems.getValue(Section.NEW).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (section == Section.HISTORY) showSection(Section.HISTORY, focusContent = false)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // «Назад» из сетки или поиска возвращает в меню, из меню — выходит
        val menu = findViewById<View>(R.id.menu)
        var v: View? = currentFocus
        var inMenu = false
        while (v != null) {
            if (v === menu) { inMenu = true; break }
            v = v.parent as? View
        }
        if (!inMenu) {
            menuItems.getValue(section).requestFocus()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---------------------------------------------------------------- разделы

    private fun showSection(s: Section, focusContent: Boolean) {
        section = s
        menuItems.forEach { (k, v) -> v.isSelected = k == s }
        search.visibility = if (s == Section.SEARCH) View.VISIBLE else View.GONE
        when (s) {
            Section.NEW -> load(getString(R.string.menu_new), focusContent) { Parser.loadNew() }
            Section.TOP -> load(getString(R.string.menu_top), focusContent) { Parser.loadTop() }
            Section.HISTORY -> {
                header.text = getString(R.string.menu_history)
                ++requestToken
                progress.visibility = View.GONE
                items.clear()
                Prefs.history(this).forEach { p ->
                    items += p.item.copy(subtitle = p.episodeTitle)
                }
                adapter.notifyDataSetChanged()
                setEmpty(if (items.isEmpty()) getString(R.string.empty_history) else null)
                if (focusContent && items.isNotEmpty()) grid.requestFocus()
            }
            Section.SEARCH -> {
                header.text = getString(R.string.menu_search)
                if (searchQuery.isEmpty()) {
                    ++requestToken
                    items.clear()
                    adapter.notifyDataSetChanged()
                    progress.visibility = View.GONE
                    setEmpty(null)
                    if (focusContent) {
                        search.requestFocus()
                        showKeyboard()
                    }
                } else if (focusContent) {
                    search.requestFocus()
                }
            }
        }
    }

    private fun load(title: String, focusContent: Boolean, work: () -> List<Item>) {
        header.text = title
        val token = ++requestToken
        items.clear()
        adapter.notifyDataSetChanged()
        setEmpty(null)
        progress.visibility = View.VISIBLE
        Bg.run(this, work, { result ->
            if (token != requestToken) return@run
            progress.visibility = View.GONE
            items.addAll(result)
            adapter.notifyDataSetChanged()
            setEmpty(if (items.isEmpty()) getString(R.string.empty) else null)
            if (focusContent && items.isNotEmpty()) grid.requestFocus()
        }, { e ->
            if (token != requestToken) return@run
            progress.visibility = View.GONE
            setEmpty(getString(R.string.error, e.message ?: e.javaClass.simpleName))
        })
    }

    private fun startSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        hideKeyboard()
        searchQuery = q
        searchPage = 1
        endReached = false
        loadingMore = false
        load("${getString(R.string.menu_search)}: $q", focusContent = true) { Parser.loadSearch(q, 1) }
    }

    private fun loadMoreSearch() {
        if (loadingMore || endReached || searchQuery.isEmpty() || progress.visibility == View.VISIBLE) return
        loadingMore = true
        val token = requestToken
        val q = searchQuery
        val page = searchPage + 1
        Bg.run(this, { Parser.loadSearch(q, page) }, { result ->
            if (token != requestToken) return@run
            loadingMore = false
            val known = items.map { it.url }.toHashSet()
            val fresh = result.filter { it.url !in known }
            if (fresh.isEmpty()) {
                endReached = true
            } else {
                searchPage = page
                items.addAll(fresh)
                adapter.notifyDataSetChanged()
            }
        }, {
            loadingMore = false
            endReached = true
        })
    }

    private fun setEmpty(text: String?) {
        empty.text = text.orEmpty()
        empty.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun openSeries(item: Item) {
        startActivity(Intent(this, SeriesActivity::class.java).putExtra(SeriesActivity.EXTRA_ITEM, item))
    }

    // ---------------------------------------------------------------- настройки

    private fun showSettings() {
        val input = EditText(this).apply {
            setText(Http.base)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) {
                    Http.setBase(this, url)
                    showSection(section, focusContent = false)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showKeyboard() {
        search.post {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(search.windowToken, 0)
    }
}
