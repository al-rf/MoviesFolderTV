# Movies Folder TV

A simple Android TV app that lists videos in the device's `Movies/` folder and opens the selected file in the installed video player.

## Build the APK in GitHub (no Android Studio or local SDK required)

1. Create/sign in to a GitHub account.
2. Create a new repository, e.g. `MoviesFolderTV`.
3. Upload all contents of this folder to the repository's `main` branch. Include the hidden `.github` folder.
4. Open the repository's **Actions** tab.
5. Choose **Build Movies APK** and click **Run workflow**. (The first push to `main` also starts a build.)
6. When the run completes, open it and download the **Movies-TV-debug-apk** artifact.
7. Extract the downloaded ZIP; it contains `app-debug.apk`.

## Install on the TV

With ADB connected to the TV, run:

```bash
adb install -r app-debug.apk
```

Open **Movies** from the TV's app list.

## Notes

The app queries Android MediaStore for video files with relative path `Movies/`. The selected video is handed to the TV's existing player; the app does not include a separate decoder. Files copied by ADB may take a short time to appear in the media index.
