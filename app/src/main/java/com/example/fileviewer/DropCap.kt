package com.example.fileviewer

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import android.widget.TextView

/** Menyembunyikan huruf asli (tetap ada di teks, jadi simpan/cari/salin tidak berubah). */
class DropCapHide : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return 0
    }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {}
}

/** Huruf awal setinggi dua baris di tepi kiri paragraf; ukurannya mengikuti pengaturan teks pembaca. */
class DropCap(private val letter: String, private val view: () -> TextView) :
    LeadingMarginSpan.LeadingMarginSpan2, LineHeightSpan {

    private fun lineHeight(): Int = view().let { it.paint.getFontMetricsInt(null) + it.lineSpacingExtra.toInt() }

    private fun capPaint(): Paint {
        val v = view()
        val p = Paint(v.paint)
        val capRatio = 0.71f
        p.textSize = (lineHeight() + v.paint.textSize * capRatio) / capRatio
        return p
    }

    override fun getLeadingMarginLineCount(): Int = 2

    override fun getLeadingMargin(first: Boolean): Int =
        if (first) (capPaint().measureText(letter) + view().paint.textSize * 0.25f).toInt() else 0

    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
                                   text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {
        if ((text as Spanned).getSpanStart(this) != start) return
        val cap = capPaint()
        cap.color = p.color
        c.drawText(letter, x.toFloat(), (baseline + lineHeight()).toFloat(), cap)
    }

    // Paragraf yang cuma satu baris diberi ruang ekstra supaya hurufnya tidak menimpa paragraf berikutnya
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) {
        val s = text as Spanned
        if (start == s.getSpanStart(this) && end >= s.getSpanEnd(this)) {
            val extra = lineHeight()
            fm.descent += extra
            fm.bottom += extra
        }
    }
}
