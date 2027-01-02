//! Port dari MainActivity.centerHints: tandai <p>/<h1-6>/<blockquote>/<div> yang tampil rata tengah
//! (lewat CSS, atribut align, atau nama class/id seperti cover/judul/penulis) dengan pembungkus <ctr>.
//! Pembacaan berkas CSS tertaut tetap di Kotlin; isinya dikirim lewat `linked_css`.
//! Regex Java memakai backreference (</\1>) yang tidak ada di crate regex, jadi penutup dicari manual.

use regex::Regex;
use std::collections::HashSet;

struct Ctx {
    classes: HashSet<String>,
    tags: HashSet<String>,
    name_hint: Regex,
    align_re: Regex,
    center_re: Regex,
    class_re: Regex,
    id_re: Regex,
    /// Aturan turunan: (id atau nilai epub:type induk, tag anak) yang rata tengah, mis. `#colophon p`, `section[epub|type~="colophon"] p`.
    scoped: Vec<(String, bool, HashSet<String>)>,
    /// Kelas wadah (section/article/aside/main/header/footer/body) yang aturannya `text-align:center`: paragraf dan judul di dalamnya ikut rata tengah (pewarisan CSS).
    containers: HashSet<String>,
    /// Kelas yang CSS-nya terang-terangan BUKAN rata tengah (kiri/kanan/justify): tebakan dari nama kelas tidak berlaku.
    not_center: HashSet<String>,
}

impl Ctx {
    fn new(css: &str) -> Ctx {
        let center_re = Regex::new(r"(?i)text-align\s*:\s*center").unwrap();
        let rule_re = Regex::new(r"([^{}]+)\{([^}]*)\}").unwrap();
        let cls_sel = Regex::new(r"^[a-zA-Z0-9]*\.([A-Za-z0-9_-]+)$").unwrap();
        let tag_sel = Regex::new(r"^[a-zA-Z][a-zA-Z0-9]*$").unwrap();
        let id_scope = Regex::new(r"^(?:[a-zA-Z]+)?#([A-Za-z0-9_-]+)\s+(p|h[1-6]|blockquote|div)$").unwrap();
        let type_scope = Regex::new(r#"^(?:[a-zA-Z]+)?\[epub\|type[~|^$*]?=["']?([A-Za-z0-9_-]+)["']?\]\s+(p|h[1-6]|blockquote|div)$"#).unwrap();
        let cont_sel = Regex::new(r"^(?:section|article|aside|main|header|footer|body)\.([A-Za-z0-9_-]+)$").unwrap();
        let mut containers: HashSet<String> = HashSet::new();
        let mut classes = HashSet::new();
        let mut tags = HashSet::new();
        let mut scoped: Vec<(String, bool, HashSet<String>)> = Vec::new();
        let mut add_scoped = |key: &str, is_id: bool, tag: &str| {
            let tag = tag.to_ascii_lowercase();
            if let Some(e) = scoped.iter_mut().find(|e| e.0 == key && e.1 == is_id) {
                e.2.insert(tag);
            } else {
                let mut h = HashSet::new();
                h.insert(tag);
                scoped.push((key.to_string(), is_id, h));
            }
        };
        let other_re = Regex::new(r"(?i)text-align\s*:\s*(left|right|justify|start|end)").unwrap();
        let last_cls = Regex::new(r"(?:^|[\s>+~])[a-zA-Z0-9]*\.([A-Za-z0-9_-]+)$").unwrap();
        let mut not_center: HashSet<String> = HashSet::new();
        for c in rule_re.captures_iter(css) {
            if other_re.is_match(&c[2]) {
                for sel in c[1].split(',') {
                    if let Some(m) = last_cls.captures(sel.trim()) {
                        not_center.insert(m[1].to_string());
                    }
                }
            }
            if center_re.is_match(&c[2]) {
                for sel in c[1].split(',') {
                    let sel = sel.trim();
                    let sel = sel.rsplit('\n').next().unwrap_or(sel).trim();
                    if let Some(m) = id_scope.captures(sel) {
                        add_scoped(&m[1], true, &m[2]);
                    } else if let Some(m) = type_scope.captures(sel) {
                        add_scoped(&m[1], false, &m[2]);
                    } else if let Some(m) = cont_sel.captures(sel) {
                        containers.insert(m[1].to_string());
                        classes.insert(m[1].to_string());
                    } else if let Some(m) = cls_sel.captures(sel) {
                        classes.insert(m[1].to_string());
                    } else if tag_sel.is_match(sel) {
                        tags.insert(sel.to_ascii_lowercase());
                    }
                }
            }
        }
        Ctx {
            scoped,
            containers,
            not_center,
            classes,
            tags,
            name_hint: Regex::new(r"(?i)cover|sampul|judul|title|author|penulis|byline").unwrap(),
            align_re: Regex::new(r#"(?i)\balign\s*=\s*["']center["']"#).unwrap(),
            center_re,
            class_re: Regex::new(r#"\bclass\s*=\s*["']([^"']*)["']"#).unwrap(),
            id_re: Regex::new(r#"\bid\s*=\s*["']([^"']*)["']"#).unwrap(),
        }
    }

    fn needs(&self, tag: &str, at: &str) -> bool {
        let probe = format!("<x {}>", at);
        let class = self.class_re.captures(&probe).map(|c| c[1].to_string()).unwrap_or_default();
        let id = self.id_re.captures(&probe).map(|c| c[1].to_string()).unwrap_or_default();
        if self.align_re.is_match(at)
            || self.center_re.is_match(at)
            || class.split_whitespace().any(|n| self.classes.contains(n))
        {
            return true;
        }
        if class.split_whitespace().any(|n| self.not_center.contains(n)) {
            return false;
        }
        // "toc-item-title" atau "has-no-author" bukan judul/penulis: jangan ditebak rata tengah
        self.tags.contains(&tag.to_ascii_lowercase())
            || class
                .split_whitespace()
                .any(|n| !n.starts_with("toc-") && !n.starts_with("has-") && self.name_hint.is_match(n))
            || self.name_hint.is_match(&id)
    }
}

/// Huruf awal besar (drop cap): kelas yang di CSS buku sekaligus `float:left` dan berukuran >= 150% ditandai <dc>.
fn mark_drop_caps(html: &str, css: &str) -> String {
    let rule_re = Regex::new(r"([^{}]+)\{([^}]*)\}").unwrap();
    let float_re = Regex::new(r"(?i)float\s*:\s*left").unwrap();
    let big_re = Regex::new(r"(?i)font-size\s*:\s*(?:(?:1[5-9]\d|[2-9]\d\d)%|(?:1\.[5-9]\d*|[2-9](?:\.\d+)?)r?em)").unwrap();
    let cls_re = Regex::new(r"\.([A-Za-z0-9_-]+)").unwrap();
    let mut floated: HashSet<String> = HashSet::new();
    let mut big: HashSet<String> = HashSet::new();
    for c in rule_re.captures_iter(css) {
        let (f, b) = (float_re.is_match(&c[2]), big_re.is_match(&c[2]));
        if !f && !b {
            continue;
        }
        for sel in c[1].split(',') {
            let last = sel.split_whitespace().last().unwrap_or("");
            if let Some(m) = cls_re.captures(last) {
                if f {
                    floated.insert(m[1].to_string());
                }
                if b {
                    big.insert(m[1].to_string());
                }
            }
        }
    }
    let span_re = Regex::new(r#"(?is)(<span\b[^>]*\bclass\s*=\s*["']([^"']*)["'][^>]*>)((?:<span\b[^>]*>[^<]{0,2}</span>)?[^<]{1,3})</span>"#).unwrap();
    let tag_re = Regex::new(r"<[^>]*>").unwrap();
    span_re
        .replace_all(html, |c: &regex::Captures| {
            let hit = c[2].split_whitespace().any(|n| {
                n.eq_ignore_ascii_case("dropcap") || n.eq_ignore_ascii_case("drop-cap") || (floated.contains(n) && big.contains(n))
            });
            if hit {
                format!("{}<dc>{}</dc></span>", &c[1], tag_re.replace_all(&c[3], ""))
            } else {
                c[0].to_string()
            }
        })
        .into_owned()
}

/// Rentang [awal, akhir) elemen pembungkus (id atau epub:type) yang aturan turunannya rata tengah, beserta tag anak yang terkena.
fn scoped_regions(ctx: &Ctx, raw: &str) -> Vec<(usize, usize, HashSet<String>)> {
    let open_any = Regex::new(r"(?is)<([a-zA-Z][a-zA-Z0-9]*)\b([^>]*)>").unwrap();
    let id_re = Regex::new(r#"\bid\s*=\s*["']([^"']*)["']"#).unwrap();
    let ty_re = Regex::new(r#"epub:type\s*=\s*["']([^"']*)["']"#).unwrap();
    let cl_re = Regex::new(r#"\bclass\s*=\s*["']([^"']*)["']"#).unwrap();
    let lower = raw.to_ascii_lowercase();
    let mut out = Vec::new();
    if ctx.scoped.is_empty() && ctx.containers.is_empty() {
        return out;
    }
    for c in open_any.captures_iter(raw) {
        let m0 = c.get(0).unwrap();
        let tag = c[1].to_ascii_lowercase();
        let at = c.get(2).unwrap().as_str();
        if at.trim_end().ends_with('/') {
            continue;
        }
        let id = id_re.captures(at).map(|x| x[1].to_string()).unwrap_or_default();
        let types: Vec<String> = ty_re.captures(at).map(|x| x[1].split_whitespace().map(|s| s.to_string()).collect()).unwrap_or_default();
        let mut hit: HashSet<String> = HashSet::new();
        for (key, is_id, tgs) in &ctx.scoped {
            if (*is_id && !id.is_empty() && &id == key) || (!*is_id && types.iter().any(|t| t == key)) {
                hit.extend(tgs.iter().cloned());
            }
        }
        if !ctx.containers.is_empty() && matches!(tag.as_str(), "section" | "article" | "aside" | "main" | "header" | "footer" | "body") {
            if let Some(cm) = cl_re.captures(at) {
                if cm[1].split_whitespace().any(|n| ctx.containers.contains(n)) {
                    for t in ["p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote"] {
                        hit.insert(t.to_string());
                    }
                }
            }
        }
        if hit.is_empty() {
            continue;
        }
        // penutup yang seimbang untuk tag yang sama
        let open_pat = format!("<{}", tag);
        let close_pat = format!("</{}>", tag);
        let mut depth = 1i32;
        let mut p = m0.end();
        let mut end = raw.len();
        while p < lower.len() {
            let no = lower[p..].find(&open_pat).map(|r| p + r);
            let nc = lower[p..].find(&close_pat).map(|r| p + r);
            match (no, nc) {
                (Some(o), Some(cl)) if o < cl => {
                    let nxt = lower.as_bytes().get(o + open_pat.len()).copied().unwrap_or(b'>');
                    if nxt == b' ' || nxt == b'>' || nxt == b'\n' || nxt == b'\t' || nxt == b'/' {
                        depth += 1;
                    }
                    p = o + open_pat.len();
                }
                (_, Some(cl)) => {
                    depth -= 1;
                    p = cl + close_pat.len();
                    if depth == 0 {
                        end = cl;
                        break;
                    }
                }
                _ => break,
            }
        }
        out.push((m0.end(), end, hit));
    }
    out
}

pub fn center_hints(raw: &str, linked_css: &str) -> String {
    // CSS = isi semua <style> (digabung baris baru) + isi berkas CSS tertaut
    let style_re = Regex::new(r"(?is)<style\b[^>]*>(.*?)</style>").unwrap();
    let mut css = style_re
        .captures_iter(raw)
        .map(|c| c[1].to_string())
        .collect::<Vec<String>>()
        .join("\n");
    css.push_str(linked_css);
    let ctx = Ctx::new(&css);
    let regions = scoped_regions(&ctx, raw);
    let in_region = |pos: usize, tag: &str| -> bool {
        let tl = tag.to_ascii_lowercase();
        regions.iter().any(|(a, b, t)| pos >= *a && pos < *b && t.contains(&tl))
    };

    // 1) <p>, <h1-6>, <blockquote>: bungkus isinya dengan <ctr>
    let open_re = Regex::new(r"(?is)<(p|h[1-6]|blockquote)\b([^>]*)>").unwrap();
    let lower = raw.to_ascii_lowercase();
    let mut out = String::with_capacity(raw.len() + 64);
    let mut copied = 0usize;
    let mut pos = 0usize;
    while pos <= raw.len() {
        let c = match open_re.captures_at(raw, pos) {
            Some(c) => c,
            None => break,
        };
        let m0 = c.get(0).unwrap();
        let (start, end) = (m0.start(), m0.end());
        let t = c.get(1).unwrap().as_str();
        let at = c.get(2).unwrap().as_str();
        let closer = format!("</{}>", t.to_ascii_lowercase());
        match lower[end..].find(&closer) {
            Some(rel) => {
                let cs = end + rel;
                let ce = cs + closer.len();
                out.push_str(&raw[copied..start]);
                if ctx.needs(t, at) || in_region(start, t) {
                    out.push_str(&format!("<{}{}><ctr>{}</ctr></{}>", t, at, &raw[end..cs], t));
                } else {
                    out.push_str(&raw[start..ce]);
                }
                copied = ce;
                pos = ce;
            }
            None => {
                pos = end;
            }
        }
    }
    out.push_str(&raw[copied..]);

    // 2) <div> yang tidak memuat div lain di dalamnya (mis. <div class="img">)
    let div_re = Regex::new(r"(?i)<div\b([^>]*)>").unwrap();
    let out_l = out.to_ascii_lowercase();
    let mut ins: Vec<(usize, &'static str)> = Vec::new();
    for c in div_re.captures_iter(&out) {
        let m0 = c.get(0).unwrap();
        let at = c.get(1).unwrap().as_str();
        if !ctx.needs("div", at) {
            continue;
        }
        let from = m0.end();
        let close = match out_l[from..].find("</div>") {
            Some(r) => from + r,
            None => continue,
        };
        if close <= from {
            continue;
        }
        if let Some(r) = out_l[from..].find("<div") {
            if from + r < close {
                continue;
            }
        }
        ins.push((from, "<ctr>"));
        ins.push((close, "</ctr>"));
    }
    if !ins.is_empty() {
        ins.sort_by(|a, b| b.0.cmp(&a.0));
        for (p, s) in ins {
            out.insert_str(p, s);
        }
    }
    // huruf kapital kecil dari CSS buku (font-variant: small-caps) ditandai <sc>; pembaca yang menggambarnya
    crate::smallcaps::apply(&mark_drop_caps(&out, &css), &css)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn class_name_hint_wraps_paragraph() {
        assert_eq!(
            center_hints(r#"<p class="cover">x</p>"#, ""),
            r#"<p class="cover"><ctr>x</ctr></p>"#
        );
    }

    #[test]
    fn closer_is_case_insensitive_and_keeps_open_case() {
        assert_eq!(
            center_hints(r#"<P class="cover">x</p>"#, ""),
            r#"<P class="cover"><ctr>x</ctr></P>"#
        );
    }

    #[test]
    fn css_class_center_in_style_block() {
        let h = r#"<style>.mid{text-align:center}</style><p class="mid">a</p><p>b</p>"#;
        assert_eq!(
            center_hints(h, ""),
            r#"<style>.mid{text-align:center}</style><p class="mid"><ctr>a</ctr></p><p>b</p>"#
        );
    }

    #[test]
    fn css_tag_selector_and_class_in_same_rule() {
        let h = "<style>h1, p.x {text-align: center}</style><h1>T</h1><p>b</p>";
        assert_eq!(
            center_hints(h, ""),
            "<style>h1, p.x {text-align: center}</style><h1><ctr>T</ctr></h1><p>b</p>"
        );
    }

    #[test]
    fn inline_style_center() {
        assert_eq!(
            center_hints(r#"<p style="text-align:center">a</p>"#, ""),
            r#"<p style="text-align:center"><ctr>a</ctr></p>"#
        );
    }

    #[test]
    fn linked_css_is_used() {
        assert_eq!(
            center_hints(r#"<p class="k">a</p>"#, "\n.k{text-align:center}"),
            r#"<p class="k"><ctr>a</ctr></p>"#
        );
    }

    #[test]
    fn toc_classes_are_not_guessed_as_centered() {
        let h = r#"<div class="toc-item has-no-author"><p class="toc-content toc-item-title">a</p></div>"#;
        assert_eq!(center_hints(h, "p.toc-content{text-align:left}"), h);
    }

    #[test]
    fn floated_big_first_letter_is_marked() {
        let h = r#"<p><span class="first-letter first-letter-a">A</span>ndrei</p>"#;
        let css = ".x p span.first-letter{float:left} .x p span.first-letter{font-size:400%}";
        assert!(center_hints(h, css).contains("<dc>A</dc></span>ndrei"));
    }

    #[test]
    fn plain_paragraph_unchanged() {
        let h = "<p>a</p><p>b</p>";
        assert_eq!(center_hints(h, ""), h);
    }

    #[test]
    fn div_without_nested_div_is_wrapped() {
        assert_eq!(
            center_hints(r#"<div class="cover"><img src="a.png"/></div>"#, ""),
            r#"<div class="cover"><ctr><img src="a.png"/></ctr></div>"#
        );
    }

    #[test]
    fn div_with_nested_div_is_left_alone() {
        let h = r#"<div class="cover"><div>x</div></div>"#;
        assert_eq!(center_hints(h, ""), h);
    }

    #[test]
    fn scoped_id_selector_centers_children() {
        let h = r#"<section id="colophon"><p>a<br/>b</p></section><section id="x"><p>c</p></section>"#;
        let out = center_hints(h, "#colophon p{text-align:center}");
        assert!(out.contains("<p><ctr>a<br/>b</ctr></p>"));
        assert!(out.contains("<p>c</p>"));
    }

    #[test]
    fn scoped_epub_type_selector_centers_children() {
        let h = r#"<section epub:type="colophon z"><p>a</p></section><p>b</p>"#;
        let out = center_hints(h, "section[epub|type~=\"colophon\"] p{text-align:center}");
        assert!(out.contains("<p><ctr>a</ctr></p>"));
        assert!(out.contains("<p>b</p>"));
    }

    #[test]
    fn container_class_centers_descendant_paragraphs() {
        let css = "section.epub-type-contains-word-colophon,\nsection.epub-type-contains-word-imprint{\n\ttext-align: center;\n}\n";
        let raw = "<section class=\"epub-type-contains-word-colophon\"><header><h2>Colophon</h2></header><p>Isi</p></section><section class=\"lain\"><p>Biasa</p></section>";
        let out = center_hints(raw, css);
        assert!(out.contains("<p><ctr>Isi</ctr></p>"));
        assert!(out.contains("<p>Biasa</p>"));
    }
}
