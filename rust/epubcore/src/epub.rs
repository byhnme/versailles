use std::collections::HashMap;
use std::io::{Cursor, Read, Write};

use regex::Regex;
use serde::Serialize;
use zip::write::SimpleFileOptions;
use zip::CompressionMethod;

use crate::util::*;

#[derive(Serialize, Clone)]
pub struct TocItem {
    pub title: String,
    pub idx: usize,
}

#[derive(Serialize)]
pub struct Info {
    pub title: String,
    pub chapters: usize,
    pub toc: Vec<TocItem>,
}

pub struct Book {
    pub(crate) files: Vec<(String, Vec<u8>)>,
    pub(crate) index: HashMap<String, usize>,
    pub(crate) chapters: Vec<String>,
    pub(crate) title: String,
    pub(crate) edited: HashMap<usize, String>,
    pub(crate) opf_path: String,
    pub(crate) nav_path: Option<String>,
    pub(crate) ncx_path: Option<String>,
    pub(crate) toc: Vec<TocItem>,
}

impl Book {
    pub(crate) fn text(&self, path: &str) -> Option<String> {
        self.index
            .get(path)
            .map(|&i| String::from_utf8_lossy(&self.files[i].1).to_string())
    }

    pub fn from_bytes(bytes: &[u8]) -> Result<(Book, Info), String> {
        let mut zip = zip::ZipArchive::new(Cursor::new(bytes))
            .map_err(|e| format!("EPUB tidak valid: {e}"))?;
        let mut files: Vec<(String, Vec<u8>)> = Vec::new();
        let mut index: HashMap<String, usize> = HashMap::new();
        for i in 0..zip.len() {
            let mut f = zip.by_index(i).map_err(|e| e.to_string())?;
            if f.is_dir() {
                continue;
            }
            let name = f.name().to_string();
            let mut buf = Vec::with_capacity(f.size() as usize);
            f.read_to_end(&mut buf).map_err(|e| e.to_string())?;
            index.insert(name.clone(), files.len());
            files.push((name, buf));
        }
        let mut book = Book {
            files,
            index,
            chapters: Vec::new(),
            title: String::new(),
            edited: HashMap::new(),
            opf_path: String::new(),
            nav_path: None,
            ncx_path: None,
            toc: Vec::new(),
        };

        let container = book.text("META-INF/container.xml").ok_or("container.xml tidak ada")?;
        let re_opf = Regex::new(r#"full-path\s*=\s*["']([^"']+)["']"#).unwrap();
        let opf_path = re_opf
            .captures(&container)
            .map(|c| percent_decode(&c[1]))
            .ok_or("OPF tidak ditemukan")?;
        let opf = book.text(&opf_path).ok_or("file OPF tidak ada")?;
        let opf_dir = dir_of(&opf_path).to_string();

        // manifest + spine
        let re_item = Regex::new(r"(?is)<item\b[^>]*>").unwrap();
        let mut manifest: HashMap<String, String> = HashMap::new();
        let mut items: Vec<String> = Vec::new();
        for m in re_item.find_iter(&opf) {
            let t = m.as_str();
            items.push(t.to_string());
            if let (Some(id), Some(h)) = (attr(t, "id"), attr(t, "href")) {
                manifest.insert(id, h);
            }
        }
        let re_ref = Regex::new(r"(?is)<itemref\b[^>]*>").unwrap();
        let mut chapters: Vec<String> = Vec::new();
        for m in re_ref.find_iter(&opf) {
            if let Some(idref) = attr(m.as_str(), "idref") {
                if let Some(h) = manifest.get(&idref) {
                    let p = join_path(&opf_dir, h);
                    if book.index.contains_key(&p) {
                        chapters.push(p);
                    }
                }
            }
        }
        if chapters.is_empty() {
            return Err("EPUB tidak berisi bab".into());
        }

        // judul buku
        let re_title = Regex::new(r"(?is)<dc:title[^>]*>(.*?)</dc:title>").unwrap();
        let title = re_title.captures(&opf).map(|c| strip_tags(&c[1])).unwrap_or_default();

        // daftar isi
        let nav_path = items
            .iter()
            .find(|t| attr(t, "properties").map_or(false, |p| p.contains("nav")))
            .and_then(|t| attr(t, "href"))
            .map(|h| join_path(&opf_dir, &h));
        let ncx_path = items
            .iter()
            .find(|t| attr(t, "media-type").map_or(false, |p| p.contains("ncx")))
            .and_then(|t| attr(t, "href"))
            .map(|h| join_path(&opf_dir, &h));

        let idx_of = |base: &str, href: &str| -> Option<usize> {
            let p = join_path(dir_of(base), href);
            chapters.iter().position(|c| *c == p)
        };
        let mut toc: Vec<TocItem> = Vec::new();
        if let Some(np) = nav_path.as_ref().filter(|p| book.index.contains_key(p.as_str())) {
            let t = book.text(np).unwrap_or_default();
            let re_nav_toc = Regex::new(r#"(?is)<nav\b[^>]*type\s*=\s*["']toc["'][^>]*>.*?</nav>"#).unwrap();
            let re_nav_any = Regex::new(r"(?is)<nav\b.*?</nav>").unwrap();
            let block = re_nav_toc
                .find(&t)
                .or_else(|| re_nav_any.find(&t))
                .map(|m| m.as_str().to_string())
                .unwrap_or(t.clone());
            let re_a = Regex::new(r#"(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>"#).unwrap();
            for c in re_a.captures_iter(&block) {
                let name = strip_tags(&c[2]);
                if let Some(i) = idx_of(np, &c[1]) {
                    if !name.is_empty() {
                        toc.push(TocItem { title: name, idx: i });
                    }
                }
            }
        } else if let Some(np) = ncx_path.as_ref().filter(|p| book.index.contains_key(p.as_str())) {
            let t = book.text(np).unwrap_or_default();
            let re_np = Regex::new(
                r#"(?is)<navPoint\b.*?<text>(.*?)</text>.*?<content[^>]*src\s*=\s*["']([^"']+)["']"#,
            )
            .unwrap();
            for c in re_np.captures_iter(&t) {
                let name = strip_tags(&c[1]);
                if let Some(i) = idx_of(np, &c[2]) {
                    if !name.is_empty() {
                        toc.push(TocItem { title: name, idx: i });
                    }
                }
            }
        }
        if toc.is_empty() {
            toc = (0..chapters.len()).map(|i| TocItem { title: format!("Bab {}", i + 1), idx: i }).collect();
        }

        book.chapters = chapters;
        book.title = title.clone();
        book.opf_path = opf_path.clone();
        book.nav_path = nav_path.clone();
        book.ncx_path = ncx_path.clone();
        book.toc = toc.clone();
        let info = Info { title, chapters: book.chapters.len(), toc };
        Ok((book, info))
    }

    pub fn info(&self) -> Info {
        Info { title: self.title.clone(), chapters: self.chapters.len(), toc: self.toc.clone() }
    }

    /// HTML satu bab, siap ditampilkan: hanya isi <body>, gambar disematkan sebagai data URI.
    pub fn chapter(&self, idx: usize) -> Result<String, String> {
        let path = self.chapters.get(idx).ok_or("bab tidak ada")?;
        let raw = match self.edited.get(&idx) {
            Some(h) => h.clone(),
            None => self.text(path).unwrap_or_default(),
        };
        Ok(self.render(path, &raw))
    }

    fn render(&self, path: &str, raw: &str) -> String {
        let re_body = Regex::new(r"(?is)<body[^>]*>(.*)</body>").unwrap();
        let mut body = re_body
            .captures(raw)
            .map(|c| c[1].to_string())
            .unwrap_or_else(|| raw.to_string());
        for pat in [r"(?is)<script\b.*?</script>", r"(?is)<style\b.*?</style>"] {
            body = Regex::new(pat).unwrap().replace_all(&body, "").to_string();
        }
        // <svg><image href=..> -> <img src=..>
        let re_image = Regex::new(r#"(?is)<image\b[^>]*?href\s*=\s*["']([^"']+)["'][^>]*>(?:\s*</image>)?"#).unwrap();
        body = re_image.replace_all(&body, "<img src=\"${1}\"/>").to_string();
        body = Regex::new(r"(?is)</?svg\b[^>]*>").unwrap().replace_all(&body, "").to_string();

        let dir = dir_of(path).to_string();
        let re_img = Regex::new(r"(?is)<img\b[^>]*>").unwrap();
        re_img
            .replace_all(&body, |c: &regex::Captures| {
                let tag = c[0].to_string();
                let src = attr(&tag, "src").unwrap_or_default();
                if src.starts_with("data:") {
                    return tag;
                }
                let p = join_path(&dir, &src);
                match self.index.get(&p) {
                    Some(&i) => format!(
                        r#"<img data-src="{}" src="data:{};base64,{}" alt=""/>"#,
                        esc_attr(&src),
                        mime_for(&p),
                        b64(&self.files[i].1)
                    ),
                    None => String::new(),
                }
            })
            .to_string()
    }

    /// Simpan hasil edit satu bab (HTML dari editor) sebagai XHTML.
    pub fn set_chapter(&mut self, idx: usize, html: &str) -> Result<(), String> {
        if idx >= self.chapters.len() {
            return Err("bab tidak ada".into());
        }
        let re_img = Regex::new(r"(?is)<img\b[^>]*>").unwrap();
        let fixed = re_img
            .replace_all(html, |c: &regex::Captures| {
                let t = c[0].to_string();
                match attr(&t, "data-src") {
                    Some(s) => format!(r#"<img src="{}" alt=""/>"#, esc_attr(&s)),
                    None => {
                        if t.ends_with("/>") {
                            t
                        } else {
                            format!("{}/>", &t[..t.len() - 1])
                        }
                    }
                }
            })
            .to_string();
        let fixed = to_xhtml(&fixed);
        let xhtml = format!(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>{}</title></head><body>{}</body></html>",
            esc_text(&self.title),
            fixed
        );
        self.edited.insert(idx, xhtml);
        Ok(())
    }

    /// Bangun ulang file EPUB (mimetype pertama dan tidak dikompres).
    pub fn export(&self) -> Result<Vec<u8>, String> {
        let mut out = Cursor::new(Vec::new());
        {
            let mut z = zip::ZipWriter::new(&mut out);
            let stored = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
            let deflated = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
            if let Some(&i) = self.index.get("mimetype") {
                z.start_file("mimetype", stored).map_err(|e| e.to_string())?;
                z.write_all(&self.files[i].1).map_err(|e| e.to_string())?;
            }
            for (name, data) in self.files.iter() {
                if name == "mimetype" {
                    continue;
                }
                let bytes: &[u8] = match self
                    .chapters
                    .iter()
                    .position(|c| c == name)
                    .and_then(|k| self.edited.get(&k))
                {
                    Some(h) => h.as_bytes(),
                    None => data.as_slice(),
                };
                z.start_file(name.as_str(), deflated).map_err(|e| e.to_string())?;
                z.write_all(bytes).map_err(|e| e.to_string())?;
            }
            z.finish().map_err(|e| e.to_string())?;
        }
        Ok(out.into_inner())
    }
}

fn collect_files(root: &std::path::Path, cur: &std::path::Path, out: &mut Vec<(String, std::path::PathBuf)>) -> Result<(), String> {
    let rd = std::fs::read_dir(cur).map_err(|e| format!("tidak bisa membaca folder: {}", e))?;
    for ent in rd {
        let ent = ent.map_err(|e| e.to_string())?;
        let p = ent.path();
        let ft = ent.file_type().map_err(|e| e.to_string())?;
        if ft.is_dir() {
            collect_files(root, &p, out)?;
        } else if ft.is_file() {
            let rel = p.strip_prefix(root).map_err(|e| e.to_string())?;
            let name = rel
                .components()
                .map(|c| c.as_os_str().to_string_lossy().to_string())
                .collect::<Vec<String>>()
                .join("/");
            out.push((name, p));
        }
    }
    Ok(())
}

/// Bongkar byte EPUB (zip) ke folder kerja. Entri dengan jalur berbahaya (../ atau mutlak) dilewati.
pub fn unzip_to(bytes: &[u8], dir: &str) -> Result<(), String> {
    let mut zip = zip::ZipArchive::new(Cursor::new(bytes)).map_err(|e| format!("EPUB tidak valid: {e}"))?;
    let root = std::path::Path::new(dir);
    std::fs::create_dir_all(root).map_err(|e| format!("tidak bisa membuat folder kerja: {e}"))?;
    for i in 0..zip.len() {
        let mut f = zip.by_index(i).map_err(|e| e.to_string())?;
        let rel = match f.enclosed_name() {
            Some(p) => p,
            None => continue,
        };
        let out = root.join(rel);
        if f.is_dir() {
            std::fs::create_dir_all(&out).map_err(|e| e.to_string())?;
            continue;
        }
        if let Some(parent) = out.parent() {
            std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut fo = std::fs::File::create(&out).map_err(|e| format!("tidak bisa menulis berkas: {e}"))?;
        std::io::copy(&mut f, &mut fo).map_err(|e| e.to_string())?;
    }
    Ok(())
}

/// Kemas folder kerja EPUB menjadi berkas .epub langsung dari disk (mimetype pertama dan tidak dikompres).
pub fn zip_dir(dir: &str, out: &str) -> Result<(), String> {
    let root = std::path::Path::new(dir);
    let mut files: Vec<(String, std::path::PathBuf)> = Vec::new();
    collect_files(root, root, &mut files)?;
    files.sort_by(|a, b| a.0.cmp(&b.0));
    let fo = std::fs::File::create(out).map_err(|e| format!("tidak bisa membuat berkas keluaran: {}", e))?;
    let mut z = zip::ZipWriter::new(std::io::BufWriter::new(fo));
    let stored = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
    let deflated = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    if let Some((_, path)) = files.iter().find(|(n, _)| n.as_str() == "mimetype") {
        let b = std::fs::read(path).map_err(|e| e.to_string())?;
        z.start_file("mimetype", stored).map_err(|e| e.to_string())?;
        z.write_all(&b).map_err(|e| e.to_string())?;
    }
    for (name, path) in files.iter() {
        if name.as_str() == "mimetype" {
            continue;
        }
        let mut f = std::fs::File::open(path).map_err(|e| format!("tidak bisa membuka {}: {}", name, e))?;
        z.start_file(name.as_str(), deflated).map_err(|e| e.to_string())?;
        std::io::copy(&mut f, &mut z).map_err(|e| e.to_string())?;
    }
    let mut w = z.finish().map_err(|e| e.to_string())?;
    w.flush().map_err(|e| e.to_string())?;
    Ok(())
}

#[cfg(test)]
mod zip_dir_tests {
    use super::*;

    #[test]
    fn zip_dir_puts_mimetype_first_and_stored() {
        let base = std::env::temp_dir().join(format!("epubcore_zip_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&base);
        std::fs::create_dir_all(base.join("OEBPS")).unwrap();
        std::fs::write(base.join("mimetype"), b"application/epub+zip").unwrap();
        std::fs::write(base.join("OEBPS/a.xhtml"), b"<p>hai</p>").unwrap();
        let out = std::env::temp_dir().join(format!("epubcore_zip_{}.epub", std::process::id()));
        zip_dir(base.to_str().unwrap(), out.to_str().unwrap()).unwrap();
        let mut z = zip::ZipArchive::new(std::fs::File::open(&out).unwrap()).unwrap();
        assert_eq!(z.len(), 2);
        {
            let f = z.by_index(0).unwrap();
            assert_eq!(f.name(), "mimetype");
            assert_eq!(f.compression(), CompressionMethod::Stored);
        }
        assert_eq!(z.by_index(1).unwrap().name(), "OEBPS/a.xhtml");
        let _ = std::fs::remove_dir_all(&base);
        let _ = std::fs::remove_file(&out);
    }
}
