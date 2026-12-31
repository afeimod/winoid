"""Stage the user-supplied ARM64 KGSL Mesa and its complete dependency closure."""
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
from wayland_reference import build_wayland
from xcb_reference import build_xcb

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'minecraft/mesa'


def stage_mesa(graphics, fallback_search, system):
    target = graphics / 'mesa'
    lib = target / 'lib'
    lib.mkdir(parents=True)
    subprocess.run(['gcc', '-std=c11', '-O2', '-Wall', '-Wextra', '-Werror',
                    str(ROOT / 'tools/minecraft/EglProbe.c'), '-ldl', '-o', str(target / 'egl-probe')], check=True)
    header = subprocess.check_output(['readelf', '-h', str(target / 'egl-probe')], text=True)
    if 'AArch64' not in header:
        raise ValueError('Build the Mesa runtime probe with an ARM64 compiler')
    wayland = build_wayland()
    xcb = build_xcb()
    search = [SOURCE / 'lib', wayland, xcb, *fallback_search]
    pending = ['libEGL_mesa.so.0', 'libGLX_mesa.so.0', 'libgbm.so.1',
               'libglapi.so.0', 'libgallium-24.3.4.so', 'libvulkan_freedreno.so', 'libvulkan.so.1']
    origins = {}

    def copy_library(origin, destination):
        header = subprocess.check_output(['readelf', '-h', str(origin)], text=True)
        if 'AArch64' not in header:
            raise ValueError('Expected ARM64 Mesa dependency: ' + str(origin))
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(origin, destination)
        key = destination.relative_to(target).as_posix()
        origins[key] = {'source': str(origin.relative_to(ROOT)) if origin.is_relative_to(ROOT) else str(origin),
                        'sha256': hashlib.sha256(origin.read_bytes()).hexdigest()}
        dynamic = subprocess.check_output(['readelf', '-d', str(origin)], text=True)
        pending.extend(re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic))

    # These driver entry points are required; a generic swrast library cannot
    # substitute for the user's patched KGSL build.
    for name in ['kgsl_dri.so', 'zink_dri.so']:
        copy_library(SOURCE / 'lib/dri' / name, lib / 'dri' / name)
    for origin in sorted((SOURCE / 'lib/gbm').glob('*.so')):
        copy_library(origin, lib / 'gbm' / origin.name)
    while pending:
        name = pending.pop()
        if 'lib/' + name in origins or name in system:
            continue
        origin = next((folder / name for folder in search if (folder / name).is_file()), None)
        if origin is None:
            raise ValueError('Missing reference Mesa dependency ' + name)
        copy_library(origin, lib / name)
    (target / 'egl.json').write_text(json.dumps({'file_format_version': '1.0.0',
        'ICD': {'library_path': 'libEGL_mesa.so.0'}}) + '\n')
    icd = json.loads((SOURCE / 'share/vulkan/icd.d/freedreno_icd.aarch64.json').read_text())
    # Relative to this manifest, so Android's versioned private root is supported.
    icd['ICD']['library_path'] = './lib/libvulkan_freedreno.so'
    (target / 'freedreno_icd.aarch64.json').write_text(json.dumps(icd, indent=2) + '\n')
    shutil.copytree(SOURCE / 'share/drirc.d', target / 'drirc.d')
    notices = target / 'notices'
    notices.mkdir()
    shutil.copyfile(wayland.parent.parent / 'wayland-1.23.1/COPYING', notices / 'Wayland-COPYING')
    shutil.copyfile(xcb.parent.parent / 'libxcb-1.17.0/COPYING', notices / 'XCB-COPYING')
    for info in origins.values():
        path = Path(info['source'])
        if not path.is_absolute():
            continue
        result = subprocess.run(['dpkg-query', '-S', str(path.resolve())], capture_output=True, text=True)
        for line in result.stdout.splitlines():
            package = line.split(':')[0]
            copyright_file = Path('/usr/share/doc') / package / 'copyright'
            if copyright_file.is_file():
                shutil.copyfile(copyright_file, notices / (package + '.txt'))
    scripts = {}
    for name in ['sm', 'sm1']:
        origin = ROOT / 'minecraft' / name
        scripts[name] = hashlib.sha256(origin.read_bytes()).hexdigest()
    manifest = {'version': '24.3.4', 'source': 'minecraft/mesa', 'referenceScripts': scripts,
                'drivers': ['kgsl', 'zink'], 'vulkan': 'freedreno-kgsl', 'libraries': origins}
    (target / 'provenance.json').write_text(json.dumps(manifest, indent=2) + '\n')
    return manifest
