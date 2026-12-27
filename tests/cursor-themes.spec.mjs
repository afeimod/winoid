import { test, expect } from '@playwright/test';
import { access } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const cursorRoot = fileURLToPath(new URL('../app/src/main/assets/www/assets/cursors/', import.meta.url));
const cursorKinds = ['default', 'pointer', 'text', 'move', 'ew-resize', 'ns-resize', 'nwse-resize', 'nesw-resize', 'progress'];
const themes = ['ink', 'glacier', 'mint', 'iris', 'amber', 'rose', 'ivory', 'ocean', 'cherry', 'citrus', 'copper', 'aurora', 'graphite', 'cobalt'];

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('winoid.setting.welcomed', 'true'));
  await page.goto('/');
  await page.waitForFunction(() => XP?.controls);
});

test('cursor schemes include complete pointer sets and apply to the desktop', async ({ page }) => {
  for (const theme of themes) {
    for (const kind of cursorKinds) await access(path.join(cursorRoot, theme, `${kind}.png`));
  }
  await page.evaluate(() => XP.launch('mouse', { tab: 'pointers' }));
  const panel = page.locator('[data-window-id="xpf-mouse"]');
  const schemes = panel.locator('.xpf-scheme');
  await expect(schemes).toHaveCount(themes.length + 1);
  await panel.locator('.xpf-scheme[data-scheme="aurora"]').click();
  await panel.getByRole('button', { name: '应用(A)' }).click();
  await expect(page.locator('#screen')).toHaveAttribute('data-cursor-theme', 'aurora');
  await expect.poll(() => page.evaluate(() => localStorage.getItem('winoid.setting.cursorTheme'))).toBe('"aurora"');
  await expect(panel.locator('.xpf-shape img').last()).toHaveAttribute('src', /aurora\/progress\.png$/);
});

test('cursor feedback honors reduced-motion preference and remains keyboard reachable', async ({ page }) => {
  await page.evaluate(() => XP.launch('mouse', { tab: 'pointers' }));
  const panel = page.locator('[data-window-id="xpf-mouse"]');
  const testArea = panel.locator('.xpf-ring-test');
  await testArea.focus();
  await expect(testArea).toBeFocused();
  await page.evaluate(() => { XP.saveSetting('reduceMotion', true); XP.applySettings(); });
  await testArea.click();
  await expect(testArea.locator('.xpf-test-wave')).toHaveCount(0);
  await expect(page.locator('#screen')).toHaveClass(/xpf-reduce-motion/);
});
