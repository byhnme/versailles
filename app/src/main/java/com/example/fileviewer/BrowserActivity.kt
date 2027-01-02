package com.example.fileviewer

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Perpustakaan online: browser mini untuk membaca/menelusuri Wattpad dan situs bacaan lain. Tombol "Unduh EPUB" mengirim halaman yang
 * sedang dibuka ke pengunduh yang sama dengan layar Unduh Wattpad (cerita/bab Wattpad atau halaman web biasa, hasilnya EPUB lengkap dengan
 * gambar). Tautan langsung ke berkas .epub di situs mana pun diunduh lewat pengelola unduhan Android ke folder Download.
 */
class BrowserActivity : AppCompatActivity() {
    private val pal by lazy { AppStyle.paletteFromPrefs(this) }
    private val sch get() = pal.s
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Ed.toast(this, Lang.tr(s), sch, 96, false)

    /** Satu tab: WebView sendiri (halaman, riwayat, dan login terpisah) + judul, alamat, ikon. lib = tab sedang menampilkan daftar situs. */
    private class Tab(var web: WebView, val incognito: Boolean = false) { var title = ""; var url = ""; var icon: Bitmap? = null; var lib = true; var suspended = false; var state: Bundle? = null; var lastUsed = System.currentTimeMillis() }
    private val tabs = ArrayList<Tab>()
    private lateinit var topBox: LinearLayout      // kolom alamat + bilah kemajuan
    private lateinit var bottomBox: LinearLayout   // deretan tab + navigasi bawah
    private var barsMode = 3       // bilah atas/bawah: 0 ketuk saja, 1 ketuk + gulir naik, 2 selalu tampil (sama seperti saat membaca cerita)
    private var barsHidden = false
    private var reloading = false   // halaman baru dimuat: guliran otomatisnya tidak menggerakkan bilah
    private var pinching = false   // dua jari di halaman: WebView tidak boleh bergeser di bawah jari
    private var curTab = 0
    private val web: WebView get() = tabs[curTab].web
    private lateinit var content: FrameLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var libScroll: FastScrollView
    private lateinit var libBox: LinearLayout
    private lateinit var btnBack: ImageView
    private lateinit var btnFwd: ImageView
    private lateinit var btnRead: ImageView
    private lateinit var btnSave: ImageView   // bintang: kuning terisi bila halaman ini sudah di-bookmark
    private val pageTitle: String get() = tabs.getOrNull(curTab)?.title ?: ""

    private var shownScale = 0f
    private var fileCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private val PICK_FILE = 4711
    private var retriedUrl = ""
    private var retriedAt = 0L
    /** Halaman yang gagal karena jaringan: dimuat ulang sendiri saat kembali ke aplikasi. */
    private val failedViews = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    private val pullHint: ImageView by lazy {
        ImageView(this).apply {
            AppIcons.set(context, this, "refresh", sch.primary)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(sch.surfaceContainer) }
            elevation = dp(4).toFloat(); setPadding(dp(9), dp(9), dp(9), dp(9)); visibility = View.GONE
            content.addView(this, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_FILE) return
        val many = data?.clipData
        val picked: Array<Uri>? = if (resultCode != RESULT_OK) null
            else if (many != null) Array(many.itemCount) { many.getItemAt(it).uri }
            else data?.data?.let { arrayOf(it) }
        fileCallback?.onReceiveValue(picked); fileCallback = null
    }

    /** Mode baca: sisakan judul dan isi artikel. Dijalankan lagi = muat ulang halaman aslinya. */
    private fun readerMode() {
        if (web.visibility != View.VISIBLE || web.url?.startsWith("http") != true) { toast("Buka dulu halaman artikel"); return }
        val script = (if (EpubCore.available) core.webReaderScript() else null) ?: return
        val target = web
        target.evaluateJavascript(script) { r ->
            if (r == "0") { toast("Halaman ini tidak punya teks artikel"); return@evaluateJavascript }
            if (r == "1") readerViews.add(target) else readerViews.remove(target)
            updateReader()
            btnRead.animate().cancel(); btnRead.rotationY = -90f; btnRead.animate().rotationY(0f).setDuration(220).start()
            web.postDelayed({ barsInsets() }, 100)   // judul jangan tertutup bilah atas
        }
    }
    /** Tab yang sedang menampilkan mode baca. */
    private val readerViews = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    private fun inReader() = tabs.isNotEmpty() && web.visibility == View.VISIBLE && web in readerViews
    private fun updateReader() {
        if (!::btnRead.isInitialized) return
        val on = inReader()
        AppIcons.set(this, btnRead, "reader", if (on) sch.onSecondaryContainer else sch.onSurfaceVariant)
        val pad = btnRead.paddingLeft
        if (on) Ed.iconSelected(btnRead, sch) else Ed.icon(btnRead, sch)
        btnRead.setPadding(pad, pad, pad, pad)
    }
    /** Ukuran teks halaman web mengikuti skala huruf aplikasi (bawaan = 100%). */
    private fun webZoom() = Math.round(M3.uiScale / AppStyle.DEF_UI_SCALE * 100)
    private fun type(v: TextView, r: M3.Type.R, color: Int) {
        M3.Type.apply(v, r, color)
        // judul halaman dibuat lebih ringkas; teks lain sedikit diperbesar
        v.textSize = if (r == M3.Type.R.HeadlineLarge) M3.ui(28f) else M3.web(r.sp)
    }
    private fun sp() = getSharedPreferences("browser", 0)

    /** Situs di perpustakaan: hanya yang dibintangi pengguna di browser. Format dan aturannya di Rust (bookmarks.rs). */
    private fun sitesRaw(): String = sp().getString("sites", "") ?: ""

    private fun sites(): List<Pair<String, String>> {
        if (!EpubCore.available) return emptyList()
        val a = JSONArray(core.bmList(sitesRaw()) ?: "[]")
        return (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
    }

    companion object { var alive = false }   // browser masih ada (mungkin disembunyikan di belakang beranda)

    /** Tutup tanpa membuang tab: beranda diangkat ke depan, halaman tetap utuh di belakangnya (tidak dimuat ulang). */
    private fun hideBrowser() {
        saveTabs()
        tabs.forEach { it.web.onPause() }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        (intent.dataString ?: intent.getStringExtra("url"))?.let { if (it.startsWith("http")) { openTab(it); updateNav() } }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        alive = true
        // sisa data penyamaran dari sesi sebelumnya (mis. aplikasi dimatikan paksa) dibuang
        if (incognitoSupported()) try { androidx.webkit.ProfileStore.getInstance().deleteProfile("incognito") } catch (e: Throwable) { }
        AppStyle.loadScales(this)
        shownScale = M3.uiScale
        AdBlock.init(this)
        applyDns()
        window.statusBarColor = sch.surfaceContainer
        if (!pal.dark) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

        btnBack = ib("chev_l") { goBack() }
        btnFwd = ib("chev_r") { if (web.visibility != View.VISIBLE) { if (hasPage()) backToPage() } else if (web.canGoForward()) slideHistory(true) }
        val btnClose = ib("close") { hideBrowser() }
        val btnReload = ib("refresh") { if (web.visibility == View.VISIBLE) web.reload() else buildLibrary() }
        val btnMore = ib("more") { showMenu() }
        val btnHome = ib("home") { showLibrary() }
        btnSave = ib("star") { toggleBookmark() }

        urlBar = EditText(this).apply {
            hint = "Cari atau ketik alamat web"; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            type(this, M3.Type.R.BodyMedium, sch.onSurface); setHintTextColor(sch.onSurfaceVariant)
            Ed.searchBar(this, sch); setPadding(dp(16), dp(10), dp(16), dp(10))
            M3.Shape.quiet[this] = true
            setOnEditorActionListener { v, id, ev ->
                if (id == EditorInfo.IME_ACTION_GO || (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER)) { go(v.text.toString()); true } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { if (hasFocus()) suggest(s?.toString() ?: "") }
            })
        }
        fun gap() = View(this)
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE; Ed.progress(this, sch) }


        libBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(48)) }
        libScroll = FastScrollView(this).apply { addView(libBox) }
        content = FrameLayout(this).apply {
            addView(libScroll, FrameLayout.LayoutParams(-1, -1))   // WebView tiap tab disisipkan di bawahnya (indeks 0) oleh openTab
        }
        tabScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        tabRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tabScroll.addView(tabRow, FrameLayout.LayoutParams(-2, -2))
        val btnNewTab = ib("plus") { openTab(null) }
        newTabBtn = btnNewTab
        val tabStrip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(4), dp(6)); setBackgroundColor(sch.surfaceContainer)
            addView(tabScroll, LinearLayout.LayoutParams(0, -2, 1f))
            addView(btnNewTab, LinearLayout.LayoutParams(dp(44), dp(44)))
        }

        val dl = ImageView(this).apply {
            contentDescription = "Unduh EPUB"; scaleType = ImageView.ScaleType.CENTER_INSIDE
            AppIcons.set(context, this, "book", sch.onSurface); Ed.icon(this, sch); setPadding(dp(7), dp(7), dp(7), dp(7))
            setOnClickListener { onDownload() }
        }
        val btnMarks = ib("bookmark") { showBookmarks() }.apply { contentDescription = "Daftar bookmark" }
        btnRead = ib("reader") { readerMode() }.apply { contentDescription = "Mode baca" }
        val bottom = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(6), dp(4), dp(6)); background = Ed.bar(sch, this, false)
        }
        val views = mapOf<String, View>("home" to btnHome, "star" to btnSave, "reload" to btnReload, "close" to btnClose, "back" to btnBack,
            "url" to urlBar, "fwd" to btnFwd, "marks" to btnMarks, "read" to btnRead, "dl" to dl, "more" to btnMore)
        val navViews = ArrayList<View>()

        // saat mengetik alamat: pilihan mesin pencari di kiri, hapus dan salin di kanan; tombol navigasi disembunyikan agar lega
        val engineLetter = TextView(this).apply {
            gravity = Gravity.CENTER; tag = "keepFont"; type(this, M3.Type.R.TitleMedium, sch.primary)
        }
        val engineIcon = ImageView(this)
        val engineBtn = FrameLayout(this).apply {
            Ed.row(this, sch)
            addView(engineLetter, FrameLayout.LayoutParams(-1, -1))
            addView(engineIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        fun showEngine() {
            val name = engine()
            engineLetter.text = name.take(1); engineLetter.visibility = View.VISIBLE; engineIcon.setImageDrawable(null)
            engineBtn.contentDescription = "Mesin pencari: $name"
            val host = Uri.parse((if (EpubCore.available) core.webNormalize("a b", name) else null) ?: "").host ?: ""
            Favicons.load(this, host) { if (engine() == name) { engineIcon.setImageBitmap(it); engineLetter.visibility = View.GONE } }
        }
        engineBtn.setOnClickListener { engineDialog { showEngine() } }
        showEngine()
        val clearBtn = ib("close") { if (urlBar.text.isEmpty()) hideKeyboard() else urlBar.setText("") }
        val copyBtn = ib("copy") { if (urlBar.text.isNotEmpty()) copyText(urlBar.text.toString()) }
        val typingOnly = listOf<View>(engineBtn, clearBtn, copyBtn)
        val navOnly = navViews
        typingOnly.forEach { it.visibility = View.GONE }
        fun place() {
            top.removeAllViews(); bottom.removeAllViews(); navViews.clear()
            bottom.addView(engineBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
            for (entry in barSpec().split(',')) {
                val id = entry.substringBeforeLast(':')
                val v = views[id] ?: continue
                when (entry.substringAfterLast(':')) {
                    "1" -> { if (v !== urlBar) v.setPadding(dp(10), dp(10), dp(10), dp(10)); top.addView(v, LinearLayout.LayoutParams(0, dp(44), 1f)) }
                    "2" -> if (v === urlBar) bottom.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        else { v.setPadding(dp(7), dp(7), dp(7), dp(7)); bottom.addView(v, LinearLayout.LayoutParams(dp(36), dp(44))); navViews.add(v) }
                }
            }
            bottom.addView(clearBtn, LinearLayout.LayoutParams(dp(40), dp(44)))
            bottom.addView(copyBtn, LinearLayout.LayoutParams(dp(40), dp(44)))
            top.visibility = if (top.childCount == 0) View.GONE else View.VISIBLE
        }
        /** Tekan lama ikon lalu lepas di ikon lain (atau di ruang kosong bilah). */
        fun dropTarget(v: View, target: String, row: String) {
            v.setOnDragListener { _, e ->
                val from = e.localState as? String
                if (e.action == android.view.DragEvent.ACTION_DROP && from != null && from != target) {
                    core.moveItem(barSpec(), from, target, row)?.let { sp().edit().putString("layout", it).apply() }
                    v.post { place() }
                }
                from != null
            }
        }
        if (EpubCore.available) {
            for ((id, v) in views) {
                dropTarget(v, id, "")
                if (v !== urlBar) v.setOnLongClickListener { it.startDragAndDrop(null, View.DragShadowBuilder(it), id, 0); true }
            }
            dropTarget(top, "", "1"); dropTarget(bottom, "", "2")
        }
        place()

        urlBar.setOnFocusChangeListener { _, f ->
            typingOnly.forEach { it.visibility = if (f) View.VISIBLE else View.GONE }
            navOnly.forEach { it.visibility = if (f) View.GONE else View.VISIBLE }
            if (f) urlBar.post { urlBar.selectAll() } else suggestBox.visibility = View.GONE
        }

        barsMode = sp().getInt("bars", 3)
        topBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ed.backdrop(sch)
            addView(top, LinearLayout.LayoutParams(-1, -2))
            if (sp().getInt("tabpos", 0) == 1) addView(tabStrip, LinearLayout.LayoutParams(-1, -2))
            addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        }
        bottomBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ed.backdrop(sch)
            if (sp().getInt("tabpos", 0) == 0) addView(tabStrip, LinearLayout.LayoutParams(-1, -2))
            addView(bottom, LinearLayout.LayoutParams(-1, -2))
        }
        // isi halaman memenuhi layar; bilah menimpa di atas dan bawahnya (dan menyingkir saat disembunyikan), seperti bilah saat membaca cerita
        val root = FrameLayout(this).apply {
            background = Ed.backdrop(sch)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            addView(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(suggestBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(videoBtn, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(12) })
        }
        topBox.animate().setUpdateListener { GulirLog.add("bilah atas=${topBox.translationY.toInt()} ruang=${content.paddingTop}") }
        topBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> barsInsets() }
        bottomBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> barsInsets() }
        rootBox = root
        // navigasi HP transparan: halaman dan bilah digambar sampai tepi bawah, tombol bilah tetap di atas navigasi
        @Suppress("DEPRECATION")
        run {
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (!pal.dark && android.os.Build.VERSION.SDK_INT >= 26) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or flags
            root.setOnApplyWindowInsetsListener { v, i ->
                v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, 0)
                bottomBox.setPadding(0, 0, 0, i.systemWindowInsetBottom)
                i.consumeSystemWindowInsets()
            }
        }
        setContentView(root)
        AppStyle.watch(this, window.decorView)   // huruf pilihan dan terjemahan, dipasang sebelum digambar
        if (!restoreTabs()) openTab(null)
        (intent?.dataString ?: intent?.getStringExtra("url"))?.let { if (it.startsWith("http")) openTab(it) }   // dibuka dari layar lain (mis. katalog OPDS: "Buka di browser")
        buildLibrary()
        updateNav()
    }

    private fun newWebView(incognito: Boolean = false): WebView = FastScrollWebView(this).apply {
        // profil WebView terpisah: cookie, penyimpanan situs, dan cache tidak bercampur dengan tab biasa (harus dipasang paling awal)
        if (incognito) androidx.webkit.WebViewCompat.setProfile(this, PRIVATE)
        // bilah yang sedang tampil menimpa halaman: jalur pegangan berada di antaranya
        thumb.insetTop = { if (barsPinned()) 0f else (topBox.height + topBox.translationY).coerceAtLeast(0f) }
        thumb.insetBottom = { if (barsPinned() || barsHidden) 0f else bottomBox.height.toFloat() }
        visibility = View.GONE
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        @Suppress("DEPRECATION") run { settings.databaseEnabled = true }
        // sesi login tetap tersimpan: cookie (termasuk pihak ketiga, dipakai alur login situs) diterima dan ditulis ke penyimpanan
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        // tampil seperti Chrome biasa (tanpa penanda WebView), supaya login situs tidak ditolak
        settings.userAgentString = settings.userAgentString.replace("; wv", "").replace(" Version/4.0", "")
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        applyView(this)
        // simpan halaman sebelumnya di memori supaya mundur/maju tidak memuat ulang (bila WebView mendukung)
        @Suppress("UnsafeOptInUsageError")
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.BACK_FORWARD_CACHE))
            androidx.webkit.WebSettingsCompat.setBackForwardCacheEnabled(settings, true)
        settings.setSupportZoom(true)
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                // magnet (torrent) diteruskan ke aplikasi torrent, hanya bila benar-benar diketuk
                if (u.startsWith("magnet:", ignoreCase = true)) {
                    if (request.hasGesture()) try {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                    } catch (_: android.content.ActivityNotFoundException) { toast("Pasang aplikasi torrent untuk membuka tautan ini") }
                    return true
                }
                if (!(u.startsWith("http://") || u.startsWith("https://"))) return true   // skema lain (market://, intent://, aplikasi) diabaikan
                if (request.isForMainFrame && AdBlock.isPopup(u, (view.tag as? String) ?: "")) { toast("Pengalihan iklan diblokir"); return true }
                return false
            }
            /** Pemblokir iklan: permintaan sumber daya (bukan halaman utama) yang cocok dengan filter dibalas kosong. Jalan di thread jaringan WebView. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                sniff(view, request.url.toString(), request.requestHeaders)
                if (!request.isForMainFrame && AdBlock.shouldBlock(request.url.toString(), (view.tag as? String) ?: "")) {
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }
            override fun onReceivedError(view: WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                super.onReceivedError(view, request, error)
                if (!request.isForMainFrame || error.errorCode !in listOf(WebViewClient.ERROR_UNKNOWN, WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_IO, WebViewClient.ERROR_TIMEOUT)) return
                failedViews.add(view)
                val url = request.url.toString()
                val now = android.os.SystemClock.elapsedRealtime()
                if (url == retriedUrl && now - retriedAt < 30_000) return   // sudah dicoba: biarkan halaman galat tampil
                retriedUrl = url; retriedAt = now
                view.postDelayed({ if (view.url == url) view.reload() }, 1200)
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (view === web) reloading = true
                view.tag = Uri.parse(url).host ?: ""   // dibaca shouldInterceptRequest untuk menentukan pihak pertama/ketiga
                videos.remove(view); refreshVideoBtn()
                readerViews.remove(view); failedViews.remove(view)
                tabOf(view)?.let { it.url = url; it.lib = false }
                if (view === web && !urlBar.hasFocus()) urlBar.setText(url)
                updateNav()
            }
            // situs satu halaman (mis. Wattpad) berganti alamat tanpa memuat ulang: bintang ikut diperbarui
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (tabOf(view)?.url != url) { videos.remove(view); refreshVideoBtn(); readerViews.remove(view) }
                view.tag = Uri.parse(url).host ?: ""
                tabOf(view)?.url = url
                if (view === web && !urlBar.hasFocus() && web.visibility == View.VISIBLE) urlBar.setText(url)
                if (view === web && web.visibility == View.VISIBLE) updateNav() else updateStar()
            }
            override fun onPageCommitVisible(view: WebView, url: String) { injectAdCss(view, url); if (view === web) barsInsets() }
            override fun onPageFinished(view: WebView, url: String) {
                tabOf(view)?.url = url
                if (view === web && !urlBar.hasFocus()) urlBar.setText(url)
                updateNav(); CookieManager.getInstance().flush(); refreshTabs()
                getSharedPreferences("browser_ua", MODE_PRIVATE).edit().putString("ua", view.settings.userAgentString).apply()
                injectAdCss(view, url)
                if (view === web) view.post { barsInsets() }   // halaman baru mulai dari puncak
                // banyak situs mematikan cubit-zoom lewat meta viewport; izinkan lagi
                view.evaluateJavascript("(function(){var m=document.querySelector('meta[name=viewport]');if(!m)return;" +
                    "var c=(m.getAttribute('content')||'').split(',').filter(function(p){return !/user-scalable|maximum-scale|minimum-scale/i.test(p)});" +
                    "c.push('user-scalable=yes','maximum-scale=10');m.setAttribute('content',c.join(','))})()", null)
                if (sp().getBoolean("desktop", false)) view.evaluateJavascript(
                    "(function(){var m=document.querySelector('meta[name=viewport]');if(m)m.setAttribute('content','width=1200')})()", null)
                // pramuat: saat tautan sesitus disentuh (dan halaman "berikutnya"), minta lebih dulu
                if (sp().getBoolean("preload", false)) view.evaluateJavascript(
                    "(function(){if(window.__pre)return;window.__pre={};function p(u){if(__pre[u])return;__pre[u]=1;var l=document.createElement('link');l.rel='prefetch';l.href=u;document.head.appendChild(l)}" +
                    "document.addEventListener('touchstart',function(e){var a=e.target.closest&&e.target.closest('a[href]');if(a&&a.origin===location.origin&&a.href.split('#')[0]!==location.href.split('#')[0])p(a.href)},{passive:true});" +
                    "var n=document.querySelector('link[rel=next],a[rel=next]');if(n&&n.href)p(n.href)})()", null)
                if (tabOf(view)?.incognito != true) WebLog.visit(this@BrowserActivity, url, view.title ?: tabOf(view)?.title ?: "")
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: android.webkit.ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try {
                    val i = p.createIntent()
                    if (p.mode == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    startActivityForResult(i, PICK_FILE); true
                } catch (_: android.content.ActivityNotFoundException) { fileCallback = null; toast("Tidak ada aplikasi pemilih file"); false }
            }
            // layar penuh untuk pemutar bawaan situs
            override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
                if (fullView != null) { callback.onCustomViewHidden(); return }
                fullView = view; fullDone = callback
                view.setBackgroundColor(android.graphics.Color.BLACK)
                (window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(-1, -1))
                immersive(true)
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            override fun onHideCustomView() { exitFull() }
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view !== web) return
                this@BrowserActivity.progress.progress = newProgress
                this@BrowserActivity.progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }
            override fun onReceivedTitle(view: WebView, title: String?) {
                tabOf(view)?.title = title ?: ""; refreshTabs()
                if (!title.isNullOrBlank()) tabOf(view)?.url?.let { u -> WebLog.retitle(this@BrowserActivity, u, title) }
            }
            override fun onReceivedIcon(view: WebView, icon: Bitmap?) { tabOf(view)?.icon = icon; refreshTabs()
                // tab samaran tidak disimpan ikonnya
                if (icon != null && tabOf(view)?.incognito != true) Favicons.put(this@BrowserActivity, Uri.parse(view.url ?: "").host ?: "", icon) }
        }
        setDownloadListener { url, ua, cd, mime, _ -> onFileLink(url, ua, cd, mime) }
        // ketuk di area kosong halaman (bukan tautan, gambar, atau kolom isian) memunculkan/menyembunyikan bilah; menggulir menyembunyikannya
        val self = this
        val tapDetector = android.view.GestureDetector(context, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                if (self === web && self.hitTestResult.type == WebView.HitTestResult.UNKNOWN_TYPE) barsEvent(0, true)
                return false
            }
        })
        // Di puncak halaman, bilah dan web digeser bersama mengikuti jari; baru setelah itu halaman digulir (tidak pernah sekaligus).
        var seenY = 0f       // posisi jari yang diteruskan ke WebView (tanpa bagian yang dipakai menggeser bilah)
        var startY = 0f
        var rawBefore = 0f
        var dragged = false
        var touching = false
        var travel = 0f      // jarak jari (di layar) sejak arah terakhir berubah
        var pullFrom = Float.NaN
        var pullReady = false
        var pinchShift = 0f
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        setOnTouchListener { v, ev ->
            if (self === web) GulirLog.add("sentuh a=${ev.actionMasked} jari=${ev.rawY.toInt()} y=${ev.y.toInt()} gulir=${v.scrollY} web=${v.translationY.toInt()}")
            // kolom alamat yang masih fokus membuat bilah tersemat, sehingga guliran pertama tidak menyembunyikannya
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && self === web && urlBar.hasFocus()) { hideKeyboard(); v.requestFocus(); barsInsets() }
            touching = ev.actionMasked != android.view.MotionEvent.ACTION_UP && ev.actionMasked != android.view.MotionEvent.ACTION_CANCEL
            if (ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL || ev.pointerCount > 1) { if (pullReady) pullHint.visibility = View.GONE; pullReady = false; pullFrom = Float.NaN }
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) pinching = false
            if (ev.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN && !pinching) {
                pinching = true
                pinchShift = seenY - ev.y
                v.animate().cancel()
                pullHint.visibility = View.GONE; pullReady = false; pullFrom = Float.NaN
            }
            if (pinching) {
                // geseran koordinat yang sama dipakai sampai semua jari diangkat, jadi posisi jari tidak pernah meloncat
                ev.offsetLocation(0f, pinchShift)
                tapDetector.onTouchEvent(ev)
                if (!touching) { pinching = false; if (self === web) { barsInsets() } }
                return@setOnTouchListener false
            }
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { travel = 0f; reloading = false; seenY = ev.y; startY = ev.y; rawBefore = ev.rawY; dragged = false; pullFrom = Float.NaN; pullReady = false; (v as? FastScrollWebView)?.topHit = false }
                else -> if (ev.pointerCount == 1) {
                    val d = ev.rawY - rawBefore
                    rawBefore = ev.rawY
                    val rest = d
                    seenY += rest
                    // web tidak boleh bergeser selagi disentuh (itu yang membuat halaman melompat mundur): arah jari
                    // dicatat dulu, bilah baru bergerak setelah jari diangkat
                    if (self === web && ev.actionMasked == android.view.MotionEvent.ACTION_MOVE) {
                        if (d * travel < 0f) travel = 0f
                        travel += d
                    }
                    if (self === web && ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        // sembunyi cukup geseran pendek; muncul butuh geseran naik yang jelas (panjang, atau sentakan cepat)
                        val hide = travel < -dp(24) && v.canScrollVertically(1)
                        val show = travel > dp(120) || (travel > dp(56) && ev.eventTime - ev.downTime < 220)
                        if (hide) barsEvent(100, false) else if (show) barsEvent(-100, false)
                    }
                    if (self === web && ev.actionMasked == android.view.MotionEvent.ACTION_MOVE) {
                        if (pullFrom.isNaN() && d > 0 && v.scrollY == 0 && (v as? FastScrollWebView)?.topHit == true) pullFrom = ev.rawY
                        pullReady = !pullFrom.isNaN() && ev.rawY - pullFrom > dp(90)
                        if (pullReady) { pullHint.translationY = if (::topBox.isInitialized) topBox.height.toFloat() else 0f; pullHint.bringToFront() }
                        if (pullReady || !pullFrom.isNaN()) pullHint.visibility = if (pullReady) View.VISIBLE else View.GONE
                    }
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && pullReady) { pullHint.visibility = View.GONE; web.reload() }
                    ev.offsetLocation(0f, seenY - ev.y)
                }
            }
            tapDetector.onTouchEvent(ev)
            false
        }
        overScrollMode = View.OVER_SCROLL_NEVER   // halaman tidak melar saat ditarik di puncak
        // sama seperti pembaca cerita: halaman diam, bilah meluncur di atasnya mengikuti arah gulir
        setOnScrollChangeListener { _, _, sy, _, oy ->
            if (self === web) GulirLog.add("gulir $oy>$sy web=${translationY.toInt()} sentuh=$touching")
            if (self === web) topFollow()
            if (self === web && !pinching && !reloading && !touching) {   // hanya saat meluncur setelah jari lepas
                if (sy <= 0 && oy > 0) barsShow(true)   // selebihnya ditentukan jari
            }
        }
        // tekan lama pada tautan (teks atau gambar bertautan): buka di tab baru di latar belakang.
        // Untuk gambar bertautan, hit-test hanya memberi alamat GAMBAR; alamat tautannya diminta terpisah (requestFocusNodeHref).
        setOnLongClickListener {
            if (dragged) return@setOnLongClickListener true
            val hit = hitTestResult
            val extra = hit.extra ?: ""
            if (hit.type == WebView.HitTestResult.IMAGE_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                if (hit.type == WebView.HitTestResult.IMAGE_TYPE) imageMenu(extra, "")
                else requestFocusNodeHref(android.os.Handler(android.os.Looper.getMainLooper()) { m ->
                    imageMenu(extra, m.data?.getString("url") ?: ""); true
                }.obtainMessage())
                true
            } else {
                val t = (if (EpubCore.available) core.webLongPressTarget(hit.type, extra) else null) ?: ""
                if (t.startsWith("http")) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    openTab(t, activate = false)
                    true
                } else false
            }
        }
    }

    private fun imageMenu(src: String, link: String) {
        if (isFinishing || src.isEmpty()) return
        val labels = arrayListOf("Simpan gambar", "Buka gambar di tab baru", "Salin alamat gambar")
        val acts = arrayListOf<() -> Unit>({ saveImage(src) }, { openTab(src, activate = false) }, { copyText(src) })
        if (link.startsWith("http")) { labels.add("Buka tautan di tab baru"); acts.add { openTab(link, activate = false) } }
        FBuilder(this) { pal }.setTitle(if (src.startsWith("data:")) "Gambar" else src.take(60))
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }.setNegativeButton("Batal", null).show()
    }

    private fun saveImage(src: String) {
        if (src.startsWith("data:image/")) {
            try {
                val mime = src.substring(5).substringBefore(';').substringBefore(',')
                val body = src.substringAfter(',')
                val bytes = if (src.substringBefore(',').endsWith(";base64")) android.util.Base64.decode(body, android.util.Base64.DEFAULT)
                    else Uri.decode(body).toByteArray()
                val ext = mime.substringAfter('/').substringBefore('+').replace("jpeg", "jpg")
                keep("gambar_${System.currentTimeMillis()}.$ext", mime, bytes)
            } catch (e: Exception) { toast("Gagal menyimpan: ${e.message}") }
            return
        }
        var name = android.webkit.URLUtil.guessFileName(src, null, null)
        if (!Regex("(?i).+\\.(jpe?g|png|gif|webp|bmp|svg|avif)$").matches(name)) name = name.substringBeforeLast('.') + ".jpg"
        downloadAny(src, web.settings.userAgentString, name)
    }

    private fun ib(name: String, f: () -> Unit) = ImageView(this).apply {
        AppIcons.set(context, this, name, sch.onSurfaceVariant); Ed.icon(this, sch)
        setPadding(dp(7), dp(7), dp(7), dp(7)); setOnClickListener { f() }
    }

    // ---------- navigasi ----------
    private val core by lazy { EpubCore() }

    /** Isian alamat -> URL (aturannya ada di Rust: weburl.rs). */
    private fun normalize(s: String): String = (if (EpubCore.available) core.webNormalize(s, engine()) else null) ?: s.trim()

    /** Daftar mesin pencari dan alamatnya ada di Rust (weburl.rs). */
    private val engines: List<String> by lazy {
        val a = JSONArray((if (EpubCore.available) core.webEngines() else null) ?: "[\"Google\"]")
        (0 until a.length()).map { a.getString(it) }
    }
    private fun engine() = sp().getString("engine", null)?.takeIf { it in engines } ?: engines[0]

    private fun engineDialog(changed: () -> Unit) {
        FBuilder(this) { pal }.setTitle("Mesin pencari")
            .setSingleChoiceItems(engines.toTypedArray(), engines.indexOf(engine())) { d, w ->
                sp().edit().putString("engine", engines[w]).apply()
                changed(); d.dismiss()
            }.setNegativeButton("Batal", null).show()
    }

    /** Saran alamat saat mengetik: dari situs berbintang dan riwayat (keduanya tetap ada setelah aplikasi ditutup). */
    private val suggestBox: LinearLayout by lazy {
        LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(sch.surfaceContainer); elevation = dp(8).toFloat(); visibility = View.GONE }
    }

    private var lastSuggest = ""
    private fun suggest(input: String) {
        val q = input.trim().lowercase()
        val all = JSONArray()   // [alamat, judul]; disaring dan diurutkan di Rust
        if (q.isNotEmpty()) {
            for ((a, b) in sites()) all.put(if (a.startsWith("http")) JSONArray().put(a).put(b) else JSONArray().put(b).put(a))
            for (o in WebLog.list(this, false, q, 40)) all.put(JSONArray().put(o.optString("url")).put(o.optString("title")))
        }
        val top = ArrayList<Pair<String, String>>()
        if (EpubCore.available) try {
            val r = JSONArray(core.suggest(all.toString(), q) ?: "[]")
            for (i in 0 until r.length()) r.getJSONArray(i).let { top.add(it.getString(0) to it.getString(1)) }
        } catch (e: Throwable) { }
        val key = top.toString()
        if (key == lastSuggest && suggestBox.childCount == top.size) { suggestBox.visibility = if (top.isEmpty()) View.GONE else View.VISIBLE; return }
        lastSuggest = key
        suggestBox.removeAllViews()
        for ((url, title) in top) {
            suggestBox.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(9), dp(20), dp(9))
                if (title.isNotBlank()) addView(TextView(context).apply { text = title; setSingleLine(); ellipsize = TextUtils.TruncateAt.END; type(this, M3.Type.R.BodyMedium, sch.onSurface) })
                addView(TextView(context).apply { text = url; setSingleLine(); ellipsize = TextUtils.TruncateAt.END; type(this, M3.Type.R.LabelLarge, sch.onSurfaceVariant) })
                setOnClickListener { suggestBox.visibility = View.GONE; go(url) }
            })
        }
        AppStyle.apply(this, suggestBox)
        (suggestBox.layoutParams as? FrameLayout.LayoutParams)?.let { it.bottomMargin = bottomBox.height; suggestBox.layoutParams = it }
        suggestBox.visibility = if (top.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        suggestBox.visibility = View.GONE
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBar.windowToken, 0)
        urlBar.clearFocus()
    }

    private fun go(input: String) {
        val u = normalize(input)
        if (u.isEmpty()) return
        hideKeyboard()
        showWeb(); web.loadUrl(u)
    }

    private fun showWeb() { libMode = 0; tabs[curTab].lib = false; web.visibility = View.VISIBLE; libScroll.visibility = View.GONE; web.requestFocus(); barsInsets(); updateNav(); refreshTabs() }

    private fun showLibrary() {
        hideKeyboard()
        libMode = 0
        tabs[curTab].lib = true
        web.visibility = View.GONE; libScroll.visibility = View.VISIBLE
        urlBar.setText(""); progress.visibility = View.GONE
        buildLibrary(); updateNav(); refreshTabs()
    }

    private fun goBack() {
        if (web.visibility != View.VISIBLE) {
            if (libMode != 0 && picked.isNotEmpty()) { picked.clear(); buildLibrary(); return }
            if (libMode != 0) { leavePanel(); return }   // dari Riwayat/Unduhan kembali ke asalnya
            if (tabs.size > 1) closeTab(curTab) else hideBrowser(); return
        }   // tab daftar situs: tutup tab (tab terakhir: keluar)
        if (inReader()) readerMode() else if (web.canGoBack()) slideHistory(false) else showLibrary()
    }

    private var sliding = false

    /** Mundur/maju dengan halaman lama (potret) bergeser keluar, memperlihatkan halaman tujuan. */
    private fun slideHistory(forward: Boolean) {
        if (sliding) return
        val w = tabs.getOrNull(curTab)?.web ?: return
        fun move() = if (forward) w.goForward() else w.goBack()
        if (w.width <= 0 || w.height <= 0) { move(); return }
        val shot = try {
            Bitmap.createBitmap(w.width, w.height, Bitmap.Config.RGB_565).also {
                val c = android.graphics.Canvas(it)
                c.translate(-w.scrollX.toFloat(), -w.scrollY.toFloat())
                w.draw(c)
            }
        } catch (e: Throwable) { move(); return }   // memori tidak cukup: pindah tanpa animasi
        sliding = true
        val cover = ImageView(this).apply { setImageBitmap(shot); translationY = w.translationY; elevation = dp(8).toFloat() }
        content.addView(cover, FrameLayout.LayoutParams(w.width, w.height))
        var started = false
        val start = Runnable {
            if (!started) {
                started = true
                cover.animate().translationX(if (forward) -w.width.toFloat() else w.width.toFloat()).setDuration(260)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction { content.removeView(cover); sliding = false }.start()
            }
        }
        move()
        w.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { cover.postDelayed(start, 60) }
        })
        cover.postDelayed(start, 600)   // cadangan bila WebView tidak memberi tanda
    }

    private fun updateNav() {
        val onWeb = web.visibility == View.VISIBLE
        btnBack.alpha = if (onWeb) 1f else 0.4f
        btnFwd.alpha = if (if (onWeb) web.canGoForward() else hasPage()) 1f else 0.4f
        updateStar()
        barsRefresh()
        refreshVideoBtn()
        updateReader()
    }

    // ---------- bilah atas/bawah (ketuk, gulir; aturannya di Rust: weburl.rs bars_next) ----------
    private fun barsPinned(): Boolean = barsMode == 2 || libScroll.visibility == View.VISIBLE || (::urlBar.isInitialized && urlBar.hasFocus())

    /** Isi halaman diberi ruang sebesar bilah hanya saat bilah disematkan; selain itu bilah menimpa halaman dan halaman selalu penuh. */
    private fun barsInsets() {
        if (!::topBox.isInitialized || !::bottomBox.isInitialized || !::content.isInitialized) return
        val pin = barsPinned()
        // Ukuran web tidak berubah saat bilah muncul/sembunyi (mengubahnya tiap frame membuat gulir di puncak tersendat).
        // Bilah menimpa halaman; ruang untuk puncak halaman diberikan di dalam halaman itu sendiri.
        val t = if (pin && topBox.visibility == View.VISIBLE) topBox.height else 0
        val b = if (pin) bottomBox.height else 0
        if (content.paddingTop != t || content.paddingBottom != b) content.setPadding(0, t, 0, b)
        pageSpacer(if (pin || topBox.visibility != View.VISIBLE) 0 else topBox.height)
        topFollow()
    }

    /** Bilah atas seperti bagian dari halaman ("relative"): ikut tergulir 1:1, baru terlihat lagi di puncak. */
    private fun topFollow() {
        if (!::topBox.isInitialized) return
        val w = tabs.getOrNull(curTab)?.web ?: return
        topBox.animate().cancel()
        topBox.translationY = if (barsPinned()) 0f else -w.scrollY.coerceIn(0, topBox.height).toFloat()
    }

    @Suppress("DEPRECATION")
    private fun pageSpacer(px: Int) {
        val w = tabs.getOrNull(curTab)?.web ?: return
        val css = if (px > 0) "${(px / w.scale).toInt()}px" else ""
        // header situs yang "fixed" di puncak ditaruh tepat di bawah bilah, lalu naik bersama gulir
        val js = """(function(){var d=document.documentElement;if(!d)return;d.style.paddingTop='$css';
window.__vsPad=parseFloat('$css')||0;
function fix(){var h=window.__vsPad,l=window.__vsHead||(window.__vsHead=[]);
[2,h+2].forEach(function(y){[8,innerWidth/2,innerWidth-8].forEach(function(x){
for(var e=document.elementFromPoint(x,y);e&&e!==d;e=e.parentElement){
if(getComputedStyle(e).position==='fixed'){var r=e.getBoundingClientRect();
if(h&&r.top>-1&&r.top<h+2&&r.height<innerHeight/2&&l.indexOf(e)<0)l.push(e);break;}}});});
l.forEach(function(e){if(h)e.style.setProperty('top',Math.max(0,h-scrollY)+'px','important');else e.style.removeProperty('top');});
if(!h)l.length=0;}
if(!window.__vsFix){window.__vsFix=1;var t=0;function later(){if(!t)t=requestAnimationFrame(function(){t=0;fix();});}
addEventListener('scroll',later,{passive:true,capture:true});addEventListener('transitionend',later,true);}
setTimeout(fix,0);})()"""
        w.evaluateJavascript(js, null)
    }

    private fun barsRefresh() {
        if (!::topBox.isInitialized || !::bottomBox.isInitialized) return
        if (barsPinned() && barsHidden) barsShow(true)
        barsInsets()
    }

    private fun barsShow(show: Boolean) {
        if (!::topBox.isInitialized || !::bottomBox.isInitialized) return
        if (barsHidden == !show) return
        barsHidden = !show
        GulirLog.add("BILAH ${if (show) "muncul" else "sembunyi"} mode=$barsMode")
        val d = 180L
        // bilah atas mengikuti gulir halaman (topFollow); hanya bilah yang disematkan yang dianimasikan.
        // animate() berjalan sendiri walau tanpa start(), jadi jangan dibuat bila tidak dipakai.
        if (barsPinned()) topBox.animate().translationY(0f).setDuration(d).start() else topFollow()
        bottomBox.animate().translationY(if (show) 0f else bottomBox.height.toFloat()).setDuration(d).start()
    }

    private fun barsEvent(dy: Int, tap: Boolean) {
        if (!EpubCore.available) return
        val r = core.webBarsNext(barsMode, dy, barsHidden, tap, barsPinned())
        if (r == 1) barsShow(true) else if (r == 0) barsShow(false)
    }

    private fun barsLabel(): String = when (barsMode) { 0 -> "Ketuk saja"; 2 -> "Selalu tampil"; 3 -> "Gulir naik saja"; else -> "Ketuk + gulir naik" }

    private fun barsDialog() {
        FBuilder(this) { pal }.setTitle("Bilah atas/bawah")
            .setSingleChoiceItems(arrayOf("Ketuk saja", "Ketuk + gulir naik", "Selalu tampil", "Gulir naik saja"), barsMode) { d, w ->
                barsMode = w
                sp().edit().putInt("bars", w).apply()
                barsRefresh()
                if (w == 2) barsShow(true)
                d.dismiss()
            }.setNegativeButton("Batal", null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (fullView != null) { exitFull(); return }
        if (finder != null) { closeFind(); return }
        if (pageFull) { browseFull(false); return }
        if (urlBar.hasFocus()) { hideKeyboard(); return }
        if (web.visibility == View.VISIBLE) goBack()
        else if (libMode != 0 && picked.isNotEmpty()) { picked.clear(); buildLibrary() }
        else if (libMode != 0) leavePanel()
        else if (tabs.size > 1) closeTab(curTab) else super.onBackPressed()
    }

    override fun onPause() { DownloadService.onEvent = null; saveTabs(); CookieManager.getInstance().flush(); WebLog.flush(this); super.onPause(); GulirLog.save(this) }
    override fun onStop() { CookieManager.getInstance().flush(); WebLog.flush(this); super.onStop() }

    override fun onDestroy() {
        alive = false
        if (!isChangingConfigurations) wipeIncognito()
        DownloadService.onChange = null
        CookieManager.getInstance().flush()
        for (t in tabs) try { (t.web.parent as? ViewGroup)?.removeView(t.web); t.web.destroy() } catch (e: Throwable) { }
        tabs.clear()
        super.onDestroy()
    }

    // ---------- tab ----------
    /** Simpan daftar tab (alamat, judul) dan tab yang aktif, supaya muncul lagi saat browser dibuka kembali. */
    private var skipSave = false
    private fun saveTabs() {
        if (skipSave) return
        if (tabs.isEmpty()) return
        val a = JSONArray()
        for (t in tabs) if (!t.incognito) a.put(JSONObject().put("u", if (t.lib) "" else t.url).put("t", if (t.lib) "" else t.title).put("l", t.lib))
        sp().edit().putString("tabs", a.toString()).putInt("curTab", tabs.take(curTab).count { !it.incognito }).apply()
    }

    /** Pulihkan tab tersimpan. Semuanya dalam keadaan tidur; halaman baru dimuat saat tabnya dibuka. false bila tidak ada. */
    private fun restoreTabs(): Boolean {
        try {
            val a = JSONArray(sp().getString("tabs", "[]") ?: "[]")
            if (a.length() == 0) return false
            val asleep = newWebView().apply { destroy() }   // pengganti sementara untuk semua tab yang masih tidur
            for (i in 0 until minOf(a.length(), maxTabs)) {
                val o = a.getJSONObject(i)
                val t = Tab(asleep)
                t.url = o.optString("u"); t.title = o.optString("t"); t.lib = o.optBoolean("l", true) || t.url.isEmpty()
                t.suspended = true
                tabs.add(t)
            }
            selectTab(sp().getInt("curTab", 0).coerceIn(0, tabs.size - 1))
            return true
        } catch (e: Throwable) { tabs.clear(); return false }
    }

    private val maxTabs = 100
    private val liveMax = 6   // hanya segini tab dengan WebView utuh; tab lain ditidurkan (riwayat dan posisi disimpan) dan dibangunkan saat dibuka

    /** Tidurkan tab: simpan riwayat + posisi, lalu buang WebView-nya (membebaskan memori). */
    private fun suspendTab(t: Tab) {
        if (t.suspended || t.lib) return
        try {
            val b = Bundle()
            t.web.saveState(b)
            t.state = b
            (t.web.parent as? ViewGroup)?.removeView(t.web)
            videos.remove(t.web)
            t.web.destroy()
        } catch (e: Throwable) { }
        t.suspended = true
    }

    /** Bangunkan tab yang tidur: WebView baru, riwayat dipulihkan (atau memuat ulang alamatnya). */
    private fun resumeTab(t: Tab) {
        if (!t.suspended) return
        val wv = newWebView(t.incognito)
        content.addView(wv, 0, FrameLayout.LayoutParams(-1, -1))
        t.web = wv
        t.suspended = false
        val b = t.state
        t.state = null
        if (b == null || wv.restoreState(b) == null) { if (t.url.isNotEmpty()) wv.loadUrl(t.url) }
        wv.visibility = View.GONE
    }

    /** Pastikan tab yang hidup tidak melebihi [liveMax]; yang paling lama tidak dipakai ditidurkan (pilihannya dihitung Rust). */
    private fun enforceLive() {
        if (!EpubCore.available) return
        val used = tabs.joinToString(",") { if (it.suspended || it.lib) "-1" else it.lastUsed.toString() }
        val r = core.tabsToSuspend(used, curTab, liveMax) ?: ""
        if (r.isEmpty()) return
        for (x in r.split(",")) {
            val i = x.toIntOrNull() ?: continue
            if (i in tabs.indices && i != curTab) suspendTab(tabs[i])
        }
    }

    private fun tabOf(v: WebView): Tab? = tabs.firstOrNull { it.web === v }

    /** Buka tab baru (daftar situs bila [url] null, atau langsung memuat [url]). Bila [activate] true pindah ke tab itu; bila false
     *  tab dimuat di latar belakang dan halaman yang sedang dibaca tidak berubah. */
    private val PRIVATE = "incognito"

    private fun incognitoSupported() = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)

    /** Cookie milik tab yang sedang aktif. */
    private fun cookies(): CookieManager =
        if (tabs.getOrNull(curTab)?.incognito == true) androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(PRIVATE).cookieManager
        else CookieManager.getInstance()

    private fun wipeIncognito() {
        if (!incognitoSupported()) return
        try {
            val p = androidx.webkit.ProfileStore.getInstance().getProfile(PRIVATE) ?: return
            p.cookieManager.removeAllCookies(null)
            p.webStorage.deleteAllData()
            p.geolocationPermissions.clearAll()
        } catch (e: Throwable) { }
    }

    private fun toggleIncognito() {
        if (tabs.getOrNull(curTab)?.incognito == true) {
            // keluar: semua tab penyamaran ditutup dan datanya dibuang
            for (x in tabs.filter { it.incognito }) {
                try { if (!x.suspended) x.web.clearCache(true); (x.web.parent as? ViewGroup)?.removeView(x.web); videos.remove(x.web); x.web.destroy() } catch (e: Throwable) { }
                tabs.remove(x)
            }
            wipeIncognito()
            if (tabs.isEmpty()) openTab(null, incognito = false) else selectTab(tabs.size - 1)
            toast("Mode penyamaran ditutup")
        } else {
            if (!incognitoSupported()) { toast("WebView HP ini belum mendukung mode penyamaran; perbarui Android System WebView"); return }
            openTab(null, incognito = true)
            toast("Mode penyamaran: riwayat dan cookie tidak disimpan")
        }
        updateNav()
    }

    private fun openTab(url: String?, activate: Boolean = true, incognito: Boolean = tabs.getOrNull(curTab)?.incognito == true) {
        if (tabs.size >= maxTabs) { toast(Lang.t("Maksimal $maxTabs tab; tutup yang tidak dipakai", "Max $maxTabs tabs; close unused ones")); return }
        val wv = newWebView(incognito)
        content.addView(wv, 0, FrameLayout.LayoutParams(-1, -1))
        val t = Tab(wv, incognito)
        tabs.add(t)
        if (tabs.size == maxTabs) toast(Lang.t("Tab sudah maksimal ($maxTabs)", "Tab limit reached ($maxTabs)"))
        if (!url.isNullOrEmpty()) { t.lib = false; t.url = url; wv.loadUrl(url) }
        if (activate) selectTab(tabs.size - 1)
        else { wv.visibility = View.GONE; enforceLive(); refreshTabs(); toast("Dibuka di tab baru (latar belakang)") }
    }

    private fun selectTab(i: Int) {
        if (i !in tabs.indices) return
        hideKeyboardSafe()
        curTab = i
        val t = tabs[i]
        t.lastUsed = System.currentTimeMillis()
        resumeTab(t)
        enforceLive()
        for (x in tabs) { if (!x.suspended) x.web.visibility = if (x === t && !x.lib) View.VISIBLE else View.GONE }
        libScroll.visibility = if (t.lib) View.VISIBLE else View.GONE
        if (t.lib) { libMode = 0; buildLibrary(); urlBar.setText("") } else urlBar.setText(t.url)
        progress.visibility = View.GONE
        updateNav(); refreshTabs()
    }

    private fun closeTab(i: Int) {
        if (i !in tabs.indices) return
        val t = tabs.removeAt(i)
        if (!t.incognito && EpubCore.available) core.webClosedPush(t.url)   // tab samaran tidak diingat
        try { (t.web.parent as? ViewGroup)?.removeView(t.web); t.web.destroy() } catch (e: Throwable) { }
        if (tabs.isEmpty()) { openTab(null); return }
        selectTab(if (curTab > i) curTab - 1 else minOf(curTab, tabs.size - 1))
    }

    private fun hideKeyboardSafe() { if (::urlBar.isInitialized && urlBar.hasFocus()) hideKeyboard() }

    private fun tabMenu(i: Int) {
        FBuilder(this) { pal }.setTitle(tabLabel(tabs[i]))
            .setItems(arrayOf(Lang.t("Tutup tab ini", "Close this tab"), Lang.t("Tutup tab lainnya", "Close other tabs"))) { _, w ->
                if (w == 0) closeTab(i)
                else {
                    val keep = tabs[i]
                    for (x in tabs.filter { it !== keep }) { try { (x.web.parent as? ViewGroup)?.removeView(x.web); x.web.destroy() } catch (e: Throwable) { }; tabs.remove(x) }
                    selectTab(0)
                }
            }.setNegativeButton("Batal", null).show()
    }

    private fun tabLabel(t: Tab): String = if (t.lib) "Perpustakaan" else t.title.ifBlank { Uri.parse(t.url).host ?: "Memuat…" }

    /** Gambar ulang deretan tab: pil dengan ikon + judul; tab aktif berbingkai warna utama dan punya tombol tutup. */
    private var scrolledTab: Tab? = null

    private fun refreshTabs() {
        newTabBtn?.let { it.isEnabled = tabs.size < maxTabs; it.alpha = if (it.isEnabled) 1f else 0.35f }
        if (!::tabRow.isInitialized) return
        tabRow.removeAllViews()
        for ((i, t) in tabs.withIndex()) {
            val sel = i == curTab
            val icon = ImageView(this).apply {
                val ic = t.icon
                if (t.incognito) AppIcons.set(context, this, "incognito", sch.primary)
                else if (!t.lib && ic != null) { setImageBitmap(ic); scaleType = ImageView.ScaleType.FIT_CENTER }
                else AppIcons.set(context, this, "globe", if (sel) sch.onSurface else sch.onSurfaceVariant)
            }
            val title = TextView(this).apply {
                text = tabLabel(t); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(if (sel) 120 else 104)
                type(this, M3.Type.R.LabelLarge, if (sel) sch.onSurface else sch.onSurfaceVariant)
            }
            val pill = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(if (sel) 4 else 14), 0)
                background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(sch.surfaceContainerHigh); if (sel) setStroke(dp(2), sch.primary) }
                addView(icon, LinearLayout.LayoutParams(dp(21), dp(21)))
                addView(title, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
                if (sel) addView(ImageView(context).apply {
                    AppIcons.set(context, this, "close", sch.onSurfaceVariant); setPadding(dp(5), dp(5), dp(5), dp(5))
                    setOnClickListener { closeTab(i) }
                }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2) })
                setOnClickListener { if (i != curTab) selectTab(i) }
                setOnLongClickListener { tabMenu(i); true }
            }
            tabRow.addView(pill, LinearLayout.LayoutParams(-2, dp(36)).apply { rightMargin = dp(6) })
        }
        // hanya digulir saat tab aktif berganti: membuka atau memuat tab latar belakang tidak boleh menggeser bilah tab
        val cur = tabs.getOrNull(curTab)
        if (cur !== scrolledTab) {
            scrolledTab = cur
            tabRow.post { tabRow.getChildAt(curTab)?.let { v -> tabScroll.smoothScrollTo((v.left - dp(24)).coerceAtLeast(0), 0) } }
        }
    }

    // ---------- unduh ----------
    private val linkJs = """(function(){var r=[],s={};document.querySelectorAll('a[href],link[href]').forEach(function(a){var h=a.href||'';if(!/^https?:/i.test(h)||s[h])return;var t=(a.textContent||a.getAttribute('title')||'').replace(/\s+/g,' ').trim();var ty=(a.getAttribute('type')||'');if(/epub\+zip/i.test(ty)||/\.epub/i.test(h.split('?')[0].split('#')[0])||(/epub/i.test(t)&&/download|unduh|ebooks|files|dl/i.test(h))){s[h]=1;r.push([h,t.substring(0,80)]);}});return JSON.stringify(r);})()"""

    /** "Unduh EPUB": bila halaman punya tautan berkas EPUB (Project Gutenberg, Standard Ebooks, AO3, dll.) berkas itu yang diunduh langsung;
     *  bila tidak, isi halaman diubah menjadi EPUB (cerita Wattpad atau halaman web biasa) oleh pengunduh di layar Unduh Cerita. */
    private fun onDownload() {
        val u = if (web.visibility == View.VISIBLE) web.url else null
        if (u.isNullOrEmpty() || !u.startsWith("http")) { toast("Buka dulu halaman cerita yang ingin diunduh"); return }
        // halaman buku Standard Ebooks (juga "baca online"): unduh berkas EPUB resminya, jangan ubah halaman jadi EPUB
        if (EpubCore.available) {
            val direct = try { core.webSiteEpub(u) } catch (e: Throwable) { null }
            if (!direct.isNullOrEmpty()) { onFileLink(direct, web.settings.userAgentString, null, "application/epub+zip", Uri.parse(direct).lastPathSegment ?: "buku.epub"); return }
        }
        web.evaluateJavascript(linkJs) { raw ->
            var links: List<Pair<String, String>> = emptyList()
            try {
                val str = org.json.JSONTokener(raw ?: "null").nextValue() as? String
                if (str != null && EpubCore.available) {
                    val arr = JSONArray(core.webEpubLinks(str) ?: "[]")
                    links = (0 until arr.length()).map { arr.getJSONObject(it).let { o -> o.getString("url") to o.optString("label") } }
                }
            } catch (e: Throwable) { }
            when {
                links.size == 1 -> downloadEpubFile(links[0].first)
                links.size > 1 -> FBuilder(this) { pal }.setTitle("Pilih berkas EPUB")
                    .setItems(links.map { it.second.ifBlank { Uri.parse(it.first).lastPathSegment ?: "EPUB" } }.toTypedArray()) { _, w -> downloadEpubFile(links[w].first) }
                    .setNegativeButton("Batal", null).show()
                else -> askConvert(u)
            }
        }
    }

    /** Tidak ada tautan EPUB di halaman: beri tahu bahwa hasilnya konversi (CSS, gambar SVG, dan tata letak asli tidak ikut), kecuali situs yang memang punya pengunduh khusus. */
    private fun askConvert(u: String) {
        if (EpubCore.available && core.hasOwnDownloader(u)) { confirmConvert(u); return }
        FBuilder(this) { pal }.setTitle("Tidak ada berkas EPUB")
            .setMessage("Halaman ini tidak punya tautan unduhan EPUB. Isinya bisa diubah jadi EPUB, tapi hasilnya konversi: tata letak, huruf, dan gambar tertentu (mis. SVG) bisa berbeda dari aslinya. Kalau situs ini punya halaman buku atau unduhan, buka itu dulu.")
            .setPositiveButton("Ubah jadi EPUB") { _, _ -> convertPage(u) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun confirmConvert(u: String) = confirm("Unduh sebagai EPUB?",
        (web.title ?: u) + "\n\nHalaman akan diubah jadi EPUB. Ukuran baru diketahui setelah selesai.") { convertPage(u) }

    private fun convertPage(u: String) {
        if (EpubCore.available && !core.webDownloadable(u)) { toast("Buka halaman cerita atau salah satu bab dulu"); return }
        startActivity(Intent(this, ToolsActivity::class.java).putExtra("mode", "wattpad").putExtra("dl", u))
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left)
    }

    /** Unduh berkas EPUB dari tautan; nama file diambil dari judul halaman (tanpa nama situs) bila ada. */
    private fun downloadEpubFile(url: String) {
        val base = pageTitle.trim().ifEmpty { Uri.parse(url).lastPathSegment ?: "buku" }
        val clean = (if (EpubCore.available) core.safeTitle(base, "buku") else null) ?: "buku"
        onFileLink(url, web.settings.userAgentString, null, "application/epub+zip", "$clean.epub")
    }

    /** Berkas selain EPUB (ZIP, APK, PDF, dll.): tampilkan nama dan ukuran, lalu unduh setelah disetujui. */
    private fun downloadAny(url: String, ua: String?, guessed: String) {
        if (!url.startsWith("http")) { toast(Lang.t("Tautan jenis ini belum bisa diunduh", "This kind of link can't be downloaded yet")); return }
        val name = guessed.replace(Regex("[/\\\\:*?\"<>|]"), "_").take(150).ifBlank { "berkas" }
        val headers = headerLines(url, ua, web.url)
        val dns = VideoActivity.proxyPort > 0
        toast(Lang.t("Memeriksa ukuran…", "Checking the size…"))
        Thread {
            val bytes = core.dlSize(url, headers, dns)
            runOnUiThread {
                askDownload(name, sizeText(bytes)) { chosen ->
                    askNotif()
                    save(url, chosen, headers, dns, false, "file")
                }
            }
        }.start()
    }

    /** Tautan langsung ke berkas: .epub diunduh (ke folder Download lewat pengelola unduhan Android). */
    private fun onFileLink(url: String, ua: String?, cd: String?, mime: String?, forcedName: String? = null) {
        val name = forcedName ?: URLUtil.guessFileName(url, cd, mime)
        if (!EpubCore.available) { toast("Modul Rust tidak termuat"); return }
        val fn = core.epubName(name, mime ?: "", forcedName != null)
        if (fn.isNullOrEmpty()) { downloadAny(url, ua, name); return }
        val dup = findDownload(fn)
        if (dup == null) { startDownload(url, ua, fn); return }
        FBuilder(this) { pal }.setTitle("File sudah ada")
            .setMessage(Lang.t("\"$fn\" sudah ada di folder Download. Timpa file itu atau simpan dengan nama baru?", "\"$fn\" already exists in Downloads. Overwrite it or save under a new name?"))
            .setPositiveButton("Timpa") { _, _ ->
                if (removeDownload(dup)) startDownload(url, ua, fn)
                else { toast("Tidak bisa menimpa; disimpan dengan nama baru"); startDownload(url, ua, freeDownloadName(fn)) }
            }
            .setNegativeButton("Nama baru") { _, _ -> startDownload(url, ua, freeDownloadName(fn)) }
            .setNeutralButton("Batal", null)
            .show()
    }

    private class Probe(val url: String, val accept: String, val referer: String?)

    /** Coba beberapa cara meminta berkas (dengan/tanpa Referer, dengan/tanpa ?source=download); yang dianggap berhasil bila isinya diawali "PK" (ZIP/EPUB). */
    private fun probeEpub(url: String, ua: String?, cookie: String?, page: String?): Pair<Probe?, String> {
        val rust = EpubCore()
        val urls = if (EpubCore.available) JSONArray(rust.probeUrls(url) ?: "[]") else JSONArray()
        val tries = ArrayList<Probe>()
        for (u in (0 until urls.length()).map { urls.getString(it) }) {
            tries.add(Probe(u, "application/epub+zip,application/octet-stream;q=0.9,*/*;q=0.5", page))
            tries.add(Probe(u, "*/*", null))
        }
        var why = ""
        var i = 0
        while (i < tries.size) {
            val p = tries[i++]
            try {
                val px = if (VideoActivity.proxyPort > 0) java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", VideoActivity.proxyPort)) else java.net.Proxy.NO_PROXY
                val c = java.net.URL(p.url).openConnection(px) as java.net.HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15000
                c.readTimeout = 20000
                if (!ua.isNullOrEmpty()) c.setRequestProperty("User-Agent", ua)
                c.setRequestProperty("Accept", p.accept)
                if (p.referer != null) c.setRequestProperty("Referer", p.referer)
                if (!cookie.isNullOrEmpty()) c.setRequestProperty("Cookie", cookie)
                val code = c.responseCode
                val ct = c.contentType ?: ""
                val head = ByteArray(65536)
                var n = 0
                try {
                    c.inputStream.use { s -> while (n < head.size) { val r = s.read(head, n, head.size - n); if (r < 0) break; n += r; if (!ct.contains("html")) break } }
                } catch (e: Throwable) { }
                if (ct.contains("html") && tries.size < 8) {
                    // halaman "unduhan dimulai": ambil alamat berkas yang sebenarnya
                    val next = try { EpubCore().metaRefresh(String(head, 0, n, Charsets.UTF_8), c.url.toString()) } catch (e: Throwable) { null }
                    if (!next.isNullOrEmpty() && tries.none { it.url == next }) tries.add(i, Probe(next, "*/*", p.url))
                }
                c.disconnect()
                if (n >= 2 && rust.isZipReply(code, head[0].toInt(), head[1].toInt())) return Pair(p, "")
                why = "HTTP $code, $ct"
            } catch (e: Throwable) { why = e.message ?: e.javaClass.simpleName }
        }
        return Pair(null, why)
    }

    private fun startDownload(url: String, ua: String?, fn: String) {
        val cookie = try { cookies().getCookie(url) } catch (e: Throwable) { null }
        val page = try { web.url } catch (e: Throwable) { null }
        toast("Memeriksa tautan unduhan…")
        Thread {
            val (ok, why) = probeEpub(url, ua, cookie, page)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (ok != null) enqueueDownload(ok.url, ua, fn, ok.accept, ok.referer, cookie)
                else askNoEpub(url, ua, fn, why, cookie)
            }
        }.start()
    }

    /** Server tidak mengirim berkas EPUB (mis. halaman HTML "terima kasih"): beri pilihan, jangan menyimpan berkas rusak diam-diam. */
    private fun askNoEpub(url: String, ua: String?, fn: String, why: String, cookie: String?) {
        FBuilder(this) { pal }.setTitle("Server tidak mengirim EPUB")
            .setMessage(Lang.t("Balasan server: $why. Biasanya ini halaman web, bukan berkas EPUB (mis. halaman \"terima kasih\"). Tetap coba unduh, atau ubah halaman yang sedang dibuka jadi EPUB (hasilnya konversi dan bisa berbeda dari aslinya)?", "Server reply: $why. This is usually a web page, not an EPUB file (e.g. a \"thank you\" page). Try downloading anyway, or convert the open page to EPUB (a conversion that may differ from the original)?"))
            .setPositiveButton("Tetap unduh") { _, _ -> enqueueDownload(url, ua, fn, "*/*", null, cookie) }
            .setNegativeButton("Ubah halaman") { _, _ -> convertPage(web.url ?: url) }
            .setNeutralButton("Batal", null)
            .show()
    }

    private fun enqueueDownload(url: String, ua: String?, fn: String, accept: String, referer: String?, cookie: String?) {
        val headers = headerLines(url, ua, referer, cookie)
        val dns = VideoActivity.proxyPort > 0
        Thread {
            val bytes = if (EpubCore.available) core.dlSize(url, headers, dns) else 0L
            runOnUiThread { askDownload(fn, sizeText(bytes)) { name -> doDownload(url, ua, name, accept, referer, cookie) } }
        }.start()
    }

    private fun doDownload(url: String, ua: String?, fn: String, accept: String, referer: String?, cookie: String?) {
        val h = headerLines(url, ua, referer, cookie) + "Accept: $accept\n"
        save(url, fn, h, VideoActivity.proxyPort > 0, false, "browser")
    }

    /** Berkas [fn] di folder Download: Uri MediaStore (Android 10+) atau File (lebih lama); null bila tidak ada.
     *  Android 10+ hanya memperlihatkan berkas yang diunduh aplikasi ini; berkas milik aplikasi lain tetap aman karena
     *  pengelola unduhan tidak pernah menimpa (memberi nama baru sendiri). */
    private fun findDownload(fn: String): Any? {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try {
                val col = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                contentResolver.query(col, arrayOf(android.provider.MediaStore.Downloads._ID),
                    "${android.provider.MediaStore.Downloads.DISPLAY_NAME}=? AND ${android.provider.MediaStore.Downloads.RELATIVE_PATH}=?",
                    arrayOf(fn, "Download/"), null)?.use { c ->
                    if (c.moveToFirst()) return android.content.ContentUris.withAppendedId(col, c.getLong(0))
                }
            } catch (e: Throwable) { }
            return null
        }
        val f = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), fn)
        return if (f.exists()) f else null
    }

    private fun removeDownload(h: Any): Boolean = try {
        when (h) { is Uri -> contentResolver.delete(h, null, null) > 0; is java.io.File -> h.delete(); else -> false }
    } catch (e: Throwable) { false }

    /** "judul (2).epub", "judul (3).epub", ... sampai ketemu nama yang belum dipakai. */
    private fun freeDownloadName(fn: String): String {
        for (n in 2L until 1000L) { val c = core.numberedName(fn, n) ?: break; if (findDownload(c) == null) return c }
        return core.numberedName(fn, System.currentTimeMillis()) ?: fn
    }

    // ---------- perpustakaan (daftar situs) ----------
    /** Alamat halaman web yang sedang tampil; null di daftar situs/riwayat atau halaman kosong. */
    private fun currentPageUrl(): String? {
        val t = tabs.getOrNull(curTab) ?: return null
        if (t.web.visibility != View.VISIBLE) return null
        return (t.web.url ?: t.url).takeIf { it.startsWith("http") }
    }

    /** Bintang kuning terisi = halaman ini tersimpan; garis tepi = belum. */
    private fun updateStar() {
        if (!::btnSave.isInitialized) return
        val u = currentPageUrl()
        val on = u != null && EpubCore.available && core.bmHas(sitesRaw(), u)
        if (on) {
            // ikon bawaan, supaya pasti kuning walau paket ikon yang dipilih berwarna sendiri
            val gold = if (pal.dark) 0xFFFFD54F.toInt() else 0xFFF2A600.toInt()
            btnSave.setTag(R.id.icon_name, null)
            btnSave.setImageDrawable(AppIcons.PathIcon(AppIcons.IC.getValue("star"), true, 1.5f, gold))
        } else AppIcons.set(this, btnSave, "star", sch.onSurfaceVariant)
        btnSave.contentDescription = if (on) "Hapus bookmark" else "Bookmark halaman ini"
    }

    /** Ketuk bintang: simpan halaman ini ke perpustakaan, atau hapus bila sudah tersimpan. */
    /** Bintang: buka formulir simpan; bila halaman sudah tersimpan, formulirnya berisi data lama (bisa diubah atau dihapus). */
    private fun toggleBookmark() {
        btnSave.animate().rotationBy(360f).setDuration(350).start()
        val u = currentPageUrl()
        if (u == null) { toast("Buka halaman dulu, lalu simpan ke perpustakaan"); return }
        if (!EpubCore.available) { toast("Modul Rust tidak termuat; bookmark tidak bisa diubah"); return }
        var name = pageTitle
        var url: String = u
        var folder = ""
        var old = ""
        val items = JSONObject(core.bmTree(sitesRaw()) ?: "{\"items\":[]}").getJSONArray("items")
        val here = u.substringBefore('#').trimEnd('/')
        for (i in 0 until items.length()) {
            val x = items.getJSONArray(i)
            if (x.getString(1).substringBefore('#').trimEnd('/') == here) { name = x.getString(0); url = x.getString(1); folder = x.getString(2); old = url }
        }
        bookmarks().edit(old, name, url, web.favicon, folder)
    }

    // ---------- menu browser: riwayat, riwayat unduhan, pemblokir iklan ----------
    /** Isi area daftar situs: 0 = daftar situs, 1 = riwayat, 2 = riwayat unduhan. */
    private var libMode = 0
    private var panelQuery = ""
    private var panelLimit = 60

    private fun buildLibrary() {
        // di panel riwayat/unduhan jarak atas ada di kepala yang menempel, supaya judul tidak bergeser saat digulir
        val side = if (libMode == 0) dp(16) else 0; libBox.setPadding(side, side, side, dp(48))
        buildLibraryBody()
    }
    private fun buildLibraryBody() = when (libMode) { 1 -> buildPanel("Riwayat", "Cari riwayat", false); 2 -> buildPanel("Unduhan", "Cari unduhan", true); else -> buildHome() }

    /** Sembunyikan sisa kotak iklan dengan CSS dari filter ## (dijalankan sekali per dokumen). */
    private fun injectAdCss(view: WebView, url: String) {
        if (!AdBlock.enabled || !AdBlock.ready) return
        val host = Uri.parse(url).host ?: return
        val css = AdBlock.css(host)
        if (css.isEmpty()) return
        view.evaluateJavascript("(function(){if(window.__fvAd)return;window.__fvAd=1;var s=document.createElement('style');s.textContent=" +
            JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(s);})()", null)
    }

    private fun item(icon: String, label: String, on: Boolean = false, run: () -> Unit) = BrowserSheet.Item(icon, label, on, run = run)

    private fun sheet(top: List<BrowserSheet.Item>, main: List<BrowserSheet.Item>, bottom: List<BrowserSheet.Item> = emptyList()) =
        BrowserSheet.show(this, sch, top, main, bottom)

    /** Tombol dua keadaan: ikon dan tulisan menunjukkan aksi berikutnya, dan berputar ke pasangannya saat diketuk. [key] tetap, dipakai untuk urutan menu. */
    private fun switchItem(key: String, on: Boolean, off: Pair<String, String>, back: Pair<String, String>, run: () -> Unit): BrowserSheet.Item {
        val now = if (on) back else off
        val then = if (on) off else back
        return BrowserSheet.Item(key, now.second, art = now.first, next = BrowserSheet.Item(key, then.second, art = then.first), run = run)
    }

    private fun showMenu() {
        if (!EpubCore.available) { toast("Modul Rust tidak termuat; riwayat dan pemblokir iklan tidak tersedia"); return }
        val onWeb = web.visibility == View.VISIBLE
        val top = listOf(
            item("refresh", "Muat ulang") { if (onWeb) web.reload() },
            BrowserSheet.Item("shield", "${AdBlock.total}", AdBlock.enabled, art = if (AdBlock.enabled) "shield" else "shield_off",
                next = BrowserSheet.Item("shield", "${AdBlock.total}", !AdBlock.enabled, art = if (AdBlock.enabled) "shield_off" else "shield")) {
                AdBlock.setEnabled(this, !AdBlock.enabled)
                toast(if (AdBlock.enabled) "Pemblokir iklan aktif" else "Pemblokir iklan mati")
                if (onWeb) web.reload()
            },
            switchItem("rotate", resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE,
                "phone_land" to "Layar mendatar", "phone" to "Layar tegak") { rotateScreen() },
            BrowserSheet.Item("gear", "Pengaturan", page = { settingsItems() }))
        val page = arrayListOf(
            item("history", "Riwayat") { showPanel(1) },
            item("download", "Unduhan") { showPanel(2) },
            item("plus", "Tab baru") { openTab(null); updateNav() },
            item("restore_tab", "Buka tab tertutup") {
                val url = (if (EpubCore.available) core.webClosedPop() else null).orEmpty()
                if (url.isEmpty()) toast("Belum ada tab yang ditutup") else openTab(url)
            })
        page.add(switchItem("monitor", sp().getBoolean("desktop", false), "monitor" to "Tampilan desktop", "phone" to "Tampilan seluler") { toggleDesktop() })
        if (onWeb) {
            page.add(item("search", "Temukan di halaman") { findBar() })
            page.add(item("img_view", "Lihat gambar saja") { imagesOnly() })
            page.add(item("img_save", "Simpan semua gambar") { saveAllImages() })
            page.add(item("save", "Simpan halaman") { savePage() })
            page.add(item("code", "Sumber halaman") { pageSource() })
        }
        page.add(switchItem("bolt", sp().getBoolean("preload", false), "bolt" to "Pramuat halaman", "bolt_off" to "Matikan pramuat") {
            val on = !sp().getBoolean("preload", false)
            sp().edit().putBoolean("preload", on).apply()
            toast(if (on) "Pramuat aktif" else "Pramuat mati")
            if (onWeb) web.reload()
        })
        val hidden = tabs.getOrNull(curTab)?.incognito == true
        val bottom = arrayListOf(switchItem("incognito", hidden, "incognito" to "Mode penyamaran", "incognito_off" to "Mode normal") { toggleIncognito() })
        if (onWeb) {
            bottom.add(item("expand", "Layar penuh") { browseFull(true) })
            bottom.add(item("play", "Video") { pickVideo() })
        }
        bottom.add(item("close", "Tutup menu") { })
        val menuOrder = listOf("history", "download", "restore_tab", "search", "plus", "monitor", "img_view", "img_save", "save", "code", "bolt")
        page.sortBy { menuOrder.indexOf(it.icon) }
        menuItems = page.map { it.icon to it.label }
        val hiddenIcons = (getSharedPreferences("sheet", 0).getString("main", "") ?: "").split(',').filter { it.endsWith(":0") }.map { it.substringBeforeLast(':') }
        sheet(top, page.filter { it.icon !in hiddenIcons }, bottom)
    }

    /** Simpan bookmark sekaligus tanggal entri yang baru (catatannya diolah di Rust). */
    private fun saveSites(data: String) {
        val edit = sp().edit()
        if (EpubCore.available) core.bmDates(sitesRaw(), data, sp().getString("sitedates", "") ?: "", System.currentTimeMillis().toString())?.let { edit.putString("sitedates", it) }
        edit.putString("sites", data).apply()
    }

    private fun bookmarks() = Bookmarks(this, sch, { sitesRaw() },
        { saveSites(it); updateStar(); if (libScroll.visibility == View.VISIBLE && libMode == 0) buildLibrary() },
        openMany = { openTabs(it) },
        dates = { sp().getString("sitedates", "") ?: "" },
        open = { url -> if (web.visibility != View.VISIBLE) showWeb(); urlBar.setText(url); web.loadUrl(url) })

    /** Buka banyak halaman sekaligus. Tabnya dibuat tidur (baru dimuat saat dibuka) supaya tidak berat; tab pertama langsung tampil. */
    private fun openTabs(pages: List<Pair<String, String>>) {
        val add = pages.take((maxTabs - tabs.size).coerceAtLeast(0))
        if (add.isNotEmpty()) {
            val incognito = tabs.getOrNull(curTab)?.incognito == true
            val asleep = newWebView(incognito).apply { destroy() }
            val first = tabs.size
            for ((name, url) in add) tabs.add(Tab(asleep, incognito).apply { this.url = url; title = name; lib = false; suspended = true })
            selectTab(first)
        }
        if (add.size < pages.size) toast(Lang.t("${add.size} dibuka; maksimal $maxTabs tab", "${add.size} opened; max $maxTabs tabs"))
    }

    private fun showBookmarks() {
        if (!EpubCore.available) { toast("Modul Rust tidak termuat; bookmark tidak bisa diubah"); return }
        bookmarks().list()
    }

    private var newTabBtn: View? = null
    private var pendingSave: ((String) -> Unit)? = null
    private val pickDir = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            pendingSave?.invoke(uri.toString())
        }
        pendingSave = null
    }

    /** Tanya tempat simpan (dan jadwal) setiap kali, khusus unduhan browser. */
    private fun chooseDir(at: Long, go: (String, Long) -> Unit) {
        val opts = arrayListOf("Folder Download", "Pilih folder lain…")
        if (at == 0L) opts.add("Jadwalkan…")
        FBuilder(this) { pal }.setTitle("Simpan di mana?")
            .setItems(opts.toTypedArray()) { _, w ->
                when (w) {
                    0 -> go("", at)
                    1 -> { pendingSave = { tree -> go(tree, at) }; pickDir.launch(null) }
                    else -> android.app.TimePickerDialog(this, { _, h, m ->
                        val cal = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m); set(java.util.Calendar.SECOND, 0) }
                        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(java.util.Calendar.DATE, 1)
                        chooseDir(cal.timeInMillis, go)
                    }, 1, 0, true).show()
                }
            }.setNegativeButton("Batal", null).show()
    }

    private fun save(url: String, name: String, headers: String, dns: Boolean, hls: Boolean, src: String) {
        chooseDir(0L) { tree, at ->
            askNotif()
            if (at == 0L) DownloadService.start(this, url, name, headers, dns, hls, src, tree)
            else { Schedule.add(this, at, url, name, headers, dns, hls, src, tree); toast("Unduhan dijadwalkan") }
        }
    }

    // ---------- gambar ----------
    private fun withImages(run: (List<String>) -> Unit) {
        web.evaluateJavascript("(function(){var s=[];document.querySelectorAll('img').forEach(function(i){var u=i.getAttribute('data-src')||i.currentSrc||i.src;if(!u)return;u=new URL(u,location.href).href;if(/^https?:/.test(u)&&s.indexOf(u)<0)s.push(u)});return JSON.stringify(s)})()") { r ->
            val a = try { org.json.JSONArray(org.json.JSONTokener(r).nextValue() as String) } catch (e: Throwable) { org.json.JSONArray() }
            if (a.length() == 0) toast("Tidak ada gambar") else run((0 until a.length()).map { a.getString(it) })
        }
    }

    private fun imagesOnly() = withImages { list ->
        web.evaluateJavascript("(function(l){document.body.innerHTML='';l.forEach(function(u){var i=document.createElement('img');i.src=u;i.style.cssText='display:block;max-width:100%;margin:0 auto 8px';document.body.appendChild(i)})})(${org.json.JSONArray(list)})", null)
        toast("Muat ulang untuk kembali")
    }

    private fun saveAllImages() = withImages { list ->
        val page = web.url
        val ua = web.settings.userAgentString
        chooseDir(0L) { tree, at ->
            askNotif()
            list.forEachIndexed { i, u ->
                val name = core.imageName(u, i + 1) ?: return@forEachIndexed
                val h = headerLines(u, ua, page)
                if (at == 0L) DownloadService.start(this, u, name, h, VideoActivity.proxyPort > 0, false, "file", tree)
                else Schedule.add(this, at, u, name, h, VideoActivity.proxyPort > 0, false, "file", tree)
            }
            toast("${list.size} gambar masuk antrean")
        }
    }

    // ---------- gestur ----------
    private val actions = arrayOf("Tidak ada", "Kembali", "Maju", "Tab berikutnya", "Tab sebelumnya", "Tab baru", "Tutup tab", "Muat ulang", "Beranda")
    private val gestures = listOf(Triple("g_left", "Geser navbar ke kiri", 3), Triple("g_right", "Geser navbar ke kanan", 4),
        Triple("g_up", "Geser navbar ke atas", 0), Triple("g_left2", "Dua jari ke kiri", 2), Triple("g_right2", "Dua jari ke kanan", 1),
        Triple("g_left1", "Satu jari ke kiri di halaman", 4), Triple("g_right1", "Satu jari ke kanan di halaman", 3))
    private var downX = 0f
    private var downY = 0f
    private var downX1 = 0f
    private var span = 0f
    private var fingers = 1
    private var onBar = false
    private var swiped = false
    private var swipeBlocked = true   // halaman/elemen di bawah jari memakai usapan samping sendiri
    private var swipeSeq = 0
    private var canLeft = false
    private var canRight = false

    private fun gesture(i: Int) {
        when (sp().getInt(gestures[i].first, gestures[i].third)) {
            1 -> goBack()
            2 -> if (web.canGoForward()) slideHistory(true)
            3 -> if (tabs.size > 1) selectTab((curTab + 1) % tabs.size)
            4 -> if (tabs.size > 1) selectTab((curTab + tabs.size - 1) % tabs.size)
            5 -> openTab(null)
            6 -> closeTab(curTab)
            7 -> web.reload()
            8 -> showLibrary()
        }
    }

    private fun spread(e: android.view.MotionEvent) = Math.hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble()).toFloat()

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; fingers = 1; swiped = false
                val r = android.graphics.Rect()
                onBar = ::bottomBox.isInitialized && bottomBox.getGlobalVisibleRect(r) && r.contains(e.rawX.toInt(), e.rawY.toInt()) && !urlBar.hasFocus()
                probeSwipe(e)
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> { fingers = e.pointerCount; if (fingers == 2) { span = spread(e); downX = e.getX(0); downY = e.getY(0); downX1 = e.getX(1) } }
            android.view.MotionEvent.ACTION_MOVE -> if (!swiped) {
                val dx = e.getX(0) - downX
                val dy = e.getY(0) - downY
                val far = dp(90)
                // dua jari dengan jarak tetap = geser; jarak berubah = cubit zoom
                val two = fingers == 2 && e.pointerCount == 2 && Math.abs(spread(e) - span) < dp(40) &&
                    (e.getX(1) - downX1) * dx > 0 && Math.abs(e.getX(1) - downX1) > far / 2
                val which = if (Math.abs(dx) > far && Math.abs(dx) > 2 * Math.abs(dy)) {
                    if (two) (if (dx < 0) 3 else 4) else if (onBar && fingers == 1) (if (dx < 0) 0 else 1) else -1
                } else if (onBar && fingers == 1 && dy < -far && Math.abs(dy) > 2 * Math.abs(dx)) 2 else -1
                if (which >= 0 && sp().getInt(gestures[which].first, gestures[which].third) != 0) {
                    swiped = true
                    val cancel = android.view.MotionEvent.obtain(e).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel); cancel.recycle()
                    gesture(which)
                }
            }
        }
        // satu jari di halaman: diputuskan saat jari diangkat, jadi masih bisa dibatalkan dengan menggeser balik
        if (e.actionMasked == android.view.MotionEvent.ACTION_UP && !swiped && !onBar && fingers == 1 && !swipeBlocked && EpubCore.available) {
            val dir = core.webPageSwipe(e.x - downX, e.y - downY, (e.eventTime - e.downTime).toInt(), window.decorView.width.toFloat(), downX, dp(4).toFloat())
            val which = if (dir < 0) 5 else 6
            if (dir != 0 && !(if (dir < 0) canRight else canLeft) && sp().getInt(gestures[which].first, gestures[which].third) != 0) {
                val cancel = android.view.MotionEvent.obtain(e).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel); cancel.recycle()
                gesture(which)
                return true
            }
        }
        return if (swiped) true else super.dispatchTouchEvent(e)
    }

    /** Saat jari menyentuh: catat apakah halaman (atau elemen di titik itu) masih bisa digeser ke samping. */
    private fun probeSwipe(e: android.view.MotionEvent) {
        swipeBlocked = true
        val seq = ++swipeSeq
        if (tabs.isEmpty() || web.visibility != View.VISIBLE || !EpubCore.available) return
        val w = tabs.getOrNull(curTab)?.web ?: return
        val at = IntArray(2).also { w.getLocationOnScreen(it) }
        val x = e.rawX - at[0]
        val y = e.rawY - at[1]
        @Suppress("DEPRECATION") val scale = w.scale
        if (x < 0 || y < 0 || x > w.width || y > w.height || scale <= 0f) return
        canLeft = w.canScrollHorizontally(-1); canRight = w.canScrollHorizontally(1)
        if (!w.settings.javaScriptEnabled) { swipeBlocked = false; return }
        core.webSwipeBlockJs(x / scale, y / scale)?.let { js -> w.evaluateJavascript(js) { r -> if (seq == swipeSeq) swipeBlocked = r != "false" } }
    }

    private fun gestureDialog() {
        val rows = gestures.map { "${it.second}: ${actions[sp().getInt(it.first, it.third).coerceIn(0, actions.size - 1)]}" }
        FBuilder(this) { pal }.setTitle("Gestur").setItems(rows.toTypedArray()) { _, i ->
            FBuilder(this) { pal }.setTitle(gestures[i].second)
                .setItems(actions) { _, a -> sp().edit().putInt(gestures[i].first, a).apply(); gestureDialog() }.show()
        }.setNegativeButton("Tutup", null).show()
    }

    // ---------- tata letak ----------
    private val barDefault = "home:1,reload:1,close:2,back:2,url:2,fwd:2,marks:2,star:2,read:2,dl:2,more:2"
    private var menuItems = listOf<Pair<String, String>>()
    private fun barSpec() = core.arrange(sp().getString("layout", "") ?: "", barDefault) ?: barDefault

    private fun relaunch() { intent.removeExtra("url"); intent.data = null; recreate() }

    private fun layoutDialog() {
        FBuilder(this) { pal }.setTitle("Tata letak").setItems(arrayOf("Tombol navbar", "Bilah tab", "Isi menu")) { _, w ->
            when (w) {
                0 -> orderDialog(this, { pal }, sch, "Tombol navbar", barSpec(), mapOf(
                    "home" to ("home" to "Beranda"), "star" to ("star" to "Bookmark halaman"), "reload" to ("refresh" to "Muat ulang"),
                    "close" to ("close" to "Tutup"), "back" to ("chev_l" to "Kembali"), "url" to ("search" to "Kolom alamat"),
                    "fwd" to ("chev_r" to "Maju"), "marks" to ("bookmark" to "Daftar bookmark"), "read" to ("reader" to "Mode baca"),
                    "dl" to ("book" to "Unduh EPUB"), "more" to ("more" to "Menu")), listOf("Sembunyi", "Atas", "Bawah")) {
                    sp().edit().putString("layout", it).apply(); relaunch()
                }
                1 -> FBuilder(this) { pal }.setTitle("Bilah tab").setItems(arrayOf("Bawah", "Atas", "Sembunyikan")) { _, p -> sp().edit().putInt("tabpos", p).apply(); relaunch() }.show()
                else -> {
                    val store = getSharedPreferences("sheet", 0)
                    val def = menuItems.joinToString(",") { "${it.first}:1" }
                    orderDialog(this, { pal }, sch, "Isi menu", core.arrange(store.getString("main", "") ?: "", def) ?: def,
                        menuItems.associate { it.first to (it.first to it.second) }, listOf("Sembunyi", "Tampil")) { store.edit().putString("main", it).apply() }
                }
            }
        }.show()
    }

    private fun parallelDialog() {
        FBuilder(this) { pal }.setTitle("Unduhan serentak").setItems((1..6).map { "$it" }.toTypedArray()) { _, i ->
            sp().edit().putInt("parallel", i + 1).apply()
        }.show()
    }

    private fun defaultBrowser() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)) {
                startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER), 72); return
            }
        }
        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    private fun settingsItems(): List<BrowserSheet.Item> {
        val onWeb = web.visibility == View.VISIBLE
        val host = if (onWeb) (Uri.parse(tabs[curTab].url).host ?: "") else ""
        val general = listOf(
            item("menu", "Bilah") { barsDialog() },
            item("globe", "DNS") { dnsDialog() },
            item("gesture", "Gestur") { gestureDialog() },
            item("layout", "Tata letak") { layoutDialog() },
            item("queue", "Unduhan serentak") { parallelDialog() },
            item("default_web", "Browser default") { defaultBrowser() },
            item("lock", "Kunci aplikasi", Lock.enabled(this)) { startActivity(Intent(this, LockActivity::class.java).putExtra("setup", true)) })
        val ads = ArrayList<BrowserSheet.Item>()
        if (host.isNotEmpty() && AdBlock.enabled) {
            val off = AdBlock.siteOff(host)
            ads.add(switchItem("ads_allow", off, "ads_allow" to "Izinkan iklan", "shield" to "Blokir lagi") { AdBlock.setSiteOff(this, host, !off); web.reload() })
        }
        ads.add(item("filter_sync", "Perbarui filter") { updateAdList() })
        ads.add(item("edit", "Aturan filter") { customRulesDialog() })
        val data = listOf(
            item("trash", "Hapus cache") { confirm("Hapus cache?", "Berkas sementara semua situs dibuang.") { web.clearCache(true); toast("Cache dihapus") } },
            item("cookie", "Hapus cookie") { confirm("Hapus cookie?", "Kamu akan keluar dari semua akun di browser ini.") {
                CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush(); toast("Cookie dihapus") } },
            item("backup", "Ekspor cadangan") { exportDialog() },
            item("file", "Impor cadangan") { importBackup.launch(arrayOf("*/*")) })
        return general + ads + data
    }

    private fun confirm(title: String, message: String, run: () -> Unit) {
        FBuilder(this) { pal }.setTitle(title).setMessage(message).setPositiveButton("Ya") { _, _ -> run() }.setNegativeButton("Batal", null).show()
    }

    private fun rotateScreen() {
        requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    /** Layar penuh saat menjelajah; tombol kembali mengeluarkan. */
    private var pageFull = false
    private fun browseFull(on: Boolean) {
        pageFull = on; immersive(on)
        if (on) toast("Tekan kembali untuk keluar dari layar penuh")
    }

    // ---------- tampilan desktop dan ukuran teks ----------
    private fun applyView(w: WebView) {
        val desktop = sp().getBoolean("desktop", false)
        val mobile = android.webkit.WebSettings.getDefaultUserAgent(this)
        w.settings.userAgentString = if (!desktop) mobile else
            mobile.replaceFirst(Regex("\\([^)]*\\)"), "(X11; Linux x86_64)").replace("Version/4.0 ", "").replace("Mobile ", "")
        w.settings.loadWithOverviewMode = desktop
        w.settings.textZoom = webZoom()
    }

    private fun toggleDesktop() {
        sp().edit().putBoolean("desktop", !sp().getBoolean("desktop", false)).apply()
        tabs.forEach { applyView(it.web) }
        if (web.visibility == View.VISIBLE) web.reload()
    }

    // ---------- temukan di halaman ----------
    private var finder: View? = null
    private fun closeFind() {
        val v = finder ?: return
        rootBox.removeView(v); finder = null
        web.setFindListener(null); web.clearMatches(); hideKeyboard()
    }

    private fun findBar() {
        closeFind()
        val wv = web
        val count = TextView(this).apply { textSize = M3.web(14f); setTextColor(sch.onSurfaceVariant); setPadding(dp(8), 0, dp(8), 0) }
        val input = EditText(this).apply { hint = "Cari di halaman"; setSingleLine(); textSize = M3.web(15f); setTextColor(sch.onSurface) }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { wv.findAllAsync(s?.toString() ?: "") }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        wv.setFindListener { active, total, _ -> count.text = if (total > 0) "${active + 1}/$total" else "0" }
        fun button(icon: String, run: () -> Unit) = ImageView(this).apply {
            AppIcons.set(context, this, icon, sch.onSurface); setPadding(dp(7), dp(7), dp(7), dp(7)); setOnClickListener { run() }
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(sch.surfaceContainer); elevation = dp(8).toFloat(); setPadding(dp(12), dp(4), dp(4), dp(4))
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            addView(count)
            addView(button("chev_u") { wv.findNext(false) }, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(button("chev_d") { wv.findNext(true) }, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(button("close") { closeFind() }, LinearLayout.LayoutParams(dp(42), dp(42)))
        }
        finder = bar
        rootBox.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        input.requestFocus()
        input.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input, 0) }, 150)
    }

    // ---------- simpan halaman dan sumber halaman ----------
    private fun pageName(ext: String): String = ((core.safeTitle(web.title ?: "halaman", "halaman") ?: "halaman").take(100)) + ".$ext"

    /** Taruh [data] ke folder Download (Android 10+) atau folder aplikasi, lalu catat di riwayat unduhan. */
    private fun keep(name: String, mime: String, data: ByteArray) {
        try {
            val uri = if (android.os.Build.VERSION.SDK_INT >= 29) {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name); put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                }
                val u = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException("gagal membuat berkas")
                contentResolver.openOutputStream(u)!!.use { it.write(data) }
                u
            } else {
                val f = java.io.File(getExternalFilesDir(null) ?: filesDir, name); f.writeBytes(data); Uri.fromFile(f)
            }
            WebLog.download(this, "pg:${System.currentTimeMillis()}", name, web.url ?: "", "selesai", uri.toString(), "page")
            toast(if (android.os.Build.VERSION.SDK_INT >= 29) "Disimpan di Download: $name" else "Disimpan di folder aplikasi: $name")
        } catch (e: Throwable) { toast("Gagal menyimpan: ${e.message}") }
    }

    private fun savePage() {
        val tmp = java.io.File(cacheDir, "halaman.mht")
        val name = pageName("mht")
        web.saveWebArchive(tmp.absolutePath, false) { path ->
            if (path == null) toast("Halaman tidak bisa disimpan") else {
                val data = tmp.readBytes(); tmp.delete()
                askDownload(name, sizeText(data.size.toLong())) { keep(it, "multipart/related", data) }
            }
        }
    }

    private fun pageSource() {
        val page = web.url ?: return
        val ua = web.settings.userAgentString
        web.evaluateJavascript("document.documentElement.outerHTML") { res ->
            // sumber asli diambil dari server; isi yang sedang tampil hanya cadangan bila gagal
            val shown = try { org.json.JSONTokener(res).nextValue() as? String ?: "" } catch (e: Throwable) { "" }
            val dns = VideoActivity.proxyPort > 0
            SourceViewer(this, sch.surfaceContainer, sch.onSurface, sch.primary, sch.dark,
                { u -> if (EpubCore.available) core.dlText(u, headerLines(u, ua, page), dns) ?: "" else "" },
                { u -> openTab(u) },
                { u, text ->
                    val data = text.toByteArray()
                    val last = Uri.parse(u).lastPathSegment ?: ""
                    val name = if (u != page && last.contains('.')) last else pageName("html")
                    askDownload(name, sizeText(data.size.toLong())) { keep(it, "text/plain", data) }
                }).show(page, shown)
        }
    }

    // ---------- cadangan ----------
    private val exportBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) try {
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(BrowserBackup.export(this).toByteArray()) }
            toast("Cadangan disimpan")
        } catch (e: Throwable) { toast("Ekspor gagal: ${e.message}") }
    }
    private fun importBookmarks(html: String) {
        val r = if (EpubCore.available) core.bmImport(sitesRaw(), html) else null
        val o = r?.let { JSONObject(it) } ?: run { toast(Lang.t("Impor gagal", "Import failed")); return }
        val found = o.getInt("found")
        val added = o.getInt("added")
        if (found == 0) { toast(Lang.t("Tidak ada bookmark di berkas ini", "No bookmarks in this file")); return }
        saveSites(o.getString("data"))
        if (web.visibility != View.VISIBLE && libMode == 0) buildLibrary()
        updateStar()
        toast(Lang.t("$added bookmark ditambahkan, ${found - added} sudah ada", "$added bookmarks added, ${found - added} already there"))
    }

    private fun exportDialog() {
        val labels = arrayOf("JSON", "HTML")
        FBuilder(this) { pal }.setTitle("Ekspor cadangan").setItems(labels) { _, i ->
            if (i == 0) exportBackup.launch("versailles-browser.json") else exportHtmlFile.launch("versailles-browser.html")
        }.setNegativeButton("Batal", null).show()
    }

    private val exportHtmlFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if (uri != null) try {
            val html = BrowserBackup.exportHtml(this, core.bmExport(sitesRaw()) ?: throw java.io.IOException("bmExport"))
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(html.toByteArray()) }
            toast("Cadangan disimpan")
        } catch (e: Throwable) { toast(Lang.t("Ekspor gagal: ", "Export failed: ") + e.message) }
    }

    private val importBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = try { contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }
        catch (e: Throwable) { toast(Lang.t("Impor gagal: ", "Import failed: ") + e.message); return@registerForActivityResult }
        // bookmark HTML (Soul, Chrome, Firefox) hanya menambah; cadangan JSON mengganti semuanya
        val full = BrowserBackup.embedded(text)
        if (full == null && text.trimStart().startsWith("<")) importBookmarks(text)
        else confirm("Impor cadangan?", "Situs, tab, riwayat, dan pengaturan browser sekarang akan diganti.") {
            try {
                BrowserBackup.import(this, full ?: text)
                // tutup penuh tanpa menyimpan tab lama, supaya tab dari cadangan yang dipakai saat dibuka lagi
                skipSave = true; toast("Cadangan diimpor; buka lagi browser"); finish()
            } catch (e: Throwable) { toast(Lang.t("Impor gagal: ", "Import failed: ") + e.message) }
        }
    }

    // ---------- DNS pilihan (proxy lokal + DoH di Rust: dns.rs) ----------
    private val dnsChoices = listOf(
        "Bawaan HP" to "",
        "Cloudflare (1.1.1.1)" to "https://1.1.1.1/dns-query",
        "Google (8.8.8.8)" to "https://8.8.8.8/dns-query",
        "AdGuard (blokir iklan)" to "https://94.140.14.14/dns-query")

    private fun dnsUrl(): String = (sp().getString("dns", "") ?: "").let { if (it.startsWith("https://9.9.9.9")) "https://1.1.1.1/dns-query" else it }   // Quad9 butuh HTTP/2
    private fun dnsName(): String = dnsChoices.firstOrNull { it.second == dnsUrl() }?.first ?: "Kustom"

    private fun applyDns() {
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE)) {
            if (dnsUrl().isNotEmpty()) toast(Lang.t("WebView HP ini belum mendukung DNS pilihan; perbarui Android System WebView", "This WebView doesn't support custom DNS; update Android System WebView"))
            return
        }
        val pc = androidx.webkit.ProxyController.getInstance()
        val url = dnsUrl()
        val port = if (url.isNotEmpty() && EpubCore.available) core.dnsStart(url) else 0
        VideoActivity.proxyPort = port
        val run = java.util.concurrent.Executor { it.run() }
        if (port > 0) pc.setProxyOverride(androidx.webkit.ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build(), run, Runnable { })
        else pc.clearProxyOverride(run, Runnable { })
    }

    private fun setDns(url: String) {
        sp().edit().putString("dns", url).apply()
        applyDns()
        if (url.isNotEmpty() && EpubCore.available) Thread {
            val err = core.dnsTest() ?: "gagal"
            runOnUiThread { toast(if (err.isEmpty()) "DNS aktif dan berfungsi" else "DNS gagal: " + err.take(90)) }
        }.start()
        if (web.visibility == View.VISIBLE) web.postDelayed({ web.reload() }, 300)
    }

    private fun dnsDialog() {
        val labels = dnsChoices.map { (if (it.second == dnsUrl()) "✓ " else "") + it.first } + "Kustom (alamat DoH)…"
        FBuilder(this) { pal }.setTitle("DNS browser").setItems(labels.toTypedArray()) { _, w ->
            if (w < dnsChoices.size) setDns(dnsChoices[w].second) else {
                val input = EditText(this).apply { setText(dnsUrl()); hint = "https://…/dns-query"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
                FBuilder(this) { pal }.setTitle("Alamat DoH").setView(input)
                    .setPositiveButton("Simpan") { _, _ ->
                        val u = input.text.toString().trim()
                        if (u.startsWith("https://")) setDns(u) else toast(Lang.t("Alamat harus diawali https://", "The address must start with https://"))
                    }.setNegativeButton("Batal", null).show()
            }
        }.setNegativeButton("Batal", null).show()
    }

    // ---------- video ----------
    private val videos = java.util.concurrent.ConcurrentHashMap<WebView, java.util.concurrent.CopyOnWriteArrayList<String>>()
    private lateinit var rootBox: FrameLayout
    private val reqHeaders = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
    private class Cand(val url: String, val secs: Long, val bytes: Long, val ad: Boolean, val playing: Boolean) {
        val label get() = when {
            secs > 0 -> "%d:%02d".format(secs / 60, secs % 60)
            bytes > 0 -> "%.1f MB".format(bytes / 1048576.0)
            else -> "lama tidak diketahui"
        }
    }
    private var fullView: View? = null
    private var fullDone: WebChromeClient.CustomViewCallback? = null
    private val videoBtn: ImageView by lazy {
        ImageView(this).apply {
            visibility = View.GONE; minimumWidth = dp(56); minimumHeight = dp(56)
            scaleType = ImageView.ScaleType.CENTER_INSIDE; contentDescription = "Unduh video"
            AppIcons.set(context, this, "download", sch.onPrimary)
            background = GradientDrawable().apply { setColor(sch.primary); cornerRadius = dp(28).toFloat() }
            setPadding(dp(13), dp(13), dp(13), dp(13)); elevation = dp(6).toFloat()
            translationX = sp().getFloat("fx", 0f); translationY = sp().getFloat("fy", 0f)
            setOnClickListener { pickVideo() }
            val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
            var sx = 0f; var sy = 0f; var ox = 0f; var oy = 0f; var moved = false
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { sx = ev.rawX; sy = ev.rawY; ox = v.translationX; oy = v.translationY; moved = false }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (abs(ev.rawX - sx) > slop || abs(ev.rawY - sy) > slop) moved = true
                        val p = v.parent as View
                        if (moved) {
                            v.translationX = (ox + ev.rawX - sx).coerceIn(-v.left.toFloat(), (p.width - v.right).toFloat())
                            v.translationY = (oy + ev.rawY - sy).coerceIn(-v.top.toFloat(), (p.height - v.bottom).toFloat())
                        }
                    }
                    android.view.MotionEvent.ACTION_UP -> if (moved) sp().edit().putFloat("fx", v.translationX).putFloat("fy", v.translationY).apply() else v.performClick()
                }
                true
            }
        }
    }

    /** Dipanggil dari thread jaringan WebView. */
    private fun sniff(view: WebView, url: String, req: Map<String, String>) {
        if (!EpubCore.available || core.mediaKind(url).isNullOrEmpty()) return
        // simpan header asli permintaan (Referer milik pemutar di iframe berbeda dari halaman utama)
        reqHeaders[url] = req.filterKeys { k -> listOf("Referer", "Origin", "User-Agent").any { it.equals(k, true) } }
        val list = videos.getOrPut(view) { java.util.concurrent.CopyOnWriteArrayList<String>() }
        if (list.size < 30 && list.addIfAbsent(url)) runOnUiThread { refreshVideoBtn() }
    }

    private fun refreshVideoBtn() {
        if (tabs.isEmpty() || !::libScroll.isInitialized) return
        val n = if (web.visibility == View.VISIBLE) videos[web]?.size ?: 0 else 0
        videoBtn.visibility = if (n > 0) View.VISIBLE else View.GONE
    }

    private fun immersive(on: Boolean) {
        val c = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
        if (on) {
            c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(bars)
        } else c.show(bars)
    }

    private fun exitFull() {
        val v = fullView ?: return
        (window.decorView as ViewGroup).removeView(v); fullView = null
        fullDone?.onCustomViewHidden(); fullDone = null
        immersive(false)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    /** Hanya video yang dimaksud: yang sedang diputar (atau paling besar terlihat) di halaman. */
    private fun pickVideo() {
        val wv = web
        val js = "(function(){var b=null,m=0;document.querySelectorAll('video').forEach(function(v){var r=v.getBoundingClientRect();" +
            "var a=Math.max(0,Math.min(r.right,innerWidth)-Math.max(r.left,0))*Math.max(0,Math.min(r.bottom,innerHeight)-Math.max(r.top,0));" +
            "var s=(a+1)*(v.paused?1:1000);if(s>m){m=s;b=v}});if(!b)return '';var c=b.querySelector('source');return b.currentSrc||b.src||(c?c.src:'')})()"
        wv.evaluateJavascript(js) { res ->
            val src = try { org.json.JSONTokener(res).nextValue() as? String ?: "" } catch (e: Throwable) { "" }
            val all = LinkedHashSet<String>()
            if (src.startsWith("http")) all.add(src)
            videos[wv]?.toList()?.asReversed()?.let { all.addAll(it) }
            if (all.isEmpty()) toast(Lang.t("Belum ada video yang terdeteksi; putar dulu videonya", "No video detected yet; start the video first"))
            else findMain(wv, all.take(14), src)
        }
    }

    /** Ukur tiap kandidat (Rust), lalu tawarkan yang paling panjang dan bukan iklan. Iklan umumnya pendek. */
    private fun findMain(wv: WebView, urls: List<String>, playing: String) {
        toast(Lang.t("Mencari video utama…", "Looking for the main video…"))
        val page = wv.url ?: ""
        val ua = wv.settings.userAgentString
        val dns = VideoActivity.proxyPort > 0
        Thread {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
            val jobs = urls.map { u ->
                pool.submit(java.util.concurrent.Callable {
                    val p = (core.mediaProbe(u, headersFor(u, ua, page), dns) ?: "0,0,0").split(",")
                    Cand(u, p[0].toLongOrNull() ?: 0, p.getOrNull(1)?.toLongOrNull() ?: 0, p.getOrNull(2) == "1" || AdBlock.shouldBlock(u, Uri.parse(page).host ?: ""), u == playing)
                })
            }
            val found = jobs.mapNotNull { try { it.get(25, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Throwable) { null } }
            pool.shutdownNow()
            // urutannya diputuskan di Rust (media.rs)
            val input = JSONArray()
            found.forEach { input.put(JSONArray().put(it.secs).put(it.bytes).put(it.ad).put(it.playing)) }
            val order = JSONArray(core.mediaRank(input.toString()) ?: "[]")
            val sorted = (0 until order.length()).map { found[order.getInt(it)] }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (sorted.isEmpty()) toast(Lang.t("Video tidak bisa diperiksa", "Couldn't check the video"))
                else videoSheet(wv, sorted[0], sorted)
            }
        }.start()
    }

    private fun headersFor(url: String, ua: String?, page: String): String {
        val h = reqHeaders[url]
        fun get(k: String) = h?.entries?.firstOrNull { it.key.equals(k, true) }?.value
        val origin = get("Origin")
        return headerLines(url, get("User-Agent") ?: ua, get("Referer") ?: origin?.let { "$it/" } ?: page) +
            (if (origin != null) "Origin: $origin\n" else "")
    }

    private fun headerLines(url: String, ua: String?, referer: String?, cookie: String? = cookies().getCookie(url)): String =
        listOf("User-Agent" to ua, "Referer" to referer, "Cookie" to cookie)
            .filter { !it.second.isNullOrEmpty() }.joinToString("") { "${it.first}: ${it.second}\n" }

    private fun askDownload(name: String, details: String, onOk: (String) -> Unit) {
        if (isFinishing || isDestroyed) return
        val ext = name.substringAfterLast('.', "").let { if (it.length in 1..5) ".$it" else "" }
        val input = EditText(this).apply { setText(name.removeSuffix(ext)); setSingleLine(); setTextColor(sch.onSurface) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(4), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
            addView(TextView(context).apply {
                text = (if (ext.isNotEmpty()) Lang.t("Jenis", "Type") + ": ${ext.drop(1).uppercase()}\n" else "") + details
                setTextColor(sch.onSurfaceVariant); setPadding(0, dp(8), 0, 0)
            })
        }
        FBuilder(this) { pal }.setTitle("Unduh?").setView(box)
            .setPositiveButton("Unduh") { _, _ ->
                val typed = input.text.toString().trim().replace(Regex("[/\\\\:*?\"<>|]"), "_").take(120)
                onOk(if (typed.isEmpty()) name else typed + ext)
            }.setNegativeButton("Batal", null).show()
    }

    private fun sizeText(bytes: Long, estimate: Boolean = false) =
        Lang.t("Ukuran", "Size") + ": " + if (bytes > 0) (if (estimate) "± " else "") + "%.1f MB".format(bytes / 1048576.0) else Lang.t("tidak diketahui", "unknown")

    private fun askNotif() {
        if (androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        if (android.os.Build.VERSION.SDK_INT >= 33 && !sp().getBoolean("asked_notif", false)) {
            sp().edit().putBoolean("asked_notif", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 71)
            return
        }
        // sudah pernah ditolak atau dimatikan: sistem tidak akan bertanya lagi, arahkan ke Setelan
        FBuilder(this) { pal }.setTitle("Notifikasi dimatikan").setMessage("Aktifkan notifikasi Versailles supaya progres unduhan tampil di bilah notifikasi.")
            .setPositiveButton("Buka Setelan") { _, _ ->
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }.setNegativeButton("Nanti", null).show()
    }

    /** Tampilkan jenis, lama, dan ukuran dulu; unduhan baru dimulai setelah disetujui. */
    private fun downloadVideo(url: String, title: String, page: String) {
        if (!EpubCore.available) return
        val headers = headersFor(url, web.settings.userAgentString, page)
        val dns = VideoActivity.proxyPort > 0
        toast(Lang.t("Memeriksa ukuran…", "Checking the size…"))
        Thread {
            val p = (core.mediaProbe(url, headers, dns) ?: "0,0,0").split(",")
            val secs = p[0].toLongOrNull() ?: 0
            val bytes = p.getOrNull(1)?.toLongOrNull() ?: 0
            val kind = (core.mediaKind(url) ?: "").ifEmpty { "file" }
            val info = (if (secs > 0) Lang.t("Lama", "Length") + ": %d:%02d\n".format(secs / 60, secs % 60) else "") + sizeText(bytes, kind == "hls")
            val ext = if (kind == "hls") "" else "." + (Uri.parse(url).path ?: "").substringAfterLast('.', "mp4").lowercase()
            runOnUiThread { askDownload(title.take(100).replace('.', ' ') + ext, info) { name -> startVideoDownload(url, name.removeSuffix(ext), page) } }
        }.start()
    }

    private fun startVideoDownload(url: String, title: String, page: String) {
        if (!EpubCore.available) return
        val kind = core.mediaKind(url) ?: ""
        if (kind == "dash") { toast(Lang.t("Unduh video DASH belum didukung", "DASH download isn't supported yet")); return }
        val hls = kind == "hls"
        val safe = core.safeTitle(title.ifBlank { "video" }, "video") ?: "video"
        val ext = (Uri.parse(url).path ?: "").substringAfterLast('.', "mp4").lowercase().takeIf { it.length in 2..4 } ?: "mp4"
        save(url, if (hls) safe else "$safe.$ext", headersFor(url, web.settings.userAgentString, page), VideoActivity.proxyPort > 0, hls, "video")
    }

    /** Satu video: Putar atau Unduh. Kandidat lain hanya muncul bila diminta. */
    private fun videoSheet(wv: WebView, c: Cand, others: List<Cand>) {
        val title = wv.title ?: "video"
        val page = wv.url ?: ""
        val kind = core.mediaKind(c.url)?.takeIf { it.isNotEmpty() } ?: "file"
        var dialog: android.app.Dialog? = null
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(4), dp(24), 0) }
        fun item(icon: String, label: String, run: () -> Unit) {
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, dp(14)); Ed.row(this, sch)
                addView(ImageView(context).apply { AppIcons.set(context, this, icon, sch.onSurface) }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(TextView(context).apply { text = label; textSize = M3.web(15f); setTextColor(sch.onSurface) },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
                setOnClickListener { dialog?.dismiss(); run() }
            })
        }
        item("play", "Putar") { playVideo(wv, c.url, others) }
        if (kind != "dash") item("download", "Unduh") { downloadVideo(c.url, title, page) }
        if (others.size > 1) item("list", "Bukan video ini…") {
            FBuilder(this) { pal }.setTitle("Pilih menurut lamanya")
                .setItems(others.map { it.label + " · " + (Uri.parse(it.url).host ?: "") + if (it.ad) " · iklan" else "" }.toTypedArray()) { _, w -> videoSheet(wv, others[w], others) }
                .setNegativeButton("Batal", null).show()
        }
        dialog = FBuilder(this) { pal }.setTitle(c.label + " · " + title.take(50)).setView(list)
            .setNegativeButton("Batal", null).show()
    }

    private fun playVideo(wv: WebView, url: String, others: List<Cand>) {
        wv.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){v.pause()})", null)
        val ua = wv.settings.userAgentString
        val page = wv.url ?: ""
        val list = others.filter { !it.ad && it.url != url }.map { it.url to it.label }.toMutableList()
        list.add(0, url to (others.firstOrNull { it.url == url }?.label ?: ""))
        startActivity(Intent(this, VideoActivity::class.java)
            .putExtra("title", wv.title ?: "Video")
            .putExtra("urls", list.map { it.first }.toTypedArray())
            .putExtra("labels", list.map { it.second }.toTypedArray())
            .putExtra("headers", list.map { headersFor(it.first, ua, page) }.toTypedArray()))
    }

    private fun updateAdList() {
        toast("Mengunduh daftar filter…")
        AdBlock.update(this) { msg -> runOnUiThread { if (!isFinishing) toast(msg) } }
    }

    private fun customRulesDialog() {
        val et = EditText(this).apply {
            setText(AdBlock.custom(this@BrowserActivity)); minLines = 6; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
            hint = "||iklan.contoh.com^\n##.kotak-iklan"
            type(this, M3.Type.R.BodyMedium, sch.onSurface); setHintTextColor(sch.onSurfaceVariant)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, FrameLayout.LayoutParams(-1, -2)) }
        FBuilder(this) { pal }.setTitle("Aturan filter sendiri")
            .setMessage("Satu aturan per baris, gaya EasyList. Contoh: ||iklan.contoh.com^ memblokir sebuah domain, ##.kotak-iklan menyembunyikan elemen.")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                AdBlock.setCustom(this, et.text.toString())
                AdBlock.reload(this) { n -> runOnUiThread { if (!isFinishing) toast(if (n >= 0) Lang.t("Tersimpan: $n aturan aktif", "Saved: $n active rules") else "Gagal memuat aturan") } }
            }
            .setNegativeButton("Batal", null).show()
    }

    private var panelFromWeb = false

    private fun hasPage(): Boolean = tabs.getOrNull(curTab)?.let { !it.suspended && it.url.startsWith("http") && it.web.url != null } == true

    /** Kembali ke halaman web tab ini tanpa memuat ulang. */
    private fun backToPage() { panelFromWeb = false; showWeb(); urlBar.setText(web.url ?: tabs[curTab].url) }

    private val picked = LinkedHashSet<String>()   // catatan riwayat/unduhan yang dipilih
    private var panelHead: FrameLayout? = null
    private val panelHolder: FrameLayout by lazy { FrameLayout(this).also { content.addView(it, FrameLayout.LayoutParams(-1, -2, Gravity.TOP)) } }
    private var panelHooked = false

    /** Tampilkan kepala panel hanya selagi riwayat/unduhan terlihat, dan sisakan tempatnya di atas daftar. */
    private fun hookPanelHead() {
        if (panelHooked) return
        panelHooked = true
        content.viewTreeObserver.addOnGlobalLayoutListener {
            val show = libMode != 0 && libScroll.visibility == View.VISIBLE
            val visibility = if (show) View.VISIBLE else View.GONE
            if (panelHolder.visibility != visibility) panelHolder.visibility = visibility
            val top = if (show) panelHolder.height else 0
            val lp = libScroll.layoutParams as FrameLayout.LayoutParams
            if (lp.topMargin != top) { lp.topMargin = top; libScroll.layoutParams = lp }
        }
    }

    private fun leavePanel() {
        picked.clear()
        if (panelFromWeb && hasPage()) backToPage() else { libMode = 0; buildLibrary() }
    }

    private fun showPanel(mode: Int) {
        hideKeyboard()
        if (libMode == 0) panelFromWeb = web.visibility == View.VISIBLE
        libMode = mode; panelQuery = ""; panelLimit = 60; picked.clear()
        tabs[curTab].lib = true
        web.visibility = View.GONE; libScroll.visibility = View.VISIBLE
        urlBar.setText(""); progress.visibility = View.GONE
        buildLibrary(); updateNav(); refreshTabs()
    }

    private fun buildPanel(title: String, searchHint: String, downloads: Boolean) {
        if (downloads) WebLog.refreshDownloads(this)
        libBox.removeAllViews()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = title; type(this, M3.Type.R.HeadlineLarge, pal.fg); tag = "titleFont"
                AppStyle.appTypeface(this@BrowserActivity)?.let { typeface = it }
                setPadding(dp(4), dp(8), 0, dp(8))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(context).apply {
                contentDescription = "Hapus semua"; AppIcons.set(context, this, "trash", sch.onSurfaceVariant); Ed.icon(this, sch)
                setPadding(dp(9), dp(9), dp(9), dp(9))
                setOnClickListener {
                    FBuilder(this@BrowserActivity) { pal }.setTitle("Hapus semua?")
                        .setMessage(if (downloads) "Seluruh riwayat unduhan dihapus. File yang sudah diunduh tidak ikut terhapus." else "Seluruh riwayat halaman dihapus.")
                        .setPositiveButton("Hapus") { _, _ -> WebLog.clear(this@BrowserActivity, downloads); buildLibrary() }
                        .setNegativeButton("Batal", null).show()
                }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        // kepala panel berada di luar area gulir (tidak ikut digeser), jadi tidak tertinggal saat digulir cepat.
        // Judul dan aksi pilihan ditumpuk supaya tingginya tetap.
        panelHead = FrameLayout(this).apply {
            isClickable = true; background = Ed.backdrop(sch); setPadding(dp(16), dp(16), dp(16), 0)
            addView(titleRow, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL },
                FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        }
        hookPanelHead()
        panelHolder.removeAllViews()
        panelHolder.addView(panelHead, FrameLayout.LayoutParams(-1, -2))
        libBox.addView(EditText(this).apply {
            hint = searchHint; setSingleLine(); setText(panelQuery)
            type(this, M3.Type.R.BodyMedium, sch.onSurface); setHintTextColor(sch.onSurfaceVariant)
            Ed.searchBar(this, sch); setPadding(dp(16), dp(10), dp(16), dp(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { panelQuery = s?.toString() ?: ""; panelLimit = 60; picked.clear(); fillPanel(list, downloads) }
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(8) })
        libBox.addView(list)
        fillPanel(list, downloads)
    }

    private fun fillPanel(box: LinearLayout, downloads: Boolean) {
        // daftar unduhan diperbarui selagi terbuka
        DownloadService.onChange = if (!downloads) null else ({
            if (libMode == 2 && libScroll.visibility == View.VISIBLE) box.postDelayed({ if (libMode == 2) fillPanel(box, true) }, 150)
        })
        box.removeAllViews(); painters.clear(); previousId = null
        box.background = GradientDrawable().apply { setColor(if (sch.dark) sch.surfaceContainer else sch.surfaceContainerLowest); cornerRadius = dp(16).toFloat() }
        box.clipToOutline = true
        fillHead(box, downloads)
        if (downloads) {
            if (DownloadService.lastEvent.isNotEmpty()) box.addView(note(DownloadService.lastEvent).apply { setTextColor(sch.primary); setPadding(dp(16), dp(10), dp(16), dp(6)) })
            for (t in DownloadService.tasks.values) {
                box.addView(note(t.name + " · " + if (t.paused) "Dijeda" else t.info.ifEmpty { "Menunggu…" }).apply { setPadding(dp(16), dp(6), dp(16), 0) })
                box.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progress = t.permille; Ed.progress(this, sch) },
                    LinearLayout.LayoutParams(-1, dp(4)).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) })
            }
        }
        if (downloads) for ((id, label) in Schedule.list(this).all) {
            box.addView(note("⏰ $label (ketuk untuk batal)").apply { setPadding(dp(16), dp(8), dp(16), dp(8)); setOnClickListener { Schedule.cancel(this@BrowserActivity, id); fillPanel(box, true) } })
        }
        fun info(t: String) = note(t).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }
        if (!EpubCore.available) { box.addView(info("Modul Rust tidak termuat, jadi riwayat tidak tersedia.")); return }
        val items = WebLog.list(this, downloads, panelQuery, panelLimit + 1)
        if (items.isEmpty()) {
            box.addView(info(if (panelQuery.isBlank()) (if (downloads) "Belum ada unduhan." else "Belum ada riwayat.") else "Tidak ada hasil."))
            return
        }
        for ((i, e) in items.withIndex()) {
            if (i >= panelLimit) {
                box.addView(info("Tampilkan lebih banyak").apply { setTextColor(sch.primary); setOnClickListener { panelLimit += 60; fillPanel(box, downloads) } })
                break
            }
            if (downloads) downloadRow(e, box) else historyRow(e, box)
        }
        AppStyle.apply(this, box); Lang.translateNow(box)
    }

    private fun historyRow(e: JSONObject, box: LinearLayout) {
        val url = e.optString("url")
        val host = Uri.parse(url).host ?: url
        val title = e.optString("title").ifBlank { host }
        val sub = dateOf(e.optLong("ts")) + "    " + host
        pickRow(e.optString("id"), box, false, "globe", host, title, sub, { go(url) }, {
            FBuilder(this) { pal }.setTitle(title.take(60))
                .setItems(arrayOf("Buka", "Buka di tab baru (latar belakang)", Lang.t("Salin alamat", "Copy address"), "Hapus dari riwayat")) { _, w ->
                    when (w) {
                        0 -> go(url)
                        1 -> openTab(url, activate = false)
                        2 -> copyText(url)
                        3 -> { WebLog.remove(this, false, e.optString("id")); fillPanel(box, false) }
                        else -> {}
                    }
                }.setNegativeButton("Batal", null).show()
        })
    }

    private fun downloadRow(e: JSONObject, box: LinearLayout) {
        val name = e.optString("name").ifBlank { "(tanpa nama)" }
        val st = e.optString("status")
        val task = DownloadService.tasks[e.optString("id")]
        val stLabel = when {
            st == "selesai" -> Lang.t("Selesai", "Done")
            st == "gagal" -> Lang.t("Gagal", "Failed")
            task != null -> (if (task.paused) Lang.t("Dijeda ", "Paused ") else Lang.t("Mengunduh ", "Downloading ")) + task.info
            e.optString("id").startsWith("rs:") -> "Terhenti"
            else -> "Mengunduh…"
        }
        val src = if (e.optString("src") == "wattpad") Lang.t("Pengunduh halaman", "Page downloader") else "Browser"
        val sub = dateOf(e.optLong("ts")) + "    $stLabel  ·  $src"
        pickRow(e.optString("id"), box, true, if (st == "gagal") "close" else "download", "", name, sub,
            { if (st == "selesai") openDownload(e) else downloadMenu(e, box) }, { downloadMenu(e, box) })
    }

    private fun downloadMenu(e: JSONObject, box: LinearLayout) {
        val url = e.optString("url")
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (e.optString("status") == "selesai") { labels.add("Buka"); acts.add { openDownload(e) } }
        val id = e.optString("id")
        val task = DownloadService.tasks[id]
        if (task != null) {
            if (task.paused) { labels.add("Lanjutkan"); acts.add { DownloadService.control(this, id, "resume") } }
            else { labels.add("Jeda"); acts.add { DownloadService.control(this, id, "pause") } }
            labels.add("Batalkan unduhan"); acts.add { DownloadService.control(this, id, "cancel") }
        }
        if (url.startsWith("http") && task == null) {
            labels.add("Unduh ulang"); acts.add { redownload(e) }
            labels.add("Salin alamat sumber"); acts.add { copyText(url) }
        }
        if (task == null) { labels.add("Hapus dari riwayat"); acts.add { WebLog.remove(this, true, id); fillPanel(box, true) } }
        FBuilder(this) { pal }.setTitle(e.optString("name").take(60)).setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .setNegativeButton("Batal", null).show()
    }

    private fun redownload(e: JSONObject) {
        val url = e.optString("url")
        if (e.optString("src") == "video") downloadVideo(url, e.optString("name").substringBeforeLast('.'), web.url ?: "")
        else if (e.optString("src") == "wattpad") confirmConvert(url)
        else if (e.optString("src") == "page") web.loadUrl(url)
        else if (e.optString("src") == "file") downloadAny(url, web.settings.userAgentString, e.optString("name"))
        else onFileLink(url, web.settings.userAgentString, null, "application/epub+zip", e.optString("name").ifBlank { null })
    }

    /** Buka file hasil unduhan di layar utama (sama seperti hasil dari layar Unduh Wattpad). */
    private fun openDownload(e: JSONObject) {
        when (e.optString("status")) {
            "berjalan" -> { toast("Masih mengunduh…"); return }
            "gagal" -> { toast("Unduhan ini gagal. Tekan lama untuk mengunduh ulang."); return }
        }
        val dm = e.optLong("dm", -1)
        val fromDm: Uri? = if (dm >= 0) {
            try { (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).getUriForDownloadedFile(dm) } catch (t: Throwable) { null }
        } else null
        val stored: Uri? = e.optString("uri").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
        val uri = fromDm ?: stored ?: run { toast("Lokasi file tidak diketahui"); return }
        if (e.optString("src") == "page") { toast("Buka dari folder Download: " + e.optString("name")); return }
        if (e.optString("src") == "video") { startActivity(Intent(this, VideoActivity::class.java).putExtra("url", uri.toString())); return }
        setResult(RESULT_OK, Intent().putExtra("saved", uri.toString()))
        finish()
    }

    private fun dateOf(ts: Long): String = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US).format(java.util.Date(ts))

    private fun copyText(t: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("alamat", t))
        toast("Disalin")
    }

    private fun note(t: String) = TextView(this).apply {
        text = t; type(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(dp(4), dp(16), dp(4), dp(16))
    }

    private val painters = ArrayList<() -> Unit>()   // baris dan garis memperbarui diri saat pilihan berubah, tanpa membangun ulang daftar
    private var previousId: String? = null
    private var rowMenu: (() -> Unit)? = null

    private fun repaint(box: LinearLayout, downloads: Boolean) { fillHead(box, downloads); painters.forEach { it() } }

    /** Baris bergaya daftar bookmark. Tekan lama = mulai memilih; selagi memilih, ketuk = pilih/batal. Menu lama ada di tombol "Lainnya". */
    private fun pickRow(id: String, box: LinearLayout, downloads: Boolean, icon: String, host: String, title: String, sub: String, tap: () -> Unit, menu: () -> Unit) {
        val toggle = {
            if (downloads && DownloadService.tasks[id] != null) menu()   // yang masih berjalan tidak ikut dipilih
            else { if (!picked.remove(id)) picked.add(id); repaint(box, downloads) }
        }
        val above = previousId
        previousId = id
        if (above != null) {
            val line = View(this).apply { setBackgroundColor(sch.outlineVariant) }
            val gap = FrameLayout(this).apply { addView(line, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(16); rightMargin = dp(16) }) }
            box.addView(gap, LinearLayout.LayoutParams(-1, 1))
            val paintGap = {   // di tepi baris terpilih garis diwarnai sama dengan sorotan supaya menyatu
                val edge = above in picked || id in picked
                gap.setBackgroundColor(if (edge) sch.surfaceContainerHigh else 0)
                line.visibility = if (edge) View.INVISIBLE else View.VISIBLE
            }
            paintGap(); painters.add(paintGap)
        }
        fun image(name: String, col: Int) = ImageView(this).apply { AppIcons.set(context, this, name, col) }
        val lead = FrameLayout(this)
        if (host.isEmpty()) lead.addView(image(icon, sch.onSurface), FrameLayout.LayoutParams(-1, -1))
        else {
            lead.addView(TextView(this).apply {
                text = title.take(1).uppercase(); textSize = M3.web(16f); setTextColor(sch.onSurface)
                gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD); includeFontPadding = false
            }, FrameLayout.LayoutParams(-1, -1))
            Favicons.load(this, host) { bmp -> lead.removeAllViews(); lead.addView(ImageView(this).apply { setImageBitmap(bmp) }, FrameLayout.LayoutParams(-1, -1)) }
        }
        val check = image("check", if (sch.dark) sch.surfaceContainer else sch.surfaceContainerLowest).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(sch.onSurface) }
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        fun line(t: String, size: Float, col: Int) = TextView(this).apply {
            text = t; textSize = M3.web(size); setTextColor(col); setSingleLine(); ellipsize = TextUtils.TruncateAt.END
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(FrameLayout(context).apply {
                addView(lead, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                addView(check, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(24), dp(32)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(line(title, 15f, sch.onSurface))
                addView(line(sub, 13f, sch.onSurfaceVariant).apply { setPadding(0, dp(3), 0, 0) })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
            setOnClickListener { if (picked.isEmpty()) tap() else toggle() }
            setOnLongClickListener { toggle(); true }
            val ripple = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            foreground = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, ripple.resourceId)
        }
        AppStyle.apply(this, row); Lang.skip(row)   // judul halaman tidak diterjemahkan dan tidak dipindai ulang
        box.addView(row)
        val paint = {
            val marked = id in picked
            check.visibility = if (marked) View.VISIBLE else View.INVISIBLE
            lead.visibility = if (marked) View.INVISIBLE else View.VISIBLE
            row.setBackgroundColor(if (marked) sch.surfaceContainerHigh else 0)
            if (marked && picked.size == 1) rowMenu = menu
        }
        paint(); painters.add(paint)
    }

    /** Baris aksi saat memilih, di atas daftar (judul dan "Hapus semua" disembunyikan). */
    private fun fillHead(box: LinearLayout, downloads: Boolean) {
        val head = panelHead ?: return
        val bar = head.getChildAt(1) as LinearLayout
        bar.removeAllViews()
        val picking = picked.isNotEmpty()
        head.getChildAt(0).visibility = if (picking) View.INVISIBLE else View.VISIBLE
        if (!picking) return
        fun action(icon: String, label: String, run: () -> Unit) = ImageView(this).apply {
            contentDescription = label; AppIcons.set(context, this, icon, sch.onSurfaceVariant); Ed.icon(this, sch)
            setPadding(dp(9), dp(9), dp(9), dp(9)); setOnClickListener { run() }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        bar.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(action("close", "Batal") { picked.clear(); repaint(box, downloads) })
            addView(TextView(context).apply {
                text = Lang.t("${picked.size} dipilih", "${picked.size} selected"); type(this, M3.Type.R.TitleMedium, sch.onSurface); setSingleLine()
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            addView(action("select_all", "Pilih semua") {
                WebLog.list(this@BrowserActivity, downloads, panelQuery, 0).map { it.optString("id") }
                    .filter { !downloads || DownloadService.tasks[it] == null }.forEach { picked.add(it) }
                repaint(box, downloads)
            })
            if (picked.size == 1) addView(action("more", "Lainnya") { rowMenu?.invoke() })
            addView(action("trash", "Hapus") {
                FBuilder(this@BrowserActivity) { pal }.setTitle(Lang.t("Hapus ${picked.size} catatan?", "Delete ${picked.size} entries?"))
                    .setMessage(if (downloads) "File yang sudah diunduh tidak ikut terhapus." else "Halaman yang dipilih dihapus dari riwayat.")
                    .setPositiveButton("Hapus") { _, _ ->
                        picked.forEach { WebLog.remove(this@BrowserActivity, downloads, it) }
                        picked.clear(); fillPanel(box, downloads)
                    }.setNegativeButton("Batal", null).show()
            })
        })
    }

    private var catPage = 0
    private var sitePage = 0

    private fun buildHome() {
        libBox.removeAllViews()
        libBox.addView(TextView(this).apply {
            text = "Perpustakaan online"; type(this, M3.Type.R.HeadlineLarge, pal.fg); tag = "titleFont"
            AppStyle.appTypeface(this@BrowserActivity)?.let { typeface = it }
            setPadding(dp(4), dp(8), 0, dp(8))
        })
        libBox.addView(TextView(this).apply {
            text = "Buka situs bacaan, cari ceritanya, lalu ketuk Unduh EPUB di bawah. Bila halaman menyediakan berkas EPUB (Project Gutenberg, Standard Ebooks, dll.) berkas itu yang diunduh; bila tidak, isi halaman diubah jadi EPUB lengkap dengan gambar. Ketuk bintang untuk menyimpan halaman mana pun ke daftar ini; ketuk bintang kuning (atau tekan lama di daftar) untuk menghapusnya. Katalog OPDS juga bisa dihapus dengan tekan lama. Ketik alamat atau kata kunci di kolom atas untuk situs lain. Untuk bacaan pribadi; hormati hak cipta penulis."
            type(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(dp(4), 0, dp(4), dp(16))
        })
        libBox.addView(sectionLabel("Katalog OPDS"))
        val cats = OpdsStore.load(this)
        val cp = Pager.window(cats.length(), catPage)
        catPage = cp.page
        for (i in cp.from until cp.to) {
            val c = cats.optJSONObject(i) ?: continue
            libBox.addView(siteRow(c.optString("name"), c.optString("url"), { confirmRemoveCatalog(i, c.optString("name")) }, "layers") { openCatalog(i) })
        }
        if (cp.pages > 1) libBox.addView(Pager.bar(this, sch, cp, { FBuilder(this) { pal } }) { catPage = it; buildLibrary(); scrollToSection("Katalog OPDS") })
        libBox.addView(siteRow("Tambah / kelola katalog", "", null, "plus") { openCatalog(-1) })
        if (OpdsStore.missingDefaults(this)) libBox.addView(siteRow("Pulihkan katalog bawaan", "", null, "refresh") { OpdsStore.restoreDefaults(this); buildLibrary() })
        libBox.addView(sectionLabel("Situs"))
        val all = sites()
        if (all.isEmpty()) libBox.addView(TextView(this).apply {
            text = "Belum ada. Buka situs lewat kolom alamat, lalu ketuk bintang."
            type(this, M3.Type.R.BodyMedium, sch.onSurfaceVariant); setPadding(dp(8), dp(4), dp(8), dp(4))
        })
        val wp = Pager.window(all.size, sitePage)
        sitePage = wp.page
        for ((name, url) in all.subList(wp.from, wp.to)) {
            libBox.addView(siteRow(name, url, { confirmRemove(name, url) }))
        }
        if (wp.pages > 1) libBox.addView(Pager.bar(this, sch, wp, { FBuilder(this) { pal } }) { sitePage = it; buildLibrary(); scrollToSection("Situs") })
    }

    private fun scrollToSection(name: String) {
        (0 until libBox.childCount).map { libBox.getChildAt(it) }.firstOrNull { it is TextView && it.text.toString() == name }
            ?.let { Pager.scrollToTop(it, libBox) }
    }

    private fun sectionLabel(s: String) = TextView(this).apply {
        text = s; type(this, M3.Type.R.TitleMedium, sch.primary); setPadding(dp(8), dp(12), dp(8), dp(4))
    }

    private fun openCatalog(i: Int) {
        startActivity(Intent(this, ToolsActivity::class.java).putExtra("mode", "opds").putExtra("cat", i))
    }

    // katalog bisa ditambah/diubah di layar lain: daftar disusun ulang saat kembali
    override fun onResume() {
        DownloadService.onEvent = { toast(it) }
        super.onResume()
        // skala huruf diubah di pengaturan teks: terapkan ke tampilan browser yang masih hidup
        AppStyle.loadScales(this)
        if (shownScale != M3.uiScale) { AppStyle.applyScales(window.decorView, M3.uiScale / shownScale); shownScale = M3.uiScale }
        tabs.forEach { it.web.settings.textZoom = webZoom() }
        tabs.forEach { it.web.onResume() }
        if (tabs.isNotEmpty() && web.visibility == View.VISIBLE && web in failedViews) {
            val w = web
            retriedUrl = ""   // boleh dicoba otomatis sekali lagi
            w.postDelayed({ if (w in failedViews) w.reload() }, 800)   // beri waktu jaringan tersambung lagi
        }
        // paket ikon bisa diganti dari beranda selagi browser masih hidup: pasang ulang ikonnya
        fun icons() { AppIcons.refresh(this, window.decorView, sch.onSurfaceVariant); updateStar(); updateReader() }
        icons()
        if (IconPacks.pendingKeys(this).isNotEmpty()) Thread { if (IconPacks.topUp(this)) runOnUiThread { icons() } }.start()
        if (::libScroll.isInitialized && libScroll.visibility == View.VISIBLE && libMode == 0) buildLibrary()
    }

    private fun confirmRemoveCatalog(i: Int, name: String) {
        FBuilder(this) { pal }.setTitle("Hapus katalog ini?").setMessage(Lang.t("\"$name\" dihapus dari daftar Katalog OPDS.", "\"$name\" removed from the OPDS catalog list."))
            .setPositiveButton("Hapus") { _, _ -> OpdsStore.remove(this, i); buildLibrary() }
            .setNegativeButton("Batal", null).show()
    }

    private fun confirmRemove(name: String, url: String) {
        FBuilder(this) { pal }.setTitle("Hapus situs ini?").setMessage(Lang.t("\"$name\" dihapus dari perpustakaan (situsnya sendiri tidak terpengaruh).", "\"$name\" removed from the library (the site itself is unaffected)."))
            .setPositiveButton("Hapus") { _, _ ->
                core.bmRemove(sitesRaw(), url)?.let { saveSites(it) }
                buildLibrary(); updateStar()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun siteRow(name: String, url: String, onLong: (() -> Unit)?, icon: String = "globe", onClick: (() -> Unit)? = null): View {
        val tile = ImageView(this).apply {
            AppIcons.set(context, this, icon, sch.onSecondaryContainer)
            setPadding(dp(9), dp(9), dp(9), dp(9)); Ed.iconTile(this, sch); Ed.clip(this, 12f)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0)
            addView(TextView(context).apply { text = name; type(this, M3.Type.R.TitleMedium, sch.onSurface); maxLines = 1 })
            if (url.isNotEmpty()) addView(TextView(context).apply { val uu = Uri.parse(url); text = (uu.host ?: url) + (uu.path ?: "").let { if (it.length > 1) it else "" }; type(this, M3.Type.R.BodySmall, sch.onSurfaceVariant); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(12), dp(8))
            addView(tile, LinearLayout.LayoutParams(dp(52), dp(52)))
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            Ed.row(this, sch)
            setOnClickListener { if (onClick != null) onClick() else go(url) }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
    }
}
