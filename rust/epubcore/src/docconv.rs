//! Baca txt, html/htm, dan mht/mhtml: file diubah jadi EPUB sementara (satu atau beberapa bab, gambar tertanam) supaya bisa dibuka
//! oleh mesin baca EPUB yang sama. Hasilnya hanya untuk dibaca; berkas aslinya tidak pernah ditulis ulang.

use std::collections::HashMap;

use regex::Regex;

use crate::util::{b64_decode, qp_decode, strip_tags};
use crate::wattpad;

fn latin1(b: &[u8]) -> String {
    b.iter().map(|&x| cp1252(x)).collect()
}

/// windows-1252: tanda baca yang umum di 0x80-0x9F, selebihnya sama dengan latin1.
fn cp1252(b: u8) -> char {
    match b {
        0x80 => '€',
        0x85 => '…',
        0x91 => '\u{2018}',
        0x92 => '\u{2019}',
        0x93 => '\u{201C}',
        0x94 => '\u{201D}',
        0x95 => '•',
        0x96 => '–',
        0x97 => '—',
        _ => b as char,
    }
}

fn unlatin1(s: &str) -> Vec<u8> {
    s.chars().map(|c| c as u32 as u8).collect()
}

fn decode_text(b: &[u8], charset: &str) -> String {
    let cs = charset.trim().trim_matches('"').to_lowercase();
    if matches!(cs.as_str(), "iso-8859-1" | "latin1" | "windows-1252" | "us-ascii" | "ascii" | "iso-8859-15") {
        return latin1(b);
    }
    match std::str::from_utf8(b) {
        Ok(s) => s.trim_start_matches('\u{feff}').to_string(),
        Err(_) => {
            if cs.is_empty() {
                latin1(b)
            } else {
                String::from_utf8_lossy(b).to_string()
            }
        }
    }
}

fn esc(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<&str>>().join(" ")
}

// ---------------------------------------------------------------- teks polos

const CHUNK: usize = 30_000;

fn is_heading(p: &str) -> bool {
    match Regex::new(r"(?i)^\s*(bab|chapter|bagian|part|prolog|epilog|prologue|epilogue)\b[^\n]{0,70}$") {
        Ok(re) => p.chars().count() <= 90 && re.is_match(p),
        Err(_) => false,
    }
}

/// Paragraf dari teks polos: bila ada baris kosong sebagai pemisah, baris yang bersambung digabung; kalau tidak, satu baris = satu paragraf.
fn paragraphs(text: &str) -> Vec<String> {
    let norm = text.replace("\r\n", "\n").replace('\r', "\n");
    let total = norm.lines().count().max(1);
    let blanks = norm.lines().filter(|l| l.trim().is_empty()).count();
    let mut out: Vec<String> = Vec::new();
    if blanks * 100 / total > 15 {
        let mut cur: Vec<&str> = Vec::new();
        for l in norm.lines() {
            if l.trim().is_empty() {
                if !cur.is_empty() {
                    out.push(squash(&cur.join(" ")));
                    cur.clear();
                }
            } else {
                cur.push(l.trim());
            }
        }
        if !cur.is_empty() {
            out.push(squash(&cur.join(" ")));
        }
    } else {
        for l in norm.lines() {
            let t = squash(l);
            if !t.is_empty() {
                out.push(t);
            }
        }
    }
    out
}

/// Bab dari teks polos: judul seperti "Bab 1"/"Chapter 2" memulai bab baru; bab yang terlalu panjang dipotong tiap ±30 ribu huruf.
pub fn text_chapters(text: &str, title: &str) -> Vec<(String, String)> {
    let mut chapters: Vec<(String, String)> = Vec::new();
    let mut cur = String::new();
    let mut cur_len = 0usize;
    let mut cur_title = String::new();
    let mut seq = 1usize;
    for p in paragraphs(text).into_iter() {
        let head = is_heading(&p);
        if (head && cur_len > 0) || (!head && cur_len + p.len() > CHUNK && cur_len > 0) {
            let t = if cur_title.is_empty() { format!("Bagian {}", seq) } else { cur_title.clone() };
            chapters.push((t, std::mem::take(&mut cur)));
            seq += 1;
            cur_len = 0;
            cur_title.clear();
        }
        if head && cur_len == 0 && cur_title.is_empty() {
            cur_title = p.clone();
            continue;
        }
        cur.push_str(&format!("<p>{}</p>", esc(&p)));
        cur_len += p.len();
    }
    if cur_len > 0 {
        let t = if cur_title.is_empty() { format!("Bagian {}", seq) } else { cur_title };
        chapters.push((t, cur));
    }
    if chapters.len() == 1 && chapters[0].0.starts_with("Bagian") {
        chapters[0].0 = title.to_string();
    }
    chapters
}

// ---------------------------------------------------------------- gambar

struct Imgs {
    /// gambar dari bagian MIME: kunci (cid:xxx, alamat, nama berkas) -> (data, mime)
    parts: HashMap<String, (Vec<u8>, String)>,
    /// sumber asli -> alamat sintetis yang sudah didaftarkan
    done: HashMap<String, String>,
    n: usize,
}

impl Imgs {
    fn new() -> Imgs {
        Imgs { parts: HashMap::new(), done: HashMap::new(), n: 0 }
    }

    fn register(&mut self, key: &str, data: Vec<u8>, mime: &str) -> Option<String> {
        if let Some(u) = self.done.get(key) {
            return Some(u.clone());
        }
        if data.is_empty() {
            return None;
        }
        self.n += 1;
        let url = format!("https://doc.local/img{}", self.n);
        wattpad::add_image(&url, data, mime)?;
        self.done.insert(key.to_string(), url.clone());
        Some(url)
    }

    fn resolve(&mut self, src: &str) -> String {
        if let Some(rest) = src.strip_prefix("data:") {
            let (meta, payload) = match rest.split_once(',') {
                Some(x) => x,
                None => return src.to_string(),
            };
            if !meta.to_lowercase().contains("base64") {
                return src.to_string();
            }
            let mime = meta.split(';').next().unwrap_or("image/jpeg").to_string();
            let key = format!("data:{}", payload.chars().take(64).collect::<String>());
            return match self.register(&key, b64_decode(payload), &mime) {
                Some(u) => u,
                None => src.to_string(),
            };
        }
        let base = src.split(|c: char| c == '?' || c == '#').next().unwrap_or("");
        let name = base.rsplit('/').next().unwrap_or("");
        let candidates = [src.to_string(), base.to_string(), name.to_string()];
        for k in candidates.iter() {
            if k.is_empty() {
                continue;
            }
            if let Some((d, m)) = self.parts.get(k).cloned() {
                if let Some(u) = self.register(k, d, &m) {
                    return u;
                }
            }
        }
        src.to_string()
    }

    /// Ganti src semua <img> dengan alamat sintetis (gambar didaftarkan ke pembuat EPUB); yang tidak ditemukan dibiarkan.
    fn rewrite(&mut self, html: &str) -> String {
        let re = match Regex::new(r#"(?is)(<img\b[^>]*?\bsrc\s*=\s*)(?:"([^"]*)"|'([^']*)')"#) {
            Ok(r) => r,
            Err(_) => return html.to_string(),
        };
        let mut out = String::with_capacity(html.len());
        let mut last = 0usize;
        for c in re.captures_iter(html) {
            let m = match c.get(0) {
                Some(m) => m,
                None => continue,
            };
            out.push_str(&html[last..m.start()]);
            let prefix = c.get(1).map(|x| x.as_str()).unwrap_or("");
            let src = c.get(2).or_else(|| c.get(3)).map(|x| x.as_str()).unwrap_or("");
            let newsrc = self.resolve(src);
            out.push_str(prefix);
            out.push('"');
            out.push_str(&newsrc);
            out.push('"');
            last = m.end();
        }
        out.push_str(&html[last..]);
        out
    }
}

// ---------------------------------------------------------------- html

/// Judul dan bab dari HTML: <head>, skrip, gaya, dan komentar dibuang; bagian besar dipecah di tiap <h1>/<h2>.
fn html_chapters(html: &str, imgs: &mut Imgs, fallback: &str) -> (String, Vec<(String, String)>) {
    let title = Regex::new(r"(?is)<title[^>]*>(.*?)</title>").ok().and_then(|re| re.captures(html).map(|c| squash(&strip_tags(&c[1])))).unwrap_or_default();
    let mut x = html.to_string();
    for pat in [r"(?is)<!--.*?-->", r"(?is)<head\b.*?</head>", r"(?is)<script\b.*?</script>", r"(?is)<style\b.*?</style>", r"(?is)<noscript\b.*?</noscript>"] {
        if let Ok(re) = Regex::new(pat) {
            x = re.replace_all(&x, "").to_string();
        }
    }
    if let Ok(re) = Regex::new(r"(?is)<body[^>]*>(.*)</body>") {
        let inner = re.captures(&x).map(|c| c[1].to_string());
        if let Some(i) = inner {
            x = i;
        }
    }
    // halaman cerita Wattpad tersimpan: hanya paragraf ceritanya, sebagai satu bab
    if let Some((part, body)) = wattpad_page(&x) {
        let t = Regex::new(r"(?i)(\s*-\s*Halaman\s+\d+)?\s*-\s*Wattpad\s*$").expect("pola regex tetap").replace(&title, "").into_owned();
        let t = if t.is_empty() { fallback.to_string() } else { t };
        let part = if part.is_empty() { t.clone() } else { part };
        let body = imgs.rewrite(&body); // <h2> judul bab ditambahkan oleh wattpad::build
        return (t, vec![(part, body)]);
    }
    x = main_region(&x);
    let x = imgs.rewrite(&x);
    let book_title = if title.is_empty() { fallback.to_string() } else { title };

    // pecah di judul bab bila isinya besar
    let mut starts: Vec<usize> = Vec::new();
    if strip_tags(&x).chars().count() > 60_000 {   // panjang teksnya, bukan panjang kode HTML
        if let Ok(re) = Regex::new(r"(?i)<h[12][\s>]") {
            starts = re.find_iter(&x).map(|m| m.start()).collect();
        }
    }
    if starts.len() < 2 {
        return (book_title.clone(), vec![(book_title, x)]);
    }
    let mut chapters: Vec<(String, String)> = Vec::new();
    if starts[0] > 0 && !strip_tags(&x[..starts[0]]).trim().is_empty() {
        chapters.push((book_title.clone(), x[..starts[0]].to_string()));
    }
    let h_re = Regex::new(r"(?is)<h[12][^>]*>(.*?)</h[12]>").ok();
    for (k, &s) in starts.iter().enumerate() {
        let e = if k + 1 < starts.len() { starts[k + 1] } else { x.len() };
        let seg = &x[s..e];
        let t = h_re.as_ref().and_then(|re| re.captures(seg).map(|c| squash(&strip_tags(&c[1])))).unwrap_or_default();
        let mut seg = seg.to_string();
        if !t.is_empty() {
            if let Some(m) = h_re.as_ref().and_then(|re| re.find(&seg)) {
                if m.start() == 0 && !m.as_str().contains("<img") {
                    seg.replace_range(m.range(), "");
                }
            }
        }
        chapters.push((if t.is_empty() { format!("Bagian {}", k + 1) } else { t }, seg));
    }
    (book_title, chapters)
}

/// Paragraf cerita Wattpad bertanda `data-p-id` (tanpa tombol komentar) dan judul bagiannya (h1, masih berupa teks HTML).
fn wattpad_page(x: &str) -> Option<(String, String)> {
    let rx = |p: &str| Regex::new(p).expect("pola regex tetap");
    let body: Vec<String> = rx(r"(?is)<p\b[^>]*\bdata-p-id=[^>]*>(.*?)</p>")
        .captures_iter(x)
        .map(|c| {
            let inner = c.get(1).map(|m| m.as_str()).unwrap_or("");
            let inner = inner.split(r#"<div class="component-wrapper""#).next().unwrap_or("");
            format!("<p>{}</p>", inner.trim())
        })
        .collect();
    if body.is_empty() {
        return None;
    }
    let part = rx(r"(?is)<h1\b[^>]*>(.*?)</h1>").captures(x).map(|c| squash(c[1].trim())).unwrap_or_default();
    Some((part, body.join("\n")))
}

/// Halaman web tersimpan memuat menu, sisi, dan footer: bila ada <article> (atau <main>) yang cukup besar, hanya itu yang dipakai.
fn main_region(x: &str) -> String {
    let low = x.to_ascii_lowercase();
    for tag in ["article", "main"] {
        let open = format!("<{}", tag);
        let close = format!("</{}>", tag);
        if let (Some(a), Some(b)) = (low.find(&open), low.rfind(&close)) {
            if b > a {
                let inner = &x[a..b + close.len()];
                if strip_tags(inner).chars().count() > 400 {
                    return inner.to_string();
                }
            }
        }
    }
    x.to_string()
}

fn meta_charset(data: &[u8]) -> String {
    let head = latin1(&data[..data.len().min(2048)]);
    Regex::new(r#"(?i)charset\s*=\s*["']?([A-Za-z0-9_-]+)"#).ok().and_then(|re| re.captures(&head).map(|c| c[1].to_string())).unwrap_or_default()
}

// ---------------------------------------------------------------- mht / mhtml (MIME)

struct Part {
    ctype: String,
    charset: String,
    location: String,
    cid: String,
    data: Vec<u8>,
}

fn split_headers(s: &str) -> (HashMap<String, String>, &str) {
    let (head, body) = if let Some(i) = s.find("\r\n\r\n") {
        (&s[..i], &s[i + 4..])
    } else if let Some(i) = s.find("\n\n") {
        (&s[..i], &s[i + 2..])
    } else {
        (s, "")
    };
    let mut map: HashMap<String, String> = HashMap::new();
    let mut last: Option<String> = None;
    for line in head.lines() {
        if line.starts_with(' ') || line.starts_with('\t') {
            if let Some(k) = &last {
                if let Some(v) = map.get_mut(k) {
                    v.push(' ');
                    v.push_str(line.trim());
                }
            }
        } else if let Some((k, v)) = line.split_once(':') {
            let key = k.trim().to_lowercase();
            map.insert(key.clone(), v.trim().to_string());
            last = Some(key);
        }
    }
    (map, body)
}

fn param(ct: &str, name: &str) -> Option<String> {
    let lower = ct.to_lowercase();
    let pat = format!("{}=", name);
    let i = lower.find(&pat)?;
    let rest = &ct[i + pat.len()..];
    if let Some(r) = rest.strip_prefix('"') {
        return r.split('"').next().map(|x| x.to_string());
    }
    Some(rest.split(|c: char| c == ';' || c.is_whitespace()).next().unwrap_or("").to_string())
}

fn walk(s: &str, parts: &mut Vec<Part>, depth: usize) {
    let (h, body) = split_headers(s);
    let ct = h.get("content-type").cloned().unwrap_or_else(|| "text/plain".to_string());
    let ctl = ct.to_lowercase();
    if ctl.starts_with("multipart/") && depth < 6 {
        if let Some(b) = param(&ct, "boundary") {
            let delim = format!("--{}", b);
            for seg in body.split(delim.as_str()).skip(1) {
                if seg.starts_with("--") {
                    continue;
                }
                let seg = seg.strip_prefix("\r\n").or_else(|| seg.strip_prefix('\n')).unwrap_or(seg);
                walk(seg, parts, depth + 1);
            }
            return;
        }
    }
    let cte = h.get("content-transfer-encoding").map(|x| x.trim().to_lowercase()).unwrap_or_default();
    let data = match cte.as_str() {
        "base64" => b64_decode(body),
        "quoted-printable" => qp_decode(body),
        _ => unlatin1(body.trim_end_matches(|c: char| c == '\r' || c == '\n')),
    };
    parts.push(Part {
        ctype: ctl.split(';').next().unwrap_or("").trim().to_string(),
        charset: param(&ct, "charset").unwrap_or_default(),
        location: h.get("content-location").cloned().unwrap_or_default(),
        cid: h.get("content-id").map(|x| x.trim().trim_matches(|c: char| c == '<' || c == '>').to_string()).unwrap_or_default(),
        data,
    });
}

fn mime_parts(data: &[u8]) -> Vec<Part> {
    let mut parts = Vec::new();
    walk(&latin1_raw(data), &mut parts, 0);
    parts
}

/// Seperti latin1 tetapi tanpa pemetaan windows-1252: tiap byte = satu karakter (supaya bisa dikembalikan persis).
fn latin1_raw(b: &[u8]) -> String {
    b.iter().map(|&x| x as char).collect()
}

fn mht_chapters(data: &[u8], imgs: &mut Imgs, fallback: &str) -> (String, Vec<(String, String)>) {
    let parts = mime_parts(data);
    for p in parts.iter() {
        if p.ctype.starts_with("image/") {
            let d = p.data.clone();
            let m = p.ctype.clone();
            if !p.cid.is_empty() {
                imgs.parts.insert(format!("cid:{}", p.cid), (d.clone(), m.clone()));
            }
            if !p.location.is_empty() {
                let loc = p.location.split(|c: char| c == '?' || c == '#').next().unwrap_or("").to_string();
                imgs.parts.insert(p.location.clone(), (d.clone(), m.clone()));
                imgs.parts.insert(loc.clone(), (d.clone(), m.clone()));
                if let Some(n) = loc.rsplit('/').next() {
                    imgs.parts.insert(n.to_string(), (d.clone(), m.clone()));
                }
            }
        }
    }
    if let Some(h) = parts.iter().find(|p| p.ctype == "text/html") {
        let html = decode_text(&h.data, &h.charset);
        return html_chapters(&html, imgs, fallback);
    }
    if let Some(t) = parts.iter().find(|p| p.ctype == "text/plain") {
        let text = decode_text(&t.data, &t.charset);
        return (fallback.to_string(), text_chapters(&text, fallback));
    }
    (fallback.to_string(), Vec::new())
}

// ---------------------------------------------------------------- FB2

/// FictionBook (XML) menjadi HTML biasa; gambar <binary> disisipkan sebagai data URI.
fn fb2_to_html(xml: &str) -> String {
    let rx = |p: &str| regex::Regex::new(p).expect("pola regex tetap");
    let mut images = std::collections::HashMap::new();
    for c in rx(r#"(?s)<binary\b([^>]*)>(.*?)</binary>"#).captures_iter(xml) {
        if let Some(id) = crate::util::attr(&c[1], "id") {
            let mime = crate::util::attr(&c[1], "content-type").unwrap_or_else(|| "image/jpeg".to_string());
            let b64: String = c[2].chars().filter(|ch| !ch.is_whitespace()).collect();
            images.insert(id, format!("data:{};base64,{}", mime, b64));
        }
    }
    let title = rx(r"(?s)<book-title>(.*?)</book-title>").captures(xml).map(|c| c[1].to_string()).unwrap_or_default();
    let body: String = rx(r"(?s)<body\b[^>]*>(.*?)</body>").captures_iter(xml).map(|c| c[1].to_string()).collect();
    let body = rx(r"(?s)<title\b[^>]*>(.*?)</title>").replace_all(&body, |c: &regex::Captures| {
        let inner = rx(r"</p>\s*<p[^>]*>").replace_all(&c[1], " ");
        format!("<h2>{}</h2>", rx(r"</?p\b[^>]*>").replace_all(&inner, "").trim())
    });
    let body = rx(r"<image\b([^>]*)/?>").replace_all(&body, |c: &regex::Captures| {
        rx(r##"href\s*=\s*["']#([^"']+)["']"##)
            .captures(&c[1])
            .and_then(|h| images.get(&h[1]))
            .map(|src| format!("<img src=\"{}\"/>", src))
            .unwrap_or_default()
    });
    let mut s = body.into_owned();
    for (from, to) in [
        ("emphasis", "em"), ("subtitle", "h3"), ("epigraph", "blockquote"), ("cite", "blockquote"),
        ("section", "div"), ("poem", "div"), ("stanza", "div"), ("v", "p"), ("text-author", "p"),
    ] {
        s = rx(&format!(r"<(/?){}(\s[^>]*)?>", from)).replace_all(&s, format!("<${{1}}{}>", to).as_str()).into_owned();
    }
    s = rx(r"<empty-line\s*/>").replace_all(&s, "<br/>").into_owned();
    format!("<html><head><title>{}</title></head><body>{}</body></html>", title, s)
}

// ---------------------------------------------------------------- perakitan

fn build_book(ext: &str, data: &[u8], title: &str) -> Result<Vec<u8>, String> {
    wattpad::begin();
    let mut imgs = Imgs::new();
    let fallback = title.trim().to_string();
    let (book_title, chapters) = match ext {
        "txt" => (fallback.clone(), text_chapters(&decode_text(data, ""), &fallback)),
        "html" | "htm" | "xhtml" => {
            let html = decode_text(data, &meta_charset(data));
            html_chapters(&html, &mut imgs, &fallback)
        }
        "mht" | "mhtml" => mht_chapters(data, &mut imgs, &fallback),
        "fb2" => {
            let head = String::from_utf8_lossy(&data[..data.len().min(200)]).to_lowercase();
            let charset = if head.contains("windows-1251") { "windows-1251" } else { "" };
            html_chapters(&fb2_to_html(&decode_text(data, charset)), &mut imgs, &fallback)
        }
        _ => return Err("format file tidak didukung".to_string()),
    };
    if chapters.iter().all(|c| strip_tags(&c.1).trim().is_empty()) {
        return Err("isi file kosong atau tidak bisa dibaca".to_string());
    }
    for (t, body) in chapters.iter() {
        wattpad::add_chapter_doc(t, body);
    }
    wattpad::build(if book_title.trim().is_empty() { &fallback } else { &book_title }, "", "", "", "")
}

/// EPUB sementara dari txt/html/mht. Keadaan pembuat EPUB (unduhan yang sedang berjalan) disimpan lalu dipulihkan.
pub fn convert(ext: &str, data: &[u8], title: &str) -> Result<Vec<u8>, String> {
    let e = ext.trim().trim_start_matches('.').to_lowercase();
    wattpad::standalone(|| build_book(&e, data, title))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn text_splits_on_headings() {
        let t = "Bab 1\nIsi satu.\nBab 2\nIsi dua.\n";
        let ch = text_chapters(t, "Judul");
        assert_eq!(ch.len(), 2);
        assert_eq!(ch[0].0, "Bab 1");
        assert!(ch[1].1.contains("Isi dua."));
    }

    #[test]
    fn fb2_becomes_html() {
        let h = fb2_to_html(r##"<description><book-title>J</book-title></description><body><section><title><p>Bab 1</p></title><p>a <emphasis>b</emphasis></p><empty-line/><image l:href="#g"/></section></body><binary id="g" content-type="image/png">AA
AA</binary>"##);
        assert!(h.contains("<title>J</title>"));
        assert!(h.contains("<div><h2>Bab 1</h2><p>a <em>b</em></p><br/><img src=\"data:image/png;base64,AAAA\"/></div>"));
    }

    #[test]
    fn single_chapter_takes_document_title() {
        let ch = text_chapters("Halo dunia.\nSatu baris lagi.", "Catatan");
        assert_eq!(ch.len(), 1);
        assert_eq!(ch[0].0, "Catatan");
    }

    #[test]
    fn mime_html_part_is_found_and_decoded() {
        let mht = "From: x\r\nContent-Type: multipart/related; boundary=\"BB\"\r\n\r\n--BB\r\nContent-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n<p>Caf=C3=A9</p>\r\n--BB--\r\n";
        let parts = mime_parts(mht.as_bytes());
        let h = parts.iter().find(|p| p.ctype == "text/html").unwrap();
        assert_eq!(decode_text(&h.data, &h.charset).trim(), "<p>Café</p>");
    }
}

#[cfg(test)]
mod wattpad_page_tests {
    #[test]
    fn hanya_paragraf_cerita() {
        let h = r#"<h1 class="h2">Chapter 1 </h1><h2>Iklan</h2><p data-p-id="a">Halo<div class="component-wrapper"><button>+</button></div></p><p>menu</p>"#;
        let (t, b) = super::wattpad_page(h).unwrap();
        assert_eq!((t.as_str(), b.as_str()), ("Chapter 1", "<p>Halo</p>"));
    }
}
