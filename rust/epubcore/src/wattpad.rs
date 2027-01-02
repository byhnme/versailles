//! Port modul wattpad2epub (epub.cjs): pembersih HTML bab + pembuat EPUB dengan tata letak yang sama.
//! Unduhan jaringan dilakukan di Kotlin; di sini hanya mengolah hasilnya.

use std::collections::HashMap;
use std::io::{Cursor, Write};
use std::sync::Mutex;

use regex::Regex;
use zip::write::SimpleFileOptions;
use zip::CompressionMethod;

use crate::epubgen::iso_now;
use crate::util::*;

pub struct Wp {
    images: Vec<(String, Vec<u8>, String)>, // nama, data, mime
    map: HashMap<String, String>,            // url -> nama lokal
    chapters: Vec<(String, String)>,
    publisher: String,
    date: String,
    lang: String,
}

pub static WP: Mutex<Option<Wp>> = Mutex::new(None);

const BOOK_CSS: &str = r#"body{font-family:serif;line-height:1.6;margin:0 4%;}
h1,h2{text-align:center;} h3,h4{margin:1.2em 0 .5em 0;} p{margin:0 0 .9em 0;text-indent:0;}
.img{text-align:center;margin:1em 0;} img{max-width:100%;height:auto;}
.cover{text-align:center;} .meta{text-align:center;color:#555;} .meta a{color:#3b82f6;text-decoration:underline;}
.ctr{text-align:center;text-indent:0;}
.sc{font-variant:small-caps;}
.cap{text-align:center;font-size:.9em;color:#555;margin:.2em 0 1em 0;}
blockquote{margin:1em 8%;}
hr{border:0;border-top:1px solid #888;margin:1.6em 30%;}
ol,ul{margin:.6em 0 .9em 0;padding-left:1.6em;} li p{margin:0 0 .4em 0;}
table{border-collapse:collapse;margin:1em auto;max-width:100%;}
td,th{border:1px solid #999;padding:.3em .5em;vertical-align:top;} th{font-weight:bold;}
caption{font-weight:bold;margin-bottom:.4em;}
pre,code{font-family:monospace;} pre{white-space:pre-wrap;margin:1em 0;font-size:.9em;}
sup,sub{font-size:.75em;line-height:0;}
"#;

fn norm_url(u: &str) -> String {
    if u.starts_with("//") {
        format!("https:{}", u)
    } else {
        u.to_string()
    }
}

pub fn begin() {
    if let Ok(mut g) = WP.lock() {
        *g = Some(Wp { images: Vec::new(), map: HashMap::new(), chapters: Vec::new(), publisher: String::new(), date: String::new(), lang: String::new() });
    }
}

/// Jalankan [f] dengan keadaan pembuat EPUB yang bersih, lalu pulihkan keadaan sebelumnya (unduhan yang sedang berjalan tidak rusak).
pub fn standalone<T>(f: impl FnOnce() -> T) -> T {
    let saved = match WP.lock() {
        Ok(mut g) => g.take(),
        Err(_) => None,
    };
    let r = f();
    if let Ok(mut g) = WP.lock() {
        *g = saved;
    }
    r
}

/// Penerbit (mis. nama situs), tanggal terbit (yyyy-mm-dd), dan bahasa buku (mis. "en-US"; kosong = Indonesia) yang ikut ditulis ke metadata OPF saat build.
pub fn set_meta(publisher: &str, date: &str, lang: &str) {
    if let Ok(mut g) = WP.lock() {
        if let Some(w) = g.as_mut() {
            w.publisher = publisher.trim().to_string();
            w.date = date.trim().to_string();
            w.lang = lang.trim().to_string();
        }
    }
}

pub fn add_image(url: &str, data: Vec<u8>, mime: &str) -> Option<String> {
    let url = norm_url(url);
    if !url.starts_with("http") {
        return None;
    }
    let mut g = WP.lock().ok()?;
    let w = g.as_mut()?;
    if let Some(n) = w.map.get(&url) {
        return Some(n.clone());
    }
    if data.is_empty() {
        return None;
    }
    let ct = match mime.to_lowercase().as_str() {
        "image/jpeg" | "image/jpg" | "image/png" | "image/gif" | "image/webp" | "image/svg+xml" => mime.to_lowercase(),
        _ => "image/jpeg".to_string(),
    };
    let ext = match ct.as_str() {
        "image/png" => ".png",
        "image/gif" => ".gif",
        "image/webp" => ".webp",
        "image/svg+xml" => ".svg",
        _ => ".jpg",
    };
    let name = format!("images/img{:04}{}", w.images.len() + 1, ext);
    w.images.push((name.clone(), data, ct));
    w.map.insert(url, name.clone());
    Some(name)
}

// ------------------------------------------------------------------ tokenizer + Clean

pub(crate) fn unescape_html(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    let re = Regex::new(r"&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);").unwrap();
    re.replace_all(s, |c: &regex::Captures| {
        let e = &c[1];
        if let Some(num) = e.strip_prefix('#') {
            let cp = if let Some(h) = num.strip_prefix('x').or_else(|| num.strip_prefix('X')) {
                u32::from_str_radix(h, 16).unwrap_or(0)
            } else {
                num.parse::<u32>().unwrap_or(0)
            };
            return match char::from_u32(cp) {
                Some(ch) if cp != 0 => ch.to_string(),
                _ => "\u{fffd}".to_string(),
            };
        }
        let r = match e {
            "amp" => "&",
            "lt" => "<",
            "gt" => ">",
            "quot" => "\"",
            "apos" => "'",
            "nbsp" => "\u{a0}",
            "hellip" => "…",
            "mdash" => "—",
            "ndash" => "–",
            "lsquo" => "‘",
            "rsquo" => "’",
            "ldquo" => "“",
            "rdquo" => "”",
            "laquo" => "«",
            "raquo" => "»",
            "copy" => "©",
            "bull" => "•",
            _ => return c[0].to_string(),
        };
        r.to_string()
    })
    .to_string()
}

enum Tok {
    Text(String),
    Start(String, HashMap<String, String>),
    StartEnd(String, HashMap<String, String>),
    End(String),
}

fn tokenize(src: &str) -> Vec<Tok> {
    let name_re = Regex::new(r"^<(/?)([a-zA-Z][^\s/>]*)").unwrap();
    let attr_re = Regex::new(r#"^([^\s"'<>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?"#).unwrap();
    let mut out: Vec<Tok> = Vec::new();
    let n = src.len();
    let mut i = 0usize;
    while i < n {
        let lt = match src[i..].find('<') {
            Some(x) => i + x,
            None => {
                out.push(Tok::Text(unescape_html(&src[i..])));
                break;
            }
        };
        if lt > i {
            out.push(Tok::Text(unescape_html(&src[i..lt])));
        }
        i = lt;
        if src[i..].starts_with("<!--") {
            i = match src[i + 4..].find("-->") {
                Some(e) => i + 4 + e + 3,
                None => n,
            };
            continue;
        }
        let nb = src.as_bytes().get(i + 1).copied().unwrap_or(0);
        if nb == b'!' || nb == b'?' {
            i = match src[i..].find('>') {
                Some(e) => i + e + 1,
                None => n,
            };
            continue;
        }
        let m = match name_re.captures(&src[i..]) {
            Some(m) => m,
            None => {
                out.push(Tok::Text("<".to_string()));
                i += 1;
                continue;
            }
        };
        let closing = &m[1] == "/";
        let tag = m[2].to_lowercase();
        let mut p = i + m[0].len();
        let mut attrs: HashMap<String, String> = HashMap::new();
        let mut self_close = false;
        while p < n {
            while p < n && src.as_bytes()[p].is_ascii_whitespace() {
                p += 1;
            }
            if p >= n {
                break;
            }
            let ch = src.as_bytes()[p];
            if ch == b'>' {
                p += 1;
                break;
            }
            if ch == b'/' {
                if src.as_bytes().get(p + 1) == Some(&b'>') {
                    self_close = true;
                    p += 2;
                    break;
                }
                p += 1;
                continue;
            }
            match attr_re.captures(&src[p..]) {
                Some(am) => {
                    let val = am.get(2).or_else(|| am.get(3)).or_else(|| am.get(4)).map(|x| x.as_str()).unwrap_or("");
                    attrs.insert(am[1].to_lowercase(), unescape_html(val));
                    p += am[0].len();
                }
                None => {
                    // lompat satu karakter utuh
                    p += src[p..].chars().next().map(|c| c.len_utf8()).unwrap_or(1);
                }
            }
        }
        i = p;
        if closing {
            out.push(Tok::End(tag));
            continue;
        }
        if self_close {
            out.push(Tok::StartEnd(tag, attrs));
            continue;
        }
        let skip_content = tag == "script" || tag == "style";
        out.push(Tok::Start(tag.clone(), attrs));
        if skip_content {
            let close = format!("</{}", tag);
            let low = src[i..].to_ascii_lowercase();
            i = match low.find(&close) {
                Some(e) => i + e,
                None => n,
            };
        }
    }
    out
}

const ALLOWED: [&str; 19] = [
    "p", "b", "i", "u", "s", "strong", "em", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "sub", "sup",
];

/// Tag tambahan yang hanya dipertahankan di mode halaman web (rich): kode, tabel, dan rentang huruf kapital kecil.
const RICH_EXTRA: &[&str] = &["pre", "code", "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption", "span"];

fn img_src(a: &HashMap<String, String>) -> Option<String> {
    for k in ["src", "data-original", "data-src"] {
        if let Some(v) = a.get(k) {
            if !v.is_empty() {
                return Some(v.clone());
            }
        }
    }
    None
}

fn is_komentar(a: &HashMap<String, String>) -> bool {
    let re = Regex::new(r"(?i)comment|komentar").unwrap();
    a.get("class").map_or(false, |c| re.is_match(c)) || a.get("id").map_or(false, |c| re.is_match(c))
}

/// Bagian halaman web yang bukan isi bacaan (hanya mode dokumen).
const DOC_SKIP: [&str; 12] = ["nav", "footer", "aside", "form", "button", "select", "svg", "iframe", "noscript", "template", "head", "title"];
/// Pembungkus blok: batas paragraf bagi teks yang tidak berada di dalam <p>.
const DOC_BLOCK: [&str; 13] = ["div", "section", "article", "main", "header", "table", "tr", "td", "th", "center", "figure", "figcaption", "dl"];

fn is_text_block(t: &str) -> bool {
    matches!(t, "p" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "li" | "blockquote")
}

fn is_inline(t: &str) -> bool {
    matches!(t, "b" | "i" | "u" | "s" | "strong" | "em" | "sub" | "sup")
}

/// Rangkaian spasi (termasuk baris baru dan spasi tak terputus) menjadi satu spasi.
fn collapse_ws(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    let mut sp = false;
    for ch in s.chars() {
        if ch.is_whitespace() {
            if !sp {
                o.push(' ');
            }
            sp = true;
        } else {
            o.push(ch);
            sp = false;
        }
    }
    o
}

struct Clean<'a> {
    out: String,
    stack: Vec<String>,
    map: &'a HashMap<String, String>,
    skip_tag: Option<String>,
    skip_depth: usize,
    doc: bool,
    implicit: bool,
    base: usize,
    /// Mode halaman web: tautan internal (<a href="#...">) dan atribut id dipertahankan (rujukan catatan kaki, daftar isi).
    rich: bool,
}

/// id aman untuk ditulis ke XHTML (huruf, angka, _ - . :); selain itu ditolak.
fn safe_id(s: &str) -> Option<String> {
    let t = s.trim();
    if t.is_empty() || t.len() > 80 || !t.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.' | ':')) {
        return None;
    }
    Some(t.to_string())
}

impl<'a> Clean<'a> {
    fn allowed(&self, tag: &str) -> bool {
        ALLOWED.contains(&tag) || (self.rich && RICH_EXTRA.contains(&tag))
    }

    fn in_block(&self) -> bool {
        self.stack.iter().any(|t| is_text_block(t))
    }

    /// Tutup paragraf buatan (teks tanpa <p>) beserta tag inline yang masih terbuka di dalamnya.
    fn close_implicit(&mut self) {
        if !self.implicit {
            return;
        }
        while self.stack.len() > self.base {
            if let Some(t) = self.stack.pop() {
                self.out.push_str(&format!("</{}>", t));
            }
        }
        while self.out.ends_with(' ') {
            self.out.pop();
        }
        self.out.push_str("</p>");
        self.implicit = false;
    }

    fn open_implicit(&mut self) {
        if !self.implicit && !self.in_block() {
            self.out.push_str("<p>");
            self.implicit = true;
            self.base = self.stack.len();
        }
    }

    fn text(&mut self, d: &str) {
        if !self.doc {
            self.out.push_str(&esc_text(d));
            return;
        }
        let norm = collapse_ws(d);
        if norm.trim().is_empty() {
            if (self.implicit || self.in_block()) && !self.out.ends_with(' ') && !self.out.ends_with("<p>") {
                self.out.push(' ');
            }
            return;
        }
        self.open_implicit();
        let t = if self.out.ends_with("<p>") || self.out.ends_with(' ') { norm.trim_start() } else { norm.as_str() };
        self.out.push_str(&esc_text(t));
    }

    fn start(&mut self, tag: &str, a: &HashMap<String, String>) {
        if let Some(st) = &self.skip_tag {
            if st == tag {
                self.skip_depth += 1;
            }
            return;
        }
        if self.doc {
            if DOC_SKIP.contains(&tag) {
                self.close_implicit();
                self.skip_tag = Some(tag.to_string());
                self.skip_depth = 1;
                return;
            }
            if DOC_BLOCK.contains(&tag) || tag == "hr" || (ALLOWED.contains(&tag) && !is_inline(tag)) {
                self.close_implicit();
            }
            if tag == "br" {
                if self.implicit {
                    self.close_implicit();   // <br> di teks tanpa pembungkus = pergantian paragraf
                    return;
                }
                if !self.in_block() {
                    return;   // <br> berurutan di luar paragraf: abaikan
                }
            } else if tag == "p" && self.stack.iter().any(|x| x == "p") {
                // <p> tidak ditutup dan muncul lagi: tutup yang lama dulu supaya XHTML tetap sah
                while let Some(t) = self.stack.pop() {
                    self.out.push_str(&format!("</{}>", t));
                    if t == tag {
                        break;
                    }
                }
            } else if is_inline(tag) {
                self.open_implicit();
            }
        }
        if is_komentar(a) && tag != "br" && tag != "hr" && tag != "img" {
            self.skip_tag = Some(tag.to_string());
            self.skip_depth = 1;
            return;
        }
        if tag == "img" {
            if let Some(src) = img_src(a) {
                if let Some(local) = self.map.get(&norm_url(&src)) {
                    let alt = a.get("alt").map(|v| esc_attr(v.trim())).unwrap_or_default();
                    self.out.push_str(&format!("<div class=\"img\"><img src=\"{}\" alt=\"{}\"/></div>", local, alt));
                }
            }
        } else if tag == "br" || tag == "hr" {
            self.out.push_str(&format!("<{}/>", tag));
        } else if self.rich && tag == "a" {
            let target = a.get("href").and_then(|h| h.strip_prefix('#')).and_then(safe_id);
            let own = a.get("id").and_then(|i| safe_id(i));
            match target {
                Some(t) => {
                    let ida = match &own {
                        Some(i) => format!(" id=\"{}\"", i),
                        None => String::new(),
                    };
                    self.out.push_str(&format!("<a href=\"#{}\"{}>", t, ida));
                    self.stack.push("a".to_string());
                }
                None => {
                    // tautan luar bertanda class="ext" (kolofon) dipertahankan; tautan biasa lain: hanya isinya
                    let ext = a.get("class").map_or(false, |c| c.split_whitespace().any(|x| x == "ext"));
                    if let (true, Some(h)) = (ext, a.get("href")) {
                        if h.starts_with("http://") || h.starts_with("https://") {
                            let h = h.replace("&amp;", "&").replace('&', "&amp;").replace('"', "%22").replace('<', "%3C").replace('>', "%3E");
                            self.out.push_str(&format!("<a href=\"{}\">", h));
                            self.stack.push("a".to_string());
                            return;
                        }
                    }
                    if let Some(i) = own {
                        self.out.push_str(&format!("<a id=\"{}\"></a>", i));
                    }
                }
            }
        } else if self.allowed(tag) {
            let ida = if self.rich {
                match a.get("id").and_then(|i| safe_id(i)) {
                    Some(i) => format!(" id=\"{}\"", i),
                    None => String::new(),
                }
            } else {
                String::new()
            };
            let mut cls = "";
            if self.rich {
                if let Some(c) = a.get("class") {
                    for x in c.split_whitespace() {
                        if x == "ctr" && tag == "p" {
                            cls = " class=\"ctr\"";
                            break;
                        }
                        if x == "cap" && tag == "p" {
                            cls = " class=\"cap\"";
                            break;
                        }
                        if x == "sc" && tag == "span" {
                            cls = " class=\"sc\"";
                            break;
                        }
                    }
                }
            }
            let mut extra = String::new();
            if self.rich && (tag == "td" || tag == "th") {
                for k in ["colspan", "rowspan"] {
                    if let Some(v) = a.get(k) {
                        if !v.is_empty() && v.len() <= 2 && v.chars().all(|c| c.is_ascii_digit()) {
                            extra.push_str(&format!(" {}=\"{}\"", k, v));
                        }
                    }
                }
            }
            self.out.push_str(&format!("<{}{}{}{}>", tag, ida, cls, extra));
            self.stack.push(tag.to_string());
        }
    }

    fn end(&mut self, tag: &str) {
        if self.doc && self.skip_tag.is_none() && (DOC_BLOCK.contains(&tag) || (ALLOWED.contains(&tag) && !is_inline(tag))) {
            self.close_implicit();
        }
        if let Some(st) = self.skip_tag.clone() {
            if st == tag {
                self.skip_depth -= 1;
                if self.skip_depth == 0 {
                    self.skip_tag = None;
                }
            }
            return;
        }
        if (self.allowed(tag) || (self.rich && tag == "a")) && self.stack.iter().any(|x| x == tag) {
            while let Some(t) = self.stack.pop() {
                self.out.push_str(&format!("</{}>", t));
                if t == tag {
                    break;
                }
            }
        }
    }

    fn result(mut self) -> String {
        self.close_implicit();
        while let Some(t) = self.stack.pop() {
            self.out.push_str(&format!("</{}>", t));
        }
        self.out
    }
}

fn clean_html(raw: &str, map: &HashMap<String, String>) -> String {
    clean_html_mode(raw, map, false)
}

/// Seperti [clean_html] untuk isi halaman web: tautan internal dan id dipertahankan (rujukan catatan kaki, daftar isi).
fn clean_html_rich(raw: &str, map: &HashMap<String, String>) -> String {
    let mut c = Clean { out: String::new(), stack: Vec::new(), map, skip_tag: None, skip_depth: 0, doc: false, implicit: false, base: 0, rich: true };
    for t in tokenize(raw) {
        match t {
            Tok::Text(d) => {
                if c.skip_tag.is_none() {
                    c.text(&d);
                }
            }
            Tok::Start(tag, a) => c.start(&tag, &a),
            Tok::StartEnd(tag, a) => {
                if c.skip_tag.is_none() && !is_komentar(&a) {
                    c.start(&tag, &a);
                }
            }
            Tok::End(tag) => c.end(&tag),
        }
    }
    c.result()
}

/// Teks polos dari potongan HTML (tag dibuang, entitas diurai, spasi dirapikan).
fn plain_text(html: &str) -> String {
    let mut o = String::with_capacity(html.len());
    let mut in_tag = false;
    for c in html.chars() {
        match c {
            '<' => {
                in_tag = true;
                o.push(' ');
            }
            '>' => in_tag = false,
            _ => {
                if !in_tag {
                    o.push(c);
                }
            }
        }
    }
    unescape_html(&o).split_whitespace().collect::<Vec<&str>>().join(" ")
}

struct Head {
    level: u8,
    id: String,
    text: String,
    start: usize,
    end: usize,
}

/// Pecah isi satu halaman menjadi bab menurut judul (h1-h3). Hanya bila meyakinkan: minimal 3 bagian berisi dan bagian bertengah
/// sedikitnya 400 huruf; kalau tidak, hasilnya kosong (tetap satu bab). Teks sebelum judul pertama jadi bab sendiri bila cukup panjang (>= 60 huruf).
pub fn split_chapters(book_title: &str, raw: &str) -> Vec<(String, String)> {
    let re = match Regex::new(r#"(?s)<h([1-6])(?: id="([^"]*)")?>(.*?)</h[1-6]>"#) {
        Ok(r) => r,
        Err(_) => return Vec::new(),
    };
    let mut heads: Vec<Head> = Vec::new();
    for c in re.captures_iter(raw) {
        let m = match c.get(0) {
            Some(m) => m,
            None => continue,
        };
        heads.push(Head {
            level: c[1].parse().unwrap_or(0),
            id: c.get(2).map(|x| x.as_str().to_string()).unwrap_or_default(),
            text: plain_text(&c[3]),
            start: m.start(),
            end: m.end(),
        });
    }
    let lvl = match (1u8..=3).find(|l| heads.iter().filter(|h| h.level == *l).count() >= 3) {
        Some(l) => l,
        None => return Vec::new(),
    };
    let marks: Vec<&Head> = heads.iter().filter(|h| h.level == lvl).collect();
    let mut secs: Vec<(String, String)> = Vec::new();
    let mut lens: Vec<usize> = Vec::new();
    for (k, h) in marks.iter().enumerate() {
        let end = if k + 1 < marks.len() { marks[k + 1].start } else { raw.len() };
        let mut body = raw[h.end..end].to_string();
        while body.trim_end().ends_with("<hr/>") {
            let t = body.trim_end().trim_end_matches("<hr/>").to_string();
            body = t;   // pemisah adegan di ujung bab tidak perlu
        }
        let len = plain_text(&body).chars().count();
        if len == 0 {
            continue; // judul tanpa isi (mis. nama bagian) dilewati
        }
        let title = if h.text.is_empty() { format!("Bagian {}", secs.len() + 1) } else { h.text.chars().take(120).collect::<String>() };
        if let Some(i) = safe_id(&h.id) {
            body = format!("<a id=\"{}\"></a>{}", i, body); // tautan daftar isi ke judul ini tetap berfungsi
        }
        lens.push(len);
        secs.push((title, body));
    }
    if secs.len() < 3 {
        return Vec::new();
    }
    let mut sorted = lens.clone();
    sorted.sort();
    if sorted[sorted.len() / 2] < 400 {
        return Vec::new();
    }
    let pre = &raw[..marks[0].start];
    if plain_text(pre).chars().count() >= 60 {
        secs.insert(0, (book_title.to_string(), pre.to_string()));
    }
    secs
}

/// Tambahkan isi halaman web sebagai satu bab, atau beberapa bab bila judul-judulnya jelas (lihat [split_chapters]).
/// Mengembalikan jumlah bab yang ditambahkan.
pub fn add_chapters_auto(title: &str, raw: &str) -> usize {
    if let Ok(mut g) = WP.lock() {
        if let Some(w) = g.as_mut() {
            let parts = split_chapters(title, raw);
            if parts.is_empty() {
                let body = clean_html_rich(raw, &w.map);
                w.chapters.push((title.to_string(), body));
                return 1;
            }
            let n = parts.len();
            for (t, h) in parts {
                let body = clean_html_rich(&h, &w.map);
                w.chapters.push((t, body));
            }
            return n;
        }
    }
    0
}

/// Tautan internal "#id" antarbab: diarahkan ke berkas bab yang memuat id itu; yang tujuannya tidak ada dibuang (isi tautan tetap).
fn rewrite_links(bodies: &[String]) -> Vec<String> {
    if !bodies.iter().any(|b| b.contains("<a href=\"#")) {
        return bodies.to_vec();
    }
    let id_re = match Regex::new(r#"\bid="([^"]+)""#) {
        Ok(r) => r,
        Err(_) => return bodies.to_vec(),
    };
    let a_re = match Regex::new(r##"<a href="#([^"]+)"([^>]*)>([\s\S]*?)</a>"##) {
        Ok(r) => r,
        Err(_) => return bodies.to_vec(),
    };
    let mut owner: HashMap<String, usize> = HashMap::new();
    for (k, b) in bodies.iter().enumerate() {
        for c in id_re.captures_iter(b) {
            owner.entry(c[1].to_string()).or_insert(k);
        }
    }
    bodies
        .iter()
        .enumerate()
        .map(|(k, b)| {
            if !b.contains("<a href=\"#") {
                return b.clone();
            }
            a_re.replace_all(b, |c: &regex::Captures| match owner.get(&c[1]) {
                Some(&j) if j == k => c[0].to_string(),
                Some(&j) => format!("<a href=\"ch{:04}.xhtml#{}\"{}>{}</a>", j + 1, &c[1], &c[2], &c[3]),
                None => c[3].to_string(),
            })
            .into_owned()
        })
        .collect()
}

/// [doc] = true untuk file yang dibuka dari penyimpanan (html/mht/txt): teks tanpa pembungkus jadi paragraf, menu/footer/iklan dibuang,
/// spasi dirapikan, paragraf kosong dihapus. Mode unduhan Wattpad (false) tidak berubah.
fn clean_html_mode(raw: &str, map: &HashMap<String, String>, doc: bool) -> String {
    let mut c = Clean { out: String::new(), stack: Vec::new(), map, skip_tag: None, skip_depth: 0, doc, implicit: false, base: 0, rich: false };
    for t in tokenize(raw) {
        match t {
            Tok::Text(d) => {
                if c.skip_tag.is_none() {
                    c.text(&d);
                }
            }
            Tok::Start(tag, a) => c.start(&tag, &a),
            Tok::StartEnd(tag, a) => {
                if c.skip_tag.is_none() && !is_komentar(&a) && !(doc && DOC_SKIP.contains(&tag.as_str())) {
                    c.start(&tag, &a);
                }
            }
            Tok::End(tag) => c.end(&tag),
        }
    }
    let out = c.result();
    if doc {
        let mut o = out;
        if let Ok(re) = Regex::new(r"<p>(?:[\s\x{00A0}]|<br/>)*</p>") {
            o = re.replace_all(&o, "").into_owned();
        }
        o
    } else {
        out
    }
}

pub fn add_chapter(title: &str, raw: &str) {
    if let Ok(mut g) = WP.lock() {
        if let Some(w) = g.as_mut() {
            let body = clean_html(raw, &w.map);
            w.chapters.push((title.to_string(), body));
        }
    }
}

/// Seperti [add_chapter], untuk isi file dokumen (html/mht/txt): lihat [clean_html_mode].
pub fn add_chapter_doc(title: &str, raw: &str) {
    if let Ok(mut g) = WP.lock() {
        if let Some(w) = g.as_mut() {
            let body = clean_html_mode(raw, &w.map, true);
            w.chapters.push((title.to_string(), body));
        }
    }
}

pub fn add_chapter_failed(title: &str) {
    if let Ok(mut g) = WP.lock() {
        if let Some(w) = g.as_mut() {
            w.chapters.push((title.to_string(), "<p><i>(Bab ini gagal diunduh / terkunci.)</i></p>".to_string()));
        }
    }
}

// ------------------------------------------------------------------ pembuat EPUB (tata letak sama dengan K.buildEpub)

fn xhtml(title: &str, body: &str, lang: &str) -> String {
    xhtml_typed(title, body, lang, "")
}

/// Seperti [xhtml] dengan atribut epub:type pada <body> (bagian buku: sampul, bab, catatan, daftar pustaka, ...).
fn xhtml_typed(title: &str, body: &str, lang: &str, etype: &str) -> String {
    let b = if etype.is_empty() { "<body>".to_string() } else { format!("<body epub:type=\"{}\">", etype) };
    format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"{}\"><head><meta charset=\"utf-8\"/><title>{}</title><link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head>{}{}</body></html>",
        lang,
        esc_text(title),
        b,
        body
    )
}

/// Subjudul (h3/h4) di dalam sebuah bab: tiap subjudul diberi id (bila belum ada) supaya bisa jadi anak entri daftar isi bab itu.
/// Hasil: isi bab dengan id, dan daftar (id, judul).
fn sub_heads(body: &str, ch: usize) -> (String, Vec<(String, String)>) {
    let re = Regex::new(r"(?is)<h([34])\b([^>]*)>(.*?)</h[34]>").unwrap();
    let id_re = Regex::new(r#"(?i)\bid\s*=\s*["']([^"']+)["']"#).unwrap();
    let mut subs: Vec<(String, String)> = Vec::new();
    let mut n = 0usize;
    let out = re
        .replace_all(body, |c: &regex::Captures| {
            let title = plain_text(&c[3]).trim().to_string();
            if title.is_empty() {
                return c[0].to_string();
            }
            n += 1;
            let attrs = c[2].to_string();
            let (id, attrs2) = match id_re.captures(&attrs) {
                Some(m) => (m[1].to_string(), attrs.clone()),
                None => {
                    let i = format!("sec{}_{}", ch, n);
                    (i.clone(), format!("{} id=\"{}\"", attrs, i))
                }
            };
            subs.push((id, title));
            format!("<h{}{}>{}</h{}>", &c[1], attrs2, &c[3], &c[1])
        })
        .into_owned();
    (out, subs)
}

/// Jenis bagian buku (epub:type) dari judul bab: bagian depan, isi, atau belakang (catatan, daftar pustaka, kolofon, ...).
fn part_type(title: &str) -> &'static str {
    let t = title.trim().to_lowercase();
    let t = t.trim_end_matches('.');
    let is = |ks: &[&str]| ks.iter().any(|k| t == *k);
    if is(&["colophon", "kolofon"]) {
        "backmatter colophon"
    } else if is(&["imprint", "license", "licence", "lisensi"]) {
        "backmatter imprint"
    } else if is(&["copyright", "hak cipta"]) {
        "frontmatter copyright-page"
    } else if is(&["endnotes", "notes", "footnotes", "catatan", "catatan akhir", "catatan kaki"]) {
        "backmatter endnotes"
    } else if is(&["bibliography", "references", "works cited", "daftar pustaka", "pustaka", "referensi"]) {
        "backmatter bibliography"
    } else if is(&["glossary", "glosarium"]) {
        "backmatter glossary"
    } else if is(&["index", "indeks"]) {
        "backmatter index"
    } else if t.starts_with("appendix") || t.starts_with("lampiran") {
        "backmatter appendix"
    } else if is(&["dedication", "persembahan"]) {
        "frontmatter dedication"
    } else if is(&["epigraph", "epigraf"]) {
        "frontmatter epigraph"
    } else if is(&["foreword", "kata pengantar", "pengantar"]) {
        "frontmatter foreword"
    } else if is(&["preface", "prakata", "kata sambutan"]) {
        "frontmatter preface"
    } else if is(&["introduction", "pendahuluan"]) {
        "bodymatter introduction"
    } else if is(&["prologue", "prolog"]) {
        "bodymatter prologue"
    } else if is(&["epilogue", "epilog"]) {
        "bodymatter epilogue"
    } else {
        "bodymatter chapter"
    }
}

fn uuid() -> String {
    let mut h: u128 = 0x6c62272e07bb014262b821756295c58d;
    for b in iso_now().bytes().chain(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.subsec_nanos().to_string()).unwrap_or_default().bytes()) {
        h ^= b as u128;
        h = h.wrapping_mul(0x0000000001000000000000000000013b);
    }
    let x = format!("{:032x}", h);
    format!("{}-{}-4{}-a{}-{}", &x[0..8], &x[8..12], &x[13..16], &x[17..20], &x[20..32])
}

pub fn build(title: &str, author: &str, desc: &str, cover_url: &str, story_url: &str) -> Result<Vec<u8>, String> {
    let g = WP.lock().map_err(|e| e.to_string())?;
    let w = g.as_ref().ok_or("belum ada unduhan")?;
    let lang = if w.lang.is_empty() { "id" } else { w.lang.as_str() };
    let uid = format!("urn:uuid:{}", uuid());
    // alamat cerita asli: alamat web mana pun (Wattpad, OS77 Story, dll.); nama penulis di sampul menjadi tautan ke sana
    let story_url = story_url.trim();
    let story_url = if story_url.starts_with("https://") || story_url.starts_with("http://") { story_url } else { "" };
    let cover_name: Option<String> = if cover_url.is_empty() { None } else { w.map.get(&norm_url(cover_url)).cloned() };
    let desc_html = if desc.trim().is_empty() { String::new() } else { esc_text(desc.trim()).replace('\n', "<br/>") };

    let mut files: Vec<(String, Vec<u8>)> = Vec::new();
    let mut front = String::from("<div class=\"cover\">");
    if let Some(c) = &cover_name {
        front.push_str(&format!("<img src=\"{}\" alt=\"Sampul\"/>", c));
    }
    front.push_str(&format!("<h1>{}</h1>", esc_text(title)));
    if !author.is_empty() {
        let who = if story_url.is_empty() {
            esc_text(author)
        } else {
            format!("<a href=\"{}\" style=\"color:#3b82f6;text-decoration:underline;\">{}</a>", esc_attr(story_url), esc_text(author))
        };
        front.push_str(&format!("<p class=\"meta\">oleh {}</p>", who));
    }
    front.push_str("</div>");
    if !desc_html.is_empty() {
        front.push_str(&format!("<p>{}</p>", desc_html));
    }
    files.push(("OEBPS/front.xhtml".to_string(), xhtml_typed(title, &front, lang, "cover").into_bytes()));

    let mut ch_files: Vec<(String, String)> = Vec::new();
    let mut subs_all: Vec<Vec<(String, String)>> = Vec::new();
    let raw_bodies: Vec<String> = w.chapters.iter().map(|(_, b)| b.clone()).collect();
    let bodies = rewrite_links(&raw_bodies);
    for (k, (ct, _)) in w.chapters.iter().enumerate() {
        let (body, subs) = sub_heads(&bodies[k], k + 1);
        let fn_ = format!("ch{:04}.xhtml", k + 1);
        ch_files.push((fn_.clone(), ct.clone()));
        subs_all.push(subs);
        files.push((format!("OEBPS/{}", fn_), xhtml_typed(ct, &format!("<h2>{}</h2>{}", esc_text(ct), body), lang, part_type(ct)).into_bytes()));
    }
    // daftar isi bersarang: subjudul tiap bab menjadi anak entri babnya (diberi kelas fv-sub supaya daftar isi di aplikasi tetap per bab)
    let nav_li: String = ch_files
        .iter()
        .enumerate()
        .map(|(k, (f, t))| {
            if subs_all[k].is_empty() {
                format!("<li><a href=\"{}\">{}</a></li>", f, esc_text(t))
            } else {
                let inner: String = subs_all[k]
                    .iter()
                    .map(|(id, st)| format!("<li><a class=\"fv-sub\" href=\"{}#{}\">{}</a></li>", f, id, esc_text(st)))
                    .collect();
                format!("<li><a href=\"{}\">{}</a><ol>{}</ol></li>", f, esc_text(t), inner)
            }
        })
        .collect();
    let first_ch = ch_files.first().map(|(f, _)| f.clone()).unwrap_or_else(|| "front.xhtml".to_string());
    let nav = format!(
        "<nav epub:type=\"toc\" id=\"toc\"><h1>Daftar Isi</h1><ol><li><a href=\"front.xhtml\">Sampul</a></li>{}</ol></nav><nav epub:type=\"landmarks\" hidden=\"hidden\"><h2>Landmarks</h2><ol><li><a epub:type=\"cover\" href=\"front.xhtml\">Sampul</a></li><li><a epub:type=\"bodymatter\" href=\"{}\">Mulai membaca</a></li></ol></nav>",
        nav_li, first_ch
    );
    files.push(("OEBPS/nav.xhtml".to_string(), xhtml("Daftar Isi", &nav, lang).into_bytes()));

    let mut navpoints = String::new();
    let mut ord = 1usize;
    navpoints.push_str(&format!("<navPoint id=\"n{0}\" playOrder=\"{0}\"><navLabel><text>Sampul</text></navLabel><content src=\"front.xhtml\"/></navPoint>", ord));
    for (k, (f, t)) in ch_files.iter().enumerate() {
        ord += 1;
        navpoints.push_str(&format!(
            "<navPoint id=\"n{0}\" playOrder=\"{0}\"><navLabel><text>{1}</text></navLabel><content src=\"{2}\"/>",
            ord,
            esc_text(t),
            f
        ));
        for (id, st) in &subs_all[k] {
            ord += 1;
            navpoints.push_str(&format!(
                "<navPoint id=\"n{0}\" playOrder=\"{0}\" class=\"fv-sub\"><navLabel><text>{1}</text></navLabel><content src=\"{2}#{3}\"/></navPoint>",
                ord,
                esc_text(st),
                f,
                id
            ));
        }
        navpoints.push_str("</navPoint>");
    }
    let ncx = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head><meta name=\"dtb:uid\" content=\"{}\"/></head><docTitle><text>{}</text></docTitle><navMap>{}</navMap></ncx>",
        uid,
        esc_text(title),
        navpoints
    );
    files.push(("OEBPS/toc.ncx".to_string(), ncx.into_bytes()));
    files.push(("OEBPS/style.css".to_string(), BOOK_CSS.as_bytes().to_vec()));

    // gambar yang benar-benar dipakai
    let src_re = Regex::new(r#"src="(images/[^"]+)""#).unwrap();
    let mut used: Vec<String> = Vec::new();
    for (_, body) in &w.chapters {
        for m in src_re.captures_iter(body) {
            used.push(m[1].to_string());
        }
    }
    let mut manifest_imgs = String::new();
    let mut cover_id = String::new();
    let mut k = 0usize;
    for (name, data, mime) in &w.images {
        if Some(name) != cover_name.as_ref() && !used.contains(name) {
            continue;
        }
        k += 1;
        files.push((format!("OEBPS/{}", name), data.clone()));
        let mut props = String::new();
        if Some(name) == cover_name.as_ref() {
            props = " properties=\"cover-image\"".to_string();
            cover_id = format!("img{}", k);
        }
        manifest_imgs.push_str(&format!("<item id=\"img{}\" href=\"{}\" media-type=\"{}\"{}/>", k, name, mime, props));
    }

    let mut manifest = String::from(
        "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/><item id=\"css\" href=\"style.css\" media-type=\"text/css\"/><item id=\"front\" href=\"front.xhtml\" media-type=\"application/xhtml+xml\"/>",
    );
    for (k, (f, _)) in ch_files.iter().enumerate() {
        manifest.push_str(&format!("<item id=\"c{}\" href=\"{}\" media-type=\"application/xhtml+xml\"/>", k + 1, f));
    }
    manifest.push_str(&manifest_imgs);
    let mut spine = String::from("<itemref idref=\"front\"/>");
    for k in 0..ch_files.len() {
        spine.push_str(&format!("<itemref idref=\"c{}\"/>", k + 1));
    }
    let cover_meta = if cover_id.is_empty() { String::new() } else { format!("<meta name=\"cover\" content=\"{}\"/>", cover_id) };
    let creator = if author.is_empty() { String::new() } else { format!("<dc:creator>{}</dc:creator>", esc_text(author)) };
    let creator = if story_url.is_empty() { creator } else { format!("{}<dc:source>{}</dc:source>", creator, esc_text(story_url)) };
    let mut creator = creator;
    if !w.publisher.is_empty() {
        creator.push_str(&format!("<dc:publisher>{}</dc:publisher>", esc_text(&w.publisher)));
    }
    if !w.date.is_empty() {
        creator.push_str(&format!("<dc:date>{}</dc:date>", esc_text(&w.date)));
    }
    if !desc.trim().is_empty() {
        creator.push_str(&format!("<dc:description>{}</dc:description>", esc_text(desc.trim())));
    }
    let opf = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bid\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"bid\">{}</dc:identifier><dc:title>{}</dc:title>{}<dc:language>{}</dc:language><meta property=\"dcterms:modified\">{}</meta>{}</metadata><manifest>{}</manifest><spine toc=\"ncx\">{}</spine></package>",
        uid,
        esc_text(title),
        creator,
        lang,
        iso_now(),
        cover_meta,
        manifest,
        spine
    );
    files.push(("OEBPS/content.opf".to_string(), opf.into_bytes()));

    let container = "<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>";
    let mut out = Cursor::new(Vec::new());
    {
        let mut z = zip::ZipWriter::new(&mut out);
        let stored = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
        let deflated = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        let mut put = |name: &str, data: &[u8], o: SimpleFileOptions| -> Result<(), String> {
            z.start_file(name, o).map_err(|e| e.to_string())?;
            z.write_all(data).map_err(|e| e.to_string())
        };
        put("mimetype", b"application/epub+zip", stored)?;
        put("META-INF/container.xml", container.as_bytes(), deflated)?;
        for (p, d) in &files {
            put(p, d, deflated)?;
        }
        z.finish().map_err(|e| e.to_string())?;
    }
    Ok(out.into_inner())
}

#[cfg(test)]
mod doc_mode_tests {
    use super::*;

    fn doc(h: &str) -> String {
        clean_html_mode(h, &HashMap::new(), true)
    }

    #[test]
    fn bare_text_in_divs_becomes_paragraphs() {
        let o = doc("<div>Satu\n   baris</div><div>Dua <b>tebal</b></div>");
        assert_eq!(o, "<p>Satu baris</p><p>Dua <b>tebal</b></p>");
    }

    #[test]
    fn br_in_bare_text_splits_paragraphs() {
        assert_eq!(doc("<div>A<br><br>B</div>"), "<p>A</p><p>B</p>");
    }

    #[test]
    fn menus_and_empty_paragraphs_are_dropped() {
        let o = doc("<nav>Menu</nav><p>&nbsp;</p><p>Isi</p><footer>Hak cipta</footer>");
        assert_eq!(o, "<p>Isi</p>");
    }

    #[test]
    fn unclosed_paragraphs_stay_well_formed() {
        assert_eq!(doc("<p>a<p>b"), "<p>a</p><p>b</p>");
    }

    #[test]
    fn download_mode_is_unchanged() {
        assert_eq!(clean_html("<div>x</div><p>y</p>", &HashMap::new()), "x<p>y</p>");
    }
}

#[cfg(test)]
mod rich_tests {
    use super::*;

    fn section(title: &str, n: usize) -> String {
        format!("<h2>{}</h2>\n<p>{}</p>\n", title, "Kalimat isi bab yang cukup panjang. ".repeat(n))
    }

    #[test]
    fn split_by_headings() {
        let raw = format!("<p>Judul Buku</p>\n{}{}{}{}", section("Bab Satu", 20), section("Bab Dua", 20), section("Bab Tiga", 20), section("Bab Empat", 20));
        let parts = split_chapters("Judul Buku", &raw);
        let titles: Vec<&str> = parts.iter().map(|p| p.0.as_str()).collect();
        assert_eq!(titles, vec!["Bab Satu", "Bab Dua", "Bab Tiga", "Bab Empat"]);
        assert!(!parts[0].1.contains("<h2>"));
    }

    #[test]
    fn long_preamble_becomes_first_chapter() {
        let pre = format!("<p>{}</p>\n", "Pengantar panjang sebelum bab pertama. ".repeat(3));
        let raw = format!("{}{}{}{}", pre, section("A", 20), section("B", 20), section("C", 20));
        let parts = split_chapters("Buku", &raw);
        assert_eq!(parts.len(), 4);
        assert_eq!(parts[0].0, "Buku");
    }

    #[test]
    fn no_split_when_few_or_short() {
        assert!(split_chapters("T", &format!("{}{}", section("A", 20), section("B", 20))).is_empty());
        let short = "<h2>A</h2><p>singkat</p><h2>B</h2><p>singkat</p><h2>C</h2><p>singkat</p>";
        assert!(split_chapters("T", short).is_empty());
        assert!(split_chapters("T", "<p>tanpa judul sama sekali</p>").is_empty());
    }

    #[test]
    fn heading_id_and_entities() {
        let raw = format!("<h2 id=\"bab-1\">Tom &amp; Jerry</h2><p>{}</p>{}{}", "x".repeat(500), section("B", 20), section("C", 20));
        let parts = split_chapters("T", &raw);
        assert_eq!(parts[0].0, "Tom & Jerry");
        assert!(parts[0].1.starts_with("<a id=\"bab-1\"></a>"));
    }

    #[test]
    fn links_between_chapters() {
        let bodies = vec![
            "<p>Teks<sup><a href=\"#note-1\" id=\"noteref-1\">1</a></sup> dan <a href=\"#hilang\">tautan mati</a>.</p>".to_string(),
            "<ol><li id=\"note-1\"><p>Catatan <a href=\"#noteref-1\">\u{21a9}</a></p></li></ol>".to_string(),
        ];
        let out = rewrite_links(&bodies);
        assert!(out[0].contains("<a href=\"ch0002.xhtml#note-1\" id=\"noteref-1\">1</a>"));
        assert!(out[0].contains("dan tautan mati."));
        assert!(!out[0].contains("hilang"));
        assert!(out[1].contains("<a href=\"ch0001.xhtml#noteref-1\">\u{21a9}</a>"));
    }

    #[test]
    fn links_in_same_chapter_stay_local() {
        let bodies = vec!["<p id=\"x\">a</p><p><a href=\"#x\">ke atas</a></p>".to_string()];
        let out = rewrite_links(&bodies);
        assert!(out[0].contains("<a href=\"#x\">ke atas</a>"));
    }

    #[test]
    fn rich_cleaner_keeps_internal_links_and_ids() {
        let map: HashMap<String, String> = HashMap::new();
        let raw = "<p id=\"p1\">Isi <sup><a href=\"#note-1\" id=\"noteref-1\">1</a></sup> dan <a href=\"https://contoh.org/x\">luar</a></p><blockquote><p>Kutipan</p></blockquote><ol><li id=\"note-1\"><p>Catatan</p></li></ol>";
        let rich = clean_html_rich(raw, &map);
        assert!(rich.contains("<p id=\"p1\">"));
        assert!(rich.contains("<sup><a href=\"#note-1\" id=\"noteref-1\">1</a></sup>"));
        assert!(rich.contains(" dan luar</p>"));
        assert!(!rich.contains("contoh.org"));
        assert!(rich.contains("<blockquote><p>Kutipan</p></blockquote>"));
        assert!(rich.contains("<li id=\"note-1\"><p>Catatan</p></li>"));
        let plain = clean_html(raw, &map);
        assert!(!plain.contains("<a "));
        assert!(!plain.contains("id="));
    }

    #[test]
    fn rich_cleaner_keeps_tables_pre_rules_captions_and_alt() {
        let mut map: HashMap<String, String> = HashMap::new();
        map.insert("http://x.org/a.png".to_string(), "images/img0001.png".to_string());
        let raw = "<table><tr><td><p>x</p></td></tr></table><pre>a\nb</pre><p>A<span class=\"sc\">b</span></p><hr/><p class=\"cap\">c</p><img src=\"http://x.org/a.png\" alt=\"Logo\"/>";
        let out = clean_html_rich(raw, &map);
        assert!(out.contains("<table><tr><td><p>x</p></td></tr></table>"));
        assert!(out.contains("<pre>a\nb</pre>"));
        assert!(out.contains("<span class=\"sc\">b</span>"));
        assert!(out.contains("<hr/>"));
        assert!(out.contains("<p class=\"cap\">c</p>"));
        assert!(out.contains("alt=\"Logo\""));
        let plain = clean_html("<table><tr><td>x</td></tr></table>", &HashMap::new());
        assert!(!plain.contains("<table>"));
    }

    #[test]
    fn colspan_and_rowspan_are_kept_in_rich_cells() {
        let o = clean_html_rich("<table><tr><td colspan=\"2\" rowspan=\"3\" onclick=\"x\">a</td></tr></table>", &HashMap::new());
        assert!(o.contains("<td colspan=\"2\" rowspan=\"3\">a</td>"));
    }

    #[test]
    fn sub_headings_get_ids_for_nested_toc() {
        let (b, subs) = sub_heads("<p>x</p><h3>Satu</h3><h4 id=\"k\">Dua</h4><h3></h3>", 2);
        assert_eq!(subs.len(), 2);
        assert_eq!(subs[0], ("sec2_1".to_string(), "Satu".to_string()));
        assert_eq!(subs[1], ("k".to_string(), "Dua".to_string()));
        assert!(b.contains("<h3 id=\"sec2_1\">Satu</h3>"));
        assert!(b.contains("<h3></h3>"));
    }

    #[test]
    fn part_types_from_titles() {
        assert_eq!(part_type("Colophon"), "backmatter colophon");
        assert_eq!(part_type("Endnotes"), "backmatter endnotes");
        assert_eq!(part_type("Daftar Pustaka"), "backmatter bibliography");
        assert_eq!(part_type("Bab 1"), "bodymatter chapter");
        let x = xhtml_typed("T", "<p>a</p>", "id", "bodymatter chapter");
        assert!(x.contains("<body epub:type=\"bodymatter chapter\"><p>a</p></body>"));
        assert!(xhtml("T", "<p>a</p>", "id").contains("<body><p>a</p></body>"));
    }

    #[test]
    fn rich_cleaner_keeps_ctr_class_and_marked_external_links() {
        let map = HashMap::new();
        let raw = "<p class=\"ctr\">A <a href=\"https://x.org/a?b=1&amp;c=2\" class=\"ext\">X</a></p><p>B <a href=\"https://y.org\">Y</a></p>";
        let out = clean_html_rich(raw, &map);
        assert!(out.contains("<p class=\"ctr\">A <a href=\"https://x.org/a?b=1&amp;c=2\">X</a></p>"));
        assert!(out.contains("<p>B Y</p>"));
    }
}
