package com.example.fileviewer

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout

/** Filter cahaya biru: lapisan jingga tipis di atas seluruh layar (termasuk dialog). Mode: 0 mati, 1 selalu, 2 otomatis malam (mengikuti jam malam). */
object NightFilter {
    /**
     * Lapisan kosong ini tidak boleh ikut menentukan ukuran jendela. View biasa yang kosong mengambil seluruh ruang yang ditawarkan
     * (mode AT_MOST), jadi pada dialog yang tingginya mengikuti isi, lapisan yang tampil (filter "Selalu") memanjangkan dialog sampai
     * setinggi layar. Di sini ukurannya 0 kecuali induknya sudah menentukan ukuran pasti; FrameLayout lalu mengukur ulang lapisan
     * match_parent ini sebesar isi dialog.
     */
    private class Overlay(c: Context) : View(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else 0
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0
            setMeasuredDimension(w, h)
        }
    }

    fun mode(c: Context) = c.getSharedPreferences("s", 0).getInt("blueMode", 0)
    fun strength(c: Context) = c.getSharedPreferences("s", 0).getInt("blue", 30).coerceIn(0, 60)

    fun active(c: Context): Boolean = when (mode(c)) {
        1 -> true
        2 -> AppStyle.isNightHour()
        else -> false
    }

    /** Warna lapisan: jingga (255,147,41) dengan alpha sampai 50% pada kekuatan 60%. 0 bila filter tidak aktif. */
    fun color(c: Context): Int {
        if (!active(c)) return 0
        val s = strength(c)
        if (s <= 0) return 0
        return Color.argb((s / 100f * 0.5f * 255).toInt(), 255, 147, 41)
    }

    /** Pasang lapisan ke jendela [w] (tidak menangkap sentuhan). Mengembalikan view-nya supaya bisa disegarkan. */
    fun attach(w: Window, c: Context): View {
        val dv = w.decorView as? ViewGroup
        if (dv != null) for (i in 0 until dv.childCount) dv.getChildAt(i).let { if (it.tag == "nightFilter") { refresh(it); return it } }
        val v = Overlay(c)
        v.tag = "nightFilter"
        v.isClickable = false; v.isFocusable = false
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        dv?.addView(v, FrameLayout.LayoutParams(-1, -1))
        refresh(v)
        return v
    }

    /** Segarkan lapisan di jendela [w] (mis. dialog yang sedang tampil) bila ada. */
    fun refreshWindow(w: Window?) {
        val dv = w?.decorView as? ViewGroup ?: return
        for (i in 0 until dv.childCount) dv.getChildAt(i).let { if (it.tag == "nightFilter") refresh(it) }
    }

    fun refresh(v: View) {
        val col = color(v.context)
        v.setBackgroundColor(col)
        v.visibility = if (col == 0) View.GONE else View.VISIBLE
    }
}
