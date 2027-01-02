package com.example.fileviewer

import android.app.Activity
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Material Design 3 untuk seluruh aplikasi.
 *  - [M3.Scheme]: skema warna M3 (peran warna: primary, secondaryContainer, surfaceContainer*, outline, dst.) untuk tema Terang, Sepia, dan Gelap.
 *  - [M3.Type]: skala tipografi M3 (Roboto): display, headline, title, body, label.
 *  - [M3.Shape]: bentuk komponen M3 (tombol pil, chip 8dp, kartu 12dp, dialog 28dp, kolom isian 4dp) dengan state layer saat ditekan/fokus.
 *  - [Ed]: pintasan untuk memasang komponen M3 ke view (tombol filled/tonal/outlined/text, ikon, chip, kartu, baris daftar,
 *    bilah, slider, progres, tombol dialog, snackbar).
 */
object M3 {
    class Scheme(
        val dark: Boolean,
        val primary: Int, val onPrimary: Int, val primaryContainer: Int, val onPrimaryContainer: Int,
        val secondaryContainer: Int, val onSecondaryContainer: Int,
        val error: Int, val onError: Int, val errorContainer: Int, val onErrorContainer: Int,
        val surface: Int, val onSurface: Int, val onSurfaceVariant: Int,
        val surfaceContainerLowest: Int, val surfaceContainerLow: Int, val surfaceContainer: Int,
        val surfaceContainerHigh: Int, val surfaceContainerHighest: Int,
        val outline: Int, val outlineVariant: Int,
        val inverseSurface: Int, val inverseOnSurface: Int, val inversePrimary: Int
    ) {
        /** Semua peran warna berurutan; dipakai untuk memetakan warna lama -> baru saat tema berganti. */
        val roles: IntArray by lazy {
            intArrayOf(
                surface, onSurface, onSurfaceVariant, primary, onPrimary, primaryContainer, onPrimaryContainer,
                secondaryContainer, onSecondaryContainer, surfaceContainerLowest, surfaceContainerLow, surfaceContainer,
                surfaceContainerHigh, surfaceContainerHighest, outline, outlineVariant, error, onError, errorContainer,
                onErrorContainer, inverseSurface, inverseOnSurface, inversePrimary
            ).map { it or 0xFF000000.toInt() }.toIntArray()
        }

        /** Warna [c] (peran di skema ini) -> peran yang sama di skema [to]; warna asing dibiarkan. */
        fun translate(c: Int, to: Scheme): Int {
            val i = roles.indexOf(c or 0xFF000000.toInt())
            if (i < 0) return c
            return (c and 0xFF000000.toInt()) or (to.roles[i] and 0xFFFFFF)
        }
    }

    private fun h(v: Long) = (0xFF000000L or v).toInt()

    /** Terang: minimalis, dominan abu netral (tanpa rona warna). Merah hanya dipakai untuk kesalahan/bahaya. */
    val light = Scheme(
        false,
        h(0x424242), h(0xFFFFFF), h(0xCFCFCF), h(0x1A1A1A),
        h(0xD9D9D9), h(0x1A1A1A),
        h(0xBA1A1A), h(0xFFFFFF), h(0xFFDAD6), h(0x410002),
        h(0xFAFAFA), h(0x1C1C1C), h(0x5E5E5E),
        h(0xFFFFFF), h(0xF5F5F5), h(0xEFEFEF), h(0xE9E9E9), h(0xE3E3E3),
        h(0x8A8A8A), h(0xD0D0D0),
        h(0x303030), h(0xF2F2F2), h(0xC8C8C8)
    )

    /** Gelap: abu arang, bukan hitam pekat. */
    val dark = Scheme(
        true,
        h(0xE0E0E0), h(0x1E1E1E), h(0x4A4A4A), h(0xF0F0F0),
        h(0x424242), h(0xEDEDED),
        h(0xFFB4AB), h(0x690005), h(0x93000A), h(0xFFDAD6),
        h(0x1E1E1E), h(0xE6E6E6), h(0xB0B0B0),
        h(0x151515), h(0x232323), h(0x282828), h(0x303030), h(0x3A3A3A),
        h(0x8C8C8C), h(0x484848),
        h(0xE6E6E6), h(0x2B2B2B), h(0x424242)
    )

    /** Sepia: abu hangat (greige) untuk membaca, tetap netral dan minimalis. */
    val sepia = Scheme(
        false,
        h(0x4A463E), h(0xFFFFFF), h(0xCFCABD), h(0x25221D),
        h(0xD3CEC1), h(0x25221D),
        h(0xBA1A1A), h(0xFFFFFF), h(0xFFDAD6), h(0x410002),
        h(0xEDE9E1), h(0x2A2824), h(0x5A564E),
        h(0xF4F1EA), h(0xE8E4DB), h(0xE3DFD5), h(0xDDD8CD), h(0xD6D1C5),
        h(0x878277), h(0xC9C4B7),
        h(0x3A372F), h(0xF2EFE6), h(0xC9C4B7)
    )

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(sh: Int) = (((a shr sh) and 255) * (1 - t) + ((b shr sh) and 255) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Tema kustom: seluruh skema diturunkan dari dua warna pilihan pengguna, [paper] (kertas) dan [ink] (teks). */
    fun custom(paper: Int, ink: Int): Scheme {
        val p = paper or 0xFF000000.toInt(); val k = ink or 0xFF000000.toInt()
        val lum = (0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)) / 255.0
        val dark = lum < 0.5
        val white = h(0xFFFFFF); val black = h(0x000000)
        val toward = if (dark) white else black
        fun c(t: Float) = mix(p, toward, t)
        return Scheme(
            dark,
            mix(k, p, 0.12f), p, mix(p, k, 0.20f), k,
            mix(p, k, 0.14f), k,
            if (dark) h(0xFFB4AB) else h(0xBA1A1A), if (dark) h(0x690005) else h(0xFFFFFF), if (dark) h(0x93000A) else h(0xFFDAD6), if (dark) h(0xFFDAD6) else h(0x410002),
            p, k, mix(k, p, 0.30f),
            if (dark) mix(p, black, 0.25f) else mix(p, white, 0.5f), c(if (dark) 0.03f else 0.03f), c(0.05f), c(if (dark) 0.08f else 0.07f), c(if (dark) 0.11f else 0.09f),
            mix(k, p, 0.5f), mix(p, k, 0.18f),
            k, p, mix(p, k, 0.35f)
        )
    }

    /** Skala ukuran huruf antarmuka (bukan isi cerita); bisa diatur pengguna di "Teks & tampilan". Standar 80%. */
    var uiScale = 0.8f
    fun ui(sp: Float): Float = sp * uiScale
    /** Huruf browser: mengikuti skala huruf aplikasi, sedikit lebih besar. */
    fun web(sp: Float): Float = ui(sp * 1.12f)

    fun layer(c: Int, alpha: Float): Int = (c and 0xFFFFFF) or ((alpha * 255).toInt().coerceIn(0, 255) shl 24)

    /** Skala tipografi M3 (Roboto). Ukuran dalam sp, jarak huruf dalam sp (diubah ke em saat dipasang). */
    object Type {
        enum class R(val sp: Float, val tracking: Float, val medium: Boolean) {
            DisplaySmall(36f, 0f, false), HeadlineLarge(32f, 0f, false), HeadlineSmall(24f, 0f, false),
            TitleLarge(22f, 0f, false), TitleMedium(16f, 0.15f, true), TitleSmall(14f, 0.1f, true),
            BodyLarge(16f, 0.5f, false), BodyMedium(14f, 0.25f, false), BodySmall(12f, 0.4f, false),
            LabelLarge(14f, 0.1f, true), LabelMedium(12f, 0.5f, true), LabelSmall(11f, 0.5f, true)
        }

        fun face(r: R): Typeface = if (r.medium) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.SANS_SERIF

        fun apply(tv: TextView, r: R, color: Int? = null): TextView {
            tv.typeface = face(r); tv.textSize = ui(r.sp); tv.letterSpacing = r.tracking / r.sp
            if (color != null) tv.setTextColor(color)
            return tv
        }
    }

    /**
     * Bentuk komponen M3: isi, garis tepi, sudut (radius < 0 = pil/lingkaran penuh), dan state layer (ditekan/fokus).
     * Warna dibaca dari [s] saat menggambar, jadi mengganti skema langsung mengganti warna.
     */
    class Shape(
        var s: Scheme,
        private val dn: Float,
        private val fill: ((Scheme) -> Int)?,
        private val stroke: ((Scheme) -> Int)?,
        private val strokeDp: Float,
        private val radiusDp: Float,
        private val layerOf: (Scheme) -> Int,
        private val layerAlpha: Float = 0.12f,
        private val focusStroke: ((Scheme) -> Int)? = null,
        private val focusStrokeDp: Float = 0f,
        private val interactive: Boolean = true
    ) : Drawable() {
        companion object {
            /** Tombol yang efek tekan bawaannya (lingkaran state layer + mengecil) dimatikan karena bilahnya punya efek sendiri (lihat PillBarLayout). */
            val quiet = java.util.WeakHashMap<View, Boolean>()
        }

        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pressed = false
        private var focused = false
        private var prog = 0f                       // 0..1: kekuatan state layer + skala tekan (dianimasikan)
        private var va: android.animation.ValueAnimator? = null

        override fun isStateful(): Boolean = interactive
        override fun onStateChange(state: IntArray): Boolean {
            val q = (callback as? View)?.let { quiet.containsKey(it) } ?: false
            val pr = interactive && !q && state.contains(android.R.attr.state_pressed)
            val fo = interactive && state.contains(android.R.attr.state_focused)
            if (pr == pressed && fo == focused) return false
            val changed = pr != pressed
            pressed = pr; focused = fo
            if (changed) animatePress(pr)
            invalidateSelf(); return true
        }

        /** State layer memudar halus + tampilan mengecil sedikit saat ditekan, kembali pelan saat dilepas. */
        private fun animatePress(down: Boolean) {
            va?.cancel()
            val a = android.animation.ValueAnimator.ofFloat(prog, if (down) 1f else 0f)
            a.duration = if (down) 120L else 340L
            a.interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            a.addUpdateListener {
                prog = it.animatedValue as Float
                (callback as? View)?.let { v ->
                    val min = if (bounds.width() > 140f * dn) 0.988f else 0.9f   // baris lebar: halus; tombol kecil: terasa
                    val sc = 1f - (1f - min) * prog
                    v.scaleX = sc; v.scaleY = sc
                }
                invalidateSelf()
            }
            va = a; a.start()
        }

        override fun draw(c: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val rect = RectF(b)
            if (radiusDp <= -2f) {   // tombol ikon: lingkaran di tengah, bukan kapsul
                val half = minOf(rect.width(), rect.height()) / 2f
                rect.set(rect.centerX() - half, rect.centerY() - half, rect.centerX() + half, rect.centerY() + half)
            }
            val r = if (radiusDp < 0f) minOf(rect.width(), rect.height()) / 2f else radiusDp * dn
            fill?.let { p.style = Paint.Style.FILL; p.color = it(s); c.drawRoundRect(rect, r, r, p) }
            if (prog > 0.002f) { p.style = Paint.Style.FILL; p.color = M3.layer(layerOf(s), layerAlpha * prog); c.drawRoundRect(rect, r, r, p) }
            val useFocus = focused && focusStroke != null
            val sw = (if (useFocus) focusStrokeDp else strokeDp) * dn
            val col = if (useFocus) focusStroke?.invoke(s) else stroke?.invoke(s)
            if (sw > 0f && col != null) {
                val half = sw / 2f
                p.style = Paint.Style.STROKE; p.strokeWidth = sw; p.color = col
                val rr = RectF(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
                val rad = (r - half).coerceAtLeast(0f)
                c.drawRoundRect(rr, rad, rad, p)
            }
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}

object Ed {
    private fun dn(v: View) = v.resources.displayMetrics.density

    // ---------- tombol ----------
    /** Tombol filled: isi primary, teks onPrimary (aksi utama). Bentuk pil. */
    fun filled(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.primary }, null, 0f, -1f, { it.onPrimary }) }

    /** Tombol filled tonal: isi secondaryContainer, teks onSecondaryContainer (aksi sedang). */
    fun tonal(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer }) }

    /** Tombol outlined: garis tepi outline 1dp, teks primary. */
    fun outlined(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), null, { it.outline }, 1f, -1f, { it.primary }) }

    /** Tombol teks: tanpa wadah, hanya state layer primary saat ditekan. */
    fun text(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), null, null, 0f, -1f, { it.primary }) }

    /** Tombol ikon standar: lingkaran state layer saat ditekan. */
    fun icon(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), null, null, 0f, -2f, { it.onSurfaceVariant }) }

    /** Tombol ikon tonal / terpilih (toggle aktif): lingkaran secondaryContainer. */
    fun iconSelected(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.secondaryContainer }, null, 0f, -2f, { it.onSecondaryContainer }) }

    /** Tombol ikon bahaya (hapus gambar): lingkaran errorContainer. */
    fun iconDanger(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.errorContainer }, null, 0f, -2f, { it.onErrorContainer }) }

    // ---------- chip, segmen ----------
    /** Chip M3 (sudut 8dp): biasa = garis outlineVariant; terpilih = secondaryContainer tanpa garis. */
    fun chip(v: View, s: M3.Scheme, selected: Boolean = false) {
        v.background = if (selected) M3.Shape(s, dn(v), { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer })
        else M3.Shape(s, dn(v), null, { it.outline }, 1f, -1f, { it.onSurfaceVariant })
    }

    /** Tombol bersegmen (pilihan satu dari beberapa): garis outline, pil; terpilih = secondaryContainer. */
    fun segment(v: View, s: M3.Scheme, selected: Boolean) {
        v.background = if (selected) M3.Shape(s, dn(v), { it.secondaryContainer }, { it.outline }, 1f, -1f, { it.onSecondaryContainer })
        else M3.Shape(s, dn(v), null, { it.outline }, 1f, -1f, { it.onSurface })
    }

    // ---------- kartu, ubin, baris ----------
    /** Kartu terisi (filled card): surfaceContainerHighest, sudut 12dp. */
    fun card(v: View, s: M3.Scheme, radiusDp: Float = 12f) { v.background = M3.Shape(s, dn(v), { it.surfaceContainerHighest }, null, 0f, radiusDp, { it.onSurface }, 0.10f) }

    /** Kartu bergaris (outlined card): surface + outlineVariant, sudut 12dp. */
    fun cardOutlined(v: View, s: M3.Scheme, radiusDp: Float = 12f) { v.background = M3.Shape(s, dn(v), { it.surface }, { it.outlineVariant }, 1f, radiusDp, { it.onSurface }, 0.10f) }

    /** Ubin beranda: [emphasis] = primaryContainer (aksi utama), selain itu surfaceContainerHigh. Sudut 16dp. */
    fun tile(v: View, s: M3.Scheme, emphasis: Boolean) {
        v.background = if (emphasis) M3.Shape(s, dn(v), { it.primaryContainer }, null, 0f, 16f, { it.onPrimaryContainer }, 0.12f)
        else M3.Shape(s, dn(v), { it.surfaceContainerHigh }, null, 0f, 16f, { it.onSurface }, 0.10f)
    }

    /** Wadah ikon utama pada baris daftar (leading icon): secondaryContainer, sudut 12dp, tidak interaktif. */
    fun iconTile(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.secondaryContainer }, null, 0f, 12f, { it.onSecondaryContainer }, 0.12f, null, 0f, false) }

    /** Baris daftar: tanpa garis pemisah, state layer onSurface 10% saat ditekan. */
    fun row(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), null, null, 0f, 16f, { it.onSurface }, 0.10f) }

    /** Baris terpilih/aktif (mis. bab yang sedang dibaca): secondaryContainer, sudut 16dp. */
    fun rowSelected(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.secondaryContainer }, null, 0f, 16f, { it.onSecondaryContainer }, 0.10f) }

    /** Keterangan atau laporan (non-interaktif): surfaceContainerHigh, sudut 12dp. */
    fun box(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.surfaceContainerHigh }, null, 0f, 12f, { it.onSurface }, 0.10f, null, 0f, false) }

    /** Kartu bagian (outlined card M3): surfaceContainerLow, garis outlineVariant 1dp, sudut 16dp. Isinya (tombol, kolom, laporan) tetap terbaca di atasnya. */
    fun card(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.surfaceContainerLow }, { it.outlineVariant }, 1f, 16f, { it.onSurface }, 0f, null, 0f, false) }

    /** Search bar M3: pil surfaceContainerHigh tanpa garis, state layer onSurface saat ditekan. */
    fun searchBar(v: View, s: M3.Scheme) { v.background = M3.Shape(s, dn(v), { it.surfaceContainerHigh }, null, 0f, -1f, { it.onSurface }, 0.06f, null, 0f) }

    /** Memotong isi (gambar sampul) mengikuti sudut membulat [radiusDp]. */
    fun clip(v: View, radiusDp: Float = 12f) {
        val r = radiusDp * dn(v)
        if (v is RoundImageView) v.radiusPx = r
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, r) }
        }
        v.clipToOutline = true
    }

    /** Gambar sampul: tanpa padding tambahan, terpotong sudut membulat. */
    fun coverPad(v: View) { v.setPadding(0, 0, 0, 0); clip(v, 12f) }

    // ---------- permukaan ----------
    /** Latar halaman: surface. */
    fun backdrop(s: M3.Scheme): Drawable = ColorDrawable(s.surface)

    /** Latar bilah atas/bawah: surfaceContainer (elevasi tonal), tanpa garis pemisah. */
    @Suppress("UNUSED_PARAMETER")
    fun bar(s: M3.Scheme, v: View, top: Boolean): Drawable = M3.Shape(s, dn(v), { it.surfaceContainer }, null, 0f, 0f, { it.onSurface }, 0f, null, 0f, false)

    /** Panel besar (dialog 28dp surfaceContainerHigh, menu 4dp surfaceContainer). */
    fun panel(s: M3.Scheme, density: Float, radiusDp: Float = 28f, menu: Boolean = false): Drawable =
        M3.Shape(s, density, { if (menu) it.surfaceContainer else it.surfaceContainerHigh }, null, 0f, radiusDp, { it.onSurface }, 0f, null, 0f, false)

    /** Kolom isian M3 bergaris (outlined text field): garis outline 1dp, saat fokus primary 2dp, sudut 4dp. */
    fun field(s: M3.Scheme, density: Float): Drawable =
        M3.Shape(s, density, null, { it.outline }, 1f, 4f, { it.onSurface }, 0f, { it.primary }, 2f)

    // ---------- slider & progres ----------
    private fun rounded(color: Int, radiusPx: Float) = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = radiusPx }

    /** Slider M3: jalur aktif primary, jalur tidak aktif secondaryContainer (tinggi 4dp, ujung bulat), gagang bulat 20dp. */
    fun seek(sb: android.widget.SeekBar, s: M3.Scheme) {
        val d = dn(sb)
        val h = (4f * d).toInt().coerceAtLeast(4)
        val track = rounded(s.secondaryContainer, h / 2f)
        val clip = ClipDrawable(rounded(s.primary, h / 2f), Gravity.START, ClipDrawable.HORIZONTAL)
        val ld = LayerDrawable(arrayOf<Drawable>(track, clip))
        ld.setId(0, android.R.id.background); ld.setId(1, android.R.id.progress)
        for (i in 0..1) { ld.setLayerHeight(i, h); ld.setLayerGravity(i, Gravity.CENTER_VERTICAL) }
        sb.progressDrawable = ld
        val knob = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(s.primary); setSize((20f * d).toInt(), (20f * d).toInt()) }
        val pad = (10f * d).toInt()
        sb.thumb = InsetDrawable(knob, pad, pad, pad, pad)   // area sentuh 40dp, tampak 20dp
        sb.splitTrack = false
    }

    /** Indikator progres linear M3: tinggi 4dp, ujung bulat, jalur secondaryContainer, isi primary. */
    fun progress(pb: android.widget.ProgressBar, s: M3.Scheme) {
        val d = dn(pb)
        val h = (4f * d).toInt().coerceAtLeast(4)
        val track = rounded(s.secondaryContainer, h / 2f)
        val clip = ClipDrawable(rounded(s.primary, h / 2f), Gravity.START, ClipDrawable.HORIZONTAL)
        val ld = LayerDrawable(arrayOf<Drawable>(track, clip))
        ld.setId(0, android.R.id.background); ld.setId(1, android.R.id.progress)
        for (i in 0..1) { ld.setLayerHeight(i, h); ld.setLayerGravity(i, Gravity.CENTER_VERTICAL) }
        pb.progressDrawable = ld
    }

    // ---------- dialog & snackbar ----------
    /** Tombol aksi dialog bentuk pil: [primary] = aksi utama (terisi, merah bila labelnya Hapus/Kosongkan/Buang), selain itu tonal. */
    fun dialogButton(b: android.widget.Button, s: M3.Scheme, primary: Boolean = false) {
        val d = dn(b)
        val t = b.text.toString()
        val danger = primary && (t.startsWith("Hapus") || t.startsWith("Delete") || t.startsWith("Discard") || t.startsWith("Empty") || t.startsWith("Kosongkan") || t.startsWith("Buang"))
        b.isAllCaps = false
        b.stateListAnimator = null
        b.minWidth = (56f * d).toInt(); b.height = (40f * d).toInt()   // tinggi tetap: semua tombol dialog sama tinggi
        b.includeFontPadding = false; b.maxLines = 1; b.gravity = Gravity.CENTER
        M3.Type.apply(b, M3.Type.R.LabelLarge, if (danger) s.onError else if (primary) s.onPrimary else s.onSecondaryContainer)
        b.paintFlags = b.paintFlags and Paint.UNDERLINE_TEXT_FLAG.inv()
        b.setPadding((18f * d).toInt(), 0, (18f * d).toInt(), 0)
        b.background = M3.Shape(s, d, { if (danger) it.error else if (primary) it.primary else it.secondaryContainer }, null, 0f, -1f,
            { if (danger) it.onError else if (primary) it.onPrimary else it.onSecondaryContainer })
        (b.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp -> lp.leftMargin = (8f * d).toInt(); lp.height = (40f * d).toInt(); b.layoutParams = lp }
    }

    /** Snackbar M3: inverseSurface, teks inverseOnSurface, sudut 4dp, di atas bilah bawah. Jalan di thread utama. */
    private var lastToast: android.widget.Toast? = null

    fun toast(a: Activity, msg: String, s: M3.Scheme, bottomDp: Int, long: Boolean, bg: Int? = null, fg: Int? = null) {
        a.runOnUiThread {
            // ditunda satu putaran: dialog yang dibuka bersamaan sudah tampil lebih dulu, pesan berada di atasnya
            a.window.decorView.post {
                val d = a.resources.displayMetrics.density
                val tv = TextView(a).apply {
                    text = Lang.tr(msg); gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    M3.Type.apply(this, M3.Type.R.BodyMedium, fg ?: NOTE_FG)
                    minHeight = (48 * d).toInt()
                    maxWidth = (a.resources.displayMetrics.widthPixels - 32 * d).toInt()
                    setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
                    background = M3.Shape(s, d, { bg ?: NOTE_BG }, null, 0f, 4f, { it.inverseOnSurface }, 0f, null, 0f, false)
                }
                // jendela Toast berada di atas semua jendela aplikasi (dialog, menu, lembar bawah), jadi tidak terhalang
                lastToast?.cancel()
                @Suppress("DEPRECATION")
                lastToast = android.widget.Toast(a.applicationContext).apply {
                    view = tv
                    setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, (bottomDp * d).toInt())
                    duration = if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT
                    show()
                }
            }
        }
    }

    // warna pemberitahuan (toast dan snackbar): kuning lembut, teks cokelat tua
    val NOTE_BG = 0xFFFFE9A8.toInt()
    val NOTE_FG = 0xFF3A2F00.toInt()
    val NOTE_ACCENT = 0xFF6B4F00.toInt()

    /** Snackbar M3 dua baris (judul + keterangan kecil) dengan tombol aksi teks berwarna inversePrimary. Hilang sendiri setelah 6 detik. */
    fun snack(a: Activity, title: String, detail: String, action: String, onAction: () -> Unit, s: M3.Scheme, bottomDp: Int, bg: Int? = null, fg: Int? = null, accent: Int? = null) {
        a.runOnUiThread {
            val host = a.findViewById<ViewGroup>(android.R.id.content) as? FrameLayout ?: return@runOnUiThread
            val d = a.resources.displayMetrics.density
            host.findViewWithTag<View>("edToast")?.let { host.removeView(it) }
            lastToast?.cancel()
            val box = android.widget.LinearLayout(a).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = "edToast"
                minimumHeight = (56 * d).toInt()
                setPadding((16 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
                background = M3.Shape(s, d, { bg ?: NOTE_BG }, null, 0f, 4f, { it.inverseOnSurface }, 0f, null, 0f, false)
                alpha = 0f
            }
            fun dismiss() {
                box.animate().alpha(0f).translationY(16f * d).setDuration(240)
                    .setInterpolator(android.view.animation.PathInterpolator(0.3f, 0f, 0.8f, 0.15f))
                    .withEndAction { (box.parent as? ViewGroup)?.removeView(box) }.start()
            }
            val col = android.widget.LinearLayout(a).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(0, (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            }
            col.addView(TextView(a).apply { text = title; M3.Type.apply(this, M3.Type.R.BodyMedium, fg ?: NOTE_FG) })
            if (detail.isNotBlank()) col.addView(TextView(a).apply {
                text = detail; M3.Type.apply(this, M3.Type.R.BodySmall, fg ?: NOTE_FG); alpha = 0.78f
                setPadding(0, (2 * d).toInt(), 0, 0)
            })
            box.addView(col, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            val btn = TextView(a).apply {
                text = action; gravity = Gravity.CENTER; minHeight = (40 * d).toInt(); minWidth = (64 * d).toInt()
                M3.Type.apply(this, M3.Type.R.LabelLarge, accent ?: NOTE_ACCENT)
                setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                setOnClickListener { dismiss(); onAction() }
            }
            box.addView(btn, android.widget.LinearLayout.LayoutParams(-2, -2))
            val w = minOf(a.resources.displayMetrics.widthPixels - (32 * d).toInt(), (560 * d).toInt())
            host.addView(box, FrameLayout.LayoutParams(w, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (bottomDp * d).toInt() })
            box.translationY = 28f * d
            box.animate().alpha(1f).translationY(0f).setDuration(340).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
            box.postDelayed({ if (box.parent != null) dismiss() }, 6000L)
        }
    }

    /** Dipakai saat tema berganti: pasang skema baru [n] pada bentuk M3; [map] memetakan warna polos (ColorDrawable). */
    fun recolor(d: Drawable?, n: M3.Scheme, map: (Int) -> Int): Boolean = when (d) {
        is M3.Shape -> { d.s = n; d.invalidateSelf(); true }
        is LayerDrawable -> {
            var any = false
            for (i in 0 until d.numberOfLayers) {
                val l = d.getDrawable(i)
                if (l is ColorDrawable) { val c = map(l.color); if (c != l.color) l.color = c; any = true }
                else if (recolor(l, n, map)) any = true
            }
            any
        }
        else -> false
    }
}
