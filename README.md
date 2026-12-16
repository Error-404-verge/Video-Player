# Private Video Player

An offline-first Android app that converts downloaded videos into portable, password-protected .pvid files and plays them inside its own player.

## User workflow

1. Tap **Encrypt a video** and choose a downloaded video in Android's system picker.
2. Set a portable master password. Optionally require a second, individual password for that video.
3. Choose the destination folder in Android's folder picker. Select **Internal storage** or the removable **SD card**, then choose the folder.
4. The app writes a standalone .pvid encrypted file directly to that location. The original video is left untouched.
5. On another Android device, install this app, choose **Open encrypted video**, select the .pvid file, and enter the same master password (plus the separate video password, when enabled).

No sign-in, network connection, account, original phone, Android Keystore key, or app-data transfer is required to open a portable file. The master password is portable: it is used directly to derive the per-file key envelope together with a random salt stored in that file.

## Storage and privacy

- The destination is selected by the user with Android's Storage Access Framework. Internal shared storage and removable SD-card folders are supported by the system picker.
- Encryption streams from the selected source into the selected destination. The app does not create a plaintext staging copy.
- Playback uses random-access reads from the selected encrypted file and decrypts only requested 1 MiB chunks in memory. It does not write a decrypted video copy.
- The app does not maintain a hidden app-private video vault or a device-specific master key.
- The original downloaded video is never deleted automatically.
- The file name and approximate file size remain visible in storage. Use a neutral filename if those details are sensitive.

## Encryption format

PVID v2 uses:
- AES-256-GCM with independently authenticated 1 MiB media chunks.
- A random 256-bit data-encryption key per video.
- Argon2id (64 MiB, 3 iterations, 1 lane) to derive a wrapping key from the portable master password and, optionally, a second per-video password.
- A random per-file salt, ID, nonce prefix, and authenticated header stored in the .pvid file.
- Two redundant key-envelope slots for safe password changes. Password changes rewrite only the small header envelope, not the video chunks.
- A bounded one-chunk plaintext cache, cleared when playback closes.

For a video with a separate password enabled, **both** the portable master password and that video's second password are required. Use the same master password on every device that needs to open the file.

## Password changes

Use **Change file passwords**, choose the .pvid file, enter its current credentials, and select which password to change or remove. Changes apply to that specific file only; duplicate copies elsewhere retain their old credentials until changed separately.

There is no password reset or recovery backdoor. Keep passwords safe.

## Battery behaviour

There is no background service, periodic polling, wake lock, analytics, or network access. CPU activity occurs during encryption, the one-time password derivation when opening/changing a password, and normal playback chunk reads. Argon2id runs once per import/unlock/password change—not for each video frame or chunk.

## Build

GitHub Actions runs unit tests and assembles a debug APK:

    gradle testDebugUnitTest assembleDebug --no-daemon

## Compatibility notes

- PVID v2 files are portable between Android installations running this app. The app currently targets Android; this is not a claim of desktop or iOS compatibility.
- The selected storage provider must support random-access file descriptors for direct seeking during playback. Local internal storage and normal removable SD-card files are the intended targets. If a cloud provider does not provide seekable access, download/copy the encrypted file to local storage or SD card first.
- Physical-device validation is still required across Android versions, storage providers, SD cards, codecs, and large videos.
- Older app-private PVID v1 files from the earlier prototype are a different format and are not portable v2 files.
