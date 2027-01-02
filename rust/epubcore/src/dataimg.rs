//! Mengubah gambar inline (`<img src="data:image/...;base64,...">`, hasil sisip gambar di editor)
//! menjadi berkas gambar sungguhan di dalam folder EPUB: `images/edit_<hash>.<ext>` + entri manifest OPF.
//! Dengan begitu gambarnya terdaftar di "Gambar di buku" (Alat EPUB) dan bisa diganti/dihapus/jadi sampul.

use crate::util::{b64_decode, percent_decode};
use regex::Regex;
use std::collections::HashMap;
use std::fs;
use std::path::{Component, Path, PathBuf};

/// Hash FNV-1a 64-bit (cukup untuk menamai berkas; gambar yang sama dipakai ulang).
fn fnv_hex(b: &[u8]) -> String {
    let mut h: u64 = 0xcbf29ce484222325;
    for &x in b {
        h ^= x as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", h)[..10].to_string()
}

fn kind(sub: &str) -> Option<(&'static str, &'static str)> {
    match sub.to_ascii_lowercase().as_str() {
        "png" => Some(("png", "image/png")),
        "jpeg" | "jpg" => Some(("jpg", "image/jpeg")),
        "gif" => Some(("gif", "image/gif")),
        "webp" => Some(("webp", "image/webp")),
        _ => None,
    }
}

fn collect_html(dir: &Path, out: &mut Vec<PathBuf>) {
    let rd = match fs::read_dir(dir) {
        Ok(r) => r,
        Err(_) => return,
    };
    for e in rd.flatten() {
        let p = e.path();
        if p.is_dir() {
            collect_html(&p, out);
        } else if let Some(x) = p.extension().and_then(|x| x.to_str()) {
            let x = x.to_ascii_lowercase();
            if x == "xhtml" || x == "html" || x == "htm" {
                out.push(p);
            }
        }
    }
}

/// Jalur relatif dari folder `from` ke berkas `to` (keduanya di bawah folder yang sama), pemisah '/'.
fn rel_path(from: &Path, to: &Path) -> String {
    let a: Vec<Component> = from.components().collect();
    let b: Vec<Component> = to.components().collect();
    let mut i = 0;
    while i < a.len() && i < b.len() && a[i] == b[i] {
        i += 1;
    }
    let mut parts: Vec<String> = Vec::new();
    for _ in i..a.len() {
        parts.push("..".to_string());
    }
    for c in &b[i..] {
        parts.push(c.as_os_str().to_string_lossy().to_string());
    }
    parts.join("/").replace(' ', "%20")
}

/// Mengembalikan jumlah tag gambar yang diubah. Folder EPUB hasil ekstrak (berisi META-INF/container.xml).
pub fn externalize(dir: &str) -> Result<usize, String> {
    let root = Path::new(dir);
    let cont = fs::read_to_string(root.join("META-INF/container.xml")).map_err(|_| "container.xml tidak ada".to_string())?;
    let full = Regex::new(r#"full-path\s*=\s*"([^"]+)""#)
        .unwrap()
        .captures(&cont)
        .map(|c| c[1].to_string())
        .ok_or("container.xml tidak menyebut berkas OPF")?;
    let opf = root.join(percent_decode(&full));
    let mut xml = fs::read_to_string(&opf).map_err(|_| "berkas OPF tidak terbaca".to_string())?;
    let opf_dir = opf.parent().map(|p| p.to_path_buf()).unwrap_or_else(|| root.to_path_buf());

    let re = Regex::new(r#"(?is)(<img\b[^>]*?\bsrc\s*=\s*)(["'])data:image/([a-zA-Z0-9.+-]+);base64,([A-Za-z0-9+/=\s]+?)["']"#).unwrap();

    let mut files = Vec::new();
    collect_html(root, &mut files);
    files.sort();

    let mut made: HashMap<String, String> = HashMap::new(); // hash -> href relatif terhadap OPF
    let mut total = 0usize;
    let mut opf_changed = false;

    for f in files {
        let html = match fs::read_to_string(&f) {
            Ok(h) => h,
            Err(_) => continue,
        };
        if !html.to_ascii_lowercase().contains("data:image/") {
            continue;
        }
        let ch_dir = f.parent().map(|p| p.to_path_buf()).unwrap_or_else(|| root.to_path_buf());
        let mut changed = 0usize;
        let out = re.replace_all(&html, |c: &regex::Captures| {
            let whole = c[0].to_string();
            let (ext, mime) = match kind(&c[3]) {
                Some(k) => k,
                None => return whole,
            };
            let bytes = b64_decode(&c[4]);
            if bytes.is_empty() {
                return whole;
            }
            let hash = fnv_hex(&bytes);
            let href = made
                .entry(hash.clone())
                .or_insert_with(|| {
                    let h = format!("images/edit_{}.{}", hash, ext);
                    let path = opf_dir.join(&h);
                    if let Some(p) = path.parent() {
                        let _ = fs::create_dir_all(p);
                    }
                    if !path.exists() {
                        let _ = fs::write(&path, &bytes);
                    }
                    if !xml.contains(&format!("href=\"{}\"", h)) {
                        let item = format!("<item id=\"img_edit_{}\" href=\"{}\" media-type=\"{}\"/></manifest>", hash, h, mime);
                        xml = xml.replacen("</manifest>", &item, 1);
                        opf_changed = true;
                    }
                    h
                })
                .clone();
            changed += 1;
            let rel = rel_path(&ch_dir, &opf_dir.join(&href));
            format!("{}{}{}{}", &c[1], &c[2], rel, &c[2])
        });
        if changed > 0 && out != html {
            fs::write(&f, out.as_bytes()).map_err(|e| format!("gagal menulis bab: {}", e))?;
            total += changed;
        }
    }
    if opf_changed {
        fs::write(&opf, xml).map_err(|e| format!("gagal menulis OPF: {}", e))?;
    }
    Ok(total)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_data_image() {
        let d = std::env::temp_dir().join(format!("dataimg_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(d.join("META-INF")).unwrap();
        fs::create_dir_all(d.join("OEBPS/text")).unwrap();
        fs::write(d.join("META-INF/container.xml"), r#"<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>"#).unwrap();
        fs::write(d.join("OEBPS/content.opf"), "<package><manifest></manifest></package>").unwrap();
        fs::write(d.join("OEBPS/text/c1.xhtml"), r#"<p><img src="data:image/png;base64,iVBORw0KGgo="/></p>"#).unwrap();
        let n = externalize(d.to_str().unwrap()).unwrap();
        assert_eq!(n, 1);
        let h = fs::read_to_string(d.join("OEBPS/text/c1.xhtml")).unwrap();
        assert!(h.contains("../images/edit_"), "{}", h);
        assert!(!h.contains("data:image"));
        assert!(fs::read_to_string(d.join("OEBPS/content.opf")).unwrap().contains("media-type=\"image/png\""));
        let _ = fs::remove_dir_all(&d);
    }
}
