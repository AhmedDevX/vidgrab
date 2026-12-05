"""VidGrab desktop app (Qt / PySide6 UI).

Modern card-based UI over:
- vidgrab_core      (downloader, no GUI imports)
- vidgrab_share     (browser fallback sharing, off unless explicitly started)
- vidgrab_transfer  (native device-to-device transfer over verified TLS)
- vidgrab_i18n      (English / Arabic strings; Qt provides real Arabic
                     shaping and bidi, including right-to-left layout)

Run:  python vidgrab_qt.py
"""

from __future__ import annotations

import os
import subprocess
import sys
import threading
import time

from PySide6.QtCore import QObject, Qt, Signal, QSize, QTimer
from PySide6.QtGui import QColor, QFont, QIcon, QImage, QPixmap
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QDialog, QFileDialog, QFrame, QHBoxLayout,
    QLabel, QLineEdit, QListWidget, QListWidgetItem, QMainWindow, QMenu,
    QProgressBar, QPushButton, QRadioButton, QScrollArea, QVBoxLayout,
    QWidget, QButtonGroup, QStackedWidget,
)

import vidgrab_core as core
import vidgrab_pairing as pairing
import vidgrab_scan as scan
import vidgrab_share as share
import vidgrab_transfer as transfer
import vidgrab_update as updater
from vidgrab_version import VERSION
from vidgrab_i18n import I18N

DEFAULT_DOWNLOAD_DIR = os.path.join(os.path.expanduser("~"), "Downloads", "VidGrab")   # folder name kept so files stay put
DOWNLOAD_DIR = DEFAULT_DOWNLOAD_DIR   # the chosen folder (Settings), set at start-up
STORE_DIR = os.path.join(os.path.expanduser("~"), ".vidgrab")
SETTINGS_FILE = os.path.join(STORE_DIR, "settings.json")

ACCENT = "#D9BC90"

PALETTES = {
    "light": {
        "bg": "#FAF6EF", "card": "rgba(255,255,255,0.72)", "card_alt": "#EFE6D8",
        "text": "#2B221B", "subtext": "#7A6D62", "accent": "#8A6D4F",
        "accent_hover": "#755A3F", "on_accent": "#FFFFFF",
        "accent2": "#B98F6A",
        "border": "rgba(138,109,79,0.25)", "success": "#4F7A4B", "danger": "#A8473F",
        "entry": "rgba(255,255,255,0.85)", "glass_grad": ("#FAF6EF", "#EDE3D3"),
    },
    "dark": {
        "bg": "#14110F", "card": "rgba(255,255,255,0.07)", "card_alt": "#33292A",
        "text": "#F6EFE6", "subtext": "#BFB1A3", "accent": "#D9BC90",
        "accent_hover": "#E6CDA7", "on_accent": "#2A1F14",
        "accent2": "#B98F6A",
        "border": "rgba(255,255,255,0.16)", "success": "#8FA68A", "danger": "#C98A84",
        "entry": "rgba(0,0,0,0.28)", "glass_grad": ("#14110F", "#271F1A"),
    },
    "glass": {
        "bg": "#1A1315", "card": "rgba(255,255,255,0.10)", "card_alt": "#40323A",
        "text": "#F6EFE6", "subtext": "#D2C0BA", "accent": "#E0C3A8",
        "accent_hover": "#EBD3BC", "on_accent": "#2A1F18",
        "accent2": "#C9A0A0",
        "border": "rgba(230,205,189,0.30)", "success": "#9BB397", "danger": "#CF918B",
        "entry": "rgba(0,0,0,0.25)",
        # Layered gradient backdrop; no real blur.
        "glass_grad": ("#1A1315", "#3A2B2E"),
    },
}


def human_size(n: float) -> str:
    size = float(n)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if size < 1024 or unit == "TB":
            return f"{size:.0f} {unit}" if unit == "B" else f"{size:.1f} {unit}"
        size /= 1024
    return f"{size:.1f} TB"


def load_settings() -> dict:
    try:
        import json
        with open(SETTINGS_FILE, "r", encoding="utf-8") as fh:
            return json.load(fh)
    except Exception:
        return {}


def save_settings(theme: str, language: str, **extra) -> None:
    try:
        import json
        os.makedirs(STORE_DIR, exist_ok=True)
        data = load_settings()
        data.update({"theme": theme, "language": language})
        data.update(extra)
        with open(SETTINGS_FILE, "w", encoding="utf-8") as fh:
            json.dump(data, fh)
    except Exception:
        pass


def build_qss(p: dict) -> str:
    grad = p["glass_grad"]
    bg_rule = (
        f"background: qlineargradient(x1:0,y1:0,x2:1,y2:1, stop:0 {grad[0]}, stop:1 {grad[1]});"
        if grad else f"background: {p['bg']};"
    )
    return f"""
QMainWindow, QDialog {{ {bg_rule} }}
QWidget {{ color: {p['text']}; font-size: 14px; }}
QFrame#card {{
    background: {p['card']}; border: 1px solid {p['border']};
    border-radius: 22px;
}}
QFrame#rail {{
    background: {p['card']}; border: 1px solid {p['border']};
    border-radius: 26px;
}}
QLabel#wordmark {{ font-size: 24px; font-weight: 800; color: {p['text']}; }}
QLabel#wordmarkAccent {{ color: {p['accent']}; font-size: 24px; font-weight: 800; }}
QLabel#subtitle {{ color: {p['subtext']}; font-size: 12.5px; }}
QLabel#h1 {{ font-size: 17px; font-weight: 700; }}
QLabel#muted {{ color: {p['subtext']}; }}
QLabel#mono {{ font-family: 'Cascadia Mono', 'Noto Sans Mono', monospace; font-size: 13px; }}
QPushButton {{
    background: qlineargradient(x1:0,y1:0,x2:1,y2:0, stop:0 {p['accent']}, stop:1 {p['accent2']});
    color: {p['on_accent']};
    border: none; border-radius: 14px; padding: 9px 18px; font-weight: 600;
}}
QPushButton:hover {{ background: {p['accent_hover']}; }}
QPushButton#ghost {{
    background: {p['card']}; color: {p['text']};
    border: 1px solid {p['border']};
}}
QPushButton#ghost:hover {{ border-color: {p['accent']}; }}
QPushButton#ghost:checked {{
    background: {p['accent']}; color: {p['on_accent']}; border-color: {p['accent']};
}}
QPushButton#nav {{
    background: transparent; color: {p['subtext']}; text-align: center;
    border-radius: 12px; padding: 10px 6px; font-weight: 600;
}}
QPushButton#navActive {{
    background: qlineargradient(x1:0,y1:0,x2:1,y2:1, stop:0 {p['accent']}, stop:1 {p['accent2']}); color: {p['on_accent']};
    border-radius: 12px; padding: 10px 6px; font-weight: 700;
}}
QLineEdit {{
    background: {p['entry']}; color: {p['text']};
    border: 1px solid {p['border']}; border-radius: 14px; padding: 10px 14px;
}}
QLineEdit:focus {{ border-color: {p['accent']}; }}
QProgressBar {{
    background: {p['card_alt']}; border: none; border-radius: 5px; height: 10px;
}}
QProgressBar::chunk {{ background: {p['accent']}; border-radius: 5px; }}
QListWidget {{
    background: {p['entry']}; border: 1px solid {p['border']};
    border-radius: 12px; padding: 4px;
}}
QListWidget::item {{ background: {p['card']}; border: 1px solid {p['border']}; border-radius: 14px; padding: 12px; margin: 3px 2px; }}
QListWidget::item:selected {{ background: {p['accent']}; color: {p['on_accent']}; }}
QCheckBox {{ spacing: 8px; }}
QRadioButton {{ spacing: 10px; padding: 9px 12px; border: 1px solid {p['border']}; border-radius: 14px; background: {p['card']}; }}
QRadioButton:checked {{ border: 2px solid {p['accent']}; }}
QRadioButton::indicator {{
    width: 16px; height: 16px; border-radius: 9px;
    border: 2px solid {p['subtext']}; background: transparent;
}}
QRadioButton::indicator:checked {{
    border: 2px solid {p['accent']}; background: {p['accent']};
}}
QCheckBox::indicator {{
    width: 16px; height: 16px; border-radius: 4px;
    border: 2px solid {p['subtext']}; background: transparent;
}}
QCheckBox::indicator:checked {{
    border: 2px solid {p['accent']}; background: {p['accent']};
}}
QScrollArea {{ border: none; background: transparent; }}
QWidget#pageRoot {{ background: transparent; }}
QWidget#qt_scrollarea_viewport {{ background: transparent; }}
QScrollBar:vertical {{ background: transparent; width: 10px; margin: 2px; }}
QScrollBar::handle:vertical {{
    background: {p['card_alt']}; border-radius: 5px; min-height: 30px;
}}
QScrollBar::handle:vertical:hover {{ background: {p['accent']}; }}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{ height: 0; }}
QScrollBar:horizontal {{ background: transparent; height: 10px; margin: 2px; }}
QScrollBar::handle:horizontal {{
    background: {p['card_alt']}; border-radius: 5px; min-width: 30px;
}}
QScrollBar::handle:horizontal:hover {{ background: {p['accent']}; }}
QScrollBar::add-line:horizontal, QScrollBar::sub-line:horizontal {{ width: 0; }}
"""


def _fmt_transfer_progress(name: str, received: int, total: int,
                           started: float) -> str:
    """One progress line: percent, current speed and ETA, localized."""
    pct = int(received * 100 / max(total, 1))
    elapsed = max(time.monotonic() - started, 1e-3)
    bps = received / elapsed
    if bps >= 1_000_000:
        speed = I18N.t("speed_mbps", v=bps / 1_000_000)
    else:
        speed = I18N.t("speed_kbps", v=bps / 1_000)
    eta_s = int(max((total - received) / max(bps, 1), 0))
    eta = f"{eta_s // 60}:{eta_s % 60:02d}"
    return I18N.t("transfer_progress", name=name, pct=pct, speed=speed, eta=eta)


class Bridge(QObject):
    """Thread-safe channel from worker/HTTP threads into the Qt loop."""
    info = Signal(str)
    progress = Signal(float, str)
    downloadDone = Signal(str)
    downloadError = Signal(str)
    sendStatus = Signal(str)
    sendProgress = Signal(int)
    receiveStatus = Signal(str)
    offer = Signal(str, str, int, object)        # sender, filename, size, respond
    compareFp = Signal(str, str, object)         # device name, fingerprint, result-fn
    devices = Signal()
    searchDone = Signal(object)
    thumbReady = Signal(int, object, int)        # result row, image bytes, search token
    sizes = Signal(object)
    searchError = Signal(str)
    updateFound = Signal(object)
    updateProgress = Signal(int)
    updateReady = Signal(str)
    updateFailed = Signal(str)


class TransferUICallbacks(transfer.TransferUI):
    def __init__(self, bridge: Bridge):
        self.bridge = bridge
        self._last_file = None
        self._started = time.monotonic()

    def decide_offer(self, sender_name, filename, size, respond):
        self.bridge.offer.emit(sender_name, filename, size, respond)

    def progress(self, filename, received, total):
        if filename != self._last_file:
            self._last_file = filename
            self._started = time.monotonic()
        self.bridge.receiveStatus.emit(
            _fmt_transfer_progress(filename, received, total, self._started))

    def done(self, filename, saved_path):
        self.bridge.receiveStatus.emit(I18N.t("received_ok", name=filename))

    def failed(self, filename, reason):
        self.bridge.receiveStatus.emit(I18N.t("receive_failed", reason=reason))


class Card(QFrame):
    def __init__(self):
        super().__init__(objectName="card")
        self.lay = QVBoxLayout(self)
        self.lay.setContentsMargins(18, 16, 18, 16)
        self.lay.setSpacing(10)


class FingerprintDialog(QDialog):
    """First-trust dialog: compare the FULL fingerprint with the receiver's
    screen (or import from its QR). Nothing is sent before this passes."""

    def __init__(self, parent, device_name: str, fingerprint: str):
        super().__init__(parent)
        self.result = False
        p = PALETTES[parent.theme]
        self.setStyleSheet(parent.styleSheet())
        self.setWindowTitle(I18N.t("pairing_title"))
        lay = QVBoxLayout(self)
        lay.setContentsMargins(24, 22, 24, 22)
        lay.setSpacing(12)
        lbl = QLabel(I18N.t("pairing_instructions", device=device_name))
        lbl.setWordWrap(True)
        lbl.setAlignment(Qt.AlignCenter)
        lay.addWidget(lbl)
        fp = fingerprint.upper()
        mono = QLabel("\n".join("  ".join(fp[r * 32:(r + 1) * 32][i:i + 8]
                                        for i in range(0, 32, 8)) for r in range(2)))
        mono.setObjectName("mono")
        mono.setAlignment(Qt.AlignCenter)
        mono.setStyleSheet(f"color: {p['accent']};")
        mono.setTextInteractionFlags(Qt.TextSelectableByMouse)
        lay.addWidget(mono)
        row = QHBoxLayout()
        yes = QPushButton(I18N.t("code_matches"))
        yes.setStyleSheet(f"background: {p['success']}; color: white;")
        no = QPushButton(I18N.t("code_mismatch"))
        no.setStyleSheet(f"background: {p['danger']}; color: white;")
        yes.clicked.connect(lambda: self._done(True))
        no.clicked.connect(lambda: self._done(False))
        row.addWidget(yes)
        row.addWidget(no)
        lay.addLayout(row)

    def _done(self, ok: bool):
        self.result = ok
        self.accept()


class ScanDialog(QDialog):
    """Shows the webcam and closes with .payload set when a WAGHA pairing QR code is read."""
    frame = Signal(object)
    found = Signal(str)
    failed = Signal(str)

    def __init__(self, parent):
        super().__init__(parent)
        self.payload = ""
        self.setStyleSheet(parent.styleSheet())
        self.setWindowTitle(I18N.t("scan_title"))
        lay = QVBoxLayout(self)
        lay.setContentsMargins(20, 18, 20, 18)
        self.note = QLabel(I18N.t("scan_title"))
        self.note.setWordWrap(True)
        self.note.setAlignment(Qt.AlignCenter)
        lay.addWidget(self.note)
        self.view = QLabel()
        self.view.setMinimumSize(480, 360)
        self.view.setAlignment(Qt.AlignCenter)
        lay.addWidget(self.view)
        close = QPushButton(I18N.t("scan_close"))
        close.clicked.connect(self.reject)
        lay.addWidget(close, alignment=Qt.AlignHCenter)
        self._stop = threading.Event()
        self.frame.connect(self._on_frame)
        self.found.connect(self._on_found)
        self.failed.connect(self._on_failed)
        threading.Thread(target=scan.scan_loop, daemon=True, args=(
            self._stop, self.frame.emit, self.found.emit, self.failed.emit)).start()

    def _on_frame(self, rgb):
        try:
            h, w = rgb.shape[0], rgb.shape[1]
            img = QImage(rgb.data, w, h, 3 * w, QImage.Format_RGB888).copy()
            self.view.setPixmap(QPixmap.fromImage(img).scaled(
                self.view.size(), Qt.KeepAspectRatio, Qt.SmoothTransformation))
        except Exception:
            pass

    def _on_found(self, text):
        self.payload = text
        self._stop.set()
        self.accept()

    def _on_failed(self, why):
        self.note.setText(I18N.t("scan_no_opencv" if why == "opencv" else "scan_no_camera"))

    def done(self, r):
        self._stop.set()
        super().done(r)


class OfferDialog(QDialog):
    def __init__(self, parent, sender_name: str, filename: str, size: int):
        super().__init__(parent)
        self.result = False
        p = PALETTES[parent.theme]
        self.setStyleSheet(parent.styleSheet())
        self.setWindowTitle(I18N.t("incoming_title"))
        lay = QVBoxLayout(self)
        lay.setContentsMargins(24, 22, 24, 22)
        lay.setSpacing(12)
        lbl = QLabel(I18N.t("incoming_offer", sender=sender_name))
        lbl.setWordWrap(True)
        lbl.setAlignment(Qt.AlignCenter)
        lay.addWidget(lbl)
        # Filename is arbitrary sender-controlled text: isolate it on its
        # own LTR line so it cannot spoof surrounding RTL copy.
        file_lbl = QLabel(f"{filename}  ({human_size(size)})", objectName="mono")
        file_lbl.setLayoutDirection(Qt.LeftToRight)
        file_lbl.setAlignment(Qt.AlignCenter)
        file_lbl.setWordWrap(True)
        lay.addWidget(file_lbl)
        row = QHBoxLayout()
        yes = QPushButton(I18N.t("accept"))
        yes.setStyleSheet(f"background: {p['success']}; color: white;")
        no = QPushButton(I18N.t("decline"))
        no.setStyleSheet(f"background: {p['danger']}; color: white;")
        yes.clicked.connect(lambda: self._done(True))
        no.clicked.connect(lambda: self._done(False))
        row.addWidget(yes)
        row.addWidget(no)
        lay.addLayout(row)

    def _done(self, ok: bool):
        self.result = ok
        self.accept()


class UpdateDialog(QDialog):
    """Glass-style "update available" prompt. Update downloads the new Windows
    zip, checks it, then replaces the app files and restarts (or, if this copy
    cannot replace itself, shows the zip in Explorer)."""

    def __init__(self, parent, info: dict):
        super().__init__(parent)
        p = PALETTES[parent.theme]
        self.info = info
        self.setStyleSheet(parent.styleSheet() + (
            f"QDialog {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:1,"
            f"stop:0 {p['glass_grad'][0]}, stop:1 {p['glass_grad'][1]});"
            f" border: 1px solid {p['border']}; border-radius: 22px; }}"))
        self.setWindowTitle(I18N.t("upd_title"))
        self.setMinimumWidth(400)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(26, 24, 26, 22)
        lay.setSpacing(12)
        title = QLabel(I18N.t("upd_title"))
        title.setAlignment(Qt.AlignCenter)
        title.setStyleSheet(f"font-size: 20px; font-weight: 700; color: {p['accent']};")
        lay.addWidget(title)
        self.msg = QLabel(I18N.t("upd_body", new=info["tag"], cur=VERSION))
        self.msg.setWordWrap(True)
        self.msg.setAlignment(Qt.AlignCenter)
        lay.addWidget(self.msg)
        self.bar = QProgressBar()
        self.bar.setRange(0, 100)
        self.bar.setVisible(False)
        lay.addWidget(self.bar)
        row = QHBoxLayout()
        self.later = QPushButton(I18N.t("upd_later"))
        self.go = QPushButton(I18N.t("upd_now"))
        self.go.setStyleSheet(f"background: {p['accent']}; color: {p['on_accent']}; border-radius: 16px;")
        self.later.clicked.connect(self.reject)
        self.go.clicked.connect(self._start)
        row.addWidget(self.later)
        row.addWidget(self.go)
        lay.addLayout(row)

    def _start(self):
        self.go.setEnabled(False)
        self.later.setEnabled(False)
        self.bar.setVisible(True)
        self.msg.setText(I18N.t("upd_downloading", pct=0))
        bridge = self.parent().bridge
        asset = self.info["asset"]

        def work():
            try:
                path = updater.download(
                    asset, lambda got, total: bridge.updateProgress.emit(int(got * 100 / total) if total else 0))
                bridge.updateReady.emit(path)
            except Exception as e:
                bridge.updateFailed.emit(str(e))
        threading.Thread(target=work, daemon=True).start()

    def on_progress(self, pct: int):
        self.bar.setValue(pct)
        self.msg.setText(I18N.t("upd_downloading", pct=pct))

    def on_failed(self, err: str):
        self.msg.setText(I18N.t("upd_failed", error=err))
        self.bar.setVisible(False)
        self.later.setEnabled(True)


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        saved = load_settings()
        self.theme = saved.get("theme", "dark")
        global DOWNLOAD_DIR
        DOWNLOAD_DIR, self._dl_fallback = core.choose_download_dir(saved.get("download_dir"), DEFAULT_DOWNLOAD_DIR)
        self._saved_dl_dir = saved.get("download_dir") or ""
        self._search_token = 0
        I18N.set_language(saved.get("language") or I18N.detect_system_language())

        self.identity = transfer.Identity.load_or_create(STORE_DIR)
        self.pins = transfer.PinStore(os.path.join(STORE_DIR, "pins.json"))
        self.bridge = Bridge()
        self.session = None
        self.receiver = None
        self.discovery = None
        self._picked_files: list[str] = []
        self._devices: list = []
        self._qr_devices: list = []

        self.setWindowTitle("WAGHA")
        self.resize(860, 680)
        self._build()
        self._apply_theme()
        self._apply_language(first=True)
        self._wire_bridge()
        self._update_dialog = None
        self._wire_update()

    # ------------------------------------------------------------- update

    def _wire_update(self):
        self.bridge.updateFound.connect(self._show_update)
        self.bridge.updateProgress.connect(lambda v: self._update_dialog and self._update_dialog.on_progress(v))
        self.bridge.updateFailed.connect(lambda e: self._update_dialog and self._update_dialog.on_failed(e))
        self.bridge.updateReady.connect(self._update_ready)
        if os.environ.get("VIDGRAB_SHOT") or updater.parse_version(VERSION) is None:
            return          # screenshots and local "dev" runs never check
        def check():
            info = updater.check_latest(VERSION)
            if info:
                self.bridge.updateFound.emit(info)
        QTimer.singleShot(2500, lambda: threading.Thread(target=check, daemon=True).start())

    def _show_update(self, info):
        self._update_dialog = UpdateDialog(self, info)
        self._update_dialog.exec()
        self._update_dialog = None

    def _update_ready(self, path: str):
        dlg = self._update_dialog
        if dlg is None:
            return
        try:
            if updater.can_self_replace():
                updater.apply_update(path)
                dlg.msg.setText(I18N.t("upd_restart"))
                QTimer.singleShot(800, QApplication.instance().quit)
            else:
                updater.show_in_folder(path)
                dlg.msg.setText(I18N.t("upd_manual"))
                dlg.bar.setVisible(False)
                dlg.later.setEnabled(True)
        except Exception as e:
            dlg.on_failed(str(e))

    # ------------------------------------------------------------- build

    def _build(self):
        central = QWidget()
        self.setCentralWidget(central)
        root = QHBoxLayout(central)
        root.setContentsMargins(16, 16, 16, 16)
        root.setSpacing(14)

        # Left navigation rail with branding.
        rail = QFrame(objectName="rail")
        rail.setFixedWidth(190)
        rl = QVBoxLayout(rail)
        rl.setContentsMargins(14, 18, 14, 18)
        rl.setSpacing(8)
        wm = QHBoxLayout()
        self.wordmark = QLabel("WAGHA", objectName="wordmark")
        dot = QLabel(".", objectName="wordmarkAccent")
        wm.addWidget(self.wordmark)
        wm.addWidget(dot)
        wm.addStretch(1)
        rl.addLayout(wm)
        self.tagline = QLabel(objectName="subtitle")
        rl.addWidget(self.tagline)
        rl.addSpacing(14)
        self.nav_buttons = []
        self.nav_group = QButtonGroup(self)
        for i in range(5):
            b = QPushButton(objectName="nav")
            b.setCheckable(True)
            b.clicked.connect(lambda _=False, idx=i: self._nav(idx))
            self.nav_group.addButton(b, i)
            self.nav_buttons.append(b)
            rl.addWidget(b)
        rl.addStretch(1)
        root.addWidget(rail)

        # Pages.
        self.pages = QStackedWidget()
        root.addWidget(self.pages, 1)
        self.pages.addWidget(self._page_download())
        self.pages.addWidget(self._page_files())
        self.pages.addWidget(self._page_send())
        self.pages.addWidget(self._page_receive())
        self.pages.addWidget(self._page_settings())
        self._nav(0)

    def _page_download(self) -> QWidget:
        page = QScrollArea()
        page.setWidgetResizable(True)
        inner = QWidget(objectName="pageRoot")
        page.setWidget(inner)
        lay = QVBoxLayout(inner)
        lay.setContentsMargins(4, 4, 4, 4)
        lay.setSpacing(14)

        scard = Card()
        srow = QHBoxLayout()
        self.search_entry = QLineEdit()
        self.search_entry.returnPressed.connect(self.on_search)
        srow.addWidget(self.search_entry, 1)
        self.search_btn = QPushButton(objectName="ghost")
        self.search_btn.clicked.connect(self.on_search)
        srow.addWidget(self.search_btn)
        scard.lay.addLayout(srow)
        self.search_status = QLabel(objectName="muted")
        self.search_status.setWordWrap(True)
        scard.lay.addWidget(self.search_status)
        self.search_list = QListWidget()
        self.search_list.setMaximumHeight(330)
        self.search_list.setIconSize(QSize(112, 63))
        self.search_list.itemActivated.connect(self._on_search_pick)
        self.search_list.itemClicked.connect(self._on_search_pick)
        self.search_list.hide()
        scard.lay.addWidget(self.search_list)
        lay.addWidget(scard)
        self._search_results = []

        card = Card()
        self.url_entry = QLineEdit()
        self.url_entry.setLayoutDirection(Qt.LeftToRight)  # URLs stay LTR
        row = QHBoxLayout()
        row.addWidget(self.url_entry, 1)
        self.fetch_btn = QPushButton(objectName="ghost")
        self.fetch_btn.clicked.connect(self.on_fetch)
        row.addWidget(self.fetch_btn)
        card.lay.addLayout(row)
        self.clip_check = QCheckBox()
        self.clip_check.setChecked(bool(load_settings().get("autopaste", True)))
        self.clip_check.toggled.connect(
            lambda on: save_settings(self.theme, I18N.language, autopaste=bool(on)))
        card.lay.addWidget(self.clip_check)
        self.info_label = QLabel(objectName="muted")
        self.info_label.setWordWrap(True)
        card.lay.addWidget(self.info_label)
        lay.addWidget(card)

        qcard = Card()
        self.quality_group = QButtonGroup(self)
        self.quality_buttons = []
        for i, q in enumerate(core.QUALITY_OPTIONS):
            rb = QRadioButton(q["label"])
            self.quality_group.addButton(rb, i)
            qcard.lay.addWidget(rb)
            self.quality_buttons.append(rb)
        self.quality_buttons[0].setChecked(True)
        self._sizes = None
        self.size_note = QLabel(objectName="muted")
        self.size_note.setWordWrap(True)
        qcard.lay.addWidget(self.size_note)
        lay.addWidget(qcard)

        self.download_btn = QPushButton()
        self.download_btn.clicked.connect(self.on_download)
        lay.addWidget(self.download_btn, alignment=Qt.AlignHCenter)
        self.progress = QProgressBar()
        self.progress.setValue(0)
        self.progress.setTextVisible(False)
        lay.addWidget(self.progress)
        self.status_label = QLabel(objectName="muted")
        self.status_label.setWordWrap(True)
        lay.addWidget(self.status_label)
        self.open_btn = QPushButton(objectName="ghost")
        self.open_btn.clicked.connect(self._open_download_dir)
        lay.addWidget(self.open_btn, alignment=Qt.AlignHCenter)
        lay.addStretch(1)
        return page

    def _page_send(self) -> QWidget:
        page = QScrollArea()
        page.setWidgetResizable(True)
        inner = QWidget(objectName="pageRoot")
        page.setWidget(inner)
        lay = QVBoxLayout(inner)
        lay.setContentsMargins(4, 4, 4, 4)
        lay.setSpacing(14)

        card = Card()
        self.send_title = QLabel(objectName="h1")
        card.lay.addWidget(self.send_title)
        self.send_hint = QLabel(objectName="muted")
        self.send_hint.setWordWrap(True)
        card.lay.addWidget(self.send_hint)
        self.pick_btn = QPushButton(objectName="ghost")
        self.pick_btn.clicked.connect(self.on_pick_files)
        card.lay.addWidget(self.pick_btn)
        self.files_label = QLabel(objectName="muted")
        self.files_label.setWordWrap(True)
        card.lay.addWidget(self.files_label)
        devrow = QHBoxLayout()
        self.devices_hint = QLabel(objectName="muted")
        devrow.addWidget(self.devices_hint, 1)
        self.refresh_btn = QPushButton(objectName="ghost")
        self.refresh_btn.clicked.connect(self.on_refresh_devices)
        devrow.addWidget(self.refresh_btn)
        self.scan_btn = QPushButton(objectName="ghost")
        self.scan_btn.clicked.connect(self.on_scan_qr)
        devrow.addWidget(self.scan_btn)
        card.lay.addLayout(devrow)
        self.device_list = QListWidget()
        self.device_list.setMaximumHeight(150)
        card.lay.addWidget(self.device_list)
        self.pair_btn = QPushButton()
        self.pair_btn.clicked.connect(self.on_pair_and_send)
        card.lay.addWidget(self.pair_btn, alignment=Qt.AlignHCenter)
        self.send_progress = QProgressBar()
        self.send_progress.setValue(0)
        self.send_progress.setTextVisible(False)
        card.lay.addWidget(self.send_progress)
        self.send_status = QLabel(objectName="muted")
        self.send_status.setWordWrap(True)
        card.lay.addWidget(self.send_status)
        lay.addWidget(card)

        fb = Card()
        self.fb_title = QLabel(objectName="h1")
        fb.lay.addWidget(self.fb_title)
        self.share_btn = QPushButton(objectName="ghost")
        self.share_btn.clicked.connect(self.on_toggle_share)
        fb.lay.addWidget(self.share_btn, alignment=Qt.AlignHCenter)
        self.share_qr = QLabel()
        self.share_qr.setAlignment(Qt.AlignCenter)
        fb.lay.addWidget(self.share_qr)
        self.share_link = QLabel(objectName="muted")
        self.share_link.setWordWrap(True)
        self.share_link.setTextInteractionFlags(Qt.TextSelectableByMouse)
        fb.lay.addWidget(self.share_link)
        self.fb_warning = QLabel(objectName="muted")
        self.fb_warning.setWordWrap(True)
        fb.lay.addWidget(self.fb_warning)
        lay.addWidget(fb)
        lay.addStretch(1)
        return page

    def _page_receive(self) -> QWidget:
        page = QScrollArea()
        page.setWidgetResizable(True)
        inner = QWidget(objectName="pageRoot")
        page.setWidget(inner)
        lay = QVBoxLayout(inner)
        lay.setContentsMargins(4, 4, 4, 4)
        lay.setSpacing(14)

        card = Card()
        self.recv_title = QLabel(objectName="h1")
        card.lay.addWidget(self.recv_title)
        self.recv_btn = QPushButton()
        self.recv_btn.clicked.connect(self.on_toggle_receive)
        card.lay.addWidget(self.recv_btn, alignment=Qt.AlignHCenter)
        self.recv_status = QLabel(objectName="muted")
        self.recv_status.setWordWrap(True)
        card.lay.addWidget(self.recv_status)
        lay.addWidget(card)

        idcard = Card()
        self.id_title = QLabel(objectName="h1")
        idcard.lay.addWidget(self.id_title)
        self.id_hint = QLabel(objectName="muted")
        self.id_hint.setWordWrap(True)
        idcard.lay.addWidget(self.id_hint)
        fp = self.identity.fingerprint.upper()
        self.fp_label = QLabel("\n".join(
            "  ".join(fp[r * 32:(r + 1) * 32][i:i + 8] for i in range(0, 32, 8))
            for r in range(2)), objectName="mono")
        self.fp_label.setAlignment(Qt.AlignCenter)
        self.fp_label.setTextInteractionFlags(Qt.TextSelectableByMouse)
        idcard.lay.addWidget(self.fp_label)
        self.recv_qr = QLabel()
        self.recv_qr.setAlignment(Qt.AlignCenter)
        idcard.lay.addWidget(self.recv_qr)
        lay.addWidget(idcard)
        lay.addStretch(1)
        return page

    def _page_settings(self) -> QWidget:
        page = QWidget(objectName="pageRoot")
        lay = QVBoxLayout(page)
        lay.setContentsMargins(4, 4, 4, 4)
        lay.setSpacing(14)
        card = Card()
        self.theme_title = QLabel(objectName="h1")
        card.lay.addWidget(self.theme_title)
        self.theme_buttons = []
        trow = QHBoxLayout()
        for name in ("light", "dark", "glass"):
            b = QPushButton(objectName="ghost")
            b.setCheckable(True)
            b.clicked.connect(lambda _=False, n=name: self._set_theme(n))
            self.theme_buttons.append(b)
            trow.addWidget(b)
        card.lay.addLayout(trow)
        self.lang_title = QLabel(objectName="h1")
        card.lay.addWidget(self.lang_title)
        lrow = QHBoxLayout()
        self.lang_en = QPushButton("English", objectName="ghost")
        self.lang_en.setCheckable(True)
        self.lang_en.clicked.connect(lambda: self._set_language("en"))
        self.lang_ar = QPushButton("العربية", objectName="ghost")
        self.lang_ar.setCheckable(True)
        self.lang_ar.clicked.connect(lambda: self._set_language("ar"))
        lrow.addWidget(self.lang_en)
        lrow.addWidget(self.lang_ar)
        card.lay.addLayout(lrow)
        self.dl_path = QLabel(objectName="muted")
        self.dl_path.setWordWrap(True)
        self.dl_path.setTextInteractionFlags(Qt.TextSelectableByMouse)
        card.lay.addWidget(self.dl_path)
        self.dl_note = QLabel(objectName="muted")
        self.dl_note.setWordWrap(True)
        card.lay.addWidget(self.dl_note)
        drow = QHBoxLayout()
        self.dl_change = QPushButton(objectName="ghost")
        self.dl_change.clicked.connect(self._choose_download_dir)
        self.dl_reset = QPushButton(objectName="ghost")
        self.dl_reset.clicked.connect(self._reset_download_dir)
        drow.addWidget(self.dl_change)
        drow.addWidget(self.dl_reset)
        card.lay.addLayout(drow)
        lay.addWidget(card)
        lay.addStretch(1)
        return page

    # ------------------------------------------------------ theme / language

    def _apply_theme(self):
        self.setStyleSheet(build_qss(PALETTES[self.theme]))

    def _set_theme(self, name: str):
        self.theme = name
        save_settings(self.theme, I18N.language)
        self._apply_theme()
        self._retext()

    def _set_language(self, lang: str):
        I18N.set_language(lang)
        save_settings(self.theme, I18N.language)
        self._apply_language()

    def _apply_language(self, first: bool = False):
        QApplication.instance().setLayoutDirection(
            Qt.RightToLeft if I18N.rtl else Qt.LeftToRight)
        self.url_entry.setLayoutDirection(Qt.LeftToRight)
        self._retext()

    def _nav(self, idx: int):
        self.pages.setCurrentIndex(idx)
        if idx == 1 and hasattr(self, "files_list"):
            self._refresh_files()
        for i, btn in enumerate(self.nav_buttons):
            btn.setChecked(i == idx)
            btn.setObjectName("navActive" if i == idx else "nav")
            btn.style().unpolish(btn)
            btn.style().polish(btn)

    def _retext(self):
        p = PALETTES[self.theme]
        self.tagline.setText(
            "حمّل. شارك. تم." if I18N.rtl else "Download. Share. Done.")
        for btn, key in zip(self.nav_buttons,
                            ("tab_download", "tab_files", "tab_send", "tab_receive", "tab_settings")):
            btn.setText(I18N.t(key))
            btn.setObjectName("navActive" if btn.isChecked() else "nav")
        self.setMinimumSize(760, 640)
        self.url_entry.setPlaceholderText(I18N.t("url_placeholder"))
        self.search_entry.setPlaceholderText(I18N.t("search_placeholder"))
        self.search_btn.setText(I18N.t("search"))
        if not self._search_results:
            self.search_status.setText("")
        self.fetch_btn.setText(I18N.t("fetch_info"))
        for rb, q in zip(self.quality_buttons, core.QUALITY_OPTIONS):
            label = q["label"]
            if label == "Best quality":
                label = I18N.t("quality_best")
            elif label.startswith("Audio only"):
                label = I18N.t("quality_audio")
            rb.setText(label)
            rb._base_label = label
        self._apply_sizes()
        self.size_note.setText(I18N.t("size_note"))
        self.clip_check.setText(I18N.t("autopaste"))
        for b, key in zip(self.file_filter_btns, ("lib_all", "lib_video", "lib_audio", "lib_images", "lib_other")):
            b.setText(I18N.t(key))
        self.files_empty.setText(I18N.t("lib_empty_win"))
        self.files_note.setText(I18N.t("lib_open_note"))
        self.download_btn.setText(I18N.t("download"))
        self.open_btn.setText(I18N.t("open_folder"))
        self.send_title.setText(I18N.t("send_to_device"))
        self.send_hint.setText(I18N.t("send_to_device_hint"))
        self.pick_btn.setText(I18N.t("choose_files"))
        if not self._picked_files:
            self.files_label.setText(I18N.t("no_files"))
        self.refresh_btn.setText(I18N.t("refresh"))
        self.scan_btn.setText(I18N.t("scan_qr_btn"))
        if self.device_list.count() == 0:
            self.devices_hint.setText(I18N.t("no_devices"))
        self.pair_btn.setText(I18N.t("pair_and_send"))
        self.fb_title.setText(I18N.t("fallback_title"))
        self.share_btn.setText(I18N.t(
            "fallback_stop" if self.session else "fallback_start"))
        self.fb_warning.setText(I18N.t("fallback_warning"))
        self.recv_title.setText(I18N.t("receive_title"))
        self.recv_btn.setText(I18N.t(
            "receive_stop" if self.receiver else "receive_start"))
        self.id_title.setText(I18N.t("pairing_title"))
        self.id_hint.setText(I18N.t("identity_hint"))
        self.theme_title.setText(I18N.t("theme"))
        for b, name in zip(self.theme_buttons, ("light", "dark", "glass")):
            b.setText(I18N.t(f"theme_{name}"))
            b.setChecked(name == self.theme)
        self.lang_title.setText(I18N.t("language"))
        self.lang_en.setChecked(not I18N.rtl)
        self.lang_ar.setChecked(I18N.rtl)
        self.dl_path.setText(I18N.t("downloads_to", path=DOWNLOAD_DIR))
        self.dl_change.setText(I18N.t("dl_folder_change"))
        self.dl_reset.setText(I18N.t("dl_folder_reset"))
        self.dl_reset.setVisible(DOWNLOAD_DIR != DEFAULT_DOWNLOAD_DIR or self._dl_fallback)
        self.dl_note.setText(I18N.t("dl_folder_fallback", path=self._saved_dl_dir) if self._dl_fallback else "")
        self.dl_note.setVisible(self._dl_fallback)
        if not self.receiver:
            self.recv_status.setText(I18N.t("receive_idle"))
        # Force style re-evaluation for nav objectName changes.
        for btn in self.nav_buttons:
            btn.style().unpolish(btn)
            btn.style().polish(btn)

    # ------------------------------------------------------------- workers

    def _wire_bridge(self):
        self.bridge.info.connect(self.info_label.setText)
        self.bridge.progress.connect(self._on_progress)
        self.bridge.searchDone.connect(self._on_search_done)
        self.bridge.thumbReady.connect(self._on_thumb)
        self.bridge.sizes.connect(self._on_sizes)
        self.bridge.searchError.connect(
            lambda err: self.search_status.setText(I18N.t("search_failed", error=err)))
        self.bridge.downloadDone.connect(
            lambda path: (self.status_label.setText(I18N.t("saved", path=path)),
                          self._refresh_files()))
        self.bridge.downloadError.connect(
            lambda err: self.status_label.setText(I18N.t("failed", error=err)))
        self.bridge.sendStatus.connect(self.send_status.setText)
        self.bridge.sendProgress.connect(self.send_progress.setValue)
        self.bridge.receiveStatus.connect(self.recv_status.setText)
        self.bridge.offer.connect(self._on_offer)
        self.bridge.compareFp.connect(self._on_compare_fp)

    def _apply_sizes(self):
        for i, rb in enumerate(self.quality_buttons):
            base = getattr(rb, "_base_label", rb.text())
            if self._sizes is None:
                rb.setText(base)
            else:
                est = self._sizes[i] if i < len(self._sizes) else None
                rb.setText(f"{base}  ({core.format_size(est)})" if est
                           else f"{base}  ({I18N.t('size_unknown_q')})")

    def _on_sizes(self, sizes):
        self._sizes = sizes
        self._apply_sizes()

    # ---------------------------------------------------------- files page

    def _page_files(self) -> QWidget:
        page = QWidget(objectName="pageRoot")
        lay = QVBoxLayout(page)
        lay.setContentsMargins(4, 4, 4, 4)
        lay.setSpacing(12)
        card = Card()
        row = QHBoxLayout()
        self.file_filter_btns = []
        self._file_filter = None
        for kind in (None, "video", "audio", "image", "other"):
            b = QPushButton(objectName="ghost")
            b.clicked.connect(lambda _=False, k=kind: self._set_file_filter(k))
            self.file_filter_btns.append(b)
            row.addWidget(b)
        row.addStretch(1)
        card.lay.addLayout(row)
        self.files_list = QListWidget()
        self.files_list.itemActivated.connect(self._open_file_item)
        self.files_list.itemDoubleClicked.connect(self._open_file_item)
        card.lay.addWidget(self.files_list, 1)
        self.files_empty = QLabel(objectName="muted")
        self.files_empty.setWordWrap(True)
        card.lay.addWidget(self.files_empty)
        self.files_note = QLabel(objectName="muted")
        self.files_note.setWordWrap(True)
        card.lay.addWidget(self.files_note)
        lay.addWidget(card, 1)
        self._file_rows = []
        return page

    def _set_file_filter(self, kind):
        self._file_filter = kind
        self._refresh_files()

    def _refresh_files(self):
        rows = core.list_downloads(DOWNLOAD_DIR)
        kinds = (None, "video", "audio", "image", "other")
        keys = ("lib_all", "lib_video", "lib_audio", "lib_images", "lib_other")
        for b, k, key in zip(self.file_filter_btns, kinds, keys):
            n = len(rows) if k is None else sum(1 for r in rows if r[4] == k)
            b.setText(f"{I18N.t(key)} {n}")
        shown = [r for r in rows if self._file_filter in (None, r[4])]
        self._file_rows = shown
        self.files_list.clear()
        for path, name, size, mtime, kind in shown:
            mb = f"{size / 1e6:.1f} MB" if size >= 1e6 else f"{max(1, size // 1000)} KB"
            self.files_list.addItem(f"{name}\n{I18N.t('lib_' + ('images' if kind == 'image' else kind))}  -  {mb}")
        self.files_empty.setVisible(not shown)
        self.files_list.setVisible(bool(shown))

    def _open_file_item(self, item):
        row = self.files_list.row(item)
        if 0 <= row < len(self._file_rows):
            path = self._file_rows[row][0]
            if sys.platform.startswith("win"):
                os.startfile(path)  # type: ignore[attr-defined]
            else:
                subprocess.Popen(["xdg-open", path])

    # ----------------------------------------------------------- auto-paste

    def changeEvent(self, event):
        super().changeEvent(event)
        try:
            from PySide6.QtCore import QEvent
            if event.type() == QEvent.ActivationChange and self.isActiveWindow():
                self._autopaste()
        except Exception:
            pass

    def _autopaste(self):
        if not self.clip_check.isChecked() or not hasattr(self, "url_entry"):
            return
        text = QApplication.clipboard().text()
        saved = load_settings()
        url = core.pick_clip_url(text, self.url_entry.text(), saved.get("last_pasted"))
        if not url:
            return
        save_settings(self.theme, I18N.language, last_pasted=url)
        self.url_entry.setText(url)
        self._direct_url = None
        self.info_label.setText(I18N.t("pasted_note"))

    def on_search(self):
        q = self.search_entry.text().strip()
        if not q:
            return
        self.search_status.setText(I18N.t("searching"))
        self.search_list.hide()
        threading.Thread(target=self._search_worker, args=(q,), daemon=True).start()

    def _search_worker(self, q):
        try:
            self.bridge.searchDone.emit(core.search(q))
        except Exception as exc:
            self.bridge.searchError.emit(str(exc)[:200])

    def _on_search_done(self, results):
        self._search_results = results
        self.search_list.clear()
        if not results:
            self.search_status.setText(I18N.t("search_none"))
            self.search_list.hide()
            return
        self.search_status.setText(I18N.t("search_pick"))
        for r in results:
            dur = core.format_duration(r.duration_seconds)
            meta = " - ".join(x for x in (r.channel, dur) if x)
            item = QListWidgetItem(f"{r.title}\n{meta}" if meta else r.title)
            item.setSizeHint(QSize(0, 70))
            self.search_list.addItem(item)
        self.search_list.show()
        # Thumbnails load one by one in the background (about 8 KB each); the list is usable at once and a newer search drops old ones.
        self._search_token += 1
        threading.Thread(target=self._thumb_worker, args=(list(results), self._search_token), daemon=True).start()

    def _thumb_worker(self, results, token):
        import urllib.request
        for i, r in enumerate(results):
            if token != self._search_token:
                return
            try:
                req = urllib.request.Request(r.thumb_url, headers={"User-Agent": "VidGrab-app"})
                with urllib.request.urlopen(req, timeout=6) as resp:
                    data = resp.read(300_000)
                self.bridge.thumbReady.emit(i, data, token)
            except Exception:
                continue

    def _on_thumb(self, row, data, token):
        if token != self._search_token or not (0 <= row < self.search_list.count()):
            return
        img = QImage()
        if img.loadFromData(bytes(data)):
            self.search_list.item(row).setIcon(QIcon(QPixmap.fromImage(img)))

    def _on_search_pick(self, item):
        row = self.search_list.row(item)
        if 0 <= row < len(self._search_results):
            self.url_entry.setText(self._search_results[row].url)
            self.on_fetch()

    def on_fetch(self):
        url = core.extract_url(self.url_entry.text()) or self.url_entry.text().strip()
        if not url:
            return
        self.info_label.setText(I18N.t("fetching"))
        threading.Thread(target=self._fetch_worker, args=(url,), daemon=True).start()

    def _fetch_worker(self, url):
        self._direct_url = None
        self.bridge.sizes.emit(None)
        try:
            info = core.probe(url)
            self.bridge.sizes.emit(info.sizes)
            mins = f", {info.duration_seconds // 60} min" if info.duration_seconds else ""
            self.bridge.info.emit(f"{info.title}  ({info.extractor}{mins})")
        except Exception as exc:
            direct = core.probe_direct(url)
            if direct is not None:
                self._direct_url = url
                size = (f"{direct['size'] / 1e6:.1f} MB"
                        if direct["size"] > 0 else I18N.t("size_unknown"))
                self.bridge.info.emit(I18N.t(
                    "direct_file", name=direct["filename"], size=size))
            else:
                self.bridge.info.emit(I18N.t("fetch_failed", error=str(exc)[:200]))

    def on_download(self):
        url = core.extract_url(self.url_entry.text()) or self.url_entry.text().strip()
        if not url:
            return
        self.progress.setValue(0)
        self.status_label.setText(I18N.t("starting"))
        idx = self.quality_group.checkedId()
        threading.Thread(target=self._download_worker,
                         args=(url, max(idx, 0)), daemon=True).start()

    def _download_worker(self, url, quality_index):
        def cb(p: core.Progress):
            speed = f" - {p.speed_bytes / 1e6:.1f} MB/s" if p.speed_bytes else ""
            self.bridge.progress.emit(p.percent, f"{p.status} {p.percent:.0f}%{speed}")
        try:
            if getattr(self, "_direct_url", None) == url:
                path = core.download_direct(url, DOWNLOAD_DIR, progress_cb=cb)
            else:
                path = core.download(url, quality_index, DOWNLOAD_DIR, progress_cb=cb)
            self.bridge.downloadDone.emit(path)
        except Exception as exc:
            self.bridge.downloadError.emit(str(exc)[:300])

    def _on_progress(self, percent: float, text: str):
        self.progress.setValue(int(percent))
        self.status_label.setText(text)

    # ------------------------------------------------------------ transfer

    def _ensure_discovery(self) -> bool:
        if self.discovery is None:
            try:
                self.discovery = transfer.Discovery()
                self.discovery.browse()
            except Exception as exc:
                self.devices_hint.setText(str(exc)[:150])
                return False
        return True

    def on_refresh_devices(self):
        if not self._ensure_discovery():
            return
        self.device_list.clear()
        self._devices = list(self._qr_devices) + [
            d for d in self.discovery.devices() if d.device_id != self.identity.device_id]
        if not self._devices:
            self.devices_hint.setText(I18N.t("no_devices") + "  " + I18N.t(
                "share_diag", ips=", ".join(pairing.lan_ips(self._default_ip())) or I18N.t("share_no_ip")))
            return
        self.devices_hint.setText("")
        for dev in self._devices:
            QListWidgetItem(f"{dev.name}   ({dev.host})", self.device_list)
        self.device_list.setCurrentRow(0)

    def _default_ip(self) -> str:
        try:
            return transfer.lan_ip()
        except Exception:
            return ""

    def on_scan_qr(self):
        """Scan the RECEIVING phone's pairing QR code with the webcam; it joins the list and is chosen."""
        dlg = ScanDialog(self)
        dlg.exec()
        link = pairing.parse_pairing(dlg.payload) if dlg.payload else None
        if link is None:
            if dlg.payload:
                self.send_status.setText(I18N.t("scan_not_wagha"))
            return
        dev = transfer.DeviceInfo(link["name"], link["hosts"][0], link["port"], link["id"], "", link["fp"])
        dev.hosts = link["hosts"]
        dev.via_qr = True
        self._qr_devices = [d for d in self._qr_devices if d.device_id != dev.device_id]
        self._qr_devices.insert(0, dev)
        self.on_refresh_devices()
        self.send_status.setText(I18N.t("scan_added", name=link["name"]))

    def on_pick_files(self):
        paths, _ = QFileDialog.getOpenFileNames(self, I18N.t("choose_files"))
        if paths:
            self._picked_files = list(paths)
            names = ", ".join(os.path.basename(p) for p in paths)
            self.files_label.setText(names[:400])

    def on_pair_and_send(self):
        if not self._picked_files:
            self.files_label.setText(I18N.t("pick_first"))
            return
        row = self.device_list.currentRow()
        if row < 0 or row >= len(self._devices):
            self.send_status.setText(I18N.t("pick_device"))
            return
        dev = self._devices[row]
        self.send_status.setText(I18N.t("starting"))
        self.send_progress.setValue(0)
        threading.Thread(target=self._pair_worker, args=(dev,), daemon=True).start()

    def _pair_worker(self, dev):
        try:
            # A scanned code can list several addresses of the receiver: each is tried in turn.
            client = None
            last_exc: Exception = RuntimeError("cannot connect")
            presented = ""
            for host in (getattr(dev, "hosts", None) or [dev.host]):
                c = transfer.SendClient(
                    host, dev.port,
                    sender_name=f"VidGrab-{self.identity.device_id}",
                    pin_store=self.pins, device_id=dev.device_id)
                try:
                    presented = c.connect()  # handshake only; nothing else sent yet
                    client = c
                    break
                except transfer.PinChangedError:
                    raise
                except Exception as exc:
                    last_exc = exc
                    try:
                        c.close()
                    except Exception:
                        pass
            if client is None:
                raise last_exc
            if getattr(dev, "via_qr", False) and not client.trusted:
                # The code was shown on the receiver's own screen: its fingerprint IS the verification.
                if presented.lower() == dev.fingerprint.lower():
                    client.confirm_trust()
                else:
                    client.close()
                    raise RuntimeError("this is not the device whose code was scanned")
            if not client.trusted:
                answer: list = []

                def ask():
                    ev = threading.Event()
                    holder = {}

                    def on_result(ok):
                        holder["ok"] = ok
                        ev.set()

                    self.bridge.compareFp.emit(dev.name, presented, on_result)
                    ev.wait(transfer.PAIR_TTL_SECONDS)
                    return holder.get("ok", False)

                if not ask():
                    self.bridge.sendStatus.emit(I18N.t("pair_failed"))
                    client.close()
                    return
                client.confirm_trust()
            for path in self._picked_files:
                base = os.path.basename(path)
                self.bridge.sendStatus.emit(I18N.t("sending") + " " + base)
                self.bridge.sendProgress.emit(0)
                t0 = time.monotonic()

                def num_cb(sent, total, _t0=t0, _base=base):
                    self.bridge.sendProgress.emit(
                        int(sent * 100 / max(total, 1)))
                    self.bridge.sendStatus.emit(
                        _fmt_transfer_progress(_base, sent, total, _t0))

                saved = client.send(path, num_cb=num_cb)
                self.bridge.sendStatus.emit(I18N.t("sent_ok", name=saved))
                self.bridge.sendProgress.emit(100)
            client.close()
        except transfer.PinChangedError:
            self.bridge.sendStatus.emit(I18N.t(
                "send_failed",
                error="device identity changed - re-verify on its screen"))
        except Exception as exc:
            self.bridge.sendStatus.emit(I18N.t("send_failed", error=str(exc)[:200]))

    def _on_compare_fp(self, device_name, fingerprint, on_result):
        dlg = FingerprintDialog(self, device_name, fingerprint)
        dlg.exec()
        on_result(dlg.result)

    def on_toggle_receive(self):
        if self.receiver is not None:
            self.receiver.stop()
            if self.discovery is not None:
                self.discovery.unadvertise()
            self.receiver = None
            self.recv_qr.clear()
            self._retext()
            return
        try:
            self.receiver = transfer.ReceiveServer(
                self.identity, DOWNLOAD_DIR,
                ui=TransferUICallbacks(self.bridge))
            self.receiver.start()
            name = f"VidGrab-{self.identity.device_id}"
            if self._ensure_discovery():
                self.discovery.advertise(
                    name, self.receiver.port, self.identity.device_id,
                    platform=sys.platform,
                    fingerprint=self.identity.fingerprint)
            hosts_txt = ", ".join(f"{h}:{self.receiver.port}" for h in pairing.lan_ips(self.receiver.host))
            self.recv_status.setText(I18N.t("receive_active", name=name) + "\n" + I18N.t(
                "receive_addr", addr=hosts_txt or self.receiver.host,
                mdns=I18N.t("yes") if self.discovery is not None else I18N.t("no")))
            self._show_recv_qr(name)
        except Exception as exc:
            self.recv_status.setText(str(exc)[:200])
            self.receiver = None
        self._retext()

    def _show_recv_qr(self, name):
        """QR carries public connection identity only (host/port/fingerprint)."""
        try:
            import qrcode
            hosts = pairing.lan_ips(self.receiver.host) or [self.receiver.host]
            payload = pairing.build_pairing(hosts, self.receiver.port, self.identity.fingerprint,
                                            name, self.identity.device_id)
            self.recv_qr.setPixmap(_qr_pixmap(payload, 170))
        except Exception:
            pass

    def _on_offer(self, sender_name, filename, size, respond):
        dlg = OfferDialog(self, sender_name, filename, size)
        dlg.exec()
        respond(dlg.result)

    # --------------------------------------------------- browser fallback

    def on_toggle_share(self):
        if self.session is not None:
            self.session.stop()
            self.session = None
            self.share_link.setText(I18N.t("sharing_stopped"))
            self.share_qr.clear()
            self._retext()
            return
        if not self._picked_files:
            self.files_label.setText(I18N.t("pick_first"))
            return
        try:
            self.session = share.ShareSession(self._picked_files)
            url = self.session.start()
        except Exception as exc:
            self.share_link.setText(str(exc)[:200])
            self.session = None
            return
        self.share_link.setText(I18N.t("fallback_link", url=url))
        self.share_link.setLayoutDirection(Qt.LeftToRight)
        try:
            self.share_qr.setPixmap(_qr_pixmap(url, 150))
        except Exception:
            pass
        self._retext()

    # ---------------------------------------------------------------- misc

    def _choose_download_dir(self):
        """One-time choice: the drives the PC reports in a small menu, then a folder browser opens on the chosen drive."""
        menu = QMenu(self)
        for path, free in core.list_drives():
            label = path if free is None else f"{path}    " + I18N.t("dl_folder_free", free=core.format_size(free).lstrip("~"))
            menu.addAction(label).triggered.connect(lambda _=False, p=path: self._browse_download_dir(p))
        menu.exec(self.dl_change.mapToGlobal(self.dl_change.rect().bottomLeft()))

    def _browse_download_dir(self, start: str):
        d = QFileDialog.getExistingDirectory(self, I18N.t("dl_folder_pick"), start)
        if d:
            self._set_download_dir(os.path.normpath(d))

    def _set_download_dir(self, path: str):
        chosen, fell_back = core.choose_download_dir(path, DEFAULT_DOWNLOAD_DIR)
        if fell_back:
            self.dl_note.setText(I18N.t("dl_folder_bad"))
            self.dl_note.setVisible(True)
            return
        global DOWNLOAD_DIR
        DOWNLOAD_DIR = chosen
        self._dl_fallback = False
        self._saved_dl_dir = chosen
        save_settings(self.theme, I18N.language, download_dir=chosen)
        self._retext()
        if hasattr(self, "files_list"):
            self._refresh_files()

    def _reset_download_dir(self):
        global DOWNLOAD_DIR
        DOWNLOAD_DIR = DEFAULT_DOWNLOAD_DIR
        self._dl_fallback = False
        self._saved_dl_dir = ""
        save_settings(self.theme, I18N.language, download_dir="")
        self._retext()
        if hasattr(self, "files_list"):
            self._refresh_files()

    def _open_download_dir(self):
        os.makedirs(DOWNLOAD_DIR, exist_ok=True)
        if sys.platform.startswith("win"):
            os.startfile(DOWNLOAD_DIR)  # type: ignore[attr-defined]
        else:
            subprocess.Popen(["xdg-open", DOWNLOAD_DIR])

    def closeEvent(self, event):
        try:
            if self.session is not None:
                self.session.stop()
            if self.receiver is not None:
                self.receiver.stop()
            if self.discovery is not None:
                self.discovery.close()
        finally:
            super().closeEvent(event)


def _qr_pixmap(payload: str, size: int) -> QPixmap:
    import qrcode
    qr = qrcode.QRCode(border=2, box_size=6)
    qr.add_data(payload)
    qr.make(fit=True)
    img = qr.make_image(fill_color="black", back_color="white").get_image().convert("RGB")
    data = img.tobytes("raw", "RGB")
    qimg = QImage(data, img.width, img.height, img.width * 3,
                  QImage.Format_RGB888)
    return QPixmap.fromImage(qimg).scaled(
        QSize(size, size), Qt.KeepAspectRatio, Qt.SmoothTransformation)


def pick_font() -> QFont:
    from PySide6.QtGui import QFontDatabase
    families = set(QFontDatabase.families())
    for candidate in ("Segoe UI", "Noto Sans", "Ubuntu", "DejaVu Sans"):
        if candidate in families:
            return QFont(candidate, 11)
    return QFont()


def _selftest_shot(win, spec: str) -> None:
    """Internal QA hook: VIDGRAB_SHOT="page,dialog,out.png" grabs the
    rendered window (or a dialog) after real navigation and quits. Used by
    CI/dev to verify frozen builds render identically to source runs.
    Never active unless the env var is set."""
    page_s, dialog, out = (spec.split(",") + ["0", "", ""])[:3]
    page = int(page_s or 0)
    win.resize(900, 760)
    win.nav_buttons[page].click()
    target = win
    fp = "9f2ac7d14b0e88f3a1c45d6e7b8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b"
    if dialog == "fp":
        target = FingerprintDialog(win, "Device-7F3A", fp)
        target.show()
    elif dialog == "offer":
        target = OfferDialog(win, "Device-7F3A", "Family trip video.mp4", 734003200)
        target.show()

    def snap():
        QApplication.instance().processEvents()
        target.grab().save(out)
        QApplication.instance().quit()

    QTimer.singleShot(1500, snap)


def main():
    app = QApplication(sys.argv)
    app.setApplicationName("WAGHA")
    app.setFont(pick_font())
    win = MainWindow()
    win.show()
    shot = os.environ.get("VIDGRAB_SHOT")
    if shot:
        _selftest_shot(win, shot)
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
