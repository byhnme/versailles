package com.example.fileviewer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.Executors

/** Unduhan lewat Rust (dl.rs) sebagai layanan latar depan, supaya tetap jalan saat aplikasi ditinggalkan. */
class DownloadService : Service() {
    class Task(val id: Int, val url: String, val name: String, val headers: String, val dns: Boolean, val hls: Boolean, val src: String, val tree: String) {
        var tries = 0
        var waiting = false
        val logId = "rs:$id:${System.currentTimeMillis()}"
        var paused = false
        var cancelled = false
        var running = false   // pekerja Rust masih memegang berkas sementara
        var info = ""
        var permille = 0
    }

    /** Semua isinya hanya disentuh di thread utama. */
    companion object {
        /** Ada unduhan yang sedang berjalan atau menunggu giliran. */
        fun busy() = try { tasks.values.toList().any { !it.cancelled && (it.running || it.waiting || it.paused) } } catch (e: Exception) { true }

        val tasks = LinkedHashMap<String, Task>()   // kunci: logId
        var onChange: (() -> Unit)? = null
        var onEvent: ((String) -> Unit)? = null
        var lastEvent = ""

        fun start(c: Context, url: String, name: String, headers: String, useDns: Boolean, hls: Boolean, src: String, tree: String = "") {
            ContextCompat.startForegroundService(c, Intent(c, DownloadService::class.java)
                .putExtra("url", url).putExtra("name", name).putExtra("headers", headers)
                .putExtra("dns", useDns).putExtra("hls", hls).putExtra("src", src).putExtra("tree", tree))
        }

        /** [what]: "pause", "resume", atau "cancel". */
        fun control(c: Context, logId: String, what: String) {
            c.startService(Intent(c, DownloadService::class.java).setAction(what).putExtra("task", logId))
        }
    }

    private val core = EpubCore()
    private val pool = Executors.newFixedThreadPool(2) as java.util.concurrent.ThreadPoolExecutor

    private fun resizePool() {
        val n = getSharedPreferences("browser", 0).getInt("parallel", 2).coerceIn(1, 6)
        if (n > pool.maximumPoolSize) { pool.maximumPoolSize = n; pool.corePoolSize = n }
        else { pool.corePoolSize = n; pool.maximumPoolSize = n }
    }
    private val main = Handler(Looper.getMainLooper())
    private var nextId = (System.currentTimeMillis() % 100000).toInt() + 1000
    private val nm by lazy { getSystemService(NOTIFICATION_SERVICE) as NotificationManager }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(title: String, text: String) = NotificationCompat.Builder(this, "unduhan")
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(text).setOnlyAlertOnce(true).setSilent(true)

    private fun partFile(url: String) = File(getExternalFilesDir(null) ?: filesDir, "part-" + Integer.toHexString(url.hashCode()))

    private fun action(t: Task, what: String): PendingIntent = PendingIntent.getService(this, t.id * 3 + what.length,
        Intent(this, DownloadService::class.java).setAction(what).setData(Uri.parse("task:${t.id}/$what")).putExtra("task", t.logId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun show(t: Task, permille: Int = t.permille) {
        val pct = if (permille > 0) "${permille / 10}% · " else ""
        val b = note(pct + t.name, if (t.paused) "Dijeda · ${t.info}" else t.info.ifEmpty { "Menunggu…" })
        if (t.paused) b.addAction(0, "Lanjutkan", action(t, "resume"))
        else b.setProgress(1000, permille, permille == 0).setOngoing(true).addAction(0, "Jeda", action(t, "pause"))
        b.addAction(0, "Batalkan", action(t, "cancel"))
        nm.notify(t.id, b.build())
    }

    private val tick = object : Runnable {
        override fun run() {
            var any = false
            for (t in tasks.values) if (t.running && !t.paused && !t.cancelled) {
                any = true
                val p = (core.dlProgress(t.id) ?: "0,0,0").split(",")
                val done = p[0].toLongOrNull() ?: 0L
                val total = p.getOrNull(1)?.toLongOrNull() ?: 0L
                val permille = p.getOrNull(2)?.toIntOrNull() ?: 0
                if (done > 0) {
                    t.permille = permille
                    t.info = (if (permille > 0) "${permille / 10}% · " else "") + "%.1f MB".format(done / 1048576.0) +
                        (if (total > 0) " dari %.1f MB".format(total / 1048576.0) else "")
                }
                show(t)
            }
            if (any) { onChange?.invoke(); main.postDelayed(this, 1000) }
        }
    }

    private fun log(t: Task, status: String, uri: String = "", name: String = t.name) =
        WebLog.download(this, t.logId, name, t.url, status, uri, t.src)

    private fun stopIfIdle() {
        if (tasks.values.none { it.running || it.waiting }) { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    private fun event(s: String) { lastEvent = s; onEvent?.invoke(s) }

    private fun forget(t: Task) {
        tasks.remove(t.logId); nm.cancel(t.id)
        val part = partFile(t.url); part.delete(); File(part.path + ".seg").delete()
        WebLog.remove(this, true, t.logId)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) {
            nm.deleteNotificationChannel("unduh")
            nm.createNotificationChannel(NotificationChannel("unduhan", "Unduhan", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null); enableVibration(false) })
        }
        val what = intent?.action
        if (what != null) {
            val t = tasks[intent.getStringExtra("task")]
            if (t != null) when {
                what == "pause" && !t.paused -> { t.paused = true; if (t.running) core.dlCancel(t.id); log(t, "jeda"); show(t) }
                what == "resume" && t.paused -> {
                    t.paused = false; log(t, "berjalan")
                    foreground(); if (!t.running) launch(t)
                    show(t)
                }
                what == "cancel" -> {
                    t.cancelled = true; nm.cancel(t.id)
                    // bila pekerja masih jalan, berkas dibuang setelah ia berhenti
                    if (t.running) { core.dlCancel(t.id); WebLog.remove(this, true, t.logId) } else forget(t)
                }
            }
            onChange?.invoke()
            stopIfIdle()
            return START_NOT_STICKY
        }
        foreground()
        resizePool()
        intent?.data?.takeIf { it.scheme == "sched" }?.let { Schedule.list(this).edit().remove(it.schemeSpecificPart).apply() }
        val url = intent?.getStringExtra("url")
        if (intent == null || url == null) { stopIfIdle(); return START_NOT_STICKY }
        val old = tasks.values.firstOrNull { it.url == url && !it.cancelled }
        if (old != null) {
            if (old.paused) control(this, old.logId, "resume") else stopIfIdle()
            return START_NOT_STICKY
        }
        val t = Task(nextId++, url, intent.getStringExtra("name") ?: "berkas", intent.getStringExtra("headers") ?: "",
            intent.getBooleanExtra("dns", false), intent.getBooleanExtra("hls", false), intent.getStringExtra("src") ?: "browser", intent.getStringExtra("tree") ?: "")
        tasks[t.logId] = t
        log(t, "berjalan")
        event("Unduhan dimulai: ${t.name}")
        launch(t)
        show(t)
        onChange?.invoke()
        return START_NOT_STICKY
    }

    private fun foreground() = ServiceCompat.startForeground(this, 71, note("Versailles", "Unduhan aktif").setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build(),
        if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)

    private fun launch(t: Task) {
        t.running = true
        main.removeCallbacks(tick); main.postDelayed(tick, 500)
        pool.execute {
            val part = partFile(t.url)
            var saved: Pair<Uri, String>? = null
            val result = try {
                val r = if (t.paused || t.cancelled) "ERR:dibatalkan" else core.dlRun(t.id, t.url, t.headers, t.dns, t.hls, part.absolutePath) ?: "ERR:gagal"
                if (r.startsWith("OK:")) {
                    val ext = r.substring(3)
                    saved = publish(part, if (ext == "file") t.name else "${t.name}.$ext", t.tree)
                }
                r
            } catch (e: Throwable) { "ERR:" + (e.message ?: e.javaClass.simpleName) }
            main.post {
                t.running = false
                val done = saved
                when {
                    done != null -> {
                        tasks.remove(t.logId); nm.cancel(t.id)
                        log(t, "selesai", done.first.toString(), done.second)
                        event("Unduhan selesai: ${done.second}")
                        nm.notify(t.id + 500000, note(done.second, "Selesai").setSmallIcon(android.R.drawable.stat_sys_download_done).build())
                    }
                    t.cancelled -> forget(t)
                    t.paused -> show(t)
                    // dijeda lalu segera dilanjutkan: pekerja lama baru berhenti sekarang, jalankan lagi
                    result == "ERR:dibatalkan" -> launch(t)
                    t.tries < 100 -> {   // otomatis, maksimal 100 kali
                        t.tries++; t.waiting = true
                        t.info = "Coba ulang otomatis ${t.tries}/100"; show(t)
                        main.postDelayed({
                            t.waiting = false
                            if (!t.cancelled && !t.paused && !t.running && t.logId in tasks) launch(t)
                        }, minOf(t.tries * 2000L, 30000L))
                    }
                    else -> {
                        event("Unduhan gagal: ${t.name}")
                        tasks.remove(t.logId); nm.cancel(t.id); log(t, "gagal")
                        nm.notify(t.id + 500000, note(t.name, "Gagal: " + result.removePrefix("ERR:")).build())
                    }
                }
                onChange?.invoke()
                stopIfIdle()
            }
        }
    }

    /** Pindahkan hasil ke folder Download. */
    private fun publish(part: File, name: String, tree: String): Pair<Uri, String> {
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = when (ext) { "ts" -> "video/mp2t"; "epub" -> "application/epub+zip"; else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream" }
        if (tree.isNotEmpty()) {
            val root = Uri.parse(tree)
            val dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(root, android.provider.DocumentsContract.getTreeDocumentId(root))
            val uri = android.provider.DocumentsContract.createDocument(contentResolver, dir, mime, name) ?: throw java.io.IOException("tidak bisa membuat berkas")
            contentResolver.openOutputStream(uri)!!.use { out -> part.inputStream().use { it.copyTo(out) } }
            part.delete()
            return uri to name
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime); put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException("tidak bisa membuat berkas")
            contentResolver.openOutputStream(uri)!!.use { out -> part.inputStream().use { it.copyTo(out) } }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            part.delete()
            return uri to name
        }
        fun free(dir: File): File {
            var f = File(dir, name); var n = 2
            while (f.exists()) f = File(dir, name.substringBeforeLast('.') + " (${n++}).$ext")
            return f
        }
        var out = free(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        try { part.copyTo(out) } catch (e: Throwable) { out = free(part.parentFile!!); part.copyTo(out) }
        part.delete()
        return Uri.fromFile(out) to out.name
    }

    override fun onDestroy() { pool.shutdown(); super.onDestroy() }
}
