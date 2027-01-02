//! "Nama · Lisensi" sebuah paket ikon dari jawaban API /collections Iconify.
pub fn line(json: &str, prefix: &str) -> String {
    let v: serde_json::Value = serde_json::from_str(json).unwrap_or_default();
    let p = &v[prefix];
    match (p["name"].as_str(), p["license"]["title"].as_str()) {
        (Some(n), Some(l)) => format!("{n} · {l}"),
        _ => String::new(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_name_and_license() {
        let j = r#"{"ph":{"name":"Phosphor","license":{"title":"MIT"}}}"#;
        assert_eq!(line(j, "ph"), "Phosphor · MIT");
        assert_eq!(line(j, "x"), "");
        assert_eq!(line("rusak", "ph"), "");
    }
}
