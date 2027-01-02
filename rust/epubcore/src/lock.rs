//! Hash rahasia kunci aplikasi (PBKDF2-HMAC-SHA256).
pub fn hash(secret: &str, salt: &str) -> String {
    let mut out = [0u8; 32];
    pbkdf2::pbkdf2_hmac::<sha2::Sha256>(secret.as_bytes(), salt.as_bytes(), 120_000, &mut out);
    out.iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hash_depends_on_secret_and_salt() {
        assert_eq!(hash("1234", "a"), hash("1234", "a"));
        assert_ne!(hash("1234", "a"), hash("1235", "a"));
        assert_ne!(hash("1234", "a"), hash("1234", "b"));
    }
}
