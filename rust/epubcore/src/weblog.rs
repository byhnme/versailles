//! Catatan browser: riwayat halaman dan riwayat unduhan. Satu berkas JSON per catatan (larik objek); tiap objek wajib punya "id" (teks)
//! dan "ts" (waktu, milidetik). Isi disimpan di memori dan ditulis ke berkas tiap beberapa perubahan (atau saat flush/hapus).

use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::sync::Mutex;

struct Store {
    items: Vec<Value>,
    dirty: u32,
}

static STORES: Mutex<Option<HashMap<String, Store>>> = Mutex::new(None);

fn with_store<T>(path: &str, f: impl FnOnce(&mut Store) -> T) -> Option<T> {
    let mut g = STORES.lock().unwrap_or_else(|e| e.into_inner());
    let map = g.get_or_insert_with(HashMap::new);
    if !map.contains_key(path) {
        let items = std::fs::read_to_string(path)
            .ok()
            .and_then(|t| serde_json::from_str::<Vec<Value>>(&t).ok())
            .unwrap_or_default();
        map.insert(path.to_string(), Store { items, dirty: 0 });
    }
    let st = map.get_mut(path)?;
    Some(f(st))
}

fn write_store(path: &str, st: &mut Store) -> bool {
    let data = match serde_json::to_string(&st.items) {
        Ok(d) => d,
        Err(_) => return false,
    };
    let tmp = format!("{}.tmp", path);
    if std::fs::write(&tmp, data).is_err() {
        return false;
    }
    if std::fs::rename(&tmp, path).is_err() {
        return false;
    }
    st.dirty = 0;
    true
}

fn ts_of(v: &Value) -> i64 {
    v.get("ts").and_then(|x| x.as_i64()).unwrap_or(0)
}

fn id_of(v: &Value) -> &str {
    v.get("id").and_then(|x| x.as_str()).unwrap_or("")
}

fn merge(cur: &mut Value, patch: &Map<String, Value>, bump: bool) {
    if let Some(o) = cur.as_object_mut() {
        for (k, v) in patch {
            if k == "n" {
                continue;
            }
            if let Some(s) = v.as_str() {
                if s.is_empty() && o.contains_key(k) {
                    continue; // jangan hapus judul/alamat yang sudah ada dengan teks kosong
                }
            }
            o.insert(k.clone(), v.clone());
        }
        if bump {
            let n = o.get("n").and_then(|x| x.as_i64()).unwrap_or(0);
            o.insert("n".to_string(), json!(n + 1));
        }
    }
}

fn trim(st: &mut Store, cap: usize) {
    if st.items.len() <= cap {
        return;
    }
    st.items.sort_by_key(ts_of);
    let extra = st.items.len() - cap;
    st.items.drain(0..extra);
}

/// Tambah catatan, atau gabungkan ke catatan ber-id sama. [bump] menaikkan hitungan kunjungan "n". [cap] > 0 membatasi jumlah catatan (yang tertua dibuang).
pub fn upsert(path: &str, entry: &str, bump: bool, cap: usize) -> bool {
    let obj = match serde_json::from_str::<Value>(entry) {
        Ok(Value::Object(o)) => o,
        _ => return false,
    };
    let id = match obj.get("id").and_then(|x| x.as_str()) {
        Some(s) if !s.is_empty() => s.to_string(),
        _ => return false,
    };
    with_store(path, |st| {
        match st.items.iter_mut().find(|it| id_of(it) == id) {
            Some(cur) => merge(cur, &obj, bump),
            None => {
                let mut o = obj.clone();
                o.insert("n".to_string(), json!(1));
                st.items.push(Value::Object(o));
            }
        }
        if cap > 0 {
            trim(st, cap);
        }
        st.dirty += 1;
        if st.dirty >= 10 {
            write_store(path, st);
        }
        true
    })
    .unwrap_or(false)
}

/// Ubah sebagian isi catatan yang sudah ada (tanpa membuat baru). true bila catatannya ditemukan.
pub fn patch(path: &str, id: &str, patch_json: &str) -> bool {
    let obj = match serde_json::from_str::<Value>(patch_json) {
        Ok(Value::Object(o)) => o,
        _ => return false,
    };
    with_store(path, |st| match st.items.iter_mut().find(|it| id_of(it) == id) {
        Some(cur) => {
            merge(cur, &obj, false);
            write_store(path, st);
            true
        }
        None => false,
    })
    .unwrap_or(false)
}

/// Daftar catatan (JSON), terbaru dulu; [query] menyaring judul/alamat/nama; tiap catatan diberi "day" (hari ke-n sejak 1970 pada zona waktu [tz_min] menit).
pub fn list(path: &str, query: &str, limit: usize, tz_min: i64) -> String {
    let q = query.trim().to_lowercase();
    let mut out: Vec<Value> = with_store(path, |st| {
        st.items.iter().filter(|it| q.is_empty() || matches_query(it, &q)).cloned().collect::<Vec<Value>>()
    })
    .unwrap_or_default();
    out.sort_by(|a, b| ts_of(b).cmp(&ts_of(a)));
    if limit > 0 && out.len() > limit {
        out.truncate(limit);
    }
    for it in out.iter_mut() {
        let t = ts_of(it);
        if let Some(o) = it.as_object_mut() {
            o.insert("day".to_string(), json!((t + tz_min * 60_000).div_euclid(86_400_000)));
        }
    }
    serde_json::to_string(&out).unwrap_or_else(|_| "[]".to_string())
}

fn matches_query(v: &Value, q: &str) -> bool {
    for k in ["title", "url", "name"] {
        if let Some(s) = v.get(k).and_then(|x| x.as_str()) {
            if s.to_lowercase().contains(q) {
                return true;
            }
        }
    }
    false
}

pub fn remove(path: &str, id: &str) -> bool {
    with_store(path, |st| {
        let before = st.items.len();
        st.items.retain(|it| id_of(it) != id);
        let removed = st.items.len() != before;
        if removed {
            write_store(path, st);
        }
        removed
    })
    .unwrap_or(false)
}

pub fn clear(path: &str) -> bool {
    with_store(path, |st| {
        st.items.clear();
        write_store(path, st)
    })
    .unwrap_or(false)
}

pub fn flush(path: &str) -> bool {
    with_store(path, |st| if st.dirty > 0 { write_store(path, st) } else { true }).unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str) -> String {
        let p = std::env::temp_dir().join(format!("fv_weblog_test_{}_{}.json", name, std::process::id()));
        let _ = std::fs::remove_file(&p);
        p.to_string_lossy().to_string()
    }

    #[test]
    fn upsert_merges_and_counts() {
        let p = tmp("merge");
        assert!(upsert(&p, r#"{"id":"https://a.b/","url":"https://a.b/","title":"Judul","ts":1000}"#, true, 100));
        assert!(upsert(&p, r#"{"id":"https://a.b/","url":"https://a.b/","title":"","ts":2000}"#, true, 100));
        let v: Vec<Value> = serde_json::from_str(&list(&p, "", 10, 0)).unwrap();
        assert_eq!(v.len(), 1);
        assert_eq!(v[0]["title"], "Judul");
        assert_eq!(v[0]["ts"], 2000);
        assert_eq!(v[0]["n"], 2);
        let _ = std::fs::remove_file(&p);
    }

    #[test]
    fn list_sorted_filtered_and_day() {
        let p = tmp("list");
        assert!(upsert(&p, r#"{"id":"1","url":"https://x.org/a","title":"Kucing","ts":86400000}"#, true, 0));
        assert!(upsert(&p, r#"{"id":"2","url":"https://y.org/b","title":"Anjing","ts":172800000}"#, true, 0));
        let v: Vec<Value> = serde_json::from_str(&list(&p, "", 10, 0)).unwrap();
        assert_eq!(v[0]["id"], "2");
        assert_eq!(v[0]["day"], 2);
        assert_eq!(v[1]["day"], 1);
        let f: Vec<Value> = serde_json::from_str(&list(&p, "kuc", 10, 0)).unwrap();
        assert_eq!(f.len(), 1);
        assert_eq!(f[0]["id"], "1");
        // zona waktu +7 jam menggeser hari untuk waktu 20:00 UTC
        assert!(upsert(&p, r#"{"id":"3","url":"https://z.org","title":"Z","ts":72000000}"#, true, 0));
        let g: Vec<Value> = serde_json::from_str(&list(&p, "z.org", 10, 420)).unwrap();
        assert_eq!(g[0]["day"], 1);
        let _ = std::fs::remove_file(&p);
    }

    #[test]
    fn cap_drops_oldest() {
        let p = tmp("cap");
        for i in 0..5 {
            let e = format!(r#"{{"id":"{}","title":"t","ts":{}}}"#, i, 1000 + i);
            assert!(upsert(&p, &e, true, 3));
        }
        let v: Vec<Value> = serde_json::from_str(&list(&p, "", 10, 0)).unwrap();
        assert_eq!(v.len(), 3);
        assert_eq!(v[0]["id"], "4");
        assert_eq!(v[2]["id"], "2");
        let _ = std::fs::remove_file(&p);
    }

    #[test]
    fn patch_remove_clear_and_persist() {
        let p = tmp("persist");
        assert!(upsert(&p, r#"{"id":"d1","name":"buku.epub","status":"berjalan","ts":5}"#, false, 0));
        assert!(patch(&p, "d1", r#"{"status":"selesai"}"#));
        assert!(!patch(&p, "tidak-ada", r#"{"status":"selesai"}"#));
        let t = std::fs::read_to_string(&p).unwrap(); // patch menulis ke berkas
        assert!(t.contains("selesai"));
        assert!(upsert(&p, r#"{"id":"d2","name":"lain.epub","status":"selesai","ts":6}"#, false, 0));
        assert!(remove(&p, "d1"));
        assert!(!remove(&p, "d1"));
        let v: Vec<Value> = serde_json::from_str(&list(&p, "", 10, 0)).unwrap();
        assert_eq!(v.len(), 1);
        assert!(clear(&p));
        let v: Vec<Value> = serde_json::from_str(&list(&p, "", 10, 0)).unwrap();
        assert!(v.is_empty());
        let _ = std::fs::remove_file(&p);
    }

    #[test]
    fn invalid_entries_rejected() {
        let p = tmp("bad");
        assert!(!upsert(&p, "bukan json", true, 0));
        assert!(!upsert(&p, r#"{"title":"tanpa id","ts":1}"#, true, 0));
        assert!(!upsert(&p, r#"{"id":"","ts":1}"#, true, 0));
        let _ = std::fs::remove_file(&p);
    }
}
