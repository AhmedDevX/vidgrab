# The four download fixes (1.6.43, corrected in 1.6.44)

Answer to the 8:02 AM request: what the code says about each of the four asks, what shipped, and which
are quick fixes.

| # | Ask | State | Where |
|---|-----|-------|-------|
| 1 | Do not discard the player info between attempts | **In 1.6.43 the note claimed it, the code did not do it. Real in 1.6.44.** | `DownloadService.kt`, the `readGuilty` guard in the retry block |
| 2 | Hard time budget on the JS challenge | **Not built.** Clients that solve a challenge are tried last instead | `Engine.FALLBACK_CLIENTS` |
| 3 | An audio-only job must never fall back to a video format | Shipped in 1.6.43 | `Quality.kt`, `DownloadService.kt` selector list |
| 4 | DNS failure forces IPv4 immediately | Shipped in 1.6.43, one limit named below | `Engine.needsIpv4` / `rememberNeedsIpv4`, `DownloadService.kt` |

## 1. Keeping the read

What was wrong: the retry block dropped the saved read (`infoFile = null; InfoCache.drop(...)`) on
**every** failure, before the client ladder ran. Every ladder attempt then paid for a fresh extraction.
His 1.6.43 log is 192 s and zero bytes, and most of that is re-reading the link.

1.6.44: the drop is guarded. `readGuilty` is true when the failure names the read: 403, 410, expired,
unavailable, requested format, format not available, signature, nsig, no video formats. In that case the
read is dropped exactly as before. When the failure says nothing about the read (a timeout, a dropped
connection, 429) the job retries **once on the same read**; only a second failure of that kind hands over
to the client ladder. `readRetried` bounds it, so a kept read can never loop through the whole ladder
doing the same thing.

Note on why the two cannot simply both happen: with `--load-info-json` set, yt-dlp does not extract at
all, so a different `player_client` has no effect. Keeping the read and walking the client ladder at the
same time would be nine identical attempts.

## 2. The JS challenge budget

Not built, and not quick. The challenge is solved inside yt-dlp's extraction, in the bundled Python
runtime, with no interrupt hook. The only way to bound it is to kill the extractor process, which also
throws away the partial work and needs a clean way to tell "killed by the budget" from "failed".

What 1.6.43 does instead: `FALLBACK_CLIENTS = listOf("ios", "web", "tv", "mweb")`. In his log `tv` spent
55 s and `mweb` 78 s inside quickjs before being abandoned; they now run last. Order only, because which
client works still changes with YouTube.

## 3. Audio never becomes video

The audio selectors ended in `/b`, the best **combined** stream, so a selector that found no audio-only
stream quietly fetched format 18 (360p video) and extracted its sound. They now end at `ba`, and an
audio-only job gets `selectors = listOf(format)` with no `null` and no `best*` fallback. If no audio-only
stream exists the job fails and says so. `AudioSelectorTest` asserts every audio selector ends on an
audio-only format.

## 4. IPv4 from the first attempt

`Engine.rememberNeedsIpv4` stores the host that needed the IPv4-only lookup (per host, bounded to 20, in
`vidgrab_settings`), and `DownloadService` passes `--force-ipv4` from the first attempt for a remembered
host. Limit, stated plainly: the **first** failure on a new host still costs one failed lookup, because
nothing knows the resolver will fail until it does.

## Release records

- 1.6.43, `dcf31d8`, release 490781190, pre-release: 64-bit 77,356,748 B sha256 `64a83c12…3b067`,
  32-bit 69,919,412 B sha256 `4e5dcd98…4aa0a1`, versionName 1.6.43-test, versionCode 10643, cert
  `fe09aadf…f37888`, CI green including the emulator cold launch (1,394 ms). Tag run cancelled,
  `releases/latest` still v1.6.13.
- 1.6.44, `b22b4c0`, release 490791565, pre-release: fixes item 1 and corrects the 1.6.43 note in both
  languages. 64-bit 77,358,175 B sha256 `dd36206e…33bf8`; 32-bit 69,920,843 B sha256
  `3aee4968…9f5d5`; versionName 1.6.44-test, versionCode 10644, cert `fe09aadf…f37888`. CI green
  including the emulator cold launch (2s181ms, alive 25 s after launch). Tag run 50743182770 cancelled,
  `releases/latest` still v1.6.13.
- The first 1.6.44 build (`68760ae`, run 50741706031) failed in the unit-test step on my own missing comma
  in `WhatsNew.kt`; the APKs come from `b22b4c0`, which is the same code plus that comma and this doc.
