import io
import zipfile

import pytest

import vidgrab_update as up


def test_parse_and_compare():
    assert up.parse_version("dev") is None
    assert up.is_newer("v1.4.2", "v1.4.1")
    assert up.is_newer("v1.10.0", "v1.9.9")
    assert up.is_newer("v1.4.0b", "v1.4.0")
    assert not up.is_newer("v1.4.1", "v1.4.1")
    assert not up.is_newer("v1.3.1", "v1.4.1")
    assert not up.is_newer("garbage", "v1.0.0")
    assert not up.is_newer("v1.0.0", "dev")


def test_pick_asset_only_github_windows_zip():
    rel = {"assets": [
        {"name": "VidGrab-v1.4.2-phone-64bit.apk", "browser_download_url": "https://github.com/x/a.apk"},
        {"name": "VidGrab-v1.4.2-windows.zip", "size": 5,
         "browser_download_url": "https://github.com/AhmedDevX/vidgrab/releases/download/v1.4.2/VidGrab-v1.4.2-windows.zip",
         "digest": "sha256:ABCD"},
    ]}
    a = up.pick_asset(rel)
    assert a["name"].endswith("-windows.zip") and a["sha256"] == "abcd" and a["size"] == 5
    evil = {"assets": [{"name": "VidGrab-v9-windows.zip", "browser_download_url": "https://evil.example/VidGrab-v9-windows.zip"}]}
    assert up.pick_asset(evil) is None
    plain = {"assets": [{"name": "VidGrab-v9-windows.zip", "browser_download_url": "http://github.com/x.zip"}]}
    assert up.pick_asset(plain) is None


def _zip(tmp_path, names):
    p = tmp_path / "t.zip"
    with zipfile.ZipFile(p, "w") as z:
        for n in names:
            z.writestr(n, "x")
    return str(p)


def test_verify_zip(tmp_path):
    up.verify_zip(_zip(tmp_path, ["VidGrab.exe", "lib/a.dll"]))
    with pytest.raises(RuntimeError):
        up.verify_zip(_zip(tmp_path, ["other.exe"]))
    with pytest.raises(RuntimeError):
        up.verify_zip(_zip(tmp_path, ["VidGrab.exe", "../evil.txt"]))


def test_script_mentions_paths():
    s = up.build_script(r"C:\n", r"C:\app", r"C:\app\VidGrab.exe", 123)
    assert 'PID eq 123' in s and 'robocopy "C:\\n" "C:\\app"' in s and 'start "" "C:\\app\\VidGrab.exe"' in s
