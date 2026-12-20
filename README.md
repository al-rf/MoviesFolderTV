# Movies TV app v3.1

Simple Android TV movie & TV episode list for `/sdcard/Movies`.

## v3.1 changes

- **TV show & episode support:** Automatically detects common episode patterns (`S01E02`, `1x02`, `Season 1 Episode 2`, with or without premiere year) in `/sdcard/Movies` and looks them up via TMDB's TV endpoints (`/search/tv`, `/tv/{id}`, and `/tv/{id}/season/{season}/episode/{episode}`).
- **Mixed list, zero extra folders:** Episodes sit cleanly alongside movies as **`Show Name · S01E02`** with the official episode title right underneath, episode-aware **Info** overlay (`S01E02 · Episode Title`, TV rating, US `TV-MA`/`TV-14` content rating, episode runtime, synopsis, Creator & cast), and episode title in the Delete confirmation dialog.
- **Shared low-storage artwork:** Uses the show's `w1280` backdrop (`tv_{id}_bd1280.jpg`, prefixed so IDs can never collide with movies), falling back to episode still (`w780`) or poster (`w342`), and deletes cached artwork automatically once no remaining episode references it.
- **Seamless upgrade from v3.0:** Preserves cached movie metadata/artwork and automatically retries any TV episode that previously missed movie search.

## v3.0 changes
- **Cache & artwork housekeeping:** Automatically removes superseded `tmdb_cache_v1`/`v2` files, temp files, legacy `w500` `*_bd.jpg` files, and unreferenced artwork JPEGs on startup (preserving `w1280` backdrops during upgrades).
- **No ghost rows:** Skips stale MediaStore entries when a file was deleted outside the app.
- **Single-pass backdrop decode & lower GPU overdraw:** Decodes each `w1280` backdrop once (`RGB_565`) to feed both the full-screen background and scaled card thumbnail, and hides ambient glow views while an opaque backdrop covers them.
- **Leak-proof dialogs & config handling:** Tracks and dismisses open Info/Delete dialogs in `onDestroy()` and handles keyboard/navigation/size `configChanges` in `AndroidManifest.xml` without recreating `MainActivity`.
- **Better sequel matching:** Normalizes Roman/word numerals (`Part 2` ↔ `Part Two`, `Part II` ↔ `Part 2`, `Chapter IV` ↔ `Chapter 4`) while preserving titles like *I, Robot* and *I Am Legend*.
- **Shelf sorting & remote polish:** Ignores leading `The`/`A`/`An` in `Sort: A–Z` (*The Batman* sorts under **B**), adds remote shortcuts (`Info`/`Menu`/`Y`/`I` opens Info, `Play`/`Play-Pause` launches TCL player), upgrades Info hero artwork to crisp `w1280` if opened early, and aligns `Refresh → ↓` with the right-hand buttons.

## Optional TMDB setup (GitHub Actions secret)
No API key is hardcoded in source control.
1. Create a free TMDB API key (v3 API key or v4 Read Access Token) at `themoviedb.org/settings/api`.
2. In your GitHub repo, go to **Settings → Secrets and variables → Actions → New repository secret**.
3. Name it `TMDB_API_KEY`, paste the key/token, and save.

## Build
Use the existing GitHub Actions workflow, or run `gradle --no-daemon assembleDebug` in this directory.
APK: `app/build/outputs/apk/debug/app-debug.apk`.
