//! Pembersih HTML bab dan pengambil teks polos (port cleanHtml, fontSizeHints, dan pemindai teks di MainActivity.kt).
//! plain_text() hanya mendekati Html.fromHtml(...).toString(): dipakai untuk cari-di-buku dan statistik,
//! bukan untuk tampilan baca (itu tetap Html.fromHtml di Kotlin).

use std::sync::OnceLock;

use regex::Regex;

fn rx(cell: &'static OnceLock<Regex>, pat: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pat).unwrap())
}

fn re_head() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<head.*?</head>")
}

fn re_ss_open() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)<(style|script)")
}

fn re_style_close() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)</style>")
}

fn re_script_close() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)</script>")
}

fn re_image() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r#"(?is)<image\b[^>]*?href\s*=\s*["']([^"']+)["'][^>]*>(?:</image>)?"#)
}

fn re_svg() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)</?svg\b[^>]*>")
}

fn re_span() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<span\b[^>]*>|</span>")
}

fn re_orphan() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)<span\b[^>]*font-size[^>]*>\s*</p>")
}

fn re_fs() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?i)font-size\s*:\s*([0-9]+(?:[.,][0-9]+)?|\.[0-9]+)\s*(em|%)")
}

/// Buang <style>...</style> dan <script>...</script> (tanpa batas kata, seperti cleanHtml di Kotlin).
fn strip_style_script(h: &str) -> String {
    let mut out = String::with_capacity(h.len());
    let mut pos = 0usize;
    while pos <= h.len() {
        let c = match re_ss_open().captures_at(h, pos) {
            Some(c) => c,
            None => break,
        };
        let m0 = c.get(0).unwrap();
        let close = if c[1].eq_ignore_ascii_case("style") { re_style_close() } else { re_script_close() };
        match close.find_at(h, m0.end()) {
            Some(cm) => {
                out.push_str(&h[pos..m0.start()]);
                pos = cm.end();
            }
            None => {
                // tanpa penutup: Kotlin mencoba lagi dari karakter berikutnya
                out.push_str(&h[pos..m0.start() + 1]);
                pos = m0.start() + 1;
            }
        }
    }
    if pos <= h.len() {
        out.push_str(&h[pos..]);
    }
    out
}

fn re_table() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<table\b[^>]*>(.*?)</table>")
}

fn re_tr() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<tr\b[^>]*>(.*?)</tr>")
}

fn re_cell() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<t([dh])\b[^>]*>(.*?)</t[dh]>")
}

fn re_caption() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)<caption\b[^>]*>(.*?)</caption>")
}

fn re_cell_block() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?is)</?(?:div|p|tbody|thead|tfoot|colgroup|col|caption|center|section)\b[^>]*>|<br\s*/?>")
}

fn re_any_tag() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"(?s)<[^>]*>")
}

fn re_pagelike() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    rx(&R, r"^(?:[0-9]{1,5}(?:\s*[-\u{2013}]\s*[0-9]{1,5})?|[ivxlcdmIVXLCDM]{1,8})$")
}

/// Isi satu sel: tag blok dibuang, tag inline (tautan, miring, tebal) dipertahankan, spasi dirapikan.
fn tidy_cell(s: &str) -> String {
    let t = re_cell_block().replace_all(s, " ");
    t.replace('\u{a0}', " ").replace("&nbsp;", " ").split_whitespace().collect::<Vec<&str>>().join(" ")
}

fn plain_of(s: &str) -> String {
    re_any_tag().replace_all(s, "").trim().to_string()
}

/// Html.fromHtml tidak punya tabel: tiap sel jadi paragraf sendiri. Di sini tiap baris tabel jadi satu paragraf.
/// Baris daftar isi (sel terakhir berupa nomor halaman) ditulis "I. \u{2014} Judul \u{2026} 5"; tabel data lain: sel dipisah " \u{2502} ".
/// Sel kosong dibuang; baris berjudul (<th>) ditebalkan; tabel tanpa <tr> dibiarkan.
pub fn flatten_tables(h: &str) -> String {
    if !h.to_ascii_lowercase().contains("<table") {
        return h.to_string();
    }
    re_table()
        .replace_all(h, |c: &regex::Captures| {
            let inner = &c[1];
            let mut out = String::new();
            if let Some(cp) = re_caption().captures(inner) {
                let t = tidy_cell(&cp[1]);
                if !plain_of(&t).is_empty() {
                    out.push_str(&format!("<p><b>{}</b></p>\n", t));
                }
            }
            for r in re_tr().captures_iter(inner) {
                let mut cells: Vec<String> = Vec::new();
                let mut head = false;
                for cc in re_cell().captures_iter(&r[1]) {
                    if cc[1].eq_ignore_ascii_case("h") {
                        head = true;
                    }
                    let t = tidy_cell(&cc[2]);
                    if !plain_of(&t).is_empty() {
                        cells.push(t);
                    }
                }
                if cells.is_empty() {
                    continue;
                }
                let last = cells.len() - 1;
                let line = if cells.len() >= 2 && re_pagelike().is_match(&plain_of(&cells[last])) {
                    format!("{} \u{2026} {}", cells[..last].join(" "), cells[last])
                } else {
                    cells.join(" \u{2502} ")
                };
                if head {
                    out.push_str(&format!("<p><b>{}</b></p>\n", line));
                } else {
                    out.push_str(&format!("<p>{}</p>\n", line));
                }
            }
            if out.is_empty() {
                c[0].to_string()
            } else {
                out
            }
        })
        .into_owned()
}

/// Buang head/style/script dan svg; <image href> (SVG) menjadi <img src>.
pub fn clean_html(h: &str) -> String {
    // Tab (indentasi sumber XHTML) tidak dilipat Html.fromHtml: baris sesudah <br/> jadi menjorok dan baris kosong bertab melebarkan jarak
    let h = h.replace('\t', " ");
    let a = re_head().replace_all(&h, "").into_owned();
    let b = strip_style_script(&a);
    let c = re_image().replace_all(&b, "<img src=\"${1}\"/>").into_owned();
    let d = re_svg().replace_all(&c, "").into_owned();
    flatten_tables(&d)
}

/// <span style="font-size:1.2em"> -> <fsz120> supaya ukuran huruf hasil edit terbaca saat dibuka lagi.
pub fn font_size_hints(h0: &str) -> String {
    if !h0.to_ascii_lowercase().contains("font-size") {
        return h0.to_string();
    }
    // buang <span font-size> yatim (terbuka tepat sebelum </p>) dari file hasil simpan versi lama
    let h: String = re_orphan().replace_all(h0, "</p>").into_owned();
    let mut sb = String::with_capacity(h.len() + 64);
    let mut last = 0usize;
    let mut stack: Vec<Option<String>> = Vec::new();
    for m in re_span().find_iter(&h) {
        sb.push_str(&h[last..m.start()]);
        last = m.end();
        let t = m.as_str();
        if t.starts_with("</") {
            let top: Option<String> = stack.pop().flatten();
            sb.push_str("</span>");
            if let Some(tag) = top {
                sb.push_str(&format!("</{}>", tag));
            }
        } else {
            match re_fs().captures(t) {
                None => {
                    stack.push(None);
                    sb.push_str(t);
                }
                Some(c) => {
                    let v: f32 = c[1].replace(',', ".").parse::<f32>().unwrap_or(1.0);
                    let pct: i64 = if &c[2] == "%" { v.round() as i64 } else { (v * 100.0).round() as i64 };
                    let tag = format!("fsz{}", pct);
                    let whole = c.get(0).unwrap().as_str().to_string();
                    sb.push_str(&format!("<{}>", tag));
                    sb.push_str(&t.replace(&whole, ""));
                    stack.push(Some(tag));
                }
            }
        }
    }
    sb.push_str(&h[last..]);
    sb
}

// ---------------------------------------------------------------- teks polos

fn append_newlines(out: &mut String, min: usize) {
    if out.is_empty() {
        return;
    }
    let existing = out.chars().rev().take_while(|c| *c == '\n').count();
    for _ in existing..min {
        out.push('\n');
    }
}

fn add_text(text: &str, out: &mut String) {
    let t = crate::toc::decode_entities(text);
    for ch in t.chars() {
        if ch == ' ' || ch == '\n' || ch == '\t' || ch == '\r' {
            let pred = out.chars().last().unwrap_or('\n');
            if pred != ' ' && pred != '\n' {
                out.push(' ');
            }
        } else {
            out.push(ch);
        }
    }
}

fn handle_tag(tag: &str, out: &mut String) {
    let first = tag.chars().next().unwrap_or(' ');
    if first == '!' || first == '?' {
        return;
    }
    let closing = first == '/';
    let body = if closing { &tag[1..] } else { tag };
    let name: String = body
        .chars()
        .take_while(|c| c.is_ascii_alphanumeric())
        .collect::<String>()
        .to_ascii_lowercase();
    match name.as_str() {
        "br" => out.push('\n'),
        "img" => {
            if !closing {
                out.push('\u{FFFC}');
            }
        }
        "p" | "div" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "blockquote" | "ul" | "ol" => {
            append_newlines(out, 2)
        }
        "li" => append_newlines(out, 1),
        _ => {}
    }
}

/// Teks polos sebuah bab (mendekati Html.fromHtml(cleanHtml(h)).toString()).
pub fn plain_text(html: &str) -> String {
    let h = clean_html(html);
    let mut out = String::with_capacity(h.len() / 2);
    let mut i = 0usize;
    let n = h.len();
    while i < n {
        if h.as_bytes()[i] == b'<' {
            let next = h[i + 1..].chars().next().unwrap_or(' ');
            if !(next.is_ascii_alphabetic() || next == '/' || next == '!' || next == '?') {
                add_text("<", &mut out);
                i += 1;
                continue;
            }
            if h[i..].starts_with("<!--") {
                match h[i + 4..].find("-->") {
                    Some(p) => i = i + 4 + p + 3,
                    None => i = n,
                }
                continue;
            }
            match h[i..].find('>') {
                Some(p) => {
                    handle_tag(&h[i + 1..i + p], &mut out);
                    i += p + 1;
                }
                None => {
                    add_text(&h[i..], &mut out);
                    break;
                }
            }
        } else {
            let end = h[i..].find('<').map(|p| i + p).unwrap_or(n);
            add_text(&h[i..end], &mut out);
            i = end;
        }
    }
    out
}

#[cfg(test)]
mod table_tests {
    use super::*;

    #[test]
    fn toc_rows_become_single_paragraphs_with_leader() {
        let h = "<table><tbody><tr><td colspan=\"2\"> </td><td><div>Pages</div></td></tr><tr><td><div>I.</div></td><td>\u{2014} G\u{e9}n\u{e9}ralit\u{e9}s</td><td><div><a href=\"x\">5</a></div></td></tr></tbody></table>";
        let o = flatten_tables(h);
        assert!(o.contains("<p>Pages</p>"));
        assert!(o.contains("<p>I. \u{2014} G\u{e9}n\u{e9}ralit\u{e9}s \u{2026} <a href=\"x\">5</a></p>"));
        assert!(!o.contains("<table"));
    }

    #[test]
    fn data_tables_join_cells_and_bold_headers() {
        let o = flatten_tables("<table><tr><th>Nama</th><th>Umur</th></tr><tr><td>Budi</td><td>Dua puluh</td></tr></table>");
        assert!(o.contains("<p><b>Nama \u{2502} Umur</b></p>"));
        assert!(o.contains("<p>Budi \u{2502} Dua puluh</p>"));
    }

    #[test]
    fn text_without_tables_is_untouched() {
        assert_eq!(flatten_tables("<p>a</p>"), "<p>a</p>");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clean_removes_head_style_script_svg() {
        let h = "<html><head><title>x</title></head><body><style>p{}</style>A<script>1</script><svg width=\"1\"><image xlink:href=\"c.jpg\"/></svg>B</body></html>";
        let c = clean_html(h);
        assert!(!c.contains("<head") && !c.contains("<style") && !c.contains("<script") && !c.contains("<svg"));
        assert!(c.contains("<img src=\"c.jpg\"/>"));
    }

    #[test]
    fn unclosed_style_is_kept() {
        assert_eq!(clean_html("a<style>b"), "a<style>b");
    }

    #[test]
    fn font_size_becomes_fsz_tag() {
        let o = font_size_hints("<p><span style=\"font-size:1.2em\">Hai</span></p>");
        assert_eq!(o, "<p><fsz120><span style=\"\">Hai</span></fsz120></p>");
        let p = font_size_hints("<p>x<span style=\"font-size:80%\"></p>");
        assert_eq!(p, "<p>x</p>");
    }

    #[test]
    fn plain_text_blocks_and_entities() {
        let t = plain_text("<body><p>Halo &amp;  dunia</p><p>Baris<br/>dua</p></body>");
        assert_eq!(t, "Halo & dunia\n\nBaris\ndua\n\n");
        assert_eq!(plain_text("a < b"), "a < b");
    }
}
