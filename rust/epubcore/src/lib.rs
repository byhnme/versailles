//! Inti alat EPUB (port epub.cjs) untuk APK FileViewer, dipanggil dari Kotlin lewat JNI.
//! Semua fungsi tanpa status per-buku: byte EPUB masuk, byte EPUB (atau JSON) keluar.
//! Pesan/laporan terakhir diambil dengan lastMessage().

#![allow(dead_code)]

mod adblock;
mod update;
mod zoom;
mod dl;
mod dns;
mod media;
mod shelfview;
mod source;
mod bookdetail;
mod bookmarks;
mod gfont;
mod paging;
mod reading;
mod webdl;
mod edhtml;
mod opfread;
mod bookmeta;
mod browse;
mod centerhints;
mod mobi;
mod cover;
mod dataimg;
mod docconv;
mod epub;
mod epubcheck;
mod epubgen;
mod filename;
mod flattoc;
mod htmldom;
mod htmlfix;
mod htmltext;
mod helpers;
mod metacore;
mod marks;
mod mergesrc;
mod searchtext;
mod statscore;
mod toc;
mod tocedit;
mod tocsplit;
mod iconlic;
mod layout;
mod lock;
mod opds;
mod smallcaps;
mod tools;
mod util;
mod weblog;
mod weburl;
mod webpage;
mod wattpad;

use std::sync::Mutex;

use jni::objects::{JBooleanArray, JByteArray, JIntArray, JLongArray, JObject, JString};
use jni::sys::{jboolean, jbyteArray, jfloat, jint, jintArray, jlong, jstring};
use jni::JNIEnv;
use serde::Serialize;

use util::b64_decode;

static LAST: Mutex<String> = Mutex::new(String::new());
static MERGE: Mutex<Vec<epub::Book>> = Mutex::new(Vec::new());
static SPLITS: Mutex<Vec<(String, Vec<u8>)>> = Mutex::new(Vec::new());

fn set_last(s: String) {
    if let Ok(mut g) = LAST.lock() {
        *g = s;
    }
}

fn guard<T>(f: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)) {
        Ok(r) => r,
        Err(_) => Err("kesalahan internal (panic) di modul Rust".to_string()),
    }
}

fn out_bytes(env: &mut JNIEnv, v: Result<Vec<u8>, String>) -> jbyteArray {
    match v {
        Ok(b) => match env.byte_array_from_slice(&b) {
            Ok(a) => a.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Err(e) => {
            set_last(e);
            std::ptr::null_mut()
        }
    }
}

fn out_str(env: &mut JNIEnv, v: Result<String, String>) -> jstring {
    match v {
        Ok(s) => match env.new_string(s) {
            Ok(j) => j.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Err(e) => {
            set_last(e);
            std::ptr::null_mut()
        }
    }
}

fn run_apply(data: &[u8], opts_json: &str) -> Result<Vec<u8>, String> {
    let opts: tools::Opts = serde_json::from_str(opts_json).map_err(|e| format!("opsi tidak valid: {}", e))?;
    let (mut b, _) = epub::Book::from_bytes(data)?;
    let mut rep: Vec<String> = Vec::new();

    if opts.perbaiki {
        for l in b.perbaiki() {
            rep.push(l);
        }
    }
    if !opts.buang.is_empty() {
        rep.push(format!("buang teks: {} bagian dihapus", b.buang(&opts.buang)));
    }
    if !opts.ubah.is_empty() {
        rep.push(format!("ubah teks: {} bagian diganti", b.ubah(&opts.ubah)));
    }
    for sp in &opts.buang_baris {
        rep.push(format!("buang baris \"{}\": {} baris", sp, b.buang_baris(sp)));
    }
    for t in &opts.teks {
        rep.push(format!("sisip teks dekat \"{}\": {} tempat", t.pemicu, b.sisip_teks(&t.pemicu, &t.baru, t.sebelum)));
    }
    for gm in &opts.gambar {
        match b.sisip_gambar(&gm.pemicu, &b64_decode(&gm.file), gm.sebelum) {
            Ok(n) => rep.push(format!("sisip gambar dekat \"{}\": {} tempat", gm.pemicu, n)),
            Err(e) => rep.push(format!("[!] sisip gambar: {}", e)),
        }
    }
    if !opts.hapus_gambar.trim().is_empty() {
        match b.hapus_gambar(&opts.hapus_gambar) {
            Ok(n) => rep.push(format!("hapus gambar {}: {} kemunculan", opts.hapus_gambar, n)),
            Err(e) => rep.push(format!("[!] hapus gambar: {}", e)),
        }
    }
    for gg in &opts.ganti_gambar {
        match b.ganti_gambar(gg.nomor, b64_decode(&gg.file)) {
            Ok(()) => rep.push(format!("ganti gambar nomor {}", gg.nomor)),
            Err(e) => rep.push(format!("[!] ganti gambar: {}", e)),
        }
    }
    if !opts.penulis.trim().is_empty() {
        rep.push(b.set_penulis(opts.penulis.trim()));
    }
    // gambar sampul "nomor" dipastikan dulu (nomor mengacu ke buku sebelum judul dihapus)
    let mut pre_cover: Option<String> = None;
    if opts.sampul == "nomor" {
        pre_cover = b.images(false).iter().find(|i| i.no == opts.sampul_nomor).map(|i| i.path.clone());
    }
    if !opts.hapus_judul.is_empty() {
        match b.hapus_judul(&opts.hapus_judul, pre_cover.as_deref()) {
            Ok(note) => rep.push(note),
            Err(e) => rep.push(format!("[!] hapus judul: {}", e)),
        }
    }
    if !opts.sampul.is_empty() {
        let author = if opts.penulis.trim().is_empty() { b.creator() } else { opts.penulis.trim().to_string() };
        let file = if opts.sampul == "file" { Some(b64_decode(&opts.sampul_file)) } else { None };
        let res = match pre_cover {
            Some(ref p) => b.set_cover_from_path(p, &format!("sampul: gambar nomor {}", opts.sampul_nomor)),
            None => b.set_cover(&opts.sampul, opts.sampul_nomor, file, &author),
        };
        match res {
            Ok(note) => rep.push(note),
            Err(e) => rep.push(format!("[!] sampul: {}", e)),
        }
    }
    if opts.spasi {
        let gap = if opts.jarak > 0.0 { opts.jarak } else { 1.0 };
        let lh = if opts.baris > 0.0 { opts.baris } else { 1.7 };
        rep.push(b.spasi(gap, lh, opts.rata));
    }
    if rep.is_empty() {
        rep.push("tidak ada yang diubah".to_string());
    }
    let bytes = b.export()?;
    set_last(rep.join("\n"));
    Ok(bytes)
}

// ---------------------------------------------------------------- JNI

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_images<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let mut v = b.images_with_cover(true);
        for i in v.iter_mut() {
            if i.thumb.len() > 350_000 {
                i.thumb.clear();
            }
        }
        serde_json::to_string(&v).map_err(|e| e.to_string())
    });
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_applyOpts<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
    opts: JString<'l>,
) -> jbyteArray {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let opts_s: String = env.get_string(&opts).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| run_apply(&data, &opts_s));
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_lastMessage<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>) -> jstring {
    let s = LAST.lock().map(|g| g.clone()).unwrap_or_default();
    out_str(&mut env, Ok(s))
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mergeClear<'l>(_env: JNIEnv<'l>, _this: JObject<'l>) {
    if let Ok(mut q) = MERGE.lock() {
        q.clear();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mergeAdd<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, info) = epub::Book::from_bytes(&data)?;
        MERGE.lock().map_err(|e| e.to_string())?.push(b);
        Ok(info.title)
    });
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mergeRun<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    title: JString<'l>,
    with_chapters: jboolean,
) -> jbyteArray {
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| {
        let q = MERGE.lock().map_err(|e| e.to_string())?;
        tools::gabung(&q, &t, with_chapters != 0)
    });
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_splitRun<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jint {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let parts = b.pisah()?;
        let n = parts.len();
        *SPLITS.lock().map_err(|e| e.to_string())? = parts;
        Ok(n)
    });
    match r {
        Ok(n) => n as jint,
        Err(e) => {
            set_last(e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_splitRunN<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
    per: jint,
) -> jint {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let parts = b.pisah_n(if per > 0 { per as usize } else { 0 })?;
        let n = parts.len();
        *SPLITS.lock().map_err(|e| e.to_string())? = parts;
        Ok(n)
    });
    match r {
        Ok(n) => n as jint,
        Err(e) => {
            set_last(e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_splitName<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    i: jint,
) -> jstring {
    let r = SPLITS
        .lock()
        .ok()
        .and_then(|s| s.get(i as usize).map(|p| p.0.clone()))
        .ok_or_else(|| "bagian tidak ada".to_string());
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_splitGet<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    i: jint,
) -> jbyteArray {
    let r = SPLITS
        .lock()
        .ok()
        .and_then(|s| s.get(i as usize).map(|p| p.1.clone()))
        .ok_or_else(|| "bagian tidak ada".to_string());
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bookMetaRead<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| bookmeta::read_json(&x));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bookMetaWrite<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
    neu: JString<'l>,
    old: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let n: String = env.get_string(&neu).map(|j| j.into()).unwrap_or_default();
    let o: String = env.get_string(&old).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| bookmeta::write_json(&x, &n, &o));
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- daftar isi dari h1/h2

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tocHeads<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| toc::heads_json(&h));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tocLocate<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    opf: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&opf).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| toc::locate_json(&x));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tocBuild<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&input).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| toc::build_json(&x));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tocEdit<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&input).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| tocedit::run_json(&x));
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- pembersih HTML dan teks polos

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_cleanHtml<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(htmltext::clean_html(&h)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_fontSizeHints<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(htmltext::font_size_hints(&h)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_plainText<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(htmltext::plain_text(&h)));
    out_str(&mut env, r)
}

/// Nama berkas baru yang aman untuk "Ganti nama" (karakter terlarang, ekstensi lama dipertahankan). null + lastMessage() bila nama kosong.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_renameTarget<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    old: JString<'l>,
    input: JString<'l>,
) -> jstring {
    let o: String = env.get_string(&old).map(|j| j.into()).unwrap_or_default();
    let i: String = env.get_string(&input).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| filename::rename_target(&o, &i));
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- pencarian isi buku dan statistik

/// Teks polos semua bab EPUB (dipisah U+0001) untuk pencarian di semua buku.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_epubTexts<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| searchtext::epub_texts(&data));
    out_str(&mut env, r)
}

/// Perkiraan jumlah kata satu bab (progres baca); -1 bila gagal.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wordCount<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jint {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    match guard(|| Ok(searchtext::word_count(&h))) {
        Ok(n) => n,
        Err(e) => {
            set_last(e);
            -1
        }
    }
}

/// "kata,karakter,gambar" satu bab untuk dialog Statistik.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_htmlStats<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| {
        let (w, c, i) = searchtext::html_stats(&h);
        Ok(format!("{},{},{}", w, c, i))
    });
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- rapikan teks dan perbaikan XHTML

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tidyHtml<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
    spaces: jboolean,
    blanks: jboolean,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(htmlfix::tidy_html(&h, spaces != 0, blanks != 0)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_fixXhtml<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(htmlfix::fix_xhtml(&h)));
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- penanda rata tengah (<ctr>)

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_centerHints<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
    linked_css: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let c: String = env.get_string(&linked_css).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(centerhints::center_hints(&h, &c)));
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- pemeriksa EPUB

/// Bab-bab yang layak disisipkan dari EPUB sumber yang sudah dibongkar ke [dir] (JSON: dir, chapters[{p,t}], skip[]).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mergeScan<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
) -> jstring {
    let d: String = env.get_string(&dir).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| mergesrc::scan(&d));
    out_str(&mut env, r)
}

/// Judul, penulis, bahasa dari OPF (JSON: title, creator, language).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_metaCoreRead<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| metacore::read_core(&x));
    out_str(&mut env, r)
}

/// Teks OPF baru dengan judul, penulis, dan bahasa diterapkan.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_metaCoreWrite<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
    title: JString<'l>,
    author: JString<'l>,
    lang: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let a: String = env.get_string(&author).map(|j| j.into()).unwrap_or_default();
    let l: String = env.get_string(&lang).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| metacore::write_core(&x, &t, &a, &l));
    out_str(&mut env, r)
}

/// Teks NCX baru dengan judul dan penulis disamakan dengan metadata buku.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_ncxSync<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    ncx: JString<'l>,
    title: JString<'l>,
    author: JString<'l>,
) -> jstring {
    let n: String = env.get_string(&ncx).map(|j| j.into()).unwrap_or_default();
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let a: String = env.get_string(&author).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| metacore::ncx_sync(&n, &t, &a));
    out_str(&mut env, r)
}

/// Daftar isi datar [{t, i}] dari nav/NCX; [chapters] = JSON array jalur mutlak bab menurut urutan baca.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tocFlat<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    opf: JString<'l>,
    chapters: JString<'l>,
) -> jstring {
    let o: String = env.get_string(&opf).map(|j| j.into()).unwrap_or_default();
    let c: String = env.get_string(&chapters).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| {
        let list: Vec<String> = serde_json::from_str(&c).map_err(|e| format!("daftar bab tidak valid: {}", e))?;
        flattoc::flat(&o, &list)
    });
    out_str(&mut env, r)
}

/// Halaman web (fitur unduh dari tautan) menjadi JSON {title, author, body, len, info}; null bila isinya terlalu sedikit.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_linkParse<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
    url: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let u: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| webpage::link_parse(&h, &u).map(|p| p.to_json()).ok_or_else(|| "isi tidak cukup".to_string()));
    out_str(&mut env, r)
}

/// Satu baris cerita OS77 (JSON) menjadi JSON {title, author, body, len, info}; null bila terkunci/kosong/terlalu pendek.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_sbPage<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    row: JString<'l>,
) -> jstring {
    let r0: String = env.get_string(&row).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| webpage::sb_page(&r0).map(|p| p.to_json()).ok_or_else(|| "cerita tidak bisa dipakai".to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_checkEpub<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
) -> jstring {
    let d: String = env.get_string(&dir).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| epubcheck::check_json(&d));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_fixEpub<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
) -> jstring {
    let d: String = env.get_string(&dir).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| epubcheck::fix(&d));
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- pengemasan EPUB dari folder kerja

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_externalizeImages<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
) -> jint {
    let d: String = env.get_string(&dir).map(|j| j.into()).unwrap_or_default();
    match guard(|| dataimg::externalize(&d)) {
        Ok(n) => n as jint,
        Err(e) => {
            set_last(e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_zipDir<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
    out: JString<'l>,
) -> jboolean {
    let d: String = env.get_string(&dir).map(|j| j.into()).unwrap_or_default();
    let o: String = env.get_string(&out).map(|j| j.into()).unwrap_or_default();
    match guard(|| epub::zip_dir(&d, &o)) {
        Ok(()) => 1,
        Err(e) => {
            set_last(e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_unzipTo<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    data: JByteArray<'l>,
    dir: JString<'l>,
) -> jboolean {
    let bytes = env.convert_byte_array(&data).unwrap_or_default();
    let d: String = env.get_string(&dir).map(|j| j.into()).unwrap_or_default();
    match guard(|| epub::unzip_to(&bytes, &d)) {
        Ok(()) => 1,
        Err(e) => {
            set_last(e);
            0
        }
    }
}

// ---------------------------------------------------------------- Wattpad (unduhan dilakukan di Kotlin)

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wpBegin<'l>(_env: JNIEnv<'l>, _this: JObject<'l>) {
    wattpad::begin();
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wpImage<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
    data: JByteArray<'l>,
    mime: JString<'l>,
) -> jstring {
    let u: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let m: String = env.get_string(&mime).map(|j| j.into()).unwrap_or_default();
    let d = env.convert_byte_array(&data).unwrap_or_default();
    match wattpad::add_image(&u, d, &m) {
        Some(n) => out_str(&mut env, Ok(n)),
        None => std::ptr::null_mut(),
    }
}

/// Isi satu halaman web sebagai bab: dipecah menjadi beberapa bab bila judul-judulnya jelas. Mengembalikan jumlah bab yang ditambahkan.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wpChapterAuto<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    title: JString<'l>,
    raw: JString<'l>,
) -> jint {
    let t = jstr(&mut env, &title);
    let r = jstr(&mut env, &raw);
    if r.is_empty() {
        wattpad::add_chapter_failed(&t);
        return 1;
    }
    match guard(|| Ok(wattpad::add_chapters_auto(&t, &r))) {
        Ok(n) => n as jint,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wpChapter<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    title: JString<'l>,
    raw: JString<'l>,
) {
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let r: String = env.get_string(&raw).map(|j| j.into()).unwrap_or_default();
    if r.is_empty() {
        wattpad::add_chapter_failed(&t);
    } else {
        let _ = guard(|| {
            wattpad::add_chapter(&t, &r);
            Ok(())
        });
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wpBuild<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    title: JString<'l>,
    author: JString<'l>,
    desc: JString<'l>,
    cover: JString<'l>,
    url: JString<'l>,
) -> jbyteArray {
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let a: String = env.get_string(&author).map(|j| j.into()).unwrap_or_default();
    let d: String = env.get_string(&desc).map(|j| j.into()).unwrap_or_default();
    let c: String = env.get_string(&cover).map(|j| j.into()).unwrap_or_default();
    let u: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| wattpad::build(&t, &a, &d, &c, &u));
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tambahJudul<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
    after: jint,
    names: JString<'l>,
) -> jbyteArray {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let nm: String = env.get_string(&names).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let names: Vec<String> = serde_json::from_str(&nm).unwrap_or_default();
        let q = MERGE.lock().map_err(|e| e.to_string())?;
        let (bytes, note) = tools::tambah_judul(&b, &q, &names, after.max(0) as usize)?;
        set_last(note);
        Ok(bytes)
    });
    out_bytes(&mut env, r)
}

// ---------------------------------------------------------------- daftar judul + status sampul

#[derive(Serialize)]
struct ChInfo {
    i: usize,
    t: String,
}

#[derive(Serialize)]
struct TitleInfo {
    no: usize,
    title: String,
    chapters: usize,
    items: Vec<ChInfo>,
}

#[derive(Serialize)]
struct Overview {
    cover: bool,
    titles: Vec<TitleInfo>,
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_titles<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let titles: Vec<TitleInfo> = b
            .judul_list()
            .into_iter()
            .enumerate()
            .map(|(i, (title, from, to0))| {
                let to = to0.min(b.chapters.len());
                let items: Vec<ChInfo> = (from..to)
                    .map(|c| {
                        let name = b
                            .toc
                            .iter()
                            .find(|t| t.idx == c)
                            .map(|t| t.title.clone())
                            .unwrap_or_else(|| format!("Halaman {}", c - from + 1));
                        ChInfo { i: c, t: name }
                    })
                    .collect();
                TitleInfo { no: i + 1, title, chapters: to.saturating_sub(from), items }
            })
            .collect();
        let ov = Overview { cover: b.cover_exists(), titles };
        serde_json::to_string(&ov).map_err(|e| e.to_string())
    });
    out_str(&mut env, r)
}

// ---------------------------------------------------------------- susun ulang judul, ringkasan, periksa, perbaiki

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_susunUlang<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
    spec: JString<'l>,
) -> jbyteArray {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let sp: String = env.get_string(&spec).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let s: tools::Susunan = serde_json::from_str(&sp).map_err(|e| format!("susunan tidak valid: {}", e))?;
        let (bytes, note) = tools::susun_ulang(&b, &s)?;
        set_last(note);
        Ok(bytes)
    });
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_ringkas<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        serde_json::to_string(&b.ringkas()).map_err(|e| e.to_string())
    });
    out_str(&mut env, r)
}

#[derive(Serialize)]
struct Laporan {
    total: usize,
    daftar: Vec<tools::Masalah>,
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_periksa<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (b, _) = epub::Book::from_bytes(&data)?;
        let all = b.periksa();
        let total = all.len();
        let daftar: Vec<tools::Masalah> = all.into_iter().take(300).collect();
        serde_json::to_string(&Laporan { total, daftar }).map_err(|e| e.to_string())
    });
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_perbaiki<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jbyteArray {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| {
        let (mut b, _) = epub::Book::from_bytes(&data)?;
        let rep = b.perbaiki();
        let bytes = b.export()?;
        set_last(rep.join("\n"));
        Ok(bytes)
    });
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_setCover<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
    mode: JString<'l>,
    img: JByteArray<'l>,
) -> jbyteArray {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let md: String = env.get_string(&mode).map(|j| j.into()).unwrap_or_default();
    let im = env.convert_byte_array(&img).unwrap_or_default();
    let r = guard(|| {
        let (mut b, _) = epub::Book::from_bytes(&data)?;
        let author = b.creator();
        let f = if im.is_empty() { None } else { Some(im.clone()) };
        // mode "nomor:N" = pakai gambar nomor N dari daftar gambar buku (nomor sama dengan di Alat EPUB)
        let (mode_name, no): (String, usize) = match md.split_once(':') {
            Some((m, n)) if m == "nomor" => ("nomor".to_string(), n.trim().parse().unwrap_or(0)),
            _ => (md.clone(), 0),
        };
        let note = b.set_cover(&mode_name, no, f, &author)?;
        set_last(note);
        b.export()
    });
    out_bytes(&mut env, r)
}


// ---------------------------------------------------------------- Detail Buku, sinkron cloud, alamat web

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bookDetailRead<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
) -> jstring {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let r = guard(|| bookdetail::read(&data));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bookDetailWrite<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    epub: JByteArray<'l>,
    edits: JString<'l>,
) -> jbyteArray {
    let data = env.convert_byte_array(&epub).unwrap_or_default();
    let e: String = env.get_string(&edits).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| bookdetail::write(&data, &e));
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webNormalize<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
    engine: JString<'l>,
) -> jstring {
    let s: String = env.get_string(&input).map(|j| j.into()).unwrap_or_default();
    let e: String = env.get_string(&engine).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(weburl::normalize(&s, &e)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webEngines<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
) -> jstring {
    let r = guard(|| Ok(weburl::engines()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webClosedPush<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
) {
    let s: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    weburl::closed_push(&s);
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webClosedPop<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
) -> jstring {
    let r = guard(|| Ok(weburl::closed_pop()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webReaderScript<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
) -> jstring {
    let r = guard(|| Ok(weburl::READER_JS.to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webDownloadable<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
) -> jboolean {
    let s: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    match guard(|| Ok(weburl::downloadable(&s))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wpMeta<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    publisher: JString<'l>,
    date: JString<'l>,
    lang: JString<'l>,
) {
    let p: String = env.get_string(&publisher).map(|j| j.into()).unwrap_or_default();
    let d: String = env.get_string(&date).map(|j| j.into()).unwrap_or_default();
    let l: String = env.get_string(&lang).map(|j| j.into()).unwrap_or_default();
    let _ = guard(|| {
        wattpad::set_meta(&p, &d, &l);
        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webEpubLinks<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    links: JString<'l>,
) -> jstring {
    let s: String = env.get_string(&links).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(weburl::epub_links(&s)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webBarsNext<'l>(
    _env: JNIEnv<'l>,
    _this: JObject<'l>,
    mode: jint,
    dy: jint,
    hidden: jboolean,
    tap: jboolean,
    pinned: jboolean,
) -> jint {
    weburl::bars_next(mode, dy, hidden != 0, tap != 0, pinned != 0)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webLongPressTarget<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    hit_type: jint,
    extra: JString<'l>,
) -> jstring {
    let s: String = env.get_string(&extra).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(weburl::long_press_target(hit_type, &s)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_tabsToSuspend<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    used: JString<'l>,
    active: jint,
    keep: jint,
) -> jstring {
    let s: String = env.get_string(&used).map(|j| j.into()).unwrap_or_default();
    let a = if active < 0 { 0usize } else { active as usize };
    let k = if keep < 0 { 0usize } else { keep as usize };
    let r = guard(|| Ok(weburl::tabs_to_suspend(&s, a, k)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webPageSwipe<'l>(_env: JNIEnv<'l>, _this: JObject<'l>, dx: f32, dy: f32, ms: jint, width: f32, down_x: f32, edge: f32) -> jint {
    weburl::page_swipe(dx, dy, ms, width, down_x, edge)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webSwipeBlockJs<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, x: f32, y: f32) -> jstring {
    let r = guard(|| Ok(weburl::swipe_block_js(x, y)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webTopPadJs<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, px: jint, shown: jboolean) -> jstring {
    let r = guard(|| Ok(weburl::top_pad_js(px, shown != 0)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webDblTabJs<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>) -> jstring {
    let r = guard(|| Ok(weburl::DBL_TAB_JS.to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opdsParse<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
    base: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&base).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::parse_feed(&x, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opdsSearchTemplate<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
    base: JString<'l>,
) -> jstring {
    let x: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&base).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::search_template(&x, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mobiToEpub<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    data: JByteArray<'l>,
    title: JString<'l>,
) -> jbyteArray {
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let d = env.convert_byte_array(&data).unwrap_or_default();
    let r = guard(|| mobi::convert(&d, &t));
    out_bytes(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_metaRefresh<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
    base: JString<'l>,
) -> jstring {
    let h: String = env.get_string(&html).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&base).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::meta_refresh(&h, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_needsVerification<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
) -> jni::sys::jboolean {
    let u: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    opds::needs_verification(&u) as jni::sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mergeCookies<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    older: JString<'l>,
    newer: JString<'l>,
) -> jstring {
    let a: String = env.get_string(&older).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&newer).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::merge_cookies(&a, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_lockHash<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    secret: JString<'l>,
    salt: JString<'l>,
) -> jstring {
    let a: String = env.get_string(&secret).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&salt).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(lock::hash(&a, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_arrange<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    saved: JString<'l>,
    default: JString<'l>,
) -> jstring {
    let a: String = env.get_string(&saved).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&default).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(layout::arrange(&a, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_imageName<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
    n: jni::sys::jint,
) -> jstring {
    let a: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(layout::image_name(&a, n.max(0) as u32)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_reorder<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    saved: JString<'l>,
    visible: JString<'l>,
) -> jstring {
    let a: String = env.get_string(&saved).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&visible).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(layout::reorder(&a, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_moveItem<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    spec: JString<'l>,
    from: JString<'l>,
    to: JString<'l>,
    row: JString<'l>,
) -> jstring {
    let spec: String = env.get_string(&spec).map(|j| j.into()).unwrap_or_default();
    let from: String = env.get_string(&from).map(|j| j.into()).unwrap_or_default();
    let to: String = env.get_string(&to).map(|j| j.into()).unwrap_or_default();
    let row: String = env.get_string(&row).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(layout::move_item(&spec, &from, &to, &row)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_iconLicense<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    json: JString<'l>,
    prefix: JString<'l>,
) -> jstring {
    let a: String = env.get_string(&json).map(|j| j.into()).unwrap_or_default();
    let b: String = env.get_string(&prefix).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(iconlic::line(&a, &b)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_splitByToc<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    opf: JString<'l>,
) -> jstring {
    let s: String = env.get_string(&opf).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| tocsplit::split_by_toc(&s));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_webSiteEpub<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
) -> jstring {
    let s: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(weburl::site_epub(&s)));
    out_str(&mut env, r)
}

// ---------- browser: pemblokir iklan, riwayat, riwayat unduhan ----------

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_adblockLoad<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    rules: JString<'l>,
) -> jint {
    let s = jstr(&mut env, &rules);
    match guard(|| Ok(adblock::load(&s))) {
        Ok(n) => n as jint,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_adblockBlock<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
    page_host: JString<'l>,
) -> jboolean {
    let u = jstr(&mut env, &url);
    let h = jstr(&mut env, &page_host);
    match guard(|| Ok(adblock::should_block(&u, &h))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_adblockCss<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    host: JString<'l>,
) -> jstring {
    let h = jstr(&mut env, &host);
    let r = guard(|| Ok(adblock::cosmetic_css(&h)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_logUpsert<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
    entry: JString<'l>,
    bump: jboolean,
    cap: jint,
) -> jboolean {
    let p = jstr(&mut env, &path);
    let e = jstr(&mut env, &entry);
    match guard(|| Ok(weblog::upsert(&p, &e, bump != 0, cap.max(0) as usize))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_logPatch<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
    id: JString<'l>,
    patch: JString<'l>,
) -> jboolean {
    let p = jstr(&mut env, &path);
    let i = jstr(&mut env, &id);
    let j = jstr(&mut env, &patch);
    match guard(|| Ok(weblog::patch(&p, &i, &j))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_logList<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
    query: JString<'l>,
    limit: jint,
    tz_min: jint,
) -> jstring {
    let p = jstr(&mut env, &path);
    let q = jstr(&mut env, &query);
    let r = guard(|| Ok(weblog::list(&p, &q, limit.max(0) as usize, tz_min as i64)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_logRemove<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
    id: JString<'l>,
) -> jboolean {
    let p = jstr(&mut env, &path);
    let i = jstr(&mut env, &id);
    match guard(|| Ok(weblog::remove(&p, &i))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_logClear<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
) -> jboolean {
    let p = jstr(&mut env, &path);
    match guard(|| Ok(weblog::clear(&p))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_logFlush<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
) -> jboolean {
    let p = jstr(&mut env, &path);
    match guard(|| Ok(weblog::flush(&p))) {
        Ok(true) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_docToEpub<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    ext: JString<'l>,
    data: JByteArray<'l>,
    title: JString<'l>,
) -> jbyteArray {
    let e: String = env.get_string(&ext).map(|j| j.into()).unwrap_or_default();
    let t: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let d = env.convert_byte_array(&data).unwrap_or_default();
    let r = guard(|| docconv::convert(&e, &d, &t));
    out_bytes(&mut env, r)
}

// ---------------------------------------------------------------- statistik membaca dan pembagian halaman

fn read_ints(env: &mut JNIEnv, a: &JIntArray) -> Vec<i32> {
    let n = env.get_array_length(a).unwrap_or(0);
    let n = if n < 0 { 0 } else { n as usize };
    let mut buf = vec![0i32; n];
    if n > 0 {
        let _ = env.get_int_array_region(a, 0, &mut buf);
    }
    buf
}

/// Hitungan ReadStats: op 0 wpm, 1 punya kecepatan pribadi, 2 rentetan, 3 rentetan terbaik, 4 hari aktif dalam [arg] hari.
/// [sec] / [words]: detik dan kata per hari (indeks 0 = hari ini). Mengembalikan -1 bila gagal.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_statsCalc<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    op: jint,
    sec: JIntArray<'l>,
    words: JIntArray<'l>,
    arg: jint,
) -> jint {
    let s = read_ints(&mut env, &sec);
    let w = read_ints(&mut env, &words);
    match guard(|| Ok(statscore::calc(op, &s, &w, arg))) {
        Ok(v) => v,
        Err(e) => {
            set_last(e);
            -1
        }
    }
}

/// Pembagian halaman daftar: op 0 jumlah halaman (a = total, b = ukuran), op 1 jepit halaman (a = halaman, b = total, c = ukuran).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_pagingCalc<'l>(
    _env: JNIEnv<'l>,
    _this: JObject<'l>,
    op: jint,
    a: jint,
    b: jint,
    c: jint,
) -> jint {
    match guard(|| Ok(statscore::paging(op, a, b, c))) {
        Ok(v) => v,
        Err(e) => {
            set_last(e);
            -1
        }
    }
}


// ---------------------------------------------------------------- pembantu JNI untuk larik / teks

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_footnote<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    html: JString<'l>,
    id: JString<'l>,
) -> jstring {
    let h = jstr(&mut env, &html);
    let i = jstr(&mut env, &id);
    let r = guard(|| Ok(helpers::footnote(&h, &i)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_xray<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    paths: JString<'l>,
    current: JString<'l>,
    name: JString<'l>,
) -> jstring {
    let p = jstr(&mut env, &paths);
    let c = jstr(&mut env, &current);
    let n = jstr(&mut env, &name);
    let r = guard(|| helpers::xray(&p, &c, &n));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_suggest<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    candidates: JString<'l>,
    query: JString<'l>,
) -> jstring {
    let c = jstr(&mut env, &candidates);
    let q = jstr(&mut env, &query);
    let r = guard(|| helpers::suggest(&c, &q));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dirSizes<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    groups: JString<'l>,
) -> jstring {
    let g = jstr(&mut env, &groups);
    let r = guard(|| helpers::dir_sizes(&g));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_iconOrder<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    saved: JString<'l>,
    defaults: JString<'l>,
) -> jstring {
    let s = jstr(&mut env, &saved);
    let d = jstr(&mut env, &defaults);
    let r = guard(|| Ok(helpers::icon_order(&s, &d)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_shelf<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    entries: JString<'l>,
) -> jstring {
    let e = jstr(&mut env, &entries);
    let r = guard(|| helpers::shelf(&e));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_twin<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    entries: JString<'l>,
    uri: JString<'l>,
    name: JString<'l>,
    size: jni::sys::jlong,
) -> jstring {
    let e = jstr(&mut env, &entries);
    let u = jstr(&mut env, &uri);
    let n = jstr(&mut env, &name);
    let r = guard(|| helpers::twin(&e, &u, &n, size));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_facets<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| helpers::facets(&i));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_groupBooks<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| helpers::group(&i));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_groupCards<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
    by_name: jboolean,
    asc: jboolean,
) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| helpers::group_cards(&i, by_name != 0, asc != 0));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_continuePick<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| helpers::continue_pick(&i));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_sameSizes<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| helpers::same_sizes(&i));
    out_str(&mut env, r)
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|j| j.into()).unwrap_or_default()
}

fn read_longs(env: &mut JNIEnv, a: &JLongArray) -> Vec<i64> {
    let n = env.get_array_length(a).unwrap_or(0);
    let n = if n < 0 { 0 } else { n as usize };
    let mut buf = vec![0i64; n];
    if n > 0 {
        let _ = env.get_long_array_region(a, 0, &mut buf);
    }
    buf
}

fn read_bools(env: &mut JNIEnv, a: &JBooleanArray) -> Vec<bool> {
    let n = env.get_array_length(a).unwrap_or(0);
    let n = if n < 0 { 0 } else { n as usize };
    let mut buf = vec![0u8; n];
    if n > 0 {
        let _ = env.get_boolean_array_region(a, 0, &mut buf);
    }
    buf.into_iter().map(|b| b != 0).collect()
}

fn out_ints(env: &mut JNIEnv, v: Result<Vec<i32>, String>) -> jintArray {
    match v {
        Ok(d) => match env.new_int_array(d.len() as i32) {
            Ok(arr) => {
                let _ = env.set_int_array_region(&arr, 0, &d);
                arr.into_raw()
            }
            Err(_) => std::ptr::null_mut(),
        },
        Err(e) => {
            set_last(e);
            std::ptr::null_mut()
        }
    }
}

// ---------------------------------------------------------------- sorotan, catatan, penanda (marks.rs)

/// kind 0 = sorotan (teks simpanan -> JSON [{s,e,text,note}]), kind 1 = penanda (-> JSON [{c,o,l}]).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_marksParse<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    kind: jint,
    raw: JString<'l>,
) -> jstring {
    let r = jstr(&mut env, &raw);
    let out = guard(|| {
        if kind == 0 {
            serde_json::to_string(&marks::hl_parse(&r)).map_err(|e| e.to_string())
        } else {
            serde_json::to_string(&marks::bm_parse(&r)).map_err(|e| e.to_string())
        }
    });
    out_str(&mut env, out)
}

/// Kebalikan marksParse: JSON -> teks simpanan.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_marksEncode<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    kind: jint,
    json: JString<'l>,
) -> jstring {
    let j = jstr(&mut env, &json);
    let out = guard(|| {
        if kind == 0 {
            let rows: Vec<marks::Hl> = serde_json::from_str(&j).map_err(|e| e.to_string())?;
            Ok(marks::hl_encode(&rows))
        } else {
            let rows: Vec<marks::Bm> = serde_json::from_str(&j).map_err(|e| e.to_string())?;
            Ok(marks::bm_encode(&rows))
        }
    });
    out_str(&mut env, out)
}

/// Petakan nomor bab semua penanda (aturan: lihat marks::remap_idx); penanda yang babnya hilang dibuang.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_marksRemap<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    raw: JString<'l>,
    kind: jint,
    a: jint,
    b: jint,
    table: JIntArray<'l>,
) -> jstring {
    let r = jstr(&mut env, &raw);
    let t = read_ints(&mut env, &table);
    let out = guard(|| Ok(marks::bm_remap(&r, kind, a, b, &t)));
    out_str(&mut env, out)
}

/// Nomor bab baru untuk satu bab lama menurut aturan yang sama (-1 = hilang).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_marksRemapIdx<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    kind: jint,
    a: jint,
    b: jint,
    table: JIntArray<'l>,
    ch: jint,
) -> jint {
    let t = read_ints(&mut env, &table);
    match guard(|| Ok(marks::remap_idx(kind, a, b, &t, ch))) {
        Ok(v) => v,
        Err(e) => {
            set_last(e);
            ch
        }
    }
}

/// Bab dipecah di posisi [off]. kind 0 = sorotan bab itu (hasil JSON {keep, moved}), kind 1 = penanda (teks simpanan baru; [cur] = bab yang dipecah).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_marksSplit<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    kind: jint,
    raw: JString<'l>,
    cur: jint,
    off: jint,
) -> jstring {
    let r = jstr(&mut env, &raw);
    let out = guard(|| {
        if kind == 0 {
            let (keep, moved) = marks::hl_split(&r, off);
            Ok(serde_json::json!({ "keep": keep, "moved": moved }).to_string())
        } else {
            Ok(marks::bm_split(&r, cur, off))
        }
    });
    out_str(&mut env, out)
}

// ---------------------------------------------------------------- sampul dan entitas XML (cover.rs)

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_xmlDecode<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, s: JString<'l>) -> jstring {
    let t = jstr(&mut env, &s);
    let out = guard(|| Ok(cover::xml_decode(&t)));
    out_str(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_xmlEncode<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, s: JString<'l>) -> jstring {
    let t = jstr(&mut env, &s);
    let out = guard(|| Ok(cover::xml_encode(&t)));
    out_str(&mut env, out)
}

/// Isi mentah gambar sampul dari berkas EPUB di jalur [path] (mis. /proc/self/fd/N); null bila tidak ada, alasannya di lastMessage().
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_coverFromPath<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, path: JString<'l>) -> jbyteArray {
    let p = jstr(&mut env, &path);
    let out = guard(|| cover::cover_from_path(&p));
    out_bytes(&mut env, out)
}

// ---------------------------------------------------------------- jelajah folder (browse.rs)

/// Urutan indeks isi folder. [names] dipisah U+0001; mode 1 tanggal, 2 ukuran, selain itu nama; folder selalu di atas.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_kidsSort<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    names: JString<'l>,
    mods: JLongArray<'l>,
    sizes: JLongArray<'l>,
    dirs: JBooleanArray<'l>,
    mode: jint,
    asc: jboolean,
) -> jintArray {
    let nm = jstr(&mut env, &names);
    let m = read_longs(&mut env, &mods);
    let sz = read_longs(&mut env, &sizes);
    let d = read_bools(&mut env, &dirs);
    let out = guard(|| {
        let n = m.len();
        let names_v: Vec<String> = if n == 0 { Vec::new() } else { nm.split('\u{1}').map(|x| x.to_string()).collect() };
        if names_v.len() != n || sz.len() != n || d.len() != n {
            return Err("ukuran larik tidak sama".to_string());
        }
        Ok(browse::sort_idx(&names_v, &m, &sz, &d, mode, asc != 0).into_iter().map(|i| i as i32).collect::<Vec<i32>>())
    });
    out_ints(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_fmtSize<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, b: jlong, dec: JString<'l>) -> jstring {
    let sep = jstr(&mut env, &dec).chars().next().unwrap_or('.');
    let out = guard(|| Ok(browse::fmt_size(b, sep)));
    out_str(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_metaSub<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    path: JString<'l>,
    size: jlong,
    dir: jboolean,
    date: JString<'l>,
    dec: JString<'l>,
) -> jstring {
    let p = jstr(&mut env, &path);
    let dt = jstr(&mut env, &date);
    let sep = jstr(&mut env, &dec).chars().next().unwrap_or('.');
    let out = guard(|| Ok(browse::meta_sub(&p, size, dir != 0, &dt, sep)));
    out_str(&mut env, out)
}

/// Tanda 64-bit isi folder; [ids] dan [names] dipisah U+0001. Mengembalikan Long.MIN_VALUE bila ukuran larik tidak cocok.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_kidsSig<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    ids: JString<'l>,
    names: JString<'l>,
    mods: JLongArray<'l>,
    sizes: JLongArray<'l>,
) -> jlong {
    let i = jstr(&mut env, &ids);
    let nm = jstr(&mut env, &names);
    let m = read_longs(&mut env, &mods);
    let sz = read_longs(&mut env, &sizes);
    match guard(|| {
        let n = m.len();
        let ids_v: Vec<String> = if n == 0 { Vec::new() } else { i.split('\u{1}').map(|x| x.to_string()).collect() };
        let names_v: Vec<String> = if n == 0 { Vec::new() } else { nm.split('\u{1}').map(|x| x.to_string()).collect() };
        if ids_v.len() != n || names_v.len() != n || sz.len() != n {
            return Err("ukuran larik tidak sama".to_string());
        }
        Ok(browse::kids_sig(&ids_v, &names_v, &m, &sz))
    }) {
        Ok(v) => v,
        Err(e) => {
            set_last(e);
            i64::MIN
        }
    }
}

/// Cache folder TSV. op 0: [data] = JSON baris (larik larik teks) -> isi berkas TSV; op 1: [data] = isi berkas -> JSON baris,
/// null bila berkas kosong atau kuncinya tidak cocok.
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_folderTsv<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    op: jint,
    key: JString<'l>,
    data: JString<'l>,
) -> jstring {
    let k = jstr(&mut env, &key);
    let d = jstr(&mut env, &data);
    let out = guard(|| {
        if op == 0 {
            let rows: Vec<Vec<String>> = serde_json::from_str(&d).map_err(|e| e.to_string())?;
            Ok(browse::tsv_encode(&k, &rows))
        } else {
            match browse::tsv_decode(&k, &d) {
                Some(rows) => serde_json::to_string(&rows).map_err(|e| e.to_string()),
                None => Err("cache folder tidak cocok".to_string()),
            }
        }
    });
    out_str(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmList<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    data: JString<'l>,
) -> jstring {
    let data: String = env.get_string(&data).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(bookmarks::list(&data)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmHas<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    data: JString<'l>,
    url: JString<'l>,
) -> jboolean {
    let data: String = env.get_string(&data).map(|j| j.into()).unwrap_or_default();
    let url: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    guard(|| Ok(bookmarks::has(&data, &url))).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmToggle<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    data: JString<'l>,
    url: JString<'l>,
    title: JString<'l>,
) -> jstring {
    let data: String = env.get_string(&data).map(|j| j.into()).unwrap_or_default();
    let url: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let title: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(bookmarks::toggle(&data, &url, &title)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmRemove<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    data: JString<'l>,
    url: JString<'l>,
) -> jstring {
    let data: String = env.get_string(&data).map(|j| j.into()).unwrap_or_default();
    let url: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(bookmarks::remove(&data, &url)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opdsSearchUrl<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    template: JString<'l>,
    term: JString<'l>,
) -> jstring {
    let template: String = env.get_string(&template).map(|j| j.into()).unwrap_or_default();
    let term: String = env.get_string(&term).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::search_url(&template, &term)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opdsExt<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    mime: JString<'l>,
    href: JString<'l>,
) -> jstring {
    let mime: String = env.get_string(&mime).map(|j| j.into()).unwrap_or_default();
    let href: String = env.get_string(&href).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::book_ext(&mime, &href).to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opdsWebUrl<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    feed: JString<'l>,
) -> jstring {
    let feed: String = env.get_string(&feed).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::web_url(&feed)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_safeTitle<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    title: JString<'l>,
    fallback: JString<'l>,
) -> jstring {
    let title: String = env.get_string(&title).map(|j| j.into()).unwrap_or_default();
    let fallback: String = env.get_string(&fallback).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(filename::safe_title(&title, &fallback)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opdsSiteSearch<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    template: JString<'l>,
    term: JString<'l>,
    has_auth: jboolean,
) -> jstring {
    let template: String = env.get_string(&template).map(|j| j.into()).unwrap_or_default();
    let term: String = env.get_string(&term).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opds::site_search(&template, &term, has_auth != 0)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_metaValid<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    kind: jint,
    value: JString<'l>,
) -> jboolean {
    let value: String = env.get_string(&value).map(|j| j.into()).unwrap_or_default();
    guard(|| Ok(bookmeta::valid_field(kind, &value))).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_isWattpadEntry<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    entry: JString<'l>,
) -> jboolean {
    let entry: String = env.get_string(&entry).map(|j| j.into()).unwrap_or_default();
    guard(|| Ok(weburl::is_wattpad(&entry))).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_wattpadId<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    input: JString<'l>,
) -> jstring {
    let input: String = env.get_string(&input).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(weburl::wattpad_id(&input)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_gfontCss<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    css: JString<'l>,
) -> jstring {
    let css: String = env.get_string(&css).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(gfont::parse(&css)));
    out_str(&mut env, r)
}

/// Sama seperti epubTexts, dari deskriptor berkas. Deskriptornya diambil alih (ditutup di sini).
#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_epubTextsFd<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    fd: jint,
) -> jstring {
    use std::os::fd::FromRawFd;
    if fd < 0 {
        return std::ptr::null_mut();
    }
    // Kotlin memanggil detachFd(), jadi hanya sisi ini yang memegang dan menutupnya
    let file = unsafe { std::fs::File::from_raw_fd(fd) };
    let r = guard(|| searchtext::epub_texts_from(file));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opfPath<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
) -> jstring {
    let xml: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opfread::opf_path(&xml)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opfSpine<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
) -> jstring {
    let xml: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opfread::spine(&xml)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_opfTocFiles<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    xml: JString<'l>,
) -> jstring {
    let xml: String = env.get_string(&xml).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(opfread::toc_files(&xml)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_editorHtml<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    op: jint,
    html: JString<'l>,
) -> jstring {
    let html: String = match env.get_string(&html) {
        Ok(j) => j.into(),
        Err(_) => return std::ptr::null_mut(), // jangan pernah menganggap isi bab kosong
    };
    let r = guard(|| edhtml::run(op, &html).ok_or_else(|| "operasi tidak dikenal".to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_pageWindow<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    total: jint,
    per: jint,
    page: jint,
) -> jstring {
    let r = guard(|| Ok(paging::window(total, per, page)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_siteOff<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    list: JString<'l>,
    host: JString<'l>,
) -> jboolean {
    let list: String = env.get_string(&list).map(|j| j.into()).unwrap_or_default();
    let host: String = env.get_string(&host).map(|j| j.into()).unwrap_or_default();
    guard(|| Ok(webdl::site_off(&list, &host))).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_hasOwnDownloader<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
) -> jboolean {
    let url: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    guard(|| Ok(webdl::has_own_downloader(&url))).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_epubName<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    name: JString<'l>,
    mime: JString<'l>,
    forced: jboolean,
) -> jstring {
    let name: String = env.get_string(&name).map(|j| j.into()).unwrap_or_default();
    let mime: String = env.get_string(&mime).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(webdl::epub_name(&name, &mime, forced != 0)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_numberedName<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    name: JString<'l>,
    n: jlong,
) -> jstring {
    let name: String = env.get_string(&name).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(webdl::numbered_name(&name, n)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_probeUrls<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    url: JString<'l>,
) -> jstring {
    let url: String = env.get_string(&url).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(webdl::probe_urls(&url)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_isZipReply<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    code: jint,
    first: jint,
    second: jint,
) -> jboolean {
    guard(|| Ok(webdl::is_zip_reply(code, first, second))).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_sentences<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    text: JString<'l>,
) -> jstring {
    let text: String = env.get_string(&text).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(reading::sentences(&text)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_guessLang<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    text: JString<'l>,
) -> jstring {
    let text: String = env.get_string(&text).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(reading::guess_lang(&text).to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_lookupUrl<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    kind: jint,
    text: JString<'l>,
    lang: JString<'l>,
) -> jstring {
    let text: String = env.get_string(&text).map(|j| j.into()).unwrap_or_default();
    let lang: String = env.get_string(&lang).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(reading::lookup_url(kind, &text, &lang)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_comicPages<'l>(
    mut env: JNIEnv<'l>,
    _this: JObject<'l>,
    names: JString<'l>,
) -> jstring {
    let names: String = env.get_string(&names).map(|j| j.into()).unwrap_or_default();
    let r = guard(|| Ok(reading::comic_pages(&names)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dnsStart<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>) -> jni::sys::jint {
    let u = jstr(&mut env, &url);
    std::panic::catch_unwind(|| dns::start(&u)).map(|p| p as jni::sys::jint).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mediaKind<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>) -> jstring {
    let u = jstr(&mut env, &url);
    let r = guard(|| Ok::<String, String>(media::kind(&u).to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dlRun<'l>(
    mut env: JNIEnv<'l>, _this: JObject<'l>, id: jni::sys::jint, url: JString<'l>, headers: JString<'l>,
    use_dns: jboolean, hls: jboolean, dest: JString<'l>,
) -> jstring {
    let (u, h, d) = (jstr(&mut env, &url), jstr(&mut env, &headers), jstr(&mut env, &dest));
    let r = guard(|| Ok::<String, String>(match dl::run(id, &u, &h, use_dns != 0, hls != 0, &d) {
        Ok(ext) => format!("OK:{ext}"),
        Err(e) => format!("ERR:{e}"),
    }));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dlProgress<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, id: jni::sys::jint) -> jstring {
    let r = guard(|| Ok::<String, String>(dl::progress(id)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dlCancel<'l>(_env: JNIEnv<'l>, _this: JObject<'l>, id: jni::sys::jint) {
    let _ = std::panic::catch_unwind(|| dl::cancel(id));
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dlSize<'l>(
    mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>, headers: JString<'l>, use_dns: jboolean,
) -> jni::sys::jlong {
    let (u, h) = (jstr(&mut env, &url), jstr(&mut env, &headers));
    std::panic::catch_unwind(|| dl::size(&u, &h, use_dns != 0)).unwrap_or(0) as jni::sys::jlong
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mediaPick<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, list: JString<'l>) -> jstring {
    let l = jstr(&mut env, &list);
    let r = guard(|| Ok::<String, String>(media::pick(&l)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mediaProbe<'l>(
    mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>, headers: JString<'l>, use_dns: jboolean,
) -> jstring {
    let (u, h) = (jstr(&mut env, &url), jstr(&mut env, &headers));
    let r = guard(|| {
        let (s, b) = dl::probe(&u, &h, use_dns != 0);
        Ok::<String, String>(format!("{s},{b},{}", u8::from(media::is_ad(&u))))
    });
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_adblockPopup<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>, page: JString<'l>) -> jboolean {
    let (u, p) = (jstr(&mut env, &url), jstr(&mut env, &page));
    u8::from(std::panic::catch_unwind(|| adblock::is_popup(&u, &p)).unwrap_or(false))
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dnsTest<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>) -> jstring {
    let r = guard(|| Ok::<String, String>(dns::test()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_mediaRank<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, input: JString<'l>) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| media::rank(&i));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_fileClass<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, name: JString<'l>, mime: JString<'l>) -> jstring {
    let (n, m) = (jstr(&mut env, &name), jstr(&mut env, &mime));
    let r = guard(|| Ok::<String, String>(media::file_class(&n, &m).to_string()));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_shelfView<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, input: JString<'l>) -> jstring {
    let i = jstr(&mut env, &input);
    let r = guard(|| shelfview::view(&i));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_sourceSpans<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, text: JString<'l>) -> jstring {
    let t = jstr(&mut env, &text);
    let r = guard(|| Ok::<String, String>(source::spans(&t)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_dlText<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>, headers: JString<'l>, use_dns: jboolean) -> jstring {
    let (u, h) = (jstr(&mut env, &url), jstr(&mut env, &headers));
    let r = guard(|| Ok::<String, String>(dl::text(&u, &h, use_dns != 0)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_updateCheck<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, repo: JString<'l>, current: jlong) -> jstring {
    let r = jstr(&mut env, &repo);
    let out = guard(|| update::check(&r, current));
    out_str(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_updateDownload<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, url: JString<'l>, repo: JString<'l>, dest: JString<'l>) -> jstring {
    let (u, r, d) = (jstr(&mut env, &url), jstr(&mut env, &repo), jstr(&mut env, &dest));
    let out = guard(|| update::download(&u, &r, &d));
    out_str(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_zoomStep<'l>(_env: JNIEnv<'l>, _this: JObject<'l>, size: jfloat, base: jfloat, dir: jint) -> jfloat {
    zoom::step(size, base, dir)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_zoomPinch<'l>(_env: JNIEnv<'l>, _this: JObject<'l>, size: jfloat, factor: jfloat) -> jfloat {
    zoom::pinch(size, factor)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_zoomPercent<'l>(_env: JNIEnv<'l>, _this: JObject<'l>, size: jfloat, base: jfloat) -> jint {
    zoom::percent(size, base)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmImport<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, data: JString<'l>, html: JString<'l>) -> jstring {
    let (d, h) = (jstr(&mut env, &data), jstr(&mut env, &html));
    let r = guard(|| Ok::<String, String>(bookmarks::import_html(&d, &h)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmTree<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, data: JString<'l>) -> jstring {
    let d = jstr(&mut env, &data);
    let r = guard(|| Ok::<String, String>(bookmarks::tree(&d)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmDates<'l>(
    mut env: JNIEnv<'l>, _this: JObject<'l>, old: JString<'l>, new: JString<'l>, map: JString<'l>, now: JString<'l>,
) -> jstring {
    let (o, n) = (jstr(&mut env, &old), jstr(&mut env, &new));
    let (m, t) = (jstr(&mut env, &map), jstr(&mut env, &now));
    let r = guard(|| Ok::<String, String>(bookmarks::dates(&o, &n, &m, &t)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmTreeDated<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, data: JString<'l>, map: JString<'l>) -> jstring {
    let (d, m) = (jstr(&mut env, &data), jstr(&mut env, &map));
    let r = guard(|| Ok::<String, String>(bookmarks::tree_dated(&d, &m)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmPut<'l>(
    mut env: JNIEnv<'l>, _this: JObject<'l>, data: JString<'l>, old: JString<'l>, name: JString<'l>, url: JString<'l>, folder: JString<'l>,
) -> jstring {
    let (d, o) = (jstr(&mut env, &data), jstr(&mut env, &old));
    let (n, u, f) = (jstr(&mut env, &name), jstr(&mut env, &url), jstr(&mut env, &folder));
    let r = guard(|| Ok::<String, String>(bookmarks::put(&d, &o, &n, &u, &f)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmFolder<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, data: JString<'l>, old: JString<'l>, new: JString<'l>) -> jstring {
    let (d, o, n) = (jstr(&mut env, &data), jstr(&mut env, &old), jstr(&mut env, &new));
    let r = guard(|| Ok::<String, String>(bookmarks::folder(&d, &o, &n)));
    out_str(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_example_fileviewer_EpubCore_bmExport<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, data: JString<'l>) -> jstring {
    let d = jstr(&mut env, &data);
    let r = guard(|| Ok::<String, String>(bookmarks::export_html(&d)));
    out_str(&mut env, r)
}
