package com.example.fileviewer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/** Layar alat EPUB (mode: "tools" = satu buku, "merge" = gabung EPUB, "batch" = banyak EPUB, "wattpad" = unduh cerita jadi EPUB). Pekerjaan berat dilakukan modul Rust. */
class ToolsActivity : AppCompatActivity() {
    /**
     * Status unduhan dipegang di sini (satu untuk seluruh proses), bukan di instance layar. Dulu semuanya milik layar: menutup halaman Unduh
     * membuat instance baru yang mengira tidak ada unduhan berjalan, padahal proses lama masih jalan di latar belakang. Layar yang dibuka lagi
     * tampak "terputus", dan menekan Unduh/Lanjutkan menjalankan antrean kedua bersamaan. Karena penyusun EPUB di modul Rust hanya satu untuk
     * seluruh proses, dua antrean saling mencampur bab dan menyimpan file ganda yang isinya berantakan.
     */
    private companion object {
        val wpQueue = ArrayDeque<String>()
        val wpSeen = HashSet<String>()
        @Volatile var wpBusy = false
        @Volatile var wpCancel = false
        var wpOk = 0; var wpFail = 0; var wpSkip = 0; var wpStop = 0
        @Volatile var wpDupAll = -1   // jawaban "lakukan hal yang sama" untuk nama file kembar dalam satu antrean: -1 tanya, 0 timpa, 1 nama baru
        var wpOpenAfter = false
        @Volatile var wpLastUri: Uri? = null
        @Volatile var renderDiag = ""   // label tombol di halaman yang dirender WebView (untuk petunjuk bila isi terambil terlalu pendek)
        val wpErrors = mutableListOf<String>()
        val wpSummary = mutableListOf<String>()   // ringkasan perubahan per cerita untuk dialog setelah antrean selesai
        val wpWarn = mutableListOf<String>()
        val wpLines = LinkedHashMap<String, String>()
        val wpNames = HashMap<String, String>()
        /** Layar Unduh yang sedang tampil (null bila ditutup): tempat kemajuan unduhan ditampilkan. */
        @Volatile var live: ToolsActivity? = null
        /** Layar yang memulai antrean; hanya layar itu yang boleh menutup diri dan mengirim hasil ke pemanggilnya setelah selesai. */
        @Volatile var wpOrigin: ToolsActivity? = null
    }

    private val core = EpubCore()
    private lateinit var box: LinearLayout
    private lateinit var report: TextView
    private var mode = "tools"
    private var epubBytes: ByteArray? = null
    private var srcName = "buku.epub"

    private var pickFor = ""
    private val gantiFiles = linkedMapOf<Int, Pair<String, String>>() // nomor -> (nama, base64)
    private var pendingOut: ByteArray? = null
    private var savedUri: Uri? = null

    private lateinit var eHapus: EditText
    private lateinit var eGantiNo: EditText
    private lateinit var tGanti: TextView
    private lateinit var imgBox: LinearLayout
    private lateinit var mList: TextView
    private lateinit var mTitle: EditText
    private lateinit var mBab: CheckBox
    private val mergeTitles = mutableListOf<String>()
    private lateinit var eUrls: EditText

    // tambah judul/file ke EPUB yang sedang dibuka
    private lateinit var spAfter: Spinner
    private lateinit var tAdd: TextView
    private val addNames = mutableListOf<String>()

    // unduh Wattpad: folder tujuan dipilih sekali, lalu semua unduhan otomatis masuk ke sana
    private var wpDir: Uri? = null
    private lateinit var tWpDir: TextView
    private var wpAfterPick: Pair<List<String>, Boolean>? = null
    private var nightFilterView: View? = null


    // proses banyak EPUB
    private var bSrcTree: Uri? = null
    private var bSrcFiles: List<Uri> = emptyList()
    private var bOutTree: Uri? = null
    private lateinit var tBSrc: TextView
    private lateinit var tBOut: TextView
    private lateinit var cBSame: CheckBox
    private lateinit var cBFix: CheckBox
    private lateinit var cBSpasi: CheckBox
    private lateinit var eBJarak: EditText
    private lateinit var eBBaris: EditText
    private lateinit var cBRata: CheckBox
    private lateinit var rgBSampul: RadioGroup
    private lateinit var eBPenulis: EditText
    @Volatile private var bBusy = false
    @Volatile private var bCancel = false

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let { onImagePicked(it) } }
    private val pickEpubs = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list -> onEpubsPicked(list) }
    private val saveOut = registerForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
        if (uri != null) writeOut(uri) else if (mode == "wattpad") nextStory()
    }
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { writeSplits(it) } }
    private val pickAdd = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list -> onAddPicked(list) }
    private val pickWpDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { }
            wpDir = uri
            getSharedPreferences("s", 0).edit().putString("wpDir", uri.toString()).apply()
            showWpDir()
            toast(Lang.t("Unduhan akan disimpan di: ${treePath(uri)}", "Downloads will be saved to: ${treePath(uri)}"))
            wpAfterPick?.let { p -> wpAfterPick = null; startQueue(p.first, p.second) }
        } else wpAfterPick = null
    }
    private val reqNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) toast("Izin notifikasi ditolak: pengecekan tetap jalan tetapi tanpa pemberitahuan. Aktifkan lewat Pengaturan aplikasi.")
    }
    private lateinit var tWpWatch: TextView
    private val pickBSrcTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { bSrcTree = uri; bSrcFiles = emptyList(); showBatchSel() }
    }
    private val pickBSrcFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (!list.isNullOrEmpty()) { bSrcFiles = list; bSrcTree = null; showBatchSel() }
    }
    private val pickBOutTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { bOutTree = uri; showBatchSel() }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun <T : CompoundButton> T.themed(radio: Boolean): T { Themed.style(this, pal.s, radio); return this }
    private fun toast(s: String) = Ed.toast(this, s, pal.s, 72, true)
    // tampilan selaras dengan beranda: Material Design 3 (warna peran M3, tipografi Roboto, tombol pil)
    private val night by lazy { (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES }
    // warna mengikuti desain yang dipilih di pengaturan baca (putih/sepia/gelap), sama seperti layar utama
    private val pal by lazy { AppStyle.paletteFromPrefs(this) }
    private val cBg get() = pal.bg
    private val cFg get() = pal.fg
    private val cSub get() = pal.sub
    private val cLine get() = pal.line
    private val sch get() = pal.s   // skema warna Material Design 3

    private fun title(t: String) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.HeadlineLarge, cFg); tag = "titleFont"
        AppStyle.appTypeface(this@ToolsActivity)?.let { typeface = it }
        setPadding(0, dp(8), 0, dp(12))   // rata kiri dengan teks keterangan di bawahnya
    }
    private fun head(t: String) = TextView(this).apply {
        text = t; M3.Type.apply(this, M3.Type.R.TitleLarge, cFg)
        AppStyle.appTypeface(this@ToolsActivity)?.let { typeface = it }
        setPadding(0, dp(8), 0, dp(8)); tag = "cardHead"   // rata dengan tepi kiri checkbox, kolom isian, dan tombol di dalam kartu
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
        // tanpa ikon di sisi kiri: ikon mendorong tulisan judul bagian ±32dp ke kanan, sehingga tidak sejajar dengan teks di atas dan di bawahnya
    }

    /**
     * Kelompokkan isi halaman menjadi kartu: tiap judul bagian (head) membuka kartu baru yang memuat semua tampilan sesudahnya sampai judul
     * berikutnya. Judul halaman dan keterangan pembukanya (sebelum judul bagian pertama) tetap di luar kartu. Dipanggil sekali di akhir
     * penyusunan halaman; tampilan yang dipindah tetap objek yang sama, jadi semua rujukan (kolom, tombol, laporan) tetap berlaku.
     */
    private fun cardify() {
        val kids = (0 until box.childCount).map { box.getChildAt(it) }
        if (kids.none { it.tag == "cardHead" }) return
        box.removeAllViews()
        var card: CardBox? = null
        for (v in kids) {
            if (v.tag == "cardHead") {
                card = CardBox(this, dp(12)).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(14)); Ed.card(this, sch) }
                box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
                v.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
            }
            val c = card
            if (c == null) box.addView(v) else c.addView(v)
        }
    }

    /** Ikon tombol berdasarkan tulisannya (urutan penting: yang lebih spesifik lebih dulu). */
    private fun iconFor(t: String): String? {
        val s = t.lowercase()
        return when {
            "simpan" in s -> "save"
            "hapus" in s || "buang" in s -> "trash"
            "perbarui" in s || Lang.t("cek bab", "check chapters") in s -> "refresh"
            "periksa" in s || "cari" in s -> "search"
            "perbaiki" in s -> "check"
            "gambar" in s -> "image"
            "folder" in s -> "folder"
            "unduh" in s -> "download"
            "gabung" in s -> "merge"
            "pisah" in s -> "layers"
            "pilih" in s -> "file"
            "tambah" in s -> "plus"
            "terapkan" in s || "mulai" in s || "ubah" in s -> "check"
            "kosongkan" in s || "hentikan" in s -> "close"
            else -> null
        }
    }
    // dropdown Spinner: latar, garis, dan warna teks selaras dengan beranda
    private fun themeSpinner(sp: Spinner) {
        sp.setPopupBackgroundDrawable(Ed.panel(sch, resources.displayMetrics.density, 4f, true))
        val box = Ed.field(sch, resources.displayMetrics.density)   // kolom bergaris M3
        val arrow = AppIcons.drawable(this, "chev_d", sch.onSurfaceVariant)
        sp.background = android.graphics.drawable.LayerDrawable(arrayOf(box, arrow)).apply {
            setLayerSize(1, dp(18), dp(18)); setLayerGravity(1, Gravity.END or Gravity.CENTER_VERTICAL); setLayerInsetRight(1, dp(12))
        }
        sp.setPadding(dp(16), dp(14), dp(48), dp(14))
    }
    private fun spinnerAdapter(items: List<String>) = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items) {
        private fun paint(v: View): View { (v as? TextView)?.apply { setTextColor(cFg); typeface = AppStyle.appTypeface(this@ToolsActivity) ?: Typeface.SANS_SERIF; textSize = M3.ui(16f) }; return v }
        override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View = paint(super.getView(position, convertView, parent))
        override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View = paint(super.getDropDownView(position, convertView, parent))
    }
    private fun small(t: String) = TextView(this).apply { text = t; M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(0, dp(2), 0, dp(4)) }
    // kolom isian/textarea: outlined text field M3, garis primary saat fokus (lihat Themed.field)
    private fun styleField(e: EditText) {
        e.typeface = Typeface.SANS_SERIF; e.textSize = M3.ui(16f)
        Themed.field(e, pal, 4)
        e.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) }
    }
    private fun edit(hint: String, lines: Int = 1) = EditText(this).apply {
        this.hint = hint
        if (lines > 1) { minLines = lines; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE } else setSingleLine()
        styleField(this)
    }
    private fun num(hint: String) = EditText(this).apply { this.hint = hint; inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(); styleField(this) }
    /** Tombol M3 pil: aksi utama (centang/simpan/unduh) = filled, lainnya = filled tonal. */
    private fun btn(t: String, ic: String? = iconFor(t), f: () -> Unit) = Button(this).apply {
        val primary = ic == "check" || ic == "save" || ic == "download"
        text = t; isAllCaps = false; M3.Type.apply(this, M3.Type.R.LabelLarge)
        val fg = if (primary) sch.onPrimary else sch.onSecondaryContainer
        setTextColor(fg); stateListAnimator = null; minWidth = 0; minHeight = dp(48)
        setPadding(dp(24), dp(12), dp(24), dp(12))
        if (primary) Ed.filled(this, sch) else Ed.tonal(this, sch)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) }
        if (ic != null) AppIcons.withIcon(this@ToolsActivity, this, ic, fg, 18, 8)   // ikon dari paket ikon yang dipilih
        setOnClickListener { f() }
    }

    /** Tombol ikon saja (mis. panah naik/turun) dengan gaya yang sama seperti btn(). */
    private fun ibtn(name: String, f: () -> Unit) = ImageView(this).apply {
        AppIcons.set(this@ToolsActivity, this, name, sch.onSecondaryContainer)
        setPadding(dp(13), dp(13), dp(13), dp(13))
        Ed.tonal(this, sch)   // tombol ikon tonal M3
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, dp(4), dp(8), dp(4)) }   // persegi -> lingkaran sempurna
        setOnClickListener { f() }
    }

    /** Keluar dengan gerak geser (kebalikan saat masuk), konten beranda ikut bergeser balik. */
    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") if (asDialog) overridePendingTransition(R.anim.dlg_none, R.anim.dlg_center_out)
        else overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppStyle.loadScales(this)   // skala huruf dan ikon pilihan pengguna
        mode = intent.getStringExtra("mode") ?: "tools"
        if (mode == "wattpad") live = this
        asDialog = mode == "tools"
        window.statusBarColor = if (asDialog) android.graphics.Color.TRANSPARENT else sch.surfaceContainer
        if (!pal.dark && !asDialog) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        SystemNav.transparent(window, pal.dark)
        val sv = FastScrollView(this)   // scroll cepat; scrollbar bawaan dimatikan di dalamnya supaya tidak ada dua penggulir
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(48)) }
        sv.addView(box)
        // wadah luar: menampung ruang status bar, latar, dan teks "Memuat…" yang tampil selagi data dibaca (lihat startTools/reveal)
        val root = FrameLayout(this).apply { fitsSystemWindows = true; background = Ed.backdrop(sch) }
        root.addView(sv, FrameLayout.LayoutParams(-1, -1))
        loader = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodyLarge, sch.onSurfaceVariant); setPadding(dp(16), dp(16), dp(16), dp(16)); visibility = View.GONE }
        root.addView(loader, FrameLayout.LayoutParams(-1, -2))
        if (asDialog) {
            // bentuk dialog: kartu bersudut di atas layar sebelumnya yang diredupkan, dengan tombol Tutup di bawah
            root.removeView(sv)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true
                background = android.graphics.drawable.GradientDrawable().apply { setColor(sch.surfaceContainer); cornerRadius = dp(24).toFloat() }
                addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(btn("Tutup", null) { finish() }, LinearLayout.LayoutParams(-2, -2).apply { gravity = android.view.Gravity.END; setMargins(0, dp(6), dp(16), dp(12)) })
            }
            root.background = android.graphics.drawable.ColorDrawable(0x99000000.toInt())
            root.addView(card, 0, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(14), dp(28), dp(14), dp(28)) })
            root.setOnClickListener { finish() }   // ketuk di luar kartu menutup
        }
        setContentView(root)
        nightFilterView = NightFilter.attach(window, this)
        AppStyle.watch(this, window.decorView)
        report = TextView(this).apply { M3.Type.apply(this, M3.Type.R.BodyMedium, cFg); setPadding(dp(16), dp(14), dp(16), dp(14)); Ed.box(this, sch)
            visibility = View.GONE   // kotak laporan tampil hanya bila ada isinya
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { visibility = if (e.isNullOrEmpty()) View.GONE else View.VISIBLE }
            })
        }
        if (!EpubCore.available) {
            box.addView(TextView(this).apply { text = "Modul Rust (libepubcore.so) tidak ada di APK ini. Build ulang dengan langkah Rust yang berhasil."; textSize = M3.ui(16f); setTextColor(cFg) })
            return
        }
        when (mode) {
            "merge" -> buildMerge()
            "wattpad" -> {
                buildWattpad()
                // dikirim dari Perpustakaan online (BrowserActivity): isi tautan halaman yang sedang dibuka dan langsung unduh (tanpa membuka bukunya setelah selesai)
                val dl = intent.getStringExtra("dl")
                if (dl != null && savedInstanceState == null) {
                    eUrls.setText(dl)
                    window.decorView.post { startQueue(listOf(dl), false) }
                }
            }
            "batch" -> buildBatch()
            "opds" -> {
                val c = OpdsStore.load(this).optJSONObject(intent.getIntExtra("cat", -1))
                if (c != null) { opdsDirect = true; opdsOpenCatalog(c) } else opdsShowCatalogs()
            }
            else -> startTools()
        }
    }

    // ------------------------------------------------------------ Katalog OPDS (Perpustakaan Online)
    // Feed OPDS (Atom) dibaca modul Rust (opds.rs); di sini hanya jaringan dan tampilan: daftar katalog, isi feed (navigasi dan buku), pencarian, unduh.
    private val opdsHist = ArrayList<Pair<String, String>>()   // (alamat feed, judul) dari katalog sampai halaman sekarang
    private var opdsCat: JSONObject? = null
    private var opdsDirect = false   // dibuka langsung dari Perpustakaan Online: kembali dari halaman pertama menutup layar
    private var opdsErr = ""
    private var opdsList: LinearLayout? = null
    private var opdsMore: View? = null
    private val opdsCovers = android.util.LruCache<String, Bitmap>(48)
    private val opdsPool = java.util.concurrent.Executors.newFixedThreadPool(4)

    private fun opdsLoad(): JSONArray = OpdsStore.load(this)

    private fun opdsSave(a: JSONArray) { getSharedPreferences("opds", MODE_PRIVATE).edit().putString("cats", a.toString()).apply() }

    private fun opdsAuth(): String? {
        val c = opdsCat ?: return null
        val u = c.optString("user")
        if (u.isBlank()) return null
        return "Basic " + Base64.encodeToString((u + ":" + c.optString("pass")).toByteArray(), Base64.NO_WRAP)
    }

    /** Ambil satu feed: (isi, alamat akhir setelah pengalihan). Pesan galat disimpan di [opdsErr]. */
    private fun opdsHttp(url: String): Pair<String, String>? {
        return try {
            val c = java.net.URL(url.replaceFirst(Regex("^http://"), "https://")).openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = true
            c.connectTimeout = 20000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Versailles/1.0 (OPDS)")
            c.setRequestProperty("Accept", "application/atom+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5")
            opdsAuth()?.let { c.setRequestProperty("Authorization", it) }
            val code = c.responseCode
            if (code !in 200..299) { opdsErr = if (code == 401 || code == 403) Lang.t("HTTP $code (katalog ini butuh akun: tekan lama katalog lalu pilih Ubah untuk mengisi pengguna dan kata sandi; Standard Ebooks: pengguna = email Patrons Circle, kata sandi kosong)", "HTTP $code (this catalog needs an account: long-press it and choose Edit to enter username and password; Standard Ebooks: username = Patrons Circle email, empty password)") else "HTTP $code"; return null }
            val body = c.inputStream.use { it.readBytes() }
            Pair(String(body, Charsets.UTF_8), c.url.toString())
        } catch (e: java.net.UnknownHostException) {
            opdsErr = Lang.t("alamat situs tidak ditemukan (DNS). Coba matikan/ganti VPN atau DNS pribadi, lalu Coba lagi", "site address not found (DNS). Turn off or change VPN/private DNS, then try again"); null
        } catch (e: Throwable) { opdsErr = e.message ?: e.javaClass.simpleName; null }
    }

    private var catPage = 0

    private fun opdsShowCatalogs() {
        opdsHist.clear(); opdsCat = null; opdsList = null; opdsMore = null
        box.removeAllViews()
        box.addView(title("Katalog OPDS"))
        box.addView(small("Jelajahi dan unduh buku dari katalog OPDS. Ketuk katalog untuk membukanya; tekan lama untuk mengubah atau menghapus."))
        box.addView(btn("Tambah Katalog", null) { opdsEditDialog(-1) })
        val cats = opdsLoad()
        val pg = Pager.window(cats.length(), catPage)
        catPage = pg.page
        for (i in pg.from until pg.to) {
            val c = cats.getJSONObject(i)
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); Ed.card(this, sch)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
                addView(TextView(context).apply { text = c.optString("name"); M3.Type.apply(this, M3.Type.R.BodyLarge, cFg); typeface = Typeface.DEFAULT_BOLD })
                val d = c.optString("desc")
                if (d.isNotBlank()) addView(small(d))
                addView(small(c.optString("url")))
                setOnClickListener { opdsOpenCatalog(c) }
                setOnLongClickListener { opdsManageDialog(i); true }
            })
        }
        if (pg.pages > 1) box.addView(Pager.bar(this, sch, pg, { FBuilder(this) { pal } }) { catPage = it; opdsShowCatalogs(); box.getChildAt(0)?.let { top -> Pager.scrollToTop(top, box) } })
    }

    private fun opdsManageDialog(i: Int) {
        FBuilder(this) { pal }.setItems(arrayOf(Lang.t("Ubah", "Edit"), "Buka situs di browser", "Hapus")) { _, which ->
            if (which == 0) opdsEditDialog(i)
            else if (which == 1) opdsOpenInBrowser(opdsLoad().getJSONObject(i).optString("url"))
            else { val a = opdsLoad(); a.remove(i); opdsSave(a); opdsShowCatalogs() }
        }.show()
    }

    private fun opdsEditDialog(idx: Int) {
        val cats = opdsLoad()
        val old = if (idx >= 0) cats.optJSONObject(idx) else null
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val n = edit(Lang.t("Nama katalog", "Catalog name")); n.setText(old?.optString("name") ?: "")
        val u = edit("Alamat feed OPDS (https://…)"); u.setText(old?.optString("url") ?: "")
        val us = edit(Lang.t("Pengguna (opsional)", "Username (optional)")); us.setText(old?.optString("user") ?: "")
        val pw = edit("Kata sandi (opsional)"); pw.setText(old?.optString("pass") ?: "")
        pw.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        for (v in listOf(n, u, us, pw)) lay.addView(v)
        FBuilder(this) { pal }.setTitle(if (old == null) "Tambah Katalog" else "Ubah Katalog").setView(lay)
            .setPositiveButton("Simpan") { _, _ ->
                var url = u.text.toString().trim()
                if (url.isNotEmpty() && !url.contains("://")) url = "https://$url"
                if (!url.startsWith("http")) { toast("Alamat harus diawali http:// atau https://"); return@setPositiveButton }
                val o = JSONObject().put("name", n.text.toString().trim().ifBlank { Uri.parse(url).host ?: url })
                    .put("desc", old?.optString("desc") ?: "").put("url", url)
                    .put("user", us.text.toString().trim()).put("pass", pw.text.toString())
                if (idx >= 0) cats.put(idx, o) else cats.put(o)
                opdsSave(cats); opdsShowCatalogs()
            }.setNegativeButton("Batal", null).show()
    }

    private fun opdsOpenCatalog(c: JSONObject) {
        opdsCat = c
        opdsHist.clear()
        opdsOpen(c.optString("url"), c.optString("name"))
    }

    private fun opdsOpen(url: String, label: String) { opdsHist.add(url to label); opdsFeed(url, label, false) }

    /** Kembali satu tingkat; false bila sedang di daftar katalog (layar boleh ditutup). */
    private fun opdsGoBack(): Boolean {
        if (opdsCat == null) return false
        if (opdsHist.size > 1) {
            opdsHist.removeAt(opdsHist.size - 1)
            val last = opdsHist[opdsHist.size - 1]
            opdsFeed(last.first, last.second, false)
            return true
        }
        if (opdsDirect) return false
        opdsShowCatalogs()
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (mode == "opds" && opdsGoBack()) return
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun opdsFeed(url: String, label: String, append: Boolean) {
        if (!append) {
            box.removeAllViews()
            val sp = SpinnerDrawable(sch.primary, dp(40))
            box.addView(ImageView(this).apply { setImageDrawable(sp); scaleType = ImageView.ScaleType.CENTER; contentDescription = Lang.t("Memuat $label", "Loading $label") },
                LinearLayout.LayoutParams(-1, resources.displayMetrics.heightPixels / 2))
            sp.start()
            // setelah posisinya diketahui, tinggi diatur supaya titik tengahnya sama dengan titik tengah layar
            val spot = box.getChildAt(box.childCount - 1)
            spot.post {
                val at = IntArray(2); spot.getLocationInWindow(at)
                spot.layoutParams = spot.layoutParams.apply { height = (window.decorView.height - 2 * at[1]).coerceAtLeast(dp(80)) }
            }
        }
        else (opdsMore as? Button)?.let { it.isEnabled = false; it.text = "Memuat…" }
        thread {
            val r = opdsHttp(url)
            val j = r?.let { try { JSONObject(core.opdsParse(it.first, it.second) ?: "{}") } catch (e: Throwable) { null } }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (j == null || j.optJSONArray("entries") == null) opdsFail(url, label, append) else opdsRender(j, label, append)
            }
        }
    }

    private fun opdsFail(url: String, label: String, append: Boolean) {
        val msg = Lang.t("Gagal memuat katalog: ", "Couldn't load catalog: ") + opdsErr.ifBlank { Lang.t("balasan bukan feed OPDS", "the reply is not an OPDS feed") }
        if (append) {
            toast(msg)
            (opdsMore as? Button)?.let { it.isEnabled = true; it.text = "Muat lebih banyak" }
            return
        }
        box.removeAllViews()
        box.addView(btn("Kembali", null) { if (!opdsGoBack()) finish() })
        box.addView(title(label))
        box.addView(small(msg + "\nAlamat: " + url))
        box.addView(btn("Coba lagi", null) { opdsFeed(url, label, false) })
        box.addView(btn("Buka situs di browser", null) { opdsOpenInBrowser(url) })
    }

    /** Alamat situs (halaman web) untuk sebuah feed (aturannya di Rust: opds.rs). */
    private fun opdsWebUrl(feed: String): String = (if (EpubCore.available) core.opdsWebUrl(feed) else null) ?: feed

    private fun opdsOpenInBrowser(feed: String) {
        startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("url", opdsWebUrl(feed)))
    }

    private fun opdsRender(j: JSONObject, label: String, append: Boolean) {
        val entries = j.optJSONArray("entries") ?: JSONArray()
        if (!append) {
            box.removeAllViews()
            box.addView(btn("Kembali", null) { if (!opdsGoBack()) finish() })
            box.addView(title(j.optString("title").ifBlank { label }))
            val s = j.optString("search")
            if (s.isNotBlank()) opdsSearchRow(s)
            val lst = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            box.addView(lst)
            opdsList = lst
            if (entries.length() == 0) lst.addView(small("Tidak ada isi di halaman ini."))
        } else {
            opdsMore?.let { (it.parent as? ViewGroup)?.removeView(it) }
            opdsMore = null
        }
        val lst = opdsList ?: return
        for (i in 0 until entries.length()) lst.addView(opdsEntryView(entries.getJSONObject(i)))
        val nxt = j.optString("next")
        if (nxt.isNotBlank()) {
            val b = btn("Muat lebih banyak", null) { opdsFeed(nxt, label, true) }
            opdsMore = b
            box.addView(b)
        }
    }

    private fun opdsSearchRow(s: String) {
        val q = edit("Cari buku…")
        box.addView(q)
        // satu jalur pencarian untuk tombol "Cari" dan tombol Enter/cari di keyboard
        val search: () -> Unit = search@{
            val term = q.text.toString().trim()
            if (term.isEmpty()) return@search
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(q.windowToken, 0)
            // Standard Ebooks tanpa akun: cari di situsnya lewat browser aplikasi, buku diunduh dengan "Unduh EPUB"
            val site = core.opdsSiteSearch(s, term, opdsAuth() != null)
            if (!site.isNullOrEmpty()) {
                toast("Mencari di situs Standard Ebooks. Buka bukunya, lalu ketuk Unduh EPUB.")
                startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("url", site))
                return@search
            }
            val go = { tpl: String ->
                val u = core.opdsSearchUrl(tpl, term)
                if (u != null) opdsOpen(u, Lang.t("Cari: $term", "Search: $term"))
            }
            if (s.startsWith("osd:")) {
                toast("Mencari…")
                thread {
                    val r = opdsHttp(s.removePrefix("osd:"))
                    var tpl = r?.let { try { core.opdsSearchTemplate(it.first, it.second) } catch (e: Throwable) { null } } ?: ""
                    if (tpl.isBlank() && s.contains("gutenberg.org")) tpl = "https://m.gutenberg.org/ebooks/search.opds/?query={searchTerms}"
                    runOnUiThread { if (tpl.isBlank()) toast(if (r == null) Lang.t("Pencarian gagal dimuat: $opdsErr", "Search failed to load: $opdsErr") else "Alamat pencarian katalog ini tidak terbaca") else go(tpl) }
                }
            } else go(s)
        }
        q.inputType = InputType.TYPE_CLASS_TEXT
        q.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        q.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && (ev.keyCode == android.view.KeyEvent.KEYCODE_ENTER || ev.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
            if (enter || id == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                // Enter fisik memanggil dua kali (tekan dan lepas): cari sekali saja
                if (ev == null || ev.action == android.view.KeyEvent.ACTION_DOWN) search()
                true
            } else false
        }
        box.addView(btn("Cari", null) { search() })
    }

    /** Ekstensi berkas dari jenis MIME (atau akhiran alamat); null bila bukan format buku. */
    private fun opdsExt(a: JSONObject): String? = core.opdsExt(a.optString("type"), a.optString("href"))?.ifEmpty { null }

    private fun opdsEntryView(e: JSONObject): View {
        val ttl = e.optString("title").ifBlank { "(tanpa judul)" }
        val nav = e.optString("nav")
        val acq = e.optJSONArray("acq") ?: JSONArray()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(12), dp(12), dp(12)); Ed.box(this, sch)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        val thumb = e.optString("thumb")
        if (thumb.isNotBlank() && acq.length() > 0) {
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(sch.surfaceContainerHighest) }
            row.addView(iv, LinearLayout.LayoutParams(dp(72), dp(104)).apply { rightMargin = dp(12) })
            opdsCover(iv, thumb)
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply { text = ttl; M3.Type.apply(this, M3.Type.R.BodyLarge, cFg); typeface = Typeface.DEFAULT_BOLD })
        val au = e.optString("author")
        if (au.isNotBlank()) col.addView(small(au))
        val sm = e.optString("summary")
        if (sm.isNotBlank()) col.addView(TextView(this).apply {
            text = sm; maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
            M3.Type.apply(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant)
        })
        if (acq.length() > 0) {
            val fmts = (0 until acq.length()).map { acq.getJSONObject(it) }.filter { opdsExt(it) != null && "kepub" !in it.optString("type") }
                .sortedBy { if (opdsExt(it) == "epub") 0 else 1 }.distinctBy { opdsExt(it) }.take(3)
            if (fmts.isEmpty()) {
                col.addView(small("Tidak ada format yang bisa diunduh."))
            } else {
                for (a in fmts) col.addView(btn(Lang.t("Unduh ", "Download ") + (opdsExt(a) ?: "").uppercase(), "download") { opdsDownload(a, ttl) })
            }
        }
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (nav.isNotBlank() && acq.length() == 0) {
            row.addView(TextView(this).apply { text = "›"; textSize = M3.ui(24f); setTextColor(sch.onSurfaceVariant); gravity = Gravity.CENTER })
            row.setOnClickListener { opdsOpen(nav, ttl) }
        }
        return row
    }

    private fun opdsCover(iv: ImageView, url: String) {
        opdsCovers.get(url)?.let { iv.setImageBitmap(it); return }
        opdsPool.execute {
            val bmp = try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Versailles/1.0 (OPDS)")
                val b = c.inputStream.use { it.readBytes() }
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                var s = 1
                while (o.outWidth / s > 400) s *= 2
                BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
            } catch (e: Throwable) { null }
            if (bmp != null) { opdsCovers.put(url, bmp); runOnUiThread { iv.setImageBitmap(bmp) } }
        }
    }

    private fun opdsDownload(a: JSONObject, ttl: String) {
        val href = a.optString("href")
        val ext = opdsExt(a) ?: "epub"
        val name = (core.safeTitle(ttl, "buku") ?: "buku") + "." + ext
        toast("Memeriksa tautan unduhan…")
        val auth = opdsAuth()
        thread {
            val (real, why) = opdsResolve(href, auth)
            runOnUiThread {
                // tetap ditolak: tawarkan browser aplikasi, yang menangani halaman perantara seperti browser biasa
                if (real == null && why == VERIFY) {
                    toast(Lang.t("Selesaikan verifikasi untuk mengunduh", "Complete the verification to download"))
                    startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("url", seDownload(href)))
                }
                else if (real == null) androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(Lang.t("Tidak bisa diunduh langsung", "Can't download directly"))
                    .setMessage(Lang.t("Server tidak mengirim berkas: $why\n$href", "The server didn't send a file: $why\n$href"))
                    .setPositiveButton(Lang.t("Buka di browser", "Open in browser")) { _, _ ->
                        startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("url", seDownload(href)))
                    }
                    .setNegativeButton(Lang.t("Batal", "Cancel"), null).show()
                else opdsEnqueue(real, a.optString("type"), name, auth)
            }
        }
    }

    /** Alamat berkas yang sebenarnya: halaman web perantara (meta refresh) diikuti; halaman HTML tidak pernah disimpan sebagai buku. */
    private fun opdsResolve(start: String, auth: String?): Pair<String?, String> {
        dlCookies.clear()
        val direct = seDownload(start)
        val first = opdsFollow(direct, auth)
        if (first.first != null || first.second == VERIFY || direct == start) return first
        return opdsFollow(start, auth)   // cadangan: alamat asli dari katalog
    }

    /** Standard Ebooks: penanda di alamat katalog (?source=feed) DIGANTI, bukan ditambah, agar yang dikirim berkasnya. */
    private fun seDownload(u: String): String =
        if ("standardebooks.org/" in u && "/downloads/" in u) u.substringBefore('?') + "?source=download" else u

    private val VERIFY = "verifikasi"
    private val dlCookies = java.util.concurrent.ConcurrentHashMap<String, String>()   // cookie dari halaman perantara

    private fun isSe(url: String) = url.startsWith("https://standardebooks.org/")

    /** Standard Ebooks: cookie browser bawaan (hasil verifikasi) ikut dikirim. */
    private fun cookieHeader(url: String): String {
        val web = if (isSe(url)) android.webkit.CookieManager.getInstance().getCookie(url) ?: "" else ""
        val own = dlCookies.entries.joinToString("; ") { it.key + "=" + it.value }
        return core.mergeCookies(web, own) ?: own
    }

    /** User-Agent harus sama dengan browser tempat verifikasi dilakukan. */
    private fun downloadUa(url: String): String =
        if (!isSe(url)) "Versailles/1.0 (OPDS)"
        else getSharedPreferences("browser_ua", MODE_PRIVATE).getString("ua", null)
            ?: android.webkit.WebSettings.getDefaultUserAgent(this).replace("; wv", "").replace(" Version/4.0", "")

    private fun opdsFollow(start: String, auth: String?): Pair<String?, String> {
        var url = start
        var why = Lang.t("halaman web", "web page")
        for (hop in 0 until 3) {
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", downloadUa(url))
                auth?.let { c.setRequestProperty("Authorization", it) }
                cookieHeader(url).takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Cookie", it) }
                val code = c.responseCode
                c.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }.forEach {
                    val pair = it.substringBefore(';')
                    if ('=' in pair) dlCookies[pair.substringBefore('=').trim()] = pair.substringAfter('=')
                }
                // pengalihan sudah diikuti otomatis, jadi c.url adalah alamat akhirnya
                if (core.needsVerification(c.url.toString())) { c.disconnect(); return Pair(null, VERIFY) }
                if (code !in 200..299) return Pair(null, "HTTP $code")
                if (!(c.contentType ?: "").contains("html")) { c.disconnect(); return Pair(url, "") }
                val html = c.inputStream.use { s ->
                    val buf = ByteArray(65536); var n = 0
                    while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    String(buf, 0, n, Charsets.UTF_8)
                }
                val next = core.metaRefresh(html, c.url.toString())
                if (next.isNullOrEmpty() || next == url) return Pair(null, why)
                url = next
            } catch (e: Throwable) { why = e.message ?: e.javaClass.simpleName; return Pair(null, why) }
        }
        return Pair(null, why)
    }

    private fun opdsEnqueue(href: String, type: String, name: String, auth: String?) {
        try {
            val req = android.app.DownloadManager.Request(Uri.parse(href))
                .setTitle(name)
                .setMimeType(type.ifBlank { "application/octet-stream" })
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name)
            req.addRequestHeader("User-Agent", downloadUa(href))
            auth?.let { req.addRequestHeader("Authorization", it) }
            cookieHeader(href).takeIf { it.isNotEmpty() }?.let { req.addRequestHeader("Cookie", it) }
            val id = (getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager).enqueue(req)
            try { WebLog.download(this, "dm:$id", name, href, "berjalan", "", "browser", id) } catch (e: Throwable) { }
            toast(Lang.t("Mengunduh $name ke folder Download", "Downloading $name to Downloads"))
        } catch (e: Throwable) { toast("Gagal memulai unduhan: " + (e.message ?: e.javaClass.simpleName)) }
    }

    /** Halaman tanpa gambar sampul: buat sampul sederhana (judul dan penulis di atas warna yang diturunkan dari judul) dan daftarkan sebagai gambar. */
    private fun withCover(title: String, author: String, cover: String): String {
        if (cover.isNotBlank()) return cover
        return try {
            val w = 600
            val h = 900
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cv = android.graphics.Canvas(bmp)
            val hue = (Math.abs(title.hashCode()) % 360).toFloat()
            cv.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.36f)))
            val frame = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f; color = 0x66FFFFFF }
            cv.drawRect(28f, 28f, (w - 28).toFloat(), (h - 28).toFloat(), frame)
            val tp = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = 54f
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            @Suppress("DEPRECATION")
            val tl = android.text.StaticLayout(title.take(140), tp, w - 150, android.text.Layout.Alignment.ALIGN_CENTER, 1.1f, 0f, false)
            cv.save(); cv.translate(75f, 230f); tl.draw(cv); cv.restore()
            val ap = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); textSize = 36f; typeface = Typeface.SERIF }
            @Suppress("DEPRECATION")
            val al = android.text.StaticLayout(author.take(80), ap, w - 150, android.text.Layout.Alignment.ALIGN_CENTER, 1.1f, 0f, false)
            cv.save(); cv.translate(75f, (h - 150 - al.height).toFloat()); al.draw(cv); cv.restore()
            val bos = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
            val fake = "https://data.local/cover"
            if (core.wpImage(fake, bos.toByteArray(), "image/png") != null) fake else ""
        } catch (e: Throwable) { "" }
    }

    private fun nameOf(u: Uri): String =
        (try { contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } } catch (e: Exception) { null })
            ?: "buku.epub"

    private fun readBytes(u: Uri): ByteArray? = try { contentResolver.openInputStream(u)?.use { it.readBytes() } } catch (e: Exception) { null }

    // ------------------------------------------------------------ satu buku
    private fun startTools() {
        val uri = Uri.parse(intent.getStringExtra("uri") ?: "")
        srcName = nameOf(uri)
        loader?.visibility = View.GONE
        if (centerSpin == null) centerSpin = android.widget.ImageView(this).apply { setImageDrawable(loadSpin) }.also {
            addContentView(it, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
        }
        centerSpin?.visibility = View.VISIBLE
        loadSpin.start()
        thread {
            val b = readBytes(uri)
            runOnUiThread {
                box.removeAllViews()
                if (b == null) { toast("Tidak bisa membaca file"); finish(); return@runOnUiThread }
                // Halaman disusun tersembunyi; daftar judul dan gambar dimuat dulu, baru seluruh halaman muncul sekaligus dengan fade,
                // jadi isinya tidak bertambah dan menggeser tata letak satu per satu di depan mata.
                epubBytes = b; box.alpha = 0f; pendingLoads = 2; revealed = false
                buildTools(); loadTitles(); loadImages()
                box.postDelayed({ reveal() }, 6000)   // cadangan bila ada pemuatan yang macet
            }
        }
    }

    private var loader: TextView? = null
    private val loadSpin by lazy { SpinnerDrawable(sch.primary, dp(40)) }
    private var centerSpin: View? = null
    private var asDialog = false
    private var pendingLoads = 0
    private var revealed = true

    private fun loadDone() { pendingLoads--; if (pendingLoads <= 0) reveal() }

    /** Tampilkan halaman Alat yang sudah lengkap: teks "Memuat…" memudar keluar, isi memudar masuk. */
    private fun reveal() {
        if (revealed) return
        revealed = true
        centerSpin?.let { c -> c.animate().alpha(0f).setDuration(160).withEndAction { c.visibility = View.GONE; c.alpha = 1f; loadSpin.stop() }.start() }
        loader?.let { l -> l.animate().alpha(0f).setDuration(160).withEndAction { l.visibility = View.GONE; l.alpha = 1f; loadSpin.stop() }.start() }
        box.animate().alpha(1f).setStartDelay(120).setDuration(340).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
            .withEndAction { box.animate().setStartDelay(0) }.start()
    }

    private fun buildTools() {
        core.mergeClear(); addNames.clear()
        box.addView(title(Lang.t("Alat EPUB — $srcName", "EPUB tools — $srcName")))
        box.addView(small("Hasil ditampilkan dulu sebagai pratinjau (bisa dibatalkan), lalu disimpan sebagai file baru; file asli tidak diubah."))

        box.addView(head("Tambah judul / file"))
        box.addView(small("Sisipkan satu atau beberapa EPUB sebagai judul baru di dalam buku ini, tepat setelah judul yang Anda pilih. Pilih posisinya di bawah; hasil disimpan sebagai file baru."))
        spAfter = Spinner(this); themeSpinner(spAfter); box.addView(spAfter)
        box.addView(btn("Pilih EPUB yang ditambahkan…") { pickAdd.launch(arrayOf("*/*")) })
        tAdd = small(""); renderAdd(); box.addView(tAdd)
        box.addView(btn(Lang.t("Kosongkan pilihan", "Clear selection")) { core.mergeClear(); addNames.clear(); renderAdd() })
        box.addView(btn("Tambahkan & simpan…") { runTambah() })

        box.addView(head("Gambar di buku"))
        imgBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(imgBox)
        eHapus = edit("Hapus gambar (nomor: 3 · 1,4,6-8 · semua)"); box.addView(eHapus)
        eGantiNo = num("Ganti gambar nomor…"); box.addView(eGantiNo)
        box.addView(btn("Pilih gambar pengganti…") {
            if (eGantiNo.text.toString().toIntOrNull() == null) toast("Isi nomor gambar dulu") else { pickFor = "ganti"; pickImage.launch("image/*") }
        })
        tGanti = small(""); box.addView(tGanti)

        box.addView(report)
        box.addView(btn("Terapkan & simpan…") { runApply() })
        box.addView(head(Lang.t("Pisah EPUB gabungan", "Split merged EPUB")))
        box.addView(small("Memisahkan buku berdasarkan judul tingkat-1 di daftar isi; tiap bagian disimpan ke folder yang Anda pilih."))
        box.addView(btn("Pisahkan…") { runSplit() })
        box.addView(head("Pisah per jumlah bab"))
        box.addView(small("Untuk buku yang daftar isinya datar (tanpa pengelompokan): dipecah tiap N bab menjadi buku-buku terpisah, sesuai urutan baca."))
        val ePer = edit("Jumlah bab per buku", 1).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("20") }
        box.addView(ePer)
        box.addView(btn("Pisahkan per N bab…") {
            val n = ePer.text.toString().trim().toIntOrNull() ?: 0
            if (n <= 0) toast("Isi jumlah bab per buku (angka lebih dari 0)") else runSplitN(n)
        })
        cardify()
    }

    private fun renderAdd() {
        tAdd.text = if (addNames.isEmpty()) "Belum ada EPUB dipilih (boleh lebih dari satu; urutan sesuai pilihan)."
        else addNames.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")
    }

    private fun onAddPicked(list: List<Uri>?) {
        if (list.isNullOrEmpty()) return
        thread {
            for (u in list) {
                val b = readBytes(u)
                val t = if (b == null) null else try { core.mergeAdd(b) } catch (e: Throwable) { null }
                runOnUiThread {
                    if (t == null) toast(Lang.t("Gagal: ${nameOf(u)} — ${core.lastMessage() ?: ""}", "Failed: ${nameOf(u)} — ${core.lastMessage() ?: ""}"))
                    else { addNames.add(t.ifEmpty { nameOf(u).substringBeforeLast('.') }); renderAdd() }
                }
            }
        }
    }

    private fun runTambah() {
        if (addNames.isEmpty()) { toast("Pilih EPUB yang mau ditambahkan dulu"); return }
        val ad = spAfter.adapter
        if (ad == null || ad.count == 0) { toast("Daftar judul belum termuat"); return }
        val after = spAfter.selectedItemPosition
        report.text = "Menambahkan…"
        thread {
            val out = try { core.tambahJudul(epubBytes!!, after, JSONArray(addNames).toString()) } catch (e: Throwable) { null }
            val msg = core.lastMessage() ?: ""
            runOnUiThread {
                if (out == null) report.text = Lang.t("Gagal: $msg", "Failed: $msg")
                else preview(out, msg, "_tambah.epub")
            }
        }
    }

    private fun loadTitles() {
        thread {
            val js = try { core.titles(epubBytes!!) } catch (e: Throwable) { null }
            runOnUiThread { try {
                if (js == null) return@runOnUiThread
                val o = JSONObject(js)
                val a = o.getJSONArray("titles")
                val posItems = mutableListOf("Di paling awal (sebelum judul 1)")
                for (i in 0 until a.length()) posItems.add(Lang.t("Setelah ${a.getJSONObject(i).optInt("no")}. ${a.getJSONObject(i).optString("title")}", "After ${a.getJSONObject(i).optInt("no")}. ${a.getJSONObject(i).optString("title")}"))
                spAfter.adapter = spinnerAdapter(posItems)
                spAfter.setSelection(posItems.size - 1)
            } finally { loadDone() } }
        }
    }

    private fun loadImages() {
        imgBox.removeAllViews()
        imgBox.addView(spinnerImage(this, sch.primary, dp(24)).apply { layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(8); bottomMargin = dp(8) } })
        thread {
            val js = try { core.images(epubBytes!!) } catch (e: Throwable) { null }
            val msg = core.lastMessage() ?: ""
            runOnUiThread { try { imgBox.removeAllViews(); if (js == null) imgBox.addView(small(Lang.t("Gagal membaca gambar: $msg", "Couldn't read image: $msg"))) else showImages(JSONArray(js)) } finally { loadDone() } }
        }
    }

    private fun showImages(a: JSONArray) {
        if (a.length() == 0) { imgBox.addView(small("Tidak ada gambar di bab buku ini.")); return }
        var row: LinearLayout? = null
        for (i in 0 until a.length()) {
            if (i % 3 == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; imgBox.addView(row) }
            val o = a.getJSONObject(i)
            // latar gambar: warna polos, sudut siku (tanpa radius)
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(8), dp(8), dp(8), dp(10)); background = android.graphics.drawable.ColorDrawable(sch.surfaceContainerHighest) }
            val bmp = thumb(o.optString("thumb"))
            if (bmp != null) cell.addView(ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP; layoutParams = LinearLayout.LayoutParams(-1, dp(120)) })
            else cell.addView(TextView(this).apply { text = o.optString("mime").substringAfter('/'); gravity = Gravity.CENTER; setTextColor(sch.onSurfaceVariant); layoutParams = LinearLayout.LayoutParams(-1, dp(120)) })
            val isCur = o.optBoolean("cover", false)   // sampul saat ini: ditampilkan dengan tanda, tanpa nomor (tidak bisa kena Hapus/Ganti gambar yang memakai nomor)
            cell.addView(TextView(this).apply { text = (if (isCur) "Sampul saat ini" else "No. ${o.optInt("no")}") + " · ${o.optInt("w")}×${o.optInt("h")} · ${o.optInt("kb")} KB"; M3.Type.apply(this, M3.Type.R.LabelMedium, if (isCur) sch.primary else sch.onSurfaceVariant); gravity = Gravity.CENTER })
            // jarak antar grid: 5dp tiap sisi sel -> 10dp antar gambar, baik mendatar maupun menurun
            row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
        }
        val rest = a.length() % 3
        if (rest != 0) for (k in rest until 3) row!!.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
    }

    private fun thumb(uri: String): Bitmap? {
        if (!uri.startsWith("data:")) return null
        return try {
            val b = Base64.decode(uri.substringAfter(','), Base64.DEFAULT)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            if (o.outWidth <= 0) return null
            var s = 1; while (o.outWidth / (s * 2) >= 360) s *= 2
            BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
        } catch (e: Throwable) { null }
    }

    private fun onImagePicked(u: Uri) {
        thread {
            val b = readBytes(u)
            runOnUiThread {
                if (b == null) { toast("Gagal membaca gambar"); return@runOnUiThread }
                val f = nameOf(u) to Base64.encodeToString(b, Base64.NO_WRAP)
                when (pickFor) {
                    "ganti" -> { gantiFiles[eGantiNo.text.toString().toInt()] = f; tGanti.text = gantiFiles.entries.joinToString("\n") { Lang.t("nomor ${it.key} → ${it.value.first}", "number ${it.key} → ${it.value.first}") } }
                }
            }
        }
    }

    private fun lines(e: EditText) = e.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun collectOpts(): JSONObject? {
        val o = JSONObject()
        o.put("buang", JSONArray())
        o.put("ubah", JSONArray())
        o.put("buang_baris", JSONArray())
        o.put("teks", JSONArray())
        o.put("gambar", JSONArray())
        o.put("hapus_gambar", eHapus.text.toString().trim())
        val ganti = JSONArray()
        for ((no, f) in gantiFiles) ganti.put(JSONObject().put("nomor", no).put("file", f.second))
        o.put("ganti_gambar", ganti)
        o.put("hapus_judul", JSONArray())
        o.put("sampul", "")
        o.put("sampul_nomor", 0)
        o.put("sampul_file", "")
        o.put("penulis", "")
        o.put("spasi", false)
        return o
    }

    private fun runApply() {
        val o = collectOpts() ?: return
        report.text = "Memproses…"
        thread {
            val out = try { core.applyOpts(epubBytes!!, o.toString()) } catch (e: Throwable) { null }
            val msg = core.lastMessage() ?: ""
            runOnUiThread {
                if (out == null) report.text = Lang.t("Gagal: $msg", "Failed: $msg")
                else preview(out, msg, "_rapi.epub")
            }
        }
    }

    private fun runSplit() {
        report.text = "Memisahkan…"
        thread {
            val n = try { core.splitRun(epubBytes!!) } catch (e: Throwable) { -1 }
            val msg = core.lastMessage() ?: ""
            runOnUiThread {
                if (n <= 0) report.text = Lang.t("Gagal: $msg", "Failed: $msg")
                else { report.text = Lang.t("Dipisah menjadi $n buku. Pilih folder tujuan.", "Split into $n books. Choose a destination folder."); pickTree.launch(null) }
            }
        }
    }

    private fun runSplitN(n: Int) {
        report.text = Lang.t("Memisahkan per $n bab…", "Splitting every $n chapters…")
        thread {
            val cnt = try { core.splitRunN(epubBytes!!, n) } catch (e: Throwable) { -1 }
            val msg = core.lastMessage() ?: ""
            runOnUiThread {
                if (cnt <= 0) report.text = Lang.t("Gagal: $msg", "Failed: $msg")
                else { report.text = Lang.t("Dipisah menjadi $cnt buku. Pilih folder tujuan.", "Split into $cnt books. Choose a destination folder."); pickTree.launch(null) }
            }
        }
    }

    private fun writeSplits(tree: Uri) {
        thread {
            var ok = 0
            try {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                var i = 0
                while (true) {
                    val name = core.splitName(i) ?: break
                    val bytes = core.splitGet(i) ?: break
                    val d = DocumentsContract.createDocument(contentResolver, parent, "application/epub+zip", name) ?: break
                    contentResolver.openOutputStream(d)?.use { it.write(bytes) }
                    ok++; i++
                }
            } catch (e: Exception) { runOnUiThread { toast(Lang.t("Gagal menyimpan: ${e.message}", "Couldn't save: ${e.message}")) } }
            runOnUiThread { report.text = Lang.t("Tersimpan $ok buku di:\n${treePath(tree)}", "Saved $ok books to:\n${treePath(tree)}"); toast(Lang.t("Tersimpan $ok buku di ${treePath(tree)}", "Saved $ok books to ${treePath(tree)}")) }
        }
    }

    private fun writeOut(uri: Uri) {
        val bytes = pendingOut ?: return
        thread {
            val ok = try { contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null } catch (e: Exception) { false }
            runOnUiThread {
                if (!ok) { toast("Gagal menyimpan"); return@runOnUiThread }
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { }
                savedUri = uri
                val orig: String? = if (mode == "tools") intent.getStringExtra("uri") else null
                setResult(RESULT_OK, Intent().putExtra("saved", uri.toString()).putExtra("orig", orig))
                if (mode == "wattpad" && wpQueue.isNotEmpty()) { toast("Tersimpan. Lanjut ke cerita berikutnya…"); nextStory(); return@runOnUiThread }
                toast("Tersimpan. Menutup alat dan membuka hasilnya…")
                finish()
            }
        }
    }

    // ------------------------------------------------------------ pratinjau sebelum simpan
    private fun sizeText(n: Int): String =
        if (n >= 1048576) String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0) else "${n / 1024} KB"

    private fun preview(out: ByteArray, msg: String, suffix: String) {
        report.text = "Menyiapkan pratinjau…"
        val before = epubBytes
        thread {
            val a = try { if (before == null) null else core.ringkas(before) } catch (e: Throwable) { null }
            val b = try { core.ringkas(out) } catch (e: Throwable) { null }
            runOnUiThread { showPreview(out, msg, suffix, a, b, before?.size ?: 0) }
        }
    }

    private fun showPreview(out: ByteArray, msg: String, suffix: String, a: String?, b: String?, oldSize: Int) {
        val ja = try { if (a == null) null else JSONObject(a) } catch (e: Exception) { null }
        val jb = try { if (b == null) null else JSONObject(b) } catch (e: Exception) { null }
        val sb = StringBuilder()
        if (ja != null && jb != null) {
            sb.append(Lang.t("Sebelum → sesudah\n", "Before → after\n"))
            sb.append(Lang.t("Bab: ${ja.optInt("bab")} → ${jb.optInt("bab")}\n", "Chapters: ${ja.optInt("bab")} → ${jb.optInt("bab")}\n"))
            sb.append(Lang.t("Judul: ${ja.optInt("judul")} → ${jb.optInt("judul")}\n", "Titles: ${ja.optInt("judul")} → ${jb.optInt("judul")}\n"))
            sb.append(Lang.t("Gambar: ${ja.optInt("gambar")} → ${jb.optInt("gambar")}\n", "Images: ${ja.optInt("gambar")} → ${jb.optInt("gambar")}\n"))
            sb.append(Lang.t("Ukuran: ${sizeText(oldSize)} → ${sizeText(out.size)}\n", "Size: ${sizeText(oldSize)} → ${sizeText(out.size)}\n"))
            sb.append((if (Lang.english) "Cover: " else "Sampul: ") + "${if (ja.optBoolean("sampul")) Lang.t("ada", "yes") else Lang.t("tidak ada", "none")} → ${if (jb.optBoolean("sampul")) Lang.t("ada", "yes") else Lang.t("tidak ada", "none")}\n")
        } else sb.append(Lang.t("Ukuran hasil: ${sizeText(out.size)}\n", "Result size: ${sizeText(out.size)}\n"))
        sb.append("\nPerubahan:\n").append(msg.ifBlank { Lang.t("(tidak ada catatan)", "(no notes)") })
        val daftar = jb?.optJSONArray("daftar")
        if (daftar != null && daftar.length() > 0) {
            sb.append(Lang.t("\n\nDaftar judul hasil:\n", "\n\nResulting titles:\n"))
            for (i in 0 until minOf(daftar.length(), 15)) {
                val it2 = daftar.optJSONArray(i) ?: continue
                sb.append("${i + 1}. ${it2.optString(0)} (${it2.optInt(1)} ${Lang.t("bab", "chapters")})\n")
            }
            if (daftar.length() > 15) sb.append(Lang.t("… dan ${daftar.length() - 15} judul lain\n", "… and ${daftar.length() - 15} more titles\n"))
        }
        val batal = { report.text = "Dibatalkan. File asli tidak diubah dan tidak ada yang disimpan." }
        FBuilder(this) { pal }.setTitle("Pratinjau hasil")
            .setMessage(sb.toString())
            .setPositiveButton("Simpan…") { _, _ -> report.text = msg; pendingOut = out; saveOut.launch(srcName.removeSuffix(".epub") + suffix) }
            .setNegativeButton("Batal") { _, _ -> batal() }
            .setOnCancelListener { batal() }
            .show()
    }

    // ------------------------------------------------------------ proses banyak EPUB
    private fun showBatchSel() {
        val t = bSrcTree
        tBSrc.text = when {
            t != null -> Lang.t("Sumber: folder ${treeName(t)} (semua file .epub di dalamnya, tanpa subfolder)", "Source: folder ${treeName(t)} (all .epub files in it, no subfolders)")
            bSrcFiles.isNotEmpty() -> Lang.t("Sumber: ${bSrcFiles.size} file dipilih", "Source: ${bSrcFiles.size} files selected")
            else -> "Sumber belum dipilih."
        }
        val same = cBSame.isChecked && t != null
        val o = bOutTree
        tBOut.text = if (same) "Hasil disimpan di folder sumber." else if (o != null) Lang.t("Folder hasil:\n${treePath(o)}", "Output folder:\n${treePath(o)}") else "Folder hasil belum dipilih."
    }

    private fun buildBatch() {
        box.addView(title("Proses banyak EPUB"))
        box.addView(small("Terapkan beberapa proses sekaligus ke satu folder EPUB (atau beberapa file pilihan). Hasilnya disimpan sebagai file baru berakhiran _rapi.epub; file asli tidak diubah. Satu laporan ditampilkan di akhir."))
        box.addView(head("Sumber dan folder hasil"))
        tBSrc = small(""); box.addView(tBSrc)
        box.addView(btn("Pilih folder berisi EPUB…") { pickBSrcTree.launch(null) })
        box.addView(btn("Atau pilih beberapa file EPUB…") { pickBSrcFiles.launch(arrayOf("*/*")) })
        cBSame = CheckBox(this).themed(false).apply { text = "simpan hasil di folder sumber (bila sumbernya folder)"; isChecked = true }
        cBSame.setOnCheckedChangeListener { _, _ -> showBatchSel() }
        box.addView(cBSame)
        tBOut = small(""); box.addView(tBOut)
        box.addView(btn("Pilih folder hasil…") { pickBOutTree.launch(null) })
        box.addView(head("Proses yang dijalankan"))
        cBFix = CheckBox(this).themed(false).apply { text = "periksa & perbaiki otomatis (gambar/tautan putus, bab kosong, daftar isi)" }
        box.addView(cBFix)
        cBSpasi = CheckBox(this).themed(false).apply { text = "rapikan spasi, baris kosong, indentasi"; isChecked = true }
        box.addView(cBSpasi)
        eBJarak = edit(Lang.t("Jarak antar paragraf (em), bawaan 1.0", "Paragraph spacing (em), default 1.0")); box.addView(eBJarak)
        eBBaris = edit(Lang.t("Tinggi baris, contoh 1.7", "Line height, e.g. 1.7")); box.addView(eBBaris)
        cBRata = CheckBox(this).themed(false).apply { text = "rata kiri-kanan" }; box.addView(cBRata)
        box.addView(head("Sampul"))
        rgBSampul = RadioGroup(this).apply {
            listOf("sampul tidak diubah" to "", "buat otomatis jika belum ada sampul" to "otomatis",
                "buat sampul teks (judul + penulis)" to "buat", "acak dari gambar buku" to "acak", "hapus sampul dari semua file yang dipilih" to "hapus")
                .forEachIndexed { i, (label, tag) -> addView(RadioButton(context).themed(true).apply { id = 3000 + i; text = label; this.tag = tag; isChecked = i == 1 }) }
        }
        box.addView(rgBSampul)
        eBPenulis = edit("Penulis (kosong = tidak diubah)"); box.addView(eBPenulis)
        box.addView(head(Lang.t("Jalankan", "Run")))
        box.addView(report)
        box.addView(btn("Mulai proses") { startBatch() })
        box.addView(btn("Hentikan") { if (bBusy) { bCancel = true; toast("Berhenti setelah file yang sedang diproses…") } else toast("Tidak ada proses berjalan") })
        showBatchSel()
        cardify()
    }

    private fun listEpubs(tree: Uri): List<Pair<Uri, String>> {
        val out = mutableListOf<Pair<Uri, String>>()
        try {
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            contentResolver.query(kids, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: ""
                    val mime = c.getString(2) ?: ""
                    val low = name.lowercase()
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR && low.endsWith(".epub") && !low.endsWith("_rapi.epub"))
                        out.add(DocumentsContract.buildDocumentUriUsingTree(tree, id) to name)
                }
            }
        } catch (e: Exception) { }
        return out.sortedBy { it.second.lowercase() }
    }

    private fun startBatch() {
        if (bBusy) { toast("Proses sedang berjalan"); return }
        val sel = rgBSampul.findViewById<RadioButton>(rgBSampul.checkedRadioButtonId)?.tag as? String ?: ""
        val author = eBPenulis.text.toString().trim()
        if (!cBFix.isChecked && !cBSpasi.isChecked && sel.isEmpty() && author.isEmpty()) { toast("Pilih minimal satu proses"); return }
        val tree = bSrcTree
        val srcFiles = bSrcFiles
        if (tree == null && srcFiles.isEmpty()) { toast("Pilih folder atau file EPUB dulu"); return }
        val outTree = if (cBSame.isChecked && tree != null) tree else bOutTree
        if (outTree == null) { toast("Pilih folder hasil dulu"); return }
        val o = JSONObject()
        o.put("perbaiki", cBFix.isChecked)
        o.put("spasi", cBSpasi.isChecked)
        o.put("jarak", eBJarak.text.toString().toDoubleOrNull() ?: 0.0)
        o.put("baris", eBBaris.text.toString().toDoubleOrNull() ?: 0.0)
        o.put("rata", cBRata.isChecked)
        o.put("sampul", sel)
        o.put("penulis", author)
        val opts = o.toString()
        bBusy = true; bCancel = false
        report.text = "Membaca daftar file…"
        thread {
            val files: List<Pair<Uri, String>> = if (tree != null) listEpubs(tree) else srcFiles.map { it to nameOf(it) }
            if (files.isEmpty()) {
                runOnUiThread { bBusy = false; report.text = "Tidak ada file .epub yang ditemukan." }
                return@thread
            }
            val lines = ArrayList<String>()
            var ok = 0
            var fail = 0
            val parent = DocumentsContract.buildDocumentUriUsingTree(outTree, DocumentsContract.getTreeDocumentId(outTree))
            for ((k, f) in files.withIndex()) {
                if (bCancel) { lines.add(Lang.t("— dihentikan; ${files.size - k} file belum diproses", "— stopped; ${files.size - k} files not processed")); break }
                val u = f.first
                val name = f.second
                status("[${k + 1}/${files.size}] $name")
                val b = readBytes(u)
                if (b == null) { fail++; lines.add(Lang.t("✗ $name — tidak bisa dibaca", "✗ $name — unreadable")); continue }
                val out = try { core.applyOpts(b, opts) } catch (e: Throwable) { null }
                val msg = (core.lastMessage() ?: "").lines().joinToString("; ")
                if (out == null) { fail++; lines.add("✗ $name — $msg"); continue }
                val outName = name.replace(Regex("(?i)\\.epub$"), "") + "_rapi.epub"
                val saved = try {
                    val d = DocumentsContract.createDocument(contentResolver, parent, "application/epub+zip", outName)
                    if (d == null) false else (contentResolver.openOutputStream(d, "wt")?.use { it.write(out) } != null)
                } catch (e: Exception) { false }
                if (saved) { ok++; lines.add("✓ $name — $msg") } else { fail++; lines.add(Lang.t("✗ $name — gagal menyimpan hasil", "✗ $name — couldn't save result")) }
            }
            runOnUiThread {
                bBusy = false
                report.text = Lang.t("Selesai: $ok berhasil, $fail gagal dari ${files.size} file.\n\n", "Done: $ok succeeded, $fail failed of ${files.size} files.\n\n") + lines.joinToString("\n\n")
                toast(Lang.t("Selesai: $ok berhasil, $fail gagal", "Done: $ok succeeded, $fail failed"))
            }
        }
    }

    // ------------------------------------------------------------ gabung
    private fun buildMerge() {
        core.mergeClear()
        box.addView(title("Gabung EPUB"))
        box.addView(small("Menggabung beberapa EPUB menjadi satu EPUB, berurutan sesuai urutan dipilih."))
        box.addView(head("Berkas yang digabung"))
        mList = small(""); renderMerge(); box.addView(mList)
        box.addView(btn("Tambah EPUB…") { pickEpubs.launch(arrayOf("*/*")) })
        box.addView(btn(Lang.t("Kosongkan", "Clear list")) { core.mergeClear(); mergeTitles.clear(); renderMerge() })
        box.addView(head(Lang.t("Hasil gabungan", "Merged result")))
        mTitle = edit("Judul gabungan"); box.addView(mTitle)
        mBab = CheckBox(this).themed(false).apply { text = "tampilkan bab tiap buku di daftar isi"; isChecked = true }; box.addView(mBab)
        box.addView(report)
        box.addView(btn("Gabung & simpan…") {
            if (mergeTitles.size < 2) { toast("Minimal 2 buku"); return@btn }
            val t = mTitle.text.toString().trim().ifEmpty { "Gabungan" }
            report.text = "Menggabung…"
            thread {
                val out = try { core.mergeRun(t, mBab.isChecked) } catch (e: Throwable) { null }
                val msg = core.lastMessage() ?: ""
                runOnUiThread {
                    if (out == null) report.text = Lang.t("Gagal: $msg", "Failed: $msg")
                    else { report.text = ""; pendingOut = out; saveOut.launch(t.replace(Regex("[\\\\/:*?\"<>|]+"), "_") + ".epub") }
                }
            }
        })
        cardify()
    }

    private fun renderMerge() {
        mList.text = if (mergeTitles.isEmpty()) "Belum ada buku. Tambahkan minimal 2 EPUB (urutan sesuai urutan dipilih)."
        else mergeTitles.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")
    }

    private fun onEpubsPicked(list: List<Uri>?) {
        if (list.isNullOrEmpty()) return
        thread {
            for (u in list) {
                val b = readBytes(u)
                val t = if (b == null) null else try { core.mergeAdd(b) } catch (e: Throwable) { null }
                runOnUiThread {
                    if (t == null) toast(Lang.t("Gagal: ${nameOf(u)} — ${core.lastMessage() ?: ""}", "Failed: ${nameOf(u)} — ${core.lastMessage() ?: ""}"))
                    else { mergeTitles.add(t.ifEmpty { nameOf(u) }); renderMerge() }
                }
            }
        }
    }

    // ------------------------------------------------------------ unduh Wattpad
    private lateinit var wpListBox: LinearLayout
    private lateinit var wpResumeBtn: Button

    private fun buildWattpad() {
        box.addView(title("Unduh Cerita"))
        box.addView(small("Satu tautan per baris: tautan cerita, tautan bab, atau angka ID Wattpad; tautan halaman web lain (mis. Privatter yang publik) juga bisa dan langsung jadi EPUB. Hasil berupa EPUB dengan semua gambarnya. Unduhan yang gagal atau terhenti di tengah jalan bisa dilanjutkan: bab dan gambar yang sudah terambil disimpan di perangkat, jadi hanya sisanya yang diunduh lagi. Untuk bacaan pribadi; hormati hak cipta penulis."))
        box.addView(head("Tautan cerita"))
        eUrls = edit("https://www.wattpad.com/story/12345-judul-cerita", 4); box.addView(eUrls)
        val saved = getSharedPreferences("s", 0).getString("wpDir", null)?.let { Uri.parse(it) }
        wpDir = saved?.takeIf { u -> contentResolver.persistedUriPermissions.any { it.uri == u && it.isWritePermission } }
        box.addView(head("Folder dan jaringan"))
        box.addView(CheckBox(this).themed(false).apply {
            text = "Unduh hanya lewat Wi-Fi / jaringan tak berbayar"; isChecked = getSharedPreferences("s", 0).getBoolean("wpDlWifi", false)
            setOnCheckedChangeListener { _, c -> getSharedPreferences("s", 0).edit().putBoolean("wpDlWifi", c).apply() }
        })
        tWpDir = small(""); box.addView(tWpDir); showWpDir()
        box.addView(btn("Pilih / ganti folder tujuan…") { wpAfterPick = null; pickWpDir.launch(wpDir) })
        box.addView(head(Lang.t("Unduhan", "Downloads")))
        box.addView(btn("Unduh") { onWpClick() })
        wpResumeBtn = btn("") { resumePending() }
        box.addView(wpResumeBtn)
        box.addView(btn("Hentikan (progres tersimpan)") {
            if (wpBusy) { wpCancel = true; toast("Berhenti setelah bab yang sedang berjalan selesai…") } else toast("Tidak ada unduhan berjalan")
        })
        box.addView(report)
        box.addView(head("Cerita yang sudah diunduh"))
        box.addView(small("Perbarui hanya mengambil bab baru; bab lama dipakai dari penyimpanan perangkat dan file EPUB-nya ditimpa."))
        wpListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(wpListBox)
        renderWpList()
        if (wpBusy || synchronized(wpLines) { wpLines.isNotEmpty() }) renderWp()   // unduhan yang masih berjalan (atau baru selesai) saat layar ditutup
        buildWpAuto()
        cardify()
    }

    private fun watchInfo(): String {
        val t = WpWatch.lastCheck(this)
        val last = if (t == 0L) Lang.t("belum pernah", "never") else java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))
        val st = if (WpWatch.enabled(this)) Lang.t("Aktif: tiap ${WpWatch.hours(this)} jam", "Active: every ${WpWatch.hours(this)} hours") + (if (WpWatch.wifiOnly(this)) Lang.t(", hanya jaringan tak berbayar", ", unmetered only") else "") else Lang.t("Nonaktif", "Inactive")
        return Lang.t("$st · terakhir dicek: $last", "$st · last checked: $last")
    }

    private fun buildWpAuto() {
        box.addView(head(Lang.t("Pembaruan otomatis", "Automatic updates")))
        box.addView(small("Memeriksa bab baru untuk semua cerita yang sudah diunduh, berkala di latar belakang, lalu memberi notifikasi. Yang diperiksa hanya daftar bab; untuk mengambil bab barunya tekan Perbarui di atas. Android bisa menunda jadwal saat hemat baterai."))
        val hoursOpts = listOf(6, 12, 24, 48)
        val cAuto = CheckBox(this).themed(false).apply { text = "Cek bab baru otomatis"; isChecked = WpWatch.enabled(this@ToolsActivity) }
        val cWifi = CheckBox(this).themed(false).apply { text = "Hanya lewat Wi-Fi / jaringan tak berbayar"; isChecked = WpWatch.wifiOnly(this@ToolsActivity) }
        val spEvery = Spinner(this).apply {
            themeSpinner(this); adapter = spinnerAdapter(hoursOpts.map { Lang.t("Setiap $it jam", "Every $it hours") })
            setSelection(hoursOpts.indexOf(WpWatch.hours(this@ToolsActivity)).coerceAtLeast(0))
        }
        tWpWatch = small(watchInfo())
        fun save() {
            getSharedPreferences("s", 0).edit()
                .putBoolean("wpAuto", cAuto.isChecked).putBoolean("wpWifi", cWifi.isChecked)
                .putInt("wpEvery", hoursOpts[spEvery.selectedItemPosition.coerceIn(0, hoursOpts.size - 1)]).apply()
            WpWatch.schedule(this, true)
            tWpWatch.text = watchInfo()
        }
        cAuto.setOnCheckedChangeListener { _, on ->
            if (on && android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                reqNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            save()
        }
        cWifi.setOnCheckedChangeListener { _, _ -> save() }
        spEvery.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (hoursOpts[pos] != WpWatch.hours(this@ToolsActivity)) save()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(cAuto); box.addView(spEvery); box.addView(cWifi)
        box.addView(btn("Cek bab baru sekarang") { runWpCheck() })
        box.addView(tWpWatch)
    }

    private fun runWpCheck() {
        if (wpBusy) { toast("Tunggu unduhan selesai dulu"); return }
        tWpWatch.text = "Memeriksa…"
        thread {
            val res = try { WpWatch.checkAll(this) { name -> runOnUiThread { tWpWatch.text = Lang.t("Memeriksa: $name…", "Checking: $name…") } } } catch (e: Throwable) { null }
            runOnUiThread {
                if (res == null) { tWpWatch.text = "Gagal memeriksa. Coba lagi."; return@runOnUiThread }
                if (res.isEmpty()) { tWpWatch.text = "Tidak ada cerita yang bisa diperiksa (belum ada unduhan, atau jaringan bermasalah)."; return@runOnUiThread }
                val sb = StringBuilder()
                for (r in res) {
                    sb.append(r.title).append(": ")
                    if (r.newCount == 0) sb.append(Lang.t("sudah terbaru (${r.total} bab)\n", "up to date (${r.total} chapters)\n"))
                    else sb.append(Lang.t("${r.newCount} bab baru — ", "${r.newCount} new chapters — ")).append(r.newTitles.take(3).joinToString(", ")).append(if (r.newTitles.size > 3) ", …" else "").append("\n")
                }
                if (res.any { it.newCount > 0 }) sb.append(Lang.t("\nTekan Perbarui pada cerita itu untuk mengunduh bab barunya.", "\nPress Update on that story to download the new chapters."))
                tWpWatch.text = sb.toString().trimEnd() + "\n" + watchInfo()
            }
        }
    }

    private fun wpRoot(): java.io.File = java.io.File(filesDir, "wp").apply { mkdirs() }
    private fun wpSdir(sid: String): java.io.File = java.io.File(wpRoot(), sid).apply { mkdirs() }
    private fun wpLoad(sid: String): JSONObject? = try {
        val f = java.io.File(wpSdir(sid), "state.json")
        if (f.exists()) JSONObject(f.readText()) else null
    } catch (e: Exception) { null }
    private fun wpSave(sid: String, o: JSONObject) { try { java.io.File(wpSdir(sid), "state.json").writeText(o.toString()) } catch (e: Exception) { } }

    // ---- catatan cerita dari tautan web (OS77, Privatter, dll.): disimpan di state.json yang sama dengan Wattpad, bertanda kind="link"
    private fun linkSid(url: String): String = "l_" + md5(url)
    private fun entryOf(sid: String, o: JSONObject): String = o.optString("url").ifEmpty { sid }
    private fun linkOldIds(o: JSONObject?): List<String> =
        o?.optJSONArray("parts")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("id") } } ?: emptyList()
    private fun linkHash(o: JSONObject?, i: Int): String = o?.optJSONArray("parts")?.optJSONObject(i)?.optString("h", "") ?: ""
    /** EPUB hasil unduhan sebelumnya bila catatannya ada dan berkasnya masih ada (supaya ditimpa, bukan dibuat baru). */
    private fun linkSavedUri(o: JSONObject?): Uri? {
        val str = o?.optString("uri", "").orEmpty()
        if (str.isEmpty()) return null
        val u = Uri.parse(str)
        return u.takeIf { nameOf(it).lowercase().endsWith(".epub") && docExists(it) }
    }
    private fun linkSave(url: String, title: String, author: String, ids: List<String>, names: List<String>, hashes: List<String>, uri: Uri, failed: Int) {
        val parr = JSONArray()
        for (i in ids.indices) parr.put(JSONObject().put("id", ids[i]).put("t", names.getOrElse(i) { "" }).put("h", hashes.getOrElse(i) { "" }))
        wpSave(linkSid(url), JSONObject().put("sid", linkSid(url)).put("kind", "link").put("url", url).put("title", title).put("author", author)
            .put("parts", parr).put("uri", uri.toString()).put("when", System.currentTimeMillis()).put("failed", failed))
    }

    private fun pendingList(): List<String> =
        (getSharedPreferences("s", 0).getString("wpPending", "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }
    private fun setPending(l: List<String>) { getSharedPreferences("s", 0).edit().putString("wpPending", l.joinToString("\n")).apply() }

    private fun cacheSize(): Long = wpRoot().walkTopDown().filter { it.isFile && !it.name.endsWith(".json") }.sumOf { it.length() }

    private var wpPage = 0

    private fun renderWpList() {
        wpListBox.removeAllViews()
        val pend = pendingList()
        wpResumeBtn.visibility = if (pend.isEmpty() || wpBusy) View.GONE else View.VISIBLE
        wpResumeBtn.text = Lang.t("Lanjutkan unduhan yang terputus (${pend.size})", "Resume interrupted downloads (${pend.size})")
        val dirs = (wpRoot().listFiles() ?: emptyArray()).filter { it.isDirectory && java.io.File(it, "state.json").exists() }
        val items = dirs.mapNotNull { d -> wpLoad(d.name)?.let { d.name to it } }.sortedByDescending { it.second.optLong("when") }
        if (items.isEmpty()) { wpListBox.addView(small("Belum ada cerita yang diunduh lewat versi ini.")); return }
        wpListBox.addView(btn(Lang.t("Perbarui semua (${items.size})", "Update all (${items.size})")) { startQueue(items.map { entryOf(it.first, it.second) }, false) })
        // paging sama seperti Rak buku; "Perbarui semua" tetap mencakup semuanya
        val pg = Pager.window(items.size, wpPage)
        wpPage = pg.page
        val from = pg.from; val to = pg.to
        for ((sid, o) in items.subList(from, to)) {
            val n = o.optJSONArray("parts")?.length() ?: 0
            val fail = o.optInt("failed")
            val unit = if (o.optString("kind") == "link") Lang.t("cerita", "stories") else Lang.t("bab", "chapters")
            val whenS = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(o.optLong("when")))
            // satu baris per cerita: keterangan di kiri, tombol perbarui (ikon) di kanan
            wpListBox.addView(LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                addView(TextView(context).apply {
                    text = o.optString("title", sid) + "\n$n $unit · $whenS" + (if (fail > 0) Lang.t(" · $fail $unit gagal", " · $fail $unit failed") else "")
                    M3.Type.apply(this, M3.Type.R.BodyMedium, cFg); setPadding(dp(16), dp(12), dp(16), dp(12))
                    Ed.box(this, sch)   // keterangan sumber: kartu tonal M3
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(ibtn("refresh") { startQueue(listOf(entryOf(sid, o)), false) }.apply { contentDescription = "Perbarui " + o.optString("title", sid) },
                    LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) })
            })
        }
        if (pg.pages > 1) wpListBox.addView(Pager.bar(this, sch, pg, { FBuilder(this) { pal } }) { wpPage = it; renderWpList(); Pager.scrollToTop(wpListBox, wpListBox) })
        val mb = cacheSize() / 1048576
        wpListBox.addView(btn(Lang.t("Hapus cache bab & gambar ($mb MB)", "Clear chapter & image cache ($mb MB)")) { confirmClearCache() })
    }

    private fun confirmClearCache() {
        if (wpBusy) { toast("Tunggu unduhan selesai dulu"); return }
        FBuilder(this) { pal }.setTitle("Hapus cache?")
            .setMessage("Bab dan gambar yang tersimpan di perangkat dihapus untuk menghemat ruang. File EPUB hasil unduhan tidak ikut terhapus, tetapi Perbarui berikutnya harus mengunduh ulang semua bab.")
            .setPositiveButton("Hapus") { _, _ ->
                wpRoot().walkTopDown().filter { it.isFile && !it.name.endsWith(".json") }.forEach { it.delete() }
                renderWpList()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun treeName(t: Uri): String {
        val n: String? = try {
            val d = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
            contentResolver.query(d, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) { null }
        return n ?: (t.lastPathSegment ?: Lang.t("folder pilihan", "chosen folder"))
    }

    /** Alamat folder yang terbaca manusia, mis. "Penyimpanan internal/Download/Buku" atau "Kartu SD (1A2B-3C4D)/Novel". */
    private fun treePath(t: Uri): String {
        return try {
            val id = DocumentsContract.getTreeDocumentId(t)          // contoh: primary:Download/Buku
            val vol = id.substringBefore(':'); val rel = id.substringAfter(':', "").trim('/')
            val root = when (vol) { "primary" -> Lang.t("Penyimpanan internal", "Internal storage"); "home" -> Lang.t("Dokumen", "Documents"); else -> Lang.t("Kartu SD ($vol)", "SD card ($vol)") }
            if (rel.isEmpty()) root else "$root/$rel"
        } catch (e: Exception) { treeName(t) }
    }

    private fun showWpDir() {
        tWpDir.text = wpDir?.let { Lang.t("Folder tujuan:\n${treePath(it)}\n(semua unduhan otomatis disimpan di sini)", "Output folder:\n${treePath(it)}\n(all downloads are saved here)") }
            ?: "Folder tujuan belum dipilih. Anda cukup memilihnya sekali; unduhan berikutnya langsung masuk ke folder yang sama."
    }

    private fun onWpClick() {
        if (wpBusy) { toast("Unduhan sedang berjalan"); return }
        val urls = eUrls.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (urls.isEmpty()) { toast("Isi tautan dulu"); return }
        startQueue(urls, true)
    }

    private fun resumePending() {
        val p = pendingList()
        if (p.isEmpty()) return
        startQueue(p, false)
    }

    private fun startQueue(urls: List<String>, openAfter: Boolean) {
        if (wpBusy) { toast("Unduhan sedang berjalan"); return }
        if (urls.isEmpty()) return
        if (wpDir == null) { toast("Pilih folder tujuan dulu (cukup sekali)"); wpAfterPick = urls to openAfter; pickWpDir.launch(null); return }
        if (wpBlockedByMetered()) { toast("Opsi hanya Wi-Fi aktif, tetapi jaringan sekarang berbayar. Sambungkan Wi-Fi dulu."); return }
        wpSummary.clear()
        wpQueue.clear(); wpQueue.addAll(urls)
        setPending((urls + pendingList()).distinct())   // gabung, bukan timpa: unduhan terputus yang lain tetap bisa dilanjutkan
        wpBusy = true; wpCancel = false
        wpOk = 0; wpFail = 0; wpSkip = 0; wpStop = 0; wpDupAll = -1
        wpLastUri = null; wpOpenAfter = openAfter; wpOrigin = this
        wpErrors.clear(); wpWarn.clear()
        synchronized(wpLines) { wpLines.clear(); wpNames.clear() }
        for (u in urls) wpLine(u, "menunggu…")
        renderWpList()
        nextStory()
    }

    override fun onResume() { super.onResume(); nightFilterView?.let { NightFilter.refresh(it) } }

    override fun onDestroy() {
        // unduhan tetap berjalan di latar belakang; layar yang dibuka lagi akan menampilkan kemajuannya
        if (live === this) live = null
        super.onDestroy()
    }

    private fun status(s: String) = runOnUiThread { report.text = s }

    /** true bila pilihan "hanya Wi-Fi" aktif sementara jaringan yang dipakai berbayar (data seluler). */
    private fun wpBlockedByMetered(): Boolean {
        if (!getSharedPreferences("s", 0).getBoolean("wpDlWifi", false)) return false
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
        return try { cm.isActiveNetworkMetered } catch (e: Throwable) { false }
    }

    /** Notifikasi saat seluruh antrean unduhan selesai (hanya bila izin notifikasi diberikan). */
    private fun notifyWpDone(text: String) {
        try {
            val nm = androidx.core.app.NotificationManagerCompat.from(this)
            if (!nm.areNotificationsEnabled()) return
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val ch = android.app.NotificationChannel("wp_done", "Unduhan cerita selesai", android.app.NotificationManager.IMPORTANCE_DEFAULT)
                getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(ch)
            }
            val open = Intent(this, ToolsActivity::class.java).putExtra("mode", "wattpad").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = android.app.PendingIntent.getActivity(this, 7001, open, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val n = androidx.core.app.NotificationCompat.Builder(this, "wp_done")
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("Unduhan cerita selesai")
                .setContentText(text).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true).build()
            nm.notify(7001, n)
        } catch (e: Throwable) { }
    }

    private fun wpLine(key: String, s: String) {
        synchronized(wpLines) { wpLines[key] = s }
        val a = live ?: return
        a.runOnUiThread { a.renderWp() }
    }

    private fun wpName(key: String, title: String) { synchronized(wpLines) { wpNames[key] = title } }
    private fun wpTitleOf(key: String): String = synchronized(wpLines) { wpNames[key] } ?: key

    private fun renderWp() {
        val sb = StringBuilder()
        synchronized(wpLines) {
            for ((k, v) in wpLines) sb.append(wpNames[k] ?: k).append('\n').append("   ").append(v).append("\n\n")
        }
        report.text = sb.toString().trimEnd()
    }

    private fun bar(done: Int, total: Int): String {
        val n = 12
        val f = if (total <= 0) 0 else (done * n / total).coerceIn(0, n)
        return "█".repeat(f) + "░".repeat(n - f) + " " + (if (total > 0) done * 100 / total else 0) + "%"
    }

    private fun nextStory() {
        if (wpCancel) wpQueue.clear()
        if (wpQueue.isNotEmpty() && wpBlockedByMetered()) {
            // jaringan berpindah ke data seluler di tengah antrean: berhenti, sisa tetap tersimpan sebagai "terputus"
            wpLine("jaringan", Lang.t("Antrean dijeda: jaringan berbayar dan opsi hanya Wi-Fi aktif. Sambungkan Wi-Fi lalu tekan Lanjutkan.", "Queue paused: metered network and Wi-Fi only is on. Connect to Wi-Fi, then press Resume."))
            wpQueue.clear(); wpDone(); return
        }
        val u = wpQueue.removeFirstOrNull() ?: run { wpDone(); return }
        thread {
            wpCurUrl = u
            val code = try { processStory(u) } catch (e: Throwable) { wpLine(u, "[!] Error: ${e.message ?: e.javaClass.simpleName}"); 1 }
            runOnUiThread {
                when (code) {
                    0 -> wpOk++
                    2 -> wpSkip++
                    3 -> wpStop++
                    else -> { wpFail++; wpErrors.add(wpTitleOf(u)) }
                }
                if (code != 3) setPending(pendingList().filter { it != u })
                nextStory()
            }
        }
    }

    @Volatile private var wpCurUrl = ""   // alamat yang sedang diproses antrean (untuk riwayat unduhan)

    /** Dokumen bernama [name] (huruf besar/kecil diabaikan) langsung di dalam folder tujuan [tree], atau null bila tidak ada. */
    private fun findInWpDir(tree: Uri, name: String): Uri? {
        return try {
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                var hit: Uri? = null
                while (c.moveToNext()) {
                    if ((c.getString(1) ?: "").equals(name, ignoreCase = true)) { hit = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)); break }
                }
                hit
            }
        } catch (e: Exception) { null }
    }

    /** Nama yang belum dipakai di folder tujuan: "judul (2).epub", "judul (3).epub", dst. */
    private fun freeWpName(tree: Uri, base: String): String {
        var n = 2
        while (n < 1000) { val nm = "$base ($n).epub"; if (findInWpDir(tree, nm) == null) return nm; n++ }
        return "$base (${System.currentTimeMillis()}).epub"
    }

    /** Tanya pengguna (dipanggil dari thread unduhan): true = timpa file lama, false = simpan dengan nama baru.
     *  Tanpa layar yang tampil, atau bila dialog terputus, jawabannya aman: nama baru (tidak ada file yang tertimpa). */
    private fun askOverwrite(name: String): Boolean {
        if (wpDupAll >= 0) return wpDupAll == 0
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false   // jangan memblokir thread layar
        val a = live ?: return false
        val latch = java.util.concurrent.CountDownLatch(1)
        var overwrite = false
        a.runOnUiThread {
            if (a.isFinishing || a.isDestroyed) { latch.countDown(); return@runOnUiThread }
            val cb = android.widget.CheckBox(a).apply { text = "Lakukan hal yang sama untuk file berikutnya" }
            val box = android.widget.LinearLayout(a).apply { setPadding(a.dp(20), a.dp(4), a.dp(20), 0); addView(cb) }
            FBuilder(a) { a.pal }.setTitle("File sudah ada")
                .setMessage(Lang.t("\"$name\" sudah ada di folder tujuan. Timpa file itu atau simpan dengan nama baru?", "\"$name\" already exists in the destination. Overwrite it or save under a new name?"))
                .setView(box)
                .setPositiveButton("Timpa") { _, _ -> overwrite = true; if (cb.isChecked) wpDupAll = 0 }
                .setNegativeButton("Nama baru") { _, _ -> if (cb.isChecked) wpDupAll = 1 }
                .setCancelable(false)
                .setOnDismissListener { latch.countDown() }
                .show()
        }
        latch.await(10, java.util.concurrent.TimeUnit.MINUTES)
        return overwrite
    }

    /** Menulis EPUB langsung ke folder tujuan yang dipilih sekali di awal (tanpa dialog simpan per file).
     *  Bila nama yang sama sudah ada di folder itu, pengguna ditanya dulu: timpa atau nama baru. */
    private fun saveToWpDir(title: String, bytes: ByteArray): Uri? {
        val tree = wpDir ?: return null
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val base = core.safeTitle(title, "cerita") ?: "cerita"
        var name = "$base.epub"
        val dup = findInWpDir(tree, name)
        if (dup != null) {
            if (askOverwrite(name)) {
                val ok = try { contentResolver.openOutputStream(dup, "wt")?.use { it.write(bytes) } != null } catch (e: Exception) { false }
                if (ok) return dup
            }
            name = freeWpName(tree, base)   // pilih nama baru, atau menimpa gagal
        }
        val d = DocumentsContract.createDocument(contentResolver, parent, "application/epub+zip", name) ?: return null
        contentResolver.openOutputStream(d, "wt")?.use { it.write(bytes) } ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(d))
    }

    private fun docExists(u: Uri): Boolean = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() } ?: false
    } catch (e: Exception) { false }

    /** Cerita yang sudah pernah disimpan ditimpa di tempat; kalau berkasnya sudah tidak ada, dibuat baru di folder tujuan. */
    private fun saveStoryFile(title: String, bytes: ByteArray, existing: Uri?): Uri? {
        val r = saveStoryFileRaw(title, bytes, existing)
        if (r != null) {   // masuk ke riwayat unduhan browser (alamat sama = catatan yang sama diperbarui)
            try { WebLog.download(this, "wp:$r", nameOf(r).ifBlank { "$title.epub" }, wpCurUrl, "selesai", r.toString(), "wattpad") } catch (e: Throwable) { }
        }
        return r
    }

    private fun saveStoryFileRaw(title: String, bytes: ByteArray, existing: Uri?): Uri? {
        if (existing != null && nameOf(existing).lowercase().endsWith(".epub") && docExists(existing)) {
            try {
                val ok = contentResolver.openOutputStream(existing, "wt")?.use { it.write(bytes) } != null
                if (ok) return existing
            } catch (e: Exception) { }
        }
        return saveToWpDir(title, bytes)
    }

    private fun wpDone() {
        // layar yang memulai unduhan sudah ditutup: urusan tampilan dialihkan ke layar yang sedang tampil (kalau ada)
        val a = live
        if (a != null && a !== this) { a.wpDone(); return }
        wpBusy = false
        val folder = wpDir?.let { treePath(it) } ?: ""
        var s = Lang.t("Selesai. Berhasil: $wpOk", "Done. Succeeded: $wpOk")
        if (wpSkip > 0) s += Lang.t(" · sudah terbaru: $wpSkip", " · already up to date: $wpSkip")
        if (wpStop > 0) s += Lang.t(" · dihentikan: $wpStop (bisa dilanjutkan)", " · stopped: $wpStop (can be resumed)")
        if (wpFail > 0) s += Lang.t(" · gagal: $wpFail", " · failed: $wpFail")
        s += "\nFolder: \"$folder\""
        if (wpFail > 0) s += "\nGagal:\n" + wpErrors.joinToString("\n")
        if (wpWarn.isNotEmpty()) s += "\nPerhatian:\n" + wpWarn.joinToString("\n")
        if (a == null) {   // tidak ada layar Unduh yang tampil: cukup beri tahu lewat notifikasi
            notifyWpDone(s.lineSequence().firstOrNull() ?: "Selesai")
            return
        }
        report.text = report.text.toString() + "\n\n" + s
        renderWpList()
        val last = wpLastUri
        if (wpOpenAfter && wpOrigin === this && wpOk == 1 && wpFail == 0 && wpSkip == 0 && wpStop == 0 && wpWarn.isEmpty() && last != null) {
            setResult(RESULT_OK, Intent().putExtra("saved", last.toString()))
            toast(Lang.t("Tersimpan di $folder", "Saved to $folder"))
            finish()
        } else toast(if (wpOk > 0) Lang.t("$wpOk cerita tersimpan di $folder", "$wpOk stories saved to $folder") else if (wpSkip > 0 && wpFail == 0) "Semua cerita sudah terbaru" else "Selesai")
        notifyWpDone(s.lineSequence().firstOrNull() ?: "Selesai")
        if (wpSummary.isNotEmpty() && !isFinishing) {
            val txt = wpSummary.joinToString("\n\n")
            FBuilder(this) { pal }.setTitle("Ringkasan perubahan").setMessage(txt).setPositiveButton("OK", null).show()
        }
    }

    private fun httpGet(url: String, referer: String? = null): Pair<ByteArray, String>? {
        for (i in 0 until 4) {
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 30000; c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36")
                if (referer != null) c.setRequestProperty("Referer", referer)   // banyak situs menolak gambar tanpa asal halaman (anti hotlink)
                val code = c.responseCode
                if (code == 200) { val b = c.inputStream.use { it.readBytes() }; return b to (c.contentType ?: "") }
                c.disconnect()
                if (code == 429 || code == 500 || code == 502 || code == 503 || code == 504) { Thread.sleep(3000L * (i + 1)); continue }
                return null
            } catch (e: Exception) { Thread.sleep(2000L * (i + 1)) }
        }
        return null
    }

    /** ID cerita dari isian (pengenalan alamatnya di Rust: weburl.rs); alamat bab ditanyakan dulu ke Wattpad. */
    private fun storyId(url0: String): String? {
        val found = (if (EpubCore.available) core.wattpadId(url0) else null) ?: return null
        val id = found.substringAfter(':', "")
        if (found.startsWith("s:")) return id
        if (!found.startsWith("p:")) return null
        val r = httpGet("https://www.wattpad.com/api/v3/story_parts/$id?fields=groupId") ?: return null
        return try { JSONObject(String(r.first)).get("groupId").toString() } catch (e: Exception) { null }
    }

    private fun imgUrls(raw: String): List<String> = Regex("(?is)<img\\b[^>]*>").findAll(raw).mapNotNull { m ->
        listOf("src", "data-original", "data-src").firstNotNullOfOrNull { k ->
            Regex("(?i)(?<![\\w-])$k\\s*=\\s*([\"'])(.*?)\\1").find(m.value)?.groupValues?.get(2)?.replace("&amp;", "&")?.takeIf { it.isNotEmpty() }
        }
    }.toList()

    private fun md5(s: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Gambar diambil dari cache perangkat bila sudah pernah diunduh; kalau belum, diunduh lalu disimpan ke cache. */
    private fun fetchImage(u0: String, dir: java.io.File, referer: String? = null): Boolean {
        val u = if (u0.startsWith("//")) "https:$u0" else u0
        if (!u.startsWith("http") || !wpSeen.add(u)) return false
        val key = md5(u)
        val bf = java.io.File(dir, "i_$key")
        val cf = java.io.File(dir, "i_$key.ct")
        if (bf.exists() && bf.length() > 0) {
            val ct0 = try { cf.readText().trim() } catch (e: Exception) { "" }
            core.wpImage(u, bf.readBytes(), ct0.ifEmpty { "image/jpeg" })
            return true
        }
        Thread.sleep(if (referer == null) 400 else 120)   // Wattpad perlu jeda; situs lain tidak
        val r = httpGet(u, referer) ?: return false
        if (r.first.isEmpty()) return false
        val ct = r.second.substringBefore(';').trim().lowercase().ifEmpty { "image/jpeg" }
        try { bf.writeBytes(r.first); cf.writeText(ct) } catch (e: Exception) { }
        core.wpImage(u, r.first, ct)
        return true
    }

    /** Hasil: 0 = berhasil, 1 = gagal, 2 = sudah terbaru, 3 = dihentikan pengguna. */
    /** Muat halaman di WebView tersembunyi (menjalankan JavaScript), tunggu teksnya stabil, lalu kembalikan HTML hasil render. Null bila gagal atau waktu habis. */
    private fun fetchRendered(url: String): String? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: String? = null
        var wv: android.webkit.WebView? = null
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        fun finish(r: String?) {
            if (latch.count == 0L) return
            result = r
            try { wv?.stopLoading(); wv?.destroy() } catch (e: Throwable) { }
            wv = null
            latch.countDown()
        }
        h.post {
            try {
                val w = android.webkit.WebView(applicationContext)   // bukan layar: unduhan boleh terus jalan setelah halaman Unduh ditutup
                wv = w
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.userAgentString = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
                // WebView yang tidak ditempel ke layar berukuran 0, padahal banyak situs hanya memuat paragraf yang masuk layar: beri ukuran layar penuh
                val dm = resources.displayMetrics
                w.measure(android.view.View.MeasureSpec.makeMeasureSpec(dm.widthPixels, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(dm.heightPixels, android.view.View.MeasureSpec.EXACTLY))
                w.layout(0, 0, dm.widthPixels, dm.heightPixels)
                var started = false; var last = -1; var lastH = -1; var stable = 0; var tries = 0
                // tiap putaran: geser turun satu layar (memicu pemuatan paragraf berikutnya), lalu ukur panjang teks, tinggi halaman, dan apakah sudah di dasar
                val probe = "(function(){var d=document,b=d.body,bot=1,extra=0;" +
                    "function sc(e){if(e.scrollHeight>e.clientHeight+40){var o=getComputedStyle(e).overflowY;if(o=='auto'||o=='scroll'){e.scrollTop+=e.clientHeight*0.9;extra+=e.scrollHeight;if(e.scrollTop+e.clientHeight<e.scrollHeight-8)bot=0;}}}" +
                    "var cl=window.__fvClicks||0;" +
                    "if(b&&b.innerText.length<1500&&cl<4){var bs=d.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');" +
                    "for(var k=0;k<bs.length;k++){var e=bs[k],t=(e.innerText||e.value||'').trim();" +
                    "if(t.length>0&&t.length<40&&((/^(saya\\s+)?(setuju|mengerti|paham|lanjut|lanjutkan|oke|ok|ya|terima|accept|agree|i agree|continue|enter|proceed)\\b/i.test(t)&&(e.offsetWidth>0||e.offsetHeight>0))||/^(mulai\\s+membaca|mulai\\s+baca|baca\\s+sekarang|baca\\s+cerita|start\\s+reading|read\\s+now)$/i.test(t))){window.__fvClicks=cl+1;e.click();break;}}}" +
                    "window.scrollBy(0,window.innerHeight*0.9);" +
                    "var all=d.querySelectorAll('div,main,section,article,ul');for(var i=0;i<all.length;i++)sc(all[i]);" +
                    "if(window.scrollY+window.innerHeight<d.documentElement.scrollHeight-8)bot=0;" +
                    "return b?(b.innerText.length+','+(d.documentElement.scrollHeight+extra)+','+bot):'0,0,0'})()"
                fun poll() {
                    val cur = wv ?: return
                    if (wpCancel) { finish(null); return }
                    cur.evaluateJavascript(probe) { v ->
                        val f = v?.trim('"')?.split(',') ?: emptyList()
                        val n = f.getOrNull(0)?.toIntOrNull() ?: 0
                        val ht = f.getOrNull(1)?.toIntOrNull() ?: 0
                        val bottom = f.getOrNull(2) == "1"
                        tries++
                        if (n >= 300 && n == last && ht == lastH && bottom) stable++ else stable = 0
                        last = n; lastH = ht
                        if (stable >= 4 || tries >= 150) {
                            val labels = "(function(){var o=[],b=document.querySelectorAll('button,a,[role=button]');for(var i=0;i<b.length&&o.length<12;i++){var t=(b[i].innerText||'').trim();if(t&&t.length<40)o.push(t)}var x=((document.body&&document.body.innerText)||'').slice(0,100).replace(/\\s+/g,' ');return 'klik='+(window.__fvClicks||0)+' | awal teks: '+x+' | tombol: '+o.join(' / ')})()"
                            cur.evaluateJavascript(labels) { lb ->
                                renderDiag = try { (org.json.JSONTokener(lb ?: "\"\"").nextValue() as? String) ?: "" } catch (e: Throwable) { "" }
                                cur.evaluateJavascript("document.documentElement.outerHTML") { out ->
                                    finish(try { org.json.JSONTokener(out).nextValue() as? String } catch (e: Throwable) { null })
                                }
                            }
                        } else h.postDelayed({ poll() }, 350)   // dulu 600 ms: pengecekan lebih rapat, unduhan tiap cerita lebih cepat
                    }
                }
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: android.webkit.WebView?, u: String?) { if (!started) { started = true; poll() } }
                }
                w.loadUrl(url)
            } catch (e: Throwable) { finish(null) }
        }
        if (!latch.await(80, java.util.concurrent.TimeUnit.SECONDS)) h.post { finish(null) }
        return result
    }

    /** Skrip yang berjalan di halaman daftar cerita (alamat #/volume/…): ketuk tiap baris, catat alamat #/story/… yang terbuka, lalu kembali ke daftar. */
    private val volCrawlJs = """
(function(){
  window.__fvDone=0; window.__fvIds=[]; window.__fvProg='mulai'; window.__fvTitle=''; window.__fvAuthor='';
  var vh=location.hash;
  function sleep(ms){return new Promise(function(r){setTimeout(r,ms)})}
  function rows(){
    var m=document.querySelector('main')||document.body, out=[], all=m.querySelectorAll('*');
    for(var i=0;i<all.length;i++){
      var e=all[i];
      if(getComputedStyle(e).cursor!=='pointer')continue;
      var p=e.parentElement;
      if(p&&p!==m&&getComputedStyle(p).cursor==='pointer')continue;
      var t=(e.innerText||'').trim();
      if(t.length<15)continue;
      out.push(e);
    }
    return out;
  }
  async function waitRows(min,ms){
    var t0=Date.now();
    while(Date.now()-t0<ms){var r=rows();if(r.length>=min)return r;await sleep(250);}
    return rows();
  }
  (async function(){
    try{
      var r0=await waitRows(1,25000);
      var n=r0.length,stable=0,t0=Date.now();
      while(stable<3&&Date.now()-t0<15000){await sleep(500);var c=rows().length;if(c===n)stable++;else{n=c;stable=0;}}
      var hd=document.querySelector('main h1')||document.querySelector('main h2');
      window.__fvTitle=hd?(hd.innerText||'').trim():'';
      var f=rows()[0];
      var mm=f?/oleh\s+([^\n\u2022|]+)/i.exec(f.innerText||''):null;
      window.__fvAuthor=mm?mm[1].trim():'';
      window.__fvProg='baris='+n;
      var seen={};
      for(var i=0;i<n;i++){
        var rs=await waitRows(n,10000);
        if(i>=rs.length)break;
        window.__fvProg='baris '+(i+1)+'/'+n;
        try{rs[i].scrollIntoView()}catch(e){}
        rs[i].click();
        var t1=Date.now();
        while(location.hash===vh&&Date.now()-t1<8000)await sleep(120);
        var h=location.hash;
        if(h!==vh&&/^#\/story\//.test(h)&&!seen[h]){seen[h]=1;window.__fvIds.push(h);}
        location.hash=vh;
        await sleep(250);
      }
    }catch(e){window.__fvProg='galat '+e;}
    window.__fvDone=1;
  })();
  return 1;
})()
"""

    private class VolInfo(val ids: List<String>, val title: String, val author: String, val prog: String)

    /** Buka halaman daftar cerita di WebView tersembunyi dan kumpulkan alamat tiap cerita (urut seperti di daftar). Null bila gagal atau waktu habis. */
    private fun fetchVolumeLinks(url: String, key: String): VolInfo? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: VolInfo? = null
        var wv: android.webkit.WebView? = null
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        fun finish(r: VolInfo?) {
            if (latch.count == 0L) return
            result = r
            try { wv?.stopLoading(); wv?.destroy() } catch (e: Throwable) { }
            wv = null
            latch.countDown()
        }
        h.post {
            try {
                val w = android.webkit.WebView(applicationContext)
                wv = w
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.userAgentString = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
                val dm = resources.displayMetrics
                w.measure(android.view.View.MeasureSpec.makeMeasureSpec(dm.widthPixels, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(dm.heightPixels, android.view.View.MeasureSpec.EXACTLY))
                w.layout(0, 0, dm.widthPixels, dm.heightPixels)
                var started = false
                val t0 = System.currentTimeMillis()
                val state = "JSON.stringify({d:window.__fvDone||0,p:window.__fvProg||'',t:window.__fvTitle||'',a:window.__fvAuthor||'',i:window.__fvIds||[]})"
                fun poll() {
                    val cur = wv ?: return
                    if (wpCancel) { finish(null); return }
                    cur.evaluateJavascript(state) { v ->
                        try {
                            val o = org.json.JSONObject((org.json.JSONTokener(v ?: "\"{}\"").nextValue() as? String) ?: "{}")
                            val prog = o.optString("p")
                            if (prog.isNotEmpty()) wpLine(key, Lang.t("Membaca daftar cerita… ", "Reading story list… ") + prog)
                            if (o.optInt("d") == 1 || System.currentTimeMillis() - t0 > 230000) {
                                val ids = o.optJSONArray("i")
                                val list = ArrayList<String>()
                                if (ids != null) for (k in 0 until ids.length()) list.add(ids.getString(k))
                                finish(VolInfo(list, o.optString("t"), o.optString("a"), prog))
                            } else h.postDelayed({ poll() }, 800)
                        } catch (e: Throwable) { finish(null) }
                    }
                }
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: android.webkit.WebView?, u: String?) {
                        if (!started) { started = true; view?.evaluateJavascript(volCrawlJs, null); h.postDelayed({ poll() }, 1000) }
                    }
                }
                w.loadUrl(url)
            } catch (e: Throwable) { finish(null) }
        }
        if (!latch.await(240, java.util.concurrent.TimeUnit.SECONDS)) h.post { finish(null) }
        return result
    }

    // ------------------------------------------------------------ OS77 Story (Supabase): unduh lewat API, tanpa WebView
    private class SbCfg(val base: String, val key: String)

    private var sbWhy = ""   // alasan terakhir API tidak bisa dipakai (ditampilkan supaya mudah dilacak)

    private fun jsv(o: org.json.JSONObject, k: String): String = if (o.isNull(k)) "" else o.optString(k)

    /** Alamat proyek Supabase dan kunci anon (publik) dibaca dari berkas JS situsnya; cadangan: nilai OS77 yang sudah diketahui. */
    private fun sbCfg(url: String): SbCfg? {
        val host = try { java.net.URI(url).host ?: "" } catch (e: Exception) { "" }
        if (host.isEmpty()) return null
        val site = "https://$host"
        try {
            val html = httpGet(site)?.let { String(it.first, Charsets.UTF_8) }
            if (html != null) {
                for (m in Regex("src=\"(/[^\"]+\\.js)\"").findAll(html).take(4)) {
                    val js = httpGet(site + m.groupValues[1])?.let { String(it.first, Charsets.UTF_8) } ?: continue
                    val sb = Regex("https://[a-z0-9]{15,25}\\.supabase\\.co").find(js)?.value
                    val jwt = Regex("eyJ[A-Za-z0-9_-]{10,}\\.eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}").find(js)?.value
                    if (sb != null && jwt != null) return SbCfg(sb, jwt)
                }
            }
        } catch (e: Exception) { }
        if (host.contains("os77-story-platform"))
            return SbCfg("https://grcztrvsxzcnewgxmodo.supabase.co", "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImdyY3p0cnZzeHpjbmV3Z3htb2RvIiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTMwOTIxNzYsImV4cCI6MjEwODY2ODE3Nn0.fHqHMIsS30DomNdwLtfNNdKZGp0R8nmR4I5Ii9D-NJc")
        return null
    }

    private fun sbGet(c: SbCfg, path: String): org.json.JSONArray? {
        for (i in 0 until 2) {
            try {
                val con = java.net.URL(c.base + "/rest/v1/" + path).openConnection() as java.net.HttpURLConnection
                con.connectTimeout = 20000; con.readTimeout = 40000
                con.setRequestProperty("apikey", c.key); con.setRequestProperty("Authorization", "Bearer " + c.key); con.setRequestProperty("Accept", "application/json")
                val code = con.responseCode
                if (code != 200) { val eb = try { (con.errorStream ?: con.inputStream).use { String(it.readBytes(), Charsets.UTF_8) } } catch (e: Exception) { "" }; sbWhy = "HTTP $code " + eb.take(120).replace('\n', ' '); con.disconnect(); return null }
                val t = con.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                return org.json.JSONArray(t)
            } catch (e: Exception) { sbWhy = "koneksi: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80); Thread.sleep(1500) }
        }
        return null
    }

    /** Baris tabel stories -> halaman cerita (dikerjakan modul Rust). Null bila kosong atau dikunci password (tidak bisa dibaca). */
    private fun sbPage(o: org.json.JSONObject): LinkDl.Page? =
        LinkDl.fromJson(try { EpubCore().sbPage(o.toString()) } catch (e: Throwable) { null })

    // ---- simpanan sementara per cerita (OS77 / tautan web): supaya unduhan yang dihentikan atau terputus dilanjutkan, bukan diulang dari awal.
    // Dihapus otomatis setelah EPUB berhasil disimpan; ikut terhapus oleh "Hapus cache bab & gambar".
    private var sbFromCache = false

    private fun pageCacheFile(dir: java.io.File, key: String) = java.io.File(dir, "s_" + md5(key) + ".story")

    private fun pageCacheGet(dir: java.io.File, key: String): LinkDl.Page? {
        val f = pageCacheFile(dir, key)
        if (!f.exists() || f.length() == 0L) return null
        return try {
            val o = JSONObject(f.readText())
            val html = o.optString("html")
            if (html.isBlank()) null else LinkDl.Page(o.optString("title"), o.optString("author"), html, o.optInt("len"))
        } catch (e: Throwable) { try { f.delete() } catch (x: Exception) { }; null }
    }

    private fun pageCachePut(dir: java.io.File, key: String, pg: LinkDl.Page) {
        try {
            val f = pageCacheFile(dir, key)
            val tmp = java.io.File(dir, f.name + ".tmp")
            tmp.writeText(JSONObject().put("title", pg.title).put("author", pg.author).put("html", pg.bodyHtml).put("len", pg.textLen).toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Throwable) { }
    }

    private fun pageCacheClear(dir: java.io.File) {
        try { dir.listFiles()?.forEach { if (it.name.startsWith("s_") && (it.name.endsWith(".story") || it.name.endsWith(".tmp"))) it.delete() } } catch (e: Throwable) { }
    }

    private fun sec(ns: Long): String = String.format(java.util.Locale.US, "%.1f", ns / 1e9)

    /** Cerita diambil satu per satu lewat [load] (hemat memori, progres terlihat), lalu disusun jadi satu EPUB. */
    private fun sbBuild(key: String, url: String, title: String, author: String, count: Int, names: List<String>, ids: List<String> = emptyList(), load: (Int) -> LinkDl.Page?): Int {
        val dir = wpSdir("l_" + md5(url))
        val old = wpLoad(linkSid(url))
        val hashes = ArrayList<String>()
        wpSeen.clear(); core.wpBegin()
        var dataSeq = 0; var ok = 0; var fail = 0; var chars = 0; var imgs = 0
        var tLoad = 0L; var tProc = 0L
        var firstAuthor = ""
        var firstPg: LinkDl.Page? = null
        val dataRe = Regex("src=\"(data:image/([A-Za-z0-9.+-]+);base64,([A-Za-z0-9+/=\\s]+))\"")
        for (i in 0 until count) {
            if (wpCancel) { wpLine(key, "Dihentikan. Cerita yang sudah terunduh tersimpan di perangkat; tekan Lanjutkan untuk meneruskan."); return 3 }
            val nm = names.getOrNull(i).orEmpty()
            wpLine(key, "[" + (i + 1) + "/" + count + Lang.t("] Mengunduh ", "] Downloading ") + nm)
            var t = System.nanoTime()
            sbFromCache = false
            val pg = load(i)
            if (pg != null && sbFromCache) wpLine(key, "[" + (i + 1) + "/" + count + Lang.t("] Dari simpanan: ", "] From cache: ") + nm)
            tLoad += System.nanoTime() - t
            if (pg == null) { fail++; hashes.add(""); core.wpChapter(nm.ifEmpty { "Cerita " + (i + 1) } + Lang.t(" (tidak bisa diunduh)", " (can't be downloaded)"), "<p>Cerita ini kosong, dikunci password, atau gagal diunduh.</p>"); continue }
            if (firstAuthor.isEmpty()) firstAuthor = pg.author; if (firstPg == null) firstPg = pg
            wpLine(key, "[" + (i + 1) + "/" + count + Lang.t("] Mengolah ", "] Processing ") + pg.title)
            t = System.nanoTime()
            val body = dataRe.replace(pg.bodyHtml) { m ->
                val bytes = try { android.util.Base64.decode(m.groupValues[3], android.util.Base64.DEFAULT) } catch (e: Throwable) { null }
                if (bytes == null || bytes.isEmpty()) m.value
                else { dataSeq++; val fake = "https://data.local/img" + dataSeq; core.wpImage(fake, bytes, "image/" + m.groupValues[2].lowercase()); "src=\"" + fake + "\"" }
            }
            for (u in imgUrls(body)) {
                if (u.startsWith("https://data.local/")) { imgs++; continue }
                if (fetchImage(u, dir, url)) imgs++
            }
            hashes.add(md5(pg.bodyHtml)); core.wpChapter(pg.title, body); ok++; chars += pg.textLen
            tProc += System.nanoTime() - t
        }
        if (ok == 0) return -1
        wpName(key, title)
        wpLine(key, Lang.t("Menyusun EPUB…", "Building EPUB…"))
        val t1 = System.nanoTime()
        val fp = firstPg
        if (fp != null && fp.cover.isNotEmpty()) fetchImage(fp.cover, dir, url)   // gambar sampul situs ikut tertanam di halaman judul
        core.wpMeta(fp?.site ?: "", fp?.date ?: "", fp?.lang ?: "")
        val built = core.wpBuild(title, author.ifEmpty { firstAuthor }.ifEmpty { "Web" }, fp?.description ?: "", withCover(title, author.ifEmpty { firstAuthor }.ifEmpty { "Web" }, fp?.cover ?: ""), url)
        val tBuild = System.nanoTime() - t1
        if (built == null) { wpLine(key, Lang.t("[!] Gagal menyusun EPUB: ", "[!] Couldn't build EPUB: ") + (core.lastMessage() ?: "")); return 1 }
        wpLine(key, Lang.t("Menyimpan (", "Saving (") + (built.size / 1024 / 1024) + " MB)…")
        val t2 = System.nanoTime()
        val uri = try { saveStoryFile(title, built, linkSavedUri(old)) } catch (e: Exception) { null }   // cerita yang sama ditimpa, bukan dibuat baru
        val tSave = System.nanoTime() - t2
        if (uri == null) { wpLine(key, Lang.t("[!] Gagal menyimpan ke folder tujuan.", "[!] Couldn't save to the destination folder.")); return 1 }
        wpLastUri = uri
        // simpanan halaman cerita sengaja dipertahankan: Perbarui hanya mengambil cerita yang baru (hapus lewat "Hapus cache")
        val eids = if (ids.size == count) ids else (0 until count).map { it.toString() }
        linkSave(url, title, author.ifEmpty { firstAuthor }.ifEmpty { "Web" }, eids, names, hashes, uri, fail)
        wpLine(key, Lang.t("Selesai (lewat API): ", "Done (via API): ") + ok + Lang.t(" cerita", " stories") + (if (fail > 0) ", " + fail + Lang.t(" dilewati", " skipped") else "") + ", " + chars + Lang.t(" karakter, ", " characters, ") + imgs + Lang.t(" gambar, ", " images, ") + (built.size / 1024) + Lang.t(" KB.\n   Waktu: unduh ", " KB.\n   Time: download ") + sec(tLoad) + Lang.t(" dtk, olah ", " s, process ") + sec(tProc) + Lang.t(", susun ", ", build ") + sec(tBuild) + Lang.t(", simpan ", ", save ") + sec(tSave))
        val sm = StringBuilder(title).append('\n')
        val oldIds = linkOldIds(old)
        if (old == null) sm.append(Lang.t("Baru diunduh: $count cerita", "Newly downloaded: $count stories"))
        else if (count == 1) sm.append(Lang.t("Isi cerita diperbarui", "Story content updated"))
        else {
            val nn = names.filterIndexed { i, _ -> eids.getOrNull(i) !in oldIds }
            if (nn.isEmpty()) sm.append(Lang.t("Tidak ada cerita baru (file disusun ulang)", "No new stories (file rebuilt)"))
            else {
                sm.append(Lang.t("+${nn.size} cerita baru:", "+${nn.size} new stories:"))
                nn.take(12).forEach { sm.append("\n  • ").append(it) }
                if (nn.size > 12) sm.append(Lang.t("\n  … dan ${nn.size - 12} lainnya", "\n  … and ${nn.size - 12} more"))
            }
        }
        if (fail > 0) sm.append(Lang.t("\n$fail dilewati", "\n$fail skipped"))
        synchronized(wpSummary) { wpSummary.add(sm.toString()) }
        return 0
    }

    /** Null = API tidak bisa dipakai; panggil jalur WebView. */
    private fun processStoryApi(entry: String, url: String): Int? {
        val id = Regex("#/story/([0-9a-fA-F-]{36})").find(url)?.groupValues?.get(1) ?: return null
        sbWhy = ""
        val cfg = sbCfg(url) ?: run { sbWhy = Lang.t("alamat/kunci Supabase tidak ditemukan", "Supabase address/key not found"); return null }
        wpLine(entry, Lang.t("Mengambil cerita lewat API…", "Fetching story via API…"))
        val row = sbGet(cfg, "stories?select=*&id=eq.$id")?.optJSONObject(0) ?: run { if (sbWhy.isEmpty()) sbWhy = Lang.t("cerita tidak ditemukan di API", "story not found in API"); return null }
        val pg = sbPage(row) ?: run { sbWhy = Lang.t("isi kosong atau dikunci password (content=", "content empty or password-locked (content=") + jsv(row, "content").length + Lang.t(" huruf, password=", " characters, password=") + (if (jsv(row, "password").isBlank()) "kosong" else "ada") + ")"; return null }
        val oldS = wpLoad(linkSid(url))
        if (oldS != null && oldS.optInt("failed", 0) == 0 && linkHash(oldS, 0) == md5(pg.bodyHtml) && linkSavedUri(oldS) != null) {
            wpLine(entry, Lang.t("Sudah terbaru: isi cerita tidak berubah.", "Up to date: story unchanged.")); return 2
        }
        val r = sbBuild(entry, url, pg.title, pg.author, 1, listOf(pg.title), listOf(id)) { pg }
        return if (r == -1) null else r
    }

    private fun processVolumeApi(entry: String, url: String): Int? {
        val vid = Regex("#/volume/([0-9a-fA-F-]{36})").find(url)?.groupValues?.get(1) ?: return null
        sbWhy = ""
        val cfg = sbCfg(url) ?: run { sbWhy = Lang.t("alamat/kunci Supabase tidak ditemukan", "Supabase address/key not found"); return null }
        wpLine(entry, Lang.t("Mengambil daftar cerita lewat API…", "Fetching story list via API…"))
        // daftar tanpa kolom content (ringan); isi tiap cerita diambil satu per satu supaya progres terlihat dan memori hemat
        val arr = sbGet(cfg, "stories?select=id,title,author,created_at,password&volume_id=eq.$vid&status=eq.published") ?: run { if (sbWhy.isEmpty()) sbWhy = Lang.t("permintaan gagal", "request failed"); return null }
        if (arr.length() == 0) { sbWhy = Lang.t("0 cerita untuk volume ini", "0 stories for this volume"); return null }
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.sortedBy { jsv(it, "created_at") }
        val oldV = wpLoad(linkSid(url))
        if (oldV != null && oldV.optInt("failed", 0) == 0 && linkOldIds(oldV) == list.map { jsv(it, "id") } && linkSavedUri(oldV) != null) {
            wpLine(entry, Lang.t("Sudah terbaru: ${list.size} cerita, tidak ada cerita baru.", "Up to date: ${list.size} stories, nothing new.")); return 2
        }
        val vol = sbGet(cfg, "volumes?select=*&id=eq.$vid")?.optJSONObject(0)
        val vTitle = vol?.let { v -> listOf("title", "name").map { jsv(v, it) }.firstOrNull { it.isNotBlank() } } ?: ""
        val vAuthor = vol?.let { jsv(it, "author") } ?: ""
        val host = try { java.net.URI(url).host ?: "" } catch (e: Exception) { "" }
        val title = vTitle.ifEmpty { Lang.t("Kumpulan cerita $host", "Story collection $host") }.take(120)
        val cdir = wpSdir("l_" + md5(url))
        val r = sbBuild(entry, url, title, vAuthor.ifEmpty { "" }, list.size, list.map { jsv(it, "title") }, list.map { jsv(it, "id") }) { i ->
            val sid = jsv(list[i], "id")
            if (jsv(list[i], "password").isNotBlank() || sid.isEmpty()) null
            else {
                val hit = pageCacheGet(cdir, sid)
                if (hit != null) { sbFromCache = true; hit }
                else sbGet(cfg, "stories?select=*&id=eq.$sid")?.optJSONObject(0)?.let { sbPage(it) }?.also { pageCachePut(cdir, sid, it) }
            }
        }
        if (r == -1) { sbWhy = list.size.toString() + Lang.t(" cerita, semuanya kosong/berpassword/gagal diunduh", " stories, all empty/password-locked/failed") + (if (sbWhy.isNotEmpty()) " (" + sbWhy + ")" else ""); return null }
        return r
    }

    /** Daftar cerita (alamat #/volume/…): semua cerita di daftar digabung jadi satu EPUB, satu bab per cerita, lengkap dengan daftar isi. */
    private fun processVolume(entry: String, url: String): Int {
        val key = entry
        processVolumeApi(entry, url)?.let { return it }
        wpWarn.add(Lang.t("API gagal: ", "API failed: ") + sbWhy.ifEmpty { Lang.t("tidak diketahui", "unknown") })
        wpLine(key, Lang.t("API gagal (", "API failed (") + sbWhy.take(100) + Lang.t("); memakai cara browser (lebih lambat)…", "); using browser mode (slower)…"))
        wpLine(key, Lang.t("Membuka daftar cerita…", "Opening story list…"))
        var vl = fetchVolumeLinks(url, key)
        if (vl == null && !wpCancel) { wpLine(key, Lang.t("Percobaan pertama gagal; mencoba sekali lagi…", "First attempt failed; trying once more…")); vl = fetchVolumeLinks(url, key) }
        if (vl == null) { wpLine(key, Lang.t("[!] Daftar cerita tidak bisa dibaca.", "[!] Story list can't be read.")); return if (wpCancel) 3 else 1 }
        if (vl.ids.isEmpty()) { wpLine(key, Lang.t("[!] Tidak ada cerita yang bisa dibuka dari daftar ini (", "[!] No story in this list could be opened (") + vl.prog + Lang.t("). Kirim pesan ini ke saya.", "). Send this message to the developer.")); return 1 }
        val oldF = wpLoad(linkSid(url))
        if (oldF != null && oldF.optInt("failed", 0) == 0 && linkOldIds(oldF) == vl.ids && linkSavedUri(oldF) != null) {
            wpLine(key, Lang.t("Sudah terbaru: ${vl.ids.size} cerita, tidak ada cerita baru.", "Up to date: ${vl.ids.size} stories, nothing new.")); return 2
        }
        val hashesF = ArrayList<String>()
        val base = url.substringBefore('#')
        val host = try { java.net.URI(url).host ?: "" } catch (e: Exception) { "" }
        val dir = wpSdir("l_" + md5(url))
        wpSeen.clear(); core.wpBegin()
        var dataSeq = 0
        var okCount = 0; var failCount = 0; var chars = 0; var imgCount = 0
        var firstAuthor = ""
        var firstPg: LinkDl.Page? = null
        val dataRe = Regex("src=\"(data:image/([A-Za-z0-9.+-]+);base64,([A-Za-z0-9+/=\\s]+))\"")
        for ((i, hs) in vl.ids.withIndex()) {
            if (wpCancel) { wpLine(key, "Dihentikan. Cerita yang sudah terunduh tersimpan di perangkat; tekan Lanjutkan untuk meneruskan."); return 3 }
            val su = base + hs
            wpLine(key, "[" + (i + 1) + "/" + vl.ids.size + Lang.t("] Mengambil cerita…", "] Fetching story…"))
            fun tryParse(h: String?): LinkDl.Page? = h?.let { try { LinkDl.parse(it, su) } catch (e: Throwable) { null } }
            var pg = pageCacheGet(dir, su)
            val hit = pg != null
            if (hit) wpLine(key, "[" + (i + 1) + "/" + vl.ids.size + Lang.t("] Dari simpanan", "] From cache"))
            if (pg == null) pg = tryParse(fetchRendered(su))
            if (pg == null && !wpCancel) { wpLine(key, "[" + (i + 1) + "/" + vl.ids.size + Lang.t("] Mencoba sekali lagi…", "] Trying once more…")); pg = tryParse(fetchRendered(su)) }
            if (pg != null && !hit) pageCachePut(dir, su, pg)
            if (pg == null) {
                failCount++; hashesF.add("")
                core.wpChapter("Cerita " + (i + 1) + Lang.t(" (gagal diunduh)", " (download failed)"), "<p>Cerita ini gagal diunduh. Alamat: " + su + "</p>")
                continue
            }
            if (firstAuthor.isEmpty()) firstAuthor = pg.author; if (firstPg == null) firstPg = pg
            val body = dataRe.replace(pg.bodyHtml) { m ->
                val bytes = try { android.util.Base64.decode(m.groupValues[3], android.util.Base64.DEFAULT) } catch (e: Throwable) { null }
                if (bytes == null || bytes.isEmpty()) m.value
                else {
                    dataSeq++
                    val fake = "https://data.local/img" + dataSeq
                    core.wpImage(fake, bytes, "image/" + m.groupValues[2].lowercase())
                    "src=\"" + fake + "\""
                }
            }
            for (u in imgUrls(body)) {
                if (u.startsWith("https://data.local/")) { imgCount++; continue }
                if (wpCancel) { wpLine(key, "Dihentikan. Cerita yang sudah terunduh tersimpan di perangkat; tekan Lanjutkan untuk meneruskan."); return 3 }
                if (fetchImage(u, dir, su)) imgCount++
            }
            core.wpChapter(pg.title, body)
            hashesF.add(md5(pg.bodyHtml)); okCount++; chars += pg.textLen
        }
        if (okCount == 0) { wpLine(key, Lang.t("[!] Tidak ada cerita yang berhasil diunduh dari daftar ini.", "[!] No story in this list was downloaded.")); return 1 }
        val title = vl.title.ifEmpty { "Kumpulan cerita " + host }.let { if (it.length > 120) it.take(120) else it }
        val author = vl.author.ifEmpty { firstAuthor.ifEmpty { host.ifEmpty { "Web" } } }
        wpName(key, title)
        wpLine(key, Lang.t("Menyusun EPUB…", "Building EPUB…"))
        val fp = firstPg
        if (fp != null && fp.cover.isNotEmpty()) fetchImage(fp.cover, dir, url)
        core.wpMeta(fp?.site ?: "", fp?.date ?: "", fp?.lang ?: "")
        val built = core.wpBuild(title, author, fp?.description ?: "", withCover(title, author, fp?.cover ?: ""), url)
        if (built == null) { wpLine(key, Lang.t("[!] Gagal menyusun EPUB: ", "[!] Couldn't build EPUB: ") + (core.lastMessage() ?: "")); return 1 }
        val uri = try { saveStoryFile(title, built, linkSavedUri(oldF)) } catch (e: Exception) { null }
        if (uri == null) { wpLine(key, Lang.t("[!] Gagal menyimpan ke folder tujuan.", "[!] Couldn't save to the destination folder.")); return 1 }
        wpLastUri = uri
        linkSave(url, title, author, vl.ids, vl.ids.mapIndexed { i, _ -> "Cerita " + (i + 1) }, hashesF, uri, failCount)
        wpLine(key, Lang.t("Selesai: ", "Done: ") + okCount + Lang.t(" cerita digabung", " stories merged") + (if (failCount > 0) ", " + failCount + Lang.t(" gagal", " failed") else "") + ", " + chars + Lang.t(" karakter, ", " characters, ") + imgCount + Lang.t(" gambar.", " images."))
        return 0
    }

    /** Tautan selain Wattpad (mis. Privatter): ambil satu halaman, bersihkan, dan simpan sebagai EPUB lengkap dengan gambarnya. */
    private fun processLink(entry: String): Int {
        val key = entry
        val url = entry.trim().let { if (it.startsWith("http", true)) it else "https://$it" }
        if (url.contains("#/volume/")) return processVolume(entry, url)   // daftar cerita (mis. OS77 Story): gabung semua jadi satu EPUB
        if (url.contains("#/story/")) {
            processStoryApi(entry, url)?.let { return it }
            wpWarn.add(Lang.t("API gagal: ", "API failed: ") + sbWhy.ifEmpty { Lang.t("tidak diketahui", "unknown") })
        }
        wpLine(key, "Mengambil halaman…")
        renderDiag = ""
        fun tryParse(h: String?): LinkDl.Page? = h?.let { try { LinkDl.parse(it, url) } catch (e: Throwable) { null } }
        // 1) HTML mentah (cepat, cukup untuk situs yang teksnya sudah ada di halaman)
        var pg = tryParse(httpGet(url)?.let { r ->
            val cs = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(r.second)?.groupValues?.get(1)
            try { String(r.first, if (cs != null) java.nio.charset.Charset.forName(cs) else Charsets.UTF_8) } catch (e: Exception) { String(r.first, Charsets.UTF_8) }
        })
        // 2) isi dimuat lewat JavaScript: buka seperti browser (WebView tersembunyi), tunggu teks muncul, lalu baca hasilnya
        if (pg == null && !wpCancel) {
            wpLine(key, Lang.t("Isi belum ada di HTML mentah; membuka seperti browser, tunggu sebentar…", "Content isn't in the raw HTML; opening like a browser, please wait…"))
            var rh = fetchRendered(url)
            if (rh == null && !wpCancel) { wpLine(key, Lang.t("Percobaan pertama gagal; mencoba sekali lagi…", "First attempt failed; trying once more…")); rh = fetchRendered(url) }   // WebView pertama kali sering terlambat siap
            pg = tryParse(rh)
        }
        if (pg == null) { wpLine(key, Lang.t("[!] Isi cerita tidak ditemukan. Halaman mungkin perlu login atau password (belum didukung), atau bukan halaman teks.", "[!] Story text not found. The page may need a login or password (not supported), or isn't a text page.")); return if (wpCancel) 3 else 1 }
        wpName(key, pg.title)
        val dir = wpSdir("l_" + md5(url))
        val oldL = wpLoad(linkSid(url))
        val hNow = md5(pg.bodyHtml)
        if (oldL != null && oldL.optInt("failed", 0) == 0 && linkHash(oldL, 0) == hNow && linkSavedUri(oldL) != null) {
            wpLine(key, Lang.t("Sudah terbaru: isi halaman tidak berubah.", "Up to date: page unchanged.")); return 2
        }
        wpSeen.clear(); core.wpBegin()
        // gambar yang tertanam langsung di halaman (data:image/...;base64) didaftarkan ke penyusun EPUB lewat alamat bayangan
        var dataImgs = 0
        val bodyHtml = Regex("src=\"(data:image/([A-Za-z0-9.+-]+);base64,([A-Za-z0-9+/=\\s]+))\"").replace(pg.bodyHtml) { m ->
            val bytes = try { android.util.Base64.decode(m.groupValues[3], android.util.Base64.DEFAULT) } catch (e: Throwable) { null }
            if (bytes == null || bytes.isEmpty()) m.value
            else {
                dataImgs++
                val fake = "https://data.local/img$dataImgs"
                core.wpImage(fake, bytes, "image/" + m.groupValues[2].lowercase())
                "src=\"$fake\""
            }
        }
        val imgs = imgUrls(bodyHtml).filter { !it.startsWith("https://data.local/") }
        var imgOk = 0
        for ((i, u) in imgs.withIndex()) {
            if (wpCancel) { wpLine(key, "Dihentikan. Cerita yang sudah terunduh tersimpan di perangkat; tekan Lanjutkan untuk meneruskan."); return 3 }
            wpLine(key, Lang.t("Mengunduh gambar ${i + 1}/${imgs.size}…", "Downloading image ${i + 1}/${imgs.size}…"))
            if (fetchImage(u, dir, url)) imgOk++
        }
        val nCh = core.wpChapterAuto(pg.title, bodyHtml)
        wpLine(key, if (nCh > 1) Lang.t("Terdeteksi $nCh bab. Menyusun EPUB…", "Found $nCh chapters. Building EPUB…") else Lang.t("Menyusun EPUB…", "Building EPUB…"))
        if (pg.cover.isNotEmpty()) fetchImage(pg.cover, dir, url)
        core.wpMeta(pg.site, pg.date, pg.lang)
        val built = core.wpBuild(pg.title, pg.author, pg.description, withCover(pg.title, pg.author, pg.cover), url)
        if (built == null) { wpLine(key, Lang.t("[!] Gagal menyusun EPUB: ${core.lastMessage() ?: ""}", "[!] Couldn't build EPUB: ${core.lastMessage() ?: ""}")); return 1 }
        val uri = try { saveStoryFile(pg.title, built, linkSavedUri(oldL)) } catch (e: Exception) { null }
        if (uri == null) { wpLine(key, Lang.t("[!] Gagal menyimpan ke folder tujuan.", "[!] Couldn't save to the destination folder.")); return 1 }
        wpLastUri = uri
        linkSave(url, pg.title, pg.author, listOf(url), listOf(pg.title), listOf(hNow), uri, 0)
        val shortNote = if (pg.textLen < 1500 && renderDiag.isNotEmpty()) Lang.t("\n[!] Isi tampak pendek. Yang terbaca aplikasi: $renderDiag", "\n[!] Content looks short. What the app read: $renderDiag") else ""
        wpLine(key, Lang.t("Selesai: ${pg.textLen} karakter, gambar ${imgOk + dataImgs} dari ${imgs.size + dataImgs} terunduh.$shortNote", "Done: ${pg.textLen} characters, ${imgOk + dataImgs} of ${imgs.size + dataImgs} images downloaded.$shortNote"))
        return 0
    }

    private fun processStory(entry: String): Int {
        if (!LinkDl.isWattpad(entry)) return processLink(entry)
        val key = entry
        wpLine(key, "Mencari ID cerita…")
        val sid = storyId(entry) ?: run { wpLine(key, "[!] ID cerita tidak ditemukan"); return 1 }
        val old = wpLoad(sid)
        val dir = wpSdir(sid)

        var title = ""
        var author = "Wattpad"
        var desc = ""
        var cover = ""
        val plist = ArrayList<Pair<String, String>>()
        val fields = "id,title,description,cover,user(name),parts(id,title)"
        val ir = httpGet("https://www.wattpad.com/api/v3/stories/$sid?fields=" + java.net.URLEncoder.encode(fields, "UTF-8"))
        val info: JSONObject? = if (ir == null) null else try { JSONObject(String(ir.first)) } catch (e: Exception) { null }
        val parts = info?.optJSONArray("parts")
        val oldParts = old?.optJSONArray("parts")
        if (info != null && parts != null && parts.length() > 0) {
            title = info.optString("title", "Tanpa Judul")
            author = info.optJSONObject("user")?.optString("name", "Wattpad") ?: "Wattpad"
            desc = info.optString("description", "")
            cover = info.optString("cover", "")
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                plist.add(p.opt("id").toString() to p.optString("title", "").ifEmpty { Lang.t("Bab ${i + 1}", "Chapter ${i + 1}") })
            }
        } else if (old != null && oldParts != null && oldParts.length() > 0) {
            title = old.optString("title", "Tanpa Judul")
            author = old.optString("author", "Wattpad")
            desc = old.optString("desc", "")
            cover = old.optString("cover", "")
            for (i in 0 until oldParts.length()) {
                val p = oldParts.getJSONObject(i)
                plist.add(p.optString("id") to p.optString("t"))
            }
            wpLine(key, "Info cerita tidak bisa diambil, memakai data tersimpan…")
        } else {
            wpLine(key, Lang.t("[!] Gagal mengambil info cerita $sid (privat/dihapus/diblokir?)", "[!] Couldn't get story info $sid (private/deleted/blocked?)"))
            return 1
        }
        wpName(key, title)

        val ids = plist.map { it.first }
        val oldIds: List<String> = if (oldParts == null) emptyList() else (0 until oldParts.length()).map { oldParts.getJSONObject(it).optString("id") }
        val savedStr = old?.optString("uri", "") ?: ""
        val savedUri0: Uri? = if (savedStr.isEmpty()) null else Uri.parse(savedStr)
        // hanya berkas EPUB lama yang boleh ditimpa (catatan lama dari versi dengan format lain diabaikan)
        val savedUri: Uri? = savedUri0?.takeIf { nameOf(it).lowercase().endsWith(".epub") }
        val oldFailed = old?.optInt("failed", 0) ?: 0
        if (old != null && ids == oldIds && oldFailed == 0 && savedUri != null && docExists(savedUri)) {
            wpLine(key, Lang.t("Sudah terbaru: ${plist.size} bab, tidak ada bab baru.", "Already up to date: ${plist.size} chapters, nothing new."))
            return 2
        }

        val cachedBefore = plist.count { val f = java.io.File(dir, "c_${it.first}.txt"); f.exists() && f.length() > 0 }
        val newChapters = plist.size - cachedBefore
        val newTitles = plist.filter { val f = java.io.File(dir, "c_${it.first}.txt"); !(f.exists() && f.length() > 0) }.map { it.second }
        wpSeen.clear(); core.wpBegin()
        if (cover.isNotEmpty()) fetchImage(cover, dir)
        var failed = 0
        for ((i, p) in plist.withIndex()) {
            if (wpCancel) {
                wpLine(key, Lang.t("Dihentikan di bab ${i + 1}/${plist.size}. Progres tersimpan; lanjutkan dengan tombol Lanjutkan atau Unduh.", "Stopped at chapter ${i + 1}/${plist.size}. Progress saved; continue with Resume or Download."))
                return 3
            }
            val pid = p.first
            val pt = p.second
            wpLine(key, "[${i + 1}/${plist.size}] ${bar(i, plist.size)}\n   $pt")
            val cf = java.io.File(dir, "c_$pid.txt")
            var raw: String? = null
            if (cf.exists() && cf.length() > 0) raw = try { cf.readText() } catch (e: Exception) { null }
            if (raw == null) {
                Thread.sleep(400)
                val got = httpGet("https://www.wattpad.com/apiv2/storytext?id=$pid")?.let { String(it.first, Charsets.UTF_8) }
                if (got != null && got.isNotEmpty()) { try { cf.writeText(got) } catch (e: Exception) { }; raw = got }
            }
            val text = raw
            if (text != null) { for (u in imgUrls(text)) fetchImage(u, dir); core.wpChapter(pt, text) } else { failed++; core.wpChapter(pt, "") }
        }

        wpLine(key, Lang.t("Menyusun EPUB…", "Building EPUB…"))
        core.wpMeta("Wattpad", "", "")
        val built = core.wpBuild(title, author, desc, cover, "https://www.wattpad.com/story/$sid")   // nama penulis di sampul menaut ke cerita aslinya
        if (built == null) { wpLine(key, Lang.t("[!] Gagal menyusun EPUB: ${core.lastMessage() ?: ""}", "[!] Couldn't build EPUB: ${core.lastMessage() ?: ""}")); return 1 }
        val uri: Uri? = try { saveStoryFile(title, built, savedUri) } catch (e: Exception) { null }
        if (uri == null) { wpLine(key, Lang.t("[!] Gagal menyimpan ke folder tujuan. Bab tetap tersimpan di perangkat; coba lagi.", "[!] Couldn't save to the destination folder. Chapters are still on the device; try again.")); return 1 }

        val parr = JSONArray()
        for (p in plist) parr.put(JSONObject().put("id", p.first).put("t", p.second))
        wpSave(sid, JSONObject().put("sid", sid).put("title", title).put("author", author).put("desc", desc).put("cover", cover)
            .put("parts", parr).put("uri", uri.toString()).put("when", System.currentTimeMillis()).put("failed", failed))
        // cache bab yang sudah tidak ada di daftar bab dibuang
        try {
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith("c_") && f.name.endsWith(".txt") && f.name.removePrefix("c_").removeSuffix(".txt") !in ids) f.delete()
            }
        } catch (e: Exception) { }
        wpLastUri = uri
        var msg = Lang.t("Selesai: ${plist.size} bab", "Done: ${plist.size} chapters")
        if (old != null) msg += Lang.t(" ($newChapters bab diambil baru)", " ($newChapters chapters newly fetched)")
        if (failed > 0) {
            msg += Lang.t(", $failed bab gagal", ", $failed chapters failed")
            wpWarn.add(Lang.t("$title: $failed bab gagal diunduh; tekan Perbarui untuk mengulang hanya bab itu.", "$title: $failed chapters failed; press Update to retry only those."))
        }
        wpLine(key, "$msg\n   ${bar(plist.size, plist.size)}")
        val sm = StringBuilder(title).append('\n')
        if (old == null) sm.append(Lang.t("Baru diunduh: ${plist.size} bab", "Newly downloaded: ${plist.size} chapters"))
        else if (newTitles.isEmpty()) sm.append("Tidak ada bab baru (file disusun ulang)")
        else {
            sm.append(Lang.t("+${newTitles.size} bab baru:", "+${newTitles.size} new chapters:"))
            newTitles.take(12).forEach { sm.append("\n  • ").append(it) }
            if (newTitles.size > 12) sm.append(Lang.t("\n  … dan ${newTitles.size - 12} lainnya", "\n  … and ${newTitles.size - 12} more"))
        }
        if (failed > 0) sm.append(Lang.t("\n$failed bab gagal diunduh", "\n$failed chapters failed to download"))
        synchronized(wpSummary) { wpSummary.add(sm.toString()) }
        return 0
    }
}

/**
 * Kartu bagian di halaman Alat. Bila semua isinya disembunyikan, kartu ikut lenyap
 * dan jarak atasnya dihapus, jadi tidak tersisa kotak kosong.
 */
class CardBox(ctx: android.content.Context, private val gapPx: Int) : LinearLayout(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var any = false
        for (i in 0 until childCount) if (getChildAt(i).visibility != View.GONE) { any = true; break }
        (layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp -> val m = if (any) gapPx else 0; if (lp.topMargin != m) lp.topMargin = m }
        if (!any) { setMeasuredDimension(0, 0); return }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
