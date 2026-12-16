# Device validation checklist

Run these checks on the target Android phone and on an SD-card destination if available.

## Basic security and portability
- [ ] Encrypt a downloaded MP4 with a master password.
- [ ] Copy the .pvid to another device with the app installed and unlock with the same password.
- [ ] Confirm a wrong password is rejected.
- [ ] Confirm playback does not create a full plaintext video file.
- [ ] Change a v4 file password and confirm the new password works while the old one no longer works.

## Batch encryption and private filenames
- [ ] Select at least three videos in one picker session.
- [ ] Confirm encrypted output names are sequential, e.g. 1.pvid, 2.pvid, 3.pvid.
- [ ] Check that an original filename does not appear in the encrypted filenames or unencrypted header metadata.
- [ ] Confirm one batch password unlocks every file in the batch.
- [ ] Enable delete-original and confirm each source is deleted only after its encrypted output succeeds.
- [ ] Force one source failure and confirm already-completed outputs remain and later sources are retained.

## Batch decryption and name restoration
- [ ] Select multiple .pvid files in one picker session.
- [ ] Enter different individual passwords for different files.
- [ ] Confirm each original filename and extension is restored for PVID v4 files.
- [ ] Confirm v2/v3 files still open and use their filename fallback.
- [ ] Confirm each encrypted source is deleted only after its restored output succeeds.
- [ ] Cancel a password prompt and confirm no batch outputs are written.

## Player
- [ ] Test seek, play/pause, and buffering on short and large files.
- [ ] Cycle playback speed through all choices.
- [ ] Test Fit, Fill, and Zoom without cropping controls permanently.
- [ ] Test Repeat on/off.
- [ ] Test immersive mode and confirm system bars return when closing the player.
- [ ] Test embedded audio/subtitle codecs supported by Android's Media3 extractors.

## Storage, reliability, and battery
- [ ] Set independent encrypted and decrypted folders.
- [ ] Test internal shared storage and SD-card folders.
- [ ] Test providers that deny source deletion and confirm originals remain.
- [ ] Test very large files and confirm no full plaintext staging copy is produced.
- [ ] Monitor battery and temperature during extended encryption, decryption, and playback.
