package ru.seasonvar.tv

import android.text.Html
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Разбор HTML-страниц seasonvar.ru.
 * Разметка проверена на версии сайта от декабря 2026 года.
 */
object Parser {
    private val DOT = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)

    fun posterById(id: String, small: Boolean = false) =
        "https://cdn.svstat.net/oblojka/${if (small) "small/" else ""}$id.jpg"

    private fun idFromUrl(url: String) = Regex("/serial-(\\d+)").find(url)?.groupValues?.get(1)

    /** Убирает теги и HTML-сущности, схлопывает пробелы. */
    fun text(html: String): String {
        val noTags = html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " · ")
            .replace(Regex("<[^>]+>"), " ")
        @Suppress("DEPRECATION")
        val decoded = Html.fromHtml(noTags).toString()
        return decoded.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim().trim('·').trim()
    }

    // ------------------------------------------------------------- Новинки (главная)

    fun loadNew(): List<Item> = parseNews(Http.get("/"))

    fun parseNews(html: String): List<Item> {
        val re = Regex(
            "<a href=\"(/serial-[^\"]+)\"[^>]*data-id=\"(\\d+)\"[^>]*>\\s*<div class=\"news-w\">\\s*" +
                "<div class=\"news_n\">(.*?)</div>(.*?)<span class=\"news_s\">(.*?)</span>", DOT
        )
        val seen = HashSet<String>()
        val items = ArrayList<Item>()
        for (m in re.findAll(html)) {
            val (url, id, nameHtml, seasonHtml, epHtml) = m.destructured
            if (!seen.add(url)) continue
            val name = text(nameHtml.substringBefore("<span"))
            val sub = listOf(text(seasonHtml), text(epHtml)).filter { it.isNotEmpty() }.joinToString(" ")
            items += Item(url, name, sub, posterById(id))
            if (items.size >= 300) break // на главной сотни записей за много дней — берём свежие
        }
        return items
    }

    // ------------------------------------------------------------- Топ и поиск

    fun loadTop(): List<Item> = parseSearchList(Http.get("/?mode=top"))

    fun loadSearch(query: String, page: Int): List<Item> {
        val q = URLEncoder.encode(query, "UTF-8")
        return parseSearchList(Http.get("/?mode=search&query=$q&page=$page"))
    }

    fun parseSearchList(html: String): List<Item> {
        val items = ArrayList<Item>()
        val seen = HashSet<String>()
        val chunks = html.split("class=\"pgs-search-wrap\"").drop(1)
        for (chunk in chunks) {
            val url = Regex("<a href=\"(/serial-[^\"]+)\"").find(chunk)?.groupValues?.get(1) ?: continue
            if (!seen.add(url)) continue
            val img = Regex("<img[^>]+src=\"([^\"]+)\"").find(chunk)?.groupValues?.get(1)
            val info = chunk.substringAfter("pgs-search-info", "")
            val title = Regex("<a href=\"[^\"]+\"[^>]*>(.*?)</a>", DOT).find(info)?.groupValues?.get(1)
                ?.let { text(it) }.orEmpty()
            val afterTitle = info.substringAfter("</a>", "").substringBefore("<p")
            val extra = text(Regex("<a [^>]*>.*?</a>", DOT).replace(afterTitle, ""))
            // Берём полноразмерный постер вместо уменьшенного превью (/small/), иначе на ТВ плитки размыты
            val poster = img?.let { Http.abs(it).replace("/oblojka/small/", "/oblojka/") }
                ?: idFromUrl(url)?.let { posterById(it) }.orEmpty()
            items += Item(url, title.ifEmpty { url }, extra, poster)
        }
        return items
    }

    // ------------------------------------------------------------- Страница сериала

    fun loadSeries(url: String): SeriesPage = parseSeries(url, Http.get(url))

    fun parseSeries(url: String, html: String): SeriesPage {
        val path = url.removePrefix(Http.base)

        val rawTitle = Regex("<h1 class=\"pgs-sinfo-title\">(.*?)</h1>", DOT).find(html)?.groupValues?.get(1)
            ?: Regex("<title>(.*?)</title>", DOT).find(html)?.groupValues?.get(1).orEmpty()
        val title = text(rawTitle).removePrefix("Сериал ").removeSuffix(" онлайн")
            .removeSuffix(" смотреть онлайн бесплатно!").trim()

        val poster = Regex("property=\"og:image\" content=\"([^\"]+)\"").find(html)?.groupValues?.get(1)
            ?.let { Http.abs(it) } ?: idFromUrl(url)?.let { posterById(it, false) }.orEmpty()

        val infoBlock = html.substringAfter("class=\"pgs-sinfo-info\"", "")
        val description = Regex("<p>(.*?)</p>", DOT).find(infoBlock)?.groupValues?.get(1)?.let { text(it) }.orEmpty()

        val info = Regex("<div class=\"pgs-sinfo_list\">(.*?)</div>", DOT).findAll(html)
            .map { text(it.groupValues[1]) }
            .filter { it.isNotEmpty() && it.length < 200 }
            .take(5).toList()

        // Сезоны: ссылки внутри <h2>
        val seasons = ArrayList<Season>()
        val seenSeason = HashSet<String>()
        for (m in Regex("<h2[^>]*>\\s*<a href=\"(/serial-[^\"]+)\"[^>]*>(.*?)</a>", DOT).findAll(html)) {
            val sUrl = m.groupValues[1]
            if (!seenSeason.add(sUrl)) continue
            val t = text(m.groupValues[2])
            val label = Regex("(\\d+)\\s*сезон").find(t)?.let { "${it.groupValues[1]} сезон" }
                ?: t.removePrefix(">>>").trim().take(40)
            seasons += Season(label, sUrl, sUrl == path || t.startsWith(">>>"))
        }

        // Плейлисты по переводам: var pl = {'0': "..."}; pl[68] = "...";
        val playlists = LinkedHashMap<String, String>()
        Regex("'(\\d+)'\\s*:\\s*\"(/playls2/[^\"]+)\"").findAll(html).forEach {
            playlists[it.groupValues[1]] = it.groupValues[2]
        }
        Regex("pl\\[(\\d+)]\\s*=\\s*\"(/playls2/[^\"]+)\"").findAll(html).forEach {
            playlists[it.groupValues[1]] = it.groupValues[2]
        }
        val names = LinkedHashMap<String, String>()
        Regex("data-click=\"translate\"\\s+data-translate=\"(\\d+)\"[^>]*>(.*?)</li>", DOT).findAll(html).forEach {
            names[it.groupValues[1]] = text(it.groupValues[2])
        }
        val translations = playlists.map { (id, pl) ->
            Translation(id, names[id] ?: if (id == "0") "Стандартный" else "Перевод $id", pl)
        }.sortedBy { if (names[it.id]?.contains("Трейлер", true) == true) 1 else 0 }

        return SeriesPage(url, title, poster, description, info, seasons, translations)
    }

    /** Список серий перевода. Ссылки на видео не используются: играет плеер сайта. */
    fun loadEpisodes(t: Translation): List<Episode> {
        val json = Http.get(t.playlistUrl, ajax = true).trim()
        val out = ArrayList<Episode>()
        fun walk(arr: JSONArray, prefix: String) {
            for (i in 0 until arr.length()) {
                val o: JSONObject = arr.optJSONObject(i) ?: continue
                val title = text(o.optString("title"))
                val folder = o.optJSONArray("folder") ?: o.optJSONArray("playlist")
                if (folder != null) {
                    walk(folder, if (prefix.isEmpty()) title else "$prefix · $title")
                } else {
                    val id = o.optString("id").ifEmpty { (out.size + 1).toString() }
                    out += Episode(id, if (prefix.isEmpty()) title else "$prefix · $title")
                }
            }
        }
        if (json.startsWith("[")) walk(JSONArray(json), "")
        else if (json.startsWith("{")) JSONObject(json).optJSONArray("playlist")?.let { walk(it, "") }
        return out
    }
}
