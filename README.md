# Movies TV app v1.7

Simple Android TV movie list for `/sdcard/Movies`.

## v1.7 changes
- TV storage usage percentage is calculated from `StatFs` used/total bytes and explicitly applied to a determinate progress bar.
- Each movie row shows a thumbnail extracted from the video itself (no external service or network required).
- Each movie row shows its file size.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
