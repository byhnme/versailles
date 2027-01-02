package com.example.fileviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView

/**
 * Semua ikon aplikasi lewat satu pintu ini (layar utama, dialog, dan Alat EPUB):
 * bila paket ikon (Iconify) dipilih, ikonnya dipakai; bila paket tidak punya ikon itu, dipakai ikon bawaan.
 */
object AppIcons {
    val IC: Map<String, String> = mapOf(
        "gesture" to "M9 11V5a1.5 1.5 0 0 1 3 0v5l5 1.5a2 2 0 0 1 1.4 2.3L17.500 20H11l-5-6a1.5 1.5 0 0 1 2.2-2z",
        "layout" to "M3 4h18v16H3z M3 9h18 M9 9v11",
        "queue" to "M4 6h10 M4 12h10 M4 18h7 M18 9v10 M15 16l3 3 3-3",
        "default_web" to "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z M8 12l3 3 5-6",
        "filter_sync" to "M3 5h14l-5 6v7l-4-2v-5z M16 17a3 3 0 1 0 6 0 M22 14v3h-3",
        "restore_tab" to "M3 8h18v12H3z M3 8V4h8v4 M15 14H9 M12 11l-3 3 3 3",
        "img_view" to "M3 5h18v14H3z M3 16l5-5 4 4 3-3 6 6",
        "img_save" to "M4 3h13v9 M4 3v14h8 M4 13l4-4 4 4 M18 13v8 M15 18l3 3 3-3",
        "ads_allow" to "M4 5h16v14H4z M8 12l3 3 5-6",
        "incognito" to "M3 10h18 M6 10l2-6h8l2 6 M7 17a2.5 2.5 0 1 0 0 .01 M17 17a2.5 2.5 0 1 0 0 .01 M9.5 17h5",
        "gear" to "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z M10.5 3h3l.5 2.5 2 1.2 2.4-.9 1.5 2.6-2 1.7v2.4l2 1.7-1.5 2.6-2.4-.9-2 1.2-.5 2.5h-3l-.5-2.5-2-1.2-2.4.9-1.5-2.6 2-1.7V9.9l-2-1.7 1.5-2.6 2.4.9 2-1.2z",
        "shield" to "M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z M8.5 12l2.5 2.5 4.5-5",
        "monitor" to "M3 4h18v12H3z M8 20h8 M12 16v4",
        "phone" to "M7 2h10a1 1 0 0 1 1 1v18a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1z M11 18h2",
        "phone_land" to "M3 6h18a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z M18 11v2",
        "shield_off" to "M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z M3 3l18 18",
        "bolt_off" to "M13 3L5 13h6l-1 8 8-11h-6z M3 3l18 18",
        "incognito_off" to "M3 10h18 M6 10l2-6h8l2 6 M7 17a2.5 2.5 0 1 0 0 .01 M17 17a2.5 2.5 0 1 0 0 .01 M9.5 17h5 M3 3l18 18",
        "code" to "M8 7l-5 5 5 5 M16 7l5 5-5 5",
        "bolt" to "M13 3L5 13h6l-1 8 8-11h-6z",
        "cookie" to "M12 3a9 9 0 1 0 9 9 3 3 0 0 1-4-3 3 3 0 0 1-3-4z M9 9v.01 M8 14v.01 M14 15v.01",
        "backup" to "M12 15V4 M8 8l4-4 4 4 M4 16v4h16v-4",
        "expand" to "M4 9V4h5 M15 4h5v5 M20 15v5h-5 M9 20H4v-5",
        "speed" to "M4 18a9 9 0 1 1 16 0 M12 14l4-5 M11 14a1 1 0 1 0 2 0 1 1 0 0 0-2 0",
        "fit" to "M4 9V5h4 M16 5h4v4 M20 15v4h-4 M8 19H4v-4",
        "pip" to "M3 5h18v14H3z M12 12h6v4h-6z",
        "lock" to "M6 11h12v9H6z M8 11V8a4 4 0 0 1 8 0v3",
        "unlock" to "M6 11h12v9H6z M8 11V8a4 4 0 0 1 7.5-2",
        "rotate" to "M8 3h8a1 1 0 0 1 1 1v9 M4 12a8 8 0 0 0 8 8 M9 17l3 3-3 3",
        "save" to "M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z M17 21v-8H7v8 M7 3v5h8",
        "edit" to "M12 20h9 M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z",
        "save_as" to "M10 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v2 M7 3v5h8 M13 21v-3l6-6 3 3-6 6z",
        "eye" to "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z",
        "more" to "M12 5v.01 M12 12v.01 M12 19v.01",
        "star" to "M12 2l3.1 6.3 6.9 1-5 4.9 1.2 6.8L12 17.8 5.8 21l1.2-6.8-5-4.9 6.9-1z",
        "search" to "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14z M21 21l-4.3-4.3",
        "undo" to "M3 7v6h6 M21 17a9 9 0 0 0-15-6.7L3 13",
        "redo" to "M21 7v6h-6 M3 17a9 9 0 0 1 15-6.7L21 13",
        "image" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z M8.5 8.5v.01 M21 15l-5-5L5 21",
        "type" to "M4 7V4h16v3 M9 20h6 M12 4v16",
        "file" to "M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z M14 3v5h5",
        "folder" to "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
        "plus" to "M12 5v14 M5 12h14",
        "merge" to "M6 3v5a5 5 0 0 0 5 5h2a5 5 0 0 1 5 5v3 M18 3v5a5 5 0 0 1-5 5 M9 18l3 3 3-3",
        "download" to "M12 3v12 M7 10l5 5 5-5 M4 21h16",
        "layers" to "M12 3l9 5-9 5-9-5z M3 13l9 5 9-5 M3 17.5l9 5 9-5",
        "grid" to "M4 4h6.5v6.5H4z M13.5 4H20v6.5h-6.5z M4 13.5h6.5V20H4z M13.5 13.5H20V20h-6.5z",
        "list" to "M9 6h12 M9 12h12 M9 18h12 M4 6v.01 M4 12v.01 M4 18v.01",
        "close" to "M18 6L6 18 M6 6l12 12",
        "copy" to "M9 9h11v11H9z M5 15H4V4h11v1",
        "chev_l" to "M15 18l-6-6 6-6",
        "chev_r" to "M9 18l6-6-6-6",
        "circle_l" to "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20z M17 12H7 M11 8l-4 4 4 4",
        "circle_r" to "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20z M7 12h10 M13 8l4 4-4 4",
        "chev_u" to "M18 15l-6-6-6 6",
        "chev_d" to "M6 9l6 6 6-6",
        "menu" to "M4 6h16 M4 12h16 M4 18h16",
        "volume" to "M11 5 6 9H2v6h4l5 4z M15.5 8.5a5 5 0 0 1 0 7 M19 5a10 10 0 0 1 0 14",
        "play" to "M7 4l13 8-13 8z",
        "pause" to "M8 5v14 M16 5v14",
        "skip_prev" to "M19 20 9 12l10-8z M5 19V5",
        "skip_next" to "M5 4l10 8-10 8z M19 5v14",
        "bookmark" to "M19 21l-7-5-7 5V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z",
        "highlight" to "M9 11l-6 6v3h9l3-3 M22 12l-4.6 4.6a2 2 0 0 1-2.8 0l-5.2-5.2a2 2 0 0 1 0-2.8L14 4",
        "drag" to "M9 5v.01 M9 12v.01 M9 19v.01 M15 5v.01 M15 12v.01 M15 19v.01",
        "refresh" to "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8 M21 3v5h-5 M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16 M8 16H3v5",
        "check" to "M20 6L9 17l-5-5",
        "select_all" to "M3 5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z M8 12l3 3 5-6",
        "chart" to "M18 20V10 M12 20V4 M6 20v-6",
        "history" to "M3 12a9 9 0 1 0 3-6.7L3 8 M3 3v5h5 M12 7v5l3 2",
        "trash" to "M3 6h18 M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6 M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2 M10 11v6 M14 11v6",
        "align_l" to "M21 6H3 M15 12H3 M17 18H3",
        "align_c" to "M21 6H3 M17 12H7 M19 18H5",
        "align_r" to "M21 6H3 M21 12H9 M21 18H7",
        "align_j" to "M3 6h18 M3 12h18 M3 18h18",
        "info" to "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z M12 11v5 M12 8v.01",
        "globe" to "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z M3 12h18 M12 3a14 14 0 0 1 0 18 M12 3a14 14 0 0 0 0 18",
        "mute" to "M4 9v6h4l5 4V5L8 9z M17 9l5 6 M22 9l-5 6",
        "music" to "M9 18V5l11-2v13 M6 21a3 3 0 1 0 0-6 3 3 0 0 0 0 6z M17 19a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
        "subtitle" to "M3 5h18v14H3z M7 14h4 M14 14h3 M7 11h2 M12 11h5",
        "fullscreen" to "M4 9V4h5 M15 4h5v5 M20 15v5h-5 M9 20H4v-5",
        "sun" to "M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z M12 2v3 M12 19v3 M2 12h3 M19 12h3 M5 5l2 2 M17 17l2 2 M19 5l-2 2 M7 17l-2 2",
        "upload" to "M12 16V4 M7 9l5-5 5 5 M4 15v4a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-4",
        "reader" to "M2 15a4 4 0 1 0 8 0a4 4 0 1 0-8 0 M14 15a4 4 0 1 0 8 0a4 4 0 1 0-8 0 M10 15a2 2 0 0 1 4 0 M2.5 13 5 7c.7-1.3 1.4-2 3-2 M21.5 13 19 7c-.7-1.3-1.5-2-3-2",
        "book" to "M4 19.5A2.5 2.5 0 0 1 6.5 17H20 M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z",
        "home" to "M3 11l9-8 9 8 M5 10v10h14V10"
    )

    class PathIcon(d: String, private val fill: Boolean, private val sw: Float, var col: Int) : Drawable() {
        private val path = androidx.core.graphics.PathParser.createPathFromPathData(d)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }   // ujung bulat gaya M3
        override fun draw(c: Canvas) {
            val pa = path ?: return
            val k = bounds.width() / 24f * AppIcons.scale
            val off = bounds.width() * (1f - AppIcons.scale) / 2f
            c.save(); c.translate(bounds.left + off, bounds.top + (bounds.height() - bounds.width() * AppIcons.scale) / 2f); c.scale(k, k)
            p.color = col; p.strokeWidth = sw; p.style = if (fill) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
            c.drawPath(pa, p); c.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        override fun getIntrinsicWidth() = 96
        override fun getIntrinsicHeight() = 96
    }

    /** Skala ukuran semua ikon aplikasi di dalam kotak ikonnya; bisa diatur pengguna di "Teks & tampilan". Standar 88%. */
    var scale = 0.8f

    private val DOTS = setOf("more", "drag")

    /** Ikon bernama [name] (akhiran "_fill" = terisi) dari paket aktif, atau ikon bawaan. */
    fun drawable(ctx: Context, name: String, col: Int): Drawable {
        val base = name.removeSuffix("_fill")
        val fill = name.endsWith("_fill")
        var m = IconPacks.model(ctx, base)
        if (m != null) {
            var dim = false
            // paket bergaya isi: bintang "tidak aktif" pakai varian garis tepi, atau dipudarkan bila tidak ada
            if (base == "star" && !fill && !m.hasStroke) { val off = IconPacks.model(ctx, "star_off"); if (off != null) m = off else dim = true }
            return IconPacks.SvgIcon(m, col, fill, dim)
        }
        return PathIcon(IC[base] ?: "", fill, if (base in DOTS) 3f else 1.5f, col)
    }

    fun colorOf(d: Drawable?): Int? = (d as? PathIcon)?.col ?: (d as? IconPacks.SvgIcon)?.col

    fun setColor(d: Drawable?, c: Int) {
        (d as? PathIcon)?.let { it.col = c; it.invalidateSelf() }
        (d as? IconPacks.SvgIcon)?.let { it.col = c; it.invalidateSelf() }
    }

    fun set(ctx: Context, v: ImageView, name: String, col: Int) {
        v.setTag(R.id.icon_name, name)
        v.setImageDrawable(drawable(ctx, name, col))
    }

    /** Ikon kecil di samping teks (tombol/judul berisi teks). [right] = di kanan teks. */
    fun withIcon(ctx: Context, tv: TextView, name: String, col: Int, sizeDp: Int = 18, gapDp: Int = 8, right: Boolean = false) {
        val dn = ctx.resources.displayMetrics.density
        val d = drawable(ctx, name, col)
        val s = (sizeDp * dn).toInt()
        d.setBounds(0, 0, s, s)
        tv.setTag(R.id.icon_name, name)
        tv.compoundDrawablePadding = (gapDp * dn).toInt()
        if (right) tv.setCompoundDrawablesRelative(null, null, d, null) else tv.setCompoundDrawablesRelative(d, null, null, null)
    }

    /** Pasang ulang semua ikon di pohon tampilan (setelah paket ikon diganti); sampul buku (bitmap) dilewati. */
    fun refresh(ctx: Context, v: View?, defCol: Int) {
        if (v == null) return
        val n = v.getTag(R.id.icon_name) as? String
        if (v is ImageView && n != null) {
            val d = v.drawable
            if (d is PathIcon || d is IconPacks.SvgIcon) set(ctx, v, n, colorOf(d) ?: defCol)
        }
        if (v is TextView && n != null) {
            val cd = v.compoundDrawablesRelative
            val old = cd.firstOrNull { it is PathIcon || it is IconPacks.SvgIcon }
            if (old != null) {
                val b = old.bounds
                val nd = drawable(ctx, n, colorOf(old) ?: defCol)
                nd.setBounds(0, 0, b.width(), b.height())
                v.setCompoundDrawablesRelative(
                    if (cd[0] === old) nd else cd[0], cd[1], if (cd[2] === old) nd else cd[2], cd[3])
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) refresh(ctx, v.getChildAt(i), defCol)
    }
}
