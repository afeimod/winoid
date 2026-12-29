// Recreate a repository listing from a complete APE2 without rebuilding the game.
import {open, mkdir, readdir, rename, rm, mkdtemp, lstat} from 'node:fs/promises';
import {join,resolve} from 'node:path';
import {indexShop,shop,categoryName} from './index-ape.mjs';

const [source,category='games',name]=process.argv.slice(2);
if(!source || !categoryName.test(category) || !/^[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\.ape$/.test(name||''))
  throw Error('node tools/stage-ape2.mjs <full.ape> <category> <target.ape>');
const dir=join(shop,category),target=join(dir,name);
if(resolve(source)===target || resolve(source).startsWith(target+'.'))throw Error('Use a separate complete package');
const file=await open(source,'r');
const temp=await mkdtemp(join(shop,'../.winoid-ape-'));
try {
  const size=(await file.stat()).size;
  const partSize=32*1024*1024, count=Math.ceil(size/partSize);
  const part=i=>name+(i?'.'+i:'');
  const folder=join(temp,category);
  await mkdir(folder);
  const buffer=Buffer.alloc(partSize);
  for(let i=0;i<count;i++){
    const length=Math.min(size-i*partSize,partSize);
    let done=0;
    while(done<length){
      const {bytesRead}=await file.read(buffer,done,length-done,i*partSize+done);
      if(!bytesRead)throw Error('Incomplete APE2');
      done+=bytesRead;
    }
    if(!i && buffer.toString('ascii',0,4)!=='APE2')throw Error('Expected APE2');
    const out=await open(join(folder,part(i)),'wx');
    try { await out.writeFile(buffer.subarray(0,length)); } finally { await out.close(); }
  }
  if(await indexShop(temp)!==1)throw Error('Invalid package');
  await mkdir(dir,{recursive:true});
  if(!(await lstat(dir)).isDirectory())throw Error('Invalid category directory');
  const previous=(await readdir(dir)).filter(f=>f===name || f.startsWith(name+'.')&&/^\d+$/.test(f.slice(name.length+1)));
  // Move only files of this exact listing, restore them on duplicate ID or index failure.
  const backup=await mkdtemp(join(shop,'../.ape-backup-'));
  const moved=[],created=[];
  try {
    for(const f of previous){
      if(!(await lstat(join(dir,f))).isFile())throw Error('Invalid file '+f);
      await rename(join(dir,f),join(backup,f));moved.push(f);
    }
    for(let i=0;i<count;i++){
      const f=part(i);
      await rename(join(folder,f),join(dir,f));created.push(f);
    }
    await indexShop();
  }catch(error){
    for(const f of created)await rm(join(dir,f));
    for(const f of moved)await rename(join(backup,f),join(dir,f));
    await rm(backup,{recursive:true});
    throw error;
  }
  await rm(backup,{recursive:true});
  console.log(category+'/'+name,count+' parts',size+' bytes');
}finally{
  await file.close();await rm(temp,{recursive:true,force:true});
}
