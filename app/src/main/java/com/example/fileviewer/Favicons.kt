package com.example.fileviewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

/** Ikon situs per nama host, disimpan di folder cache. Diambil dari halaman yang dibuka, atau dari /favicon.ico. */
object Favicons {
    private val memory = HashMap<String, Bitmap>()
    private val failed = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    private fun file(c: Context, host: String) = File(File(c.cacheDir, "favicons").apply { mkdirs() }, host.replace(Regex("[^A-Za-z0-9.-]"), "_") + ".png")

    fun put(c: Context, host: String, icon: Bitmap) {
        if (host.isEmpty()) return
        memory[host] = icon
        val f = file(c, host)
        pool.execute { try { f.outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Exception) { } }
    }

    /** [done] dipanggil di thread utama bila ikon ada. Panggil dari thread utama. */
    fun load(c: Context, host: String, done: (Bitmap) -> Unit) {
        if (host.isEmpty()) return
        memory[host]?.let { done(it); return }
        if (host in failed) return
        val f = file(c, host)
        val port = VideoActivity.proxyPort
        pool.execute {
            val bmp = try { BitmapFactory.decodeFile(f.path) ?: fetch(host, port)?.also { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
                catch (_: Exception) { null }
            main.post { if (bmp != null) { memory[host] = bmp; done(bmp) } else failed.add(host) }
        }
    }

    private fun fetch(host: String, port: Int): Bitmap? {
        val proxy = if (port > 0) java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", port)) else java.net.Proxy.NO_PROXY
        val con = java.net.URL("https://$host/favicon.ico").openConnection(proxy) as java.net.HttpURLConnection
        con.connectTimeout = 8000; con.readTimeout = 8000
        return try {
            if (con.responseCode != 200) return null
            val out = java.io.ByteArrayOutputStream()
            con.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 512 * 1024) return null
                }
            }
            BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        } finally { con.disconnect() }
    }
}
