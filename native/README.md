# Chiikawizator 5.0 — Windows, macOS and Android

The desktop application uses a Rust backend and an embedded web interface (WebView2 on Windows, WebKit on macOS), with Anime.js 4.5 bundled locally. Android retains its Kotlin backend and uses the same interface in Android WebView, adapted for touch and small screens. No edition requires Python, a local web server, a VPS, or a browser window. An internet connection is required for generation.

- Polza.ai Media API, Nano Banana 2.1 (`google/gemini-nano-banana-2.1`).
- Available balance and current generation price are displayed in RUB.
- Text generation; up to eight photographs combined into one scene; one optional extra reference.
- Classic photo transformation by default, or full creature transformation.
- All eight characters, Russian/English/Japanese, embedded Chiikawa fonts.
- The former skill/workflow selector is removed.
- Desktop: custom draggable titlebar, window controls, native rounded corners, visible scrollbars and middle-button dragging. Android: touch scrolling, system photo selection and gallery export.
- Anime.js animates controls, panels, character cards and generation/result states. Reduced motion is available and respects the operating system preference.
- Completed originals appear directly in Result and are saved locally. There is no preview/keep purchase step.

## Windows release

Run `../releases/Chiikawizator_5.0.0_windows-x64-setup.exe`. The installer is in English, updates the 4.x installation identity, and installs Microsoft's WebView2 runtime if missing (internet required for its bootstrapper).

Saved drawings remain in `%APPDATA%/app.chiikawizator.studio`. Old locally saved originals remain readable. Unfinished tasks from the former provider are not submitted to the new provider, and their credit amounts are not shown as rubles.

## Build

Windows x64, Rust 1.99.1, Node.js/npm, Visual Studio C++ build tools, NSIS3. The package pins Anime.js in package-lock.json and Rust dependencies in Cargo.lock.

1. Run `scripts/set-polza-key.ps1` once. It accepts the key through a masked prompt and stores only current-user DPAPI ciphertext outside the repository.
2. Run `./build-windows.ps1`. No key is put into command-line arguments, JavaScript or source files.
3. The installer and SHA256 sidecar are written under `../releases`.

`CHIIKAWIZATOR_SECRET_FILE` may point to another private DPAPI file. The default is `%LOCALAPPDATA%/ChiikawizatorBuild/polza.dpapi`. It contains no plaintext credential. The build consumes it and generates an authenticated AES-256-GCM ciphertext in the ignored Cargo output directory. Runtime caches use DPAPI, scoped to the current Windows user.

**Security limit:** an embedded client credential cannot be made impossible to recover. The executable must contain the material required to decrypt it, and the running process must use the plaintext key. AES embedding and DPAPI prevent ordinary string extraction and plaintext files; they do not prevent reverse engineering, debugging or theft by code running as the same user. Personal installers carrying this account key should not be distributed to untrusted recipients. Public distribution needs per-user credentials or a server that holds the shared credential.

The interface receives only account amounts, prices, job progress and image data. Credentials never pass over UI IPC. API redirects are disabled; image downloads use a separate client without authorization headers.

## Payment and recovery

The app fetches the current fixed price, pins the quoted provider, disables provider fallback and sends a server-side maximum price. It writes a durable submission intent before the paid request. Polza does not support idempotency keys, so the app never automatically repeats an uncertain POST. A known job can be refreshed through read-only requests and its original downloaded again.

The status and image APIs can return hosted URLs or inline base64. Both are supported and size-limited. Failed downloads can be resumed. A missing balance or price is not treated as zero.

## Verification

`cargo test --release --locked --features tauri/custom-protocol -- --test-threads=1` from desktop runs core protocol, storage, prompt, payment-recovery and Windows credential tests. UI integration tests run with `node scripts/test-ui-v5.mjs`. Tests mock generation and must not silently use a real account.

The executable supports `--self-test` (offline), and `--check-connection` (read-only model/price/balance check). `CHIIKAWIZATOR_OFFLINE=1` disables backend network operations. A private offline window smoke report is available through `--smoke-report <path>`; its data directory can be isolated with `CHIIKAWIZATOR_TEST_DATA`.

## Android build and upgrade

Run `./build-android.ps1 -BuildInstrumentation` on Windows with Java 17 and Android SDK 36. It uses the same DPAPI-protected Polza build credential as Windows, prepares AES-GCM ciphertext outside the repository, stages the production interface, runs unit tests and builds the signed release APK. Private signing configuration remains outside Git (`../build/android-signing.secret.json`, or `CHIIKAWA_ANDROID_KEYSTORE` and related signing variables). Version 5.0 uses versionCode 50000 and the existing application/signing identity so it can update 4.x without deleting drawings.

The Kotlin backend handles network calls, photo normalization, persistent jobs and export. The WebView bridge accepts only the bundled `https://appassets.androidplatform.net` page. Network pages cannot access the bridge or load into the application. No API key enters JavaScript. Runtime credential copies are encrypted using Android Keystore and stored in the application's no-backup directory. The same embedded-key security limit described above applies.

## macOS builds

GitHub Actions builds separate Apple Silicon and Intel DMGs from the locked desktop sources. The Polza credential is supplied through an Actions secret, consumed from a temporary private file and embedded as AES-GCM ciphertext. macOS runtime credential copies use Keychain. Personal DMGs are encrypted before being uploaded as CI artifacts, then decrypted locally for delivery. These builds are ad-hoc signed; Apple notarization requires an Apple Developer signing identity and is not included.

See the release verification files beside the finished installers for the exact build, test and checksum results.

## Official references

- [Polza Media create](https://polza.ai/docs/api-reference/media/create)
- [Polza status](https://polza.ai/docs/api-reference/media/status)
- [Available RUB balance](https://polza.ai/docs/api-reference/other/balance-v2)
- [Provider price limits](https://polza.ai/docs/gaidy/provider-selection)
- [Anime.js](https://animejs.com/documentation/)
- [Windows DPAPI](https://learn.microsoft.com/en-us/windows/win32/api/dpapi/nf-dpapi-cryptprotectdata)

Characters: nagano / chiikawa committee. This is an unofficial fan application. Font and Anime.js notices are bundled.

