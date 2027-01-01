/* Linux native surfaces: XP owns the chrome; Android owns Termux and X11 content.
 * All geometry and pointer positions are CSS pixels relative to the browser viewport.
 * A session is identified by BOTH kind and sessionId. No browser terminal is emulated.
 */
(() => {
  'use strict';
  const XP = window.XP, E = XP.element, t = XP.t;
  const controllers = new Map();
  const definitions = {
    terminal: { title: () => t('Winoid 终端', 'Winoid Terminal'), icon: 'linux-terminal', width: 780, height: 500 },
    x11: { title: () => t('X11 显示', 'X11 Display'), icon: 'linux-x11', width: 880, height: 580 }
  };
  const busyPhases = ['attached', 'waiting_layout', 'preparing', 'installing', 'starting', 'connecting'];
  const request = (kind, action, fields = {}) => Promise.resolve().then(() => XP.browserRequest('linux', { ...fields, kind, action }));
  const round = value => Math.round(value * 100) / 100;
  const rectOf = node => { const r = node.getBoundingClientRect(); return { x: round(r.left), y: round(r.top), width: round(r.width), height: round(r.height) }; };
  function shown(node) {
    if (!node?.isConnected || node.hidden || node.closest('[hidden]')) return false;
    const style = getComputedStyle(node);
    return style.display !== 'none' && !['hidden', 'collapse'].includes(style.visibility) && Number(style.opacity) !== 0;
  }
  function errorText(error) {
    const code = String(error?.code || error?.message || error || 'unknown');
    return ({
      unsupported: t('此功能需要安装 Android 版 Winoid。浏览器预览无法运行真实终端或 X11 显示。', 'Install Winoid for Android to use this feature. Browser preview cannot run the real terminal or X11 display.'),
      timeout: t('原生 Linux 会话响应超时，请刷新状态后重试。', 'The native Linux session timed out. Refresh its state and retry.'),
      bridge_unavailable: t('无法联系 Android，请重新打开此窗口。', 'Could not reach Android. Reopen this window.'),
      invalid_session: t('Android 未返回有效的 Linux 会话。请重新打开窗口。', 'Android did not return a valid Linux session. Reopen the window.'),
      stale_session: t('Linux 会话已失效，请关闭此窗口后重新打开。', 'The Linux session has expired. Close and reopen this window.'),
      session_not_found: t('Linux 会话已结束，请关闭此窗口后重新打开。', 'The Linux session has ended. Close and reopen this window.')
    })[code] || t('Linux 操作未完成：', 'Linux action incomplete: ') + code;
  }
  function open(kind = 'terminal', size) {
    if (!Object.hasOwn(definitions, kind)) throw new TypeError('Unknown Linux surface kind');
    const prior = controllers.get(kind);
    if (prior) { if(size)prior.win.setContentSize(size.width,size.height);prior.win.focus(); return prior.win; }
    const def = definitions[kind], root = E('div', 'linux-app'), slot = E('div', 'linux-viewport xp-native-viewport');
    root.dataset.linuxKind = kind;
    slot.tabIndex = 0; slot.setAttribute('aria-label', def.title());
    const hint = E('div', 'linux-hint'), description = E('p', '', t('正在等待 Android Linux 会话…', 'Waiting for the Android Linux session…'));
    const card = E('div', 'linux-card'), mark = E('div', 'linux-mark');
    mark.append(XP.image(def.icon, 'linux-hint-icon'));
    const title = E('h2', '', def.title()), meter = E('div', 'linux-meter');
    const terminal = kind === 'terminal';
    const badge = E('span', 'linux-card-badge', terminal ? t('本地终端', 'LOCAL TERMINAL') : 'X11 · :13');
    const steps = E('ol', 'linux-steps'); steps.setAttribute('aria-label', t('启动阶段', 'Startup stages'));
    for (const [index, label] of [t('准备环境', 'Prepare'), t('启动服务', 'Launch'), t('连接显示', 'Connect')].entries()) {
      const step = E('li');
      step.append(E('span', 'linux-step-index', String(index + 1).padStart(2, '0')), E('span', '', label));
      steps.append(step);
    }
    meter.append(E('span')); meter.setAttribute('role', 'progressbar');
    meter.setAttribute('aria-label', t('启动进度', 'Startup progress'));
    const percentLabel = E('span', 'linux-percent'), meterRow = E('div', 'linux-progress');
    percentLabel.setAttribute('aria-hidden', 'true'); meterRow.append(meter, percentLabel);
    const retry = E('button', 'linux-retry', t('重试连接', 'Retry connection'));
    retry.type = 'button'; retry.hidden = true;
    card.append(badge, mark, title, description); if (!terminal) card.append(steps);
    card.append(meterRow); hint.append(card); slot.append(hint);
    const bar = E('div', 'linux-title-actions'), status = E('div', 'linux-status'), tools = E('div', 'linux-tools');
    status.setAttribute('role', 'status'); status.setAttribute('aria-live', 'polite');
    status.setAttribute('aria-atomic', 'true');
    const indicator = E('div', 'linux-indicator');
    indicator.append(E('span', 'linux-dot'), status); bar.append(indicator, retry, tools); root.append(slot);
    function shortcut(name, label, path, run) {
      const button = E('button', 'linux-tool'); button.type = 'button'; button.dataset.action = name;
      button.title = label; button.setAttribute('aria-label', label);
      const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
      svg.setAttribute('viewBox', '0 0 24 24'); svg.setAttribute('aria-hidden', 'true');
      const line = document.createElementNS(svg.namespaceURI, 'path'); line.setAttribute('d', path);
      svg.append(line); button.append(svg); tools.append(button);
      button.onclick = () => { if (run) run(); else action(name); };
      return button;
    }
    shortcut('arm64Runtime',t('内置 ARM64 环境','Built-in ARM64 runtime'),'M3 5h18v14H3z M7 9l3 3-3 3m6 0h4',()=>XP.openArm64Runtime());
    const peer = terminal ? 'x11' : 'terminal';
    shortcut(peer, definitions[peer].title(), terminal ? 'M2 4h20v13H2z M12 17v4m-5 0h10' : 'M3 4h18v16H3z M7 9l3 3-3 3m6 0h4', () => XP.launch(peer));
    shortcut('keyboard', t('键盘', 'Keyboard'), 'M2 5h20v14H2z M6 9h.5m3 0h.5m3 0h.5m3 0h.5M6 12h.5m3 0h.5m3 0h.5m3 0h.5M8 15h8');
    if (terminal) shortcut('toggleSymbolLayer', t('符号键栏', 'Symbol keys'), 'M9 3L6 21M18 3l-3 18M4 9h17M3 15h17');
    else shortcut('rotate', t('旋转显示', 'Rotate display'), 'M4 11a8 8 0 1 1 2 7M4 5v6h6');
    shortcut(terminal ? 'settings' : 'requestSettings', t('设置', 'Settings'), 'M3 6h5m4 0h9M3 12h12m4 0h2M3 18h3m4 0h11M8 4h4v4H8zM15 10h4v4h-4zM6 16h4v4H6z');
    const fullscreenTool = shortcut('fullscreen', t('全屏', 'Full screen'), 'M3 9V3h6m6 0h6v6m0 6v6h-6m-6 0H3v-6', () => action('fullscreen', { enabled: !win.desktopFullscreen }));
    let win, sessionId = '', state = null, closed = false, starting = null, actionBusy = false, frame = 0, seq = 0;
    let lastSignature = '', lastSent = 0, layoutVisible = false, pendingMove = null;
    let primaryAction = '', pendingAction = '';
    const pointers = new Map(), pressedKeys = new Map();
    function syncTools() {
      tools.hidden = !sessionId;
      retry.disabled = actionBusy || !!starting;
      retry.dataset.pending = String(!!pendingAction && pendingAction === primaryAction);
      for (const button of tools.children) {
        const name = button.dataset.action;
        button.dataset.pending = String(name === pendingAction);
        button.disabled = name !== peer && (actionBusy || (!state?.ready && state?.status !== 'ready' && ['keyboard','toggleSymbolLayer','rotate'].includes(name)));
        if (name === 'toggleSymbolLayer') button.setAttribute('aria-pressed', String(!!state?.symbols));
        if (name === 'fullscreen') {
          button.title = win?.desktopFullscreen ? t('退出全屏', 'Exit full screen') : t('全屏', 'Full screen');
          button.setAttribute('aria-label', button.title);
          button.setAttribute('aria-pressed', String(!!win?.desktopFullscreen));
        }
      }
    }
    function present(phase, text, progress, requestFailed = false) {
      const changed = root.dataset.state !== phase;
      root.dataset.state = bar.dataset.state = phase;
      root.dataset.busy = bar.dataset.busy = String(busyPhases.includes(phase));
      if (changed) {
        title.textContent = ({
          error: terminal ? t('终端暂不可用', 'Terminal unavailable') : t('X11 暂不可用', 'X11 unavailable'),
          stopped: t('终端会话已结束', 'Terminal session ended'),
          disconnected: t('启动 X11 显示', 'Start X11 Display'),
          preparing: t('准备 Linux 环境', 'Prepare Linux'), installing: t('安装 Linux 组件', 'Install Linux components'),
          connecting: t('连接 X11 显示', 'Connect X11 Display')
        })[phase] || def.title();
      }
      if (status.textContent !== text) status.textContent = status.title = description.textContent = text;
      hint.hidden = phase === 'ready';
      meterRow.hidden = !busyPhases.includes(phase);
      const percent = Number.isFinite(progress) ? Math.round(Math.max(0, Math.min(1, progress)) * 100) : null;
      meter.classList.toggle('measured', percent !== null);
      meter.firstChild.style.width = percent === null ? '' : percent + '%';
      percentLabel.hidden = percent === null;
      percentLabel.textContent = percent === null ? '' : percent + '%';
      if (percent === null) meter.removeAttribute('aria-valuenow'); else meter.setAttribute('aria-valuenow', String(percent));
      const current = ['attached', 'waiting_layout', 'preparing', 'installing'].includes(phase) ? 0 : phase === 'starting' && sessionId ? 1 : phase === 'connecting' ? 2 : -1;
      for (const [index, step] of [...steps.children].entries()) {
        if (index === current) step.setAttribute('aria-current', 'step'); else step.removeAttribute('aria-current');
        step.classList.toggle('complete', index < current);
        step.firstChild.textContent = index < current ? '✓' : String(index + 1).padStart(2, '0');
      }
      primaryAction = '';
      if (XP.nativeAvailable) {
        if (phase === 'error' && !sessionId) primaryAction = 'attach';
        else if (requestFailed) primaryAction = 'state';
        else if (!terminal && (['disconnected','error'].includes(phase) || state?.canReconnect && phase === 'connecting')) primaryAction = 'startX11';
        else if (terminal && phase === 'stopped') primaryAction = 'recreate';
      }
      retry.hidden = !primaryAction;
      retry.textContent = ({
        attach: t('重试连接', 'Retry connection'), state: t('刷新状态', 'Refresh state'), recreate: t('新建会话', 'New session'),
        startX11: phase === 'error' ? t('重试启动', 'Try again') : phase === 'connecting' ? t('重新连接', 'Reconnect') : t('启动 X 服务', 'Start X server')
      })[primaryAction] || '';
      syncTools();
    }
    function report(error) {
      if (!closed) present('error', errorText(error), undefined, true);
    }
    function post(type, fields) {
      try {
        if (XP.browserPost) {
          if (XP.browserPost(type, { ...fields, kind, sessionId }) === false) throw new Error('bridge_unavailable');
        } else XP.browserRequest(type, { ...fields, kind, sessionId }).catch(report);
      } catch (error) { report(error); }
    }
    function accept(result, replaceSession = false) {
      const next = result?.state || result;
      if (closed || !next || typeof next !== 'object') return false;
      if (next.kind && next.kind !== kind) return false;
      if (typeof next.sessionId !== 'string' || !next.sessionId) return false;
      if (sessionId && next.sessionId !== sessionId && !replaceSession) return false;
      if (sessionId !== next.sessionId) {
        cancelPointers(); sessionId = next.sessionId; seq = 0; lastSignature = '';
        root.dataset.linuxSessionId = sessionId; XP.syncDesktopInput?.();
      }
      state = next;
      if (next.error) { report({ code: next.error }); return true; }
      const ready = next.ready === true || next.status === 'ready';

      const labels = {
        attached: t('已连接原生会话，等待运行状态。', 'Native session attached; waiting for runtime state.'),
        preparing: t('正在准备 Linux 环境…', 'Preparing the Linux environment…'),
        installing: t('正在安装 Linux 环境…', 'Installing the Linux environment…'),
        starting: terminal ? t('正在启动终端会话…', 'Starting the terminal session…') : t('正在启动 X 服务…', 'Starting the X server…'),
        waiting_layout: t('正在准备显示区域…', 'Preparing the display area…'),
        disconnected: t('等待 X 服务', 'Waiting for the X server'),
        connecting: t('正在连接 X 服务…', 'Connecting to the X server…'),
        stopped: t('Linux 会话已停止。可以新建会话继续。', 'The Linux session has stopped. Start a new session to continue.'),
        ready: kind === 'terminal' ? t('Winoid 终端已就绪；点击终端区域可打开手机输入法。', 'Winoid Terminal ready. Tap the terminal area to open the phone keyboard.') : t('原生 X11 显示已就绪', 'Native X11 display ready')
      };
      const text = String(next.message || next.detail || labels[ready ? 'ready' : next.status] || labels.attached);
      present(ready ? 'ready' : String(next.status || 'attached'), text, next.progress);
      layout(true); return true;
    }
    function start() {
      if (closed || starting || sessionId) return starting || Promise.resolve(state);
      if (!XP.nativeAvailable) { report({ code: 'unsupported' }); return Promise.resolve(null); }
      present('starting', t('正在连接 Android…', 'Connecting to Android…'));
      starting = request(kind, 'attach', { language: XP.lang || 'zh-CN' }).then(result => {
        const next = result?.state || result;
        if (closed) { if (next?.sessionId) request(kind, 'detach', { sessionId: next.sessionId }).catch(() => {}); return null; }
        if (!accept(result)) throw Object.assign(new Error('invalid_session'), { code: 'invalid_session' });
        return state;
      }).catch(error => { report(error); return null; }).finally(() => { starting = null; syncTools(); });
      return starting;
    }
    async function action(name, fields = {}) {
      if (!name || closed || actionBusy) return null;
      if (!sessionId) await start();
      if (closed || !sessionId || actionBusy) return null;
      actionBusy = true; pendingAction = name; syncTools();
      try {
        if (name === 'recreate' || name === 'rotate') cancelPointers();
        const result = await request(kind, name, { ...fields, sessionId });
        accept(result, name === 'recreate'); return result;
      } catch (error) { report(error); return null; }
      finally { actionBusy = false; pendingAction = ''; syncTools(); }
    }
    function menuItems() {
      const disabled = !XP.nativeAvailable || !sessionId || !!starting || actionBusy;
      const item = (label, name) => ({ label, disabled, action: () => action(name) });
      return [
        { label: definitions[peer].title(), action: () => XP.launch(peer) },
        item(t('设置…', 'Settings…'), kind === 'x11' ? 'requestSettings' : 'settings'),
        item(t('键盘', 'Keyboard'), 'keyboard'),
        { separator: true },
        item(t('复制', 'Copy'), 'copy'), item(t('粘贴', 'Paste'), 'paste'),
        ...(terminal ? [
          item(t('减小字号', 'Decrease font size'), 'fontDecrease'), item(t('增大字号', 'Increase font size'), 'fontIncrease'),
          item(t('符号键栏', 'Symbol keys'), 'toggleSymbolLayer'), item(t('重建会话', 'Recreate session'), 'recreate')
        ] : [item(t('旋转显示', 'Rotate display'), 'rotate'), ...(primaryAction === 'startX11' ? [item(retry.textContent, 'startX11')] : [])]),
        { label: win?.desktopFullscreen ? t('退出全屏', 'Exit full screen') : t('全屏', 'Full screen'), disabled, action: () => action('fullscreen', { enabled: !win.desktopFullscreen }) },
        { separator: true },
        { label: t('刷新状态', 'Refresh state'), disabled: !XP.nativeAvailable || !!starting || actionBusy, action: () => sessionId ? action('state') : start() }
      ];
    }
    function geometry() {
      const rect = rectOf(slot), own = win.el;
      const blocked = shown(document.getElementById('session-overlay')) || [...document.querySelectorAll('.xp-window[aria-modal="true"]')].some(shown);
      const visible = !closed && !document.hidden && !win.minimized && !blocked && shown(own) && shown(slot) && rect.width > 1 && rect.height > 1 && rect.x < innerWidth && rect.y < innerHeight && rect.x + rect.width > 0 && rect.y + rect.height > 0;
      const occluders = [], inputHoles = [];
      if (visible) {
        const z = Number(getComputedStyle(own).zIndex) || 0;
        const nodes = [...document.querySelectorAll('.xp-window')].filter(node => node !== own && shown(node) && (Number(getComputedStyle(node).zIndex) || 0) >= z);
        nodes.push(...own.querySelectorAll('.resize-grip'), ...document.querySelectorAll('#start-menu,#programs-menu,#context-menu,#tray-popup,#notification,#taskbar,.xp-popup'));
        if (win.desktopFullscreen) nodes.unshift(fullscreenTool);
        function collect(source, target) {
          for (const node of new Set(source)) {
            if (!shown(node)) continue;
            const r = rectOf(node), x = Math.max(rect.x, r.x), y = Math.max(rect.y, r.y);
            const right = Math.min(rect.x + rect.width, r.x + r.width), bottom = Math.min(rect.y + rect.height, r.y + r.height);
            if (right > x && bottom > y) target.push({ x: round(x), y: round(y), width: round(right - x), height: round(bottom - y) });
            if (target.length >= 48) break;
          }
        }
        collect(nodes, occluders);
        inputHoles.push(...(XP.music?.lyricInputRegions?.(rect) || []).slice(0, 12));
        if (win.desktopFullscreen) collect([fullscreenTool], inputHoles);
        collect(own.querySelectorAll('.resize-handle,.resize-grip'), inputHoles);
      }
      return { viewport: { width: innerWidth, height: innerHeight }, rect, occluders, inputHoles, visible, active: visible && XP.activeWindow?.id === win.id, fullscreen: !!win.desktopFullscreen, trackpad: XP.getSetting?.('inputMode', 'direct') === 'trackpad', cursor: XP.cursorState?.() || { x: 0, y: 0, visible: false } };
    }
    function layout(force = false) {
      if (!sessionId || closed || !win?.el.isConnected) return;
      const next = geometry();
      if (!next.visible || !next.active) { cancelPointers(); releaseKeys(); }
      else for (const [pointerId, point] of pointers) {
        if ([...next.occluders, ...next.inputHoles].some(r => point.x >= r.x && point.x < r.x + r.width && point.y >= r.y && point.y < r.y + r.height)) cancelPointer(pointerId);
      }
      layoutVisible = next.visible;
      const signature = JSON.stringify(next), now = performance.now();
      if (force || signature !== lastSignature || now - lastSent >= 1500) {
        lastSignature = signature; lastSent = now; post('linuxLayout', { ...next, seq: ++seq });
      }
    }
    function cancelPointer(pointerId) {
      const point = pointers.get(pointerId); if (!point) return;
      pointers.delete(pointerId); if (pendingMove?.pointerId === pointerId) pendingMove = null;
      if (sessionId) post('linuxInput', { action: 'cancel', ...point, pointerId, buttons: 0 });
    }
    function cancelPointers() { for (const pointerId of pointers.keys()) cancelPointer(pointerId); pendingMove = null; }
    function flushMove() { if (pendingMove) { const fields = pendingMove; pendingMove = null; post('linuxInput', fields); } }
    function input(name, point, extra = {}) {
      if (!sessionId || closed || !Number.isFinite(point?.x) || !Number.isFinite(point?.y)) return;
      const pointerId = Number.isFinite(extra.pointerId) ? extra.pointerId : 998;
      const tracked = pointers.has(pointerId), ending = name === 'up' || name === 'cancel';
      if (ending && !tracked) return;
      if (!ending && (!layoutVisible || win.minimized)) return;
      if (!tracked) {
        const target = document.elementFromPoint(point.x, point.y);
        if (target !== slot && !slot.contains(target)) return;
      }
      if (name === 'down' || name === 'click' || name === 'context') { win.focus(); slot.focus({ preventScroll: true }); layout(true); }
      const fields = { action: name, x: point.x, y: point.y, ...extra, pointerId };
      if (name === 'down' || tracked && name === 'move') pointers.set(pointerId, point);
      if (name === 'move') { pendingMove = fields; return; }
      flushMove(); post('linuxInput', fields);
      if (ending) pointers.delete(pointerId);
    }
    function desktopInput(event) {
      const d = event.detail;
      if (!d || !['down', 'move', 'up', 'cancel', 'click', 'context', 'scroll'].includes(d.type)) return;
      event.stopPropagation(); input(d.type, d, { pointerId: 998, button: Number(d.button) || 0, buttons: Number(d.buttons) || 0, deltaY: Number(d.deltaY) || 0 });
    }
    function pointerInput(event) {
      if (event.pointerType === 'touch') return; // Android handles direct touch; XP routes trackpad gestures above.
      const tracked = pointers.has(event.pointerId), ending = ['pointerup', 'pointercancel'].includes(event.type);
      if (ending && !tracked || !tracked && event.target !== slot && !slot.contains(event.target)) return;
      const names = { pointerdown: 'down', pointermove: 'move', pointerup: 'up', pointercancel: 'cancel', contextmenu: 'context', wheel: 'scroll' };
      const name = names[event.type]; if (!name) return;
      event.preventDefault(); event.stopPropagation();
      if (name === 'down') { try { slot.setPointerCapture(event.pointerId); } catch {} }
      input(name, { x: event.clientX, y: event.clientY }, { pointerId: event.pointerId, button: event.button || 0, buttons: event.buttons || 0, deltaY: (event.deltaY || 0) * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? slot.clientHeight : 1) });
    }
    function releaseKeys() {
      for (const fields of pressedKeys.values()) post('linuxInput', { ...fields, eventType: 'up', repeat: false, ctrlKey: false, altKey: false, shiftKey: false, metaKey: false });
      pressedKeys.clear();
    }
    function keyInput(event) {
      if (!sessionId || closed || win.minimized || XP.activeWindow?.id !== win.id || event.altKey && event.key === 'F4') return;
      event.preventDefault(); event.stopPropagation();
      const fields = { action: 'key', eventType: event.type === 'keyup' ? 'up' : 'down', key: event.key, code: event.code, keyCode: event.keyCode, repeat: event.repeat, ctrlKey: event.ctrlKey, altKey: event.altKey, shiftKey: event.shiftKey, metaKey: event.metaKey };
      const key = event.code || event.key;
      if (event.type === 'keyup') pressedKeys.delete(key); else pressedKeys.set(key, fields);
      post('linuxInput', fields);
    }
    function nativeEvent(event) {
      const d = event.detail;
      if (closed || !sessionId || d?.sessionId !== sessionId || d.kind && d.kind !== kind) return;
      if (d.event === 'focus') { win.focus(); XP.closeStartMenu?.(); XP.hideContextMenu?.(); layout(true); }
      else if (d.event === 'close') win.close();
      else if (d.event === 'state') accept(d.state);
      else if (d.event === 'fullscreen') {
        win.setDesktopFullscreen?.(typeof d.enabled === 'boolean' ? d.enabled : d.message === 'true', { source: 'native' }); syncTools(); layout(true);
      }
    }
    function destroy() {
      if (closed) return;
      cancelPointers(); releaseKeys();
      if (sessionId) post('linuxLayout', { ...geometry(), seq: ++seq, visible: false, active: false });
      closed = true; cancelAnimationFrame(frame); controllers.delete(kind);
      window.removeEventListener('xp:linux', nativeEvent); window.removeEventListener('pagehide', destroy);
      window.removeEventListener('blur', visibility); document.removeEventListener('visibilitychange', visibility);
      for (const type of ['pointermove', 'pointerup', 'pointercancel']) window.removeEventListener(type, pointerInput, true);
      if (sessionId) request(kind, 'detach', { sessionId }).catch(() => {});
      delete root.dataset.linuxSessionId; XP.syncDesktopInput?.();
    }
    function visibility() { cancelPointers(); releaseKeys(); layout(true); }
    win = XP.openWindow({ id: 'linux-' + kind, title: def.title(), icon: def.icon, width: def.width, height: def.height, minWidth: 320, minHeight: 240, windowClass: 'linux-window', content: root, titlebarContent: bar, windowMenuItems: menuItems,
      onClose: destroy, onDesktopFullscreenChanged: enabled => action('fullscreen', { enabled })
    });
    const controller = { win, action, get sessionId() { return sessionId; }, get state() { return state; } }; controllers.set(kind, controller);
    retry.onclick = () => primaryAction === 'attach' ? start() : action(primaryAction);
    slot.addEventListener('xp:desktop-pointer', desktopInput);
    for (const type of ['pointerdown', 'contextmenu', 'wheel']) slot.addEventListener(type, pointerInput, { capture: true, passive: false });
    for (const type of ['pointermove', 'pointerup', 'pointercancel']) window.addEventListener(type, pointerInput, { capture: true, passive: false });
    for (const type of ['keydown', 'keyup']) slot.addEventListener(type, keyInput);
    window.addEventListener('xp:linux', nativeEvent); window.addEventListener('pagehide', destroy);
    window.addEventListener('blur', visibility); document.addEventListener('visibilitychange', visibility);
    function tick() {
      if (closed) return;
      if (!win.el.isConnected) { destroy(); return; }
      layout(); flushMove(); frame = requestAnimationFrame(tick);
    }
    if(size)win.setContentSize(size.width,size.height);
    present('starting', description.textContent);
    frame = requestAnimationFrame(tick); win.ready = start();
    return win;
  }
  const baseLaunch = XP.launch;
  XP.launch = function (name, args) {
    const id = String(name || '').toLowerCase();
    if (['terminal', 'termux', 'linux-terminal', 'x11', 'linux-x11'].includes(id)) {
      XP.closeStartMenu?.(); return open(id === 'x11' || id === 'linux-x11' ? 'x11' : 'terminal');
    }
    return baseLaunch(name, args);
  };
  function desktopCommand(detail) {
    if (!XP.nativeAvailable || typeof detail.command !== 'string' || typeof detail.args !== 'string' || detail.args.length > 2048) return;
    const command = detail.command.toLowerCase(), args = detail.args.trim();
    const apps = { terminal: 'terminal', termux: 'terminal', x11: 'x11', browser: 'iexplore', linbrowser: 'iexplore', explorer: 'explorer', files: 'explorer', notepad: 'notepad', paint: 'paint', calculator: 'calculator', settings: 'control', control: 'control', winver: 'winver', cmd: 'cmd' };
    if (command === 'start') {
      if (Object.hasOwn(apps, args.toLowerCase())) XP.launch(apps[args.toLowerCase()]);
      else XP.notify(t('终端桌面命令', 'Terminal desktop command'), t('不支持此应用名称：', 'Unsupported app name: ') + args);
    } else if (command === 'open') {
      if (!args || /[\u0000-\u0020\u007f]/.test(args)) return;
      try {
        const url = new URL(/^[a-z][a-z0-9+.-]*:/i.test(args) ? args : 'https://' + args);
        if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) throw new Error('unsupported_url');
        XP.openBrowser(url.href);
      } catch { XP.notify(t('终端桌面命令', 'Terminal desktop command'), t('仅支持有效的 HTTP 或 HTTPS 网址。', 'Use a valid HTTP or HTTPS URL.')); }
    } else if (command === 'apps') {
      XP.dialog({ title: t('桌面应用', 'Desktop apps'), message: Object.keys(apps).join(' · '), icon: 'info' });
    } else if (command === 'winver') XP.launch('winver');
    else if (command === 'theme') {
      XP.launch('display');
      if (args && !['xp', 'winxp'].includes(args.toLowerCase())) XP.notify(t('桌面主题', 'Desktop theme'), t('此桌面使用 Windows XP 主题。可在显示属性中调整外观。', 'This desktop uses the Windows XP theme. Adjust its appearance in Display Properties.'));
    }
  }
  XP.linux = { open, action: (kind, name, fields) => controllers.get(kind)?.action(name, fields) || Promise.resolve(null), getSession: kind => controllers.get(kind)?.sessionId || '' };
  XP.extraPrograms = (XP.extraPrograms || []).concat(Object.entries(definitions).map(([kind, def]) => ({ app: kind, icon: def.icon, label: def.title })));
  window.addEventListener('xp:linux', event => {
    const detail = event.detail;
    if (detail?.event === 'open' && Object.hasOwn(definitions, detail.kind)) open(detail.kind);
    else if (detail?.event === 'command') desktopCommand(detail);
  });
})();
