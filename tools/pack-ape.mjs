import {readFile, writeFile, mkdir} from 'node:fs/promises';
import {resolve, join} from 'node:path';
import {fileURLToPath} from 'node:url';

const [source, option] = process.argv.slice(2);
if (!source || (option && option !== '--publish')) throw Error('npm run ape:pack -- <app-directory> [--publish]');
const root = fileURLToPath(new URL('../',import.meta.url));
const manifest = JSON.parse(await readFile(join(source,'manifest.json'),'utf8'));
const {id,name,description,version} = manifest;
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
const format = 'ape/1', file = id + '.ape';
const raw = JSON.stringify({format,...metadata,widget:manifest.widget === true,html}) + '\n';
if (Buffer.byteLength(raw) > 3 * 1024 * 1024) throw Error('Package exceeds 3 MiB');
const dir = option ? join(root,'apeshop') : resolve(source);
await mkdir(dir, {recursive:true});
if (option) {
  const index = join(dir,'index.json');
  let catalog = {format,apps:[]};
  try { catalog = JSON.parse(await readFile(index,'utf8')); } catch (error) { if (error.code !== 'ENOENT') throw error; }
  if (catalog.format !== format || !Array.isArray(catalog.apps)) throw Error('Invalid catalog');
  const i = catalog.apps.findIndex(item => item.id === id);
  catalog.apps[i < 0 ? catalog.apps.length : i] = {...metadata,file};
  const json = JSON.stringify(catalog,null,2) + '\n';
  if (catalog.apps.length > 200 || Buffer.byteLength(json) > 524288) throw Error('Catalog too large');
  await writeFile(join(dir,file),raw);
  await writeFile(index,json);
} else await writeFile(join(dir,file),raw);
console.log(join(dir,file));
