# Releasing

VidGrab ships from this repo. The release is built by the workflow on a version tag, and the app's
in-app updater reads this repo's latest release, so releases stay here (do not move them to another repo).

- Tag and release name: `v<version>` / `VidGrab v<version>`.
- The app's display name is WAGHA (واجهة). The repo keeps the name VidGrab.
- The Android assets are `VidGrab-<tag>-phone-64bit.apk` and `VidGrab-<tag>-phone-32bit.apk`, each with a
  `<name>.sha256` beside it. **Those two endings are load-bearing**: the in-app updater finds its download by
  the suffix (`Updater.apkSuffix`: `phone-64bit.apk` / `phone-32bit.apk`). Changing the front of the name is
  safe; changing the ending makes the app stop seeing updates.
- Check the asset downloads from its public URL before linking to it, and confirm the versionName
  inside the APK matches the release.

## The player-shapes work (`feature/player-shapes`)

The shapes are on `feature/player-shapes`. It is based on the newest shipped code — `wajha-merge-platform`,
the commit tagged `v1.6.57-test` — and **not** on `main`, which is two weeks older; a build from `main`
would take the Quran wirds, the m4a merge fixes and the cover-art fixes back off the phone.

### Version: the next tag must be `v1.6.58` or higher

The workflow turns a dotted tag into a versionCode as `major*10000 + minor*100 + patch`, so
`v1.6.57-test` is 10657. A tag at or below that installs as a downgrade, and Android refuses to put it
over the app already on the phone. `v1.6.58` is 10658 and installs over every earlier build, keeping the
user's data.

### The whole release, in order

Needs a credential for the repo: a token with `repo` scope in the vault, or the user signed in to
github.com himself.

```bash
cd <repo>
git checkout feature/player-shapes
git push -u origin feature/player-shapes

git tag v1.6.58
git push origin v1.6.58
```

That is the release. The `v*` tag runs `.github/workflows/build.yml`, which:

1. builds `arm64-v8a` and `armeabi-v7a` with `-PvidgrabVersionName=v1.6.58 -PvidgrabVersionCode=10658`;
2. names the APKs `VidGrab-v1.6.58-phone-64bit.apk` / `-phone-32bit.apk` and stores them as workflow artifacts;
3. creates the GitHub Release `VidGrab v1.6.58` with the APKs, the notices bundles and the ffmpeg source;
4. writes a `.sha256` next to every APK;
5. makes `delta-from-<older>-phone-64bit.vgd` patches from the last 12 releases.

### Build only, no release

Actions → "Build binaries" → Run workflow. It builds the APKs as artifacts and publishes nothing. Without
a tag the versionName falls back to `0.1.0`, so use it only to prove the tree compiles, never as the
build to hand over.

### Before linking the release to him

Install the 64-bit APK over the previous version on a phone that already has it (never uninstall: the
vault's files are the only copy), open a song, then Settings → theme choices → pick each shape and reopen
the player. Every shape must show the cover, the song's colours, a working seek, the lyrics, the speed and
the queue; shape "الأصلي" must give back the player the app had before.
