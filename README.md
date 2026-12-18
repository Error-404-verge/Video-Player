# Dolphin — Private File Vault

Dolphin is an offline-first Android app that encrypts downloaded videos into portable .pvid files, plays them inside its own player, and decrypts them back to ordinary videos.

## Batch encryption

1. Tap **Encrypt videos** and select multiple downloaded videos in one file-picker session.
2. Choose either the saved **Master password** or one **Individual password** for the batch.
3. Encrypted outputs are numbered sequentially as **1.pvid**, **2.pvid**, **3.pvid**, and so on in the encrypted destination folder.
4. The original filename and extension are encrypted inside each new PVID v4 file. They are not written as plaintext into the encrypted filename or header.
5. Choose whether to delete each original only after its encrypted output has been written and checked successfully.

The app remembers the encrypted destination folder and lets the user change it in Settings. If a batch stops on an error, already completed encrypted files remain and unprocessed originals are kept.

## Open and play

1. Tap **Open encrypted video**, choose a .pvid file, and enter its password.
2. The built-in Media3 player reads authenticated 1 MiB chunks on demand. It does not write a full decrypted copy to storage.
3. Standard Media3 controls provide seeking and play/pause. Additional controls cycle playback speed (0.5×, 0.75×, 1×, 1.25×, 1.5×, 2×), aspect ratio (Fit, Fill, Zoom), repeat-one, and immersive system-bar hiding.
4. The original filename is displayed only after the file has been successfully unlocked.

## Batch decryption

1. Tap **Decrypt videos** and multi-select one or more .pvid files.
2. Choose **Try one master password across the whole batch** to try the same master password on every selected file. The saved master password is prefilled when available.
3. After that pass finishes, any files the master password could not unlock are listed and shown one at a time for their own password. This includes files encrypted with individual passwords and older files that need the legacy second password.
4. Alternatively, choose **Enter a separate password for each file** to use the original per-file workflow.
5. PVID v4 restores the authenticated original filename and extension. Older PVID v2/v3 files fall back to their existing visible filename because those formats did not store protected filename metadata.
6. The decrypted destination folder is remembered separately from the encrypted folder. Encrypted originals are deleted only after successful decryption when the delete option is selected.

## Settings and password handling

- **Encrypted-video folder:** choose or change the destination for numbered .pvid files.
- **Decrypted-video folder:** choose or change the destination for restored videos.
- **Master password:** save or change the password on this device. The local convenience copy is encrypted with an AES-GCM key held by Android Keystore.
- A PVID file does not depend on the original phone, app data, Keystore, an account, or a network connection. To open a copy on another device, install this app and enter the same password manually.

Changing the saved master password affects future encryptions and the password saved on this device. Existing encrypted files retain their current passwords unless their individual password envelope is changed with **Change an encrypted file's password**.

## File format and encryption

- New PVID v4 files use AES-256-GCM with independently authenticated 1 MiB chunks.
- Each video has a random 256-bit data-encryption key.
- Argon2id (64 MiB, 3 iterations, 1 lane) derives a wrapping key from the selected password and a per-file random salt.
- The v4 header adds an AES-GCM encrypted original filename, authenticated with the file header's core bytes and encrypted using the per-file data key.
- Changing a file password rewrites only the small password envelope; encrypted media chunks and filename metadata remain unchanged.
- Previous PVID v2/v3 formats remain readable. Previous v2 combined-password files still require their original master and individual passwords. Legacy v2 password rotation is not supported in-place; decrypt and re-encrypt to move one to v4.
- A one-chunk plaintext cache is cleared when the player closes.

## Storage and battery

- Users select encrypted and decrypted destinations through Android's Storage Access Framework. Internal shared storage and SD-card folders are supported where Android exposes them to the picker.
- Encryption and decryption stream a chunk at a time; no complete plaintext staging copy is created.
- There is no background service, polling, wake lock, network activity, or analytics. Processing runs only during encryption, decryption, password derivation, and playback.

## Build

GitHub Actions runs unit tests and assembles a debug APK:

    gradle testDebugUnitTest assembleDebug --no-daemon

## Compatibility and cautions

- Playback requires a storage provider that supports seekable file descriptors. Local shared storage and normal SD-card files are the intended targets.
- A provider that cannot seek may still work for streaming encryption/decryption, but not direct player seeking.
- Older app-private PVID v1 prototype files are not imported by this portable-file workflow.
- Forgotten file passwords cannot be recovered.
- Physical-device checks are still required for SD-card deletion permissions, storage-provider behavior, codecs, seeking, large files, and battery usage.


## File categories and encrypted extensions

Dolphin uses the same authenticated PVID container for every category. New encrypted files use these visible extensions:

- Videos: `.div`
- Images: `.gmi`
- Audio: `.dua`
- Documents: `.cod`
- Other files: `.hto`

The original filename and extension remain encrypted inside the container. Existing `.pvid` files remain supported for opening, video playback, decryption and password changes.

Choose a category before selecting source files. Each category has its own encrypted destination and restored destination in Settings. To keep each category in its corresponding folder, each encryption or decryption batch contains only one file category.

Video and audio use Dolphin's built-in Media3 player. Images, documents and other file types are decrypted to a temporary file in Dolphin's private cache and shared with a compatible viewer through a private content URI. Dolphin removes that cache copy when it resumes or closes. This viewer handoff does create a temporary plaintext file; use the Decrypt option when you want a normal restored file saved to your selected folder.

The app is named Dolphin and uses the supplied dolphin logo with a pale white and soft ocean-blue theme.
