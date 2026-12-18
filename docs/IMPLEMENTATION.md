# Implementation notes

## PVID file formats

- PVID v4 uses a 512-byte header. The original filename is encrypted with the random per-file data-encryption key using AES-GCM and authenticated against the v4 header core. New encrypted outputs use numbered visible names such as 1.pvid, 2.pvid, and 3.pvid.
- PVID v3 uses a 256-byte header and the standalone one-password envelope, without encrypted filename metadata.
- PVID v2 beta files remain readable, including legacy files that used the previous combined master-plus-individual password derivation.
- The v3/v4 wrapping-key context string is versioned. The v2 legacy derivation remains separate.
- New files are portable: no app-private root key, Android Keystore value, account, or device identifier is required to unlock them.

## Encryption workflow

1. Source videos are selected through ACTION_OPEN_DOCUMENT with EXTRA_ALLOW_MULTIPLE and persistable read/write grants.
2. One password choice is applied to all files in a batch: saved master password or a newly entered individual password.
3. The app chooses the next sequential numbered .pvid output names in the selected encrypted folder.
4. For each source, the original filename is UTF-8 encoded, bounded to the metadata limit, and AES-GCM encrypted with a random metadata nonce. The encrypted metadata is stored in the v4 header; the clear filename is not written to the encrypted folder.
5. Video bytes are streamed through independently authenticated AES-256-GCM 1 MiB chunks. No plaintext staging file is created.
6. The optional original deletion is attempted only after the corresponding encrypted output stream closes and its length validates. A provider denial leaves the original in place.

## Decryption workflow

1. Users may multi-select PVID files. The app inspects the batch and offers a shared master-password pass or the existing separate-password-per-file workflow.
2. In shared-master mode, the same password is tried against every selected file. Files that reject it at the key-envelope stage are collected and shown afterward for individual password entry; legacy v2 files can also request their separate legacy password at that stage.
3. Once a reader authenticates, the app decrypts and authenticates the v4 filename metadata. Older v2/v3 files use a fallback derived from their visible encrypted filename.
4. The video is streamed one authenticated chunk at a time into the remembered decrypted destination folder.
5. Output size is checked before any optional encrypted-source deletion is attempted. Partial outputs are removed where the storage provider allows it.

## Passwords

- PVID v4 and v3 have standalone master or individual password modes.
- The local master-password convenience copy is encrypted with an AES-GCM key held by Android Keystore.
- Changing a file password rewraps the random data key without re-encrypting media or filename metadata. PVID v2 password changes require decrypt/re-encrypt.

## Playback

- Media3 reads through PvidDataSource.
- Random-access reads authenticate/decrypt only the required 1 MiB chunk.
- The plaintext chunk cache and data-encryption key are cleared when playback closes.
- Player features: seek/play/pause, speed choices from 0.5× to 2×, Fit/Fill/Zoom aspect modes, repeat-one, and immersive system-bar hiding.

## Battery

- No persistent service, WorkManager task, polling, wake lock, background media scan, or network activity.
- Argon2id runs only when encrypting, unlocking, or changing a password; never on every playback chunk.
