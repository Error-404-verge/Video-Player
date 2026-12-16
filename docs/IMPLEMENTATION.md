# Implementation notes

## Passwords and portability
- New PVID v3 files select exactly one credential mode: master or individual.
- Both use Argon2id over the credential and per-file random salt, then HKDF-SHA256 to derive the wrapping key.
- No app-private master key, Android Keystore value, account, or phone identifier is used to unlock a PVID v3 file.
- The master password convenience copy stored in app settings is encrypted with an AES-GCM key held in Android Keystore. It may be used automatically on that phone. To open a file elsewhere, the user enters the same portable password there.
- Changing the stored master password does not silently rewrite existing PVID files. A specific file can be rotated using the password-envelope action; media chunks are not rewritten.

## Encryption workflow
1. Source video is selected using ACTION_OPEN_DOCUMENT with read/write access requested.
2. The encryption screen offers master-password or individual-password mode and a delete-original-after-success checkbox.
3. If the encrypted destination folder is not configured, ACTION_OPEN_DOCUMENT_TREE asks once. The tree URI and persistable grant are saved separately from the decrypted folder.
4. Source bytes are streamed directly to the destination DocumentFile through PVID v3 AES-GCM chunk encryption.
5. After the destination stream closes and the encrypted file length is checked, the user-requested original deletion is attempted. If the provider denies deletion, the original remains.

## Decryption workflow
1. The user picks a .pvid file. The header indicates its password mode and plaintext length.
2. The password is checked by opening a seekable reader. Each chunk is authenticated before plaintext is returned.
3. If the decrypted destination folder is not configured, ACTION_OPEN_DOCUMENT_TREE asks once. This setting is stored separately from the encryption folder.
4. The decrypted file is streamed one chunk at a time to the selected DocumentFile. No intermediate full plaintext file is created.
5. After all chunks have been authenticated and the output stream has closed, output length is checked. Only then is an optional encrypted-source deletion attempted.

## Playback
- Media3 reads through PvidDataSource.
- Random-access reads authenticate/decrypt only the required 1 MiB chunk.
- The one-chunk plaintext cache and data-encryption key are cleared when playback closes.

## Compatibility
- PVID v3 uses a standalone one-password envelope.
- The reader also supports PVID v2 beta files. Legacy v2 individual-password files still need both the former master and former individual password. V2 password rotation is not supported in-place.
- The previous app-private v1 prototype is not imported by the current workflow.

## Battery
- No persistent service, work manager, polling, wake lock, background media scan, or network activity.
- Argon2id runs only once during encrypt/open/password change, never for each playback chunk.
