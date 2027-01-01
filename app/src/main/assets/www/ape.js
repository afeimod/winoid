(() => {
  'use strict';
  const {element:E, t, image} = XP;
  const title = t('APE 应用商店', 'APE Store');
  const native = location.hostname === 'appassets.androidplatform.net';
  const rawRoot = 'https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/';
  const sources = {
    raw: ['GitHub Raw', rawRoot],
    api: ['GitHub API', 'https://api.github.com/repos/afeimod/winoid/contents/apeshop/'],
    cdn: ['jsDelivr', 'https://cdn.jsdelivr.net/gh/afeimod/winoid@main/apeshop/'],
    proxy: ['gh-proxy.com', 'https://gh-proxy.com/' + rawRoot],
    proxy2: ['ghproxy.net', 'https://ghproxy.net/' + rawRoot],
    local: [t('离线 · 内置目录','Offline · Bundled catalog'), 'apeshop/']
  };
  const installed = new Map(), clients = new Map(), widgets = new Map();
  const viewer = 'winoid.html';
  const key = id => 'ape-' + id;
  const fail = error => XP.dialog({title, icon:'warning', message:error.message || String(error)});
  const invalid = () => { throw new Error(t('APE 安装包或清单无效、不完整。','Invalid APE package or catalog.')); };
  const bytes = value => new TextEncoder().encode(value).length;
  const clamp = (x, lo, hi) => Math.max(lo, Math.min(hi, Math.round(x)));
  function downloadLink(value) {
    if(typeof value!=='string'||!/^https?:\/\//i.test(value)||/[\u0000-\u001f\u007f\\]/.test(value))invalid();
    const url=new URL(value);
    if(!url.hostname || url.hostname==='appassets.androidplatform.net' || url.username || url.password || url.href.length>4096)invalid();
    return url;
  }
  function parse(raw, catalog = false, binary = false) {
    if (typeof raw !== 'string' || (catalog && bytes(raw)>524288)) invalid();
    let value;
    try { value = JSON.parse(raw); } catch { invalid(); }
    if (value?.format !== (binary?'ape/2':'ape/1')) invalid();
    const list = catalog ? value.apps : [value], seen = new Set();
    if (!Array.isArray(list) || list.length > 200) invalid();
    for (const item of list) {
      if (!item || typeof item.id !== 'string' || !/^[a-z][a-z0-9.-]{1,62}$/.test(item.id) || seen.has(item.id)) invalid();
      seen.add(item.id);
      const linked = catalog && (item.downloadUrl!==undefined || item.shareUrl!==undefined);
      if(linked && item.icon===undefined)item.icon='apeshop';
      for (const [field, max] of [['name',48],['version',24],['description',240],['icon',64000]]) {
        if (typeof item[field] !== 'string' || !item[field].trim() || item[field].length > max) invalid();
      }
      if (!(linked && item.icon==='apeshop') && !/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/]+=*$/.test(item.icon)) invalid();
      if (catalog) {
        if (item.size !== undefined && (!Number.isSafeInteger(item.size) || item.size < 1)) invalid();
        if (item.parts!==undefined && (!Array.isArray(item.parts)||!item.size||!item.sha256||
            item.parts.some(p=>!Number.isSafeInteger(p?.size)||p.size<=0||typeof p.sha256!=='string'||!/^[a-f0-9]{64}$/.test(p.sha256))||
            item.parts.reduce((n,p)=>n+p.size,0)>=item.size)) invalid();
        if (item.sha256 !== undefined && (typeof item.sha256 !== 'string' || !/^[a-f0-9]{64}$/.test(item.sha256))) invalid();
        if(linked){
          if(typeof item.category!=='string' || !/^[a-z][a-z0-9-]{0,31}$/.test(item.category) ||
              item.parts!==undefined || item.file!==undefined)invalid();
          for(const field of ['shareUrl','downloadUrl'])if(item[field]!==undefined)downloadLink(item[field]);
          if(item.shareCode!==undefined && (!item.shareUrl || typeof item.shareCode!=='string' || item.shareCode.length>64))invalid();
        } else if (typeof item.file !== 'string' || !/^(?:[a-z][a-z0-9-]{0,31}\/)?[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\.ape$/.test(item.file)) invalid();
      } else if (typeof item.html !== 'string' || !item.html.trim()) invalid();
      if(item.launcher!==undefined){XP.validateLinuxLauncher(item.launcher);if(item.widget===true)invalid();}
    }
    return catalog ? list : value;
  }

  // Packages live outside the small virtual-drive/localStorage quota.
  let db;
  const metadata = ({id,name,version,description,icon,widget,launcher}) => ({id,name,version,description,icon,widget,...(launcher?{launcher}:{})});
  function transaction(action, mode = 'readonly') {
    return new Promise((resolve, reject) => {
      const tx = db.transaction(['packages','saves','catalog'], mode);
      const request = action(tx);
      tx.oncomplete = () => resolve(request.result);
      tx.onabort = () => reject(tx.error);
    });
  }
  const ready = new Promise((resolve, reject) => {
    const request = indexedDB.open('winoid.ape', 3);
    request.onupgradeneeded = e => {
      if(!e.oldVersion) request.result.createObjectStore('packages', {keyPath:'id'});
      if (e.oldVersion < 2) request.result.createObjectStore('saves');
      // Keep large games out of memory until their window is opened.
      const catalog = request.result.createObjectStore('catalog', {keyPath:'id'});
      const cursor = request.transaction.objectStore('packages').openCursor();
      cursor.onsuccess = () => {
        if (!cursor.result) return;
        catalog.put(metadata(cursor.result.value));
        cursor.result.continue();
      };
    };
    request.onerror = () => reject(request.error);
    request.onsuccess = () => { db = request.result; resolve(); };
  }).then(async () => {
    for (const pkg of await transaction(tx => tx.objectStore('catalog').getAll())) {
      installed.set(pkg.id, pkg);
      updateWidget(pkg);
    }
    refresh();
  });
  ready.catch(() => XP.notify(title, t('无法读取已安装的应用。','Installed apps unavailable.')));
  function entries() {
    return Array.from(installed.values(), pkg => ({id:key(pkg.id), app:key(pkg.id), icon:pkg.icon, label:() => pkg.name}));
  }
  function refresh() {
    XP.extraPrograms = (XP.extraPrograms || []).filter(item => !item.ape).concat(
      {ape:true, app:'apeshop', icon:'apeshop', label:title}, entries().map(entry => ({...entry, ape:true})));
    XP.renderDesktop();
    XP.getWindow('apeshop')?.renderShop();
  }
  function stop(pkg) {
    XP.getWindow(key(pkg.id))?.close(true);
    widgets.get(pkg.id)?.remove();
    widgets.delete(pkg.id);
    for (const [frame, client] of clients) if (client.pkg === pkg) detach(frame);
  }
  // Jobs live above Explorer and the store, including while either window is minimized.
  const jobs=E('div','ape-jobs');
  document.querySelector('#screen').append(jobs);
  function progressCard(name,phase){
    const card=E('section','ape-job'), info=E('div','ape-job-info'),heading=E('strong','',phase);
    const detail=E('span','',name), meter=E('progress'), count=E('small');
    card.setAttribute('role','status');card.setAttribute('aria-live','polite');
    meter.setAttribute('aria-label',phase);
    info.append(heading,detail,meter,count);card.append(image('apeshop'),info);jobs.append(card);
    const start=performance.now();
    return {
      update(done,total){
        const size=bytes=>bytes>=1048576?(bytes/1048576).toFixed(1)+' MiB':bytes>=1024?(bytes/1024).toFixed(1)+' KiB':bytes+' B';
        if(total>0){
          meter.max=total;meter.value=done;
          const percent=done===total?100:Math.min(99,Math.round(100*done/total));
          count.textContent=percent+'% · '+size(done)+' / '+size(total);
        }else count.textContent=size(done);
      },
      phase(value){heading.textContent=value;meter.removeAttribute('value');count.textContent='';},
      remove(){card.remove();},
      async complete(pkg){
        // Wait for the transaction before displaying the success state, even on slow storage.
        await new Promise(resolve=>setTimeout(resolve,Math.max(0,400-(performance.now()-start))));
        if(installed.get(pkg.id)?.version!==pkg.version){card.remove();return;}
        for(const item of jobs.children)if(item.dataset.done===pkg.id)item.remove();
        card.dataset.done=pkg.id;
        heading.textContent=t('安装完成','Installation complete');
        detail.textContent=pkg.name+' · '+pkg.version+t(' 已添加到桌面',' added to desktop');
        meter.remove();count.remove();card.firstChild.replaceWith(image(pkg.icon));
        const open=E('button','xp-button',t('打开','Open')),dismiss=E('button','ape-job-close','×');
        dismiss.setAttribute('aria-label',t('关闭提示','Dismiss'));
        open.onclick=()=>{card.remove();const app=installed.get(pkg.id);if(app)launch(app);};
        dismiss.onclick=()=>card.remove();card.append(open,dismiss);
        setTimeout(()=>card.remove(),8000);
      }
    };
  }
  async function commit(pkg, remove = false) {
    const job=remove?null:progressCard(pkg.name,t('正在安装…','Installing…'));
    try {
      const item = metadata(pkg);
      await transaction(tx => {
        if (!remove) {
          tx.objectStore('catalog').put(item);
          return tx.objectStore('packages').put(pkg);
        }
        tx.objectStore('catalog').delete(pkg.id);
        tx.objectStore('saves').delete(pkg.id);
        return tx.objectStore('packages').delete(pkg.id);
      }, 'readwrite');
      if (installed.has(pkg.id)) stop(installed.get(pkg.id));
      const settings = XP.getSetting('desktopEntrySettings', {});
      if (remove) {
        if(pkg.id==='winoid.pvz' && XP.nativeAvailable)XP.browserPost('apePvz',{action:'remove'});
        if(pkg.id==='winoid.minecraft' && XP.nativeAvailable)XP.browserPost('apeMinecraft',{action:'remove'});
        if(pkg.launcher?.type==='linux-arm64' && XP.nativeAvailable)XP.browserPost('apeLinux',{action:'remove',appId:pkg.id});
        installed.delete(pkg.id);
        delete settings[key(pkg.id)];
        for (const part of ['state','widget']) localStorage.removeItem('winoid.setting.' + partKey(pkg, part));
      } else {
        installed.set(pkg.id, item);
        if (settings[key(pkg.id)]) settings[key(pkg.id)].hidden = false;
        updateWidget(item);
      }
      XP.saveSetting('desktopEntrySettings', settings);
      refresh();
      if(remove){
        jobs.querySelector('[data-done="'+pkg.id+'"]')?.remove();
        XP.notify(title,pkg.name+t(' 已卸载',' uninstalled'));
      }else await job.complete(pkg);
    } catch (error) {
      job?.remove();
      fail(error.name==='QuotaExceededError'?Error(t('可用存储空间不足，安装未完成。','Not enough storage to install.')):error);
    }
  }
  function matches(pkg, expected, strictLauncher=false) {
    const a=pkg.launcher,b=expected.launcher;
    const sameLauncher=(!a&&!b)||!!(a&&b&&['type','libc','resource','entry','display','presentation','renderer','sha256','size','unpackedSize'].every(field=>a[field]===b[field])&&JSON.stringify(a.args)===JSON.stringify(b.args));
    return ['id','name','version','icon','description'].every(field => pkg[field] === expected[field]) && (!(strictLauncher||b)||sameLauncher);
  }
  async function readPackage(file) {
    const prefix=new DataView(await file.slice(0,8).arrayBuffer());
    if(prefix.byteLength<8 || prefix.getUint32(0)!==0x41504532)return parse(await file.text());
    let offset=8+prefix.getUint32(4,true);
    if(offset>file.size)invalid();
    const pkg=parse(await file.slice(8,offset).text(),false,true);
    if(!Array.isArray(pkg.blocks))invalid();
    const resources=Object.assign(Object.create(null),pkg.resources);
    for(const block of pkg.blocks){
      if(typeof block?.name!=='string'||!block.name||Object.hasOwn(resources,block.name)||
         !Number.isSafeInteger(block.size)||block.size<1||block.size>file.size-offset)invalid();
      resources[block.name]=file.slice(offset,offset+block.size);
      offset+=block.size;
    }
    if(offset!==file.size)invalid();
    delete pkg.blocks;
    pkg.resources=resources;
    return pkg;
  }
  async function installFile(file,source) {
    const job=progressCard(source||file.name||'APE',t('正在读取安装包…','Reading package…'));
    try {
      // Copy picked files out of the transient content URI in bounded chunks.
      // Explorer supplies a reader so its first storage request is already visible.
      if(typeof file==='function')file=await file(job.update);
      else if(file instanceof File){
        const chunks=[],step=4*1024*1024;
        for(let offset=0;offset<file.size;offset+=step){
          const data=await file.slice(offset,offset+step).arrayBuffer();
          if(data.byteLength!==Math.min(step,file.size-offset))invalid();
          chunks.push(new Blob([data]));job.update(offset+data.byteLength,file.size);
        }
        source??=file.name;file=new Blob(chunks);
      }
      job.phase(t('正在检查安装包…','Checking package…'));
      const pkg=await readPackage(file);
      return await confirmInstall(pkg,source);
    } catch(error){fail(error);}
    finally {job.remove();}
  }
  async function install(raw, source) {
    return installFile(new Blob([raw]),source);
  }
  async function confirmInstall(pkg,source) {
    try {
      await ready;
      const old = installed.get(pkg.id);
      const label = old ? t('替换安装','Replace') : t('安装','Install');
      const info = [pkg.name + '  ' + (old ? old.version + ' → ' : '') + pkg.version, pkg.id, source,
        pkg.id === viewer ? t('将接收你打开的 HTML 文件。','Receives HTML files you open.') : '',
        pkg.widget === true ? t('支持桌面插件。','Supports a desktop widget.') : '',
        pkg.launcher?.type==='linux-arm64'?t('使用 Linux ARM64 启动器；原生程序可访问 Winoid 的应用文件。','Uses the Linux ARM64 launcher; native programs can access Winoid app files.'):'',
        t('此应用包含脚本，请仅安装可信来源的包。','Contains scripts. Only install packages you trust.')];
      XP.dialog({title:label + ' APE', icon:pkg.icon, message:info.filter(Boolean).join('\n'), width:430, height:264,
        buttons:[{label:t('取消','Cancel')},{label,onClick:() => commit(pkg)}]});
    } catch (error) { fail(error); }
  }
  function uninstall(pkg) {
    XP.dialog({title, icon:pkg.icon, message:t('卸载并删除应用数据？','Uninstall and delete app data?') + '\n' + pkg.name,
      buttons:[{label:t('取消','Cancel')},{label:t('卸载','Uninstall'),onClick:() => commit(pkg,true)}]});
  }

  const partKey = (pkg, part) => 'ape.' + part + '.' + pkg.id;
  const read = (pkg, part) => XP.getSetting(partKey(pkg, part), {});
  function broadcast(pkg, data) {
    for (const client of clients.values()) if (client.pkg === pkg) client.port?.postMessage(data);
  }
  const androidKeys={
    DPAD_LEFT:['ArrowLeft',37],DPAD_UP:['ArrowUp',38],DPAD_RIGHT:['ArrowRight',39],DPAD_DOWN:['ArrowDown',40],
    DPAD_CENTER:['Enter',13],ENTER:['Enter',13],BUTTON_A:['Enter',13],BUTTON_B:['Escape',27],ESCAPE:['Escape',27],
    SPACE:['Space',32,' '],DEL:['Backspace',8],FORWARD_DEL:['Delete',46],TAB:['Tab',9],
    CTRL_LEFT:['ControlLeft',17,'Control'],SHIFT_LEFT:['ShiftLeft',16,'Shift'],ALT_LEFT:['AltLeft',18,'Alt'],
    HOME:['Home',36],MOVE_HOME:['Home',36],MOVE_END:['End',35],PAGE_UP:['PageUp',33],PAGE_DOWN:['PageDown',34],
    INSERT:['Insert',45],SYSRQ:['PrintScreen',44],NUMPAD_ENTER:['NumpadEnter',13,'Enter'],
    NUMPAD_ADD:['NumpadAdd',107,'+'],NUMPAD_SUBTRACT:['NumpadSubtract',109,'-'],NUMPAD_MULTIPLY:['NumpadMultiply',106,'*'],
    NUMPAD_DIVIDE:['NumpadDivide',111,'/'],NUMPAD_DOT:['NumpadDecimal',110,'.'],
    COMMA:['Comma',188],PERIOD:['Period',190],SLASH:['Slash',191],SEMICOLON:['Semicolon',186],APOSTROPHE:['Quote',222],
    LEFT_BRACKET:['BracketLeft',219],RIGHT_BRACKET:['BracketRight',221],MINUS:['Minus',189],EQUALS:['Equal',187],
    BACKSLASH:['Backslash',220],GRAVE:['Backquote',192]
  };
  function normalizeKey(event){
    const name=event.androidKey;
    let [code,keyCode,key]=androidKeys[name]||[];
    if(/^[A-Z0-9]$/.test(name)){
      code=(name>='A'?'Key':'Digit')+name;keyCode=name.charCodeAt(0);
      key=event.character||(event.shiftKey?name:name.toLowerCase());
    }else if(/^F\d{1,2}$/.test(name)){code=name;keyCode=111+Number(name.slice(1));}
    else if(/^NUMPAD_\d$/.test(name)){key=name.at(-1);code='Numpad'+key;keyCode=96+Number(key);}
    return {...event,key:key||event.character||code||'Unidentified',code:code||name,keyCode:keyCode||0};
  }
  let inputFrame;
  function syncInput(win){
    const frame=win?.body.querySelector('.ape-frame'), client=clients.get(frame);
    if(inputFrame!==frame){
      clients.get(inputFrame)?.port?.postMessage({input:{action:'reset'}});
      inputFrame=frame;
    }
    // Let Chromium handle text selection, composition and nested document focus.
    if(win?.pvzInput)return win.id;
    if(client && !(client.nativeKeys && frame===document.activeElement))return win.id;
  }
  function input(win,event){
    syncInput(win);
    if(win?.pvzInput)return win.pvzInput(event);
    const client=clients.get(inputFrame);
    if(!client?.port)return false;
    client.port.postMessage({input:event});
    return true;
  }
  function detach(frame) {
    clients.get(frame)?.port?.close();
    clients.delete(frame);
  }
  function runtime(pkg, widget, file) {
    const frame = E('iframe','ape-frame');
    frame.title = pkg.name;
    frame.setAttribute('sandbox','allow-scripts');
    frame.referrerPolicy = 'no-referrer';
    const client = {pkg, file};
    clients.set(frame, client);
    frame.addEventListener('load', async () => {
      let payload, saves;
      try {
        payload = await transaction(tx => tx.objectStore('packages').get(pkg.id));
        if (!payload || !matches(payload,pkg,true)) invalid();
        if (pkg.id==='winoid.pal') saves = await transaction(tx => tx.objectStore('saves').get(pkg.id));
      } catch (error) { if (clients.has(frame)) fail(error); return; }
      if (!clients.has(frame)) return;
      const {port1,port2} = new MessageChannel();
      client.port = port1;
      port1.onmessage = ({data}) => {
        if (!clients.has(frame) || widget || !data) return;
        if (data.type === 'nativeKeys') { client.nativeKeys=data.enabled===true; XP.syncDesktopInput(); }
        if (data.type === 'focus') XP.getWindow(key(pkg.id))?.focus();
        if (data.type === 'picker') client.picking = data.open === true;
        if (data.type === 'palControls' && pkg.id==='winoid.pal' && client.settingsButton) {
          client.settingsButton.disabled=data.available!==true;
          client.settingsButton.setAttribute('aria-pressed',String(data.editing===true));
        }
        if (data.type === 'explore' && pkg.id === viewer) XP.launch('explorer','__computer__');
        if (data.type === 'fullscreen' && [viewer,'winoid.pal'].includes(pkg.id)) XP.getWindow(key(pkg.id))?.setDesktopFullscreen(data.enabled===true);
        if (data.type === 'saveGame' && pkg.id==='winoid.pal' && data.saves && Object.keys(data.saves).length<=10 &&
            Object.entries(data.saves).every(([name,value])=>/^\d\.rpg$/.test(name)&&value instanceof Uint8Array&&value.byteLength<=512*1024)) {
          transaction(tx=>tx.objectStore('saves').put(data.saves,pkg.id),'readwrite').catch(fail);
        }
        if (data.type === 'widget' && pkg.widget === true) updateWidget(pkg, data.options);
        if (data.type === 'save' && typeof data.state === 'string' && data.state.length <= 65536) {
          try {
            const state = JSON.parse(data.state);
            if (XP.saveSetting(partKey(pkg,'state'), state)) broadcast(pkg,{state});
          } catch { /* Ignore malformed app messages. */ }
        }
      };
      frame.contentWindow.postMessage({html:payload.html, resources:payload.resources || {}, saves, native, lang:XP.lang, widget, file:client.file,
        palTitlebar:pkg.id==='winoid.pal'&&!widget,fullscreen:XP.getWindow(key(pkg.id))?.desktopFullscreen===true,
        state:read(pkg,'state'), layout:read(pkg,'widget')}, '*', [port2]);
    }, {once:true});
    frame.src = 'ape-runner.html';
    return frame;
  }
  function palTitlebar(frame) {
    const bar=E('div','ape-title-actions'),settings=E('button','ape-title-button'),full=E('button','ape-title-button');
    bar.setAttribute('role','toolbar');bar.setAttribute('aria-label',t('游戏控制','Game controls'));
    for(const type of ['pointerdown','dblclick','contextmenu'])bar.addEventListener(type,event=>event.stopPropagation());
    const keyboard='<svg viewBox="0 0 20 20" aria-hidden="true" focusable="false"><rect x="2" y="4" width="16" height="12" rx="2"/><path d="M5 7h1m3 0h1m3 0h2M5 10h1m3 0h1m3 0h2M6 13h8"/></svg>';
    const expand='M7 3H3v4m10-4h4v4M3 13v4h4m10-4v4h-4';
    const collapse='M3 7h4V3m6 0v4h4M7 17v-4H3m10 4v-4h4';
    settings.type=full.type='button';
    settings.innerHTML=keyboard;settings.disabled=true;
    settings.title=t('按键设置','Control settings');settings.setAttribute('aria-label',settings.title);
    settings.setAttribute('aria-pressed','false');
    full.innerHTML='<svg viewBox="0 0 20 20" aria-hidden="true" focusable="false"><path/></svg>';
    const client=clients.get(frame);client.settingsButton=settings;
    settings.onclick=()=>client.port?.postMessage({palControl:'settings'});
    full.onclick=()=>{const win=XP.getWindow(key(client.pkg.id));win?.setDesktopFullscreen(!win.desktopFullscreen);};
    function sync(fullscreen) {
      full.title=fullscreen?t('退出全屏','Exit full screen'):t('全屏','Full screen');
      full.setAttribute('aria-label',full.title);full.setAttribute('aria-pressed',String(fullscreen));
      full.querySelector('path').setAttribute('d',fullscreen?collapse:expand);
    }
    sync(false);bar.append(settings,full);
    return {bar,sync};
  }
  function launch(pkg, file) {
    const id = key(pkg.id), old = XP.getWindow(id);
    if (old) {
      old.focus();
      const client = clients.get(old.body.querySelector('.ape-frame'));
      if (file && client) { client.file = file; client.port?.postMessage({file}); }
      return old;
    }
    jobs.querySelector('[data-done="'+pkg.id+'"]')?.remove();
    if(pkg.id==='winoid.pvz')return XP.launchPvz(pkg,()=>transaction(tx=>tx.objectStore('packages').get(pkg.id)));
    if(pkg.id==='winoid.minecraft')return XP.launchMinecraft(pkg,()=>transaction(tx=>tx.objectStore('packages').get(pkg.id)));
    if(pkg.launcher?.type==='linux-arm64')return XP.launchLinuxApe(pkg,()=>transaction(tx=>tx.objectStore('packages').get(pkg.id)));
    if (pkg.id==='winoid.pal') {
      const toast = document.querySelector('#notification');
      if (toast?.querySelector('strong')?.textContent===title) toast.hidden=true;
    }
    const frame = runtime(pkg, false, file);
    const controls=pkg.id==='winoid.pal'?palTitlebar(frame):null;
    return XP.openWindow({id, title:pkg.name, icon:pkg.icon, width:720, height:520,
      minWidth:320, minHeight:260, windowClass:'ape-window', content:frame,
      titlebarContent:controls?.bar,
      onDesktopFullscreenChanged:fullscreen=>{controls?.sync(fullscreen);clients.get(frame)?.port?.postMessage({fullscreen});}});
  }
  document.addEventListener('xp:windowclosed', () => {
    for (const frame of clients.keys()) if (!frame.isConnected) detach(frame);
  });
  const back = XP.handleBack;
  XP.handleBack = () => {
    const client = clients.get(XP.activeWindow?.body.querySelector('.ape-frame'));
    if (!client?.picking) return back();
    client.picking = false;
    client.port.postMessage({dismissPicker:true});
    return true;
  };

  const desktop = document.querySelector('#desktop');
  function updateWidget(pkg, change) {
    if (pkg.widget !== true) return;
    let box = widgets.get(pkg.id);
    const saved = read(pkg,'widget'), w = desktop.clientWidth, h = desktop.clientHeight;
    const layout = {enabled:false, x:w-302, y:22, width:280, height:138, opacity:100, ...saved};
    if (change) {
      if (typeof change.enabled === 'boolean') layout.enabled = change.enabled;
      for (const field of ['x','y','width','height','opacity']) if (Number.isFinite(change[field])) layout[field] = change[field];
    }
    layout.width = clamp(layout.width,96,w); layout.height = clamp(layout.height,54,h);
    layout.x = clamp(layout.x,0,w-layout.width); layout.y = clamp(layout.y,0,h-layout.height);
    layout.opacity = clamp(layout.opacity,0,100);
    if (change) {
      if (!XP.saveSetting(partKey(pkg,'widget'), layout)) return;
      broadcast(pkg,{layout});
    }
    if (!layout.enabled) {
      if (box) { detach(box.firstChild); box.remove(); widgets.delete(pkg.id); }
      return;
    }
    if (!box) {
      box = E('div','ape-widget');
      box.title = pkg.name;
      const grip = E('span','ape-grip');
      box.append(runtime(pkg,true), grip);
      widgets.set(pkg.id,box);
      desktop.after(box);
      box.ondblclick = () => launch(pkg);
      box.onpointerdown = event => {
        if (event.button !== 0) return;
        box.setPointerCapture(event.pointerId);
        const {offsetLeft:x,offsetTop:y,offsetWidth:width,offsetHeight:height} = box;
        box.onpointermove = move => {
          const dx = (move.clientX-event.clientX)/XP.scale, dy = (move.clientY-event.clientY)/XP.scale;
          updateWidget(pkg, event.target === grip ? {width:Math.min(w-x,width+dx),height:Math.min(h-y,height+dy)} : {x:x+dx,y:y+dy});
        };
        box.onlostpointercapture = () => { box.onpointermove = null; };
      };
    }
    Object.assign(box.style,{left:layout.x+'px',top:layout.y+'px',width:layout.width+'px',height:layout.height+'px'});
  }
  new ResizeObserver(() => { for (const id of widgets.keys()) updateWidget(installed.get(id)); }).observe(desktop);

  async function download(route, file, progress, expected) {
    const api = !native && route === 'api';
    const base = native && route !== 'local' ? `ape-remote/${route}/` : sources[route][1];
    const url = base + file.split('/').map(encodeURIComponent).join('/') + (api ? '?ref=main' : '');
    const controller = new AbortController();
    const catalog=file==='index.json'||file==='release.json';
    let timer = setTimeout(() => controller.abort(), catalog ? 5000 : 30000);
    try {
      const response = await fetch(url, {signal:controller.signal, redirect:'error', credentials:'omit', cache:'no-store',
        headers:api ? {Accept:'application/vnd.github.raw+json'} : {}});
      if (!response.ok) throw new Error(t('下载失败，请刷新商店后重试。','Download failed. Refresh the store and try again.'));
      const maximum=catalog?524288:expected??Infinity;
      if (Number(response.headers.get('content-length')) > maximum) invalid();
      const reader=response.body.getReader(), chunks=[];
      let count=0;
      for(;;){
        const {done,value}=await reader.read();
        if(done)break;
        count+=value.length;
        if(count>maximum){controller.abort();invalid();}
        chunks.push(new Blob([value]));
        if(!catalog){
          clearTimeout(timer); timer=setTimeout(()=>controller.abort(),30000);
          progress?.(count);
        }
      }
      if(expected && count!==expected)invalid();
      const blob=new Blob(chunks);
      return catalog?blob.text():blob;
    } finally { clearTimeout(timer); }
  }
  const routes = {
    auto:t('自动切换','Automatic'), proxy:t('国内代理 1','Proxy 1')+' · gh-proxy.com',
    proxy2:t('国内代理 2','Proxy 2')+' · ghproxy.net', raw:t('GitHub 直连','GitHub Raw'),
    api:'GitHub API', cdn:'jsDelivr CDN'
  };
  const mirror = route => ['cdn','proxy','proxy2'].includes(route);
  function routeOrder(preference) {
    const fallback = mirror(preference) ? ['proxy','proxy2','raw','api','cdn'] : ['raw','api','cdn','proxy','proxy2'];
    return [...new Set([preference,...fallback])].filter(name=>Object.hasOwn(sources,name) && name!=='local');
  }
  async function fetchCatalog(preference,pinned) {
    // Authenticate mirror listings against the APK or another route before downloading large parts.
    const seen = new Map();
    for (const route of routeOrder(preference)) {
      try {
        const items = parse(await download(route,'index.json'),true);
        const fingerprint = JSON.stringify(items);
        if (seen.has(fingerprint)) return {route:seen.get(fingerprint),items};
        if (!mirror(route) || fingerprint===JSON.stringify(pinned)) return {route,items};
        seen.set(fingerprint,route);
      } catch { /* Try the next catalog. */ }
    }
    return null;
  }
  async function digest(blob){
    const bytes=await crypto.subtle.digest('SHA-256',await blob.arrayBuffer());
    return Array.from(new Uint8Array(bytes), b => b.toString(16).padStart(2,'0')).join('');
  }
  async function fetchPart(file, expected, sha256, preferred, progress) {
    const routes = preferred === 'local' ? ['local'] : [...routeOrder(preferred),'local'];
    const copies = new Set();
    for (const route of routes) {
      try {
        const blob = await download(route,file,n=>progress(n,sources[route][0]),expected);
        const hash=await digest(blob);
        if (sha256 && hash !== sha256) continue;
        // One mirror alone cannot authenticate its own catalog and executable.
        if (mirror(route) && !sha256 && !copies.has(hash)) {
          copies.add(hash);
          continue;
        }
        return {blob,source:sources[route][0]};
      } catch { /* Retry a different route on stale or invalid downloads. */ }
    }
    throw new Error(t('无法下载或核对安装包，请刷新商店后重试。','Package download or verification failed. Refresh the store and try again.'));
  }
  async function fetchPackage(pkg,preferred,progress){
    const parts=pkg.parts||[], blobs=[], origins=new Set();
    const first={size:pkg.size && pkg.size-parts.reduce((n,p)=>n+p.size,0),sha256:pkg.sha256};
    const all=[first,...parts], received=all.map(()=>0);
    let next=0, failed=false;
    async function worker(){
      while(!failed && next<all.length){
        const i=next++,part=all[i];
        const {blob,source}=await fetchPart(pkg.file+(i?'.'+i:''),part.size,part.sha256,preferred,(n,via)=>{
          received[i]=n;
          if(!failed)progress(received.reduce((sum,value)=>sum+value,0),via);
        });
        blobs[i]=blob;origins.add(source);received[i]=blob.size;
      }
    }
    try { await Promise.all([worker(),worker()]); } finally { failed=true; }
    const parsed=await readPackage(new Blob(blobs));
    if(!matches(parsed,pkg))invalid();
    return confirmInstall(parsed,[...origins].join(', '));
  }
  function shop() {
    const old = XP.getWindow('apeshop');
    if (old) { old.focus(); return old; }
    const root = E('div','ape-shop'), sidebar = E('aside','ape-sidebar'), workspace = E('div','ape-workspace');
    const toolbar = E('header','ape-tools'), scroll = E('main','ape-content'), list = E('div','ape-list'), status = E('div','app-status');
    const paths = {
      bag:'M6 7h12l1 13H5L6 7Zm3 0V5a3 3 0 0 1 6 0v2',
      discover:'m12 3 2.6 6.4L21 12l-6.4 2.6L12 21l-2.6-6.4L3 12l6.4-2.6L12 3Z',
      library:'M4 4h6v6H4V4Zm10 0h6v6h-6V4ZM4 14h6v6H4v-6Zm10 0h6v6h-6v-6Z',
      download:'M12 3v12m-5-5 5 5 5-5M4 16v5h16v-5',
      route:'M5 5h14M5 12h14M5 19h14M8 3v4m8 3v4m-8 3v4',
      search:'M10.5 18a7.5 7.5 0 1 0 0-15 7.5 7.5 0 0 0 0 15Zm5.5-2 5 5',
      refresh:'M20 8a8.5 8.5 0 1 0 .1 8M20 3v6h-6',
      plus:'M12 5v14M5 12h14',
      link:'m10 14 4-4m-6 6-2 2a4.2 4.2 0 0 1-6-6l4-4a4.2 4.2 0 0 1 6 0m0 8a4.2 4.2 0 0 0 6 0l4-4a4.2 4.2 0 0 0-6-6l-2 2'
    };
    function symbol(name) {
      const node=E('span','ape-symbol');
      node.setAttribute('aria-hidden','true');
      node.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="'+paths[name]+'"/></svg>';
      return node;
    }
    function decorate(node, name) {
      const label=E('span','',node.textContent);
      node.replaceChildren(symbol(name),label);
      return node;
    }
    function button(parent, label, action) {
      const node = E('button','xp-button',label);
      node.type='button';
      node.onclick = action;
      parent.append(node);
      return node;
    }
    let catalog = [], bundled = [], route = 'local', tab = 'discover', selected = '';
    let generation=0, preference=XP.getSetting('apeRoute','auto');
    if(!Object.hasOwn(routes,preference))preference='auto';
    let downloads = [], downloadRequest = 0, catalogStatus = '', loadingCatalog = false, loadingDownloads = false;
    const brand=E('div','ape-brand'), brandText=E('div');
    brandText.append(E('strong','','APE'),E('span','',t('应用商店','APP STORE')));
    brand.append(symbol('bag'),brandText);
    const navigation=E('nav','ape-navigation'), utilities=E('div','ape-utilities');
    navigation.setAttribute('aria-label',t('商店导航','Store navigation'));
    sidebar.append(brand,E('div','ape-nav-caption',t('你的应用空间','YOUR SPACE')),navigation,utilities);
    const hero=E('section','ape-hero'), heroText=E('div','ape-hero-copy'), art=E('div','ape-hero-art');
    heroText.append(E('span','ape-eyebrow',t('让桌面更有意思','A LITTLE MORE YOU')),E('h1','',t('小应用，大可能。','Small apps. Big possibilities.')),
      E('p','',t('发现实用工具、经典游戏，还有属于你的桌面小组件。','Useful tools, familiar games, and little things that make your desktop yours.')));
    art.setAttribute('aria-hidden','true');
    const artWindow=E('div','ape-art-window'), artDots=E('div','ape-art-dots');
    artDots.append(E('i'),E('i'),E('i'));
    artWindow.append(artDots,symbol('bag'),E('b','','APE'));
    const artTile=E('div','ape-art-tile');artTile.append(symbol('discover'));
    const artTile2=E('div','ape-art-tile ape-art-tile-small');artTile2.append(symbol('library'));
    art.append(E('div','ape-art-orbit'),artWindow,artTile,artTile2);hero.append(heroText,art);
    const section=E('div','ape-section-heading'), heading=E('h2'), results=E('span','ape-results');
    results.setAttribute('role','status');results.setAttribute('aria-live','polite');section.append(heading,results);
    const search=E('label','ape-search');
    const footer=E('footer','ape-footer');footer.append(E('span','ape-connection'),status,E('span','ape-footer-brand','APE / Winoid'));
    const localDownload = async id => {
      const response = await fetch('ape-downloads/'+encodeURIComponent(id),{cache:'no-store',headers:{'X-Winoid-APE':'1'}});
      if (!response.ok) throw Error(t('文件不可用，请刷新或选择本地安装。','File unavailable. Refresh or choose Local install.'));
      return response;
    };
    async function loadDownloads() {
      const request = ++downloadRequest;
      loadingDownloads=true;
      if(tab==='downloads')render();
      try {
        const items = await (await localDownload('list')).json();
        if (request!==downloadRequest) return;
        downloads = items;
      } catch (error) { if (tab==='downloads' && request===downloadRequest) fail(error); }
      finally { if(request===downloadRequest){loadingDownloads=false;if(tab==='downloads')render(true);} }
    }
    function showTab(next) {
      tab = next; query.value = '';scroll.scrollTop=0;
      if (next==='downloads') loadDownloads();else render(true);
    }
    const categories = E('nav','ape-tools ape-categories');
    const category = item => !item.file ? item.category : item.file.includes('/') ? item.file.split('/')[0] : 'other';
    const labels = new Map([['',t('全部','All')],['widgets',t('桌面插件','Widgets')],['tools',t('实用工具','Tools')],['games',t('游戏','Games')],['other',t('其他','Other')]]);
    const discover = decorate(button(navigation,t('发现','Discover'),() => showTab('discover')),'discover');
    const installedTab = decorate(button(navigation,t('已安装','Installed'),() => showTab('library')),'library');
    const installedCount=E('span','ape-nav-count');installedCount.setAttribute('aria-hidden','true');installedTab.append(installedCount);
    const downloadsTab = XP.nativeAvailable && decorate(button(navigation,t('已下载','Downloads'),()=>showTab('downloads')),'download');
    const choose = decorate(button(utilities,t('下载线路 ▾','Route ▾'),()=>{
      const bounds=choose.getBoundingClientRect();
      XP.showContextMenu(bounds.left,bounds.bottom,Object.entries(routes).map(([name,label])=>({
        label,checked:preference===name,action:()=>{
          preference=name;XP.saveSetting('apeRoute',name);load();
        }
      })));
    }),'route');
    const query = E('input','xp-input');
    query.type = 'search'; query.placeholder = t('搜索你的下一个好应用','Find your next favorite app');query.setAttribute('aria-label',t('搜索应用','Search apps')); query.oninput = ()=>render();
    search.append(symbol('search'),query);toolbar.append(search);
    const reload = button(toolbar,'',()=>tab==='downloads'?loadDownloads():load());
    reload.classList.add('ape-refresh');reload.append(symbol('refresh'));
    reload.title = t('刷新','Refresh');reload.setAttribute('aria-label',reload.title);
    const picker = E('input'); picker.type = 'file'; picker.hidden = true;
    picker.accept = '.ape,application/x-winoid-ape';
    picker.onchange = async () => {
      const file = picker.files[0]; picker.value = '';
      if (!file) return;
      try {
        if (!/\.ape$/i.test(file.name)) invalid();
        await installFile(file);
      } catch (error) { fail(error); }
    };
    const localInstall=decorate(button(toolbar,t('本地安装','Local install'),() => picker.click()),'plus');localInstall.classList.add('ape-primary','ape-local-install');
    async function openLink(value,direct,listing) {
      let url;
      try {
        url=downloadLink(value.trim());
      } catch { return fail(Error(t('请输入有效的 HTTP 或 HTTPS 链接。','Enter a valid HTTP or HTTPS URL.'))); }
      if (XP.nativeAvailable) showTab('downloads');
      if (!direct || !XP.nativeAvailable) return XP.openBrowser(url.href);
      try {
        const expected=listing?{id:listing.id,version:listing.version,size:listing.size,sha256:listing.sha256}:undefined;
        await XP.browserRequest('apeDownload',{url:url.href,expected});
        XP.notify(title,t('已加入 LinBrowser 下载队列。完成后请在“已下载”中安装。','Queued in LinBrowser. Install from Downloads when complete.'));
      } catch (error) { fail(error); }
    }
    decorate(button(utilities,t('链接下载','Download link'),()=>XP.dialog({
      title:t('网盘或在线下载','Cloud or online download'),icon:'apeshop',width:450,height:230,
      message:XP.nativeAvailable ? t('网盘分享页用内置浏览器打开。完整 .ape 直链可直接下载，完成后在“已下载”中安装。',
        'Open a cloud share in LinBrowser or download a direct .ape link. Install from Downloads when complete.') :
        t('网页预览版下载完整 .ape 后请选“本地安装”。','In web preview, download the complete .ape and choose Local install.'),
      input:{placeholder:'https://'},buttons:[{label:t('浏览器打开','Open link'),onClick:value=>openLink(value,false)},
        ...XP.nativeAvailable?[{label:t('直链下载','Direct download'),onClick:value=>openLink(value,true)}]:[],
        {label:t('取消','Cancel')}]
    })),'link');
    function card(icon,name,version,description) {
      const row=E('article','ape-item'), top=E('div','ape-item-heading'), info=E('div','ape-item-info');
      const details=E('div','ape-item-details'),actions=E('div','ape-actions');
      info.append(E('strong','',name));if(version)info.append(E('small','','v'+version));
      const summary=E('p','',description);summary.title=description;
      top.append(image(icon),info);details.append(summary);row.append(top,details,actions);list.append(row);
      row.style.setProperty('--card-index',Math.min(list.childElementCount-1,7));
      return {row,details,actions};
    }
    function empty(message) {
      const panel=E('div','ape-empty');panel.append(symbol(query.value?'search':'bag'),E('h3','',message));
      const searching=!!query.value.trim();
      panel.append(E('p','',searching?t('试试其他关键词，或浏览全部应用。','Try a different search, or explore all apps.'):
        tab==='downloads'?t('通过链接下载应用，完成后就会显示在这里。','Your completed app downloads will appear here.'):
        t('安装喜欢的应用，让桌面更合心意。','Find something you like and make yourself at home.')));
      if(searching)button(panel,t('清除搜索','Clear search'),()=>{query.value='';render(true);query.focus();});
      else if(tab==='library')button(panel,t('去发现应用','Explore apps'),()=>showTab('discover'));
      list.append(panel);
    }
    function skeleton() {
      for(let i=0;i<4;i++){
        const tile=E('div','ape-skeleton');tile.setAttribute('aria-hidden','true');tile.append(E('i'),E('b'),E('span'),E('span'));list.append(tile);
      }
    }
    function renderDownloads() {
      for (const item of downloads) {
        if (!item.name.toLowerCase().includes(query.value.trim().toLowerCase())) continue;
        const {actions}=card('apeshop',item.name,'',(item.size/1048576).toFixed(2)+' MiB · '+new Date(item.time).toLocaleString());
        const install = button(actions,t('安装','Install'),async () => {
          install.disabled = true; install.textContent=t('读取中…','Reading…');
          try {
            const blob = await (await localDownload(item.id)).blob();
            if (blob.size!==item.size) invalid();
            const pkg=await readPackage(blob);
            const expected=item.expected || catalog.find(app=>!app.file && app.id===pkg.id && app.version===pkg.version);
            if(expected){
              if(expected.id!==pkg.id || expected.version!==pkg.version || expected.size && expected.size!==blob.size)invalid();
              if(expected.sha256 && expected.sha256!==await digest(blob))invalid();
            }
            await confirmInstall(pkg,'LinBrowser · '+item.name);
          } catch (error) { fail(error); }
          finally { install.disabled=false; install.textContent=t('安装','Install'); }
        });
      }
      results.textContent=list.childElementCount+' '+t('个下载','downloads');
      if (!list.childElementCount) {if(loadingDownloads)skeleton();else empty(t('还没有下载的应用','No downloads yet'));}
    }
    scroll.append(hero,section,categories,list);workspace.append(toolbar,scroll,footer);root.append(sidebar,workspace,picker);
    const win = XP.openWindow({id:'apeshop',title,icon:'apeshop',width:930,height:680,minWidth:330,minHeight:280,content:root,windowClass:'ape-store-window'});
    function render(animate=false) {
      const library = tab==='library', downloading = tab==='downloads';
      discover.setAttribute('aria-pressed', String(tab==='discover'));
      installedTab.setAttribute('aria-pressed', String(library));
      if (downloadsTab) downloadsTab.setAttribute('aria-pressed', String(downloading));
      root.dataset.view=tab;root.dataset.loading=String(downloading?loadingDownloads:loadingCatalog);
      installedCount.textContent=installed.size;
      reload.disabled = downloading?loadingDownloads:loadingCatalog;
      status.textContent = downloading ? 'LinBrowser · '+downloads.length : catalogStatus;
      hero.hidden=library||downloading||!!selected||!!query.value.trim();
      heading.textContent=query.value.trim()?t('搜索结果','Search results'):library?t('你的应用','Your collection'):downloading?t('下载与安装','Ready when you are'):selected?labels.get(selected)||selected:t('发现好应用','Made for your desktop');
      list.dataset.animate=String(animate===true);list.setAttribute('aria-busy',String(downloading?loadingDownloads:loadingCatalog&&!catalog.length));
      list.replaceChildren();
      categories.replaceChildren();
      categories.hidden = library || downloading;
      if (downloading) return renderDownloads();
      const folders = new Set(['',...catalog.map(category)]);
      if (!folders.has(selected)) selected = '';
      for (const folder of folders) {
        const tab = button(categories,labels.get(folder) || folder,() => { selected = folder; render(true); });
        tab.setAttribute('aria-pressed',String(folder === selected));
      }
      const items = library ? [...installed.values()] : catalog;
      for (const pkg of items) {
        if (!library && selected && category(pkg) !== selected) continue;
        if (![pkg.name,pkg.id,pkg.description].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())) continue;
        const {row,details,actions}=card(pkg.icon,pkg.name,pkg.version,pkg.description);
        const current = installed.get(pkg.id);
        if(current){row.dataset.installed='true';const badge=E('span','ape-installed-badge',t('已添加','Added'));details.prepend(badge);}
        if(pkg.size)details.append(E('small','ape-size',pkg.size<1048576?Math.max(1,Math.round(pkg.size/1024))+' KB':(pkg.size/1048576).toFixed(1)+' MB'));
        if (current) button(actions,t('打开','Open'),() => launch(current));
        if (library && XP.getSetting('desktopEntrySettings', {})[key(pkg.id)]?.hidden) {
          button(actions,t('恢复图标','Restore icon'),() => {
            const settings = XP.getSetting('desktopEntrySettings', {});
            delete settings[key(pkg.id)].hidden;
            XP.saveSetting('desktopEntrySettings', settings);
            refresh();
          });
        }
        if (library) button(actions,t('卸载','Uninstall'),() => uninstall(pkg));
        else if (!pkg.file) {
          if(pkg.shareCode)details.append(E('p','',t('提取码 ','Share code ')+pkg.shareCode));
          for(const [url,direct,label] of [[pkg.downloadUrl,true,t('直链下载','Direct download')],[pkg.shareUrl,false,t('网盘下载','Cloud download')]]){
            if(!url)continue;
            const link=button(actions,label,()=>openLink(url,direct,pkg));
            link.title=new URL(url).hostname;
          }
        } else if (!current || current.version !== pkg.version) {
          const preferred = bundled.includes(pkg) ? 'local' : route;
          if(preferred==='local' && pkg.id==='winoid.pvz')details.append(E('small','',t('已内置 · 可离线安装','Bundled · available offline')));
          const get = button(actions,current ? t('更换版本','Change version') : t('安装','Install'),async () => {
            get.disabled = true;
            const label=get.textContent;
            const start=performance.now();
            try { await fetchPackage(pkg,preferred,(count,via)=>{
              const speed=count/1048576/Math.max(.1,(performance.now()-start)/1000);
              status.textContent=via+' · '+speed.toFixed(1)+' MiB/s · '+pkg.name;
              get.textContent=pkg.size?Math.min(100,Math.floor(100*count/pkg.size))+'%':(count/1048576).toFixed(1)+' MiB';
            }); } catch (error) { fail(error); }
            finally { get.disabled = false; get.textContent=label; if(tab==='discover')status.textContent=catalogStatus; }
          });
        }
      }
      results.textContent=list.childElementCount+' '+t('个应用','apps');
      if (!list.childElementCount) {
        if(!library&&loadingCatalog&&!catalog.length)skeleton();
        else empty(library && !installed.size ? t('还没有安装应用','No installed applications') : t('没有匹配的应用','No matching applications'));
      }
    }
    async function load() {
      const current=++generation;
      loadingCatalog = true;
      choose.title=routes[preference];
      catalogStatus = routes[preference]+' · '+t('正在读取目录…','Loading catalog…'); render();
      try {
        const pinned = native ? await download('local','release.json').then(raw=>parse(raw,true)).catch(()=>[]) : [];
        if(current!==generation)return;
        const online = fetchCatalog(preference,pinned);
        if (!bundled.length) {
          try {
            const local=parse(await download('local','index.json'),true);
            if(current!==generation)return;
            const game=pinned.find(app=>app.id==='winoid.pvz'&&app.file==='games/植物大战僵尸.ape');
            if(game&&XP.deviceInfo?.bundlePvz)local.push(game);
            bundled=local;
            if(!catalog.length){catalog=bundled;render();}
          } catch { /* Try GitHub. */ }
        }
        const result = await online || {route:'local',items:bundled};
        if(current!==generation)return;
        if(!result.items.length)throw new Error('catalog unavailable');
        // Mirrors may serve a catalog older than the APK's bundled release.
        catalog = result.items.map(item => {
          const local = bundled.find(app => app.id === item.id);
          if (!local) return item;
          if(local.id==='winoid.pvz' && local.version===item.version)return local;
          const release = /^\d+\.\d+\.\d+$/;
          if (release.test(item.version) && release.test(local.version)) {
            return local.version.localeCompare(item.version,'en',{numeric:true}) > 0 ? local : item;
          }
          return !item.file || item.file.includes('/') ? item : local;
        });
        // A freshly installed APK can precede the remote index or a mirror refresh.
        for(const app of bundled)if(app.id==='winoid.pvz' && !catalog.some(item=>item.id===app.id))catalog.push(app);
        route = result.route;
        catalogStatus = routes[preference]+' → '+sources[route][0]+' · '+catalog.length;
      } catch { if(current===generation)catalogStatus = t('目录加载失败','Catalog unavailable'); }
      finally { if(current===generation){ loadingCatalog = false; render(true); } }
    }
    win.renderShop = render;
    win.reloadDownloads = loadDownloads;
    load();
    return win;
  }
  addEventListener('xp:ape-downloaded',()=>{
    XP.getWindow('apeshop')?.reloadDownloads();
    XP.notify(title,t('APE 下载完成，可在商店“已下载”中安装。','APE download complete. Install from Downloads in the store.'));
  });
  let lastView = 0;
  async function view(name,html,location) {
    const request = ++lastView, pkg = installed.get(viewer);
    const files = location?.root ? await XP.htmlResources(html,location) : {};
    if (pkg && pkg === installed.get(viewer) && request === lastView) return launch(pkg,{name,html,files});
  }
  XP.ape = {input, syncInput, normalizeKey, install, installFile, entries, handles:name => /\.html?$/i.test(name) && installed.has(viewer), view};
  const baseLaunch = XP.launch;
  XP.launch = function(name, ...args) {
    if (name === 'apeshop') return shop();
    if (typeof name === 'string' && name.startsWith('ape-')) {
      const pkg = installed.get(name.slice(4));
      return pkg ? launch(pkg) : XP.notify(title,t('应用未安装','App not installed'));
    }
    return baseLaunch.call(this,name,...args);
  };
})();
