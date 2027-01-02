package com.example.fileviewer

import android.app.Dialog
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import java.util.Collections
import java.util.WeakHashMap

/** Bahasa aplikasi. Kuncinya teks Indonesia; teks yang belum ada terjemahannya tetap tampil apa adanya. */
object Lang {
    var english = false
        private set

    private val EN: Map<String, String> = mapOf(
        "Beranda" to "Home",
        "Buka file" to "Open file",
        "+ Folder" to "+ Folder",
        "Gabung EPUB" to "Merge EPUB",
        "Unduh Cerita" to "Download Story",
        "Proses banyak EPUB" to "Batch EPUB",
        "Perpustakaan online" to "Online library",
        "Unggah ke cloud" to "Upload to cloud",
        "Berkas" to "File",
        "Bacaan" to "Reading",
        "Buku EPUB" to "EPUB book",
        "Alat" to "Tools",
        "Simpan sebagai…" to "Save as…",
        "Buka dengan…" to "Open with…",
        "Cadangan & pemulihan…" to "Backup & restore…",
        "Rapikan teks…" to "Tidy up text…",
        "Cari di semua buku…" to "Search all books…",
        "Statistik & progres baca" to "Reading stats & progress",
        "Daftar isi" to "Table of contents",
        "Metadata buku…" to "Book metadata…",
        "Ganti sampul…" to "Change cover…",
        "Pecah bab di kursor…" to "Split chapter at cursor…",
        "Gabung dengan bab berikutnya" to "Merge with next chapter",
        "Alat EPUB…" to "EPUB tools…",
        "Proses banyak EPUB…" to "Batch EPUB…",
        "Urungkan hasil Alat EPUB" to "Undo EPUB tool result",
        "Periksa EPUB…" to "Check EPUB…",
        "Terakhir dipakai" to "Recently used",
        "Semua menu" to "All menus",
        "Hapus file ini (ke tempat sampah)…" to "Delete this file (to trash)…",
        "Tempat sampah…" to "Trash…",
        "(kosong)" to "(empty)"
    )

    private var asset: Map<String, String> = emptyMap()
    private val skipped: MutableSet<View> = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val watched: MutableSet<View> = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    // teks asli (Indonesia) dari tampilan yang sudah diterjemahkan, supaya bisa dikembalikan tanpa membuat ulang layar
    private val oText = WeakHashMap<View, Pair<String, String>>()
    private val oHint = WeakHashMap<View, Pair<String, String>>()
    private val oDesc = WeakHashMap<View, Pair<String, String>>()

    // teks yang memuat angka
    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("^Kertas (#[0-9A-F]{6})$") to "Paper $1",
        Regex("^Teks (#[0-9A-F]{6})$") to "Text $1",
        Regex("^Ikon: (.+)$") to "Icons: $1",
        Regex("^(\\d+) dari (\\d+)$") to "$1 of $2",
        Regex("^Bab (\\d+) / (\\d+)$") to "Chapter $1 / $2",
        Regex("^(\\d+) menu$") to "$1 items",
        Regex("^(\\d+) bab$") to "$1 chapters",
        Regex("^(\\d+) buku$") to "$1 books",
        Regex("^(\\d+) bab dihapus$") to "$1 chapters deleted"
    )

    private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")

    fun load(c: Context) {
        english = c.getSharedPreferences("lang", Context.MODE_PRIVATE).getBoolean("en", false)
        if (english && asset.isEmpty()) asset = try {
            c.assets.open("en.tsv").bufferedReader().readLines().mapNotNull { l ->
                val i = l.indexOf('\t')
                if (i > 0) unescape(l.substring(0, i)) to unescape(l.substring(i + 1)) else null
            }.toMap()
        } catch (e: Exception) { emptyMap() }
    }

    fun toggle(c: Context) {
        english = !english
        c.getSharedPreferences("lang", Context.MODE_PRIVATE).edit().putBoolean("en", english).apply()
        load(c)
    }

    /** Untuk teks yang memuat angka atau nama: kedua bahasa ditulis di tempatnya. */
    fun t(id: String, en: String): String = if (english) en else id

    fun tr(s: String): String {
        if (!english || s.isEmpty()) return s
        (EN[s] ?: asset[s])?.let { return it }
        for ((re, out) in RULES) if (re.matches(s)) return re.replace(s, out)
        // awalan tetap diikuti isi yang berubah, mis. "Gagal: ..."
        val p = asset.keys.filter { it.endsWith(": ") && s.startsWith(it) }.maxByOrNull { it.length }
        return if (p != null) asset[p] + s.substring(p.length) else s
    }

    /** Bagian yang berisi teks buku tidak boleh diterjemahkan. */
    fun skip(v: View) { skipped.add(v) }

    private fun walk(v: View) {
        if (v in skipped || v is WebView) return
        v.contentDescription?.toString()?.let { val t = tr(it); if (t != it) { oDesc[v] = it to t; v.contentDescription = t } }
        if (v is TextView) {
            v.hint?.toString()?.let { val t = tr(it); if (t != it) { oHint[v] = it to t; v.hint = t } }
            if (v !is EditText) { val o = v.text.toString(); val t = tr(o); if (t != o) { oText[v] = o to t; v.text = t } }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }

    private fun restore(v: View) {
        oDesc.remove(v)?.let { (o, t) -> if (v.contentDescription?.toString() == t) v.contentDescription = o }
        if (v is TextView) {
            oHint.remove(v)?.let { (o, t) -> if (v.hint?.toString() == t) v.hint = o }
            oText.remove(v)?.let { (o, t) -> if (v.text.toString() == t) v.text = o }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) restore(v.getChildAt(i))
    }

    /** Setelah bahasa diganti: terapkan ke jendela yang sedang tampil. */
    fun refresh(root: View?) {
        if (root == null) return
        if (english) { watch(root); walk(root) } else restore(root)
    }

    /** Terjemahkan seluruh isi jendela, termasuk yang baru muncul belakangan. */
    fun watch(root: View?) {
        if (!english || root == null || !watched.add(root)) return
        root.viewTreeObserver.addOnGlobalLayoutListener { walk(root) }
        walk(root)
    }

    /** Terjemahkan saat ini juga, untuk isi yang belum tampil. */
    fun translateNow(root: View) { if (english) walk(root) }

    fun watchDialog(d: Any?) { if (d is Dialog) watch(d.window?.decorView) }
}
