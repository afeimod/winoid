# Minecraft Bionic GPU components

0.7.33 adds zink-wrapper-shader-inputs.patch for Wrapper with Qualcomm's
proprietary driver. It combines compatible split vertex inputs and matches
pixel-interpolated fragment inputs to the vertex output vector before Zink
creates dereferences. Rejected pipelines log SPIR-V interface counts. See
tools/minecraft/test_zink_chunk.py for the Sodium shader regression.

0.7.31 adds zink-wrapper-static-pipeline.patch. Wrapper + Qualcomm proprietary
selects Zink's existing non-EDS pipeline state and stride keys before context
creation. It also disables shader objects and dynamic feedback-loop control
for that combination; the existing static feedback-loop flags remain available.
Full-DS3 output-key selection is explicitly reset because supported feature bits
are retained when an extension is unused. This is a compatibility trial for the
still-failing world pipeline, not an established cause or phone-verified fix.

The new pixel regression exposed a topology cache bug on this static path:
dynamicPrimitiveTopologyUnrestricted merged triangle-list and triangle-strip
pipelines even when dynamic topology was unused. The cache now requires actual
EDS usage before merging topology classes. test_zink_static_pipeline.py uses
the four formats reported by the user, alternates strides and 14 render-state
cases, returns to previous cache entries, and checks 84 frames per successful
case. Other driver/loader combinations and terminal/recoverable failures are
covered with simulated identities and actual lavapipe draws. Failure diagnostics
now include concrete binding strides and rasterization/topology state.

0.7.30 adds zink-wrapper-vertex-input.patch: the Wrapper + Qualcomm proprietary
combination selects Zink's static vertex format/layout path before pipeline
cache keys are initialized. This is a compatibility trial, not an established
explanation for the reported world-render compiler error. Other loader/driver
combinations retain their existing selection. Pipeline failures additionally
log vertex attributes, dynamic states, depth and blending requests.
test_zink_vertex_input.py checks selection boundaries and six actual frames
while alternating vertex formats/strides with integer instanced attributes,
depth and blending, including an EDS2-only fixture. Driver identity is mocked;
shader compilation and rendering use lavapipe. Phone validation is separate.

0.7.29 adds zink-pipeline-failure.patch to both Bionic and host Mesa builds.
The failed-pipeline guard follows Mesa commit
d3eecf0d44399a7da576b6e31a14ed71081093df: a failed conventional pipeline must
never fall through to EXT_shader_object dispatch. Winoid logs the explicit
pipeline failure before aborting the isolated GPU child. A local recovery attempt
retries VK_ERROR_UNKNOWN once with DISABLE_OPTIMIZATION, retaining the same
shaders, pipeline state and selected driver. This hint is not proof of Qualcomm
compiler compatibility. test_zink_pipeline_failure.py uses actual patched Zink
and lavapipe, checks two frames' pixels after recovery, and injects persistent
unknown/device-lost errors to verify the terminal path. Phone testing is separate.

0.7.27 supplies the loader-level empty layer enumeration for the direct Wrapper
ICD path. All four supplied real ICDs omit this entry, and Zink requires it.
OSMesa rejects a failed screen instead of dereferencing NULL. The pinned user
archive in third_party/wrapper-deps/builtin-wrapper.json is bundled and registered
without replacing existing selections. test_osmesa_failure.py exercises actual
Bionic OSMesa/Zink with failing Vulkan fixtures, including the production ICD
adapter advancing past a missing layer entry to instance creation.

0.7.26 also accepts user-installed wrapper ICDs. The production dispatch negotiates
the ICD interface and obtains device dispatch through a real instance, including
Zink's direct GDPA lookup. Shared Bionic dependencies are pinned separately in
third_party/wrapper-deps. The system path remains free of private linker hooks;
wrapper and ordinary custom-driver selections are isolated child-process paths.
The package manager and dependencies are reusable references for future Wine
integration; X11 WSI, DXVK/VKD3D and Wine are not implemented or validated here.

0.7.24 keeps system EGL/GLES, system Vulkan, and custom Android Vulkan driver loading distinct. Zink translates desktop OpenGL to Vulkan; the actual Vulkan implementation is selected by Android's public libvulkan.so or by libadrenotools for an explicitly installed custom driver. The direct glibc Freedreno KGSL and Zink/Turnip backends remain in the separate Linux graphics image.

Mesa 24.3.4 source, origin and SHA-256 are pinned in zink-source.json. osmesa-zink.patch builds Zink-only OSMesa with public NDK APIs; no CPU Gallium rasterizer is included. epoxy-osmesa.patch keeps GL dispatch within this library. build_zink.py makes Zink use the selected Vulkan dispatch wrapper.

libadrenotools and liblinkernsbypass origins, commits, licenses and archive digests are pinned in adrenotools-sources.json. linkernsbypass-android.patch corrects target-page protection and SONAME storage and bounds the private linker instruction scan. build_adrenotools.py also copies hook messages to stderr. The system Vulkan dispatch wrapper MUST NOT depend on libadrenotools: its constructor examines Android's private linker, and is only loaded on demand for custom drivers. An ELF dependency check enforces this boundary.

Driver ZIP extraction validates paths, size, metadata, Android API and ARM64 Bionic ELF. Installs are immutable; changing the selected driver does not delete libraries mapped by an active game. Driver management is available from the Minecraft launcher and ARM64 Runtime. A custom Vulkan preflight requires the selected library to be mapped and the game-side GL 3.3 shader draw to pass.

Host tests exercise GL/Vulkan dispatch, VirGL translation, GLES version negotiation and software-driver rejection. test_driver_info.py tests the production dispatch wrapper with a fixture loader, including a private-hook constructor that must never execute for system Vulkan. Software fixtures and cross compilation do not establish Android vendor-driver compatibility or hardware performance. Licenses and Mesa notices are packaged in the APK.

The surfaceless callbacks retain VIRGL_RENDERER_THREAD_SYNC: shared GLES/OSMesa contexts let the fence waiter block off the server thread and signal eventfd. WINOID_GPU_THREAD_SYNC=0 is a developer comparison switch. WINOID_GPU_FENCE_SYNC reports the actual poll-fd availability. test_android_gles.py checks both modes over the real protocol. See docs/GPU_PERFORMANCE.md for capture backpressure, metrics, reproducible comparisons and hardware validation limits.
