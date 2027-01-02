package com.example.fileviewer

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import kotlin.concurrent.thread

/** Pemberitahuan versi baru. Pemeriksaan ada di Rust (update.rs); di sini hanya jadwal, notifikasi, dan dialog. */
object UpdateCheck {
    private const val JOB_ID = 7302
    private const val CHANNEL = "app_update"

    class Info(val code: Long, val name: String, val url: String, val apk: String, val newer: Boolean)

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** Build lokal tanpa nama repo tidak memeriksa apa pun. */
    val configured get() = BuildConfig.UPDATE_REPO.isNotEmpty() && EpubCore.available

    fun enabled(c: Context) = prefs(c).getBoolean("auto", true)

    fun setEnabled(a: Activity, on: Boolean) {
        prefs(a).edit().putBoolean("auto", on).apply()
        if (on) askPermission(a)
        schedule(a)
    }

    private fun askPermission(a: Activity) {
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            a.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 22)
    }

    /** Jadwal latar tiap 6 jam (Android bisa menundanya untuk menghemat baterai). */
    fun schedule(c: Context) {
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (!configured || !enabled(c)) { js.cancel(JOB_ID); return }
            if (js.getPendingJob(JOB_ID) != null) return
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, UpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 3600_000L)
                .setPersisted(true)
                .build())
        } catch (e: Exception) {
            // jadwal gagal: pemeriksaan saat aplikasi dibuka tetap berjalan
        }
    }

    /** Dipanggil di thread latar. null = gagal (tanpa internet, belum ada rilis, dsb.). */
    fun fetch(): Info? = try {
        EpubCore().updateCheck(BuildConfig.UPDATE_REPO, BuildConfig.VERSION_CODE.toLong())?.let {
            val o = JSONObject(it)
            Info(o.getLong("code"), o.optString("name"), o.getString("url"), o.optString("apk"), o.getBoolean("newer"))
        }
    } catch (e: Throwable) { null }

    /** Saat aplikasi dibuka: paling sering sekali per 15 menit; dialog muncul sekali untuk tiap versi. */
    fun onResume(a: Activity) {
        if (!configured) return
        // kembali dari layar izin "pasang aplikasi": lanjutkan pembaruan yang tertunda
        pending?.let { i -> pending = null; if (canInstall(a)) update(a, i) }
        if (!enabled(a)) return
        val p = prefs(a)
        if (!p.getBoolean("asked", false) && a.getSharedPreferences("s", 0).getBoolean("intro_done", false)) {
            p.edit().putBoolean("asked", true).apply()
            askPermission(a)
        }
        val now = System.currentTimeMillis()
        if (now - p.getLong("last", 0L) < 15 * 60_000L) return
        p.edit().putLong("last", now).apply()
        thread {
            val i = fetch() ?: return@thread
            if (i.newer) a.runOnUiThread { if (!a.isFinishing && !a.isDestroyed && p.getLong("shown", 0L) != i.code) dialog(a, i) }
        }
    }

    fun checkNow(a: Activity) {
        if (!configured) { Toast.makeText(a, Lang.t("Pemeriksaan pembaruan tidak tersedia di build ini", "Update check is not available in this build"), Toast.LENGTH_LONG).show(); return }
        Toast.makeText(a, Lang.t("Memeriksa pembaruan…", "Checking for updates…"), Toast.LENGTH_SHORT).show()
        thread {
            val i = fetch()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                when {
                    i == null -> Toast.makeText(a, Lang.t("Gagal memeriksa pembaruan", "Could not check for updates"), Toast.LENGTH_LONG).show()
                    i.newer -> dialog(a, i)
                    else -> Toast.makeText(a, Lang.t("Aplikasi sudah versi terbaru", "You have the latest version"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun label(i: Info) = i.name + " (build " + i.code + ")"

    private fun dialog(a: Activity, i: Info) {
        prefs(a).edit().putLong("shown", i.code).apply()
        AlertDialog.Builder(a)
            .setTitle(Lang.t("Pembaruan tersedia", "Update available"))
            .setMessage(Lang.t("Versi " + label(i) + " sudah ada. Versi terpasang: " + BuildConfig.VERSION_NAME + ".",
                "Version " + label(i) + " is out. Installed version: " + BuildConfig.VERSION_NAME + "."))
            .setPositiveButton(Lang.t("Perbarui sekarang", "Update now")) { _, _ -> update(a, i) }
            .setNegativeButton(Lang.t("Nanti", "Later"), null)
            .show()
    }

    // ---------- unduh dan pasang ----------
    private var pending: Info? = null
    @Volatile private var busy = false

    fun canInstall(c: Context) = Build.VERSION.SDK_INT < 26 || c.packageManager.canRequestPackageInstalls()

    private fun update(a: Activity, i: Info) {
        if (!canInstall(a)) {
            pending = i
            Toast.makeText(a, Lang.t("Izinkan Versailles memasang aplikasi, lalu kembali", "Allow Versailles to install apps, then come back"), Toast.LENGTH_LONG).show()
            try { a.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))) } catch (e: Exception) { pending = null }
            return
        }
        Toast.makeText(a, Lang.t("Mengunduh pembaruan…", "Downloading update…"), Toast.LENGTH_LONG).show()
        val ctx = a.applicationContext
        thread {
            if (!downloadAndInstall(ctx, i)) a.runOnUiThread {
                Toast.makeText(ctx, Lang.t("Pembaruan gagal. Coba lagi.", "Update failed. Try again."), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Di thread latar. Android sendiri menolak APK yang tanda tangannya berbeda dari yang terpasang. */
    fun downloadAndInstall(c: Context, i: Info): Boolean {
        synchronized(this) { if (busy) return true; busy = true }
        val apk = java.io.File(c.cacheDir, "update.apk")
        return try {
            if (EpubCore().updateDownload(i.apk, BuildConfig.UPDATE_REPO, apk.path) != "ok") false
            else {
                val installer = c.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(c.packageName)
                // Android 12+: aplikasi yang memperbarui dirinya sendiri boleh tanpa konfirmasi, bila sistem mengizinkan
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = installer.createSession(params)
                installer.openSession(id).use { s ->
                    s.openWrite("app.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    s.commit(PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java), flags).intentSender)
                }
                true
            }
        } catch (e: Exception) {
            false
        } finally {
            apk.delete()
            busy = false
        }
    }

    /** Pasang tanpa bertanya hanya bila tidak mengganggu: aplikasi tidak sedang dipakai, tidak ada unduhan, bukan data seluler. */
    fun canAutoInstall(c: Context): Boolean {
        val net = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        return Build.VERSION.SDK_INT >= 31 && enabled(c) && canInstall(c) && !VersaillesApp.visible &&
            !DownloadService.busy() && !net.isActiveNetworkMetered &&
            // pemasangan menutup aplikasi: jangan potong Bacakan atau video yang sedang bersuara
            !(c.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).isMusicActive
    }

    /** Sistem meminta persetujuan: tampilkan langsung bila aplikasi terlihat, selain itu lewat notifikasi. */
    fun confirm(c: Context, screen: Intent) {
        screen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (VersaillesApp.visible) try { c.startActivity(screen); return } catch (e: Exception) { }
        notify(c, Lang.t("Pembaruan siap dipasang", "Update ready to install"), Lang.t("Ketuk untuk memasang.", "Tap to install."), screen)
    }

    private fun notify(c: Context, title: String, text: String, open: Intent): Boolean {
        val nm = NotificationManagerCompat.from(c)
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) c.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, Lang.t("Pembaruan aplikasi", "App updates"), NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(c, JOB_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return try {
            nm.notify(JOB_ID, NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(text).setContentIntent(pi).setAutoCancel(true).build())
            true
        } catch (e: SecurityException) { false }
    }

    /** Satu notifikasi per versi. Ketukannya membuka aplikasi, yang lalu menampilkan dialog "Perbarui sekarang". */
    fun notifyNew(c: Context, i: Info) {
        val p = prefs(c)
        if (!i.newer || p.getLong("notified", 0L) == i.code) return
        val open = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        // supaya dialog muncul lagi walau sebelumnya sudah memilih "Nanti"
        p.edit().remove("shown").remove("last").apply()
        if (notify(c, Lang.t("Pembaruan Versailles tersedia", "Versailles update available"),
                Lang.t("Versi " + label(i) + ". Ketuk untuk memperbarui.", "Version " + label(i) + ". Tap to update."), open))
            p.edit().putLong("notified", i.code).apply()
    }
}

/** Hasil pemasangan dari sistem. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val screen = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                UpdateCheck.confirm(c, screen)
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> Toast.makeText(c, Lang.t("Pemasangan pembaruan gagal", "Installing the update failed"), Toast.LENGTH_LONG).show()
        }
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val ctx = applicationContext
        thread {
            try {
                UpdateCheck.fetch()?.takeIf { it.newer }?.let {
                    // pasang sendiri bila aman; kalau tidak bisa atau gagal, cukup beri tahu
                    if (!(UpdateCheck.canAutoInstall(ctx) && UpdateCheck.downloadAndInstall(ctx, it))) UpdateCheck.notifyNew(ctx, it)
                }
            } catch (e: Throwable) { }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
