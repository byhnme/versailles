package com.example.fileviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Paket ikon dari Iconify (sumber data icones.js.org), tanpa API key.
 * Satu paket diunduh sekali (hanya ikon yang dipakai aplikasi), disimpan di folder internal, lalu dipakai offline.
 * Nama ikon tiap paket berbeda, jadi tiap ikon aplikasi punya beberapa nama calon; yang ada di paket itu dipakai,
 * sisanya dicari lewat pencarian Iconify.
 */
object IconPacks {
    class Pack(val prefix: String, val label: String)

    val featured = listOf(
        Pack("lucide", "Lucide"), Pack("tabler", "Tabler"), Pack("mdi", "Material Design Icons"),
        Pack("material-symbols", "Material Symbols"), Pack("ph", "Phosphor"), Pack("heroicons", "Heroicons"),
        Pack("solar", "Solar"), Pack("ri", "Remix Icon"), Pack("bi", "Bootstrap Icons"),
        Pack("carbon", "Carbon"), Pack("iconoir", "Iconoir"), Pack("feather", "Feather")
    )

    // ikon aplikasi -> nama calon di paket (urutan = prioritas)
    private val LOGICAL: Map<String, List<String>> = linkedMapOf(
        "save" to listOf("save", "content-save", "device-floppy", "floppy-disk", "disk", "floppy-disk-back"),
        "edit" to listOf("pencil", "edit", "pen", "edit-2", "pencil-simple", "edit-pencil"),
        "eye" to listOf("eye", "eye-outline", "eye-line"),
        "more" to listOf("more-vertical", "dots-vertical", "dots-three-vertical", "three-dots-vertical", "ellipsis-vertical", "more-vert", "more-2-line", "more-vert-rounded", "menu-dots-vertical", "more-vertical-outline"),
        "star" to listOf("star", "star-fill", "star-bold"),
        "star_off" to listOf("star-outline", "star-o", "star-line", "star-outline-rounded", "star-linear"),
        "search" to listOf("search", "magnify", "magnifying-glass", "search-line", "search-outline", "magnifer-linear"),
        "undo" to listOf("undo", "undo-2", "arrow-u-up-left", "arrow-counterclockwise", "undo-variant", "arrow-go-back-line", "corner-up-left"),
        "redo" to listOf("redo", "redo-2", "arrow-u-up-right", "arrow-clockwise", "redo-variant", "arrow-go-forward-line", "corner-up-right"),
        "image" to listOf("image", "photo", "picture", "image-outline", "image-line", "gallery-linear"),
        "type" to listOf("type", "text-size", "typography", "text-aa", "format-font", "font", "text-t", "font-size", "text", "text-outline"),
        "file" to listOf("file", "file-text", "file-document", "file-outline", "document", "document-text", "file-line", "file-text-line", "file-earmark"),
        "folder" to listOf("folder", "folder-outline", "folder-line", "folder-linear", "folder-simple"),
        "plus" to listOf("plus", "add", "plus-line", "plus-bold", "plus-outline", "add-line"),
        "merge" to listOf("merge", "git-merge", "call-merge", "merge-line", "git-merge-line", "arrows-merge", "combine"),
        "download" to listOf("download", "download-line", "download-outline", "download-simple", "arrow-download", "import", "file-download"),
        "layers" to listOf("layers", "stack", "stack-2", "layers-outline", "layers-line", "layers-linear", "layer"),
        "grid" to listOf("layout-grid", "grid", "grid-2x2", "view-grid", "apps", "grid-view", "squares-four", "grid-line", "grid-outline", "widget", "layout-grid-line"),
        "list" to listOf("list", "view-list", "list-bullets", "list-ul", "format-list-bulleted", "list-unordered", "list-check", "list-bullet", "list-line", "list-outline"),
        "incognito" to listOf("incognito", "spy", "incognito-mode", "detective", "user-secret"),
        "gear" to listOf("settings", "gear", "cog", "settings-line", "settings-outline", "gear-six"),
        "shield" to listOf("shield-check", "shield", "shield-done", "shield-check-line"),
        "phone" to listOf("smartphone", "device-mobile", "mobile", "smartphone-line", "phone-android"),
        "shield_off" to listOf("shield-off", "shield-slash", "shield-off-line", "remove-moderator"),
        "bolt_off" to listOf("zap-off", "bolt-off", "lightning-slash", "flash-off"),
        "monitor" to listOf("monitor", "desktop", "computer", "computer-line", "desktop-windows"),
        "code" to listOf("code", "code-slash", "code-line"),
        "bolt" to listOf("zap", "bolt", "lightning", "flashlight-line"),
        "cookie" to listOf("cookie", "cookie-line"),
        "backup" to listOf("upload", "export", "upload-line", "upload-simple"),
        "expand" to listOf("maximize", "fullscreen", "arrows-out", "fullscreen-line", "expand"),
        "rotate" to listOf("rotate-screen", "screen-rotation", "smartphone-rotate", "rotate-cw", "rotate-right"),
        "close" to listOf("close", "x", "xmark", "cross", "x-lg", "close-line", "close-outline", "x-mark", "close-bold", "cross-2"),
        "chev_l" to listOf("chevron-left", "angle-left", "caret-left", "arrow-left", "chevron-left-line", "arrow-left-s-line", "left-line", "alt-arrow-left-linear", "navigate-before"),
        "chev_r" to listOf("chevron-right", "angle-right", "caret-right", "arrow-right", "chevron-right-line", "arrow-right-s-line", "right-line", "alt-arrow-right-linear", "navigate-next"),
        "circle_l" to listOf("arrow-left-circle", "circle-arrow-left", "arrow-circle-left", "arrow-left-circle-outline", "arrow-circle-left-outline", "arrow-left-circle-line", "round-arrow-left-linear", "previous-outline"),
        "circle_r" to listOf("arrow-right-circle", "circle-arrow-right", "arrow-circle-right", "arrow-right-circle-outline", "arrow-circle-right-outline", "arrow-right-circle-line", "round-arrow-right-linear", "next-outline"),
        "chev_u" to listOf("chevron-up", "angle-up", "caret-up", "arrow-up", "chevron-up-line", "arrow-up-s-line", "up-line", "alt-arrow-up-linear", "expand-less"),
        "chev_d" to listOf("chevron-down", "angle-down", "caret-down", "arrow-down", "chevron-down-line", "arrow-down-s-line", "down-line", "alt-arrow-down-linear", "expand-more"),
        "menu" to listOf("menu", "menu-2", "hamburger", "menu-line", "menu-outline", "hamburger-menu", "burger-menu", "hamburger-md", "list-line"),
        "bookmark" to listOf("bookmark", "bookmark-outline", "bookmark-line", "bookmark-simple", "bookmark-linear", "bookmark-border"),
        "highlight" to listOf("highlighter", "format-color-highlight", "marker", "highlight", "highlighter-line", "pen-tool", "marker-line", "brush"),
        "drag" to listOf("grip-vertical", "drag-vertical", "dots-six-vertical", "drag-indicator", "drag-handle", "grip-lines", "draggable", "grip", "drag-2-line", "menu"),
        "refresh" to listOf("refresh-cw", "refresh", "reload", "arrows-clockwise", "rotate-cw", "refresh-line", "sync", "arrow-clockwise", "restart-line"),
        "check" to listOf("check", "done", "checkmark", "check-line", "check-bold", "tick", "check-lg", "checkmark-outline"),
        "chart" to listOf("bar-chart-2", "chart-bar", "bar-chart", "bar-chart-line", "chart-column", "poll", "chart-bar-line", "bar-chart-2-line", "chart-bar-outline", "graph-bar"),
        "history" to listOf("history", "clock", "clock-rotate-left", "clock-counter-clockwise", "history-line", "clock-outline", "time", "time-line", "clock-line"),
        "trash" to listOf("trash", "trash-2", "delete", "trash-can", "delete-outline", "delete-line", "trash-bin-trash-linear", "bin"),
        "reader" to listOf("glasses", "eyeglasses", "reader", "book-reader", "book-open-text", "book-open"),
        "book" to listOf("book", "book-outline", "book-line", "book-simple"),
        "home" to listOf("home", "house", "home-outline", "home-line"),
        "globe" to listOf("globe", "web", "world", "earth", "globe-simple", "globe-line"),
        "copy" to listOf("copy", "content-copy", "file-copy-line", "copy-simple"),
        "mute" to listOf("volume-x", "volume-mute", "volume-off", "speaker-x"),
        "music" to listOf("music", "music-note", "music-2-line"),
        "subtitle" to listOf("captions", "subtitles", "closed-caption", "badge-cc"),
        "fullscreen" to listOf("maximize", "fullscreen", "corners-out", "fullscreen-line"),
        "speed" to listOf("gauge", "speed", "speedometer", "dashboard-line"),
        "fit" to listOf("aspect-ratio", "frame-corners", "scan"),
        "pip" to listOf("picture-in-picture-2", "picture-in-picture", "picture-in-picture-line"),
        "lock" to listOf("lock", "lock-line", "lock-outline"),
        "unlock" to listOf("unlock", "lock-open", "lock-unlock-line"),
        "rotate" to listOf("rotate-cw", "screen-rotation", "device-rotate"),
        "sun" to listOf("sun", "brightness-high", "sun-line", "brightness-6"),
        "upload" to listOf("upload", "upload-outline", "upload-line"),
        "info" to listOf("info", "information", "info-circle", "information-line"),
        "play" to listOf("play", "play-line", "play-outline"),
        "pause" to listOf("pause", "pause-line", "pause-outline"),
        "skip_prev" to listOf("skip-back", "skip-previous", "player-skip-back", "skip-back-line"),
        "skip_next" to listOf("skip-forward", "skip-next", "player-skip-forward", "skip-forward-line"),
        "volume" to listOf("volume-2", "volume-high", "volume-up", "speaker-high"),
        "save_as" to listOf("save-as", "content-save-edit", "save-all", "device-floppy"),
        "select_all" to listOf("select-all", "square-check", "checkbox-multiple-marked-outline", "check-square"),
        "align_l" to listOf("align-left", "text-align-left", "format-align-left", "align-left-line", "text-align-left-line", "align-left-2", "text-align-left-outline"),
        "align_c" to listOf("align-center", "text-align-center", "format-align-center", "align-center-line", "text-align-center-line", "align-center-2"),
        "align_r" to listOf("align-right", "text-align-right", "format-align-right", "align-right-line", "text-align-right-line", "align-right-2"),
        "align_j" to listOf("align-justify", "align-justified", "text-align-justify", "format-align-justify", "align-justify-line", "text-align-justify-line")
    )

    class Entry(val body: String, val w: Float, val h: Float)

    private val packCache = HashMap<String, Map<String, Entry>>()
    private val modelCache = HashMap<String, Model?>()

    /** Lisensi paket yang sudah pernah diambil ("" bila belum). */
    fun license(ctx: Context, prefix: String): String = ctx.getSharedPreferences("iconlic", 0).getString(prefix, "") ?: ""

    /** Ambil lisensi paket yang belum tersimpan. Dipanggil dari thread latar. */
    fun fetchLicenses(ctx: Context, prefixes: List<String>) {
        val missing = prefixes.filter { license(ctx, it).isEmpty() }
        if (missing.isEmpty() || !EpubCore.available) return
        try {
            val c = URL("https://api.iconify.design/collections?prefixes=" + URLEncoder.encode(missing.joinToString(","), "UTF-8")).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 10000
            val json = c.inputStream.bufferedReader().use { it.readText() }
            val core = EpubCore()
            val edit = ctx.getSharedPreferences("iconlic", 0).edit()
            missing.forEach { p -> core.iconLicense(json, p)?.takeIf { it.isNotEmpty() }?.let { edit.putString(p, it) } }
            edit.apply()
        } catch (e: Exception) { }   // tanpa internet: dicoba lagi saat dialog dibuka berikutnya
    }

    fun clean(s: String): String = s.trim().lowercase().replace(Regex("[^a-z0-9-]"), "")
    private fun dir(ctx: Context): File = File(ctx.filesDir, "iconpacks").apply { mkdirs() }
    private fun fileOf(ctx: Context, prefix: String) = File(dir(ctx), "$prefix.json")

    fun active(ctx: Context): String = ctx.getSharedPreferences("s", 0).getString("iconPack", "") ?: ""
    fun setActive(ctx: Context, prefix: String) { ctx.getSharedPreferences("s", 0).edit().putString("iconPack", prefix).apply(); reset() }
    fun installed(ctx: Context): List<String> = dir(ctx).listFiles()?.filter { it.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") }?.sorted() ?: emptyList()
    fun reset() { packCache.clear(); modelCache.clear() }
    fun delete(ctx: Context, prefix: String) { try { fileOf(ctx, prefix).delete() } catch (e: Exception) { }; reset() }

    private fun load(ctx: Context, prefix: String): Map<String, Entry> = packCache.getOrPut(prefix) {
        val out = HashMap<String, Entry>()
        try {
            val f = fileOf(ctx, prefix)
            if (f.isFile) {
                val ic = JSONObject(f.readText()).optJSONObject("icons")
                if (ic != null) ic.keys().forEach { k ->
                    val o = ic.getJSONObject(k)
                    out[k] = Entry(o.getString("b"), o.optDouble("w", 24.0).toFloat(), o.optDouble("h", 24.0).toFloat())
                }
            }
        } catch (e: Throwable) { }
        out
    }

    /** Model gambar untuk ikon aplikasi [name] dari paket aktif; null bila paket bawaan atau ikon itu tidak ada. */
    fun model(ctx: Context, name: String): Model? {
        val prefix = active(ctx)
        if (prefix.isEmpty()) return null
        return modelCache.getOrPut("$prefix/$name") { load(ctx, prefix)[name]?.let { parse(it) } }
    }

    // ---------- unduh ----------
    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    private fun fetch(prefix: String, names: List<String>): Map<String, Entry> {
        // permintaan dipecah supaya panjang URL tetap aman bagi server
        val out = HashMap<String, Entry>()
        val chunks = ArrayList<List<String>>()
        var cur = ArrayList<String>(); var len = 0
        for (n in names) {
            if (len + n.length + 1 > 380 && cur.isNotEmpty()) { chunks.add(cur); cur = ArrayList(); len = 0 }
            cur.add(n); len += n.length + 1
        }
        if (cur.isNotEmpty()) chunks.add(cur)
        for (ch in chunks) out.putAll(fetchChunk(prefix, ch))
        return out
    }

    private fun fetchChunk(prefix: String, names: List<String>): Map<String, Entry> {
        val js = JSONObject(get("https://api.iconify.design/$prefix.json?icons=" + names.joinToString(",")))
        val dw = js.optDouble("width", 24.0)
        val dh = js.optDouble("height", dw)
        val icons = js.optJSONObject("icons")
        val aliases = js.optJSONObject("aliases")
        val out = HashMap<String, Entry>()
        for (n in names) {
            var o = icons?.optJSONObject(n)
            if (o == null) {
                val par = aliases?.optJSONObject(n)?.optString("parent")
                if (!par.isNullOrEmpty()) o = icons?.optJSONObject(par)
            }
            val body = o?.optString("body").orEmpty()
            if (o == null || body.isEmpty()) continue
            out[n] = Entry(body, o.optDouble("width", dw).toFloat(), o.optDouble("height", dh).toFloat())
        }
        return out
    }

    private fun search(prefix: String, q: String): List<String> {
        val js = JSONObject(get("https://api.iconify.design/search?query=" + URLEncoder.encode(q, "UTF-8") + "&prefix=" + prefix + "&limit=8"))
        val arr = js.optJSONArray("icons") ?: return emptyList()
        return (0 until arr.length()).map { arr.getString(it).substringAfter(':') }
    }

    /** Unduh paket [prefixRaw]. Hasil: null bila berhasil, selain itu pesan kesalahan. Panggil dari thread latar. */
    fun download(ctx: Context, prefixRaw: String): String? {
        val prefix = clean(prefixRaw)
        if (prefix.isEmpty()) return "Isi nama paket dulu."
        try {
            val found = LinkedHashMap<String, Entry>()
            val first = fetch(prefix, LOGICAL.values.flatten().distinct())
            for ((k, cands) in LOGICAL) cands.firstNotNullOfOrNull { first[it] }?.let { found[k] = it }
            val picks = LinkedHashMap<String, String>()
            for (k in LOGICAL.keys.filter { it !in found && it != "star_off" }) {
                try { search(prefix, LOGICAL[k]!!.first()).firstOrNull()?.let { picks[k] = it } } catch (e: Exception) { }
            }
            if (picks.isNotEmpty()) {
                val got = fetch(prefix, picks.values.distinct())
                for ((k, n) in picks) got[n]?.let { found[k] = it }
            }
            val core = found.keys.count { it != "star_off" }
            if (core < 12) return "Paket \"$prefix\" hanya cocok untuk $core dari ${LOGICAL.size - 1} ikon. Coba paket lain."
            val ic = JSONObject()
            for ((k, e) in found) ic.put(k, JSONObject().put("b", e.body).put("w", e.w.toDouble()).put("h", e.h.toDouble()))
            fileOf(ctx, prefix).writeText(JSONObject().put("icons", ic).put("tried", org.json.JSONArray(LOGICAL.keys.toList())).toString())
            reset()
            return null
        } catch (e: java.io.IOException) {
            return if (e.message?.contains("404") == true) "Paket \"$prefix\" tidak ditemukan. Cek nama (prefix) di icones.js.org." else "Gagal mengunduh: ${e.message ?: "periksa internet"}"
        } catch (e: Throwable) {
            return "Gagal memproses paket: ${e.message}"
        }
    }

    // ---------- susulan untuk paket lama ----------
    @Volatile private var topping = false

    /** Ikon yang belum pernah dicoba diunduh untuk paket aktif (paket lama belum punya ikon-ikon baru). */
    fun pendingKeys(ctx: Context): List<String> {
        val prefix = active(ctx)
        if (prefix.isEmpty()) return emptyList()
        return try {
            val f = fileOf(ctx, prefix)
            if (!f.isFile) return emptyList()
            val js = JSONObject(f.readText())
            val have = js.optJSONObject("icons")
            val tried = js.optJSONArray("tried")
            val t = HashSet<String>()
            if (tried != null) for (i in 0 until tried.length()) t.add(tried.getString(i))
            LOGICAL.keys.filter { it != "star_off" && have?.has(it) != true && it !in t }
        } catch (e: Throwable) { emptyList() }
    }

    /** Lengkapi paket aktif dengan ikon yang belum ada. Panggil dari thread latar; true bila ada ikon baru tersimpan. */
    fun topUp(ctx: Context): Boolean {
        if (topping) return false
        val keys = pendingKeys(ctx)
        if (keys.isEmpty()) return false
        topping = true
        try {
            val prefix = active(ctx)
            val f = fileOf(ctx, prefix)
            val js = JSONObject(f.readText())
            val ic = js.optJSONObject("icons") ?: JSONObject()
            val first = fetch(prefix, keys.flatMap { LOGICAL[it]!! }.distinct())
            val found = LinkedHashMap<String, Entry>()
            for (k in keys) LOGICAL[k]!!.firstNotNullOfOrNull { first[it] }?.let { found[k] = it }
            val picks = LinkedHashMap<String, String>()
            for (k in keys.filter { it !in found }) {
                try { search(prefix, LOGICAL[k]!!.first()).firstOrNull()?.let { picks[k] = it } } catch (e: java.io.IOException) { throw e } catch (e: Exception) { }
            }
            if (picks.isNotEmpty()) {
                val got = fetch(prefix, picks.values.distinct())
                for ((k, n) in picks) got[n]?.let { found[k] = it }
            }
            for ((k, e) in found) ic.put(k, JSONObject().put("b", e.body).put("w", e.w.toDouble()).put("h", e.h.toDouble()))
            val tried = org.json.JSONArray(); LOGICAL.keys.forEach { tried.put(it) }
            f.writeText(js.put("icons", ic).put("tried", tried).toString())
            reset()
            return found.isNotEmpty()
        } catch (e: Throwable) {
            return false   // tanpa internet: dicoba lagi lain kali, ikon bawaan dipakai sementara
        } finally { topping = false }
    }

    // ---------- gambar SVG sederhana ----------
    /** [fillCol]/[strokeCol]: warna asli dari SVG (null = pakai warna tema / currentColor). */
    class Shape(val path: Path, val fill: Boolean, val stroke: Boolean, val sw: Float, val cap: Paint.Cap, val join: Paint.Join, val alpha: Float,
                val fillCol: Int? = null, val strokeCol: Int? = null)
    class Model(val w: Float, val h: Float, val shapes: List<Shape>, val hasStroke: Boolean) {
        /** true bila paket ini berwarna (ada warna asli selain hitam/putih), mis. "Ultimate color icons": warna aslinya dipakai. */
        val colored: Boolean = shapes.any { sh ->
            listOfNotNull(sh.fillCol, sh.strokeCol).any { c -> !IconPacks.isNearBlack(c) && !IconPacks.isNearWhite(c) }
        }
    }

    private fun lum(c: Int): Float = (0.299f * android.graphics.Color.red(c) + 0.587f * android.graphics.Color.green(c) + 0.114f * android.graphics.Color.blue(c)) / 255f
    fun isNearBlack(c: Int) = lum(c) < 0.15f
    fun isNearWhite(c: Int) = lum(c) > 0.93f

    /** Warna SVG (#rgb, #rgba, #rrggbb, #rrggbbaa, black, white) -> ARGB; null untuk none/currentColor/gradasi/tidak dikenal. */
    private fun colorOf(v: String?): Int? {
        val t = v?.trim()?.lowercase() ?: return null
        if (t.isEmpty() || t == "none" || t == "currentcolor" || t.startsWith("url(")) return null
        if (t == "black") return 0xFF000000.toInt()
        if (t == "white") return 0xFFFFFFFF.toInt()
        if (!t.startsWith("#")) return null
        var h = t.substring(1)
        if (h.length == 3 || h.length == 4) h = h.map { "$it$it" }.joinToString("")
        if (h.length != 6 && h.length != 8) return null
        return try {
            val rgb = h.substring(0, 6).toInt(16)
            val a = if (h.length == 8) h.substring(6, 8).toInt(16) else 255
            (a shl 24) or rgb
        } catch (e: NumberFormatException) { null }
    }

    private val INHERIT = setOf("fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin", "fill-rule", "clip-rule", "opacity", "fill-opacity", "stroke-opacity")
    private val SKIP = setOf("defs", "mask", "clipPath", "linearGradient", "radialGradient", "style", "title", "desc", "filter", "symbol", "metadata")

    private fun num(s: String?, d: Float): Float = s?.trim()?.toFloatOrNull() ?: Regex("-?[0-9]*\\.?[0-9]+").find(s ?: "")?.value?.toFloatOrNull() ?: d

    private fun parse(e: Entry): Model? = try {
        val p = Xml.newPullParser()
        p.setInput(StringReader("<svg>" + e.body + "</svg>"))
        val shapes = ArrayList<Shape>()
        val stack = ArrayList<Map<String, String>>().apply { add(emptyMap()) }
        var skip = 0
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                if (skip > 0 || p.name in SKIP) skip++
                else {
                    val cur = HashMap(stack.last())
                    for (i in 0 until p.attributeCount) { val k = p.getAttributeName(i); if (k in INHERIT) cur[k] = p.getAttributeValue(i) }
                    stack.add(cur)
                    shapeOf(p, cur)?.let { shapes.add(it) }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                if (skip > 0) skip-- else stack.removeAt(stack.size - 1)
            }
            ev = p.next()
        }
        if (shapes.isEmpty()) null else Model(e.w, e.h, shapes, shapes.any { it.stroke })
    } catch (t: Throwable) { null }

    private fun shapeOf(p: XmlPullParser, cur: Map<String, String>): Shape? {
        fun at(k: String): String? = p.getAttributeValue(null, k)
        val path: Path = when (p.name) {
            "path" -> androidx.core.graphics.PathParser.createPathFromPathData(at("d") ?: return null) ?: return null
            "circle" -> Path().apply { addCircle(num(at("cx"), 0f), num(at("cy"), 0f), num(at("r"), 0f), Path.Direction.CW) }
            "ellipse" -> Path().apply {
                val cx = num(at("cx"), 0f); val cy = num(at("cy"), 0f); val rx = num(at("rx"), 0f); val ry = num(at("ry"), 0f)
                addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW)
            }
            "rect" -> Path().apply {
                val x = num(at("x"), 0f); val y = num(at("y"), 0f); val w = num(at("width"), 0f); val h = num(at("height"), 0f)
                var rx = num(at("rx"), -1f); var ry = num(at("ry"), -1f)
                if (rx < 0 && ry >= 0) rx = ry; if (ry < 0 && rx >= 0) ry = rx
                addRoundRect(RectF(x, y, x + w, y + h), maxOf(rx, 0f), maxOf(ry, 0f), Path.Direction.CW)
            }
            "line" -> Path().apply { moveTo(num(at("x1"), 0f), num(at("y1"), 0f)); lineTo(num(at("x2"), 0f), num(at("y2"), 0f)) }
            "polyline", "polygon" -> Path().apply {
                val n = (at("points") ?: return null).trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                for (i in 0 until n.size / 2) if (i == 0) moveTo(n[0], n[1]) else lineTo(n[2 * i], n[2 * i + 1])
                if (p.name == "polygon") close()
            }
            else -> return null
        }
        if (cur["fill-rule"] == "evenodd" || cur["clip-rule"] == "evenodd") path.fillType = Path.FillType.EVEN_ODD
        val f = cur["fill"]
        val s = cur["stroke"]
        val hasFill = f != "none" && p.name != "line"
        val hasStroke = s != null && s != "none"
        if (!hasFill && !hasStroke) return null
        val cap = when (cur["stroke-linecap"]) { "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
        val join = when (cur["stroke-linejoin"]) { "round" -> Paint.Join.ROUND; "bevel" -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
        val a = num(cur["opacity"], 1f) * num(cur[if (hasFill) "fill-opacity" else "stroke-opacity"], 1f)
        return Shape(path, hasFill, hasStroke, num(cur["stroke-width"], 1f), cap, join, a.coerceIn(0f, 1f),
            if (hasFill) colorOf(f) else null, if (hasStroke) colorOf(s) else null)
    }

    /** Ikon SVG. Paket berwarna memakai warna aslinya (garis hitam pekat diganti warna tema supaya terbaca di tema gelap);
     *  paket satu warna memakai [col]. [forceFill]: isi semua bentuk (mis. bintang favorit), [dim]: pudarkan (penanda "tidak aktif"),
     *  [mono]: paksa satu warna walau paketnya berwarna (mis. centang di dalam kotak). */
    class SvgIcon(private val m: Model, var col: Int, private val forceFill: Boolean, private val dim: Boolean, private val mono: Boolean = false) : Drawable() {
        private val multi get() = m.colored && !mono
        private fun pick(own: Int?): Int = if (multi && own != null && !IconPacks.isNearBlack(own)) own else col
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val k = minOf(b.width() / m.w, b.height() / m.h) * AppIcons.scale
            c.save()
            c.translate(b.left + (b.width() - m.w * k) / 2f, b.top + (b.height() - m.h * k) / 2f)
            c.scale(k, k)
            for (s in m.shapes) {
                val dimF = if (dim) 0.4f else 1f
                if (s.fill || (forceFill && !multi)) {
                    val fc = pick(s.fillCol)
                    p.style = Paint.Style.FILL; p.color = fc; p.alpha = (android.graphics.Color.alpha(fc) * s.alpha * dimF).toInt(); c.drawPath(s.path, p)
                }
                if (s.stroke) {
                    val sc = pick(s.strokeCol)
                    p.style = Paint.Style.STROKE; p.strokeWidth = s.sw; p.strokeCap = s.cap; p.strokeJoin = s.join
                    p.color = sc; p.alpha = (android.graphics.Color.alpha(sc) * s.alpha * dimF).toInt(); c.drawPath(s.path, p)
                }
            }
            c.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        override fun getIntrinsicWidth() = 96
        override fun getIntrinsicHeight() = 96
    }
}
