# Delta (small) updates

Since v1.5.34 the app can update by downloading a small delta file instead of the whole APK.

## How it works
1. The updater reads the latest GitHub release. If it has an asset named `delta-from-<installed version>-phone-64bit.vgd` (`-phone-32bit.vgd` on 32-bit phones), it downloads that.
2. It rebuilds the new APK from the APK already installed on the phone (bspatch, done in `DeltaPatch.kt`).
3. Before and after, it checks SHA-256: the installed APK must be exactly the old release APK, and the result must be exactly the new release APK. Any mismatch, error, missing file or split-APK install means it downloads the full APK like before.
4. Android's install screen then opens as usual. The result is byte-identical to the released APK, so the signature is the release signature.

A delta only exists for versions you make one for. The first version that has this feature (1.5.34) is still a full download; deltas help from the update after it.

## Making deltas for a release (laptop)
One time: `pip install bsdiff4` and install the GitHub CLI, then `gh auth login`.

After the tag build finished and the release has its two APKs:

    python3 tools/release_deltas.py v1.5.35 v1.5.34 v1.5.33

That downloads the new APKs and each old release's APKs, makes `delta-from-1.5.34-phone-64bit.vgd` and so on, and uploads them to the v1.5.35 release. Add `--no-upload` to only save them in a `deltas` folder. One delta for one pair by hand:

    python3 tools/make_delta.py OLD.apk NEW.apk delta-from-1.5.34-phone-64bit.vgd

Upload the file on the release page yourself if you do it by hand. The name must match exactly: `delta-from-<old versionName without v>-phone-64bit.vgd` or `-phone-32bit.vgd`.

## Cautions
- Never replace or rebuild the APK of a release after deltas were made from or to it. The hashes would not match and phones would silently use the full APK.
- If phones installed the APK in some other way (Play, a split bundle, re-signed by a transfer app), the base hash will not match and they use the full APK. That is safe, just not small.
- A delta can be large when two versions differ a lot (for example when native libraries change).
- Do not make deltas from the old version if the signing key changed; install over the old version would fail anyway.

## الخطوات بالعربي
1. ثبّت مرة واحدة: `pip install bsdiff4` وأداة `gh` وسجّل دخول `gh auth login`.
2. بعد ما الـ Release الجديد يتبني وفيه الـ APK بتوع 64 و32 بت: `python3 tools/release_deltas.py v1.5.35 v1.5.34 v1.5.33` (التاج الجديد وبعده الإصدارات القديمة اللي عايز تعملها ملف فرق).
3. السكريبت بينزّل الـ APK ويعمل ملفات `delta-from-...vgd` ويرفعها على الـ Release لوحده.
4. ممنوع تبدل أو تعيد بناء APK لإصدار بعد ما تعمل منه ملفات فرق. لو أي حاجة مش مطابقة التطبيق بينزل الـ APK الكامل لوحده.
