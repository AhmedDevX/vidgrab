# Sharing between two phones over the internet

Ahmed's requirement: send a file from one phone to another wherever they are, "like WhatsApp",
not only when both are on the same Wi-Fi. No size cap, encrypted, nothing stored on a server.

## What exists today

- Nearby Connections (Bluetooth + Wi-Fi Direct, fully offline) - `NearbyLink`, `NearbySender`,
  `NearbyReceiver`. Works when the phones are close and both have Google Play services.
- Same Wi-Fi HTTP transfer with TLS - `TransferServer`, `Nsd`, `ShareServer`, and the Windows
  client. Works on one network, no server, no cost.
- Nothing that crosses networks. A phone on mobile data cannot send to a phone on another network.

## What crossing networks actually requires

Two phones behind carrier NAT cannot address each other directly. Something has to introduce them,
and often something has to carry the bytes:

1. **Signalling** - a small service both phones can reach that passes session descriptions and
   network candidates between them, keyed by a short code. It never sees the file.
2. **STUN** - tells each phone what its public address looks like, so the two can try to connect
   directly.
3. **TURN relay** - when a direct connection is impossible, the bytes go through a relay. On
   Egyptian mobile networks this is the common case, not the exception: CGNAT plus blocked UDP
   means most transfers will relay. A design that treats the relay as optional is a design that
   fails for him on mobile data.
4. **WebRTC DataChannel** - the transport. DTLS-encrypted end to end, with TURN as its own
   fallback built in. This is what ToffeeShare uses, and it is the only route that is both
   encrypted end to end and works through the networks he is actually on.

## The approach

WebRTC DataChannel for the bytes; Firebase Realtime Database for signalling; Cloudflare TURN
(and its free STUN) for the relay. All three have a zero-cost tier at his scale.

- **Sender**: pick files, get a short code and a link. The app opens a DataChannel, offers the
  files, and streams them in chunks with a running progress and speed.
- **Receiver**: open the app with the code (or tap the link), accept, and the file lands in
  Download/WAGHA through the same save path downloads already use.
- **Signalling**: a room in Firebase RTDB named by the code, holding two session descriptions and
  the candidates. Rules allow only the two participants, the room expires on its own. The
  database never holds a file, only a few kilobytes of session text.
- **Relay credentials**: minted server-side with short lifetimes (Cloudflare's ICE server endpoint
  or Metered's API key). The API token stays in a Cloudflare Worker, never in the APK.
- **Direct first**: ICE tries host, then server-reflexive (STUN), then relay. When a direct path
  works the transfer is faster and costs nothing; when it does not, TURN carries it.

## What it needs

- `io.github.webrtc-sdk:android` (Apache-2.0). Adds roughly 10-15 MB per ABI to the APK, so the
  phone APKs go from about 77 MB to about 90 MB.
- A Firebase project with RTDB (free Spark plan, no payment method) for signalling.
- A Cloudflare account with Realtime TURN enabled for the relay, or Metered Open Relay while
  testing. Both need an API token that must live in a Worker, not in the app.
- A foreground service on the sending phone: Android will kill a transfer in the background, and
  the app already has the service machinery from downloads.
- Chunking with resume, cancel, and an expiry on the code (10 minutes unused, 24 hours maximum).
- A receiver-side save path: the existing MediaStore/Downloads writer already does this.

## What it costs to run

| Item | Free allowance | After that |
| --- | --- | --- |
| Signalling (Firebase RTDB, Spark) | 100 simultaneous connections, 1 GB stored, 10 GB/month downloaded | Blaze plan, pay as you go |
| STUN (Cloudflare) | unlimited | - |
| TURN relay (Cloudflare Realtime) | first 1,000 GB per month | 0.05 per GB |
| TURN relay (Metered Open Relay) | 20 GB per month | paid plans |
| Web receiver page (Cloudflare Pages), optional | free static hosting | - |
| Self-hosted relay (coturn on a VPS) | none | about 5-6 EUR per month plus traffic |

At his scale the bill is zero: 1,000 GB of relayed bytes is about 2,000 transfers of 500 MB, or
5,000 of 200 MB. Metered's 20 GB is about 40 transfers of 500 MB, which is why it is a testing
relay and not the production one.

The one thing that needs a decision before anything is switched on: Cloudflare Realtime TURN most
likely wants a payment method on the account even while usage stays inside the free allowance.
Nothing is charged under 1,000 GB, but the card is on file. If that is not acceptable, the
alternatives are Metered's 20 GB free (fine for testing, small for real use) or a coturn VPS at
5-6 EUR a month, which is the only option that costs money from the first byte.

## Honest limits

- Through a relay the speed is the slower of his mobile uplink and the relay's link. A 500 MB file
  at 4 MB/s is about two minutes; on a congested mobile network it is longer.
- Both phones must have the app open with a notification showing the transfer. Android does not
  allow otherwise, and WhatsApp has the same constraint.
- The relay sees that a transfer happened and how many bytes, not the contents.
- If the code leaks, someone else could join the room before the receiver does; the code is
  single-use and expires, and the sender sees who joined before sending anything.
