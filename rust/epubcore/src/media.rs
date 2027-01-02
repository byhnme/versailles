//! Mengenali alamat video dari permintaan jaringan halaman.

/// Jenis video dari ekstensi jalur: "hls", "dash", "file", atau "" (bukan video).
/// Potongan siaran (.ts, .m4s) sengaja diabaikan.
pub fn kind(url: &str) -> &'static str {
    if !url.starts_with("http") {
        return "";
    }
    let path = url.split(['?', '#']).next().unwrap_or("").to_ascii_lowercase();
    match path.rsplit('.').next().unwrap_or("") {
        "m3u8" => "hls",
        "mpd" => "dash",
        "mp4" | "webm" | "mkv" | "m4v" | "mov" => "file",
        _ => "",
    }
}

/// Untuk pemutar yang tidak memberi alamat (blob atau iframe): tebak video utama dari daftar tangkapan
/// (satu alamat per baris, urut waktu). Daftar putar "master" terbaru didahulukan, lalu HLS, DASH, berkas.
pub fn pick(list: &str) -> String {
    let urls: Vec<&str> = list.lines().collect();
    let last = |f: &dyn Fn(&str) -> bool| urls.iter().rev().find(|u| f(u)).copied();
    last(&|u| kind(u) == "hls" && u.contains("master"))
        .or_else(|| last(&|u| kind(u) == "hls"))
        .or_else(|| last(&|u| kind(u) == "dash"))
        .or_else(|| last(&|u| kind(u) == "file"))
        .unwrap_or("")
        .to_string()
}

/// Alamat yang hampir pasti iklan.
pub fn is_ad(url: &str) -> bool {
    let u = url.to_ascii_lowercase();
    ["doubleclick", "googlesyndication", "/vast", "vast.", "preroll", "midroll", "/ads/", "/ad/", "adserver", "exoclick", "trafficjunky", "popads", "/banner"]
        .iter()
        .any(|k| u.contains(k))
}

/// Urutan kandidat video. Masukan: [[detik, byte, iklan, sedang_diputar], ...]; keluaran: indeks, terbaik dulu.
/// Bukan iklan didahulukan, lalu yang paling panjang, lalu yang sedang diputar.
pub fn rank(input: &str) -> Result<String, String> {
    let c: Vec<(u64, u64, bool, bool)> = serde_json::from_str(input).map_err(|e| e.to_string())?;
    let mut order: Vec<usize> = (0..c.len()).collect();
    order.sort_by_key(|&i| {
        let (secs, bytes, ad, playing) = c[i];
        // berkas tanpa durasi: lamanya diperkirakan dari ukuran (kira-kira 2 Mbps)
        let score = if secs > 0 { secs } else { bytes / 250_000 };
        (ad, std::cmp::Reverse(score), !playing)
    });
    serde_json::to_string(&order).map_err(|e| e.to_string())
}

/// "video", "image", atau "" (bacaan dan berkas lain). `.ts` bertipe teks adalah kode, bukan video.
pub fn file_class(name: &str, mime: &str) -> &'static str {
    let ext = name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default();
    if ext == "ts" && (mime.starts_with("text/") || mime.contains("typescript")) {
        return "";
    }
    if mime.starts_with("video/") {
        return "video";
    }
    match ext.as_str() {
        "mp4" | "mkv" | "webm" | "m4v" | "mov" | "3gp" | "ts" | "avi" | "flv" => "video",
        "png" | "jpg" | "jpeg" | "gif" | "webp" | "bmp" | "heic" | "svg" => "image",
        _ => "",
    }
}

#[cfg(test)]
mod rank_tests {
    use super::{file_class, rank};

    #[test]
    fn main_video_first_ads_last() {
        let c = "[[900,0,true,true],[30,0,false,true],[1200,0,false,false],[0,500000000,false,false]]";
        assert_eq!(rank(c).unwrap(), "[3,2,1,0]");
    }

    #[test]
    fn classes() {
        assert_eq!(file_class("a.MP4", ""), "video");
        assert_eq!(file_class("a.ts", "text/plain"), "");
        assert_eq!(file_class("foto.jpg", "image/jpeg"), "image");
        assert_eq!(file_class("buku.epub", "application/epub+zip"), "");
    }
}

#[cfg(test)]
mod tests {
    use super::kind;

    #[test]
    fn kinds() {
        assert_eq!(kind("https://a.id/v/index.M3U8?t=1"), "hls");
        assert_eq!(kind("https://a.id/x.mp4"), "file");
        assert_eq!(kind("https://a.id/seg1.ts"), "");
        assert_eq!(kind("blob:https://a.id/x.mp4"), "");
    }
}
