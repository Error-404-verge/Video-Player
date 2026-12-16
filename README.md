# Private Video Vault

Private Video Vault is an offline-first Android app for encrypting downloaded videos and playing them inside its own protected player.

## Included in this build

- First-run master-password setup and subsequent vault unlock.
- Android Storage Access Framework import for downloaded videos. The app reads the selected document stream and writes encrypted PVID data directly; it does not make a plaintext staging copy.
- Optional, separate password for each video. A separately protected video requires both an unlocked vault and its individual password.
- Encrypted library metadata. Video names, sizes, IDs and password flags are stored in an authenticated encrypted index.
- In-app video library with play, per-video password change/removal, and delete actions.
- Media3 playback through a custom random-access DataSource. Requested chunks are authenticated and decrypted in memory; the full video is never written back as a plaintext file.
- Master-password change and video-password change without re-encrypting video media.
- Android secure-window flag while the vault is open to block ordinary screenshots and screen recording APIs that respect FLAG_SECURE.
- No background service, polling, wake lock, analytics, network access, or periodic battery use.

## Encryption design

- AES-256-GCM in independently authenticated 1 MiB chunks.
- Argon2id password derivation (64 MiB, 3 iterations, 1 lane).
- A random data-encryption key for each video.
- A random vault root key protected by the master password.
- Optional per-video password combined with the vault root key.
- Two redundant key-envelope slots so a video password can be rotated without rewriting media.
- An encrypted metadata index, protected with a domain-separated key derived from the vault root key.
- The one-chunk reader cache is cleared when the player closes.

PVID files are stored in the app's private internal storage. The app requests only the chosen document through Android's file picker; it does not request broad storage access.

## Build

The GitHub Actions workflow runs unit tests and creates a debug APK:

`gradle testDebugUnitTest assembleDebug --no-daemon`

## Important limitations

- This is an initial complete local-use app build, not a Play Store release. It still needs real-device testing across different video containers/codecs and large-file providers.
- A master password and any required individual video password cannot currently be recovered if forgotten. Keep them safe.
- Removing the app or clearing its data deletes the app-private vault unless you first make a copy of the encrypted PVID files by a future export/backup feature.
- FLAG_SECURE cannot prevent someone filming the screen with another device or bypasses by a modified operating system.
- The app does not claim to provide hardware-backed biometric authentication.

## Battery behaviour

There is no continuous service. CPU use occurs only during an import, password derivation, or playback. During playback the app decrypts only the chunks requested by Media3 and uses Android's normal media decoder.
