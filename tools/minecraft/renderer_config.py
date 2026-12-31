"""Use the APK's renderer configuration for ARM64 integration tests."""
import json
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CONFIG = ROOT / 'app/src/main/assets/minecraft-renderers.json'


def environment(mode, game, cache):
    config = json.loads(CONFIG.read_text())
    if mode not in ('android', 'android-compat', 'zink', 'software', 'gles-system', 'zink-system', 'zink-custom'):
        raise ValueError('Unknown renderer: ' + mode)
    replacements = {'GRAPHICS': str(graphics_directory()), 'CACHE': str(cache)}
    result = {**config['common'], **config['modes'][mode]}
    for key, value in result.items():
        for name, path in replacements.items():
            value = value.replace('${' + name + '}', path)
        result[key] = value
    return result


def graphics_directory():
    image = json.loads((ROOT / 'app/src/main/assets/linux-arm64/runtime.json').read_text())
    root = Path(os.environ['WINOID_TEST_LINUX_ROOT']) if os.environ.get('WINOID_TEST_LINUX_ROOT') else ROOT / 'build/minecraft/test-linux' / ('ubuntu-' + image['imageId'])
    return root / image['graphicsDirectory']


def library_directories(mode):
    graphics = graphics_directory()
    return ([graphics / 'mesa/lib'] if mode in ('android', 'android-compat', 'zink') else []) + [graphics / 'lib']
