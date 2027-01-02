# Changelog

## Unreleased

- A YouTube download that YouTube refuses now ends in about half a minute with a plain reason, instead of 199 seconds. Every player client is asked once, in an order taken from yt-dlp 2026.12.12's own client table, and the whole walk has a 45 second budget: past it the run stops and the message says YouTube refused the file on every client (error 403). The error of each attempt is written to wagha-timing.txt, which neither of his 1.6.64 logs contained.
- One attempt may print nothing for 15 seconds before it is killed, not 45. A working extraction prints every second or two; the JavaScript challenge that prints nothing for a minute is what spent his time.
- The clients that need neither a JavaScript challenge nor a GVS PO token go first (visionos, ios_producer). That table marks the HTTPS media links of ios, web, mweb and android_vr as requiring a PO token unless a player PO token is supplied, which is why every range request in his 1.6.64 log answered 403 while the reads themselves worked. mweb is out of the list: it needs both a token and the challenge, so it could only cost time.
- The app's own player read tries ios_producer as well, next to visionos, so a download can start from a link that needs no token. A client whose links were refused is not chosen again in that session: the read kept landing on android_vr because it answered, even though every one of its links was refused.
- The timing file now opens with the yt-dlp version, the client list and the silence budget, and closes with the yt-dlp version too.
- The settings header pill shows the same thing: `v1.6.66-test (10666)`, read from the package every time the app comes forward instead of once at startup, so it cannot show a build that is no longer installed.
- A video row with no picture now draws its frame from the file itself, three ways (the real path, then the uri through a plain file descriptor, then the plain call), and writes why each way failed into the app's log. The app's downloads are MediaStore "downloads" rows, which neither the thumbnailer nor setDataSource(Context, Uri) reliably accepts on Android 13 and newer, though the same bytes open fine through a descriptor.
- A log now names the build that wrote it, name and versionCode, and the time it was written: `written 2027-01-02 10:31:05 by WAGHA 1.6.66-test (10666)` as the first line and `app: 1.6.66-test (10666)` in the footer. The file is only rewritten when a download ends, so a log sent before that still belongs to the build that ran the previous download; with the date and the number on it, that is now visible instead of looking like the app reporting the wrong version.

## v1.6.61

- The offline translation screen no longer blocks the app. It has a Skip button, the language list scrolls inside the card so the buttons are always on screen, and the answer is recorded on every way out, so the screen comes up on the first launch only and not again after an update.
- Tapping a language starts its download at once: the row says it is downloading, then that the language is on the phone, or that it failed so it can be tried again. A pack that cannot be downloaded now always answers instead of leaving the row waiting.
- Nothing else changed: downloads, the player, the vault and the share screens are the 1.6.60 code.

## v1.6.60

- A TikTok link starts in about a second instead of nine. His 1.6.58 log had 8,835 ms between the run starting and yt-dlp printing "Downloading 1 format(s)", on a 980 KiB file that then took 9 ms. That run had `saved_info=true`, so it made no page request at all: the whole of it was the bundled Python starting up and importing yt-dlp (the same saved-info run costs 0.23 s on a desktop, and prints the same line). Nothing in yt-dlp's options can make its own start-up cheaper, so the app now reads the page itself: one request for the page, which returns every quality with its exact byte size, the title, the cover and the media addresses, then the media over the same range pool the video path uses. The read was checked against the video in that log (id 7724471117825510657): three qualities, the H.265 720p one 1,003,929 bytes, which is the byte count the log reports.
- The media host only serves a URL to the session that minted it, so the cookies the page sets travel with the read: without them the CDN answers 403, with them 206 to a byte range. The session is kept between runs, so a second download of the day does not pay for a second handshake.
- A TikTok download never goes through the extractor: it has no subtitle list to ask for, and the sheet's automatic subtitle choice would have put the whole engine back in front of it.
- The merge at the end of a download is about twenty times faster. The platform muxer costs 271 us per sample on his phone: his 1.6.58 log put 58,602 ms of a 135,548 ms download inside MediaMuxer for 240,811,828 bytes in, 43% of the whole job spent after the bytes were on disk. The two payloads are now copied into the output in the order a player reads them (runs of about a second, alternating tracks) and the sample tables are rewritten, which is two sequential reads and one sequential write. MediaMuxer is now the fallback, for a pair the bulk remux refuses.
- The two tracks are written in time order, not one after the other. That layout is what 1.6.55 shipped and it stuttered: every count was right and ffmpeg decoded the file cleanly, but a player following both tracks in time order jumped between the two halves of a 250 MB file for every sample. A test now measures the number of alternating runs in the merged output, so the layout cannot quietly go back to two halves.
- The sound starts with the picture. The audio pool used to wait for a completed 4 MB slice of the video, which at the 0.09 MB/s one connection got on his phone is forty seconds, so the wait always timed out and the audio started 5,069 ms in ("video_proved=false"). It now waits for the video's first byte, which arrives in a few hundred milliseconds.
- The timing file says which path ran: the TikTok read's own milliseconds, its streams and sizes, the range codes, and the merge's own milliseconds, so the next log answers "where did the time go" without a second guess.

## v1.6.58

- Seven shapes for the music player, picked in Settings next to the theme choices and kept until changed. Each one is a whole screen, not a skin over the old one: the cover, the title, the times, the seek, the transport and the words are laid out differently in each, and the colours come from the song's own cover. "الأصلي" is the player the app already had, and it is what a phone that never picked a shape keeps seeing.
- The bar above the tab bar follows the same choice, in seven shapes of its own: a flat strip, a glass pill, a two-row card, an artwork strip, a waveform bar, a small device and a bare line with the progress on the very top edge.
- Every shape carries the same controls as the built-in player: play and pause, previous and next, a seek line you can drag, shuffle, the five-way play mode, the words, the speed and the queue, plus the song menu behind the three dots. The queue shape lists what is coming next, not just what is playing, and tapping a row plays it.
- The player takes the song's colour: the cover is reduced to one colour (a 16x16 saturation-weighted average) and that colour becomes the background gradient, the accent on the buttons, the fill of the seek line and the rim of the dial, in both the dark and the light theme.
- The waveform shape draws the song's real envelope. The first time a song is opened the audio is decoded once, off the main thread, reduced to 48 RMS buckets normalised to the file's own peak and cached next to the app's data, so the second open is instant. Dragging the wave seeks; the played part is drawn in the accent.
- The minimal shape has the phone's own music volume as a line under the seek, so a quiet song can be raised without leaving the player.
- The player now blocks the pull-to-close gesture where it would fight the content: dragging inside the words or inside the next-up list scrolls them instead of throwing the screen away.
- Fix: the words were unreachable from any of the new shapes. Each shape now has its own lyrics screen, with the current line picked out and followed, and Back closes it instead of leaving the player.

Short summaries of each version, taken from the repository history. Versions between v1.0 and v1.4.5 were pushed as the commit titles below.

## v1.6.54

- The Quran keeps named wirds. A single remembered page was not what he asked for: the reader now holds a list he makes, each entry a name he typed and the page it stands on. حفظ الصفحة under the page saves the page he is on, أورادي (n) lists them, and tapping one opens its page. Every entry can be renamed and deleted from its own row. A name another wird already uses is refused, and saving a name he already has moves that wird instead of adding a second one. The reader still opens where he stopped reading when he picks no wird. The list is one preference value (JSON), so a name can hold any character, and a value that no longer parses reads as an empty list instead of breaking the screen.
- The in-app update finds the builds he actually installs. The updater asked `/releases/latest`, which skips prereleases, and every build he installs is a `-test` prerelease, so the sheet never appeared and the small patch that was already being published was never reached. A phone on a `-test` build now reads the release list and picks the newest by version number; a normal install still reads `/releases/latest`, so a test build is never offered to anyone else.
- A release is published only after its patch is attached. The release is created as a draft and a `publish` job takes it out of draft once the deltas job has run, so a phone never sees a release whose patch is not there yet. On v1.6.52-test the patch went up 25 minutes after the APK; the patch from the build before it is about 1 MB against a 97 MB APK.

## v1.6.18

- Remove from list is where it was looked for. It was only reachable by holding a file and using the selection bar; it is now in the file's own three-dot menu, next to Rename and Share. It removes the file from this list only, keyed on name and size, and the bar at the top of the list puts it back for a few seconds. The file itself is never touched.
- Clear the list actually clears the list. It used to clear the failed and cancelled rows and leave every finished file in place, so the list never emptied. It now clears the finished files from the list as well, with the same line saying the files stay on the phone, and the same undo bar.
- A waiting download shows its place in the queue, like "1 of 3", instead of only the word Queue. The position comes from the service's own pending queue, so it counts down as the ones ahead finish.
- The dhikr reminder can now be on time and say so. The exact-alarm permission was checked and never asked for, so on Android 12 and newer every reminder quietly fell back to an inexact alarm; the Reminders sheet now has an On-time reminders row that shows Allowed or Not allowed and opens the system screen to allow it. A backstop tick every 15 minutes shows a reminder the phone held back instead of losing it until the next alarm, and the reminder is re-armed on app start, on a phone restart, on a clock or time zone change and on every setting change. Each arm, each fire and each backstop tick writes a timestamped line to Download/VidGrab/wagha-dhikr.txt.
- Hidden files have a way back. Hiding was the only way to empty the list and the undo bar lasts six seconds, so a file hidden yesterday could never be found again. The filter sheet now lists the hidden files by name with their count, and one button brings them all back.
- The Downloads page is one list with no leftover pill row. The old Running/Completed pills were built and then hidden, which left their state in the page; they are not built at all now. Running downloads sit above the files in the same scroller.

## v1.6.13

- Downloads are fast on the line the user pays for. The multi-connection downloader was only reachable through the fast player read, so a link whose player read failed or topped out below the picked height moved every byte over one yt-dlp connection: measured on a 32 Mbps phone line that was 190 KB/s, and 19 minutes for a 131 MiB file. The extractor's own URLs, sizes and user agent now feed the range downloader, and known streams win over the fast-mode setting. Measured on the same phone: 50 MB in 26 seconds, about 4 MB/s aggregate, first byte at 306 ms, 10 video connections and 3 audio connections, no retries.
- The read is bounded and mostly skipped. The app's own player read is now the primary source of formats, so the extraction and its JavaScript challenge only run when it fails: the same phone went from 76.8 seconds to first byte, 47 of them inside quickjs solving YouTube's challenge, to 306 ms. YtFast's own note for a failed read is written to the timing file, and a run that has to fall back to yt-dlp's default selector now says so.
- The merge is a single interleaved pass. The old copy wrote all video then all audio, which made MediaMuxer sort across tracks: 13.5 seconds for a 50 MB file. Both tracks now arrive in timestamp order, and the buffer is 4 MB so a 1080p key frame always fits.
- The running row is named from the picker, and the read line counts seconds instead of freezing on "Reading the link...".
- A link already on the phone says which quality is there and offers open, download again, or cancel, for the same quality and for a different one.
- Downloads write a summary line to Download/VidGrab/wagha-timing.txt: which path ran, the connections that opened, each one's rate, and every 429 or 403 retry.

## v1.6.9

- A small floating card appears the moment a download is tapped, over whatever screen the user is on, and shows the percentage, the speed and the time left. It is built at the tap with "starting" in place of the numbers, so nothing about it waits for the network, the engine or the first progress tick. It leaves on its own when the download ends, and tapping it opens Downloads.
- Speed and time left are smoothed with an exponential moving average (weight 0.35, reset after a 4 second gap) instead of being the raw per-tick figure. Measured on a plain JVM with a real-shaped sample series, a raw figure that swung from 8.4 to 1.9 MB/s between two ticks now moves by at most 2.3 MB/s per tick and settles within 0.3 MB/s in about five ticks; a six second pause restarts the average instead of dragging it.
- Downloads start sooner: the embedded engine and yt-dlp are warmed once at app start (a bare yt-dlp start-up measured 0.92 s before any network request, which the first download used to pay), the quality sheet opens at the tap with the sizes filling in instead of after the read, and the parallel fragment count defaults to 8 instead of 4.
- Downloads run faster: yt-dlp gets a 1 MB read buffer instead of its 1 KB default, the multi-connection range downloader is on by default with 12 connections, the range chunk is 20 MB, and parallel ranges are used for any host that allows them, with an automatic retry without them when a site refuses ranges.
- The Running row's speed line now reads the smoothed figures from the service, so the number does not jump between ticks.

## v1.6.8

- A video that is playing keeps the display awake. The player and the watch page hold the screen on only while a video is actually playing, and let go the moment it pauses, ends or the screen closes, so the phone goes back to its own screen-off timing. Songs never hold it: an audio screen nobody is looking at still sleeps.
- A site name that cannot be looked up no longer ends a link read or a download on the first try. A yt-dlp run that fails with "No address associated with hostname" (or another name lookup error) is asked once more with the IPv4 lookup only, which is a different question to the same resolver. This covers the watch page read, the local save, search, playlist reading and the download itself.
- When the retry fails too, the download timeline and the app log record the answer the phone's own resolver gave for the same host, so a VPN or Private DNS problem (both fail) can be told apart from a problem inside the bundled engine (only that side fails). The log leaves the phone only when the user sends it.
- A name failure that survives the retry is shown as one plain sentence about the name lookup, with the VPN and Private DNS checks, instead of the Python error text.

## v1.6.7

- A link read on the paste screen is bounded: the yt-dlp read uses a 10 second socket wait with two retries instead of the extractor's own defaults, so a stalled connection costs seconds instead of the better part of a minute.
- The fast player read is no longer thrown away when it answers after five seconds: it keeps trying for up to fifteen, and its numbers are used whenever the yt-dlp read has not filled the rows yet.
- A second Fetch, or a shared link arriving while the same link is still being read, no longer starts a second extraction; the read in flight owns the screen.
- The fast player read has its own ten second deadline and a shorter wait for the visitor data, so an unresponsive network cannot keep it running after the screen has stopped waiting.

## v1.6.6

- The update sheet says which path the update took (patch or whole file) and warns when the download would run on mobile data.
- A patch that cannot be used falls back to the whole file with its own failure code instead of a silent retry.
- The fast YouTube read keeps its last good client for four seconds before falling back, so a slow answer no longer turns into a second full read.
- The release workflow fetches ffmpeg on the runner with Python, because the runner image no longer ships unzip.

## v1.6.5

- A downloaded video from a link that is not YouTube is named from the page title, with the site name, the site's word for the thing, hashtags, emojis and jammed separators dropped, and the original title kept in the file's metadata.
- A name that would collide is numbered on from the existing one (2), (3), (4), and the file keeps its extension.
- The five-minute voice reminder ships with its clip inside the app on its own notification channel.

## v1.6.4

- Queue: adding songs puts them next, right after the song playing now, instead of at the end of the queue. With the first song playing the new one is second; after two songs have played it is the fourth. Nothing playing still means the end, and the shuffle-off order keeps the same place.
- Playlists: a newly added song goes to the top of the stored order as well as of the list, so the playlist's cover and Manage songs agree with the date-added sort. The date-added stamps are unchanged, and a batch is stored newest-first.
- A playlist's cover is now the cover of the song added last, in the playlists list and in the playlist header, whatever the list is sorted by; the songs before it stand in only when that one has no picture.
- The home page's download mark and the logo beside it take the theme colour (sky blue, true black, the custom pick, a darker sand on the light theme) with a glyph chosen for contrast: white once it clears 4.5:1 on that fill, otherwise the dark ink. A black mark also gets a hairline light ring so the circle has an edge on a black screen.
- A downloaded video is named with two or three words: the site name, the site's word for the thing, hashtags, emojis, call-to-action text and jammed separators are dropped, and joining words are skipped. Songs are untouched, so "Artist - Title" still gives the artist. A name that would collide gets " (2)", and the site's own title is kept with the file in the metadata.
- A five-minute voice reminder: Deeny > Reminders > Content > Voice posts the notification on its own channel carrying the bundled clip, and sets the interval to five minutes. It uses the existing alarm and receiver, so it fires with the app closed. A channel's sound is fixed when the channel is created, so a new clip needs a new channel version.

## v1.6.0

- A fifth built-in theme, sky blue, next to light, dark, glass and black. It is picked from the same place as the other four, and every screen reads its colours from the theme: the twenty screens that held colours in code now ask the theme for them, and each of those colours is the exact one that screen used before for the other four themes, so nothing changed there.
- The azkar screen is now two sections, أذكار الصباح and أذكار المساء, built only from a verified source: the morning section holds 23 entries (the 22 dhikr said in the morning, then the untimed one) and the evening section holds 20 (the 19 said in the evening, then the untimed one), the six whose evening wording differs use the full evening text instead of the shortened one with dots, and the untimed dhikr is last in both. No text was added, removed or reworded. One count was wrong in the data: «حسبي الله لا إله إلا هو» was set to be read once, while its own text and the source say seven times, so it is seven now.
- Each dhikr sits in one fixed glass panel that no longer scrolls inside the page; the page scrolls instead, so a long dhikr and the counter both stay reachable. A tap anywhere on the page counts, and Back, Next and close keep their own clicks so they never add a count.
- Fix: files could be received from a phone the user never accepted. An incoming file is now only taken from the sender whose offer was accepted, and its size has to match the offer before it is written and after it is copied.
- Fix: a second incoming offer could take the answer meant for the first one. Each pending offer and pairing code now keeps its own answer.
- Fix: cancelling a download did not stop the extra run that fetches the sound, and a cancelled download could still end up in Downloads. The sound run has its own process now, and the cancel is checked before anything is copied out.
- Fix: two links could share one temporary folder, and a file left by an earlier failed attempt could be picked up as the new result. The folder is keyed by the link and the chosen format, and finished files from an earlier attempt are cleared before each attempt.
- Fix: a download whose PIN was set could be started, or a link read, while the app was locked, and dialogs could sit on top of the lock screen. Nothing is read behind the lock now and those dialogs wait for it.
- Fix: the PIN could be tried without limit, and the check ran on the main thread. Five tries, then a 30 second wait that survives closing the app.
- Fix: a renamed file lost its playlists and its saved topic, tags and source link. All of it follows the new name, and the playlist list is written once for a whole imported bundle instead of once per song.
- Fix: a .vgpl import that was stopped, or that ran past the size budget, left its songs and its playlist behind.
- Fix: the update downloader trusted the server's stated length, the patch decoder could wrap its length checks, and a failed decode left a partial APK. Each of them now fails cleanly and deletes what it wrote.
- The update deltas are now made by the workflow itself: a tag build makes a delta from the last five releases and attaches them, and every APK gets a `<apk>.sha256` file on the release for the app to check against. With v1.5.81 the delta was 885,542 bytes against a 76,715,682 byte APK for the 64-bit build, so this is the difference between a short download and the whole file. A failure in that step never blocks the release itself.
- The share notification is in Arabic now instead of hardcoded English.

## v1.5.81

- A shared or copied link now opens the quality choices by itself: the sheet appears as soon as the link is in the box, once per link, and a link you paste or type in the box yourself stays a plain paste. A playlist link still waits for a tap, and a link that points straight at a file goes to the direct save.
- Downloads take the plain route by default: one connection per stream, which is what stays fast on a normal network. The multi-connection download is unchanged and still in Settings > Speed, off unless it is turned on.
- Why: on a real video it was measured fast to about half the file and then crawling, at 120 KB/s and then 72 KB/s. More connections only moved the point where it slowed, from about 50% of the file to about 65%, and a bigger range made it slower from the start. One connection finished the same video fast end to end. The site limits each of several connections in parallel, so the multi-connection download is kept for a network that slows a single connection down, not as the default.
- The hint next to that switch now says what it does and when it helps, instead of promising that several connections avoid a slowdown.

## v1.5.80

- Fix: a video from a link that keeps its sound in a separate stream could be saved with no sound at all, and nothing said so. On such a link the downloader needs two streams and a merge; when the sound stream could not be fetched it fell back to a single video-only stream and the run still counted as a success. A Pinterest link did exactly that. WAGHA now checks the file it made: no audio track means the sound is fetched on its own and joined to the video, and if that fails too the finished download says it was saved without sound.
- Fix: that same file jumped back to 0:00 whenever the bar was moved. It is a fragmented MP4 with no index, so a player has nothing to seek with and every seek lands at the start. A produced file with no index is rebuilt as a plain MP4, the streams copied and not re-encoded, so seeking works.
- The download timeline written to Download/VidGrab/wagha-timing.txt now records the produced file's audio track count, whether it has an index, and its size.
- A file that already has sound and an index is left exactly as it was made.

## v1.5.79

- Fix: a download from a site that does not say how long it will take sat at 0.0% for the whole download while the file was arriving, and the size under it kept dropping back. A Pinterest link, and any other HLS download, was affected. The bundled downloader only reports a percentage on a line that also carries a time left, and an HLS line carries Unknown instead, so the app showed zero for the whole run. WAGHA reads the percentage from the download line itself now, and keeps the highest percentage of the file in hand, so the bar only moves forward.
- The size of an HLS download is shown with a tilde in front of it, because the site only estimates it, and the bar starts from zero again when the sound is fetched after the video.

## v1.5.78

- A video that has more than one audio track now downloads the video's own sound. YouTube gives a video several tracks: the original and automatic dubs of it, and every track of one video shares the same format id. The download used to take whichever track the downloader ranked first, so an Arabic video could be saved with its English automatic dub while the site played the Arabic. WAGHA now keeps each track's language, name and whether it is a dub from the player's own answer, and takes the original first, then the track in the phone's language, then the one the site marks default.
- Fix: on such a video the chosen quality was not always the one downloaded, because an audio track was named by a format id that all the tracks share. The track is named by its language now, so the video stream and the audio track asked for are the ones that get saved.

## v1.5.77

- Fix: a Pinterest link, and any other site whose video comes as HLS, failed every piece of the download with "Conflicting range" and ended with no file. The 10 MB range request is asked of YouTube links only now; a link from any other site is downloaded the normal way. The range flag also made yt-dlp read each piece of an HLS download in ranges, and a site that answers those inconsistently fails every piece.
- A download that ends with an empty file now says the file was not made, instead of a message that the app could not explain the failure.

## v1.5.76

- Settings > Speed has two rows for the fast download: how many range connections it opens (2, 4, 6, 8, 12 or 16; 8 by default) and the smallest range it will ask for (4M to 32M; 4M by default), so it can be tried on a real network without a new build. The file is divided evenly between the connections and a slice is never smaller than that range, so a large file is not cut into tiny requests.
- The speed shown during a fast download is measured once per 250 ms for all connections together. It was sampled by several threads at once, so two of them could read the same old value and measure the speed over a millisecond.
- wagha-timing.txt now records what the site answers for each range (206 honoured the range, 200 sent the whole file), how long the ranges took, the average speed, and how long the join took.
- A speed limit set in Settings now holds for the fast download too: one byte budget is shared by every connection of the job, video and audio together. The yt-dlp path keeps the same limit through --limit-rate.
- Fix: the fast path ran for an audio-only (MP3) download and saved an MP4, because the guard only checked subtitles and the switch. It now runs for video only.
- Fix: a link from a site other than YouTube could end in "the site refused the download (403 or 429)" with nothing saved. The fast download now runs on YouTube links only; a Pinterest, Instagram, X or Facebook link goes to yt-dlp from the first byte, which is what those sites need. Any failure of the fast way, including an unexpected exception, falls back to yt-dlp instead of failing the download.
- The fast download opens its connections one after another 300 ms apart instead of all at once, retries a 429 with a growing wait (1.5 s, 6 s, 10 s) instead of a fixed 400 ms, stops at once on a 403 so yt-dlp gets a fresh link, and pauses a few seconds after a refusal before the next attempt. wagha-timing.txt records those waits.
- The failure message no longer claims it is waiting when it is not: it says the site refused the download and nothing was saved.

## v1.5.74

- Downloads are no longer one connection per stream. The video and the audio are fetched at the same time, each over several HTTP range connections at once, then joined into one MP4 on the phone without re-encoding (FastDl). A single connection is easy to throttle, which is what made a download wait before the first byte and then crawl. It is on by default and can be switched off in Settings > Speed; when it cannot finish (an expired link, a stream the phone cannot join) the download continues with yt-dlp and the reason is written to wagha-timing.txt.
- The download screen says Downloading from the first byte, shows the total size of the video plus the audio, and the real speed, instead of sitting on "Preparing" with one finished stream's size and no speed.
- Subtitles are out of the normal download: a video is saved as video and sound only, and a song as sound only. Subtitles can be added later to any saved video from its file menu (Download subtitles) or from CC in the player, in Arabic or English when the site has them, without downloading the video again. Settings > Subtitles keeps the automatic choice off unless it is turned on.
- A playlist video opens straight in WAGHA's own YouTube tab and Back returns to the playlist page. The page's own player is stopped before the tab opens, so no sound is left playing behind it.

## v1.5.68

- The glass controls come back when they should: a tap on the picture brings them back after they fade out, and they return by themselves when the app's own player is used again after the embedded YouTube player took the box.

## v1.5.67

- Fix: videos play again from the playlist and watch pages. The glass controls added in 1.5.66 sat above the embedded YouTube player that takes over when a stream cannot be read, and its full-size tap catcher swallowed every touch meant for that player.
- Fix: the dhikr reminder shows again as a normal notification, which stays in the shade. The media card could play the channel sound without ever drawing on the phone, so it is now off by default and remains an option in Reminders > Look.

## v1.5.66

- The in-app video player has its own glass controls: a gold play button, glass circles for 10 seconds back and forward, and a glass bar with the times and the seek bar. They hide by themselves while the video plays, and a tap on the video brings them back.

## v1.5.65

- When a video cannot play in the player, a new button opens the same video in WAGHA's own YouTube tab, so it still plays inside the app. The "Open on YouTube" button stays as the last option.

## v1.5.64

- The dhikr reminder notification is richer: a drawn artwork tile, gold colour, WAGHA under the text, and an "another dhikr" action that shows the next one without opening the app.
- Widget style screen for the prayer widget: the preview is now the real widget layout (place, clock, next prayer with a live countdown, and today's five times), filled the same way the home-screen widget is, instead of a single sample line.
- New switch in Reminders: show the reminder in the media card (a MediaStyle notification with a short-lived MediaSession, which is the shape Honor's Magic Capsule picks up), or as a normal notification. The session requests no audio focus and is released after about 15 seconds, so playing music is not interrupted.

## v1.5.63

- Reminders in the Deeny tab: a dhikr or an ayah as a heads-up notification every N minutes (5 to 120), even with the app closed. It shows on top for about 10 seconds, then waits in the notification shade. Azkar, ayat or both, switchable, with a "show one now" button. Uses an alarm that survives a restart; Android and Honor battery settings can still delay it, and a Dynamic Island does not exist on Android.

## v1.5.62

- Widget style screen: a live preview of the widget at the top, which follows the background, text and accent colours, the opacity and the size as they are picked.

## v1.5.61

- Video playback: a player that stays buffering is now timed (about 12 seconds) and the same box switches to YouTube's own embedded player, with an Open on YouTube button on the video.
- Bottom bar: five places (Download, Downloads, Player, Deeny, More). More opens Educational, YouTube, Share and Settings in a glass sheet, so every label shows in full.

## v1.5.60

- New Learn tab (تعليمي) next to Deeny: languages (English, French, Spanish, German, Italian), programming (C, C++, C#, Python, HTML, CSS, JavaScript, SQL), tajweed, UCMAS for kids, plus Excel and chess. Each one opens a YouTube playlist, online or downloaded.
- Pictures in the Player tab: view every picture on the phone, set it as wallpaper (home, lock or both) and edit it (rotate, flip, crop, filters, brightness, contrast, colour), saving a copy in Pictures/VidGrab.
- Mushaf: the PDF can now be downloaded inside the app (640-page Madinah mushaf, about 143 MB) instead of only picked from the phone.
- Widgets: glass look by default (neutral translucent panel, white text, gold accent), with background, text and accent colours, opacity and size the user picks; the launcher resize works too and the text scales with it.
- Video playback: a stuck stream attempt is now time-bounded instead of spinning forever, and a video YouTube refuses falls back to YouTube's own embedded player inside the app, with an Open on YouTube button.
- Launcher shortcuts (long press the app icon): Paste a link, Player, Deeny, Learn.
- Sheikh Al-Shaarawy playlists now use a fixed playlist id instead of a text rewrite.
- Guide, What's new and strings updated in English and Arabic.

## v1.5.59

- Channel page tabs: each tab is now one line with its full measured width (full words in English and Arabic, never cut to "Ho / Vi / Sh"); the strip scrolls sideways when wider than the screen.

## v1.5.58

- Mushaf PDF mode now uses the 640-page King Fahd Complex Madinah PDF (Hafs): the 604 mushaf pages with the standard numbering, no cropping needed. All 114 surah start pages were checked against the page images. Replaces the 569-page edition support.

## v1.5.57

- Quran recitation plays through the shared player and its foreground service: it keeps going with the screen off or the app in the background, with notification controls.
- Prayer-times widget: "use my location" is the default (coarse location permission asked on adding the widget) and the place follows the phone; the 28-city list is the fallback.

## v1.5.56

(Includes v1.5.55 and everything before it.)

- Azkar as a tasbih: one azkar at a time, a ring under it fills one part per tap, and the next azkar opens when the ring is full.
- Quran as pages: 604 pages with the Madinah mushaf page breaks, swipe to turn the page (text laid out to fit the screen). Optional: use page images from the user's own mushaf PDF (rendered on the phone, nothing bundled).
- Sheikh Al-Shaarawy: official hadith playlists (the Prophet's counsels, lectures about the Prophet, Hadith Al-Shaarawy) with real counts, plus all the official channel's playlists; download or online asked once.
- New Kids stories button: two Arabic educational channels, download or online.
- Channel page tabs are written out in full (Home, Videos, Shorts, Live, Playlists; Arabic: الرئيسية، الفيديوهات، الشورتس، البث المباشر، قوائم التشغيل).
- Quran recitation: reciter list from the mp3quran.net API (searchable), listen to a surah online, download one surah or the whole recitation (direct MP3 links through the normal download queue, with proper file names).
- Kids stories now has three channels (Learn with Zakaria, Omar & Hana Arabic, BabyBus Arabic); Shaarawy has hadith, counsel and supplication playlists plus more official lists.
- Arabic guide text is split in two strings so neither goes over the resource size limit.
- Two home-screen widgets: Tasbih, and Prayer times (next prayer, live countdown, place, offline calculation with the Egyptian General Authority method; location from the phone or a city list).

## v1.5.55

(Includes v1.5.54 and everything before it: crash log, lazy YouTube WebView, guarded page start-up.)

- New Deeny tab next to the Player, in the same glass bar, with three big buttons: Azkar, Quran and Sheikh Al-Shaarawy videos.
- Azkar: all the Hisn al-Muslim categories, bundled in the app, with a tap-to-count number under each azkar. Works offline.
- Quran: index of the 114 surahs, then the verses of the chosen surah, text size A-/A+. The Uthmani text of the Tanzil Project (CC BY 3.0) is bundled unchanged, so it works offline. It is text only: no page images and no audio yet.
- Sheikh Al-Shaarawy videos: the first time it asks whether to download or watch online. Online opens his official YouTube channel (youtube.com/@alsharawiofficial) in the app. Download lists up to 200 videos with a quality choice, or one playlist at a time, using the normal download queue.

## v1.5.54

(Includes v1.5.53 and everything before it.)

- Startup is more forgiving: the YouTube page and its WebView are built the first time that tab opens, and the Downloads, Player and browser pages are built inside a guard. If one of them cannot be built on a phone, that page shows a short message and the rest of the app still opens instead of the app closing on launch.
- Crash log: an uncaught crash now writes the reason, the Android version, the device, the ABI and the WebView version to Download/VidGrab/wagha-crash.txt (and inside the app). Nothing is uploaded; the file is only read when it is sent.
- The certificate check writes its own note to the same file when it refuses to run, so a repackaged copy is easy to tell apart from a real crash.

## v1.5.53

(Includes v1.5.52 and everything before it.)

- The YouTube tab is the old page again: the normal YouTube site inside the app, with Home and Subscriptions on top, a Download button at the bottom of a video page, and a small round download button on video thumbnails in the lists (best effort - YouTube can change its page and break them).
- The YouTube search box is back on the Download page, with the suggestions and the results list as before.
- Inside the YouTube page a sideways swipe moves between Home and Subscriptions, sliding the page with the finger; it only fires when the page itself is not scrolling sideways.
- First open explains that the tab is the real site, that WAGHA never sees the password, and that sign-in inside an app may be refused.
- Unchanged and still reachable: the playlist download sheet from a pasted playlist link, and the channel page from the channel name on a read link.
- Not reachable any more, because they were opened from the feed cards that the site page replaces: the video page inside the app (with the 403 chain), the playlist page with its inline player, the native YouTube search page, and the channel and playlist pages from a feed card. The code is still in the app and nothing else depends on it.

## v1.5.52

(Includes v1.5.51 and everything before it.)

- Layout back to the earlier shape: six tabs at the bottom - Download, Downloads, Player, YouTube, Share and Settings. YouTube is its own page again, as it was before the inner-tab design, with a YouTube icon in the bar.
- The inner Search / YouTube / Music / Sub tabs on the Download page are gone; the Download page is only the link box again.
- Kept from 1.5.50 and 1.5.51: the new channel page, the playlist page, the full-screen playlist download sheet, skeleton placeholders and cached-first lists, the parallel list downloads with bounded retries, the 403 playback chain, the trash, the delete rules for files the app did not download, and every earlier motion and glass polish (finger-following swipes, the slide-and-fade tab change, the glass bottom bar, the mini player bar, press feedback).
- The Downloads page lists only what WAGHA downloaded itself. Videos, photos and voice recordings made on the phone appear in the Player tab only (the optional device scan now feeds that tab alone). The Player tab also picks up voice recordings that are not marked as music, still leaving ringtones, alarms and notification sounds out.
- The Music feed and the subscriptions feed were only reachable through the removed inner tabs, so they are not in the app now.

## v1.5.51

(Includes v1.5.50 and everything before it.)

- Channel page rebuilt in the reference layout: back arrow and name, a sideways-scrolling strip of plain text tabs (Home, Videos, Shorts, Live, Playlists) with a short underline under the active one and swipes between them, and videos as rows (16:9 picture with the length, two-line title, grey line, download arrow). Playlist rows carry the video count on the picture. Shows and Posts are left out: WAGHA has no data source for them.
- Playlist page rebuilt: its own inline player on top (spinner, fullscreen button), channel and short description, Download all plus an audio-only button and a menu, then the playlist name, "N videos . channel" and the videos as rows; the playing row is marked.
- New full-screen playlist download sheet: skeleton rows while reading, Select all, a round tick per video with its number above the title, and one Download (N) button. Used by the playlist page, a channel's playlist rows and a pasted playlist link.
- Playlist data now comes from one request (--dump-single-json) giving the playlist name, channel, description and entries together, cached in memory.
- Loading states: grey skeleton rows while a list is read, cached lists shown instantly, channel tabs prefetched quietly after the first one.

## v1.5.50

(Includes v1.5.49 and everything before it.)

- Video page playback: when a stream is refused (HTTP 403), the page reads the video again with another YouTube client (ios, tv, mweb, web) and plays with that client's own user-agent and headers; when no client plays, the video is saved on the phone and the saved file is played.
- Playlists open their own page (from a channel's Playlists tab, from search results and from the Music albums): the playlist's videos as cards, each playable or downloadable, plus one Download all button.
- Search page: the Download button moved from the top of the page into the page itself, under the link field and the quality cards.
- Download lists: a list of links is now split into one job per link, so several download at once up to the "at once" limit in Settings instead of one after another.
- Audio downloads: the cover and lyrics step (a second yt-dlp run) is done in the background after the song is saved, so it no longer holds up the next song in the queue.
- Download retries bounded (3 per file, 3 per fragment, 2 extraction retries) and the nightly yt-dlp update is at most once every 6 hours and skipped on HTTP 403, so one refused link cannot hold a queue for minutes. The Running page shows the current step (reading the link, trying client X, updating yt-dlp).
- Deleting a song or video WAGHA did not download is now possible: a warning, then Android's own delete dialog (MediaStore.createDeleteRequest on Android 11+, the per-file permission dialog on Android 10).
- Delete forever now also tells the media index the file is gone (MediaScannerConnection), so the Gallery stops listing it; the trash folder gets a .nomedia marker.

## v1.5.49

(Includes v1.5.48 and v1.5.47 and everything before them.)

- YouTube/Subscriptions feed: tapping a video opens the video page; the download icon opens the quality sheet.
- Video page: several stream options tried in turn (combined, merged, plain link), then a normal-client re-read, then the exact error is shown.
- Search, channel and video pages no longer close after a quality is chosen.
- Channel page: sideways swipe between tabs; Shorts and Playlists use the quick public request (Shorts params fixed: plain base64, new Shorts and Playlists card parsers), a shared in-memory cache, and the other tabs are read quietly after Videos.
- Glass dialogs: equal-size buttons, one-line labels (auto-shrink), long labels stack.

## v1.5.48

(Includes v1.5.47, v1.5.46 and v1.5.45, which were not published separately, and everything before them.)

- Search/channel results: the download icon opens the quality sheet at once; the card opens the video page.
- Video page playback reads the saved link info (or reads and saves it), sends the stream's headers, and shows an error rather than waiting forever.
- Settings: entries rebuilt by card name; Support, FAQ & Updates and Made by Ahmed are separate; App lock has an entry; Personal YouTube lists sit under Downloads; the Support card was never hidden before and showed everywhere.
- Quick public search/channel requests first for the YouTube tab, Music songs, search and channel pages; yt-dlp is the fallback. Music reads albums and songs in parallel.
- Glass dialogs: already-downloaded message, ringtone trim box, security notice.
- Reverted the 1.5.46 download change: 4 parallel fragments (DlPrefs frag_n, default 4) and no extra buffer option.

## v1.5.47

(Includes v1.5.46 and v1.5.45, which were not published separately, and everything before them.)

- Playlist Shuffle: a random song first, the rest of the queue in random order. Play keeps playlist order.
- Download on the main page asks first when the link is already in the downloads (file still present), with Download again.

## v1.5.46

(Includes v1.5.45, which was not published separately, and everything before it.)

- Pause now keeps the partial download and does not save it: a stopped yt-dlp could return normally and be treated as finished. Each running download has a labelled Pause / Resume button; Cancel (X) asks first because it deletes the partial file.
- Downloads: parallel fragments default 8 (saved value frag_n) and a 256K buffer.

## v1.5.45

(Includes everything from v1.5.44 and earlier.)

- YouTube tab: its own search button (top of the tab). Real YouTube search by yt-dlp; tapping a result opens a video page that plays it inside the app, with Download and Close. The old search box on the Download page is hidden (link paste stays).
- Channel page (Videos, Shorts, Playlists) opens from a channel picture or name on YouTube cards and search results.
- Quality sheet sizes: audio is estimated only from audio-only streams, video only when a stream near the chosen height exists; otherwise the size is hidden (before, several choices could show the same number).
- Set as ringtone: Play this part preview.
- Icon pack v3 wired in (Glass see-through, more margin); icon picker shows real previews.
- The download engine is started in the background when the app opens.

## v1.5.44

(This release also contains everything from v1.5.43, v1.5.42, v1.5.41 and v1.5.40; none of them were published separately. The 43 items are listed here.)

- Fast YouTube client is on by default (Settings > Speed switch still turns it off; the normal way is the fallback). Existing users get the new default unless they had saved the switch themselves.
- Background prefetch (Settings switch, default on, Wi-Fi only): the first 3 videos of a feed list, and a card on finger-down, have their link info read and saved; the quality sheet and the download reuse it. The saved-info cache keeps 14 reads.
- Audio downloads: cover picture and lyrics are fetched in a second step after the song is already saved (before, yt-dlp did them before the audio bytes).
- Downloading page: thumbnail per download, Queue state for waiting downloads, two-line title, "Pause or resume all", and "Started in N s" (time from accepted job to first progress, measured on the phone).
- Opening a link that is already in the downloads (the app's own link memory, file still present) asks before downloading again.
- Settings > Downloads: Back up lists and settings / Restore (one JSON file; no PIN, sign-in or files).
- Set as ringtone: choose start and length; mp3 frames or aac/m4a samples are copied (no re-encode). Other formats use the whole song.
- New app icon (Wave-W). Settings > App icon: Dark (default), Light, Glass, App colour, switched with launcher aliases. Old aliases (Ocean, Rose, Green, old Dark, Smoke glass) stay in the manifest but are hidden and use the new art, so nobody is left without a launcher icon. Adaptive icons carry a monochrome layer for Android 13 themed icons. The launcher may redraw or move the shortcut after a switch; some launchers refresh late.
- New Pure black (AMOLED) theme: solid #000 background, no glow. Existing themes (Light, Dark, Glass, colour wheel, photo) are unchanged.
- Not changed: Cleaner (biggest files, duplicates, boost) already existed. The Downloaded list already shows type, size and date and has a search box; duration was not added to avoid slowing the list.

## v1.5.42

(This release also contains everything from v1.5.41 and v1.5.40 below: v1.5.40 and v1.5.41 were never published separately.)

- Lyrics screen: the small header cover shows the song's real cover as a centre-cropped square (before, only the scaled big cover could appear there, squeezed).
- Playlist three-dots menu: Add songs and Manage songs rows show cover + title (+ artist or size); Add songs lists audio only (videos were listed before).
- Player three-dots menu: Set as ringtone (shared code with the Downloads list; asks for "Modify system settings" once).

## v1.5.41

(This release also contains everything from v1.5.40 below.)

- Download page: four inner tabs, Search | YouTube | Music | Sub, gold underline, sideways swiping between them (at the ends the main page swipe takes over).
- YouTube tab: native feed of big video cards, with a download button. Music tab: albums/playlists shelf and music-video rows. Both read yt-dlp search (no login, no cookies), are saved on the phone and open at once, and a second tap on the tab reloads. Images load lazily from a small memory cache.
- Personal lists (optional): after a one-time YouTube sign-in (Google's own page in a dialog; Settings has the sign-in/sign-out button and a switch), YouTube and Music show the user's own Home lists and Sub shows real subscriptions with channel pictures (tap a channel for only its videos). Reads YouTube's internal web API with the user's cookies: not official, can break any time, may go against YouTube's terms. If it fails or is off, the yt-dlp search lists (above) show with a note. Network and parsing run off the main thread.
- The old YouTube WebView page and its bottom-bar item are removed (the bar now has five items).
- Video player: in fullscreen the first Back returns to the normal screen; the "2x" hold label moved to the very top; double-tap in the middle = pause/play, right = +10 s, left = -10 s (physical sides, also in Arabic), in normal and fullscreen.
- Quality sheet redesign: Music (Fast = M4A, Classic MP3), Video (Fast 360p, High quality 720p), More formats, sizes from the link read, radio rows, gold Download button, last choice remembered.
- Search suggestions: magnifier on each row, typed part in gold.

## v1.5.40

- Downloads > Running: tap a download to pause it, tap again to resume. Paused downloads keep their partial file and free a download place. Each download has its own X button that cancels only that one; the old button is now "Cancel all".
- Failed or stopped downloads keep their partial file (about two days); downloading the same link again continues instead of starting from zero. The temp folder is named after the link and format.
- Retries inside one download (saved read, fast client, subtitles, nightly yt-dlp) no longer delete the partial file.
- A dropped connection, a full phone or a failed merge no longer triggers a yt-dlp update and a second try.
- The failure message now gives a plain reason (connection, storage, joining parts, sign-in, site refused, unavailable, quality) and says when the partial file was kept. The details text also has the phase the download was in.
- Output files that are empty or still ".part" are never saved as the result.

## v1.5.39

- Download folder, one-time setting. Android: it already existed (system folder picker, persisted permission, reset). New: Settings > Downloads > Folder first lists the mounted storages the phone reports (`StorageManager.storageVolumes`: internal, SD card, USB) and opens the system picker on the chosen one (`StorageVolume.createOpenDocumentTreeIntent`, API 29, same as minSdk), plus "Other location". If the saved folder is gone or its permission was lost, `SaveTarget.open` still falls back to Downloads/VidGrab and now says so with a toast, and Settings marks the folder as not available. Windows (`vidgrab_qt.py`, `vidgrab_core.py`): Settings has "Change download folder" (menu of drives with free space from `core.list_drives`, then a folder browser starting on that drive) and "Use the default folder"; saved as `download_dir` in `~/.vidgrab/settings.json`; at start `core.choose_download_dir` uses it only if it exists or can be created and is writable, otherwise the default `~/Downloads/VidGrab` and a note in Settings. Receiving files from other devices uses the chosen folder too (from the next time receiving is started)
- Windows app name: the window title, the sidebar wordmark, the Qt application name, the update dialog texts, the device texts and the share page title now say WAGHA (EN and AR). Unchanged on purpose: `VidGrab.exe` and the `VidGrab/` folder from `vidgrab.spec`, the `*-windows.zip` asset names and `VidGrab.exe` check in `vidgrab_update.py`, the repo AhmedDevX/vidgrab, `~/.vidgrab`, the `VidGrab-` Nearby device name prefix, the `_vidgrab._tcp` service type and the user agents, since the updater, release_deltas.py and pairing depend on them
- Search results with thumbnails. Android: the home search list already showed a thumbnail per result (`resultRow`), nothing changed. Windows: the result list had none; now each row gets the YouTube thumbnail (`i.ytimg.com/vi/<id>/mqdefault.jpg`, about 8 KB) loaded one by one in a background thread after the list appears, stale loads dropped when a new search starts
- Search suggestions on the home search box. `Suggest.kt` asks `https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=...` (the suggestion list YouTube's own search box uses; unofficial and undocumented, no key, so it could change or limit without notice). Only the typed text goes out, plus the usual request data (IP address, user agent "VidGrab-app"). Debounced 350 ms, at least 2 characters, answers that arrive late are dropped, up to 6 suggestions in `searchSuggest` under the box; tapping one fills the box and searches; the Search button and keyboard action still search and close the list. The list hides when the box loses focus. Guide help text unchanged (What's new line added). Compile only, not checked on a device
- Online lyrics fallback (LRCLIB, lrclib.net, public API, no key). `Lrclib.kt`: cleans the file name (extension, brackets, "official/lyrics" words, separators), searches by that text, keeps results whose words match at least 60% and whose length is within 8 s of the song, prefers timed (synced) lyrics, else plain. Only the song name is sent. `PlayerActivity.fetchLyricsOnline`: automatic once per song when the song has no lyrics and the network is unmetered (pref `lyrics_online_auto`, default on, no settings switch yet); new download-icon button on the empty lyrics page works on any network. Saved to the normal lyrics file, so edit and remove still work; never overwrites lyrics added meanwhile. Guide EN/AR and What's new updated. Genius not used: its API returns no lyric text and scraping its pages is against its terms. Compile only, not checked on a device
- YouTube page swipe fix: the main-page swipe (`PagerHost`) ran as soon as a sideways drag started, since the WebView never told it a carousel was under the finger. `YouTubePage` now injects a passive touchstart script (`SWIPE_SCRIPT`) that reports through `VidGrabYT.hs(mask)` whether the touched element or an ancestor can still scroll sideways in each direction (overflow-x scrollers by scroll position, scroll-snap-x elements and carousel/swiper/slideshow/gallery-named elements as both directions); `MainActivity.innerHandles` (YouTube tab, index 3) then leaves the drag to the page. Mask resets on every touch down. Hypothesis, unverified: that YouTube's community-post image carousel matches one of those rules. Compile only, not checked on a device
- Download page flow: the Fetch button now reads "Choose download quality" (`fetch_info`, EN/AR). The Download button (`downloadButton`) is hidden until the user taps a quality row in the picker for the current link (`qualityChosen`, reset on a new fetch or a new auto-pasted link). Cause named from code: the default quality is index 0 (best video) and the Download button was always visible, so closing the picker without choosing, then tapping Download, saved video. Second cause from code: for a plain file link (`directUrl == url`) `startDownload` passed `direct = true`, and `doDirectDownload` ignores `audioOnly`, so an audio choice saved the file as it was. Audio now goes through yt-dlp (`-x`) there; if yt-dlp cannot read the link it now shows an error instead of a wrong file. Guide EN/AR updated
- Download speed: no download code changed since v1.5.23 (`Engine.kt`, `DownloadService.kt`, `DlPrefs.kt`, `Quality.kt` last changed there). Nothing named, nothing changed. The only build-level change since v1.5.32 is R8 shrinking of release builds from v1.5.35 (hypothesis only, not shown to slow downloads)
- Download start delay (about 30 s before a small song starts). Named from code, effect unmeasured: (1) the three link reads that run `--dump-json` (download page `fetchInfo`, `QualityPicker`, the player's caption read) did not pass `--cache-dir`, while the download passed `cacheDir/ytdlp-cache`, so the player/signature cache that the JS challenge solving fills was not shared between the two and a read could fetch and solve the player script again. Now one helper, `Engine.cacheDirOption`, gives every read, the download and the subtitle-only run the same folder. (2) In the YouTube-tab picker an audio choice started the download at once, while the picker's own link read was still running, so the same link was read twice in parallel and the download could not reuse the saved info. Audio now waits for the read like video does (the "Reading the video" toast shows). Not changed: a new yt-dlp process per run, `--js-runtimes quickjs`, Fast YouTube mode (off by default, skips JS solving but can offer fewer formats)

## v1.5.38

- Lyrics open on a song: the top bar (back chevron and title pill) stayed visible across the lyrics header. Cause: `topRef`, which the lyrics motion and the v1.5.37 guard use to hide that bar, was only assigned for videos, so for songs it was null and nothing hid the bar. It is now set for songs too. Regression from the shared-element lyrics motion in v1.5.36. Compile only, not checked on a device

## v1.5.37

- Lyrics open: the big player's top bar (back chevron and title pill), cover, title and controls can no longer stay visible over the compact lyrics header. A pre-draw guard hides them whenever lyrics are open and no motion is running, and the picture-in-picture exit no longer shows them while lyrics are open. This is the screenshot where the cover square sat over a second title bar. Cause not proven; the guard covers every path. Compile only, not checked on a device

## v1.5.36

- Sort menu is now a bottom sheet (`BottomSheetDialog`, falls back to the glass dialog if it cannot be created) with a direction arrow on the active row. New "Most played" / "Least played" from `PlayCounts` (prefs file `vidgrab_plays`, counted when a song or video starts, from this version on)
- Video grid: quality and length are chips on the thumbnail (bottom-left)
- Queue sheet: drag the header down to close it; mode buttons are icons in the order repeat one, in order, shuffle
- Lyrics: the header cover and the big cover morph into each other (scale/translate from the header corner), driven by the drag; the same animation plays in reverse when lyrics open

- Lyrics drag-down: only the lyrics panel follows the finger (it no longer moves the whole window, so the header stays still); on close the player controls animate back (fade, scale 0.88 to 1, slide 24dp). Not checked on a device
- Songs and Videos sort button: new "My order" option. A glass dialog lists the files with a drag handle each (RecyclerView + ItemTouchHelper, same pattern as playlist Manage songs); the order is stored in `my_order_audio` / `my_order_video`. New files not in the saved order show first, newest first. The queue follows the shown order
- Add to queue: selection bar button and a song's menu entry. `PlaybackBridge.addToQueue` appends to the shared queue (duplicates skipped); the player screen adopts it (`adoptBridgeQueue`) and the background service reads it too. With nothing playing, the songs start as a new queue
- Play modes in the queue sheet are In order, Shuffle and Repeat one. Shuffle keeps the list order in `PlaybackBridge.naturalUris` and only permutes the queue; any other mode restores it, keeping the current song. Repeat all and Play once stay on the player's mode button
- Playlist selection: Add to playlist stays in the selection bar next to the new Add to queue
- Player tab: Favorites chip after Songs (the Favorites list already existed but had no button)
- Subtitles saved with a video are still downloaded and kept, but no longer turn on when the video opens (the first saved .srt used to be marked default, and embedded captions were switched on in `onTracksChanged`). New Settings > Subtitles > "Show subtitles automatically" (off by default) restores the old behaviour. Captions the user just fetched or translated still show at once
- Updater integrity check: the downloaded APK's SHA-256 is compared with the release asset's `digest` (GitHub API) or, if there is none, with a `<apk name>.sha256` file on the release, before the install screen opens. A mismatch deletes the file and shows an error. With neither available the install goes on as before (unverified)
- Songs and Videos pages: one sort icon at the top next to the "Player" title (the old pills in the list are gone). Menu: Date, Size, Length, Type (file extension), Name, My order, Videos also Mixed order. Choosing the active option again flips its direction. Remembered in settings (`hub_sort_audio`, `hub_sort_video`). Unknown lengths sort last
- Videos: small play button on each picture opens a muted looping preview (VideoView in a glass dialog) with Open / Close
- Next song follows the visible list: a tapped song now queues the shown (sorted) songs in order instead of a random order, and a tap switches the saved shuffle switch off; only Shuffle all starts random
- Playback fixes (from code reading, not reproduced on a device): an older player screen being destroyed no longer clears the screen-open flag or removes the notification / mini-player of the song now playing, and the background service is kept up while the next song loads and is not restarted from the background

## v1.5.35

- Release builds use R8 shrink + rename and resource shrinking (rules in `android/app/proguard-rules.pro`); debug builds are unchanged
- Startup certificate check (`CertCheck.kt`): when CI passes `-PvidgrabCertSha256=<SHA-256 of the release certificate>`, a copy signed with a different certificate shows a notice and closes. Off when the fingerprint is empty, in debug builds, and whenever the certificate cannot be read; steps in `docs/RELEASE_BUILD.md`

## v1.5.34

- Delta (small) updates: the updater looks for `delta-from-<installed version>-phone-64bit.vgd` (or 32bit) on the release, downloads only it, rebuilds the new APK from the installed one on the phone, checks SHA-256 of the base and of the result, and falls back to the full APK download on any mismatch, missing file, split install or error
- New tools: `tools/make_delta.py` and `tools/release_deltas.py`, with the steps in `docs/DELTA_UPDATES.md`
- Everything in v1.5.33

## v1.5.33

- Closing the lyrics (pull down, or back) only closes the lyrics and returns to the normal full player; it no longer drops to the mini-player
- Import and Export buttons removed from the Songs and Videos pages (Import a playlist stays)
- Help center renamed FAQ & Updates (guide, Check for updates, What's new inside); guide text updated
- Bottom navigation bar is a rounded-rectangle glass bar following the theme instead of a solid black strip

## v1.5.32

- Lyrics page re-measured from the reference photo: header (cover, title, artist, play, progress), sheet top and corners, chevron, Lyrics title and its icons, text size, line spacing and margins now follow the photo's proportions on any screen; the auto-scroll switch is a small icon in the title row; the add/search buttons show only when a song has no lyrics

## v1.5.31

- Lyrics page redone to match the reference: small header on top, the lyrics sheet fills the rest of the screen (rounded at the top), a "Lyrics" title row with edit and remove buttons, bigger text that reads from the right for Arabic. Back or a tap on the header still returns to the cover

## v1.5.30

- The small song player shows only on the Downloads page and the Player page
- Lyrics use the whole screen under the small header (no rounded box)
- Settings: new Help center card with the guide, What's new and Check for updates together; the guide now covers every feature added since

## v1.5.29

- Lyrics search page: selecting text by dragging no longer pulls the screen down and closes it; only a drag that starts on the page header moves the screen
- Player tab lighter: covers are cached by memory size and files without a cover are remembered (no more re-opening them on every redraw), queue rows keep their pictures when the highlight moves, stale cover jobs are dropped after a redraw, and the library chips and mini player do less work on each redraw
- Player: collapsing the full player while a song is paused now only minimizes it to the mini-player; the song and queue stay loaded (before, a paused song was closed)

## v1.5.27

- Settings: new Check for updates button (Help and FAQ card). It reads the latest GitHub release, offers to download and install a newer one, says so when you are on the latest version, and shows a clear message when offline or when GitHub limits requests

## v1.5.26

- Lyrics view: only the small header on top (tap it or press Back to return to the cover); the big player at the bottom is hidden so the lyrics use the whole page
- Lyrics follow the song while it plays: timed lyrics by their timestamps, plain lyrics by an estimate from playback progress; on by default, pauses for 4 seconds while you drag the lyrics
- YouTube tab: the small song player is hidden while that page is open
- Home: qualities are chosen in a glass picker that opens after the link is read, so the page stays short; a row shows the chosen quality and reopens the picker
- Cleaner: delete now uses the file's own media address and checks which files are really gone; you can tick every copy of a file (the confirm dialog warns); duplicate scan shows a spinner with progress and hashes on four threads

## v1.5.24

- Player page: cover, title and heart/more buttons are centred as one block above the controls (no big gap); in lyrics view the mini header is gone and the lyrics sheet sits below the title
- Video: reopening a video you left part-way asks "Continue" or "Start over"
- Downloads filter: no count chips; small type buttons (three per row); large sort buttons that flip direction when pressed again (Name A-Z/Z-A, Size, Date, Type songs/videos first)
- Playlist and Downloads lists: embedded covers are decoded at list size and cover loading runs at background priority
- Video player redesigned to the reference: back pill with title, round three-dots button, pill row (audio only, speed, lock, rotate), seekbar with elapsed and total time, round previous / play / next. The 10-second buttons are gone (double-tap the sides still seeks). Floating window, scale, play mode, captions, audio track and add-to-playlist moved into the three-dots sheet
- Smoother page transitions: GPU layers while pages slide, a softer curve, duration that follows the distance, and tab refresh work waits until the slide ends
- Cleaner (Settings): large files, duplicate files (auto select keeps one copy of each) and phone boost (clears WAGHA's own cache); every delete asks first with count and size
- Swiping between pages no longer opens the item under the finger (horizontal drags cancel the row's tap; touches during a page slide are ignored)
- Song screen: the seek bar sits in a rounded glass container with a bigger gold-ringed thumb and a thicker track
- Settings: the App lock card and the Dictionary are removed (the Vault still uses its own lock)

## v1.5.23

- Video player: the 10-minute skip buttons are removed; the 10-second skip buttons stay
- Video reopens at the exact position it was left at
- The song screen's volume bar now appears on the video screen too; the enlarge button moved from the top bar into the bottom controls, replacing the close button (the device Back button leaves the video)
- Leaving the app while a video plays opens the floating picture-in-picture window automatically, and it keeps playing there
- Optional setting (Settings > Downloads): list every song and video already on the phone, not just the app's own files; removing one of those from the list never deletes it
- Lyrics view laid out like the reference: compact header with cover, title and progress, rounded sheet for the words, round add and search actions
- Background music: the foreground service is armed again whenever a song keeps playing in the background, so Android is less likely to kill playback while another app is open
- Downloads page: the Running view and its pills appear only while a download is active, the page opens on Running by itself, and it returns to the finished list when the last download completes
- List rows: songs show a vinyl disc with their cover; sorting adds oldest first; sharing passes the file to the chosen app through ClipData so the target can read it

## v1.5.22

- Downloads page performance: Running rows redraw only on real changes, progress bars no longer restart their glide animation on every tick, and the per-second refresh pauses while the page is hidden
- Player artwork resized to a smaller, balanced square on the song screen

## v1.5.21

- Lyrics open as a large rounded panel (moderate corners, smooth rise/fade) with clean font and open line spacing; pasted words are reformatted for readability
- Auto-scroll toggle for untimed lyrics: the words scroll along with song progress, not per line
- Lyrics search opens inside the app; copying the words there returns straight to the lyrics box with them ready to paste
- Nested swipes: the Player's sections keep their own swipe, and at the last section a further swipe hands off to the next main page
- Seamless mini-player reopen: the screen reuses the live player for the same track instead of rebuilding it, so the song never pauses or re-buffers

## v1.5.20

- Downloads split into Running and Completed views with two pills at the top
- Running view: every active download on its own line with live percent and speed, plus a persistent Cancel button
- Auto-follow: the tab opens on Running while downloads are active and always moves to Completed when the last one finishes
- Truthful states: unknown size shows an indeterminate bar and real bytes/speed instead of a fake 0%, and a missing speed is labelled
- Old aggregate progress card removed from the Downloads page: Running is the single place for live progress
- Swipe sideways between the main pages with a finger-following animation

## v1.5.19
- Volume bar: it is now a vertical pill on the side of the player; the level rises and falls with each press, every press has a small bump and a glow, and the phone vibrates lightly at 100 and at each step above it (new VIBRATE permission; the old system haptic call did nothing on many phones).
- Video player: the duplicate shuffle button is gone; the one mode button cycles in order, repeat all, repeat one, shuffle and play once.
- Queue sheet: dragging a song down reorders it again; pulling the whole player down is paused while the queue is open.
- Lyrics: the Edit lyrics button is at the top of the lyrics box, always visible without scrolling.
- Mini-player: a bar above the bottom tab bar, on every page, while a song keeps playing; tap to reopen the player, long press to stop.
- Colour wheel: quick-pick dots for black and dark shades.
- Songs without cover art: the placeholder tile follows the picked colour.
- Seek bar: slightly thicker with a theme-coloured ringed thumb, and it glides smoothly between updates instead of jumping every half second.
- Buttons that kept the fixed sand colour (Search, Fetch info and the other outlined buttons) now follow the picked colour.

## v1.5.18
- Song screen: swipe down and the whole screen follows your finger, then slides away to the page below (it springs back if you let go early). The screen is see-through for this.
- Lyrics: Edit lyrics is now shown even when the song already has lyrics.
- Volume keys: volume down was swallowed by the boost code when no boost was on. Fixed, the system volume changes as normal; the boost still works at maximum volume.
- Downloads: the progress screen and notification refresh about 4 times a second instead of on every yt-dlp line, so the output reader is not slowed. No change to what is downloaded.
- Buttons and accents in the player, library, dialogs and browser follow the colour picked on the colour wheel (the original gold when no custom colour is chosen).

- Tapping a song in the Songs lists or inside a playlist starts a new queue: that song first, the other songs of that list (only the playlist when inside one) in random order.
- Queue Shuffle mixes the real queue order (playing song first) on every press, also when shuffle is already on. In shuffle mode the queue plays top to bottom and is mixed again at the end. Manual reordering and swipe-to-remove are unchanged.
- The queue button next to Lyrics is the queue icon with a badge for the mode: shuffle, repeat, repeat one, play once or in order. The queue handle is two lines.
- Import and Export buttons are short rectangles, same width.
- Motion: the song screen follows the finger down, shrinks a little and slides away (or springs back with a small bounce). The player slides up when opened and down when closed. The queue sheet slides in and out. Switching tabs slides the new page in from the side it lives on, and every dialog and menu pops in with a small scale and fade.

- Custom colour themes: the background is the picked colour, buttons and accents use the opposite (complementary) colour so they stay clearly visible; text on them switches between dark and white by brightness. Black and grey picks keep the original gold.
- Settings: 14 entries became 9. Download settings, Clipboard, Subtitles, Speed and Topic words are one Downloads page; Theme and Language are one page; Player and Notifications are one page; Made by Ahmed and Support are one page. Nothing was removed.

- Volume keys in the player show the app's own animated volume bar (theme colour) instead of the system one. 0-100 is the normal phone volume; after 100 there are three more steps shown as 167, 233 and 300 (a louder software gain, +4.4, +7.4 and +9.5 dB). Volume down and normal volume work as before.

## v1.5.17
- Selection bar: smaller buttons that all fit and stay visible (Select all, Share, Delete; Add to playlist, Favorites). Inside a playlist it also has Remove from this playlist (the files stay on the phone).
- The Lyrics entry is gone from the three-dot menu on song rows. Lyrics are only in the song screen. The rest of that menu stays, except Set topic, which is removed everywhere (folders still sort by themselves).
- The protected vault is removed from Settings and from the three-dot menu. Files already moved into it stay in the app's private storage.

## v1.5.16
- The app is now called WAGHA (Latin letters in English and Arabic): launcher name, screens, help, notifications and What's new. Package id, the Download/VidGrab folder, saved data, signing and the repo URL are unchanged, so it installs over the current app.
- The three-dot menu of a song has only Favorite, Add to playlist and Share. Repeat mode is in the Queue sheet. Sleep timer, topic, speed, queue, visualizer and fade are not in the song screen any more.
- Song screen: the bottom-right button opens the Queue sheet, whose bottom buttons are Repeat one, Repeat all and Shuffle (each lights up and shows a message; tap again to return to normal order). The plain shuffle button and the equalizer button are gone.
- Equalizer, bass boost and the volume booster slider are removed. Volume boost now works from the phone volume button: at maximum volume, press volume up again (3 steps, about +9.5 dB at most).
- Lyrics: when a song has none, Lyrics offers Add lyrics (type or paste) and Search lyrics on the web; after copying text in the browser the app offers to paste it.
- Buttons are rounder with a press animation and ripple.
- Playlist page: the Sort button is at the top, next to the name.
- Songs page restyled like the reference player: flat song rows with a larger cover, artist under the title, the playing song in gold, a Shuffle all row at the top, and a gold mini-player bar. The song title on the song screen is gold.

## v1.5.13
- Song screen simplified to match the reference: cover (shown again), title, heart and menu, Previous / Play / Next only, a Lyrics button and a shuffle switch that toggles clearly between normal and shuffle. The 10 second and 10 minute buttons are gone from songs (videos keep their controls). Queue, repeat mode, speed, sleep timer, equalizer, visualizer and fade are in the three-dot menu.
- Playlist page: cover and name, Play, Shuffle, Sort (name A to Z, size, my order) and a three-dot menu with Add songs, Manage songs (reorder, remove), Share and Delete playlist.
- Videos page: two-column thumbnail grid with title, quality and length; thumbnails and details load only for the cells drawn.
- Fix: the song cover was missing from the song screen in v1.5.12.

## v1.5.12
- Song screen: heart and three-dot menu (favorite, add to playlist, share, topic, sleep timer, equalizer, visualizer, fade), repeat modes (in order, repeat all, repeat one, shuffle, once), previous and next, stop, and back or forward 10 seconds and 10 minutes.
- Queue sheet: tap to play, drag the handle to reorder, swipe left to remove, hold a row for play next, move to end or remove.
- Sound: equalizer with 10 presets and bass boost, volume booster up to 300%, sleep timer, music visualizer (asks for the microphone permission, does not record) and fade out/in between songs (not gapless).
- Video: swipe gestures (left half brightness, right half volume, sideways to seek) and Picture-in-Picture.
- Fixes: playlists kept playing only one song once the player screen was closed; the song screen kept the first song's cover, title and lyrics after skipping; the cover is no longer read on the UI thread.

## v1.5.11
- The app name is VidGrab again (فيدجراب in Arabic): launcher label, screens, help, notifications and What's new. Nothing else changed: package id, Download/VidGrab folder, saved data and the repo URL were never renamed, so updates install over the current app.
- Selection bar: new buttons Add to playlist (existing or new), Add to favorites and Set topic (classification folder) act on all selected files at once, next to Share, Delete and Select all.
- Swiping between Player pages is lighter: the old page slides out, the new page is drawn while it is hidden and slides in, and a page draws only its first rows at first.

## v1.5.10
- Player tab opens much faster: the file list is read in the background, a tab that is not on screen is not redrawn, and long lists draw their first rows at once and the rest while you scroll.
- Selecting files no longer redraws the whole list on every tap, so every row responds the same way, and Select all is instant.
- Add new card: the plus and its text are centred like the reference player.
- Export copies the files you select (Select all or tap them), as described in the Export button.

## v1.5.9
- Import moved from the Downloads page to the Player tab: a large glass Import button on the Videos page (video files), the Songs page (audio files) and the Playlists page (a shared playlist file).
- Export: a second large glass button on the Videos and Songs pages copies all your videos or songs into a folder you pick (a copy, nothing is moved or deleted).
- Swipe left or right on a Player page to move to the next or previous page; the page chips still work and follow the swipe.
- Player pages restyled: plain page chips with the open one filled, larger cover cards for playlists, folders, artists and albums (cover, name, count, two songs), a bigger Add new card, and a mini-player with a progress ring (long-press it to stop).
- Shared playlist files can now hold up to 5000 songs (was 500, which a 609-song playlist exceeded), 8 GB in total and 1 GB per song. Importing your own files directly has no size or count limit.
- Playback notification hardened: cover art is applied on the main thread and notification errors are caught, so they cannot close the app.

## v1.5.7
- New name: VidGrab is now على ذوقي | Ala Zoqi. Every visible place in the app shows the new name; the package id, the Downloads/VidGrab folder and all saved data stay as they are, so updates, downloads, playlists, favorites, covers and lyrics carry over.
- Import your existing music and videos: a new Import button on the Downloads page opens the system picker (multi-select) and copies audio and video files from other apps (Snaptube and more) into the Downloads/VidGrab folder, so they appear in the Library and the Player with every feature. Originals stay where they are.
- Paste or edit lyrics for any song from its file menu: a glass dialog with a multiline box saves the words as the sidecar the player already reads. Plain text shows as scrolling words; lines starting with [mm:ss] show in sync. Clearing the box removes the lyrics.
- Share a whole playlist: inside a playlist tap Share and Ala Zoqi packs the playlist (name + the actual song files) into one .vgpl file you can send any way you like. The recipient taps Import on the Downloads page, picks the file, and gets the playlist recreated with its songs imported.
- Player tab, reorganised into six categories, each in one place: Videos, Songs, Playlists, Folders, Artists and Albums. Videos shows your videos in a random order. Folders is the topic classification: the app sorts videos and songs into topic folders itself (keywords in Settings > Topic words). Artists and Albums group each artist's and album's songs from saved tags. Playlists show as cards with cover art and a preview of two songs, and a big Add new card makes a playlist.
- Richer playback notification: media-style notification with cover art, live progress (a seek bar on newer Android, a running elapsed clock on older), and previous, play/pause, next and stop controls, colorized with the app accent as far as Android allows. Uses the AndroidX media library for the media session.
- Mini-player: when a song (or audio-only video) keeps playing after you close the player, a glass bar at the bottom of the Player tab shows cover, title and artist, with shuffle, play/pause and stop; tapping it reopens the full player at the same position. Playback controls (previous/next, shuffle, repeat) are unchanged.

## v1.5.6
- Fix: two unescaped apostrophes in the English Help text broke the resource compile of v1.5.5.

## v1.5.5
- Captions for every downloaded video: VidGrab now remembers each download's link (and site), and the CC button in the player can fetch missing captions later from that link (internet needed once per video). Arabic videos get Arabic captions at once, English videos ask English or Arabic, other languages get a chooser. Translation happens on the phone.
- New downloads save the video's own captions automatically when the site has them (Settings > Subtitles > Captions with every download, on by default), riding on the same download run so downloads are not slowed.
- Offline translation languages: a glass popup on the first launch after the update asks which languages to keep on the phone (about 30 MB each, downloaded once, cannot be shipped inside the app), and Settings > Subtitles shows what is downloaded and offers the same picker. Translation then works without the internet.
- New offline dictionary (Arabic including Egyptian, and English): Settings > Dictionary or CC > Dictionary in the player. Word data: Wiktionary via Kaikki.org and WikDict (CC BY-SA); it looks up words, it does not translate sentences.

## v1.5.4
- New Player tab (six tabs now): Audio, Video, Shorts, Artists, Albums, Topics, Playlists and Favorites. Artists, albums, topics and playlists open to show their files. The Downloads tab is a plain list again: type chips, search, sort, Trash and selection. The topic keyword editor is at the end of Settings as "Topic words".
- Help page restyled in the glass look and now covers every feature, including the Player tab.
- Captions: the .srt saved next to a video is loaded by the player and shown by itself, and a CC button switches language or turns it off. A short message after download says if subtitles were saved or why not.
- Captions on demand: CC > Captions in another language translates the saved captions on the phone (ML Kit, about 30 MB of language data once, then offline) into a language chosen each time, saves them next to the video and shows them. Speech-to-text is not included.
- Shorter file names for new downloads (no hashtags, emojis or subscribe lines, about 50 characters).
- Download notification redesigned: VidGrab colour and icon, progress bar with percent, size, speed and time left.
- Remaining old-style dialogs and menus (accent colour, icon picker, Settings choice lists, playlist picker, support list, welcome, speed test result, sort menu) now use the glass look.
- The Made by Ahmed page now shows Rabt (the phone-to-PC link app) with its real icon and a short English and Arabic description.

## v1.5.3
- "What's new" popup: after an update, the first time the app opens it lists what was added in that version (English and Arabic, glass look, shown once per version).
- Fix: the Nearby code dialogs no longer fail to compile (setTextColor on a View).

## v1.5.2
- Subtitles: when the video is saved without subtitles, the app first reads the chosen subtitle directly (one short request, converted to .srt), and only then runs the slower second pass. A rate limit is reported at once instead of after a long wait.
- Downloads: the selection bar is now a solid dark panel with gold buttons, clearly different from the top bar.
- Player: Previous and Next video buttons (videos opened from the Files list).
- Player: smaller buttons, thinner seek bar, and a narrow control bar in landscape.
- Player: press and hold the video to play at 2x; release returns to the previous speed (a small "2x" shows while held).
- Player: after a double-tap, further single taps keep skipping 10 s (YouTube style).
- Downloads: "Set as ringtone" on audio files (asks once for the Android "modify system settings" permission).
- Settings > App lock: optional lock with the phone fingerprint / screen lock, or your own PIN or password. It asks every time the app is opened again after leaving it, also on the player and share screens. Music keeps playing while the screen is locked. Switch it on or off inside the app.
- Downloads: long titles (Arabic, emojis, hashtags) no longer break the file name ("File name too long"): the title part is cut by bytes to 64 and every saved name is kept under 120 bytes.
- Dialogs: delete / trash / download / pairing confirmations use the glass look.
- Downloads: the background wake lock now lasts 4 hours instead of 1 (a download already ran in a foreground service).
- Settings > Downloads: choose the download folder with the system folder picker (default stays Downloads/VidGrab), how many downloads run at once (default 4 on Wi-Fi, 2 on mobile data), an optional speed limit, and a switch to allow downloads on mobile data (off means Wi-Fi only). New downloads wait in a queue when the limit is reached.
- Downloads: rename a file; mark favorites (Favorites filter); your own playlists (create, add, remove, play all); sort by Artist, Album or Topic with sections; a Shorts filter for short vertical videos; set a topic on a file by hand.
- Settings > Topics: the keywords that group downloads into topics, all editable.
- Settings > Protected vault: move files out of Downloads into a private vault opened with the app lock.
- WhatsApp statuses: see the statuses you viewed in WhatsApp and save them (needs picking WhatsApp's .Statuses folder once).
- Audio downloads now write artist and album tags into the file when the site provides them.

## v1.5.1
- Player: audio (a song, or a video in "Audio only") keeps playing when the app is off screen or the phone is locked, with a notification to play, pause or stop.
- Downloads: a selected item now shows a clear check mark.

## v1.5.0
- Player: the fullscreen button rotates to landscape with hidden system bars and back to portrait on exit.
- Player: one mode button cycles Repeat, In order, Shuffle, Play once (tied to the Player settings).
- Player: "Audio only" button turns the picture off and keeps the sound of the same file (no conversion).
- Downloads: long-press a file to select several, then Delete, Share or Select all. In the trash: Restore or Delete forever.
- Subtitles: the chooser is now a glass list opened from the Subtitles row (Download page and YouTube picker); the row shows the chosen value.
- Video player: double-tap the right side to skip forward 10 s, the left side to skip back 10 s, with a small animated indicator. Single tap still shows or hides the controls.

## v1.4.9
- Progress card shows friendly steps (Preparing, Downloading, Merging, Finishing) with an animated bar instead of raw yt-dlp text. Errors show a plain message, with the technical details behind a Copy details button.
- Subtitles: auto-generated captions are now kept as .srt, a failed subtitle step no longer drops the video, a second try fetches subtitles alone, and the app says "Subtitles saved: Arabic" or the reason it failed.
- The menu on each download row is a glass list with icons.

## v1.4.8
- "Made by Ahmed" page: Facebook and WhatsApp buttons next to GitHub.

## v1.4.7
- The quality picker opened from the YouTube tab is now a glass dialog with the Subtitles row. The link is read as soon as the picker opens, and the download reuses it.
- Quality rows on the Download page use frosted glass circles.
- Settings > Speed: "Run speed test" times each yt-dlp step and copies a report.

## v1.4.6
- Subtitles for video downloads: real subtitles, auto-generated captions and auto-translated subtitles, chosen per video, with defaults in Settings > Subtitles. Saved inside the video, as a separate `.srt`, or both.
- Faster start: a link is read once and the result is reused by the download. Optional experimental Fast YouTube mode in Settings > Speed (off by default).
- New README and this changelog, with design-preview images.

## v1.4.5
- Notification settings (progress, finished, update).
- Share the app: send the VidGrab app file to another phone.
- Faster download start (cache folder, parallel fragments).

## v1.4.3
- Fix: crash when opening Browse.
- Browse: Google search.
- Glass look for the bottom navigation circles.

## v1.4.2
- Five tabs: Download, Downloads, YouTube, Share, Settings.
- Share hub (Send, Receive).
- Glass icons.
- Windows in-app updater.

## v1.4.1
- Settings split into sub-pages.
- Glass UI, new home hero, Downloads tab.

## v1.3.1
- Fix: theme, color wheel and photo background now apply.
- Glass dialogs and animated progress.

## v1.3.0
- App icon choices, photo background, audio covers, lyrics, active downloads list.

## v1.2.3
- All-in-one update (see the commit history for details).

## v11 (Nov 28)
- Nearby send between Android phones (Bluetooth + Wi-Fi Direct, no shared Wi-Fi) with a 4-digit code on both screens.
- Same-Wi-Fi transfer kept as a fallback.
- Tag-triggered GitHub Actions release.

## v10 (Nov 27)
- New sand/taupe look, My Files, new browser page and player.

## v1.0.0 (Nov 25 to 27)
- Video downloads with yt-dlp, YouTube search, in-app browser with a basic ad blocker, file transfer on the local network, English and Arabic.

Between v11 and v1.2.3 there were CI and signing fixes (build memory, stable signing key, skipping a removed tools package).
