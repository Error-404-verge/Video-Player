# Physical device validation checklist

Run these checks on the target Android 16 phone before relying on the app for important files:

- Install the debug APK and create a master password.
- Close and reopen the app; verify the correct master password unlocks the vault and an incorrect one fails.
- Import an MP4 from Downloads without a separate password; verify it appears in the library.
- Play, pause, seek forward/backward, rotate the device, and close playback.
- Import a second video with a separate password; verify it refuses playback with a wrong password and plays with the correct one.
- Change that video's password, test the new password, then remove the separate password and test again.
- Change the master password and verify the old password no longer unlocks the vault.
- Delete one protected video and verify it disappears from the library.
- Test a large video and leave adequate free space for the encrypted copy.
- Confirm Android's secure-window behavior and verify the app does not create a plaintext playback file.

The app is offline-only and does not need an always-running service. Playback and encryption should stop when the user leaves those screens or closes the app.