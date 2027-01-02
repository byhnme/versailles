//! Alat EPUB (port dari epub.cjs): rapikan, sampul, gambar, spasi, gabung, pisah.
//! Semua alat bekerja langsung pada isi zip yang ada di memori (struktur buku dipertahankan).

use std::collections::HashSet;
use std::time::{SystemTime, UNIX_EPOCH};

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::epub::{Book, TocItem};
use crate::epubgen::{build, Gen, TocNode};
use crate::util::*;

#[derive(Serialize)]
pub struct ImgInfo {
    pub no: usize,
    pub path: String,
    pub mime: String,
    pub kb: usize,
    pub w: u32,
    pub h: u32,
    pub thumb: String,
    pub cover: bool,   // true = gambar yang sedang jadi sampul (no = 0, tidak ikut penomoran)
}

#[derive(Deserialize, Default)]
#[serde(default)]
pub struct TeksOp {
    pub pemicu: String,
    pub baru: String,
    pub sebelum: bool,
}

#[derive(Deserialize, Default)]
#[serde(default)]
pub struct GambarOp {
    pub pemicu: String,
    pub file: String, // base64
    pub sebelum: bool,
}

#[derive(Deserialize, Default)]
#[serde(default)]
pub struct GantiOp {
    pub nomor: usize,
    pub file: String, // base64
}

#[derive(Deserialize, Default)]
#[serde(default)]
pub struct Opts {
    pub buang: Vec<String>,
    pub ubah: Vec<(String, String)>,
    pub buang_baris: Vec<String>,
    pub teks: Vec<TeksOp>,
    pub gambar: Vec<GambarOp>,
    pub hapus_gambar: String,
    pub ganti_gambar: Vec<GantiOp>,
    pub hapus_judul: Vec<usize>, // nomor judul tingkat-1 yang dihapus
    pub sampul: String, // "", "acak", "nomor", "file", "buat", "hapus", "otomatis"
    pub sampul_nomor: usize,
    pub sampul_file: String, // base64
    pub penulis: String,
    pub spasi: bool,
    pub jarak: f32,
    pub baris: f32,
    pub rata: bool,
    pub perbaiki: bool, // periksa & perbaiki otomatis lebih dulu
}

struct Sel {
    all: bool,
    nums: HashSet<usize>,
}

fn parse_sel(s: &str) -> Result<Sel, String> {
    let t = s.trim().to_lowercase();
    if t == "semua" || t == "all" {
        return Ok(Sel { all: true, nums: HashSet::new() });
    }
    let mut nums = HashSet::new();
    for part in t.split(',') {
        let p = part.trim();
        if p.is_empty() {
            continue;
        }
        if let Some((a, b)) = p.split_once('-') {
            let a: usize = a.trim().parse().map_err(|_| format!("nomor tidak valid: {}", s))?;
            let b: usize = b.trim().parse().map_err(|_| format!("nomor tidak valid: {}", s))?;
            for n in a.min(b)..=a.max(b) {
                nums.insert(n);
            }
        } else {
            nums.insert(p.parse::<usize>().map_err(|_| format!("nomor tidak valid: {}", s))?);
        }
    }
    if nums.is_empty() {
        return Err(format!("nomor tidak valid: {}", s));
    }
    Ok(Sel { all: false, nums })
}

/// Angka acak 0..n. Dulu hanya memakai nanodetik jam (di Android sering kasar, sehingga hasilnya itu-itu saja);
/// sekarang jam dicampur dengan keadaan yang diingat antarpanggilan lewat splitmix64.
fn rnd(n: usize) -> usize {
    use std::sync::atomic::{AtomicU64, Ordering};
    static STATE: AtomicU64 = AtomicU64::new(0);
    let t = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(7);
    let mut z = STATE.load(Ordering::Relaxed) ^ t ^ 0x9E37_79B9_7F4A_7C15;
    z = z.wrapping_add(0x9E37_79B9_7F4A_7C15);
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^= z >> 31;
    STATE.store(z, Ordering::Relaxed);
    (z % (n.max(1) as u64)) as usize
}

const PALET: [[&str; 3]; 8] = [
    ["#1f3a5f", "#3d6a9e", "#f2c94c"],
    ["#4a1f3d", "#8c3b6e", "#f7d6e0"],
    ["#1d4d3a", "#3b8b6a", "#f4e3a1"],
    ["#4b2e1a", "#9a5b2e", "#f6e3c4"],
    ["#2b2d6e", "#5a5fd0", "#fbd5ff"],
    ["#5a1e1e", "#b04444", "#ffe0c2"],
    ["#1c4a52", "#2f8f9d", "#e8f6f3"],
    ["#2e2e2e", "#6b6b6b", "#f0e6d2"],
];

fn hash_str(s: &str) -> u32 {
    let mut h: u32 = 2166136261;
    for ch in s.chars() {
        h ^= ch as u32;
        h = h.wrapping_mul(16777619);
    }
    h
}

fn wrap_judul(t: &str, max_ch: usize) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    let mut cur = String::new();
    for w in t.split_whitespace() {
        let mut cs: Vec<char> = w.chars().collect();
        while cs.len() > max_ch {
            if !cur.is_empty() {
                lines.push(std::mem::take(&mut cur));
            }
            lines.push(cs[..max_ch].iter().collect());
            cs = cs[max_ch..].to_vec();
        }
        let x: String = cs.iter().collect();
        if x.is_empty() {
            continue;
        }
        if cur.is_empty() {
            cur = x;
        } else if cur.chars().count() + 1 + x.chars().count() <= max_ch {
            cur.push(' ');
            cur.push_str(&x);
        } else {
            lines.push(std::mem::take(&mut cur));
            cur = x;
        }
    }
    if !cur.is_empty() {
        lines.push(cur);
    }
    lines
}

/// Sampul teks (SVG): judul besar di tengah, penulis di bawah; warna ditentukan dari judul.
pub fn make_cover_svg(title: &str, sub: &str) -> String {
    let t = title.split_whitespace().collect::<Vec<_>>().join(" ");
    let t = if t.is_empty() { "Tanpa Judul".to_string() } else { t };
    let pal = PALET[(hash_str(&t) as usize) % PALET.len()];
    let (c1, c2, ac) = (pal[0], pal[1], pal[2]);
    let mut fz: f64 = 130.0;
    let mut lines;
    loop {
        let max_ch = ((920.0 / (fz * 0.62)).floor() as usize).max(4);
        lines = wrap_judul(&t, max_ch);
        if lines.len() as f64 * fz * 1.25 <= 820.0 || fz <= 52.0 {
            break;
        }
        fz -= 6.0;
    }
    if lines.len() > 12 {
        lines.truncate(12);
        let last: String = lines[11].chars().take(lines[11].chars().count().saturating_sub(2)).collect();
        lines[11] = format!("{}…", last);
    }
    let lh = fz * 1.25;
    let mid = 780.0;
    let y0 = mid - ((lines.len() as f64 - 1.0) * lh) / 2.0;
    let top = y0 - fz * 0.95 - 55.0;
    let bot = y0 + (lines.len() as f64 - 1.0) * lh + fz * 0.35 + 55.0;
    let mut o = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- sampul-buatan -->\n");
    o.push_str("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1200\" height=\"1800\" viewBox=\"0 0 1200 1800\">");
    o.push_str(&format!("<defs><linearGradient id=\"g\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\"><stop offset=\"0\" stop-color=\"{}\"/><stop offset=\"1\" stop-color=\"{}\"/></linearGradient></defs>", c1, c2));
    o.push_str("<rect width=\"1200\" height=\"1800\" fill=\"url(#g)\"/>");
    o.push_str("<circle cx=\"1120\" cy=\"140\" r=\"380\" fill=\"#ffffff\" fill-opacity=\"0.06\"/><circle cx=\"70\" cy=\"1720\" r=\"460\" fill=\"#ffffff\" fill-opacity=\"0.05\"/>");
    o.push_str(&format!("<rect x=\"60\" y=\"60\" width=\"1080\" height=\"1680\" fill=\"none\" stroke=\"{}\" stroke-opacity=\"0.75\" stroke-width=\"4\"/>", ac));
    o.push_str(&format!("<rect x=\"86\" y=\"86\" width=\"1028\" height=\"1628\" fill=\"none\" stroke=\"{}\" stroke-opacity=\"0.45\" stroke-width=\"1.5\"/>", ac));
    o.push_str(&format!("<rect x=\"480\" y=\"{:.1}\" width=\"240\" height=\"4\" fill=\"{}\"/><rect x=\"480\" y=\"{:.1}\" width=\"240\" height=\"4\" fill=\"{}\"/>", top, ac, bot, ac));
    for (i, l) in lines.iter().enumerate() {
        o.push_str(&format!("<text x=\"600\" y=\"{:.1}\" text-anchor=\"middle\" font-family=\"Georgia, 'Times New Roman', serif\" font-size=\"{}\" font-weight=\"bold\" fill=\"#ffffff\">{}</text>", y0 + i as f64 * lh, fz, esc_text(l)));
    }
    let s2 = sub.split_whitespace().collect::<Vec<_>>().join(" ");
    if !s2.is_empty() {
        let shown: String = if s2.chars().count() > 40 { s2.chars().take(39).collect::<String>() + "…" } else { s2 };
        o.push_str(&format!("<text x=\"600\" y=\"1560\" text-anchor=\"middle\" font-family=\"Georgia, 'Times New Roman', serif\" font-size=\"58\" fill=\"{}\">{}</text>", ac, esc_text(&shown)));
    }
    o.push_str("</svg>");
    o
}

/// Halaman sampul sebagai XHTML biasa: gambar (bila ada), judul, dan penulis berupa teks asli yang bisa diedit seperti isi cerita.
/// Semuanya rata tengah (gaya inline di tiap blok, supaya tetap tengah tanpa bergantung pada CSS buku).
pub fn cover_page_xhtml(img_rel: Option<&str>, title: &str, author: &str) -> String {
    let t = title.split_whitespace().collect::<Vec<_>>().join(" ");
    let t = if t.is_empty() { "Tanpa Judul".to_string() } else { t };
    let a = author.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut body = String::new();
    if let Some(r) = img_rel {
        body.push_str(&format!("<p style=\"text-align:center\"><img src=\"{}\" alt=\"Sampul\"/></p>", esc_attr(r)));
    }
    body.push_str(&format!("<h1 style=\"text-align:center\">{}</h1>", esc_text(&t)));
    if !a.is_empty() {
        body.push_str(&format!("<p style=\"text-align:center\">{}</p>", esc_text(&a)));
    }
    format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Sampul</title><style type=\"text/css\">body{{text-align:center;margin:5% 6%;}}h1{{text-align:center;margin:.8em 0 .4em 0;}}p{{text-align:center;margin:0;}}img{{max-width:100%;height:auto;}}</style></head><body class=\"cover\"><div class=\"cover\">{}</div></body></html>",
        body
    )
}

fn make_css(gap: f32, lh: f32, justify: bool) -> String {
    let mut s = String::new();
    s.push_str("html, body { margin: 0 !important; padding: 0 !important; }\n");
    s.push_str(&format!("body {{ line-height: {} !important; }}\n", lh));
    s.push_str(&format!("p {{ margin: 0 0 {}em 0 !important; padding: 0 !important; text-indent: 0 !important; line-height: {} !important; }}\n", gap, lh));
    // rata kiri-kanan hanya bila diminta, dan tanpa !important supaya paragraf yang memang
    // rata tengah (gaya inline / kelas bawaan buku) tidak ikut berubah
    if justify {
        s.push_str("p { text-align: justify; }\n");
    }
    s.push_str("div, section, article { margin: 0 !important; padding: 0 !important; text-indent: 0 !important; }\n");
    s.push_str(&format!("blockquote {{ margin: 0 0 {}em 1.2em !important; padding: 0 !important; }}\n", gap));
    s.push_str(".meta, .cover, .cover p, .img, .img p { text-align: center !important; }\n");
    s.push_str(&format!("li {{ margin: 0 0 .4em 0 !important; line-height: {} !important; }}\n", lh));
    s.push_str("li:empty, ul:empty, ol:empty { display: none !important; }\n");
    s.push_str("h1, h2, h3, h4, h5, h6 { margin: 1.2em 0 .8em 0 !important; line-height: 1.3 !important; }\n");
    s.push_str("hr { margin: 1em 0 !important; }\n");
    s.push_str("img { display: block; max-width: 100% !important; height: auto !important; margin: 1em auto !important; }\n");
    s
}

const SPC: &str = r"(?:\s|&nbsp;|&#160;|&#xA0;|\x{A0})";

pub struct SpStats {
    pub empty: usize,
    pub split: usize,
    pub files: usize,
}

fn has_content(s: &str) -> bool {
    if Regex::new(r"(?i)<img\b").unwrap().is_match(s) {
        return true;
    }
    let t = Regex::new(r"<[^>]+>").unwrap().replace_all(s, "").to_string();
    let t = Regex::new(SPC).unwrap().replace_all(&t, "").to_string();
    !t.is_empty()
}

/// Setelah dipecah, tutup tag inline di akhir tiap bagian dan buka lagi di awal berikutnya (balanceParts).
fn balance_parts(parts: &[&str]) -> Vec<String> {
    const VOID: [&str; 6] = ["br", "img", "hr", "input", "meta", "link"];
    let tag_re = Regex::new(r"<(/?)([a-zA-Z][\w:-]*)([^>]*?)(/?)>").unwrap();
    let mut out: Vec<String> = Vec::new();
    let mut stack: Vec<(String, String)> = Vec::new();
    for part in parts {
        let pre: String = stack.iter().map(|x| x.1.as_str()).collect();
        for m in tag_re.captures_iter(part) {
            let close = !m[1].is_empty();
            let lname = m[2].to_lowercase();
            let selfc = !m[4].is_empty();
            if selfc || VOID.contains(&lname.as_str()) {
                continue;
            }
            if close {
                if let Some(i) = stack.iter().rposition(|x| x.0 == lname) {
                    stack.truncate(i);
                }
            } else {
                stack.push((lname, m[0].to_string()));
            }
        }
        let post: String = stack.iter().rev().map(|x| format!("</{}>", x.0)).collect();
        out.push(format!("{}{}{}", pre, part, post));
    }
    out
}

/// Port persis cleanHtml() dari modul spasi epub.cjs.
pub fn clean_html(t0: &str, css_href: &str, st: &mut SpStats) -> String {
    let mut t = Regex::new(r"(?i)<p\b[^>]*>\s*oleh Tidak diketahui\s*</p>\s*").unwrap().replace_all(t0, "").to_string();

    // atribut style: buang margin/padding/line-height/text-indent
    let bad = Regex::new(r"(?i)^\s*(margin|padding|line-height|text-indent)\b").unwrap();
    for (pat, q) in [(r#"(?i)\sstyle\s*=\s*"([^"]*)""#, "\""), (r#"(?i)\sstyle\s*=\s*'([^']*)'"#, "'")] {
        let re = Regex::new(pat).unwrap();
        t = re
            .replace_all(&t, |c: &regex::Captures| {
                let keep: Vec<&str> = c[1].split(';').filter(|x| !x.trim().is_empty() && !bad.is_match(x)).collect();
                if keep.is_empty() {
                    String::new()
                } else {
                    format!(" style={}{}{}", q, keep.join(";"), q)
                }
            })
            .to_string();
    }

    // fixP: rapikan tiap <p>
    let p_re = Regex::new(r"(?is)(<p\b[^>]*>)(.*?)(</p>)").unwrap();
    let lead = Regex::new(&(String::from("^") + SPC + "+")).unwrap();
    let br_lead = Regex::new(r"(?i)^(?:\s*<br\s*/?>\s*)+").unwrap();
    let br_trail = Regex::new(r"(?i)(?:\s*<br\s*/?>\s*)+$").unwrap();
    let br_run = Regex::new(r"(?i)(?:\s*<br\s*/?>\s*){2,}").unwrap();
    t = p_re
        .replace_all(&t, |c: &regex::Captures| {
            let mut inner = lead.replace(&c[2], "").to_string();
            inner = br_lead.replace(&inner, "").to_string();
            inner = br_trail.replace(&inner, "").to_string();
            let parts: Vec<&str> = br_run.split(&inner).collect();
            if parts.len() == 1 {
                return format!("{}{}{}", &c[1], inner, &c[3]);
            }
            let parts2: Vec<String> = balance_parts(&parts).into_iter().filter(|p| has_content(p)).collect();
            st.split += parts2.len().saturating_sub(1);
            let mut o = String::new();
            for (i, p) in parts2.iter().enumerate() {
                o.push_str(if i == 0 { &c[1] } else { "<p>" });
                o.push_str(p);
                o.push_str(&c[3]);
            }
            o
        })
        .to_string();

    // indentasi nbsp di awal paragraf yang mulai dengan tag inline
    let ind = Regex::new(&(String::from(r"(?i)(<p\b[^>]*>(?:<(?:span|i|b|em|strong)\b[^>]*>)*)") + SPC + "+")).unwrap();
    t = ind.replace_all(&t, "${1}").to_string();

    // buang elemen kosong berulang sampai stabil
    let empties: Vec<Regex> = ["p", "div", "li", "ul", "ol"]
        .iter()
        .map(|&tag| {
            Regex::new(
                &(String::from("(?i)<")
                    + tag
                    + r"\b[^>]*>(?:\s|&nbsp;|&#160;|&#xA0;|\x{A0}|<br\s*/?>|</?(?:span|b|i|u|em|strong|font)\b[^>]*>)*</"
                    + tag
                    + ">"),
            )
            .unwrap()
        })
        .collect();
    loop {
        let mut n = 0usize;
        for re in &empties {
            let c = re.find_iter(&t).count();
            if c > 0 {
                n += c;
                t = re.replace_all(&t, "").to_string();
            }
        }
        st.empty += n;
        if n == 0 {
            break;
        }
    }

    // baris titik/bullet sisa
    let dot = r"(?:[.\x{00b7}\x{2022}]|&#8226;|&bull;|&#46;)";
    let r1 = Regex::new(&(String::from(r"(?i)(?:(?:\s*<br\s*/?>)+\s*") + dot + r"(?:\s|&nbsp;|&#160;)*){2,}")).unwrap();
    t = r1.replace_all(&t, "").to_string();
    let r2 = Regex::new(
        &(String::from(r"(?i)(?:<p\b[^>]*>(?:\s|&nbsp;|&#160;|<br\s*/?>)*")
            + dot
            + r"(?:\s|&nbsp;|&#160;|<br\s*/?>|"
            + dot
            + r")*</p>\s*){2,}"),
    )
    .unwrap();
    t = r2.replace_all(&t, "").to_string();

    // sisa deretan <br> -> satu <br/>
    t = br_run.replace_all(&t, "<br/>").to_string();

    if !t.contains(css_href) {
        if let Some(m) = Regex::new(r"(?i)</head>").unwrap().find(&t) {
            let i = m.start();
            t.insert_str(i, &format!("<link rel=\"stylesheet\" type=\"text/css\" href=\"{}\"/>", css_href));
        }
    }
    t
}

impl Book {
    // ------------------------------------------------------------ dasar
    pub fn flush(&mut self) {
        let ed = std::mem::take(&mut self.edited);
        for (i, h) in ed {
            if let Some(p) = self.chapters.get(i).cloned() {
                self.set_file(&p, h.into_bytes());
            }
        }
    }

    pub fn set_file(&mut self, path: &str, data: Vec<u8>) {
        if let Some(&i) = self.index.get(path) {
            self.files[i].1 = data;
        } else {
            self.index.insert(path.to_string(), self.files.len());
            self.files.push((path.to_string(), data));
        }
    }

    fn opf_dir(&self) -> String {
        dir_of(&self.opf_path).to_string()
    }

    fn in_opf_dir(&self, name: &str) -> String {
        let d = self.opf_dir();
        if d.is_empty() {
            name.to_string()
        } else {
            format!("{}/{}", d, name)
        }
    }

    fn opf(&self) -> String {
        self.text(&self.opf_path).unwrap_or_default()
    }

    fn set_opf(&mut self, s: String) {
        let p = self.opf_path.clone();
        self.set_file(&p, s.into_bytes());
    }

    fn item_tags(&self) -> Vec<String> {
        let re = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
        re.find_iter(&self.opf()).map(|m| m.as_str().to_string()).collect()
    }

    fn map_chapters<F: FnMut(&str, &str) -> String>(&mut self, mut f: F) -> usize {
        let chs = self.chapters.clone();
        let mut n = 0;
        for p in chs {
            if let Some(t) = self.text(&p) {
                let nt = f(&p, &t);
                if nt != t {
                    self.set_file(&p, nt.into_bytes());
                    n += 1;
                }
            }
        }
        n
    }

    /// Daftarkan berkas di manifest (kalau belum ada); kembalikan id item.
    fn add_item(&mut self, path: &str, mime: &str, props: Option<&str>) -> String {
        let href = rel_path(&self.opf_dir(), path);
        for t in self.item_tags() {
            if attr(&t, "href").map(|h| join_path(&self.opf_dir(), &h)) == Some(path.to_string()) {
                return attr(&t, "id").unwrap_or_default();
            }
        }
        let mut opf = self.opf();
        let mut n = self.files.len();
        let mut id = format!("x{}", n);
        while opf.contains(&format!("id=\"{}\"", id)) {
            n += 1;
            id = format!("x{}", n);
        }
        let p = props.map(|p| format!(" properties=\"{}\"", p)).unwrap_or_default();
        let item = format!("<item id=\"{}\" href=\"{}\" media-type=\"{}\"{}/>", id, esc_attr(&href), mime, p);
        opf = opf.replacen("</manifest>", &format!("{}</manifest>", item), 1);
        self.set_opf(opf);
        id
    }

    fn add_image_file(&mut self, data: &[u8], stem: &str) -> Result<(String, String), String> {
        let mime = sniff(data).ok_or("bukan gambar yang dikenali (jpg/png/gif/webp/svg)")?;
        let ext = ext_for(mime);
        let mut n = 1;
        let mut path = self.in_opf_dir(&format!("images/{}_{}.{}", stem, n, ext));
        while self.index.contains_key(&path) {
            n += 1;
            path = self.in_opf_dir(&format!("images/{}_{}.{}", stem, n, ext));
        }
        self.set_file(&path, data.to_vec());
        self.add_item(&path, mime, None);
        Ok((path, mime.to_string()))
    }

    pub fn creator(&self) -> String {
        let re = Regex::new(r"(?is)<dc:creator[^>]*>(.*?)</dc:creator>").unwrap();
        re.captures(&self.opf()).map(|c| strip_tags(&c[1])).unwrap_or_default()
    }

    pub fn cover_path(&self) -> Option<String> {
        let dir = self.opf_dir();
        let items = self.item_tags();
        for t in &items {
            if attr(t, "properties").map_or(false, |p| p.contains("cover-image")) {
                return attr(t, "href").map(|h| join_path(&dir, &h));
            }
        }
        let re = Regex::new(r#"(?is)<meta\b[^>]*name\s*=\s*["']cover["'][^>]*>"#).unwrap();
        let opf = self.opf();
        let id = re.find(&opf).and_then(|m| attr(m.as_str(), "content"))?;
        for t in &items {
            if attr(t, "id").as_deref() == Some(id.as_str()) && attr(t, "media-type").map_or(false, |m| m.starts_with("image")) {
                return attr(t, "href").map(|h| join_path(&dir, &h));
            }
        }
        None
    }

    // ------------------------------------------------------------ gambar
    /// Gambar di dalam bab, bernomor sesuai urutan kemunculan (sampul tidak ikut dinomori).
    pub fn images(&self, with_thumb: bool) -> Vec<ImgInfo> {
        let img_re = Regex::new(r"(?is)<(?:img|image)\b[^>]*>").unwrap();
        let cover = self.cover_path();
        let mut seen: Vec<String> = Vec::new();
        for ch in &self.chapters {
            let t = self.text(ch).unwrap_or_default();
            let dir = dir_of(ch);
            for m in img_re.find_iter(&t) {
                let tag = m.as_str();
                let src = attr(tag, "src").or_else(|| attr(tag, "xlink:href")).or_else(|| attr(tag, "href"));
                if let Some(s) = src {
                    if s.starts_with("data:") || s.starts_with("http") {
                        continue;
                    }
                    let p = join_path(dir, &s);
                    if self.index.contains_key(&p) && Some(&p) != cover.as_ref() && !seen.contains(&p) {
                        seen.push(p);
                    }
                }
            }
        }
        seen.iter()
            .enumerate()
            .map(|(i, p)| {
                let data = &self.files[self.index[p]].1;
                let mime = sniff(data).unwrap_or("application/octet-stream").to_string();
                let (w, h) = img_dim(data).unwrap_or((0, 0));
                let thumb = if with_thumb && data.len() <= 900_000 && mime.starts_with("image/") {
                    format!("data:{};base64,{}", mime, b64(data))
                } else {
                    String::new()
                };
                ImgInfo { no: i + 1, path: p.clone(), mime, kb: data.len() / 1024, w, h, thumb, cover: false }
            })
            .collect()
    }

    /// Daftar untuk pilihan sampul: sama seperti [images] (penomoran tidak berubah), ditambah gambar sampul saat ini di paling depan (no = 0, cover = true).
    pub fn images_with_cover(&self, with_thumb: bool) -> Vec<ImgInfo> {
        let mut v = self.images(with_thumb);
        if let Some(cp) = self.cover_path().filter(|p| self.index.contains_key(p)) {
            let data = &self.files[self.index[&cp]].1;
            let mime = sniff(data).unwrap_or("application/octet-stream").to_string();
            let (w, h) = img_dim(data).unwrap_or((0, 0));
            let thumb = if with_thumb && data.len() <= 900_000 && mime.starts_with("image/") {
                format!("data:{};base64,{}", mime, b64(data))
            } else {
                String::new()
            };
            v.insert(0, ImgInfo { no: 0, path: cp.clone(), mime, kb: data.len() / 1024, w, h, thumb, cover: true });
        }
        v
    }

    pub fn hapus_gambar(&mut self, spec: &str) -> Result<usize, String> {
        let sel = parse_sel(spec)?;
        let targets: HashSet<String> = self
            .images(false)
            .iter()
            .filter(|i| sel.all || sel.nums.contains(&i.no))
            .map(|i| i.path.clone())
            .collect();
        if targets.is_empty() {
            return Ok(0);
        }
        let img_re = Regex::new(r"(?is)<(?:img|image)\b[^>]*>(?:\s*</image>)?").unwrap();
        let svg_empty = Regex::new(r"(?is)<svg\b[^>]*>\s*</svg>").unwrap();
        let mut cnt = 0usize;
        self.map_chapters(|p, h| {
            let dir = dir_of(p);
            let mut changed = false;
            let out = img_re
                .replace_all(h, |c: &regex::Captures| {
                    let tag = &c[0];
                    let src = attr(tag, "src").or_else(|| attr(tag, "xlink:href")).or_else(|| attr(tag, "href"));
                    if let Some(s) = src {
                        if targets.contains(&join_path(dir, &s)) {
                            cnt += 1;
                            changed = true;
                            return String::new();
                        }
                    }
                    tag.to_string()
                })
                .to_string();
            if changed {
                drop_empty(&svg_empty.replace_all(&out, ""))
            } else {
                h.to_string()
            }
        });
        Ok(cnt)
    }

    pub fn ganti_gambar(&mut self, no: usize, data: Vec<u8>) -> Result<(), String> {
        let mime = sniff(&data).ok_or("bukan gambar yang dikenali (jpg/png/gif/webp/svg)")?;
        let imgs = self.images(false);
        let g = imgs.iter().find(|i| i.no == no).ok_or(format!("tidak ada gambar nomor {} (buku punya {})", no, imgs.len()))?;
        let path = g.path.clone();
        self.set_file(&path, data);
        // samakan media-type di manifest
        let dir = self.opf_dir();
        let mut opf = self.opf();
        let mt = Regex::new(r#"(?i)(media-type\s*=\s*")[^"]*(")"#).unwrap();
        for t in self.item_tags() {
            if attr(&t, "href").map(|h| join_path(&dir, &h)) == Some(path.clone()) {
                let nt = mt.replace(&t, |c: &regex::Captures| format!("{}{}{}", &c[1], mime, &c[2])).to_string();
                opf = opf.replacen(&t, &nt, 1);
            }
        }
        self.set_opf(opf);
        Ok(())
    }

    // ------------------------------------------------------------ teks
    pub fn buang(&mut self, texts: &[String]) -> usize {
        let tag_re = Regex::new(r"<[^>]*>").unwrap();
        let mut total = 0usize;
        for t in texts {
            let re = match flex_re(t) {
                Some(r) => r,
                None => continue,
            };
            let mut cnt = 0usize;
            self.map_chapters(|_, h| {
                re.replace_all(h, |c: &regex::Captures| {
                    cnt += 1;
                    tag_re.find_iter(&c[0]).map(|m| m.as_str()).collect::<String>()
                })
                .to_string()
            });
            total += cnt;
        }
        if total > 0 {
            self.map_chapters(|_, h| drop_empty(h));
        }
        total
    }

    pub fn ubah(&mut self, pairs: &[(String, String)]) -> usize {
        let tag_re = Regex::new(r"<[^>]*>").unwrap();
        let mut total = 0usize;
        for (lama, baru) in pairs {
            let re = match flex_re(lama) {
                Some(r) => r,
                None => continue,
            };
            let rep = md_html(baru);
            let mut cnt = 0usize;
            self.map_chapters(|_, h| {
                re.replace_all(h, |c: &regex::Captures| {
                    cnt += 1;
                    format!("{}{}", rep, tag_re.find_iter(&c[0]).map(|m| m.as_str()).collect::<String>())
                })
                .to_string()
            });
            total += cnt;
        }
        total
    }

    pub fn buang_baris(&mut self, spec: &str) -> usize {
        let p_re = Regex::new(r"(?is)<p\b[^>]*>(.*?)</p>").unwrap();
        let digits = Regex::new(r"^[0-9]+$").unwrap();
        let want = spec.split_whitespace().collect::<Vec<_>>().join(" ");
        let angka = want.eq_ignore_ascii_case("angka");
        let mut cnt = 0usize;
        self.map_chapters(|_, h| {
            p_re.replace_all(h, |c: &regex::Captures| {
                let pl = strip_tags(&c[1]).split_whitespace().collect::<Vec<_>>().join(" ");
                let hit = if angka { digits.is_match(&pl) } else { pl == want };
                if hit {
                    cnt += 1;
                    String::new()
                } else {
                    c[0].to_string()
                }
            })
            .to_string()
        });
        cnt
    }

    pub fn sisip_teks(&mut self, pemicu: &str, baru: &str, sebelum: bool) -> usize {
        let key = norm(pemicu);
        if key.is_empty() {
            return 0;
        }
        let blk = Regex::new(r"(?is)<(?:p|h[1-6])\b[^>]*>.*?</(?:p|h[1-6])>").unwrap();
        let ins = format!("<p>{}</p>", md_html(baru));
        let mut cnt = 0usize;
        self.map_chapters(|_, h| {
            blk.replace_all(h, |c: &regex::Captures| {
                let b = &c[0];
                if norm(&strip_tags(b)).contains(&key) {
                    cnt += 1;
                    if sebelum { format!("{}{}", ins, b) } else { format!("{}{}", b, ins) }
                } else {
                    b.to_string()
                }
            })
            .to_string()
        });
        cnt
    }

    pub fn sisip_gambar(&mut self, pemicu: &str, data: &[u8], sebelum: bool) -> Result<usize, String> {
        let key = norm(pemicu);
        if key.is_empty() {
            return Err("teks pemicu kosong".into());
        }
        let (path, _) = self.add_image_file(data, "tambah")?;
        let blk = Regex::new(r"(?is)<(?:p|h[1-6])\b[^>]*>.*?</(?:p|h[1-6])>").unwrap();
        let mut cnt = 0usize;
        self.map_chapters(|p, h| {
            let rel = rel_path(dir_of(p), &path);
            let ins = format!("<p class=\"img\"><img src=\"{}\" alt=\"\"/></p>", esc_attr(&rel));
            blk.replace_all(h, |c: &regex::Captures| {
                let b = &c[0];
                if norm(&strip_tags(b)).contains(&key) {
                    cnt += 1;
                    if sebelum { format!("{}{}", ins, b) } else { format!("{}{}", b, ins) }
                } else {
                    b.to_string()
                }
            })
            .to_string()
        });
        Ok(cnt)
    }

    pub fn set_penulis(&mut self, nama: &str) -> String {
        let n = esc_text(nama);
        // 1. metadata OPF
        let re = Regex::new(r"(?is)(<(?:\w+:)?creator\b[^>]*>).*?(</(?:\w+:)?creator>)").unwrap();
        let opf = self.opf();
        let out = if re.is_match(&opf) {
            re.replace(&opf, |c: &regex::Captures| format!("{}{}{}", &c[1], n, &c[2])).to_string()
        } else {
            opf.replacen("</metadata>", &format!("<dc:creator>{}</dc:creator></metadata>", n), 1)
        };
        self.set_opf(out);

        // 2. baris "oleh ..." di halaman depan (p.meta)
        let meta_re = Regex::new(r#"(?is)(<p\b[^>]*class\s*=\s*["'][^"']*\bmeta\b[^"']*["'][^>]*>)\s*oleh\s[^<]*(</p>)"#).unwrap();
        let mut changed = 0usize;
        self.map_chapters(|_, h| {
            meta_re
                .replace_all(h, |c: &regex::Captures| {
                    changed += 1;
                    format!("{}oleh {}{}", &c[1], n, &c[2])
                })
                .to_string()
        });
        if changed == 0 {
            // belum ada baris penulis: sisipkan di bawah judul (<h1>) pada sampul
            let cover_re = Regex::new(r#"(?is)(<div\b[^>]*class\s*=\s*["'][^"']*\bcover\b[^"']*["'][^>]*>.*?</h1>)"#).unwrap();
            let mut done = false;
            self.map_chapters(|_, h| {
                if done {
                    return h.to_string();
                }
                cover_re
                    .replace(h, |c: &regex::Captures| {
                        done = true;
                        changed += 1;
                        format!("{}<p class=\"meta\">oleh {}</p>", &c[1], n)
                    })
                    .to_string()
            });
        }

        // 3. sampul teks buatan: gambar ulang dengan nama baru
        let svgs: Vec<String> = self
            .files
            .iter()
            .filter(|f| {
                f.0.to_lowercase().ends_with(".svg")
                    && String::from_utf8_lossy(&f.1[..f.1.len().min(400)]).contains("sampul-buatan")
            })
            .map(|f| f.0.clone())
            .collect();
        let title = if self.title.is_empty() { "Tanpa Judul".to_string() } else { self.title.clone() };
        for p in &svgs {
            self.set_file(p, make_cover_svg(&title, nama).into_bytes());
        }
        format!(
            "penulis: {} (metadata, {} baris halaman depan, {} sampul teks diperbarui)",
            nama,
            changed,
            svgs.len()
        )
    }

    // ------------------------------------------------------------ sampul
    fn add_cover_svg(&mut self, author: &str) -> String {
        let title = if self.title.is_empty() { "Tanpa Judul".to_string() } else { self.title.clone() };
        let path = self.in_opf_dir("images/sampul_buat.svg");
        self.set_file(&path, make_cover_svg(&title, author).into_bytes());
        self.add_item(&path, "image/svg+xml", None);
        path
    }

    fn pick_random(&self, imgs: &[ImgInfo]) -> Option<String> {
        let rows: Vec<&ImgInfo> = imgs.iter().filter(|g| g.mime.starts_with("image/") && !g.mime.contains("svg")).collect();
        // acak memilih dari SEMUA gambar yang layak (bukan hanya yang berbentuk potret): dulu bila hanya dua gambar yang potret,
        // dua itu saja yang bergantian terpilih
        let bagus: Vec<&ImgInfo> = rows.iter().cloned().filter(|g| g.w.min(g.h) >= 300 && g.kb >= 20).collect();
        let mut pool = bagus;
        if pool.is_empty() {
            pool = rows.iter().cloned().filter(|g| g.kb >= 8).collect();
        }
        if pool.is_empty() {
            return None;
        }
        if pool.len() > 1 {
            if let Some(cp) = self.cover_path() {
                pool.retain(|g| g.path != cp);   // acak harus benar-benar berganti, bukan memilih sampul yang sedang dipakai
            }
        }
        Some(pool[rnd(pool.len())].path.clone())
    }

    /// Pasang gambar [path] sebagai sampul. Gambar sampul lama dibuang bila sudah tidak dipakai di mana pun (tidak menumpuk).
    fn apply_cover(&mut self, path: &str, author: &str, with_image: bool) -> Result<String, String> {
        let old = self.cover_path().filter(|p| self.index.contains_key(p));
        let detail = self.apply_cover_core(path, author, with_image)?;
        if let Some(o) = old {
            if o != path {
                let name = o.rsplit('/').next().unwrap_or("").to_string();
                let used = !name.is_empty() && self.chapters.iter().any(|ch| self.text(ch).map_or(false, |t| t.contains(&name)));
                if !used {
                    let mut one: HashSet<String> = HashSet::new();
                    one.insert(o.clone());
                    self.drop_items(&one);
                    self.remove_file(&o);
                }
            }
        }
        Ok(detail)
    }

    fn apply_cover_core(&mut self, path: &str, author: &str, with_image: bool) -> Result<String, String> {
        let dir = self.opf_dir();
        let old_cover = self.cover_path();   // sampul lama (sebelum penanda diganti), untuk mengenali halaman sampul yang sudah ada
        let mime = sniff(&self.files[*self.index.get(path).ok_or("gambar sampul tidak ada")?].1).unwrap_or("image/jpeg");
        self.add_item(path, mime, None);
        let mut opf = self.opf();
        let item_re = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
        let prop_re = Regex::new(r#"\sproperties\s*=\s*(?:"[^"]*"|'[^']*')"#).unwrap();
        let href = rel_path(&dir, path);
        let mut cover_id = String::new();
        opf = item_re
            .replace_all(&opf, |c: &regex::Captures| {
                let t = c[0].to_string();
                let props = attr(&t, "properties").unwrap_or_default();
                let mut words: Vec<&str> = props.split_whitespace().filter(|w| *w != "cover-image").collect();
                let is_target = attr(&t, "href").map(|h| join_path(&dir, &h)) == Some(path.to_string());
                if is_target {
                    words.push("cover-image");
                    cover_id = attr(&t, "id").unwrap_or_default();
                } else if !props.contains("cover-image") {
                    return t;
                }
                let base = prop_re.replace(&t, regex::NoExpand("")).to_string();
                if words.is_empty() {
                    return base;
                }
                let end = if base.ends_with("/>") { 2 } else { 1 };
                format!("{} properties=\"{}\"{}", &base[..base.len() - end], words.join(" "), &base[base.len() - end..])
            })
            .to_string();
        let _ = href;
        let meta_re = Regex::new(r#"(?is)<meta\b[^>]*name\s*=\s*["']cover["'][^>]*/?>"#).unwrap();
        opf = meta_re.replace_all(&opf, "").to_string();
        opf = opf.replacen("</metadata>", &format!("<meta name=\"cover\" content=\"{}\"/></metadata>", cover_id), 1);
        self.set_opf(opf);

        // halaman sampul: gambar + judul + penulis sebagai teks asli (bisa diedit); untuk sampul teks buatan hanya judul + penulis
        let title = self.title.clone();
        let author2 = if author.trim().is_empty() { self.creator() } else { author.trim().to_string() };
        let make_page = |rel: Option<String>| cover_page_xhtml(rel.as_deref(), &title, &author2);
        // cari halaman sampul yang sudah ada supaya ditimpa, bukan dibuatkan yang baru:
        //  - halaman buatan aplikasi (<body class="cover"> atau cover_page.xhtml),
        //  - halaman pendek yang memuat gambar sampul lama, atau halaman pertama yang hanya berisi satu gambar,
        //  - halaman di 4 bab pertama yang bernama cover/sampul/titlepage/front, ditunjuk <guide type="cover">, atau ber-epub:type="cover".
        // Halaman sampul sekaligus berisi teks panjang (mis. sampul + sinopsis) tidak dibuang: hanya gambarnya diganti.
        let cover_page_path = self.in_opf_dir("cover_page.xhtml");
        let body_re = Regex::new(r"(?is)<body[^>]*>(.*)</body>").unwrap();
        let img_any = Regex::new(r"(?is)<(?:img|image)\b[^>]*>").unwrap();
        let guide_re = Regex::new(r"(?is)<reference\b[^>]*>").unwrap();
        let opf_now = self.opf();
        let mut guide_cover: Option<String> = None;
        for m in guide_re.find_iter(&opf_now) {
            let tag = m.as_str();
            if attr(tag, "type").map_or(false, |v| v.eq_ignore_ascii_case("cover")) {
                if let Some(h) = attr(tag, "href") {
                    guide_cover = Some(join_path(&dir, h.split('#').next().unwrap_or("")));
                }
            }
        }
        let cover_names = ["cover", "cover_page", "coverpage", "cover-page", "sampul", "halaman_sampul", "front", "frontcover", "front_cover", "titlepage", "title_page", "title-page"];
        // Bukti KUAT (halaman buatan aplikasi, bernama cover/sampul, ber-epub:type="cover", halaman "Sampul" kosong, atau ditunjuk <guide>
        // di halaman pertama) selalu didahulukan. Bukti LEMAH (halaman pertama yang hanya berisi gambar) hanya dipakai bila tidak ada bukti kuat.
        // Halaman isi biasa yang kebetulan memuat gambar sampul lama (tempat gambar acak/nomor diambil) TIDAK lagi dianggap halaman sampul:
        // dulu halaman itu dijadikan "halaman depan" dan halaman sampul yang sebenarnya malah ikut dibuang.
        let mut strong_pure: Vec<String> = Vec::new();   // halaman sampul murni (gambar saja / judul + penulis)
        let mut strong_front: Option<String> = None;     // halaman sampul bernama yang juga memuat teks panjang
        let mut has_ours = false;
        let mut weak_cover: Vec<String> = Vec::new();
        let mut weak_front: Option<String> = None;
        // halaman yang hanya cocok karena memuat gambar baru (pilih acak/nomor): halaman isi biasa, BUKAN sampul. Dipakai hanya bila buku
        // belum punya halaman sampul sama sekali; kalau sudah ada, halaman itu dibiarkan.
        let mut by_new_cover: Vec<String> = Vec::new();
        let mut by_new_front: Option<String> = None;
        for (pos, ch) in self.chapters.clone().into_iter().enumerate() {
            let t = self.text(&ch).unwrap_or_default();
            let body = body_re.captures(&t).map(|c| c[1].to_string()).unwrap_or_default();
            let n_img = img_any.find_iter(&body).count();
            let txt_len = strip_tags(&body).trim().chars().count();
            let short = txt_len < 60;
            let stem = ch.rsplit('/').next().unwrap_or("").rsplit_once('.').map(|x| x.0.to_string()).unwrap_or_default().to_lowercase();
            let stem_named = cover_names.contains(&stem.as_str())
                || t.contains("epub:type=\"cover\"")
                || t.contains("epub:type='cover'")
                || t.contains("<div class=\"cover\"");
            let guide_named = guide_cover.as_deref() == Some(ch.as_str()) && pos == 0;
            let ours = t.contains("<body class=\"cover\">") || ch == cover_page_path;
            let pure = n_img <= 1 && short;
            // halaman pengganti kosong yang hanya bertuliskan "Sampul"/"Cover" (mis. bab baru yang dinamai Sampul): dipakai sebagai halaman sampul
            let vis_txt = strip_tags(&body).replace("&#160;", " ").replace("&nbsp;", " ").replace('\u{a0}', " ").trim().to_lowercase();
            let placeholder = n_img == 0 && ["sampul", "cover", "halaman sampul", "cover page"].contains(&vis_txt.as_str());
            // gambar sampul baru yang sudah tampil di salah satu halaman awal
            let uses_new = img_any.find_iter(&body).any(|m| {
                let tag = m.as_str();
                attr(tag, "src").or_else(|| attr(tag, "xlink:href")).or_else(|| attr(tag, "href")).map_or(false, |sv| join_path(dir_of(&ch), &sv) == path)
            });
            if ours || (placeholder && pos < 4) || (stem_named && pos < 4 && pure) || (guide_named && pure) {
                if ours {
                    has_ours = true;
                }
                strong_pure.push(ch.clone());
            } else if (stem_named && pos < 4) || guide_named {
                if strong_front.is_none() {
                    strong_front = Some(ch.clone());
                }
            } else if pos == 0 && n_img == 1 && short {
                weak_cover.push(ch.clone());
            } else if pos == 0 && n_img >= 1 && txt_len < 400 {
                if weak_front.is_none() {
                    weak_front = Some(ch.clone());
                }
            } else if uses_new && pos < 6 && n_img == 1 && short {
                by_new_cover.push(ch.clone());
            } else if by_new_front.is_none() && uses_new && pos < 6 && txt_len < 400 {
                by_new_front = Some(ch.clone());
            }
        }
        let mut cover_pages: Vec<String>;
        let mut front_page: Option<String>;
        if !strong_pure.is_empty() || strong_front.is_some() {
            cover_pages = strong_pure;
            // halaman sampul buatan aplikasi selalu dipertahankan; halaman depan bernama hanya dipakai bila tidak ada halaman buatan aplikasi
            front_page = if has_ours { None } else { strong_front };
        } else {
            cover_pages = weak_cover;
            front_page = weak_front;
        }
        if cover_pages.is_empty() && front_page.is_none() {
            // halaman sampul yang ada di berkas tetapi tidak ada di urutan baca (ditunjuk <guide>, atau bernama cover/sampul): tetap ditimpa
            let mut off: Option<String> = guide_cover.clone().filter(|g| self.index.contains_key(g) && !self.chapters.contains(g));
            if off.is_none() {
                off = self.html_docs().into_iter().find(|d| {
                    let st = d.rsplit('/').next().unwrap_or("").rsplit_once('.').map(|x| x.0.to_lowercase()).unwrap_or_default();
                    !self.chapters.contains(d) && Some(d) != self.nav_path.as_ref() && cover_names.contains(&st.as_str())
                });
            }
            if let Some(o) = off {
                cover_pages.push(o);
            }
        }
        if cover_pages.is_empty() && front_page.is_none() {
            if let Some(p) = by_new_cover.first() {
                cover_pages.push(p.clone());
            } else if let Some(f) = by_new_front.clone() {
                front_page = Some(f);
            }
        }
        if !cover_pages.is_empty() || front_page.is_some() {
            let front_mode = front_page.is_some();
            let (keep_page, extras): (String, Vec<String>) = match front_page.clone() {
                Some(fp) => (fp, cover_pages.clone()),
                None => (cover_pages[0].clone(), cover_pages[1..].to_vec()),
            };
            let t = self.text(&keep_page).unwrap_or_default();
            let rel = rel_path(dir_of(&keep_page), path);
            let txt_len = {
                let body = body_re.captures(&t).map(|c| c[1].to_string()).unwrap_or_default();
                strip_tags(&body).trim().chars().count()
            };
            let mut done = false;
            let keep_placeholder = {
                let body = body_re.captures(&t).map(|c| c[1].to_string()).unwrap_or_default();
                let v = strip_tags(&body).replace("&#160;", " ").replace("&nbsp;", " ").replace('\u{a0}', " ").trim().to_lowercase();
                img_any.find_iter(&body).count() == 0 && ["sampul", "cover", "halaman sampul", "cover page"].contains(&v.as_str())
            };
            if with_image && txt_len > 0 && !keep_placeholder {
                // halaman yang sudah memuat teks (judul/penulis/sinopsis): hanya gambarnya yang diganti, teksnya dibiarkan
                let re = Regex::new(r#"(?is)(<(?:img|image)\b[^>]*?\b(?:src|xlink:href|href)\s*=\s*)(["'])(.*?)(["'])"#).unwrap();
                let kdir = dir_of(&keep_page).to_string();
                // utamakan gambar yang memang sampul lama; kalau tak ada yang cocok, ganti gambar pertama di halaman itu
                let mut nt = t.clone();
                if let Some(oc) = old_cover.as_ref() {
                    nt = re
                        .replace_all(&t, |c: &regex::Captures| {
                            if join_path(&kdir, &c[3]) == *oc {
                                format!("{}{}{}{}", &c[1], &c[2], esc_attr(&rel), &c[4])
                            } else {
                                c[0].to_string()
                            }
                        })
                        .to_string();
                }
                if nt == t {
                    nt = re.replace(&t, |c: &regex::Captures| format!("{}{}{}{}", &c[1], &c[2], esc_attr(&rel), &c[4])).to_string();
                }
                if nt == t && img_any.find_iter(&t).count() == 0 {
                    // halaman depan hanya teks (judul, penulis, sinopsis): sisipkan gambar sampul di awal blok sampul, bukan bikin halaman baru
                    let ins = format!("<p style=\"text-align:center\"><img src=\"{}\" alt=\"Sampul\"/></p>", esc_attr(&rel));
                    let div_re = Regex::new(r#"(?is)<div\b[^>]*class\s*=\s*["']cover["'][^>]*>"#).unwrap();
                    let body_open = Regex::new(r"(?is)<body\b[^>]*>").unwrap();
                    if let Some(m) = div_re.find(&t).or_else(|| body_open.find(&t)) {
                        nt = format!("{}{}{}", &t[..m.end()], ins, &t[m.end()..]);
                    }
                }
                if nt != t {
                    self.set_file(&keep_page, nt.into_bytes());
                }
                done = true;
            } else if !with_image && front_mode {
                // sampul berubah jadi sampul teks, tapi halaman depan punya teks sendiri: cukup buang gambar sampul lamanya
                if img_any.find_iter(&t).count() == 1 {
                    let nt = img_any.replace_all(&t, "").to_string();
                    self.set_file(&keep_page, nt.into_bytes());
                }
                done = true;
            }
            if !done {
                self.set_file(&keep_page, make_page(if with_image { Some(rel) } else { None }).into_bytes());
            }
            if !self.chapters.contains(&keep_page) && self.index.contains_key(&keep_page) {
                // halaman sampul ada di berkas/manifest tetapi tidak ada di urutan baca (spine): tanpa ini sampul "berhasil diperbarui" tetapi tidak pernah tampil
                let id = self.add_item(&keep_page, "application/xhtml+xml", None);
                let mut opf = self.opf();
                if !id.is_empty() && !opf.contains(&format!("idref=\"{}\"", id)) {
                    let sp = Regex::new(r"(?is)<spine\b[^>]*>").unwrap();
                    opf = sp.replace(&opf, |c: &regex::Captures| format!("{}<itemref idref=\"{}\"/>", &c[0], id)).to_string();
                    self.set_opf(opf);
                    self.chapters.insert(0, keep_page.clone());
                    for ti in self.toc.iter_mut() {
                        ti.idx += 1;
                    }
                    self.toc_prepend("Sampul", &keep_page);
                }
            }
            let gone_n = extras.len();
            if !extras.is_empty() {
                let gone: HashSet<String> = extras.into_iter().collect();
                let mut keep: HashSet<String> = HashSet::new();
                keep.insert(path.to_string());
                let _ = self.remove_chapters(&gone, &keep);
            }
            let n_extra = gone_n;
            self.set_guide_cover(&keep_page);
            let mut detail = "Halaman sampul yang sudah ada diperbarui".to_string();
            if n_extra > 0 {
                detail.push_str(&format!(", {} halaman sampul ganda dibersihkan", n_extra));
            }
            return Ok(detail);
        }
        let page = self.in_opf_dir("cover_page.xhtml");
        let rel = rel_path(dir_of(&page), path);
        self.set_file(&page, make_page(if with_image { Some(rel) } else { None }).into_bytes());
        let id = self.add_item(&page, "application/xhtml+xml", None);
        let mut opf = self.opf();
        let sp = Regex::new(r"(?is)<spine\b[^>]*>").unwrap();
        if !opf.contains(&format!("idref=\"{}\"", id)) {
            opf = sp.replace(&opf, |c: &regex::Captures| format!("{}<itemref idref=\"{}\"/>", &c[0], id)).to_string();
            self.set_opf(opf);
            self.chapters.insert(0, page.clone());
            for t in self.toc.iter_mut() {
                t.idx += 1;
            }
            // halaman baru harus ikut masuk daftar isi (nav + ncx), kalau tidak ia jadi halaman yatim
            self.toc_prepend("Sampul", &page);
        }
        self.set_guide_cover(&page);
        Ok("Belum ada halaman sampul, jadi ditambahkan satu di depan buku".to_string())
    }

    /// Tandai halaman sampul di <guide> (type="cover") supaya aplikasi mengenalinya lagi saat sampul diganti berikutnya.
    fn set_guide_cover(&mut self, page: &str) {
        let href = rel_path(&self.opf_dir(), page);
        let ref_re = Regex::new(r#"(?is)<reference\b[^>]*type\s*=\s*["']cover["'][^>]*/?>"#).unwrap();
        let mut opf = ref_re.replace_all(&self.opf(), "").to_string();
        let tag = format!("<reference type=\"cover\" title=\"Sampul\" href=\"{}\"/>", esc_attr(&href));
        if let Some(p) = opf.find("</guide>") {
            opf.insert_str(p, &tag);
        } else if let Some(p) = opf.rfind("</package>") {
            opf.insert_str(p, &format!("<guide>{}</guide>", tag));
        } else {
            return;
        }
        self.set_opf(opf);
    }

    /// Tambah entri di paling atas daftar isi (nav.xhtml dan toc.ncx) untuk halaman [path], dan catat di daftar isi internal.
    fn toc_prepend(&mut self, title: &str, path: &str) {
        if let Some(np) = self.nav_path.clone() {
            if let Some(t) = self.text(&np) {
                let href = rel_path(dir_of(&np), path);
                let nav_re = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>"#).unwrap();
                let ol_re = Regex::new(r"(?is)<ol\b[^>]*>").unwrap();
                if let Some(nm) = nav_re.find(&t) {
                    if let Some(om) = ol_re.find_at(&t, nm.end()) {
                        let li = format!("<li><a href=\"{}\">{}</a></li>", esc_attr(&href), esc_text(title));
                        let mut nt = t.clone();
                        nt.insert_str(om.end(), &li);
                        self.set_file(&np, nt.into_bytes());
                    }
                }
            }
        }
        if let Some(np) = self.ncx_path.clone() {
            if let Some(t) = self.text(&np) {
                let href = rel_path(dir_of(&np), path);
                let map_re = Regex::new(r"(?is)<navMap\b[^>]*>").unwrap();
                if let Some(mm) = map_re.find(&t) {
                    let pt = format!(
                        "<navPoint id=\"np_sampul\" playOrder=\"1\"><navLabel><text>{}</text></navLabel><content src=\"{}\"/></navPoint>",
                        esc_text(title),
                        esc_attr(&href)
                    );
                    let mut nt = t.clone();
                    nt.insert_str(mm.end(), &pt);
                    // nomor urut (playOrder) dirapikan lagi supaya tetap berurutan tanpa ganda
                    let po_re = Regex::new(r#"playOrder\s*=\s*"[^"]*""#).unwrap();
                    let mut k = 0usize;
                    let nt = po_re
                        .replace_all(&nt, |_c: &regex::Captures| {
                            k += 1;
                            format!("playOrder=\"{}\"", k)
                        })
                        .to_string();
                    self.set_file(&np, nt.into_bytes());
                }
            }
        }
        self.toc.insert(0, TocItem { title: title.to_string(), idx: 0 });
    }

    pub fn set_cover(&mut self, mode: &str, no: usize, file: Option<Vec<u8>>, author: &str) -> Result<String, String> {
        let imgs = self.images(false);
        let (path, note, with_image) = match mode {
            "nomor" => {
                let g = imgs
                    .iter()
                    .find(|i| i.no == no)
                    .ok_or(format!("tidak ada gambar nomor {} (buku punya {} gambar)", no, imgs.len()))?;
                (g.path.clone(), format!("Sampul diganti dengan gambar nomor {}", no), true)
            }
            "file" => {
                let d = file.ok_or("file sampul kosong")?;
                let (p, _) = self.add_image_file(&d, "sampul")?;
                (p, "Sampul diganti dengan gambar pilihanmu".to_string(), true)
            }
            "buat" => (self.add_cover_svg(author), "Sampul teks (judul dan penulis) dibuat".to_string(), false),
            "hapus" => return self.remove_cover(),
            // sampul teks yang sudah digambar jadi PNG oleh aplikasi (lebih kompatibel daripada SVG); halaman sampul tetap judul + penulis sebagai teks
            "buat_png" => {
                let d = file.ok_or("gambar sampul kosong")?;
                let (p, _) = self.add_image_file(&d, "sampul_teks")?;
                (p, "Sampul teks (judul dan penulis) dibuat".to_string(), false)
            }
            "otomatis" => {
                if self.cover_path().filter(|p| self.index.contains_key(p)).is_some() {
                    return Ok("Sampul sudah ada, tidak dibuat ulang".to_string());
                }
                match self.pick_random(&imgs) {
                    Some(p) => (p, "Belum ada sampul, jadi dipilih satu gambar buku secara acak".to_string(), true),
                    None => (self.add_cover_svg(author), "Belum ada sampul, jadi dibuatkan sampul teks".to_string(), false),
                }
            }
            _ => match self.pick_random(&imgs) {
                Some(p) => {
                    let no = imgs.iter().find(|i| i.path == p).map(|i| i.no).unwrap_or(0);
                    (p, format!("Sampul dipilih acak: gambar nomor {}", no), true)
                }
                None => (self.add_cover_svg(author), "Tidak ada gambar yang cocok, jadi dibuatkan sampul teks".to_string(), false),
            },
        };
        let detail = self.apply_cover(&path, author, with_image)?;
        Ok(format!("{}\n{}", note, detail))
    }

    // ------------------------------------------------------------ hapus judul / sampul
    fn remove_file(&mut self, path: &str) {
        let pos = self.index.get(path).copied();
        if let Some(i) = pos {
            self.files.remove(i);
            self.index.clear();
            for (k, f) in self.files.iter().enumerate() {
                self.index.insert(f.0.clone(), k);
            }
        }
    }

    /// Buang item manifest untuk jalur-jalur ini; kembalikan id item yang dibuang.
    fn drop_items(&mut self, gone: &HashSet<String>) -> HashSet<String> {
        let dir = self.opf_dir();
        let mut ids: HashSet<String> = HashSet::new();
        let item_re = Regex::new(r"(?is)<item\b[^>]*>(?:\s*</item>)?").unwrap();
        let opf = self.opf();
        let out = item_re
            .replace_all(&opf, |c: &regex::Captures| {
                let t = c[0].to_string();
                if let Some(h) = attr(&t, "href") {
                    if gone.contains(&join_path(&dir, &h)) {
                        if let Some(id) = attr(&t, "id") {
                            ids.insert(id);
                        }
                        return String::new();
                    }
                }
                t
            })
            .to_string();
        self.set_opf(out);
        ids
    }

    fn clear_cover_flags(&mut self) {
        let item_re = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
        let prop_re = Regex::new(r#"\sproperties\s*=\s*(?:"[^"]*"|'[^']*')"#).unwrap();
        let opf = self.opf();
        let mut out = item_re
            .replace_all(&opf, |c: &regex::Captures| {
                let t = c[0].to_string();
                let props = attr(&t, "properties").unwrap_or_default();
                if !props.split_whitespace().any(|w| w == "cover-image") {
                    return t;
                }
                let words: Vec<&str> = props.split_whitespace().filter(|w| *w != "cover-image").collect();
                let base = prop_re.replace(&t, regex::NoExpand("")).to_string();
                if words.is_empty() {
                    return base;
                }
                let end = if base.ends_with("/>") { 2 } else { 1 };
                format!("{} properties=\"{}\"{}", &base[..base.len() - end], words.join(" "), &base[base.len() - end..])
            })
            .to_string();
        let meta_re = Regex::new(r#"(?is)<meta\b[^>]*name\s*=\s*["']cover["'][^>]*/?>"#).unwrap();
        out = meta_re.replace_all(&out, "").to_string();
        let ref_re = Regex::new(r#"(?is)<reference\b[^>]*type\s*=\s*["']cover["'][^>]*/?>"#).unwrap();
        out = ref_re.replace_all(&out, "").to_string();
        self.set_opf(out);
    }

    /// Hapus bab-bab dari buku: spine, manifest, daftar isi, berkas, dan gambar yatim.
    /// `keep` = jalur yang tidak boleh ikut terhapus (mis. gambar sampul).
    fn remove_chapters(&mut self, gone: &HashSet<String>, keep: &HashSet<String>) -> Result<(), String> {
        let left = self.chapters.iter().filter(|c| !gone.contains(*c)).count();
        if left == 0 {
            return Err("tidak boleh menghapus semua bab".to_string());
        }
        let dir = self.opf_dir();

        // sumber daya yang dipakai bab yang dibuang (kandidat gambar yatim)
        let ref_re = Regex::new(r#"(?is)(?:src|href)\s*=\s*["']([^"'#?]+)"#).unwrap();
        let mut cand: HashSet<String> = HashSet::new();
        for g in gone.iter() {
            let t = self.text(g).unwrap_or_default();
            for c in ref_re.captures_iter(&t) {
                cand.insert(join_path(dir_of(g), &c[1]));
            }
        }

        // manifest + spine + guide
        let ids = self.drop_items(gone);
        let itemref_re = Regex::new(r"(?is)<itemref\b[^>]*>").unwrap();
        let guide_re = Regex::new(r"(?is)<reference\b[^>]*>").unwrap();
        let opf = self.opf();
        let opf = itemref_re
            .replace_all(&opf, |c: &regex::Captures| {
                let t = c[0].to_string();
                match attr(&t, "idref") {
                    Some(id) if ids.contains(&id) => String::new(),
                    _ => t,
                }
            })
            .to_string();
        let opf = guide_re
            .replace_all(&opf, |c: &regex::Captures| {
                let t = c[0].to_string();
                match attr(&t, "href") {
                    Some(h) if gone.contains(&join_path(&dir, &h)) => String::new(),
                    _ => t,
                }
            })
            .to_string();
        self.set_opf(opf);

        // daftar isi (nav + ncx)
        let a_re = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["']"#).unwrap();
        let content_re = Regex::new(r#"(?is)<content\b[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap();
        if let Some(np) = self.nav_path.clone() {
            if let Some(t) = self.text(&np) {
                let mut nt = prune_tree(&t, "li", &a_re, dir_of(&np), gone);
                let empty_list = Regex::new(r"(?is)<(?:ol|ul)\b[^>]*>\s*</(?:ol|ul)>").unwrap();
                for _ in 0..6 {
                    let next = empty_list.replace_all(&nt, "").to_string();
                    if next == nt {
                        break;
                    }
                    nt = next;
                }
                self.set_file(&np, nt.into_bytes());
            }
        }
        if let Some(np) = self.ncx_path.clone() {
            if let Some(t) = self.text(&np) {
                let nt = prune_tree(&t, "navPoint", &content_re, dir_of(&np), gone);
                self.set_file(&np, nt.into_bytes());
            }
        }

        // daftar bab + indeks daftar isi internal
        let old = self.chapters.clone();
        let remaining: Vec<String> = old.iter().filter(|c| !gone.contains(*c)).cloned().collect();
        let mut toc2: Vec<TocItem> = Vec::new();
        for t in self.toc.iter() {
            if let Some(p) = old.get(t.idx) {
                if let Some(ni) = remaining.iter().position(|c| c == p) {
                    toc2.push(TocItem { title: t.title.clone(), idx: ni });
                }
            }
        }
        self.toc = toc2;
        self.chapters = remaining;

        // berkas bab
        for g in gone.iter() {
            self.remove_file(g);
        }

        // gambar yang tak dipakai lagi
        let url_re = Regex::new(r#"(?i)url\(\s*["']?([^"')#?]+)"#).unwrap();
        let mut used: HashSet<String> = HashSet::new();
        for (p, d) in self.files.iter() {
            let low = p.to_lowercase();
            if low.ends_with(".xhtml") || low.ends_with(".html") || low.ends_with(".htm") || low.ends_with(".css") || low.ends_with(".svg") || low.ends_with(".opf") {
                let t = String::from_utf8_lossy(d).to_string();
                for c in ref_re.captures_iter(&t) {
                    used.insert(join_path(dir_of(p), &c[1]));
                }
                for c in url_re.captures_iter(&t) {
                    used.insert(join_path(dir_of(p), &c[1]));
                }
            }
        }
        let cover = self.cover_path();
        let mut orphans: HashSet<String> = HashSet::new();
        for c in cand.iter() {
            if !self.index.contains_key(c) || used.contains(c) || keep.contains(c) || Some(c) == cover.as_ref() {
                continue;
            }
            if mime_for(c).starts_with("image/") {
                orphans.insert(c.clone());
            }
        }
        if !orphans.is_empty() {
            self.drop_items(&orphans);
            for o in orphans.iter() {
                self.remove_file(o);
            }
        }
        Ok(())
    }

    /// Judul tingkat-1 di daftar isi beserta rentang bab: (judul, bab awal, bab akhir tidak termasuk).
    pub fn judul_list(&self) -> Vec<(String, usize, usize)> {
        let mut tops = self.top_level();
        if tops.is_empty() {
            for t in self.toc.iter() {
                tops.push((t.title.clone(), t.idx));
            }
            tops.sort_by_key(|x| x.1);
            tops.dedup_by_key(|x| x.1);
        }
        let n = self.chapters.len();
        let mut out: Vec<(String, usize, usize)> = Vec::new();
        for k in 0..tops.len() {
            let to = if k + 1 < tops.len() { tops[k + 1].1 } else { n };
            out.push((tops[k].0.clone(), tops[k].1, to));
        }
        out
    }

    pub fn cover_exists(&self) -> bool {
        self.cover_path().filter(|p| self.index.contains_key(p)).is_some()
    }

    pub fn hapus_judul(&mut self, nums: &[usize], protect: Option<&str>) -> Result<String, String> {
        let list = self.judul_list();
        if list.is_empty() {
            return Err("daftar isi kosong, tidak ada judul yang bisa dihapus".to_string());
        }
        let mut gone: HashSet<String> = HashSet::new();
        let mut names: Vec<String> = Vec::new();
        for &no in nums {
            if no == 0 || no > list.len() {
                return Err(format!("tidak ada judul nomor {} (buku punya {} judul)", no, list.len()));
            }
            let (title, from, to) = list[no - 1].clone();
            for c in self.chapters[from..to].iter() {
                gone.insert(c.clone());
            }
            names.push(format!("{} ({})", no, title));
        }
        let before = self.chapters.len();
        let mut keep: HashSet<String> = HashSet::new();
        if let Some(p) = protect {
            keep.insert(p.to_string());
        }
        self.remove_chapters(&gone, &keep)?;
        Ok(format!("hapus judul: {}; {} dari {} bab dibuang", names.join(", "), gone.len(), before))
    }

    pub fn set_cover_from_path(&mut self, path: &str, note: &str) -> Result<String, String> {
        self.apply_cover(path, "", true)?;
        Ok(note.to_string())
    }

    pub fn remove_cover(&mut self) -> Result<String, String> {
        // jalur gambar sampul (bisa tidak ada, mis. tinggal halaman sampul teks yang yatim)
        let cp: Option<String> = self.cover_path().filter(|p| self.index.contains_key(p));
        let body_re = Regex::new(r"(?is)<body[^>]*>(.*)</body>").unwrap();
        let img_re = Regex::new(r"(?is)<(?:img|image)\b[^>]*>").unwrap();
        let first_ch = self.chapters.first().cloned();
        let mut pages: HashSet<String> = HashSet::new();
        let mut strip_img: Vec<String> = Vec::new();   // halaman depan bergambar sampul + teks panjang: hanya gambarnya dibuang
        let rc_dir = self.opf_dir();
        let rc_guide_re = Regex::new(r"(?is)<reference\b[^>]*>").unwrap();
        let rc_opf = self.opf();
        let mut rc_guide: Option<String> = None;
        for m in rc_guide_re.find_iter(&rc_opf) {
            let tag = m.as_str();
            if attr(tag, "type").map_or(false, |v| v.eq_ignore_ascii_case("cover")) {
                if let Some(h) = attr(tag, "href") {
                    rc_guide = Some(join_path(&rc_dir, h.split('#').next().unwrap_or("")));
                }
            }
        }
        let rc_names = ["cover", "cover_page", "coverpage", "cover-page", "sampul", "halaman_sampul", "front", "frontcover", "front_cover", "titlepage", "title_page", "title-page"];
        for (pos, ch) in self.chapters.clone().into_iter().enumerate() {
            let t = self.text(&ch).unwrap_or_default();
            let body = body_re.captures(&t).map(|c| c[1].to_string()).unwrap_or_default();
            let mut n_img = 0usize;
            let mut hit = false;
            for m in img_re.find_iter(&body) {
                n_img += 1;
                let tag = m.as_str();
                let src = attr(tag, "src").or_else(|| attr(tag, "xlink:href")).or_else(|| attr(tag, "href"));
                if let (Some(s), Some(c)) = (src, cp.as_ref()) {
                    if join_path(dir_of(&ch), &s) == *c {
                        hit = true;
                    }
                }
            }
            let ours = t.contains("<body class=\"cover\">");   // halaman sampul buatan aplikasi (bisa hanya teks, judul panjang pun)
            let short = strip_tags(&body).trim().chars().count() < 60;
            let rc_stem = ch.rsplit('/').next().unwrap_or("").rsplit_once('.').map(|x| x.0.to_string()).unwrap_or_default().to_lowercase();
            let rc_named = rc_names.contains(&rc_stem.as_str())
                || rc_guide.as_deref() == Some(ch.as_str())
                || t.contains("epub:type=\"cover\"")
                || t.contains("epub:type='cover'");
            // halaman isi biasa (ilustrasi di tengah buku) yang kebetulan memakai gambar yang sama dengan sampul tidak ikut dihapus
            if ours || (hit && n_img == 1 && short && (pos < 2 || rc_named)) {
                pages.insert(ch.clone());
            } else if hit && n_img == 1 && first_ch.as_ref() == Some(&ch) {
                strip_img.push(ch.clone());
            }
        }
        if pages.is_empty() && strip_img.is_empty() && cp.is_none() {
            return Ok("Buku ini tidak punya sampul, tidak ada yang diubah".to_string());
        }
        for ch in strip_img.iter() {
            let t = self.text(ch).unwrap_or_default();
            let nt = img_re.replace_all(&t, "").to_string();
            self.set_file(ch, nt.into_bytes());
        }
        let n_pages = pages.len();
        self.clear_cover_flags();
        if !pages.is_empty() {
            self.remove_chapters(&pages, &HashSet::new())?;
        }
        let cp = match cp {
            Some(p) => p,
            None => {
                return Ok(if n_pages > 0 {
                    format!("Sampul dihapus\n{} halaman sampul ikut dibuang", n_pages)
                } else {
                    "Sampul dihapus".to_string()
                })
            }
        };
        // hapus gambarnya bila tidak dipakai di bab lain
        let still = {
            let name = cp.rsplit('/').next().unwrap_or("").to_string();
            let mut found = false;
            for ch in self.chapters.iter() {
                if let Some(t) = self.text(ch) {
                    if !name.is_empty() && t.contains(&name) {
                        found = true;
                        break;
                    }
                }
            }
            found
        };
        if !still {
            let mut one: HashSet<String> = HashSet::new();
            one.insert(cp.clone());
            self.drop_items(&one);
            self.remove_file(&cp);
        }
        let img_note = if still { "Gambar sampulnya tetap ada karena masih dipakai di bab" } else { "Gambar sampulnya dibuang dari buku" };
        Ok(if n_pages > 0 {
            format!("Sampul dihapus\n{} halaman sampul ikut dibuang. {}", n_pages, img_note)
        } else {
            format!("Sampul dihapus\n{}", img_note)
        })
    }

    // ------------------------------------------------------------ spasi
    fn html_docs(&self) -> Vec<String> {
        let dir = self.opf_dir();
        let mut v: Vec<String> = Vec::new();
        for t in self.item_tags() {
            if attr(&t, "media-type").map_or(false, |m| m.contains("html")) {
                if let Some(h) = attr(&t, "href") {
                    let p = join_path(&dir, &h);
                    if self.index.contains_key(&p) && !v.contains(&p) {
                        v.push(p);
                    }
                }
            }
        }
        v
    }

    pub fn spasi(&mut self, gap: f32, lh: f32, rata: bool) -> String {
        let css_path = self.in_opf_dir("spasi_wattpad.css");
        self.set_file(&css_path, make_css(gap, lh, rata).into_bytes());
        self.add_item(&css_path, "text/css", None);
        // sisa isian bawaan versi lama skrip
        let legacy = Regex::new(r"(?i)<(?:\w+:)?creator\b[^>]*>\s*Tidak diketahui\s*</(?:\w+:)?creator>\s*").unwrap();
        let opf = self.opf();
        if legacy.is_match(&opf) {
            self.set_opf(legacy.replace_all(&opf, "").to_string());
        }
        let mut st = SpStats { empty: 0, split: 0, files: 0 };
        for p in self.html_docs() {
            if let Some(t) = self.text(&p) {
                let href = rel_path(dir_of(&p), &css_path);
                let nt = clean_html(&t, &href, &mut st);
                st.files += 1;
                if nt != t {
                    self.set_file(&p, nt.into_bytes());
                }
            }
        }
        format!(
            "spasi: {} halaman diproses, {} paragraf kosong dibuang, {} pemisah <br> jadi paragraf",
            st.files, st.empty, st.split
        )
    }

    // ------------------------------------------------------------ pisah
    /// Entri daftar isi tingkat-1: (judul, nomor bab).
    fn top_level(&self) -> Vec<(String, usize)> {
        let mut out: Vec<(String, usize)> = Vec::new();
        let idx_of = |base: &str, href: &str| -> Option<usize> {
            let p = join_path(dir_of(base), href);
            self.chapters.iter().position(|c| *c == p)
        };
        if let Some(np) = self.nav_path.as_ref().filter(|p| self.index.contains_key(p.as_str())) {
            let t0 = self.text(np).unwrap_or_default();
            let re_nav_toc = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#).unwrap();
            let re_nav_any = Regex::new(r"(?is)<nav\b.*?</nav>").unwrap();
            let t = re_nav_toc
                .find(&t0)
                .or_else(|| re_nav_any.find(&t0))
                .map(|m| m.as_str().to_string())
                .unwrap_or_else(|| t0.clone());
            let tok = Regex::new(r#"(?is)<(/?)(ol|ul)\b[^>]*>|<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>"#).unwrap();
            let mut depth = 0i32;
            for c in tok.captures_iter(&t) {
                if c.get(2).is_some() {
                    if c[1].is_empty() { depth += 1 } else { depth -= 1 }
                } else if depth == 1 {
                    let name = strip_tags(&c[4]);
                    if let Some(i) = idx_of(np, &c[3]) {
                        if !name.is_empty() {
                            out.push((name, i));
                        }
                    }
                }
            }
        } else if let Some(np) = self.ncx_path.as_ref().filter(|p| self.index.contains_key(p.as_str())) {
            let t = self.text(np).unwrap_or_default();
            let tok = Regex::new(r#"(?is)(<navPoint\b[^>]*>)|(</navPoint>)|<text>(.*?)</text>|<content\b[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap();
            let mut stack: Vec<Option<String>> = Vec::new();
            for c in tok.captures_iter(&t) {
                if c.get(1).is_some() {
                    stack.push(None);
                } else if c.get(2).is_some() {
                    stack.pop();
                } else if let Some(tx) = c.get(3) {
                    if let Some(top) = stack.last_mut() {
                        if top.is_none() {
                            *top = Some(strip_tags(tx.as_str()));
                        }
                    }
                } else if let Some(src) = c.get(4) {
                    if stack.len() == 1 {
                        if let Some(Some(name)) = stack.last() {
                            if let Some(i) = idx_of(np, src.as_str()) {
                                out.push((name.clone(), i));
                            }
                        }
                    }
                }
            }
        }
        out.sort_by_key(|x| x.1);
        out.dedup_by_key(|x| x.1);
        out
    }

    pub fn pisah(&self) -> Result<Vec<(String, Vec<u8>)>, String> {
        let tops = self.top_level();
        if tops.len() < 2 {
            return Err("daftar isi tidak bertingkat atau hanya berisi 1 judul; tidak ada yang bisa dipisah".into());
        }
        self.pisah_tops(tops)
    }

    /// Pisah per N bab (urutan baca), untuk buku yang daftar isinya datar.
    pub fn pisah_n(&self, n: usize) -> Result<Vec<(String, Vec<u8>)>, String> {
        if n == 0 {
            return Err("jumlah bab per buku harus lebih dari 0".into());
        }
        let total = self.chapters.len();
        if total <= n {
            return Err(format!("buku hanya punya {} bab, tidak perlu dipisah per {} bab", total, n));
        }
        let mut tops: Vec<(String, usize)> = Vec::new();
        let mut start = 0usize;
        let mut k = 0usize;
        while start < total {
            let end = (start + n).min(total);
            let label = if self.title.is_empty() {
                format!("Bagian {} (bab {}-{})", k + 1, start + 1, end)
            } else {
                format!("{} - Bagian {} (bab {}-{})", self.title, k + 1, start + 1, end)
            };
            tops.push((label, start));
            start = end;
            k += 1;
        }
        self.pisah_tops(tops)
    }

    fn pisah_tops(&self, tops: Vec<(String, usize)>) -> Result<Vec<(String, Vec<u8>)>, String> {
        let ref_re = Regex::new(r#"(?is)(?:src|href)\s*=\s*["']([^"'#?]+)"#).unwrap();
        let skip: HashSet<String> = [Some(self.opf_path.clone()), self.nav_path.clone(), self.ncx_path.clone()].into_iter().flatten().collect();
        let chapter_set: HashSet<&String> = self.chapters.iter().collect();
        let mut result = Vec::new();
        for (k, (title, start)) in tops.iter().enumerate() {
            let from = if k == 0 { 0 } else { *start };
            let to = tops.get(k + 1).map(|x| x.1).unwrap_or(self.chapters.len());
            let spine: Vec<String> = self.chapters[from..to].to_vec();
            let mut refs: HashSet<String> = HashSet::new();
            for ch in &spine {
                let t = self.text(ch).unwrap_or_default();
                for c in ref_re.captures_iter(&t) {
                    refs.insert(join_path(dir_of(ch), &c[1]));
                }
            }
            let mut files: Vec<(String, Vec<u8>)> = Vec::new();
            for (p, d) in &self.files {
                if p == "mimetype" || p.starts_with("META-INF/") || skip.contains(p) {
                    continue;
                }
                let ext = p.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
                let keep = if chapter_set.contains(p) {
                    spine.contains(p)
                } else {
                    refs.contains(p) || matches!(ext.as_str(), "css" | "ttf" | "otf" | "woff" | "woff2")
                };
                if keep {
                    files.push((p.clone(), d.clone()));
                }
            }
            let toc: Vec<TocNode> = self
                .toc
                .iter()
                .filter(|t| t.idx >= from && t.idx < to)
                .map(|t| TocNode { title: t.title.clone(), href: self.chapters[t.idx].clone(), children: vec![] })
                .collect();
            let toc = if toc.is_empty() {
                vec![TocNode { title: title.clone(), href: spine[0].clone(), children: vec![] }]
            } else {
                toc
            };
            let g = Gen { title: title.clone(), author: self.creator(), lang: String::new(), files, spine, toc, cover: None };
            let bytes = build(&g)?;
            let safe: String = title.chars().map(|c| if "\\/:*?\"<>|".contains(c) { '_' } else { c }).take(80).collect();
            result.push((format!("{:02} - {}.epub", k + 1, safe.trim()), bytes));
        }
        Ok(result)
    }
}

/// Buang elemen bersarang (<li> pada nav, <navPoint> pada ncx) yang tautan pertamanya
/// menuju salah satu berkas di `gone`. Anak-anaknya ikut terbuang bersama induknya.
fn prune_tree(t: &str, name: &str, first_ref: &Regex, base: &str, gone: &HashSet<String>) -> String {
    let tok = Regex::new(&format!(r"(?is)<{n}\b[^>]*>|</{n}\s*>", n = name)).unwrap();
    let toks: Vec<(usize, usize, bool)> = tok.find_iter(t).map(|m| (m.start(), m.end(), m.as_str().starts_with("</"))).collect();
    let mut cuts: Vec<(usize, usize)> = Vec::new();
    let mut i = 0usize;
    while i < toks.len() {
        if toks[i].2 {
            i += 1;
            continue;
        }
        let mut depth = 0i32;
        let mut j = i;
        let mut end: Option<usize> = None;
        while j < toks.len() {
            if toks[j].2 {
                depth -= 1;
                if depth == 0 {
                    end = Some(j);
                    break;
                }
            } else {
                depth += 1;
            }
            j += 1;
        }
        let jend = match end {
            Some(e) => e,
            None => break,
        };
        // bagian milik elemen ini saja (sampai anak pertama bila ada)
        let own_end = if i + 1 < jend && !toks[i + 1].2 { toks[i + 1].0 } else { toks[jend].0 };
        let own = &t[toks[i].0..own_end];
        let hit = match first_ref.captures(own).and_then(|c| c.get(1)) {
            Some(m) => gone.contains(&join_path(base, m.as_str())),
            None => false,
        };
        if hit {
            cuts.push((toks[i].0, toks[jend].1));
            i = jend + 1;
        } else {
            i += 1;
        }
    }
    let mut out = String::new();
    let mut pos = 0usize;
    for (a, b) in cuts {
        out.push_str(&t[pos..a]);
        pos = b;
    }
    out.push_str(&t[pos..]);
    out
}

/// Gabungkan beberapa buku: tiap buku ditaruh di folder b1/, b2/, ... supaya jalur relatifnya tetap valid.
pub fn gabung(books: &[Book], title: &str, with_chapters: bool) -> Result<Vec<u8>, String> {
    if books.is_empty() {
        return Err("belum ada buku untuk digabung".into());
    }
    let mut files: Vec<(String, Vec<u8>)> = Vec::new();
    let mut spine: Vec<String> = Vec::new();
    let mut toc: Vec<TocNode> = Vec::new();
    for (k, b) in books.iter().enumerate() {
        let pre = format!("b{}/", k + 1);
        let skip: HashSet<String> = [Some(b.opf_path.clone()), b.nav_path.clone(), b.ncx_path.clone()].into_iter().flatten().collect();
        for (p, d) in &b.files {
            if p == "mimetype" || p.starts_with("META-INF/") || skip.contains(p) {
                continue;
            }
            files.push((format!("{}{}", pre, p), d.clone()));
        }
        for c in &b.chapters {
            spine.push(format!("{}{}", pre, c));
        }
        if b.chapters.is_empty() {
            continue;
        }
        let name = if b.title.is_empty() { format!("Buku {}", k + 1) } else { b.title.clone() };
        let mut children: Vec<TocNode> = if with_chapters {
            b.toc.iter().map(|t| TocNode { title: t.title.clone(), href: format!("{}{}", pre, b.chapters[t.idx]), children: vec![] }).collect()
        } else {
            vec![]
        };
        // buku dengan satu bab saja: jangan tampilkan judul bab di bawah judul buku, nanti dobel
        if children.len() <= 1 {
            children.clear();
        }
        toc.push(TocNode { title: name, href: format!("{}{}", pre, b.chapters[0]), children });
    }
    let cover = books[0].cover_path().map(|c| format!("b1/{}", c));
    let author = books[0].creator();
    build(&Gen { title: title.to_string(), author, lang: String::new(), files, spine, toc, cover })
}

/// Sisipkan buku-buku `baru` sebagai judul tingkat-1 baru tepat setelah judul nomor `after`
/// (0 = paling awal, sebelum judul 1). Buku dasar dibangun ulang dengan susunan daftar isi bertingkat
/// (judul -> bab); tiap buku baru ditaruh di folder sisip1/, sisip2/, ... supaya jalur relatifnya aman.
pub fn tambah_judul(base: &Book, baru: &[Book], names: &[String], after: usize) -> Result<(Vec<u8>, String), String> {
    if baru.is_empty() {
        return Err("belum ada EPUB yang dipilih untuk ditambahkan".into());
    }
    let list = base.judul_list();
    if list.is_empty() {
        return Err("daftar isi kosong, tidak ada judul sebagai patokan posisi".into());
    }
    if after > list.len() {
        return Err(format!("tidak ada judul nomor {} (buku punya {} judul)", after, list.len()));
    }
    let skip_of = |b: &Book| -> HashSet<String> {
        [Some(b.opf_path.clone()), b.nav_path.clone(), b.ncx_path.clone()].into_iter().flatten().collect()
    };
    let mut files: Vec<(String, Vec<u8>)> = Vec::new();
    let skip = skip_of(base);
    for (p, d) in &base.files {
        if p == "mimetype" || p.starts_with("META-INF/") || skip.contains(p) {
            continue;
        }
        files.push((p.clone(), d.clone()));
    }
    for (k, b) in baru.iter().enumerate() {
        let pre = format!("sisip{}/", k + 1);
        let sk = skip_of(b);
        for (p, d) in &b.files {
            if p == "mimetype" || p.starts_with("META-INF/") || sk.contains(p) {
                continue;
            }
            files.push((format!("{}{}", pre, p), d.clone()));
        }
    }

    let mut spine: Vec<String> = Vec::new();
    let mut toc: Vec<TocNode> = Vec::new();
    let add_new = |spine: &mut Vec<String>, toc: &mut Vec<TocNode>| {
        for (k, b) in baru.iter().enumerate() {
            if b.chapters.is_empty() {
                continue;
            }
            let pre = format!("sisip{}/", k + 1);
            for c in &b.chapters {
                spine.push(format!("{}{}", pre, c));
            }
            let name = names
                .get(k)
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .or_else(|| Some(b.title.clone()).filter(|s| !s.is_empty()))
                .unwrap_or_else(|| format!("Judul baru {}", k + 1));
            let children: Vec<TocNode> = b
                .toc
                .iter()
                .map(|t| TocNode { title: t.title.clone(), href: format!("{}{}", pre, b.chapters[t.idx]), children: vec![] })
                .collect();
            toc.push(TocNode { title: name, href: format!("{}{}", pre, b.chapters[0]), children });
        }
    };

    if after == 0 {
        add_new(&mut spine, &mut toc);
    }
    for (k, (title, orig_from, to)) in list.iter().enumerate() {
        let from = if k == 0 { 0 } else { *orig_from };
        for c in &base.chapters[from..*to] {
            spine.push(c.clone());
        }
        let mut skipped_self = false;
        let children: Vec<TocNode> = base
            .toc
            .iter()
            .filter(|t| t.idx >= *orig_from && t.idx < *to)
            .filter(|t| {
                if !skipped_self && t.idx == *orig_from && t.title == *title {
                    skipped_self = true;
                    false
                } else {
                    true
                }
            })
            .map(|t| TocNode { title: t.title.clone(), href: base.chapters[t.idx].clone(), children: vec![] })
            .collect();
        toc.push(TocNode { title: title.clone(), href: base.chapters[*orig_from].clone(), children });
        if k + 1 == after {
            add_new(&mut spine, &mut toc);
        }
    }
    let cover = base.cover_path().filter(|p| base.index.contains_key(p));
    let g = Gen { title: base.title.clone(), author: base.creator(), lang: String::new(), files, spine, toc, cover };
    let bytes = build(&g)?;
    let pos = if after == 0 { "di paling awal".to_string() } else { format!("setelah judul {} ({})", after, list[after - 1].0) };
    Ok((bytes, format!("tambah judul: {} EPUB disisipkan {}", baru.len(), pos)))
}

// ====================================================================== susun ulang judul
// Urutkan ulang judul, ganti nama judul, dan hapus bab satu per satu (bukan per judul).

#[derive(Deserialize, Default)]
#[serde(default)]
pub struct SusunItem {
    pub no: usize,         // nomor judul asli (mulai 1)
    pub nama: String,      // nama baru ("" = tidak diganti)
    pub hapus: Vec<usize>, // nomor bab (mulai 0, urutan baca) yang dibuang
}

#[derive(Deserialize, Default)]
#[serde(default)]
pub struct Susunan {
    pub urut: Vec<SusunItem>,
}

/// Bangun ulang buku dengan susunan judul baru. Bab sebelum judul pertama (halaman depan) tetap di awal.
pub fn susun_ulang(base: &Book, sp: &Susunan) -> Result<(Vec<u8>, String), String> {
    let list = base.judul_list();
    if list.is_empty() {
        return Err("daftar isi kosong, tidak ada judul yang bisa disusun".to_string());
    }
    let n = base.chapters.len();
    let mut order: Vec<(usize, String, HashSet<usize>)> = Vec::new();
    let mut seen: HashSet<usize> = HashSet::new();
    for it in &sp.urut {
        if it.no == 0 || it.no > list.len() {
            return Err(format!("tidak ada judul nomor {} (buku punya {} judul)", it.no, list.len()));
        }
        if !seen.insert(it.no) {
            return Err(format!("judul nomor {} muncul dua kali", it.no));
        }
        order.push((it.no, it.nama.trim().to_string(), it.hapus.iter().cloned().collect()));
    }
    for k in 1..=list.len() {
        if !seen.contains(&k) {
            order.push((k, String::new(), HashSet::new()));
        }
    }

    let pre_end = list[0].1.min(n);
    let mut gone: HashSet<String> = HashSet::new();
    let mut spine: Vec<String> = base.chapters[..pre_end].to_vec();
    let mut toc: Vec<TocNode> = Vec::new();
    let mut renamed = 0usize;
    let mut dropped_titles = 0usize;
    let mut dropped_chapters = 0usize;
    for (no, nama, hapus) in &order {
        let (title, from, to0) = list[*no - 1].clone();
        let to = to0.min(n);
        let mut kept: Vec<usize> = Vec::new();
        for c in from..to {
            if hapus.contains(&c) {
                gone.insert(base.chapters[c].clone());
                dropped_chapters += 1;
            } else {
                kept.push(c);
            }
        }
        if kept.is_empty() {
            dropped_titles += 1;
            continue;
        }
        for &c in &kept {
            spine.push(base.chapters[c].clone());
        }
        let shown = if nama.is_empty() { title.clone() } else { nama.clone() };
        if shown != title {
            renamed += 1;
        }
        let mut skipped_self = false;
        let children: Vec<TocNode> = base
            .toc
            .iter()
            .filter(|t| t.idx >= from && t.idx < to && !hapus.contains(&t.idx))
            .filter(|t| {
                if !skipped_self && t.idx == from && t.title == title {
                    skipped_self = true;
                    false
                } else {
                    true
                }
            })
            .map(|t| TocNode { title: t.title.clone(), href: base.chapters[t.idx].clone(), children: vec![] })
            .collect();
        toc.push(TocNode { title: shown, href: base.chapters[kept[0]].clone(), children });
    }
    if toc.is_empty() {
        return Err("tidak boleh membuang semua bab".to_string());
    }

    // gambar yang hanya dipakai bab yang dibuang ikut dibuang
    let ref_re = Regex::new(r#"(?is)(?:src|href)\s*=\s*["']([^"'#?]+)"#).unwrap();
    let url_re = Regex::new(r#"(?i)url\(\s*["']?([^"')#?]+)"#).unwrap();
    let skip: HashSet<String> = [Some(base.opf_path.clone()), base.nav_path.clone(), base.ncx_path.clone()].into_iter().flatten().collect();
    let mut cand: HashSet<String> = HashSet::new();
    for g in gone.iter() {
        let t = base.text(g).unwrap_or_default();
        for c in ref_re.captures_iter(&t) {
            cand.insert(join_path(dir_of(g), &c[1]));
        }
    }
    let mut used: HashSet<String> = HashSet::new();
    for (p, d) in base.files.iter() {
        if gone.contains(p) || skip.contains(p) {
            continue;
        }
        let low = p.to_lowercase();
        if low.ends_with(".xhtml") || low.ends_with(".html") || low.ends_with(".htm") || low.ends_with(".css") || low.ends_with(".svg") {
            let t = String::from_utf8_lossy(d).to_string();
            for c in ref_re.captures_iter(&t) {
                used.insert(join_path(dir_of(p), &c[1]));
            }
            for c in url_re.captures_iter(&t) {
                used.insert(join_path(dir_of(p), &c[1]));
            }
        }
    }
    let cover = base.cover_path();
    let mut orphans: HashSet<String> = HashSet::new();
    for c in cand.iter() {
        if !base.index.contains_key(c) || used.contains(c) || Some(c) == cover.as_ref() {
            continue;
        }
        if mime_for(c).starts_with("image/") {
            orphans.insert(c.clone());
        }
    }

    let mut files: Vec<(String, Vec<u8>)> = Vec::new();
    for (p, d) in &base.files {
        if p == "mimetype" || p.starts_with("META-INF/") || skip.contains(p) || gone.contains(p) || orphans.contains(p) {
            continue;
        }
        files.push((p.clone(), d.clone()));
    }
    let cover_ok = base.cover_path().filter(|p| files.iter().any(|f| &f.0 == p));
    let lang_re = Regex::new(r"(?is)<dc:language[^>]*>(.*?)</dc:language>").unwrap();
    let opf_text = base.opf();
    let lang = lang_re.captures(&opf_text).map(|c| strip_tags(&c[1])).unwrap_or_default();
    let n_titles = toc.len();
    let g = Gen { title: base.title.clone(), author: base.creator(), lang, files, spine, toc, cover: cover_ok };
    let bytes = build(&g)?;
    let mut note = format!(
        "susun ulang: {} judul, {} diganti nama, {} bab dibuang",
        n_titles, renamed, dropped_chapters
    );
    if dropped_titles > 0 {
        note.push_str(&format!(" ({} judul hilang karena semua babnya dibuang)", dropped_titles));
    }
    Ok((bytes, note))
}

// ====================================================================== ringkasan
#[derive(Serialize)]
pub struct Ringkas {
    pub bab: usize,
    pub judul: usize,
    pub gambar: usize,
    pub sampul: bool,
    pub daftar: Vec<(String, usize)>,
}

// ====================================================================== periksa & perbaiki
#[derive(Serialize, Clone)]
pub struct Masalah {
    pub jenis: String,
    pub lokasi: String,
    pub rincian: String,
}

fn eksternal(s: &str) -> bool {
    let l = s.trim().to_ascii_lowercase();
    l.is_empty()
        || l.starts_with('#')
        || l.starts_with("//")
        || ["data:", "http:", "https:", "mailto:", "tel:", "javascript:", "urn:", "epub:", "file:", "ftp:"]
            .iter()
            .any(|p| l.starts_with(*p))
}

/// Bab dianggap kosong bila tidak ada teks dan tidak ada gambar/media/tabel.
fn bab_kosong(t: &str) -> bool {
    let re_body = Regex::new(r"(?is)<body[^>]*>(.*)</body>").unwrap();
    let body = re_body.captures(t).map(|c| c[1].to_string()).unwrap_or_else(|| t.to_string());
    let media = Regex::new(r"(?is)<(?:img|image|svg|video|audio|object|iframe|canvas|math|table|hr)\b").unwrap();
    if media.is_match(&body) {
        return false;
    }
    let mut b = body;
    for pat in [r"(?is)<script\b.*?</script>", r"(?is)<style\b.*?</style>", r"(?s)<!--.*?-->"] {
        b = Regex::new(pat).unwrap().replace_all(&b, "").to_string();
    }
    let txt = Regex::new(r"<[^>]+>").unwrap().replace_all(&b, "").to_string();
    let txt = unescape(&txt).replace("&#160;", " ").replace("&#xa0;", " ").replace("&#xA0;", " ");
    txt.chars().all(|c| c.is_whitespace() || c == '\u{200b}' || c == '\u{feff}')
}

impl Book {
    pub fn ringkas(&self) -> Ringkas {
        let list = self.judul_list();
        Ringkas {
            bab: self.chapters.len(),
            judul: list.len(),
            gambar: self.images(false).len(),
            sampul: self.cover_exists(),
            daftar: list.into_iter().map(|(t, f, to)| (t, to.saturating_sub(f))).collect(),
        }
    }

    fn gambar_putus_di(&self, ch: &str, t: &str) -> Vec<String> {
        let dir = dir_of(ch);
        let mut out: Vec<String> = Vec::new();
        let re_img = Regex::new(r"(?is)<img\b[^>]*>").unwrap();
        for m in re_img.find_iter(t) {
            if let Some(s) = attr(m.as_str(), "src") {
                if !eksternal(&s) && !self.index.contains_key(&join_path(dir, &s)) {
                    out.push(s);
                }
            }
        }
        let re_svg = Regex::new(r"(?is)<image\b[^>]*>").unwrap();
        for m in re_svg.find_iter(t) {
            let tag = m.as_str();
            if let Some(s) = attr(tag, "xlink:href").or_else(|| attr(tag, "href")) {
                if !eksternal(&s) && !self.index.contains_key(&join_path(dir, &s)) {
                    out.push(s);
                }
            }
        }
        out
    }

    fn tautan_putus_di(&self, ch: &str, t: &str) -> Vec<String> {
        let dir = dir_of(ch);
        let mut out: Vec<String> = Vec::new();
        let re_a = Regex::new(r"(?is)<a\b[^>]*>").unwrap();
        for m in re_a.find_iter(t) {
            if let Some(h) = attr(m.as_str(), "href") {
                if !eksternal(&h) && !self.index.contains_key(&join_path(dir, &h)) {
                    out.push(h);
                }
            }
        }
        out
    }

    fn perbaiki_bab(&self, ch: &str, t: &str, n_img: &mut usize, n_link: &mut usize) -> String {
        let dir = dir_of(ch).to_string();
        let re_img = Regex::new(r"(?is)<img\b[^>]*>").unwrap();
        let s1 = re_img
            .replace_all(t, |c: &regex::Captures| {
                let tag = c[0].to_string();
                if let Some(s) = attr(&tag, "src") {
                    if !eksternal(&s) && !self.index.contains_key(&join_path(&dir, &s)) {
                        *n_img += 1;
                        return String::new();
                    }
                }
                tag
            })
            .to_string();
        let re_svg = Regex::new(r"(?is)<image\b[^>]*>(?:\s*</image>)?").unwrap();
        let s2 = re_svg
            .replace_all(&s1, |c: &regex::Captures| {
                let tag = c[0].to_string();
                if let Some(s) = attr(&tag, "xlink:href").or_else(|| attr(&tag, "href")) {
                    if !eksternal(&s) && !self.index.contains_key(&join_path(&dir, &s)) {
                        *n_img += 1;
                        return String::new();
                    }
                }
                tag
            })
            .to_string();
        let s2 = Regex::new(r"(?is)<svg\b[^>]*>\s*</svg>").unwrap().replace_all(&s2, "").to_string();
        let re_a = Regex::new(r"(?is)<a\b([^>]*)>(.*?)</a>").unwrap();
        re_a
            .replace_all(&s2, |c: &regex::Captures| {
                let attrs = c[1].to_string();
                if attrs.trim_end().ends_with('/') {
                    return c[0].to_string();
                }
                if let Some(h) = attr(&attrs, "href") {
                    if !eksternal(&h) && !self.index.contains_key(&join_path(&dir, &h)) {
                        *n_link += 1;
                        return c[2].to_string();
                    }
                }
                c[0].to_string()
            })
            .to_string()
    }

    /// Item manifest yang berkasnya tidak ada di zip: (id, jalur).
    fn manifest_hilang(&self) -> Vec<(String, String)> {
        let dir = self.opf_dir();
        let mut v: Vec<(String, String)> = Vec::new();
        for t in self.item_tags() {
            if let Some(h) = attr(&t, "href") {
                if eksternal(&h) {
                    continue;
                }
                let p = join_path(&dir, &h);
                if !self.index.contains_key(&p) {
                    v.push((attr(&t, "id").unwrap_or_default(), p));
                }
            }
        }
        v
    }

    /// Entri urutan baca yang idref-nya tidak ada di manifest.
    fn spine_yatim(&self) -> Vec<String> {
        let ids: HashSet<String> = self.item_tags().iter().filter_map(|t| attr(t, "id")).collect();
        let re = Regex::new(r"(?is)<itemref\b[^>]*>").unwrap();
        let opf = self.opf();
        let mut out: Vec<String> = Vec::new();
        for m in re.find_iter(&opf) {
            if let Some(id) = attr(m.as_str(), "idref") {
                if !ids.contains(&id) {
                    out.push(id);
                }
            }
        }
        out
    }

    /// Semua tautan di nav dan ncx (selain tautan luar): (dari nav?, href asli, jalur di zip).
    fn toc_targets(&self) -> Vec<(bool, String, String)> {
        let mut out: Vec<(bool, String, String)> = Vec::new();
        let a_re = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["']"#).unwrap();
        let content_re = Regex::new(r#"(?is)<content\b[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap();
        if let Some(np) = self.nav_path.clone() {
            if let Some(t) = self.text(&np) {
                for c in a_re.captures_iter(&t) {
                    if !eksternal(&c[1]) {
                        out.push((true, c[1].to_string(), join_path(dir_of(&np), &c[1])));
                    }
                }
            }
        }
        if let Some(np) = self.ncx_path.clone() {
            if let Some(t) = self.text(&np) {
                for c in content_re.captures_iter(&t) {
                    if !eksternal(&c[1]) {
                        out.push((false, c[1].to_string(), join_path(dir_of(&np), &c[1])));
                    }
                }
            }
        }
        out
    }

    /// Jalur tujuan daftar isi yang mati: berkasnya tidak ada atau bukan bagian urutan baca.
    fn toc_mati(&self) -> HashSet<String> {
        let mut dead: HashSet<String> = HashSet::new();
        let nav_self = self.nav_path.clone();
        for (_, _, path) in self.toc_targets() {
            if Some(&path) == nav_self.as_ref() {
                continue;
            }
            if !self.index.contains_key(&path) || !self.chapters.contains(&path) {
                dead.insert(path);
            }
        }
        dead
    }

    pub fn periksa(&self) -> Vec<Masalah> {
        let mut v: Vec<Masalah> = Vec::new();
        let mk = |jenis: &str, lokasi: &str, rincian: String| Masalah {
            jenis: jenis.to_string(),
            lokasi: lokasi.to_string(),
            rincian,
        };
        for (id, p) in self.manifest_hilang() {
            v.push(mk("manifest_hilang", &p, format!("item \"{}\" ada di manifest tetapi berkasnya tidak ada", id)));
        }
        for id in self.spine_yatim() {
            v.push(mk("spine_yatim", "content.opf", format!("urutan baca merujuk id \"{}\" yang tidak ada di manifest", id)));
        }
        for p in &self.chapters {
            let t = match self.text(p) {
                Some(t) => t,
                None => continue,
            };
            for s in self.gambar_putus_di(p, &t) {
                v.push(mk("gambar_putus", p, format!("gambar tidak ditemukan: {}", s)));
            }
            for h in self.tautan_putus_di(p, &t) {
                v.push(mk("tautan_putus", p, format!("tautan ke berkas yang tidak ada: {}", h)));
            }
            if bab_kosong(&t) {
                v.push(mk("bab_kosong", p, "bab tidak berisi teks maupun gambar".to_string()));
            }
        }
        let dead = self.toc_mati();
        for (is_nav, href, path) in self.toc_targets() {
            if dead.contains(&path) {
                let dari = if is_nav { "nav" } else { "ncx" };
                v.push(mk("toc_mati", dari, format!("daftar isi menuju {} (tidak ada / bukan bagian urutan baca)", href)));
            }
        }
        let hidup = self.toc_targets().iter().filter(|t| self.chapters.contains(&t.2)).count();
        if hidup == 0 && !self.chapters.is_empty() {
            v.push(mk("toc_kosong", "daftar isi", "daftar isi tidak punya satu pun entri yang valid".to_string()));
        }
        v
    }

    fn judul_bab(&self, ch: &str, n: usize) -> String {
        let t = self.text(ch).unwrap_or_default();
        for pat in [r"(?is)<h[1-3]\b[^>]*>(.*?)</h[1-3]>", r"(?is)<title[^>]*>(.*?)</title>"] {
            if let Some(c) = Regex::new(pat).unwrap().captures(&t) {
                let s = strip_tags(&c[1]);
                if !s.trim().is_empty() {
                    return s.trim().chars().take(120).collect();
                }
            }
        }
        format!("Bab {}", n)
    }

    /// Susun ulang daftar isi (nav + ncx) dari urutan bab. Mengembalikan jumlah entri.
    fn bangun_toc(&mut self) -> usize {
        let chs = self.chapters.clone();
        let items: Vec<(String, String)> = chs.iter().enumerate().map(|(i, c)| (self.judul_bab(c, i + 1), c.clone())).collect();
        let np = match self.nav_path.clone() {
            Some(p) => p,
            None => {
                let p = self.in_opf_dir("nav.xhtml");
                let base = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Daftar Isi</title></head><body><nav epub:type=\"toc\"></nav></body></html>";
                self.set_file(&p, base.as_bytes().to_vec());
                self.add_item(&p, "application/xhtml+xml", Some("nav"));
                self.nav_path = Some(p.clone());
                p
            }
        };
        let li: String = items
            .iter()
            .map(|(t, c)| format!("<li><a href=\"{}\">{}</a></li>", esc_attr(&rel_path(dir_of(&np), c)), esc_text(t)))
            .collect();
        let block = format!("<nav epub:type=\"toc\" id=\"toc\"><h1>Daftar Isi</h1><ol>{}</ol></nav>", li);
        let t = self.text(&np).unwrap_or_default();
        let re_nav_toc = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#).unwrap();
        let re_nav_any = Regex::new(r"(?is)<nav\b.*?</nav>").unwrap();
        let found = re_nav_toc.find(&t).or_else(|| re_nav_any.find(&t)).map(|m| (m.start(), m.end()));
        let mut nt = match found {
            Some((a, b)) => format!("{}{}{}", &t[..a], block, &t[b..]),
            None => match t.rfind("</body>") {
                Some(p) => format!("{}{}{}", &t[..p], block, &t[p..]),
                None => format!("{}{}", t, block),
            },
        };
        if !nt.contains("xmlns:epub") {
            nt = Regex::new(r"(?is)<html\b")
                .unwrap()
                .replace(&nt, regex::NoExpand("<html xmlns:epub=\"http://www.idpf.org/2007/ops\""))
                .to_string();
        }
        self.set_file(&np, nt.into_bytes());

        if let Some(nc) = self.ncx_path.clone() {
            if let Some(t) = self.text(&nc) {
                let pts: String = items
                    .iter()
                    .enumerate()
                    .map(|(k, (ti, c))| {
                        format!(
                            "<navPoint id=\"rp{0}\" playOrder=\"{0}\"><navLabel><text>{1}</text></navLabel><content src=\"{2}\"/></navPoint>",
                            k + 1,
                            esc_text(ti),
                            esc_attr(&rel_path(dir_of(&nc), c))
                        )
                    })
                    .collect();
                let map = format!("<navMap>{}</navMap>", pts);
                let re_map = Regex::new(r"(?is)<navMap\b[^>]*>.*?</navMap>").unwrap();
                let nt2 = re_map.replace(&t, regex::NoExpand(map.as_str())).to_string();
                if nt2 != t {
                    self.set_file(&nc, nt2.into_bytes());
                }
            }
        }
        items.len()
    }

    /// Perbaiki otomatis. Mengembalikan baris laporan.
    pub fn perbaiki(&mut self) -> Vec<String> {
        let mut rep: Vec<String> = Vec::new();

        // 1. manifest tanpa berkas, urutan baca yatim
        let hilang = self.manifest_hilang();
        let yatim = self.spine_yatim();
        if !hilang.is_empty() || !yatim.is_empty() {
            let gone: HashSet<String> = hilang.iter().map(|x| x.1.clone()).collect();
            let ids = self.drop_items(&gone);
            let yset: HashSet<String> = yatim.iter().cloned().collect();
            let itemref_re = Regex::new(r"(?is)<itemref\b[^>]*>").unwrap();
            let opf = self.opf();
            let opf = itemref_re
                .replace_all(&opf, |c: &regex::Captures| {
                    let t = c[0].to_string();
                    match attr(&t, "idref") {
                        Some(id) if ids.contains(&id) || yset.contains(&id) => String::new(),
                        _ => t,
                    }
                })
                .to_string();
            self.set_opf(opf);
            rep.push(format!(
                "manifest/urutan baca: {} item tanpa berkas dan {} entri yatim dibuang",
                hilang.len(),
                yatim.len()
            ));
        }

        // 2. gambar dan tautan putus di tiap bab
        let chs = self.chapters.clone();
        let mut ni = 0usize;
        let mut nl = 0usize;
        for p in &chs {
            if let Some(t) = self.text(p) {
                let nt = self.perbaiki_bab(p, &t, &mut ni, &mut nl);
                if nt != t {
                    self.set_file(p, nt.into_bytes());
                }
            }
        }
        if ni > 0 {
            rep.push(format!("{} gambar putus dibuang dari bab", ni));
        }
        if nl > 0 {
            rep.push(format!("{} tautan putus dilepas (teksnya dipertahankan)", nl));
        }

        // 3. bab kosong
        let mut kosong: HashSet<String> = HashSet::new();
        for p in &self.chapters {
            if let Some(t) = self.text(p) {
                if bab_kosong(&t) {
                    kosong.insert(p.clone());
                }
            }
        }
        if !kosong.is_empty() {
            let keep: HashSet<String> = HashSet::new();
            let jml = kosong.len();
            match self.remove_chapters(&kosong, &keep) {
                Ok(()) => rep.push(format!("{} bab kosong dihapus", jml)),
                Err(e) => rep.push(format!("[!] bab kosong tidak dihapus: {}", e)),
            }
        }

        // 4. entri daftar isi yang mati
        let dead = self.toc_mati();
        if !dead.is_empty() {
            let n_dead = self.toc_targets().iter().filter(|t| dead.contains(&t.2)).count();
            let a_re = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["']"#).unwrap();
            let content_re = Regex::new(r#"(?is)<content\b[^>]*src\s*=\s*["']([^"']+)["']"#).unwrap();
            let empty_list = Regex::new(r"(?is)<(?:ol|ul)\b[^>]*>\s*</(?:ol|ul)>").unwrap();
            if let Some(np) = self.nav_path.clone() {
                if let Some(t) = self.text(&np) {
                    let mut nt = prune_tree(&t, "li", &a_re, dir_of(&np), &dead);
                    for _ in 0..6 {
                        let next = empty_list.replace_all(&nt, "").to_string();
                        if next == nt {
                            break;
                        }
                        nt = next;
                    }
                    if nt != t {
                        self.set_file(&np, nt.into_bytes());
                    }
                }
            }
            if let Some(nc) = self.ncx_path.clone() {
                if let Some(t) = self.text(&nc) {
                    let nt = prune_tree(&t, "navPoint", &content_re, dir_of(&nc), &dead);
                    if nt != t {
                        self.set_file(&nc, nt.into_bytes());
                    }
                }
            }
            rep.push(format!("{} tautan daftar isi yang mati dibuang", n_dead));
        }

        // 5. daftar isi tanpa entri valid -> susun ulang dari bab
        let hidup = self.toc_targets().iter().filter(|t| self.chapters.contains(&t.2)).count();
        if hidup == 0 && !self.chapters.is_empty() {
            let n = self.bangun_toc();
            rep.push(format!("daftar isi kosong: disusun ulang dari {} bab", n));
        }

        if rep.is_empty() {
            rep.push("tidak ada masalah yang perlu diperbaiki".to_string());
        }
        rep
    }
}
