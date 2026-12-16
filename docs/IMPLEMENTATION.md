# App flow and validation notes

## Vault setup and access
1. On first launch, set a master password (minimum eight characters).
2. Later launches unlock the random vault root key with that password.
3. The library index is authenticated-encrypted and is only read after vault unlock.

## Import
1. Choose a downloaded video using Android's system document picker.
2. Optionally assign a separate password to that video.
3. The selected content stream is encrypted directly into the app-private PVID store.
4. The original file in Downloads is not modified or deleted.

## Playback
1. Open the vault and select Play.
2. Videos with an individual password ask for it before playback.
3. Media3 reads through the PVID DataSource. Random-access reads decrypt and authenticate only the required 1 MiB chunks in memory.
4. Closing the player releases the reader and clears its key and chunk cache.

## Password rotation
- Master-password rotation re-wraps the vault root key.
- Individual video-password rotation re-wraps that video's data key in the redundant PVID header slots.
- Neither operation rewrites encrypted media chunks.

## On-device validation still required
Test imports from Downloads and Files, MP4/H.264, MP4/HEVC, MKV, WebM, seeking, audio tracks, large files, wrong passwords, password removal, abrupt process termination during import, and low-storage conditions on physical Android 16 devices.