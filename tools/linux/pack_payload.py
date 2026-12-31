#!/usr/bin/env python3
"""Create a deterministic Linux APE resource from an app's linux/ directory."""
import json
import sys
import zipfile
from pathlib import Path

source, target = map(Path, sys.argv[1:])
source = source.resolve()
if not source.is_dir():
    raise SystemExit('Expected a linux/ application directory')
total = 0
with zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
    for path in sorted(source.rglob('*')):
        if path.is_dir() and not path.is_symlink():
            continue
        if not path.is_file() or not path.resolve().is_relative_to(source):
            raise ValueError('Unsupported or escaping application file: ' + str(path))
        name = path.relative_to(source).as_posix()
        if any(p in ('', '.', '..') for p in name.split('/')) or '\\' in name:
            raise ValueError('Invalid Linux resource path')
        info = zipfile.ZipInfo(name, (2000, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o100700 << 16
        with path.open('rb') as src, archive.open(info, 'w', force_zip64=True) as dst:
            import shutil
            shutil.copyfileobj(src, dst, 1024 * 1024)
        total += path.stat().st_size
print(json.dumps({'unpackedSize': total}))
