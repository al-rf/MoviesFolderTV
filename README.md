# Movies TV app v2.7

Simple Android TV movie list for `/sdcard/Movies`.

## v2.7 changes
- **TMDB movie recognition (no filename year required):** Looks up movies on TMDB and verifies candidates against the video file's actual runtime (`durationMs` vs TMDB `runtime`) so movies without a year in the filename—and remakes—resolve accurately while home videos stay untouched.
- **Official titles & 16:9 artwork:** Matched movies display TMDB's official `Title (Year)` formatting and crisp cached 16:9 backdrop artwork (poster fallback if no backdrop exists). Raw filenames remain shown underneath, and hover previews still crossfade through real video frames.
- **Offline cache:** Matched metadata (`filesDir/tmdb_cache_v1.json`) and artwork JPEGs (`filesDir/tmdb_art/`) are cached locally for instant offline browsing and cleaned up automatically when a video is deleted.
- Keeps v2.6 live folder watching (`FileObserver`), live "Ends at" clock, ambient thumbnail glow, animated multi-frame hover previews, v2.5 embedded MKV subtitle detection, 3-color storage bar, locked Sort button width, and full-bleed 16:9 TCL banner.

## Optional TMDB setup (GitHub Actions secret)
No API key is hardcoded in source control.
1. Create a free TMDB API key (v3 API key or v4 Read Access Token) at `themoviedb.org/settings/api`.
2. In your GitHub repo, go to **Settings → Secrets and variables → Actions → New repository secret**.
3. Name it `TMDB_API_KEY`, paste the key/token, and save.

For local Gradle builds, you can also set `tmdb.apiKey=YOUR_KEY` in `local.properties` or export `TMDB_API_KEY`. If omitted, the app compiles and runs normally using local filename cleaning and video frame thumbnails.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
