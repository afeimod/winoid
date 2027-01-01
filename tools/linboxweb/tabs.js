'use strict';
const byId = id => document.getElementById(id);
const home = new URL('home.html', location.href).href;
const address = byId('urlBar');
const tabs = new Set();
let active;
let bookmarks = JSON.parse(localStorage.getItem('bookmarks') || '[]');
const online = url => /^https?:\/\//i.test(url);

function updateControls() {
  address.value = active.url === home ? '' : active.url;
  byId('addBookmark').disabled = !online(active.url);
  byId('addBookmark').textContent = bookmarks.some(b => b.url === active.url) ? '★' : '☆';
}
function switchTab(tab) {
  active = tab;
  for (const item of tabs) {
    item.button.classList.toggle('active', item === tab);
    item.view.hidden = item !== tab;
  }
  tab.button.scrollIntoView({block:'nearest',inline:'nearest'});
  updateControls();
}
function closeTab(tab) {
  if (tabs.size === 1) return;
  tab.forward?.remove();
  tab.view.remove(); tab.button.remove(); tabs.delete(tab);
  if (active === tab) switchTab([...tabs].pop());
}
function createNewTab(url = home) {
  if (url !== home && !online(url)) return;
  const button = document.createElement('div');
  button.className = 'tab';
  button.innerHTML = '<span class="title">加载中…</span><div class="close">×</div>';
  byId('tabBar').insertBefore(button, byId('newTab'));
  const tab = {button, url, ready:false, view:null};
  tabs.add(tab);
  button.onclick = event => event.target.classList.contains('close') ? closeTab(tab) : switchTab(tab);
  button.oncontextmenu = event => { switchTab(tab); showMenu(event); };
  load(tab, url);
  switchTab(tab);
}
// The local page shares the toolbar renderer. Only external pages need an
// isolated webview and only a requested Flash test needs a plugin process.
function load(tab, url, back = false) {
  if (back) {
    tab.forward = tab.view;
    tab.forward.hidden = true;
    tab.view = null;
  } else if (tab.forward) {
    tab.forward.remove();
    tab.forward = null;
  }
  tab.url = url;
  tab.ready = false;
  if (url === home) {
    tab.view?.remove();
    const frame = tab.view = document.createElement('iframe');
    frame.title = tab.button.firstChild.textContent = '新标签页';
    frame.onload = () => {
      const doc = frame.contentDocument;
      doc.querySelector('button').onclick = event => {
        const flash = doc.createElement('embed');
        flash.type = 'application/x-shockwave-flash';
        flash.src = 'check.swf';
        event.target.replaceWith(flash);
      };
      doc.querySelector('a').onclick = event => {
        event.preventDefault();
        load(tab, event.currentTarget.href);
        updateControls();
      };
    };
    frame.src = home;
    byId('content').append(frame);
    return;
  }
  if (tab.view?.localName === 'webview') {
    tab.view.src = url;
    return;
  }
  tab.view?.remove();
  const view = tab.view = document.createElement('webview');
  tab.button.firstChild.textContent = '加载中…';
  view.setAttribute('plugins','');
  view.addEventListener('dom-ready', () => { if (tab.view === view) tab.ready = true; });
  view.addEventListener('new-window', event => { if (online(event.url)) createNewTab(event.url); });
  function update() {
    if (!tabs.has(tab) || tab.view !== view) return;
    tab.url = view.getURL();
    tab.button.firstChild.textContent = view.getTitle() || tab.url;
    if (active === tab && document.activeElement !== address) updateControls();
  }
  for (const event of ['page-title-updated','did-finish-load','did-navigate-in-page']) view.addEventListener(event, update);
  view.src = url;
  byId('content').append(view);
}
function renderBookmarks() {
  const bar = byId('bookmarkBar');
  bar.replaceChildren(byId('addBookmark'));
  for (const item of bookmarks) {
    const button = document.createElement('button');
    button.className = 'bookmark-item';
    button.textContent = item.title.slice(0,20);
    button.title = item.url;
    button.onclick = () => createNewTab(item.url);
    button.oncontextmenu = event => {
      event.preventDefault();
      if (confirm('删除收藏「' + item.title + '」？')) toggleBookmark(item);
    };
    bar.append(button);
  }
}
function toggleBookmark(item = {url:active.url, title:active.button.firstChild.textContent}) {
  if (!online(item.url)) return;
  const index = bookmarks.findIndex(b => b.url === item.url);
  if (index < 0) bookmarks.push(item);
  else bookmarks.splice(index,1);
  localStorage.setItem('bookmarks',JSON.stringify(bookmarks));
  renderBookmarks(); updateControls();
}
function navigate() {
  let url = address.value.trim();
  if (!url) url = home;
  else if (!online(url)) {
    url = /^[^\s/:]+\.[^\s/]+/.test(url) ? 'https://' + url : 'https://www.baidu.com/s?wd=' + encodeURIComponent(url);
  }
  address.blur(); load(active, url); updateControls();
}
const actions = {
  refresh: () => { if (active.url === home) load(active, home); else if (active.ready) active.view.reload(); },
  close: () => closeTab(active), new: () => createNewTab(), bookmark: () => toggleBookmark()
};
const menu = byId('contextMenu');
function showMenu(event) {
  event.preventDefault(); menu.style.display = 'block';
  menu.style.left = Math.min(event.clientX, innerWidth-menu.offsetWidth) + 'px';
  menu.style.top = Math.min(event.clientY, innerHeight-menu.offsetHeight) + 'px';
}
menu.onclick = event => actions[event.target.dataset.action]?.();
document.addEventListener('click', () => { menu.style.display = 'none'; });
byId('navBack').onclick = () => {
  if (!active.ready) return;
  if (active.view.canGoBack()) active.view.goBack();
  else { load(active, home, true); updateControls(); }
};
byId('navForward').onclick = () => {
  if (active.forward) {
    active.view.remove();
    active.view = active.forward;
    active.forward = null;
    active.view.hidden = false;
    active.ready = true;
    active.url = active.view.getURL();
    active.button.firstChild.textContent = active.view.getTitle() || active.url;
    updateControls();
  } else if (active.ready && active.view.canGoForward()) active.view.goForward();
};
byId('navRefresh').onclick = actions.refresh;
byId('navGo').onclick = navigate;
byId('addBookmark').onclick = actions.bookmark;
byId('newTab').onclick = actions.new;
address.onkeydown = event => { if (event.key === 'Enter' && !event.isComposing) navigate(); };
renderBookmarks(); createNewTab();
