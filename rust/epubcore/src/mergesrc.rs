//! Membaca EPUB sumber yang sudah dibongkar ke sebuah folder untuk fitur "Sisipkan dari file EPUB" di editor:
//! daftar bab yang layak disisipkan (menurut urutan baca, dengan judul dari daftar isi sumber) dan berkas yang tidak ikut disalin.

use std::collections::{HashMap, HashSet};
use std::fs;

use regex::Regex;
use serde::Serialize;

use crate::util::{attr, dir_of, join_path, strip_tags};

#[derive(Serialize)]
struct Ch {
    p: String, // jalur bab relatif terhadap folder OPF
    t: String, // judul
}

#[derive(Serialize)]
struct Out {
    dir: String, // folder OPF relatif terhadap folder bongkar ("" bila di akar)
    chapters: Vec<Ch>,
    skip: Vec<String>, // berkas (relatif terhadap folder OPF) yang tidak ikut disalin: OPF, nav, ncx
}

fn read(dir: &str, rel: &str) -> Option<String> {
    let b = fs::read(format!("{}/{}", dir, rel)).ok()?;
    Some(String::from_utf8_lossy(&b).to_string())
}

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<&str>>().join(" ")
}

/// Buang isi <script> dan <style> sebelum teks diambil.
fn without_scripts(h: &str, re_script: &Regex, re_style: &Regex) -> String {
    let a = re_script.replace_all(h, "").to_string();
    re_style.replace_all(&a, "").to_string()
}

pub fn scan(dir: &str) -> Result<String, String> {
    let cont = read(dir, "META-INF/container.xml").ok_or_else(|| "container.xml tidak ada".to_string())?;
    let root_re = Regex::new(r"(?is)<rootfile\b[^>]*>").map_err(|e| e.to_string())?;
    let opf_raw = root_re
        .find(&cont)
        .and_then(|m| attr(m.as_str(), "full-path"))
        .ok_or_else(|| "rootfile tidak ditemukan".to_string())?;
    let opf_path = join_path("", &opf_raw);
    let opf = read(dir, &opf_path).ok_or_else(|| "OPF tidak terbaca".to_string())?;
    let opf_dir = dir_of(&opf_path).to_string();
    let strip_dir = |p: &str| -> String {
        if opf_dir.is_empty() {
            p.to_string()
        } else {
            match p.strip_prefix(&format!("{}/", opf_dir)) {
                Some(r) => r.to_string(),
                None => p.to_string(),
            }
        }
    };

    // manifest
    let item_re = Regex::new(r"(?is)<item\b[^>]*>").map_err(|e| e.to_string())?;
    let mut items: HashMap<String, String> = HashMap::new();
    let mut item_order: Vec<String> = Vec::new();
    for m in item_re.find_iter(&opf) {
        let tag = m.as_str().to_string();
        if let Some(id) = attr(&tag, "id") {
            items.insert(id, tag.clone());
        }
        item_order.push(tag);
    }

    let mut skip: Vec<String> = Vec::new();
    skip.push(opf_path.rsplit('/').next().unwrap_or("").to_string());

    // judul bab dari daftar isi sumber (nav dan/atau ncx)
    let nav_block_re = Regex::new(r"(?is)<nav\b.*?</nav>").map_err(|e| e.to_string())?;
    let a_re = Regex::new(r"(?is)<a\b([^>]*)>(.*?)</a>").map_err(|e| e.to_string())?;
    let np_re = Regex::new(r#"(?is)<navPoint\b.*?<text[^>]*>(.*?)</text>.*?<content[^>]*\bsrc\s*=\s*["']([^"']+)["']"#)
        .map_err(|e| e.to_string())?;
    let mut labels: HashMap<String, String> = HashMap::new();
    for tag in &item_order {
        let props = attr(tag, "properties").unwrap_or_default();
        let mt = attr(tag, "media-type").unwrap_or_default();
        let is_nav = props.contains("nav");
        let is_ncx = mt.contains("ncx");
        if !is_nav && !is_ncx {
            continue;
        }
        let href = match attr(tag, "href") {
            Some(h) => h,
            None => continue,
        };
        let path = join_path(&opf_dir, &href);
        skip.push(strip_dir(&path));
        let text = match read(dir, &path) {
            Some(t) => t,
            None => continue,
        };
        let base = dir_of(&path).to_string();
        if is_nav {
            for nb in nav_block_re.find_iter(&text) {
                for c in a_re.captures_iter(nb.as_str()) {
                    let h = match attr(&c[1], "href") {
                        Some(h) => h,
                        None => continue,
                    };
                    let p = join_path(&base, &h);
                    let t = squash(&strip_tags(&c[2]));
                    if !t.is_empty() {
                        labels.entry(p).or_insert(t);
                    }
                }
            }
        } else {
            for c in np_re.captures_iter(&text) {
                let p = join_path(&base, &c[2]);
                let t = squash(&strip_tags(&c[1]));
                if !t.is_empty() {
                    labels.entry(p).or_insert(t);
                }
            }
        }
    }

    // bab menurut urutan baca
    let ref_re = Regex::new(r"(?is)<itemref\b[^>]*>").map_err(|e| e.to_string())?;
    let body_re = Regex::new(r"(?is)<body\b[^>]*>(.*)</body>").map_err(|e| e.to_string())?;
    let script_re = Regex::new(r"(?is)<script\b.*?</script>").map_err(|e| e.to_string())?;
    let style_re = Regex::new(r"(?is)<style\b.*?</style>").map_err(|e| e.to_string())?;
    let img_re = Regex::new(r"(?i)<(?:img|image)\b").map_err(|e| e.to_string())?;
    let h_re = Regex::new(r"(?is)<h[123]\b[^>]*>(.*?)</h[123]>").map_err(|e| e.to_string())?;
    let title_re = Regex::new(r"(?is)<title[^>]*>(.*?)</title>").map_err(|e| e.to_string())?;

    let mut chapters: Vec<Ch> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    let mut n: usize = 0;
    for m in ref_re.find_iter(&opf) {
        let idref = match attr(m.as_str(), "idref") {
            Some(v) => v,
            None => continue,
        };
        let item = match items.get(&idref) {
            Some(t) => t,
            None => continue,
        };
        if attr(item, "properties").unwrap_or_default().contains("nav") {
            continue;
        }
        let href = match attr(item, "href") {
            Some(h) => h,
            None => continue,
        };
        let path = join_path(&opf_dir, &href);
        if !seen.insert(path.clone()) {
            continue; // bab yang muncul dua kali di urutan baca hanya disisipkan sekali
        }
        let html = match read(dir, &path) {
            Some(h) => h,
            None => continue,
        };
        let mt = attr(item, "media-type").unwrap_or_default();
        let low = path.to_lowercase();
        if !mt.contains("html") && !low.ends_with("html") && !low.ends_with("htm") {
            continue;
        }
        let body = match body_re.captures(&html) {
            Some(c) => c[1].to_string(),
            None => html.clone(),
        };
        let clean = without_scripts(&body, &script_re, &style_re);
        let text = squash(&strip_tags(&clean));
        let has_img = img_re.is_match(&body);
        let name_low = path.rsplit('/').next().unwrap_or("").to_lowercase();
        let cover_like = name_low.contains("cover") || name_low.contains("sampul") || name_low.contains("titlepage");
        let tl = text.chars().count();
        if tl < 5 && !has_img {
            continue;
        }
        if n == 0 && cover_like && tl < 80 && has_img {
            n += 1; // halaman sampul sumber tidak ikut disisipkan
            continue;
        }
        n += 1;
        let mut t = labels.get(&path).cloned().unwrap_or_default();
        if t.is_empty() {
            if let Some(c) = h_re.captures(&body) {
                t = squash(&strip_tags(&c[1]));
            }
        }
        if t.is_empty() {
            if let Some(c) = title_re.captures(&html) {
                t = squash(&strip_tags(&c[1]));
            }
        }
        if t.is_empty() {
            t = format!("Bab {}", n);
        }
        chapters.push(Ch { p: strip_dir(&path), t });
    }

    let out = Out { dir: opf_dir.clone(), chapters, skip };
    serde_json::to_string(&out).map_err(|e| e.to_string())
}
