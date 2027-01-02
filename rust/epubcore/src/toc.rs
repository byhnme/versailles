//! Daftar isi dari judul <h1>/<h2> (port TocBuilder.kt).
//! Semua fungsi murni berbasis teks: baca/tulis berkas tetap dikerjakan Kotlin.
//! Jalur berkas selalu relatif terhadap folder berkas OPF, memakai garis miring "/".

use std::collections::BTreeMap;
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};

// ---------------------------------------------------------------- regex

fn re_open() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r"(?is)<h([12])\b([^>]*)>").unwrap())
}

fn re_close(level: u8) -> &'static Regex {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    if level == 1 {
        R1.get_or_init(|| Regex::new(r"(?is)</h1\s*>").unwrap())
    } else {
        R2.get_or_init(|| Regex::new(r"(?is)</h2\s*>").unwrap())
    }
}

fn re_id() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r#"(?i)(?:^|[^\w-])id\s*=\s*["']([^"']+)["']"#).unwrap())
}

fn re_tag() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r"<[^>]+>").unwrap())
}

fn re_toc_type() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r#"(?i)epub:type\s*=\s*["'][^"']*\btoc\b"#).unwrap())
}

fn re_entity() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r"&(#[xX][0-9a-fA-F]+|#[0-9]+|[A-Za-z][A-Za-z0-9]*);").unwrap())
}

// ---------------------------------------------------------------- teks

fn esc(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn esc_a(s: &str) -> String {
    esc(s).replace('"', "&quot;")
}

fn named_entity(n: &str) -> Option<char> {
    let c = match n {
        "amp" => '&',
        "lt" => '<',
        "gt" => '>',
        "quot" => '"',
        "apos" => '\'',
        "nbsp" => '\u{A0}',
        "ndash" => '\u{2013}',
        "mdash" => '\u{2014}',
        "hellip" => '\u{2026}',
        "lsquo" => '\u{2018}',
        "rsquo" => '\u{2019}',
        "sbquo" => '\u{201A}',
        "ldquo" => '\u{201C}',
        "rdquo" => '\u{201D}',
        "bdquo" => '\u{201E}',
        "laquo" => '\u{AB}',
        "raquo" => '\u{BB}',
        "copy" => '\u{A9}',
        "reg" => '\u{AE}',
        "trade" => '\u{2122}',
        "bull" => '\u{2022}',
        "middot" => '\u{B7}',
        "deg" => '\u{B0}',
        "times" => '\u{D7}',
        "divide" => '\u{F7}',
        "euro" => '\u{20AC}',
        "pound" => '\u{A3}',
        "yen" => '\u{A5}',
        "cent" => '\u{A2}',
        "sect" => '\u{A7}',
        "para" => '\u{B6}',
        "iexcl" => '\u{A1}',
        "iquest" => '\u{BF}',
        "szlig" => '\u{DF}',
        "agrave" => '\u{E0}',
        "aacute" => '\u{E1}',
        "acirc" => '\u{E2}',
        "atilde" => '\u{E3}',
        "auml" => '\u{E4}',
        "aring" => '\u{E5}',
        "aelig" => '\u{E6}',
        "ccedil" => '\u{E7}',
        "egrave" => '\u{E8}',
        "eacute" => '\u{E9}',
        "ecirc" => '\u{EA}',
        "euml" => '\u{EB}',
        "igrave" => '\u{EC}',
        "iacute" => '\u{ED}',
        "icirc" => '\u{EE}',
        "iuml" => '\u{EF}',
        "ntilde" => '\u{F1}',
        "ograve" => '\u{F2}',
        "oacute" => '\u{F3}',
        "ocirc" => '\u{F4}',
        "otilde" => '\u{F5}',
        "ouml" => '\u{F6}',
        "oslash" => '\u{F8}',
        "ugrave" => '\u{F9}',
        "uacute" => '\u{FA}',
        "ucirc" => '\u{FB}',
        "uuml" => '\u{FC}',
        "yacute" => '\u{FD}',
        "yuml" => '\u{FF}',
        "Agrave" => '\u{C0}',
        "Aacute" => '\u{C1}',
        "Acirc" => '\u{C2}',
        "Atilde" => '\u{C3}',
        "Auml" => '\u{C4}',
        "Aring" => '\u{C5}',
        "AElig" => '\u{C6}',
        "Ccedil" => '\u{C7}',
        "Egrave" => '\u{C8}',
        "Eacute" => '\u{C9}',
        "Ecirc" => '\u{CA}',
        "Euml" => '\u{CB}',
        "Igrave" => '\u{CC}',
        "Iacute" => '\u{CD}',
        "Icirc" => '\u{CE}',
        "Iuml" => '\u{CF}',
        "Ntilde" => '\u{D1}',
        "Ograve" => '\u{D2}',
        "Oacute" => '\u{D3}',
        "Ocirc" => '\u{D4}',
        "Otilde" => '\u{D5}',
        "Ouml" => '\u{D6}',
        "Oslash" => '\u{D8}',
        "Ugrave" => '\u{D9}',
        "Uacute" => '\u{DA}',
        "Ucirc" => '\u{DB}',
        "Uuml" => '\u{DC}',
        "Yacute" => '\u{DD}',
        _ => return None,
    };
    Some(c)
}

/// Entitas bernama (yang umum), desimal, dan heksadesimal -> karakter. Yang tidak dikenal dibiarkan.
pub(crate) fn decode_entities(s: &str) -> String {
    re_entity()
        .replace_all(s, |c: &regex::Captures| {
            let whole = c[0].to_string();
            let body = &c[1];
            if let Some(h) = body.strip_prefix("#x").or_else(|| body.strip_prefix("#X")) {
                return u32::from_str_radix(h, 16)
                    .ok()
                    .and_then(char::from_u32)
                    .map(|ch| ch.to_string())
                    .unwrap_or(whole);
            }
            if let Some(d) = body.strip_prefix('#') {
                return d
                    .parse::<u32>()
                    .ok()
                    .and_then(char::from_u32)
                    .map(|ch| ch.to_string())
                    .unwrap_or(whole);
            }
            match named_entity(body) {
                Some(ch) => ch.to_string(),
                None => whole,
            }
        })
        .into_owned()
}

/// Isi judul -> teks polos satu baris, maksimal 120 karakter.
pub(crate) fn plain_text(s: &str) -> String {
    let no_tags = re_tag().replace_all(s, "");
    let t = decode_entities(&no_tags).replace('\u{A0}', " ");
    let joined = t.split_whitespace().collect::<Vec<_>>().join(" ");
    joined.chars().take(120).collect()
}

/// Seperti Uri.encode(s, "/") di Android bila keep_slash, atau Uri.encode(s) bila tidak.
pub(crate) fn uri_encode(s: &str, keep_slash: bool) -> String {
    let mut o = String::with_capacity(s.len() + 8);
    for b in s.bytes() {
        let c = b as char;
        if b.is_ascii_alphanumeric() || "-_.!~*'()".contains(c) || (keep_slash && c == '/') {
            o.push(c);
        } else {
            o.push_str(&format!("%{:02X}", b));
        }
    }
    o
}

// ---------------------------------------------------------------- jalur

fn file_name(p: &str) -> String {
    p.rsplit('/').next().unwrap_or("").to_string()
}

fn dir_part(p: &str) -> String {
    match p.rsplit_once('/') {
        Some((d, _)) => d.to_string(),
        None => String::new(),
    }
}

fn norm_segs(p: &str) -> Vec<String> {
    let mut v: Vec<String> = Vec::new();
    for s in p.replace('\\', "/").split('/') {
        match s {
            "" | "." => {}
            ".." => {
                let can_pop = match v.last() {
                    Some(l) => l.as_str() != "..",
                    None => false,
                };
                if can_pop {
                    v.pop();
                } else {
                    v.push("..".to_string());
                }
            }
            x => v.push(x.to_string()),
        }
    }
    v
}

/// Jalur `to` dilihat dari folder `from_dir` (keduanya relatif terhadap folder OPF).
fn rel_between(from_dir: &str, to: &str) -> String {
    let f = norm_segs(from_dir);
    let t = norm_segs(to);
    if f.iter().any(|x| x.as_str() == "..") {
        return t.join("/");
    }
    let mut i = 0;
    while i < f.len() && i + 1 < t.len() && f[i] == t[i] {
        i += 1;
    }
    let mut out: Vec<String> = Vec::new();
    for _ in i..f.len() {
        out.push("..".to_string());
    }
    for x in &t[i..] {
        out.push(x.clone());
    }
    out.join("/")
}

// ---------------------------------------------------------------- judul di dalam bab

struct Hm {
    level: u8,
    attrs: String,
    inner: String,
    start: usize,
    end: usize,
}

/// Semua <h1>/<h2> lengkap dengan penutupnya (tidak bersarang), berurutan.
fn find_heads(html: &str) -> Vec<Hm> {
    let mut out: Vec<Hm> = Vec::new();
    let mut pos = 0usize;
    while pos <= html.len() {
        let c = match re_open().captures_at(html, pos) {
            Some(c) => c,
            None => break,
        };
        let m0 = c.get(0).unwrap();
        let level: u8 = if &c[1] == "1" { 1 } else { 2 };
        let after = m0.end();
        match re_close(level).find_at(html, after) {
            Some(cm) => {
                out.push(Hm {
                    level,
                    attrs: c[2].to_string(),
                    inner: html[after..cm.start()].to_string(),
                    start: m0.start(),
                    end: cm.end(),
                });
                pos = cm.end();
            }
            None => {
                pos = m0.start() + 1;
            }
        }
    }
    out
}

#[derive(Serialize)]
struct HeadOut {
    level: u8,
    title: String,
    ordinal: usize,
    id: Option<String>,
    frag: Option<String>,
    #[serde(rename = "newId")]
    new_id: bool,
}

/// Judul sebuah bab sebagai JSON. Halaman daftar isi itu sendiri menghasilkan daftar kosong.
/// frag/newId sudah dihitung: judul pertama (urutan 0) menunjuk awal bab; judul lain memakai id-nya,
/// atau id baru "rp-hN" (diberi akhiran x sampai belum dipakai) yang harus ditulis ke bab.
pub fn heads_json(html: &str) -> Result<String, String> {
    let mut out: Vec<HeadOut> = Vec::new();
    if !re_toc_type().is_match(html) {
        for (k, h) in find_heads(html).iter().enumerate() {
            let title = plain_text(&h.inner);
            if title.is_empty() {
                continue;
            }
            let id: Option<String> = re_id().captures(&h.attrs).map(|c| c[1].to_string());
            let mut frag: Option<String> = None;
            let mut new_id = false;
            if k > 0 {
                match &id {
                    Some(i) => frag = Some(i.clone()),
                    None => {
                        let mut nid = format!("rp-h{}", k);
                        while html.contains(&format!("\"{}\"", nid)) {
                            nid.push('x');
                        }
                        frag = Some(nid);
                        new_id = true;
                    }
                }
            }
            out.push(HeadOut { level: h.level, title, ordinal: k, id, frag, new_id });
        }
    }
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

/// Sisipkan id ke judul yang urutannya ada di `need` (atribut lain dipertahankan).
fn add_ids(html: &str, need: &BTreeMap<usize, String>) -> String {
    let mut out = String::with_capacity(html.len() + 64);
    let mut last = 0usize;
    for (k, h) in find_heads(html).iter().enumerate() {
        if let Some(id) = need.get(&k) {
            out.push_str(&html[last..h.start]);
            out.push_str(&format!(
                "<h{} id=\"{}\"{}>{}</h{}>",
                h.level, id, h.attrs, h.inner, h.level
            ));
            last = h.end;
        }
    }
    out.push_str(&html[last..]);
    out
}

// ---------------------------------------------------------------- lokasi nav / ncx

pub(crate) fn attr_of(tag: &str, name: &str) -> Option<String> {
    let pat = format!(
        r#"(?is)(?:^|[^\w:-]){}\s*=\s*["']([^"']*)["']"#,
        regex::escape(name)
    );
    let re = Regex::new(&pat).ok()?;
    re.captures(tag).map(|c| c[1].to_string())
}

/// href (sudah di-decode, relatif ke folder OPF) item nav dan item NCX pertama di manifest; null bila tidak ada.
pub fn locate_json(opf: &str) -> Result<String, String> {
    let item = Regex::new(r"(?is)<item\b[^>]*>").map_err(|e| e.to_string())?;
    let mut nav: Option<String> = None;
    let mut ncx: Option<String> = None;
    for m in item.find_iter(opf) {
        let tag = m.as_str();
        if nav.is_none() && attr_of(tag, "properties").unwrap_or_default().contains("nav") {
            nav = attr_of(tag, "href").map(|h| crate::util::percent_decode(&h));
        }
        if ncx.is_none() && attr_of(tag, "media-type").unwrap_or_default().contains("ncx") {
            ncx = attr_of(tag, "href").map(|h| crate::util::percent_decode(&h));
        }
    }
    let v = serde_json::json!({ "nav": nav, "ncx": ncx });
    Ok(v.to_string())
}

// ---------------------------------------------------------------- penyusunan nav / ncx

#[derive(Deserialize)]
struct EntryIn {
    level: u8,
    title: String,
    file: String,
    #[serde(default)]
    frag: Option<String>,
    #[serde(default)]
    ordinal: usize,
    #[serde(default, rename = "newId")]
    new_id: bool,
}

#[derive(Deserialize)]
struct FileIn {
    path: String,
    text: String,
}

#[derive(Deserialize)]
struct BuildIn {
    opf: String,
    title: String,
    uid: String,
    entries: Vec<EntryIn>,
    #[serde(default)]
    chapters: BTreeMap<String, String>,
    #[serde(default)]
    nav: Option<FileIn>,
    #[serde(default)]
    ncx: Option<FileIn>,
}

#[derive(Serialize)]
struct WriteOut {
    path: String,
    name: String,
    kind: &'static str,
    check: bool,
    text: String,
}

#[derive(Serialize)]
struct BuildOut {
    error: Option<String>,
    writes: Vec<WriteOut>,
}

fn fail(msg: String) -> BuildOut {
    BuildOut { error: Some(msg), writes: Vec::new() }
}

fn groups(entries: &[EntryIn]) -> Vec<(&EntryIn, Vec<&EntryIn>)> {
    let mut out: Vec<(&EntryIn, Vec<&EntryIn>)> = Vec::new();
    for e in entries {
        if e.level == 1 || out.is_empty() {
            out.push((e, Vec::new()));
        } else if let Some(last) = out.last_mut() {
            last.1.push(e);
        }
    }
    out
}

fn href(base_dir: &str, e: &EntryIn) -> String {
    let rel = rel_between(base_dir, &e.file);
    let mut s = uri_encode(&rel, true);
    if let Some(f) = &e.frag {
        s.push('#');
        s.push_str(&uri_encode(f, false));
    }
    s
}

fn nav_block(entries: &[EntryIn], base_dir: &str) -> String {
    let mut sb = String::from("<nav epub:type=\"toc\" id=\"toc\"><h1>Daftar Isi</h1><ol>");
    for (top, kids) in groups(entries) {
        sb.push_str("<li><a href=\"");
        sb.push_str(&esc_a(&href(base_dir, top)));
        sb.push_str("\">");
        sb.push_str(&esc(&top.title));
        sb.push_str("</a>");
        if !kids.is_empty() {
            sb.push_str("<ol>");
            for k in kids {
                sb.push_str("<li><a href=\"");
                sb.push_str(&esc_a(&href(base_dir, k)));
                sb.push_str("\">");
                sb.push_str(&esc(&k.title));
                sb.push_str("</a></li>");
            }
            sb.push_str("</ol>");
        }
        sb.push_str("</li>");
    }
    sb.push_str("</ol></nav>");
    sb
}

fn ncx_point(sb: &mut String, n: &mut usize, e: &EntryIn, kids: &[&EntryIn], base_dir: &str) {
    *n += 1;
    sb.push_str(&format!(
        "<navPoint id=\"np{}\" playOrder=\"{}\"><navLabel><text>{}</text></navLabel><content src=\"{}\"/>",
        *n,
        *n,
        esc(&e.title),
        esc_a(&href(base_dir, e))
    ));
    for k in kids {
        ncx_point(sb, n, k, &[], base_dir);
    }
    sb.push_str("</navPoint>");
}

fn ncx_map(entries: &[EntryIn], base_dir: &str) -> String {
    let mut n = 0usize;
    let mut sb = String::from("<navMap>");
    for (top, kids) in groups(entries) {
        ncx_point(&mut sb, &mut n, top, &kids, base_dir);
    }
    sb.push_str("</navMap>");
    sb
}

/// Ganti blok <nav> yang ada (utamakan yang bertipe toc), atau tambahkan sebelum </body>.
fn patch_nav(t: &str, block: &str) -> String {
    let re_toc = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#).unwrap();
    let re_any = Regex::new(r"(?is)<nav\b.*?</nav>").unwrap();
    let found = re_toc
        .find(t)
        .or_else(|| re_any.find(t))
        .map(|m| (m.start(), m.end()));
    let mut r = match found {
        Some((s, e)) => format!("{}{}{}", &t[..s], block, &t[e..]),
        None => match t.rfind("</body>") {
            Some(p) => format!("{}{}{}", &t[..p], block, &t[p..]),
            None => format!("{}{}", t, block),
        },
    };
    if !r.contains("xmlns:epub") {
        let hm = Regex::new(r"(?is)<html\b")
            .unwrap()
            .find(&r)
            .map(|m| (m.start(), m.end()));
        if let Some((s, e)) = hm {
            r = format!(
                "{}<html xmlns:epub=\"http://www.idpf.org/2007/ops\"{}",
                &r[..s],
                &r[e..]
            );
        }
    }
    r
}

/// Ganti <navMap> yang ada, atau tambahkan sebelum </ncx>.
fn patch_ncx(t: &str, map: &str) -> String {
    let re = Regex::new(r"(?is)<navMap\b[^>]*>.*?</navMap>").unwrap();
    let found = re.find(t).map(|m| (m.start(), m.end()));
    match found {
        Some((s, e)) => format!("{}{}{}", &t[..s], map, &t[e..]),
        None => match t.rfind("</ncx>") {
            Some(p) => format!("{}{}{}", &t[..p], map, &t[p..]),
            None => format!("{}{}", t, map),
        },
    }
}

fn build(inp: BuildIn) -> BuildOut {
    let BuildIn { opf, title, uid, entries, chapters, nav, ncx } = inp;
    if entries.is_empty() {
        return fail("tidak ada entri".to_string());
    }
    let mut writes: Vec<WriteOut> = Vec::new();

    // 1. id untuk judul yang belum punya id
    let mut need: BTreeMap<String, BTreeMap<usize, String>> = BTreeMap::new();
    for e in &entries {
        if e.new_id {
            if let Some(f) = &e.frag {
                need.entry(e.file.clone()).or_default().insert(e.ordinal, f.clone());
            }
        }
    }
    for (path, ids) in &need {
        let src = match chapters.get(path) {
            Some(s) => s,
            None => return fail(format!("tidak bisa membaca {}", file_name(path))),
        };
        let nt = add_ids(src, ids);
        if nt != *src {
            writes.push(WriteOut {
                path: path.clone(),
                name: file_name(path),
                kind: "chapter",
                check: false,
                text: nt,
            });
        }
    }

    // 2. berkas nav / ncx yang sudah ada, atau yang perlu dibuat
    let mut xml = opf;
    let both_missing = nav.is_none() && ncx.is_none();
    let mut opf_changed = false;
    if both_missing {
        let nav_id = if xml.contains("id=\"rp-nav\"") { "rp-nav2" } else { "rp-nav" };
        let ncx_id = if xml.contains("id=\"ncx\"") { "rp-ncx" } else { "ncx" };
        let add = format!(
            "<item id=\"{}\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n<item id=\"{}\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n",
            nav_id, ncx_id
        );
        let close = Regex::new(r"(?i)</manifest\s*>")
            .unwrap()
            .find(&xml)
            .map(|m| m.start());
        match close {
            Some(p) => xml.insert_str(p, &add),
            None => return fail("OPF tidak punya manifest".to_string()),
        }
        let spine = Regex::new(r"(?is)<spine\b([^>]*)>")
            .unwrap()
            .captures(&xml)
            .map(|c| {
                let m = c.get(0).unwrap();
                (m.start(), m.end(), c[1].to_string())
            });
        if let Some((s, e, attrs)) = spine {
            let has_toc = Regex::new(r"(?i)\btoc\s*=").unwrap().is_match(&attrs);
            if !has_toc {
                let rep = format!("<spine toc=\"{}\"{}>", ncx_id, attrs);
                xml.replace_range(s..e, &rep);
            }
        }
        opf_changed = true;
    }

    let nav_target: Option<(String, Option<String>)> = if both_missing {
        Some(("nav.xhtml".to_string(), None))
    } else {
        nav.map(|f| (f.path, Some(f.text)))
    };
    let ncx_target: Option<(String, Option<String>)> = if both_missing {
        Some(("toc.ncx".to_string(), None))
    } else {
        ncx.map(|f| (f.path, Some(f.text)))
    };

    if let Some((path, existing)) = nav_target {
        let block = nav_block(&entries, &dir_part(&path));
        let nt = match existing {
            None => {
                let t = if title.is_empty() { "Daftar Isi" } else { title.as_str() };
                format!(
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>{}</title></head><body>{}</body></html>",
                    esc(t),
                    block
                )
            }
            Some(t) => patch_nav(&t, &block),
        };
        writes.push(WriteOut { name: file_name(&path), path, kind: "nav", check: true, text: nt });
    }

    if let Some((path, existing)) = ncx_target {
        let map = ncx_map(&entries, &dir_part(&path));
        let nt = match existing {
            None => {
                let ident = Regex::new(r"(?is)<dc:identifier\b[^>]*>(.*?)</dc:identifier>")
                    .unwrap()
                    .captures(&xml)
                    .map(|c| decode_entities(c[1].trim()))
                    .unwrap_or_default();
                let uid_v = if ident.trim().is_empty() { uid } else { ident };
                let t = if title.is_empty() { "Tanpa Judul" } else { title.as_str() };
                format!(
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head><meta name=\"dtb:uid\" content=\"{}\"/><meta name=\"dtb:depth\" content=\"2\"/><meta name=\"dtb:totalPageCount\" content=\"0\"/><meta name=\"dtb:maxPageNumber\" content=\"0\"/></head><docTitle><text>{}</text></docTitle>{}</ncx>",
                    esc_a(&uid_v),
                    esc(t),
                    map
                )
            }
            Some(t) => patch_ncx(&t, &map),
        };
        writes.push(WriteOut { name: file_name(&path), path, kind: "ncx", check: true, text: nt });
    }

    // 3. OPF hanya ikut ditulis bila diubah (nav/ncx baru ditambahkan ke manifest)
    if opf_changed {
        writes.push(WriteOut {
            path: String::new(),
            name: "opf".to_string(),
            kind: "opf",
            check: true,
            text: xml,
        });
    }
    BuildOut { error: None, writes }
}

/// Masukan JSON: {opf, title, uid, entries:[{level,title,file,frag,ordinal,newId}],
/// chapters:{path:html} (hanya bab yang butuh id baru), nav:{path,text}|null, ncx:{path,text}|null}.
/// Keluaran JSON: {error, writes:[{path,name,kind,check,text}]}; tidak ada berkas yang disentuh di sini.
pub fn build_json(input: &str) -> Result<String, String> {
    let inp: BuildIn =
        serde_json::from_str(input).map_err(|e| format!("masukan daftar isi tidak valid: {}", e))?;
    serde_json::to_string(&build(inp)).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(level: u8, title: &str, file: &str, frag: Option<&str>) -> EntryIn {
        EntryIn {
            level,
            title: title.to_string(),
            file: file.to_string(),
            frag: frag.map(|s| s.to_string()),
            ordinal: 0,
            new_id: false,
        }
    }

    #[test]
    fn heads_basic() {
        let h = "<body><h1>Bab &amp; Satu</h1><p>x</p><h2 id=\"a\">Sub&nbsp;A</h2><h2>Sub B</h2></body>";
        let j: serde_json::Value = serde_json::from_str(&heads_json(h).unwrap()).unwrap();
        let a = j.as_array().unwrap();
        assert_eq!(a.len(), 3);
        assert_eq!(a[0]["title"], "Bab & Satu");
        assert!(a[0]["frag"].is_null());
        assert_eq!(a[1]["frag"], "a");
        assert_eq!(a[1]["newId"], false);
        assert_eq!(a[2]["frag"], "rp-h2");
        assert_eq!(a[2]["newId"], true);
    }

    #[test]
    fn heads_skip_toc_page_and_mismatched_close() {
        assert_eq!(heads_json("<nav epub:type=\"toc\"><h1>Isi</h1></nav>").unwrap(), "[]");
        let j: serde_json::Value =
            serde_json::from_str(&heads_json("<h1>Satu</h2><h1>Dua</h1>").unwrap()).unwrap();
        // pembuka pertama tidak punya </h1> yang cocok sebelum yang kedua: judul pertama mencakup sampai </h1>
        assert_eq!(j.as_array().unwrap().len(), 1);
    }

    #[test]
    fn add_ids_keeps_attrs() {
        let mut need = BTreeMap::new();
        need.insert(1usize, "rp-h1".to_string());
        let out = add_ids("<h1>A</h1><h2 class=\"c\">B</h2>", &need);
        assert_eq!(out, "<h1>A</h1><h2 id=\"rp-h1\" class=\"c\">B</h2>");
    }

    #[test]
    fn hrefs_are_relative_and_encoded() {
        assert_eq!(rel_between("", "text/a b.xhtml"), "text/a b.xhtml");
        assert_eq!(rel_between("nav", "text/a.xhtml"), "../text/a.xhtml");
        assert_eq!(rel_between("text", "text/a.xhtml"), "a.xhtml");
        let e = entry(1, "T", "text/a b.xhtml", Some("x y"));
        assert_eq!(href("", &e), "text/a%20b.xhtml#x%20y");
    }

    #[test]
    fn groups_nest_h2_under_h1() {
        let es = vec![
            entry(2, "x", "a.xhtml", None),
            entry(1, "A", "a.xhtml", None),
            entry(2, "A1", "a.xhtml", Some("s")),
            entry(1, "B", "b.xhtml", None),
        ];
        let g = groups(&es);
        assert_eq!(g.len(), 3);
        assert_eq!(g[1].1.len(), 1);
    }

    #[test]
    fn build_creates_nav_ncx_and_patches_opf() {
        let opf = "<package version=\"3.0\"><metadata><dc:identifier>id1</dc:identifier></metadata><manifest><item id=\"c\" href=\"c.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c\"/></spine></package>";
        let inp = serde_json::json!({
            "opf": opf, "title": "Buku", "uid": "urn:uuid:x",
            "entries": [{"level":1,"title":"Satu","file":"c.xhtml"}]
        });
        let out: serde_json::Value =
            serde_json::from_str(&build_json(&inp.to_string()).unwrap()).unwrap();
        assert!(out["error"].is_null());
        let w = out["writes"].as_array().unwrap();
        assert_eq!(w.len(), 3);
        assert_eq!(w[0]["kind"], "nav");
        assert_eq!(w[1]["kind"], "ncx");
        assert_eq!(w[2]["kind"], "opf");
        let o = w[2]["text"].as_str().unwrap();
        assert!(o.contains("properties=\"nav\""));
        assert!(o.contains("<spine toc=\"ncx\">"));
    }

    #[test]
    fn locate_finds_nav_and_ncx() {
        let opf = "<manifest><item id=\"n\" href=\"my%20nav.xhtml\" properties=\"nav\" media-type=\"application/xhtml+xml\"/><item id=\"x\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/></manifest>";
        let j: serde_json::Value = serde_json::from_str(&locate_json(opf).unwrap()).unwrap();
        assert_eq!(j["nav"], "my nav.xhtml");
        assert_eq!(j["ncx"], "toc.ncx");
    }
}
