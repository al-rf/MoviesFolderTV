# Movies TV app v2.1

Simple Android TV movie list for `/sdcard/Movies`.

## v2.1 changes
- Redesigned adaptive app icon (vector foreground/background + legacy PNG mipmaps) and upgraded the Android TV Leanback banner (`320x180`).
- Added a segmented TV storage bar showing Movies space vs. Other TV space vs. Free space, with low-space warnings.
- Added a custom dark TV delete dialog matching the app theme, subtle thumbnail play-overlay animation on focus, and crisp format/resolution/`SUB` badges.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
