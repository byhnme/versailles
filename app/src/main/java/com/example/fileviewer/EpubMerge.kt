package com.example.fileviewer

import org.json.JSONObject
import java.io.File

/** Membongkar sebuah EPUB supaya bab-babnya bisa disisipkan ke EPUB lain (beserta gambar, CSS, dan fontnya). */
object EpubMerge {
    /** [dir] = folder OPF hasil bongkar; [chapters] = (jalur relatif terhadap [dir], judul) menurut urutan baca; [skip] = berkas yang tidak ikut disalin. */
    class Src(val dir: File, val chapters: List<Pair<String, String>>, val skip: Set<String>)

    /** Bongkar [bytes] ke [raw] dan baca daftar babnya; seluruhnya dikerjakan modul Rust. null bila bukan EPUB yang bisa dibaca. */
    fun extract(bytes: ByteArray, raw: File): Src? {
        raw.deleteRecursively(); raw.mkdirs()
        val core = EpubCore()
        if (!core.unzipTo(bytes, raw.absolutePath)) return null
        val j = JSONObject(core.mergeScan(raw.absolutePath) ?: return null)
        val rel = j.optString("dir", "")
        val dir = if (rel.isEmpty()) raw else File(raw, rel)
        val arr = j.getJSONArray("chapters")
        val chapters = ArrayList<Pair<String, String>>()
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); chapters.add(o.getString("p") to o.getString("t")) }
        val sk = j.getJSONArray("skip")
        val skip = HashSet<String>()
        for (i in 0 until sk.length()) skip.add(sk.getString(i))
        return Src(dir, chapters, skip)
    }

    /** Salin seluruh isi folder OPF sumber (kecuali OPF dan berkas daftar isinya) ke [dest]. */
    fun copyInto(src: Src, dest: File) {
        val base = src.dir.canonicalPath
        src.dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.canonicalPath.removePrefix(base).removePrefix(File.separator).replace('\\', '/')
            if (rel in src.skip || rel == "mimetype" || rel.startsWith("META-INF/")) return@forEach
            val t = File(dest, rel)
            t.parentFile?.mkdirs()
            f.copyTo(t, true)
        }
    }
}
