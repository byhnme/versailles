package com.example.fileviewer

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Panel bawah berbentuk kisi: baris ikon atas, kisi 5 kolom, baris ikon bawah. Bingkainya tetap; isi kisi berganti dengan pudar. */
object BrowserSheet {
    class Item(val icon: String, val label: String, val on: Boolean = false, val page: (() -> List<Item>)? = null,
               val art: String = icon, val next: Item? = null, val run: () -> Unit = {})

    fun show(a: Activity, s: M3.Scheme, top: List<Item>, main: List<Item>, bottom: List<Item>) {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dn = a.resources.displayMetrics.density
        fun dp(n: Int) = (n * dn).toInt()
        val face = if (s.dark) s.surfaceContainer else s.surfaceContainerLowest
        fun shape(color: Int, topR: Int, bottomR: Int) = GradientDrawable().apply {
            setColor(color)
            val t = dp(topR).toFloat()
            val b = dp(bottomR).toFloat()
            cornerRadii = floatArrayOf(t, t, t, t, b, b, b, b)
        }
        val cellH = maxOf(84, 50 + (36 * M3.uiScale).toInt())   // ikut tinggi huruf
        fun icon(name: String, col: Int) = ImageView(a).apply { AppIcons.set(a, this, name, col) }
        val content = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(11)) }   // ruang bawah untuk label dua baris
        val scroll = ScrollView(a).apply { addView(content); isVerticalScrollBarEnabled = false }
        var sub: Item? = null                 // halaman kedua yang sedang tampil (mis. pengaturan)
        var subIcon: ImageView? = null

        fun cell(i: Item, tap: (Item, View) -> Unit) = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(2), dp(2), 0)
            val col = if (i.on) s.primary else s.onSurface
            addView(icon(i.art, col).apply { Ed.icon(this, s); setPadding(dp(8), dp(8), dp(8), dp(8)); isDuplicateParentStateEnabled = true },
                LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(TextView(a).apply {
                text = i.label; textSize = M3.web(12f); setTextColor(col); gravity = Gravity.CENTER
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
            setOnClickListener { tap(i, this) }
        }

        val store = a.getSharedPreferences("sheet", 0)
        val core = EpubCore()
        fun sorted(group: String, items: List<Item>): List<Item> {
            if (!EpubCore.available) return items
            val spec = core.arrange(store.getString(group, "") ?: "", items.joinToString(",") { "${it.icon}:1" }) ?: return items
            val by = items.associateBy { it.icon }
            return spec.split(',').mapNotNull { by[it.substringBeforeLast(':')] }
        }
        /** Tekan lama lalu geser ke ikon lain dalam kelompok yang sama. */
        fun draggable(v: View, group: String, icon: String, visible: List<Item>, redraw: () -> Unit) {
            if (!EpubCore.available) return
            v.setOnLongClickListener { it.startDragAndDrop(null, View.DragShadowBuilder(it), group to icon, 0); true }
            v.setOnDragListener { _, e ->
                val from = e.localState as? Pair<*, *>
                if (e.action == android.view.DragEvent.ACTION_DROP && from?.first == group && from.second != icon) {
                    val order = visible.map { it.icon }.toMutableList()
                    val src = order.indexOf(from.second)
                    val dst = order.indexOf(icon)
                    if (src >= 0 && dst >= 0) {
                        order.add(dst, order.removeAt(src))
                        store.edit().putString(group, core.reorder(store.getString(group, "") ?: "", order.joinToString(","))).apply()
                        v.post { redraw() }
                    }
                }
                true
            }
        }

        lateinit var tapped: (Item, View) -> Unit
        fun fill(raw: List<Item>, group: String) {
            content.removeAllViews()
            val items = sorted(group, raw)
            items.chunked(5).forEach { line ->
                val row = LinearLayout(a)
                for (n in 0 until 5) {
                    val v: View = if (n < line.size) cell(line[n], tapped).also { draggable(it, group, line[n].icon, items) { fill(raw, group) } } else View(a)
                    row.addView(v, LinearLayout.LayoutParams(0, dp(cellH), 1f))
                }
                content.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            AppStyle.apply(a, content)
            Lang.translateNow(content)
        }

        /** Ganti isi kisi dengan pudar; [to] null = kembali ke halaman utama. */
        fun swap(to: Item?) {
            sub = to
            subIcon?.let { AppIcons.set(a, it, "gear", if (to != null) s.primary else s.onSurface) }
            content.animate().alpha(0f).setDuration(110).withEndAction {
                fill(to?.page?.invoke() ?: main, to?.icon ?: "main")
                scroll.scrollTo(0, 0)
                content.animate().alpha(1f).setDuration(150).start()
            }.start()
        }

        /** Putar ikon ke keadaan barunya, ganti tulisannya, lalu tutup panel. */
        fun flip(cell: View, to: Item) {
            val box = cell as? LinearLayout
            val image = box?.getChildAt(0) as? ImageView
            if (image == null) { d.dismiss(); return }
            val col = if (to.on) s.primary else s.onSurface
            image.animate().rotationY(90f).setDuration(140).withEndAction {
                AppIcons.set(a, image, to.art, col)
                (box.getChildAt(1) as? TextView)?.let { if (to.label.toIntOrNull() == null) it.text = Lang.tr(to.label); it.setTextColor(col) }
                image.rotationY = -90f
                image.animate().rotationY(0f).setDuration(180).withEndAction { image.postDelayed({ if (d.isShowing) d.dismiss() }, 260) }.start()
            }.start()
        }

        var switching = false
        tapped = { i, v ->
            val to = i.next
            if (!switching) {
                if (i.page != null) swap(if (sub === i) null else i)
                else if (to != null) { switching = true; i.run(); flip(v, to) }
                else { d.dismiss(); i.run() }
            }
        }

        fun iconRow(raw: List<Item>, spread: Boolean): LinearLayout = LinearLayout(a).apply {
            val group = if (spread) "bottom" else "top"
            val row = this
            fun build() {
            row.removeAllViews()
            val items = sorted(group, raw)
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
            items.forEachIndexed { n, i ->
                // baris atas: dua di kiri, sisanya di kanan
                if (!spread && n == 2) addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
                addView(LinearLayout(a).apply {
                    gravity = Gravity.CENTER; contentDescription = i.label; Ed.row(this, s)
                    val col = if (i.on) s.primary else s.onSurface
                    val image = icon(i.art, col)
                    if (i.page != null) subIcon = image
                    addView(image, LinearLayout.LayoutParams(dp(24), dp(24)))
                    // label berupa angka (jumlah iklan diblokir) ditampilkan di samping ikon
                    if (i.label.toIntOrNull() != null) addView(TextView(a).apply { text = i.label; textSize = M3.web(13f); setTextColor(col); setPadding(dp(5), 0, 0, 0) })
                    setOnClickListener { tapped(i, this) }
                }, if (spread) LinearLayout.LayoutParams(0, dp(46), 1f) else LinearLayout.LayoutParams(-2, dp(46)))
                if (!spread) getChildAt(childCount - 1).minimumWidth = dp(52)
                draggable(getChildAt(childCount - 1), group, i.icon, items) { build(); AppStyle.apply(a, row) }
            }
            }
            build()
        }

        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = shape(face, 16, 16)
            setPadding(0, dp(8), 0, 0)
            if (top.isNotEmpty()) addView(iconRow(top, false), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })   // sama dengan jarak atas
            if (top.isNotEmpty()) addView(View(a).apply { setBackgroundColor(s.outlineVariant) }, LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(22); rightMargin = dp(22) })
            addView(scroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (top.isNotEmpty()) dp(4) else 0 })   // jarak di bawah garis pemisah
        }
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = shape(s.surfaceContainerLow, 16, 0)
            addView(card, LinearLayout.LayoutParams(-1, -2))
            addView(iconRow(bottom, true))
        }
        fill(main, "main")
        d.setContentView(root)
        // tinggi kisi dikunci dari halaman utama supaya bingkai tidak berubah saat isi berganti
        val rows = (main.size + 4) / 5
        scroll.layoutParams = scroll.layoutParams.apply { height = minOf(dp(rows * cellH + 11), (a.resources.displayMetrics.heightPixels * 0.45f).toInt()) }
        AppStyle.apply(a, root)
        Lang.translateNow(root)
        Lang.watchDialog(d)
        d.setOnKeyListener { _, code, e ->
            if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && sub != null) { swap(null); true } else false
        }
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            navigationBarColor = Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
        d.show()
    }
}
