# Movies TV app v1.8

Simple Android TV movie list for `/sdcard/Movies`.

## v1.8 changes
- Fixed MediaStore queries for Android 9 and older (API 23–28) alongside Android 10+ and added a direct `/sdcard/Movies` fallback for unindexed video files.
- Updated the TV UI with 16:9 rounded video thumbnails, duration badges, file sizes, explicit D-pad navigation, focus restoration, and a Leanback launcher banner.
- Fixed thread-safety in `scanAndRefresh()`, eliminated duplicate startup scans, downscaled fallback thumbnails to prevent out-of-memory crashes, and added playback/delete fallbacks for TCL and Android 10/11+ devices.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
