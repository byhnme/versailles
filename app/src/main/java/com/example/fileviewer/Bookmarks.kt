package com.example.fileviewer

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/** Panel bookmark: daftar berfolder dan formulir simpan/ubah. Data diolah di Rust (bookmarks.rs). */
class Bookmarks(
    private val a: Activity, private val s: M3.Scheme,
    private val load: () -> String, private val store: (String) -> Unit, private val open: (String) -> Unit,
    private val openMany: (List<Pair<String, String>>) -> Unit,   // (nama, alamat) untuk dibuka di tab-tab baru
    private val dates: () -> String = { "" },   // catatan tanggal simpan (lihat bookmarks.rs)
) {
    private companion object { var lastFolder = "" }   // folder yang terakhir dibuka, selama aplikasi hidup
    private val core = EpubCore()
    private fun dp(n: Int) = (n * a.resources.displayMetrics.density).toInt()

    private fun sheet(build: (LinearLayout, Dialog) -> Unit) {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(12), dp(18), dp(8)) }
        build(box, d)
        d.setContentView(ScrollView(a).apply {
            background = GradientDrawable().apply {
                setColor(if (s.dark) s.surfaceContainer else s.surfaceContainerLowest)
                val r = dp(16).toFloat()
                cornerRadius = r
            }
            addView(box)
        })
        AppStyle.apply(a, box)
        Lang.translateNow(box)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0)); setGravity(Gravity.BOTTOM); setLayout(-1, -2)
            decorView.setPadding(dp(8), 0, dp(8), dp(8))   // kartu melayang: sudut bawah ikut terlihat membulat
            navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
        }
        d.show()
    }

    private fun text(t: String, size: Float = 15f, col: Int = s.onSurface) = TextView(a).apply { text = t; textSize = M3.web(size); setTextColor(col) }

    private fun field(value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(a).apply { setText(value); setSingleLine(); inputType = type; textSize = M3.web(16f); setTextColor(s.onSurface) }

    private fun button(label: String, run: () -> Unit) = text(label, 15f, s.primary).apply {
        gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14)); Ed.row(this, s); setOnClickListener { run() }
    }

    private fun ask(title: String, value: String, done: (String) -> Unit) {
        val input = field(value)
        FBuilder(a) { AppStyle.Pal(s) }.setTitle(title).setView(input)
            .setPositiveButton("Simpan") { _, _ -> input.text.toString().trim().let { if (it.isNotEmpty()) done(it) } }
            .setNegativeButton("Batal", null).show()
    }

    private fun tree() = JSONObject(core.bmTree(load()) ?: """{"folders":[],"items":[]}""")
    private fun folders(t: JSONObject) = t.getJSONArray("folders").let { f -> (0 until f.length()).map { f.getString(it) } }

    /** Formulir seperti di Soul: nama, alamat, lokasi. [old] = alamat bookmark yang sudah ada, "" bila baru. */
    fun edit(old: String, name: String, url: String, icon: Bitmap?, folder: String, changed: () -> Unit = {}): Unit = sheet { box, d ->
        var place = folder
        val nameInput = field(name)
        val urlInput = field(url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        box.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(a).apply { if (icon != null) setImageBitmap(icon) else AppIcons.set(a, this, "globe", s.onSurface) },
                LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(nameInput, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
        })
        box.addView(text("URL", 12f, s.onSurfaceVariant).apply { setPadding(0, dp(12), 0, 0) })
        box.addView(urlInput)
        box.addView(text("Lokasi penyimpanan", 12f, s.onSurfaceVariant).apply { setPadding(0, dp(12), 0, 0) })
        val where = text(place.ifEmpty { "Bookmark" }).apply { setPadding(0, dp(10), 0, dp(10)); Ed.row(this, s) }
        fun choose(value: String) { place = value; where.text = value.ifEmpty { "Bookmark" } }
        where.setOnClickListener {
            val all = folders(tree())
            val labels = listOf("Bookmark") + all + Lang.t("+ Folder baru", "+ New folder")
            FBuilder(a) { AppStyle.Pal(s) }.setTitle("Lokasi penyimpanan").setItems(labels.toTypedArray()) { _, i ->
                when {
                    i == 0 -> choose("")
                    i <= all.size -> choose(all[i - 1])
                    else -> ask("Folder baru", "") { n -> core.bmFolder(load(), "", n)?.let(store); choose(n) }
                }
            }.setNegativeButton("Batal", null).show()
        }
        box.addView(where)
        val buttons = LinearLayout(a).apply { setPadding(0, dp(8), 0, 0) }
        fun half() = LinearLayout.LayoutParams(0, -2, 1f)
        if (old.isNotEmpty()) buttons.addView(button("Hapus bookmark") {
            core.bmRemove(load(), old)?.let(store); d.dismiss(); changed()
        }, half())
        buttons.addView(button("Simpan") {
            val u = urlInput.text.toString().trim()
            if (!u.startsWith("http")) { urlInput.error = "http…"; return@button }
            core.bmPut(load(), old, nameInput.text.toString(), u, place)?.let(store)
            d.dismiss(); changed()
        }, half())
        box.addView(buttons)
    }

    /** Daftar satu layar penuh: kepala, kartu daftar, dan bilah aksi di bawah saat memilih. Tekan lama untuk memilih. */
    fun list(start: String = lastFolder) {
        var folder = if (start in folders(tree())) start else ""   // folder sudah dihapus / diganti nama: ke beranda
        lastFolder = folder
        var fading = false
        val picked = LinkedHashSet<String>()   // alamat bookmark yang dipilih
        val page = if (s.dark) s.surface else s.surfaceContainerLow
        val face = if (s.dark) s.surfaceContainer else s.surfaceContainerLowest
        val d = Dialog(a, if (s.dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val scroll = ScrollView(a).apply {
            background = GradientDrawable().apply { setColor(face); cornerRadius = dp(16).toFloat() }
            clipToOutline = true
            addView(box)
        }
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(page); fitsSystemWindows = true
            addView(head, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        fun icon(name: String, col: Int = s.onSurface) = ImageView(a).apply { AppIcons.set(a, this, name, col) }
        fun circle(on: Boolean) = ImageView(a).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(s.onSurface) else setStroke(dp(2), s.onSurface)
            }
            if (on) { AppIcons.set(a, this, "check", face); setPadding(dp(5), dp(5), dp(5), dp(5)) }
        }
        fun link(label: String, run: () -> Unit) = text(label, 15f, s.primary).apply {
            gravity = Gravity.CENTER; setPadding(dp(8), dp(14), dp(8), dp(14)); Ed.row(this, s); setOnClickListener { run() }
        }
        lateinit var move: (String) -> Unit   // pindah folder di halaman yang sama, dengan pudar
        fun render() {
            var lastMarked = false
            head.removeAllViews(); box.removeAllViews(); bar.removeAllViews()
            val t = core.bmTreeDated(load(), dates())?.let { JSONObject(it) } ?: tree()
            val folderDates = t.optJSONObject("folderDates")
            val day = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US)
            fun date(time: String) = time.toLongOrNull()?.let { day.format(java.util.Date(it)) } ?: ""
            val items = t.getJSONArray("items").let { x -> (0 until x.length()).map { x.getJSONArray(it) } }
            val here = items.filter { it.getString(2) == folder }
            picked.retainAll(here.map { it.getString(1) }.toSet())
            val picking = picked.isNotEmpty()
            val chosen = here.filter { it.getString(1) in picked }
            head.addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(4))
                minimumHeight = dp(60)   // tinggi tetap, supaya daftar tidak bergeser saat tombol "Ubah" muncul / hilang
                addView(icon("chev_l").apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8)); contentDescription = "Kembali"
                    setOnClickListener { if (picked.isNotEmpty()) { picked.clear(); render() } else if (folder.isNotEmpty()) move("") else d.dismiss() }
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
                addView(text("Bookmark", 19f).apply { setSingleLine() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
                if (picking) {
                    if (chosen.size == 1) addView(link("Ubah") {
                        val one = chosen[0]
                        d.dismiss(); edit(one.getString(1), one.getString(0), one.getString(1), null, folder) { list(folder) }
                    }.apply { setPadding(dp(8), dp(4), dp(8), dp(4)) })
                    addView(text("${picked.size} / ${here.size}", 16f).apply { setPadding(dp(8), 0, dp(12), 0) })
                    val all = picked.size == here.size
                    addView(circle(all).apply {
                        contentDescription = "Pilih semua"
                        setOnClickListener { if (all) picked.clear() else here.forEach { picked.add(it.getString(1)) }; render() }
                    }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(6) })
                } else if (folder.isEmpty()) addView(link("+ Folder") {
                    ask("Folder baru", "") { n -> core.bmFolder(load(), "", n)?.let(store); render() }
                }.apply { setPadding(dp(8), dp(4), dp(8), dp(4)) })
            })
            head.addView(text(if (folder.isEmpty()) "Bookmark" else "Bookmark / $folder", 15f).apply { setPadding(dp(16), dp(6), dp(16), dp(10)) })

            fun row(lead: View, label: String, sub: String, marked: Boolean, tap: () -> Unit, hold: () -> Unit) {
                if (box.childCount > 0) box.addView(FrameLayout(a).apply {
                    // di tepi baris terpilih garisnya disembunyikan, supaya sorotan menyatu
                    if (marked || lastMarked) setBackgroundColor(s.surfaceContainerHigh)
                    else addView(View(a).apply { setBackgroundColor(s.outlineVariant) },
                        FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(16); rightMargin = dp(16) })
                }, LinearLayout.LayoutParams(-1, 1))
                lastMarked = marked
                box.addView(LinearLayout(a).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10))
                    if (marked) setBackgroundColor(s.surfaceContainerHigh) else Ed.row(this, s)
                    addView(FrameLayout(a).apply { addView(lead, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)) }, LinearLayout.LayoutParams(dp(24), dp(32)))
                    addView(LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(label, 15f).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
                        addView(text(sub, 13f, s.onSurfaceVariant).apply { setSingleLine(); setPadding(0, dp(3), 0, 0) })
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16) })
                    setOnClickListener { tap() }
                    setOnLongClickListener { hold(); true }
                })
            }
            here.forEach { x ->
                val name = x.getString(0)
                val url = x.getString(1)
                val marked = url in picked
                val toggle = { if (!picked.remove(url)) picked.add(url); render() }
                val host = android.net.Uri.parse(url).host ?: url
                val lead: View = if (marked) circle(true) else FrameLayout(a).apply {
                    val letter = text(name.take(1).uppercase(), 16f).apply {
                        gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD); includeFontPadding = false
                    }
                    addView(letter, FrameLayout.LayoutParams(-1, -1))
                    Favicons.load(a, host) { bmp -> removeAllViews(); addView(ImageView(a).apply { setImageBitmap(bmp) }, FrameLayout.LayoutParams(-1, -1)) }
                }
                val sub = listOf(date(x.optString(3)), host).filter { it.isNotEmpty() }.joinToString("    ")
                row(lead, name, sub, marked, { if (picking) toggle() else { d.dismiss(); open(url) } }) { toggle() }
            }
            if (folder.isEmpty()) folders(t).forEach { f ->
                val count = items.count { it.getString(2) == f }
                row(icon("folder"), f, date(folderDates?.optString(f) ?: "").ifEmpty { Lang.t("$count bookmark", "$count bookmarks") }, false, { if (!picking) move(f) }) {
                    FBuilder(a) { AppStyle.Pal(s) }.setTitle(f).setItems(arrayOf("Ganti nama", "Hapus folder (isinya dipindah keluar)")) { _, i ->
                        if (i == 0) ask("Ganti nama", f) { n -> core.bmFolder(load(), f, n)?.let(store); render() }
                        else { core.bmFolder(load(), f, "")?.let(store); render() }
                    }.setNegativeButton("Batal", null).show()
                }
            }
            if (box.childCount == 0) box.addView(text("Belum ada bookmark", 14f, s.onSurfaceVariant).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) })

            fun moveTo(target: String) {
                var data = load()
                chosen.forEach { data = core.bmPut(data, it.getString(1), it.getString(0), it.getString(1), target) ?: data }
                store(data); picked.clear(); render()
            }
            bar.visibility = if (picking) View.VISIBLE else View.GONE
            if (picking) listOf<Pair<String, () -> Unit>>(
                "Hapus" to {
                    FBuilder(a) { AppStyle.Pal(s) }.setTitle(Lang.t("Hapus ${picked.size} bookmark?", "Delete ${picked.size} bookmarks?"))
                        .setPositiveButton("Hapus") { _, _ ->
                            var data = load()
                            picked.forEach { u -> data = core.bmRemove(data, u) ?: data }
                            store(data); picked.clear(); render()
                        }.setNegativeButton("Batal", null).show()
                    Unit
                },
                "Pindahkan" to {
                    val all = folders(tree())
                    val labels = listOf("Bookmark") + all + Lang.t("+ Folder baru", "+ New folder")
                    FBuilder(a) { AppStyle.Pal(s) }.setTitle("Pindahkan ke").setItems(labels.toTypedArray()) { _, i ->
                        when {
                            i == 0 -> moveTo("")
                            i <= all.size -> moveTo(all[i - 1])
                            else -> ask("Folder baru", "") { n -> core.bmFolder(load(), "", n)?.let(store); moveTo(n) }
                        }
                    }.setNegativeButton("Batal", null).show()
                    Unit
                },
                "Bagikan" to {
                    val links = chosen.joinToString("\n") { it.getString(1) }
                    a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, links), null))
                },
                "Buka" to {
                    val pages = chosen.map { it.getString(0) to it.getString(1) }
                    d.dismiss(); openMany(pages)
                },
            ).forEachIndexed { n, (label, run) ->
                if (n > 0) bar.addView(View(a).apply { setBackgroundColor(s.outlineVariant) }, LinearLayout.LayoutParams(1, dp(20)))
                bar.addView(link(label, run), LinearLayout.LayoutParams(0, -2, 1f))
            }
            AppStyle.apply(a, root)
            Lang.translateNow(root)
        }
        move = { to ->
            if (!fading) {
                fading = true
                box.animate().alpha(0f).setDuration(110).withEndAction {
                    folder = to; lastFolder = to; picked.clear(); render()
                    scroll.scrollTo(0, 0)
                    box.animate().alpha(1f).setDuration(150).withEndAction { fading = false }.start()
                }.start()
            }
        }
        // tombol kembali: batalkan pilihan dulu, lalu keluar dari folder
        d.setOnKeyListener { _, code, e ->
            if (code == android.view.KeyEvent.KEYCODE_BACK && e.action == android.view.KeyEvent.ACTION_UP && (picked.isNotEmpty() || folder.isNotEmpty())) {
                if (picked.isNotEmpty()) { picked.clear(); render() } else move("")
                true
            } else false
        }
        d.setContentView(root)
        render()
        d.window?.apply {
            setLayout(-1, -1)
            setBackgroundDrawable(ColorDrawable(page))
            statusBarColor = page; navigationBarColor = page
            @Suppress("DEPRECATION")
            if (!s.dark) decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                (if (android.os.Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        }
        d.show()
    }
}
