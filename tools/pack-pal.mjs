import {mkdir, readFile, readdir, writeFile, open, unlink} from 'node:fs/promises';
import {join, resolve} from 'node:path';
import {createHash} from 'node:crypto';
import {gzipSync} from 'node:zlib';
import {indexShop, shop} from './index-ape.mjs';

const engine=process.argv[2], data=process.argv[3]||join(shop,'../pal');
const output=process.argv[4]||join(shop,'../build/仙剑奇侠传.ape');
if (!engine) throw Error('Usage: node tools/pack-pal.mjs <engine-directory> [data-directory] [full-output]');
async function verified(file,sha) {
  const bytes=await readFile(join(engine,file));
  if (createHash('sha256').update(bytes).digest('hex')!==sha) throw Error(`Unexpected engine file: ${file}`);
  return bytes;
}
const blocks=[], chunks=[];
function add(name,bytes){
  const compressed=gzipSync(bytes,{level:6});
  blocks.push({name,size:compressed.length});
  chunks.push(compressed);
}
add('sdlpal.wasm',await verified('api.wasm','2e816b99308c9fc6f1461894d0590adb3432ebb13814d8a22ab0949a9459cad0'));
const resources={
  'sdlpal.js':(await verified('sdlpal.js','39496a7c25489c9db4c66b548ed0e8936c418858c3f5408337534623c3e34e8b')).toString(),
  LICENSE:await readFile(join(engine,'LICENSE'),'utf8'),
  source:'SDLPAL (GPLv3) https://github.com/sdlpal/sdlpal/tree/df638445cbc14112a72e9d85ccbc0e43617caf7e\nWeb build: https://github.com/sdlpal/demo/tree/c8ce7f1aba73f3c92709ff6a0d0c6b864c42e378\nGame data excluded from the engine license.'
};
const files=(await readdir(data)).filter(name=>/^(?:[a-z]+\.mkf|m\.msg|word\.dat|[0-4]\.rpg|[1-6]\.avi)$/i.test(name)).sort();
for(const file of files) add('data/'+file.toLowerCase(),await readFile(join(data,file)));
for (const name of ['abc.mkf','data.mkf','fbp.mkf','map.mkf','sss.mkf','m.msg','word.dat',
    ...Array.from('01234',n=>n+'.rpg'),...Array.from('123456',n=>n+'.avi')]) {
  if(!blocks.some(block=>block.name==='data/'+name))throw Error(`Missing game data: ${name}`);
}
const pkg={format:'ape/2',id:'winoid.pal',name:'仙剑奇侠传',version:'1.3.1',blocks,
  description:'SDLPAL · 按键设置与全屏图标位于窗口最小化按钮旁（需 Winoid 0.7.4）。含六段原版动画和原存档，支持八向摇杆、半透明悬浮按键、拉伸填满窗口、自定义按键、桌面悬浮球手柄和键盘、本地存档。',
  icon:'data:image/png;base64,'+(await readFile(join(engine,'icon.png'))).toString('base64'),
  html:await readFile(join(shop,'../examples/ape/pal/index.html'),'utf8'),resources};
const header=Buffer.from(JSON.stringify(pkg));
const prefix=Buffer.alloc(8);prefix.write('APE2');prefix.writeUInt32LE(header.length,4);
await mkdir(join(shop,'games'),{recursive:true});
const path=join(shop,'games/仙剑奇侠传.ape');
if (resolve(output)===path || resolve(output).startsWith(path+'.')) throw Error('Use a separate output for the complete package');
await mkdir(join(output,'..'),{recursive:true});
const full=await open(output,'w');
// Bound each Git object, not the size of the installable package.
const segment=32*1024*1024;
let part=0, used=0, pending=[];
async function flush(){
  await writeFile(part?path+'.'+part:path,Buffer.concat(pending));
  part++;pending=[];used=0;
}
try {
  for(const chunk of [prefix,header,...chunks]){
    await full.writeFile(chunk);
    for(let offset=0;offset<chunk.length;){
      const end=Math.min(offset+segment-used,chunk.length);
      pending.push(chunk.subarray(offset,end));used+=end-offset;offset=end;
      if(used===segment)await flush();
    }
  }
  if(used)await flush();
} finally {await full.close();}
// Remove stale tail parts if a later build is smaller.
for(const name of await readdir(join(shop,'games'))){
  const suffix=/^仙剑奇侠传\.ape\.([1-9]\d*)$/.exec(name);
  if(suffix && Number(suffix[1])>=part)await unlink(join(shop,'games',name));
}
await indexShop();
console.log(output,part,'shop segments');
