//! Zoom teks cerita. 100% = ukuran huruf default pengguna (px).

const MIN: f32 = 6.0;
const MAX: f32 = 80.0;

pub fn percent(size: f32, base: f32) -> i32 {
    (size / base.max(MIN) * 100.0).round() as i32
}

/// dir > 0 perbesar, dir < 0 perkecil (kelipatan 10%), 0 kembali ke default.
pub fn step(size: f32, base: f32, dir: i32) -> f32 {
    if dir == 0 {
        return base.clamp(MIN, MAX);
    }
    let p = percent(size, base);
    let next = if dir > 0 { p.div_euclid(10) * 10 + 10 } else { (p + 9).div_euclid(10) * 10 - 10 };
    (base * next as f32 / 100.0).clamp(MIN, MAX)
}

/// Cubit: rentang 10–40 px, tetapi ukuran yang sudah di luar rentang itu tidak meloncat.
pub fn pinch(size: f32, factor: f32) -> f32 {
    (size * factor).clamp(size.min(10.0), size.max(40.0))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn steps_and_reset() {
        assert_eq!(percent(step(16.0, 16.0, 1), 16.0), 110);
        assert_eq!(percent(step(16.0, 16.0, -1), 16.0), 90);
        assert_eq!(percent(step(20.0, 16.0, 1), 16.0), 130);
        assert_eq!(step(33.0, 16.0, 0), 16.0);
    }

    #[test]
    fn pinch_does_not_jump() {
        assert_eq!(pinch(60.0, 1.0), 60.0);
        assert_eq!(pinch(8.0, 1.0), 8.0);
        assert_eq!(pinch(30.0, 10.0), 40.0);
    }
}
