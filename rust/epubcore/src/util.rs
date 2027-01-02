use base64::{
    alphabet,
    engine::{general_purpose::{GeneralPurpose, GeneralPurposeConfig}, DecodePaddingMode},
    Engine,
};
use regex::Regex;
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

fn engine() -> GeneralPurpose {
    GeneralPurpose::new(
        &alphabet::STANDARD,
        GeneralPurposeConfig::new()
            .with_decode_padding_mode(DecodePaddingMode::Indifferent)
            .with_decode_allow_trailing_bits(true),
    )
}

pub fn b64(b: &[u8]) -> String {
    engine().encode(b)
}

pub fn b64_decode(s: &str) -> Vec<u8> {
    let clean: String = s.chars().filter(|c| !c.is_whitespace()).collect();
    engine().decode(clean.as_bytes()).unwrap_or_default()
}

fn hexv(a: u8, b: u8) -> Option<u8> {
    let h = char::from(a).to_digit(16)?;
    let l = char::from(b).to_digit(16)?;
    Some((h * 16 + l) as u8)
}

/// Decode quoted-printable. `s` dibaca sebagai latin1 (tiap char = 1 byte).
pub fn qp_decode(s: &str) -> Vec<u8> {
    let b: Vec<u8> = s.chars().map(|c| c as u32 as u8).collect();
    let mut o = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'=' {
            if i + 1 < b.len() && (b[i + 1] == b'\r' || b[i + 1] == b'\n') {
                i += if b[i + 1] == b'\r' && i + 2 < b.len() && b[i + 2] == b'\n' { 3 } else { 2 };
                continue;
            }
            if i + 2 < b.len() {
                if let Some(v) = hexv(b[i + 1], b[i + 2]) {
                    o.push(v);
                    i += 3;
                    continue;
                }
            }
        }
        o.push(b[i]);
        i += 1;
    }
    o
}

pub fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Some(v) = hexv(b[i + 1], b[i + 2]) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

pub fn dir_of(path: &str) -> &str {
    path.rsplit_once('/').map(|x| x.0).unwrap_or("")
}

/// Gabungkan href relatif dengan folder dasar di dalam zip.
pub fn join_path(base_dir: &str, href: &str) -> String {
    let cut = href.split(|c| c == '#' || c == '?').next().unwrap_or("");
    let h = percent_decode(cut);
    let mut parts: Vec<String> = if h.starts_with('/') {
        Vec::new()
    } else {
        base_dir.split('/').filter(|x| !x.is_empty()).map(String::from).collect()
    };
    for seg in h.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            s => parts.push(s.to_string()),
        }
    }
    parts.join("/")
}

/// Ambil nilai atribut dari satu tag. Tidak cocok dengan `data-src` saat mencari `src`.
pub fn attr(tag: &str, name: &str) -> Option<String> {
    // regex per nama atribut disimpan (dipanggil ribuan kali saat membaca manifest/halaman; compile ulang tiap panggilan itu mahal)
    static CACHE: OnceLock<Mutex<HashMap<String, Regex>>> = OnceLock::new();
    let cache = CACHE.get_or_init(|| Mutex::new(HashMap::new()));
    let re = {
        let mut m = cache.lock().unwrap_or_else(|e| e.into_inner());
        match m.get(name) {
            Some(r) => r.clone(),
            None => {
                let pat = format!(
                    r#"(?is)(?:^|[\s<]){}\s*=\s*(?:"([^"]*)"|'([^']*)')"#,
                    regex::escape(name)
                );
                let r = Regex::new(&pat).ok()?;
                m.insert(name.to_string(), r.clone());
                r
            }
        }
    };
    let c = re.captures(tag)?;
    c.get(1).or_else(|| c.get(2)).map(|m| m.as_str().to_string())
}

pub fn mime_for(path: &str) -> &'static str {
    let ext = path.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
    match ext.as_str() {
        "jpg" | "jpeg" | "jpe" => "image/jpeg",
        "png" => "image/png",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "bmp" => "image/bmp",
        "svg" => "image/svg+xml",
        _ => "application/octet-stream",
    }
}

pub fn esc_attr(s: &str) -> String {
    s.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;")
}

pub fn esc_text(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

pub fn unescape(s: &str) -> String {
    s.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
}

pub fn strip_tags(s: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"<[^>]+>").unwrap());
    unescape(re.replace_all(s, "").trim())
}

/// Buang blok dari `open` sampai `close` pertama (tanpa regex besar).
pub fn strip_blocks(h: &str, open: &str, close: &str) -> String {
    let mut out = String::with_capacity(h.len());
    let mut i = 0;
    loop {
        match h[i..].find(open) {
            None => {
                out.push_str(&h[i..]);
                break;
            }
            Some(rel) => {
                let a = i + rel;
                out.push_str(&h[i..a]);
                match h[a..].find(close) {
                    None => break,
                    Some(e) => i = a + e + close.len(),
                }
            }
        }
    }
    out
}


// ---------------------------------------------------------------- tambahan untuk alat EPUB

pub fn sniff(d: &[u8]) -> Option<&'static str> {
    if d.len() > 8 && d[0] == 0x89 && &d[1..4] == b"PNG" {
        Some("image/png")
    } else if d.len() > 3 && d[0] == 0xFF && d[1] == 0xD8 {
        Some("image/jpeg")
    } else if d.starts_with(b"GIF8") {
        Some("image/gif")
    } else if d.len() > 12 && &d[0..4] == b"RIFF" && &d[8..12] == b"WEBP" {
        Some("image/webp")
    } else {
        let h = String::from_utf8_lossy(&d[..d.len().min(400)]).to_lowercase();
        if h.contains("<svg") {
            Some("image/svg+xml")
        } else {
            None
        }
    }
}

pub fn ext_for(mime: &str) -> &'static str {
    match mime {
        "image/png" => "png",
        "image/jpeg" => "jpg",
        "image/gif" => "gif",
        "image/webp" => "webp",
        "image/svg+xml" => "svg",
        _ => "bin",
    }
}

pub fn img_dim(d: &[u8]) -> Option<(u32, u32)> {
    if d.len() > 24 && d[0] == 0x89 && d[1] == 0x50 {
        let w = u32::from_be_bytes([d[16], d[17], d[18], d[19]]);
        let h = u32::from_be_bytes([d[20], d[21], d[22], d[23]]);
        return Some((w, h));
    }
    if d.starts_with(b"GIF8") && d.len() > 10 {
        return Some((u16::from_le_bytes([d[6], d[7]]) as u32, u16::from_le_bytes([d[8], d[9]]) as u32));
    }
    if d.len() > 3 && d[0] == 0xFF && d[1] == 0xD8 {
        let mut p = 2usize;
        while p + 9 < d.len() {
            if d[p] != 0xFF {
                p += 1;
                continue;
            }
            let m = d[p + 1];
            if m == 0xFF {
                p += 1;
                continue;
            }
            if (0xC0..=0xCF).contains(&m) && m != 0xC4 && m != 0xC8 && m != 0xCC {
                let h = u16::from_be_bytes([d[p + 5], d[p + 6]]) as u32;
                let w = u16::from_be_bytes([d[p + 7], d[p + 8]]) as u32;
                return Some((w, h));
            }
            if m == 0xD8 || m == 0x01 || (0xD0..=0xD7).contains(&m) {
                p += 2;
                continue;
            }
            let l = u16::from_be_bytes([d[p + 2], d[p + 3]]) as usize;
            p += 2 + l;
        }
        return None;
    }
    if d.len() > 30 && &d[0..4] == b"RIFF" && &d[8..12] == b"WEBP" {
        match &d[12..16] {
            b"VP8X" => {
                let w = 1 + (d[24] as u32 | (d[25] as u32) << 8 | (d[26] as u32) << 16);
                let h = 1 + (d[27] as u32 | (d[28] as u32) << 8 | (d[29] as u32) << 16);
                return Some((w, h));
            }
            b"VP8 " => {
                let w = (u16::from_le_bytes([d[26], d[27]]) & 0x3fff) as u32;
                let h = (u16::from_le_bytes([d[28], d[29]]) & 0x3fff) as u32;
                return Some((w, h));
            }
            b"VP8L" => {
                let b = u32::from_le_bytes([d[21], d[22], d[23], d[24]]);
                return Some(((b & 0x3fff) + 1, ((b >> 14) & 0x3fff) + 1));
            }
            _ => {}
        }
    }
    None
}

/// Jalur relatif dari folder `from_dir` ke berkas `to` (keduanya relatif terhadap akar zip).
pub fn rel_path(from_dir: &str, to: &str) -> String {
    let f: Vec<&str> = from_dir.split('/').filter(|x| !x.is_empty()).collect();
    let t: Vec<&str> = to.split('/').filter(|x| !x.is_empty()).collect();
    let mut i = 0;
    while i < f.len() && i + 1 < t.len() && f[i] == t[i] {
        i += 1;
    }
    let mut out: Vec<String> = Vec::new();
    for _ in i..f.len() {
        out.push("..".to_string());
    }
    for x in &t[i..] {
        out.push(x.to_string());
    }
    out.join("/")
}

pub fn media_type(path: &str) -> &'static str {
    let ext = path.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
    match ext.as_str() {
        "xhtml" | "html" | "htm" => "application/xhtml+xml",
        "css" => "text/css",
        "ncx" => "application/x-dtbncx+xml",
        "ttf" => "font/ttf",
        "otf" => "font/otf",
        "woff" => "font/woff",
        "woff2" => "font/woff2",
        "jpg" | "jpeg" | "jpe" | "png" | "gif" | "webp" | "bmp" | "svg" => mime_for(path),
        _ => "application/octet-stream",
    }
}

/// Huruf kecil + spasi dirapatkan (nbsp ikut dihitung spasi).
pub fn norm(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()
}

/// **tebal**, *miring*, ***tebal miring*** -> HTML (teks lain di-escape).
pub fn md_html(s: &str) -> String {
    let mut t = esc_text(s);
    t = Regex::new(r"\*\*\*(.+?)\*\*\*").unwrap().replace_all(&t, "<b><i>${1}</i></b>").to_string();
    t = Regex::new(r"\*\*(.+?)\*\*").unwrap().replace_all(&t, "<b>${1}</b>").to_string();
    t = Regex::new(r"\*(.+?)\*").unwrap().replace_all(&t, "<i>${1}</i>").to_string();
    t
}

const INLINE_TAG: &str = r"</?(?:span|b|i|u|em|strong|font|a|small|sup|sub|mark)\b[^>]*>";
const SPC: &str = r"(?:\s|&nbsp;|&#160;|&#xA0;|\x{A0})";

fn esc_char(ch: char) -> String {
    match ch {
        '&' => "(?:&amp;|&)".to_string(),
        '<' => "(?:&lt;)".to_string(),
        '>' => "(?:&gt;|>)".to_string(),
        '"' => "(?:&quot;|\")".to_string(),
        '\'' => "(?:&#39;|&apos;|')".to_string(),
        c => regex::escape(&c.to_string()),
    }
}

/// Regex yang mencocokkan `t` tanpa peduli huruf besar/kecil, jumlah spasi, dan tag inline di tengahnya.
pub fn flex_re(t: &str) -> Option<Regex> {
    let words: Vec<&str> = t.split_whitespace().collect();
    if words.is_empty() {
        return None;
    }
    let mut pat = String::from("(?is)");
    for (wi, w) in words.iter().enumerate() {
        if wi > 0 {
            pat.push_str("(?:");
            pat.push_str(SPC);
            pat.push('|');
            pat.push_str(INLINE_TAG);
            pat.push_str(")+");
        }
        for (ci, ch) in w.chars().enumerate() {
            if ci > 0 {
                pat.push_str("(?:");
                pat.push_str(INLINE_TAG);
                pat.push_str(")*");
            }
            pat.push_str(&esc_char(ch));
        }
    }
    Regex::new(&pat).ok()
}

/// Buang paragraf/elemen yang kosong (hanya spasi, <br>, tag inline).
pub fn drop_empty(h: &str) -> String {
    let filler = String::from("(?:\\s|&nbsp;|&#160;|&#xA0;|\\x{A0}|<br\\s*/?>|</?(?:span|b|i|u|em|strong|font)\\b[^>]*>)*");
    let mut s = h.to_string();
    for tag in ["p", "div", "li"] {
        let pat = String::from("(?is)<") + tag + "\\b[^>]*>" + &filler + "</" + tag + ">";
        if let Ok(re) = Regex::new(&pat) {
            s = re.replace_all(&s, "").to_string();
        }
    }
    s
}

fn fix_amp(s: &str) -> String {
    let re = Regex::new(r"&(?:#[0-9]+;|#[xX][0-9a-fA-F]+;|[a-zA-Z][a-zA-Z0-9]*;)?").unwrap();
    re.replace_all(s, |c: &regex::Captures| {
        let m = &c[0];
        if m == "&" {
            return "&amp;".to_string();
        }
        let r = match m {
            "&nbsp;" => "&#160;",
            "&copy;" => "&#169;",
            "&hellip;" => "&#8230;",
            "&mdash;" => "&#8212;",
            "&ndash;" => "&#8211;",
            "&lsquo;" => "&#8216;",
            "&rsquo;" => "&#8217;",
            "&ldquo;" => "&#8220;",
            "&rdquo;" => "&#8221;",
            "&laquo;" => "&#171;",
            "&raquo;" => "&#187;",
            other => other,
        };
        r.to_string()
    })
    .to_string()
}

/// Ubah potongan HTML (mis. innerHTML dari editor) menjadi XHTML yang cukup valid untuk EPUB.
pub fn to_xhtml(html: &str) -> String {
    const VOID: [&str; 6] = ["br", "img", "hr", "meta", "link", "input"];
    const KEEP: [&str; 14] = [
        "href", "src", "alt", "class", "id", "title", "lang", "dir", "colspan", "rowspan", "width", "height", "style",
        "epub:type",
    ];
    let tag_re = Regex::new(r"(?s)<(/?)([a-zA-Z][a-zA-Z0-9:-]*)((?:\s+[^<>]*?)?)\s*(/?)>").unwrap();
    let attr_re = Regex::new(r#"([a-zA-Z_:][-\w:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))"#).unwrap();
    let out = tag_re.replace_all(html, |c: &regex::Captures| {
        let closing = !c[1].is_empty();
        let name = c[2].to_lowercase();
        let is_void = VOID.contains(&name.as_str());
        if closing {
            return if is_void { String::new() } else { format!("</{}>", name) };
        }
        let mut attrs = String::new();
        for a in attr_re.captures_iter(&c[3]) {
            let k = a[1].to_lowercase();
            if !KEEP.contains(&k.as_str()) {
                continue;
            }
            let v = a.get(2).or_else(|| a.get(3)).or_else(|| a.get(4)).map(|m| m.as_str()).unwrap_or("");
            let v = fix_amp(v).replace('"', "&quot;");
            attrs.push_str(&format!(" {}=\"{}\"", k, v));
        }
        if is_void || !c[4].is_empty() {
            format!("<{}{}/>", name, attrs)
        } else {
            format!("<{}{}>", name, attrs)
        }
    });
    // & telanjang di luar tag
    let parts: Vec<String> = Regex::new(r"(<[^>]*>)|([^<]+)")
        .unwrap()
        .captures_iter(&out)
        .map(|c| match c.get(1) {
            Some(t) => t.as_str().to_string(),
            None => fix_amp(&c[2]),
        })
        .collect();
    parts.concat()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn qp_basic() {
        assert_eq!(qp_decode("a=3Db=\r\nc"), b"a=bc".to_vec());
        assert_eq!(qp_decode("=C3=A9"), vec![0xC3, 0xA9]);
    }

    #[test]
    fn join_and_attr() {
        assert_eq!(join_path("OEBPS/text", "../Images/a%20b.jpg#x"), "OEBPS/Images/a b.jpg");
        assert_eq!(attr(r#"<img data-src="x" src="y">"#, "src").as_deref(), Some("y"));
    }

    #[test]
    fn strip() {
        assert_eq!(strip_blocks("a<b>x</b>c<b>y</b>d", "<b>", "</b>"), "acd");
    }

    #[test]
    fn b64_roundtrip() {
        assert_eq!(b64_decode(&b64(b"halo dunia")), b"halo dunia".to_vec());
    }
}
