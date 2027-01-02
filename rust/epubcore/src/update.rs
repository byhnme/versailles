//! Pemeriksa versi baru dari GitHub Releases. Catatan rilis (ditulis CI) memuat "versionName: x" dan "versionCode: n".

use std::io::Read;
use std::time::Duration;

fn field<'a>(body: &'a str, key: &str) -> Option<&'a str> {
    body.lines().find_map(|l| l.trim().strip_prefix(key)?.strip_prefix(':').map(str::trim))
}

/// Hanya "pemilik/repo" dengan karakter yang dipakai GitHub.
fn valid_repo(repo: &str) -> bool {
    let ok = |s: &str| !s.is_empty() && s != "." && s != ".." && s.chars().all(|c| c.is_ascii_alphanumeric() || "-_.".contains(c));
    matches!(repo.split_once('/'), Some((a, b)) if ok(a) && ok(b))
}

/// Ubah balasan API rilis menjadi JSON ringkas untuk Kotlin.
pub fn parse(json: &str, repo: &str, current: i64) -> Result<String, String> {
    let v: serde_json::Value = serde_json::from_str(json).map_err(|e| e.to_string())?;
    let body = v["body"].as_str().unwrap_or("");
    let code: i64 = field(body, "versionCode").and_then(|s| s.parse().ok()).ok_or("rilis tanpa versionCode")?;
    // rilis tanpa berkas APK (mis. masih diunggah) belum dianggap pembaruan
    let apk = v["assets"]
        .as_array()
        .and_then(|a| a.iter().find(|x| x["name"].as_str().map_or(false, |n| n.ends_with(".apk"))))
        .and_then(|x| x["browser_download_url"].as_str())
        .filter(|u| valid_apk(u, repo))
        .unwrap_or("");
    let prefix = format!("https://github.com/{}/releases/", repo);
    let url = v["html_url"].as_str().filter(|u| u.starts_with(&prefix)).ok_or("tautan rilis tidak dikenal")?;
    Ok(serde_json::json!({
        "newer": !apk.is_empty() && code > current,
        "apk": apk,
        "code": code,
        "name": field(body, "versionName").unwrap_or(""),
        "url": url,
    })
    .to_string())
}

fn valid_apk(url: &str, repo: &str) -> bool {
    url.starts_with(&format!("https://github.com/{}/releases/download/", repo)) && url.ends_with(".apk")
}

/// Unduh APK rilis ke [dest]. Berkas baru muncul di [dest] hanya bila unduhannya utuh.
pub fn download(url: &str, repo: &str, dest: &str) -> Result<String, String> {
    const MAX: u64 = 300 * 1024 * 1024;
    if !valid_repo(repo) || !valid_apk(url, repo) {
        return Err("tautan APK tidak dikenal".into());
    }
    let res = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(15))
        .timeout_read(Duration::from_secs(30))
        .https_only(true)
        .build()
        .get(url)
        .set("User-Agent", "Versailles-updater")
        .call()
        .map_err(|e| e.to_string())?;
    let size: Option<u64> = res.header("Content-Length").and_then(|s| s.parse().ok());
    let part = format!("{}.part", dest);
    let mut file = std::fs::File::create(&part).map_err(|e| e.to_string())?;
    let got = std::io::copy(&mut res.into_reader().take(MAX), &mut file).map_err(|e| e.to_string())?;
    if got == 0 || got >= MAX || size.map_or(false, |s| s != got) {
        let _ = std::fs::remove_file(&part);
        return Err("unduhan tidak lengkap".into());
    }
    std::fs::rename(&part, dest).map_err(|e| e.to_string())?;
    Ok("ok".into())
}

pub fn check(repo: &str, current: i64) -> Result<String, String> {
    if !valid_repo(repo) {
        return Err("repo pembaruan belum diatur".into());
    }
    let text = ureq::AgentBuilder::new()
        .timeout(Duration::from_secs(15))
        .build()
        .get(&format!("https://api.github.com/repos/{}/releases/latest", repo))
        .set("User-Agent", "Versailles-updater")
        .set("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| e.to_string())?
        .into_string()
        .map_err(|e| e.to_string())?;
    parse(&text, repo, current)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(body: &str, asset: &str, url: &str) -> String {
        let dl = format!("https://github.com/a/b/releases/download/latest/{}", asset);
        serde_json::json!({ "body": body, "html_url": url, "assets": [{ "name": asset, "browser_download_url": dl }] }).to_string()
    }
    const URL: &str = "https://github.com/a/b/releases/tag/latest";

    #[test]
    fn newer_only_when_code_is_higher() {
        let r = release("versionName: 1.14.0\r\nversionCode: 40\r\nBuild abc", "Versailles.apk", URL);
        assert!(parse(&r, "a/b", 39).unwrap().contains("\"newer\":true"));
        assert!(parse(&r, "a/b", 40).unwrap().contains("\"newer\":false"));
    }

    #[test]
    fn apk_only_from_own_release() {
        assert!(valid_apk("https://github.com/a/b/releases/download/latest/x.apk", "a/b"));
        assert!(!valid_apk("https://github.com/c/d/releases/download/latest/x.apk", "a/b"));
        assert!(!valid_apk("http://github.com/a/b/releases/download/latest/x.apk", "a/b"));
    }

    #[test]
    fn rejects_bad_release() {
        assert!(parse(&release("Build abc", "Versailles.apk", URL), "a/b", 1).is_err());
        assert!(parse(&release("versionCode: 9", "x.apk", "https://evil.example/x"), "a/b", 1).is_err());
        assert!(parse(&release("versionCode: 9", "notes.txt", URL), "a/b", 1).unwrap().contains("\"newer\":false"));
        assert!(!valid_repo("a/../b") && !valid_repo("") && valid_repo("byhnme/versailles"));
    }
}
