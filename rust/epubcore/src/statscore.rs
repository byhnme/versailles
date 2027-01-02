//! Hitungan murni statistik membaca dan pembagian halaman daftar, dipindah dari Kotlin (ReadStats, pageCount/pageSlice).
//! Kotlin hanya membaca/menulis penyimpanan (SharedPreferences) lalu mengirim larik angka ke sini.
//! Larik hari: indeks 0 = hari ini, 1 = kemarin, dst.

pub const DEF_WPM: i32 = 220;
pub const STREAK_MIN_SEC: i32 = 60;

fn sum14(a: &[i32]) -> i64 {
    a.iter().take(14).map(|&x| if x > 0 { x as i64 } else { 0 }).sum()
}

/// Sudah ada cukup data (minimal 2 menit dan 300 kata dalam 14 hari) untuk memakai kecepatan baca pribadi.
pub fn has_own_speed(sec: &[i32], words: &[i32]) -> bool {
    sum14(sec) >= 120 && sum14(words) >= 300
}

/// Kata per menit rata-rata 14 hari terakhir (80..600); data kurang = 220.
pub fn wpm(sec: &[i32], words: &[i32]) -> i32 {
    if !has_own_speed(sec, words) {
        return DEF_WPM;
    }
    let v = sum14(words) * 60 / sum14(sec);
    v.max(80).min(600) as i32
}

/// Rentetan hari berturut-turut sampai hari ini; bila hari ini belum membaca, rentetan kemarin masih dihitung.
pub fn streak(sec: &[i32]) -> i32 {
    let mut i: usize = if sec.first().copied().unwrap_or(0) >= STREAK_MIN_SEC { 0 } else { 1 };
    let mut n = 0;
    while i < sec.len() && sec[i] >= STREAK_MIN_SEC {
        n += 1;
        i += 1;
    }
    n
}

/// Rentetan terpanjang dalam seluruh larik.
pub fn best_streak(sec: &[i32]) -> i32 {
    let mut best = 0;
    let mut cur = 0;
    for &s in sec.iter().rev() {
        if s >= STREAK_MIN_SEC {
            cur += 1;
            if cur > best {
                best = cur;
            }
        } else {
            cur = 0;
        }
    }
    best
}

/// Jumlah hari membaca dalam [days] hari terakhir.
pub fn active_days(sec: &[i32], days: i32) -> i32 {
    let n = if days > 0 { days as usize } else { 0 };
    sec.iter().take(n).filter(|&&s| s >= STREAK_MIN_SEC).count() as i32
}

/// op: 0 wpm, 1 punya kecepatan pribadi (1/0), 2 rentetan, 3 rentetan terbaik, 4 hari aktif dalam [arg] hari.
pub fn calc(op: i32, sec: &[i32], words: &[i32], arg: i32) -> i32 {
    match op {
        0 => wpm(sec, words),
        1 => has_own_speed(sec, words) as i32,
        2 => streak(sec),
        3 => best_streak(sec),
        4 => active_days(sec, arg),
        _ => -1,
    }
}

/// Jumlah halaman untuk [total] item, [size] item per halaman (minimal 1 halaman).
pub fn page_count(total: i32, size: i32) -> i32 {
    let s = if size < 1 { 1 } else { size };
    let t = if total < 0 { 0 } else { total };
    let n = (t + s - 1) / s;
    if n < 1 { 1 } else { n }
}

/// Halaman [page] dijepit ke 0..jumlah-1.
pub fn clamp_page(page: i32, total: i32, size: i32) -> i32 {
    let last = page_count(total, size) - 1;
    if page < 0 { 0 } else if page > last { last } else { page }
}

/// op: 0 jumlah halaman (a = total, b = ukuran), 1 jepit halaman (a = halaman, b = total, c = ukuran).
pub fn paging(op: i32, a: i32, b: i32, c: i32) -> i32 {
    match op {
        0 => page_count(a, b),
        1 => clamp_page(a, b, c),
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wpm_default_when_little_data() {
        assert_eq!(wpm(&[60, 0], &[100, 0]), DEF_WPM);
    }

    #[test]
    fn wpm_from_data() {
        // 600 detik, 2000 kata -> 200 kata/menit
        assert_eq!(wpm(&[300, 300], &[1000, 1000]), 200);
    }

    #[test]
    fn streak_counts_from_yesterday_if_today_empty() {
        assert_eq!(streak(&[0, 100, 100, 0, 100]), 2);
        assert_eq!(streak(&[100, 100, 0, 100]), 2);
    }

    #[test]
    fn best_streak_finds_longest() {
        assert_eq!(best_streak(&[100, 0, 100, 100, 100, 0, 100, 100]), 3);
    }

    #[test]
    fn paging_math() {
        assert_eq!(page_count(0, 10), 1);
        assert_eq!(page_count(25, 10), 3);
        assert_eq!(clamp_page(9, 25, 10), 2);
        assert_eq!(clamp_page(-3, 25, 10), 0);
    }
}
