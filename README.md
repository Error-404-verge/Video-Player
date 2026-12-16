# Private Video Vault

An offline-first Android application for importing downloaded videos, encrypting them into portable `.pvid` files, and playing them only through the built-in player.

## Current implementation stage

The repository now contains the Android project shell and the first PVID v1 encryption foundation.

- Native Android / Kotlin, minimum Android 8.0 (API 26), target SDK 36.
- Media3 ExoPlayer 1.11.1 for the planned in-app playback engine.
- AES-256-GCM authenticated encryption in independent 1 MiB chunks.
- Argon2id (64 MiB, 3 passes, 1 lane) for password-derived keys.
- A random per-video data-encryption key (DEK).
- A vault root key wrapped by the master password.
- Optional individual video password combined with the vault root key.
- Two redundant DEK envelope slots so password changes can be committed safely.
- Changing an individual video password re-wraps the DEK; media chunks are not re-encrypted.
- Changing the master password re-wraps the vault root key; video data is not rewritten.
- Unit tests cover random-range reads, password enforcement, video-password rotation, and master-password rotation.

## PVID v1 layout

The file begins with a 256-byte header. Its authenticated core records the version, 1 MiB chunk size, plaintext length, random file identifier, per-file KDF salt, and nonce prefix. Two 68-byte key-envelope slots follow inside the header. Media starts at byte 256.

Each media chunk is encrypted with AES-256-GCM. The 12-byte nonce is an 8-byte random per-file prefix followed by a 32-bit chunk index. The chunk index and plaintext chunk length are authenticated as additional data. This permits random access while authenticating each chunk independently.

PVID v1 uses a fixed Argon2id profile. Playback does not run Argon2id: the password is checked when the video is opened, then the DEK is held only for the active reader session. The reader caches at most one decrypted 1 MiB chunk and clears it on close.

## Battery-conscious design

- No background service, polling, wake lock, or periodic task.
- Import/encryption will run only in a user-started foreground operation.
- Password KDF runs only during vault/video unlock or password changes.
- Password changes do not rewrite media data.
- Playback will use Android's hardware decoding through Media3 where supported.
- The encrypted reader keeps a one-chunk cache rather than preloading the file.

## Build

Open this repository in Android Studio, or run the GitHub Actions workflow. The workflow builds a debug APK and runs local unit tests.

## Important security note

PVID protects video files at rest. During playback, requested chunks are decrypted in process memory for the media decoder. Android secure-window flags can block ordinary screenshots and most screen-capture paths, but cannot stop recording with another camera. The app has no password backdoor; loss of the master password and any separately required individual password (or a future explicit recovery key) means the corresponding data cannot be recovered.

## Roadmap

1. Complete and validate PVID v1 core (current stage).
2. Import workflow using Android's Storage Access Framework.
3. Vault setup / master-password screen and library database.
4. Media3 custom DataSource and protected player.
5. Password management screens and recovery-key workflow.
6. Portable export/import, migration tests, and performance testing on physical Android devices.
