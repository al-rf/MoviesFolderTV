# Movies for Android TV — v1.5

A simple personal movie library for the TCL Android TV. Videos are read from the TV's internal `/Movies` folder and playback is handed to the TCL stock media player.

## What's new in v1.5

- A redesigned, modern dark-blue library interface with large TV-friendly focus states.
- Movie cards with automatically identified titles, release years and poster artwork.
- A featured backdrop area that uses the first/recent movie's TMDB backdrop when available.
- TMDB metadata is cached on the TV per file, so movie identification does not need to be repeated on every launch.
- A TV storage summary showing the size of the Movies folder and available device storage, plus a usage bar.
- Prominent per-movie Play and Delete controls. Deleting a movie refreshes the library and storage figures.
- Retains the existing TCL native-player launch behavior and modern launcher icon.

## TMDB setup

Movie identification uses The Movie Database (TMDB) API. The app does not include an API key. Obtain your own API key from your TMDB account's developer/API settings, then open **TMDB setup** in the app on the TV and enter the key. It is stored locally in the app's preferences on that TV; no APK rebuild or GitHub secret is needed.

Without a key, the app still works as a basic movie browser and shows filenames, file sizes, playback and delete controls. Artwork and movie details appear once a valid key is saved and the library is refreshed.

Attribution: “This product uses the TMDB API but is not endorsed or certified by TMDB.” Movie data and artwork are provided by TMDB.

## Build with GitHub Actions

Extract the ZIP and copy the project contents over your existing `MoviesFolderTV-cloud-build` folder, including the hidden `.github` folder.

```bash
git add .
git commit -m "Add movie artwork and storage overview"
git push
```

In GitHub, open **Actions**, select the latest successful **Build Movies APK** run, and download `Movies-TV-debug-apk`. Extract `app-debug.apk`.

## Install on the TV

GitHub-hosted debug builds use a temporary signing key, so uninstall the previous version before installing this build:

```bash
adb uninstall com.example.moviesfoldertv
adb install app-debug.apk
```

Uninstalling the app does not delete videos in `/sdcard/Movies/`, but it does clear app preferences, including the TMDB key and cached metadata. Enter the key again after installing.

## Notes

- TMDB identification is based on the filename. Clean names such as `Charlotte's Web (2006).mkv` give the best results. Release years are used when detected.
- If a title is ambiguous or incorrectly matched, rename the file to include the correct title and year, then clear the app's metadata cache by reinstalling or use a future refresh/override feature.
- TV storage figures use Android's available/total shared-storage values; the Movies folder size is calculated from indexed video files.
