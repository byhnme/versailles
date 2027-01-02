//! DNS pilihan untuk browser: proxy HTTP kecil di 127.0.0.1 yang mencari alamat lewat DNS-over-HTTPS (DoH).
//! WebView (dan pemutar video) diarahkan ke proxy ini; HTTPS hanya diteruskan sebagai terowongan (isi tidak dibaca).

use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream, ToSocketAddrs};
use std::sync::{Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

struct State {
    server: String,
    port: u16,
    cache: HashMap<String, (Instant, Vec<IpAddr>)>,
}

fn state() -> &'static Mutex<State> {
    static S: OnceLock<Mutex<State>> = OnceLock::new();
    S.get_or_init(|| Mutex::new(State { server: String::new(), port: 0, cache: HashMap::new() }))
}

fn agent() -> &'static ureq::Agent {
    static A: OnceLock<ureq::Agent> = OnceLock::new();
    A.get_or_init(|| ureq::AgentBuilder::new().timeout(Duration::from_secs(6)).build())
}

/// Pakai server DoH [url] (https://...). Mengembalikan port proxy lokal, atau 0 bila gagal.
pub fn start(url: &str) -> u16 {
    if !url.starts_with("https://") {
        return 0;
    }
    let Ok(mut s) = state().lock() else { return 0 };
    if s.server != url {
        s.server = url.to_string();
        s.cache.clear();
    }
    if s.port == 0 {
        let Ok(l) = TcpListener::bind("127.0.0.1:0") else { return 0 };
        let Ok(a) = l.local_addr() else { return 0 };
        s.port = a.port();
        thread::spawn(move || {
            for c in l.incoming().flatten() {
                let _ = thread::Builder::new().stack_size(256 * 1024).spawn(move || {
                    let _ = serve(c);
                });
            }
        });
    }
    s.port
}

pub(crate) fn build_query(host: &str, qtype: u16) -> Option<Vec<u8>> {
    let mut q = vec![0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in host.trim_end_matches('.').split('.') {
        if label.is_empty() || label.len() > 63 {
            return None;
        }
        q.push(label.len() as u8);
        q.extend_from_slice(label.as_bytes());
    }
    q.push(0);
    q.extend_from_slice(&qtype.to_be_bytes());
    q.extend_from_slice(&[0, 1]);
    Some(q)
}

fn skip_name(m: &[u8], mut i: usize) -> Option<usize> {
    loop {
        let n = *m.get(i)? as usize;
        if n == 0 {
            return Some(i + 1);
        }
        if n & 0xC0 == 0xC0 {
            return Some(i + 2);
        }
        i += n + 1;
    }
}

/// Alamat A/AAAA dari jawaban DNS, beserta TTL terkecilnya (detik).
pub(crate) fn parse_answer(m: &[u8]) -> Option<(Vec<IpAddr>, u32)> {
    let u16at = |i: usize| Some(u16::from_be_bytes([*m.get(i)?, *m.get(i + 1)?]));
    let (qd, an) = (u16at(4)?, u16at(6)?);
    let mut i = 12;
    for _ in 0..qd {
        i = skip_name(m, i)? + 4;
    }
    let (mut out, mut ttl) = (Vec::new(), 3600u32);
    for _ in 0..an {
        i = skip_name(m, i)?;
        let typ = u16at(i)?;
        let t = u32::from_be_bytes(m.get(i + 4..i + 8)?.try_into().ok()?);
        let len = u16at(i + 8)? as usize;
        let data = m.get(i + 10..i + 10 + len)?;
        if typ == 1 && len == 4 {
            out.push(IpAddr::V4(Ipv4Addr::new(data[0], data[1], data[2], data[3])));
            ttl = ttl.min(t);
        } else if typ == 28 && len == 16 {
            let b: [u8; 16] = data.try_into().ok()?;
            out.push(IpAddr::V6(Ipv6Addr::from(b)));
            ttl = ttl.min(t);
        }
        i += 10 + len;
    }
    Some((out, ttl))
}

fn resolve(host: &str) -> Option<Vec<IpAddr>> {
    if let Ok(ip) = host.parse::<IpAddr>() {
        return Some(vec![ip]);
    }
    if host == "localhost" {
        return Some((host, 0).to_socket_addrs().ok()?.map(|a| a.ip()).collect());
    }
    let server = {
        let s = state().lock().ok()?;
        if let Some((until, ips)) = s.cache.get(host) {
            if *until > Instant::now() {
                return Some(ips.clone());
            }
        }
        s.server.clone()
    };
    // sengaja tidak jatuh ke DNS bawaan bila DoH gagal, supaya alamat tidak bocor ke penyedia internet
    for qtype in [1u16, 28] {
        let q = build_query(host, qtype)?;
        let send = || {
            agent()
                .post(&server)
                .set("content-type", "application/dns-message")
                .set("accept", "application/dns-message")
                .send_bytes(&q)
        };
        // sambungan lama ke server DoH bisa sudah putus setelah aplikasi lama di latar: coba sekali lagi
        let res = send().or_else(|_| send()).ok()?;
        let mut body = Vec::new();
        res.into_reader().take(65535).read_to_end(&mut body).ok()?;
        let (ips, ttl) = parse_answer(&body)?;
        if !ips.is_empty() {
            let mut s = state().lock().ok()?;
            if s.cache.len() > 2000 {
                s.cache.clear();
            }
            s.cache.insert(host.to_string(), (Instant::now() + Duration::from_secs(ttl.max(60) as u64), ips.clone()));
            return Some(ips);
        }
    }
    None
}

/// Uji server DoH yang sedang dipilih (tanpa cache). "" bila berhasil, selain itu pesan kesalahannya.
pub fn test() -> String {
    let Ok(server) = state().lock().map(|s| s.server.clone()) else { return "kesalahan internal".into() };
    let Some(q) = build_query("example.com", 1) else { return "kesalahan internal".into() };
    let res = agent().post(&server).set("content-type", "application/dns-message").set("accept", "application/dns-message").send_bytes(&q);
    match res {
        Ok(r) => {
            let mut body = Vec::new();
            match r.into_reader().take(65535).read_to_end(&mut body) {
                Ok(_) if parse_answer(&body).is_some_and(|a| !a.0.is_empty()) => String::new(),
                _ => "jawaban server tidak dikenali".into(),
            }
        }
        Err(e) => e.to_string(),
    }
}

/// Alamat untuk pengunduh (netloc = "host:port").
pub fn addrs(netloc: &str) -> std::io::Result<Vec<SocketAddr>> {
    split_host(netloc, 443)
        .and_then(|(h, p)| Some(resolve(&h)?.into_iter().map(|ip| SocketAddr::new(ip, p)).collect()))
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::NotFound, "DNS gagal"))
}

/// "host:port", "[v6]:port", atau "host" (memakai [default]).
pub(crate) fn split_host(a: &str, default: u16) -> Option<(String, u16)> {
    if let Some(r) = a.strip_prefix('[') {
        let (h, rest) = r.split_once(']')?;
        let p = rest.strip_prefix(':').and_then(|p| p.parse().ok()).unwrap_or(default);
        return Some((h.to_string(), p));
    }
    match a.rsplit_once(':') {
        Some((h, p)) => Some((h.to_string(), p.parse().ok()?)),
        None => Some((a.to_string(), default)),
    }
}

fn connect(host: &str, port: u16) -> Option<TcpStream> {
    resolve(host)?
        .into_iter()
        .take(4)
        .find_map(|ip| TcpStream::connect_timeout(&SocketAddr::new(ip, port), Duration::from_secs(8)).ok())
}

fn serve(mut client: TcpStream) -> std::io::Result<()> {
    let mut buf = Vec::new();
    let mut chunk = [0u8; 4096];
    let end = loop {
        let n = client.read(&mut chunk)?;
        if n == 0 || buf.len() > 65536 {
            return Ok(());
        }
        buf.extend_from_slice(&chunk[..n]);
        if let Some(p) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break p + 4;
        }
    };
    let head = String::from_utf8_lossy(&buf[..end]).into_owned();
    let mut lines = head.split("\r\n");
    let mut first = lines.next().unwrap_or("").split(' ');
    let (method, target, version) = (first.next().unwrap_or(""), first.next().unwrap_or(""), first.next().unwrap_or("HTTP/1.1"));
    const BAD: &[u8] = b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";

    let server = if method.eq_ignore_ascii_case("CONNECT") {
        let Some(mut server) = split_host(target, 443).and_then(|(h, p)| connect(&h, p)) else {
            return client.write_all(BAD);
        };
        client.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")?;
        server.write_all(&buf[end..])?;
        server
    } else {
        let Some(rest) = target.strip_prefix("http://") else { return client.write_all(BAD) };
        let (auth, path) = match rest.find('/') {
            Some(i) => (&rest[..i], &rest[i..]),
            None => (rest, "/"),
        };
        let Some(mut server) = split_host(auth, 80).and_then(|(h, p)| connect(&h, p)) else {
            return client.write_all(BAD);
        };
        let upgrade = head.to_ascii_lowercase().contains("\r\nupgrade:");
        let mut out = format!("{method} {path} {version}\r\n");
        for l in lines.filter(|l| !l.is_empty()) {
            let low = l.to_ascii_lowercase();
            if low.starts_with("proxy-") || (!upgrade && low.starts_with("connection:")) {
                continue;
            }
            out.push_str(l);
            out.push_str("\r\n");
        }
        if !upgrade {
            out.push_str("Connection: close\r\n");
        }
        out.push_str("\r\n");
        server.write_all(out.as_bytes())?;
        server.write_all(&buf[end..])?;
        server
    };
    tunnel(client, server)
}

fn tunnel(mut a: TcpStream, mut b: TcpStream) -> std::io::Result<()> {
    let (mut a2, mut b2) = (a.try_clone()?, b.try_clone()?);
    let up = thread::Builder::new().stack_size(256 * 1024).spawn(move || {
        let _ = std::io::copy(&mut a2, &mut b2);
        let _ = b2.shutdown(Shutdown::Write);
    })?;
    let _ = std::io::copy(&mut b, &mut a);
    let _ = a.shutdown(Shutdown::Both);
    let _ = up.join();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn query_and_answer() {
        let mut m = build_query("a.id", 1).unwrap();
        m[7] = 1; // satu jawaban
        m.extend_from_slice(&[0xC0, 12, 0, 1, 0, 1, 0, 0, 0, 120, 0, 4, 1, 2, 3, 4]);
        assert_eq!(parse_answer(&m).unwrap(), (vec!["1.2.3.4".parse().unwrap()], 120));
    }

    #[test]
    fn hosts() {
        assert_eq!(split_host("a.id:8443", 443).unwrap(), ("a.id".to_string(), 8443));
        assert_eq!(split_host("[::1]", 80).unwrap(), ("::1".to_string(), 80));
        assert!(build_query("a..id", 1).is_none());
    }
}
