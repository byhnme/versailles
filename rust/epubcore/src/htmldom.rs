//! Pohon HTML sederhana yang toleran, tanpa pustaka luar. Cukup untuk membaca halaman web dan isi cerita OS77
//! (mencari wadah teks, mengambil teks/atribut, menyerialisasi isi): tag yang tidak ditutup, tag yang salah letak,
//! komentar, dan entitas umum ditangani; bukan pengganti penuh parser HTML5.

pub struct Node {
    pub tag: String, // huruf kecil; kosong untuk simpul teks
    pub attrs: Vec<(String, String)>,
    pub text: String, // isi simpul teks (entitas sudah diurai)
    pub is_text: bool,
    pub kids: Vec<usize>,
    pub parent: usize, // usize::MAX untuk akar
    pub alive: bool,   // false bila sudah dibuang oleh prune
}

pub struct Dom {
    pub nodes: Vec<Node>, // nodes[0] = akar; urutan indeks = urutan dokumen
}

const VOID: &[&str] = &[
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
];

/// Tag pembuka yang otomatis menutup <p> yang masih terbuka.
const CLOSE_P: &[&str] = &[
    "p", "div", "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6", "table", "blockquote", "section", "article", "header",
    "footer", "nav", "aside", "form", "pre", "hr", "main", "figure", "dl", "dd", "dt",
];

/// Elemen yang memisahkan teks dengan spasi saat teks diambil.
const TEXT_BLOCKS: &[&str] = &[
    "p", "div", "section", "article", "li", "ul", "ol", "blockquote", "hr", "tr", "td", "th", "table", "h1", "h2", "h3", "h4",
    "h5", "h6", "pre", "form", "header", "footer", "nav", "aside", "main", "figure", "dl", "dt", "dd", "body", "html",
];

fn entity(name: &str) -> Option<String> {
    if let Some(num) = name.strip_prefix('#') {
        let n = if let Some(h) = num.strip_prefix('x').or_else(|| num.strip_prefix('X')) {
            u32::from_str_radix(h, 16).ok()?
        } else {
            num.parse::<u32>().ok()?
        };
        return char::from_u32(n).map(|c| c.to_string());
    }
    let s = match name {
        "amp" => "&",
        "lt" => "<",
        "gt" => ">",
        "quot" => "\"",
        "apos" => "'",
        "nbsp" => "\u{a0}",
        "hellip" => "…",
        "mdash" => "—",
        "ndash" => "–",
        "lsquo" => "‘",
        "rsquo" => "’",
        "ldquo" => "“",
        "rdquo" => "”",
        "copy" => "©",
        "laquo" => "«",
        "raquo" => "»",
        "middot" => "·",
        "bull" => "•",
        _ => return None,
    };
    Some(s.to_string())
}

/// Urai entitas HTML umum (&amp; &#39; &#x27; &nbsp; …). Yang tidak dikenal dibiarkan apa adanya.
pub fn decode(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(p) = rest.find('&') {
        out.push_str(&rest[..p]);
        let tail = &rest[p..];
        if let Some(semi) = tail.find(';') {
            if semi > 1 && semi <= 10 {
                if let Some(ch) = entity(&tail[1..semi]) {
                    out.push_str(&ch);
                    rest = &tail[semi + 1..];
                    continue;
                }
            }
        }
        out.push('&');
        rest = &tail[1..];
    }
    out.push_str(rest);
    out
}

/// Escape teks untuk disisipkan ke HTML (nbsp menjadi &nbsp;).
pub fn esc(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('\u{a0}', "&nbsp;")
}

/// Escape nilai atribut.
pub fn esc_attr(s: &str) -> String {
    esc(s).replace('"', "&quot;")
}

fn esc_xml(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn esc_attr_xml(s: &str) -> String {
    esc_xml(s).replace('"', "&quot;")
}

fn add_text(nodes: &mut Vec<Node>, stack: &[usize], t: String) {
    if t.is_empty() {
        return;
    }
    let parent = *stack.last().unwrap_or(&0);
    let idx = nodes.len();
    nodes.push(Node { tag: String::new(), attrs: Vec::new(), text: t, is_text: true, kids: Vec::new(), parent, alive: true });
    nodes[parent].kids.push(idx);
}

impl Dom {
    pub fn parse(html: &str) -> Dom {
        let mut nodes: Vec<Node> = vec![Node {
            tag: "#root".to_string(),
            attrs: Vec::new(),
            text: String::new(),
            is_text: false,
            kids: Vec::new(),
            parent: usize::MAX,
            alive: true,
        }];
        let mut stack: Vec<usize> = vec![0];
        let b = html.as_bytes();
        let n = b.len();
        let mut i = 0usize;
        while i < n {
            if b[i] != b'<' {
                let j = match html[i..].find('<') {
                    Some(p) => i + p,
                    None => n,
                };
                add_text(&mut nodes, &stack, decode(&html[i..j]));
                i = j;
                continue;
            }
            // komentar
            if html[i..].starts_with("<!--") {
                i = match html[i + 4..].find("-->") {
                    Some(p) => i + 4 + p + 3,
                    None => n,
                };
                continue;
            }
            // doctype / instruksi pemrosesan
            if i + 1 < n && (b[i + 1] == b'!' || b[i + 1] == b'?') {
                i = match html[i..].find('>') {
                    Some(p) => i + p + 1,
                    None => n,
                };
                continue;
            }
            // tag penutup
            if i + 1 < n && b[i + 1] == b'/' {
                let end = match html[i..].find('>') {
                    Some(p) => i + p,
                    None => n,
                };
                let name = html[i + 2..end].trim().to_ascii_lowercase();
                if let Some(pos) = stack.iter().rposition(|&s| s != 0 && nodes[s].tag == name) {
                    stack.truncate(pos);
                }
                i = if end < n { end + 1 } else { n };
                continue;
            }
            // tag pembuka
            if i + 1 < n && b[i + 1].is_ascii_alphabetic() {
                let mut j = i + 1;
                while j < n && !b[j].is_ascii_whitespace() && b[j] != b'/' && b[j] != b'>' {
                    j += 1;
                }
                let name = html[i + 1..j].to_ascii_lowercase();
                let mut attrs: Vec<(String, String)> = Vec::new();
                let mut self_close = false;
                loop {
                    while j < n && b[j].is_ascii_whitespace() {
                        j += 1;
                    }
                    if j >= n {
                        break;
                    }
                    if b[j] == b'>' {
                        j += 1;
                        break;
                    }
                    if b[j] == b'/' {
                        self_close = true;
                        j += 1;
                        continue;
                    }
                    self_close = false;
                    let s = j;
                    while j < n && !b[j].is_ascii_whitespace() && b[j] != b'=' && b[j] != b'>' && b[j] != b'/' {
                        j += 1;
                    }
                    if j == s {
                        j += 1; // hanya mungkin '=' (ASCII); cegah putaran tanpa akhir
                        continue;
                    }
                    let key = html[s..j].to_ascii_lowercase();
                    while j < n && b[j].is_ascii_whitespace() {
                        j += 1;
                    }
                    let mut val = String::new();
                    if j < n && b[j] == b'=' {
                        j += 1;
                        while j < n && b[j].is_ascii_whitespace() {
                            j += 1;
                        }
                        if j < n && (b[j] == b'"' || b[j] == b'\'') {
                            let q = b[j];
                            let vs = j + 1;
                            let mut k = vs;
                            while k < n && b[k] != q {
                                k += 1;
                            }
                            val = decode(&html[vs..k]);
                            j = if k < n { k + 1 } else { n };
                        } else {
                            let vs = j;
                            while j < n && !b[j].is_ascii_whitespace() && b[j] != b'>' {
                                j += 1;
                            }
                            val = decode(&html[vs..j]);
                        }
                    }
                    attrs.push((key, val));
                }
                // penutupan otomatis <p> dan <li>
                if let Some(&top) = stack.last() {
                    let tt = nodes[top].tag.as_str();
                    if (tt == "p" && CLOSE_P.contains(&name.as_str())) || (tt == "li" && name == "li") {
                        stack.pop();
                    }
                }
                let parent = *stack.last().unwrap_or(&0);
                let idx = nodes.len();
                nodes.push(Node { tag: name.clone(), attrs, text: String::new(), is_text: false, kids: Vec::new(), parent, alive: true });
                nodes[parent].kids.push(idx);
                if name == "script" || name == "style" {
                    // isi mentah sampai tag penutupnya
                    let hay = &html[j..];
                    let nb = name.as_bytes();
                    let mut pos = n;
                    for (p, _) in hay.match_indices("</") {
                        let hb = hay.as_bytes();
                        if p + 2 + nb.len() <= hb.len() && hb[p + 2..p + 2 + nb.len()].eq_ignore_ascii_case(nb) {
                            pos = j + p;
                            break;
                        }
                    }
                    i = match html[pos..].find('>') {
                        Some(p) => pos + p + 1,
                        None => n,
                    };
                    continue;
                }
                let is_void = VOID.contains(&name.as_str());
                if !(is_void || self_close) && stack.len() < 400 {
                    stack.push(idx);
                }
                i = j;
                continue;
            }
            // '<' biasa di tengah teks
            add_text(&mut nodes, &stack, "<".to_string());
            i += 1;
        }
        Dom { nodes }
    }

    /// Buang semua elemen ber-tag [tags] beserta isinya dari pohon.
    pub fn prune(&mut self, tags: &[&str]) {
        let skip: Vec<bool> = self.nodes.iter().map(|n| !n.is_text && tags.contains(&n.tag.as_str())).collect();
        for n in self.nodes.iter_mut() {
            n.kids.retain(|&k| !skip[k]);
        }
        let mut alive = vec![false; self.nodes.len()];
        let mut st: Vec<usize> = vec![0];
        while let Some(i) = st.pop() {
            alive[i] = true;
            for &k in &self.nodes[i].kids {
                st.push(k);
            }
        }
        for (i, n) in self.nodes.iter_mut().enumerate() {
            n.alive = alive[i];
        }
    }

    /// Semua elemen (bukan teks) yang masih ada, menurut urutan dokumen.
    pub fn elements(&self) -> impl Iterator<Item = usize> + '_ {
        (1..self.nodes.len()).filter(move |&i| !self.nodes[i].is_text && self.nodes[i].alive)
    }

    pub fn attr(&self, idx: usize, k: &str) -> Option<&str> {
        self.nodes[idx].attrs.iter().find(|(a, _)| a == k).map(|(_, v)| v.as_str())
    }

    pub fn has_ancestor(&self, idx: usize, tags: &[&str]) -> bool {
        let mut p = self.nodes[idx].parent;
        while p != usize::MAX {
            if tags.contains(&self.nodes[p].tag.as_str()) {
                return true;
            }
            p = self.nodes[p].parent;
        }
        false
    }

    /// Teks di bawah [idx] dengan spasi dirapikan; elemen blok dan <br> memisahkan teks dengan spasi.
    pub fn text(&self, idx: usize) -> String {
        let mut out = String::new();
        self.collect(idx, &mut out);
        out.split_whitespace().collect::<Vec<&str>>().join(" ")
    }

    fn collect(&self, idx: usize, out: &mut String) {
        let n = &self.nodes[idx];
        if n.is_text {
            out.push_str(&n.text);
            return;
        }
        let blk = n.tag == "br" || TEXT_BLOCKS.contains(&n.tag.as_str());
        if blk {
            out.push(' ');
        }
        for &k in &n.kids {
            self.collect(k, out);
        }
        if blk {
            out.push(' ');
        }
    }

    /// Isi elemen [idx] sebagai XHTML (tag tanpa anak ditulis `<x />`).
    pub fn inner_xml(&self, idx: usize) -> String {
        let mut o = String::new();
        for &k in &self.nodes[idx].kids {
            self.ser(k, &mut o);
        }
        o
    }

    fn ser(&self, idx: usize, o: &mut String) {
        let n = &self.nodes[idx];
        if n.is_text {
            o.push_str(&esc_xml(&n.text));
            return;
        }
        o.push('<');
        o.push_str(&n.tag);
        for (k, v) in &n.attrs {
            o.push(' ');
            o.push_str(k);
            o.push_str("=\"");
            o.push_str(&esc_attr_xml(v));
            o.push('"');
        }
        if n.kids.is_empty() {
            o.push_str(" />");
            return;
        }
        o.push('>');
        for &k in &n.kids {
            self.ser(k, o);
        }
        o.push_str("</");
        o.push_str(&n.tag);
        o.push('>');
    }
}
