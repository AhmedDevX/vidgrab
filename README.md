# VidGrab

Free, open-source, ad-free video downloader and local file sender for **Android** (the main app) and **Windows**.

Latest changes are in [CHANGELOG.md](CHANGELOG.md).

## What it does

- **Download videos and audio.** Paste a link or share it to VidGrab, pick a quality (Best, 1080p, 720p, 480p, 360p, MP3 or M4A audio) and download with live progress. Powered by [yt-dlp](https://github.com/yt-dlp/yt-dlp), which supports [hundreds of sites](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md).
- **Subtitles for videos (Android).** After a link is checked, VidGrab lists the subtitle languages the video has: real subtitles, auto-generated captions, and YouTube's auto-translation into other languages. You can choose one per video, or let VidGrab pick: if the video is not in your default language it selects subtitles in that language (Arabic by default); if it already is, none are selected. Subtitles can be saved inside the video, as a separate `.srt` file, or both (Settings > Subtitles). See the limits below.
- **Downloads tab.** Everything you saved, with filters, search, sort, a trash with restore, covers for audio, and an in-app audio and video player (speed, loop, auto-play next).
- **YouTube tab.** Opens the normal YouTube site inside the app, with download buttons on videos.
- **Browse.** A button on the Download page opens an in-app browser with a "Download this page" button and a basic ad blocker.
- **Share tab.** Send files to nearby devices, receive files, and share the VidGrab app file itself with a friend.
- **Settings.** Sub-pages for Theme (Light, Dark, Glass, color wheel and photo background), Language (English or Arabic with full RTL), App icon (7 choices), Clipboard auto-paste, Player, Notifications, Subtitles, Speed, Help and FAQ.
- **In-app updates.** VidGrab checks this repository's latest GitHub release and offers an Update button (Android and Windows). On Android you may be asked once to allow VidGrab to install apps.
- **Send files between devices.** Android phones find each other over Bluetooth and move the file over Wi-Fi Direct (Google Nearby Connections), with a 4-digit code on both screens. On the same Wi-Fi (Android and Windows) devices find each other automatically and the file moves over an authenticated, encrypted (TLS) connection after a fingerprint comparison. An optional browser link + QR fallback exists for devices without the app, clearly marked unencrypted.

## Screenshots

> **Design previews, not real screenshots.** These images were drawn from the layouts, colors and texts in the code to show the structure of each screen. They are not captures from a phone, spacing and icons are simplified, and the sample items are made up. Real screenshots will replace them.

| Download (home) | Downloads | YouTube |
|---|---|---|
| <img src="docs/screenshots/download-home.png" width="240" alt="Design preview: Download page"> | <img src="docs/screenshots/downloads.png" width="240" alt="Design preview: Downloads page"> | <img src="docs/screenshots/youtube.png" width="240" alt="Design preview: YouTube page"> |

| Share | Settings | Audio player |
|---|---|---|
| <img src="docs/screenshots/share.png" width="240" alt="Design preview: Share page"> | <img src="docs/screenshots/settings.png" width="240" alt="Design preview: Settings page"> | <img src="docs/screenshots/audio-player.png" width="240" alt="Design preview: Audio player"> |

| Update dialog |
|---|
| <img src="docs/screenshots/update-dialog.png" width="240" alt="Design preview: Update dialog"> |

## Install (Android)

1. Open the [Releases page](https://github.com/AhmedDevX/vidgrab/releases) and download the latest `VidGrab-<version>-phone-64bit.apk` (almost every modern phone). Use `phone-32bit` only on old 32-bit phones.
2. Open the file and allow installing from this source when Android asks. Android 10 or newer is required.
3. Share any video link to VidGrab, or open the app and paste one.

The APKs are signed with the release keystore, and a build that is going to be published refuses to run without it (see below). Updates install over the old version only when both were signed with the same key, which is why a debug-signed APK is never published: the debug key is public, so anyone could sign a modified build that installs over the real one as an update.

## Honest scope (read this)

- Site coverage = yt-dlp's coverage. It is large and growing, but no downloader supports *every* video on *every* site. Some sites block downloads or change often; updating the engine (in-app button / `pip install -U yt-dlp`) fixes most breakage.
- **DRM-protected content (paid streaming services, encrypted video) is not supported and will not be added.**
- **Android-to-Android transfer works without a shared network** (Nearby Connections: Bluetooth to find the phone, Wi-Fi Direct for the bytes). It needs Google Play services on both phones, so phones without it (some Huawei) and iPhones are out. **Phone-to-Windows transfer still needs the same Wi-Fi network** (a phone hotspot works as a manual fallback). First trust between two devices is the full-fingerprint comparison on both screens - it is only as strong as actually comparing it. The protocol has not been independently audited; see [docs/PROTOCOL.md](docs/PROTOCOL.md).
- The optional **browser fallback is plain HTTP on the local network: it is not encrypted**. The link contains a random session token and sharing stops after 10 minutes or when you stop it, but treat the link like a key.
- The Android **ad blocker is basic**: it blocks known ad hosts and pop-ups opened without a tap. It will miss ads served from the same host as the content, and in-page or video ads. Some sites' downloads (blob: or script-made links) do not work in the in-app browser.
- You are responsible for having the right to download and keep the content you save. VidGrab does not check this for you.
- Download speed depends on the source site and your connection; no fixed speed is promised.

## Subtitles: how it works and the limits

- Subtitles are requested from yt-dlp, which lists what the video has. What is available depends on the video.
- "Auto-translated" uses YouTube's own machine translation. It is often rough.
- Saved inside the video: MP4 and MKV can hold them. WebM cannot, so for WebM the `.srt` file is kept next to the video instead.
- A separate `.srt` is saved next to the video in Downloads/VidGrab. Most players pick it up when the names match. The `.srt` files are hidden from the VidGrab file list, and deleting the video in VidGrab does not delete its `.srt`.
- YouTube sometimes refuses subtitle requests. The video still downloads, and VidGrab shows a note that no subtitles could be saved.
- Subtitles are for single videos, not playlists, and not for audio-only downloads.

## Startup speed

The first step of a YouTube download (a JavaScript challenge solved by yt-dlp) can take tens of seconds on some phones. VidGrab reads a link once and reuses that result for the download that follows (for a few hours). Settings > Speed has an experimental **Fast YouTube mode** that uses a different player client to skip that step. It is off by default, may offer fewer qualities, and does not work for every video. If it fails, VidGrab retries the normal way.

## Devices can't see each other?

Many routers block devices on the same Wi-Fi from talking to each other ("AP isolation" / "client isolation"). Fix it in the router admin page (usually `192.168.1.1`, credentials on the router sticker): wireless/WLAN settings → disable **AP/Client Isolation** → save. Don't use a Guest network - it always isolates. If you can't change the router, turn on the phone's hotspot, connect the other device to it, and transfer over that.

## Repository layout

```
vidgrab/
├── android/     Kotlin Android app (share target, downloader, native transfer)
├── windows/     Python desktop app (downloader + native transfer, PySide6/Qt UI)
├── docs/        Build, extend and protocol docs
└── LICENSE      GPL-3.0
```

## Build

### Android

Requirements: Android Studio (Hedgehog or newer), Android SDK 34, JDK 17. Android 10+ (API 29) to run.

```bash
cd android
./gradlew assembleDebug      # APKs under app/build/outputs/apk/debug/
```

The download engine is the [JunkFood02 fork of youtubedl-android](https://github.com/JunkFood02/youtubedl-android) `0.18.1` from Maven Central. It bundles Python, ffmpeg and QuickJS. The in-app **Update download engine** button refreshes yt-dlp itself.

### Windows

Requirements: Python 3.10+ (tick "Add python.exe to PATH"). Double-click `windows/run_windows.bat`, or:

```bash
cd windows
py -m pip install -r requirements.txt
py vidgrab_app.py
```

Standalone exe: `cd windows && build_exe.bat` (output `dist/VidGrab.exe`).

### Tests

```bash
cd windows
python -m pytest test_core.py test_share.py
```

### Releases (GitHub Actions)

Pushing a version tag builds everything and creates a GitHub Release (`.github/workflows/build.yml`):

```bash
git tag v1.4.6
git push origin v1.4.6
```

Assets: `VidGrab-<tag>-phone-64bit.apk`, `VidGrab-<tag>-phone-32bit.apk`, `VidGrab-<tag>-windows.zip`, license notices and the ffmpeg source archives. You can also run **Actions > Build binaries > Run workflow** by hand.

**Release signing.** With four repository secrets (`VIDGRAB_KEYSTORE_BASE64`, `VIDGRAB_KEYSTORE_PASSWORD`, `VIDGRAB_KEY_ALIAS`, `VIDGRAB_KEY_PASSWORD`) the APKs are signed with your own key, so new versions install over old ones. Without them CI stops with an error rather than publishing a debug-signed APK, and a local build still falls back to the debug key for testing (a build asked for a release-signed APK with `-PvidgrabRequireReleaseKey=true` fails instead, which is what CI passes). Keep your `.jks` backed up and never commit it. Create one with `keytool -genkeypair -v -keystore vidgrab-release.jks -alias vidgrab -keyalg RSA -keysize 4096 -validity 10000`.

## Roadmap (not built yet)

- Windows share-menu integration
- QR-code camera scanning for first trust
- Streaming sender (today the sender buffers the file in memory)
- Download queue, pause/resume, per-site settings
- Real screenshots

## License

GPL-3.0, see [LICENSE](LICENSE). The Android app links against youtubedl-android (GPL-3.0), which requires the whole app to be GPL-compatible. Credits and dependency licenses: [docs/CREDITS.md](docs/CREDITS.md). Use VidGrab only for content you have the right to download.

---

## تشغيل سريع (بالعربي)

**على ويندوز:**
1. ثبّت Python 3.10 أو أحدث من python.org، **ومهم: علّم على "Add python.exe to PATH" أثناء التثبيت** (أو ثبّت "Python 3.12" من متجر Microsoft).
2. دوس دبل-كليك على **`run_windows.bat`** جوه فولدر `windows`، وهو هيثبّت المطلوب ويفتح البرنامج.
3. لو ظهرلك 'pip is not recognized' أو 'py is not recognized': يبقى بايثون اتثبّت من غير PATH أو مش متثبّت أصلًا، أعد تثبيته وعلّم على خانة PATH، أو استخدم نسخة متجر Microsoft.
4. لو عايز ملف exe شغّال لوحده: شغّل `build_exe.bat` وهتلاقي `VidGrab.exe` في فولدر `dist`.

**على أندرويد:**
1. ثبّت Android Studio، افتح فولدر `android`، واستنى أول مزامنة.
2. وصّل موبايلك (Android 10 أو أحدث) وفعّل وضع المطوّر وUSB debugging، ودوس Run. أو نفّذ `./gradlew assembleDebug` وهتلاقي الـAPK في `app/build/outputs/apk/debug/`.
3. بعد التثبيت: دوس Share على أي فيديو في أي تطبيق واختار **VidGrab**، اختار الجودة، ونزّل.

**إرسال ملفات لأي جهاز:**
- من التطبيق (موبايل أو كمبيوتر): "Send files" ← اختار الملفات ← "Start sharing" ← هيطلعلك QR ولينك.
- على الجهاز التاني (نفس الواي فاي): افتح اللينك أو امسح الـQR في المتصفح العادي وحمّل. من غير أي برامج على الجهاز المستقبِل.
- اللينك شغال 10 دقايق بس أو لحد ما توقف المشاركة، وأي حد على نفس الشبكة معاه اللينك يقدر يحمّل الملفات دي وقتها، فاعتبر اللينك زي المفتاح.

**الأجهزة مش شايفة بعضها على الواي فاي؟**
- رواتر كتير بتعزل الأجهزة عن بعضها (خاصية AP/Client Isolation). من صفحة إعدادات الراوتر (غالباً `192.168.1.1` وبيانات الدخول على الاستيكر تحت الراوتر): إعدادات الواي فاي ← شيل تفعيل **AP/Client Isolation** ← احفظ. ومتستخدمش شبكة الضيوف (Guest) لأنها معزولة دايماً.
- لو مش قادر تغيّر إعدادات الراوتر: شغّل هوتسبوت الموبايل ووصّل الجهاز التاني عليه وانقل من خلاله.

**نسخ جاهزة للتحميل (بناء على جيت هاب):**
1. ارفع المشروع على حسابك في جيت هاب.
2. من صفحة المشروع افتح تبويب **Actions** ← **Build binaries** ← **Run workflow**.
3. لما البناء يخلص، حمّل الـartifacts: **VidGrab.exe** (شغّال من غير بايثون)، و**ملفات APK لأندرويد**، وملف `VidGrab-NOTICES.zip` (إشعارات التراخيص)، ومصدر ffmpeg المرافق للبرامج.
مفيش نشر تلقائي. لو عايز لينكات تحميل عامة، اعمل Release بنفسك (**Releases** ← **Draft a new release**) وارفع عليه الملفات دي بعد ما تتأكد منها.
- للموبايل نزّل ملف **arm64-v8a** (أغلب الموبايلات الحديثة). نسخة أندرويد دي نسخة تجريبية (debug) للتجربة الشخصية، وأندرويد هيسألك تسمح بالتثبيت من مصادر غير معروفة.
