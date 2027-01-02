import {test,expect} from '@playwright/test';
import {open} from 'node:fs/promises';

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

async function setup(page,{cached=false}={}){
  await page.evaluate(({cached})=>{
    window.mcCalls=[];
    XP.nativeAvailable=true;
    const request=XP.browserRequest,post=XP.browserPost;
    XP.browserRequest=async(type,data)=>{
      if(type==='arm64Runtime')return {supported:true,ready:true,phase:'ready'};
      if(type!=='apeMinecraft')return request(type,data);
      mcCalls.push(data);
      if(data.action==='prepare')return {cached};
      if(data.action==='status')return {ended:false,frames:1,locked:false,fps:27.4,log:'Minecraft test runtime ready'};
      return {};
    };
    XP.browserPost=(type,data)=>{if(type==='apeMinecraft'){mcCalls.push(data);return true;}return post(type,data);};
    const pkg={id:'winoid.minecraft',name:'Minecraft',version:'1.0.0',icon:'linux-terminal'};
    XP.launchMinecraft(pkg,async()=>({resources:{'minecraft.zip':new Blob([new Uint8Array(1100000)])}}));
  },{cached});
  await page.route('**/ape-minecraft/frame?**',route=>route.fulfill({status:200,headers:{'X-Sequence':'1'},body:Buffer.alloc(640*480*4,255)}));
}

test('native Minecraft presentation skips browser RGBA transfer and reports separate FPS',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    window.mcLayouts=[];
    const request=XP.browserRequest,post=XP.browserPost;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='start'){mcCalls.push(data);return {display:'native-texture'};}
      if(type==='apeMinecraft'&&data.action==='status')return {ended:false,frames:12,mode:'android',fps:83.4,frameWidth:960,frameHeight:540,displayMetrics:{fps:59.8}};
      return request(type,data);
    };
    XP.browserPost=(type,data)=>{if(type==='apeMinecraftLayout'){mcLayouts.push(data);return true;}return post(type,data);};
  });
  let fetches=0;await page.route('**/ape-minecraft/frame?**',route=>{fetches++;return route.abort();});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await expect(win.locator('.mc-fps')).toHaveText('83.4 FPS / 59.8 display');
  await expect.poll(()=>page.evaluate(()=>mcLayouts.length)).toBeGreaterThan(0);
  const start=await page.evaluate(()=>mcCalls.find(c=>c.action==='start'));
  expect(start.nativeDisplay).toBe(true);expect(start.readback).toBe('async');expect(fetches).toBe(0);
  await win.getByRole('button',{name:'Display settings',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>mcLayouts.at(-1).occluders.length)).toBeGreaterThan(0);
});

test('native presentation keeps stable canvas dimensions without creating a browser drawing surface',async({page})=>{
  await page.evaluate(()=>{
    const context=HTMLCanvasElement.prototype.getContext;
    window.mcContextCalls=0;
    HTMLCanvasElement.prototype.getContext=function(...args){if(this.matches('.mc-screen'))mcContextCalls++;return context.apply(this,args);};
  });
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    window.mcDimensionWrites=0;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='start')return {display:'native-texture'};
      if(type==='apeMinecraft'&&data.action==='status')return {ended:false,frames:12,fps:60,frameWidth:1280,frameHeight:720};
      return request(type,data);
    };
    new MutationObserver(records=>{mcDimensionWrites+=records.length;}).observe(document.querySelector('.mc-screen'),{attributes:true,attributeFilter:['width','height']});
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await expect(win.locator('canvas')).toHaveAttribute('width','1280');
  await page.waitForTimeout(850);
  expect(await page.evaluate(()=>({contexts:mcContextCalls,dimensions:mcDimensionWrites}))).toEqual({contexts:0,dimensions:2});
});

for(const locked of [false,true])for(const pointerType of ['touch','mouse']){
  test('held floating WASD survives repeated '+pointerType+' look and capture loss (locked='+locked+')',async({page})=>{
    await setup(page,{cached:true});
    await page.evaluate(locked=>{
      const request=XP.browserRequest;
      XP.browserRequest=async(type,data)=>type==='apeMinecraft'&&data.action==='status'
        ?{ended:false,frames:1,locked,fps:60}:request(type,data);
    },locked);
    const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
    await win.getByRole('button',{name:'Launch game',exact:true}).click();
    await expect(win.locator('.mc-overlay')).toBeHidden();
    const result=await page.evaluate(({pointerType,locked})=>{
      const canvas=document.querySelector('.mc-screen'),r=canvas.getBoundingClientRect();
      canvas.focus();mcCalls.length=0;
      const key=(androidKey,type)=>XP.desktopInput({action:'key',type,androidKey,apeTarget:'ape-winoid.minecraft'});
      const fire=(type,id=17,dx=0)=>canvas.dispatchEvent(new PointerEvent(type,{pointerId:id,pointerType,clientX:r.x+60+dx,clientY:r.y+80,button:0,bubbles:true}));
      const state=()=>{const down=new Set();for(const c of mcCalls){if(c.op===6)down.add(c.x);if(c.op===7)down.delete(c.x);if(c.op===11)down.clear();}return [...down].sort();};
      key('W','down');key('A','down');
      const during=[];
      for(let i=0;i<6;i++){
        fire('pointerdown');fire('pointermove',17,30);
        // A different contact cannot cancel the owned look/drag gesture.
        fire('pointercancel',99);fire('lostpointercapture',99);
        const before=mcCalls.filter(c=>c.op===1).length;fire('pointermove',17,50);
        if(mcCalls.filter(c=>c.op===1).length!==before+1)throw Error('Unrelated pointer stole the gesture');
        fire(i%2?'pointercancel':'pointerup');fire('lostpointercapture');
        during.push(state());
        if(i===2){key('W','up');key('W','down');}
      }
      const mouseUps=mcCalls.filter(c=>c.op===3).length;
      key('W','up');key('A','up');
      const after=state();
      key('W','down');canvas.blur();
      return {during,after,mouseUps,releasedOnBlur:state(),resetCount:mcCalls.filter(c=>c.op===11).length};
    },{pointerType,locked});
    expect(result.during).toEqual(Array(6).fill([65,87]));
    expect(result.after).toEqual([]);
    expect(result.mouseUps).toBe(pointerType==='mouse'||!locked?6:0);
    expect(result.releasedOnBlur).toEqual([]);
    expect(result.resetCount).toBe(1);
  });
}

test('real touch capture ending does not release a floating movement key',async({page})=>{
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await win.locator('canvas').focus();
  await page.evaluate(()=>{
    mcCalls.length=0;window.mcCaptureLosses=0;
    document.querySelector('.mc-screen').addEventListener('lostpointercapture',()=>mcCaptureLosses++);
    XP.desktopInput({action:'key',type:'down',androidKey:'W',apeTarget:'ape-winoid.minecraft'});
  });
  const r=await win.locator('canvas').boundingBox(),client=await page.context().newCDPSession(page);
  for(let i=0;i<4;i++){
    const touch={x:r.x+r.width/2,y:r.y+r.height/2,id:1};
    await client.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[touch]});
    await client.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{...touch,x:touch.x+40}]});
    await client.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
  }
  await expect.poll(()=>page.evaluate(()=>mcCaptureLosses)).toBe(4);
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.op===11||c.op===7))).toEqual([]);
  await page.evaluate(()=>XP.desktopInput({action:'key',type:'up',androidKey:'W',apeTarget:'ape-winoid.minecraft'}));
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.op===6||c.op===7).map(c=>[c.op,c.x]))).toEqual([[6,87],[7,87]]);
  await client.detach();
});

test('Android GPU uses the system GLES mode and keeps its selection after failure',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status')return {ended:true,code:1,mode:'gles-system',frames:0,log:'System GLES context failed'};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Android GPU (system GLES)',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-log')).toContainText('System GLES context failed');
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['gles-system']);
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe('gles-system');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['gles-system','gles-system']);
});

test('native Minecraft layout survives desktop focus, occlusion and minimize/restore',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    window.mcLayouts=[];
    const request=XP.browserRequest,post=XP.browserPost;
    XP.browserRequest=async(type,data)=>type==='apeMinecraft'&&data.action==='start'
      ?{display:'native-texture'}:request(type,data);
    XP.browserPost=(type,data)=>{if(type==='apeMinecraftLayout'){mcLayouts.push(data);return true;}return post(type,data);};
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await win.locator('canvas').focus();
  await page.locator('#desktop').dispatchEvent('pointerdown',{button:0,pointerId:9,pointerType:'mouse'});
  await expect(win).toHaveClass(/inactive/);
  await expect.poll(()=>page.evaluate(()=>mcLayouts.at(-1)?.visible)).toBe(true);
  await expect.poll(()=>page.evaluate(()=>mcCalls.some(c=>c.action==='input'&&c.op===11))).toBe(true);
  await page.evaluate(()=>XP.openWindow({id:'mc-cover',title:'Cover',x:150,y:180,width:340,height:240,content:XP.element('div','','Cover')}));
  await expect.poll(()=>page.evaluate(()=>mcLayouts.at(-1)?.occluders.length)).toBeGreaterThan(0);
  expect(await page.evaluate(()=>mcLayouts.at(-1).visible)).toBe(true);
  await page.evaluate(()=>XP.getWindow('mc-cover').close());
  await expect.poll(()=>page.evaluate(()=>mcLayouts.at(-1)?.occluders.length)).toBe(0);
  await page.evaluate(()=>XP.getWindow('ape-winoid.minecraft').minimize());
  await expect.poll(()=>page.evaluate(()=>mcLayouts.at(-1)?.visible)).toBe(false);
  await page.evaluate(()=>XP.getWindow('ape-winoid.minecraft').focus());
  await expect.poll(()=>page.evaluate(()=>mcLayouts.at(-1)?.visible)).toBe(true);
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.some(c=>c.action==='stop'))).toBe(false);
});

test('Bionic system Vulkan is an explicit saved choice with a Canvas escape hatch',async({page})=>{
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Bionic Zink + system Vulkan',exact:true}).click();
  await win.getByRole('combobox',{name:'Presentation',exact:true}).click();
  await page.getByRole('option',{name:'Canvas compatibility display',exact:true}).click();
  await win.getByRole('combobox',{name:'Frame readback',exact:true}).click();
  await page.getByRole('option',{name:'Sync compatibility readback',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.find(c=>c.action==='start'))).toMatchObject({renderer:'zink-system',nativeDisplay:false,readback:'sync'});
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions'))).toMatchObject({renderer:'zink-system',display:'web',readback:'sync'});
});

test('cold Minecraft launch waits for Linux progress before reading or uploading game data',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    window.runtimeReady=false;window.runtimeCalls=[];
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='arm64Runtime'){
        runtimeCalls.push(data.action);
        return runtimeReady?{supported:true,ready:true,phase:'ready'}:
          {supported:true,ready:false,phase:'preparing',step:'ubuntu',completedBytes:25,totalBytes:100};
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('Extracting Ubuntu ARM64 · 25%');
  expect(await page.evaluate(()=>mcCalls)).toEqual([]);
  await expect.poll(()=>page.evaluate(()=>runtimeCalls.includes('state'))).toBe(true);
  await page.evaluate(()=>{runtimeReady=true;});
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.some(c=>c.action==='start'))).toBe(true);
});

test('Linux preparation failure stays visible and never starts Java',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='arm64Runtime')return {supported:true,ready:false,phase:'failed',step:'ubuntu',error:'linux_prepare_failed',detail:'FileSystemException: link: Permission denied'};
      if(type==='apeMinecraft'&&data.action==='diagnostics')return {runtimePreparation:{phase:'failed',step:'ubuntu',detail:'FileSystemException: link: Permission denied'}};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-log')).toContainText('Permission denied');
  await expect(win.getByRole('button',{name:'Copy full diagnostics',exact:true})).toBeVisible();
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.some(c=>c.action==='start'||c.action==='chunk'))).toBe(false);
});

test('Minecraft display settings remain reachable in a narrow running window',async({page})=>{
  await page.setViewportSize({width:440,height:720});
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await expect(win.getByRole('combobox',{name:'Renderer',exact:true})).toBeVisible();
  await expect(win.getByRole('combobox',{name:'Resolution',exact:true})).toBeVisible();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  const settings=win.getByRole('button',{name:'Display settings',exact:true});
  await settings.click();
  await expect(win.getByRole('combobox',{name:'Renderer',exact:true})).toBeVisible();
  await expect(win.getByRole('combobox',{name:'Resolution',exact:true})).toBeVisible();
  await settings.click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
});

test('closing Minecraft during Linux preparation prevents a late game launch',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>type==='arm64Runtime'?{supported:true,ready:false,phase:'preparing',step:'graphics'}:request(type,data);
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('Extracting graphics libraries');
  await win.locator('.win-close').click();
  await page.waitForTimeout(650);
  expect(await page.evaluate(()=>mcCalls.some(c=>c.action==='start'||c.action==='chunk'))).toBe(false);
});

test('Minecraft streams bounded chunks, draws a frame, forwards input and stops on close',async({page})=>{
  const errors=[];page.on('pageerror',error=>errors.push(error.message));
  await setup(page);
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await expect(win.locator('.mc-fps')).toHaveText('27.4 FPS');
  const calls=await page.evaluate(()=>mcCalls);
  expect(calls.find(c=>c.action==='prepare').size).toBe(1100000);
  const chunks=calls.filter(c=>c.action==='chunk');
  expect(chunks.map(c=>c.offset)).toEqual([0,524288,1048576]);
  expect(chunks.every(c=>atob(c.data).length<=524288)).toBe(true);
  expect(calls.find(c=>c.action==='start')).toMatchObject({username:'Player',memory:1536});
  await win.locator('canvas').focus();
  await page.keyboard.press('w');
  await expect.poll(()=>page.evaluate(()=>mcCalls.filter(c=>[6,7,9].includes(c.op)).map(c=>[c.op,c.x]))).toEqual([[6,87],[9,119],[7,87]]);
  await win.getByRole('button',{name:'Fullscreen',exact:true}).click();
  await expect(win).toHaveClass(/desktop-fullscreen/);
  await expect(win.getByRole('button',{name:'Fullscreen',exact:true})).toBeVisible();
  await win.getByRole('button',{name:'Fullscreen',exact:true}).click();
  await win.locator('.win-close').click();
  await expect.poll(()=>page.evaluate(()=>mcCalls.some(c=>c.action==='stop'))).toBe(true);
  expect(errors).toEqual([]);
});

test('Minecraft reuses validated cache and exposes runtime errors',async({page})=>{
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.some(c=>c.action==='chunk'))).toBe(false);
  await win.getByRole('button',{name:'Launch log',exact:true}).click();
  await expect(win.locator('.mc-log')).toBeVisible();
  await expect(win.locator('.mc-log')).toContainText('Minecraft test runtime ready');
  await page.waitForTimeout(150);
  await expect(win.locator('.mc-log')).toBeVisible();
});

test('browser preview explains missing Android support without launching',async({page})=>{
  await page.evaluate(()=>XP.launchMinecraft({id:'winoid.minecraft',name:'Minecraft',icon:'linux-terminal'},async()=>({})));
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('Install the Minecraft-compatible Winoid first.');
});

test('Minecraft auto mode retries Zink after KGSL initialization fails and identifies the switch',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='start'&&data.renderer==='android'){
        mcCalls.push(data);throw Object.assign(Error('GPU unavailable'),{code:'minecraft_gpu_unavailable'});
      }
      if(type==='apeMinecraft'&&data.action==='status')return {ended:false,mode:'zink',renderer:'zink (Adreno)',log:'Zink ready'};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android','zink']);
  await expect(win.locator('.mc-render-info')).toHaveText('Switched to Zink');
  await expect(win.locator('.mc-render-info')).toHaveAttribute('title',/zink/);
  await expect(win.locator('.mc-window')).toHaveAttribute('data-renderer','zink');
  expect(await page.evaluate(()=>mcCalls.some(c=>c.op===12&&c.x>=640&&c.y>=360))).toBe(true);
  await expect(win.locator('.mc-controls,.mc-dpad,.mc-touch-controls')).toHaveCount(0);
});

test('Minecraft auto reports both hardware failures without starting CPU',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='start'){
        mcCalls.push(data);throw Object.assign(Error('Driver initialization failed'),{code:'minecraft_gpu_unavailable'});
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android','zink']);
  await expect(win.locator('.mc-log')).toBeVisible();
});

test('Minecraft explicit GPU mode reports failure without silently using CPU',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='start'){
        mcCalls.push(data);throw Object.assign(Error('GPU unavailable'),{code:'minecraft_gpu_unavailable'});
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Mesa KGSL',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('try Zink + Turnip');
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android']);
});

test('Minecraft optional Zink preflight failure retains the Vulkan cause',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='start'){
        mcCalls.push(data);throw Object.assign(Error('Zink failed'),{code:'minecraft_gpu_zink_unavailable'});
      }
      if(type==='apeMinecraft'&&data.action==='diagnostics')return {gpuBackend:'zink',gpuLog:'WINOID_GPU_ERROR=zink_gl33_context'};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Zink + Turnip',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('Zink + Turnip could not create and render OpenGL 3.3');
  await expect(win.locator('.mc-log')).toContainText('WINOID_GPU_ERROR=zink_gl33_context');
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['zink']);
});

test('Minecraft world pipeline failure reports compilation and preserves the GPU cause',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status')return {ended:true,code:134,frames:461,
        mode:'zink-custom',error:'minecraft_gpu_pipeline_failed',failureStage:'gpu-render',
        log:'Player joined the game',gpuLog:'vkCreateGraphicsPipelines failed (VK_ERROR_UNKNOWN)'};
      if(type==='apeMinecraft'&&data.action==='diagnostics')return {primaryFailure:{
        code:'minecraft_gpu_pipeline_failed',stage:'gpu-render',detail:'VK_ERROR_UNKNOWN'}};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('Vulkan driver failed to compile a game graphics pipeline');
  await expect(win.locator('.mc-log')).toContainText('VK_ERROR_UNKNOWN');
  await expect(win.locator('.mc-log')).toContainText('gpu-render');
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start'))).toHaveLength(1);
});

for(const selected of ['android','zink'])test(`Minecraft saves the independent renderer choice (${selected})`,async({page})=>{
  await page.evaluate(selected=>XP.saveSetting('minecraftOptions',{renderer:selected}),selected);
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status'){
        const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
        return {ended:false,mode,frames:1,renderer:mode==='zink'?'zink (Adreno)':'Adreno system GLES',log:'Ready'};
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual([selected]);
  await expect(win.locator('.mc-render-info')).toHaveText(selected==='zink'?'Zink + Vulkan':'Mesa KGSL');
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe(selected);
});

for(const structured of [false,true])test(`Minecraft explicit Android GPU preserves a context failure without switching backend (${structured})`,async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(({structured})=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status'){
        const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
        return {ended:mode==='android',code:mode==='android'?1:null,mode,frames:mode==='android'?0:1,
          error:structured&&mode==='android'?'minecraft_context_mismatch':'',
          renderer:'virgl (Adreno test GPU)',log:mode==='android'?(structured?'GLFW context creation failed':'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009'):'Compatibility ready'};
      }
      return request(type,data);
    };
  },{structured});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Mesa KGSL',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android']);
  await expect(win.locator('.mc-log')).toContainText(structured?'GLFW context creation failed':'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009');
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe('android');
});

test('Minecraft explicit GPU keeps the context cause without retrying legacy GLES',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status'){
        const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
        return {ended:true,code:1,mode,frames:0,error:'minecraft_context_mismatch',log:'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009'};
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Mesa KGSL',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toContainText('EGL_BAD_MATCH 0x3009');
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android']);
});

for(const outcome of ['rendered','normal-exit','unrelated'])test(`Minecraft explicit GPU does not retry compatibility after ${outcome}`,async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(({outcome})=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status')return {ended:true,mode:'android',code:outcome==='normal-exit'?0:1,
        frames:outcome==='rendered'?2:0,error:outcome==='unrelated'?'':'minecraft_context_mismatch',log:outcome==='unrelated'?'Unrelated failure':'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009'};
      return request(type,data);
    };
  },{outcome});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'Mesa KGSL',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android']);
});

test('Minecraft auto tries Zink after a context mismatch and retains the KGSL log',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status'){
        const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
        return {ended:mode==='android',code:mode==='android'?1:null,mode,frames:mode==='android'?0:1,
          renderer:'virgl test GPU',log:mode==='android'?'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009':'Compatibility ready'};
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await expect.poll(()=>page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android','zink']);
  await expect(win.locator('.mc-render-info')).toHaveText('Switched to Zink');
  await expect(win.locator('.mc-window')).toHaveAttribute('data-renderer','zink');
  await win.getByRole('button',{name:'Launch log',exact:true}).click();
  await expect(win.locator('.mc-log')).toContainText('WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009');
  await expect(win.locator('.mc-log')).toContainText('Compatibility ready');
});

test('Minecraft auto switches to Zink after KGSL exits',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status'){
        const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
        return {ended:mode!=='zink',code:mode==='zink'?null:1,mode,frames:0,
          log:'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009 '+mode};
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android','zink']);
  await expect(win.locator('.mc-render-info')).toHaveText('Switched to Zink');
});

test('Minecraft explicit compatibility selection is saved and never silently retries CPU',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status')return {ended:true,code:1,mode:'android-compat',frames:0,log:'Compatibility failed'};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Renderer',exact:true}).click();
  await page.getByRole('option',{name:'GPU compatibility (experimental)',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.getByRole('button',{name:'Launch game',exact:true})).toBeEnabled();
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android-compat']);
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe('android-compat');
  await expect(win.locator('.mc-log')).toContainText('Compatibility failed');
});

test('Minecraft never switches backend after it has produced frames',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type==='apeMinecraft'&&data.action==='status'){
        const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
        return {ended:mode==='android',code:mode==='android'?1:null,mode,frames:2,
          log:'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009'};
      }
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-log')).toContainText('WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009');
  expect(await page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android']);
});

test('Minecraft handles context failure arriving through the frame bridge before status polling',async({page})=>{
  await setup(page,{cached:true});
  await page.route('**/ape-minecraft/frame?**',route=>route.fulfill({status:404,body:''}));
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      const mode=mcCalls.filter(c=>c.action==='start').at(-1)?.renderer;
      if(type==='apeMinecraft'&&data.action==='status')return {ended:false,mode,frames:0,log:'Still loading'};
      if(type==='apeMinecraft'&&data.action==='frame')return mode==='android'?
        {ended:true,code:1,mode,frames:0,log:'WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009'}:{};
      return request(type,data);
    };
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>mcCalls.filter(c=>c.action==='start').map(c=>c.renderer))).toEqual(['android','zink']);
  await expect(win.locator('.mc-render-info')).toHaveText('Switched to Zink');
});

test('Minecraft pointer coordinates account for the displayed image inside a letterboxed window',async({page})=>{
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  await page.evaluate(()=>{
    const canvas=document.querySelector('.mc-screen'),r=canvas.getBoundingClientRect();
    const scale=Math.min(r.width/canvas.width,r.height/canvas.height);
    canvas.dispatchEvent(new PointerEvent('pointermove',{pointerType:'mouse',clientX:r.left+(r.width-canvas.width*scale)/2+64*scale,clientY:r.top+(r.height-canvas.height*scale)/2+48*scale}));
  });
  const call=await page.evaluate(()=>mcCalls.filter(c=>c.op===1).at(-1));
  expect(call.x).toBe(64);expect(call.y).toBe(48);
});

test('Minecraft renders at device pixels and applies the selected resolution while running',async({page})=>{
  await page.evaluate(()=>Object.defineProperty(window,'devicePixelRatio',{value:2,configurable:true}));
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  const sizes=await page.evaluate(()=>{
    const r=document.querySelector('.mc-window').getBoundingClientRect();
    return {width:Math.round(r.width),height:Math.round(r.height),start:mcCalls.find(c=>c.action==='start')};
  });
  expect(sizes.start).toMatchObject({width:sizes.width*2,height:sizes.height*2});
  await win.getByRole('button',{name:'Display settings',exact:true}).click();
  await win.getByRole('combobox',{name:'Resolution',exact:true}).click();
  await page.getByRole('option',{name:'50%',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>mcCalls.filter(c=>c.op===12).at(-1)?.x)).toBe(sizes.width);
  const height=await page.evaluate(()=>mcCalls.filter(c=>c.op===12).at(-1).y);
  expect(Math.abs(height-sizes.height)).toBeLessThanOrEqual(1);
  expect(await win.locator('canvas').evaluate(c=>getComputedStyle(c).imageRendering)).toBe('pixelated');
});

test('Minecraft touch menus scroll under the pointer and horizontal sliders still drag',async({page})=>{
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect(win.locator('.mc-overlay')).toBeHidden();
  const dispatch=async(dx,dy)=>page.evaluate(({dx,dy})=>{
    mcCalls.length=0;
    const canvas=document.querySelector('.mc-screen'),r=canvas.getBoundingClientRect(),x=r.left+r.width/2,y=r.top+r.height/2;
    const fire=(type,a,b)=>canvas.dispatchEvent(new PointerEvent(type,{pointerId:17,pointerType:'touch',clientX:a,clientY:b,bubbles:true}));
    fire('pointerdown',x,y);fire('pointermove',x+dx,y+dy);fire('pointerup',x+dx,y+dy);
    return mcCalls.filter(c=>c.action==='input').map(c=>({op:c.op,x:c.x,y:c.y}));
  },{dx,dy});
  const scroll=await dispatch(0,-48);
  expect(scroll.filter(c=>c.op===10)).toEqual([{op:10,x:0,y:-4}]);
  expect(scroll.some(c=>c.op===2||c.op===3)).toBe(false);
  expect(scroll.findIndex(c=>c.op===1)).toBeLessThan(scroll.findIndex(c=>c.op===10));
  const drag=await dispatch(48,0);
  expect(drag.filter(c=>c.op===2||c.op===3).map(c=>c.op)).toEqual([2,3]);
  expect(drag.some(c=>c.op===10)).toBe(false);
  const tap=await dispatch(0,0);
  expect(tap.filter(c=>c.op===2||c.op===3).map(c=>c.op)).toEqual([2,3]);
});

test('release APE installs its full binary resource and survives a desktop reload',async({page})=>{
  test.skip(!process.env.MINECRAFT_APE,'Set MINECRAFT_APE to test the built release artifact.');
  test.setTimeout(180000);
  const file=await open(process.env.MINECRAFT_APE,'r');
  let expected;
  try{
    const prefix=Buffer.alloc(8);await file.read(prefix,0,8,0);
    expect(prefix.toString('ascii',0,4)).toBe('APE2');
    const size=prefix.readUInt32LE(4);expect(size).toBeLessThan(1048576);
    const header=Buffer.alloc(size);await file.read(header,0,size,8);
    expected=JSON.parse(header.toString('utf8'));
  }finally{await file.close();}
  // Chromium's incognito fixture caps storage from available RAM. Model the
  // documented 4 GiB free-space prerequisite for this release artifact check.
  const storage=await page.context().newCDPSession(page);
  await storage.send('Storage.overrideQuotaForOrigin',{origin:new URL(page.url()).origin,quotaSize:4*1024**3});
  await page.evaluate(()=>XP.launch('apeshop'));
  await page.locator('.ape-shop input[type=file]').setInputFiles(process.env.MINECRAFT_APE);
  const dialog=page.getByRole('dialog');
  await expect(dialog).toContainText('winoid.minecraft',{timeout:120000});
  await dialog.getByRole('button',{name:'Install',exact:true}).click();
  const receipt=page.locator('.ape-job[data-done]');
  await expect(receipt).toContainText('Installation complete',{timeout:30000});
  await receipt.getByText('Open',{exact:true}).click();
  await expect(page.locator('[data-window-id="ape-winoid.minecraft"]')).toBeVisible();
  const resource=await page.evaluate(async()=>{
    const db=await new Promise((resolve,reject)=>{const r=indexedDB.open('winoid.ape');r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});
    try{
      const pkg=await new Promise((resolve,reject)=>{const r=db.transaction('packages').objectStore('packages').get('winoid.minecraft');r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});
      const blob=pkg.resources['minecraft.zip'];
      return {id:pkg.id,version:pkg.version,size:blob.size,signature:Array.from(new Uint8Array(await blob.slice(0,4).arrayBuffer()))};
    }finally{db.close();}
  });
  expect(resource).toMatchObject({id:'winoid.minecraft',signature:[80,75,3,4]});
  expect(resource.version).toBe(expected.version);
  expect(resource.size).toBe(expected.blocks.find(block=>block.name==='minecraft.zip').size);
  await page.reload();
  await expect.poll(()=>page.evaluate(()=>XP.ape.entries().some(item=>item.id==='ape-winoid.minecraft'))).toBe(true);
  await page.evaluate(()=>XP.launch('ape-winoid.minecraft'));
  await expect(page.locator('[data-window-id="ape-winoid.minecraft"]')).toBeVisible();
});

test('game launcher exposes driver installation and applies a selected custom driver',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>type==='arm64Runtime'?{supported:true,ready:true,gpuDriver:{adrenotoolsReady:true,selectedId:'custom1',name:'My Turnip',
      drivers:[{id:'custom1',name:'My Turnip',library:'vulkan.custom.so'}]}}:request(type,data);
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await expect(win.locator('.mc-driver-path')).toContainText('Mesa Freedreno');
  await win.getByRole('button',{name:'Install / manage GPU drivers',exact:true}).click();
  const panel=page.locator('.gpu-driver-panel');
  await panel.getByRole('button',{name:'Use selected driver',exact:true}).click();
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe('zink-custom');
  await expect(win.locator('.mc-driver-path')).toContainText('libadrenotools → My Turnip');
});

test('Wrapper selection uses shared custom mode and shows the system Vulkan route',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>type==='arm64Runtime'?{supported:true,ready:true,gpuDriver:{adrenotoolsReady:true,
      selectedId:'wrapper1',name:'Vulkan Wrapper · abc123',loader:'wrapper',
      drivers:[{id:'wrapper1',name:'Vulkan Wrapper · abc123',library:'usr/lib/libvulkan_wrapper.so',loader:'wrapper'}]}}:request(type,data);
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Install / manage GPU drivers',exact:true}).click();
  const panel=page.locator('.gpu-driver-panel');
  await expect(panel).toContainText('The bundled Wrapper uses Android system Vulkan');
  await expect(panel.locator('pre')).toContainText('Wrapper ICD → Android system Vulkan');
  await panel.getByRole('button',{name:'Use selected driver',exact:true}).click();
  await expect(win.locator('.mc-driver-path')).toContainText('Wrapper ICD → Android Vulkan · Vulkan Wrapper · abc123');
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>mcCalls.find(c=>c.action==='start')?.renderer)).toBe('zink-custom');
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe('zink-custom');
});

test('frame transfer limit is independent of renderer and persists',async({page})=>{
  await setup(page,{cached:true});
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('combobox',{name:'Frame transfer rate',exact:true}).click();
  await page.getByRole('option',{name:'30 FPS',exact:true}).click();
  await win.getByRole('button',{name:'Launch game',exact:true}).click();
  expect(await page.evaluate(()=>mcCalls.find(c=>c.action==='start'))).toMatchObject({renderer:'android',captureFps:30});
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').captureFps)).toBe(30);
});


test('game launcher restores Android system GLES after selecting the native driver',async({page})=>{
  await setup(page,{cached:true});
  await page.evaluate(()=>{
    XP.openGpuDrivers=use=>use({loader:'system',name:'Android native driver'});
  });
  const win=page.locator('[data-window-id="ape-winoid.minecraft"]');
  await win.getByRole('button',{name:'Install / manage GPU drivers',exact:true}).click();
  expect(await page.evaluate(()=>XP.getSetting('minecraftOptions').renderer)).toBe('gles-system');
  await expect(win.locator('.mc-driver-path')).toHaveText('OpenGL → VirGL → phone system EGL / GLES');
});
