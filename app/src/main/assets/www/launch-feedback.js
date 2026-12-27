/* XP launch feedback. Keep launch return values and input routing unchanged. */
(() => {
  'use strict';
  const XP = window.XP;
  if (!XP || XP.launchFeedback) return;
  const screen = document.getElementById('screen');
  const pointer = document.getElementById('virtual-cursor');
  const minimumMs = 480, maximumMs = 8000;
  const pending = new Set();
  let scope = null, source = null, frame = 0;
  const ring = document.createElement('span');
  ring.className = 'xp-launch-cursor';
  ring.hidden = true;
  ring.setAttribute('aria-hidden', 'true');
  screen.append(ring);

  function drawCursor() {
    if (!pending.size) { ring.hidden = true; frame = 0; return; }
    ring.hidden = pointer.hidden;
    ring.style.left = (parseFloat(pointer.style.left) + 14) + 'px';
    ring.style.top = (parseFloat(pointer.style.top) + 13) + 'px';
    frame = requestAnimationFrame(drawCursor);
  }
  function refresh() {
    screen.classList.toggle('xp-launch-busy', pending.size > 0);
    if (pending.size && !frame) drawCursor();
    if (!pending.size) { cancelAnimationFrame(frame); frame = 0; ring.hidden = true; }
    XP.syncDesktopInput?.();
  }
  function flash(icon) {
    if (!icon?.isConnected || XP.motionReduced()) return;
    const image = icon.querySelector('img'), rect = image?.getBoundingClientRect();
    if (!rect) return;
    const node = document.createElement('span');
    node.className = 'xp-launch-flash';
    node.setAttribute('aria-hidden', 'true');
    Object.assign(node.style, { left: rect.left + 'px', top: rect.top + 'px', width: rect.width + 'px', height: rect.height + 'px' });
    node.append(image.cloneNode());
    document.body.append(node);
    node.addEventListener('animationend', () => node.remove(), { once: true });
    setTimeout(() => node.remove(), 600);
  }
  for (const type of ['click', 'dblclick', 'keydown']) document.addEventListener(type, event => {
    if (type === 'keydown' && event.key !== 'Enter') return;
    const icon = event.target.closest?.('.desktop-icon');
    if (!icon) return;
    source = icon;
    // Native event dispatch can run microtasks between capture and bubble
    // listeners. Keep the source through the whole event task.
    setTimeout(() => { if (source === icon) source = null; }, 0);
  }, true);

  function finish(token, outcome) {
    if (!pending.has(token)) return;
    clearTimeout(token.deadline);
    clearTimeout(token.release);
    pending.delete(token);
    refresh();
    window.dispatchEvent(new CustomEvent('xp:launchfeedback', { detail: { phase: 'end', outcome, name: token.name, pending: pending.size } }));
  }
  function settle(token) {
    if (token.calling || token.waiting || !pending.has(token)) return;
    clearTimeout(token.release);
    token.release = setTimeout(() => finish(token, token.failed ? 'failed' : 'complete'), Math.max(0, minimumMs - (performance.now() - token.started)));
  }
  function watch(token, promise) {
    if (!promise || typeof promise.then !== 'function' || token.promises.has(promise)) return;
    token.promises.add(promise); token.waiting++;
    clearTimeout(token.release);
    Promise.resolve(promise).then(
      result => { if (result?.ready) watch(token, result.ready); token.waiting--; settle(token); },
      () => { token.failed = true; token.waiting--; settle(token); }
    );
  }
  function invoke(name, callback) {
    if (scope) return callback();
    const token = { name, started: performance.now(), calling: true, waiting: 0, failed: false, promises: new Set() };
    pending.add(token);
    token.deadline = setTimeout(() => finish(token, 'timeout'), maximumMs);
    flash(source); refresh();
    window.dispatchEvent(new CustomEvent('xp:launchfeedback', { detail: { phase: 'start', name, pending: pending.size } }));
    scope = token;
    try {
      const result = callback();
      watch(token, result);
      watch(token, result?.ready);
      return result;
    } catch (error) { token.failed = true; throw error; }
    finally { scope = null; token.calling = false; settle(token); }
  }
  const launch = XP.launch, openFile = XP.openFile, cursorState = XP.cursorState;
  XP.launch = function(name, ...args) { return invoke(String(name || ''), () => launch.call(this, name, ...args)); };
  if (openFile) XP.openFile = function(node, ...args) { return invoke('file', () => openFile.call(this, node, ...args)); };
  XP.cursorState = function() {
    const state = cursorState.call(this);
    return pending.size ? { ...state, kind: 'progress', hotspotX: state.theme === 'xp' ? 0 : 2, hotspotY: state.theme === 'xp' ? 0 : 2, width: 32, height: 32 } : state;
  };
  // Browser attach happens through a deferred bridge request; observe its real
  // ready promise rather than mistaking the synchronous window for completion.
  if (window.XPBrowserHost?.create) {
    const create = XPBrowserHost.create;
    XPBrowserHost.create = function(...args) {
      const host = create.apply(this, args);
      if (scope) watch(scope, host.ready);
      return host;
    };
  }
  if (XP.browserRequest) {
    const request = XP.browserRequest;
    XP.browserRequest = function(...args) {
      const result = request.apply(this, args);
      if (scope) watch(scope, result);
      return result;
    };
  }
  XP.launchFeedback = Object.freeze({ get busy() { return pending.size > 0; }, get pending() { return pending.size; } });
  window.addEventListener('pagehide', () => { for (const token of [...pending]) finish(token, 'cancelled'); });
})();
