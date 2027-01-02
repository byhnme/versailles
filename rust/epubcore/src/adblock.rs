//! Pemblokir iklan Perpustakaan online. Memahami sebagian sintaks filter ala EasyList: aturan domain `||host^`, pola dengan `*` dan `^`,
//! awal/akhir alamat `|`, pengecualian `@@`, opsi `third-party`, dan aturan sembunyi `##selektor` (umum atau per situs).
//! Aturan yang perilakunya tidak bisa dipastikan tanpa informasi jenis sumber daya (regex, `$script`, `$domain=`, dst.) dilewati,
//! supaya tidak memblokir lebih dari yang dimaksud.

use std::collections::HashMap;
use std::sync::RwLock;

const MAX_URL: usize = 1024;
const MAX_GENERIC_HIDE: usize = 8000;

struct Pat {
    pat: Vec<u8>,
    host_anchor: bool,
    start_anchor: bool,
    end_anchor: bool,
    /// 0 = bebas, 1 = hanya permintaan pihak ketiga, 2 = hanya pihak pertama
    third: u8,
    /// isi opsi domain= ("a.com|~b.com"), kosong = semua halaman
    domains: String,
}

#[derive(Default)]
struct Engine {
    block_hosts: HashMap<String, u8>,
    allow_hosts: HashMap<String, u8>,
    block_pat: Vec<Pat>,
    allow_pat: Vec<Pat>,
    block_idx: HashMap<[u8; 4], Vec<usize>>,
    allow_idx: HashMap<[u8; 4], Vec<usize>>,
    hide_generic: Vec<String>,
    hide_site: HashMap<String, Vec<String>>,
    popup_hosts: HashMap<String, u8>,
    rules: usize,
}

static ENGINE: RwLock<Option<Engine>> = RwLock::new(None);

fn host_like(s: &str) -> bool {
    !s.is_empty()
        && s.contains('.')
        && !s.starts_with('.')
        && !s.ends_with('.')
        && s.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'.' || c == b'-')
}

fn add_cosmetic(e: &mut Engine, line: &str) -> bool {
    // true bila baris ini aturan kosmetik (dipakai atau sengaja dilewati)
    for bad in ["#@#", "#?#", "#$#", "#%#"] {
        if line.contains(bad) {
            return true;
        }
    }
    let i = match line.find("##") {
        Some(i) => i,
        None => return false,
    };
    let doms = &line[..i];
    let sel = line[i + 2..].trim();
    if sel.is_empty() || sel.len() > 200 {
        return true;
    }
    for bad in ["{", "}", ":-abp", ":has-text", ":xpath", ":matches-css", ":style", ":remove", ":upward", "script:"] {
        if sel.contains(bad) {
            return true;
        }
    }
    // satu kata saja (mis. "div", "a") akan menyembunyikan terlalu banyak
    if sel.bytes().all(|c| c.is_ascii_alphabetic() || c == b',' || c == b' ') {
        return true;
    }
    if doms.is_empty() {
        if e.hide_generic.len() < MAX_GENERIC_HIDE {
            e.hide_generic.push(sel.to_string());
            e.rules += 1;
        }
        return true;
    }
    if doms.contains('~') {
        return true;
    }
    for d in doms.split(',') {
        let d = d.trim().to_ascii_lowercase();
        if host_like(&d) {
            e.hide_site.entry(d).or_default().push(sel.to_string());
            e.rules += 1;
        }
    }
    true
}

fn add_net(e: &mut Engine, line: &str) {
    let mut s = line;
    let mut allow = false;
    if let Some(r) = s.strip_prefix("@@") {
        allow = true;
        s = r;
    }
    let mut third = 0u8;
    let mut pat_part = s;
    let (mut domains, mut popup) = (String::new(), false);
    if let Some(d) = s.rfind('$') {
        let opts = &s[d + 1..];
        let looks_like_opts =
            !opts.is_empty() && opts.bytes().all(|c| c.is_ascii_alphanumeric() || matches!(c, b',' | b'~' | b'-' | b'=' | b'_' | b'|' | b'.'));
        if looks_like_opts {
            for o in opts.split(',') {
                match o {
                    "third-party" | "3p" => third = 1,
                    "~third-party" | "~3p" => third = 2,
                    "important" | "match-case" => {}
                    "popup" => popup = true,
                    "script" | "image" | "stylesheet" | "object" | "xmlhttprequest" | "subdocument" | "ping" | "media" | "font"
                    | "websocket" | "other" => {}
                    "~script" | "~image" | "~stylesheet" | "~xmlhttprequest" | "~subdocument" | "~media" | "~font" => {}
                    _ if o.starts_with("domain=") => domains = o[7..].to_ascii_lowercase(),
                    _ => return, // jenis sumber daya, domain=, redirect, dst.: tidak didukung
                }
            }
            pat_part = &s[..d];
        }
    }
    let mut p = pat_part.trim();
    if p.len() < 4 {
        return;
    }
    if p.starts_with('/') && p.ends_with('/') && p.len() > 2 {
        return; // regex
    }
    let mut host_anchor = false;
    let mut start_anchor = false;
    let mut end_anchor = false;
    if let Some(r) = p.strip_prefix("||") {
        host_anchor = true;
        p = r;
    } else if let Some(r) = p.strip_prefix('|') {
        start_anchor = true;
        p = r;
    }
    if let Some(r) = p.strip_suffix('|') {
        end_anchor = true;
        p = r;
    }
    if p.is_empty() {
        return;
    }
    let lower = p.to_ascii_lowercase();

    // aturan domain murni: ||host^ atau ||host
    if popup {
        // hanya dipakai untuk menolak jendela/pengalihan iklan, bukan sumber daya halaman
        let h = lower.strip_suffix('^').unwrap_or(&lower);
        if !allow && host_anchor && domains.is_empty() && host_like(h) {
            e.popup_hosts.insert(h.to_string(), third);
            e.rules += 1;
        }
        return;
    }
    if host_anchor && !end_anchor && domains.is_empty() {
        let h = lower.strip_suffix('^').unwrap_or(&lower);
        if host_like(h) {
            let map = if allow { &mut e.allow_hosts } else { &mut e.block_hosts };
            map.entry(h.to_string())
                .and_modify(|f| {
                    if *f != third {
                        *f = 0;
                    }
                })
                .or_insert(third);
            e.rules += 1;
            return;
        }
    }

    // pola umum: ambil potongan huruf tetap terpanjang (minimal 4 byte) sebagai kunci indeks
    let b = lower.as_bytes();
    let mut best_start = 0usize;
    let mut best_len = 0usize;
    let mut i = 0usize;
    while i < b.len() {
        if b[i] == b'*' || b[i] == b'^' {
            i += 1;
            continue;
        }
        let st = i;
        while i < b.len() && b[i] != b'*' && b[i] != b'^' {
            i += 1;
        }
        if i - st > best_len {
            best_start = st;
            best_len = i - st;
        }
    }
    if best_len < 4 {
        return; // terlalu umum
    }
    let key = [b[best_start], b[best_start + 1], b[best_start + 2], b[best_start + 3]];
    let pat = Pat { pat: b.to_vec(), host_anchor, start_anchor, end_anchor, third, domains };
    let (v, idx) = if allow { (&mut e.allow_pat, &mut e.allow_idx) } else { (&mut e.block_pat, &mut e.block_idx) };
    v.push(pat);
    let n = v.len() - 1;
    idx.entry(key).or_default().push(n);
    e.rules += 1;
}

fn parse_all(text: &str) -> Engine {
    let mut e = Engine::default();
    for raw in text.lines() {
        let l = raw.trim();
        if l.is_empty() || l.starts_with('!') || l.starts_with('[') {
            continue;
        }
        if add_cosmetic(&mut e, l) {
            continue;
        }
        add_net(&mut e, l);
    }
    e
}

fn is_sep(c: u8) -> bool {
    !(c.is_ascii_alphanumeric() || c == b'_' || c == b'-' || c == b'.' || c == b'%')
}

/// Cocokkan pola (dengan `*` dan `^`) mulai tepat di url[ui..].
fn m(pat: &[u8], pi0: usize, url: &[u8], ui0: usize, end: bool) -> bool {
    let mut pi = pi0;
    let mut ui = ui0;
    loop {
        if pi == pat.len() {
            return !end || ui == url.len();
        }
        match pat[pi] {
            b'*' => {
                while pi < pat.len() && pat[pi] == b'*' {
                    pi += 1;
                }
                if pi == pat.len() {
                    return true;
                }
                let mut k = ui;
                while k <= url.len() {
                    if m(pat, pi, url, k, end) {
                        return true;
                    }
                    k += 1;
                }
                return false;
            }
            b'^' => {
                if ui == url.len() {
                    // ^ juga cocok di ujung alamat; sisa pola hanya boleh * atau ^
                    return pat[pi..].iter().all(|&c| c == b'*' || c == b'^');
                }
                if is_sep(url[ui]) {
                    pi += 1;
                    ui += 1;
                } else {
                    return false;
                }
            }
            c => {
                if ui < url.len() && url[ui] == c {
                    pi += 1;
                    ui += 1;
                } else {
                    return false;
                }
            }
        }
    }
}

fn pat_matches(p: &Pat, u: &[u8], hs: usize, he: usize, third: bool) -> bool {
    if p.third == 1 && !third {
        return false;
    }
    if p.third == 2 && third {
        return false;
    }
    if p.start_anchor {
        return m(&p.pat, 0, u, 0, p.end_anchor);
    }
    if p.host_anchor {
        let mut pos = hs;
        while pos <= he && pos <= u.len() {
            if (pos == hs || u[pos - 1] == b'.') && m(&p.pat, 0, u, pos, p.end_anchor) {
                return true;
            }
            pos += 1;
        }
        return false;
    }
    for pos in 0..=u.len() {
        if m(&p.pat, 0, u, pos, p.end_anchor) {
            return true;
        }
    }
    false
}

fn domain_ok(list: &str, page: &str) -> bool {
    if list.is_empty() {
        return true;
    }
    let within = |d: &str| page == d || page.strip_suffix(d).is_some_and(|r| r.ends_with('.'));
    let (mut wanted, mut hit) = (false, false);
    for d in list.split('|') {
        match d.strip_prefix('~') {
            Some(n) if within(n) => return false,
            Some(_) => {}
            None => {
                wanted = true;
                hit |= within(d);
            }
        }
    }
    !wanted || hit
}

fn pat_any(pats: &[Pat], idx: &HashMap<[u8; 4], Vec<usize>>, u: &[u8], hs: usize, he: usize, third: bool, page: &str) -> bool {
    if pats.is_empty() || u.len() < 4 {
        return false;
    }
    for i in 0..=(u.len() - 4) {
        let key = [u[i], u[i + 1], u[i + 2], u[i + 3]];
        if let Some(list) = idx.get(&key) {
            for &k in list {
                if domain_ok(&pats[k].domains, page) && pat_matches(&pats[k], u, hs, he, third) {
                    return true;
                }
            }
        }
    }
    false
}

fn host_listed(map: &HashMap<String, u8>, host: &str, third: bool) -> bool {
    if map.is_empty() {
        return false;
    }
    let mut h = host;
    loop {
        if let Some(&f) = map.get(h) {
            if f == 0 || (f == 1 && third) || (f == 2 && !third) {
                return true;
            }
        }
        match h.find('.') {
            Some(i) => h = &h[i + 1..],
            None => return false,
        }
    }
}

fn host_of(url: &str) -> &str {
    let rest = match url.find("://") {
        Some(i) => &url[i + 3..],
        None => return "",
    };
    let end = rest.find(|c: char| c == '/' || c == '?' || c == '#').unwrap_or(rest.len());
    let auth = &rest[..end];
    let auth = match auth.rfind('@') {
        Some(i) => &auth[i + 1..],
        None => auth,
    };
    if auth.starts_with('[') {
        return auth;
    }
    match auth.rfind(':') {
        Some(i) => &auth[..i],
        None => auth,
    }
}

/// Domain induk untuk membandingkan pihak pertama/ketiga ("a.b.example.co.id" -> "example.co.id").
fn base_domain(h: &str) -> String {
    let labels: Vec<&str> = h.split('.').collect();
    let n = labels.len();
    if n <= 2 {
        return h.to_string();
    }
    let last = labels[n - 1];
    let second = labels[n - 2];
    let take = if last.len() == 2 && second.len() <= 3 { 3 } else { 2 };
    labels[n - take..].join(".")
}

fn block_with(e: &Engine, url: &str, page_host: &str) -> bool {
    let u = url.to_ascii_lowercase();
    if !(u.starts_with("http://") || u.starts_with("https://")) {
        return false;
    }
    let host = host_of(&u).to_string();
    if host.is_empty() {
        return false;
    }
    let page = page_host.to_ascii_lowercase();
    let third = !page.is_empty() && base_domain(&page) != base_domain(&host);
    let hs = u.find("://").map(|i| i + 3).unwrap_or(0);
    let he_full = u[hs..].find(|c: char| c == '/' || c == '?' || c == '#').map(|i| hs + i).unwrap_or(u.len());
    let ub = &u.as_bytes()[..u.len().min(MAX_URL)];
    let he = he_full.min(ub.len());
    if host_listed(&e.allow_hosts, &host, third) || pat_any(&e.allow_pat, &e.allow_idx, ub, hs, he, third, &page) {
        return false;
    }
    host_listed(&e.block_hosts, &host, third) || pat_any(&e.block_pat, &e.block_idx, ub, hs, he, third, &page)
}

fn css_with(e: &Engine, host: &str) -> String {
    let h = host.to_ascii_lowercase();
    let mut out = String::new();
    for s in &e.hide_generic {
        out.push_str(s);
        out.push_str("{display:none!important}\n");
    }
    let mut cur = h.as_str();
    loop {
        if let Some(v) = e.hide_site.get(cur) {
            for s in v {
                out.push_str(s);
                out.push_str("{display:none!important}\n");
            }
        }
        match cur.find('.') {
            Some(i) => cur = &cur[i + 1..],
            None => break,
        }
    }
    out
}

/// Muat ulang semua aturan dari teks daftar filter (satu aturan per baris). Mengembalikan jumlah aturan yang dipakai.
pub fn load(text: &str) -> usize {
    let e = parse_all(text);
    let n = e.rules;
    if let Ok(mut g) = ENGINE.write() {
        *g = Some(e);
    }
    n
}

/// true bila permintaan [url] (dari halaman di [page_host]) harus diblokir.
pub fn should_block(url: &str, page_host: &str) -> bool {
    let g = match ENGINE.read() {
        Ok(g) => g,
        Err(_) => return false,
    };
    match g.as_ref() {
        Some(e) => block_with(e, url, page_host),
        None => false,
    }
}

/// true bila membuka [url] dari halaman [page_host] adalah jendela/pengalihan iklan.
pub fn is_popup(url: &str, page_host: &str) -> bool {
    let Ok(g) = ENGINE.read() else { return false };
    let Some(e) = g.as_ref() else { return false };
    let u = url.to_ascii_lowercase();
    let host = host_of(&u).to_string();
    let third = !page_host.is_empty() && base_domain(&page_host.to_ascii_lowercase()) != base_domain(&host);
    third && (host_listed(&e.popup_hosts, &host, third) || block_with(e, url, page_host))
}

/// CSS yang menyembunyikan sisa kotak iklan di halaman milik [host] (satu aturan per baris).
pub fn cosmetic_css(host: &str) -> String {
    let g = match ENGINE.read() {
        Ok(g) => g,
        Err(_) => return String::new(),
    };
    match g.as_ref() {
        Some(e) => css_with(e, host),
        None => String::new(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn eng() -> Engine {
        parse_all(
            "[Adblock Plus 2.0]\n! komentar\n||ads.example.com^\n||tracker.net^$third-party\n/banner/*/img^\n||cdn.site.org/ads/\n@@||ads.example.com/ok^\n/regex.*/\n##.adsbygoogle\nnews.com##.promo-box\n",
        )
    }

    #[test]
    fn domain_rules() {
        let e = eng();
        assert!(block_with(&e, "https://ads.example.com/x.js", "news.com"));
        assert!(block_with(&e, "https://sub.ads.example.com/x.js", "news.com"));
        assert!(!block_with(&e, "https://example.com/x.js", "news.com"));
    }

    #[test]
    fn third_party_option() {
        let e = eng();
        assert!(block_with(&e, "https://tracker.net/p.gif", "news.com"));
        assert!(!block_with(&e, "https://tracker.net/p.gif", "tracker.net"));
        assert!(!block_with(&e, "https://www.tracker.net/p.gif", "tracker.net"));
    }

    #[test]
    fn pattern_and_path_rules() {
        let e = eng();
        assert!(block_with(&e, "https://x.com/banner/300x250/img?id=1", "x.com"));
        assert!(block_with(&e, "https://cdn.site.org/ads/a.png", "site.org"));
        assert!(!block_with(&e, "https://cdn.site.org/images/a.png", "site.org"));
    }

    #[test]
    fn exception_wins() {
        let e = eng();
        assert!(!block_with(&e, "https://ads.example.com/ok", "news.com"));
        assert!(block_with(&e, "https://ads.example.com/other", "news.com"));
    }

    #[test]
    fn cosmetic_rules() {
        let e = eng();
        let c = css_with(&e, "www.news.com");
        assert!(c.contains(".adsbygoogle{display:none!important}"));
        assert!(c.contains(".promo-box{display:none!important}"));
        let d = css_with(&e, "other.org");
        assert!(d.contains(".adsbygoogle"));
        assert!(!d.contains(".promo-box"));
    }

    #[test]
    fn non_http_never_blocked() {
        let e = eng();
        assert!(!block_with(&e, "data:text/plain,hello", "x.com"));
        assert!(!block_with(&e, "file:///a/b", "x.com"));
    }

    #[test]
    fn base_domains() {
        assert_eq!(base_domain("a.b.example.com"), "example.com");
        assert_eq!(base_domain("www.example.co.id"), "example.co.id");
        assert_eq!(base_domain("example.com"), "example.com");
    }

    #[test]
    fn wildcard_matcher() {
        assert!(m(b"ab*cd", 0, b"abXXcd", 0, false));
        assert!(m(b"ab^", 0, b"ab", 0, false));
        assert!(m(b"ab^", 0, b"ab/c", 0, false));
        assert!(!m(b"ab^", 0, b"abc", 0, false));
        assert!(m(b"abc", 0, b"abc", 0, true));
        assert!(!m(b"ab", 0, b"abc", 0, true));
    }
}
