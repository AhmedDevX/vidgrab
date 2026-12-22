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

## Re-tested 21 Dec, 2:47 PM, with the app's exact flags

Same engine as the app (yt-dlp 2025.11.12), same options `MainActivity.fetchInfo` and
`DownloadService` pass: `--no-playlist --dump-json --socket-timeout 20 --retries 2
--extractor-retries 2 --extractor-args youtube:player_client=android_vr` for the read, then
`-f "bv*+ba[format_note*=original]/bv*+ba/b" -S proto,res --fragment-retries 3` for the download.

- Read, `/file/d/<id>/view?usp=sharing`: exit 0, `GoogleDrive`, `Big Buck Bunny.mp4`, 45.069 s,
  9 formats (`140,134,18,59,136,22,137,37,source`).
- Read, `uc?export=download&id=<id>`: identical.
- Download with the Best-quality selector: `[GoogleDrive] Requesting source file`, format `37`,
  **18,397,173 bytes on disk**. The bytes move.

So the extractor, the read and the download all work on the shipped engine. The failure is in WAGHA's
own path, and there are exactly two of them:

1. **The in-app browser.** Drive's page download button lands in `BrowserPage.setDownloadListener`,
   which calls `MainActivity.startFileDownload` with `EXTRA_DIRECT`: the app's own HTTP saver
   (`DirectFetch.openFollowing`), not yt-dlp. Measured today with the app's own user agent:
   `HEAD uc?export=download&id=<id>` -> 303 -> `drive.usercontent.google.com/download?...` -> 200
   `text/html`; `GET` of the same link -> **2,456 bytes of HTML**, the "Virus scan warning" page. That
   path therefore saves a web page or fails: "it did not download".
2. **The link field.** `MainActivity.fetchInfo` runs yt-dlp first and only falls back to
   `DirectFetch.probe` on an exception. yt-dlp succeeds for both forms, so this path should work; if it
   failed for him too, the app's own record names the branch in one line, and that line is still the
   one thing missing.

Also found while testing: the Drive title already carries the extension (`Big Buck Bunny.mp4`), so the
app's output template `%(title).120s.%(ext)s` writes `Big Buck Bunny.mp4.mp4`.

## Fix, and its size

A Drive normaliser: `drive.google.com/file/d/<id>/...`, `open?id=`, `uc?id=`, `docs.google.com/...` ->
`https://drive.usercontent.google.com/download?id=<id>&export=download&confirm=t`. Used in two places:
the browser's download listener (so the page's own download button works) and the link classifier (so a
Drive link goes straight to the engine, which already works). Plus the double-extension strip in the
output name. One new helper, two call sites, unit tests for the ID extraction and the URL it builds:
half a day, and nothing in it touches the security pass or the share work.

## One more engine combination checked (22 Dec, 2:31 AM)

The app does not only run the download from a fresh read: when `InfoCache` holds a read for the link, the job passes
`--load-info-json` instead. That path was tested too, on the Drive file: read saved (18,427 bytes of JSON), then
`--load-info-json <file> -f "bv*+ba[format_note*=original]/bv*+ba/b" -S proto,res` resolves format `37`, mp4, 1078.
So the saved-read path works for Drive as well, and every engine combination the app can produce for a Drive link
works. What is left is WAGHA's own plumbing.

## Third candidate for the link field (hypothesis, not proven)

His 1.6.43 log contains a name-resolution failure ("no address associated with hostname"), which is why 1.6.43 added
the per-host IPv4 memory. `MainActivity.fetchInfo` retries the read once with `--force-ipv4`, and if that also throws,
it falls back to `DirectFetch.probe`. For a Drive link that fallback cannot rescue anything: `probe` sees `text/html`
and returns null, so the screen shows "Could not read this link". That would make the link-field symptom a
name-resolution failure with a Drive-shaped face, not a Drive bug at all. It fits both reports, but it is a hypothesis
until the app's own line says so.
