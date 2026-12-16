# Portable file implementation

## Import and destination
1. The user selects a source video with Android's Storage Access Framework.
2. The app obtains its stream and known size.
3. The user enters a portable master password and optionally a second video password.
4. Android's folder picker is opened. The user selects an Internal storage or SD-card directory.
5. The app creates a standalone .pvid document and streams encrypted chunks directly into that document. No plaintext staging file or app-private permanent copy is created.

## Portable key envelope
- PVID v2 stores its random per-file salt, file ID, nonce prefix, plaintext size, and two key-envelope slots in the file header.
- The random data-encryption key is wrapped with a key derived from the portable master password and per-file salt using Argon2id, then HKDF-SHA256.
- If the user enables a separate video password, it is combined with the master password in the KDF input. Both are required to unwrap the data key.
- No Android Keystore secret, random app-private root key, account, or original-device identifier is needed.
- A second phone can derive the same key by using the same file and credentials.

## Playback
1. The user selects a .pvid file through the document picker.
2. The app reads and validates its header and requests required passwords.
3. Media3 reads the file through a seekable descriptor.
4. Only required 1 MiB chunks are authenticated with AES-256-GCM and decrypted in memory.
5. Closing the player clears the cached plaintext chunk and data key.
6. No decrypted video copy is written to storage.

## Password rotation
- The user selects a file and enters its current credentials.
- The app derives the new envelope, writes it to the inactive header slot, syncs, then clears the older slot.
- The media chunk area is unchanged. Password changes apply to that one file; duplicated copies are not modified.

## Storage and recovery
- Import uses Android's folder picker, so the user chooses internal shared storage or a removable SD-card directory.
- The original source file is not removed.
- The .pvid is a complete self-contained file; no sidecar or library database is required.
- Passwords cannot be recovered if forgotten.
