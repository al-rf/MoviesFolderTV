# Wiesflix (Movies TV app) v4.15

Simple Android TV movie, TV show & personal video browser for `/sdcard/Movies` and mounted USB drives (keeps package name `com.example.moviesfoldertv`).

## v4.15 changes (Removed carousel scrolling; kept centered gold focus glow)
- **Removed all carousel functionality:** Stripped mirror clones, wrap dividers, wrap hint pill, focus normalization, and wrap-around logic so every shelf is once again a clean, simple linear row (no extra views or edge behavior).
- **Kept centered warm-gold focus glow & all visual/scrolling fixes:** Preserved the symmetric `CardGlowDrawable` glow behind focused cards, unclipped concentric `CardBorderDrawable` borders, `1.075×` zoom, fast O(1) D-pad scrolling, and animated `WiesflixWordmarkView` startup/idle choreography.

## Previous v4.14 changes

## v4.14 changes (Centered gold focus glow & true physical endless carousel)
- **Fixed off-center yellow focus glow:** On Android 9+, elevating `frontWrap` with `outlineSpotShadowColor` used RenderThread's fixed center overhead spotlight, shifting the yellow glow sideways on left and right cards. Focused cards now keep `frontWrap`/`borderView` at `elevation = 0f` (keeping `card.elevation` purely for Z-ordering over neighbors) and render a dedicated hardware-accelerated `CardGlowDrawable` behind the card—10 concentric rounded-rect layers with smooth radial falloff, 100% dead-center on every card regardless of screen position (API 23–35 safe, cached via `ConstantState`).
- **True physical endless carousel:** When a shelf is wider than the screen, mirror clone cards (`min(N, 8)` per side) now sit physically beyond subtle vertical gold hairline dividers (`│↻│`) on **both** ends of the shelf—so Movie #1 literally sits to the right of the last movie, and the last movie sits to the left of Movie #1.
  - Zero duplicate IO/TMDB/retriever work: clones mirror artwork, poster width transitions, titles, and episode badges straight from their real card via `mirrorClones`.
  - Pixel-exact silent normalization: once focus settles on a clone (or immediately on rapid key holds / near either outer edge), `scrollX` shifts by `real.left - clone.left` *before* swapping focus back to the matching real card under a guard flag—zero visible jump, zero flicker, and `carouselWrapHint` cues you softly when crossing end ↔ start.
  - Short shelves that fit on screen stay completely linear with zero clones or dividers (re-checked after layout and debounced poster upgrades).

## Previous v4.13 changes

## v4.13 changes (Unclipped concentric card borders & conditional carousel scrolling)
- **Fixed card corner artifacts at the root:** Moved `borderView` out of `frontWrap`'s `clipToOutline` hierarchy to an unclipped sibling right above `frontWrap`, and replaced `GradientDrawable.setStroke()` with a custom `CardBorderDrawable` built from concentric `EVEN_ODD` rounded-rect paths sharing the exact same arc center as the card clip.
  - The focused `3dp` gold border wraps `1dp` outside `frontWrap`'s clipped artwork edge so zero pixels or anti-aliasing fringes can ever poke out, and neither border edge gets chopped or stair-stepped by `clipToOutline`.
  - Idle and selected `1dp` hairlines sit cleanly flush with the same `0.5px` seam cover, and `applyPosterModeToCard()` resizes the sibling border whenever a fallback card upgrades to a TMDB poster.
- **Conditional wrap-around shelf carousel:** When a shelf is genuinely wider than the screen (excluding the loop marker itself, re-evaluated after layout and poster upgrades), pressing **Right** past the last movie wraps straight to the first movie—and **Left** from the first wraps straight to the last—with zero extra view duplication. Shorter shelves that fit on screen stay non-wrapping.
- **Subtle wrap indicator:** Added a quiet vertical gold hairline + `↻ Start` marker after the final card on carousel-enabled shelves, plus a subtle `↻ Back to start` / `↻ Jumped to end` cue tucked on the right edge of the bottom category bar whenever you cycle around.

## Previous v4.12 changes

## v4.12 changes (Animated Wiesflix wordmark on startup & idle, smoother idle fade-out)
- **Kept app icon & `WIESFLIX` wordmark visible during idle full-screen mode:** Added a soft top-left corner shade (`idleBrandScrim`) that fades in gently over bright artwork while leaving the square icon and wordmark anchored cleanly at the top-left (secondary header controls still fade away).
- **Netflix-style `WIESFLIX` stroke animation:** Replaced the static header `ImageView` with a custom `WiesflixWordmarkView` built directly from the arched gold `wiesflix_wordmark` drawable (`mdpi`–`xxxhdpi` safe, zero seams at rest).
  - **On app startup:** Runs the forward intro live—the arched gold **W** draws itself stroke-by-stroke across all 4 strokes with a subtle warm-gold tip glow, settles with a soft icon pulse, and unfolds **I → X** into **WIESFLIX**.
  - **During idle showcase:** Calmly loops the full choreography—**X → I** cascade behind **W**, **W** reverse-erases itself back to top-left, pauses briefly on just the square app icon, then writes **W** back and unfolds **WIESFLIX** again (canceling immediately and snapping back cleanly on any remote keypress).
- **Smoother, less hasty idle fade-out:** Replaced the abrupt `560ms` ease-out exit with an unhurried cinema curve (`PathInterpolator(0.35, 0, 0.25, 1)`) and staggered `1.15s–1.75s` dissolves across actions/tabs, hero metadata, poster shelf, title glide, and backdrop scrim (while keeping wake-up crisp at `340ms`).

## Previous v4.11 changes

## v4.11 changes (Flush border corner radius, restored card zoom & even snappier fast scrolling)
- **Fixed yellow focus border corner radius mismatch:** `GradientDrawable` strokes inset by `strokeWidth / 2` and keep `cornerRadius` on the inset path, which previously made the `3dp` gold border curve tighter (`11.5dp` outer radius) than `frontWrap`'s `10dp` `clipToOutline`, letting the card artwork poke out at all 4 corners. `thumbBorderDrawable()` and stacked TV card backs now subtract half the stroke width from the radius so the outer border edge sits flush with the card corners on every density.
- **Fixed selected card zoom not animating:** Previously `applyCardBorderAndAlpha()` called `r.cardView.animate().cancel()` right after `animateFocus()` started `scaleX`/`scaleY` (`1.075×`), canceling the zoom animation immediately on every focus change. Alpha dimming now runs on its own tracked `ObjectAnimator` per card while `animateCardFocus()` handles `scaleX`/`scaleY` cleanly—and also elevates `frontWrap` (which owns the rounded outline) so the warm rounded gold shadow halo renders properly on Android 9+.
- **Kept & sharpened rapid D-pad scrolling:** Preserved all v4.9 O(1) fast-scroll optimizations and tightened them further for large SSD libraries:
  - Evaluates `selectItem()` before `animateCardFocus()` so rapid repeat detection is accurate on the current keypress.
  - Snaps both `scale` and `alpha` cleanly during rapid key holds (zero overlapping GPU animator churn, while keeping the focused card visibly zoomed at `1.075×`), and snaps the previous transition card down immediately on hold start.
  - Eliminated the O(N) `hasFocus()` scan on card focus changes (`knownFocusedRef`) and O(N) `indexOf()` parallax lookup (`ref.shelfIndex`).
  - Made rapid `ensureVisibleWithMargin()` call `scrollTo()` synchronously on the same frame when already laid out (no extra frame lag).
  - Reuses the cached idle `ConstantState` border drawable during initial card creation and skips redundant `"Ends [time]"` fade animations while scrolling rapidly.

## Previous v4.10 changes

## v4.10 changes (Netflix-style gold wordmark & idle full-screen showcase mode)
- **Netflix-style `WIESFLIX` wordmark (Option C):** Replaced the plain header text with the crisp, arched `#F9BA17` wordmark with baked soft shadow across `mdpi` / `hdpi` / `xhdpi` / `xxhdpi` / `xxxhdpi` drawables, sitting vertically centered next to the square app icon.
- **Full-screen idle showcase mode:** After 25 seconds of inactivity on the shelf (with no dialog open), the header, buttons, metadata, overview, poster shelf, and bottom tabs smoothly fade away and the scrim softens to showcase the movie or TV show artwork full screen with a gentle breathing zoom and clean bottom-left title logo.
- **Instant press-any-key resume:** Pressing any button (volume keys pass through untouched) smoothly restores the interface right where you left off and consumes that single wake keypress so nothing is accidentally clicked or moved.

## Previous v4.9 changes
## v4.9 changes (Hero transition polish & smooth rapid D-pad scrolling)
- **Removed bottom-up hero text slide:** Replaced the staggered `9dp` upward bounce and dim `0.2` flash on `heroTitleSlot` / `heroSubtitle` / `heroOverview` with a subtle, unified pure-opacity settle (`0.45 → 1.0`, `140ms`, zero movement) during calm single steps—and instant crisp updates (`alpha = 1.0`) while holding Left/Right so text never flickers or bounces.
- **Smooth rapid Left/Right shelf scrolling:**
  - Switched card border & neighbor-dimming updates to **O(1)** (caches border `ConstantState` drawables and updates only the 2 changing cards instead of allocating drawables and animating every card on every keypress).
  - Skipped redundant bottom-tab `SpannableString`/`Typeface`/`layoutParams` indicator rebuilds when staying in the same category, and canceled stale indicator width animators on rapid tab changes.
  - Replaced full-shelf `rebuildRowFocusChain()` loops on horizontal keypresses with O(1) `updateActiveFocusAnchors()`.
  - Disabled competing `HorizontalScrollView` smooth scrolling, canceled stacked scroll posts, and switched to immediate viewport catch-up (`scrollTo`) during fast key holds so focus stays locked to the screen at full remote repeat speed.
  - Deduplicated `lookupTmdbEntry()` inside `selectItem()`, debounced uncached hero logo disk decodes (`110ms`) during fast scrolling, skipped hover previews during rapid holds, and shortened backdrop parallax glide (`200ms`) while holding arrows.

## Previous v4.8 changes
## v4.8 changes (Series-level TV show hero & Info card)
- **TV show hero is now about the series, not the first episode:** Grouped TV show cards now display the show's **premiere year**, **episode count**, **content rating**, **genres**, **series TMDB rating**, and **series overview** instead of episode 1's air date, resolution, rating, or plot summary.
- **Removed episode subtitle from show hero:** Hides the `"S1 E1 · Pilot"` / `"Last played · ..."` line on the TV show hero so it stays clean and focused on the show itself.
- **Series-level Info dialog:** Pressing **Info** on a grouped TV show hero (or remote Info/Menu key) now opens a series-level Info card with the show's tagline, premiere year, episode count, rating, overview, credits, and total library size (while pressing Info on an individual episode inside **Episodes** keeps episode-specific details and codec info).
- **Automatic offline backfill for cached TV shows:** Stores `showOverview`, `showYear`, `showVoteAverage`, `showVoteCount`, and `showChecked` alongside existing episode cache entries, with an in-memory `showDetailsCache` so already-cached TV shows backfill once per series with a single TMDB request.

## Previous v4.7 changes
## v4.7 changes (Polish, motion & USB/memory performance upgrades)
- **Focused card depth & warm gold halo:** Focused poster cards lift slightly further (`1.075×`, `18dp` warm gold shadow on Android 9+) with a crisp `3dp` gold border, while unfocused neighbors gently dim (`0.80` alpha while browsing cards, restoring smoothly when focus leaves the shelf).
- **Subtle backdrop horizontal parallax:** Keeps a slight overscan (`1.045×`) on full-screen backdrops and nudges them smoothly left/right (`±22dp` total range) as you navigate along a shelf.
- **Animated top bar & sliding bottom tab indicator:** Hidden top-bar controls (subtitle, divider, storage meters, Refresh) slide smoothly down on reveal and back up on hide. The bottom category bar now uses a single sliding `2dp` gold indicator that glides smoothly between **Movies**, **TV Shows**, and **Other**.
- **Instant Episodes picker for large TV shows:** Lazily loads episode thumbnails and missing durations strictly for rows around the visible viewport/focus window (instead of queueing 100+ jobs at once over USB), and cancels pending work immediately when the dialog closes.
- **Faster USB scanning & lock-free TMDB caching:** Caches directory listings inside `detectSubtitles()` (cleared on refresh), adds an O(1) `filename:size` prefix index for `TmdbMetadataStore.findCachedForFile()`, and debounces TMDB JSON saves asynchronously outside the cache lock (with an ordered disk-write lock and synchronous flush on `onPause()` / `onDestroy()`).
- **Low-memory safety (`onTrimMemory` / `onLowMemory`):** Gracefully trims preview, logo, backdrop, and thumbnail caches under Android TV memory pressure so Wiesflix stays alive while watching videos in TCL’s player.

## Previous v4.6 changes
## v4.6 changes (AVI decoder-handoff fix, strict TCL VideoPlayerActivity priority & Info codec readout)
- **Prevents `MediaMetadataRetriever` decoder contention on playback:** Pauses all background thumbnail and hover-preview frame extraction the instant **Play** is pressed (and while paused), and waits up to 200ms for any active retriever to finish `release()` cleanly on its worker thread before launching TCL's `VideoPlayerActivity` so scarce TV hardware video decoders are never starved on startup.
- **Strictly prioritizes `VideoPlayerActivity`:** Updated `openInTclPlayer()` so it never lets a secondary `"video"`/`"player"` activity inside `com.tcl.ui_mediaCenter` preempt `com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity`, and keeps a clean `file://` + `video/*` retry on the exact same `VideoPlayerActivity` before trying `content://` or secondary TCL activities.
- **On-screen codec & TV decoder readout in Info card:** Probes stream headers via `MediaExtractor` (without opening a decoder) and checks `MediaCodecList` to show exact video/audio codecs (e.g. `MPEG-4 (Xvid/DivX) (no system decoder) / MP3`) subtly in the Info card footer.

## Previous v4.5 changes
## v4.5 changes (Netflix-style title logos, rapid-scroll backdrop fix, motion polish & cleaner chrome)
- **Fixed rapid-scrolling background image bug:** Added a 110ms scroll debounce so intermediate cards never queue wasted decodes, promoted any mid-fade front frame onto the back layer before starting the next crossfade (eliminating the snap-back flash), smoothly faded the ambient glow instead of snapping visibility, and scaled the `RGB_565` backdrop cache adaptively (6–14 MB).
- **Netflix-style Hero title logos:** Automatically fetches transparent raster title logos from TMDB (`/movie/{id}/images` and `/tv/{id}/images`) for both new and already-cached titles (skips SVGs and overly dark logos so readability over dark scrims stays crisp, falling back cleanly to the refined `32sp` white title typography).
- **Polished animations & unified dialog design:** Upgraded motion curves to a smooth ease-out `PathInterpolator(0.22, 1, 0.36, 1)`, added subtle Ken Burns settle on backdrop changes, staggered hero content swaps, smooth bottom category shelf transitions, subtle scale/fade entrances across Info / Episodes / Delete dialogs, and unified dialog surfaces (`#121216`, `16dp` corners, `#2B2B36` hairline border).
- **Refined `Wiesflix` wordmark & relocated subtitle:** Moved `"Internal & USB · N files"` out from underneath **Wiesflix** and into the hidden top bar beside the storage meters (with a hairline divider), fading in and out together with the storage bars and **Refresh** button. **Wiesflix** now sits vertically centered next to the square icon as a bold, tightly tracked wordmark (`25sp`).
- **Cleaner bottom `TV Shows` count:** Removed the episode count next to `TV Shows` so it displays only the distinct show count, matching `Movies` and `Other`.
- **Small cleanup:** Updated Android app launcher label from `"Movies"` to `"Wiesflix"` and removed the dead unused `formatDuration()` helper. (Preserves the complete v4.4 `.avi` TCL player fix.)

## Previous v4.4 changes
## v4.4 changes (Fixed AVI TCL player launch & intent-filter resolution)
- **Fixed v4.2/v4.3 `.avi` MIME regression:** Previously, `openInTclPlayer()` looped over MIME types on an explicit `setClassName()` intent, so Android always launched iteration #1 (non-standard `"video/avi"`) and never tried `"video/x-msvideo"` or `"video/*"`. Now `.avi` always uses standard `"video/x-msvideo"` first.
- **Added `<queries>` for `com.tcl.ui_mediaCenter`:** Enables Android 11+ (`targetSdk = 32`) package visibility so `openInTclPlayer()` can resolve TCL’s real declared `<intent-filter>` MIME type and entry activity strictly inside `com.tcl.ui_mediaCenter` (never any external player), falling back cleanly to `VideoPlayerActivity` with canonical `file://` + standard MIME.
- **Cleaner handoff to TCL’s decoder:** Calls `stopHoverPreview()` before launching playback so background `MediaMetadataRetriever` threads don't compete for the file/decoder, guards `;` in `buildTclFileUri()`, only sets `FLAG_GRANT_READ_URI_PERMISSION` on `content://` URIs, omits unnecessary `FLAG_ACTIVITY_NEW_TASK` on Activity-to-Activity launches, and passes guessed MIME types to `MediaScannerConnection.scanFile()` so `.avi`/`.divx`/`.xvid` index accurately.

## Previous v4.3 changes

## v4.3 changes (Cleaner hero metadata & auto-hiding Refresh button)
- **Cleaner Hero metadata (year + runtime + resolution):** Removed file size and file type from the Hero bar and added the release year there instead (e.g. `1998 · 1h 35m · 1080p` for movies/episodes, `2007 · 18 episodes · 1080p` for TV shows).
- **File size & file type moved to the Info card:** The subtle footer inside each title’s Info dialog now displays filename, file size, file type (e.g. `MKV`, `AVI`, `MP4`), and storage source.
- **Auto-hide Refresh button with the storage bars:** The top-right **Refresh** button now fades out alongside the storage meters while browsing and smoothly fades back in when navigating up to the top header (remains visible when the library is empty or awaiting permission).

## Previous v4.2 changes

## v4.2 changes (Bottom category bar, autoplay removed, AVI playback fix & hero/episode runtimes)
- **Bottom category tabs (`Movies` · `TV Shows` · `Other`):** Moved category navigation out from between the hero and cards into a clean bottom bar with a subtle top hairline divider, muted item counts, and a crisp `2dp` gold active indicator bar. Pressing **UP** from any card now jumps straight to **Play / Info / Episodes / Delete**; pressing **DOWN** drops directly to the bottom tabs to switch categories.
- **Removed all autoplay functionality:** Removed **Auto-play next episode**, the Up Next countdown dialog, elapsed-time session tracking on resume, and the Episodes dialog toggle. Episodes simply play when selected.
- **Added `.avi` playback support:** Added `divx`/`xvid` scanning alongside `avi` and upgraded TCL built-in player launching to try ordered MIME candidates (`video/avi`, `video/x-msvideo`, `video/msvideo`, `video/divx`, primary MIME, `video/*`) on `com.tcl.ui_mediaCenter` (with a MediaStore URI retry on the exact same TCL activity if needed — no external player chooser).
- **Moved movie runtime to Hero info & ensured TV episode length shows:** Removed the duration corner badge from Movie and Other poster cards and moved runtime into the Hero metadata line (including short sub-minute clips). In the **Episodes** dialog, missing episode durations are now probed asynchronously via `MediaMetadataRetriever` so episode length always appears right below the episode title.

## Previous v4.1 changes

## v4.1 changes (Category tab navigation, auto-hide storage bars, TCL raw file:// fix, TV season title matching & black thumbnail replacement)
- **Removed Continue Watching / Watch from Beginning & progress bars:** Clicking any video plays immediately in TCL’s built-in media player with no resume dialog or watched-proportion bar. (TV **Auto-play next episode** with its On/Off toggle in the Episodes picker remains intact.)
- **Auto-hide top storage meters:** The internal and USB storage bars fade out while browsing movies and smoothly appear when navigating up to the top header (`Refresh`).
- **Category tabs above a single active shelf (fixes TV/Other hero navigation):** Movies, TV Shows, and Other now appear as clean underline text tabs (only non-empty categories shown). Pressing **UP** from any card in any category lands on its tab and **UP** again goes straight to that exact item’s **Play / Info / Episodes / Delete** bar (then **Refresh**).
- **TCL built-in player only (`file://` URI fix):** Removed the **Open with…** button and external player chooser completely. Launches `com.tcl.ui_mediaCenter` with raw unencoded `file://` URIs when paths lack `#`/`?`/`%` (avoiding broken `%20`/`%5B`/`%5D`/`%26` lookups inside TCL’s player), keeps `/storage/` paths (avoiding `/mnt/media_rw/`), strips extra `CLEAR_TOP`/`EXTRA_STREAM`/resume flags, and retries with `video/*` on the same TCL player activity if a specific MIME type is rejected.
- **Full-season TV episode title matching (`MATCHER_VERSION = 4`):** Extracts episode title hints from filenames (e.g. `Phineas and Ferb - S02E35 - Phineas and Ferbs Christmas Vacation ... [UTR]`), scans the full cached season (and Season 0 Specials) when TMDB episode numbering or runtime disagrees with TVDB/broadcast numbering, and falls back to show-level grouping so matched TV episodes always join their show card instead of landing in **Other**.
- **Automatic near-black thumbnail replacement:** Samples frame brightness across a 16×16 grid (`mean < 18 && p95 < 42`); near-black frames are automatically replaced by probing multiple timestamps (`12%`, `22%`, `35%`, `50%`, `65%`, plus `18s`/`45s` on longer videos).

## Previous v4.0 changes

Simple Android TV movie, TV show & personal video browser for `/sdcard/Movies` and mounted USB drives (keeps package name `com.example.moviesfoldertv`).

## v4.0 changes (TCL playback fix, full-screen backdrop, cleaner scrolling, Continue Watching & Auto-Play Next)
- **Fixed TCL player `"Unable to get the media resource file"` regression on every file:** Restored direct canonical `file://` URIs first for TCL's built-in player (`com.tcl.ui_mediaCenter` / `com.tcl.common.mediaplayer.video.UI.VideoPlayerActivity`) with `EXTRA_STREAM`, normalized video MIME type, and resume position extras. Also added an **Open with…** fallback button inside the Info dialog (uses `content://` when available).
- **Full-screen backdrop:** Removed the opaque animated header background so the top bar floats transparently over the movie artwork, softened the top scrim gradient, and added crisp text shadows on the **Wiesflix** title, subtitle, and storage meter labels without hiding any information.
- **Fixed scrolling overlaps:** Enabled strict clipping on the foreground, vertical shelves viewport, shelf blocks, and horizontal row scrollers, disabled overscroll glow artifacts, and vertically centered cards inside taller padded rows (`dp(212)` inside `dp(252)`) so `1.07×` D-pad zoom never collides with shelf headers or the hero stage.
- **Better TMDB recognition (`MATCHER_VERSION = 3`):**
  - Fixed `splitTitleAndYear()` for titles containing a 4-digit year (e.g., `Blade Runner 2049 (2017)`, `2001 A Space Odyssey 1968`).
  - Expanded release/streaming/edition tag stripping (`amzn`, `nf`, `dsnp`, `hmax`, `atvp`, `hulu`, `imax`, `hdr10plus`, `special edition`, `ultimate edition`, `final cut`, `uncut`, `redux`, dot-separated audio tags, etc.).
  - Passes parent/grandparent folder names into TMDB matching (`Show Name/Season 1/S01E01.mkv`).
  - Added extended/director's cut runtime tolerance and subtitle/colon prefix matching.
- **Continue Watching / Watch from Beginning:** Tracks approximate elapsed session time in `SharedPreferences` (since TCL's external player does not return exact playback timestamps), renders a subtle gold progress bar on partially watched cards, and prompts **Continue / From beginning / Mark watched** when reopening.
- **Auto-Play Next Episode:** Automatically offers an 8-second **Up Next** countdown dialog (`Play Now` / `Cancel`) when returning from a completed TV episode, with an **Auto-play next: On/Off** toggle in the Episodes picker footer.

## Previous v3.9 changes

Simple Android TV movie, TV show & personal video browser for `/sdcard/Movies` and mounted USB drives (keeps package name `com.example.moviesfoldertv`).

## v3.9 changes (Wiesflix rebrand, 3 category shelves, better TMDB matching & TCL playback fix)
- **Wiesflix header branding:** Updated the top-left header title from `Movies` to `Wiesflix` while keeping `com.example.moviesfoldertv`.
- **Movies / TV Shows / Other shelves:** Automatically subdivides the library into **Movies**, **TV Shows**, and **Other** (personal/unrecognized videos), showing only non-empty divisions with remote Up/Down navigation, remembered per-shelf cursor positions, and live counts.
- **Personal video still thumbnails:** Added a `MediaMetadataRetriever` frame fallback (sampling 10% into the video, clamped 1.5s–15s) even when MediaStore already reported duration/dimensions so videos in **Other** always show a real video still.
- **Much better TMDB recognition:**
  - Strips apostrophes before punctuation normalization so `"A.Bugs.Life.1998.1080p.BluRay.x264.YIFY"` matches **A Bug's Life** (`1.0` exact score), plus space-collapsed matching and search fallback retries.
  - Supports multi-episode files like `Phineas and Ferb - S01E19-E20 - ... [UTR]` by parsing `endEpisode`, summing combined TMDB episode runtimes, joining episode titles, and displaying `S1 E19–20` / `Season 1, Episodes 19–20`.
  - Bumped `MATCHER_VERSION = 2` so previously unmatched files retry automatically on upgrade while keeping all already-matched entries and cached artwork.
- **Fixed TCL player `"Unable to get the media resource file"`:** Prefers MediaStore `content://` URIs with explicit `ClipData` and `FLAG_GRANT_READ_URI_PERMISSION` (and runs a short `MediaScannerConnection.scanFile` lookup for unindexed USB SSD files before falling back to `file://`), fixing playback errors on removable USB drives and filenames with special characters (`#`, `?`, `&`, `'`, `[`, `]`).
- **Expanded release tags:** Added `rcvr`, `utr`, `qxr`, `tigole`, `joy`, `vyndros` to filename tag stripping and normalized invalid MediaStore MIME types.

## v3.8 changes (reliability, multi-USB storage & cache safety)

Simple Android TV movie & TV episode browser for `/sdcard/Movies` and mounted USB drives.

## v3.8 changes (reliability, multi-USB storage & cache safety)
- **Guaranteed USB folder watching:** `startFolderWatchers()` now reserves watcher slots for every drive's root `Movies/` folder first, then distributes remaining slots (up to 16) breadth-first across subfolders up to depth 2 so internal folders can never starve USB live updates.
- **Multi-USB storage accuracy:** `readStorageSnapshot()` now aggregates `StatFs` capacity across all mounted removable drives (deduplicated by canonical path) and labels multiple drives as `USB (N)` instead of comparing all USB movie bytes against only the first drive.
- **Pause-safe USB mount receiver:** Debounces rapid mount/unmount broadcasts, cancels pending callbacks in `onPause()`/`onDestroy()`, and defers USB refreshes until `onResume()` so background scans don't fire while the TCL player is in the foreground.
- **Duplicate-file TMDB cache protection:** Deleting a movie/episode copy on one drive no longer removes shared TMDB metadata or cached artwork when an identical copy still exists on another drive.
- **Atomic TMDB cache writes:** `saveToDisk()` now prefers atomic `renameTo()` without deleting the existing cache first, with a `.bak` safety fallback if rename fails.
- **One-time `StrictMode` setup:** Moved `StrictMode.setVmPolicy(...)` from `openInTclPlayer()` into `onCreate()` while keeping `file://` playback compatibility for TCL's built-in media player.

## v3.7 changes (Internal + USB storage, Episodes picker clipping & icon fix)
- **Internal + USB portable storage (Android 12+):** Automatically detects mounted removable USB drives and merges `<USB>/Movies` with internal `/sdcard/Movies` into a single A–Z shelf (including TV show stacking across both drives). Listens for USB plug/unplug events and live file changes, shows a dual Internal + USB storage bar in the header when a drive is plugged in, notes `USB` / `Internal` in the Info dialog, and calculates freed space on the right drive inside the Delete dialog.
- **Episodes picker fixes:** Removed the overlaid triangle play icon from episode thumbnails and added inner padding + zero-overflow focus styling so focused borders, buttons, and rows never clip off the edges.

## v3.6 changes (episode labels, redesigned picker, hero cleanup)

- **No redundant episode titles:** Generic/placeholder TMDB episode names (like `"Episode 4"`, `"S02E04"`, `"TBA"`, or `"Untitled"`) are now filtered out so you never see `"Season 2, Episode 4 · Episode 4"` in the hero, Info modal, Episodes picker, or Delete dialog.
- **Redesigned Episodes picker:** Wider TV-grade overlay with the show backdrop, overlaid title/rating/season summary, optional season headers for multi-season shows, crisp 16:9 episode thumbnails (`S1 E1` badge + gold `▶` focus cue), episode synopsis, consistent `SUB` badges and `57m` runtime format, and clickable episode rows so there's no noisy wall of repeated `Play` buttons. Closing `Info` opened from `Episodes` returns you straight back to the picker.
- **Cleaner stacked TV show hero:** Hidden the misleading `Ends [time]` clock and ambiguous single-episode `SUB` badge on stacked multi-episode show hero cards (individual episodes show their own `SUB` badges and `Ends [time]` when opened directly).

## v3.5 changes (show stacking, always A–Z, last-played memory)
- **Always sorted A–Z:** Removed the Sort A–Z / Sort Recent toggle button from the top bar; movies and shows always sort alphabetically (ignoring leading "The / A / An", with episodes ordered Season → Episode).
- **Netflix-style TV show stacking:** When 2+ matched episodes share the same TMDB show ID, they collapse behind one layered poster with an episode count badge (`2 eps`, `3 eps`). Single episodes remain direct one-click cards and automatically unstack when deleting down to 1 episode.
- **Episodes picker & safe Delete:** Clicking a stacked show poster (or the Hero `Episodes` button, which replaces `Delete` for stacked shows) opens a scrollable episode picker ordered Season → Episode with per-episode **Play / Info / Delete** buttons.
- **Last-played memory:** Remembers the last played episode per TV show so Hero `▶ Play` queues it directly (`Last played · Season X, Episode Y · Title`), highlights it inside the Episodes picker, and returns focus cleanly after exiting the player.
- **Clearer card labels:** Stacked shows display `3 eps`, single TV episodes display `S1 E1`, and movies/local clips display runtime.

## v3.4.1 changes (build fix)
- Restored the missing `loadVideoThumbnail`, `setRetrieverSource`, and `detectSubtitles` helpers (with sidecar subtitle matching in the movie folder and `Subs/` / `Subtitles/` subfolders plus fallback to `hasEmbeddedSubtitles`) and added `import android.media.ThumbnailUtils`.

## v3.4 changes (consistency & UX polish)

- **3-state poster focus ring:** The active movie/episode poster now keeps a soft gold outline when focus moves up to `Play` / `Info` / `Delete` / `Sort` / `Refresh`, matching the Hero Stage at all times (with matching `10dp` corners and a crisp `2dp` gold ring on focus).
- **Unified permission & empty states:** Fixed the storage-permission prompt so it uses the same centered card as the empty-folder state instead of inserting a card inside the horizontal shelf.
- **Consistent labels & dialogs:** Both the Hero Stage and Info overlay use **`▶  Play`**, the TV Delete dialog reads cleanly as `Show Name — Season 1, Episode 1` with the episode title in gold underneath, and the interactive preview now enforces the exact same single-focus gold highlight rule as Android TV.

## v3.3 changes (build fix & polish)

- **Fixed GitHub Actions build blockers:** Replaced nonexistent `R.drawable.app_icon_art` with `R.mipmap.ic_launcher`, and passed the required neighbor `nextFocusPath` argument in the hero `Delete` button handler so focus glides to the next poster after deleting.
- **TV screen proportion polish:** Tuned top bar, hero stage, and bottom 2:3 portrait poster shelf (`120×180dp` posters, `208×180dp` local clip cards) specifically for standard `960×540dp` TCL Android TV displays so 6+ posters fit cleanly across the shelf with generous focus-zoom headroom and space for 2-line titles, episode subtitles, and synopses.
- **Logic & state polish:** Added forced backdrop clearing when sorting/deleting moves focus to an unmatched clip, prevented dialog button focus from clearing the active movie's background artwork, kept `backfillPoster` from triggering unnecessary full re-searches when a title has no poster or hits a network blip, and cleaned up legacy `Show · S01E02` titles automatically even when cached posters already exist.

## v3.2 changes

- **Cinematic Hero + 2:3 Portrait Poster Shelf:** Reworked the main screen to match streaming TV apps — recognized movies and shows appear as crisp **2:3 portrait poster cards** (`w342`) along a horizontal bottom shelf floating over the focused title's **full-bleed 16:9 landscape backdrop** (`w1280`), with a slim floating top bar and left-aligned hero stage (`Title`, rating, `SUB`, `Ends at`, 2-line synopsis, and `Play` / `Info` / `Delete` actions).
- **Unmatched local clips stay clean:** Files without TMDB posters sit on the exact same bottom horizon with their 16:9 video frame (keeping the multi-frame hover slideshow alive) and title footer inside a matching dark card.
- **Human-friendly TV episode labels:** Replaced `Show Name · S01E02` with clean pure show titles (`Severance`) and warm readable episode lines (`Season 1, Episode 1 · Good News About Hell`) on the hero stage, Info overlay, and Delete confirmation dialog, with numeric season/episode sorting.
- **Dual artwork caching & auto-backfill:** Caches both `w342` portrait posters and `w1280` landscape backdrops separately, automatically fetches missing posters for existing v3.0/v3.1 entries, upgrades legacy `Show · S01E02` cache titles offline, and deletes both files once no remaining entry references them.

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
