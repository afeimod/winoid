import {test,expect} from '@playwright/test';

test.beforeEach(async({page})=>{
  await page.addInitScript(()=>{
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.language','"en"');
  });
  await page.goto('/');
  await page.evaluate(()=>{
    XP.nativeAvailable=true;
    const catalog={locales:['zh_CN.utf8','en_US.utf8','C.UTF-8'],
      components:{dxvk:['dxvk-new','dxvk-old','dxvk-1.10.3'],wined3d:['wined3d-test'],vkd3d:['vkd3d-test'],fexcore:['fex-test'],wowbox64:['box-test','wowbox64-0.4.2']},
      choices:{BOX64_DYNAREC_BIGBLOCK:['0','1','2','3'],WINOID_WINE_VULKAN:['renderer','turnip','system','custom','loader']},
      environment:{BOX64_DYNAREC_BIGBLOCK:'3',WINEESYNC:'1',WINOID_WINE_VULKAN:'renderer',WINOID_WINE_VULKAN_ICD:''},
      defaults:{graphics:'dxvk',dxvk:'dxvk-new',wined3d:'builtin',vkd3d:'vkd3d-test',translator:'builtin',fexcore:'fex-test',wowbox64:'box-test',locale:'zh_CN.utf8',fonts:true,resolution:'auto'}};
    window.wineSettings={...catalog.defaults,environment:{...catalog.environment}};
    window.wineCalls=[];
    const request=XP.browserRequest;
    XP.browserRequest=async(type,data)=>{
      if(type!=='apeLinux')return request(type,data);
      wineCalls.push(structuredClone(data));
      if(data.action==='wineSettingsSave'){
        if(window.wineRunning)throw Error('wine_settings_running');
        window.wineSettings=structuredClone(data.settings);
      }
      return {catalog,settings:structuredClone(window.wineSettings)};
    };
    XP.openWindow({id:'wine-test',title:'Wine example',content:XP.element('p','','Test')});
  });
});

test('window menu opens shared Wine settings above window operations and persists selection',async({page})=>{
  await page.locator('[data-window-id="wine-test"] .win-menu').click();
  const menu=page.locator('#context-menu');
  const labels=await menu.innerText();
  expect(labels.indexOf('Wine global settings')).toBeLessThan(labels.indexOf('Minimize'));
  await menu.getByText('Wine global settings',{exact:true}).click();
  const window=page.locator('[data-window-id="wine-global-settings"]');
  await expect(window.locator('select[name="wined3d"]')).toBeDisabled();
  await window.locator('select[name="graphics"]').selectOption('wined3d',{force:true});
  await expect(window.locator('select[name="dxvk"]')).toBeDisabled();
  await window.locator('select[name="wined3d"]').selectOption('wined3d-test',{force:true});
  await window.locator('select[name="translator"]').selectOption('wowbox64',{force:true});
  await expect(window.locator('select[name="fexcore"]')).toBeEnabled();
  await expect(window.locator('select[name="wowbox64"]')).toBeEnabled();
  await window.locator('select[name="locale"]').selectOption('en_US.utf8',{force:true});
  await window.getByRole('button',{name:'Save',exact:true}).click();
  await expect(window).toContainText('Applies to every Wine APE');
  expect(await page.evaluate(()=>wineCalls.find(call=>call.action==='wineSettingsSave').settings)).toMatchObject({graphics:'wined3d',wined3d:'wined3d-test',translator:'wowbox64',locale:'en_US.utf8'});
  await window.locator('.win-close').click();
  await page.evaluate(()=>XP.openWineSettings());
  await expect(window.locator('select[name="locale"]')).toHaveValue('en_US.utf8');
  await expect(window.locator('select[name="graphics"]')).toHaveValue('wined3d');
});

test('running sessions block saving and defaults require explicit save',async({page})=>{
  await page.evaluate(()=>{window.wineRunning=true;XP.openWineSettings();});
  const window=page.locator('[data-window-id="wine-global-settings"]');
  await window.locator('select[name="locale"]').selectOption('en_US.utf8',{force:true});
  await window.getByRole('button',{name:'Save',exact:true}).click();
  await expect(window).toContainText('Stop running Wine sessions');
  expect(await page.evaluate(()=>wineSettings.locale)).toBe('zh_CN.utf8');
  await window.getByRole('button',{name:'Restore defaults',exact:true}).click();
  await expect(window.locator('select[name="locale"]')).toHaveValue('zh_CN.utf8');
  expect(await page.evaluate(()=>wineCalls.filter(call=>call.action==='wineSettingsSave').length)).toBe(1);
});

test('PAL4 compatibility selects Chinese DXVK and WowBox64 and requires saving',async({page})=>{
  await page.evaluate(()=>XP.openWineSettings());
  const window=page.locator('[data-window-id="wine-global-settings"]');
  await window.getByRole('button',{name:'PAL4 compatibility settings',exact:true}).click();
  await expect(window.locator('select[name="dxvk"]')).toHaveValue('dxvk-1.10.3');
  await expect(window.locator('select[name="translator"]')).toHaveValue('wowbox64');
  expect(await page.evaluate(()=>wineCalls.filter(call=>call.action==='wineSettingsSave').length)).toBe(0);
  await window.getByRole('button',{name:'Save',exact:true}).click();
  expect(await page.evaluate(()=>wineSettings)).toMatchObject({locale:'zh_CN.utf8',fonts:true,graphics:'dxvk',
    dxvk:'dxvk-1.10.3',translator:'wowbox64',wowbox64:'wowbox64-0.4.2',resolution:'1024x768',environment:{WINEESYNC:'0'}});
});

test('shared resolution saves presets and custom dimensions and validates bounds',async({page})=>{
  await page.evaluate(()=>XP.openWineSettings());
  const window=page.locator('[data-window-id="wine-global-settings"]');
  const mode=window.locator('select[name="resolutionMode"]');
  await expect(mode).toHaveValue('auto');
  await mode.selectOption('1920x1080');
  await window.getByRole('button',{name:'Save',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>wineSettings.resolution)).toBe('1920x1080');
  await mode.selectOption('custom');
  await window.getByRole('spinbutton',{name:'Width (pixels)',exact:true}).fill('1343');
  await window.getByRole('spinbutton',{name:'Height (pixels)',exact:true}).fill('813');
  await window.getByRole('button',{name:'Save',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>wineSettings.resolution)).toBe('1343x813');
  await expect(mode).toHaveValue('custom');
  await window.locator('.win-close').click();
  await page.evaluate(()=>XP.openWineSettings());
  await expect(window.getByRole('spinbutton',{name:'Width (pixels)',exact:true})).toHaveValue('1343');
  await window.getByRole('spinbutton',{name:'Width (pixels)',exact:true}).fill('2561');
  await window.getByRole('button',{name:'Save',exact:true}).click();
  expect(await page.evaluate(()=>wineSettings.resolution)).toBe('1343x813');
  await window.getByRole('button',{name:'Restore defaults',exact:true}).click();
  await expect(mode).toHaveValue('auto');
  await window.getByRole('button',{name:'Save',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>wineSettings.resolution)).toBe('auto');
});

test('Vulkan driver and explicit ICD are saved independently of Direct3D',async({page})=>{
  await page.evaluate(()=>XP.openWineSettings());
  const win=page.locator('[data-window-id="wine-global-settings"]');
  await win.locator('select[name="WINOID_WINE_VULKAN"]').selectOption('custom',{force:true});
  await win.getByRole('textbox',{name:'Custom ICD path (optional)',exact:true}).fill('/app/drivers/mesa/icd.json');
  await win.getByRole('button',{name:'Save',exact:true}).click();
  expect(await page.evaluate(()=>wineSettings)).toMatchObject({graphics:'dxvk',environment:{
    WINOID_WINE_VULKAN:'custom',WINOID_WINE_VULKAN_ICD:'/app/drivers/mesa/icd.json'}});
});
