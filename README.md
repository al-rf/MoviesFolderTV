# Movies for Android TV — v1.6

A simple, remote-friendly video browser for the TCL Android TV. It lists videos in the TV's internal `/Movies` folder and opens them with the TCL stock media player.

## What's in v1.6

- Restores the simple, straightforward filename list. No movie posters, backdrops, metadata lookup, external movie database, or API key setup.
- Keeps the modern Movies launcher icon.
- Keeps clear remote-control focus styling for the Refresh, Play, and Delete controls.
- Shows the combined size of videos in the Movies folder and the TV's available storage, with a storage usage bar.
- Refreshes the list and storage figures after deletion and when the app resumes.
- Retains playback through the TCL stock media player.

## Build with GitHub Actions

Extract the ZIP and copy the project contents over your existing `MoviesFolderTV-cloud-build` folder, including the hidden `.github` folder.

```bash
git add .
git commit -m "Restore simple movie list and keep storage stat"
git push
```

In GitHub, open **Actions**, select the latest successful **Build Movies APK** run, and download `Movies-TV-debug-apk`. Extract `app-debug.apk`.

## Install on the TV

GitHub-hosted debug builds may use a different temporary signing key between runs. If Android refuses an update because of a signature mismatch, uninstall the old app first:

```bash
adb uninstall com.example.moviesfoldertv
adb install app-debug.apk
```

Uninstalling the app does not delete videos in `/sdcard/Movies/`.

## Storage display

The first figure is the combined size of indexed videos in `/Movies`. The second is the available shared storage on the TV. The progress bar shows overall shared-storage usage, not just the Movies folder.
