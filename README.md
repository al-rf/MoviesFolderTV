# Movies Folder TV v1.1

This version scans the TV's `Movies/` directory whenever the app opens or resumes, and includes a Refresh button. It asks Android's media scanner to index files before listing them from MediaStore.

## Update your existing GitHub repository

Extract this ZIP. Copy the contents into your existing `MoviesFolderTV` repository, replacing the old files. Preserve the `.github/workflows/build-apk.yml` file. Then from the repository folder run:

```bash
git add .
git commit -m "Add automatic scan and refresh button"
git push
```

GitHub Actions will automatically build the updated APK.

## Download and install

In the GitHub repository, open **Actions**, select the latest successful **Build Movies APK** run, and download the **Movies-TV-debug-apk** artifact. Extract it, then install:

```bash
adb install -r app-debug.apk
```

The app's version is now 1.1. It will replace version 1.0 while keeping the same package name.

## Notes

The app scans regular files in `/sdcard/Movies/` using Android's MediaScannerConnection, then queries MediaStore for video entries in `Movies/`. The selected video is handed to the TV's installed player.
