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
    local: [t('离线 · 内置目录','Offline · Bundled catalog'), 'apeshop/']
  };
  const installed = new Map(), clients = new Map(), widgets = new Map();
  const limit = 100 * 1024 * 1024, viewer = 'winoid.html';
  const key = id => 'ape-' + id;
  const fail = error => XP.dialog({title, icon:'warning', message:error.message || String(error)});
  const invalid = () => { throw new Error(t('无效的 APE v1 安装包或清单。','Invalid APE v1 package or catalog.')); };
  const bytes = value => new TextEncoder().encode(value).length;
  const clamp = (x, lo, hi) => Math.max(lo, Math.min(hi, Math.round(x)));
  function parse(raw, catalog = false, size) {
    if (typeof raw !== 'string' || (size ?? bytes(raw)) > (catalog ? 524288 : limit)) invalid();
    let value;
    try { value = JSON.parse(raw); } catch { invalid(); }
    if (value?.format !== 'ape/1') invalid();
    const list = catalog ? value.apps : [value], seen = new Set();
    if (!Array.isArray(list) || list.length > 200) invalid();
    for (const item of list) {
      if (!item || typeof item.id !== 'string' || !/^[a-z][a-z0-9.-]{1,62}$/.test(item.id) || seen.has(item.id)) invalid();
      seen.add(item.id);
      for (const [field, max] of [['name',48],['version',24],['description',240],['icon',64000]]) {
        if (typeof item[field] !== 'string' || !item[field].trim() || item[field].length > max) invalid();
      }
      if (!/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/]+=*$/.test(item.icon)) invalid();
      if (catalog) {
        if (item.size !== undefined && (!Number.isSafeInteger(item.size) || item.size < 1 || item.size > limit)) invalid();
        if (item.sha256 !== undefined && (typeof item.sha256 !== 'string' || !/^[a-f0-9]{64}$/.test(item.sha256))) invalid();
        if (typeof item.file !== 'string' || !/^(?:[a-z][a-z0-9-]{0,31}\/)?[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\.ape$/.test(item.file)) invalid();
      } else if (typeof item.html !== 'string' || !item.html.trim()) invalid();
    }
    return catalog ? list : value;
  }

  // Packages live outside the small virtual-drive/localStorage quota.
  let db;
  const metadata = ({id,name,version,description,icon,widget}) => ({id,name,version,description,icon,widget});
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
  async function commit(pkg, remove = false) {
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
      XP.notify(title, pkg.name + (remove ? t(' 已卸载',' uninstalled') : t(' 已安装到桌面',' installed on desktop')));
    } catch (error) { fail(error); }
  }
  function matches(pkg, expected) {
    return ['id','name','version','icon','description'].every(field => pkg[field] === expected[field]);
  }
  async function installFile(file) {
    if(file.size>limit)return fail(Error(t('安装包超过 100 MiB','Package exceeds 100 MiB')));
    try { return await confirmInstall(parse(await file.text(),false,file.size)); }
    catch (error) { fail(error); }
  }
  async function install(raw, source) {
    try {
      return await confirmInstall(parse(raw),source);
    } catch (error) { fail(error); }
  }
  async function confirmInstall(pkg,source) {
    try {
      await ready;
      const old = installed.get(pkg.id);
      const label = old ? t('替换安装','Replace') : t('安装','Install');
      const info = [pkg.name + '  ' + (old ? old.version + ' → ' : '') + pkg.version, pkg.id, source,
        pkg.id === viewer ? t('将接收你打开的 HTML 文件。','Receives HTML files you open.') : '',
        pkg.widget === true ? t('支持桌面插件。','Supports a desktop widget.') : '',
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
        if (!payload || !matches(payload,pkg)) invalid();
        if (pkg.id==='winoid.pal') saves = await transaction(tx => tx.objectStore('saves').get(pkg.id));
      } catch (error) { if (clients.has(frame)) fail(error); return; }
      if (!clients.has(frame)) return;
      const {port1,port2} = new MessageChannel();
      client.port = port1;
      port1.onmessage = ({data}) => {
        if (!clients.has(frame) || widget || !data) return;
        if (data.type === 'focus') XP.getWindow(key(pkg.id))?.focus();
        if (data.type === 'picker') client.picking = data.open === true;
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
        state:read(pkg,'state'), layout:read(pkg,'widget')}, '*', [port2]);
    }, {once:true});
    frame.src = 'ape-runner.html';
    return frame;
  }
  function launch(pkg, file) {
    const id = key(pkg.id), old = XP.getWindow(id);
    if (old) {
      old.focus();
      const client = clients.get(old.body.querySelector('.ape-frame'));
      if (file && client) { client.file = file; client.port?.postMessage({file}); }
      return old;
    }
    const frame = runtime(pkg, false, file);
    return XP.openWindow({id, title:pkg.name, icon:pkg.icon, width:720, height:520,
      minWidth:320, minHeight:260, windowClass:'ape-window', content:frame,
      onDesktopFullscreenChanged:fullscreen=>clients.get(frame)?.port?.postMessage({fullscreen})});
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

  async function download(route, file, progress) {
    const api = !native && route === 'api';
    const base = native && route !== 'local' ? `ape-remote/${route}/` : sources[route][1];
    const url = base + file.split('/').map(encodeURIComponent).join('/') + (api ? '?ref=main' : '');
    const controller = new AbortController();
    const catalog=file==='index.json';
    let timer = setTimeout(() => controller.abort(), catalog ? 5000 : 30000);
    try {
      const response = await fetch(url, {signal:controller.signal, redirect:'error', credentials:'omit', cache:'no-store',
        headers:api ? {Accept:'application/vnd.github.raw+json'} : {}});
      if (!response.ok) throw new Error(t('下载失败，请刷新商店后重试。','Download failed. Refresh the store and try again.'));
      const maximum=catalog?524288:limit;
      if (Number(response.headers.get('content-length')) > maximum) invalid();
      const reader=response.body.getReader(), chunks=[];
      let count=0;
      for(;;){
        const {done,value}=await reader.read();
        if(done)break;
        count+=value.length;
        if(count>maximum){controller.abort();invalid();}
        chunks.push(value);
        if(!catalog){
          clearTimeout(timer); timer=setTimeout(()=>controller.abort(),30000);
          progress?.(count);
        }
      }
      const blob=new Blob(chunks);
      return catalog?blob.text():blob;
    } finally { clearTimeout(timer); }
  }
  async function fetchCatalog() {
    for (const route of Object.keys(sources)) {
      try { return {route, items:parse(await download(route,'index.json'),true)}; }
      catch { /* A proxy may return an HTML error page with status 200. */ }
    }
    throw new Error('catalog unavailable');
  }
  async function fetchPackage(pkg, preferred, progress) {
    const routes = preferred === 'local' ? ['local'] : new Set([preferred,...Object.keys(sources)]);
    const mirror = route => route === 'cdn' || route === 'proxy';
    const copies = new Set();
    for (const route of routes) {
      try {
        const blob = await download(route,pkg.file,progress);
        const digest = await crypto.subtle.digest('SHA-256',await blob.arrayBuffer());
        const hash = Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2,'0')).join('');
        if (pkg.sha256 && hash !== pkg.sha256) continue;
        // One mirror alone cannot authenticate its own catalog and executable.
        if (mirror(route) && (mirror(preferred) || !pkg.sha256) && !copies.has(hash)) {
          copies.add(hash);
          continue;
        }
        const parsed=parse(await blob.text(),false,blob.size);
        if(!matches(parsed,pkg))continue;
        return confirmInstall(parsed,sources[route][0]);
      } catch { /* Retry a different route on stale or invalid downloads. */ }
    }
    throw new Error(t('无法下载或核对安装包，请刷新商店后重试。','Package download or verification failed. Refresh the store and try again.'));
  }
  function shop() {
    const old = XP.getWindow('apeshop');
    if (old) { old.focus(); return old; }
    const root = E('div','ape-shop'), toolbar = E('div','ape-tools'), list = E('div','ape-list'), status = E('div','app-status');
    function button(parent, label, action) {
      const node = E('button','xp-button',label);
      node.onclick = action;
      parent.append(node);
      return node;
    }
    let catalog = [], bundled = [], route = 'local', library = false, selected = '';
    const categories = E('nav','ape-tools ape-categories');
    const category = item => item.file.includes('/') ? item.file.split('/')[0] : 'other';
    const labels = new Map([['',t('全部','All')],['widgets',t('桌面插件','Widgets')],['tools',t('实用工具','Tools')],['games',t('游戏','Games')],['other',t('其他','Other')]]);
    const discover = button(toolbar,t('发现','Discover'),() => { library = false; render(); });
    const installedTab = button(toolbar,t('已安装','Installed'),() => { library = true; render(); });
    const query = E('input','xp-input');
    query.type = 'search'; query.placeholder = t('搜索应用','Search apps'); query.oninput = render;
    toolbar.append(query);
    const reload = button(toolbar,'↻',load);
    reload.title = t('刷新','Refresh');
    const picker = E('input'); picker.type = 'file'; picker.hidden = true;
    picker.accept = '.ape,application/octet-stream,application/json,text/plain';
    picker.onchange = async () => {
      const file = picker.files[0]; picker.value = '';
      if (!file) return;
      try {
        if (!/\.ape$/i.test(file.name) || file.size > limit) invalid();
        await installFile(file);
      } catch (error) { fail(error); }
    };
    button(toolbar,t('本地安装','Local install'),() => picker.click());
    root.append(toolbar,categories,list,status,picker);
    const win = XP.openWindow({id:'apeshop',title,icon:'apeshop',width:680,height:445,minWidth:330,minHeight:250,content:root});
    function render() {
      discover.setAttribute('aria-pressed', String(!library)); installedTab.setAttribute('aria-pressed', String(library));
      list.replaceChildren();
      categories.replaceChildren();
      categories.hidden = library;
      const folders = new Set(['',...catalog.map(category)]);
      if (!folders.has(selected)) selected = '';
      for (const folder of folders) {
        const tab = button(categories,labels.get(folder) || folder,() => { selected = folder; render(); });
        tab.setAttribute('aria-pressed',String(folder === selected));
      }
      const items = library ? [...installed.values()] : catalog;
      for (const pkg of items) {
        if (!library && selected && category(pkg) !== selected) continue;
        if (![pkg.name,pkg.id,pkg.description].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())) continue;
        const row = E('article','ape-item'), details = E('div'), actions = E('div','ape-actions');
        details.append(E('strong','',pkg.name),E('small','','v'+pkg.version),E('p','',pkg.description));
        row.append(image(pkg.icon),details,actions); list.append(row);
        const current = installed.get(pkg.id);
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
        else if (!current || current.version !== pkg.version) {
          const preferred = bundled.includes(pkg) ? 'local' : route;
          const get = button(actions,current ? t('更换版本','Change version') : t('安装','Install'),async () => {
            get.disabled = true;
            const label=get.textContent;
            try { await fetchPackage(pkg,preferred,count=>{
              get.textContent=pkg.size?Math.min(100,Math.floor(100*count/pkg.size))+'%':(count/1048576).toFixed(1)+' MiB';
            }); } catch (error) { fail(error); }
            finally { get.disabled = false; get.textContent=label; }
          });
        }
      }
      if (!list.childElementCount) list.append(E('p','ape-empty',library && !installed.size ? t('还没有安装应用','No installed applications') : t('没有匹配的应用','No matching applications')));
    }
    async function load() {
      reload.disabled = true;
      status.textContent = t('正在连接 GitHub…','Connecting to GitHub…');
      const online = fetchCatalog().catch(() => null);
      try {
        if (!catalog.length) {
          try { bundled = catalog = parse(await download('local','index.json'),true); render(); } catch { /* Try GitHub. */ }
        }
        const result = await online;
        if (!result) throw new Error('catalog unavailable');
        // Mirrors may serve a catalog older than the APK's bundled release.
        catalog = result.items.map(item => {
          const local = bundled.find(app => app.id === item.id);
          if (!local) return item;
          const release = /^\d+\.\d+\.\d+$/;
          if (release.test(item.version) && release.test(local.version)) {
            return local.version.localeCompare(item.version,'en',{numeric:true}) > 0 ? local : item;
          }
          return item.file.includes('/') ? item : local;
        });
        route = result.route;
        status.textContent = sources[route][0] + '  ·  ' + catalog.length;
        render();
      } catch { status.textContent = t('目录加载失败','Catalog unavailable'); }
      finally { reload.disabled = false; }
    }
    win.renderShop = render;
    load();
    return win;
  }
  let lastView = 0;
  async function view(name,html,location) {
    const request = ++lastView, pkg = installed.get(viewer);
    const files = location?.root ? await XP.htmlResources(html,location) : {};
    if (pkg && pkg === installed.get(viewer) && request === lastView) return launch(pkg,{name,html,files});
  }
  XP.ape = {install, installFile, limit, entries, handles:name => /\.html?$/i.test(name) && installed.has(viewer), view};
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
