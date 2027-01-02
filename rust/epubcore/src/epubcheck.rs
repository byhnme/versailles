//! Pemeriksa dan perbaikan struktur EPUB pada folder kerja (hasil ekstrak EPUB).
//! Yang diperiksa: berkas mimetype, container.xml + OPF, berkas manifest yang hilang, ID manifest ganda,
//! itemref spine yatim, ID ganda di dalam bab, gambar hilang atau rusak.
//! Yang diperbaiki otomatis: mimetype, item manifest yang berkasnya hilang (beserta itemref-nya),
//! itemref yatim, ID ganda di bab (yang muncul belakangan diberi akhiran _2, _3, ...), dan tag <img> yang gambarnya hilang.
//! Susunan zip (mimetype pertama dan tidak dikompres) sudah dijamin oleh zip_dir saat menyimpan.

use crate::util::{attr, dir_of, join_path, sniff};
use regex::{Captures, Regex};
use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::path::Path;

const MIME: &[u8] = b"application/epub+zip";

#[derive(Serialize, Clone)]
pub struct Issue {
    pub code: String,
    pub level: String,
    pub msg: String,
    pub file: String,
    pub fix: bool,
}

#[derive(Serialize)]
struct Report {
    issues: Vec<Issue>,
}

#[derive(Serialize)]
struct FixReport {
    fixed: Vec<String>,
    touched: Vec<String>,
    left: usize,
}

fn issue(code: &str, level: &str, msg: impl Into<String>, file: impl Into<String>, fix: bool) -> Issue {
    Issue { code: code.to_string(), level: level.to_string(), msg: msg.into(), file: file.into(), fix }
}

fn read_text(p: &Path) -> Option<String> {
    std::fs::read(p).ok().map(|b| String::from_utf8_lossy(&b).into_owned())
}

/// href yang bukan berkas lokal (http, data:, mailto:, kosong).
fn remote(h: &str) -> bool {
    let l = h.trim().to_ascii_lowercase();
    l.is_empty() || l.contains("://") || l.starts_with("data:") || l.starts_with("mailto:")
}

fn raster(p: &str) -> bool {
    let l = p.to_ascii_lowercase();
    l.ends_with(".png") || l.ends_with(".jpg") || l.ends_with(".jpeg") || l.ends_with(".gif") || l.ends_with(".webp")
}

fn head_bytes(f: &Path) -> Vec<u8> {
    use std::io::Read;
    let mut b = vec![0u8; 16];
    match std::fs::File::open(f) {
        Ok(mut h) => {
            let n = h.read(&mut b).unwrap_or(0);
            b.truncate(n);
            b
        }
        Err(_) => Vec::new(),
    }
}

/// Jalur relatif berkas OPF dari container.xml, atau masalah yang menghalangi pemeriksaan lanjutan.
fn opf_path(root: &Path) -> Result<String, Issue> {
    let c = match read_text(&root.join("META-INF/container.xml")) {
        Some(c) => c,
        None => {
            return Err(issue("container", "error", "META-INF/container.xml tidak ada", "META-INF/container.xml", false));
        }
    };
    let re = Regex::new(r#"full-path\s*=\s*["']([^"']+)["']"#).unwrap();
    match re.captures(&c) {
        Some(m) => {
            let p = join_path("", &m[1]);
            if root.join(&p).is_file() {
                Ok(p)
            } else {
                Err(issue("opf_missing", "error", format!("Berkas OPF tidak ditemukan: {}", p), "META-INF/container.xml", false))
            }
        }
        None => Err(issue("container", "error", "container.xml tidak menyebut berkas OPF", "META-INF/container.xml", false)),
    }
}

/// Daftar jalur bab (XHTML/HTML) di manifest yang berkasnya ada.
fn manifest_html(root: &Path, opf_rel: &str, opf: &str) -> Vec<String> {
    let opf_dir = dir_of(opf_rel).to_string();
    let item_re = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
    let mut out = Vec::new();
    for m in item_re.find_iter(opf) {
        let tag = m.as_str();
        let href = attr(tag, "href").unwrap_or_default();
        if remote(&href) {
            continue;
        }
        let p = join_path(&opf_dir, &href);
        if !root.join(&p).is_file() {
            continue;
        }
        let mt = attr(tag, "media-type").unwrap_or_default().to_ascii_lowercase();
        let lp = p.to_ascii_lowercase();
        if mt.contains("html") || lp.ends_with(".xhtml") || lp.ends_with(".html") || lp.ends_with(".htm") {
            out.push(p);
        }
    }
    out
}

fn set_id(tag: &str, new: &str) -> String {
    let re = Regex::new(r#"(?is)((?:^|[\s<])id\s*=\s*)(?:"[^"]*"|'[^']*')"#).unwrap();
    re.replace(tag, |c: &Captures| format!("{}\"{}\"", &c[1], new)).into_owned()
}

/// Periksa satu bab. Dengan fix = true, kembalikan juga teks baru bila ada yang diubah.
fn analyze_html(root: &Path, rel: &str, text: &str, fix: bool) -> (Vec<Issue>, Option<String>) {
    let tag_re = Regex::new(r"(?s)<!--.*?-->|<[a-zA-Z][^>]*>").unwrap();
    let base = dir_of(rel).to_string();
    let mut all_ids: HashSet<String> = HashSet::new();
    for m in tag_re.find_iter(text) {
        let t = m.as_str();
        if t.starts_with("<!--") {
            continue;
        }
        if let Some(id) = attr(t, "id") {
            all_ids.insert(id);
        }
    }
    let mut seen: HashSet<String> = HashSet::new();
    let mut counter: HashMap<String, usize> = HashMap::new();
    let mut issues: Vec<Issue> = Vec::new();
    let mut out = String::with_capacity(text.len());
    let mut last = 0usize;
    let mut changed = false;

    for m in tag_re.find_iter(text) {
        let t = m.as_str();
        if t.starts_with("<!--") {
            continue;
        }
        let mut replacement: Option<String> = None;

        if let Some(id) = attr(t, "id") {
            if !id.is_empty() && !seen.insert(id.clone()) {
                issues.push(issue("id_dup", "error", format!("ID ganda \"{}\" di {}", id, rel), rel, true));
                if fix {
                    let mut n = *counter.get(&id).unwrap_or(&1);
                    let new_id = loop {
                        n += 1;
                        let c = format!("{}_{}", id, n);
                        if !all_ids.contains(&c) {
                            break c;
                        }
                    };
                    counter.insert(id.clone(), n);
                    all_ids.insert(new_id.clone());
                    replacement = Some(set_id(t, &new_id));
                }
            }
        }

        let lower = t.to_ascii_lowercase();
        let is_img = lower.starts_with("<img") && !lower[4..].starts_with(|c: char| c.is_ascii_alphanumeric());
        let is_svg_img = lower.starts_with("<image") && !lower[6..].starts_with(|c: char| c.is_ascii_alphanumeric());
        if is_img || is_svg_img {
            let src = if is_img { attr(t, "src") } else { attr(t, "xlink:href").or_else(|| attr(t, "href")) };
            if let Some(s) = src {
                if !remote(&s) {
                    let p = join_path(&base, &s);
                    let f = root.join(&p);
                    if !f.is_file() {
                        issues.push(issue("img_missing", "error", format!("Gambar tidak ditemukan: {} (di {})", s, rel), rel, is_img));
                        if fix && is_img {
                            replacement = Some(String::new());
                        }
                    } else if raster(&p) && sniff(&head_bytes(&f)).is_none() {
                        issues.push(issue(
                            "img_corrupt",
                            "warn",
                            format!("Gambar rusak (bukan PNG/JPEG/GIF/WebP yang sah): {}", s),
                            rel,
                            false,
                        ));
                    }
                }
            }
        }

        if fix {
            if let Some(r) = replacement {
                out.push_str(&text[last..m.start()]);
                out.push_str(&r);
                last = m.end();
                changed = true;
            }
        }
    }
    if fix && changed {
        out.push_str(&text[last..]);
        (issues, Some(out))
    } else {
        (issues, None)
    }
}

/// Periksa seluruh folder kerja EPUB.
pub fn check(dir: &str) -> Vec<Issue> {
    let root = Path::new(dir);
    let mut out: Vec<Issue> = Vec::new();

    match std::fs::read(root.join("mimetype")) {
        Ok(b) => {
            if b.as_slice() != MIME {
                out.push(issue(
                    "mimetype",
                    "error",
                    "Isi berkas mimetype salah (harus persis application/epub+zip, tanpa spasi atau baris baru)",
                    "mimetype",
                    true,
                ));
            }
        }
        Err(_) => out.push(issue("mimetype", "error", "Berkas mimetype tidak ada", "mimetype", true)),
    }

    let opf_rel = match opf_path(root) {
        Ok(p) => p,
        Err(i) => {
            out.push(i);
            return out;
        }
    };
    let opf = match read_text(&root.join(&opf_rel)) {
        Some(t) => t,
        None => return out,
    };
    let opf_dir = dir_of(&opf_rel).to_string();

    let item_re = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
    let mut ids: HashSet<String> = HashSet::new();
    for m in item_re.find_iter(&opf) {
        let tag = m.as_str();
        let id = attr(tag, "id").unwrap_or_default();
        let href = attr(tag, "href").unwrap_or_default();
        if !id.is_empty() && !ids.insert(id.clone()) {
            out.push(issue("manifest_dup", "error", format!("ID manifest ganda: {}", id), &opf_rel, false));
        }
        if remote(&href) {
            continue;
        }
        let p = join_path(&opf_dir, &href);
        if !root.join(&p).is_file() {
            out.push(issue("manifest_missing", "error", format!("Berkas di manifest tidak ada: {}", href), &opf_rel, true));
        }
    }

    let ref_re = Regex::new(r"(?is)<itemref\b[^>]*>").unwrap();
    for m in ref_re.find_iter(&opf) {
        if let Some(r) = attr(m.as_str(), "idref") {
            if !ids.contains(&r) {
                out.push(issue("spine_orphan", "error", format!("Spine merujuk item yang tidak ada: {}", r), &opf_rel, true));
            }
        }
    }

    for p in manifest_html(root, &opf_rel, &opf) {
        if let Some(t) = read_text(&root.join(&p)) {
            let (mut found, _) = analyze_html(root, &p, &t, false);
            out.append(&mut found);
        }
    }
    out
}

/// Hapus item manifest yang berkasnya hilang, itemref yang merujuknya (atau yang yatim), dan atribut toc spine yang menunjuk item terhapus.
fn fix_opf(root: &Path, opf_rel: &str, opf: &str) -> (String, bool) {
    let opf_dir = dir_of(opf_rel).to_string();
    let item_re = Regex::new(r"(?is)<item\b[^>]*/>|<item\b[^>]*>\s*</item>").unwrap();
    let mut removed: HashSet<String> = HashSet::new();
    let mut kept: HashSet<String> = HashSet::new();
    let s1 = item_re
        .replace_all(opf, |c: &Captures| {
            let tag = &c[0];
            let id = attr(tag, "id").unwrap_or_default();
            let href = attr(tag, "href").unwrap_or_default();
            if !remote(&href) && !root.join(join_path(&opf_dir, &href)).is_file() {
                removed.insert(id);
                String::new()
            } else {
                kept.insert(id);
                tag.to_string()
            }
        })
        .into_owned();

    let ref_re = Regex::new(r"(?is)<itemref\b[^>]*/>|<itemref\b[^>]*>\s*</itemref>").unwrap();
    let s2 = ref_re
        .replace_all(&s1, |c: &Captures| {
            let tag = &c[0];
            match attr(tag, "idref") {
                Some(r) if removed.contains(&r) || !kept.contains(&r) => String::new(),
                _ => tag.to_string(),
            }
        })
        .into_owned();

    let toc_re = Regex::new(r#"(?is)(<spine\b[^>]*?)\s+toc\s*=\s*(?:"([^"]*)"|'([^']*)')"#).unwrap();
    let s3 = toc_re
        .replace(&s2, |c: &Captures| {
            let v = c.get(2).or_else(|| c.get(3)).map(|m| m.as_str()).unwrap_or("");
            if removed.contains(v) {
                c[1].to_string()
            } else {
                c[0].to_string()
            }
        })
        .into_owned();
    let changed = s3 != opf;
    (s3, changed)
}

/// Perbaiki semua masalah yang bisa diperbaiki otomatis. touched berisi jalur (relatif) berkas yang ditulis ulang.
pub fn fix(dir: &str) -> Result<String, String> {
    let root = Path::new(dir);
    let fixed: Vec<String> = check(dir).into_iter().filter(|i| i.fix).map(|i| i.msg).collect();
    let mut touched: Vec<String> = Vec::new();

    let mime_ok = std::fs::read(root.join("mimetype")).map(|b| b.as_slice() == MIME).unwrap_or(false);
    if !mime_ok {
        std::fs::write(root.join("mimetype"), MIME).map_err(|e| format!("tidak bisa menulis mimetype: {}", e))?;
        touched.push("mimetype".to_string());
    }

    if let Ok(opf_rel) = opf_path(root) {
        if let Some(opf) = read_text(&root.join(&opf_rel)) {
            let (new_opf, changed) = fix_opf(root, &opf_rel, &opf);
            if changed {
                std::fs::write(root.join(&opf_rel), new_opf.as_bytes()).map_err(|e| format!("tidak bisa menulis {}: {}", opf_rel, e))?;
                touched.push(opf_rel.clone());
            }
            for p in manifest_html(root, &opf_rel, &new_opf) {
                if let Some(t) = read_text(&root.join(&p)) {
                    let (_, newt) = analyze_html(root, &p, &t, true);
                    if let Some(n) = newt {
                        std::fs::write(root.join(&p), n.as_bytes()).map_err(|e| format!("tidak bisa menulis {}: {}", p, e))?;
                        touched.push(p.clone());
                    }
                }
            }
        }
    }

    let left = check(dir).len();
    serde_json::to_string(&FixReport { fixed, touched, left }).map_err(|e| e.to_string())
}

pub fn check_json(dir: &str) -> Result<String, String> {
    serde_json::to_string(&Report { issues: check(dir) }).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn put(root: &Path, rel: &str, data: &[u8]) {
        let p = root.join(rel);
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        std::fs::write(p, data).unwrap();
    }

    const PNG: &[u8] = &[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0];
    const CONTAINER: &str = r#"<?xml version="1.0"?><container><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#;

    fn tmp(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("epubcheck_{}_{}", std::process::id(), name));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn healthy_epub_has_no_issues() {
        let d = tmp("ok");
        put(&d, "mimetype", MIME);
        put(&d, "META-INF/container.xml", CONTAINER.as_bytes());
        put(
            &d,
            "OEBPS/content.opf",
            br#"<package><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="img" href="img.png" media-type="image/png"/></manifest><spine><itemref idref="c1"/></spine></package>"#,
        );
        put(&d, "OEBPS/c1.xhtml", br#"<html><body><p id="a">x</p><img src="img.png"/></body></html>"#);
        put(&d, "OEBPS/img.png", PNG);
        assert!(check(d.to_str().unwrap()).is_empty());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn broken_epub_is_detected_and_fixed() {
        let d = tmp("bad");
        put(&d, "mimetype", b"application/epub+zip\n");
        put(&d, "META-INF/container.xml", CONTAINER.as_bytes());
        put(
            &d,
            "OEBPS/content.opf",
            br#"<package><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="gone" href="gone.xhtml" media-type="application/xhtml+xml"/><item id="img" href="img.png" media-type="image/png"/></manifest><spine><itemref idref="c1"/><itemref idref="gone"/></spine></package>"#,
        );
        put(&d, "OEBPS/c1.xhtml", br#"<html><body><p id="a">x</p><p id="a">y</p><img src="missing.png"/></body></html>"#);
        put(&d, "OEBPS/img.png", PNG);
        let dir = d.to_str().unwrap();

        let before: Vec<String> = check(dir).into_iter().map(|i| i.code).collect();
        for want in ["mimetype", "manifest_missing", "id_dup", "img_missing"] {
            assert!(before.iter().any(|c| c == want), "tidak terdeteksi: {}", want);
        }

        let js = fix(dir).unwrap();
        let v: serde_json::Value = serde_json::from_str(&js).unwrap();
        assert!(v["fixed"].as_array().unwrap().len() >= 4);
        assert_eq!(v["left"].as_u64().unwrap(), 0);

        assert!(check(dir).iter().all(|i| !i.fix));
        assert_eq!(std::fs::read(d.join("mimetype")).unwrap(), MIME);
        let opf = std::fs::read_to_string(d.join("OEBPS/content.opf")).unwrap();
        assert!(!opf.contains("gone"));
        let ch = std::fs::read_to_string(d.join("OEBPS/c1.xhtml")).unwrap();
        assert!(ch.contains(r#"id="a_2""#));
        assert!(!ch.contains("missing.png"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn corrupt_image_is_reported_not_fixed() {
        let d = tmp("corrupt");
        put(&d, "mimetype", MIME);
        put(&d, "META-INF/container.xml", CONTAINER.as_bytes());
        put(
            &d,
            "OEBPS/content.opf",
            br#"<package><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>"#,
        );
        put(&d, "OEBPS/c1.xhtml", br#"<html><body><img src="bad.png"/></body></html>"#);
        put(&d, "OEBPS/bad.png", b"bukan gambar");
        let r = check(d.to_str().unwrap());
        assert_eq!(r.len(), 1);
        assert_eq!(r[0].code, "img_corrupt");
        assert!(!r[0].fix);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn missing_container_stops_early() {
        let d = tmp("nocont");
        put(&d, "mimetype", MIME);
        let r = check(d.to_str().unwrap());
        assert_eq!(r.len(), 1);
        assert_eq!(r[0].code, "container");
        let _ = std::fs::remove_dir_all(&d);
    }
}
