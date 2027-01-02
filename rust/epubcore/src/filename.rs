//! Nama file baru untuk fitur "Ganti nama" (beranda: rak buku dan isi folder favorit).
//! Kotlin hanya memanggil SAF (DocumentsContract.renameDocument); semua aturan nama ada di sini:
//! karakter terlarang diganti, spasi/titik di ujung dibuang, ekstensi lama dipertahankan
//! (pengguna cukup mengetik nama tanpa ekstensi), dan panjang dibatasi 255 byte.

const BAD: [char; 9] = ['/', '\\', ':', '*', '?', '"', '<', '>', '|'];
const MAX_BYTES: usize = 255;

/// Ekstensi nama lama (tanpa titik) bila wajar: 1-8 huruf/angka ASCII dan bukan berkas titik (".nomedia").
fn ext_of(old: &str) -> Option<&str> {
    let i = old.rfind('.')?;
    let e = &old[i + 1..];
    if i > 0 && !e.is_empty() && e.len() <= 8 && e.chars().all(|c| c.is_ascii_alphanumeric()) {
        Some(e)
    } else {
        None
    }
}

fn empty_err() -> String {
    "Nama tidak boleh kosong".to_string()
}

/// Nama berkas akhir dari isian pengguna [input] untuk berkas bernama [old].
pub fn rename_target(old: &str, input: &str) -> Result<String, String> {
    let cleaned: String = input
        .chars()
        .map(|c| {
            if BAD.contains(&c) {
                '-'
            } else if c.is_control() {
                ' '
            } else {
                c
            }
        })
        .collect();
    let base = cleaned
        .trim()
        .trim_end_matches(|c: char| c == '.' || c.is_whitespace())
        .to_string();
    if base.is_empty() {
        return Err(empty_err());
    }

    let (mut stem, suffix) = match ext_of(old) {
        Some(e) => {
            let dot_e = format!(".{}", e);
            if base.eq_ignore_ascii_case(&dot_e) {
                return Err(empty_err());
            }
            let cut = base.len().saturating_sub(dot_e.len());
            if base.len() > dot_e.len()
                && base.is_char_boundary(cut)
                && base[cut..].eq_ignore_ascii_case(&dot_e)
            {
                // pengguna sudah mengetik ekstensinya: pakai persis seperti yang diketik
                (base[..cut].to_string(), base[cut..].to_string())
            } else {
                (base.clone(), dot_e)
            }
        }
        None => (base.clone(), String::new()),
    };

    stem = stem.trim_end().to_string();
    while !stem.is_empty() && stem.len() + suffix.len() > MAX_BYTES {
        stem.pop();
    }
    let stem = stem.trim_end().to_string();
    if stem.is_empty() {
        return Err(empty_err());
    }
    Ok(format!("{}{}", stem, suffix))
}

/// Nama berkas unduhan dari judul (tanpa ekstensi): garis miring jadi "-", karakter terlarang lain dan spasi beruntun jadi satu spasi, maksimal 80 karakter.
pub fn safe_title(title: &str, fallback: &str) -> String {
    let spaced: String = title
        .chars()
        .map(|c| match c {
            '/' | '\\' => '-',
            c if BAD.contains(&c) || c.is_control() => ' ',
            c => c,
        })
        .collect();
    let joined = spaced.split_whitespace().collect::<Vec<_>>().join(" ");
    let cut: String = joined.chars().take(80).collect();
    let cut = cut.trim_end();
    if cut.is_empty() {
        fallback.to_string()
    } else {
        cut.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_extension() {
        assert_eq!(rename_target("Cerita.epub", "Judul Baru").unwrap(), "Judul Baru.epub");
        assert_eq!(rename_target("Cerita.epub", "Judul.epub").unwrap(), "Judul.epub");
        assert_eq!(rename_target("Cerita.epub", "Judul.EPUB").unwrap(), "Judul.EPUB");
        assert_eq!(rename_target("Cerita.epub", "Judul.v2").unwrap(), "Judul.v2.epub");
    }

    #[test]
    fn cleans_bad_chars_and_edges() {
        assert_eq!(rename_target("a.epub", "  Bab 1: Awal  ").unwrap(), "Bab 1- Awal.epub");
        assert_eq!(rename_target("a.epub", "x/y").unwrap(), "x-y.epub");
        assert_eq!(rename_target("a.epub", "Judul . ").unwrap(), "Judul.epub");
    }

    #[test]
    fn rejects_empty() {
        assert!(rename_target("a.epub", "   ").is_err());
        assert!(rename_target("a.epub", ".epub").is_err());
        assert!(rename_target("a.epub", "...").is_err());
    }

    #[test]
    fn no_extension_in_old_name() {
        assert_eq!(rename_target("catatan", "baru").unwrap(), "baru");
        assert_eq!(rename_target(".nomedia", "x").unwrap(), "x");
    }

    #[test]
    fn download_title() {
        assert_eq!(safe_title(" A: B / C\n", "buku"), "A B - C");
        assert_eq!(safe_title("Tria (A.S.A/G.F.)", "buku"), "Tria (A.S.A-G.F.)");
        assert_eq!(safe_title("???", "buku"), "buku");
    }

    #[test]
    fn limits_length() {
        let long = "é".repeat(300);
        let r = rename_target("a.epub", &long).unwrap();
        assert!(r.len() <= 255);
        assert!(r.ends_with(".epub"));
    }
}
