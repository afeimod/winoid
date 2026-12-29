import {lstat, readdir, readFile, rename, writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';

export const shop = fileURLToPath(new URL('../apeshop/',import.meta.url));
export const packageLimit = 100*1024*1024;
export const categoryName = /^[a-z][a-z0-9-]{0,31}$/;
const packageName = /^[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\.ape$/;

function entry(raw,file) {
  const {format,id,name,version,description,icon,html} = JSON.parse(raw);
  if (format !== 'ape/1' || typeof id !== 'string' || !/^[a-z][a-z0-9.-]{1,62}$/.test(id) ||
      typeof html !== 'string' || !html.trim()) throw Error(`Invalid application: ${file}`);
  for (const [value,max] of [[name,48],[version,24],[description,240],[icon,64000]]) {
    if (typeof value !== 'string' || !value.trim() || value.length > max) throw Error(`Invalid metadata: ${file}`);
  }
  if (!/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/]+={0,2}$/.test(icon)) throw Error(`Invalid icon: ${file}`);
  return {id,name,version,description,icon,file,size:raw.length,sha256:createHash('sha256').update(raw).digest('hex')};
}

export async function indexShop(dir=shop) {
  if (!(await lstat(dir)).isDirectory()) throw Error('Expected a shop directory');
  const apps=[],ids=new Set();
  for (const folder of await readdir(dir,{withFileTypes:true})) {
    if (folder.isSymbolicLink() || folder.name.endsWith('.ape')) throw Error(`Expected a category: ${folder.name}`);
    if (!folder.isDirectory()) continue;
    if (!categoryName.test(folder.name)) throw Error(`Invalid category: ${folder.name}`);
    for (const item of await readdir(join(dir,folder.name),{withFileTypes:true})) {
      const file=folder.name+'/'+item.name;
      if (!item.isFile()) throw Error(`Expected a regular file: ${file}`);
      if (!item.name.endsWith('.ape')) continue;
      if (!packageName.test(item.name)) throw Error(`Invalid filename: ${file}`);
      const path=join(dir,file);
      if ((await lstat(path)).size > packageLimit) throw Error(`Package too large: ${file}`);
      const app=entry(await readFile(path),file);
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
