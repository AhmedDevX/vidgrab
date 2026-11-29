"""VidGrab Windows updater: check the latest GitHub release, download the
Windows zip, and replace the app files.

No GUI imports here, so it can be tested without Qt.

Safety rules:
- Only HTTPS downloads from github.com / githubusercontent.com hosts.
- The zip is checked (size, SHA-256 when GitHub lists one, zip integrity,
  and that it contains VidGrab.exe at its top level) before anything is
  replaced.
- Self-replace only runs for the frozen build in a folder we can write to.
  Otherwise the caller just shows the downloaded zip in Explorer.
- User data lives in ~/.vidgrab and ~/Downloads/VidGrab, never in the app
  folder, so replacing the app folder does not touch it.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
import zipfile
from typing import Callable, Optional

REPO = "AhmedDevX/vidgrab"
API_LATEST = f"https://api.github.com/repos/{REPO}/releases/latest"
ALLOWED_HOSTS = ("github.com", "githubusercontent.com")
USER_AGENT = "VidGrab-updater"


def parse_version(text: str):
    """'v1.4.2' -> ((1, 4, 2, 0), ''); 'v1.4.0b' -> ((1, 4, 0, 0), 'b').
    Returns None for anything that is not a version (such as 'dev')."""
    m = re.match(r"^[vV]?(\d+(?:\.\d+)*)([A-Za-z]?)$", (text or "").strip())
    if not m:
        return None
    nums = [int(x) for x in m.group(1).split(".")]
    nums += [0] * (4 - len(nums))
    return (tuple(nums[:4]), m.group(2).lower())


def is_newer(latest: str, current: str) -> bool:
    a, b = parse_version(latest), parse_version(current)
    if a is None or b is None:
        return False
    return a > b


def _host_ok(url: str) -> bool:
    p = urllib.parse.urlparse(url)
    host = (p.hostname or "").lower()
    return p.scheme == "https" and any(host == h or host.endswith("." + h) for h in ALLOWED_HOSTS)


def pick_asset(release: dict) -> Optional[dict]:
    """The release's Windows zip: {'name', 'url', 'size', 'sha256'}."""
    for a in release.get("assets") or []:
        name = a.get("name") or ""
        url = a.get("browser_download_url") or ""
        if name.lower().startswith("vidgrab") and name.lower().endswith("-windows.zip") and _host_ok(url):
            digest = a.get("digest") or ""
            sha = digest.split(":", 1)[1].lower() if digest.lower().startswith("sha256:") else ""
            return {"name": name, "url": url, "size": int(a.get("size") or 0), "sha256": sha}
    return None


def check_latest(current: str, timeout: float = 8.0) -> Optional[dict]:
    """Returns {'tag', 'notes', 'asset'} when a newer release with a Windows
    zip exists; None otherwise (including any network or parse failure)."""
    if parse_version(current) is None:
        return None
    try:
        req = urllib.request.Request(API_LATEST, headers={
            "User-Agent": USER_AGENT, "Accept": "application/vnd.github+json"})
        with urllib.request.urlopen(req, timeout=timeout) as r:
            rel = json.loads(r.read().decode("utf-8"))
    except Exception:
        return None
    tag = rel.get("tag_name") or ""
    if rel.get("draft") or rel.get("prerelease") or not is_newer(tag, current):
        return None
    asset = pick_asset(rel)
    if asset is None:
        return None
    return {"tag": tag, "notes": (rel.get("body") or "").strip(), "asset": asset}


def download(asset: dict, progress: Callable[[int, int], None] | None = None,
             dest_dir: str | None = None) -> str:
    """Downloads and verifies the zip; returns its path. Raises on any problem."""
    if not _host_ok(asset["url"]):
        raise RuntimeError("download host not allowed")
    dest_dir = dest_dir or tempfile.mkdtemp(prefix="vidgrab-update-")
    path = os.path.join(dest_dir, os.path.basename(asset["name"]))
    req = urllib.request.Request(asset["url"], headers={"User-Agent": USER_AGENT})
    sha = hashlib.sha256()
    got = 0
    with urllib.request.urlopen(req, timeout=30) as r, open(path, "wb") as out:
        total = int(r.headers.get("Content-Length") or asset.get("size") or 0)
        while True:
            chunk = r.read(256 * 1024)
            if not chunk:
                break
            out.write(chunk)
            sha.update(chunk)
            got += len(chunk)
            if progress:
                progress(got, total)
    if asset.get("size") and got != asset["size"]:
        raise RuntimeError("download is incomplete")
    if asset.get("sha256") and sha.hexdigest() != asset["sha256"]:
        raise RuntimeError("download checksum does not match")
    verify_zip(path)
    return path


def verify_zip(path: str) -> None:
    with zipfile.ZipFile(path) as z:
        if z.testzip() is not None:
            raise RuntimeError("zip is damaged")
        names = [n.replace("\\", "/") for n in z.namelist()]
        for n in names:
            if n.startswith("/") or ".." in n.split("/"):
                raise RuntimeError("zip has unsafe paths")
        if "VidGrab.exe" not in names:
            raise RuntimeError("zip does not contain VidGrab.exe")


def can_self_replace() -> bool:
    """True only for the packaged Windows build in a folder we can write to."""
    if os.name != "nt" or not getattr(sys, "frozen", False):
        return False
    return os.access(os.path.dirname(sys.executable), os.W_OK)


def build_script(staging: str, app_dir: str, exe: str, pid: int) -> str:
    """The .bat that waits for this process to exit, copies the new files over
    the app folder, and starts the app again."""
    return "\r\n".join([
        "@echo off",
        ":wait",
        f'tasklist /FI "PID eq {pid}" 2>nul | find "{pid}" >nul',
        "if not errorlevel 1 (",
        "  ping 127.0.0.1 -n 2 >nul",
        "  goto wait",
        ")",
        f'robocopy "{staging}" "{app_dir}" /E /R:5 /W:1 /NFL /NDL /NJH /NJS >nul',
        f'rmdir /S /Q "{staging}"',
        f'start "" "{exe}"',
        'del "%~f0"',
        "",
    ])


def apply_update(zip_path: str) -> None:
    """Extracts the verified zip next to the app, then starts the helper script.
    The caller must quit the app right after this returns."""
    verify_zip(zip_path)
    exe = sys.executable
    app_dir = os.path.dirname(exe)
    staging = tempfile.mkdtemp(prefix="vidgrab-new-", dir=os.path.dirname(app_dir) or None)
    with zipfile.ZipFile(zip_path) as z:
        z.extractall(staging)
    bat = os.path.join(tempfile.gettempdir(), "vidgrab-apply-update.bat")
    with open(bat, "w", encoding="utf-8", newline="") as fh:
        fh.write(build_script(staging, app_dir, exe, os.getpid()))
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) | getattr(subprocess, "DETACHED_PROCESS", 0)
    subprocess.Popen(["cmd", "/c", bat], creationflags=flags, close_fds=True)


def show_in_folder(path: str) -> None:
    try:
        if os.name == "nt":
            subprocess.Popen(["explorer", "/select,", os.path.normpath(path)])
    except Exception:
        pass
