package com.example.fileviewer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.content.ClipData
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.*
import android.text.method.KeyListener
import android.text.style.*
import android.util.Base64
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread
import kotlin.math.abs
import org.xml.sax.XMLReader

class MainActivity : AppCompatActivity() {
    private lateinit var title: TextView
    private lateinit var editor: EditText
    private lateinit var textScroll: ScrollView
    private lateinit var imageView: ImageView
    private lateinit var info: InfoView
    private lateinit var homeScroll: ScrollView
    private lateinit var homeBox: LinearLayout
    private lateinit var navBar: LinearLayout
    private lateinit var pageLabel: TextView
    private lateinit var fmtBar: HorizontalScrollView
    private lateinit var status: TextView
    private lateinit var btnMode: ImageView
    private lateinit var btnFav: ImageView
    private lateinit var btnSave: ImageView
    private var readTools: List<View> = emptyList()   // cari, penanda, sorotan, bacakan di bilah bawah (saat membaca)
    private var homeNavIcons: List<View> = emptyList()   // ikon khusus beranda di bilah bawah (cari semua buku, statistik, cadangan, tempat sampah)
    private lateinit var sizeChip: TextView
    private lateinit var listBox: LinearLayout
    private var homeFilter = ""
    private var homeSearchField: EditText? = null   // kolom "Cari file" di beranda (menu Cari di beranda memfokuskannya)
    private var homeTag = ""
    private var homeCol = ""   // koleksi yang sedang disaring di Rak buku
    private var rFont = 3   // 0 Serif, 1 Sans, 2 Mono, 3 Bawaan, 9 Google Fonts
    private var rTheme = 0
    private var rLs = 1.5f
    private var rJust = 0
    private var dlg: AlertDialog? = null
    private var epubDirty = false
    private var toc: List<Pair<String, Int>> = emptyList()
    private var shownIdx = -1
    private var epubGen = 0
    private var pendingIn = 0
    private val chCache = HashMap<Int, CharSequence>()
    private val chBusy = HashSet<Int>()
    private val chExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val preExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r).apply { priority = Thread.MIN_PRIORITY } }
    private var bTree: Uri? = null
    private var bResume: Pair<Uri, String>? = null
    private class HeadRec(val span: Any, val s: Int, val e: Int, val f: Int)
    private var headRec: List<HeadRec> = emptyList()
    private var recStart = 0
    private var recCount = 0
    private var recAfter = 0
    private var kidsCache: Pair<String, List<Triple<String, String, String>>>? = null
    private lateinit var topBox: LinearLayout
    private lateinit var delBtn: ImageView
    private var selImage: ImageSpan? = null
    /** src gambar -> teks alt (keterangan) dari bab yang sedang dibaca; dipakai penampil gambar. */
    private val imgAlts = HashMap<String, String>()
    private lateinit var swipeGd: GestureDetector
    private lateinit var scaleSd: ScaleGestureDetector
    private var swipeOk = false
    private var swipeMulti = false
    private var bId = ""
    private lateinit var bottomBox: LinearLayout
    private var barsHidden = false
    private var barsAfterEdit = false   // baru keluar dari mode edit: bilah tetap tampil sampai layar diketuk (bukan menghilang sendiri)
    private lateinit var keys: KeyListener
    private lateinit var fastBar: View
    private var fastOn = true
    private var volKeys = false   // tombol volume mengganti halaman / menggulir satu layar
    private var fastDrag = false

    private var currentUri: Uri? = null
    /** txt/html/mht dibuka sebagai EPUB sementara: hanya untuk dibaca; editor dan penulisan ke file asli dikunci (editor hanya untuk EPUB asli). */
    private var convertedDoc = false
    private var launchUri: Uri? = null   // file yang membuka aplikasi ini lewat intent; bila PDF, layar PDF menggantikan layar ini supaya Kembali langsung ke aplikasi asal
    private var extUri: Uri? = null   // file yang dibuka dari luar (file manager/berbagi): tombol kembali dari bacaan langsung keluar ke aplikasi asal
    private var currentName = "buku.epub"
    private var editing = false
    private var dirty = false
    private var loading = false
    private var restoring = false
    private var fontSize = 16f

    private var epub = false
    private var chapters: List<java.io.File> = emptyList()
    private var chIdx = 0

    // ---------- alat baca: suara dan kamus ----------
    private var readAloud: ReadAloud? = null
    private lateinit var readerFrame: android.widget.FrameLayout

    private fun canReadHere(): Boolean = !editing && textScroll.visibility == View.VISIBLE && homeScroll.visibility != View.VISIBLE

    private fun lookupSel(kind: Int) {
        val a = minOf(editor.selectionStart, editor.selectionEnd); val b = maxOf(editor.selectionStart, editor.selectionEnd)
        if (a < 0 || a >= b) { toast("Pilih teks dulu"); return }
        if (!EpubCore.available) { toast("Modul Rust tidak termuat"); return }
        val text = editor.text.substring(a, b)
        val lang = htmlCore.guessLang(editor.text.toString()) ?: "id"
        val url = htmlCore.lookupUrl(kind, text, lang) ?: return
        startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("url", url))
    }

    private val hist = ArrayList<CharSequence>()
    private var hi = -1
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { snap(); updateStatus() }

    private var imgTapHandled = false
    private var gFont = ""   // nama font Google yang dipakai bila rFont == 9
    private val gfCache = HashMap<String, Typeface>()
    private var rMar = 1        // margin: 0 sempit, 1 normal, 2 lebar
    private var rPara = 0.45f   // tinggi baris pemisah antar paragraf (kali ukuran huruf); 0.45 = bawaan
    private var rLetter = 0f    // tambahan jarak antar huruf (em)
    private var rWord = 0f      // tambahan jarak antar kata (em)
    private var appliedPara = -1f
    private var appliedLetter = -1f
    private var appliedWordPx = -1f
    private var rAuto = 0       // tema otomatis: 0 mati, 1 ikut sistem, 2 ikut jam (18:00-06:00)
    private var rBright = -1f   // kecerahan layar: -1 = ikut sistem
    private var rBars = 0       // bilah atas/bawah: 0 ketuk saja, 1 ketuk + scroll naik, 2 selalu tampil
    private val night by lazy { (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES }
    // warna aplikasi mengikuti desain (tema bacaan: putih/sepia/gelap) yang dipilih
    private fun pal() = AppStyle.palette(night, AppStyle.effTheme(rTheme, rAuto, night))
    private val cBg get() = pal().bg
    private val cFg get() = pal().fg
    private val sch get() = pal().s   // skema warna Material Design 3 yang sedang berlaku
    private val cSub get() = pal().sub
    private val maxW get() = resources.displayMetrics.widthPixels - dp(44)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private val PX_MIN = 6
    private val BAR_PAD = 11   // padding ikon bilah bawah (beranda dan dalam cerita): makin besar, ikon makin kecil
    private val BAR_H = 40     // tinggi baris navigasi bab (dp); sebelumnya 48
    private val EMPH = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)             // M3 emphasized (masuk)
    private val EMPH_OUT = android.view.animation.PathInterpolator(0.3f, 0f, 0.8f, 0.15f)    // M3 emphasized accelerate (keluar)
    private val PX_MAX = 400

    // file dibuka dari aplikasi file manager -> alamatnya content://media/..., izin tulisnya mudah hilang (Android 11+).
    // Jalan keluarnya: minta izin tulis lewat dialog resmi sistem (MediaStore.createWriteRequest), lalu ulangi simpan.
    private var pendingWrite: Uri? = null
    private val touched = HashSet<String>()      // bab EPUB yang diubah pada sesi ini (untuk pemeriksaan sebelum simpan)
    private var lastBackup = 0L
    private var backupKey = ""
    private var pendingOff = -1                  // posisi (karakter) yang akan di-scroll setelah bab tampil
    private var writeAsked = false
    private val writeReq = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val u = pendingWrite; pendingWrite = null
        try { if (r.resultCode == RESULT_OK && u != null) writeTo(u, false) else toast("Izin tulis tidak diberikan") }
        finally { writeAsked = false }
    }

    // minta izin baca+TULIS yang bisa dipertahankan; tanpa ini izin tulis dari pemilih file bisa hilang (simpan ke-2 gagal)
    private val openDoc = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
            super.createIntent(context, input).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }) { it?.let(::openUri) }
    private val toolsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.data?.getStringExtra("saved") != null) menuCloseInstant()   // hasil dibuka di layar utama: menu ditutup; kalau hanya back, menu tetap di halaman Alat
        r.data?.getStringExtra("saved")?.let { sv ->
            val og = r.data?.getStringExtra("orig")
            undoPair = if (og != null) Uri.parse(og) to Uri.parse(sv) else null
            openUri(Uri.parse(sv))
        }
    }

    /** Buka layar Alat dengan gerak geser: layar ini bergeser sedikit ke kiri (paralaks), layar Alat masuk dari kanan. */
    private var toolsLaunched = false
    private fun launchTools(i: Intent) {
        toolsLaunched = true
        toolsLauncher.launch(i)
        // Alat EPUB tampil sebagai dialog (memudar di tempat); layar lain tetap bergeser
        val asDialog = i.component?.className == ToolsActivity::class.java.name && (i.getStringExtra("mode") ?: "tools") == "tools"
        @Suppress("DEPRECATION") if (asDialog) overridePendingTransition(R.anim.dlg_center_in, R.anim.dlg_none)
        else overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left)
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { it?.let(::insertImage) }
    private val saveAs = registerForActivityResult(CreateDocByName()) { it?.let { u -> writeTo(u, true) } }
    private var pendingImg: ByteArray? = null
    private val saveImg = registerForActivityResult(ActivityResultContracts.CreateDocument("image/*")) { u ->
        val d = pendingImg; pendingImg = null
        if (u != null && d != null) {
            try { contentResolver.openOutputStream(u)?.use { it.write(d) }; toast("Gambar tersimpan") } catch (e: Throwable) { toast("Gagal menyimpan gambar") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // bersihkan gambar/video yang sudah telanjur masuk rak
        lst("l").let { l -> val books = l.filter { !isMedia(it.substringAfter('\t')) }; if (books.size != l.size) putLst("l", books) }
        // Pengenalan + izin akses file: tampil sekali, hanya saat aplikasi dibuka dari ikon (bukan saat membuka file dari luar)
        if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN && !getSharedPreferences("s", 0).getBoolean("intro_done", false))
            startActivity(Intent(this, IntroActivity::class.java))
        Lang.load(this)
        AppStyle.loadScales(this)   // skala huruf dan ikon pilihan pengguna
        run {
        val sp = getSharedPreferences("s", 0)
        val dp0 = getSharedPreferences("d", 0)
        // standar tombol volume sekarang "Ganti halaman": nilai lama yang tersimpan dihapus sekali supaya standar baru berlaku
        if (!sp.getBoolean("volMig1", false)) sp.edit().remove("volkeys").putBoolean("volMig1", true).apply()
        rFont = sp.getInt("font", dp0.getInt("font", 3)); rJust = sp.getInt("just", dp0.getInt("just", 0)); rTheme = sp.getInt("theme", dp0.getInt("theme", 0))
        rLs = sp.getFloat("ls", dp0.getFloat("ls", 1.5f)); fontSize = sp.getFloat("size2", dp0.getFloat("size", 16f)); fastOn = sp.getBoolean("fast", true); volKeys = sp.getBoolean("volkeys", true)
        gFont = sp.getString("gfont", "") ?: ""
        // pengaturan teks dan tampilan sekarang satu untuk semua buku: sisa pengaturan per buku dari versi lama dibuang
        getSharedPreferences("bs", 0).takeIf { it.all.isNotEmpty() }?.edit()?.clear()?.apply()
        rPara = sp.getFloat("para", dp0.getFloat("para", 0.45f)); rLetter = sp.getFloat("letter", dp0.getFloat("letter", 0f)); rWord = sp.getFloat("word", dp0.getFloat("word", 0f))
        rMar = sp.getInt("mar", dp0.getInt("mar", 1)); rAuto = sp.getInt("auto", 0); rBright = sp.getFloat("bright", -1f); rBars = sp.getInt("bars", 0); rCols = sp.getInt("cols", 0)
        }
        window.statusBarColor = sch.surfaceContainer
        if (!pal().dark) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        SystemNav.transparent(window, pal().dark)
        buildUi()
        AppStyle.watch(this, window.decorView)
        WpWatch.schedule(this)
        UpdateCheck.schedule(this)
        topUpIcons()
        keys = editor.keyListener
        editor.customSelectionActionModeCallback = object : android.view.ActionMode.Callback {
            override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean { menu.add(0, 9001, 0, "Sorot"); menu.add(0, 9002, 1, "Catatan")
                menu.add(0, 9003, 2, "Kamus"); menu.add(0, 9004, 3, "Wikipedia"); menu.add(0, 9005, 4, "Terjemahkan"); menu.add(0, 9006, 5, "X-Ray"); return true }
            override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean = false
            override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean {
                if (item.itemId == 9001) { highlightSel(); mode.finish(); return true }
                if (item.itemId == 9002) { noteSel(); mode.finish(); return true }
                if (item.itemId == 9006) { xray(); mode.finish(); return true }
                if (item.itemId in 9003..9005) { lookupSel(item.itemId - 9003); mode.finish(); return true }
                return false
            }
            override fun onDestroyActionMode(mode: android.view.ActionMode) {}
        }
        applyBrightness()
        applyReader()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (menuPanel != null) { menuBack(); return }
                if (bTree != null && homeScroll.visibility == View.VISIBLE) { browseUp(); return }
                if (openGroup != null && groupBy.isNotEmpty() && homeScroll.visibility == View.VISIBLE) { closeGroup(); return }
                if (dirty || epubDirty) FBuilder(this@MainActivity) { pal() }.setTitle("Perubahan belum disimpan")
                    .setPositiveButton("Simpan") { _, _ -> save() }
                    .setNeutralButton("Buang") { _, _ -> clearDraft(currentUri); dirty = false; epubDirty = false; leaveReader() }
                    .setNegativeButton("Batal", null).show()
                else if (homeScroll.visibility != View.VISIBLE) leaveReader() else if (BrowserActivity.alive) finishAffinity() else finish()
            }
        })
        incomingUri(intent).let { iu ->
            if (iu != null && intent?.action != Intent.ACTION_SEND) extUri = iu
            launchUri = iu
            if (iu != null) {
                // dibuka dari luar: bilah bawaan (menu editor) disembunyikan sejak awal sampai file siap, supaya tidak sempat berkedip
                topBox.alpha = 0f; bottomBox.alpha = 0f
                openUri(iu)
            } else goHome()
        }
    }

    // ---------- UI ----------
    private val accent get() = pal().accent
    private val cLine get() = pal().line

    private fun iconDrawable(name: String, col: Int): Drawable = AppIcons.drawable(this, name, col)

    private fun setIcon(v: ImageView, name: String, col: Int = sch.onSurfaceVariant) = AppIcons.set(this, v, name, col)

    /** Pasang ulang semua ikon di pohon tampilan (setelah paket ikon diganti); sampul buku (bitmap) dilewati. */
    private fun refreshIcons(v: View?) = AppIcons.refresh(this, v, cFg)

    /** Paket ikon lama belum punya ikon-ikon baru (panah, tutup, dll): lengkapi di latar belakang, lalu pasang ulang. */
    private fun topUpIcons() {
        if (IconPacks.pendingKeys(this).isEmpty()) return
        thread { if (IconPacks.topUp(this)) runOnUiThread { refreshIcons(window.decorView) } }
    }

    /** Ikon kecil di samping teks. */
    private fun withIcon(tv: TextView, name: String, col: Int = cFg, size: Int = 16, gap: Int = 8, right: Boolean = false) =
        AppIcons.withIcon(this, tv, name, col, size, gap, right)

    private fun ripple(v: View) {
        val tv = TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        v.setBackgroundResource(tv.resourceId)
    }

    private fun icon(name: String, pad: Int = 11, f: () -> Unit) = ImageView(this).apply {
        setIcon(this, name); setPadding(dp(pad), dp(pad), dp(pad), dp(pad)); Ed.icon(this, sch)   // tombol ikon M3: lingkaran state layer saat ditekan
        setOnClickListener { f() }; layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    private fun tb(t: String, color: Int, f: () -> Unit) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.TitleMedium, color); textSize = M3.ui(16f); gravity = Gravity.CENTER
        setPadding(dp(14), dp(10), dp(14), dp(10)); Ed.text(this, sch); setOnClickListener { f() }
    }

    /** Teks keterangan: Roboto, kalimat biasa (bukan huruf kapital), tidak lebih kecil dari 12sp. */
    private fun meta(tv: TextView, sp: Float, spacing: Float) { tv.typeface = Typeface.SANS_SERIF; tv.textSize = M3.ui(maxOf(sp, 12f)); tv.letterSpacing = minOf(spacing, 0.03f) }
    /** Huruf Roboto Medium (judul baris dan judul kecil M3). */
    private fun semibold() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    /** Judul bagian: Title Large M3, tanpa garis pemisah. */
    private fun sectionHead(t: String) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.TitleLarge, cFg)
        setPadding(dp(4), dp(8), 0, dp(8))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
    }

    private fun <T : CompoundButton> T.themed(radio: Boolean): T { Themed.style(this, sch, radio); return this }

    /** Kolom isian bertema (sudut membulat, hint kontras, garis hijau saat fokus); [side] = jarak kiri-kanan dp. */
    private fun <T : EditText> T.field(side: Int = 0): T {
        Themed.field(this, pal())
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(side), dp(4), dp(side), dp(4)) }
        return this
    }

    /** Assist chip M3 (sudut 8dp, garis tipis) untuk jenis berkas. */
    private fun chip(t: String) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.LabelMedium, sch.onSurfaceVariant); setPadding(dp(14), dp(5), dp(14), dp(5))
        Ed.chip(this, sch)   // bentuk pil (radius penuh)
    }

    /** Tombol M3 berbentuk pil, tinggi 40dp: utama = filled (primary), lainnya = outlined. [sp], [vpad], [radius] dipertahankan demi kompatibilitas. */
    @Suppress("UNUSED_PARAMETER")
    private fun abtn(t: String, filled: Boolean, sp: Float = 13f, vpad: Int = 16, radius: Int = 0, vgap: Int = 0, f: () -> Unit) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.LabelLarge); gravity = Gravity.CENTER
        minHeight = dp(40); setPadding(dp(16), dp(10), dp(16), dp(10))
        if (filled) { Ed.filled(this, sch); setTextColor(sch.onPrimary) } else { Ed.outlined(this, sch); setTextColor(sch.primary) }
        setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(vgap), dp(3), dp(vgap)) }
    }

    /** Tombol bersegmen M3 (pilihan satu dari beberapa): terpilih = secondaryContainer (tanpa centang), lainnya = garis tepi. */
    private fun seg(t: String, selected: Boolean, vgap: Int = 3, f: () -> Unit) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.LabelLarge); gravity = Gravity.CENTER
        minHeight = dp(40); setPadding(dp(12), dp(10), dp(12), dp(10)); maxLines = 2
        Ed.segment(this, sch, selected)
        setTextColor(if (selected) sch.onSecondaryContainer else sch.onSurface)
        setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(vgap), dp(3), dp(vgap)) }
    }

    private fun row(ic: String, name: String, sub: String, ch: String, onLong: (() -> Unit)? = null, cover: String? = null, onClick: () -> Unit): View {
        val withCover = cover != null && name.substringAfterLast('.', "").lowercase() == "epub"
        val tile = RoundImageView(this).apply {
            setIcon(this, ic, sch.onSecondaryContainer); setPadding(dp(12), dp(12), dp(12), dp(12))
            Ed.iconTile(this, sch); Ed.clip(this, 12f)
            layoutParams = if (withCover) LinearLayout.LayoutParams(dp(58), dp(78)) else LinearLayout.LayoutParams(dp(52), dp(52))
        }
        if (withCover) { val ck = keyOf(Uri.parse(cover)); tile.tag = ck; loadCover(cover!!, ck, tile) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0)
            addView(TextView(context).apply { text = name; M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSurface); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (sub.isNotEmpty()) addView(TextView(context).apply { text = sub; M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(12), dp(8))
            addView(tile); addView(col, LinearLayout.LayoutParams(0, -2, 1f)); addView(chip(ch))
            Ed.row(this, sch)   // tiap berkas = satu item daftar M3 (state layer saat ditekan)
            setOnClickListener { onClick() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = Ed.backdrop(sch) }
        title = TextView(this).apply { M3.Type.apply(this, M3.Type.R.TitleLarge, cFg); textSize = M3.ui(20f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; includeFontPadding = false; setPadding(dp(16), 0, dp(8), 0) }
        btnFav = icon("star", BAR_PAD) { toggleFav() }
        btnSave = icon("save", BAR_PAD) { askSave() }
        btnMode = icon("edit", BAR_PAD) { setEditing(!editing) }
        title.setOnClickListener { showFullTitle() }
        val top = PillBarLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            pillColor = sch.secondaryContainer   // kapsul penanda dan lingkaran tekan, sama seperti bilah bawah
            pressColor = (sch.onSurface and 0x00FFFFFF) or 0x2E000000
            addView(title, LinearLayout.LayoutParams(0, dp(56), 1f))
        }
        // bilah atas: judul di kiri, lalu menu per kelompok, hapus file ini, dan tempat sampah (hanya saat ada file terbuka)
        topTools.clear()
        fun topIcon(name: String, label: String, f: () -> Unit) {
            val v = icon(name) { f() }.apply { contentDescription = label; tooltipText = label; visibility = View.GONE }
            topTools.add(v)
            top.addView(v, LinearLayout.LayoutParams(dp(38), dp(48)))
            top.track(v)
        }
        topIcon("file", "Berkas") { menu("Berkas") }
        topIcon("list", "Bacaan") { menu("Bacaan") }
        topIcon("book", "Buku EPUB") { menu("Buku EPUB") }
        topIcon("layers", "Alat") { menu("Alat") }
        topIcon("trash", "Hapus file ini (ke tempat sampah)…") { if (currentUri != null) menuAction(33) else toast("Tidak tersedia untuk file ini") }
        (topTools.last() as? ImageView)?.setColorFilter(sch.error)
        topIcon("folder", "Tempat sampah…") { menuAction(32) }
        // cari, penanda, sorotan, dan bacakan: di bilah bawah
        readTools = listOf(Triple("search", "Cari & ganti", 4), Triple("bookmark", "Penanda halaman", 12),
                Triple("highlight", "Sorotan", 13), Triple("volume", "Bacakan", 35)).map { (name, label, id) ->
            icon(name, BAR_PAD) { menuAction(id) }.apply { contentDescription = label; tooltipText = label; visibility = View.GONE }
        }
        // semua menu/aksi ditaruh di bawah (satu baris rata, di atas bilah navigasi)
        val actions = PillBarLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))   // ruang atas dan bawah sama besar
            pillColor = sch.secondaryContainer   // kapsul penanda yang melar berpindah ke ikon yang diketuk
            pressColor = (sch.onSurface and 0x00FFFFFF) or 0x2E000000
            homeNavIcons = listOf(
                icon("search", BAR_PAD) { allBooksSearchDialog() }, icon("chart", BAR_PAD) { statsDialog() },
                icon("history", BAR_PAD) { autoBackupDialog() }, icon("trash", BAR_PAD) { trashDialog() })
            listOf(btnFav, btnMode).plus(readTools).plus(homeNavIcons).plus(listOf(icon("type", BAR_PAD) { readerDialog() }, btnSave)).forEach { addView(it, LinearLayout.LayoutParams(0, dp(BAR_H + 2), 1f)); track(it) }
        }

        makeMovable(top, "order_top", topTools.zip(listOf("file", "read", "book", "tools", "delete", "trash")))
        // urutan bawaan. Membaca: bintang, suara, markah, sorotan, cari, edit, simpan, teks. Beranda: sampah, cadangan, statistik, cari, teks.
        val (search, mark, light, speak) = readTools
        val (hSearch, hStats, hBackup, hTrash) = homeNavIcons
        makeMovable(actions, "order_bottom2", listOf(btnFav to "fav", speak to "speak", mark to "bookmark", light to "highlight",
            search to "search", btnMode to "mode", btnSave to "save", hTrash to "h_trash", hBackup to "h_backup",
            hStats to "h_stats", hSearch to "h_search", actions.getChildAt(actions.childCount - 2) to "type"))

        editor = object : EditText(this) {
            override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                super.onSelectionChanged(selStart, selEnd)
                if (::sizeChip.isInitialized) refreshSizeChip()
                if (fmtMarks.isNotEmpty()) queueFmtState()
            }
            override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
                // ketukan sungguhan (bukan geseran menggulir): sejak ini tanda format mengikuti kursor
                if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) { fmtTouched = true; queueFmtState() }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            tag = "keepFont"   // isi bacaan memakai font bacaan sendiri
            background = null; gravity = Gravity.TOP
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    headRec = emptyList()
                    if (loading || restoring) return
                    val t = s as? Spanned ?: return
                    val recs = ArrayList<HeadRec>()
                    for (h in t.getSpans(maxOf(0, a - 1), minOf(t.length, a + b + 1), RelativeSizeSpan::class.java)) {
                        if (h.sizeChange < 1.1f) continue
                        val hs = t.getSpanStart(h); val he = t.getSpanEnd(h)
                        recs.add(HeadRec(h, hs, he, t.getSpanFlags(h)))
                        t.getSpans(hs, he, StyleSpan::class.java).filter { t.getSpanStart(it) == hs && t.getSpanEnd(it) == he }
                            .forEach { recs.add(HeadRec(it, hs, he, t.getSpanFlags(it))) }
                    }
                    headRec = recs; recStart = a; recCount = b; recAfter = c
                }
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (loading || restoring) return
                    if (editing && s != null) syncGapSpans(s, recStart, recAfter)
                    if (s != null && headRec.isNotEmpty()) {
                        // teks yang diketik di dalam/akhir judul ikut ukuran judul; Enter tidak ikut membesarkan baris baru
                        val ins = if (recAfter > 0 && recStart + recAfter <= s.length) s.subSequence(recStart, recStart + recAfter).toString() else ""
                        val nl = ins.indexOf('\n')
                        for (r in headRec) {
                            if (recStart < r.s || recStart + recCount > r.e) continue
                            var ne = r.e + (recAfter - recCount)
                            if (nl >= 0) ne = recStart + nl
                            ne = ne.coerceAtMost(s.length)
                            if (ne > r.s) s.setSpan(r.span, r.s, ne, r.f)
                        }
                        headRec = emptyList()
                    }
                    dirty = true; setTitle2(); if (selImage != null) hideDel()
                    handler.removeCallbacks(tick); handler.postDelayed(tick, 500)
                    handler.removeCallbacks(draftTick); handler.postDelayed(draftTick, 3000)
                }
            })
        }
        val sd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var from = 0f
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean { from = fontSize; return pinchOn() }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                fontSize = try { htmlCore.zoomPinch(fontSize, d.scaleFactor) } catch (e: Throwable) { fontSize }
                applyReader(false); return true
            }
            override fun onScaleEnd(d: ScaleGestureDetector) { applyReader(); if (abs(fontSize - from) >= 0.5f) zoomNotice() }
        })
        swipeGd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || swipeMulti || scaleSd.isInProgress || !epub) return false
                val dx = e2.x - e1.x; val dy = e2.y - e1.y
                if (abs(dx) > dp(40) && abs(dx) > abs(dy) * 1.5f && abs(vx) > abs(vy)) { swipeNav(if (dx < 0) 1 else -1); return true }
                return false
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (imgTapHandled) { imgTapHandled = false; return false }; if (rBars != 2) barsShow(barsHidden); return false }
        })
        scaleSd = sd
        val tapGd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                imgTapHandled = false
                if (editing) pickImageAt(e.x, e.y)
                else {
                    val im = imageSpanAt(e.x, e.y)
                    val t = editor.text as? Spanned
                    val isLink = im != null && t != null && t.getSpans(t.getSpanStart(im), t.getSpanEnd(im), URLSpan::class.java).isNotEmpty()
                    if (im != null && !isLink) { imgTapHandled = true; showImageViewer(im) } else openLinkAt(e.x, e.y)
                }
                return false
            }
            // tahan gambar di mode baca -> tawarkan simpan gambar
            override fun onLongPress(e: MotionEvent) { if (!editing) imageSpanAt(e.x, e.y)?.let { askSaveImage(it) } }
        })
        editor.setOnTouchListener { _, ev -> sd.onTouchEvent(ev); tapGd.onTouchEvent(ev); sd.isInProgress }
        val editorBox = FrameLayout(this).apply { addView(editor, FrameLayout.LayoutParams(-1, -2)) }
        delBtn = ImageView(this).apply {
            setIcon(this, "close", sch.onErrorContainer); setPadding(dp(9), dp(9), dp(9), dp(9)); visibility = View.GONE
            Ed.iconDanger(this, sch)
            setOnClickListener { deleteSelectedImage() }
        }
        editorBox.addView(delBtn, FrameLayout.LayoutParams(dp(36), dp(36)))
        textScroll = object : ScrollView(this) { override fun fling(velocityY: Int) = super.fling((velocityY * ScrollTune.FLING).toInt()) }.apply { addView(editorBox); isVerticalScrollBarEnabled = false }
        Lang.skip(textScroll)
        textScroll.setOnScrollChangeListener { _, _, y, _, oy ->
            if (!editing && rBars != 2 && !barsAfterEdit) { val dy = y - oy; if (dy > 6) barsShow(false) else if (dy < -6 && rBars == 1) barsShow(true) }   // rBars 0: bilah hanya muncul lewat ketukan
            updateFast(true)
            if (::colView.isInitialized && colView.visibility == View.VISIBLE && !colSelf) colView.setPageForOffset(curOffset())
            trackProgress()
            countWords(y - oy)
        }
        textScroll.viewTreeObserver.addOnGlobalLayoutListener {
            // editor selalu setinggi layar: mengetuk bagian kosong di bawah teks (mis. file baru) tetap memasang kursor
            if (textScroll.height > 0 && editor.minHeight != textScroll.height) editor.minHeight = textScroll.height
            updateFast(); updateColumns()
        }
        imageView = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        info = InfoView(this).apply { setPadding(dp(24), dp(24), dp(24), dp(24)); M3.Type.apply(this, M3.Type.R.BodyLarge, cFg) }
        homeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24)) }
        homeScroll = FastScrollView(this).apply { addView(homeBox) }   // beranda: scroll cepat (daftar file bisa sangat panjang)

        val frame = FrameLayout(this)
        listOf(textScroll, imageView, info, homeScroll).forEach {
            frame.addView(it, FrameLayout.LayoutParams(-1, -1).apply { if (it !== textScroll) topMargin = dp(56) })
        }
        // mode dua kolom (layar lebar / landscape): menutupi textScroll, yang tetap menyimpan posisi dan progres
        colView = BookColumnsView(this).apply {
            visibility = View.INVISIBLE   // bukan GONE: harus tetap di-layout supaya punya lebar/tinggi
            onTap = { if (rBars != 2) barsShow(barsHidden) }
            onEdge = { d -> colChapterTransition(d, d < 0) }   // mundur melewati halaman pertama: mendarat di halaman terakhir bab sebelumnya
            onTurn = { d ->
                colSyncToScroll()
                if (rBars != 2 && !barsAfterEdit) barsShow(false)
                if (d > 0) { val w = (if (epub && chWords.size == chapters.size && chIdx in chWords.indices) chWords[chIdx] else editor.length() / 6); ReadStats.addWords(this@MainActivity, w / pageCount().coerceAtLeast(1)) }
                trackProgress()
            }
            onLink = { span ->
                if (span is URLSpan) {
                    val t = editor.text
                    val a = t.getSpanStart(span); val b = t.getSpanEnd(span)
                    followLink(span.url ?: "", if (a >= 0 && b > a) t.substring(a, b) else "")
                } else span.onClick(editor)
            }   // sama seperti mode satu kolom: dialog konfirmasi / loncat antar-bab
        }
        frame.addView(colView, FrameLayout.LayoutParams(-1, -1))

        val fc = cFg
        fmtMarks.clear()
        val fmt = LinearLayout(this).apply {
            addView(icon("undo") { undo() }); addView(icon("redo") { redo() })
            addView(tb("B", fc) { toggle("b") }.apply { setTypeface(Typeface.SANS_SERIF, Typeface.BOLD) }.also { fmtMarks.add("b" to it) })
            addView(tb("I", fc) { toggle("i") }.apply { setTypeface(Typeface.SANS_SERIF, Typeface.ITALIC) }.also { fmtMarks.add("i" to it) })
            addView(tb("U", fc) { toggle("u") }.apply { paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG }.also { fmtMarks.add("u" to it) })
            addView(tb("S", fc) { toggle("s") }.apply { paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG }.also { fmtMarks.add("s" to it) })
            addView(tb("A−", fc) { stepSel(-2) })
            sizeChip = tb("— px", fc) { sizeDialog() }.apply {
                textSize = M3.ui(12f); minWidth = dp(64)
                Ed.chip(this, sch)
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_VERTICAL; setMargins(dp(2), 0, dp(2), 0) }
            }
            addView(sizeChip)
            addView(tb("A+", fc) { stepSel(2) })
            addView(icon("image") { pickImage.launch("image/*") }); addView(icon("search") { findDialog() })
            addView(icon("align_l") { alignSel("left") }.also { fmtMarks.add("left" to it) }); addView(icon("align_c") { alignSel("center") }.also { fmtMarks.add("center" to it) })
            addView(icon("align_r") { alignSel("right") }.also { fmtMarks.add("right" to it) }); addView(icon("align_j") { alignSel("justify") }.also { fmtMarks.add("justify" to it) })
            addView(tb("Link", fc) { linkSel() }.also { fmtMarks.add("link" to it) })
        }
        // rapikan bilah editor: semua tombol satu tinggi dan sejajar di tengah (tanpa perataan garis dasar teks)
        fmt.isBaselineAligned = false
        fmt.gravity = Gravity.CENTER_VERTICAL
        fmt.setPadding(dp(4), 0, dp(4), 0)
        for (i in 0 until fmt.childCount) {
            val v = fmt.getChildAt(i)
            if (v !is TextView) {
                v.setPadding(dp(9), dp(9), dp(9), dp(9))
                v.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { gravity = Gravity.CENTER_VERTICAL; setMargins(dp(4), dp(4), dp(4), dp(4)) }
                continue
            }
            v.gravity = Gravity.CENTER; v.includeFontPadding = false
            v.minHeight = 0; v.minimumHeight = 0
            val chip = v === sizeChip
            if (!chip) { v.minWidth = dp(40); v.minimumWidth = dp(40) }
            v.setPadding(dp(if (chip) 12 else 8), 0, dp(if (chip) 12 else 8), 0)
            v.layoutParams = LinearLayout.LayoutParams(-2, dp(if (chip) 36 else 40)).apply { gravity = Gravity.CENTER_VERTICAL; setMargins(dp(4), dp(4), dp(4), dp(4)) }
        }
        fmtBar = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(fmt) }

        pageLabel = TextView(this).apply {
            M3.Type.apply(this, M3.Type.R.LabelLarge, cFg); maxLines = 1
            gravity = Gravity.CENTER; includeFontPadding = false; minHeight = dp(BAR_H)
        }
        navBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            // tinggi sama (44dp) + teks di tengah vertikal + tanpa padding font ekstra, supaya panah sejajar dengan label "Bab x / y"
            // panah dan menu daftar isi memakai paket ikon yang dipilih
            fun navIc(name: String, f: () -> Unit) = icon(name, 7, f)
            fun col(v: View?) = addView(FrameLayout(context).apply {
                if (v != null) addView(v, FrameLayout.LayoutParams(if (v === pageLabel) -2 else dp(44), dp(BAR_H), Gravity.CENTER))
            }, LinearLayout.LayoutParams(0, dp(BAR_H), if (v === pageLabel) 2f else 1f))
            col(null); col(navIc("circle_l") { swipeNav(-1) }); col(pageLabel)
            col(navIc("circle_r") { swipeNav(1) }); col(navIc("menu") { tocDialog() })
        }
        status = TextView(this).apply { M3.Type.apply(this, M3.Type.R.LabelMedium, sch.onSurfaceVariant); setPadding(dp(16), 0, dp(16), dp(3)); setOnClickListener { if (textScroll.visibility == View.VISIBLE) statsDialog() } }

        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        bottomBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(fmtBar); addView(navBar); addView(actions); addView(status)
            // bilah bawah M3: surfaceContainer (elevasi tonal), tanpa garis pemisah
            background = Ed.bar(sch, this, false)
        }
        frame.addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        topBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(top)
            background = Ed.bar(sch, this, true)   // bilah atas M3: surfaceContainer
        }
        frame.addView(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        // bilah yang disembunyikan harus tetap keluar layar walau tingginya berubah (isi/huruf berubah, layout belum selesai)
        // (animasi yang sedang jalan dibatalkan dulu, kalau tidak ia berakhir di posisi lama yang dihitung dari tinggi lama)
        bottomBox.addOnLayoutChangeListener { v, _, t, _, b, _, ot, _, ob ->
            if (barsHidden && (b - t) != (ob - ot)) { v.animate().cancel(); v.translationY = (b - t).toFloat() }
            if ((b - t) != (ob - ot)) v.post { updateEditorInsets() }   // tinggi bilah berubah (mode edit / navigasi bab): sesuaikan area teks
        }
        topBox.addOnLayoutChangeListener { v, _, t, _, b, _, ot, _, ob -> if (barsHidden && (b - t) != (ob - ot)) { v.animate().cancel(); v.translationY = -(b - t).toFloat() } }
        fastBar = View(this).apply {
            visibility = View.GONE
            background = android.graphics.drawable.InsetDrawable(
                GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = dp(3).toFloat(); setColor(M3.layer(sch.onSurfaceVariant, 0.7f)) },   // pegangan bulat (lebar tampak 6dp)
                dp(28), 0, dp(6), 0)
            setOnTouchListener { v, ev ->
                if (fastMetrics() == null) return@setOnTouchListener false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { fastDrag = true; v.removeCallbacks(fastHide); v.animate().cancel(); v.alpha = 1f; v.parent.requestDisallowInterceptTouchEvent(true); true }
                    MotionEvent.ACTION_MOVE -> {
                        val parent = v.parent as View
                        val loc = IntArray(2); parent.getLocationOnScreen(loc)
                        val topM = dp(64); val botM = dp(80)
                        val track = (parent.height - topM - botM - v.height).coerceAtLeast(1)
                        val frac = ((ev.rawY - loc[1] - topM - v.height / 2f) / track).coerceIn(0f, 1f)
                        val range = (fastMetrics()?.second ?: 0).coerceAtLeast(0)
                        fastScrollTo((range * frac).toInt())
                        v.translationY = topM + track * frac
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { fastDrag = false; v.removeCallbacks(fastHide); v.postDelayed(fastHide, 2000); true }
                    else -> true
                }
            }
        }
        frame.addView(fastBar, FrameLayout.LayoutParams(dp(40), dp(72), Gravity.END or Gravity.TOP))
        readerFrame = frame
        menuHost = FrameLayout(this).apply { fitsSystemWindows = true; background = Ed.backdrop(sch); addView(root, FrameLayout.LayoutParams(-1, -1)) }   // host menerima inset sistem untuk layar utama dan panel menu
        setContentView(menuHost)
        nightView = NightFilter.attach(window, this)
    }

    // ---------- scroll cepat (pegangan seret di tepi kanan) ----------
    private fun fastTarget(): ScrollView? = when {
        textScroll.visibility == View.VISIBLE -> textScroll
        else -> null
    }

    /** (posisi scroll, jarak scroll total, tinggi layar tampilan) untuk teks bacaan; null bila tidak ada. */
    @Suppress("DEPRECATION")
    private fun fastMetrics(): Triple<Int, Int, Int>? {
        val sv = fastTarget()
        if (sv != null) {
            val content = sv.getChildAt(0) ?: return null
            return Triple(sv.scrollY, content.height - sv.height, sv.height)
        }
        return null
    }

    private fun fastScrollTo(y: Int) {
        val sv = fastTarget()
        sv?.scrollTo(0, y)
    }

    // pegangan hanya muncul saat dokumen panjang sedang di-scroll, lalu memudar sendiri setelah diam ±2 detik
    private val fastHide = Runnable {
        if (::fastBar.isInitialized && !fastDrag)
            fastBar.animate().alpha(0f).setDuration(300).withEndAction { if (!fastDrag) fastBar.visibility = View.GONE }.start()
    }

    private fun updateFast(poke: Boolean = false) {
        if (!::fastBar.isInitialized) return
        val m = fastMetrics()
        if (!fastOn || m == null) { fastBar.visibility = View.GONE; return }
        val (scrollY, range, h) = m
        if (h <= 0 || range <= 0) { fastBar.visibility = View.GONE; return }
        if (poke) {
            fastBar.animate().cancel(); fastBar.alpha = 1f; fastBar.visibility = View.VISIBLE
            fastBar.removeCallbacks(fastHide)
            if (!fastDrag) fastBar.postDelayed(fastHide, 2000)
        }
        if (fastBar.visibility != View.VISIBLE || fastDrag) return
        val parent = (fastBar.parent as? View) ?: return
        val topM = dp(64); val botM = dp(80)
        val track = (parent.height - topM - botM - fastBar.height).coerceAtLeast(1)
        val frac = (scrollY.toFloat() / range).coerceIn(0f, 1f)
        fastBar.translationY = topM + track * frac
    }

    /** Tema yang benar-benar dipakai: bila otomatis, malam -> gelap, siang -> Putih/Sepia pilihan (Gelap dianggap Putih). */
    private fun googleTypeface(): Typeface? {
        if (gFont.isEmpty()) return null
        gfCache[gFont]?.let { return it }
        return GoogleFonts.typeface(this, gFont)?.also { gfCache[gFont] = it }
    }

    private fun useSysGoogleFont(name: String) {
        AppStyle.setSysFont(this, 9, name)
        AppStyle.apply(this, window.decorView)
        readerDialog()
    }

    private fun useGoogleFont(name: String) {
        gFont = name; rFont = 9
        AppStyle.reset()
        applyReader()
        readerDialog()
    }

    /** Unduh font dari Google Fonts (perlu internet, hanya sekali), lalu pakai sebagai font bacaan. */
    private fun iconPackDialog() {
        // dialog "Teks dan tampilan" (kalau dari sana) dibiarkan terbuka di belakang, jadi back/Tutup kembali ke sana
        val fromReader = dlg?.isShowing == true
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)) }
        box.addView(TextView(this).apply {
            text = "Pilih paket ikon dari icones.js.org (Iconify). Perlu internet hanya saat mengunduh; setelah itu ikon tersimpan di HP dan dipakai offline. Paket lain bisa dipakai dengan mengetik namanya (prefix) di bawah, mis. lucide."
            M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant)
        })
        val et = EditText(this).field().apply { hint = "prefix paket, mis. lucide"; setSingleLine() }
        box.addView(et)
        val status = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(0, dp(6), 0, dp(6)) }
        var d: AlertDialog? = null
        var stale = false   // paket aktif dihapus: dialog di belakang perlu dibuat ulang saat ditutup
        fun use(prefix: String) {
            stale = false
            IconPacks.setActive(this, prefix)
            refreshIcons(window.decorView)
            topUpIcons()
            d?.dismiss()
            if (fromReader) { readerDialog() }   // dibuat ulang agar label "Ikon: …" dan ikonnya ikut yang baru
            toast(if (prefix.isEmpty()) "Ikon bawaan dipakai" else "Paket ikon $prefix dipakai\n" + IconPacks.license(this, prefix))
        }
        fun fetchAndUse(raw: String) {
            val pf = IconPacks.clean(raw)
            if (pf.isEmpty()) { status.text = "Isi nama paket dulu."; return }
            if (pf in IconPacks.installed(this)) { use(pf); return }
            status.text = "Mengunduh ikon $pf…"
            thread {
                val err = IconPacks.download(this, pf)
                IconPacks.fetchLicenses(this, listOf(pf))
                runOnUiThread { if (err == null) use(pf) else status.text = err }
            }
        }
        box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Unduh & pakai", true) { fetchAndUse(et.text.toString()) }) })
        box.addView(status)
        val listStart = box.childCount
        fun fill() {
        box.removeViews(listStart, box.childCount - listStart)
        val cur = IconPacks.active(this)
        val have = IconPacks.installed(this)
        fun item(label: String, sub: String, on: Boolean, click: () -> Unit, long: (() -> Unit)? = null) = TextView(this).apply {
            text = label + (if (sub.isNotEmpty()) "   · $sub" else "")
            M3.Type.apply(this, M3.Type.R.BodyMedium, cFg); setPadding(dp(16), dp(12), dp(16), dp(12))
            if (on) Ed.rowSelected(this, sch) else Ed.row(this, sch)   // aktif = secondaryContainer
            if (on) withIcon(this, "check", sch.onSecondaryContainer, 16, 10, true)
            if (on) setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { click() }
            if (long != null) setOnLongClickListener { long(); true }
        }
        box.addView(item("Bawaan aplikasi", Lang.t("tanpa unduh", "no download needed"), cur.isEmpty(), { use("") }))
        val rows = HashMap<String, TextView>()
        fun showLicense(prefix: String, row: TextView) {
            val l = IconPacks.license(this, prefix)
            if (l.isNotEmpty() && !row.text.contains(l)) row.append("\n$l")
        }
        IconPacks.featured.forEach { pk ->
            val got = pk.prefix in have
            box.addView(item(pk.label, if (got) "tersimpan" else pk.prefix, cur == pk.prefix, { fetchAndUse(pk.prefix) },
                if (got) ({ val wasOn = IconPacks.active(this) == pk.prefix; confirmDeleteIconPack(pk.prefix) { if (wasOn) stale = fromReader; fill() } }) else null).also { rows[pk.prefix] = it })
        }
        have.filter { h -> IconPacks.featured.none { it.prefix == h } }.forEach { h ->
            box.addView(item(h, "tersimpan", cur == h, { use(h) }, { val wasOn = IconPacks.active(this) == h; confirmDeleteIconPack(h) { if (wasOn) stale = fromReader; fill() } }).also { rows[h] = it })
        }
        rows.forEach { (p, row) -> showLicense(p, row) }
        thread {
            IconPacks.fetchLicenses(this, rows.keys.toList())
            runOnUiThread { rows.forEach { (p, row) -> showLicense(p, row) } }
        }
        box.addView(TextView(this).apply { text = "Tiap paket punya lisensi sendiri. Lisensi CC BY mewajibkan mencantumkan pembuatnya."; M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(8), 0, 0) })
        box.addView(TextView(this).apply { text = "Tahan paket yang sudah tersimpan untuk menghapusnya."; M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(8), 0, 0) })
        Lang.translateNow(box)
        AppStyle.apply(this, box)
        }
        fill()
        d = FBuilder(this) { pal() }.setTitle("Paket ikon").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setNegativeButton("Tutup", null).create().also { it.show() }
        d?.setOnDismissListener { if (stale) { stale = false; readerDialog() } }
    }

    private fun confirmDeleteIconPack(prefix: String, after: () -> Unit) {
        FBuilder(this, AppStyle.MODE_CENTER) { pal() }.setTitle(Lang.t("Hapus paket $prefix?", "Delete pack $prefix?"))
            .setPositiveButton("Hapus") { _, _ ->
                val wasActive = IconPacks.active(this) == prefix
                IconPacks.delete(this, prefix)
                if (wasActive) { IconPacks.setActive(this, ""); refreshIcons(window.decorView) }
                after()
            }.setNegativeButton("Batal", null).show()
    }

    /** [forSystem] true = memilih font SISTEM (menu/dialog/tombol); false = font di dalam cerita. */
    private fun googleFontDialog(forSystem: Boolean = false) {
        fun label(t: String) = TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); setPadding(0, dp(14), 0, dp(6)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(20)) }
        box.addView(TextView(this).apply { text = "Ketik nama font persis seperti di fonts.google.com, lalu unduh. Perlu internet hanya saat mengunduh; setelah itu font tersimpan di HP dan dipakai offline. Huruf tebal dan miring (termasuk tebal+miring) ikut diunduh bila font itu punya; kalau tidak ada, dibuat otomatis dari huruf biasa. Tebal/miring asli butuh Android 10 ke atas."; textSize = M3.ui(13f); setTextColor(sch.onSurfaceVariant) })
        val et = EditText(this).field().apply { hint = "mis. Lora"; setSingleLine(); setText(if (forSystem) AppStyle.sysFont(this@MainActivity).let { if (it.first == 9) it.second else "" } else if (rFont == 9) gFont else "") }
        box.addView(et)
        val status = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(0, dp(6), 0, dp(6)) }
        var gdlg: AlertDialog? = null
        fun doDownload(nm: String) {
            val name = GoogleFonts.clean(nm)
            if (name.isEmpty()) { status.text = "Isi nama font dulu."; return }
            val existing = GoogleFonts.findInstalled(this, name)
            if (existing != null) {
                status.text = "Melengkapi huruf tebal/miring…"
                thread {
                    val got = try { GoogleFonts.ensureVariants(this, existing) } catch (e: Throwable) { false }
                    runOnUiThread { if (got) gfCache.remove(existing); gdlg?.dismiss(); if (forSystem) useSysGoogleFont(existing) else useGoogleFont(existing) }
                }
                return
            }
            status.text = "Mengunduh $name…"
            thread {
                val res = GoogleFonts.download(this, name)
                val err = res.error
                val canon = res.name.ifEmpty { name }
                runOnUiThread {
                    if (err == null) {
                        gfCache.remove(canon); gdlg?.dismiss(); if (forSystem) useSysGoogleFont(canon) else useGoogleFont(canon)
                        val v = GoogleFonts.variantsOf(this, canon).map { c -> when (c) { "b" -> "tebal"; "i" -> "miring"; else -> "tebal+miring" } }
                        toast("Font $canon dipakai" + (if (v.isEmpty()) " (huruf biasa saja)" else " + " + v.joinToString(", ")))
                    }
                    else status.text = err
                }
            }
        }
        box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Unduh & pakai", true) { doDownload(et.text.toString()) }) })
        box.addView(status)
        val have = GoogleFonts.installed(this)
        if (have.isNotEmpty()) {
            box.addView(label("Sudah diunduh (ketuk untuk memakai, tahan untuk menghapus)"))
            have.forEach { f ->
                box.addView(TextView(this).apply {
                    text = f; textSize = M3.ui(16f); setTextColor(cFg); setPadding(dp(8), dp(12), dp(8), dp(12)); Ed.row(this, sch)
                    typeface = GoogleFonts.typeface(this@MainActivity, f) ?: Typeface.DEFAULT
                    setOnClickListener { doDownload(f) }
                    setOnLongClickListener {
                        FBuilder(this@MainActivity, AppStyle.MODE_CENTER) { pal() }.setTitle(Lang.t("Hapus font $f?", "Delete font $f?"))
                            .setPositiveButton("Hapus") { _, _ ->
                                GoogleFonts.delete(this@MainActivity, f); gfCache.remove(f); AppStyle.reset()
                                if (gFont == f) { gFont = ""; if (rFont == 9) { rFont = 3; applyReader() } }
                                if (AppStyle.sysFont(this@MainActivity).second == f) AppStyle.setSysFont(this@MainActivity, -1, "")
                                gdlg?.dismiss(); googleFontDialog()
                            }.setNegativeButton("Batal", null).show()
                        true
                    }
                })
            }
        }
        box.addView(label("Populer (ketuk untuk mengisi nama)"))
        GoogleFonts.popular.chunked(2).forEach { pair ->
            box.addView(LinearLayout(this).apply {
                setPadding(0, dp(4), 0, 0); isBaselineAligned = false; clipChildren = false
                pair.forEach { nm -> addView(abtn(nm, false) { et.setText(nm) }) }
            })
        }
        gdlg = FBuilder(this) { pal() }.setTitle(if (forSystem) "Font sistem dari Google Fonts" else "Font cerita dari Google Fonts").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setNegativeButton("Tutup", null).create().also { it.show() }
    }

    private fun effTheme(): Int {
        val day = if (rTheme == 2) 0 else rTheme
        return when (rAuto) {
            1 -> if (night) 2 else day
            2 -> if (AppStyle.isNightHour()) 2 else day
            else -> rTheme
        }
    }

    private lateinit var colView: BookColumnsView
    private var rCols = 0                 // 0 otomatis (layar lebar / landscape), 1 satu kolom, 2 dua kolom
    private var colWantLast = false

    /** Putar layar tidak lagi membuat ulang aplikasi (buku yang dibuka tetap); cukup susun ulang tata letaknya. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        handler.post { try { updateColumns(true); updateEditorInsets(); updateFast() } catch (e: Throwable) { } }
    }
    private var colSelf = false
    private var colPendingIn = 0
    private var colStartOff = -1   // posisi baca yang akan dipulihkan: halaman pertama langsung benar, tanpa melompat dari halaman 1

    /** Pindah bab di mode dua kolom (panah atau geser): halaman keluar ke samping sambil memudar, lalu bab baru masuk
     *  hanya setelah isinya siap, jadi tidak ada kilatan isi lama atau lompatan halaman. */
    private fun colChapterTransition(d: Int, last: Boolean, target: Int = chIdx + d) {
        if (!epub || target !in chapters.indices || textScroll.alpha < 0.45f || colPendingIn != 0) return
        colWantLast = last
        colPendingIn = d
        if (colView.flip) {   // mode halaman: pindah bab juga dilipat, bukan geser-pudar
            val snap = colView.snapshot()
            if (snap != null) {
                colView.holdGhost(snap); colFlipSnap = true
                goTo(target)
                handler.postDelayed({ colRevealIfPending() }, 2000)
                return
            }
        }
        val off = colView.width.toFloat() * d
        colView.animateContent(1f, -off, 220, android.view.animation.AccelerateInterpolator()) { goTo(target) }
        handler.postDelayed({ colRevealIfPending() }, 2000)   // jaga-jaga bila bab gagal dimuat
    }

    private var colFlipSnap = false

    private fun colRevealIfPending() {
        val d = colPendingIn
        if (d == 0 || !::colView.isInitialized) return
        colPendingIn = 0
        if (colFlipSnap) { colFlipSnap = false; colView.startGhostTurn(d); return }
        colView.contentDx = colView.width.toFloat() * d
        colView.contentAlpha = 1f
        colView.animateContent(1f, 0f, 300, android.view.animation.DecelerateInterpolator())
    }

    private fun colsWanted(): Boolean {
        if (!::colView.isInitialized || editing || textScroll.visibility != View.VISIBLE || homeScroll.visibility == View.VISIBLE) return false
        val dm = resources.displayMetrics
        return when (rCols) { 2, 3 -> true; 0 -> dm.widthPixels / dm.density >= 600f; else -> false }   // 3 = mode halaman (semua lebar layar)
    }

    /** Pasang atau lepas tampilan dua kolom sesuai kondisi sekarang; [force] menyusun ulang isi (mis. setelah sorotan berubah). */
    private fun updateColumns(force: Boolean = false) {
        if (!::colView.isInitialized || !::editor.isInitialized) return
        if (!colsWanted()) { if (colView.visibility != View.INVISIBLE) colView.visibility = View.INVISIBLE; if (colPendingIn == 0) { colView.contentAlpha = 1f; colView.contentDx = 0f }; return }
        if (colView.width <= 0 || editor.layout == null || editor.length() == 0) { if (colPendingIn == 0) colView.visibility = View.INVISIBLE; return }
        val pl = pal()
        val strat = editor.breakStrategy
        // mode halaman di layar sempit: satu kolom per halaman; layar lebar: dua kolom
        val dmc = resources.displayMetrics
        val nCols = if (rCols == 3 && dmc.widthPixels / dmc.density < 600f) 1 else 2
        colView.flip = rCols == 3
        colView.configure(editor.text, editor.paint, editor.lineSpacingExtra, editor.lineSpacingMultiplier,
            android.os.Build.VERSION.SDK_INT >= 26 && editor.justificationMode == Layout.JUSTIFICATION_MODE_INTER_WORD, strat,
            pl.bg, pl.fg, pl.accent, editor.paddingLeft, nCols, dp(64), dp(if (readAloud?.active == true) 132 else 48), force)
        val wasHidden = colView.visibility != View.VISIBLE
        colView.visibility = View.VISIBLE
        if (colWantLast) { colWantLast = false; colView.goLast(); colSyncToScroll() }
        else if (wasHidden || force) colView.setPageForOffset(if (colStartOff >= 0) colStartOff else curOffset())
    }

    /** Halaman kolom -> posisi gulir asli (untuk progres, penanda, dan posisi terakhir). */
    private fun colSyncToScroll() {
        colSelf = true
        try { scrollToOffset(colView.offsetOfPage(colView.page)) } finally { colSelf = false }
    }

    private var nightView: View? = null
    private fun refreshNight() {
        nightView?.let { NightFilter.refresh(it) }
        // dialog yang sedang tampil (Tampilan baca) ikut disegarkan, jadi filter langsung terlihat tanpa menutup dialog
        try { readerDlg?.window?.let { NightFilter.refreshWindow(it) }; dlg?.window?.let { NightFilter.refreshWindow(it) } } catch (t: Throwable) { }
    }

    /** Pemilih warna sederhana: tiga penggeser RGB, kolom hex, dan beberapa warna cepat. */
    private fun colorPickDialog(title: String, initial: Int, onPick: (Int) -> Unit) {
        var cur = initial or 0xFF000000.toInt()
        var busy = false
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val preview = View(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(12) } }
        val hex = EditText(this).field().apply { hint = "#RRGGBB"; setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(7)) }
        val seeks = Array(3) { StepSeekBar(this).apply { max = 255; Ed.seek(this, sch) } }
        fun refresh(fromHex: Boolean) {
            busy = true
            preview.background = GradientDrawable().apply { setColor(cur); cornerRadius = dp(12).toFloat(); setStroke(dp(1), sch.outlineVariant) }
            seeks[0].progress = Color.red(cur); seeks[1].progress = Color.green(cur); seeks[2].progress = Color.blue(cur)
            if (!fromHex) hex.setText(String.format("#%06X", cur and 0xFFFFFF))
            busy = false
        }
        box.addView(preview)
        listOf("Merah", "Hijau", "Biru").forEachIndexed { i, nm ->
            box.addView(TextView(this).apply { text = nm; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); setPadding(0, dp(6), 0, 0) })
            box.addView(stepRow(seeks[i], 5))
            seeks[i].setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) {
                    if (u && !busy) { cur = Color.rgb(seeks[0].progress, seeks[1].progress, seeks[2].progress); refresh(false) }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        box.addView(hex)
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                if (busy) return
                val t = s.toString().trim().removePrefix("#")
                if (t.length == 6) t.toIntOrNull(16)?.let { cur = it or 0xFF000000.toInt(); refresh(true) }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        val presets = listOf(0xFFFFFF, 0xFAF3E0, 0xF4ECD8, 0xE6F0E3, 0xDDEAF5, 0xFFF1F0, 0x2B2B2B, 0x1E1E1E, 0x000000, 0x3E2F1C, 0x1B3A2A, 0xC8C8C8)
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; setPadding(0, dp(12), 0, 0)
            addView(LinearLayout(this@MainActivity).apply {
                presets.forEach { pc ->
                    addView(View(this@MainActivity).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pc or 0xFF000000.toInt()); setStroke(dp(1), sch.outline) }
                        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(10) }
                        setOnClickListener { cur = pc or 0xFF000000.toInt(); refresh(false) }
                    })
                }
            })
        })
        refresh(false)
        FBuilder(this) { pal() }.setTitle(title).setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Pakai") { _, _ -> onPick(cur) }.setNegativeButton("Batal", null).show()
    }

    private fun hh(h: Int) = String.format("%02d.00", h)

    /** Satu baris penggeser jam (0–23) dengan label yang ikut berubah. */
    private fun hourBar(title: String, cur: Int, onSet: (Int) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val lb = TextView(context).apply { text = "$title: ${hh(cur)}"; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface); setPadding(dp(2), dp(6), 0, 0) }
        addView(lb)
        addView(SeekBar(context).apply {
            Ed.seek(this, sch); max = 23; progress = cur
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { if (u) { lb.text = "$title: ${hh(p)}"; onSet(p) } }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
    }

    private fun applyBrightness() {
        val lp = window.attributes
        lp.screenBrightness = if (rBright < 0f) android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else rBright.coerceIn(0.02f, 1f)
        window.attributes = lp
    }

    /**
     * Bilah bawah menutupi layar (bukan memotong). Saat bilah selalu tampil (mode edit atau "Selalu tampil"),
     * area teks dihentikan tepat di atas bilah, jadi baris terakhir bisa diketuk dan kursor tidak tertutup;
     * di mode baca biasa (bilah tersembunyi) ruang kosong akhir bab tetap seperti semula.
     */
    private fun updateEditorInsets() {
        if (!::textScroll.isInitialized || !::bottomBox.isInitialized) return
        // beranda: daftar berhenti tepat di atas bilah bawah, jadi item terakhir tidak tertutup
        (homeScroll.layoutParams as? FrameLayout.LayoutParams)?.let { hp ->
            val hb = if (homeScroll.visibility == View.VISIBLE && bottomBox.height > 0) bottomBox.height else 0
            if (hp.bottomMargin != hb) { hp.bottomMargin = hb; homeScroll.layoutParams = hp }
        }
        val lp = textScroll.layoutParams as? FrameLayout.LayoutParams ?: return
        val pinned = (editing || rBars == 2) && bottomBox.height > 0
        val want = if (pinned) bottomBox.height else 0
        if (lp.bottomMargin != want) { lp.bottomMargin = want; textScroll.layoutParams = lp }
        val mh = when (rMar) { 0 -> 10; 2 -> 38; else -> 22 }
        val bottom = if (pinned) dp(56) else dp(110)
        if (editor.paddingBottom != bottom) editor.setPadding(dp(mh), dp(73), dp(mh), bottom)
    }

    // ---------- jarak antar paragraf, kata, dan huruf ----------
    // jarak antar paragraf sama di mode baca dan mode edit
    private fun gapScale() = rPara.coerceIn(0.05f, 3f)

    /** Enter dua kali di mode edit menghasilkan baris kosong; beri pemisah paragraf yang sama dengan teks yang dimuat, supaya jarak di mode edit dan baca sama. */
    private fun syncGapSpans(s: Editable, start: Int, count: Int) {
        val from = maxOf(1, start - 1); val to = minOf(s.length, start + count + 1)
        for (i in from until to) {
            val gaps = s.getSpans(i, i + 1, GapSpan::class.java)
            if (s[i] == '\n' && s[i - 1] == '\n') { if (gaps.isEmpty()) s.setSpan(GapSpan(gapScale()), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            else for (g in gaps) s.removeSpan(g)
        }
    }

    private fun isGapSpan(r: RelativeSizeSpan) = r is GapSpan || r.sizeChange == 0.45f

    /** Pasang tinggi pemisah paragraf pilihan ([rPara]) ke semua baris pemisah di [t]; hanya yang nilainya beda yang diganti. */
    private fun applyGapScale(t: Spannable) {
        val want = gapScale()
        for (g in t.getSpans(0, t.length, GapSpan::class.java)) {
            if (g.sizeChange == want) continue
            val a = t.getSpanStart(g); val b = t.getSpanEnd(g); val f = t.getSpanFlags(g)
            t.removeSpan(g)
            if (a >= 0 && b > a) t.setSpan(GapSpan(want), a, b, f)
        }
    }

    /** Susun ulang tampilan dua kolom setelah TextView selesai menata ulang barisnya. */
    private fun colsAfterLayout() {
        if (!::colView.isInitialized) return
        editor.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (editor.layout == null) return
                editor.viewTreeObserver.removeOnGlobalLayoutListener(this)
                updateColumns(true)
            }
        })
        editor.requestLayout()
    }

    // ---------- zoom teks cerita: 100% = ukuran huruf default ----------
    private fun baseSize() = getSharedPreferences("d", 0).getFloat("size", 16f)
    private fun pinchOn() = getSharedPreferences("s", 0).getBoolean("pinch", true)
    private fun zoomPct() = try { htmlCore.zoomPercent(fontSize, baseSize()) } catch (e: Throwable) { 100 }

    /** dir: 1 perbesar, -1 perkecil, 0 kembali ke default. */
    private fun zoomBy(dir: Int) {
        fontSize = try { htmlCore.zoomStep(fontSize, baseSize(), dir) } catch (e: Throwable) { baseSize() }
        applyReader()
    }

    /** Setelah cubit (termasuk yang tidak sengaja): tampilkan persennya dengan tombol kembali ke default. */
    private fun zoomNotice() {
        val bar = com.google.android.material.snackbar.Snackbar.make(findViewById<View>(android.R.id.content), "Zoom ${zoomPct()}%", 5000)
        if (bottomBox.isShown) bar.anchorView = bottomBox
        bar.setAction(Lang.t("Default", "Default")) { zoomBy(0) }.show()
    }

    /** "Pakai default": semua pengaturan di dialog Teks & tampilan kembali ke default (yang disimpan lewat "Jadikan default", selain itu bawaan aplikasi). */
    private fun restoreDefaults() {
        val d = getSharedPreferences("d", 0)
        rFont = d.getInt("font", 3); rJust = d.getInt("just", 0); rTheme = d.getInt("theme", 0)
        rLs = d.getFloat("ls", 1.5f); fontSize = d.getFloat("size", 16f); rMar = d.getInt("mar", 1)
        rPara = d.getFloat("para", 0.45f); rLetter = d.getFloat("letter", 0f); rWord = d.getFloat("word", 0f)
        rAuto = d.getInt("auto", 0); rBars = d.getInt("bars", 0); rBright = d.getFloat("bright", -1f)
        fastOn = d.getBoolean("fast", true); volKeys = d.getBoolean("volkeys", true)
        getSharedPreferences("s", 0).edit().putBoolean("fast", fastOn).putBoolean("volkeys", volKeys).putFloat("bright", rBright).apply()
        applyBrightness(); applyReader(); refreshChrome(); readerDialog()
        toast("Semua pengaturan dikembalikan ke default")
    }

    /** Terapkan jarak huruf (letterSpacing), jarak kata (wordSpacing), dan jarak paragraf; hanya bekerja bila nilainya berubah. */
    private fun applySpacing() {
        if (!::editor.isInitialized) return
        val wordPx = rWord * editor.textSize
        var changed = false
        if (rLetter != appliedLetter) { appliedLetter = rLetter; editor.letterSpacing = rLetter; changed = true }
        if (abs(wordPx - appliedWordPx) > 0.01f) {
            appliedWordPx = wordPx; editor.paint.wordSpacing = wordPx
            // TextView hanya menata ulang baris bila ada properti yang berubah lewat setter-nya; dorong letterSpacing sedikit lalu kembalikan
            editor.letterSpacing = rLetter + 0.0001f; editor.letterSpacing = rLetter
            changed = true
        }
        if (rPara != appliedPara) { appliedPara = rPara; applyGapScale(editor.text); changed = true }
        if (changed) colsAfterLayout()
    }

    private fun applyReader(persist: Boolean = true) {
        val (bg, fg) = pal().let { it.bg to it.fg }   // halaman baca = kertas dan tinta yang sama dengan seluruh aplikasi
        editor.typeface = when (rFont) { 0 -> Typeface.SERIF; 1 -> Typeface.SANS_SERIF; 3 -> Typeface.DEFAULT; 9 -> googleTypeface() ?: Typeface.SANS_SERIF; else -> Typeface.MONOSPACE }
        editor.textSize = fontSize; editor.setLineSpacing(editor.textSize * 1.2f * (rLs - 1f), 1f); editor.setTextColor(fg)
        applySpacing()
        applyJustifyView()
        val mh = when (rMar) { 0 -> 10; 2 -> 38; else -> 22 }
        editor.setPadding(dp(mh), dp(73), dp(mh), dp(110)); textScroll.setBackgroundColor(bg); updateEditorInsets()
        if (persist) {
            getSharedPreferences("s", 0).edit().putInt("font", rFont).putInt("just", rJust).putInt("theme", rTheme).putFloat("ls", rLs).putFloat("size2", fontSize).putBoolean("fast", fastOn)
                .putInt("mar", rMar).putFloat("para", rPara).putFloat("letter", rLetter).putFloat("word", rWord).putInt("auto", rAuto).putFloat("bright", rBright).putInt("bars", rBars).putString("gfont", gFont).apply()
        }
        updateFast(); refreshSizeChip(); updateColumns()
        // desain (warna + font) berlaku ke seluruh aplikasi: bilah atas/bawah, ikon, teks, status bar
        val np = pal(); val op = chromePal ?: np; chromePal = np
        if (op.s !== np.s) recolorTree(window.decorView, op, np)
        window.statusBarColor = np.s.surfaceContainer
        val vis = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (!np.dark) vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        SystemNav.transparent(window, np.dark)
        AppStyle.apply(this, window.decorView)
    }

    private var chromePal: AppStyle.Pal? = null

    /** Ganti warna lama -> baru pada semua teks, ikon, dan latar yang sudah terlanjur dibuat (bilah atas, bilah bawah, beranda). */
    private fun recolorTree(v: View?, o: AppStyle.Pal, n: AppStyle.Pal) {
        if (v == null || v is android.webkit.WebView) return
        fun m(c: Int): Int = o.s.translate(c, n.s)   // peran warna lama -> peran yang sama di skema M3 baru
        if (v is TextView && v !== editor) {
            v.setTextColor(m(v.currentTextColor))
            if (v.currentHintTextColor != 0) v.setHintTextColor(m(v.currentHintTextColor))
        }
        if (v is ImageView) AppIcons.colorOf(v.drawable)?.let { AppIcons.setColor(v.drawable, m(it)) }
        if (v is TextView) for (cd in v.compoundDrawablesRelative) AppIcons.colorOf(cd)?.let { AppIcons.setColor(cd, m(it)) }
        when (val b = v.background) {
            is android.graphics.drawable.ColorDrawable -> { val c = m(b.color); if (c != b.color) v.setBackgroundColor(c) }
            is GradientDrawable -> { val cs = b.color; if (cs != null) { val c = cs.defaultColor; val nc = m(c); if (nc != c) b.setColor(nc) } }
            is M3.Shape, is android.graphics.drawable.LayerDrawable -> Ed.recolor(b, n.s) { m(it) }
            else -> {}
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) recolorTree(v.getChildAt(i), o, n)
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)


    private var readerScroll: ScrollView? = null
    private var readerDlg: AlertDialog? = null
    private var readerColor = 0

    /** Ganti bahasa di tempat: layar tidak dibuat ulang, jadi panel dan buku tetap diam, hanya teksnya yang berganti. */
    private fun switchLanguage() {
        Lang.toggle(this)
        Lang.refresh(window.decorView)
        if (homeScroll.visibility == View.VISIBLE && bTree == null) {
            val y = homeScroll.scrollY
            goHome()
            homeScroll.post { homeScroll.scrollTo(0, y) }
        }
        readerDialog()
        readerDlg?.let { d ->
            d.setTitle(Lang.tr("Teks & tampilan"))
            d.getButton(AlertDialog.BUTTON_POSITIVE)?.text = Lang.tr("Tutup")
            Lang.refresh(d.window?.decorView)
        }
    }

    private fun readerDialog() {
        val keepY = readerScroll?.takeIf { it.isAttachedToWindow }?.scrollY ?: 0   // dialog dibuat ulang: posisi gulir dipertahankan
        // kalau dialog ini sedang tampil (ganti pilihan), isinya diganti di tempat: dialog tidak ditutup-dibuka lagi, jadi tidak ada fade sama sekali
        val live = readerDlg?.isShowing == true && readerScroll?.isAttachedToWindow == true
        if (!live || dlg !== readerDlg) dlg?.dismiss()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(6), dp(20), dp(18)) }
        // huruf sedikit lebih kecil dan tiap menu diberi jarak: judul bagian lebih lega, tombol punya sela atas-bawah
        fun label(t: String) = TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); setPadding(dp(2), dp(22), 0, dp(8)) }
        fun rb(t: String, filled: Boolean, f: () -> Unit) = abtn(t, filled, 14f, 10, 100, 3, f)   // tombol pil M3
        fun group(items: List<String>, sel: Int, set: (Int) -> Unit) = LinearLayout(this).apply {
            items.forEachIndexed { i, t -> addView(seg(t, i == sel) { set(i); applyReader(); readerDialog() }) }
        }
        fun note(t: String) = TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(dp(2), dp(8), 0, dp(2)) }
        val lsList = listOf(1.2f, 1.5f, 1.8f)
        box.addView(label("Bahasa / Language"))
        box.addView(LinearLayout(this).apply {
            addView(seg("Bahasa Indonesia", !Lang.english) { if (Lang.english) switchLanguage() })
            addView(seg("English", Lang.english) { if (!Lang.english) switchLanguage() })
        })
        box.addView(label("Font cerita"))
        listOf("Bawaan" to 3, "Serif" to 0, "Sans" to 1, "Mono" to 2).chunked(2).forEach { pair ->
            box.addView(LinearLayout(this).apply {
                pair.forEach { (t, code) ->
                    addView(seg(t, rFont == code) {
                        rFont = code; getSharedPreferences("s", 0).edit().putBoolean("fontPicked", true).apply(); AppStyle.reset()
                        applyReader(); readerDialog()
                    })
                }
            })
        }
        box.addView(LinearLayout(this).apply { addView(seg(if (rFont == 9 && gFont.isNotEmpty()) "Google Fonts: $gFont" else "Font dari Google Fonts…", rFont == 9) { googleFontDialog() }) })
        // font sistem (menu, dialog, tombol, Alat EPUB) diatur terpisah dari font di dalam cerita
        box.addView(label("Font sistem (menu, dialog, tombol)"))
        val (sysF, sysG) = AppStyle.sysFont(this)
        listOf("Bawaan" to -1, "Serif" to 0, "Sans" to 1, "Mono" to 2).chunked(2).forEach { pair ->
            box.addView(LinearLayout(this).apply {
                pair.forEach { (t, code) ->
                    addView(seg(t, sysF == code) {
                        AppStyle.setSysFont(this@MainActivity, code, "")
                        AppStyle.apply(this@MainActivity, window.decorView)
                        if (code < 0) toast("Berlaku penuh setelah aplikasi dibuka ulang")
                        readerDialog()
                    })
                }
            })
        }
        box.addView(LinearLayout(this).apply { addView(seg(if (sysF == 9 && sysG.isNotEmpty()) "Google Fonts: $sysG" else "Font sistem dari Google Fonts…", sysF == 9) { googleFontDialog(true) }) })
        box.addView(label("Ikon"))
        box.addView(LinearLayout(this).apply {
            val ap = IconPacks.active(this@MainActivity)
            addView(seg(if (ap.isEmpty()) "Paket ikon (Iconify)…" else "Ikon: $ap", ap.isNotEmpty()) { iconPackDialog() })
        })
        // ukuran antarmuka: huruf aplikasi dan ikon (isi cerita tidak ikut berubah)
        fun scaleRow(name: String, minP: Int, maxP: Int, cur: Float, set: (Float) -> Unit): View {
            val pct = TextView(this).apply { M3.Type.apply(this, M3.Type.R.LabelLarge, cFg) }
            val sb = StepSeekBar(this).apply { Ed.seek(this, sch); max = (maxP - minP) / 5 }
            fun show(p: Int) { pct.text = "${minP + p * 5}%" }
            sb.progress = ((Math.round(cur * 100f) - minP) / 5).coerceIn(0, sb.max); show(sb.progress)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) show(p) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { set((minP + sb.progress * 5) / 100f) }
            })
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label(name), LinearLayout.LayoutParams(0, -2, 1f)); addView(pct)
                })
                addView(stepRow(sb, 1))
            }
        }
        // layar utama disesuaikan langsung; dialog ini dibuat ulang dari nol supaya tinggi dan jarak barisnya dihitung ulang dengan akurat
        fun rescaleAll(ratio: Float) {
            AppStyle.saveScales(this)
            AppStyle.applyScales(window.decorView, ratio)
            readerDialog()
        }
        box.addView(scaleRow("Ukuran huruf aplikasi", 70, 130, M3.uiScale) { v ->
            val old = M3.uiScale; M3.uiScale = v; rescaleAll(v / old)
        })
        box.addView(scaleRow("Ukuran ikon", 60, 130, AppIcons.scale) { v -> AppIcons.scale = v; rescaleAll(1f) })
        box.addView(note("Hanya mengubah tampilan aplikasi; huruf isi cerita diatur di bagian Font cerita dan Ukuran huruf dasar"))
        box.addView(LinearLayout(this).apply {
            addView(rb("Ukuran standar", false) {
                val old = M3.uiScale
                M3.uiScale = AppStyle.DEF_UI_SCALE; AppIcons.scale = AppStyle.DEF_ICON_SCALE
                rescaleAll(M3.uiScale / old)
            })
        })
        box.addView(label("Zoom teks cerita"))
        val zoomLbl = TextView(this).apply {
            gravity = Gravity.CENTER; text = "${zoomPct()}%"; M3.Type.apply(this, M3.Type.R.TitleMedium, cFg)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.4f)
        }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(rb("Zoom −", false) { zoomBy(-1); readerDialog() })
            addView(zoomLbl)
            addView(rb("Zoom +", false) { zoomBy(1); readerDialog() })
        })
        box.addView(LinearLayout(this).apply { addView(rb("Zoom default (100%)", false) { zoomBy(0); readerDialog() }) })
        box.addView(label("Zoom dengan cubit"))
        box.addView(LinearLayout(this).apply {
            listOf("Aktif", "Mati").forEachIndexed { i, t ->
                addView(seg(t, pinchOn() == (i == 0)) { getSharedPreferences("s", 0).edit().putBoolean("pinch", i == 0).apply(); readerDialog() })
            }
        })
        box.addView(note("Matikan bila layar sering ter-zoom tanpa sengaja."))
        box.addView(label("Ukuran huruf dasar (px)"))
        val pxLbl = EditText(this).apply {
            gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.BodyLarge, cFg); setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER; imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(3))
            Themed.field(this, pal(), 4, false)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.4f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        }
        val bar = SeekBar(this).apply { Ed.seek(this, sch) }
        fun syncSize() { zoomLbl.text = "${zoomPct()}%"; pxLbl.setText(Math.round(fontSize).toString()); bar.progress = (fontSize - 10f).toInt().coerceIn(0, 30) }
        fun setPx(px: Int) { fontSize = px.toFloat().coerceIn(6f, 80f); applyReader(); syncSize() }
        fun stepPx(d: Int) { setPx(Math.round(fontSize) + d) }
        fun commitTyped() {
            val v = pxLbl.text.toString().trim().toIntOrNull()
            if (v == null) syncSize() else setPx(v.coerceIn(6, 80))
        }
        pxLbl.setOnEditorActionListener { _, id, _ ->
            if (id == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { commitTyped(); pxLbl.clearFocus(); true } else false
        }
        pxLbl.setOnFocusChangeListener { _, f -> if (!f) commitTyped() }
        bar.max = 30
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { if (u) { fontSize = 10f + p; applyReader(); pxLbl.setText(Math.round(fontSize).toString()); zoomLbl.text = "${zoomPct()}%" } }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        box.addView(bar)
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(rb("−", false) { stepPx(-1) })
            addView(pxLbl)
            addView(rb("+", false) { stepPx(1) })
        })
        box.addView(note("Ketik angka px langsung lalu tekan selesai"))
        syncSize()
        box.addView(label("Jarak baris")); box.addView(group(listOf("Rapat", "Normal", "Lega"), lsList.indexOf(rLs)) { rLs = lsList[it] })
        // jarak antar paragraf, kata, dan huruf: berlaku langsung, ikut "Jadikan default"
        fun spacingRow(name: String, max: Int, cur: Int, fmt: (Int) -> String, set: (Int) -> Unit): View {
            val value = TextView(this).apply { text = fmt(cur); M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant) }
            val bar = StepSeekBar(this).apply {
                Ed.seek(this, sch); this.max = max; progress = cur.coerceIn(0, max)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { value.text = fmt(p); if (u) { set(p); applyReader() } }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(this@MainActivity).apply { text = name; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(value)
                })
                addView(stepRow(bar, 1))
            }
        }
        box.addView(label("Jarak antar paragraf, kata, dan huruf"))
        box.addView(spacingRow("Antar paragraf", 150, Math.round(rPara * 100), { "$it%" }) { rPara = it / 100f })
        box.addView(spacingRow("Antar kata", 60, Math.round(rWord * 100), { if (it == 0) "Standar" else "+$it%" }) { rWord = it / 100f })
        box.addView(spacingRow("Antar huruf", 25, Math.round(rLetter * 100), { if (it == 0) "Standar" else "+$it%" }) { rLetter = it / 100f })
        box.addView(note("Persen terhadap ukuran huruf. Antar paragraf 45% adalah bawaan; naikkan agar paragraf lebih terpisah. Jarak kata dan huruf yang lebih renggang membantu pembaca yang lebih nyaman dengan teks longgar."))
        box.addView(LinearLayout(this).apply {
            addView(rb("Spasi standar", false) { rPara = 0.45f; rWord = 0f; rLetter = 0f; applyReader(); readerDialog() })
        })
        box.addView(label("Margin kiri-kanan")); box.addView(group(listOf("Sempit", "Normal", "Lebar"), rMar) { rMar = it })
        box.addView(label("Tampilan baca"))
        listOf("Otomatis", "Gulir", "Dua kolom", "Halaman").chunked(2).forEachIndexed { r, pair ->
            box.addView(LinearLayout(this).apply {
                pair.forEachIndexed { j, t ->
                    val i = r * 2 + j
                    addView(seg(t, i == rCols) { rCols = i; getSharedPreferences("s", 0).edit().putInt("cols", i).apply(); applyReader(); readerDialog() })
                }
            })
        }
        box.addView(note("Halaman: teks satu layar penuh; geser atau ketuk tepi layar untuk membalik halaman seperti kertas, dengan efek lipatan halaman. Gulir: teks menggulir panjang."))
        box.addView(note("Dua kolom bergaya buku, otomatis di layar lebar atau landscape. Ketuk sisi kiri/kanan atau geser untuk ganti halaman, ketuk tengah untuk bilah. Saat mengedit kembali ke satu kolom."))
        box.addView(label("Tema baca")); box.addView(group(listOf("Putih", "Sepia", "Gelap", "Kustom"), rTheme) { rTheme = it })
        if (rTheme == 3) {
            box.addView(LinearLayout(this).apply {
                addView(rb("Kertas ${String.format("#%06X", AppStyle.customPaper(this@MainActivity) and 0xFFFFFF)}", false) {
                    colorPickDialog("Warna kertas", AppStyle.customPaper(this@MainActivity)) { c ->
                        AppStyle.setCustom(this@MainActivity, c, AppStyle.customInk(this@MainActivity)); applyReader(); readerDialog()
                    }
                })
                addView(rb(Lang.t("Teks ${String.format("#%06X", AppStyle.customInk(this@MainActivity) and 0xFFFFFF)}", "Text ${String.format("#%06X", AppStyle.customInk(this@MainActivity) and 0xFFFFFF)}"), false) {
                    colorPickDialog("Warna teks", AppStyle.customInk(this@MainActivity)) { c ->
                        AppStyle.setCustom(this@MainActivity, AppStyle.customPaper(this@MainActivity), c); applyReader(); readerDialog()
                    }
                })
            })
            box.addView(note("Seluruh aplikasi mengikuti dua warna ini. Pilih kertas gelap dan teks terang untuk tema gelap sendiri."))
        }
        box.addView(label("Mode malam otomatis")); box.addView(group(listOf("Mati", "Ikut sistem", "Ikut jam"), rAuto) { rAuto = it })
        box.addView(note(Lang.t("Ikut jam: gelap pukul ${hh(AppStyle.nightFrom)}–${hh(AppStyle.nightTo)}, siang memakai tema pilihanmu", "By time: dark from ${hh(AppStyle.nightFrom)}–${hh(AppStyle.nightTo)}, your theme by day")))
        box.addView(hourBar("Malam mulai", AppStyle.nightFrom) { AppStyle.nightFrom = it; getSharedPreferences("s", 0).edit().putInt("nFrom", it).apply(); refreshNight() })
        box.addView(hourBar("Malam selesai", AppStyle.nightTo) { AppStyle.nightTo = it; getSharedPreferences("s", 0).edit().putInt("nTo", it).apply(); refreshNight() })
        box.addView(label("Filter cahaya biru"))
        box.addView(LinearLayout(this).apply {
            val m = NightFilter.mode(this@MainActivity)
            listOf("Mati", "Selalu", "Otomatis malam").forEachIndexed { i, t ->
                addView(seg(t, m == i) { getSharedPreferences("s", 0).edit().putInt("blueMode", i).apply(); refreshNight(); readerDialog() })
            }
        })
        box.addView(stepRow(StepSeekBar(this).apply {
            Ed.seek(this, sch); max = 60; progress = NightFilter.strength(this@MainActivity)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { if (u) { getSharedPreferences("s", 0).edit().putInt("blue", p).apply(); refreshNight() } }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }, 2))
        box.addView(note("Lapisan jingga tipis untuk mengurangi cahaya biru di malam hari. Kekuatan digeser di atas; Otomatis malam mengikuti jam malam di atas."))
        box.addView(label("Kecerahan layar"))
        box.addView(stepRow(StepSeekBar(this).apply {
            Ed.seek(this, sch)
            max = 100; progress = if (rBright < 0f) 100 else (rBright * 100).toInt().coerceIn(2, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { if (u) { rBright = p.coerceAtLeast(2) / 100f; applyBrightness() } }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { getSharedPreferences("s", 0).edit().putFloat("bright", rBright).apply() }
            })
        }, 5))
        box.addView(LinearLayout(this).apply { addView(rb("Ikuti sistem", false) { rBright = -1f; applyBrightness(); getSharedPreferences("s", 0).edit().putFloat("bright", -1f).apply(); readerDialog() }) })
        box.addView(label("Bilah atas/bawah")); box.addView(group(listOf("Ketuk saja", "Ketuk + scroll naik", "Selalu tampil"), rBars) { rBars = it; refreshChrome() })
        box.addView(label("Scroll cepat")); box.addView(group(listOf("Tampil", "Sembunyi"), if (fastOn) 0 else 1) { fastOn = it == 0; getSharedPreferences("s", 0).edit().putBoolean("fast", fastOn).apply() })
        box.addView(label("Tombol volume")); box.addView(group(listOf("Volume biasa", "Ganti halaman"), if (volKeys) 1 else 0) { volKeys = it == 1; getSharedPreferences("s", 0).edit().putBoolean("volkeys", volKeys).apply() })
        box.addView(note("Ganti halaman: volume bawah = halaman berikutnya, volume atas = sebelumnya (saat membaca, bukan saat mengedit)."))
        box.addView(label("Pembaruan aplikasi"))
        box.addView(LinearLayout(this).apply {
            listOf("Aktif", "Mati").forEachIndexed { i, t ->
                addView(seg(t, UpdateCheck.enabled(this@MainActivity) == (i == 0)) { UpdateCheck.setEnabled(this@MainActivity, i == 0); readerDialog() })
            }
        })
        box.addView(LinearLayout(this).apply { addView(rb("Cek pembaruan sekarang", false) { UpdateCheck.checkNow(this@MainActivity) }) })
        box.addView(note("Memeriksa GitHub saat aplikasi dibuka dan berkala di latar belakang."))
        box.addView(label("Default"))
        box.addView(LinearLayout(this).apply {
            addView(rb("Jadikan default", false) {
                getSharedPreferences("d", 0).edit().putInt("font", rFont).putInt("just", rJust).putInt("theme", rTheme)
                    .putFloat("ls", rLs).putFloat("size", fontSize).putInt("mar", rMar)
                    .putFloat("para", rPara).putFloat("letter", rLetter).putFloat("word", rWord)
                    .putInt("auto", rAuto).putInt("bars", rBars).putFloat("bright", rBright)
                    .putBoolean("fast", fastOn).putBoolean("volkeys", volKeys).apply()
                toast("Pengaturan ini disimpan sebagai default")
            })
        })
        box.addView(LinearLayout(this).apply { addView(rb("Pakai default", false) { restoreDefaults() }) })
        if (live) {
            val sv = readerScroll!!
            AppStyle.apply(this, box); AppStyle.fadeScrollEdges(this, box); AppStyle.fixButtonRows(box); AppStyle.compactFields(box)
            Lang.translateNow(box)   // diterjemahkan sebelum tampil: tidak ada teks yang berganti ukuran setelah digambar
            sv.removeAllViews(); sv.addView(box)
            // posisi gulir dipasang sebelum frame pertama digambar, supaya isi tidak terlihat melompat
            sv.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean { sv.viewTreeObserver.removeOnPreDrawListener(this); sv.scrollTo(0, keepY); return true }
            })
            // jendela, judul, dan tombol hanya digambar ulang bila warnanya memang berubah (ganti tema)
            if (readerColor != pal().s.onSurface) readerDlg?.let { d ->
                readerColor = pal().s.onSurface
                // warna panel, judul, dan tombol ikut tema baru (tema bisa berubah dari dialog ini sendiri)
                AppStyle.prepareWindow(this, d, pal(), AppStyle.MODE_CENTER)
                d.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(pal().s.onSurface)
                d.getButton(AlertDialog.BUTTON_POSITIVE)?.let { Ed.dialogButton(it, pal().s, true) }
            }
            return
        }
        readerColor = pal().s.onSurface
        val sv = MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) }
        readerScroll = sv
        dlg = FBuilder(this) { pal() }.setTitle("Teks & tampilan").setView(sv)
            .setPositiveButton("Tutup", null).create().also { it.show() }
        readerDlg = dlg
        if (keepY > 0) sv.post { sv.scrollTo(0, keepY) }
    }

    // aksi menu yang hanya berarti bila ada file terbuka: Simpan sebagai, Rapikan teks, Penanda, Sorotan, Buka dengan
    private val NEEDS_FILE = setOf(3, 11, 12, 13, 17, 18)
    private val HOME_NAV = setOf(0, 2, 10, 15, 16, 90)   // di beranda sudah ada ubin/ikon sendiri (Buka file, Baru, Proses banyak, Ubah ke EPUB, cari, statistik, cadangan), jadi tidak diulang di menu
    private val EPUB_ONLY = setOf(5, 7, 19, 20, 21, 22, 23, 24, 25, 27, 29)

    // ---------- menu titik tiga: panel yang menggeser konten ----------
    private lateinit var menuHost: FrameLayout
    private var menuPanel: LinearLayout? = null
    private var menuScrim: View? = null
    private var menuBody: FrameLayout? = null
    private var menuTitleView: TextView? = null
    private var menuBusy = false
    private val menuStack = ArrayList<View>()
    private val menuTitles = ArrayList<String>()
    private val MENU_SHIFT = 0.25f   // konten di belakang bergeser sejauh 25% lebar layar

    private fun menuW(): Float = resources.displayMetrics.widthPixels.toFloat()

    private fun menuRow(ic: String?, label: String, sub: String?, chevron: Boolean, dim: Boolean, danger: Boolean = false, f: () -> Unit): View {
        val s = sch
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(12), dp(14), dp(12)); minimumHeight = dp(54)
            Ed.row(this, s)
            if (ic != null) addView(ImageView(context).apply { setIcon(this, ic, if (danger) s.error else s.primary) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(16) })
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply { text = Lang.tr(label); M3.Type.apply(this, M3.Type.R.BodyLarge, if (danger) s.error else s.onSurface) })
                if (sub != null) addView(TextView(context).apply { text = sub; M3.Type.apply(this, M3.Type.R.BodySmall, s.onSurfaceVariant) })
            }
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            if (chevron) addView(ImageView(context).apply { setIcon(this, "chev_r", s.onSurfaceVariant) }, LinearLayout.LayoutParams(dp(20), dp(20)))
            if (dim) alpha = 0.38f
            setOnClickListener { f() }
        }
    }

    private fun menuPageOf(rows: List<View>): View = FastScrollView(this).apply {
        background = Ed.backdrop(sch); isVerticalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(28))
            rows.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) }
        })
    }

    private fun setMenuTitle(t: String, dir: Int) {
        val tv = menuTitleView ?: return
        if (dir == 0) { tv.text = t; return }
        tv.animate().cancel()
        tv.animate().alpha(0f).translationX(-dir * dp(14).toFloat()).setDuration(110).setInterpolator(EMPH_OUT).withEndAction {
            tv.text = t; tv.translationX = dir * dp(14).toFloat()
            tv.animate().alpha(1f).translationX(0f).setDuration(280).setInterpolator(EMPH).start()
        }.start()
    }

    /** Buka halaman baru di dalam menu: halaman masuk dari kanan, halaman lama bergeser pelan ke kiri. */
    private fun menuPush(title: String, page: View) {
        val body = menuBody ?: return
        val w = menuW()
        val prev = menuStack.lastOrNull()
        body.addView(page, FrameLayout.LayoutParams(-1, -1))
        menuStack.add(page); menuTitles.add(title)
        AppStyle.apply(this, page)
        if (prev == null) { setMenuTitle(title, 0); return }
        menuBusy = true
        setMenuTitle(title, 1)
        page.translationX = w
        page.animate().translationX(0f).setDuration(400).setInterpolator(EMPH).start()
        prev.animate().translationX(-w * MENU_SHIFT).alpha(0.55f).setDuration(400).setInterpolator(EMPH).withEndAction {
            prev.visibility = View.INVISIBLE; menuBusy = false
        }.start()
    }

    /** Tombol kembali (kiri atas / tombol back): tutup halaman teratas; di halaman awal, tutup menu. */
    private fun menuBack() {
        if (menuBusy) return
        val body = menuBody
        if (menuStack.size > 1 && body != null) {
            menuBusy = true
            val w = menuW()
            val cur = menuStack.removeAt(menuStack.size - 1); menuTitles.removeAt(menuTitles.size - 1)
            val prev = menuStack.last()
            prev.visibility = View.VISIBLE
            setMenuTitle(menuTitles.last(), -1)
            cur.animate().translationX(w).setDuration(360).setInterpolator(EMPH).start()
            prev.animate().translationX(0f).alpha(1f).setDuration(360).setInterpolator(EMPH).withEndAction {
                body.removeView(cur); menuBusy = false
            }.start()
        } else menuClose(null)
    }

    private val TOOL_IDS = setOf(7, 8, 16, 17, 6, 10, 31)   // grup "Alat": menu tetap terbuka (halaman Alat) di belakang, kembali ke sana saat back

    /** Tutup menu tanpa animasi (dipakai setelah layar lain sudah menutupi). */
    private fun menuCloseInstant() {
        val panel = menuPanel ?: return
        val root = menuHost.getChildAt(0)
        panel.animate().cancel(); menuScrim?.animate()?.cancel(); root.animate().cancel()
        menuHost.removeView(panel); menuScrim?.let { menuHost.removeView(it) }
        menuPanel = null; menuScrim = null; menuBody = null; menuTitleView = null
        menuStack.clear(); menuTitles.clear(); menuBusy = false
        root.translationX = 0f
    }

    /** Tutup menu (panel meluncur ke kanan, konten kembali ke posisi semula); [after] dijalankan setelah selesai. */
    private fun menuClose(after: (() -> Unit)?) {
        val panel = menuPanel ?: return
        if (menuBusy) return
        menuBusy = true
        val w = menuW()
        val root = menuHost.getChildAt(0)
        menuScrim?.animate()?.alpha(0f)?.setDuration(340)?.setInterpolator(EMPH)?.start()
        root.animate().translationX(0f).setDuration(380).setInterpolator(EMPH).start()
        panel.animate().translationX(w).setDuration(380).setInterpolator(EMPH).withEndAction {
            menuHost.removeView(panel); menuScrim?.let { menuHost.removeView(it) }
            menuPanel = null; menuScrim = null; menuBody = null; menuTitleView = null
            menuStack.clear(); menuTitles.clear(); menuBusy = false
            root.translationX = 0f
            after?.invoke()
        }.start()
    }

    // aksi menu yang paling baru dipakai (untuk bagian "Terakhir dipakai" di menu)
    private fun menuRecent(): List<Int> = lst("mr").mapNotNull { it.toIntOrNull() }
    private fun menuRecord(id: Int) {
        if (id == 32 || id == 33) return
        putLst("mr", (listOf(id.toString()) + lst("mr").filter { it != id.toString() }).take(8))
    }

    // menu bertema: pengelompokan sama seperti sebelumnya, tetapi berupa panel geser (bukan dialog tetap)
    /** Judul yang terpotong: ketuk untuk melihat judul lengkapnya di balon kecil; ketuk di luar untuk menutup. */
    private fun showFullTitle() {
        val lay = title.layout ?: return
        if (title.text.isNullOrBlank() || lay.getEllipsisCount(0) == 0) return
        val tip = TextView(this).apply {
            text = title.text; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.surface)
            setPadding(dp(14), dp(10), dp(14), dp(10)); maxWidth = resources.displayMetrics.widthPixels - dp(24)
            background = android.graphics.drawable.GradientDrawable().apply { setColor(sch.onSurface); cornerRadius = dp(12).toFloat() }
        }
        val pop = android.widget.PopupWindow(tip, -2, -2, true)
        pop.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        tip.setOnClickListener { pop.dismiss() }
        pop.showAsDropDown(title, dp(12), -dp(6))
    }

    /** Tekan lama sebuah ikon lalu geser ke kiri/kanan untuk memindahkannya di bilah yang sama; urutannya disimpan.
     *  Hanya tampilan yang ada di [items] yang bisa dipindah (judul di bilah atas tetap di kiri). */
    private fun makeMovable(bar: LinearLayout, key: String, items: List<Pair<View, String>>) {
        val sp = getSharedPreferences("s", 0)
        val saved = (sp.getString(key, "") ?: "").split(',')
        // susun menurut urutan tersimpan (dihitung di Rust); ikon baru yang belum tercatat tetap di posisi bawaannya
        val defaults = items.joinToString(",") { it.second }
        val arranged = try { if (EpubCore.available) htmlCore.iconOrder(sp.getString(key, "") ?: "", defaults) else null } catch (e: Throwable) { null } ?: defaults
        val order = arranged.split(',').mapNotNull { k -> items.firstOrNull { it.second == k } }
        val first = items.minOfOrNull { bar.indexOfChild(it.first) } ?: return
        order.forEach { bar.removeView(it.first) }
        order.forEachIndexed { i, it -> bar.addView(it.first, first + i) }
        val movable = items.map { it.first }
        movable.forEach { v ->
            v.setOnLongClickListener {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                @Suppress("DEPRECATION")
                val started = v.startDrag(null, View.DragShadowBuilder(v), v, 0)
                if (started) v.alpha = 0.3f
                started
            }
        }
        bar.setOnDragListener { _, e ->
            val v = e.localState as? View
            if (v == null || v !in movable || v.parent !== bar) false
            else {
                if (e.action == android.view.DragEvent.ACTION_DRAG_LOCATION && !bar.isLayoutRequested) {
                    val over = movable.firstOrNull { it !== v && it.visibility == View.VISIBLE && e.x >= it.left && e.x < it.right }
                    if (over != null) {
                        val to = bar.indexOfChild(over)
                        bar.removeView(v); bar.addView(v, to)
                    }
                } else if (e.action == android.view.DragEvent.ACTION_DRAG_ENDED) {
                    v.alpha = 1f
                    val now = (0 until bar.childCount).mapNotNull { i -> items.firstOrNull { it.first === bar.getChildAt(i) }?.second }
                    sp.edit().putString(key, now.joinToString(",")).apply()
                }
                true
            }
        }
    }

    private fun menu(group: String) {
        if (menuPanel != null || homeScroll.visibility == View.VISIBLE) return
        dlg?.dismiss()
        val groups = listOf(
            "Berkas" to listOf(0 to "Beranda", 2 to "Buka file", 3 to "Simpan sebagai…", 18 to "Buka dengan…", 10 to "Cadangan & pemulihan…", 31 to "Penyimpanan…"),
            "Bacaan" to listOf(11 to "Rapikan teks…", 90 to "Cari di semua buku…", 15 to "Statistik & progres baca", 30 to "Gulir otomatis"),
            "Buku EPUB" to listOf(5 to "Daftar isi", 20 to "Metadata buku…", 19 to "Ganti sampul…", 22 to "Pecah bab di kursor…", 23 to "Gabung dengan bab berikutnya"),
            "Alat" to listOf(7 to "Alat EPUB…", 17 to "Urungkan hasil Alat EPUB", 29 to "Periksa EPUB…")
        )
        fun vis(id: Int) = id !in EPUB_ONLY || epub
        // yang sudah ada di bilah (cari, penanda, sorotan, simpan sebagai, daftar isi) tidak diulang di sini
        val items = groups.firstOrNull { it.first == group }?.second.orEmpty().filter { vis(it.first) && it.first !in setOf(4, 12, 13, 3, 5) }
        if (items.isEmpty()) { toast("Tidak tersedia untuk file ini"); return }
        dlg = FBuilder(this) { pal() }.setTitle(group)
            .setItems(items.map { Lang.tr(it.second) }.toTypedArray()) { _, i -> menuAction(items[i].first) }
            .setNegativeButton("Tutup", null).create().also { it.show(); Lang.watchDialog(it) }
    }

    /** Tombol volume sebagai ganti halaman: mode kolom membalik halaman, mode gulir menggulir satu layar; di ujung bab lanjut ke bab sebelum/berikutnya. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        if (volKeys && (kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_VOLUME_UP) && volumeReading()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) volumePage(if (kc == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)
            return true   // ACTION_UP dan tahan lama ikut ditelan supaya volume sistem tidak berubah
        }
        return super.dispatchKeyEvent(event)
    }

    private fun volumeReading(): Boolean {
        if (editing || menuPanel != null || homeScroll.visibility == View.VISIBLE || dlg?.isShowing == true) return false
        return textScroll.visibility == View.VISIBLE ||
            (::colView.isInitialized && colView.visibility == View.VISIBLE)
    }

    private fun volumePage(d: Int) {
        if (::colView.isInitialized && colView.visibility == View.VISIBLE && textScroll.visibility == View.VISIBLE) { colView.turn(d); return }
        if (textScroll.visibility != View.VISIBLE) return
        val sv: ScrollView = textScroll
        val child = sv.getChildAt(0) ?: return
        val maxY = (child.height - sv.height).coerceAtLeast(0)
        if (d > 0 && sv.scrollY >= maxY - dp(2)) { if (sv === textScroll && epub && chIdx + 1 in chapters.indices) goToSlide(chIdx + 1); return }
        if (d < 0 && sv.scrollY <= dp(2)) { if (sv === textScroll && epub && chIdx > 0) goToSlide(chIdx - 1); return }
        sv.smoothScrollBy(0, d * (sv.height - dp(48)).coerceAtLeast(dp(120)))
    }

    /** Menu Cari di beranda: gulir ke kolom "Cari file", fokuskan, dan munculkan keyboard (supaya ada reaksi yang terlihat). */
    private fun focusHomeSearch() {
        val f = homeSearchField ?: return
        homeScroll.post {
            homeScroll.smoothScrollTo(0, f.top.coerceAtLeast(0))
            f.requestFocus()
            f.setSelection(f.text.length)
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(f, 0)
            toast("Ketik nama file atau folder")
        }
    }

    private fun menuAction(id: Int) {
        val txt = textScroll.visibility == View.VISIBLE
        when (id) {
            0 -> goHome()
            2 -> openDoc.launch(arrayOf("*/*"))
            3 -> if (!txt || !epub) toast("Tidak tersedia untuk file ini") else saveAs.launch(if (convertedDoc) currentName.substringBeforeLast('.') + ".epub" else currentName)
            4 -> when {
                homeScroll.visibility == View.VISIBLE -> focusHomeSearch()
                txt -> findDialog()
                else -> toast("Cari belum tersedia untuk tampilan ini")
            }
            5 -> if (epub) tocDialog() else toast("Hanya untuk EPUB")
            7 -> if (!epub) toast("Hanya untuk EPUB") else if (dirty || epubDirty) toast("Simpan perubahan dulu; alat bekerja pada file asli")
                else currentUri?.let { launchTools(Intent(this, ToolsActivity::class.java).putExtra("uri", it.toString())) } ?: toast("File belum punya lokasi; simpan dulu")
            10 -> autoBackupDialog()
            11 -> tidyDialog()
            12 -> bookmarkDialog()
            13 -> highlightsDialog()
            90 -> allBooksSearchDialog()
            15 -> statsDialog()
            16 -> launchTools(Intent(this, ToolsActivity::class.java).putExtra("mode", "batch"))
            17 -> undoTools()
            18 -> openWithOther()
            19 -> coverDialog()
            20 -> metaDialog()
            22 -> splitDialog()
            30 -> startAutoScroll()
            31 -> storageDialog()
            23 -> mergeNext()
            24 -> addChapterDialog()
            25 -> undoStructure()
            29 -> checkEpubDialog()
            35 -> { if (readAloud == null) readAloud = ReadAloud(this, editor, textScroll, readerFrame, { sch },
                        { (bottomBox.height - bottomBox.translationY).toInt().coerceAtLeast(0) }, { canReadHere() },
                        { if (epub && chIdx < chapters.size - 1) { loadChapter(chIdx + 1); true } else false }, { toast(it) },
                        { if (::colView.isInitialized && colView.visibility == View.VISIBLE) colView else null },
                        { updateColumns(false) })
                    readAloud?.start() }
            32 -> trashDialog()
            33 -> {
                val u = currentUri
                if (u == null || homeScroll.visibility == View.VISIBLE) toast("Tidak ada file yang terbuka")
                else confirmTrash(u, currentName) { goHome() }
            }
        }
    }

    private var showSnap: android.graphics.drawable.BitmapDrawable? = null
    private var showSnapHost: ViewGroup? = null
    private var showSnapAnim: android.animation.ValueAnimator? = null
    private var revealGo: (() -> Unit)? = null     // memulai fade-in layar baru setelah isinya siap
    private var showFading = false                  // fade-in layar baru sedang/akan berjalan

    private fun clearShowSnap() {
        showSnapAnim?.cancel(); showSnapAnim = null
        showSnap?.let { dr -> showSnapHost?.overlay?.remove(dr); dr.bitmap?.recycle() }
        showSnap = null; showSnapHost = null
    }

    /** Ganti layar (beranda <-> berkas) dengan crossfade: tampilan lama (difoto dulu) memudar keluar, layar baru memudar masuk.
     *  Animasi baru dimulai setelah layar baru selesai di-layout, jadi kerja berat membangun beranda tidak membuat gerakan patah. */
    /** Ikon loading berputar di tengah, untuk daftar yang sedang dimuat (menggantikan teks "Memuat…"). */
    private fun spinnerView(): View = spinnerImage(this, sch.primary, dp(28)).apply {
        layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(20); bottomMargin = dp(20) }
    }

    private var infoSpin = false
    private var infoSpinner: SpinnerDrawable? = null

    /** Layar "memuat" penuh: ikon loading berputar di tengah layar, tanpa teks. */
    private fun showLoading() { info.text = ""; infoSpin = true; show(info) }

    private fun show(v: View) {
        val spin = infoSpin; infoSpin = false   // hanya pemanggilan lewat showLoading() yang memasang ikon; show(info) lain membersihkannya
        if (v === info && spin) {
            val sp = infoSpinner ?: SpinnerDrawable(sch.primary, dp(40)).also { infoSpinner = it }
            info.spinner = sp; sp.start()   // digambar InfoView tepat di tengah layar
        } else if (infoSpinner != null) {
            infoSpinner?.stop(); info.spinner = null
        }
        val was = v.visibility == View.VISIBLE
        val all = listOf<View>(textScroll, imageView, info, homeScroll)
        clearShowSnap()
        // foto layar lama sebelum disembunyikan
        var dr: android.graphics.drawable.BitmapDrawable? = null
        var host: ViewGroup? = null
        if (!was) {
            val old = all.firstOrNull { it !== v && it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }
            host = old?.parent as? ViewGroup
            if (old != null && host != null) {
                try {
                    val bm = Bitmap.createBitmap(old.width, old.height, Bitmap.Config.ARGB_8888)
                    val cv = android.graphics.Canvas(bm)
                    // View.draw() menggambar isi dari posisi gulir 0; tanpa geser ini foto beranda yang sudah digulir tampak melompat ke atas
                    cv.translate(-old.scrollX.toFloat(), -old.scrollY.toFloat())
                    old.draw(cv)
                    dr = android.graphics.drawable.BitmapDrawable(resources, bm)
                    dr.setBounds(old.left, old.top, old.right, old.bottom)
                } catch (t: Throwable) { dr = null }
            }
        }
        all.forEach { it.animate().cancel(); it.animate().setStartDelay(0); it.alpha = 1f; it.translationX = 0f; it.translationY = 0f }
        if (::colView.isInitialized) { colView.animate().cancel(); colView.alpha = 1f }
        revealGo = null; showFading = false
        pendingIn = 0
        all.forEach { it.visibility = if (it === v) View.VISIBLE else View.GONE }
        refreshChrome()
        if (was) return
        v.alpha = 0f
        // mode halaman: colView bisa sudah tampil (buram penuh) di bawah foto layar lama; sembunyikan dulu supaya isi cerita tidak
        // tembus selagi tampilan lama masih memudar. Dikembalikan ke 1 begitu fade-in selesai / tidak dipakai.
        if (v === textScroll && ::colView.isInitialized) colView.alpha = 0f
        if (dr != null && host != null) { host.overlay.add(dr); showSnap = dr; showSnapHost = host }
        val snap = dr
        showFading = true
        // mulai crossfade setelah layar baru selesai di-layout
        fun arm(tries: Int = 150) {
            // mode halaman: jangan pernah memudarkan tampilan gulir biasa (teks tanpa margin di posisi lain); tunggu sampai halaman siap tampil
            if (tries > 0 && v === textScroll && epub && ::colView.isInitialized && colsWanted() && colView.visibility != View.VISIBLE) {
                updateColumns(false)
                if (colView.visibility != View.VISIBLE) { v.postOnAnimation { if (showFading && v.visibility == View.VISIBLE) arm(tries - 1) }; return }
            }
            v.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(this)
                    if (v.visibility != View.VISIBLE || !showFading) { if (::colView.isInitialized) colView.alpha = 1f; return true }
                    // mode halaman/dua kolom: yang tampil di atas adalah colView (buram penuh), jadi dialah yang dipudarkan.
                    // textScroll di bawahnya tetap transparan sampai colView penuh, supaya teks gulir tanpa margin tidak sempat terlihat.
                    val paged = ::colView.isInitialized && v === textScroll && colView.visibility == View.VISIBLE
                    val fv: View = if (paged) colView else v
                    if (!paged && ::colView.isInitialized) colView.alpha = 1f
                    if (paged) colView.alpha = 0f
                    fun fadeIn() {
                        if (!showFading || v.visibility != View.VISIBLE) return
                        fv.animate().alpha(1f).setStartDelay(0).setDuration(300)
                            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                            .withEndAction { if (paged) { v.alpha = 1f }; fv.animate().setStartDelay(0); showFading = false }.start()
                    }
                    if (snap != null && showSnap === snap) {
                        // tampilan lama memudar KELUAR sampai habis lebih dulu (mulai cepat, selesai halus); layar baru baru masuk sesudahnya
                        val out = android.animation.ValueAnimator.ofInt(255, 0)
                        out.duration = 200; out.interpolator = android.view.animation.PathInterpolator(0f, 0f, 0.3f, 1f)
                        out.addUpdateListener { snap.alpha = it.animatedValue as Int }
                        var canceled = false
                        out.addListener(object : android.animation.AnimatorListenerAdapter() {
                            override fun onAnimationCancel(a: android.animation.Animator) { canceled = true }
                            override fun onAnimationEnd(a: android.animation.Animator) {
                                if (canceled || showSnap !== snap) return
                                clearShowSnap(); fadeIn()
                            }
                        })
                        showSnapAnim = out; out.start()
                    } else fadeIn()
                    return true
                }
            })
            v.invalidate()
        }
        // EPUB: bab dimuat belakangan, jadi gambar lama ditahan dulu dan crossfade baru jalan begitu bab pertama tampil
        // (tanpa ini, animasi berjalan di atas layar kosong lalu terpotong saat teks muncul). Cadangan 2,5 detik bila bab gagal dimuat.
        if (v === textScroll && epub && shownIdx < 0) {
            var fired = false
            val go = { if (!fired) { fired = true; revealGo = null; arm() } }
            revealGo = go
            v.postDelayed({ if (revealGo === go) go() }, 2500)
        } else arm()
    }

    private var fmtAnim: android.animation.ValueAnimator? = null
    private var fmtWant = false

    /** Tampilkan / sembunyikan menu editor (bilah format). Dengan animasi: tingginya tumbuh dari 0 (bilah naik dari bawah, tepat di atas bilah navigasi) atau menyusut ke 0 (turun ke bawah). */
    private fun setFmtBar(want: Boolean, animate: Boolean) {
        if (fmtAnim != null && want == fmtWant) return   // animasi ke tujuan yang sama sedang berjalan
        fmtWant = want
        fmtAnim?.let { it.removeAllListeners(); it.cancel() }; fmtAnim = null
        val lp = fmtBar.layoutParams
        val visible = fmtBar.visibility == View.VISIBLE
        if (want == visible && lp.height == ViewGroup.LayoutParams.WRAP_CONTENT) return
        fun settle() { lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; fmtBar.layoutParams = lp; fmtBar.visibility = if (want) View.VISIBLE else View.GONE }
        if (!animate || bottomBox.width == 0 || bottomBox.height == 0) { settle(); return }
        fmtBar.measure(View.MeasureSpec.makeMeasureSpec(bottomBox.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val full = fmtBar.measuredHeight
        val from = if (visible) (if (lp.height > 0) lp.height else fmtBar.height) else 0
        val to = if (want) full else 0
        if (full <= 0 || from == to) { settle(); return }
        fmtBar.visibility = View.VISIBLE
        val a = android.animation.ValueAnimator.ofInt(from, to)
        a.duration = if (want) 320 else 240
        a.interpolator = if (want) EMPH else EMPH_OUT
        a.addUpdateListener { lp.height = it.animatedValue as Int; fmtBar.layoutParams = lp }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(an: android.animation.Animator) { fmtAnim = null; settle() }
        })
        fmtAnim = a
        a.start()
    }

    private val topTools = ArrayList<View>()

    private fun refreshTopTools() {
        if (topTools.isEmpty() || !::textScroll.isInitialized || !::homeScroll.isInitialized) return
        val open = homeScroll.visibility != View.VISIBLE
        for (v in topTools) v.visibility = if (open) View.VISIBLE else View.GONE
        for (v in readTools) v.visibility = if (open && textScroll.visibility == View.VISIBLE) View.VISIBLE else View.GONE
    }

    private fun refreshChrome() {
        refreshTopTools()
        val txt = textScroll.visibility == View.VISIBLE
        val home = homeScroll.visibility == View.VISIBLE
        val showBars = rBars == 2 || (barsAfterEdit && txt && !editing) || !(txt && !editing)
        if (txt && editing) setFmtBar(true, true)   // menu editor naik dari bawah
        else if (fmtBar.visibility == View.VISIBLE && txt && !showBars) {
            // keluar dari mode edit dan seluruh bilah ikut turun: menu editor ikut meluncur ke bawah bersama bilah, baru dilepas
            fmtWant = false; fmtAnim?.let { it.removeAllListeners(); it.cancel() }; fmtAnim = null
            handler.postDelayed({ if (!fmtWant) setFmtBar(false, !barsHidden) }, 320)
        } else setFmtBar(false, txt)   // bilah tetap tampil: menu editor meluncur turun sendiri
        navBar.visibility = if (txt && epub) View.VISIBLE else View.GONE
        status.visibility = if (txt) View.VISIBLE else View.GONE
        btnMode.visibility = if (txt) View.VISIBLE else View.GONE
        btnFav.visibility = if (home) View.GONE else View.VISIBLE
        btnSave.visibility = if (home) View.GONE else View.VISIBLE   // di beranda belum ada file untuk disimpan
        homeNavIcons.forEach { it.visibility = if (home) View.VISIBLE else View.GONE }
        setIcon(btnMode, if (editing) "edit" else "eye")
        updateColumns(); refreshFav(); setTitle2(); barsShow(showBars); updateFast(); updateStatus(); updateEditorInsets()   // mode baca: bilah tersembunyi, muncul hanya saat halaman diketuk
    }

    // Teks bab sangat besar; saat digeser tanpa lapisan, isinya digambar ulang di setiap frame (terasa tersendat).
    // Selama bergeser, tampilan dijadikan satu tekstur perangkat keras sehingga menggesernya murah, lalu dilepas lagi.
    private val layerOff = Runnable { textScroll.setLayerType(View.LAYER_TYPE_NONE, null) }
    private fun slideLayerOn() { textScroll.setLayerType(View.LAYER_TYPE_HARDWARE, null); handler.removeCallbacks(layerOff); handler.postDelayed(layerOff, 1500) }
    private fun slideLayerOff() { handler.removeCallbacks(layerOff); textScroll.setLayerType(View.LAYER_TYPE_NONE, null) }

    // ---------- foto geser: teks lama diganti FOTO yang meluncur keluar ----------
    // Memasang teks bab baru (setText + tata letak) menahan thread utama. Animasi biasa ikut tertahan; foto statis yang digeser tanpa
    // listener dijalankan RenderThread, jadi tetap mulus walau thread utama sibuk. Teks asli disembunyikan (alpha 0) dan langsung diisi bab baru.
    private var snapView: ImageView? = null
    private var swSnap = false
    private val snapFailsafe = Runnable { if (epub && textScroll.alpha < 0.01f) { textScroll.translationX = 0f; textScroll.alpha = 1f } }

    // Dimatikan: membuat foto (menggambar teks panjang ke bitmap di thread utama) sendiri menahan layar di awal geser, terutama untuk bab panjang.
    // Penahanan saat memasang bab kini ditangani pemasangan bertahap (showChapter). Ubah ke true untuk mencoba kembali.
    private val snapEnabled = false

    private fun snapStart(): Boolean {
        if (!snapEnabled) return false
        snapEnd()
        val w = textScroll.width; val h = textScroll.height
        if (w <= 0 || h <= 0) return false
        val parent = textScroll.parent as? ViewGroup ?: return false
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            textScroll.draw(Canvas(bmp))
            val iv = ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY }
            val lp = textScroll.layoutParams
            val nlp: ViewGroup.LayoutParams = if (lp is ViewGroup.MarginLayoutParams) ViewGroup.MarginLayoutParams(lp) else ViewGroup.LayoutParams(w, h)
            parent.addView(iv, parent.indexOfChild(textScroll) + 1, nlp)
            snapView = iv
            textScroll.alpha = 0f
            handler.removeCallbacks(snapFailsafe); handler.postDelayed(snapFailsafe, 6000)
            true
        } catch (e: Throwable) { snapView = null; textScroll.alpha = 1f; false }
    }

    private fun snapEnd() {
        handler.removeCallbacks(snapFailsafe)
        snapView?.let { v -> v.animate().cancel(); (v.parent as? ViewGroup)?.removeView(v) }
        snapView = null
    }

    /** Geser keluar lewat foto, lalu (setelah dua frame supaya animasi sudah berjalan di RenderThread) jalankan [go] yang memuat bab tujuan. */
    private fun slideOutAndGo(d: Int, go: () -> Unit) {
        val w = textScroll.width.toFloat()
        pendingIn = d
        if (snapStart()) {
            snapView?.animate()?.translationX(-d * w)?.setDuration(240)?.setInterpolator(EMPH_OUT)?.start()
            handler.postDelayed({ snapEnd() }, 320)
            handler.postDelayed({ go() }, 32)
        } else {
            textScroll.animate().cancel(); slideLayerOn()
            textScroll.animate().translationX(-d * w).setDuration(220).setInterpolator(EMPH_OUT).withEndAction { go() }.start()
        }
    }

    // ---------- mode gulir: seret teks dengan jari untuk pindah bab / halaman ----------
    private var swDragOk = false     // sentuhan ini boleh menjadi seretan pindah bab
    private var swDrag = false       // seretan sedang berjalan
    private var swDir = 0
    private var swDownX = 0f
    private var swDownY = 0f
    private var swVt: android.view.VelocityTracker? = null
    private val swSlop by lazy { android.view.ViewConfiguration.get(this).scaledTouchSlop }

    /** Lepas jari: bila sudah cukup jauh (atau dilempar cukup cepat) teks lanjut keluar dan bab berikutnya masuk; kalau tidak, teks kembali. */
    private fun finishSwDrag(up: Boolean, vx: Float) {
        swDrag = false; swDragOk = false
        val d = swDir
        val w = textScroll.width.toFloat().coerceAtLeast(1f)
        val sv = snapView
        val cur = if (swSnap && sv != null) sv.translationX else textScroll.translationX
        val frac = Math.abs(cur) / w
        val flick = -vx * d > dp(500).toFloat()
        val commit = up && (frac > 0.3f || (flick && frac > 0.03f))
        if (swSnap) {
            swSnap = false
            if (sv == null) { textScroll.alpha = 1f; return }
            if (commit) {
                pendingIn = d
                val dur = ((w - Math.abs(cur)) / maxOf(Math.abs(vx), w * 3f) * 1000f).toLong().coerceIn(110L, 280L)
                sv.animate().translationX(-d * w).setDuration(dur).setInterpolator(android.view.animation.LinearInterpolator()).start()
                handler.postDelayed({ snapEnd() }, dur + 80)
                handler.postDelayed({ nav(d) }, 32)   // bab tujuan dimuat selagi foto meluncur (RenderThread tetap mulus walau thread utama sibuk)
            } else {
                sv.animate().translationX(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
                handler.postDelayed({ textScroll.alpha = 1f; snapEnd() }, 280)
            }
            return
        }
        textScroll.animate().cancel()
        slideLayerOn()
        if (commit) {
            pendingIn = d   // bab baru masuk dari sisi sebaliknya (animateIn)
            // lanjut meluncur sesuai kecepatan jari (linear): interpolator yang mulai pelan membuat gerakan terasa tertahan sesaat setelah jari dilepas
            val dur = ((w - Math.abs(textScroll.translationX)) / maxOf(Math.abs(vx), w * 3f) * 1000f).toLong().coerceIn(110L, 280L)
            textScroll.animate().translationX(-d * w).setDuration(dur).setInterpolator(android.view.animation.LinearInterpolator()).withEndAction { nav(d) }.start()
        } else textScroll.animate().translationX(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).withEndAction { slideLayerOff() }.start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastAct = System.currentTimeMillis()
        touching = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            swipeMulti = false
            swipeOk = ::swipeGd.isInitialized && !editing && textScroll.visibility == View.VISIBLE && !(::colView.isInitialized && colView.visibility == View.VISIBLE) && inContent(ev)
            swDrag = false
            swDragOk = swipeOk && epub
            if (swDragOk) { swDownX = ev.x; swDownY = ev.y; swVt?.recycle(); swVt = android.view.VelocityTracker.obtain(); swVt?.addMovement(ev) }
        }
        if (ev.pointerCount > 1) swipeMulti = true
        if (swDragOk || swDrag) {
            swVt?.addMovement(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - swDownX; val dy = ev.y - swDownY
                    if (!swDrag && !swipeMulti && !scaleSd.isInProgress && Math.abs(dx) > swSlop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        val d = if (dx < 0) 1 else -1
                        val ok = epub && chIdx + d in chapters.indices
                        if (ok && !editor.hasSelection() && Math.abs(textScroll.translationX) < 1f && pendingIn == 0 && snapView == null) {
                            swDrag = true; swDir = d; swSnap = snapStart(); if (!swSnap) slideLayerOn()
                            // sentuhan yang sedang diproses isi (gulir, pilih teks) dibatalkan supaya tidak ikut menggulir
                            val c = MotionEvent.obtain(ev); c.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(c); if (::swipeGd.isInitialized) swipeGd.onTouchEvent(c); c.recycle()
                        } else swDragOk = false   // tidak ada bab di arah itu: biarkan penanganan biasa
                    }
                    if (swDrag) {
                        val t = if (swDir > 0) Math.min(dx, 0f) else Math.max(dx, 0f)   // hanya ke arah bab tujuan
                        if (swSnap) snapView?.translationX = t else { textScroll.animate().cancel(); textScroll.translationX = t }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    swVt?.computeCurrentVelocity(1000)
                    val vx = swVt?.xVelocity ?: 0f
                    swVt?.recycle(); swVt = null
                    if (swDrag) { finishSwDrag(ev.actionMasked == MotionEvent.ACTION_UP, vx); return true }
                    swDragOk = false
                }
                else -> if (swDrag) return true
            }
        }
        if (swipeOk && !swDrag) swipeGd.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun inContent(ev: MotionEvent): Boolean {
        val x = ev.rawX.toInt(); val y = ev.rawY.toInt()
        val r = android.graphics.Rect()
        if (!textScroll.getGlobalVisibleRect(r) || !r.contains(x, y)) return false
        if (::fastBar.isInitialized && fastBar.visibility == View.VISIBLE) {
            val rf = android.graphics.Rect()
            if (fastBar.getGlobalVisibleRect(rf) && rf.contains(x, y)) return false
        }
        for (b in listOf<View>(topBox, bottomBox)) {
            val rb = android.graphics.Rect()
            if (b.visibility == View.VISIBLE && b.getGlobalVisibleRect(rb) && rb.contains(x, y)) return false
        }
        return true
    }

    // ---------- hapus gambar: ketuk gambar, lalu tekan tanda silang ----------
    // ---------- tautan di teks: ketuk untuk membuka (mode baca) ----------
    private fun openLinkAt(x: Float, y: Float) {
        if (homeScroll.visibility == View.VISIBLE) return
        val lay = editor.layout ?: return
        val t = editor.text as? Spanned ?: return
        if (t.isEmpty()) return
        val yy = (y - editor.totalPaddingTop).toInt().coerceAtLeast(0)
        val line = lay.getLineForVertical(yy)
        if (yy > lay.getLineBottom(line)) return
        val xx = x - editor.totalPaddingLeft
        if (xx < lay.getLineLeft(line) - dp(6) || xx > lay.getLineRight(line) + dp(6)) return
        val off = lay.getOffsetForHorizontal(line, xx)
        val span = t.getSpans(maxOf(0, off - 1), minOf(t.length, off + 1), URLSpan::class.java).firstOrNull {
            val st = t.getSpanStart(it); val en = t.getSpanEnd(it)
            (off in st until en) || (off - 1 in st until en)
        }
        if (span != null) { followLink(span.url ?: return, t.substring(t.getSpanStart(span), t.getSpanEnd(span))); return }
        // URL polos di teks: ketuk di atas alamat https://... juga membukanya
        val a0 = maxOf(0, off - 400)
        val seg = t.subSequence(a0, minOf(t.length, off + 400)).toString()
        val m = Regex("https?://[^\\s<>\"\\u00A0\\uFFFC]+").findAll(seg).firstOrNull { a0 + it.range.first <= off && off <= a0 + it.range.last + 1 } ?: return
        followLink(m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"', '\u201D', '\u2019'))
    }

    private fun followLink(raw: String, label: String = "") {
        val href = raw.trim()
        if (href.isEmpty()) return
        val hasScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(href)
        if (hasScheme) { confirmOpenLink(href); return }
        if (epub && chapters.isNotEmpty()) {
            if (showFootnote(href, label)) return
            // tautan antar-bab: loncat langsung ke bab tujuan (bagian #anchor belum didukung, jadi mulai dari awal bab)
            if (href.startsWith("#")) { toast("Tautan ke bagian di bab ini"); return }
            val cur = chapters.getOrNull(shownIdx) ?: chapters.getOrNull(chIdx) ?: return
            val idx = hrefIdx(cur, href)
            if (idx >= 0) { pendingOff = -1; loadChapter(idx) } else toast("Tujuan tautan tidak ditemukan")
            return
        }
        toast("Tautan relatif tidak bisa dibuka")
    }

    /** Tautan catatan kaki: tampilkan isinya di kotak kecil tanpa meninggalkan posisi baca. false = bukan catatan kaki. */
    private fun showFootnote(href: String, label: String): Boolean {
        val frag = Uri.decode(href.substringAfter('#', ""))
        if (frag.isEmpty()) return false
        // hanya tautan yang memang tampak seperti penanda catatan; tautan daftar isi dan "kembali ke teks" tetap seperti biasa
        val marker = Regex("^[\\[(]?\\s*(\\d{1,4}|[*\u2020\u2021\u00a7]+|[ivxl]{1,6}|[a-z])\\s*[\\])]?$").matches(label.trim())
        val named = Regex("(?i)(fn|foot|note|ftn)").containsMatchIn(frag) && !Regex("(?i)(ref|back)").containsMatchIn(frag)
        if (!marker && !named) return false
        val cur = chapters.getOrNull(shownIdx) ?: chapters.getOrNull(chIdx) ?: return false
        val path = href.substringBefore('#')
        val file = if (path.isEmpty()) cur else java.io.File(cur.parentFile, Uri.decode(path))
        val note = try { htmlCore.footnote(file.readText(), frag)?.takeIf { it.isNotEmpty() } } catch (e: Throwable) { null } ?: return false
        val box = android.widget.ScrollView(this).apply {
            addView(TextView(context).apply { text = note; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface); setTextIsSelectable(true) })
        }
        // catatan panjang digulir di dalam kotak
        val wrap = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(dp(260), View.MeasureSpec.AT_MOST))
        }.apply { addView(box) }
        val idx = if (path.isEmpty()) -1 else hrefIdx(cur, href)
        if (idx >= 0 && idx != shownIdx)
            actionDialog("Catatan kaki", "", "Buka halaman", "Tutup", extra = wrap) { pendingOff = -1; loadChapter(idx) }
        else actionDialog("Catatan kaki", "", "Oke", "Tutup", extra = wrap) { }
        return true
    }

    private fun confirmOpenLink(url: String) {
        val l = url.lowercase()
        if (!(l.startsWith("http://") || l.startsWith("https://") || l.startsWith("mailto:") || l.startsWith("tel:"))) {
            toast("Jenis tautan ini tidak didukung"); return
        }
        val external = {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
            catch (e: Exception) { toast("Tidak ada aplikasi untuk membuka tautan ini") }
        }
        // halaman web: browser Versailles jadi pilihan utama; email dan telepon hanya bisa lewat aplikasi lain
        if (l.startsWith("http://") || l.startsWith("https://"))
            actionDialog("Buka tautan eksternal", url, "Versailles", "Batal", icon = "info", other = "Browser luar", onOther = { external() }) {
                startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("url", url))
            }
        else actionDialog("Buka tautan eksternal", url, "Buka", "Batal", icon = "info") { external() }
    }

    // ---------- simpan gambar dari isi cerita: tahan gambar di mode baca ----------
    private fun imageSpanAt(x: Float, y: Float): ImageSpan? {
        val lay = editor.layout ?: return null
        val t = editor.text as? Spanned ?: return null
        if (t.isEmpty()) return null
        val line = lay.getLineForVertical((y - editor.totalPaddingTop).toInt().coerceAtLeast(0))
        val im = t.getSpans(lay.getLineStart(line), lay.getLineEnd(line), ImageSpan::class.java)
            .firstOrNull { (it.drawable?.bounds?.width() ?: 0) >= dp(48) } ?: return null
        val left = editor.totalPaddingLeft + lay.getPrimaryHorizontal(t.getSpanStart(im))
        val w = im.drawable.bounds.width()
        return if (x < left - dp(8) || x > left + w + dp(8)) null else im
    }

    private fun imageBytesOf(im: ImageSpan): Pair<ByteArray, String>? {
        val src = im.source ?: ""
        try {
            if (src.startsWith("data:") && src.contains(",")) {
                val mime = src.substringBefore(',').removePrefix("data:").substringBefore(';').ifBlank { "image/png" }
                return Base64.decode(src.substringAfter(','), Base64.DEFAULT) to mime
            } else if (epub && chapters.isNotEmpty()) {
                val cur = chapters.getOrNull(shownIdx) ?: chapters.getOrNull(chIdx)
                val f = java.io.File(cur?.parentFile, Uri.decode(src.substringBefore('#').substringBefore('?')))
                if (f.isFile) return f.readBytes() to "image/*"
            }
        } catch (t: Throwable) { }
        return null
    }

    /** Gambar layar penuh (ImageViewer): cubit/ketuk dua kali untuk zoom, tombol bulat di kanan, keterangan gambar di bawah. */
    private fun showImageViewer(im: ImageSpan) {
        var bmp: Bitmap? = null
        imageBytesOf(im)?.first?.let { b ->
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                var ss = 1
                while (o.outWidth / ss > 4096 || o.outHeight / ss > 4096) ss *= 2
                bmp = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = ss })
            } catch (t: Throwable) { bmp = null }
        }
        if (bmp == null) bmp = (im.drawable as? BitmapDrawable)?.bitmap
        val shown = bmp ?: return toast("Gambar tidak bisa ditampilkan")
        ImageViewer.show(this, shown, imgAlts[im.source ?: ""], { saveImageSpan(im) })
    }

    private fun askSaveImage(im: ImageSpan) {
        (editor.text as? android.text.Spannable)?.let { android.text.Selection.removeSelection(it) }
        FBuilder(this) { pal() }.setTitle("Simpan gambar?")
            .setMessage(if (android.os.Build.VERSION.SDK_INT >= 29) "Gambar disimpan ke galeri (Pictures/FileViewer)." else "Pilih tempat menyimpan gambar.")
            .setPositiveButton("Simpan") { _, _ -> saveImageSpan(im) }
            .setNegativeButton("Batal", null).show()
    }

    private fun saveImageSpan(im: ImageSpan) {
        val src = im.source ?: ""
        var bytes: ByteArray? = null
        var mime = "image/png"
        try {
            if (src.startsWith("data:") && src.contains(",")) {
                mime = src.substringBefore(',').removePrefix("data:").substringBefore(';').ifBlank { "image/png" }
                bytes = Base64.decode(src.substringAfter(','), Base64.DEFAULT)
            } else if (epub && chapters.isNotEmpty()) {
                // berkas asli di dalam EPUB (kualitas penuh, bukan versi yang diperkecil untuk layar)
                val cur = chapters.getOrNull(shownIdx) ?: chapters.getOrNull(chIdx)
                val f = java.io.File(cur?.parentFile, Uri.decode(src.substringBefore('#').substringBefore('?')))
                if (f.isFile) {
                    bytes = f.readBytes()
                    mime = when (f.extension.lowercase()) { "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"; else -> "image/png" }
                }
            }
        } catch (t: Throwable) { bytes = null }
        if (bytes == null || bytes.isEmpty()) {
            // cadangan: simpan bitmap yang tampil di layar
            val bmp = (im.drawable as? BitmapDrawable)?.bitmap
            if (bmp != null) {
                val o = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.PNG, 100, o)
                bytes = o.toByteArray(); mime = "image/png"
            }
        }
        if (bytes == null || bytes.isEmpty()) { toast("Gambar ini tidak bisa disimpan"); return }
        mime = mime.lowercase().let { if (it == "image/jpg") "image/jpeg" else if (it.startsWith("image/")) it.substringBefore(';') else "image/png" }
        val ext = when (mime) { "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"; "image/png" -> "png"; else -> mime.substringAfter('/').substringBefore('+').ifBlank { "img" } }
        val base = currentName.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60).ifBlank { "gambar" }
        val name = "$base-${System.currentTimeMillis() % 1000000}.$ext"
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try {
                val cv = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FileViewer")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                val u = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: throw java.io.IOException(Lang.t("insert gagal", "insert failed"))
                contentResolver.openOutputStream(u)?.use { it.write(bytes) } ?: throw java.io.IOException(Lang.t("tulis gagal", "write failed"))
                cv.clear(); cv.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(u, cv, null, null)
                toast("Gambar tersimpan di Pictures/FileViewer")
            } catch (t: Throwable) { toast("Gagal menyimpan gambar: " + (t.message ?: t.javaClass.simpleName)) }
        } else {
            pendingImg = bytes
            saveImg.launch(name)
        }
    }

    private fun pickImageAt(x: Float, y: Float) {
        val lay = editor.layout ?: return
        val t = editor.text
        val line = lay.getLineForVertical((y - editor.totalPaddingTop).toInt().coerceAtLeast(0))
        val im = t.getSpans(lay.getLineStart(line), lay.getLineEnd(line), ImageSpan::class.java)
            .firstOrNull { (it.drawable?.bounds?.width() ?: 0) >= dp(48) }
        if (im == null) { hideDel(); return }
        val st = t.getSpanStart(im)
        val w = im.drawable.bounds.width()
        val left = editor.totalPaddingLeft + lay.getPrimaryHorizontal(st)
        if (x < left - dp(8) || x > left + w + dp(8)) { hideDel(); return }
        selImage = im
        delBtn.translationX = (left + w - dp(44)).coerceAtLeast(0f)
        delBtn.translationY = (editor.totalPaddingTop + lay.getLineTop(line) + dp(8)).toFloat()
        delBtn.visibility = View.VISIBLE; delBtn.bringToFront()
    }

    private fun hideDel() { selImage = null; delBtn.visibility = View.GONE }

    private fun deleteSelectedImage() {
        val im = selImage ?: return hideDel()
        val t = editor.text
        val a = t.getSpanStart(im); val b = t.getSpanEnd(im)
        hideDel()
        if (a < 0 || b < a) return
        t.delete(a, b)
        if (a > 0 && a < t.length && t[a - 1] == '\n' && t[a] == '\n') t.delete(a, a + 1)
    }

    /** Bilah atas/bawah langsung tersembunyi tanpa animasi (dipakai saat file dibuka: bilah beranda/editor tidak boleh sempat terlihat meluncur keluar). */
    private fun barsSnapHidden() {
        if (rBars == 2) return
        bottomBox.animate().cancel(); topBox.animate().cancel()
        barsHidden = true
        bottomBox.translationY = (if (bottomBox.height > 0) bottomBox.height else dp(200)).toFloat()
        topBox.translationY = -(if (topBox.height > 0) topBox.height else dp(200)).toFloat()
        bottomBox.alpha = 1f; topBox.alpha = 1f
    }

    private fun barsShow(show: Boolean) {
        if (show) { topBox.alpha = 1f; bottomBox.alpha = 1f }   // tirai awal (file dibuka dari luar) dilepas begitu bilah memang harus tampil
        if (!show) barsAfterEdit = false   // diketuk untuk menyembunyikan: kembali ke perilaku biasa (bawaan: tersembunyi)
        if (barsHidden == !show) return
        barsHidden = !show
        val dur = if (show) 360L else 280L
        val ip = if (show) EMPH else EMPH_OUT
        bottomBox.animate().translationY(if (show) 0f else bottomBox.height.toFloat()).setDuration(dur).setInterpolator(ip).start()
        topBox.animate().translationY(if (show) 0f else -topBox.height.toFloat()).setDuration(dur).setInterpolator(ip).start()
    }

    private fun swipeNav(dir: Int) {
        if (epub && ::colView.isInitialized && colView.visibility == View.VISIBLE) { colChapterTransition(dir, false); return }   // mode dua kolom: transisi sendiri
        val ok = epub && chIdx + dir in chapters.indices
        if (!ok || Math.abs(textScroll.translationX) > 1f || snapView != null) return   // masih bergeser
        slideOutAndGo(dir) { nav(dir) }
    }

    /** Pindah bab lewat daftar isi: bab lama bergeser keluar, bab tujuan bergeser masuk (arah mengikuti urutan bab). */
    private fun goToSlide(i: Int) {
        if (!epub || textScroll.visibility != View.VISIBLE || i == chIdx || i !in chapters.indices) { goTo(i); return }
        val d = if (i > chIdx) 1 else -1
        if (::colView.isInitialized && colView.visibility == View.VISIBLE) { colChapterTransition(d, false, i); return }
        if (Math.abs(textScroll.translationX) > 1f || snapView != null) return
        slideOutAndGo(d) { if (epub) goTo(i) else pendingIn = 0 }
    }

    private fun animateIn() {
        val d = pendingIn; pendingIn = 0
        if (d == 0 && showFading) return
        textScroll.animate().cancel()
        if (d == 0) { if (showFading) return; textScroll.translationX = 0f; textScroll.alpha = 1f; slideLayerOff(); return }
        textScroll.alpha = 1f
        slideLayerOn()
        handler.removeCallbacks(layerOff); handler.postDelayed(layerOff, 380)   // tanpa withEndAction: animasi tanpa aksi bisa jalan di RenderThread
        textScroll.translationX = d * textScroll.width.toFloat()   // bab baru masuk dari sisi arah geser
        textScroll.animate().translationX(0f).setDuration(300).setInterpolator(EMPH).start()
    }


    private fun setTitle2() {
        queueFmtState()   // format bisa berubah tanpa kursor bergeser
        refreshTopTools()
        title.text = if (homeScroll.visibility == View.VISIBLE) "Versailles reader" else (if (dirty || epubDirty) "● " else "") + currentName
    }

    private fun setEditing(on: Boolean) {
        if (on && convertedDoc) { toast("Editor hanya untuk file EPUB"); return }
        if (on) ensureFullText()
        val keepY = textScroll.scrollY   // setTextIsSelectable / movementMethod menaruh kursor di awal teks -> ScrollView ikut melompat ke atas
        if (on) barsAfterEdit = false else if (editing && rBars != 2) barsAfterEdit = true
        editing = on; hideDel()
        if (on) readAloud?.stop()
        fmtTouched = false
        loading = true
        if (on) {
            editor.setTextIsSelectable(false); editor.keyListener = keys
            editor.movementMethod = android.text.method.ArrowKeyMovementMethod.getInstance()
            editor.isFocusableInTouchMode = true; editor.showSoftInputOnFocus = true
        } else {
            editor.setTextIsSelectable(true); editor.keyListener = null; editor.showSoftInputOnFocus = false
        }
        loading = false
        if (on && hist.isEmpty()) snap()
        // taruh kursor di baris pertama yang sedang terlihat (bukan di awal teks) dan kembalikan posisi gulir
        editor.layout?.let { l ->
            val off = l.getLineStart(l.getLineForVertical((keepY - editor.top).coerceAtLeast(0)))
            (editor.text as? android.text.Spannable)?.let { android.text.Selection.setSelection(it, off.coerceIn(0, it.length)) }
        }
        textScroll.scrollTo(0, keepY)
        textScroll.post { textScroll.scrollTo(0, keepY); textScroll.postDelayed({ textScroll.scrollTo(0, keepY) }, 80) }
        refreshChrome()
    }

    private fun lst(k: String) = getSharedPreferences("r", 0).getString(k, "")!!.split("\n").filter { it.isNotBlank() }
    private fun putLst(k: String, l: List<String>) = getSharedPreferences("r", 0).edit().putString(k, l.take(if (k == "l") 120 else 30).joinToString("\n")).apply()
    /** Penggolongan berkas ada di Rust (media.rs): "video", "image", atau "". */
    private fun fileClass(name: String, mime: String = ""): String =
        if (EpubCore.available) htmlCore.fileClass(name, mime) ?: "" else ""
    private fun isMedia(name: String) = fileClass(name).isNotEmpty()

    /** Hanya bacaan yang dicatat; gambar dan video cukup dilihat saja. */
    private fun addRecent(uri: Uri, name: String) { if (!isMedia(name)) putRecent(uri, name) }
    private fun putRecent(uri: Uri, name: String) = putLst("l", listOf("$uri\t$name") + lst("l").filter { !it.startsWith("$uri\t") })

    private fun refreshFav() {
        val u = currentUri
        setIcon(btnFav, if (u != null && lst("fav").any { it.startsWith("$u\t") }) "star_fill" else "star")
    }

    private fun toggleFav() {
        val u = currentUri ?: return toast("Simpan file dulu")
        val l = lst("fav")
        putLst("fav", if (l.any { it.startsWith("$u\t") }) l.filter { !it.startsWith("$u\t") } else listOf("$u\t$currentName") + l)
        refreshFav()
    }

    private var pendingRestore: Trash.Item? = null
    private var pendingRename: Triple<Uri, String, String>? = null   // (file, nama lama, isian nama baru) menunggu izin folder

    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        val rn = pendingRename
        if (rn != null) {
            pendingRename = null
            if (u != null) {
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) {}
                doRename(rn.first, rn.second, rn.third, true, u)   // izin folder sudah ada: cari file di folder itu, ulangi sekali
            } else toast("Ganti nama dibatalkan")
            return@registerForActivityResult
        }
        val pr = pendingRestore
        if (pr != null) {
            pendingRestore = null
            if (u != null) {
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) {}
                val parent = DocumentsContract.buildDocumentUriUsingTree(u, DocumentsContract.getTreeDocumentId(u))
                if (Trash.restoreInto(this, pr, parent) != null) { Trash.delete(this, pr); toast("Dipulihkan: ${pr.name}") } else toast("Gagal memulihkan ke folder itu")
            }
            return@registerForActivityResult
        }
        if (u != null) {
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) {}
            val n = DocumentsContract.getTreeDocumentId(u).substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder" }
            putLst("dir", listOf("$u\t$n") + lst("dir").filter { !it.startsWith("$u\t") })
            if (getSharedPreferences("r", 0).getString("homeDir", "").isNullOrEmpty())
                getSharedPreferences("r", 0).edit().putString("homeDir", "$u\t$n").apply()
            goHome()
        }
    }

    /** Keluar dari bacaan: bila file dibuka dari luar (file manager), langsung kembali ke sana; selain itu ke beranda/daftar folder. */
    private fun leaveReader() {
        val e = extUri
        if (e != null && currentUri?.toString() == e.toString()) { savePos(); finish() } else goHome(true)
    }

    private fun goHome(resume: Boolean = false) {
        launchUri = null
        val r = if (resume) bResume else null
        if (bmSnap != null) restoreMarks() else savePos()
        closeBook(); dirty = false; epubDirty = false; homeFilter = ""; bTree = null   // cache isi folder dipertahankan (disegarkan di latar belakang), supaya kembali ke beranda tidak menunggu SAF
        if (r == null) bResume = null
        homeBox.removeAllViews()
        if (r != null) { editing = false; show(homeScroll); browse(r.first, r.second); return }
        // kepala halaman: Display Small M3, lalu satu kalimat penjelas (body large)
        homeBox.addView(TextView(this).apply {
            text = "Versailles reader"; M3.Type.apply(this, M3.Type.R.DisplaySmall, cFg); includeFontPadding = false
            AppStyle.appTypeface(this@MainActivity)?.let { typeface = it }; tag = "titleFont"
            setPadding(dp(4), dp(8), 0, dp(4))
        })
        homeBox.addView(TextView(this).apply {
            text = "Pembaca dan penyunting EPUB"; M3.Type.apply(this, M3.Type.R.BodyLarge, sch.onSurfaceVariant)
            setPadding(dp(4), dp(4), 0, dp(24))
        })
        // menu awal: grid 2 kolom, ubin sama ukuran dengan jarak rata
        homeBox.addView(homeGrid(listOf(
            homeTile("file", "Buka file", true) { openDoc.launch(arrayOf("*/*")) },
            homeTile("folder", "+ Folder", false) { pickTree.launch(null) },
            homeTile("merge", "Gabung EPUB", false) { launchTools(Intent(this@MainActivity, ToolsActivity::class.java).putExtra("mode", "merge")) },
            homeTile("download", "Unduh Cerita", false) { launchTools(Intent(this@MainActivity, ToolsActivity::class.java).putExtra("mode", "wattpad")) },
            homeTile("layers", "Proses banyak EPUB", false) { launchTools(Intent(this@MainActivity, ToolsActivity::class.java).putExtra("mode", "batch")) },
            homeTile("globe", "Perpustakaan online", false) { launchTools(Intent(this@MainActivity, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) },
            homeTile("upload", "Unggah", false) { pickShareFiles.launch(arrayOf("*/*")) },   // pilih file lalu kirim lewat menu Bagikan
            homeTile("edit", "Tulis cerita", false) { newStory() }
        ), 2, 12, stretchLast = true))
        homeBox.addView(EditText(this).apply {
            homeSearchField = this
            hint = "Cari file"; M3.Type.apply(this, M3.Type.R.BodyLarge); setSingleLine()
            Themed.field(this, pal())
            Ed.searchBar(this, sch)   // search bar M3: pil surfaceContainerHigh dengan ikon cari
            withIcon(this, "search", sch.onSurfaceVariant, 20, 12)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { homeFilter = s.toString(); rebuildLists() }
                override fun afterTextChanged(s: Editable?) {}
            })
        })
        homeBox.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; setPadding(0, dp(12), 0, dp(4))
            addView(LinearLayout(this@MainActivity).apply { isBaselineAligned = false; addView(tagPill("Cari isi semua buku", false) { allBooksSearchDialog() }) })
        })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        homeBox.addView(listBox)
        rebuildLists()
        editing = false; show(homeScroll)
    }

    private fun homeTile(ic: String, label: String, filled: Boolean, f: () -> Unit): View = homeTile(ic, label, filled, null, f)

    private fun homeTile(ic: String, label: String, filled: Boolean, onLong: (() -> Unit)?, f: () -> Unit): View {
        val fg = if (filled) sch.onPrimaryContainer else sch.onSurface   // aksi utama = primaryContainer, lainnya = surfaceContainerHigh
        val icc = if (filled) sch.onPrimaryContainer else sch.primary
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            Ed.tile(this, sch, filled)
            addView(ImageView(context).apply {
                setIcon(this, ic, icc)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            })
            addView(TextView(context).apply {
                text = Lang.tr(label); M3.Type.apply(this, M3.Type.R.LabelLarge, fg); gravity = Gravity.CENTER
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, 0)
            })
            setOnClickListener { f() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
    }

    /** Susun tampilan jadi grid [cols] kolom; tinggi ubin sama dan jarak antar ubin rata. */
    private fun homeGrid(cells: List<View>, cols: Int, gap: Int = 12, cellH: Int = 84, stretchLast: Boolean = false): View {
        val g = dp(gap)
        val h = if (cellH > 0) dp(cellH) else -2   // cellH <= 0: tinggi mengikuti isi
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            cells.chunked(cols).forEachIndexed { ri, rowCells ->
                addView(LinearLayout(context).apply {
                                        rowCells.forEachIndexed { ci, c ->
                        addView(c, LinearLayout.LayoutParams(0, h, 1f).apply { if (g == 0) { if (ci > 0) leftMargin = -dp(1) } else if (ci < (if (stretchLast) rowCells.size else cols) - 1) rightMargin = g })
                    }
                    if (!stretchLast) for (ci in rowCells.size until cols) addView(View(context), LinearLayout.LayoutParams(0, h, 1f).apply { if (g == 0) { if (ci > 0) leftMargin = -dp(1) } else if (ci < cols - 1) rightMargin = g })
                }, LinearLayout.LayoutParams(-1, -2).apply { if (ri > 0) topMargin = if (g == 0) -dp(1) else g })
            }
        }
    }

    private fun rebuildLists() {
        listBox.removeAllViews()
        shelfFrom = 0; shelfTo = 0; dirFrom = 0; dirTo = 0
        fun sect(title: String, key: String, folder: Boolean) {
            val items = lst(key).map { it.split("\t") }.filter { it.size >= 2 && it[1].contains(homeFilter, true) }
            if (items.isEmpty()) return
            if (folder) listBox.addView(LinearLayout(this).apply {   // judul + pilihan list/grid (sama seperti Rak buku)
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
                addView(sectionHead(title).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
                addView(perPageChip("dir", "Folder per halaman") { smoothRebuild() })
                addView(shelfToggle("list", !dirGrid) { switchView(true, false) })
                addView(shelfToggle("grid", dirGrid) { switchView(true, true) })
            }) else listBox.addView(sectionHead(title))
            if (folder) dirFrom = listBox.childCount
            pageTop[key] = listBox.childCount
            val cellsOrRows = pageSlice(key, homeFilter, items).map { p ->
                val u = p[0]; val n = p[1]
                val onLong: (() -> Unit)? = if (key == "l") null else ({
                    FBuilder(this) { pal() }.setTitle(if (folder) "Hapus folder?" else "Hapus dari favorit?")
                        .setMessage(Lang.t("\"$n\" akan dihapus dari beranda. ${if (folder) "Foldernya sendiri tidak dihapus." else "Filenya sendiri tidak dihapus."}", "\"$n\" will be removed from the home screen. ${if (folder) "The folder itself isn't deleted." else "The file itself isn't deleted."}"))
                        .setPositiveButton("Hapus") { _, _ -> putLst(key, lst(key).filter { it != p.joinToString("\t") }); rebuildLists() }
                        .setNegativeButton("Batal", null).show()
                    Unit
                })
                val open: () -> Unit = { val t = Uri.parse(u); browse(t, p.getOrNull(2) ?: DocumentsContract.getTreeDocumentId(t)) }
                if (folder) { if (dirGrid) dirCell(n, onLong, open) else row("folder", n, "Folder", "folder", onLong) { open() } }
                else row("file", n, progSub(u), n.substringAfterLast('.', "file").take(5), onLong, u) { openUri(Uri.parse(u)) }
            }
            if (folder && dirGrid) listBox.addView(homeGrid(cellsOrRows, gridCols, 12, 0)) else cellsOrRows.forEach { listBox.addView(it) }
            pagerView(key, items.size) { smoothRebuild() }?.let { listBox.addView(it) }
            if (folder) dirTo = listBox.childCount
        }
        continueCard()
        sect("Favorit", "fav", false); sect("Folder", "dir", true)
        shelfSection()   // beranda: folder yang ditambahkan + rak buku saja; isi folder tidak ditampilkan di sini (buka foldernya untuk melihat isinya)
        if (listBox.childCount == 0) listBox.addView(TextView(this).apply { text = "Belum ada file. Ketuk Buka file atau + Folder."; M3.Type.apply(this, M3.Type.R.BodyLarge, sch.onSurfaceVariant); setPadding(0, dp(24), 0, 0) })
    }

    // ---------- Rak buku: sampul, progres, tag, pencarian judul ----------
    private fun tagsOf(k: String): List<String> = (getSharedPreferences("tg", 0).getString(k, "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
    private fun setTags(k: String, l: List<String>) = getSharedPreferences("tg", 0).edit().putString(k, l.distinct().joinToString(",")).apply()
    private fun allTags(): List<String> = getSharedPreferences("tg", 0).all.values.filterIsInstance<String>()
        .flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()

    private fun progPct(uri: String): Int? =
        getSharedPreferences("prog", 0).getString(keyOf(Uri.parse(uri)), null)?.substringBefore('|')?.toIntOrNull()

    private fun tagPill(label: String, on: Boolean, act: () -> Unit) = TextView(this).apply {
        text = label; M3.Type.apply(this, M3.Type.R.LabelLarge, if (on) sch.onSecondaryContainer else sch.onSurfaceVariant)
        setPadding(dp(14), dp(8), dp(14), dp(8)); minHeight = dp(36); gravity = Gravity.CENTER_VERTICAL
        Ed.chip(this, sch, on)   // filter chip M3: terpilih = secondaryContainer + centang
        AppStyle.apply(this@MainActivity, this)   // font aplikasi dipasang SEBELUM diukur, supaya teks tidak bergoyang
        setOnClickListener { act() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(10), 0) }
    }

    // ---------- satu file, satu buku: alamat berbeda untuk file yang sama digabung (aturannya di Rust) ----------
    /** [[alamat, nama, ukuran]]; ukuran hanya ditanyakan untuk nama yang perlu dibandingkan. */
    private fun shelfJson(rows: List<List<String>>, needSize: (String) -> Boolean): String {
        val a = org.json.JSONArray()
        rows.forEach { a.put(org.json.JSONArray().put(it[0]).put(it[1]).put(if (needSize(it[1])) docSize(Uri.parse(it[0])) else -1L)) }
        return a.toString()
    }

    private fun mergedShelf(rows: List<List<String>>): List<List<String>> {
        if (!EpubCore.available) return rows
        val count = rows.groupingBy { it[1] }.eachCount()
        return try {
            val keep = org.json.JSONArray(htmlCore.shelf(shelfJson(rows) { (count[it] ?: 0) > 1 }) ?: return rows)
            (0 until keep.length()).map { rows[keep.getInt(it)] }
        } catch (e: Throwable) { rows }
    }

    /** Keluarkan dari rak, termasuk alamat lain dari file yang sama (kalau tidak, kembarannya muncul lagi). */
    private fun removeFromShelf(uri: String) {
        val rows = lst("l").map { it.split("\t") }.filter { it.size >= 2 }
        val name = rows.firstOrNull { it[0] == uri }?.get(1)
        val size = if (name == null) -1L else docSize(Uri.parse(uri))
        putLst("l", lst("l").filter { l ->
            val p = l.split("\t")
            p[0] != uri && !(size >= 0 && p.getOrNull(1) == name && docSize(Uri.parse(p[0])) == size)
        })
    }

    /** File ini terakhir dibaca lewat alamat lain: bawa posisi dan progres bacanya ke alamat ini. */
    private fun adoptTwin(uri: Uri, name: String) {
        if (!EpubCore.available || name.isEmpty()) return
        val rows = lst("l").map { it.split("\t") }.filter { it.size >= 2 }
        if (rows.none { it[1] == name && it[0] != uri.toString() }) return
        val other = try { htmlCore.twin(shelfJson(rows) { it == name }, uri.toString(), name, docSize(uri)) } catch (e: Throwable) { null }
        if (other.isNullOrEmpty()) return
        val from = keyOf(Uri.parse(other)); val to = keyOf(uri)
        for (n in listOf("pos", "prog", "bm", "tg")) {
            val sp = getSharedPreferences(n, 0)
            val v = sp.getString(from, null) ?: continue
            // posisi dan progres mengikuti yang terbaru; penanda dan tag hanya diisi bila di sini belum ada
            if (n == "pos" || n == "prog" || !sp.contains(to)) sp.edit().putString(to, v).apply()
        }
        val hl = getSharedPreferences("hl", 0)
        if (hl.all.keys.none { it.startsWith("hl_${to}_") }) {
            val ed = hl.edit()
            for ((k, v) in hl.all) if (k.startsWith("hl_${from}_") && v is String) ed.putString("hl_${to}_" + k.removePrefix("hl_${from}_"), v)
            ed.apply()
        }
    }

    // ---------- kelompokkan rak: penulis, seri, grup (koleksi), tag, subjek, status ----------
    private var groupBy: String
        get() = getSharedPreferences("s", 0).getString("groupBy", "") ?: ""
        set(v) { getSharedPreferences("s", 0).edit().putString("groupBy", v).apply() }
    private var openGroup: String? = null   // kelompok yang sedang dibuka (null = tampilan kartu kelompok)
    private var groupScrollY = 0
    private var facetsLoading = false

    // ---------- lanjutkan membaca ----------
    private fun continueCard() {
        if (homeFilter.isNotEmpty() || !EpubCore.available) return
        val rows = lst("l").map { it.split("\t") }.filter { it.size >= 2 }
        val prog = getSharedPreferences("prog", 0)
        val percents = org.json.JSONArray()
        rows.forEach { percents.put(prog.getString(keyOf(Uri.parse(it[0])), null)?.substringBefore('|')?.toIntOrNull() ?: 0) }
        val i = try { htmlCore.continuePick(percents.toString())?.toIntOrNull() ?: -1 } catch (e: Throwable) { -1 }
        if (i !in rows.indices) return
        listBox.addView(sectionHead("Lanjutkan membaca"))
        listBox.addView(shelfRow(rows[i][0], rows[i][1]))
    }

    // ---------- rating & catatan ----------
    private fun rateDialog(uris: List<String>) {
        val sp = getSharedPreferences("rate", 0)
        val old = if (uris.size == 1) sp.getString(keyOf(Uri.parse(uris[0])), "") ?: "" else ""
        var stars = old.substringBefore('|').toIntOrNull() ?: 0
        val views = ArrayList<TextView>()
        fun paint() = views.forEachIndexed { i, v -> v.text = if (i < stars) "★" else "☆" }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        for (n in 1..5) row.addView(TextView(this).apply {
            textSize = 32f; setTextColor(sch.primary); setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { stars = if (stars == n) 0 else n; paint() }
            views.add(this)
        })
        paint()
        val et = EditText(this).field().apply { hint = "Catatan singkat (opsional)"; setText(old.substringAfter('|', "")) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(row); addView(et) }
        FBuilder(this) { pal() }.setTitle("Rating & catatan").setView(padded(box))
            .setPositiveButton("Simpan") { _, _ ->
                val ed = sp.edit()
                val note = et.text.toString().trim()
                uris.forEach { val k = keyOf(Uri.parse(it)); if (stars == 0 && note.isEmpty()) ed.remove(k) else ed.putString(k, "$stars|$note") }
                ed.apply(); rebuildLists()
            }
            .setNegativeButton("Batal", null).show()
    }

    // ---------- pilih banyak buku ----------
    private fun selectBooks() {
        val rows = mergedShelf(lst("l").map { it.split("\t") }.filter { it.size >= 2 })
        if (rows.isEmpty()) return
        val on = BooleanArray(rows.size)
        FBuilder(this) { pal() }.setTitle("Pilih buku")
            .setMultiChoiceItems(rows.map { it[1] }.toTypedArray(), on) { _, i, v -> on[i] = v }
            .setPositiveButton("Lanjut") { _, _ ->
                val uris = rows.indices.filter { on[it] }.map { rows[it][0] }
                if (uris.isEmpty()) toast("Belum ada buku yang dipilih") else bulkActions(uris)
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun bulkActions(uris: List<String>) {
        fun askName(title: String, done: (String) -> Unit) {
            val et = EditText(this).field().apply { setSingleLine() }
            FBuilder(this) { pal() }.setTitle(title).setView(padded(et))
                .setPositiveButton("Simpan") { _, _ -> et.text.toString().trim().replace(",", " ").let { if (it.isNotEmpty()) { done(it); rebuildLists() } } }
                .setNegativeButton("Batal", null).show()
        }
        val keys = uris.map { keyOf(Uri.parse(it)) }
        FBuilder(this) { pal() }.setTitle(Lang.t("${uris.size} buku dipilih", "${uris.size} books selected"))
            .setItems(arrayOf(Lang.tr("Tambah tag"), Lang.tr("Masukkan ke grup"), Lang.tr("Beri rating"), Lang.tr("Keluarkan dari rak"))) { _, w ->
                when (w) {
                    0 -> askName("Tambah tag") { tag -> keys.forEach { setTags(it, tagsOf(it) + tag) } }
                    1 -> askName("Masukkan ke grup") { g -> colPrefs().edit().putString(g, (colBooks(g) + keys).joinToString("\n")).apply() }
                    2 -> rateDialog(uris)
                    else -> { uris.forEach { removeFromShelf(it) }; rebuildLists() }
                }
            }
            .setNegativeButton("Batal", null).show()
    }

    // ---------- buku kembar dan file rusak dalam satu folder ----------
    private val pickScanDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree -> if (tree != null) scanFolder(tree) }

    private class Found(val uri: Uri, val name: String, val size: Long)

    private fun scanFolder(tree: Uri) {
        if (!EpubCore.available) return
        toast("Memeriksa folder…")
        Thread {
            val files = ArrayList<Found>()
            val types = setOf("epub", "pdf", "mobi", "azw", "azw3", "fb2", "cbz", "txt")
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)
            fun walk(id: String, depth: Int) {
                if (depth > 6 || files.size >= 3000) return
                contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val child = c.getString(0); val name = c.getString(1) ?: continue
                        if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(child, depth + 1)
                        else if (name.substringAfterLast('.', "").lowercase() in types)
                            files.add(Found(DocumentsContract.buildDocumentUriUsingTree(tree, child), name, c.getLong(3)))
                    }
                }
            }
            val lines = ArrayList<Pair<String, Found?>>()   // teks, file yang dibuka saat diketuk
            try {
                walk(DocumentsContract.getTreeDocumentId(tree), 0)
                // kembar: hanya file yang ukurannya sama yang isinya dibandingkan
                val sizes = org.json.JSONArray(files.map { it.size })
                val cand = org.json.JSONArray(htmlCore.sameSizes(sizes.toString()) ?: "[]")
                val picked = (0 until cand.length()).map { files[cand.getInt(it)] }
                val hashes = org.json.JSONArray()
                picked.forEach { f ->
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    val ok = try {
                        contentResolver.openInputStream(f.uri)?.use { s -> val buf = ByteArray(65536); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }; true } ?: false
                    } catch (e: Exception) { false }
                    hashes.put(org.json.JSONArray().put(if (ok) md.digest().joinToString("") { "%02x".format(it) } else ""))
                }
                val groups = org.json.JSONArray(htmlCore.groupBooks(hashes.toString()) ?: "[]")
                for (g in 0 until groups.length()) {
                    val pair = groups.getJSONArray(g); val idx = pair.getJSONArray(1)
                    if (pair.getString(0).isEmpty() || idx.length() < 2) continue
                    lines.add(Lang.t("Kembar:", "Duplicates:") to null)
                    for (k in 0 until idx.length()) picked[idx.getInt(k)].let { lines.add("   " + it.name to it) }
                }
                // rusak: EPUB yang arsipnya tidak bisa dibaca sampai habis atau tanpa berkas OPF
                files.filter { it.name.endsWith(".epub", true) }.forEach { f ->
                    val ok = try {
                        var opf = false
                        contentResolver.openInputStream(f.uri)?.use { s ->
                            val zip = java.util.zip.ZipInputStream(s.buffered()); val buf = ByteArray(65536)
                            var e = zip.nextEntry
                            while (e != null) { if (e.name.endsWith(".opf", true)) opf = true; while (zip.read(buf) >= 0) { }; e = zip.nextEntry }
                        }
                        opf
                    } catch (e: Throwable) { false }
                    if (!ok) lines.add(Lang.t("Rusak: ", "Broken: ") + f.name to f)
                }
            } catch (e: Throwable) { lines.add(Lang.t("Folder tidak bisa dibaca seluruhnya.", "The folder could not be fully read.") to null) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (lines.isEmpty()) lines.add(Lang.t("Tidak ada buku kembar atau rusak dari ${files.size} file.", "No duplicate or broken books in ${files.size} files.") to null)
                FBuilder(this) { pal() }.setTitle("Cek kembar & rusak")
                    .setItems(lines.map { it.first }.toTypedArray()) { _, i -> lines[i].second?.let { openUri(it.uri) } }
                    .setPositiveButton("Tutup", null).show()
            }
        }.start()
    }

    private fun reminderDialog() {
        val at = ReadReminder.hour(this)
        val pick = android.app.TimePickerDialog(this, { _, h, m ->
            if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 21)
            ReadReminder.set(this, h * 60 + m); toast("Pengingat dipasang")
        }, if (at < 0) 20 else at / 60, if (at < 0) 0 else at % 60, true)
        if (at >= 0) pick.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, Lang.tr("Matikan")) { _, _ -> ReadReminder.set(this, -1); toast("Pengingat dimatikan") }
        pick.show()
    }

    private fun groupRow(body: LinearLayout) {
        body.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; setPadding(0, dp(4), 0, dp(12))
            addView(LinearLayout(this@MainActivity).apply {
                isBaselineAligned = false
                listOf("Buku" to "", "Penulis" to "a", "Seri" to "s", "Grup" to "c", "Tag" to "t", "Subjek" to "j", "Status" to "st", "Rating" to "r").forEach { (name, key) ->
                    addView(tagPill(name, groupBy == key) { groupBy = key; openGroup = null; refreshShelf() })
                }
                addView(tagPill("☑ Pilih buku", false) { selectBooks() })
                addView(tagPill("Cek kembar & rusak", false) { pickScanDir.launch(null) })
            })
        })
    }

    /** Label satu buku untuk pengelompokan yang dipilih. */
    private fun labelsOf(uri: String, cols: List<Pair<String, Set<String>>>): List<String> {
        val k = keyOf(Uri.parse(uri))
        return when (groupBy) {
            "c" -> cols.filter { k in it.second }.map { it.first }
            "t" -> tagsOf(k)
            "r" -> (getSharedPreferences("rate", 0).getString(k, "")?.substringBefore('|')?.toIntOrNull() ?: 0).let { if (it > 0) listOf("★".repeat(it)) else emptyList() }
            "st" -> {
                val p = getSharedPreferences("prog", 0).getString(k, null)?.substringBefore('|')?.toIntOrNull() ?: 0
                listOf(Lang.tr(if (p >= 99 || "Selesai" in tagsOf(k)) "Selesai" else if (p > 0) "Sedang dibaca" else "Belum dibaca"))
            }
            else -> try {
                val a = org.json.JSONObject(getSharedPreferences("facets", 0).getString(k, "") ?: "").getJSONArray(groupBy)
                (0 until a.length()).map { a.getString(it) }
            } catch (e: Exception) { emptyList() }
        }
    }

    /** Baca penulis/seri/subjek buku yang belum tercatat, di latar belakang. Hanya file OPF yang dibaca. */
    private fun loadFacets(uris: List<String>) {
        val sp = getSharedPreferences("facets", 0)
        val todo = uris.filter { !sp.contains(keyOf(Uri.parse(it))) }
        if (todo.isEmpty() || facetsLoading) return
        facetsLoading = true
        Thread {
            for (u in todo) {
                var result = "{}"   // bukan EPUB atau tidak terbaca: dicatat kosong supaya tidak dicoba terus
                try {
                    contentResolver.openInputStream(Uri.parse(u))?.use { input ->
                        val zip = java.util.zip.ZipInputStream(input.buffered())
                        var e = zip.nextEntry
                        while (e != null) {
                            if (e.name.endsWith(".opf", true)) { result = htmlCore.facets(zip.readBytes().toString(Charsets.UTF_8)) ?: "{}"; break }
                            e = zip.nextEntry
                        }
                    }
                } catch (e: Throwable) { }
                sp.edit().putString(keyOf(Uri.parse(u)), result).apply()
            }
            runOnUiThread { facetsLoading = false; if (!isDestroyed && homeScroll.visibility == View.VISIBLE) smoothRebuild() }
        }.start()
    }

    private fun groupedShelf(body: LinearLayout, shown: List<List<String>>) {
        if (groupBy in setOf("a", "s", "j")) loadFacets(shown.map { it[0] })
        val cols = if (groupBy == "c") collections().map { it to colBooks(it).toSet() } else emptyList()
        val input = org.json.JSONArray()
        shown.forEach { input.put(org.json.JSONArray(labelsOf(it[0], cols))) }
        // urut Nama: kartu diurutkan menurut nama kelompok; urutan lain: mengikuti urutan bukunya
        val json = try { htmlCore.groupCards(input.toString(), shelfSort == 0, shelfAsc) } catch (e: Throwable) { null }
        val groups = org.json.JSONArray(json ?: "[]")
        if (facetsLoading) body.addView(TextView(this).apply { text = "Membaca data buku…"; setTextColor(sch.onSurfaceVariant); setPadding(dp(4), dp(8), 0, dp(8)) })
        val all = (0 until groups.length()).map { g ->
            val pair = groups.getJSONArray(g)
            val idx = pair.getJSONArray(1)
            pair.getString(0) to (0 until idx.length()).map { shown[idx.getInt(it)] }
        }
        val current = all.firstOrNull { it.first == openGroup }
        if (current == null && !facetsLoading) openGroup = null
        if (current != null) {
            val (label, items) = current
            body.addView(backRow(label.ifEmpty { Lang.t("Lainnya", "Other") } + "  (${items.size})") { closeGroup() })
            val page = pageSlice("group", "$groupBy|$label|$homeFilter|$shelfSort|$shelfAsc", items)
            pageTop["group"] = body.childCount
            if (shelfGrid) body.addView(homeGrid(page.map { shelfCell(it[0], it[1]) }, gridCols, 12, 0))
            else page.forEach { body.addView(shelfRow(it[0], it[1])) }
            pagerView("group", items.size) { refreshShelf() }?.let { body.addView(it) }
            return
        }
        val page = pageSlice("shelf", "$groupBy|$homeFilter|$homeTag|$homeCol|$shelfSort|$shelfAsc", all)
        pageTop["shelf"] = body.childCount
        // kartu kelompok minimal 2 kolom supaya sampul mininya tetap terbaca
        val cols2 = gridCols.coerceAtLeast(2)
        body.addView(homeGrid(page.map { groupCard(it.first, it.second, cols2) }, cols2, 12, 0))
        pagerView("shelf", all.size) { refreshShelf() }?.let { body.addView(it) }
    }

    /** Kartu satu kelompok: sampai 4 sampul mini (2 x 2) di dalam kartu, nama kelompok di bawahnya. */
    private fun groupCard(label: String, items: List<List<String>>, colsN: Int): View {
        val cw = (resources.displayMetrics.widthPixels - dp(40) - (colsN - 1) * dp(12)) / colsN
        val pad = (cw * 0.07f).toInt()
        val gap = (cw * 0.035f).toInt()
        val mw = (cw - 2 * pad - gap) / 2
        val mh = (mw * 1.52f).toInt()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(if (sch.dark) sch.surfaceContainerHigh else sch.surfaceContainerLowest)
                cornerRadius = dp(8).toFloat()
            }
            elevation = dp(2).toFloat()
        }
        items.take(4).chunked(2).forEachIndexed { ri, pairItems ->
            val row = LinearLayout(this)
            pairItems.forEachIndexed { ci, item ->
                row.addView(miniCover(item[0], item[1]), LinearLayout.LayoutParams(mw, mh).apply { if (ci > 0) leftMargin = gap })
            }
            card.addView(row, LinearLayout.LayoutParams(-2, -2).apply { if (ri > 0) topMargin = gap })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; clipToPadding = false; clipChildren = false
            addView(card, LinearLayout.LayoutParams(-1, (cw * 1.45f).toInt()))
            addView(TextView(context).apply {
                text = label.ifEmpty { Lang.t("Lainnya", "Other") }
                M3.Type.apply(this, M3.Type.R.TitleSmall, sch.onSurface); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(8), 0, dp(8))
            })
            setOnClickListener {
                groupScrollY = homeScroll.scrollY
                openGroup = label; refreshShelf()
                homeScroll.post {
                    val box = shelfBody ?: return@post
                    val r = android.graphics.Rect()
                    homeScroll.offsetDescendantRectToMyCoords(box, r)
                    homeScroll.scrollTo(0, r.top)
                }
            }
        }
    }

    private fun miniCover(u: String, n: String): View {
        val k = keyOf(Uri.parse(u))
        val cover = RoundImageView(this).apply { tag = k; Ed.clip(this, 4f) }
        val frame = FrameLayout(this).apply {
            Ed.iconTile(this, sch)
            // judul tampil selama (atau bila) buku tak punya sampul
            addView(TextView(context).apply {
                tag = "fb_$k"; text = n.substringBeforeLast('.'); gravity = Gravity.CENTER
                M3.Type.apply(this, M3.Type.R.LabelSmall, sch.onSecondaryContainer); textSize = M3.ui(9f); maxLines = 5; ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(3), dp(3), dp(3), dp(3))
            }, FrameLayout.LayoutParams(-1, -1))
            addView(cover, FrameLayout.LayoutParams(-1, -1))
        }
        // dipanggil setelah sampul punya induk, supaya judul cadangan bisa disembunyikan
        if (n.substringAfterLast('.', "").lowercase() == "epub") loadCover(u, k, cover)
        return frame
    }

    /** Panah dan tulisan sebagai dua tampilan terpisah, supaya pasti sejajar di tengah. */
    private fun backRow(label: String, onClick: () -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44); setPadding(dp(8), 0, dp(12), 0)
        addView(ImageView(context).apply { AppIcons.set(context, this, "chev_l", accent) }, LinearLayout.LayoutParams(dp(18), dp(18)))
        addView(TextView(context).apply {
            text = label; M3.Type.apply(this, M3.Type.R.LabelLarge, accent); Ed.text(this, sch)
            includeFontPadding = false; gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        setOnClickListener { onClick() }
    }

    private fun closeGroup() {
        openGroup = null; refreshShelf()
        homeScroll.post { homeScroll.scrollTo(0, groupScrollY) }
    }

    private fun shelfSection() {
        val all = mergedShelf(lst("l").map { it.split("\t") }.filter { it.size >= 2 })
        if (all.isEmpty()) return
        listBox.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
            addView(TextView(context).apply { text = "Rak buku"; M3.Type.apply(this, M3.Type.R.TitleLarge, cFg) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(shelfToggle("list", !shelfGrid) { switchShelf(false) })
            addView(shelfToggle("grid", shelfGrid) { switchShelf(true) })
            addView(shelfToggle("book", false) { coverOptionsDialog() })   // opsi sampul: hanya sampul tanpa judul, efek buku
        })
        // isi rak punya wadah sendiri (seperti layar folder): ganti urutan/filter hanya membangun ulang wadah ini
        shelfBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listBox.addView(shelfBody)
        fillShelf(all)
    }

    private var shelfBody: LinearLayout? = null

    private fun refreshShelf() {
        val box = shelfBody
        if (box == null || box.parent !== listBox) { smoothRebuild(); return }
        smoothRebuild(box) { box.removeAllViews(); fillShelf(mergedShelf(lst("l").map { it.split("\t") }.filter { it.size >= 2 })) }
    }

    private fun fillShelf(all: List<List<String>>) {
        val body = shelfBody ?: return
        val tags = allTags()
        if (homeTag.isNotEmpty() && homeTag !in tags) homeTag = ""
        if (tags.isNotEmpty()) body.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; setPadding(0, dp(4), 0, dp(12))
            addView(LinearLayout(this@MainActivity).apply {
                isBaselineAligned = false
                addView(tagPill("Semua", homeTag.isEmpty()) { homeTag = ""; refreshShelf() })
                tags.forEach { tg -> addView(tagPill(tg, homeTag == tg) { homeTag = if (homeTag == tg) "" else tg; refreshShelf() }) }
            })
        })
        // koleksi / rak: kelompok buku buatan sendiri (satu buku boleh ada di beberapa koleksi)
        val cols = collections()
        if (homeCol.isNotEmpty() && homeCol !in cols) homeCol = ""
        body.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; setPadding(0, dp(4), 0, dp(12))
            addView(LinearLayout(this@MainActivity).apply {
                isBaselineAligned = false
                addView(tagPill(if (cols.isEmpty()) "Koleksi: belum ada" else "Semua koleksi", homeCol.isEmpty()) { homeCol = ""; refreshShelf() })
                cols.forEach { c ->
                    addView(tagPill("$c (${colBooks(c).size})", homeCol == c) { homeCol = if (homeCol == c) "" else c; refreshShelf() }.apply {
                        setOnLongClickListener { collectionMenu(c); true }
                    })
                }
                addView(tagPill("+ Koleksi", false) { newCollectionDialog(null) })
            })
        })
        body.addView(sortRow(listOf("Terakhir dibuka" to 3, "Nama" to 0, "Tanggal" to 1, "Ukuran" to 2), shelfSort, shelfAsc) { k, a -> shelfSort = k; shelfAsc = a; refreshShelf() })
        groupRow(body)
        val colSet = if (homeCol.isEmpty()) emptySet() else colBooks(homeCol)
        // saringan dan urutan diputuskan di Rust (shelfview.rs); Kotlin hanya mengumpulkan data tiap buku
        val inCol = all.filter { homeCol.isEmpty() || keyOf(Uri.parse(it[0])) in colSet }
        if (shelfSort == 1 || shelfSort == 2) { docMeta(""); refreshMetaAsync(inCol.map { it[0] }) }   // urutan dari cache; dicek ulang di latar belakang
        val books = org.json.JSONArray()
        inCol.forEach { b ->
            val tg = if (homeTag.isEmpty()) emptyList() else tagsOf(keyOf(Uri.parse(b[0]))).toList()
            val meta = if (shelfSort == 1 || shelfSort == 2) docMeta(b[0]) else null
            books.put(org.json.JSONArray().put(b[1]).put(org.json.JSONArray(tg)).put(true).put(meta?.first ?: 0L).put(meta?.second ?: 0L))
        }
        val query = org.json.JSONObject().put("q", homeFilter).put("tag", homeTag).put("sort", shelfSort).put("asc", shelfAsc).put("books", books)
        val order = if (EpubCore.available) htmlCore.shelfView(query.toString()) else null
        // tanpa modul Rust: tampilkan apa adanya
        val shown = if (order == null) inCol else org.json.JSONArray(order).let { o -> (0 until o.length()).map { inCol[o.getInt(it)] } }
        shelfFrom = 0
        if (groupBy.isNotEmpty() && EpubCore.available && shown.isNotEmpty()) { groupedShelf(body, shown); shelfTo = 0; return }
        val pageItems = pageSlice("shelf", "$homeFilter|$homeTag|$homeCol|$shelfSort|$shelfAsc", shown)
        if (shown.isEmpty()) body.addView(TextView(this).apply { text = "Tidak ada buku yang cocok."; setTextColor(sch.onSurfaceVariant); setPadding(0, dp(8), 0, dp(8)) })
        pageTop["shelf"] = body.childCount
        if (shelfGrid) body.addView(homeGrid(pageItems.map { shelfCell(it[0], it[1]) }, gridCols, 12, 0))
        else { pageItems.forEach { body.addView(shelfRow(it[0], it[1])) }; if (shown.isNotEmpty()) swipeHintOnce() }
        pagerView("shelf", shown.size) { refreshShelf() }?.let { body.addView(it) }
        shelfTo = 0
    }

    /** Setelah filter kategori/koleksi/urutan diganti: item rak buku muncul bergantian (memudar masuk sambil naik sedikit). */
    private fun animateShelfIn() {
        val items = leavesOf(shelfFrom, shelfTo, shelfGrid).take(16)
        items.forEachIndexed { i, v ->
            v.alpha = 0f; v.translationY = dp(14).toFloat()
            v.animate().alpha(1f).translationY(0f).setStartDelay(i * 24L).setDuration(280)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    private var shelfFrom = 0
    private var shelfTo = 0
    private var dirFrom = 0
    private var dirTo = 0
    private var shelfBusy = false

    private var dirGrid: Boolean
        get() = getSharedPreferences("s", 0).getBoolean("dirGrid", false)
        set(v) { getSharedPreferences("s", 0).edit().putBoolean("dirGrid", v).apply() }

    /** Tampilan isi folder (+ Folder): list atau grid, diingat seperti Rak buku dan Folder favorit. */
    private var browseGrid: Boolean
        get() = getSharedPreferences("s", 0).getBoolean("browseGrid", false)
        set(v) { getSharedPreferences("s", 0).edit().putBoolean("browseGrid", v).apply() }

    /** Satu sel grid folder: ubin ikon folder + nama 2 baris. */
    private fun dirCell(n: String, onLong: (() -> Unit)?, open: () -> Unit): View {
        val cw = (resources.displayMetrics.widthPixels - dp(40) - 2 * dp(12)) / 3
        val tile = RoundImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE; Ed.iconTile(this, sch); Ed.clip(this, 12f)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            layoutParams = LinearLayout.LayoutParams(-1, (cw * 0.8f).toInt())
        }
        setIcon(tile, "folder")
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tile)
            addView(TextView(context).apply {
                text = n; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurface); textSize = M3.ui(12f); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(8), 0, 0)
            })
            setOnClickListener { open() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
    }

    /** Item yang sedang tampil pada rentang [from, to) (untuk grid: tiap sel, bukan wadahnya) supaya bisa dianimasikan satu per satu. */
    private fun leavesOf(from: Int, to: Int, grid: Boolean): List<View> {
        val out = ArrayList<View>()
        for (i in from until minOf(to, listBox.childCount)) {
            val v = listBox.getChildAt(i)
            if (grid && v is LinearLayout) {
                for (r in 0 until v.childCount) {
                    val row = v.getChildAt(r) as? ViewGroup ?: continue
                    for (c in 0 until row.childCount) { val cell = row.getChildAt(c); if (cell.javaClass != View::class.java) out.add(cell) }
                }
            } else out.add(v)
        }
        return out
    }

    private fun switchShelf(grid: Boolean) = switchView(false, grid)

    private val MORPH_MAX = 30   // jumlah item yang dianimasikan (sisanya langsung muncul)

    /** Ganti tampilan grid <-> list (Rak buku atau Folder favorit): tampilan lama memudar ke tampilan baru di tempat, dan tinggi daftar
     *  beranimasi pelan dari tinggi lama ke tinggi baru, jadi elemen di bawahnya ikut bergeser mulus (tidak melompat). */
    private fun switchView(dir: Boolean, grid: Boolean) {
        if ((if (dir) dirGrid else shelfGrid) == grid) return
        if (dir) dirGrid = grid else shelfGrid = grid
        smoothRebuild()
    }

    /** Bangun ulang daftar TANPA animasi, dan jaga posisinya: isi berganti langsung, gulir tegak dan geser baris pilihan tetap di tempat.
     *  Panggil SETELAH mengubah status (urutan, filter, halaman, grid/list, pengelompokan). */
    private fun smoothRebuild(target: ViewGroup? = null, rebuild: (() -> Unit)? = null) {
        val box: ViewGroup = target ?: listBox
        val run: () -> Unit = rebuild ?: { rebuildLists() }
        var parent = box.parent
        while (parent != null && parent !is android.widget.ScrollView) parent = parent.parent
        val sv = parent as? android.widget.ScrollView
        if (sv == null || box.height <= 0) { run(); AppStyle.apply(this, box); return }
        fun rows(v: View, out: ArrayList<HorizontalScrollView>) {
            if (v is HorizontalScrollView) out.add(v)
            else if (v is ViewGroup) for (i in 0 until v.childCount) rows(v.getChildAt(i), out)
        }
        val y = sv.scrollY
        val xs = ArrayList<HorizontalScrollView>().also { rows(box, it) }.map { it.scrollX }
        // isi baru yang lebih pendek tidak boleh membuat layar meloncat: sisakan tinggi sebatas yang sedang terlihat
        val a = IntArray(2); val b = IntArray(2)
        box.getLocationOnScreen(a); sv.getLocationOnScreen(b)
        box.minimumHeight = (sv.height - (a[1] - b[1])).coerceAtLeast(0)
        run()
        AppStyle.apply(this, box)   // jangan menunggu pemantau global: ia baru jalan setelah layout
        sv.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                sv.viewTreeObserver.removeOnPreDrawListener(this)
                ArrayList<HorizontalScrollView>().also { rows(box, it) }.forEachIndexed { i, h -> h.scrollTo(xs.getOrElse(i) { 0 }, 0) }
                sv.scrollTo(0, y)
                return true
            }
        })
    }

    // ---------- paging: 10 sampai 50 item per halaman (bisa diatur di Tampilan rak buku) ----------
    private var PAGE_SIZE: Int
        get() = getSharedPreferences("s", 0).getInt("perPage", 10).coerceIn(10, 50)
        set(v) { getSharedPreferences("s", 0).edit().putInt("perPage", v.coerceIn(10, 50)).apply() }
    private val pages = HashMap<String, Int>()
    private val pageSig = HashMap<String, String>()
    private val pageTop = HashMap<String, Int>()   // indeks tampilan item pertama tiap bagian di wadahnya

    /** Jumlah item per halaman dipisah per bagian: Rak buku (dan Favorit) memakai [PAGE_SIZE]; "Folder favorit" di beranda punya angka sendiri
     *  ("dir"); isi folder (folder favorit pilihan di beranda dan layar isi folder) punya angka sendiri ("content"). Belum diatur = ikut Rak buku. */
    private fun sizeGroup(key: String): String = when { key == "dir" -> "perPageDir"; key == "pin" || key.startsWith("b:") -> "perPageContent"; else -> "perPage" }
    private fun pageSizeOf(key: String): Int {
        val g = sizeGroup(key)
        return if (g == "perPage") PAGE_SIZE else getSharedPreferences("s", 0).getInt(g, PAGE_SIZE).coerceIn(10, 50)
    }
    private fun setPageSizeOf(key: String, v: Int) {
        val g = sizeGroup(key)
        if (g == "perPage") PAGE_SIZE = v else getSharedPreferences("s", 0).edit().putInt(g, v.coerceIn(10, 50)).apply()
        pages.keys.filter { sizeGroup(it) == g }.forEach { pages[it] = 0 }
    }

    private val pagingCore by lazy { EpubCore() }
    /** Pintu ke modul Rust untuk sorotan/penanda, jelajah folder, dan hitungan lain di MainActivity. */
    private val rustCore by lazy { EpubCore() }
    private fun decSep(): String = java.text.DecimalFormatSymbols.getInstance().decimalSeparator.toString()

    /** Jumlah halaman dihitung modul Rust (statscore::page_count); hitungan Kotlin hanya cadangan bila .so tidak ada. */
    private fun pageCount(total: Int, key: String = "shelf"): Int {
        val ps = pageSizeOf(key)
        if (EpubCore.available) try { pagingCore.pagingCalc(0, total, ps, 0).let { if (it >= 1) return it } } catch (e: Throwable) { }
        return maxOf(1, (total + ps - 1) / ps)
    }

    private fun clampPage(p: Int, total: Int, key: String): Int {
        val ps = pageSizeOf(key)
        if (EpubCore.available) try { pagingCore.pagingCalc(1, p, total, ps).let { if (it >= 0) return it } } catch (e: Throwable) { }
        return p.coerceIn(0, pageCount(total, key) - 1)
    }

    /** Tombol kecil "N/hal" di samping pilihan list/grid: ketuk untuk memilih berapa item per halaman (10–50) bagi bagian [key]. */
    private fun perPageChip(key: String, title: String, onApply: () -> Unit): View = TextView(this).apply {
        text = Lang.t("${pageSizeOf(key)}/hal", "${pageSizeOf(key)}/page")
        M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); gravity = Gravity.CENTER; minHeight = dp(40)
        setPadding(dp(10), dp(8), dp(10), dp(8)); Ed.text(this, sch)
        setOnClickListener { perPageDialog(key, title, onApply) }
        layoutParams = LinearLayout.LayoutParams(-2, dp(40))
    }

    private fun perPageDialog(key: String, title: String, onApply: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        var v = pageSizeOf(key)
        val tv = TextView(this).apply { text = Lang.t("Item per halaman: $v", "Items per page: $v"); M3.Type.apply(this, M3.Type.R.BodyMedium, cFg) }
        val sk = StepSeekBar(this).apply { max = 40; progress = v - 10; Ed.seek(this, sch) }
        sk.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { v = 10 + p; tv.text = Lang.t("Item per halaman: $v", "Items per page: $v") }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        box.addView(tv); box.addView(stepRow(sk, 1), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        FBuilder(this) { pal() }.setTitle(title).setView(box)
            .setPositiveButton("Terapkan") { _, _ -> if (v != pageSizeOf(key)) { setPageSizeOf(key, v); onApply() } }
            .setNegativeButton("Batal", null).show()
    }

    /** Potongan daftar untuk halaman aktif [key]. Bila [sig] (filter/urutan) berubah, halaman kembali ke 1. */
    private fun <T> pageSlice(key: String, sig: String, list: List<T>): List<T> {
        if (pageSig[key] != sig) { pageSig[key] = sig; pages[key] = 0 }
        val p = clampPage(pages[key] ?: 0, list.size, key)
        pages[key] = p
        val ps = pageSizeOf(key)
        return list.drop(p * ps).take(ps)
    }

    /** Pengatur halaman berbentuk pil: tombol bulat sebelumnya, "2 dari 11", tombol bulat berikutnya. Null bila cukup satu halaman. */
    private fun pagerView(key: String, total: Int, onChange: () -> Unit): View? {
        val n = pageCount(total, key)
        if (n <= 1) return null
        val cur = (pages[key] ?: 0).coerceIn(0, n - 1)
        val s = sch; val dn = resources.displayMetrics.density
        lateinit var bar: LinearLayout
        fun go(page: Int) {
            val host = bar.parent as? ViewGroup
            pages[key] = page.coerceIn(0, n - 1)
            onChange()
            // pindah halaman: buang sisa tinggi minimum (penyebab ruang kosong di halaman terakhir), lalu gulir ke item pertama
            host?.let { h ->
                var p: View? = h
                while (p != null && p !is ScrollView) { p.minimumHeight = 0; p = p.parent as? View }
                scrollListTop(h, pageTop[key] ?: 0)
            }
        }
        fun circle(icon: String, enabled: Boolean, bgRole: (M3.Scheme) -> Int, fgColor: Int, delta: Int) = ImageView(this).apply {
            AppIcons.set(context, this, icon, fgColor)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            alpha = if (enabled) 1f else 0.35f
            if (enabled) setOnClickListener { go(cur + delta) }
        }
        bar = LinearLayout(this).apply {
            tag = "pager"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = M3.Shape(s, dn, { it.primary }, null, 0f, -1f, { it.onPrimary })
            addView(circle("circle_l", cur > 0, { it.surfaceContainerHighest }, s.onPrimary, -1), LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(TextView(context).apply {
                text = Lang.t("${cur + 1} dari $n", "${cur + 1} of $n"); gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.LabelLarge, s.onPrimary)
                setOnClickListener { gotoPageDialog(cur, n) { go(it) } }   // ketuk angka: ketik nomor halaman
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(circle("circle_r", cur < n - 1, { it.surface }, s.onPrimary, 1), LinearLayout.LayoutParams(dp(40), dp(40)))
            layoutParams = LinearLayout.LayoutParams(dp(220), dp(48)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(16); bottomMargin = dp(8) }
        }
        return bar
    }

    /** Dialog ketik nomor halaman (1..[n]); [onGo] menerima indeks halaman berbasis 0. */
    private fun gotoPageDialog(cur: Int, n: Int, onGo: (Int) -> Unit) {
        val et = EditText(this).field().apply {
            hint = "1–$n"; setSingleLine(); inputType = InputType.TYPE_CLASS_NUMBER; setText("${cur + 1}"); selectAll()
            filters = arrayOf(InputFilter.LengthFilter(5))
        }
        val d = FBuilder(this) { pal() }.setTitle("Ke halaman").setMessage(Lang.t("Ketik nomor halaman (1–$n)", "Type a page number (1–$n)")).setView(padded(et))
            .setPositiveButton("Buka") { _, _ ->
                val v = et.text.toString().trim().toIntOrNull()
                if (v == null || v !in 1..n) toast(Lang.t("Nomor halaman 1–$n", "Page number 1–$n")) else if (v - 1 != cur) onGo(v - 1)
            }
            .setNegativeButton("Batal", null).create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show(); Lang.watchDialog(d)
        et.requestFocus()
    }

    /** Gulir beranda ke atas daftar [list] (awal buku di halaman baru). */
    private fun scrollListTop(box: ViewGroup, index: Int) {
        // tunggu daftar baru selesai diukur; ScrollView sendiri yang membatasi gulir di ujung bawah
        box.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                box.viewTreeObserver.removeOnPreDrawListener(this)
                var y = 0; var v: View = box.getChildAt(index) ?: box
                while (true) {
                    val par = v.parent as? View ?: break
                    y += v.top
                    if (par is ScrollView) { par.scrollTo(0, (y - dp(8)).coerceAtLeast(0)); break }
                    v = par
                }
                return true
            }
        })
        box.invalidate()
    }

    /** Mode grid hanya sampul: judul buku tidak ditampilkan di bawah sampul (progres baca tetap tampil sebagai garis tipis). */
    private var coverOnly: Boolean
        get() = getSharedPreferences("s", 0).getBoolean("coverOnly", false)
        set(v) { getSharedPreferences("s", 0).edit().putBoolean("coverOnly", v).apply() }

    /** Penggeser dengan tombol − dan + di kedua sisinya (satu ketukan = [step] langkah penggeser). */
    private fun stepRow(sb: StepSeekBar, step: Int = 1): View {
        fun btn(t: String, d: Int) = TextView(this).apply {
            text = t; gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSecondaryContainer)
            background = M3.Shape(sch, resources.displayMetrics.density, { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer })
            setOnClickListener { sb.step(d * step) }
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(btn("−", -1), LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(sb, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
            addView(btn("+", 1), LinearLayout.LayoutParams(dp(34), dp(34)))
        }
    }

    /** Jumlah kolom grid rak/folder (1 sampai 4). */
    private var gridCols: Int
        get() = getSharedPreferences("s", 0).getInt("gridCols", 3).coerceIn(1, 4)
        set(v) { getSharedPreferences("s", 0).edit().putInt("gridCols", v.coerceIn(1, 4)).apply() }

    /** Dialog tampilan rak buku: daftar / grid dengan judul / hanya sampul, plus efek sampul buku (skeumorfik). */
    private fun coverOptionsDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val rg = RadioGroup(this)
        fun rb(t: String, on: Boolean) = RadioButton(this).themed(true).apply { text = t; isChecked = on; setTextColor(cFg); id = View.generateViewId() }
        val rList = rb("Daftar", !shelfGrid)
        val rGrid = rb("Grid dengan judul", shelfGrid && !coverOnly)
        val rCover = rb("Hanya sampul (tanpa judul)", shelfGrid && coverOnly)
        listOf(rList, rGrid, rCover).forEach { rg.addView(it) }
        val fx = CheckBox(this).themed(false).apply { text = "Efek sampul buku (punggung, kilau, bayangan)"; isChecked = CoverFx.enabled(this@MainActivity); setTextColor(cFg) }
        box.addView(rg)
        var cols = gridCols
        val colTxt = TextView(this).apply { text = "$cols"; gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.TitleMedium, cFg) }
        fun colBtn(t: String, d: Int) = TextView(this).apply {
            text = t; gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSecondaryContainer)
            background = M3.Shape(sch, resources.displayMetrics.density, { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer })
            setOnClickListener { cols = (cols + d).coerceIn(1, 4); colTxt.text = "$cols" }
        }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply { text = "Kolom grid (1–4)"; M3.Type.apply(this, M3.Type.R.BodyMedium, cFg) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(colBtn("−", -1), LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(colTxt, LinearLayout.LayoutParams(dp(40), -2))
            addView(colBtn("+", 1), LinearLayout.LayoutParams(dp(34), dp(34)))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        var perPage = PAGE_SIZE
        val ppTxt = TextView(this).apply { text = Lang.t("Buku per halaman: $perPage", "Books per page: $perPage"); M3.Type.apply(this, M3.Type.R.BodyMedium, cFg) }
        val ppSeek = StepSeekBar(this).apply { max = 40; progress = perPage - 10; Ed.seek(this, sch) }
        ppSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { perPage = 10 + p; ppTxt.text = Lang.t("Buku per halaman: $perPage", "Books per page: $perPage") }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        box.addView(ppTxt, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        box.addView(stepRow(ppSeek, 1))
        box.addView(fx, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        FBuilder(this) { pal() }.setTitle("Tampilan rak buku").setView(box)
            .setPositiveButton("Terapkan") { _, _ ->
                coverOnly = rCover.isChecked
                shelfGrid = rGrid.isChecked || rCover.isChecked
                CoverFx.setEnabled(this, fx.isChecked)
                gridCols = cols
                if (perPage != PAGE_SIZE) { PAGE_SIZE = perPage; pages.clear() }
                rebuildLists()
            }
            .setNegativeButton("Batal", null).show()
    }

    private var shelfGrid: Boolean
        get() = getSharedPreferences("s", 0).getBoolean("shelfGrid", false)
        set(v) { getSharedPreferences("s", 0).edit().putBoolean("shelfGrid", v).apply() }

    private fun shelfToggle(name: String, on: Boolean, act: () -> Unit) = ImageView(this).apply {
        setIcon(this, name, if (on) sch.onSecondaryContainer else sch.onSurfaceVariant); setPadding(dp(8), dp(8), dp(8), dp(8)); if (on) Ed.iconSelected(this, sch) else Ed.icon(this, sch)
        setOnClickListener { act() }; layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
    }

    private fun shelfMenu(u: String, n: String) = bookDetail(u, n)

    private var detailTarget: Pair<String, String>? = null

    /** Layar Detail Buku (tekan lama): metadata yang bisa diedit, unggah, hapus, dan menu tag/koleksi/ganti nama. */
    private fun bookDetail(u: String, n: String) {
        detailTarget = u to n
        detailLauncher.launch(Intent(this, BookDetailActivity::class.java).putExtra("uri", u).putExtra("name", n))
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left)
    }

    private val detailLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val a = r.data?.getStringExtra("action") ?: return@registerForActivityResult
        val (u, n) = detailTarget ?: return@registerForActivityResult
        when (a) {
            "tags" -> tagDialog(u, n)
            "rate" -> rateDialog(listOf(u))
            "collections" -> collectionDialog(u, n)
            "rename" -> renameFileDialog(Uri.parse(u), n)
            "unshelf" -> { removeFromShelf(u.toString()); rebuildLists() }
            "trash" -> confirmTrash(Uri.parse(u), n)
            "share" -> shareToApps(listOf(u to n))
            else -> rebuildLists()
        }
    }

    /** Satu sel tampilan grid: sampul 2:3, judul 2 baris, bilah progres. */
    private fun shelfCell(u: String, n: String, onOpen: (() -> Unit)? = null, onMenu: (() -> Unit)? = null): View {
        val k = keyOf(Uri.parse(u))
        val only = coverOnly && shelfGrid && onOpen == null   // mode hanya sampul: tanpa judul, 4 kolom (hanya di Rak buku)
        val colsN = gridCols
        val cw = (resources.displayMetrics.widthPixels - dp(40) - (colsN - 1) * dp(12)) / colsN
        val cover = RoundImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; tag = k
            Ed.iconTile(this, sch); Ed.clip(this, 12f)
            layoutParams = LinearLayout.LayoutParams(-1, (cw * 1.45f).toInt())
        }
        if (!only) { setIcon(cover, "file"); cover.scaleType = ImageView.ScaleType.CENTER_INSIDE; cover.setPadding(dp(24), dp(24), dp(24), dp(24)) }
        val pct = progPct(u)
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (only) {
                // tanpa judul di bawah sampul; bila buku tak punya sampul, judulnya tampil di dalam ubin supaya tetap bisa dikenali
                addView(FrameLayout(context).apply {
                    addView(cover, FrameLayout.LayoutParams(-1, (cw * 1.45f).toInt()))
                    addView(TextView(context).apply {
                        tag = "fb_$k"; text = n.substringBeforeLast('.'); gravity = Gravity.CENTER
                        M3.Type.apply(this, M3.Type.R.LabelSmall, sch.onSecondaryContainer); maxLines = 6; ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(6), dp(6), dp(6), dp(6))
                    }, FrameLayout.LayoutParams(-1, (cw * 1.45f).toInt()))
                })
            } else {
                addView(cover)
                addView(TextView(context).apply {
                    text = n.substringBeforeLast('.'); M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurface); textSize = M3.ui(12f); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(8), 0, 0)
                })
            }
            if (pct != null) addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100; progress = pct.coerceIn(0, 100); Ed.progress(this, sch)
                layoutParams = LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(6) }
            })
            setOnClickListener { if (onOpen != null) onOpen() else openUri(Uri.parse(u)) }
            setOnLongClickListener { if (onMenu != null) onMenu() else shelfMenu(u, n); true }
        }
        if (n.substringAfterLast('.', "").lowercase() == "epub") loadCover(u, k, cover)
        return cell
    }

    private fun shelfRow(u: String, n: String): View {
        val k = keyOf(Uri.parse(u))
        val cover = RoundImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; tag = k
            Ed.iconTile(this, sch); Ed.clip(this, 12f)
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(78))
        }
        setIcon(cover, "file"); cover.scaleType = ImageView.ScaleType.CENTER_INSIDE; cover.setPadding(dp(12), dp(12), dp(12), dp(12))
        if (n.substringAfterLast('.', "").lowercase() == "epub") loadCover(u, k, cover)
        val pct = progPct(u)
        val tg = tagsOf(k)
        val sub = listOfNotNull(pct?.let { Lang.t("$it% dibaca", "$it% read") }, if (tg.isNotEmpty()) tg.joinToString(", ") else null).joinToString(" · ")
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0)
            addView(TextView(context).apply { text = n.substringBeforeLast('.'); M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSurface); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            if (sub.isNotEmpty()) addView(TextView(context).apply { text = sub; M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0) })
            if (pct != null) addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100; progress = pct.coerceIn(0, 100); Ed.progress(this, sch)
                layoutParams = LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(8) }
            })
        }
        val rowView = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(12), dp(8))
            addView(cover); addView(col, LinearLayout.LayoutParams(0, -2, 1f)); addView(chip(n.substringAfterLast('.', "file").take(5)))
            Ed.row(this, sch)
            setOnClickListener { openUri(Uri.parse(u)) }
            setOnLongClickListener { shelfMenu(u, n); true }
        }
        return swipeable(rowView, Uri.parse(u), n, false)   // rak buku: hanya hapus; ganti nama khusus file di folder
    }

    private val coverExec by lazy { java.util.concurrent.Executors.newFixedThreadPool(2) }

    private fun loadCover(u: String, k: String, iv: ImageView) {
        val f = java.io.File(java.io.File(cacheDir, "sampul"), "$k.jpg")
        fun paintCover() {
            val b = try { BitmapFactory.decodeFile(f.path) } catch (e: Throwable) { null } ?: return
            if (iv.tag == k) {
                iv.setPadding(0, 0, 0, 0); CoverFx.style(iv)   // efek sampul buku (atau sudut membulat biasa bila efek dimatikan)
                iv.scaleType = ImageView.ScaleType.CENTER_CROP; iv.setImageBitmap(b)
                val fallbackTitle = (iv.parent as? FrameLayout)?.findViewWithTag<View>("fb_$k")   // judul cadangan (mode hanya sampul) tidak perlu lagi
                fallbackTitle?.visibility = View.GONE
            }
        }
        if (f.isFile && f.length() > 0) { paintCover(); return }
        if (f.isFile) return   // sudah dicoba dan tidak ada sampul
        coverExec.execute {
            val ok = ExportUtil.epubCover(contentResolver, Uri.parse(u), f)
            if (!ok) try { f.parentFile?.mkdirs(); f.writeBytes(ByteArray(0)) } catch (e: Throwable) { }
            if (ok) runOnUiThread { paintCover() }
        }
    }

    // ---------- Tempat sampah ----------
    /** Dialog aksi bergaya kartu: ikon, judul, isi, tampilan tambahan [extra] (opsional), dan tombol pil sungguhan:
     *  [negative] tonal di kiri, [positive] terisi di kanan (merah bila [danger]). */
    private fun actionDialog(title: String, message: String, positive: String, negative: String = "Batal", icon: String = "info",
                             extra: View? = null, danger: Boolean = false, other: String? = null, onOther: () -> Unit = {},
                             onPositive: () -> Unit) {
        val s = sch
        var dlg: AlertDialog? = null
        fun pill(t: String, filled: Boolean, f: () -> Unit) = TextView(this).apply {
            text = t; gravity = Gravity.CENTER; height = dp(40); includeFontPadding = false; maxLines = 1
            M3.Type.apply(this, M3.Type.R.LabelLarge, if (filled) (if (danger) s.onError else s.onPrimary) else s.onSecondaryContainer)
            setPadding(dp(18), dp(6), dp(18), dp(6))
            background = when {
                !filled -> M3.Shape(s, resources.displayMetrics.density, { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer })
                danger -> M3.Shape(s, resources.displayMetrics.density, { it.error }, null, 0f, -1f, { it.onError })
                else -> M3.Shape(s, resources.displayMetrics.density, { it.primary }, null, 0f, -1f, { it.onPrimary })
            }
            setOnClickListener { f() }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply { text = title; M3.Type.apply(this, M3.Type.R.TitleMedium, s.onSurface) })
            addView(TextView(context).apply {
                text = message; M3.Type.apply(this, M3.Type.R.BodyMedium, s.onSurfaceVariant); setPadding(0, dp(6), 0, 0)
                maxLines = 8; ellipsize = TextUtils.TruncateAt.MIDDLE
            })
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ImageView(context).apply { setIcon(this, icon, if (danger) s.error else s.primary) }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { bottomMargin = dp(10) })
            addView(texts, LinearLayout.LayoutParams(-1, -2))
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(pill(negative, false) { dlg?.dismiss() })
            if (other != null) addView(pill(other, false) { dlg?.dismiss(); onOther() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
            addView(pill(positive, true) { dlg?.dismiss(); onPositive() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(16))
            addView(head)
            if (extra != null) addView(extra, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        }
        val d = FBuilder(this) { pal() }.setView(content).create()
        dlg = d
        d.show(); Lang.watchDialog(d)
    }

    /** Hapus semua data baca satu buku (lihat BookData.purge). */
    private fun purgeBookData(uri: Uri) = BookData.purge(this, uri)

    /** Konfirmasi lalu pindahkan file ke tempat sampah (disimpan [Trash.DAYS] hari, bisa dipulihkan). [after] dijalankan di UI bila berhasil. */
    private fun confirmTrash(uri: Uri, name: String, after: () -> Unit = {}) {
        val chk = CheckBox(this).themed(false).apply {
            text = "Hapus juga data statistik baca buku ini"; setTextColor(cFg); isChecked = false
        }
        val hint = TextView(this).apply {
            text = "Progres baca, posisi terakhir, penanda, sorotan, tag, koleksi, dan draf buku ini. Bila file nanti dipulihkan dari tempat sampah, data ini tidak ikut kembali. Statistik harian (menit/kata) bersifat global dan tidak dihapus."
            M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(2), 0, 0)
        }
        val extra = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(chk); addView(hint) }
        actionDialog("Hapus file ini?",
            Lang.t("\"$name\" akan dihapus dari penyimpanan dan disimpan di tempat sampah aplikasi selama ${Trash.DAYS} hari. Selama itu masih bisa dipulihkan lewat menu Berkas → Tempat sampah.", "\"$name\" will be removed from storage and kept in the app's trash for ${Trash.DAYS} days. It can be restored from menu File → Trash."),
            "Hapus", icon = "trash", extra = extra, danger = true) {
            val purge = chk.isChecked
            toast("Memindahkan…")
            thread {
                // alamat lain dari file yang sama (nama + ukuran): dicatat sebelum file hilang
                val size = docSize(uri)
                val twins = lst("l").plus(lst("fav")).map { it.split("\t") }.filter { it.size >= 2 && it[0] != uri.toString() && it[1] == name && size >= 0 && docSize(Uri.parse(it[0])) == size }.map { it[0] }.toSet()
                val ok = Trash.moveToTrash(this, uri, name)
                runOnUiThread {
                    if (ok) {
                        val drop = twins + uri.toString()
                        putLst("l", lst("l").filter { it.substringBefore('\t') !in drop }); putLst("fav", lst("fav").filter { it.substringBefore('\t') !in drop })
                        if (currentUri == uri) { currentUri = null; dirty = false; epubDirty = false }
                        if (purge) purgeBookData(uri)
                        toast(if (purge) "Dipindah ke tempat sampah, data baca dihapus" else "Dipindah ke tempat sampah")
                        kidsCache = null; bCache.clear()
                        after(); if (homeScroll.visibility == View.VISIBLE) { val t = bTree; if (t != null) browse(t, bId) else rebuildLists() }
                    } else FBuilder(this) { pal() }.setTitle("File tidak bisa dihapus")
                        .setMessage(Lang.t("\"$name\" tidak bisa dibaca atau dihapus (mungkin filenya sudah tidak ada). Keluarkan saja dari rak? File di penyimpanan tidak disentuh.", "\"$name\" can't be read or deleted (the file may no longer exist). Just remove it from the shelf? Nothing in storage is touched."))
                        .setPositiveButton("Hapus dari rak") { _, _ ->
                            // termasuk alamat lain bernama sama yang juga tidak bisa dibaca, supaya kembarannya tidak muncul lagi
                            fun dead(u: String) = try { contentResolver.openFileDescriptor(Uri.parse(u), "r")?.close(); false } catch (e: Throwable) { true }
                            val drop = twins + uri.toString() + lst("l").plus(lst("fav")).map { it.split("\t") }.filter { it.size >= 2 && it[1] == name && dead(it[0]) }.map { it[0] }
                            for (k in listOf("l", "fav")) putLst(k, lst(k).filter { it.substringBefore('\t') !in drop })
                            if (purge) purgeBookData(uri)
                            kidsCache = null; bCache.clear(); after(); rebuildLists()
                        }.setNegativeButton("Batal", null).show()
                }
            }
        }
    }

    // ---------- Ganti nama file & geser baris (rak buku, isi folder favorit) ----------
    private val nameCore by lazy { EpubCore() }

    /** Aturan nama ada di Rust (karakter terlarang, ekstensi dipertahankan, panjang); Kotlin hanya cadangan bila modul tidak ada. null = nama ditolak (alasan sudah ditampilkan). */
    private fun cleanFileName(old: String, input: String): String? {
        if (EpubCore.available) {
            try {
                val r = nameCore.renameTarget(old, input)
                if (r != null) return r
                toast(nameCore.lastMessage() ?: "Nama tidak valid"); return null
            } catch (e: Throwable) { }
        }
        val b = input.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "-").trim().trimEnd('.', ' ')
        if (b.isEmpty()) { toast("Nama tidak boleh kosong"); return null }
        val ext = old.substringAfterLast('.', "")
        return if (ext.isNotEmpty() && !b.endsWith(".$ext", true)) "$b.$ext" else b
    }

    private fun renameFileDialog(uri: Uri, name: String) {
        val dot = name.lastIndexOf('.')
        val hasExt = dot > 0 && name.length - dot - 1 in 1..8
        val base = if (hasExt) name.substring(0, dot) else name
        val et = EditText(this).field().apply { setSingleLine(); setText(base); setSelection(text.length); hint = "Nama baru" }
        val d = FBuilder(this) { pal() }.setTitle("Ganti nama file")
            .setMessage(if (hasExt) "Ekstensi ${name.substring(dot)} tetap dipertahankan." else "Ketik nama baru untuk file ini.")
            .setView(padded(et))
            .setPositiveButton("Simpan") { _, _ -> doRename(uri, name, et.text.toString()) }
            .setNegativeButton("Batal", null).show()
        et.requestFocus()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** Folder induk dari URI dokumen bergaya folder (.../tree/X/document/Y); null untuk dokumen biasa (dibuka lewat "Buka file"). */
    private fun parentOfTreeDoc(u: Uri): Uri? = try {
        val treeId = DocumentsContract.getTreeDocumentId(u)
        val docId = DocumentsContract.getDocumentId(u)
        val tree = DocumentsContract.buildTreeDocumentUri(u.authority, treeId)
        val parentId = if (docId.contains('/')) docId.substringBeforeLast('/') else treeId
        DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
    } catch (e: Throwable) { null }

    /** Sebagian penyedia sudah mengganti nama di disk tetapi melapor gagal: cek apakah berkas bernama [target] sudah ada di folder yang sama. */
    private fun renamedCandidate(uri: Uri, target: String): Uri? = try {
        val treeId = DocumentsContract.getTreeDocumentId(uri)
        val docId = DocumentsContract.getDocumentId(uri)
        val tree = DocumentsContract.buildTreeDocumentUri(uri.authority, treeId)
        val prefix = if (docId.contains('/')) docId.substringBeforeLast('/') + "/" else docId.substringBefore(':') + ":"
        val cand = DocumentsContract.buildDocumentUriUsingTree(tree, prefix + target)
        contentResolver.query(cand, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && c.getString(0) == target) cand else null
        }
    } catch (e: Throwable) { null }

    /** Cadangan bila penyedia menolak rename: salin ke nama baru di folder yang sama, cek ukurannya, baru hapus yang lama. */
    private fun renameByCopy(uri: Uri, target: String): Uri? {
        val parent = parentOfTreeDoc(uri) ?: return null
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        val dst = DocumentsContract.createDocument(contentResolver, parent, mime, target) ?: return null
        try {
            val n = contentResolver.openInputStream(uri)?.use { i -> contentResolver.openOutputStream(dst, "wt")?.use { o -> i.copyTo(o) } }
                ?: throw java.io.IOException(Lang.t("salinan gagal", "copy failed"))
            val size = contentResolver.query(dst, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            } ?: -1L
            if (size >= 0 && size != n) throw java.io.IOException(Lang.t("ukuran salinan tidak sama", "copy size doesn't match"))
            val gone = try { DocumentsContract.deleteDocument(contentResolver, uri) } catch (e: Throwable) { false }
            if (!gone) { try { DocumentsContract.deleteDocument(contentResolver, dst) } catch (x: Throwable) { }; return null }
            return dst
        } catch (e: Throwable) {
            try { DocumentsContract.deleteDocument(contentResolver, dst) } catch (x: Throwable) { }
            return null
        }
    }

    /** Dokumen biasa (dibuka lewat "Buka file") tidak boleh diganti namanya; bila file itu berada di folder yang sudah diizinkan lewat "+ Folder", pakai alamat bergaya folder untuk file yang sama. */
    private fun treeUriFor(u: Uri): Uri? {
        try { DocumentsContract.getTreeDocumentId(u); return u } catch (e: Throwable) { }
        val docId = try { DocumentsContract.getDocumentId(u) } catch (e: Throwable) { return null }
        for (p in contentResolver.persistedUriPermissions) {
            if (!p.isWritePermission || p.uri.authority != u.authority) continue
            val tid = try { DocumentsContract.getTreeDocumentId(p.uri) } catch (e: Throwable) { continue }
            val pre = if (tid.endsWith(":") || tid.endsWith("/")) tid else "$tid/"
            if (docId == tid || docId.startsWith(pre)) return DocumentsContract.buildDocumentUriUsingTree(p.uri, docId)
        }
        return null
    }

    private fun docSize(u: Uri): Long = try {
        contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
    } catch (e: Throwable) { -1L }

    /** Cari file bernama [name] (dan berukuran [size] bila diketahui) di dalam folder [tree] dan semua subfoldernya; hasilnya alamat bergaya folder. */
    private fun findInTree(tree: Uri, name: String, size: Long): Uri? {
        val queue = ArrayDeque<String>()
        queue.add(DocumentsContract.getTreeDocumentId(tree))
        var seen = 0; var byName: Uri? = null
        while (queue.isNotEmpty() && seen < 5000) {
            val id = queue.removeFirst()
            for (k in listKidsFull(tree, id)) {
                seen++
                if (k.mime == DocumentsContract.Document.MIME_TYPE_DIR) { queue.add(k.id); continue }
                if (k.name != name) continue
                val u = DocumentsContract.buildDocumentUriUsingTree(tree, k.id)
                if (size < 0 || k.size == size) return u
                if (byName == null) byName = u
            }
        }
        return byName
    }

    /** false hanya bila penyedia memastikan dokumennya tidak ada; bila tidak bisa dicek (izin dsb.) dianggap ada. */
    private fun docExists(u: Uri): Boolean = try {
        contentResolver.query(u, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() } ?: false
    } catch (e: SecurityException) { true } catch (e: Throwable) { false }

    /** Entri rak/favorit yang menunjuk ke file yang sudah tidak ada (mis. sudah diganti nama lewat entri lain): tawarkan membuangnya. */
    private fun staleEntryDialog(uri: Uri, name: String) {
        FBuilder(this) { pal() }.setTitle("File tidak ditemukan")
            .setMessage(Lang.t("\"$name\" sudah tidak ada di penyimpanan (mungkin sudah dipindah, dihapus, atau diganti nama dari luar aplikasi). Hapus entri ini dari rak?", "\"$name\" is no longer in storage (it may have been moved, deleted, or renamed outside the app). Remove it from the shelf?"))
            .setPositiveButton("Hapus dari rak") { _, _ ->
                putLst("l", lst("l").filter { !it.startsWith("$uri\t") }); putLst("fav", lst("fav").filter { !it.startsWith("$uri\t") }); rebuildLists()
            }.setNegativeButton("Biarkan", null).show()
    }

    private fun doRename(uri: Uri, oldName: String, input: String, retried: Boolean = false, picked: Uri? = null) {
        val target = cleanFileName(oldName, input) ?: return
        if (target == oldName) return
        toast("Mengganti nama…")
        thread {
            if (!docExists(uri)) { runOnUiThread { staleEntryDialog(uri, oldName) }; return@thread }
            val work = treeUriFor(uri)
                ?: (if (picked != null) (try { findInTree(picked, oldName, docSize(uri)) } catch (e: Throwable) { null }) else null)
                ?: uri
            val mapped = work != uri
            var nu: Uri? = try { DocumentsContract.renameDocument(contentResolver, work, target) } catch (e: Throwable) { null }
            if (nu == null) nu = renamedCandidate(work, target)       // rename sebenarnya sudah terjadi tapi dilaporkan gagal
            if (nu == null) nu = try { renameByCopy(work, target) } catch (e: Throwable) { null }
            val res: Uri? = nu
            if (res != null) try { contentResolver.takePersistableUriPermission(res, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { }
            val shown = if (res != null) (try { queryName(res) } catch (e: Throwable) { target }) else target
            val fromFolder = parentOfTreeDoc(work) != null
            runOnUiThread {
                if (res == null && !fromFolder && !retried) {
                    // file dibuka lewat "Buka file": minta pengguna memilih folder tempat file itu berada, lalu ulangi
                    pendingRename = Triple(uri, oldName, input)
                    toast("Pilih folder tempat file ini berada (sekali saja) agar bisa diganti nama")
                    pickTree.launch(null)
                    return@runOnUiThread
                }
                if (res == null && picked != null && !mapped) {
                    toast("File tidak ditemukan di folder yang dipilih. Pilih folder yang benar-benar berisi file ini (boleh folder di atasnya)")
                    return@runOnUiThread
                }
                if (res == null) {
                    toast(if (fromFolder) "Gagal ganti nama: nama sudah dipakai atau penyimpanan tidak mengizinkan"
                          else "Gagal ganti nama: file ini dibuka lewat Buka file, bukan dari folder. Tambahkan folder lewat + Folder lalu buka dari sana")
                    return@runOnUiThread
                }
                moveBookData(uri, res, shown)
                toast("Diganti menjadi: $shown")
                kidsCache = null; bCache.clear(); metaCache.remove(uri.toString()); metaFresh.remove(uri.toString())
                if (homeScroll.visibility == View.VISIBLE) { val t = bTree; if (t != null) browse(t, bId) else rebuildLists() }
            }
        }
    }

    /** URI berubah setelah ganti nama, padahal progres, penanda, sorotan, tag, dan koleksi disimpan dengan kunci dari URI: semuanya dipindah ke kunci baru. */
    private fun moveBookData(oldU: Uri, newU: Uri, newName: String) {
        val os = oldU.toString(); val ns = newU.toString()
        for (k in listOf("l", "fav")) putLst(k, lst(k).map {
            val p = it.split("\t")
            if (p[0] == os) (listOf(ns, newName) + p.drop(2)).joinToString("\t") else it
        })
        if (currentUri == oldU) { currentUri = newU; currentName = newName }
        val ok = keyOf(oldU); val nk = keyOf(newU)
        if (ok == nk) return
        try {
            for (nm in listOf("bm", "pos", "prog", "tg")) {
                val sp = getSharedPreferences(nm, 0)
                val v = sp.getString(ok, null) ?: continue
                sp.edit().putString(nk, v).remove(ok).apply()
            }
            val hp = getSharedPreferences("hl", 0); val pre = "hl_" + ok + "_"; val he = hp.edit()
            for ((k, v) in hp.all) if (k.startsWith(pre) && v is String) { he.putString("hl_" + nk + "_" + k.removePrefix(pre), v); he.remove(k) }
            he.apply()
            for (c in collections()) { val b = colBooks(c); if (ok in b) setColBooks(c, (b - ok) + nk) }
        } catch (e: Throwable) { }
        try { java.io.File(filesDir, "draf/$ok").renameTo(java.io.File(filesDir, "draf/$nk")) } catch (e: Throwable) { }
        try { java.io.File(java.io.File(cacheDir, "sampul"), "$ok.jpg").renameTo(java.io.File(java.io.File(cacheDir, "sampul"), "$nk.jpg")) } catch (e: Throwable) { }
        try {
            java.io.File(filesDir, "cadangan").listFiles { f -> f.name.startsWith(ok + "_") }
                ?.forEach { it.renameTo(java.io.File(it.parentFile, nk + "_" + it.name.removePrefix(ok + "_"))) }
        } catch (e: Throwable) { }
    }

    private fun swipeUnder(icon: String, label: String, fg: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(context).apply { setIcon(this, icon, fg); layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)) })
        addView(TextView(context).apply { text = Lang.tr(label); M3.Type.apply(this, M3.Type.R.LabelLarge, fg); setPadding(dp(8), 0, 0, 0) })
    }

    /** Baris file yang bisa digeser: kiri = hapus (tetap lewat konfirmasi dan tempat sampah), kanan = ganti nama. */
    private fun swipeable(rowView: View, uri: Uri, name: String, canRename: Boolean = true): View = SwipeRow(
        this, rowView, sch.surface,
        swipeUnder("trash", "Hapus", sch.onErrorContainer), sch.errorContainer,
        if (canRename) swipeUnder("edit", "Ganti nama", sch.onPrimaryContainer) else null, sch.primaryContainer,
        { confirmTrash(uri, name) }, if (canRename) ({ renameFileDialog(uri, name) }) else null
    )

    /** Menu tahan-lama untuk satu file (cadangan bagi yang tidak menggeser). */
    private fun fileActionMenu(uri: Uri, name: String) = bookDetail(uri.toString(), name)

    /** Petunjuk satu kali tentang geser baris. */
    private fun swipeHintOnce() {
        val sp = getSharedPreferences("s", 0)
        if (sp.getBoolean("swipeHint", false)) return
        sp.edit().putBoolean("swipeHint", true).apply()
        handler.postDelayed({ toast("Tip: geser file ke kiri untuk hapus, ke kanan untuk ganti nama") }, 500)
    }

    private fun trashDialog() {
        Trash.purge(this)
        val items = Trash.list(this)
        if (items.isEmpty()) {
            FBuilder(this) { pal() }.setTitle("Tempat sampah").setMessage(Lang.t("Kosong. File yang dihapus dari aplikasi disimpan di sini ${Trash.DAYS} hari sebelum hilang permanen.", "Empty. Files deleted in the app are kept here for ${Trash.DAYS} days before permanent removal.")).setPositiveButton("Tutup", null).show()
            return
        }
        val labels = items.map { Lang.t("${it.name}\n${Trash.daysLeft(it)} hari lagi · ${fmtSize(it.size)}", "${it.name}\n${Trash.daysLeft(it)} days left · ${fmtSize(it.size)}") }.toTypedArray()
        FBuilder(this) { pal() }.setTitle("Tempat sampah (${items.size})").setItems(labels) { _, i ->
            val it = items[i]
            FBuilder(this) { pal() }.setTitle(it.name).setItems(arrayOf("Pulihkan", "Hapus permanen")) { _, w ->
                if (w == 0) restoreTrash(it) else { Trash.delete(this, it); toast("Dihapus permanen"); trashDialog() }
            }.setNegativeButton("Batal", null).show()
        }.setNeutralButton("Kosongkan") { _, _ ->
            FBuilder(this) { pal() }.setTitle("Kosongkan tempat sampah?").setMessage("Semua file di dalamnya dihapus permanen dan tidak bisa dipulihkan.")
                .setPositiveButton("Kosongkan") { _, _ -> Trash.empty(this); toast("Tempat sampah dikosongkan") }.setNegativeButton("Batal", null).show()
        }.setNegativeButton("Tutup", null).show()
    }

    /** Pulihkan ke folder asalnya; bila folder itu tidak bisa ditulis, minta pengguna memilih folder. */
    private fun restoreTrash(it: Trash.Item) {
        val parent = Trash.originalParent(it)
        val u = if (parent != null) Trash.restoreInto(this, it, parent) else null
        if (u != null) { Trash.delete(this, it); toast(Lang.t("Dipulihkan ke folder asal: ${it.name}", "Restored to original folder: ${it.name}")); return }
        toast("Folder asal tidak bisa ditulis. Pilih folder tujuan.")
        pendingRestore = it
        pickTree.launch(null)
    }

    /** Bungkus kolom isian dengan jarak kiri-kanan 20dp supaya tidak selebar dialog. */
    private fun padded(v: View): View = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), dp(4)); addView(v, LinearLayout.LayoutParams(-1, -2)) }

    // ---------- Koleksi (rak buku buatan sendiri) ----------
    private fun colPrefs() = getSharedPreferences("col", 0)
    private fun collections(): List<String> = colPrefs().all.keys.sortedBy { it.lowercase() }
    private fun colBooks(name: String): Set<String> = (colPrefs().getString(name, "") ?: "").split("\n").filter { it.isNotEmpty() }.toSet()
    private fun setColBooks(name: String, keys: Set<String>) = colPrefs().edit().putString(name, keys.joinToString("\n")).apply()

    /** Dialog membuat koleksi baru; bila [u] diberikan, buku itu langsung dimasukkan. */
    private fun newCollectionDialog(u: String?) {
        val et = EditText(this).field().apply { hint = "Nama koleksi"; setSingleLine() }
        FBuilder(this) { pal() }.setTitle("Koleksi baru").setView(padded(et))
            .setPositiveButton("Buat") { _, _ ->
                val nm = et.text.toString().trim().replace("\n", " ")
                if (nm.isEmpty()) return@setPositiveButton
                setColBooks(nm, if (u != null) colBooks(nm) + keyOf(Uri.parse(u)) else colBooks(nm))
                rebuildLists()
            }.setNegativeButton("Batal", null).show()
    }

    private fun collectionDialog(u: String, n: String) {
        val k = keyOf(Uri.parse(u))
        val cols = collections()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        if (cols.isEmpty()) box.addView(TextView(this).apply { text = "Belum ada koleksi. Ketuk \"Koleksi baru\" untuk membuat."; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant) })
        val checks = cols.map { c -> CheckBox(this).themed(false).apply { text = c; isChecked = k in colBooks(c); setTextColor(cFg) }.also { box.addView(it) } }
        FBuilder(this) { pal() }.setTitle("Koleksi: " + n.substringBeforeLast('.')).setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Simpan") { _, _ ->
                cols.forEachIndexed { i, c -> val cur = colBooks(c); setColBooks(c, if (checks[i].isChecked) cur + k else cur - k) }
                rebuildLists()
            }
            .setNeutralButton("Koleksi baru") { _, _ -> newCollectionDialog(u) }
            .setNegativeButton("Batal", null).show()
    }

    private fun collectionMenu(c: String) {
        FBuilder(this) { pal() }.setTitle(c).setItems(arrayOf("Ganti nama…", "Hapus koleksi (bukunya tetap di rak)")) { _, w ->
            if (w == 0) {
                val et = EditText(this).field().apply { setSingleLine(); setText(c) }
                FBuilder(this) { pal() }.setTitle("Ganti nama koleksi").setView(padded(et))
                    .setPositiveButton("Simpan") { _, _ ->
                        val nn = et.text.toString().trim().replace("\n", " ")
                        if (nn.isNotEmpty() && nn != c) {
                            val books = colBooks(c) + colBooks(nn)
                            colPrefs().edit().remove(c).apply(); setColBooks(nn, books)
                            if (homeCol == c) homeCol = nn
                            rebuildLists()
                        }
                    }.setNegativeButton("Batal", null).show()
            } else {
                colPrefs().edit().remove(c).apply()
                if (homeCol == c) homeCol = ""
                rebuildLists()
            }
        }.setNegativeButton("Batal", null).show()
    }

    private fun tagDialog(u: String, n: String) {
        val k = keyOf(Uri.parse(u))
        val cur = tagsOf(k)
        val opts = (listOf("Wattpad", "Sedang dibaca", "Selesai") + allTags()).distinct()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val checks = opts.map { tg -> CheckBox(this).themed(false).apply { text = tg; isChecked = tg in cur; setTextColor(cFg) }.also { box.addView(it) } }
        val et = EditText(this).field().apply { hint = "Tag baru (pisahkan dengan koma)"; setSingleLine() }
        box.addView(et)
        FBuilder(this) { pal() }.setTitle("Tag: " + n.substringBeforeLast('.')).setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Simpan") { _, _ ->
                val sel = checks.filter { it.isChecked }.map { it.text.toString() } + et.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
                setTags(k, sel); rebuildLists()
            }.setNegativeButton("Batal", null).show()
    }

    // ---------- Cadangan otomatis: penanda, sorotan, posisi/progres baca, tag, koleksi ----------
    private val BACKUP_PREFS = listOf("bm", "hl", "pos", "prog", "tg", "col")
    private var lastAutoBackup = 0L

    private fun backupJson(): String {
        val root = org.json.JSONObject().put("v", 1).put("time", System.currentTimeMillis())
        for (nm in BACKUP_PREFS) {
            val o = org.json.JSONObject()
            for ((k, v) in getSharedPreferences(nm, 0).all) if (v is String) o.put(k, v)
            root.put(nm, o)
        }
        return root.toString()
    }

    private fun applyBackup(json: String): Int {
        var n = 0
        val root = org.json.JSONObject(json)
        for (nm in BACKUP_PREFS) {
            val o = root.optJSONObject(nm) ?: continue
            val e = getSharedPreferences(nm, 0).edit()
            val it = o.keys()
            while (it.hasNext()) { val k = it.next(); e.putString(k, o.getString(k)); n++ }
            e.apply()
        }
        return n
    }

    private fun writeBackup(tree: Uri, json: String): Boolean {
        val docId = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val name = "fileviewer-cadangan.json"
        var target: Uri? = null
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name) { target = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)); break }
        }
        val d = target ?: DocumentsContract.createDocument(contentResolver, parent, "application/json", name) ?: return false
        contentResolver.openOutputStream(d, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) } ?: return false
        getSharedPreferences("s", 0).edit().putLong("bkTime", System.currentTimeMillis()).apply()
        return true
    }

    private fun autoBackup(force: Boolean = false) {
        val tree = getSharedPreferences("s", 0).getString("bkDir", null)?.let { Uri.parse(it) } ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoBackup < 20000) return
        lastAutoBackup = now
        val json = backupJson()
        thread { try { writeBackup(tree, json) } catch (e: Throwable) { } }
    }

    private val pickBackupDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { }
            getSharedPreferences("s", 0).edit().putString("bkDir", u.toString()).apply()
            autoBackup(true); toast("Cadangan otomatis aktif")
        }
    }

    private val pickRestore = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) thread {
            val n = try { applyBackup(contentResolver.openInputStream(u)!!.use { String(it.readBytes(), Charsets.UTF_8) }) } catch (e: Throwable) { -1 }
            runOnUiThread { toast(if (n < 0) "Berkas cadangan tidak valid" else Lang.t("$n data dipulihkan. Buka ulang bukunya untuk melihat hasilnya.", "$n records restored. Reopen the books to see them.")) }
        }
    }

    private fun autoBackupDialog() {
        dlg?.dismiss()
        val sp = getSharedPreferences("s", 0)
        val dir = sp.getString("bkDir", null)
        val tm = sp.getLong("bkTime", 0L)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(12)) }
        box.addView(TextView(this).apply {
            M3.Type.apply(this, M3.Type.R.BodyMedium, cFg)
            text = if (dir == null) "Belum aktif. Pilih sebuah folder, lalu penanda, sorotan, posisi dan progres baca, tag, serta koleksi dicadangkan otomatis setiap kali kamu keluar dari aplikasi."
            else "Aktif. Terakhir dicadangkan: " + (if (tm == 0L) "belum pernah" else stamp(tm)) + Lang.t("\nBerkas: fileviewer-cadangan.json di folder pilihanmu.", "\nFile: fileviewer-cadangan.json in your chosen folder.")
        })
        box.addView(LinearLayout(this).apply { setPadding(0, dp(12), 0, 0); addView(abtn(if (dir == null) "Pilih folder…" else "Ganti folder…", true) { dlg?.dismiss(); pickBackupDir.launch(null) }) })
        if (dir != null) box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Cadangkan sekarang", false) { autoBackup(true); toast("Mencadangkan…"); dlg?.dismiss() }) })
        box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Penyimpanan…", false) { storageDialog() }) })
        box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Pulihkan dari berkas cadangan…", false) { dlg?.dismiss(); pickRestore.launch(arrayOf("application/json", "*/*")) }) })
        if (currentUri != null && homeScroll.visibility != View.VISIBLE) box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Pulihkan versi sebelumnya file ini…", false) { dlg?.dismiss(); backupDialog() }) })
        if (dir != null) box.addView(LinearLayout(this).apply { setPadding(0, dp(6), 0, 0); addView(abtn("Matikan cadangan otomatis", false) { sp.edit().remove("bkDir").apply(); toast("Cadangan otomatis dimatikan"); dlg?.dismiss() }) })
        dlg = FBuilder(this) { pal() }.setTitle("Cadangan & pemulihan").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Tutup", null).create().also { it.show() }
    }

    private fun listKids(tree: Uri, docId: String): List<Triple<String, String, String>> = try {
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        (contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), cols, null, null, null)?.use { c ->
            generateSequence { if (c.moveToNext()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null }.toList()
        } ?: emptyList()).sortedWith(compareBy({ it.third != DocumentsContract.Document.MIME_TYPE_DIR }, { it.second.lowercase() }))
    } catch (e: Exception) { emptyList() }

    // semua isi folder favorit pilihan langsung tampil di beranda (menggantikan "Terakhir dibuka")
    private fun pinnedSection(rec: String) {
        val p = rec.split("\t"); if (p.size < 2) return
        val tree = Uri.parse(p[0]); val name = p[1]
        val docId = p.getOrNull(2) ?: DocumentsContract.getTreeDocumentId(tree)
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
        }
        head.addView(TextView(this).apply { text = name; M3.Type.apply(this, M3.Type.R.TitleLarge, cFg) }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(perPageChip("pin", "Isi folder per halaman") { smoothRebuild() })
        head.addView(TextView(this).apply {
            text = "Ganti"; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); gravity = Gravity.CENTER; minHeight = dp(40)
            setPadding(dp(12), dp(10), dp(12), dp(10)); Ed.text(this, sch); setOnClickListener { chooseHomeFolder() }
        })
        listBox.addView(head)
        val cached = kidsCache?.takeIf { it.first == rec }?.second ?: loadPinnedDisk(rec)?.also { kidsCache = rec to it }
        if (cached == null) {   // belum ada cache: tampilkan "Memuat…" lalu baca folder di latar belakang (tidak memblokir layar)
            listBox.addView(spinnerView())
            refreshPinned(rec, tree, docId, null)
            return
        }
        refreshPinned(rec, tree, docId, cached)   // cache dipakai langsung; isi terbaru menyusul bila berbeda
        val all = cached
        val kids = all.filter { it.second.contains(homeFilter, true) }
        if (kids.isEmpty()) { listBox.addView(TextView(this).apply { text = "Folder kosong."; setTextColor(sch.onSurfaceVariant) }); return }
        pageTop["pin"] = listBox.childCount
        pageSlice("pin", homeFilter + "|" + rec, kids).forEach { (id, n, m) ->
            val dir = m == DocumentsContract.Document.MIME_TYPE_DIR
            val fu = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            val rv = row(if (dir) "folder" else "file", n, if (dir) "" else progSub(fu.toString()), if (dir) "folder" else n.substringAfterLast('.', "file").take(5), onLong = if (dir) null else ({ fileActionMenu(fu, n) }), cover = if (dir) null else fu.toString()) {
                if (dir) browse(tree, id) else { bResume = null; openUri(fu) }
            }
            listBox.addView(if (dir) rv else swipeable(rv, fu, n))
        }
        pagerView("pin", kids.size) { smoothRebuild() }?.let { listBox.addView(it) }
        if (kids.any { it.third != DocumentsContract.Document.MIME_TYPE_DIR }) swipeHintOnce()
    }

    // ---------- cache isi folder di disk: sesudah aplikasi dimulai ulang, folder langsung tampil lalu disegarkan di latar belakang ----------
    private fun folderCacheFile(key: String) = java.io.File(java.io.File(cacheDir, "folder").apply { mkdirs() }, Integer.toHexString(key.hashCode()) + ".tsv")

    private fun saveFolderRows(key: String, rows: List<List<String>>) {
        try {
            var text: String? = null
            if (EpubCore.available) try {
                val arr = org.json.JSONArray(); for (r in rows) arr.put(org.json.JSONArray(r))
                text = rustCore.folderTsv(0, key, arr.toString())
            } catch (e: Throwable) { }
            if (text == null) {   // cadangan Kotlin bila modul Rust tidak ada
                val sb = StringBuilder(Uri.encode(key)).append('\n')
                for (r in rows) sb.append(r.joinToString("\t") { Uri.encode(it) }).append('\n')
                text = sb.toString()
            }
            folderCacheFile(key).writeText(text)
        } catch (e: Throwable) { }
    }

    private fun loadFolderRows(key: String): List<List<String>>? = try {
        val f = folderCacheFile(key)
        if (!f.exists()) null else {
            val txt = f.readText()
            var fast: List<List<String>>? = null
            if (EpubCore.available) try {
                rustCore.folderTsv(1, key, txt)?.let { js ->
                    val a = org.json.JSONArray(js)
                    fast = (0 until a.length()).map { i -> val r = a.getJSONArray(i); (0 until r.length()).map { j -> r.getString(j) } }
                }
            } catch (e: Throwable) { fast = null }
            if (fast != null) fast else {
                val lines = txt.lines().let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
                if (lines.isEmpty() || Uri.decode(lines[0]) != key) null   // tabrakan nama berkas: abaikan
                else lines.drop(1).filter { it.isNotEmpty() }.map { l -> l.split('\t').map { Uri.decode(it) } }
            }
        }
    } catch (e: Throwable) { null }

    private fun saveKidsDisk(key: String, k: List<Kid>) = saveFolderRows("kids:$key", k.map { listOf(it.id, it.name, it.mime, it.mod.toString(), it.size.toString(), it.path) })
    private fun loadKidsDisk(key: String): List<Kid>? = loadFolderRows("kids:$key")?.filter { it.size >= 5 }
        ?.map { Kid(it[0], it[1], it[2], it[3].toLongOrNull() ?: 0L, it[4].toLongOrNull() ?: 0L, it.getOrElse(5) { "" }) }
    private fun savePinnedDisk(rec: String, k: List<Triple<String, String, String>>) = saveFolderRows("pin:$rec", k.map { listOf(it.first, it.second, it.third) })
    private fun loadPinnedDisk(rec: String): List<Triple<String, String, String>>? = loadFolderRows("pin:$rec")?.filter { it.size >= 3 }?.map { Triple(it[0], it[1], it[2]) }

    private var pinnedBusy = false
    private var pinnedAt = 0L

    /** Baca ulang isi folder favorit beranda di latar belakang; beranda disusun ulang hanya bila isinya berubah (atau belum ada cache). */
    private fun refreshPinned(rec: String, tree: Uri, docId: String, cached: List<Triple<String, String, String>>?) {
        if (pinnedBusy) return
        if (cached != null && System.currentTimeMillis() - pinnedAt < 5000) return   // jangan berulang saat mengetik di kolom cari
        pinnedBusy = true
        thread {
            val k = listKids(tree, docId)
            if (cached == null || k != cached) savePinnedDisk(rec, k)
            runOnUiThread {
                pinnedBusy = false; pinnedAt = System.currentTimeMillis()
                if (cached == null || k != cached) {
                    kidsCache = rec to k
                    if (homeScroll.visibility == View.VISIBLE && bTree == null) rebuildLists()
                }
            }
        }
    }

    private fun chooseHomeFolder() {
        val dirs = lst("dir").map { it.split("\t") }.filter { it.size >= 2 }
        val names = dirs.map { it[1] } + "Terakhir dibuka (tanpa folder)"
        FBuilder(this) { pal() }.setTitle("Tampilkan di beranda").setItems(names.toTypedArray()) { _, i ->
            getSharedPreferences("r", 0).edit().putString("homeDir", if (i < dirs.size) dirs[i].joinToString("\t") else "").apply()
            kidsCache = null; rebuildLists()
        }.show()
    }

    private fun browseUp() {
        val t = bTree ?: return goHome()
        val root = DocumentsContract.getTreeDocumentId(t)
        if (bId == root) goHome() else browse(t, if (bId.contains('/')) bId.substringBeforeLast('/') else root)
    }

    // ---------- pencarian dan urutan di dalam folder ----------
    private class Kid(val id: String, val name: String, val mime: String, val mod: Long, val size: Long, val path: String = "")

    private var bKids: List<Kid> = emptyList()
    private var bQuery = ""
    private var bDeep = false
    private var bDeepResults: List<Kid>? = null
    private var bToken = 0
    private var bListBox: LinearLayout? = null

    private fun sortPrefs() = getSharedPreferences("s", 0)
    private var browseSort: Int
        get() = sortPrefs().getInt("browseSort", 0)
        set(v) { sortPrefs().edit().putInt("browseSort", v).apply() }
    private var browseAsc: Boolean
        get() = sortPrefs().getBoolean("browseAsc", true)
        set(v) { sortPrefs().edit().putBoolean("browseAsc", v).apply() }
    private var shelfSort: Int
        get() = sortPrefs().getInt("shelfSort", 3)
        set(v) { sortPrefs().edit().putInt("shelfSort", v).apply() }
    private var shelfAsc: Boolean
        get() = sortPrefs().getBoolean("shelfAsc", true)
        set(v) { sortPrefs().edit().putBoolean("shelfAsc", v).apply() }

    private fun listKidsFull(tree: Uri, docId: String, path: String = ""): List<Kid> = try {
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE)
        contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), cols, null, null, null)?.use { c ->
            generateSequence {
                if (c.moveToNext()) Kid(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4), path) else null
            }.toList()
        } ?: emptyList()
    } catch (e: Exception) { emptyList() }

    /** Tanggal ubah dan ukuran satu dokumen (dipakai mengurutkan Rak buku); di-cache supaya urutan cepat. */
    private val metaCache = HashMap<String, Pair<Long, Long>>()
    private val metaFresh = HashSet<String>()   // sudah diperiksa ulang pada sesi ini
    private var metaLoaded = false
    private var metaBusy = false
    private fun metaFile() = java.io.File(cacheDir, "meta.tsv")

    private fun loadMetaDisk() {
        try {
            metaFile().takeIf { it.exists() }?.forEachLine { l ->
                val p = l.split('\t')
                if (p.size >= 3) metaCache[Uri.decode(p[0])] = (p[1].toLongOrNull() ?: 0L) to (p[2].toLongOrNull() ?: 0L)
            }
        } catch (e: Throwable) { }
    }

    private fun saveMetaDisk() {
        try { metaFile().writeText(metaCache.entries.joinToString("\n") { "${Uri.encode(it.key)}\t${it.value.first}\t${it.value.second}" }) } catch (e: Throwable) { }
    }

    private fun queryMeta(u: String): Pair<Long, Long> = try {
        contentResolver.query(Uri.parse(u), arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) (if (c.isNull(0)) 0L else c.getLong(0)) to (if (c.isNull(1)) 0L else c.getLong(1)) else 0L to 0L
        } ?: (0L to 0L)
    } catch (e: Throwable) { 0L to 0L }

    /** Tanggal ubah dan ukuran satu dokumen (dipakai mengurutkan Rak buku). Dibaca dari cache (memori + disk), tidak pernah bertanya ke penyimpanan di thread utama. */
    private fun docMeta(u: String): Pair<Long, Long> {
        if (!metaLoaded) { metaLoaded = true; loadMetaDisk() }
        return metaCache[u] ?: (0L to 0L)
    }

    /** Periksa ulang tanggal dan ukuran di latar belakang; Rak buku disusun ulang hanya bila ada yang berbeda dari cache. */
    private fun refreshMetaAsync(uris: List<String>) {
        val todo = uris.filter { it !in metaFresh }
        if (todo.isEmpty() || metaBusy) return
        metaBusy = true
        thread {
            val out = HashMap<String, Pair<Long, Long>>()
            for (u in todo) out[u] = queryMeta(u)
            runOnUiThread {
                metaBusy = false
                var changed = false
                for ((u, m) in out) { if (metaCache[u] != m) { metaCache[u] = m; changed = true }; metaFresh.add(u) }
                if (changed) {
                    saveMetaDisk()
                    if (homeScroll.visibility == View.VISIBLE && bTree == null && (shelfSort == 1 || shelfSort == 2)) refreshShelf()
                }
            }
        }
    }

    /** Label ukuran berkas: dihitung modul Rust (browse::fmt_size); versi Kotlin hanya cadangan bila .so tidak ada. */
    private fun fmtSize(b: Long): String {
        if (EpubCore.available) try { rustCore.fmtSize(b, decSep())?.let { return it } } catch (e: Throwable) { }
        return when {
            b <= 0 -> ""
            b < 1024 -> "$b B"
            b < 1024 * 1024 -> "${b / 1024} KB"
            else -> String.format("%.1f MB", b / 1048576.0)
        }
    }

    private fun fmtDate(t: Long): String = if (t <= 0) "" else java.text.SimpleDateFormat("d MMM yyyy", if (Lang.english) java.util.Locale.ENGLISH else java.util.Locale("id", "ID")).format(java.util.Date(t))

    private fun metaSub(k: Kid, dir: Boolean): String {
        if (EpubCore.available) try { rustCore.metaSub(k.path, k.size, dir, fmtDate(k.mod), decSep())?.let { return it } } catch (e: Throwable) { }
        val parts = ArrayList<String>()
        if (k.path.isNotEmpty()) parts.add(k.path)
        if (!dir) fmtSize(k.size).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        fmtDate(k.mod).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        return parts.joinToString(" · ")
    }

    /** Urutan isi folder dihitung modul Rust (browse::sort_idx); sortedWith di bawah hanya cadangan. */
    private fun sortKids(l: List<Kid>): List<Kid> {
        if (EpubCore.available && l.size > 1) try {
            val idx = rustCore.kidsSort(
                l.joinToString("\u0001") { it.name }, LongArray(l.size) { l[it].mod }, LongArray(l.size) { l[it].size },
                BooleanArray(l.size) { l[it].mime == DocumentsContract.Document.MIME_TYPE_DIR }, browseSort, browseAsc)
            if (idx != null && idx.size == l.size && idx.all { it in l.indices }) return idx.map { l[it] }
        } catch (e: Throwable) { }
        val cmp: Comparator<Kid> = when (browseSort) {
            1 -> compareBy<Kid> { it.mod }
            2 -> compareBy<Kid> { it.size }
            else -> compareBy<Kid> { it.name.lowercase() }
        }
        val dirFirst = compareBy<Kid> { it.mime != DocumentsContract.Document.MIME_TYPE_DIR }
        return l.sortedWith(dirFirst.then(if (browseAsc) cmp else cmp.reversed()))
    }

    /** Baris chip urutan: Nama / Tanggal / Ukuran (+ "Terakhir dibuka" di Rak buku) dan tombol naik/turun. */
    /** Setelah filter urutan diganti di dalam folder: item muncul bergantian (memudar masuk sambil naik sedikit), sama seperti Rak buku. */
    private fun animateBrowseIn() {
        val box = bListBox ?: return
        (0 until box.childCount).map { box.getChildAt(it) }.take(16).forEachIndexed { i, v ->
            v.alpha = 0f; v.translationY = dp(14).toFloat()
            v.animate().alpha(1f).translationY(0f).setStartDelay(i * 24L).setDuration(280)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    private fun sortRow(keys: List<Pair<String, Int>>, cur: Int, asc: Boolean, onPick: (Int, Boolean) -> Unit): View =
        HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; setPadding(0, dp(4), 0, dp(12))
            addView(LinearLayout(this@MainActivity).apply {
                isBaselineAligned = false
                keys.forEach { (label, key) -> addView(tagPill(label, cur == key) { onPick(key, if (cur == key) !asc else true) }) }
                if (cur != 3) addView(tagPill(if (asc) Lang.t("Naik", "Ascending") + " ▲" else Lang.t("Turun", "Descending") + " ▼", false) { onPick(cur, !asc) })
            })
        }

    private fun browse(tree: Uri, docId: String) {
        homeBox.removeAllViews()
        bTree = tree; bId = docId
        bQuery = ""; bDeepResults = null; bToken++
        val nm = docId.substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder" }
        val rec = "$tree\t$nm\t$docId"
        val star = icon("star") { }
        fun refreshStar() = setIcon(star, if (lst("dir").contains(rec)) "star_fill" else "star")
        star.setOnClickListener { val l = lst("dir"); putLst("dir", if (l.contains(rec)) l - rec else listOf(rec) + l); refreshStar() }
        refreshStar()
        homeBox.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(backRow("Kembali") { browseUp() }, LinearLayout.LayoutParams(-2, -2))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(star)
        })
        val togHolder = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun buildToggle() {
            togHolder.removeAllViews()
            fun pick(g: Boolean) { if (browseGrid != g) { browseGrid = g; buildToggle(); smoothRebuild(bListBox) { renderBrowse(tree, docId) } } }
            togHolder.addView(perPageChip("b:$docId", "Isi folder per halaman") { buildToggle(); smoothRebuild(bListBox) { renderBrowse(tree, docId) } })
            togHolder.addView(shelfToggle("list", !browseGrid) { pick(false) })
            togHolder.addView(shelfToggle("grid", browseGrid) { pick(true) })
        }
        buildToggle()
        homeBox.addView(LinearLayout(this).apply {   // judul folder + pilihan list/grid (sama seperti Rak buku)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))   // jarak ke kolom cari di bawahnya
            addView(TextView(context).apply { text = nm; M3.Type.apply(this, M3.Type.R.HeadlineSmall, cFg); setPadding(dp(4), dp(8), 0, dp(12)) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(togHolder)
        })
        val bKey = "$tree\t$docId"
        val cachedKids = bCache[bKey] ?: loadKidsDisk(bKey)?.also { bCache[bKey] = it }
        bKids = cachedKids ?: emptyList()
        bLoading = cachedKids == null
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bListBox = box
        // pencarian nama file/folder: di folder ini, atau sampai ke subfolder bila dicentang
        val sortHolder = FrameLayout(this)
        fun buildSortRow() {
            sortHolder.removeAllViews()
            sortHolder.addView(sortRow(listOf("Nama" to 0, "Tanggal" to 1, "Ukuran" to 2), browseSort, browseAsc) { k, a -> browseSort = k; browseAsc = a; buildSortRow(); smoothRebuild(bListBox) { renderBrowse(tree, docId) } })
        }
        buildSortRow()
        val deepChip = FrameLayout(this)
        fun buildDeep() {
            deepChip.removeAllViews()
            deepChip.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false; setPadding(0, dp(8), 0, dp(6))   // jarak dari kolom cari dan dari baris urutan di bawahnya
                addView(LinearLayout(this@MainActivity).apply {
                    isBaselineAligned = false
                    addView(tagPill("Cari juga di subfolder", bDeep) { bDeep = !bDeep; buildDeep(); startDeepSearch(tree, docId) })
                    addView(tagPill("Cari isi file di folder ini", false) { allBooksSearchDialog(tree to docId) })
                })
            })
        }
        buildDeep()
        homeBox.addView(EditText(this).apply {
            hint = "Cari nama file atau folder"; M3.Type.apply(this, M3.Type.R.BodyLarge); setSingleLine()
            Themed.field(this, pal()); Ed.searchBar(this, sch)
            withIcon(this, "search", sch.onSurfaceVariant, 20, 12)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    bQuery = s.toString()
                    if (bDeep && bQuery.trim().length >= 2) { handler.removeCallbacks(deepRun); deepRun = Runnable { startDeepSearch(tree, docId) }; handler.postDelayed(deepRun, 450); renderBrowse(tree, docId) }
                    else { bDeepResults = null; renderBrowse(tree, docId) }
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        })
        homeBox.addView(deepChip)
        homeBox.addView(sortHolder)
        homeBox.addView(box)
        renderBrowse(tree, docId)
        // isi folder dibaca di latar belakang; layar langsung tampil (dari cache bila ada), daftar menyusul bila berubah
        thread {
            val k = listKidsFull(tree, docId)
            if (cachedKids == null || !sameKids(cachedKids, k)) saveKidsDisk(bKey, k)
            runOnUiThread {
                if (bCache.size > 24) bCache.clear()
                bCache[bKey] = k
                if (bTree != tree || bId != docId) return@runOnUiThread   // pengguna sudah pindah folder / beranda
                val changed = bLoading || !sameKids(bKids, k)
                bLoading = false
                if (changed) { bKids = k; renderBrowse(tree, docId) }
            }
        }
    }

    private val bCache = HashMap<String, List<Kid>>()
    private var bLoading = false
    /** Tanda 64-bit isi folder dari Rust (browse::kids_sig); Long.MIN_VALUE bila gagal. */
    private fun kidsSigOf(k: List<Kid>): Long = try {
        rustCore.kidsSig(k.joinToString("\u0001") { it.id }, k.joinToString("\u0001") { it.name },
            LongArray(k.size) { k[it].mod }, LongArray(k.size) { k[it].size })
    } catch (e: Throwable) { Long.MIN_VALUE }

    private fun sameKids(a: List<Kid>, b: List<Kid>): Boolean {
        if (a.size != b.size) return false
        if (EpubCore.available) {
            val x = kidsSigOf(a); val y = kidsSigOf(b)
            if (x != Long.MIN_VALUE && y != Long.MIN_VALUE) return x == y
        }
        return a.indices.all { a[it].id == b[it].id && a[it].name == b[it].name && a[it].mod == b[it].mod && a[it].size == b[it].size }
    }

    private var deepRun = Runnable { }

    /** Cari ke semua subfolder (di latar belakang, maksimal 4000 entri dan 300 hasil); hasil dipakai bila kata kunci belum berubah. */
    private fun startDeepSearch(tree: Uri, docId: String) {
        val q = bQuery.trim()
        if (!bDeep || q.length < 2) { bDeepResults = null; renderBrowse(tree, docId); return }
        val token = ++bToken
        bDeepResults = null
        renderBrowse(tree, docId)
        thread {
            val out = ArrayList<Kid>()
            var visited = 0
            val queue = ArrayDeque<Pair<String, String>>()   // (docId, path)
            queue.add(docId to "")
            while (queue.isNotEmpty() && visited < 4000 && out.size < 300 && token == bToken) {
                val (id, path) = queue.removeFirst()
                for (k in listKidsFull(tree, id, path)) {
                    visited++
                    val isDir = k.mime == DocumentsContract.Document.MIME_TYPE_DIR
                    if (k.name.contains(q, true)) out.add(k)
                    if (isDir) queue.add(k.id to (if (path.isEmpty()) k.name else "$path/${k.name}"))
                }
            }
            if (token == bToken) runOnUiThread { if (token == bToken && bTree == tree) { bDeepResults = out; renderBrowse(tree, docId) } }
        }
    }

    private fun renderBrowse(tree: Uri, docId: String) {
        val box = bListBox ?: return
        box.removeAllViews()
        val q = bQuery.trim()
        val deep = q.isNotEmpty() && bDeep
        val base = if (deep) (bDeepResults ?: emptyList()) else bKids
        val shown = sortKids(if (q.isEmpty()) base else base.filter { it.name.contains(q, true) })
        if (deep && bDeepResults == null) box.addView(TextView(this).apply { text = "Mencari di subfolder…"; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(dp(4), dp(8), 0, dp(8)) })
        else if (shown.isEmpty() && bLoading) box.addView(spinnerView())
        else if (shown.isEmpty()) box.addView(TextView(this).apply { text = if (q.isEmpty()) "Folder kosong." else "Tidak ada yang cocok."; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(dp(4), dp(8), 0, dp(8)) })
        val bKey = "b:$docId"
        val pshown = pageSlice(bKey, "$q|$browseSort|$browseAsc|$deep", shown)
        val pager = pagerView(bKey, shown.size) { smoothRebuild(box) { renderBrowse(tree, docId) } }
        pageTop[bKey] = box.childCount
        if (browseGrid) {   // grid: folder = ubin folder, file = sampul + judul + progres; geser-aksi diganti tekan lama (menu file)
            val cells = pshown.map { k ->
                val dir = k.mime == DocumentsContract.Document.MIME_TYPE_DIR
                val u = DocumentsContract.buildDocumentUriUsingTree(tree, k.id).toString()
                if (dir) dirCell(k.name, null) { browse(tree, k.id) }
                else shelfCell(u, k.name, { bResume = tree to docId; openUri(Uri.parse(u)) }, { fileActionMenu(Uri.parse(u), k.name) })
            }
            if (cells.isNotEmpty()) box.addView(homeGrid(cells, gridCols, 12, 0))
            if (pager != null) box.addView(pager)
            return
        }
        pshown.forEach { k ->
            val dir = k.mime == DocumentsContract.Document.MIME_TYPE_DIR
            val u = DocumentsContract.buildDocumentUriUsingTree(tree, k.id).toString()
            val sub = listOf(if (dir) "" else progSub(u), metaSub(k, dir)).filter { it.isNotEmpty() }.joinToString(" · ")
            val rv = row(if (dir) "folder" else "file", k.name, sub, if (dir) "folder" else k.name.substringAfterLast('.', "file").take(5), if (dir) null else ({ fileActionMenu(Uri.parse(u), k.name) }), cover = if (dir) null else u) {
                if (dir) browse(tree, k.id) else { bResume = tree to docId; openUri(Uri.parse(u)) }
            }
            box.addView(if (dir) rv else swipeable(rv, Uri.parse(u), k.name))
        }
        if (pager != null) box.addView(pager)
        if (shown.any { it.mime != DocumentsContract.Document.MIME_TYPE_DIR }) swipeHintOnce()
    }

    // ---------- dokumen ----------
    private fun setContent(cs: CharSequence, mono: Boolean) {
        loading = true; fmtTouched = false; editor.setText(cs); loading = false; hideDel()
        dirty = false; hist.clear(); hi = -1
        if (editing) snap()
        updateStatus(); setTitle2()
        editor.post { updateColumns(true) }
    }

    private fun queryName(uri: Uri): String =
        contentResolver.query(uri, null, null, null, null)?.use {
            val i = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (it.moveToFirst() && i >= 0) it.getString(i) else null
        } ?: (uri.lastPathSegment ?: "file")

    private var openGen = 0

    /** Buka file. Pengecekan awal (file ada atau tidak, nama, jenis) dikerjakan di latar belakang supaya layar tidak menunggu penyimpanan yang lambat.
     *  [onReady] dipanggil setelah isi file benar-benar tampil (untuk EPUB itu terjadi sesudah dimuat di latar belakang). */
    private fun openUri(uri: Uri, onReady: (() -> Unit)? = null) {
        val g = ++openGen
        thread {
            val exists = docExists(uri)
            var name = ""; var mime = ""; var img = false
            if (exists) {
                name = try { queryName(uri) } catch (e: Throwable) { (uri.lastPathSegment ?: "file").substringAfterLast('/') }
                mime = try { contentResolver.getType(uri) } catch (e: Throwable) { null } ?: ""
                img = try { looksLikeImage(uri, mime, name.substringAfterLast('.', "").lowercase()) } catch (e: Throwable) { false }
            }
            runOnUiThread { if (g == openGen) openUriNow(uri, exists, name, mime, img, onReady) }
        }
    }

    private fun openUriNow(uri: Uri, exists: Boolean, name: String, mime: String, isImg: Boolean, onReady: (() -> Unit)?) {
        if (!exists) {   // file sudah dipindah/dihapus/diganti nama dari luar aplikasi: jangan dibuka (dulu bisa membuat aplikasi tertutup)
            val nm = lst("l").plus(lst("fav")).firstOrNull { it.startsWith("$uri\t") }?.split("\t")?.getOrNull(1) ?: (uri.lastPathSegment ?: "file").substringAfterLast('/')
            staleEntryDialog(uri, nm); return
        }
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (ignored: Exception) {}
        // video (dari Buka file, riwayat, atau "File Saya") langsung ke pemutar; buku yang sedang terbuka tidak ditutup
        if (fileClass(name, mime) == "video") {
            startActivity(Intent(this, VideoActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("url", uri.toString()))
            onReady?.invoke()
            // dibuka dari aplikasi lain hanya untuk videonya: tutup layar utama yang kosong, supaya "kembali" langsung ke asal
            if (uri == launchUri && currentUri == null) finish()
            return
        }
        savePos()
        adoptTwin(uri, name)
        closeBook(); currentUri = uri; currentName = name; convertedDoc = false
        var deferred = false     // EPUB dibuka di latar belakang: langkah penutup (riwayat, posisi, draf, onReady) dijalankan setelah siap
        val ext = currentName.substringAfterLast('.', "").lowercase()
        try {
            when {
                isImg -> { showImage(uri); editing = false; show(imageView) }
                ext == "epub" || mime == "application/epub+zip" -> { editing = false; deferred = true; openEpubAsync(uri) { loadProg(); addRecent(uri, currentName); restorePos(uri); offerDraft(uri); onReady?.invoke() } }
                ext == "cbz" || mime == "application/vnd.comicbook+zip" -> {
                    currentUri = null; addRecent(uri, currentName)
                    startActivity(Intent(this, CbzActivity::class.java).putExtra("uri", uri.toString()))
                    onReady?.invoke(); return
                }
                ext == "pdf" || mime == "application/pdf" -> { editing = false; openPdf(uri, name, onReady); return }
                ext in setOf("mobi", "azw3", "azw", "prc") || mime == "application/x-mobipocket-ebook" -> {
                    editing = false; deferred = true; convertedDoc = true
                    val title = currentName.substringBeforeLast('.')
                    openEpubAsync(uri, { raw ->
                        htmlCore.mobiToEpub(raw, title) ?: throw Exception(htmlCore.lastMessage() ?: "File MOBI tidak bisa dibuka")
                    }) { loadProg(); addRecent(uri, currentName); restorePos(uri); onReady?.invoke() }
                }
                ext in setOf("txt", "json", "html", "htm", "xhtml", "mht", "mhtml", "fb2") -> {
                    editing = false; deferred = true; convertedDoc = true
                    val title = currentName.substringBeforeLast('.')
                    openEpubAsync(uri, { raw ->
                        htmlCore.docToEpub(if (ext == "json") "txt" else ext, raw, title) ?: throw Exception(htmlCore.lastMessage() ?: "File tidak bisa diubah menjadi bacaan")
                    }) { loadProg(); addRecent(uri, currentName); restorePos(uri); onReady?.invoke() }
                }
                else -> { editing = false; info.text = "Format ini belum didukung. Yang bisa dibuka: EPUB, MOBI, AZW3, TXT, HTML, MHT, FB2, CBZ, PDF, dan gambar."; show(info); return }
            }
            if (!deferred) { addRecent(uri, currentName); restorePos(uri); offerDraft(uri) }
            if (!deferred) onReady?.invoke()
        } catch (e: Throwable) { info.text = Lang.t("Gagal membuka file: ${e.message}", "Couldn't open file: ${e.message}"); show(info) }
    }

    /** PDF dibuka di layar baca PDF terpisah (hanya baca) dan dicatat di riwayat. */
    private fun openPdf(uri: Uri, name: String, onReady: (() -> Unit)?) {
        currentUri = null; currentName = name
        addRecent(uri, name)
        startActivity(Intent(this, PdfActivity::class.java).putExtra("uri", uri.toString()).putExtra("name", name))
        val fromOutside = launchUri?.toString() == uri.toString()
        launchUri = null
        if (fromOutside) { finish(); @Suppress("DEPRECATION") overridePendingTransition(0, 0); return }
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left)
        onReady?.invoke()
    }

    private fun blank(): Drawable = ColorDrawable(Color.TRANSPARENT).apply { setBounds(0, 0, 1, 1) }

    private fun sampleFor(w: Int): Int {
        var k = 1; val t = maxW.coerceAtLeast(1)
        while (w / (k * 2) >= t) k *= 2
        return k
    }

    /** SVG (mis. logo.svg di EPUB Standard Ebooks) digambar ke bitmap lewat AndroidSVG; BitmapFactory tidak bisa membaca SVG. */
    private fun svgBitmap(b: ByteArray): Bitmap? {
        val head = String(b, 0, minOf(b.size, 600), Charsets.UTF_8)
        if (!head.contains("<svg", true)) return null
        return try {
            val svg = com.caverock.androidsvg.SVG.getFromInputStream(java.io.ByteArrayInputStream(b))
            var w = svg.documentWidth; var h = svg.documentHeight
            val vb = svg.documentViewBox
            if ((w <= 0f || h <= 0f) && vb != null) { w = vb.width(); h = vb.height() }
            if (w <= 0f || h <= 0f) { w = 300f; h = 300f }
            val k = (maxW.toFloat() * 0.6f / w).coerceAtMost(4f).coerceAtLeast(0.5f)
            val bw = (w * k).toInt().coerceIn(1, 2000); val bh = (h * k).toInt().coerceIn(1, 2000)
            svg.setDocumentWidth(bw.toFloat()); svg.setDocumentHeight(bh.toFloat())
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            svg.renderToCanvas(android.graphics.Canvas(bmp))
            bmp
        } catch (e: Throwable) { null }
    }

    private fun decodeBytes(b: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth <= 0) return svgBitmap(b)
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth) })
    }

    private fun decodeFile(p: String): Bitmap? {
        if (p.substringBefore('?').endsWith(".svg", true)) return try { svgBitmap(java.io.File(p).readBytes()) } catch (e: Throwable) { null }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(p, o)
        if (o.outWidth <= 0) return null
        return BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth) })
    }

    private val imageGetter = Html.ImageGetter { src ->
        if (src.startsWith("data:") && src.contains(",")) {
            try { decodeBytes(Base64.decode(src.substringAfter(','), Base64.DEFAULT))?.let { scaled(it) } ?: blank() } catch (e: Exception) { blank() }
        } else blank()
    }

    private fun chImage(f: java.io.File, src: String): Drawable {
        val bmp = try {
            if (src.startsWith("data:")) { if (src.contains(",")) decodeBytes(Base64.decode(src.substringAfter(','), Base64.DEFAULT)) else null }
            else decodeFile(java.io.File(f.parentFile, Uri.decode(src.substringBefore('#').substringBefore('?'))).path)
        } catch (e: Throwable) { null }
        return bmp?.let { scaled(it) } ?: blank()
    }

    // Bitmap diperkecil sungguhan ke ukuran tampil, supaya scroll/swipe ringan
    private fun scaled(bmp: Bitmap): Drawable {
        var w = if (bmp.width >= 200) maxW else (bmp.width * resources.displayMetrics.density).toInt().coerceAtMost(maxW)
        var h = bmp.height * w / bmp.width
        val maxH = (resources.displayMetrics.heightPixels * 0.8f).toInt()
        if (h > maxH) { w = w * maxH / h; h = maxH }
        val out = if (w > 0 && h > 0 && bmp.width > w * 1.15f) {
            try { Bitmap.createScaledBitmap(bmp, w, h, true) } catch (e: Throwable) { bmp }
        } else bmp
        if (out !== bmp) bmp.recycle()
        return BitmapDrawable(resources, out).apply { setBounds(0, 0, w, h) }
    }

    private fun isBlankCh(c: Char) = c == '\n' || c == '\r' || c == ' ' || c == '\t' || c == '\u00A0' || c == '\u200B'

    private fun styled(h: CharSequence): CharSequence {
        val sp = SpannableStringBuilder(h)
        // gambar blok: buang baris kosong di atasnya (tanpa jarak), sisakan satu pemisah kecil di bawahnya
        sp.getSpans(0, sp.length, ImageSpan::class.java)
            .filter { (it.drawable?.bounds?.width() ?: 0) >= dp(120) }
            .sortedByDescending { sp.getSpanStart(it) }
            .forEach { im ->
                val st = sp.getSpanStart(im); val en = sp.getSpanEnd(im)
                if (st < 0 || en < 0) return@forEach
                try {
                // di bawah gambar: sisakan paling banyak dua baris baru
                var k = en; var nl = 0
                while (k < sp.length && isBlankCh(sp[k])) { if (sp[k] == '\n') { nl++; if (nl > 2) break }; k++ }
                if (nl > 2) { var e2 = k; while (e2 < sp.length && isBlankCh(sp[e2])) e2++; sp.delete(k, e2) }
                // di atas gambar: buang baris kosong, sisakan satu baris baru (hanya menghapus, tidak menyisipkan)
                var a = st
                while (a > 0 && isBlankCh(sp[a - 1])) a--
                val firstNl = (a until st).firstOrNull { sp[it] == '\n' }
                if (a == 0) { if (st > 0) sp.delete(0, st) }
                else if (firstNl != null && st - (firstNl + 1) > 0) sp.delete(firstNl + 1, st)
                } catch (e: RuntimeException) { }
            }
        sp.getSpans(0, sp.length, ImageSpan::class.java).forEach { im ->
            val st = sp.getSpanStart(im); val en = sp.getSpanEnd(im)
            val ps = sp.lastIndexOf('\n', st - 1) + 1
            var pe = sp.indexOf('\n', en); pe = if (pe < 0) sp.length else pe + 1
            sp.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), ps, pe, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sp.getSpans(0, sp.length, RelativeSizeSpan::class.java).forEach { r ->
            if (r !is FsSpan && r !is GapSpan && r.sizeChange >= 1.1f) {
                val st = sp.getSpanStart(r); val en = sp.getSpanEnd(r); val fl = sp.getSpanFlags(r)
                sp.removeSpan(r); sp.setSpan(RelativeSizeSpan(r.sizeChange * 1.3f), st, en, fl)
            }
        }
        for (i in 1 until sp.length) {
            if (sp[i] == '\n' && sp[i - 1] == '\n') sp.setSpan(GapSpan(gapScale()), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private fun insertImage(uri: Uri) {
        if (!editing) setEditing(true)
        val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return
        val w = minOf(bmp.width, 1024)
        val small = Bitmap.createScaledBitmap(bmp, w, bmp.height * w / bmp.width, true)
        val png = (contentResolver.getType(uri) ?: "").endsWith("png")
        val out = ByteArrayOutputStream()
        small.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 80, out)
        val src = "data:image/${if (png) "png" else "jpeg"};base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        val sb = SpannableStringBuilder("\n\uFFFC\n")
        sb.setSpan(ImageSpan(scaled(small), src), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        editor.text.insert(editor.selectionStart.coerceAtLeast(0), sb)
    }

    // ---------- format, undo, cari ----------
    private fun isFormat(o: Any, k: String) = when (k) {
        "b" -> o is StyleSpan && (o.style and Typeface.BOLD) != 0
        "i" -> o is StyleSpan && (o.style and Typeface.ITALIC) != 0
        "u" -> o is UnderlineSpan
        else -> o is StrikethroughSpan
    }

    /** Span format [k] yang benar-benar mengenai rentang s..e (garis bawah sementara dari keyboard tidak dihitung). */
    private fun formatSpans(t: Spanned, s: Int, e: Int, k: String): List<Any> =
        t.getSpans(s, e, Any::class.java).filter {
            isFormat(it, k) && t.getSpanFlags(it) and Spanned.SPAN_COMPOSING == 0 && t.getSpanStart(it) < e && t.getSpanEnd(it) > s
        }

    /** Apakah semua huruf di s..e (spasi dan baris baru diabaikan) tertutup oleh [spans]. */
    private fun covered(t: Spanned, s: Int, e: Int, spans: List<Any>): Boolean {
        if (spans.isEmpty()) return false
        var pos = s
        for (sp in spans.sortedBy { t.getSpanStart(it) }) {
            val a = t.getSpanStart(sp)
            while (pos < minOf(a, e)) { if (!t[pos].isWhitespace()) return false; pos++ }
            pos = maxOf(pos, t.getSpanEnd(sp))
        }
        while (pos < e) { if (!t[pos].isWhitespace()) return false; pos++ }
        return true
    }

    private fun toggle(k: String) {
        val s = minOf(editor.selectionStart, editor.selectionEnd); val e = maxOf(editor.selectionStart, editor.selectionEnd)
        if (s < 0 || s >= e) { toast("Pilih teks dulu"); return }
        val t = editor.text
        val ex = formatSpans(t, s, e, k)
        val on = covered(t, s, e, ex)   // sama dengan tanda di tombol
        // lepas format hanya pada bagian terpilih; bagian di luar pilihan tetap
        for (sp in ex) {
            val a = t.getSpanStart(sp); val b = t.getSpanEnd(sp); val f = t.getSpanFlags(sp)
            t.removeSpan(sp)
            fun copy(): Any = when (sp) { is StyleSpan -> StyleSpan(sp.style); is UnderlineSpan -> UnderlineSpan(); else -> StrikethroughSpan() }
            if (a < s) t.setSpan(copy(), a, s, f)
            if (b > e) t.setSpan(copy(), e, b, f)
            // tebal+miring dalam satu span: yang tidak dilepas dipertahankan
            if (sp is StyleSpan && sp.style == Typeface.BOLD_ITALIC)
                t.setSpan(StyleSpan(if (k == "b") Typeface.ITALIC else Typeface.BOLD), maxOf(a, s), minOf(b, e), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (!on) {
            val sp: Any = when (k) {
                "b" -> StyleSpan(Typeface.BOLD); "i" -> StyleSpan(Typeface.ITALIC)
                "u" -> UnderlineSpan(); else -> StrikethroughSpan()
            }
            t.setSpan(sp, s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        dirty = true; setTitle2(); snap()
    }

    // ---------- tanda tombol format yang sedang aktif ----------
    private val fmtMarks = ArrayList<Pair<String, View>>()
    private var fmtTouched = false   // kursor yang ditaruh aplikasi sendiri tidak menyalakan tombol apa pun
    private val fmtRefresh = Runnable { refreshFmtState() }

    private fun queueFmtState() { handler.removeCallbacks(fmtRefresh); handler.post(fmtRefresh) }

    private fun refreshFmtState() {
        if (!::editor.isInitialized || fmtMarks.isEmpty()) return
        val t = editor.text
        val x = editor.selectionStart; val y = editor.selectionEnd
        val s = minOf(x, y); val e = maxOf(x, y)
        // tanpa pilihan: lihat huruf sebelum kursor (atau sesudahnya bila di awal paragraf)
        var lo = s; var hi = e
        if (s >= 0 && s == e) {
            lo = if (s > 0 && t[s - 1] != '\n') s - 1 else s
            hi = minOf(lo + 1, t.length)
        }
        val shown = fmtTouched || s != e
        val ok = shown && s >= 0 && hi > lo
        // perataan paragraf tempat awal pilihan
        var align = ""
        if (shown && s >= 0 && t.isNotEmpty()) {
            val ps = if (s == 0) 0 else t.lastIndexOf('\n', s - 1) + 1
            val nl = t.indexOf('\n', ps)
            val pe = if (nl < 0) t.length else nl + 1
            if (pe > ps) {
                fun <T : Any> inPara(c: Class<T>) = t.getSpans(ps, pe, c).filter { t.getSpanStart(it) < pe && t.getSpanEnd(it) > ps }
                val al = inPara(AlignmentSpan::class.java).lastOrNull()?.alignment
                align = when {
                    inPara(JustifySpan::class.java).isNotEmpty() -> "justify"
                    al == Layout.Alignment.ALIGN_CENTER -> "center"
                    al == Layout.Alignment.ALIGN_OPPOSITE -> "right"
                    else -> "left"
                }
            }
        }
        for ((key, v) in fmtMarks) {
            val active = when (key) {
                "b", "i", "u", "s" -> ok && covered(t, lo, hi, formatSpans(t, lo, hi, key))
                "hl" -> ok && covered(t, lo, hi, t.getSpans(lo, hi, HlSpan::class.java).toList())
                "link" -> ok && covered(t, lo, hi, t.getSpans(lo, hi, URLSpan::class.java).toList())
                else -> key == align
            }
            v.isSelected = active
            if (active) Ed.chip(v, sch, true) else if (v is TextView) Ed.text(v, sch) else Ed.icon(v, sch)
        }
    }

    // ---------- ukuran huruf teks terpilih (dalam px, bebas diketik) ----------
    // Ukuran disimpan sebagai rasio terhadap ukuran dasar editor (sama seperti dulu), jadi tetap terbaca di EPUB.
    private fun spUnit(): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
    private fun basePx(): Float = (editor.textSize / spUnit()).coerceAtLeast(1f)

    /** Rasio ukuran pada teks terpilih (huruf pertama) / posisi kursor. */
    private fun ratioAt(s: Int, e: Int): Float {
        val t = editor.text
        val lo = s.coerceIn(0, t.length); val hi = (if (e > s) s + 1 else s).coerceIn(lo, t.length)
        var r = 1f
        for (sp in t.getSpans(lo, hi, RelativeSizeSpan::class.java)) {
            if (isGapSpan(sp)) continue
            val a = t.getSpanStart(sp); val b = t.getSpanEnd(sp)
            if (b > a && a <= lo && b >= hi) r *= sp.sizeChange
        }
        return r
    }

    private fun refreshSizeChip() {
        if (!::sizeChip.isInitialized || !::editor.isInitialized) return
        val s = editor.selectionStart; val e = editor.selectionEnd
        sizeChip.text = if (s < 0) "— px" else Math.round(basePx() * ratioAt(s, e)).toString() + " px"
    }

    private fun setPxRange(s: Int, e: Int, px: Float) {
        val t = editor.text
        if (s < 0 || e <= s || e > t.length) { toast("Pilih teks dulu"); return }
        val ratio = (px / basePx()).coerceIn(0.2f, 8f)
        // buang ukuran lama pada rentang ini (bagian di luar pilihan dipertahankan), lalu pasang ukuran baru
        for (sp in t.getSpans(s, e, RelativeSizeSpan::class.java)) {
            if (isGapSpan(sp)) continue
            val a = t.getSpanStart(sp); val b = t.getSpanEnd(sp); val f = t.getSpanFlags(sp)
            t.removeSpan(sp)
            fun copy() = if (sp is FsSpan) FsSpan(sp.sizeChange) else RelativeSizeSpan(sp.sizeChange)
            if (a < s) t.setSpan(copy(), a, s, f)
            if (b > e) t.setSpan(copy(), e, b, f)
        }
        if (abs(ratio - 1f) > 0.01f) t.setSpan(FsSpan(ratio), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        dirty = true; setTitle2(); snap(); refreshSizeChip()
    }

    private fun stepSel(d: Int) {
        val s = editor.selectionStart; val e = editor.selectionEnd
        if (s < 0 || s >= e) { toast("Pilih teks dulu"); return }
        val cur = Math.round(basePx() * ratioAt(s, e))
        setPxRange(s, e, (cur + d).coerceIn(PX_MIN, PX_MAX).toFloat())
    }

    private fun sizeDialog() {
        val s = editor.selectionStart; val e = editor.selectionEnd
        if (s < 0 || s >= e) { toast("Pilih teks dulu"); return }
        dlg?.dismiss()
        val base = Math.round(basePx())
        val cur = Math.round(basePx() * ratioAt(s, e))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), dp(8)) }
        fun label(t: String) = TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); setPadding(0, dp(14), 0, dp(6)) }
        val et = EditText(this).apply {
            setText(cur.toString()); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(); gravity = Gravity.CENTER
            Themed.field(this, pal(), 4, false); M3.Type.apply(this, M3.Type.R.TitleLarge, cFg); setPadding(dp(10), dp(12), dp(10), dp(12))
            filters = arrayOf(InputFilter.LengthFilter(3)); selectAll()
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.4f).apply { setMargins(dp(3), 0, dp(3), 0) }
        }
        fun bump(d: Int) {
            val v = ((et.text.toString().trim().toIntOrNull() ?: cur) + d).coerceIn(PX_MIN, PX_MAX)
            et.setText(v.toString()); et.setSelection(et.text.length)
        }
        box.addView(label("Ukuran huruf (px)"))
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(abtn("−", false) { bump(-1) }); addView(et); addView(abtn("+", false) { bump(1) })
        })
        box.addView(label("Pilih cepat"))
        val presets = listOf(0.7f, 0.85f, 1f, 1.2f, 1.5f, 2f, 2.5f, 3f).map { Math.round(base * it) }.distinct()
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(this@MainActivity).apply {
                presets.forEach { v ->
                    addView(TextView(this@MainActivity).apply {
                        text = v.toString(); M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); gravity = Gravity.CENTER
                        setPadding(dp(14), dp(8), dp(14), dp(8))
                        Ed.chip(this, sch)
                        setOnClickListener { et.setText(v.toString()); et.setSelection(et.text.length) }
                        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), 0) }
                    })
                }
            })
        })
        box.addView(TextView(this).apply { text = Lang.t("Ukuran dasar teks: $base px · isi angka $PX_MIN–$PX_MAX", "Base text size: $base px · enter $PX_MIN–$PX_MAX"); M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(12), 0, 0) })
        val d = FBuilder(this) { pal() }.setTitle("Ukuran huruf teks terpilih").setView(box)
            .setPositiveButton("Terapkan", null).setNeutralButton("Normal") { _, _ -> setPxRange(s, e, base.toFloat()) }
            .setNegativeButton("Batal", null).create()
        dlg = d
        d.show(); Lang.watchDialog(d)
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val v = et.text.toString().trim().toIntOrNull()
            if (v == null || v < PX_MIN || v > PX_MAX) toast(Lang.t("Isi angka $PX_MIN sampai $PX_MAX", "Enter a number from $PX_MIN to $PX_MAX"))
            else { setPxRange(s, e, v.toFloat()); d.dismiss() }
        }
        et.requestFocus()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun snap() {
        if (restoring || editor.length() > 300_000) return
        while (hist.size > hi + 1) hist.removeAt(hist.size - 1)
        hist.add(SpannableString(editor.text))
        if (hist.size > 40) hist.removeAt(0)
        hi = hist.size - 1
    }
    private fun undo() { handler.removeCallbacks(tick); snap(); if (hi > 0) { hi--; restore() } else toast("Tidak ada lagi") }
    private fun redo() { if (hi < hist.size - 1) { hi++; restore() } }
    private fun restore() {
        restoring = true; editor.setText(hist[hi]); editor.setSelection(editor.length()); restoring = false
        dirty = true; setTitle2(); updateStatus()
    }

    private fun updateStatus() {
        if (epub && !editing && ::textScroll.isInitialized) {
            val pl = progressLine()
            if (pl != null) { if (status.text.toString() != pl) status.text = pl; return }
        }
        // hanya teks yang terlihat: karakter nol-lebar, baris kosong, dan ganti baris tidak ikut dihitung
        val raw = editor.text
        if (raw.length >= 500_000) { status.text = Lang.t("${raw.length} karakter", "${raw.length} characters"); return }
        val lines = raw.toString().replace("\u200B", "").replace("\uFEFF", "").split('\n').filter { it.isNotBlank() }
        val n = lines.sumOf { it.length }
        val w = lines.sumOf { l -> l.split(Regex("[\\s\u00A0]+")).count { it.isNotEmpty() } }
        val b = lines.size
        status.text = Lang.t("$n karakter • $w kata • $b baris", "$n ${if (n == 1) "character" else "characters"} • $w ${if (w == 1) "word" else "words"} • $b ${if (b == 1) "line" else "lines"}")
    }

    private fun expandHits(p: java.util.regex.Pattern, s: CharSequence, rep: String): List<Triple<Int, Int, String>> {
        val m = p.matcher(s)
        val out = ArrayList<Triple<Int, Int, String>>()
        val sb = StringBuffer()
        var prevEnd = 0
        while (m.find()) {
            sb.setLength(0)
            m.appendReplacement(sb, rep)
            out.add(Triple(m.start(), m.end(), sb.substring(m.start() - prevEnd)))
            prevEnd = m.end()
        }
        return out
    }

    private fun sampleText(smp: List<String>): String = if (smp.isEmpty()) "" else "\n\nContoh:\n" + smp.joinToString("\n")

    // riwayat pencarian ("fh", maks 15) dan pola tersimpan ("fs", maks 30): satu baris = cari, ganti, bendera (r = regex, i = abaikan besar/kecil, a = semua bab)
    private val SEP = "\u001F"
    private fun findList(key: String): List<List<String>> =
        getSharedPreferences("r", 0).getString(key, "")!!.split("\n").filter { it.isNotBlank() }
            .map { l -> l.split(SEP).let { it + List(maxOf(0, 3 - it.size)) { "" } } }

    private fun findStore(key: String, list: List<List<String>>) =
        getSharedPreferences("r", 0).edit().putString(key, list.joinToString("\n") { it.joinToString(SEP) }).apply()

    private fun findPut(key: String, q: String, r: String, flags: String, max: Int) {
        val e = listOf(q.replace("\n", " ").replace(SEP, " "), r.replace("\n", " ").replace(SEP, " "), flags)
        findStore(key, (listOf(e) + findList(key).filter { it != e }).take(max))
    }

    /** Daftar riwayat / pola tersimpan: ketuk untuk memakai, tahan lama untuk menghapus satu. */
    private fun findPickDialog(title: String, key: String, onPick: (List<String>) -> Unit) {
        val items = findList(key)
        if (items.isEmpty()) { toast(if (key == "fs") "Belum ada pola tersimpan" else "Riwayat masih kosong"); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        var d: AlertDialog? = null
        items.forEach { e ->
            val sub = (if (e[1].isNotEmpty()) "→ " + e[1] else "") + (if ('r' in e[2]) (if (e[1].isNotEmpty()) "  ·  " else "") + "regex" else "")
            box.addView(menuRow(null, e[0].ifEmpty { "(kosong)" }, sub.ifEmpty { null }, false, false) { d?.dismiss(); onPick(e) }.apply {
                setOnLongClickListener {
                    findStore(key, findList(key).filter { x -> x != e }); box.removeView(this); toast("Dihapus"); true
                }
            })
        }
        d = FBuilder(this) { pal() }.setTitle(title)
            .setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setNeutralButton("Kosongkan") { _, _ -> findStore(key, emptyList()); toast("Dikosongkan") }
            .setNegativeButton("Tutup", null).create().also { it.show() }
    }

    private fun findDialog() {
        val fp = getSharedPreferences("r", 0)
        val q = EditText(this).field().apply { hint = "Cari" }; val r = EditText(this).field().apply { hint = "Ganti dengan" }
        val rx = CheckBox(this).themed(false).apply { text = "Regex (penggantian boleh memakai \$1, \$2, …)"; isChecked = fp.getBoolean("frx", false) }
        val ic = CheckBox(this).themed(false).apply { text = "Abaikan huruf besar/kecil"; isChecked = fp.getBoolean("fic", true) }
        val all = CheckBox(this).themed(false).apply { text = "Semua bab di EPUB ini"; visibility = if (epub) View.VISIBLE else View.GONE; isChecked = epub && fp.getBoolean("fall", false) }
        fun flags() = (if (rx.isChecked) "r" else "") + (if (ic.isChecked) "i" else "") + (if (all.isChecked && epub) "a" else "")
        fun textBtn(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); setPadding(dp(10), dp(10), dp(10), dp(10)); Ed.text(this, sch)
            setOnClickListener { f() }
        }
        fun fill(e: List<String>) { q.setText(e[0]); r.setText(e[1]); rx.isChecked = 'r' in e[2]; ic.isChecked = 'i' in e[2]; if (epub) all.isChecked = 'a' in e[2] }
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0)
            addView(textBtn("Riwayat") { findPickDialog("Riwayat pencarian", "fh") { fill(it) } })
            addView(textBtn("Pola") { findPickDialog("Pola tersimpan", "fs") { fill(it) } })
            addView(textBtn("Simpan pola") {
                if (q.text.isEmpty()) toast("Isi kolom Cari dulu") else { findPut("fs", q.text.toString(), r.text.toString(), flags(), 30); toast("Pola disimpan") }
            })
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(q); addView(r); addView(rx); addView(ic); addView(all); addView(tools) }
        val d = FBuilder(this) { pal() }.setTitle("Cari & ganti").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Cari", null).setNeutralButton("Ganti semua", null).setNegativeButton("Tutup", null).create()
        d.show(); Lang.watchDialog(d)
        d.setOnDismissListener { fp.edit().putBoolean("frx", rx.isChecked).putBoolean("fic", ic.isChecked).putBoolean("fall", all.isChecked && epub).apply() }
        fun compile(): java.util.regex.Pattern? {
            val k = q.text.toString()
            if (k.isEmpty()) return null
            return try {
                val flags = (if (ic.isChecked) java.util.regex.Pattern.CASE_INSENSITIVE or java.util.regex.Pattern.UNICODE_CASE else 0) or
                    (if (rx.isChecked) java.util.regex.Pattern.MULTILINE else 0)
                val p = java.util.regex.Pattern.compile(if (rx.isChecked) k else java.util.regex.Pattern.quote(k), flags)
                if (p.matcher("").find()) { toast("Pola ini bisa cocok dengan teks kosong; ubah polanya"); null } else p
            } catch (e: java.util.regex.PatternSyntaxException) { toast("Regex tidak valid: " + (e.description ?: "")); null }
        }
        fun replacement(): String = if (rx.isChecked) r.text.toString() else java.util.regex.Matcher.quoteReplacement(r.text.toString())
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val p = compile() ?: return@setOnClickListener
            findPut("fh", q.text.toString(), r.text.toString(), flags(), 15)
            if (epub && all.isChecked && !rx.isChecked && ic.isChecked) {
                d.dismiss(); runBookSearch(q.text.toString().trim()); return@setOnClickListener   // daftar hasil per bab, ketuk untuk loncat
            }
            if (epub && all.isChecked) {
                val (n, m) = try { replaceInChapters(p, "", true, null) } catch (e: Exception) { toast("Gagal: " + (e.message ?: "")); return@setOnClickListener }
                toast(if (n == 0) "Tidak ditemukan" else Lang.t("$n kecocokan di $m bab", "$n matches in $m chapters"))
                return@setOnClickListener
            }
            val s = editor.text.toString()
            val cm = p.matcher(s); var cnt = 0
            while (cm.find()) cnt++
            if (cnt == 0) { toast("Tidak ditemukan"); return@setOnClickListener }
            val mm = p.matcher(s)
            val from = editor.selectionEnd.coerceAtLeast(0)
            var found = from <= s.length && mm.find(from)
            if (!found) found = mm.find(0)
            if (found) { editor.requestFocus(); editor.setSelection(mm.start(), mm.end()) }
            toast(Lang.t("$cnt kecocokan di dokumen ini", "$cnt matches in this document"))
        }
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val p = compile() ?: return@setOnClickListener
            findPut("fh", q.text.toString(), r.text.toString(), flags(), 15)
            val rep = replacement()
            val shown = r.text.toString()
            if (epub && all.isChecked) {
                val smp = ArrayList<String>()
                val (n, m) = try { replaceInChapters(p, rep, true, smp) } catch (e: Exception) { toast("Penggantian tidak valid: " + (e.message ?: "")); return@setOnClickListener }
                if (n == 0) { toast("Tidak ditemukan"); return@setOnClickListener }
                FBuilder(this) { pal() }.setTitle("Ganti di semua bab?")
                    .setMessage(Lang.t("$n kecocokan di $m bab akan diganti dengan \"$shown\".", "$n matches in $m chapters will be replaced with \"$shown\".") + sampleText(smp) + "\n\nPerubahan baru tersimpan ke file saat kamu menekan simpan.")
                    .setPositiveButton("Ganti") { _, _ ->
                        try { val (n2, m2) = replaceInChapters(p, rep, false, null); changeSummary("Hasil ganti", Lang.t("$n2 diganti di $m2 bab.", "$n2 replaced in $m2 chapters.")) }
                        catch (e: Exception) { toast("Gagal: " + (e.message ?: "")) }
                    }.setNegativeButton("Batal", null).show()
                return@setOnClickListener
            }
            if (!editing) { toast("Aktifkan mode edit dulu"); return@setOnClickListener }
            val hits = try { expandHits(p, editor.text.toString(), rep) } catch (e: Exception) { toast("Penggantian tidak valid: " + (e.message ?: "")); return@setOnClickListener }
            if (hits.isEmpty()) { toast("Tidak ditemukan"); return@setOnClickListener }
            val smp = hits.take(5).map { "«" + editor.text.substring(it.first, it.second).take(40) + "» → «" + it.third.take(40) + "»" }
            FBuilder(this) { pal() }.setTitle("Ganti semua?")
                .setMessage(Lang.t("${hits.size} kecocokan di dokumen ini akan diganti dengan \"$shown\".", "${hits.size} matches in this document will be replaced with \"$shown\".") + sampleText(smp))
                .setPositiveButton("Ganti") { _, _ ->
                    val t = editor.text
                    for (h in hits.asReversed()) t.replace(h.first, h.second, h.third)
                    toast("${hits.size} diganti")
                }.setNegativeButton("Batal", null).show()
        }
    }

    // ---------- rata teks, sorotan, penanda, cari seluruh buku, rapikan, statistik ----------
    private class JustifySpan
    private var undoPair: Pair<Uri, Uri>? = null
    private var pendingFind: Pair<String, Int>? = null

    // rata kiri-kanan: Android hanya punya mode ini untuk seluruh tampilan, jadi aktif bila ada paragraf yang ditandai
    private fun applyJustifyView() {
        if (android.os.Build.VERSION.SDK_INT < 26) return
        val has = editor.length() > 0 && editor.text.getSpans(0, editor.length(), JustifySpan::class.java).isNotEmpty()
        // 0 Kiri = selalu rata kiri, 1 Kiri-kanan = selalu rata kiri-kanan, 2 Ikut buku = rata kiri-kanan hanya bila bukunya menentukan begitu
        val mode = if (has) Layout.JUSTIFICATION_MODE_INTER_WORD else Layout.JUSTIFICATION_MODE_NONE   // rata teks selalu mengikuti buku
        // rata kiri-kanan lebih rapi dengan pemecah baris kualitas tinggi tanpa pemenggalan kata
        editor.breakStrategy = if (mode == Layout.JUSTIFICATION_MODE_INTER_WORD) Layout.BREAK_STRATEGY_HIGH_QUALITY else Layout.BREAK_STRATEGY_SIMPLE
        editor.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        editor.justificationMode = mode
    }

    /** Rata kiri / tengah / kanan / kiri-kanan untuk paragraf yang dipilih; bila ada gambar terpilih, paragraf gambar itu. */
    private fun alignSel(kind: String) {
        if (textScroll.visibility != View.VISIBLE) { toast("Tidak tersedia untuk file ini"); return }
        val t = editor.text
        var a = editor.selectionStart
        var b = editor.selectionEnd
        val im = selImage
        if (im != null) { a = t.getSpanStart(im); b = t.getSpanEnd(im) }
        if (a < 0) { toast("Letakkan kursor di paragraf atau pilih gambar dulu"); return }
        if (b < a) { val x = a; a = b; b = x }
        val last = if (b > a) b - 1 else b
        val ps = if (a <= 0) 0 else t.lastIndexOf('\n', a - 1) + 1
        val nl = t.indexOf('\n', maxOf(last, ps))
        val pe = if (nl < 0) t.length else nl + 1
        if (pe <= ps) { toast("Tidak ada teks di sini"); return }
        for (sp in t.getSpans(ps, pe, AlignmentSpan::class.java)) {
            val s0 = t.getSpanStart(sp); val e0 = t.getSpanEnd(sp)
            val al = sp.alignment
            t.removeSpan(sp)
            if (s0 < ps) t.setSpan(AlignmentSpan.Standard(al), s0, ps, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (e0 > pe) t.setSpan(AlignmentSpan.Standard(al), pe, e0, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (sp in t.getSpans(ps, pe, JustifySpan::class.java)) {
            val s0 = t.getSpanStart(sp); val e0 = t.getSpanEnd(sp)
            t.removeSpan(sp)
            if (s0 < ps) t.setSpan(JustifySpan(), s0, ps, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (e0 > pe) t.setSpan(JustifySpan(), pe, e0, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val al = when (kind) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        t.setSpan(AlignmentSpan.Standard(al), ps, pe, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (kind == "justify") t.setSpan(JustifySpan(), ps, pe, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        dirty = true; setTitle2(); snap(); applyJustifyView(); editor.requestLayout()
        toast(when (kind) { "center" -> "Rata tengah"; "right" -> "Rata kanan"; "justify" -> "Rata kiri-kanan"; else -> "Rata kiri" })
    }

    // HTML untuk disimpan: sorotan dibuang, paragraf rata kiri-kanan ditulis sebagai text-align:justify
    private fun toHtmlAligned(src: Spanned): String {
        val sb = SpannableStringBuilder(src)
        for (h in sb.getSpans(0, sb.length, HlSpan::class.java)) sb.removeSpan(h)
        val js = sb.getSpans(0, sb.length, JustifySpan::class.java)
        val starts = js.map { sb.getSpanStart(it) }.filter { it >= 0 }.distinct().sortedDescending()
        for (j in js) sb.removeSpan(j)
        for (p in starts) sb.insert(p, "\uE000J\uE001")
        var out = toHtmlSized(sb)
        if (starts.isNotEmpty()) out = edHtml(2, out)
        return out
    }

    // saat membuka bab: text-align right/left dikenali Android sebagai end/start; justify diberi penanda
    private fun markAlign(h: String): String = edHtml(0, h)

    /** Olah teks HTML editor di Rust (edhtml.rs). Bila gagal, teks dikembalikan utuh: isi bab tidak pernah hilang. */
    private fun edHtml(op: Int, h: String): String =
        (if (EpubCore.available) try { htmlCore.editorHtml(op, h) } catch (e: Throwable) { null } else null) ?: h

    private fun applyJustifyMarks(sp: SpannableStringBuilder) {
        val mk = "\uE000J\uE001"
        var mi = sp.indexOf(mk)
        while (mi >= 0) {
            sp.delete(mi, mi + mk.length)
            val nl = sp.indexOf('\n', mi)
            val pe = if (nl < 0) sp.length else nl + 1
            if (pe > mi) sp.setSpan(JustifySpan(), mi, pe, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            mi = sp.indexOf(mk, mi)
        }
    }

    // ---------- sorotan teks ----------
    private class HlSpan(var note: String = "") : BackgroundColorSpan(0x66FFD54F.toInt())
    private class HlRow(val ch: Int, val s: Int, val e: Int, val text: String, val note: String)
    private val HL_SEP = "\u241F"   // pemisah teks sorotan dan catatannya di penyimpanan
    private val HL_NL = "\u2424"    // pengganti baris baru di dalam catatan

    private fun hlChKey(ch: Int): String = "hl_" + keyOf(currentUri) + "_" + ch

    private fun hlParse(ch: Int, raw: String?): List<HlRow> {
        if (raw == null) return emptyList()
        if (EpubCore.available) try {   // utama: modul Rust (marks::hl_parse)
            rustCore.marksParse(0, raw)?.let { js ->
                val a = org.json.JSONArray(js)
                return (0 until a.length()).map { val o = a.getJSONObject(it); HlRow(ch, o.getInt("s"), o.getInt("e"), o.getString("text"), o.getString("note")) }
            }
        } catch (e: Throwable) { }
        val out = ArrayList<HlRow>()
        for (ln in raw.split("\n")) {
            val p = ln.split(":", limit = 3)
            if (p.size < 3) continue
            val s = p[0].toIntOrNull() ?: continue
            val e = p[1].toIntOrNull() ?: continue
            val i = p[2].indexOf(HL_SEP)
            val text = if (i < 0) p[2] else p[2].substring(0, i)
            val note = if (i < 0) "" else p[2].substring(i + 1).replace(HL_NL, "\n")
            out.add(HlRow(ch, s, e, text, note))
        }
        return out
    }

    private fun hlLoad(ch: Int): List<HlRow> = hlParse(ch, getSharedPreferences("hl", 0).getString(hlChKey(ch), null))

    private fun hlLine(r: HlRow): String =
        "${r.s}:${r.e}:" + r.text.replace('\n', ' ') +
            (if (r.note.isNotBlank()) HL_SEP + r.note.trim().replace("\r", "").replace("\n", HL_NL) else "")

    /** Teks simpanan semua sorotan satu bab: dari modul Rust (marks::hl_encode); hlLine hanya cadangan. */
    private fun hlEncode(rows: List<HlRow>): String {
        if (EpubCore.available) try {
            val a = org.json.JSONArray()
            for (r in rows) a.put(org.json.JSONObject().put("s", r.s).put("e", r.e).put("text", r.text).put("note", r.note))
            rustCore.marksEncode(0, a.toString())?.let { return it }
        } catch (e: Throwable) { }
        return rows.joinToString("\n") { hlLine(it) }
    }

    private fun hlStore(ch: Int, rows: List<HlRow>) {
        val ed = getSharedPreferences("hl", 0).edit()
        if (rows.isEmpty()) ed.remove(hlChKey(ch)) else ed.putString(hlChKey(ch), hlEncode(rows))
        ed.apply()
    }

    private fun hlAll(): List<HlRow> {
        val cur = currentUri ?: return emptyList()
        val prefix = "hl_" + keyOf(cur) + "_"
        val out = ArrayList<HlRow>()
        for ((k, v) in getSharedPreferences("hl", 0).all) {
            if (!k.startsWith(prefix) || v !is String) continue
            val ch = k.removePrefix(prefix).toIntOrNull() ?: continue
            out.addAll(hlParse(ch, v))
        }
        out.sortWith(compareBy<HlRow>({ it.ch }, { it.s }))
        return out
    }

    private fun saveHl() {
        val t = editor.text
        val ch = if (epub) chIdx else 0
        val rows = t.getSpans(0, t.length, HlSpan::class.java).mapNotNull { h ->
            val s = t.getSpanStart(h); val e = t.getSpanEnd(h)
            if (s < 0 || e <= s) null else HlRow(ch, s, e, t.subSequence(s, minOf(e, s + 1000)).toString(), h.note)
        }.sortedBy { it.s }
        hlStore(ch, rows)
    }

    private fun applyHl() {
        if (currentUri == null) return
        val rows = hlLoad(if (epub) chIdx else 0)
        if (rows.isEmpty()) return
        val t = editor.text
        val flat = t.toString().replace('\n', ' ')
        for (r in rows) {
            var s = r.s
            val len = r.e - r.s
            val snip = r.text
            if (len <= 0 || snip.isEmpty()) continue
            if (s < 0 || s + snip.length > flat.length || flat.substring(s, s + snip.length) != snip) {
                val f = flat.indexOf(snip)
                if (f < 0) continue
                s = f
            }
            t.setSpan(HlSpan(r.note), s, minOf(s + len, t.length), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    // ---------- jadikan teks sebagai tautan ----------
    /** Alamat tanpa skema yang tampak seperti domain diberi https://; skema lain (mailto:, tel:) dan tujuan relatif antar-bab dibiarkan. */
    private fun fixLinkUrl(raw: String): String {
        val u = raw.trim()
        if (u.isEmpty() || u == "https://" || u == "http://") return ""
        if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(u) || u.startsWith("#")) return u
        val looksDomain = !u.contains(' ') && u.contains('.') && !Regex("(?i)\\.(x?html?|xml)(#.*)?$").containsMatchIn(u)
        return if (looksDomain) "https://$u" else u
    }

    /** Teks terpilih -> tautan (kursor di dalam tautan: ubah alamat atau hapus). Tersimpan sebagai <a href> di EPUB/HTML. */
    private fun linkSel() {
        if (textScroll.visibility != View.VISIBLE) { toast("Tidak tersedia untuk file ini"); return }
        val t = editor.text
        val s = minOf(editor.selectionStart, editor.selectionEnd); val e = maxOf(editor.selectionStart, editor.selectionEnd)
        if (s < 0) { toast("Pilih teks dulu"); return }
        val existing = t.getSpans(s, if (e > s) e else minOf(s + 1, t.length), URLSpan::class.java)
        if (e <= s && existing.isEmpty()) { toast("Pilih teks yang mau dijadikan tautan"); return }
        val a = if (e > s) s else t.getSpanStart(existing[0])
        val b = if (e > s) e else t.getSpanEnd(existing[0])
        if (b <= a) return
        val et = EditText(this).field().apply {
            hint = "https://… atau nama file bab"; setSingleLine(); inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(existing.firstOrNull()?.url ?: "https://"); setSelection(text.length)
        }
        val sel = t.subSequence(a, b).toString().replace('\n', ' ').trim()
        val bd = FBuilder(this) { pal() }
        bd.setTitle(if (existing.isEmpty()) "Jadikan tautan" else "Ubah tautan")
        bd.setMessage(if (sel.length > 60) sel.take(60) + "…" else sel)
        bd.setView(padded(et))
        bd.setPositiveButton("Simpan") { _, _ ->
            val u = fixLinkUrl(et.text.toString())
            if (u.isEmpty()) { toast("Alamat tautan kosong"); return@setPositiveButton }
            existing.forEach { t.removeSpan(it) }
            t.setSpan(URLSpan(u), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            dirty = true; setTitle2(); snap(); toast("Tautan dipasang")
        }
        if (existing.isNotEmpty()) bd.setNeutralButton("Hapus tautan") { _, _ ->
            existing.forEach { t.removeSpan(it) }
            dirty = true; setTitle2(); snap(); toast("Tautan dihapus")
        }
        bd.setNegativeButton("Batal", null)
        bd.show(); Lang.watchDialog(bd)
    }

    private fun highlightSel() {
        if (textScroll.visibility != View.VISIBLE) { toast("Tidak tersedia untuk file ini"); return }
        val s = editor.selectionStart; val e = editor.selectionEnd
        if (s < 0 || e <= s) { toast("Pilih teks dulu"); return }
        val t = editor.text
        val ex = t.getSpans(s, e, HlSpan::class.java)
        if (ex.isNotEmpty()) { ex.forEach { t.removeSpan(it) }; saveHl(); queueFmtState(); toast("Sorotan dihapus"); return }
        t.setSpan(HlSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        saveHl(); queueFmtState(); toast("Teks disorot")
    }

    /** Sorot teks terpilih (bila belum) lalu tulis/ubah catatannya. */
    private fun noteSel() {
        if (textScroll.visibility != View.VISIBLE) { toast("Tidak tersedia untuk file ini"); return }
        val s = editor.selectionStart; val e = editor.selectionEnd
        if (s < 0 || e <= s) { toast("Pilih teks dulu"); return }
        val t = editor.text
        val ex = t.getSpans(s, e, HlSpan::class.java)
        val sp: HlSpan
        if (ex.isNotEmpty()) sp = ex[0] else { sp = HlSpan(); t.setSpan(sp, s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); saveHl() }
        noteDialog(sp.note) { n -> sp.note = n; saveHl(); toast(if (n.isBlank()) "Catatan dihapus" else "Catatan disimpan") }
    }

    private fun noteDialog(initial: String, go: (String) -> Unit) {
        val et = EditText(this).field().apply {
            setText(initial); hint = "Tulis catatan…"; minLines = 3; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        val b = FBuilder(this) { pal() }.setTitle("Catatan sorotan").setView(box)
            .setPositiveButton("Simpan") { _, _ -> go(et.text.toString().trim()) }
            .setNegativeButton("Batal", null)
        if (initial.isNotBlank()) b.setNeutralButton("Hapus catatan") { _, _ -> go("") }
        b.show()
    }

    /** Ubah satu sorotan di penyimpanan (bab mana pun); [f] mengembalikan null untuk menghapusnya. */
    private fun hlUpdate(r: HlRow, f: (HlRow) -> HlRow?) {
        val rows = hlLoad(r.ch).toMutableList()
        val i = rows.indexOfFirst { it.s == r.s && it.e == r.e && it.text == r.text }
        if (i < 0) return
        val n = f(rows[i])
        if (n == null) rows.removeAt(i) else rows[i] = n
        hlStore(r.ch, rows)
        if (r.ch == (if (epub) chIdx else 0)) {
            val t = editor.text
            for (h in t.getSpans(0, t.length, HlSpan::class.java)) t.removeSpan(h)
            applyHl()
        }
    }

    private fun hlItemMenu(r: HlRow) {
        FBuilder(this) { pal() }.setTitle(r.text.take(60))
            .setItems(arrayOf(if (r.note.isBlank()) Lang.t("Tambah catatan…", "Add note…") else Lang.t("Ubah catatan…", "Edit note…"), "Hapus sorotan")) { _, w ->
                if (w == 0) noteDialog(r.note) { n ->
                    hlUpdate(r) { x -> HlRow(x.ch, x.s, x.e, x.text, n) }
                    highlightsDialog()
                } else { hlUpdate(r) { null }; highlightsDialog() }
            }.setNegativeButton("Batal", null).show()
    }


    private fun bookTitleText(): String {
        if (epub) {
            val o = epubOpf()
            if (o != null) {
                val t = metaCore(try { o.readText() } catch (e: Exception) { "" }).first
                if (!t.isNullOrBlank()) return t
            }
        }
        return currentName.substringBeforeLast('.')
    }

    private fun highlightsDialog() {
        val cur = currentUri
        if (cur == null || homeScroll.visibility == View.VISIBLE) { toast("Buka file dulu"); return }
        val prefix = "hl_" + keyOf(cur) + "_"
        val rows = hlAll()
        if (rows.isEmpty()) { toast("Belum ada sorotan. Pilih teks lalu ketuk Sorot."); return }
        val withNote = rows.count { it.note.isNotBlank() }
        val labels = rows.map {
            (if (epub) Lang.t("Bab ${it.ch + 1} · ", "Chapter ${it.ch + 1} · ") else "") + it.text.take(80) +
                (if (it.note.isNotBlank()) Lang.t("\nCatatan: ", "\nNote: ") + it.note.replace('\n', ' ').take(100) else "")
        }.toTypedArray()
        val clearAll = {
            val all = getSharedPreferences("hl", 0).all
            val ed = getSharedPreferences("hl", 0).edit()
            for (k in all.keys) if (k.startsWith(prefix)) ed.remove(k)
            ed.apply()
            val t = editor.text
            for (h in t.getSpans(0, t.length, HlSpan::class.java)) t.removeSpan(h)
            toast("Semua sorotan dihapus")
        }
        val d = FBuilder(this) { pal() }.setTitle(Lang.t("Sorotan (${rows.size})", "Highlights (${rows.size})") + (if (withNote > 0) Lang.t(" · $withNote catatan", " · $withNote notes") else "") + " · tahan = catatan")
            .setItems(labels) { _, w ->
                val r = rows[w]
                if (epub) { pendingOff = r.s; loadChapter(r.ch) } else scrollWhenReady(r.s)
            }
            .setNeutralButton("Hapus semua") { _, _ ->
                if (withNote == 0) clearAll()
                else FBuilder(this) { pal() }.setTitle("Hapus semua sorotan?")
                    .setMessage(Lang.t("$withNote catatan ikut terhapus.", "$withNote notes will also be deleted."))
                    .setPositiveButton("Hapus") { _, _ -> clearAll() }.setNegativeButton("Batal", null).show()
            }
            .setNegativeButton("Tutup", null).create()
        d.show(); Lang.watchDialog(d)
        d.listView.setOnItemLongClickListener { _, _, w, _ -> d.dismiss(); hlItemMenu(rows[w]); true }
    }

    // ---------- penanda halaman ----------
    private fun bmList(): MutableList<Triple<Int, Int, String>> {
        val raw = getSharedPreferences("bm", 0).getString(keyOf(currentUri), "") ?: ""
        if (EpubCore.available) try {   // utama: modul Rust (marks::bm_parse)
            rustCore.marksParse(1, raw)?.let { js ->
                val a = org.json.JSONArray(js)
                return (0 until a.length()).map { val o = a.getJSONObject(it); Triple(o.getInt("c"), o.getInt("o"), o.getString("l")) }.toMutableList()
            }
        } catch (e: Throwable) { }
        val out = mutableListOf<Triple<Int, Int, String>>()
        for (ln in raw.split("\n")) {
            val p = ln.split(":", limit = 3)
            if (p.size < 3) continue
            val c = p[0].toIntOrNull() ?: continue
            val o = p[1].toIntOrNull() ?: continue
            out.add(Triple(c, o, p[2]))
        }
        return out
    }

    private fun bmSave(l: List<Triple<Int, Int, String>>) {
        var text: String? = null
        if (EpubCore.available) try {
            val a = org.json.JSONArray()
            for (b in l) a.put(org.json.JSONObject().put("c", b.first).put("o", b.second).put("l", b.third))
            text = rustCore.marksEncode(1, a.toString())
        } catch (e: Throwable) { }
        getSharedPreferences("bm", 0).edit().putString(keyOf(currentUri), text ?: l.joinToString("\n") { "${it.first}:${it.second}:${it.third}" }).apply()
    }

    private fun jumpTo(ch: Int, off: Int, find: Pair<String, Int>?) {
        if (epub) { pendingOff = if (find == null) off else -1; pendingFind = find; loadChapter(ch) }
        else scrollWhenReady(off)
    }

    private fun addBookmark() {
        val off = curOffset()
        val t = editor.text
        val a = minOf(off, t.length)
        val snip = t.subSequence(a, minOf(a + 50, t.length)).toString().replace('\n', ' ').trim().ifEmpty { Lang.t("posisi $off", "position $off") }
        val l = bmList()
        l.add(Triple(if (epub) chIdx else 0, off, snip))
        bmSave(l)
        toast("Penanda ditambahkan")
    }

    private fun bookmarkDialog() {
        if (currentUri == null || homeScroll.visibility == View.VISIBLE || textScroll.visibility != View.VISIBLE) {
            toast("Penanda hanya untuk teks atau EPUB yang sedang dibuka"); return
        }
        val l = bmList()
        val names = ArrayList<String>()
        names.add("Tambah penanda di posisi ini")
        for (b in l) names.add((if (epub) Lang.t("Bab ${b.first + 1} · ", "Chapter ${b.first + 1} · ") else "") + b.third)
        val bd = FBuilder(this) { pal() }.setTitle("Penanda halaman")
            .setItems(names.toTypedArray()) { _, w -> if (w == 0) addBookmark() else { val b = l[w - 1]; jumpTo(b.first, b.second, null) } }
            .setNegativeButton("Tutup", null)
        if (l.isNotEmpty()) bd.setNeutralButton("Hapus…") { _, _ ->
            FBuilder(this) { pal() }.setTitle("Hapus penanda")
                .setItems(l.map { (if (epub) Lang.t("Bab ${it.first + 1} · ", "Chapter ${it.first + 1} · ") else "") + it.third }.toTypedArray()) { _, w ->
                    val nl = bmList(); if (w in nl.indices) { nl.removeAt(w); bmSave(nl); toast("Penanda dihapus") }
                }
                .setNegativeButton("Batal", null).show()
        }
        bd.show(); Lang.watchDialog(bd)
    }

    // ---------- cari di seluruh buku ----------
    /** Pilih kecocokan ke-[n] (mulai 0) dari [q]; spasi di frasa cocok dengan spasi/pergantian baris apa pun. */
    private fun selectOccurrence(q: String, n: Int) {
        ensureFullText()
        val words = q.trim().split(Regex("[\\s\\u00A0]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        val rx = Regex(words.joinToString("[\\s\\u00A0]+") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        var k = 0
        for (m in rx.findAll(editor.text)) {
            if (k == n) { editor.setSelection(m.range.first, m.range.last + 1); scrollWhenReady(m.range.first); return }
            k++
        }
    }

    private fun runBookSearch(k: String) {
        if (k.isEmpty()) return
        if (dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
        val files = chapters.toList()
        val gen = epubGen
        toast("Mencari…")
        thread {
            val hits = ArrayList<Triple<Int, Int, String>>()
            var total = 0
            for ((ci, f) in files.withIndex()) {
                val txt = try { plainOf(f.readText()) } catch (e: Throwable) { continue }
                var i = txt.indexOf(k, 0, true)
                var n = 0
                while (i >= 0) {
                    total++
                    if (hits.size < 300) {
                        val a = maxOf(0, i - 25); val b = minOf(txt.length, i + k.length + 40)
                        hits.add(Triple(ci, n, "…" + txt.substring(a, b).replace('\n', ' ') + "…"))
                    }
                    n++
                    i = txt.indexOf(k, i + k.length, true)
                }
            }
            runOnUiThread {
                if (gen != epubGen || !epub) return@runOnUiThread
                if (total == 0) { toast("Tidak ditemukan"); return@runOnUiThread }
                FBuilder(this) { pal() }.setTitle(Lang.t("$total ditemukan", "$total found") + (if (total > hits.size) " (${hits.size} pertama)" else ""))
                    .setItems(hits.map { Lang.t("Bab ${it.first + 1} · ${it.third}", "Chapter ${it.first + 1} · ${it.third}") }.toTypedArray()) { _, w -> val h = hits[w]; jumpTo(h.first, 0, k to h.second) }
                    .setNegativeButton("Tutup", null).show()
            }
        }
    }


    // ---------- cari isi semua buku (rak buku, folder, atau satu folder) ----------
    private var bsQuery = ""
    private var bsScope = ""
    private var bsHits: List<BookSearch.BookHits> = emptyList()
    private var bsToken = 0

    /** Buka file hasil pencarian; EPUB langsung ke bab dan kecocokannya. */
    private fun openBookHit(u: String, ch: Int, nth: Int, q: String) {
        openUri(Uri.parse(u)) {   // dijalankan setelah isi file tampil (EPUB dimuat di latar belakang)
            if (epub && ch in chapters.indices) jumpTo(ch, 0, q to nth)
        }
    }

    private fun walkBooks(tree: Uri, root: String, out: MutableMap<String, BookSearch.Source>, token: Int) {
        val queue = ArrayDeque<String>(); queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < 6000 && token == bsToken) {
            val id = queue.removeFirst()
            for (k in listKidsFull(tree, id)) {
                seen++
                if (k.mime == DocumentsContract.Document.MIME_TYPE_DIR) queue.add(k.id)
                else if (BookSearch.supported(k.name)) {
                    val u = DocumentsContract.buildDocumentUriUsingTree(tree, k.id).toString()
                    if (!out.containsKey(u)) out[u] = BookSearch.Source(u, k.name)
                }
            }
        }
    }

    private fun bookSources(folder: Pair<Uri, String>?, shelf: Boolean, dirs: Boolean, token: Int): List<BookSearch.Source> {
        val out = LinkedHashMap<String, BookSearch.Source>()
        if (folder != null) walkBooks(folder.first, folder.second, out, token)
        else {
            if (shelf) for (r in lst("l")) {
                val p = r.split("\t")
                if (p.size >= 2 && BookSearch.supported(p[1]) && !out.containsKey(p[0])) out[p[0]] = BookSearch.Source(p[0], p[1])
            }
            if (dirs) for (r in lst("dir")) {
                val p = r.split("\t")
                if (p.isEmpty() || token != bsToken) continue
                try {
                    val tree = Uri.parse(p[0])
                    walkBooks(tree, p.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: DocumentsContract.getTreeDocumentId(tree), out, token)
                } catch (e: Throwable) { }
            }
        }
        return out.values.toList()
    }

    private fun allBooksSearchDialog(folder: Pair<Uri, String>? = null) {
        val scope = folder?.second ?: "*"
        if (scope != bsScope) { bsHits = emptyList(); bsScope = scope }
        val q = EditText(this).field().apply {
            hint = "Kalimat yang dicari"; setSingleLine(); setText(bsQuery); setSelection(text.length)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        val cbShelf = CheckBox(this).themed(false).apply { text = "Rak buku"; isChecked = true }
        val cbDirs = CheckBox(this).themed(false).apply { text = "Folder yang ditambahkan (termasuk subfolder)"; isChecked = true }
        val status = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(dp(2), dp(10), 0, dp(4)) }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        box.addView(q)
        if (folder == null) { box.addView(cbShelf); box.addView(cbDirs) }
        else box.addView(TextView(this).apply {
            text = "Folder: " + folder.second.substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder" } + " (termasuk subfolder)"
            M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(dp(2), dp(8), 0, 0)
        })
        box.addView(TextView(this).apply {
            text = "Mencari kalimat di dalam isi EPUB (bukan hanya nama file). Pencarian pertama membaca semua file dan agak lama; hasilnya disimpan sebagai indeks sehingga pencarian berikutnya cepat."
            M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(dp(2), dp(8), 0, 0)
        })
        box.addView(status); box.addView(results)
        var d: AlertDialog? = null

        fun openHit(bh: BookSearch.BookHits, h: BookSearch.Hit?) {
            val k = bsQuery
            if (folder != null) bResume = folder
            d?.dismiss()
            if (h == null) openUri(Uri.parse(bh.src.uri)) else openBookHit(bh.src.uri, h.ch, h.nth, k)
        }
        fun addResult(bh: BookSearch.BookHits) {
            results.addView(TextView(this).apply {
                text = bh.src.name + "  ·  " + bh.total + " cocok"
                M3.Type.apply(this, M3.Type.R.TitleSmall, sch.primary); setPadding(dp(2), dp(16), 0, dp(4))
                setOnClickListener { openHit(bh, null) }
            })
            for (h in bh.hits) {
                val label = Lang.t("Bab ${h.ch + 1} · ", "Chapter ${h.ch + 1} · ")
                val sp = SpannableStringBuilder(label + h.before + h.match + h.after)
                val a = label.length + h.before.length; val b = a + h.match.length
                if (label.isNotEmpty()) sp.setSpan(ForegroundColorSpan(sch.onSurfaceVariant), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sp.setSpan(BackgroundColorSpan(sch.primaryContainer), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sp.setSpan(ForegroundColorSpan(sch.onPrimaryContainer), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sp.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                results.addView(TextView(this).apply {
                    text = sp; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface)
                    setPadding(dp(10), dp(8), dp(4), dp(8))
                    val tv = android.util.TypedValue()
                    if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) setBackgroundResource(tv.resourceId)
                    setOnClickListener { openHit(bh, h) }
                })
            }
            if (bh.total > bh.hits.size) results.addView(TextView(this).apply {
                text = Lang.t("+ ${bh.total - bh.hits.size} kecocokan lainnya di buku ini", "+ ${bh.total - bh.hits.size} more matches in this book")
                M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(dp(10), dp(2), 0, dp(4))
            })
        }

        fun start() {
            val k = BookSearch.normalize(q.text.toString())
            if (k.length < 2) { toast("Ketik minimal 2 huruf"); return }
            if (folder == null && !cbShelf.isChecked && !cbDirs.isChecked) { toast("Pilih Rak buku atau Folder"); return }
            bsQuery = k
            val token = ++bsToken
            val found = ArrayList<BookSearch.BookHits>()
            bsHits = found
            results.removeAllViews()
            status.text = "Menyiapkan daftar file…"
            val doShelf = cbShelf.isChecked; val doDirs = cbDirs.isChecked
            thread {
                BookSearch.trimCache(this)
                val srcs = bookSources(folder, doShelf, doDirs, token)
                if (token != bsToken) return@thread
                if (srcs.isEmpty()) {
                    runOnUiThread { if (token == bsToken) status.text = "Tidak ada buku untuk dicari. Buka beberapa buku atau tambahkan folder dulu." }
                    return@thread
                }
                var total = 0
                for ((i, s) in srcs.withIndex()) {
                    if (token != bsToken) return@thread
                    runOnUiThread { if (token == bsToken) status.text = Lang.t("Membaca ${i + 1} dari ${srcs.size} · ${s.name}\n${found.size} buku cocok sejauh ini", "Reading ${i + 1} of ${srcs.size} · ${s.name}\n${found.size} matching books so far") }
                    val bh = BookSearch.searchOne(this, s, k, { token != bsToken }) ?: continue
                    total += bh.total
                    runOnUiThread { if (token == bsToken) { found.add(bh); addResult(bh) } }
                }
                runOnUiThread {
                    if (token != bsToken) return@runOnUiThread
                    status.text =
                        if (found.isEmpty()) Lang.t("Tidak ditemukan di ${srcs.size} file.", "Not found in ${srcs.size} files.")
                        else Lang.t("Selesai: ${found.size} buku, $total kecocokan dari ${srcs.size} file. Ketuk hasil untuk membuka.", "Done: ${found.size} books, $total matches from ${srcs.size} files. Tap a result to open it.")
                }
            }
        }

        val dialog = FBuilder(this) { pal() }.setTitle("Cari di semua buku")
            .setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Cari", null).setNeutralButton("Hapus indeks", null).setNegativeButton("Tutup", null).create()
        d = dialog
        dialog.setOnDismissListener { bsToken++ }
        dialog.show(); Lang.watchDialog(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { start() }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val n = BookSearch.clearCache(this)
            toast(if (n > 0) Lang.t("Indeks pencarian dihapus ($n file)", "Search index deleted ($n files)") else "Indeks masih kosong")
        }
        q.setOnEditorActionListener { _, id, _ -> if (id == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { start(); true } else false }
        // dibuka lagi: tampilkan hasil terakhir untuk kata yang sama
        if (bsQuery.isNotEmpty() && bsHits.isNotEmpty()) {
            bsHits.forEach { addResult(it) }
            status.text = Lang.t("Hasil terakhir untuk \"$bsQuery\". Ketuk Cari untuk mencari ulang.", "Last results for \"$bsQuery\". Tap Search to search again.")
        }
    }

    // ---------- rapikan teks (di file/bab ini atau seluruh EPUB) ----------
    private fun tidyDialog() {
        if (homeScroll.visibility == View.VISIBLE || textScroll.visibility != View.VISIBLE) { toast("Buka teks atau EPUB dulu"); return }
        val tp = getSharedPreferences("r", 0)   // pilihan terakhir diingat
        val rg = RadioGroup(this)
        rg.addView(RadioButton(this).themed(true).apply { id = 4001; text = "Hanya di file / bab ini"; isChecked = !(epub && tp.getBoolean("tidyAll", false)) })
        if (epub) rg.addView(RadioButton(this).themed(true).apply { id = 4002; text = "Seluruh EPUB (semua bab)"; isChecked = tp.getBoolean("tidyAll", false) })
        val cSp = CheckBox(this).themed(false).apply { text = "hapus spasi ganda serta spasi/indentasi di awal dan akhir baris"; isChecked = tp.getBoolean("tidySp", true) }
        val cBl = CheckBox(this).themed(false).apply { text = "hapus baris / paragraf kosong berlebih"; isChecked = tp.getBoolean("tidyBl", true) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(rg); addView(cSp); addView(cBl) }
        FBuilder(this) { pal() }.setTitle("Rapikan teks").setView(box)
            .setPositiveButton("Terapkan") { _, _ ->
                if (!cSp.isChecked && !cBl.isChecked) { toast("Pilih minimal satu"); return@setPositiveButton }
                tp.edit().putBoolean("tidySp", cSp.isChecked).putBoolean("tidyBl", cBl.isChecked)
                    .putBoolean("tidyAll", epub && rg.checkedRadioButtonId == 4002).apply()
                if (epub && rg.checkedRadioButtonId == 4002) tidyAll(cSp.isChecked, cBl.isChecked)
                else tidyHere(cSp.isChecked, cBl.isChecked)
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun tidyHere(spaces: Boolean, blanks: Boolean) {
        val t = editor.text
        var n = 0
        fun sub(re: Regex, rep: String) {
            val ms = re.findAll(t).toList().asReversed()
            for (m in ms) { t.replace(m.range.first, m.range.last + 1, rep); n++ }
        }
        if (spaces) {
            sub(Regex("[ \\t\\u00A0\\u3000]{2,}"), " ")
            sub(Regex("(?<=\\n)[ \\t\\u00A0\\u3000]+"), "")
            sub(Regex("[ \\t\\u00A0\\u3000]+(?=\\n)"), "")
        }
        if (blanks) sub(Regex("\\n{3,}"), "\n\n")
        dirty = true; setTitle2(); snap(); updateStatus()
        toast(if (n > 0) "$n bagian dirapikan" else "Tidak ada yang perlu dirapikan")
    }

    private fun tidyHtml(src: String, spaces: Boolean, blanks: Boolean): String {
        if (EpubCore.available) try { htmlCore.tidyHtml(src, spaces, blanks)?.let { return it } } catch (e: Throwable) { }
        return src
    }

    /** Bab yang berubah pada operasi massal terakhir (indeks bab -> jumlah perubahan; 0 = jumlah tidak dihitung). */
    private val lastChanged = LinkedHashMap<Int, Int>()

    private fun changeSummary(title: String, head: String) {
        if (lastChanged.isEmpty()) return
        val lines = lastChanged.entries.take(60).joinToString("\n") { (i, n) ->
            val t = toc.firstOrNull { it.second == i }?.first
            Lang.t("• Bab ${i + 1}", "• Chapter ${i + 1}") + (if (t != null) " · $t" else "") + (if (n > 0) "  ($n)" else "")
        }
        val more = lastChanged.size - 60
        FBuilder(this) { pal() }.setTitle(title)
            .setMessage(head + "\n\n" + lines + (if (more > 0) Lang.t("\n… dan $more bab lain", "\n… and $more more chapters") else "") + "\n\nPerubahan baru tersimpan ke file saat kamu menekan simpan.")
            .setPositiveButton("Tutup", null).show()
    }

    private fun tidyAll(spaces: Boolean, blanks: Boolean) {
        if (!EpubCore.available) { toast("Modul EPUB tidak ada di APK ini"); return }
        if (dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
        var chs = 0
        lastChanged.clear()
        for ((i, f) in chapters.withIndex()) {
            val src = f.readText()
            val nw = tidyHtml(src, spaces, blanks)
            if (nw != src) { f.writeText(nw); touched.add(cp(f)); chs++; lastChanged[i] = 0 }
        }
        if (chs > 0) { epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++; loadChapter(chIdx, true); setTitle2() }
        if (chs > 0) changeSummary("Hasil rapikan", Lang.t("$chs bab dirapikan.", "$chs chapters tidied.")) else toast("Tidak ada yang perlu dirapikan")
    }

    // ---------- statistik & urungkan hasil alat ----------
    private fun statsDialog() {
        // di beranda tidak ada buku terbuka: tampilkan statistik membaca keseluruhan saja (tanpa hitungan kata/bab buku)
        if (homeScroll.visibility == View.VISIBLE) { showStatsDialog(0, 0, 0, 0, overall = true); return }
        val files = if (epub) chapters.toList() else emptyList()
        toast("Menghitung…")
        thread {
            var words = 0; var chars = 0; var imgs = 0
            if (epub) for (f in files) {
                val h = try { f.readText() } catch (e: Throwable) { continue }
                // kata, karakter, gambar dihitung modul Rust
                val st = try { htmlCore.htmlStats(h)?.split(',') } catch (e: Throwable) { null }
                val sw = st?.getOrNull(0)?.toIntOrNull(); val sc = st?.getOrNull(1)?.toIntOrNull(); val si = st?.getOrNull(2)?.toIntOrNull()
                if (sw != null && sc != null && si != null) { words += sw; chars += sc; imgs += si }
            } else { val t = editor.text; chars = t.length; words = t.split(Regex("\\s+")).count { it.isNotEmpty() } }
            runOnUiThread { showStatsDialog(files.size, words, chars, imgs) }
        }
    }

    private fun showStatsDialog(chaps: Int, words: Int, chars: Int, imgs: Int, overall: Boolean = false) {
        val wpm = ReadStats.wpm(this)
        val g = ReadStats.goal(this)
        fun statsText(): String {
            val sb = StringBuilder()
            if (!overall) {
                if (epub) sb.append(Lang.t("Bab: $chaps\n", "Chapters: $chaps\n"))
                sb.append(Lang.t("Kata: $words\nKarakter: $chars", "Words: $words\nCharacters: $chars"))
                if (epub) sb.append(Lang.t("\nGambar: $imgs", "\nImages: $imgs"))
                sb.append(Lang.t("\nPerkiraan waktu baca: ${maxOf(1, words / wpm)} menit", "\nEstimated reading time: ${maxOf(1, words / wpm)} minutes"))
                sb.append(if (ReadStats.hasOwnSpeed(this)) Lang.t(" ($wpm kata/menit, kecepatan bacamu)", " ($wpm words/minute, your speed)") else Lang.t(" ($wpm kata/menit, standar)", " ($wpm words/minute, standard)"))
                chapterRemainingMin()?.let { sb.append(Lang.t("\nSisa di bab ini: ±", "\nLeft in this chapter: ±")).append(fmtMin(it)) }
                remainingMin()?.let { sb.append(Lang.t("\nSisa di buku: ±", "\nLeft in the book: ±")).append(fmtMin(it)) }
                progressFrac()?.let { f ->
                    sb.append(Lang.t("\nPosisi: ${(f * 100).toInt()}%", "\nPosition: ${(f * 100).toInt()}%"))
                    if (epub) sb.append(Lang.t(" dari buku (bab ${chIdx + 1} dari ${chapters.size})", " of the book (chapter ${chIdx + 1} of ${chapters.size})"))
                }
                if (epub) sb.append(Lang.t("\nBab sudah dibaca: ${readCh.count { it in chapters.indices }} dari ${chapters.size}", "\nChapters read: ${readCh.count { it in chapters.indices }} of ${chapters.size}"))
            } else {
                sb.append(if (ReadStats.hasOwnSpeed(this)) Lang.t("Kecepatan bacamu: $wpm kata/menit", "Your reading speed: $wpm words/minute") else Lang.t("Kecepatan baca: $wpm kata/menit (standar)", "Reading speed: $wpm words/minute (standard)"))
            }
            val tm = ReadStats.todaySec(this) / 60
            sb.append(Lang.t("\n\nHari ini: $tm menit · ${ReadStats.todayWords(this)} kata", "\n\nToday: $tm minutes · ${ReadStats.todayWords(this)} words"))
            sb.append(Lang.t("\n7 hari terakhir: ${ReadStats.weekSec(this) / 60} menit", "\nLast 7 days: ${ReadStats.weekSec(this) / 60} minutes"))
            if (g > 0) sb.append(Lang.t("\nTarget harian: $g menit (${minOf(100, tm * 100 / g)}%)", "\nDaily goal: $g minutes (${minOf(100, tm * 100 / g)}%)")) else sb.append(Lang.t("\nTarget harian: belum diatur", "\nDaily goal: not set"))
            return sb.toString()
        }

        val cc = ChartColors(
            bar = sch.primary and 0xFFFFFF or (0xB0 shl 24), barToday = sch.primary, track = sch.surfaceContainerHighest,
            label = sch.onSurfaceVariant, value = sch.onSurface, goal = sch.outline
        )
        fun heading(t: String, top: Int) = TextView(this).apply {
            text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); setPadding(0, dp(top), 0, dp(8))
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(6), dp(24), dp(12)) }
        val mainTv = TextView(this).apply { text = statsText(); M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface) }
        box.addView(mainTv)
        if (!overall && epub && chapters.isNotEmpty()) {
            // penanda bab sudah/belum dibaca (dulu di dialog "Progres baca")
            lateinit var t1: TextView
            fun toggleLabel() = if (chIdx in readCh) "Bab ini: belum dibaca" else "Bab ini: sudah dibaca"
            fun refresh() { saveProg(); updateStatus(); mainTv.text = statsText(); t1.text = toggleLabel() }
            t1 = abtn(toggleLabel(), false) { if (chIdx in readCh) readCh.remove(chIdx) else readCh.add(chIdx); refresh() }
            val t2 = abtn("Setel ulang", false) { readCh.clear(); refresh(); toast("Penanda bab dibaca dihapus") }
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; addView(t1); addView(t2)
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(-dp(3), dp(10), -dp(3), 0) })
        }

        // grafik mingguan: menit membaca 6 hari lalu sampai hari ini
        val week = IntArray(7) { ReadStats.daySec(this, 6 - it) / 60 }
        val labels = Array(7) { ReadStats.dayLabel(6 - it) }
        box.addView(heading("Grafik 7 hari (menit)", 22))
        box.addView(WeekBarsView(this, cc).apply { set(week, labels, g) }, LinearLayout.LayoutParams(-1, -2))
        val avg = week.sum() / 7
        box.addView(TextView(this).apply {
            text = Lang.t("Rata-rata $avg menit per hari · ${ReadStats.activeDays(this@MainActivity, 7)} dari 7 hari membaca", "Average $avg minutes per day · read on ${ReadStats.activeDays(this@MainActivity, 7)} of 7 days")
            M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(6), 0, 0)
        })

        // rentetan hari berturut-turut + kalender 28 hari
        val st = ReadStats.streak(this); val best = maxOf(ReadStats.bestStreak(this), st)
        box.addView(heading(Lang.t("Rentetan membaca", "Reading streak"), 22))
        box.addView(TextView(this).apply {
            text = if (st > 0) Lang.t("$st hari berturut-turut", "$st days in a row") else "Belum ada rentetan"
            M3.Type.apply(this, M3.Type.R.TitleLarge, sch.onSurface)
        })
        box.addView(TextView(this).apply {
            text = Lang.tr(if (st == 0) "Baca minimal 1 menit hari ini untuk memulai. " else if (ReadStats.todaySec(this@MainActivity) < ReadStats.STREAK_MIN_SEC) "Baca 1 menit hari ini supaya rentetan tidak putus. " else "") +
                Lang.t("Terbaik: $best hari", "Best: $best days")
            M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(2), 0, dp(10))
        })
        val grid = IntArray(28) { ReadStats.daySec(this, 27 - it) }
        box.addView(StreakGridView(this, cc).apply { set(grid) }, LinearLayout.LayoutParams(-1, -2))
        box.addView(TextView(this).apply {
            text = "28 hari terakhir; makin pekat makin lama membaca. Satu hari dihitung bila membaca minimal 1 menit."
            M3.Type.apply(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); setPadding(0, dp(8), 0, 0)
        })

        FBuilder(this) { pal() }.setTitle("Statistik membaca")
            .setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Tutup", null)
            .setNeutralButton("Atur target…") { _, _ -> goalDialog() }
            .show()
    }

    private fun goalDialog() {
        val et = EditText(this).field().apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "Menit per hari (0 = tanpa target)"; setSingleLine(); setText(ReadStats.goal(this@MainActivity).takeIf { it > 0 }?.toString() ?: "") }
        FBuilder(this) { pal() }.setTitle("Target baca harian").setView(padded(et))
            .setPositiveButton("Simpan") { _, _ -> ReadStats.setGoal(this, et.text.toString().toIntOrNull() ?: 0); toast("Target disimpan") }
            .setNeutralButton("Pengingat…") { _, _ -> ReadStats.setGoal(this, et.text.toString().toIntOrNull() ?: 0); reminderDialog() }
            .setNegativeButton("Batal", null).show()
    }

    private fun undoTools() {
        val p = undoPair
        if (p == null || currentUri != p.second) { toast("Tidak ada hasil Alat EPUB yang bisa diurungkan di file ini"); return }
        FBuilder(this) { pal() }.setTitle("Urungkan hasil Alat EPUB?")
            .setMessage("File hasil yang baru dibuat akan dihapus dan file asli dibuka kembali. File asli tidak pernah diubah oleh alat.")
            .setPositiveButton("Urungkan") { _, _ ->
                val res = p.second
                val ok = Trash.moveToTrash(this, res, queryName(res))   // hasil dipindah ke tempat sampah, bukan langsung dihapus
                putLst("l", lst("l").filter { !it.startsWith("$res\t") })
                undoPair = null
                dirty = false; epubDirty = false
                openUri(p.first)
                toast(if (ok) "Dibatalkan: hasil dipindah ke tempat sampah, file asli dibuka" else "File asli dibuka; hasil tidak bisa dihapus otomatis, hapus manual bila perlu")
            }
            .setNegativeButton("Batal", null).show()
    }

    // ---------- tampilan gambar (PNG, JPG, GIF animasi, WebP, ...) ----------
    private val imgExt = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif")

    private fun looksLikeImage(uri: Uri, mime: String, ext: String): Boolean {
        if (mime.startsWith("image/") || ext in imgExt) return true
        return try {
            contentResolver.openInputStream(uri)?.use { s ->
                val h = ByteArray(12)
                val n = s.read(h)
                n >= 4 && (
                    (h[0] == 0x89.toByte() && h[1] == 0x50.toByte() && h[2] == 0x4E.toByte() && h[3] == 0x47.toByte()) ||
                    (h[0] == 0x47.toByte() && h[1] == 0x49.toByte() && h[2] == 0x46.toByte()) ||
                    (h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte()))
            } ?: false
        } catch (e: Exception) { false }
    }

    private fun showImage(uri: Uri) {
        imageView.setImageDrawable(null)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                val src = ImageDecoder.createSource(contentResolver, uri)
                val d = ImageDecoder.decodeDrawable(src) { dec, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val m = maxOf(w, h)
                    if (m > 4096) {
                        val f = 4096f / m
                        dec.setTargetSize(maxOf(1, (w * f).toInt()), maxOf(1, (h * f).toInt()))
                    }
                }
                imageView.setImageDrawable(d)
                if (d is android.graphics.drawable.AnimatedImageDrawable) d.start()
                return
            } catch (e: Throwable) { }
        }
        try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > 4096) sample *= 2
            val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            if (bmp != null) imageView.setImageBitmap(bmp) else imageView.setImageURI(uri)
        } catch (e: Throwable) { imageView.setImageURI(uri) }
    }

    // ---------- intent masuk ("Buka dengan" dan "Bagikan ke") ----------
    @Suppress("DEPRECATION")
    private fun incomingUri(i: Intent?): Uri? {
        if (i == null) return null
        return when (i.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> i.data
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                ?: i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }
    }

    private fun openWithOther() {
        val u = currentUri
        if (u == null || homeScroll.visibility == View.VISIBLE) { toast("Buka file dulu"); return }
        val it = Intent(Intent.ACTION_VIEW).setDataAndType(u, contentResolver.getType(u) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(Intent.createChooser(it, "Buka dengan")) } catch (e: Exception) { toast("Tidak ada aplikasi lain yang bisa membuka file ini") }
    }

    // ---------- ubah daftar isi dari editor: ganti nama / hapus bab ----------
    /** Berkas OPF di folder EPUB yang sudah dibongkar (dibaca di Rust: opfread.rs). */
    private fun opfIn(dir: java.io.File): java.io.File? =
        htmlCore.opfPath(java.io.File(dir, "META-INF/container.xml").readText())?.ifEmpty { null }?.let { java.io.File(dir, it) }

    private fun epubOpf(): java.io.File? = opfIn(java.io.File(cacheDir, "epub"))

    /** Berkas bab menurut urutan spine; bab yang filenya tidak ada dilewati. */
    private fun spineFiles(opf: java.io.File, xml: String): List<java.io.File> {
        val a = org.json.JSONArray(htmlCore.opfSpine(xml) ?: "[]")
        return (0 until a.length()).map { java.io.File(opf.parentFile, a.getString(it)) }.filter { it.exists() }
    }

    private fun refreshStructure(): Boolean {
        val opf = epubOpf() ?: return false
        val xml = opf.readText()
        val ch = spineFiles(opf, xml)
        if (ch.isEmpty()) return false
        chapters = ch
        toc = parseToc(opf, xml)
        computeWords()
        return true
    }

    private fun hrefIdx(base: java.io.File, href: String): Int {
        val t = cp(java.io.File(base.parentFile, Uri.decode(href.substringBefore('#'))))
        return chapters.indexOfFirst { cp(it) == t }
    }

    private fun tocFiles(opf: java.io.File, xml: String): Pair<java.io.File?, java.io.File?> {
        val a = org.json.JSONArray(htmlCore.opfTocFiles(xml) ?: "[\"\",\"\"]")
        fun f(href: String): java.io.File? = href.ifEmpty { null }?.let { java.io.File(opf.parentFile, it) }?.takeIf { it.exists() }
        return f(a.getString(0)) to f(a.getString(1))
    }

    private fun tocEntryMenu(pos: Int) {
        if (pos !in toc.indices) return
        FBuilder(this) { pal() }.setTitle(toc[pos].first.take(60))
            .setItems(arrayOf("Ganti nama", "Hapus bab ini", "Pilih banyak bab untuk dihapus…")) { _, w -> if (w == 0) renameDialog(pos) else if (w == 1) confirmDeleteChapter(pos) else multiDeleteDialog() }
            .setNegativeButton("Batal", null).show()
    }

    private fun renameDialog(pos: Int) {
        val et = EditText(this).field().apply { setText(toc[pos].first); setSingleLine(); setSelection(text.length) }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        FBuilder(this) { pal() }.setTitle("Ganti nama").setView(box)
            .setPositiveButton("Simpan") { _, _ -> renameToc(pos, et.text.toString().trim()) }
            .setNegativeButton("Batal", null).show()
    }

    /** Panggil modul Rust untuk edit daftar isi; hasil JSON-nya, atau null bila Rust tidak tersedia/gagal. */
    private fun rustTocJson(op: String, opf: java.io.File, fill: org.json.JSONObject.() -> Unit): org.json.JSONObject? {
        if (!EpubCore.available) return null
        return try {
            val j = org.json.JSONObject().put("op", op).put("opf", opf.absolutePath)
                .put("chapters", org.json.JSONArray(chapters.map { it.absolutePath }))
            j.fill()
            org.json.JSONObject(htmlCore.tocEdit(j.toString()) ?: return null)
        } catch (e: Throwable) { null }
    }

    /** Jumlah entri yang diubah, atau -1 bila Rust tidak tersedia/gagal. */
    private fun rustTocEdit(op: String, opf: java.io.File, fill: org.json.JSONObject.() -> Unit): Int =
        rustTocJson(op, opf, fill)?.optInt("hit", 0) ?: -1

    private fun renameToc(pos: Int, nn: String) {
        if (nn.isEmpty()) { toast("Nama tidak boleh kosong"); return }
        if (pos !in toc.indices) return
        pushUndo("Ganti nama")
        val opf = epubOpf() ?: return
        val target = toc[pos].second
        val old = toc[pos].first
        val esc = TextUtils.htmlEncode(nn)
        var hit = rustTocEdit("rename", opf) { put("target", target); put("old", old); put("new_esc", esc) }
        if (hit < 0) { toast("Gagal mengganti nama: modul EPUB tidak tersedia"); return }
        if (hit == 0) { toast("Entri tidak ditemukan di daftar isi"); return }
        epubDirty = true
        refreshStructure(); setTitle2(); toast("Diganti nama"); tocDialog()
    }

    private fun confirmDeleteChapter(pos: Int) {
        if (chapters.size <= 1) { toast("Bab terakhir tidak bisa dihapus"); return }
        FBuilder(this) { pal() }.setTitle("Hapus bab ini?")
            .setMessage(Lang.t("\"${toc[pos].first}\" dibuang dari buku (file bab, urutan baca, dan daftar isi). Baru permanen setelah EPUB disimpan.", "\"${toc[pos].first}\" is removed from the book (chapter file, reading order, and contents). Permanent only after saving the EPUB."))
            .setPositiveButton("Hapus") { _, _ -> deleteChapter(pos) }
            .setNegativeButton("Batal", null).show()
    }

    /** Hapus banyak bab sekaligus: pilih beberapa entri daftar isi lalu hapus dalam satu langkah (satu kali Urungkan). */
    private fun multiDeleteDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (toc.isEmpty()) return
        if (chapters.size <= 1) { toast("Bab terakhir tidak bisa dihapus"); return }
        val names = toc.indices.map { "${it + 1}. " + toc[it].first }.toTypedArray()
        val checked = BooleanArray(names.size)
        FBuilder(this) { pal() }.setTitle("Pilih bab yang dihapus").setMultiChoiceItems(names, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Lanjut") { _, _ ->
                val sel = names.indices.filter { checked[it] }
                if (sel.isEmpty()) toast("Belum ada bab dipilih") else confirmMultiDelete(sel)
            }.setNegativeButton("Batal", null).show()
    }

    private fun confirmMultiDelete(sel: List<Int>) {
        val targets = sel.map { toc[it].second }.filter { it in chapters.indices }.distinct().sorted()
        if (targets.isEmpty()) return
        if (targets.size >= chapters.size) { toast("Tidak bisa menghapus semua bab; sisakan minimal satu"); return }
        val preview = sel.take(6).joinToString("\n") { "• " + toc[it].first.take(50) } + (if (sel.size > 6) Lang.t("\n… dan ${sel.size - 6} lainnya", "\n… and ${sel.size - 6} more") else "")
        FBuilder(this) { pal() }.setTitle(Lang.t("Hapus ${targets.size} bab?", "Delete ${targets.size} chapters?"))
            .setMessage(preview + "\n\nDibuang dari buku (file bab, urutan baca, dan daftar isi). Baru permanen setelah EPUB disimpan; bisa diurungkan sekali langkah.")
            .setPositiveButton("Hapus") { _, _ -> deleteChapters(targets) }
            .setNegativeButton("Batal", null).show()
    }

    private fun deleteChapters(targets: List<Int>) {
        pushUndo(Lang.t("Hapus ${targets.size} bab", "Delete ${targets.size} chapters"))
        val desc = targets.sortedDescending()   // dari belakang supaya nomor bab yang tersisa tidak bergeser
        var done = 0
        for (t in desc) {
            if (chapters.size <= 1) break
            removeChapter(t, "", quiet = true)
            done++
        }
        if (done > 0 && chapters.isNotEmpty()) { loadChapter(chIdx.coerceIn(0, chapters.size - 1)); setTitle2(); toast(Lang.t("$done bab dihapus", "$done chapters deleted")); tocDialog() }
    }

    private fun deleteChapter(pos: Int) {
        if (pos !in toc.indices) return
        pushUndo("Hapus bab")
        removeChapter(toc[pos].second, "Bab dihapus")
    }

    private fun removeChapter(target: Int, msg: String, quiet: Boolean = false) {
        if (target !in chapters.indices || chapters.size <= 1) return
        val opf = epubOpf() ?: return
        val file = chapters[target]
        if (dirty && shownIdx in chapters.indices && shownIdx != target) { chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])) }
        dirty = false
        // manifest + spine OPF dan daftar isi: semuanya lewat modul Rust
        if (rustTocEdit("opf_remove", opf) { put("target", target) } < 0) { toast("Gagal menghapus bab: modul EPUB tidak tersedia"); return }
        if (rustTocEdit("remove", opf) { put("target", target) } < 0) toast("Daftar isi gagal diperbarui; periksa lewat Alat EPUB sebelum menyimpan")
        file.delete(); touched.remove(cp(file))
        val before = chIdx
        epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++
        if (!refreshStructure()) { toast("Struktur EPUB bermasalah setelah menghapus; jangan simpan, buka ulang file"); return }
        remapMarks(MarkRule(0, target))
        val ni = when {
            before > target -> before - 1
            before == target -> minOf(before, chapters.size - 1)
            else -> before
        }
        chIdx = ni.coerceIn(0, chapters.size - 1)
        shownIdx = -1
        if (quiet) return   // hapus banyak bab: tampilan dimuat sekali di akhir
        loadChapter(chIdx); setTitle2(); toast(msg)
    }

    // ---------- urungkan perubahan struktur (ganti nama, hapus, susun ulang, pecah, gabung, tambah) ----------
    private val undoDir by lazy { java.io.File(cacheDir, "undo") }
    private val undoStack = ArrayList<java.io.File>()
    private var undoSeq = 0
    private val textExt = setOf("xhtml", "html", "htm", "xml", "opf", "ncx", "css", "svg", "txt")

    /** Catat kondisi berkas teks (bab, OPF, daftar isi, CSS) + penanda/sorotan sebelum perubahan struktur. Gambar tidak disalin. */
    private fun pushUndo(label: String) {
        try {
            if (dirty && shownIdx in chapters.indices) {
                chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx); dirty = false; epubDirty = true
            }
            val root = java.io.File(cacheDir, "epub")
            val d = java.io.File(undoDir, (++undoSeq).toString()); d.mkdirs()
            val all = StringBuilder()
            root.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(root).path.replace('\\', '/')
                all.append(rel).append('\n')
                if (f.extension.lowercase() in textExt) { val t = java.io.File(d, "f/" + rel); t.parentFile?.mkdirs(); f.copyTo(t, true) }
            }
            java.io.File(d, "list.txt").writeText(all.toString())
            val meta = org.json.JSONObject().put("label", label).put("ch", chIdx)
            val u = currentUri
            if (u != null) {
                val key = keyOf(u); val pre = "hl_" + key + "_"
                getSharedPreferences("bm", 0).getString(key, null)?.let { meta.put("bm", it) }
                val hl = org.json.JSONObject()
                for ((k, v) in getSharedPreferences("hl", 0).all) if (k.startsWith(pre) && v is String) hl.put(k, v)
                meta.put("hl", hl)
            }
            java.io.File(d, "meta.json").writeText(meta.toString())
            undoStack.add(d)
            while (undoStack.size > 8) undoStack.removeAt(0).deleteRecursively()
        } catch (e: Throwable) { }
    }

    private fun undoStructure() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        val d = undoStack.lastOrNull() ?: run { toast("Belum ada perubahan struktur untuk diurungkan"); return }
        val meta = try { org.json.JSONObject(java.io.File(d, "meta.json").readText()) } catch (e: Throwable) { toast("Catatan urungkan rusak"); return }
        FBuilder(this) { pal() }.setTitle("Urungkan: " + meta.optString("label") + "?")
            .setMessage(Lang.t("Struktur buku kembali seperti sebelum langkah ini (${undoStack.size} langkah tercatat). Edit teks yang dibuat sesudah langkah itu ikut dibatalkan.", "The book structure returns to how it was before this step (${undoStack.size} steps recorded). Text edits made after that step are undone too."))
            .setPositiveButton("Urungkan") { _, _ -> doUndo(d, meta) }
            .setNegativeButton("Batal", null).show()
    }

    private fun doUndo(d: java.io.File, meta: org.json.JSONObject) {
        try {
            val root = java.io.File(cacheDir, "epub")
            val keep = java.io.File(d, "list.txt").readLines().filter { it.isNotEmpty() }.toSet()
            root.walkTopDown().filter { it.isFile }.toList().forEach { f ->
                if (f.extension.lowercase() in textExt && f.relativeTo(root).path.replace('\\', '/') !in keep) f.delete()
            }
            val snapRoot = java.io.File(d, "f")
            snapRoot.walkTopDown().filter { it.isFile }.forEach { t ->
                val dest = java.io.File(root, t.relativeTo(snapRoot).path)
                dest.parentFile?.mkdirs(); t.copyTo(dest, true)
            }
            val u = currentUri
            if (u != null) {
                val key = keyOf(u); val pre = "hl_" + key + "_"
                val e1 = getSharedPreferences("bm", 0).edit()
                if (meta.has("bm")) e1.putString(key, meta.getString("bm")) else e1.remove(key)
                e1.apply()
                val hlP = getSharedPreferences("hl", 0); val e2 = hlP.edit()
                for (k in hlP.all.keys) if (k.startsWith(pre)) e2.remove(k)
                val hl = meta.optJSONObject("hl")
                if (hl != null) for (k in hl.keys()) e2.putString(k, hl.getString(k))
                e2.apply()
            }
            undoStack.remove(d); d.deleteRecursively()
            dirty = false; epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++
            if (!refreshStructure()) { toast("Struktur EPUB bermasalah setelah diurungkan; buka ulang file tanpa menyimpan"); return }
            chIdx = meta.optInt("ch").coerceIn(0, chapters.size - 1); shownIdx = -1
            loadChapter(chIdx); setTitle2(); toast("Diurungkan")
        } catch (e: Throwable) { toast("Gagal mengurungkan: " + (e.message ?: e.javaClass.simpleName)) }
    }

    /** Tambahkan entri daftar isi untuk [nf] tepat setelah entri milik [cur] (bila [cur] punya entri). */
    private fun addTocEntryAfter(opf: java.io.File, xml: String, cur: java.io.File, nf: java.io.File, title: String) {
        val curIdx = chapters.indexOfFirst { cp(it) == cp(cur) }
        if (curIdx >= 0) rustTocEdit("add_after", opf) { put("cur", curIdx); put("new_file", nf.absolutePath); put("title_esc", TextUtils.htmlEncode(title)) }
    }

    /** Buat berkas bab baru tepat setelah bab ke-[cur] di urutan baca (OPF + daftar isi). Mengembalikan false bila gagal. */
    private fun insertChapterAfter(cur: Int, html: String, title: String, existing: java.io.File? = null): Boolean {
        val opf = epubOpf() ?: return false
        val cf = chapters.getOrNull(cur) ?: return false
        val ext = cf.extension.ifEmpty { "xhtml" }
        var n = 2
        var nf = existing ?: java.io.File(cf.parentFile, cf.nameWithoutExtension + "_" + n + "." + ext)
        if (existing == null) {
            while (nf.exists()) { n++; nf = java.io.File(cf.parentFile, cf.nameWithoutExtension + "_" + n + "." + ext) }
            nf.writeText(html)
        }
        touched.add(cp(nf))
        // manifest + spine OPF lewat modul Rust
        val ok = rustTocJson("opf_insert", opf) { put("cur", cur); put("new_file", nf.absolutePath) } != null
        if (!ok) { if (existing == null) nf.delete(); touched.remove(cp(nf)); return false }
        addTocEntryAfter(opf, opf.readText(), cf, nf, title)
        return true
    }

    /** Setelah struktur berubah: muat ulang dan tampilkan bab ke-[show]. */
    private fun finishStruct(show: Int, msg: String) {
        epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++
        if (!refreshStructure()) { toast("Struktur EPUB bermasalah; jangan simpan, buka ulang file"); return }
        chIdx = show.coerceIn(0, chapters.size - 1); shownIdx = -1
        loadChapter(chIdx); setTitle2(); toast(msg)
    }

    private fun titleDialog(head: String, def: String, ok: String, go: (String) -> Unit) {
        val et = EditText(this).field().apply { setText(def); hint = "Judul di daftar isi"; setSingleLine(); setSelection(text.length) }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        FBuilder(this) { pal() }.setTitle(head).setView(box)
            .setPositiveButton(ok) { _, _ -> val t = et.text.toString().trim(); if (t.isEmpty()) toast("Judul tidak boleh kosong") else go(t) }
            .setNegativeButton("Batal", null).show()
    }

    private val pickInsertEpubs = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (!list.isNullOrEmpty()) insertEpubFiles(list)
    }

    private fun addChapterDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        FBuilder(this) { pal() }.setTitle("Tambah bab")
            .setItems(arrayOf("Bab kosong baru", "Sisipkan dari file EPUB (bisa banyak file)…")) { _, w ->
                if (w == 0) addBlankChapterDialog() else pickInsertEpubs.launch(arrayOf("application/epub+zip", "application/octet-stream", "*/*"))
            }.setNegativeButton("Batal", null).show()
    }

    /** Semua bab dari satu atau banyak EPUB lain disisipkan tepat setelah bab yang sedang dibuka, berurutan sesuai urutan pilihan, beserta gambar/CSS/fontnya. */
    private fun insertEpubFiles(uris: List<Uri>) {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        val opf = epubOpf() ?: run { toast("File OPF tidak ditemukan"); return }
        val cur = chIdx
        toast(Lang.t("Membaca ${uris.size} file EPUB…", "Reading ${uris.size} EPUB files…"))
        thread {
            val root = java.io.File(cacheDir, "sisip_tmp").apply { deleteRecursively(); mkdirs() }
            val srcs = ArrayList<EpubMerge.Src>(); val bad = ArrayList<String>()
            for ((k, u) in uris.withIndex()) {
                val nm = try { queryName(u) } catch (e: Throwable) { "file ${k + 1}" }
                val b = try { contentResolver.openInputStream(u)?.use { it.readBytes() } } catch (e: Throwable) { null }
                val s = if (b == null) null else try { EpubMerge.extract(b, java.io.File(root, "s$k")) } catch (e: Throwable) { null }
                if (s == null || s.chapters.isEmpty()) bad.add(nm) else srcs.add(s)
            }
            runOnUiThread { doInsertEpubs(srcs, bad, cur, opf, root) }
        }
    }

    private fun doInsertEpubs(srcs: List<EpubMerge.Src>, bad: List<String>, cur: Int, opf: java.io.File, tmpRoot: java.io.File) {
        if (srcs.isEmpty()) { tmpRoot.deleteRecursively(); toast("Tidak ada bab yang bisa disisipkan" + (if (bad.isNotEmpty()) Lang.t(" (${bad.size} file tidak terbaca)", " (${bad.size} files unreadable)") else "")); return }
        pushUndo("Sisipkan EPUB")
        val opfDir = opf.parentFile ?: run { tmpRoot.deleteRecursively(); return }
        var after = cur; var added = 0; var n = 0
        val resFiles = ArrayList<java.io.File>()
        val chapterSet = HashSet<String>()
        for (s in srcs) {
            var dest: java.io.File
            do { n++; dest = java.io.File(opfDir, "sisip_$n") } while (dest.exists())
            try { EpubMerge.copyInto(s, dest) } catch (e: Throwable) { continue }
            dest.walkTopDown().filter { it.isFile }.forEach { touched.add(cp(it)); resFiles.add(it) }
            for ((rel, title) in s.chapters) {
                val f = java.io.File(dest, rel)
                if (!f.isFile) continue
                if (!insertChapterAfter(after, "", title, f)) continue
                chapterSet.add(cp(f))
                // urutan baca di memori ikut diperbarui supaya bab berikutnya disisipkan tepat setelah bab ini
                chapters = chapters.toMutableList().apply { add(after + 1, f) }
                after++; added++
            }
        }
        tmpRoot.deleteRecursively()
        addManifestResources(opf, resFiles.filter { cp(it) !in chapterSet })
        if (added == 0) { toast("Tidak ada bab yang berhasil disisipkan"); return }
        remapMarks(MarkRule(1, cur, added))
        finishStruct(cur + 1, Lang.t("$added bab dari ${srcs.size} EPUB disisipkan", "$added chapters from ${srcs.size} EPUBs inserted") + (if (bad.isNotEmpty()) Lang.t("; ${bad.size} file tidak terbaca", "; ${bad.size} files unreadable") else "") + Lang.t(". Bisa disusun ulang lewat Susun.", ". Reorder them with Reorder."))
    }

    /** Daftarkan gambar, CSS, dan font bab sisipan ke manifest OPF supaya EPUB tetap sah. */
    private fun addManifestResources(opf: java.io.File, files: List<java.io.File>) {
        if (files.isEmpty()) return
        val mt = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp", "svg" to "image/svg+xml",
            "css" to "text/css", "ttf" to "font/ttf", "otf" to "font/otf", "woff" to "font/woff", "woff2" to "font/woff2")
        var xml = opf.readText()
        val ids = Regex("\\bid\\s*=\\s*[\"']([^\"']+)[\"']").findAll(xml).map { it.groupValues[1] }.toHashSet()
        val base = opf.parentFile ?: return
        val sb = StringBuilder(); var k = 0
        for (f in files) {
            val m = mt[f.extension.lowercase()] ?: continue
            val href = Uri.encode(f.relativeTo(base).path.replace('\\', '/'), "/")
            if (xml.contains("href=\"$href\"")) continue
            var id: String
            do { k++; id = "sisip_res_$k" } while (id in ids)
            ids.add(id)
            sb.append("<item id=\"$id\" href=\"$href\" media-type=\"$m\"/>\n")
        }
        if (sb.isEmpty()) return
        val mc = Regex("(?i)</(?:\\w+:)?manifest\\s*>").find(xml) ?: return
        xml = xml.substring(0, mc.range.first) + sb + xml.substring(mc.range.first)
        opf.writeText(xml)
    }

    private fun addBlankChapterDialog() {
        titleDialog("Tambah bab baru (setelah bab ini)", "", "Tambah") { t ->
            pushUndo("Tambah bab")
            val cur = chIdx; val e = TextUtils.htmlEncode(t)
            val html = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>" + e +
                "</title></head><body><h2>" + e + "</h2><p>&#160;</p></body></html>"
            if (!insertChapterAfter(cur, html, t)) { toast("Gagal menambah bab"); return@titleDialog }
            remapMarks(MarkRule(1, cur, 1))
            finishStruct(cur + 1, "Bab baru ditambahkan. Ketuk tombol edit untuk mulai menulis.")
        }
    }

    private fun splitDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        val off = editor.selectionStart
        if (!editing || off <= 0 || off >= editor.length() - 1) { toast("Aktifkan mode edit lalu ketuk posisi pemisah di dalam teks"); return }
        val base = toc.firstOrNull { it.second == chIdx }?.first ?: Lang.t("Bab ${chIdx + 1}", "Chapter ${chIdx + 1}")
        titleDialog("Pecah bab di posisi kursor", "$base (lanjutan)", "Pecah") { t -> doSplit(off, t) }
    }

    /** Gabungkan isi bab berikutnya ke bab yang sedang dibuka, lalu buang bab berikutnya itu dari buku. */
    private fun mergeNext() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        val cur = chIdx
        if (cur !in chapters.indices || cur + 1 !in chapters.indices) { toast("Tidak ada bab berikutnya"); return }
        val nextName = toc.firstOrNull { it.second == cur + 1 }?.first ?: Lang.t("Bab ${cur + 2}", "Chapter ${cur + 2}")
        FBuilder(this) { pal() }.setTitle("Gabung dengan bab berikutnya?")
            .setMessage("Isi \"" + nextName.take(60) + "\" ditambahkan ke akhir bab ini, lalu bab itu dibuang dari buku. Baru permanen setelah EPUB disimpan; bisa diurungkan sekali langkah.")
            .setPositiveButton("Gabung") { _, _ -> doMergeNext(cur) }
            .setNegativeButton("Batal", null).show()
    }

    private fun doMergeNext(cur: Int) {
        pushUndo("Gabung bab")
        val fa = chapters.getOrNull(cur) ?: return
        val fb = chapters.getOrNull(cur + 1) ?: return
        try {
            val ta = fa.readText(); val tb = fb.readText()
            val bodyB = Regex("<body[^>]*>([\\s\\S]*?)</body>", RegexOption.IGNORE_CASE).find(tb)?.groupValues?.get(1) ?: tb
            val end = ta.lastIndexOf("</body>", ignoreCase = true)
            val merged = if (end >= 0) ta.substring(0, end) + bodyB + ta.substring(end) else ta + bodyB
            fa.writeText(merged); touched.add(cp(fa))
        } catch (e: Throwable) { toast("Gagal menggabung bab"); return }
        removeChapter(cur + 1, "", quiet = true)
        chIdx = cur
        finishStruct(cur, "Bab digabung")
    }

    private fun doSplit(off0: Int, title: String) {
        pushUndo("Pecah bab")
        val cur = chIdx; val len = editor.length()
        val off = off0.coerceIn(1, len - 1)
        val src = SpannableStringBuilder(editor.text)
        val a = SpannableStringBuilder(src, 0, off)
        val b = SpannableStringBuilder(src, off, len)
        var cut = 0
        while (b.isNotEmpty() && b[0] == '\n') { b.delete(0, 1); cut++ }
        if (b.isEmpty()) { toast("Tidak ada teks sesudah kursor"); return }
        val fa = chapters[cur]
        fa.writeText(xhtmlOf(a)); touched.add(cp(fa))
        if (!insertChapterAfter(cur, xhtmlOf(b), title)) { toast("Gagal memecah bab"); return }
        remapMarks(MarkRule(1, cur, 1))
        splitMarks(cur, off + cut)
        finishStruct(cur, "Bab dipecah menjadi dua")
    }

    /** Penanda & sorotan yang berada setelah titik pecah pindah ke bab baru (cur + 1). */
    /** Aturan pemetaan nomor bab lama -> baru (lihat marks::remap_idx): 0 = buang bab [a]; 1 = bab di atas [a] bergeser [b]; 2 = tabel. */
    private class MarkRule(val kind: Int, val a: Int = 0, val b: Int = 0, val table: IntArray = IntArray(0))

    private fun ruleMap(r: MarkRule, ch: Int): Int {
        if (EpubCore.available) try { return rustCore.marksRemapIdx(r.kind, r.a, r.b, r.table, ch) } catch (e: Throwable) { }
        return when (r.kind) {
            0 -> if (ch == r.a) -1 else if (ch > r.a) ch - 1 else ch
            1 -> if (ch > r.a) ch + r.b else ch
            2 -> r.table.getOrElse(ch) { -1 }
            else -> ch
        }
    }

    private fun splitMarks(cur: Int, off: Int) {
        val u = currentUri ?: return; val key = keyOf(u)
        val bmP = getSharedPreferences("bm", 0)
        val bmRaw = bmP.getString(key, "") ?: ""
        val bmNew = if (EpubCore.available) try { rustCore.marksSplit(1, bmRaw, cur, off) } catch (e: Throwable) { null } else null
        if (bmNew != null) bmP.edit().putString(key, bmNew).apply()
        else bmSave(bmList().map { if (it.first == cur && it.second >= off) Triple(cur + 1, it.second - off, it.third) else it })
        val hlP = getSharedPreferences("hl", 0)
        val k0 = "hl_" + key + "_" + cur
        val raw = hlP.getString(k0, null) ?: return
        var keepS: String? = null; var movedS: String? = null
        if (EpubCore.available) try {
            rustCore.marksSplit(0, raw, cur, off)?.let { js ->
                val j = org.json.JSONObject(js)
                if (j.has("keep") && j.has("moved")) { keepS = j.getString("keep"); movedS = j.getString("moved") }
            }
        } catch (e: Throwable) { }
        if (keepS == null || movedS == null) {   // cadangan Kotlin
            val keep = ArrayList<String>(); val mv = ArrayList<String>()
            for (ln in raw.split("\n")) {
                val p = ln.split(":", limit = 3)
                val st = p.getOrNull(0)?.toIntOrNull(); val en = p.getOrNull(1)?.toIntOrNull()
                if (p.size < 3 || st == null || en == null) continue
                if (st >= off) mv.add("${st - off}:${en - off}:${p[2]}") else keep.add(ln)
            }
            keepS = keep.joinToString("\n"); movedS = mv.joinToString("\n")
        }
        val ed = hlP.edit()
        if (keepS.isNullOrEmpty()) ed.remove(k0) else ed.putString(k0, keepS)
        if (!movedS.isNullOrEmpty()) ed.putString("hl_" + key + "_" + (cur + 1), movedS)
        ed.apply()
    }

    private fun remapMarks(rule: MarkRule) {
        val u = currentUri ?: return
        if (!epub) return
        val key = keyOf(u); val pre = "hl_" + key + "_"
        readCh = readCh.mapNotNull { val n = ruleMap(rule, it); if (n < 0) null else n }.toHashSet()
        val bmP = getSharedPreferences("bm", 0); val hlP = getSharedPreferences("hl", 0)
        if (bmSnap == null) {
            val snap = HashMap<String, String>()
            bmP.getString(key, null)?.let { snap["bm"] = it }
            for ((k, v) in hlP.all) if (k.startsWith(pre) && v is String) snap[k] = v
            bmSnap = key to snap
        }
        var bmDone = false
        if (EpubCore.available) try {   // utama: modul Rust (marks::bm_remap)
            val raw0 = bmP.getString(key, "") ?: ""
            rustCore.marksRemap(raw0, rule.kind, rule.a, rule.b, rule.table)?.let { bmP.edit().putString(key, it).apply(); bmDone = true }
        } catch (e: Throwable) { }
        if (!bmDone) bmSave(bmList().mapNotNull { b -> val n = ruleMap(rule, b.first); if (n < 0) null else Triple(n, b.second, b.third) })
        val moved = HashMap<Int, String>()
        val ed = hlP.edit()
        for ((k, v) in hlP.all) {
            if (!k.startsWith(pre) || v !is String) continue
            val ch = k.removePrefix(pre).toIntOrNull() ?: continue
            ed.remove(k)
            val n = ruleMap(rule, ch); if (n >= 0) moved[n] = v
        }
        for ((n, v) in moved) ed.putString(pre + n, v)   // penghapusan dijalankan lebih dulu daripada put pada satu editor
        ed.apply()
    }

    private fun restoreMarks() {
        val sn = bmSnap ?: return
        bmSnap = null
        val key = sn.first; val pre = "hl_" + key + "_"
        val e1 = getSharedPreferences("bm", 0).edit()
        val old = sn.second["bm"]
        if (old != null) e1.putString(key, old) else e1.remove(key)
        e1.apply()
        val hlP = getSharedPreferences("hl", 0); val e2 = hlP.edit()
        for (k in hlP.all.keys) if (k.startsWith(pre)) e2.remove(k)
        for ((k, v) in sn.second) if (k != "bm") e2.putString(k, v)
        e2.apply()
    }

    /** "Simpan sebagai" file baru: tanda yang sudah disesuaikan pindah ke file baru, file lama kembali seperti semula. */
    private fun marksToNewFile(newUri: Uri) {
        val sn = bmSnap ?: return
        val oldKey = sn.first; val nk = keyOf(newUri)
        val bmP = getSharedPreferences("bm", 0); val hlP = getSharedPreferences("hl", 0)
        val e1 = bmP.edit()
        val cur = bmP.getString(oldKey, null)
        if (cur != null) e1.putString(nk, cur) else e1.remove(nk)
        e1.apply()
        val e2 = hlP.edit(); val pre = "hl_" + oldKey + "_"
        for ((k, v) in hlP.all) if (k.startsWith(pre) && v is String) e2.putString("hl_" + nk + "_" + k.removePrefix(pre), v)
        e2.apply()
        restoreMarks()
    }

    // ---------- metadata buku: judul, penulis, bahasa ----------
    /** Judul, penulis (digabung ", "), dan bahasa dari OPF: dibaca modul Rust. */
    private fun metaCore(xml: String): Triple<String, String, String> = try {
        val j = org.json.JSONObject(htmlCore.metaCoreRead(xml) ?: "{}")
        Triple(j.optString("title"), j.optString("creator"), j.optString("language"))
    } catch (e: Throwable) { Triple("", "", "") }

    private fun metaDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (!EpubCore.available) { toast("Modul EPUB tidak ada di APK ini"); return }
        val opf = epubOpf() ?: run { toast("File OPF tidak ditemukan"); return }
        val xml = opf.readText()
        val mc = metaCore(xml)
        val eT = metaField("Judul", mc.first)
        val eA = metaField("Penulis (boleh kosong)", mc.second)
        val eL = metaField(Lang.t("Kode bahasa, mis. id, en, ja", "Language code, e.g. id, en, ja"), mc.third)
        val ex0 = BookMeta.read(xml)
        val eD = EditText(this).field().apply {
            setText(ex0.description); hint = "Deskripsi / sinopsis"; minLines = 3; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val eP = metaField(Lang.t("Penerbit", "Publisher"), ex0.publisher)
        val eS = metaField(Lang.t("Nama seri", "Series name"), ex0.series)
        val eN = metaField("Nomor seri, mis. 1 atau 2.5", ex0.seriesIndex).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val eDt = metaField("Tanggal terbit: 2024, 2024-05, atau 2024-05-17", ex0.date)
        fun lbl(t: String) = TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); setPadding(0, dp(12), 0, 0) }
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (c in listOf("id", "en", "ms", "ja", "zh", "ko")) {
                addView(TextView(this@MainActivity).apply {
                    text = c; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); setPadding(dp(12), dp(6), dp(12), dp(6)); Ed.chip(this, sch)
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(4), dp(8), dp(4)) }
                    setOnClickListener { eL.setText(c); eL.setSelection(c.length) }
                })
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(lbl("Judul")); addView(eT, LinearLayout.LayoutParams(-1, -2))
            addView(lbl("Penulis")); addView(eA, LinearLayout.LayoutParams(-1, -2))
            addView(lbl(Lang.t("Bahasa", "Language"))); addView(eL, LinearLayout.LayoutParams(-1, -2))
            addView(chips, LinearLayout.LayoutParams(-2, -2))
            addView(lbl("Deskripsi")); addView(eD, LinearLayout.LayoutParams(-1, -2))
            addView(lbl(Lang.t("Penerbit", "Publisher"))); addView(eP, LinearLayout.LayoutParams(-1, -2))
            addView(lbl("Seri")); addView(eS, LinearLayout.LayoutParams(-1, -2))
            addView(lbl(Lang.t("Nomor seri", "Series number"))); addView(eN, LinearLayout.LayoutParams(-1, -2))
            addView(lbl(Lang.t("Tanggal terbit", "Publication date"))); addView(eDt, LinearLayout.LayoutParams(-1, -2))
        }
        val d = FBuilder(this) { pal() }.setTitle("Metadata buku").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Simpan", null).setNegativeButton("Batal", null).create()
        d.show(); Lang.watchDialog(d)
        // tombol Simpan diambil alih supaya dialog tetap terbuka bila isian belum valid
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = eT.text.toString().trim(); val a = eA.text.toString().trim(); val l = eL.text.toString().trim()
            when {
                t.isEmpty() -> toast("Judul tidak boleh kosong")
                !BookMeta.validLang(l) -> toast("Kode bahasa tidak valid (contoh: id, en, ja, zh-TW)")
                !BookMeta.validIndex(eN.text.toString().trim()) -> toast("Nomor seri harus angka, mis. 1 atau 2.5")
                eN.text.toString().trim().isNotEmpty() && eS.text.toString().trim().isEmpty() -> toast("Isi nama seri dulu")
                !BookMeta.validDate(eDt.text.toString().trim()) -> toast("Tanggal tidak valid (contoh: 2024, 2024-05, 2024-05-17)")
                else -> {
                    val ex1 = ExtraMeta(eD.text.toString().trim(), eP.text.toString().trim(), eS.text.toString().trim(), eN.text.toString().trim(), eDt.text.toString().trim())
                    if (applyMeta(t, a, l, ex1, ex0)) d.dismiss()
                }
            }
        }
    }

    private fun metaField(h: String, v: String) = EditText(this).field().apply { setText(v); setSingleLine(); hint = h; setSelection(text.length) }

    private fun applyMeta(title: String, author: String, lang: String, exNew: ExtraMeta, exOld: ExtraMeta): Boolean {
        val opf = epubOpf() ?: run { toast("File OPF tidak ditemukan"); return false }
        val old = opf.readText()
        var x = try { htmlCore.metaCoreWrite(old, title, author, lang) } catch (e: Throwable) { null } ?: run { toast("Metadata gagal disimpan (modul EPUB)"); return false }
        x = BookMeta.write(x, exNew, exOld) ?: run { toast("Metadata lanjutan gagal disimpan"); return false }
        if (x != old && !old.contains("xmlns:dc")) { toast("OPF tidak mendeklarasikan namespace dc; metadata tidak diubah"); return false }
        // NCX (EPUB 2) menyimpan salinan judul/penulis sendiri
        val ncxF = tocFiles(opf, x).second
        var ncxNew: String? = null
        if (ncxF != null) {
            val n0 = ncxF.readText()
            val n = try { htmlCore.ncxSync(n0, title, author) } catch (e: Throwable) { null } ?: n0
            if (n != n0 && xmlProblem(n) == null) ncxNew = n
        }
        if (x == old && ncxNew == null) { toast("Tidak ada perubahan"); return true }
        val bad = xmlProblem(x)
        if (bad != null) { toast("Metadata tidak disimpan: " + shortProblem(bad)); return false }
        if (x != old) opf.writeText(x)
        if (ncxNew != null) ncxF!!.writeText(ncxNew)
        epubDirty = true; setTitle2()
        toast("Metadata diubah. Tersimpan ke file saat kamu menyimpan.")
        return true
    }

    // ---------- susun ulang bab dengan geser ----------
    // Yang digeser adalah entri tingkat-atas daftar isi; sub-bab ikut pindah bersama induknya.
    // Bab yang tidak tercantum di daftar isi ikut entri di atasnya; bab sebelum entri pertama (mis. sampul) tetap di depan.
    private class TocTop(val label: String, val ch: Int, val kids: Int)
    private class TopList(val items: List<TocTop>, val synthetic: Boolean)
    private class SortVH(v: View, val num: TextView, val name: TextView, val handle: ImageView) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)

    private fun topEntries(): Pair<TopList?, String> {
        val opf = epubOpf() ?: return null to "File OPF tidak ditemukan"
        if (chapters.map { cp(it) }.toSet().size != chapters.size) return null to Lang.t("Ada bab yang muncul dua kali di urutan baca; tidak bisa disusun dari editor", "A chapter appears twice in the reading order; it can't be reordered from the editor")
        var synthetic = false
        var problem = 0
        var items: List<TocTop>? = null
        val rj = rustTocJson("list", opf) { }   // modul Rust: daftar entri + pemeriksaan (tocedit::list / toc_problem)
        if (rj != null) try {
            synthetic = rj.getBoolean("synthetic")
            problem = rj.optInt("problem", 0)
            val arr = rj.getJSONArray("items")
            items = if (synthetic) chapters.indices.map { TocTop(Lang.t("Bab ${it + 1}", "Chapter ${it + 1}"), it, 0) }
                    else (0 until arr.length()).map { val o = arr.getJSONObject(it); TocTop(o.getString("label"), o.getInt("ch"), o.getInt("kids")) }
        } catch (e: Throwable) { items = null }
        if (items == null) return null to Lang.t("Daftar isi tidak bisa dibaca (modul EPUB tidak tersedia)", "Contents can't be read (EPUB module unavailable)")
        val list = items
        if (problem == 1) return null to Lang.t("Ada entri daftar isi yang tidak menunjuk ke bab mana pun. Perbaiki dulu lewat Alat EPUB.", "Some contents entries don't point to any chapter. Fix them with EPUB tools first.")
        if (problem == 2) return null to Lang.t("Beberapa entri daftar isi menunjuk ke bab yang sama (mis. beberapa judul dalam satu file), jadi tidak bisa disusun dari editor.", "Several contents entries point to the same chapter (e.g. several titles in one file), so it can't be reordered from the editor.")
        return TopList(list, synthetic) to ""
    }

    private fun reorderDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (chapters.size < 2) { toast("Buku hanya punya satu bab"); return }
        val (res, why) = topEntries()
        if (res == null) { toast(why); return }
        if (res.items.size < 2) { toast("Hanya ada satu entri"); return }
        val orig = res.items
        val items = orig.toMutableList()
        val rv = FastScrollRecycler(this)
        rv.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        lateinit var ith: androidx.recyclerview.widget.ItemTouchHelper
        val ad = object : androidx.recyclerview.widget.RecyclerView.Adapter<SortVH>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): SortVH {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56); setPadding(dp(16), 0, dp(4), 0)
                    Ed.row(this, sch)
                    layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, -2)
                }
                val num = TextView(this@MainActivity).apply { M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); minWidth = dp(32) }
                val name = TextView(this@MainActivity).apply { M3.Type.apply(this, M3.Type.R.BodyLarge, sch.onSurface); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                val h = ImageView(this@MainActivity).apply { setIcon(this, "drag"); setPadding(dp(14), dp(14), dp(14), dp(14)); layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)) }
                row.addView(num); row.addView(name, LinearLayout.LayoutParams(0, -2, 1f)); row.addView(h)
                val vh = SortVH(row, num, name, h)
                h.setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_DOWN) ith.startDrag(vh); false }
                return vh
            }
            override fun onBindViewHolder(holder: SortVH, position: Int) {
                val e = items[position]
                holder.num.text = "${position + 1}"
                holder.name.text = e.label + if (e.kids > 0) Lang.t("  (+${e.kids} sub-bab)", "  (+${e.kids} subchapters)") else ""
            }
        }
        val cb = object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) {
            override fun onMove(r: androidx.recyclerview.widget.RecyclerView, a: androidx.recyclerview.widget.RecyclerView.ViewHolder,
                                b: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                val i = a.bindingAdapterPosition; val j = b.bindingAdapterPosition
                if (i < 0 || j < 0) return false
                items.add(j, items.removeAt(i)); ad.notifyItemMoved(i, j); return true
            }
            override fun onSwiped(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, dir: Int) {}
            override fun isLongPressDragEnabled() = false
            override fun onSelectedChanged(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == androidx.recyclerview.widget.ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.alpha = 0.6f
            }
            override fun clearView(r: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder) {
                super.clearView(r, vh); vh.itemView.alpha = 1f
                r.post { ad.notifyItemRangeChanged(0, items.size) }   // perbarui nomor urut
            }
        }
        ith = androidx.recyclerview.widget.ItemTouchHelper(cb)
        rv.adapter = ad
        ith.attachToRecyclerView(rv)
        val head = TextView(this).apply {
            text = "Susun ulang: tahan ikon di kanan, lalu geser"; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant)
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(head, LinearLayout.LayoutParams(-1, -2))
            addView(rv, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.55f).toInt()))
        }
        val d = FBuilder(this) { pal() }.setView(box)
            .setPositiveButton("Terapkan") { _, _ ->
                if (items.indices.all { items[it] === orig[it] }) toast("Urutan tidak berubah") else applyReorder(orig, items)
            }
            .setNegativeButton("Batal", null).create()
        d.show(); Lang.watchDialog(d)
    }

    private fun applyReorder(orig: List<TocTop>, neu: List<TocTop>) {
        val opf = epubOpf() ?: return
        pushUndo("Susun ulang bab")
        if (dirty && shownIdx in chapters.indices) { chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])) }
        dirty = false
        val curFile = chapters.getOrNull(chIdx)
        // 1. urutan baca baru dihitung modul Rust (tocedit::reorder_seq): tiap entri membawa bab-babnya sampai entri berikutnya
        val pj = rustTocJson("plan", opf) { put("orig", org.json.JSONArray(orig.map { it.ch })); put("key_order", org.json.JSONArray(neu.map { it.ch })) }
        if (pj == null) { toast("Gagal menyusun ulang: modul EPUB tidak tersedia"); return }
        if (!pj.optBoolean("ok", false)) { toast("Urutan tidak konsisten; tidak ada yang diubah"); return }
        val sa = pj.getJSONArray("seq")
        val seq = (0 until sa.length()).map { sa.getInt(it) }
        // 2+3. spine OPF + daftar isi lewat modul Rust (semua dihitung dulu, baru ditulis)
        val rr = rustTocJson("reorder", opf) { put("seq", org.json.JSONArray(seq)); put("key_order", org.json.JSONArray(neu.map { it.ch })) }
        if (rr == null) { toast("Gagal menyusun ulang: modul EPUB tidak tersedia"); return }
        epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++
        if (!refreshStructure()) { toast("Struktur EPUB bermasalah setelah disusun ulang; jangan simpan, buka ulang file"); return }
        val newPos = IntArray(seq.size); seq.forEachIndexed { pos, old -> newPos[old] = pos }
        remapMarks(MarkRule(2, table = newPos))
        chIdx = (curFile?.let { f -> chapters.indexOfFirst { cp(it) == cp(f) } } ?: 0).coerceAtLeast(0)
        shownIdx = -1
        loadChapter(chIdx); setTitle2(); toast("Urutan bab diubah. Tersimpan ke file saat kamu menyimpan.")
    }

    // ---------- ganti sampul dari editor ----------
    private val pickCover = registerForActivityResult(ActivityResultContracts.GetContent()) { u ->
        if (u != null) {
            val b = try { contentResolver.openInputStream(u)?.use { it.readBytes() } } catch (e: Exception) { null }
            if (b != null && b.isNotEmpty()) coverAction("file", b) else toast("Gambar tidak bisa dibaca")
        }
    }

    private fun coverDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        FBuilder(this) { pal() }.setTitle("Ganti sampul")
            .setItems(arrayOf("Pilih gambar dari galeri…", "Pilih dari gambar di buku (nomor)…", "Buat sampul teks (judul + penulis)", "Pilih acak dari gambar buku", "Hapus sampul")) { _, w ->
                when (w) {
                    0 -> pickCover.launch("image/*")
                    1 -> coverPickDialog()
                    2 -> coverTextAction()
                    3 -> coverAction("acak", null)
                    else -> coverAction("hapus", null)
                }
            }
            .setNegativeButton("Batal", null).show()
    }

    /** Kemas folder kerja jadi EPUB di [out]: lewat Rust (langsung dari disk) bila ada, kalau tidak (atau gagal) versi Kotlin. */
    /**
     * Gambar yang disisipkan lewat editor berupa data URI di dalam bab. Ubah jadi file sungguhan
     * (OEBPS/images/edit_xxxx.ext + entri manifest), supaya muncul di "Gambar di buku" (Alat EPUB)
     * dan bisa diganti / dihapus / dipakai sebagai sampul. Dipanggil sebelum EPUB di-zip.
     */
    private fun externalizeDataImages(dir: java.io.File) {
        // seluruhnya dikerjakan modul Rust (cepat, tanpa alokasi besar di Java)
        try {
            val n = htmlCore.externalizeImages(dir.absolutePath)
            if (n > 0) chCache.clear()
        } catch (e: Throwable) { }
    }

    private fun zipEpubTo(out: java.io.File) {
        val dir = java.io.File(cacheDir, "epub")
        externalizeDataImages(dir)
        val ok = try { EpubCore().zipDir(dir.path, out.path) } catch (e: Throwable) { false }
        if (!ok) throw java.io.IOException(Lang.t("Gagal mengemas EPUB (modul Rust)", "Couldn't package the EPUB (Rust module)"))
    }

    private fun zipEpubBytes(): ByteArray {
        val tmp = java.io.File(cacheDir, "zip.tmp")
        try { zipEpubTo(tmp); return tmp.readBytes() } finally { tmp.delete() }
    }

    /** Daftar gambar di dalam buku (nomor sama dengan "Gambar di buku" di Alat EPUB); ketuk salah satu untuk jadi sampul. */
    private fun coverPickDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (!EpubCore.available) { toast("Modul EPUB tidak ada di APK ini"); return }
        if (dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
        toast("Membaca gambar buku…")
        thread {
            val core = EpubCore()
            val bytes: ByteArray? = try { zipEpubBytes() } catch (e: Throwable) { null }
            val js: String? = if (bytes == null) null else try { core.images(bytes) } catch (e: Throwable) { null }
            val msg: String = try { core.lastMessage() ?: "" } catch (e: Throwable) { "" }
            runOnUiThread {
                if (js == null) { toast(Lang.t("Gagal membaca gambar: $msg", "Couldn't read image: $msg")); return@runOnUiThread }
                val arr = try { org.json.JSONArray(js) } catch (e: Throwable) { null }
                if (arr == null || arr.length() == 0) { toast("Buku ini belum punya gambar. Pilih dari galeri atau buat sampul teks."); return@runOnUiThread }
                showCoverGrid(arr)
            }
        }
    }

    private fun coverThumb(uri: String): android.graphics.Bitmap? {
        if (!uri.startsWith("data:")) return null
        return try {
            val b = Base64.decode(uri.substringAfter(','), Base64.DEFAULT)
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
            if (o.outWidth <= 0) return null
            var sm = 1; while (o.outWidth / (sm * 2) >= 360) sm *= 2
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sm })
        } catch (e: Throwable) { null }
    }

    private fun showCoverGrid(a: org.json.JSONArray) {
        var dialog: AlertDialog? = null
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        var row: LinearLayout? = null
        for (i in 0 until a.length()) {
            if (i % 3 == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; box.addView(row) }
            val o = a.getJSONObject(i)
            val no = o.optInt("no")
            val isCur = o.optBoolean("cover", false)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(6), dp(6), dp(6), dp(8))
                background = android.graphics.drawable.ColorDrawable(sch.surfaceContainerHighest)
                if (isCur) setOnClickListener { toast("Gambar ini sudah jadi sampul saat ini") }
                else setOnClickListener { dialog?.dismiss(); coverAction("nomor:$no", null) }
            }
            val bmp = coverThumb(o.optString("thumb"))
            if (bmp != null) cell.addView(ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP; layoutParams = LinearLayout.LayoutParams(-1, dp(110)) })
            else cell.addView(TextView(this).apply { text = o.optString("mime").substringAfter('/'); gravity = Gravity.CENTER; setTextColor(sch.onSurfaceVariant); layoutParams = LinearLayout.LayoutParams(-1, dp(110)) })
            cell.addView(TextView(this).apply {
                text = if (isCur) "Sampul saat ini" else "No. $no"; M3.Type.apply(this, M3.Type.R.LabelLarge, if (isCur) sch.primary else sch.onSurface); gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0)
            })
            cell.addView(TextView(this).apply {
                text = "${o.optInt("w")}×${o.optInt("h")}"; M3.Type.apply(this, M3.Type.R.LabelSmall, sch.onSurfaceVariant); gravity = Gravity.CENTER
            })
            row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        val rest = a.length() % 3
        if (rest != 0) for (k in rest until 3) row!!.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        val d = FBuilder(this) { pal() }.setTitle(Lang.t("Pilih gambar sampul (${(0 until a.length()).count { !a.getJSONObject(it).optBoolean("cover", false) }} gambar)", "Choose cover image (${(0 until a.length()).count { !a.getJSONObject(it).optBoolean("cover", false) }} images)"))
            .setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setNegativeButton("Batal", null).create()
        dialog = d
        d.show(); Lang.watchDialog(d)
    }

    /** Sampul teks (judul + penulis) digambar jadi PNG 1200x1800 dengan desain yang sama seperti versi SVG, lalu dipasang lewat Rust (mode buat_png). */
    private fun coverTextAction() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        val xml = try { epubOpf()?.readText().orEmpty() } catch (e: Throwable) { "" }
        val mc = metaCore(xml)
        val title = mc.first.ifBlank { currentName.substringBeforeLast('.') }
        val author = mc.second
        val png = try { makeTextCoverPng(title, author) } catch (e: Throwable) { null }
        if (png == null) { toast("Gagal membuat gambar sampul"); return }
        coverAction("buat_png", png)
    }

    private fun makeTextCoverPng(title: String, author: String): ByteArray {
        val pal = listOf(
            arrayOf("#1f3a5f", "#3d6a9e", "#f2c94c"), arrayOf("#4a1f3d", "#8c3b6e", "#f7d6e0"),
            arrayOf("#1d4d3a", "#3b8b6a", "#f4e3a1"), arrayOf("#4b2e1a", "#9a5b2e", "#f6e3c4"),
            arrayOf("#2b2d6e", "#5a5fd0", "#fbd5ff"), arrayOf("#5a1e1e", "#b04444", "#ffe0c2"),
            arrayOf("#1c4a52", "#2f8f9d", "#e8f6f3"), arrayOf("#2e2e2e", "#6b6b6b", "#f0e6d2")
        )
        val t = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "Tanpa Judul" }
        var h = 2166136261L; var i = 0
        while (i < t.length) { val cp = t.codePointAt(i); i += Character.charCount(cp); h = ((h xor cp.toLong()) * 16777619L) and 0xFFFFFFFFL }
        val c = pal[(h % 8).toInt()].map { Color.parseColor(it) }
        val W = 1200; val H = 1800
        val bmp = android.graphics.Bitmap.createBitmap(W, H, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, H.toFloat(), c[0], c[1], android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        p.shader = null
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.argb(15, 255, 255, 255); cv.drawCircle(1120f, 140f, 380f, p)
        p.color = Color.argb(13, 255, 255, 255); cv.drawCircle(70f, 1720f, 460f, p)
        p.style = android.graphics.Paint.Style.STROKE
        p.color = Color.argb(191, Color.red(c[2]), Color.green(c[2]), Color.blue(c[2])); p.strokeWidth = 4f
        cv.drawRect(60f, 60f, 1140f, 1740f, p)
        p.color = Color.argb(115, Color.red(c[2]), Color.green(c[2]), Color.blue(c[2])); p.strokeWidth = 2f
        cv.drawRect(86f, 86f, 1114f, 1714f, p)
        // judul: ukuran font turun sampai muat, maksimal 12 baris
        val tp = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD)
        }
        var fz = 130f
        fun build(): android.text.StaticLayout {
            tp.textSize = fz
            return android.text.StaticLayout.Builder.obtain(t, 0, t.length, tp, 920)
                .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.1f)
                .setMaxLines(12).setEllipsize(TextUtils.TruncateAt.END).build()
        }
        var lay = build()
        while (lay.height > 820 && fz > 52f) { fz -= 6f; lay = build() }
        val top = 780f - lay.height / 2f
        cv.save(); cv.translate((W - 920) / 2f, top); lay.draw(cv); cv.restore()
        p.style = android.graphics.Paint.Style.FILL; p.color = c[2]
        cv.drawRect(480f, top - 55f, 720f, top - 51f, p)
        cv.drawRect(480f, top + lay.height + 51f, 720f, top + lay.height + 55f, p)
        val a = author.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (a.isNotEmpty()) {
            val shown = if (a.length > 40) a.take(39) + "…" else a
            val ap = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = c[2]; textSize = 58f; typeface = android.graphics.Typeface.SERIF; textAlign = android.graphics.Paint.Align.CENTER
            }
            cv.drawText(shown, 600f, 1560f, ap)
        }
        val bos = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    private fun coverAction(mode: String, img: ByteArray?) {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (!EpubCore.available) { toast("Modul EPUB tidak ada di APK ini"); return }
        if (dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
        val keep = chIdx
        val before = chapters.size
        Ed.toast(this, "Memproses sampul…", sch, 150, false, 0xFFD9E6FF.toInt(), 0xFF0F2A55.toInt())   // biru muda = sedang diproses
        thread {
            val core = EpubCore()
            val bytes: ByteArray? = try { zipEpubBytes() } catch (e: Throwable) { null }
            val out: ByteArray? = if (bytes == null) null else try { core.setCover(bytes, mode, img ?: ByteArray(0)) } catch (e: Throwable) { null }
            val msg: String = try { core.lastMessage() ?: "" } catch (e: Throwable) { "" }
            runOnUiThread {
                if (out == null) { toast(Lang.t("Gagal: $msg", "Failed: $msg")); return@runOnUiThread }
                // tidak ada yang berubah (mis. hapus sampul padahal tidak ada): jangan muat ulang dan jangan minta simpan
                if (msg.contains(Lang.t("tidak ada yang diubah", "nothing changed")) || msg.contains(Lang.t("tidak dibuat ulang", "not rebuilt"))) { toast(msg); return@runOnUiThread }
                try {
                    val tmp = java.io.File(cacheDir, "cover.tmp.epub")
                    tmp.writeBytes(out)
                    openEpub(Uri.fromFile(tmp))
                    tmp.delete()
                    epubDirty = true
                    val shift = chapters.size - before
                    loadChapter((keep + shift).coerceIn(0, chapters.size - 1))
                    setTitle2()
                    // hasil ditampilkan sebagai snackbar M3: baris pertama ringkasan, baris kedua keterangan, tombol Simpan langsung menyimpan EPUB
                    val parts = msg.ifBlank { "Sampul diperbarui" }.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                    fun cap(x: String) = x.replaceFirstChar { c -> c.uppercase() }
                    Ed.snack(this, cap(parts.first()), parts.drop(1).joinToString(" · ") { cap(it) }, "Simpan", { save() }, sch, 150, 0xFFFFE9A8.toInt(), 0xFF3A2F00.toInt(), 0xFF6B4F00.toInt())   // latar kuning lembut, teks cokelat tua
                } catch (e: Exception) { toast(Lang.t("Gagal memuat hasil: ${e.message}", "Couldn't load result: ${e.message}")) }
            }
        }
    }

    // ---------- simpan ----------
    private fun hasRich(): Boolean {
        val t = editor.text; val n = t.length
        return t.getSpans(0, n, ImageSpan::class.java).isNotEmpty() || t.getSpans(0, n, StyleSpan::class.java).isNotEmpty() || t.getSpans(0, n, URLSpan::class.java).isNotEmpty() ||
            t.getSpans(0, n, UnderlineSpan::class.java).isNotEmpty() || t.getSpans(0, n, AlignmentSpan::class.java).isNotEmpty() || t.getSpans(0, n, StrikethroughSpan::class.java).isNotEmpty() ||
            t.getSpans(0, n, RelativeSizeSpan::class.java).any { !isGapSpan(it) }
    }

    /** Tombol simpan di navbar: tanya dulu, jelaskan apa yang akan terjadi. */
    private fun askSave() {
        if (homeScroll.visibility == View.VISIBLE || !epub || textScroll.visibility != View.VISIBLE) return
        // berkas baru atau hasil konversi belum punya file EPUB sendiri: hanya bisa "Simpan sebagai"
        val canOverwrite = currentUri != null && !convertedDoc
        val msg = if (canOverwrite) Lang.t("Timpa file \"$currentName\", atau simpan sebagai file baru?", "Overwrite \"$currentName\", or save as a new file?") else "Kamu akan diminta memilih nama dan tempat menyimpan."
        val d = FBuilder(this) { pal() }.setTitle("Simpan cerita").setMessage(msg)
            .setPositiveButton(if (canOverwrite) "Simpan" else "Simpan sebagai…") { _, _ -> if (canOverwrite) save() else menuAction(3) }
            .setNegativeButton("Batal", null)
        if (canOverwrite) d.setNeutralButton("Simpan sebagai…") { _, _ -> menuAction(3) }
        d.show(); Lang.watchDialog(d)
    }

    private fun save() {
        if (convertedDoc) return
        if (homeScroll.visibility == View.VISIBLE || !epub || textScroll.visibility != View.VISIBLE) return
        val uri = currentUri
        if (uri == null) { saveAs.launch(if (convertedDoc) currentName.substringBeforeLast('.') + ".epub" else currentName); return }
        writeTo(uri, false)
    }


    // ======================= cadangan, draf, periksa EPUB, posisi baca =======================
    private fun keyOf(uri: Uri?): String = if (uri == null) "baru" else Integer.toHexString(uri.toString().hashCode())
    private fun cp(f: java.io.File): String = try { f.canonicalPath } catch (e: Exception) { f.path }
    private fun stamp(ms: Long): String = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

    // --- 1. cadangan otomatis sebelum file asli ditimpa (maks. 3 per file, paling sering tiap 10 menit)
    private fun backupBeforeWrite(uri: Uri) {
        try {
            val now = System.currentTimeMillis(); val key = keyOf(uri)
            if (key == backupKey && now - lastBackup < 10 * 60_000L) return
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (bytes.isEmpty()) return
            val dir = java.io.File(filesDir, "cadangan"); dir.mkdirs()
            val nm = currentName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            java.io.File(dir, key + "_" + now + "_" + nm).writeBytes(bytes)
            dir.listFiles { f -> f.name.startsWith(key + "_") }
                ?.sortedByDescending { it.name.split('_').getOrNull(1)?.toLongOrNull() ?: 0L }
                ?.drop(3)?.forEach { it.delete() }
            backupKey = key; lastBackup = now
        } catch (e: Throwable) { }
    }

    private fun backupDialog() {
        val u = currentUri ?: return toast("File belum punya lokasi")
        val key = keyOf(u)
        val list = (java.io.File(filesDir, "cadangan").listFiles { f -> f.name.startsWith(key + "_") } ?: emptyArray<java.io.File>())
            .sortedByDescending { it.name.split('_').getOrNull(1)?.toLongOrNull() ?: 0L }
        if (list.isEmpty()) { toast("Belum ada cadangan untuk file ini"); return }
        val labels = list.map { stamp(it.name.split('_').getOrNull(1)?.toLongOrNull() ?: it.lastModified()) + " • " + (it.length() / 1024) + " KB" }.toTypedArray()
        FBuilder(this) { pal() }.setTitle("Cadangan (versi sebelum ditimpa)")
            .setItems(labels) { _, w ->
                FBuilder(this) { pal() }.setTitle("Pulihkan cadangan ini?")
                    .setMessage("Isi file sekarang akan diganti dengan cadangan " + labels[w] + ".")
                    .setPositiveButton("Pulihkan") { _, _ ->
                        try {
                            openOut(u).use { it.write(list[w].readBytes()) }
                            dirty = false; epubDirty = false; clearDraft(u); openUri(u); toast("Dipulihkan")
                        } catch (e: Throwable) { toast("Gagal memulihkan: " + (e.message ?: e.javaClass.simpleName)) }
                    }.setNegativeButton("Batal", null).show()
            }.setNegativeButton("Tutup", null).show()
    }

    // --- 6. pemulihan draf (perubahan yang belum disimpan, ditulis otomatis 3 detik setelah berhenti mengetik)
    private fun draftDirOf(uri: Uri?) = java.io.File(filesDir, "draf/" + keyOf(uri))
    private fun clearDraft(uri: Uri?) { try { draftDirOf(uri).deleteRecursively() } catch (e: Throwable) { } }

    private fun saveDraftChapter(f: java.io.File, text: String) {
        try {
            val dir = draftDirOf(currentUri); dir.mkdirs()
            val rel = f.relativeTo(java.io.File(cacheDir, "epub")).path.replace('\\', '/')
            java.io.File(dir, Uri.encode(rel)).writeText(text)
        } catch (e: Throwable) { }
    }

    private val draftTick = Runnable {
        try {
            if (!dirty) return@Runnable
            if (epub) {
                if (shownIdx in chapters.indices) { saveDraftChapter(chapters[shownIdx], xhtml()); touched.add(cp(chapters[shownIdx])) }
            }
        } catch (e: Throwable) { }
    }

    private fun offerDraft(uri: Uri) {
        val dir = draftDirOf(uri)
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.isEmpty()) return
        if (!epub || files.any { it.name == "text.txt" }) return   // draf teks lama (versi sebelumnya) diabaikan
        FBuilder(this) { pal() }.setTitle("Draf belum tersimpan ditemukan")
            .setMessage("Ada perubahan yang belum sempat disimpan (" + stamp(files.maxOf { it.lastModified() }) + "). Pulihkan?")
            .setPositiveButton("Pulihkan") { _, _ -> restoreDraft(files) }
            .setNegativeButton("Buang") { _, _ -> dir.deleteRecursively() }
            .setNeutralButton("Nanti", null).show()
    }

    private fun restoreDraft(files: List<java.io.File>) {
        try {
            if (epub) {
                val dir = java.io.File(cacheDir, "epub"); val root = cp(dir) + java.io.File.separator
                for (f in files) {
                    val t = java.io.File(dir, Uri.decode(f.name))
                    if (!cp(t).startsWith(root)) continue
                    t.parentFile?.mkdirs(); t.writeText(f.readText()); touched.add(cp(t))
                }
                epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++; loadChapter(chIdx, true)
            }
            setTitle2(); toast("Draf dipulihkan")
        } catch (e: Throwable) { toast("Gagal memulihkan draf") }
    }

    // --- 4. periksa EPUB sebelum simpan (bab yang diubah harus XML yang rapi)
    private fun xmlProblem(s: String): String? = try {
        val p = android.util.Xml.newPullParser()
        p.setInput(java.io.StringReader(s))
        while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) { }
        null
    } catch (e: Exception) { e.message ?: Lang.t("XML tidak valid", "Invalid XML") }

    private fun shortProblem(p: String): String {
        val line = Regex("@(\\d+):").find(p)?.groupValues?.get(1)
        return p.substringBefore(" (position").take(90) + (if (line != null) " (baris $line)" else "")
    }


    // perbaikan sederhana: entitas bernama -> angka, & telanjang, tag penutup tanpa pembuka dibuang,
    // tag yang belum ditutup ditutup, tag kosong HTML (br, img, ...) dijadikan self-closing
    private fun fixXhtml(src: String): String {
        if (EpubCore.available) try { htmlCore.fixXhtml(src)?.let { return it } } catch (e: Throwable) { }
        return src
    }

    private fun checkEpubThen(next: () -> Unit) {
        if (dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx]))
            chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
        val bad = ArrayList<Pair<java.io.File, String>>()
        for (f in chapters) if (cp(f) in touched) { val p = xmlProblem(f.readText()); if (p != null) bad.add(f to p) }
        if (bad.isEmpty()) { next(); return }
        val msg = bad.take(4).joinToString("\n\n") { Lang.t("• Bab ", "• Chapter ") + (chapters.indexOf(it.first) + 1) + ": " + shortProblem(it.second) }
        FBuilder(this) { pal() }.setTitle("Periksa EPUB: ada masalah")
            .setMessage(msg + "\n\nPerbaiki otomatis (tutup/buang tag yang rusak) lalu simpan?")
            .setPositiveButton("Perbaiki & simpan") { _, _ ->
                // posisi baca dicatat dulu (sebelum teks diganti): bab dimuat ulang setelah diperbaiki
                val off = if (textScroll.visibility == View.VISIBLE) curOffset() else -1
                bad.forEach { it.first.writeText(fixXhtml(it.first.readText())) }
                chCache.clear(); chBusy.clear(); epubGen++
                next()
                if (off > 0) pendingOff = off
                loadChapter(chIdx, true)
            }
            .setNeutralButton("Simpan apa adanya") { _, _ -> next() }
            .setNegativeButton("Batal", null).show()
    }

    // --- 2. cari & ganti ke seluruh bab EPUB (regex atau teks biasa; hanya teks di antara tag, kata yang terpisah tag tidak ikut)
    private fun replaceInChapters(p: java.util.regex.Pattern, rep: String, dry: Boolean, samples: MutableList<String>?): Pair<Int, Int> {
        if (dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx]))
            chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
        var total = 0; var chs = 0
        if (!dry) lastChanged.clear()
        for ((ci, f) in chapters.withIndex()) {
            val src = f.readText()
            val bi = src.indexOf("<body", ignoreCase = true).let { if (it < 0) 0 else it }
            val head = src.substring(0, bi); val body = src.substring(bi)
            var n = 0
            val nb = Regex("(?s)>([^<]+)<").replace(body) { m ->
                val dec = ExportUtil.xmlDecode(m.groupValues[1])
                val mt = p.matcher(dec)
                val sb = StringBuffer()
                var c = 0
                var pe = 0
                while (mt.find()) {
                    c++
                    val before = sb.length
                    mt.appendReplacement(sb, rep)
                    if (samples != null && samples.size < 5) {
                        samples.add("«" + dec.substring(mt.start(), mt.end()).take(40) + "» → «" + sb.substring(before + (mt.start() - pe)).take(40) + "»")
                    }
                    pe = mt.end()
                }
                if (c == 0) m.value else { mt.appendTail(sb); n += c; ">" + ExportUtil.xmlEncode(sb.toString()) + "<" }
            }
            if (n > 0) {
                total += n; chs++
                if (!dry) { f.writeText(head + nb); touched.add(cp(f)); lastChanged[ci] = n }
            }
        }
        if (!dry && total > 0) {
            epubDirty = true; chCache.clear(); chBusy.clear(); epubGen++
            loadChapter(chIdx, true); setTitle2()
        }
        return total to chs
    }

    // ======================= progres baca =======================
    private var bmSnap: Pair<String, HashMap<String, String>>? = null   // salinan penanda/sorotan sebelum penyesuaian struktur (untuk dipulihkan bila tidak disimpan)
    private var readCh = HashSet<Int>()        // bab EPUB yang sudah dibaca (sampai ujung bab)
    private var chWords = IntArray(0)          // jumlah kata per bab (dihitung di latar belakang)

    private fun isCjk(c: Char): Boolean {
        val n = c.code
        return n in 0x3040..0x30FF || n in 0x3400..0x4DBF || n in 0x4E00..0x9FFF || n in 0xAC00..0xD7AF
    }

    /** Perkiraan jumlah kata dari HTML tanpa membuat Spanned (cepat). Huruf CJK dihitung 0,55 kata per huruf. */
    private fun wordCount(h: String): Int =
        if (EpubCore.available) try { htmlCore.wordCount(h).coerceAtLeast(0) } catch (e: Throwable) { 0 } else 0

    private fun computeWords() {
        val files = chapters.toList()
        val book = currentUri?.toString() ?: ""
        thread {
            // cache di disk: kunci = buku + nama dan ukuran tiap bab, jadi berubah otomatis bila isi atau susunan bab berubah
            val sig = book + "\n" + files.joinToString(";") { it.name + ":" + it.length() }
            val dir = java.io.File(cacheDir, "words").apply { mkdirs() }
            val cf = java.io.File(dir, Integer.toHexString(sig.hashCode()) + ".txt")
            var arr: IntArray? = try {
                val l = cf.readLines()
                if (l.size >= 2 && l[0] == Uri.encode(sig)) l[1].split(',').map { it.toInt() }.toIntArray().takeIf { it.size == files.size } else null
            } catch (e: Throwable) { null }
            if (arr == null) {
                arr = IntArray(files.size) { i -> try { wordCount(files[i].readText()) } catch (e: Throwable) { 0 } }
                try {
                    cf.writeText(Uri.encode(sig) + "\n" + arr.joinToString(","))
                    val all = dir.listFiles()
                    if (all != null && all.size > 150) all.sortedBy { it.lastModified() }.take(50).forEach { it.delete() }   // pangkas yang terlama
                } catch (e: Throwable) { }
            }
            val res = arr
            runOnUiThread { if (epub && files.size == chapters.size) { chWords = res; updateStatus() } }
        }
    }

    private fun curFrac(): Float {
        if (::colView.isInitialized && colView.visibility == View.VISIBLE) return colView.frac()
        val content = textScroll.getChildAt(0) ?: return 0f
        if (textScroll.height == 0 || content.height == 0) return 0f
        val range = content.height - textScroll.height
        if (range <= 0) return 1f
        return (textScroll.scrollY.toFloat() / range).coerceIn(0f, 1f)
    }

    /** Pecahan buku yang sudah dilewati (0..1), atau null bila tidak berlaku untuk tampilan ini. */
    private fun progressFrac(): Float? {
        if (restBusy || homeScroll.visibility == View.VISIBLE || textScroll.visibility != View.VISIBLE) return null
        if (epub) {
            if (chapters.isEmpty()) return null
            val ok = chWords.size == chapters.size
            val w = LongArray(chapters.size) { i -> if (ok) chWords[i].toLong().coerceAtLeast(1L) else chapters[i].length().coerceAtLeast(1L) }
            val total = w.sum().toDouble()
            var done = 0.0
            for (i in w.indices) if (i < chIdx) done += w[i]
            if (chIdx in w.indices) done += w[chIdx] * curFrac().toDouble()
            return (done / total).toFloat().coerceIn(0f, 1f)
        }
        val content = textScroll.getChildAt(0) ?: return null
        val range = content.height - textScroll.height
        if (range <= 0) return null
        return (textScroll.scrollY.toFloat() / range).coerceIn(0f, 1f)
    }

    private fun remainingMin(): Int? {
        if (!epub || chapters.isEmpty() || chWords.size != chapters.size) return null
        var left = 0.0
        for (i in chapters.indices) {
            if (i > chIdx) left += chWords[i]
            else if (i == chIdx) left += chWords[i] * (1.0 - curFrac())
        }
        return Math.ceil(left / ReadStats.wpm(this).toDouble()).toInt()
    }

    /** Perkiraan menit tersisa di bab yang sedang dibuka. */
    private fun chapterRemainingMin(): Int? {
        if (!epub || chWords.size != chapters.size || chIdx !in chWords.indices) return null
        return Math.ceil(chWords[chIdx] * (1.0 - curFrac()) / ReadStats.wpm(this).toDouble()).toInt()
    }

    private fun fmtMin(m: Int): String = if (m >= 60) "${m / 60} j ${m % 60} m" else "$m m"

    private fun progressLine(): String? {
        if (!epub) return null
        val f = progressFrac() ?: return null
        val sb = StringBuilder(Lang.t("Bab ${chIdx + 1}/${chapters.size} · ${(f * 100).toInt()}%", "Chapter ${chIdx + 1}/${chapters.size} · ${(f * 100).toInt()}%"))
        chapterRemainingMin()?.let { sb.append(Lang.t(" · bab ±", " · chapter ±")).append(fmtMin(it)) }
        val rem = remainingMin()
        if (rem != null) sb.append(Lang.t(" · buku ±", " · book ±")).append(fmtMin(rem))
        return sb.toString()
    }

    private fun trackProgress() {
        if (!epub || editing || restBusy || shownIdx != chIdx || textScroll.visibility != View.VISIBLE) return   // selama teks belum utuh, persen tidak berarti
        if (textScroll.height == 0) return
        val fr = curFrac()
        if (fr >= 0.97f && readCh.add(chIdx)) saveProg()
        // teks status hanya dihitung ulang tiap pergeseran ±0,5% bab: sebelumnya dihitung dan di-layout ulang di setiap frame gulir
        val step = chIdx * 1000 + (fr * 200).toInt()
        if (step == lastStatusStep) return
        lastStatusStep = step
        updateStatus()
    }
    private var lastStatusStep = -1

    private fun saveProg() {
        val u = currentUri ?: return
        if (homeScroll.visibility == View.VISIBLE || textScroll.visibility != View.VISIBLE) return
        val f = progressFrac() ?: return
        val rd = if (epub) readCh.sorted().joinToString(",") else ""
        getSharedPreferences("prog", 0).edit().putString(keyOf(u), "${(f * 100).toInt()}|$rd").apply()
    }

    private fun loadProg() {
        readCh = HashSet()
        val v = getSharedPreferences("prog", 0).getString(keyOf(currentUri), null) ?: return
        v.substringAfter('|', "").split(",").mapNotNullTo(readCh) { it.toIntOrNull() }
    }

    private fun progSub(uri: String): String {
        val v = getSharedPreferences("prog", 0).getString(keyOf(Uri.parse(uri)), null) ?: return ""
        val pct = v.substringBefore('|').toIntOrNull() ?: return ""
        return Lang.t("$pct% dibaca", "$pct% read")
    }

    // ======================= buat ulang daftar isi dari h1/h2 =======================
    private fun rebuildTocDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (!EpubCore.available) { toast("Modul EPUB tidak ada di APK ini"); return }
        flushChapter()
        val files = chapters.toList()
        toast("Membaca judul di semua bab…")
        thread {
            val sc = TocBuilder.scan(files)
            runOnUiThread { if (epub && files.size == chapters.size) showRebuildTocDialog(sc) }
        }
    }

    private fun showRebuildTocDialog(sc: TocBuilder.Scan) {
        val cb = CheckBox(this).themed(false).apply { text = "Sertakan bab tanpa judul h1/h2 (sebagai \"Bab N\")" }
        val msg = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(0, 0, 0, dp(8)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(msg); addView(cb) }
        fun refresh() {
            val (entries, fallback) = TocBuilder.pick(sc, cb.isChecked)
            val s = StringBuilder()
            if (fallback) s.append(Lang.t("Tidak ada judul h1/h2 di bab mana pun. Daftar isi akan dibuat dari nomor bab (Bab 1 … Bab ${sc.chapterCount}).", "No h1/h2 titles in any chapter. Contents will be built from chapter numbers (Chapter 1 … Chapter ${sc.chapterCount})."))
            else {
                val l1 = entries.count { it.level == 1 }
                s.append(Lang.t("${entries.size} entri ($l1 tingkat-1, ${entries.size - l1} tingkat-2) dari ${sc.chaptersWithHeadings} bab yang punya judul, dari total ${sc.chapterCount} bab.", "${entries.size} entries ($l1 level-1, ${entries.size - l1} level-2) from ${sc.chaptersWithHeadings} titled chapters, out of ${sc.chapterCount} chapters."))
                val skipped = sc.chapterCount - sc.chaptersWithHeadings
                if (skipped > 0 && !cb.isChecked) s.append(Lang.t("\n$skipped bab tanpa judul tidak masuk daftar isi.", "\n$skipped untitled chapters are left out of the contents."))
            }
            s.append(Lang.t("\nDaftar isi lama (${toc.size} entri) akan diganti; nav dan NCX sama-sama diperbarui.", "\nThe old contents (${toc.size} entries) will be replaced; nav and NCX are both updated."))
            s.append("\n\nContoh:\n").append(entries.take(8).joinToString("\n") { (if (it.level == 2) "    – " else "• ") + it.title.take(50) })
            if (entries.size > 8) s.append("\n…")
            msg.text = s.toString()
        }
        cb.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()
        FBuilder(this) { pal() }.setTitle("Buat ulang daftar isi").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Buat ulang") { _, _ -> doRebuildToc(TocBuilder.pick(sc, cb.isChecked).first) }
            .setNegativeButton("Batal", null).show()
    }

    private fun doRebuildToc(entries: List<TocBuilder.Entry>) {
        val opf = epubOpf() ?: run { toast("File OPF tidak ditemukan"); return }
        flushChapter()
        pushUndo("Buat ulang daftar isi")
        val err = TocBuilder.rebuild(opf, entries, bookTitleText(), { xmlProblem(it) }, { f -> touched.add(cp(f)) })
        if (err != null) {
            undoStack.lastOrNull()?.let { undoStack.remove(it); it.deleteRecursively() }
            toast(Lang.t("Daftar isi tidak diubah: $err", "Contents unchanged: $err"))
            return
        }
        finishStruct(chIdx, Lang.t("Daftar isi dibuat ulang (${entries.size} entri). Simpan EPUB untuk menyimpan.", "Contents rebuilt (${entries.size} entries). Save the EPUB to keep it."))
    }

    // ======================= pemeriksa EPUB =======================
    private fun checkEpubDialog() {
        if (!epub) { toast("Hanya untuk EPUB"); return }
        if (!EpubCore.available) { toast("Modul EPUB tidak ada di APK ini"); return }
        flushChapter()
        toast("Memeriksa struktur EPUB…")
        val dir = java.io.File(cacheDir, "epub").path
        thread {
            val js = try { htmlCore.checkEpub(dir) } catch (e: Throwable) { null }
            runOnUiThread { if (epub) showCheckResult(js) }
        }
    }

    private fun showCheckResult(js: String?) {
        if (js == null) { toast("Pemeriksaan gagal"); return }
        val a = try { org.json.JSONObject(js).getJSONArray("issues") } catch (e: Throwable) { toast("Hasil pemeriksaan tidak terbaca"); return }
        if (a.length() == 0) {
            FBuilder(this) { pal() }.setTitle("Periksa EPUB").setMessage("Tidak ditemukan masalah pada struktur EPUB ini.")
                .setPositiveButton("OK", null).show()
            return
        }
        var fixable = 0
        for (i in 0 until a.length()) if (a.getJSONObject(i).optBoolean("fix")) fixable++
        val sb = StringBuilder(Lang.t("${a.length()} masalah ditemukan, $fixable di antaranya bisa diperbaiki otomatis.\n", "${a.length()} problems found, $fixable of them can be fixed automatically.\n"))
        for (i in 0 until minOf(a.length(), 30)) {
            val o = a.getJSONObject(i)
            sb.append("\n• ").append(o.optString("msg"))
            if (o.optBoolean("fix")) sb.append("  [otomatis]")
        }
        if (a.length() > 30) sb.append(Lang.t("\n…dan ${a.length() - 30} lainnya", "\n…and ${a.length() - 30} more"))
        val tv = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface); setPadding(dp(24), dp(8), dp(24), 0); text = sb.toString() }
        val b = FBuilder(this) { pal() }.setTitle("Periksa EPUB").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(tv) })
            .setNegativeButton("Tutup", null)
        if (fixable > 0) b.setPositiveButton("Perbaiki otomatis") { _, _ -> doFixEpub() }
        b.show()
    }

    private fun doFixEpub() {
        flushChapter()
        pushUndo("Perbaiki struktur EPUB")
        val root = java.io.File(cacheDir, "epub")
        val js = try { htmlCore.fixEpub(root.path) } catch (e: Throwable) { null }
        if (js == null) {
            val d = undoStack.lastOrNull()
            if (d != null) try { doUndo(d, org.json.JSONObject(java.io.File(d, "meta.json").readText())) } catch (e: Throwable) { }
            toast("Perbaikan gagal; perubahan dibatalkan")
            return
        }
        val o = org.json.JSONObject(js)
        val t = o.getJSONArray("touched")
        for (i in 0 until t.length()) touched.add(cp(java.io.File(root, t.getString(i))))
        finishStruct(chIdx, Lang.t("${o.getJSONArray("fixed").length()} masalah diperbaiki, ${o.getInt("left")} tersisa. Simpan EPUB untuk menyimpan.", "${o.getJSONArray("fixed").length()} problems fixed, ${o.getInt("left")} left. Save the EPUB to keep it."))
    }

    // ======================= bab yang sedang diedit =======================
    private fun flushChapter() {
        if (epub && dirty && shownIdx in chapters.indices) {
            chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx); dirty = false; epubDirty = true
        }
    }

    // --- 5. ingat posisi baca terakhir per file
    private fun curOffset(): Int {
        val lay = editor.layout ?: return 0
        val y = (textScroll.scrollY - editor.top).coerceAtLeast(0)
        return lay.getLineStart(lay.getLineForVertical(y))
    }

    private fun scrollToOffset(off: Int) {
        ensureFullText()
        val lay = editor.layout ?: return
        val o = off.coerceIn(0, editor.length())
        textScroll.scrollTo(0, lay.getLineTop(lay.getLineForOffset(o)) + editor.top)
    }

    private fun scrollWhenReady(off: Int) {
        editor.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (editor.layout == null) return
                editor.viewTreeObserver.removeOnGlobalLayoutListener(this)
                // setText menaruh kursor di posisi 0, dan teks yang masih memegang fokus (mode edit, atau mode baca sesudah dari mode edit)
                // menggulir layar ke kursor itu = ke atas bab. Kursor dipindah ke posisi yang sama dulu supaya layar tetap di tempat.
                val hold = editing || editor.hasFocus()
                if (hold) try { android.text.Selection.setSelection(editor.text, off.coerceIn(0, editor.length())) } catch (e: Throwable) { }
                scrollToOffset(off)
                colStartOff = -1
                // papan ketik / fokus bisa menggulir ulang sesaat sesudahnya, jadi posisi dipasang lagi sebentar (seperti setEditing)
                if (hold) {
                    val re = Runnable { if (epub) scrollToOffset(off) }
                    textScroll.post(re); textScroll.postDelayed(re, 80); textScroll.postDelayed(re, 250)
                }
            }
        })
        editor.requestLayout()
    }

    private fun savePos() {
        val u = currentUri ?: return
        if (homeScroll.visibility == View.VISIBLE || textScroll.visibility != View.VISIBLE) return
        getSharedPreferences("pos", 0).edit().putString(keyOf(u), (if (epub) chIdx else 0).toString() + ":" + curOffset()).apply()
        saveProg()
    }

    private fun restorePos(uri: Uri) {
        val v = getSharedPreferences("pos", 0).getString(keyOf(uri), null) ?: return
        val ci = v.substringBefore(':').toIntOrNull() ?: 0
        val off = v.substringAfter(':').toIntOrNull() ?: 0
        if (epub) { if (ci in chapters.indices && (ci > 0 || off > 0)) { pendingOff = off; loadChapter(ci) } }
        else if (off > 0 && textScroll.visibility == View.VISIBLE) scrollWhenReady(off)
    }

    override fun onStop() { readAloud?.stop(); super.onStop() }
    override fun onDestroy() { readAloud?.shutdown(); super.onDestroy() }
    override fun onPause() {
        if (::textScroll.isInitialized) stopAutoScroll()
        handler.removeCallbacks(readTick); savePos(); autoBackup(); super.onPause() }
    override fun onResume() {
        super.onResume(); if (rAuto == 2 && ::editor.isInitialized) applyReader(false)
        UpdateCheck.onResume(this)
        handler.removeCallbacks(readTick); handler.postDelayed(readTick, 5000)
        try { ReadStats.prune(this); Trash.purge(this) } catch (e: Throwable) { }
        notifPerm()
        pruneShelf()
    }

    // ---------- rak buku: buang entri yang filenya sudah dihapus ----------
    /** true hanya bila PASTI sudah tidak ada. Ragu (penyimpanan awan, kartu SD dilepas, izin hilang) = dianggap masih ada. */
    private fun fileGone(uri: Uri): Boolean {
        // dengan akses semua file, keberadaan di jalur aslinya menentukan, walau izin URI-nya sudah dicabut
        if (allFiles()) {
            val path = localPath(uri)
            if (path == "") return true   // sudah tidak ada di daftar media
            if (path != null) {
                val volume = Regex("^/storage/([^/]+)/").find(path)?.groupValues?.get(1)
                if (volume == null || volume == "emulated" || java.io.File("/storage/$volume").exists()) return !java.io.File(path).exists()
                return false
            }
        }
        if (uri.scheme == "file") {
            val file = java.io.File(uri.path ?: return false)
            return file.parentFile?.canRead() == true && !file.exists()
        }
        // hanya penyedia lokal; aplikasi cloud melaporkan "tidak ditemukan" juga saat sedang luring
        val local = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents",
            "com.android.providers.media.documents", "media")
        if (uri.authority !in local) return false
        return try {
            if (uri.authority == "com.android.externalstorage.documents") {
                val volume = android.provider.DocumentsContract.getDocumentId(uri).substringBefore(':')
                if (volume != "primary" && volume != "home" && !java.io.File("/storage/$volume").exists()) return false
            }
            contentResolver.openFileDescriptor(uri, "r")?.close()
            false
        } catch (e: java.io.FileNotFoundException) {
            val m = e.message ?: ""
            !(m.contains("EACCES") || m.contains("EPERM") || m.contains("Permission denied"))
        } catch (e: IllegalArgumentException) {
            val m = e.message ?: ""
            m.contains("FileNotFoundException") || m.contains("Missing file")
        } catch (e: Exception) { false }
    }

    private fun allFiles(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 30) android.os.Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Jalur file di balik URI; null = tidak bisa diketahui, "" = entri medianya sudah tidak ada. */
    private fun localPath(uri: Uri): String? = try {
        val base = android.os.Environment.getExternalStorageDirectory().path
        if (uri.scheme == "file") uri.path
        else if (uri.authority == "com.android.externalstorage.documents") {
            val id = android.provider.DocumentsContract.getDocumentId(uri)
            val vol = id.substringBefore(':'); val rel = id.substringAfter(':', "")
            when { rel.isEmpty() -> null; vol == "primary" -> "$base/$rel"; vol == "home" -> "$base/Documents/$rel"; else -> "/storage/$vol/$rel" }
        } else if (uri.authority == "com.android.providers.downloads.documents" || uri.authority == "com.android.providers.media.documents") {
            val id = android.provider.DocumentsContract.getDocumentId(uri)
            val num = id.substringAfter(':', "").toLongOrNull()
            if (id.startsWith("raw:")) id.removePrefix("raw:") else if (num != null) mediaPath(num) else null
        } else if (uri.authority == "media") uri.lastPathSegment?.toLongOrNull()?.let { mediaPath(it) }
        else {
            // penyedia milik aplikasi lain (mis. File Saya) yang menaruh jalurnya di dalam alamat
            val p = uri.path ?: ""
            when {
                p.startsWith("/device_storage/0/") -> "$base/" + p.removePrefix("/device_storage/0/")
                p.contains("/storage/emulated/0/") -> "$base/" + p.substringAfter("/storage/emulated/0/")
                else -> null
            }
        }
    } catch (e: Exception) { null }

    private fun mediaPath(id: Long): String? =
        contentResolver.query(android.provider.MediaStore.Files.getContentUri("external"), arrayOf("_data"), "_id=?", arrayOf(id.toString()), null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else "" }

    private fun pruneShelf() {
        val entries = (lst("l") + lst("fav")).map { it.substringBefore('\t') }.distinct()
        val open = currentUri?.toString()
        kotlin.concurrent.thread {
            val gone = entries.filter { it != open && fileGone(Uri.parse(it)) }.toSet()
            if (gone.isEmpty()) return@thread
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                // hanya entri rak dan favorit; progres baca dan catatan tidak ikut dihapus
                for (k in listOf("l", "fav")) putLst(k, lst(k).filter { it.substringBefore('\t') !in gone })
                rebuildLists()
                toast(Lang.t("${gone.size} buku dikeluarkan dari rak karena filenya sudah dihapus", "${gone.size} books removed from the shelf because their files were deleted"))
            }
        }
    }

    // ---------- Tulis cerita: halaman kosong di editor yang sudah ada; lokasi file baru ditanyakan saat disimpan ----------
    private fun newStory() {
        try {
            val name = Lang.tr("Cerita baru")
            // U+200B: halaman tampak kosong, tetapi tidak dianggap "file kosong" oleh konverter
            val bytes = htmlCore.docToEpub("txt", "\u200B".toByteArray(), name) ?: throw Exception(htmlCore.lastMessage() ?: "Modul Rust tidak termuat")
            val draft = java.io.File(cacheDir, "cerita_baru.epub").apply { writeBytes(bytes) }
            savePos(); closeBook()
            currentUri = null; currentName = "$name.epub"; convertedDoc = false; editing = false   // belum punya lokasi: Simpan = "Simpan sebagai"
            openEpubAsync(Uri.fromFile(draft)) { setEditing(true) }
        } catch (e: Throwable) { toast(Lang.t("Gagal membuat cerita: ${e.message}", "Couldn't create the story: ${e.message}")) }
    }

    // ---------- Unggah: kirim file lewat menu Bagikan Android ----------
    private val pickShareFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) shareToApps(uris.map { it.toString() to displayName(it) })
    }

    /** Kirim [items] ke aplikasi lain (Drive, OneDrive, dll.) lewat menu Bagikan; unggahannya dikerjakan aplikasi tujuan. */
    private fun shareToApps(items: List<Pair<String, String>>) {
        try {
            val uris = ArrayList<Uri>(items.map { Uri.parse(it.first) })
            val mimes = uris.map { contentResolver.getType(it) ?: "application/octet-stream" }.distinct()
            val type = if (mimes.size == 1) mimes[0] else "*/*"
            val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.putExtra(Intent.EXTRA_TITLE, items[0].second)
            // ClipData wajib agar izin baca ikut diberikan ke aplikasi tujuan untuk semua alamat
            val clip = ClipData.newUri(contentResolver, items[0].second, uris[0])
            for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
            send.clipData = clip
            startActivity(Intent.createChooser(send, Lang.tr("Unggah")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Throwable) { toast("Tidak bisa membuka menu bagikan: " + (e.message ?: e.javaClass.simpleName)) }
    }

    private fun notifPerm() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 21)
        } catch (e: Throwable) { }
    }

    private fun displayName(u: Uri): String = try {
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Throwable) { null } ?: (u.lastPathSegment ?: "file")


    // ---------- statistik membaca ----------
    private var lastAct = 0L
    private var wordAcc = 0.0

    /** Tiap 5 detik: bila ada sentuhan dalam 45 detik terakhir dan layar baca terbuka, tambahkan 5 detik waktu baca. */
    private val readTick = object : Runnable {
        override fun run() {
            val reading = ::textScroll.isInitialized && homeScroll.visibility != View.VISIBLE &&
                (textScroll.visibility == View.VISIBLE && !editing)
            refreshNight()
            if (reading && System.currentTimeMillis() - lastAct < 45_000) {
                ReadStats.addSec(this@MainActivity, 5)
                if (ReadStats.goalJustReached(this@MainActivity)) toast("Target baca hari ini tercapai 🎉")
            }
            handler.postDelayed(this, 5000)
        }
    }

    /** Kata yang dibaca = jarak gulir maju (bukan lompatan jauh) dikali kata per piksel isi bab. */
    private fun countWords(dy: Int) {
        if (editing || dy <= 0 || textScroll.visibility != View.VISIBLE || homeScroll.visibility == View.VISIBLE || (::colView.isInitialized && colView.visibility == View.VISIBLE)) return
        val h = textScroll.getChildAt(0)?.height ?: return
        if (h <= 0 || dy > textScroll.height * 1.3f) return
        val words = if (epub && chWords.size == chapters.size && chIdx in chWords.indices) chWords[chIdx] else editor.length() / 6
        wordAcc += dy.toDouble() / h * words
        if (wordAcc >= 1.0) { val w = wordAcc.toInt(); wordAcc -= w; ReadStats.addWords(this, w) }
    }

    private fun mediaPath(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null }

    // Bila "Akses semua file" aktif, file dari file manager (content://media/...) ditulis langsung lewat path-nya:
    // tidak bergantung pada izin per-alamat yang mudah hilang.
    private fun openOut(uri: Uri): java.io.OutputStream {
        if (convertedDoc && uri == currentUri) throw java.io.IOException("Berkas ini dibuka hanya untuk dibaca (editor hanya untuk EPUB)")
        if (android.os.Build.VERSION.SDK_INT >= 30 && uri.authority == "media" && android.os.Environment.isExternalStorageManager()) {
            mediaPath(uri)?.let { return java.io.FileOutputStream(it, false) }
        }
        return try { contentResolver.openOutputStream(uri, "wt") } catch (e: SecurityException) { throw e } catch (e: Exception) { null }
            ?: contentResolver.openOutputStream(uri, "rwt") ?: throw java.io.IOException(Lang.t("Tidak bisa menulis ke file asli", "Couldn't write to the original file"))
    }

    private fun writeTo(uri: Uri, asNew: Boolean, checked: Boolean = false) {
        if (epub && !checked) { checkEpubThen { writeTo(uri, asNew, true) }; return }
        try {
            if (!asNew) backupBeforeWrite(uri)
            if (epub) saveEpub(uri, asNew)
        } catch (e: Throwable) {
            if (e is SecurityException && !asNew && !writeAsked && android.os.Build.VERSION.SDK_INT >= 30 && uri.authority == "media") {
                FBuilder(this) { pal() }.setTitle("Izin tulis hilang")
                    .setMessage("Android menolak menulis ke file ini (dibuka lewat file manager). Aktifkan \"Akses semua file\" untuk Versailles reader sekali saja; setelah itu simpan tidak akan meminta izin lagi.")
                    .setPositiveButton("Buka pengaturan") { _, _ ->
                        try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                        catch (x: Exception) { try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (y: Exception) { toast("Buka Pengaturan > Aplikasi > Versailles reader > Izin") } }
                    }
                    .setNeutralButton("Izin sekali") { _, _ ->
                        try {
                            writeAsked = true; pendingWrite = uri
                            val pi = android.provider.MediaStore.createWriteRequest(contentResolver, listOf(uri))
                            writeReq.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                        } catch (x: Throwable) { writeAsked = false; pendingWrite = null; toast("Gagal meminta izin") }
                    }
                    .setNegativeButton("Simpan sebagai…") { _, _ -> saveAs.launch(if (convertedDoc) currentName.substringBeforeLast('.') + ".epub" else currentName) }.show()
                return
            }
            val msg = (if (e is SecurityException) Lang.t("Izin tulis ke file ini hilang (Android menolak).\n\n", "Write permission for this file was lost (Android refused).\n\n") else "") + (e.message ?: e.javaClass.simpleName)
            if (asNew) toast(Lang.t("Gagal menyimpan: $msg", "Couldn't save: $msg"))
            else FBuilder(this) { pal() }.setTitle("Gagal menyimpan ke file asli").setMessage(msg)
                .setPositiveButton("Simpan sebagai…") { _, _ -> saveAs.launch(if (convertedDoc) currentName.substringBeforeLast('.') + ".epub" else currentName) }
                .setNegativeButton("Batal", null).show()
        }
    }

    // ---------- file besar ----------
    private fun closeBook() { epub = false; epubGen++; openGen++; barsAfterEdit = false; swSnap = false; cancelRest(); if (snapView != null) { snapEnd(); textScroll.alpha = 1f; textScroll.translationX = 0f }; chCache.clear(); chBusy.clear() }

    // ---------- EPUB ----------
    private fun goTo(i: Int) { if (epub) loadChapter(i) }
    private fun nav(d: Int) = goTo(chIdx + d)

    private val attrRx = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private fun attr(tag: String, n: String) =
        attrRx.getOrPut(n) { Regex("\\b$n\\s*=\\s*[\"']([^\"']*)[\"']") }.find(tag)?.groupValues?.get(1)

    /** Hasil persiapan EPUB (bongkar zip, baca OPF, daftar isi). Tidak menyentuh tampilan, jadi aman di thread latar belakang. */
    private class EpubPrep(val chapters: List<java.io.File>, val toc: List<Pair<String, Int>>)

    private fun prepareEpub(uri: Uri, conv: ((ByteArray) -> ByteArray)? = null): EpubPrep {
        try { undoDir.deleteRecursively() } catch (e: Throwable) { }
        val dir = java.io.File(cacheDir, "epub"); dir.deleteRecursively(); dir.mkdirs()
        // bongkar zip lewat modul Rust (satu panggilan)
        val raw = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val epubBytes = if (conv != null) conv(raw) else raw
        val done = try { htmlCore.unzipTo(epubBytes, dir.absolutePath) } catch (e: Throwable) { false }
        if (!done) throw Exception(Lang.t("EPUB tidak bisa dibuka (modul EPUB gagal membongkar file)", "EPUB can't be opened (the EPUB module couldn't unpack it)"))
        val opf = opfIn(dir) ?: throw Exception(Lang.t("EPUB tidak valid", "Invalid EPUB"))
        // berkas yang memuat banyak entri daftar isi (mis. Gutenberg: bab I–XV dalam satu berkas) dipecah satu berkas per entri
        try { htmlCore.splitByToc(opf.absolutePath) } catch (e: Throwable) { }
        val xml = opf.readText()
        val chs = spineFiles(opf, xml)
        if (chs.isEmpty()) throw Exception(Lang.t("EPUB tidak berisi bab", "EPUB has no chapters"))
        return EpubPrep(chs, parseToc(opf, xml, chs))
    }

    /** Pasang hasil persiapan ke tampilan (thread utama) dan tampilkan bab pertama. */
    private fun applyEpub(p: EpubPrep) {
        chapters = p.chapters
        toc = p.toc
        epub = true; dirty = false; epubDirty = false; chIdx = 0; shownIdx = -1
        chWords = IntArray(0); computeWords()
        chCache.clear(); chBusy.clear()
        editing = false
        barsSnapHidden()
        show(textScroll); setEditing(false); loadChapter(0)
    }

    /** Versi serentak (dipakai hasil ganti sampul, yang harus selesai sebelum baris berikutnya). */
    private fun openEpub(uri: Uri) {
        if (bmSnap != null) restoreMarks()
        undoStack.clear(); touched.clear(); backupKey = ""
        applyEpub(prepareEpub(uri))
    }

    /** Buka EPUB tanpa memblokir layar: bongkar dan baca di latar belakang. Layar lama tetap tampil; ikon loading baru muncul bila lebih dari 250 ms. */
    private fun openEpubAsync(uri: Uri, conv: ((ByteArray) -> ByteArray)? = null, done: () -> Unit) {
        if (bmSnap != null) restoreMarks()
        undoStack.clear(); touched.clear(); backupKey = ""
        val gen = ++epubGen
        val pending = booleanArrayOf(true)
        val loading = Runnable { if (pending[0] && gen == epubGen) { showLoading() } }
        handler.postDelayed(loading, 250)
        chExec.execute {
            val r: Result<EpubPrep> = try { Result.success(prepareEpub(uri, conv)) } catch (e: Throwable) { Result.failure(e) }
            runOnUiThread {
                pending[0] = false; handler.removeCallbacks(loading)
                if (gen != epubGen) return@runOnUiThread   // pengguna sudah pindah (beranda / file lain)
                try { applyEpub(r.getOrThrow()); done() }
                catch (e: Throwable) { info.text = Lang.t("Gagal membuka file: ${e.message ?: e.javaClass.simpleName}", "Couldn't open file: ${e.message ?: e.javaClass.simpleName}"); show(info) }
            }
        }
    }

    private val htmlCore by lazy { EpubCore() }

    /** Bersihkan HTML bab: lewat modul Rust bila ada, kalau tidak (atau gagal) versi Kotlin. */
    private fun cleanHtml(h: String): String {
        if (EpubCore.available) try { htmlCore.cleanHtml(h)?.let { return it } } catch (e: Throwable) { }
        return h
    }

    /** Teks polos satu bab untuk cari/statistik: Rust (cepat) atau Html.fromHtml bila Rust tidak ada. */
    // ---------- gulir otomatis ----------
    private var touching = false
    private var autoBar: View? = null
    private var autoRun: Runnable? = null

    private fun stopAutoScroll() {
        autoRun?.let { textScroll.removeCallbacks(it) }; autoRun = null
        autoBar?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; autoBar = null
        textScroll.keepScreenOn = false
    }

    private fun startAutoScroll() {
        stopAutoScroll()
        if (editing || textScroll.visibility != View.VISIBLE || (::colView.isInitialized && colView.visibility == View.VISIBLE)) {
            toast("Gulir otomatis hanya untuk mode baca gulir"); return
        }
        val sp = getSharedPreferences("s", 0)
        var speed = sp.getInt("autoSpeed", 3).coerceIn(1, 10)   // satuan 12 dp per detik
        val label = TextView(this).apply { gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurface) }
        fun change(d: Int) { speed = (speed + d).coerceIn(1, 10); sp.edit().putInt("autoSpeed", speed).apply(); label.text = "$speed" }
        fun btn(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; gravity = Gravity.CENTER; minWidth = dp(48); minHeight = dp(44)
            M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSurface); setOnClickListener { f() }
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(2), dp(8), dp(2)); elevation = dp(6).toFloat()
            background = android.graphics.drawable.GradientDrawable().apply { setColor(sch.surfaceContainer); cornerRadius = dp(28).toFloat() }
            addView(btn("−") { change(-1) }); addView(label, LinearLayout.LayoutParams(dp(32), -2)); addView(btn("+") { change(1) }); addView(btn("✕") { stopAutoScroll() })
        }
        change(0)
        addContentView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(120) })
        autoBar = bar
        textScroll.keepScreenOn = true
        var last = android.os.SystemClock.uptimeMillis()
        var rest = 0f
        var bottomAt = 0L
        autoRun = object : Runnable {
            override fun run() {
                if (textScroll.visibility != View.VISIBLE || homeScroll.visibility == View.VISIBLE || editing) { stopAutoScroll(); return }
                val now = android.os.SystemClock.uptimeMillis()
                val dt = (now - last).coerceAtMost(100L); last = now
                // berhenti sementara selama layar disentuh atau ada menu/dialog di atas cerita
                if (!touching && hasWindowFocus()) {
                    if (textScroll.canScrollVertically(1)) {
                        bottomAt = 0L
                        rest += speed * 12f * resources.displayMetrics.density * dt / 1000f
                        val px = rest.toInt()
                        if (px > 0) { textScroll.scrollBy(0, px); rest -= px }
                    } else if (bottomAt == 0L) bottomAt = now
                    else if (now - bottomAt > 2500L) {   // jeda di akhir bab, lalu lanjut ke bab berikutnya
                        bottomAt = 0L
                        if (epub && chIdx < chapters.size - 1) { pendingOff = -1; loadChapter(chIdx + 1) } else { stopAutoScroll(); return }
                    }
                }
                textScroll.postDelayed(this, 16)
            }
        }.also { textScroll.postDelayed(it, 600) }
    }

    // ---------- X-Ray: kemunculan sebuah nama sampai posisi baca (tanpa bocoran) ----------
    private fun xray() {
        val a = minOf(editor.selectionStart, editor.selectionEnd); val b = maxOf(editor.selectionStart, editor.selectionEnd)
        if (a < 0 || b <= a) return
        val name = editor.text.substring(a, b).trim()
        if (name.length !in 2..60) { toast("Pilih sebuah nama atau kata"); return }
        val here = if (epub) shownIdx else 0
        val files = if (epub) chapters.take(maxOf(0, here)) else emptyList()
        val current = editor.text.substring(0, b)
        toast("Mencari…")
        Thread {
            val found = ArrayList<Pair<Int, String>>()   // bab -> kalimat (pencarian di Rust)
            try {
                val paths = org.json.JSONArray(files.map { it.absolutePath }).toString()
                val r = org.json.JSONArray(htmlCore.xray(paths, current, name) ?: "[]")
                for (i in 0 until r.length()) r.getJSONArray(i).let { found.add(it.getInt(0) to it.getString(1)) }
            } catch (e: Throwable) { }
            runOnUiThread { if (!isFinishing) xrayDialog(name, found) }
        }.start()
    }

    private fun xrayDialog(name: String, found: List<Pair<Int, String>>) {
        dlg?.dismiss()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(12)) }
        fun note(t: String) = box.addView(TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); setPadding(0, dp(10), 0, dp(4)) })
        note(Lang.t("${found.size} kemunculan sampai posisi bacamu", "${found.size} mentions up to where you are"))
        // tiga yang pertama (siapa dia) dan sepuluh yang terakhir (apa yang baru terjadi)
        val shown = if (found.size <= 13) found else found.take(3) + found.takeLast(10)
        shown.forEachIndexed { n, (ch, line) ->
            if (found.size > 13 && n == 3) note("Terbaru")
            box.addView(TextView(this).apply {
                text = Lang.t("Bab ${ch + 1}", "Chapter ${ch + 1}") + "\n" + line
                M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface); setPadding(0, dp(8), 0, dp(8))
                setOnClickListener { if (epub && ch != shownIdx) { dlg?.dismiss(); pendingOff = -1; loadChapter(ch) } }
            })
        }
        dlg = FBuilder(this) { pal() }.setTitle("X-Ray: $name").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
            .setPositiveButton("Tutup", null).create().also { it.show() }
    }

    // ---------- halaman penyimpanan ----------
    private fun storageDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(12)) }
        val web = java.io.File(applicationInfo.dataDir, "app_webview")
        fun dirs(vararg n: String) = n.map { java.io.File(filesDir, it) }
        class Part(val name: String, val note: String, val dirs: List<java.io.File>, val clear: () -> Unit)
        fun wipe(l: List<java.io.File>) = l.forEach { d -> d.listFiles()?.forEach { it.deleteRecursively() } }
        val parts = listOf(
            Part("Cadangan versi lama buku", "Salinan sebelum buku ditimpa.", dirs("cadangan")) { wipe(dirs("cadangan")) },
            Part("Tempat sampah", "File yang dihapus tidak bisa dipulihkan lagi.", dirs("trash")) { wipe(dirs("trash")) },
            Part("Unduhan cerita", "Bab akan diunduh ulang saat cerita diperbarui.", dirs("wp")) { wipe(dirs("wp")) },
            Part("Draf belum disimpan", "Editan yang belum disimpan akan hilang.", dirs("draf")) { wipe(dirs("draf")) },
            Part("Data browser", "Kamu akan keluar dari akun di semua situs.", listOf(web)) {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.WebStorage.getInstance().deleteAllData()
                android.webkit.WebView(this).apply { clearCache(true); destroy() }
            },
            Part("Cache", "File sementara. Aman dihapus.", listOf(cacheDir)) { wipe(listOf(cacheDir)) })
        Thread {
            // ukuran dihitung di Rust: satu kelompok per bagian, lalu seluruh folder data sebagai kelompok terakhir
            val groups = org.json.JSONArray()
            parts.forEach { p -> groups.put(org.json.JSONArray(p.dirs.map { it.absolutePath })) }
            groups.put(org.json.JSONArray().put(filesDir.absolutePath))
            val all = try { org.json.JSONArray(htmlCore.dirSizes(groups.toString()) ?: "[]") } catch (e: Throwable) { org.json.JSONArray() }
            val sizes = parts.indices.map { all.optLong(it) }
            val other = (all.optLong(parts.size) - sizes.take(4).sum()).coerceAtLeast(0L)
            fun mb(n: Long) = android.text.format.Formatter.formatShortFileSize(this, n)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                fun row(title: String, size: Long, onClick: (() -> Unit)?) = box.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6))
                    addView(TextView(context).apply { text = title; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurface) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(TextView(context).apply { text = mb(size); M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant); setPadding(dp(8), 0, dp(10), 0) })
                    if (onClick != null) addView(abtn("Hapus", false) { onClick() })
                })
                parts.forEachIndexed { i, p ->
                    row(p.name, sizes[i], if (sizes[i] == 0L) null else ({
                        // buku yang sedang dibuka memakai file sementara di cache: jangan dihapus saat membaca
                        if (p.name == "Cache" && homeScroll.visibility != View.VISIBLE) toast("Kembali ke beranda dulu untuk menghapus cache")
                        else actionDialog("Hapus ${p.name}?", p.note, "Hapus", "Batal", danger = true) { p.clear(); storageDialog() }
                    }))
                }
                row("Lainnya (riwayat, font, ikon)", other, null)
                dlg?.dismiss()
                dlg = FBuilder(this) { pal() }.setTitle("Penyimpanan").setView(MaxHeightScrollView(this, AppStyle.menuMaxHeight(this, window.decorView)).apply { addView(box) })
                    .setPositiveButton("Tutup", null).create().also { it.show(); Lang.watchDialog(it) }
            }
        }.start()
    }

    private fun plainOf(h: String): String {
        if (EpubCore.available) try { htmlCore.plainText(h)?.let { return it } } catch (e: Throwable) { }
        return Html.fromHtml(h, Html.FROM_HTML_MODE_LEGACY).toString()
    }

    /** Daftar isi datar (judul, nomor bab) dari nav/NCX: dibaca modul Rust; bila kosong, bab diberi nama "Bab N". */
    private fun parseToc(opf: java.io.File, xml: String, chs: List<java.io.File> = chapters): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        try {
            val a = org.json.JSONArray(htmlCore.tocFlat(opf.absolutePath, org.json.JSONArray(chs.map { it.absolutePath }).toString()) ?: "[]")
            for (k in 0 until a.length()) { val o = a.getJSONObject(k); out.add(o.getString("t") to o.getInt("i")) }
        } catch (e: Throwable) { }
        return if (out.isNotEmpty()) out else chs.indices.map { Lang.t("Bab ${it + 1}", "Chapter ${it + 1}") to it }
    }

    private fun tocDialog() {
        if (toc.isEmpty()) return
        var cur = toc.indexOfFirst { it.second == chIdx }
        if (cur < 0) cur = toc.indexOfLast { it.second <= chIdx }
        val now = cur
        val ad = object : BaseAdapter() {
            override fun getCount() = toc.size
            override fun getItem(position: Int): Any = toc[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                    M3.Type.apply(this, M3.Type.R.BodyLarge, sch.onSurface); minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(11), dp(16), dp(11))
                }
                val lbl = toc[position].first.let { if (it == "Sampul") Lang.t("Sampul", "Cover") else it }
                if (toc[position].second in readCh) {
                    val sp = SpannableString(lbl + "  \uFFFC")
                    val ck = iconDrawable("check", 0x99808080.toInt()).apply { setBounds(0, 0, dp(14), dp(14)) }
                    sp.setSpan(ImageSpan(ck, ImageSpan.ALIGN_BOTTOM), sp.length - 1, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    v.text = sp
                } else v.text = lbl
                val on = position == now
                // penanda posisi baca: hanya latar abu semi transparan selebar baris; teks sama persis dengan baris lain
                v.setTextColor(if (on) sch.onSecondaryContainer else sch.onSurface)
                v.typeface = if (on) semibold() else Typeface.SANS_SERIF
                if (on) Ed.rowSelected(v, sch) else Ed.row(v, sch)   // posisi baca = secondaryContainer (item terpilih M3)
                return v
            }
        }
        val lv = FastScrollListView(this).apply {
            adapter = ad; divider = null; dividerHeight = 0
            setPadding(dp(10), dp(2), dp(10), dp(10)); clipToPadding = false; isVerticalScrollBarEnabled = false
        }
        val head = TextView(this).apply {
            text = Lang.t("Daftar isi\nTahan untuk mengubah", "Contents\nHold to edit") + (progressFrac()?.let { val p = (it * 100).toInt(); Lang.t(", $p% dibaca", ", $p% read") } ?: ""); M3.Type.apply(this, M3.Type.R.TitleMedium, cFg)
            setPadding(dp(24), dp(18), dp(8), dp(8))
        }
        val btnSusun = TextView(this).apply {
            text = "Susun"; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); withIcon(this, "drag", sch.primary, 16, 6)
            setPadding(dp(12), dp(10), dp(12), dp(10)); Ed.text(this, sch)
        }
        val btnUlang = TextView(this).apply {
            text = "Ulang"; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); withIcon(this, "refresh", sch.primary, 16, 6)
            setPadding(dp(12), dp(10), dp(12), dp(10)); Ed.text(this, sch)
        }
        val btnTambah = TextView(this).apply {
            text = "Tambah bab"; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); withIcon(this, "plus", sch.primary, 16, 6)
            setPadding(dp(12), dp(10), dp(12), dp(10)); Ed.text(this, sch)
        }
        val btnHapus = TextView(this).apply {
            text = "Hapus"; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); withIcon(this, "trash", sch.primary, 16, 6)
            setPadding(dp(12), dp(10), dp(12), dp(10)); Ed.text(this, sch)
        }
        val btnUrung = TextView(this).apply {
            text = "Urungkan"; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.primary); withIcon(this, "undo", sch.primary, 16, 6)
            setPadding(dp(12), dp(10), dp(12), dp(10)); Ed.text(this, sch)
        }
        val footRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(dp(12), dp(6), dp(12), dp(20))
            addView(btnUrung, LinearLayout.LayoutParams(-2, -2)); addView(btnHapus, LinearLayout.LayoutParams(-2, -2)); addView(btnTambah, LinearLayout.LayoutParams(-2, -2))
        }
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(head, LinearLayout.LayoutParams(0, -2, 1f))
            addView(btnUlang, LinearLayout.LayoutParams(-2, -2))
            addView(btnSusun, LinearLayout.LayoutParams(-2, -2))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(headRow, LinearLayout.LayoutParams(-1, -2))
            // daftar panjang dibatasi tingginya supaya kotak tetap mengambang di tengah
            val maxH = (resources.displayMetrics.heightPixels * 0.56f).toInt()
            addView(lv, LinearLayout.LayoutParams(-1, if (toc.size * dp(48) + dp(12) > maxH) maxH else -2))
            addView(footRow, LinearLayout.LayoutParams(-1, -2))
        }
        val d = FBuilder(this, AppStyle.MODE_CENTER) { pal() }.setView(box).create()
        btnSusun.setOnClickListener { d.dismiss(); reorderDialog() }
        btnUlang.setOnClickListener { d.dismiss(); rebuildTocDialog() }
        btnTambah.setOnClickListener { d.dismiss(); addChapterDialog() }
        btnUrung.setOnClickListener { d.dismiss(); undoStructure() }
        btnHapus.setOnClickListener { d.dismiss(); multiDeleteDialog() }
        lv.setOnItemClickListener { _, _, w, _ -> d.dismiss(); goToSlide(toc[w].second) }
        lv.setOnItemLongClickListener { _, _, w, _ -> d.dismiss(); tocEntryMenu(w); true }
        d.show(); Lang.watchDialog(d)
        lv.post { lv.setSelectionFromTop(maxOf(now, 0), dp(80)) }
    }

    // Html.toHtml bawaan Android tidak menulis RelativeSizeSpan, jadi ukuran huruf (judul bab, tombol A+/A-)
    // hilang saat disimpan. Di sini ukuran ditandai dengan penanda sementara lalu diubah menjadi
    // <span style="font-size:N.NNem;"> (dipecah per baris supaya susunan tag tetap rapi).
    // Html.toHtml bawaan SUDAH menulis RelativeSizeSpan sebagai font-size:N,NNem memakai locale perangkat
    // (di HP berbahasa Indonesia jadi "1,82em" dengan koma, yang dulu tidak terbaca). Jadi pakai hasil bawaan,
    // buang span 0.45/1.0 (jarak baris kosong buatan styled()), dan ubah koma desimal menjadi titik.
    private fun toHtmlSized(src: Spanned): String {
        return try {
            val sb = SpannableStringBuilder(src)
            for (r in sb.getSpans(0, sb.length, RelativeSizeSpan::class.java))
                if (isGapSpan(r) || r.sizeChange == 1f) sb.removeSpan(r)
            val real = sb.getSpans(0, sb.length, RelativeSizeSpan::class.java).isNotEmpty()
            val nat = edHtml(3, Html.toHtml(sb, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE))
            if (!real || nat.contains("font-size", true)) nat else toHtmlSizedMarked(src)
        } catch (e: Exception) {
            Html.toHtml(src, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE)
        }
    }

    private fun toHtmlSizedMarked(src: Spanned): String {
        return try {
            val sb = SpannableStringBuilder(src)
            val marks = ArrayList<Triple<Int, Int, String>>() // posisi, urutan (1 = buka, 0 = tutup), teks penanda
            for (r in sb.getSpans(0, sb.length, RelativeSizeSpan::class.java)) {
                val st = sb.getSpanStart(r); val en = sb.getSpanEnd(r)
                if (st < 0 || en <= st || isGapSpan(r) || r.sizeChange == 1f) continue
                var p = st
                while (p < en) {
                    var q = p
                    while (q < en && sb[q] != '\n') q++
                    if (q > p) {
                        marks.add(Triple(p, 1, "\uE000S" + Math.round(r.sizeChange * 100) + "\uE001"))
                        marks.add(Triple(q, 0, "\uE000E\uE001"))
                    }
                    p = q + 1
                }
            }
            // sisipkan dari belakang ke depan; pada posisi sama: buka dulu lalu tutup, sehingga hasil akhirnya "tutup, buka"
            marks.sortedWith(compareByDescending<Triple<Int, Int, String>> { it.first }.thenByDescending { it.second })
                .forEach { sb.insert(it.first, it.third) }
            var out = Html.toHtml(sb, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE)
            edHtml(4, out)
        } catch (e: Exception) {
            Html.toHtml(src, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE)
        }
    }

    private fun xhtml(): String { ensureFullText(); return xhtmlOf(editor.text) }

    private fun xhtmlOf(cs: Spanned): String = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>" +
        TextUtils.htmlEncode(currentName) + "</title></head><body>" +
        edHtml(5, toHtmlAligned(cs)) + "</body></html>"

    // Aturan CSS text-align:center (blok <style> + file .css tertaut) dan nama kelas sampul/judul/penulis
    // dijadikan pembungkus <ctr> yang dibaca StyleTagHandler: rata tengah persis pada isi elemen itu saja
    // (bukan style inline, supaya tidak bocor ke paragraf sesudahnya).
    private fun centerHints(raw: String, f: java.io.File): String {
        if (!EpubCore.available) return raw
        try {
            var linked = ""
            Regex("(?is)<link\\b[^>]*>").findAll(raw).forEach { m ->
                val href = attr(m.value, "href")
                if (href != null && href.substringBefore('?').endsWith(".css", true)) {
                    try { linked += "\n" + java.io.File(f.parentFile, Uri.decode(href.substringBefore('#'))).readText() } catch (e: Exception) { }
                }
            }
            htmlCore.centerHints(raw, linked)?.let { return it }
        } catch (e: Throwable) { }
        return raw
    }

    // <span style="font-size:1.2em"> -> <fsz120> supaya ukuran huruf hasil edit tetap terbaca saat dibuka lagi
    private fun fontSizeHints(h0: String): String {
        if (EpubCore.available) try { htmlCore.fontSizeHints(h0)?.let { return it } } catch (e: Throwable) { }
        return h0
    }

    /** Deretan karakter kosong (spasi, NBSP, baris baru) yang memuat 3 baris baru atau lebih dipangkas jadi 2 baris baru. */
    private fun capBlankRuns(t: SpannableStringBuilder) {
        var i = t.length
        while (i > 0) {
            if (!isBlankCh(t[i - 1])) { i--; continue }
            var a = i - 1
            while (a > 0 && isBlankCh(t[a - 1])) a--
            var nl = 0
            for (k in a until i) if (t[k] == '\n') nl++
            if (nl >= 3 && a > 0 && i < t.length) {
                // sisakan tepat dua baris baru: hapus semua karakter kosong lalu pasang dua '\n' pada karakter yang sudah ada
                var kept = 0
                var k = i - 1
                while (k >= a) {
                    if (t[k] == '\n' && kept < 2) { kept++; k-- } else { t.delete(k, k + 1); k-- }
                }
            }
            i = a
        }
    }

    /** Html.fromHtml menggambar <ol> sebagai butir (•) dan mengabaikan <hr>. Di sini <ol> diberi nomor 1., 2., ... dan <hr> jadi garis tengah. */
    private fun olHrFix(h: String): String = edHtml(1, h)

    private fun parseChapter(f: java.io.File, idx: Int = -1): CharSequence {
        val g = Html.ImageGetter { src -> chImage(f, src) }
        val rawTxt = f.readText()
        Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(rawTxt).forEach { mt ->
            val tg = mt.value
            val sv = Regex("\\bsrc\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE).find(tg)?.groupValues?.get(1)
            val av = Regex("\\balt\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE).find(tg)?.groupValues?.get(1)
            if (sv != null && !av.isNullOrBlank()) imgAlts[sv] = Html.fromHtml(av, Html.FROM_HTML_MODE_LEGACY).toString().trim()
        }
        val html = olHrFix(cleanHtml(fontSizeHints(centerHints(markAlign(rawTxt), f))))
        val handler = StyleTagHandler()
        val raw = SpannableStringBuilder(Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY, g, handler))
        // Rata tengah dipasang SETELAH Html selesai (Html mewajibkan span paragraf berakhir di batas paragraf):
        // tiap rentang disejajarkan ke awal dan akhir paragrafnya.
        for (r in handler.centers) {
            val s0 = r[0].coerceIn(0, raw.length); val e0 = r[1].coerceIn(0, raw.length)
            if (e0 <= s0) continue
            val ps = raw.lastIndexOf('\n', s0 - 1) + 1
            val nl = raw.indexOf('\n', e0 - 1)
            val pe = if (nl < 0) raw.length else nl + 1
            raw.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), ps, pe, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Huruf awal besar setinggi dua baris; teksnya tidak diubah, hanya cara menggambarnya
        for (r in handler.drops) {
            val s0 = r[0]; val e0 = r[1]
            if (s0 < 0 || e0 > raw.length || e0 <= s0) continue
            val nl = raw.indexOf('\n', e0)
            val pe = if (nl < 0) raw.length else nl + 1
            val cap = DropCap(raw.substring(s0, e0)) { editor }
            raw.setSpan(DropCapHide(), s0, e0, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            raw.setSpan(cap, s0, pe, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Baris kosong berlebih (hasil <p> bersarang, <br>, &nbsp; dari halaman web) dibatasi satu pemisah paragraf saja,
        // supaya jarak antar paragraf sama dengan EPUB unduhan manual. Hanya tampilan; berkas tidak diubah.
        capBlankRuns(raw)
        val sp = SpannableStringBuilder(styled(raw))
        applyJustifyMarks(sp)
        // Html.fromHtml selalu menambah baris kosong di akhir (dari </p>, <br>, atau paragraf kosong); buang supaya ruang di bawah bab tidak kebesaran
        var te = sp.length
        while (te > 0 && (sp[te - 1] == '\n' || sp[te - 1] == ' ' || sp[te - 1] == '\u00A0')) te--
        if (te in 1 until sp.length) sp.delete(te, sp.length)
        return sp   // sampul diperlakukan seperti bab biasa; sampul buatan aplikasi sudah membawa penanda rata tengah di HTML-nya
    }

    /** [keep] = muat ulang bab yang sedang tampil (setelah perbaikan, ganti, urungkan, dll) dan tetap di posisi baca yang sama. */
    private var loadingIdx = -1
    private var loadingGen = -1

    private fun loadChapter(i: Int, keep: Boolean = false) {
        if (chapters.isEmpty()) return
        if (keep && epub && shownIdx == i && textScroll.visibility == View.VISIBLE && pendingOff < 0 && pendingFind == null) {
            val ko = curOffset(); if (ko > 0) pendingOff = ko
        }
        cancelRest()   // bab lama tidak perlu dilengkapi lagi
        if (dirty && shownIdx in chapters.indices) {
            val xx = xhtml(); chapters[shownIdx].writeText(xx); touched.add(cp(chapters[shownIdx])); saveDraftChapter(chapters[shownIdx], xx); epubDirty = true; dirty = false
            chCache.remove(shownIdx); epubGen++
        }
        chIdx = i.coerceIn(0, chapters.size - 1)
        val idx = chIdx; val gen = epubGen
        pageLabel.text = Lang.t("Bab ${idx + 1} / ${chapters.size}", "Chapter ${idx + 1} / ${chapters.size}")
        val hit = chCache[idx]
        if (hit != null) { showChapter(hit); prefetch(idx); return }
        val f = chapters[idx]
        // bab belum siap: bila lebih dari 250 ms, teks lama diredupkan sebagai tanda sedang memuat (dikembalikan oleh animateIn)
        val dim = Runnable {
            if (gen == epubGen && epub && chIdx == idx && shownIdx != idx && textScroll.visibility == View.VISIBLE && !showFading && textScroll.alpha > 0.5f)
                textScroll.animate().alpha(0.45f).setDuration(120).start()
        }
        if (loadingIdx == idx && loadingGen == gen) return   // bab yang sama sedang dimuat: hasilnya akan tampil dengan posisi tersimpan (tanpa tampil dua kali)
        loadingIdx = idx; loadingGen = gen
        handler.postDelayed(dim, 250)
        chExec.execute {
            val cs: CharSequence = try { parseChapter(f, idx) } catch (e: Throwable) { SpannableString(Lang.t("Gagal memuat bab: ${e.message}", "Couldn't load chapter: ${e.message}")) }
            runOnUiThread {
                handler.removeCallbacks(dim)
                if (loadingIdx == idx && loadingGen == gen) loadingIdx = -1
                if (gen != epubGen || !epub) { if (textScroll.alpha < 1f && !showFading) textScroll.alpha = 1f; return@runOnUiThread }
                chCache[idx] = cs; trimCache()
                if (idx == chIdx) { showChapter(cs); prefetch(idx) }
            }
        }
    }

    // ---------- bab panjang dipasang bertahap ----------
    // Memasang seluruh teks bab panjang sekaligus (setText + tata letak) menahan thread utama ratusan milidetik, tepat saat animasi pindah bab.
    // Jadi hanya bagian awal (±6000 huruf, sampai akhir paragraf) yang dipasang lebih dulu; sisanya ditambahkan potongan demi potongan,
    // satu potongan per frame dan ukurannya menyesuaikan waktu (±6 ms), setelah animasi masuk selesai.
    private var restBusy = false
    private var restCs: CharSequence? = null
    private var restPos = 0
    private var restGen = 0

    private fun cancelRest() { restGen++; restBusy = false; restCs = null }

    /** Pastikan seluruh teks bab sudah terpasang (dipakai fungsi yang butuh teks utuh: edit, simpan, cari, lompat). */
    private fun ensureFullText() { if (restBusy) appendRest(restGen, Int.MAX_VALUE / 2) }

    private fun appendRest(gen: Int, size: Int) {
        if (gen != restGen || !restBusy) return
        val cs = restCs ?: run { restBusy = false; return }
        val total = cs.length
        val from = restPos
        if (from >= total) { finishRest(); return }
        val t0 = System.nanoTime()
        var end = if (size >= total - from) total else minOf(total, from + size)
        if (end < total) { val nl = cs.indexOf('\n', end); end = if (nl < 0) total else nl + 1 }   // potong di akhir paragraf
        val piece = SpannableStringBuilder(cs.subSequence(from, end))
        applyGapScale(piece)
        val tx = editor.text
        val len = tx.length
        // span yang berakhir tepat di batas tidak boleh ikut memanjang ke teks yang ditambahkan
        val edge = tx.getSpans(maxOf(0, len - 1), len, Any::class.java).filter { (it is CharacterStyle || it is ParagraphStyle) && tx.getSpanEnd(it) == len }
        loading = true
        try { tx.append(piece) } finally { loading = false }
        for (sp in edge) {
            val st = tx.getSpanStart(sp); val en = tx.getSpanEnd(sp)
            if (st in 0 until len && en > len) tx.setSpan(sp, st, len, tx.getSpanFlags(sp))
        }
        restPos = end
        if (end >= total) { finishRest(); return }
        val ms = (System.nanoTime() - t0) / 1_000_000f
        val next = (size.coerceAtMost(24000) * (6f / maxOf(ms, 0.5f))).toInt().coerceIn(2000, 24000)
        editor.postOnAnimation { appendRest(gen, next) }
    }

    private fun finishRest() {
        restBusy = false; restCs = null
        applyHl()
        updateStatus(); setTitle2()
        trackProgress()
    }

    private fun showChapter(cs: CharSequence) {
        fmtTouched = false
        shownIdx = chIdx
        cancelRest()
        val slide = pendingIn != 0
        var first = -1
        if (cs.length > 30000 && !editing && pendingOff < 0 && pendingFind == null && !colsWanted()) {
            val nl = cs.indexOf('\n', 6000)
            if (nl in 0 until cs.length - 1) first = nl + 1
        }
        if (first > 0) { setContent(cs.subSequence(0, first), false); restCs = cs; restPos = first; restBusy = true }
        else setContent(cs, false)
        applyGapScale(editor.text)
        if (!restBusy) applyHl()
        applyJustifyView()
        textScroll.scrollTo(0, 0)
        if (pendingOff >= 0) { val po = pendingOff; pendingOff = -1; colStartOff = po; scrollWhenReady(po) } else colStartOff = -1
        pendingFind?.let { pf -> pendingFind = null; selectOccurrence(pf.first, pf.second) }
        setTitle2()
        // mode halaman: fade-in menunggu halaman selesai disusun (updateColumns di bawah), supaya yang dipudarkan sudah halaman jadi
        val rv = revealGo
        val paged = colsWanted()
        if (!paged) rv?.invoke()
        animateIn()
        val shownNow = chIdx
        if (paged) textScroll.post { revealWhenPaged(20) { colRevealIfPending(); if (rv != null && revealGo === rv) rv() } }
        else textScroll.post { updateColumns(true); colRevealIfPending() }
        textScroll.postDelayed({ if (epub && shownNow == chIdx && shownIdx == chIdx) trackProgress() }, 500)
        if (restBusy) { val g = restGen; handler.postDelayed({ appendRest(g, 4000) }, if (slide) 360L else 60L) }
    }

    /** Susun halaman dulu; fade-in ([go]) baru jalan setelah colView benar-benar tampil (tata letak teks bisa butuh beberapa frame). */
    private fun revealWhenPaged(tries: Int, go: () -> Unit) {
        updateColumns(true)
        if ((::colView.isInitialized && colView.visibility == View.VISIBLE) || tries <= 0 || !colsWanted()) go()
        else textScroll.postOnAnimation { revealWhenPaged(tries - 1, go) }
    }

    private fun prefetch(idx: Int) {
        val gen = epubGen
        for (k in intArrayOf(idx + 1, idx - 1, idx + 2, idx - 2)) {
            if (k !in chapters.indices || chCache.containsKey(k) || !chBusy.add(k)) continue
            val f = chapters[k]
            preExec.execute {
                val cs: CharSequence? = try { parseChapter(f, k) } catch (e: Throwable) { null }
                runOnUiThread {
                    chBusy.remove(k)
                    if (cs != null && gen == epubGen && epub) { chCache[k] = cs; trimCache() }
                }
            }
        }
    }

    private fun trimCache() {
        while (chCache.size > 7) {
            val far = chCache.keys.maxByOrNull { abs(it - chIdx) } ?: break
            chCache.remove(far)
        }
    }

    private fun saveEpub(uri: Uri, asNew: Boolean) {
        if (dirty && shownIdx in chapters.indices) { chapters[shownIdx].writeText(xhtml()); touched.add(cp(chapters[shownIdx])); chCache.remove(shownIdx) }
        // zip disusun dulu ke file sementara: kalau gagal di tengah jalan, file asli tidak ikut rusak/terpotong
        val tmp = java.io.File(cacheDir, "save.tmp")
        zipEpubTo(tmp)
        openOut(uri).use { o -> tmp.inputStream().use { it.copyTo(o) } }
        tmp.delete()
        epubDirty = false; dirty = false; touched.clear()
        clearDraft(currentUri); clearDraft(uri)
        if (asNew) marksToNewFile(uri) else bmSnap = null
        if (asNew) { currentUri = uri; currentName = queryName(uri); addRecent(uri, currentName) }
        setTitle2(); toast("Tersimpan")
    }

    private fun toast(s: String) = Ed.toast(this, s, sch, 150, false)
}


private class FsSpan(size: Float) : RelativeSizeSpan(size)

/** Baris kosong pemisah paragraf buatan styled(); tingginya mengikuti pengaturan "Jarak antar paragraf". Tidak ikut tersimpan ke HTML. */
private class GapSpan(size: Float) : RelativeSizeSpan(size)

// MIME berkas dari ekstensi namanya. Dengan MIME yang tidak cocok (jenis umum) penyedia berkas menambahkan " (1)" SETELAH ekstensi bila nama sudah ada
// ("Buku.epub (1)", berkas tidak terbaca); dengan MIME yang cocok hasilnya "Buku (1).epub".
private fun mimeForName(name: String): String =
    android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

/** Dialog "simpan sebagai" yang jenis berkasnya mengikuti ekstensi nama yang diusulkan (epub). */
private class CreateDocByName : androidx.activity.result.contract.ActivityResultContract<String, Uri?>() {
    override fun createIntent(context: android.content.Context, input: String): android.content.Intent =
        android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE)
            .setType(mimeForName(input)).putExtra(android.content.Intent.EXTRA_TITLE, input)
    override fun parseResult(resultCode: Int, intent: android.content.Intent?): Uri? =
        if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

/** Menangani tag buatan <ctr> (rata tengah persis pada isinya) dan <fszNNN> (ukuran huruf relatif). */
/** Huruf kapital kecil: huruf kecil digambar sebagai huruf besar berukuran 80%; huruf lain apa adanya. Teks di bawahnya tidak berubah (aman untuk dicari, disalin, dan disunting). */
private class SmallCapsSpan : android.text.style.ReplacementSpan() {
    private fun isSmall(c: Char) = c.isLowerCase() && c.uppercaseChar() != c

    override fun getSize(paint: android.graphics.Paint, text: CharSequence, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
        val small = android.graphics.Paint(paint).apply { textSize = paint.textSize * 0.8f }
        var w = 0f
        for (i in start until end) {
            val c = text[i]
            w += if (isSmall(c)) small.measureText(c.uppercaseChar().toString()) else paint.measureText(c.toString())
        }
        if (fm != null) {
            val p = paint.fontMetricsInt
            fm.ascent = p.ascent; fm.descent = p.descent; fm.top = p.top; fm.bottom = p.bottom
        }
        return Math.round(w)
    }

    override fun draw(canvas: android.graphics.Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
        val small = android.graphics.Paint(paint).apply { textSize = paint.textSize * 0.8f }
        var cx = x
        for (i in start until end) {
            val c = text[i]
            if (isSmall(c)) {
                val s = c.uppercaseChar().toString()
                canvas.drawText(s, cx, y.toFloat(), small)
                cx += small.measureText(s)
            } else {
                val s = c.toString()
                canvas.drawText(s, cx, y.toFloat(), paint)
                cx += paint.measureText(s)
            }
        }
    }
}

private class StyleTagHandler : Html.TagHandler {
    val centers = ArrayList<IntArray>()
    val drops = ArrayList<IntArray>()
    private val stack = ArrayList<Pair<String, Int>>()
    override fun handleTag(opening: Boolean, tag: String, output: Editable, xmlReader: XMLReader) {
        val t = tag.lowercase()
        if (t != "ctr" && t != "sc" && t != "dc" && !t.startsWith("fsz")) return
        if (opening) { stack.add(t to output.length); return }
        val i = stack.indexOfLast { it.first == t }
        if (i < 0) return
        val (name, s) = stack.removeAt(i)
        val e = output.length
        if (e <= s) return
        if (name == "ctr") centers.add(intArrayOf(s, e))
        else if (name == "dc") drops.add(intArrayOf(s, e))
        else if (name == "sc") {
            // huruf kapital kecil: tiap kata digambar sendiri (supaya baris tetap bisa terpotong di spasi); teks aslinya tidak diubah
            var k = s
            while (k < e) {
                while (k < e && output[k].isWhitespace()) k++
                // satu potongan tidak bisa dipatahkan baris: alamat web panjang dipecah setelah / - . _ ? & = dan paling panjang 10 huruf,
                // supaya tidak pernah lebih lebar dari layar (teksnya sendiri tidak berubah)
                val ws = k
                while (k < e && !output[k].isWhitespace()) {
                    k++
                    if (output[k - 1] in "/-._?&=" || (k - ws >= 10 && !Character.isHighSurrogate(output[k - 1]))) break
                }
                if (k > ws) output.setSpan(SmallCapsSpan(), ws, k, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else {
            val pct = name.removePrefix("fsz").toIntOrNull() ?: 100
            if (pct != 100) output.setSpan(FsSpan(pct / 100f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

/** ImageView dengan zoom cubit, geser, dan ketuk-dua-kali. */
internal class ZoomImageView(ctx: android.content.Context) : ImageView(ctx) {
    var onZoom: ((Int) -> Unit)? = null
    var onTapOutside: (() -> Unit)? = null
    private val m = Matrix()
    private var minS = 1f
    private val sd = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomBy(d.scaleFactor, d.focusX, d.focusY); return true }
    })
    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val dr = drawable ?: return false
            val r = RectF(0f, 0f, dr.intrinsicWidth.toFloat(), dr.intrinsicHeight.toFloat())
            m.mapRect(r)
            if (!r.contains(e.x, e.y)) onTapOutside?.invoke()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (curScale() > minS * 1.1f) fit() else zoomBy(3f, e.x, e.y)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!sd.isInProgress) { m.postTranslate(-dx, -dy); clamp(); imageMatrix = m }
            return true
        }
    })

    init { scaleType = ScaleType.MATRIX }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }
    override fun setImageBitmap(bm: Bitmap?) { super.setImageBitmap(bm); fit() }

    private fun curScale(): Float { val v = FloatArray(9); m.getValues(v); return v[Matrix.MSCALE_X] }

    /** Persen zoom terhadap ukuran asli gambar. */
    fun percent(): Int = Math.round(curScale() * 100f)
    fun zoomStep(f: Float) = zoomBy(f, width / 2f, height / 2f)

    override fun setImageMatrix(matrix: Matrix?) {
        super.setImageMatrix(matrix)
        onZoom?.invoke(percent())
    }

    fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
        val sc = minOf(width / dw, height / dh)
        minS = sc
        m.reset(); m.postScale(sc, sc); m.postTranslate((width - dw * sc) / 2f, (height - dh * sc) / 2f)
        imageMatrix = m
    }

    private fun zoomBy(f: Float, fx: Float, fy: Float) {
        val target = (curScale() * f).coerceIn(minS, minS * 8f)
        val k = target / curScale()
        m.postScale(k, k, fx, fy); clamp(); imageMatrix = m
    }

    private fun clamp() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        m.mapRect(r)
        var dx = 0f; var dy = 0f
        dx = if (r.width() <= width) (width - r.width()) / 2f - r.left else when { r.left > 0 -> -r.left; r.right < width -> width - r.right; else -> 0f }
        dy = if (r.height() <= height) (height - r.height()) / 2f - r.top else when { r.top > 0 -> -r.top; r.bottom < height -> height - r.bottom; else -> 0f }
        m.postTranslate(dx, dy)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean { sd.onTouchEvent(ev); gd.onTouchEvent(ev); return true }
}
