# Movies TV app v2.3

Simple Android TV movie list for `/sdcard/Movies`.

## v2.3 changes
- Replaced the app icon and TV banner with the custom portrait artwork and adopted its warm saffron gold (`#F9BA17`) and crimson (`#D9464A`) accents across the dark UI.
- Added an `A–Z` / `Recent` sort toggle in the header (saved in `SharedPreferences`).
- Improved the storage bar with distinct colors (`Gold` for Movies, `Blue` for Other, dark track for Free) and a clear dot legend.
- Expanded filename parsing for dashes, dots, underscores, and multi-part release tags, and removed redundant Play indicators.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
