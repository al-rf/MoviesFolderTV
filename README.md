# Movies TV app v2.2

Simple Android TV movie list for `/sdcard/Movies`.

## v2.2 changes
- Fixed `ScrollView` clipping (`clipChildren = true`, `clipToPadding = true`) so scrolled movie rows never draw over or behind the top header and storage bar.
- Complete modern cinema UI overhaul: matte charcoal `#0B0B0D` canvas, compact single-line header with inline segmented storage bar, borderless movie rows with crisp focus spotlight, larger 16:9 thumbnails, and clean typographic metadata.
- Redesigned minimalist vermilion & off-white geometric cinema logo (`ic_launcher` + `tv_banner.xml`).

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
