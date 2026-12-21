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

## 3. Next

The library and words import: local audio import, pasted lyrics, and sharing a named playlist
with its audio so another WAGHA user can import it. Not started.

The fast merge stays exactly as published. If a video breaks again, what is wanted is the log and
the timestamp where the picture stops, not another change to the merge.
