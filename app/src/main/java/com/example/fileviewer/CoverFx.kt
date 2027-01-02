package com.example.fileviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.widget.ImageView

/**
 * Efek sampul skeumorfik: sampul terlihat seperti buku sungguhan (punggung buku dengan alur engsel di kiri, kilau di permukaan,
 * tepi halaman yang melengkung di kanan, garis tepi tipis, dan bayangan). Hanya lapisan gambar di atas sampul; bitmap sampulnya tidak diubah.
 * Bisa dimatikan lewat dialog "Tampilan rak buku".
 */
object CoverFx {
    fun enabled(ctx: Context): Boolean = ctx.getSharedPreferences("s", 0).getBoolean("coverFx", true)
    fun setEnabled(ctx: Context, on: Boolean) { ctx.getSharedPreferences("s", 0).edit().putBoolean("coverFx", on).apply() }

    /** Pasang (atau lepas) efek pada [iv] yang sudah berisi sampul, sesuai pengaturan. */
    fun style(iv: ImageView) {
        val dn = iv.resources.displayMetrics.density
        if (enabled(iv.context)) {
            Ed.clip(iv, 4f)
            iv.foreground = BookDrawable(dn)
            iv.elevation = 3f * dn
        } else {
            Ed.clip(iv, 12f)
            iv.foreground = null
            iv.elevation = 0f
        }
    }

    class BookDrawable(private val dn: Float) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var w = 0
        private var h = 0
        private var spineW = 0f
        private var spine: LinearGradient? = null
        private var gloss: LinearGradient? = null
        private var edge: LinearGradient? = null
        private var edgeW = 0f

        override fun onBoundsChange(b: Rect) {
            w = b.width(); h = b.height()
            if (w <= 0 || h <= 0) return
            spineW = maxOf(w * 0.09f, 6f * dn)
            spine = LinearGradient(0f, 0f, spineW, 0f, intArrayOf(0x66000000, 0x1A000000, 0x00000000), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            gloss = LinearGradient(0f, 0f, w * 0.9f, h * 0.55f, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            edgeW = maxOf(w * 0.035f, 2f * dn)
            edge = LinearGradient(w - edgeW, 0f, w.toFloat(), 0f, 0x00000000, 0x33000000, Shader.TileMode.CLAMP)
        }

        override fun draw(c: Canvas) {
            if (w <= 0 || h <= 0) return
            val b = bounds
            val wf = w.toFloat(); val hf = h.toFloat()
            c.save(); c.translate(b.left.toFloat(), b.top.toFloat())
            p.reset(); p.isAntiAlias = true
            // punggung buku: bayangan gelap yang memudar ke kanan
            p.shader = spine; c.drawRect(0f, 0f, spineW, hf, p)
            // alur engsel: garis gelap tipis, lalu garis terang tepat di sebelahnya
            p.shader = null
            val line = maxOf(1f, 0.8f * dn)
            val gx = spineW * 0.62f
            p.color = 0x40000000; c.drawRect(gx, 0f, gx + line, hf, p)
            p.color = 0x38FFFFFF; c.drawRect(gx + line, 0f, gx + 2f * line, hf, p)
            // kilau diagonal di permukaan sampul
            p.shader = gloss; c.drawRect(0f, 0f, wf, hf, p)
            // tepi kanan melengkung (tumpukan halaman)
            p.shader = edge; c.drawRect(wf - edgeW, 0f, wf, hf, p)
            // garis tepi tipis
            p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = line; p.color = 0x33000000
            c.drawRect(line / 2f, line / 2f, wf - line / 2f, hf - line / 2f, p)
            c.restore()
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
