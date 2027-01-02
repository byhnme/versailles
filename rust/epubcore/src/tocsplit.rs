//! Memecah berkas bab yang memuat banyak entri daftar isi menjadi satu berkas per entri.
//!
//! Contoh: EPUB Project Gutenberg menaruh bab I sampai XV dalam satu berkas XHTML. Pembaca memakai satu berkas sebagai satu bab,
//! jadi semua bab itu menyatu di satu halaman. Di sini tiap entri daftar isi yang menunjuk ke dalam berkas yang sama
//! (`berkas.xhtml#id`) dipotong di elemen tingkat-atas yang memuat `id` itu. Potongan baru didaftarkan di manifest dan spine,
//! dan semua tautan (daftar isi nav/ncx, tautan antar-bab, tautan lokal `#id`) diarahkan ke berkas yang kini memuat id tujuannya.

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::OnceLock;

use regex::Regex;

use crate::util::percent_decode;

fn rx(cell: &'static OnceLock<Regex>, pat: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pat).unwrap())
}

fn re_item() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<item\b[^>]*>")
}

fn re_itemref() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<itemref\b[^>]*>")
}

fn re_tag() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<(/?)([A-Za-z][A-Za-z0-9:_-]*)([^>]*)>")
}

fn re_comment() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<!--.*?-->")
}

fn re_any_tag() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<[^>]*>")
}

fn re_ref() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?i)\b(?:href|src)\s*=\s*"([^"]*)""#)
}

fn re_id() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?i)\bid\s*=\s*["']([^"']+)["']"#)
}

fn re_id_or_name() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?i)\b(?:id|name)\s*=\s*["']([^"']+)["']"#)
}

fn re_nav_href() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?is)<a\b[^>]*?\bhref\s*=\s*"([^"]+)""#)
}

fn re_ncx_src() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?is)<content\b[^>]*?\bsrc\s*=\s*"([^"]+)""#)
}

/// Nilai atribut `name` dari satu tag.
fn attr(tag: &str, name: &str) -> Option<String> {
    let re = Regex::new(&format!(r#"(?is)\b{}\s*=\s*["']([^"']*)["']"#, regex::escape(name))).ok()?;
    re.captures(tag).map(|c| c[1].to_string())
}

fn norm(p: &str) -> String {
    let mut out: Vec<&str> = Vec::new();
    for seg in p.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                out.pop();
            }
            s => out.push(s),
        }
    }
    out.join("/")
}

fn dir_of(p: &str) -> String {
    match p.rfind('/') {
        Some(i) => p[..i].to_string(),
        None => String::new(),
    }
}

fn base_of(p: &str) -> String {
    match p.rfind('/') {
        Some(i) => p[i + 1..].to_string(),
        None => p.to_string(),
    }
}

fn join(dir: &str, rel: &str) -> String {
    if dir.is_empty() {
        norm(rel)
    } else {
        norm(&format!("{}/{}", dir, rel))
    }
}

/// Jalur relatif dari folder `from_dir` ke berkas `to`.
fn rel_from(from_dir: &str, to: &str) -> String {
    let f: Vec<&str> = from_dir.split('/').filter(|x| !x.is_empty()).collect();
    let t: Vec<&str> = to.split('/').filter(|x| !x.is_empty()).collect();
    let mut i = 0;
    while i < f.len() && i + 1 < t.len() && f[i] == t[i] {
        i += 1;
    }
    let mut parts: Vec<String> = Vec::new();
    for _ in i..f.len() {
        parts.push("..".to_string());
    }
    for s in &t[i..] {
        parts.push((*s).to_string());
    }
    parts.join("/")
}

/// Buang daftar nomor halaman cetak (pageList di NCX, page-list di nav) dan landmarks: itu bukan entri daftar isi.
/// Tanpa ini buku Project Gutenberg terpotong di setiap halaman cetak.
fn toc_only(txt: &str) -> String {
    regex::Regex::new(r#"(?is)<pageList\b.*?</pageList\s*>|<nav\b[^>]*["'\s](?:page-list|landmarks)["'\s][^>]*>.*?</nav\s*>"#)
        .expect("pola regex tetap")
        .replace_all(txt, "")
        .into_owned()
}

fn plain_len(s: &str) -> usize {
    re_any_tag().replace_all(s, "").chars().filter(|c| !c.is_whitespace()).count()
}

struct Plan {
    head_end: usize,
    tail_start: usize,
    points: Vec<usize>,
}

/// Cari titik potong: awal elemen tingkat-atas di <body> yang memuat tiap id yang diminta.
fn plan_split(html: &str, wanted: &[String]) -> Option<Plan> {
    let comments: Vec<(usize, usize)> = re_comment().find_iter(html).map(|m| (m.start(), m.end())).collect();
    let want: HashSet<&str> = wanted.iter().map(|s| s.as_str()).collect();
    let mut head_end: Option<usize> = None;
    let mut tail_start: Option<usize> = None;
    let mut depth: usize = 0;
    let mut top_start: usize = 0;
    let mut found: HashMap<String, usize> = HashMap::new();
    for m in re_tag().captures_iter(html) {
        let whole = m.get(0).unwrap();
        if comments.iter().any(|&(a, b)| whole.start() >= a && whole.start() < b) {
            continue;
        }
        let closing = &m[1] == "/";
        let name = m[2].to_ascii_lowercase();
        let rest = m[3].to_string();
        if head_end.is_none() {
            if name == "body" && !closing {
                head_end = Some(whole.end());
            }
            continue;
        }
        if closing {
            if name == "body" {
                tail_start = Some(whole.start());
                break;
            }
            depth = depth.saturating_sub(1);
            continue;
        }
        let selfc = rest.trim_end().ends_with('/');
        let void = selfc
            || matches!(
                name.as_str(),
                "br" | "hr" | "img" | "meta" | "link" | "input" | "col" | "area" | "base" | "source" | "track" | "wbr" | "param"
            );
        if depth == 0 {
            top_start = whole.start();
        }
        if let Some(idm) = re_id().captures(&rest) {
            let id = idm[1].to_string();
            if want.contains(id.as_str()) && !found.contains_key(&id) {
                found.insert(id, top_start);
            }
        }
        if !void {
            depth += 1;
        }
    }
    let head_end = head_end?;
    let tail_start = tail_start.unwrap_or(html.len());
    let mut pts: Vec<usize> = found.values().cloned().collect();
    pts.sort();
    pts.dedup();
    pts.retain(|&p| p >= head_end && p < tail_start);
    if pts.is_empty() {
        return None;
    }
    // bagian depan yang nyaris kosong tidak perlu jadi berkas sendiri: bab pertama tetap di berkas asal
    if plain_len(&html[head_end..pts[0]]) < 20 {
        pts.remove(0);
    }
    if pts.is_empty() {
        return None;
    }
    Some(Plan { head_end, tail_start, points: pts })
}

struct Item {
    id: String,
    href: String,
    mt: String,
    props: String,
}

struct Group {
    files: HashSet<String>,
    id_file: HashMap<String, String>,
}

fn add_ref(frags: &mut HashMap<String, Vec<String>>, toc_dir: &str, href: &str) {
    let h = percent_decode(href.trim());
    let (p, f) = match h.split_once('#') {
        Some((a, b)) => (a.to_string(), b.to_string()),
        None => (h.clone(), String::new()),
    };
    if p.is_empty() || f.is_empty() || p.contains("://") {
        return;
    }
    let key = join(toc_dir, &p);
    let v = frags.entry(key).or_default();
    if !v.contains(&f) {
        v.push(f);
    }
}

/// Gabungkan sisipan per berkas asal (urutan kemunculan dipertahankan), supaya potongan baru tidak terbalik urutannya.
fn group_adds(v: &[(String, String)]) -> Vec<(String, String)> {
    let mut out: Vec<(String, String)> = Vec::new();
    for (oid, add) in v {
        let idx = out.iter().position(|(o, _)| o == oid);
        match idx {
            Some(i) => out[i].1.push_str(add),
            None => out.push((oid.clone(), add.clone())),
        }
    }
    out
}

/// Pecah berkas bab yang memuat banyak entri daftar isi. Hasil: jumlah berkas baru ("0" bila tidak ada yang dipecah).
pub fn split_by_toc(opf_path: &str) -> Result<String, String> {
    let opf_p = Path::new(opf_path);
    let root = opf_p.parent().ok_or("OPF tanpa folder")?.to_path_buf();
    let mut opf = std::fs::read_to_string(opf_p).map_err(|e| e.to_string())?;

    let mut items: Vec<Item> = Vec::new();
    for m in re_item().find_iter(&opf) {
        let t = m.as_str();
        items.push(Item {
            id: attr(t, "id").unwrap_or_default(),
            href: norm(&percent_decode(&attr(t, "href").unwrap_or_default())),
            mt: attr(t, "media-type").unwrap_or_default(),
            props: attr(t, "properties").unwrap_or_default(),
        });
    }
    let spine: Vec<String> = re_itemref().find_iter(&opf).filter_map(|m| attr(m.as_str(), "idref")).collect();
    let mut spine_files: Vec<(String, String)> = Vec::new();
    for sid in &spine {
        if let Some(it) = items.iter().find(|i| &i.id == sid) {
            if it.mt.contains("html") {
                spine_files.push((it.id.clone(), it.href.clone()));
            }
        }
    }

    // entri daftar isi (nav dan ncx) yang menunjuk ke bagian di dalam berkas: berkas -> daftar id
    let mut frags: HashMap<String, Vec<String>> = HashMap::new();
    for it in &items {
        let is_nav = it.props.split_whitespace().any(|x| x == "nav");
        let is_ncx = it.mt.contains("ncx");
        if !is_nav && !is_ncx {
            continue;
        }
        let txt = match std::fs::read_to_string(root.join(&it.href)) {
            Ok(t) => toc_only(&t),
            Err(_) => continue,
        };
        let tdir = dir_of(&it.href);
        if is_nav {
            for c in re_nav_href().captures_iter(&txt) {
                add_ref(&mut frags, &tdir, &c[1]);
            }
        } else {
            for c in re_ncx_src().captures_iter(&txt) {
                add_ref(&mut frags, &tdir, &c[1]);
            }
        }
    }

    let mut used_ids: HashSet<String> = items.iter().map(|i| i.id.clone()).collect();
    let mut groups: Vec<Group> = Vec::new();
    let mut ins_manifest: Vec<(String, String)> = Vec::new();
    let mut ins_spine: Vec<(String, String)> = Vec::new();
    let mut new_rels: Vec<String> = Vec::new();
    let mut created = 0usize;

    for (sid, spath) in &spine_files {
        let wanted: Vec<String> = match frags.get(spath) {
            Some(v) if v.len() >= 2 => v.clone(),
            _ => continue,
        };
        let html = match std::fs::read_to_string(root.join(spath)) {
            Ok(h) => h,
            Err(_) => continue,
        };
        let plan = match plan_split(&html, &wanted) {
            Some(p) => p,
            None => continue,
        };
        let head = html[..plan.head_end].to_string();
        let tail = html[plan.tail_start..].to_string();
        let full = base_of(spath);
        let (stem, ext) = match full.rfind('.') {
            Some(i) => (full[..i].to_string(), full[i..].to_string()),
            None => (full.clone(), String::new()),
        };
        let safe: String = stem
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' || c == '.' { c } else { '_' })
            .collect();
        let dir = dir_of(spath);

        let mut g = Group { files: HashSet::new(), id_file: HashMap::new() };
        g.files.insert(spath.clone());
        // bagian yang tetap di berkas asal: dari <body> sampai titik potong pertama
        let first_part = &html[plan.head_end..plan.points[0]];
        for c in re_id_or_name().captures_iter(first_part) {
            g.id_file.insert(c[1].to_string(), full.clone());
        }

        let mut n = 1usize;
        let mut pending: Vec<(String, String, String)> = Vec::new(); // (id baru, jalur relatif, isi)
        for (k, &start) in plan.points.iter().enumerate() {
            let end = if k + 1 < plan.points.len() { plan.points[k + 1] } else { plan.tail_start };
            let (name, rel) = loop {
                let nm = format!("{}-s{}{}", safe, n, ext);
                let rl = join(&dir, &nm);
                n += 1;
                if !root.join(&rl).exists() {
                    break (nm, rl);
                }
            };
            let part = &html[start..end];
            for c in re_id_or_name().captures_iter(part) {
                g.id_file.insert(c[1].to_string(), name.clone());
            }
            let mut nid = format!("{}-s{}", sid, k + 1);
            while used_ids.contains(&nid) {
                nid.push('x');
            }
            used_ids.insert(nid.clone());
            g.files.insert(rel.clone());
            pending.push((nid, rel, format!("{}{}{}", head, part, tail)));
        }

        // tulis berkas baru dulu, berkas asal terakhir
        for (nid, rel, content) in &pending {
            std::fs::write(root.join(rel), content).map_err(|e| e.to_string())?;
            let href = rel.replace(' ', "%20");
            ins_manifest.push((sid.clone(), format!("\n    <item id=\"{}\" href=\"{}\" media-type=\"application/xhtml+xml\"/>", nid, href)));
            ins_spine.push((sid.clone(), format!("\n    <itemref idref=\"{}\"/>", nid)));
            new_rels.push(rel.clone());
            created += 1;
        }
        let orig_new = format!("{}{}{}", head, first_part, tail);
        std::fs::write(root.join(spath), orig_new).map_err(|e| e.to_string())?;
        groups.push(g);
    }

    if created == 0 {
        return Ok("0".to_string());
    }

    // manifest dan spine di OPF: potongan baru langsung sesudah berkas asalnya, urut
    let manifest_adds = group_adds(&ins_manifest);
    let spine_adds = group_adds(&ins_spine);
    for (oid, add) in &manifest_adds {
        let mut pos: Option<usize> = None;
        for m in re_item().find_iter(&opf) {
            if attr(m.as_str(), "id").as_deref() == Some(oid.as_str()) {
                pos = Some(m.end());
                break;
            }
        }
        if let Some(mut p) = pos {
            if opf[p..].starts_with("</item>") {
                p += 7;
            }
            opf.insert_str(p, add);
        }
    }
    for (oid, add) in &spine_adds {
        let mut pos: Option<usize> = None;
        for m in re_itemref().find_iter(&opf) {
            if attr(m.as_str(), "idref").as_deref() == Some(oid.as_str()) {
                pos = Some(m.end());
                break;
            }
        }
        if let Some(mut p) = pos {
            if opf[p..].starts_with("</itemref>") {
                p += 10;
            }
            opf.insert_str(p, add);
        }
    }
    std::fs::write(opf_p, &opf).map_err(|e| e.to_string())?;

    // semua tautan ke id yang pindah berkas diarahkan ke berkas barunya (nav, ncx, antar-bab, dan #id lokal)
    let mut files: Vec<String> = items.iter().filter(|i| i.mt.contains("html") || i.mt.contains("ncx")).map(|i| i.href.clone()).collect();
    for r in &new_rels {
        files.push(r.clone());
    }
    for rel in &files {
        let path = root.join(rel);
        let txt = match std::fs::read_to_string(&path) {
            Ok(t) => t,
            Err(_) => continue,
        };
        let fdir = dir_of(rel);
        let out = re_ref()
            .replace_all(&txt, |c: &regex::Captures| {
                let whole = c[0].to_string();
                let v = c[1].to_string();
                let hash = match v.rfind('#') {
                    Some(i) => i,
                    None => return whole,
                };
                let pp = v[..hash].to_string();
                let ff = v[hash + 1..].to_string();
                if ff.is_empty() || v.contains("://") || v.starts_with("mailto:") {
                    return whole;
                }
                let fid = percent_decode(&ff);
                let target_rel = if pp.is_empty() { rel.clone() } else { join(&fdir, &percent_decode(&pp)) };
                for g in &groups {
                    if g.files.contains(&target_rel) {
                        if let Some(newbase) = g.id_file.get(&fid) {
                            let new_full = join(&dir_of(&target_rel), newbase);
                            if new_full != target_rel {
                                let newv = format!("{}#{}", rel_from(&fdir, &new_full).replace(' ', "%20"), ff);
                                return whole.replacen(&v, &newv, 1);
                            }
                        }
                        break;
                    }
                }
                whole
            })
            .into_owned();
        if out != txt {
            std::fs::write(&path, out).map_err(|e| e.to_string())?;
        }
    }
    Ok(created.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_file_with_many_toc_anchors_and_fixes_links() {
        let dir = std::env::temp_dir().join(format!("tocsplit_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let oebps = dir.join("OEBPS");
        std::fs::create_dir_all(&oebps).unwrap();
        let big = "<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>T</title></head><body><p>Pembuka cukup panjang untuk jadi bab pertama.</p><h2 id=\"a\">I</h2><p>Satu</p><h2 id=\"b\">II</h2><p>Dua <a href=\"#a\">ke satu</a></p><h2 id=\"c\">III</h2><p>Tiga</p></body></html>";
        std::fs::write(oebps.join("c.xhtml"), big).unwrap();
        let opf = "<package><manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"c\" href=\"c.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c\"/></spine></package>";
        std::fs::write(oebps.join("content.opf"), opf).unwrap();
        let nav = "<html><body><nav epub:type=\"toc\"><ol><li><a href=\"c.xhtml#a\">I</a></li><li><a href=\"c.xhtml#b\">II</a></li><li><a href=\"c.xhtml#c\">III</a></li></ol></nav></body></html>";
        std::fs::write(oebps.join("nav.xhtml"), nav).unwrap();

        let n = split_by_toc(oebps.join("content.opf").to_str().unwrap()).unwrap();
        assert_eq!(n, "3");
        let o = std::fs::read_to_string(oebps.join("content.opf")).unwrap();
        assert!(o.contains("idref=\"c-s1\""));
        assert!(o.contains("idref=\"c-s3\""));
        assert!(o.contains("href=\"c-s2.xhtml\""));
        let nv = std::fs::read_to_string(oebps.join("nav.xhtml")).unwrap();
        assert!(nv.contains("href=\"c-s2.xhtml#b\""));
        let p2 = std::fs::read_to_string(oebps.join("c-s2.xhtml")).unwrap();
        assert!(p2.contains("href=\"c-s1.xhtml#a\""));
        assert!(p2.contains("<h2 id=\"b\">II</h2>"));
        assert!(!p2.contains("Satu"));
        let first = std::fs::read_to_string(oebps.join("c.xhtml")).unwrap();
        assert!(first.contains("Pembuka"));
        assert!(!first.contains("<h2"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn single_anchor_files_are_left_alone() {
        let dir = std::env::temp_dir().join(format!("tocsplit_one_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("c.xhtml"), "<html><body><h2 id=\"a\">I</h2><p>x</p></body></html>").unwrap();
        std::fs::write(
            dir.join("content.opf"),
            "<package><manifest><item id=\"n\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/><item id=\"c\" href=\"c.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c\"/></spine></package>",
        )
        .unwrap();
        std::fs::write(dir.join("toc.ncx"), "<ncx><navMap><navPoint><content src=\"c.xhtml#a\"/></navPoint></navMap></ncx>").unwrap();
        assert_eq!(split_by_toc(dir.join("content.opf").to_str().unwrap()).unwrap(), "0");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn path_helpers() {
        assert_eq!(norm("a/./b/../c.xhtml"), "a/c.xhtml");
        assert_eq!(rel_from("OEBPS/text", "OEBPS/text/c-s1.xhtml"), "c-s1.xhtml");
        assert_eq!(rel_from("a/b", "a/c/d.xhtml"), "../c/d.xhtml");
        assert_eq!(rel_from("", "c.xhtml"), "c.xhtml");
    }
}

#[cfg(test)]
mod toc_only_tests {
    #[test]
    fn nomor_halaman_bukan_daftar_isi() {
        let x = r#"<navMap>a</navMap><pageList id="p"><pageTarget/></pageList><nav epub:type="page-list"><a/></nav>"#;
        assert_eq!(super::toc_only(x), "<navMap>a</navMap>");
    }
}
