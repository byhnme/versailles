//! Bookmark Perpustakaan online (ikon bintang). Format simpan: satu "nama\talamat" per baris.

use serde_json::{json, Value};

/// (nama, alamat, folder). Folder kosong disimpan sebagai baris beralamat kosong.
fn parse(data: &str) -> Vec<(String, String, String)> {
    data.split('\n')
        .filter_map(|line| {
            let mut p = line.split('\t');
            let (name, url) = (p.next()?, p.next()?);
            let folder = p.next().unwrap_or("");
            (url.starts_with("http") || (url.is_empty() && !folder.is_empty())).then(|| (name.to_string(), url.to_string(), folder.to_string()))
        })
        .collect()
}

fn clean(s: &str) -> String {
    s.replace(['\t', '\n', '\r'], " ").trim().to_string()
}

fn encode(list: &[(String, String, String)]) -> String {
    list.iter()
        .map(|(n, u, f)| if f.is_empty() { format!("{}\t{}", clean(n), u) } else { format!("{}\t{}\t{}", clean(n), u, clean(f)) })
        .collect::<Vec<_>>()
        .join("\n")
}

/// {"folders":[nama], "items":[[nama, alamat, folder]]}
pub fn tree(data: &str) -> String {
    let list = parse(data);
    let mut folders: Vec<&str> = Vec::new();
    for (_, _, f) in &list {
        if !f.is_empty() && !folders.contains(&f.as_str()) {
            folders.push(f);
        }
    }
    let items: Vec<Value> = list.iter().filter(|x| !x.1.is_empty()).map(|(n, u, f)| json!([n, u, f])).collect();
    json!({ "folders": folders, "items": items }).to_string()
}

/// Kunci tanggal: alamat bookmark, atau "folder:nama".
fn date_key(url: &str, folder: &str) -> String {
    if url.is_empty() { format!("folder:{}", folder) } else { key(url).to_string() }
}

fn date_map(map: &str) -> std::collections::HashMap<&str, &str> {
    map.lines().filter_map(|l| l.rsplit_once('\t')).collect()
}

/// Catatan tanggal ("kunci\twaktu" per baris) setelah data berubah dari [old] ke [new].
/// Hanya entri yang baru muncul diberi waktu [now]; bookmark lama yang belum bertanggal tetap kosong.
pub fn dates(old: &str, new: &str, map: &str, now: &str) -> String {
    let had: std::collections::HashSet<String> = parse(old).iter().map(|x| date_key(&x.1, &x.2)).collect();
    let known = date_map(map);
    parse(new)
        .iter()
        .filter_map(|x| {
            let k = date_key(&x.1, &x.2);
            match known.get(k.as_str()) {
                Some(t) => Some(format!("{}\t{}", k, t)),
                None if !had.contains(&k) => Some(format!("{}\t{}", k, now)),
                None => None,
            }
        })
        .collect::<Vec<_>>()
        .join("\n")
}

/// Seperti [tree], tiap item ditambah waktunya, plus {"folderDates":{nama: waktu}}.
pub fn tree_dated(data: &str, map: &str) -> String {
    let known = date_map(map);
    let mut v: Value = serde_json::from_str(&tree(data)).unwrap_or_else(|_| json!({"folders":[],"items":[]}));
    if let Some(items) = v["items"].as_array_mut() {
        for item in items {
            let t = known.get(key(item[1].as_str().unwrap_or(""))).copied().unwrap_or("");
            if let Some(a) = item.as_array_mut() {
                a.push(json!(t));
            }
        }
    }
    let folders: serde_json::Map<String, Value> = known.iter().filter_map(|(k, t)| k.strip_prefix("folder:").map(|n| (n.to_string(), json!(t)))).collect();
    v["folderDates"] = Value::Object(folders);
    v.to_string()
}

/// Simpan atau ubah satu bookmark; [old] = alamat sebelum diubah ("" untuk yang baru).
pub fn put(data: &str, old: &str, name: &str, url: &str, folder: &str) -> String {
    let url = clean_url(url.trim());
    if !url.starts_with("http") {
        return data.to_string();
    }
    let mut list = parse(data);
    let same = |u: &str| !u.is_empty() && (key(u) == key(url) || (!old.is_empty() && key(u) == key(old)));
    let at = list.iter().position(|x| same(&x.1)).unwrap_or(list.len());
    list.retain(|x| !same(&x.1));
    let name = if clean(name).is_empty() { url.to_string() } else { clean(name).chars().take(120).collect() };
    list.insert(at.min(list.len()), (name, url.to_string(), clean(folder)));
    encode(&list)
}

/// [old] kosong: buat folder [new]. [new] kosong: hapus folder (isinya pindah ke luar). Selain itu: ganti nama.
pub fn folder(data: &str, old: &str, new: &str) -> String {
    let new = clean(new);
    let mut list = parse(data);
    if old.is_empty() {
        if !new.is_empty() && !list.iter().any(|x| x.2 == new) {
            list.push((String::new(), String::new(), new));
        }
    } else {
        if new.is_empty() {
            list.retain(|x| !(x.1.is_empty() && x.2 == old));
        }
        for x in &mut list {
            if x.2 == old {
                x.2 = new.clone();
            }
        }
    }
    encode(&list)
}

/// Alamat yang disimpan: fragmen (#bagian) dibuang, kecuali rute halaman (#/... atau #!...) pada situs satu halaman.
fn clean_url(url: &str) -> &str {
    match url.find('#') {
        Some(i) if !(url[i + 1..].starts_with('/') || url[i + 1..].starts_with('!')) => &url[..i],
        _ => url,
    }
}

fn key(url: &str) -> &str {
    clean_url(url).trim_end_matches('/')
}

/// [[nama, alamat], ...] sebagai JSON.
pub fn list(data: &str) -> String {
    Value::Array(parse(data).into_iter().filter(|x| !x.1.is_empty()).map(|(n, u, _)| json!([n, u])).collect()).to_string()
}

pub fn has(data: &str, url: &str) -> bool {
    parse(data).iter().any(|(_, u, _)| !u.is_empty() && key(u) == key(url))
}

pub fn remove(data: &str, url: &str) -> String {
    let mut l = parse(data);
    l.retain(|(_, u, _)| u.is_empty() || key(u) != key(url));
    encode(&l)
}

/// Sudah ada: dihapus; belum ada: ditambahkan. Hasil: {"data","added","name"}.
pub fn toggle(data: &str, url: &str, title: &str) -> String {
    let mut l = parse(data);
    if let Some(name) = l.iter().find(|(_, u, _)| !u.is_empty() && key(u) == key(url)).map(|(n, _, _)| n.clone()) {
        return json!({ "data": remove(data, url), "added": false, "name": name }).to_string();
    }
    let full = clean_url(url);
    let title = title.trim();
    let host = full.split("://").nth(1).unwrap_or(full).split(['/', '?', '#']).next().unwrap_or(full);
    let name: String = if title.is_empty() { host } else { title }.replace(['\t', '\n'], " ").chars().take(60).collect();
    l.push((name.clone(), full.to_string(), String::new()));
    json!({ "data": encode(&l), "added": true, "name": name }).to_string()
}

/// Tambahkan bookmark dari berkas HTML (format "Netscape" milik Soul, Chrome, Firefox).
/// Yang sudah ada dilewati; hanya alamat http/https. Hasil: {"data","added","found"}.
pub fn import_html(data: &str, html: &str) -> String {
    let mut list = parse(data);
    let low = html.to_ascii_lowercase(); // panjang byte sama, jadi indeksnya berlaku untuk [html]
    let (mut at, mut added, mut found) = (0, 0, 0);
    let mut stack: Vec<String> = Vec::new();
    let mut pending = String::new();
    while let Some(p) = low[at..].find('<') {
        let start = at + p;
        let rest = &low[start..];
        if rest.starts_with("<h3") {
            let Some(open) = rest.find('>').map(|o| start + o + 1) else { break };
            let close = low[open..].find("</h3").map_or(open, |c| open + c);
            pending = clean(&unescape(&html[open..close]));
            at = close.max(open);
            continue;
        }
        if rest.starts_with("<dl") {
            stack.push(std::mem::take(&mut pending));
        } else if rest.starts_with("</dl") {
            stack.pop();
        }
        if !rest.starts_with("<a ") {
            at = start + 1;
            continue;
        }
        // akhir tag: '>' pertama di luar tanda kutip
        let mut quoted = false;
        let Some(end) = low[start..]
            .bytes()
            .position(|c| {
                if c == b'"' {
                    quoted = !quoted;
                }
                c == b'>' && !quoted
            })
            .map(|e| start + e)
        else {
            break;
        };
        at = end + 1;
        let Some(h) = low[start..end].find("href=\"").map(|h| start + h + 6) else { continue };
        let Some(len) = html[h..end].find('"') else { continue };
        let url = unescape(&html[h..h + len]);
        if !url.starts_with("http://") && !url.starts_with("https://") {
            continue;
        }
        found += 1;
        if list.iter().any(|(_, u, _)| !u.is_empty() && key(u) == key(&url)) {
            continue;
        }
        let close = low[at..].find("</a>").map_or(at, |c| at + c);
        let title = unescape(&html[at..close]).replace(['\t', '\n', '\r'], " ");
        let title = title.trim();
        let host = url.split("://").nth(1).unwrap_or(&url).split(['/', '?', '#']).next().unwrap_or(&url);
        let name: String = if title.is_empty() { host } else { title }.chars().take(60).collect();
        let folder = stack.iter().filter(|s| !s.is_empty()).cloned().collect::<Vec<_>>().join(" / ");
        list.push((name, clean_url(&url).to_string(), folder));
        added += 1;
    }
    json!({ "data": encode(&list), "added": added, "found": found }).to_string()
}

/// Semua bookmark sebagai HTML format "Netscape" (bisa diimpor Chrome, Firefox, Soul), folder ikut.
pub fn export_html(data: &str) -> String {
    let list = parse(data);
    let esc = |s: &str| s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;");
    let link = |n: &str, u: &str| format!("<DT><A HREF=\"{}\">{}</A>\n", esc(u), esc(n));
    let mut folders: Vec<&str> = Vec::new();
    for x in &list {
        if !x.2.is_empty() && !folders.contains(&x.2.as_str()) {
            folders.push(&x.2);
        }
    }
    let mut out = String::from(
        "<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n",
    );
    for f in folders {
        out.push_str(&format!("<DT><H3>{}</H3>\n<DL><p>\n", esc(f)));
        for x in list.iter().filter(|x| x.2 == f && !x.1.is_empty()) {
            out.push_str(&link(&x.0, &x.1));
        }
        out.push_str("</DL><p>\n");
    }
    for x in list.iter().filter(|x| x.2.is_empty() && !x.1.is_empty()) {
        out.push_str(&link(&x.0, &x.1));
    }
    out.push_str("</DL><p>\n");
    out
}

fn unescape(s: &str) -> String {
    s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_new_entries_get_dates() {
        let old = "A\thttps://a.org/";
        let new = "A\thttps://a.org/\nB\thttps://b.org/";
        assert_eq!(dates(old, new, "", "5"), "https://b.org\t5");
    }

    #[test]
    fn folders() {
        let d = folder("", "", "Baca");
        let d = put(&d, "", "A", "https://a.org/", "Baca");
        assert_eq!(list(&d), "[[\"A\",\"https://a.org/\"]]");
        assert_eq!(folder(&d, "Baca", ""), "A\thttps://a.org/");
        let v: Value = serde_json::from_str(&import_html("", "<DL><DT><H3>F</H3><DL><DT><A HREF=\"https://b.org\">B</A></DL></DL>")).unwrap();
        assert_eq!(v["data"], "B\thttps://b.org\tF");
    }

    #[test]
    fn export_then_import_keeps_folders() {
        let data = put(&put("", "", "A & B", "https://a.org/", "Baca"), "", "C", "https://c.org/", "");
        let html = export_html(&data);
        let v: Value = serde_json::from_str(&import_html("", &html)).unwrap();
        assert_eq!(v["added"], 2);
        assert_eq!(v["data"].as_str().unwrap(), data);
    }

    #[test]
    fn imports_netscape_html_once() {
        let html = "<DL><p><DT><A HREF=\"https://a.org/?x=1&amp;y=2\" ICON=\"data:x\">Satu &amp; dua</A>\n<DT><A HREF=\"javascript:void(0)\">no</A></DL>";
        let v: Value = serde_json::from_str(&import_html("", html)).unwrap();
        assert_eq!(v["data"], "Satu & dua\thttps://a.org/?x=1&y=2");
        let again: Value = serde_json::from_str(&import_html(v["data"].as_str().unwrap(), html)).unwrap();
        assert_eq!(again["added"], 0);
    }

    fn data_of(r: &str) -> String {
        let v: Value = serde_json::from_str(r).unwrap();
        v["data"].as_str().unwrap().to_string()
    }

    #[test]
    fn toggle_adds_then_removes() {
        let a = data_of(&toggle("", "https://a.org/x/#bab", "Judul"));
        assert_eq!(a, "Judul\thttps://a.org/x/");
        assert!(has(&a, "https://a.org/x"));
        assert_eq!(data_of(&toggle(&a, "https://a.org/x#lain", "")), "");
    }

    #[test]
    fn hash_routes_are_separate_pages() {
        let a = data_of(&toggle("", "https://a.org/#/story/1", ""));
        assert_eq!(a, "a.org\thttps://a.org/#/story/1");
        assert!(!has(&a, "https://a.org/#/story/2"));
        assert_eq!(remove(&a, "https://a.org/#/story/1"), "");
    }
}
