# Changes

## 5.0.0

- Bring the Anime.js interface to Windows, macOS and Android; retain Rust desktop and Kotlin Android backends.
- Remove the skill selector and former provider integration. Use Polza.ai Nano Banana 2.1 with available balance and dynamic prices in rubles.
- Show and save completed originals directly. Persist uncertain paid submissions without automatic retries.
- Add custom rounded desktop windows, touch-adapted Android layouts, all eight characters, three languages and bundled fonts.
- Protect runtime credentials using DPAPI, Keychain and Android Keystore; keep plaintext keys out of source and UI messages.
- Preserve existing application identities and locally saved originals when updating.

## 3.0.1

- Fix Elyum photo uploads exceeding the MCP server's 4 MiB JSON request limit. Small PNG references stay lossless; larger pictures use bounded JPEG encoding before upload. Source files and Codex image preparation are unchanged.
- Use matching image MIME types and filename extensions, and distinguish upload failures from connection failures. Upload errors explain that generation has not started.
- Preserve preview review and explicit confirmation before purchasing an original.

- Apply the same encoded request limit to Android, increase the upload write timeout, and distinguish upload failures in Russian, English and Japanese.
- Android uses version code 30001 and the existing distribution certificate so it can update version 3.0.0.
