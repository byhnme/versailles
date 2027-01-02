//! Metadata inti OPF (judul, penulis, bahasa) dan salinan judul/penulis di NCX. Metadata lanjutan ada di bookmeta.rs.

use regex::Regex;

use crate::util::strip_tags;

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<&str>>().join(" ")
}

fn clean(s: &str) -> String {
    squash(&strip_tags(s))
}

/// Sama dengan TextUtils.htmlEncode di Android.
fn enc(v: &str) -> String {
    v.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&#39;")
}

fn tag_re(tag: &str) -> Result<Regex, String> {
    let t = regex::escape(tag);
    Regex::new(&format!(r"(?is)(<dc:{}\b[^>]*>)(.*?)(</dc:{}>)", t, t)).map_err(|e| e.to_string())
}

fn values(xml: &str, tag: &str) -> Result<Vec<String>, String> {
    let re = tag_re(tag)?;
    Ok(re.captures_iter(xml).map(|c| clean(&c[2])).collect())
}

/// JSON {title, creator, language}: judul pertama, semua penulis digabung ", ", bahasa pertama.
pub fn read_core(xml: &str) -> Result<String, String> {
    let title = values(xml, "title")?.into_iter().next().unwrap_or_default();
    let creator = values(xml, "creator")?.join(", ");
    let language = values(xml, "language")?.into_iter().next().unwrap_or_default();
    Ok(serde_json::json!({ "title": title, "creator": creator, "language": language }).to_string())
}

fn insert(x: &str, tag: &str, v: &str) -> String {
    let close = match Regex::new(r"(?i)</(?:\w+:)?metadata\s*>") {
        Ok(r) => r,
        Err(_) => return x.to_string(),
    };
    match close.find(x) {
        Some(m) => format!("{}<dc:{}>{}</dc:{}>\n{}", &x[..m.start()], tag, enc(v), tag, &x[m.start()..]),
        None => x.to_string(),
    }
}

fn set_one(x0: &str, tag: &str, v: &str) -> Result<String, String> {
    let re = tag_re(tag)?;
    if let Some(c) = re.captures(x0) {
        let m = match c.get(0) {
            Some(m) => m,
            None => return Ok(x0.to_string()),
        };
        if clean(&c[2]) == v {
            return Ok(x0.to_string());
        }
        return Ok(format!("{}{}{}{}{}", &x0[..m.start()], &c[1], enc(v), &c[3], &x0[m.end()..]));
    }
    let sc = Regex::new(&format!(r"(?i)<dc:{}\b[^>]*/>", regex::escape(tag))).map_err(|e| e.to_string())?;
    let x1 = sc.replace_all(x0, "").to_string();
    Ok(insert(&x1, tag, v))
}

fn set_author(x0: &str, v: &str) -> Result<String, String> {
    let re = Regex::new(r"(?is)(<dc:creator\b[^>]*>)(.*?)(</dc:creator>)(\s*)").map_err(|e| e.to_string())?;
    let all: Vec<regex::Captures> = re.captures_iter(x0).collect();
    if all.is_empty() {
        return Ok(if v.is_empty() { x0.to_string() } else { insert(x0, "creator", v) });
    }
    let joined = all.iter().map(|c| clean(&c[2])).collect::<Vec<String>>().join(", ");
    if joined == v {
        return Ok(x0.to_string());
    }
    if v.is_empty() {
        return Ok(re.replace_all(x0, "").to_string());
    }
    let mut n = 0;
    let out = re.replace_all(x0, |c: &regex::Captures| {
        n += 1;
        if n == 1 {
            format!("{}{}{}{}", &c[1], enc(v), &c[3], &c[4])
        } else {
            String::new()
        }
    });
    Ok(out.to_string())
}

/// Teks OPF baru dengan judul, penulis (kosong = hapus), dan bahasa diterapkan. Hanya isian yang berbeda yang disentuh.
pub fn write_core(xml: &str, title: &str, author: &str, lang: &str) -> Result<String, String> {
    let x = set_one(xml, "title", title)?;
    let x = set_author(&x, author)?;
    set_one(&x, "language", lang)
}

/// NCX (EPUB 2) menyimpan salinan judul/penulis sendiri; kembalikan teks NCX baru.
pub fn ncx_sync(ncx: &str, title: &str, author: &str) -> Result<String, String> {
    let t_re = Regex::new(r"(?is)(<docTitle\b[^>]*>\s*<text\b[^>]*>)(.*?)(</text>)").map_err(|e| e.to_string())?;
    let mut n = t_re
        .replace_all(ncx, |c: &regex::Captures| format!("{}{}{}", &c[1], enc(title), &c[3]))
        .to_string();
    if !author.is_empty() {
        let a_re = Regex::new(r"(?is)(<docAuthor\b[^>]*>\s*<text\b[^>]*>)(.*?)(</text>)").map_err(|e| e.to_string())?;
        n = a_re
            .replace_all(&n, |c: &regex::Captures| format!("{}{}{}", &c[1], enc(author), &c[3]))
            .to_string();
    }
    Ok(n)
}
