// Trusted fixed Minecraft launcher, with the same streaming install path as PvZ.
(() => {
  'use strict';
  const {element:E,t}=XP;
  const chunk=blob=>new Promise((resolve,reject)=>{const r=new FileReader();r.onload=()=>resolve(r.result.split(',')[1]);r.onerror=()=>reject(r.error);r.readAsDataURL(blob);});
  const codes={Escape:256,Enter:257,Tab:258,Backspace:259,Insert:260,Delete:261,ArrowRight:262,ArrowLeft:263,ArrowDown:264,ArrowUp:265,PageUp:266,PageDown:267,Home:268,End:269,Shift:340,Control:341,Alt:342,' ':32};
  XP.launchMinecraft=(pkg,read)=>{
    const id='ape-'+pkg.id,session=crypto.randomUUID(),root=E('div','mc-window'),canvas=E('canvas','ape-frame mc-screen');
    canvas.width=960;canvas.height=540;canvas.tabIndex=0;
    const overlay=E('div','mc-overlay'),card=E('div','mc-card'),heading=E('h2','',pkg.name),message=E('p','',t('准备 Minecraft','Prepare Minecraft'));
    const name=E('input','xp-input'),memory=E('select','xp-input'),start=E('button','xp-button',t('启动游戏','Launch game'));
    const saved=XP.getSetting('minecraftOptions',{});name.value=saved.username||'Player';name.maxLength=16;name.autocomplete='off';
    const playerLabel=E('label','',t('本地玩家名','Local player'));playerLabel.append(name);
    const memoryLabel=E('label','',t('游戏内存','Game memory'));memoryLabel.append(memory);
    for(const n of [768,1024,1536,2048,3072]){const option=E('option','',n+' MB');option.value=n;memory.append(option);}memory.value=String(saved.memory||1536);
    const note=E('small','',t('GPU 直接使用 Mesa KGSL；也可选择 Zink + Turnip。Android GPU 使用系统 GLES，并配套设置 OpenGL 3.3 与 GLSL 330 版本覆盖；GPU 兼容也使用这组变量。自动模式失败时尝试 Zink。WASD 移动，拖动视角，左键破坏，右键放置。','GPU uses Mesa KGSL directly, with Zink + Turnip also available. Android GPU uses system GLES with paired OpenGL 3.3 / GLSL 330 overrides; compatibility mode uses the same overrides. Auto retries with Zink on failure. WASD moves, drag to look, left click breaks, right click places.'));
    const log=E('pre','mc-log');log.hidden=true;
    card.append(heading,message,playerLabel,memoryLabel,start,note,log);overlay.append(card);root.append(canvas,overlay);
    const bar=E('div','ape-title-actions'),full=E('button','ape-title-button','⛶'),keyboard=E('button','ape-title-button','⌨'),logs=E('button','ape-title-button','≡'),settings=E('button','ape-title-button mc-settings',t('显示设置','Display settings'));
    const renderer=E('select','mc-renderer'),quality=E('select','mc-renderer mc-quality'),info=E('span','mc-render-info'),fps=E('span','mc-fps');
    fps.title=t('游戏渲染帧率','Game render frame rate');
    renderer.setAttribute('aria-label',t('渲染方式','Renderer'));
    for(const [value,label] of [['auto',t('自动 GPU','Auto GPU')],['android','Mesa KGSL'],['zink','Zink + Turnip'],['gles-system',t('Android GPU（系统 GLES）','Android GPU (system GLES)')],['zink-system',t('Bionic Zink + 系统 Vulkan','Bionic Zink + system Vulkan')],['zink-custom',t('Bionic Zink + 自定义驱动','Bionic Zink + custom driver')],['android-compat',t('GPU 兼容（实验）','GPU compatibility (experimental)')],['software',t('CPU 兼容','CPU compatibility')]]){const option=E('option','',label);option.value=value;renderer.append(option);}
    renderer.value=['auto','android','zink','android-compat','software','gles-system','zink-system','zink-custom'].includes(saved.renderer)?saved.renderer:'auto';
    quality.setAttribute('aria-label',t('画面分辨率','Resolution'));
    for(const [value,label] of [['100',t('原生清晰','Native pixels')],['75','75%'],['50','50%']]){const option=E('option','',label);option.value=value;quality.append(option);}
    quality.value=[50,75,100].includes(saved.resolution)?String(saved.resolution):'100';
    const rendererLabel=E('label','',t('渲染方式','Renderer')),qualityLabel=E('label','',t('画面分辨率','Resolution'));
    const display=E('select','xp-input'),readback=E('select','xp-input');
    for(const [value,label] of [['native',t('原生纹理显示','Native texture display')],['web',t('Canvas 兼容显示','Canvas compatibility display')]]){const o=E('option','',label);o.value=value;display.append(o);}display.value=saved.display==='web'?'web':'native';
    for(const [value,label] of [['async',t('自动优化读回','Auto optimized readback')],['sync',t('同步兼容读回','Sync compatibility readback')]]){const o=E('option','',label);o.value=value;readback.append(o);}readback.value=saved.readback==='sync'?'sync':'async';
    display.setAttribute('aria-label',t('显示方式','Presentation'));readback.setAttribute('aria-label',t('帧读回','Frame readback'));
    const capture=E('select','xp-input');capture.setAttribute('aria-label',t('画面传输帧率','Frame transfer rate'));
    for(const [value,label] of [[-1,t('跟随屏幕刷新率','Match screen refresh rate')],[30,'30 FPS'],[0,t('每帧传输（对比测试）','Every frame (comparison)')]]){const o=E('option','',label);o.value=value;capture.append(o);}
    capture.value=[-1,0,30].includes(saved.captureFps)?String(saved.captureFps):'-1';
    rendererLabel.append(renderer);qualityLabel.append(quality);start.before(rendererLabel,qualityLabel,display,readback);
    readback.after(capture);
    const runtimeButton=E('button','xp-button',t('ARM64 运行环境','ARM64 Runtime'));runtimeButton.onclick=()=>XP.openArm64Runtime();card.append(runtimeButton);
    const driverPath=E('small','mc-driver-path');rendererLabel.after(driverPath);
    const driverButton=E('button','xp-button mc-drivers',t('安装 / 管理 GPU 驱动','Install / manage GPU drivers'));rendererLabel.after(driverButton);
    let chosenDriverName='',chosenDriverLoader='';
    driverButton.onclick=()=>XP.openGpuDrivers(driver=>{renderer.value=driver?.loader==='system'?'gles-system':'zink-custom';saveOptions();chosenDriverName=driver?.name||'';chosenDriverLoader=driver?.loader||'adrenotools';updateDriverPath();message.textContent=t('已选择 Vulkan 驱动，下次启动生效。','Vulkan driver selected for the next launch.');});
    info.setAttribute('aria-live','polite');info.title=t('实际渲染驱动','Actual rendering driver');
    full.title=t('全屏','Fullscreen');keyboard.title=t('输入文字','Type text');logs.title=t('启动日志','Launch log');
    for(const b of [keyboard,full,logs]){b.type='button';b.setAttribute('aria-label',b.title);}bar.append(info,fps,settings,keyboard,full,logs);
    for(const type of ['pointerdown','dblclick','contextmenu'])bar.addEventListener(type,e=>e.stopPropagation());
    let nativeMode=false,layoutSeq=0,layoutTimer;
    let closed=false,playing=false,last='0',timer,archive,useBridge=false,launching=false,startedAt=0,statusAt=0,lastStatus={},pointer=null,panelOpen=false,fellBack=false,gpuFailureLog='';
    const held=new Set();let ctx;
    const request=(action,fields={})=>XP.browserRequest('apeMinecraft',{session,action,...fields});
    const post=(op,x=0,y=0)=>{if(!closed&&playing)XP.browserPost('apeMinecraft',{session,action:'input',op,x,y});};
    const win=XP.openWindow({id,title:pkg.name,icon:pkg.icon,width:860,height:660,minWidth:340,minHeight:280,windowClass:'ape-window',content:root,titlebarContent:bar,
      windowMenuItems:()=>[{label:settings.textContent,action:()=>settings.click()},{label:full.title,action:()=>full.click()},{label:keyboard.title,action:()=>keyboard.click()},{label:logs.title,action:()=>logs.click()}]});
    full.onclick=()=>win.setDesktopFullscreen(!win.desktopFullscreen);
    keyboard.onclick=()=>XP.dialog({title:keyboard.title,input:'',buttons:[{label:t('输入','Type'),onClick:text=>win.pvzInput({action:'text',text})},{label:t('取消','Cancel')}]});
    const logText=()=>[gpuFailureLog,lastStatus.log,lastStatus.gpuLog].filter(Boolean).join(String.fromCharCode(10));
    logs.onclick=()=>{panelOpen=!panelOpen;overlay.hidden=playing&&!panelOpen;log.hidden=!panelOpen;copyLog.hidden=!panelOpen;log.textContent=logText()||t('暂时没有日志','No log yet');};
    settings.onclick=()=>{panelOpen=!panelOpen;overlay.hidden=playing&&!panelOpen;log.hidden=true;copyLog.hidden=true;};
    const saveOptions=()=>XP.saveSetting('minecraftOptions',{username:name.value,memory:Number(memory.value),renderer:renderer.value,resolution:Number(quality.value),display:display.value,readback:readback.value,captureFps:Number(capture.value)});
    function updateDriverPath(driverName=chosenDriverName){
      const paths={android:'OpenGL → Mesa Freedreno → KGSL',auto:'OpenGL → Mesa Freedreno → KGSL',
        'android-compat':'OpenGL → Mesa Freedreno → KGSL (GL 3.3 / GLSL 330)',zink:'OpenGL → Zink → Turnip Vulkan → KGSL',
        'gles-system':t('OpenGL → VirGL → 手机系统 EGL / GLES','OpenGL → VirGL → phone system EGL / GLES'),
        'zink-system':t('OpenGL → VirGL → Bionic Zink → 手机系统 Vulkan','OpenGL → VirGL → Bionic Zink → phone system Vulkan'),
        'zink-custom':'OpenGL → VirGL → Bionic Zink → '+(chosenDriverLoader==='wrapper'?'Wrapper ICD → Android Vulkan · ':chosenDriverLoader==='adrenotools'?'libadrenotools → ':'Vulkan → ')+(driverName||t('所选驱动（支持 Wrapper）','selected driver (Wrapper supported)')),software:'OpenGL → llvmpipe (CPU)'};
      driverPath.textContent=paths[renderer.value]||'';
    }
    renderer.onchange=()=>{saveOptions();updateDriverPath();};
    display.onchange=readback.onchange=capture.onchange=saveOptions;quality.onchange=()=>{saveOptions();resizeFrame();};updateDriverPath();
    const copyLog=E('button','xp-button mc-copy-log',t('复制完整诊断','Copy full diagnostics'));copyLog.hidden=true;
    card.append(copyLog);
    copyLog.onclick=async()=>{try{const value=await request('diagnostics');const text=JSON.stringify(value,null,2);await navigator.clipboard.writeText(text);copyLog.textContent=t('已复制诊断','Diagnostics copied');}catch{log.hidden=false;log.textContent=logText();}};
    win.pvzInput=event=>{
      if(event.action==='text'||event.command==='paste') {for(const ch of String(event.text||'').slice(0,256))post(9,ch.codePointAt(0));return true;}
      const key=event.key||'',code=codes[key]||(key.length===1?key.toUpperCase().charCodeAt(0):/^F(?:[1-9]|1[0-2])$/.test(key)?289+Number(key.slice(1)):0);
      if(!code)return false;
      const up=event.type==='up'||event.type==='keyup';
      if(up)held.delete(code);else held.add(code);
      post(up?7:6,code,(event.shiftKey?1:0)|(event.ctrlKey?2:0)|(event.altKey?4:0));
      if(!up&&key.length===1&&!event.ctrlKey&&!event.altKey)post(9,key.codePointAt(0));
      return true;
    };
    const release=()=>{post(11);held.clear();pointer=null;};
    canvas.onkeydown=canvas.onkeyup=event=>{if(win.pvzInput(event)){event.preventDefault();event.stopPropagation();}};
    canvas.onblur=release;canvas.oncontextmenu=e=>e.preventDefault();
    const imageRect=()=>{const r=canvas.getBoundingClientRect(),scale=Math.min(r.width/canvas.width,r.height/canvas.height),width=canvas.width*scale,height=canvas.height*scale;return {left:r.left+(r.width-width)/2,top:r.top+(r.height-height)/2,width,height};};
    const point=e=>{const r=imageRect();return [Math.max(0,Math.min(canvas.width-1,Math.round((e.clientX-r.left)*canvas.width/r.width))),Math.max(0,Math.min(canvas.height-1,Math.round((e.clientY-r.top)*canvas.height/r.height)))];};
    canvas.onpointerdown=e=>{
      if(!playing||pointer)return;e.preventDefault();win.focus();canvas.focus({preventScroll:true});
      if(e.isTrusted)canvas.setPointerCapture(e.pointerId);
      pointer={id:e.pointerId,x:e.clientX,y:e.clientY,startX:e.clientX,startY:e.clientY,touch:e.pointerType==='touch',button:e.button===2?4:2,moved:false,gesture:'',scroll:0};
      if(!lastStatus.locked)post(1,...point(e));if(!pointer.touch)post(pointer.button);
    };
    canvas.onpointermove=e=>{
      if(pointer?.id===e.pointerId){
        const r=imageRect(),dx=e.clientX-pointer.x,dy=e.clientY-pointer.y,totalX=e.clientX-pointer.startX,totalY=e.clientY-pointer.startY;
        if(Math.abs(totalX)+Math.abs(totalY)>6)pointer.moved=true;
        if(lastStatus.locked)post(1,Math.round(dx*canvas.width/r.width),Math.round(dy*canvas.height/r.height));
        else if(pointer.touch){
          if(!pointer.gesture&&pointer.moved){pointer.gesture=Math.abs(totalY)>Math.abs(totalX)*1.2?'scroll':'drag';if(pointer.gesture==='drag'){post(1,...point({clientX:pointer.startX,clientY:pointer.startY}));post(2);}}
          post(1,...point(e));
          if(pointer.gesture==='scroll'){pointer.scroll+=dy;const steps=Math.trunc(pointer.scroll/12);if(steps){post(10,0,steps);pointer.scroll-=steps*12;}}
        }else post(1,...point(e));
        pointer.x=e.clientX;pointer.y=e.clientY;
      }
      else if(e.pointerType!=='touch'&&!lastStatus.locked)post(1,...point(e));
    };
    canvas.onpointerup=e=>{if(pointer?.id!==e.pointerId)return;if(pointer.touch){if(pointer.gesture==='drag')post(3);else if(!pointer.moved){post(2);post(3);}}else post(pointer.button+1);pointer=null;};
    // Capture loss also follows a normal pointerup. It only ends this pointer's
    // mouse gesture; the floating gamepad may still own held keyboard keys.
    canvas.onpointercancel=canvas.onlostpointercapture=e=>{
      if(pointer?.id!==e.pointerId)return;
      if(!pointer.touch)post(pointer.button+1);
      else if(pointer.gesture==='drag')post(3);
      pointer=null;
    };
    canvas.onwheel=e=>{e.preventDefault();e.stopPropagation();if(!lastStatus.locked)post(1,...point(e));if(e.deltaY||e.deltaX)post(10,e.deltaX?-Math.sign(e.deltaX):0,e.deltaY?-Math.sign(e.deltaY):0);};
    for(const type of ['touchstart','touchmove','touchend','touchcancel'])canvas.addEventListener(type,e=>e.stopPropagation(),{passive:true});
    function fail(error){
      if(closed)return;release();playing=false;launching=false;start.disabled=false;overlay.hidden=false;
      message.textContent=({minecraft_arm64_required:t('需要 ARM64 设备','ARM64 device required'),minecraft_wrong_package:t('APE 与运行组件不匹配，请使用配套版本。','Install the matching APE and Winoid version.'),minecraft_storage:t('空间不足，首次启动建议预留 4 GB。','Not enough space. Keep 4 GB free for the first launch.'),unsupported:t('请先安装支持 Minecraft 的 Winoid。','Install the Minecraft-compatible Winoid first.')})[error.code]||error.message;
      if(error.code?.startsWith('linux_'))message.textContent=t('Linux ARM64 环境准备失败，详细错误见下方诊断。','Linux ARM64 preparation failed. See the actual error below.');
      clearTimeout(timer);renderer.disabled=false;
      if(error.code==='minecraft_gpu_zink_unavailable')message.textContent=t('Zink + Turnip 未能创建并绘制 OpenGL 3.3。请复制完整诊断，查看具体驱动错误。','Zink + Turnip could not create and render OpenGL 3.3. Copy full diagnostics for the driver error.');
      if(error.code==='gpu_driver_not_installed')message.textContent=t('点击“安装 / 管理 GPU 驱动”，安装兼容的 Android ARM64 Vulkan 驱动包（ZIP / TZST）。','Click Install / manage GPU drivers to install a compatible Android ARM64 Vulkan driver package (ZIP / TZST).');
      if(error.code==='minecraft_gpu_zink_unavailable'&&renderer.value.startsWith('zink-'))message.textContent=t('Bionic Zink 未能创建并绘制 OpenGL 3.3。请复制完整诊断，查看 Vulkan 驱动错误。','Bionic Zink could not create and render OpenGL 3.3. Copy full diagnostics for the Vulkan driver error.');
      if(error.code==='minecraft_gpu_pipeline_failed')message.textContent=t('Vulkan 驱动未能编译游戏图形管线。请复制完整诊断中的管线错误。','The Vulkan driver failed to compile a game graphics pipeline. Copy full diagnostics for the pipeline error.');
      if(error.code==='minecraft_gpu_unavailable')message.textContent=t('Mesa KGSL 驱动初始化失败。请查看诊断，也可选择 Zink + Turnip 后重试。','Mesa KGSL initialization failed. Check diagnostics or try Zink + Turnip.');
      if(error.code==='minecraft_gpu_gles_unavailable')message.textContent=t('手机系统 GLES 未通过游戏侧 OpenGL 3.3 绘制验证，请查看诊断中的真实能力及错误。','Phone system GLES failed the game OpenGL 3.3 draw test. See diagnostics for actual capabilities and errors.');
      if(error.code==='minecraft_context_mismatch')message.textContent=t('当前驱动路径未能创建游戏要求的桌面 OpenGL 3.3 上下文（EGL_BAD_MATCH 0x3009）。请查看诊断，尝试 GPU 兼容或 Zink + Turnip。','This driver path could not create the desktop OpenGL 3.3 context required by the game (EGL_BAD_MATCH 0x3009). Check diagnostics and try GPU compatibility or Zink + Turnip.');
      log.hidden=false;copyLog.hidden=false;log.textContent=error.runtime?JSON.stringify(error.runtime,null,2):logText()||error.message;
      request('diagnostics').then(value=>{if(!closed&&!playing&&!launching)log.textContent=[logText(),JSON.stringify(value,null,2)].filter(Boolean).join(String.fromCharCode(10));}).catch(()=>{});
    }
    async function frame(){
      if(closed||!playing)return;
      const frameStarted=performance.now();
      try{
        if(performance.now()-statusAt>(nativeMode?250:1500)){lastStatus=await request('status');statusAt=performance.now();const nearEnd=log.scrollTop+log.clientHeight>=log.scrollHeight-24;log.textContent=logText();if(nearEnd)log.scrollTop=log.scrollHeight;info.textContent=(fellBack?t('已切换 Zink','Switched to Zink'):lastStatus.mode==='android-compat'?t('GPU 兼容（实验）','GPU compatibility (experimental)'):lastStatus.mode==='android'?'Mesa KGSL':lastStatus.mode==='zink'?'Zink + Vulkan':lastStatus.mode==='gles-system'?'Android GPU · GLES':lastStatus.mode==='zink-system'?'Bionic Zink · system Vulkan':lastStatus.mode==='zink-custom'?'Bionic Zink · custom Vulkan':lastStatus.mode==='software'?'CPU':'');info.title=[info.textContent,lastStatus.renderer,canvas.width+'×'+canvas.height].filter(Boolean).join(' · ');root.dataset.renderer=lastStatus.mode||'';if(lastStatus.ended)throw Object.assign(Error(t('游戏已退出，退出码 ','Game exited, code ')+(lastStatus.code??'?')),{code:lastStatus.error});}
        if(nativeMode){
          if(lastStatus.displayMetrics?.issue)throw Error(lastStatus.displayMetrics.issue);
          if(lastStatus.frames>0){last=String(lastStatus.frames);if(lastStatus.frameWidth&&lastStatus.frameHeight){if(canvas.width!==lastStatus.frameWidth)canvas.width=lastStatus.frameWidth;if(canvas.height!==lastStatus.frameHeight)canvas.height=lastStatus.frameHeight;}if(!panelOpen)overlay.hidden=true;}
          else if(performance.now()-startedAt>180000)throw Error(t('等待首帧超时，请查看日志。','First frame timed out. Check the log.'));
        }else if(!win.minimized&&!document.hidden){
          let bytes,sequence,width=canvas.width,height=canvas.height;
          if(!useBridge){try{const r=await fetch('ape-minecraft/frame?id='+session+'&last='+last,{cache:'no-store',headers:{'X-Winoid-APE':'1'}});if(!r.ok)throw Error();const data=await r.arrayBuffer();if(data.byteLength){width=Number(r.headers.get('X-Width'))||640;height=Number(r.headers.get('X-Height'))||480;if(width<640||width>2560||height<360||height>1600||data.byteLength!==width*height*4)throw Error();bytes=new Uint8ClampedArray(data);sequence=r.headers.get('X-Sequence');}}catch{useBridge=true;}}
          if(useBridge){let offset=0,p;do{p=await request('frame',{last,offset});if(p.ended){lastStatus=p;throw Object.assign(Error(t('游戏已退出','Game exited')),{code:p.error});}if(!p.data)break;width=p.width||640;height=p.height||480;bytes??=new Uint8ClampedArray(width*height*4);const raw=atob(p.data);if(!raw.length||offset+raw.length>bytes.length)throw Error('Invalid frame');for(let i=0;i<raw.length;i++)bytes[offset++]=raw.charCodeAt(i);sequence=String(p.sequence);}while(p.more);if(bytes&&offset!==bytes.length)throw Error('Incomplete frame');}
          if(bytes){if(canvas.width!==width||canvas.height!==height){canvas.width=width;canvas.height=height;}ctx??=canvas.getContext('2d',{alpha:false});ctx.imageSmoothingEnabled=false;ctx.putImageData(new ImageData(bytes,width,height),0,0);last=sequence||'0';if(!panelOpen)overlay.hidden=true;}
          else if(last==='0'&&performance.now()-startedAt>180000)throw Error(t('等待首帧超时，请查看日志。','First frame timed out. Check the log.'));
        }else release();
        fps.textContent=Number.isFinite(lastStatus.fps)?lastStatus.fps.toFixed(1)+' FPS'+(nativeMode&&Number.isFinite(lastStatus.displayMetrics?.fps)?' / '+lastStatus.displayMetrics.fps.toFixed(1)+' '+t('显示','display'):''):'';
        fps.title=JSON.stringify({render:lastStatus.fps,transfer:lastStatus.transferFps,display:lastStatus.displayMetrics,readback:lastStatus.frameMetrics});
        timer=setTimeout(frame,win.minimized||document.hidden?500:nativeMode?100:Math.max(0,16-(performance.now()-frameStarted)));
      }catch(error){
        const canRetry=!fellBack&&last==='0'&&!(lastStatus.frames>0)&&lastStatus.code!==0&&performance.now()-startedAt<180000;
        if(renderer.value==='auto'&&canRetry){
          gpuFailureLog=logText();playing=false;launching=false;
          fellBack=true;launch('zink');
        }else fail(error);
      }
    }
    async function launch(force){
      if(launching||closed)return;
      if(!/^[A-Za-z0-9_]{1,16}$/.test(name.value)){message.textContent=t('玩家名使用 1–16 位英文字母、数字或下划线。','Use 1–16 letters, numbers or underscores.');return;}
      clearTimeout(timer);launching=true;playing=false;start.disabled=true;renderer.disabled=true;log.hidden=true;panelOpen=false;last='0';lastStatus={};overlay.hidden=false;
      saveOptions();
      try{
        if(!XP.nativeAvailable)throw Object.assign(Error(),{code:'unsupported'});
        if(!await XP.prepareArm64Runtime(s=>{message.textContent=XP.arm64PreparationText(s);},()=>closed))return;
        archive??=(await read()).resources?.['minecraft.zip'];
        if(!(archive instanceof Blob))throw Error(t('缺少游戏资源包','Missing game archive'));
        message.textContent=t('检查运行组件…','Checking runtime…');const result=await request('prepare',{size:archive.size});if(closed||result.cancelled)return;
        if(!result.cached)for(let offset=0;offset<archive.size;offset+=512*1024){message.textContent=t('首次准备 ','Preparing ')+Math.floor(offset/archive.size*100)+'%';const data=await chunk(archive.slice(offset,offset+512*1024));if(closed)return;const reply=await request('chunk',{offset,data});if(closed||reply.cancelled)return;}
        message.textContent=t('校验、解压并启动 Java…','Verifying, extracting and starting Java…');
        const reply=await request('start',{username:name.value,memory:Number(memory.value),renderer:force||(renderer.value==='auto'?'android':renderer.value),nativeDisplay:display.value==='native',readback:readback.value,captureFps:Number(capture.value),...resolution()});if(closed||reply.cancelled)return;
        nativeMode=reply.display==='native-texture';
        playing=true;launching=false;start.disabled=false;renderer.disabled=false;startedAt=performance.now();statusAt=-Infinity;message.textContent=t('正在加载 Minecraft，首次加载可能需要几分钟…','Loading Minecraft. The first launch may take several minutes…');resizeFrame();frame();
      }catch(error){if(renderer.value==='auto'&&!fellBack&&(error.code==='minecraft_gpu_unavailable'||error.code==='minecraft_launch_failed')){fellBack=true;launching=false;return launch('zink');}fail(error);}
    }
    start.onclick=()=>{fellBack=false;gpuFailureLog='';launch();};
    let resizeTimer;
    function resolution(){const r=root.getBoundingClientRect(),ratio=(window.devicePixelRatio||1)*Number(quality.value)/100;const scale=Math.min(ratio,2560/Math.max(1,r.width),1600/Math.max(1,r.height));return {width:Math.max(640,Math.round(r.width*scale/2)*2),height:Math.max(360,Math.round(r.height*scale/2)*2)};}
    function resizeFrame(){if(!playing||closed)return;const {width,height}=resolution();post(12,width,height);}
    const resizeObserver=new ResizeObserver(()=>{clearTimeout(resizeTimer);resizeTimer=setTimeout(resizeFrame,200);});resizeObserver.observe(root);
    function layout(){
      if(closed||!nativeMode)return;
      const r=canvas.getBoundingClientRect(),own=win.el,z=Number(getComputedStyle(own).zIndex)||0,occluders=[];
      const shown=n=>n?.isConnected&&!n.hidden&&!n.closest('[hidden]')&&getComputedStyle(n).display!=='none'&&getComputedStyle(n).visibility!=='hidden';
      const nodes=[...document.querySelectorAll('.xp-window')].filter(n=>n!==own&&shown(n)&&(Number(getComputedStyle(n).zIndex)||0)>=z);
      nodes.push(overlay,own.querySelector('.xp-titlebar'),...document.querySelectorAll('#start-menu,#programs-menu,#context-menu,#tray-popup,#notification,#taskbar,.xp-popup'));
      for(const node of nodes){if(!shown(node))continue;const q=node.getBoundingClientRect(),x=Math.max(q.left,r.left),y=Math.max(q.top,r.top),right=Math.min(q.right,r.right),bottom=Math.min(q.bottom,r.bottom);if(right>x&&bottom>y)occluders.push({x,y,width:right-x,height:bottom-y});if(occluders.length===64)break;}
      XP.browserPost('apeMinecraftLayout',{session,seq:++layoutSeq,viewport:{width:innerWidth,height:innerHeight},rect:{x:r.x,y:r.y,width:r.width,height:r.height},occluders,visible:playing&&!document.hidden&&!win.minimized&&shown(own)&&!document.querySelector('.xp-window[aria-modal="true"]')});
    }
    layoutTimer=setInterval(layout,150);
    const visibility=()=>{if(document.hidden)release();layout();};document.addEventListener('visibilitychange',visibility);
    function close(e){if(e.detail.id!==id)return;release();closed=true;clearTimeout(timer);clearTimeout(resizeTimer);clearInterval(layoutTimer);resizeObserver.disconnect();XP.browserPost('apeMinecraft',{session,action:'stop'});document.removeEventListener('visibilitychange',visibility);document.removeEventListener('xp:windowclosed',close);}
    document.addEventListener('xp:windowclosed',close);
    return win;
  };
})();
