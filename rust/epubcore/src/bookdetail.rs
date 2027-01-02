//! Detail Buku: baca dan tulis metadata lengkap langsung dari byte EPUB (judul, penulis, bahasa, penerbit, tanggal terbit,
//! deskripsi, seri, subjek) plus angka ringkas (jumlah bab, kata, perkiraan halaman, ukuran). Logika OPF memakai ulang
//! `metacore` (judul/penulis/bahasa) dan `bookmeta` (deskripsi/penerbit/seri/tanggal).

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::epub::Book;
use crate::util::strip_tags;
use crate::{bookmeta, metacore, searchtext};

#[derive(Serialize, Deserialize, Default, Clone)]
#[serde(default)]
pub struct Detail {
    pub title: String,
    pub creator: String,
    pub language: String,
    pub publisher: String,
    pub date: String,
    pub description: String,
    pub series: String,
    #[serde(rename = "seriesIndex")]
    pub series_index: String,
    pub identifier: String,
    pub subjects: Vec<String>,
    pub modified: String,
    pub chapters: usize,
    pub words: i64,
    pub pages: usize,
    pub size: usize,
}

fn esc(v: &str) -> String {
    v.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<&str>>().join(" ")
}

fn first_tag(xml: &str, pattern: &str) -> String {
    match Regex::new(pattern) {
        Ok(re) => re.captures(xml).map(|c| squash(&strip_tags(&c[1]))).unwrap_or_default(),
        Err(_) => String::new(),
    }
}

/// JSON Detail dari byte EPUB.
pub fn read(bytes: &[u8]) -> Result<String, String> {
    let (book, _) = Book::from_bytes(bytes)?;
    let opf = book.text(&book.opf_path).ok_or("file OPF tidak ada")?;
    let core: serde_json::Value = serde_json::from_str(&metacore::read_core(&opf)?).map_err(|e| e.to_string())?;
    let s = |k: &str| core.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
    let extra = bookmeta::read(&opf);
    let mut subjects: Vec<String> = Vec::new();
    if let Ok(re) = Regex::new(r"(?is)<dc:subject\b[^>]*>(.*?)</dc:subject>") {
        for c in re.captures_iter(&opf) {
            let v = squash(&strip_tags(&c[1]));
            if !v.is_empty() && !subjects.contains(&v) {
                subjects.push(v);
            }
        }
    }
    let mut words: i64 = 0;
    for p in book.chapters.iter() {
        if let Some(h) = book.text(p) {
            let n = searchtext::word_count(&h);
            if n > 0 {
                words += n as i64;
            }
        }
    }
    let pages = if words > 0 { ((words + 299) / 300) as usize } else { 0 };
    let d = Detail {
        title: s("title"),
        creator: s("creator"),
        language: s("language"),
        publisher: extra.publisher,
        date: extra.date,
        description: extra.description,
        series: extra.series,
        series_index: extra.series_index,
        identifier: first_tag(&opf, r"(?is)<dc:identifier\b[^>]*>(.*?)</dc:identifier>"),
        subjects,
        modified: first_tag(&opf, r#"(?is)<meta\b[^>]*property\s*=\s*["']dcterms:modified["'][^>]*>(.*?)</meta>"#),
        chapters: book.chapters.len(),
        words,
        pages,
        size: bytes.len(),
    };
    serde_json::to_string(&d).map_err(|e| e.to_string())
}

/// Ganti semua <dc:subject> dengan daftar baru (kosong = hapus semua).
pub fn set_subjects(xml: &str, subjects: &[String]) -> String {
    let mut x = match Regex::new(r"(?is)\s*<dc:subject\b[^>]*>.*?</dc:subject>") {
        Ok(re) => re.replace_all(xml, "").to_string(),
        Err(_) => return xml.to_string(),
    };
    let list: Vec<String> = subjects.iter().map(|s| s.trim().to_string()).filter(|s| !s.is_empty()).collect();
    if list.is_empty() {
        return x;
    }
    let pos = match Regex::new(r"(?i)</(?:\w+:)?metadata\s*>") {
        Ok(re) => re.find(&x).map(|m| m.start()),
        Err(_) => None,
    };
    if let Some(p) = pos {
        let mut ins = String::new();
        for s in list.iter() {
            ins.push_str(&format!("<dc:subject>{}</dc:subject>\n", esc(s)));
        }
        x.insert_str(p, &ins);
    }
    x
}

/// EPUB baru dengan metadata dari JSON Detail (angka ringkas dan identifier diabaikan). Isi buku tidak disentuh.
pub fn write(bytes: &[u8], edits: &str) -> Result<Vec<u8>, String> {
    let n: Detail = serde_json::from_str(edits).map_err(|e| e.to_string())?;
    let (mut book, _) = Book::from_bytes(bytes)?;
    let opf_path = book.opf_path.clone();
    let opf = book.text(&opf_path).ok_or("file OPF tidak ada")?;
    let cur: serde_json::Value = serde_json::from_str(&metacore::read_core(&opf)?).map_err(|e| e.to_string())?;
    let cur_s = |k: &str| cur.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();

    let title = if n.title.trim().is_empty() { cur_s("title") } else { squash(&n.title) };
    let lang = if n.language.trim().is_empty() { cur_s("language") } else { n.language.trim().to_string() };
    let author = squash(&n.creator);

    let old = bookmeta::read(&opf);
    let neu = bookmeta::Extra {
        description: n.description.trim().to_string(),
        publisher: squash(&n.publisher),
        series: squash(&n.series),
        series_index: n.series_index.trim().to_string(),
        date: n.date.trim().to_string(),
    };
    let mut x = metacore::write_core(&opf, &title, &author, &lang)?;
    x = bookmeta::write(&x, &neu, &old);
    x = set_subjects(&x, &n.subjects);

    let opf_idx = book.index.get(&opf_path).copied();
    if let Some(i) = opf_idx {
        book.files[i].1 = x.into_bytes();
    }
    if let Some(np) = book.ncx_path.clone() {
        if let Some(ncx) = book.text(&np) {
            let ncx2 = metacore::ncx_sync(&ncx, &title, &author)?;
            let ncx_idx = book.index.get(&np).copied();
            if let Some(i) = ncx_idx {
                book.files[i].1 = ncx2.into_bytes();
            }
        }
    }
    book.export()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn subjects_replace_and_clear() {
        let x = "<metadata><dc:subject>A</dc:subject><dc:subject>B</dc:subject></metadata>";
        let y = set_subjects(x, &["Fiksi & Sastra".to_string(), " ".to_string()]);
        assert!(y.contains("<dc:subject>Fiksi &amp; Sastra</dc:subject>"));
        assert!(!y.contains(">A<"));
        let z = set_subjects(&y, &[]);
        assert!(!z.contains("dc:subject"));
    }
}
