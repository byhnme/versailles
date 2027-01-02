package com.example.fileviewer

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.content.res.Resources
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import java.io.File

/** Pembantu EPUB: sampul buku, pengubah entitas XML untuk cari-ganti, dan penyesuaian gambar ke lebar kolom. */
object ExportUtil {
    /**
     * Teks berformat (Spanned dengan ImageSpan) -> salinan yang gambarnya sudah disesuaikan ke ukuran kolom [bw] x [bh]:
     * tiap gambar disalin (drawable editor tidak diubah) dan diperkecil agar muat.
     */
    fun fitForColumns(src: CharSequence, bw: Int, bh: Int): CharSequence {
        val sp = SpannableStringBuilder(src)
        for (s in sp.getSpans(0, sp.length, ImageSpan::class.java)) {
            val a = sp.getSpanStart(s); val z = sp.getSpanEnd(s)
            if (a < 0 || z <= a) continue
            try {
                val d = s.drawable ?: continue
                var w = d.bounds.width(); var h = d.bounds.height()
                if (w <= 0 || h <= 0) { w = d.intrinsicWidth; h = d.intrinsicHeight }
                val bmp = (d as? BitmapDrawable)?.bitmap
                val nd: Drawable = if (bmp != null) BitmapDrawable(Resources.getSystem(), bmp).also { it.isFilterBitmap = true }
                    else d.constantState?.newDrawable()?.mutate() ?: continue
                if (w <= 0 || h <= 0) continue
                val sc = minOf(1f, bw / w.toFloat(), (bh - 12f) / h)
                nd.setBounds(0, 0, (w * sc).toInt().coerceAtLeast(2), (h * sc).toInt().coerceAtLeast(2))
                sp.removeSpan(s)
                sp.setSpan(ImageSpan(nd), a, z, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } catch (e: Throwable) { }
        }
        return sp
    }

    // ---------------------------------------------------------------- entitas XML (untuk cari-ganti)
    private val entRe = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);")
    private const val KEEP = "\uE000"   // penanda untuk entitas yang tidak dikenal: dikembalikan apa adanya saat disusun ulang

    /** Teks di antara tag (dengan entitas) -> teks biasa. Entitas yang tidak dikenal diamankan dan dipulihkan oleh [xmlEncode]. */
    fun xmlDecode(s: String): String {
        if (s.indexOf('&') < 0) return s
        if (EpubCore.available) try { rustCore.xmlDecode(s)?.let { return it } } catch (e: Throwable) { }   // utama: modul Rust (cover::xml_decode)
        return entRe.replace(s) { m ->
            val g = m.groupValues[1]
            if (g.startsWith("#")) {
                val n = if (g.length > 1 && (g[1] == 'x' || g[1] == 'X')) g.substring(2).toIntOrNull(16) else g.substring(1).toIntOrNull()
                if (n != null && n in 1..0x10FFFF && n !in 0xD800..0xDFFF) String(Character.toChars(n)) else KEEP + g + ";"
            } else when (g) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> "\u00A0"
                else -> KEEP + g + ";"
            }
        }
    }

    fun xmlEncode(s: String): String {
        if (EpubCore.available) try { rustCore.xmlEncode(s)?.let { return it } } catch (e: Throwable) { }   // utama: modul Rust (cover::xml_encode)
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace(KEEP, "&")
    }

    private val rustCore by lazy { EpubCore() }

    /** Ambil gambar sampul EPUB (tanpa membaca seluruh buku ke memori), kecilkan, simpan sebagai JPEG di [out]. */
    fun epubCover(cr: android.content.ContentResolver, uri: android.net.Uri, out: File): Boolean {
        // modul Rust (cover.rs) mencari gambar sampul langsung dari berkas zip lewat deskriptor berkas
        if (!EpubCore.available) return false
        try {
            val bytes = cr.openFileDescriptor(uri, "r")?.use { pfd -> rustCore.coverFromPath("/proc/self/fd/" + pfd.fd) }
            if (bytes != null && bytes.isNotEmpty()) return saveCover(bytes, out)
        } catch (t: Throwable) { }
        // sumber yang tidak bisa dibuka lewat deskriptor (mis. penyimpanan awan): salin dulu ke berkas sementara
        return try {
            val tmp = File.createTempFile("sampul", ".epub")
            try {
                cr.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                val bytes = rustCore.coverFromPath(tmp.absolutePath)
                bytes != null && bytes.isNotEmpty() && saveCover(bytes, out)
            } finally { tmp.delete() }
        } catch (t: Throwable) { false }
    }

    /** Kecilkan gambar sampul (lebar sekitar 240 px) dan simpan sebagai JPEG di [out]. */
    private fun saveCover(b: ByteArray, out: File): Boolean = try {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var ss = 1
        while (o.outWidth / (ss * 2) >= 240) ss *= 2
        val bmp = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = ss })
        if (bmp == null) false else {
            out.parentFile?.mkdirs()
            out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()
            true
        }
    } catch (t: Throwable) { false }
}
