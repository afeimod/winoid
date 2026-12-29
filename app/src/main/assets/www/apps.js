/* winoid built-in applications. All files and commands stay in this local XP experience. */
(function () {
  'use strict';
  const XP = window.XP = window.XP || {};
  const tr = (zh, en) => XP.t ? XP.t(zh, en) : (XP.lang === 'en' ? en : zh);
  const icon = name => XP.icon ? XP.icon(name) : 'assets/icons/' + name + '.png';
  const uid = prefix => prefix + '-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 7);
  const state = new Map();
  const el = (tag, cls, text) => {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined) n.textContent = text;
    return n;
  };
  function image(name, cls) {
    const n = el('img', cls || 'app-icon'); n.src = icon(name); n.alt = '';
    if (/^[a-z0-9-]+$/i.test(name)) { n.dataset.shellIcon = name; n.dataset.iconSrc = n.getAttribute('src'); }
    n.addEventListener('error', () => { if (!n.dataset.fallback) { n.dataset.fallback = '1'; n.src = icon('folder'); } });
    return n;
  }
  function button(text, action, cls) {
    const n = el('button', 'xp-button ' + (cls || ''), text); n.type = 'button';
    if (text) { n.title = text; n.setAttribute('aria-label', text); }
    if (action) n.addEventListener('click', action); return n;
  }
  function labeledIcon(name, text, action, cls) {
    const n = button('', action, cls); n.title = text; n.setAttribute('aria-label', text); n.append(image(name), el('span', '', text)); return n;
  }
  function input(value, cls) { const n = el('input', 'xp-input ' + (cls || '')); n.value = value || ''; return n; }
  function app(cls) { return el('div', 'xp-app ' + (cls || '')); }
  function status(text) { return el('div', 'app-status', text); }
  function notify(title, message) { if (XP.notify) XP.notify(title, message); else messageBox(title, message); }
  function openWindow(options) {
    if (!XP.openWindow) throw new Error('XP.openWindow must be loaded before apps.js');
    return XP.openWindow(options);
  }
  function messageBox(title, message, options) {
    options = options || {};
    const text = String(message), lines = text.split('\n').reduce((count, line) => count + Math.max(1, Math.ceil(line.length / (XP.lang === 'en' ? 58 : 28))), 0);
    const box = app('app-dialog app-message-dialog');
    const row = el('div', 'app-dialog-message'); row.append(image(options.icon || 'info', 'app-dialog-icon'), el('p', '', text)); box.append(row);
    const actions = el('div', 'app-dialog-actions'); box.append(actions);
    const win = openWindow({ id: uid('message'), title, icon: options.icon || 'info', width: 450, height: Math.min(460, Math.max(190, 130 + lines * 19)), minWidth: 280, minHeight: 170, resizable: false, modal: true, content: box });
    (options.buttons || [{ label: tr('确定', 'OK') }]).forEach(b => actions.append(button(b.label, () => { win.close(); if (b.onClick) b.onClick(); })));
    setTimeout(() => actions.querySelector('button')?.focus(), 30); return win;
  }
  function choice(title, message, choices) {
    return new Promise(resolve => {
      let finished = false;
      const box = app('app-dialog');
      const row = el('div', 'app-dialog-message'); row.append(image('warning', 'app-dialog-icon'), el('p', '', message)); box.append(row);
      const actions = el('div', 'app-dialog-actions'); box.append(actions);
      const finish = value => { if (finished) return; finished = true; win.close(); resolve(value); };
      const win = openWindow({ id: uid('choice'), title, icon: 'warning', width: 420, height: 202, minWidth: 300, minHeight: 170, resizable: false, modal: true, content: box, onClose: () => { if (!finished) { finished = true; resolve(null); } } });
      choices.forEach(c => actions.append(button(c.label, () => finish(c.value))));
      setTimeout(() => { const b = actions.querySelector('button'); if (b) b.focus(); }, 40);
    });
  }
  function askText(title, label, initial, validate) {
    return new Promise(resolve => {
      let done = false;
      const box = app('app-dialog'); box.append(el('label', 'app-field-label', label));
      const field = input(initial); box.append(field);
      const error = el('div', 'app-inline-error'); box.append(error);
      const actions = el('div', 'app-dialog-actions'); box.append(actions);
      const finish = value => { if (done) return; done = true; win.close(); resolve(value); };
      const submit = () => { const value = field.value.trim(); const problem = validate ? validate(value) : (!value ? tr('请输入名称。', 'Enter a name.') : ''); if (problem) { error.textContent = problem; return; } finish(value); };
      const win = openWindow({ id: uid('input'), title, icon: 'folder', width: 390, height: 208, resizable: false, modal: true, content: box, onClose: () => { if (!done) { done = true; resolve(null); } } });
      actions.append(button(tr('确定', 'OK'), submit), button(tr('取消', 'Cancel'), () => finish(null)));
      field.addEventListener('keydown', e => { if (e.key === 'Enter') submit(); if (e.key === 'Escape') finish(null); });
      setTimeout(() => { field.focus(); field.select(); }, 40);
    });
  }
  function menu(items, anchor, event) {
    if (event) event.preventDefault();
    const rect = anchor ? anchor.getBoundingClientRect() : null;
    const x = event ? event.clientX : rect.left, y = event ? event.clientY : rect.bottom;
    if (XP.showContextMenu) XP.showContextMenu(x, y, items);
  }
  function menuIcon(def) {
    if (def.icon) return def.icon;
    const label = String(def.label || '').toLocaleLowerCase();
    if (/file|文件/.test(label)) return 'folder';
    if (/edit|编辑/.test(label)) return 'notepad';
    if (/view|查看|视图/.test(label)) return 'display';
    if (/insert|插入/.test(label)) return 'file';
    if (/format|格式/.test(label)) return 'txt';
    if (/image|图像|图片/.test(label)) return 'pictures';
    if (/game|游戏/.test(label)) return 'minesweeper';
    if (/help|帮助/.test(label)) return 'help';
    if (/search|搜索/.test(label)) return 'search';
    if (/favorites|收藏/.test(label)) return 'favorites';
    if (/tools|工具/.test(label)) return 'settings';
    return 'settings';
  }
  function menubar(definitions) {
    const bar = el('div', 'app-menubar');
    definitions.forEach(def => {
      const b = button('', () => menu(typeof def.items === 'function' ? def.items() : def.items, b), 'app-menu-button');
      b.append(image(menuIcon(def), 'app-menu-icon'), el('span', 'app-menu-label', def.label), el('span', 'app-menu-arrow', '▾'));
      b.title = def.label; b.setAttribute('aria-label', def.label); bar.append(b);
    }); return bar;
  }
  function safeStorageRead(key, fallback) { try { const value = localStorage.getItem(key); return value === null ? fallback : JSON.parse(value); } catch (_) { return fallback; } }
  function setting(key, fallback) { return XP.getSetting ? XP.getSetting(key, fallback) : safeStorageRead('winoid.setting.' + key, fallback); }
  function saveSetting(key, value) { if (XP.saveSetting) XP.saveSetting(key, value); else localStorage.setItem('winoid.setting.' + key, JSON.stringify(value)); }
  const welcomeZh = '欢迎使用 winoid！\n\n这是运行在 Android 上的本地 Windows XP 风格桌面。您可以浏览文件、记笔记、画图、计算和玩扫雷。\n\n这里的文件保存在本应用的本地存储中，重新打开仍然存在。清除应用数据会删除这些文件，请及时使用“导出”保留重要内容。\n\n本环境并非原版 Windows，不会运行 Windows EXE 程序。Android 版本的网址直接显示在 XP 桌面的 LinBrowser 窗口内；浏览器预览仅通过 HTTPS 链接交给外部浏览器。网页使用 Android WebView，不提供 Internet Explorer 或 ActiveX 兼容性。\n\n小提示：\n• 双击图标打开应用或文件。\n• 在文件空白处右键，可以新建文件夹。\n• 使用“控制面板”切换中英文、壁纸和输入方式。\n• 扫雷中右键单击或双指轻点可插旗；第一步不会踩雷。\n\n祝您使用愉快！';
  const welcomeEn = 'Welcome to winoid!\n\nThis is a local Windows XP-inspired desktop running on Android. Browse files, take notes, paint, calculate, and play Minesweeper.\n\nYour virtual files are saved in this app’s local storage. Clearing app data removes them; export important documents for safekeeping.\n\nThis environment is not the original Windows and cannot run Windows EXE applications. On Android, websites appear directly inside the XP desktop LinBrowser window; browser preview hands HTTPS links to your external browser. Websites use Android WebView, without Internet Explorer or ActiveX compatibility.\n\nTips:\n• Double-click an icon to open an app or file.\n• Right-click an empty folder area to create a folder.\n• Use Control Panel to change language, wallpaper, or input mode.\n• Right-click or tap with two fingers on a Minesweeper square to flag it. The first move is safe.\n\nEnjoy your stay!';
  const FS_KEY = 'winoid.fs.v1';
  const protectedIds = new Set(['root', 'documents', 'pictures', 'music', 'desktop']);
  const builtinNames = {
    root: ['本地磁盘 (C:)', 'Local Disk (C:)'], '__phone__': ['手机主存储 (D:)', 'Phone Storage (D:)'], documents: ['我的文档', 'My Documents'], pictures: ['图片', 'Pictures'], music: ['我的音乐', 'My Music'], desktop: ['桌面', 'Desktop'], '__computer__': ['我的电脑', 'My Computer'], '__network__': ['网上邻居', 'My Network Places'], '__recycle__': ['回收站', 'Recycle Bin']
  };
  function seedFS() {
    const now = Date.now();
    const nodes = [{ id: 'root', parent: null, name: 'C:', type: 'folder' }, { id: 'documents', parent: 'root', name: 'Documents', type: 'folder' }, { id: 'pictures', parent: 'documents', name: 'Pictures', type: 'folder' }, { id: 'music', parent: 'documents', name: 'Music', type: 'folder' }, { id: 'desktop', parent: 'root', name: 'Desktop', type: 'folder' }, { id: 'welcome', parent: 'documents', name: '欢迎使用.txt', nameEn: 'Welcome.txt', type: 'file', mime: 'text/plain', content: welcomeZh, contentEn: welcomeEn }, { id: 'readme', parent: 'desktop', name: '使用说明.txt', nameEn: 'Read me.txt', type: 'file', mime: 'text/plain', content: welcomeZh, contentEn: welcomeEn }];
    nodes.forEach(n => { n.created = now; n.modified = now; }); return { version: 1, nodes };
  }
  let fsData = safeStorageRead(FS_KEY, null);
  if (!fsData || fsData.version !== 1 || !Array.isArray(fsData.nodes) || !fsData.nodes.some(n => n.id === 'root' && n.type === 'folder')) fsData = seedFS();
  function persistFS() {
    try { localStorage.setItem(FS_KEY, JSON.stringify(fsData)); } catch (_) { throw new Error(tr('本地存储空间不足，文件未保存。请导出并清理一些文件后重试。', 'Local storage is full. The file was not saved. Export and remove some files, then try again.')); }
    window.dispatchEvent(new CustomEvent('xp:fschange'));
  }
  function transactFS(mutator) {
    const previous = JSON.stringify(fsData);
    try { const result = mutator(); persistFS(); return result; } catch (e) { fsData = JSON.parse(previous); throw e; }
  }
  function rawNode(id) { return fsData.nodes.find(n => n.id === id) || null; }
  function cloneNode(n) { return n ? JSON.parse(JSON.stringify(n)) : null; }
  function isTrashed(n) {
    const seen = new Set();
    while (n) { if (n.deleted) return true; if (seen.has(n.id)) return true; seen.add(n.id); n = rawNode(n.parent); } return false;
  }
  function validateName(name, parent, except) {
    if (!name || !name.trim() || name === '.' || name === '..' || /[\\/:*?"<>|\u0000-\u001f]/.test(name) || /[. ]$/.test(name)) return tr('名称不能为空，也不能包含 \\ / : * ? " < > | 或以句点、空格结尾。', 'A name cannot be empty, contain \\ / : * ? " < > |, or end in a dot or space.');
    if (name.length > 180) return tr('名称不能超过 180 个字符。', 'Names may contain up to 180 characters.');
    if (fsData.nodes.some(n => n.parent === parent && !n.deleted && n.id !== except && n.name.toLowerCase() === name.toLowerCase())) return tr('此位置已经存在同名文件或文件夹。', 'A file or folder with this name already exists here.');
    return '';
  }
  function requireFolder(id) { const n = rawNode(id); if (!n || n.type !== 'folder' || isTrashed(n)) throw new Error(tr('找不到目标文件夹。', 'The destination folder could not be found.')); return n; }
  const fs = XP.fs = {
    get: id => cloneNode(rawNode(id)),
    all: () => fsData.nodes.map(cloneNode),
    recentFiles: () => fsData.nodes.filter(n => n.type === 'file' && !isTrashed(n))
      .sort((a, b) => b.modified - a.modified).map(({id,name,type,mime,modified}) => ({id,name,type,mime,modified})),
    list(id, options) { return fsData.nodes.filter(n => n.parent === id && ((options && options.includeDeleted) || !isTrashed(n))).map(cloneNode); },
    trash: () => fsData.nodes.filter(n => n.deleted).map(cloneNode),
    displayName(n) { if (typeof n === 'string') { if (builtinNames[n]) return tr.apply(null, builtinNames[n]); n = rawNode(n); } if (!n) return ''; if (builtinNames[n.id]) return tr.apply(null, builtinNames[n.id]); return XP.lang === 'en' && n.nameEn ? n.nameEn : n.name; },
    read(id) { const n = rawNode(id); if (!n || n.type !== 'file' || isTrashed(n)) throw new Error(tr('文件不存在。', 'File not found.')); return XP.lang === 'en' && n.contentEn ? n.contentEn : (n.content || ''); },
    write(id, content, mime) { return transactFS(() => { const n = rawNode(id); if (!n || n.type !== 'file' || isTrashed(n)) throw new Error(tr('文件不存在。', 'File not found.')); n.content = String(content); delete n.contentEn; if (mime) n.mime = mime; n.modified = Date.now(); return cloneNode(n); }); },
    create(parent, name, content, mime) { return transactFS(() => { requireFolder(parent); const error = validateName(name, parent); if (error) throw new Error(error); const n = { id: uid('file'), parent, name, type: 'file', content: content || '', mime: mime || 'text/plain', created: Date.now(), modified: Date.now() }; fsData.nodes.push(n); return cloneNode(n); }); },
    mkdir(parent, name) { return transactFS(() => { requireFolder(parent); const error = validateName(name, parent); if (error) throw new Error(error); const n = { id: uid('folder'), parent, name, type: 'folder', created: Date.now(), modified: Date.now() }; fsData.nodes.push(n); return cloneNode(n); }); },
    rename(id, name) { return transactFS(() => { const n = rawNode(id); if (!n || isTrashed(n)) throw new Error(tr('项目不存在。', 'Item not found.')); if (protectedIds.has(id)) throw new Error(tr('不能重命名系统文件夹。', 'System folders cannot be renamed.')); const error = validateName(name, n.parent, id); if (error) throw new Error(error); n.name = name; delete n.nameEn; n.modified = Date.now(); return cloneNode(n); }); },
    remove(id) { return transactFS(() => { const n = rawNode(id); if (!n || isTrashed(n)) throw new Error(tr('项目不存在。', 'Item not found.')); if (protectedIds.has(id)) throw new Error(tr('不能删除系统文件夹。', 'System folders cannot be deleted.')); n.deleted = true; n.deletedAt = Date.now(); n.originalParent = n.parent; return cloneNode(n); }); },
    move(id, parent) { return transactFS(() => {
      const n = rawNode(id); requireFolder(parent);
      if (!n || isTrashed(n)) throw new Error(tr('项目不存在。', 'Item not found.'));
      if (protectedIds.has(id)) throw new Error(tr('不能移动系统文件夹。', 'System folders cannot be moved.'));
      let ancestor = rawNode(parent); while (ancestor) { if (ancestor.id === id) throw new Error(tr('不能将文件夹移入自身或其子文件夹。', 'A folder cannot be moved into itself or one of its subfolders.')); ancestor = rawNode(ancestor.parent); }
      if (n.parent === parent) return cloneNode(n);
      const problem = validateName(n.name, parent, id); if (problem) throw new Error(problem);
      n.parent = parent; n.modified = Date.now(); return cloneNode(n);
    }); },
    copy(id, parent) { return transactFS(() => {
      const source = rawNode(id); requireFolder(parent);
      if (!source || isTrashed(source)) throw new Error(tr('项目不存在。', 'Item not found.'));
      if (id === 'root') throw new Error(tr('不能复制整个本地磁盘。', 'The entire local disk cannot be copied.'));
      let ancestor = rawNode(parent); while (ancestor) { if (ancestor.id === id) throw new Error(tr('不能将文件夹复制到自身或其子文件夹。', 'A folder cannot be copied into itself or one of its subfolders.')); ancestor = rawNode(ancestor.parent); }
      let name = source.name; let number = 1;
      const dot = source.type === 'file' ? source.name.lastIndexOf('.') : -1;
      const base = dot > 0 ? source.name.slice(0, dot) : source.name, extension = dot > 0 ? source.name.slice(dot) : '';
      while (validateName(name, parent)) { name = base.slice(0, 145) + tr(' - 副本', ' - Copy') + (number > 1 ? ' (' + number + ')' : '') + extension; number++; if (number > 10000) throw new Error(tr('无法生成可用的副本名称。', 'A copy name could not be generated.')); }
      const original = fsData.nodes.slice();
      function duplicate(node, targetParent, targetName) { const copy = cloneNode(node); copy.id = uid(node.type); copy.parent = targetParent; copy.name = targetName; copy.created = copy.modified = Date.now(); delete copy.nameEn; delete copy.deleted; delete copy.originalParent; delete copy.deletedAt; fsData.nodes.push(copy); original.filter(child => child.parent === node.id && !isTrashed(child)).forEach(child => duplicate(child, copy.id, child.name)); return copy; }
      return cloneNode(duplicate(source, parent, name));
    }); },
    restore(id) { return transactFS(() => { const n = rawNode(id); if (!n || !n.deleted) throw new Error(tr('项目不在回收站中。', 'The item is not in the Recycle Bin.')); let parent = rawNode(n.originalParent); if (!parent || isTrashed(parent)) parent = rawNode('documents'); let name = n.name; let i = 2; while (validateName(name, parent.id, n.id)) name = n.name + ' (' + i++ + ')'; n.name = name; n.parent = parent.id; delete n.deleted; delete n.deletedAt; delete n.originalParent; return cloneNode(n); }); },
    purge(id) { return transactFS(() => { if (id && !rawNode(id)?.deleted) throw new Error(tr('只能永久删除回收站中的项目。', 'Only recycled items can be permanently deleted.')); const ids = new Set(id ? [id] : fsData.nodes.filter(n => n.deleted).map(n => n.id)); let changed = true; while (changed) { changed = false; fsData.nodes.forEach(n => { if (ids.has(n.parent) && !ids.has(n.id)) { ids.add(n.id); changed = true; } }); } fsData.nodes = fsData.nodes.filter(n => !ids.has(n.id)); }); },
    path(id) { const parts = [], seen = new Set(); let n = rawNode(id); while (n && n.id !== 'root' && !seen.has(n.id)) { seen.add(n.id); parts.unshift(n.name); n = rawNode(n.parent); } return 'C:\\' + parts.join('\\'); },
    resolve(path, cwd) {
      if (!path || path === '.') return fs.get(cwd || 'root');
      let source = String(path).trim().replace(/\//g, '\\').replace(/^"|"$/g, '');
      const aliases = { 'c:': 'root', 'c:\\': 'root', 'documents': 'documents', 'my documents': 'documents', '我的文档': 'documents', 'pictures': 'pictures', '图片收藏': 'pictures', '图片': 'pictures', 'music': 'music', '我的音乐': 'music', 'desktop': 'desktop', '桌面': 'desktop' };
      if (aliases[source.toLowerCase()]) return fs.get(aliases[source.toLowerCase()]);
      let n = rawNode(cwd || 'root');
      if (/^c:/i.test(source) || source[0] === '\\') { n = rawNode('root'); source = source.replace(/^c:/i, '').replace(/^\\+/, ''); }
      const parts = source.split('\\').filter(Boolean);
      for (const part of parts) { if (part === '.') continue; if (part === '..') { n = rawNode(n.parent) || n; continue; } const lower = part.toLowerCase(); n = fsData.nodes.find(v => v.parent === n.id && !isTrashed(v) && [v.name, v.nameEn, fs.displayName(v)].some(s => s && s.toLowerCase() === lower)); if (!n) return null; }
      return cloneNode(n);
    },
    subscribe(fn) { window.addEventListener('xp:fschange', fn); return () => window.removeEventListener('xp:fschange', fn); }
  };
  try { if (!localStorage.getItem(FS_KEY)) persistFS(); } catch (_) { /* The first write reports a useful error when saving. */ }
  XP.fileClipboard = { ids: [], cut: false };
  XP.copyFiles = function (ids, cut) {
    const unique = Array.from(new Set(Array.isArray(ids) ? ids : [ids]));
    const valid = unique.filter(id => { const node = rawNode(id); return node && !isTrashed(node) && id !== 'root' && (!cut || !protectedIds.has(id)); });
    XP.fileClipboard = { ids: valid.filter(id => { let n = rawNode(id); while (n && n.parent) { if (valid.includes(n.parent)) return false; n = rawNode(n.parent); } return true; }), cut: !!cut };
    window.dispatchEvent(new CustomEvent('xp:clipboardchange')); return XP.fileClipboard.ids.length;
  };
  XP.pasteFiles = function (parent) {
    requireFolder(parent); const clipboard = XP.fileClipboard, result = [], failed = [];
    clipboard.ids.forEach(id => { try { result.push(clipboard.cut ? fs.move(id, parent) : fs.copy(id, parent)); } catch (e) { failed.push({ id, message: e.message }); } });
    if (clipboard.cut) clipboard.ids = failed.map(item => item.id);
    window.dispatchEvent(new CustomEvent('xp:clipboardchange'));
    if (failed.length) handleError(new Error(failed.map(item => (fs.get(item.id)?.name || item.id) + ': ' + item.message).join('\n')));
    return result;
  };
  XP.newFolder = async function (parent) {
    parent = parent || 'desktop'; requireFolder(parent);
    const name = await askText(tr('新建文件夹', 'New Folder'), tr('名称：', 'Name:'), tr('新建文件夹', 'New Folder'), value => validateName(value, parent));
    return name ? attempt(() => fs.mkdir(parent, name)) : null;
  };
  XP.newTextFile = async function (parent) {
    parent = parent || 'desktop'; requireFolder(parent);
    const name = await askText(tr('新建文本文档', 'New Text Document'), tr('文件名：', 'File name:'), tr('新建文本文档.txt', 'New Text Document.txt'), value => validateName(value, parent));
    return name ? attempt(() => fs.create(parent, name, '', 'text/plain')) : null;
  };
  XP.importFiles = function (parent) {
    parent = parent || 'documents'; requireFolder(parent);
    const picker = el('input'); picker.type = 'file'; picker.multiple = true; picker.accept = 'text/*,image/*,audio/*,video/*,application/octet-stream,application/json,.ape,.html,.htm,.txt,.lrc,.py,.md,.json,.csv,.mp4,.webm,.mov,.mkv';
    picker.addEventListener('change', async () => {
      const files = Array.from(picker.files || []); let imported = 0;
      for (const file of files) {
        if (/\.ape$/i.test(file.name) && (file.size > 3 * 1024 * 1024 || await file.slice(0,4).text()==='APE2')) { await XP.ape.installFile(file); continue; }
        if (file.size > 3 * 1024 * 1024) { handleError(new Error(file.name + '\n' + tr('文件超过 3 MB 的虚拟文件导入上限。音频可以在音乐播放器直接打开。', 'This exceeds the 3 MB virtual file import limit. Audio can be opened directly in Music Player.'))); continue; }
        const mediaMime = inferMime(file.name, file.type), textFile = /\.ape$/i.test(file.name) || isTextFile({ name: file.name, mime: mediaMime });
        if (!textFile && !/^(image|audio|video)\//.test(mediaMime)) { handleError(new Error(file.name + '\n' + tr('支持文本、图像、音频和视频文件。不能运行 EXE 程序。', 'Text, image, audio, and video files are supported. EXE programs cannot run.'))); continue; }
        let name = file.name;
        if (validateName(name, parent)) { name = await askText(tr('导入文件', 'Import File'), tr('此名称不可用，请输入新名称：', 'This name is unavailable. Enter a new name:'), name, value => validateName(value, parent)); if (!name) continue; }
        try { const content = await new Promise((resolve, reject) => { const reader = new FileReader(); reader.onload = () => resolve(textFile ? String(reader.result) : String(reader.result).replace(/^data:[^;,]*/, 'data:' + mediaMime)); reader.onerror = () => reject(new Error(tr('无法读取文件。', 'The file could not be read.'))); if (textFile) reader.readAsText(file, 'UTF-8'); else reader.readAsDataURL(file); }); fs.create(parent, name, content, textFile ? 'text/plain' : mediaMime); imported++; } catch (e) { handleError(e); }
      }
      if (imported) notify(tr('导入文件', 'Import Files'), tr('已导入 ', 'Imported ') + imported + tr(' 个文件。', ' file(s).'));
    }); picker.click(); return picker;
  };
  function inferMime(name, declared) {
    const mime = String(declared || '').toLowerCase().split(';')[0].trim();
    const ext = String(name || '').toLowerCase().split('.').pop();
    if (ext === 'ape') return 'application/x-winoid-ape';
    const textByExt = { txt:'text/plain',lrc:'text/plain',py:'text/x-python',pyw:'text/x-python',log:'text/plain',md:'text/markdown',markdown:'text/markdown',json:'application/json',csv:'text/csv',tsv:'text/tab-separated-values',xml:'application/xml',html:'text/html',htm:'text/html',css:'text/css',js:'text/javascript',mjs:'text/javascript',cjs:'text/javascript',yaml:'text/yaml',yml:'text/yaml',ini:'text/plain',cfg:'text/plain',conf:'text/plain',srt:'text/plain',vtt:'text/vtt' };
    if (textByExt[ext]) return textByExt[ext];
    if (mime && !['application/octet-stream','binary/octet-stream','application/unknown'].includes(mime)) return mime;
    const byExt = { jpg:'image/jpeg',jpeg:'image/jpeg',png:'image/png',gif:'image/gif',webp:'image/webp',bmp:'image/bmp',heic:'image/heic',heif:'image/heif',avif:'image/avif',svg:'image/svg+xml',ico:'image/x-icon',mp3:'audio/mpeg',m4a:'audio/mp4',aac:'audio/aac',flac:'audio/flac',wav:'audio/wav',ogg:'audio/ogg',opus:'audio/ogg',wma:'audio/x-ms-wma',mp4:'video/mp4',m4v:'video/x-m4v',mov:'video/quicktime',mkv:'video/x-matroska',webm:'video/webm',avi:'video/x-msvideo',mpeg:'video/mpeg',mpg:'video/mpeg','3gp':'video/3gpp',ts:'video/mp2t',pdf:'application/pdf' };
    return byExt[ext] || mime || 'application/octet-stream';
  }
  function fileKind(n) {
    if (!n) return 'file';
    if (n.type === 'folder' || n.kind === 'directory' || n.target) return 'directory';
    if (/\.ape$/i.test(n.name)) return 'ape';
    if (isTextFile(n)) return 'text';
    const mime = inferMime(n.name, n.mime);
    if (mime.startsWith('image/')) return 'image';
    if (mime.startsWith('audio/')) return 'audio';
    if (mime.startsWith('video/')) return 'video';
    return mime === 'application/pdf' ? 'document' : 'file';
  }
  function fileIcon(n) {
    const special = XP.fileTypeIcon?.(n); if (special) return special;
    const kind = fileKind(n);
    if (kind === 'ape') return 'apeshop';
    if (kind === 'directory') return n.id === 'pictures' ? 'pictures' : n.id === 'music' ? 'music' : n.id === 'documents' ? 'documents' : 'folder';
    return ({ image:'pictures',audio:'anwindmusic',video:'media',text:'notepad',document:'txt' })[kind] || 'file';
  }
  Object.assign(XP, { fileMime: inferMime, fileKind, fileIcon, isTextFile });
  function handleError(e) { messageBox(tr('操作无法完成', 'The operation could not be completed'), e.message || String(e), { icon: 'error' }); }
  function attempt(fn) { try { return fn(); } catch (e) { handleError(e); return null; } }
  function download(content, name, mime) {
    const blob = content instanceof Blob ? content : new Blob([content], { type: mime || 'text/plain;charset=utf-8' });
    if (XP.exportFile) {
      Promise.resolve(XP.exportFile(blob, name)).catch(e => { if (e && (e.message === 'cancelled' || e === 'cancelled')) return; handleError(e || new Error(tr('导出未完成。', 'Export did not complete.'))); });
      return;
    }
    const url = URL.createObjectURL(blob), a = el('a'); a.href = url; a.download = name; document.body.append(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(url), 30000);
  }
  function dataURLBlob(url) {
    const parts = String(url).split(','); if (parts.length !== 2 || !/^data:[^,]*;base64$/i.test(parts[0])) throw new Error(tr('文件数据无效。', 'The file data is invalid.'));
    const binary = atob(parts[1]), bytes = new Uint8Array(binary.length); for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return new Blob([bytes], { type: parts[0].slice(5).split(';')[0] });
  }
  function exportNode(node) { const content = fs.read(node.id); if (!/^text\//.test(node.mime || '') && /^data:[^,]*;base64,/i.test(content)) download(dataURLBlob(content), node.name, node.mime); else download(content, node.name, node.mime); }
  function openFile(node) {
    if (typeof node === 'string') node = fs.get(node);
    if (!node) return; if (XP.shortcuts?.read(node)) return XP.openFile(node); if (node.type === 'folder') return explorer(node.id);
    node = Object.assign({},node,{mime:inferMime(node.name,node.mime)});
    if (fileKind(node) === 'ape') return XP.ape.install(fs.read(node.id),node.name);
    if (XP.ape?.handles(node.name)) return XP.ape.view(node.name, fs.read(node.id), {root:node.parent});
    if (/\.exe$/i.test(node.name)) { messageBox(tr('无法运行程序', 'Cannot Run Program'), tr('本环境是 Android XP 本地体验，不能运行 Windows 原版 EXE 程序。', 'This is the Android XP local experience and cannot run original Windows EXE programs.'), { icon: 'warning' }); return; }
    if(XP.wordpad&&(node.mime==='text/html'||/\.html?$/i.test(node.name)))return XP.launch('wordpad',{fileId:node.id});
    if (node.mime.startsWith('image/')) return XP.image?.open ? XP.image.open({fileId:node.id,name:node.name,mime:node.mime}) : pictureViewer(node);
    if (node.mime.startsWith('audio/')) return XP.music?.open ? XP.music.open({source:'virtual',fileId:node.id,name:node.name,mime:node.mime}) : mediaPlayer(node);
    if (node.mime.startsWith('video/')) return XP.media?.open ? XP.media.open({source:'virtual',fileId:node.id,name:node.name,mime:node.mime}) : localMediaViewer(node);
    if (isTextFile(node)) return notepad({ fileId: node.id });
    const choices=[];
    if (node.mime.startsWith('application/pdf')) choices.push({label:tr('文档查看器','Document Viewer'),icon:'txt',action:()=>XP.documentViewer?.open({fileId:node.id,name:node.name,mime:node.mime})});
    if (node.mime.startsWith('application/')) choices.push({label:tr('文本查看器','Text Viewer'),icon:'notepad',action:()=>notepad({fileId:node.id,forceReadOnly:true})});
    choices.push({label:tr('资源管理器属性','Explorer Properties'),icon:'settings',action:()=>messageBox(tr('文件类型','File Type'),node.name+'\n'+node.mime)});
    choices.push({label:tr('导出副本…','Export a Copy…'),icon:'file',action:()=>attempt(()=>exportNode(node))});
    messageBox(tr('打开方式','Open With'),node.name+'\n'+node.mime,{icon:'file',buttons:choices.map(c=>({label:c.label,onClick:c.action})).concat([{label:tr('取消','Cancel')}])});
  }
  XP.openFile = openFile;
  function filePicker(options) {
    return new Promise(resolve => {
      let folder = options.folder || 'documents', selected = null, done = false;
      if (!fs.get(folder) || fs.get(folder).type !== 'folder') folder = 'documents';
      const box = app('app-file-picker');
      const top = el('div', 'app-picker-top'); const location = el('select', 'xp-input');
      ['root', 'documents', 'pictures', 'music', 'desktop'].forEach(id => { const opt = el('option', '', fs.displayName(id)); opt.value = id; location.append(opt); });
      const up = labeledIcon('folder', tr('上一级', 'Up'), () => { const n = fs.get(folder); if (n && n.parent) { folder = n.parent; render(); } }, 'app-toolbar-button'); top.append(el('span', '', tr('位置：', 'Look in:')), location, up); box.append(top);
      const grid = el('div', 'app-picker-grid'); box.append(grid);
      const previews = XP.filePreviews?.createScope(grid);
      const bottom = el('div', 'app-picker-bottom'); const name = input(options.name || ''), type = el('div', 'app-picker-type', options.save ? tr('文件类型：文本文件 / 所有文件', 'File type: Text documents / All files') : tr('选择要打开的本地文件。', 'Choose a local file to open.'));
      bottom.append(el('label', '', tr('文件名：', 'File name:')), name, type); box.append(bottom);
      const actions = el('div', 'app-dialog-actions'); box.append(actions);
      const finish = result => { if (done) return; done = true; win.close(); resolve(result); };
      const submit = async () => {
        if (!options.save) { const target = selected ? fs.get(selected) : fs.resolve(name.value, folder); if (!target) { error.textContent = tr('请选择一个文件。', 'Select a file.'); return; } if (target.type === 'folder') { folder = target.id; render(); return; } finish(target); return; }
        let filename = name.value.trim(); if (options.extension && filename && !/\.[^\.]+$/.test(filename)) filename += options.extension;
        if (!filename) { error.textContent = tr('请输入文件名。', 'Enter a file name.'); return; }
        const existing = fs.list(folder).find(n => n.name.toLowerCase() === filename.toLowerCase());
        const problem = validateName(filename, folder, existing && existing.id); if (problem) { error.textContent = problem; return; }
        if (existing) { if (existing.type === 'folder') { folder = existing.id; render(); return; } const answer = await choice(tr('确认另存为', 'Confirm Save As'), tr('文件已经存在，要替换它吗？', 'This file already exists. Replace it?'), [{ label: tr('是', 'Yes'), value: true }, { label: tr('否', 'No'), value: false }]); if (!answer) return; }
        finish({ parent: folder, name: filename, existingId: existing && existing.id });
      };
      actions.append(button(options.save ? tr('保存', 'Save') : tr('打开', 'Open'), submit), button(tr('取消', 'Cancel'), () => finish(null)));
      const error = el('div', 'app-inline-error'); box.append(error);
      const win = openWindow({ id: uid('file-picker'), title: options.save ? tr('另存为', 'Save As') : tr('打开', 'Open'), icon: 'folder', width: 510, height: 400, minWidth: 370, minHeight: 310, modal: true, content: box, onClose: () => { previews?.dispose(); if (!done) { done = true; resolve(null); } } });
      function render() {
        selected = null; previews?.reset(); grid.replaceChildren(); error.textContent = '';
        if (!Array.from(location.options).some(o => o.value === folder)) { const opt = el('option', '', fs.path(folder)); opt.value = folder; location.append(opt); } location.value = folder;
        const children = fs.list(folder).sort((a, b) => (a.type === 'folder' ? 0 : 1) - (b.type === 'folder' ? 0 : 1) || fs.displayName(a).localeCompare(fs.displayName(b)));
        children.forEach(n => { const item = button('', () => { selected = n.id; grid.querySelectorAll('.selected').forEach(e => e.classList.remove('selected')); item.classList.add('selected'); name.value = n.name; }, 'app-picker-file'); item.append(image(fileIcon(n)), el('span', '', fs.displayName(n))); previews?.attach(item.querySelector('img'), { ...n, fileId: n.id }); item.addEventListener('dblclick', () => { if (n.type === 'folder') { folder = n.id; render(); } else if (!options.save) finish(n); else { selected = n.id; name.value = n.name; submit(); } }); grid.append(item); });
        if (!children.length) grid.append(el('div', 'app-empty', tr('此文件夹为空。', 'This folder is empty.')));
        up.disabled = folder === 'root';
      }
      location.addEventListener('change', () => { folder = location.value; render(); });
      name.addEventListener('input', () => { selected = null; }); name.addEventListener('keydown', e => { if (e.key === 'Enter') submit(); }); render(); setTimeout(() => name.focus(), 30);
    });
  }
  const phoneDevice = { session: null, root: null, locations: new Map(), connected: false };
  const isPhoneLocation = value => value === '__phone__' || String(value).startsWith('__phone__:');
  function storageErrorText(error) {
    const code = error && (error.code || error.message) || String(error);
    const messages = {
      not_connected: ['尚未授权手机目录，请选择要浏览的文件夹。', 'No phone folder is connected. Choose a folder to browse.'],
      stale_session: ['手机存储连接已更改，请返回 D: 盘并刷新。', 'The storage connection changed. Return to D: and refresh.'],
      invalid_id: ['此项目已失效，请刷新目录。', 'This item is no longer available. Refresh the folder.'],
      not_directory: ['此项目不是文件夹。', 'This item is not a folder.'],
      is_directory: ['请选择要打开的文件。', 'Choose a file to open.'],
      file_too_large: ['此文件超过内置预览的 16 MB 上限。目录浏览不受影响。', 'This file exceeds the 16 MB built-in preview limit. You can still browse the folder.'],
      unsupported: ['手机存储需要 Android 安装版本，浏览器预览不能读取手机目录。', 'Phone storage requires the Android installation. Browser preview cannot read phone folders.'],
      timeout: ['读取手机目录超时，请稍后刷新重试。', 'Reading phone storage timed out. Refresh and try again.'],
      bridge_unavailable: ['无法连接 Android 存储服务，请重新打开应用后重试。', 'Cannot reach the Android storage service. Reopen the app and try again.'],
      native_unavailable: ['手机存储需要 Android 安装版本，浏览器预览不能读取手机目录。', 'Phone storage requires the Android installation. Browser preview cannot read phone folders.'],
      storage_unavailable: ['当前无法访问手机存储。请在 Android 安装版本中授权可访问的目录。', 'Phone storage is unavailable. Use the Android installation to authorize an accessible folder.'],
      picker_busy: ['系统目录选择器正在使用中，请完成或取消当前选择。', 'The system folder picker is already open. Complete or cancel that selection first.'],
      storage_busy: ['手机存储正在处理另一项操作，请稍后重试。', 'Phone storage is processing another operation. Try again shortly.'],
      storage_limit: ['已达到本次连接的项目数量上限，请重新连接目录。', 'The current connection reached its item limit. Reconnect the folder.'],
      invalid_request: ['手机存储请求无效，请刷新后重试。', 'The storage request was invalid. Refresh and try again.'],
      cancelled: ['已取消选择，原有授权保持不变。', 'Selection cancelled. Any existing connection is unchanged.']
    };
    return messages[code] ? tr.apply(null, messages[code]) : tr('无法读取手机存储。请检查目录授权后重试。', 'Unable to read phone storage. Check the folder permission and try again.');
  }
  async function storageCall(method, args) {
    if (!XP.storage || typeof XP.storage[method] !== 'function') { const error = new Error('storage_unavailable'); error.code = 'storage_unavailable'; throw error; }
    return XP.storage[method](args);
  }
  function rememberStorageStatus(result) {
    if (!result || !result.connected || !result.session || !result.root) { phoneDevice.connected = false; phoneDevice.session = null; phoneDevice.root = null; phoneDevice.locations.clear(); return; }
    if (phoneDevice.session !== result.session) phoneDevice.locations.clear();
    phoneDevice.connected = true; phoneDevice.session = result.session; phoneDevice.root = result.root;
    phoneDevice.locations.set('__phone__', { entry: result.root, parent: '__computer__', path: 'D:\\', session: result.session });
  }
  function phoneLocation(entry, parent) {
    const key = '__phone__:' + encodeURIComponent(entry.id), previous = phoneDevice.locations.get(parent);
    phoneDevice.locations.set(key, { entry, parent, path: (previous ? previous.path.replace(/\\?$/, '\\') : 'D:\\') + entry.name + '\\', session: phoneDevice.session }); return key;
  }
  async function readPhoneFile(node) {
    const maxBytes = 16777216;
    const result = await storageCall('read', { session: node.phoneSession, id: node.phoneEntry.id, maxBytes });
    if (!result || result.session !== node.phoneSession || result.encoding !== 'base64' || typeof result.base64 !== 'string') { const error = new Error('stale_session'); error.code = 'stale_session'; throw error; }
    const binary = atob(result.base64), bytes = new Uint8Array(binary.length); for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    const mime = result.entry?.mime || node.mime || 'application/octet-stream';
    return { result, bytes, mime, blob: new Blob([bytes], { type: mime }) };
  }
  async function readPhoneApe(node,progress) {
    const chunks=[];
    let offset=0,total;
    do {
      const part=await storageCall('read',{session:node.phoneSession,id:node.phoneEntry.id,apeOffset:offset,maxBytes:1024*1024});
      if(part?.session!==node.phoneSession || part.encoding!=='base64')throw Error('stale_session');
      const binary=atob(part.base64),chunk=new Uint8Array(binary.length);
      for(let i=0;i<binary.length;i++)chunk[i]=binary.charCodeAt(i);
      offset+=chunk.length;
      if(!chunk.length)throw Error('Invalid APE file');
      if(part.totalBytes!=null){
        total??=part.totalBytes;
        if(!Number.isSafeInteger(total)||offset>total||total!==part.totalBytes)throw Error('Invalid APE file');
      }else if(!part.more)total??=offset;
      chunks.push(new Blob([chunk]));
      progress(offset,total);
    }while(total==null||offset<total);
    return new Blob(chunks);
  }
  function isTextFile(node) { const mime=inferMime(node?.name,node?.mime); return mime.startsWith('text/') || ['application/json','application/xml','application/xhtml+xml','application/javascript','application/x-javascript','application/x-python'].includes(mime); }
  function decodeText(bytes) { const encoding = bytes[0] === 255 && bytes[1] === 254 ? 'utf-16le' : bytes[0] === 254 && bytes[1] === 255 ? 'utf-16be' : 'utf-8'; return { text: new TextDecoder(encoding).decode(bytes), encoding: encoding.toUpperCase() }; }
  async function copyPhoneToC(node, loaded) {
    try {
      const data = loaded || await readPhoneFile(node);
      if (data.bytes.length > 3 * 1024 * 1024) { messageBox(tr('复制到本地磁盘', 'Copy to Local Disk'), tr('虚拟 C: 盘的单个导入文件上限为 3 MB。此文件可以在 D: 盘中预览或使用导出保存副本。', 'The virtual C: drive has a 3 MB per-file import limit. Preview this file on D: or export a copy.')); return null; }
      const target = await filePicker({ save: true, folder: data.mime.startsWith('image/') ? 'pictures' : data.mime.startsWith('audio/') ? 'music' : 'documents', name: node.name }); if (!target) return null;
      const text = fileKind(node) === 'ape' || isTextFile(node), content = text ? decodeText(data.bytes).text : 'data:' + data.mime + ';base64,' + data.result.base64;
      const copied = target.existingId ? fs.write(target.existingId, content, text ? 'text/plain' : data.mime) : fs.create(target.parent, target.name, content, text ? 'text/plain' : data.mime);
      notify(tr('复制文件', 'Copy File'), tr('已复制到 ', 'Copied to ') + fs.path(copied.id)); return copied;
    } catch (error) { if (error.code === 'cancelled' || error.message === 'cancelled') return null; if (error.code) messageBox(tr('手机存储', 'Phone Storage'), storageErrorText(error), { icon: 'warning' }); else handleError(error); return null; }
  }
  function openPhoneFile(node) {
    const mime=inferMime(node.name,node.mime); node=Object.assign({},node,{mime});
    if (fileKind(node) === 'ape') return XP.ape.installFile(progress=>readPhoneApe(node,progress),node.name);
    if (XP.ape?.handles(node.name)) {
      return readPhoneFile(node).then(({bytes,result}) => {
        const text = decodeText(bytes).text;
        return XP.ape.view(node.name, text, {session:node.phoneSession,root:result.parentId || node.phoneEntry.parentId});
      }).catch(handleError);
    }
    if(!node._desktopPreview&&!mime.startsWith('image/')&&!mime.startsWith('audio/')&&!mime.startsWith('video/')&&!isTextFile(node))return messageBox(tr('打开方式','Open With'),node.name+'\\n'+mime,{icon:'file',buttons:[{label:tr('尝试桌面只读预览','Try Desktop Read-only Preview'),onClick:()=>openPhoneFile(Object.assign({},node,{_desktopPreview:true}))},{label:tr('复制到 C: 盘…','Copy to C: Drive…'),onClick:()=>copyPhoneToC(node)},{label:tr('取消','Cancel')}]});
    if(mime.startsWith('image/')&&XP.image?.open)return XP.image.open({source:'storage',session:node.phoneSession,entryId:node.phoneEntry.id,name:node.name,mime,size:node.phoneEntry.size});
    if(mime.startsWith('audio/')&&XP.music?.open)return XP.music.open({source:'storage',session:node.phoneSession,entryId:node.phoneEntry.id,name:node.name,mime,size:node.phoneEntry.size});
    if(mime.startsWith('video/')&&XP.media?.open)return XP.media.open({source:'storage',session:node.phoneSession,entryId:node.phoneEntry.id,name:node.name,mime,size:node.phoneEntry.size});
    if (isTextFile(node) && XP.documentViewer?.openStorage) return XP.documentViewer.openStorage({session:node.phoneSession,entryId:node.phoneEntry.id,name:node.name,mime,size:node.phoneEntry.size});
    const id = 'phone-file-' + node.phoneSession + '-' + node.phoneEntry.id;
    if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    let closed = false, objectURL = null, loaded = null;
    const box = app('app-phone-file'), toolbar = el('div', 'app-toolbar'), content = el('div', 'app-phone-preview'), bar = status(tr('正在读取手机文件…', 'Reading phone file…'));
    const copy = labeledIcon('documents', tr('复制到 C: 盘', 'Copy to C: Drive'), () => copyPhoneToC(node, loaded), 'app-toolbar-button');
    copy.disabled = true;
    const exportButton = labeledIcon('file', tr('导出副本', 'Export Copy'), () => { if (loaded) download(loaded.blob, node.name, loaded.mime); }, 'app-toolbar-button'); exportButton.disabled = true;
    toolbar.append(copy, exportButton); content.append(el('div', 'app-empty', tr('正在读取…', 'Reading…'))); box.append(toolbar, el('div', 'app-phone-readonly', tr('手机文件 · 只读。编辑前请先复制到 C: 盘。', 'Phone file · Read only. Copy to C: before editing.')), content, bar);
    const dispose = () => { closed = true; content.querySelectorAll('audio,video').forEach(media => { media.pause(); media.removeAttribute('src'); media.load(); }); if (objectURL) URL.revokeObjectURL(objectURL); state.delete(id); };
    const win = openWindow({ id, title: node.name + ' - ' + tr('手机文件预览', 'Phone File Preview'), icon: fileIcon(node), width: 690, height: 480, minWidth: 350, minHeight: 260, content: box, onClose: dispose }); state.set(id, { win, dispose });
    readPhoneFile(node).then(data => {
      if (closed) return; loaded = data; content.replaceChildren(); copy.disabled = false; exportButton.disabled = false;
      if (isTextFile(node)) { content.classList.add('app-phone-text'); const decoded = decodeText(data.bytes), editor = el('textarea', 'app-notepad-editor'); editor.readOnly = true; editor.value = decoded.text; editor.setAttribute('aria-label', tr('手机文件内容（只读）', 'Phone file contents (read only)')); content.append(editor); bar.textContent = decoded.encoding + '  |  ' + decoded.text.length + tr(' 个字符 · 只读', ' characters · Read only'); }
      else if (data.mime.startsWith('image/')) { objectURL = URL.createObjectURL(data.blob); const picture = el('img', 'app-phone-picture'); picture.src = objectURL; picture.alt = node.name; picture.addEventListener('error', () => { bar.textContent = tr('当前设备无法显示此图像。', 'This device cannot display this image.'); }); content.append(picture); bar.textContent = node.name + '  |  ' + data.bytes.length + tr(' 字节 · 只读', ' bytes · Read only'); }
      else if (/^(audio|video)\//.test(data.mime)) { objectURL = URL.createObjectURL(data.blob); const media = el(data.mime.startsWith('video/') ? 'video' : 'audio', 'app-phone-media'); media.controls = true; media.preload = 'metadata'; media.src = objectURL; media.addEventListener('error', () => { bar.textContent = tr('当前设备不支持此媒体格式。', 'This device does not support this media format.'); }); content.append(media); bar.textContent = tr('使用播放器控件开始播放 · 只读', 'Use the player controls to begin playback · Read only'); }
      else { content.append(image('file', 'app-settings-large-icon'), el('h3', '', node.name), el('p', '', tr('此文件类型没有内置预览器。可以复制到 C: 盘或导出副本。此环境不能运行 Windows EXE 或安装 Android APK。', 'There is no built-in preview for this file type. Copy it to C: or export a copy. This environment cannot run Windows EXE files or install Android APK files.'))); bar.textContent = data.mime + '  |  ' + data.bytes.length + tr(' 字节 · 只读', ' bytes · Read only'); }
    }).catch(error => { if (closed) return; content.replaceChildren(el('div', 'app-storage-error', storageErrorText(error))); copy.disabled = true; bar.textContent = tr('文件未能读取。', 'The file could not be read.'); });
    return win;
  }
  XP.openPhoneStorage = () => explorer('__phone__');
  XP.openPhoneStorageEntry = (session, entry) => { if(!session||!entry?.id||entry.kind==='directory')return; return openPhoneFile({type:'file',name:entry.name,mime:inferMime(entry.name,entry.mime),phoneSession:session,phoneEntry:entry}); };
  function explorer(initial) {
    const id = 'explorer';
    if (state.has(id)) { const previous = state.get(id); previous.navigate(initial || '__computer__'); previous.win.focus(); return previous.win; }
    let current = initial || '__computer__', selected = null, history = [], historyIndex = -1, view = 'icons', shownNodes = [], phoneRequest = 0, phonePage = null;
    const box = app('app-explorer'); let win;
    const normalFolder = () => !!fs.get(current) && !isTrashed(rawNode(current));
    const locationName = () => isPhoneLocation(current) ? (current === '__phone__' ? fs.displayName('__phone__') : phoneDevice.locations.get(current)?.entry.name || fs.displayName('__phone__')) : fs.displayName(current);
    const locationPath = () => isPhoneLocation(current) ? phoneDevice.locations.get(current)?.path || 'D:\\' : normalFolder() ? fs.path(current) : fs.displayName(current);
    const selectedNode = () => selected ? (fs.get(selected) || shownNodes.find(n => n.id === selected)) : null;
    const copySelection = cut => { const n = selectedNode(); if (n?.phoneEntry) { if (!cut) messageBox(tr('手机文件', 'Phone File'), tr('请右键选择“复制到 C: 盘”以导入这份只读手机文件。', 'Right-click and choose Copy to C: Drive to import this read-only phone file.')); return; } if (n && !n.target) XP.copyFiles([n.id], cut); };
    const pasteSelection = () => { if (normalFolder()) { const nodes = XP.pasteFiles(current); if (nodes.length) { selected = nodes[0].id; render(); } } };
    const dropFiles = (event, target) => {
      const raw = event.dataTransfer && (event.dataTransfer.getData('application/x-winoid-files') || event.dataTransfer.getData('application/x-winoid-file'));
      if (!raw) return;
      event.preventDefault(); event.stopPropagation();
      let ids; try { const value = JSON.parse(raw); ids = Array.isArray(value) ? value : [value]; } catch (_) { ids = [raw]; }
      ids.forEach(fileId => attempt(() => target === '__recycle__' ? fs.remove(fileId) : event.ctrlKey ? fs.copy(fileId, target) : fs.move(fileId, target)));
      render();
    };
    const rename = async () => { const n = selectedNode(); if (!n || n.target || n.phoneEntry || protectedIds.has(n.id)) return; const name = await askText(tr('重命名', 'Rename'), tr('请输入新名称：', 'Enter a new name:'), n.name, value => validateName(value, n.parent, n.id)); if (name) attempt(() => fs.rename(n.id, name)); };
    const remove = async () => { const n = selectedNode(); if (!n || n.target || n.phoneEntry || protectedIds.has(n.id)) return; const answer = await choice(tr('确认删除', 'Confirm Delete'), current === '__recycle__' ? tr('永久删除所选项目？此操作无法撤销。', 'Permanently delete this item? This cannot be undone.') : tr('将“', 'Move “') + fs.displayName(n) + tr('”放入回收站吗？', '” to the Recycle Bin?'), [{ label: tr('是', 'Yes'), value: true }, { label: tr('否', 'No'), value: false }]); if (answer) attempt(() => current === '__recycle__' ? fs.purge(n.id) : fs.remove(n.id)); };
    const create = async type => { if (!normalFolder()) return; const name = await askText(type === 'folder' ? tr('新建文件夹', 'New Folder') : tr('新建文本文档', 'New Text Document'), tr('名称：', 'Name:'), type === 'folder' ? tr('新建文件夹', 'New Folder') : tr('新建文本文档.txt', 'New Text Document.txt'), value => validateName(value, current)); if (name) { const n = attempt(() => type === 'folder' ? fs.mkdir(current, name) : fs.create(current, name, '', 'text/plain')); if (n) { selected = n.id; render(); } } };
    const properties = () => { const n = selectedNode(); if (!n && isPhoneLocation(current)) { messageBox(tr('手机存储属性', 'Phone Storage Properties'), locationName() + '\n' + locationPath() + '\n\n' + tr('这是 Android 授权的真实手机目录，只读访问。授权不会开放整个手机。', 'This is a real phone folder authorized through Android, with read-only access. Authorization does not expose the entire phone.')); return; } if (n?.phoneEntry) { const entry = n.phoneEntry; messageBox(tr('属性', 'Properties'), entry.name + '\n\n' + tr('位置：', 'Location: ') + locationPath() + '\n' + tr('类型：', 'Type: ') + (entry.kind === 'directory' ? tr('文件夹', 'Folder') : entry.mime || tr('文件', 'File')) + '\n' + tr('访问权限：手机授权目录，只读', 'Access: Authorized phone folder, read only') + (entry.kind !== 'directory' && entry.size !== null ? '\n' + tr('大小：', 'Size: ') + entry.size + tr(' 字节', ' bytes') : '') + (entry.modified ? '\n' + tr('修改时间：', 'Modified: ') + new Date(entry.modified).toLocaleString(XP.lang || 'zh-CN') : '')); return; } if (n?.target) { messageBox(tr('属性', 'Properties'), n.name + '\n\n' + (n.target === 'root' ? tr('虚拟本地磁盘。文件保存在应用本地存储，不是手机主存储。', 'Virtual local disk. Files are saved in app-local storage, separate from phone storage.') : n.target === '__phone__' ? tr('D: 显示您通过 Android 授权的手机目录。只读访问，不代表可读取整个手机。', 'D: shows the phone folder you authorize through Android. Access is read only and does not include the entire device.') : tr('系统位置', 'System location'))); return; } if (!n) { messageBox(tr('属性', 'Properties'), fs.displayName(current) + '\n' + tr('位置：', 'Location: ') + (normalFolder() ? fs.path(current) : tr('本地虚拟文件系统', 'Local virtual file system'))); return; } messageBox(tr('属性', 'Properties'), fs.displayName(n) + '\n\n' + tr('类型：', 'Type: ') + (n.type === 'folder' ? tr('文件夹', 'Folder') : (n.mime || tr('文件', 'File'))) + '\n' + tr('位置：', 'Location: ') + fs.path(n.parent) + '\n' + (n.type === 'file' ? tr('大小：', 'Size: ') + new Blob([n.content || '']).size + tr(' 字节\n', ' bytes\n') : '') + tr('修改时间：', 'Modified: ') + new Date(n.modified).toLocaleString(XP.lang || 'zh-CN')); };
    const emptyTrash = async () => { if (!fs.trash().length) return; const answer = await choice(tr('清空回收站', 'Empty Recycle Bin'), tr('永久删除回收站中的所有项目？此操作无法撤销。', 'Permanently delete all items in the Recycle Bin? This cannot be undone.'), [{ label: tr('是', 'Yes'), value: true }, { label: tr('否', 'No'), value: false }]); if (answer) attempt(() => fs.purge()); };
    const restoreSelected = () => { if (selected) attempt(() => fs.restore(selected)); };
    const selectedMenu = () => {
      const n = selectedNode(); if (!n) return [];
      if (n.phoneEntry) return [{ label: tr('打开', 'Open'), icon: fileIcon(n), action: () => activate(n) }, ...(n.type === 'file' ? [{ label: tr('复制到 C: 盘…', 'Copy to C: Drive…'), icon: 'documents', action: () => copyPhoneToC(n) }] : []), { separator: true }, { label: tr('重命名（只读）', 'Rename (read only)'), disabled: true }, { label: tr('删除（只读）', 'Delete (read only)'), disabled: true }, { separator: true }, { label: tr('属性', 'Properties'), action: properties }];
      if (current === '__recycle__') return [{ label: tr('还原', 'Restore'), icon: 'folder', action: restoreSelected }, { label: tr('永久删除', 'Delete Permanently'), action: remove }, { separator: true }, { label: tr('属性', 'Properties'), action: properties }];
      return [{ label: tr('打开', 'Open'), icon: fileIcon(n), action: () => activate(n) }, { separator: true }, { label: tr('剪切', 'Cut'), disabled: protectedIds.has(n.id), action: () => copySelection(true) }, { label: tr('复制', 'Copy'), action: () => copySelection(false) }, { separator: true }, { label: tr('重命名', 'Rename'), disabled: protectedIds.has(n.id), action: rename }, { label: tr('删除', 'Delete'), icon: 'recycle', disabled: protectedIds.has(n.id), action: remove }, ...(n.type === 'file' ? [{ label: tr('导出文件', 'Export File'), action: () => attempt(() => exportNode(n)) }] : []), { separator: true }, { label: tr('属性', 'Properties'), action: properties }];
    };
    box.append(menubar([
      { label: tr('文件(F)', 'File'), items: () => [{ label: tr('打开', 'Open'), disabled: !selected, action: () => { const n = selectedNode(); if (n) activate(n); } }, { label: tr('新建文件夹', 'New Folder'), disabled: !normalFolder(), action: () => create('folder') }, { label: tr('新建文本文档', 'New Text Document'), disabled: !normalFolder(), action: () => create('file') }, { label: tr('导入设备文件…', 'Import Device Files…'), disabled: !normalFolder(), action: () => XP.importFiles(current) }, { separator: true }, { label: tr('属性', 'Properties'), action: properties }, { label: tr('关闭', 'Close'), action: () => win.close() }] },
      { label: tr('编辑(E)', 'Edit'), items: () => [{ label: tr('剪切', 'Cut') + '  Ctrl+X', disabled: !selected || isPhoneLocation(current) || current === '__recycle__' || protectedIds.has(selected) || !!selectedNode()?.target, action: () => copySelection(true) }, { label: tr('复制', 'Copy') + '  Ctrl+C', disabled: !selected || isPhoneLocation(current) || current === '__recycle__' || !!selectedNode()?.target, action: () => copySelection(false) }, { label: tr('粘贴', 'Paste') + '  Ctrl+V', disabled: !normalFolder() || !XP.fileClipboard.ids.length, action: pasteSelection }, { separator: true }, { label: tr('重命名', 'Rename'), disabled: !selected || isPhoneLocation(current) || current === '__recycle__' || protectedIds.has(selected) || !!selectedNode()?.target, action: rename }, { label: tr('删除', 'Delete'), disabled: !selected || isPhoneLocation(current) || protectedIds.has(selected) || !!selectedNode()?.target, action: remove }, { label: tr('还原', 'Restore'), disabled: current !== '__recycle__' || !selected, action: restoreSelected }] },
      { label: tr('查看(V)', 'View'), items: () => [{ label: tr('图标', 'Icons'), checked: view === 'icons', action: () => { view = 'icons'; render(); } }, { label: tr('详细信息', 'Details'), checked: view === 'details', action: () => { view = 'details'; render(); } }, { separator: true }, { label: tr('刷新', 'Refresh'), action: render }] },
      { label: tr('收藏(A)', 'Favorites'), items: ['documents', 'pictures', 'music', 'desktop'].map(id => ({ label: fs.displayName(id), icon: fileIcon(fs.get(id)), action: () => navigate(id) })) },
      { label: tr('工具(T)', 'Tools'), items: [{ label: tr('文件搜索', 'Search Files'), icon: 'search', action: () => searchApp() }, { label: tr('文件夹选项', 'Folder Options'), action: () => XP.launch('folders') }] },
      { label: tr('帮助(H)', 'Help'), items: [{ label: tr('帮助和支持', 'Help and Support'), action: helpApp }, { label: tr('关于此环境', 'About this Environment'), action: aboutApp }] }
    ]));
    const toolbar = el('div', 'app-toolbar app-explorer-toolbar');
    const back = labeledIcon('folder', tr('后退', 'Back'), () => { if (historyIndex > 0) { historyIndex--; navigate(history[historyIndex], false); } }, 'app-toolbar-button');
    const forward = button('▶', () => { if (historyIndex < history.length - 1) { historyIndex++; navigate(history[historyIndex], false); } }, 'app-toolbar-button app-forward'); forward.title = tr('前进', 'Forward'); forward.setAttribute('aria-label', forward.title);
    const up = labeledIcon('folder', tr('向上', 'Up'), () => { if (isPhoneLocation(current)) { navigate(phoneDevice.locations.get(current)?.parent || '__computer__'); return; } const n = fs.get(current); navigate(n && n.parent ? n.parent : '__computer__'); }, 'app-toolbar-button');
    toolbar.append(back, forward, up, el('i', 'app-toolbar-separator'), labeledIcon('search', tr('搜索', 'Search'), searchApp, 'app-toolbar-button'), labeledIcon('folder', tr('文件夹', 'Folders'), () => { side.hidden = !side.hidden; }, 'app-toolbar-button'), labeledIcon('settings', tr('视图', 'Views'), e => menu([{ label: tr('图标', 'Icons'), action: () => { view = 'icons'; render(); } }, { label: tr('详细信息', 'Details'), action: () => { view = 'details'; render(); } }], e.currentTarget), 'app-toolbar-button')); box.append(toolbar);
    const address = el('form', 'app-addressbar'); const addressInput = input(''); addressInput.setAttribute('aria-label', tr('地址', 'Address')); address.append(el('label', '', tr('地址(D)', 'Address')), image('folder'), addressInput); const go = button(tr('转到', 'Go')); go.type = 'submit'; address.append(go); box.append(address);
    const area = el('div', 'app-explorer-area'); const side = el('aside', 'app-explorer-sidebar'); const main = el('div', 'app-file-view'); main.tabIndex = 0;
    const previews = XP.filePreviews?.createScope(main);
    const taskTitle = el('div', 'app-task-title', tr('文件和文件夹任务', 'File and Folder Tasks')); const taskBody = el('div', 'app-task-body');
    taskBody.append(labeledIcon('folder', tr('创建一个新文件夹', 'Make a new folder'), () => create('folder'), 'app-task-link'), labeledIcon('txt', tr('新建文本文档', 'New text document'), () => create('file'), 'app-task-link'));
    const recycleTasks = el('div', 'app-task-body'); recycleTasks.append(labeledIcon('folder', tr('还原所选项目', 'Restore this item'), restoreSelected, 'app-task-link'), labeledIcon('recycle', tr('清空回收站', 'Empty the Recycle Bin'), emptyTrash, 'app-task-link'));
    const phoneTasks = el('div', 'app-task-body'); phoneTasks.append(labeledIcon('folder', tr('选择 / 更换授权目录', 'Choose / Change Authorized Folder'), event => connectPhone(event.currentTarget), 'app-task-link'), labeledIcon('computer', tr('刷新手机目录', 'Refresh Phone Folder'), render, 'app-task-link'), labeledIcon('network', tr('断开目录授权', 'Disconnect Folder'), disconnectPhone, 'app-task-link'));
    side.append(taskTitle, taskBody, recycleTasks, phoneTasks, el('div', 'app-task-title', tr('其他位置', 'Other Places'))); const places = el('div', 'app-task-body');
    ['__computer__', '__phone__', 'documents', 'pictures', 'music', '__network__', '__recycle__'].forEach((id, i) => places.append(labeledIcon(['computer', 'computer', 'documents', 'pictures', 'music', 'network', 'recycle'][i], fs.displayName(id), () => navigate(id), 'app-task-link'))); side.append(places);
    const tip = el('div', 'app-task-note', tr('本地文件保存在应用内。清除应用数据会移除文件，请导出重要内容。', 'Local files are stored in this app. Clearing app data removes them. Export important content.')); side.append(tip);
    area.append(side, main); box.append(area); const bar = status(''); box.append(bar);
    async function connectPhone(source) {
      if (source) source.disabled = true;
      try { const result = await storageCall('connect'); rememberStorageStatus(result); navigate('__phone__'); }
      catch (error) { if (error.code === 'cancelled' || error.message === 'cancelled') { bar.textContent = storageErrorText(error); return; } messageBox(tr('连接手机存储', 'Connect Phone Storage'), storageErrorText(error), { icon: 'warning' }); }
      finally { if (source && source.isConnected) source.disabled = false; }
    }
    async function disconnectPhone() {
      if (!phoneDevice.connected) return;
      const answer = await choice(tr('断开手机目录', 'Disconnect Phone Folder'), tr('断开此目录并释放 Android 授权？手机文件不会被删除。', 'Disconnect this folder and release its Android permission? No phone files will be deleted.'), [{ label: tr('断开', 'Disconnect'), value: true }, { label: tr('取消', 'Cancel'), value: false }]); if (!answer) return;
      try { rememberStorageStatus(await storageCall('disconnect')); navigate('__phone__'); } catch (error) { messageBox(tr('手机存储', 'Phone Storage'), storageErrorText(error), { icon: 'warning' }); }
    }
    function phoneHeader() {
      const heading = el('div', 'app-phone-location-header'); heading.append(image('folder'), el('span', '', tr('授权目录：', 'Authorized folder: ') + (phoneDevice.root?.name || '') + tr(' · 只读', ' · Read only')));
      const change = button(tr('更换目录…', 'Change Folder…'), event => connectPhone(event.currentTarget));
      const disconnect = button(tr('断开', 'Disconnect'), disconnectPhone); heading.append(change, disconnect); return heading;
    }
    function phoneDisconnected(error) {
      main.replaceChildren(); shownNodes = []; phonePage = null;
      const panel = el('div', 'app-storage-connect'); panel.append(image('computer', 'app-storage-drive-icon'), el('h3', '', fs.displayName('__phone__')), el('p', '', tr('在 XP 资源管理器中浏览您授权的手机目录。文件只读，所有预览留在桌面内。', 'Browse an authorized phone folder inside XP Explorer. Files are read only and previews stay on the desktop.')), el('p', 'app-storage-permission-note', tr('Android 会显示目录授权窗口。Android 11 及更新版本通常不允许选择整个主存储根目录或 Android/data、Android/obb；请选择可授权的子文件夹。D: 仅代表所选目录，并非整个手机。', 'Android will show a folder permission picker. Android 11 and later usually restrict the entire storage root and Android/data or Android/obb. Choose an accessible subfolder. D: represents that selected folder, not the entire phone.')));
      if (error) panel.append(el('p', 'app-inline-error', storageErrorText(error)));
      const connect = labeledIcon('folder', tr('选择并授权手机目录…', 'Choose and Authorize a Phone Folder…'), event => connectPhone(event.currentTarget));
      if (!XP.storage || !XP.nativeAvailable) { connect.disabled = true; panel.append(el('p', 'app-setting-note', tr('手机目录访问需要 Android 安装版本。浏览器预览不会创建虚假的手机文件。', 'Phone folder access requires the Android installation. Browser preview does not create simulated phone files.'))); }
      panel.append(connect, button(tr('返回我的电脑', 'Back to My Computer'), () => navigate('__computer__'))); main.append(panel); bar.textContent = tr('D: 尚未连接 · 只读授权目录', 'D: Not connected · Read-only authorized folder');
    }
    function phoneRows() {
      if (!phonePage || phonePage.key !== current) return;
      previews?.reset(); main.replaceChildren(); main.classList.add('app-view-phone'); main.append(phoneHeader());
      const nodes = phonePage.entries.map(entry => ({ id: 'phone-entry:' + entry.id, name: entry.name, type: entry.kind === 'directory' ? 'folder' : 'file', mime: entry.mime, size: entry.size, modified: entry.modified, phoneEntry: entry, phoneSession: phonePage.session }));
      nodes.sort((a, b) => (a.type === 'folder' ? 0 : 1) - (b.type === 'folder' ? 0 : 1) || a.name.localeCompare(b.name, XP.lang || 'zh-CN')); shownNodes = nodes;
      if (view === 'details' && nodes.length) { const header = el('div', 'app-file-details-header'); [tr('名称', 'Name'), tr('类型', 'Type'), tr('大小', 'Size')].forEach(text => header.append(el('span', '', text))); main.append(header); }
      nodes.forEach(node => {
        if (node.type === 'folder') phoneLocation(node.phoneEntry, current);
        const item = el('button', 'app-file-item' + (selected === node.id ? ' selected' : '')); item.type = 'button'; item.dataset.fileId = node.id; item.dataset.phoneId = node.phoneEntry.id; item.title = node.name + tr('（只读）', ' (read only)');
        item.append(image(fileIcon(node), 'app-file-icon'), el('span', 'app-file-name', node.name));
        previews?.attach(item.querySelector('.app-file-icon'), { ...node, session: node.phoneSession, entryId: node.phoneEntry.id });
        if (view === 'details') item.append(el('span', 'app-file-type', node.type === 'folder' ? tr('文件夹', 'Folder') : node.mime || tr('文件', 'File')), el('span', 'app-file-size', node.type === 'folder' ? '' : node.size === null || node.size === undefined ? tr('未知', 'Unknown') : node.size < 1024 ? node.size + ' B' : Math.ceil(node.size / 1024) + ' KB'));
        const select = () => { selected = node.id; main.querySelectorAll('.selected').forEach(entry => entry.classList.remove('selected')); item.classList.add('selected'); bar.textContent = node.name + tr(' · 手机文件，只读', ' · Phone file, read only'); };
        item.addEventListener('click', event => { event.stopPropagation(); select(); }); item.addEventListener('dblclick', () => activate(node)); item.addEventListener('contextmenu', event => { event.preventDefault(); event.stopPropagation(); select(); menu(selectedMenu(), null, event); }); main.append(item);
      });
      if (!nodes.length) main.append(el('div', 'app-empty', tr('此授权文件夹为空。', 'This authorized folder is empty.')));
      if (phonePage.nextOffset !== null && phonePage.nextOffset !== undefined) {
        const more = button(tr('加载更多项目', 'Load More Items'), async () => {
          more.disabled = true; const page = phonePage, key = current, request = phoneRequest;
          try { const response = await storageCall('list', { session: page.session, id: page.entry.id, offset: page.nextOffset, limit: 200 }); if (request !== phoneRequest || key !== current || !win.el.isConnected) return; if (response.session !== page.session) throw Object.assign(new Error('stale_session'), { code: 'stale_session' }); const ids = new Set(page.entries.map(entry => entry.id)); page.entries.push(...response.entries.filter(entry => !ids.has(entry.id))); page.nextOffset = response.nextOffset; page.truncated = response.truncated; phoneRows(); }
          catch (error) { if (more.isConnected) more.disabled = false; messageBox(tr('手机存储', 'Phone Storage'), storageErrorText(error), { icon: 'warning' }); }
        }, 'app-storage-more'); main.append(more);
      } else if (phonePage.truncated) main.append(el('p', 'app-storage-permission-note', tr('目录结果已截断。若需要其他项目，请授权更具体的子目录。', 'The directory result was truncated. Authorize a more specific subfolder to access other items.')));
      main.append(el('p', 'app-storage-footnote', tr('D: 是用户授权的真实手机目录，只读。复制到 C: 盘后可编辑；这里的删除、重命名和粘贴均不可用。', 'D: is a real authorized phone folder with read-only access. Copy files to C: to edit them. Delete, rename, and paste are unavailable here.')));
      bar.textContent = nodes.length + (phonePage.nextOffset !== null && phonePage.nextOffset !== undefined ? '+' : '') + tr(' 个已加载对象 · 手机目录，只读', ' loaded object(s) · Phone folder, read only');
    }
    async function renderPhoneView() {
      const request = ++phoneRequest, key = current; main.classList.add('app-view-phone'); main.append(el('div', 'app-empty', tr('正在读取手机目录…', 'Reading phone folder…'))); shownNodes = []; bar.textContent = tr('正在读取…', 'Reading…');
      try {
        if (key === '__phone__' || !phoneDevice.connected) { const result = await storageCall('status'); if (request !== phoneRequest || key !== current || !win.el.isConnected) return; rememberStorageStatus(result); }
        if (!phoneDevice.connected) { phoneDisconnected(); return; }
        const location = phoneDevice.locations.get(key); if (!location || location.session !== phoneDevice.session) { navigate('__phone__', false); return; }
        addressInput.value = location.path; win.setTitle(key === '__phone__' ? fs.displayName('__phone__') : location.entry.name);
        const response = await storageCall('list', { session: phoneDevice.session, id: location.entry.id, offset: 0, limit: 200 });
        if (request !== phoneRequest || key !== current || !win.el.isConnected) return;
        if (response.session !== phoneDevice.session || !Array.isArray(response.entries)) throw Object.assign(new Error('stale_session'), { code: 'stale_session' });
        phonePage = { key, session: response.session, entry: response.parent || location.entry, entries: response.entries, nextOffset: response.nextOffset, truncated: response.truncated }; phoneRows();
      } catch (error) {
        if (request !== phoneRequest || key !== current || !win.el.isConnected) return;
        if (error.code === 'not_connected' || error.message === 'not_connected') rememberStorageStatus(null);
        if (!phoneDevice.connected || error.code === 'storage_unavailable' || error.message === 'storage_unavailable') { phoneDisconnected(error); return; }
        main.replaceChildren(phoneHeader(), el('div', 'app-storage-error', storageErrorText(error)), button(tr('刷新目录', 'Refresh Folder'), render, 'app-storage-more')); shownNodes = []; bar.textContent = tr('目录未能读取。', 'The folder could not be read.');
      }
    }
    async function navigatePhonePath(path, push) {
      const request = ++phoneRequest;
      try {
        rememberStorageStatus(await storageCall('status')); if (request !== phoneRequest) return;
        if (!phoneDevice.connected) { navigate('__phone__', push); return; }
        const parts = []; String(path).replace(/^d:/i, '').replace(/\//g, '\\').split('\\').filter(Boolean).forEach(part => { if (part === '..') parts.pop(); else if (part !== '.') parts.push(part); });
        let key = '__phone__', entry = phoneDevice.root;
        for (let index = 0; index < parts.length; index++) {
          let offset = 0, found = null;
          do { const response = await storageCall('list', { session: phoneDevice.session, id: entry.id, offset, limit: 200 }); if (request !== phoneRequest) return; found = response.entries.find(child => child.name.toLocaleLowerCase() === parts[index].toLocaleLowerCase()); offset = response.nextOffset; } while (!found && offset !== null && offset !== undefined);
          if (!found) throw Object.assign(new Error('invalid_id'), { code: 'invalid_id' });
          if (found.kind !== 'directory') { if (index !== parts.length - 1) throw Object.assign(new Error('not_directory'), { code: 'not_directory' }); openPhoneFile({ name: found.name, type: 'file', mime: found.mime, phoneEntry: found, phoneSession: phoneDevice.session }); return; }
          key = phoneLocation(found, key); entry = found;
        }
        navigate(key, push);
      } catch (error) { if (request !== phoneRequest) return; messageBox(tr('手机存储', 'Phone Storage'), storageErrorText(error), { icon: 'warning' }); }
    }
    function activate(n) { if (n.phoneEntry) { if (n.type === 'folder') navigate(phoneLocation(n.phoneEntry, current)); else openPhoneFile(n); return; } if (n.target) { navigate(n.target); return; } if (n.type === 'folder') navigate(n.id); else openFile(n); }
    function navigate(target, push) {
      if (!target) target = '__computer__';
      if(target==='__phone__'&&XP.phoneExplorer){XP.phoneExplorer();return;}
      if (/^d:(?:\\|$)/i.test(target)) { navigatePhonePath(target, push); return; }
      if (isPhoneLocation(target) && target !== '__phone__' && !phoneDevice.locations.has(target)) target = '__phone__';
      if (!isPhoneLocation(target) && !builtinNames[target] && !fs.get(target)) { const node = fs.resolve(target, normalFolder() ? current : 'root'); if (node) target = node.id; else { handleError(new Error(tr('找不到指定位置。', 'The specified location could not be found.'))); return; } }
      const targetNode = fs.get(target); if (targetNode && targetNode.type !== 'folder') { openFile(targetNode); return; }
      if (targetNode && isTrashed(rawNode(targetNode.id))) { handleError(new Error(tr('此文件夹已被删除。', 'This folder has been deleted.'))); return; }
      current = target; selected = null;
      if (push !== false) { history = history.slice(0, historyIndex + 1); if (history[history.length - 1] !== current) history.push(current); historyIndex = history.length - 1; } render();
    }
    function render() {
      if (fs.get(current) && isTrashed(rawNode(current))) current = '__computer__';
      if (selected && !fs.get(selected) && !shownNodes.some(node => node.id === selected)) selected = null;
      if (win) win.setTitle(locationName());
      addressInput.value = locationPath();
      back.disabled = historyIndex <= 0; forward.disabled = historyIndex >= history.length - 1; up.disabled = current === '__computer__';
      taskBody.hidden = !normalFolder(); recycleTasks.hidden = current !== '__recycle__'; phoneTasks.hidden = !isPhoneLocation(current); taskTitle.textContent = isPhoneLocation(current) ? tr('手机存储任务（只读）', 'Phone Storage Tasks (Read Only)') : current === '__recycle__' ? tr('回收站任务', 'Recycle Bin Tasks') : tr('文件和文件夹任务', 'File and Folder Tasks');
      previews?.reset(); main.replaceChildren(); main.className = 'app-file-view app-view-' + view;
      if (isPhoneLocation(current)) { renderPhoneView(); return; }
      phoneRequest++;
      let nodes;
      if (current === '__computer__') nodes = [{ id: '__disk__', name: fs.displayName('root'), type: 'folder', target: 'root', customIcon: 'computer', group: 'drives', order: 0, drive: 'C:' }, { id: '__phone_disk__', name: fs.displayName('__phone__'), type: 'folder', target: '__phone__', customIcon: 'computer', group: 'drives', order: 1, drive: 'D:' }, ...['documents', 'pictures', 'music', 'desktop'].map(id => Object.assign(fs.get(id), { group: 'documents' })), { id: '__net__', name: fs.displayName('__network__'), type: 'folder', target: '__network__', customIcon: 'network', group: 'system' }, { id: '__bin__', name: fs.displayName('__recycle__'), type: 'folder', target: '__recycle__', customIcon: 'recycle', group: 'system' }];
      else if (current === '__network__') { main.append(el('div', 'app-network-empty', tr('没有可用的网络位置', 'No network places available')), el('p', 'app-network-note', tr('这是本地体验环境，尚未连接网络共享。使用 LinBrowser：Android 版本在 XP 窗口内显示真实网页，浏览器预览通过 HTTPS 外部链接打开。', 'This is a local experience with no connected network shares. Use LinBrowser: Android shows real websites inside the XP window, while browser preview opens HTTPS external links.')), labeledIcon('ie', tr('打开 LinBrowser', 'Open LinBrowser'), () => internetExplorer(), 'app-network-button')); nodes = []; }
      else nodes = current === '__recycle__' ? fs.trash() : fs.list(current);
      nodes.sort((a, b) => (a.order ?? 100) - (b.order ?? 100) || (a.type === 'folder' ? 0 : 1) - (b.type === 'folder' ? 0 : 1) || fs.displayName(a).localeCompare(fs.displayName(b), XP.lang || 'zh-CN'));
      shownNodes = nodes;
      const groupBodies = {};
      if (current === '__computer__') { main.classList.add('app-view-computer'); [['drives', tr('硬盘驱动器', 'Hard Disk Drives')], ['documents', tr('存储在这台计算机上的文件', 'Files Stored on This Computer')], ['system', tr('系统位置', 'System Places')]].forEach(([key, label]) => { const section = el('section', 'app-computer-group'); section.dataset.group = key; section.append(el('h3', 'app-computer-group-title', label)); const body = el('div', 'app-computer-items'); section.append(body); groupBodies[key] = body; main.append(section); }); }
      if (view === 'details' && nodes.length && current !== '__computer__') { const header = el('div', 'app-file-details-header'); [tr('名称', 'Name'), tr('类型', 'Type'), tr('大小', 'Size')].forEach(t => header.append(el('span', '', t))); main.append(header); }
      nodes.forEach(n => {
        const item = el('button', 'app-file-item' + (selected === n.id ? ' selected' : '')); item.type = 'button'; item.dataset.fileId = n.id; item.title = fs.displayName(n);
        item.append(image(n.customIcon || fileIcon(n), 'app-file-icon'), el('span', 'app-file-name', fs.displayName(n)));
        previews?.attach(item.querySelector('.app-file-icon'), { ...n, fileId: n.id });
        if (view === 'details') item.append(el('span', 'app-file-type', n.type === 'folder' ? tr('文件夹', 'Folder') : n.mime === 'text/plain' ? tr('文本文档', 'Text Document') : (n.mime || tr('文件', 'File'))), el('span', 'app-file-size', n.type === 'file' ? Math.max(1, Math.ceil(new Blob([n.content || '']).size / 1024)) + ' KB' : ''));
        item.addEventListener('click', e => { e.stopPropagation(); selected = n.id; main.querySelectorAll('.selected').forEach(v => v.classList.remove('selected')); item.classList.add('selected'); bar.textContent = fs.displayName(n); });
        item.addEventListener('dblclick', () => { if (current === '__recycle__') properties(); else activate(n); });
        item.draggable = !n.target && current !== '__recycle__' && !protectedIds.has(n.id);
        item.addEventListener('dragstart', e => { if (!item.draggable) { e.preventDefault(); return; } e.dataTransfer.setData('application/x-winoid-files', JSON.stringify([n.id])); e.dataTransfer.setData('application/x-winoid-file', n.id); e.dataTransfer.effectAllowed = 'copyMove'; item.classList.add('dragging'); });
        item.addEventListener('dragend', () => item.classList.remove('dragging'));
        if (n.type === 'folder' || n.target === '__recycle__') {
          item.addEventListener('dragover', e => { const target = n.target || n.id; if (target === '__recycle__' || fs.get(target)?.type === 'folder') { e.preventDefault(); e.stopPropagation(); item.classList.add('app-drop-target'); e.dataTransfer.dropEffect = e.ctrlKey ? 'copy' : 'move'; } });
          item.addEventListener('dragleave', () => item.classList.remove('app-drop-target'));
          item.addEventListener('drop', e => { item.classList.remove('app-drop-target'); dropFiles(e, n.target || n.id); });
        }
        item.addEventListener('contextmenu', e => { e.preventDefault(); e.stopPropagation(); selected = n.id; render(); if (n.target) menu([{ label: tr('打开', 'Open'), action: () => activate(n) }], null, e); else menu(selectedMenu(), null, e); });
        if (n.drive) { item.classList.add('app-drive-item'); item.dataset.drive = n.drive; item.append(el('small', 'app-drive-description', n.drive === 'C:' ? tr('应用内虚拟磁盘', 'App-local virtual disk') : tr('手机共享存储 · 需要授权', 'Phone shared storage · Permission required'))); }
        (groupBodies[n.group] || main).append(item);
      });
      if (!nodes.length && current !== '__network__') main.append(el('div', 'app-empty', current === '__recycle__' ? tr('回收站是空的。', 'The Recycle Bin is empty.') : tr('此文件夹为空。', 'This folder is empty.')));
      bar.textContent = nodes.length + tr(' 个对象', ' object(s)') + (current === '__recycle__' ? '  ·  ' + tr('删除的文件可在此还原', 'Deleted files can be restored here') : '');
    }
    address.addEventListener('submit', e => { e.preventDefault(); const value = addressInput.value.trim(); const match = Object.keys(builtinNames).find(id => builtinNames[id].includes(value)); navigate(match || value); });
    main.addEventListener('click', e => { if (e.target === main) { selected = null; if (isPhoneLocation(current)) { main.querySelectorAll('.selected').forEach(node => node.classList.remove('selected')); } else render(); } });
    main.addEventListener('contextmenu', e => { if (e.target.closest('.app-file-item')) return; selected = null; if (isPhoneLocation(current)) { menu([{ label: tr('刷新目录', 'Refresh Folder'), action: render }, { label: tr('更换授权目录…', 'Change Authorized Folder…'), action: () => connectPhone() }, { label: tr('断开授权', 'Disconnect Folder'), disabled: !phoneDevice.connected, action: disconnectPhone }, { separator: true }, { label: tr('粘贴（只读）', 'Paste (read only)'), disabled: true }, { label: tr('属性', 'Properties'), action: properties }], null, e); return; } menu(current === '__recycle__' ? [{ label: tr('清空回收站', 'Empty Recycle Bin'), action: emptyTrash }, { label: tr('刷新', 'Refresh'), action: render }] : [{ label: tr('新建文件夹', 'New Folder'), disabled: !normalFolder(), action: () => create('folder') }, { label: tr('新建文本文档', 'New Text Document'), disabled: !normalFolder(), action: () => create('file') }, { label: tr('粘贴', 'Paste'), disabled: !normalFolder() || !XP.fileClipboard.ids.length, action: pasteSelection }, { label: tr('导入设备文件…', 'Import Device Files…'), disabled: !normalFolder(), action: () => XP.importFiles(current) }, { separator: true }, { label: tr('刷新', 'Refresh'), action: render }, { label: tr('属性', 'Properties'), action: properties }], null, e); });
    main.addEventListener('dragover', e => { if (normalFolder() || current === '__recycle__') { e.preventDefault(); e.dataTransfer.dropEffect = e.ctrlKey ? 'copy' : 'move'; } });
    main.addEventListener('drop', e => { if (normalFolder() || current === '__recycle__') dropFiles(e, current); });
    main.addEventListener('keydown', e => { if (e.ctrlKey || e.metaKey) { if (e.key.toLowerCase() === 'c') { e.preventDefault(); copySelection(false); } if (e.key.toLowerCase() === 'x') { e.preventDefault(); copySelection(true); } if (e.key.toLowerCase() === 'v') { e.preventDefault(); pasteSelection(); } } if (e.key === 'Enter') { const n = selectedNode(); if (n && current !== '__recycle__') { e.preventDefault(); activate(n); } } if (e.key === 'Delete') { e.preventDefault(); remove(); } if (e.key === 'F2') { e.preventDefault(); rename(); } if (e.key === 'F5') { e.preventDefault(); render(); } if (e.altKey && e.key === 'ArrowUp') { e.preventDefault(); up.click(); } });
    const unsubscribe = fs.subscribe(render);
    win = openWindow({ id, title: fs.displayName(current), icon: current === '__recycle__' ? 'recycle' : 'computer', width: 710, height: 490, minWidth: 400, minHeight: 290, content: box, onClose: () => { phoneRequest++; previews?.dispose(); unsubscribe(); state.delete(id); } }); state.set(id, { win, navigate, dispose: () => { phoneRequest++; previews?.dispose(); unsubscribe(); } }); navigate(current); return win;
  }
  function notepad(args) {
    args = args || {}; const id = args.newWindow ? uid('notepad') : args.fileId ? 'notepad-' + args.fileId : 'notepad';
    if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    let fileId = args.fileId || null, savedText = '', allowClose = false, closePending = false, win, wrap = true, showStatus = true;
    if (fileId) { try { savedText = fs.read(fileId); } catch (e) { handleError(e); return; } }
    const box = app('app-notepad'); const editor = el('textarea', 'app-notepad-editor'); editor.value = savedText; editor.spellcheck = false; editor.setAttribute('aria-label', tr('文本文档内容', 'Text document contents')); editor.wrap = 'soft';
    const bar = status(''); const dirty = () => editor.value !== savedText;
    let textHistory = [{ text: savedText, position: 0 }], textHistoryIndex = 0;
    function resetTextHistory() { textHistory = [{ text: editor.value, position: 0 }]; textHistoryIndex = 0; }
    function rememberEdit() { if (textHistory[textHistoryIndex]?.text === editor.value) { update(); return; } textHistory = textHistory.slice(0, textHistoryIndex + 1); textHistory.push({ text: editor.value, position: editor.selectionStart }); while (textHistory.length > 2 && (textHistory.length > 60 || textHistory.reduce((sum, entry) => sum + entry.text.length, 0) > 6000000)) textHistory.shift(); textHistoryIndex = textHistory.length - 1; update(); }
    function undoText(redo) { const next = textHistoryIndex + (redo ? 1 : -1); if (next < 0 || next >= textHistory.length) return; textHistoryIndex = next; const entry = textHistory[next]; editor.value = entry.text; editor.focus(); editor.setSelectionRange(entry.position, entry.position); update(); }
    function title() { const node = fs.get(fileId); return (dirty() ? '*' : '') + (node ? fs.displayName(node) : tr('无标题', 'Untitled')) + ' - ' + tr('记事本', 'Notepad'); }
    function update() { if (win) win.setTitle(title()); const pos = editor.selectionStart; const before = editor.value.slice(0, pos); const lines = before.split('\n'); bar.textContent = tr('第 ', 'Ln ') + lines.length + tr(' 行，第 ', ', Col ') + (lines[lines.length - 1].length + 1) + tr(' 列', '') + '   |   UTF-8   |   ' + editor.value.length + tr(' 个字符', ' characters') + '   |   ' + (editor.value.includes('\r\n') ? 'Windows (CRLF)' : 'Unix (LF)'); }
    async function save(as) {
      try {
        if (!fileId || as || !fs.get(fileId) || isTrashed(rawNode(fileId))) { const node = fs.get(fileId); const target = await filePicker({ save: true, folder: node ? node.parent : 'documents', name: node ? node.name : tr('无标题.txt', 'Untitled.txt'), extension: '.txt' }); if (!target) return false; const result = target.existingId ? fs.write(target.existingId, editor.value, 'text/plain') : fs.create(target.parent, target.name, editor.value, 'text/plain'); fileId = result.id; }
        else fs.write(fileId, editor.value, 'text/plain'); savedText = editor.value; update(); return true;
      } catch (e) { handleError(e); return false; }
    }
    async function canDiscard() { if (!dirty()) return true; const answer = await choice(tr('记事本', 'Notepad'), tr('文件内容已更改。是否保存？', 'The text has changed. Do you want to save your changes?'), [{ label: tr('保存', 'Save'), value: 'save' }, { label: tr('不保存', 'Don’t Save'), value: 'discard' }, { label: tr('取消', 'Cancel'), value: 'cancel' }]); return answer === 'discard' || (answer === 'save' && await save(false)); }
    async function newDocument() { if (!await canDiscard()) return; fileId = null; savedText = ''; editor.value = ''; resetTextHistory(); update(); editor.focus(); }
    async function openDocument() { if (!await canDiscard()) return; const node = await filePicker({ save: false }); if (!node) return; if ((node.mime || '').startsWith('image/') || (node.mime || '').startsWith('audio/')) { messageBox(tr('记事本', 'Notepad'), tr('请选择文本文件。', 'Please choose a text file.')); return; } fileId = node.id; savedText = fs.read(fileId); editor.value = savedText; resetTextHistory(); update(); }
    async function findText() { const query = await askText(tr('查找', 'Find'), tr('查找内容：', 'Find what:'), ''); if (!query) return; const start = editor.selectionEnd; let index = editor.value.toLocaleLowerCase().indexOf(query.toLocaleLowerCase(), start); if (index < 0) index = editor.value.toLocaleLowerCase().indexOf(query.toLocaleLowerCase()); if (index < 0) { messageBox(tr('记事本', 'Notepad'), tr('找不到“', 'Cannot find “') + query + '”'); return; } editor.focus(); editor.setSelectionRange(index, index + query.length); update(); }
    function insertText(text) { const start = editor.selectionStart, end = editor.selectionEnd; editor.setRangeText(text, start, end, 'end'); editor.focus(); rememberEdit(); }
    const editMenu = () => [{ label: tr('撤销', 'Undo') + '  Ctrl+Z', disabled: textHistoryIndex <= 0, action: () => undoText(false) }, { label: tr('重做', 'Redo') + '  Ctrl+Y', disabled: textHistoryIndex >= textHistory.length - 1, action: () => undoText(true) }, { separator: true }, { label: tr('剪切', 'Cut') + '  Ctrl+X', disabled: editor.selectionStart === editor.selectionEnd, action: () => { editor.focus(); if (!document.execCommand('cut')) messageBox(tr('剪切', 'Cut'), tr('请使用键盘 Ctrl+X 剪切所选文本。', 'Press Ctrl+X to cut the selected text.')); update(); } }, { label: tr('复制', 'Copy') + '  Ctrl+C', disabled: editor.selectionStart === editor.selectionEnd, action: () => { editor.focus(); if (!document.execCommand('copy')) messageBox(tr('复制', 'Copy'), tr('请使用键盘 Ctrl+C 复制所选文本。', 'Press Ctrl+C to copy the selected text.')); } }, { label: tr('粘贴', 'Paste') + '  Ctrl+V', action: async () => { try { if (!navigator.clipboard || !navigator.clipboard.readText) throw new Error(); insertText(await navigator.clipboard.readText()); } catch (_) { editor.focus(); messageBox(tr('粘贴', 'Paste'), tr('当前环境无法直接读取剪贴板。请在文本区长按粘贴，或使用 Ctrl+V。', 'The clipboard is not directly available. Long-press in the editor and choose Paste, or press Ctrl+V.')); } } }, { label: tr('删除', 'Delete'), disabled: editor.selectionStart === editor.selectionEnd, action: () => insertText('') }, { separator: true }, { label: tr('查找', 'Find') + '  Ctrl+F', action: findText }, { label: tr('全选', 'Select All') + '  Ctrl+A', action: () => { editor.focus(); editor.select(); update(); } }, { label: tr('时间/日期', 'Time/Date') + '  F5', action: () => insertText(new Date().toLocaleString(XP.lang || 'zh-CN')) }];
    box.append(menubar([{ label: tr('文件(F)', 'File'), items: [{ label: tr('新建', 'New') + '  Ctrl+N', action: newDocument }, { label: tr('打开…', 'Open…') + '  Ctrl+O', action: openDocument }, { label: tr('保存', 'Save') + '  Ctrl+S', action: () => save(false) }, { label: tr('另存为…', 'Save As…'), action: () => save(true) }, { separator: true }, { label: tr('导出文本文件', 'Export Text File'), action: () => download(editor.value, fs.get(fileId)?.name || tr('无标题.txt', 'Untitled.txt')) }, { label: tr('退出', 'Exit'), action: () => win.close() }] }, { label: tr('编辑(E)', 'Edit'), items: editMenu }, { label: tr('格式(O)', 'Format'), items: () => [{ label: tr('自动换行', 'Word Wrap'), checked: wrap, action: () => { wrap = !wrap; editor.wrap = wrap ? 'soft' : 'off'; } }, { label: tr('字体大小…', 'Font Size…'), action: async () => { const value = await askText(tr('字体大小', 'Font Size'), tr('字号（10–40 像素）：', 'Font size (10–40 pixels):'), String(parseInt(getComputedStyle(editor).fontSize) || 14), v => /^\d+$/.test(v) && Number(v) >= 10 && Number(v) <= 40 ? '' : tr('请输入 10 到 40 的整数。', 'Enter a whole number from 10 to 40.')); if (value) editor.style.fontSize = Number(value) + 'px'; } }] }, { label: tr('查看(V)', 'View'), items: () => [{ label: tr('状态栏', 'Status Bar'), checked: showStatus, action: () => { showStatus = !showStatus; bar.hidden = !showStatus; } }] }, { label: tr('帮助(H)', 'Help'), items: [{ label: tr('关于记事本', 'About Notepad'), action: () => messageBox(tr('关于记事本', 'About Notepad'), tr('本地纯文本编辑器。文件采用 UTF-8 保存到虚拟文件系统；可导出到设备。', 'A local plain-text editor. Files use UTF-8 in the virtual file system and can be exported to your device.')) }] }])); box.append(editor, bar);
    editor.addEventListener('input', rememberEdit); ['click', 'keyup', 'select'].forEach(name => editor.addEventListener(name, update));
    box.addEventListener('keydown', e => { if (e.ctrlKey || e.metaKey) { const k = e.key.toLowerCase(); if (k === 'z' || k === 'y') { e.preventDefault(); undoText(k === 'y' || e.shiftKey); return; } if (['s', 'o', 'n', 'f'].includes(k)) { e.preventDefault(); ({ s: () => save(e.shiftKey), o: openDocument, n: newDocument, f: findText })[k](); } } if (e.key === 'F5') { e.preventDefault(); insertText(new Date().toLocaleString(XP.lang || 'zh-CN')); } if (e.key === 'Tab' && e.target === editor) { e.preventDefault(); insertText('\t'); } });
    win = openWindow({ id, title: title(), icon: 'notepad', width: 620, height: 450, minWidth: 330, minHeight: 230, content: box, onClose: () => { if (allowClose || !dirty()) { state.delete(id); return true; } if (closePending) return false; closePending = true; canDiscard().then(ok => { closePending = false; if (ok) { allowClose = true; win.close(); } }); return false; } }); state.set(id, { win }); update(); setTimeout(() => editor.focus(), 30); return win;
  }
  // A real arithmetic parser: +, -, ×, ÷, parentheses, unary signs and postfix %.
  function calculate(source) {
    const text = String(source).replace(/[×x]/g, '*').replace(/÷/g, '/').replace(/−/g, '-').replace(/\s+/g, '');
    if (!text) return 0;
    const tokens = text.match(/(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?|[+\-*/()%]/gi);
    if (!tokens || tokens.join('') !== text) throw new Error(tr('表达式无效', 'Invalid expression'));
    let at = 0;
    function primary() { let value, token = tokens[at++]; if (token === '+') value = primary(); else if (token === '-') value = -primary(); else if (token === '(') { value = addition(); if (tokens[at++] !== ')') throw new Error(tr('括号不匹配', 'Unmatched parenthesis')); } else if (token !== undefined && /^(?:\d|\.)/.test(token)) value = Number(token); else throw new Error(tr('表达式不完整', 'Incomplete expression')); while (tokens[at] === '%') { at++; value /= 100; } return value; }
    function multiplication() { let value = primary(); while (tokens[at] === '*' || tokens[at] === '/') { const operator = tokens[at++], rhs = primary(); if (operator === '/' && rhs === 0) throw new Error(tr('除数不能为零', 'Cannot divide by zero')); value = operator === '*' ? value * rhs : value / rhs; } return value; }
    function addition() { let value = multiplication(); while (tokens[at] === '+' || tokens[at] === '-') { const operator = tokens[at++], rhs = multiplication(); value = operator === '+' ? value + rhs : value - rhs; } return value; }
    const result = addition(); if (at !== tokens.length || !Number.isFinite(result)) throw new Error(tr('计算结果超出范围', 'The result is out of range')); return Number(result.toPrecision(13));
  }
  XP.calculate = calculate;
  function calculator() {
    const id = 'calculator'; if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-calculator'); let expression = '', memory = 0, resultShown = false, error = false, win;
    const history = el('div', 'app-calc-history', tr('支持括号与运算优先级', 'Parentheses and operator precedence supported'));
    const display = input('0', 'app-calc-display'); display.readOnly = true; display.setAttribute('aria-label', tr('计算器显示', 'Calculator display')); display.inputMode = 'decimal';
    function update() { display.value = expression || '0'; memoryBadge.textContent = memory ? 'M' : ''; }
    function execute(value) {
      if (value === 'C') { expression = ''; resultShown = false; error = false; history.textContent = ''; update(); return; }
      if (value === 'CE') { expression = expression.replace(/(?:\d*\.?\d+(?:e[+-]?\d+)?|\([^()]*\))%?$/i, ''); if (error) expression = ''; error = false; resultShown = false; update(); return; }
      if (value === 'Backspace') { expression = error || resultShown ? '' : expression.slice(0, -1); error = false; resultShown = false; update(); return; }
      try {
        if (value === '=') { const old = expression; const result = calculate(expression); expression = String(result); history.textContent = old.replace(/\*/g, '×').replace(/\//g, '÷') + ' ='; resultShown = true; }
        else if (value === 'MS' || value === 'M+' || value === 'M-') { const result = calculate(expression); memory = value === 'MS' ? result : memory + (value === 'M+' ? result : -result); }
        else if (value === 'MC') memory = 0;
        else if (value === 'MR') { if (error || resultShown) expression = ''; expression += String(memory); error = false; resultShown = false; }
        else if (['sqrt', '1/x', '±'].includes(value)) { const result = calculate(expression); if (value === 'sqrt' && result < 0) throw new Error(tr('负数不能开平方', 'Cannot take the square root of a negative number')); if (value === '1/x' && result === 0) throw new Error(tr('除数不能为零', 'Cannot divide by zero')); expression = String(Number((value === 'sqrt' ? Math.sqrt(result) : value === '1/x' ? 1 / result : -result).toPrecision(13))); resultShown = true; }
        else { if (error || (resultShown && /[\d.(]/.test(value))) expression = ''; error = false; resultShown = false; if (expression.length >= 120) return; if (/^[+*/]$/.test(value) && !expression) return; expression += value; }
        update();
      } catch (e) { expression = e.message; error = true; resultShown = true; update(); }
    }
    box.append(menubar([{ label: tr('编辑(E)', 'Edit'), items: [{ label: tr('复制结果', 'Copy Result'), action: async () => { try { await navigator.clipboard.writeText(display.value); } catch (_) { display.focus(); display.select(); messageBox(tr('复制结果', 'Copy Result'), tr('已选中结果，请使用 Ctrl+C 复制。', 'The result is selected. Press Ctrl+C to copy it.')); } } }] }, { label: tr('查看(V)', 'View'), items: [{ label: tr('标准型（支持优先级）', 'Standard (with precedence)'), checked: true, action: () => display.focus() }] }, { label: tr('帮助(H)', 'Help'), items: [{ label: tr('计算器帮助', 'Calculator Help'), action: () => messageBox(tr('计算器', 'Calculator'), tr('可用键盘输入数字、+ - * / 和括号，Enter 计算，Esc 清除。遵循先乘除后加减的优先级。% 表示除以 100；例如 200 × 10% = 20。', 'Type numbers, + - * / and parentheses. Enter evaluates and Esc clears. Multiplication and division have precedence. % divides by 100; for example, 200 × 10% = 20.')) }] }]));
    const inner = el('div', 'app-calc-inner'); const screen = el('div', 'app-calc-screen'); const memoryBadge = el('span', 'app-calc-memory'); screen.append(memoryBadge, display); inner.append(history, screen);
    const clear = el('div', 'app-calc-clears'); clear.append(button(tr('退格', 'Backspace'), () => execute('Backspace')), button('CE', () => execute('CE')), button('C', () => execute('C'))); inner.append(clear);
    const grid = el('div', 'app-calc-keys');
    [['MC', '7', '8', '9', '/', 'sqrt'], ['MR', '4', '5', '6', '*', '1/x'], ['MS', '1', '2', '3', '-', '%'], ['M+', '0', '.', '±', '+', '='], ['M-', '(', ')']].flat().forEach(value => { const labels = { '/': '÷', '*': '×', '-': '−', sqrt: '√' }; const b = button(labels[value] || value, () => { execute(value); display.focus(); }, 'app-calc-key' + (/^[+*/=\-]$/.test(value) ? ' app-calc-operator' : '')); if (value === 'sqrt') b.title = tr('平方根', 'Square root'); grid.append(b); }); inner.append(grid); box.append(inner);
    box.addEventListener('keydown', e => { if (e.ctrlKey || e.metaKey || e.altKey) return; let key = e.key; if (key === 'Enter' || key === '=') key = '='; else if (key === 'Escape' || key === 'Delete') key = 'C'; else if (key === ',') key = '.'; if (/^[\d.+\-*/()%]$/.test(key) || ['=', 'Backspace', 'C'].includes(key)) { e.preventDefault(); execute(key); } });
    win = openWindow({ id, title: tr('计算器', 'Calculator'), icon: 'calculator', width: 365, height: 390, minWidth: 330, minHeight: 370, resizable: false, content: box, onClose: () => { state.delete(id); } }); state.set(id, { win }); setTimeout(() => display.focus(), 30); return win;
  }
  function pictureViewer(node) {
    const id = 'picture-' + node.id; if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-picture-viewer'); const picture = el('img', 'app-viewer-image'); picture.src = fs.read(node.id); picture.alt = fs.displayName(node);
    const toolbar = el('div', 'app-toolbar'); toolbar.append(labeledIcon('paint', tr('编辑图像', 'Edit Image'), () => paint({ fileId: node.id }), 'app-toolbar-button'), labeledIcon('pictures', tr('导出图像', 'Export Image'), () => attempt(() => exportNode(node)), 'app-toolbar-button')); box.append(toolbar, picture);
    const win = openWindow({ id, title: fs.displayName(node), icon: 'pictures', width: 640, height: 460, content: box, onClose: () => state.delete(id) }); state.set(id, { win }); return win;
  }
  function localMediaViewer(node) { if (XP.media?.open) return XP.media.open({ source: 'virtual', fileId: node.id, name: node.name, mime: inferMime(node.name, node.mime) }); return messageBox(tr('视频播放器', 'Video Player'), tr('视频播放器尚未就绪。', 'Video player is not ready.')); }
  function paint(args) {
    args = args || {}; const id = 'paint';
    if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-paint'); let tool = 'pencil', color = '#000000', background = '#ffffff', width = 3, drawing = false, start = null, snapshot = null, dirty = false, allowClose = false, closePending = false, win, fileId = args.fileId || null, undoStack = [], redoStack = [];
    const canvas = el('canvas', 'app-paint-canvas'); canvas.width = 900; canvas.height = 560; const context = canvas.getContext('2d', { willReadFrequently: true }); context.fillStyle = background; context.fillRect(0, 0, canvas.width, canvas.height); context.lineCap = 'round'; context.lineJoin = 'round';
    const bar = status(tr('铅笔工具 · 在画布上拖动开始绘画', 'Pencil · Drag on the canvas to draw'));
    function remember() { undoStack.push(context.getImageData(0, 0, canvas.width, canvas.height)); if (undoStack.length > 14) undoStack.shift(); redoStack = []; }
    function markDirty() { dirty = true; if (win) win.setTitle('*' + (fs.get(fileId) ? fs.displayName(fs.get(fileId)) : tr('无标题', 'Untitled')) + ' - ' + tr('画图', 'Paint')); }
    function undo() { if (!undoStack.length) return; redoStack.push(context.getImageData(0, 0, canvas.width, canvas.height)); context.putImageData(undoStack.pop(), 0, 0); markDirty(); }
    function redo() { if (!redoStack.length) return; undoStack.push(context.getImageData(0, 0, canvas.width, canvas.height)); context.putImageData(redoStack.pop(), 0, 0); markDirty(); }
    async function clear() { const answer = await choice(tr('清除图像', 'Clear Image'), tr('清空整个画布？您仍可使用撤销恢复。', 'Clear the whole canvas? You can still restore it with Undo.'), [{ label: tr('清除', 'Clear'), value: true }, { label: tr('取消', 'Cancel'), value: false }]); if (answer) { remember(); context.fillStyle = background; context.fillRect(0, 0, canvas.width, canvas.height); markDirty(); } }
    async function save(as) { try { let node = fs.get(fileId); if (!node || as || isTrashed(rawNode(fileId))) { const target = await filePicker({ save: true, folder: 'pictures', name: node?.name || tr('未命名.png', 'Untitled.png'), extension: '.png' }); if (!target) return false; node = target.existingId ? fs.write(target.existingId, canvas.toDataURL('image/png'), 'image/png') : fs.create(target.parent, target.name, canvas.toDataURL('image/png'), 'image/png'); } else node = fs.write(fileId, canvas.toDataURL('image/png'), 'image/png'); fileId = node.id; dirty = false; win.setTitle(fs.displayName(node) + ' - ' + tr('画图', 'Paint')); return true; } catch (e) { handleError(e); return false; } }
    async function discardPaintChanges() { if (!dirty) return true; const answer = await choice(tr('画图', 'Paint'), tr('是否保存对当前图像的更改？', 'Save changes to the current image?'), [{ label: tr('保存', 'Save'), value: 'save' }, { label: tr('不保存', 'Don’t Save'), value: 'discard' }, { label: tr('取消', 'Cancel'), value: 'cancel' }]); return answer === 'discard' || (answer === 'save' && await save(false)); }
    async function newImage() { if (!await discardPaintChanges()) return; context.fillStyle = background; context.fillRect(0, 0, canvas.width, canvas.height); fileId = null; dirty = false; undoStack = []; redoStack = []; win.setTitle(tr('无标题 - 画图', 'Untitled - Paint')); }
    async function openLocalImage() { if (!await discardPaintChanges()) return; const node = await filePicker({ save: false, folder: 'pictures' }); if (!node) return; if (!(node.mime || '').startsWith('image/')) { messageBox(tr('画图', 'Paint'), tr('请选择图像文件。', 'Choose an image file.')); return; } const img = new Image(); img.onload = () => { context.fillStyle = background; context.fillRect(0, 0, canvas.width, canvas.height); const scale = Math.min(canvas.width / img.width, canvas.height / img.height); context.drawImage(img, 0, 0, img.width * scale, img.height * scale); fileId = node.id; dirty = false; undoStack = []; redoStack = []; win.setTitle(fs.displayName(node) + ' - ' + tr('画图', 'Paint')); }; img.onerror = () => handleError(new Error(tr('无法读取此图像。', 'This image could not be read.'))); img.src = fs.read(node.id); }
    async function importImage() { const picker = el('input'); picker.type = 'file'; picker.accept = 'image/*'; picker.addEventListener('change', () => { const file = picker.files && picker.files[0]; if (!file) return; const url = URL.createObjectURL(file); const img = new Image(); img.onload = () => { remember(); context.fillStyle = background; context.fillRect(0, 0, canvas.width, canvas.height); const scale = Math.min(canvas.width / img.width, canvas.height / img.height, 1); context.drawImage(img, 0, 0, img.width * scale, img.height * scale); markDirty(); URL.revokeObjectURL(url); }; img.onerror = () => { URL.revokeObjectURL(url); handleError(new Error(tr('无法读取此图像。', 'This image could not be read.'))); }; img.src = url; }); picker.click(); }
    function exportPNG() { canvas.toBlob(blob => { if (blob) download(blob, fs.get(fileId)?.name || tr('画图作品.png', 'My Drawing.png'), 'image/png'); else handleError(new Error(tr('无法导出图像。', 'The image could not be exported.'))); }, 'image/png'); }
    box.append(menubar([{ label: tr('文件(F)', 'File'), items: [{ label: tr('新建', 'New'), action: newImage }, { label: tr('导入设备图片…', 'Import Device Image…'), action: importImage }, { label: tr('打开本地图像…', 'Open Local Image…'), action: openLocalImage }, { separator: true }, { label: tr('保存', 'Save') + '  Ctrl+S', action: () => save(false) }, { label: tr('另存为…', 'Save As…'), action: () => save(true) }, { label: tr('导出 PNG…', 'Export PNG…'), action: exportPNG }, { separator: true }, { label: tr('退出', 'Exit'), action: () => win.close() }] }, { label: tr('编辑(E)', 'Edit'), items: () => [{ label: tr('撤销', 'Undo') + '  Ctrl+Z', disabled: !undoStack.length, action: undo }, { label: tr('重做', 'Redo') + '  Ctrl+Y', disabled: !redoStack.length, action: redo }] }, { label: tr('图像(I)', 'Image'), items: [{ label: tr('清除图像', 'Clear Image'), action: clear }, { label: tr('图像属性', 'Image Attributes'), action: () => messageBox(tr('图像属性', 'Image Attributes'), '900 × 560 ' + tr('像素\n颜色：真彩色\n保存格式：PNG', 'pixels\nColor: True color\nSave format: PNG')) }] }, { label: tr('帮助(H)', 'Help'), items: [{ label: tr('画图帮助', 'Paint Help'), action: () => messageBox(tr('画图', 'Paint'), tr('选择工具、颜色和线宽，在画布上拖动绘制。填充工具填充相邻同色区域。图像可保存到“图片收藏”或导出为 PNG。', 'Choose a tool, color and line width, then drag on the canvas. Fill replaces a connected area of one color. Save to My Pictures or export as PNG.')) }] }]));
    const workspace = el('div', 'app-paint-workspace'); const tools = el('div', 'app-paint-tools');
    const toolDefs = [['pencil', '✎', '铅笔', 'Pencil'], ['brush', '▰', '画笔', 'Brush'], ['eraser', '▱', '橡皮', 'Eraser'], ['fill', '▧', '填充', 'Fill'], ['picker', '⌖', '取色', 'Color Picker'], ['line', '╱', '直线', 'Line'], ['rect', '□', '矩形', 'Rectangle'], ['ellipse', '○', '椭圆', 'Ellipse']];
    function selectTool(value) { tool = value; tools.querySelectorAll('button[data-tool]').forEach(b => b.classList.toggle('selected', b.dataset.tool === tool)); const definition = toolDefs.find(d => d[0] === tool); bar.textContent = tr(definition[2], definition[3]) + '  |  ' + tr('线宽：', 'Width: ') + width + ' px'; canvas.style.cursor = tool === 'picker' ? 'crosshair' : tool === 'fill' ? 'cell' : 'crosshair'; }
    toolDefs.forEach(def => { const b = button(def[1], () => selectTool(def[0]), 'app-paint-tool'); b.dataset.tool = def[0]; b.title = tr(def[2], def[3]); b.setAttribute('aria-label', b.title); tools.append(b); });
    const widthLabel = el('label', 'app-paint-width-label', tr('线宽', 'Width')); const widths = el('select', 'xp-input app-paint-width'); [1, 2, 3, 5, 8, 12, 20].forEach(v => { const opt = el('option', '', String(v)); opt.value = v; widths.append(opt); }); widths.value = width; widths.addEventListener('change', () => { width = Number(widths.value); selectTool(tool); }); tools.append(widthLabel, widths);
    const viewport = el('div', 'app-paint-viewport'); viewport.append(canvas); workspace.append(tools, viewport); box.append(workspace);
    const palette = el('div', 'app-paint-palette'); const swatch = el('div', 'app-paint-swatch'); const activeColor = el('span', 'app-paint-active-color'); activeColor.style.background = color; swatch.append(activeColor); palette.append(swatch);
    const colors = el('div', 'app-paint-colors'); ['#000000', '#808080', '#800000', '#808000', '#008000', '#008080', '#000080', '#800080', '#808040', '#004040', '#0080ff', '#004080', '#8000ff', '#804000', '#ffffff', '#c0c0c0', '#ff0000', '#ffff00', '#00ff00', '#00ffff', '#0000ff', '#ff00ff', '#ffff80', '#00ff80', '#80ffff', '#8080ff', '#ff0080', '#ff8040'].forEach(c => { const b = button('', () => { color = c; activeColor.style.background = color; }, 'app-paint-color'); b.style.backgroundColor = c; b.title = c; b.setAttribute('aria-label', tr('颜色 ', 'Color ') + c); colors.append(b); }); palette.append(colors);
    const customColor = input(''); customColor.type = 'color'; customColor.value = color; customColor.title = tr('自定义颜色', 'Custom Color'); customColor.setAttribute('aria-label', customColor.title); customColor.addEventListener('input', () => { color = customColor.value; activeColor.style.background = color; }); palette.append(customColor, button(tr('清除', 'Clear'), clear), button(tr('导出 PNG', 'Export PNG'), exportPNG)); box.append(palette, bar);
    function point(event) { const rect = canvas.getBoundingClientRect(); return { x: Math.max(0, Math.min(canvas.width - 1, (event.clientX - rect.left) * canvas.width / rect.width)), y: Math.max(0, Math.min(canvas.height - 1, (event.clientY - rect.top) * canvas.height / rect.height)) }; }
    function flood(p) { const data = context.getImageData(0, 0, canvas.width, canvas.height), pixels = data.data; const x = Math.floor(p.x), y = Math.floor(p.y), index = (y * canvas.width + x) * 4; const target = pixels.slice(index, index + 4), rgb = color.match(/[a-f0-9]{2}/gi).map(h => parseInt(h, 16)); if (target[0] === rgb[0] && target[1] === rgb[1] && target[2] === rgb[2] && target[3] === 255) return; const stack = [y * canvas.width + x]; while (stack.length) { const pos = stack.pop(), i = pos * 4; if (pixels[i] !== target[0] || pixels[i + 1] !== target[1] || pixels[i + 2] !== target[2] || pixels[i + 3] !== target[3]) continue; pixels[i] = rgb[0]; pixels[i + 1] = rgb[1]; pixels[i + 2] = rgb[2]; pixels[i + 3] = 255; const cx = pos % canvas.width, cy = Math.floor(pos / canvas.width); if (cx) stack.push(pos - 1); if (cx < canvas.width - 1) stack.push(pos + 1); if (cy) stack.push(pos - canvas.width); if (cy < canvas.height - 1) stack.push(pos + canvas.width); } context.putImageData(data, 0, 0); }
    canvas.addEventListener('pointerdown', event => { if (event.button !== 0) return; event.preventDefault(); const p = point(event); if (tool === 'picker') { const rgba = context.getImageData(p.x, p.y, 1, 1).data; color = '#' + Array.from(rgba.slice(0, 3)).map(v => v.toString(16).padStart(2, '0')).join(''); activeColor.style.background = color; customColor.value = color; return; } remember(); if (tool === 'fill') { flood(p); markDirty(); return; } drawing = true; start = p; snapshot = context.getImageData(0, 0, canvas.width, canvas.height); try { canvas.setPointerCapture(event.pointerId); } catch (_) { /* The shell also forwards synthetic trackpad pointers. */ } context.strokeStyle = tool === 'eraser' ? background : color; context.fillStyle = context.strokeStyle; context.lineWidth = tool === 'eraser' ? width * 4 : tool === 'brush' ? width * 2 : width; context.beginPath(); context.arc(p.x, p.y, context.lineWidth / 2, 0, Math.PI * 2); if (['pencil', 'brush', 'eraser'].includes(tool)) context.fill(); context.beginPath(); context.moveTo(p.x, p.y); markDirty(); });
    canvas.addEventListener('pointermove', event => { const p = point(event); if (!drawing) return; if (['line', 'rect', 'ellipse'].includes(tool)) { context.putImageData(snapshot, 0, 0); context.beginPath(); if (tool === 'line') { context.moveTo(start.x, start.y); context.lineTo(p.x, p.y); } else if (tool === 'rect') context.rect(start.x, start.y, p.x - start.x, p.y - start.y); else context.ellipse((start.x + p.x) / 2, (start.y + p.y) / 2, Math.abs(p.x - start.x) / 2, Math.abs(p.y - start.y) / 2, 0, 0, Math.PI * 2); context.stroke(); } else { context.lineTo(p.x, p.y); context.stroke(); } });
    const stop = () => { drawing = false; snapshot = null; }; canvas.addEventListener('pointerup', stop); canvas.addEventListener('pointercancel', stop); canvas.addEventListener('lostpointercapture', stop);
    box.tabIndex = 0; box.addEventListener('keydown', e => { if (e.ctrlKey || e.metaKey) { if (e.key.toLowerCase() === 's') { e.preventDefault(); save(e.shiftKey); } if (e.key.toLowerCase() === 'z') { e.preventDefault(); undo(); } if (e.key.toLowerCase() === 'y') { e.preventDefault(); redo(); } } });
    win = openWindow({ id, title: tr('无标题 - 画图', 'Untitled - Paint'), icon: 'paint', width: 790, height: 520, minWidth: 420, minHeight: 350, content: box, onClose: () => { if (!dirty || allowClose) { state.delete(id); return true; } if (closePending) return false; closePending = true; choice(tr('画图', 'Paint'), tr('是否保存对图像的更改？', 'Save changes to this image?'), [{ label: tr('保存', 'Save'), value: 'save' }, { label: tr('不保存', 'Don’t Save'), value: 'discard' }, { label: tr('取消', 'Cancel'), value: 'cancel' }]).then(async answer => { closePending = false; if (answer === 'discard' || (answer === 'save' && await save(false))) { allowClose = true; win.close(); } }); return false; } }); state.set(id, { win }); selectTool(tool);
    if (fileId) { const node = fs.get(fileId); if (node) { const img = new Image(); img.onload = () => { const scale = Math.min(canvas.width / img.width, canvas.height / img.height); context.drawImage(img, 0, 0, img.width * scale, img.height * scale); win.setTitle(fs.displayName(node) + ' - ' + tr('画图', 'Paint')); }; img.src = fs.read(fileId); } } return win;
  }
  function minesweeper() { return XP.minesweeperGame.launch(); }
  function displayProperties(initialTab) {
    const id = 'display-properties'; if (state.has(id)) { const old = state.get(id); old.selectTab(initialTab || 'desktop'); old.win.focus(); return old.win; }
    const box = app('app-properties'); let win, currentTab = initialTab || 'desktop';
    let draft = { theme: XP.win12.active ? 'win12' : 'xp', win12Mode: XP.win12.mode, wallpaper: setting('wallpaper', 'bliss'), customWallpaper: setting('customWallpaper', null), stagedBackground: null, desktopColor: setting('desktopColor', '#3a6ea5'), iconSize: setting('iconSize', 'normal'), inputMode: setting('inputMode', 'direct'), pointerSpeed: Number(setting('pointerSpeed', 1)), uiScale: Number(setting('uiScale', 100)), desktopTextScale: Number(setting('desktopTextScale', 100)), desktopOrientation: setting('desktopOrientation', 'landscape'), language: XP.lang || setting('language', 'zh-CN') };
    const tabs = el('div', 'xp-tabs app-property-tabs'), panel = el('div', 'app-property-panel'); box.append(tabs, panel);
    const tabDefs = [['theme', '主题', 'Themes'], ['desktop', '桌面', 'Desktop'], ['appearance', '外观', 'Appearance'], ['input', '鼠标与输入', 'Mouse & Input'], ['language', '语言', 'Language']];
    tabDefs.forEach(def => { const b = button(tr(def[1], def[2]), () => selectTab(def[0]), 'app-property-tab'); b.dataset.tab = def[0]; tabs.append(b); });
    const footer = el('div', 'app-dialog-actions'); const applyButton = button(tr('应用(A)', 'Apply'), () => apply(false)); footer.append(button(tr('确定', 'OK'), () => apply(true)), button(tr('取消', 'Cancel'), () => win.close()), applyButton); box.append(footer);
    function formRow(label, control) { const row = el('label', 'app-setting-row'); row.append(el('span', '', label), control); return row; }
    function selectTab(name) {
      currentTab = tabDefs.some(d => d[0] === name) ? name : 'desktop'; tabs.querySelectorAll('button').forEach(b => b.classList.toggle('selected', b.dataset.tab === currentTab)); panel.replaceChildren();
      if (currentTab === 'theme' || currentTab === 'desktop' || currentTab === 'appearance') {
        const preview = el('div', 'app-display-monitor'); const screen = el('div', 'app-display-preview ' + (draft.wallpaper === 'bliss' ? 'bliss' : 'blue')); screen.style.backgroundColor = draft.wallpaper === 'blue' ? draft.desktopColor : ''; const small = el('div', 'app-display-window'); small.append(el('div', 'app-display-title', tr('活动窗口', 'Active Window')), el('div', 'app-display-content', tr('窗口文本', 'Window Text')), button(tr('确定', 'OK'), () => messageBox(tr('显示预览', 'Display Preview'), tr('这是当前主题的预览。单击“应用”以保存所选设置。', 'This is a preview of the current theme. Click Apply to save your settings.')))); screen.append(small);
        if (draft.wallpaper === 'win12') screen.style.backgroundImage = XP.win12.wallpaper(draft.win12Mode);
        if (draft.theme === 'win12') screen.dataset.mode = draft.win12Mode;
        preview.append(screen); panel.append(preview);
      }
      if (currentTab === 'theme') {
        const select = el('select', 'xp-input');
        select.setAttribute('aria-label', tr('主题', 'Theme'));
        select.append(new Option('Windows XP · Luna ' + tr('蓝色', 'Blue'), 'xp'), new Option('Windows 12', 'win12'));
        select.value = draft.theme;
        select.onchange = () => {
          draft.theme = select.value;
          if (['bliss', 'win12'].includes(draft.wallpaper)) draft.wallpaper = draft.theme === 'win12' ? 'win12' : 'bliss';
          selectTab('theme');
        };
        panel.append(formRow(tr('主题：', 'Theme:'), select));
        if (draft.theme === 'win12') {
          const mode = el('select', 'xp-input');
          mode.setAttribute('aria-label', tr('颜色模式', 'Color mode'));
          mode.append(new Option(tr('浅色', 'Light'), 'light'), new Option(tr('深色', 'Dark'), 'dark'));
          mode.value = draft.win12Mode;
          mode.onchange = () => { draft.win12Mode = mode.value; selectTab('theme'); };
          panel.append(formRow(tr('颜色模式：', 'Color mode:'), mode));
        }
        panel.append(el('p', 'app-setting-note', tr('应用主题将更新开始菜单、任务栏和窗口。自定义背景和纯色背景会保留。', 'Update Start, the taskbar and windows. Custom and solid backgrounds are preserved.')));
      }
      if (currentTab === 'desktop') {
        const wallpapers = el('div', 'app-wallpaper-list'); [['bliss', '蓝天白云 · Bliss', 'Bliss'], ['win12', 'Windows 12 · 光影', 'Windows 12 · Glow'], ['blue', '纯色背景', 'Solid Color']].forEach(w => { const b = button(tr(w[1], w[2]), () => { draft.wallpaper = w[0]; draft.stagedBackground=null; selectTab('desktop'); }, 'app-wallpaper-option' + (draft.wallpaper === w[0] ? ' selected' : '')); wallpapers.append(b); }); panel.append(formRow(tr('背景：', 'Background:'), wallpapers)); const colorInput = input(''); colorInput.type = 'color'; colorInput.value = draft.desktopColor; colorInput.addEventListener('input', () => { draft.desktopColor = colorInput.value; const preview = panel.querySelector('.app-display-preview'); if (draft.wallpaper === 'blue') preview.style.backgroundColor = draft.desktopColor; }); panel.append(formRow(tr('颜色：', 'Color:'), colorInput)); panel.append(el('p', 'app-setting-note', tr('选择纯色时使用此颜色。Bliss 壁纸按屏幕铺满。', 'The selected color is used for a solid background. Bliss fills the screen.'))); if (XP.background?.renderProperties) XP.background.renderProperties(panel,draft);
      }
      if (currentTab === 'appearance') {
        const percentControl = (key, label, min, max) => {
          const wrap = el('div', 'app-display-scale'), range = input(''), value = el('output');
          range.type = 'range'; range.min = String(min); range.max = String(max); range.step = '5';
          range.value = String(Math.max(min, Math.min(max, Number.isFinite(draft[key]) ? draft[key] : 100))); range.setAttribute('aria-label', label);
          value.textContent = range.value + '%'; range.addEventListener('input', () => { draft[key] = Number(range.value); value.textContent = range.value + '%'; });
          wrap.append(range, value); panel.append(formRow(label, wrap));
        };
        percentControl('uiScale', tr('全局 UI 缩放：', 'Global UI scale:'), 75, 150);
        percentControl('desktopTextScale', tr('全局字体大小：', 'Global text size:'), 85, 140);
        const orientation = el('select', 'xp-input'); orientation.setAttribute('aria-label', tr('桌面方向', 'Desktop orientation'));
        [['landscape', '自动横屏', 'Automatic landscape'], ['reverseLandscape', '反向横屏', 'Reverse landscape'], ['portrait', '竖屏', 'Portrait'], ['auto', '跟随设备方向', 'Follow device orientation']].forEach(([value, zh, en]) => { const option = el('option', '', tr(zh, en)); option.value = value; orientation.append(option); });
        orientation.value = draft.desktopOrientation; orientation.onchange = () => { draft.desktopOrientation = orientation.value; }; panel.append(formRow(tr('桌面方向：', 'Desktop orientation:'), orientation));
        panel.append(el('p', 'app-setting-note', tr('缩放统一作用于桌面、窗口、浏览器主页和音乐。字体可单独调整，点击“应用”立即生效。远程网页保留各网站自己的排版。', 'Scale applies to the desktop, windows, browser home and music. Text size can be adjusted separately. Click Apply to update immediately. Websites keep their own layouts.')));
        panel.append(button(tr('恢复默认缩放', 'Reset display scale'), () => { draft.uiScale = 100; draft.desktopTextScale = 100; draft.desktopOrientation = 'landscape'; selectTab('appearance'); }));
        const colorSelect = el('select', 'xp-input'); colorSelect.append(el('option', '', tr('默认（蓝色）', 'Default (Blue)'))); panel.append(formRow(tr('色彩方案：', 'Color scheme:'), colorSelect)); const sizes = el('select', 'xp-input'); [['normal', '普通（32 像素）', 'Normal (32 pixels)'], ['large', '大图标（48 像素）', 'Large (48 pixels)']].forEach(v => { const o = el('option', '', tr(v[1], v[2])); o.value = v[0]; sizes.append(o); }); sizes.value = draft.iconSize; sizes.addEventListener('change', () => { draft.iconSize = sizes.value; }); panel.append(formRow(tr('桌面图标大小：', 'Desktop icon size:'), sizes));
      }
      if (currentTab === 'input') {
        panel.append(el('h3', '', tr('选择适合您的输入方式', 'Choose how you control the pointer')), el('p', 'app-setting-note', tr('直接触控：触摸位置就是指针位置。触控板：拖动屏幕移动指针，轻触单击。', 'Direct touch places the pointer where you touch. Trackpad mode moves the pointer as you drag; tap to click.')));
        [['direct', '直接触控', 'Direct Touch'], ['trackpad', '触控板模式', 'Trackpad Mode']].forEach(mode => { const label = el('label', 'app-radio-row'), radio = input(''); radio.type = 'radio'; radio.name = id + '-input'; radio.value = mode[0]; radio.checked = draft.inputMode === mode[0]; radio.addEventListener('change', () => { if (radio.checked) draft.inputMode = mode[0]; }); label.append(radio, el('span', '', tr(mode[1], mode[2]))); panel.append(label); });
        const range = input(''); range.type = 'range'; range.min = '.4'; range.max = '3'; range.step = '.1'; range.value = String(draft.pointerSpeed); const value = el('output', '', Number(range.value).toFixed(1) + '×'); range.addEventListener('input', () => { draft.pointerSpeed = Number(range.value); value.textContent = draft.pointerSpeed.toFixed(1) + '×'; }); const speed = el('div', 'app-pointer-speed'); speed.append(el('span', '', tr('慢', 'Slow')), range, el('span', '', tr('快', 'Fast')), value); panel.append(formRow(tr('鼠标速度：', 'Pointer speed:'), speed)); panel.append(el('p', 'app-setting-note', tr('速度设置用于触控板模式。默认直接触摸使用双指轻点打开右键菜单，双击打开项目。', 'Pointer speed applies to trackpad mode. Direct touch uses a two-finger tap for context menus; double-click to open items.')));
      }
      if (currentTab === 'language') {
        panel.append(image('keyboard', 'app-settings-large-icon'), el('h3', '', tr('显示语言', 'Display Language')), el('p', 'app-setting-note', tr('选择界面语言。应用更改后桌面会重新加载，请先保存打开的文件。', 'Choose the display language. Applying this change reloads the desktop. Save your open files first.')));
        const languages = el('select', 'xp-input'); [['zh-CN', '简体中文'], ['en', 'English']].forEach(l => { const o = el('option', '', l[1]); o.value = l[0]; languages.append(o); }); languages.value = draft.language; languages.addEventListener('change', () => { draft.language = languages.value; }); panel.append(formRow(tr('语言：', 'Language:'), languages));
      }
    }
    async function apply(close) {
      if (draft.language !== (XP.lang || 'zh-CN') && !XP.setLanguage) { const answer = await choice(tr('更改显示语言', 'Change Display Language'), tr('语言更改需要重新加载桌面。请先保存打开的文件。现在重新加载吗？', 'Changing language reloads the desktop. Save open files first. Reload now?'), [{ label: tr('重新加载', 'Reload'), value: true }, { label: tr('取消', 'Cancel'), value: false }]); if (!answer) return; }
      try { if (XP.background?.commit) await XP.background.commit(draft); ['theme', 'win12Mode', 'wallpaper', 'desktopColor', 'iconSize', 'inputMode', 'pointerSpeed', 'uiScale', 'desktopTextScale', 'desktopOrientation'].forEach(key => saveSetting(key, draft[key])); if (XP.applySettings) XP.applySettings(); if (draft.language !== (XP.lang || 'zh-CN')) { if (XP.setLanguage) XP.setLanguage(draft.language); else { saveSetting('language', draft.language); location.reload(); } return; } if (close) win.close(); else notify(tr('显示属性', 'Display Properties'), tr('设置已保存并应用。', 'Settings have been saved and applied.')); } catch (e) { handleError(e); }
    }
    win = openWindow({ id, title: tr('显示 属性', 'Display Properties'), icon: 'display', width: 475, height: 520, minWidth: 400, minHeight: 460, resizable: false, content: box, onClose: () => state.delete(id) }); state.set(id, { win, selectTab });
    win.setThemeMode = mode => { draft.win12Mode = mode; if (['theme', 'desktop', 'appearance'].includes(currentTab)) selectTab(currentTab); };
    selectTab(currentTab); return win;
  }
  function controlPanel() {
    if(XP.features)return XP.features.open('control');
    const id = 'control'; if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-control-panel'); let win;
    box.append(menubar([{ label: tr('文件(F)', 'File'), items: [{ label: tr('关闭', 'Close'), action: () => win.close() }] }, { label: tr('查看(V)', 'View'), items: [{ label: tr('经典视图', 'Classic View'), checked: true, action: () => grid.focus() }] }, { label: tr('帮助(H)', 'Help'), items: [{ label: tr('帮助和支持', 'Help and Support'), action: helpApp }] }]));
    const header = el('div', 'app-control-heading'); header.append(image('control', 'app-settings-large-icon'), el('div', '', tr('选择一个设置来更改计算机的外观和行为', 'Choose a setting to customize the look and behavior of your computer'))); box.append(header);
    const grid = el('div', 'app-control-grid'); grid.tabIndex = 0;
    const choices = [['display', '显示', 'Display', 'desktop'], ['mouse', '鼠标与输入方式', 'Mouse & Input', 'input'], ['keyboard', '区域和语言选项', 'Regional and Language Options', 'language'], ['settings', '桌面图标大小', 'Desktop Icon Size', 'appearance']];
    choices.forEach(c => grid.append(labeledIcon(c[0], tr(c[1], c[2]), () => displayProperties(c[3]), 'app-control-item')));
    grid.append(labeledIcon('volume', tr('声音和音频设备', 'Sounds and Audio Devices'), () => XP.music?.open?.(), 'app-control-item'), labeledIcon('computer', tr('系统', 'System'), aboutApp, 'app-control-item'), labeledIcon('folder', tr('文件和文件夹', 'Files and Folders'), () => explorer('__computer__'), 'app-control-item'), labeledIcon('help', tr('帮助和支持', 'Help and Support'), helpApp, 'app-control-item'));
    if (XP.nativeAvailable && XP.openSystemApp) [['settings', 'Android 系统设置', 'Android Settings', 'settings'], ['user', '电话拨号盘', 'Phone Dialer', 'dialer'], ['ie', '系统浏览器', 'System Browser', 'browser'], ['folder', '导入设备文件', 'Import Device Files', 'files']].forEach(item => grid.append(labeledIcon(item[0], tr(item[1], item[2]), () => XP.openSystemApp(item[3]), 'app-control-item')));
    box.append(grid, status(tr('设置保存在此设备上。', 'Settings are saved on this device.')));
    win = openWindow({ id, title: tr('控制面板', 'Control Panel'), icon: 'control', width: 650, height: 460, minWidth: 410, minHeight: 300, content: box, onClose: () => state.delete(id) }); state.set(id, { win }); return win;
  }
  function openSourceLicenses() {
    const id = 'open-source-licenses';
    if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-about');
    const heading = el('h3', '', tr('视频播放兼容性', 'Video Playback Compatibility'));
    const intro = el('p', 'app-about-note', tr('视频播放器使用 Android 平台 MediaPlayer 和设备提供的解码器，不附带 LibVLC 或第三方 codec。', 'The video player uses Android platform MediaPlayer and codecs provided by the device. It does not bundle LibVLC or third-party codecs.'));
    const output = el('p', 'app-license-text', tr('可播放的容器、视频/音频编码、字幕轨和硬件加速能力取决于 Android 版本、设备厂商和文件本身。常见格式并不代表所有设备都支持；DRM、损坏文件、异常封装和不受支持的轨道会显示实际错误。外挂字幕目前只接受 SRT 和 WebVTT；ASS、SSA、IDX、SUB 会被明确拒绝。MX Player Pro 2.12.6 仅作为静态功能参考，没有移植其实现或资源。', 'Container, video/audio codecs, subtitle tracks, and hardware acceleration depend on the Android version, device vendor, and file. A common extension does not guarantee support on every device; DRM, damaged files, unusual containers, and unsupported tracks report an actual error. External subtitles currently accept SRT and WebVTT only; ASS, SSA, IDX, and SUB are rejected. MX Player Pro 2.12.6 was used only as a static feature reference; its implementation and assets were not transplanted.'));
    const actions = el('div', 'app-dialog-actions');
    let win;
    actions.append(button(tr('关闭', 'Close'), () => win.close()));
    box.append(heading, intro, output, actions);
    win = openWindow({ id, title: tr('视频播放兼容性', 'Video Playback Compatibility'), icon: 'computer', width: 700, height: 460, minWidth: 430, minHeight: 320, content: box, onClose: () => state.delete(id) });
    state.set(id, { win });
    return win;
  }
  function aboutApp() {
    if (XP.win12?.active) return XP.win12.about();
    const id = 'about'; const box = app('app-about'); box.append(el('div', 'app-about-brand', 'winoid'), el('div', 'app-about-subtitle', 'Microsoft® Windows® XP ' + tr('风格桌面', 'Style Desktop'))); const info = el('div', 'app-about-info'); info.append(image('computer', 'app-about-icon'), el('div', '', tr('winoid\n本地桌面 · Luna 风格 · 版本 1.0', 'winoid\nLocal Desktop · Luna Style · Version 1.0'))); box.append(info, el('hr'), el('p', '', tr('本环境运行在 Android 上，是对经典 Windows XP 外观与交互的致敬。它并不是 Windows 操作系统，也不能运行 Windows 原版 EXE 程序。', 'This environment runs on Android and pays tribute to the look and interaction of classic Windows XP. It is not the Windows operating system and cannot run original Windows EXE programs.')), el('p', 'app-about-note', tr('文件、绘画和设置保存在应用本地存储中。Android 网页直接显示在 XP 桌面的 LinBrowser 窗口内；浏览器预览通过 HTTPS 外部链接打开。品牌及图标归其各自权利人所有。', 'Files, drawings, and settings are saved in app-local storage. Android websites appear directly inside the XP desktop LinBrowser window; browser preview opens HTTPS external links. Brands and icons belong to their respective owners.'))); const actions = el('div', 'app-dialog-actions'); let win; actions.append(button(tr('视频播放兼容性', 'Video Playback Compatibility'), () => openSourceLicenses()), button(tr('确定', 'OK'), () => win.close())); box.append(actions); win = openWindow({ id, title: tr('关于 winoid', 'About winoid'), icon: 'computer', width: 485, height: 400, minWidth: 370, minHeight: 330, resizable: false, content: box }); return win;
  }
  function helpApp() {
    const id = 'help'; const box = app('app-help'); let win;
    const header = el('div', 'app-help-header'); header.append(image('help', 'app-settings-large-icon'), el('div', '', tr('帮助和支持中心', 'Help and Support Center'))); box.append(header);
    const body = el('div', 'app-help-body'); const topics = [
      ['欢迎使用', 'Welcome', '这是运行于 Android 的 XP 风格本地体验环境，并非 Windows 操作系统，不支持原版 EXE 程序。', 'This is a local XP-style experience on Android, not the Windows operating system. Original EXE programs are not supported.'],
      ['桌面与窗口', 'Desktop and Windows', '双击桌面图标打开项目。拖动标题栏移动窗口，拖动窗口边缘调整大小。任务栏用于切换或最小化应用。右键或双指轻点显示上下文菜单。', 'Double-click desktop icons to open items. Drag a title bar to move a window, or drag its edges to resize. Use the taskbar to switch or minimize apps. Right-click or tap with two fingers for a context menu.'],
      ['保存和管理文件', 'Save and Manage Files', '资源管理器支持新建、重命名、删除和还原。记事本和画图可保存到虚拟文件系统。文件保存在应用本地存储内；清除应用数据会删除文件。重要内容请使用“导出”保存到设备。', 'Explorer supports creating, renaming, deleting, and restoring items. Notepad and Paint save to the virtual file system in app-local storage. Clearing app data deletes these files. Use Export to save important work to your device.'],
      ['手机主存储（D:）', 'Phone Storage (D:)', '在“我的电脑”的硬盘驱动器分组中打开 D:，明确点击授权后，选择可访问的手机子目录。Android 11 及更新版本可能不允许授权整个主存储根目录或 Android/data、Android/obb。目录与文本、图像、音视频预览均留在 XP 桌面内；D: 通过“所有文件访问”授权可管理共享存储，未授权可使用应用文件夹；Android 保护目录仍受限制。未授权时不会显示虚构文件。', 'Open D: under Hard Disk Drives in My Computer, then explicitly authorize an accessible phone subfolder. Android 11 and later may restrict the full storage root and Android/data or Android/obb. Directory browsing and text, image, audio, and video previews stay inside XP. D: can manage shared storage after All files access is granted, with an app-folder fallback. Android-protected directories remain restricted. No simulated phone files are shown.'],
      ['输入方式与语言', 'Input and Language', '在“控制面板 → 鼠标与输入方式”切换直接触控或触控板模式，并调整指针速度。显示属性还可选择壁纸、图标大小和中英文语言。切换语言将重新加载，请先保存文件。', 'Use Control Panel → Mouse & Input to choose direct touch or trackpad and adjust pointer speed. Display Properties also offers wallpaper, icon size, and Chinese or English. Changing language reloads the desktop; save files first.'],
      ['网络和 Internet', 'Networking and Internet', 'LinBrowser 在 Android 版本中直接在 XP 桌面窗口内显示 HTTP(S) 网页，支持标签、导航、收藏夹和历史。网页使用隔离的 Android WebView，不提供 Internet Explorer 或 ActiveX 兼容性。浏览器预览仅支持 HTTPS 外部链接。网上邻居不连接网络共享。', 'LinBrowser shows HTTP(S) websites directly inside the XP desktop window on Android, with tabs, navigation, Favorites, and History. Remote content uses an isolated Android WebView without Internet Explorer or ActiveX compatibility. Browser preview supports HTTPS external links only. Network Places does not connect to network shares.'],
      ['运行与命令提示符', 'Run and Command Prompt', '运行支持 notepad、explorer、calc、mspaint、winmine、cmd、control、winver、iexplore 和 wmplayer。命令提示符支持 help、dir、cd、type、cls、ver、start；操作仅限虚拟文件系统。', 'Run supports notepad, explorer, calc, mspaint, winmine, cmd, control, winver, iexplore, and wmplayer. Command Prompt supports help, dir, cd, type, cls, ver, and start, operating only on the virtual file system.']
    ]; topics.forEach(topic => { const section = el('section', 'app-help-topic'); section.append(el('h3', '', tr(topic[0], topic[1])), el('p', '', tr(topic[2], topic[3]))); body.append(section); });
    const links = el('div', 'app-help-links'); links.append(labeledIcon('control', tr('打开控制面板', 'Open Control Panel'), controlPanel), labeledIcon('documents', tr('阅读欢迎文档', 'Read the Welcome Document'), () => notepad({ fileId: 'welcome' })), labeledIcon('computer', tr('关于此环境', 'About this Environment'), aboutApp)); body.append(links); box.append(body);
    win = openWindow({ id, title: tr('帮助和支持', 'Help and Support'), icon: 'help', width: 680, height: 510, minWidth: 370, minHeight: 300, content: box }); return win;
  }
  function safeExternal(url, onFailure, onHandoff) {
    let value = String(url || '').trim(); if (!value) return false;
    const native = !!XP.nativeAvailable;
    const fail = message => { onFailure?.(); messageBox(tr('打开网页', 'Open Website'), message, { icon: 'warning' }); return false; };
    if (/[\u0000-\u001f\u007f]/.test(value)) return fail(tr('网址包含无效字符。', 'The address contains invalid characters.'));
    if (!/^[a-z][a-z\d+.-]*:/i.test(value)) value = 'https://' + value;
    let parsed; try { parsed = new URL(value); if (!(native ? ['http:', 'https:'].includes(parsed.protocol) : parsed.protocol === 'https:') || !parsed.hostname || parsed.username || parsed.password) throw new Error(); } catch (_) { return fail(native ? tr('请输入有效的 http:// 或 https:// 网址，不要包含用户名或密码。', 'Enter a valid http:// or https:// address without a username or password.') : tr('浏览器预览仅支持 HTTPS 外部链接。请输入有效的 https:// 网址，不要包含用户名或密码。', 'Browser preview supports HTTPS external links only. Enter a valid https:// address without a username or password.')); }
    if (native) {
      try { internetExplorer({ url: parsed.href }); onHandoff?.(parsed.href); return true; }
      catch (_) { return fail(tr('无法打开 XP 窗口内的网页，请重试。', 'Could not open the website in the XP window. Try again.')); }
    }
    if (XP.openExternal) { XP.openExternal(parsed.href); onHandoff?.(parsed.href); return true; }
    const opened = window.open(parsed.href, '_blank', 'noopener,noreferrer'); if (!opened) return fail(tr('浏览器阻止了外部窗口。请允许弹出窗口后重试。', 'Your browser blocked the external window. Allow pop-ups and try again.')); onHandoff?.(parsed.href); return true;
  }
  function internetExplorer(args) {
    const id = 'iexplore';
    if (state.has(id)) { const previous = state.get(id); previous.win.focus(); if (args?.url) previous.setURL(args.url); return previous.win; }
    const native = !!XP.nativeAvailable, box = app('app-ie');
    let win, host = null, browserState = null, closed = false, tabsSignature = '';
    const address = input('about:home'); address.setAttribute('aria-label', tr('地址', 'Address'));
    address.placeholder = native ? 'https:// / http://' : 'https://'; address.autocomplete = 'off'; address.spellcheck = false;
    const bar = status(native ? tr('正在连接窗口内网页控件…', 'Connecting the embedded browser…') : tr('浏览器预览 · HTTPS 网页在外部浏览器中打开', 'Browser preview · HTTPS websites open in your external browser'));
    const viewport = el('div', 'app-ie-viewport'); viewport.tabIndex = 0; viewport.setAttribute('aria-label', tr('网页内容', 'Web content'));
    const portal = el('div', 'app-ie-portal'), remote = el('div', 'app-ie-remote', tr('正在加载网页…', 'Loading website…')); remote.hidden = true;
    const tabs = el('div', 'app-ie-tabs'); tabs.setAttribute('role', 'tablist'); tabs.setAttribute('aria-label', tr('浏览器标签页', 'Browser tabs'));
    const progress = el('div', 'app-ie-progress'), progressFill = el('div', 'app-ie-progress-fill'); progress.append(progressFill); progress.hidden = true;
    const current = () => browserState?.tabs?.find(tab => String(tab.id) === String(browserState.activeTabId));
    const command = (action, fields = {}) => host ? host.action(action, fields) : Promise.resolve(null);
    function failure(error) {
      if (closed) return;
      bar.textContent = tr('网页控件不可用：', 'Browser unavailable: ') + String(error?.message || error || '');
      remote.textContent = tr('无法加载网页。请重试或返回主页。', 'Could not load the website. Try again or return Home.');
    }
    function home() { if (native && host) command('home'); else { address.value = 'about:home'; portal.hidden = false; remote.hidden = true; bar.textContent = tr('完成 · 本地主页', 'Done · Local home page'); } }
    function visit(value = address.value) {
      const raw = String(value || ''), entered = raw.trim(); if (!entered) return;
      if (/^about:(home|blank)$/i.test(entered)) { home(); return; }
      let parsed;
      try {
        if (raw.length > 4096 || /[\u0000-\u001f\u007f\\]/.test(raw)) throw new Error();
        parsed = new URL(/^[a-z][a-z\d+.-]*:/i.test(entered) ? entered : 'https://' + entered);
        if (!(native ? ['http:', 'https:'].includes(parsed.protocol) : parsed.protocol === 'https:') || !parsed.hostname || parsed.username || parsed.password || parsed.hostname.toLowerCase() === 'appassets.androidplatform.net') throw new Error();
      } catch (_) {
        messageBox(tr('无法打开地址', 'Cannot Open Address'), native ? tr('请输入有效的 HTTP 或 HTTPS 网址，不要包含用户名、密码或无效字符。', 'Enter a valid HTTP or HTTPS address without a username, password, or invalid characters.') : tr('浏览器预览仅支持 HTTPS 外部链接。', 'Browser preview supports HTTPS external links only.'), { icon: 'warning' }); return;
      }
      address.value = parsed.href; address.blur();
      if (native) {
        if (!host) { failure(tr('缺少原生网页桥接，请更新应用。', 'The native browser bridge is missing. Update the app.')); return; }
        bar.textContent = tr('正在加载：', 'Loading: ') + parsed.href;
        command('navigate', { url: parsed.href });
      } else safeExternal(parsed.href, () => { if (!closed) bar.textContent = tr('未能打开网址', 'Could not open address'); }, href => { if (!closed) bar.textContent = tr('已请求外部浏览器打开：', 'Requested in your external browser: ') + href; });
    }
    async function showSaved(kind) {
      if (!host || closed) return;
      const result = await command('saved', { kind }); if (!result || closed) return;
      const pages = Array.isArray(result.pages) ? result.pages.slice(0, kind === 'history' ? 300 : 100) : [];
      const label = kind === 'history' ? tr('历史记录', 'History') : tr('收藏夹', 'Favorites');
      const content = app('app-ie-saved'), list = el('div', 'app-ie-saved-list');
      if (!pages.length) list.append(el('div', 'app-empty', tr('暂无记录。', 'No saved pages.')));
      let dialog;
      pages.forEach(page => {
        const item = button('', () => { dialog.close(); win.focus(); visit(String(page.url || '')); }, 'app-ie-saved-item');
        item.append(image(kind === 'history' ? 'ie' : 'folder'), el('strong', '', String(page.title || page.url || '')), el('span', '', String(page.url || '')));
        list.append(item);
      });
      const actions = el('div', 'app-dialog-actions');
      const clear = button(tr('清空…', 'Clear…'), async () => {
        const confirmed = await choice(tr('清空', 'Clear') + label, tr('确定清空全部记录？此操作无法撤销。', 'Clear all entries? This cannot be undone.'), [{ label: tr('取消', 'Cancel'), value: false }, { label: tr('清空', 'Clear'), value: true }]);
        if (!confirmed || closed) return;
        const cleared = await command('clearSaved', { kind });
        if (cleared && !closed) { dialog.close(); showSaved(kind); }
      }); clear.disabled = !pages.length;
      actions.append(clear, button(tr('关闭', 'Close'), () => dialog.close())); content.append(list, actions);
      dialog = openWindow({ id: uid('browser-saved'), title: label, icon: 'ie', width: 510, height: 370, minWidth: 320, minHeight: 230, modal: true, content });
    }
    const information = () => messageBox(tr('关于 LinBrowser', 'About LinBrowser'), native ? tr('真实网页直接显示在此 XP 窗口内，标签和工具栏由本地桌面绘制。网页使用隔离的 Android WebView，没有桌面原生桥接或文件权限。最多 8 个标签、100 个书签和 300 条历史。暂不支持上传下载、Cookie 登录、HTTP 身份验证或关闭后恢复标签；不提供 IE、Trident 或 ActiveX 兼容性。', 'Real websites appear inside this XP window, with local tabs and toolbars. Remote content uses an isolated Android WebView without the desktop native bridge or file permissions. Limits: 8 tabs, 100 bookmarks, and 300 history entries. Uploads, downloads, cookie sign-ins, HTTP authentication, and restoring closed sessions are unavailable. IE, Trident, and ActiveX compatibility are not provided.') : tr('这是浏览器预览。真实网页仅通过 HTTPS 外部链接打开，不会嵌入此窗口。Android 版本支持窗口内网页。', 'This is a browser preview. Real websites open only through external HTTPS links and are not embedded in this window. The Android app supports embedded browsing.'));
    const menuBar = menubar([
      { label: tr('文件(F)', 'File'), items: () => [{ label: tr('新建标签页', 'New Tab'), disabled: !host || (browserState?.tabs?.length || 0) >= 8, action: () => command('newTab') }, { label: tr('打开网址…', 'Open Address…'), action: () => { address.focus(); address.select(); } }, { label: tr('关闭标签页', 'Close Tab'), disabled: !host, action: () => command('closeTab', { tabId: current()?.id }) }, { separator: true }, { label: tr('关闭窗口', 'Close Window'), action: () => win.close() }] },
      { label: tr('编辑(E)', 'Edit'), items: [{ label: tr('选择地址', 'Select Address'), action: () => { address.focus(); address.select(); } }] },
      { label: tr('查看(V)', 'View'), items: () => [{ label: tr('后退', 'Back'), disabled: !current()?.canGoBack, action: () => command('back') }, { label: tr('前进', 'Forward'), disabled: !current()?.canGoForward, action: () => command('forward') }, { label: tr('刷新', 'Refresh'), disabled: !host || current()?.home !== false, action: () => command('reload') }, { label: tr('停止', 'Stop'), disabled: !current()?.loading, action: () => command('stop') }, { label: tr('主页', 'Home'), action: home }] },
      { label: tr('收藏(A)', 'Favorites'), items: () => [{ label: tr('添加／移除收藏', 'Toggle Bookmark'), disabled: !host || current()?.home !== false, action: () => command('bookmark') }, { label: tr('整理收藏夹…', 'Organize Favorites…'), disabled: !host, action: () => showSaved('bookmarks') }, { label: tr('历史记录…', 'History…'), disabled: !host, action: () => showSaved('history') }] },
      { label: tr('工具(T)', 'Tools'), items: [{ label: tr('Internet 选项', 'Internet Options'), action: information }] },
      { label: tr('帮助(H)', 'Help'), items: [{ label: tr('关于 LinBrowser', 'About LinBrowser'), action: information }] }
    ]);
    const toolbar = el('div', 'app-toolbar app-ie-toolbar');
    const back = button('← ' + tr('后退', 'Back'), () => command('back'), 'app-toolbar-button');
    const forward = button('→', () => command('forward'), 'app-toolbar-button'); forward.title = tr('前进', 'Forward'); forward.setAttribute('aria-label', forward.title);
    const refresh = labeledIcon('ie', tr('刷新', 'Refresh'), () => current()?.home === false ? command('reload') : home(), 'app-toolbar-button');
    const stop = button('× ' + tr('停止', 'Stop'), () => command('stop'), 'app-toolbar-button');
    const favorite = labeledIcon('favorites', tr('收藏', 'Bookmark'), () => command('bookmark'), 'app-toolbar-button');
    const saved = button(tr('收藏夹', 'Favorites'), () => showSaved('bookmarks'), 'app-toolbar-button');
    const history = button(tr('历史', 'History'), () => showSaved('history'), 'app-toolbar-button');
    const newTab = button('＋', () => command('newTab'), 'app-toolbar-button'); newTab.title = tr('新建标签页', 'New Tab'); newTab.setAttribute('aria-label', newTab.title);
    toolbar.append(back, forward, stop, refresh, labeledIcon('computer', tr('主页', 'Home'), home, 'app-toolbar-button'), labeledIcon('search', tr('搜索', 'Search'), async () => { const query = await askText(tr('搜索 Internet', 'Search the Internet'), tr('搜索内容：', 'Search for:'), ''); if (query && !closed) visit('https://www.bing.com/search?q=' + encodeURIComponent(query)); }, 'app-toolbar-button'), favorite, saved, history, newTab);
    const addressForm = el('form', 'app-addressbar'); const go = button(tr('转到', 'Go')); go.type = 'submit'; addressForm.append(el('label', '', tr('地址(D)', 'Address')), image('ie'), address, go); addressForm.addEventListener('submit', event => { event.preventDefault(); visit(); });
    box.append(menuBar, toolbar, addressForm, tabs, progress);
    const hero = el('div', 'app-ie-hero'); hero.append(image('ie', 'app-ie-hero-icon'), el('div', '', tr('欢迎使用 LinBrowser', 'Welcome to LinBrowser')));
    portal.append(hero, el('h2', '', tr('熟悉的窗口，全新的体验。', 'A familiar window. A fresh experience.')), el('p', '', native ? tr('输入 HTTP 或 HTTPS 网址，直接在这个 XP 窗口内浏览真实网站。使用标签页切换网站，或从收藏夹和历史记录继续浏览。网页由 Android WebView 渲染，不提供旧版 IE 或 ActiveX 兼容性。', 'Enter an HTTP or HTTPS address to browse real websites inside this XP window. Switch sites with tabs, or continue from Favorites and History. Android WebView renders websites; legacy IE and ActiveX compatibility are not provided.') : tr('这是浏览器预览。输入 HTTPS 网址后会打开外部浏览器；网页不会嵌入这个窗口。Android 应用支持在此窗口内浏览。', 'This is a browser preview. HTTPS addresses open in your external browser, outside this window. The Android app supports browsing inside this window.')));
    const links = el('div', 'app-ie-home-links'); links.append(button('Wikipedia', () => visit('https://www.wikipedia.org')), button('Bing', () => visit('https://www.bing.com'))); portal.append(links);
    const tiles = el('div', 'app-ie-tiles'); [['documents', '打开我的文档', 'Open My Documents', () => explorer('documents')], ['help', '了解使用方法', 'Learn How to Use', helpApp], ['control', '个性化我的桌面', 'Personalize My Desktop', controlPanel]].forEach(item => tiles.append(labeledIcon(item[0], tr(item[1], item[2]), item[3], 'app-ie-tile'))); portal.append(tiles, el('div', 'app-ie-footer', 'LinBrowser · ' + tr('本地主页', 'Local Home'))); viewport.append(portal, remote); box.append(viewport, bar);
    function render(next) {
      if (closed) return;
      browserState = next; const tab = current(), isHome = !tab || tab.home !== false, reference = next.mode === 'reference';
      box.classList.toggle('app-ie-reference', reference);
      menuBar.hidden = toolbar.hidden = addressForm.hidden = tabs.hidden = progress.hidden = reference;
      portal.hidden = reference || !isHome; remote.hidden = reference || isHome;
      viewport.dataset.remote = String(reference || !isHome);
      bar.hidden = reference;
      if (document.activeElement !== address) address.value = isHome ? 'about:home' : String(tab.url || '');
      back.disabled = !tab?.canGoBack; forward.disabled = !tab?.canGoForward; stop.disabled = !tab?.loading; favorite.disabled = isHome; saved.disabled = history.disabled = false; newTab.disabled = next.tabs.length >= 8;
      favorite.classList.toggle('selected', !!tab?.bookmarked); favorite.title = tab?.bookmarked ? tr('移除收藏', 'Remove Bookmark') : tr('添加收藏', 'Add Bookmark'); favorite.setAttribute('aria-label', favorite.title);
      progress.hidden = reference || !tab?.loading; progressFill.style.width = Math.max(0, Math.min(100, Number(tab?.progress) || 0)) + '%';
      remote.textContent = tab?.loading ? tr('正在加载网页…', 'Loading website…') : tr('网页显示区域', 'Website content');
      bar.textContent = isHome ? tr('完成 · 本地主页', 'Done · Local home page') : (tab.loading ? tr('正在加载：', 'Loading: ') : tr('完成：', 'Done: ')) + String(tab.url || '');
      win.setTitle((isHome ? tr('欢迎使用 LinBrowser', 'Welcome to LinBrowser') : String(tab.title || tab.url || tr('网页', 'Website'))) + ' - LinBrowser');
      const signature = JSON.stringify([next.activeTabId, next.tabs.map(item => [item.id, item.title, item.home])]);
      if (signature !== tabsSignature) {
        tabsSignature = signature; tabs.replaceChildren();
        next.tabs.slice(0, 8).forEach(item => {
          const group = el('div', 'app-ie-tab'); const active = String(item.id) === String(next.activeTabId);
          const select = button(item.home ? tr('主页', 'Home') : String(item.title || item.url || tr('新标签页', 'New Tab')), () => command('selectTab', { tabId: item.id }), 'app-ie-tab-select');
          select.setAttribute('role', 'tab'); select.setAttribute('aria-selected', String(active)); group.classList.toggle('selected', active);
          const close = button('×', () => command('closeTab', { tabId: item.id }), 'app-ie-tab-close'); close.title = tr('关闭标签页', 'Close Tab'); close.setAttribute('aria-label', close.title);
          group.append(select, close); tabs.append(group);
        });
      }
    }
    for (const control of [back, forward, stop, favorite, saved, history, newTab]) control.disabled = true;
    if (!native) { tabs.append(el('span', 'app-ie-preview-tab', tr('本地主页 · 浏览器预览', 'Local Home · Browser Preview'))); }
    win = openWindow({ id, title: tr('欢迎使用 LinBrowser', 'Welcome to LinBrowser') + ' - LinBrowser', icon: 'ie', width: 800, height: 570, minWidth: 410, minHeight: 350, content: box,
      onDesktopFullscreenChanged: enabled => {
        if (!closed && host?.sessionId) host.action('setFullscreen', { fullscreen: !!enabled }).catch(() => {});
      },
      onBack: () => { if (current()?.canGoBack) { command('back'); return true; } if (current()?.home === false) { home(); return true; } return false; },
      onClose: () => { closed = true; host?.destroy(); state.delete(id); }
    });
    state.set(id, { win, setURL: visit });
    if (native) {
      if (window.XPBrowserHost?.create) host = window.XPBrowserHost.create({ win, viewport, onState: render, onError: failure });
      else failure(tr('缺少窗口内网页控件。', 'Embedded browser component missing.'));
    }
    if (args?.url) visit(args.url);
    return win;
  }
  function tokenizeCommand(value) { const result = [], re = /"([^"]*)"|'([^']*)'|(\S+)/g; let match; while ((match = re.exec(value))) result.push(match[1] !== undefined ? match[1] : match[2] !== undefined ? match[2] : match[3]); return result; }
  function runCommand(value) {
    const parts = tokenizeCommand(String(value).trim()), command = (parts.shift() || '').toLowerCase().replace(/\.exe$/, ''), argument = parts.join(' ');
    if (!command) return false;
    const mapped = { notepad: 'notepad', explorer: 'explorer', calc: 'calculator', calculator: 'calculator', mspaint: 'paint', paint: 'paint', winmine: 'minesweeper', minesweeper: 'minesweeper', cmd: 'cmd', control: 'control', winver: 'about', iexplore: 'iexplore', wmplayer: 'media', help: 'help', sol: 'solitaire', solitaire: 'solitaire', freecell: 'freecell', mshearts: 'hearts', hearts: 'hearts', spider: 'spider', pinball: 'pinball', games: 'games' };
    if (/^https?:\/\//i.test(value)) return safeExternal(value);
    if (!mapped[command]) { const node = fs.resolve(value); if (node) { openFile(node); return true; } return false; }
    if (mapped[command] === 'notepad' && argument) { const node = fs.resolve(argument, 'documents'); if (node && node.type === 'file') notepad({ fileId: node.id }); else { messageBox(tr('记事本', 'Notepad'), tr('找不到指定文件：', 'File not found: ') + argument); return false; } }
    else if (mapped[command] === 'explorer' && argument) { const node = fs.resolve(argument); if (node) explorer(node.id); else { messageBox(tr('资源管理器', 'Explorer'), tr('找不到指定文件夹：', 'Folder not found: ') + argument); return false; } }
    else if (mapped[command] === 'iexplore' && argument) internetExplorer({ url: argument });
    else XP.launch(mapped[command]); return true;
  }
  function runDialog() {
    const id = 'run'; const box = app('app-run'); let win;
    const row = el('div', 'app-run-instructions'); row.append(image('run', 'app-dialog-icon'), el('p', '', tr('请输入程序、文件夹、文档或 Internet 资源的名称，系统将为您打开它。', 'Type the name of a program, folder, document, or Internet resource, and it will be opened for you.'))); box.append(row);
    const field = input(''); field.placeholder = tr('例如：notepad', 'Example: notepad'); const label = el('label', 'app-run-input'); label.append(el('span', '', tr('打开(O)：', 'Open:')), field); box.append(label);
    box.append(el('p', 'app-run-note', tr('支持本地内置命令，不运行 Windows EXE 程序。', 'Supports built-in local commands; does not run Windows EXE programs.')));
    const actions = el('div', 'app-dialog-actions'); const execute = () => { const value = field.value.trim(); if (!value) return; if (runCommand(value)) win.close(); else messageBox(tr('运行', 'Run'), tr('找不到“', 'Cannot find “') + value + tr('”。请检查名称后重试。', '”. Check the name and try again.'), { icon: 'error' }); };
    actions.append(button(tr('确定', 'OK'), execute), button(tr('取消', 'Cancel'), () => win.close()), button(tr('浏览(B)…', 'Browse…'), async () => { const node = await filePicker({ save: false }); if (node) { field.value = '"' + fs.path(node.id) + '"'; } })); box.append(actions);
    field.addEventListener('keydown', e => { if (e.key === 'Enter') execute(); if (e.key === 'Escape') win.close(); });
    win = openWindow({ id, title: tr('运行', 'Run'), icon: 'run', width: 450, height: 260, minWidth: 350, minHeight: 245, resizable: false, content: box }); setTimeout(() => field.focus(), 30); return win;
  }
  function commandPrompt() {
    const id = 'cmd'; if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-cmd'); let cwd = 'root', history = [], historyIndex = 0, win;
    const output = el('div', 'app-cmd-output'); output.setAttribute('role', 'log'); output.setAttribute('aria-live', 'polite');
    const form = el('form', 'app-cmd-form'), prompt = el('span', 'app-cmd-prompt'), command = input('', 'app-cmd-input'); command.autocomplete = 'off'; command.autocapitalize = 'off'; command.spellcheck = false; command.setAttribute('aria-label', tr('输入命令', 'Enter a command')); form.append(prompt, command); box.append(output, form);
    function print(text) { output.append(el('div', 'app-cmd-line', text)); if (output.childNodes.length > 500) output.firstChild.remove(); box.scrollTop = box.scrollHeight; }
    function refreshPrompt() { if (!fs.get(cwd) || isTrashed(rawNode(cwd))) cwd = 'root'; prompt.textContent = fs.path(cwd) + '>'; }
    const help = () => print(tr('可用命令：\nHELP       显示此帮助\nDIR [路径] 列出虚拟目录内容\nCD [路径]  切换目录（支持 ..）\nTYPE 文件  显示文本文件内容\nCLS        清空屏幕\nVER        显示环境版本\nSTART 命令 打开内置应用、文件或网址\nECHO 文本  显示文本\nEXIT       关闭窗口\n\n仅操作本地虚拟文件系统，不执行系统命令或 Windows EXE。', 'Available commands:\nHELP        Show this help\nDIR [path]  List a virtual directory\nCD [path]   Change directory (supports ..)\nTYPE file   Show a text file\nCLS         Clear the screen\nVER         Show environment version\nSTART cmd   Open a built-in app, file or URL\nECHO text   Display text\nEXIT        Close this window\n\nOperates only on the local virtual file system; does not execute system commands or Windows EXE files.'));
    function execute(line) {
      const parts = tokenizeCommand(line), cmd = (parts.shift() || '').toLowerCase(), arg = parts.join(' '); if (!cmd) return;
      if (cmd === 'help' || cmd === '?') help();
      else if (cmd === 'cls') output.replaceChildren();
      else if (cmd === 'ver') print(tr('Android XP 体验环境 [版本 1.0]\n本环境不是原版 Windows，不支持 Windows EXE 程序。', 'Android XP Experience [Version 1.0]\nThis environment is not the original Windows and cannot run Windows EXE programs.'));
      else if (cmd === 'echo') print(arg);
      else if (cmd === 'exit') win.close();
      else if (cmd === 'cd' || cmd === 'chdir') { if (!arg) print(fs.path(cwd)); else { const node = fs.resolve(arg.replace(/^\/d\s+/i, ''), cwd); if (!node || node.type !== 'folder') print(tr('系统找不到指定的路径。', 'The system cannot find the path specified.')); else cwd = node.id; } }
      else if (cmd === 'dir') { const node = arg ? fs.resolve(arg, cwd) : fs.get(cwd); if (!node || node.type !== 'folder') print(tr('找不到目录。', 'Directory not found.')); else { const nodes = fs.list(node.id); print(tr(' ', ' ') + fs.path(node.id) + tr(' 的目录\n', ' directory\n')); nodes.forEach(n => print(new Date(n.modified).toLocaleDateString(XP.lang || 'zh-CN').padEnd(14) + (n.type === 'folder' ? '<DIR>     ' : String(new Blob([n.content || '']).size).padStart(10) + ' ') + n.name)); print('\n' + nodes.filter(n => n.type === 'file').length + tr(' 个文件；', ' file(s); ') + nodes.filter(n => n.type === 'folder').length + tr(' 个目录', ' dir(s)')); } }
      else if (cmd === 'type') { const node = fs.resolve(arg, cwd); if (!node || node.type !== 'file') print(tr('系统找不到指定的文件。', 'The system cannot find the file specified.')); else if ((node.mime || '').startsWith('image/') || (node.mime || '').startsWith('audio/')) print(tr('该文件不是文本文件。', 'This is not a text file.')); else print(fs.read(node.id)); }
      else if (cmd === 'start') { if (!arg) explorer(cwd); else { const node = fs.resolve(arg, cwd); if (node) openFile(node); else if (!runCommand(arg)) print(tr('找不到指定的内置应用或文件：', 'Built-in app or file not found: ') + arg); } }
      else print('“' + cmd + '”' + tr(' 不是受支持的本地命令。输入 HELP 查看可用命令。', ' is not a supported local command. Type HELP for available commands.')); refreshPrompt();
    }
    form.addEventListener('submit', e => { e.preventDefault(); const line = command.value; command.value = ''; refreshPrompt(); print(prompt.textContent + line); if (line.trim()) { history.push(line); historyIndex = history.length; } attempt(() => execute(line)); box.scrollTop = box.scrollHeight; });
    command.addEventListener('keydown', e => { if (e.key === 'ArrowUp') { e.preventDefault(); historyIndex = Math.max(0, historyIndex - 1); command.value = history[historyIndex] || ''; } if (e.key === 'ArrowDown') { e.preventDefault(); historyIndex = Math.min(history.length, historyIndex + 1); command.value = history[historyIndex] || ''; } if (e.key === 'Escape') command.value = ''; if (e.key === 'Tab') { e.preventDefault(); const match = command.value.match(/^(.*\s)([^\s]*)$/); if (match) { const node = fs.list(cwd).find(n => n.name.toLowerCase().startsWith(match[2].toLowerCase())); if (node) command.value = match[1] + (node.name.includes(' ') ? '"' + node.name + '"' : node.name); } } });
    box.addEventListener('click', e => { if (!window.getSelection().toString() && e.target !== command) command.focus(); });
    win = openWindow({ id, title: tr('命令提示符', 'Command Prompt'), icon: 'cmd', width: 700, height: 420, minWidth: 350, minHeight: 230, content: box, onClose: () => state.delete(id) }); state.set(id, { win }); print(tr('Android XP 体验环境 [版本 1.0]\n本地虚拟文件系统 · 输入 HELP 查看帮助。\n', 'Android XP Experience [Version 1.0]\nLocal virtual file system · Type HELP for help.\n')); refreshPrompt(); setTimeout(() => command.focus(), 30); return win;
  }
  function searchApp() {
    const id = 'search'; if (state.has(id)) { state.get(id).win.focus(); return state.get(id).win; }
    const box = app('app-search'); const header = el('div', 'app-search-header'); header.append(image('search', 'app-settings-large-icon'), el('h3', '', tr('搜索文件和文件夹', 'Search for Files and Folders'))); box.append(header);
    const form = el('form', 'app-search-form'), field = input(''); field.placeholder = tr('文件名中的全部或部分文字', 'All or part of the file name'); field.setAttribute('aria-label', field.placeholder); const go = button(tr('搜索', 'Search')); go.type = 'submit'; form.append(field, go); box.append(form);
    const results = el('div', 'app-search-results'); box.append(results); const previews = XP.filePreviews?.createScope(results); const bar = status(tr('仅搜索本地虚拟文件系统。', 'Searches only the local virtual file system.')); box.append(bar);
    form.addEventListener('submit', e => { e.preventDefault(); const query = field.value.trim().toLocaleLowerCase(); previews?.reset(); results.replaceChildren(); if (!query) { bar.textContent = tr('请输入搜索内容。', 'Enter a search term.'); return; } const matches = fs.all().filter(n => n.id !== 'root' && !isTrashed(rawNode(n.id)) && [n.name, fs.displayName(n)].some(v => v.toLocaleLowerCase().includes(query))); matches.forEach(n => { const b = labeledIcon(fileIcon(n), fs.displayName(n), () => openFile(n), 'app-search-result'); b.append(el('small', '', fs.path(n.id))); previews?.attach(b.querySelector('img'), { ...n, fileId: n.id }); results.append(b); }); bar.textContent = tr('找到 ', 'Found ') + matches.length + tr(' 个项目。', ' item(s).'); if (!matches.length) results.append(el('p', 'app-empty', tr('没有找到符合条件的项目。', 'No matching items found.'))); });
    const win = openWindow({ id, title: tr('搜索结果', 'Search Results'), icon: 'search', width: 600, height: 430, minWidth: 350, minHeight: 280, content: box, onClose: () => { previews?.dispose(); state.delete(id); } }); state.set(id, { win }); setTimeout(() => field.focus(), 30); return win;
  }
  function mediaPlayer(node) {
    return XP.media?.open ? XP.media.open(node ? { source: 'virtual', fileId: node.id, name: node.name, mime: inferMime(node.name, node.mime) } : {}) : messageBox(tr('视频播放器', 'Video Player'), tr('视频播放器尚未就绪。', 'Video player is not ready.'));
  }
  XP.launch = function (name, args) {
    if (XP.closeStartMenu) XP.closeStartMenu();
    if (typeof args === 'string') args = { path: args };
    args = args || {}; const aliases = { mycomputer: 'computer', 'my-computer': 'computer', mydocuments: 'documents', 'my-documents': 'documents', mypictures: 'pictures', 'my-pictures': 'pictures', mymusic: 'music', 'my-music': 'music', recyclebin: 'recycle', 'recycle-bin': 'recycle', calc: 'calculator', mspaint: 'paint', winmine: 'minesweeper', sol: 'solitaire', mshearts: 'hearts', '纸牌': 'solitaire', '空当接龙': 'freecell', '红心大战': 'hearts', '蜘蛛纸牌': 'spider', '三维弹球': 'pinball', '扫雷': 'minesweeper', controlpanel: 'control', 'control-panel': 'control', displayproperties: 'display', 'display-properties': 'display', run: 'run', winver: 'about', ie: 'iexplore', internet: 'iexplore', wmplayer: 'video', mediaplayer: 'video', 'media-player': 'video', 'video-player': 'video', videoplayer: 'video', terminal: 'cmd', 'help-and-support': 'help' };
    name = String(name || '').toLowerCase(); name = aliases[name] || name;
    try {
      if (['solitaire', 'freecell', 'hearts', 'spider'].includes(name)) return XP.cardGames.launch(name);
      if (name === 'pinball') return XP.pinballGame.launch();
      if (name === 'games') return XP.gamesCatalog.launch();
      if (name === 'settings' && XP.win12?.active) return XP.win12.settings();
      if (name === 'feedback') return XP.win12.feedback();
      if (name === 'taskmgr') return XP.openTaskManager();
      if (name === 'computer') return explorer('__computer__'); if (name === 'phone' || name === 'storage') return explorer('__phone__');
      if (name === 'documents' || name === 'music' || name === 'desktop') return explorer(name); if (name === 'pictures' && XP.image?.browseStorage) return XP.image.browseStorage(); if (name === 'pictures') return explorer('pictures');
      if (name === 'network') return explorer('__network__'); if (name === 'recycle') return explorer('__recycle__');
      if (name === 'explorer') { let target = args.path || args.folder || args.id || '__computer__'; target = ({ computer: '__computer__', phone: '__phone__', storage: '__phone__', network: '__network__', recycle: '__recycle__', recyclebin: '__recycle__' })[target] || target; const node = fs.get(target) || (/^__/.test(target) ? null : fs.resolve(target)); return explorer(node ? node.id : target); }
      if (name === 'notepad') { if (args.path && !args.fileId) { const node = fs.resolve(args.path, 'documents'); if (node) args.fileId = node.id; } return notepad(args); }
      if (name === 'gallery' && XP.image?.browseStorage) return XP.image.browseStorage(); if (name === 'calculator') return calculator(); if (name === 'paint') return paint(args); if (name === 'minesweeper') return minesweeper(); if (name === 'control') return controlPanel(); if (name === 'display' || name === 'settings') return displayProperties(args.tab); if (name === 'run') return runDialog(); if (name === 'about') return aboutApp(); if (name === 'help') return helpApp(); if (name === 'iexplore') return internetExplorer(args); if (name === 'cmd') return commandPrompt(); if (name === 'search') return searchApp(); if (name === 'media' || name === 'video' || name === 'volume') return mediaPlayer();
      messageBox(tr('找不到应用程序', 'Application Not Found'), tr('没有名为“', 'There is no built-in app named “') + name + tr('”的内置应用。请使用“运行”查看支持的命令。', '”. Use Run to open a supported command.'), { icon: 'error' });
    } catch (e) { handleError(e); }
  };
  document.addEventListener('xp:windowclosed', event => { const id = event.detail && event.detail.id, record = state.get(id); if (record) { if (record.dispose) record.dispose(); state.delete(id); } });
  XP.runCommand = runCommand;
  XP.appsReady = true;
  window.dispatchEvent(new CustomEvent('xp:appsready'));
})();
