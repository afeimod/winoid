'use strict';
(() => {
  const $ = (selector, root = document) => root.querySelector(selector);
  const screen = $('#screen'), desktop = $('#desktop'), windowLayer = $('#windows');
  const startMenu = $('#start-menu'), programsMenu = $('#programs-menu');
  const contextMenu = $('#context-menu'), trayPopup = $('#tray-popup');
  const windows = new Map();
  let zIndex = 20, activeId = null, desktopScale = 1, cascade = 0, dialogId = 0, fullscreenWindow = null;
  let selected = new Set(), drag = null, notificationTimer = 0, modalStack = [];
  const settingPrefix = 'winoid.setting.';
  const safeStorage = {
    get(key) { try { return localStorage.getItem(key); } catch { return null; } },
    set(key, value) { try { localStorage.setItem(key, value); return true; } catch { return false; } }
  };
  const getSetting = (key, fallback) => { const value = safeStorage.get(settingPrefix + key); if (value === null) return fallback; try { return JSON.parse(value); } catch { return fallback; } };
  const saveSetting = (key, value) => { const ok = safeStorage.set(settingPrefix + key, JSON.stringify(value)); if (!ok) XP.notify(t('保存失败', 'Could not save'), t('存储空间不足或存储被禁用。', 'Storage is full or unavailable.')); return ok; };
  const lang = getSetting('language', 'zh-CN') === 'en' ? 'en' : 'zh-CN';
  const t = (zh, en) => lang === 'en' ? (en || zh) : zh;
  const icon = name => {
    const themed = window.XP?.win12?.icon(name);
    if (themed) return themed;
    if (/^data:image\/svg\+xml,[A-Za-z0-9%#.,;:+()\-/=_]+$/i.test(name || '') && name.length <= 12000) return name; if (/^data:image\/(png|jpeg|webp|x-icon);base64,[A-Za-z0-9+/=]+$/.test(name || '') && name.length <= 400000) return name; if (/^assets\/qq2009\/[A-Za-z0-9_./-]+$/.test(name || '') && !name.split('/').includes('..')) return name; if (/^assets\/qq-game-hall\/[A-Za-z0-9_./-]+$/.test(name || '') && !name.split('/').includes('..')) return name; if (['minesweeper', 'solitaire', 'freecell', 'hearts', 'spider', 'pinball'].includes(name)) return `assets/sysgame/${name}/app-icon.png`; const asset = name === 'ie' ? 'linbrowser' : name; return `assets/icons/${/^[a-z0-9-]+$/i.test(asset || '') ? asset : 'file'}.png`; };
  const image = (name, className = '') => { const img = document.createElement('img'); if (/^[a-z0-9-]+$/i.test(name)) img.dataset.shellIcon = name; img.src = icon(name); if (img.dataset.shellIcon) img.dataset.iconSrc = img.getAttribute('src'); img.alt = ''; img.draggable = false; img.className = className; img.addEventListener('error', () => { if (!img.dataset.fallback) { img.dataset.fallback = '1'; img.src = icon('file'); } }); return img; };
  const element = (tag, className, text) => { const node = document.createElement(tag); if (className) node.className = className; if (text !== undefined) node.textContent = text; return node; };
  const localPoint = event => ({ x: event.clientX / desktopScale, y: event.clientY / desktopScale });
  const iconPositionKey = () => screen.dataset.theme === 'win12' ? 'win12IconPositions' : 'iconPositions';
  const bounds = () => ({ width: screen.clientWidth, height: screen.clientHeight - (screen.dataset.theme === "win12" ? 46 : 30) });
  const fullscreenBounds = () => ({ width: screen.clientWidth, height: screen.clientHeight });
  const taskbar = $('#taskbar'), edge = element('div','taskbar-edge');
  taskbar.after(edge);
  let hideTimer;
  // Compare against the normal work area even while hidden, so visibility cannot oscillate.
  function syncTaskbar(){
    const area=bounds();
    const covered=[...windows.values()].some(w=>!w.minimized && !w.el.hidden &&
      (w.maximized || w.desktopFullscreen || (w.box.y+w.box.height>area.height+.5 && w.box.y<screen.clientHeight)));
    screen.classList.toggle('taskbar-covered',covered);
    if(!covered || fullscreenWindow)screen.classList.remove('taskbar-peek');
  }
  function hidePeek(){
    clearTimeout(hideTimer);
    hideTimer=setTimeout(()=>{
      if(!startMenu.hidden||!trayPopup.hidden||!contextMenu.hidden)return hidePeek();
      screen.classList.remove('taskbar-peek');
    },1800);
  }
  function revealTaskbar(){screen.classList.add('taskbar-peek');hidePeek();}
  edge.addEventListener('pointerenter',revealTaskbar);
  edge.addEventListener('pointerdown',revealTaskbar);
  taskbar.addEventListener('pointermove',()=>{if(screen.classList.contains('taskbar-peek'))hidePeek();});
  taskbar.addEventListener('pointerdown',()=>{if(screen.classList.contains('taskbar-peek'))hidePeek();});
  const clamp = (v, min, max) => Math.max(min, Math.min(v, max));
  const titleText = key => ({min:t('最小化','Minimize'),max:t('最大化 / 还原','Maximize / Restore'),close:t('关闭','Close')}[key]);

  function focusWindow(win) {
    const modal = modalStack.at(-1);
    if (modal && modal !== win.id && windows.has(modal)) return focusWindow(windows.get(modal));
    if (!windows.has(win.id)) return;
    if (fullscreenWindow && fullscreenWindow !== win && fullscreenWindow.desktopFullscreen) {
      setDesktopFullscreen(fullscreenWindow, false, { focus: false });
    }
    if (XP.win12?.active) win.task.scrollIntoView({block:'nearest',inline:'nearest'});
    if (win.minimized) { win.minimized = false; win.el.hidden = false; }
    activeId = win.id;
    XP.syncDesktopInput?.();
    syncTaskbar();
    win.el.style.zIndex = ++zIndex;
    windows.forEach(item => { const active = item.id === activeId; item.el.classList.toggle('inactive', !active); item.task.classList.toggle('active', active); item.task.setAttribute('aria-selected', String(active)); });
  }
  function pickNextWindow() {
    const visible = [...windows.values()].filter(w => !w.minimized).sort((a,b) => +b.el.style.zIndex - +a.el.style.zIndex);
    if (visible.length) focusWindow(visible[0]); else {activeId = null;XP.syncDesktopInput?.();}
  }
  function setGeometry(win, box) {
    Object.assign(win.box, box);
    syncTaskbar();
    Object.assign(win.el.style, { left: `${win.box.x}px`, top: `${win.box.y}px`, width: `${win.box.width}px`, height: `${win.box.height}px` });
    win.options.onResize?.(win.body.clientWidth, win.body.clientHeight);
  }
  function contentFrame(win) {
    // Hidden/minimized windows have no layout metrics. Reuse the last measured chrome.
    if (!win.desktopFullscreen && win.body.offsetWidth > 0 && win.body.offsetHeight > 0) {
      win.contentFrame = { width: win.el.offsetWidth - win.body.offsetWidth, height: win.el.offsetHeight - win.body.offsetHeight };
    }
    return win.contentFrame || { width: 6, height: 33 };
  }
  function aspectBox(win, candidate, base, side = '', dx = 0, dy = 0, area = bounds()) {
    const ratio = Number(win.options.contentAspect);
    if (!Number.isFinite(ratio) || ratio <= 0) return candidate;
    const { width: frameWidth, height: frameHeight } = contentFrame(win);
    const horizontal = side.includes('e') || side.includes('w'), vertical = side.includes('n') || side.includes('s');
    const useWidth = horizontal && (!vertical || Math.abs(dx) >= Math.abs(dy * ratio));
    const right = base.x + base.width, bottom = base.y + base.height;
    const maxWidth = Math.max(1, Math.min(side.includes('w') ? right : area.width - base.x, area.width) - frameWidth);
    const maxHeight = Math.max(1, Math.min(side.includes('n') ? bottom : area.height - base.y, area.height) - frameHeight);
    const minWidth = Math.max(1, win.options.minWidth || 180), minHeight = Math.max(1, win.options.minHeight || 150);
    const maxContentWidth = Math.max(1, Math.min(maxWidth, maxHeight * ratio));
    const minContentWidth = Math.min(maxContentWidth, Math.max(1, minWidth - frameWidth, (minHeight - frameHeight) * ratio));
    const desiredWidth = !side ? Math.min(candidate.width - frameWidth, (candidate.height - frameHeight) * ratio)
      : useWidth ? candidate.width - frameWidth : (candidate.height - frameHeight) * ratio;
    const contentWidth = clamp(desiredWidth, minContentWidth, maxContentWidth);
    const width = contentWidth + frameWidth, height = contentWidth / ratio + frameHeight;
    return { x: clamp(side.includes('w') ? right - width : base.x, 0, Math.max(0, area.width - width)),
      y: clamp(side.includes('n') ? bottom - height : base.y, 0, Math.max(0, area.height - height)), width, height };
  }
  function maximizedBox(win) {
    const area=fullscreenBounds();
    const full = { x: 0, y: 0, width: area.width, height: area.height };
    const box = aspectBox(win, full, full, '', 0, 0, area);
    return { ...box, x: (area.width - box.width) / 2, y: 0 };
  }
  function setDesktopFullscreen(win, enabled, options = {}) {
    if (!win || !windows.has(win.id)) return false;
    enabled = !!enabled;
    const source = options.source === 'native' ? 'native' : 'shell';
    if (enabled && (win.minimized || activeId !== win.id)) {
      if (source === 'native') win.options.onDesktopFullscreenChanged?.(false);
      return false;
    }
    if (enabled && fullscreenWindow && fullscreenWindow !== win) {
      setDesktopFullscreen(fullscreenWindow, false, { focus: false });
    }
    if (win.desktopFullscreen === enabled) return true;
    if (drag) finishDesktopDrag(true);
    if (enabled) {
      win.fullscreenRestore = { box: { ...win.box }, maximized: win.maximized };
      win.desktopFullscreen = true;
      fullscreenWindow = win;
      screen.classList.add('desktop-fullscreen');
      win.el.classList.add('desktop-fullscreen');
      focusWindow(win);
      const area = fullscreenBounds();
      setGeometry(win, { x: 0, y: 0, width: area.width, height: area.height });
    } else {
      win.desktopFullscreen = false;
      if (fullscreenWindow === win) fullscreenWindow = null;
      win.el.classList.remove('desktop-fullscreen');
      screen.classList.toggle('desktop-fullscreen', !!fullscreenWindow?.desktopFullscreen);
      const saved = win.fullscreenRestore;
      win.fullscreenRestore = null;
      win.maximized = saved?.maximized === true;
      win.el.classList.toggle('maximized', win.maximized);
      const area = fullscreenBounds();
      if (win.maximized) setGeometry(win, maximizedBox(win));
      else {
        const box = saved?.box || win.box;
        const width = Math.min(box.width, area.width), height = Math.min(box.height, area.height);
        const candidate = { x: clamp(box.x, 0, Math.max(0, area.width - width)),
          y: clamp(box.y, 0, Math.max(0, area.height - height)), width, height };
        setGeometry(win, aspectBox(win, candidate, candidate));
      }
      if (options.focus !== false) focusWindow(win);
    }
    document.dispatchEvent(new CustomEvent('xp:windowchange', { detail: { id: win.id, fullscreen: win.desktopFullscreen } }));
    if (source === 'shell') win.options.onDesktopFullscreenChanged?.(enabled);
    return true;
  }
  function capturePointer(event){if(!event.isTrusted||!Number.isFinite(event.pointerId))return;try{event.currentTarget.setPointerCapture(event.pointerId);}catch{}}
  function openWindow(options) {
    const id = options.id || `window-${Date.now()}`;
    if (windows.has(id)) { const win = windows.get(id); if(options.activate!==false||options.modal){focusWindow(win);closeStartMenu();} return win; }
    const area = bounds(), offset = (cascade++ % 8) * 23;
    const width = Math.min(options.width || 600, area.width - 28), height = Math.min(options.height || 430, area.height - 28);
    const box = { x:clamp(options.x ?? Math.round((area.width-width)/2) + (XP.win12?.active ? 0 : offset - 40),0,area.width-width),y:clamp(options.y ?? (XP.win12?.active ? Math.round((area.height-height)/2) : 48 + offset),0,area.height-height),width,height };
    const el = element('section', `xp-window inactive${typeof options.windowClass==='string'&&/^[a-z0-9_-]+$/i.test(options.windowClass)?' '+options.windowClass:''}`); el.dataset.windowId = id; el.setAttribute('role', options.modal ? 'dialog' : 'region'); el.setAttribute('aria-label',options.title || '');
    if (options.modal) el.setAttribute('aria-modal','true');
    const bar = element('header','xp-titlebar'); bar.append(image(options.icon || 'file'));
    const title = element('span','xp-title',options.title || ''); bar.append(title);
    if (options.titlebarContent instanceof Node) bar.append(options.titlebarContent);
    const controls = element('div','window-controls');
    if (typeof options.windowMenuItems === 'function' || XP.openWineSettings) {
      const menu = element('button','win-menu','☰'); menu.type = 'button';
      menu.title = t('应用窗口菜单','App window menu'); menu.setAttribute('aria-label',menu.title); controls.append(menu);
    }
    for (const kind of ['min','max','close']) {
      if ((options.modal || options.resizable === false) && kind === 'max') continue;
      if (options.modal && kind === 'min') continue;
      const button = element('button',`win-${kind}`,kind === 'close' ? '×' : '');
      button.type='button'; button.title=titleText(kind); button.setAttribute('aria-label',titleText(kind)); controls.append(button);
    }
    bar.append(controls); el.append(bar);
    const body = element('div','xp-window-body'); el.append(body);
    if (typeof options.content === 'string') body.innerHTML=options.content;
    else if (options.content instanceof Node) body.append(options.content);
    const task = element('button','task-button'); task.setAttribute('role','tab'); task.title=options.title || ''; task.append(image(options.icon || 'file'),element('span','',options.title || ''));
    $('#task-buttons').append(task);
    const win = {id,el,body,task,title,box,options,minimized:false,maximized:false,desktopFullscreen:false,fullscreenRestore:null,
      focus(){focusWindow(win);},
      setTitle(value){title.textContent=value;task.lastElementChild.textContent=value;task.title=value;el.setAttribute('aria-label',value);},
      setContentSize(width,height,inset={}){
        width=Number(width);height=Number(height);
        if(!Number.isFinite(width)||!Number.isFinite(height)||width<=0||height<=0)return;
        const chrome=contentFrame(win),area=bounds();
        const frame={width:chrome.width+(Number(inset.width)||0),height:chrome.height+(Number(inset.height)||0)};
        const scale=Math.min(1,Math.max(1,area.width-frame.width)/width,Math.max(1,area.height-frame.height)/height);
        const box={...win.box,width:width*scale+frame.width,height:height*scale+frame.height};
        box.x=clamp(box.x,0,Math.max(0,area.width-box.width));
        box.y=clamp(box.y,0,Math.max(0,area.height-box.height));
        if(win.maximized||win.desktopFullscreen)win.restoreBox=box;
        else setGeometry(win,box);
        document.dispatchEvent(new CustomEvent('xp:windowchange',{detail:{id:win.id}}));
      },
      setContentAspect(value){
        const ratio=Number(value),previous=Number(options.contentAspect);
        if(!Number.isFinite(ratio)||ratio<=0)return options.contentAspect;
        const candidate={...win.box};
        if(!win.maximized&&!win.desktopFullscreen&&Number.isFinite(previous)&&previous>0&&ratio!==previous){
          const frame=contentFrame(win),area=bounds();
          const pixels=Math.max(1,(candidate.width-frame.width)*(candidate.height-frame.height));
          const width=Math.sqrt(pixels*ratio)+frame.width,height=Math.sqrt(pixels/ratio)+frame.height;
          candidate.x=clamp(candidate.x+(candidate.width-width)/2,0,Math.max(0,area.width-width));
          candidate.y=clamp(candidate.y+(candidate.height-height)/2,0,Math.max(0,area.height-height));
          candidate.width=width;candidate.height=height;
        }
        options.contentAspect=ratio;el.classList.add('content-aspect');
        if(!win.desktopFullscreen)setGeometry(win,win.maximized?maximizedBox(win):aspectBox(win,candidate,candidate));
        return ratio;
      },
      minimize(){if(options.modal)return;if(win.desktopFullscreen)setDesktopFullscreen(win,false);win.minimized=true;el.hidden=true;task.classList.remove('active');if(activeId===id){activeId=null;pickNextWindow();}syncTaskbar();},
      setDesktopFullscreen(value, options){return setDesktopFullscreen(win,value,options);},
      maximize(){if(options.resizable===false||options.modal||win.desktopFullscreen)return;win.maximized=!win.maximized;el.classList.toggle('maximized',win.maximized);if(win.maximized){win.restoreBox={...win.box};setGeometry(win,maximizedBox(win));}else setGeometry(win,aspectBox(win,win.restoreBox,win.restoreBox));focusWindow(win);},
      close(force=false){if(!windows.has(id))return true;if(!force&&options.onClose?.()===false)return false;if(win.desktopFullscreen)setDesktopFullscreen(win,false);el.remove();task.remove();windows.delete(id);modalStack=modalStack.filter(v=>v!==id);if(activeId===id){activeId=null;pickNextWindow();}syncTaskbar();document.dispatchEvent(new CustomEvent('xp:windowclosed',{detail:{id}}));return true;}
    };
    windows.set(id,win);windowLayer.append(el);setGeometry(win,box);
    if(Number(options.contentAspect)>0)win.setContentAspect(options.contentAspect);
    if (options.modal) modalStack.push(id);
    el.addEventListener('pointerdown',()=>focusWindow(win),true);
    // A window's painted three-pixel border belongs to the frame itself, outside
    // its clipped child handles. It must start exactly the same resize gesture.
    el.addEventListener('pointerdown',event=>{
      if(event.target!==el||event.button!==0||win.maximized||win.desktopFullscreen||options.resizable===false||options.modal)return;
      const r=el.getBoundingClientRect(),x=(event.clientX-r.left)/desktopScale,y=(event.clientY-r.top)/desktopScale;
      const side=(y<12?'n':y>win.box.height-14?'s':'')+(x<12?'w':x>win.box.width-12?'e':'');
      if(!side)return;event.preventDefault();event.stopPropagation();capturePointer(event);drag={type:'resize',win,side,start:localPoint(event),box:{...win.box},pointerId:event.pointerId};
    },true);
    controls.addEventListener('pointerdown',event=>event.stopPropagation());
    controls.addEventListener('click',event=>{const button=event.target.closest('button');if(!button)return;if(button.classList.contains('win-menu'))showWindowMenu(win,event.clientX,event.clientY);else if(button.classList.contains('win-min'))win.minimize();else if(button.classList.contains('win-max'))win.maximize();else if(button.classList.contains('win-close'))win.close();});
    bar.addEventListener('dblclick',event=>{if(!event.target.closest('button'))win.maximize();});
    bar.addEventListener('pointerdown',event=>{
      if(event.button!==0||event.target.closest('button'))return;
      event.preventDefault();capturePointer(event);const p=localPoint(event);
      if(win.maximized){const ratio=p.x/bounds().width;win.maximize();setGeometry(win,{x:clamp(p.x-win.box.width*ratio,0,bounds().width-win.box.width),y:Math.max(0,p.y-15)});}
      drag={type:'window',win,start:p,box:{...win.box},pointerId:event.pointerId};
    });
    bar.addEventListener('contextmenu',event=>{event.preventDefault();event.stopPropagation();showWindowMenu(win,event.clientX,event.clientY);});
    body.addEventListener('contextmenu',event=>{if(!event.target.closest('.app-status,.ds-status,.ph-status,.cam-status,.music-status'))return;event.preventDefault();event.stopPropagation();showWindowMenu(win,event.clientX,event.clientY);});
    task.addEventListener('click',()=>{if(activeId===id&&!win.minimized)win.minimize();else focusWindow(win);closeStartMenu();});
    task.addEventListener('contextmenu',event=>{event.preventDefault();showWindowMenu(win,event.clientX,event.clientY);});
    if(options.resizable!==false&&!options.modal){for(const side of ['n','s','e','w','nw','ne','sw','se']){const handle=element('div',`resize-handle resize-${side}`);el.append(handle);handle.addEventListener('pointerdown',event=>{if(event.button!==0||win.maximized)return;event.preventDefault();event.stopPropagation();capturePointer(event);focusWindow(win);drag={type:'resize',win,side,start:localPoint(event),box:{...win.box},pointerId:event.pointerId};});}el.append(element('div','resize-grip'));}
    if(options.activate===false&&!options.modal){el.style.zIndex=++zIndex;task.setAttribute('aria-selected','false');}else{closeStartMenu();hideContextMenu();focusWindow(win);}return win;
  }
  function showWindowMenu(win,x,y){const items=[];if(typeof win.options.windowMenuItems==='function'){const custom=win.options.windowMenuItems(win);if(Array.isArray(custom)&&custom.length)items.push(...custom,{separator:true});}if(XP.openWineSettings)items.push({label:t('Wine 全局配置','Wine global settings'),action:()=>XP.openWineSettings()},{separator:true});items.push({label:win.desktopFullscreen?t('退出全屏','Exit Full Screen'):t('还原','Restore'),disabled:!win.desktopFullscreen&&!win.maximized&&!win.minimized,action:()=>win.desktopFullscreen?win.setDesktopFullscreen(false):win.minimized?focusWindow(win):win.maximize()},{label:t('改变大小','Size'),disabled:win.desktopFullscreen||win.maximized||win.minimized||win.options.resizable===false||!!win.options.modal,action:event=>startWindowSizing(win,event)},{label:t('最小化','Minimize'),disabled:win.minimized||!!win.options.modal,action:()=>win.minimize()},{label:t('最大化','Maximize'),disabled:win.desktopFullscreen||win.maximized||win.options.resizable===false||!!win.options.modal,action:()=>win.maximize()},{separator:true},{label:t('关闭','Close')+'     Alt+F4',action:()=>win.close()});showContextMenu(x,y,items);}
  function startWindowSizing(win,event){
    if(!windows.has(win.id)||win.maximized||win.minimized||win.options.resizable===false||win.options.modal)return;
    finishDesktopDrag(true);clearTrackpad();overlayPointer=null;focusWindow(win);
    cursor.x=win.box.x+win.box.width-2;cursor.y=win.box.y+win.box.height-2;
    // This transparent XP popup also becomes an input hole in every embedded
    // native application. Mouse movement cannot fall into a WebView while sizing.
    const shield=element('div','xp-popup window-size-capture');shield.tabIndex=-1;
    shield.setAttribute('aria-label',t('拖动右下角改变大小，单击完成，Esc取消','Size from the bottom-right; click to finish, Escape to cancel'));
    screen.append(shield);
    drag={type:'resize',win,side:'se',box:{...win.box},pointerId:999,menuSizing:true,shield,lastVirtual:{...cursor},lastPhysical:event?.isTrusted&&event.detail&&!event.sourceCapabilities?.firesTouchEvents?localPoint(event):null};
    shield.addEventListener('pointerdown',event=>{event.preventDefault();event.stopPropagation();if(event.pointerType==='touch'&&drag?.menuSizing)drag.lastPhysical=localPoint(event);capturePointer(event);});
    shield.addEventListener('pointerup',event=>{event.preventDefault();event.stopPropagation();finishDesktopDrag(event.button===2);});
    shield.addEventListener('contextmenu',event=>{event.preventDefault();event.stopPropagation();finishDesktopDrag(true);});
    shield.focus({preventScroll:true});XP.overlayCursorActive=true;$('#virtual-cursor').hidden=!getSetting('mouseCursorEnabled',true);renderCursor();syncDesktopInput();
    document.dispatchEvent(new CustomEvent('xp:windowchange',{detail:{id:win.id}}));
  }
  function resizeMenuWindow(dx,dy){
    if(!drag?.menuSizing)return;const w=drag.win,a=bounds(),b={...w.box};
    b.width=clamp(b.width+dx,Math.min(w.options.minWidth||240,a.width-b.x),a.width-b.x);
    b.height=clamp(b.height+dy,Math.min(w.options.minHeight||150,a.height-b.y),a.height-b.y);
    const sized=aspectBox(w,b,w.box,'se',dx,dy,a);setGeometry(w,sized);cursor.x=w.box.x+w.box.width-2;cursor.y=w.box.y+w.box.height-2;drag.lastVirtual={...cursor};renderCursor();syncDesktopInput();
  }
  document.addEventListener('keydown',event=>{
    if(!drag?.menuSizing)return;
    if(event.key==='Escape'||event.key==='Enter'){event.preventDefault();event.stopImmediatePropagation();finishDesktopDrag(event.key==='Escape');return;}
    const direction={ArrowLeft:[-1,0],ArrowRight:[1,0],ArrowUp:[0,-1],ArrowDown:[0,1]}[event.key];
    if(direction){event.preventDefault();event.stopImmediatePropagation();drag.lastPhysical=null;const step=event.ctrlKey?1:event.shiftKey?20:10;resizeMenuWindow(direction[0]*step,direction[1]*step);}
  },true);
  document.addEventListener('xp:windowclosed',event=>{if(drag?.win?.id===event.detail.id)finishDesktopDrag(true);});

  function updateDrag(event) {
    if(!drag || (!drag.menuSizing&&event.pointerId!==undefined&&drag.pointerId!==event.pointerId))return;
    if(drag.menuSizing){
      const p=localPoint(event),key=event.isTrusted?'lastPhysical':'lastVirtual',previous=drag[key];drag[key]=p;
      if(!event.isTrusted)drag.lastPhysical=null;
      if(previous)resizeMenuWindow(p.x-previous.x,p.y-previous.y);return;
    }
    if(event.pointerType==='mouse'&&event.buttons===0){finishDesktopDrag(false);return;}
    const p=localPoint(event),dx=p.x-drag.start.x,dy=p.y-drag.start.y,a=drag.type==='window'||drag.type==='resize'?fullscreenBounds():bounds();
    if(drag.type==='window'){setGeometry(drag.win,{x:clamp(drag.box.x+dx,-drag.box.width+80,a.width-80),y:clamp(drag.box.y+dy,0,a.height-30)});}
    else if(drag.type==='resize'){
      const b={...drag.box},s=drag.side,w=drag.win,minW=Math.min(w.options.minWidth||240,a.width),minH=Math.min(w.options.minHeight||150,a.height);
      if(s.includes('e'))b.width=clamp(drag.box.width+dx,minW,a.width-b.x);
      if(s.includes('s'))b.height=clamp(drag.box.height+dy,minH,a.height-b.y);
      if(s.includes('w')){const right=b.x+b.width;b.x=clamp(b.x+dx,0,right-minW);b.width=right-b.x;}
      if(s.includes('n')){const bottom=b.y+b.height;b.y=clamp(b.y+dy,0,bottom-minH);b.height=bottom-b.y;}
      setGeometry(w,aspectBox(w,b,drag.box,s,dx,dy,a));
    }else if(drag.type==='icon'){
      if(Math.abs(dx)+Math.abs(dy)>5)drag.moved=true;
      if(drag.moved){drag.el.classList.add('dragging');drag.el.style.left=`${clamp(drag.x+dx,0,a.width-82)}px`;drag.el.style.top=`${clamp(drag.y+dy,0,a.height-72)}px`;}
    }else if(drag.type==='selection'){
      const x=Math.min(p.x,drag.start.x),y=Math.min(p.y,drag.start.y),width=Math.abs(dx),height=Math.abs(dy),rect=$('#selection-box');
      rect.hidden=false;Object.assign(rect.style,{left:x+'px',top:y+'px',width:width+'px',height:height+'px'});
      for(const el of desktop.querySelectorAll('.desktop-icon')){const left=parseFloat(el.style.left),top=parseFloat(el.style.top);const hit=left+82>=x&&left<=x+width&&top+70>=y&&top<=y+height;el.classList.toggle('selected',hit);if(hit)selected.add(el.dataset.id);else selected.delete(el.dataset.id);}
    }
  }
  document.addEventListener('pointermove',updateDrag);
  function finishDesktopDrag(cancel=false){if(!drag)return;const finished=drag;if(!cancel&&drag.type==='icon'&&drag.moved){const positions=getSetting(iconPositionKey(),{});positions[drag.el.dataset.id]={x:parseFloat(drag.el.style.left),y:parseFloat(drag.el.style.top)};saveSetting(iconPositionKey(),positions);drag.el.dataset.justDragged=String(Date.now());}drag.el?.classList.remove('dragging');drag=null;$('#selection-box').hidden=true;if(finished.menuSizing){finished.shield.remove();overlayPointer=null;if(cancel&&windows.has(finished.win.id))setGeometry(finished.win,finished.box);if(windows.has(finished.win.id))finished.win.focus();renderCursor();syncDesktopInput();document.dispatchEvent(new CustomEvent('xp:windowchange',{detail:{id:finished.win.id}}));}}
  document.addEventListener('pointerup',event=>{if(drag&&(drag.menuSizing||event.pointerId===drag.pointerId))finishDesktopDrag();});
  document.addEventListener('pointercancel',()=>finishDesktopDrag(true));
  window.addEventListener('blur',()=>finishDesktopDrag(true));
  window.addEventListener('resize',()=>{if(drag?.menuSizing)finishDesktopDrag();});

  function showContextMenu(clientX,clientY,items) {
    contextMenu.replaceChildren();trayPopup.hidden=true;programsMenu.hidden=true;
    for(const item of items){if(item.separator){contextMenu.append(element('hr','context-divider'));continue;}const button=element('button','context-item');button.type='button';button.setAttribute('role','menuitem');button.disabled=!!item.disabled;if(item.icon)button.append(image(item.icon));else button.append(element('span','context-check',item.checked?'✓':''));button.append(element('span','',item.label));button.addEventListener('click',event=>{hideContextMenu();item.action?.(event);});contextMenu.append(button);}
    contextMenu.hidden=false;const a=bounds();contextMenu.style.maxHeight=Math.max(80,a.height-8)+'px';contextMenu.style.overflowY='auto';
    // Layout widths round to whole logical pixels; rendered bounds retain the
    // fractional size at non-integer desktop scales, so use those for clamping.
    const menuRect=contextMenu.getBoundingClientRect(),edge=1/desktopScale;
    const maxLeft=Math.max(0,Math.min(a.width,innerWidth/desktopScale)-menuRect.width/desktopScale-edge),maxTop=Math.max(0,Math.min(a.height,innerHeight/desktopScale)-menuRect.height/desktopScale-edge);
    contextMenu.style.left=clamp(clientX/desktopScale,0,maxLeft)+'px';contextMenu.style.top=clamp(clientY/desktopScale,0,maxTop)+'px';
    contextMenu.querySelector('button:not(:disabled)')?.focus({preventScroll:true});
  }
  function hideContextMenu(){contextMenu.hidden=true;}
  function dialog(options){
    const content=element('div',''),main=element('div','xp-dialog-content');main.append(image(options.icon||'info'));
    const text=element('div','xp-dialog-text',options.message||'');main.append(text);content.append(main);
    let input=null;if(options.input!==undefined){input=element('input','xp-input xp-dialog-input');input.value=typeof options.input==='string'?options.input:(options.input?.value||'');if(options.input?.placeholder)input.placeholder=options.input.placeholder;text.append(input);}
    const row=element('div','xp-dialog-buttons');content.append(row);
    const win=openWindow({id:`dialog-${++dialogId}`,title:options.title||t('Windows 消息','Windows Message'),icon:options.icon||'info',width:options.width||390,height:options.height||(input?208:175),resizable:false,modal:true,content,onClose:()=>{options.onCancel?.();}});
    const choices=options.buttons||[{label:t('确定','OK')}];choices.forEach((item,index)=>{const button=element('button','xp-button'+(!index?' default':''),item.label);row.append(button);button.addEventListener('click',()=>{const value=input?.value;win.close(true);item.onClick?.(value);});});
    if(input){input.addEventListener('keydown',event=>{if(event.key==='Enter')row.firstElementChild.click();});setTimeout(()=>{input.focus();input.select();},0);}else setTimeout(()=>row.firstElementChild?.focus(),0);
    win.input=input;return win;
  }
  function notify(title,message){const el=$('#notification');el.replaceChildren(element('strong','',title),document.createTextNode(message));const close=element('button','','×');close.setAttribute('aria-label',t('关闭通知','Close notification'));close.onclick=()=>el.hidden=true;el.append(close);el.hidden=false;clearTimeout(notificationTimer);notificationTimer=setTimeout(()=>el.hidden=true,6500);}

  const desktopEntries = [
    {id:'documents',icon:'documents',label:()=>t('我的文档','My Documents'),app:'explorer',args:'documents'},
    {id:'computer',icon:'computer',label:()=>t('我的电脑','My Computer'),app:'explorer',args:'computer'},
    {id:'network',icon:'network',label:()=>t('网上邻居','My Network Places'),app:'explorer',args:'network'},
    {id:'recycle',icon:'recycle',label:()=>t('回收站','Recycle Bin'),app:'explorer',args:'recycle'},
    {id:'ie',icon:'ie',label:()=> 'LinBrowser',app:'iexplore'},
    {id:'media',icon:'media',label:()=>t('视频播放器','Video Player'),app:'video'},
    {id:'linux-terminal',icon:'linux-terminal',label:()=>t('Winoid 终端','Winoid Terminal'),app:'terminal'},
    {id:'linux-x11',icon:'linux-x11',label:()=>t('X11 显示','X11 Display'),app:'x11'},
    {id:'anwindmusic',icon:'anwindmusic',label:()=>t('AnWind 音乐','AnWind Music'),app:'music'},
    {id:'qq2009',icon:'assets/qq2009/mainpanel-icons/SideBar/QQBtn.png',label:()=>t('QQ2009 本地 AI','QQ2009 Local AI'),app:'qq2009'},
    {id:'qq-game-hall',icon:'assets/qq-game-hall/qq-games-logo.png',label:()=>t('QQ游戏大厅','QQ Game Hall'),app:'qq-game-hall'},
    {id:'apeshop',icon:'apeshop',label:()=>t('APE 应用商店','APE Store'),app:'apeshop'}
  ];
  function getDesktopEntries(){const files=XP.fs?.list('desktop')||[];const builtins=XP.win12?.active ? XP.win12.desktopEntries(desktopEntries) : desktopEntries;const entries=builtins.concat(XP.ape?.entries() || [],files.map(node=>({id:node.id,icon:XP.fileIcon?.(node)||(node.type==='folder'?'folder':(node.mime||'').startsWith('image/')?'pictures':'txt'),label:()=>XP.fs.displayName(node),file:node})));return XP.shortcuts?.decorateEntries?.(entries)||entries;}
  function activateDesktop(entry){if(entry.file)XP.openFile?.(XP.fs.get(entry.id));else XP.launch(entry.app,entry.args);}
  function emptyRecycle(){if(!XP.fs?.trash().length){notify(t('回收站','Recycle Bin'),t('回收站是空的。','The Recycle Bin is empty.'));return;}dialog({title:t('清空回收站','Empty Recycle Bin'),message:t('永久删除回收站中的所有文件？此操作无法撤销。','Permanently delete all files in the Recycle Bin? This cannot be undone.'),icon:'warning',buttons:[{label:t('是','Yes'),onClick:()=>XP.fs.purge()},{label:t('否','No')}]});}
  function renameDesktop(entry){dialog({title:t('重命名','Rename'),message:t('请输入新名称：','Enter a new name:'),input:entry.file.name,buttons:[{label:t('确定','OK'),onClick:value=>{try{XP.fs.rename(entry.id,value);}catch(error){dialog({message:error.message,icon:'error'});}}},{label:t('取消','Cancel')}]});}
  function removeDesktop(entry){dialog({title:t('确认删除','Confirm Delete'),message:t('将所选项目放入回收站吗？','Move this item to the Recycle Bin?'),icon:'warning',buttons:[{label:t('是','Yes'),onClick:()=>{try{XP.fs.remove(entry.id);}catch(error){dialog({message:error.message,icon:'error'});}}},{label:t('否','No')}]});}
  function deselectAll(){selected.clear();desktop.querySelectorAll('.selected').forEach(el=>el.classList.remove('selected'));}
  function desktopMenu(event){event.preventDefault();const p=localPoint(event);showContextMenu(event.clientX,event.clientY,[{label:t('排列图标','Arrange Icons'),action:()=>{saveSetting(iconPositionKey(),{});renderDesktop();}},{label:t('刷新','Refresh'),action:renderDesktop},{separator:true},{label:t('创建快捷方式…','Create Shortcut…'),icon:'file',action:()=>XP.shortcuts?.createDialog({x:p.x,y:p.y})},{label:t('新建文件夹','New Folder'),icon:'folder',action:()=>XP.newFolder?.('desktop')},{label:t('新建文本文档','New Text Document'),icon:'notepad',action:()=>XP.newTextFile?.('desktop')},{label:t('粘贴','Paste'),disabled:!XP.fileClipboard?.ids?.length,action:()=>XP.pasteFiles?.('desktop')},{label:t('导入设备文件…','Import Device Files…'),icon:'folder',action:()=>XP.importFiles?.('desktop')},{separator:true},{label:t('显示桌面','Show Desktop'),action:toggleDesktop},{label:t('属性','Properties'),icon:'display',action:()=>XP.launch('display')}]);}
  function renderDesktop(){
    desktop.replaceChildren();
    const entries = getDesktopEntries(), positions = getSetting(iconPositionKey(), {}), area = bounds();
    const rows = Math.max(1, Math.floor((area.height-10)/86));
    const grid = i => ({x:9+Math.floor(i/rows)*88, y:8+(i%rows)*86});
    const fit = pos => ({x:clamp(pos.x,0,area.width-82), y:clamp(pos.y,0,area.height-72)});
    // Theme changes can add icons to grid cells occupied by manually positioned shortcuts.
    const saved = entries.map(entry => positions[entry.id]).filter(Boolean).map(fit);
    const occupied = pos => saved.some(p => Math.abs(p.x-pos.x)<82 && Math.abs(p.y-pos.y)<72);
    let spare = 0;
    function position(entry, index) {
      if (positions[entry.id]) return fit(positions[entry.id]);
      const preferred = grid(index);
      if (!occupied(preferred)) return fit(preferred);
      // Use a vacated cell first, leaving other automatic icons in their usual places.
      while ((spare < entries.length && !positions[entries[spare].id]) || occupied(grid(spare))) spare++;
      return fit(grid(spare++));
    }
    entries.forEach((entry,index)=>{
      const button=element('button','desktop-icon'), pos=position(entry,index);
      button.dataset.id=entry.id;button.type='button';button.title=entry.label();button.setAttribute('aria-label',entry.label());
      button.append(image(entry.icon),element('span','icon-label',entry.label()));
      button.style.left=pos.x+'px';button.style.top=pos.y+'px';
      let lastTouch=0;
      button.addEventListener('click',event=>{if(Date.now()-Number(button.dataset.justDragged||0)<180)return;if(!event.ctrlKey)deselectAll();selected.add(entry.id);button.classList.add('selected');if(event.pointerType==='touch'){if(Date.now()-lastTouch<500){activateDesktop(entry);lastTouch=0;}else lastTouch=Date.now();}});
      button.addEventListener('dblclick',event=>{if(event.pointerType!=='touch')activateDesktop(entry);});
      button.addEventListener('keydown',event=>{if(event.key==='Enter'){event.preventDefault();activateDesktop(entry);}if(event.key==='F2'){event.preventDefault();if(entry.file)renameDesktop(entry);else notify(t('系统图标','System icon'),t('系统图标名称随显示语言切换。','System icon labels follow the display language.'));}if(event.key==='Delete'&&entry.file){event.preventDefault();removeDesktop(entry);}if(event.ctrlKey&&['c','x'].includes(event.key.toLowerCase())&&entry.file){event.preventDefault();XP.copyFiles?.([...selected].filter(id=>XP.fs.get(id)),event.key.toLowerCase()==='x');}});
      button.addEventListener('pointerdown',event=>{if(event.button!==0)return;const p=localPoint(event);drag={type:'icon',el:button,x:parseFloat(button.style.left),y:parseFloat(button.style.top),start:p,pointerId:event.pointerId,moved:false};});
      button.addEventListener('contextmenu',event=>{event.preventDefault();event.stopPropagation();deselectAll();selected.add(entry.id);button.classList.add('selected');if(XP.shortcuts?.context){XP.shortcuts.context(entry,event);return;}const items=[{label:t('打开','Open'),icon:entry.icon,action:()=>activateDesktop(entry)},{separator:true}];if(entry.id==='recycle')items.push({label:t('清空回收站','Empty Recycle Bin'),action:emptyRecycle});if(entry.file)items.push({label:t('剪切','Cut'),action:()=>XP.copyFiles?.([entry.id],true)},{label:t('复制','Copy'),action:()=>XP.copyFiles?.([entry.id],false)},{label:t('重命名','Rename'),action:()=>renameDesktop(entry)},{label:t('删除','Delete'),action:()=>removeDesktop(entry)});items.push({label:t('属性','Properties'),action:()=>entry.file?dialog({title:t('属性','Properties'),message:XP.fs.displayName(entry.id)+'\n'+XP.fs.path(entry.id)+'\n'+t('修改时间：','Modified: ')+new Date(XP.fs.get(entry.id).modified).toLocaleString(lang)}):XP.launch(entry.id==='computer'?'winver':entry.id==='recycle'?'explorer':'display',entry.args)});showContextMenu(event.clientX,event.clientY,items);});desktop.append(button);
    });
  }
  desktop.addEventListener('pointerdown',event=>{if(event.target!==desktop||event.button!==0)return;deselectAll();closeStartMenu();hideContextMenu();trayPopup.hidden=true;activeId=null;XP.syncDesktopInput?.();windows.forEach(w=>{w.el.classList.add('inactive');w.task.classList.remove('active');});desktop.focus();drag={type:'selection',start:localPoint(event),pointerId:event.pointerId};});
  desktop.addEventListener('contextmenu',desktopMenu);
  desktop.addEventListener('keydown',event=>{const icons=[...desktop.querySelectorAll('.desktop-icon')];if(!['ArrowDown','ArrowUp','ArrowLeft','ArrowRight','Enter'].includes(event.key))return;event.preventDefault();let index=icons.findIndex(el=>selected.has(el.dataset.id));if(event.key==='Enter'){if(index>=0){const e=getDesktopEntries()[index];activateDesktop(e);}return;}index=clamp((index<0?0:index)+(event.key==='ArrowDown'||event.key==='ArrowRight'?1:-1),0,icons.length-1);deselectAll();selected.add(icons[index].dataset.id);icons[index].classList.add('selected');icons[index].focus();});

  function startItem(label,iconName,action,options={}){const button=element('button','start-item'+(options.major?' major':''));button.append(image(iconName));const copy=element('span','item-copy');copy.append(element(options.bold?'strong':'span','',label));if(options.subtitle)copy.append(element('small','',options.subtitle));button.append(copy);if(options.arrow)button.append(element('span','arrow-right'));XP.shortcuts?.bindStartItem?.(button,{label,icon:iconName,...options.shortcut});button.addEventListener('click',event=>{if(XP.shortcuts?.consumeStartClick?.(button,event))return;if(!options.keep)closeStartMenu();action?.(button);});return button;}
  function renderStartMenu(){
    if (XP.win12?.active) return XP.win12.renderStart(startMenu);
    startMenu.classList.remove('w12-expanded');
    startMenu.replaceChildren();const header=element('div','start-header');header.append(image('user','start-avatar'),element('span','',t('用户','User')));startMenu.append(header);
    const cols=element('div','start-columns'),left=element('div','start-left'),right=element('div','start-right');cols.append(left,right);startMenu.append(cols);
    left.append(startItem('LinBrowser','ie',()=>XP.launch('iexplore'),{bold:true,subtitle:t('Internet 浏览器','Internet Browser')}));
    left.append(startItem(t('电子邮件','E-mail'),'network',()=>XP.launch('email'),{bold:true,subtitle:t('本地帮助和通信入口','Local help and communication')}));left.append(element('div','menu-separator'));
    [['media',t('视频播放器','Video Player'),'video'],['notepad',t('记事本','Notepad'),'notepad'],['paint',t('画图','Paint'),'paint'],['calculator',t('计算器','Calculator'),'calculator'],['minesweeper',t('扫雷','Minesweeper'),'minesweeper'],['cmd',t('命令提示符','Command Prompt'),'cmd']].forEach(([ico,label,app])=>left.append(startItem(label,ico,()=>XP.launch(app))));
    left.append(element('div','start-spacer'),element('div','menu-separator'));const all=startItem(t('所有程序','All Programs'),'folder',()=>togglePrograms(),{keep:true});all.classList.add('all-programs');all.firstElementChild.remove();all.append(image('all-programs','program-arrow'));all.setAttribute('aria-expanded','false');all.id='all-programs-button';left.append(all);
    [['documents',t('我的文档','My Documents'),'documents'],['pictures',t('图片收藏','My Pictures'),'pictures'],['music',t('我的音乐','My Music'),'music'],['computer',t('我的电脑','My Computer'),'computer']].forEach(([ico,label,path])=>right.append(startItem(label,ico,()=>XP.launch('explorer',path),{major:true})));
    right.append(element('div','menu-separator'));right.append(startItem(t('控制面板','Control Panel'),'control',()=>XP.launch('control')));right.append(startItem(t('设置程序访问和默认值','Set Program Access and Defaults'),'settings',()=>XP.launch('defaults')));right.append(startItem(t('连接到','Connect To'),'network',()=>XP.launch('network'),{arrow:true}));right.append(startItem(t('打印机和传真','Printers and Faxes'),'computer',()=>XP.launch('printing')));right.append(element('div','menu-separator'));right.append(startItem(t('帮助和支持','Help and Support'),'help',()=>XP.launch('help')));right.append(startItem(t('搜索','Search'),'search',()=>XP.launch('search')));right.append(startItem(t('运行…','Run…'),'run',()=>XP.launch('run')));right.append(element('div','start-spacer'));
    const footer=element('div','start-footer');for(const [key,label,app]of[['logoff',t('注销','Log Off'),'logoff'],['shutdown',t('关闭计算机','Turn Off Computer'),'shutdown']]){const button=element('button','');button.append(image(key),document.createTextNode(label));button.onclick=()=>{closeStartMenu();shutdown(app);};footer.append(button);}startMenu.append(footer);
  }
  function toggleStartMenu(){
    if (startMenu.hidden && XP.win12?.active) renderStartMenu();
    hideContextMenu();trayPopup.hidden=true;startMenu.hidden=!startMenu.hidden;if(!startMenu.hidden && XP.win12?.active)updateClock();$('#start-button').classList.toggle('active',!startMenu.hidden);$('#start-button').setAttribute('aria-expanded',String(!startMenu.hidden));if(startMenu.hidden)programsMenu.hidden=true;}
  function closeStartMenu(){startMenu.hidden=true;programsMenu.hidden=true;$('#start-button').classList.remove('active');$('#start-button').setAttribute('aria-expanded','false');}
  function togglePrograms(){
    programsMenu.hidden=!programsMenu.hidden;$('#all-programs-button').setAttribute('aria-expanded',String(!programsMenu.hidden));if(programsMenu.hidden)return;
    programsMenu.replaceChildren();
    const programs=[['ie','LinBrowser','iexplore'],['media',t('视频播放器','Video Player'),'video'],['documents',t('资源管理器','Windows Explorer'),'explorer'],['notepad',t('记事本','Notepad'),'notepad'],['paint',t('画图','Paint'),'paint'],['calculator',t('计算器','Calculator'),'calculator'],['minesweeper',t('扫雷','Minesweeper'),'minesweeper'],['cmd',t('命令提示符','Command Prompt'),'cmd'],['control',t('控制面板','Control Panel'),'control'],['help',t('使用说明','User Guide'),'help'],['info',t('关于 Windows','About Windows'),'winver']];
    for(const item of XP.extraPrograms||[])programs.push([item.icon||'file',typeof item.label==='function'?item.label():item.label,item.app]);
    for(const [ico,label,app]of programs){const button=element('button','context-item program-entry');button.append(image(ico),document.createTextNode(label));XP.shortcuts?.bindStartItem(button,{label,icon:ico,app});button.onclick=event=>{if(XP.shortcuts?.consumeStartClick(button,event))return;closeStartMenu();XP.launch(app);};programsMenu.append(button);}
    const area=bounds(),maxLeft=Math.max(0,area.width-programsMenu.offsetWidth),maxTop=Math.max(0,area.height-programsMenu.offsetHeight);programsMenu.style.left=clamp(startMenu.offsetLeft+startMenu.offsetWidth-3,0,maxLeft)+'px';programsMenu.style.top=clamp(startMenu.offsetTop+startMenu.offsetHeight-programsMenu.offsetHeight-44,0,maxTop)+'px';
  }
  $('#start-button').addEventListener('click',toggleStartMenu);
  function toggleDesktop(){const visible=[...windows.values()].filter(w=>!w.minimized&&!w.options.modal);if(visible.length){XP.desktopRestore=visible.map(w=>w.id);visible.forEach(w=>w.minimize());}else(XP.desktopRestore||[]).forEach(id=>windows.get(id)?.focus());}
  function renderQuickLaunch(){const root=$('#quick-launch');root.replaceChildren();if(XP.win12?.active)return XP.win12.quickLaunch(root);for(const[ico,label,action]of[['display',t('显示桌面','Show Desktop'),toggleDesktop],['ie','LinBrowser',()=>XP.launch('iexplore')],['media',t('视频播放器','Video Player'),()=>XP.launch('video')]]){const button=element('button','');button.title=label;button.setAttribute('aria-label',label);button.append(image(ico));button.onclick=action;root.append(button);}}
  document.addEventListener('pointerdown',event=>{if(event.pointerType==='touch'&&getSetting('inputMode','direct')==='trackpad')return;if(!event.target.closest('#start-menu,#programs-menu,#start-button,#w12-search'))closeStartMenu();if(!event.target.closest('#context-menu'))hideContextMenu();if(!event.target.closest('#tray-popup,#system-tray,#w12-widgets'))trayPopup.hidden=true;},true);
  $('#taskbar').addEventListener('contextmenu',event=>{if(event.target.closest('.task-button'))return;event.preventDefault();showContextMenu(event.clientX,event.clientY,[{label:t('层叠窗口','Cascade Windows'),action:()=>{let i=0;windows.forEach(w=>{if(w.maximized)w.maximize();w.focus();setGeometry(w,{x:30+(i%8)*24,y:25+(i++%8)*24});});}},{label:t('显示桌面','Show Desktop'),action:toggleDesktop},{separator:true},{label:t('任务管理器','Task Manager'),action:openTaskManager},{label:t('属性','Properties'),action:()=>XP.launch('taskbar')}]);});

  function showTrayPopup(content){hideContextMenu();closeStartMenu();trayPopup.replaceChildren(content);trayPopup.hidden=false;trayPopup.style.right='6px';trayPopup.style.left='auto';trayPopup.style.bottom='35px';trayPopup.style.top='auto';}
  function updateClock(){const date=new Date(),clock=$('#clock-button');if(XP.win12?.active)return XP.win12.clock(clock,date);clock.textContent=date.toLocaleTimeString(lang==='en'?'en-US':'zh-CN',{hour:'2-digit',minute:'2-digit',hour12:lang==='en'});clock.title=date.toLocaleString(lang==='en'?'en-US':'zh-CN',{dateStyle:'full',timeStyle:'medium'});}
  $('#clock-button').onclick=()=>{
    if(!trayPopup.hidden&&trayPopup.dataset.kind==='clock'){trayPopup.hidden=true;return;}trayPopup.dataset.kind='clock';const now=new Date(),root=element('div','calendar-panel');root.append(element('div','calendar-title',now.toLocaleDateString(lang==='en'?'en-US':'zh-CN',{year:'numeric',month:'long'})));const grid=element('div','calendar-grid');(lang==='en'?['Su','Mo','Tu','We','Th','Fr','Sa']:['日','一','二','三','四','五','六']).forEach(v=>grid.append(element('span','weekday',v)));const first=new Date(now.getFullYear(),now.getMonth(),1).getDay(),days=new Date(now.getFullYear(),now.getMonth()+1,0).getDate();for(let i=0;i<first;i++)grid.append(element('span',''));for(let d=1;d<=days;d++)grid.append(element('span',d===now.getDate()?'today':'',String(d)));root.append(grid,element('div','calendar-time',now.toLocaleTimeString(lang==='en'?'en-US':'zh-CN')));showTrayPopup(root);
  };
  $('#volume-button').onclick=()=>{trayPopup.dataset.kind='volume';const root=element('div','volume-panel');root.append(element('strong','',t('主音量','Master Volume')));const slider=element('input','');slider.type='range';slider.min='0';slider.max='100';slider.value=getSetting('volume',70);slider.setAttribute('aria-label',t('音量','Volume'));const label=element('span','',slider.value+'%');slider.oninput=()=>{saveSetting('volume',+slider.value);label.textContent=slider.value+'%';document.querySelectorAll('audio,video').forEach(a=>a.volume=+slider.value/100);};const mute=element('label','');const checkbox=element('input','');checkbox.type='checkbox';checkbox.checked=getSetting('muted',false);checkbox.onchange=()=>{saveSetting('muted',checkbox.checked);document.querySelectorAll('audio,video').forEach(a=>a.muted=checkbox.checked);};mute.append(checkbox,document.createTextNode(t('静音','Mute')));root.append(slider,label,mute);showTrayPopup(root);};
  $('#qq2009-tray')?.addEventListener('click',()=>XP.launch('qq2009'));
  $('#language-button').onclick=()=>showContextMenu((bounds().width-175)*desktopScale,(bounds().height-65)*desktopScale,[{label:'简体中文',checked:lang==='zh-CN',action:()=>setLanguage('zh-CN')},{label:'English',checked:lang==='en',action:()=>setLanguage('en')}]);
  $('#input-mode').onclick=()=>showContextMenu((bounds().width-225)*desktopScale,(bounds().height-140)*desktopScale,[{label:t('直接触控','Direct touch'),checked:getSetting('inputMode','direct')==='direct',action:()=>{saveSetting('inputMode','direct');applySettings();}},{label:t('触控板模式','Trackpad mode'),checked:getSetting('inputMode','direct')==='trackpad',action:()=>{saveSetting('inputMode','trackpad');applySettings();notify(t('触控板模式','Trackpad Mode'),t('滑动移动指针，轻点单击，双点打开，双指轻点右键，双指上下滚动；单次按住后拖动。','Slide to move, tap to click, double-tap to open, two-finger tap to right-click, two fingers to scroll; hold once, then drag.'));}},{separator:true},{label:t('鼠标属性','Mouse Properties'),icon:'mouse',action:()=>XP.launch('mouse')}]);
  function setLanguage(value){if(value===lang)return;const change=()=>{saveSetting('language',value);location.reload();};if(windows.size)dialog({title:t('更改显示语言','Change Display Language'),message:t('更改语言将重新载入桌面。请先保存正在编辑的文件。','Changing the language reloads the desktop. Save your work first.'),buttons:[{label:t('立即切换','Switch now'),onClick:change},{label:t('取消','Cancel')}]});else change();}
  function applySettings(){
    applyCursorTheme();
    if (XP.win12?.sync()) {
      if (!XP.win12.active) renderStartMenu();
      renderQuickLaunch(); updateClock();
    }
    resizeDesktop();
    const wallpaper=getSetting('wallpaper','bliss');
    screen.style.backgroundSize = wallpaper==='win12' ? 'cover' : '';
    screen.style.backgroundImage=wallpaper==='win12' && XP.win12 ? XP.win12.wallpaper() : wallpaper==='bliss'?"url('assets/wallpapers/bliss.jpg')":'none';screen.style.backgroundColor=getSetting('desktopColor','#3a6ea5');screen.style.setProperty('--desktop-icon',getSetting('iconSize','normal')==='large'?'48px':'32px');const trackpad=getSetting('inputMode','direct')==='trackpad';screen.classList.toggle('trackpad',trackpad);$('#virtual-cursor').hidden=!(getSetting('mouseCursorEnabled',true)&&(trackpad||window.XP?.overlayCursorActive));if(trackpad)renderCursor();$('#input-mode').title=trackpad?t('触控板模式 · 点击切换','Trackpad mode · click to change'):t('直接触控 · 点击切换','Direct touch · click to change');}
  const displayPercent=(key,fallback,min,max)=>{const value=Number(getSetting(key,fallback));return Number.isFinite(value)?clamp(value,min,max):fallback;};
  let appearanceSignature='';
  const systemMotion = matchMedia('(prefers-reduced-motion: reduce)');
  const motionReduced = () => !!getSetting('reduceMotion', false) || systemMotion.matches;
  systemMotion.addEventListener('change', syncAppearance);
  function syncAppearance(){
    const detail={action:'set',reduceMotion:motionReduced(),mode:getSetting('win12Mode','light')==='dark'?'dark':'light',theme:getSetting('theme','xp') === 'win12' ? 'win12' : 'xp',scale:desktopScale,fontScale:displayPercent('desktopTextScale',100,85,140)/100,orientation:['landscape','reverseLandscape','portrait','auto'].includes(getSetting('desktopOrientation','landscape'))?getSetting('desktopOrientation','landscape'):'landscape',viewport:{width:innerWidth,height:innerHeight}};
    screen.classList.toggle('xpf-reduce-motion', detail.reduceMotion);
    if (detail.reduceMotion) screen.querySelectorAll('.cursor-wave,.xpf-test-wave').forEach(wave => wave.remove());
    window.dispatchEvent(new CustomEvent('xp:appearance',{detail}));
    const signature=JSON.stringify(detail);if(signature===appearanceSignature||!window.WinoidNative?.postMessage)return;
    appearanceSignature=signature;requestNative('desktopAppearance',detail).catch(()=>{if(appearanceSignature===signature)appearanceSignature='';});
  }
  function resizeDesktop(){
    const fit=Math.max(.45,Math.min(2.5,innerWidth/1024,innerHeight/600));
    desktopScale=fit*displayPercent('uiScale',100,75,150)/100;
    document.documentElement.style.setProperty('--xp-font-scale',String(displayPercent('desktopTextScale',100,85,140)/100));
    screen.style.width=Math.ceil(innerWidth/desktopScale)+'px';screen.style.height=Math.ceil(innerHeight/desktopScale)+'px';screen.style.transform=`scale(${desktopScale})`;screen.style.setProperty('--desktop-scale',String(desktopScale));
    const a=bounds(),f=fullscreenBounds();windows.forEach(w=>{if(w.desktopFullscreen)setGeometry(w,{x:0,y:0,width:f.width,height:f.height});else if(w.maximized)setGeometry(w,maximizedBox(w));else{const width=Math.min(w.box.width,a.width),height=Math.min(w.box.height,a.height),box={x:clamp(w.box.x,0,Math.max(0,a.width-width)),y:clamp(w.box.y,0,Math.max(0,a.height-height)),width,height};setGeometry(w,aspectBox(w,box,box));}});
    cursor.x=clamp(cursor.x,0,a.width);cursor.y=clamp(cursor.y,0,a.height);renderCursor();renderDesktop();
    hideContextMenu();closeStartMenu();trayPopup.hidden=true;syncAppearance();
    window.dispatchEvent(new CustomEvent('xp:displaychange',{detail:{scale:desktopScale,width:a.width,height:a.height}}));
  }
  window.addEventListener('resize',resizeDesktop);
  window.visualViewport?.addEventListener('resize',()=>{ /* layout viewport stays stable while the Android IME pans */ });

  function openTaskManager(){if(XP.win12?.active)return XP.win12.taskManager();const content=element('div','');content.style.padding='12px';const list=element('div','');list.style.cssText='background:white;border:1px solid #7f9db9;min-height:200px;padding:4px;';content.append(element('p','',t('应用程序','Applications')),list);function refresh(){list.replaceChildren();[...windows.values()].filter(w=>w.id!=='taskmgr').forEach(w=>{const row=element('div','');row.style.cssText='display:flex;align-items:center;gap:8px;padding:5px';const name=element('span','',w.title.textContent);name.style.flex='1';const select=element('button','xp-button',t('切换至','Switch To'));select.onclick=()=>w.focus();const end=element('button','xp-button',t('结束任务','End Task'));end.onclick=()=>{w.close();refresh();};row.append(name,select,end);list.append(row);});}const win=openWindow({id:'taskmgr',title:t('Windows 任务管理器','Windows Task Manager'),icon:'computer',width:520,height:340,content});refresh();return win;}
  function shutdown(mode){
    const overlay=$('#session-overlay');overlay.replaceChildren();overlay.hidden=false;closeStartMenu();trayPopup.hidden=true;hideContextMenu();
    const card=element('div','session-card'),title=element('div','session-title');title.append(image('windows'),document.createTextNode(mode==='logoff'?t('注销 Windows','Log Off Windows'):t('关闭计算机','Turn Off Computer')));card.append(title);
    const actions=element('div','session-actions');const choices=mode==='logoff'?[['logoff',t('注销','Log Off'),'logout'],['user',t('切换用户','Switch User'),'lock']]:[['logoff',t('待机','Stand By'),'standby'],['shutdown',t('关闭','Turn Off'),'off'],['restart',t('重新启动','Restart'),'restart']];
    for(const[ico,label,type]of choices){const button=element('button','session-action');button.append(image(ico),element('span','',label));button.onclick=()=>{if(type==='standby'||type==='lock'){if(XP.win12?.active)return XP.win12.lock(overlay);overlay.replaceChildren();const box=element('div','session-card');const button=element('button','xp-button',t('欢迎使用 · 点击返回桌面','Welcome · Return to desktop'));button.onclick=()=>overlay.hidden=true;box.append(element('p','session-title',t('用户','User')),element('p','session-note',t('桌面已锁定，应用仍保留在当前会话中。','Desktop locked. Your applications remain in this session.')),button);overlay.append(box);}else{overlay.hidden=true;dialog({title:label,message:t('请先保存打开的文件。此操作将结束当前桌面会话。','Save your open files first. This will end the current desktop session.'),icon:'warning',buttons:[{label:t('继续','Continue'),onClick:()=>{if([...windows.values()].some(w=>w.close()===false))return;if(type==='off'){if(XP.nativeAvailable)nativeMessage({type:'closeApp',confirm:true});else showPoweredOff();}else boot();}},{label:t('取消','Cancel')}]});}};actions.append(button);}card.append(actions);const cancel=element('button','xp-button session-cancel',t('取消','Cancel'));cancel.onclick=()=>overlay.hidden=true;card.append(cancel);overlay.append(card);
  }
  function showPoweredOff(){const overlay=$('#session-overlay');overlay.hidden=false;overlay.style.background='#000';overlay.replaceChildren();const root=element('div','');root.append(element('p','boot-logo',t('现在可以安全地关闭计算机了。','It is now safe to turn off your computer.')));const button=element('button','xp-button',t('重新启动','Restart'));button.onclick=boot;root.append(button);overlay.append(root);}
  function boot(){if(XP.win12?.active)return XP.win12.boot($('#session-overlay'));const overlay=$('#session-overlay');overlay.replaceChildren();overlay.hidden=false;overlay.style.background='#000';const root=element('div','boot-logo');root.append(image('windows'),document.createTextNode('Microsoft Windows'),element('sup','','xp'),element('div','boot-progress'));overlay.append(root);setTimeout(()=>{overlay.hidden=true;overlay.style.background='';desktop.focus();},1400);}
  function nativeMessage(payload){try{if(!window.WinoidNative?.postMessage)return false;window.WinoidNative.postMessage(JSON.stringify(payload));return true;}catch(error){notify(t('Android 调用失败','Android action failed'),String(error.message));return false;}}
  function openExternal(value){try{const url=new URL(value);if(url.protocol!=='https:')throw new Error(t('仅支持 HTTPS 安全链接。','Only secure HTTPS links are supported.'));if(!nativeMessage({type:'openExternal',url:url.href})){const opened=window.open(url.href,'_blank','noopener,noreferrer');if(!opened)notify(t('外部浏览器','External Browser'),t('浏览器阻止了新窗口，请允许弹出窗口后重试。','Your browser blocked the window. Allow pop-ups and try again.'));}}catch(error){dialog({title:t('无法打开地址','Cannot Open Address'),message:error.message,icon:'warning'});}}
  function browserPost(type,fields={}){return nativeMessage({...fields,type,requestId:`${type}-fire-${Date.now()}-${Math.random().toString(36).slice(2)}`});}
  const nativeRequests=new Map();
  function requestNative(type,fields={}){
    if(!XP.nativeAvailable)return Promise.reject(Object.assign(new Error(t('此功能需要 Android 应用。','This feature requires the Android app.')),{code:'unsupported'}));
    const requestId=`${type}-${Date.now()}-${Math.random().toString(36).slice(2)}`;
    const timeoutMs=['apeMinecraft','apePvz','apeLinux'].includes(type)&&fields.action==='start'?600000:120000;
    return new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>{nativeRequests.delete(requestId);reject(Object.assign(new Error(t('Android 操作超时。','Android action timed out.')),{code:'timeout'}));},timeoutMs);
      nativeRequests.set(requestId,{resolve,reject,timer});
      if(!nativeMessage({...fields,type,requestId})){clearTimeout(timer);nativeRequests.delete(requestId);reject(Object.assign(new Error(t('无法联系 Android 系统。','Could not reach Android.')),{code:'bridge_unavailable'}));}
    });
  }
  function openBrowser(value){let url;try{const raw=String(value||'');if(Array.from(raw).some(ch=>{const code=ch.charCodeAt(0);return code<32||code===127;}))throw new Error(t('请输入有效的 HTTP 或 HTTPS 地址。','Enter a valid HTTP or HTTPS address.'));url=new URL(raw);if(!['https:','http:'].includes(url.protocol)||!url.hostname||url.username||url.password)throw new Error(t('请输入有效的 HTTP 或 HTTPS 地址。','Enter a valid HTTP or HTTPS address.'));}catch(error){dialog({title:t('无法打开地址','Cannot Open Address'),message:error.message||t('请输入有效的 HTTP 或 HTTPS 地址。','Enter a valid HTTP or HTTPS address.'),icon:'warning'});return false;}return !!XP.launch?.('iexplore',{url:url.href});}
  const storage={
    status:()=>requestNative('storageStatus'),
    connect:()=>requestNative('storageConnect'),
    disconnect:()=>requestNative('storageDisconnect'),
    list:options=>requestNative('storageList',options||{}),
    read:options=>requestNative('storageRead',options||{})
  };
  async function exportFile(blob,name){
    if(!(blob instanceof Blob))throw new TypeError('Expected a Blob');
    if(blob.size>8*1024*1024){dialog({title:t('导出文件','Export File'),message:t('单个导出文件不能超过 8 MB。','Export files must be smaller than 8 MB.'),icon:'warning'});return false;}
    if(!XP.nativeAvailable){const url=URL.createObjectURL(blob),a=element('a','');a.href=url;a.download=name;document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),30000);return true;}
    const base64=await new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(String(reader.result).split(',')[1]);reader.onerror=reject;reader.readAsDataURL(blob);});
    return requestNative('exportFile',{name:String(name).replace(/[\/\\\u0000-\u001f]/g,'_'),mime:blob.type||'application/octet-stream',base64}).then(()=>true,()=>false);
  }
  function openSystemApp(app,url){if(app==='files'&&XP.importFiles){XP.importFiles('documents');return;}if(!nativeMessage({type:'openSystemApp',app,...(url?{url}:{})})){ dialog({title:t('Android 系统功能','Android System Action'),message:t('此入口在 Android 安装版本中调用系统应用。当前浏览器预览无法调用手机系统。','This action opens a system app in the installed Android version. Browser preview cannot access Android system apps.'),icon:'info'});}}
  function dismissSessionOverlay() {
    const splash = $('#session-overlay .w12-boot');
    if (splash) splash.click();
    else $('#session-overlay').hidden = true;
  }
  function handleBack(){if(!$('#session-overlay').hidden){dismissSessionOverlay();return true;}if(!contextMenu.hidden){hideContextMenu();return true;}if(!trayPopup.hidden){trayPopup.hidden=true;return true;}if(!startMenu.hidden){closeStartMenu();return true;}if(fullscreenWindow?.desktopFullscreen){fullscreenWindow.setDesktopFullscreen(false);return true;}if(activeId){const win=windows.get(activeId);if(win?.options.onBack?.()===true)return true;win?.close();return true;}return false;}
  let metaOnly=false;
  document.addEventListener('keyup',event=>{if(event.key==='Meta'&&metaOnly){metaOnly=false;event.preventDefault();toggleStartMenu();}});
  document.addEventListener('keydown',event=>{
    if(event.key==='Meta'){metaOnly=true;event.preventDefault();return;}metaOnly=false;
    const editing=event.target.matches('input,textarea,[contenteditable="true"]');
    if(event.key==='Escape'){if(!contextMenu.hidden){hideContextMenu();event.preventDefault();}else if(!startMenu.hidden){closeStartMenu();event.preventDefault();}else if(!trayPopup.hidden){trayPopup.hidden=true;event.preventDefault();}else if(!$('#session-overlay').hidden){dismissSessionOverlay();event.preventDefault();}else if(modalStack.length){windows.get(modalStack.at(-1))?.close();event.preventDefault();}else if(fullscreenWindow?.desktopFullscreen){fullscreenWindow.setDesktopFullscreen(false);event.preventDefault();}}
    if(event.key==='F4'&&event.altKey){event.preventDefault();windows.get(activeId)?.close();}
    if(event.ctrlKey&&!event.shiftKey&&event.key==='Escape'){event.preventDefault();toggleStartMenu();}
    if((event.metaKey&&event.key.toLowerCase()==='r')){event.preventDefault();XP.launch('run');}
    if(event.metaKey&&event.key.toLowerCase()==='e'){event.preventDefault();XP.launch('explorer','computer');}
    if(event.metaKey&&event.key.toLowerCase()==='d'){event.preventDefault();toggleDesktop();}
    if(event.altKey&&event.key==='Tab'){event.preventDefault();const all=[...windows.values()].filter(w=>!w.options.modal);const i=all.findIndex(w=>w.id===activeId);all[(i+1)%all.length]?.focus();}
    if(event.ctrlKey&&event.shiftKey&&event.key==='Escape'){event.preventDefault();openTaskManager();}
    if(!editing&&event.key==='F5'){event.preventDefault();renderDesktop();}
    if(!contextMenu.hidden&&['ArrowDown','ArrowUp'].includes(event.key)){event.preventDefault();const items=[...contextMenu.querySelectorAll('button:not(:disabled)')],i=items.indexOf(document.activeElement),next=(i+(event.key==='ArrowDown'?1:-1)+items.length)%items.length;items[next]?.focus();}
  });

  // Trackpad contacts move a virtual pointer; holding arms a drag, movement presses.
  const HOLD_DELAY=600,MOVE_SLOP=10;
  function isLyricsTouchTarget(target){return !!target?.closest?.('#anwind-desktop-lyrics-overlay');}
  const cursor={x:400,y:230};let touchState=null,lastTap=null,overlayPointer=null,cancelledNativePointer=null;
  document.addEventListener('pointerdown',event=>{if(event.isTrusted&&event.pointerType==='mouse')cancelledNativePointer=null;if(touchState?.held&&event.pointerType==='mouse'&&event.button===0)touchState.mousePointers.set(event.pointerId,event.target);},true);
  document.addEventListener('gotpointercapture',event=>{if(touchState?.mousePointers.has(event.pointerId))touchState.mousePointers.set(event.pointerId,event.target);},true);
  for(const type of ['pointerup','pointercancel'])document.addEventListener(type,event=>touchState?.mousePointers.delete(event.pointerId),true);
  for(const type of ['click','dblclick'])document.addEventListener(type,event=>{const pending=cancelledNativePointer;if(event.isTrusted&&pending&&performance.now()<pending.until&&(event.target===pending.target||pending.target?.contains(event.target))){event.preventDefault();event.stopImmediatePropagation();}},true);
  const cursorShapes={default:['xp-white-arrow.png',0,0],move:['xp-move.png',15,16],'ns-resize':['xp-size-ns.png',15,16],'ew-resize':['xp-size-ew.png',16,16],'nwse-resize':['xp-size-nwse.png',16,16],'nesw-resize':['xp-size-nesw.png',16,16],text:['text.cur',8,12],pointer:['link.cur',12,1],progress:['xp-white-arrow.png',0,0]};
  const cursorThemes = {
    xp: [t('经典白', 'XP White'), '#3178ce'], ink: [t('墨黑', 'Ink'), '#637698'],
    glacier: [t('冰蓝', 'Glacier'), '#358bff'], mint: [t('薄荷', 'Mint'), '#00b494'],
    iris: [t('鸢尾紫', 'Iris'), '#9d62ef'], amber: [t('琥珀', 'Amber'), '#ed841d'],
    rose: [t('玫瑰', 'Rose'), '#e74a86'], ivory: [t('象牙白', 'Ivory'), '#9f6b13'], ocean: [t('深海', 'Deep Sea'), '#087d98'],
    cherry: [t('樱桃红', 'Cherry'), '#d22d43'], citrus: [t('青柠绿', 'Citrus'), '#567a12'], copper: [t('赤铜', 'Copper'), '#af532e'],
    aurora: [t('极光', 'Aurora'), '#8249ce'], graphite: [t('石墨', 'Graphite'), '#3e4857'], cobalt: [t('钴蓝', 'Cobalt'), '#315bf1']
  };
  let cursorTheme = 'xp', cursorPulse = false;
  function cursorShape(kind, theme = cursorTheme) {
    if (theme === 'xp') return cursorShapes[kind];
    const [x,y] = ['default','progress'].includes(kind) ? [2,2] : kind === 'pointer' ? [12,3] : [16,16];
    return [theme + '/' + kind + '.png', x, y];
  }
  function applyCursorTheme() {
    const name = getSetting('cursorTheme', 'xp');
    cursorTheme = Object.hasOwn(cursorThemes, name) ? name : 'xp';
    cursorPulse = !!getSetting('cursorPulse', true);
    screen.dataset.cursorTheme = cursorTheme;
    screen.style.setProperty('--cursor-accent', cursorThemes[cursorTheme][1]);
    for (const kind of Object.keys(cursorShapes)) {
      const [src,x,y] = cursorShape(kind);
      screen.style.setProperty('--cursor-' + kind, kind === 'progress' && cursorTheme === 'xp' ? 'progress' : 'url("assets/cursors/' + src + '") ' + x + ' ' + y + ',' + kind);
    }
    updateCursor(pointerTarget());
  }
  function pulseCursor(target, x, y, button) {
    if (!cursorPulse || motionReduced() || ![0,2].includes(button) ||
        !screen.contains(target) || target?.closest('.xp-native-viewport,.app-ie-viewport,.xpf-ring-test') ||
        isGameTouchTarget(target) || (screen.classList.contains('trackpad') && $('#virtual-cursor').hidden)) return;
    const wave = element('span', 'cursor-wave');
    wave.setAttribute('aria-hidden', 'true');
    wave.style.left = x / desktopScale + 'px'; wave.style.top = y / desktopScale + 'px';
    if (button === 2) wave.classList.add('secondary');
    screen.append(wave);
    wave.onanimationend = () => wave.remove();
    setTimeout(() => wave.remove(), 450);
  }
  document.addEventListener('pointerdown', e => {
    if (['mouse', 'pen'].includes(e.pointerType)) pulseCursor(e.target,e.clientX,e.clientY,e.button);
  }, true);
  screen.addEventListener('click', e => {
    if (e.isTrusted && (e.pointerType === 'touch' || e.sourceCapabilities?.firesTouchEvents) && !e.defaultPrevented) pulseCursor(e.target,e.clientX,e.clientY,0);
  });
  function cursorKind(target){if(drag?.type==='window')return 'move';const side=drag?.type==='resize'?drag.side:target?.closest('.resize-handle')?.className.match(/resize-(nw|ne|sw|se|n|s|e|w)(?:\s|$)/)?.[1];if(side)return side==='n'||side==='s'?'ns-resize':side==='e'||side==='w'?'ew-resize':side==='nw'||side==='se'?'nwse-resize':'nesw-resize';if(cursorTheme!=='xp'&&target?.closest('button:enabled,a[href],[role=button],select'))return 'pointer';return target?.closest('input,textarea,[contenteditable]')?'text':'default';}
  function updateCursor(target) {
    const kind = cursorKind(target), img = $('#virtual-cursor');
    if (img.dataset.kind !== kind || img.dataset.theme !== cursorTheme) {
      const [src,x,y] = cursorShape(kind);
      img.dataset.kind = kind; img.dataset.theme = cursorTheme;
      img.src = 'assets/cursors/' + src;
      img.style.marginLeft = -x + 'px'; img.style.marginTop = -y + 'px';
    }
    screen.dataset.cursor = drag?.type === 'window' ? 'move' : drag?.type === 'resize' ? kind : '';
  }
  document.addEventListener('pointermove',event=>{if(event.isTrusted&&event.pointerType==='mouse'&&window.XP){XP.overlayCursorActive=false;if(getSetting('inputMode','direct')!=='trackpad')$('#virtual-cursor').hidden=true;}if(event.pointerType!=='touch')updateCursor(event.target);});
  document.addEventListener('pointerdown',event=>{if(event.button===0)queueMicrotask(()=>updateCursor(event.target));});
  for(const type of ['pointerup','pointercancel'])document.addEventListener(type,event=>queueMicrotask(()=>updateCursor(document.elementFromPoint(event.clientX,event.clientY))));
  for(const type of ['pointerdown','pointermove','pointerup','pointercancel'])screen.addEventListener(type,event=>{if(event.pointerType==='touch'&&getSetting('inputMode','direct')==='trackpad'&&!event.target.closest?.('.pvz-screen,.mc-screen')){event.stopImmediatePropagation();event.preventDefault();}},{capture:true,passive:false});
  function renderCursor(){const img=$('#virtual-cursor');img.style.left=cursor.x+'px';img.style.top=cursor.y+'px';updateCursor(pointerTarget());}
  function pointerTarget(){return document.elementFromPoint(cursor.x*desktopScale,cursor.y*desktopScale);}
  function mouseRoute(target,button=0){if(isGameTouchTarget(target)||target?.closest('.linux-texture'))return 'dom';if(drag?.menuSizing||target?.closest('.resize-handle')||target?.matches('.xp-window:not(.maximized)')&&target.querySelector('.resize-handle'))return 'dom';return target?.closest('.xp-native-viewport')?'viewport':XP.deviceInfo?.trustedPointer&&button===0&&!target?.closest('.app-ie-viewport')?'native':'dom';}
  function dispatchMouse(type,button=0,target,buttons,route,gestureId=0){
    target=target||pointerTarget();if(!target)return;route=route||mouseRoute(target,button);
    if(route==='viewport'){target.dispatchEvent(new CustomEvent('xp:desktop-pointer',{bubbles:true,cancelable:true,detail:{type:type.replace('pointer',''),x:cursor.x*desktopScale,y:cursor.y*desktopScale,button,buttons:buttons??(type==='pointerdown'?1:0),pointerId:999}}));return;}
    if(route==='native'){if(type==='pointercancel')cancelledNativePointer={target,until:performance.now()+2000};nativeMessage({type:'desktopInput',action:'domPointer',x:cursor.x*desktopScale,y:cursor.y*desktopScale,eventType:type.replace('pointer',''),...(gestureId>0?{gestureId}:{})});return;}
    const values={bubbles:true,cancelable:true,clientX:cursor.x*desktopScale,clientY:cursor.y*desktopScale,button,buttons:buttons??(type==='pointerup'||type==='pointercancel'?0:type==='pointerdown'?(button===2?2:1):0),pointerId:999,pointerType:'mouse',isPrimary:true};target.dispatchEvent(new PointerEvent(type,values));
  }
  function dispatchClick(button=0){if(drag?.menuSizing){finishDesktopDrag(button===2);return;}const target=pointerTarget();if(!target)return;
    if(target.closest('.linux-texture')){lastTap=null;target.dispatchEvent(new CustomEvent('xp:desktop-pointer',{bubbles:true,detail:{type:'click',x:cursor.x*desktopScale,y:cursor.y*desktopScale,button}}));return;}
    if(button===0&&XP.deviceInfo?.trustedPointer&&!isGameTouchTarget(target)&&!target.closest('.app-ie-viewport,.xp-native-viewport')){nativeMessage({type:'desktopInput',action:'domPointer',eventType:'click',x:cursor.x*desktopScale,y:cursor.y*desktopScale});lastTap={target,time:Date.now()};return;}const args={bubbles:true,cancelable:true,clientX:cursor.x*desktopScale,clientY:cursor.y*desktopScale,button};if(button===2){lastTap=null;pulseCursor(target,args.clientX,args.clientY,2);target.dispatchEvent(new MouseEvent('contextmenu',args));return;}if(target.closest('.app-ie-viewport,.xp-native-viewport')){target.dispatchEvent(new CustomEvent('xp:desktop-pointer',{bubbles:true,cancelable:true,detail:{type:'click',x:args.clientX,y:args.clientY,button:0,buttons:0}}));lastTap={target,time:Date.now()};return;}dispatchMouse('pointerdown',0,target);dispatchMouse('pointerup',0,target);target.dispatchEvent(new MouseEvent('click',{...args,detail:1}));if(lastTap&&Date.now()-lastTap.time<500&&lastTap.target===target){target.dispatchEvent(new MouseEvent('dblclick',{...args,detail:2}));lastTap=null;}else lastTap={target,time:Date.now()};if(target.matches('input,textarea,select,[contenteditable]'))target.focus();}
  function trackpadContext(state){if(touchState!==state||state.context||state.cancelled||state.moved)return;state.context=true;dispatchClick(2);}
  function trackpadRelease(state,cancel=false){
    if(!state?.held)return;const target=state.dragTarget,route=state.dragRoute;state.held=false;state.dragTarget=null;state.dragRoute=null;
    try{if(route==='lyrics')XP.music?.endTrackpadLyricsDrag?.();else dispatchMouse(cancel?'pointercancel':'pointerup',0,target,0,route,state.gestureId);}
    finally{
      // Chromium assigns its own mouse pointerId (usually 1), not our DOM id 999.
      // A physical lift must also retire DOM drag/capture owners if a WebView UP is lost.
      if(drag&&(drag.pointerId===999||state.mousePointers.has(drag.pointerId)))finishDesktopDrag(cancel);
      for(const[pointerId,owner]of [...state.mousePointers]){try{owner.releasePointerCapture(pointerId);}catch{}(owner.isConnected?owner:document).dispatchEvent(new PointerEvent('pointercancel',{bubbles:true,pointerId,pointerType:'mouse',button:0,buttons:0,clientX:cursor.x*desktopScale,clientY:cursor.y*desktopScale}));}
      state.mousePointers.clear();renderCursor();
    }
  }
  function beginTrackpadDrag(state){
    if(drag?.menuSizing||touchState!==state||state.two||state.cancelled||state.held||!state.holdTarget?.isConnected)return;
    const target=state.holdTarget;
    if(isLyricsTouchTarget(target)&&XP.music?.beginTrackpadLyricsDrag?.(cursor.x*desktopScale,cursor.y*desktopScale)){
      state.dragTarget=target;state.dragRoute='lyrics';state.held=true;lastTap=null;return;
    }
    state.dragTarget=target;state.dragRoute=mouseRoute(target);state.held=true;lastTap=null;dispatchMouse('pointerdown',0,state.dragTarget,1,state.dragRoute,state.gestureId);renderCursor();
  }
  function clearTrackpad(){if(touchState){clearTimeout(touchState.hold);trackpadRelease(touchState,true);if(touchState.sizingWindow&&drag?.menuSizing)finishDesktopDrag(true);}touchState=null;}
  screen.addEventListener('touchstart',event=>{
    if(getSetting('inputMode','direct')!=='trackpad')return;event.preventDefault();const points=[...event.touches];if(!points.length)return;
    const gestureId=Number(event.trackpadGestureId)||0;
    if(touchState&&(points.length===1||!points.some(p=>p.identifier===touchState.id)||(gestureId>0&&gestureId!==touchState.gestureId)))clearTrackpad();
    if(!touchState){const p=points[0],target=pointerTarget();touchState={id:p.identifier,gestureId,sx:p.clientX,sy:p.clientY,lx:p.clientX,ly:p.clientY,time:Date.now(),moved:false,context:false,two:false,cancelled:false,holdReady:false,holdTarget:target,sizingWindow:drag?.menuSizing?drag.win.id:null,mousePointers:new Map()};if(target){const state=touchState;if(isGameTouchTarget(target)){state.holdReady=true;beginTrackpadDrag(state);}else state.hold=setTimeout(()=>{if(touchState===state&&!state.two&&!state.cancelled)state.holdReady=true;},HOLD_DELAY);}}
    const state=touchState;
    if(points.length>2){clearTimeout(state.hold);trackpadRelease(state,true);state.cancelled=true;}
    else if(points.length===2&&!state.two){clearTimeout(state.hold);trackpadRelease(state,true);state.two=true;state.twoTime=Date.now();state.points=points.map(p=>({id:p.identifier,x:p.clientX,y:p.clientY}));state.scrollY=(points[0].clientY+points[1].clientY)/2;}
  },{passive:false});
  screen.addEventListener('touchmove',event=>{
    if(getSetting('inputMode','direct')!=='trackpad'||!touchState)return;event.preventDefault();const state=touchState,points=[...event.touches];if(!points.length){clearTrackpad();return;}if(state.cancelled)return;
    if(state.two){
      if(points.length!==2)return;
      if(points.some(p=>{const start=state.points.find(s=>s.id===p.identifier);return !start||Math.hypot(p.clientX-start.x,p.clientY-start.y)>MOVE_SLOP;})){state.moved=true;clearTimeout(state.hold);}
      if(!state.moved)return;
      const y=(points[0].clientY+points[1].clientY)/2,delta=(state.scrollY-y)*2;state.scrollY=y;if(!delta)return;
      const target=pointerTarget();if(target?.closest('.xp-native-viewport')){target.dispatchEvent(new CustomEvent('xp:desktop-pointer',{bubbles:true,cancelable:true,detail:{type:'scroll',x:cursor.x*desktopScale,y:cursor.y*desktopScale,deltaY:delta}}));return;}target?.dispatchEvent(new WheelEvent('wheel',{bubbles:true,cancelable:true,deltaY:delta}));let scroll=target;while(scroll&&scroll!==screen){if(scroll.scrollHeight>scroll.clientHeight&&getComputedStyle(scroll).overflowY!=='visible'){scroll.scrollTop+=delta;break;}scroll=scroll.parentElement;}return;
    }
    const p=points.find(p=>p.identifier===state.id);if(!p){clearTrackpad();return;}const dx=p.clientX-state.lx,dy=p.clientY-state.ly;
    if(!state.moved&&Math.hypot(p.clientX-state.sx,p.clientY-state.sy)>MOVE_SLOP){state.moved=true;clearTimeout(state.hold);if(state.holdReady||isLyricsTouchTarget(state.holdTarget)||Date.now()-state.time>=HOLD_DELAY)beginTrackpadDrag(state);}
    const speed=clamp(Number(getSetting('pointerSpeed',1.25))||1.25,.3,4)/desktopScale;const a=fullscreenBounds();cursor.x=clamp(cursor.x+dx*speed,0,a.width-2);cursor.y=clamp(cursor.y+dy*speed,0,a.height-2);state.lx=p.clientX;state.ly=p.clientY;renderCursor();if(state.held&&state.dragRoute==='lyrics')XP.music?.moveTrackpadLyricsDragTo?.(cursor.x*desktopScale,cursor.y*desktopScale);else dispatchMouse('pointermove',0,state.held?state.dragTarget:undefined,state.held?1:0,state.held?state.dragRoute:undefined,state.gestureId);
  },{passive:false});
  screen.addEventListener('touchend',event=>{
    if(getSetting('inputMode','direct')!=='trackpad'||!touchState)return;event.preventDefault();const state=touchState;clearTimeout(state.hold);
    if(state.sizingWindow&&drag?.menuSizing&&event.touches.length===0)finishDesktopDrag(state.two||state.cancelled);
    else if(state.held)trackpadRelease(state,false);
    else if(state.two){if(!state.moved&&!state.cancelled&&!state.context&&Date.now()-state.twoTime<HOLD_DELAY)trackpadContext(state);}
    else if(event.touches.length===0&&!state.moved&&!state.context&&!state.cancelled&&Date.now()-state.time<HOLD_DELAY)dispatchClick(0);
    if(event.touches.length===0)clearTrackpad();
  },{passive:false});
  screen.addEventListener('touchcancel',clearTrackpad);
  window.addEventListener('blur',clearTrackpad);
  document.addEventListener('visibilitychange',()=>{if(document.hidden)clearTrackpad();});
  // Direct touch: two contacts tap at the first contact's target; one contact
  // retains normal clicking, dragging and editing without a long-press menu.
  let directTouch=null,directClickSuppression=null;
  // Pinball needs simultaneous held controls; its play surface owns those contacts.
  const isGameTouchTarget=target=>!!target?.closest?.('.pinball-board,.pinball-controls,.pvz-screen,.mc-screen');
  const ownsDirectTouch=target=>isGameTouchTarget(target)||!!target?.closest?.('.linux-texture');
  function resetDirectTouch(){directTouch=null;directClickSuppression=null;}
  screen.addEventListener('pointerdown',event=>{
    const owned=ownsDirectTouch(event.target)&&(!directTouch||directTouch.owned);
    if(event.pointerType==='touch'&&getSetting('inputMode','direct')==='direct'&&event.isPrimary===false&&!owned){event.preventDefault();event.stopImmediatePropagation();}
  },{capture:true,passive:false});
  screen.addEventListener('touchstart',event=>{
    if(getSetting('inputMode','direct')!=='direct')return;
    const points=[...event.touches];
    if(!directTouch){const p=points[0];if(!p)return;directClickSuppression=null;directTouch={target:event.target,x:p.clientX,y:p.clientY,time:Date.now(),owned:ownsDirectTouch(event.target),two:false,moved:false,cancelled:false};}
    const state=directTouch;
    if(state.owned)return;
    if(points.length>=2){
      event.preventDefault();
      if(!state.two){
        state.two=true;state.points=points.map(p=>({id:p.identifier,x:p.clientX,y:p.clientY}));
        // A second finger takes ownership from an in-progress window/icon drag.
        const activeDrag=drag;finishDesktopDrag(true);
        state.target.dispatchEvent(new PointerEvent('pointercancel',{bubbles:true,pointerId:activeDrag?.pointerId??0,pointerType:'mouse',buttons:0}));
      }
      if(points.length!==2||state.moved)state.cancelled=true;
    }
  },{capture:true,passive:false});
  screen.addEventListener('touchmove',event=>{
    if(!directTouch||directTouch.owned||getSetting('inputMode','direct')!=='direct')return;
    const state=directTouch,points=[...event.touches];
    if(state.two){event.preventDefault();if(points.some(p=>{const start=state.points.find(s=>s.id===p.identifier);return !start||Math.hypot(p.clientX-start.x,p.clientY-start.y)>MOVE_SLOP;}))state.moved=true;}
    else if(points[0]&&Math.hypot(points[0].clientX-state.x,points[0].clientY-state.y)>MOVE_SLOP)state.moved=true;
  },{capture:true,passive:false});
  screen.addEventListener('touchend',event=>{
    if(!directTouch||getSetting('inputMode','direct')!=='direct')return;
    const state=directTouch;
    if(state.owned){if(!event.touches.length)directTouch=null;return;}
    if(state.two){event.preventDefault();directClickSuppression={target:state.target,until:Date.now()+700};}
    if(event.touches.length)return;
    directTouch=null;
    if(state.two&&!state.moved&&!state.cancelled&&Date.now()-state.time<HOLD_DELAY&&state.target.isConnected){pulseCursor(state.target,state.x,state.y,2);state.target.dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,cancelable:true,button:2,clientX:state.x,clientY:state.y}));}
  },{capture:true,passive:false});
  screen.addEventListener('touchcancel',()=>{if(directTouch?.two)directClickSuppression={target:directTouch.target,until:Date.now()+700};directTouch=null;},{capture:true});
  screen.addEventListener('contextmenu',event=>{
    if(getSetting('inputMode','direct')==='direct'&&!event.target.closest('input,textarea,[contenteditable]')&&(event.pointerType==='touch'||event.sourceCapabilities?.firesTouchEvents)){event.preventDefault();event.stopImmediatePropagation();}
  },true);
  document.addEventListener('click',event=>{const pending=directClickSuppression;if(pending&&Date.now()<=pending.until&&(event.target===pending.target||pending.target.contains(event.target))){event.preventDefault();event.stopImmediatePropagation();}directClickSuppression=null;},true);
  // Neither mouse nor either touch mode synthesizes a right-click from holding.
  screen.addEventListener('contextmenu',event=>{
    if((event.pointerType==='touch'||event.sourceCapabilities?.firesTouchEvents)&&getSetting('inputMode','direct')==='trackpad'){event.preventDefault();event.stopImmediatePropagation();}
  },true);
  window.addEventListener('blur',()=>{resetDirectTouch();clearTrackpad();lastTap=null;});

  const XP=window.XP={lang,t,icon,image,element,windows,openWindow,renderDesktop,renderStartMenu,iconPositionKey,getDesktopEntries,activateDesktop,getWindow:id=>windows.get(id),dialog,notify,showTrayPopup,showContextMenu,hideContextMenu,closeStartMenu,getSetting,saveSetting,applySettings,setLanguage,openExternal,openBrowser,browserRequest:requestNative,browserPost,openSystemApp,exportFile,storage,shutdown,handleBack,toggleDesktop,openTaskManager,nativeAvailable:!!window.WinoidNative?.postMessage,get scale(){return desktopScale;},get activeWindow(){return windows.get(activeId);}};
  XP.cursorThemes = cursorThemes;
  XP.cursorShape = cursorShape;
  XP.motionReduced = motionReduced;
  XP.cursorState=function(){const kind=$('#virtual-cursor').dataset.kind||'default',shape=cursorShape(kind);return {theme:cursorTheme,pulse:cursorPulse,x:cursor.x*desktopScale,y:cursor.y*desktopScale,visible:!!getSetting('mouseCursorEnabled',true)&&(getSetting('inputMode','direct')==='trackpad'||!!XP.overlayCursorActive),kind,hotspotX:shape[1],hotspotY:shape[2],scale:desktopScale,width:kind==='default'?24:32,height:kind==='default'?24:32};};
  XP.desktopInput=function(payload){
    if(!payload||typeof payload!=='object')return false;
    if(payload.action==='setting'){
      if(payload.name==='mouseControlMode'){
        const next=payload.operation==='toggle'?(getSetting('inputMode','direct')==='trackpad'?'direct':'trackpad'):(payload.value==='trackpad'?'trackpad':'direct');
        clearTrackpad();lastTap=null;saveSetting('inputMode',next);
      }else if(payload.name==='mouseCursorEnabled')saveSetting('mouseCursorEnabled',payload.operation==='toggle'?!getSetting('mouseCursorEnabled',true):!!payload.value);
      else return false;
      applySettings();syncDesktopInput();return true;
    }
    if(payload.action==='touch'){
      if(getSetting('inputMode','direct')!=='trackpad')return false;
      const type={start:'touchstart',move:'touchmove',end:'touchend',cancel:'touchcancel'}[payload.type];if(!type)return false;
      const contacts=list=>(Array.isArray(list)?list:[]).slice(0,16).map(p=>new Touch({identifier:Number(p.id)||0,target:screen,clientX:Number(p.x)||0,clientY:Number(p.y)||0,pageX:Number(p.x)||0,pageY:Number(p.y)||0,screenX:Number(p.x)||0,screenY:Number(p.y)||0}));
      const gestureId=Number(payload.gestureId)||0;if(type!=='touchstart'&&gestureId>0&&touchState?.gestureId>0&&gestureId!==touchState.gestureId)return false;
      const touches=contacts(payload.points),changed=contacts(payload.changed),event=new TouchEvent(type,{bubbles:true,cancelable:true,touches,targetTouches:touches,changedTouches:changed});Object.defineProperty(event,'trackpadGestureId',{value:gestureId});screen.dispatchEvent(event);return true;
    }
    if(['text','edit','key'].includes(payload.action)){
      const win=apeInputWindow();
      if(payload.apeTarget && win?.id!==payload.apeTarget)return false;
      if(payload.androidKey)payload=XP.ape.normalizeKey(payload);
      const shortcut=payload.key==='Meta'||payload.metaKey||payload.altKey&&['F4','Tab'].includes(payload.key)||payload.ctrlKey&&payload.key==='Escape';
      if(!shortcut && XP.ape?.input(win,payload))return true;
    }
    if(payload.action==='text'||payload.action==='edit'){
      const target=document.activeElement;
      if(!target?.matches('input,textarea,[contenteditable]'))return false;
      target.focus({preventScroll:true});
      if(payload.action==='text')return document.execCommand('insertText',false,String(payload.text||''));
      if(payload.command==='paste')return document.execCommand('insertText',false,String(payload.text||''));
      if(['selectAll','copy','cut'].includes(payload.command))return document.execCommand(payload.command);
      return false;
    }
    if(payload.action==='key'){
      const target=document.activeElement&&document.activeElement!==document.body?document.activeElement:(XP.activeWindow?.body||desktop);
      const type=payload.type==='up'?'keyup':'keydown',args={bubbles:true,cancelable:true,key:String(payload.key||''),code:String(payload.code||''),keyCode:Number(payload.keyCode)||0,which:Number(payload.keyCode)||0,ctrlKey:!!payload.ctrlKey,altKey:!!payload.altKey,shiftKey:!!payload.shiftKey,metaKey:!!payload.metaKey};
      const accepted=target.dispatchEvent(new KeyboardEvent(type,args));
      if(type==='keydown'&&accepted&&!args.ctrlKey&&!args.altKey&&!args.metaKey&&target.matches('input:not([type=range]):not([type=checkbox]):not([type=radio]),textarea')&&!target.readOnly&&!target.disabled){
        const key=args.key,a=target.selectionStart??target.value.length,b=target.selectionEnd??a;
        if(key.length===1||key==='Backspace'||key==='Delete'||key==='Enter'&&target.tagName==='TEXTAREA'){
          const start=key==='Backspace'&&a===b?Math.max(0,a-1):a,end=key==='Delete'&&a===b?Math.min(target.value.length,b+1):b,value=key==='Backspace'||key==='Delete'?'':key==='Enter'?'\n':key;
          const before=new InputEvent('beforeinput',{bubbles:true,cancelable:true,inputType:value?'insertText':key==='Backspace'?'deleteContentBackward':'deleteContentForward',data:value});
          if(target.dispatchEvent(before)){target.setRangeText(value,start,end,'end');target.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:before.inputType,data:value}));}
        }
      }
      return true;
    }
    if(payload.action==='pointer'){
      if(payload.fallback)lastTap=null;
      XP.overlayCursorActive=true;$('#virtual-cursor').hidden=!getSetting('mouseCursorEnabled',true);
      const a=fullscreenBounds();cursor.x=clamp(Number(payload.x)/desktopScale||0,0,a.width-1);cursor.y=clamp(Number(payload.y)/desktopScale||0,0,a.height-1);renderCursor();
      const type=payload.type,button=Number(payload.button)||0;
      if(drag?.menuSizing){
        if(type==='move')updateDrag({clientX:cursor.x*desktopScale,clientY:cursor.y*desktopScale,pointerId:999,pointerType:'mouse',buttons:0});
        else if(type==='click'||type==='context'||type==='up'||type==='cancel')finishDesktopDrag(type==='context'||type==='cancel'||button===2);
        return true;
      }
      if(type==='down')overlayPointer={target:pointerTarget(),x:cursor.x,y:cursor.y,button,moved:false};
      const stream=overlayPointer,target=stream?.target?.isConnected?stream.target:pointerTarget();
      if(stream&&type==='move'&&Math.hypot(cursor.x-stream.x,cursor.y-stream.y)>MOVE_SLOP)stream.moved=true;
      if(target?.closest('.app-ie-viewport,.xp-native-viewport')){
        target.dispatchEvent(new CustomEvent('xp:desktop-pointer',{bubbles:true,cancelable:true,detail:{...payload,x:cursor.x*desktopScale,y:cursor.y*desktopScale}}));
        if(type==='up'||type==='cancel')overlayPointer=null;return true;
      }
      if(type==='click'||type==='context'){dispatchClick(type==='context'?2:button);return true;}
      if(type==='scroll'){target?.dispatchEvent(new WheelEvent('wheel',{bubbles:true,cancelable:true,clientX:cursor.x*desktopScale,clientY:cursor.y*desktopScale,deltaY:Number(payload.deltaY)||0}));return true;}
      if(['down','move','up','cancel'].includes(type)){
        dispatchMouse('pointer'+type,button,target,Number(payload.buttons)||0);
        if(type==='up'&&stream&&!stream.moved&&target===stream.target&&!(XP.deviceInfo?.trustedPointer&&stream.button===0)){
          const args={bubbles:true,cancelable:true,clientX:cursor.x*desktopScale,clientY:cursor.y*desktopScale,button:stream.button};
          target.dispatchEvent(new MouseEvent(stream.button===2?'contextmenu':'click',{...args,detail:1}));
          if(stream.button===0){if(lastTap&&Date.now()-lastTap.time<500&&lastTap.target===target){target.dispatchEvent(new MouseEvent('dblclick',{...args,detail:2}));lastTap=null;}else lastTap={target,time:Date.now()};if(target.matches('input,textarea,select,[contenteditable]'))target.focus();}
        }
        if(type==='up'||type==='cancel')overlayPointer=null;return true;
      }
    }
    return false;
  };
  if(window.WinoidNative){window.WinoidNative.onmessage=event=>{try{const response=JSON.parse(event.data);if(nativeRequests.has(response.requestId)){const pending=nativeRequests.get(response.requestId);nativeRequests.delete(response.requestId);clearTimeout(pending.timer);if(response.ok)pending.resolve(response.data??response);else pending.reject(Object.assign(new Error(response.error||response.message||'Android action failed'),{code:response.error||'native_error',response}));}if(response.type==='getDeviceInfo'&&response.ok)XP.deviceInfo=response.data;if(response.ok&&response.type==='exportFile')notify(t('文件已导出','File Exported'),response.data?.name||'');if(!response.ok&&response.error!=='cancelled'&&!['wirelessDebug','appWindow','appWindowInput','appWindowLayout'].includes(response.type))notify(t('Android 系统','Android System'),response.error||t('无法执行操作','Action unavailable'));}catch{}};nativeMessage({type:'getDeviceInfo',requestId:'startup'});}
  let lastInputState='';
  function apeInputWindow(){
    const win=XP.activeWindow;
    if(win && !win.minimized && !drag?.menuSizing && startMenu.hidden && trayPopup.hidden && contextMenu.hidden && $('#session-overlay').hidden)return win;
  }
  function syncDesktopInput(){
    const active=XP.activeWindow,body=!drag?.menuSizing&&active&&!active.minimized?active.body:null;
    const appSessionId=body?.querySelector('.android-window-app')?.dataset.appSessionId||'';
    const linuxRoot=body?.querySelector('.linux-app'),linuxSessionId=linuxRoot?.dataset.linuxSessionId||'',linuxKind=linuxRoot?.dataset.linuxKind||'';
    const target=linuxSessionId?'linux':appSessionId?'appWindow':body?.querySelector('.app-ie-reference')?'browser':'desktop';
    const state={type:'desktopInput',action:'state',target,appSessionId,linuxSessionId,linuxKind,viewport:{width:innerWidth,height:innerHeight},cursor:XP.cursorState(),mouseControlMode:getSetting('inputMode','direct')==='trackpad'?'trackpad':'touch',mouseCursorEnabled:getSetting('mouseCursorEnabled',true)};
    const apeTarget=XP.ape?.syncInput(apeInputWindow());
    if(apeTarget)state.apeTarget=apeTarget;
    if(state.mouseControlMode==='trackpad' && ['ape-winoid.pal','ape-winoid.pvz'].includes(active?.id) && body){
      const rect=body.querySelector('.ape-frame')?.getBoundingClientRect();
      if(rect)state.gameTouch={left:rect.left,top:rect.top,right:rect.right,bottom:rect.bottom};
    }
    const signature=JSON.stringify(state);if(signature!==lastInputState){lastInputState=signature;if(XP.nativeAvailable)nativeMessage(state);}
  }
  window.addEventListener('xp:input-settings',event=>{const d=event.detail||{};if(['touch','trackpad'].includes(d.mouseControlMode))saveSetting('inputMode',d.mouseControlMode==='trackpad'?'trackpad':'direct');if(typeof d.mouseCursorEnabled==='boolean')saveSetting('mouseCursorEnabled',d.mouseCursorEnabled);applySettings();});
  XP.syncDesktopInput=syncDesktopInput;
  setInterval(syncDesktopInput,80);
  document.documentElement.lang=lang==='en'?'en':'zh-CN';$('#start-button span').textContent=t('开始','start');$('#language-button').textContent=lang==='en'?'EN':'中';$('#start-button').setAttribute('aria-label',t('开始','Start'));startMenu.setAttribute('aria-label',t('开始菜单','Start Menu'));desktop.setAttribute('aria-label',t('桌面','Desktop'));screen.setAttribute('aria-label',t('Windows XP 桌面','Windows XP Desktop'));$('#volume-button').title=t('音量','Volume');
  resizeDesktop();applySettings();renderStartMenu();renderQuickLaunch();updateClock();setInterval(updateClock,1000);
  window.addEventListener('xp:fschange',renderDesktop);
  window.addEventListener('xp:appsready',renderDesktop);
  desktop.addEventListener('keydown',event=>{if(event.ctrlKey&&event.key.toLowerCase()==='v'){event.preventDefault();XP.pasteFiles?.('desktop');}});
  document.addEventListener('DOMContentLoaded',()=>{if(!getSetting('welcomed',false)){saveSetting('welcomed',true);setTimeout(()=>notify(XP.win12?.active?t('欢迎使用 Windows 12 主题','Welcome to the Windows 12 theme'):t('欢迎使用 Windows XP','Welcome to Windows XP'),t('双击桌面图标打开应用。双指轻点打开右键菜单；点击托盘鼠标切换触控板模式。','Double-click desktop icons to open apps. Tap with two fingers to right-click; use the tray mouse icon for trackpad mode.')),900);}});
})();
