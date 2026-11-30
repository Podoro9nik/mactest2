//! Personal-build credential protection. No credential ever crosses the UI IPC boundary.
//! Embedded AES material is extractable by a determined local attacker; use a server
//! or per-user keys if the application is distributed to untrusted recipients.
use aes_gcm::{aead::Aead, Aes256Gcm, KeyInit, Nonce};
use zeroize::Zeroizing;
mod embedded {
    include!(concat!(env!("OUT_DIR"), "/credential_blob.rs"));
}
#[path = "../../native/desktop/credential_protection.rs"]
mod protection;

pub fn has_configured_key() -> bool {
    std::env::var("POLZA_API_KEY").is_ok_and(|k| valid(&k)) || !embedded::PAYLOAD.is_empty()
}
fn valid(key: &str) -> bool {
    key.starts_with("pza_")
        && key.len() >= 20
        && key.len() < 512
        && !key.contains(char::is_whitespace)
}
fn unwrap_embedded() -> Result<Zeroizing<Vec<u8>>, String> {
    if embedded::PAYLOAD.is_empty() {
        return Err("missing_api_key".into());
    }
    Aes256Gcm::new_from_slice(&embedded::WRAP)
        .map_err(|_| "credential_invalid")?
        .decrypt(Nonce::from_slice(&embedded::NONCE), embedded::PAYLOAD)
        .map(Zeroizing::new)
        .map_err(|_| "credential_invalid".into())
}
pub fn configured_key() -> Result<String, String> {
    if let Ok(key) = std::env::var("POLZA_API_KEY") {
        return if valid(&key) {
            Ok(key)
        } else {
            Err("credential_invalid".into())
        };
    }
    #[cfg(windows)]
    {
        let base = directories::BaseDirs::new().ok_or("storage_error")?;
        let id: String = embedded::NONCE.iter().map(|v| format!("{v:02x}")).collect();
        let dir = base
            .data_local_dir()
            .join("Chiikawizator")
            .join("credentials");
        let path = dir.join(format!("polza-{id}.dpapi"));
        if let Ok(bytes) = std::fs::read(&path) {
            if let Ok(plain) = protection::protect(&bytes, true) {
                let plain = Zeroizing::new(plain);
                if let Ok(key) = std::str::from_utf8(&plain) {
                    if valid(key) {
                        return Ok(key.to_owned());
                    }
                }
            }
        }
        let plain = unwrap_embedded()?;
        let key = std::str::from_utf8(&plain).map_err(|_| "credential_invalid")?;
        if !valid(key) {
            return Err("credential_invalid".into());
        }
        // Only DPAPI ciphertext is persisted at runtime. Failure does not write plaintext.
        let encrypted = protection::protect(&plain, false)?;
        std::fs::create_dir_all(&dir).map_err(|_| "storage_error")?;
        let mut temp = tempfile::NamedTempFile::new_in(&dir).map_err(|_| "storage_error")?;
        use std::io::Write;
        temp.write_all(&encrypted).map_err(|_| "storage_error")?;
        temp.as_file().sync_all().map_err(|_| "storage_error")?;
        temp.persist(&path).map_err(|_| "storage_error")?;
        Ok(key.to_owned())
    }
    #[cfg(target_os = "macos")]
    {
        use security_framework::passwords::{
            generic_password, set_generic_password, PasswordOptions,
        };
        const SERVICE: &str = "app.chiikawizator.studio.polza";
        // A build-specific account avoids invalidating older installations during an update.
        let account: String = embedded::NONCE.iter().map(|v| format!("{v:02x}")).collect();
        if let Ok(bytes) =
            generic_password(PasswordOptions::new_generic_password(SERVICE, &account))
        {
            let plain = Zeroizing::new(bytes);
            if let Ok(key) = std::str::from_utf8(&plain) {
                if valid(key) {
                    return Ok(key.to_owned());
                }
            }
        }
        let plain = unwrap_embedded()?;
        let key = std::str::from_utf8(&plain).map_err(|_| "credential_invalid")?;
        if !valid(key) {
            return Err("credential_invalid".into());
        }
        // Keychain is the only persistent runtime credential store on macOS.
        set_generic_password(SERVICE, &account, &plain).map_err(|_| "credential_invalid")?;
        Ok(key.to_owned())
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    {
        let plain = unwrap_embedded()?;
        let key = std::str::from_utf8(&plain).map_err(|_| "credential_invalid")?;
        if valid(key) {
            Ok(key.to_owned())
        } else {
            Err("credential_invalid".into())
        }
    }
}
#[cfg(test)]
mod tests {
    #[test]
    fn rejects_malformed_credentials() {
        assert!(!super::valid(""));
        assert!(!super::valid("ek_mcp_example"));
        assert!(!super::valid("pza_this contains spaces"));
    }
    #[cfg(windows)]
    #[test]
    fn dpapi_roundtrip_is_not_plaintext() {
        let plain = b"pza_test_credential_not_a_live_secret";
        let ciphertext = super::protection::protect(plain, false).unwrap();
        assert!(!ciphertext.windows(plain.len()).any(|v| v == plain));
        assert_eq!(
            super::protection::protect(&ciphertext, true).unwrap(),
            plain
        );
    }
}
