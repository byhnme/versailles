package com.example.fileviewer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Cadangan data browser: pengaturan (situs, tab, DNS, dll.), riwayat, dan riwayat unduhan. Cookie tidak ikut. */
object BrowserBackup {
    fun export(c: Context): String {
        val prefs = JSONObject()
        c.getSharedPreferences("browser", 0).all.forEach { (k, v) ->
            val e = when (v) {
                is Boolean -> JSONArray().put("b").put(v)
                is Int -> JSONArray().put("i").put(v)
                is Long -> JSONArray().put("l").put(v)
                is Float -> JSONArray().put("f").put(v.toDouble())
                is String -> JSONArray().put("s").put(v)
                is Set<*> -> JSONArray().put("set").put(JSONArray(v.toList()))
                else -> null
            }
            if (e != null) prefs.put(k, e)
        }
        fun read(path: String) = File(path).let { if (it.isFile) it.readText() else "" }
        return JSONObject().put("versailles", "browser").put("prefs", prefs)
            .put("history", read(WebLog.histPath(c))).put("downloads", read(WebLog.dlPath(c))).toString()
    }

    private const val OPEN = "<script type=\"application/json\" id=\"versailles\">"

    /** Cadangan lengkap dalam HTML: [bookmarks] (terbaca browser lain) ditambah seluruh data yang disisipkan. */
    fun exportHtml(c: Context, bookmarks: String): String =
        // "<" di dalam JSON ditulis \u003c supaya tidak menutup blok <script> atau terbaca sebagai tag
        bookmarks + OPEN + export(c).replace("<", "\\u003c") + "</script>\n"

    /** Data cadangan yang disisipkan di [html], atau null bila itu hanya berkas bookmark. */
    fun embedded(html: String): String? {
        val i = html.indexOf(OPEN)
        if (i < 0) return null
        val j = html.indexOf("</script>", i)
        return if (j < 0) null else html.substring(i + OPEN.length, j)
    }

    /** Melempar galat bila berkasnya bukan cadangan browser. */
    fun import(c: Context, text: String) {
        val start = text.trimStart()
        require(!start.startsWith("PK")) { Lang.t("ini berkas ZIP; pilih versailles-browser.json hasil Ekspor cadangan", "this is a ZIP file; choose the versailles-browser.json made by Export backup") }
        require(start.startsWith("{")) { Lang.t("bukan berkas cadangan browser", "not a browser backup file") }
        val o = JSONObject(start)
        require(o.optString("versailles") == "browser") { "bukan berkas cadangan browser" }
        val prefs = o.getJSONObject("prefs")
        val edit = c.getSharedPreferences("browser", 0).edit()
        prefs.keys().forEach { k ->
            val e = prefs.getJSONArray(k)
            when (e.getString(0)) {
                "b" -> edit.putBoolean(k, e.getBoolean(1))
                "i" -> edit.putInt(k, e.getInt(1))
                "l" -> edit.putLong(k, e.getLong(1))
                "f" -> edit.putFloat(k, e.getDouble(1).toFloat())
                "s" -> edit.putString(k, e.getString(1))
                "set" -> e.getJSONArray(1).let { a -> edit.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
            }
        }
        edit.apply()
        val history = o.optString("history")
        val downloads = o.optString("downloads")
        WebLog.bg {
            if (history.isNotEmpty()) File(WebLog.histPath(c)).writeText(history)
            if (downloads.isNotEmpty()) File(WebLog.dlPath(c)).writeText(downloads)
        }
    }
}
