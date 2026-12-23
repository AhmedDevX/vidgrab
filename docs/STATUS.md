# Status, 23 December 2026, 08:30

**v1.6.51-test is published** (release 494092788, commit 382a28e): the share-over-internet transfer is proved end to end
against a real peer through coturn, the release build no longer aborts on Send, and the relay has its own row in Settings.
64-bit 97,817,819 bytes sha256 `89ca88267aba2e683792ac85fe7209686aac263c439b4413ca405f31b0f6c58f`; 32-bit 88,631,816 bytes
sha256 `fe88594ba568d6f6df500312220d726da2e46f4ee7b461a886d5c7bb943ee8b4`. The cost of the fix is that the shrinker is
off, about 14.5 MB per APK; narrowing that is the open work. `docs/SHARE-OVER-INTERNET.md` carries the proof and both causes.

# Status, 22 December 2026, 15:25

Reports to main have been failing on the outbound side since 07:05 on 20 December ("recipient
agent could not be loaded"). Main reads this record directly, so the state is written here.

## 1. Share between phones over the internet

Decided; the design is in `docs/SHARE-OVER-INTERNET.md`. WebRTC DataChannel for the bytes,
Firebase Realtime Database for signalling, Cloudflare TURN plus its free STUN for the relay,
behind a short code and a link. The relay is part of the design, not an option: on Egyptian
mobile networks a direct path usually fails.

Needs: WebRTC Android SDK (+10-15 MB per ABI), a Firebase project (free Spark, no card), a TURN
credential minter so the API token never ships in the APK, a foreground service on the sending
phone, chunked resumable transfer, code expiry, cancel.

Cost at his scale: zero. Firebase Spark: 100 simultaneous connections. STUN: free. Cloudflare
TURN: first 1,000 GB/month free (about 2,000 transfers of 500 MB), then 0.05/GB. Metered Open
Relay: 20 GB/month free, enough to test with no card.

The one decision that costs something: Cloudflare most likely wants a payment method on the
account even while usage stays inside the free allowance. Alternatives: Metered's 20 GB (testing
only), or a self-hosted coturn VPS at about 5-6 EUR/month. Nothing has been spent or switched on.

## 2. Published

- 1.6.49-test (219e211, release 492848735): the button label is measured against the button instead of chosen by a
  fixed rule. Found by the palette check, not by eye: a custom theme's label was white on #6A97EB, 2.90:1.
- 1.6.48-test (e82b673, release 492784938): the same fault in the sky theme at 2.23:1.
- 1.6.47-test (0d5de4d): the selection panel, two actions per line, header names the selected item.
- 1.6.46-test (668fbc0): the Drive link normaliser and DriveTest, panel colours taken from the theme.
- 1.6.45-test (1e01092): no client twice, the 45 s silence watchdog, 8 connections, audio waits for video.

- 1.6.39-test (4b3f18a, release 490533941): his data saves itself. A copy goes into
  Download/VidGrab/wagha-backup.json once a day, where an uninstall cannot reach it, and a fresh
  install offers it before anything is written over it. allowBackup stays false on purpose (the
  device identity key and the pairing pins).
- 1.6.38-test (b14e040, release 489978222): fast merge on, with the ctts fix.
- 1.6.37-test (9d36d73, release 489732125): slow platform merge, the fallback if a video breaks.
- releases/latest remains v1.6.13; every build above is a pre-release.

## 3. The library and words import: all three already exist

Checked in the tree rather than assumed, because the todo described them as unbuilt:

- **Local audio import**: `MainActivity:1102` opens an `audio/*` picker (`OpenMultipleDocuments`),
  copies what is picked into the app's folder, and reports "N files and M playlists imported"
  with a separate count for files that could not be read (`import_result`, `import_failed`). The
  library offers the row at `LibraryPage:1192` ("import songs" / "import videos").
- **Pasted lyrics**: `Covers.lyricsFile` keeps a `.txt` per song next to its cover; the edit
  dialog takes pasted text and accepts `[1:23]` timestamps for synced lines
  (`lyrics_edit`, `lyrics_hint`), and the player scrolls them while the song plays.
- **Sharing a named playlist with its audio**: `LibraryPage:2410` writes a `.vgpl` zip holding the
  audio plus a `playlist.json` manifest and opens the share sheet; `MainActivity:3509` imports one
  back: it reads the manifest, enforces file-count and size caps before writing a byte, streams
  each song to disk, rolls back every file if anything fails, and recreates the playlist under the
  original name (adding " (2)" if that name is taken).

So the answer on that item is that it shipped, in 1.5.7 and around it, and the todo entry is stale.

Two questions in that todo still deserve answers:

- **Migrating from another player**: only what that player exports is readable. Its own library
  database is private to it, so WAGHA cannot read another app's playlists directly. Files in shared
  storage can be imported, and a `.vgpl` from WAGHA moves a whole playlist. He already said manual
  recreation is acceptable, and that is the honest route.
- **Names**: nothing is renamed. If he wants distinctive names for the three features (import,
  lyrics, playlist bundle), suggest them and wait for his pick, as he asked.

### A real gap found while checking

Saved lyrics and covers live in the app's private files, keyed by a hash of the song name
(`Covers.lyricsFile`), with no index from name to hash. They are therefore not in the backup and do
not survive a reinstall, while everything else now does. The fix is small and is the next thing to
do here: write the name into the sidecar (or keep a name-to-hash index), then include the lyrics in
the backup file the same way the preference stores are.

## 4. His 6:37 log, item by item

Each of these is in the published tree; where it is checked by a test, the test is named. What is not claimed is a
device screenshot: these are read in code and in the gate, not seen on his phone.

- **Ladder time**: every step is timed by `DlTiming.mark` (the quickjs read, the client walk, the fast path, the
  extractor fallback), so the next log says where the seconds went instead of only how many.
- **Dead connections**: 1.6.45. A 45 s silence watchdog drops a connection that has stopped producing, 8 connections
  instead of 4, and the audio pool waits for video instead of racing it. No test; it is a runtime behaviour.
- **Silent 360p downgrade**: `DownloadService.qualityNoteFor` measures the height of the file that was actually saved
  and, when it is below the height that was picked, appends `dl_lower_quality` ("saved at 360P instead of 720P") to
  the finished-download summary and to the notification (`DownloadService:555-565, 1186, 1945-1951`). No test asserts
  it, and it has not been seen on a device.
- **Selection panel clipping**: 1.6.47, two actions per line. `PageBuildTest.selectionPanelFitsAndReadsInEveryTheme`
  checks in the gate that no visible button label is wider than its button, in all six themes.
- **No visible Cancel**: the panel's header row carries a Cancel at the right, outlined in the theme colour with
  `strongText` on it (`LibraryPage:951-965`), so it is not a label on a surface of the same colour. The fit check
  covers it; no check asserts its colour against the panel.
- **White on white**: the panel became a surface (`Ui.deepBg`) with a theme stroke instead of an accent fill (1.6.46),
  and the header's contrast against that surface is asserted at 3:1 or better in every theme.
- **Legible on every theme**: `ThemeContrastTest` measures the palette itself, every theme, in the gate. It found two
  real defects, both fixed: the sky theme's button label at 2.23:1 (1.6.48) and a custom theme's at 2.90:1 (1.6.49).

## 5. Next

- The share-over-internet work, once the TURN credential question comes back: where the secret lives, in the APK or in
  a free Worker that signs. Nothing signed up, nothing spent.
- Lyrics and covers in the backup: **done**, this section used to list it as next. `Covers.saveLyrics` now writes the
  song name beside the keyed file, `Covers.allLyrics` reads them back by name, and `Backup` carries them out and
  restores them (`Backup:130-197, 285, 334-335`). Covers are still not carried; only the words are.

The fast merge stays exactly as published. If a video breaks again, what is wanted is the log and the timestamp where
the picture stops, not another change to the merge.

## 6. Pictures of the panel, on a real emulator (22 December, 20:08)

Five screenshots of the selection panel now exist, one per theme, taken on the Android 11 emulator by
`tools/emulator-screens.sh`: dark, light, glass, sky blue and pure black. They are in the run's `emulator-screenshots`
artifact (run 51127376522, commit 36f0ffd) and were sent to main.

What they show, seen in the images rather than asserted: a dark card with the gold border, the header naming the item
("1 selected · wagha-dhikr.txt"), a visible outlined Cancel at the header's right, and the actions two to a line with
every label inside its own button. The sky-blue one shows the 1.6.48 fix as it looks: dark words on the light blue
button, not white.

How the driver got there, because it took nine attempts and each miss was a fact about the app:
- the runner has no ffmpeg, so the clip is recorded with `screenrecord` on the device;
- the app's list is a MediaStore query for Download/VidGrab, and on Android 11 it only sees rows it owns: the Downloads
  page listed `wagha-dhikr.txt`, a file the app wrote itself, and not the clip pushed onto the device. That is why the
  panel picture is taken on that row. The panel is the same widget whatever the row is;
- the theme lives in Settings > Look and language > Theme, not directly in Settings, and Back from Settings lands on the
  launcher;
- a dialog ("Offline translation") is up at launch and after some taps, and it swallows every lookup under it.

Not covered by a picture: the custom theme (an accent colour with its own picker, so no fixed label to tap) and Arabic.
