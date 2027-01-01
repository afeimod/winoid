'use strict';
const {app, BrowserWindow, Menu, session} = require('electron');
const path = require('path');
const {pathToFileURL} = require('url');
const home = pathToFileURL(path.join(__dirname, 'home.html')).href;
const allowed = url => url === home || /^https?:\/\//i.test(url);
app.commandLine.appendSwitch('ppapi-flash-path', path.join(__dirname, 'plugins/linux_armhf/libpepflashplayer.so'));
app.commandLine.appendSwitch('ppapi-flash-version', '27.0.0.187');
Menu.setApplicationMenu(null);
let win;
app.on('gpu-info-update', () => {
  const status = app.getGPUFeatureStatus();
  console.error('LINBOX_GPU_FEATURES=' + JSON.stringify(status));
  console.error('LINBOX_COMPOSITING=' + status.gpu_compositing + ' raster=' + status.rasterization + ' WebGL=' + status.webgl);
});
app.on('web-contents-created', (_, contents) => {
  contents.on('new-window', event => event.preventDefault());
  contents.on('will-navigate', (event, url) => {
    if (contents === win?.webContents || !allowed(url)) event.preventDefault();
  });
  contents.on('will-attach-webview', (event, prefs, params) => {
    if (contents !== win?.webContents || !allowed(params.src)) return event.preventDefault();
    delete prefs.preload;
    delete prefs.preloadURL;
    Object.assign(prefs, {nodeIntegration: false, nodeIntegrationInSubFrames: false,
      enableRemoteModule: false, contextIsolation: true, webSecurity: true, plugins: true, webgl: true});
  });
  contents.on('context-menu', (_, params) => {
    if (params.isEditable || params.selectionText) {
      const roles = params.isEditable ? ['cut','copy','paste','selectAll','undo','redo'] : ['copy','selectAll'];
      Menu.buildFromTemplate(roles.map(role => ({role}))).popup({window: win});
    }
  });
});
app.whenReady().then(() => {
  session.defaultSession.setPermissionRequestHandler((_, permission, done) => done(false));
  const native = process.env.WINOID_LINUX_PRESENTATION === 'native';
  const bounds = native ? {x:0, y:0, width:Number(process.env.LINBOX_WIDTH), height:Number(process.env.LINBOX_HEIGHT), frame:false}
    : {width:1000, height:700};
  win = new BrowserWindow({...bounds, title:'Linbox 浏览器', icon:path.join(__dirname,'icon.png'),
    webPreferences:{contextIsolation:true,
      webviewTag:true, plugins:true, webgl:true, nodeIntegration:false, enableRemoteModule:false, webSecurity:true}});
  win.loadFile(path.join(__dirname, 'index.html'));
});
app.on('window-all-closed', () => app.quit());
