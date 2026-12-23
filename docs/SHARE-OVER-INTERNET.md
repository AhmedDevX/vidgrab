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

## Relay options, verified from the providers on 22 Dec 2026

Every figure below was read from the provider's own page today. Nothing has been signed up for or paid.

| Option | Free allowance | Card needed | What happens at the limit | Source |
|---|---|---|---|---|
| Baton | **100 GB a month, 20 concurrent relayed sessions** | **No** | the relay pauses until the 1st of the next month (UTC); nothing is deleted, and picking a paid plan restores it at once | https://www.getbaton.io/docs/limits |
| Cloudflare Realtime TURN | 1,000 GB a month (shared with SFU) | Yes, self-serve needs a card | charges $0.05/GB of egress after the allowance | https://developers.cloudflare.com/realtime/sfu/platform/pricing/ and https://developers.cloudflare.com/realtime/turn/faq/ |
| Metered TURN | **500 MB trial** on the TURN plan | No | next plan is $99/mo for 150 GB, overage $0.40/GB | https://www.metered.ca/pricing |
| Own coturn VPS | none | Yes (hosting) | from EUR 5.49-5.99 a month excl. VAT at Hetzner, plus VAT | https://www.hetzner.com/cloud/ |

Correction to what this document said before: it listed Metered's free tier as 20 GB. Metered's own Open Relay page still advertises
"20 GB of free TURN Usage every month" (https://www.metered.ca/tools/openrelay/), while its TURN pricing page sells a 500 MB
trial. Two pages of the same company disagree, so the 20 GB cannot be planned on; the pricing page is the one that governs
an account.

Baton's free plan covers this use: a relayed 135 MB file is 0.135 GB of relayed data, so 100 GB carries roughly 740 such
files a month, and 20 sessions at once is more than two phones need. Its quickstart lists TURN over TLS on 443
(`turns:...:443?transport=tcp`) as one of the four URLs every region serves, which is the one that survives a
deny-all firewall, and the relay's own code is open source (github.com/batonlabs/turn).

Recommendation: start on Baton's free plan. It is the only one of the four that is free, needs no card, and has an
allowance that a file share cannot exhaust in a month. Cloudflare stays the fallback if Baton's free plan is ever
withdrawn or the relay quality disappoints, at $0.05/GB with a 1 TB monthly allowance.

## Built so far (22 December, evening)

The relay is configuration, not code. `Relay.kt` reads the TURN address, username and credential from the app's settings at
runtime, so one APK works against a coturn on a home network, Baton, Cloudflare or anything else, and switching is a
settings change. The rules it enforces, and that `RelayTest` checks in the gate:

- STUN first, relay second, so a direct path is tried before a relay carries anything.
- A relay with an address but no credential is refused at the settings screen. That is the mistake that otherwise looks
  fine and fails at the moment a file is picked.
- The credential never appears in a description or a log; the address and the username do.
- No TURN settings at all means direct connections only, which is honest: it works on one network and fails behind
  carrier NAT.

The server side is proven as far as the credential handshake. coturn 4.6.2 is built from source in the task container
(libevent and OpenSSL 3.0.13 built first, because coturn's configure requires libevent_openssl and there is no root for
packages). It runs on 3478 with a user and realm, and a real TURN client reached it and got past Allocate to ChannelBind,
which coturn refused with 403 Forbidden IP under its loopback peer policy. A wrong credential fails at Allocate with 401,
so the handshake is what worked and the peer policy is what blocked the datagram.

Still to do: a completed relayed datagram through coturn (a coturn configuration detail, not an app bug), then the
transport itself - the WebRTC library, the DataChannel, chunked send with resume and cancel, the foreground service, and
the offer/answer exchange. With no signalling account, the offer and answer have to be moved by hand (text or QR); that is
the only account-free route, and it needs a decision before the UI is built.

## Where it stands (22 December, late evening)

In the tree and green on the gate, on the emulator launch, and in two purpose-built CI jobs:

- `Relay.kt`: the TURN address, username and credential are settings read at runtime, STUN before relay, a half-configured
  relay refused, the credential never logged. `RelayTest` is in the gate. A Settings card (commit ba790c3) lets a person
  enter the three values on the phone; configuration nobody can enter is a constant with extra steps.
- `Signal.kt`: the pairing string. One line, versioned, compressed, and it refuses a damaged code or one from a newer app
  with a sentence instead of failing inside the connection setup. `SignalTest` is in the gate.
- `Rtc.kt`: the transport. A peer connection built from `Relay.servers()`, a data channel, a header with the name and size
  and then 16 KB chunks with backpressure and progress, and the receiver writes into whatever stream it is given. Pairing
  is non-trickle on purpose, so the whole session description with its addresses is the one string that travels.
- `NetShareUi.kt`: two roles on the Share page. Send shows a code and takes one back; receive takes a code, gives one back,
  and writes into Downloads/VidGrab through MediaStore so the file is indexed the moment it lands.
- `NetShareService.kt`: a foreground service during a transfer, so Android does not kill the app mid-file. The transfer
  itself still runs in the screen, so closing the screen ends it; moving it into the service is the next step.
- `tools/relay-test.sh` and the `relay` job: a real coturn on the runner, datagrams through it with the username and
  credential the app would read. Green: 6 sent, 6 received, none lost.
- `tools/net_peer.py` and the `net` job: two WebRTC peers exchanging a file through the app's own code format and chunking.
  Green: 307,200 bytes. This proves the contract the app has to keep; it does not prove the app's transport.

## Proved, 23 December (commit 382a28e, release v1.6.51-test)

The transfer between the app and a real peer on the runner, through a real coturn, now works and is checked by content, not
by size: the app sent a 100 KB file of random bytes from the release APK through the ordinary Share -> Send a file ->
picker route, the peer received nine messages (header, seven chunks, end marker), 102400 bytes, and both sides report
sha256 `0f77b5ebeb480a1078f3bd395b6fd9c4435d0f2565a07b95de3eb0ac206829e7`. Run 51257743576, `tools/net-transfer.sh`.

Two bugs sat between the code and that result, both invisible to a compile and to any unit test:

1. **The release build aborted the moment a transfer started.** `JNI DETECTED ERROR: java_class == null` from
   `JNI_OnLoad` in `libjingle_peerconnection_so.so`: the R8 shrinker removed what the native library looks up by name.
   `-keep class org.webrtc.** { *; }` did not save it, and neither did `-dontoptimize`. Minification and resource
   shrinking are off for now, which costs about 14.5 MB per APK (64-bit 83,336,880 -> 97,817,819 bytes). Narrowing what
   the shrinker removes is unfinished work, and worth about 14.5 MB when it is done.
2. **The file was sent as text.** `DataChannel.Buffer(piece, false)` marks the message as text, so the far end decoded the
   bytes as UTF-8 and every byte that is not valid UTF-8 arrived as U+FFFD: a 102400-byte file arrived as 185539 bytes
   with a different sha256. File chunks are binary now; the JSON header and the end marker stay text.

Still not proved: two real phones, and a phone on mobile data. The test is one emulator and one peer on the same runner.
The pairing question for main is still open: with no signalling account the exchange is by hand, and the screen currently
offers a text box and a copy button, not a QR code. The transfer also still runs inside the screen rather than the
foreground service, so closing the screen ends it.
