package com.example.fileviewer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Pembaruan Wattpad otomatis: secara berkala (JobScheduler) memeriksa semua cerita yang pernah diunduh lewat aplikasi ini
 * dan memberi notifikasi bila ada bab baru. Yang diperiksa hanya daftar bab; pengunduhan bab baru tetap lewat tombol
 * Perbarui di layar Unduh Wattpad (bab lama dipakai dari cache, hanya bab baru yang diambil).
 */
object WpWatch {
    const val JOB_ID = 7301
    const val CHANNEL = "wp_update"

    class Result(val sid: String, val title: String, val newCount: Int, val total: Int, val newTitles: List<String>)

    fun enabled(c: Context): Boolean = c.getSharedPreferences("s", 0).getBoolean("wpAuto", false)
    fun hours(c: Context): Int = c.getSharedPreferences("s", 0).getInt("wpEvery", 12)
    fun wifiOnly(c: Context): Boolean = c.getSharedPreferences("s", 0).getBoolean("wpWifi", false)
    fun lastCheck(c: Context): Long = c.getSharedPreferences("s", 0).getLong("wpLastCheck", 0L)

    /** Pasang (atau batalkan) jadwal sesuai pengaturan. Dengan force = false, jadwal yang sudah sama tidak dipasang ulang. */
    fun schedule(c: Context, force: Boolean = false) {
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (!enabled(c)) {
                js.cancel(JOB_ID)
                return
            }
            val every = hours(c).coerceIn(1, 168) * 3600_000L
            val key = every.toString() + "|" + wifiOnly(c)
            val sp = c.getSharedPreferences("s", 0)
            if (!force && js.getPendingJob(JOB_ID) != null && sp.getString("wpJobKey", "") == key) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(c, WpUpdateJob::class.java))
                .setRequiredNetworkType(if (wifiOnly(c)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(every)
                .setPersisted(true)
                .build()
            if (js.schedule(info) == JobScheduler.RESULT_SUCCESS) sp.edit().putString("wpJobKey", key).apply()
        } catch (e: Exception) {
            // jadwal gagal dipasang (mis. izin boot ditolak): pengecekan manual tetap bisa dipakai
        }
    }

    fun httpGet(url: String): String? {
        for (i in 0 until 3) {
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 20000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36")
                val code = c.responseCode
                if (code == 200) {
                    val b = c.inputStream.use { it.readBytes() }
                    c.disconnect()
                    return String(b, Charsets.UTF_8)
                }
                c.disconnect()
                if (code == 429 || code in 500..504) {
                    Thread.sleep(2000L * (i + 1))
                    continue
                }
                return null
            } catch (e: Exception) {
                Thread.sleep(1500L * (i + 1))
            }
        }
        return null
    }

    /** Periksa semua cerita yang sudah diunduh. Satu hasil per cerita yang daftar babnya berhasil diambil. */
    fun checkAll(c: Context, cancel: () -> Boolean = { false }, onProgress: (String) -> Unit = {}): List<Result> {
        val root = java.io.File(c.filesDir, "wp")
        val dirs = (root.listFiles() ?: emptyArray()).filter { it.isDirectory && java.io.File(it, "state.json").exists() }
        val out = ArrayList<Result>()
        for (d in dirs) {
            if (cancel()) break
            val st = try { JSONObject(java.io.File(d, "state.json").readText()) } catch (e: Exception) { continue }
            if (st.optString("kind") == "link") continue   // cerita dari tautan web tidak punya API bab Wattpad; diperbarui lewat tombol Perbarui
            val sid = st.optString("sid", d.name).ifEmpty { d.name }
            val title = st.optString("title", sid)
            onProgress(title)
            val oldIds = HashSet<String>()
            val parts = st.optJSONArray("parts")
            if (parts != null) for (i in 0 until parts.length()) oldIds.add(parts.getJSONObject(i).optString("id"))
            val fields = java.net.URLEncoder.encode("id,title,parts(id,title)", "UTF-8")
            val body = httpGet("https://www.wattpad.com/api/v3/stories/" + sid + "?fields=" + fields) ?: continue
            val info = try { JSONObject(body) } catch (e: Exception) { continue }
            val rp = info.optJSONArray("parts") ?: continue
            if (rp.length() == 0) continue
            val fresh = ArrayList<String>()
            for (i in 0 until rp.length()) {
                val p = rp.getJSONObject(i)
                if (p.opt("id").toString() !in oldIds) fresh.add(p.optString("title", "").ifEmpty { "Bab " + (i + 1) })
            }
            out.add(Result(sid, title, fresh.size, rp.length(), fresh))
        }
        c.getSharedPreferences("s", 0).edit().putLong("wpLastCheck", System.currentTimeMillis()).apply()
        return out
    }

    /** Kirim notifikasi untuk satu cerita. Jumlah bab yang sama tidak diberitahukan dua kali. Mengembalikan true bila dikirim. */
    fun notifyNew(c: Context, r: Result): Boolean {
        if (r.newCount <= 0) return false
        val sp = c.getSharedPreferences("wpwatch", 0)
        val k = "n_" + r.sid
        if (sp.getInt(k, -1) == r.total) return false
        val nm = NotificationManagerCompat.from(c)
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "Bab baru Wattpad", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = Lang.t("Pemberitahuan saat cerita yang sudah diunduh punya bab baru", "Notifies when downloaded stories have new chapters")
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val open = Intent(c, ToolsActivity::class.java).putExtra("mode", "wattpad")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(c, r.sid.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val names = r.newTitles.take(3).joinToString(", ") + (if (r.newTitles.size > 3) ", …" else "")
        val text = r.newCount.toString() + " bab baru: " + names
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(r.title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text + Lang.t("\nBuka Unduh Cerita lalu tekan Perbarui untuk mengambilnya.", "\nOpen Download Story and press Update to fetch them.")))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        return try {
            nm.notify(r.sid.hashCode(), n)
            sp.edit().putInt(k, r.total).apply()
            true
        } catch (e: SecurityException) {
            false
        }
    }
}

/** Pekerjaan berkala: periksa bab baru semua cerita yang diunduh, lalu beri notifikasi. */
class WpUpdateJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val ctx = applicationContext
        thread {
            try {
                val res = WpWatch.checkAll(ctx, { stopped })
                for (r in res) if (!stopped) WpWatch.notifyNew(ctx, r)
            } catch (e: Throwable) {
                // dicoba lagi pada jadwal berikutnya
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }
}
