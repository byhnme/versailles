package com.example.fileviewer

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mengunduh font dari Google Fonts tanpa API key: CSS API Google dipanggil dengan User-Agent browser Android lama,
 * sehingga yang dikembalikan adalah tautan berkas TrueType (.ttf) yang bisa dimuat langsung oleh Android.
 * Yang diunduh: biasa, tebal, miring, dan tebal+miring (bila font itu punya). Disimpan di folder internal aplikasi dan dipakai offline.
 *
 * Berkas: Nama.ttf (biasa), Nama.b.ttf (tebal), Nama.i.ttf (miring), Nama.bi.ttf (tebal+miring), Nama.v (penanda sudah dicoba).
 */
object GoogleFonts {
    private const val UA = "Mozilla/5.0 (Linux; U; Android 4.0.3; en-us; Nexus S Build/IML74K) AppleWebKit/534.30 (KHTML, like Gecko) Version/4.0 Mobile Safari/534.30"

    val popular = listOf(
        "Lora", "Merriweather", "Literata", "Source Serif 4", "Noto Serif", "Crimson Text",
        "EB Garamond", "Libre Baskerville", "Open Sans", "Roboto", "Atkinson Hyperlegible", "Nunito"
    )

    // kode varian -> (spesifikasi untuk Google, ada kata "italic"?, bobot)
    private val variants = listOf(
        Triple("b", "700", false),
        Triple("i", "400italic", true),
        Triple("bi", "700italic", true)
    )

    fun clean(name: String): String = name.trim().replace(Regex("[^A-Za-z0-9 ]"), "").replace(Regex("\\s+"), " ")

    private fun dir(ctx: Context): File = File(ctx.filesDir, "gfonts").apply { mkdirs() }
    private fun base(name: String) = clean(name).replace(' ', '_')

    fun fileOf(ctx: Context, name: String): File = File(dir(ctx), base(name) + ".ttf")
    private fun variantFile(ctx: Context, name: String, tag: String): File = File(dir(ctx), base(name) + "." + tag + ".ttf")
    private fun markerFile(ctx: Context, name: String): File = File(dir(ctx), base(name) + ".v")

    fun installed(ctx: Context): List<String> =
        dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".ttf") && !it.name.removeSuffix(".ttf").contains('.') }
            ?.map { it.name.removeSuffix(".ttf").replace('_', ' ') }?.sorted() ?: emptyList()

    /** Berkas font untuk kode gaya: "r" biasa, "b" tebal, "i" miring, "bi" tebal+miring (null bila tidak ada). */
    fun fileFor(ctx: Context, name: String, tag: String): File? =
        (if (tag == "r") fileOf(ctx, name) else variantFile(ctx, name, tag)).takeIf { it.isFile }

    /** Kode varian yang sudah ada, mis. "b", "i", "bi". */
    fun variantsOf(ctx: Context, name: String): List<String> = variants.map { it.first }.filter { variantFile(ctx, name, it).isFile }

    fun delete(ctx: Context, name: String) {
        try {
            fileOf(ctx, name).delete(); markerFile(ctx, name).delete()
            variants.forEach { variantFile(ctx, name, it.first).delete() }
        } catch (e: Exception) { }
    }

    fun typeface(ctx: Context, name: String): Typeface? {
        val reg = fileOf(ctx, name)
        if (!reg.isFile) return null
        if (Build.VERSION.SDK_INT >= 29) {
            try { return family(ctx, name, reg) } catch (t: Throwable) { }
        }
        // Android 8-9: hanya satu berkas per keluarga, tebal/miring dibuat otomatis
        return try { Typeface.createFromFile(reg) } catch (e: Throwable) { null }
    }

    @androidx.annotation.RequiresApi(29)
    private fun family(ctx: Context, name: String, reg: File): Typeface {
        val up = android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT
        val it = android.graphics.fonts.FontStyle.FONT_SLANT_ITALIC
        fun font(f: File, w: Int, slant: Int) = android.graphics.fonts.Font.Builder(f).setWeight(w).setSlant(slant).build()
        val fb = android.graphics.fonts.FontFamily.Builder(font(reg, 400, up))
        variantFile(ctx, name, "b").takeIf { f -> f.isFile }?.let { f -> fb.addFont(font(f, 700, up)) }
        variantFile(ctx, name, "i").takeIf { f -> f.isFile }?.let { f -> fb.addFont(font(f, 400, it)) }
        variantFile(ctx, name, "bi").takeIf { f -> f.isFile }?.let { f -> fb.addFont(font(f, 700, it)) }
        return Typeface.CustomFallbackBuilder(fb.build())
            .setSystemFallback("sans-serif")
            .setStyle(android.graphics.fonts.FontStyle(400, up))
            .build()
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", UA)
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun isTtf(b: ByteArray): Boolean {
        if (b.size <= 4) return false
        val magic = String(b, 0, 4, Charsets.ISO_8859_1)
        return magic == "true" || magic == "OTTO" || magic == "ttcf" || (b[0].toInt() == 0 && b[1].toInt() == 1 && b[2].toInt() == 0 && b[3].toInt() == 0)
    }

    /** Satu varian: [spec] seperti "400", "700", "400italic", "700italic". Melempar bila gagal atau varian itu tidak ada. */
    private class Fetched(val family: String, val bytes: ByteArray)

    private fun fetch(name: String, spec: String, wantItalic: Boolean, wantBold: Boolean): Fetched {
        val css = String(get("https://fonts.googleapis.com/css?family=" + name.replace(' ', '+') + ":" + spec), Charsets.UTF_8)
        // pembacaan CSS-nya di Rust (gfont.rs)
        if (!EpubCore.available) throw java.io.IOException(Lang.t("modul Rust tidak termuat", "Rust module not loaded"))
        val js = EpubCore().gfontCss(css)
        if (js.isNullOrEmpty()) throw java.io.IOException(Lang.t("css kosong", "empty css"))
        val face = org.json.JSONObject(js)
        if (face.getBoolean("italic") != wantItalic) throw java.io.IOException(Lang.t("varian miring tidak tersedia", "italic style unavailable"))
        if ((face.getInt("weight") >= 600) != wantBold) throw java.io.IOException(Lang.t("varian tebal tidak tersedia", "bold style unavailable"))
        val link = face.getString("url").ifEmpty { throw java.io.IOException(Lang.t("url font tidak ada", "font url missing")) }
        val bytes = get(link)
        if (!isTtf(bytes)) throw java.io.IOException("bukan TrueType")
        // nama resmi dari Google (huruf besar/kecil yang benar), supaya "lora" dan "Lora" tidak jadi dua berkas
        val fam = clean(face.getString("family")).ifEmpty { clean(name) }
        return Fetched(fam, bytes)
    }

    /** Lengkapi varian tebal/miring yang belum ada (sekali coba per font). Hasil: true bila ada varian baru. */
    fun ensureVariants(ctx: Context, name: String): Boolean {
        if (markerFile(ctx, name).isFile) return false
        var got = false
        for ((tag, spec, italic) in variants) {
            val f = variantFile(ctx, name, tag)
            if (f.isFile) continue
            try { f.writeBytes(fetch(clean(name), spec, italic, tag.startsWith("b")).bytes); got = true } catch (e: Exception) { f.delete() }
        }
        try { markerFile(ctx, name).writeText("1") } catch (e: Exception) { }
        return got
    }

    /** Nama yang sudah terunduh bila cocok tanpa membedakan huruf besar/kecil, selain itu null. */
    fun findInstalled(ctx: Context, name: String): String? = installed(ctx).firstOrNull { it.equals(clean(name), ignoreCase = true) }

    class Result(val name: String, val error: String?)

    /** Kemungkinan ejaan resmi dari yang diketik: Google membedakan huruf besar/kecil, jadi "lora" dicoba juga sebagai "Lora". */
    private fun candidates(typed: String): List<String> {
        val out = LinkedHashSet<String>()
        out.add(typed)
        popular.firstOrNull { it.equals(typed, ignoreCase = true) }?.let { out.add(it) }
        val words = typed.split(' ').filter { it.isNotEmpty() }
        out.add(words.joinToString(" ") { w -> w.substring(0, 1).uppercase() + w.substring(1) })                 // lora -> Lora, open sans -> Open Sans
        out.add(words.joinToString(" ") { w -> w.substring(0, 1).uppercase() + w.substring(1).lowercase() })       // LORA -> Lora
        out.add(words.joinToString(" ") { w -> if (w.length <= 3 && w.all { it.isLetter() }) w.uppercase() else w.substring(0, 1).uppercase() + w.substring(1).lowercase() }) // pt sans -> PT Sans, ibm plex -> IBM Plex
        return out.toList()
    }

    private fun isNotFound(e: java.io.IOException): Boolean =
        e.message?.contains("400") == true || e.message?.contains("404") == true || e.message == Lang.t("css kosong", "empty css")

    /** Dipanggil dari thread latar belakang. [Result.error] null bila berhasil; [Result.name] adalah nama resmi font. */
    fun download(ctx: Context, rawName: String): Result {
        val typed = clean(rawName)
        if (typed.isEmpty()) return Result("", Lang.t("Nama font kosong", "Font name is empty"))
        findInstalled(ctx, typed)?.let { return Result(it, null) }
        try {
            var got: Fetched? = null
            for (cand in candidates(typed)) {
                findInstalled(ctx, cand)?.let { return Result(it, null) }
                try { got = fetch(cand, "400", false, false); break }
                catch (e: java.io.IOException) {
                    if (!isNotFound(e)) return Result(typed, Lang.t("Tidak bisa mengunduh: ${e.message}", "Couldn't download: ${e.message}"))
                }
            }
            if (got == null) return Result(typed, Lang.t("Font \"$typed\" tidak ditemukan di Google Fonts. Cek ejaan namanya.", "Font \"$typed\" not found on Google Fonts. Check the spelling."))
            val name = got.family
            // bisa jadi nama resminya sudah terunduh dengan ejaan lain
            findInstalled(ctx, name)?.let { return Result(it, null) }
            val f = fileOf(ctx, name)
            f.writeBytes(got.bytes)
            if (typeface(ctx, name) == null) { f.delete(); return Result(name, "Berkas font tidak bisa dimuat oleh Android.") }
            ensureVariants(ctx, name)
            return Result(name, null)
        } catch (e: Exception) {
            return Result(typed, Lang.t("Gagal mengunduh: ${e.message ?: e.javaClass.simpleName}", "Couldn't download: ${e.message ?: e.javaClass.simpleName}"))
        }
    }
}
