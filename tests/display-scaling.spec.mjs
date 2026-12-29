import { test, expect } from '@playwright/test';

async function ready(page, native = false) {
  await page.addInitScript(({ native }) => {
    localStorage.setItem('winoid.setting.welcomed', 'true');
    if (native) {
      window.appearanceCalls = [];
      window.WinoidNative = { postMessage(raw) {
        const request = JSON.parse(raw);
        if (request.type === 'desktopAppearance') appearanceCalls.push(request);
        setTimeout(() => WinoidNative.onmessage?.({ data: JSON.stringify({ requestId: request.requestId, type: request.type, ok: true, data: {} }) }), 0);
      } };
    }
  }, { native });
  await page.goto('/');
  await page.waitForFunction(() => XP?.appsReady && XP?.controls);
}
const displayWindow = page => page.locator('[data-window-id="display-properties"]');
const setRange = (locator, value) => locator.evaluate((node, value) => { node.value = String(value); node.dispatchEvent(new Event('input', { bubbles: true })); }, value);

test('display scale stages, applies to existing windows and persists across reload', async ({ page }) => {
  await ready(page, true);
  const base = await page.evaluate(() => XP.scale);
  await page.evaluate(() => { XP.launch('notepad'); XP.launch('display', { tab: 'appearance' }); });
  const display = displayWindow(page);
  await setRange(display.getByRole('slider', { name: '全局 UI 缩放：', exact: true }), 125);
  await setRange(display.getByRole('slider', { name: '全局字体大小：', exact: true }), 120);
  expect(await page.evaluate(() => XP.scale)).toBe(base);
  await display.getByRole('button', { name: '应用(A)', exact: true }).click();
  expect(await page.evaluate(() => XP.scale)).toBeCloseTo(base * 1.25, 5);
  expect(await page.evaluate(() => parseFloat(getComputedStyle(document.documentElement).fontSize))).toBeCloseTo(14.4, 3);
  await expect.poll(() => page.evaluate(() => appearanceCalls.at(-1)?.fontScale)).toBe(1.2);
  const last = await page.evaluate(() => appearanceCalls.at(-1));
  expect(last.scale).toBeCloseTo(base * 1.25, 5);
  expect(last.viewport.width).toBeGreaterThan(0);
  expect(last.orientation).toBe('landscape');
  const rects = await page.locator('.xp-window').evaluateAll(nodes => nodes.map(node => { const r = node.getBoundingClientRect(); return { left: r.left, top: r.top, right: r.right, bottom: r.bottom }; }));
  const viewport = page.viewportSize();
  for (const r of rects) { expect(r.left).toBeGreaterThanOrEqual(-1); expect(r.top).toBeGreaterThanOrEqual(-1); expect(r.right).toBeLessThanOrEqual(viewport.width + 2); expect(r.bottom).toBeLessThanOrEqual(viewport.height + 2); }
  await page.reload(); await page.waitForFunction(() => XP?.appsReady);
  expect(await page.evaluate(() => XP.scale)).toBeCloseTo(base * 1.25, 5);
  expect(await page.evaluate(() => parseFloat(getComputedStyle(document.documentElement).fontSize))).toBeCloseTo(14.4, 3);
});

test('cancel leaves scale unchanged and orientation uses the desktop listbox', async ({ page }) => {
  await ready(page, true);
  const base = await page.evaluate(() => XP.scale);
  await page.evaluate(() => XP.launch('display', { tab: 'appearance' }));
  let display = displayWindow(page);
  await setRange(display.getByRole('slider', { name: '全局 UI 缩放：', exact: true }), 150);
  await display.getByRole('button', { name: '取消', exact: true }).click();
  expect(await page.evaluate(() => XP.scale)).toBe(base);
  await page.evaluate(() => XP.launch('display', { tab: 'appearance' }));
  display = displayWindow(page);
  await display.getByRole('combobox', { name: '桌面方向', exact: true }).click();
  await page.getByRole('option', { name: '反向横屏', exact: true }).click();
  await display.getByRole('button', { name: '应用(A)', exact: true }).click();
  await expect.poll(() => page.evaluate(() => appearanceCalls.at(-1)?.orientation)).toBe('reverseLandscape');
});

test('text size reaches window controls and applets once while UI scale preserves logical drag coordinates', async ({ page }) => {
  await ready(page);
  await page.evaluate(() => { XP.launch('display', { tab: 'appearance' }); XP.launch('mouse'); XP.launch('notepad'); });
  const selectors = ['.app-properties .app-property-tab', '.xpf-properties .xpf-button', '.app-notepad .app-menu-button'];
  const measure = () => page.evaluate(selectors => selectors.map(s => parseFloat(getComputedStyle(document.querySelector(s)).fontSize)), selectors);
  const baseline = await measure();
  await page.evaluate(() => { XP.saveSetting('desktopTextScale', 120); XP.saveSetting('uiScale', 125); XP.applySettings(); });
  const changed = await measure();
  changed.forEach((size, i) => expect(size / baseline[i]).toBeCloseTo(1.2, 3));
  const panel = page.locator('.xp-window').last(), bar = panel.locator('.xp-titlebar');
  const before = await panel.boundingBox(), b = await bar.boundingBox();
  await page.mouse.move(b.x + 80, b.y + b.height / 2); await page.mouse.down();
  await page.mouse.move(b.x + 120, b.y + b.height / 2 + 25); await page.mouse.up();
  const after = await panel.boundingBox();
  expect(after.x - before.x).toBeCloseTo(40, 0); expect(after.y - before.y).toBeCloseTo(25, 0);
});

test('display scaling fits wide and portrait viewports at both limits', async ({ page }) => {
  await ready(page);
  for (const viewport of [{ width: 2400, height: 1080 }, { width: 800, height: 1280 }]) {
    await page.setViewportSize(viewport);
    for (const percent of [75, 150]) {
      await page.evaluate(percent => { XP.saveSetting('uiScale', percent); XP.saveSetting('desktopTextScale', 140); XP.applySettings(); XP.launch('display', { tab: 'appearance' }); }, percent);
      const screen = await page.locator('#screen').boundingBox(), taskbar = await page.locator('#taskbar').boundingBox();
      expect(screen.width).toBeGreaterThanOrEqual(viewport.width - 1); expect(screen.width).toBeLessThanOrEqual(viewport.width + 3);
      expect(taskbar.y + taskbar.height).toBeLessThanOrEqual(viewport.height + 3);
      const display = displayWindow(page); await expect(display.getByRole('button', { name: '应用(A)', exact: true })).toBeInViewport();
      await page.evaluate(() => XP.showContextMenu(innerWidth, innerHeight, [{ label: '边界检查 Edge check' }]));
      const menu = await page.locator('#context-menu').boundingBox();
      expect(menu.x).toBeGreaterThanOrEqual(0); expect(menu.y).toBeGreaterThanOrEqual(0);
      expect(menu.x + menu.width).toBeLessThanOrEqual(viewport.width);
      expect(menu.y + menu.height).toBeLessThanOrEqual(viewport.height);
      await page.evaluate(() => XP.hideContextMenu());
      await page.screenshot({ path: `test-results/display-${viewport.width}-${percent}.png` });
      await display.locator('.win-close').click();
    }
  }
});

test('floating menu receives XP and Win12 light/dark and reduced motion', async ({page})=>{
  await ready(page,true);
  for (const [theme,mode,reduceMotion] of [['win12','dark',true],['win12','light',false],['xp','light',false]]) {
    await page.evaluate(data=>{
      for(const [key,value] of Object.entries(data))XP.saveSetting(key,value);
      XP.applySettings();
    },{theme,win12Mode:mode,reduceMotion});
    await expect.poll(()=>page.evaluate(()=>appearanceCalls.at(-1))).toMatchObject({theme,mode,reduceMotion});
  }
});
