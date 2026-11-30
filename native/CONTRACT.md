# Chiikawizator 5 interface contract

Desktop: Rust/Tauri 2 and local WebView. Android: Kotlin and a local Android WebView. Both use native/ui with bundled Anime.js 4.5, three languages and Chiikawa fonts. No Python or VPS runtime. The only generation provider is Polza.ai, model google/gemini-nano-banana-2.1.

The interface calls a native bridge. Desktop uses Tauri invoke/events; Android uses an origin-restricted web-message bridge with request IDs. Native implementations return camelCase JSON and short, localized error codes. API credentials never cross this boundary.

- app_info() returns version, outputDir, hasConfiguredKey, offline, modelName, model.
- account() returns balance and currency RUB; the amount is the available balance, including reservations.
- quote({request}) returns credits, currency RUB, model. The credits property is retained for compatibility; its value is rubles.
- generate({request}) returns Job after polling, with job-progress events during work. The paid submission is sent once. Request: mode (text/photo), description, photos (native selection IDs), customReference, character, background, emotion, strength, fullCreature, aspectRatio, resolution, maxCost.
- resume_job({jobId}), restore_job({jobId}) return Job through read-only status/download operations. They never replay a paid submission.
- list_jobs() returns Job[].
- image_data({jobId}) returns the local original as a data URL.
- pick_images({multiple}) returns [{path, thumbnail}]; native selection identifiers are approved before generation. Up to eight photos are combined in one scene, with an optional supplementary reference.
- save_image({jobId}) returns boolean; desktop save dialog or Android gallery export.
- Desktop only: window_action({action}) and window-state event manage the custom titlebar.

Job: id, description, createdAt, stage, remoteId, cost, imagePath, error. Intermediate native Android storage fields are adapted at the bridge. Completed images remain local; image bytes are not retained in job JSON. Old completed images remain readable. Unfinished legacy-provider tasks are explicitly stopped, not submitted to Polza, and old credit prices are not displayed as rubles.

The generation price comes from the live model catalog. Pin the quoted provider, disallow fallback, and send server-side maximum prices. Persist submission intent before POST. An ambiguous timeout/response is submit_uncertain, never an automatic retry. Poll known IDs using GET; accept bounded HTTPS image URLs or inline base64 and normalize originals to PNG. Downloads use a client without authorization. There is no preview purchase/unlock flow.

The native backend owns input validation, image normalization, persistence, network calls and export. UI tests mock generation. Live checks must be read-only unless explicitly performing a user-requested generation. Offline native smoke tests use separate test data.

Personal build credentials are provisioned outside Git, embedded as authenticated ciphertext and cached through Windows DPAPI, macOS Keychain or Android Keystore. Embedding is not a guarantee against reverse engineering. Public CI uploads only encrypted personal installers.
