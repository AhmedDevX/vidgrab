#!/usr/bin/env python3
"""Make a WAGHA delta file (.vgd) that turns OLD.apk into NEW.apk.

Usage: python3 tools/make_delta.py OLD.apk NEW.apk OUT.vgd
Needs: pip install bsdiff4   (or the `bsdiff` command: brew install bsdiff / apt install bsdiff)
"""
import bz2, hashlib, os, struct, subprocess, sys, tempfile, zlib


def offtin(b):
    v = struct.unpack("<Q", b)[0]
    neg = v >> 63
    v &= (1 << 63) - 1
    return -v if neg else v


def bsdiff40(old, new, old_path, new_path):
    try:
        import bsdiff4
        return bsdiff4.diff(old, new)
    except ImportError:
        with tempfile.TemporaryDirectory() as t:
            p = os.path.join(t, "p")
            subprocess.check_call(["bsdiff", old_path, new_path, p])
            return open(p, "rb").read()


def make(old_path, new_path, out_path):
    old = open(old_path, "rb").read()
    new = open(new_path, "rb").read()
    raw = bsdiff40(old, new, old_path, new_path)
    if raw[:8] != b"BSDIFF40":
        sys.exit("unexpected bsdiff output")
    clen, dlen, nsize = offtin(raw[8:16]), offtin(raw[16:24]), offtin(raw[24:32])
    if nsize != len(new):
        sys.exit("size mismatch in bsdiff output")
    body = raw[32:]
    ctrl_raw = bz2.decompress(body[:clen])
    diff = bz2.decompress(body[clen:clen + dlen])
    extra = bz2.decompress(body[clen + dlen:])
    # Control triples: big-endian signed 64-bit, easy to read on the phone.
    ctrl = b"".join(struct.pack(">qqq", offtin(ctrl_raw[i:i + 8]), offtin(ctrl_raw[i + 8:i + 16]), offtin(ctrl_raw[i + 16:i + 24]))
                    for i in range(0, len(ctrl_raw), 24))
    secs = [zlib.compress(s, 9) for s in (ctrl, diff, extra)]
    head = (b"VGD1" + struct.pack(">q", len(old)) + hashlib.sha256(old).digest()
            + struct.pack(">q", len(new)) + hashlib.sha256(new).digest()
            + struct.pack(">qqq", *[len(s) for s in secs]))
    with open(out_path, "wb") as f:
        f.write(head)
        for s in secs:
            f.write(s)
    print("%s: %d bytes (new APK %d bytes, %.1f%%)" % (out_path, os.path.getsize(out_path), len(new), 100.0 * os.path.getsize(out_path) / len(new)))


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    make(*sys.argv[1:])
