#!/usr/bin/env python3
"""Regression for queue ownership, FIFO completion, timeouts and diagnostic opt-out."""
import os
from pathlib import Path
import subprocess
import tempfile

root=Path(__file__).resolve().parents[2]
with tempfile.TemporaryDirectory(prefix='winoid-gpu-queue-') as directory:
    probe=Path(directory)/'probe'
    subprocess.run(['gcc','-std=c11','-D_POSIX_C_SOURCE=200809L','-O2','-Wall','-Wextra','-Werror',
                    '-Wno-unused-function',str(Path(__file__).with_name('GpuQueueProbe.c')),'-o',str(probe)],check=True)
    for case in ['normal','timeout','failed','disabled']:
        env={**os.environ,'WINOID_MAX_QUEUED_FRAMES':'0' if case=='disabled' else '3'}
        result=subprocess.run([str(probe),case],env=env,capture_output=True,text=True,timeout=5,check=True)
        assert 'GPU_QUEUE_CASE_PASSED' in result.stdout
        if case=='failed':assert 'WINOID_DISPLAY_ERROR=gpu_queue_wait_failed' in result.stderr
        print(case+': passed')
print('GPU_QUEUE_TESTS_PASSED (completion fixtures; real GL pixels tested by test_display.py)')
