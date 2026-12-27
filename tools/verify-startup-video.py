#!/usr/bin/env python3
"""Verify bundled startup media, source provenance and original flag fidelity.

Run: python3 tools/verify-startup-video.py
Requires ffmpeg/ffprobe, no Pillow, Android device or network access.
"""
from __future__ import annotations

import json
from pathlib import Path
import struct
import subprocess

from importlib.util import module_from_spec, spec_from_file_location

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
spec = spec_from_file_location("startup_generator", ROOT / "tools/generate-startup-video.py")
generator = module_from_spec(spec)
spec.loader.exec_module(generator)


def run(*args: str) -> bytes:
    return subprocess.run(args, check=True, capture_output=True).stdout


def frame(path: Path, time: float = 0, filters: str = "") -> bytes:
    args = ["ffmpeg", "-v", "error", "-ss", str(time), "-i", str(path)]
    if filters:
        args += ["-vf", filters]
    return run(*args, "-frames:v", "1", "-pix_fmt", "rgb24", "-f", "rawvideo", "-")


def verify_win12() -> dict:
    path = ASSETS / "boot/win12-startup.mp4"
    probe = json.loads(run("ffprobe", "-v", "error", "-count_frames", "-show_streams", "-of", "json", str(path)))
    video, = probe["streams"]  # Silent clip.
    assert (video["codec_name"], video["profile"], video["pix_fmt"]) == ("h264", "Constrained Baseline", "yuv420p")
    assert (video["width"], video["height"], video["r_frame_rate"]) == (1280, 720, "30/1")
    assert int(video["nb_read_frames"]) == 108 and abs(float(video["duration"]) - 3.6) < 0.01
    logo = "crop=400:270:440:170"
    brightness = sum(frame(path, 1.3, logo))
    assert brightness > 1_000_000, "Windows 12 logo missing"
    assert all(sum(frame(path, t, logo)) < brightness * 0.1 for t in (0, 3.55)), "Expected fade in/out"
    spinner = [frame(path, t, "crop=70:70:606:540") for t in (1.2, 1.5, 1.8)]
    assert all(sum(abs(a-b) for a,b in zip(spinner[0], sample)) > 10000 for sample in spinner[1:]), "Spinner is static"
    return {"video_sha256": generator.sha256(path), "frames_decoded": int(video["nb_read_frames"]),
            "duration_seconds": float(video["duration"]), "silent": True}


def main() -> None:
    generator.verify_bitmap()
    manifest = json.loads((ASSETS / "boot/xp-startup-remake.provenance.json").read_text())
    for item in [manifest["video"], manifest["poster"], *manifest["inputs"]]:
        path = ASSETS / item["file"]
        assert generator.sha256(path) == item["sha256"], item["file"]
        if "bytes" in item:
            assert path.stat().st_size == item["bytes"], item["file"]
    video, poster = generator.VIDEO, generator.POSTER
    probe = json.loads(run("ffprobe", "-v", "error", "-count_frames", "-show_streams", "-show_format", "-of", "json", str(video)))
    v = next(s for s in probe["streams"] if s["codec_type"] == "video")
    a = next(s for s in probe["streams"] if s["codec_type"] == "audio")
    assert (v["codec_name"], v["profile"], v["pix_fmt"], v["width"], v["height"], v["r_frame_rate"]) == ("h264", "Constrained Baseline", "yuv420p", 1280, 960, "24/1")
    assert int(v["nb_read_frames"]) == 132
    assert abs(float(probe["format"]["duration"]) - 5.5) < 0.05
    assert (a["codec_name"], a["sample_rate"]) == ("aac", "44100")
    # Decode the complete audio and video streams with errors made fatal.
    run("ffmpeg", "-v", "error", "-xerror", "-i", str(video), "-map", "0:v", "-map", "0:a", "-f", "null", "-")
    # Verify faststart at the MP4 atom level, avoiding a false match in payload.
    data = video.read_bytes()
    atoms, offset = [], 0
    while offset < len(data):
        size, kind = struct.unpack_from(">I4s", data, offset)
        header = 8
        if size == 1:
            size = struct.unpack_from(">Q", data, offset + 8)[0]
            header = 16
        if size == 0:
            size = len(data) - offset
        assert size >= header and offset + size <= len(data)
        atoms.append(kind.decode("ascii"))
        offset += size
    assert atoms.index("moov") < atoms.index("mdat")
    # The poster is the exact decoded video frame used while Android prepares.
    assert frame(poster) == frame(video, 0.4), "poster differs from video at 0.4s"
    # Compare the original flag AND wordmark with the decoded video. Cropping
    # excludes the intentionally animated progress bar and final fade.
    crop = "crop=520:320:408:230"
    original = frame(generator.BOOT_BITMAP, filters="scale=1280:960:flags=neighbor," + crop)
    fidelity = {}
    for t in (0.0, 0.4, 1.5, 3.0, 5.0):
        actual = frame(video, t, crop)
        assert len(actual) == len(original) == 520 * 320 * 3
        mae = sum(abs(x-y) for x, y in zip(actual, original)) / len(original)
        assert mae < 6, f"flag/wordmark differs from source at {t}s: {mae}"
        fidelity[str(t)] = round(mae, 4)
    progress = [frame(video, t, "crop=236:18:518:708") for t in (0.4, 1.0, 1.5)]
    assert len(set(progress)) == 3, "progress bar is static"
    last = frame(video, 5.458333, crop)
    assert sum(last) < sum(original) * 0.25, "ending does not fade towards black"
    print(json.dumps({
        "result": "passed", "win12": verify_win12(), "source_sha256": generator.sha256(generator.BOOT_BITMAP),
        "video_sha256": generator.sha256(video), "poster_sha256": generator.sha256(poster),
        "frames_decoded": int(v["nb_read_frames"]), "duration_seconds": float(probe["format"]["duration"]),
        "dimensions": [v["width"], v["height"]], "video_profile": v["profile"],
        "audio_codec": a["codec_name"], "audio_sample_rate": a["sample_rate"],
        "faststart": True, "poster_matches_video_frame": True,
        "source_flag_wordmark_mean_absolute_rgb_error": fidelity,
        "progress_three_sample_frames_differ": True, "ending_fade": True,
        "scope": "Offline media checks; Android MediaPlayer/device playback is not exercised."
    }, indent=2))


if __name__ == "__main__":
    main()
