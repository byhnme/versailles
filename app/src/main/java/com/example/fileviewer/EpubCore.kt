package com.example.fileviewer

/** Jembatan ke modul Rust (libepubcore.so). Bila .so tidak ada, available = false. */
class EpubCore {
    companion object {
        val available: Boolean = try { System.loadLibrary("epubcore"); true } catch (e: Throwable) { false }
    }

    external fun images(epub: ByteArray): String?
    // pembaruan aplikasi (update.rs) dan zoom teks cerita (zoom.rs)
    external fun updateCheck(repo: String, current: Long): String?
    external fun updateDownload(url: String, repo: String, dest: String): String?
    external fun zoomStep(size: Float, base: Float, dir: Int): Float
    external fun zoomPinch(size: Float, factor: Float): Float
    external fun zoomPercent(size: Float, base: Float): Int
    external fun applyOpts(epub: ByteArray, opts: String): ByteArray?
    external fun lastMessage(): String?
    external fun mergeClear()
    external fun mergeAdd(epub: ByteArray): String?
    external fun mergeRun(title: String, withChapters: Boolean): ByteArray?
    external fun splitRun(epub: ByteArray): Int
    external fun splitRunN(epub: ByteArray, per: Int): Int
    external fun splitName(i: Int): String?
    external fun splitGet(i: Int): ByteArray?
    // metadata OPF (JSON)
    external fun metaValid(kind: Int, value: String): Boolean
    external fun bookMetaRead(xml: String): String?
    external fun bookMetaWrite(xml: String, neu: String, old: String): String?
    // daftar isi dari h1/h2 (JSON in/out; baca-tulis berkas tetap di Kotlin)
    external fun tocHeads(html: String): String?
    external fun tocLocate(opf: String): String?
    external fun tocBuild(input: String): String?
    /** Edit daftar isi (nav/ncx): op add_after | rename | remove. Masukan/keluaran JSON, null bila gagal. */
    external fun tocEdit(input: String): String?
    // pembersih HTML bab dan teks polos (cari di buku, statistik)
    external fun cleanHtml(html: String): String?
    external fun fontSizeHints(html: String): String?
    external fun plainText(html: String): String?
    external fun dirSizes(groups: String): String?
    external fun iconOrder(saved: String, defaults: String): String?
    external fun shelf(entries: String): String?
    external fun twin(entries: String, uri: String, name: String, size: Long): String?
    external fun facets(opf: String): String?
    external fun groupBooks(books: String): String?
    external fun dlRun(id: Int, url: String, headers: String, useDns: Boolean, hls: Boolean, dest: String): String?
    external fun dlProgress(id: Int): String?
    external fun dlCancel(id: Int)
    external fun dlSize(url: String, headers: String, useDns: Boolean): Long
    external fun dnsStart(url: String): Int
    external fun mediaPick(list: String): String?
    external fun mediaProbe(url: String, headers: String, useDns: Boolean): String?
    external fun adblockPopup(url: String, page: String): Boolean
    external fun dnsTest(): String?
    external fun mediaRank(input: String): String?
    external fun fileClass(name: String, mime: String): String?
    external fun shelfView(input: String): String?
    external fun sourceSpans(text: String): String?
    external fun dlText(url: String, headers: String, useDns: Boolean): String?
    external fun bmTree(data: String): String?
    external fun bmPut(data: String, old: String, name: String, url: String, folder: String): String?
    external fun bmFolder(data: String, old: String, new: String): String?
    external fun bmImport(data: String, html: String): String?
    external fun bmExport(data: String): String?
    external fun bmDates(old: String, new: String, map: String, now: String): String?
    external fun bmTreeDated(data: String, map: String): String?
    external fun mediaKind(url: String): String?
    external fun groupCards(books: String, byName: Boolean, asc: Boolean): String?
    external fun continuePick(percents: String): String?
    external fun sameSizes(sizes: String): String?
    external fun footnote(html: String, id: String): String?
    external fun xray(paths: String, current: String, name: String): String?
    external fun suggest(candidates: String, query: String): String?
    // nama berkas baru untuk Ganti nama (aturan nama ada di Rust); null bila kosong, alasannya di lastMessage()
    external fun renameTarget(old: String, input: String): String?
    // pencarian isi buku dan statistik: teks polos semua bab EPUB (dipisah U+0001), jumlah kata satu bab (-1 = gagal), "kata,karakter,gambar"
    external fun opfPath(xml: String): String?
    external fun opfSpine(xml: String): String?
    external fun opfTocFiles(xml: String): String?
    external fun editorHtml(op: Int, html: String): String?
    external fun siteOff(list: String, host: String): Boolean
    external fun hasOwnDownloader(url: String): Boolean
    external fun epubName(name: String, mime: String, forced: Boolean): String?
    external fun numberedName(name: String, n: Long): String?
    external fun probeUrls(url: String): String?
    external fun isZipReply(code: Int, first: Int, second: Int): Boolean
    external fun sentences(text: String): String?
    external fun guessLang(text: String): String?
    external fun lookupUrl(kind: Int, text: String, lang: String): String?
    external fun comicPages(names: String): String?
    external fun pageWindow(total: Int, per: Int, page: Int): String?
    external fun epubTextsFd(fd: Int): String?
    external fun epubTexts(epub: ByteArray): String?
    external fun wordCount(html: String): Int
    external fun htmlStats(html: String): String?
    // rapikan teks (spasi ganda, paragraf kosong) dan perbaikan XHTML sebelum simpan
    external fun tidyHtml(html: String, spaces: Boolean, blanks: Boolean): String?
    external fun fixXhtml(html: String): String?
    // Detail Buku: metadata lengkap dari byte EPUB (JSON) dan tulis ulang EPUB dengan metadata baru
    external fun bookDetailRead(epub: ByteArray): String?
    external fun bookDetailWrite(epub: ByteArray, edits: String): ByteArray?
    // Perpustakaan online: isian alamat -> URL, dan apakah halaman bisa diunduh
    external fun isWattpadEntry(entry: String): Boolean
    external fun wattpadId(input: String): String?
    external fun gfontCss(css: String): String?
    external fun webNormalize(input: String, engine: String): String?
    external fun webEngines(): String?
    external fun webClosedPush(url: String)
    external fun webClosedPop(): String?
    external fun webReaderScript(): String?
    external fun webDownloadable(url: String): Boolean
    external fun webEpubLinks(links: String): String?
    external fun webSiteEpub(url: String): String?
    external fun splitByToc(opfPath: String): String?
    external fun opdsParse(xml: String, base: String): String?
    external fun webBarsNext(mode: Int, dy: Int, hidden: Boolean, tap: Boolean, pinned: Boolean): Int
    external fun webPageSwipe(dx: Float, dy: Float, ms: Int, width: Float, downX: Float, edge: Float): Int
    external fun webSwipeBlockJs(x: Float, y: Float): String?
    external fun webTopPadJs(px: Int, shown: Boolean): String?
    external fun webLongPressTarget(hitType: Int, extra: String): String?
    external fun tabsToSuspend(used: String, active: Int, keep: Int): String?
    external fun webDblTabJs(): String?
    // bookmark (bintang) Perpustakaan online
    external fun bmList(data: String): String?
    external fun bmHas(data: String, url: String): Boolean
    external fun bmToggle(data: String, url: String, title: String): String?
    external fun bmRemove(data: String, url: String): String?
    // OPDS: alamat pencarian, jenis berkas buku, alamat situs; nama berkas unduhan
    external fun opdsSearchUrl(template: String, term: String): String?
    external fun opdsSiteSearch(template: String, term: String, hasAuth: Boolean): String?
    external fun opdsExt(mime: String, href: String): String?
    external fun opdsWebUrl(feed: String): String?
    external fun safeTitle(title: String, fallback: String): String?
    external fun mobiToEpub(data: ByteArray, title: String): ByteArray?
    external fun metaRefresh(html: String, base: String): String?
    external fun arrange(saved: String, default: String): String?
    external fun reorder(saved: String, visible: String): String?
    external fun moveItem(spec: String, from: String, to: String, row: String): String?
    external fun iconLicense(json: String, prefix: String): String?
    external fun imageName(url: String, n: Int): String?
    external fun lockHash(secret: String, salt: String): String?
    external fun needsVerification(url: String): Boolean
    external fun mergeCookies(older: String, newer: String): String?
    external fun opdsSearchTemplate(xml: String, base: String): String?
    // browser: pemblokir iklan (adblock.rs) serta riwayat dan riwayat unduhan (weblog.rs)
    external fun adblockLoad(rules: String): Int
    external fun adblockBlock(url: String, pageHost: String): Boolean
    external fun adblockCss(host: String): String?
    external fun logUpsert(path: String, entry: String, bump: Boolean, cap: Int): Boolean
    external fun logPatch(path: String, id: String, patch: String): Boolean
    external fun logList(path: String, query: String, limit: Int, tzMin: Int): String?
    external fun logRemove(path: String, id: String): Boolean
    external fun logClear(path: String): Boolean
    external fun logFlush(path: String): Boolean
    // Baca txt/html/mht: diubah jadi EPUB sementara (hanya untuk dibaca)
    external fun docToEpub(ext: String, data: ByteArray, title: String): ByteArray?
    // penanda rata tengah <ctr>; isi berkas CSS tertaut dibaca Kotlin lalu dikirim sebagai linkedCss
    external fun centerHints(html: String, linkedCss: String): String?
    // pemeriksa EPUB pada folder kerja: hasil JSON {issues:[...]} / {fixed, touched, left}
    // bab yang layak disisipkan dari EPUB sumber yang sudah dibongkar ke folder (JSON: dir, chapters[{p,t}], skip[])
    external fun mergeScan(dir: String): String?
    // metadata inti OPF (judul, penulis, bahasa) + salinan judul di NCX; daftar isi datar untuk editor
    external fun metaCoreRead(xml: String): String?
    external fun metaCoreWrite(xml: String, title: String, author: String, lang: String): String?
    external fun ncxSync(ncx: String, title: String, author: String): String?
    external fun tocFlat(opf: String, chapters: String): String?
    // halaman web / cerita OS77 menjadi JSON {title, author, body, len, info}
    external fun linkParse(html: String, url: String): String?
    external fun sbPage(row: String): String?
    external fun checkEpub(dir: String): String?
    external fun fixEpub(dir: String): String?
    // kemas folder kerja jadi .epub langsung dari disk
    external fun zipDir(dir: String, out: String): Boolean
    /** Bongkar byte EPUB ke folder kerja (jalur zip berbahaya dilewati). */
    external fun unzipTo(data: ByteArray, dir: String): Boolean
    /** Ubah <img src="data:..."> di semua bab jadi berkas gambar + entri manifest. Mengembalikan jumlah tag diubah, -1 bila gagal. */
    external fun externalizeImages(dir: String): Int
    external fun titles(epub: ByteArray): String?
    external fun tambahJudul(epub: ByteArray, after: Int, names: String): ByteArray?
    external fun susunUlang(epub: ByteArray, spec: String): ByteArray?
    external fun ringkas(epub: ByteArray): String?
    external fun periksa(epub: ByteArray): String?
    external fun perbaiki(epub: ByteArray): ByteArray?
    external fun setCover(epub: ByteArray, mode: String, img: ByteArray): ByteArray?

    // statistik membaca (ReadStats) dan pembagian halaman daftar: hitungan murni di Rust
    external fun statsCalc(op: Int, sec: IntArray, words: IntArray, arg: Int): Int
    external fun pagingCalc(op: Int, a: Int, b: Int, c: Int): Int

    // unduhan Wattpad: jaringan di Kotlin, pembersihan HTML + penyusunan EPUB di Rust
    external fun wpBegin()
    /** Penerbit, tanggal terbit, dan bahasa buku ([lang] kosong = Indonesia) untuk metadata EPUB yang dibangun berikutnya. */
    external fun wpMeta(publisher: String, date: String, lang: String)
    external fun wpImage(url: String, data: ByteArray, mime: String): String?
    external fun wpChapter(title: String, raw: String)
    /** Isi satu halaman web: dipecah jadi beberapa bab bila judulnya jelas. Mengembalikan jumlah bab yang ditambahkan. */
    external fun wpChapterAuto(title: String, raw: String): Int
    external fun wpBuild(title: String, author: String, desc: String, cover: String, url: String): ByteArray?

    // sorotan, catatan, penanda (kind 0 = sorotan, 1 = penanda): format simpan, pemetaan nomor bab, pemecahan bab
    external fun marksParse(kind: Int, raw: String): String?
    external fun marksEncode(kind: Int, json: String): String?
    external fun marksRemap(raw: String, kind: Int, a: Int, b: Int, table: IntArray): String?
    external fun marksRemapIdx(kind: Int, a: Int, b: Int, table: IntArray, ch: Int): Int
    external fun marksSplit(kind: Int, raw: String, cur: Int, off: Int): String?

    // sampul EPUB langsung dari berkas di disk (jalur /proc/self/fd/N) dan entitas XML
    external fun coverFromPath(path: String): ByteArray?
    external fun xmlDecode(s: String): String?
    external fun xmlEncode(s: String): String?

    // jelajah folder: urutan isi (names dipisah U+0001), label ukuran / sub-judul, tanda isi folder, cache TSV
    external fun kidsSort(names: String, mods: LongArray, sizes: LongArray, dirs: BooleanArray, mode: Int, asc: Boolean): IntArray?
    external fun fmtSize(b: Long, dec: String): String?
    external fun metaSub(path: String, size: Long, dir: Boolean, date: String, dec: String): String?
    external fun kidsSig(ids: String, names: String, mods: LongArray, sizes: LongArray): Long
    external fun folderTsv(op: Int, key: String, data: String): String?
}
