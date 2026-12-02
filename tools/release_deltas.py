#!/usr/bin/env python3
"""Make the delta files for a release and upload them to its GitHub release page.

Usage:  python3 tools/release_deltas.py NEW_TAG OLD_TAG [OLD_TAG ...] [--no-upload]
Example: python3 tools/release_deltas.py v1.5.35 v1.5.34 v1.5.33

Needs: the GitHub CLI `gh` signed in (gh auth login), and bsdiff4 (pip install bsdiff4).
Run it AFTER the release for NEW_TAG exists with its two APKs (phone-64bit.apk, phone-32bit.apk).
For every OLD_TAG it downloads that release's APK, builds delta-from-<old version>-phone-64bit.vgd (and 32bit)
and uploads them to NEW_TAG. The phone only uses a delta whose name matches its installed version, and only when
the installed APK is byte-identical to that release's APK; otherwise the app downloads the full APK as before.
Never re-upload or rebuild an APK of an old tag after deltas were made from it: the hashes would no longer match.
"""
import os, subprocess, sys, tempfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from make_delta import make

REPO = "AhmedDevX/vidgrab"
SUFFIXES = ["phone-64bit.apk", "phone-32bit.apk"]


def gh(*a):
    subprocess.check_call(["gh", *a])


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    upload = "--no-upload" not in sys.argv
    if len(args) < 2:
        sys.exit(__doc__)
    new_tag, olds = args[0], args[1:]
    out_files = []
    with tempfile.TemporaryDirectory() as t:
        newdir = os.path.join(t, "new")
        gh("release", "download", new_tag, "-R", REPO, "-D", newdir, *sum([["-p", "*" + s] for s in SUFFIXES], []))
        for old in olds:
            olddir = os.path.join(t, old)
            gh("release", "download", old, "-R", REPO, "-D", olddir, *sum([["-p", "*" + s] for s in SUFFIXES], []))
            for suf in SUFFIXES:
                n = [f for f in os.listdir(newdir) if f.endswith(suf)]
                o = [f for f in os.listdir(olddir) if f.endswith(suf)]
                if len(n) != 1 or len(o) != 1:
                    print("skip", old, suf, "(APK missing)")
                    continue
                name = "delta-from-%s-%s.vgd" % (old.lstrip("v"), suf[:-4])
                out = os.path.join(t, name)
                make(os.path.join(olddir, o[0]), os.path.join(newdir, n[0]), out)
                out_files.append(out)
        if upload and out_files:
            gh("release", "upload", new_tag, "-R", REPO, "--clobber", *out_files)
            print("uploaded", len(out_files), "delta files to", new_tag)
        elif out_files:
            keep = os.path.abspath("deltas"); os.makedirs(keep, exist_ok=True)
            for f in out_files:
                os.replace(f, os.path.join(keep, os.path.basename(f)))
            print("saved in", keep)


main()
