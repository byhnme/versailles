//! Alat baca: pemecah kalimat untuk dibacakan, tebakan bahasa, alamat kamus/terjemahan, urutan halaman komik.

/// Batas "awal,akhir;..." tiap kalimat, dihitung dalam satuan UTF-16 (sama dengan posisi di Android).
pub fn sentences(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out: Vec<String> = Vec::new();
    let (mut pos, mut start) = (0usize, None::<usize>);
    let mut speakable = false;
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if start.is_none() && !c.is_whitespace() {
            start = Some(pos);
        }
        speakable |= c.is_alphanumeric();
        pos += c.len_utf16();
        let cjk_end = matches!(c, '。' | '！' | '？');
        let mut end = c == '\n' || cjk_end;
        if matches!(c, '.' | '!' | '?' | '…') || cjk_end {
            // tanda kutip/kurung penutup ikut kalimatnya
            while i + 1 < chars.len() && matches!(chars[i + 1], '"' | '\'' | '”' | '’' | ')' | ']' | '」' | '.' | '!' | '?') {
                i += 1;
                pos += chars[i].len_utf16();
            }
            end = cjk_end || i + 1 >= chars.len() || chars[i + 1].is_whitespace();
        }
        if let Some(s) = start {
            if end || i + 1 >= chars.len() || (pos - s >= 500 && c.is_whitespace()) || pos - s >= 900 {
                if speakable {
                    out.push(format!("{},{}", s, pos));
                }
                start = None;
                speakable = false;
            }
        }
        i += 1;
    }
    out.join(";")
}

/// Kode bahasa untuk suara: dari aksaranya, lalu kata tugas Indonesia, selain itu Inggris.
pub fn guess_lang(text: &str) -> &'static str {
    let sample: String = text.chars().take(6000).collect();
    let has = |a: char, b: char| sample.chars().filter(|c| (a..=b).contains(c)).count() > 20;
    if has('\u{3040}', '\u{30ff}') {
        "ja"
    } else if has('\u{ac00}', '\u{d7a3}') {
        "ko"
    } else if has('\u{4e00}', '\u{9fff}') {
        "zh"
    } else if crate::webpage::looks_indonesian(&sample) {
        "id"
    } else {
        "en"
    }
}

/// kind: 0 kamus, 1 Wikipedia, 2 terjemahan. [lang] = bahasa teksnya.
pub fn lookup_url(kind: i32, text: &str, lang: &str) -> String {
    let max = if kind == 2 { 1500 } else { 100 };
    let t: String = text.trim().chars().take(max).collect();
    let q = crate::weburl::encode_query(&t);
    let wiki = if lang == "id" || lang == "ja" || lang == "ko" || lang == "zh" { lang } else { "en" };
    match kind {
        0 if lang == "id" => format!("https://id.wiktionary.org/w/index.php?search={}", q),
        0 => format!("https://en.wiktionary.org/w/index.php?search={}", q),
        1 => format!("https://{}.wikipedia.org/w/index.php?search={}", wiki, q),
        _ => format!("https://translate.google.com/?sl=auto&tl={}&text={}&op=translate", if lang == "id" { "en" } else { "id" }, q),
    }
}

fn natural_key(name: &str) -> Vec<(u64, String)> {
    let mut key = Vec::new();
    let (mut num, mut txt) = (String::new(), String::new());
    for c in name.to_lowercase().chars().chain(std::iter::once('\0')) {
        if c.is_ascii_digit() {
            num.push(c);
        } else {
            if !num.is_empty() {
                key.push((num.parse().unwrap_or(u64::MAX), std::mem::take(&mut txt)));
                num.clear();
            }
            txt.push(c);
        }
    }
    key.push((0, txt));
    key
}

/// Nama entri zip (satu per baris) menjadi daftar halaman komik: hanya gambar, urut secara alami (2 sebelum 10).
pub fn comic_pages(names: &str) -> String {
    let mut list: Vec<&str> = names
        .split('\n')
        .filter(|n| {
            let l = n.to_lowercase();
            !l.starts_with("__macosx/")
                && !l.rsplit('/').next().unwrap_or("").starts_with('.')
                && [".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp"].iter().any(|e| l.ends_with(e))
        })
        .collect();
    list.sort_by_cached_key(|n| {
        let parts: Vec<Vec<(u64, String)>> = n.split('/').map(natural_key).collect();
        parts
            .into_iter()
            .map(|p| p.into_iter().map(|(num, text)| (text, num)).collect::<Vec<_>>())
            .collect::<Vec<_>>()
    });
    list.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_sentences_with_utf16_offsets() {
        assert_eq!(sentences("Halo. Apa kabar?"), "0,5;6,16");
        assert_eq!(sentences("😀 a.\nb"), "0,5;6,7");
        assert_eq!(sentences("3.14 saja"), "0,9");
        assert_eq!(sentences("\"Ya!\" katanya"), "0,5;6,13");
        assert_eq!(sentences("***\n"), "");
    }

    #[test]
    fn comic_order_and_urls() {
        assert_eq!(comic_pages("p10.jpg\np2.jpg\nnota.txt\n__MACOSX/p1.jpg\np1.PNG"), "p1.PNG\np2.jpg\np10.jpg");
        assert_eq!(lookup_url(1, " Jakarta ", "id"), "https://id.wikipedia.org/w/index.php?search=Jakarta");
        assert!(lookup_url(2, "a b", "en").contains("tl=id&text=a+b"));
    }
}
