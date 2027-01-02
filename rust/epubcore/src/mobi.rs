//! MOBI / AZW3 (tanpa DRM) menjadi EPUB di memori, supaya bisa dibaca pembaca yang sama.
//! Kompresi: tanpa kompresi atau PalmDoc. HUFF/CDIC dan DRM ditolak dengan pesan yang jelas.

use std::collections::HashMap;

use regex::Regex;

use crate::epubgen::{build, Gen, TocNode};
use crate::util::{esc_text, ext_for, sniff, to_xhtml, unescape};

const NONE: usize = 0xFFFF_FFFF;

fn be16(d: &[u8], o: usize) -> usize {
    d.get(o..o + 2).map(|b| u16::from_be_bytes([b[0], b[1]]) as usize).unwrap_or(0)
}
fn be32(d: &[u8], o: usize) -> usize {
    d.get(o..o + 4).map(|b| u32::from_be_bytes([b[0], b[1], b[2], b[3]]) as usize).unwrap_or(NONE)
}

fn records(d: &[u8]) -> Result<Vec<&[u8]>, String> {
    if d.len() < 80 || (&d[60..68] != b"BOOKMOBI" && &d[60..68] != b"TEXtREAd") {
        return Err(if d.first() == Some(&b'<') { "File ini halaman web, bukan MOBI (unduhan rusak)" } else { "Bukan file MOBI" }.into());
    }
    let n = be16(d, 76);
    let mut off: Vec<usize> = (0..n).map(|i| be32(d, 78 + 8 * i)).collect();
    off.push(d.len());
    Ok((0..n).map(|i| d.get(off[i]..off[i + 1]).unwrap_or(&[])).collect())
}

fn palmdoc(src: &[u8], out: &mut Vec<u8>) {
    let mut i = 0;
    while i < src.len() {
        let c = src[i];
        i += 1;
        match c {
            1..=8 => {
                let e = (i + c as usize).min(src.len());
                out.extend_from_slice(&src[i..e]);
                i = e;
            }
            0 | 9..=0x7F => out.push(c),
            0xC0..=0xFF => {
                out.push(b' ');
                out.push(c ^ 0x80);
            }
            _ => {
                if i >= src.len() {
                    break;
                }
                let pair = ((c as usize) << 8) | src[i] as usize;
                i += 1;
                let dist = (pair >> 3) & 0x7FF;
                if dist == 0 || dist > out.len() {
                    continue;
                }
                for _ in 0..(pair & 7) + 3 {
                    let b = out[out.len() - dist];
                    out.push(b);
                }
            }
        }
    }
}

/// Buang data tambahan di ujung record teks.
fn trim(mut d: &[u8], flags: usize) -> &[u8] {
    let mut f = flags >> 1;
    while f != 0 {
        if f & 1 != 0 {
            let mut num = 0usize;
            for &v in &d[d.len().saturating_sub(4)..] {
                if v & 0x80 != 0 {
                    num = 0;
                }
                num = (num << 7) | (v & 0x7F) as usize;
            }
            d = &d[..d.len().saturating_sub(num)];
        }
        f >>= 1;
    }
    if flags & 1 != 0 {
        if let Some(&l) = d.last() {
            d = &d[..d.len().saturating_sub((l & 3) as usize + 1)];
        }
    }
    d
}

/// Bilangan panjang-berubah: byte terakhir ditandai bit 0x80.
fn varint(d: &[u8], p: &mut usize) -> usize {
    let mut v = 0usize;
    while let Some(&b) = d.get(*p) {
        *p += 1;
        v = (v << 7) | (b & 0x7F) as usize;
        if b & 0x80 != 0 {
            break;
        }
    }
    v
}

type Entry = (Vec<u8>, HashMap<u8, Vec<usize>>);

/// Baca satu indeks INDX: daftar entri beserta tag-nya, dan record teks (CNCX) miliknya.
fn read_index<'a>(recs: &[&'a [u8]], at: usize) -> (Vec<Entry>, Vec<&'a [u8]>) {
    let mut out = Vec::new();
    let head = match recs.get(at) {
        Some(h) if h.starts_with(b"INDX") => *h,
        _ => return (out, Vec::new()),
    };
    let (hlen, count, ncncx) = (be32(head, 4), be32(head, 24), be32(head, 52));
    if head.get(hlen..hlen + 4) != Some(&b"TAGX"[..]) {
        return (out, Vec::new());
    }
    let tx_len = be32(head, hlen + 4);
    let cbc = be32(head, hlen + 8);
    let tags: Vec<&[u8]> = head.get(hlen + 12..hlen + tx_len).unwrap_or(&[]).chunks_exact(4).collect();
    for r in recs.iter().skip(at + 1).take(count) {
        let idxt = be32(r, 20);
        let n = be32(r, 24);
        if idxt >= r.len() || n > 0xFFFF {
            continue;
        }
        let pos: Vec<usize> = (0..n).map(|i| be16(r, idxt + 4 + 2 * i)).collect();
        for &start in &pos {
            let klen = *r.get(start).unwrap_or(&0) as usize;
            let key = r.get(start + 1..start + 1 + klen).unwrap_or(&[]).to_vec();
            let ctl = start + 1 + klen;
            let mut p = ctl + cbc;
            let mut ci = 0;
            // (tag, jumlah nilai | panjang byte, nilai per entri)
            let mut todo: Vec<(u8, Option<usize>, Option<usize>, usize)> = Vec::new();
            for t in &tags {
                let (tag, vpe, mask, end) = (t[0], t[1] as usize, t[2], t[3]);
                if end == 1 {
                    ci += 1;
                    continue;
                }
                let mut v = r.get(ctl + ci).unwrap_or(&0) & mask;
                if v == 0 {
                    continue;
                }
                if v == mask && mask.count_ones() > 1 {
                    let bytes = varint(r, &mut p);
                    todo.push((tag, None, Some(bytes), vpe));
                } else if v == mask {
                    todo.push((tag, Some(1), None, vpe));
                } else {
                    let mut m = mask;
                    while m & 1 == 0 {
                        m >>= 1;
                        v >>= 1;
                    }
                    todo.push((tag, Some(v as usize), None, vpe));
                }
            }
            let mut map = HashMap::new();
            for (tag, cnt, bytes, vpe) in todo {
                let mut vals = Vec::new();
                if let Some(c) = cnt {
                    for _ in 0..c * vpe {
                        vals.push(varint(r, &mut p));
                    }
                } else {
                    let end = p + bytes.unwrap_or(0);
                    while p < end && p < r.len() {
                        vals.push(varint(r, &mut p));
                    }
                }
                map.insert(tag, vals);
            }
            out.push((key, map));
        }
    }
    let cncx = recs.iter().skip(at + 1 + count).take(ncncx).copied().collect();
    (out, cncx)
}

fn cncx_str(cncx: &[&[u8]], off: usize) -> String {
    let rec = match cncx.get(off >> 16) {
        Some(r) => *r,
        None => return String::new(),
    };
    let mut p = off & 0xFFFF;
    let l = varint(rec, &mut p);
    String::from_utf8_lossy(rec.get(p..p + l).unwrap_or(&[])).into_owned()
}

fn base32(s: &str) -> usize {
    s.chars().fold(0, |a, c| a * 32 + c.to_digit(32).unwrap_or(0) as usize)
}

fn decode(b: &[u8], cp: usize) -> String {
    if cp != 1252 {
        return String::from_utf8_lossy(b).into_owned();
    }
    const HI: &str = "\u{20AC}\u{81}\u{201A}\u{192}\u{201E}\u{2026}\u{2020}\u{2021}\u{2C6}\u{2030}\u{160}\u{2039}\u{152}\u{8D}\u{17D}\u{8F}\u{90}\u{2018}\u{2019}\u{201C}\u{201D}\u{2022}\u{2013}\u{2014}\u{2DC}\u{2122}\u{161}\u{203A}\u{153}\u{9D}\u{17E}\u{178}";
    let hi: Vec<char> = HI.chars().collect();
    b.iter().map(|&c| if (0x80..0xA0).contains(&c) { hi[(c - 0x80) as usize] } else { c as char }).collect()
}

struct Book<'a> {
    recs: Vec<&'a [u8]>,
    first_img: usize,
    files: Vec<(String, Vec<u8>)>,
    images: HashMap<usize, String>,
}

impl Book<'_> {
    /// Gambar ke-n (mulai 1); ditambahkan ke berkas EPUB saat pertama dipakai.
    fn image(&mut self, n: usize) -> Option<String> {
        if let Some(p) = self.images.get(&n) {
            return Some(p.clone());
        }
        let d = *self.recs.get(self.first_img.checked_add(n.checked_sub(1)?)?)?;
        let mime = sniff(d)?;
        let path = format!("images/img{:05}.{}", n, ext_for(mime));
        self.files.push((path.clone(), d.to_vec()));
        self.images.insert(n, path.clone());
        Some(path)
    }
}

fn heading(html: &str) -> Option<String> {
    let re = Regex::new(r"(?is)<h[1-3]\b[^>]*>(.*?)</h[1-3]>").unwrap();
    let tags = Regex::new(r"(?s)<[^>]*>").unwrap();
    let t = unescape(&tags.replace_all(&re.captures(html)?[1], " "));
    let t = t.split_whitespace().collect::<Vec<_>>().join(" ");
    if t.is_empty() {
        None
    } else {
        Some(t)
    }
}

/// Susun daftar datar (kedalaman, judul, tujuan) menjadi pohon.
fn nest(flat: &[(usize, String, String)], i: &mut usize, depth: usize) -> Vec<TocNode> {
    let mut out: Vec<TocNode> = Vec::new();
    while *i < flat.len() {
        let (d, t, h) = &flat[*i];
        if *d < depth {
            break;
        }
        if *d > depth && !out.is_empty() {
            let kids = nest(flat, i, *d);
            if let Some(last) = out.last_mut() {
                last.children.extend(kids);
            }
            continue;
        }
        out.push(TocNode { title: t.clone(), href: h.clone(), children: Vec::new() });
        *i += 1;
    }
    out
}

pub fn convert(data: &[u8], fallback_title: &str) -> Result<Vec<u8>, String> {
    let recs = records(data)?;
    let r0 = *recs.first().ok_or("File MOBI kosong")?;
    let comp = be16(r0, 0);
    let text_recs = be16(r0, 8);
    if be16(r0, 12) != 0 {
        return Err("File MOBI ini terkunci DRM, tidak bisa dibuka".into());
    }
    if comp != 1 && comp != 2 {
        return Err("Kompresi MOBI ini (HUFF/CDIC) belum didukung".into());
    }
    let is_mobi = r0.get(16..20) == Some(&b"MOBI"[..]);
    let hlen = if is_mobi { be32(r0, 20) } else { 0 };
    let cp = if is_mobi { be32(r0, 28) } else { 1252 };
    let ver = if is_mobi { be32(r0, 36) } else { 1 };
    let flags = if hlen >= 0xE4 && ver >= 5 { be16(r0, 0xF2) } else { 0 };

    let mut exth: HashMap<usize, Vec<u8>> = HashMap::new();
    let e = 16 + hlen;
    if is_mobi && be32(r0, 0x80) & 0x40 != 0 && r0.get(e..e + 4) == Some(&b"EXTH"[..]) {
        let mut q = e + 12;
        for _ in 0..be32(r0, e + 8).min(2000) {
            let (t, l) = (be32(r0, q), be32(r0, q + 4));
            if l < 8 || q + l > r0.len() {
                break;
            }
            exth.entry(t).or_insert_with(|| r0[q + 8..q + l].to_vec());
            q += l;
        }
    }
    let meta = |t: usize| exth.get(&t).map(|v| decode(v, cp).trim().to_string()).filter(|s| !s.is_empty());

    let mut raw = Vec::new();
    for r in recs.iter().skip(1).take(text_recs) {
        let r = trim(r, flags);
        if comp == 2 {
            palmdoc(r, &mut raw);
        } else {
            raw.extend_from_slice(r);
        }
    }

    let mut book = Book {
        first_img: if is_mobi { be32(r0, 0x6C) } else { NONE },
        recs,
        files: Vec::new(),
        images: HashMap::new(),
    };
    let mut spine = Vec::new();
    let mut toc: Vec<(usize, String, String)> = Vec::new();

    if ver >= 8 {
        kf8(&mut book, r0, &raw, &mut spine, &mut toc)?;
    } else {
        mobi6(&mut book, &raw, cp, &mut spine, &mut toc);
    }

    let cover = exth.get(&201).map(|v| be32(v, 0)).filter(|&n| n != NONE).and_then(|n| book.image(n + 1));
    if toc.is_empty() {
        for (i, p) in spine.iter().enumerate() {
            let html = book.files.iter().find(|f| &f.0 == p).map(|f| String::from_utf8_lossy(&f.1).into_owned()).unwrap_or_default();
            toc.push((0, heading(&html).unwrap_or_else(|| format!("Bagian {}", i + 1)), p.clone()));
        }
    }
    let mut i = 0;
    build(&Gen {
        title: meta(503).unwrap_or_else(|| fallback_title.to_string()),
        author: meta(100).unwrap_or_default(),
        lang: meta(524).unwrap_or_default(),
        files: book.files,
        spine,
        toc: nest(&toc, &mut i, 0),
        cover,
    })
}

/// KF8 (AZW3): teks = halaman-halaman "kerangka" yang disisipi potongan isi menurut indeks SKEL dan FRAG.
fn kf8(book: &mut Book, r0: &[u8], raw: &[u8], spine: &mut Vec<String>, toc: &mut Vec<(usize, String, String)>) -> Result<(), String> {
    // batas aliran (FDST): aliran 0 = XHTML, sisanya CSS/SVG
    let mut flows: Vec<&[u8]> = Vec::new();
    if let Some(f) = book.recs.get(be32(r0, 0xC0)).filter(|f| f.starts_with(b"FDST")) {
        for i in 0..be32(f, 8).min(10_000) {
            let (a, b) = (be32(f, 12 + 8 * i), be32(f, 16 + 8 * i));
            flows.push(raw.get(a..b).unwrap_or(&[]));
        }
    }
    let text = flows.first().copied().unwrap_or(raw);
    let (skels, _) = read_index(&book.recs, be32(r0, 0xFC));
    let (frags, _) = read_index(&book.recs, be32(r0, 0xF8));

    // (awal, akhir, isi) tiap halaman pada posisi teks gabungan
    let mut parts: Vec<(usize, usize, Vec<u8>)> = Vec::new();
    let mut n = 0;
    for (_, t) in &skels {
        let count = t.get(&1).and_then(|v| v.first()).copied().unwrap_or(0);
        let (start, len) = match t.get(&6) {
            Some(v) if v.len() >= 2 => (v[0], v[1]),
            _ => continue,
        };
        let mut page = text.get(start..start + len).unwrap_or(&[]).to_vec();
        let mut base = start + len;
        for _ in 0..count {
            let f = match frags.get(n) {
                Some(f) => f,
                None => break,
            };
            n += 1;
            let at: usize = String::from_utf8_lossy(&f.0).parse().unwrap_or(0);
            let flen = f.1.get(&6).and_then(|v| v.get(1)).copied().unwrap_or(0);
            let slice = text.get(base..base + flen).unwrap_or(&[]);
            let ins = at.saturating_sub(start).min(page.len());
            page.splice(ins..ins, slice.iter().copied());
            base += flen;
        }
        parts.push((start, base, page));
    }
    if parts.is_empty() {
        return Err("Struktur file AZW3 tidak dikenali".into());
    }

    let id_re = Regex::new(r#"\bid="([^"]+)""#).unwrap();
    // tujuan "fid:off" -> "partNNNN.xhtml#id"
    let target = |fid: usize, off: usize| -> Option<String> {
        let at: usize = String::from_utf8_lossy(&frags.get(fid)?.0).parse().ok()?;
        let pos = at + off;
        let k = parts.iter().position(|p| pos >= p.0 && pos < p.1)?;
        let page = &parts[k].2;
        let from = (pos - parts[k].0).min(page.len());
        let near = String::from_utf8_lossy(&page[from..(from + 300).min(page.len())]).into_owned();
        let name = format!("part{:04}.xhtml", k);
        Some(match id_re.captures(&near) {
            Some(c) if off > 0 => format!("{}#{}", name, &c[1]),
            _ => name,
        })
    };

    let (ncx, cncx) = read_index(&book.recs, be32(r0, 0xF4));
    for (_, t) in &ncx {
        let title = t.get(&3).and_then(|v| v.first()).map(|&o| cncx_str(&cncx, o)).unwrap_or_default();
        let depth = t.get(&4).and_then(|v| v.first()).copied().unwrap_or(0);
        if let Some(pos) = t.get(&6).filter(|v| v.len() >= 2) {
            if let (false, Some(h)) = (title.is_empty(), target(pos[0], pos[1])) {
                toc.push((depth, title, h));
            }
        }
    }

    let pos_re = Regex::new(r"kindle:pos:fid:([0-9A-V]+):off:([0-9A-V]+)").unwrap();
    let img_re = Regex::new(r#"kindle:embed:([0-9A-V]+)(\?mime=[^"')\s]*)?"#).unwrap();
    let flow_re = Regex::new(r#"kindle:flow:([0-9A-V]+)\?mime=([a-z/+-]+)"#).unwrap();
    let aid_re = Regex::new(r#"\s(?:aid|data-AmznRemoved(?:-M8)?)="[^"]*""#).unwrap();

    let pages: Vec<String> = parts
        .iter()
        .map(|p| {
            let s = String::from_utf8_lossy(&p.2).into_owned();
            let s = aid_re.replace_all(&s, "").into_owned();
            pos_re
                .replace_all(&s, |c: &regex::Captures| target(base32(&c[1]), base32(&c[2])).unwrap_or_default())
                .into_owned()
        })
        .collect();

    let mut used: HashMap<usize, String> = HashMap::new();
    for (k, s) in pages.into_iter().enumerate() {
        let s = flow_re.replace_all(&s, |c: &regex::Captures| {
            let i = base32(&c[1]);
            let ext = if c[2].contains("svg") { "svg" } else { "css" };
            used.entry(i).or_insert_with(|| format!("flow{:04}.{}", i, ext)).clone()
        });
        let s = img_re.replace_all(&s, |c: &regex::Captures| book.image(base32(&c[1])).unwrap_or_default());
        let name = format!("part{:04}.xhtml", k);
        book.files.push((name.clone(), s.into_owned().into_bytes()));
        spine.push(name);
    }
    for (i, name) in used {
        if let Some(f) = flows.get(i) {
            let s = String::from_utf8_lossy(f).into_owned();
            let s = img_re.replace_all(&s, |c: &regex::Captures| book.image(base32(&c[1])).unwrap_or_default()).into_owned();
            book.files.push((name, s.into_bytes()));
        }
    }
    Ok(())
}

/// MOBI lama: satu HTML, bab dipisah <mbp:pagebreak>, tautan memakai filepos (posisi byte).
fn mobi6(book: &mut Book, raw: &[u8], cp: usize, spine: &mut Vec<String>, toc: &mut Vec<(usize, String, String)>) {
    let mut marks: Vec<usize> = Vec::new();
    let mut i = 0;
    while i + 8 < raw.len() {
        if &raw[i..i + 8] == b"filepos=" {
            let digits: String = raw[i + 8..].iter().take(14).filter(|&&c| c != b'"' && c != b'\'').take_while(|c| c.is_ascii_digit()).map(|&c| c as char).collect();
            if let Ok(n) = digits.parse::<usize>() {
                marks.push(n);
            }
        }
        i += 1;
    }
    marks.sort_unstable();
    marks.dedup();
    let mut buf = Vec::with_capacity(raw.len() + marks.len() * 24);
    let mut last = 0;
    for m in marks {
        let mut at = m.min(raw.len());
        // jangan menyisipkan di dalam tag
        if let Some(k) = raw[..at].iter().rposition(|&c| c == b'<' || c == b'>') {
            if raw[k] == b'<' {
                at = k;
            }
        }
        if at < last {
            continue;
        }
        buf.extend_from_slice(&raw[last..at]);
        buf.extend_from_slice(format!("<a id=\"fp{}\"></a>", m).as_bytes());
        last = at;
    }
    buf.extend_from_slice(&raw[last..]);

    let html = decode(&buf, cp);
    let strip = Regex::new(r"(?is)<head\b.*?</head>|</?(?:html|body|guide|reference)\b[^>]*>").unwrap();
    let html = strip.replace_all(&html, "").into_owned();
    let brk = Regex::new(r"(?i)</?mbp:pagebreak[^>]*>").unwrap();
    let chunks: Vec<String> = brk.split(&html).filter(|c| c.contains("<img") || heading(c).is_some() || c.len() > 40).map(|c| c.to_string()).collect();

    let id_re = Regex::new(r#"<a id="fp(\d+)""#).unwrap();
    let mut home: HashMap<usize, usize> = HashMap::new();
    for (k, c) in chunks.iter().enumerate() {
        for m in id_re.captures_iter(c) {
            home.insert(m[1].parse().unwrap_or(0), k);
        }
    }
    let link_re = Regex::new(r#"filepos=["']?0*(\d+)["']?"#).unwrap();
    let rec_re = Regex::new(r#"\brecindex=["']?0*(\d+)["']?"#).unwrap();
    for (k, c) in chunks.iter().enumerate() {
        let s = link_re.replace_all(c, |m: &regex::Captures| {
            let n: usize = m[1].parse().unwrap_or(0);
            match home.get(&n) {
                Some(p) => format!("href=\"part{:04}.xhtml#fp{}\"", p, n),
                None => String::new(),
            }
        });
        let s = rec_re.replace_all(&s, |m: &regex::Captures| {
            let p = book.image(m[1].parse().unwrap_or(0)).unwrap_or_default();
            format!("src=\"{}\"", p)
        });
        let title = heading(&s);
        let name = format!("part{:04}.xhtml", k);
        let page = format!(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>{}</title></head><body>{}</body></html>",
            esc_text(title.as_deref().unwrap_or("")),
            to_xhtml(&s)
        );
        if let Some(t) = title {
            toc.push((0, t, name.clone()));
        }
        book.files.push((name.clone(), page.into_bytes()));
        spine.push(name);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn palmdoc_pairs_and_spaces() {
        let mut o = Vec::new();
        palmdoc(&[b'a', b'b', b'c', 0x80, 0x18, 0xC0 | b'x' & 0x7F], &mut o);
        assert_eq!(o, b"abcabc x".to_vec());
    }

    #[test]
    fn web_page_is_rejected() {
        assert!(convert(b"<?xml version=\"1.0\"?><html>aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa</html>", "x").is_err());
    }
}
