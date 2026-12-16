# Physical-device validation checklist

## Storage and portability
- [ ] Import a downloaded MP4 and save to a folder in Internal shared storage.
- [ ] Import another video and save to removable SD-card storage.
- [ ] Confirm the original source files remain unchanged.
- [ ] Confirm the output is a single .pvid file and no plaintext staging copy appears in app storage.
- [ ] Copy a .pvid file to a second Android device, install the app, and open it using the same master password.
- [ ] Repeat with a video-specific second password enabled.
- [ ] Confirm that opening requires no original-device app data, account, or network.

## Playback
- [ ] MP4/H.264 with AAC audio.
- [ ] MP4/HEVC where device decoder supports it.
- [ ] MKV and WebM where supported by Media3/device decoders.
- [ ] Seek near start, middle, and end of large files.
- [ ] Verify wrong master and wrong second passwords are rejected.
- [ ] Verify tampering with an encrypted chunk is detected.

## Password rotation and failure handling
- [ ] Change master password and confirm encrypted media bytes are unchanged.
- [ ] Add, change, and remove a second video password.
- [ ] Confirm duplicate .pvid copies retain their previous passwords after one copy is changed.
- [ ] Cancel destination selection and confirm no output file is left.
- [ ] Interrupt an import and confirm a partial file is removed where provider permits.
- [ ] Test low free space, write denial, SD removal, and non-seekable cloud document providers.

## Battery
- [ ] No persistent service or wake lock after leaving the app.
- [ ] Measure import energy on a large video.
- [ ] Measure continuous playback and ensure only requested chunks are decrypted.
