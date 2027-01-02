package com.example.fileviewer

import android.app.Activity
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Penampil gambar layar penuh: latar buram dari gambarnya sendiri, persen zoom di atas,
 * tombol bulat di bawah (tutup, simpan, perbesar, perkecil, pas layar) di bawah keterangan gambar (alt).
 * Dipakai untuk gambar di dalam isi cerita dan sampul.
 */
object ImageViewer {
    fun show(act: Activity, src: Bitmap, caption: String?, onSave: (() -> Unit)?) {
        val dens = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * dens + 0.5f).toInt()
        val shown = flatten(src)
        val d = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        d.window?.setWindowAnimations(0)

        // latar: gambar yang sama, diperkecil lalu direntangkan (buram); Android 12+ ditambah blur asli
        val backdrop = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(tiny(shown))
            if (Build.VERSION.SDK_INT >= 31) setRenderEffect(RenderEffect.createBlurEffect(48f, 48f, Shader.TileMode.CLAMP))
        }
        val dim = View(act).apply { setBackgroundColor(0x66000000) }
        val z = ZoomImageView(act).apply { setImageBitmap(shown) }

        var closing = false
        lateinit var vroot: FrameLayout
        fun close() {
            if (closing) return
            closing = true
            vroot.animate().alpha(0f).setDuration(200).setInterpolator(PathInterpolator(0.4f, 0f, 1f, 1f)).withEndAction { d.dismiss() }.start()
        }

        fun round(kind: Int, act2: () -> Unit) = FrameLayout(act).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE6262626.toInt()) }
            addView(Glyph(act, kind), FrameLayout.LayoutParams(-1, -1))
            setOnClickListener { act2() }
            isClickable = true
        }

        val pct = TextView(act).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); gravity = Gravity.CENTER
            setPadding(dp(20), dp(9), dp(20), dp(9))
            background = GradientDrawable().apply { setColor(0xE6262626.toInt()); cornerRadius = dp(22).toFloat() }
            text = "100%"
        }
        z.onZoom = { pct.text = "$it%" }
        z.onTapOutside = { close() }

        val col = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            fun add(b: View) = addView(b, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(8); rightMargin = dp(8) })
            add(round(0) { close() })
            if (onSave != null) add(round(1) { onSave() })
            add(round(3) { z.zoomStep(1f / 1.4f) })   // minus di kiri
            add(round(2) { z.zoomStep(1.4f) })        // plus di kanan minus
            add(round(4) { z.fit() })
        }

        val root = FrameLayout(act).apply {
            setBackgroundColor(0xFF6B6B6B.toInt())
            addView(backdrop, FrameLayout.LayoutParams(-1, -1))
            addView(dim, FrameLayout.LayoutParams(-1, -1))
            addView(z, FrameLayout.LayoutParams(-1, -1))
            addView(pct, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(40) })
            val cap = caption?.trim().orEmpty()
            val bottom = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                if (cap.isNotEmpty()) {
                    addView(TextView(act).apply {
                        text = cap; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); gravity = Gravity.CENTER
                        setPadding(dp(18), dp(14), dp(18), dp(14))
                        background = GradientDrawable().apply { setColor(0xE62B2B2B.toInt()); cornerRadius = dp(12).toFloat() }
                    }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), 0, dp(14), dp(14)) })
                }
                addView(col, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(28) })
            }
            addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        vroot = root
        d.setOnKeyListener { _, k, e -> if (k == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) close(); true } else false }
        d.setContentView(root)
        root.alpha = 0f
        d.show(); Lang.watchDialog(d)
        root.animate().alpha(1f).setDuration(280).setInterpolator(PathInterpolator(0f, 0f, 0.2f, 1f)).start()
    }

    /** Gambar transparan (logo, ikon) diletakkan di atas putih supaya terbaca di latar abu-abu. */
    private fun flatten(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        return try {
            val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(o); c.drawColor(Color.WHITE); c.drawBitmap(b, 0f, 0f, null)
            o
        } catch (t: Throwable) { b }
    }

    private fun tiny(b: Bitmap): Bitmap {
        val w = 32
        val h = (w.toFloat() * b.height / b.width.coerceAtLeast(1)).toInt().coerceIn(8, 96)
        return try { Bitmap.createScaledBitmap(b, w, h, true) } catch (t: Throwable) { b }
    }

    /** Simpan bitmap ke galeri (Pictures/FileViewer); Android 10 ke atas. */
    fun saveBitmap(ctx: Context, b: Bitmap, baseName: String) {
        if (Build.VERSION.SDK_INT < 29) { Toast.makeText(ctx, "Menyimpan gambar butuh Android 10 ke atas", Toast.LENGTH_LONG).show(); return }
        try {
            val name = baseName.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60).ifBlank { "gambar" } + "-" + (System.currentTimeMillis() % 1000000) + ".jpg"
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FileViewer")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val u = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: throw java.io.IOException(Lang.t("insert gagal", "insert failed"))
            ctx.contentResolver.openOutputStream(u)?.use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: throw java.io.IOException(Lang.t("tulis gagal", "write failed"))
            cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0)
            ctx.contentResolver.update(u, cv, null, null)
            Toast.makeText(ctx, "Gambar tersimpan di Pictures/FileViewer", Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(ctx, "Gagal menyimpan gambar: " + (t.message ?: t.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }
}

/** Ikon garis untuk tombol bulat: 0 tutup, 1 simpan, 2 plus, 3 minus, 4 pas layar. */
private class Glyph(ctx: Context, private val kind: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val cx = w / 2f; val cy = height / 2f
        val r = w * 0.2f
        p.strokeWidth = w * 0.06f
        when (kind) {
            0 -> { c.drawLine(cx - r, cy - r, cx + r, cy + r, p); c.drawLine(cx + r, cy - r, cx - r, cy + r, p) }
            1 -> {
                c.drawLine(cx, cy - r * 1.1f, cx, cy + r * 0.5f, p)
                c.drawLine(cx - r * 0.75f, cy - r * 0.2f, cx, cy + r * 0.55f, p)
                c.drawLine(cx + r * 0.75f, cy - r * 0.2f, cx, cy + r * 0.55f, p)
                val tray = Path().apply {
                    moveTo(cx - r * 1.15f, cy + r * 0.3f); lineTo(cx - r * 1.15f, cy + r * 1.15f)
                    lineTo(cx + r * 1.15f, cy + r * 1.15f); lineTo(cx + r * 1.15f, cy + r * 0.3f)
                }
                c.drawPath(tray, p)
            }
            2 -> { c.drawLine(cx - r, cy, cx + r, cy, p); c.drawLine(cx, cy - r, cx, cy + r, p) }
            3 -> c.drawLine(cx - r, cy, cx + r, cy, p)
            else -> for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                val ex = cx + sx * r * 1.05f; val ey = cy + sy * r * 1.05f
                c.drawLine(cx + sx * r * 0.2f, cy + sy * r * 0.2f, ex, ey, p)
                c.drawLine(ex, ey, cx + sx * r * 0.4f, ey, p)
                c.drawLine(ex, ey, ex, cy + sy * r * 0.4f, p)
            }
        }
    }
}
