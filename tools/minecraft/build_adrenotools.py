"""Build pinned libadrenotools and its namespace hooks with the Bionic toolchain."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[2]

# liblinkernsbypass stores Android entry points in function-pointer VARIABLES
# with the same names as Bionic FUNCTIONS. They must stay local to each DSO;
# otherwise libvndksupport can resolve a call to one of our non-executable slots.
EXPORTS = {
    'libadrenotools.so': ['adrenotools_*'],
    'libhook_impl.so': ['init_hook_param', 'init_gsl', 'hook_android_dlopen_ext',
                        'hook_android_load_sphal_library', 'hook_fopen',
                        'hook_gsl_memory_alloc_pure_64', 'hook_gsl_memory_free_pure'],
    'libmain_hook.so': ['android_dlopen_ext', 'android_load_sphal_library'],
    'libfile_redirect_hook.so': ['fopen'],
    'libgsl_alloc_hook.so': ['gsl_memory_alloc_pure', 'gsl_memory_alloc_pure_64', 'gsl_memory_free_pure'],
    'libwinoid_vulkan.so': ['vkGetInstanceProcAddr', 'vkGetDeviceProcAddr'],
}


def build(compiler_flags, link, dest):
    source = ROOT / 'third_party/minecraft-gpu'
    work = ROOT / 'build/minecraft-adrenotools'
    work.mkdir(parents=True, exist_ok=True)
    pins = json.loads((source / 'adrenotools-sources.json').read_text())
    for name in ['adrenotools', 'linkernsbypass']:
        archive = source / (name + '.tar.gz')
        assert hashlib.sha256(archive.read_bytes()).hexdigest() == pins[name]['sha256']
        target = work / name
        shutil.rmtree(target, ignore_errors=True)
        target.mkdir()
        with tarfile.open(archive) as stream:
            stream.extractall(target, filter='data')
    adreno = next((work / 'adrenotools').iterdir())
    linker = next((work / 'linkernsbypass').iterdir())
    subprocess.run(['patch', '-p1', '-i', str(source / 'linkernsbypass-android.patch')], cwd=linker, check=True)
    hook = adreno / 'src/hook/hook_impl.cpp'
    original = hook.read_text()
    logging = '#define LOGI(fmt, ...) __android_log_print(ANDROID_LOG_INFO, TAG, fmt, ##__VA_ARGS__)'
    assert logging in original
    hook.write_text(original.replace(logging,
        '#define LOGI(fmt, ...) do { fprintf(stderr, "WINOID_ADRENOTOOLS " fmt "\\n", ##__VA_ARGS__); '
        '__android_log_print(ANDROID_LOG_INFO, TAG, fmt, ##__VA_ARGS__); } while (0)'))
    cxx = [*compiler_flags]
    cc = Path(cxx[0])
    cxx[0] = str(cc.with_name(cc.name.replace('clang', 'clang++', 1)))
    flags = ['-O2', '-fPIC', '-std=c++20', '-static-libstdc++', '-unwindlib=libunwind',
             '-I' + str(adreno / 'include'), '-I' + str(linker)]

    def shared(name, files, extra=(), cpp=True, android=True):
        exports = work / (name + '.exports')
        exports.write_text('{ global: ' + '; '.join(EXPORTS[name]) + '; local: *; };\n')
        subprocess.run([*(cxx if cpp else compiler_flags), *(flags if cpp else ['-O2', '-fPIC']),
                        *link, '-shared', '-Wl,-soname,' + name, '-Wl,-z,max-page-size=16384',
                        '-Wl,--version-script=' + str(exports),
                        *map(str, files), *extra, '-ldl', *(['-landroid', '-llog'] if android else []), '-o', str(dest / name)], check=True)

    # Each hook has its own namespace role; retain upstream SONAMEs.
    shared('libadrenotools.so', [adreno / 'src/driver.cpp', linker / 'android_linker_ns.cpp', linker / 'elf_soname_patcher.cpp'])
    shared('libhook_impl.so', [adreno / 'src/hook/hook_impl.cpp', linker / 'android_linker_ns.cpp', linker / 'elf_soname_patcher.cpp'])
    for name in ['main_hook', 'file_redirect_hook', 'gsl_alloc_hook']:
        shared('lib' + name + '.so', [adreno / ('src/hook/' + name + '.c')],
               ['-Wl,-z,global', '-L' + str(dest), '-lhook_impl'], cpp=False)
    shared('libwinoid_vulkan.so', [ROOT / 'app/src/main/cpp/minecraft/vulkan-loader.c'],
           ['-I' + str(adreno / 'include')], cpp=False, android=False)
    dynamic = subprocess.check_output(['readelf', '-d', str(dest / 'libwinoid_vulkan.so')], text=True)
    if '(NEEDED)' in dynamic and any('libadrenotools.so' in line and '(NEEDED)' in line for line in dynamic.splitlines()):
        raise RuntimeError('System Vulkan must not initialize the private Android linker hooks')
