#!/usr/bin/env python3
"""Exercise actual C reprefix + actual shell debfix; verify every bootstrap ELF layout.
No Android runtime is emulated. PTY/session/apt network need a device smoke test.
"""
from pathlib import Path
import hashlib, json, os, shutil, struct, subprocess, tempfile, zipfile
ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT/'app/src/main/cpp/termux/linbox_reprefix.c'
ASSETS = ROOT/'app/src/main/assets/termux'
DEST = b'data/data/com.winoid'
OLD = [b'data/data/com.termux', b'data/data/com.linbox']
assert len(b'com.winoid') == len(b'com.linbox') == len(b'com.termux') == 10
assert all(len(p) == len(DEST) for p in OLD)

def run(*args, **kw):
    result = subprocess.run(args, text=True, capture_output=True, **kw)
    if result.returncode:
        raise RuntimeError(f'{args}: exit {result.returncode}\n{result.stdout}\n{result.stderr}')
    return result.stdout.strip()

def layout(data):
    little = '<' if data[5] == 1 else '>'
    if data[4] == 2:
        phoff, shoff = struct.unpack_from(little+'QQ', data,32)
        ehsize, phsize, phnum, shsize, shnum = struct.unpack_from(little+'HHHHH',data,52)
    else:
        phoff, shoff = struct.unpack_from(little+'II',data,28)
        ehsize, phsize, phnum, shsize, shnum = struct.unpack_from(little+'HHHHH',data,40)
    return data[:ehsize], data[phoff:phoff+phsize*phnum], data[shoff:shoff+shsize*shnum]

report = {'package_bytes':10, 'bootstrap_sha256':hashlib.sha256((ASSETS/'bootstrap-aarch64.zip').read_bytes()).hexdigest()}
assert report['bootstrap_sha256']=='2b542b38a1808b6d2dd58b10f77076439a4a441bba7020408965bdbeab50b13d'
with tempfile.TemporaryDirectory(prefix='winoid-terminal-verify-') as d:
    tmp = Path(d); exe=tmp/'reprefix'
    run('gcc','-O2','-Wall','-Wextra','-Werror',str(SOURCE),'-o',str(exe))
    files=tmp/'bootstrap'; files.mkdir(); originals={}; patched=0; elf_count=0
    with zipfile.ZipFile(ASSETS/'bootstrap-aarch64.zip') as z:
        for entry in z.infolist():
            if entry.is_dir():continue
            data=z.read(entry); path=files/entry.filename;path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(data)
            if data.startswith(b'\x7fELF'): originals[entry.filename]=(len(data),layout(data));elf_count+=1
        assert 'xkb/x11-xkb.tar.gz' in z.namelist()
    patched=int(run(str(exe),'--tree',str(files)))
    assert run(str(exe),'--verify',str(files))=='0'
    for name,(size,headers) in originals.items():
        data=(files/name).read_bytes();assert len(data)==size and layout(data)==headers,name
    sample=files/'bin/bash'
    run('readelf','-h','-l','-S',str(sample))
    report.update(bootstrap_elf_count=elf_count,relocated_files=patched,all_elf_headers_segments_sections_unchanged=True,xkb_present=True)
    # Preserve JNI class names and human-readable user-agent package names.
    fixture=tmp/'fixtures';fixture.mkdir()
    (fixture/'binary').write_bytes(b'\x7fELF\x00/data/data/com.termux/files/usr\x00com.termux.x11.CmdEntryPoint\x00')
    (fixture/'readonly').write_bytes(b'/data/data/com.linbox/cache');(fixture/'readonly').chmod(0o444)
    (fixture/'absolute-link').symlink_to('/data/data/com.termux/files/usr/bin/bash')
    run(str(exe),'--tree',str(fixture))
    assert b'com.termux.x11.CmdEntryPoint' in (fixture/'binary').read_bytes()
    assert os.readlink(fixture/'absolute-link')=='/data/data/com.winoid/files/usr/bin/bash'
    assert (fixture/'readonly').stat().st_mode & 0o777 == 0o444
    assert run(str(exe),'--verify',str(fixture))=='0'
    report.update(jni_class_preserved=True,symlink_relocated=True,readonly_permissions_preserved=True)
    # Real dpkg-deb fixture containing an ARM64 ELF, a config and a maintainer script.
    pkg=tmp/'package';(pkg/'DEBIAN').mkdir(parents=True);(pkg/'DEBIAN').chmod(0o755)
    (pkg/'DEBIAN/control').write_text('Package: winoid-port-test\nVersion: 1.0\nArchitecture: arm64\nMaintainer: Winoid\nDescription: terminal relocation test\n')
    (pkg/'DEBIAN/postinst').write_text('#!/data/data/com.termux/files/usr/bin/sh\necho /data/data/com.termux/files/usr\n');(pkg/'DEBIAN/postinst').chmod(0o755)
    target=pkg/'data/data/com.termux/files/usr';(target/'bin').mkdir(parents=True);(target/'etc').mkdir()
    with zipfile.ZipFile(ASSETS/'bootstrap-aarch64.zip') as z:original_elf=z.read('bin/bash')
    (target/'bin/probe').write_bytes(original_elf);(target/'bin/probe').chmod(0o755)
    (target/'etc/test.conf').write_text('/data/data/com.termux/files/usr\n')
    (pkg/'DEBIAN/conffiles').write_text('/data/data/com.termux/files/usr/etc/test.conf\n')
    deb=tmp/'test.deb';run('dpkg-deb','--build',str(pkg),str(deb))
    prefix=tmp/'prefix';(prefix/'bin').mkdir(parents=True);shutil.copy2(exe,prefix/'bin/linbox-reprefix')
    script=tmp/'debfix';script.write_text((ASSETS/'scripts/linbox-debfix').read_text().replace('PREFIX=/data/data/com.winoid/files/usr',f'PREFIX={prefix}'))
    output=run('sh',str(script),str(deb))
    assert 'LINBOX_REPAIRED=1' in output
    unpack=tmp/'unpack';run('dpkg-deb','-R',str(deb),str(unpack))
    newtarget=unpack/'data/data/com.winoid/files/usr'
    assert not (unpack/'data/data/com.termux').exists()
    assert newtarget.joinpath('bin/probe').read_bytes()==original_elf.replace(OLD[0],DEST)
    assert b'com.winoid' in (unpack/'DEBIAN/postinst').read_bytes()
    assert '/data/data/com.winoid' in (unpack/'DEBIAN/conffiles').read_text()
    assert run(str(exe),'--verify',str(unpack))=='0'
    # Second call is idempotent, no silent corrupt-cache marking.
    second=run('sh',str(script),str(deb));assert 'LINBOX_REPAIRED=1' not in second
    # Missing engine must fail before mutation.
    prefix.joinpath('bin/linbox-reprefix').rename(prefix/'bin/reprefix.disabled')
    missing=tmp/'missing-engine.deb';run('dpkg-deb','--build',str(pkg),str(missing));before=hashlib.sha256(missing.read_bytes()).hexdigest()
    result=subprocess.run(['sh',str(script),str(missing)],text=True,capture_output=True)
    assert result.returncode!=0 and before==hashlib.sha256(missing.read_bytes()).hexdigest()
    report.update(real_debfix_roundtrip=True,debfix_idempotent=True,missing_engine_rejected_without_mutation=True)
    for script_path in (ASSETS/'scripts').iterdir():run('bash','-n',str(script_path))
    report['shell_scripts_syntax_checked']=len(list((ASSETS/'scripts').iterdir()))
output=ROOT/'artifacts/terminal-port-verification.json';output.parent.mkdir(exist_ok=True);output.write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report,indent=2))
print(output)
