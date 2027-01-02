package com.example.fileviewer

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Detail Buku (muncul saat buku ditekan lama): sampul, metadata EPUB yang bisa diedit (judul, penulis, bahasa, penerbit, tanggal terbit,
 * subjek, seri, deskripsi), ringkasan statistik baca, tombol unggah ke cloud, hapus, dan menu lain.
 * Membaca dan menulis metadata dikerjakan modul Rust (bookdetail.rs). Aksi yang butuh MainActivity (tag, koleksi, ganti nama, hapus)
 * dikembalikan lewat hasil activity: extra "action".
 */
class BookDetailActivity : AppCompatActivity() {
    private val pal by lazy { AppStyle.paletteFromPrefs(this) }
    private val sch get() = pal.s
    private val core by lazy { EpubCore() }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Ed.toast(this, s, sch, 96, false)

    private lateinit var uri: Uri
    private lateinit var name: String
    private lateinit var body: LinearLayout
    private var detail: JSONObject? = null
    private var loaded = false
    private var fileSize = 0L
    private var modified = 0L
    private var editing = false
    private val isEpub get() = name.endsWith(".epub", true)
    private val fields = LinkedHashMap<String, EditText>()

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right)
    }

    private fun finishWith(action: String) { setResult(RESULT_OK, Intent().putExtra("action", action)); finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppStyle.loadScales(this)
        uri = Uri.parse(intent.getStringExtra("uri") ?: "")
        name = intent.getStringExtra("name") ?: "buku"
        window.statusBarColor = sch.surfaceContainer
        if (!pal.dark) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        SystemNav.transparent(window, pal.dark)

        val back = ib("chev_l", sch.onSurface) { if (editing) { editing = false; render() } else finish() }
        val top = FrameLayout(this).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(back, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(TextView(context).apply {
                text = Lang.t("Detail Buku", "Book details"); M3.Type.apply(this, M3.Type.R.TitleLarge, sch.onSurface)
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(48)) }
        val scroll = FastScrollView(this).apply { addView(body) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; background = Ed.backdrop(sch)
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
        render()
        load()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (editing) { editing = false; render() } else super.onBackPressed() }

    // ---------- data ----------
    private fun load() {
        thread {
            var fs = 0L; var mod = 0L
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                    if (c.moveToFirst()) { if (!c.isNull(0)) fs = c.getLong(0); if (!c.isNull(1)) mod = c.getLong(1) }
                }
            } catch (e: Throwable) { }
            var d: JSONObject? = null
            if (isEpub && EpubCore.available) {
                try {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null) { if (fs <= 0) fs = bytes.size.toLong(); d = core.bookDetailRead(bytes)?.let { JSONObject(it) } }
                } catch (e: Throwable) { }
            }
            runOnUiThread { fileSize = fs; modified = mod; detail = d; loaded = true; if (!editing) render() }
        }
    }

    private fun s(k: String): String = detail?.optString(k, "") ?: ""

    private fun fmtSize(b: Long): String = when {
        b <= 0 -> Lang.t("Tidak Diketahui", "Unknown")
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format(Locale.US, "%.2f kB", b / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", b / 1048576.0)
    }

    private fun fmtDate(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return Lang.t("Tidak Diketahui", "Unknown")
        val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(t) ?: return t
        val cal = Calendar.getInstance()
        cal.set(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt())
        return SimpleDateFormat("d MMMM yyyy", (if (Lang.english) Locale.US else Locale("id", "ID"))).format(cal.time)
    }

    private fun unk(v: String) = v.trim().ifEmpty { Lang.t("Tidak Diketahui", "Unknown") }

    // ---------- tampilan ----------
    private fun ib(icon: String, color: Int, f: () -> Unit) = ImageView(this).apply {
        AppIcons.set(context, this, icon, color); Ed.icon(this, sch)
        setPadding(dp(10), dp(10), dp(10), dp(10)); setOnClickListener { f() }
    }

    private fun pill(t: String, filled: Boolean, danger: Boolean = false, f: () -> Unit) = TextView(this).apply {
        text = t; gravity = Gravity.CENTER; height = dp(40); includeFontPadding = false; maxLines = 1
        M3.Type.apply(this, M3.Type.R.LabelLarge, if (danger) sch.onError else if (filled) sch.onPrimary else sch.onSecondaryContainer)
        setPadding(dp(18), dp(6), dp(18), dp(6))
        background = M3.Shape(sch, resources.displayMetrics.density,
            { if (danger) it.error else if (filled) it.primary else it.secondaryContainer }, null, 0f, -1f,
            { if (danger) it.onError else if (filled) it.onPrimary else it.onSecondaryContainer })
        setOnClickListener { f() }
    }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.TitleLarge, sch.onSurfaceVariant); setPadding(dp(4), dp(24), 0, dp(8))
    }

    private fun cell(label: String, value: String, right: Boolean = false): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(10), dp(4), dp(10))
        addView(TextView(context).apply { text = label; M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSurface); gravity = if (right) Gravity.END else Gravity.START })
        addView(TextView(context).apply { text = value; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); gravity = if (right) Gravity.END else Gravity.START; setPadding(0, dp(2), 0, 0) })
    }

    private fun pair(l1: String, v1: String, l2: String, v2: String): View = LinearLayout(this).apply {
        addView(cell(l1, v1), LinearLayout.LayoutParams(0, -2, 1f))
        addView(cell(l2, v2, true), LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun coverView(): View {
        val iv = RoundImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val f = File(File(cacheDir, "sampul"), BookData.key(uri) + ".jpg")
        val bmp = try { if (f.exists() && f.length() > 0) BitmapFactory.decodeFile(f.absolutePath) else null } catch (e: Throwable) { null }
        if (bmp != null) {
            iv.setImageBitmap(bmp); CoverFx.style(iv)
            // ketuk sampul: penampil gambar layar penuh (zoom, simpan, keterangan = judul buku)
            val cap = s("title").ifBlank { name.substringBeforeLast('.') }
            iv.setOnClickListener { ImageViewer.show(this, bmp, cap, { ImageViewer.saveBitmap(this, bmp, cap) }) }
        }
        else { Ed.iconTile(iv, sch); Ed.clip(iv, 12f); AppIcons.set(this, iv, "book", sch.onSecondaryContainer); iv.scaleType = ImageView.ScaleType.CENTER_INSIDE; iv.setPadding(dp(24), dp(24), dp(24), dp(24)) }
        return iv
    }

    private fun render() {
        fields.clear()
        body.removeAllViews()
        val title = s("title").ifBlank { name.substringBeforeLast('.') }
        val author = s("creator")

        // kepala: sampul + judul + penulis + deretan ikon aksi
        val icons = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (isEpub && EpubCore.available && detail != null) addView(ib("edit", sch.onSurface) { editing = !editing; render() }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(ib("upload", sch.onSurface) { finishWith("share") }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(ib("trash", sch.error) { finishWith("trash") }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(ib("menu", sch.onSurface) { moreMenu() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, 0, 0)
            addView(TextView(context).apply { text = title; M3.Type.apply(this, M3.Type.R.HeadlineSmall, sch.onSurface); maxLines = 4 })
            if (author.isNotBlank()) addView(TextView(context).apply { text = author; M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSurfaceVariant); setPadding(0, dp(6), 0, 0); maxLines = 3 })
            addView(icons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16); leftMargin = -dp(10) })
        }
        body.addView(LinearLayout(this).apply {
            addView(coverView(), LinearLayout.LayoutParams(dp(110), dp(165)))
            addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        })

        if (!loaded) { body.addView(TextView(this).apply { text = Lang.t("Memuat metadata…", "Loading metadata…"); M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(dp(4), dp(24), 0, 0) }); return }
        if (editing) renderForm() else renderView()
    }

    private fun renderView() {
        val d = detail
        val ext = name.substringAfterLast('.', "").uppercase().ifEmpty { Lang.t("Tidak Diketahui", "Unknown") }
        body.addView(sectionTitle("Metadata"))
        body.addView(pair(Lang.t("Penerbit", "Publisher"), unk(s("publisher")), Lang.t("Diterbitkan", "Published"), fmtDate(s("date"))))
        body.addView(pair(Lang.t("Bahasa", "Language"), unk(s("language")), "Format", ext))
        val pages = d?.optInt("pages", 0) ?: 0
        body.addView(pair(Lang.t("Ukuran File", "File size"), fmtSize(fileSize), Lang.t("Perkiraan Halaman", "Estimated pages"), if (pages > 0) pages.toString() else Lang.t("Tidak Diketahui", "Unknown")))
        if (d != null) body.addView(pair(Lang.t("Jumlah Bab", "Chapters"), d.optInt("chapters", 0).toString(), Lang.t("Jumlah Kata", "Words"), d.optLong("words", 0).toString()))
        body.addView(cell(Lang.t("Diperbarui", "Updated"), if (modified > 0) SimpleDateFormat("d MMMM yyyy", (if (Lang.english) Locale.US else Locale("id", "ID"))).format(Date(modified)) else Lang.t("Tidak Diketahui", "Unknown")))
        body.addView(cell(Lang.t("Pengidentifikasi", "Identifier"), unk(s("identifier"))))
        val subj = d?.optJSONArray("subjects")
        body.addView(cell(Lang.t("Subjek", "Subjects"), if (subj != null && subj.length() > 0) (0 until subj.length()).joinToString(", ") { subj.getString(it) } else Lang.t("Tidak Diketahui", "Unknown")))
        val tags = BookData.tags(this, uri)
        body.addView(cell("Tag", if (tags.isEmpty()) Lang.t("Tidak Diketahui (ketuk untuk mengatur)", "Unknown (tap to set)") else tags.joinToString(", ")).apply { setOnClickListener { finishWith("tags") } })
        val rated = getSharedPreferences("rate", 0).getString(BookData.key(Uri.parse(intent.getStringExtra("uri") ?: "")), "") ?: ""
        body.addView(cell("Rating & catatan", if (rated.isEmpty()) "Ketuk untuk menilai" else "★".repeat(rated.substringBefore('|').toIntOrNull() ?: 0) + "  " + rated.substringAfter('|')).apply { setOnClickListener { finishWith("rate") } })

        if (d != null) {
            body.addView(sectionTitle(Lang.t("Seri", "Series")))
            body.addView(pair(Lang.t("Seri", "Series"), unk(s("series")), Lang.t("Nomor seri", "Series number"), unk(s("seriesIndex"))))
        }

        body.addView(sectionTitle(Lang.t("Statistik Membaca", "Reading statistics")))
        val pct = BookData.progress(this, uri)
        val readPages = if (pct != null && pages > 0) Math.round(pages * pct / 100f) else null
        body.addView(pair(Lang.t("Progres", "Progress"), if (pct != null) "$pct%" else Lang.t("Belum dibaca", "Unread"), Lang.t("Perkiraan Halaman Dibaca", "Estimated pages read"), readPages?.toString() ?: "0"))
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.START
            addView(pill(Lang.t("Hapus Statistik", "Delete statistics"), false, false) { confirmPurge() })
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })

        body.addView(sectionTitle(Lang.t("Deskripsi", "Description")))
        body.addView(TextView(this).apply {
            text = s("description").ifBlank { Lang.t("Tidak ada deskripsi yang tersedia", "No description available") }
            M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface); setPadding(dp(4), 0, dp(4), 0)
        })
    }

    private fun field(key: String, label: String, value: String, multiline: Boolean = false) {
        body.addView(TextView(this).apply { text = label; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); setPadding(dp(4), dp(12), 0, 0) })
        val et = EditText(this).apply {
            setText(value)
            if (multiline) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 4; gravity = Gravity.TOP }
            else { setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT }
        }
        Themed.field(et, pal)
        body.addView(et, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        fields[key] = et
    }

    private fun renderForm() {
        val d = detail ?: return
        body.addView(sectionTitle(Lang.t("Edit metadata", "Edit metadata")))
        field("title", Lang.t("Judul", "Title"), s("title"))
        field("creator", Lang.t("Penulis (pisahkan dengan koma)", "Authors (comma separated)"), s("creator"))
        field("language", Lang.t("Bahasa (kode, mis. id atau en)", "Language (code, e.g. id or en)"), s("language"))
        field("publisher", Lang.t("Penerbit", "Publisher"), s("publisher"))
        field("date", Lang.t("Tanggal terbit (mis. 2026-12-03)", "Publication date (e.g. 2026-12-03)"), s("date"))
        val subj = d.optJSONArray("subjects")
        field("subjects", Lang.t("Subjek (pisahkan dengan koma)", "Subjects (comma separated)"), if (subj != null) (0 until subj.length()).joinToString(", ") { subj.getString(it) } else "")
        field("series", Lang.t("Seri", "Series"), s("series"))
        field("seriesIndex", Lang.t("Nomor seri", "Series number"), s("seriesIndex"))
        field("description", Lang.t("Deskripsi", "Description"), s("description"), true)
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            addView(pill(Lang.t("Batal", "Cancel"), false) { editing = false; render() })
            addView(pill(Lang.t("Simpan", "Save"), true) { save() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
    }

    // ---------- aksi ----------
    private fun save() {
        // Hanya isian yang diubah yang diperiksa (nilai lama yang tidak baku tidak menghalangi simpan); kosong = boleh
        fun changed(key: String): String? = fields[key]?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != s(key).trim() }
        val problem = when {
            changed("language")?.let { !BookMeta.validLang(it) } == true -> Lang.t("Kode bahasa tidak valid (contoh: id, en, ja, zh-TW)", "Invalid language code (e.g. id, en, ja, zh-TW)")
            changed("date")?.let { !BookMeta.validDate(it) } == true -> Lang.t("Tanggal tidak valid (contoh: 2024, 2024-05, 2024-05-17)", "Invalid date (e.g. 2024, 2024-05, 2024-05-17)")
            changed("seriesIndex")?.let { !BookMeta.validIndex(it) } == true -> Lang.t("Nomor seri harus angka, mis. 1 atau 2.5", "Series number must be a number, e.g. 1 or 2.5")
            else -> null
        }
        if (problem != null) { toast(problem); return }
        val j = JSONObject()
        for ((k, et) in fields) {
            val v = if (k == "language" || k == "date" || k == "seriesIndex") et.text.toString().trim() else et.text.toString()
            if (k == "subjects") j.put(k, JSONArray(v.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() })) else j.put(k, v)
        }
        toast(Lang.t("Menyimpan…", "Saving…"))
        thread {
            var msg = ""
            var ok = false
            try {
                val orig = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw java.io.IOException(Lang.t("File tidak bisa dibuka", "File can't be opened"))
                val out = core.bookDetailWrite(orig, j.toString())
                if (out == null) msg = Lang.t("Gagal menyimpan: ", "Couldn't save: ") + (core.lastMessage() ?: Lang.t("kesalahan tidak diketahui", "unknown error"))
                else {
                    try {
                        (contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException(Lang.t("File tidak bisa ditulis", "File can't be written"))).use { it.write(out) }
                        ok = true; msg = Lang.t("Metadata disimpan", "Metadata saved")
                    } catch (e: Throwable) {
                        // tulis ulang isi asli supaya file tidak rusak bila penulisan gagal di tengah jalan
                        try { contentResolver.openOutputStream(uri, "wt")?.use { it.write(orig) } } catch (x: Throwable) { }
                        msg = Lang.t("Gagal menulis file: ", "Couldn't write file: ") + (e.message ?: e.javaClass.simpleName)
                    }
                }
            } catch (e: Throwable) { msg = Lang.t("Gagal menyimpan: ", "Couldn't save: ") + (e.message ?: e.javaClass.simpleName) }
            runOnUiThread {
                toast(msg)
                if (ok) { setResult(RESULT_OK, Intent().putExtra("action", "changed")); editing = false; loaded = false; render(); load() }
            }
        }
    }

    private fun confirmPurge() {
        FBuilder(this) { pal }.setTitle(Lang.t("Hapus statistik baca?", "Delete reading statistics?"))
            .setMessage(Lang.t("Progres baca, posisi terakhir, penanda, sorotan, tag, koleksi, dan draf buku ini akan dihapus. File bukunya tidak terpengaruh.", "Reading progress, last position, bookmarks, highlights, tags, collections, and drafts for this book will be deleted. The book file is not affected."))
            .setPositiveButton(Lang.t("Hapus", "Delete")) { _, _ -> BookData.purge(this, uri); setResult(RESULT_OK, Intent().putExtra("action", "changed")); toast(Lang.t("Statistik baca dihapus", "Reading statistics deleted")); render() }
            .setNegativeButton(Lang.t("Batal", "Cancel"), null).show()
    }

    private fun moreMenu() {
        FBuilder(this) { pal }.setTitle(name)
            .setItems(arrayOf(Lang.t("Atur tag…", "Manage tags…"), Lang.t("Atur koleksi…", "Manage collections…"), Lang.t("Ganti nama…", "Rename…"), Lang.t("Hapus dari rak", "Remove from shelf"))) { _, w ->
                finishWith(when (w) { 0 -> "tags"; 1 -> "collections"; 2 -> "rename"; else -> "unshelf" })
            }.setNegativeButton(Lang.t("Batal", "Cancel"), null).show()
    }
}
