# Movies TV app v2.4

Simple Android TV movie list for `/sdcard/Movies`.

## v2.4 changes
- Full-bleed 16:9 Android TV / Leanback launcher banner (`tv_banner_art.png` across `mdpi`–`xxxhdpi` + `drawable/` fallback) set on both `<application>` and `<activity>`, and overwritten `tv_banner.xml` / `ic_launcher_foreground.xml` so pasting over older repo versions never leaves stale icons behind.
- Custom portrait app icon + warm saffron gold (`#F9BA17`) and crimson (`#D9464A`) accents across the dark UI.
- Added an `A–Z` / `Recent` sort toggle in the header (saved in `SharedPreferences`).
- Improved the storage bar with distinct colors (`Gold` for Movies, `Blue` for Other, dark track for Free) and a clear dot legend.
- Expanded filename parsing for dashes, dots, underscores, and multi-part release tags, and removed redundant Play indicators.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
