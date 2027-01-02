package com.example.fileviewer

/** Metadata tambahan EPUB yang tampil di dialog Metadata buku. Semua isian boleh kosong. */
class ExtraMeta(
    val description: String = "",
    val publisher: String = "",
    val series: String = "",
    val seriesIndex: String = "",
    val date: String = ""
)

/**
 * Membaca dan menulis metadata lanjutan di teks berkas OPF: deskripsi, penerbit, seri + nomor seri,
 * dan tanggal terbit. Seluruh logikanya ada di modul Rust (bookmeta.rs); Kotlin hanya jembatan JSON.
 */
object BookMeta {
    private val core by lazy { EpubCore() }

    private fun toJson(m: ExtraMeta): String = org.json.JSONObject()
        .put("description", m.description).put("publisher", m.publisher)
        .put("series", m.series).put("seriesIndex", m.seriesIndex).put("date", m.date).toString()

    /** Baca metadata lanjutan. Tanpa modul Rust (atau bila gagal) hasilnya kosong. */
    fun read(xml: String): ExtraMeta {
        if (EpubCore.available) try {
            val s = core.bookMetaRead(xml)
            if (s != null) {
                val j = org.json.JSONObject(s)
                return ExtraMeta(j.optString("description"), j.optString("publisher"), j.optString("series"), j.optString("seriesIndex"), j.optString("date"))
            }
        } catch (e: Throwable) { }
        return ExtraMeta()
    }

    /** Terapkan perubahan metadata; hanya isian yang berbeda dari [old] yang disentuh. Null bila modul Rust tidak ada atau gagal. */
    fun write(xml: String, neu: ExtraMeta, old: ExtraMeta): String? {
        if (!EpubCore.available) return null
        return try { core.bookMetaWrite(xml, toJson(neu), toJson(old)) } catch (e: Throwable) { null }
    }

    // Aturan isian ada di Rust (bookmeta.rs). Tanpa modul Rust dianggap sah: penyimpanannya sendiri akan gagal dengan pesan.
    private fun valid(kind: Int, s: String): Boolean = !EpubCore.available || core.metaValid(kind, s)

    fun validDate(s: String): Boolean = valid(0, s)

    fun validIndex(s: String): Boolean = valid(1, s)

    fun validLang(s: String): Boolean = valid(2, s)
}
