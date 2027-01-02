import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp, mkdir, readFile, writeFile, copyFile, rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join, resolve} from 'node:path';
import {promisify} from 'node:util';
import {execFile} from 'node:child_process';
const exec=promisify(execFile), packer=resolve('tools/pack-ape.mjs');
async function fixture(run) {
  const dir=await mkdtemp(join(tmpdir(),'winoid-pack-test-'));
  try {
    await copyFile('examples/ape/clock/icon.png',join(dir,'icon.png'));
    await writeFile(join(dir,'index.html'),'<p>Package fixture</p>');
    await mkdir(join(dir,'assets'));
    await writeFile(join(dir,'assets','data.bin'),Buffer.from([0,1,2,255]));
    await writeFile(join(dir,'text.json'),'{}');
    const manifest={id:'test.binary',name:'Test',version:'1.0.0',description:'Binary packing test'};
    await run(dir,manifest);
  } finally {await rm(dir,{recursive:true,force:true});}
}
async function pack(dir,manifest) {
  await writeFile(join(dir,'manifest.json'),JSON.stringify(manifest));
  return exec(process.execPath,[packer,dir]);
}
test('v1 remains JSON when there are no binary blocks',()=>fixture(async(dir,manifest)=>{
  await pack(dir,manifest);
  assert.equal(JSON.parse(await readFile(join(dir,'test.binary.ape'),'utf8')).format,'ape/1');
}));
test('v2 preserves binary bytes, block order and text resources',()=>fixture(async(dir,manifest)=>{
  await writeFile(join(dir,'assets','second.bin'),Buffer.from([9,8,7]));
  await pack(dir,{...manifest,resources:['text.json'],blocks:['assets/data.bin','assets/second.bin']});
  const bytes=await readFile(join(dir,'test.binary.ape'));
  assert.equal(bytes.toString('ascii',0,4),'APE2');
  const offset=8+bytes.readUInt32LE(4),header=JSON.parse(bytes.toString('utf8',8,offset));
  assert.equal(header.format,'ape/2');
  assert.deepEqual(header.blocks,[{name:'assets/data.bin',size:4},{name:'assets/second.bin',size:3}]);
  assert.equal(header.resources['text.json'],'{}');
  assert.deepEqual(bytes.subarray(offset),Buffer.from([0,1,2,255,9,8,7]));
}));
for(const [name,blocks] of [
  ['duplicate blocks',['assets/data.bin','assets/data.bin']],
  ['traversal',['../data.bin']],['absolute paths',['/tmp/data.bin']],
  ['missing files',['missing.bin']],['directories',['assets']],
  ['text block collision',['text.json']],['non-array','assets/data.bin'],
  ['output as input',['test.binary.ape']]
])test('rejects '+name,()=>fixture(async(dir,manifest)=>{
  await writeFile(join(dir,'test.binary.ape'),'old output');
  await assert.rejects(pack(dir,{...manifest,resources:['text.json'],blocks}));
  assert.equal(await readFile(join(dir,'test.binary.ape'),'utf8'),'old output');
}));
test('rejects zero length block',()=>fixture(async(dir,manifest)=>{
  await writeFile(join(dir,'assets','empty.bin'),'');
  await assert.rejects(pack(dir,{...manifest,blocks:['assets/empty.bin']}));
}));
test('Linux payload cannot be mixed with arbitrary blocks',()=>fixture(async(dir,manifest)=>{
  await assert.rejects(pack(dir,{...manifest,launcher:{type:'linux-arm64'},blocks:['assets/data.bin']}));
}));
test('Bionic Wine payload retains its ABI declaration in the packed APE header',()=>fixture(async(dir,manifest)=>{
  await mkdir(join(dir,'linux'));
  await writeFile(join(dir,'linux/start.sh'),'#!/system/bin/sh\nexit 0\n');
  const launcher={type:'linux-arm64',libc:'bionic',entry:'start.sh',display:'x11',renderer:'zink'};
  await pack(dir,{...manifest,launcher});
  const bytes=await readFile(join(dir,'test.binary.ape'));
  const header=JSON.parse(bytes.toString('utf8',8,8+bytes.readUInt32LE(4)));
  assert.equal(header.launcher.libc,'bionic');
  assert.equal(header.launcher.resource,'linux.zip');
  assert.equal(header.launcher.display,'x11');
  for(const renderer of ['auto','zink-system','zink-custom']){
    await pack(dir,{...manifest,launcher:{...launcher,renderer}});
    const data=await readFile(join(dir,'test.binary.ape'));
    assert.equal(JSON.parse(data.toString('utf8',8,8+data.readUInt32LE(4))).launcher.renderer,renderer);
  }
  await pack(dir,{...manifest,launcher:{...launcher,presentation:'x11-or-native',resize:'scale'}});
  const selectable=await readFile(join(dir,'test.binary.ape'));
  assert.equal(JSON.parse(selectable.toString('utf8',8,8+selectable.readUInt32LE(4))).launcher.presentation,'x11-or-native');
  for(const gpuTransport of ['direct','virpipe']){
    await pack(dir,{...manifest,launcher:{...launcher,gpuTransport}});
    const data=await readFile(join(dir,'test.binary.ape'));
    assert.equal(JSON.parse(data.toString('utf8',8,8+data.readUInt32LE(4))).launcher.gpuTransport,gpuTransport);
  }
  for(const change of [{libc:'musl'},{display:'terminal'},{presentation:'native-texture'},{gpuTransport:'invalid'}]){
    await assert.rejects(pack(dir,{...manifest,launcher:{...launcher,...change}}));
  }
}));
