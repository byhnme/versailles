package com.example.fileviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.widget.ImageView
import kotlin.math.cos

/**
 * Ikon loading berputar (busur yang memanjang dan memendek sambil berputar, seperti indikator M3) sebagai pengganti teks "Memuat…".
 * Animasi berhenti sendiri bila drawable sudah tidak dipasang di view mana pun.
 */
class SpinnerDrawable(c: Int, private val size: Int) : Drawable(), Animatable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = c }
    private val rect = RectF()
    private var t = 0f
    private var running = false
    private var t0 = 0L

    // Digerakkan Choreographer dan jam sistem, bukan ValueAnimator: ValueAnimator ikut "skala durasi animator" sistem, jadi saat animasi
    // dimatikan (hemat baterai / opsi pengembang) ikon macet diam. Cara ini tetap berputar apa pun pengaturan animasi perangkat.
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (callback == null) { running = false; return }   // sudah tidak dipasang di view mana pun
            t = ((SystemClock.uptimeMillis() - t0) % PERIOD).toFloat() / PERIOD
            invalidateSelf()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val sw = b.width() * 0.11f
        paint.strokeWidth = sw
        rect.set(b.left + sw / 2, b.top + sw / 2, b.right - sw / 2, b.bottom - sw / 2)
        val sweep = 40f + 220f * (0.5f - 0.5f * cos(2.0 * Math.PI * t).toFloat())
        canvas.drawArc(rect, t * 720f - 90f, sweep, false, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = size
    override fun getIntrinsicHeight(): Int = size
    override fun start() {
        if (running) return
        running = true; t0 = SystemClock.uptimeMillis() - (t * PERIOD).toLong()
        Choreographer.getInstance().postFrameCallback(frame)
    }
    override fun stop() { running = false; Choreographer.getInstance().removeFrameCallback(frame) }
    override fun isRunning(): Boolean = running

    private companion object { const val PERIOD = 1400L }
}

/** View berisi ikon loading berputar; animasi jalan selama view terpasang di layar. Atur layoutParams-nya di pemanggil. */
fun spinnerImage(ctx: Context, color: Int, sizePx: Int): ImageView {
    val sp = SpinnerDrawable(color, sizePx)
    return ImageView(ctx).apply {
        setImageDrawable(sp)
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { sp.start() }
            override fun onViewDetachedFromWindow(v: View) { sp.stop() }
        })
    }
}

/**
 * Layar teks (info / pesan galat) yang juga bisa menampilkan ikon loading tepat di tengah seluruh layar.
 * Drawable "atas" milik TextView selalu menempel di tepi atas, jadi ikon digambar sendiri di sini.
 */
class InfoView(ctx: Context) : android.widget.TextView(ctx) {
    var spinner: SpinnerDrawable? = null
        set(v) { field?.callback = null; field = v; v?.callback = this; invalidate() }

    override fun verifyDrawable(who: Drawable): Boolean = who === spinner || super.verifyDrawable(who)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sp = spinner ?: return
        val sz = sp.intrinsicWidth
        val l = (width - sz) / 2; val t = (height - sz) / 2
        sp.setBounds(l, t, l + sz, t + sz); sp.draw(canvas)
    }
}
