import {test,expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';
import {createHash} from 'node:crypto';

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
    XP.nativeAvailable=true;window.linuxCalls=[];window.x11Opens=[];
    XP.linux.open=(kind,size)=>{x11Opens.push({kind,size});return true;};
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

test('Bionic Wine preserves libc and starts without preparing Ubuntu',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    XP.prepareArm64Runtime=()=>{throw Error('Bionic must not prepare Ubuntu');};
    const launcher={type:'linux-arm64',libc:'bionic',resource:'linux.zip',entry:'start.sh',args:[],
      display:'x11',renderer:'zink',sha256:'c'.repeat(64),size:8,unpackedSize:8};
    const payload={id:'example.bionic',name:'Bionic Wine',icon,launcher,resources:{'linux.zip':new Blob([new Uint8Array(8)])}};
    XP.launchLinuxApe(payload,async()=>payload);
  },icon);
  const win=page.locator('[data-window-id="ape-example.bionic"]');
  await expect(win).toContainText('Android Bionic ARM64EC');
  await expect(win.getByRole('button',{name:'GPU drivers',exact:true})).toBeVisible();
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Zink + system Vulkan',exact:true}).click();
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.some(c=>c.action==='start'))).toBe(true);
  expect(await page.evaluate(()=>linuxCalls.find(c=>c.action==='prepare').launcher.libc)).toBe('bionic');
  expect(await page.evaluate(()=>linuxCalls.find(c=>c.action==='prepare').launcher.renderer)).toBe('zink-system');
  await win.getByRole('button',{name:'Stop',exact:true}).click();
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

for(const displayMode of ['x11','native'])test('Bionic Wine restores '+displayMode+' presentation without Ubuntu',async({page})=>{
  await native(page);
  await page.evaluate(({icon,displayMode})=>{
    XP.prepareArm64Runtime=async()=>{throw Error('Bionic must not prepare Ubuntu');};
    window.bionicX11Opens=[];
    XP.linux.open=(kind,size)=>{bionicX11Opens.push({kind,size});return true;};
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeLinux'&&data.action==='wineSettingsGet')return {settings:{resolution:'auto'}};
      const result=await request(type,data);
      if(type==='apeLinux'&&['start','status'].includes(data.action))Object.assign(result,{frames:3,frameWidth:800,frameHeight:600});
      return result;
    };
    const post=XP.browserPost;
    XP.browserPost=(type,data)=>type==='apeLinuxLayout'?true:post(type,data);
    XP.saveSetting('linuxDisplay.winoid.wine-arm64ec',displayMode);
    const launcher={type:'linux-arm64',libc:'bionic',resource:'linux.zip',entry:'start.sh',args:[],
      display:'x11',presentation:'x11-or-native',resize:'scale',renderer:'auto',sha256:'c'.repeat(64),size:8,unpackedSize:8};
    const payload={id:'winoid.wine-arm64ec',name:'Bionic Wine',icon,launcher,resources:{'linux.zip':new Blob([new Uint8Array(8)])}};
    XP.launchLinuxApe(payload,async()=>payload);
  },{icon,displayMode});
  const win=page.locator('[data-window-id="ape-winoid.wine-arm64ec"]');
  await expect(win.locator('select[aria-label="Display mode"]')).toHaveValue(displayMode);
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.some(call=>call.action==='start'))).toBe(true);
  expect(await page.evaluate(()=>linuxCalls.find(call=>call.action==='prepare'))).toMatchObject({displayMode,launcher:{libc:'bionic',presentation:'x11-or-native'}});
  expect(await page.evaluate(()=>bionicX11Opens.length)).toBe(displayMode==='x11'?1:0);
  if(displayMode==='native')await expect(win.locator('.linux-texture')).toBeVisible();
  await win.getByRole('button',{name:'Stop',exact:true}).click();
});

test('invalid Linux manifest cannot start native code',async({page})=>{
  await native(page);
  const valid={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',renderer:'android',sha256:'a'.repeat(64),size:1,unpackedSize:1};
  const rejected=await page.evaluate(valid=>['../outside','/bin/sh','a\\b','a/../b'].map(entry=>{try{XP.validateLinuxLauncher({...valid,entry});return false;}catch{return true;}}),valid);
  expect(rejected).toEqual([true,true,true,true]);
  expect(await page.evaluate(()=>linuxCalls)).toEqual([]);
});

test('native Linux textures stay in the APE window, relay input and stop on close',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    const launcher={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',
      presentation:'native-texture',renderer:'software',sha256:'b'.repeat(64),size:8,unpackedSize:8};
    const payload={id:'example.texture',name:'Texture',icon,launcher,resources:{'linux.zip':new Blob([new Uint8Array(8)])}};
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&['start','status'].includes(data.action))Object.assign(result,{frames:4,frameWidth:1000,frameHeight:700});
      return result;
    };
    const post=XP.browserPost;
    XP.browserPost=(type,data)=>{if(type==='apeLinuxLayout'){window.layout=data;return true;}return post(type,data);};
    XP.launchLinuxApe(payload,async()=>payload);
  },icon);
  const win=page.locator('[data-window-id="ape-example.texture"]');
  await expect(win.getByText('Open X11 display')).toBeHidden();
  await win.getByText('Launch app',{exact:true}).click();
  const view=win.locator('.linux-texture');
  await expect(view).toBeVisible();
  await expect.poll(()=>page.evaluate(()=>window.layout?.visible)).toBe(true);
  const frame=await page.evaluate(()=>window.layout);
  expect(frame.rect.width).toBeGreaterThan(300);
  expect((await page.evaluate(()=>linuxCalls.find(c=>c.action==='start'))).height).toBeGreaterThanOrEqual(360);
  await view.click();await view.press('Enter');
  const commands=await page.evaluate(()=>linuxCalls.filter(c=>c.action==='input').map(c=>c.text).join(''));
  expect(commands).toMatch(/M (499|500) (349|350)/);
  expect(commands).toContain('B 1 1\n');expect(commands).toContain('B 1 0\n');expect(commands).toContain('K 65293 0\n');
  await win.getByText('Type text',{exact:true}).click();
  await page.locator('.xp-dialog-input').fill('中文输入');
  await page.getByRole('dialog').getByText('Type',{exact:true}).click();
  expect(await page.evaluate(()=>linuxCalls.some(c=>c.text==='T 中文输入\n'))).toBe(true);
  await win.locator('.win-close').click();
  expect(await page.evaluate(()=>linuxCalls.some(c=>c.action==='stop'))).toBe(true);
});

test.describe('adaptive Linux texture',()=>{
  test.use({viewport:{width:1280,height:800},deviceScaleFactor:2});
  test('GLES, resizing and pointer input use the physical content area',async({page})=>{
    await native(page);
    await page.evaluate(icon=>{
      const launcher={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',
        presentation:'native-texture',renderer:'gles-system',sha256:'b'.repeat(64),size:8,unpackedSize:8};
      const payload={id:'example.gles',name:'GPU Browser',icon,launcher,resources:{'linux.zip':new Blob([new Uint8Array(8)])}};
      const request=XP.browserRequest,post=XP.browserPost;
      let frameWidth,frameHeight,renderer;
      XP.browserRequest=async(type,data)=>{
        const result=await request(type,data);
        if(type==='apeLinux'){
          if(data.action==='prepare')renderer=data.launcher.renderer;
          if(data.action==='start'){frameWidth=data.width;frameHeight=data.height;}
          if(['start','status'].includes(data.action))Object.assign(result,{frames:4,frameWidth,frameHeight,renderer,gpuReady:renderer==='gles-system'});
        }
        return result;
      };
      XP.browserPost=(type,data)=>{
        if(type==='apeLinuxLayout')return true;
        if(type==='apeLinux'&&data.text?.startsWith('R '))[,frameWidth,frameHeight]=data.text.trim().split(' ').map(Number);
        return post(type,data);
      };
      XP.launchLinuxApe(payload,async()=>payload);
    },icon);
    const win=page.locator('[data-window-id="ape-example.gles"]'),view=win.locator('.linux-texture');
    const mode=win.getByRole('combobox',{name:'Renderer'}),quality=win.getByRole('combobox',{name:'Resolution'}),info=win.locator('.linux-frame-info');
    await expect(mode).toContainText('Android GPU · GLES');
    await win.getByText('Launch app',{exact:true}).click();
    await expect(view).toBeVisible();
    await expect(info).toContainText('GPU');
    const size=async ratio=>{
      const box=await view.boundingBox();
      return [Math.round(box.width*ratio),Math.round(box.height*ratio)];
    };
    const first=await size(2);
    expect(first[0]).toBeGreaterThan(1440);
    await expect(info).toHaveText('GPU · '+first.join('×'));
    await page.evaluate(()=>XP.getWindow('ape-example.gles').maximize());
    await expect(win).toHaveClass(/maximized/);
    await expect.poll(async()=>await info.textContent()==='GPU · '+(await size(2)).join('×')).toBe(true);
    await quality.click();await page.getByRole('option',{name:'50%'}).click();
    const [w,h]=await size(1);
    await expect(info).toHaveText('GPU · '+w+'×'+h);
    await view.click({position:{x:w-4,y:h-4}});
    const point=await page.evaluate(()=>linuxCalls.filter(c=>c.text?.startsWith('M ')).at(-1).text.split('\n')[0].split(' ').slice(1).map(Number));
    expect(Math.abs(point[0]-w+4)).toBeLessThan(2);
    expect(Math.abs(point[1]-h+4)).toBeLessThan(2);
    await win.getByText('Stop',{exact:true}).click();
    await mode.click();await page.getByRole('option',{name:'CPU compatibility'}).click();
    await win.getByText('Launch app',{exact:true}).click();
    await expect(info).toContainText('CPU');
    await win.locator('.win-close').click();
  });
});

test('global fixed native resolution survives window resizing without guest resize requests',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    const launcher={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',
      presentation:'native-texture',renderer:'gles-system',sha256:'b'.repeat(64),size:8,unpackedSize:8};
    const request=XP.browserRequest,post=XP.browserPost;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      if(type==='apeLinux'&&['start','status'].includes(data.action))
        return {...result,frames:4,frameWidth:1343,frameHeight:813,fixedResolution:true};
      return result;
    };
    XP.browserPost=(type,data)=>{if(type==='apeLinuxLayout'){window.layout=data;return true;}return post(type,data);};
    XP.launchLinuxApe({id:'example.fixed',name:'Fixed Wine',icon,launcher},async()=>{throw Error('unexpected read');});
  },icon);
  const win=page.locator('[data-window-id="ape-example.fixed"]');
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect(win.locator('.linux-frame-info')).toContainText('1343×813');
  await expect(win.getByRole('combobox',{name:'Resolution',exact:true})).toBeDisabled();
  await page.evaluate(()=>XP.getWindow('ape-example.fixed').maximize());
  await expect.poll(()=>page.evaluate(()=>window.layout?.rect.width||0)).toBeGreaterThan(900);
  await page.waitForTimeout(400);
  expect(await page.evaluate(()=>linuxCalls.filter(c=>c.text?.startsWith('R ')))).toEqual([]);
  await expect(win.locator('.linux-frame-info')).toContainText('1343×813');
  await win.locator('.win-close').click();
});

test('Wine initialization stays visible after the first frame and its elapsed time advances',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    const launcher={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',
      presentation:'native-texture',renderer:'software',sha256:'b'.repeat(64),size:8,unpackedSize:8};
    window.wineStage='prefix';
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      if(type==='apeLinux'&&['start','status'].includes(data.action))
        return {...result,frames:3,frameWidth:1024,frameHeight:768,wineStage:window.wineStage};
      return result;
    };
    const post=XP.browserPost;
    XP.browserPost=(type,data)=>type==='apeLinuxLayout'?true:post(type,data);
    XP.launchLinuxApe({id:'example.progress',name:'Wine progress',icon,launcher},async()=>{throw Error('unexpected read');});
  },icon);
  const win=page.locator('[data-window-id="ape-example.progress"]');
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect(win.locator('.linux-texture')).toBeVisible();
  await expect(win.getByRole('progressbar',{name:'Wine initialization progress'})).toBeVisible();
  await expect(win.locator('.linux-wine-progress')).toContainText('Creating Wine prefix');
  await expect(win.locator('.linux-wine-progress')).toContainText(/[1-9]\d* s/);
  await expect(win.locator('.linux-ape-log')).toBeVisible();
  for(const [stage,label] of [['registry','Configuring registry'],['opengl','Verifying Wine OpenGL'],
    ['vulkan','Verifying Wine Vulkan presentation'],['d3d','Verifying Direct3D pixel readback']]){
    await page.evaluate(stage=>window.wineStage=stage,stage);
    await expect(win.locator('.linux-wine-progress')).toContainText(label);
    await expect(win.locator('.linux-ape-log')).toBeVisible();
  }
  await page.evaluate(()=>window.wineStage='ready');
  await expect(win.locator('.linux-wine-progress')).toBeHidden();
  await expect(win.locator('.linux-texture')).toBeVisible();
  await win.locator('.win-close').click();
});

test('cached native GPU launch skips archive reads and preserves explicit driver selection',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    const launcher={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'terminal',
      presentation:'native-texture',renderer:'auto',sha256:'b'.repeat(64),size:8,unpackedSize:8};
    const payload={id:'example.cached',name:'Cached browser',icon,launcher};
    window.reads=0;
    window.launchCached=()=>{XP.launchLinuxApe(payload,async()=>{reads++;throw Error('unexpected package read');});};
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      if(type==='apeLinux'&&data.action==='start')throw Object.assign(Error(),{code:'linux_gpu_unavailable'});
      return result;
    };
    XP.openGpuDrivers=use=>use({name:'Selected test driver'});
    launchCached();
  },icon);
  const win=page.locator('[data-window-id="ape-example.cached"]');
  const renderer=win.locator('select[aria-label=Renderer]');
  await expect(renderer).toHaveValue('auto');
  expect(await renderer.locator('option').evaluateAll(items=>items.map(o=>o.value))).toEqual(['auto','gles-system','zink-system','zink-custom','software']);
  await win.getByText('GPU drivers',{exact:true}).click();
  await expect(renderer).toHaveValue('zink-custom');
  await win.getByText('Launch app',{exact:true}).click();
  await expect(win.getByRole('status')).toContainText('GPU initialization failed');
  expect(await page.evaluate(()=>reads)).toBe(0);
  expect(await page.evaluate(()=>linuxCalls.filter(c=>c.action==='prepare').map(c=>c.launcher.renderer))).toEqual(['zink-custom']);
  expect(await page.evaluate(()=>linuxCalls.some(c=>c.action==='chunk'))).toBe(false);
  await win.locator('.win-close').click();
  await expect(win).toHaveCount(0);
  await page.evaluate(()=>launchCached());
  await expect(renderer).toHaveValue('zink-custom');
});

test('LinBoxWeb defaults to X11 and remembers native display and Mesa selection',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    const launcher={type:'linux-arm64',resource:'linux.zip',entry:'start.sh',args:[],display:'x11',
      presentation:'x11-or-native',renderer:'auto',sha256:'b'.repeat(64),size:8,unpackedSize:8};
    const payload={id:'example.linbox',name:'LinBoxWeb',icon,launcher};
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      if(type==='apeLinux'&&['start','status'].includes(data.action))
        return {...result,renderer:'zink',gpuReady:false,chromiumFeatures:{gpu_compositing:'disabled_software'}};
      return result;
    };
    window.launchLinBox=()=>XP.launchLinuxApe(payload,async()=>{throw Error('unexpected package read');});
    launchLinBox();
  },icon);
  const win=page.locator('[data-window-id="ape-example.linbox"]');
  const display=win.locator('select[aria-label="Display mode"]'),renderer=win.locator('select[aria-label="Renderer"]');
  await expect(display).toHaveValue('x11');
  await expect(renderer).toHaveValue('auto');
  await expect(renderer).toContainText('Mesa Freedreno · KGSL');
  await expect(renderer).toContainText('Mesa Zink + Turnip');
  await expect(renderer).toContainText('Wrapper / AdrenoTools');
  expect(await renderer.locator('option').evaluateAll(options=>options.map(o=>o.value))).toEqual(
    ['auto','android','zink','gles-system','zink-system','zink-custom','android-compat','software']);
  await expect(win.getByRole('button',{name:'Open X11 display'})).toBeVisible();
  await expect(win.getByRole('combobox',{name:'Resolution'})).toBeHidden();
  await win.getByRole('button',{name:'Launch app'}).click();
  await expect(win.getByRole('status')).toContainText('GPU acceleration inactive');
  let calls=await page.evaluate(()=>linuxCalls);
  expect(calls.find(c=>c.action==='prepare')).toMatchObject({displayMode:'x11',launcher:{renderer:'auto'}});
  expect(calls.find(c=>c.action==='start')).not.toHaveProperty('width');
  expect(calls.find(c=>c.action==='start')).not.toHaveProperty('height');
  await win.getByRole('button',{name:'Stop',exact:true}).click();
  await win.getByRole('combobox',{name:'Display mode'}).click();await page.getByRole('option',{name:'Native display'}).click();
  await win.getByRole('combobox',{name:'Renderer'}).click();await page.getByRole('option',{name:'Mesa Zink + Turnip'}).click();
  await expect(win.getByRole('button',{name:'Open X11 display',includeHidden:true})).toBeHidden();
  await win.getByRole('button',{name:'Launch app'}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.filter(c=>c.action==='start').length)).toBe(2);
  calls=await page.evaluate(()=>linuxCalls);
  expect(calls.findLast(c=>c.action==='prepare')).toMatchObject({displayMode:'native',launcher:{renderer:'zink'}});
  const start=calls.findLast(c=>c.action==='start');
  expect(start.width).toBeGreaterThanOrEqual(640);expect(start.height).toBeGreaterThanOrEqual(360);
  await win.locator('.win-close').click();await expect(win).toHaveCount(0);
  await page.evaluate(()=>launchLinBox());
  await expect(display).toHaveValue('native');await expect(renderer).toHaveValue('zink');
});

test('Wine preserves its virtual desktop while the native view scales and reports WGL',async({page})=>{
  await native(page);
  const manifest=JSON.parse(await readFile('tools/wine-arm64ec/manifest.json','utf8'));
  await page.evaluate(({icon,manifest})=>{
    const launcher={...manifest.launcher,resource:'linux.zip',args:[],sha256:'b'.repeat(64),size:8,unpackedSize:8};
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      if(type==='apeLinux'&&['start','status'].includes(data.action))
        return {...result,renderer:'zink-custom',driver:{loader:'wrapper'},gpuReady:false,wineGL:'failed',
          frames:2,frameWidth:1024,frameHeight:720};
      return result;
    };
    XP.openGpuDrivers=select=>select({loader:'wrapper',name:'Wrapper'});
    XP.launchLinuxApe({...manifest,icon,launcher},async()=>{throw Error('unexpected package read');});
  },{icon,manifest});
  const win=page.locator('[data-window-id="ape-winoid.wine-arm64ec"]');
  const renderer=win.locator('select[aria-label="Renderer"]'),backend=win.locator('select[aria-label="OpenGL transport"]');
  await expect(renderer).toHaveValue('auto');
  await expect(backend).toHaveValue('direct');
  await win.getByRole('combobox',{name:'Renderer'}).click();
  await page.getByRole('option',{name:'Mesa Zink + Turnip',exact:true}).click();
  await win.getByRole('button',{name:'Launch app'}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.find(c=>c.action==='prepare')?.launcher)).toMatchObject({renderer:'zink',gpuTransport:'direct'});
  await win.getByRole('button',{name:'Stop',exact:true}).click();
  await win.getByRole('combobox',{name:'Display mode'}).click();
  await page.getByRole('option',{name:'Native display'}).click();
  await win.getByText('GPU drivers',{exact:true}).click();
  await expect(renderer).toHaveValue('zink-custom');
  await expect(backend).toHaveValue('direct');
  await expect(renderer).toContainText('Mesa Freedreno');
  await win.getByRole('button',{name:'Launch app'}).click();
  await expect(win.locator('.linux-frame-info')).toContainText('GPU inactive');
  await expect(win.locator('.linux-frame-info')).toHaveAttribute('title',/wrapper/);
  await expect(win.locator('.linux-quality')).toHaveCount(0);
  await page.setViewportSize({width:900,height:540});
  await page.waitForTimeout(550);
  const calls=await page.evaluate(()=>linuxCalls);
  expect(calls.findLast(c=>c.action==='prepare')).toMatchObject({displayMode:'native',launcher:{renderer:'zink-custom',gpuTransport:'direct',resize:'scale'}});
  expect(calls.some(c=>c.action==='input'&&c.text.startsWith('R '))).toBe(false);
});

test('Wine native touch forwards double taps and two-finger right-clicks',async({page})=>{
  await native(page);
  await page.evaluate(icon=>{
    const id='winoid.wine-arm64ec';
    XP.saveSetting('linuxDisplay.'+id,'native');
    XP.saveSetting('inputMode','direct');
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const result=await request(type,data);
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      return {...result,frames:1,frameWidth:1343,frameHeight:813};
    };
    XP.launchLinuxApe({id,name:'Wine',icon,launcher:{type:'linux-arm64',resource:'linux.zip',entry:'start.sh',
      display:'x11',presentation:'x11-or-native',resize:'scale',renderer:'auto',args:[],sha256:'a'.repeat(64),
      size:1,unpackedSize:1}},async()=>{throw Error('unexpected package read');});
  },icon);
  const win=page.locator('[data-window-id="ape-winoid.wine-arm64ec"]');
  await win.getByRole('button',{name:'Launch app'}).click();
  const screen=win.locator('.linux-texture');
  await expect(screen).toBeVisible();
  const r=await screen.boundingBox();
  const a={id:1,x:Math.round(r.x+r.width/2),y:Math.round(r.y+r.height/2)};
  const b={...a,id:2,x:a.x+40};
  const cdp=await page.context().newCDPSession(page);
  const touch=(type,...touchPoints)=>cdp.send('Input.dispatchTouchEvent',{type,touchPoints});
  const inputs=()=>page.evaluate(()=>linuxCalls.filter(c=>c.action==='input').map(c=>c.text));
  const clear=()=>page.evaluate(()=>linuxCalls.length=0);
  const center=/^M (67[0-3]) (40[5-8])\n/;
  await touch('touchStart',a);await touch('touchEnd');
  await touch('touchStart',{...a,x:a.x+7,y:a.y+3});await touch('touchEnd');
  const taps=await inputs();
  expect(taps).toHaveLength(2);
  expect(taps[0]).toMatch(center);
  expect(taps).toEqual([taps[0],taps[0]]);
  expect(taps[0]).toContain('\nB 1 1\nB 1 0\n');

  await clear();
  await touch('touchStart',a);await touch('touchStart',a,b);
  await touch('touchEnd',b);expect(await inputs()).toEqual([]);
  await touch('touchEnd');
  const right=taps[0].replace(/B 1 /g,'B 3 ');
  expect(await inputs()).toEqual([right]);

  await clear();
  await touch('touchStart',a,b);await touch('touchMove',{...a,x:a.x+30},b);await touch('touchEnd');
  await touch('touchStart',a,b);await touch('touchCancel');
  await touch('touchStart',a,b,{...b,id:3,x:b.x+40});await touch('touchEnd');
  expect(await inputs()).toEqual([]);

  await touch('touchStart',a);await touch('touchMove',{...a,y:a.y+30});await touch('touchEnd');
  expect(await inputs()).toEqual([taps[0].replace(/B 1 /g,'B 4 ')]);
  await clear();
  await page.mouse.move(a.x,a.y);await page.mouse.down({button:'right'});await page.mouse.up({button:'right'});
  expect((await inputs()).join('')).toMatch(/B 3 1\n(?:M \d+ \d+\n)?B 3 0\n/);

  await page.evaluate(({x,y})=>{
    XP.desktopInput({action:'setting',name:'mouseControlMode',value:'trackpad'});
    XP.desktopInput({action:'pointer',type:'move',x,y});
  },a);
  await clear();
  await page.evaluate(points=>{
    XP.deviceInfo={trustedPointer:true};
    for(const [type,active,changed] of [['start',[points[0]],[points[0]]],['start',points,[points[1]]],
      ['end',[points[1]],[points[0]]],['end',[],[points[1]]]])XP.desktopInput({action:'touch',type,points:active,changed});
  },[a,b]);
  expect(await inputs()).toEqual([right]);
});

test('Wine release APE installs, reloads and transfers its verified linux.zip',async({page})=>{
  test.skip(!process.env.WINE_APE,'Set WINE_APE to exercise the packaged Wine release.');
  test.setTimeout(120000);
  const bytes=await readFile(process.env.WINE_APE);
  expect(bytes.subarray(0,4).toString()).toBe('APE2');
  const metadata=JSON.parse(bytes.subarray(8,8+bytes.readUInt32LE(4)).toString());
  expect(['winoid.wine-arm64ec','winoid.proton10-arm64ec']).toContain(metadata.id);
  const appId='ape-'+metadata.id;
  const hash=createHash('sha256');
  let transferredBytes=0;
  await page.exposeFunction('wineChunk',data=>{
    const chunk=Buffer.from(data,'base64');
    transferredBytes+=chunk.length;
    hash.update(chunk);
  });
  await page.exposeFunction('wineDigest',()=>hash.digest('hex'));
  await page.evaluate(()=>XP.launch('apeshop'));
  await page.locator('.ape-shop input[type=file]').setInputFiles(process.env.WINE_APE);
  const dialog=page.getByRole('dialog');
  await expect(dialog).toContainText(metadata.id,{timeout:30000});
  await dialog.getByRole('button',{name:'Install',exact:true}).click();
  await expect(page.locator('.ape-job[data-done]')).toContainText('Installation complete',{timeout:30000});
  await page.reload();
  await expect.poll(()=>page.evaluate(id=>XP.ape.entries().some(p=>p.id===id),appId)).toBe(true);
  await native(page);
  await page.evaluate(appId=>{
    const bridge=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeLinux'&&data.action==='chunk'){
        await window.wineChunk(data.data);
        return {};
      }
      if(type==='apeLinux'&&data.action==='start'){
        window.transferred=await window.wineDigest();
      }
      return bridge(type,data);
    };
    XP.launch(appId);
  },appId);
  const win=page.locator('[data-window-id="'+appId+'"]');
  await win.getByRole('button',{name:'Launch app'}).click();
  await expect.poll(()=>page.evaluate(()=>window.transferred),{timeout:60000}).toBeTruthy();
  const result=await page.evaluate(()=>({launcher:linuxCalls.find(c=>c.action==='prepare').launcher,actual:transferred}));
  expect(result.launcher).toMatchObject({renderer:'auto',presentation:'x11-or-native',entry:metadata.launcher.entry,resize:'scale'});
  expect(result.launcher.gpuTransport).toBe(metadata.launcher.gpuTransport);
  expect(transferredBytes).toBe(metadata.launcher.size);
  expect(result.actual).toBe(result.launcher.sha256);
});

for(const displayMode of ['native','x11'])test('Wine '+displayMode+' window uses the configured resolution',async({page})=>{
  await native(page);
  const manifest=JSON.parse(await readFile('tools/wine-arm64ec/manifest.json','utf8'));
  await page.evaluate(({icon,manifest,displayMode})=>{
    XP.saveSetting('linuxDisplay.'+manifest.id,displayMode);
    window.wineX11Sizes=[];
    XP.linux.open=(kind,size)=>{wineX11Sizes.push({kind,size});return {};};
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeLinux'&&data.action==='wineSettingsGet')return {settings:{resolution:'1343x813'}};
      if(type==='apeLinux'&&data.action==='prepare')return {cached:true};
      const result=await request(type,data);
      if(type==='apeLinux'&&['start','status'].includes(data.action))return {...result,
        frames:2,frameWidth:1343,frameHeight:813,fixedResolution:true,wineResolution:'1343x813'};
      return result;
    };
    XP.launchLinuxApe({...manifest,icon,launcher:{...manifest.launcher,resource:'linux.zip',args:[],sha256:'b'.repeat(64),size:8,unpackedSize:8}},async()=>{});
  },{icon,manifest,displayMode});
  const win=page.locator('[data-window-id="ape-winoid.wine-arm64ec"]');
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.some(c=>c.action==='start'))).toBe(true);
  if(displayMode==='native'){
    await expect(win.locator('.linux-texture')).toBeVisible();
    const ratio=await win.locator('.linux-texture').evaluate(el=>{const r=el.getBoundingClientRect();return r.width/r.height;});
    expect(ratio).toBeCloseTo(1343/813,1);
  }else{
    await expect.poll(()=>page.evaluate(()=>wineX11Sizes)).toContainEqual({kind:'x11',size:{width:1343,height:813}});
  }
});


for(const flavor of ['wine','proton10'])test('Bionic '+flavor+' shares VirGL and Android native driver choices',async({page})=>{
  await native(page);
  await page.evaluate(({icon,flavor})=>{
    XP.prepareArm64Runtime=async()=>{throw Error('Bionic must not prepare Ubuntu for Android GLES');};
    XP.openGpuDrivers=use=>use({loader:'system',name:'Android native driver'});
    const launcher={type:'linux-arm64',libc:'bionic',resource:'linux.zip',entry:'start.sh',args:[],
      display:'x11',presentation:'x11-or-native',renderer:'auto',sha256:'c'.repeat(64),size:8,unpackedSize:8};
    const payload={id:'example.'+flavor,name:flavor,icon,launcher,resources:{'linux.zip':new Blob([new Uint8Array(8)])}};
    XP.launchLinuxApe(payload,async()=>payload);
  },{icon,flavor});
  const win=page.locator('[data-window-id="ape-example.'+flavor+'"]');
  const renderer=win.locator('select[aria-label="Renderer"]'),transport=win.locator('select[aria-label="OpenGL transport"]');
  await expect(transport).toHaveValue('direct');
  await expect(transport).toContainText('VirGL');
  await expect(renderer).toContainText('Android GPU · GLES');
  await transport.selectOption('virpipe',{force:true});
  await win.getByRole('button',{name:'GPU drivers',exact:true}).click();
  await expect(renderer).toHaveValue('gles-system');
  await expect(transport).toHaveValue('virpipe');
  await win.getByRole('button',{name:'Launch app',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>linuxCalls.find(c=>c.action==='prepare')?.launcher)).toMatchObject({
    libc:'bionic',renderer:'gles-system',gpuTransport:'virpipe'});
  await win.getByRole('button',{name:'Stop',exact:true}).click();
  await transport.selectOption('direct',{force:true});
  await expect(renderer).toHaveValue('zink-system');
  await win.getByRole('button',{name:'GPU drivers',exact:true}).click();
  await expect(renderer).toHaveValue('zink-system');
  await expect(transport).toHaveValue('direct');
  await renderer.selectOption('gles-system',{force:true});
  await expect(transport).toHaveValue('virpipe');
});
