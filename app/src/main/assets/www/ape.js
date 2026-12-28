(() => {
  'use strict';
  const {element:E, t, image} = XP;
  const title = t('APE 应用商店', 'APE Store');
  const remote = location.hostname === 'appassets.androidplatform.net' ? 'ape-remote/' :
    'https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/';
  const installed = new Map(), clients = new Map(), widgets = new Map();
  const limit = 3 * 1024 * 1024, viewer = 'winoid.html';
  const key = id => 'ape-' + id;
  const fail = error => XP.dialog({title, icon:'warning', message:error.message || String(error)});
  const invalid = () => { throw new Error(t('无效的 APE v1 安装包或清单。','Invalid APE v1 package or catalog.')); };
  const bytes = value => new TextEncoder().encode(value).length;
  const clamp = (x, lo, hi) => Math.max(lo, Math.min(hi, Math.round(x)));
  function parse(raw, catalog = false) {
    if (typeof raw !== 'string' || bytes(raw) > (catalog ? 524288 : limit)) invalid();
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
        if (typeof item.file !== 'string' || !/^[a-z0-9][a-z0-9._-]{0,95}\.ape$/.test(item.file)) invalid();
      } else if (typeof item.html !== 'string' || !item.html.trim()) invalid();
    }
    return catalog ? list : value;
  }

  // Packages live outside the small virtual-drive/localStorage quota.
  let db;
  function transaction(action, mode = 'readonly') {
    return new Promise((resolve, reject) => {
      const tx = db.transaction('packages', mode);
      const request = action(tx.objectStore('packages'));
      tx.oncomplete = () => resolve(request.result);
      tx.onabort = () => reject(tx.error);
    });
  }
  const ready = new Promise((resolve, reject) => {
    const request = indexedDB.open('winoid.ape', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('packages', {keyPath:'id'});
    request.onerror = () => reject(request.error);
    request.onsuccess = () => { db = request.result; resolve(); };
  }).then(async () => {
    for (const pkg of await transaction(store => store.getAll())) {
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
      await transaction(store => remove ? store.delete(pkg.id) : store.put(pkg), 'readwrite');
      if (installed.has(pkg.id)) stop(installed.get(pkg.id));
      const settings = XP.getSetting('desktopEntrySettings', {});
      if (remove) {
        installed.delete(pkg.id);
        delete settings[key(pkg.id)];
        for (const part of ['state','widget']) localStorage.removeItem('winoid.setting.' + partKey(pkg, part));
      } else {
        installed.set(pkg.id, pkg);
        if (settings[key(pkg.id)]) settings[key(pkg.id)].hidden = false;
        updateWidget(pkg);
      }
      XP.saveSetting('desktopEntrySettings', settings);
      refresh();
      XP.notify(title, pkg.name + (remove ? t(' 已卸载',' uninstalled') : t(' 已安装到桌面',' installed on desktop')));
    } catch (error) { fail(error); }
  }
  async function install(raw, expected) {
    try {
      const pkg = parse(raw);
      if (expected && ['id','name','version','icon','description'].some(field => pkg[field] !== expected[field])) invalid();
      await ready;
      const old = installed.get(pkg.id);
      const label = old ? t('替换安装','Replace') : t('安装','Install');
      const info = [pkg.name + '  ' + (old ? old.version + ' → ' : '') + pkg.version, pkg.id,
        pkg.id === viewer ? t('将接收你打开的 HTML 文件。','Receives HTML files you open.') : '',
        pkg.widget === true ? t('支持桌面插件。','Supports a desktop widget.') : '',
        t('此应用包含脚本，请仅安装可信来源的包。','Contains scripts. Only install packages you trust.')];
      XP.dialog({title:label + ' APE', icon:pkg.icon, message:info.filter(Boolean).join('\n'), width:430, height:242,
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
    frame.addEventListener('load', () => {
      if (!clients.has(frame)) return;
      const {port1,port2} = new MessageChannel();
      client.port = port1;
      port1.onmessage = ({data}) => {
        if (!clients.has(frame) || widget || !data) return;
        if (data.type === 'focus') XP.getWindow(key(pkg.id))?.focus();
        if (data.type === 'widget' && pkg.widget === true) updateWidget(pkg, data.options);
        if (data.type === 'save' && typeof data.state === 'string' && data.state.length <= 65536) {
          try {
            const state = JSON.parse(data.state);
            if (XP.saveSetting(partKey(pkg,'state'), state)) broadcast(pkg,{state});
          } catch { /* Ignore malformed app messages. */ }
        }
      };
      frame.contentWindow.postMessage({html:pkg.html, lang:XP.lang, widget, file:client.file,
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
      minWidth:320, minHeight:260, windowClass:'ape-window', content:frame});
  }
  document.addEventListener('xp:windowclosed', () => {
    for (const frame of clients.keys()) if (!frame.isConnected) detach(frame);
  });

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
    layout.opacity = clamp(layout.opacity,10,100);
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
    Object.assign(box.style,{left:layout.x+'px',top:layout.y+'px',width:layout.width+'px',height:layout.height+'px',opacity:layout.opacity/100});
  }
  new ResizeObserver(() => { for (const id of widgets.keys()) updateWidget(installed.get(id)); }).observe(desktop);

  async function download(base, file) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), file === 'index.json' ? 6000 : 16000);
    try {
      const response = await fetch(base + file, {signal:controller.signal, redirect:'error', credentials:'omit', cache:'no-store'});
      if (!response.ok) throw new Error(t('下载失败，请刷新商店后重试。','Download failed. Refresh the store and try again.'));
      if (Number(response.headers.get('content-length')) > limit) invalid();
      return await response.text();
    } finally { clearTimeout(timer); }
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
    let catalog = [], local = true, library = false;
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
        await install(await file.text());
      } catch (error) { fail(error); }
    };
    button(toolbar,t('本地安装','Local install'),() => picker.click());
    root.append(toolbar,list,status,picker);
    const win = XP.openWindow({id:'apeshop',title,icon:'apeshop',width:680,height:445,minWidth:330,minHeight:250,content:root});
    function render() {
      discover.setAttribute('aria-pressed', String(!library)); installedTab.setAttribute('aria-pressed', String(library));
      list.replaceChildren();
      const items = library ? [...installed.values()] : catalog;
      for (const pkg of items) {
        if (![pkg.name,pkg.id,pkg.description].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())) continue;
        const row = E('article','ape-item'), details = E('div'), actions = E('div','ape-actions');
        details.append(E('strong','',pkg.name),E('small','','v'+pkg.version),E('p','',pkg.description));
        row.append(image(pkg.icon),details,actions); list.append(row);
        const current = installed.get(pkg.id);
        if (current) button(actions,t('打开','Open'),() => launch(current));
        if (library) button(actions,t('卸载','Uninstall'),() => uninstall(pkg));
        else if (!current || current.version !== pkg.version) {
          const base = local ? 'apeshop/' : remote;
          const get = button(actions,current ? t('更换版本','Change version') : t('安装','Install'),async () => {
            get.disabled = true;
            try { await install(await download(base,pkg.file),pkg); } catch (error) { fail(error); }
            finally { get.disabled = false; }
          });
        }
      }
      if (!list.childElementCount) list.append(E('p','ape-empty',library && !installed.size ? t('还没有安装应用','No installed applications') : t('没有匹配的应用','No matching applications')));
    }
    async function load() {
      reload.disabled = true;
      status.textContent = t('正在连接 GitHub…','Connecting to GitHub…');
      const online = download(remote,'index.json').then(raw => parse(raw,true)).catch(() => null);
      try {
        if (!catalog.length) {
          try { catalog = parse(await download('apeshop/','index.json'),true); render(); } catch { /* Try GitHub. */ }
        }
        const result = await online;
        if (result) { catalog = result; local = false; }
        else { catalog = parse(await download('apeshop/','index.json'),true); local = true; }
        status.textContent = (local ? t('离线 · 内置目录','Offline · Bundled catalog') : 'GitHub · afeimod/winoid') + '  ·  ' + catalog.length;
        render();
      } catch { status.textContent = t('目录加载失败','Catalog unavailable'); }
      finally { reload.disabled = false; }
    }
    win.renderShop = render;
    load();
    return win;
  }
  XP.ape = {install, entries, handles:name => /\.html?$/i.test(name) && installed.has(viewer),
    view:(name,html) => launch(installed.get(viewer),{name,html})};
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
