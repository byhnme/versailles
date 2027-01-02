//! Pewarnaan "lihat sumber": letak tag, teks berkutip, komentar, dan tautan.

/// [[mulai, akhir, jenis]] dalam satuan UTF-16 (indeks String Java). Jenis: 0 tag, 1 teks, 2 komentar, 3 tautan.
pub fn spans(text: &str) -> String {
    let b = text.as_bytes();
    let mut out: Vec<(usize, usize, u8)> = Vec::new();
    let mut i = 0;
    let mut in_tag = false;
    let mut attr_link = false;
    while i < b.len() && out.len() < 6000 {
        let rest = &b[i..];
        if rest.starts_with(b"<!--") {
            let end = text[i + 4..].find("-->").map_or(b.len(), |p| i + 4 + p + 3);
            out.push((i, end, 2));
            i = end;
        } else if !in_tag && b[i] == b'<' && b.get(i + 1).is_some_and(|c| c.is_ascii_alphabetic() || *c == b'/' || *c == b'!') {
            let mut j = i + 1;
            while j < b.len() && !b" \t\r\n>".contains(&b[j]) {
                j += 1;
            }
            out.push((i, j, 0));
            in_tag = true;
            i = j;
        } else if in_tag && b[i] == b'>' {
            out.push((i, i + 1, 0));
            in_tag = false;
            i += 1;
        } else if in_tag && b[i] == b'=' {
            let name = text[..i].trim_end().rsplit(|c: char| c.is_whitespace()).next().unwrap_or("");
            attr_link = name.eq_ignore_ascii_case("href") || name.eq_ignore_ascii_case("src");
            i += 1;
        } else if in_tag && (b[i] == b'"' || b[i] == b'\'') {
            let end = b[i + 1..].iter().position(|&c| c == b[i]).map_or(b.len(), |p| i + 1 + p);
            out.push((i + 1, end, if attr_link { 3 } else { 1 }));
            attr_link = false;
            i = (end + 1).min(b.len());
        } else if !in_tag && (rest.starts_with(b"http://") || rest.starts_with(b"https://") || rest.starts_with(b"url(")) {
            let mut s = if rest.starts_with(b"url(") { i + 4 } else { i };
            if s < b.len() && (b[s] == b'"' || b[s] == b'\'') {
                s += 1;
            }
            let mut j = s;
            while j < b.len() && !b" \t\r\n\"'()<>\\".contains(&b[j]) {
                j += 1;
            }
            if j > s {
                out.push((s, j, 3));
            }
            i = j.max(i + 1);
        } else {
            i += 1;
        }
    }
    // byte -> UTF-16 (letak sudah urut naik)
    let (mut at, mut units) = (0, 0);
    let mut to16 = |p: usize| {
        units += text[at..p].encode_utf16().count();
        at = p;
        units
    };
    let v: Vec<(usize, usize, u8)> = out.into_iter().map(|(s, e, k)| (to16(s), to16(e), k)).collect();
    serde_json::to_string(&v).unwrap_or_else(|_| "[]".into())
}

#[cfg(test)]
mod tests {
    use super::spans;

    #[test]
    fn links_in_tags_and_css() {
        assert_eq!(spans("<a href=\"x.css\">é</a>"), "[[0,2,0],[9,14,3],[15,16,0],[17,20,0],[20,21,0]]");
        assert_eq!(spans("é url(a.png)"), "[[6,11,3]]");
    }
}
