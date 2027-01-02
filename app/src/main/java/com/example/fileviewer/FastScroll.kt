package com.example.fileviewer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.ListView
import android.widget.ScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Pegangan scroll cepat yang digambar sendiri di tepi kanan: muncul saat isi digulir, memudar setelah diam,
 * dan bisa diseret untuk melompat jauh. Muncul di semua area yang bisa digulir.
 * Scrollbar bawaan dimatikan oleh tiap view di bawah, jadi tidak pernah ada dua penggulir sekaligus.
 *
 * [frac] = posisi gulir 0..1 (null bila isi pendek, pegangan tidak dipakai); [jump] = lompat ke pecahan 0..1.
 */
class FastThumb(private val v: View, private val frac: () -> Float?, private val jump: (Float) -> Unit) {
    private val dn = v.resources.displayMetrics.density
    private val thumbW = 6f * dn
    private val thumbH = 52f * dn
    private val pad = 10f * dn
    private val hit = 36f * dn
    private val rect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var a = 0f
    private var baseColor = 0
    private var fade: ValueAnimator? = null
    var dragging = false
        private set
    private val hide = Runnable { fadeTo(0f) }

    // ruang yang tertutup bilah di atas/bawah (browser) dan warna tetap (di atas halaman web); bawaan: tidak ada
    var insetTop: () -> Float = { 0f }
    var insetBottom: () -> Float = { 0f }
    var fixedColor = 0

    private fun trackH() = (v.height - insetTop() - insetBottom() - 2 * pad - thumbH).coerceAtLeast(1f)

    private fun fadeTo(t: Float) {
        fade?.cancel()
        fade = ValueAnimator.ofFloat(a, t).apply {
            duration = 260
            addUpdateListener { a = it.animatedValue as Float; v.invalidate() }
            start()
        }
    }

    /** Tampilkan pegangan (dipanggil tiap kali isi bergeser). */
    fun poke() {
        if (frac() == null) { if (a != 0f) { a = 0f; v.invalidate() }; return }
        fade?.cancel()
        val was = a
        // warna dibaca sekali tiap pegangan mulai tampil, bukan tiap frame (membaca SharedPreferences di dalam draw bikin gulir tersendat)
        if (was < 0.01f || baseColor == 0) baseColor = AppStyle.paletteFromPrefs(v.context).s.onSurfaceVariant
        a = 1f
        if (was != 1f) v.invalidate()
        v.removeCallbacks(hide)
        if (!dragging) v.postDelayed(hide, 1600)
    }

    fun draw(c: Canvas, offsetY: Int) {
        if (a <= 0.01f) return
        val f = frac() ?: return
        val w = if (dragging) thumbW * 1.7f else thumbW
        val right = v.width - 3f * dn
        val top = offsetY + insetTop() + pad + trackH() * f
        rect.set(right - w, top, right, top + thumbH)
        if (baseColor == 0) baseColor = AppStyle.paletteFromPrefs(v.context).s.onSurfaceVariant
        paint.color = M3.layer(if (fixedColor != 0) fixedColor else baseColor, 0.72f * a)
        c.drawRoundRect(rect, w / 2f, w / 2f, paint)
    }

    /** Dipanggil dari onInterceptTouchEvent: ambil alih bila jari menyentuh pegangan. */
    fun intercept(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val f = frac() ?: return false
            if (a < 0.1f) return false
            val top = insetTop() + pad + trackH() * f
            if (ev.x >= v.width - hit && ev.y >= top - 14f * dn && ev.y <= top + thumbH + 14f * dn) {
                dragging = true
                v.parent?.requestDisallowInterceptTouchEvent(true)
                fade?.cancel(); a = 1f; v.removeCallbacks(hide); v.invalidate()
                return true
            }
            return false
        }
        return dragging
    }

    /** Dipanggil dari onTouchEvent: true bila sentuhan dipakai untuk menyeret pegangan. */
    fun touch(ev: MotionEvent): Boolean {
        if (!dragging) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                jump(((ev.y - insetTop() - pad - thumbH / 2f) / trackH()).coerceIn(0f, 1f))
                v.invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                v.removeCallbacks(hide); v.postDelayed(hide, 1600)
                v.invalidate()
            }
        }
        return true
    }
}

/** Kekuatan luncur (inersia) setelah jari dilepas: 1 = bawaan Android (menggelincir jauh), lebih kecil = lebih pendek. Ubah di sini untuk semua area gulir. */
object ScrollTune {
    const val FLING = 0.55f
    const val LIST_FRICTION = 1.8f   // pengali gesekan ListView (lebih besar = luncuran lebih pendek)
}

/** ScrollView dengan scroll cepat. Dipakai di beranda, Alat EPUB, menu, dan semua dialog berisi daftar panjang. */
open class FastScrollView(ctx: Context) : ScrollView(ctx) {
    private fun range(): Int {
        val c = getChildAt(0) ?: return 0
        return c.height - (height - paddingTop - paddingBottom)
    }

    private val thumb = FastThumb(this,
        frac = {
            val r = range()
            if (height <= 0 || r <= 8f * resources.displayMetrics.density) null else (scrollY.toFloat() / r).coerceIn(0f, 1f)
        },
        jump = { f -> scrollTo(0, (range().coerceAtLeast(0) * f).toInt()) })

    init { isVerticalScrollBarEnabled = false }

    override fun fling(velocityY: Int) = super.fling((velocityY * ScrollTune.FLING).toInt())

    // pegangan muncul sebentar begitu layar tampil, jadi kelihatan bahwa halaman ini bisa digulir cepat
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post { thumb.poke() } }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt) thumb.poke()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        thumb.draw(canvas, scrollY)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = thumb.intercept(ev) || super.onInterceptTouchEvent(ev)

    override fun onTouchEvent(ev: MotionEvent): Boolean = thumb.touch(ev) || super.onTouchEvent(ev)
}

/** ListView dengan scroll cepat (daftar isi dan daftar panjang lain). */
class FastScrollListView(ctx: Context) : ListView(ctx) {
    private var lastSig = -1L

    private fun visible() = childCount.coerceAtLeast(1)

    private val thumb = FastThumb(this,
        frac = {
            val n = adapter?.count ?: 0
            val vis = visible()
            val c = getChildAt(0)
            if (c == null || height <= 0 || n <= vis) null
            else {
                val part = if (c.height > 0) (-c.top).toFloat() / c.height else 0f
                ((firstVisiblePosition + part) / (n - vis).coerceAtLeast(1)).coerceIn(0f, 1f)
            }
        },
        jump = { f ->
            val n = adapter?.count ?: 0
            val pos = (f * (n - visible()).coerceAtLeast(0)).toInt().coerceIn(0, (n - 1).coerceAtLeast(0))
            setSelectionFromTop(pos, 0)
        })

    init { isVerticalScrollBarEnabled = false; setFriction(android.view.ViewConfiguration.getScrollFriction() * ScrollTune.LIST_FRICTION) }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post { thumb.poke() } }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val sig = firstVisiblePosition * 100000L + (getChildAt(0)?.top ?: 0)
        if (sig != lastSig) { lastSig = sig; thumb.poke() }
        thumb.draw(canvas, 0)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = thumb.intercept(ev) || super.onInterceptTouchEvent(ev)

    override fun onTouchEvent(ev: MotionEvent): Boolean = thumb.touch(ev) || super.onTouchEvent(ev)
}

/** RecyclerView (LinearLayoutManager) dengan scroll cepat. */
class FastScrollRecycler(ctx: Context) : RecyclerView(ctx) {
    private fun lm() = layoutManager as? LinearLayoutManager

    val thumb = FastThumb(this,
        frac = {
            val m = lm()
            val n = adapter?.itemCount ?: 0
            if (m == null || height <= 0 || n == 0) null
            else {
                val first = m.findFirstVisibleItemPosition()
                val vis = (m.findLastVisibleItemPosition() - first + 1).coerceAtLeast(1)
                if (first < 0 || n <= vis) null
                else {
                    val c = m.findViewByPosition(first)
                    val part = if (c != null && c.height > 0) (-c.top).toFloat() / c.height else 0f
                    ((first + part) / (n - vis).coerceAtLeast(1)).coerceIn(0f, 1f)
                }
            }
        },
        jump = { f ->
            val m = lm()
            val n = adapter?.itemCount ?: 0
            if (m != null && n > 0) {
                val vis = (m.findLastVisibleItemPosition() - m.findFirstVisibleItemPosition() + 1).coerceAtLeast(1)
                m.scrollToPositionWithOffset((f * (n - vis).coerceAtLeast(0)).toInt().coerceIn(0, n - 1), 0)
            }
        })

    init {
        isVerticalScrollBarEnabled = false
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { if (dy != 0) thumb.poke() }
        })
    }

    override fun fling(velocityX: Int, velocityY: Int): Boolean =
        super.fling((velocityX * ScrollTune.FLING).toInt(), (velocityY * ScrollTune.FLING).toInt())

    override fun draw(c: Canvas) {
        super.draw(c)
        thumb.draw(c, 0)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = thumb.intercept(e) || super.onInterceptTouchEvent(e)

    override fun onTouchEvent(e: MotionEvent): Boolean = thumb.touch(e) || super.onTouchEvent(e)
}

/** WebView dengan scroll cepat yang sama seperti saat membaca (browser). Mengikuti pilihan "Scroll cepat: Tampil/Sembunyi". */
class FastScrollWebView(ctx: Context) : android.webkit.WebView(ctx) {
    var topHit = false   // jari menarik melewati puncak halaman (untuk tarik-muat-ulang)
    override fun onOverScrolled(x: Int, y: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(x, y, clampedX, clampedY)
        if (clampedY && y <= 0) topHit = true
    }
    private fun range(): Int = computeVerticalScrollRange() - computeVerticalScrollExtent()
    private fun on(): Boolean = context.getSharedPreferences("s", 0).getBoolean("fast", true)

    val thumb = FastThumb(this,
        frac = {
            val r = range()
            if (!on() || height <= 0 || r <= 8f * resources.displayMetrics.density) null else (scrollY.toFloat() / r).coerceIn(0f, 1f)
        },
        jump = { f -> scrollTo(scrollX, (range().coerceAtLeast(0) * f).toInt()) }).apply {
        fixedColor = 0xFF808080.toInt()   // abu-abu: tetap terlihat di halaman terang maupun gelap
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        isVerticalScrollBarEnabled = !on()   // jangan ada dua penggulir
        if (t != oldt) thumb.poke()
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        val save = canvas.save()
        canvas.translate(scrollX.toFloat(), 0f)
        thumb.draw(canvas, scrollY)
        canvas.restoreToCount(save)
    }

    // ditangani sebelum halaman dan pendeteksi ketuk, supaya menyeret pegangan tidak mengetuk tautan atau memunculkan bilah
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (thumb.dragging || (ev.actionMasked == MotionEvent.ACTION_DOWN && thumb.intercept(ev))) {
            thumb.touch(ev)
            return true
        }
        return super.dispatchTouchEvent(ev)
    }
}

/** ScrollView dengan pegangan scroll cepat (dipakai "sumber halaman"). */
class FastScrollTextScroll(ctx: Context) : android.widget.ScrollView(ctx) {
    private fun range() = ((getChildAt(0)?.height ?: 0) - height).coerceAtLeast(0)

    private val thumb = FastThumb(this,
        frac = { val r = range(); if (height <= 0 || r <= 0) null else (scrollY.toFloat() / r).coerceIn(0f, 1f) },
        jump = { f -> scrollTo(0, (range() * f).toInt()) })

    init { isVerticalScrollBarEnabled = false }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt) thumb.poke()
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        thumb.draw(canvas, scrollY)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (thumb.dragging || (ev.actionMasked == MotionEvent.ACTION_DOWN && thumb.intercept(ev))) {
            thumb.touch(ev)
            return true
        }
        return super.dispatchTouchEvent(ev)
    }
}
