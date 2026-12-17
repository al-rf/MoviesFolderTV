# Movies Folder TV v1.4

This update adds a polished launcher icon and much clearer Android TV remote focus feedback.

## What's new in v1.4

- New dark, metallic film-and-play launcher icon, including Android adaptive icon resources.
- Refresh and Delete are now large, custom TV-friendly controls rather than low-contrast default Android buttons.
- Focused controls use a bright red fill, a white outline, and a slight scale/elevation effect so the remote's current selection is obvious.
- Video rows also receive a clear focus treatment.
- The video list is scrollable and allows focus effects to render without clipping.
- Existing refresh, delete, and TCL native-player behavior is retained.

## Build

This is the source project for the existing GitHub Actions workflow. Extract the ZIP and copy its contents over your existing `MoviesFolderTV-cloud-build` project folder, including the hidden `.github` folder.

Then from that project folder run:

```bash
git add .
git commit -m "Add launcher icon and clearer TV focus styles"
git push
```

In GitHub, open **Actions**, select the latest successful **Build Movies APK** run, and download the `Movies-TV-debug-apk` artifact. Extract `app-debug.apk`.

## Install on the TV

Because GitHub-hosted debug builds use a temporary signing key, uninstall the previous app before installing this build:

```bash
adb uninstall com.example.moviesfoldertv
adb install app-debug.apk
```

Uninstalling the app does not delete videos in `/sdcard/Movies/`.


Version 1.4 refreshes the launcher icon with a vibrant, abstract glass-gradient play mark.
