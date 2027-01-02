package com.example.fileviewer

import android.animation.Animator
import android.animation.TimeInterpolator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.abs

/**
 * Tampilan baca halaman-halaman buku untuk layar lebar atau landscape: teks bab disusun dalam beberapa kolom per halaman
 * (gaya buku), diganti halaman dengan ketuk sisi kiri/kanan atau geser. Hanya untuk membaca; mode edit memakai satu kolom.
 * Posisi disinkronkan lewat offset karakter ke ScrollView aslinya, jadi progres, penanda, dan cari tetap bekerja.
 */
class BookColumnsView(ctx: Context) : View(ctx) {
    var onTap: (() -> Unit)? = null
    var onEdge: ((Int) -> Unit)? = null           // melewati halaman terakhir (+1) atau pertama (-1)
    var onTurn: ((Int) -> Unit)? = null           // pengguna mengganti halaman (arah +1 / -1)
    var onLink: ((ClickableSpan) -> Unit)? = null

    private var text: CharSequence = ""
    private var layout: StaticLayout? = null
    private var starts = IntArray(0)               // indeks baris awal tiap kolom, diakhiri jumlah baris
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val foot = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cols = 2
    private var mH = 0; private var top = 0; private var bottom = 0; private var gap = 0
    private var extra = 0f; private var mult = 1f
    private var justify = false; private var breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
    private var bg = Color.WHITE
    private var colW = 1; private var colH = 1
    private var sig = ""
    var page = 0
        private set

    private val dn = resources.displayMetrics.density

    /** Atur ulang isi dan gaya; penyusunan ulang hanya terjadi bila ada yang berubah (aman dipanggil sering). */
    fun configure(src: CharSequence, base: TextPaint, lineExtra: Float, lineMult: Float, justified: Boolean, strategy: Int,
                  bgColor: Int, fgColor: Int, linkColor: Int, marginPx: Int, columns: Int, topPx: Int, bottomPx: Int, force: Boolean) {
        val s = "${System.identityHashCode(src)}|${src.length}|${base.textSize}|${base.typeface?.hashCode()}|${base.letterSpacing}|${base.wordSpacing}|$lineExtra|$lineMult|$justified|$bgColor|$fgColor|$marginPx|$columns|$bottomPx|$width|$height"
        if (!force && s == sig && layout != null) return
        val keepOff = offsetOfPage(page)
        sig = s
        text = src
        paint.set(base); paint.letterSpacing = base.letterSpacing; paint.wordSpacing = base.wordSpacing
        paint.color = fgColor; paint.linkColor = linkColor
        foot.color = M3.layer(fgColor, 0.55f); foot.textSize = 11f * dn; foot.textAlign = Paint.Align.CENTER
        extra = lineExtra; mult = lineMult; justify = justified; breakStrategy = strategy
        bg = bgColor; mH = marginPx; cols = columns.coerceAtLeast(1); top = topPx; bottom = bottomPx; gap = (28 * dn).toInt()
        rebuild()
        setPageForOffset(keepOff)
        invalidate()
    }

    private fun rebuild() {
        pageCache.evictAll()   // tata letak berubah: semua bitmap halaman lama tidak berlaku lagi
        padCache.evictAll()
        val w = width; val h = height
        if (w <= 0 || h <= 0 || text.isEmpty()) { layout = null; starts = IntArray(0); return }
        colW = ((w - 2 * mH - gap * (cols - 1)) / cols).coerceAtLeast((80 * dn).toInt())
        colH = (h - top - bottom).coerceAtLeast((80 * dn).toInt())
        val fitted = ExportUtil.fitForColumns(text, colW, colH)   // gambar disesuaikan ke lebar kolom
        val b = StaticLayout.Builder.obtain(fitted, 0, fitted.length, paint, colW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(extra, mult)
            .setIncludePad(false)
            .setBreakStrategy(breakStrategy)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        if (justify && android.os.Build.VERSION.SDK_INT >= 26) b.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        val l = b.build()
        layout = l
        val list = ArrayList<Int>()
        var line = 0
        val total = l.lineCount
        while (line < total) {
            list.add(line)
            val topY = l.getLineTop(line)
            var end = line
            while (end < total && l.getLineBottom(end) - topY <= colH) end++
            if (end == line) end = line + 1
            line = end
        }
        list.add(total)
        starts = list.toIntArray()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w != ow || h != oh) { val off = offsetOfPage(page); rebuild(); setPageForOffset(off); sig = "" ; invalidate() }
    }

    fun pageCount(): Int {
        val n = starts.size - 1
        return if (n <= 0) 1 else (n + cols - 1) / cols
    }

    fun offsetOfPage(p: Int): Int {
        val l = layout ?: return 0
        val i = p * cols
        if (i >= starts.size - 1) return 0
        return l.getLineStart(starts[i])
    }

    fun setPageForOffset(off: Int) {
        val l = layout ?: return
        if (starts.size < 2) return
        val line = l.getLineForOffset(off.coerceIn(0, text.length))
        var idx = 0
        for (i in 0 until starts.size - 1) if (starts[i] <= line) idx = i else break
        val np = (idx / cols).coerceIn(0, pageCount() - 1)
        if (np != page) { page = np; invalidate() }
    }

    fun goLast() { page = pageCount() - 1; invalidate() }

    /** Posisi baca 0..1 seperti gulir biasa: halaman pertama 0, halaman terakhir 1. */
    fun frac(): Float = if (pageCount() <= 1) 1f else page.toFloat() / (pageCount() - 1)

    /** true: ganti halaman dengan animasi membuka halaman (halaman menyempit di poros kiri, bayangan di halaman bawahnya). false: bergeser ke samping. */
    var flip = false
    private val flipPaint = Paint()
    private var animOld = -1
    private var animActive = false      // animasi ganti halaman sedang berjalan (animOld bisa GHOST yang bernilai negatif)
    private var animDir = 1
    private var animT = 1f
    private var animator: ValueAnimator? = null

    // gulungan mengikuti jari: pojok asal kupasan, putaran sumbu dari gerak jari vertikal, tinggi sumbu = tinggi jari
    private var curlAnchorBottom = true     // sentuhan di separuh bawah -> dikelupas dari pojok kanan bawah, selain itu kanan atas
    private var curlTilt = 0f               // tambahan kemiringan sumbu (tan sudut) dari gerak jari vertikal
    private var curlPy = 0f                 // tinggi (px) tempat sumbu melintas
    private var curlBlend = 0f              // 0 = bentuk bawaan (ketuk / animasi), 1 = sepenuhnya mengikuti jari

    /** Perbarui putaran dan tinggi sumbu dari posisi jari; digerakkan halus (low-pass) supaya tidak bergetar. */
    private fun followFinger(fx: Float, fy: Float) {
        val h = height.toFloat(); val w = width.toFloat()
        val tTilt = (0.5f * (downY - fy) / w).coerceIn(-0.4f, 0.4f)
        val tPy = fy.coerceIn(h * 0.12f, h * 0.88f)
        curlTilt += (tTilt - curlTilt) * 0.4f
        curlPy += (tPy - curlPy) * 0.4f
    }

    /** Geser halaman: halaman baru masuk dari sisi arah geser, halaman lama keluar ke sisi sebaliknya. */
    private fun startAnim(old: Int, d: Int) {
        animator?.cancel()
        animOld = old; animDir = d; animT = 0f; animActive = true
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (flip) 650 else 260; interpolator = if (flip) PathInterpolator(0.25f, 0.1f, 0.25f, 1f) else DecelerateInterpolator()   // lipat: lebih lambat; lengkung lembut (drawCurl sudah menambah easing sendiri, jadi tidak perlu ease-in-out ganda)
            addUpdateListener { animT = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { if (animOld == GHOST) ghost = null; animOld = -1; animActive = false; animT = 1f; invalidate() } })
            start()
        }
    }

    // pemudaran isi saat pindah bab: latar tetap buram penuh (supaya tampilan satu kolom di belakangnya tidak pernah tembus),
    // hanya halamannya yang memudar dan bergeser
    var contentAlpha = 1f
        set(v) { field = v; invalidate() }
    var contentDx = 0f
        set(v) { field = v; invalidate() }
    private var contentAnim: ValueAnimator? = null

    fun animateContent(alpha: Float, dx: Float, durationMs: Long, interp: TimeInterpolator, end: (() -> Unit)? = null) {
        contentAnim?.cancel()
        val a0 = contentAlpha; val x0 = contentDx
        var canceled = false
        contentAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs; interpolator = interp
            addUpdateListener { val t = it.animatedValue as Float; contentAlpha = a0 + (alpha - a0) * t; contentDx = x0 + (dx - x0) * t }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(a: Animator) { canceled = true }
                override fun onAnimationEnd(a: Animator) { if (!canceled) end?.invoke() }
            })
            start()
        }
    }

    // ---------- cache halaman untuk GPU ----------
    // Sebelumnya setiap frame animasi (geser/seret/balik halaman) menggambar ulang StaticLayout dua halaman: bentuk huruf dan garis teks
    // dihitung lagi 60x per detik. Sekarang tiap halaman digambar SEKALI ke bitmap, lalu animasi hanya menempelkan bitmap itu
    // (translate/scale/alpha) yang dikerjakan GPU sebagai tekstur. Halaman tetangga disiapkan lebih dulu saat layar diam.
    private val pageCache = LruCache<Int, Bitmap>(4)
    // salinan halaman yang diperpanjang ke bawah (di luar layar) khusus untuk gulungan; lihat [paddedPage]
    private val padCache = LruCache<Int, Bitmap>(3)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val prefetch = Runnable { prefetchPages() }

    // ---------- halaman "hantu": foto halaman terakhir/pertama bab lama, dipakai agar pindah bab ikut efek lipat ----------
    // Sebelumnya pindah bab (geser melewati halaman pertama/terakhir) memakai geser-dan-pudar yang berbeda dari lipatan halaman, dan sempat
    // menampakkan isi bab baru sebelum animasi. Sekarang foto halaman lama ditahan di layar selama bab baru dimuat, lalu dilipat seperti biasa.
    private val GHOST = -100
    private var ghost: Bitmap? = null
    private var ghostHold = false

    /** Salinan halaman yang sedang tampil (null bila gagal / belum siap). */
    fun snapshot(): Bitmap? = pageBitmap(page)?.let { try { it.copy(Bitmap.Config.ARGB_8888, false) } catch (e: Throwable) { null } }

    /** Tahan [b] di layar (halaman lama) sampai [startGhostTurn]; null melepasnya. */
    fun holdGhost(b: Bitmap?) { padCache.remove(GHOST); ghost = b; ghostHold = b != null; invalidate() }

    /** Bab baru sudah siap: lipat halaman lama (hantu) ke halaman sekarang searah [d] (+1 maju, -1 mundur). */
    fun startGhostTurn(d: Int) {
        if (ghost == null) { ghostHold = false; invalidate(); return }
        ghostHold = false
        startAnim(GHOST, d)
    }

    private fun pageBitmap(pg: Int): Bitmap? {
        if (pg == GHOST) return ghost
        if (layout == null || width <= 0 || height <= 0 || pg < 0 || pg >= pageCount()) return null
        pageCache.get(pg)?.let { return it }
        return try {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.setHasAlpha(Color.alpha(bg) < 255)
            val cv = Canvas(bmp)
            cv.drawColor(bg)
            drawPage(cv, pg, 0f)
            pageCache.put(pg, bmp)
            bmp
        } catch (e: Throwable) { null }   // memori habis: kembali menggambar langsung seperti dulu
    }

    /** Tinggi tambahan kertas di atas DAN di bawah layar untuk efek gulung. Sumbu gulungan miring (ke dua arah, mengikuti jari), jadi tepi
     *  atas/bawah lembar yang tergulung bergeser dari tepi layar dan menyisakan baji putih (halaman di bawahnya). Kertas diperpanjang
     *  supaya lembar tetap menyentuh tepi atas dan bawah layar di seluruh gulungan. */
    private fun curlPad(): Int = (height * 0.12f).toInt()

    /** Halaman [pg] dengan tambahan kertas polos [curlPad] di atas dan bawahnya (latar sama dengan halaman). */
    private fun paddedPage(pg: Int, src: Bitmap): Bitmap? {
        val ph = height + 2 * curlPad()
        padCache.get(pg)?.let { if (it.width == width && it.height == ph) return it }
        return try {
            val b = Bitmap.createBitmap(width, ph, Bitmap.Config.ARGB_8888)
            b.setHasAlpha(Color.alpha(bg) < 255)
            val cv = Canvas(b)
            cv.drawColor(bg)
            cv.drawBitmap(src, 0f, curlPad().toFloat(), null)
            padCache.put(pg, b)
            b
        } catch (e: Throwable) { null }
    }

    /** Tempel halaman [pg] sebagai tekstur di posisi [dx] (piksel bulat supaya teks tidak buram dan tidak ada celah antar halaman). */
    private fun blitPage(c: Canvas, pg: Int, dx: Int) {
        val b = pageBitmap(pg)
        if (b != null) c.drawBitmap(b, dx.toFloat(), 0f, null) else if (pg != GHOST) drawPage(c, pg, dx.toFloat())
    }

    /** Saat layar diam: siapkan halaman ini dan kedua tetangganya, dan unggah teksturnya ke GPU lebih awal supaya frame pertama animasi tidak tersendat. */
    private fun prefetchPages() {
        if (animActive || dragDir != 0 || layout == null) return
        for (p in intArrayOf(page, page + 1, page - 1)) pageBitmap(p)?.prepareToDraw()
        if (flip) for (p in intArrayOf(page, page - 1)) pageBitmap(p)?.let { paddedPage(p, it)?.prepareToDraw() }   // halaman atas gulungan (maju: halaman ini, mundur: halaman sebelumnya)
    }

    @Suppress("DEPRECATION")
    override fun onDraw(c: Canvas) {
        c.drawColor(bg)
        if (contentAlpha < 1f || contentDx != 0f) {
            val sc = c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (contentAlpha.coerceIn(0f, 1f) * 255).toInt())
            c.translate(contentDx, 0f)
            drawPages(c)
            c.restoreToCount(sc)
        } else drawPages(c)
        if (!animActive && dragDir == 0) { removeCallbacks(prefetch); postDelayed(prefetch, 40) }
    }

    private fun drawPages(c: Canvas) {
        when {
            ghostHold && ghost != null -> blitPage(c, GHOST, 0)                          // bab baru sedang dimuat: tetap tampilkan halaman lama
            dragDir != 0 -> drawTurn(c, page, dragTarget, dragDir, dragT)                 // sedang diseret jari
            animActive && animT < 1f -> drawTurn(c, animOld, page, animDir, animT)     // animasi setelah ketuk / geser cepat
            else -> blitPage(c, page, 0)
        }
    }

    /** Satu keadaan peralihan halaman: [oldPg] ke [newPg] searah [dir] (+1 maju, -1 mundur) pada kemajuan [t] 0..1. */
    private fun drawTurn(c: Canvas, oldPg: Int, newPg: Int, dir: Int, t: Float) {
        if (flip) drawCurl(c, oldPg, newPg, dir, t)
        else {
            val nx = Math.round(dir * width * (1f - t))
            blitPage(c, newPg, nx)
            blitPage(c, oldPg, nx - dir * width)   // selisih persis selebar layar: tanpa celah/tumpang tindih 1 px
        }
    }

    // ---------- lipatan halaman berbentuk gulungan silinder ----------
    // Halaman atas digulung ke arah pembaca mengitari silinder berjari-jari R yang sumbunya miring (garis lipatan). Titik halaman pada jarak d
    // dari sumbu (diukur tegak lurus sumbu ke arah tepi bebas): d <= 0 tetap datar; 0 < d <= pi*R melengkung (x' = R sin(d/R), jadi teks
    // ikut membengkok); d > pi*R sudah terbalik dan rebah ke arah halaman yang masih menempel (sisi belakang kertas, teks tercermin).
    // Halaman digambar sebagai jaring (drawBitmapMesh) dua kali: sisi depan (sampai puncak gulungan), lalu sisi belakang di atasnya.
    private val MC = 96
    private val MR = 32
    private val mVerts = FloatArray((MC + 1) * (MR + 1) * 2)
    private val mCols = IntArray((MC + 1) * (MR + 1))
    private val meshPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val curlShade = Paint()
    /** Sisi belakang kertas: putih jadi abu-abu sedang, teks jadi abu-abu samar (c * warna + off), supaya lipatan terbaca sebagai kertas yang terbalik. */
    private val backPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val c = 0.30f; val o = 0.50f * 255f
        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, o,
            0f, c, 0f, 0f, o,
            0f, 0f, c, 0f, o,
            0f, 0f, 0f, 1f, 0f)))
    }
    private val sidePath = Path()
    private val stripPath = Path()

    private val SOFT_POS = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
    /** Warna bayangan hitam yang memudar kuadratik dari alfa [a0] ke 0 (lima titik), untuk gradien yang halus. */
    private fun softShadow(a0: Float): IntArray = IntArray(5) { i ->
        val sx = i / 4f
        Color.argb((a0 * (1f - sx) * (1f - sx)).toInt().coerceIn(0, 255), 0, 0, 0)
    }
    private var foldX = 0f
    private var foldY = 0f
    /** Posisi titik halaman (x, y) setelah dilipat mengitari silinder (hasil di [foldX], [foldY]). */
    private fun foldPt(x: Float, y: Float, mx: Float, my: Float, nx: Float, ny: Float, r: Float) {
        val d = (x - mx) * nx + (y - my) * ny
        val dl = curlF(d, r) - d
        foldX = x + nx * dl; foldY = y + ny * dl
    }

    private fun curlF(d: Float, r: Float): Float {
        val pr = Math.PI.toFloat() * r
        return when {
            d <= 0f -> d
            d <= pr -> (r * Math.sin((d / r).toDouble())).toFloat()
            else -> -(d - pr)
        }
    }

    /** Kecerahan (pengali warna) di titik berjarak [dd] dari sumbu: sisi depan menggelap ke puncak gulungan, sisi belakang abu-abu. */
    private fun curlShadeOf(dd: Float, r: Float, back: Boolean): Int {
        val pi = Math.PI.toFloat()
        val th = dd / r
        val g = if (!back) {
            if (th <= 0f) 1f else 1f - 0.15f * Math.sin(Math.min(th, pi / 2f).toDouble()).toFloat()
        } else {
            val k = ((th - pi / 2f) / (pi / 2f)).coerceIn(0f, 1f)   // 0 di puncak gulungan, 1 setelah setengah putaran
            0.72f + 0.28f * k                                        // lewat backPaint: abu-abu sedang, sedikit lebih gelap dekat puncak
        }
        val v = (g.coerceIn(0f, 1f) * 255f).toInt()
        return Color.rgb(v, v, v)
    }

    private fun fillMesh(back: Boolean, mx: Float, my: Float, nx: Float, ny: Float, r: Float, w: Float, h: Float, y0: Float) {
        val dTop = Math.PI.toFloat() * r / 2f
        var k = 0
        for (j in 0..MR) {
            val y = y0 + h * j / MR
            for (i in 0..MC) {
                val x = w * i / MC
                val d = (x - mx) * nx + (y - my) * ny
                val dd = if (back) Math.max(d, dTop) else Math.min(d, dTop)
                val delta = curlF(dd, r) - d
                mVerts[k * 2] = x + nx * delta
                mVerts[k * 2 + 1] = y + ny * delta
                mCols[k] = curlShadeOf(dd, r, back)
                k++
            }
        }
    }

    /** Setengah bidang di satu sisi garis tegak lurus normal (nx, ny) yang berjarak [c] dari titik (mx, my). */
    private fun halfPlane(mx: Float, my: Float, nx: Float, ny: Float, c: Float, positive: Boolean) {
        val tx = -ny; val ty = nx; val big = 6000f
        val px = mx + nx * c; val py = my + ny * c
        val sg = if (positive) 1f else -1f
        sidePath.rewind()
        sidePath.moveTo(px - tx * big, py - ty * big)
        sidePath.lineTo(px + tx * big, py + ty * big)
        sidePath.lineTo(px + tx * big + nx * big * sg, py + ty * big + ny * big * sg)
        sidePath.lineTo(px - tx * big + nx * big * sg, py - ty * big + ny * big * sg)
        sidePath.close()
    }

    /** Halaman atas terkelupas dari tepi kanan menjadi gulungan: bayangan lembut jatuh di halaman bawah dan di halaman atas yang masih menempel.
     *  Maju = halaman lama terkelupas; mundur = kebalikannya. */
    private fun drawCurl(c: Canvas, oldPg: Int, newPg: Int, dir: Int, t: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        val fwd = dir > 0
        val topPg = if (fwd) oldPg else newPg
        val botPg = if (fwd) newPg else oldPg
        val tp = (if (fwd) t else 1f - t).coerceIn(0f, 1f)     // 0 = halaman datar, 1 = halaman sudah terlepas
        if (tp <= 0.002f) { blitPage(c, topPg, 0); return }
        if (tp >= 0.998f) { blitPage(c, botPg, 0); return }
        val tb0 = pageBitmap(topPg)
        if (tb0 == null || tb0.width != width || tb0.height != height) { blitPage(c, if (tp < 0.5f) topPg else botPg, 0); return }
        val tb = paddedPage(topPg, tb0) ?: tb0
        val ph = tb.height.toFloat()          // tinggi kertas termasuk perpanjangan di atas dan bawah layar
        val y0 = -(ph - h) / 2f               // y awal kertas yang diperpanjang (di atas tepi atas layar)
        val e = tp * tp * (3f - 2f * tp)
        val r = w * 0.065f
        val mx = w * (1.01f - 1.27f * e)                        // posisi sumbu: mulai di tepi kanan, selesai di luar tepi kiri
        // kemiringan sumbu (tan sudut dari tegak): bawaan miring seperti dikelupas dari pojok kanan bawah (atau atas bila disentuh di
        // separuh atas); saat jari menyeret, gerak jari ke atas/bawah memutar sumbu dan sumbu melintas di setinggi jari (seperti Readest)
        val bl = curlBlend
        val base = (if (curlAnchorBottom) 1f else -1f) * (w * 0.12f / h) * (1f - 0.4f * e)
        val tilt = (base + curlTilt * bl).coerceIn(-0.75f, 0.75f)
        val nx = (1.0 / Math.sqrt(1.0 + tilt * tilt.toDouble())).toFloat(); val ny = tilt * nx   // normal sumbu, menghadap ke tepi bebas (kanan)
        val my = h / 2f + (curlPy - h / 2f) * bl

        // 1) halaman bawah (tanpa bayangan tambahan: gelap-terang hanya dari lengkung kertas itu sendiri)
        blitPage(c, botPg, 0)

        // 2) halaman atas: bagian menempel + sisi depan gulungan (jaring dengan bayangan per titik)
        fillMesh(false, mx, my, nx, ny, r, w, ph, y0)
        c.drawBitmapMesh(tb, MC, MR, mVerts, 0, mCols, 0, meshPaint)

        // 3) sisi belakang kertas: puncak gulungan sampai bagian yang rebah (teks tercermin, abu-abu)
        fillMesh(true, mx, my, nx, ny, r, w, ph, y0)
        c.drawBitmapMesh(tb, MC, MR, mVerts, 0, mCols, 0, backPaint)
    }

    /** Membuka halaman seperti buku: maju = halaman lama menyempit ke poros kiri sehingga halaman baru terbuka; mundur = kebalikannya. */
    private fun drawFlip(c: Canvas, oldPg: Int, newPg: Int, dir: Int, t: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        val fwd = dir > 0
        val topPg = if (fwd) oldPg else newPg          // halaman yang sedang dibuka
        val botPg = if (fwd) newPg else oldPg          // halaman di bawahnya, tetap diam
        val sx = (if (fwd) 1f - t else t).coerceIn(0.001f, 1f)
        blitPage(c, botPg, 0)
        // bayangan di halaman bawah, tepat di sebelah kanan tepi halaman yang bergerak
        val edge = w * sx
        val sh = w * 0.14f
        flipPaint.shader = LinearGradient(edge, 0f, edge + sh, 0f, Color.argb((130 * (4f * sx * (1f - sx)).coerceIn(0.2f, 1f)).toInt(), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(edge, 0f, (edge + sh).coerceAtMost(w), h, flipPaint)
        flipPaint.shader = null
        c.save()
        c.scale(sx, 1f, 0f, 0f)
        val tb = pageBitmap(topPg)
        if (tb != null) c.drawBitmap(tb, 0f, 0f, bmpPaint)   // halaman yang bergerak = tekstur, dipipihkan GPU
        else { flipPaint.color = bg; c.drawRect(0f, 0f, w, h, flipPaint); drawPage(c, topPg, 0f) }
        flipPaint.color = Color.argb(((1f - sx) * 90).toInt(), 0, 0, 0)   // makin miring makin gelap
        c.drawRect(0f, 0f, w, h, flipPaint)
        c.restore()
    }

    // ---------- sorotan kalimat yang sedang dibacakan ----------
    private var spoken: IntRange? = null
    private val spokenPaint = Paint().apply { color = 0x66FFC107 }

    fun clearSpoken() { spoken = null; pageCache.evictAll(); padCache.evictAll(); invalidate() }

    /** Sorot [a, b) dan buka halaman tempat kalimat itu dimulai. */
    fun showSpoken(a: Int, b: Int) {
        spoken = a until b
        pageCache.evictAll(); padCache.evictAll()
        val l = layout ?: return
        val line = l.getLineForOffset(a.coerceIn(0, text.length))
        var idx = 0
        for (i in 0 until starts.size - 1) if (starts[i] <= line) idx = i else break
        val target = idx / cols
        if (target == page + 1) turn(1)
        else if (target != page) { setPageForOffset(a); onTurn?.invoke(1) }
        invalidate()
    }

    private fun drawPage(c: Canvas, pg: Int, dx: Float) {
        val l = layout ?: return
        c.save(); c.translate(dx, 0f)
        for (k in 0 until cols) {
            val idx = pg * cols + k
            if (idx >= starts.size - 1) break
            val a = starts[idx]; val z = starts[idx + 1]
            if (z <= a) continue
            val x = mH + k * (colW + gap)
            val y0 = l.getLineTop(a); val y1 = l.getLineBottom(z - 1)
            c.save()
            c.translate(x.toFloat(), top.toFloat())
            c.clipRect(0f, 0f, colW.toFloat(), (y1 - y0).toFloat())
            c.translate(0f, -y0.toFloat())
            spoken?.let { r ->
                val p = android.graphics.Path()
                l.getSelectionPath(r.first.coerceIn(0, text.length), (r.last + 1).coerceIn(0, text.length), p)
                c.drawPath(p, spokenPaint)
            }
            l.draw(c)
            c.restore()
        }
        c.drawText("${pg + 1} / ${pageCount()}", width / 2f, height - bottom / 2f + foot.textSize / 3f, foot)
        c.restore()
    }

    fun turn(d: Int) {
        val np = page + d
        when {
            np < 0 -> onEdge?.invoke(-1)
            np >= pageCount() -> onEdge?.invoke(1)
            else -> { val old = page; page = np; startAnim(old, d); onTurn?.invoke(d) }
        }
    }

    private fun linkAt(x: Float, y: Float): ClickableSpan? {
        val l = layout ?: return null
        val sp = l.text as? Spanned ?: return null
        for (k in 0 until cols) {
            val idx = page * cols + k
            if (idx >= starts.size - 1) break
            val lx = x - (mH + k * (colW + gap))
            if (lx < 0 || lx > colW) continue
            val a = starts[idx]; val z = starts[idx + 1]
            val ly = y - top + l.getLineTop(a)
            if (y < top) return null
            val line = l.getLineForVertical(ly.toInt())
            if (line < a || line >= z) return null
            if (lx > l.getLineRight(line) + 8 * dn) return null
            val off = l.getOffsetForHorizontal(line, lx)
            return sp.getSpans(off, off, ClickableSpan::class.java).firstOrNull()
        }
        return null
    }

    private val gd = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            linkAt(e.x, e.y)?.let { onLink?.invoke(it); return true }
            when {
                e.x < width * 0.28f -> turn(-1)
                e.x > width * 0.72f -> turn(1)
                else -> onTap?.invoke()
            }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x; val dy = e2.y - e1.y
            if (abs(dx) > 40 * dn && abs(dx) > abs(dy) * 1.2f) { turn(if (dx < 0) 1 else -1); return true }
            return false
        }
    })

    // ---------- seret halaman dengan jari ----------
    private var dragDir = 0          // arah seretan yang sedang berjalan (+1 maju, -1 mundur), 0 = tidak menyeret
    private var dragT = 0f           // kemajuan 0..1 mengikuti jari
    private var dragTarget = -1
    private var edgeDir = 0          // menyeret melewati halaman pertama / terakhir (dilanjutkan ke pindah bab)
    private var downX = 0f
    private var downY = 0f
    private var vt: VelocityTracker? = null
    private var dragAnim: ValueAnimator? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private fun cancelGestures(e: MotionEvent) {
        val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL; gd.onTouchEvent(c); c.recycle()
    }

    /** Lepas jari: lanjutkan membuka halaman bila sudah cukup jauh (atau dilempar cukup cepat), kalau tidak kembalikan. */
    private fun finishDrag(up: Boolean, vx: Float) {
        val d = dragDir; val tg = dragTarget
        val flick = -vx * d > 500f * dn
        val commit = up && (dragT > 0.33f || (flick && dragT > 0.03f))
        val from = dragT; val to = if (commit) 1f else 0f
        val b0 = curlBlend
        dragAnim = ValueAnimator.ofFloat(from, to).apply {
            duration = (if (flip) 180 + 420 * abs(to - from) else 120 + 260 * abs(to - from)).toLong(); interpolator = DecelerateInterpolator(if (flip) 1.3f else 1f)
            addUpdateListener { dragT = it.animatedValue as Float; curlBlend = b0 * (1f - it.animatedFraction); invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    dragAnim = null; curlBlend = 0f
                    if (commit) { page = tg; dragDir = 0; dragT = 0f; invalidate(); onTurn?.invoke(d) }
                    else { dragDir = 0; dragT = 0f; invalidate() }
                }
            })
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragAnim?.end(); animator?.end()   // animasi sebelumnya diselesaikan seketika
                downX = e.x; downY = e.y; dragDir = 0; edgeDir = 0
                curlAnchorBottom = e.y > height / 2f
                vt?.recycle(); vt = VelocityTracker.obtain(); vt?.addMovement(e)
                gd.onTouchEvent(e)
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.x - downX
                if (dragDir == 0 && edgeDir == 0) {
                    if (abs(dx) > slop * 1.5f && abs(dx) > abs(e.y - downY) * 1.2f) {
                        val d = if (dx < 0) 1 else -1
                        val tg = page + d
                        cancelGestures(e)   // ketuk / lempar biasa tidak boleh ikut terpicu
                        if (tg in 0 until pageCount()) { dragDir = d; dragTarget = tg; dragT = 0f; curlTilt = 0f; curlPy = height / 2f; curlBlend = 1f } else edgeDir = d
                    } else gd.onTouchEvent(e)
                }
                if (dragDir != 0) {
                    dragT = ((if (dragDir > 0) -dx else dx) / width).coerceIn(0f, 1f)
                    followFinger(e.x, e.y)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (dragDir != 0) finishDrag(up, vx)
                else if (edgeDir != 0) {
                    val dx = e.x - downX
                    if (up && (abs(dx) > width * 0.2f || -vx * edgeDir > 500f * dn)) onEdge?.invoke(edgeDir)
                    edgeDir = 0
                } else gd.onTouchEvent(e)
            }
            else -> if (dragDir == 0 && edgeDir == 0) gd.onTouchEvent(e)
        }
        return true
    }
}
