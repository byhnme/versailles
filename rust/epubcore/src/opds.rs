//! Pembaca feed katalog OPDS (Atom): halaman navigasi (kategori) dan halaman perolehan (daftar buku dengan tautan unduh).
//! Hasilnya JSON sederhana untuk layar Perpustakaan Online:
//! {"title":"..","next":"url","search":"url atau osd:url","entries":[{"title","author","summary","thumb","cover","nav","acq":[{"href","type"}]}]}

use std::sync::OnceLock;

use regex::Regex;
use serde_json::{json, Value};

use crate::wattpad::unescape_html;
use crate::webpage::abs_url;

fn rx(cell: &'static OnceLock<Regex>, pat: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pat).unwrap())
}

fn re_entry() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<entry\b.*?</entry>")
}

fn re_link() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<link\b[^>]*>")
}

fn re_thumb() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<media:thumbnail\b[^>]*>")
}

fn re_title() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<title\b[^>]*>(.*?)</title>")
}

fn re_author() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<author\b[^>]*>.*?<name\b[^>]*>(.*?)</name>")
}

fn re_summary() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<(?:summary|content)\b[^>]*>(.*?)</(?:summary|content)>")
}

fn re_tags() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<[^>]*>")
}

fn re_cdata() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<!\[CDATA\[(.*?)\]\]>")
}

fn re_osd_url() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<Url\b[^>]*>")
}

fn attr(tag: &str, name: &str) -> String {
    let pat = format!(r#"(?is)\b{}\s*=\s*["']([^"']*)["']"#, regex::escape(name));
    match Regex::new(&pat) {
        Ok(re) => re.captures(tag).map(|c| unescape_html(&c[1])).unwrap_or_default(),
        Err(_) => String::new(),
    }
}

/// Teks bersih dari isi elemen: CDATA dibuka, entitas diurai, bila hasilnya berisi HTML tag dibuang, spasi dirapikan.
fn clean_text(s: &str) -> String {
    let t = re_cdata().replace_all(s, "$1").into_owned();
    let t = unescape_html(&t);
    let t = re_tags().replace_all(&t, " ").into_owned();
    t.split_whitespace().collect::<Vec<&str>>().join(" ")
}

fn first_group(re: &Regex, s: &str) -> String {
    re.captures(s).map(|c| clean_text(&c[1])).unwrap_or_default()
}

fn is_nav_type(t: &str) -> bool {
    let l = t.to_ascii_lowercase();
    l.contains("atom+xml") || l.contains("opds-catalog")
}

/// Satu feed OPDS menjadi JSON. [base] = alamat feed (untuk mengubah tautan relatif jadi mutlak).
pub fn parse_feed(xml: &str, base: &str) -> String {
    // judul feed = <title> pertama sebelum <entry> pertama
    let head_end = xml.to_ascii_lowercase().find("<entry").unwrap_or(xml.len());
    let head = &xml[..head_end];
    let title = first_group(re_title(), head);

    let mut next = String::new();
    let mut search = String::new();
    for m in re_link().find_iter(head) {
        let t = m.as_str();
        let rel = attr(t, "rel").to_ascii_lowercase();
        let href = attr(t, "href");
        if href.is_empty() {
            continue;
        }
        let ty = attr(t, "type").to_ascii_lowercase();
        if rel == "next" && next.is_empty() {
            next = abs_url(base, &href);
        } else if rel == "search" && search.is_empty() {
            if href.contains("{searchTerms}") || href.contains("{searchterms}") {
                search = abs_url(base, &href.replace('{', "\u{1}").replace('}', "\u{2}")).replace('\u{1}', "{").replace('\u{2}', "}");
            } else if ty.contains("opensearchdescription") {
                search = format!("osd:{}", abs_url(base, &href));
            }
        }
    }

    let mut entries: Vec<Value> = Vec::new();
    for e in re_entry().find_iter(xml) {
        let es = e.as_str();
        let etitle = first_group(re_title(), es);
        let author = first_group(re_author(), es);
        let summary = first_group(re_summary(), es);
        let mut thumb = String::new();
        let mut cover = String::new();
        let mut nav = String::new();
        let mut acq: Vec<Value> = Vec::new();
        for m in re_link().find_iter(es) {
            let t = m.as_str();
            let rel = attr(t, "rel").to_ascii_lowercase();
            let href = attr(t, "href");
            if href.is_empty() {
                continue;
            }
            let ty = attr(t, "type");
            let abs = abs_url(base, &href);
            if abs.is_empty() {
                continue;
            }
            if rel.contains("opds-spec.org/acquisition") || rel == "enclosure" {
                acq.push(json!({"href": abs, "type": ty}));
            } else if rel.contains("thumbnail") {
                if thumb.is_empty() {
                    thumb = abs;
                }
            } else if rel.contains("opds-spec.org/image") {
                if cover.is_empty() {
                    cover = abs;
                }
            } else if nav.is_empty()
                && is_nav_type(&ty)
                && !matches!(rel.as_str(), "self" | "start" | "up" | "search" | "next" | "previous" | "prev" | "first" | "last" | "alternate")
            {
                nav = abs;
            }
        }
        // feed Atom biasa (mis. rilis baru Standard Ebooks) memakai <media:thumbnail url="..">
        if thumb.is_empty() {
            if let Some(m) = re_thumb().find(es) {
                thumb = abs_url(base, &attr(m.as_str(), "url"));
            }
        }
        if etitle.is_empty() && acq.is_empty() && nav.is_empty() {
            continue;
        }
        if thumb.is_empty() {
            thumb = cover.clone();
        }
        entries.push(json!({"title": etitle, "author": author, "summary": summary, "thumb": thumb, "cover": cover, "nav": nav, "acq": acq}));
    }
    json!({"title": title, "next": next, "search": search, "entries": entries}).to_string()
}

/// Dari berkas OpenSearch Description: templat alamat pencarian Atom (berisi {searchTerms}); kosong bila tidak ada.
pub fn search_template(osd: &str, base: &str) -> String {
    let mut best = String::new();
    for m in re_osd_url().find_iter(osd) {
        let t = m.as_str();
        let tpl = attr(t, "template");
        if tpl.is_empty() || !tpl.contains("{searchTerms") {
            continue;
        }
        let ty = attr(t, "type").to_ascii_lowercase();
        let abs = abs_url(base, &tpl.replace('{', "\u{1}").replace('}', "\u{2}")).replace('\u{1}', "{").replace('\u{2}', "}");
        if ty.contains("atom") || ty.contains("opds") {
            return abs;
        }
        if best.is_empty() {
            best = abs;
        }
    }
    best
}

/// Alamat tujuan <meta http-equiv="refresh"> (mis. halaman "Your Download Has Started!" Standard Ebooks); kosong bila tidak ada.
pub fn meta_refresh(html: &str, base: &str) -> String {
    static M: OnceLock<Regex> = OnceLock::new();
    static U: OnceLock<Regex> = OnceLock::new();
    let meta = rx(&M, r#"(?is)<meta\b[^>]*http-equiv\s*=\s*["']?refresh\b[^>]*>"#);
    let url = rx(&U, r#"(?is)content\s*=\s*["']\s*\d+\s*;\s*url\s*=\s*([^"'>]+)"#);
    meta.find(html)
        .and_then(|m| url.captures(m.as_str()))
        .map(|c| abs_url(base, &unescape_html(c[1].trim())))
        .unwrap_or_default()
}

/// Unduhan dialihkan ke halaman verifikasi manusia (Standard Ebooks): harus diselesaikan pengguna di browser.
pub fn needs_verification(url: &str) -> bool {
    url.split(['?', '#']).next().unwrap_or("").contains("/human-verifications/")
}

/// Gabungkan dua isi header Cookie; nama yang sama memakai nilai dari `newer`.
pub fn merge_cookies(older: &str, newer: &str) -> String {
    let mut out: Vec<(&str, &str)> = Vec::new();
    for pair in older.split(';').chain(newer.split(';')) {
        let Some((k, v)) = pair.split_once('=') else { continue };
        let k = k.trim();
        match out.iter_mut().find(|c| c.0 == k) {
            Some(c) => c.1 = v.trim(),
            None => out.push((k, v.trim())),
        }
    }
    out.iter().map(|(k, v)| format!("{k}={v}")).collect::<Vec<_>>().join("; ")
}

/// Isi templat pencarian OpenSearch: {searchTerms} diganti kata kunci, parameter baku lain diberi nilai awal,
/// sisanya dikosongkan (tidak boleh ada {..} yang ikut terkirim ke server).
pub fn search_url(template: &str, term: &str) -> String {
    static P: OnceLock<Regex> = OnceLock::new();
    let query = crate::weburl::encode_query(term.trim());
    rx(&P, r"\{([^{}]*)\}")
        .replace_all(template, |c: &regex::Captures| match c[1].trim_end_matches('?') {
            "searchTerms" => query.clone(),
            "startPage" | "startIndex" => "1".to_string(),
            "count" => "24".to_string(),
            "language" => "*".to_string(),
            "inputEncoding" | "outputEncoding" => "UTF-8".to_string(),
            _ => String::new(),
        })
        .into_owned()
}

/// Standard Ebooks tanpa akun: feed pencarian ditolak (HTTP 401), jadi pakai pencarian di situsnya (terbuka untuk umum).
/// Kosong bila katalognya bukan Standard Ebooks atau pengguna sudah mengisi akun.
pub fn site_search(template: &str, term: &str, has_auth: bool) -> String {
    let url = template.strip_prefix("osd:").unwrap_or(template);
    if has_auth || web_url(url) != "https://standardebooks.org/ebooks" {
        return String::new();
    }
    format!("https://standardebooks.org/ebooks?query={}", crate::weburl::encode_query(term.trim()))
}

/// Ekstensi berkas buku dari jenis MIME atau akhiran alamat; kosong bila bukan format buku.
pub fn book_ext(mime: &str, href: &str) -> &'static str {
    let t = mime.to_lowercase();
    let h = href.split('?').next().unwrap_or("").to_lowercase();
    if t.contains("epub") || h.ends_with(".epub") || h.ends_with(".epub3") || h.contains(".epub.") {
        "epub"
    } else if t.contains("pdf") || h.ends_with(".pdf") {
        "pdf"
    } else if t.contains("mobipocket") || h.ends_with(".mobi") {
        "mobi"
    } else if t.contains("amazon") || h.ends_with(".azw3") {
        "azw3"
    } else if t == "text/plain" || h.ends_with(".txt") {
        "txt"
    } else {
        ""
    }
}

/// Alamat halaman web untuk sebuah feed: Standard Ebooks ke daftar bukunya, situs lain ke halaman utamanya.
pub fn web_url(feed: &str) -> String {
    let Some((scheme, rest)) = feed.split_once("://") else {
        return feed.to_string();
    };
    let auth = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = auth.rsplit('@').next().unwrap_or("");
    if host.is_empty() {
        return feed.to_string();
    }
    if host.split(':').next().unwrap_or("").ends_with("standardebooks.org") {
        "https://standardebooks.org/ebooks".to_string()
    } else {
        format!("{}://{}/", scheme, host)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FEED: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog">
<title>Katalog Uji</title>
<link rel="self" href="/opds/" type="application/atom+xml;profile=opds-catalog;kind=navigation"/>
<link rel="search" href="/opds/search/{searchTerms}" type="application/atom+xml"/>
<link rel="next" href="page2.xml" type="application/atom+xml;profile=opds-catalog"/>
<entry><title>Terbaru</title><id>1</id>
<link rel="subsection" href="/opds/new" type="application/atom+xml;profile=opds-catalog;kind=acquisition"/>
<content type="text">Buku yang baru ditambahkan</content></entry>
<entry><title>Moby &amp; Dick</title><id>2</id>
<author><name>Herman Melville</name></author>
<summary type="html">&lt;p&gt;Paus putih.&lt;/p&gt;</summary>
<link rel="http://opds-spec.org/image/thumbnail" href="covers/2s.jpg" type="image/jpeg"/>
<link rel="http://opds-spec.org/image" href="covers/2.jpg" type="image/jpeg"/>
<link rel="http://opds-spec.org/acquisition/open-access" href="/dl/2.epub" type="application/epub+zip"/>
</entry>
</feed>"#;

    #[test]
    fn parses_navigation_and_acquisition_entries() {
        let v: Value = serde_json::from_str(&parse_feed(FEED, "https://x.org/opds/index.xml")).unwrap();
        assert_eq!(v["title"], "Katalog Uji");
        assert_eq!(v["next"], "https://x.org/opds/page2.xml");
        assert_eq!(v["search"], "https://x.org/opds/search/{searchTerms}");
        let es = v["entries"].as_array().unwrap();
        assert_eq!(es.len(), 2);
        assert_eq!(es[0]["title"], "Terbaru");
        assert_eq!(es[0]["nav"], "https://x.org/opds/new");
        assert_eq!(es[0]["summary"], "Buku yang baru ditambahkan");
        assert_eq!(es[1]["title"], "Moby & Dick");
        assert_eq!(es[1]["author"], "Herman Melville");
        assert_eq!(es[1]["summary"], "Paus putih.");
        assert_eq!(es[1]["thumb"], "https://x.org/opds/covers/2s.jpg");
        assert_eq!(es[1]["cover"], "https://x.org/opds/covers/2.jpg");
        assert_eq!(es[1]["acq"][0]["href"], "https://x.org/dl/2.epub");
        assert_eq!(es[1]["acq"][0]["type"], "application/epub+zip");
        assert_eq!(es[1]["nav"], "");
    }

    #[test]
    fn search_template_from_opensearch_description() {
        let osd = r#"<OpenSearchDescription><Url type="text/html" template="/s?q={searchTerms}"/><Url type="application/atom+xml" template="/opds/search?query={searchTerms}"/></OpenSearchDescription>"#;
        assert_eq!(search_template(osd, "https://x.org/a/b"), "https://x.org/opds/search?query={searchTerms}");
    }

    #[test]
    fn search_url_ext_and_web_url() {
        assert_eq!(search_url("https://x.org/s?q={searchTerms}&p={startPage?}", " moby dick "), "https://x.org/s?q=moby+dick&p=1");
        let se = "https://standardebooks.org/feeds/atom/all?query={searchTerms}&per-page={count}&page={startPage}";
        assert_eq!(search_url(se, "nemesis"), "https://standardebooks.org/feeds/atom/all?query=nemesis&per-page=24&page=1");
        assert_eq!(site_search(se, "nemesis", false), "https://standardebooks.org/ebooks?query=nemesis");
        assert_eq!(site_search(se, "nemesis", true), "");
        assert_eq!(site_search("https://x.org/s?q={searchTerms}", "a", false), "");
        assert_eq!(book_ext("application/epub+zip", "/a"), "epub");
        assert_eq!(book_ext("", "/a.PDF?x=1"), "pdf");
        assert_eq!(book_ext("text/html", "/a"), "");
        assert_eq!(web_url("https://x.org/opds/a"), "https://x.org/");
        assert_eq!(web_url("https://standardebooks.org/feeds/atom/new-releases"), "https://standardebooks.org/ebooks");
    }

    #[test]
    fn detects_human_verification() {
        assert!(needs_verification("https://standardebooks.org/human-verifications/new?redirect=%2Fa.epub"));
        assert!(!needs_verification("https://standardebooks.org/ebooks/a.epub?next=/human-verifications/"));
    }

    #[test]
    fn merges_cookies() {
        assert_eq!(merge_cookies("a=1; b=2", "b=3; c=x=y"), "a=1; b=3; c=x=y");
        assert_eq!(merge_cookies("", ""), "");
    }

    #[test]
    fn follows_meta_refresh() {
        let h = r#"<meta http-equiv="refresh" content="0; url=/d/a.epub?download-token=1.ab" />"#;
        assert_eq!(meta_refresh(h, "https://x.org/d/a.epub"), "https://x.org/d/a.epub?download-token=1.ab");
    }

    #[test]
    fn osd_link_is_marked() {
        let f = r#"<feed><title>T</title><link rel="search" href="/osd.xml" type="application/opensearchdescription+xml"/></feed>"#;
        let v: Value = serde_json::from_str(&parse_feed(f, "https://x.org/feed")).unwrap();
        assert_eq!(v["search"], "osd:https://x.org/osd.xml");
        assert_eq!(v["entries"].as_array().unwrap().len(), 0);
    }
}
