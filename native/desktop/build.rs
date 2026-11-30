mod build_secret;
fn main() {
    build_secret::embed();
    tauri_build::build();
}
