import {readFile, writeFile, mkdir, lstat} from 'node:fs/promises';
import {resolve, join} from 'node:path';
import {createHash} from 'node:crypto';
import {categoryName,indexShop,linkEntry,shop} from './index-ape.mjs';

const [source, option] = process.argv.slice(2);
if (!source || (option && option !== '--publish')) throw Error('npm run ape:pack -- <app-directory> [--publish]');
const manifest = JSON.parse(await readFile(join(source,'manifest.json'),'utf8'));
const {id,name,description,version,category='tools'} = manifest;
if (typeof category !== 'string' || !categoryName.test(category)) throw Error('Invalid category');
if (typeof id !== 'string' || !/^[a-z][a-z0-9.-]{1,62}$/.test(id)) throw Error('Invalid application id');
for (const [field, max] of [['name',48],['description',240],['version',24]]) {
  if (typeof manifest[field] !== 'string' || !manifest[field].trim() || manifest[field].length > max) throw Error(`Invalid ${field}`);
}
const png = await readFile(join(source,'icon.png'));
const icon = 'data:image/png;base64,' + png.toString('base64');
if (icon.length > 64000 || png.subarray(0,8).toString('hex') !== '89504e470d0a1a0a') throw Error('Expected a PNG icon under 46 KiB');
const html = await readFile(join(source,'index.html'),'utf8');
if (!html.trim()) throw Error('Empty index.html');
const metadata = {id,name,version,description,icon};
const remote = option && (manifest.downloadUrl!==undefined || manifest.shareUrl!==undefined);
const format = 'ape/1', file = (option ? category+'/' : '') + id + (remote ? '.link.json' : '.ape');
const resources = Object.create(null);
if (resolve(source)===resolve(shop,'../examples/ape/browser')) {
  resources['五子棋.html']=await readFile(join(shop,'../五子棋.html'),'utf8');
}
for (const path of manifest.resources || []) {
  if (!/^(?:[\w-]+\/)*[\w-]+\.(?:html|css|js|txt|json)$/.test(path)) throw Error('Invalid resource path');
  resources[path] = await readFile(join(source,path),'utf8');
}
const raw = JSON.stringify({format,...metadata,widget:manifest.widget === true,html,resources}) + '\n';
const dir = option ? shop : resolve(source);
await mkdir(dir, {recursive:true});
if (option) {
  if (!(await lstat(dir)).isDirectory()) throw Error('Invalid shop');
  await mkdir(join(dir,category),{recursive:true});
  if (!(await lstat(join(dir,category))).isDirectory()) throw Error('Invalid category directory');
  const existing=await lstat(join(dir,file)).catch(error=>{if(error.code!=='ENOENT')throw error;});
  if (existing && !existing.isFile()) throw Error('Invalid package target');
}
if (remote) {
  const listing=linkEntry({...manifest,...metadata,size:Buffer.byteLength(raw),sha256:createHash('sha256').update(raw).digest('hex')},category);
  await writeFile(join(source,id+'.ape'),raw);
  await writeFile(join(dir,file),JSON.stringify(listing,null,2)+'\n');
} else await writeFile(join(dir,file),raw);
if (option) await indexShop(dir);
console.log(join(dir,file));
