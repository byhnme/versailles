package com.example.fileviewer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import kotlin.math.PI
import kotlin.math.sin

/**
 * Baris ikon dengan penanda kapsul yang bergerak seperti cairan (gaya navbar di video acuan):
 * saat ikon ditekan muncul lingkaran redup yang mengecil/membesar; saat dilepas, kapsul penanda
 * melar dari ikon sebelumnya, ujung depan lebih dulu, ujung belakang menyusul, lalu menyatu di ikon yang dituju.
 * Penanda memudar sendiri setelah beberapa detik. Tombol tetap memakai klik aslinya.
 */
class PillBarLayout(ctx: Context) : LinearLayout(ctx) {
    var pillColor: Int = 0xFF000000.toInt()
    var pressColor: Int = 0x22000000

    private var cur: View? = null
    private var prev: View? = null
    private var morph = 1f            // 0..1 perpindahan kapsul
    private var shown = 0f            // 0..1 keterlihatan kapsul
    private var press: View? = null
    private var pressT = 0f           // 0..1 lingkaran tekan
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var morphAnim: ValueAnimator? = null
    private var pressAnim: ValueAnimator? = null
    private var fadeAnim: ValueAnimator? = null
    private val fadeLater = Runnable { fadeOut() }
    private val dens = ctx.resources.displayMetrics.density

    init { setWillNotDraw(false); clipChildren = false }

    /** Daftarkan tombol: sentuhan tidak dikonsumsi, jadi klik tetap jalan. Efek tekan bawaan tombol dimatikan; yang tampil hanya lingkaran tekan dan kapsul penanda bilah ini. */
    fun track(v: View) {
        M3.Shape.quiet[v] = true
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> pressStart(v)
                MotionEvent.ACTION_UP -> { pressEnd(); select(v) }
                MotionEvent.ACTION_CANCEL -> pressEnd()
            }
            false
        }
    }

    private fun pressStart(v: View) {
        press = v
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(pressT, 1f).apply {
            duration = 140
            addUpdateListener { pressT = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun pressEnd() {
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(pressT, 0f).apply {
            duration = 220
            addUpdateListener { pressT = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun select(v: View) {
        removeCallbacks(fadeLater)
        fadeAnim?.cancel()
        if (v === cur && shown > 0.5f) { postDelayed(fadeLater, 2200); return }
        prev = if (shown > 0.05f) cur else null
        cur = v
        morphAnim?.cancel()
        morph = 0f
        val grow = prev == null
        morphAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (grow) 260 else 440
            addUpdateListener {
                morph = it.animatedValue as Float
                if (grow) shown = morph else shown = 1f
                invalidate()
            }
            start()
        }
        postDelayed(fadeLater, 2200)
    }

    private fun fadeOut() {
        fadeAnim = ValueAnimator.ofFloat(shown, 0f).apply {
            duration = 300
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(fadeLater)
        morphAnim?.cancel(); pressAnim?.cancel(); fadeAnim?.cancel()
    }

    private fun pill(v: View, out: RectF): Boolean {
        if (v.visibility != VISIBLE || v.width == 0 || v.parent !== this) return false
        val w = v.width.toFloat(); val h = v.height.toFloat()
        val r = minOf(w * 0.88f, h * 0.76f) / 2f
        val cx = v.left + w / 2f; val cy = v.top + h / 2f
        out.set(cx - r, cy - r, cx + r, cy + r)
        return true
    }

    override fun dispatchDraw(c: Canvas) {
        // lingkaran tekan
        val pv = press
        if (pv != null && pressT > 0.01f) {
            val r = RectF()
            if (pill(pv, r)) {
                val rad = (r.height() / 2f) * (0.7f + 0.3f * pressT)
                paint.color = pressColor
                paint.alpha = (Color_alpha(pressColor) * pressT).toInt().coerceIn(0, 255)
                c.drawCircle(r.centerX(), r.centerY(), rad, paint)
            }
        }
        // kapsul penanda
        val cv = cur
        if (cv != null && shown > 0.01f) {
            val rc = RectF()
            if (pill(cv, rc)) {
                val rp = RectF()
                val pv2 = prev
                val l: Float; val r: Float; var top = rc.top; var bot = rc.bottom
                if (pv2 != null && pill(pv2, rp)) {
                    val t = morph
                    val fast = 1f - (1f - t) * (1f - t) * (1f - t)     // ujung depan: cepat lalu melambat
                    val slow = t * t * t                              // ujung belakang: lambat lalu menyusul
                    val right = rc.centerX() >= rp.centerX()
                    l = lerp(rp.left, rc.left, if (right) slow else fast)
                    r = lerp(rp.right, rc.right, if (right) fast else slow)
                    val squeeze = rc.height() * 0.16f * sin(PI.toFloat() * t)   // tipis di tengah gerak: kesan cairan
                    top += squeeze; bot -= squeeze
                } else {
                    // muncul pertama kali: tumbuh dari titik tengah
                    val s = 0.55f + 0.45f * morph
                    val cx = rc.centerX(); val hw = rc.width() / 2f * s
                    l = cx - hw; r = cx + hw
                    val cy = rc.centerY(); val hh = rc.height() / 2f * s
                    top = cy - hh; bot = cy + hh
                }
                paint.color = pillColor
                paint.alpha = (255 * shown).toInt().coerceIn(0, 255)
                val rad = (bot - top) / 2f
                c.drawRoundRect(l, top, r, bot, rad, rad, paint)
            }
        }
        super.dispatchDraw(c)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun Color_alpha(color: Int) = (color ushr 24) and 0xFF
}
