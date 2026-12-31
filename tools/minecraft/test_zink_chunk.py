#!/usr/bin/env python3
"""Run locally installed Sodium shaders through the guest VirGL and host Zink."""
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import zipfile
from renderer_config import environment, library_directories
from runtime_config import prepare
from test_zink_pipeline_failure import ROOT, LIB, SOURCE, SHIM
from test_zink_vertex_input import IDENTITY, HOOK

BASE = ROOT / 'build/minecraft'
BUILD = ROOT / 'build/minecraft-gpu/host-test'


def shader_source(archive, stage, cutout):
    def read(name):
        return archive.read('assets/sodium/shaders/' + name).decode()
    source = read('blocks/block_layer_opaque.' + stage)
    source = re.sub(r'#import <sodium:([^>]+)>', lambda match: read(match[1]), source)
    defines = '#define USE_VERTEX_COMPRESSION\n#define USE_FOG\n#define MAX_TEXTURE_LOD_BIAS 4.0\n'
    if cutout:
        defines += '#define USE_FRAGMENT_DISCARD\n'
    return source.replace('#version 330 core', '#version 330 core\n' + defines)


def build_probe(folder):
    with zipfile.ZipFile(BASE / 'stage/client/mods/sodium-fabric-0.8.2+mc1.21.11.jar') as archive:
        shaders = dict(vertex=shader_source(archive, 'vsh', False),
                       opaque=shader_source(archive, 'fsh', False),
                       cutout=shader_source(archive, 'fsh', True))
    (folder / 'chunk_shaders.h').write_text(''.join(
        f'static const char *{key}_source = {json.dumps(value)};\n' for key, value in shaders.items()))
    shim = SHIM.replace('static unsigned calls;', IDENTITY + '\nstatic unsigned calls;')
    shim = shim.replace('if(!strcmp(all[i].extensionName,"VK_EXT_graphics_pipeline_library") ||', '''
        if(!strcmp(all[i].extensionName,"VK_EXT_legacy_vertex_attributes") ||
           !strcmp(all[i].extensionName,"VK_KHR_dynamic_rendering_local_read") ||
           !strcmp(all[i].extensionName,"VK_KHR_maintenance7") ||
           !strcmp(all[i].extensionName,"VK_EXT_graphics_pipeline_library") ||''')
    shim = shim.replace('PFN_vkVoidFunction result=gipa(instance,name);',
                        'PFN_vkVoidFunction result=gipa(instance,name);' + HOOK)
    (folder / 'shim.c').write_text(shim)
    subprocess.run(['cc', '-shared', '-fPIC', '-Wall', '-Werror', '-I' + str(SOURCE / 'include'),
                    folder / 'shim.c', '-ldl', '-o', folder / 'libvulkan.so.1'], check=True)
    subprocess.run(['cc', '-Wall', '-Wextra', '-Werror', '-I' + str(folder),
                    Path(__file__).with_name('ChunkProbe.c'), '-lGL', '-lEGL', '-o', folder / 'probe'], check=True)


def shader_inputs(shader):
    assembly = subprocess.check_output(['spirv-dis', shader], text=True)
    stage = re.search(r'OpEntryPoint (\w+)', assembly)[1]
    locations = dict(re.findall(r'OpDecorate (%\w+) Location (\d+)', assembly))
    components = dict(re.findall(r'OpDecorate (%\w+) Component (\d+)', assembly))
    inputs = re.findall(r'(%\w+) = OpVariable %_ptr_Input_(\w+) Input', assembly)
    # Keep vector widths, component offsets and duplicates. A set of scalar
    # types silently conflates a uvec2 at xy and a separate uint at w.
    return stage, tuple(sorted((int(locations[name]), int(components.get(name, 0)), kind)
                               for name, kind in inputs if name in locations))


def check_chunk_inputs(variants):
    vertices = {inputs for stage, inputs in variants if stage == 'Vertex' and inputs}
    fragments = {inputs for stage, inputs in variants if stage == 'Fragment' and inputs}
    assert vertices == {((0, 0, 'v2uint'), (1, 0, 'v4float'), (2, 0, uv), (3, 0, 'v4uint'))
                        for uv in ('v2int', 'v2uint')}, vertices
    opaque = ((0, 0, 'v4float'), (1, 0, 'v4float'), (2, 0, 'float'))
    assert fragments == {opaque, opaque + ((3, 0, 'float'),)}, fragments


def run(folder, runtime, loader='wrapper', qualcomm=True):
    socket = folder / 'gpu.sock'
    host = dict(PATH='/usr/bin:/bin', HOME=str(folder), VTEST_SOCKET_NAME=str(socket),
                LD_LIBRARY_PATH=f'{folder}:{BASE}/gpu-host-prefix/lib:{BUILD}/src',
                LD_PRELOAD=str(BASE / 'host-cpu.so'), EGL_PLATFORM='surfaceless',
                WINOID_GPU_PBUFFER='1', WINOID_GPU_THREAD_SYNC='1', WINOID_GPU_BACKEND='zink',
                WINOID_GL_LIBRARY=str(LIB / 'libwinoid_zink.so'), GALLIUM_DRIVER='zink',
                WINOID_CUSTOM_DRIVER_LOADER=loader, LIBGL_ALWAYS_SOFTWARE='1',
                VK_DRIVER_FILES='/usr/share/vulkan/icd.d/lvp_icd.json', NODEVICE_SELECT='1',
                MESA_GL_VERSION_OVERRIDE='3.3', MESA_GLSL_VERSION_OVERRIDE='330',
                MESA_SHADER_CACHE_DISABLE='true', LP_NUM_THREADS='2',
                ZINK_DEBUG='spirv,noshobj,nobgc,nopc')
    if qualcomm:
        host['WINOID_TEST_QUALCOMM'] = '1'
    typed = loader == 'wrapper' and qualcomm
    layers = os.environ.get('WINOID_TEST_VULKAN_LAYERS')
    if typed and layers:
        host.update(VK_LAYER_PATH=layers + '/share/vulkan/explicit_layer.d',
                    VK_INSTANCE_LAYERS='VK_LAYER_KHRONOS_validation', VK_LOADER_DEBUG='layer')
        host['LD_LIBRARY_PATH'] += ':' + layers + '/lib/aarch64-linux-gnu'
    with (folder / 'host.log').open('w+') as log:
        server = subprocess.Popen([BUILD / 'vtest/virgl_test_server', '--no-fork', '--no-loop-or-fork',
                                   '--use-egl-surfaceless'], cwd=folder, env=host, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 10
            while not socket.exists() and server.poll() is None and time.monotonic() < deadline:
                time.sleep(.025)
            assert socket.exists()
            guest = environment('zink-custom', BASE / 'stage', folder)
            guest.update(PATH='/usr/bin:/bin', HOME=str(folder), VTEST_SOCKET_NAME=str(socket))
            paths = ':'.join(map(str, [*library_directories('zink-custom'), runtime / 'lib']))
            subprocess.run([runtime / 'lib/ld-linux-aarch64.so.1', '--inhibit-cache', '--library-path',
                            paths, folder / 'probe'], env=guest, check=True, timeout=30)
        finally:
            if server.poll() is None:
                server.terminate()
            server.wait(timeout=5)
            log.seek(0)
            output = log.read()
            print(output)
        assert ('WINOID_GPU_ZINK_PIPELINE=static' in output) == typed
        assert ('WINOID_GPU_VIRGL_VERTEX_INPUT=typed' in output) == typed
        if typed and layers:
            assert 'Insert instance layer "VK_LAYER_KHRONOS_validation"' in output
            assert 'Validation Error:' not in output
    shaders = sorted(folder.glob('*.spv'))
    assert len(shaders) >= 3, shaders
    for shader in shaders:
        subprocess.run(['spirv-val', '--target-env', 'vulkan1.3', '--scalar-block-layout', shader], check=True)
    variants = {shader_inputs(shader) for shader in shaders}
    if typed:
        check_chunk_inputs(variants)
    else:
        assert any(component for _, inputs in variants for _, component, _ in inputs), variants
    assert ('WINOID_GPU_ZINK_SHADER_INPUTS=vector' in output) == typed
    print('ZINK_CHUNK_PASSED', loader, qualcomm, len(shaders), 'modules', variants)


if __name__ == '__main__':
    subprocess.run(['ninja', '-C', BUILD, '-j3'], check=True)
    runtime = prepare(BASE)
    for loader, qualcomm in [('wrapper', True), ('wrapper', False), ('adrenotools', True)]:
        with tempfile.TemporaryDirectory(prefix='winoid-chunk-') as work:
            build_probe(Path(work))
            run(Path(work), runtime, loader, qualcomm)
