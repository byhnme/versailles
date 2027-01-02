package com.example.fileviewer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Daftar katalog OPDS tersimpan; dipakai layar katalog dan halaman Perpustakaan Online. */
object OpdsStore {
    private const val SE_NEW = "https://standardebooks.org/feeds/atom/new-releases"

    private fun defaults(): JSONArray {
        val a = JSONArray()
        fun add(n: String, d: String, u: String) { a.put(JSONObject().put("name", n).put("desc", d).put("url", u)) }
        add("Standard Ebooks (rilis baru)", "Rilis terbaru, tanpa login. Katalog lengkap ada di situs Standard Ebooks.", SE_NEW)
        add("ManyBooks", "Over 50,000 free ebooks", "https://manybooks.net/opds/index.php")
        add("Fireside Folio", "Free public-domain books, comics, magazines and more", "https://firesidefolio.com/opds/catalog")
        add("Unglue.it", "Free ebooks from authors who have \"unglued\" their books", "https://unglue.it/api/opds/")
        add("Project Gutenberg", "World's largest collection of free ebooks", "https://m.gutenberg.org/ebooks.opds/")
        return a
    }

    private fun save(ctx: Context, a: JSONArray) { ctx.getSharedPreferences("opds", Context.MODE_PRIVATE).edit().putString("cats", a.toString()).apply() }

    fun remove(ctx: Context, i: Int) { val a = load(ctx); a.remove(i); save(ctx, a) }

    private fun urls(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).optString("url") }.toSet()

    fun missingDefaults(ctx: Context): Boolean = !urls(load(ctx)).containsAll(urls(defaults()))

    /** Kembalikan katalog bawaan yang sudah dihapus; katalog tambahan pengguna tetap ada. */
    fun restoreDefaults(ctx: Context) {
        val a = load(ctx); val have = urls(a); val d = defaults()
        for (i in 0 until d.length()) d.getJSONObject(i).let { if (it.optString("url") !in have) a.put(it) }
        save(ctx, a)
    }

    fun load(ctx: Context): JSONArray {
        val raw = ctx.getSharedPreferences("opds", Context.MODE_PRIVATE).getString("cats", null) ?: return defaults()
        val a = try { JSONArray(raw) } catch (e: Throwable) { return defaults() }
        // Daftar tersimpan dari versi lama: alamat rilis baru diganti, katalog Patrons tanpa akun dibuang
        val out = JSONArray()
        for (i in 0 until a.length()) {
            val c = a.getJSONObject(i)
            val u = c.optString("url").trimEnd('/')
            if (u == "https://standardebooks.org/feeds/opds" && c.optString("user").isBlank()) continue
            if (u == "https://standardebooks.org/feeds/opds/new-releases") c.put("url", SE_NEW)
            out.put(c)
        }
        return out
    }
}
