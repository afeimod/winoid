import {readFile, writeFile, mkdir, lstat, mkdtemp, rm, stat} from 'node:fs/promises';
import {createReadStream,createWriteStream} from 'node:fs';
import {pipeline} from 'node:stream/promises';
import {tmpdir} from 'node:os';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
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
const html = await readFile(join(source,'index.html'),'utf8').catch(error=>{if(error.code==='ENOENT'&&manifest.launcher?.type==='linux-arm64')return '<p>Linux ARM64 launcher</p>';throw error;});
if (!html.trim()) throw Error('Empty index.html');
const metadata = {id,name,version,description,icon};
const remote = option && (manifest.downloadUrl!==undefined || manifest.shareUrl!==undefined);
let format='ape/1',archive,temp;
const blocks=[];
const file = (option ? category+'/' : '') + id + (remote ? '.link.json' : '.ape');
const resources = Object.create(null);
if (resolve(source)===resolve(shop,'../examples/ape/browser')) {
  resources['五子棋.html']=await readFile(join(shop,'../五子棋.html'),'utf8');
}
for (const path of manifest.resources || []) {
  if (!/^(?:[\w-]+\/)*[\w-]+\.(?:html|css|js|txt|json)$/.test(path)) throw Error('Invalid resource path');
  resources[path] = await readFile(join(source,path),'utf8');
}
async function digest(path){const hash=createHash('sha256');for await(const bytes of createReadStream(path))hash.update(bytes);return hash.digest('hex');}
if(manifest.blocks!==undefined){
  if(!Array.isArray(manifest.blocks)||manifest.launcher!==undefined)throw Error('Invalid binary blocks');
  for(const name of manifest.blocks){
    if(typeof name!=='string'||!/^(?:[\w-]+\/)*[\w.-]+$/.test(name)||name.split('/').some(p=>p==='.'||p==='..')||
        Object.hasOwn(resources,name)||blocks.some(b=>b.name===name))throw Error('Invalid binary block path');
    const path=join(source,name),info=await lstat(path);
    if(!info.isFile()||!Number.isSafeInteger(info.size)||info.size<=0||resolve(path)===resolve(source,id+'.ape')||
        resolve(path)===resolve(shop,file))throw Error('Invalid binary block file');
    blocks.push({name,size:info.size,path});
  }
  if(blocks.length)format='ape/2';
}
if(manifest.launcher!==undefined){
  const value=manifest.launcher,entry=value.entry,args=value.args||[],display=value.display||'x11',renderer=value.renderer||'android';
  if(value.type!=='linux-arm64'||typeof entry!=='string'||!entry||entry.length>1024||/[\\\0]/.test(entry)||entry.split('/').some(p=>!p||p==='.'||p==='..')||
      (value.libc!==undefined&&!['glibc','bionic'].includes(value.libc))||
      (value.libc==='bionic'&&(display!=='x11'||value.presentation!==undefined||value.gpuTransport!==undefined))||
      (value.gpuTransport!==undefined && (value.gpuTransport!=='direct'||value.presentation!=='x11-or-native'||!['auto','android','android-compat','zink','software'].includes(renderer)))||
      (value.resize!==undefined && (value.resize!=='scale'||!value.presentation))||
      (value.presentation!==undefined && !(value.presentation==='native-texture'&&display==='terminal') && !(value.presentation==='x11-or-native'&&display==='x11'))||!['x11','terminal'].includes(display)||
      (['auto','gles-system','zink-system','zink-custom'].includes(renderer)?value.libc!=='bionic'&&value.presentation===undefined:!['android','android-compat','zink','software'].includes(renderer))||
      !Array.isArray(args)||args.length>128||args.some(s=>typeof s!=='string'||s.length>2048||s.includes('\0'))||args.reduce((n,s)=>n+s.length,0)>8192||manifest.widget===true)throw Error('Invalid Linux launcher');
  if(!(await lstat(join(source,'linux',entry))).isFile())throw Error('Missing Linux entry');
  temp=await mkdtemp(join(tmpdir(),'winoid-linux-ape-'));archive=join(temp,'linux.zip');
  const packer=fileURLToPath(new URL('./linux/pack_payload.py',import.meta.url));
  const info=JSON.parse(execFileSync('python3',[packer,join(source,'linux'),archive],{encoding:'utf8'}));
  metadata.launcher={type:'linux-arm64',libc:value.libc,entry,args,display,renderer,presentation:value.presentation,resize:value.resize,gpuTransport:value.gpuTransport,resource:'linux.zip',sha256:await digest(archive),size:(await stat(archive)).size,unpackedSize:info.unpackedSize};
  blocks.push({name:'linux.zip',size:metadata.launcher.size,path:archive});
  format='ape/2';
}
const raw = JSON.stringify({format,...metadata,widget:manifest.widget === true,html,resources,...(blocks.length?{blocks:blocks.map(({name,size})=>({name,size}))}:{})}) + '\n';
async function writePackage(path){
  if(!blocks.length)return writeFile(path,raw);
  const header=Buffer.from(raw),prefix=Buffer.alloc(8);prefix.write('APE2');prefix.writeUInt32LE(header.length,4);
  await writeFile(path,Buffer.concat([prefix,header]));
  for(const block of blocks)await pipeline(createReadStream(block.path),createWriteStream(path,{flags:'a'}));
}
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
  const output=join(source,id+'.ape');await writePackage(output);
  const listing=linkEntry({...manifest,...metadata,size:(await stat(output)).size,sha256:await digest(output)},category);
  await writeFile(join(dir,file),JSON.stringify(listing,null,2)+'\n');
} else await writePackage(join(dir,file));
if(temp)await rm(temp,{recursive:true,force:true});
if (option) await indexShop(dir);
console.log(join(dir,file));
