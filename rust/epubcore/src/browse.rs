//! Hitungan murni untuk jelajah folder, dipindah dari MainActivity.kt: urutan isi folder, label ukuran / sub-judul,
//! tanda isi folder (untuk membandingkan daftar lama dan baru), dan format cache folder di disk (TSV).

use std::cmp::Ordering;

/// Urutan indeks isi folder. mode 1 = tanggal ubah, 2 = ukuran, selain itu nama (huruf kecil semua);
/// folder selalu di atas; asc=false membalik urutan di dalam masing-masing kelompok. Urutan sama tetap stabil.
pub fn sort_idx(names: &[String], mods: &[i64], sizes: &[i64], dirs: &[bool], mode: i32, asc: bool) -> Vec<usize> {
    let n = names.len();
    let lower: Vec<String> = if mode == 1 || mode == 2 { Vec::new() } else { names.iter().map(|s| s.to_lowercase()).collect() };
    let mut idx: Vec<usize> = (0..n).collect();
    idx.sort_by(|&a, &b| {
        let c = (!dirs[a]).cmp(&(!dirs[b]));
        if c != Ordering::Equal {
            return c;
        }
        let k = match mode {
            1 => mods[a].cmp(&mods[b]),
            2 => sizes[a].cmp(&sizes[b]),
            _ => lower[a].encode_utf16().cmp(lower[b].encode_utf16()),
        };
        if asc {
            k
        } else {
            k.reverse()
        }
    });
    idx
}

/// "123 B", "45 KB", "1,5 MB" (pemisah desimal [sep] mengikuti bahasa perangkat). Kosong bila ukuran <= 0.
pub fn fmt_size(b: i64, sep: char) -> String {
    if b <= 0 {
        String::new()
    } else if b < 1024 {
        format!("{} B", b)
    } else if b < 1024 * 1024 {
        format!("{} KB", b / 1024)
    } else {
        // satu desimal, dibulatkan ke atas pada setengah (sama seperti String.format("%.1f") di Java)
        let t = (b as i128 * 20 + 1_048_576) / 2_097_152;
        format!("{}{}{} MB", t / 10, sep, t % 10)
    }
}

/// Sub-judul satu baris folder: [jalur] · [ukuran, hanya berkas] · [tanggal]; bagian kosong dilewati.
pub fn meta_sub(path: &str, size: i64, is_dir: bool, date: &str, sep: char) -> String {
    let mut parts: Vec<String> = Vec::new();
    if !path.is_empty() {
        parts.push(path.to_string());
    }
    if !is_dir {
        let s = fmt_size(size, sep);
        if !s.is_empty() {
            parts.push(s);
        }
    }
    if !date.is_empty() {
        parts.push(date.to_string());
    }
    parts.join(" \u{00B7} ")
}

/// Tanda 64-bit isi folder (id, nama, tanggal ubah, ukuran tiap entri berurutan). Dua daftar dianggap sama bila tandanya sama.
pub fn kids_sig(ids: &[String], names: &[String], mods: &[i64], sizes: &[i64]) -> i64 {
    let mut h: u64 = 0xcbf29ce484222325;
    let mut feed = |bytes: &[u8]| {
        for &b in bytes {
            h ^= b as u64;
            h = h.wrapping_mul(0x100000001b3);
        }
    };
    feed(&(ids.len() as u64).to_le_bytes());
    for i in 0..ids.len() {
        feed(ids[i].as_bytes());
        feed(&[0xFF]);
        feed(names.get(i).map(|s| s.as_bytes()).unwrap_or(&[]));
        feed(&[0xFF]);
        feed(&mods.get(i).copied().unwrap_or(0).to_le_bytes());
        feed(&sizes.get(i).copied().unwrap_or(0).to_le_bytes());
        feed(&[0xFE]);
    }
    h as i64
}

// ---------------------------------------------------------------- cache folder TSV

/// Pengkodean persen seperti Uri.encode Android: huruf, angka, dan _-!.~'()* dibiarkan.
fn enc(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    for &b in s.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'!' | b'.' | b'~' | b'\'' | b'(' | b')' | b'*') {
            o.push(b as char);
        } else {
            o.push_str(&format!("%{:02X}", b));
        }
    }
    o
}

/// Baris pertama = kunci, lalu satu baris per entri (kolom dipisah tab, tiap kolom dikodekan persen).
pub fn tsv_encode(key: &str, rows: &[Vec<String>]) -> String {
    let mut out = enc(key);
    out.push('\n');
    for r in rows {
        let line: Vec<String> = r.iter().map(|c| enc(c)).collect();
        out.push_str(&line.join("\t"));
        out.push('\n');
    }
    out
}

/// None bila berkas kosong atau kuncinya tidak sama (tabrakan nama berkas cache).
pub fn tsv_decode(key: &str, text: &str) -> Option<Vec<Vec<String>>> {
    let mut lines = text.lines();
    let first = lines.next()?;
    if crate::util::percent_decode(first) != key {
        return None;
    }
    let mut out: Vec<Vec<String>> = Vec::new();
    for l in lines {
        if l.is_empty() {
            continue;
        }
        out.push(l.split('\t').map(crate::util::percent_decode).collect());
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn s(v: &[&str]) -> Vec<String> {
        v.iter().map(|x| x.to_string()).collect()
    }

    #[test]
    fn sort_dirs_first_and_name() {
        let names = s(&["b.epub", "Zdir", "A.epub", "adir"]);
        let dirs = [false, true, false, true];
        let z = [0i64; 4];
        assert_eq!(sort_idx(&names, &z, &z, &dirs, 0, true), vec![3, 1, 2, 0]);
        assert_eq!(sort_idx(&names, &z, &z, &dirs, 0, false), vec![1, 3, 0, 2]);
    }

    #[test]
    fn sort_by_size_is_stable() {
        let names = s(&["a", "b", "c"]);
        let sizes = [5i64, 5, 1];
        let dirs = [false, false, false];
        let m = [0i64; 3];
        assert_eq!(sort_idx(&names, &m, &sizes, &dirs, 2, true), vec![2, 0, 1]);
        assert_eq!(sort_idx(&names, &m, &sizes, &dirs, 2, false), vec![0, 1, 2]);
    }

    #[test]
    fn sizes() {
        assert_eq!(fmt_size(0, '.'), "");
        assert_eq!(fmt_size(1000, '.'), "1000 B");
        assert_eq!(fmt_size(2048, '.'), "2 KB");
        assert_eq!(fmt_size(1_572_864, '.'), "1.5 MB");
        assert_eq!(fmt_size(1_310_720, ','), "1,3 MB"); // 1.25 MB dibulatkan ke atas
    }

    #[test]
    fn sub() {
        assert_eq!(meta_sub("sub/dir", 2048, false, "1 Jan 2026", '.'), "sub/dir \u{00B7} 2 KB \u{00B7} 1 Jan 2026");
        assert_eq!(meta_sub("", 2048, true, "", '.'), "");
    }

    #[test]
    fn sig_differs() {
        let a = kids_sig(&s(&["1"]), &s(&["x"]), &[1], &[2]);
        let b = kids_sig(&s(&["1"]), &s(&["x"]), &[1], &[3]);
        assert_ne!(a, b);
        assert_eq!(a, kids_sig(&s(&["1"]), &s(&["x"]), &[1], &[2]));
    }

    #[test]
    fn tsv_roundtrip() {
        let rows = vec![s(&["a b", "t\tx\ny", "é/%"]), s(&["", "z"])];
        let t = tsv_encode("kids:tree/1", &rows);
        assert_eq!(tsv_decode("kids:tree/1", &t).unwrap(), rows);
        assert!(tsv_decode("lain", &t).is_none());
    }
}
