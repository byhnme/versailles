//! Ekspor sampul EPUB dan entitas XML, dipindah dari ExportUtil.kt (epubCover, xmlDecode, xmlEncode).
//! Sampul dicari langsung dari berkas zip di disk (hanya daftar isi zip dan entri yang diperlukan dibaca, bukan seluruh buku);
//! Kotlin yang mengecilkan gambarnya (BitmapFactory) dan menyimpannya sebagai JPEG.

use std::io::Read;
use std::sync::OnceLock;

use regex::Regex;

use crate::util::{attr, dir_of, join_path};

/// Penanda untuk entitas yang tidak dikenal: dikembalikan apa adanya oleh [xml_encode].
const KEEP: char = '\u{E000}';

fn ent_re() -> &'static Regex {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r"&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);").unwrap())
}

/// Teks di antara tag (dengan entitas) -> teks biasa. Entitas yang tidak dikenal diamankan dan dipulihkan oleh [xml_encode].
pub fn xml_decode(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    ent_re()
        .replace_all(s, |c: &regex::Captures| {
            let g = c.get(1).map(|m| m.as_str()).unwrap_or("");
            let keep = || format!("{}{};", KEEP, g);
            if g.starts_with('#') {
                let n: Option<u32> = if g.len() > 1 && (g.as_bytes()[1] == b'x' || g.as_bytes()[1] == b'X') {
                    u32::from_str_radix(&g[2..], 16).ok()
                } else {
                    g[1..].parse::<u32>().ok()
                };
                match n {
                    Some(v) if v >= 1 => match char::from_u32(v) {
                        Some(ch) => ch.to_string(),
                        None => keep(),
                    },
                    _ => keep(),
                }
            } else {
                match g {
                    "amp" => "&".to_string(),
                    "lt" => "<".to_string(),
                    "gt" => ">".to_string(),
                    "quot" => "\"".to_string(),
                    "apos" => "'".to_string(),
                    "nbsp" => "\u{00A0}".to_string(),
                    _ => keep(),
                }
            }
        })
        .into_owned()
}

pub fn xml_encode(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace(KEEP, "&")
}

fn is_img(media: &str) -> bool {
    media.starts_with("image/") && !media.contains("svg")
}

struct Item {
    id: String,
    href: String,
    media: String,
    props: String,
}

/// Pilih berkas gambar sampul dari teks OPF: properti cover-image, lalu meta cover, lalu nama berisi "cover", lalu gambar pertama.
fn pick_cover(opf: &str) -> Option<String> {
    static ITEM: OnceLock<Regex> = OnceLock::new();
    static META: OnceLock<Regex> = OnceLock::new();
    let item_re = ITEM.get_or_init(|| Regex::new(r"(?is)<item\b[^>]*>").unwrap());
    let meta_re = META.get_or_init(|| Regex::new(r#"(?is)<meta\b[^>]*name\s*=\s*["']cover["'][^>]*>"#).unwrap());
    let mut items: Vec<Item> = Vec::new();
    for m in item_re.find_iter(opf) {
        let t = m.as_str();
        let id = match attr(t, "id") {
            Some(v) => v,
            None => continue,
        };
        let href = match attr(t, "href") {
            Some(v) => v,
            None => continue,
        };
        items.push(Item {
            id,
            href,
            media: attr(t, "media-type").unwrap_or_default(),
            props: attr(t, "properties").unwrap_or_default(),
        });
    }
    let cover_id: Option<String> = meta_re.find(opf).and_then(|m| attr(m.as_str(), "content"));
    let found = items
        .iter()
        .find(|i| i.props.contains("cover-image"))
        .or_else(|| match cover_id {
            Some(ref cid) => items.iter().find(|i| &i.id == cid && is_img(&i.media)),
            None => None,
        })
        .or_else(|| {
            items.iter().find(|i| {
                is_img(&i.media) && (i.id.to_lowercase().contains("cover") || i.href.to_lowercase().contains("cover"))
            })
        })
        .or_else(|| items.iter().find(|i| is_img(&i.media)));
    found.map(|i| i.href.replace("&amp;", "&"))
}

/// Isi mentah gambar sampul dari berkas EPUB di [path] (bisa jalur /proc/self/fd/N dari ParcelFileDescriptor).
pub fn cover_from_path(path: &str) -> Result<Vec<u8>, String> {
    let file = std::fs::File::open(path).map_err(|e| format!("tidak bisa membuka berkas: {}", e))?;
    let mut zip = zip::ZipArchive::new(file).map_err(|e| format!("EPUB tidak valid: {}", e))?;

    let mut container: Option<String> = None;
    if let Ok(mut f) = zip.by_name("META-INF/container.xml") {
        let mut s = String::new();
        if f.read_to_string(&mut s).is_ok() {
            container = Some(s);
        }
    }
    let full_path_re = Regex::new(r#"full-path\s*=\s*["']([^"']+)["']"#).unwrap();
    let mut opf_path: Option<String> = container
        .as_ref()
        .and_then(|c| full_path_re.captures(c))
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string());
    if opf_path.is_none() {
        for i in 0..zip.len() {
            let name = match zip.by_index(i) {
                Ok(f) => {
                    if f.is_dir() {
                        continue;
                    }
                    f.name().to_string()
                }
                Err(_) => continue,
            };
            if name.to_lowercase().ends_with(".opf") {
                opf_path = Some(name);
                break;
            }
        }
    }
    let opf_path = opf_path.ok_or_else(|| "OPF tidak ditemukan".to_string())?;
    let mut opf = String::new();
    {
        let mut f = zip.by_name(&opf_path).map_err(|_| "OPF tidak ditemukan".to_string())?;
        let mut raw: Vec<u8> = Vec::new();
        f.read_to_end(&mut raw).map_err(|e| e.to_string())?;
        opf.push_str(&String::from_utf8_lossy(&raw));
    }
    let href = pick_cover(&opf).ok_or_else(|| "tidak ada gambar sampul".to_string())?;
    let want = join_path(dir_of(&opf_path), &href);
    let mut f = zip.by_name(&want).map_err(|_| "berkas sampul tidak ada di zip".to_string())?;
    if f.size() > 64 * 1024 * 1024 {
        return Err("gambar sampul terlalu besar".to_string());
    }
    let mut buf: Vec<u8> = Vec::new();
    f.read_to_end(&mut buf).map_err(|e| e.to_string())?;
    if buf.is_empty() {
        return Err("gambar sampul kosong".to_string());
    }
    Ok(buf)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decode_known_and_unknown() {
        assert_eq!(xml_decode("a &amp; b &lt;c&gt; &quot;d&quot; &#65;&#x42;"), "a & b <c> \"d\" AB");
        let d = xml_decode("x &eacute; y &#0; z");
        assert!(d.contains('\u{E000}'));
        // entitas yang tidak dikenal kembali utuh setelah dikodekan ulang
        assert_eq!(xml_encode(&d), "x &eacute; y &#0; z");
    }

    #[test]
    fn encode_escapes() {
        assert_eq!(xml_encode("a & b < c > d"), "a &amp; b &lt; c &gt; d");
    }

    #[test]
    fn pick_prefers_cover_image_property() {
        let opf = r#"<package><manifest><item id="i1" href="a.png" media-type="image/png"/><item id="i2" href="c%20x.jpg" media-type="image/jpeg" properties="cover-image"/></manifest></package>"#;
        assert_eq!(pick_cover(opf).unwrap(), "c%20x.jpg");
    }

    #[test]
    fn pick_falls_back_to_meta_then_first_image() {
        let opf = r#"<package><metadata><meta name="cover" content="k"/></metadata><manifest><item id="a" href="a.png" media-type="image/png"/><item id="k" href="k.png" media-type="image/png"/></manifest></package>"#;
        assert_eq!(pick_cover(opf).unwrap(), "k.png");
        let opf2 = r#"<manifest><item id="a" href="a.png" media-type="image/png"/><item id="b" href="b.svg" media-type="image/svg+xml"/></manifest>"#;
        assert_eq!(pick_cover(opf2).unwrap(), "a.png");
    }
}
