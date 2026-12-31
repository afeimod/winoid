#!/usr/bin/env python3
"""Run the shared-image Minecraft regression with an explicit renderer.

MC_RENDERER defaults to software for build-host regression. Set android,
android-compat or zink on a host with accessible KGSL to test hardware.
"""
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
subprocess.run(['python3', str(ROOT / 'tools/test-minecraft.py')], cwd=ROOT, check=True)
