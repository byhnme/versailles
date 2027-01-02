//! Huruf kapital kecil (`font-variant: small-caps`) dari CSS buku.
//! Elemen yang cocok dengan aturan CSS-nya isinya dibungkus `<sc>...</sc>`; pembaca menggambar tiap kata di dalamnya sebagai
//! huruf besar, dengan huruf kecil asli berukuran lebih kecil. Teks aslinya tidak diubah (hanya cara menggambarnya).
//!
//! Selektor yang dikenali: tag, `.kelas`, `tag.kelas`, `[epub|type~="nilai"]`, dan rangkaian turunan (dipisah spasi, sampai 4 tingkat).
//! Aturan dengan kombinator lain (`>`, `+`, `~`) atau pseudo (`:hover`, `::before`) dilewati.

use std::sync::OnceLock;

use regex::Regex;

fn rx(cell: &'static OnceLock<Regex>, pat: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pat).unwrap())
}

fn re_css_comment() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)/\*.*?\*/")
}

fn re_at_stmt() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"@[A-Za-z-]+[^;{}]*;")
}

fn re_rule() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"([^{}]+)\{([^}]*)\}")
}

fn re_decl() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)font-variant(?:-caps)?\s*:\s*[^;}]*small-caps")
}

fn re_brackets() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"\[[^\]]*\]")
}

fn re_compound() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"^([A-Za-z][A-Za-z0-9]*|\*)?((?:\.[A-Za-z0-9_-]+|\[epub\|type~=["'][^"']+["']\])*)$"#)
}

fn re_part() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"\.([A-Za-z0-9_-]+)|\[epub\|type~=["']([^"']+)["']\]"#)
}

fn re_html_comment() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<!--.*?-->")
}

fn re_tag() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<(/?)([A-Za-z][A-Za-z0-9:_-]*)([^>]*)>")
}

fn re_class_attr() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?i)\bclass\s*=\s*["']([^"']*)["']"#)
}

fn re_etype_attr() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?i)\bepub:type\s*=\s*["']([^"']*)["']"#)
}

struct Sel {
    tag: String,
    classes: Vec<String>,
    etypes: Vec<String>,
}

struct El {
    name: String,
    classes: Vec<String>,
    etypes: Vec<String>,
    wrapped: bool,
}

fn parse_sel(s: &str) -> Option<Sel> {
    let c = re_compound().captures(s)?;
    let tag = c.get(1).map(|m| m.as_str().to_ascii_lowercase()).unwrap_or_default();
    let rest = c.get(2).map(|m| m.as_str()).unwrap_or("");
    let mut classes: Vec<String> = Vec::new();
    let mut etypes: Vec<String> = Vec::new();
    for p in re_part().captures_iter(rest) {
        if let Some(m) = p.get(1) {
            classes.push(m.as_str().to_string());
        } else if let Some(m) = p.get(2) {
            etypes.push(m.as_str().to_string());
        }
    }
    let tag = if tag == "*" { String::new() } else { tag };
    if tag.is_empty() && classes.is_empty() && etypes.is_empty() {
        return None;
    }
    Some(Sel { tag, classes, etypes })
}

fn parse_chain(sel: &str) -> Option<Vec<Sel>> {
    // bagian [..] dibuang dulu sebelum memeriksa kombinator dan pseudo (nilai epub:type memuat ':' dan '~')
    let flat = re_brackets().replace_all(sel, "").into_owned();
    if flat.contains(':') || flat.contains('>') || flat.contains('+') || flat.contains('~') {
        return None;
    }
    let parts: Vec<&str> = sel.split_whitespace().collect();
    if parts.is_empty() || parts.len() > 4 {
        return None;
    }
    let mut chain: Vec<Sel> = Vec::new();
    for p in parts {
        chain.push(parse_sel(p)?);
    }
    Some(chain)
}

fn parse_rules(css: &str) -> Vec<Vec<Sel>> {
    let no_comments = re_css_comment().replace_all(css, "").into_owned();
    let clean = re_at_stmt().replace_all(&no_comments, "").into_owned();
    let mut out: Vec<Vec<Sel>> = Vec::new();
    for r in re_rule().captures_iter(&clean) {
        if !re_decl().is_match(&r[2]) {
            continue;
        }
        for sel in r[1].split(',') {
            let s = sel.trim();
            if s.is_empty() || s.contains('@') {
                continue;
            }
            if let Some(ch) = parse_chain(s) {
                out.push(ch);
            }
        }
    }
    out
}

fn sel_matches(s: &Sel, e: &El) -> bool {
    (s.tag.is_empty() || s.tag == e.name)
        && s.classes.iter().all(|c| e.classes.contains(c))
        && s.etypes.iter().all(|t| e.etypes.contains(t))
}

/// Rangkaian selektor cocok bila elemen terakhir cocok dan tiap selektor sebelumnya cocok dengan sebuah leluhur (berurutan, dari dalam ke luar).
fn chain_matches(chain: &[Sel], stack: &[El], el: &El) -> bool {
    let n = chain.len();
    if n == 0 || !sel_matches(&chain[n - 1], el) {
        return false;
    }
    let mut need = n - 1;
    let mut k = stack.len();
    while need > 0 {
        let mut found = false;
        while k > 0 {
            k -= 1;
            if sel_matches(&chain[need - 1], &stack[k]) {
                found = true;
                break;
            }
        }
        if !found {
            return false;
        }
        need -= 1;
    }
    true
}

/// Bungkus isi elemen berhuruf kapital kecil dengan `<sc>`. [css] = semua CSS buku (blok style + berkas tertaut).
pub fn apply(html: &str, css: &str) -> String {
    if !css.to_ascii_lowercase().contains("small-caps") {
        return html.to_string();
    }
    let rules = parse_rules(css);
    if rules.is_empty() {
        return html.to_string();
    }
    let comments: Vec<(usize, usize)> = re_html_comment().find_iter(html).map(|m| (m.start(), m.end())).collect();
    let mut stack: Vec<El> = Vec::new();
    let mut wrapped_depth = 0usize;
    let mut in_body = false;
    let mut ins: Vec<(usize, &'static str)> = Vec::new();
    for m in re_tag().captures_iter(html) {
        let whole = m.get(0).unwrap();
        if comments.iter().any(|&(a, b)| whole.start() >= a && whole.start() < b) {
            continue;
        }
        let closing = &m[1] == "/";
        let name = m[2].to_ascii_lowercase();
        let rest = m[3].to_string();
        if closing {
            if name == "body" {
                in_body = false;
            }
            if let Some(pos) = stack.iter().rposition(|e| e.name == name) {
                while stack.len() > pos {
                    let e = stack.pop().unwrap();
                    if e.wrapped {
                        ins.push((whole.start(), "</sc>"));
                        wrapped_depth = wrapped_depth.saturating_sub(1);
                    }
                }
            }
            continue;
        }
        let selfc = rest.trim_end().ends_with('/');
        let void = selfc
            || matches!(
                name.as_str(),
                "br" | "hr" | "img" | "meta" | "link" | "input" | "col" | "area" | "base" | "source" | "track" | "wbr" | "param"
            );
        if void {
            continue;
        }
        if name == "body" {
            in_body = true;
        }
        let classes: Vec<String> = re_class_attr()
            .captures(&rest)
            .map(|c| c[1].split_whitespace().map(|x| x.to_string()).collect())
            .unwrap_or_default();
        let etypes: Vec<String> = re_etype_attr()
            .captures(&rest)
            .map(|c| c[1].split_whitespace().map(|x| x.to_string()).collect())
            .unwrap_or_default();
        let mut el = El { name, classes, etypes, wrapped: false };
        if in_body && wrapped_depth == 0 && rules.iter().any(|r| chain_matches(r, &stack, &el)) {
            el.wrapped = true;
            wrapped_depth += 1;
            ins.push((whole.end(), "<sc>"));
        }
        stack.push(el);
    }
    // elemen yang tidak pernah ditutup: tutup pembungkusnya di ujung supaya tag tetap seimbang
    for e in stack.iter() {
        if e.wrapped {
            ins.push((html.len(), "</sc>"));
        }
    }
    if ins.is_empty() {
        return html.to_string();
    }
    ins.sort_by_key(|x| x.0);
    let mut out = String::with_capacity(html.len() + ins.len() * 5);
    let mut last = 0usize;
    for (pos, tag) in &ins {
        out.push_str(&html[last..*pos]);
        out.push_str(tag);
        last = *pos;
    }
    out.push_str(&html[last..]);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wraps_matching_elements_once() {
        let css = "b, strong{ font-variant: small-caps; font-weight: normal; }\nsection.epub-type-contains-word-colophon a{font-variant: small-caps;}\n";
        let html = "<html><head><title>T</title></head><body><p>x <b>Nama</b></p><section class=\"epub-type-contains-word-colophon\"><p><a href=\"u\">Sumber</a></p></section><p><a href=\"u\">Biasa</a></p></body></html>";
        let out = apply(html, css);
        assert!(out.contains("<b><sc>Nama</sc></b>"));
        assert!(out.contains("<a href=\"u\"><sc>Sumber</sc></a>"));
        assert!(out.contains("<a href=\"u\">Biasa</a>"));
    }

    #[test]
    fn epub_type_attribute_selector_and_no_nesting() {
        let css = "@namespace epub \"http://www.idpf.org/2007/ops\";\n[epub|type~=\"z3998:roman\"]{font-variant: small-caps;}\n";
        let html = "<body><p><span epub:type=\"z3998:roman\">XIV <b epub:type=\"z3998:roman\">x</b></span></p></body>";
        let out = apply(html, css);
        assert!(out.contains("<span epub:type=\"z3998:roman\"><sc>XIV <b epub:type=\"z3998:roman\">x</b></sc></span>"));
    }

    #[test]
    fn css_without_small_caps_leaves_html_alone() {
        let html = "<body><p>a</p></body>";
        assert_eq!(apply(html, "p{margin:0}"), html);
    }
}
