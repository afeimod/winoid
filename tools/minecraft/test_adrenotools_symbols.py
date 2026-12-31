#!/usr/bin/env python3
"""Run Bionic symbol lookup against production hooks, without a GPU.

A late-loaded caller models libvndksupport calling Android namespace functions.
The fixture supplies those functions; exporting linker helper pointer slots used
to redirect these calls into a writable, non-executable page of libadrenotools.
"""
import argparse
import ast
import configparser
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--native-dir', type=Path, default=ROOT / 'app/build/minecraft-native/arm64-v8a')
args = parser.parse_args()
machine = configparser.ConfigParser()
machine.read(ROOT / 'build/minecraft-gpu/android.ini')
compiler = ast.literal_eval(machine['binaries']['c'])
link = ast.literal_eval(machine['built-in options']['c_link_args'])
with tempfile.TemporaryDirectory(prefix='winoid-namespace-test-') as directory:
    work = Path(directory)
    (work / 'platform.c').write_text(r'''
#include <stdint.h>
void *android_get_exported_namespace(const char *name) { (void)name; return (void *)(uintptr_t)0x1234; }
int android_link_namespaces(void *a, void *b, const char *names) { (void)a;(void)b;(void)names; return 42; }
''')
    (work / 'consumer.c').write_text(r'''
#include <stdint.h>
extern void *android_get_exported_namespace(const char *);
extern int android_link_namespaces(void *, void *, const char *);
int call_platform(void) {
    return android_get_exported_namespace("fixture") == (void *)(uintptr_t)0x1234 &&
           android_link_namespaces(0, 0, "fixture") == 42;
}
''')
    (work / 'main.c').write_text(r'''
#include <dlfcn.h>
#include <stdio.h>
int main(int argc, char **argv) {
    if(argc != 3) return 2;
    if(!dlopen(argv[1], RTLD_NOW | RTLD_GLOBAL)) { fprintf(stderr,"hook: %s\n",dlerror()); return 3; }
    void *consumer=dlopen(argv[2], RTLD_NOW | RTLD_LOCAL);
    if(!consumer) { fprintf(stderr,"consumer: %s\n",dlerror()); return 4; }
    Dl_info info;
    void *entry=dlsym(consumer,"android_get_exported_namespace");
    if(entry && dladdr(entry,&info)) fprintf(stderr,"NAMESPACE_ENTRY=%p library=%s\n",entry,info.dli_fname);
    int (*call)(void)=dlsym(consumer,"call_platform");
    if(!call || !call()) return 5;
    puts("BIONIC_NAMESPACE_CALL_PASSED");return 0;
}
''')
    def compile(source, output, *extra):
        subprocess.run([*compiler, *link, str(work / source), *extra, '-o', str(work / output)], check=True)
    # The hook does not use libandroid in this test. Avoid loading Android's UI
    # dependency tree in the standalone build environment (no linkerconfig).
    (work / 'android.c').write_text('void unused_android_fixture(void) {}\n')
    compile('android.c', 'libandroid.so', '-shared', '-fPIC', '-Wl,-soname,libandroid.so')
    compile('platform.c', 'libnamespace_fixture.so', '-shared', '-fPIC', '-Wl,-soname,libnamespace_fixture.so')
    compile('main.c', 'probe', '-fPIE', '-pie', '-ldl')
    env = {key:value for key,value in os.environ.items() if not key.startswith(('WINOID_', 'LD_'))}
    env['LD_LIBRARY_PATH'] = ':'.join(map(str, [work, args.native_dir,
        '/apex/com.android.runtime/lib64/bionic', '/system/lib64', '/apex/com.android.i18n/lib64']))
    for library in ['libadrenotools.so', 'libhook_impl.so']:
        # Model an inherited namespace search list: production hook first,
        # platform provider second, as in the affected libvndksupport call.
        compile('consumer.c', 'libconsumer.so', '-shared', '-fPIC', '-Wl,--no-as-needed',
                '-L' + str(args.native_dir), '-l:' + library, '-L' + str(work), '-lnamespace_fixture')
        result = subprocess.run(['/system/bin/linker64', str(work / 'probe'), str(args.native_dir / library),
                                 str(work / 'libconsumer.so')], env=env, capture_output=True, text=True, timeout=15)
        print(library, 'returncode=' + str(result.returncode), result.stdout + result.stderr, flush=True)
        assert result.returncode == 0 and 'BIONIC_NAMESPACE_CALL_PASSED' in result.stdout, result
        assert 'library=' + str(work / 'libnamespace_fixture.so') in result.stderr, result
    from build_adrenotools import EXPORTS
    import fnmatch
    for library, allowed in EXPORTS.items():
        symbols = subprocess.check_output(['readelf', '--dyn-syms', '-W', str(args.native_dir / library)], text=True)
        defined = []
        for line in symbols.splitlines():
            fields = line.split()
            if len(fields) == 8 and fields[4] in ('GLOBAL', 'WEAK') and fields[6] != 'UND':
                name = fields[7].split('@')[0]
                assert fields[3] == 'FUNC', (library, line)
                assert any(fnmatch.fnmatchcase(name, pattern) for pattern in allowed), (library, line)
                defined.append(name)
        assert defined, library
        for name in allowed:
            assert any(fnmatch.fnmatchcase(symbol, name) for symbol in defined), (library, name)
        print('PASSED export boundary', library, ', '.join(defined))
print('ADRENOTOOLS_SYMBOL_TESTS_PASSED (Bionic loader and production DSOs; no GPU coverage)')
