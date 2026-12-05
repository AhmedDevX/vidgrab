"""Reads a pairing QR code from the webcam (OpenCV's own QR detector). The camera and OpenCV are imported only
when scanning starts, so the rest of the app runs without them."""

from __future__ import annotations

import threading
import time
from typing import Callable, Optional

import vidgrab_pairing as pairing


def decode_frame(frame, detector=None) -> Optional[str]:
    """The pairing text found in one camera frame (a numpy BGR image), or None."""
    import cv2
    det = detector or cv2.QRCodeDetector()
    text, _points, _ = det.detectAndDecode(frame)
    if text and pairing.parse_pairing(text):
        return text
    return None


def scan_loop(stop: threading.Event, on_frame: Callable, on_found: Callable[[str], None],
              on_error: Callable[[str], None], camera_index: int = 0) -> None:
    """Runs until a valid code is read or [stop] is set. on_frame gets an RGB numpy image for the preview."""
    try:
        import cv2
    except ImportError:
        on_error("opencv")
        return
    import sys
    cap = cv2.VideoCapture(camera_index, cv2.CAP_DSHOW) if sys.platform == "win32" else cv2.VideoCapture(camera_index)
    if not cap.isOpened():
        on_error("camera")
        return
    det = cv2.QRCodeDetector()
    last = 0.0
    try:
        while not stop.is_set():
            ok, frame = cap.read()
            if not ok:
                time.sleep(0.05)
                continue
            try:
                on_frame(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
            except Exception:
                pass
            now = time.monotonic()
            if now - last >= 0.2:
                last = now
                text = decode_frame(frame, det)
                if text:
                    on_found(text)
                    return
    finally:
        cap.release()
