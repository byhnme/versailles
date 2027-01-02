package com.example.fileviewer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.File

/** Tempat sampah aplikasi: file yang dihapus dari dalam aplikasi disalin dulu ke penyimpanan aplikasi dan baru dihapus dari lokasi aslinya.
 *  Isinya otomatis dihapus permanen setelah [DAYS] hari; sebelum itu bisa dipulihkan. */
object Trash {
    const val DAYS = 7

    class Item(val id: String, val name: String, val origUri: String, val deletedAt: Long, val size: Long)

    private fun dir(c: Context) = File(c.filesDir, "trash").apply { mkdirs() }
    fun fileOf(c: Context, it: Item) = File(dir(c), it.id + ".bin")

    fun list(c: Context): List<Item> = (dir(c).listFiles() ?: emptyArray())
        .filter { it.name.endsWith(".json") }
        .mapNotNull { f ->
            try {
                val o = JSONObject(f.readText())
                Item(f.name.removeSuffix(".json"), o.optString("name"), o.optString("uri"), o.optLong("at"), o.optLong("size"))
            } catch (e: Throwable) { null }
        }.sortedByDescending { it.deletedAt }

    /** Salin ke tempat sampah lalu hapus dari lokasi asli. false bila penyalinan atau penghapusan gagal (file asli tidak disentuh bila salinan gagal). */
    fun moveToTrash(c: Context, uri: Uri, name: String): Boolean {
        val id = System.currentTimeMillis().toString() + "_" + (Math.random() * 100000).toInt()
        val bin = File(dir(c), "$id.bin")
        try {
            c.contentResolver.openInputStream(uri)?.use { i -> bin.outputStream().use { o -> i.copyTo(o) } } ?: return false
        } catch (e: Throwable) { bin.delete(); return false }
        var ok = try { DocumentsContract.deleteDocument(c.contentResolver, uri) } catch (e: Throwable) { false }
        if (!ok) ok = try { c.contentResolver.delete(uri, null, null) > 0 } catch (e: Throwable) { false }
        if (!ok) { bin.delete(); return false }
        try {
            File(dir(c), "$id.json").writeText(JSONObject().put("name", name).put("uri", uri.toString()).put("at", System.currentTimeMillis()).put("size", bin.length()).toString())
        } catch (e: Throwable) { }
        return true
    }

    fun delete(c: Context, it: Item) { fileOf(c, it).delete(); File(dir(c), it.id + ".json").delete() }

    fun empty(c: Context) { list(c).forEach { delete(c, it) } }

    /** Hapus permanen yang sudah lebih dari [DAYS] hari. */
    fun purge(c: Context) {
        val limit = System.currentTimeMillis() - DAYS * 86_400_000L
        list(c).filter { it.deletedAt < limit }.forEach { delete(c, it) }
    }

    fun daysLeft(it: Item): Int = Math.ceil((it.deletedAt + DAYS * 86_400_000L - System.currentTimeMillis()) / 86_400_000.0).toInt().coerceAtLeast(0)

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    /** Tulis kembali file ke dalam folder [parentDocUri] (URI dokumen folder). Mengembalikan URI file baru atau null. */
    fun restoreInto(c: Context, it: Item, parentDocUri: Uri): Uri? {
        return try {
            val d = DocumentsContract.createDocument(c.contentResolver, parentDocUri, mimeOf(it.name), it.name) ?: return null
            val o = c.contentResolver.openOutputStream(d, "wt") ?: return null
            o.use { out -> fileOf(c, it).inputStream().use { inp -> inp.copyTo(out) } }
            d
        } catch (e: Throwable) { null }
    }

    /** Folder asal file (bila URI aslinya berasal dari folder yang pernah diizinkan), atau null. */
    fun originalParent(it: Item): Uri? = try {
        val u = Uri.parse(it.origUri)
        val treeId = DocumentsContract.getTreeDocumentId(u)
        val docId = DocumentsContract.getDocumentId(u)
        val tree = DocumentsContract.buildTreeDocumentUri(u.authority, treeId)
        val parentId = if (docId.contains('/')) docId.substringBeforeLast('/') else treeId
        DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
    } catch (e: Throwable) { null }
}
