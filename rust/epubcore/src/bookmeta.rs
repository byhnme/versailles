//! Baca/tulis metadata lanjutan langsung di teks OPF (port BookMeta.kt):
//! deskripsi, penerbit, seri + nomor seri, dan tanggal terbit.
//! Crate `regex` tidak punya lookbehind, jadi pola yang memakai `(?<!/)>` di versi Kotlin
//! ditulis ulang: tag pembuka dicocokkan dulu, lalu dicek manual apakah berakhir `/>`.

use regex::Regex;
use serde::{Deserialize, Serialize};

const SERIES_ID: &str = "rp-series";

#[derive(Serialize, Deserialize, Default, Clone, PartialEq)]
#[serde(default)]
pub struct Extra {
    pub description: String,
    pub publisher: String,
    pub series: String,
    #[serde(rename = "seriesIndex")]
    pub series_index: String,
    pub date: String,
}

fn esc(v: &str) -> String {
    v.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn esc_attr_v(v: &str) -> String {
    esc(v).replace('"', "&quot;")
}

fn cp_str(n: Option<u32>) -> Option<String> {
    match n {
        Some(v) if v >= 1 => char::from_u32(v).map(|c| c.to_string()),
        _ => None,
    }
}

fn unesc(v: &str) -> String {
    let re_hex = Regex::new(r"&#x([0-9a-fA-F]+);").unwrap();
    let s = re_hex
        .replace_all(v, |c: &regex::Captures| {
            cp_str(u32::from_str_radix(&c[1], 16).ok()).unwrap_or_else(|| c[0].to_string())
        })
        .to_string();
    let re_dec = Regex::new(r"&#([0-9]+);").unwrap();
    let s = re_dec
        .replace_all(&s, |c: &regex::Captures| cp_str(c[1].parse::<u32>().ok()).unwrap_or_else(|| c[0].to_string()))
        .to_string();
    s.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

/// Isi elemen OPF -> teks biasa (CDATA, entitas, dan tag HTML di dalam deskripsi dibersihkan).
fn plain(raw: &str) -> String {
    let re_cdata = Regex::new(r"(?is)<!\[CDATA\[(.*?)\]\]>").unwrap();
    let s = re_cdata.replace_all(raw, |c: &regex::Captures| c[1].to_string()).to_string();
    let s = unesc(&s);
    let s = Regex::new(r"(?i)</p\s*>|<br\s*/?>").unwrap().replace_all(&s, "\n").to_string();
    let s = Regex::new(r"<[^>]+>").unwrap().replace_all(&s, "").to_string();
    let s = Regex::new(r"\n{3,}").unwrap().replace_all(&s, "\n\n").to_string();
    s.trim().to_string()
}

/// Nilai atribut `n` dalam satu tag; tidak cocok dengan `data-n` atau `xml:n`.
fn attr(tag: &str, n: &str) -> Option<String> {
    let pat = format!(r#"(?:^|[^\w:-]){}\s*=\s*["']([^"']*)["']"#, regex::escape(n));
    let re = Regex::new(&pat).ok()?;
    re.captures(tag).map(|c| c[1].to_string())
}

fn is_epub3(xml: &str) -> bool {
    let re = Regex::new(r"(?is)<package\b[^>]*>").unwrap();
    match re.find(xml) {
        Some(m) => attr(m.as_str(), "version").unwrap_or_default().starts_with('3'),
        None => false,
    }
}

fn calibre_re() -> Regex {
    Regex::new(r#"(?is)<meta\b[^>]*name\s*=\s*["']calibre:series(?:_index)?["'][^>]*?(?:/>|>\s*</meta>)"#).unwrap()
}

/// Rentang (mulai, akhir) tiap `<meta property="belongs-to-collection">...</meta>` yang bukan self-closing.
fn collections(xml: &str) -> Vec<(usize, usize)> {
    let open = Regex::new(r#"(?is)<meta\b[^>]*?property\s*=\s*["']belongs-to-collection["'][^>]*>"#).unwrap();
    let close = Regex::new(r"(?i)</meta>").unwrap();
    let mut out: Vec<(usize, usize)> = Vec::new();
    let mut pos = 0usize;
    while pos <= xml.len() {
        let m = match open.find_at(xml, pos) {
            Some(m) => m,
            None => break,
        };
        if m.as_str().ends_with("/>") {
            pos = m.end();
            continue;
        }
        match close.find_at(xml, m.end()) {
            Some(c) => {
                out.push((m.start(), c.end()));
                pos = c.end();
            }
            None => break,
        }
    }
    out
}

pub fn read(xml: &str) -> Extra {
    let one = |tag: &str, skip_mod: bool| -> String {
        let re = Regex::new(&format!(r"(?is)<dc:{}\b[^>]*>(.*?)</dc:{}>", tag, tag)).unwrap();
        for c in re.captures_iter(xml) {
            if skip_mod && c[0].to_ascii_lowercase().contains("modification") {
                continue;
            }
            return plain(&c[1]);
        }
        String::new()
    };

    let mut series = String::new();
    let mut index = String::new();
    let re_cal = Regex::new(r#"(?is)<meta\b[^>]*name\s*=\s*["']calibre:series(_index)?["'][^>]*>"#).unwrap();
    for c in re_cal.captures_iter(xml) {
        let is_index = c.get(1).is_some();
        let v = unesc(&attr(&c[0], "content").unwrap_or_default()).trim().to_string();
        if is_index {
            index = v;
        } else {
            series = v;
        }
    }
    if series.is_empty() {
        if let Some(&(s, e)) = collections(xml).first() {
            let whole = &xml[s..e];
            let after = whole.splitn(2, '>').nth(1).unwrap_or("");
            let inner = match after.rfind("</") {
                Some(i) => &after[..i],
                None => after,
            };
            series = plain(inner);
            if index.is_empty() {
                if let Some(id) = attr(whole, "id") {
                    let pat = format!(
                        r#"(?is)<meta\b[^>]*refines\s*=\s*["']#{}["'][^>]*group-position[^>]*>(.*?)</meta>"#,
                        regex::escape(&id)
                    );
                    if let Ok(rf) = Regex::new(&pat) {
                        if let Some(c) = rf.captures(xml) {
                            index = plain(&c[1]);
                        }
                    }
                }
            }
        }
    }
    Extra {
        description: one("description", false),
        publisher: one("publisher", false),
        series,
        series_index: index,
        date: one("date", true),
    }
}

fn insert_before_close(x: &str, piece: &str) -> String {
    let re = Regex::new(r"(?i)</(?:\w+:)?metadata\s*>").unwrap();
    match re.find(x) {
        Some(c) => format!("{}{}\n{}", &x[..c.start()], piece, &x[c.start()..]),
        None => x.to_string(),
    }
}

/// Ganti isi elemen dc:[tag] pertama (atribut dipertahankan), hapus duplikatnya; kosong = hapus.
fn set_dc(x0: &str, tag: &str, v: &str, skip_mod: bool) -> String {
    let re = Regex::new(&format!(r"(?is)<dc:{}\b([^>]*)>(.*?)</dc:{}>", tag, tag)).unwrap();
    let mut all: Vec<(usize, usize, String)> = Vec::new();
    for c in re.captures_iter(x0) {
        if skip_mod && c[0].to_ascii_lowercase().contains("modification") {
            continue;
        }
        let m = c.get(0).unwrap();
        all.push((m.start(), m.end(), c[1].to_string()));
    }
    if all.is_empty() {
        return if v.is_empty() {
            x0.to_string()
        } else {
            insert_before_close(x0, &format!("<dc:{}>{}</dc:{}>", tag, esc(v), tag))
        };
    }
    let mut out = x0.to_string();
    for (k, item) in all.iter().enumerate().rev() {
        let rep = if k == 0 && !v.is_empty() {
            format!("<dc:{}{}>{}</dc:{}>", tag, item.2, esc(v), tag)
        } else {
            String::new()
        };
        out.replace_range(item.0..item.1, &rep);
    }
    out
}

fn clear_series(x0: &str) -> String {
    let mut x = calibre_re().replace_all(x0, "").to_string();
    let colls = collections(&x);
    let mut ids: Vec<String> = Vec::new();
    for &(s, e) in colls.iter() {
        if let Some(id) = attr(&x[s..e], "id") {
            ids.push(id);
        }
    }
    for &(s, e) in colls.iter().rev() {
        x.replace_range(s..e, "");
    }
    let close = Regex::new(r"(?i)</meta>").unwrap();
    for id in ids {
        let pat = format!(r#"(?is)<meta\b[^>]*refines\s*=\s*["']#{}["'][^>]*>"#, regex::escape(&id));
        let open = match Regex::new(&pat) {
            Ok(r) => r,
            Err(_) => continue,
        };
        let mut out = String::new();
        let mut pos = 0usize;
        loop {
            let m = match open.find_at(&x, pos) {
                Some(m) => m,
                None => break,
            };
            out.push_str(&x[pos..m.start()]);
            if m.as_str().ends_with("/>") {
                pos = m.end();
            } else {
                match close.find_at(&x, m.end()) {
                    Some(c) => {
                        pos = c.end();
                    }
                    None => {
                        out.push_str(m.as_str());
                        pos = m.end();
                    }
                }
            }
        }
        out.push_str(&x[pos..]);
        x = out;
    }
    x
}

/// Terapkan perubahan: hanya isian yang berbeda dari `old` yang disentuh.
pub fn write(xml: &str, neu: &Extra, old: &Extra) -> String {
    let mut x = xml.to_string();
    if neu.description != old.description {
        x = set_dc(&x, "description", &neu.description, false);
    }
    if neu.publisher != old.publisher {
        x = set_dc(&x, "publisher", &neu.publisher, false);
    }
    if neu.date != old.date {
        x = set_dc(&x, "date", &neu.date, true);
    }
    if neu.series != old.series || neu.series_index != old.series_index {
        x = clear_series(&x);
        if !neu.series.is_empty() {
            let mut b = String::new();
            b.push_str(&format!("<meta name=\"calibre:series\" content=\"{}\"/>", esc_attr_v(&neu.series)));
            if !neu.series_index.is_empty() {
                b.push_str(&format!("\n<meta name=\"calibre:series_index\" content=\"{}\"/>", esc_attr_v(&neu.series_index)));
            }
            if is_epub3(&x) {
                b.push_str(&format!("\n<meta property=\"belongs-to-collection\" id=\"{}\">{}</meta>", SERIES_ID, esc(&neu.series)));
                b.push_str(&format!("\n<meta refines=\"#{}\" property=\"collection-type\">series</meta>", SERIES_ID));
                if !neu.series_index.is_empty() {
                    b.push_str(&format!(
                        "\n<meta refines=\"#{}\" property=\"group-position\">{}</meta>",
                        SERIES_ID,
                        esc(&neu.series_index)
                    ));
                }
            }
            x = insert_before_close(&x, &b);
        }
    }
    x
}

pub fn read_json(xml: &str) -> Result<String, String> {
    serde_json::to_string(&read(xml)).map_err(|e| e.to_string())
}

pub fn write_json(xml: &str, neu: &str, old: &str) -> Result<String, String> {
    let n: Extra = serde_json::from_str(neu).map_err(|e| e.to_string())?;
    let o: Extra = serde_json::from_str(old).map_err(|e| e.to_string())?;
    Ok(write(xml, &n, &o))
}

/// Isian dialog Metadata buku. kind: 0 = tanggal (boleh kosong), 1 = nomor seri (boleh kosong), 2 = kode bahasa (wajib).
pub fn valid_field(kind: i32, v: &str) -> bool {
    let pattern = match kind {
        0 => r"^([0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?|[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(:[0-9]{2})?(Z|[+-][0-9]{2}:[0-9]{2})?)?$",
        1 => r"^([0-9]+(\.[0-9]+)?)?$",
        2 => r"^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$",
        _ => return false,
    };
    Regex::new(pattern).map(|r| r.is_match(v)).unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_dialog_fields() {
        for ok in ["", "2024", "2024-05", "2024-05-17", "2024-05-17T10:30", "2024-05-17T10:30:00Z", "2024-05-17T10:30+07:00"] {
            assert!(valid_field(0, ok), "{}", ok);
        }
        for bad in ["24", "2024-5", "17-05-2024", "2024-05-17 10:30", "2024\n"] {
            assert!(!valid_field(0, bad), "{}", bad);
        }
        assert!(valid_field(1, "") && valid_field(1, "1") && valid_field(1, "2.5"));
        assert!(!valid_field(1, "2,5") && !valid_field(1, "satu") && !valid_field(1, "1."));
        assert!(valid_field(2, "id") && valid_field(2, "zh-TW"));
        assert!(!valid_field(2, "") && !valid_field(2, "indonesia"));
    }

    const OPF: &str = "<package version=\"3.0\"><metadata xmlns:dc=\"x\"><dc:title>T</dc:title><dc:description>&lt;p&gt;Halo&lt;/p&gt;</dc:description></metadata></package>";

    #[test]
    fn read_basic() {
        let e = read(OPF);
        assert_eq!(e.description, "Halo");
        assert_eq!(e.series, "");
    }

    #[test]
    fn write_series_roundtrip() {
        let old = read(OPF);
        let mut neu = old.clone();
        neu.series = "Saga & Co".to_string();
        neu.series_index = "2.5".to_string();
        neu.publisher = "Penerbit".to_string();
        let x = write(OPF, &neu, &old);
        let back = read(&x);
        assert_eq!(back.series, "Saga & Co");
        assert_eq!(back.series_index, "2.5");
        assert_eq!(back.publisher, "Penerbit");
        // hapus seri
        let mut none = back.clone();
        none.series = String::new();
        none.series_index = String::new();
        let y = write(&x, &none, &back);
        assert!(!y.contains("calibre:series"));
        assert!(!y.contains("belongs-to-collection"));
        assert!(!y.contains("rp-series"));
    }
}
