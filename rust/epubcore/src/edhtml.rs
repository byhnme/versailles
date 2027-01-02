//! Olah teks HTML untuk editor (dipindah dari MainActivity.kt), saat bab dibuka dan disimpan.
//! `(?-u:\s)` dan `(?-u:\b)` = hanya ASCII, sama dengan regex Java yang digantikan (NBSP bukan spasi).

use regex::{Captures, Regex};

fn rx(pattern: &str) -> Regex {
    Regex::new(pattern).expect("pola regex tetap")
}

const JUSTIFY: &str = r"(?:&#57344;|\x{E000})J(?:&#57345;|\x{E001})";

/// Saat membuka: right/left dikenali Android sebagai end/start; paragraf justify diberi penanda.
fn mark_align(h: &str) -> String {
    let s = rx(r"(?i)(text-align(?-u:\s)*:(?-u:\s)*)right").replace_all(h, "${1}end");
    let s = rx(r"(?i)(text-align(?-u:\s)*:(?-u:\s)*)left").replace_all(&s, "${1}start");
    rx(r"(?i)(<(?:p|div|h[1-6])(?-u:\b)[^>]*text-align(?-u:\s)*:(?-u:\s)*justify[^>]*>)")
        .replace_all(&s, "${1}\u{E000}J\u{E001}")
        .into_owned()
}

/// Android menggambar <ol> sebagai butir dan mengabaikan <hr>: beri nomor, dan jadikan <hr> garis tengah.
fn ol_hr_fix(h: &str) -> String {
    let s = rx(r"(?is)<hr(?-u:\b)[^>]*>").replace_all(h, "<p><ctr>\u{2500}\u{2500}\u{2500}\u{2500}\u{2500}\u{2500}</ctr></p>");
    let li = rx(r"(?is)<li(?-u:\b)[^>]*>(.*?)</li>");
    let first_p = rx(r"(?is)^<p(?-u:\b)[^>]*>");
    rx(r"(?is)<ol(?-u:\b)[^>]*>(.*?)</ol>")
        .replace_all(&s, |m: &Captures| {
            let mut n = 0;
            li.replace_all(&m[1], |item: &Captures| {
                n += 1;
                let inner = item[1].trim();
                match first_p.find(inner) {
                    Some(p) => format!("<p>{}. {}", n, &inner[p.end()..]),
                    None => format!("<p>{}. {}</p>", n, inner),
                }
            })
            .into_owned()
        })
        .into_owned()
}

/// Saat menyimpan: penanda justify menjadi style text-align pada tag <p>-nya.
fn apply_justify(h: &str) -> String {
    let align = rx(r"text-align(?-u:\s)*:(?-u:\s)*[a-z]+;?(?-u:\s)*");
    let s = rx(&format!(r"(<p(?-u:\b)[^>]*>)((?:<[^>]+>)*){}", JUSTIFY)).replace_all(h, |m: &Captures| {
        let tag = align.replace_all(&m[1], "").into_owned();
        let tag = if tag.contains("style=\"") {
            tag.replace("style=\"", "style=\"text-align:justify; ")
        } else {
            format!("{} style=\"text-align:justify;\">", tag.strip_suffix('>').unwrap_or(&tag))
        };
        tag + &m[2]
    });
    rx(JUSTIFY).replace_all(&s, "").into_owned()
}

/// Html.toHtml memakai koma desimal pada HP berbahasa Indonesia: jadikan titik.
fn dot_sizes(h: &str) -> String {
    rx(r"font-size:([0-9]+),([0-9]+)em").replace_all(h, "font-size:${1}.${2}em").into_owned()
}

/// Penanda ukuran huruf (persen) menjadi <span style="font-size:..em">.
fn size_marks(h: &str) -> String {
    let s = rx(r"(?:&#57344;|\x{E000})S([0-9]+)(?:&#57345;|\x{E001})").replace_all(h, |m: &Captures| {
        let n: u32 = m[1].parse().unwrap_or(100);
        format!("<span style=\"font-size:{}.{:02}em;\">", n / 100, n % 100)
    });
    rx(r"(?:&#57344;|\x{E000})E(?:&#57345;|\x{E001})").replace_all(&s, "</span>").into_owned()
}

/// Html.toHtml Android bisa menulis `<div align="center" align="center">`: atribut ganda membuat XHTML tidak sah.
/// Sisakan satu (yang terakhir) per tag.
fn one_align(h: &str) -> String {
    let attr = rx(r#"(?-u:\s)+align="[^"]*""#);
    rx(r"<[a-zA-Z][^<>]*>")
        .replace_all(h, |m: &Captures| {
            let tag = &m[0];
            let found: Vec<&str> = attr.find_iter(tag).map(|a| a.as_str()).collect();
            match found.last() {
                Some(last) if found.len() > 1 => {
                    let bare = attr.replace_all(tag, "");
                    let cut = bare.find(|c: char| c.is_ascii_whitespace() || c == '>' || c == '/').unwrap_or(bare.len());
                    format!("{}{}{}", &bare[..cut], last, &bare[cut..])
                }
                _ => tag.to_string(),
            }
        })
        .into_owned()
}

/// Isi <body> agar sah sebagai XHTML: <br> dan <img> ditutup, atribut align tidak ganda.
fn xhtml_body(h: &str) -> String {
    let s = one_align(h).replace("<br>", "<br/>");
    rx(r"(<img [^>]*?)(?-u:\s)*/?>").replace_all(&s, "${1}/>").into_owned()
}

/// op: 0 buka (rata teks), 1 buka (ol/hr), 2 simpan (justify), 3 simpan (koma), 4 simpan (ukuran), 5 simpan (XHTML).
pub fn run(op: i32, html: &str) -> Option<String> {
    Some(match op {
        0 => mark_align(html),
        1 => ol_hr_fix(html),
        2 => apply_justify(html),
        3 => dot_sizes(html),
        4 => size_marks(html),
        5 => xhtml_body(html),
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn membuka_rata_teks() {
        assert_eq!(
            mark_align(r#"<p style="text-align: right">a</p><div style="TEXT-ALIGN:justify">b</div>"#),
            "<p style=\"text-align: end\">a</p><div style=\"TEXT-ALIGN:justify\">\u{E000}J\u{E001}b</div>"
        );
    }

    #[test]
    fn membuka_daftar_bernomor_dan_garis() {
        assert_eq!(
            ol_hr_fix("<ol>\n<li> satu </li><li><p class=\"a\">dua</p></li></ol><hr/>"),
            "\n<p>1. satu</p><p>2. dua</p><p><ctr>\u{2500}\u{2500}\u{2500}\u{2500}\u{2500}\u{2500}</ctr></p>"
        );
    }

    #[test]
    fn menyimpan_justify() {
        assert_eq!(
            apply_justify(r#"<p dir="ltr" style="text-align:left;"><i>&#57344;J&#57345;x</i></p>"#),
            r#"<p dir="ltr" style="text-align:justify; "><i>x</i></p>"#
        );
        assert_eq!(apply_justify("<p dir=\"ltr\">\u{E000}J\u{E001}x</p>"), r#"<p dir="ltr" style="text-align:justify;">x</p>"#);
    }

    #[test]
    fn membuang_align_ganda() {
        assert_eq!(one_align(r#"<div align="center" align="center" >a</div>"#), r#"<div align="center" >a</div>"#);
    }

    #[test]
    fn menyimpan_ukuran_dan_xhtml() {
        assert_eq!(dot_sizes("font-size:1,82em"), "font-size:1.82em");
        assert_eq!(size_marks("&#57344;S120&#57345;a&#57344;E&#57345;"), r#"<span style="font-size:1.20em;">a</span>"#);
        assert_eq!(xhtml_body(r#"a<br><img src="x"><img src="y" />"#), r#"a<br/><img src="x"/><img src="y"/>"#);
    }
}
