//! Pembuat EPUB baru dari kumpulan berkas (dipakai gabung dan pisah).

use std::io::{Cursor, Write};
use std::time::{SystemTime, UNIX_EPOCH};

use zip::write::SimpleFileOptions;
use zip::CompressionMethod;

use crate::util::*;

pub struct TocNode {
    pub title: String,
    pub href: String,
    pub children: Vec<TocNode>,
}

pub struct Gen {
    pub title: String,
    pub author: String,
    pub lang: String,
    /// berkas akhir (jalur relatif terhadap akar zip), selain nav/ncx/opf
    pub files: Vec<(String, Vec<u8>)>,
    pub spine: Vec<String>,
    pub toc: Vec<TocNode>,
    pub cover: Option<String>,
}

fn civil(days: i64) -> (i64, u32, u32) {
    let z = days + 719468;
    let era = (if z >= 0 { z } else { z - 146096 }) / 146097;
    let doe = (z - era * 146097) as i64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = (if mp < 10 { mp + 3 } else { mp - 9 }) as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

pub(crate) fn iso_now() -> String {
    let secs = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0) as i64;
    let (y, m, d) = civil(secs / 86400);
    let r = secs % 86400;
    format!("{:04}-{:02}-{:02}T{:02}:{:02}:{:02}Z", y, m, d, r / 3600, (r % 3600) / 60, r % 60)
}

fn nav_list(nodes: &[TocNode]) -> String {
    if nodes.is_empty() {
        return String::new();
    }
    let mut s = String::from("<ol>");
    for n in nodes {
        s.push_str(&format!("<li><a href=\"{}\">{}</a>", esc_attr(&n.href), esc_text(&n.title)));
        s.push_str(&nav_list(&n.children));
        s.push_str("</li>");
    }
    s.push_str("</ol>");
    s
}

fn ncx_points(nodes: &[TocNode], order: &mut usize) -> String {
    let mut s = String::new();
    for n in nodes {
        *order += 1;
        s.push_str(&format!(
            "<navPoint id=\"np{}\" playOrder=\"{}\"><navLabel><text>{}</text></navLabel><content src=\"{}\"/>",
            *order,
            *order,
            esc_text(&n.title),
            esc_attr(&n.href)
        ));
        s.push_str(&ncx_points(&n.children, order));
        s.push_str("</navPoint>");
    }
    s
}

pub fn build(g: &Gen) -> Result<Vec<u8>, String> {
    if g.spine.is_empty() {
        return Err("tidak ada bab".into());
    }
    let uid = format!("urn:epub:{:x}", {
        let mut h: u64 = 1469598103934665603;
        for b in g.title.bytes().chain(iso_now().bytes()) {
            h ^= b as u64;
            h = h.wrapping_mul(1099511628211);
        }
        h
    });
    // manifest
    let mut manifest = String::new();
    let mut cover_id = String::new();
    for (i, (p, _)) in g.files.iter().enumerate() {
        let id = format!("f{}", i);
        let mut props = String::new();
        if g.cover.as_deref() == Some(p.as_str()) {
            props = " properties=\"cover-image\"".to_string();
            cover_id = id.clone();
        }
        manifest.push_str(&format!(
            "<item id=\"{}\" href=\"{}\" media-type=\"{}\"{}/>",
            id,
            esc_attr(p),
            media_type(p),
            props
        ));
    }
    manifest.push_str("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>");
    manifest.push_str("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>");
    let mut spine = String::new();
    for p in &g.spine {
        let i = g.files.iter().position(|f| &f.0 == p).ok_or_else(|| format!("bab tidak ada di berkas: {}", p))?;
        spine.push_str(&format!("<itemref idref=\"f{}\"/>", i));
    }
    let lang = if g.lang.is_empty() { "id" } else { g.lang.as_str() };
    let mut meta = format!(
        "<dc:identifier id=\"bid\">{}</dc:identifier><dc:title>{}</dc:title><dc:language>{}</dc:language>",
        uid,
        esc_text(&g.title),
        esc_text(lang)
    );
    if !g.author.is_empty() {
        meta.push_str(&format!("<dc:creator>{}</dc:creator>", esc_text(&g.author)));
    }
    meta.push_str(&format!("<meta property=\"dcterms:modified\">{}</meta>", iso_now()));
    if !cover_id.is_empty() {
        meta.push_str(&format!("<meta name=\"cover\" content=\"{}\"/>", cover_id));
    }
    let opf = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bid\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">{}</metadata><manifest>{}</manifest><spine toc=\"ncx\">{}</spine></package>",
        meta, manifest, spine
    );
    let nav = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>{}</title></head><body><nav epub:type=\"toc\"><h1>Daftar Isi</h1>{}</nav></body></html>",
        esc_text(&g.title),
        nav_list(&g.toc)
    );
    let mut order = 0usize;
    let ncx = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head><meta name=\"dtb:uid\" content=\"{}\"/></head><docTitle><text>{}</text></docTitle><navMap>{}</navMap></ncx>",
        uid,
        esc_text(&g.title),
        ncx_points(&g.toc, &mut order)
    );
    let container = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>";

    let mut out = Cursor::new(Vec::new());
    {
        let mut z = zip::ZipWriter::new(&mut out);
        let stored = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
        let deflated = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        let mut put = |name: &str, data: &[u8], o: SimpleFileOptions| -> Result<(), String> {
            z.start_file(name, o).map_err(|e| e.to_string())?;
            z.write_all(data).map_err(|e| e.to_string())
        };
        put("mimetype", b"application/epub+zip", stored)?;
        put("META-INF/container.xml", container.as_bytes(), deflated)?;
        put("content.opf", opf.as_bytes(), deflated)?;
        put("nav.xhtml", nav.as_bytes(), deflated)?;
        put("toc.ncx", ncx.as_bytes(), deflated)?;
        for (p, d) in &g.files {
            put(p, d, deflated)?;
        }
        z.finish().map_err(|e| e.to_string())?;
    }
    Ok(out.into_inner())
}
