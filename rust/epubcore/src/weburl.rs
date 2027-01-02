//! Alamat web untuk Perpustakaan online: ubah isian kolom alamat jadi URL, kenali halaman cerita Wattpad, dan pilih tautan EPUB di sebuah halaman.

use serde_json::{json, Value};

pub(crate) fn encode_query(s: &str) -> String {
    let mut out = String::new();
    for b in s.as_bytes() {
        let c = *b;
        if c.is_ascii_alphanumeric() || c == b'-' || c == b'_' || c == b'.' || c == b'~' {
            out.push(c as char);
        } else if c == b' ' {
            out.push('+');
        } else {
            out.push_str(&format!("%{:02X}", c));
        }
    }
    out
}

/// Mesin pencari (nama, awalan alamat). Yang pertama adalah bawaan.
const ENGINES: [(&str, &str); 8] = [
    ("Google", "https://www.google.com/search?q="),
    ("Bing", "https://www.bing.com/search?q="),
    ("DuckDuckGo", "https://duckduckgo.com/?q="),
    ("Yandex", "https://yandex.com/search/?text="),
    ("Yahoo", "https://search.yahoo.com/search?p="),
    ("Brave", "https://search.brave.com/search?q="),
    ("Ecosia", "https://www.ecosia.org/search?q="),
    ("Startpage", "https://www.startpage.com/sp/search?query="),
];

pub fn engines() -> String {
    json!(ENGINES.iter().map(|e| e.0).collect::<Vec<_>>()).to_string()
}

/// Tab yang baru ditutup, selama aplikasi hidup (paling banyak 20).
static CLOSED: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

pub fn closed_push(url: &str) {
    if !url.starts_with("http://") && !url.starts_with("https://") {
        return;
    }
    let mut list = CLOSED.lock().unwrap_or_else(|e| e.into_inner());
    list.push(url.to_string());
    if list.len() > 20 {
        list.remove(0);
    }
}

/// Alamat tab terakhir yang ditutup; kosong bila tidak ada.
pub fn closed_pop() -> String {
    CLOSED.lock().unwrap_or_else(|e| e.into_inner()).pop().unwrap_or_default()
}

/// Skrip mode baca (dijalankan WebView; hasil 0 = tidak ada teks artikel).
pub const READER_JS: &str = include_str!("reader.js");

/// Alamat lengkap dipakai apa adanya; "nama.situs" ditambah https://; selain itu dianggap kata kunci pencarian.
pub fn normalize(input: &str, engine: &str) -> String {
    let t = input.trim();
    if t.is_empty() {
        return String::new();
    }
    let low = t.to_lowercase();
    if low.starts_with("http://") || low.starts_with("https://") {
        return t.to_string();
    }
    if !t.contains(' ') && t.contains('.') {
        return format!("https://{}", t);
    }
    let prefix = ENGINES.iter().find(|e| e.0 == engine).unwrap_or(&ENGINES[0]).1;
    format!("{}{}", prefix, encode_query(t))
}

/// Wattpad: halaman cerita (/story/ID) atau bab (/ID-judul) yang bisa diunduh. Situs lain: selalu true.
pub fn downloadable(url: &str) -> bool {
    let rest = match url.find("://") {
        Some(i) => &url[i + 3..],
        None => url,
    };
    let (host, path) = match rest.find('/') {
        Some(i) => (&rest[..i], &rest[i..]),
        None => (rest, "/"),
    };
    if !host.to_lowercase().contains("wattpad.com") {
        return true;
    }
    let path = path.split(|c: char| c == '?' || c == '#').next().unwrap_or("/");
    if path.starts_with("/story/") {
        return true;
    }
    let body = path.trim_start_matches('/');
    let digits = body.chars().take_while(|c| c.is_ascii_digit()).count();
    digits > 0 && (body.len() == digits || body[digits..].starts_with('-'))
}

/// Isian daftar unduhan yang ditangani pengunduh Wattpad: angka saja (ID cerita) atau alamat wattpad.com.
pub fn is_wattpad(entry: &str) -> bool {
    let e = entry.trim();
    (!e.is_empty() && e.bytes().all(|b| b.is_ascii_digit())) || e.to_ascii_lowercase().contains("wattpad.com")
}

/// Angka yang langsung mengikuti [marker] (kemunculan pertama yang memang diikuti angka).
fn digits_after<'a>(s: &'a str, marker: &str) -> Option<&'a str> {
    s.match_indices(marker).find_map(|(i, m)| {
        let rest = &s[i + m.len()..];
        let n = rest.bytes().take_while(|b| b.is_ascii_digit()).count();
        if n > 0 {
            Some(&rest[..n])
        } else {
            None
        }
    })
}

/// "s:ID" = ID cerita; "p:ID" = ID bab (ID ceritanya harus ditanyakan ke Wattpad); kosong = tidak dikenali.
pub fn wattpad_id(input: &str) -> String {
    let u = input.trim();
    if !u.is_empty() && u.bytes().all(|b| b.is_ascii_digit()) {
        return format!("s:{}", u);
    }
    if let Some(id) = digits_after(u, "/story/") {
        return format!("s:{}", id);
    }
    if let Some(id) = digits_after(u, "wattpad.com/") {
        return format!("p:{}", id);
    }
    String::new()
}

/// Halaman buku Standard Ebooks (termasuk "baca online" /text/single-page) -> tautan unduhan Compatible epub.
/// Pola resmi situs: /ebooks/<penulis>/<judul>[/<penerjemah>]  ->  /ebooks/<...>/downloads/<penulis>_<judul>[_<penerjemah>].epub
/// Kosong bila bukan halaman buku Standard Ebooks.
pub fn site_epub(url: &str) -> String {
    let u = url.trim();
    let rest = match u.strip_prefix("https://standardebooks.org/").or_else(|| u.strip_prefix("http://standardebooks.org/")).or_else(|| u.strip_prefix("https://www.standardebooks.org/")) {
        Some(r) => r,
        None => return String::new(),
    };
    let path = rest.split(|c: char| c == '?' || c == '#').next().unwrap_or("");
    let mut it = path.split('/').filter(|x| !x.is_empty());
    if it.next() != Some("ebooks") {
        return String::new();
    }
    let mut segs: Vec<&str> = Vec::new();
    for x in it {
        if x == "text" || x == "downloads" || x == "feeds" {
            break;
        }
        segs.push(x);
    }
    if segs.len() < 2 || segs.len() > 3 {
        return String::new();
    }
    format!("https://standardebooks.org/ebooks/{}/downloads/{}.epub?source=download", segs.join("/"), segs.join("_"))
}

/// Bilah atas/bawah browser. [mode]: 0 ketuk saja, 1 ketuk + gulir naik, 2 selalu tampil.
/// [dy]: perubahan posisi gulir halaman (positif = gulir turun); [tap]: ketukan di area kosong halaman;
/// [pinned]: bilah harus tetap tampil (daftar situs, kolom alamat sedang dipakai).
/// Hasil: 1 tampilkan, 0 sembunyikan, -1 biarkan.
/// Skrip ruang `px` (CSS px) di puncak halaman untuk bilah atas (0 = hapus). Selagi bilah tampil
/// (`shown`), header situs yang menempel di atas ikut diturunkan supaya tidak tertutup.
pub fn top_pad_js(px: i32, shown: bool) -> String {
    format!("{}({},{})", include_str!("toppad.js").trim_end(), px.max(0), shown as i32)
}

/// Arah usapan satu jari di halaman saat jari DIANGKAT: -1 kiri, 1 kanan, 0 bukan usapan.
/// Satuan px; `edge` = tepi layar yang diabaikan (gestur kembali Android).
pub fn page_swipe(dx: f32, dy: f32, ms: i32, width: f32, down_x: f32, edge: f32) -> i32 {
    if ms >= 800 || dx.abs() <= width * 0.25 || dx.abs() <= 2.0 * dy.abs() || down_x <= edge || down_x >= width - edge {
        return 0;
    }
    if dx < 0.0 { -1 } else { 1 }
}

/// Skrip: apakah di titik (x, y) ada elemen yang memakai usapan samping sendiri (carousel, menu, peta, slider)?
pub fn swipe_block_js(x: f32, y: f32) -> String {
    format!(
        "(function(e){{for(;e&&e!==document.body&&e!==document.documentElement;e=e.parentElement){{var s=getComputedStyle(e);\
if(e.scrollWidth>e.clientWidth+1&&/auto|scroll/.test(s.overflowX))return true;\
if(s.touchAction==='none'||s.touchAction==='pan-y'||/^(CANVAS|IFRAME|INPUT|TEXTAREA|VIDEO)$/.test(e.tagName))return true}}\
return false}})(document.elementFromPoint({x},{y}))"
    )
}

pub fn bars_next(mode: i32, dy: i32, hidden: bool, tap: bool, pinned: bool) -> i32 {
    if pinned || mode == 2 {
        return if hidden { 1 } else { -1 };
    }
    // mode 3 (gulir naik saja): ketukan tidak berpengaruh
    if tap && mode == 3 {
        return -1;
    }
    if tap {
        return if hidden { 1 } else { 0 };
    }
    if dy > 6 && !hidden {
        return 0;
    }
    if dy < -6 && (mode == 1 || mode == 3) && hidden {
        return 1;
    }
    -1
}

/// Tekan lama di halaman web: alamat untuk tab baru dari hasil hit-test WebView.
/// Tipe 7 = tautan teks (extra = alamat tautan). Tipe 8 = gambar bertautan: extra berisi alamat GAMBAR, bukan tautan,
/// jadi alamat tautan harus diminta terpisah (requestFocusNodeHref); hasilnya "?".
/// Hasil: alamat http(s) yang dibuka, "?" bila alamat tautan harus diminta, kosong bila bukan tautan.
pub fn long_press_target(hit_type: i32, extra: &str) -> String {
    let e = extra.trim();
    match hit_type {
        7 if e.starts_with("http://") || e.starts_with("https://") => e.to_string(),
        8 => "?".to_string(),
        _ => String::new(),
    }
}

/// Tab yang perlu ditidurkan supaya yang hidup tidak lebih dari [keep]. [used]: waktu pakai terakhir tiap tab, dipisah koma;
/// -1 = tab tidak hidup (daftar situs atau sudah tidur). Tab aktif tidak pernah ditidurkan; yang paling lama tidak dipakai lebih dulu.
/// Hasil: indeks tab dipisah koma.
pub fn tabs_to_suspend(used: &str, active: usize, keep: usize) -> String {
    let times: Vec<i64> = used.split(',').map(|s| s.trim().parse::<i64>().unwrap_or(-1)).collect();
    let live = times.iter().filter(|t| **t >= 0).count();
    if live <= keep {
        return String::new();
    }
    let mut cand: Vec<(i64, usize)> = Vec::new();
    for (i, t) in times.iter().enumerate() {
        if *t >= 0 && i != active {
            cand.push((*t, i));
        }
    }
    cand.sort();
    let need = live - keep;
    let picked: Vec<String> = cand.iter().take(need).map(|c| c.1.to_string()).collect();
    picked.join(",")
}

/// Skrip yang dipasang di tiap halaman: ketuk dua kali pada tautan membuka tab baru di latar belakang tanpa memindahkan halaman sekarang.
/// Ketukan tunggal ditunda sebentar menunggu ketukan kedua, lalu klik aslinya dijalankan ulang (skrip situs tetap bekerja).
/// Tautan dikenali dari alamatnya (bukan dari elemennya, yang bisa diganti saat situs menggambar ulang), dan ketukan pada tautan lain
/// langsung menjalankan tautan pertama, supaya tidak ada pewaktu yang tertinggal dan berjalan sendiri.
pub const DBL_TAB_JS: &str = r#"(function(){if(window.__fvTabs)return;window.__fvTabs=1;var tm=null,la='',lb=null,by=false,lo='',lt=0;
function open2(h){if(lo===h&&Date.now()-lt<700)return;lo=h;lt=Date.now();try{FVTabs.open(h);}catch(x){}}
function cancel(){if(tm){clearTimeout(tm);tm=null;}la='';lb=null;}
function link(e){var a=e.target&&e.target.closest?e.target.closest('a[href]'):null;if(!a)return null;var h=a.href||'';if(!/^https?:/i.test(h))return null;var raw=a.getAttribute('href')||'';if(raw.charAt(0)==='#')return null;if(a.hasAttribute('download'))return null;return a;}
document.addEventListener('click',function(e){
 if(by)return;if(e.button&&e.button!==0)return;
 var a=link(e);if(!a)return;var h=a.href;
 e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();
 if(tm&&la===h){cancel();open2(h);return;}
 if(tm){var pa=lb;cancel();by=true;try{pa.click();}finally{by=false;}}
 la=h;lb=a;
 tm=setTimeout(function(){var x=lb;tm=null;la='';lb=null;by=true;try{x.click();}finally{by=false;}},340);
},true);
document.addEventListener('dblclick',function(e){var a=link(e);if(!a)return;cancel();e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();open2(a.href);},true);
})();"#;

/// Dari daftar tautan halaman ([[href, teks], ...] sebagai JSON), pilih tautan berkas EPUB dan urutkan dari yang terbaik:
/// EPUB3 dengan gambar > EPUB dengan gambar > lainnya > tanpa gambar. Hasil: [{"url","label"}], paling banyak 6.
pub fn epub_links(links_json: &str) -> String {
    let v: Value = match serde_json::from_str(links_json) {
        Ok(v) => v,
        Err(_) => return "[]".to_string(),
    };
    let mut found: Vec<(i32, String, String)> = Vec::new();
    if let Some(arr) = v.as_array() {
        for item in arr.iter() {
            let href = item.get(0).and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            let text = item.get(1).and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            if !(href.starts_with("http://") || href.starts_with("https://")) {
                continue;
            }
            let path = href.split(|c: char| c == '?' || c == '#').next().unwrap_or("").to_lowercase();
            let by_ext = path.contains(".epub");
            let by_text = text.to_lowercase().contains("epub") && (path.contains("download") || path.contains("/ebooks/") || path.contains("/files/"));
            if !by_ext && !by_text {
                continue;
            }
            let mut score = 50;
            if path.contains(".epub3.images") {
                score = 100;
            } else if path.contains(".epub.images") {
                score = 90;
            } else if path.contains(".noimages") {
                score = 10;
            } else if path.ends_with(".kepub.epub") {
                score = 30; // Kobo: berisi markup khusus Kobo
            } else if path.ends_with("_advanced.epub") {
                score = 40; // Standard Ebooks "advanced": belum cocok untuk pembaca umum
            } else if path.ends_with(".epub") {
                score = 80;
            }
            if found.iter().any(|f| f.1 == href) {
                continue;
            }
            let label: String = if text.is_empty() { path.rsplit('/').next().unwrap_or("EPUB").to_string() } else { text.chars().take(60).collect() };
            found.push((score, href, label));
        }
    }
    found.sort_by(|a, b| b.0.cmp(&a.0));
    let out: Vec<Value> = found.into_iter().take(6).map(|(_, u, l)| json!({ "url": u, "label": l })).collect();
    Value::Array(out).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_cases() {
        assert_eq!(normalize("a b", "Yandex"), "https://yandex.com/search/?text=a+b");
        assert_eq!(normalize("situs.com", "Bing"), "https://situs.com");
        assert_eq!(normalize("wattpad.com", "Google"), "https://wattpad.com");
        assert_eq!(normalize("https://a.b/c", "Google"), "https://a.b/c");
        assert_eq!(normalize("cerita cinta", "Google"), "https://www.google.com/search?q=cerita+cinta");
        assert_eq!(normalize("  ", "Google"), "");
    }

    #[test]
    fn epub_links_ranked() {
        let j = r#"[["https://www.gutenberg.org/ebooks/80011.epub.noimages","EPUB (no images)"],["https://www.gutenberg.org/ebooks/80011.epub3.images","EPUB3"],["https://x.org/about","About"],["javascript:void(0)","epub"]]"#;
        let v: Value = serde_json::from_str(&epub_links(j)).unwrap();
        assert_eq!(v.as_array().unwrap().len(), 2);
        assert_eq!(v[0]["url"], "https://www.gutenberg.org/ebooks/80011.epub3.images");
    }

    #[test]
    fn bars_follow_mode_tap_and_scroll() {
        // ketuk saja: tap membalik, gulir turun menyembunyikan, gulir naik tidak menampilkan
        assert_eq!(bars_next(0, 0, true, true, false), 1);
        assert_eq!(bars_next(0, 0, false, true, false), 0);
        assert_eq!(bars_next(0, 20, false, false, false), 0);
        assert_eq!(bars_next(0, -20, true, false, false), -1);
        // ketuk + gulir naik
        assert_eq!(bars_next(1, -20, true, false, false), 1);
        assert_eq!(bars_next(1, 3, false, false, false), -1);
        // selalu tampil atau disematkan
        assert_eq!(bars_next(2, 50, true, false, false), 1);
        assert_eq!(bars_next(2, 50, false, false, false), -1);
        assert_eq!(bars_next(0, 50, true, false, true), 1);
    }

    #[test]
    fn long_press_uses_link_not_image_address() {
        assert_eq!(long_press_target(7, "https://a.org/x"), "https://a.org/x");
        assert_eq!(long_press_target(7, "javascript:void(0)"), "");
        assert_eq!(long_press_target(8, "https://a.org/gambar.jpg"), "?");
        assert_eq!(long_press_target(5, "https://a.org/gambar.jpg"), "");
        assert_eq!(long_press_target(0, ""), "");
    }

    #[test]
    fn oldest_background_tabs_are_suspended() {
        // 5 tab hidup, batas 3, tab 2 aktif: yang paling lama tidak dipakai (waktu 10 dan 20) ditidurkan
        assert_eq!(tabs_to_suspend("10,50,99,20,60", 2, 3), "0,3");
        assert_eq!(tabs_to_suspend("10,-1,99,-1,60", 2, 3), "");
        assert_eq!(tabs_to_suspend("1,2,3", 0, 1), "1,2");
        assert_eq!(tabs_to_suspend("", 0, 3), "");
    }

    #[test]
    fn double_tab_script_has_both_paths() {
        assert!(DBL_TAB_JS.contains("dblclick"));
        assert!(DBL_TAB_JS.contains("FVTabs.open"));
        assert!(DBL_TAB_JS.contains("la===h"));
    }

    #[test]
    fn standard_ebooks_prefers_compatible() {
        let j = r#"[["https://standardebooks.org/ebooks/a/b/downloads/a_b_advanced.epub","Advanced epub"],["https://standardebooks.org/ebooks/a/b/downloads/a_b.kepub.epub?source=download","kepub"],["https://standardebooks.org/ebooks/a/b/downloads/a_b.epub?source=download","Compatible epub"]]"#;
        let v: Value = serde_json::from_str(&epub_links(j)).unwrap();
        assert_eq!(v[0]["label"], "Compatible epub");
    }

    #[test]
    fn standard_ebooks_site_epub() {
        assert_eq!(
            site_epub("https://standardebooks.org/ebooks/sutton-e-griggs/overshadowed/text/single-page"),
            "https://standardebooks.org/ebooks/sutton-e-griggs/overshadowed/downloads/sutton-e-griggs_overshadowed.epub?source=download"
        );
        assert_eq!(site_epub("https://standardebooks.org/ebooks/sutton-e-griggs"), "");
        assert_eq!(site_epub("https://example.com/ebooks/a/b"), "");
    }

    #[test]
    fn wattpad_entries_and_ids() {
        assert!(is_wattpad(" 397256761 "));
        assert!(is_wattpad("https://www.Wattpad.com/story/1"));
        assert!(!is_wattpad("https://privatter.me/page/6aeb"));
        assert!(!is_wattpad(""));
        assert_eq!(wattpad_id("397256761"), "s:397256761");
        assert_eq!(wattpad_id("https://www.wattpad.com/story/397256761-judul?x=1"), "s:397256761");
        assert_eq!(wattpad_id("https://www.wattpad.com/12345-judul-bab"), "p:12345");
        assert_eq!(wattpad_id("wattpad.com/story/abc/story/77"), "s:77");
        assert_eq!(wattpad_id("https://www.wattpad.com/user/nama"), "");
    }

    #[test]
    fn wattpad_pages() {
        assert!(downloadable("https://www.wattpad.com/story/397256761"));
        assert!(downloadable("https://www.wattpad.com/12345-judul-bab"));
        assert!(!downloadable("https://www.wattpad.com/"));
        assert!(!downloadable("https://www.wattpad.com/search/cinta"));
        assert!(downloadable("https://www.gutenberg.org/"));
    }
}

#[cfg(test)]
mod scroll_only_tests {
    use super::bars_next;

    #[test]
    fn scroll_up_only() {
        assert_eq!(bars_next(3, 0, true, true, false), -1);
        assert_eq!(bars_next(3, -10, true, false, false), 1);
        assert_eq!(bars_next(3, 10, false, false, false), 0);
    }
}
