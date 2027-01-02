package com.example.fileviewer

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Toast
import java.io.File

/** SEMENTARA: pencatat gulir untuk mencari penyebab lompatan. Hapus setelah selesai. */
object GulirLog {
    private val lines = ArrayDeque<String>()

    fun add(s: String) {
        if (lines.size >= 6000) lines.removeFirst()
        lines.addLast("${SystemClock.uptimeMillis()} $s")
    }

    fun save(c: Context) {
        if (lines.isEmpty()) return
        val name = "versailles-gulir-${System.currentTimeMillis() / 1000}.txt"
        val text = lines.joinToString("\n")
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                }
                val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return
                c.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            } else File(c.getExternalFilesDir(null), name).writeText(text)
            lines.clear()
            Toast.makeText(c, "Catatan gulir disimpan: $name", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(c, "Gagal menyimpan catatan: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
