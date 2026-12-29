import { test, expect } from '@playwright/test';

const launch = (page, app, args) => page.evaluate(([name, params]) => { XP.launch(name, params); }, [app, args]);
async function start(page, settings = {}) {
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('response', response => { if (response.status() >= 400) errors.push(response.url()); });
  await page.addInitScript(initial => {
    if (localStorage.getItem('winoid.setting.welcomed')) return;
    for (const [key, value] of Object.entries(initial)) localStorage.setItem('winoid.setting.' + key, JSON.stringify(value));
  }, { welcomed:true, theme:'win12', wallpaper:'win12', ...settings });
  await page.goto('/');
  await page.waitForFunction(() => window.XP?.win12);
  return errors;
}
async function select(page, name, choice) {
  await page.getByRole('combobox',{name,exact:true}).click();
  await page.getByRole('option',{name:choice}).click();
}

test('Theme preview, cancel, apply and switching back keep windows and separate icon positions', async ({ page }) => {
  const errors = await start(page,{theme:'xp',wallpaper:'bliss',iconPositions:{computer:{x:315,y:30}}});
  const screen = page.locator('#screen');
  await launch(page,'notepad');
  await page.locator('.app-notepad-editor').fill('unsaved');
  await launch(page,'display',{tab:'theme'});
  await select(page,'主题','Windows 12');
  await select(page,'颜色模式','深色');
  await expect(page.locator('.app-display-preview')).toHaveAttribute('data-mode','dark');
  await page.locator('.app-dialog-actions').getByText('取消').click();
  await expect(screen).not.toHaveAttribute('data-theme','win12');
  await launch(page,'display',{tab:'theme'});
  await select(page,'主题','Windows 12');
  await page.locator('.app-dialog-actions').getByText('应用').click();
  await expect(screen).toHaveAttribute('data-mode','light');
  await expect(page.locator('[data-id=computer]')).toHaveCSS('left','9px');
  await page.click('#w12-mode');
  await expect(screen).toHaveCSS('background-image',/dark.webp/);
  await expect(page.getByRole('combobox',{name:'颜色模式'})).toHaveText('深色');
  await select(page,'主题','Windows XP');
  await page.locator('.app-dialog-actions').getByText('确定').click();
  await expect(screen).toHaveCSS('background-image',/bliss.jpg/);
  await expect(page.locator('#w12-mode')).toHaveCount(0);
  await expect(page.locator('[data-id=computer]')).toHaveCSS('left','315px');
  await expect(page.locator('.app-notepad-editor')).toHaveValue('unsaved');
  await expect(page.locator('.xp-titlebar img')).toHaveAttribute('src',/icons\/notepad.png/);
  await page.click('#start-button');
  await expect(page.locator('#all-programs-button')).toBeVisible();
  expect(errors).toEqual([]);
});

test('Start searches real applications and files, excludes deleted files, and launches documents',async ({page}) => {
  const errors = await start(page);
  await page.evaluate(() => {
    XP.fs.create('documents','demo.txt','sample','text/plain');
    const gone = XP.fs.create('documents','removed.txt','gone','text/plain');
    XP.fs.remove(gone.id);
  });
  await page.click('#w12-search');
  const search = page.locator('#start-menu input');
  await expect(search).toBeFocused();
  await expect(page.locator('.w12-pins button')).toHaveCount(12);
  await page.getByText('所有应用 ›').click();
  await expect(page.locator('.w12-pins button[title="扫雷"]')).toBeAttached();
  await page.locator('.w12-more button.w12-accent').click();
  await expect(page.locator('.w12-recent')).toContainText('demo.txt');
  await search.fill('removed');
  await expect(page.locator('.w12-left .w12-list button')).toHaveCount(0);
  await search.fill('demo'); await search.press('Enter');
  await expect(page.locator('.app-notepad-editor')).toHaveValue('sample');
  await page.click('#w12-search'); await search.fill('计算器'); await search.press('Enter');
  await expect(page.locator('.app-calculator')).toBeVisible();
  await page.click('#start-button');
  await page.locator('.w12-folders button[title="文档"]').click();
  await expect(page.locator('.app-file-view')).toContainText('demo.txt');
  expect(errors).toEqual([]);
});

test('Settings and widgets persist, task manager tracks real windows, lock resumes session',async ({page}) => {
  const errors = await start(page,{wallpaper:'blue',desktopColor:'#13579b'});
  await page.dblclick('[data-id=settings]');
  const settings = page.locator('[data-window-id=w12-settings]');
  for (const b of await settings.locator('aside .w12-item').all()) {
    await b.click(); await expect(settings.locator('main .w12-item').first()).toBeVisible();
  }
  await settings.locator('.w12-search').fill('深色');
  await settings.locator('main .w12-item').click();
  await expect(page.locator('#screen')).toHaveCSS('background-color','rgb(19, 87, 155)');
  await page.click('#w12-widgets');
  await page.getByTitle('编辑小组件').click();
  await page.locator('.w12-widget-list button[title="计算器"]').click();
  await page.click('#w12-widgets'); await expect(page.locator('#tray-popup')).toBeHidden();
  await page.reload();
  await expect(page.locator('#screen')).toHaveAttribute('data-mode','dark');
  await page.click('#w12-widgets');
  await expect(page.locator('.w12-widget-list button[title="计算器"]')).toHaveCount(0);
  await page.locator('.w12-widget-list button[title="记事本"]').click();
  await page.click('.win-min'); await page.keyboard.press('Control+Shift+Escape');
  await expect(page.locator('#start-menu')).toBeHidden();
  await page.locator('.w12-panel aside button[title="已最小化"]').click();
  await page.locator('.w12-task-row .w12-item').click();
  await expect(page.locator('.app-notepad-editor')).toBeVisible();
  await page.click('#start-button'); await page.click('button[title="锁定"]');
  await page.getByText('登录',{exact:true}).click();
  await expect(page.locator('.app-notepad-editor')).toBeVisible();
  await page.locator('.task-button[title="任务管理器"]').click();
  await page.locator('.w12-panel aside button[title="应用"]').click();
  await page.locator('.w12-task-row .w12-accent').click();
  await expect(page.locator('.app-notepad-editor')).toHaveCount(0);
  expect(errors).toEqual([]);
});

test('Touch, English, scaling and taskbar overflow keep Start and window controls accessible',async ({browser}) => {
  const page = await browser.newPage({hasTouch:true,viewport:{width:345,height:730}});
  try {
    const errors = await start(page,{language:'en',uiScale:150});
    await page.evaluate(() => { for (let i=0;i<12;i++) XP.openWindow({id:'demo'+i,title:'Window '+i}); });
    await page.tap('#w12-mode'); await page.tap('#start-button');
    await expect(page.locator('#start-menu')).toBeInViewport({ratio:.99});
    await page.tap('.w12-pins button[title="Calculator"]');
    await expect(page.locator('.app-calculator')).toBeVisible();
    await page.tap('#clock-button'); await expect(page.locator('.calendar-grid')).toBeVisible();
    await page.setViewportSize({width:800,height:360});
    await page.tap('#w12-files'); await page.tap('[data-window-id=explorer] .win-max');
    const bounds = await page.locator('[data-window-id=explorer]').boundingBox();
    await expect(page.locator('#taskbar')).toBeHidden();
    expect(Math.abs(bounds.y+bounds.height-page.viewportSize().height)).toBeLessThan(2);
    await page.tap('[data-window-id=explorer] .win-max');
    await expect(page.locator('#taskbar')).toBeVisible();
    expect(errors).toEqual([]);
  } finally { await page.close(); }
});

test('cold start reports the saved theme on the first native appearance message', async ({page}) => {
  await page.addInitScript(() => {
    window.bootThemes = [];
    window.WinoidNative = { postMessage(raw) {
      const request = JSON.parse(raw);
      if (request.type === 'desktopAppearance') bootThemes.push(request.theme);
      setTimeout(() => WinoidNative.onmessage?.({data:JSON.stringify({...request,ok:true,data:{}})}),0);
    } };
  });
  const errors = await start(page);
  expect(await page.evaluate(() => bootThemes[0])).toBe('win12');
  await launch(page,'display',{tab:'theme'});
  await select(page,'主题','Windows XP');
  await page.locator('.app-dialog-actions').getByText('确定').click();
  await expect.poll(() => page.evaluate(() => bootThemes.at(-1))).toBe('xp');
  await page.reload();
  expect(await page.evaluate(() => bootThemes[0])).toBe('xp');
  expect(errors).toEqual([]);
});

test('Windows 12 restart animates before login, can be skipped and respects reduced motion', async ({page}) => {
  const errors = await start(page);
  await page.click('#start-button');
  await page.locator('.w12-date [title="电源"]').click();
  await page.locator('.session-action').filter({hasText:'重新启动'}).click();
  await page.getByRole('button',{name:'继续',exact:true}).click();
  const splash = page.locator('.w12-boot');
  const login = page.locator('.w12-login');
  await expect(splash).toHaveText('Windows 12');
  await expect(splash.locator('img')).toHaveAttribute('src','assets/win12/flag.svg');
  await expect(login).toHaveCount(0);
  await expect(login).toBeVisible({timeout:6500});
  const restart = () => page.evaluate(() => XP.win12.boot(document.getElementById('session-overlay')));
  await restart();
  await splash.click();
  await expect(login).toBeVisible();
  await restart();
  await page.keyboard.press('Escape');
  await expect(login).toBeVisible();
  await page.emulateMedia({reducedMotion:'reduce'});
  await restart();
  await expect(splash).toHaveCount(0);
  await expect(login).toBeVisible();
  expect(errors).toEqual([]);
});
