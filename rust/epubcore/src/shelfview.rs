//! Saringan dan urutan rak buku.

use serde::Deserialize;

/// (nama, tag, ada di koleksi terpilih, tanggal, ukuran)
type Book = (String, Vec<String>, bool, i64, i64);

#[derive(Deserialize)]
struct Query {
    q: String,
    tag: String,
    /// 0 = nama, 1 = tanggal, 2 = ukuran, 3 = terakhir dibuka (urutan asli)
    sort: u8,
    asc: bool,
    books: Vec<Book>,
}

/// Indeks buku yang lolos saringan, sudah terurut.
pub fn view(input: &str) -> Result<String, String> {
    let v: Query = serde_json::from_str(input).map_err(|e| e.to_string())?;
    let q = v.q.to_lowercase();
    let mut out: Vec<usize> = (0..v.books.len())
        .filter(|&i| {
            let (name, tags, in_col, ..) = &v.books[i];
            *in_col && name.to_lowercase().contains(&q) && (v.tag.is_empty() || tags.contains(&v.tag))
        })
        .collect();
    if v.sort != 3 {
        out.sort_by(|&a, &b| {
            let (x, y) = (&v.books[a], &v.books[b]);
            let o = match v.sort {
                1 => x.3.cmp(&y.3),
                2 => x.4.cmp(&y.4),
                _ => x.0.to_lowercase().cmp(&y.0.to_lowercase()),
            };
            if v.asc { o } else { o.reverse() }
        });
    }
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::view;

    #[test]
    fn filter_and_sort() {
        let q = r#"{"q":"a","tag":"","sort":2,"asc":false,"books":[["Ana",[],true,0,1],["Budi",[],true,0,9],["Cinta",[],false,0,5],["Dara",[],true,0,7]]}"#;
        assert_eq!(view(q).unwrap(), "[3,0]");
    }
}
