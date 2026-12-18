# Movies TV app v2.9

Simple Android TV movie list for `/sdcard/Movies`.

## v2.9 changes
- **Pure official movie titles:** Matched movies drop `(Year)` from the headline (e.g. `Dune: Part Two`, `Interstellar`) for a cleaner TV shelf while keeping the release year inside the Info panel and Delete confirmation dialog.
- **At-a-glance officialized indicator:** TMDB-matched rows show a quiet gold rating cue (`★ 8.2`, or `TMDB` if unrated) right in the metadata line—zero extra pills—clearly distinguishing matched movies from unrecognized local videos.
- **Movie Info button & overlay (zero extra API calls):** Matched rows gain an `Info` button (`[Card] → [Info] → [Delete]`) powered by `&append_to_response=release_dates,credits` on the existing `/3/movie/{id}` request (cached offline in `tmdb_cache_v3.json`, reusing existing `w1280` backdrops without re-downloading). Opens a cinematic card showing rating, year, age rating, runtime, genres, tagline, synopsis, director, top cast, filename, and **Play** / **Close** buttons.
- Keeps v2.8 full-bleed TMDB backdrops, disabled slideshow on matched movies, MP4 chapter-track subtitle filter, v2.7 year-less runtime matching, v2.6 live folder watching & "Ends at" clock, v2.5 MKV EBML subtitle detection, aligned 3-color storage bar, locked Sort button width, and full-bleed 16:9 TCL banner.

## Optional TMDB setup (GitHub Actions secret)
No API key is hardcoded in source control.
1. Create a free TMDB API key (v3 API key or v4 Read Access Token) at `themoviedb.org/settings/api`.
2. In your GitHub repo, go to **Settings → Secrets and variables → Actions → New repository secret**.
3. Name it `TMDB_API_KEY`, paste the key/token, and save.

For local Gradle builds, you can also set `tmdb.apiKey=YOUR_KEY` in `local.properties` or export `TMDB_API_KEY`.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
