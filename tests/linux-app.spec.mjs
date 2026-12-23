import { test, expect } from '@playwright/test';

async function nativeDesktop(page) {
  await page.addInitScript(() => {
    localStorage.setItem('winoid.setting.welcomed', 'true');
    window.linuxCalls = [];
    window.linuxModel = { next: 0, sessions: {}, attachDelay: 0, rejectAction: '', unready: false };
    const respond = (r, data = {}, error = null, delay = 0) => setTimeout(() => {
      if (r.requestId) WinoidNative.onmessage?.({ data: JSON.stringify({ type: r.type, requestId: r.requestId, ok: !error, ...(error ? { error } : { data }) }) });
    }, delay);
    window.WinoidNative = { postMessage(raw) {
      const r = JSON.parse(raw); linuxCalls.push(r);
      if (!['linux', 'linuxLayout', 'linuxInput'].includes(r.type)) { respond(r); return; }
      if (r.type !== 'linux') return;
      if (r.action === 'attach') {
        const sessionId = `${r.kind}-${++linuxModel.next}`;
        const state = { kind: r.kind, sessionId, status: linuxModel.unready ? 'installing' : 'ready' };
        linuxModel.sessions[sessionId] = state; respond(r, { state }, null, linuxModel.attachDelay); return;
      }
      const state = linuxModel.sessions[r.sessionId];
      if (!state || state.kind !== r.kind) { respond(r, null, 'stale_session'); return; }
      if (r.action === 'detach') { delete linuxModel.sessions[r.sessionId]; respond(r); return; }
      if (linuxModel.rejectAction === r.action) { respond(r, null, 'not_implemented'); return; }
      if (r.action === 'fullscreen') window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: r.kind, sessionId: r.sessionId, event: 'fullscreen', enabled: r.enabled } }));
      respond(r, { state });
    } };
  });
  await page.goto('/');
  await page.waitForFunction(() => XP?.linux);
}
const surface = (page, kind) => page.locator(`.xp-window[data-window-id="linux-${kind}"]`);
const lastLayout = (page, kind) => page.evaluate(kind => linuxCalls.filter(c => c.type === 'linuxLayout' && c.kind === kind).at(-1), kind);

test('browser preview exposes genuine terminal and X11 entries, preserves cmd, and explains Android requirement', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('winoid.setting.welcomed', 'true'));
  await page.goto('/');
  await expect(page.locator('#desktop [data-id="linux-terminal"]')).toHaveText('Winoid 终端');
  await expect(page.locator('#desktop [data-id="linux-x11"]')).toHaveText('X11 显示');
  await page.locator('#desktop [data-id="linux-terminal"]').dblclick();
  await expect(surface(page, 'terminal').locator('.linux-hint')).toContainText('浏览器预览无法运行真实终端或 X11 显示');
  await expect(surface(page, 'terminal').locator('.linux-app')).toHaveAttribute('data-state', 'error');
  expect(await page.evaluate(() => XP.linux.getSession('terminal'))).toBe('');
  await page.locator('#start-button').click();
  await page.locator('#all-programs-button').click();
  await expect(page.locator('#programs-menu').getByRole('button', { name: 'Winoid 终端', exact: true })).toBeVisible();
  await expect(page.locator('#programs-menu').getByRole('button', { name: 'X11 显示', exact: true })).toBeVisible();
  await page.locator('#programs-menu').getByRole('button', { name: '命令提示符', exact: true }).click();
  await expect(page.locator('.app-cmd')).toBeVisible();
});

test('native layout uses viewport geometry through scaling, occlusion, minimization, and restoration', async ({ page }) => {
  await nativeDesktop(page);
  await page.evaluate(() => XP.launch('terminal'));
  const win = surface(page, 'terminal');
  await expect(win.locator('.linux-app')).toHaveAttribute('data-state', 'ready');
  await expect.poll(async () => (await lastLayout(page, 'terminal'))?.visible).toBe(true);
  expect(await lastLayout(page, 'terminal')).toMatchObject({ kind: 'terminal', sessionId: 'terminal-1', active: true, viewport: { width: 1024, height: 768 } });
  const actual = await win.locator('.linux-viewport').boundingBox();
  const initial = await lastLayout(page, 'terminal');
  expect(initial.rect.x).toBeCloseTo(actual.x, 1); expect(initial.rect.width).toBeCloseTo(actual.width, 1);
  await page.evaluate(() => { document.getElementById('screen').style.transform = 'scale(0.75)'; });
  await expect.poll(async () => (await lastLayout(page, 'terminal')).rect.width).toBeCloseTo(actual.width * 0.75, 1);
  await page.evaluate(() => XP.openWindow({ id: 'linux-cover', title: 'Cover', x: 80, y: 120, width: 500, height: 300 }));
  await expect.poll(async () => (await lastLayout(page, 'terminal')).occluders.length).toBeGreaterThan(0);
  await expect.poll(async () => (await lastLayout(page, 'terminal')).active).toBe(false);
  await page.evaluate(() => { XP.getWindow('linux-cover').close(); XP.getWindow('linux-terminal').minimize(); });
  await expect.poll(async () => (await lastLayout(page, 'terminal')).visible).toBe(false);
  await page.evaluate(() => XP.getWindow('linux-terminal').focus());
  await expect.poll(async () => (await lastLayout(page, 'terminal')).visible).toBe(true);
  expect((await lastLayout(page, 'terminal')).seq).toBeGreaterThan(initial.seq);
  await expect.poll(() => page.evaluate(() => linuxCalls.filter(c => c.type === 'desktopInput' && c.action === 'state').at(-1))).toMatchObject({ target: 'linux', linuxSessionId: 'terminal-1', linuxKind: 'terminal' });
});

test('native state, focus, fullscreen and close events are isolated by kind and session', async ({ page }) => {
  await nativeDesktop(page);
  await page.evaluate(() => { XP.launch('terminal'); XP.launch('x11'); });
  await expect(surface(page, 'x11').locator('.linux-app')).toHaveAttribute('data-state', 'ready');
  await page.evaluate(() => {
    window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'x11', sessionId: 'terminal-1', event: 'close' } }));
    window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'terminal', sessionId: 'stale', event: 'close' } }));
    window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'terminal', sessionId: 'terminal-1', event: 'focus' } }));
  });
  await expect(surface(page, 'terminal')).toBeVisible();
  await expect.poll(() => page.evaluate(() => XP.activeWindow.id)).toBe('linux-terminal');
  await page.evaluate(() => window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'terminal', sessionId: 'terminal-1', event: 'fullscreen', enabled: true } })));
  await expect(surface(page, 'terminal')).toHaveClass(/desktop-fullscreen/);
  await expect.poll(async () => (await lastLayout(page, 'terminal')).fullscreen).toBe(true);
  await page.evaluate(() => window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'terminal', sessionId: 'terminal-1', event: 'state', state: { kind: 'terminal', sessionId: 'terminal-1', status: 'stopped' } } })));
  await expect(surface(page, 'terminal').locator('.linux-status')).toContainText('Linux 会话已停止');
  await page.evaluate(() => window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'terminal', sessionId: 'terminal-1', event: 'close' } })));
  await expect(surface(page, 'terminal')).toHaveCount(0);
  await expect(surface(page, 'x11')).toBeVisible();
  await expect.poll(() => page.evaluate(() => linuxCalls.some(c => c.action === 'detach' && c.sessionId === 'terminal-1'))).toBe(true);
});

test('late attachment closes only its original session and native open focuses one X11 window', async ({ page }) => {
  await nativeDesktop(page);
  await page.evaluate(() => { linuxModel.attachDelay = 250; XP.launch('terminal'); });
  await expect.poll(() => page.evaluate(() => linuxCalls.filter(c => c.action === 'attach').length)).toBe(1);
  await page.evaluate(() => { XP.getWindow('linux-terminal').close(); linuxModel.attachDelay = 0; XP.launch('terminal'); });
  await expect(surface(page, 'terminal').locator('.linux-app')).toHaveAttribute('data-linux-session-id', 'terminal-2');
  await expect.poll(() => page.evaluate(() => linuxCalls.some(c => c.action === 'detach' && c.sessionId === 'terminal-1'))).toBe(true);
  expect(await page.evaluate(() => Object.keys(linuxModel.sessions))).toEqual(['terminal-2']);
  await page.evaluate(() => { for (let i = 0; i < 2; i++) window.dispatchEvent(new CustomEvent('xp:linux', { detail: { kind: 'x11', event: 'open' } })); });
  await expect(surface(page, 'x11')).toHaveCount(1);
  await expect.poll(() => page.evaluate(() => linuxCalls.filter(c => c.action === 'attach' && c.kind === 'x11').length)).toBe(1);
});

test('menus dispatch real native actions and preserve failures and bootstrap states', async ({ page }) => {
  await nativeDesktop(page);
  await page.evaluate(() => { linuxModel.unready = true; XP.launch('terminal'); });
  await expect(surface(page, 'terminal').locator('.linux-status')).toHaveText('正在安装 Linux 环境…');
  await expect(surface(page, 'terminal').locator('.linux-hint')).toBeVisible();
  await surface(page, 'terminal').locator('.win-menu').click();
  for (const label of ['设置…', '键盘', '复制', '粘贴', '减小字号', '增大字号', '符号键栏', '重建会话']) {
    await expect(page.locator('#context-menu').getByRole('menuitem', { name: label, exact: true })).toBeVisible();
  }
  await page.locator('#context-menu').getByRole('menuitem', { name: '重建会话', exact: true }).click();
  await expect.poll(() => page.evaluate(() => linuxCalls.some(c => c.type === 'linux' && c.action === 'recreate' && c.sessionId === 'terminal-1'))).toBe(true);
  await page.evaluate(() => { linuxModel.rejectAction = 'paste'; XP.linux.action('terminal', 'paste'); });
  await expect(surface(page, 'terminal').locator('.linux-status')).toContainText('not_implemented');
  await expect(surface(page, 'terminal').locator('.linux-app')).toHaveAttribute('data-state', 'error');
});

test('pointer release ordering, keyboard forwarding and minimize cancellation preserve input streams', async ({ page }) => {
  await nativeDesktop(page);
  await page.evaluate(() => XP.launch('terminal'));
  await expect(surface(page, 'terminal').locator('.linux-app')).toHaveAttribute('data-state', 'ready');
  const box = await surface(page, 'terminal').locator('.linux-viewport').boundingBox();
  const x = box.x + 80, y = box.y + 80;
  await page.mouse.move(x, y); await page.mouse.down(); await page.mouse.move(x + 30, y + 20); await page.mouse.up();
  await expect.poll(() => page.evaluate(() => linuxCalls.filter(c => c.type === 'linuxInput' && c.action === 'up').length)).toBe(1);
  const stream = await page.evaluate(() => linuxCalls.filter(c => c.type === 'linuxInput' && ['down', 'move', 'up'].includes(c.action)).map(c => c.action));
  expect(stream.indexOf('down')).toBeLessThan(stream.indexOf('up')); expect(stream.indexOf('move')).toBeLessThan(stream.indexOf('up'));
  await page.keyboard.press('Control+c');
  await expect.poll(() => page.evaluate(() => linuxCalls.some(c => c.type === 'linuxInput' && c.action === 'key' && c.key === 'c' && c.ctrlKey && c.eventType === 'down'))).toBe(true);
  await page.mouse.down();
  await page.evaluate(() => XP.getWindow('linux-terminal').minimize());
  await expect.poll(() => page.evaluate(() => linuxCalls.filter(c => c.type === 'linuxInput' && c.action === 'cancel').length)).toBe(1);
  await page.mouse.up();
  await page.evaluate(() => XP.getWindow('linux-terminal').close());
  await expect.poll(() => page.evaluate(() => linuxCalls.some(c => c.type === 'linux' && c.action === 'detach'))).toBe(true);
  expect((await lastLayout(page, 'terminal'))).toMatchObject({ visible: false, active: false });
});
