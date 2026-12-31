#!/usr/bin/env python3
"""Build a small generic Linux-launcher APE; do not publish it."""
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EXAMPLE = ROOT / 'examples/ape/linux-probe'
(EXAMPLE / 'linux/bin').mkdir(parents=True, exist_ok=True)
shutil.copyfile(ROOT / 'app/src/main/assets/www/assets/icons/linux-terminal.png', EXAMPLE / 'icon.png')
subprocess.run(['gcc', '-O2', '-std=c11', '-Wall', '-Wextra', '-Werror',
                str(ROOT / 'tools/minecraft/EglProbe.c'), '-ldl', '-o', str(EXAMPLE / 'linux/bin/egl-probe')], check=True)
subprocess.run(['node', str(ROOT / 'tools/pack-ape.mjs'), str(EXAMPLE)], cwd=ROOT, check=True)
