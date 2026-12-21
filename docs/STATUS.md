# Status, 21 December 2026, 02:15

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

## 4. Next

- Lyrics and covers in the backup, so a reinstall keeps the words too.
- Then the share-over-internet work, once the card-on-file decision comes back.

The fast merge stays exactly as published. If a video breaks again, what is wanted is the log and
the timestamp where the picture stops, not another change to the merge.
