//! Catatan kaki, X-Ray, dan saran alamat browser.

use crate::htmldom::Dom;
use crate::htmltext;
use regex::RegexBuilder;

/// Teks catatan kaki ber-id [id]; bila id menempel pada angka/anchor kecil, yang diambil blok yang memuatnya.
/// Kosong bila tidak ada atau terlalu panjang untuk sebuah catatan.
pub fn footnote(html: &str, id: &str) -> String {
    const BLOCKS: [&str; 5] = ["aside", "p", "li", "div", "dd"];
    let dom = Dom::parse(html);
    let found = dom.elements().find(|&i| dom.attr(i, "id") == Some(id) || dom.attr(i, "name") == Some(id));
    let mut idx = match found {
        Some(i) => i,
        None => return String::new(),
    };
    while !BLOCKS.contains(&dom.nodes[idx].tag.as_str()) {
        idx = dom.nodes[idx].parent;
        if idx == 0 || idx == usize::MAX {
            return String::new();
        }
    }
    let text = dom.text(idx);
    let len = text.chars().count();
    if (2..=4000).contains(&len) {
        text
    } else {
        String::new()
    }
}

/// Kalimat yang menyebut [name]: semua bab di [paths] (bab sebelum posisi baca), lalu [current]
/// (bab yang sedang dibaca, sampai posisi baca). Hasil: JSON [[indeks_bab, kalimat], ...].
pub fn xray(paths_json: &str, current: &str, name: &str) -> Result<String, String> {
    let paths: Vec<String> = serde_json::from_str(paths_json).map_err(|e| e.to_string())?;
    let re = RegexBuilder::new(&regex::escape(name)).case_insensitive(true).build().map_err(|e| e.to_string())?;
    let mut out: Vec<(usize, String)> = Vec::new();
    for (i, p) in paths.iter().enumerate() {
        if let Ok(html) = std::fs::read_to_string(p) {
            scan(&re, i, &htmltext::plain_text(&html), &mut out);
        }
    }
    scan(&re, paths.len(), current, &mut out);
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

fn scan(re: &regex::Regex, chapter: usize, text: &str, out: &mut Vec<(usize, String)>) {
    let stop = |c: char| matches!(c, '.' | '!' | '?' | '\n');
    let mut until = 0;
    for m in re.find_iter(text) {
        let before = text[..m.start()].chars().next_back();
        let after = text[m.end()..].chars().next();
        // hanya kata utuh
        if m.start() < until || before.map_or(false, char::is_alphanumeric) || after.map_or(false, char::is_alphanumeric) {
            continue;
        }
        let mut start = m.start();
        for (i, c) in text[..m.start()].char_indices().rev().take(160) {
            if stop(c) {
                break;
            }
            start = i;
        }
        let mut end = m.end();
        for c in text[m.end()..].chars().take(160) {
            end += c.len_utf8();
            if stop(c) {
                break;
            }
        }
        until = end;
        out.push((chapter, text[start..end].trim().to_string()));
    }
}

/// Saring dan urutkan saran alamat. [candidates] = JSON [[alamat, judul], ...]; hasil: paling banyak 6.
/// Alamat yang nama situsnya diawali ketikan didahulukan, lalu yang paling pendek.
pub fn suggest(candidates: &str, query: &str) -> Result<String, String> {
    let all: Vec<(String, String)> = serde_json::from_str(candidates).map_err(|e| e.to_string())?;
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return Ok("[]".to_string());
    }
    let mut seen = std::collections::HashSet::new();
    let mut hits: Vec<(bool, usize, String, String)> = Vec::new();
    for (url, title) in all {
        let low = url.to_lowercase();
        if url.is_empty() || !(low.contains(&q) || title.to_lowercase().contains(&q)) || !seen.insert(url.clone()) {
            continue;
        }
        let rest = low.split_once("://").map_or(low.as_str(), |x| x.1);
        let rest = rest.strip_prefix("www.").unwrap_or(rest);
        let rest = rest.strip_prefix("m.").unwrap_or(rest);
        let prefix = rest.starts_with(&q);
        let rank = if prefix { url.len() } else { 0 };
        hits.push((!prefix, rank, url, title));
    }
    hits.sort_by_key(|h| (h.0, h.1)); // urutan stabil: sisanya tetap menurut riwayat terbaru
    let top: Vec<(String, String)> = hits.into_iter().take(6).map(|h| (h.2, h.3)).collect();
    serde_json::to_string(&top).map_err(|e| e.to_string())
}

/// Ukuran tiap kelompok folder. [groups] = JSON [[folder, ...], ...]; hasil: JSON [byte, ...].
/// Tautan simbolik tidak diikuti.
pub fn dir_sizes(groups: &str) -> Result<String, String> {
    let groups: Vec<Vec<String>> = serde_json::from_str(groups).map_err(|e| e.to_string())?;
    let sizes: Vec<u64> = groups.iter().map(|g| g.iter().map(|p| size_of(std::path::Path::new(p))).sum()).collect();
    serde_json::to_string(&sizes).map_err(|e| e.to_string())
}

fn size_of(p: &std::path::Path) -> u64 {
    match std::fs::symlink_metadata(p) {
        Ok(m) if m.is_file() => m.len(),
        Ok(m) if m.is_dir() => std::fs::read_dir(p).map_or(0, |d| d.flatten().map(|e| size_of(&e.path())).sum()),
        _ => 0,
    }
}

/// Urutan ikon: kunci yang tersimpan di [saved] mengisi posisi milik kunci-kunci itu di [defaults],
/// jadi ikon baru yang belum tercatat tetap di posisi bawaannya. Keduanya dipisah koma.
pub fn icon_order(saved: &str, defaults: &str) -> String {
    let mut out: Vec<&str> = defaults.split(',').collect();
    let mut known: Vec<&str> = Vec::new();
    for k in saved.split(',') {
        if out.contains(&k) && !known.contains(&k) {
            known.push(k);
        }
    }
    let mut next = known.iter();
    for slot in out.iter_mut() {
        if known.contains(slot) {
            if let Some(k) = next.next() {
                *slot = *k;
            }
        }
    }
    out.join(",")
}

/// Entri rak: [alamat, nama, ukuran]; ukuran -1 = tidak diketahui (tidak pernah dianggap sama).
type Book = (String, String, i64);

fn same_file(a: &Book, name: &str, size: i64) -> bool {
    size >= 0 && a.2 == size && a.1 == name
}

fn is_backup(name: &str) -> bool {
    name.starts_with("fileviewer-cadangan") && name.ends_with(".json")
}

/// Indeks entri yang ditampilkan di rak (urutan: terbaru dulu). File yang sama lewat alamat berbeda
/// (nama dan ukuran sama) hanya tampil sekali, dan berkas cadangan aplikasi disembunyikan.
pub fn shelf(entries: &str) -> Result<String, String> {
    let all: Vec<Book> = serde_json::from_str(entries).map_err(|e| e.to_string())?;
    let mut keep: Vec<usize> = Vec::new();
    for (i, b) in all.iter().enumerate() {
        if !is_backup(&b.1) && !keep.iter().any(|&k| same_file(&all[k], &b.1, b.2)) {
            keep.push(i);
        }
    }
    serde_json::to_string(&keep).map_err(|e| e.to_string())
}

/// Alamat lain dari file yang sama yang dibuka LEBIH BARU daripada [uri]; kosong bila tidak ada.
pub fn twin(entries: &str, uri: &str, name: &str, size: i64) -> Result<String, String> {
    let all: Vec<Book> = serde_json::from_str(entries).map_err(|e| e.to_string())?;
    for b in &all {
        if b.0 == uri {
            break;
        }
        if same_file(b, name, size) {
            return Ok(b.0.clone());
        }
    }
    Ok(String::new())
}

/// Penulis, seri, dan subjek dari isi file OPF: JSON {"a":[...],"s":[...],"j":[...]}.
pub fn facets(opf: &str) -> Result<String, String> {
    let get = |pattern: &str| -> Result<Vec<String>, String> {
        let re = RegexBuilder::new(pattern).case_insensitive(true).dot_matches_new_line(true).build().map_err(|e| e.to_string())?;
        let mut out: Vec<String> = Vec::new();
        for c in re.captures_iter(opf) {
            let v = c[1].replace("<![CDATA[", "").replace("]]>", "").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&");
            let v = v.split_whitespace().collect::<Vec<_>>().join(" ");
            if !v.is_empty() && !out.contains(&v) {
                out.push(v);
            }
        }
        Ok(out)
    };
    let authors = get(r"<(?:\w+:)?creator\b[^>]*>(.*?)</(?:\w+:)?creator>")?;
    let subjects = get(r"<(?:\w+:)?subject\b[^>]*>(.*?)</(?:\w+:)?subject>")?;
    let mut series = get(r#"<meta\b[^>]*name\s*=\s*["']calibre:series["'][^>]*content\s*=\s*["']([^"']*)["']"#)?;
    if series.is_empty() {
        series = get(r#"<meta\b[^>]*content\s*=\s*["']([^"']*)["'][^>]*name\s*=\s*["']calibre:series["']"#)?;
    }
    if series.is_empty() {
        series = get(r#"<meta\b[^>]*property\s*=\s*["']belongs-to-collection["'][^>]*>(.*?)</meta>"#)?;
    }
    Ok(serde_json::json!({ "a": authors, "s": series, "j": subjects }).to_string())
}

/// Kelompokkan buku. [books] = JSON [[label, ...], ...] (satu daftar label per buku);
/// hasil: JSON [[label, [indeks, ...]], ...] urut abjad, yang tanpa label (label "") paling akhir.
pub fn group(books: &str) -> Result<String, String> {
    let books: Vec<Vec<String>> = serde_json::from_str(books).map_err(|e| e.to_string())?;
    let mut map: std::collections::BTreeMap<(bool, String, String), Vec<usize>> = std::collections::BTreeMap::new();
    for (i, labels) in books.iter().enumerate() {
        let none = [String::new()];
        let labels: &[String] = if labels.is_empty() { &none } else { labels };
        for l in labels {
            let list = map.entry((l.is_empty(), l.to_lowercase(), l.clone())).or_default();
            if list.last() != Some(&i) {
                list.push(i);
            }
        }
    }
    let out: Vec<(String, Vec<usize>)> = map.into_iter().map(|(k, v)| (k.2, v)).collect();
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

/// Kelompok untuk kartu rak. Masukan dan keluaran sama dengan [group], tetapi urutan kartu mengikuti
/// urutan buku (kelompok dari buku teratas tampil dulu), atau abjad nama kelompok bila [by_name].
/// Kelompok tanpa label selalu paling akhir.
pub fn group_cards(books: &str, by_name: bool, asc: bool) -> Result<String, String> {
    let mut out: Vec<(String, Vec<usize>)> = serde_json::from_str(&group(books)?).map_err(|e| e.to_string())?;
    if by_name {
        // hasil [group] sudah urut A-Z dengan "" di akhir
        if !asc {
            let named = out.iter().take_while(|g| !g.0.is_empty()).count();
            out[..named].reverse();
        }
    } else {
        out.sort_by_key(|g| (g.0.is_empty(), g.1.first().copied()));
    }
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

/// Indeks buku untuk kartu "Lanjutkan membaca": [percents] terbaru dulu; yang pertama sudah mulai tapi belum selesai.
/// "-1" bila tidak ada.
pub fn continue_pick(percents: &str) -> Result<String, String> {
    let p: Vec<i64> = serde_json::from_str(percents).map_err(|e| e.to_string())?;
    Ok(p.iter().position(|&x| x > 0 && x < 99).map_or(-1, |i| i as i64).to_string())
}

/// Indeks file yang ukurannya sama dengan file lain (calon kembar, perlu dibandingkan isinya).
pub fn same_sizes(sizes: &str) -> Result<String, String> {
    let s: Vec<i64> = serde_json::from_str(sizes).map_err(|e| e.to_string())?;
    let mut count = std::collections::HashMap::new();
    for &x in &s {
        *count.entry(x).or_insert(0usize) += 1;
    }
    let out: Vec<usize> = (0..s.len()).filter(|&i| s[i] > 0 && count[&s[i]] > 1).collect();
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

#[cfg(test)]
mod group_card_tests {
    use super::group_cards;

    const BOOKS: &str = r#"[["Tolstoy"],[],["Hume","Renan"]]"#;

    #[test]
    fn follows_book_order_unlabelled_last() {
        assert_eq!(group_cards(BOOKS, false, true).unwrap(), r#"[["Tolstoy",[0]],["Hume",[2]],["Renan",[2]],["",[1]]]"#);
    }

    #[test]
    fn by_name_descending_keeps_unlabelled_last() {
        assert_eq!(group_cards(BOOKS, true, false).unwrap(), r#"[["Tolstoy",[0]],["Renan",[2]],["Hume",[2]],["",[1]]]"#);
    }
}
