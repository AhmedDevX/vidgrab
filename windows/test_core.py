"""Tests for vidgrab_core.

Run:  python -m pytest test_core.py -v
Unit tests run anywhere. The integration test downloads a tiny public
sample file and needs network access:

    python -m pytest test_core.py -v --integration
"""

import os
import sys


sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import pytest

import vidgrab_core as core


# ---------------- unit tests ----------------

def test_extract_url_from_share_text():
    text = "Check this out! https://example.com/watch?v=abc123 so funny"
    assert core.extract_url(text) == "https://example.com/watch?v=abc123"


def test_extract_url_none():
    assert core.extract_url("no links here") is None
    assert core.extract_url("") is None


def test_quality_presets_cover_video_and_audio():
    labels = [q["label"] for q in core.QUALITY_OPTIONS]
    assert "Best quality" in labels
    assert "Audio only (MP3)" in labels
    assert any(q["audio_only"] for q in core.QUALITY_OPTIONS)
    for q in core.QUALITY_OPTIONS:
        assert q["format"], q


def test_progress_dataclass_defaults():
    p = core.Progress()
    assert p.status == "starting" and p.percent == 0.0


# ---------------- integration (network) ----------------

SAMPLE_MP4 = "https://download.samplelib.com/mp4/sample-5s.mp4"


@pytest.mark.integration
def test_probe_direct_video():
    info = core.probe(SAMPLE_MP4)
    assert info.title
    assert info.webpage_url


@pytest.mark.integration
def test_download_direct_video(tmp_path):
    events = []
    path = core.download(
        SAMPLE_MP4,
        quality_index=0,
        out_dir=str(tmp_path),
        progress_cb=lambda p: events.append((p.status, p.percent)),
    )
    assert os.path.exists(path), path
    assert os.path.getsize(path) > 10_000
    statuses = {s for s, _ in events}
    assert "finished" in statuses


def test_parse_search_entries():
    info = {"entries": [
        {"id": "abc", "title": "One", "channel": "Ch", "duration": 125,
         "url": "https://www.youtube.com/watch?v=abc"},
        {"id": "def", "title": "Two", "uploader": "Up", "duration": None, "url": "def"},
        {"id": None, "title": "bad"},
        None,
    ]}
    r = core.parse_search_entries(info)
    assert [x.video_id for x in r] == ["abc", "def"]
    assert r[0].channel == "Ch" and r[0].duration_seconds == 125
    assert r[1].channel == "Up" and r[1].duration_seconds is None
    assert r[1].url == "https://www.youtube.com/watch?v=def"
    assert core.parse_search_entries({}) == []


def test_format_duration():
    assert core.format_duration(125) == "2:05"
    assert core.format_duration(3725) == "1:02:05"
    assert core.format_duration(None) == ""


def test_search_empty_query():
    assert core.search("   ") == []


FMTS = [
    {"height": 1080, "vcodec": "avc1", "acodec": "none", "filesize": 200_000_000},
    {"height": 720, "vcodec": "avc1", "acodec": "none", "filesize_approx": 100_000_000},
    {"height": 360, "vcodec": "avc1", "acodec": "none", "tbr": 500},
    {"height": 0, "vcodec": "none", "acodec": "opus", "filesize": 10_000_000},
    {"height": 0, "vcodec": "none", "acodec": "opus", "filesize": 4_000_000},
    {"height": 480, "vcodec": "avc1", "acodec": "aac", "filesize": 60_000_000},
]


def test_estimate_size_quality_levels():
    assert core.estimate_size(FMTS, None, False, 100) == 210_000_000
    assert core.estimate_size(FMTS, 720, False, 100) == 110_000_000
    assert core.estimate_size(FMTS, 480, False, 100) == 60_000_000
    assert core.estimate_size(FMTS, None, True, 100) == 10_000_000


def test_estimate_size_bitrate_and_unknown():
    assert core.estimate_size(FMTS, 360, False, 100) == 6_250_000 + 10_000_000
    assert core.estimate_size(FMTS, 360, False, 0) is None
    assert core.estimate_size([], None, False, 100) is None
    assert core.estimate_size(FMTS, 144, False, 100) is None


def test_format_size():
    assert core.format_size(300_400_000) == "~300 MB"
    assert core.format_size(1_500_000_000) == "~1.5 GB"


def test_file_kind_and_listing(tmp_path):
    for n in ("a.mp4", "b.MP3", "c.jpg", "d.pdf", "e.part"):
        (tmp_path / n).write_bytes(b"x")
    rows = core.list_downloads(str(tmp_path))
    assert sorted(r[1] for r in rows) == ["a.mp4", "b.MP3", "c.jpg", "d.pdf"]
    kinds = {r[1]: r[4] for r in rows}
    assert kinds == {"a.mp4": "video", "b.MP3": "audio", "c.jpg": "image", "d.pdf": "other"}
    assert core.list_downloads(str(tmp_path / "missing")) == []


def test_pick_clip_url():
    assert core.pick_clip_url("see https://a.com/x ok", "", None) == "https://a.com/x"
    assert core.pick_clip_url("nothing", "", None) is None
    assert core.pick_clip_url(None, "", None) is None
    assert core.pick_clip_url("https://a.com/x", "https://a.com/x", None) is None
    assert core.pick_clip_url("https://a.com/x", "", "https://a.com/x") is None
    assert core.pick_clip_url("https://b.com", "https://a.com", "https://a.com") == "https://b.com"


def test_thumb_url_and_drives(tmp_path):
    r = core.SearchResult(video_id="abc", title="t", channel="", duration_seconds=None, url="u")
    assert r.thumb_url == "https://i.ytimg.com/vi/abc/mqdefault.jpg"
    drives = core.list_drives()
    assert drives and all(isinstance(p, str) for p, _ in drives)


def test_choose_download_dir(tmp_path):
    default = str(tmp_path / "default")
    assert core.choose_download_dir(None, default) == (default, False)
    ok = str(tmp_path / "mine")
    assert core.choose_download_dir(ok, default) == (ok, False) and os.path.isdir(ok)
    bad = str(tmp_path / "file.txt")
    open(bad, "w").close()
    assert core.choose_download_dir(bad, default) == (default, True)
