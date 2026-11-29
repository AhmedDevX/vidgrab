# Changelog

Short summaries of each version, taken from the repository history. Versions between v1.0 and v1.4.5 were pushed as the commit titles below.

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
