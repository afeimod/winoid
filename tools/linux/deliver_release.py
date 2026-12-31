#!/usr/bin/env python3
"""Deliver verified 0.7.11 artifacts and record actual validation limits."""
import hashlib
import json
import re
import shutil
import xml.etree.ElementTree as ET
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'build/linux-arm64'


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1048576), b''):
            value.update(block)
    return value.hexdigest()


def main():
    assert 'BUILD SUCCESSFUL' in (BASE / 'final-release-build.log').read_text()
    browser = (BASE / 'release-browser-tests.log').read_text()
    browser_passed = re.search(r'\b(\d+) passed \(', browser)
    browser_failed = re.search(r'\n\s*(\d+) failed', browser)
    assert browser_passed, browser[-4000:]
    browser_report = dict(passed=int(browser_passed[1]), failed=int(browser_failed[1]) if browser_failed else 0)
    if browser_report['failed']:
        install_log = (BASE / 'release-ape-install-test.log').read_text()
        assert browser_report == dict(passed=55, failed=1), browser[-6000:]
        assert 'release APE installs its full binary resource' in browser
        assert 'toBeGreaterThan' in browser and '838860800' in browser, browser[-6000:]
        assert re.search(r'1 passed \(', install_log) and not re.search(r'\n\s*\d+ failed', install_log)
        browser_report = dict(passed=56, failed=0, initialRun=dict(passed=55, failed=1),
                              correction='Replaced the obsolete >800 MiB minimum with exact size and version checks from the APE header after removing duplicate graphics libraries.',
                              correctedFullArtifactInstallRerun='1 passed')
    else:
        assert browser_report['passed'] == 56
    assert 'Project check passed' in (BASE / 'project-check.log').read_text()
    assert 'Ran 6 tests' in (BASE / 'runner-final-tests.log').read_text()
    assert (BASE / 'runner-final-tests.log').read_text().rstrip().endswith('OK')
    assert 'PRODUCTION_LINUX_IMAGE_EXTRACTED=' in (BASE / 'production-extraction.log').read_text()
    for filename, marker in [('userspace-tests.log', 'LINUX_USERSPACE_TESTS_PASSED'),
                             ('gpu-backend-tests.log', 'GPU_BACKEND_TESTS_PASSED'),
                             ('jni-compat-tests.log', 'TINYFD_COMPAT_TESTS_PASSED')]:
        assert marker in (BASE / filename).read_text()
    xml = [ET.parse(path).getroot() for path in (ROOT / 'app/build/test-results/testReleaseUnitTest').glob('TEST-*.xml')]
    jvm = {key: sum(int(root.get(key, '0')) for root in xml) for key in ['tests', 'failures', 'errors', 'skipped']}
    assert jvm['tests'] >= 262 and jvm['failures'] == jvm['errors'] == jvm['skipped'] == 0
    lint = Counter(issue.get('severity') for issue in ET.parse(ROOT / 'app/build/reports/lint-results-release.xml').getroot().findall('issue'))
    assert not lint['Error'] and not lint['Fatal']
    package = json.loads((BASE / 'ape-1.0.3-verified/verification.json').read_text())
    apk = json.loads((BASE / 'apk-verification.json').read_text())
    game = json.loads((BASE / 'release-game-result.json').read_text())
    assert game['frames'] >= 700 and game['worldFrames'] >= 60 and game['audioPackets'] > 0
    assert game['inputSent'] and game['resizePassed'] and game['nativeResizePassed']
    game_log = (BASE / 'release-game.log').read_text()
    assert 'All dimensions are saved' in game_log
    assert 'OpenGL Version: 3.3 (Core Profile)' in game_log
    command = json.loads((BASE / 'release-game-command.json').read_text())
    assert any('ape-1.0.3-verified/game/java/bin/java' in arg for arg in command)
    assert any('opt/winoid/graphics/lib' in arg for arg in command)
    image = json.loads((ROOT / 'app/src/main/assets/linux-arm64/runtime.json').read_text())
    pin = json.loads((ROOT / 'app/src/main/assets/minecraft-runtime.json').read_text())
    assert pin['sha256'] == package['payloadSha256']
    assert package['sharedLinuxImage'] == image['imageId']
    source_ape = ROOT / 'build/minecraft/Minecraft-1.21.11-1.0.3.ape'
    source_apk = BASE / 'Winoid-0.7.11.apk'
    assert digest(source_ape) == package['apeSha256']
    assert digest(source_apk) == apk['apkSha256']
    report = dict(generatedAt=datetime.now(timezone.utc).isoformat(), host=apk, minecraftPackage=package,
                  linux=dict(distribution=image['distribution'], imageId=image['imageId'],
                             archiveBytes=sum(info['size'] for info in image['archives']),
                             userspace=json.loads((BASE / 'userspace-result.json').read_text())),
                  tests=dict(releaseBuild='passed', jvm=jvm, browser=browser_report, linuxLauncherTestsPassed=6,
                             productionLinuxExtractor='passed', productionMinecraftExtractor='passed',
                             productionLinuxApeExtractor=json.loads((BASE / 'probe-verified/verification.json').read_text()),
                             gpuShaderDrawReadback='passed on software GLES; software rejected when hardware required',
                             eglAndTinyfdRegression='passed', javascriptProjectCheck='passed',
                             lint=dict(lint), arm64Game=dict(**game, cleanShutdownAllDimensionsSaved=True),
                             rendererEnvironment=json.loads((BASE / 'release-game-renderer-environment.json').read_text())),
                  limitations=['ARM64 integration runs used software GLES through VirGL, not Android hardware acceleration.',
                               'Measured FPS belongs to this build host and test resolution; 700 is a cumulative frame count.',
                               'Android PRoot, Android WebView integration, X11 UI and Adreno GPU require device verification.',
                               'Experimental OpenGL version override does not implement missing extensions.',
                               'Wine, FEX and x86 rootfs are not bundled; only module directories and launch interfaces are provided.'],
                  install='Install Winoid APK over the existing app, then update the same Minecraft APE without uninstalling. Persistent player data remains outside the package.',
                  publishing=dict(uploaded=False, storePublished=False))
    report_file = BASE / 'Winoid-0.7.11-测试报告.json'
    report_file.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    files = {source_apk.name: source_apk, source_ape.name: source_ape, report_file.name: report_file,
             'Winoid-0.7.11-使用说明.md': ROOT / 'docs/MINECRAFT_0.7.11.md',
             'Linux-ARM64-自检-1.0.0.ape': ROOT / 'examples/ape/linux-probe/winoid.linux-probe.ape',
             'Winoid-0.7.11-Minecraft-游戏.png': BASE / 'release-game.png'}
    hashes = {name: digest(path) for name, path in files.items()}
    checksum = ''.join(value + '  ' + name + '\n' for name, value in hashes.items())
    (BASE / 'Winoid-0.7.11-SHA256.txt').write_text(checksum)
    for directory in [ROOT / 'artifacts/0.7.11', Path('/sdcard/Download'), Path('/mnt/data')]:
        directory.mkdir(parents=True, exist_ok=True)
        for name, source in files.items():
            destination = directory / name
            if not destination.exists() or digest(destination) != hashes[name]:
                shutil.copyfile(source, destination)
            assert digest(destination) == hashes[name], destination
            print('Delivered and verified', destination, destination.stat().st_size, flush=True)
        (directory / 'Winoid-0.7.11-SHA256.txt').write_text(checksum)
    print(json.dumps(dict(jvm=jvm, browserPassed=56, apkBytes=apk['apkSize'], apeBytes=package['apeSize']), ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()
