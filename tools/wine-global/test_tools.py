import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('wine_stage_tools', ROOT / 'tools/wine-arm64ec/stage-tools.py')
stage_tools = importlib.util.module_from_spec(spec)
spec.loader.exec_module(stage_tools)


class ToolsTest(unittest.TestCase):
    def test_both_runtime_packages_receive_every_dx9_example_and_resource(self):
        with tempfile.TemporaryDirectory() as directory:
            for flavor in ['wine11', 'proton10']:
                app = Path(directory) / flavor
                app.mkdir()
                stage_tools.stage(app)
                source = ROOT / 'EnvMapping DX9'
                for path in source.iterdir():
                    if path.is_file():
                        self.assertEqual(path.read_bytes(), (app / path.name).read_bytes(), path.name)
                manifest = json.loads((app / 'diagnostic-tools.json').read_text())
                self.assertEqual(len(manifest), len(list(source.iterdir())))
                self.assertIn('TestD3D.exe', [item['file'] for item in manifest])
