package com.example.fileviewer

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Pencarian isi teks di banyak buku EPUB sekaligus.
 *
 * Teks polos tiap file dibaca sekali lalu disimpan terkompresi di cache aplikasi (kunci: alamat file + ukuran + tanggal ubah),
 * jadi pencarian berikutnya tinggal membaca cache dan jauh lebih cepat. Cache yang melewati batas dipangkas dari yang terlama.
 * Nomor bab pada hasil sama dengan nomor bab di pembaca (urutan spine, bab yang filenya tidak ada dilewati).
 */
object BookSearch {
    class Source(val uri: String, val name: String)

    /** Satu kecocokan: bab ke-[ch] (mulai 0), kecocokan ke-[nth] di bab itu (mulai 0), dan kutipan sekitarnya. */
    class Hit(val ch: Int, val nth: Int, val before: String, val match: String, val after: String)

    class BookHits(val src: Source, val total: Int, val hits: List<Hit>, val chapters: Int)

    const val MAX_HITS_PER_BOOK = 12
    private const val SEP = '\u0001'
    private const val CACHE_VERSION = "v1"
    private val WS = Regex("[\\s\\u00A0]+")

    fun supported(name: String): Boolean {
        val e = name.substringAfterLast('.', "").lowercase()
        return e == "epub"
    }

    fun normalize(s: String): String = s.replace(WS, " ").trim()

    private val core by lazy { EpubCore() }

    // ---------- cache ----------
    private fun cacheDir(ctx: Context) = File(ctx.cacheDir, "booksearch").apply { mkdirs() }

    private fun cacheFile(ctx: Context, uri: String): File {
        val d = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(cacheDir(ctx), "$d.gz")
    }

    private fun docMeta(ctx: Context, uri: String): Pair<Long, Long> = try {
        ctx.contentResolver.query(
            Uri.parse(uri),
            arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null
        )?.use { c ->
            if (c.moveToFirst()) (if (c.isNull(0)) 0L else c.getLong(0)) to (if (c.isNull(1)) 0L else c.getLong(1)) else 0L to 0L
        } ?: (0L to 0L)
    } catch (e: Throwable) { 0L to 0L }

    private fun readCache(f: File, key: String): List<String>? = try {
        if (!f.exists()) null else {
            val all = GZIPInputStream(f.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val nl = all.indexOf('\n')
            if (nl < 0 || all.substring(0, nl) != key) null else all.substring(nl + 1).split(SEP)
        }
    } catch (e: Throwable) { null }

    private fun writeCache(f: File, key: String, chapters: List<String>) {
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            GZIPOutputStream(tmp.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use {
                it.write(key); it.write("\n"); it.write(chapters.joinToString(SEP.toString()))
            }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Throwable) { }
    }

    /** Pangkas cache dari file terlama bila total melewati [maxBytes]. */
    fun trimCache(ctx: Context, maxBytes: Long = 150L * 1024 * 1024) {
        try {
            val files = cacheDir(ctx).listFiles()?.toList() ?: return
            var total = files.sumOf { it.length() }
            if (total <= maxBytes) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= maxBytes * 0.8) break
                total -= f.length(); f.delete()
            }
        } catch (e: Throwable) { }
    }

    fun clearCache(ctx: Context): Int = try {
        val fs = cacheDir(ctx).listFiles() ?: emptyArray(); fs.count { it.delete() }
    } catch (e: Throwable) { 0 }

    // ---------- membaca teks (seluruhnya di Rust: searchtext.rs) ----------
    private fun rustTexts(pfd: ParcelFileDescriptor?): List<String>? =
        pfd?.let { core.epubTextsFd(it.detachFd())?.split(SEP) }

    /** Rust membaca langsung dari berkas (buku besar pun tidak dimuat ke memori). */
    private fun epubFromUri(ctx: Context, uri: Uri, cancelled: () -> Boolean): List<String>? {
        if (!EpubCore.available) return null
        try { rustTexts(ctx.contentResolver.openFileDescriptor(uri, "r"))?.let { return it } } catch (e: Throwable) { }
        if (cancelled()) return null
        // sumber tanpa akses acak (mis. penyimpanan awan): salin dulu ke cache
        val tmp = File.createTempFile("cari", ".epub", ctx.cacheDir)
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            rustTexts(ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY))
        } finally { tmp.delete() }
    }

    /** Teks polos per bab (sudah dirapikan spasinya); null bila file tidak bisa dibaca atau dibatalkan. */
    private fun chapterTexts(ctx: Context, src: Source, cancelled: () -> Boolean): List<String>? {
        val ext = src.name.substringAfterLast('.', "").lowercase()
        val uri = Uri.parse(src.uri)
        val (size, mod) = docMeta(ctx, src.uri)
        val cacheable = size > 0 || mod > 0
        val key = "$CACHE_VERSION|$size|$mod"
        val cf = cacheFile(ctx, src.uri)
        if (cacheable) readCache(cf, key)?.let { cf.setLastModified(System.currentTimeMillis()); return it }
        val chapters: List<String>? = try {
            if (ext == "epub") epubFromUri(ctx, uri, cancelled) else null
        } catch (e: Throwable) { null }
        if (chapters != null && cacheable && !cancelled()) writeCache(cf, key, chapters)
        return chapters
    }

    // ---------- mencari ----------
    /** Cari [query] di satu buku. Mengembalikan null bila file tidak terbaca, dibatalkan, atau tidak ada yang cocok. */
    fun searchOne(ctx: Context, src: Source, query: String, cancelled: () -> Boolean): BookHits? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        val chapters = chapterTexts(ctx, src, cancelled) ?: return null
        var total = 0
        val hits = ArrayList<Hit>()
        for ((ci, t) in chapters.withIndex()) {
            var i = t.indexOf(q, 0, true)
            var n = 0
            while (i >= 0) {
                total++
                if (hits.size < MAX_HITS_PER_BOOK) {
                    var a = maxOf(0, i - 45)
                    while (a > 0 && a < i && t[a - 1] != ' ') a++          // mulai di awal kata
                    val b = minOf(t.length, i + q.length + 80)
                    hits.add(Hit(ci, n, (if (a > 0) "…" else "") + t.substring(a, i), t.substring(i, i + q.length), t.substring(i + q.length, b) + (if (b < t.length) "…" else "")))
                }
                n++
                i = t.indexOf(q, i + q.length, true)
            }
        }
        if (total == 0) return null
        return BookHits(src, total, hits, chapters.size)
    }
}
