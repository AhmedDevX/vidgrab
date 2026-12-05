"""Pairing QR text: build/parse, rejection of bad input, a real QR image read back by OpenCV."""
import pytest

import vidgrab_pairing as pairing

FP = "ab" * 32


def test_roundtrip():
    text = pairing.build_pairing(["192.168.1.5", "10.0.0.7"], 40123, FP, "VidGrab-x y", "dev-1")
    link = pairing.parse_pairing(text)
    assert link == {"hosts": ["192.168.1.5", "10.0.0.7"], "port": 40123, "fp": FP, "name": "VidGrab-x y", "id": "dev-1"}


@pytest.mark.parametrize("bad", [
    "", "http://x", "vidgrab://connect?h=&p=1&fp=" + FP,
    "vidgrab://connect?h=999.1.1.1&p=1&fp=" + FP,
    "vidgrab://connect?h=1.2.3.4&p=0&fp=" + FP,
    "vidgrab://connect?h=1.2.3.4&p=70000&fp=" + FP,
    "vidgrab://connect?h=1.2.3.4&p=5&fp=abc",
    "vidgrab://connect?h=1.2.3.4&p=x&fp=" + FP,
])
def test_rejects_bad(bad):
    assert pairing.parse_pairing(bad) is None


def test_old_code_without_id_gets_stable_id():
    link = pairing.parse_pairing(f"vidgrab://connect?h=1.2.3.4&p=5&fp={FP}&n=Old")
    assert link["id"] == "qr-" + FP[:16]


def test_lan_ips_no_loopback():
    ips = pairing.lan_ips("127.0.0.1")
    assert "127.0.0.1" not in ips and not any(i.startswith("169.254.") for i in ips)


def test_qr_image_read_back():
    cv2 = pytest.importorskip("cv2")
    qrcode = pytest.importorskip("qrcode")
    import numpy as np
    import vidgrab_scan as scan
    text = pairing.build_pairing(["192.168.1.5"], 40123, FP, "Phone", "dev-1")
    img = qrcode.make(text).convert("RGB")
    frame = cv2.cvtColor(np.array(img), cv2.COLOR_RGB2BGR)
    frame = cv2.resize(frame, None, fx=1.5, fy=1.5)
    assert scan.decode_frame(frame) == text
