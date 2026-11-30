use aes_gcm::{
    aead::{rand_core::RngCore, Aead, OsRng},
    Aes256Gcm, KeyInit, Nonce,
};
use std::{env, fs, path::PathBuf};
use zeroize::Zeroizing;
#[path = "credential_protection.rs"]
mod protection;

pub fn embed() {
    println!("cargo:rerun-if-env-changed=CHIIKAWIZATOR_SECRET_FILE");
    // The environment contains only a private file path, never the API credential.
    let key = if let Some(path) = env::var_os("CHIIKAWIZATOR_SECRET_FILE") {
        println!("cargo:rerun-if-changed={}", PathBuf::from(&path).display());
        let encrypted = fs::read(path).expect("Cannot read private credential file");
        #[cfg(windows)]
        let bytes =
            protection::protect(&encrypted, true).expect("Cannot open user-protected credential");
        #[cfg(not(windows))]
        let bytes = encrypted;
        Zeroizing::new(String::from_utf8(bytes).expect("Invalid credential encoding"))
    } else {
        Zeroizing::new(String::new())
    };
    assert!(
        key.is_empty()
            || (key.starts_with("pza_") && key.len() >= 20 && !key.contains(char::is_whitespace)),
        "Invalid Polza credential format"
    );
    let mut wrapping = Zeroizing::new([0u8; 32]);
    let mut nonce = [0u8; 12];
    OsRng.fill_bytes(wrapping.as_mut());
    OsRng.fill_bytes(&mut nonce);
    let payload = if key.is_empty() {
        Vec::new()
    } else {
        Aes256Gcm::new_from_slice(wrapping.as_ref())
            .unwrap()
            .encrypt(Nonce::from_slice(&nonce), key.as_bytes())
            .expect("Cannot encrypt build credential")
    };
    // Authenticated encryption protects plain strings in artifacts. A standalone client
    // must also contain its unwrap material: this is NOT protection from reverse engineering.
    let source = format!("pub const WRAP: [u8;32] = {:?};\npub const NONCE: [u8;12] = {:?};\npub const PAYLOAD: &[u8] = &{:?};\n", wrapping.as_ref(), nonce, payload);
    fs::write(
        PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("credential_blob.rs"),
        source,
    )
    .expect("Cannot write encrypted credential");
}
