import { test, expect } from '@playwright/test';

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('winoid.setting.welcomed', 'true'));
  await page.goto('/');
  await page.waitForFunction(() => window.XP?.shortcuts && window.XP?.appsReady);
});

test('shortcut creation, launch and edited name survive reload', async ({ page }) => {
  const id = await page.evaluate(() => XP.shortcuts.create({kind:'xp', app:'notepad', label:'测试记事本', icon:'notepad'}).id);
  const icon = page.locator('.desktop-icon').filter({ hasText: '测试记事本' });
  await icon.dblclick();
  await expect(page.getByRole('region', { name: '无标题 - 记事本', exact: true })).toBeVisible();
  await page.evaluate(id => { const entry=XP.getDesktopEntries().find(e=>e.id===id); XP.shortcuts.edit(entry); }, id);
  await page.getByLabel('名称', {exact:true}).fill('重命名快捷方式');
  await page.getByRole('button', {name:'保存',exact:true}).click();
  await page.reload();
  await expect(page.locator('.desktop-icon').filter({hasText:'重命名快捷方式'})).toBeVisible();
  expect(await page.evaluate(id => XP.shortcuts.read(XP.fs.get(id)).app, id)).toBe('notepad');
});

async function dropFromStart(page, item, x, y) {
  await page.locator('#start-button').click();
  const box = await item.boundingBox();
  await page.mouse.move(box.x+box.width/2, box.y+box.height/2);
  await page.mouse.down();
  await expect(page.locator('.shortcut-drag-ghost')).toBeVisible();
  await page.mouse.move(x, y, {steps:12});
  await page.mouse.up();
  await expect(page.locator('#start-menu')).toBeHidden();
  await expect(page.locator('.shortcut-drag-ghost')).toHaveCount(0);
}

test('start menu long press drops a working shortcut on the desktop', async ({ page }) => {
  await dropFromStart(page, page.locator('#start-menu [data-shortcut-app=notepad]'), 750, 120);
  await expect(page.locator('.desktop-icon[aria-label="记事本"]')).toHaveCount(1);
  expect(await page.evaluate(() => XP.fs.list('desktop').some(n => XP.shortcuts.read(n)?.app === 'notepad'))).toBe(true);
});

async function setTheme(page, theme) {
  await page.evaluate(value => { XP.saveSetting('theme', value); XP.applySettings(); }, theme);
}

test('round trip through Windows 12 keeps desktop shortcuts and reuses Start menu drops', async ({ page }) => {
  const noteId = await page.evaluate(() => {
    XP.saveSetting('desktopEntrySettings', {media:{label:'我的播放器'},network:{hidden:true}});
    XP.saveSetting('iconPositions', {'linux-terminal':{x:350,y:30}});
    return XP.shortcuts.create({app:'notepad',label:'随手记',icon:'notepad'}).id;
  });
  const icons = page.locator('#desktop .desktop-icon');
  const ids = () => icons.evaluateAll(nodes => nodes.map(n => n.dataset.id));
  const before = await ids();
  await setTheme(page, 'win12');
  expect(await ids()).toEqual(expect.arrayContaining(before));
  await expect(page.locator('[data-id=media]')).toHaveText('我的播放器');
  await expect(page.locator('#desktop [data-id=network]')).toHaveCount(0);
  await dropFromStart(page, page.locator('.w12-pins [data-shortcut-app=terminal]'), 940, 80);
  await expect(page.locator('[data-id=linux-terminal]')).toHaveCSS('left','905px');
  await dropFromStart(page, page.locator('.w12-pins [data-shortcut-app=notepad]'), 940, 210);
  await expect(page.locator('#desktop [aria-label="随手记"]')).toHaveCSS('top','190px');
  await setTheme(page, 'xp');
  await page.reload();
  await expect(page.locator('[data-id=linux-terminal]')).toHaveCSS('left','350px');
  expect(await ids()).toEqual(before);
  expect(await page.evaluate(() => XP.fs.list('desktop').filter(n => XP.shortcuts.read(n)).map(n => n.id))).toEqual([noteId]);
});

test('an existing matching shortcut replaces only the redundant default icon', async ({ page }) => {
  const file = await page.evaluate(() => {
    XP.shortcuts.create({app:'video',label:'电影',icon:'media'});
    return XP.shortcuts.create({app:'video',label:'视频播放器',icon:'media'}).id;
  });
  for (const theme of ['win12','xp']) {
    await setTheme(page, theme);
    await expect(page.locator('#desktop [aria-label="视频播放器"]')).toHaveAttribute('data-id',file);
    await expect(page.locator('#desktop [aria-label="电影"]')).toHaveCount(1);
  }
});

test('Windows 12 leaves room for saved shortcuts and distinguishes Explorer folders', async ({ page }) => {
  const id = await page.evaluate(() => {
    const file = XP.shortcuts.create({app:'explorer',args:'pictures',label:'我的照片',icon:'pictures'});
    XP.saveSetting('win12IconPositions', {[file.id]:{x:9,y:438}});
    return file.id;
  });
  await setTheme(page, 'win12');
  const photos = page.locator('#desktop [aria-label="我的照片"]');
  await expect(photos).toHaveCSS('top','438px');
  await page.locator('#desktop [data-id=documents]').click({trial:true,timeout:2000});
  await dropFromStart(page, page.locator('.w12-folders button[title="图片"]'), 940, 190);
  await expect(photos).toHaveCSS('top','170px');
  expect(await page.evaluate(() => XP.fs.list('desktop').filter(n => XP.shortcuts.read(n)).map(n => n.id))).toEqual([id]);
});

test('Android shortcut launches the exact selected component', async ({ page }) => {
  await page.evaluate(() => {
    window.shortcutCalls=[];
    XP.browserRequest=async(type,body)=>{shortcutCalls.push({type,...body});return {sessionId:'test-session',status:'waiting_layout'};};
    XP.shortcuts.create({kind:'android',packageName:'example.app',activityName:'example.app.Main',label:'Android 示例'});
  });
  await page.locator('.desktop-icon').filter({hasText:'Android 示例'}).dblclick();
  await expect.poll(() => page.evaluate(() => shortcutCalls.filter(m=>m.type==='appWindow'))).toContainEqual({type:'appWindow',action:'attach',packageName:'example.app',activityName:'example.app.Main'});
  await expect(page.locator('.xp-window[data-window-id="android-app-example.app"]')).toBeVisible();
});
