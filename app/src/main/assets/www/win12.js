/* Windows 12 theme. The shell retains ownership of windows, input and menus. */
(() => {
  'use strict';
  const XP = window.XP;
  const { element: el, image, t, getSetting: get, saveSetting: save } = XP;
  const $ = id => document.getElementById(id);
  const screen = $('screen'), start = $('start-menu'), tray = $('tray-popup');
  const base = 'assets/win12/';
  const icons = {
    windows:'flag', computer:'computer', folder:'folder', recycle:'bin', calculator:'calculator',
    info:'info', user:'person', cmd:'cmd', widgets:'widgets', moon:'moon', sun:'sun',
    settings:'settings_48_color', display:'computer', control:'options_48_color',
    documents:'document_folder_24_color', txt:'document_text_48_color', file:'document_48_color',
    pictures:'image_48_color', media:'video_48_color', music:'headphones_48_color',
    search:'search_sparkle_48_color', paint:'paint_brush_32_color', help:'question_circle_48_color',
    network:'globe_24_color', notepad:'notebook_32_color', apps:'apps_48_color',
    calendar:'calendar_48_color', clock:'clock_48_color', camera:'camera_24_color', email:'mail_48_color',
    dialer:'phone_48_color', recorder:'mic_48_color', contacts:'book_contacts_48_color',
    warning:'warning_48_color', error:'error_circle_48_color', taskmgr:'chart_multiple_32_color',
    home:'home_48_color', sms:'chat_48_color', security:'shield_48_color', games:'puzzle_piece_48_color',
    favorites:'star_48_color', logoff:'lock_closed_48_color', run:'code_block_48_color',
    maps:'location_ripple_24_color', restart:'arrow_sync_24_color', alarm:'clock_alarm_48_color',
    wifi:'wifi_24_color', accessories:'toolbox_32_color', shutdown:'power', mouse:'mouse',
    keyboard:'keyboard', volume:'volume', feedback:'chat_48_color', phone:'phone_48_color'
  };
  // A shortcut created under this theme may be opened on Luna later.
  const fallback = { feedback:'help', camera:'pictures', contacts:'user', calendar:'settings',
    recorder:'volume', phone:'computer', dialer:'network', alarm:'settings', maps:'network',
    email:'network', sms:'notepad', games:'minesweeper', taskmgr:'computer', security:'settings', accessories:'folder' };
  let active = false, mode = 'light';
  const wallpaper = (value = mode) => 'url("' + base + (value === 'dark' ? 'dark' : 'light') + '.webp")';
  const locale = XP.lang === 'en' ? 'en-US' : 'zh-CN';
  const userName = () => get('userName', 'Administrator');
  const avatar = () => image(get('userIcon', 'user'), 'w12-avatar');
  const themeLabel = t('主题', 'Themes');
  const settingsLabel = t('设置', 'Settings');
  const managerLabel = t('任务管理器', 'Task Manager');
  function button(label, action, cls = '', symbol = label) {
    const b = el('button', cls, symbol);
    b.type = 'button'; b.title = label; b.setAttribute('aria-label', label); b.onclick = action;
    return b;
  }
  function sync() {
    const next = get('theme', 'xp') === 'win12';
    const nextMode = get('win12Mode', 'light') === 'dark' ? 'dark' : 'light';
    if (active === next && mode === nextMode) return false;
    const changed = active !== next;
    active = next; mode = nextMode;
    if (active) {
      screen.dataset.theme = 'win12'; screen.dataset.mode = mode;
    } else {
      delete screen.dataset.theme; delete screen.dataset.mode;
      for (const id of ['w12-settings', 'w12-about', 'w12-tasks', 'w12-feedback']) XP.getWindow(id)?.close();
    }
    if (changed) {
      const name = active ? 'Windows 12' : 'Windows XP';
      document.title = 'winoid · ' + name;
      screen.setAttribute('aria-label', name + t(' 桌面', ' Desktop'));
      $('start-button').querySelector('img').src = active ? XP.icon('windows') : 'assets/icons/windows-flag.png';
      for (const key of ['mouse', 'volume']) $(key === 'mouse' ? 'input-mode' : 'volume-button').querySelector('img').src = XP.icon(key);
      $('w12-mode')?.remove();
      for (const node of screen.querySelectorAll('img[data-shell-icon]')) {
        if (!node.closest('#start-menu,#desktop,#quick-launch,#tray-popup') && node.getAttribute('src') === node.dataset.iconSrc) {
          node.src = node.dataset.iconSrc = XP.icon(node.dataset.shellIcon);
        }
      }
      tray.replaceChildren();
    }
    document.querySelector('meta[name="theme-color"]').content = active ? (mode === 'light' ? '#d3d7fb' : '#202136') : '#245edb';
    return true;
  }
  function toggleMode() {
    save('win12Mode', mode === 'dark' ? 'light' : 'dark');
    XP.applySettings();
    XP.getWindow('display-properties')?.setThemeMode(mode);
  }
  function desktopEntries(entries) {
    const pc = entries.find(item => item.id === 'computer');
    return [
      { ...pc, label: () => t('此电脑', 'This PC') },
      { id:'settings', icon:'settings', app:'settings', label:() => settingsLabel },
      { id:'about-win12', icon:'info', app:'winver', label:() => t('关于 Win12', 'About Win12') },
      entries.find(item => item.id === 'ie'),
      { id:'feedback', icon:'feedback', app:'feedback', label:() => t('反馈中心','Feedback Hub') },
      ...entries.filter(item => item.id !== 'computer' && item.id !== 'ie')
    ];
  }
  function catalog() {
    const rows = XP.shortcuts.catalog().filter(item => !item.args);
    const add = (app, icon, label, args) => rows.push({app, icon, label, args});
    add('settings', 'settings', settingsLabel);
    add('taskmgr', 'taskmgr', managerLabel);
    add('feedback','feedback',t('反馈中心','Feedback Hub'));
    add('security', 'security', t('安全中心', 'Security'));
    add('recycle', 'recycle', t('回收站', 'Recycle Bin'));
    add('minesweeper', 'minesweeper', t('扫雷', 'Minesweeper'));
    add('display', 'windows', themeLabel, {tab:'theme'});
    for (const item of rows) {
      if (Object.hasOwn(icons, item.app) && !['display','music','phone'].includes(item.app)) item.icon = item.app;
      if (item.app === 'explorer') { item.icon = 'folder'; item.label = t('文件资源管理器', 'File Explorer'); }
      if (item.app === 'winver') item.label = t('关于 Win12', 'About Win12');
      if (item.app === 'camera') item.label = t('相机', 'Camera');
    }
    return rows.sort((a,b) => a.label.localeCompare(b.label, locale));
  }
  function appButton(item) {
    const b = button(item.label, event => {
      if (XP.shortcuts.consumeStartClick(b, event)) return;
      XP.closeStartMenu(); XP.launch(item.app, item.args);
    }, 'w12-item', '');
    b.append(image(item.icon), el('span','',item.label));
    XP.shortcuts.bindStartItem(b, item);
    return b;
  }
  function fileButton(file) {
    const name = XP.fs.displayName(file);
    const b = button(name, () => {
      XP.closeStartMenu(); tray.hidden = true;
      const current = XP.fs.get(file.id);
      if (current) XP.openFile(current);
    }, 'w12-item', '');
    const text = el('span','',name);
    text.append(el('small','',new Date(file.modified).toLocaleString(locale,{dateStyle:'short',timeStyle:'short'})));
    b.append(image(XP.fileIcon(file)), text);
    return b;
  }
  function recent(list, files, limit) {
    list.replaceChildren(...files.slice(0,limit).map(fileButton));
    if (!files.length) list.append(el('p','w12-muted',t('最近没有文件', 'No recent files')));
  }
  function clock(node, date) {
    const format = get('clockFormat','auto');
    const time = date.toLocaleTimeString(locale, {hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:format === '12' || (format === 'auto' && XP.lang === 'en')});
    const day = date.toLocaleDateString(locale);
    node.textContent = time + '\n' + day; node.title = date.toLocaleString(locale);
    if (!start.hidden && $('w12-time')) {
      $('w12-time').textContent = time;
      $('w12-day').textContent = date.toLocaleDateString(locale,{dateStyle:'full'});
    }
  }
  function renderStart(root) {
    root.replaceChildren(); root.classList.remove('w12-expanded');
    const apps = catalog(), files = XP.fs.recentFiles();
    const left = el('section','w12-left'), right = el('section','w12-right');
    const account = button(userName(), () => XP.launch('users'), 'w12-account', '');
    account.append(avatar(), el('span','',userName()));
    const search = el('input','w12-search'); search.type = 'search';
    search.placeholder = t('搜索应用和文件', 'Search apps and files'); search.setAttribute('aria-label',search.placeholder);
    const list = el('div','w12-list');
    function filter() {
      const q = search.value.trim().toLocaleLowerCase();
      list.replaceChildren(...apps.filter(a => (a.label + ' ' + a.app).toLocaleLowerCase().includes(q)).map(appButton));
      if (q) list.append(...files.filter(f => XP.fs.displayName(f).toLocaleLowerCase().includes(q)).map(fileButton));
      if (!list.children.length) list.append(el('p','w12-muted',t('没有匹配的项目','No matching items')));
    }
    search.oninput = filter;
    search.onkeydown = event => {
      if (event.isComposing) return;
      if (event.key === 'Enter') list.querySelector('button')?.click();
      if (event.key === 'ArrowDown') list.querySelector('button')?.focus();
    };
    filter(); left.append(account, search, list);
    const top = el('div','w12-top'), folders = el('div','w12-folders w12-card');
    for (const [key,label,show] of [['documents',t('文档','Documents'),true],['pictures',t('图片','Pictures'),get('startShowPictures',true)],['music',t('音乐','Music'),get('startShowMusic',true)]]) {
      if (show) folders.append(appButton({app:'explorer',icon:key,label,args:key}));
    }
    const time = el('div','w12-date'), hour = el('div'), day = el('small');
    hour.id = 'w12-time'; day.id = 'w12-day';
    const expand = button(t('展开或还原','Expand or restore'), () => root.classList.toggle('w12-expanded'), '', '⤢');
    const lockButton = button(t('锁定','Lock'), () => lock($('session-overlay')), '', '');
    const power = button(t('电源','Power'), () => XP.shutdown('shutdown'), '', '');
    lockButton.append(image('logoff')); power.append(image('shutdown'));
    time.append(hour, day, expand, lockButton, power);
    top.append(folders, time);
    function section(name, more, body, render) {
      const card = el('section','w12-card'), head = el('div','w12-heading',name);
      let expanded = false;
      const toggle = button(more, () => {
        expanded = !expanded;
        toggle.textContent = expanded ? t('返回','Back') : more;
        toggle.setAttribute('aria-label',toggle.textContent);
        card.classList.toggle('w12-more',expanded);
        render(expanded); body.scrollTop = 0;
      },'w12-accent');
      head.append(toggle); card.append(head,body); render(false); return card;
    }
    const grid = el('div','w12-pins'), recommended = el('div','w12-recent');
    const pinned = ['calculator','camera','feedback','winver','explorer','notepad','settings','security','games','iexplore','taskmgr','terminal'];
    right.append(top,section(t('已固定','Pinned'),t('所有应用 ›','All apps ›'),grid, all => {
      const rows = all ? apps : pinned.map(id => apps.find(item => item.app === id)).filter(Boolean);
      grid.replaceChildren(...rows.map(appButton));
    }), section(t('推荐的项目','Recommended'),t('更多 ›','More ›'),recommended, all => recent(recommended,files,all ? files.length : 6)));
    root.append(left,right);
  }
  function quickLaunch(root) {
    const add = (name, label, icon, action) => {
      const b = button(label,action,'',''); b.id = 'w12-' + name; b.append(image(icon)); root.append(b);
    };
    add('search',t('搜索','Search'),'search',() => {
      if (start.hidden) $('start-button').click();
      start.querySelector('input')?.focus();
    });
    add('files',t('文件资源管理器','File Explorer'),'folder',() => XP.launch('explorer','computer'));
    add('widgets',t('小组件','Widgets'),'widgets',widgets);
    $('w12-mode')?.remove();
    add('mode',mode === 'light' ? t('切换到深色','Switch to dark') : t('切换到浅色','Switch to light'),mode === 'light' ? 'sun' : 'moon',toggleMode);
    root.after($('w12-mode'));
  }
  function widgets() {
    if (!tray.hidden && tray.dataset.kind === "widgets") { tray.hidden = true; return; }
    const panel = el('div','w12-widgets');
    const shortcuts = el('section','w12-card'), files = el('section','w12-card');
    const head = el('div','w12-heading',t('小组件','Widgets'));
    const list = el('div','w12-widget-list');
    const apps = catalog(); let edit = false;
    const saved = get('win12Widgets',['calculator','notepad','paint','games']);
    const selected = new Set(Array.isArray(saved) ? saved : []);
    function draw() {
      list.replaceChildren();
      for (const item of apps.filter(a => !a.args && (edit || selected.has(a.app)))) {
        const b = button(item.label, () => {
          if (!edit) { tray.hidden = true; XP.launch(item.app); return; }
          if (selected.has(item.app)) selected.delete(item.app); else selected.add(item.app);
          save('win12Widgets',[...selected]); b.setAttribute('aria-pressed',String(selected.has(item.app)));
        },'w12-item','');
        b.append(image(item.icon),el('span','',item.label));
        if (edit) b.setAttribute('aria-pressed',String(selected.has(item.app)));
        list.append(b);
      }
    }
    const add = button(t('编辑小组件','Edit widgets'), () => { edit = !edit; add.textContent = edit ? '✓' : '＋'; draw(); },'w12-accent','＋');
    const date = button(t('日期和时间','Date and time'), () => { tray.hidden = true; XP.launch('datetime'); },'w12-widget-date','');
    date.append(image('calendar'),document.createTextNode(new Date().toLocaleDateString(locale,{dateStyle:'full'})));
    head.append(add); draw(); shortcuts.append(head,date,list);
    const latest = el('div','w12-heading',t('最近的文件','Recent files')), entries = el('div','w12-list');
    const refresh = () => recent(entries,XP.fs.recentFiles(),12);
    latest.append(button(t('刷新','Refresh'),refresh,'w12-accent','↻')); refresh();
    files.append(latest,entries); panel.append(shortcuts,files);
    tray.dataset.kind = 'widgets'; XP.showTrayPopup(panel);
  }
  function settings() {
    const id = 'w12-settings';
    const existing = XP.getWindow(id);
    if (existing) { existing.focus(); return existing; }
    const root = el('div','w12-panel'), nav = el('aside'), main = el('main');
    const user = button(userName(), () => XP.launch('users'), 'w12-profile','');
    const search = el('input','w12-search'); search.type = 'search';
    search.placeholder = t('查找设置','Find a setting'); search.setAttribute('aria-label',search.placeholder);
    nav.append(user,search); root.append(nav,main);
    const groups = [
      ['home',t('主页','Home'),['theme','desktop','appearance','network','users','taskbar','control']],
      ['computer',t('系统','System'),['appearance','sounds','power','system','storage','taskmgr']],
      ['mouse',t('蓝牙和设备','Bluetooth & devices'),['hardware','mouse','keyboard','printers','scanners']],
      ['wifi',t('网络和 Internet','Network & Internet'),['network','internet-options','wireless-debug']],
      ['paint',t('个性化','Personalization'),['theme','mode','desktop','appearance','taskbar','folders']],
      ['apps',t('应用','Apps'),['programs','defaults','permissions','control']],
      ['user',t('账户','Accounts'),['users','backup']],
      ['clock',t('时间和语言','Time & language'),['datetime','regional','keyboard']],
      ['games',t('游戏','Gaming'),['games','gamecontrollers']],
      ['keyboard',t('辅助功能','Accessibility'),['accessibility','osk','mouse']],
      ['security',t('隐私和安全','Privacy & security'),['security','permissions','updates']]
    ];
    const items = new Map(catalog().map(item => [item.app,item]));
    for (const item of XP.features.catalog) items.set(item.id,{app:item.id,icon:item.icon,label:t(item.zh,item.en)});
    for (const [tab,icon,label] of [['theme','windows',themeLabel],['desktop','pictures',t('背景','Background')],['appearance','display',t('显示和缩放','Display and scale')]]) {
      items.set(tab,{app:'display',args:{tab},icon,label});
    }
    items.set('mode',{icon:'moon', label:t('深色模式','Dark mode')});
    let index = 0;
    const links = groups.map(([icon,label],i) => {
      const b = button(label,() => {index = i; search.value = ''; draw(); main.scrollTop = 0;},'w12-item','');
      b.append(image(icon),el('span','',label)); nav.append(b); return b;
    });
    function draw() {
      const q = search.value.trim().toLocaleLowerCase();
      links.forEach((b,i) => b.setAttribute('aria-pressed',String(!q && i === index)));
      user.replaceChildren(avatar(), el('strong','',userName()));
      main.replaceChildren(el('h1','',q ? t('搜索结果','Search results') : groups[index][1]));
      if (!q && !index) {
        const pc = button(t('系统信息','System information'), () => XP.launch('system'),'w12-profile','');
        pc.append(image('computer'),el('span','',get('computerName','winoid'))); main.append(pc);
        const themes = el('div','w12-themes');
        for (const choice of ['light','dark']) {
          const b = button(choice === 'light' ? t('浅色','Light') : t('深色','Dark'), () => { if (mode !== choice) toggleMode(); });
          b.style.backgroundImage = wallpaper(choice); b.setAttribute('aria-pressed',String(mode === choice)); themes.append(b);
        }
        main.append(themes);
      }
      const keys = q ? [...new Set(groups.flatMap(group => group[2]))].filter(key => items.get(key)?.label.toLocaleLowerCase().includes(q)) : groups[index][2];
      if (!keys.length) main.append(el('p','w12-muted',t('找不到设置','No matching settings')));
      for (const key of keys) {
        const item = items.get(key);
        const b = button(item.label, key === 'mode' ? toggleMode : () => XP.launch(item.app,item.args),'w12-item w12-card','');
        b.append(image(item.icon),el('span','',item.label),el('b','',key === 'mode' ? (mode === 'dark' ? t('开','On') : t('关','Off')) : '›'));
        main.append(b);
      }
    }
    search.oninput = draw; draw();
    window.addEventListener('xp:featuresettings',draw);
    return XP.openWindow({id,title:settingsLabel,icon:'settings',width:880,height:510,minWidth:480,minHeight:300,content:root,
      onClose:() => window.removeEventListener('xp:featuresettings',draw)});
  }
  const issues = 'https://github.com/afeimod/winoid/issues';
  function feedback() {
    if (!active) return XP.launch('iexplore',{url:issues});
    const root = el('div','w12-about');
    root.append(image('feedback'),el('h1','',t('反馈中心','Feedback Hub')),
      el('p','',t('在项目的 GitHub 页面查看问题或提交反馈。','View issues or submit feedback on GitHub.')),
      button(t('打开项目问题页','Open project issues'),() => XP.launch('iexplore',{url:issues}),'w12-accent'));
    return XP.openWindow({id:'w12-feedback',title:t('反馈中心','Feedback Hub'),icon:'feedback',width:420,height:300,content:root});
  }
  function about() {
    const root = el('div','w12-about');
    root.append(image('windows'),el('h1','','Windows 12'),el('p','','winoid · ' + t('视频风格主题','Video-inspired theme')),
      el('p','w12-muted',t('基于 winoid 本地桌面，使用 Microsoft Fluent UI 系统图标。','Local winoid desktop with Microsoft Fluent UI System Icons.')),
      button(themeLabel,() => XP.launch('display',{tab:'theme'}),'w12-accent'));
    return XP.openWindow({id:'w12-about',title:t('关于 Win12','About Win12'),icon:'info',width:420,height:315,content:root});
  }
  function taskManager() {
    const id = 'w12-tasks';
    const existing = XP.getWindow(id);
    if (existing) { existing.focus(); return existing; }
    const root = el('div','w12-panel'), nav = el('aside'), main = el('main');
    const search = el('input','w12-search'), list = el('div','w12-tasks');
    search.placeholder = t('搜索应用','Search apps'); search.setAttribute('aria-label',search.placeholder);
    main.append(search, list); root.append(nav,main);
    let minimized = false;
    const filters = [t('应用','Apps'),t('已最小化','Minimized')].map((label,i) => {
      const b = button(label,() => { minimized = !!i; draw(); },'w12-item'); nav.append(b); return b;
    });
    function draw() {
      filters.forEach((b,i) => b.setAttribute('aria-pressed',String(+minimized === i)));
      list.replaceChildren();
      for (const w of XP.windows.values()) {
        if (w.id === id || (minimized && !w.minimized) || !w.title.textContent.toLowerCase().includes(search.value.trim().toLowerCase())) continue;
        const row = el('div','w12-task-row');
        const focus = button(w.title.textContent, () => w.focus(),'w12-item','');
        focus.append(image(w.options.icon || 'file'),el('span','',w.title.textContent));
        row.append(focus,el('span','w12-muted',w.minimized ? t('已最小化','Minimized') : t('运行中','Running')),
          button(t('结束任务','End task'),() => w.close(),'w12-accent'));
        list.append(row);
      }
      if (!list.children.length) list.append(el('p','w12-muted',t('没有匹配的应用','No matching apps')));
    }
    search.oninput = draw;
    const observer = new MutationObserver(records => {
      if (records.some(r => r.attributeName !== 'hidden' || r.target.matches('.xp-window'))) draw();
    });
    const win = XP.openWindow({id,title:managerLabel,icon:'taskmgr',width:780,height:470,minWidth:460,minHeight:250,content:root,onClose:() => observer.disconnect()});
    observer.observe($('task-buttons'),{childList:true,subtree:true,attributes:true,attributeFilter:['title']});
    observer.observe($('windows'),{subtree:true,attributes:true,attributeFilter:['hidden']});
    draw(); return win;
  }
  function boot(overlay) {
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) return lock(overlay);
    const splash = button(t('跳过启动动画','Skip startup animation'), finish, 'w12-boot', '');
    const brand = el('span','w12-boot-brand'), mark = el('span','w12-boot-mark');
    mark.append(image('windows'));
    brand.append(mark,el('span','w12-boot-name','Windows 12'));
    splash.append(brand,el('span','w12-boot-spinner'));
    splash.removeAttribute('title');
    overlay.replaceChildren(splash); overlay.style.background = '#000'; overlay.hidden = false;
    splash.focus();
    function finish() {
      if (!overlay.hidden && splash.isConnected) lock(overlay);
    }
    splash.onanimationend = event => { if (event.target === splash) finish(); };
  }
  function lock(overlay) {
    XP.closeStartMenu(); tray.hidden = true; overlay.style.background = '';
    const card = el('div','w12-login');
    const login = button(t('登录','Sign in'),() => { overlay.hidden = true; $('desktop').focus(); });
    const power = button(t('电源','Power'),() => XP.shutdown('shutdown'),'w12-power','');
    power.append(image('shutdown')); card.append(avatar(),el('div','',userName()),login,power);
    overlay.replaceChildren(card); overlay.hidden = false; login.focus();
  }
  XP.win12 = {
    get active() { return active; }, get mode() { return mode; },
    icon(name) {
      if (typeof name !== 'string' || name.length > 32 || !Object.hasOwn(icons,name)) return null;
      if (active) return base + icons[name] + '.svg';
      return Object.hasOwn(fallback,name) ? XP.icon(fallback[name]) : null;
    },
    sync, wallpaper, desktopEntries, renderStart, quickLaunch, clock, settings, about, feedback, taskManager, boot, lock
  };
  XP.applySettings();
})();
