package ru.seasonvar.tv

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Настройки и история «Продолжить просмотр». */
object Prefs {
    const val KEY_BASE = "base_url"
    private const val KEY_HISTORY = "history"
    private const val MAX_HISTORY = 40

    fun get(c: Context): SharedPreferences = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    data class Progress(
        val item: Item,
        val translationId: String,
        val episodeId: String,
        val episodeTitle: String,
        val position: Double = 0.0, // секунда, на которой остановились
    )

    fun history(c: Context): List<Progress> {
        val arr = try {
            JSONArray(get(c).getString(KEY_HISTORY, "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Progress(
                Item(o.optString("url"), o.optString("title"), o.optString("ep"), o.optString("poster")),
                o.optString("tr"), o.optString("epId"), o.optString("ep"), o.optDouble("pos", 0.0),
            )
        }
    }

    fun progressFor(c: Context, url: String) = history(c).firstOrNull { it.item.url == url }

    fun saveProgress(c: Context, p: Progress) {
        val list = history(c).filter { it.item.url != p.item.url }.toMutableList()
        list.add(0, p)
        val arr = JSONArray()
        list.take(MAX_HISTORY).forEach {
            arr.put(JSONObject().apply {
                put("url", it.item.url)
                put("title", it.item.title)
                put("poster", it.item.poster)
                put("tr", it.translationId)
                put("epId", it.episodeId)
                put("ep", it.episodeTitle)
                put("pos", it.position)
            })
        }
        get(c).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }
}
