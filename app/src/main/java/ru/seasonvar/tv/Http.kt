package ru.seasonvar.tv

import android.content.Context
import java.io.ByteArrayOutputStream
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset

/** Простой HTTP-клиент на HttpURLConnection с общими cookies. */
object Http {
    const val DEFAULT_BASE = "https://seasonvar.ru"
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    @Volatile
    var base: String = DEFAULT_BASE
        private set

    fun init(context: Context) {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
        base = normalizeBase(Prefs.get(context).getString(Prefs.KEY_BASE, null) ?: DEFAULT_BASE)
    }

    fun setBase(context: Context, url: String) {
        base = normalizeBase(url)
        Prefs.get(context).edit().putString(Prefs.KEY_BASE, base).apply()
    }

    private fun normalizeBase(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        return u
    }

    /** Превращает относительный или протокол-независимый адрес в полный. */
    fun abs(url: String): String = when {
        url.startsWith("http://") || url.startsWith("https://") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> base + url
        else -> "$base/$url"
    }

    fun getBytes(url: String, ajax: Boolean = false): ByteArray {
        var target = abs(url)
        repeat(5) {
            val c = URL(target).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Referer", "$base/")
            c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9")
            if (ajax) c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw RuntimeException("HTTP $code")
                    target = URL(URL(target), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) throw RuntimeException("HTTP $code")
                c.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    input.copyTo(out)
                    return out.toByteArray()
                }
            } finally {
                c.disconnect()
            }
        }
        throw RuntimeException("Слишком много перенаправлений")
    }

    fun get(url: String, ajax: Boolean = false): String {
        val bytes = getBytes(url, ajax)
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val cs = Regex("charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)
        val charset = try {
            if (cs != null) Charset.forName(cs) else Charsets.UTF_8
        } catch (e: Exception) {
            Charsets.UTF_8
        }
        return String(bytes, charset)
    }
}
