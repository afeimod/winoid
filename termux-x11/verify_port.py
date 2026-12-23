#!/usr/bin/env python3
"""Offline source/resource/native ABI checks; requires Python 3 and readelf, no Android SDK."""
from pathlib import Path
import hashlib
import json
import re
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / 'termux-x11'
errors = []
report = {'native': [], 'checks': []}
for abi in ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'):
    lib = MODULE / 'libs' / abi / 'libXlorie.so'
    dynamic = subprocess.run(['readelf', '-d', str(lib)], check=True, capture_output=True, text=True).stdout
    symbols = subprocess.run(['readelf', '-Ws', str(lib)], check=True, capture_output=True, text=True).stdout
    data = lib.read_bytes()
    needed = re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic)
    exports = re.findall(r'Java_com_termux_x11_CmdEntryPoint_\w+', symbols)
    if len(set(exports)) < 5:
        errors.append(abi + ': missing CmdEntryPoint JNI exports')
    if b'com/termux/x11/LorieView' not in data:
        errors.append(abi + ': missing registered LorieView class')
    if b'/data/data/com.linbox' in data:
        errors.append(abi + ': hardcoded Linbox app path')
    report['native'].append(dict(abi=abi, bytes=len(data), sha256=hashlib.sha256(data).hexdigest(), needed=needed, jni=sorted(set(exports))))
resources = set()
for file in (MODULE / 'src/main/res').rglob('*'):
    if not file.is_file(): continue
    kind = file.parent.name.split('-')[0]
    if kind != 'values': resources.add((kind, file.name.split('.')[0]))
    if file.suffix == '.xml':
        tree = ET.parse(file)
        if kind == 'values':
            for child in tree.getroot():
                name = child.attrib.get('name')
                if name: resources.add((child.attrib.get('type', 'array' if child.tag.endswith('-array') else child.tag), name))
# ID declarations need a separate pass: names are single captures.
for file in (MODULE / 'src/main/res').rglob('*.xml'):
    for name in re.findall(r'@\+id/([\w]+)', file.read_text()): resources.add(('id', name))
for file in (MODULE / 'src/main/java').rglob('*.java'):
    text = re.sub(r'/\*.*?\*/|//[^\n]*', '', file.read_text(), flags=re.S)
    for kind, name in re.findall(r'(?<!android\.)(?<!\w)R\.(\w+)\.(\w+)', text):
        if (kind, name) not in resources and kind not in ('styleable',):
            errors.append(f'{file.relative_to(ROOT)}: missing R.{kind}.{name}')
manifest = ET.parse(MODULE / 'src/main/AndroidManifest.xml')
ns = '{http://schemas.android.com/apk/res/android}'
activities = {x.attrib[ns+'name'] for x in manifest.findall('./application/activity')}
for name in ('MainActivity', 'PreferencesActivity', 'controller.InputControllerActivity', 'controller.ControlsEditorActivity', 'controller.ExternalControllerBindingsActivity'):
    if 'com.termux.x11.'+name not in activities: errors.append('undeclared activity '+name)
profiles = list((MODULE / 'src/main/assets/inputcontrols/profiles').glob('*.icp'))
if not profiles: errors.append('no bundled controller profiles')
for profile in profiles:
    data = json.loads(profile.read_text())
    if not data.get('elements'): errors.append('empty default profile '+str(profile))
for idx in range(17):
    if not (MODULE / f'src/main/assets/inputcontrols/icons/{idx}.png').is_file(): errors.append(f'missing controller icon {idx}')
for file in (ROOT / 'app/src/main/java/com/winoid/desktop/apps/x11').rglob('*.kt'):
    for line in file.read_text().splitlines():
        if line.startswith('import com.linbox.apps.') or 'app.applicationScope' in line:
            errors.append(str(file)+': unresolved legacy host dependency')
report['checks'] = ['four native ABIs and five JNI exports each', 'LorieView JNI registration class', 'no native Linbox private path', 'Java local resource references', 'all launched controller activities declared', 'default controller profile and 17 icons', 'no removed legacy app imports']
report['errors'] = sorted(set(errors))
print(json.dumps(report, indent=2))
raise SystemExit(bool(errors))
