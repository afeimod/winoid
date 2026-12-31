import {test,expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';

const catalog=await readFile('apeshop/index.json','utf8');
const total=JSON.parse(catalog).apps.length;
test.beforeEach(async({page})=>{
  await page.addInitScript(()=>{
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.language','"en"');
  });
  await page.route(/^https:/,route=>route.abort());
  await page.route('https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/index.json',route=>route.fulfill({
    contentType:'application/json',headers:{'access-control-allow-origin':'*'},body:catalog
  }));
  await page.goto('/');
});

test('store sections, categories and search keep their visible state in sync',async({page})=>{
  await page.evaluate(()=>{XP.launch('apeshop')});
  const store=page.locator('.ape-shop'),search=store.getByRole('searchbox',{name:'Search apps'});
  await expect(store.locator('article')).toHaveCount(total);
  await expect(store.locator('.ape-results')).toHaveText(total+' apps');
  await expect(store.locator('.ape-hero')).toBeVisible();
  await store.getByRole('button',{name:'Games',exact:true}).click();
  await expect(store.locator('article')).toHaveCount(2);
  await expect(store.locator('.ape-hero')).toBeHidden();
  await search.fill('a missing application');
  await expect(store.locator('article')).toHaveCount(0);
  await expect(store.locator('.ape-empty')).toContainText('No matching applications');
  await store.getByRole('button',{name:'Clear search'}).click();
  await expect(search).toBeFocused();
  await expect(store.locator('article')).toHaveCount(2);
  await store.getByRole('button',{name:'Installed',exact:true}).click();
  await expect(store.getByRole('button',{name:'Installed',exact:true})).toHaveAttribute('aria-pressed','true');
  await expect(store.locator('.ape-nav-count')).toHaveText('0');
  await expect(store.locator('.ape-empty')).toContainText('No installed applications');
  await expect(store.locator('.ape-categories')).toBeHidden();
  await store.getByRole('button',{name:'Explore apps'}).click();
  await expect(store.getByRole('button',{name:'Discover',exact:true})).toHaveAttribute('aria-pressed','true');
  await store.getByRole('button',{name:'All',exact:true}).click();
  await expect(store.locator('article')).toHaveCount(total);
  await expect(store.locator('.ape-hero')).toBeVisible();
});

test('store adapts to narrow windows in XP and dark Win12 without horizontal overflow',async({page},testInfo)=>{
  await page.evaluate(()=>{XP.launch('apeshop')});
  const store=page.locator('.ape-shop');
  await expect(store.locator('article')).toHaveCount(total);
  for(const theme of ['xp','win12']){
    await page.evaluate(theme=>{XP.saveSetting('theme',theme);XP.saveSetting('win12Mode',theme==='win12'?'dark':'light');XP.applySettings();},theme);
    for(const width of [924,540,354]){
      await page.evaluate(width=>{
        const win=XP.getWindow('apeshop');win.box.width=width+6;win.el.style.width=(width+6)+'px';
      },width);
      await expect.poll(()=>store.evaluate(el=>el.clientWidth)).toBeGreaterThanOrEqual(width-1);
      const layout=await store.evaluate(el=>{
        const main=el.querySelector('main'),nav=el.querySelector('.ape-navigation'),search=el.querySelector('.ape-search');
        return {overflow:el.scrollWidth-el.clientWidth,mainOverflow:main.scrollWidth-main.clientWidth,
          navTop:nav.getBoundingClientRect().top,searchTop:search.getBoundingClientRect().top,
          columns:getComputedStyle(el.querySelector('.ape-list')).gridTemplateColumns.split(' ').length};
      });
      expect(layout.overflow).toBeLessThanOrEqual(1);
      expect(layout.mainOverflow).toBeLessThanOrEqual(1);
      await expect(store.getByRole('button',{name:'Local install',exact:true})).toBeInViewport();
      if(width<600){expect(layout.navTop).toBeLessThan(layout.searchTop);expect(layout.columns).toBe(width<430?1:2);}
      if((theme==='xp'&&width===924)||(theme==='win12'&&width===354))await page.screenshot({path:testInfo.outputPath('store-'+theme+'-'+width+'.png'),animations:'disabled'});
    }
  }
});

test('loading skeletons resolve and both motion preferences stop the store animations',async({page})=>{
  let release;
  const gate=new Promise(resolve=>{release=resolve});
  await page.route('**/apeshop/index.json',async route=>{
    await gate;
    await route.fulfill({contentType:'application/json',headers:{'access-control-allow-origin':'*'},body:catalog});
  });
  await page.evaluate(()=>{XP.launch('apeshop')});
  const store=page.locator('.ape-shop');
  await expect(store.locator('.ape-list')).toHaveAttribute('aria-busy','true');
  await expect(store.locator('.ape-skeleton')).toHaveCount(4);
  await page.emulateMedia({reducedMotion:'reduce'});
  expect(await store.locator('.ape-skeleton').first().evaluate(el=>getComputedStyle(el,'::after').animationName)).toBe('none');
  release();
  await expect(store.locator('article')).toHaveCount(total);
  await expect(store.locator('.ape-skeleton')).toHaveCount(0);
  await expect(store.locator('.ape-list')).toHaveAttribute('aria-busy','false');
  await expect(store.locator('.ape-art-window')).toHaveCSS('animation-name','none');
  await page.emulateMedia({reducedMotion:'no-preference'});
  await page.evaluate(()=>{XP.saveSetting('reduceMotion',true);XP.applySettings()});
  await expect(store.locator('.ape-art-window')).toHaveCSS('animation-name','none');
  await expect(store.getByRole('button',{name:'Local install',exact:true})).toHaveCSS('transition-duration','0s');
});
