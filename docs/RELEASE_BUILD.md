# Release build: shrinking and certificate check

## R8 shrink (release builds only)
`android/app/build.gradle.kts` turns on R8 shrink + rename and resource shrinking for the release build type. The rules that keep what is used by name are in `android/app/proguard-rules.pro`. Debug builds are not shrunk. CI builds the Release variant only when the signing secrets exist; without them it builds Debug.
If a release build fails in R8 or the app crashes only in the release build, send the error (or `missing_rules.txt` from the build output). To switch it off quickly, set `isMinifyEnabled = false` in `build.gradle.kts`.
Always install and try the first release-key build on a phone (download, play, nearby sharing, translation, update) before giving it to others. The size saving is mostly in code and resources; the big native libraries are not shrunk.

## Certificate check
At start the app compares its signing certificate with a SHA-256 fingerprint built in at build time. A copy signed with another certificate shows a notice and closes. It is OFF until you set the fingerprint:
1. Get it: `keytool -list -v -keystore vidgrab-release.jks -alias vidgrab` (the SHA-256 line), or from a released APK: `apksigner verify --print-certs VidGrab-<version>-phone-64bit.apk`.
2. GitHub repository > Settings > Secrets and variables > Actions > Variables > New repository variable `VIDGRAB_CERT_SHA256` with that value. Colons are fine. Several values can be comma-separated, for a future key change. It is not a secret.
3. CI passes it as `-PvidgrabCertSha256=...`. Local builds without it have the check off.
It never closes the app when the fingerprint is empty, in debug builds, or when the certificate cannot be read. It only guards the main screen and is a deterrent, not a hard protection. Check the fingerprint against your real keystore first: a wrong value would close every copy of that build.
