package com.example.fileviewer

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/** Warna (skema Material Design 3) dan font yang dipakai bersama oleh layar utama, menu titik tiga, dialog pengaturan, dan layar Alat. */
object AppStyle {
    /** Palet = skema M3. bg/fg/sub/line/accent hanyalah nama pendek untuk surface/onSurface/surfaceContainer/outlineVariant/primary. */
    class Pal(val s: M3.Scheme) {
        val bg: Int get() = s.surface
        val fg: Int get() = s.onSurface
        val sub: Int get() = s.surfaceContainer
        val line: Int get() = s.outlineVariant
        val accent: Int get() = s.primary
        val dark: Boolean get() = s.dark
    }

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Sama dengan aturan tema bacaan: 0 putih (ikut sistem), 1 sepia, 2 gelap; mode otomatis ikut sistem/jam. */
    fun effTheme(theme: Int, auto: Int, night: Boolean): Int {
        val day = if (theme == 2) 0 else theme
        return when (auto) {
            1 -> if (night) 2 else day
            2 -> if (isNightHour()) 2 else day
            else -> theme
        }
    }

    /** Jam malam yang dipilih pengguna (bawaan 18:00–06:00); dipakai tema otomatis dan filter cahaya biru. */
    var nightFrom = 18
    var nightTo = 6
    fun isNightHour(): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return if (nightFrom > nightTo) h >= nightFrom || h < nightTo else h >= nightFrom && h < nightTo
    }

    /** Tema kustom (indeks 3): warna kertas dan teks pilihan pengguna. Objeknya diganti baru tiap warna berubah. */
    var customScheme: M3.Scheme = M3.custom(0xFFF4ECD8.toInt(), 0xFF2B2B2B.toInt())
    fun customPaper(ctx: Context) = ctx.getSharedPreferences("s", 0).getInt("cpaper", 0xFFF4ECD8.toInt())
    fun customInk(ctx: Context) = ctx.getSharedPreferences("s", 0).getInt("cink", 0xFF2B2B2B.toInt())
    fun setCustom(ctx: Context, paper: Int, ink: Int) {
        ctx.getSharedPreferences("s", 0).edit().putInt("cpaper", paper or 0xFF000000.toInt()).putInt("cink", ink or 0xFF000000.toInt()).apply()
        customScheme = M3.custom(paper, ink)
    }

    /** Tema Terang/Sepia/Gelap berlaku untuk seluruh aplikasi, tidak lagi bergantung pada mode gelap sistem.
     *  Setiap tema adalah satu skema warna Material Design 3 (peran warna primary, surfaceContainer, outline, dst.). */
    fun palette(@Suppress("UNUSED_PARAMETER") night: Boolean, eff: Int): Pal = when (eff) {
        1 -> Pal(M3.sepia)
        2 -> Pal(M3.dark)
        3 -> Pal(customScheme)
        else -> Pal(M3.light)
    }

    /** Palet untuk Activity yang hanya membaca pengaturan tersimpan (layar Alat). */
    fun paletteFromPrefs(ctx: Context): Pal {
        val sp = ctx.getSharedPreferences("s", 0)
        val night = isNight(ctx)
        return palette(night, effTheme(sp.getInt("theme", 0), sp.getInt("auto", 0), night))
    }

    /** Huruf bawaan antarmuka: Roboto (sans-serif) sesuai tipografi Material Design 3. */
    val lightFace: Typeface by lazy { Typeface.SANS_SERIF }

    // ---------- font seluruh aplikasi ----------
    private val cache = HashMap<String, Typeface>()
    private var cacheKey = ""

    fun reset() { cache.clear(); cacheKey = "" }

    /** Font sistem (menu, dialog, tombol, Alat EPUB) sekarang diatur terpisah dari font cerita:
     *  (kode, nama Google Font). Kode: -1 bawaan (Roboto ala Material Design 3), 0 Serif, 1 Sans, 2 Mono, 9 Google Fonts.
     *  Pengguna lama (belum pernah memilih font sistem) mengikuti pengaturan lama supaya tampilannya tidak berubah mendadak. */
    fun sysFont(ctx: Context): Pair<Int, String> {
        val sp = ctx.getSharedPreferences("s", 0)
        if (sp.contains("sfont")) return sp.getInt("sfont", -1) to (sp.getString("sgfont", "") ?: "")
        if (!sp.getBoolean("fontApp", true)) return -1 to ""
        val old = sp.getInt("font", 1)
        if (old == 9) return 9 to (sp.getString("gfont", "") ?: "")
        return if (sp.getBoolean("fontPicked", false) && old != 3) old to "" else -1 to ""
    }

    fun setSysFont(ctx: Context, code: Int, gname: String) {
        ctx.getSharedPreferences("s", 0).edit().putInt("sfont", code).putString("sgfont", gname).apply()
        reset()
    }

    /** Font yang berlaku untuk seluruh antarmuka aplikasi (bukan isi cerita). null = tampilan bawaan. */
    fun appTypeface(ctx: Context): Typeface? {
        val (f, g) = sysFont(ctx)
        if (f < 0) return null
        val key: String
        val make: () -> Typeface?
        if (f == 9) {
            if (g.isEmpty()) return null
            key = "g:$g"; make = { GoogleFonts.typeface(ctx, g) }
        } else {
            key = "f:$f"; make = { when (f) { 0 -> Typeface.SERIF; 1 -> Typeface.SANS_SERIF; else -> Typeface.MONOSPACE } }
        }
        if (cacheKey != key) { cache.clear(); cacheKey = key }
        return cache.getOrPut("base") { make() ?: return null }
    }

    private fun styled(base: Typeface, style: Int): Typeface = cache.getOrPut("s$style") { Typeface.create(base, style) }

    const val DEF_UI_SCALE = 0.8f
    const val DEF_ICON_SCALE = 0.8f

    /** Muat skala huruf dan ikon antarmuka yang disimpan pengguna (panggil di awal onCreate, sebelum membuat tampilan). */
    fun loadScales(ctx: Context) {
        val sp = ctx.getSharedPreferences("s", 0)
        // standar baru 80%: yang masih memakai standar lama (92% / 88%) dipindah sekali; yang pernah mengatur sendiri tidak disentuh
        if (!sp.getBoolean("scaleMig80", false)) {
            val e = sp.edit().putBoolean("scaleMig80", true)
            if (Math.abs(sp.getFloat("uiScale", 0.92f) - 0.92f) < 0.005f) e.putFloat("uiScale", DEF_UI_SCALE)
            if (Math.abs(sp.getFloat("iconScale", 0.88f) - 0.88f) < 0.005f) e.putFloat("iconScale", DEF_ICON_SCALE)
            e.apply()
        }
        M3.uiScale = sp.getFloat("uiScale", DEF_UI_SCALE).coerceIn(0.6f, 1.5f)
        AppIcons.scale = sp.getFloat("iconScale", DEF_ICON_SCALE).coerceIn(0.5f, 1.6f)
        nightFrom = sp.getInt("nFrom", 18).coerceIn(0, 23); nightTo = sp.getInt("nTo", 6).coerceIn(0, 23)
        if (customScheme.surface != (customPaper(ctx) or 0xFF000000.toInt()) || customScheme.onSurface != (customInk(ctx) or 0xFF000000.toInt()))
            customScheme = M3.custom(customPaper(ctx), customInk(ctx))
    }

    fun saveScales(ctx: Context) {
        ctx.getSharedPreferences("s", 0).edit().putFloat("uiScale", M3.uiScale).putFloat("iconScale", AppIcons.scale).apply()
    }

    /** Terapkan perubahan skala langsung ke tampilan yang sudah ada: huruf dikali [ratio] (isi bacaan dan WebView dilewati),
     *  lalu semua view digambar ulang supaya ikon memakai skala baru. */
    fun applyScales(v: View?, ratio: Float) {
        if (v == null || v is WebView) return
        if (v.tag != "keepFont") {
            if (v is TextView && ratio != 1f) v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, v.textSize * ratio)
            if (v is ViewGroup) for (i in 0 until v.childCount) applyScales(v.getChildAt(i), ratio)
        }
        v.invalidate()
    }

    /** Pasang font ke semua teks di pohon tampilan (kecuali yang diberi tag "keepFont", mis. isi bacaan). */
    fun apply(ctx: Context, v: View?) {
        val base = appTypeface(ctx) ?: return
        walk(base, v)
    }

    private fun walk(base: Typeface, v: View?) {
        if (v == null || v is WebView || v.tag == "keepFont") return
        if (v is TextView) {
            val style = v.typeface?.style ?: Typeface.NORMAL
            val target = if (style == Typeface.NORMAL) base else styled(base, style)
            if (v.typeface !== target) v.typeface = target
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(base, v.getChildAt(i))
    }

    /** Pasang pemantau supaya tampilan yang dibuat belakangan (daftar, dialog) juga mendapat font. */
    fun watch(ctx: Context, root: View) {
        var changed = true
        var skipped = 0
        root.viewTreeObserver.addOnGlobalLayoutListener { changed = true }
        // huruf (dan terjemahan) dipasang sebelum frame digambar. Bila lebar teks jadi berubah, frame itu dilewati
        // supaya tidak sempat terlihat teks terpotong dengan ukuran lama; paling banyak dua kali berturut-turut.
        root.viewTreeObserver.addOnPreDrawListener {
            if (changed) {
                changed = false
                apply(ctx, root)
                Lang.translateNow(root)
            }
            if (root.isLayoutRequested && skipped < 2) { skipped++; false } else { skipped = 0; true }
        }
    }

    const val MODE_BOTTOM = 0   // (dipertahankan untuk kompatibilitas) sekarang sama dengan tengah
    const val MODE_CENTER = 1   // dialog M3 di tengah: sudut 24dp, surfaceContainerHigh
    const val MODE_MENU = 2     // (dipertahankan untuk kompatibilitas) sekarang sama dengan tengah

    /** Atur jendela SEBELUM dialog tampil. Semua dialog (termasuk menu titik tiga) berupa dialog M3 di tengah:
     *  wadah surfaceContainerHigh bersudut 24dp, scrim 32%. [mode] dan [anchor] tidak memengaruhi posisi. */
    @Suppress("UNUSED_PARAMETER")
    fun prepareWindow(ctx: Context, d: Dialog, pal: Pal, mode: Int, anchor: View? = null) {
        val dn = ctx.resources.displayMetrics.density
        val sw = ctx.resources.displayMetrics.widthPixels
        val w = d.window ?: return
        w.setBackgroundDrawable(Ed.panel(pal.s, dn, DIALOG_RADIUS_DP))
        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.setDimAmount(0.32f)
        w.setGravity(android.view.Gravity.CENTER)
        w.setLayout(dialogWidth(ctx), ViewGroup.LayoutParams.WRAP_CONTENT)
        w.attributes = w.attributes.apply { x = 0; y = 0; horizontalMargin = 0f }
        w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        w.setWindowAnimations(R.style.DlgAnimCenter)
    }

    /** Radius sudut SEMUA dialog (24dp, diukur dari dialog sistem pada gambar contoh). */
    const val DIALOG_RADIUS_DP = 24f
    /** Jarak dialog ke tepi layar kiri/kanan (10dp), jadi lebarnya ±95% layar seperti dialog sistem pada gambar contoh. */
    const val DIALOG_MARGIN_DP = 10

    /** Lebar semua dialog: selebar layar dikurangi margin 10dp di kiri dan kanan; di layar sangat lebar (tablet/landscape) dibatasi 560dp. */
    fun dialogWidth(ctx: Context): Int {
        val dn = ctx.resources.displayMetrics.density
        val sw = ctx.resources.displayMetrics.widthPixels
        return minOf(sw - (2 * DIALOG_MARGIN_DP * dn).toInt(), (560 * dn).toInt())
    }

    /** Tinggi maksimum untuk isi menu yang bisa digulir; kotak menu ada di tengah, jadi dihitung dari tinggi layar. */
    @Suppress("UNUSED_PARAMETER")
    fun menuMaxHeight(ctx: Context, anchor: View): Int {
        val dn = ctx.resources.displayMetrics.density
        val h = ctx.resources.displayMetrics.heightPixels
        return ((h * 0.86f).toInt() - (130 * dn).toInt()).coerceAtLeast((160 * dn).toInt())   // sisakan judul + tombol Tutup
    }

    /** Area gulir di dalam dialog: tepinya memudar (tanda masih ada isi) dan ada ruang di bawah, jadi baris terakhir tidak terlihat terpotong keras. */
    internal fun fadeScrollEdges(ctx: Context, v: View) {
        val dn = ctx.resources.displayMetrics.density
        if (v is android.widget.ScrollView) {
            v.isVerticalFadingEdgeEnabled = true
            v.setFadingEdgeLength((28 * dn).toInt())
            v.getChildAt(0)?.let { c -> if (c.tag != "fadePad") { c.tag = "fadePad"; c.setPadding(c.paddingLeft, c.paddingTop, c.paddingRight, c.paddingBottom + (12 * dn).toInt()) } }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) fadeScrollEdges(ctx, v.getChildAt(i))
    }

    /** Baris tombol berbobot sama (mis. pilihan font populer) diratakan dari atas, bukan dari baseline teks: dengan baseline,
     *  tombol 2 baris menjorok ke bawah dan dasarnya terpotong oleh batas baris. */
    internal fun fixButtonRows(v: View) {
        if (v is android.widget.LinearLayout && v.orientation == android.widget.LinearLayout.HORIZONTAL && v.childCount > 1 &&
            (0 until v.childCount).all { ((v.getChildAt(it).layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight ?: 0f) > 0f }) {
            v.isBaselineAligned = false
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) fixButtonRows(v.getChildAt(i))
    }

    /** Tombol "Tutup" diganti tanda silang yang diambil dari paket ikon aktif (ikon bawaan bila paket tidak punya "close"). */
    fun closeAsIcon(ctx: Context, b: android.widget.TextView, color: Int) {
        b.text = ""
        b.contentDescription = "Tutup"
        AppIcons.withIcon(ctx, b, "close", color, 22, 0)
        b.gravity = android.view.Gravity.CENTER
    }

    /** Daftar pilihan bawaan AlertDialog (setItems/pilihan ganda) diganti ListView ber-scroll cepat dengan adapter, klik, dan centang yang sama. */
    private fun swapFastList(ad: androidx.appcompat.app.AlertDialog): android.widget.ListView? = try {
        val old = ad.listView
        val parent = old?.parent as? ViewGroup
        if (old == null || parent == null || old is FastScrollListView) old as? FastScrollListView
        else {
            val idx = parent.indexOfChild(old)
            val nl = FastScrollListView(old.context)
            nl.choiceMode = old.choiceMode
            nl.adapter = old.adapter
            // pengendali klik bawaan AlertDialog membaca status centang dari ListView LAMA; samakan dulu supaya pilihan ganda (mis. Pilih bab) tercatat
            val oldClick = old.onItemClickListener
            nl.onItemClickListener = android.widget.AdapterView.OnItemClickListener { p, v, pos, id ->
                if (old.choiceMode != android.widget.ListView.CHOICE_MODE_NONE) old.setItemChecked(pos, nl.isItemChecked(pos))
                oldClick?.onItemClick(p, v, pos, id)
            }
            nl.onItemLongClickListener = old.onItemLongClickListener
            for (i in 0 until old.count) if (old.isItemChecked(i)) nl.setItemChecked(i, true)
            nl.setPadding(old.paddingLeft, old.paddingTop, old.paddingRight, old.paddingBottom); nl.clipToPadding = old.clipToPadding
            nl.selector = old.selector
            val lp = old.layoutParams
            parent.removeViewAt(idx); parent.addView(nl, idx, lp)
            nl
        }
    } catch (t: Throwable) { null }

    /** Textarea / kolom isian di dalam dialog: huruf dan kotaknya diperkecil sedikit (hanya di dialog, bukan di layar lain). */
    internal fun compactFields(v: View) {
        if (v is android.widget.EditText && v.getTag(R.id.compact_done) == null) {
            v.setTag(R.id.compact_done, true)
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, v.textSize * 0.9f)
            v.setPadding((v.paddingLeft * 0.9f).toInt(), (v.paddingTop * 0.75f).toInt(), (v.paddingRight * 0.9f).toInt(), (v.paddingBottom * 0.75f).toInt())
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) compactFields(v.getChildAt(i))
    }

    /** Paksa isi dialog dibuat SEKARANG (sebelum tampil), supaya judul, tombol, dan lebar bisa diatur sebelum frame pertama.
     *  Dialog.create() baru publik di API 28+, jadi dipanggil lewat refleksi; false bila tidak tersedia. */
    fun createNow(d: Dialog): Boolean = try { Dialog::class.java.getMethod("create").invoke(d); true } catch (t: Throwable) { false }

    /** Gaya akhir dialog: font aplikasi, judul, tombol, baris daftar. [early] = true bila dipanggil SEBELUM dialog tampil (isi sudah dibuat
     *  lewat [createNow]); semua perubahan ukuran terjadi sebelum frame pertama, jadi fade-in tidak tersentak. Bila false (jalur cadangan,
     *  API lama) dipanggil setelah tampil dan lebar jendela dikoreksi di sini. */
    fun finishDialog(ctx: Context, d: Dialog, mode: Int, pal: Pal? = null, early: Boolean = false) {
        if (!early) d.window?.let { w -> w.setLayout(dialogWidth(ctx), ViewGroup.LayoutParams.WRAP_CONTENT) }
        d.window?.decorView?.let { dv ->
            apply(ctx, dv); watch(ctx, dv)
            fadeScrollEdges(ctx, dv)
        }
        // filter cahaya biru ikut menutupi dialog
        // (selalu dipasang, tersembunyi bila filter mati: supaya perubahan filter di dalam dialog langsung terlihat)
        try { d.window?.let { NightFilter.attach(it, ctx) } } catch (t: Throwable) { }
        // tombol bawaan dialog: semuanya tombol teks M3 (label large, warna primary)
        if (pal != null) (d as? androidx.appcompat.app.AlertDialog)?.let { ad ->
            for (which in intArrayOf(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE, androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL, androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)) {
                ad.getButton(which)?.let { b ->
                    if (b.visibility == View.VISIBLE) {
                        Ed.dialogButton(b, pal.s, which == androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                    }
                }
            }
            // daftar pilihan (setItems / pilihan tunggal / ganda): baris tanpa garis pemisah, state layer saat ditekan
            (swapFastList(ad) ?: ad.listView)?.let { lv ->
                lv.divider = null; lv.dividerHeight = 0
                // sorotan bawaan ListView dimatikan: baris sudah punya sorotan sendiri (kalau tidak, jadi dobel)
                lv.selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
                lv.isFastScrollEnabled = lv !is FastScrollListView; lv.isVerticalScrollBarEnabled = false
                fun style(c: View) {
                    if (c.background !is M3.Shape) Ed.row(c, pal.s)
                    if (ctx is BrowserActivity) (c as? TextView)?.textSize = M3.web(16f)
                }
                for (i in 0 until lv.childCount) style(lv.getChildAt(i))
                lv.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                    override fun onChildViewAdded(parent: View?, child: View?) { child?.let { style(it) } }
                    override fun onChildViewRemoved(parent: View?, child: View?) {}
                })
            }
        }
        // judul dialog: headline small (24sp), mengikuti font aplikasi bila sudah dipilih
        d.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.apply {
            M3.Type.apply(this, M3.Type.R.HeadlineSmall, pal?.s?.onSurface)
            appTypeface(ctx)?.let { typeface = it }
            tag = "titleFont"
        }
        alignTitle(d)
        if (ctx is BrowserActivity) d.window?.decorView?.let { browserText(it) }
    }

    /** Judul dialog disejajarkan dengan tepi kiri/kanan isinya (tiap dialog punya padding isi sendiri). */
    private fun alignTitle(d: Dialog) {
        val head = d.findViewById<View>(androidx.appcompat.R.id.title_template) ?: return
        var v: View? = d.findViewById<ViewGroup>(androidx.appcompat.R.id.custom)?.getChildAt(0)
        while (v is android.widget.ScrollView) v = v.getChildAt(0)
        val side = v?.paddingLeft ?: 0
        if (side > 0) head.setPadding(side, head.paddingTop, side, head.paddingBottom)
    }

    /** Ukuran huruf dialog browser (dipasang terakhir, menimpa pengecilan kolom isian). Baris daftar diatur terpisah. */
    private fun browserText(v: View) {
        if (v is android.widget.AbsListView) return
        if (v is TextView) v.textSize = M3.web(when {
            v.id == androidx.appcompat.R.id.alertTitle -> 19f
            v is android.widget.EditText -> 17f
            v.id == android.R.id.message -> 15f
            else -> 14f
        })
        if (v is ViewGroup) for (i in 0 until v.childCount) browserText(v.getChildAt(i))
    }
}

/** Pengganti AlertDialog.Builder: dialog yang dibuat otomatis mengikuti warna dan font aplikasi.
 *  Semua dialog berupa dialog Material Design 3 di tengah dengan sudut 24dp (parameter mode dipertahankan hanya demi kompatibilitas). */
class FBuilder(private val ctx: Context, private val mode: Int = AppStyle.MODE_CENTER, private val anchor: View? = null, private val pal: () -> AppStyle.Pal) : AlertDialog.Builder(ctx) {
    /** Isi dialog disiapkan (font aplikasi, ruang bawah area gulir) sebelum dialog tampil, supaya ukurannya tidak berubah saat fade-in. */
    override fun setView(view: View?): AlertDialog.Builder {
        if (view != null) { AppStyle.apply(ctx, view); AppStyle.fadeScrollEdges(ctx, view); AppStyle.fixButtonRows(view); AppStyle.compactFields(view) }
        if (view is android.widget.EditText && view.parent == null) {
            val side = (24 * ctx.resources.displayMetrics.density).toInt()
            val box = android.widget.FrameLayout(ctx).apply { setPadding(side, 0, side, 0); addView(view, android.widget.FrameLayout.LayoutParams(-1, -2)) }
            return super.setView(box)
        }
        return super.setView(view)
    }

    override fun create(): AlertDialog {
        val d = super.create()
        val early = AppStyle.createNow(d)          // isi dialog dibuat dulu, baru jendela diatur (pengaturan jendela tidak lagi ditimpa saat tampil)
        AppStyle.prepareWindow(ctx, d, pal(), mode, anchor)
        if (early) { AppStyle.finishDialog(ctx, d, mode, pal(), true); Lang.watch(d.window?.decorView) }
        else d.setOnShowListener { AppStyle.finishDialog(ctx, d, mode, pal()); Lang.watch(d.window?.decorView) }
        return d
    }
}

/** ScrollView dengan tinggi maksimum dan scroll cepat (dialog dan menu supaya tidak melewati bagian atas layar). */
class MaxHeightScrollView(ctx: Context, var maxHeightPx: Int) : FastScrollView(ctx) {
    val baseMaxPx: Int = maxHeightPx
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = android.view.View.MeasureSpec.getMode(heightMeasureSpec)
        val size = android.view.View.MeasureSpec.getSize(heightMeasureSpec)
        val limit = if (mode == android.view.View.MeasureSpec.UNSPECIFIED) maxHeightPx else minOf(maxHeightPx, size)
        super.onMeasure(widthMeasureSpec, android.view.View.MeasureSpec.makeMeasureSpec(limit, android.view.View.MeasureSpec.AT_MOST))
    }
}
