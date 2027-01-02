package com.example.fileviewer

import android.app.DownloadManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Riwayat halaman dan riwayat unduhan browser. Penyimpanan, penggabungan, pencarian, dan pengurutannya ada di Rust (weblog.rs);
 * di sini hanya jembatan dan penentuan lokasi berkas. Tanpa modul Rust semua fungsi diam saja (tidak mencatat, daftar kosong).
 */
object WebLog {
    private val core by lazy { EpubCore() }
    private val io = Executors.newSingleThreadExecutor()
    private fun ok() = EpubCore.available

    fun histPath(c: Context): String = File(c.applicationContext.filesDir, "web_history.json").path
    fun dlPath(c: Context): String = File(c.applicationContext.filesDir, "web_downloads.json").path

    /** Jalankan [f] di thread latar tunggal (urut), supaya tulis berkas tidak menahan layar. */
    fun bg(f: () -> Unit) {
        try { io.execute { try { f() } catch (e: Throwable) { } } } catch (e: Throwable) { }
    }

    private fun pageKey(url: String) = url.substringBefore('#')

    /** Catat kunjungan halaman (alamat yang sama digabung: waktu terakhir diperbarui dan hitungan kunjungan bertambah). */
    fun visit(c: Context, url: String, title: String) {
        if (!ok() || !(url.startsWith("http://") || url.startsWith("https://"))) return
        val key = pageKey(url)
        val path = histPath(c)
        val e = JSONObject().put("id", key).put("url", key).put("title", title).put("ts", System.currentTimeMillis()).toString()
        bg { core.logUpsert(path, e, true, 3000) }
    }

    /** Judul halaman sering baru datang setelah halaman selesai dimuat: perbarui catatan yang sudah ada. */
    fun retitle(c: Context, url: String, title: String) {
        if (!ok() || title.isBlank() || !url.startsWith("http")) return
        val key = pageKey(url)
        val path = histPath(c)
        val p = JSONObject().put("title", title).toString()
        bg { core.logPatch(path, key, p) }
    }

    /** Catat atau perbarui satu unduhan. [dm] = id DownloadManager (unduhan browser), -1 bila bukan. */
    fun download(c: Context, id: String, name: String, url: String, status: String, uri: String, src: String, dm: Long = -1) {
        if (!ok()) return
        val o = JSONObject().put("id", id).put("name", name).put("url", url).put("status", status).put("uri", uri)
            .put("src", src).put("ts", System.currentTimeMillis())
        if (dm >= 0) o.put("dm", dm)
        val path = dlPath(c)
        val s = o.toString()
        bg { core.logUpsert(path, s, false, 500) }
    }

    fun tzOffsetMin(): Int = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000

    /** Hari ke-n sejak 1970 pada zona waktu perangkat (dibandingkan dengan field "day" tiap catatan). */
    fun today(): Long = Math.floorDiv(System.currentTimeMillis() + tzOffsetMin() * 60000L, 86400000L)

    /** Daftar catatan terbaru dulu. [limit] 0 = semua. */
    fun list(c: Context, downloads: Boolean, query: String, limit: Int): List<JSONObject> {
        if (!ok()) return emptyList()
        val raw = try { core.logList(if (downloads) dlPath(c) else histPath(c), query, limit, tzOffsetMin()) } catch (e: Throwable) { null } ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getJSONObject(it) }
        } catch (e: Exception) { emptyList() }
    }

    fun remove(c: Context, downloads: Boolean, id: String) {
        if (ok()) try { core.logRemove(if (downloads) dlPath(c) else histPath(c), id) } catch (e: Throwable) { }
    }

    fun clear(c: Context, downloads: Boolean) {
        if (ok()) try { core.logClear(if (downloads) dlPath(c) else histPath(c)) } catch (e: Throwable) { }
    }

    /** Tulis perubahan yang masih tertahan di memori ke berkas (dipanggil saat layar dijeda atau ditutup). */
    fun flush(c: Context) {
        if (!ok()) return
        val h = histPath(c); val d = dlPath(c)
        bg { core.logFlush(h); core.logFlush(d) }
    }

    /** Unduhan browser yang masih "berjalan": cek hasilnya ke DownloadManager lalu perbarui statusnya. */
    fun refreshDownloads(c: Context) {
        if (!ok()) return
        val dm = try { c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager } catch (e: Throwable) { return }
        val path = dlPath(c)
        for (e in list(c, true, "", 0)) {
            if (e.optString("status") != "berjalan") continue
            val id = e.optLong("dm", -1)
            if (id < 0) continue
            var status: String? = null
            try {
                dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
                    status = if (!cur.moveToFirst()) "gagal"   // sudah dihapus dari pengelola unduhan
                    else when (cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                        DownloadManager.STATUS_SUCCESSFUL -> "selesai"
                        DownloadManager.STATUS_FAILED -> "gagal"
                        else -> null
                    }
                }
            } catch (t: Throwable) { }
            val st = status ?: continue
            try { core.logPatch(path, e.optString("id"), JSONObject().put("status", st).toString()) } catch (t: Throwable) { }
        }
    }
}

/**
 * Pemblokir iklan browser. Mesin filternya ada di Rust (adblock.rs): daftar bawaan (assets/adblock_default.txt), daftar hasil
 * "Perbarui daftar filter", dan aturan buatan pengguna digabung lalu dimuat sekali; tiap permintaan WebView dicocokkan lewat adblockBlock.
 */
object AdBlock {
    private val core by lazy { EpubCore() }
    @Volatile var ready = false
    @Volatile var enabled = true
    @Volatile var rules = 0
    @Volatile var total = 0   // jumlah permintaan yang diblokir sejak aplikasi dibuka
    @Volatile private var off: Set<String> = emptySet()

    private val listUrls = listOf("https://easylist.to/easylist/easylist.txt", "https://easylist.to/easylist/easyprivacy.txt",
        "https://filters.adtidy.org/extension/ublock/filters/11.txt",   // AdGuard iklan seluler
        "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt")   // iklan situs Indonesia

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("browser", 0)

    fun init(c: Context) {
        val s = sp(c)
        enabled = s.getBoolean("adOn", true)
        off = (s.getString("adOff", "") ?: "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (EpubCore.available && !ready) reload(c)
        // daftar filter diunduh otomatis: pertama kali, lalu seminggu sekali
        val f = File(c.filesDir, "adblock_list.txt")
        if (enabled && EpubCore.available && System.currentTimeMillis() - f.lastModified() > 7L * 86_400_000) update(c.applicationContext) { }
    }

    fun setEnabled(c: Context, v: Boolean) { enabled = v; sp(c).edit().putBoolean("adOn", v).apply() }

    fun siteOff(host: String): Boolean = EpubCore.available && off.isNotEmpty() && core.siteOff(off.joinToString("\n"), host)

    fun setSiteOff(c: Context, host: String, v: Boolean) {
        val h = host.removePrefix("www.").lowercase()
        if (h.isEmpty()) return
        val n = off.filter { it != h }.toMutableSet()
        if (v) n.add(h)
        off = n
        sp(c).edit().putString("adOff", n.joinToString("\n")).apply()
    }

    fun custom(c: Context): String = sp(c).getString("adCustom", "") ?: ""
    fun setCustom(c: Context, t: String) { sp(c).edit().putString("adCustom", t).apply() }

    private fun buildRules(c: Context): String {
        val sb = StringBuilder()
        try { c.assets.open("adblock_default.txt").bufferedReader().use { sb.append(it.readText()).append('\n') } } catch (e: Exception) { }
        try {
            val f = File(c.filesDir, "adblock_list.txt")
            if (f.exists()) sb.append(f.readText()).append('\n')
        } catch (e: Exception) { }
        sb.append(custom(c)).append('\n')
        return sb.toString()
    }

    /** Muat ulang semua aturan (di thread latar). [done] dipanggil di thread latar dengan jumlah aturan, atau -1 bila gagal. */
    fun reload(c: Context, done: ((Int) -> Unit)? = null) {
        if (!EpubCore.available) { done?.invoke(-1); return }
        val app = c.applicationContext
        WebLog.bg {
            val n = try { core.adblockLoad(buildRules(app)) } catch (e: Throwable) { -1 }
            rules = n; ready = n >= 0
            done?.invoke(n)
        }
    }

    /** Unduh daftar filter publik (EasyList + EasyPrivacy), simpan, lalu muat ulang. [done] dipanggil di thread latar dengan pesan hasil. */
    fun update(c: Context, done: (String) -> Unit) {
        if (!EpubCore.available) { done(Lang.t("Modul Rust tidak termuat; pemblokir iklan tidak tersedia.", "Rust module not loaded; ad blocker unavailable.")); return }
        val app = c.applicationContext
        Thread {
            val sb = StringBuilder()
            var okCount = 0
            for (u in listUrls) {
                try {
                    val con = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                    con.connectTimeout = 15000; con.readTimeout = 30000
                    con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) FileViewer")
                    if (con.responseCode == 200) {
                        val t = con.inputStream.bufferedReader().use { it.readText() }
                        if (t.length in 1000..20_000_000 && (t.startsWith("[Adblock") || t.contains("! Title"))) { sb.append(t).append('\n'); okCount++ }
                    }
                    con.disconnect()
                } catch (e: Exception) { }
            }
            if (okCount == 0) { done("Gagal mengunduh daftar filter. Periksa sambungan internet."); return@Thread }
            try {
                val tmp = File(app.filesDir, "adblock_list.txt.tmp")
                val dst = File(app.filesDir, "adblock_list.txt")
                tmp.writeText(sb.toString())
                if (!tmp.renameTo(dst)) { dst.delete(); tmp.renameTo(dst) }
            } catch (e: Exception) { done(Lang.t("Daftar terunduh tetapi gagal disimpan.", "List downloaded but couldn't be saved.")); return@Thread }
            val n = try { core.adblockLoad(buildRules(app)) } catch (e: Throwable) { -1 }
            rules = n; ready = n >= 0
            done(if (n >= 0) Lang.t("Daftar filter diperbarui: $n aturan aktif", "Filter list updated: $n active rules") else Lang.t("Daftar tersimpan tetapi gagal dimuat", "List saved but couldn't be loaded"))
        }.start()
    }

    /** true bila permintaan ini harus diblokir (dipanggil dari thread WebView; hanya baca). */
    fun shouldBlock(url: String, pageHost: String): Boolean {
        if (!enabled || !ready) return false
        if (siteOff(pageHost)) return false
        val b = try { core.adblockBlock(url, pageHost) } catch (e: Throwable) { false }
        if (b) total++
        return b
    }

    /** Pindah halaman ke situs iklan (popunder, pengalihan). */
    fun isPopup(url: String, pageHost: String): Boolean {
        if (!enabled || !ready || siteOff(pageHost)) return false
        val b = try { core.adblockPopup(url, pageHost) } catch (e: Throwable) { false }
        if (b) total++
        return b
    }

    /** CSS penyembunyi sisa kotak iklan untuk halaman di [host]; kosong bila pemblokir mati atau situs dikecualikan. */
    fun css(host: String): String {
        if (!enabled || !ready || siteOff(host)) return ""
        return try { core.adblockCss(host) ?: "" } catch (e: Throwable) { "" }
    }
}
