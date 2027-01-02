package com.example.fileviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** Warna grafik statistik; diambil dari skema warna aplikasi supaya mengikuti tema. */
class ChartColors(
    val bar: Int, val barToday: Int, val track: Int, val label: Int, val value: Int, val goal: Int
)

/**
 * Grafik batang 7 hari terakhir (menit membaca per hari). Hari ini diberi warna tegas, garis putus-putus
 * menandai target harian bila diatur.
 */
class WeekBarsView(ctx: Context, private val colors: ChartColors) : View(ctx) {
    private var minutes = IntArray(7)      // dari 6 hari lalu sampai hari ini
    private var labels = Array(7) { "" }
    private var goalMin = 0
    private val dn = resources.displayMetrics.density
    private val sd = resources.displayMetrics.scaledDensity
    private val barP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 11f * sd; color = colors.label }
    private val valueP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 11f * sd; color = colors.value }
    private val goalP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.goal; style = Paint.Style.STROKE; strokeWidth = 1.5f * dn
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f * dn, 4f * dn), 0f)
    }
    private val rect = RectF()
    private val goalPath = Path()

    fun set(minutesPerDay: IntArray, dayLabels: Array<String>, goal: Int) {
        minutes = minutesPerDay; labels = dayLabels; goalMin = goal
        contentDescription = "Grafik waktu baca 7 hari terakhir"
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, w), (150 * dn).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val labelH = 20f * dn; val topPad = 18f * dn
        val chartH = h - labelH - topPad
        if (chartH <= 0f) return
        val n = minutes.size
        val slot = w / n
        val barW = slot * 0.56f
        val maxV = maxOf(minutes.maxOrNull() ?: 0, goalMin, 10).toFloat()
        val base = topPad + chartH
        val r = 6f * dn
        trackP.color = colors.track
        for (i in 0 until n) {
            val cx = slot * i + slot / 2f
            // jalur latar (tinggi penuh) supaya hari kosong tetap terlihat
            rect.set(cx - barW / 2f, topPad, cx + barW / 2f, base)
            c.drawRoundRect(rect, r, r, trackP)
            val v = minutes[i]
            if (v > 0) {
                val bh = (v / maxV * chartH).coerceAtLeast(r * 1.2f)
                barP.color = if (i == n - 1) colors.barToday else colors.bar
                rect.set(cx - barW / 2f, base - bh, cx + barW / 2f, base)
                c.drawRoundRect(rect, r, r, barP)
                c.drawText(v.toString(), cx, base - bh - 4f * dn, valueP)
            }
            val lp = labelP
            lp.isFakeBoldText = i == n - 1
            c.drawText(labels.getOrElse(i) { "" }, cx, h - 4f * dn, lp)
        }
        if (goalMin > 0) {
            val gy = base - goalMin / maxV * chartH
            goalPath.reset(); goalPath.moveTo(0f, gy); goalPath.lineTo(w, gy)
            c.drawPath(goalPath, goalP)
        }
    }
}

/**
 * Kotak-kotak 28 hari terakhir (4 baris x 7 kolom, terlama di kiri atas, hari ini di kanan bawah).
 * Makin lama membaca hari itu, makin pekat; hari tanpa membaca abu-abu polos.
 */
class StreakGridView(ctx: Context, private val colors: ChartColors) : View(ctx) {
    private var secs = IntArray(28)        // indeks 0 = 27 hari lalu, 27 = hari ini
    private val dn = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dn }
    private val rect = RectF()
    private val cols = 7
    private val gap = 6f * dn

    fun set(secPerDay: IntArray) {
        secs = secPerDay
        contentDescription = "Kalender membaca 28 hari terakhir"
        invalidate()
    }

    private fun cell(): Float = (width - gap * (cols - 1)) / cols

    override fun onMeasure(w: Int, h: Int) {
        val ww = getDefaultSize(suggestedMinimumWidth, w)
        val cs = (ww - gap * (cols - 1)) / cols
        val rows = (secs.size + cols - 1) / cols
        setMeasuredDimension(ww, (cs * rows + gap * (rows - 1)).toInt())
    }

    override fun onDraw(c: Canvas) {
        val cs = cell()
        if (cs <= 0f) return
        val r = cs * 0.28f
        for (i in secs.indices) {
            val row = i / cols; val col = i % cols
            val x = col * (cs + gap); val y = row * (cs + gap)
            rect.set(x, y, x + cs, y + cs)
            val s = secs[i]
            if (s >= ReadStats.STREAK_MIN_SEC) {
                val m = s / 60
                val a = when { m >= 60 -> 1f; m >= 30 -> 0.8f; m >= 10 -> 0.6f; else -> 0.4f }
                p.color = colors.bar; p.alpha = (255 * a).toInt()
            } else { p.color = colors.track; p.alpha = 255 }
            c.drawRoundRect(rect, r, r, p)
            if (i == secs.size - 1) {
                ring.color = colors.barToday
                val inset = ring.strokeWidth / 2f
                rect.inset(inset, inset)
                c.drawRoundRect(rect, r, r, ring)
            }
        }
        p.alpha = 255
    }
}
