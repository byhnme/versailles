package com.example.fileviewer

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Statistik membaca: waktu aktif dan jumlah kata per hari, kecepatan baca pribadi, dan target harian (menit). Disimpan di perangkat. */
object ReadStats {
    private const val DEF_WPM = 220
    private const val KEEP_DAYS = 400   // data harian disimpan setahun lebih supaya rentetan panjang tidak terpotong
    private fun sp(c: Context) = c.getSharedPreferences("rstat", 0)
    private fun day(offset: Int = 0): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(System.currentTimeMillis() - offset * 86_400_000L))

    private val core by lazy { EpubCore() }
    private fun arr(c: Context, prefix: String, n: Int) = IntArray(n) { sp(c).getInt(prefix + day(it), 0) }

    /** Hitungan statistik dikerjakan modul Rust (statscore); null bila .so tidak ada, lalu dipakai hitungan Kotlin di bawah. */
    private fun rust(c: Context, op: Int, n: Int, arg: Int = 0): Int? {
        if (!EpubCore.available) return null
        return try {
            val sec = arr(c, "s_", n)
            val words = if (op <= 1) arr(c, "w_", n) else IntArray(0)
            core.statsCalc(op, sec, words, arg).takeIf { it >= 0 }
        } catch (e: Throwable) { null }
    }

    fun addSec(c: Context, sec: Int) { val k = "s_" + day(); sp(c).edit().putInt(k, sp(c).getInt(k, 0) + sec).apply() }
    fun addWords(c: Context, w: Int) { if (w <= 0) return; val k = "w_" + day(); sp(c).edit().putInt(k, sp(c).getInt(k, 0) + w).apply() }

    fun todaySec(c: Context) = sp(c).getInt("s_" + day(), 0)
    fun todayWords(c: Context) = sp(c).getInt("w_" + day(), 0)

    /** Kata per menit rata-rata 14 hari terakhir; bila datanya belum cukup (kurang dari 2 menit / 300 kata), pakai 220. */
    fun wpm(c: Context): Int {
        rust(c, 0, 14)?.let { return it }
        var sec = 0; var words = 0
        for (i in 0 until 14) { sec += sp(c).getInt("s_" + day(i), 0); words += sp(c).getInt("w_" + day(i), 0) }
        if (sec < 120 || words < 300) return DEF_WPM
        return (words * 60 / sec).coerceIn(80, 600)
    }

    fun hasOwnSpeed(c: Context): Boolean {
        rust(c, 1, 14)?.let { return it == 1 }
        var sec = 0; var words = 0
        for (i in 0 until 14) { sec += sp(c).getInt("s_" + day(i), 0); words += sp(c).getInt("w_" + day(i), 0) }
        return sec >= 120 && words >= 300
    }

    /** Detik membaca pada hari ke-[offset] sebelum hari ini (0 = hari ini). */
    fun daySec(c: Context, offset: Int): Int = sp(c).getInt("s_" + day(offset), 0)

    /** Singkatan nama hari (Sen, Sel, …) untuk hari ke-[offset] sebelum hari ini. */
    fun dayLabel(offset: Int): String =
        SimpleDateFormat("EEE", if (Lang.english) Locale.US else Locale("id", "ID")).format(Date(System.currentTimeMillis() - offset * 86_400_000L)).take(3)

    /** Satu hari dihitung "membaca" bila waktu aktifnya minimal ini (detik). */
    const val STREAK_MIN_SEC = 60

    /**
     * Rentetan hari berturut-turut sampai hari ini. Bila hari ini belum membaca, rentetan kemarin masih dihitung
     * (rentetan baru putus kalau kemarin pun kosong).
     */
    fun streak(c: Context): Int {
        rust(c, 2, KEEP_DAYS)?.let { return it }
        var i = if (daySec(c, 0) >= STREAK_MIN_SEC) 0 else 1
        var n = 0
        while (i < KEEP_DAYS && daySec(c, i) >= STREAK_MIN_SEC) { n++; i++ }
        return n
    }

    /** Rentetan terpanjang dalam data yang tersimpan. */
    fun bestStreak(c: Context): Int {
        rust(c, 3, KEEP_DAYS)?.let { return it }
        var best = 0; var cur = 0
        for (i in KEEP_DAYS - 1 downTo 0) {
            if (daySec(c, i) >= STREAK_MIN_SEC) { cur++; if (cur > best) best = cur } else cur = 0
        }
        return best
    }

    /** Jumlah hari membaca dalam [days] hari terakhir. */
    fun activeDays(c: Context, days: Int): Int =
        rust(c, 4, KEEP_DAYS, days) ?: (0 until days).count { daySec(c, it) >= STREAK_MIN_SEC }

    fun weekSec(c: Context): Int { var s = 0; for (i in 0 until 7) s += sp(c).getInt("s_" + day(i), 0); return s }

    var goalMin: Int = 0   // dibaca/ditulis lewat fungsi di bawah
    fun goal(c: Context) = sp(c).getInt("goal", 0)
    fun setGoal(c: Context, m: Int) { sp(c).edit().putInt("goal", m.coerceIn(0, 1440)).apply() }

    /** true sekali per hari ketika target tercapai (supaya pemberitahuan tidak berulang). */
    fun goalJustReached(c: Context): Boolean {
        val g = goal(c)
        if (g <= 0 || todaySec(c) < g * 60) return false
        val k = "goalDone"
        if (sp(c).getString(k, "") == day()) return false
        sp(c).edit().putString(k, day()).apply()
        return true
    }

    /** Hapus data lebih dari [KEEP_DAYS] hari. */
    fun prune(c: Context) {
        val keep = (0 until KEEP_DAYS).map { day(it) }.toSet()
        val e = sp(c).edit()
        for (k in sp(c).all.keys) if ((k.startsWith("s_") || k.startsWith("w_")) && k.substring(2) !in keep) e.remove(k)
        e.apply()
    }
}
