"""Prepare the same versioned glibc + support image as Arm64Environment."""
import hashlib
import shutil
import zipfile
import sys
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / 'app/src/main/assets/arm64-linux'


def prepare(base):
    sys.path.insert(0, str(ROOT / 'tools'))
    from linux.runtime_config import prepare as prepare_linux
    root = prepare_linux(base)
    config = json.loads((ROOT / 'app/src/main/assets/linux-arm64/runtime.json').read_text())
    return root / config['coreDirectory']
