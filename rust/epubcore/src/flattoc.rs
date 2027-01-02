//! Daftar isi datar untuk editor: (judul, nomor bab) dari nav EPUB 3 atau NCX EPUB 2.

use std::fs;

use regex::Regex;

use crate::util::{attr, percent_decode, strip_tags};

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<&str>>().join(" ")
}

/// Jalur mutlak yang sudah dirapikan ("." dan ".." diselesaikan).
fn canon(p: &str) -> String {
    let mut parts: Vec<&str> = Vec::new();
    for seg in p.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            s => parts.push(s),
        }
    }
    format!("/{}", parts.join("/"))
}

fn dir(p: &str) -> &str {
    p.rsplit_once('/').map(|x| x.0).unwrap_or("")
}

fn read(path: &str) -> Option<String> {
    fs::read(path).ok().map(|b| String::from_utf8_lossy(&b).to_string())
}

fn idx(base: &str, href: &str, chs: &[String]) -> Option<usize> {
    let cut = href.split('#').next().unwrap_or("");
    let t = canon(&format!("{}/{}", dir(base), percent_decode(cut)));
    chs.iter().position(|c| *c == t)
}

/// [opf_path] = jalur mutlak berkas OPF, [chapters] = jalur mutlak bab menurut urutan baca. Hasil JSON: [{"t": judul, "i": nomor bab}].
pub fn flat(opf_path: &str, chapters: &[String]) -> Result<String, String> {
    let xml = read(opf_path).ok_or_else(|| "OPF tidak terbaca".to_string())?;
    let chs: Vec<String> = chapters.iter().map(|c| canon(c)).collect();
    let item_re = Regex::new(r"(?is)<item\b[^>]*>").map_err(|e| e.to_string())?;
    let items: Vec<String> = item_re.find_iter(&xml).map(|m| m.as_str().to_string()).collect();
    let opf_dir = dir(opf_path).to_string();
    let file_of = |tag: Option<&String>| -> Option<String> {
        let t = tag?;
        let h = attr(t, "href")?;
        let p = format!("{}/{}", opf_dir, percent_decode(&h));
        if fs::metadata(&p).is_ok() {
            Some(p)
        } else {
            None
        }
    };
    let nav = file_of(items.iter().find(|t| attr(t, "properties").unwrap_or_default().contains("nav")));
    let ncx = file_of(items.iter().find(|t| attr(t, "media-type").unwrap_or_default().contains("ncx")));

    let nav_toc = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#).map_err(|e| e.to_string())?;
    let nav_any = Regex::new(r"(?is)<nav\b.*?</nav>").map_err(|e| e.to_string())?;
    let a_re = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>"#).map_err(|e| e.to_string())?;
    let np_re = Regex::new(r#"(?is)<navPoint\b.*?<text[^>]*>(.*?)</text>.*?<content[^>]*src\s*=\s*["']([^"']+)["']"#)
        .map_err(|e| e.to_string())?;

    let mut out: Vec<(String, usize)> = Vec::new();
    if let Some(nf) = &nav {
        let t = read(nf).unwrap_or_default();
        let block = match nav_toc.find(&t) {
            Some(m) => m.as_str().to_string(),
            None => match nav_any.find(&t) {
                Some(m) => m.as_str().to_string(),
                None => t.clone(),
            },
        };
        for c in a_re.captures_iter(&block) {
            if c[0].contains("fv-sub") {
                continue;
            }
            if let Some(i) = idx(nf, &c[1], &chs) {
                let n = squash(&strip_tags(&c[2]));
                if !n.is_empty() {
                    out.push((n, i));
                }
            }
        }
    } else if let Some(cf) = &ncx {
        let t = read(cf).unwrap_or_default();
        for c in np_re.captures_iter(&t) {
            if c[0].contains("fv-sub") {
                continue;
            }
            if let Some(i) = idx(cf, &c[2], &chs) {
                let n = squash(&strip_tags(&c[1]));
                if !n.is_empty() {
                    out.push((n, i));
                }
            }
        }
    }
    let arr: Vec<serde_json::Value> = out.iter().map(|(t, i)| serde_json::json!({ "t": t, "i": i })).collect();
    serde_json::to_string(&arr).map_err(|e| e.to_string())
}
