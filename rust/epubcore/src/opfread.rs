//! Struktur EPUB untuk pembaca: letak OPF, urutan bab (spine), dan berkas daftar isi.

use std::collections::HashMap;

use regex::Regex;
use serde_json::json;

use crate::util::{attr, percent_decode};

fn tags<'a>(pattern: &str, xml: &'a str) -> Vec<&'a str> {
    Regex::new(pattern).map(|r| r.find_iter(xml).map(|m| m.as_str()).collect()).unwrap_or_default()
}

fn items(opf: &str) -> Vec<&str> {
    tags(r"<item\b[^>]*>", opf)
}

/// Jalur OPF (sudah di-decode) dari isi container.xml; kosong bila tidak disebut.
pub fn opf_path(container: &str) -> String {
    Regex::new(r#"full-path\s*=\s*["']([^"']+)["']"#)
        .ok()
        .and_then(|r| r.captures(container).map(|c| percent_decode(&c[1])))
        .unwrap_or_default()
}

/// Alamat bab menurut urutan spine (relatif terhadap folder OPF, tanpa #bagian, sudah di-decode), sebagai larik JSON.
pub fn spine(opf: &str) -> String {
    let manifest: HashMap<String, String> = items(opf)
        .into_iter()
        .filter_map(|t| Some((attr(t, "id")?, attr(t, "href")?)))
        .collect();
    let list: Vec<String> = tags(r"<itemref\b[^>]*>", opf)
        .into_iter()
        .filter_map(|t| manifest.get(&attr(t, "idref")?))
        .map(|h| percent_decode(h.split('#').next().unwrap_or("")))
        .collect();
    json!(list).to_string()
}

/// [alamat nav, alamat ncx] sebagai larik JSON; kosong bila tidak ada.
pub fn toc_files(opf: &str) -> String {
    let all = items(opf);
    let href = |key: &str, word: &str| {
        all.iter()
            .find(|t| attr(t, key).is_some_and(|v| v.contains(word)))
            .and_then(|t| attr(t, "href"))
            .map(|h| percent_decode(&h))
            .unwrap_or_default()
    };
    json!([href("properties", "nav"), href("media-type", "ncx")]).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    const OPF: &str = r#"<manifest><item id="n" href="nav.xhtml" properties="nav"/><item id="x" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id='a' href='Text/bab%201.xhtml#s'/><item id="b" href="b.xhtml"/></manifest><spine><itemref idref="b"/><itemref idref="hilang"/><itemref idref="a"/></spine>"#;

    #[test]
    fn reads_structure() {
        assert_eq!(opf_path(r#"<rootfile full-path="OEBPS/isi%20buku.opf"/>"#), "OEBPS/isi buku.opf");
        assert_eq!(spine(OPF), r#"["b.xhtml","Text/bab 1.xhtml"]"#);
        assert_eq!(toc_files(OPF), r#"["nav.xhtml","toc.ncx"]"#);
        assert_eq!(toc_files("<manifest/>"), r#"["",""]"#);
    }
}
