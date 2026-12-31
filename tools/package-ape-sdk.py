#!/usr/bin/env python3
"""Create a small, deterministic APE developer kit without game data or keys."""
import json
from pathlib import Path
import zipfile

ROOT=Path(__file__).resolve().parents[1]
target=ROOT/'artifacts/APE-Developer-Kit-0.7.24.zip'
files=['docs/APE.md','docs/APE_LEGACY_0.7.3.md','docs/GPU_PERFORMANCE.md',
       'tools/pack-ape.mjs','tools/index-ape.mjs','tools/stage-ape2.mjs','tools/linux/pack_payload.py']
for example in ['counter','clock','binary','linux-hello']:
    files.extend(str(p.relative_to(ROOT)) for p in (ROOT/'examples/ape'/example).rglob('*') if p.is_file() and not p.name.endswith('.ape'))
readme='''# APE 开发工具包 0.7.24

完整教程在 docs/APE.md。需要 Node.js 22，Linux APE 另需 Python 3。

在解压后的根目录执行：

~~~sh
node tools/pack-ape.mjs examples/ape/counter
node tools/pack-ape.mjs examples/ape/binary
node tools/pack-ape.mjs examples/ape/clock
node tools/pack-ape.mjs examples/ape/linux-hello
~~~

将生成的完整 .ape 复制到手机，在 Winoid 商店本地安装。
HTML 和二进制示例在沙箱中运行，Linux 示例仅在 Android 版执行。
本工具包不包含 Android 宿主和前端测试；相关实现请查看完整项目。

--publish 会写入本工具包的 apeshop 测试目录并生成索引，不会联网发布。
正式上架请把应用源码复制回完整项目，再用完整项目重建商店目录；
不要用这里的空目录覆盖正式商店。
'''
def add(archive,name,data):
    info=zipfile.ZipInfo(name,(2000,1,1,0,0,0));info.compress_type=zipfile.ZIP_DEFLATED
    info.external_attr=0o100644<<16
    archive.writestr(info,data)
target.parent.mkdir(parents=True,exist_ok=True)
with zipfile.ZipFile(target,'w',compresslevel=9) as archive:
    add(archive,'README.md',readme.encode())
    for name in sorted(files):add(archive,name,(ROOT/name).read_bytes())
    for name in ['apeshop/index.json','apeshop/bundled.json']:
        add(archive,name,(json.dumps({'format':'ape/1','apps':[]})+'\n').encode())
print(target)
