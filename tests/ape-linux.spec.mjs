import {test,expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';

const icon='data:image/png;base64,'+(await readFile('app/src/main/assets/www/assets/icons/linux-terminal.png')).toString('base64');
const clock=await readFile('apeshop/widgets/winoid.clock.ape','utf8');
test.beforeEach(async({page})=>{
  await page.addInitScript(()=>{
    if(window!==top)return;
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.language','"en"');
  });
  await page.route(/^https:\/\//,route=>route.abort());
  await page.goto('/');
  await expect(page.locator('[data-id="apeshop"]')).toBeVisible();
});
async function native(page){
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.linuxCalls=[];
    const request=XP.browserRequest,post=XP.browserPost;
    XP.browserRequest=async(type,data)=>{
      if(type==='arm64Runtime')return {supported:true,ready:true,phase:'ready'};
      if(type!=='apeLinux')return request(type,data);
      linuxCalls.push(data);
      if(data.action==='prepare')return {cached:false};
      return {ended:data.action==='stop',code:data.action==='stop'?0:null,distribution:'Ubuntu Base 24.04.5',
        renderer:'android',gpuReady:true,gpuRenderer:'virgl test device',log:'Linux app running',gpuLog:'WINOID_GPU_STAGE=virgl_protocol_ready'};
    };
    XP.browserPost=(type,data)=>{if(type==='apeLinux'){linuxCalls.push(data);return true;}return post(type,data);};
  });
}
async function install(page){
  await page.evaluate(async icon=>{
    const launcher={type:'linux-arm64',resource:'linux.zip',entry:'bin/start.sh',args:['argument with spaces'],
      display:'terminal',renderer:'android',sha256:'a'.repeat(64),size:1100000,unpackedSize:1200000};
    const header=new TextEncoder().encode(JSON.stringify({format:'ape/2',id:'example.linux',name:'Linux example',
      version:'1.0.0',description:'Generic Linux app',icon,html:'<p>Native Linux launcher</p>',launcher,blocks:[{name:'linux.zip',size:1100000}]}));
    const prefix=new Uint8Array(8);prefix.set([65,80,69,50]);new DataView(prefix.buffer).setUint32(4,header.length,true);
    await XP.ape.installFile(new Blob([prefix,header,new Uint8Array(1100000)]));
  },icon);
  const dialog=page.getByRole('dialog');
  await expect(dialog).toContainText('native programs can access Winoid app files');
  await dialog.getByRole('button',{name:'Install',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>XP.ape.entries().some(p=>p.id==='ape-example.linux'))).toBe(true);
}

test('installed Linux APE uses Ubuntu launcher, bounded upload and explicit stop',async({page})=>{
  await native(page);await install(page);
  await page.evaluate(()=>XP.launch('ape-example.linux'));
  const win=page.locator('[data-window-id="ape-example.linux"]');
  await expect(win.locator('iframe')).toHaveCount(0);
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect(win.getByRole('status')).toContainText('Ubuntu Base 24.04.5');
  const calls=await page.evaluate(()=>linuxCalls);
  expect(calls.find(c=>c.action==='prepare')).toMatchObject({appId:'example.linux',launcher:{type:'linux-arm64',entry:'bin/start.sh',args:['argument with spaces']}});
  expect(calls.filter(c=>c.action==='chunk').map(c=>c.offset)).toEqual([0,524288,1048576]);
  expect(calls.filter(c=>c.action==='chunk').every(c=>atob(c.data).length<=524288)).toBe(true);
  expect(calls.some(c=>c.action==='start')).toBe(true);
  await win.getByRole('button',{name:'Stop',exact:true}).click();
  await expect(win.getByRole('status')).toContainText('Exited, code 0');
  await win.locator('.win-close').click();
  expect(await page.evaluate(()=>linuxCalls.some(c=>c.action==='stop'))).toBe(true);
});

test('Linux launcher declaration survives desktop reload',async({page})=>{
  await install(page);await page.reload();await native(page);
  await expect.poll(()=>page.evaluate(()=>XP.ape.entries().some(p=>p.id==='ape-example.linux'))).toBe(true);
  await page.evaluate(()=>XP.launch('ape-example.linux'));
  const win=page.locator('[data-window-id="ape-example.linux"]');
  await expect(win.locator('.linux-ape-window')).toBeVisible();
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.some(c=>c.action==='start'))).toBe(true);
  await expect(win.getByRole('status')).toContainText('Ubuntu Base 24.04.5');
});

test('ordinary APEs keep their existing WebView runtime',async({page})=>{
  await native(page);
  const pkg={...JSON.parse(clock),id:'example.android',widget:false};
  await page.evaluate(raw=>XP.ape.install(raw),JSON.stringify(pkg));
  await page.getByRole('dialog').getByRole('button',{name:'Install',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>XP.ape.entries().some(p=>p.id==='ape-example.android'))).toBe(true);
  await page.evaluate(()=>XP.launch('ape-example.android'));
  await expect(page.locator('[data-window-id="ape-example.android"] iframe')).toBeVisible();
  expect(await page.evaluate(()=>linuxCalls)).toEqual([]);
});

test('invalid Linux manifest cannot start native code',async({page})=>{
  await native(page);
  const valid={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',renderer:'android',sha256:'a'.repeat(64),size:1,unpackedSize:1};
  const rejected=await page.evaluate(valid=>['../outside','/bin/sh','a\\b','a/../b'].map(entry=>{try{XP.validateLinuxLauncher({...valid,entry});return false;}catch{return true;}}),valid);
  expect(rejected).toEqual([true,true,true,true]);
  expect(await page.evaluate(()=>linuxCalls)).toEqual([]);
});
