# Physical-device validation checklist

## Folder settings
- [ ] First encryption asks for an encrypted-video folder.
- [ ] A second encryption reuses the selected encrypted folder without asking.
- [ ] Settings can change the encrypted-video folder.
- [ ] First decryption asks for a decrypted-video folder independently.
- [ ] A second decryption reuses the selected decrypted folder without asking.
- [ ] Settings can change the decrypted-video folder.
- [ ] Repeat with Internal shared storage and removable SD-card locations.

## Password modes and portability
- [ ] Encrypt one video using the saved master password.
- [ ] Encrypt another video using only an individual password.
- [ ] Confirm each file asks for the correct password type.
- [ ] Copy each .pvid file to a second Android phone and open it with the same password, without transferring app data.
- [ ] Change the locally saved master password in Settings; confirm existing files still retain their original password.
- [ ] Change an individual .pvid password and check that media bytes remain unchanged.
- [ ] Open a previous-beta PVID v2 master-only file.
- [ ] Open a previous-beta PVID v2 combined-password file with both old passwords.

## Encryption/decryption and deletion
- [ ] Encrypt a sample MP4 and compare the original size/content before and after.
- [ ] Keep the original unencrypted source when the delete checkbox is off.
- [ ] Request source deletion and confirm it happens only after successful encryption.
- [ ] Decrypt a PVID file and verify the restored bytes match the original.
- [ ] Keep the encrypted original when the delete checkbox is off.
- [ ] Request encrypted-source deletion and confirm it happens only after successful decryption.
- [ ] Test a provider that refuses deletion; verify output is retained and source is not falsely reported as deleted.
- [ ] Test interrupted import/decryption, low storage, SD removal, and write denial. Partial destination files should be removed where provider permits.

## Playback and codecs
- [ ] MP4/H.264 with AAC audio.
- [ ] MP4/HEVC where device decoder supports it.
- [ ] MKV and WebM where supported by Media3/device decoders.
- [ ] Seek near start, middle, and end of large videos.
- [ ] Test wrong passwords and tampered chunks.

## Battery
- [ ] Confirm no background service remains after leaving the app.
- [ ] Measure encryption/decryption and continuous playback battery use on the AI+ Nova 2 Power.
