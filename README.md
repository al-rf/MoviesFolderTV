# Movies Folder TV v1.2

Changes:
- Explicitly launches the TCL video activity found on your TV: `com.tcl.ui_mediaCenter/com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity`.
- Adds a Delete button beside each video, with an in-app confirmation. Android 11+ also shows its own system deletion confirmation.
- Retains automatic scanning and the Refresh button.

## Update your local GitHub project
Extract this ZIP, copy its contents over your existing local project folder, then run:

```bash
git add .
git commit -m "Force TCL player and add delete"
git push
```

GitHub Actions builds the new APK. Download the `Movies-TV-debug-apk` artifact from the latest successful run and extract it.

## Install on the TV

```bash
adb uninstall com.example.moviesfoldertv
adb install app-debug.apk
```

Important: each GitHub-hosted debug build gets a fresh debug signing key. Uninstall the previous app before installing this new APK, or Android may report `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. This removes the app, not your videos in `/sdcard/Movies/`.

Playback is directed explicitly to the TCL activity identified from your device's package dump and receives the MediaStore content URI with read permission. If the TCL firmware requires a private URI format or extras, we may need one more device-specific adjustment.
