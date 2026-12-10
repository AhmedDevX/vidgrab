# Releasing

VidGrab ships from this repo. The release is built by the workflow on a version tag, and the app's
in-app updater reads this repo's latest release, so releases stay here (do not move them to another repo).

- Tag and release name: `v<version>` / `VidGrab v<version>`.
- The app's display name is WAGHA (واجهة). The repo keeps the name VidGrab.
- From the next release on, the Android APK asset is named `WAGHA-<version>.apk` instead of
  `VidGrab-<version>.apk`. Assets already published are not renamed.
- Check the asset downloads from its public URL before linking to it, and confirm the versionName
  inside the APK matches the release.
