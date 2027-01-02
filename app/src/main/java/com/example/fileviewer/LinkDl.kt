package com.example.fileviewer

import org.json.JSONObject

/**
 * Unduh dari tautan web biasa (Privatter dan situs lain) menjadi satu halaman cerita.
 * Tidak bergantung pada nama kelas CSS situs tertentu: judul dari og:title, penulis dari tautan /user/ (atau meta author),
 * isi dari blok yang paling banyak memuat teksnya sendiri. Hasilnya HTML sederhana (paragraf, tebal/miring, gambar)
 * yang diteruskan ke pembuat EPUB yang sama dengan unduhan Wattpad.
 * Pembacaan halamannya dikerjakan modul Rust (webpage.rs); di sini hanya pembungkus.
 */
object LinkDl {
    class Page(val title: String, val author: String, val bodyHtml: String, val textLen: Int, val info: String = "",
               val cover: String = "", val description: String = "", val site: String = "", val date: String = "", val lang: String = "")

    /** Aturannya di Rust (weburl.rs). */
    fun isWattpad(entry: String): Boolean = EpubCore.available && EpubCore().isWattpadEntry(entry)

    /** Halaman dari JSON hasil modul Rust; null bila isinya tidak cukup. */
    fun fromJson(js: String?): Page? {
        if (js == null) return null
        return try {
            val j = JSONObject(js)
            Page(j.getString("title"), j.getString("author"), j.getString("body"), j.getInt("len"), j.optString("info"),
                j.optString("cover"), j.optString("description"), j.optString("site"), j.optString("date"), j.optString("lang"))
        } catch (e: Throwable) { null }
    }

    /** Ambil judul, penulis, dan isi artikel dari [html] halaman di [url]. Null bila isinya terlalu sedikit. */
    fun parse(html: String, url: String): Page? =
        fromJson(try { EpubCore().linkParse(html, url) } catch (e: Throwable) { null })
}
