//! Membaca jawaban CSS API Google Fonts: blok @font-face pertama.

use regex::Regex;
use serde_json::json;

fn first<'a>(pattern: &str, s: &'a str) -> Option<&'a str> {
    Regex::new(pattern).ok()?.captures(s)?.get(1).map(|m| m.as_str())
}

/// {"italic","weight","url","family"}; kosong bila tidak ada blok @font-face. url/family kosong bila tidak tertulis.
pub fn parse(css: &str) -> String {
    let Some(block) = first(r"@font-face\s*\{([^}]*)\}", css) else {
        return String::new();
    };
    let italic = Regex::new(r"(?i)font-style\s*:\s*italic").map(|r| r.is_match(block)).unwrap_or(false);
    let weight: u32 = first(r"font-weight\s*:\s*([0-9]+)", block).and_then(|w| w.parse().ok()).unwrap_or(400);
    let url = first(r"url\((https?://[^)\s]+)\)", block).unwrap_or("");
    let family = first(r#"font-family\s*:\s*['"]?([^;'"]+)"#, block).unwrap_or("").trim();
    json!({ "italic": italic, "weight": weight, "url": url, "family": family }).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn reads_first_font_face() {
        let css = "@font-face {\n  font-family: 'Open Sans';\n  font-style: italic;\n  font-weight: 700;\n  src: url(https://fonts.gstatic.com/a.ttf) format('truetype');\n}\n";
        let v: Value = serde_json::from_str(&parse(css)).unwrap();
        assert_eq!(v["family"], "Open Sans");
        assert_eq!(v["italic"], true);
        assert_eq!(v["weight"], 700);
        assert_eq!(v["url"], "https://fonts.gstatic.com/a.ttf");
        assert_eq!(parse("body{}"), "");
    }
}
