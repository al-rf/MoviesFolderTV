# Movies TV app v2.6

Simple Android TV movie list for `/sdcard/Movies`.

## v2.6 changes
- **Live folder watching:** Uses `FileObserver` on `/sdcard/Movies` (plus direct subdirectories) with transfer-stability checks so copied/deleted videos appear or disappear automatically without half-copied files showing up early.
- **Live "Ends at" time:** Focused movie cards show when playback will finish (respecting the TV's 12h/24h clock setting), updated every minute on the minute.
- **Ambient thumbnail glow:** Extracts a balanced dominant color from each movie thumbnail (cached in memory) and smoothly crossfades a subtle radial glow behind the list while gently tinting the opaque top bar.
- **Animated hover previews:** Pausing on a movie card for ~0.9s loads 3 alternate frames on a dedicated background thread and gently crossfades them with subtle zoom, cancelling immediately on scroll.
- Keeps v2.5 embedded MKV subtitle detection (`MediaExtractor` + Matroska EBML fallback), aligned 3-color storage bar, locked Sort button width, relative dates in `Recent` mode, and trimmed `mdpi`–`xxhdpi` full-bleed 16:9 TCL banner.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
