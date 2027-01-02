//! Halaman web (fitur unduh dari tautan) dan isi cerita OS77 menjadi HTML sederhana: judul, penulis, dan paragraf bersih.
//! Dulu dikerjakan di Kotlin dengan Jsoup (LinkDl.parse dan ToolsActivity.sbPage).

use regex::Regex;
use std::collections::HashSet;
use serde_json::{json, Value};

use crate::htmldom::{esc, esc_attr, Dom};

const BLOCK: &[&str] = &[
    "p", "div", "section", "article", "li", "ul", "ol", "blockquote", "hr", "tr", "table", "h1", "h2", "h3", "h4", "h5", "h6",
];
const SKIP: &[&str] = &[
    "script", "style", "noscript", "nav", "footer", "form", "select", "button", "iframe", "svg",
];

pub struct Page {
    pub title: String,
    pub author: String,
    pub body: String,
    pub len: usize,
    pub info: String,
    /// Metadata halaman untuk Detail Buku dan sampul: gambar og:image (alamat mutlak), deskripsi, nama situs, tanggal terbit (yyyy-mm-dd).
    pub cover: String,
    pub description: String,
    pub site: String,
    pub date: String,
    /// Bahasa halaman (atribut lang pada <html>, mis. "en-US"); kosong bila tidak diketahui.
    pub lang: String,
}

impl Page {
    pub fn to_json(&self) -> String {
        json!({ "title": self.title, "author": self.author, "body": self.body, "len": self.len, "info": self.info,
            "cover": self.cover, "description": self.description, "site": self.site, "date": self.date, "lang": self.lang }).to_string()
    }
}

/// Rapatkan spasi putih ASCII (seperti \s di Java: tidak termasuk nbsp).
fn collapse(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    let mut sp = false;
    for c in s.chars() {
        if matches!(c, ' ' | '\t' | '\n' | '\r' | '\x0b' | '\x0c') {
            if !sp {
                o.push(' ');
                sp = true;
            }
        } else {
            o.push(c);
            sp = false;
        }
    }
    o
}

fn host_of(url: &str) -> String {
    let rest = match url.split_once("://") {
        Some((_, r)) => r,
        None => return String::new(),
    };
    let end = rest.find(|c: char| c == '/' || c == '?' || c == '#').unwrap_or(rest.len());
    let auth = &rest[..end];
    let auth = match auth.rsplit_once('@') {
        Some((_, h)) => h,
        None => auth,
    };
    let host = match auth.rsplit_once(':') {
        Some((h, port)) if !port.is_empty() && port.chars().all(|c| c.is_ascii_digit()) => h,
        _ => auth,
    };
    host.to_string()
}

fn norm_alnum(x: &str) -> String {
    x.chars().filter(|c| c.is_alphanumeric()).collect::<String>().to_lowercase()
}

/// Alamat mutlak dari [rel] terhadap [base]; kosong bila tidak bisa (data:, javascript:, mailto:, dsb.).
pub(crate) fn abs_url(base: &str, rel: &str) -> String {
    let rel = rel.trim();
    if rel.is_empty() {
        return String::new();
    }
    let lower = rel.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return rel.to_string();
    }
    let scheme_end = rel.find(|c: char| c == '/' || c == '?' || c == '#').unwrap_or(rel.len());
    if rel[..scheme_end].contains(':') {
        return String::new(); // data:, javascript:, mailto:, dsb.
    }
    let (scheme, rest) = match base.split_once("://") {
        Some(x) => x,
        None => return String::new(),
    };
    if rel.starts_with("//") {
        return format!("{}:{}", scheme, rel);
    }
    let (hostport, path) = match rest.find('/') {
        Some(i) => (&rest[..i], &rest[i..]),
        None => (rest, "/"),
    };
    let path = path.split(|c: char| c == '?' || c == '#').next().unwrap_or("/");
    if rel.starts_with('/') {
        return format!("{}://{}{}", scheme, hostport, rel);
    }
    if rel.starts_with('#') || rel.starts_with('?') {
        return format!("{}://{}{}{}", scheme, hostport, path, rel);
    }
    let dir = match path.rfind('/') {
        Some(i) => &path[..=i],
        None => "/",
    };
    let (rel_path, tail) = match rel.find(|c: char| c == '?' || c == '#') {
        Some(i) => (&rel[..i], &rel[i..]),
        None => (rel, ""),
    };
    let joined = format!("{}{}", dir, rel_path);
    let mut parts: Vec<&str> = Vec::new();
    for seg in joined.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            s => parts.push(s),
        }
    }
    format!("{}://{}/{}{}", scheme, hostport, parts.join("/"), tail)
}

fn meta_content(dom: &Dom, key: &str, val: &str) -> String {
    for i in dom.elements() {
        if dom.nodes[i].tag == "meta" && dom.attr(i, key) == Some(val) {
            if let Some(c) = dom.attr(i, "content") {
                return c.to_string();
            }
        }
    }
    String::new()
}

struct W<'a> {
    dom: &'a Dom,
    base: &'a str,
    sb: String,
    chars: usize,
    line: String,
    /// id yang menjadi tujuan tautan internal halaman (catatan kaki, daftar isi); hanya id ini yang ikut ditulis ke hasil.
    targets: &'a HashSet<String>,
    /// id elemen yang sudah dilewati tetapi belum dipasang pada paragraf/judul/daftar berikutnya.
    pending: Vec<String>,
    /// > 0 selama berada di dalam bagian kolofon (epub:type/id colophon): paragraf rata tengah dan tautan luar dipertahankan.
    col: u32,
}

/// Jumlah karakter terlihat (tanpa tag) pada potongan HTML sederhana.
fn visible_len(s: &str) -> usize {
    let mut n = 0usize;
    let mut in_tag = false;
    for c in s.chars() {
        match c {
            '<' => in_tag = true,
            '>' => in_tag = false,
            _ => {
                if !in_tag {
                    n += 1;
                }
            }
        }
    }
    n
}

/// Bagian setelah '#' bila [href] menunjuk ke bagian lain di halaman yang sama ("#note-1" atau alamat halaman ini diikuti "#note-1").
fn local_frag(href: &str, page: &str) -> Option<String> {
    let h = href.trim();
    if let Some(f) = h.strip_prefix('#') {
        return if f.is_empty() { None } else { Some(f.to_string()) };
    }
    let page_nf = page.split('#').next().unwrap_or("");
    if !page_nf.is_empty() {
        if let Some((b, f)) = h.split_once('#') {
            if b == page_nf && !f.is_empty() {
                return Some(f.to_string());
            }
        }
    }
    None
}

/// Bagian kolofon (Standard Ebooks dan sejenisnya): id/epub:type berisi "colophon", atau judul bagian itu persis "Colophon".
/// Elemen bergaya huruf kapital kecil: style inline font-variant:small-caps atau nama kelas yang umum dipakai.
fn is_small_caps(dom: &Dom, idx: usize) -> bool {
    let style = dom.attr(idx, "style").unwrap_or("").to_lowercase().replace(' ', "");
    if style.contains("font-variant:small-caps") || style.contains("font-variant-caps:small-caps") {
        return true;
    }
    let class = dom.attr(idx, "class").unwrap_or("").to_lowercase();
    class.split_whitespace().any(|c| matches!(c, "small-caps" | "smallcaps" | "small_caps" | "smcap" | "sc"))
}

/// Teks mentah di bawah [idx] (spasi dan baris baru dipertahankan, <br> menjadi baris baru): untuk <pre>.
fn raw_text(dom: &Dom, idx: usize, out: &mut String) {
    let n = &dom.nodes[idx];
    if n.is_text {
        out.push_str(&n.text);
        return;
    }
    if n.tag == "br" {
        out.push('\n');
        return;
    }
    for &k in &n.kids {
        raw_text(dom, k, out);
    }
}

/// Hitung baris, sel, dan sel judul di dalam sebuah tabel (tabel bersarang tidak ikut dihitung).
fn table_stats(dom: &Dom, idx: usize, rows: &mut usize, cells: &mut usize, heads: &mut usize) {
    for &k in &dom.nodes[idx].kids {
        let nd = &dom.nodes[k];
        if nd.is_text {
            continue;
        }
        match nd.tag.as_str() {
            "tr" => *rows += 1,
            "td" => *cells += 1,
            "th" => {
                *cells += 1;
                *heads += 1;
            }
            _ => {}
        }
        if nd.tag != "table" {
            table_stats(dom, k, rows, cells, heads);
        }
    }
}

/// Tabel data (bukan tabel tata letak halaman): minimal dua baris dan empat sel, atau punya sel judul, dan isi tiap sel tidak panjang.
fn is_data_table(dom: &Dom, idx: usize) -> bool {
    let mut rows = 0usize;
    let mut cells = 0usize;
    let mut heads = 0usize;
    table_stats(dom, idx, &mut rows, &mut cells, &mut heads);
    if cells == 0 {
        return false;
    }
    let structured = (rows >= 2 && cells >= 4) || (heads >= 2 && rows >= 2);
    structured && dom.text(idx).chars().count() <= cells * 400
}

/// Buang <aside> yang bukan catatan (iklan, bilah samping). <aside> berjenis catatan kaki/akhir (epub:type atau role memuat "note") dipertahankan.
fn prune_asides(dom: &mut Dom) {
    let total = dom.nodes.len();
    let mut skip: Vec<bool> = vec![false; total];
    let mut any = false;
    for i in 0..total {
        if dom.nodes[i].is_text || dom.nodes[i].tag != "aside" {
            continue;
        }
        let kind = format!("{} {}", dom.attr(i, "epub:type").unwrap_or(""), dom.attr(i, "role").unwrap_or("")).to_lowercase();
        if !kind.contains("note") {
            skip[i] = true;
            any = true;
        }
    }
    if !any {
        return;
    }
    for n in dom.nodes.iter_mut() {
        n.kids.retain(|&k| !skip[k]);
    }
    let mut alive = vec![false; total];
    let mut st: Vec<usize> = vec![0];
    while let Some(i) = st.pop() {
        alive[i] = true;
        for &k in &dom.nodes[i].kids {
            st.push(k);
        }
    }
    for (i, n) in dom.nodes.iter_mut().enumerate() {
        n.alive = alive[i];
    }
}

fn is_colophon_node(dom: &Dom, idx: usize) -> bool {
    let n = &dom.nodes[idx];
    if dom.attr(idx, "id").map_or(false, |i| i.to_ascii_lowercase().contains("colophon")) {
        return true;
    }
    if dom.attr(idx, "epub:type").map_or(false, |t| t.split_whitespace().any(|x| x.eq_ignore_ascii_case("colophon"))) {
        return true;
    }
    if matches!(n.tag.as_str(), "section" | "article" | "div") {
        for &k in &n.kids {
            let kt = dom.nodes[k].tag.as_str();
            if matches!(kt, "h1" | "h2" | "h3" | "h4" | "h5" | "h6") {
                return dom.text(k).trim().eq_ignore_ascii_case("colophon");
            }
            if kt == "header" || kt == "hgroup" {
                for &g in &dom.nodes[k].kids {
                    if matches!(dom.nodes[g].tag.as_str(), "h1" | "h2" | "h3" | "h4" | "h5" | "h6") {
                        return dom.text(g).trim().eq_ignore_ascii_case("colophon");
                    }
                }
                return false;
            }
        }
    }
    false
}

impl<'a> W<'a> {
    /// Ambil id yang tertunda: (atribut id untuk elemen ini, jangkar tambahan untuk id lainnya).
    fn take_ids(&mut self) -> (String, String) {
        if self.pending.is_empty() {
            return (String::new(), String::new());
        }
        let ids = std::mem::take(&mut self.pending);
        let mut it = ids.into_iter();
        let first = it.next().unwrap_or_default();
        let attr = format!(" id=\"{}\"", esc_attr(&first));
        let extra: String = it.map(|i| format!("<a id=\"{}\"></a>", esc_attr(&i))).collect();
        (attr, extra)
    }

    fn emit_p(&mut self, t: &str) {
        let (ia, extra) = self.take_ids();
        self.sb.push_str("<p");
        self.sb.push_str(&ia);
        if self.col > 0 {
            self.sb.push_str(" class=\"ctr\"");
        }
        self.sb.push('>');
        self.sb.push_str(&extra);
        self.sb.push_str(t);
        self.sb.push_str("</p>\n");
        self.chars += t.chars().count();
    }

    /// Tulis baris yang sedang dikumpulkan. Baris pendek-pendek yang dipisah <br/> (puisi, surat, alamat) tetap satu paragraf;
    /// teks panjang yang dipisah <br/> dijadikan paragraf sendiri-sendiri.
    fn flush(&mut self) {
        let raw = std::mem::take(&mut self.line);
        let t = raw.trim();
        if t.is_empty() {
            return;
        }
        let segs: Vec<String> = t.split("<br/>").map(|x| x.trim().to_string()).filter(|x| !x.is_empty()).collect();
        if segs.len() >= 2 && (self.col > 0 || segs.iter().all(|x| visible_len(x) <= 90)) {
            self.emit_p(&segs.join("<br/>"));
        } else {
            for x in &segs {
                self.emit_p(x);
            }
        }
    }

    /// Tautan internal halaman (rujukan catatan, kembali ke teks, daftar isi): ditulis sebagai <a href="#...">.
    /// Mengembalikan true bila sudah ditangani; false untuk tautan biasa (hanya isinya yang dipakai).
    fn walk_anchor(&mut self, idx: usize) -> bool {
        let dom: &'a Dom = self.dom;
        let own_id: Option<String> = match dom.attr(idx, "id") {
            Some(i) if self.targets.contains(i) => Some(i.to_string()),
            _ => None,
        };
        if let Some(frag) = dom.attr(idx, "href").and_then(|h| local_frag(h, self.base)) {
            let ia = match &own_id {
                Some(i) => format!(" id=\"{}\"", esc_attr(i)),
                None => String::new(),
            };
            let kind = format!("{} {}", dom.attr(idx, "epub:type").unwrap_or(""), dom.attr(idx, "role").unwrap_or("")).to_lowercase();
            let back = kind.contains("backlink");
            let txt = dom.text(idx);
            let tt = txt.trim();
            let numeric = !tt.is_empty()
                && tt.chars().count() <= 6
                && tt.chars().all(|c| c.is_ascii_digit() || matches!(c, '[' | ']' | '(' | ')' | '*' | '\u{2020}' | '\u{2021}'));
            let in_sup = dom.nodes[idx].parent != usize::MAX && dom.nodes[dom.nodes[idx].parent].tag == "sup";
            let sup = !back && !in_sup && (numeric || kind.contains("noteref"));
            if sup {
                self.line.push_str("<sup>");
            }
            self.line.push_str(&format!("<a href=\"#{}\"{}>", esc_attr(&frag), ia));
            for &k in &dom.nodes[idx].kids {
                self.walk(k);
            }
            self.line.push_str("</a>");
            if sup {
                self.line.push_str("</sup>");
            }
            return true;
        }
        if self.col > 0 {
            if let Some(h) = dom.attr(idx, "href") {
                let abs = abs_url(self.base, h);
                if abs.starts_with("http") {
                    // kolofon: tautan luar (penerbit, sumber, pemindai) tetap bisa diketuk
                    self.line.push_str(&format!("<a href=\"{}\" class=\"ext\"><span class=\"sc\">", esc_attr(&abs)));
                    for &k in &dom.nodes[idx].kids {
                        self.walk(k);
                    }
                    self.line.push_str("</span></a>");
                    return true;
                }
            }
        }
        if let Some(id) = own_id {
            if !self.pending.contains(&id) {
                self.pending.push(id); // jangkar tujuan tautan lain: dipasang pada paragraf berikutnya
            }
        }
        false
    }

    /// Tabel data ditulis sebagai <table> sungguhan (judul, baris, sel); isi tiap sel tetap paragraf biasa.
    fn walk_table(&mut self, idx: usize) {
        self.flush();
        self.sb.push_str("<table>\n");
        self.table_node(idx);
        self.sb.push_str("</table>\n");
    }

    fn table_node(&mut self, idx: usize) {
        let dom: &'a Dom = self.dom;
        for &k in &dom.nodes[idx].kids {
            let nd = &dom.nodes[k];
            if nd.is_text {
                continue;
            }
            match nd.tag.as_str() {
                "caption" => {
                    self.flush();
                    for &c in &nd.kids {
                        self.walk(c);
                    }
                    let raw = std::mem::take(&mut self.line);
                    let t = raw.replace("<br/>", " ");
                    let t = t.trim();
                    if !t.is_empty() {
                        self.sb.push_str(&format!("<caption>{}</caption>\n", t));
                        self.chars += t.chars().count();
                    }
                }
                "thead" | "tbody" | "tfoot" => {
                    let tg = nd.tag.clone();
                    self.sb.push_str(&format!("<{}>\n", tg));
                    self.table_node(k);
                    self.sb.push_str(&format!("</{}>\n", tg));
                }
                "tr" => {
                    self.sb.push_str("<tr>");
                    for &c in &nd.kids {
                        let cd = &dom.nodes[c];
                        if cd.is_text {
                            continue;
                        }
                        if cd.tag == "td" || cd.tag == "th" {
                            let tg = cd.tag.clone();
                            let mut open = format!("<{}", tg);
                            for k in ["colspan", "rowspan"] {
                                if let Some(v) = dom.attr(c, k) {
                                    let v = v.trim();
                                    if v.len() <= 2 && v != "0" && v != "1" && !v.is_empty() && v.chars().all(|ch| ch.is_ascii_digit()) {
                                        open.push_str(&format!(" {}=\"{}\"", k, v));
                                    }
                                }
                            }
                            open.push('>');
                            self.sb.push_str(&open);
                            for &g in &cd.kids {
                                self.walk(g);
                            }
                            self.flush();
                            self.sb.push_str(&format!("</{}>", tg));
                        }
                    }
                    self.sb.push_str("</tr>\n");
                }
                _ => {}
            }
        }
    }

    fn walk(&mut self, idx: usize) {
        let dom: &'a Dom = self.dom;
        let n = &dom.nodes[idx];
        let is_col = !n.is_text && is_colophon_node(dom, idx);
        if is_col {
            self.flush();
            self.col += 1;
        }
        self.walk_inner(idx);
        if is_col {
            self.flush();
            self.col -= 1;
        }
    }

    fn walk_inner(&mut self, idx: usize) {
        let dom: &'a Dom = self.dom;
        let n = &dom.nodes[idx];
        if n.is_text {
            let t = esc(&collapse(&n.text));
            self.line.push_str(&t);
            return;
        }
        let tag = n.tag.as_str();
        if SKIP.contains(&tag) {
            return;
        }
        if tag == "header" {
            // header situs (menu, logo) dibuang; header bagian buku (judul bab di dalam section/article) dipertahankan
            let in_book = n.parent != usize::MAX && matches!(dom.nodes[n.parent].tag.as_str(), "section" | "article");
            let has_title = n.kids.iter().any(|&k| matches!(dom.nodes[k].tag.as_str(), "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "hgroup"));
            if !(in_book && has_title) {
                return;
            }
        }
        if tag == "hr" {
            self.flush();
            if self.col > 0 {
                self.sb.push_str("<p class=\"ctr\">\u{2500}\u{2500}\u{2500}\u{2500}</p>\n");
            } else if !self.sb.is_empty() && !self.sb.ends_with("<hr/>\n") {
                self.sb.push_str("<hr/>\n");   // pemisah adegan
            }
            return;
        }
        if tag == "br" {
            if self.line.trim_end().ends_with("<br/>") {
                // dua <br> berurutan = baris kosong = pergantian paragraf
                let l = self.line.trim_end().trim_end_matches("<br/>").to_string();
                self.line = l;
                self.flush();
            } else if !self.line.trim().is_empty() {
                self.line.push_str("<br/>");
            }
            return;
        }
        if tag == "a" && n.kids.iter().any(|&k| !dom.nodes[k].is_text && BLOCK.contains(&dom.nodes[k].tag.as_str())) {
            return; // tautan pembungkus blok (kartu/daftar) bukan isi
        }
        if tag == "img" {
            let mut src: Option<String> = None;
            for k in ["data-original", "data-src", "src"] {
                if let Some(v) = dom.attr(idx, k) {
                    let a = abs_url(self.base, v);
                    if a.starts_with("http") {
                        src = Some(a);
                        break;
                    }
                }
            }
            if src.is_none() {
                if let Some(v) = dom.attr(idx, "src") {
                    if v.starts_with("data:image/") {
                        src = Some(v.to_string());
                    }
                }
            }
            self.flush();
            if let Some(s) = src {
                self.sb.push_str("<p><img src=\"");
                self.sb.push_str(&esc_attr(&s));
                self.sb.push('"');
                if let Some(al) = dom.attr(idx, "alt") {
                    let al = collapse(al);
                    let al = al.trim();
                    if !al.is_empty() {
                        self.sb.push_str(" alt=\"");
                        self.sb.push_str(&esc_attr(al));
                        self.sb.push('"');
                    }
                }
                self.sb.push_str("/></p>\n");
            }
            return;
        }
        // elemen yang menjadi tujuan tautan internal: id-nya dipasang pada paragraf/judul/daftar berikutnya
        if tag != "a" {
            if let Some(id) = dom.attr(idx, "id") {
                if self.targets.contains(id) && !self.pending.iter().any(|p| p == id) {
                    self.pending.push(id.to_string());
                }
            }
        }
        if tag == "a" && self.walk_anchor(idx) {
            return;
        }
        if matches!(tag, "h1" | "h2" | "h3" | "h4" | "h5" | "h6") {
            self.flush();
            let (ia, extra) = self.take_ids();
            for &k in &n.kids {
                self.walk(k);
            }
            let raw = std::mem::take(&mut self.line);
            let t = raw.replace("<br/>", " ");
            let t = t.trim();
            if !t.is_empty() {
                self.sb.push_str(&format!("<{0}{1}>{2}{3}</{0}>\n", tag, ia, extra, t));
                self.chars += t.chars().count();
            }
            return;
        }
        if tag == "blockquote" {
            self.flush();
            let (ia, extra) = self.take_ids();
            self.sb.push_str(&format!("<blockquote{}>{}\n", ia, extra));
            for &k in &n.kids {
                self.walk(k);
            }
            self.flush();
            self.sb.push_str("</blockquote>\n");
            return;
        }
        if tag == "ul" || tag == "ol" {
            self.flush();
            let (ia, extra) = self.take_ids();
            self.sb.push_str(&format!("<{}{}>{}\n", tag, ia, extra));
            for &k in &n.kids {
                self.walk(k);
            }
            self.flush();
            self.sb.push_str(&format!("</{}>\n", tag));
            return;
        }
        if tag == "li" && n.parent != usize::MAX && matches!(dom.nodes[n.parent].tag.as_str(), "ul" | "ol") {
            self.flush();
            let (ia, extra) = self.take_ids();
            self.sb.push_str(&format!("<li{}>{}", ia, extra));
            for &k in &n.kids {
                self.walk(k);
            }
            self.flush();
            self.sb.push_str("</li>\n");
            return;
        }
        if tag == "table" && is_data_table(dom, idx) {
            self.walk_table(idx);
            return;
        }
        if tag == "pre" {
            self.flush();
            let mut raw = String::new();
            raw_text(dom, idx, &mut raw);
            let t = raw.trim_matches('\n');
            if !t.trim().is_empty() {
                self.sb.push_str(&format!("<pre>{}</pre>\n", esc(t)));
                self.chars += t.chars().count();
            }
            return;
        }
        if tag == "figcaption" || tag == "dt" {
            self.flush();
            for &k in &n.kids {
                self.walk(k);
            }
            let raw = std::mem::take(&mut self.line);
            let t = raw.replace("<br/>", " ");
            let t = t.trim();
            if !t.is_empty() {
                if tag == "dt" {
                    self.sb.push_str(&format!("<p><b>{}</b></p>\n", t));
                } else {
                    self.sb.push_str(&format!("<p class=\"cap\">{}</p>\n", t));
                }
                self.chars += t.chars().count();
            }
            return;
        }
        if BLOCK.contains(&tag) || matches!(tag, "figure" | "dl" | "dd" | "aside") {
            self.flush();
            for &k in &n.kids {
                self.walk(k);
            }
            self.flush();
            return;
        }
        if tag == "b" || tag == "strong" {
            let sc = self.col > 0;   // kolofon: nama ditulis kapital kecil seperti di EPUB asli
            self.line.push_str(if sc { "<span class=\"sc\">" } else { "<b>" });
            for &k in &n.kids {
                self.walk(k);
            }
            self.line.push_str(if sc { "</span>" } else { "</b>" });
            return;
        }
        if tag == "i" || tag == "em" {
            self.line.push_str("<i>");
            for &k in &n.kids {
                self.walk(k);
            }
            self.line.push_str("</i>");
            return;
        }
        let inline_tag: Option<&str> = match tag {
            "sup" => Some("sup"),
            "sub" => Some("sub"),
            "u" | "ins" => Some("u"),
            "s" | "del" | "strike" => Some("s"),
            "code" | "kbd" | "samp" => Some("code"),
            "cite" | "dfn" | "var" => Some("i"),
            _ => None,
        };
        if let Some(t) = inline_tag {
            self.line.push_str(&format!("<{}>", t));
            for &k in &n.kids {
                self.walk(k);
            }
            self.line.push_str(&format!("</{}>", t));
            return;
        }
        if (tag == "span" || tag == "abbr") && is_small_caps(dom, idx) {
            self.line.push_str("<span class=\"sc\">");
            for &k in &n.kids {
                self.walk(k);
            }
            self.line.push_str("</span>");
            return;
        }
        for &k in &n.kids {
            self.walk(k);
        }
    }
}

/// Partikel nama yang boleh berhuruf kecil di tengah nama ("Ludwig van Beethoven", "Siti binti Ahmad").
const NAME_PARTICLES: &[&str] = &["de", "da", "di", "du", "van", "von", "der", "den", "bin", "binti", "ibn", "al", "el", "la", "le", "del", "dos"];

/// "Sutton E. Griggs", "J.R.R. Tolkien": 1-6 kata, kata pertama dan tiap kata selain partikel berawalan huruf besar, tanpa tanda baca kalimat atau angka.
/// Kalimat biasa ("By the time he came back, it was dark.", "Oleh karena itu") tidak lolos.
fn looks_like_name(s: &str) -> bool {
    let t = s.trim().trim_end_matches(|c: char| c == '.' || c == ',').trim();
    if t.is_empty() || t.chars().count() > 60 {
        return false;
    }
    let words: Vec<&str> = t.split_whitespace().collect();
    if words.is_empty() || words.len() > 6 {
        return false;
    }
    let mut letters = 0usize;
    for (k, w) in words.iter().enumerate() {
        if w.chars().any(|c| c.is_ascii_digit() || matches!(c, ',' | ';' | ':' | '!' | '?' | '(' | ')' | '"' | '\u{201c}' | '\u{201d}' | '/' | '@' | '#')) {
            return false;
        }
        let first = match w.chars().next() {
            Some(c) => c,
            None => return false,
        };
        let is_particle = k > 0 && k + 1 < words.len() && NAME_PARTICLES.contains(&w.to_lowercase().as_str());
        if !first.is_uppercase() && !is_particle {
            return false;
        }
        letters += w.chars().filter(|c| c.is_alphabetic()).count();
    }
    letters >= 3
}

/// Nama penulis dari satu baris teks yang berbentuk "By X", "Oleh X", "Written by X", "Ditulis oleh X", atau "Penulis: X" / "Author: X".
fn byline_author(text: &str, re: &Regex) -> Option<String> {
    let c = re.captures(text.trim())?;
    let name = c.get(1)?.as_str().trim().trim_end_matches(|ch: char| ch == '.' || ch == ',').trim().to_string();
    if looks_like_name(&name) {
        Some(name)
    } else {
        None
    }
}

fn is_leafish(dom: &Dom, i: usize) -> bool {
    const INLINE: &[&str] = &["b", "strong", "i", "em", "a", "span", "u", "small"];
    dom.nodes[i].kids.iter().all(|&k| dom.nodes[k].is_text || INLINE.contains(&dom.nodes[k].tag.as_str()))
}

/// Cari baris penulis ("By Sutton E. Griggs.") di awal isi halaman, bila halaman tidak punya meta penulis.
/// Hanya elemen pendek (paragraf, judul, daftar, div/span tanpa anak blok) dan hanya 120 elemen bertulisan pertama yang dicek.
fn find_byline(dom: &Dom) -> Option<String> {
    const SKIP_BY: &[&str] = &["script", "style", "noscript", "nav", "footer", "form", "select", "button", "svg", "template"];
    let re = Regex::new(r"(?i)^\s*(?:(?:written\s+by|ditulis\s+oleh|by|oleh)\s+|(?:penulis|author|pengarang)\s*:\s*)(.+?)\s*$").ok()?;
    let mut checked = 0usize;
    for i in dom.elements() {
        let tag = dom.nodes[i].tag.as_str();
        let candidate = matches!(tag, "p" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "li") || ((tag == "div" || tag == "span") && is_leafish(dom, i));
        if !candidate || dom.has_ancestor(i, SKIP_BY) {
            continue;
        }
        let t = dom.text(i);
        let t = t.trim();
        if t.is_empty() {
            continue;
        }
        checked += 1;
        if checked > 120 {
            break;
        }
        if t.chars().count() > 120 {
            continue;
        }
        if let Some(a) = byline_author(t, &re) {
            return Some(a);
        }
    }
    None
}

/// Kode bahasa yang rapi untuk metadata EPUB: "en_US" -> "en-US", "EN" -> "en"; kosong bila tidak ada atau tidak bermakna.
pub fn norm_lang(raw: &str) -> String {
    let t = raw.trim().split(|c: char| c == ',' || c.is_whitespace()).next().unwrap_or("").replace('_', "-");
    if t.is_empty() || t.len() > 12 || !t.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
        return String::new();
    }
    if matches!(t.to_ascii_lowercase().as_str(), "x-default" | "und" | "mul" | "zxx") {
        return String::new();
    }
    let parts: Vec<String> = t
        .split('-')
        .enumerate()
        .map(|(k, p)| {
            if k == 0 {
                p.to_ascii_lowercase()
            } else if p.len() == 2 {
                p.to_ascii_uppercase()
            } else if p.len() == 4 {
                let mut cs = p.chars();
                match cs.next() {
                    Some(f) => f.to_ascii_uppercase().to_string() + &cs.as_str().to_ascii_lowercase(),
                    None => String::new(),
                }
            } else {
                p.to_ascii_lowercase()
            }
        })
        .collect();
    if parts.iter().any(|p| p.is_empty()) {
        return String::new();
    }
    parts.join("-")
}

/// Apakah isi (HTML) jelas berbahasa Indonesia: cukup banyak kata dan sering memakai kata tugas khas Indonesia.
pub(crate) fn looks_indonesian(html: &str) -> bool {
    const WORDS: &[&str] = &[
        "yang", "dengan", "tidak", "untuk", "dari", "itu", "sudah", "akan", "juga", "karena", "aku", "kamu", "tapi", "saat", "nggak", "gak",
    ];
    let mut in_tag = false;
    let text: String = html
        .chars()
        .map(|c| match c {
            '<' => {
                in_tag = true;
                ' '
            }
            '>' => {
                in_tag = false;
                ' '
            }
            _ if in_tag => ' ',
            _ => c,
        })
        .collect::<String>()
        .to_lowercase();
    let mut total = 0usize;
    let mut hits = 0usize;
    let mut seen: HashSet<&str> = HashSet::new();
    for w in text.split(|c: char| !c.is_alphabetic()).filter(|w| !w.is_empty()) {
        total += 1;
        if let Some(k) = WORDS.iter().find(|k| **k == w) {
            hits += 1;
            seen.insert(*k);
        }
    }
    total >= 40 && seen.len() >= 4 && hits * 100 >= total * 4
}

/// Bahasa halaman: atribut lang pada <html>, lalu meta content-language, lalu og:locale.
fn page_lang(dom: &Dom) -> String {
    let mut raw = String::new();
    if let Some(i) = dom.elements().find(|&i| dom.nodes[i].tag == "html") {
        raw = dom.attr(i, "lang").or_else(|| dom.attr(i, "xml:lang")).unwrap_or("").to_string();
    }
    if raw.trim().is_empty() {
        for i in dom.elements() {
            if dom.nodes[i].tag == "meta" && dom.attr(i, "http-equiv").map_or(false, |v| v.eq_ignore_ascii_case("content-language")) {
                raw = dom.attr(i, "content").unwrap_or("").to_string();
                break;
            }
        }
    }
    if raw.trim().is_empty() {
        raw = meta_content(dom, "property", "og:locale");
    }
    norm_lang(&raw)
}

/// Ambil judul, penulis, dan isi artikel dari halaman web. None bila isinya terlalu sedikit (< 150 huruf).
pub fn link_parse(html: &str, url: &str) -> Option<Page> {
    let mut dom = Dom::parse(html);
    let host = host_of(url);

    // judul
    let mut title = meta_content(&dom, "property", "og:title").trim().to_string();
    if title.is_empty() {
        if let Some(i) = dom.elements().find(|&i| dom.nodes[i].tag == "h1" && dom.has_ancestor(i, &["main", "article"])) {
            title = dom.text(i).trim().to_string();
        }
    }
    if title.is_empty() {
        if let Some(i) = dom.elements().find(|&i| dom.nodes[i].tag == "title") {
            title = dom.text(i).trim().to_string();
        }
    }
    if title.is_empty() {
        if let Some(i) = dom.elements().find(|&i| dom.nodes[i].tag == "h1" || dom.nodes[i].tag == "h2") {
            title = dom.text(i).trim().to_string();
        }
    }
    // buang nama situs dari judul ("Judul | Nama Situs")
    let h1 = host.strip_prefix("www.").unwrap_or(host.as_str());
    let h2 = h1.strip_prefix("m.").unwrap_or(h1);
    let site = h2.split('.').next().unwrap_or("").to_lowercase();
    let sep = Regex::new(r"\s+[|•·]\s+").ok()?;
    let mut segs: Vec<String> = Vec::new();
    for s in sep.split(&title) {
        let t = s.trim().to_string();
        if t.is_empty() {
            continue;
        }
        if t.trim_matches(|c: char| c == '+' || c == ' ').to_lowercase() == site {
            continue;
        }
        if !segs.contains(&t) {
            segs.push(t);
        }
    }
    if !segs.is_empty() {
        title = segs.join(" - ");
    }
    if title.is_empty() {
        title = if host.is_empty() { "Tanpa judul".to_string() } else { host.clone() };
    }

    // sampul, deskripsi, nama situs, dan tanggal terbit dari meta halaman (dibaca sebelum DOM dipangkas)
    let first_meta = |dom: &Dom, keys: &[(&str, &str)]| -> String {
        for (k, v) in keys.iter() {
            let c = meta_content(dom, k, v).trim().to_string();
            if !c.is_empty() {
                return c;
            }
        }
        String::new()
    };
    let cover_raw = first_meta(&dom, &[("property", "og:image"), ("name", "twitter:image"), ("property", "twitter:image")]);
    let cover = if cover_raw.is_empty() { String::new() } else { abs_url(url, &cover_raw) };
    let description = collapse(&first_meta(&dom, &[("property", "og:description"), ("name", "description"), ("name", "twitter:description")])).trim().to_string();
    let site_name = {
        let sn = first_meta(&dom, &[("property", "og:site_name")]);
        if sn.is_empty() { host.strip_prefix("www.").unwrap_or(host.as_str()).to_string() } else { sn }
    };
    let date = {
        let raw = first_meta(&dom, &[("property", "article:published_time"), ("property", "og:article:published_time"), ("name", "date"), ("itemprop", "datePublished"), ("property", "og:updated_time")]);
        let head: String = raw.chars().take(10).collect();
        let ok = head.len() == 10
            && head.chars().enumerate().all(|(i, c)| if i == 4 || i == 7 { c == '-' } else { c.is_ascii_digit() });
        if ok { head } else { String::new() }
    };

    // buang akhiran nama situs dari judul ("Judul - Royal Road")
    for sep in [" - ", " – ", " — ", " | "] {
        if let Some(i) = title.rfind(sep) {
            let nt = norm_alnum(&title[i + sep.len()..]);
            if !nt.is_empty() && (nt == norm_alnum(&site_name) || nt == norm_alnum(&site)) {
                title.truncate(i);
                break;
            }
        }
    }

    // penulis: meta (name=author, books:author, twitter:creator, ...), lalu JSON-LD, lalu tautan /user/ atau /profile/ (menu "Member List" dilewati)
    let mut author = meta_content(&dom, "name", "author").trim().to_string();
    if author.is_empty() {
        let c = first_meta(&dom, &[("property", "books:author"), ("property", "book:author"), ("property", "og:book:author"), ("name", "twitter:creator"), ("property", "article:author")]);
        if !c.is_empty() && !c.starts_with("http") {
            author = c.trim_start_matches('@').to_string();
        }
    }
    if author.is_empty() {
        if let Ok(re) = Regex::new(r#""author"\s*:\s*(?:\[\s*)?(?:\{[^{}]*?"name"\s*:\s*"([^"]+)"|"([^"]+)")"#) {
            if let Some(c) = re.captures(html) {
                author = c.get(1).or_else(|| c.get(2)).map(|m| m.as_str().trim().to_string()).unwrap_or_default();
            }
        }
    }
    if author.is_empty() {
        if let Some(i) = dom.elements().find(|&i| {
            dom.nodes[i].tag == "a"
                && dom.attr(i, "href").map_or(false, |h| {
                    let hl = h.to_lowercase();
                    hl.contains("/user/") && !hl.contains("memberlist") && !hl.contains("/members")
                })
                && !dom.text(i).trim().is_empty()
        }) {
            author = dom.text(i).trim().to_string();
        }
    }
    if author.is_empty() {
        if let Some(i) = dom.elements().find(|&i| {
            dom.nodes[i].tag == "a"
                && dom.attr(i, "href").map_or(false, |h| h.split("/profile/").nth(1).map_or(false, |r| r.chars().next().map_or(false, |c| c.is_ascii_digit())))
                && !dom.text(i).trim().is_empty()
        }) {
            author = dom.text(i).trim().to_string();
        }
    }
    if author.is_empty() {
        for i in dom.elements() {
            if dom.nodes[i].tag != "p" {
                continue;
            }
            let par = dom.nodes[i].parent;
            if par == usize::MAX {
                continue;
            }
            let mut prev: Option<usize> = None;
            for &k in &dom.nodes[par].kids {
                if k == i {
                    break;
                }
                if !dom.nodes[k].is_text {
                    prev = Some(k);
                }
            }
            if let Some(pv) = prev {
                if dom.nodes[pv].tag == "h1" && dom.has_ancestor(pv, &["main"]) {
                    let t = dom.text(i).trim().to_string();
                    if t.to_lowercase().starts_with("oleh ") {
                        author = t.chars().skip(5).collect::<String>().trim().to_string();
                    }
                    break;
                }
            }
        }
    }
    if author.is_empty() {
        if let Some(a) = find_byline(&dom) {
            author = a;
        }
    }
    if author.is_empty() {
        author = if host.is_empty() { "Web".to_string() } else { h1.to_string() };
    }
    let lang = page_lang(&dom);
    // tujuan tautan internal halaman (rujukan catatan, daftar isi): dikumpulkan sebelum DOM dipangkas
    let mut targets: HashSet<String> = HashSet::new();
    for i in dom.elements() {
        if dom.nodes[i].tag == "a" {
            if let Some(f) = dom.attr(i, "href").and_then(|h| local_frag(h, url)) {
                targets.insert(f);
            }
        }
    }

    // buang elemen yang bukan isi, lalu cari wadah teks terpadat
    dom.prune(SKIP);
    prune_asides(&mut dom);
    let root = dom.elements().find(|&i| dom.nodes[i].tag == "body").unwrap_or(0);
    let mut best = root;
    loop {
        let cur_len = dom.text(best).chars().count();
        let mut kid: Option<usize> = None;
        let mut kid_len = 0usize;
        for &k in &dom.nodes[best].kids {
            let nd = &dom.nodes[k];
            if nd.is_text {
                continue;
            }
            if BLOCK.contains(&nd.tag.as_str()) || nd.tag == "main" {
                let l = dom.text(k).chars().count();
                if kid.is_none() || l > kid_len {
                    kid = Some(k);
                    kid_len = l;
                }
            }
        }
        match kid {
            Some(k) if cur_len > 0 && (kid_len as f64) >= (cur_len as f64) * 0.7 => best = k,
            _ => break,
        }
    }

    let mut w = W { dom: &dom, base: url, sb: String::new(), chars: 0, line: String::new(), targets: &targets, pending: Vec::new(), col: 0 };
    for &k in &dom.nodes[best].kids {
        w.walk(k);
    }
    w.flush();
    if w.chars < 150 {
        return None;
    }
    let class: String = dom.attr(best, "class").unwrap_or("").chars().take(60).collect();
    let tagname = if best == 0 { "body".to_string() } else { dom.nodes[best].tag.clone() };
    let kids_el = dom.nodes[best].kids.iter().filter(|&&k| !dom.nodes[k].is_text).count();
    let p_count = dom.elements().filter(|&i| dom.nodes[i].tag == "p").count();
    let info = format!("{}.{} anak={} blok-teks={}", tagname, class, kids_el, p_count);
    // banyak situs (mis. privatter) memakai bahasa antarmukanya sendiri; isi berbahasa Indonesia ditandai "id"
    let lang = if !lang.starts_with("ms") && looks_indonesian(&w.sb) { "id".to_string() } else { lang };
    Some(Page { title, author, body: w.sb, len: w.chars, info, cover, description, site: site_name, date, lang })
}

fn jsv(o: &Value, k: &str) -> String {
    match o.get(k) {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Null) | None => String::new(),
        Some(other) => other.to_string(),
    }
}

/// Isi cerita OS77 berbentuk blok JSON ([{html}, {src, caption}, ...]) menjadi paragraf. None bila bukan format itu.
fn blocks_to_html(raw: &str) -> Option<String> {
    let t = raw.trim();
    if !t.starts_with('[') {
        return None;
    }
    let v: Value = serde_json::from_str(t).ok()?;
    let arr = v.as_array()?;
    if arr.is_empty() || !arr[0].is_object() {
        return None;
    }
    let mut sb = String::new();
    for b in arr {
        if !b.is_object() {
            continue;
        }
        let src = jsv(b, "src");
        if src.starts_with("data:image/") {
            sb.push_str("<p><img src=\"");
            sb.push_str(&src);
            sb.push_str("\"/></p>\n");
        } else if src.starts_with("http") {
            sb.push_str("<p><img src=\"");
            sb.push_str(&esc_attr(&src));
            sb.push_str("\"/></p>\n");
        }
        if !src.is_empty() {
            let cap = jsv(b, "caption");
            let cap = cap.trim();
            if !cap.is_empty() {
                sb.push_str("<p><i>");
                sb.push_str(&esc(cap));
                sb.push_str("</i></p>\n");
            }
            continue;
        }
        let h = jsv(b, "html");
        if h.trim().is_empty() {
            continue;
        }
        let mut d = Dom::parse(&h);
        d.prune(&["script", "style", "iframe"]);
        let ps: Vec<usize> = d.elements().filter(|&i| d.nodes[i].tag == "p").collect();
        if ps.is_empty() {
            let tx = d.text(0);
            let tx = tx.trim();
            if !tx.is_empty() {
                sb.push_str("<p>");
                sb.push_str(&esc(tx));
                sb.push_str("</p>\n");
            }
        } else {
            for p in ps {
                if !d.text(p).trim().is_empty() {
                    sb.push_str("<p>");
                    sb.push_str(&d.inner_xml(p));
                    sb.push_str("</p>\n");
                }
            }
        }
    }
    if sb.trim().is_empty() {
        None
    } else {
        Some(sb)
    }
}

/// Satu baris cerita OS77 (JSON: title, author, content, password) menjadi halaman. None bila terkunci, kosong, atau terlalu pendek.
pub fn sb_page(row: &str) -> Option<Page> {
    let o: Value = serde_json::from_str(row).ok()?;
    if !jsv(&o, "password").trim().is_empty() {
        return None;
    }
    let raw = jsv(&o, "content");
    if raw.trim().is_empty() {
        return None;
    }
    let html = match blocks_to_html(&raw) {
        Some(h) => h,
        None => {
            let re = Regex::new(r"(?i)<(p|br|div|img)\b").ok()?;
            if re.is_match(&raw) {
                let mut d = Dom::parse(&raw);
                d.prune(&["script", "style", "iframe"]);
                let body = d.elements().find(|&i| d.nodes[i].tag == "body").unwrap_or(0);
                d.inner_xml(body)
            } else {
                raw.split('\n')
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty())
                    .map(|s| format!("<p>{}</p>", esc(s)))
                    .collect::<Vec<String>>()
                    .join("\n")
            }
        }
    };
    let len = Dom::parse(&html).text(0).chars().count();
    if len < 20 {
        return None;
    }
    let title = jsv(&o, "title");
    let title = if title.is_empty() { "Tanpa judul".to_string() } else { title };
    Some(Page { title, author: jsv(&o, "author"), body: html, len, info: String::new(), cover: String::new(), description: String::new(), site: String::new(), date: String::new(), lang: String::new() })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn re() -> Regex {
        Regex::new(r"(?i)^\s*(?:(?:written\s+by|ditulis\s+oleh|by|oleh)\s+|(?:penulis|author|pengarang)\s*:\s*)(.+?)\s*$").unwrap()
    }

    #[test]
    fn byline_names() {
        let r = re();
        assert_eq!(byline_author("By Sutton E. Griggs.", &r).as_deref(), Some("Sutton E. Griggs"));
        assert_eq!(byline_author("Oleh Budi Santoso", &r).as_deref(), Some("Budi Santoso"));
        assert_eq!(byline_author("Penulis: Siti binti Ahmad", &r).as_deref(), Some("Siti binti Ahmad"));
        assert_eq!(byline_author("Written by J.R.R. Tolkien", &r).as_deref(), Some("J.R.R. Tolkien"));
    }

    #[test]
    fn byline_rejects_sentences() {
        let r = re();
        assert!(byline_author("By the time he came back, it was dark.", &r).is_none());
        assert!(byline_author("Oleh karena itu, dia pergi.", &r).is_none());
        assert!(byline_author("By 2020 everything changed", &r).is_none());
        assert!(byline_author("Bytes and bits", &r).is_none());
    }

    #[test]
    fn detects_indonesian_text() {
        let id = "<p>Aku tidak tahu apa yang akan terjadi, tapi malam itu dari jauh terdengar suara yang sudah lama aku kenal.</p>".repeat(3);
        assert!(looks_indonesian(&id));
        let en = "<p>I did not know what would happen, but that night a voice I had known for a long time came from far away.</p>".repeat(3);
        assert!(!looks_indonesian(&en));
        assert!(!looks_indonesian(&"<p>その夜、遠くから懐かしい声が聞こえた。</p>".repeat(20)));
        assert!(!looks_indonesian("<p>yang tidak</p>"));
    }

    #[test]
    fn language_codes() {
        assert_eq!(norm_lang("en-US"), "en-US");
        assert_eq!(norm_lang("en_us"), "en-US");
        assert_eq!(norm_lang("ID"), "id");
        assert_eq!(norm_lang("x-default"), "");
        assert_eq!(norm_lang(""), "");
        assert_eq!(norm_lang("id, en"), "id");
    }

    #[test]
    fn page_author_and_lang() {
        let body = "Kalimat panjang untuk memenuhi batas isi minimal halaman. ".repeat(8);
        let html = format!(
            "<html lang=\"en-US\"><head><title>Overshadowed</title></head><body><div><p>Overshadowed</p><p>By <b>Sutton E. Griggs</b>.</p><p>{}</p></div></body></html>",
            body
        );
        let pg = link_parse(&html, "https://standardebooks.org/ebooks/x/y/text/single-page").expect("halaman terbaca");
        assert_eq!(pg.author, "Sutton E. Griggs");
        assert_eq!(pg.lang, "en-US");
    }

    #[test]
    fn page_without_byline_keeps_site_name() {
        let body = "Kalimat panjang untuk memenuhi batas isi minimal halaman. ".repeat(8);
        let html = format!("<html><head><title>Judul</title></head><body><div><p>{}</p></div></body></html>", body);
        let pg = link_parse(&html, "https://contoh.org/cerita/1").expect("halaman terbaca");
        assert_eq!(pg.author, "contoh.org");
        assert_eq!(pg.lang, "");
    }

    #[test]
    fn walker_new_structures() {
        let para = "Kalimat isi bab yang cukup panjang untuk uji. ".repeat(5);
        let html = format!(
            "<html lang=\"en\"><head><title>T</title></head><body><main>\
<section><p>{p}</p><hr/><p>Teks <sup>2</sup> dan <span class=\"smallcaps\">kapital kecil</span>.</p></section>\
<section><p>{p}</p><table><tr><th>A</th><th>B</th></tr><tr><td>1</td><td>2</td></tr></table></section>\
<section><p>{p}</p><pre>baris satu\n  baris dua</pre></section>\
<section><p>{p}</p><aside>Iklan sampingan</aside><aside epub:type=\"footnote\"><p>Isi catatan</p></aside></section>\
</main></body></html>",
            p = para
        );
        let pg = link_parse(&html, "https://buku.example/baca").expect("halaman terbaca");
        assert!(pg.body.contains("<hr/>"));
        assert!(pg.body.contains("<sup>2</sup>"));
        assert!(pg.body.contains("<span class=\"sc\">kapital kecil</span>"));
        assert!(pg.body.contains("<table>"));
        assert!(pg.body.contains("<td><p>1</p>"));
        assert!(pg.body.contains("<pre>baris satu\n  baris dua</pre>"));
        assert!(!pg.body.contains("Iklan sampingan"));
        assert!(pg.body.contains("Isi catatan"));
    }

    #[test]
    fn walker_keeps_structure_notes_and_breaks() {
        let para = "Kalimat isi bab yang cukup panjang untuk uji. ".repeat(14);
        let html = format!(
            "<html lang=\"en\"><head><title>Buku</title></head><body><main>\
<section id=\"c1\"><h2>Satu</h2><p>{p}<a href=\"#note-1\" id=\"noteref-1\" epub:type=\"noteref\">1</a>.</p>\
<blockquote><p>Kutipan penting</p></blockquote>\
<p>Baris satu<br/>Baris dua<br/>Baris tiga</p></section>\
<section id=\"c2\"><h2>Dua</h2><p>{p}</p></section>\
<section id=\"endnotes\"><h2>Catatan</h2><ol><li id=\"note-1\" epub:type=\"endnote\"><p>Isi catatan <a href=\"#noteref-1\" epub:type=\"backlink\">\u{21a9}</a></p></li></ol></section>\
</main></body></html>",
            p = para
        );
        let pg = link_parse(&html, "https://buku.example/baca").expect("halaman terbaca");
        assert!(pg.body.contains("<h2>Satu</h2>"));
        assert!(pg.body.contains("<blockquote>"));
        assert!(pg.body.contains("<sup><a href=\"#note-1\" id=\"noteref-1\">1</a></sup>"));
        assert!(pg.body.contains("Baris satu<br/>Baris dua<br/>Baris tiga"));
        assert!(pg.body.contains("<li id=\"note-1\">"));
        assert!(pg.body.contains("<a href=\"#noteref-1\">"));
        assert!(!pg.body.contains("<sup><a href=\"#noteref-1\""));
        let parts = crate::wattpad::split_chapters("Buku", &pg.body);
        let titles: Vec<&str> = parts.iter().map(|p| p.0.as_str()).collect();
        assert_eq!(titles, vec!["Satu", "Dua", "Catatan"]);
    }

    #[test]
    fn long_lines_with_br_stay_separate_paragraphs() {
        let a = "Ini kalimat panjang pertama yang jelas lebih dari sembilan puluh huruf supaya tidak dianggap baris puisi. ";
        let b = "Ini kalimat panjang kedua yang juga lebih dari sembilan puluh huruf supaya tetap menjadi paragraf sendiri. ";
        let html = format!("<html><body><div><p>{}<br>{}<br><br>{}</p></div></body></html>", a, b, a.repeat(3));
        let pg = link_parse(&html, "https://contoh.org/x").expect("halaman terbaca");
        assert!(!pg.body.contains("<br/>"));
        assert!(pg.body.matches("<p>").count() >= 3);
    }

    #[test]
    fn colophon_is_centered_keeps_links_and_title() {
        let long = "Kalimat panjang untuk memenuhi batas isi minimal halaman. ".repeat(8);
        let html = format!(
            "<html><head><title>Buku</title></head><body><main><section id=\"c1\"><h2>Satu</h2><p>{}</p></section>\
<section><header><h2>Colophon</h2></header><p><i>X</i><br/>was by<br/><a href=\"https://a.org/x\">Nama</a>.</p><hr/><p>Dua</p></section><section id=\"c3\"><h2>Tiga</h2><p>{}</p></section></main></body></html>",
            long, long
        );
        let pg = link_parse(&html, "https://standardebooks.org/ebooks/x/y/text/single-page").expect("halaman terbaca");
        assert!(pg.body.contains("<h2>Colophon</h2>"));
        assert!(pg.body.contains("<p class=\"ctr\"><i>X</i><br/>was by<br/><a href=\"https://a.org/x\" class=\"ext\"><span class=\"sc\">Nama</span></a>.</p>"));
        assert!(!pg.body.contains("<p class=\"ctr\">Kalimat"));
    }
}
