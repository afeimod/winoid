import {test,expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';

const clock = await readFile('apeshop/winoid.clock.ape','utf8');
const html = await readFile('apeshop/winoid.html.ape','utf8');
const icon = id => `.desktop-icon[data-id="ape-${id}"]`;
const app = id => `[data-window-id="ape-${id}"] iframe`;
const confirm = page => page.getByRole('dialog').getByRole('button',{name:'Install',exact:true}).click();
test.beforeEach(async ({page}) => {
  await page.addInitScript(() => {
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.language','"en"');
  });
  await page.route('https://raw.githubusercontent.com/**', route => route.abort());
  await page.goto('/');
  await expect(page.locator('[data-id="apeshop"]')).toBeVisible();
});

test('offline shop installs clock, widget survives reload and uninstall',async({page})=>{
  await page.locator('[data-id="apeshop"]').dblclick();
  const shop = page.locator('.ape-shop');
  await expect(shop.locator('.ape-item')).toHaveCount(2);
  await expect(shop.locator('.app-status')).toContainText('Offline');
  await shop.locator('article').first().getByText('Install',{exact:true}).click();
  await confirm(page);
  await page.locator('[data-window-id="apeshop"] .win-min').click();
  await page.locator(icon('winoid.clock')).dblclick();
  const frame=page.frameLocator(app('winoid.clock'));
  await frame.locator('#theme').selectOption('mint');
  await frame.locator('#style').selectOption('analog');
  await frame.locator('#enabled').check();
  const widget=page.locator('.ape-widget');
  await expect(widget).toBeVisible();
  await frame.locator('#width').fill('197');
  await frame.locator('#width').press('Tab');
  await expect(widget).toHaveCSS('width','197px');
  await frame.locator('#opacity').press('ArrowLeft');
  await expect(widget).toHaveCSS('opacity','0.99');
  await page.reload();
  await expect(widget).toHaveCSS('width','197px');
  await expect.poll(()=>page.frameLocator('.ape-widget iframe').locator('canvas').evaluate(c=>c.getContext('2d').getImageData(c.width/2,c.height/2,1,1).data[3])).toBe(255);
  await page.locator(icon('winoid.clock')).dblclick();
  await expect(frame.locator('#theme')).toHaveValue('mint');
  await page.evaluate(()=>{XP.launch('apeshop')});
  await shop.getByText('Installed',{exact:true}).click();
  await shop.getByText('Uninstall',{exact:true}).click();
  await page.getByRole('dialog').getByText('Uninstall',{exact:true}).click();
  await expect(widget).toHaveCount(0);
  await expect(page.locator(icon('winoid.clock'))).toHaveCount(0);
  await expect(page.locator(app('winoid.clock'))).toHaveCount(0);
});

test('Explorer import, HTML association and sandboxed source preview', async({page})=>{
  const chooser=page.waitForEvent('filechooser');
  await page.evaluate(()=>{XP.importFiles('documents')});
  await (await chooser).setFiles({name:'browser.APE',mimeType:'application/octet-stream',buffer:Buffer.from(html)});
  await page.evaluate(()=>{XP.launch('explorer','documents')});
  await page.locator('.app-file-item').filter({hasText:'browser.APE'}).dblclick();
  await confirm(page);
  await expect(page.locator(icon('winoid.html'))).toBeVisible();
  await page.evaluate(()=>{XP.openFile(XP.fs.create('desktop','hello.html','<h1>First</h1><script>document.body.textContent="unsafe"</script>','text/plain'))});
  const viewer=page.frameLocator(app('winoid.html'));
  const preview=viewer.frameLocator('iframe');
  await expect(preview.locator('h1')).toHaveText('First');
  await viewer.locator('#source').click();
  await viewer.locator('textarea').fill('<p>Second</p>');
  await viewer.locator('#show').click();
  await expect(preview.locator('p')).toHaveText('Second');
  await page.evaluate(()=>{XP.openFile(XP.fs.create('desktop','next.htm','<h2>Next</h2>','text/html'))});
  await expect(preview.locator('h2')).toHaveText('Next');
});

test('GitHub listing, invalid packages, cancellation and custom JS isolation',async({page})=>{
  const custom={...JSON.parse(clock),id:'demo.game',name:'Counter',html:`<button>0</button><script>
    document.querySelector('button').onclick=e=>e.target.textContent=+e.target.textContent+1;
    try { parent.XP.launch('notepad'); } catch { document.body.dataset.isolated='yes'; }
    </script>`};
  const {html:code,...meta}=custom;
  await page.route('https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/*',route=>route.fulfill({
    headers:{'Access-Control-Allow-Origin':'*'},json:route.request().url().endsWith('index.json')?{format:'ape/1',apps:[{...meta,file:'demo.ape'}]}:custom
  }));
  await page.evaluate(()=>{XP.ape.install('not valid')});
  await expect(page.getByRole('dialog')).toContainText('Invalid APE');
  await page.getByRole('dialog').getByText('OK').click();
  await page.evaluate(()=>{XP.launch('apeshop')});
  await expect(page.locator('.ape-shop article')).toContainText('Counter');
  const install=page.locator('.ape-shop article').getByText('Install',{exact:true});
  await install.click();
  await page.getByRole('dialog').getByText('Cancel',{exact:true}).click();
  await expect(page.locator(icon(custom.id))).toHaveCount(0);
  await install.click();await confirm(page);
  await page.locator(icon(custom.id)).dblclick();
  const game=page.frameLocator(app(custom.id));
  await expect(game.locator('body')).toHaveAttribute('data-isolated','yes');
  await game.locator('button').click();await expect(game.locator('button')).toHaveText('1');
});
