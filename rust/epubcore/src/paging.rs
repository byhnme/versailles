//! Pembagian daftar panjang ke halaman.

/// "halaman,jumlah_halaman,dari,sampai" (halaman mulai 0, "sampai" tidak ikut). Halaman di luar batas dirapikan.
pub fn window(total: i32, per: i32, page: i32) -> String {
    let total = total.max(0);
    let per = per.max(1);
    let pages = (total / per + i32::from(total % per != 0)).max(1);
    let page = page.clamp(0, pages - 1);
    let from = page * per;
    let to = from.saturating_add(per).min(total);
    format!("{},{},{},{}", page, pages, from, to)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pages() {
        assert_eq!(window(26, 5, 0), "0,6,0,5");
        assert_eq!(window(26, 5, 5), "5,6,25,26");
        assert_eq!(window(26, 5, 99), "5,6,25,26");
        assert_eq!(window(25, 5, -1), "0,5,0,5");
        assert_eq!(window(0, 5, 3), "0,1,0,0");
    }
}
