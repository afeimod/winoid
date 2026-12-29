import {mkdir, readFile, readdir, writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {gzipSync} from 'node:zlib';
import {indexShop, packageLimit, shop} from './index-ape.mjs';

const engine=process.argv[2], data=join(shop,'../pal');
if (!engine) throw Error('Usage: node tools/pack-pal.mjs <engine-directory>');
async function verified(file,sha) {
  const bytes=await readFile(join(engine,file));
  if (createHash('sha256').update(bytes).digest('hex')!==sha) throw Error(`Unexpected engine file: ${file}`);
  return bytes;
}
const compress=bytes=>gzipSync(bytes,{level:9}).toString('base64');
const resources={
  'sdlpal.js':(await verified('sdlpal.js','39496a7c25489c9db4c66b548ed0e8936c418858c3f5408337534623c3e34e8b')).toString(),
  'sdlpal.wasm':compress(await verified('api.wasm','2e816b99308c9fc6f1461894d0590adb3432ebb13814d8a22ab0949a9459cad0')),
  LICENSE:await readFile(join(engine,'LICENSE'),'utf8'),
  source:'SDLPAL (GPLv3) https://github.com/sdlpal/sdlpal/tree/df638445cbc14112a72e9d85ccbc0e43617caf7e\nWeb build: https://github.com/sdlpal/demo/tree/c8ce7f1aba73f3c92709ff6a0d0c6b864c42e378\nGame data excluded from the engine license.'
};
const files=(await readdir(data)).filter(name=>/^(?:[a-z]+\.mkf|m\.msg|word\.dat)$/i.test(name)).sort();
for (const file of files) resources['data/'+file.toLowerCase()]=compress(await readFile(join(data,file)));
for (const name of ['abc.mkf','data.mkf','fbp.mkf','map.mkf','sss.mkf','m.msg','word.dat']) {
  if(!resources['data/'+name]) throw Error(`Missing game data: ${name}`);
}
const pkg={format:'ape/1',id:'winoid.pal',name:'仙剑奇侠传',version:'1.0.0',
  description:'经典角色扮演游戏 · SDLPAL 测试版。支持触屏、键盘、全屏和本地存档，不含过场视频。',
  icon:'data:image/png;base64,'+(await readFile(join(engine,'icon.png'))).toString('base64'),
  html:await readFile(join(shop,'../examples/ape/pal/index.html'),'utf8'),resources};
const raw=Buffer.from(JSON.stringify(pkg)+'\n');
if(raw.length>packageLimit) throw Error('Package exceeds 100 MiB');
await mkdir(join(shop,'games'),{recursive:true});
const path=join(shop,'games/仙剑奇侠传.ape');
await writeFile(path,raw);
await indexShop();
console.log(path,raw.length,'bytes');
