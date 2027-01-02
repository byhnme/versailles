//! Susunan bilah/menu ("id:posisi,...") dan nama berkas gambar.
pub fn arrange(saved: &str, default: &str) -> String {
    let mut out: Vec<(&str, &str)> = Vec::new();
    for item in saved.split(',').chain(default.split(',')) {
        let Some((id, pos)) = item.rsplit_once(':') else { continue };
        if !out.iter().any(|x| x.0 == id) {
            out.push((id, pos));
        }
    }
    for x in out.iter_mut() {
        // kolom alamat tetap di bawah; tombol menu tidak boleh hilang
        if x.0 == "url" || (x.0 == "more" && x.1 == "0") {
            x.1 = "2";
        }
    }
    out.iter().map(|(i, p)| format!("{i}:{p}")).collect::<Vec<_>>().join(",")
}

/// Isi slot ikon yang terlihat dengan urutan baru; yang sedang tidak tampil tetap di tempatnya.
pub fn reorder(saved: &str, visible: &str) -> String {
    let mut next = visible.split(',').filter(|s| !s.is_empty()).peekable();
    let mut out: Vec<String> = Vec::new();
    for item in saved.split(',') {
        let Some((id, pos)) = item.rsplit_once(':') else { continue };
        if visible.split(',').any(|v| v == id) {
            if let Some(n) = next.next() {
                out.push(format!("{n}:1"));
            }
        } else {
            out.push(format!("{id}:{pos}"));
        }
    }
    out.extend(next.map(|n| format!("{n}:1")));
    out.join(",")
}

/// Pindahkan `from` ke tempat `to`; bila `to` kosong, taruh di ujung baris `row`.
pub fn move_item(spec: &str, from: &str, to: &str, row: &str) -> String {
    let mut v: Vec<(&str, &str)> = spec.split(',').filter_map(|i| i.rsplit_once(':')).collect();
    let Some(a) = v.iter().position(|x| x.0 == from) else { return spec.to_string() };
    let target = v.iter().position(|x| x.0 == to);
    let pos = target.map_or(row, |t| v[t].1);
    let item = v.remove(a);
    let at = target.map_or(v.len(), |t| t.min(v.len()));
    v.insert(at, (item.0, if pos.is_empty() { item.1 } else { pos }));
    v.iter().map(|(i, p)| format!("{i}:{p}")).collect::<Vec<_>>().join(",")
}

pub fn image_name(url: &str, n: u32) -> String {
    let path = url.split(['?', '#']).next().unwrap_or("");
    let ext = path.rsplit_once('.').map(|x| x.1.to_ascii_lowercase()).unwrap_or_default();
    let ext = match ext.as_str() {
        "png" | "gif" | "webp" | "svg" | "avif" | "jpeg" => ext.as_str(),
        _ => "jpg",
    };
    format!("gambar-{n:03}.{ext}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn arranges_and_names() {
        assert_eq!(move_item("a:1,b:2,c:2", "a", "c", ""), "b:2,c:2,a:2");
        assert_eq!(move_item("a:1,b:2", "b", "", "1"), "a:1,b:1");
        assert_eq!(reorder("a:1,x:0,b:1", "b,a"), "b:1,x:0,a:1");
        assert_eq!(reorder("", "b,a"), "b:1,a:1");
        assert_eq!(arrange("more:0,a:1", "a:2,url:1,more:2"), "more:2,a:1,url:2");
        assert_eq!(image_name("https://x.id/a.PNG?w=1", 7), "gambar-007.png");
        assert_eq!(image_name("https://x.id/img", 1), "gambar-001.jpg");
    }
}
