package ru.seasonvar.tv

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** Фоновые задачи с возвратом результата в главный поток. */
object Bg {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun <T> run(a: Activity, work: () -> T, ok: (T) -> Unit, fail: (Exception) -> Unit) {
        pool.execute {
            try {
                val r = work()
                main.post { if (!a.isDestroyed) ok(r) }
            } catch (e: Exception) {
                main.post { if (!a.isDestroyed) fail(e) }
            }
        }
    }
}

fun Context.dp(v: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

/** Кнопка-«чип» для сезонов и переводов. */
fun Context.chip(text: String, selected: Boolean, onClick: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(resources.getColorStateList(R.color.menu_text, theme))
        setBackgroundResource(R.drawable.chip_bg)
        setPadding(dp(18), dp(8), dp(18), dp(8))
        isFocusable = true
        isClickable = true
        isSelected = selected
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(10); topMargin = dp(4); bottomMargin = dp(4) }
    }

class PosterAdapter(private val ctx: Context, private val items: List<Item>) : BaseAdapter() {
    private class Holder(val poster: ImageView, val title: TextView, val subtitle: TextView)

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(ctx).inflate(R.layout.item_poster, parent, false).also {
            it.tag = Holder(it.findViewById(R.id.poster), it.findViewById(R.id.title), it.findViewById(R.id.subtitle))
        }
        val h = v.tag as Holder
        val item = items[position]
        h.title.text = item.title
        h.subtitle.text = item.subtitle
        h.subtitle.visibility = if (item.subtitle.isEmpty()) View.INVISIBLE else View.VISIBLE
        Images.load(h.poster, item.poster)
        return v
    }
}

class EpisodeAdapter(private val ctx: Context, private val items: List<Episode>) : BaseAdapter() {
    var currentId: String? = null

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = (convertView ?: LayoutInflater.from(ctx).inflate(R.layout.item_episode, parent, false)) as TextView
        val ep = items[position]
        val current = ep.id == currentId
        v.text = if (current) "▶ ${ep.title}" else ep.title
        v.setTextColor(ctx.getColor(if (current) R.color.accent else R.color.text))
        return v
    }
}

/** 125.0 → «2:05», 3725.0 → «1:02:05». */
fun fmtTime(sec: Double): String {
    val s = sec.toInt().coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val ss = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
}
