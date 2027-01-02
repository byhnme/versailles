package com.example.fileviewer

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Dialog susun: tekan lama lalu geser untuk memindahkan; ketuk label kanan untuk posisi/tampil. */
fun orderDialog(c: Context, pal: () -> AppStyle.Pal, sch: M3.Scheme, title: String, spec: String,
                info: Map<String, Pair<String, String>>, states: List<String>, done: (String) -> Unit) {
    val items = spec.split(',').filter { ':' in it && it.substringBeforeLast(':') in info }
        .map { it.substringBeforeLast(':') to (it.substringAfterLast(':').toIntOrNull() ?: 1) }.toMutableList()
    val d = c.resources.displayMetrics.density
    fun dp(n: Int) = (n * d).toInt()
    val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
    // Baris dibuat SEKALI. Ketuk hanya mengganti teks label, geser hanya memindahkan baris, sehingga
    // ukuran huruf dari gaya dialog tidak berubah.
    items.map { it.first }.forEach { id ->
        fun at() = items.indexOfFirst { it.first == id }
        val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(6), dp(8), dp(6)); Ed.row(this, sch) }
        row.tag = id
        row.addView(ImageView(c).apply { AppIcons.set(c, this, info.getValue(id).first, sch.onSurfaceVariant) }, LinearLayout.LayoutParams(dp(22), dp(22)))
        row.addView(TextView(c).apply { text = info.getValue(id).second; setTextColor(sch.onSurface); setPadding(dp(14), 0, dp(8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(c).apply {
            fun paint() {
                val pos = items[at()].second.coerceIn(0, states.size - 1)
                text = Lang.tr(states[pos])
                setTextColor(if (pos == 0) sch.onSurfaceVariant else sch.primary)
            }
            gravity = Gravity.CENTER; setPadding(dp(12), dp(8), dp(12), dp(8)); Ed.row(this, sch)
            paint()
            setOnClickListener { val i = at(); items[i] = id to (items[i].second + 1) % states.size; paint() }
        })
        row.setOnLongClickListener { v -> v.startDragAndDrop(null, View.DragShadowBuilder(v), id, 0); true }
        row.setOnDragListener { _, e ->
            val from = e.localState as? String
            if (e.action == DragEvent.ACTION_DROP && from != null && from != id) {
                val src = items.indexOfFirst { it.first == from }
                val dst = at()
                if (src >= 0) box.post {
                    items.add(dst, items.removeAt(src))
                    val moved = box.getChildAt(src)
                    box.removeViewAt(src); box.addView(moved, dst)
                }
            }
            true
        }
        box.addView(row, LinearLayout.LayoutParams(-1, dp(48)))
    }
    FBuilder(c, pal = pal).setTitle(title).setView(ScrollView(c).apply { addView(box) })
        .setPositiveButton("Simpan") { _, _ -> done(items.joinToString(",") { "${it.first}:${it.second}" }) }
        .setNeutralButton("Bawaan") { _, _ -> done("") }
        .setNegativeButton("Batal", null).show()
}

/** Unduhan terjadwal lewat AlarmManager. Daftarnya disimpan agar bisa dibatalkan. */
object Schedule {
    fun list(c: Context) = c.getSharedPreferences("sched", 0)

    private fun pending(c: Context, id: String, fill: Intent.() -> Unit = {}): PendingIntent {
        val i = Intent(c, DownloadService::class.java).setData(Uri.parse("sched:$id")).apply(fill)
        val f = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(c, 0, i, f) else PendingIntent.getService(c, 0, i, f)
    }

    fun add(c: Context, at: Long, url: String, name: String, headers: String, dns: Boolean, hls: Boolean, src: String, tree: String) {
        val id = java.util.UUID.randomUUID().toString()
        val p = pending(c, id) {
            putExtra("url", url); putExtra("name", name); putExtra("headers", headers)
            putExtra("dns", dns); putExtra("hls", hls); putExtra("src", src); putExtra("tree", tree)
        }
        val am = c.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        val time = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(at))
        list(c).edit().putString(id, "$time · $name").apply()
    }

    fun cancel(c: Context, id: String) {
        c.getSystemService(AlarmManager::class.java).cancel(pending(c, id))
        list(c).edit().remove(id).apply()
    }
}
