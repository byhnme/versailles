//! Pengunduh berkas dan video (termasuk HLS) yang bisa memakai DNS pilihan (lihat dns.rs).

use std::collections::HashMap;
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use url::Url;

#[derive(Default, Clone, Copy)]
struct Job {
    done: u64,
    total: u64,
    permille: u32,
    cancel: bool,
}

fn jobs() -> &'static Mutex<HashMap<i32, Job>> {
    static J: OnceLock<Mutex<HashMap<i32, Job>>> = OnceLock::new();
    J.get_or_init(Default::default)
}

fn update(id: i32, f: impl FnOnce(&mut Job)) -> Result<(), String> {
    let mut m = jobs().lock().map_err(|e| e.to_string())?;
    let j = m.entry(id).or_default();
    f(j);
    if j.cancel {
        return Err("dibatalkan".into());
    }
    Ok(())
}

/// "byte_selesai,byte_total,permil"
pub fn progress(id: i32) -> String {
    let j = jobs().lock().ok().and_then(|m| m.get(&id).copied()).unwrap_or_default();
    format!("{},{},{}", j.done, j.total, j.permille)
}

pub fn cancel(id: i32) {
    let _ = update(id, |j| j.cancel = true);
}

struct Client {
    agent: ureq::Agent,
    headers: Vec<(String, String)>,
}

impl Client {
    fn new(headers: &str, use_dns: bool) -> Client {
        let mut b = ureq::AgentBuilder::new().redirects(0).timeout_connect(Duration::from_secs(15)).timeout_read(Duration::from_secs(30));
        if use_dns {
            b = b.resolver(|netloc: &str| crate::dns::addrs(netloc));
        }
        let headers = headers.lines().filter_map(|l| l.split_once(": ")).map(|(a, b)| (a.to_string(), b.to_string())).collect();
        Client { agent: b.build(), headers }
    }

    fn call(&self, method: &str, url: &str, range: Option<&str>) -> Result<ureq::Response, ureq::Error> {
        let first = Url::parse(url).ok();
        let mut current = url.to_string();
        let mut hops = 0;
        loop {
            let same_host = Url::parse(&current).ok().map(|u| u.host_str().map(str::to_string))
                == first.as_ref().map(|u| u.host_str().map(str::to_string));
            let mut r = self.agent.request(method, &current).set("Accept-Encoding", "identity");
            for (k, v) in &self.headers {
                if same_host || !k.eq_ignore_ascii_case("cookie") {
                    r = r.set(k, v);
                }
            }
            if let Some(v) = range {
                r = r.set("Range", v);
            }
            let res = r.call()?;
            if !(300..400).contains(&res.status()) || hops >= 8 {
                return Ok(res);
            }
            let next = res.header("Location").and_then(|l| Url::parse(&current).ok()?.join(l).ok());
            match next {
                Some(u) => current = u.to_string(),
                None => return Ok(res),
            }
            hops += 1;
        }
    }

    fn bytes(&self, url: &str) -> Result<(Vec<u8>, String), String> {
        let mut last = String::new();
        for _ in 0..3 {
            match self.call("GET", url, None) {
                Ok(res) => {
                    let end = res.get_url().to_string();
                    let mut v = Vec::new();
                    match res.into_reader().take(128 << 20).read_to_end(&mut v) {
                        Ok(_) => return Ok((v, end)),
                        Err(e) => last = e.to_string(),
                    }
                }
                Err(e) => last = e.to_string(),
            }
        }
        Err(last)
    }
}

/// Ukuran berkas menurut server, 0 bila tidak diketahui. Bila HEAD ditolak, dicoba meminta satu byte.
pub fn size(url: &str, headers: &str, use_dns: bool) -> u64 {
    let c = Client::new(headers, use_dns);
    let head = c.call("HEAD", url, None).ok().and_then(|r| r.header("Content-Length")?.parse::<u64>().ok());
    if let Some(n) = head.filter(|&n| n > 0) {
        return n;
    }
    let part = c.call("GET", url, Some("bytes=0-0")).ok();
    part.and_then(|r| r.header("Content-Range")?.rsplit('/').next()?.parse().ok()).unwrap_or(0)
}

/// (lama detik, ukuran byte) untuk membedakan video utama dari iklan; 0 bila tidak diketahui.
pub fn probe(url: &str, headers: &str, use_dns: bool) -> (u64, u64) {
    if crate::media::kind(url) != "hls" {
        return (0, size(url, headers, use_dns));
    }
    let c = Client::new(headers, use_dns);
    let mut next = url.to_string();
    let mut bandwidth = 0u64;
    for _ in 0..3 {
        let Ok((body, end)) = c.bytes(&next) else { break };
        let text = String::from_utf8_lossy(&body);
        if text.contains("#EXT-X-STREAM-INF") {
            // varian terbaik, sama dengan yang nanti diunduh; ukurannya diperkirakan dari bandwidth
            bandwidth = text
                .lines()
                .filter(|l| l.starts_with("#EXT-X-STREAM-INF"))
                .filter_map(|l| attr(l, "BANDWIDTH")?.parse().ok())
                .max()
                .unwrap_or(0);
            let Ok(Playlist::Master(u)) = parse(&text, &end) else { break };
            next = u;
        } else {
            let s = seconds(&text);
            return (s, s * bandwidth / 8);
        }
    }
    (0, 0)
}

pub(crate) fn seconds(playlist: &str) -> u64 {
    playlist
        .lines()
        .filter_map(|l| l.trim().strip_prefix("#EXTINF:")?.split(',').next()?.parse::<f64>().ok())
        .sum::<f64>() as u64
}

/// Isi teks sebuah alamat (paling besar 2 MB); "" bila gagal.
pub fn text(url: &str, headers: &str, use_dns: bool) -> String {
    let c = Client::new(headers, use_dns);
    let Ok(res) = c.call("GET", url, None) else { return String::new() };
    let mut v = Vec::new();
    if res.into_reader().take(2 << 20).read_to_end(&mut v).is_err() {
        return String::new();
    }
    String::from_utf8_lossy(&v).into_owned()
}

/// Unduh [url] ke [dest]. Hasil: "file", "ts", atau "mp4" (dua terakhir dari HLS).
pub fn run(id: i32, url: &str, headers: &str, use_dns: bool, hls: bool, dest: &str) -> Result<String, String> {
    if let Ok(mut m) = jobs().lock() {
        m.entry(id).or_default();
    }
    let c = Client::new(headers, use_dns);
    let r = if hls { run_hls(&c, id, url, dest) } else { run_file(&c, id, url, dest) };
    if let Ok(mut m) = jobs().lock() {
        m.remove(&id);
    }
    r
}

/// Berkas biasa; melanjutkan bila [dest] sudah berisi sebagian dan server mendukung Range.
fn run_file(c: &Client, id: i32, url: &str, dest: &str) -> Result<String, String> {
    let have = std::fs::metadata(dest).map(|m| m.len()).unwrap_or(0);
    let range = (have > 0).then(|| format!("bytes={have}-"));
    let res = match c.call("GET", url, range.as_deref()) {
        Ok(r) => r,
        Err(ureq::Error::Status(416, _)) => {
            let _ = std::fs::remove_file(dest);
            return run_file(c, id, url, dest);
        }
        Err(e) => return Err(e.to_string()),
    };
    if res.content_type().contains("text/html") {
        return Err("server mengirim halaman web, bukan berkas".into());
    }
    let resume = res.status() == 206;
    let start = if resume { have } else { 0 };
    let total = res.header("Content-Length").and_then(|v| v.parse::<u64>().ok()).map(|n| n + start).unwrap_or(0);
    let mut out = if resume { OpenOptions::new().append(true).open(dest) } else { File::create(dest) }.map_err(|e| e.to_string())?;
    let mut r = res.into_reader();
    let mut buf = vec![0u8; 64 * 1024];
    let mut done = start;
    loop {
        let n = r.read(&mut buf).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n]).map_err(|e| e.to_string())?;
        done += n as u64;
        update(id, |j| {
            j.done = done;
            j.total = total;
            j.permille = if total > 0 { (done * 1000 / total) as u32 } else { 0 };
        })?;
    }
    if total > 0 && done < total {
        return Err("sambungan terputus; coba lagi untuk melanjutkan".into());
    }
    Ok("file".into())
}

fn attr<'a>(line: &'a str, key: &str) -> Option<&'a str> {
    let body = line.split_once(':')?.1;
    let mut rest = body;
    while let Some((k, v)) = rest.split_once('=') {
        let (val, next) = match v.strip_prefix('"') {
            Some(q) => q.split_once('"').map(|(a, b)| (a, b.trim_start_matches(',')))?,
            None => v.split_once(',').unwrap_or((v, "")),
        };
        if k.trim() == key {
            return Some(val);
        }
        rest = next;
    }
    None
}

#[derive(Debug, PartialEq)]
pub(crate) enum Playlist {
    Master(String),
    Media { init: Option<String>, parts: Vec<String> },
}

pub(crate) fn parse(text: &str, base: &str) -> Result<Playlist, String> {
    let base = Url::parse(base).map_err(|e| e.to_string())?;
    let join = |s: &str| base.join(s).map(|u| u.to_string()).map_err(|e| e.to_string());
    let lines: Vec<&str> = text.lines().map(str::trim).filter(|l| !l.is_empty()).collect();
    if !lines.first().is_some_and(|l| l.trim_start_matches('\u{feff}').starts_with("#EXTM3U")) {
        return Err("daftar putar HLS tidak dikenali".into());
    }
    if lines.iter().any(|l| l.starts_with("#EXT-X-STREAM-INF")) {
        if lines.iter().any(|l| l.starts_with("#EXT-X-MEDIA:") && l.contains("TYPE=AUDIO") && attr(l, "URI").is_some()) {
            return Err("video ini memisahkan suara dan gambar; belum didukung".into());
        }
        let mut best: Option<(u64, &str)> = None;
        for (i, l) in lines.iter().enumerate() {
            if l.starts_with("#EXT-X-STREAM-INF") {
                let bw = attr(l, "BANDWIDTH").and_then(|v| v.parse().ok()).unwrap_or(0);
                if let Some(u) = lines[i + 1..].iter().find(|x| !x.starts_with('#')) {
                    if best.is_none_or(|b| bw > b.0) {
                        best = Some((bw, u));
                    }
                }
            }
        }
        return Ok(Playlist::Master(join(best.ok_or("daftar putar kosong")?.1)?));
    }
    let (mut init, mut parts, mut ended) = (None, Vec::new(), false);
    for l in &lines {
        if l.starts_with("#EXT-X-KEY") && attr(l, "METHOD") != Some("NONE") {
            return Err("video terenkripsi; tidak bisa diunduh".into());
        } else if l.starts_with("#EXT-X-BYTERANGE") {
            return Err("format HLS byte-range belum didukung".into());
        } else if l.starts_with("#EXT-X-MAP") {
            init = Some(join(attr(l, "URI").ok_or("EXT-X-MAP tanpa URI")?)?);
        } else if l.starts_with("#EXT-X-ENDLIST") {
            ended = true;
        } else if !l.starts_with('#') {
            parts.push(join(l)?);
        }
    }
    if !ended {
        return Err("siaran langsung tidak bisa diunduh".into());
    }
    if parts.is_empty() {
        return Err("daftar putar kosong".into());
    }
    Ok(Playlist::Media { init, parts })
}

fn run_hls(c: &Client, id: i32, url: &str, dest: &str) -> Result<String, String> {
    let mut next = url.to_string();
    for _ in 0..3 {
        let (body, end) = c.bytes(&next)?;
        match parse(&String::from_utf8_lossy(&body), &end)? {
            Playlist::Master(u) => next = u,
            Playlist::Media { init, parts } => {
                let ext = if init.is_some() { "mp4" } else { "ts" };
                let all: Vec<&String> = init.iter().chain(parts.iter()).collect();
                let mark = format!("{dest}.seg");
                let (from, mut done) = std::fs::read_to_string(&mark)
                    .ok()
                    .and_then(|s| {
                        let (a, b) = s.split_once(',')?;
                        Some((a.parse::<usize>().ok()?, b.parse::<u64>().ok()?))
                    })
                    .filter(|&(i, n)| i <= all.len() && std::fs::metadata(dest).is_ok_and(|m| m.len() >= n))
                    .unwrap_or((0, 0));
                let mut out = OpenOptions::new().create(true).write(true).truncate(false).open(dest).map_err(|e| e.to_string())?;
                out.set_len(done).map_err(|e| e.to_string())?;
                out.seek(SeekFrom::End(0)).map_err(|e| e.to_string())?;
                for (i, p) in all.iter().enumerate().skip(from) {
                    update(id, |_| {})?;
                    let (data, _) = c.bytes(p)?;
                    out.write_all(&data).map_err(|e| e.to_string())?;
                    done += data.len() as u64;
                    std::fs::write(&mark, format!("{},{done}", i + 1)).map_err(|e| e.to_string())?;
                    update(id, |j| {
                        j.done = done;
                        j.permille = ((i + 1) * 1000 / all.len()) as u32;
                    })?;
                }
                let _ = std::fs::remove_file(&mark);
                return Ok(ext.into());
            }
        }
    }
    Err("daftar putar terlalu berlapis".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hls() {
        let m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"a,b\"\nlo.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=9\nhi.m3u8\n";
        assert_eq!(parse(m, "https://a.id/v/x.m3u8").unwrap(), Playlist::Master("https://a.id/v/hi.m3u8".into()));
        let s = "#EXTM3U\n#EXTINF:4,\n/s0.ts\n#EXT-X-ENDLIST\n";
        assert_eq!(parse(s, "https://a.id/v/x.m3u8").unwrap(), Playlist::Media { init: None, parts: vec!["https://a.id/s0.ts".into()] });
        assert!(parse("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n", "https://a.id/").is_err());
    }
}
