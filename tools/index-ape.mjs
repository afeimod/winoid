import {lstat, readdir, readFile, rename, writeFile, open} from 'node:fs/promises';
import {createReadStream} from 'node:fs';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';

export const shop = fileURLToPath(new URL('../apeshop/',import.meta.url));
export const categoryName = /^[a-z][a-z0-9-]{0,31}$/;
const packageName = /^[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\.ape$/;

async function digest(path) {
  const hash=createHash('sha256');
  for await (const chunk of createReadStream(path)) hash.update(chunk);
  return hash.digest('hex');
}

async function entry(path,file,items) {
  const handle=await open(path,'r');
  const prefix=Buffer.alloc(8);
  let raw, size, binary;
  try {
    size=(await handle.stat()).size;
    await handle.read(prefix,0,8,0);
    binary=prefix.readUInt32BE()===0x41504532;
    if(binary){
      const length=prefix.readUInt32LE(4);
      if(length>size-8)throw Error(`Incomplete header: ${file}`);
      raw=Buffer.alloc(length);
      let done=0;
      while(done<length){
        const {bytesRead}=await handle.read(raw,done,length-done,8+done);
        if(!bytesRead)throw Error('Incomplete package header');
        done+=bytesRead;
      }
    } else raw=await readFile(path);
  } finally { await handle.close(); }
  const {format,id,name,version,description,icon,html,blocks,resources} = JSON.parse(raw);
  if (format !== (binary?'ape/2':'ape/1') || typeof id !== 'string' || !/^[a-z][a-z0-9.-]{1,62}$/.test(id) ||
      typeof html !== 'string' || !html.trim()) throw Error(`Invalid application: ${file}`);
  for (const [value,max] of [[name,48],[version,24],[description,240],[icon,64000]]) {
    if (typeof value !== 'string' || !value.trim() || value.length > max) throw Error(`Invalid metadata: ${file}`);
  }
  if (!/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/]+={0,2}$/.test(icon)) throw Error(`Invalid icon: ${file}`);
  const app={id,name,version,description,icon,file,size,sha256:await digest(path)};
  if(binary){
    const names=new Set(Object.keys(resources||{}));
    if(!Array.isArray(blocks))throw Error('Missing APE2 blocks');
    let expected=8+raw.length;
    for(const block of blocks){
      if(typeof block?.name!=='string'||!block.name||names.has(block.name)||!Number.isSafeInteger(block.size)||block.size<1)
        throw Error('Invalid APE2 block');
      names.add(block.name);
      expected+=block.size;
    }
    const first=file.split('/')[1];
    for(let part=1;items.has(first+'.'+part);part++){
      const suffix='.'+part, stat=await lstat(path+suffix);
      if(!stat.isFile())throw Error('Invalid part');
      (app.parts??=[]).push({size:stat.size,sha256:await digest(path+suffix)});
      app.size+=stat.size;
    }
    if(expected!==app.size)throw Error(`Incomplete package: ${file}`);
  }
  return app;
}

export async function indexShop(dir=shop) {
  if (!(await lstat(dir)).isDirectory()) throw Error('Expected a shop directory');
  const apps=[],ids=new Set();
  for (const folder of await readdir(dir,{withFileTypes:true})) {
    if (folder.isSymbolicLink() || folder.name.endsWith('.ape')) throw Error(`Expected a category: ${folder.name}`);
    if (!folder.isDirectory()) continue;
    if (!categoryName.test(folder.name)) throw Error(`Invalid category: ${folder.name}`);
    const entries=await readdir(join(dir,folder.name),{withFileTypes:true});
    const items=new Set(entries.map(item=>item.name));
    for (const item of entries) {
      const file=folder.name+'/'+item.name;
      if (!item.isFile()) throw Error(`Expected a regular file: ${file}`);
      if (!item.name.endsWith('.ape')) continue;
      if (!packageName.test(item.name)) throw Error(`Invalid filename: ${file}`);
      const path=join(dir,file);
      const app=await entry(path,file,items);
      if (ids.has(app.id)) throw Error(`Duplicate ID: ${app.id}`);
      ids.add(app.id);
      apps.push(app);
      if (apps.length>200) throw Error('Too many packages');
    }
  }
  apps.sort((a,b)=>a.id.localeCompare(b.id,'en'));
  const data=JSON.stringify({format:'ape/1',apps},null,2)+'\n';
  if (Buffer.byteLength(data)>524288) throw Error('Catalog too large');
  const index=join(dir,'index.json'),temp=index+'.'+process.pid;
  await writeFile(temp,data,{flag:'wx'});
  await rename(temp,index);
  const bundled=apps.filter(app=>['widgets/winoid.clock.ape','tools/winoid.html.ape'].includes(app.file));
  await writeFile(join(dir,'bundled.json'),JSON.stringify({format:'ape/1',apps:bundled},null,2)+'\n');
  return apps.length;
}

if (process.argv[1]===fileURLToPath(import.meta.url)) console.log(`Indexed ${await indexShop()} packages`);
