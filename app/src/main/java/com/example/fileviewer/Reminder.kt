package com.example.fileviewer

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar

/** Pengingat target baca harian: satu notifikasi per hari pada jam pilihan, hanya bila target belum tercapai. */
class ReadReminder : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) { schedule(c); return }
        val goal = ReadStats.goal(c)
        if (goal <= 0 || ReadStats.todaySec(c) >= goal * 60) return
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("read_goal", "Pengingat baca", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            @Suppress("DEPRECATION")
            val b = if (android.os.Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(c, "read_goal") else android.app.Notification.Builder(c)
            val left = goal - ReadStats.todaySec(c) / 60
            nm.notify(4107, b.setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle("Waktunya membaca")
                .setContentText("Tinggal $left menit lagi untuk target hari ini.").setContentIntent(open).setAutoCancel(true).build())
        } catch (e: Throwable) { }
    }

    companion object {
        private fun sp(c: Context) = c.getSharedPreferences("s", 0)
        fun hour(c: Context) = sp(c).getInt("remindAt", -1)   // menit sejak tengah malam; -1 = mati

        fun set(c: Context, minuteOfDay: Int) { sp(c).edit().putInt("remindAt", minuteOfDay).apply(); schedule(c) }

        fun schedule(c: Context) {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(c, 0, Intent(c, ReadReminder::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.cancel(pi)
            val m = hour(c)
            if (m < 0) return
            val at = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60); set(Calendar.SECOND, 0) }
            if (at.timeInMillis <= System.currentTimeMillis()) at.add(Calendar.DAY_OF_YEAR, 1)
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, at.timeInMillis, AlarmManager.INTERVAL_DAY, pi)
        }
    }
}
