/* Built-in ARM64 userspace management. Native code owns unpacking and diagnostics. */
(() => {
  'use strict';
  const {element:E,t}=XP;
  XP.arm64PreparationText=s=>{
    if(s.ready)return t('ARM64 环境已就绪','ARM64 userspace is ready');
    if(s.phase==='failed')return t('环境准备失败：','Runtime preparation failed: ')+s.error;
    const steps={checking:t('检查运行环境','Checking runtime'),copying:t('读取内置组件','Reading bundled components'),ubuntu:t('解压 Ubuntu ARM64','Extracting Ubuntu ARM64'),graphics:t('解压图形运行库','Extracting graphics libraries'),glibc:t('安装 glibc 运行库','Installing glibc'),support:t('安装游戏运行库','Installing game libraries'),execution:t('验证原生程序执行','Checking native execution')};
    return (steps[s.step]||t('正在准备 Linux ARM64','Preparing Linux ARM64'))+(s.totalBytes>0?' · '+Math.floor(s.completedBytes*100/s.totalBytes)+'%':'');
  };
  XP.prepareArm64Runtime=async(update=()=>{},cancelled=()=>false)=>{
    let s=await XP.browserRequest('arm64Runtime',{action:'prepare'});
    const deadline=Date.now()+15*60*1000;
    while(!cancelled()){
      update(s);
      if(s.ready)return true;
      if(s.supported===false||s.phase==='failed')throw Object.assign(new Error(s.detail||s.error||t('此设备不支持 ARM64。','ARM64 is unavailable.')),{code:s.error||'arm64_required',runtime:s});
      if(Date.now()>deadline)throw Object.assign(new Error(t('Linux 准备超时，请打开 ARM64 运行环境查看诊断。','Linux preparation timed out. Open ARM64 Runtime for diagnostics.')),{code:'linux_prepare_timeout',runtime:s});
      await new Promise(resolve=>setTimeout(resolve,500));
      if(cancelled())return false;
      s=await XP.browserRequest('arm64Runtime',{action:'state'});
    }
    return false;
  };
  XP.openGpuDrivers=(onUse)=>{
    const previous=XP.getWindow('gpu-drivers');
    if(previous){previous.useGpuDriver=onUse;previous.focus();return previous;}
    const root=E('div','arm64-panel gpu-driver-panel'),status=E('p'),output=E('pre'),actions=E('div','arm64-actions');
    status.setAttribute('role','status');
    const choice=E('select','xp-input');choice.setAttribute('aria-label',t('已安装 Vulkan 驱动','Installed Vulkan driver'));
    const install=E('button','xp-button',t('安装驱动包…','Install driver package…'));
    const use=E('button','xp-button',t('使用所选驱动','Use selected driver'));
    const probe=E('button','xp-button',t('验证所选驱动','Test selected driver'));
    const refresh=E('button','xp-button',t('刷新','Refresh'));
    const description=E('p','',t('可导入 ARM64 Vulkan 驱动（ZIP / TZST / TAR.ZST）。普通驱动含 meta.json；内置 Wrapper 使用安卓系统 Vulkan。保留驱动原始二进制及 libc 类型。','Import ARM64 Vulkan drivers (ZIP / TZST / TAR.ZST). Standard drivers include meta.json. The bundled Wrapper uses Android system Vulkan. Driver binaries and their libc type are preserved.'));
    const path=E('p','',t('Wine 的 Vulkan 与 OpenGL 传输独立。glibc 驱动可供 glibc Wine 直连；Android Bionic 驱动由兼容的运行时或桥接加载。下方验证仅测试 Bionic Zink OpenGL。','Wine Vulkan is independent of OpenGL transport. glibc drivers can be used directly by glibc Wine; Android Bionic drivers need a matching runtime or bridge. The test below checks Bionic Zink OpenGL only.'));
    let closed=false,ready=false,installed=false,selectedId=null;
    const win=XP.openWindow({id:'gpu-drivers',title:t('GPU 驱动管理','GPU drivers'),icon:'linux-terminal',width:660,height:490,minWidth:340,minHeight:280,content:root});
    win.useGpuDriver=onUse;
    const close=win.close;win.close=function(...args){closed=true;return close.apply(this,args);};
    async function request(action,fields={}){
      [install,use,probe,refresh,choice].forEach(b=>b.disabled=true);
      status.textContent=t('正在处理…','Working…');
      try{
        if(!XP.nativeAvailable)throw Error(t('请在 Android 版 Winoid 中使用。','Open Winoid on Android.'));
        const s=await XP.browserRequest('arm64Runtime',{action,...fields});if(closed)return;
        if(s.cancelled){status.textContent=t('已取消安装','Installation cancelled');return;}
        const driver=s.gpuDriver||{};ready=driver.adrenotoolsReady===true;
        selectedId=driver.selectedId||null;
        choice.replaceChildren();
        for(const d of driver.drivers||[]){const o=E('option','',d.name+(d.builtIn?t(' · 内置',' · Built-in'):'')+(d.loader==='system'?' · Android':d.loader==='wrapper'?' · Wrapper':d.loader==='glibc'?' · glibc':' · Bionic')+' · '+d.library);o.value=d.id;choice.append(o);}
        installed=choice.options.length>0;
        if(installed)choice.value=driver.selectedId||choice.options[0].value;
        else{const o=E('option','',t('尚未安装自定义驱动','No custom driver installed'));o.value='';choice.append(o);}
        status.textContent=action==='gpuTest'?(s.gpuTestPassed?t('Bionic OpenGL 3.3 绘制验证通过','Bionic OpenGL 3.3 draw test passed'):t('驱动验证失败，详细输出如下。','Driver test failed. See the output below.')):
          action==='importDriver'?t('驱动已安装并选中','Driver installed and selected'):!ready?t('Bionic 验证组件不可用；仍可安装和选择 Wine 驱动。','Bionic test components unavailable; Wine drivers can still be installed and selected.'):t('驱动管理已就绪','Driver manager ready');
        output.textContent=[driver.name||'',driver.loader==='wrapper'?'Wrapper ICD → Android system Vulkan':'',driver.customDriver||'',...(driver.missingLibraries||[]),s.gpuTest||''].filter(Boolean).join('\n');
        return s;
      }catch(error){if(!closed)status.textContent=error.message;}
      finally{if(!closed){install.disabled=!XP.nativeAvailable;use.disabled=!installed;probe.disabled=!ready||!installed;refresh.disabled=false;choice.disabled=!installed;}}
    }
    install.onclick=()=>request('importDriver');refresh.onclick=()=>request('state');
    choice.onchange=()=>request('selectDriver',{driverId:choice.value});
    use.onclick=async()=>{const s=await request('selectDriver',{driverId:choice.value});if(s&&!s.cancelled)win.useGpuDriver?.(s.gpuDriver);};
    probe.onclick=async()=>{
      if(choice.value!==selectedId){const s=await request('selectDriver',{driverId:choice.value});if(!s||s.cancelled||closed)return;}
      return request('gpuTest',{backend:choice.value==='system'?'gles-system':'zink-custom'});
    };
    actions.append(install,use,probe,refresh);root.append(description,path,choice,actions,status,output);
    request('state');return win;
  };
  XP.openArm64Runtime=()=>{
    const previous=XP.getWindow('arm64-runtime');if(previous){previous.focus();return previous;}
    const root=E('div','arm64-panel'),description=E('p','',t('内置 Ubuntu ARM64 环境供 Linux 启动器 APE、游戏与终端共用，连接 Android GPU、X11 和音频。其他 APE 保持原有运行方式。','Linux-launcher APEs, games and the terminal share Ubuntu ARM64 with Android GPU, X11 and audio. Other APEs keep their existing runtime.'));
    const status=E('p'),output=E('pre'),actions=E('div','arm64-actions');status.setAttribute('role','status');
    const backend=E('select','xp-input'),backendLabel=E('label','',t('GPU 自检后端','GPU test backend'));
    backend.setAttribute('aria-label',t('GPU 自检后端','GPU test backend'));
    for(const [value,label] of [['kgsl','Mesa KGSL'],['zink','Zink + Turnip'],['gles-system',t('Android GPU（系统 GLES）','Android GPU (system GLES)')],['zink-system',t('Bionic Zink + 系统 Vulkan','Bionic Zink + system Vulkan')],['zink-custom',t('Bionic Zink + 自定义 Vulkan','Bionic Zink + custom Vulkan')],['android-compat',t('KGSL GL 3.3 / GLSL 330','KGSL GL 3.3 / GLSL 330')]]){const option=E('option','',label);option.value=value;backend.append(option);}
    backendLabel.append(backend);
    const buttons=[backend];let poll,closed=false;
    async function load(action){
      buttons.forEach(b=>b.disabled=true);status.textContent=t('正在处理…','Working…');
      try {
        if(!XP.nativeAvailable)throw Error(t('请在 Android 版 Winoid 中使用。','Open Winoid on Android.'));
        const s=await XP.browserRequest('arm64Runtime',{action,...(action==='gpuTest'?{backend:backend.value}:{})});
        if(closed)return;
        status.textContent=!s.supported?t('此设备不支持 ARM64。','ARM64 is unavailable.'):s.phase||s.ready?XP.arm64PreparationText(s):t('运行组件已内置，等待首次准备。','Runtime components are bundled and ready to unpack.');
        clearTimeout(poll);if(s.phase==='preparing')poll=setTimeout(()=>load('state'),1000);
        const installed=value=>value?t('已检测到','Detected'):t('未安装','Not installed');
        output.textContent=[s.distribution||'Linux ARM64','Fast runtime · glibc '+s.glibc,'X11 DISPLAY='+s.display,
          t('原生 X11 画面：','Native X11 view: ')+(s.x11Connected?t('已连接','Connected'):t('未连接','Not connected')),
          t('X11 套接字：','X11 socket: ')+(s.x11SocketPresent?t('已检测到','Present'):t('未启动','Not running')),s.x11Socket||'',
          s.gpuDriver?.name||'',s.gpuDriver?.customDriver||'','FEX '+installed(s.fex),'Wine '+installed(s.wine),t('x86_64 根文件系统 ','x86_64 rootfs ')+installed(s.x86Rootfs),'',t('Linux 根目录 ','Linux root ')+(s.linuxRoot||s.root),t('快速运行库 ','Fast runtime ')+s.root,t('用户目录 ','Home ')+s.home,t('模块目录 ','Modules ')+s.modules,'',s.detail||'',s.executionLog||'',s.selfTest||'',s.selfTestPassed===false?t('自检失败，请保留输出。','Diagnostic failed. Keep this output.'):'',s.gpuTest||'',typeof s.gpuTestPassed==='boolean'?(s.gpuTestPassed?t('GPU 绘制自检通过；具体后端见输出，游戏 OpenGL 能力与帧率仍需验证。','GPU draw test passed; see the backend in the output and verify game OpenGL support and FPS in Minecraft.'):t('GPU 绘制自检失败，请保留输出。','GPU draw test failed. Keep this output.')):''].filter(Boolean).join('\n');
      }catch(error){status.textContent=error.message;}
      finally{buttons.forEach(b=>b.disabled=false);}
    }
    for(const [action,label] of [['importDriver',t('导入 Vulkan 驱动包','Import Vulkan driver package')],['prepare',t('准备环境','Prepare')],['selfTest',t('Linux 自检','Linux diagnostics')],['gpuTest',t('GPU 绘制自检','GPU draw test')],['openDisplay',t('打开原生 X11 显示','Open native X11 display')],['state',t('刷新状态','Refresh')]]){
      const b=E('button','xp-button',label);b.onclick=()=>load(action);buttons.push(b);actions.append(b);
    }
    const terminal=E('button','xp-button',t('打开终端','Open terminal'));terminal.onclick=()=>XP.launch('terminal');actions.append(terminal);
    const drivers=E('button','xp-button',t('GPU 驱动管理','GPU drivers'));drivers.onclick=()=>XP.openGpuDrivers();actions.append(drivers);
    const usage=E('pre');usage.textContent='winoid-arm64 help\nwinoid-arm64 shell\nwinoid-arm64 run /absolute/program\nWINOID_LINUX_RENDERER=zink winoid-arm64 native /absolute/glibc-arm64-program\nwinoid-arm64 bionic-shell\nwinoid-arm64 bionic /absolute/android-arm64-program\nwinoid-arm64 fex --version\nwinoid-arm64 exe /absolute/program.exe';
    const note=E('p','',t('FEX、Wine 和 x86 根文件系统需另行安装兼容模块。EXE 的运行还取决于模块依赖、X11、音频及设备支持。','FEX, Wine and an x86 rootfs require compatible modules. EXE support also depends on their libraries, X11, audio and the device.'));
    root.append(description,backendLabel,actions,status,output,usage,note);
    const win=XP.openWindow({id:'arm64-runtime',title:t('ARM64 运行环境','ARM64 Runtime'),icon:'linux-terminal',width:700,height:540,minWidth:340,minHeight:280,content:root});
    const close=win.close;win.close=function(...args){closed=true;clearTimeout(poll);return close.apply(this,args);};
    load('state');return win;
  };
})();
