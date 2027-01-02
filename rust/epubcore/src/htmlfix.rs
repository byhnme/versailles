//! Port dari MainActivity.tidyHtml (Rapikan teks) dan MainActivity.fixXhtml (perbaikan XHTML saat simpan).
//! Perilaku mengikuti versi Kotlin; lookahead (tidak ada di crate regex) ditulis manual.

use regex::{Captures, Regex};

// Spasi ASCII ala \s milik Java (tanpa UNICODE_CHARACTER_CLASS).
const WS: &str = r"[ \t\n\r\x0B\x0C]";

/// Rapikan spasi ganda dan paragraf kosong di bagian <body>. Tanpa <body> -> dikembalikan apa adanya.
pub fn tidy_html(src: &str, spaces: bool, blanks: bool) -> String {
    let bi = match src.to_ascii_lowercase().find("<body") {
        Some(i) => i,
        None => return src.to_string(),
    };
    let head = &src[..bi];
    let mut b = src[bi..].to_string();

    if blanks {
        let empty_p = Regex::new(&format!(
            r"(?is)<p\b[^>]*>(?:{ws}|&nbsp;|&#160;|\x{{00A0}}|<br{ws}*/?>)*</p>",
            ws = WS
        ))
        .unwrap();
        b = empty_p.replace_all(&b, "").into_owned();
        let many_br = Regex::new(&format!(r"(?i)(?:<br{ws}*/?>{ws}*){{3,}}", ws = WS)).unwrap();
        b = many_br.replace_all(&b, "<br/><br/>").into_owned();
    }

    if spaces && !b.to_ascii_lowercase().contains("<pre") {
        let text_node = Regex::new(r"(?s)>([^<]+)<").unwrap();
        let multi = Regex::new(r"[ \t\x{00A0}\x{3000}]{2,}").unwrap();
        b = text_node
            .replace_all(&b, |c: &Captures| {
                format!(">{}<", multi.replace_all(&c[1], " "))
            })
            .into_owned();
        let lead = Regex::new(r"(?i)(<p\b[^>]*>)(?:[ \t\x{00A0}\x{3000}]|&nbsp;|&#160;)+").unwrap();
        b = lead.replace_all(&b, "${1}").into_owned();
    }

    format!("{}{}", head, b)
}

fn ent_name(n: &str) -> Option<&'static str> {
    Some(match n {
        "nbsp" => "&#160;",
        "hellip" => "&#8230;",
        "mdash" => "&#8212;",
        "ndash" => "&#8211;",
        "lsquo" => "&#8216;",
        "rsquo" => "&#8217;",
        "ldquo" => "&#8220;",
        "rdquo" => "&#8221;",
        "copy" => "&#169;",
        "laquo" => "&#171;",
        "raquo" => "&#187;",
        _ => return None,
    })
}

fn is_void(name: &str) -> bool {
    matches!(
        name.to_ascii_lowercase().as_str(),
        "br" | "img" | "hr" | "meta" | "link" | "input" | "col" | "area" | "base" | "wbr"
    )
}

/// b = byte setelah '&'. True bila berbentuk entitas utuh: nama; #angka; atau #xHEX;
fn entity_ok(b: &[u8]) -> bool {
    let mut i = 0;
    if i < b.len() && b[i] == b'#' {
        i += 1;
        if i < b.len() && b[i] == b'x' {
            i += 1;
            let st = i;
            while i < b.len() && b[i].is_ascii_hexdigit() {
                i += 1;
            }
            i > st && i < b.len() && b[i] == b';'
        } else {
            let st = i;
            while i < b.len() && b[i].is_ascii_digit() {
                i += 1;
            }
            i > st && i < b.len() && b[i] == b';'
        }
    } else {
        let st = i;
        while i < b.len() && b[i].is_ascii_alphabetic() {
            i += 1;
        }
        i > st && i < b.len() && b[i] == b';'
    }
}

/// Ubah HTML hasil edit jadi XHTML yang layak: entitas, '&' dan '<' liar, tag tak seimbang, tag kosong.
pub fn fix_xhtml(src: &str) -> String {
    // 1) entitas HTML bernama -> numerik
    let named = Regex::new(r"&([a-zA-Z]+);").unwrap();
    let s1 = named
        .replace_all(src, |c: &Captures| match ent_name(&c[1]) {
            Some(r) => r.to_string(),
            None => c[0].to_string(),
        })
        .into_owned();

    // 2) '&' liar -> &amp;   3) '<' yang bukan awal tag -> &lt;
    let bytes = s1.as_bytes();
    let mut s2 = String::with_capacity(s1.len() + 16);
    for (i, ch) in s1.char_indices() {
        match ch {
            '&' => {
                if entity_ok(&bytes[i + 1..]) {
                    s2.push('&');
                } else {
                    s2.push_str("&amp;");
                }
            }
            '<' => {
                let ok = matches!(bytes.get(i + 1).copied(),
                    Some(c) if c.is_ascii_alphabetic() || c == b'/' || c == b'!' || c == b'?');
                if ok {
                    s2.push('<');
                } else {
                    s2.push_str("&lt;");
                }
            }
            _ => s2.push(ch),
        }
    }

    // 4) buang <span ...> yatim tepat sebelum </p>
    let span = Regex::new(&format!(r"(?i)<span\b[^>]*>{}*", WS)).unwrap();
    let mut s = String::with_capacity(s2.len());
    let mut last = 0usize;
    for m in span.find_iter(&s2) {
        let rest = s2[m.end()..].as_bytes();
        if rest.len() >= 4 && rest[..4].eq_ignore_ascii_case(b"</p>") {
            s.push_str(&s2[last..m.start()]);
            last = m.end();
        }
    }
    s.push_str(&s2[last..]);

    // 5) seimbangkan tag
    let tag_re =
        Regex::new(r"(?s)<!--.*?-->|<!\[CDATA\[.*?\]\]>|<[?!][^>]*>|</?[a-zA-Z][^>]*>").unwrap();
    let name_re = Regex::new(r"^</?([a-zA-Z][a-zA-Z0-9:._-]*)").unwrap();
    let mut out = String::with_capacity(s.len() + 64);
    let mut stack: Vec<String> = Vec::new();
    let mut i = 0usize;
    for m in tag_re.find_iter(&s) {
        out.push_str(&s[i..m.start()]);
        i = m.end();
        let tk = m.as_str();
        if tk.starts_with("<!") || tk.starts_with("<?") {
            out.push_str(tk);
            continue;
        }
        let name = match name_re.captures(tk) {
            Some(c) => c[1].to_string(),
            None => {
                out.push_str(tk);
                continue;
            }
        };
        let self_closed = tk.ends_with("/>");
        if tk.starts_with("</") {
            let at = match stack.iter().rposition(|x| x.eq_ignore_ascii_case(&name)) {
                Some(a) => a,
                None => continue,
            };
            while stack.len() - 1 > at {
                let n = stack.pop().unwrap();
                out.push_str("</");
                out.push_str(&n);
                out.push('>');
            }
            let n = stack.pop().unwrap();
            out.push_str("</");
            out.push_str(&n);
            out.push('>');
        } else if is_void(&name) {
            if self_closed {
                out.push_str(tk);
            } else {
                out.push_str(tk.strip_suffix('>').unwrap_or(tk).trim_end());
                out.push_str("/>");
            }
        } else {
            out.push_str(tk);
            if !self_closed {
                stack.push(name);
            }
        }
    }
    out.push_str(&s[i..]);
    while let Some(n) = stack.pop() {
        out.push_str("</");
        out.push_str(&n);
        out.push('>');
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tidy_removes_blank_paragraphs_and_double_spaces() {
        let h = "<html><head></head><body><p>a  b</p><p>&nbsp;</p><p>  c</p></body></html>";
        let r = tidy_html(h, true, true);
        assert_eq!(r, "<html><head></head><body><p>a b</p><p>c</p></body></html>");
    }

    #[test]
    fn tidy_without_body_is_unchanged() {
        assert_eq!(tidy_html("a  b", true, true), "a  b");
    }

    #[test]
    fn fix_entities_and_ampersands() {
        assert_eq!(fix_xhtml("<p>a&nbsp;b &amp; c & d</p>"), "<p>a&#160;b &amp; c &amp; d</p>");
    }

    #[test]
    fn fix_stray_lt_and_void_and_unclosed() {
        assert_eq!(fix_xhtml("<p>1 < 2<br>x"), "<p>1 &lt; 2<br/>x</p>");
    }

    #[test]
    fn fix_drops_orphan_closing_and_span_before_p_end() {
        assert_eq!(fix_xhtml("<p>a</b><span class=\"x\"></p>"), "<p>a</p>");
    }
}
