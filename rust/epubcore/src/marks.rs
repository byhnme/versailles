//! Format simpan sorotan, catatan, dan penanda, plus penggeseran nomor bab / posisi saat bab dihapus, disisipkan,
//! disusun ulang, atau dipecah. Dipindah dari MainActivity.kt (hlParse, hlLine, bmList, bmSave, remapMarks, splitMarks).
//! Kotlin hanya membaca/menulis SharedPreferences lalu mengirim teks simpanannya ke sini.
//!
//! Sorotan, satu baris per sorotan:  "mulai:akhir:teks" + ("\u{241F}" + catatan)?  (baris baru di catatan jadi "\u{2424}")
//! Penanda, satu baris per penanda:  "bab:posisi:label"

use serde::{Deserialize, Serialize};

const HL_SEP: char = '\u{241F}';
const HL_NL: &str = "\u{2424}";

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Hl {
    pub s: i32,
    pub e: i32,
    pub text: String,
    pub note: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Bm {
    pub c: i32,
    pub o: i32,
    pub l: String,
}

/// Pisah "a:b:sisa" menjadi dua angka dan sisanya; None bila format salah (baris dilewati).
fn split3(ln: &str) -> Option<(i32, i32, &str)> {
    let mut it = ln.splitn(3, ':');
    let a = it.next()?;
    let b = it.next()?;
    let rest = it.next()?;
    let x: i32 = a.parse().ok()?;
    let y: i32 = b.parse().ok()?;
    Some((x, y, rest))
}

pub fn hl_parse(raw: &str) -> Vec<Hl> {
    let mut out = Vec::new();
    for ln in raw.split('\n') {
        if let Some((s, e, rest)) = split3(ln) {
            match rest.find(HL_SEP) {
                Some(i) => out.push(Hl {
                    s,
                    e,
                    text: rest[..i].to_string(),
                    note: rest[i + HL_SEP.len_utf8()..].replace(HL_NL, "\n"),
                }),
                None => out.push(Hl { s, e, text: rest.to_string(), note: String::new() }),
            }
        }
    }
    out
}

pub fn hl_line(h: &Hl) -> String {
    let mut line = format!("{}:{}:{}", h.s, h.e, h.text.replace('\n', " "));
    if !h.note.trim().is_empty() {
        line.push(HL_SEP);
        line.push_str(&h.note.trim().replace('\r', "").replace('\n', HL_NL));
    }
    line
}

pub fn hl_encode(rows: &[Hl]) -> String {
    rows.iter().map(hl_line).collect::<Vec<String>>().join("\n")
}

pub fn bm_parse(raw: &str) -> Vec<Bm> {
    let mut out = Vec::new();
    for ln in raw.split('\n') {
        if let Some((c, o, rest)) = split3(ln) {
            out.push(Bm { c, o, l: rest.to_string() });
        }
    }
    out
}

pub fn bm_encode(rows: &[Bm]) -> String {
    rows.iter().map(|b| format!("{}:{}:{}", b.c, b.o, b.l)).collect::<Vec<String>>().join("\n")
}

/// Aturan pemetaan nomor bab lama -> baru (-1 = bab hilang).
///   0 buang bab `a`: bab `a` hilang, bab sesudahnya maju satu
///   1 sisip: bab di atas `a` bergeser `b`
///   2 tabel: bab lama i -> table[i] (di luar tabel = hilang)
pub fn remap_idx(kind: i32, a: i32, b: i32, table: &[i32], ch: i32) -> i32 {
    match kind {
        0 => {
            if ch == a {
                -1
            } else if ch > a {
                ch - 1
            } else {
                ch
            }
        }
        1 => {
            if ch > a {
                ch + b
            } else {
                ch
            }
        }
        2 => {
            if ch >= 0 && (ch as usize) < table.len() {
                table[ch as usize]
            } else {
                -1
            }
        }
        _ => ch,
    }
}

/// Petakan nomor bab semua penanda; penanda yang babnya hilang dibuang.
pub fn bm_remap(raw: &str, kind: i32, a: i32, b: i32, table: &[i32]) -> String {
    let rows: Vec<Bm> = bm_parse(raw)
        .into_iter()
        .filter_map(|m| {
            let n = remap_idx(kind, a, b, table, m.c);
            if n < 0 {
                None
            } else {
                Some(Bm { c: n, o: m.o, l: m.l })
            }
        })
        .collect();
    bm_encode(&rows)
}

/// Bab `cur` dipecah di posisi `off`: penanda di bab itu dengan posisi >= off pindah ke bab berikutnya.
pub fn bm_split(raw: &str, cur: i32, off: i32) -> String {
    let rows: Vec<Bm> = bm_parse(raw)
        .into_iter()
        .map(|m| if m.c == cur && m.o >= off { Bm { c: cur + 1, o: m.o - off, l: m.l } } else { m })
        .collect();
    bm_encode(&rows)
}

/// Bab dipecah di posisi `off`: (baris yang tetap, baris yang pindah ke bab berikutnya dengan posisi digeser).
/// Baris yang rusak dibuang; baris yang tetap dikembalikan apa adanya.
pub fn hl_split(raw: &str, off: i32) -> (String, String) {
    let mut keep: Vec<String> = Vec::new();
    let mut moved: Vec<String> = Vec::new();
    for ln in raw.split('\n') {
        if let Some((s, e, rest)) = split3(ln) {
            if s >= off {
                moved.push(format!("{}:{}:{}", s - off, e - off, rest));
            } else {
                keep.push(ln.to_string());
            }
        }
    }
    (keep.join("\n"), moved.join("\n"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hl_roundtrip_with_note() {
        let h = Hl { s: 3, e: 9, text: "a: b\nc".to_string(), note: "  satu\r\ndua ".to_string() };
        let line = hl_line(&h);
        assert_eq!(line, "3:9:a: b c\u{241F}satu\u{2424}dua");
        let back = hl_parse(&line);
        assert_eq!(back.len(), 1);
        assert_eq!(back[0].text, "a: b c");
        assert_eq!(back[0].note, "satu\ndua");
    }

    #[test]
    fn hl_skips_bad_lines() {
        let v = hl_parse("x:1:a\n1:2\n4:5:ok\n\n");
        assert_eq!(v.len(), 1);
        assert_eq!(v[0].s, 4);
    }

    #[test]
    fn bm_remap_rules() {
        let raw = "0:5:a\n1:6:b\n2:7:c";
        assert_eq!(bm_remap(raw, 0, 1, 0, &[]), "0:5:a\n1:7:c");
        assert_eq!(bm_remap(raw, 1, 0, 2, &[]), "0:5:a\n3:6:b\n4:7:c");
        assert_eq!(bm_remap(raw, 2, 0, 0, &[1, 0]), "1:5:a\n0:6:b");
    }

    #[test]
    fn splits() {
        assert_eq!(bm_split("2:10:x\n2:3:y\n1:50:z", 2, 5), "3:5:x\n2:3:y\n1:50:z");
        let (k, m) = hl_split("1:2:aa\n10:12:bb\n9:9", 5);
        assert_eq!(k, "1:2:aa");
        assert_eq!(m, "5:7:bb");
    }
}
