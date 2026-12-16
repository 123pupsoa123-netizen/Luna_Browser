package app.luna.browser

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class Entry(val title: String, val url: String, val ts: Long)

fun isWebUrl(u: String): Boolean =
    u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)

/** Хранилище на SharedPreferences. Всё валидируется при чтении: принимаются только http/https. */
class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("luna", Context.MODE_PRIVATE)

    val engines = listOf(
        "Google" to "https://www.google.com/search?q=%s",
        "DuckDuckGo" to "https://duckduckgo.com/?q=%s",
        "Bing" to "https://www.bing.com/search?q=%s",
        "Яндекс" to "https://yandex.com/search/?text=%s",
        "Brave" to "https://search.brave.com/search?q=%s"
    )

    /** -1 = свой шаблон */
    var engineIndex: Int
        get() = p.getInt("engine", 0)
        set(v) { p.edit().putInt("engine", v).apply() }

    var customEngine: String
        get() = p.getString("custom", "") ?: ""
        set(v) { p.edit().putString("custom", v).apply() }

    var blockThirdParty: Boolean
        get() = p.getBoolean("block3p", false)
        set(v) { p.edit().putBoolean("block3p", v).apply() }

    var textZoom: Int
        get() = p.getInt("zoom", 100)
        set(v) { p.edit().putInt("zoom", v).apply() }

    private fun template(): String {
        val c = customEngine
        return if (engineIndex == -1 && c.isNotEmpty()) c
        else engines[engineIndex.coerceIn(0, engines.lastIndex)].second
    }

    fun engineName(): String =
        if (engineIndex == -1 && customEngine.isNotEmpty()) "Свой шаблон"
        else engines[engineIndex.coerceIn(0, engines.lastIndex)].first

    fun searchUrl(q: String): String = template().replace("%s", Uri.encode(q))

    fun resetSettings() {
        p.edit().remove("engine").remove("custom").remove("block3p").remove("zoom").apply()
    }

    // ---------- закладки и история ----------

    private fun read(key: String): MutableList<Entry> {
        val out = mutableListOf<Entry>()
        try {
            val a = JSONArray(p.getString(key, "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val u = o.optString("u")
                if (isWebUrl(u)) out.add(Entry(o.optString("t", u), u, o.optLong("s")))
            }
        } catch (e: Exception) {
            // повреждённые данные игнорируем
        }
        return out
    }

    private fun write(key: String, list: List<Entry>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("s", it.ts)) }
        p.edit().putString(key, a.toString()).apply()
    }

    fun bookmarks(): List<Entry> = read("bm")

    fun isBookmarked(url: String): Boolean = url.isNotEmpty() && read("bm").any { it.url == url }

    fun addBookmark(title: String, url: String) {
        if (!isWebUrl(url)) return
        val l = read("bm")
        l.removeAll { it.url == url }
        l.add(0, Entry(title.ifBlank { url }, url, System.currentTimeMillis()))
        write("bm", l)
    }

    fun removeBookmark(url: String) {
        val l = read("bm")
        l.removeAll { it.url == url }
        write("bm", l)
    }

    fun history(): List<Entry> = read("hist")

    fun addHistory(title: String, url: String) {
        if (!isWebUrl(url)) return
        val l = read("hist")
        if (l.firstOrNull()?.url == url) return
        l.add(0, Entry(title.ifBlank { url }, url, System.currentTimeMillis()))
        if (l.size > 500) l.subList(500, l.size).clear()
        write("hist", l)
    }

    fun removeHistory(e: Entry) {
        val l = read("hist")
        l.removeAll { it.ts == e.ts && it.url == e.url }
        write("hist", l)
    }

    fun clearHistory() {
        p.edit().remove("hist").apply()
    }

    // ---------- вкладки (только обычные, приватные не сохраняются) ----------

    fun saveTabs(urls: List<String>, idx: Int) {
        p.edit().putString("tabs", JSONArray(urls).toString()).putInt("tabidx", idx).apply()
    }

    fun loadTabs(): Pair<List<String>, Int> {
        return try {
            val a = JSONArray(p.getString("tabs", "[]"))
            val l = (0 until a.length()).map { a.getString(it) }.filter { it.isEmpty() || isWebUrl(it) }
            l to p.getInt("tabidx", 0)
        } catch (e: Exception) {
            emptyList<String>() to 0
        }
    }
}
