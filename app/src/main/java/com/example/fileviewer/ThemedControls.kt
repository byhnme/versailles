package com.example.fileviewer

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.widget.CompoundButton
import android.widget.EditText

/** Kotak centang, tombol radio, dan kolom isian gaya Material Design 3:
 *  checkbox 18dp bersudut 2dp (terisi primary + centang onPrimary), radio 20dp (cincin + titik primary),
 *  kolom isian bergaris (outlined text field) dengan label hint onSurfaceVariant. */
object Themed {
    private class Mark(
        val ctx: android.content.Context, var s: M3.Scheme, val radio: Boolean,
        val px: Int, val gap: Int, val stroke: Float, val dn: Float
    ) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var on = false
        override fun getIntrinsicWidth(): Int = px + gap
        override fun getIntrinsicHeight(): Int = px
        override fun isStateful(): Boolean = true
        override fun onStateChange(state: IntArray): Boolean {
            val c = state.contains(android.R.attr.state_checked)
            if (c == on) return false
            on = c; invalidateSelf(); return true
        }

        override fun draw(c: Canvas) {
            val b = bounds
            val top = b.top + (b.height() - px) / 2f
            val half = stroke / 2f
            val rr = RectF(b.left + half, top + half, b.left + px - half, top + px - half)
            if (radio) {
                p.style = Paint.Style.STROKE; p.strokeWidth = stroke; p.color = if (on) s.primary else s.onSurfaceVariant
                c.drawCircle(rr.centerX(), rr.centerY(), rr.width() / 2f, p)
                if (on) {
                    p.style = Paint.Style.FILL; p.color = s.primary
                    c.drawCircle(rr.centerX(), rr.centerY(), rr.width() * 0.25f, p)
                }
                return
            }
            val rad = 2f * dn
            if (on) {
                p.style = Paint.Style.FILL; p.color = s.primary
                c.drawRoundRect(RectF(b.left.toFloat(), top, (b.left + px).toFloat(), top + px), rad, rad, p)
            } else {
                p.style = Paint.Style.STROKE; p.strokeWidth = stroke; p.color = s.onSurfaceVariant
                c.drawRoundRect(rr, rad, rad, p)
                return
            }
            // centang onPrimary di atas isi primary; mengikuti paket ikon yang dipilih, atau gambar bawaan
            val box = RectF(b.left.toFloat(), top, (b.left + px).toFloat(), top + px)
            val pk = IconPacks.model(ctx, "check")
            if (pk != null) {
                val ic = IconPacks.SvgIcon(pk, s.onPrimary, false, false, true)
                val i2 = box.width() * 0.12f
                ic.setBounds((box.left + i2).toInt(), (box.top + i2).toInt(), (box.right - i2).toInt(), (box.bottom - i2).toInt())
                ic.draw(c)
            } else {
                p.style = Paint.Style.STROKE; p.color = s.onPrimary; p.strokeWidth = px * 0.12f
                p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                val path = Path()
                path.moveTo(box.left + box.width() * 0.24f, box.top + box.height() * 0.52f)
                path.lineTo(box.left + box.width() * 0.43f, box.top + box.height() * 0.70f)
                path.lineTo(box.left + box.width() * 0.76f, box.top + box.height() * 0.32f)
                c.drawPath(path, p)
            }
        }

        override fun setAlpha(alpha: Int) { p.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** Checkbox / radio M3 sebagai baris daftar: state layer onSurface saat ditekan, teks body large. */
    fun style(b: CompoundButton, s: M3.Scheme, radio: Boolean) {
        val d = b.resources.displayMetrics.density
        val px = ((if (radio) 20 else 18) * d).toInt()
        val gap = (16 * d).toInt()
        val st = 2f * d
        b.buttonDrawable = Mark(b.context, s, radio, px, gap, st, d)
        M3.Type.apply(b, M3.Type.R.BodyLarge, s.onSurface)
        Ed.row(b, s)
        b.setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
        b.minHeight = (48 * d).toInt()
        b.gravity = Gravity.CENTER_VERTICAL
    }

    /**
     * Kolom isian / textarea M3 (outlined text field): garis tepi outline 1dp bersudut 4dp, saat fokus garis primary 2dp.
     * Petunjuk (hint) berwarna onSurfaceVariant; kursor dan blok seleksi berwarna primary.
     */
    @Suppress("UNUSED_PARAMETER")
    fun field(e: EditText, pal: AppStyle.Pal, radiusDp: Int = 4, padding: Boolean = true) {
        val d = e.resources.displayMetrics.density
        val s = pal.s
        e.background = Ed.field(s, d)
        e.setTextColor(s.onSurface)
        e.setHintTextColor(s.onSurfaceVariant)
        e.highlightColor = M3.layer(s.primary, 0.30f)
        if (Build.VERSION.SDK_INT >= 29) {
            e.textCursorDrawable = GradientDrawable().apply { setColor(s.primary); setSize((2 * d).toInt().coerceAtLeast(2), (e.textSize * 1.2f).toInt()) }
        }
        if (padding) { e.setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt()) }
    }
}
