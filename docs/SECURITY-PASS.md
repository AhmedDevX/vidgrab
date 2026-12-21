# Security pass, 21 December 2026

Scope: the six areas main named, on WAGHA as it actually is (no accounts, no database, no payments).
What was found, what was fixed, and what was left alone with the reason.

## 1. Release signing

**Found.** The workflow fell back to the debug key when the keystore secrets were absent and then
published that APK; the gradle file did the same for any release build. The debug key is public, so
such an APK installs over the real app as an update for anyone holding it. The README advertised
the fallback as a feature.

**Fixed.** CI now stops with an error instead of building a debug-signed APK, and gradle throws
when a build is asked for a release-signed APK (`-PvidgrabRequireReleaseKey=true`, which CI passes)
and no keystore is present. A local build without the key still debug-signs, for testing. README
corrected.

**Are the current releases debug-signed? No.** Every CI log says "Release signing key found", and
the same certificate (`fe09aadf...f37888`) signed every build across different runners, which a
per-machine debug key could not do. So nothing changes for Ahmed: his updates keep installing over
the old version, and this build is signed with the same key as the one before it.

## 2. Secrets in the repository

Scanned all 193 commits: token shapes (GitHub, OpenAI, Google API keys, AWS, Slack), private key
blocks, keystore and p12 files, and config files that usually carry keys (`google-services.json`,
`.env`, `secrets.*`). **Nothing found**, so nothing to rotate. The GitHub token used to publish
builds lives in the vault, is written to a file only for the length of one push, and is deleted
after; it has never been in the tree.

## 3. Release build hygiene

Minification and resource shrinking are on for release, the release build is not debuggable, and
`allowBackup` is false on purpose (device identity key and pairing pins). The app makes **zero**
`android.util.Log` calls and has no `println` and no `BuildConfig.DEBUG` branches, so there is no
verbose logging to strip and no test flag to leave in. Nothing to fix.

## 4. Untrusted input

- **Remote titles used as file names**: separators, control characters and newlines are replaced,
  the name is capped at 120 *bytes* (so Arabic and emoji cannot push it past the filesystem limit),
  and the file is created through `FileNames.reserve`, which never builds a path from the title.
- **Playlist bundles (`.vgpl`)**: every entry is reduced to a basename (`entryBaseName`), trailing
  dots are trimmed, only entries with an audio/video extension are accepted, and the whole bundle is
  capped at 5,000 files and 8 GB *before* a byte is written, with a rollback of every saved file if
  anything fails.
- **Received files**: names are sanitised (path separators, control characters, Windows reserved
  names), and each upload is pinned to the exact byte size of the offer the user accepted.
- **URLs**: every entry point (paste, share intent, browser page, direct fetch) accepts only
  `http://` and `https://`.

Nothing to fix here; all of it was already in place and is now recorded.

## 5. The local HTTP servers

**Found.** Both the transfer receiver and the share server listen on every interface, and neither
checked who was asking. A phone on mobile data can be addressed from the internet, so the servers
were reachable from wherever the phone was reachable.

**Fixed.** `LanPeers` refuses any peer that is not loopback, link-local, 10/8, 172.16/12,
192.168/16, `fe80::/10` or `fc00::/7`. Carrier NAT (`100.64/10`) counts as the internet. Both
servers check it before any route runs, and the rule is tested from both sides.

**Already good, left alone:** the transfer token is random, one-time, scoped to one accepted offer
and expires with it after 60 seconds; the share server's token is random, appears in the path, and
the whole session expires when sharing stops; files are written through MediaStore into
Download/VidGrab, so there is no path built from a request; the receive side is TLS with a pinned
certificate and an explicit accept on the phone.

**Deliberately not done:** binding the socket to one interface. The LAN address changes with Wi-Fi,
hotspot and tethering, and a bind to a stale address would break sharing silently; the peer check is
the reliable control.

## 6. Dependencies

- `youtubedl-android` 0.18.1 (JunkFood02's maintained fork, used by Seal and YTDLnis): current.
- `nanohttpd` 2.3.1, from 2016: left in place. Its handlers here are closed (fixed routes, ids not
  paths), token-gated and now LAN-only; replacing it means rewriting both servers, which is a
  separate change with real regression risk and no gain for a phone on a home network.
- `media3` 1.3.1: behind the current release. Updating it touches playback, which is the part of the
  app that must not break; worth doing as its own change with the player tested, not inside a
  security pass.
- `mlkit:translate` 17.0.3, `play-services-nearby` 19.3.0, `biometric`, `material`, coroutines: all
  used, all current enough.

## Left alone on purpose, with reasons

- **Keystore rotation**: not needed. No leak, and rotating would break his ability to update.
- **`USE_EXACT_ALARM` and the Play policy note**: already documented in the manifest; it stays.
- **The app lock and device identity**: out of scope here, unchanged, and the identity key stays out
  of the backup on purpose.
