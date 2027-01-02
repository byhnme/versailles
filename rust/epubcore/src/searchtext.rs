//! Teks polos EPUB untuk pencarian di semua buku, serta penghitung kata dan statistik per bab.
//! Dulu dikerjakan di Kotlin (baca zip, urutan spine, regex, loop per karakter); di sini lebih cepat dan hemat memori.

use std::collections::HashMap;
use std::io::{Cursor, Read, Seek};
use std::sync::OnceLock;

use regex::Regex;

use crate::htmltext::plain_text;
use crate::util::*;

fn rx(cell: &'static OnceLock<Regex>, pat: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pat).unwrap())
}

fn re_opf() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"full-path\s*=\s*["']([^"']+)["']"#)
}

fn re_item() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<item\b[^>]*>")
}

fn re_itemref() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<itemref\b[^>]*>")
}

fn re_head() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<head\b.*?</head>")
}

fn re_style() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<style\b.*?</style>")
}

fn re_script() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<script\b.*?</script>")
}

fn re_img() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)<(?:img|image)\b")
}

/// Spasi yang dirapikan sama dengan sisi Kotlin ([\s\u00A0]+): spasi, tab, baris baru, dan NBSP.
fn is_ws(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\u{0B}' | '\u{0C}' | '\r' | '\u{A0}')
}

/// Rangkaian spasi menjadi satu spasi, awal dan akhir dipangkas.
fn norm_ws(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut sp = false;
    for c in s.chars() {
        if is_ws(c) {
            sp = true;
        } else {
            if sp && !out.is_empty() {
                out.push(' ');
            }
            sp = false;
            out.push(c);
        }
    }
    out
}

fn read_entry<R: Read + Seek>(zip: &mut zip::ZipArchive<R>, name: &str) -> Option<String> {
    let mut f = zip.by_name(name).ok()?;
    let mut buf = Vec::with_capacity((f.size() as usize).min(64 << 20));
    f.read_to_end(&mut buf).ok()?;
    Some(String::from_utf8_lossy(&buf).into_owned())
}

/// Teks polos tiap bab (urutan spine; bab yang filenya tidak ada dilewati, sama seperti pembaca),
/// spasinya sudah dirapikan, dipisah karakter U+0001. Hanya berkas yang dibutuhkan yang dibaca (gambar dilewati).
pub fn epub_texts(bytes: &[u8]) -> Result<String, String> {
    epub_texts_from(Cursor::new(bytes))
}

/// Sama seperti [epub_texts] tetapi membaca langsung dari berkas, jadi buku sangat besar tidak perlu masuk memori.
pub fn epub_texts_from<R: Read + Seek>(source: R) -> Result<String, String> {
    let mut zip = zip::ZipArchive::new(source).map_err(|e| format!("EPUB tidak valid: {e}"))?;
    let container = read_entry(&mut zip, "META-INF/container.xml").ok_or("container.xml tidak ada")?;
    let opf_path = re_opf()
        .captures(&container)
        .map(|c| percent_decode(&c[1]))
        .ok_or("OPF tidak ditemukan")?;
    let opf = read_entry(&mut zip, &opf_path).ok_or("file OPF tidak ada")?;
    let opf_dir = dir_of(&opf_path).to_string();

    let mut manifest: HashMap<String, String> = HashMap::new();
    for m in re_item().find_iter(&opf) {
        let t = m.as_str();
        if let (Some(id), Some(h)) = (attr(t, "id"), attr(t, "href")) {
            manifest.insert(id, h);
        }
    }

    let mut out = String::new();
    let mut first = true;
    for m in re_itemref().find_iter(&opf) {
        let Some(idref) = attr(m.as_str(), "idref") else { continue };
        let Some(h) = manifest.get(&idref) else { continue };
        let p = join_path(&opf_dir, h);
        let Some(html) = read_entry(&mut zip, &p) else { continue };
        if !first {
            out.push('\u{1}');
        }
        first = false;
        out.push_str(&norm_ws(&plain_text(&html)));
    }
    if first {
        return Err("EPUB tidak berisi bab".into());
    }
    Ok(out)
}

fn is_cjk(c: char) -> bool {
    let n = c as u32;
    (0x3040..=0x30FF).contains(&n) || (0x3400..=0x4DBF).contains(&n) || (0x4E00..=0x9FFF).contains(&n) || (0xAC00..=0xD7AF).contains(&n)
}

/// Perkiraan jumlah kata dari HTML tanpa membangun teks (cepat). Huruf CJK dihitung 0,55 kata per huruf.
pub fn word_count(h: &str) -> i32 {
    let s = re_head().replace_all(h, "");
    let s = re_style().replace_all(&s, "");
    let s = re_script().replace_all(&s, "");
    let s = s.replace("&nbsp;", " ").replace("&#160;", " ");
    let mut in_tag = false;
    let mut in_word = false;
    let mut n: usize = 0;
    let mut cjk: usize = 0;
    for ch in s.chars() {
        if ch == '<' {
            in_tag = true;
            in_word = false;
            continue;
        }
        if ch == '>' {
            in_tag = false;
            continue;
        }
        if in_tag {
            continue;
        }
        if ch.is_whitespace() || ch == '\u{A0}' {
            in_word = false;
        } else if is_cjk(ch) {
            cjk += 1;
            in_word = false;
        } else if !in_word {
            in_word = true;
            n += 1;
        }
    }
    (n + (cjk as f64 * 0.55) as usize) as i32
}

/// (kata, karakter, gambar) satu bab untuk dialog Statistik. Karakter dihitung dalam satuan UTF-16 seperti String di Kotlin.
pub fn html_stats(html: &str) -> (usize, usize, usize) {
    let imgs = re_img().find_iter(html).count();
    let txt = plain_text(html);
    (txt.split_whitespace().count(), txt.encode_utf16().count(), imgs)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rapikan_spasi() {
        assert_eq!(norm_ws("  a \n\n b\u{A0}c  "), "a b c");
    }

    #[test]
    fn teks_dari_berkas_sama_dengan_dari_byte() {
        use std::io::Write;
        let mut buf = Cursor::new(Vec::new());
        {
            let mut z = zip::ZipWriter::new(&mut buf);
            for (name, body) in [
                ("META-INF/container.xml", r#"<rootfile full-path="O/c.opf"/>"#),
                ("O/c.opf", r#"<item id="a" href="bab%201.xhtml"/><item id="x" href="hilang.xhtml"/><itemref idref="x"/><itemref idref="a"/>"#),
                ("O/bab 1.xhtml", "<html><body><p>Halo   dunia</p></body></html>"),
            ] {
                z.start_file(name, zip::write::SimpleFileOptions::default()).unwrap();
                z.write_all(body.as_bytes()).unwrap();
            }
            z.finish().unwrap();
        }
        let bytes = buf.into_inner();
        assert_eq!(epub_texts(&bytes).unwrap(), "Halo dunia");
        let path = std::env::temp_dir().join(format!("cari-{}.epub", std::process::id()));
        std::fs::write(&path, &bytes).unwrap();
        assert_eq!(epub_texts_from(std::fs::File::open(&path).unwrap()).unwrap(), "Halo dunia");
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn hitung_kata() {
        assert_eq!(word_count("<html><head><title>x y z</title></head><body><p>Satu dua&nbsp;tiga</p><style>p{}</style></body></html>"), 3);
    }
}
