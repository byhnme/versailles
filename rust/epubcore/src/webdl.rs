//! Keputusan kecil di browser: pengecualian pemblokir, situs cerita, nama unduhan, dan pemeriksaan berkas EPUB.

use serde_json::json;

/// Apakah [host] (atau domain induknya) ada di daftar situs yang pemblokirnya dimatikan (satu per baris).
pub fn site_off(list: &str, host: &str) -> bool {
    !host.is_empty()
        && list
            .split('\n')
            .filter(|d| !d.is_empty())
            .any(|d| host == d || host.strip_suffix(d).is_some_and(|head| head.ends_with('.')))
}

/// Situs cerita yang punya pengunduh sendiri: halamannya langsung diubah jadi EPUB tanpa bertanya.
pub fn has_own_downloader(url: &str) -> bool {
    let rest = url.split_once("://").map(|p| p.1).unwrap_or("");
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = authority.rsplit('@').next().unwrap_or("").split(':').next().unwrap_or("").to_lowercase();
    ["wattpad.", "privatter.", "victie.", "bolt.host"].iter().any(|s| host.contains(s))
}

/// Nama berkas unduhan berakhiran .epub; kosong bila bukan EPUB. [forced] = nama dari tombol "Unduh EPUB".
pub fn epub_name(name: &str, mime: &str, forced: bool) -> String {
    let has_ext = name.to_ascii_lowercase().ends_with(".epub");
    if has_ext {
        name.to_string()
    } else if forced || mime.to_ascii_lowercase().contains("epub") {
        format!("{}.epub", name)
    } else {
        String::new()
    }
}

/// "judul.epub" menjadi "judul (n).epub".
pub fn numbered_name(name: &str, n: i64) -> String {
    match name.rfind('.') {
        Some(dot) if dot > 0 => format!("{} ({}){}", &name[..dot], n, &name[dot..]),
        _ => format!("{} ({})", name, n),
    }
}

/// Alamat yang dicoba untuk mengambil berkas EPUB (larik JSON): alamat asli, lalu variasi ?source=download.
pub fn probe_urls(url: &str) -> String {
    let alt = if url.contains("source=download") {
        url.split('?').next().unwrap_or(url).to_string()
    } else if url.contains('?') {
        url.to_string()
    } else {
        format!("{}?source=download", url)
    };
    let mut list = vec![url.to_string()];
    if alt != url {
        list.push(alt);
    }
    json!(list).to_string()
}

/// Balasan dianggap berkas EPUB bila sukses dan isinya diawali "PK" (ZIP).
pub fn is_zip_reply(code: i32, first: i32, second: i32) -> bool {
    (200..300).contains(&code) && first == i32::from(b'P') && second == i32::from(b'K')
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blocker_exceptions_and_story_sites() {
        assert!(site_off("a.com\nb.org", "a.com"));
        assert!(site_off("a.com", "m.a.com"));
        assert!(!site_off("a.com", "xa.com"));
        assert!(!site_off("", "a.com"));
        assert!(has_own_downloader("https://www.Wattpad.com/1"));
        assert!(has_own_downloader("https://x.bolt.host:443/#/story/1"));
        assert!(!has_own_downloader("https://a.com/wattpad.html"));
    }

    #[test]
    fn download_names_and_probe() {
        assert_eq!(epub_name("a.EPUB", "", false), "a.EPUB");
        assert_eq!(epub_name("a", "application/epub+zip", false), "a.epub");
        assert_eq!(epub_name("a.pdf", "application/pdf", false), "");
        assert_eq!(numbered_name("a.b.epub", 2), "a.b (2).epub");
        assert_eq!(numbered_name(".epub", 3), ".epub (3)");
        assert_eq!(probe_urls("https://a/x"), r#"["https://a/x","https://a/x?source=download"]"#);
        assert_eq!(probe_urls("https://a/x?k=1"), r#"["https://a/x?k=1"]"#);
        assert_eq!(probe_urls("https://a/x?source=download"), r#"["https://a/x?source=download","https://a/x"]"#);
        assert!(is_zip_reply(200, 80, 75));
        assert!(!is_zip_reply(404, 80, 75));
    }
}
