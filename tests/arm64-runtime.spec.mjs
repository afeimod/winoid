import {test,expect} from '@playwright/test';

test.beforeEach(async({page})=>{
  await page.addInitScript(()=>{
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.language','"en"');
  });
  await page.route(/^https:\/\//,route=>route.abort());
  await page.goto('/');
  await expect(page.locator('[data-id="apeshop"]')).toBeVisible();
});

for(const passed of [true,false]){
  test(`ARM64 GPU draw test exposes the native result (${passed})`,async({page})=>{
    await page.evaluate(passed=>{
      XP.nativeAvailable=true;window.arm64Calls=[];
      XP.browserRequest=async(type,data)=>{
        arm64Calls.push({type,...data});
        return {supported:true,ready:true,glibc:'2.44',root:'/runtime',home:'/home',modules:'/modules',display:':13',
          ...(data.action==='gpuTest'?{gpuTestPassed:passed,gpuTest:passed?
            'WINOID_GPU_RENDERER=Adreno (TM) 740\nWINOID_GPU_STAGE=draw_readback_passed':
            'WINOID_GPU_ERROR=probe_readback'}:{})};
      };
      XP.openArm64Runtime();
    },passed);
    const panel=page.locator('.arm64-panel');
    await panel.getByRole('button',{name:'GPU draw test',exact:true}).click();
    await expect(panel.locator('pre').first()).toContainText(passed?'GPU draw test passed':'GPU draw test failed');
    await expect(panel.locator('pre').first()).toContainText(passed?'Adreno (TM) 740':'WINOID_GPU_ERROR=probe_readback');
    if(passed)await expect(panel.locator('pre').first()).toContainText('verify game OpenGL support and FPS in Minecraft');
    expect(await page.evaluate(()=>arm64Calls)).toEqual([
      {type:'arm64Runtime',action:'state'},{type:'arm64Runtime',action:'gpuTest',backend:'kgsl'}
    ]);
    await expect(panel.getByRole('button',{name:'GPU draw test',exact:true})).toBeEnabled();
  });
}

test('ARM64 draw diagnostics only request Zink when selected',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.arm64Calls=[];
    XP.browserRequest=async(type,data)=>{
      arm64Calls.push({type,...data});
      return {supported:true,ready:true,gpuTestPassed:true,gpuTest:'WINOID_GPU_BACKEND=zink-turnip'};
    };
    XP.openArm64Runtime();
  });
  const panel=page.locator('.arm64-panel');
  await panel.getByRole('combobox',{name:'GPU test backend',exact:true}).click();
  await page.getByRole('option',{name:'Zink + Turnip',exact:true}).click();
  await panel.getByRole('button',{name:'GPU draw test',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>arm64Calls.at(-1))).toEqual({type:'arm64Runtime',action:'gpuTest',backend:'zink'});
  await expect(panel.locator('pre').first()).toContainText('WINOID_GPU_BACKEND=zink-turnip');
});

test('ARM64 panel starts the native X11 view and refreshes the actual connection state',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.arm64Calls=[];window.x11Connected=false;
    XP.browserRequest=async(type,data)=>{
      arm64Calls.push({type,...data});
      return {supported:true,ready:true,glibc:'2.44',root:'/runtime',home:'/home',modules:'/modules',display:':13',
        x11Connected:window.x11Connected,x11SocketPresent:window.x11Connected,x11Socket:'/android/tmp/.X11-unix/X13'};
    };
    XP.openArm64Runtime();
  });
  const panel=page.locator('.arm64-panel'),output=panel.locator('pre').first();
  await expect(output).toContainText('Native X11 view: Not connected');
  await panel.getByRole('button',{name:'Open native X11 display',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>arm64Calls.map(c=>c.action))).toEqual(['state','openDisplay']);
  await expect(output).toContainText('/android/tmp/.X11-unix/X13');
  await page.evaluate(()=>{window.x11Connected=true;});
  await panel.getByRole('button',{name:'Refresh',exact:true}).click();
  await expect(output).toContainText('Native X11 view: Connected');
  await expect(output).toContainText('X11 socket: Present');
});

test('ARM64 panel follows background extraction and displays the real failure',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.runtimeFailed=false;
    XP.browserRequest=async()=>({supported:true,ready:false,phase:runtimeFailed?'failed':'preparing',step:'graphics',completedBytes:60,totalBytes:100,
      ...(runtimeFailed?{error:'linux_prepare_failed',detail:'FileSystemException: cannot create symbolic link'}:{})});
    XP.openArm64Runtime();
  });
  const panel=page.locator('.arm64-panel');
  await expect(panel.getByRole('status')).toHaveText('Extracting graphics libraries · 60%');
  await page.evaluate(()=>{runtimeFailed=true;});
  await expect(panel.getByRole('status')).toContainText('Runtime preparation failed');
  await expect(panel.locator('pre').first()).toContainText('cannot create symbolic link');
  await expect(panel.getByRole('button',{name:'Prepare',exact:true})).toBeEnabled();
});

test('native game installation can exceed two minutes while ordinary bridge calls remain bounded',async({page})=>{
  await page.addInitScript(()=>{
    if(window!==top)return;
    window.testNativeMessages=[];
    window.WinoidNative={postMessage(raw){testNativeMessages.push(JSON.parse(raw));}};
  });
  await page.reload();
  await expect(page.locator('[data-id="apeshop"]')).toBeVisible();
  await page.clock.install();
  await page.evaluate(()=>{
    window.longResult='pending';window.normalResult='pending';
    XP.browserRequest('apeMinecraft',{action:'start'}).then(()=>longResult='ready').catch(e=>longResult=e.code);
    XP.browserRequest('arm64Runtime',{action:'state'}).catch(e=>normalResult=e.code);
  });
  await page.clock.fastForward(121000);
  expect(await page.evaluate(()=>({longResult,normalResult}))).toEqual({longResult:'pending',normalResult:'timeout'});
  await page.evaluate(()=>{
    const m=testNativeMessages.find(m=>m.type==='apeMinecraft'&&m.action==='start');
    WinoidNative.onmessage({data:JSON.stringify({type:'apeMinecraft',requestId:m.requestId,ok:true,data:{mode:'software'}})});
  });
  await expect.poll(()=>page.evaluate(()=>longResult)).toBe('ready');
});

test('driver manager installs, selects and tests the selected custom Vulkan driver',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.driverCalls=[];window.driverInstalled=false;
    XP.browserRequest=async(type,data)=>{
      driverCalls.push({type,...data});
      if(data.action==='importDriver')driverInstalled=true;
      return {supported:true,ready:true,gpuDriver:{adrenotoolsReady:true,name:driverInstalled?'Turnip test':'',selectedId:driverInstalled?'driver1':null,
        customDriver:driverInstalled?'/private/driver1/vulkan.adreno.so':null,
        drivers:driverInstalled?[{id:'driver1',name:'Turnip test',library:'vulkan.adreno.so'}]:[]},
        ...(data.action==='gpuTest'?{gpuTestPassed:true,gpuTest:'WINOID_GPU_CUSTOM_DRIVER_MAPPED=1\nWINOID_GPU_STAGE=guest_gl33_draw_passed'}:{})};
    };
    XP.openGpuDrivers(()=>{window.driverApplied=true;});
  });
  const panel=page.locator('.gpu-driver-panel');
  await expect(panel.getByRole('button',{name:'Use selected driver',exact:true})).toBeDisabled();
  await expect(panel.getByRole('status')).toHaveText('Driver manager ready');
  await panel.getByRole('button',{name:'Install driver package…',exact:true}).click();
  await expect(panel.getByRole('status')).toHaveText('Driver installed and selected');
  await expect(panel.locator('select')).toHaveValue('driver1');
  await panel.getByRole('button',{name:'Test selected driver',exact:true}).click();
  await expect(panel.locator('pre')).toContainText('WINOID_GPU_CUSTOM_DRIVER_MAPPED=1');
  await expect(panel.getByRole('status')).toContainText('Bionic OpenGL 3.3 draw test passed');
  await panel.getByRole('button',{name:'Use selected driver',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>window.driverApplied)).toBe(true);
  expect(await page.evaluate(()=>driverCalls)).toEqual([
    {type:'arm64Runtime',action:'state'},{type:'arm64Runtime',action:'importDriver'},
    {type:'arm64Runtime',action:'gpuTest',backend:'zink-custom'},{type:'arm64Runtime',action:'selectDriver',driverId:'driver1'}
  ]);
});

test('bundled wrapper is selectable before any import and is applied explicitly',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.driverCalls=[];
    XP.browserRequest=async(type,data)=>{
      driverCalls.push({type,...data});
      return {gpuDriver:{adrenotoolsReady:true,selectedId:null,drivers:[
        {id:'builtin1',name:'Vulkan Wrapper',library:'usr/lib/libvulkan_wrapper.so',loader:'wrapper',builtIn:true}
      ]}};
    };
    XP.openGpuDrivers(()=>{window.builtinApplied=true;});
  });
  const panel=page.locator('.gpu-driver-panel');
  await expect(panel.locator('select option')).toHaveText('Vulkan Wrapper · Built-in · Wrapper · usr/lib/libvulkan_wrapper.so');
  await expect(panel.locator('select')).toHaveValue('builtin1');
  await panel.getByRole('button',{name:'Test selected driver',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>driverCalls.map(c=>c.action))).toEqual(['state','selectDriver','gpuTest']);
  expect(await page.evaluate(()=>driverCalls[1].driverId)).toBe('builtin1');
  await panel.getByRole('button',{name:'Use selected driver',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>window.builtinApplied)).toBe(true);
  expect(await page.evaluate(()=>driverCalls.at(-1))).toEqual({type:'arm64Runtime',action:'selectDriver',driverId:'builtin1'});
});

test('missing Bionic probe libraries do not block Wine driver installation',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;
    XP.browserRequest=async()=>({gpuDriver:{adrenotoolsReady:false,drivers:[],missingLibraries:['libmain_hook.so']}});
    XP.openGpuDrivers();
  });
  const panel=page.locator('.gpu-driver-panel');
  await expect(panel.getByRole('status')).toContainText('Bionic test components unavailable');
  await expect(panel.locator('pre')).toContainText('libmain_hook.so');
  await expect(panel.getByRole('button',{name:'Install driver package…',exact:true})).toBeEnabled();
  await expect(panel.getByRole('button',{name:'Test selected driver',exact:true})).toBeDisabled();
});


test('Android native driver can be selected and tested without importing a package',async({page})=>{
  await page.evaluate(()=>{
    XP.nativeAvailable=true;window.driverCalls=[];window.systemApplied=false;
    XP.browserRequest=async(type,data)=>{
      driverCalls.push({type,...data});
      return {gpuDriver:{adrenotoolsReady:true,selectedId:'system',loader:'system',name:'Android native driver',drivers:[
        {id:'system',loader:'system',name:'Android native driver',library:'Vulkan / GLES',builtIn:true}
      ]}};
    };
    XP.openGpuDrivers(driver=>{systemApplied=driver.loader==='system';});
  });
  const panel=page.locator('.gpu-driver-panel');
  await expect(panel.locator('select')).toHaveValue('system');
  await expect(panel.getByRole('button',{name:'Use selected driver',exact:true})).toBeEnabled();
  await panel.getByRole('button',{name:'Test selected driver',exact:true}).click();
  await panel.getByRole('button',{name:'Use selected driver',exact:true}).click();
  await expect.poll(()=>page.evaluate(()=>systemApplied)).toBe(true);
  expect(await page.evaluate(()=>driverCalls)).toEqual([
    {type:'arm64Runtime',action:'state'},
    {type:'arm64Runtime',action:'gpuTest',backend:'gles-system'},
    {type:'arm64Runtime',action:'selectDriver',driverId:'system'}
  ]);
});
