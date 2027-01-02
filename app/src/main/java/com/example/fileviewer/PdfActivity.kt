package com.example.fileviewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * Pembaca PDF sederhana (PdfRenderer bawaan Android): halaman bergulir vertikal selebar layar, posisi terakhir diingat per file.
 * Hanya untuk dibaca; PDF tidak pernah diubah.
 */
class PdfActivity : AppCompatActivity() {
    private val pal by lazy { AppStyle.paletteFromPrefs(this) }
    private val sch get() = pal.s
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private lateinit var uri: Uri
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var pages = 0
    private val exec = Executors.newSingleThreadExecutor()    // PdfRenderer hanya boleh membuka satu halaman sekaligus
    private lateinit var list: RecyclerView
    private lateinit var counter: TextView
    private var ratio = 1.414f                                 // tinggi/lebar halaman pertama, untuk tinggi sementara
    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt().coerceAtLeast(8 * 1024 * 1024)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right)
    }

    private fun key() = "pdf_" + Integer.toHexString(uri.toString().hashCode())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppStyle.loadScales(this)
        uri = Uri.parse(intent.getStringExtra("uri") ?: "")
        val name = intent.getStringExtra("name") ?: "PDF"
        window.statusBarColor = sch.surfaceContainer
        if (!pal.dark) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        SystemNav.transparent(window, pal.dark)

        try {
            val fd = try { contentResolver.openFileDescriptor(uri, "r") } catch (e: Exception) { null }
                ?: run {   // sumber tanpa akses acak: salin dulu ke cache
                    val f = File(cacheDir, "pdf_tmp.pdf")
                    contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                    ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            pfd = fd
            renderer = PdfRenderer(fd)
            pages = renderer!!.pageCount
        } catch (e: Throwable) {
            setContentView(TextView(this).apply { text = Lang.t("PDF tidak bisa dibuka: ${e.message ?: e.javaClass.simpleName}", "Couldn't open PDF: ${e.message ?: e.javaClass.simpleName}"); setPadding(dp(24), dp(48), dp(24), dp(24)) })
            return
        }
        try { renderer!!.openPage(0).let { p -> ratio = p.height.toFloat() / p.width.toFloat(); p.close() } } catch (e: Throwable) { }

        val back = ImageView(this).apply {
            AppIcons.set(context, this, "chev_l", sch.onSurface); Ed.icon(this, sch)
            setPadding(dp(10), dp(10), dp(10), dp(10)); setOnClickListener { finish() }
        }
        val top = FrameLayout(this).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(back, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(TextView(context).apply { text = name; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; M3.Type.apply(this, M3.Type.R.TitleMedium, sch.onSurface) },
                FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL).apply { leftMargin = dp(56); rightMargin = dp(16) })
        }
        // scroll cepat seperti saat membaca cerita; mengikuti pilihan "Scroll cepat: Tampil/Sembunyi"
        val fast = getSharedPreferences("s", 0).getBoolean("fast", true)
        list = (if (fast) FastScrollRecycler(this).apply { thumb.fixedColor = 0xFF808080.toInt() } else RecyclerView(this)).apply {
            layoutManager = LinearLayoutManager(this@PdfActivity)
            setBackgroundColor(Color.rgb(224, 224, 224))
            adapter = PageAdapter()
            setItemViewCacheSize(2)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { updateCounter() }
            })
        }
        counter = TextView(this).apply {
            M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onSecondaryContainer)
            background = M3.Shape(sch, resources.displayMetrics.density, { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer })
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        val content = FrameLayout(this).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(counter, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(16); bottomMargin = dp(20) })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; background = Ed.backdrop(sch)
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        val saved = getSharedPreferences("pdfpos", 0).getInt(key(), 0).coerceIn(0, (pages - 1).coerceAtLeast(0))
        (list.layoutManager as LinearLayoutManager).scrollToPosition(saved)
        list.post { updateCounter() }
    }

    private fun updateCounter() {
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val p = lm.findFirstVisibleItemPosition()
        if (p >= 0) counter.text = "${p + 1} / $pages"
    }

    override fun onPause() {
        try {
            val lm = list.layoutManager as? LinearLayoutManager
            val p = lm?.findFirstVisibleItemPosition() ?: -1
            if (p >= 0) getSharedPreferences("pdfpos", 0).edit().putInt(key(), p).apply()
        } catch (e: Throwable) { }
        super.onPause()
    }

    override fun onDestroy() {
        exec.shutdown()
        try { exec.awaitTermination(500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: Throwable) { }
        try { renderer?.close(); pfd?.close() } catch (e: Throwable) { }
        super.onDestroy()
    }

    private fun render(pos: Int, widthPx: Int): Bitmap? = synchronized(this) {
        val r = renderer ?: return null
        val page = r.openPage(pos)
        try {
            val h = (widthPx * page.height.toFloat() / page.width.toFloat()).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        } finally { page.close() }
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageAdapter.VH>() {
        inner class VH(val iv: ImageView) : RecyclerView.ViewHolder(iv)
        override fun getItemCount(): Int = pages
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val iv = ImageView(parent.context).apply {
                adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.WHITE)
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) }
            }
            return VH(iv)
        }
        override fun onBindViewHolder(h: VH, position: Int) {
            val w = resources.displayMetrics.widthPixels
            h.iv.tag = position
            val cached = cache.get(position)
            if (cached != null) { h.iv.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT; h.iv.setImageBitmap(cached); return }
            h.iv.setImageDrawable(null)
            h.iv.layoutParams.height = (w * ratio).toInt()
            exec.execute {
                val bmp = try { render(position, w) } catch (e: Throwable) { null }
                runOnUiThread {
                    if (bmp != null) {
                        cache.put(position, bmp)
                        if (h.iv.tag == position) { h.iv.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT; h.iv.setImageBitmap(bmp); h.iv.requestLayout() }
                    }
                }
            }
        }
    }
}
