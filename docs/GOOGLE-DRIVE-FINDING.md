# Google Drive links: what the shipped engine actually does

Ahmed reports a Drive video link not downloading, from the in-app browser and from the link field.
Tested against the engine that ships in the app, not against a generic yt-dlp.

## The engine in the app

`io.github.junkfood02.youtubedl-android:library:0.18.1` carries yt-dlp **2025.11.12** (read from
`yt_dlp/version.py` inside the AAR's `res/raw/ytdlp`), and the app can also fetch a nightly build
(`Engine.mayTryNightly`).

## What it returns for a public Drive file

Against the public test file yt-dlp itself uses (`0ByeS4oOUV-49Zzh4R1J6R09zazQ`, Big Buck Bunny),
with yt-dlp 2025.11.12:

- `https://drive.google.com/file/d/<id>/view` and `https://drive.google.com/uc?export=download&id=<id>`
  both resolve: extractor `GoogleDrive`, title `Big Buck Bunny.mp4`, duration 45 s, eleven formats.
- The app's own three selectors resolve against it:
  - `bv*+ba[format_note*=original]/bv*+ba/b` (Best quality) -> format `source`, mp4
  - `bv*[height<=720]+ba[...]/b[height<=720]` (720p) -> format `22`, 1280x718
  - `ba[format_note*=original]/ba/b` (audio) -> format `140`

So **Google Drive support is present and works**. The extractor set is not the problem.

## The confirm token, measured

- `https://drive.google.com/uc?export=download&id=<id>` -> 303 -> `drive.usercontent.google.com/
  download?id=...&export=download` -> **200 text/html**: the "cannot scan for viruses" page.
- `https://drive.usercontent.google.com/download?id=<id>&export=download&confirm=t` -> **200
  video/mp4, content-length 185,972,864** (a 177 MB file, well past the size where Google shows the
  scan page).

yt-dlp builds the confirm link itself (its `source` format is exactly that URL), so the token is not
a blocker for the extractor path. It *is* a blocker for anything that fetches the `uc` link
directly: that returns an HTML page, which saves as a file and looks like "it did not download".

## Therefore

The failure is in WAGHA's own path, not in the extractor. The candidate that fits both symptoms
(browser and link field): the link is being handled as a page/direct fetch instead of going through
yt-dlp, and the direct fetch of a Drive link returns the HTML page. The app's own record for that
attempt (the timing file and the crash log write the path taken and any yt-dlp error verbatim) would
name it in one line; that log is the next thing to ask for.

## What the fix would be, and how big

1. **Small, self-contained (preferred):** a Drive normaliser, `drive.google.com/file/d/<id>/view`,
   `/open?id=`, `uc?id=`, `docs.google.com/...` -> `https://drive.usercontent.google.com/download?id=
   <id>&export=download&confirm=t`, handed to the existing direct-save path when the read comes back
   with a single file format. Skips the quality sheet, which a Drive file has nothing to choose from.
   One new helper plus a branch where a link is classified, and unit tests for the ID extraction and
   the URL it builds.
2. **Even smaller:** if the read is failing rather than being bypassed, tolerate an info dict whose
   only usable format is `source` (no height, no filesize) instead of treating it as unreadable. A
   few lines in the quality/size step.
3. Not needed: teaching yt-dlp about Drive, or handling the scan token by hand. Both already work.

Nothing here has been built. The order depends on which of (1) or (2) the log shows, and the fix
stays separate from the security pass and the share work.
