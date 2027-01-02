package com.example.fileviewer

import android.content.Context
import android.graphics.Rect
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Paging dengan tampilan yang sama seperti Rak buku, untuk layar di luar MainActivity. */
object Pager {
    const val PER_PAGE = 10
    data class Page(val page: Int, val pages: Int, val from: Int, val to: Int)

    /** Batas halaman dihitung di Rust (paging.rs); tanpa modulnya semua item tampil dalam satu halaman. */
    fun window(total: Int, page: Int): Page {
        val w = (if (EpubCore.available) EpubCore().pageWindow(total, PER_PAGE, page) else null)?.split(',')?.map { it.toInt() }
            ?: return Page(0, 1, 0, total)
        return Page(w[0], w[1], w[2], w[3])
    }

    /**
     * Setelah pindah halaman: [target] (awal daftar) selalu berada di atas layar.
     * Dikerjakan sesudah daftar baru selesai diukur; bila isinya terlalu pendek untuk digulir sejauh itu (halaman terakhir),
     * ditambah ruang kosong di ujung [holder] (ikut terhapus saat daftar disusun ulang).
     */
    fun scrollToTop(target: View, holder: ViewGroup) {
        target.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                target.viewTreeObserver.removeOnPreDrawListener(this)
                var p = target.parent
                while (p != null && p !is ScrollView) p = p.parent
                val scroller = p as? ScrollView ?: return true
                val content = scroller.getChildAt(0) ?: return true
                val r = Rect()
                scroller.offsetDescendantRectToMyCoords(target, r)
                val y = (r.top - (8 * target.resources.displayMetrics.density).toInt()).coerceAtLeast(0)
                val missing = y + scroller.height - scroller.paddingTop - scroller.paddingBottom - content.height
                if (missing > 0) holder.addView(View(target.context), ViewGroup.LayoutParams(1, missing))
                scroller.post { scroller.scrollTo(0, y) }   // sesudah ruang tambahan ikut diukur
                return true
            }
        })
        target.invalidate()
    }

    fun bar(ctx: Context, s: M3.Scheme, p: Page, dialog: () -> FBuilder, go: (Int) -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        fun circle(icon: String, enabled: Boolean, bg: (M3.Scheme) -> Int, fg: Int, target: Int) = ImageView(ctx).apply {
            AppIcons.set(ctx, this, icon, fg)
            setPadding(px(6), px(6), px(6), px(6))
            alpha = if (enabled) 1f else 0.35f
            contentDescription = if (icon == "circle_l") "Halaman sebelumnya" else "Halaman berikutnya"
            if (enabled) setOnClickListener { go(target) }
        }
        return LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(4), px(4), px(4))
            background = M3.Shape(s, d, { it.primary }, null, 0f, -1f, { it.onPrimary })
            addView(circle("circle_l", p.page > 0, { it.surfaceContainerHighest }, s.onPrimary, p.page - 1), LinearLayout.LayoutParams(px(40), px(40)))
            addView(TextView(ctx).apply {
                text = Lang.t("${p.page + 1} dari ${p.pages}", "${p.page + 1} of ${p.pages}"); gravity = Gravity.CENTER
                M3.Type.apply(this, M3.Type.R.LabelLarge, s.onPrimary); if (context is BrowserActivity) textSize = M3.web(14f)
                setOnClickListener {   // ketuk angka: ketik nomor halaman
                    val et = EditText(ctx).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("${p.page + 1}"); selectAll() }
                    // kolom angka diberi jarak yang sama dengan judul dialog
                    val box = android.widget.FrameLayout(ctx).apply {
                        setPadding(px(24), px(4), px(24), 0)
                        addView(et, android.widget.FrameLayout.LayoutParams(-1, -2))
                    }
                    dialog().setTitle("Ke halaman").setView(box)
                        .setPositiveButton("Buka") { _, _ -> et.text.toString().toIntOrNull()?.let { if (it in 1..p.pages) go(it - 1) } }
                        .setNegativeButton("Batal", null).show()
                }
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(circle("circle_r", p.page < p.pages - 1, { it.surface }, s.onPrimary, p.page + 1), LinearLayout.LayoutParams(px(40), px(40)))
            layoutParams = LinearLayout.LayoutParams(px(220), px(48)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(16); bottomMargin = px(8) }
        }
    }
}
