//! Penyuntingan daftar isi (nav.xhtml / toc.ncx) saat struktur bab berubah: tambah entri setelah bab tertentu,
//! ganti nama entri, dan hapus entri bab. Port dari MainActivity.kt (addTocEntryAfter, renameToc, removeChapter).
//!
//! Masukan JSON: {"op":"add_after"|"rename"|"remove","opf":"<jalur OPF>","chapters":["<jalur bab>",...], ...}
//!   add_after : "cur" (indeks bab acuan), "new_file" (jalur bab baru), "title_esc" (judul, sudah di-escape HTML)
//!   rename    : "target" (indeks bab), "old" (judul lama), "new_esc" (judul baru, sudah di-escape HTML)
//!   remove    : "target" (indeks bab)
//!   opf_insert: "cur" (indeks bab acuan), "new_file" (jalur bab baru): item manifest + itemref spine tepat setelah acuan
//!   opf_remove: "target" (indeks bab): buang item manifest + itemref bab itu dari OPF
//!   list      : (tanpa tambahan) daftar entri tingkat-atas untuk dialog susun ulang
//!   reorder   : "seq" (urutan baca baru, indeks bab lama), "key_order" (urutan entri daftar isi, indeks bab)
//!   plan      : "orig" (indeks bab tiap entri sebelum diurutkan), "key_order" (urutan entri yang baru): hitung "seq" untuk reorder
//! Keluaran JSON ({"hit":N}, {"items":[..],"synthetic":bool,"problem":0|1|2} untuk list, {"ok":bool,"seq":[..]} untuk plan).
//! Error hanya dikembalikan sebelum ada berkas yang ditulis.

use crate::toc::{attr_of, decode_entities, plain_text, uri_encode};
use crate::util::percent_decode;
use regex::Regex;
use serde::Deserialize;
use std::fs;
use std::path::{Component, Path, PathBuf};

#[derive(Deserialize)]
struct Req {
    op: String,
    opf: String,
    chapters: Vec<String>,
    #[serde(default = "neg")]
    cur: i64,
    #[serde(default)]
    new_file: String,
    #[serde(default)]
    title_esc: String,
    #[serde(default = "neg")]
    target: i64,
    #[serde(default)]
    old: String,
    #[serde(default)]
    new_esc: String,
    #[serde(default)]
    seq: Vec<i64>,
    #[serde(default)]
    key_order: Vec<i64>,
    #[serde(default)]
    orig: Vec<i64>,
}

fn neg() -> i64 {
    -1
}

// ---------------------------------------------------------------- jalur

fn lexical(p: &Path) -> PathBuf {
    let mut o = PathBuf::new();
    for c in p.components() {
        match c {
            Component::ParentDir => {
                o.pop();
            }
            Component::CurDir => {}
            x => o.push(x.as_os_str()),
        }
    }
    o
}

fn canon(p: &Path) -> PathBuf {
    fs::canonicalize(p).unwrap_or_else(|_| lexical(p))
}

/// Jalur `to` dilihat dari folder `from` (keduanya mutlak), pemisah '/'.
fn rel(from: &Path, to: &Path) -> String {
    let a: Vec<Component> = from.components().collect();
    let b: Vec<Component> = to.components().collect();
    let mut i = 0;
    while i < a.len() && i < b.len() && a[i] == b[i] {
        i += 1;
    }
    let mut parts: Vec<String> = Vec::new();
    for _ in i..a.len() {
        parts.push("..".to_string());
    }
    for c in &b[i..] {
        parts.push(c.as_os_str().to_string_lossy().to_string());
    }
    parts.join("/")
}

/// Indeks bab yang dituju `href` (relatif terhadap berkas `base`), atau None.
fn idx_of(chapters: &[PathBuf], base: &Path, href: &str) -> Option<usize> {
    let h = percent_decode(href.split('#').next().unwrap_or(""));
    let p = base.parent().unwrap_or_else(|| Path::new("")).join(h);
    let c = canon(&p);
    chapters.iter().position(|x| *x == c)
}

/// Berkas nav (EPUB 3) dan NCX (EPUB 2) dari manifest OPF; hanya bila berkasnya ada.
fn locate(opf: &Path) -> Result<(Option<PathBuf>, Option<PathBuf>), String> {
    let xml = fs::read_to_string(opf).map_err(|_| "OPF tidak terbaca".to_string())?;
    let dir = opf.parent().unwrap_or_else(|| Path::new("")).to_path_buf();
    let item = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
    let mut nav_tag: Option<String> = None;
    let mut ncx_tag: Option<String> = None;
    for m in item.find_iter(&xml) {
        let tag = m.as_str();
        if nav_tag.is_none() && attr_of(tag, "properties").unwrap_or_default().contains("nav") {
            nav_tag = Some(tag.to_string());
        }
        if ncx_tag.is_none() && attr_of(tag, "media-type").unwrap_or_default().contains("ncx") {
            ncx_tag = Some(tag.to_string());
        }
    }
    let f = |t: Option<String>| -> Option<PathBuf> {
        t.and_then(|t| attr_of(&t, "href"))
            .map(|h| dir.join(percent_decode(&h)))
            .filter(|p| p.exists())
    };
    Ok((f(nav_tag), f(ncx_tag)))
}

fn block_end(t: &str, tag: &str, from: usize) -> Option<usize> {
    let re = Regex::new(&format!(r"(?i)<(/?){}\b[^>]*>", tag)).ok()?;
    let mut depth = 1;
    let mut pos = from;
    loop {
        let c = re.captures_at(t, pos)?;
        let m = c.get(0)?;
        if c.get(1).map_or(false, |g| g.as_str() == "/") {
            depth -= 1;
            if depth == 0 {
                return Some(m.end());
            }
        } else if !m.as_str().ends_with("/>") {
            depth += 1;
        }
        pos = m.end();
    }
}

fn read(p: &Path) -> Result<String, String> {
    fs::read_to_string(p).map_err(|e| format!("gagal membaca {}: {}", p.display(), e))
}

// ---------------------------------------------------------------- tambah

fn add_after(r: &Req) -> Result<usize, String> {
    if r.cur < 0 {
        return Err("indeks bab acuan tidak valid".into());
    }
    let cur = r.cur as usize;
    let (nav, ncx) = locate(Path::new(&r.opf))?;
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let nf = canon(Path::new(&r.new_file));
    let mut pending: Vec<(PathBuf, String)> = Vec::new();

    if let Some(n) = &nav {
        let t = read(n)?;
        let href = uri_encode(&rel(&canon(n.parent().unwrap_or_else(|| Path::new(""))), &nf), true);
        let re_a = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>.*?</a>"#).unwrap();
        let blk = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#)
            .unwrap()
            .find(&t)
            .or_else(|| Regex::new(r"(?is)<nav\b.*?</nav>").unwrap().find(&t));
        let am = blk.and_then(|b| {
            re_a.captures_iter(b.as_str())
                .find(|c| idx_of(&chapters, n, &c[1]) == Some(cur))
                .map(|c| b.start() + c.get(0).unwrap().end())
        });
        if let Some(am) = am {
            if let Some(at) = block_end(&t, "li", am) {
                let new = format!("{}\n<li><a href=\"{}\">{}</a></li>{}", &t[..at], href, r.title_esc, &t[at..]);
                pending.push((n.clone(), new));
            }
        }
    }

    if let Some(n) = &ncx {
        let t = read(n)?;
        let href = uri_encode(&rel(&canon(n.parent().unwrap_or_else(|| Path::new(""))), &nf), true);
        let re_c = Regex::new(r#"(?is)<content[^>]*src\s*=\s*["']([^"']+)["'][^>]*>"#).unwrap();
        let cm = re_c.captures_iter(&t).find(|c| idx_of(&chapters, n, &c[1]) == Some(cur));
        if let Some(cm) = cm {
            let end = cm.get(0).unwrap().end();
            if let Some(at) = block_end(&t, "navPoint", end) {
                let nanos = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_nanos())
                    .unwrap_or(0);
                let joined = format!(
                    "{}\n<navPoint id=\"np_{}\" playOrder=\"0\"><navLabel><text>{}</text></navLabel><content src=\"{}\"/></navPoint>{}",
                    &t[..at], nanos, r.title_esc, href, &t[at..]
                );
                let mut c = 0;
                let renum = Regex::new(r#"(?i)playOrder\s*=\s*["']\d+["']"#)
                    .unwrap()
                    .replace_all(&joined, |_: &regex::Captures| {
                        c += 1;
                        format!("playOrder=\"{}\"", c)
                    })
                    .into_owned();
                pending.push((n.clone(), renum));
            }
        }
    }

    let mut hit = 0;
    for (p, s) in pending {
        if fs::write(&p, s).is_ok() {
            hit += 1;
        }
    }
    Ok(hit)
}

// ---------------------------------------------------------------- ganti nama

fn rename(r: &Req) -> Result<usize, String> {
    if r.target < 0 {
        return Err("indeks bab tidak valid".into());
    }
    let target = r.target as usize;
    let (nav, ncx) = locate(Path::new(&r.opf))?;
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let old = plain_text(&r.old);
    let mut hit = 0usize;
    let mut pending: Vec<(PathBuf, String)> = Vec::new();

    if let Some(n) = &nav {
        let t = read(n)?;
        let re = Regex::new(r#"(?is)(<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>)(.*?)(</a>)"#).unwrap();
        let nt = re
            .replace_all(&t, |c: &regex::Captures| {
                if idx_of(&chapters, n, &c[2]) == Some(target) && plain_text(&c[3]) == old {
                    hit += 1;
                    format!("{}{}{}", &c[1], r.new_esc, &c[4])
                } else {
                    c[0].to_string()
                }
            })
            .into_owned();
        if nt != t {
            pending.push((n.clone(), nt));
        }
    }

    if let Some(n) = &ncx {
        let t = read(n)?;
        let re = Regex::new(r#"(?is)<navPoint\b.*?<text>(.*?)</text>.*?<content[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap();
        let nt = re
            .replace_all(&t, |c: &regex::Captures| {
                let m0 = c.get(0).unwrap();
                let g = c.get(1).unwrap();
                let w = m0.as_str();
                if idx_of(&chapters, n, &c[2]) == Some(target) && plain_text(&c[1]) == old {
                    hit += 1;
                    format!("{}{}{}", &w[..g.start() - m0.start()], r.new_esc, &w[g.end() - m0.start()..])
                } else {
                    w.to_string()
                }
            })
            .into_owned();
        if nt != t {
            pending.push((n.clone(), nt));
        }
    }

    for (p, s) in pending {
        let _ = fs::write(&p, s);
    }
    Ok(hit)
}

// ---------------------------------------------------------------- hapus

/// Buang `<li><a href>..</a></li>` (tanpa anak) yang href-nya dipilih `remove`. Meniru regex bertemper di Kotlin.
fn remove_li(t: &str, mut remove: impl FnMut(&str) -> bool) -> String {
    let open = Regex::new(r#"(?is)<li\b[^>]*>\s*<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>"#).unwrap();
    let close_a = Regex::new(r"(?i)</a>").unwrap();
    let tail = Regex::new(r"(?is)\A\s*</li>").unwrap();
    let mut out = String::with_capacity(t.len());
    let (mut pos, mut last) = (0usize, 0usize);
    while let Some(c) = open.captures_at(t, pos) {
        let m = c.get(0).unwrap();
        let href = c[1].to_string();
        if let Some(ca) = close_a.find_at(t, m.end()) {
            if let Some(tl) = tail.find(&t[ca.end()..]) {
                let end = ca.end() + tl.end();
                if remove(&href) {
                    out.push_str(&t[last..m.start()]);
                    last = end;
                }
                pos = end;
                continue;
            }
        }
        pos = m.start() + 1;
    }
    out.push_str(&t[last..]);
    out
}

/// Buang `<navPoint>` yang tidak punya navPoint anak dan `content src`-nya dipilih `remove`.
fn remove_leaf_navpoints(t: &str, mut remove: impl FnMut(&str) -> bool) -> String {
    let open = Regex::new(r"(?i)<navPoint\b").unwrap();
    let close = Regex::new(r"(?i)</navPoint>").unwrap();
    let re_src = Regex::new(r#"(?is)<content[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap();
    let mut out = String::with_capacity(t.len());
    let (mut pos, mut last) = (0usize, 0usize);
    while let Some(o) = open.find_at(t, pos) {
        let c = match close.find_at(t, o.end()) {
            Some(c) => c,
            None => break,
        };
        if open.find_at(t, o.end()).map_or(false, |n| n.start() < c.start()) {
            pos = o.start() + 1;
            continue;
        }
        let seg = &t[o.start()..c.end()];
        if let Some(ct) = re_src.captures(seg) {
            if remove(&ct[1]) {
                out.push_str(&t[last..o.start()]);
                last = c.end();
            }
        }
        pos = c.end();
    }
    out.push_str(&t[last..]);
    out
}

fn remove(r: &Req) -> Result<usize, String> {
    if r.target < 0 {
        return Err("indeks bab tidak valid".into());
    }
    let target = r.target as usize;
    let (nav, ncx) = locate(Path::new(&r.opf))?;
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let mut hit = 0usize;
    let mut pending: Vec<(PathBuf, String)> = Vec::new();

    if let Some(n) = &nav {
        let t = read(n)?;
        let t1 = remove_li(&t, |h| {
            let yes = idx_of(&chapters, n, h) == Some(target);
            if yes {
                hit += 1;
            }
            yes
        });
        let re_a = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>"#).unwrap();
        let t2 = re_a
            .replace_all(&t1, |c: &regex::Captures| {
                if idx_of(&chapters, n, &c[1]) == Some(target) {
                    hit += 1;
                    format!("<span>{}</span>", &c[2])
                } else {
                    c[0].to_string()
                }
            })
            .into_owned();
        pending.push((n.clone(), t2));
    }

    if let Some(n) = &ncx {
        let t = read(n)?;
        let t1 = remove_leaf_navpoints(&t, |h| {
            let yes = idx_of(&chapters, n, h) == Some(target);
            if yes {
                hit += 1;
            }
            yes
        });
        if t1 != t {
            pending.push((n.clone(), t1));
        }
    }

    for (p, s) in pending {
        let _ = fs::write(&p, s);
    }
    Ok(hit)
}

// ---------------------------------------------------------------- susun ulang

struct Part {
    file: PathBuf,
    is_nav: bool,
    text: String,
    blocks: Vec<(usize, usize)>, // [awal, akhir) dalam `text`
}

/// Blok tingkat-atas untuk tag `tag` (li / navPoint / ol) di dalam `s`, sebagai [awal, akhir).
fn top_blocks(s: &str, tag: &str) -> Vec<(usize, usize)> {
    let re = Regex::new(&format!(r"(?i)<(/?){}\b[^>]*>", tag)).unwrap();
    let mut out = Vec::new();
    let mut depth = 0i32;
    let mut start: Option<usize> = None;
    for c in re.captures_iter(s) {
        let m = c.get(0).unwrap();
        let closing = c.get(1).map_or(false, |g| g.as_str() == "/");
        if !closing {
            if m.as_str().ends_with("/>") {
                if depth == 0 {
                    out.push((m.start(), m.end()));
                }
                continue;
            }
            if depth == 0 {
                start = Some(m.start());
            }
            depth += 1;
        } else if depth > 0 {
            depth -= 1;
            if depth == 0 {
                if let Some(st) = start.take() {
                    out.push((st, m.end()));
                }
            }
        }
    }
    out
}

fn part_of(f: &Path, is_nav: bool) -> Option<Part> {
    let t = fs::read_to_string(f).ok()?;
    if is_nav {
        let (ns, ne) = {
            let m = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#)
                .unwrap()
                .find(&t)
                .or_else(|| Regex::new(r"(?is)<nav\b.*?</nav>").unwrap().find(&t))?;
            (m.start(), m.end())
        };
        let nb = &t[ns..ne];
        let ol = *top_blocks(nb, "ol").first()?;
        let ol_text = &nb[ol.0..ol.1];
        let open_end = ol_text.find('>')? + 1;
        let close_start = ol_text.rfind("</")?;
        if close_start < open_end {
            return None;
        }
        let base = ns + ol.0 + open_end;
        let inner = &ol_text[open_end..close_start];
        let blocks = top_blocks(inner, "li").into_iter().map(|(a, b)| (base + a, base + b)).collect();
        return Some(Part { file: f.to_path_buf(), is_nav: true, text: t, blocks });
    }
    let (base, blocks) = {
        let c = Regex::new(r"(?is)<navMap\b[^>]*>(.*?)</navMap>").unwrap().captures(&t)?;
        let g = c.get(1)?;
        let base = g.start();
        let blocks: Vec<(usize, usize)> = top_blocks(g.as_str(), "navPoint").into_iter().map(|(a, b)| (base + a, base + b)).collect();
        (base, blocks)
    };
    let _ = base;
    Some(Part { file: f.to_path_buf(), is_nav: false, text: t, blocks })
}

fn block_key(p: &Part, b: (usize, usize), chapters: &[PathBuf]) -> i64 {
    let s = &p.text[b.0..b.1];
    let re = if p.is_nav {
        Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["']"#).unwrap()
    } else {
        Regex::new(r#"(?is)<content[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap()
    };
    match re.captures(s) {
        Some(c) => idx_of(chapters, &p.file, &c[1]).map_or(-1, |i| i as i64),
        None => -1,
    }
}

fn clean_text(s: &str) -> String {
    let no = Regex::new(r"<[^>]+>").unwrap().replace_all(s, "").into_owned();
    decode_entities(&no).replace('\u{A0}', " ").split_whitespace().collect::<Vec<_>>().join(" ")
}

fn block_label(p: &Part, b: (usize, usize)) -> String {
    let s = &p.text[b.0..b.1];
    let raw = if p.is_nav {
        Regex::new(r"(?is)<a\b[^>]*>(.*?)</a>")
            .unwrap()
            .captures(s)
            .or_else(|| Regex::new(r"(?is)<span\b[^>]*>(.*?)</span>").unwrap().captures(s))
            .map(|c| c[1].to_string())
    } else {
        Regex::new(r"(?is)<text\b[^>]*>(.*?)</text>").unwrap().captures(s).map(|c| c[1].to_string())
    };
    let t = clean_text(&raw.unwrap_or_default());
    if t.is_empty() { "(tanpa judul)".to_string() } else { t }
}

fn block_kids(p: &Part, b: (usize, usize)) -> usize {
    let s = &p.text[b.0..b.1];
    let n = if p.is_nav {
        Regex::new(r"(?is)<a\b[^>]*href").unwrap().find_iter(s).count()
    } else {
        Regex::new(r"(?i)<navPoint\b").unwrap().find_iter(s).count()
    };
    n.saturating_sub(1)
}

fn parts_of(opf: &Path) -> Result<Vec<Part>, String> {
    let (nav, ncx) = locate(opf)?;
    let mut v = Vec::new();
    if let Some(p) = nav.and_then(|n| part_of(&n, true)) {
        v.push(p);
    }
    if let Some(p) = ncx.and_then(|n| part_of(&n, false)) {
        v.push(p);
    }
    Ok(v)
}

/// Entri tingkat-atas dari daftar isi pertama yang berisi (nav, lalu ncx). synthetic=true bila tidak ada entri sama sekali.
fn list(r: &Req) -> Result<serde_json::Value, String> {
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let parts = parts_of(Path::new(&r.opf))?;
    match parts.iter().find(|p| !p.blocks.is_empty()) {
        None => Ok(serde_json::json!({ "items": [], "synthetic": true, "problem": 0 })),
        Some(p) => {
            let keys: Vec<i64> = p.blocks.iter().map(|&b| block_key(p, b, &chapters)).collect();
            let items: Vec<serde_json::Value> = p
                .blocks
                .iter()
                .zip(keys.iter())
                .map(|(&b, &k)| serde_json::json!({ "label": block_label(p, b), "ch": k, "kids": block_kids(p, b) }))
                .collect();
            Ok(serde_json::json!({ "items": items, "synthetic": false, "problem": toc_problem(&keys) }))
        }
    }
}

/// 0 = entri daftar isi bisa disusun ulang; 1 = ada entri yang tidak menunjuk ke bab mana pun; 2 = beberapa entri menunjuk bab yang sama.
fn toc_problem(keys: &[i64]) -> i64 {
    if keys.iter().any(|&k| k < 0) {
        return 1;
    }
    let mut sorted: Vec<i64> = keys.to_vec();
    sorted.sort();
    sorted.dedup();
    if sorted.len() != keys.len() {
        2
    } else {
        0
    }
}

/// Urutan baca baru (indeks bab lama) dari urutan entri daftar isi yang baru: tiap entri membawa bab-babnya sampai entri berikutnya;
/// bab sebelum entri pertama tetap di depan. None bila hasilnya bukan susunan lengkap tanpa duplikat dari `total` bab.
fn reorder_seq(orig: &[i64], neu: &[i64], total: usize) -> Option<Vec<usize>> {
    if orig.is_empty() {
        return None;
    }
    let mut starts: Vec<i64> = orig.to_vec();
    starts.sort();
    let mut seq: Vec<i64> = Vec::new();
    let mut i = 0i64;
    while i < starts[0] {
        seq.push(i);
        i += 1;
    }
    for &t in neu {
        let nx = starts.iter().copied().find(|&x| x > t).unwrap_or(total as i64);
        let mut j = t;
        while j < nx {
            seq.push(j);
            j += 1;
        }
    }
    if seq.len() != total {
        return None;
    }
    let mut seen = vec![false; total];
    for &v in &seq {
        if v < 0 || v as usize >= total || seen[v as usize] {
            return None;
        }
        seen[v as usize] = true;
    }
    Some(seq.into_iter().map(|v| v as usize).collect())
}

fn plan(r: &Req) -> serde_json::Value {
    match reorder_seq(&r.orig, &r.key_order, r.chapters.len()) {
        Some(seq) => serde_json::json!({ "ok": true, "seq": seq }),
        None => serde_json::json!({ "ok": false, "seq": [] }),
    }
}

/// Teks baru untuk satu berkas daftar isi setelah blok tingkat-atas diurutkan menurut `key_order`; None bila tidak berubah.
fn reordered_toc(p: &Part, key_order: &[i64], chapters: &[PathBuf]) -> Option<String> {
    if p.blocks.len() < 2 {
        return None;
    }
    let keys: Vec<i64> = p.blocks.iter().map(|&b| block_key(p, b, chapters)).collect();
    let mut perm: Vec<usize> = (0..keys.len()).collect();
    perm.sort_by_key(|&i| key_order.iter().position(|&k| k == keys[i]).unwrap_or(usize::MAX));
    let mut out = String::with_capacity(p.text.len());
    let mut pos = 0usize;
    for (n, &(s, e)) in p.blocks.iter().enumerate() {
        out.push_str(&p.text[pos..s]);
        let (ps, pe) = p.blocks[perm[n]];
        out.push_str(&p.text[ps..pe]);
        pos = e;
    }
    out.push_str(&p.text[pos..]);
    if !p.is_nav {
        let mut n = 0;
        out = Regex::new(r#"(?i)playOrder\s*=\s*["']\d+["']"#)
            .unwrap()
            .replace_all(&out, |_: &regex::Captures| {
                n += 1;
                format!("playOrder=\"{}\"", n)
            })
            .into_owned();
    }
    if out == p.text { None } else { Some(out) }
}

/// Susun ulang: urutan baca (spine OPF) + daftar isi (nav dan ncx). Semua dihitung dulu, baru ditulis.
fn reorder(r: &Req) -> Result<usize, String> {
    let opf = Path::new(&r.opf);
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let xml = read(opf)?;
    let opf_dir = opf.parent().unwrap_or_else(|| Path::new("")).to_path_buf();

    let item = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
    let mut manifest: std::collections::HashMap<String, String> = std::collections::HashMap::new();
    for m in item.find_iter(&xml) {
        let tag = m.as_str();
        manifest.insert(attr_of(tag, "id").unwrap_or_default(), attr_of(tag, "href").unwrap_or_default());
    }
    let file_of = |tag: &str| -> Option<PathBuf> {
        let idref = attr_of(tag, "idref")?;
        let href = manifest.get(&idref)?;
        let p = opf_dir.join(percent_decode(href.split('#').next().unwrap_or("")));
        if p.exists() { Some(p) } else { None }
    };
    let ref_re = Regex::new(r"(?is)<itemref\b[^>]*?/>|<itemref\b[^>]*>\s*</itemref>").unwrap();
    let live: Vec<String> = ref_re
        .find_iter(&xml)
        .map(|m| m.as_str().to_string())
        .filter(|t| file_of(t).is_some())
        .collect();
    let live_files: Vec<PathBuf> = live.iter().map(|t| canon(&file_of(t).unwrap())).collect();
    if live_files != chapters {
        return Err("Urutan baca di OPF tidak cocok dengan daftar bab".into());
    }
    if r.seq.len() != live.len() || r.seq.iter().any(|&i| i < 0 || i as usize >= live.len()) {
        return Err("urutan tidak valid".into());
    }
    let mut k = 0usize;
    let xml2 = ref_re
        .replace_all(&xml, |c: &regex::Captures| {
            let tag = c[0].to_string();
            if file_of(&tag).is_some() {
                let t = live[r.seq[k] as usize].clone();
                k += 1;
                t
            } else {
                tag
            }
        })
        .into_owned();

    let mut pending: Vec<(PathBuf, String)> = Vec::new();
    for p in parts_of(opf)? {
        if let Some(t) = reordered_toc(&p, &r.key_order, &chapters) {
            pending.push((p.file.clone(), t));
        }
    }
    let mut hit = 0usize;
    if fs::write(opf, xml2).is_ok() {
        hit += 1;
    }
    for (p, s) in pending {
        if fs::write(&p, s).is_ok() {
            hit += 1;
        }
    }
    Ok(hit)
}

// ---------------------------------------------------------------- manifest + spine OPF

/// Daftarkan bab baru di OPF: item manifest (id bab_baru_N) dan itemref spine tepat setelah bab acuan.
fn opf_insert(r: &Req) -> Result<usize, String> {
    if r.cur < 0 {
        return Err("indeks bab acuan tidak valid".into());
    }
    let opf = Path::new(&r.opf);
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let cf = chapters.get(r.cur as usize).ok_or("bab acuan tidak ada")?.clone();
    let xml = read(opf)?;
    let opf_dir = opf.parent().unwrap_or_else(|| Path::new("")).to_path_buf();

    let item = Regex::new(r"<item\b[^>]*>").unwrap();
    let mut cur_id: Option<String> = None;
    for m in item.find_iter(&xml) {
        let tag = m.as_str();
        let h = match attr_of(tag, "href") {
            Some(h) => h,
            None => continue,
        };
        let p = canon(&opf_dir.join(percent_decode(h.split('#').next().unwrap_or(""))));
        if p == cf {
            cur_id = attr_of(tag, "id");
            break;
        }
    }
    let cur_id = cur_id.ok_or("item bab acuan tidak ada di manifest")?;

    let id_re = Regex::new(r#"\bid\s*=\s*["']([^"']+)["']"#).unwrap();
    let ids: std::collections::HashSet<String> = id_re.captures_iter(&xml).map(|c| c[1].to_string()).collect();
    let mut k = 1;
    while ids.contains(&format!("bab_baru_{}", k)) {
        k += 1;
    }
    let nid = format!("bab_baru_{}", k);

    let nf = canon(Path::new(&r.new_file));
    let href = uri_encode(&rel(&canon(&opf_dir), &nf), true);
    let mc_start = Regex::new(r"(?i)</(?:\w+:)?manifest\s*>")
        .unwrap()
        .find(&xml)
        .map(|m| m.start())
        .ok_or("manifest tidak ada")?;
    let mut x = format!(
        "{}<item id=\"{}\" href=\"{}\" media-type=\"application/xhtml+xml\"/>\n{}",
        &xml[..mc_start], nid, href, &xml[mc_start..]
    );
    let ref_re = Regex::new(r"(?is)<itemref\b[^>]*?/>|<itemref\b[^>]*>\s*</itemref>").unwrap();
    let at = ref_re
        .find_iter(&x)
        .find(|m| attr_of(m.as_str(), "idref").as_deref() == Some(cur_id.as_str()))
        .map(|m| m.end())
        .ok_or("itemref bab acuan tidak ada di spine")?;
    x = format!("{}\n<itemref idref=\"{}\"/>{}", &x[..at], nid, &x[at..]);
    fs::write(opf, x).map_err(|e| format!("gagal menulis OPF: {}", e))?;
    Ok(1)
}

/// Buang semua item manifest yang menunjuk bab `target` beserta itemref spine-nya.
fn opf_remove(r: &Req) -> Result<usize, String> {
    if r.target < 0 {
        return Err("indeks bab tidak valid".into());
    }
    let opf = Path::new(&r.opf);
    let chapters: Vec<PathBuf> = r.chapters.iter().map(|c| canon(Path::new(c))).collect();
    let file = chapters.get(r.target as usize).ok_or("bab tidak ada")?.clone();
    let xml = read(opf)?;
    let opf_dir = opf.parent().unwrap_or_else(|| Path::new("")).to_path_buf();

    let item = Regex::new(r"<item\b[^>]*>(?:\s*</item>)?").unwrap();
    let mut gid: Option<String> = None;
    let mut x = item
        .replace_all(&xml, |c: &regex::Captures| {
            let tag = c[0].to_string();
            if let Some(h) = attr_of(&tag, "href") {
                let p = canon(&opf_dir.join(percent_decode(h.split('#').next().unwrap_or(""))));
                if p == file {
                    gid = attr_of(&tag, "id");
                    return String::new();
                }
            }
            tag
        })
        .into_owned();
    if let Some(id) = gid {
        let re = Regex::new(&format!(
            r#"<itemref\b[^>]*idref\s*=\s*["']{}["'][^>]*>(?:\s*</itemref>)?"#,
            regex::escape(&id)
        ))
        .map_err(|e| e.to_string())?;
        x = re.replace_all(&x, "").into_owned();
    }
    fs::write(opf, x).map_err(|e| format!("gagal menulis OPF: {}", e))?;
    Ok(1)
}

// ---------------------------------------------------------------- pintu masuk

pub fn run_json(input: &str) -> Result<String, String> {
    let r: Req = serde_json::from_str(input).map_err(|e| format!("masukan tidak valid: {}", e))?;
    let v = match r.op.as_str() {
        "add_after" => serde_json::json!({ "hit": add_after(&r)? }),
        "rename" => serde_json::json!({ "hit": rename(&r)? }),
        "remove" => serde_json::json!({ "hit": remove(&r)? }),
        "list" => list(&r)?,
        "reorder" => serde_json::json!({ "hit": reorder(&r)? }),
        "plan" => plan(&r),
        "opf_insert" => serde_json::json!({ "hit": opf_insert(&r)? }),
        "opf_remove" => serde_json::json!({ "hit": opf_remove(&r)? }),
        x => return Err(format!("op tidak dikenal: {}", x)),
    };
    Ok(v.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn setup(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("tocedit_{}_{}", tag, std::process::id()));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(d.join("OEBPS")).unwrap();
        fs::write(d.join("OEBPS/c1.xhtml"), "<p>1</p>").unwrap();
        fs::write(d.join("OEBPS/c2.xhtml"), "<p>2</p>").unwrap();
        fs::write(
            d.join("OEBPS/content.opf"),
            r#"<package><manifest><item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest></package>"#,
        )
        .unwrap();
        fs::write(
            d.join("OEBPS/nav.xhtml"),
            r#"<nav epub:type="toc" type="toc"><ol><li><a href="c1.xhtml">Satu</a></li><li><a href="c2.xhtml">Dua</a></li></ol></nav>"#,
        )
        .unwrap();
        fs::write(
            d.join("OEBPS/toc.ncx"),
            r#"<navMap><navPoint id="a" playOrder="1"><navLabel><text>Satu</text></navLabel><content src="c1.xhtml"/></navPoint><navPoint id="b" playOrder="2"><navLabel><text>Dua</text></navLabel><content src="c2.xhtml"/></navPoint></navMap>"#,
        )
        .unwrap();
        d
    }

    fn req(d: &Path, extra: &str) -> String {
        format!(
            r#"{{"opf":"{}","chapters":["{}","{}"],{}}}"#,
            d.join("OEBPS/content.opf").display(),
            d.join("OEBPS/c1.xhtml").display(),
            d.join("OEBPS/c2.xhtml").display(),
            extra
        )
    }

    #[test]
    fn add_rename_remove() {
        let d = setup("all");
        fs::write(d.join("OEBPS/c1_2.xhtml"), "<p>x</p>").unwrap();
        let r = run_json(&req(&d, &format!(r#""op":"add_after","cur":0,"new_file":"{}","title_esc":"Baru""#, d.join("OEBPS/c1_2.xhtml").display()))).unwrap();
        assert_eq!(r, "{\"hit\":2}");
        let nav = fs::read_to_string(d.join("OEBPS/nav.xhtml")).unwrap();
        assert!(nav.contains("<li><a href=\"c1_2.xhtml\">Baru</a></li>"), "{}", nav);
        let ncx = fs::read_to_string(d.join("OEBPS/toc.ncx")).unwrap();
        assert!(ncx.contains("playOrder=\"2\"") && ncx.contains("playOrder=\"3\""), "{}", ncx);

        let r = run_json(&req(&d, r#""op":"rename","target":1,"old":"Dua","new_esc":"Kedua""#)).unwrap();
        assert_eq!(r, "{\"hit\":2}");
        assert!(fs::read_to_string(d.join("OEBPS/nav.xhtml")).unwrap().contains(">Kedua</a>"));

        let r = run_json(&req(&d, r#""op":"remove","target":1"#)).unwrap();
        assert_eq!(r, "{\"hit\":2}");
        assert!(!fs::read_to_string(d.join("OEBPS/nav.xhtml")).unwrap().contains("c2.xhtml"));
        assert!(!fs::read_to_string(d.join("OEBPS/toc.ncx")).unwrap().contains("c2.xhtml"));
        let _ = fs::remove_dir_all(&d);
    }

    #[test]
    fn plan_sequence() {
        // 5 bab; entri di bab 0, 2, 4. Entri dibalik: [4, 2, 0]
        assert_eq!(reorder_seq(&[0, 2, 4], &[4, 2, 0], 5).unwrap(), vec![4, 2, 3, 0, 1]);
        // bab 0 sebelum entri pertama (di bab 1) tetap di depan
        assert_eq!(reorder_seq(&[1, 3], &[3, 1], 4).unwrap(), vec![0, 3, 1, 2]);
        // susunan tidak lengkap ditolak
        assert!(reorder_seq(&[0, 2], &[2], 4).is_none());
        assert_eq!(toc_problem(&[0, 1, 2]), 0);
        assert_eq!(toc_problem(&[0, -1]), 1);
        assert_eq!(toc_problem(&[1, 1]), 2);
    }

    #[test]
    fn list_and_reorder() {
        let d = setup("reo");
        fs::write(
            d.join("OEBPS/content.opf"),
            r#"<package><manifest><item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>"#,
        )
        .unwrap();
        let l = run_json(&req(&d, r#""op":"list""#)).unwrap();
        assert!(l.contains("\"label\":\"Satu\"") && l.contains("\"label\":\"Dua\"") && l.contains("\"synthetic\":false"), "{}", l);
        let r = run_json(&req(&d, r#""op":"reorder","seq":[1,0],"key_order":[1,0]"#)).unwrap();
        assert!(r.contains("\"hit\":3"), "{}", r);
        let nav = fs::read_to_string(d.join("OEBPS/nav.xhtml")).unwrap();
        assert!(nav.find("Dua").unwrap() < nav.find("Satu").unwrap(), "{}", nav);
        let opf = fs::read_to_string(d.join("OEBPS/content.opf")).unwrap();
        assert!(opf.find("idref=\"c2\"").unwrap() < opf.find("idref=\"c1\"").unwrap(), "{}", opf);
        let ncx = fs::read_to_string(d.join("OEBPS/toc.ncx")).unwrap();
        assert!(ncx.find("Dua").unwrap() < ncx.find("Satu").unwrap(), "{}", ncx);
        let _ = fs::remove_dir_all(&d);
    }

    #[test]
    fn opf_insert_and_remove() {
        let d = setup("opf");
        fs::write(
            d.join("OEBPS/content.opf"),
            r#"<package><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>"#,
        )
        .unwrap();
        fs::write(d.join("OEBPS/c1_2.xhtml"), "<p>x</p>").unwrap();
        let r = run_json(&req(&d, &format!(r#""op":"opf_insert","cur":0,"new_file":"{}""#, d.join("OEBPS/c1_2.xhtml").display()))).unwrap();
        assert_eq!(r, "{\"hit\":1}");
        let o = fs::read_to_string(d.join("OEBPS/content.opf")).unwrap();
        assert!(o.contains("id=\"bab_baru_1\" href=\"c1_2.xhtml\""), "{}", o);
        let a = o.find("idref=\"c1\"").unwrap();
        let b = o.find("idref=\"bab_baru_1\"").unwrap();
        let c = o.find("idref=\"c2\"").unwrap();
        assert!(a < b && b < c, "{}", o);

        let r = run_json(&req(&d, r#""op":"opf_remove","target":0"#)).unwrap();
        assert_eq!(r, "{\"hit\":1}");
        let o = fs::read_to_string(d.join("OEBPS/content.opf")).unwrap();
        assert!(!o.contains("c1.xhtml") && !o.contains("idref=\"c1\""), "{}", o);
        assert!(o.contains("idref=\"c2\"") && o.contains("bab_baru_1"), "{}", o);
        let _ = fs::remove_dir_all(&d);
    }
}
