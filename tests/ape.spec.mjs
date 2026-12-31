import {test,expect} from '@playwright/test';
import {readFile,mkdir,mkdtemp,writeFile,rm,cp} from 'node:fs/promises';
import {execFileSync} from 'node:child_process';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {indexShop} from '../tools/index-ape.mjs';

const clock = await readFile('apeshop/widgets/winoid.clock.ape','utf8');
const html = await readFile('apeshop/tools/winoid.html.ape','utf8');
const icon = id => `.desktop-icon[data-id="ape-${id}"]`;
const app = id => `[data-window-id="ape-${id}"] iframe`;
const confirm = page => page.getByRole('dialog').getByRole('button',{name:'Install',exact:true}).click();
test.beforeEach(async ({page}) => {
  await page.addInitScript(() => {
    if (window !== top) return;
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.language','"en"');
  });
  await page.route(/^https:\/\//, route => route.abort());
  await page.goto('/');
  await expect(page.locator('[data-id="apeshop"]')).toBeVisible();
});

test('upgrading an APE v1 database preserves the installed app and its resources',async({page})=>{
  await page.route('**/empty.html',route=>route.fulfill({contentType:'text/html',body:'<!doctype html>'}));
  await page.goto('/empty.html');
  await page.evaluate(raw=>new Promise((resolve,reject)=>{
    const drop=indexedDB.deleteDatabase('winoid.ape');
    drop.onsuccess=()=>{
      const old=indexedDB.open('winoid.ape',1);
      old.onupgradeneeded=()=>old.result.createObjectStore('packages',{keyPath:'id'}).put(JSON.parse(raw));
      old.onsuccess=()=>{old.result.close();resolve();};
      old.onerror=()=>reject(old.error);
    };
  }),html);
  await page.goto('/');
  await page.locator(icon('winoid.html')).dblclick();
  await expect(page.frameLocator(app('winoid.html')).frameLocator('iframe').locator('#modeBtn')).toHaveText('人机对战');
});

test('online-only PAL installs from Games and launches from the desktop',async({page},testInfo)=>{
  test.setTimeout(120000);
  const errors=[];
  page.on('pageerror',err=>errors.push(err.message));
  const file='games/仙剑奇侠传.ape';
  const bundled=await page.request.get('/apeshop/index.json');
  expect((await bundled.json()).apps.map(a=>a.id)).not.toContain('winoid.pal');
  expect((await page.request.get('/apeshop/'+file)).status()).toBe(404);
  await page.route('https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/**',async route=>{
    const path=decodeURIComponent(new URL(route.request().url()).pathname.split('/apeshop/')[1]);
    expect(path==='index.json'||path===file||/^games\/仙剑奇侠传\.ape\.\d+$/.test(path)).toBe(true);
    await route.fulfill({headers:{'access-control-allow-origin':'*'},path:'apeshop/'+path});
  });
  await page.evaluate(()=>{XP.launch('apeshop')});
  const shop=page.locator('.ape-shop');
  await shop.getByText('Games',{exact:true}).click();
  await shop.locator('article').filter({hasText:'仙剑奇侠传'}).getByText('Install',{exact:true}).click();
  await expect(page.getByRole('dialog')).toContainText('GitHub Raw',{timeout:45000});
  await confirm(page);
  await page.locator('[data-window-id="apeshop"] .win-min').click();
  await page.locator(icon('winoid.pal')).dblclick();
  const frame=page.frameLocator(app('winoid.pal'));
  const palControls=page.locator('[data-window-id="ape-winoid.pal"] .ape-title-actions');
  await expect(frame.locator('header')).toBeHidden();
  await expect(palControls.locator('button')).toHaveCount(2);
  await expect(palControls.locator('button svg')).toHaveCount(2);
  expect(await palControls.locator('button').allTextContents()).toEqual(['','']);
  const buttons=await palControls.boundingBox();
  const minimize=await page.locator('[data-window-id="ape-winoid.pal"] .win-min').boundingBox();
  expect(buttons.x+buttons.width).toBeLessThanOrEqual(minimize.x);
  expect(Math.abs(buttons.y+buttons.height/2-minimize.y-minimize.height/2)).toBeLessThan(3);
  await page.screenshot({path:testInfo.outputPath('pal-titlebar.png')});
  await expect(frame.locator('output')).toHaveText('',{timeout:15000});
  const canvas=frame.locator('canvas');
  await canvas.evaluate(c=>{
    window.keys=[];
    for(const type of ['keydown','keyup'])c.addEventListener(type,e=>keys.push(e.code+':'+type),true);
  });
  const playing=()=>canvas.evaluate(()=>FS.streams.filter(Boolean).find(s=>s.path.endsWith('.avi'))?.path);
  await expect.poll(playing).toBe('/data/1.avi');
  expect(await canvas.evaluate(c=>{
    const r=c.getBoundingClientRect();
    const slot=n=>new DataView(FS.readFile('/data/'+n+'.rpg').buffer).getUint16(0,true);
    return [r.width===innerWidth,r.height===innerHeight,[0,1,2,3,4,5].map(slot),
      [1,2,3,4,5,6].every(n=>FS.stat('/data/'+n+'.avi').size>1000000)];
  })).toEqual([true,true,[19,49,75,82,89,19],true]);
  await frame.locator('#enter').click();
  const colors=()=>canvas.evaluate(c=>{
    const data=c.getContext('2d').getImageData(0,0,c.width,c.height).data;
    return new Set(new Uint32Array(data.buffer)).size;
  });
  await expect.poll(colors,{timeout:25000}).toBeGreaterThan(50);
  await expect.poll(()=>canvas.evaluate(()=>keys)).toEqual(['Enter:keydown','Enter:keyup']);
  await expect.poll(playing).toBe('/data/2.avi');
  await palControls.getByRole('button',{name:'Full screen',exact:true}).click();
  await expect(palControls.getByRole('button',{name:'Exit full screen',exact:true})).toBeVisible();
  await page.screenshot({path:testInfo.outputPath('pal-full.png')});
  const pad=frame.locator('.pad');
  const before=await pad.boundingBox();
  await palControls.getByRole('button',{name:'Control settings',exact:true}).click();
  await frame.locator('#opacity').fill('36');
  await frame.locator('#scale').fill('115');
  await page.mouse.move(before.x+56,before.y+62);await page.mouse.down();
  await page.mouse.move(before.x+156,before.y-18);await page.mouse.up();
  await frame.locator('#done').click();
  await expect(pad).toHaveCSS('opacity','0.36');
  const after=await pad.boundingBox();
  expect(after.width).toBeGreaterThan(before.width);
  expect(after.x).toBeGreaterThan(before.x+80);
  expect(await canvas.evaluate(()=>keys)).toEqual(['Enter:keydown','Enter:keyup']);
  // A single drag visits all eight sectors. The first down fires before any release.
  for(let i=0;i<8;i++){
    const a=i*Math.PI/4;
    await page.mouse.move(after.x+after.width*(.5+.35*Math.cos(a)),after.y+after.height*(.5+.35*Math.sin(a)));
    if(i===0){await page.mouse.down();expect(await canvas.evaluate(()=>keys.at(-1))).toBe('ArrowRight:keydown');}
    await expect(pad).toHaveAttribute('data-dir',String(i));
  }
  await page.mouse.up();
  await expect(pad).not.toHaveAttribute('data-dir',/./);
  await expect.poll(()=>canvas.evaluate(()=>keys.reduce((n,event)=>n+(event.endsWith('keydown')?1:-1),0))).toBe(0);
  await canvas.evaluate(()=>{
    FS.writeFile('/data/5.rpg',new Uint8Array([1,2,3]));
    FS.syncfs(false,()=>{});
  });
  const readSave=()=>page.evaluate(()=>new Promise(resolve=>{
    const req=indexedDB.open('winoid.ape');
    req.onsuccess=()=>{
      const get=req.result.transaction('saves').objectStore('saves').get('winoid.pal');
      get.onsuccess=()=>{resolve(get.result?.['5.rpg']?.length||0);req.result.close();};
    };
  }));
  await expect.poll(readSave).toBe(3);
  await page.reload();
  await page.locator(icon('winoid.pal')).dblclick();
  await expect(frame.locator('output')).toHaveText('',{timeout:15000});
  expect(await canvas.evaluate(()=>Array.from(FS.readFile('/data/5.rpg')))).toEqual([1,2,3]);
  await expect(pad).toHaveCSS('opacity','0.36');
  expect(await pad.evaluate(p=>p.offsetLeft)).toBeGreaterThan(25);
  // Read the actual engine's highlighted title and save panel, independent of canvas size.
  const menu=()=>canvas.evaluate(c=>{
    const context=c.getContext('2d');
    function fraction(x,y,w,h,match){
      const pixels=context.getImageData(x*c.width,y*c.height,w*c.width,h*c.height).data;
      let count=0;
      for(let i=0;i<pixels.length;i+=4)if(match(pixels[i],pixels[i+1],pixels[i+2]))count++;
      return count*4/pixels.length;
    }
    const yellow=(r,g,b)=>r>145 && g>105 && b<r*.58;
    if(fraction(.63,.07,.27,.12,(r,g,b)=>r>90 && g>90 && b>70)>.7)return 'slots';
    if(fraction(.39,.475,.2,.08,yellow)>.18)return 'new';
    if(fraction(.39,.56,.2,.08,yellow)>.18)return 'load';
  });
  await expect.poll(playing).toBe('/data/1.avi');
  await frame.locator('#enter').click();
  await expect.poll(playing,{timeout:15000}).toBe('/data/2.avi');
  await frame.locator('#enter').click();
  await expect.poll(menu,{timeout:15000}).toBe('new');
  const box=await pad.boundingBox();
  await pad.click({position:{x:box.width*.5,y:box.height*.82}});
  await expect.poll(menu).toBe('load');
  await frame.locator('#enter').click();
  await expect.poll(menu).toBe('slots');
  await palControls.getByRole('button',{name:'Control settings',exact:true}).click();
  await frame.locator('#hide').click();
  await frame.locator('#done').click();
  await expect(pad).toBeHidden();
  const tap=androidKey=>page.evaluate(androidKey=>{
    for(const type of ['down','up'])XP.desktopInput({action:'key',type,androidKey,apeTarget:'ape-winoid.pal'});
  },androidKey);
  // Cancelling the slot chooser resets the title menu to its first row.
  await tap('K');await expect.poll(menu).toBe('new');
  await tap('S');await expect.poll(menu).toBe('load');
  await tap('W');await expect.poll(menu).toBe('new');
  await tap('DPAD_DOWN');await expect.poll(menu).toBe('load');
  await tap('J');await expect.poll(menu).toBe('slots');
  await page.screenshot({path:testInfo.outputPath('pal-floating-input.png')});
  await page.evaluate(()=>{XP.launch('apeshop')});
  await shop.getByText('Installed',{exact:true}).click();
  await shop.getByText('Uninstall',{exact:true}).click();
  await page.getByRole('dialog').getByText('Uninstall',{exact:true}).click();
  await expect(page.locator(icon('winoid.pal'))).toHaveCount(0);
  await expect.poll(readSave).toBe(0);
  expect(errors).toEqual([]);
});

test('API fallback checks integrity and retries a stale download via proxy',async({page})=>{
  const catalog = JSON.parse(await readFile('apeshop/index.json','utf8'));
  catalog.apps.find(item=>item.id==='winoid.clock').file='tools/时钟.ape';
  const requests=[];
  await page.route(/^https:\/\/(api.github.com|cdn.jsdelivr.net|gh-proxy.com)\//,async route=>{
    const url=new URL(route.request().url());
    requests.push(url.hostname);
    const headers={'access-control-allow-origin':'*'};
    if(!url.pathname.endsWith('index.json'))expect(url.pathname).toContain('/apeshop/tools/'+encodeURIComponent('时钟.ape'));
    if(url.hostname==='api.github.com') {
      expect(url.search).toBe('?ref=main');
      expect(route.request().headers().accept).toBe('application/vnd.github.raw+json');
      if(url.pathname.endsWith('index.json'))return route.fulfill({headers,json:catalog});
      return route.fulfill({headers,body:clock+' '});
    }
    return route.fulfill({headers,body:url.hostname==='cdn.jsdelivr.net'?'<html>error</html>':clock});
  });
  await page.evaluate(()=>{XP.launch('apeshop')});
  await expect(page.locator('.ape-shop .app-status')).toContainText('GitHub API');
  await page.locator('.ape-item').first().getByText('Install',{exact:true}).click();
  await expect(page.getByRole('dialog')).toContainText('gh-proxy.com');
  expect(requests).toEqual(['api.github.com','api.github.com','cdn.jsdelivr.net','gh-proxy.com']);
  await confirm(page);
  await expect(page.locator(icon('winoid.clock'))).toBeVisible();
});

test('stale online clock does not replace the bundled clock',async({page})=>{
  const catalog=JSON.parse(await readFile('apeshop/index.json','utf8'));
  catalog.apps.find(item=>item.id==='winoid.clock').version='1.1.0';
  await page.route('https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/index.json',route=>route.fulfill({headers:{'Access-Control-Allow-Origin':'*'},json:catalog}));
  await page.evaluate(()=>{XP.launch('apeshop')});
  await expect(page.locator('.ape-shop .app-status')).toContainText('GitHub Raw');
  await expect(page.locator('.ape-item').filter({hasText:'桌面时钟'})).toContainText('v1.2.0');
});

test('offline shop installs clock, widget survives reload and uninstall',async({page})=>{
  await page.locator('[data-id="apeshop"]').dblclick();
  const shop = page.locator('.ape-shop');
  await expect(shop.locator('.ape-item')).toHaveCount(2);
  await expect(shop.locator('.app-status')).toContainText('Offline');
  await shop.getByText('Tools',{exact:true}).click();
  await expect(shop.locator('.ape-item')).toHaveCount(1);
  await expect(shop.locator('.ape-item')).toContainText('HTML');
  await shop.getByText('Widgets',{exact:true}).click();
  await expect(shop.locator('.ape-item')).toContainText('时钟');
  await shop.locator('article').first().getByText('Install',{exact:true}).click();
  await confirm(page);
  await page.locator('[data-window-id="apeshop"] .win-min').click();
  await page.locator(icon('winoid.clock')).dblclick();
  const frame=page.frameLocator(app('winoid.clock'));
  await frame.locator('#theme [value=mint]').click();
  await frame.locator('#hourColor').click();
  const picker=frame.locator('dialog');
  await expect(picker).toBeVisible();
  await picker.getByLabel('Hex color').fill('#aa1122');
  await picker.getByText('OK',{exact:true}).click();
  await expect(frame.locator('#hourColor')).toHaveValue('#aa1122');
  await frame.locator('#minuteColor').click();
  await picker.getByLabel('#0000ff').click();
  await picker.getByText('Cancel').click();
  await expect(frame.locator('#minuteColor')).toHaveValue('#124437');
  await frame.locator('#style [value=analog]').click();
  await frame.locator('#hourColor').fill('#ff0000');
  await frame.locator('#minuteColor').fill('#00ff00');
  await frame.locator('#secondColor').fill('#0000ff');
  await frame.locator('#enabled').check();
  const widget=page.locator('.ape-widget');
  await expect(widget).toBeVisible();
  await frame.locator('#width').fill('197');
  await frame.locator('#width').press('Tab');
  await expect(widget).toHaveCSS('width','197px');
  await frame.locator('#opacity').press('Home');
  await expect(widget).toHaveCSS('opacity','1');
  const canvas=page.frameLocator('.ape-widget iframe').locator('canvas');
  await expect.poll(()=>canvas.evaluate(c=>{
    const data=c.getContext('2d').getImageData(0,0,c.width,c.height).data;
    return data.filter((a,i)=>i%4===3 && a===0).length/(c.width*c.height);
  })).toBeGreaterThan(.8);
  await page.reload();
  await expect(widget).toHaveCSS('width','197px');
  await expect.poll(()=>page.frameLocator('.ape-widget iframe').locator('canvas').evaluate(c=>c.getContext('2d').getImageData(c.width/2,c.height/2,1,1).data[3])).toBe(255);
  await page.locator(icon('winoid.clock')).dblclick();
  await expect(frame.locator('#theme [value=mint]')).toHaveAttribute('aria-pressed','true');
  await expect(frame.locator('#opacity')).toHaveValue('0');
  await expect(frame.locator('#minuteColor')).toHaveValue('#00ff00');
  await expect(frame.locator('#secondColor')).toHaveValue('#0000ff');
  await frame.locator('#style [value=digital]').click();
  await expect(frame.locator('#hourColor')).toHaveValue('#aa1122');
  await page.evaluate(()=>{XP.launch('apeshop')});
  await shop.getByText('Installed',{exact:true}).click();
  await shop.getByText('Uninstall',{exact:true}).click();
  await page.getByRole('dialog').getByText('Uninstall',{exact:true}).click();
  await expect(widget).toHaveCount(0);
  await expect(page.locator(icon('winoid.clock'))).toHaveCount(0);
  await expect(page.locator(app('winoid.clock'))).toHaveCount(0);
});

test.describe('touch APE controls',()=>{
  test.use({hasTouch:true,viewport:{width:390,height:730}});
  test('PAL allows simultaneous steering and action, cancellation and instant taps',async({page})=>{
    const source=await readFile('examples/ape/pal/index.html','utf8');
    const pkg={...JSON.parse(clock),id:'winoid.pal',html:source.replace('boot().catch(fail);', 'window.events=[];for(const t of ["keydown","keyup"])view.addEventListener(t,e=>events.push([e.code,t]));')};
    await page.evaluate(raw=>{XP.ape.install(raw)},JSON.stringify(pkg));
    await confirm(page);
    await expect(page.locator(icon(pkg.id))).toBeAttached();
    await page.evaluate(()=>{XP.launch('ape-winoid.pal')});
    const frame=page.frameLocator(app(pkg.id)),pad=frame.locator('#pad'),enter=frame.locator('#enter');
    const settings=page.locator('[data-window-id="ape-winoid.pal"] .ape-title-actions').getByRole('button',{name:'Control settings',exact:true});
    const session=await page.context().newCDPSession(page);
    const touch=(type,touchPoints)=>session.send('Input.dispatchTouchEvent',{type,touchPoints});
    const point=async(node,id,x=.5,y=.5)=>{
      const box=await node.boundingBox();return {x:box.x+box.width*x,y:box.y+box.height*y,id};
    };
    await expect(enter).toBeVisible();
    const right=await point(pad,1,.82),confirmPoint=await point(enter,2);
    const keys=()=>pad.evaluate(()=>window.events);
    await touch('touchStart',[right]);
    await expect.poll(keys).toEqual([['ArrowRight','keydown']]);
    await touch('touchStart',[right,confirmPoint]);
    await expect.poll(keys).toEqual([['ArrowRight','keydown'],['Enter','keydown']]);
    await touch('touchMove',[await point(pad,1,.76,.24),confirmPoint]);
    await expect(pad).toHaveAttribute('data-dir','7');
    await expect(enter).toHaveClass(/held/);
    await touch('touchCancel',[]);
    await expect(enter).not.toHaveClass(/held/);
    await expect(pad).not.toHaveAttribute('data-dir',/./);
    for(const key of ['ArrowUp','ArrowRight','Enter']){
      expect((await keys()).filter(e=>e[0]===key).at(-1)).toEqual([key,'keyup']);
    }
    await frame.locator('#menu').tap();
    await expect.poll(async()=>(await keys()).slice(-2)).toEqual([['Escape','keydown'],['Escape','keyup']]);
    await settings.tap();await frame.locator('#hide').tap();await frame.locator('#done').tap();
    await expect(enter).toBeHidden();
    await expect.poll(()=>page.evaluate(()=>XP.getSetting('ape.state.winoid.pal')?.controls.hidden)).toBe(true);
    await page.evaluate(()=>{XP.activeWindow.close();XP.launch('ape-winoid.pal')});
    await expect(settings).toBeVisible();await expect(pad).toBeHidden();
    await page.evaluate(()=>{
      for(let i=0;i<2;i++)for(const type of ['down','up'])XP.desktopInput({action:'key',type,androidKey:'J',apeTarget:'ape-winoid.pal'});
    });
    await expect.poll(keys).toEqual([['Enter','keydown'],['Enter','keyup'],['Enter','keydown'],['Enter','keyup']]);
    await settings.tap();await frame.locator('#hide').tap();await frame.locator('#done').tap();
    await expect(pad).toBeVisible();
    for(const theme of ['xp','win12']){
      await page.evaluate(theme=>{XP.saveSetting('theme',theme);XP.applySettings();},theme);
      const bar=page.locator('[data-window-id="ape-winoid.pal"] .ape-title-actions');
      await expect(bar).toBeVisible();
      await expect(frame.locator('header')).toBeHidden();
      await bar.getByRole('button',{name:'Full screen',exact:true}).tap();
      await expect(bar.getByRole('button',{name:'Exit full screen',exact:true})).toHaveAttribute('aria-pressed','true');
      await settings.tap();
      await expect(settings).toHaveAttribute('aria-pressed','true');
      await frame.locator('#done').tap();
      await expect(settings).toHaveAttribute('aria-pressed','false');
      await bar.getByRole('button',{name:'Exit full screen',exact:true}).tap();
      await expect(bar.getByRole('button',{name:'Full screen',exact:true})).toHaveAttribute('aria-pressed','false');
      await bar.getByRole('button',{name:'Full screen',exact:true}).tap();
      await page.evaluate(()=>XP.handleBack());
      await expect(bar.getByRole('button',{name:'Full screen',exact:true})).toBeVisible();
    }
  });
  test('legacy HTML pickers stay inside the frame and Back dismisses the menu',async({page})=>{
    const pkg={...JSON.parse(clock),id:'demo.controls',html:`<select onchange="document.querySelector('output').textContent=this.value"><option>A</option><option disabled>B</option><option>C</option></select><input type="color"><output></output>`};
    await page.evaluate(raw=>{XP.ape.install(raw)},JSON.stringify(pkg));
    await confirm(page);
    await page.locator(icon(pkg.id)).dblclick();
    const frame=page.frameLocator(app(pkg.id));
    await frame.locator('select').tap();
    await expect(frame.locator('dialog button').nth(1)).toBeDisabled();
    await frame.locator('dialog button').nth(2).tap();
    await expect(frame.locator('output')).toHaveText('C');
    await frame.locator('input[type=color]').tap();
    await frame.getByLabel('#ff0000').tap();
    await expect(frame.getByLabel('Hex color')).toHaveValue('#ff0000');
    await page.evaluate(()=>XP.handleBack());
    await expect(frame.locator('dialog')).toHaveCount(0);
    await expect(frame.locator('input[type=color]')).toHaveValue('#000000');
  });
});

for (const theme of ['xp','win12']) test(`${theme} taskbar hides on overlap and maximize, restores on minimize and close`,async({page})=>{
  await page.evaluate(theme=>{XP.saveSetting('theme',theme);XP.applySettings();XP.openWindow({id:'move',title:'Move',width:340,height:200,x:50,y:100});},theme);
  const taskbar=page.locator('#taskbar'),win=page.locator('[data-window-id=move]');
  if(theme==='win12')await expect(page.locator('#screen')).toHaveAttribute('data-theme','win12');
  await expect(taskbar).toBeVisible();
  const title=await win.locator('.xp-titlebar').boundingBox();
  await page.mouse.move(title.x+40,title.y+10);await page.mouse.down();
  await page.mouse.move(title.x+40,page.viewportSize().height-110,{steps:4});
  await expect(taskbar).toBeHidden();
  await page.mouse.move(title.x+40,title.y+10);await page.mouse.up();
  await expect(taskbar).toBeVisible();
  await win.locator('.win-max').click();await expect(taskbar).toBeHidden();
  expect(await page.evaluate(()=>XP.getWindow('move').box.height===document.querySelector('#screen').clientHeight)).toBe(true);
  await win.locator('.win-min').click();await expect(taskbar).toBeVisible();
  await page.evaluate(()=>XP.getWindow('move').focus());await expect(taskbar).toBeHidden();
  await win.locator('.win-close').click();await expect(taskbar).toBeVisible();
});

test('local 五子棋 fits, pinch does not play, full screen preserves the page',async({page})=>{
  await page.setViewportSize({width:1040,height:620});
  await page.evaluate(raw=>{XP.ape.install(raw)},html);await confirm(page);
  await expect(page.locator(icon('winoid.html'))).toBeVisible();
  await page.evaluate(source=>{XP.openFile(XP.fs.create('desktop','五子棋.html',source,'text/html'));},await readFile('五子棋.html','utf8'));
  const viewer=page.frameLocator(app('winoid.html')),game=viewer.frameLocator('iframe');
  const board=game.locator('#board'), turn=game.locator('#turnText');
  await expect(board).toBeVisible();
  async function fits(){
    await expect.poll(()=>game.locator('.app').evaluate(el=>{
      const r=el.getBoundingClientRect();return r.y>=-1&&r.bottom<=innerHeight+1&&r.left>=-1&&r.right<=innerWidth+1;
    })).toBe(true);
  }
  await fits();
  await game.locator('#modeBtn').click();
  await expect(game.locator('#modeBtn')).toHaveText('双人对战');
  const session=await page.context().newCDPSession(page);
  const touch=(type,touchPoints)=>session.send('Input.dispatchTouchEvent',{type,touchPoints});
  const before=await board.boundingBox(),x=before.x+before.width/2,y=before.y+before.height/2;
  const points=d=>[{x:x-d,y,id:1},{x:x+d,y,id:2}];
  const initial=await turn.textContent();
  await touch('touchStart',points(25));await touch('touchMove',points(50));await touch('touchEnd',[]);
  await expect.poll(async()=>(await board.boundingBox()).width).toBeGreaterThan(before.width*1.5);
  await expect(turn).toHaveText(initial);
  await viewer.locator('#fit').click();
  await touch('touchStart',[{x,y,id:1}]);await touch('touchEnd',[]);
  await expect(turn).not.toHaveText(initial);
  const after=await turn.textContent();
  await viewer.locator('#full').click();
  await expect(page.locator('#taskbar')).toBeHidden();await expect(viewer.locator('header')).toBeHidden();
  await fits();await expect(turn).toHaveText(after);
  await viewer.locator('#leave').click();await expect(page.locator('#taskbar')).toBeVisible();
  await page.setViewportSize({width:390,height:844});
  await fits();await expect(turn).toHaveText(after);
});

test('Explorer import, HTML association and sandboxed source preview', async({page})=>{
  const chooser=page.waitForEvent('filechooser');
  await page.evaluate(()=>{XP.importFiles('documents')});
  await (await chooser).setFiles({name:'browser.APE',mimeType:'application/octet-stream',buffer:Buffer.from(html)});
  await page.evaluate(()=>{XP.launch('explorer','documents')});
  await page.locator('.app-file-item').filter({hasText:'browser.APE'}).dblclick();
  await confirm(page);
  await expect(page.locator(icon('winoid.html'))).toBeVisible();
  await page.evaluate(()=>{
    const dir=XP.fs.mkdir('desktop','web').id, child=XP.fs.mkdir(dir,'assets').id;
    XP.fs.create(child,'main.js',`try{parent.document.body.innerHTML=''}catch{document.querySelector('h1').textContent='First'}`);
    XP.fs.create(child,'main.css','h1{color:rgb(20, 40, 60);background-image:url("../tile.svg")}');
    XP.fs.create(dir,'tile.svg','<svg xmlns="http://www.w3.org/2000/svg" width="4" height="4"></svg>');
    XP.fs.create('desktop','outside.js','document.body.textContent="outside"');
    XP.openFile(XP.fs.create(dir,'hello.html','<link rel="stylesheet" href="assets/main.css"><h1></h1><script src="assets/main.js?v=1"></script><script src="../outside.js"></script><img src="tile.svg">','text/plain'));
  });
  const viewer=page.frameLocator(app('winoid.html'));
  const preview=viewer.frameLocator('iframe');
  await expect(preview.locator('h1')).toHaveText('First');
  await expect(preview.locator('h1')).toHaveCSS('color','rgb(20, 40, 60)');
  await expect(preview.locator('h1')).toHaveCSS('background-image',/data:image\/svg/);
  await expect(preview.locator('img')).toHaveJSProperty('naturalWidth',4);
  await viewer.locator('#source').click();
  await viewer.locator('textarea').fill('<body style="margin:0;display:grid;place-items:center;overflow:hidden"><p style="width:1250px">Second</p></body>');
  await viewer.locator('#show').click();
  await expect(preview.locator('p')).toHaveText('Second');
  await expect.poll(()=>preview.locator('p').evaluate(p=>p.getBoundingClientRect().right<=innerWidth)).toBe(true);
  await page.evaluate(()=>{XP.openFile(XP.fs.create('desktop','next.htm','<h2>Next</h2>','text/html'))});
  await expect(preview.locator('h2')).toHaveText('Next');
});

test('phone storage installs and opens HTML under Android frame policy',async({page})=>{
  await page.setViewportSize({width:390,height:844});
  await page.route('**/ape-runner.html',async route=>{
    const response = await route.fetch();
    const policy = "sandbox allow-scripts; default-src 'none'; script-src 'unsafe-inline' 'wasm-unsafe-eval' data:; style-src 'unsafe-inline' data:; img-src data: blob:; media-src data: blob:; font-src data:; frame-src about:; base-uri 'none'; form-action 'none'";
    await route.fulfill({response, headers:{...response.headers(),'content-security-policy':policy}});
  });
  await page.evaluate(base64=>{
    XP.storage.list=async ({session,id})=>({session,entries:id==='root'?[{id:'js',name:'js',kind:'directory'}]:[{id:'main',name:'main.js',kind:'file'}]});
    const binary=atob(base64)+' '.repeat(3*1024*1024);
    window.offsets=[];
    XP.storage.read=async ({session,id,apeOffset,maxBytes})=>{
      if(id==='installer'){
        offsets.push(apeOffset);
        return {session,encoding:'base64',totalBytes:binary.length,base64:btoa(binary.slice(apeOffset,apeOffset+maxBytes))};
      }
      return {session,parentId:'root',encoding:'base64',base64:btoa(id==='page'?'<h1></h1><script src="js/main.js"></script>':'document.querySelector("h1").textContent="Phone"')};
    };
    XP.openPhoneStorageEntry('phone',{id:'installer',name:'demo.ape',kind:'file'});
  },Buffer.from(html).toString('base64'));
  await confirm(page);
  expect(await page.evaluate(()=>offsets)).toEqual([0,1048576,2097152,3145728]);
  await expect(page.locator(icon('winoid.html'))).toBeVisible();
  await page.evaluate(()=>{XP.openPhoneStorageEntry('phone',{id:'page',name:'demo.htm',kind:'file'})});
  const browser=page.frameLocator(app('winoid.html'));
  await expect(browser.frameLocator('iframe').locator('h1')).toHaveText('Phone');
});

test('browser home uses the supplied game; folder import and Home work',async({page})=>{
  await page.evaluate(raw=>{XP.ape.install(raw)},html);
  await confirm(page);
  await page.locator(icon('winoid.html')).dblclick();
  const viewer=page.frameLocator(app('winoid.html')),game=viewer.frameLocator('iframe');
  expect(JSON.parse(html).resources['五子棋.html']).toBe(await readFile('五子棋.html','utf8'));
  await expect(game.locator('#modeBtn')).toHaveText('人机对战');
  await game.locator('#modeBtn').click();
  await expect(game.locator('#modeBtn')).toHaveText('双人对战');
  await viewer.locator('#directory').setInputFiles('examples/ape/browser/gomoku');
  await expect(viewer.locator('span')).toHaveText('index.html');
  await expect(game.getByRole('status')).toContainText('第 1 手');
  await viewer.locator('#home').click();
  await expect(game.locator('#modeBtn')).toHaveText('人机对战');
});

test('GitHub listing, invalid packages, cancellation and custom JS isolation',async({page})=>{
  const custom={...JSON.parse(clock),id:'demo.game',name:'Counter',html:`<button>0</button><script>
    document.querySelector('button').onclick=e=>e.target.textContent=+e.target.textContent+1;
    try { parent.XP.launch('notepad'); } catch { document.body.dataset.isolated='yes'; }
    </script>`};
  const {html:code,...meta}=custom;
  await page.route('https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/*',route=>route.fulfill({
    headers:{'Access-Control-Allow-Origin':'*'},json:route.request().url().endsWith('index.json')?{format:'ape/1',apps:[{...meta,file:'demo.ape'}]}:custom
  }));
  await page.evaluate(()=>{XP.ape.install('not valid')});
  await expect(page.getByRole('dialog')).toContainText('Invalid APE');
  await page.getByRole('dialog').getByText('OK').click();
  await page.evaluate(()=>{XP.launch('apeshop')});
  await expect(page.locator('.ape-shop .app-status')).toContainText('GitHub Raw');
  await expect(page.locator('.ape-shop article')).toContainText('Counter');
  const install=page.locator('.ape-shop article').getByText('Install',{exact:true});
  await install.click();
  await page.getByRole('dialog').getByText('Cancel',{exact:true}).click();
  await expect(page.locator(icon(custom.id))).toHaveCount(0);
  await install.click();await confirm(page);
  await page.locator('[data-window-id="apeshop"] .win-min').click();
  await page.locator(icon(custom.id)).dblclick();
  const game=page.frameLocator(app(custom.id));
  await expect(game.locator('body')).toHaveAttribute('data-isolated','yes');
  await game.locator('button').click();await expect(game.locator('button')).toHaveText('1');
});

test('LinBrowser handles share pages and direct APE downloads, then the store reads the completed file',async({page})=>{
  await page.setViewportSize({width:410,height:780});
  const requests=[];
  let complete=false;
  await page.route('**/ape-downloads/*',route=>{
    expect(route.request().headers()['x-winoid-ape']).toBe('1');
    const path=route.request().url().split('/').pop();
    requests.push(path);
    if(path==='list') return route.fulfill({json:complete?[{name:'时钟.ape',id:'saved-id',size:Buffer.byteLength(clock),time:Date.now()}]:[]});
    return route.fulfill({body:clock});
  });
  await page.evaluate(()=>{
    window.nativeCalls=[];
    XP.nativeAvailable=true;
    XP.browserPost=()=>true;
    XP.browserRequest=async(type,fields)=>{
      nativeCalls.push([type,fields.action,fields.url]);
      if(fields.action==='attach')return {mode:'reference',sessionId:'test',tabs:[]};
      return {};
    };
    XP.launch('apeshop');
  });
  const shop=page.locator('.ape-shop');
  const link=async(url,action)=>{
    await shop.getByText('Download link',{exact:true}).click();
    const dialog=page.getByRole('dialog');
    await dialog.locator('input').fill(url);
    await dialog.getByText(action,{exact:true}).click();
  };
  await link('https://cloud.example/share?id=7','Open link');
  await expect.poll(()=>page.evaluate(()=>nativeCalls)).toContainEqual(['browser','navigate','https://cloud.example/share?id=7']);
  await page.evaluate(()=>{XP.getWindow('iexplore').close(true)});
  await link('file:///private','Direct download');
  await expect(page.getByRole('dialog')).toContainText('valid HTTP');
  await page.getByRole('dialog').getByText('OK').click();
  await link('https://cdn.example/file.ape?part=ab','Direct download');
  expect(await page.evaluate(()=>nativeCalls.filter(([type])=>type==='apeDownload').map(row=>row[2]))).toEqual(['https://cdn.example/file.ape?part=ab']);
  await expect(shop.locator('article')).toHaveCount(0);
  complete=true;
  await page.evaluate(()=>dispatchEvent(new Event('xp:ape-downloaded')));
  await expect(shop.locator('article')).toContainText('时钟.ape');
  await shop.locator('article').getByText('Install',{exact:true}).click();
  await expect(page.getByRole('dialog')).toContainText('LinBrowser · 时钟.ape');
  expect(requests.at(-1)).toBe('saved-id');
  await expect(page.locator(icon('winoid.clock'))).toHaveCount(0);
  await confirm(page);
  await expect(page.locator(icon('winoid.clock'))).toBeAttached();
});

test('documented binary starter packs, installs and reads its Blob in the sandbox',async({page})=>{
  const dir=await mkdtemp(join(tmpdir(),'winoid-binary-starter-'));
  let bytes;
  try {
    await cp('examples/ape/binary',dir,{recursive:true,filter:path=>!path.endsWith('.ape')});
    execFileSync(process.execPath,['tools/pack-ape.mjs',dir]);
    bytes=await readFile(join(dir,'demo.binary.ape'));
  } finally {await rm(dir,{recursive:true,force:true});}
  await page.evaluate(bytes=>XP.ape.installFile(new Blob([new Uint8Array(bytes)])),Array.from(bytes));
  await confirm(page);
  await expect.poll(()=>page.evaluate(()=>XP.ape.entries().some(p=>p.id==='ape-demo.binary'))).toBe(true);
  await page.evaluate(()=>XP.launch('ape-demo.binary'));
  await expect(page.frameLocator(app('demo.binary')).locator('#result')).toContainText('Hello from an APE2 binary block!');
});

test('local APE2 rejects missing or extra blocks and accepts binary data',async({page})=>{
  const pkg={...JSON.parse(clock),format:'ape/2',blocks:[{name:'data',size:3}],html:'<p></p><script>ape.resources.data.arrayBuffer().then(b=>document.querySelector("p").textContent=Array.from(new Uint8Array(b)))</script>'};
  const header=Buffer.from(JSON.stringify(pkg)), prefix=Buffer.alloc(8);
  prefix.write('APE2');prefix.writeUInt32LE(header.length,4);
  await page.evaluate(()=>{XP.launch('apeshop')});
  for(const size of [2,4,3]){
    const buffer=Buffer.concat([prefix,header,Buffer.from([0,128,255,1]).subarray(0,size)]);
    await page.locator('.ape-shop input[type=file]').setInputFiles({name:'中文.ape',mimeType:'application/octet-stream',buffer});
    if(size!==3){
      await expect(page.getByRole('dialog')).toContainText('Invalid APE');
      await page.getByRole('dialog').getByText('OK').click();
    }
  }
  await confirm(page);
  await expect(page.locator(icon(pkg.id))).toBeAttached();
  await page.evaluate(id=>{XP.launch('ape-'+id)},pkg.id);
  await expect(page.frameLocator(app(pkg.id)).locator('p')).toHaveText('0,128,255');
});

test('document provider can stream an APE without a known total size',async({page})=>{
  await page.evaluate(base64=>{
    const binary=atob(base64);
    XP.storage.read=async({session,apeOffset})=>{
      const part=binary.slice(apeOffset,apeOffset+4096);
      return {session,encoding:'base64',more:apeOffset+part.length<binary.length,base64:btoa(part)};
    };
    XP.openPhoneStorageEntry('tree',{id:'saved',name:'file.ape',kind:'file'});
  },Buffer.from(clock).toString('base64'));
  await confirm(page);
  await expect(page.locator(icon('winoid.clock'))).toBeAttached();
});

test('floating input follows the active APE and releases held keys on window changes',async({page})=>{
  for(const id of ['demo.one','demo.two']){
    const pkg={...JSON.parse(clock),id,html:'<canvas></canvas><textarea></textarea><script>window.events=[];for(const t of ["keydown","keyup"])addEventListener(t,e=>events.push([t,e.key,e.code,e.keyCode,e.target.tagName]))</script>'};
    await page.evaluate(raw=>{XP.ape.install(raw)},JSON.stringify(pkg));await confirm(page);
    await expect(page.locator(icon(id))).toBeAttached();
    await page.evaluate(id=>{XP.launch('ape-'+id)},id);
    await expect(page.frameLocator(app(id)).locator('canvas')).toBeVisible();
  }
  const events=id=>page.frameLocator(app(id)).locator('canvas').evaluate(()=>window.events);
  const send=(id,type,androidKey)=>page.evaluate(({id,type,androidKey})=>XP.desktopInput({action:'key',type,androidKey,apeTarget:'ape-'+id}),{id,type,androidKey});
  await send('demo.two','down','DPAD_RIGHT');
  await expect.poll(()=>events('demo.two')).toEqual([['keydown','ArrowRight','ArrowRight',39,'CANVAS']]);
  await page.evaluate(()=>XP.getWindow('ape-demo.one').focus());
  await expect.poll(()=>events('demo.two')).toHaveLength(2);
  expect((await events('demo.two'))[1][0]).toBe('keyup');
  expect(await send('demo.two','up','DPAD_RIGHT')).toBe(false);
  await send('demo.one','down','J');await send('demo.one','up','J');
  await expect.poll(()=>events('demo.one')).toEqual([['keydown','j','KeyJ',74,'CANVAS'],['keyup','j','KeyJ',74,'CANVAS']]);
  const area=page.frameLocator(app('demo.one')).locator('textarea');
  await area.focus();
  await page.evaluate(()=>XP.desktopInput({action:'text',text:'粘贴测试'}));
  await expect(area).toHaveValue('粘贴测试');
  await page.evaluate(()=>XP.activeWindow.minimize());
  expect(await send('demo.one','down','J')).toBe(false);
  expect(await events('demo.two')).toHaveLength(2);
});

test('link-only games and software are indexed, open LinBrowser and verify direct downloads',async({page})=>{
  const dir=await mkdtemp(join(tmpdir(),'ape-index-'));
  const game={id:'demo.remote',name:'Cloud game',version:'2.0',description:'Game',shareUrl:'https://cloud.example/share?q=1',shareCode:'5689'};
  const {id,name,version,description}=JSON.parse(clock);
  const tool={id,name,version,description,downloadUrl:'https://cdn.example/get?id=123',sha256:createHash('sha256').update(clock).digest('hex')};
  let catalog;
  try{
    for(const [category,app] of [['games',game],['tools',tool]]){
      await mkdir(join(dir,category));
      await writeFile(join(dir,category,'app.link.json'),JSON.stringify(app));
    }
    expect(await indexShop(dir)).toBe(2);
    catalog=JSON.parse(await readFile(join(dir,'index.json'),'utf8'));
    expect(JSON.parse(await readFile(join(dir,'bundled.json'),'utf8'))).toEqual(catalog);
    for(const url of ['file:///data','https://u:p@invalid.example/','javascript:alert(1)','https://appassets.androidplatform.net/']){
      await writeFile(join(dir,'games','app.link.json'),JSON.stringify({...game,shareUrl:url}));
      await expect(indexShop(dir)).rejects.toThrow(/URL/);
    }
  }finally{await rm(dir,{recursive:true,force:true});}
  await page.route('https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/index.json',r=>r.fulfill({json:catalog,headers:{'access-control-allow-origin':'*'}}));
  let data=clock+' ',listing;
  await page.route('**/ape-downloads/*',route=>route.request().url().endsWith('/list')?
    route.fulfill({json:listing?[{id:'test',name:'app.ape',time:Date.now(),size:Buffer.byteLength(data),expected:listing}]:[]}):route.fulfill({body:data}));
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.calls=[];
    XP.openBrowser=url=>calls.push(['share',url]);
    XP.browserRequest=async(type,args)=>{calls.push([type,args]);};
    XP.launch('apeshop');
  });
  const shop=page.locator('.ape-shop');
  await shop.getByText('Games',{exact:true}).click();
  await expect(shop.locator('article')).toContainText('5689');
  await shop.getByText('Cloud download').click();
  expect(await page.evaluate(()=>calls[0])).toEqual(['share',game.shareUrl]);
  await shop.getByText('Discover',{exact:true}).click();await shop.getByText('Tools',{exact:true}).click();
  await shop.getByText('Direct download').click();
  expect(await page.evaluate(()=>calls[1])).toEqual(['apeDownload',{url:tool.downloadUrl,expected:{id,version,sha256:tool.sha256}}]);
  listing=await page.evaluate(()=>calls[1][1].expected);
  for(const valid of [false,true]){
    if(valid)data=clock;
    await page.evaluate(()=>dispatchEvent(new Event('xp:ape-downloaded')));
    await expect(shop.locator('article')).toHaveCount(1);
    await shop.locator('article').getByText('Install',{exact:true}).click();
    if(!valid){
      await expect(page.getByRole('dialog')).toContainText('Invalid APE');
      await page.getByRole('dialog').getByText('OK').click();
    }
  }
  await confirm(page);await expect(page.locator(icon(id))).toBeAttached();
});

test('route menu remembers the proxy, cross-checks its index and downloads each part just once',async({page})=>{
  const meta=JSON.parse(clock);
  const hash=data=>createHash('sha256').update(data).digest('hex');
  const header=Buffer.from(JSON.stringify({...meta,format:'ape/2',blocks:[{name:'payload',size:4}]}));
  const start=Buffer.from('APE2....');start.writeUInt32LE(header.length,4);
  const first=Buffer.concat([start,header]),tail=Buffer.from('demo');
  const catalog={format:'ape/1',apps:[{...meta,file:'games/route.ape',size:first.length+4,sha256:hash(first),parts:[{size:4,sha256:hash(tail)}]}]};
  const requests=[];
  await page.route(/^https:\/\/(gh-proxy\.com|ghproxy\.net|raw\.githubusercontent\.com)\//,async route=>{
    const url=new URL(route.request().url());
    const headers={'access-control-allow-origin':'*'};
    if(url.pathname.endsWith('/index.json'))return route.fulfill({headers,json:catalog});
    requests.push(url.hostname+url.pathname.slice(url.pathname.lastIndexOf('/')));
    await route.fulfill({headers,body:url.pathname.endsWith('.1')?tail:first});
  });
  await page.evaluate(()=>{XP.launch('apeshop')});
  const shop=page.locator('.ape-shop');
  await shop.getByText('Route ▾').click();
  await page.getByRole('menuitem',{name:/ghproxy.net/}).click();
  await expect(shop.locator('.app-status')).toContainText('→ ghproxy.net');
  await page.reload();await page.evaluate(()=>{XP.launch('apeshop')});
  await expect(shop.locator('.app-status')).toContainText('→ ghproxy.net');
  await shop.getByText('Install',{exact:true}).click();
  await expect(page.getByRole('dialog')).toContainText('ghproxy.net');
  expect(requests.sort()).toEqual(['ghproxy.net/route.ape','ghproxy.net/route.ape.1']);
  await page.getByRole('dialog').getByText('Cancel').click();
  await shop.getByText('Route ▾').click();
  await page.getByRole('menuitem',{name:/GitHub Raw/}).click();
  await expect(shop.locator('.app-status')).toContainText('→ GitHub Raw');
});

test('PVZ stages binary chunks, draws a frame, maps touch and desktop keys, and stops on forced close',async({page})=>{
  await page.route('**/ape-pvz/frame?**',route=>route.fulfill({headers:{'X-Sequence':'1'},body:Buffer.alloc(640*480*4,255)}));
  await page.evaluate(async raw=>{
    const meta={...JSON.parse(raw),id:'winoid.pvz',format:'ape/2',widget:false,blocks:[{name:'pvz.zip',size:524290}]};
    const header=new TextEncoder().encode(JSON.stringify(meta)),length=new Uint32Array([header.length]);
    await XP.ape.installFile(new Blob(['APE2',length,header,new Uint8Array(524290)]));
  },clock);
  await confirm(page);await expect(page.locator(icon('winoid.pvz'))).toBeVisible();
  await page.evaluate(()=>{
    window.calls=[];XP.nativeAvailable=true;
    XP.browserRequest=async(type,{action,data,offset})=>{if(type==='apePvz')calls.push([action,offset,data&&atob(data).length]);return {};};
    XP.browserPost=(type,{action,op,x,y})=>{if(type==='apePvz')calls.push([action,op,x,y]);};
    XP.launch('ape-winoid.pvz');
  });
  await expect(page.locator('.pvz-loading')).toBeHidden();
  const screen=page.locator('.pvz-screen');
  expect(await screen.evaluate(c=>c.getContext('2d').getImageData(0,0,1,1).data[0])).toBe(255);
  await screen.click();
  const calls=await page.evaluate(()=>{
    for(const type of ['down','up'])XP.desktopInput({action:'key',type,androidKey:'J',apeTarget:'ape-winoid.pvz'});
    XP.activeWindow.close(true);return window.calls;
  });
  expect(calls.slice(1,3)).toEqual([['chunk',0,524288],['chunk',524288,2]]);
  expect(calls[3][0]).toBe('start');
  const pointer=calls.find(([action,op])=>action==='input'&&op===2);
  expect(Math.abs(pointer[2]-320)).toBeLessThan(3);expect(Math.abs(pointer[3]-240)).toBeLessThan(3);
  expect(calls.slice(-3).map(row=>row.slice(0,3))).toEqual([['input',6,106],['input',7,106],['stop',undefined,undefined]]);
});

test('PVZ launch failure shows its actual cause and provides display settings and retry',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;XP.saveSetting('pvzOptions',{renderer:'software'});
    XP.browserPost=()=>{};
    XP.browserRequest=async(type,message)=>{
      if(type==='arm64Runtime')throw Error('PvZ must not wait for Ubuntu');
      if(message.action==='prepare')return {cached:true};
      if(message.action==='diagnostics')return {launchFailure:{stage:'pvz-runtime',detail:'IOException: Cannot run loader: error=13, Permission denied'}};
      if(message.action==='start')throw Object.assign(Error('pvz_launch_failed'),{code:'pvz_launch_failed'});
      return {};
    };
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  const failure=page.locator('.pvz-loading');
  await expect(failure).toContainText('Permission denied');
  await expect(failure).toContainText('pvz-runtime');
  await expect(failure.getByRole('button',{name:'Copy diagnostics',exact:true})).toBeVisible();
  await expect(failure.getByRole('button',{name:'Retry',exact:true})).toBeVisible();
  await failure.getByRole('button',{name:'Display settings',exact:true}).click();
  await expect(page.getByRole('menuitem',{name:'✓ CPU compatibility',exact:true})).toBeVisible();
});

test('Android offline edition assembles the six real PVZ parts even with a stale online catalog',async({page})=>{
  test.setTimeout(150000);
  const root='https://appassets.androidplatform.net/assets/www/';
  await page.addInitScript(()=>{
    if(window!==top)return;
    window.WinoidNative={postMessage(raw){
      const {requestId,type}=JSON.parse(raw);
      queueMicrotask(()=>WinoidNative.onmessage?.({data:JSON.stringify({requestId,type,ok:true,data:{bundlePvz:true}})}));
    }};
  });
  const loads=[];
  await page.route(root+'**',async route=>{
    const file=decodeURIComponent(new URL(route.request().url()).pathname.slice('/assets/www/'.length));
    if(file==='apeshop/release.json')return route.fulfill({path:'apeshop/index.json'});
    if(file==='apeshop/index.json'||file==='ape-remote/raw/index.json')return route.fulfill({path:'apeshop/bundled.json'});
    if(/^apeshop\/games\/植物大战僵尸\.ape(\.\d+)?$/.test(file)){
      loads.push(file);return route.fulfill({path:file});
    }
    if(file.startsWith('ape-remote/'))return route.abort();
    return route.fulfill({response:await page.request.get('/'+file)});
  });
  await page.goto(root+'index.html');
  await page.evaluate(()=>{XP.launch('apeshop')});
  const shop=page.locator('.ape-shop');
  await expect(shop.locator('.app-status')).toContainText('GitHub Raw',{timeout:15000});
  const row=shop.locator('article').filter({hasText:'植物大战僵尸'});
  await expect(row).toContainText('available offline');
  await row.getByText('Install',{exact:true}).click();
  await expect(page.getByRole('dialog')).toContainText('winoid.pvz',{timeout:90000});
  expect(new Set(loads).size).toBe(6);
  await confirm(page);
  await expect(page.locator(icon('winoid.pvz'))).toBeAttached({timeout:20000});
  await page.unrouteAll({behavior:'wait'});
});

test('local installer accepts upper-case .APE reported as audio, shows completion and opens app',async({page},testInfo)=>{
  await page.evaluate(()=>{XP.launch('apeshop')});
  const picker=page.locator('.ape-shop input[type=file]');
  await expect(picker).toHaveAttribute('accept','.ape,application/x-winoid-ape');
  await picker.setInputFiles({name:'计时器.APE',mimeType:'audio/ape',buffer:Buffer.from(clock)});
  await expect(page.getByRole('dialog')).toContainText('计时器.APE');
  await page.evaluate(()=>{
    window.installProgressSeen=false;
    const observer=new MutationObserver(()=>{
      const installing=[...document.querySelectorAll('.ape-job')].some(card=>card.querySelector('strong')?.textContent==='Installing…'&&card.querySelector('progress'));
      if(installing){window.installProgressSeen=true;observer.disconnect();}
    });
    observer.observe(document.querySelector('.ape-jobs'),{childList:true,subtree:true});
  });
  await confirm(page);
  await expect.poll(()=>page.evaluate(()=>window.installProgressSeen)).toBe(true);
  const receipt=page.locator('.ape-job[data-done]');
  await expect(receipt).toContainText('Installation complete');
  await page.screenshot({path:testInfo.outputPath('completed.png')});
  await receipt.getByText('Open',{exact:true}).click();
  await expect(page.locator(app('winoid.clock'))).toBeVisible();
  await expect(receipt).toHaveCount(0);
});

test('Explorer shows real read progress and clears it on cancellation, success and corrupt files',async({page},testInfo)=>{
  await page.evaluate(base64=>{
    const binary=atob(base64);
    XP.storage.read=async ({session,id,apeOffset})=>{
      if(id==='bad')return {session,encoding:'base64',base64:btoa('nope'),totalBytes:4};
      if(apeOffset)await new Promise(resolve=>window.resumeRead=resolve);
      return {session,encoding:'base64',totalBytes:binary.length,base64:btoa(apeOffset?binary.slice(apeOffset):binary.slice(0,binary.length/2))};
    };
    window.openApe=(id='ok')=>{XP.openPhoneStorageEntry('abc',{id,name:'测试安装.APE',kind:'file'});};
    openApe();
  },Buffer.from(clock).toString('base64'));
  for(const cancel of [true,false]){
    const card=page.locator('.ape-job');
    await expect(card).toContainText('50%');
    await expect(card).toContainText('测试安装.APE');
    if(cancel)await page.screenshot({path:testInfo.outputPath('progress.png')});
    await page.evaluate(()=>resumeRead());
    await expect(page.getByRole('dialog')).toContainText('测试安装.APE');
    await expect(card).toHaveCount(0);
    if(cancel){await page.getByRole('dialog').getByText('Cancel').click();await page.evaluate(()=>openApe());}
    else await confirm(page);
  }
  await expect(page.locator('.ape-job')).toContainText('Installation complete');
  await page.getByRole('button',{name:'Dismiss',exact:true}).click();
  await page.evaluate(()=>openApe('bad'));
  await expect(page.getByRole('dialog')).toContainText('Invalid APE');
  await expect(page.locator('.ape-job')).toHaveCount(0);
});

test('PVZ falls back to the trusted bridge when WebView rejects the frame URL', async({page})=>{
  await page.route('**/ape-pvz/frame?**', route=>route.fulfill({status:403,body:''}));
  await page.evaluate(()=>{
    XP.nativeAvailable=true;
    window.offsets=[];
    XP.browserRequest=async(type,{action,offset,last})=>{
      if(action==='prepare')return {cached:true};
      if(action!=='frame'||last==='5')return {};
      offsets.push(offset);
      const size=Math.min(320*1024,640*480*4-offset);
      return {data:btoa('Z'.repeat(size)),sequence:5,more:offset+size<640*480*4};
    };
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toBeHidden();
  expect(await page.evaluate(()=>offsets)).toEqual([0,327680,655360,983040]);
  expect(await page.locator('.pvz-screen').evaluate(c=>c.getContext('2d').getImageData(639,479,1,1).data[0])).toBe(90);
});

test('PVZ identifies an early native exit and stops polling',async({page})=>{
  await page.route('**/ape-pvz/frame?**',route=>route.fulfill({status:404,body:''}));
  await page.evaluate(()=>{
    XP.nativeAvailable=true;
    window.stops=0;
    XP.browserRequest=async(type,{action})=>action==='frame'?{ended:true,code:159,frames:0}:{cached:true};
    XP.browserPost=(type,{action})=>{if(action==='stop')stops++;};
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toContainText('System call rejected. Exit code 159 · Frames 0');
  expect(await page.evaluate(()=>stops)).toBe(1);
});

test('PVZ uses native GPU frames and changes speed without restarting',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.pvzCalls=[];
    XP.browserRequest=async(type,message)=>{
      pvzCalls.push({type,...message});
      if(message.action==='prepare')return {cached:true};
      if(message.action==='start')return {renderer:'android'};
      return {mode:'android',frames:120,fps:59.5,renderer:'Test GPU',performanceHint:true};
    };
    XP.browserPost=(type,message)=>pvzCalls.push({type,...message});
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toBeHidden();
  await expect(page.locator('.pvz-info')).toHaveText('Android GLES · 59.5 FPS · 1×');
  await expect.poll(()=>page.evaluate(()=>pvzCalls.filter(call=>call.type==='apePvzLayout').length)).toBeGreaterThan(0);
  await page.locator('.pvz-select').nth(1).selectOption('2000');
  await expect(page.locator('.pvz-info')).toContainText('2×');
  const calls=await page.evaluate(()=>pvzCalls);
  expect(calls.filter(call=>call.action==='start')).toHaveLength(1);
  expect(calls.find(call=>call.action==='configure').speed).toBe(2000);
  expect(calls.some(call=>call.action==='frame'||call.action==='chunk')).toBe(false);
  await page.evaluate(()=>XP.activeWindow.close(true));
});

test('PVZ automatically falls back to CPU when native GPU exits',async({page})=>{
  await page.route('**/ape-pvz/frame?**',route=>route.fulfill({headers:{'X-Sequence':'1'},body:Buffer.alloc(640*480*4,127)}));
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.renderers=[];
    XP.browserRequest=async(type,message)=>{
      if(message.action==='prepare')return {cached:true};
      if(message.action==='start'){renderers.push(message.renderer);return {renderer:message.renderer};}
      return {ended:true,code:73,frames:0,issue:'graphics'};
    };
    XP.browserPost=()=>{};
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toBeHidden();
  expect(await page.evaluate(()=>renderers)).toEqual(['android','software']);
  expect(await page.locator('.pvz-screen').evaluate(canvas=>canvas.getContext('2d').getImageData(0,0,1,1).data[0])).toBe(127);
  await page.evaluate(()=>XP.activeWindow.close(true));
});

test('PVZ explicit GPU selection reports failure without switching renderers',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;XP.saveSetting('pvzOptions',{renderer:'android'});window.renderers=[];
    XP.browserRequest=async(type,message)=>{
      if(message.action==='prepare')return {cached:true};
      if(message.action==='start'){renderers.push(message.renderer);return {renderer:message.renderer};}
      return {ended:true,code:73,frames:0,issue:'graphics'};
    };
    XP.browserPost=()=>{};
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toContainText('Graphics initialization failed. Exit code 73 · Frames 0');
  expect(await page.evaluate(()=>renderers)).toEqual(['android']);
  await page.evaluate(()=>XP.activeWindow.close(true));
});

for(const theme of ['xp','win12'])test(`PVZ ${theme} controls stay in the titlebar and remain accessible in fullscreen`,async({page},testInfo)=>{
  await page.evaluate(theme=>{
    XP.saveSetting('theme',theme);XP.applySettings();XP.nativeAvailable=true;
    XP.browserRequest=async(type,message)=>{
      if(message.action==='prepare')return {cached:true};
      if(message.action==='start')return {renderer:'android'};
      return {mode:'android',frames:1,fps:60,renderer:'Test GPU'};
    };
    XP.browserPost=()=>{};
    XP.launchPvz({name:'Plants vs. Zombies',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  },theme);
  const win=page.locator('[data-window-id="ape-winoid.pvz"]'),header=win.locator('.xp-titlebar');
  await expect(page.locator('.pvz-loading')).toBeHidden();
  await expect(header.locator('.pvz-tools')).toBeVisible();
  await expect(win.locator('.xp-window-body .pvz-tools')).toHaveCount(0);
  for(const node of [header.locator('.pvz-fullscreen'),header.getByRole('combobox',{name:'Renderer. Changing it restarts the game'}),header.locator('.win-min')]){
    const bounds=await node.boundingBox(),row=await header.boundingBox();
    expect(bounds.y).toBeGreaterThanOrEqual(row.y);expect(bounds.y+bounds.height).toBeLessThanOrEqual(row.y+row.height+1);
  }
  const before=await win.boundingBox();
  await header.getByRole('combobox',{name:'Renderer. Changing it restarts the game'}).click();await page.keyboard.press('Escape');
  expect(await win.boundingBox()).toEqual(before);
  await page.screenshot({path:testInfo.outputPath('pvz-titlebar.png')});
  await header.locator('.pvz-fullscreen').click();
  await expect(win).toHaveClass(/desktop-fullscreen/);
  await expect(header.locator('.pvz-fullscreen')).toBeVisible();
  await expect(header.locator('.win-menu')).toBeVisible();
  await header.locator('.win-menu').click();
  await page.getByRole('menuitem',{name:'Exit full screen',exact:true}).click();
  await expect(win).not.toHaveClass(/desktop-fullscreen/);
  await header.locator('.win-min').click();await expect(win).toBeHidden();
  await page.evaluate(()=>XP.getWindow('ape-winoid.pvz').focus());await expect(win).toBeVisible();
});

test('PVZ narrow titlebar offers renderer and speed controls beside minimize',async({page})=>{
  await page.setViewportSize({width:380,height:700});
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.pvzCalls=[];
    XP.browserRequest=async(type,message)=>{
      pvzCalls.push(message);
      if(message.action==='prepare')return {cached:true};
      if(message.action==='start')return {renderer:'android'};
      return {mode:'android',frames:1,fps:60};
    };
    XP.browserPost=()=>{};
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toBeHidden();
  const win=page.locator('[data-window-id="ape-winoid.pvz"]');
  const edge=await win.locator('.resize-e').boundingBox();
  const distance=await page.evaluate(()=>(XP.getWindow('ape-winoid.pvz').box.width-340)*XP.scale);
  await page.mouse.move(edge.x+edge.width/2,edge.y+edge.height/2);await page.mouse.down();
  await page.mouse.move(edge.x+edge.width/2-distance,edge.y+edge.height/2);await page.mouse.up();
  await expect(win.getByRole('combobox',{name:'Renderer. Changing it restarts the game'})).toBeHidden();
  await expect(win.locator('.win-min')).toBeVisible();
  await win.locator('.win-menu').click();
  await expect(page.getByRole('menuitem',{name:'Renderer: Android GPU',exact:true})).toBeVisible();
  await page.getByRole('menuitem',{name:'Speed: 3×',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>pvzCalls.find(call=>call.action==='configure')?.speed)).toBe(3000);
  expect(await page.evaluate(()=>pvzCalls.filter(call=>call.action==='start').length)).toBe(1);
});

test('PVZ GPU setup error identifies display initialization instead of storage',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;XP.saveSetting('pvzOptions',{renderer:'android'});
    XP.browserRequest=async(type,message)=>{
      if(message.action==='prepare')return {cached:true};
      throw Object.assign(new Error('pvz_gpu_unavailable'),{code:'pvz_gpu_unavailable'});
    };
    XP.browserPost=()=>{};
    XP.launchPvz({name:'PVZ',id:'winoid.pvz'},async()=>({resources:{'pvz.zip':new Blob(['test'])}}));
  });
  await expect(page.locator('.pvz-loading')).toContainText('Android GPU display initialization failed. Try CPU compatibility mode.');
});
