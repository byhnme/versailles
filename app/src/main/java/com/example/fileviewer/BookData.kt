package com.example.fileviewer

import android.content.Context
import android.net.Uri
import java.io.File

/** Data baca per buku yang disimpan aplikasi (kunci = hash alamat file): dipakai MainActivity dan layar Detail Buku. */
object BookData {
    fun key(uri: Uri): String = Integer.toHexString(uri.toString().hashCode())

    /** Persen progres baca (0..100) atau null bila belum pernah dibuka. */
    fun progress(c: Context, uri: Uri): Int? =
        c.getSharedPreferences("prog", 0).getString(key(uri), null)?.substringBefore('|')?.toIntOrNull()

    /** Tag buatan pengguna (dipisah koma). */
    fun tags(c: Context, uri: Uri): List<String> =
        (c.getSharedPreferences("tg", 0).getString(key(uri), "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }

    /** Hapus semua data baca satu buku: progres, posisi terakhir, penanda, sorotan, tag, keanggotaan koleksi, draf, dan cache sampul.
     *  Statistik harian (menit/kata) bersifat global untuk seluruh buku, jadi tidak ikut dihapus. */
    fun purge(c: Context, uri: Uri) {
        val k = key(uri)
        for (n in listOf("prog", "pos", "bm", "tg")) c.getSharedPreferences(n, 0).edit().remove(k).apply()
        val hl = c.getSharedPreferences("hl", 0)
        val ed = hl.edit(); val pre = "hl_${k}_"
        hl.all.keys.filter { it.startsWith(pre) }.forEach { ed.remove(it) }
        ed.apply()
        val cp = c.getSharedPreferences("col", 0)
        val ce = cp.edit()
        for ((name, v) in cp.all) {
            if (v !is String) continue
            val set = v.split("\n").filter { it.isNotEmpty() }.toMutableSet()
            if (set.remove(k)) ce.putString(name, set.joinToString("\n"))
        }
        ce.apply()
        try { File(c.filesDir, "draf/$k").deleteRecursively() } catch (e: Throwable) { }
        try { File(File(c.cacheDir, "sampul"), "$k.jpg").delete() } catch (e: Throwable) { }
    }
}
