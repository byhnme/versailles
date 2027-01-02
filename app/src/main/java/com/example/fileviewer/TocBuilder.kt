package com.example.fileviewer

import java.io.File

/**
 * Membuat ulang daftar isi (nav.xhtml untuk EPUB 3 dan toc.ncx untuk EPUB 2) dari judul <h1>/<h2> di dalam bab.
 * h1 menjadi entri tingkat-1 dan h2 menjadi anak di bawah h1 terdekat sebelumnya.
 * Bila buku tidak punya h1 sama sekali, h2 dipakai sebagai tingkat-1.
 * Pemindaian judul dan penyusunan teks nav/ncx dikerjakan modul Rust (toc.rs); Kotlin membaca/menulis berkas.
 */
object TocBuilder {
    class Entry(
        val level: Int,
        val title: String,
        val file: File,
        val frag: String?,     // id judul di dalam bab; null = awal bab
        val ordinal: Int,      // urutan judul h1/h2 di dalam bab (mulai 0)
        val newId: Boolean,    // true = id belum ada di bab dan harus ditulis
        val untitled: Boolean  // true = bab tanpa judul h1/h2 (entri "Bab N")
    )

    class Scan(val all: List<Entry>, val chaptersWithHeadings: Int, val chapterCount: Int)

    private class Head(val level: Int, val title: String, val ordinal: Int, val frag: String?, val newId: Boolean)

    private val core by lazy { EpubCore() }

    /** Judul sebuah bab lewat modul Rust. Tanpa modul (atau bila gagal) dianggap tidak ada judul. */
    private fun heads(html: String): List<Head> {
        if (EpubCore.available) try {
            val s = core.tocHeads(html)
            if (s != null) {
                val a = org.json.JSONArray(s)
                val out = ArrayList<Head>(a.length())
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    out.add(Head(
                        o.getInt("level"), o.getString("title"), o.getInt("ordinal"),
                        if (o.isNull("frag")) null else o.getString("frag"), o.optBoolean("newId", false)
                    ))
                }
                return out
            }
        } catch (e: Throwable) { }
        return emptyList()
    }

    /** Membaca semua bab (tanpa mengubah apa pun). Entri "Bab N" untuk bab tanpa judul ikut dicatat, bertanda untitled. */
    fun scan(chapters: List<File>): Scan {
        val per = ArrayList<List<Head>>()
        for (f in chapters) {
            val h = try { f.readText() } catch (e: Exception) { "" }
            per.add(heads(h))
        }
        val hasH1 = per.any { hs -> hs.any { it.level == 1 } }
        val out = ArrayList<Entry>()
        var used = 0
        for (i in chapters.indices) {
            val f = chapters[i]
            val hs = per[i]
            if (hs.isEmpty()) {
                out.add(Entry(1, "Bab " + (i + 1), f, null, 0, false, true))
                continue
            }
            used++
            for (h in hs) out.add(Entry(if (hasH1) h.level else 1, h.title, f, h.frag, h.ordinal, h.newId, false))
        }
        return Scan(out, used, chapters.size)
    }

    /** Pilih entri yang dipakai. Pasangan hasil: (entri, true bila tidak ada judul sama sekali sehingga dipakai "Bab N"). */
    fun pick(sc: Scan, includeUntitled: Boolean): Pair<List<Entry>, Boolean> {
        val titled = sc.all.filter { !it.untitled }
        if (titled.isEmpty()) return sc.all to true
        return (if (includeUntitled) sc.all else titled) to false
    }

    /**
     * Tulis daftar isi baru. Semua teks XML yang dibuat diperiksa dulu lewat [validate]; bila ada yang bermasalah,
     * tidak ada berkas yang diubah dan pesan galat dikembalikan. Mengembalikan null bila berhasil.
     */
    fun rebuild(
        opf: File,
        entries: List<Entry>,
        bookTitle: String,
        validate: (String) -> String?,
        onTouch: (File) -> Unit
    ): String? {
        if (entries.isEmpty()) return Lang.t("tidak ada entri", "no entries")
        if (!EpubCore.available) return Lang.t("modul EPUB tidak ada di APK ini", "this APK has no EPUB module")
        val r = rebuildRs(opf, entries, bookTitle, validate, onTouch) ?: return "modul EPUB gagal dipakai"
        return r.first
    }

    private class Rs(val first: String?)

    /**
     * Jalur Rust: Kotlin hanya membaca/menulis berkas dan memeriksa XML, Rust menyusun teksnya.
     * Mengembalikan null bila Rust tidak bisa dipakai (sebelum ada berkas yang ditulis);
     * kalau tidak, Rs berisi pesan galat (null = berhasil).
     */
    private fun rebuildRs(
        opf: File,
        entries: List<Entry>,
        bookTitle: String,
        validate: (String) -> String?,
        onTouch: (File) -> Unit
    ): Rs? {
        val dir = opf.parentFile ?: return null
        val writes: org.json.JSONArray
        try {
            fun rel(f: File) = f.relativeTo(dir).path.replace('\\', '/')
            val opfXml = opf.readText()
            val loc = org.json.JSONObject(core.tocLocate(opfXml) ?: return null)
            fun existing(k: String): File? = if (loc.isNull(k)) null else File(dir, loc.getString(k)).takeIf { it.exists() }
            val navF = existing("nav")
            val ncxF = existing("ncx")

            val inp = org.json.JSONObject()
            inp.put("opf", opfXml).put("title", bookTitle).put("uid", "urn:uuid:" + java.util.UUID.randomUUID().toString())
            val ea = org.json.JSONArray()
            val needIds = LinkedHashSet<File>()
            for (e in entries) {
                val o = org.json.JSONObject()
                o.put("level", e.level).put("title", e.title).put("file", rel(e.file)).put("ordinal", e.ordinal).put("newId", e.newId)
                if (e.frag != null) o.put("frag", e.frag)
                ea.put(o)
                if (e.newId && e.frag != null) needIds.add(e.file)
            }
            inp.put("entries", ea)
            val ch = org.json.JSONObject()
            for (f in needIds) {
                val t = try { f.readText() } catch (ex: Exception) { return Rs(Lang.t("tidak bisa membaca ", "can't read ") + f.name) }
                ch.put(rel(f), t)
            }
            inp.put("chapters", ch)
            if (navF != null) inp.put("nav", org.json.JSONObject().put("path", rel(navF)).put("text", navF.readText()))
            if (ncxF != null) inp.put("ncx", org.json.JSONObject().put("path", rel(ncxF)).put("text", ncxF.readText()))

            val out = org.json.JSONObject(core.tocBuild(inp.toString()) ?: return null)
            if (!out.isNull("error")) return Rs(out.getString("error"))
            writes = out.getJSONArray("writes")
        } catch (e: Throwable) { return null }

        // periksa dulu semua XML yang dibuat; baru tulis (setelah ini tidak ada lagi jalan kembali)
        for (i in 0 until writes.length()) {
            val w = writes.getJSONObject(i)
            if (!w.getBoolean("check")) continue
            val p = validate(w.getString("text"))
            if (p != null) return Rs((if (w.getString("kind") == "opf") opf.name else w.getString("name")) + ": " + p)
        }
        val touchedCh = ArrayList<File>()
        for (i in 0 until writes.length()) {
            val w = writes.getJSONObject(i)
            val f = if (w.getString("kind") == "opf") opf else File(dir, w.getString("path"))
            f.writeText(w.getString("text"))
            if (w.getString("kind") == "chapter") touchedCh.add(f)
        }
        for (f in touchedCh) onTouch(f)
        return Rs(null)
    }
}
