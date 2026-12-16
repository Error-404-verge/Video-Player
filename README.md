# Private Video Player

Private Video Player is an offline-first Android app that encrypts downloaded videos into portable .pvid files, plays them inside its own player, and can decrypt them back to normal video files.

## Main workflow

### Encrypt
1. Tap **Encrypt a video** and select a downloaded video.
2. Choose **Master password** or **Individual password for this video**. These are alternatives: a file uses one password, not both.
3. The master password can be saved securely in Settings on the current phone. An individual password is unique to that encrypted file.
4. Choose whether to delete the original unencrypted video after encryption succeeds.
5. Select the encrypted-video destination folder the first time. The app remembers it and reuses it for future encrypted files.

### Open and play
1. Tap **Open encrypted video**, select a .pvid file and enter its password.
2. The built-in Media3 player reads the encrypted file using random-access reads. Only requested 1 MiB chunks are decrypted and authenticated in memory.
3. The full decrypted video is never written to storage during playback.

### Decrypt
1. Tap **Decrypt video**, select a .pvid file and enter its password.
2. The decrypted-video folder is remembered separately from the encrypted-video folder. The app asks for it once, then reuses it.
3. Choose whether to delete the encrypted .pvid source after the decrypted output has been successfully written.

The original is deleted only after successful output creation and only when Android's selected storage provider permits deletion. If the provider refuses, the source is kept and the app reports that.

## Settings

- **Encrypted-video folder:** choose or change the default destination for .pvid files.
- **Decrypted-video folder:** choose or change the default destination for restored ordinary videos.
- **Master password:** enter or change the password saved on this phone. It is encrypted using an AES-GCM key held by Android Keystore.
- The Android Keystore key is only for the convenience copy stored locally. A .pvid file does not depend on the original phone, its app data, Keystore, or an account. On another Android device, install the app and manually enter the same file password.

Changing the saved master password in Settings changes the password used for future master-protected files and the password saved on this phone. Existing .pvid files retain their old password unless that individual file is changed with **Change an encrypted file's password**.

## Password type

New PVID v3 files use exactly one password:
- **Master password:** uses the app's saved master password when available. If not set, the encryption screen lets the user enter it and saves it securely on the current device.
- **Individual password:** uses a separate password only for that particular file. It does not require the master password.

Both options are portable. On another device, enter the same password used for that file. The individual-password option is not an additional second factor in v3.

Previous-beta PVID v2 files remain readable: master-only files use their master password; files created with the old combined-password option require both their old master and individual passwords. Legacy v2 password rotation is not supported in-place; decrypt and re-encrypt such a file to move it to v3.

## Encryption design

- PVID v3: AES-256-GCM with independently authenticated 1 MiB chunks.
- Each video has a random 256-bit data-encryption key.
- Argon2id (64 MiB, 3 iterations, 1 lane) derives a wrapping key from the chosen password and the random salt stored in that .pvid file.
- The PVID header includes a random file ID, password salt, nonce prefix and two redundant password-envelope slots.
- Changing a file password changes only the small key envelope; encrypted media chunks are not rewritten.
- A one-chunk plaintext cache is cleared when the player closes.
- File metadata and filename are visible to anyone with storage access. Use a neutral filename if those details are sensitive.

## Storage and battery

- The user selects two independent folder locations through Android's Storage Access Framework. Internal shared storage and SD-card folders are supported where Android exposes them to the picker.
- No permanent video is kept in the app-private directory.
- Encryption streams the source into the selected destination; it does not create a plaintext staging copy.
- Decryption streams authenticated plaintext into the chosen output folder.
- No background service, polling, wake lock, network access, or analytics. CPU activity occurs during encryption/decryption, password derivation, and playback only.

## Build

GitHub Actions runs unit tests and assembles a debug APK:

    gradle testDebugUnitTest assembleDebug --no-daemon

## Compatibility and cautions

- PVID v3 files are portable between Android installations running this app.
- The selected storage provider must support seekable file descriptors for playback. Local shared storage and normal SD-card files are the intended targets. A provider that cannot seek can still be used as a source/destination for streaming encryption/decryption, but not for direct player seeking.
- Older PVID v2 files from the previous beta are still readable, including the combined-password variant. Older app-private PVID v1 files are not supported by this portable-file workflow.
- Forgotten file passwords cannot be recovered.
- Physical-device checks are still required for SD-card deletion permissions, storage-provider behavior, large files, codecs, and seeking.
