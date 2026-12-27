/* Persistent desktop shortcuts and start-menu drag gestures. */
(() => {
  'use strict';
  const XP = window.XP, E = XP.element, t = XP.t;
  const MIME = 'application/x-winoid-shortcut', suppressed = new WeakMap();
  const icons = ['file','computer','documents','folder','pictures','media','anwindmusic','ie','notepad','paint','calculator','cmd','network','settings','control','help','user','minesweeper','recycle'];
  const baseIcon = XP.fileIcon, baseOpen = XP.openFile;
  const fail = error => XP.dialog({ title:t('操作未完成','Action incomplete'), message:String(error.message || error), icon:'warning' });
  const run = fn => Promise.resolve().then(fn).catch(fail);
  const overrides = () => XP.getSetting('desktopEntrySettings', {});
  const refresh = () => XP.renderDesktop();
  const nameOf = entry => typeof entry.label === 'function' ? entry.label() : entry.label;
  function readShortcut(node) { if (node?.mime !== MIME) return null; try { const data = JSON.parse(node.content || XP.fs.read(node.id)); return data.version === 1 && ['xp','android','wireless','system'].includes(data.kind) ? data : null; } catch { return null; } }
  function launch(target) {
    if (target.kind === 'wireless' || target.kind === 'android') return run(() => XP.appWindows.open(target));
    if (target.kind === 'system') return run(() => XP.browserRequest('systemAction', {action:target.app}));
    return XP.launch(target.app, target.args);
  }
  XP.fileIcon = node => readShortcut(node)?.icon || overrides()[node?.id]?.icon || baseIcon(node);
  XP.openFile = node => { if (typeof node === 'string') node = XP.fs.get(node); const shortcut = readShortcut(node); return shortcut ? launch({...shortcut,label:XP.fs.displayName(node).replace(/\.lnk$/i,'')}) : baseOpen(node); };
  function catalog() {
    const rows = [
      ['iexplore','ie','LinBrowser','LinBrowser'],['explorer','documents','资源管理器','Windows Explorer'],['notepad','notepad','记事本','Notepad'],['wordpad','notepad','写字板','WordPad'],['paint','paint','画图','Paint'],['calculator','calculator','计算器','Calculator'],['video','media','视频播放器','Video Player'],['music','anwindmusic','AnWind 音乐','AnWind Music'],['image','pictures','图片查看器','Image Viewer'],['cmd','cmd','命令提示符','Command Prompt'],['control','control','控制面板','Control Panel'],['display','display','显示属性','Display Properties'],['defaults','settings','设置程序访问和默认值','Set Program Access and Defaults'],['network','network','连接到','Connect To'],['printing','computer','打印机和传真','Printers and Faxes'],['help','help','帮助和支持','Help and Support'],['search','search','搜索','Search'],['run','run','运行…','Run…'],['winver','info','关于 Windows','About Windows']
    ].map(([app,icon,zh,en]) => ({kind:'xp',app,icon,label:t(zh,en)}));
    for (const [args,icon,zh,en] of [['documents','documents','我的文档','My Documents'],['pictures','pictures','图片收藏','My Pictures'],['music','music','我的音乐','My Music'],['computer','computer','我的电脑','My Computer']]) rows.push({kind:'xp',app:'explorer',args,icon,label:t(zh,en)});
    for (const item of XP.extraPrograms || []) { const label = typeof item.label === 'function' ? item.label() : item.label; if (!rows.some(row => row.app === item.app)) rows.push({kind:'xp',app:item.app,icon:item.icon || 'file',label}); }
    return rows;
  }
  function setPosition(id, position) {
    const key = XP.iconPositionKey(), positions = XP.getSetting(key, {});
    positions[id] = position;
    XP.saveSetting(key, positions);
  }
  function create(target, position) {
    const label = String(target.label || target.app || target.packageName).trim();
    let name = label.replace(/[\\/:*?"<>|\u0000-\u001f]/g,'_').replace(/[. ]+$/,'').slice(0,130) || t('快捷方式','Shortcut');
    const base = name; let n = 2; while (XP.fs.list('desktop').some(item => item.name.toLowerCase() === (name+'.lnk').toLowerCase())) name = base+' ('+n+++')';
    const {kind='xp',app,args,packageName,activityName,icon='file'} = target;
    const node = XP.fs.create('desktop', name+'.lnk', JSON.stringify({version:1,kind,app,args,packageName,activityName,icon}), MIME);
    if (position) setPosition(node.id, position);
    refresh(); return node;
  }
  function appKey(target) {
    if (!target?.app || (target.kind && target.kind !== 'xp')) return null;
    // Start uses direct commands for these Explorer destinations.
    if (['network','recycle'].includes(target.app) && !target.args) return JSON.stringify(['explorer',target.app]);
    return JSON.stringify([target.app,target.args]);
  }
  function sendToDesktop(target, position) {
    const key = appKey(target);
    const existing = key && XP.getDesktopEntries().find(entry =>
      appKey(entry.file ? readShortcut(entry.file) : entry) === key);
    if (!existing) return create(target, position);
    if (position) {
      setPosition(existing.id, position);
      refresh();
    }
  }
  function button(parent,label,action) { const b=E('button','xp-button',label); b.type='button'; b.onclick=()=>run(action); parent.append(b); return b; }
  function field(parent,label,value='',type='text') { const wrap=E('label','shortcut-field'), input=E('input','xp-input'); input.type=type; input.value=value; input.setAttribute('aria-label',label); wrap.append(E('span','',label),input); parent.append(wrap); return input; }
  function frame(id,title,width=540,height=440) { const old=XP.getWindow(id); if(old){old.focus();return null;} const root=E('div','shortcut-editor xp-app'), body=E('div','shortcut-body'), actions=E('div','shortcut-actions'),status=E('div','app-status'); root.append(body,actions,status); const win=XP.openWindow({id,title,icon:'file',width,height,minWidth:310,minHeight:240,content:root}); return {win,root,body,actions,status}; }
  function iconPicker(parent,initial,onChange) {
    const group=E('div','shortcut-icon-picker'); group.setAttribute('aria-label',t('选择图标','Choose icon')); parent.append(group);
    const preview=XP.image(initial); preview.className='shortcut-preview'; parent.append(preview);
    const select=value=>{preview.src=XP.icon(value);onChange(value);};
    for(const icon of icons){const b=E('button','xp-button');b.type='button';b.title=icon;b.setAttribute('aria-label',t('图标：','Icon: ')+icon);b.append(XP.image(icon));b.onclick=()=>select(icon);group.append(b);}
    const custom=field(parent,t('自定义图标图片','Custom icon image'),'','file');custom.accept='image/png,image/jpeg,image/webp';
    custom.onchange=()=>run(async()=>{const file=custom.files?.[0];if(!file)return;if(file.size>2*1024*1024)throw new Error(t('请选择小于 2 MB 的图标图片。','Choose an icon image smaller than 2 MB.'));const url=URL.createObjectURL(file);try{const img=new Image();img.src=url;await img.decode();const canvas=document.createElement('canvas');canvas.width=canvas.height=64;const ctx=canvas.getContext('2d');const scale=Math.min(64/img.width,64/img.height);ctx.drawImage(img,(64-img.width*scale)/2,(64-img.height*scale)/2,img.width*scale,img.height*scale);select(canvas.toDataURL('image/png'));}finally{URL.revokeObjectURL(url);}});
  }
  function createDialog(position) {
    const ui=frame('create-shortcut',t('创建快捷方式','Create Shortcut'),570,510);if(!ui)return;
    const source=E('select','xp-input');source.setAttribute('aria-label',t('快捷方式来源','Shortcut source')); for(const [value,label] of [['xp',t('XP 桌面应用','XP desktop apps')],['system',t('手机系统应用','Phone system apps')],['android',t('安卓应用','Android apps')]]){const o=E('option','',label);o.value=value;source.append(o);}ui.body.append(source);
    const search=field(ui.body,t('搜索应用','Search apps'));
    const list=E('div','shortcut-app-list');list.setAttribute('role','listbox');ui.body.append(list);
    const name=field(ui.body,t('快捷方式名称','Shortcut name'));let selected=null,rows=[],generation=0;
    function paint(){list.replaceChildren();for(const row of rows.filter(row=>row.label.toLowerCase().includes(search.value.toLowerCase()))){const b=E('button','shortcut-app-row'+(row===selected?' selected':''));b.type='button';b.setAttribute('role','option');b.setAttribute('aria-selected',String(row===selected));b.append(XP.image(row.icon||'file'),E('span','',row.label));b.onclick=()=>{selected=row;name.value=row.label;paint();};list.append(b);}if(!list.children.length)list.append(E('p','',t('没有匹配的应用。','No matching apps.')));}
    async function load(){const turn=++generation;selected=null;name.value='';rows=[];list.replaceChildren();ui.status.textContent=t('正在读取应用…','Loading apps…');try{if(source.value==='xp')rows=catalog();else if(source.value==='system')rows=['contacts','dialer','sms','camera','gallery','recorder','calendar','alarm','maps','email'].map(app=>{const known=catalog().find(row=>row.app===app);return {kind:'system',app,label:known?.label||app,icon:known?.icon||'settings'};});else{let offset=0;do{const result=await XP.browserRequest('androidApps',{action:'list',offset,limit:100});if(turn!==generation||!ui.win.el.isConnected)return;rows.push(...(result.apps||[]).map(item=>({...item,kind:'wireless',icon:item.icon||'file',label:item.label||item.packageName})));offset=result.nextOffset;}while(offset!=null&&rows.length<2000);}if(turn!==generation)return;paint();ui.status.textContent=t('选择应用并输入快捷方式名称。','Select an app and enter a shortcut name.');}catch(error){if(turn===generation){ui.status.textContent=String(error.message||error);list.replaceChildren(E('p','',t('安卓应用列表需要在 Android 应用内读取。','Android app lists are available inside the Android app.')));}}}
    source.onchange=()=>run(load);search.oninput=paint;
    button(ui.actions,t('创建','Create'),()=>{if(!selected||!name.value.trim())throw new Error(t('请选择应用并输入名称。','Select an app and enter a name.'));create({...selected,label:name.value.trim()},position);ui.win.close();});button(ui.actions,t('取消','Cancel'),()=>ui.win.close());run(load);
  }
  function edit(entry) {
    const ui=frame('edit-desktop-icon-'+entry.id,t('编辑图标','Edit Icon'),520,480);if(!ui)return;
    const shortcut=readShortcut(entry.file),name=field(ui.body,t('名称','Name'),nameOf(entry));let chosen=entry.icon;
    iconPicker(ui.body,chosen,value=>chosen=value);
    button(ui.actions,t('保存','Save'),()=>{if(!name.value.trim())throw new Error(t('请输入名称。','Enter a name.'));const settings=overrides();settings[entry.id]={...settings[entry.id],label:name.value.trim(),icon:chosen};if(entry.file){const filename=shortcut?name.value.trim()+'.lnk':name.value.trim();XP.fs.rename(entry.id,filename);if(shortcut)XP.fs.write(entry.id,JSON.stringify({...shortcut,icon:chosen}),MIME);}XP.saveSetting('desktopEntrySettings',settings);refresh();ui.win.close();});button(ui.actions,t('取消','Cancel'),()=>ui.win.close());
  }
  function move(entry) {
    const ui=frame('move-desktop-icon-'+entry.id,t('移动图标','Move Icon'),390,285);if(!ui)return;const pos=XP.getSetting(XP.iconPositionKey(),{})[entry.id]||{x:9,y:8};const x=field(ui.body,t('桌面横坐标','Desktop X'),pos.x,'number'),y=field(ui.body,t('桌面纵坐标','Desktop Y'),pos.y,'number');
    button(ui.actions,t('移动','Move'),()=>{if(!Number.isFinite(x.valueAsNumber)||!Number.isFinite(y.valueAsNumber))throw new Error(t('请输入有效坐标。','Enter valid coordinates.'));setPosition(entry.id,{x:Math.max(0,x.valueAsNumber),y:Math.max(0,y.valueAsNumber)});refresh();ui.win.close();});button(ui.actions,t('取消','Cancel'),()=>ui.win.close());ui.body.append(E('p','',t('也可以直接拖动桌面图标改变位置。','You can also drag desktop icons to move them.')));
  }
  function remove(entry) {XP.dialog({title:t('删除桌面图标','Delete Desktop Icon'),message:entry.file?t('将此桌面项目放入回收站？','Move this desktop item to the Recycle Bin?'):t('从桌面移除此快捷方式？应用仍可从开始菜单打开。','Remove this shortcut from the desktop? The app remains available in Start.'),buttons:[{label:t('删除','Delete'),onClick:()=>run(()=>{if(entry.file)XP.fs.remove(entry.id);else{const settings=overrides();settings[entry.id]={...settings[entry.id],hidden:true};XP.saveSetting('desktopEntrySettings',settings);}refresh();})},{label:t('取消','Cancel')}]});}
  function context(entry,event) {
    const shortcut=readShortcut(entry.file);const items=[{label:t('打开','Open'),icon:entry.icon,action:()=>XP.activateDesktop(entry)},{label:t('移动…','Move…'),action:()=>move(entry)},{label:t('编辑图标和名称…','Edit Icon and Name…'),action:()=>edit(entry)},{label:t('删除','Delete'),action:()=>remove(entry)}];
    if(entry.file)items.push({separator:true},{label:t('剪切','Cut'),action:()=>XP.copyFiles([entry.id],true)},{label:t('复制','Copy'),action:()=>XP.copyFiles([entry.id],false)});
    if(entry.id==='recycle')items.push({label:t('打开回收站','Open Recycle Bin'),action:()=>XP.launch('explorer','recycle')});
    items.push({separator:true},{label:t('属性','Properties'),action:()=>XP.dialog({title:t('属性','Properties'),message:nameOf(entry)+'\n'+(shortcut? t('快捷方式 → ','Shortcut → ')+(shortcut.packageName||shortcut.app):entry.file?XP.fs.path(entry.id):t('XP 桌面应用 → ','XP desktop app → ')+entry.app)+'\n'+t('图标和名称可以通过右键菜单编辑。','Edit the icon and name from the context menu.'),height:225})});XP.showContextMenu(event.clientX,event.clientY,items);
  }
  let gesture=null;
  function bindStartItem(node,meta) {
    const match=meta.app?meta:catalog().find(item=>item.label===meta.label);if(!match)return;
    const target={kind:'xp',...match,...meta};node.style.touchAction='none';node.dataset.shortcutApp=target.app;
    node.addEventListener('contextmenu',event=>{event.preventDefault();event.stopPropagation();XP.showContextMenu(event.clientX,event.clientY,[{label:t('发送到桌面快捷方式','Send to Desktop'),action:()=>run(()=>sendToDesktop(target))}]);});
    node.addEventListener('pointerdown',event=>{if(event.button!==0)return;cancelGesture();const state={node,target,pointerId:event.pointerId,x:event.clientX,y:event.clientY,active:false,lastX:event.clientX,lastY:event.clientY};gesture=state;try{node.setPointerCapture(event.pointerId);}catch{}state.timer=setTimeout(()=>{if(gesture!==state)return;state.active=true;suppressed.set(node,Date.now()+1000);state.ghost=E('div','shortcut-drag-ghost');state.ghost.append(XP.image(target.icon),E('span','',target.label));document.body.append(state.ghost);positionGhost(state);},450);});
  }
  function positionGhost(state){if(state.ghost)Object.assign(state.ghost.style,{left:state.lastX+12+'px',top:state.lastY+12+'px'});}
  function cancelGesture(){if(!gesture)return;clearTimeout(gesture.timer);gesture.ghost?.remove();gesture=null;}
  document.addEventListener('pointermove',event=>{const state=gesture;if(!state||event.pointerId!==state.pointerId)return;state.lastX=event.clientX;state.lastY=event.clientY;if(!state.active&&Math.hypot(event.clientX-state.x,event.clientY-state.y)>12){cancelGesture();return;}if(state.active){event.preventDefault();positionGhost(state);}} ,{passive:false});
  document.addEventListener('pointerup',event=>{const state=gesture;if(!state||event.pointerId!==state.pointerId)return;if(state.active){event.preventDefault();suppressed.set(state.node,Date.now()+1000);const hit=document.elementFromPoint(event.clientX,event.clientY);if(hit?.closest('#desktop')){run(()=>sendToDesktop(state.target,{x:event.clientX/XP.scale-35,y:event.clientY/XP.scale-20}));XP.closeStartMenu();}}cancelGesture();},true);
  document.addEventListener('pointercancel',cancelGesture);window.addEventListener('blur',cancelGesture);document.addEventListener('keydown',event=>{if(event.key==='Escape')cancelGesture();});
  function decorateEntries(entries) {
    const settings = overrides(), links = new Map();
    const visible = entries.filter(entry => !settings[entry.id]?.hidden).map(entry => {
      const custom = settings[entry.id], shortcut = readShortcut(entry.file);
      const label = custom?.label || (shortcut ? XP.fs.displayName(entry.file).replace(/\.lnk$/i,'') : nameOf(entry));
      if (shortcut) links.set(label, appKey(shortcut));
      return {...entry, icon:custom?.icon || shortcut?.icon || entry.icon, label:() => label};
    });
    // Keep saved files and named aliases. Only omit an identical built-in icon.
    return visible.filter(entry => entry.file || links.get(entry.label()) !== appKey(entry));
  }
  XP.shortcuts={create,createDialog,context,edit,move,catalog,read:readShortcut,bindStartItem,consumeStartClick:node=>(suppressed.get(node)||0)>Date.now(),decorateEntries};
  XP.renderStartMenu();refresh();
})();
