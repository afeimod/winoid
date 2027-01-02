/* Linux launch declarations are handled by the trusted desktop, never package HTML. */
(() => {
  'use strict';
  const {element:E,t}=XP;
  const bridgedModes=['auto','gles-system','zink-system','zink-custom'];
  XP.validateLinuxLauncher=value=>{
    if(!value||value.type!=='linux-arm64'||value.resource!=='linux.zip'||
        typeof value.entry!=='string'||!value.entry||value.entry.length>1024||/[\\\0]/.test(value.entry)||
        value.entry.split('/').some(p=>!p||p==='.'||p==='..')||
        !/^[a-f0-9]{64}$/.test(value.sha256)||
        ![value.size,value.unpackedSize].every(n=>Number.isSafeInteger(n)&&n>0)||
        !['x11','terminal'].includes(value.display)||
        (value.libc!==undefined&&!['glibc','bionic'].includes(value.libc))||
        (value.libc==='bionic'&&value.display!=='x11')||
        (value.gpuTransport!==undefined&&(!['direct','virpipe'].includes(value.gpuTransport)||(value.libc!=='bionic'&&value.presentation!=='x11-or-native')))||
        (value.resize!==undefined&&(value.resize!=='scale'||!value.presentation))||
        (value.presentation!==undefined&&!(value.presentation==='native-texture'&&value.display==='terminal')&&!(value.presentation==='x11-or-native'&&value.display==='x11'))||
        (bridgedModes.includes(value.renderer)?value.libc!=='bionic'&&value.presentation===undefined:!['android','android-compat','zink','software'].includes(value.renderer))||
        !Array.isArray(value.args)||value.args.length>128||
        value.args.some(s=>typeof s!=='string'||s.length>2048||s.includes('\0'))||
        value.args.reduce((n,s)=>n+s.length,0)>8192)throw Error(t('Linux 启动清单无效。','Invalid Linux launcher manifest.'));
    return value;
  };
  const encode=blob=>new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(reader.result.split(',')[1]);reader.onerror=()=>reject(reader.error);reader.readAsDataURL(blob);});
  // The desktop owns focus, clipping and input. Pixels stay in the shared
  // frame slots and Android's TextureView, outside the WebView bridge.
  function textureView(win,root,bar,send,geometry,adaptive){
    const screen=E('div','linux-texture'),keyboard=E('button','xp-button',t('输入文字','Type text'));
    const enter=E('button','xp-button',t('回车','Enter')),back=E('button','xp-button',t('退格','Backspace'));
    screen.tabIndex=0;screen.hidden=true;screen.setAttribute('aria-label',win.el.getAttribute('aria-label'));
    root.append(screen);bar.prepend(keyboard,enter,back);
    let seq=0,interval,pointer,gesture,lastTap,frame,move,width=0,height=0,fixedResolution=false;
    const info=E('span','linux-frame-info'),quality=E('select','xp-input linux-quality');
    quality.setAttribute('aria-label',t('画面分辨率','Resolution'));
    for(const n of [100,75,50])quality.add(new Option(n===100?t('跟随窗口','Fit window'):n+'%',n));
    if(adaptive)bar.append(quality);
    bar.append(info);
    const buttons=[keyboard,enter,back,info,quality];
    let requested='',candidate='';
    function resolution(r){
      if(!r.width||!r.height)return {width:1024,height:720};
      const ratio=(devicePixelRatio||1)*Number(quality.value)/100;
      const scale=Math.min(2560/r.width,1600/r.height,Math.max(640/r.width,360/r.height,ratio));
      return {width:Math.max(640,Math.round(r.width*scale)),height:Math.max(360,Math.round(r.height*scale))};
    }
    const post=line=>{if(!screen.hidden)send(line+'\n');};
    function layout(){
      const r=screen.getBoundingClientRect(),own=win.el,z=Number(getComputedStyle(own).zIndex)||0,occluders=[];
      const shown=el=>el.isConnected&&!el.closest('[hidden]')&&getComputedStyle(el).visibility!=='hidden'&&el.getClientRects().length;
      for(const el of document.querySelectorAll('.xp-window,#start-menu,#programs-menu,#context-menu,#tray-popup,#notification,#taskbar,.xp-popup')){
        if(el===own||!shown(el)||(el.classList.contains('xp-window')&&(Number(getComputedStyle(el).zIndex)||0)<z))continue;
        const q=el.getBoundingClientRect(),x=Math.max(q.left,r.left),y=Math.max(q.top,r.top),right=Math.min(q.right,r.right),bottom=Math.min(q.bottom,r.bottom);
        if(right>x&&bottom>y)occluders.push({x,y,width:right-x,height:bottom-y});
        if(occluders.length===64)break;
      }
      if(adaptive&&!fixedResolution&&r.width&&r.height&&!win.minimized&&!document.hidden){
        const size=resolution(r),next=size.width+' '+size.height;
        // Wait for two equal samples so a drag or open animation only commits once.
        if(candidate===next&&requested!==next){
          requested=next;post('R '+next);
          width=size.width;height=size.height;
        }
        candidate=next;
      }
      geometry({seq:++seq,viewport:{width:innerWidth,height:innerHeight},rect:{x:r.x,y:r.y,width:r.width,height:r.height},occluders,
        visible:!screen.hidden&&!document.hidden&&!win.minimized&&!!shown(screen)&&!document.querySelector('.xp-window[aria-modal="true"]')});
    }
    function point(e){
      const r=screen.getBoundingClientRect(),scale=Math.min(r.width/width,r.height/height);
      const x=Math.floor((e.clientX-r.left-r.width/2)/scale+width/2),y=Math.floor((e.clientY-r.top-r.height/2)/scale+height/2);
      if(x>=0&&x<width&&y>=0&&y<height)return {x,y};
    }
    const motion=p=>'M '+p.x+' '+p.y;
    const buttonsFor=key=>'B '+key+' 1\nB '+key+' 0';
    const moved=(a,b)=>Math.hypot(a.clientX-b.clientX,a.clientY-b.clientY)>10;
    const contact=e=>({clientX:e.clientX,clientY:e.clientY});
    function clearMove(){cancelAnimationFrame(frame);frame=0;move=null;}
    function click(e,p,key){
      clearMove();
      const now=performance.now();
      // Wine's double-click rectangle is only a few guest pixels wide. Snap a
      // nearby second tap to the first even when the frame is scaled down.
      if(key===1&&lastTap&&now-lastTap.time<450&&!moved(e,lastTap)){
        p=lastTap.point;lastTap=null;
      }else lastTap=key===1?{...contact(e),point:p,time:now}:null;
      post(motion(p)+'\n'+buttonsFor(key));
    }
    screen.oncontextmenu=e=>e.preventDefault();
    screen.onpointerdown=e=>{
      const p=point(e);if(pointer||(!p&&!gesture))return;
      e.preventDefault();screen.focus({preventScroll:true});
      if(e.isTrusted)screen.setPointerCapture(e.pointerId);
      if(e.pointerType==='touch'){
        clearMove();
        if(!gesture)gesture={point:p,start:contact(e),time:performance.now(),contacts:new Map(),count:0,scrollY:e.clientY,moved:false,cancelled:false};
        gesture.contacts.set(e.pointerId,contact(e));
        if(++gesture.count>2||!p)gesture.cancelled=true;
        if(gesture.count>1)lastTap=null;
        return;
      }
      if(gesture)return;
      lastTap=null;clearMove();
      const key=e.button===2?3:e.button===1?2:1;
      pointer={id:e.pointerId,key};
      post(motion(p)+'\nB '+key+' 1');
    };
    function scroll(p,up){lastTap=null;clearMove();post(motion(p)+'\n'+buttonsFor(up?4:5));}
    screen.onwheel=e=>{e.preventDefault();const p=point(e);if(p&&e.deltaY)scroll(p,e.deltaY<0);};
    screen.addEventListener('xp:desktop-pointer',e=>{
      if(e.detail.type!=='click')return;
      const event={clientX:e.detail.x,clientY:e.detail.y},p=point(event);
      if(p){screen.focus({preventScroll:true});click(event,p,e.detail.button===2?3:1);}
    });
    screen.onpointermove=e=>{
      if(e.pointerType==='touch'){
        const start=gesture?.contacts.get(e.pointerId);
        if(!start)return;
        if(moved(e,start)){gesture.moved=true;lastTap=null;}
        if(gesture.count===1&&Math.abs(e.clientY-gesture.scrollY)>18){
          scroll(gesture.point,e.clientY>gesture.scrollY);gesture.scrollY=e.clientY;
        }
        return;
      }
      if(gesture||(pointer&&pointer.id!==e.pointerId))return;
      move=point(e);
      if(!frame)frame=requestAnimationFrame(()=>{frame=0;if(move)post(motion(move));move=null;});
    };
    screen.onpointerup=screen.onpointercancel=screen.onlostpointercapture=e=>{
      const start=gesture?.contacts.get(e.pointerId);
      if(start){
        const g=gesture;
        if(e.type!=='pointerup'||moved(e,start)||!point(e))g.cancelled=true;
        g.contacts.delete(e.pointerId);
        if(g.cancelled)lastTap=null;
        if(g.contacts.size)return;
        gesture=null;
        if(!g.cancelled&&!g.moved&&performance.now()-g.time<600)click(g.start,g.point,g.count===2?3:1);
        else lastTap=null;
        return;
      }
      if(pointer?.id!==e.pointerId)return;
      const p=e.type==='pointerup'&&(point(e)||move);
      clearMove();post((p?motion(p)+'\n':'')+'B '+pointer.key+' 0');pointer=null;
    };
    const keys={Enter:65293,Backspace:65288,Escape:65307,Tab:65289,Delete:65535,ArrowLeft:65361,ArrowUp:65362,ArrowRight:65363,ArrowDown:65364,Home:65360,End:65367,PageUp:65365,PageDown:65366};
    screen.onkeydown=e=>{
      if(e.isComposing)return;
      const sym=keys[e.key]||(e.key.length===1?e.key.toLowerCase().codePointAt(0):0);
      if(!sym)return;
      e.preventDefault();e.stopPropagation();
      if(sym>127&&!keys[e.key])post('T '+e.key);
      else post('K '+sym+' '+((e.shiftKey?1:0)|(e.ctrlKey?2:0)|(e.altKey?4:0)));
    };
    keyboard.onclick=()=>{
      const dialog=XP.dialog({title:keyboard.textContent,input:'',message:t('先点选应用中的输入框，再在这里输入文字。','Select a field in the app first.'),buttons:[
        {label:t('输入','Type'),onClick:value=>{if(value)post('T '+value.replace(/[\r\n]/g,' '));screen.focus();}},
        {label:t('取消','Cancel')}]});
      dialog.input.maxLength=1000;
    };
    enter.onclick=()=>{post('K 65293 0');screen.focus();};back.onclick=()=>{post('K 65288 0');screen.focus();};
    for(const b of buttons)b.hidden=true;
    return {
      resolution(){
        const r=root.getBoundingClientRect(),style=getComputedStyle(root);
        const size=resolution({width:r.width-2*parseFloat(style.paddingLeft),
          height:Math.max(1,r.height-bar.getBoundingClientRect().height-2*parseFloat(style.paddingTop)-parseFloat(style.rowGap))});
        if(!adaptive){size.width=Math.min(size.width,1600);size.height=Math.min(size.height,1200);}
        requested=size.width+' '+size.height;candidate='';
        return size;
      },
      show(result){
        width=result.frameWidth;height=result.frameHeight;
        fixedResolution=!!result.fixedResolution;quality.disabled=fixedResolution;
        const mode=result.renderer==='software'?'CPU':result.gpuReady?'GPU':(result.chromiumFeatures||result.wineGL==='failed')?t('GPU 未启用','GPU inactive'):t('检测中','Checking');
        info.textContent=mode+' · '+width+'×'+height;
        info.title=[result.gpuProcess,result.wineVulkan,result.vulkanDevice,result.gpuBackend,result.driver?.loader,result.driver?.name,result.gpuRenderer,...Object.entries(result.chromiumFeatures||{}).map(([k,v])=>k+' = '+v)].filter(Boolean).join('\n')||mode;
        if(!screen.hidden)return;
        screen.hidden=false;for(const b of buttons)b.hidden=false;
        layout();interval=setInterval(layout,150);screen.focus({preventScroll:true});
      },
      hide(){
        clearInterval(interval);clearMove();
        if(pointer)post('B '+pointer.key+' 0');
        pointer=gesture=lastTap=null;screen.hidden=true;
        for(const b of buttons)b.hidden=true;
      }
    };
  }
  XP.launchLinuxApe=(pkg,read)=>{
    const bionic=pkg.launcher.libc==='bionic';
    const root=E('div','linux-ape-window'),summary=E('p','',bionic?t('此应用使用 Android Bionic ARM64EC 环境。','This app uses Android Bionic ARM64EC.'):t('此应用使用共享 Linux ARM64 环境。','This app uses the shared Linux ARM64 environment.'));
    const state=E('p'),log=E('pre','linux-ape-log'),bar=E('div','arm64-actions');state.setAttribute('role','status');
    const start=E('button','xp-button',t('启动应用','Launch app')),stop=E('button','xp-button',t('停止','Stop'));
    const display=E('button','xp-button',t('打开 X11 显示','Open X11 display')),copy=E('button','xp-button',t('复制诊断','Copy diagnostics'));
    const renderer=E('select','xp-input');renderer.setAttribute('aria-label',t('渲染方式','Renderer'));
    const displayChoice=pkg.launcher.presentation==='x11-or-native',nativeOnly=pkg.launcher.presentation==='native-texture';
    const adaptive=bionic||displayChoice||bridgedModes.includes(pkg.launcher.renderer);
    const direct=bionic||pkg.launcher.gpuTransport!==undefined;
    const backend=E('select','xp-input');backend.setAttribute('aria-label',t('OpenGL 传输','OpenGL transport'));
    const gpuModes=adaptive?[
      ['auto',t('自动 GPU','Auto GPU')],
      ...((displayChoice||bionic)?[['android','Mesa Freedreno · KGSL'],['zink','Mesa Zink + Turnip']]:[]),
      ['gles-system',t('Android 原生驱动 · GLES（VirGL）','Android GPU · GLES')],
      ['zink-system',t('Zink + 系统 Vulkan','Zink + system Vulkan')],
      ['zink-custom',t('Zink + 自定义驱动（Wrapper / AdrenoTools）','Zink + custom driver (Wrapper / AdrenoTools)')],
      ...((displayChoice||bionic)?[['android-compat',t('GPU 兼容（实验）','GPU compatibility (experimental)')]]:[])
    ]:[['android','Mesa KGSL'],['zink','Zink + Turnip'],['android-compat',t('GPU 兼容（实验）','GPU compatibility (experimental)')]];
    const modes=gpuModes;
    if(direct)for(const [value,label] of [['direct',t('直连','Direct')],['virpipe','VirGL']])backend.add(new Option(label,value));
    modes.push(['software',t('CPU 兼容','CPU compatibility')]);
    for(const [value,label] of modes){const option=E('option','',label);option.value=value;renderer.append(option);}
    renderer.value=pkg.launcher.renderer;stop.disabled=true;display.hidden=pkg.launcher.display!=='x11';
    const drivers=E('button','xp-button',t('管理 GPU 驱动','GPU drivers'));
    const progress=E('div','linux-wine-progress'),progressBar=E('progress'),progressText=E('span');
    progress.hidden=true;progressBar.setAttribute('aria-label',t('Wine 初始化进度','Wine initialization progress'));
    progressText.setAttribute('role','status');progress.append(progressBar,progressText);
    bar.append(renderer);if(direct)bar.append(backend);bar.append(start,stop,display,copy);root.append(summary,bar,state,progress,log);
    if(adaptive){
      const key='linuxRenderer.'+pkg.id,saved=XP.getSetting(key,'');
      if(modes.some(([mode])=>mode===saved))renderer.value=saved;
      if(direct){
        const oldBridge=saved==='virgl',oldBackend=XP.getSetting(key+'.virgl','auto');
        if(oldBridge&&gpuModes.some(([mode])=>mode===oldBackend))renderer.value=oldBackend;
        backend.value=XP.getSetting(key+'.transport',oldBridge?'virpipe':pkg.launcher.gpuTransport||'direct');
        if(!backend.value)backend.value='direct';
        if(bionic&&renderer.value==='gles-system')backend.value='virpipe';
        backend.onchange=()=>{
          if(bionic&&backend.value==='direct'&&renderer.value==='gles-system'){
            renderer.value='zink-system';XP.saveSetting(key,renderer.value);
          }
          XP.saveSetting(key+'.transport',backend.value);configureDisplay();
        };
      }
      renderer.onchange=()=>{
        XP.saveSetting(key,renderer.value);
        if(bionic&&renderer.value==='gles-system'){backend.value='virpipe';XP.saveSetting(key+'.transport',backend.value);}
        configureDisplay();
      };
      drivers.onclick=()=>XP.openGpuDrivers(driver=>{
        if(closed||renderer.disabled)return;
        renderer.value=driver.loader==='system'?(bionic&&backend.value==='direct'?'zink-system':'gles-system'):'zink-custom';
        renderer.onchange();state.textContent=[driver.loader,driver.name].filter(Boolean).join(' · ');
      });
      bar.append(drivers);
    }
    let session='',closed=false,timer,busy=false,last={},stage='',stageTime=0;
    const stages={prepare:t('正在准备 Wine 运行资源','Preparing Wine runtime'),prefix:t('正在创建 Wine 前缀','Creating Wine prefix'),components:t('正在安装图形和转译组件','Installing graphics and translation components'),
      registry:t('正在配置注册表','Configuring registry'),fonts:t('正在安装字体','Installing fonts'),
      opengl:t('正在验证 Wine OpenGL','Verifying Wine OpenGL'),vulkan:t('正在验证 Wine Vulkan 呈现','Verifying Wine Vulkan presentation'),
      d3d:t('正在验证 Direct3D 像素回读','Verifying Direct3D pixel readback')};
    function updateProgress(){
      const working=!last.ended&&!!stages[stage];progress.hidden=!working;
      if(working)progressText.textContent=stages[stage]+' · '+Math.floor((performance.now()-stageTime)/1000)+t(' 秒',' s');
    }
    const request=(action,fields={})=>XP.browserRequest('apeLinux',{session,action,...fields});
    const presentation=E('select','xp-input');presentation.setAttribute('aria-label',t('显示方式','Display mode'));
    presentation.add(new Option(t('X11 显示','X11 display'),'x11'));
    presentation.add(new Option(t('原生显示','Native display'),'native'));
    const displayKey='linuxDisplay.'+pkg.id;
    presentation.value=XP.getSetting(displayKey,'x11')==='native'?'native':'x11';
    const isNative=()=>nativeOnly||(displayChoice&&presentation.value==='native');
    if(displayChoice)bar.prepend(presentation);
    const existing=XP.getWindow('ape-'+pkg.id);
    const win=XP.openWindow({id:'ape-'+pkg.id,title:pkg.name,icon:pkg.icon,width:760,height:530,minWidth:340,minHeight:280,windowClass:'ape-window',content:root});
    if(existing)return win;
    let wineResolution='',sizedResolution='',x11SizedResolution='',nativePlaying=false;
    function wineSize(){
      const match=/^([1-9][0-9]{2,3})x([1-9][0-9]{2,3})$/.exec(wineResolution);
      return match?{width:Number(match[1]),height:Number(match[2])}:null;
    }
    function sizeWineWindow(){
      const size=wineSize(),key=wineResolution+' '+isNative();
      if(!size||sizedResolution===key||closed)return;
      const style=getComputedStyle(root);
      win.setContentSize(size.width,size.height,{width:parseFloat(style.paddingLeft)+parseFloat(style.paddingRight),
        height:bar.offsetHeight+parseFloat(style.paddingTop)+parseFloat(style.paddingBottom)+parseFloat(style.rowGap)});
      sizedResolution=key;
    }
    const settingsReady=XP.nativeAvailable&&/wine|proton/i.test(pkg.id+' '+pkg.name)?
      request('wineSettingsGet').then(result=>{wineResolution=result.settings?.resolution||'';sizeWineWindow();}).catch(()=>{}):Promise.resolve();
    const progressTimer=setInterval(updateProgress,250);
    const texture=nativeOnly||displayChoice?textureView(win,root,bar,
      text=>XP.browserPost('apeLinux',{session,action:'input',text}),
      fields=>XP.browserPost('apeLinuxLayout',{session,...fields}),adaptive&&pkg.launcher.resize!=='scale'):null;
    function configureDisplay(){
      const native=isNative();
      root.classList.toggle('linux-native',native);
      display.hidden=native||pkg.launcher.display!=='x11';
      renderer.hidden=native&&!adaptive;
      backend.hidden=!direct||renderer.value==='software';
      if(direct)summary.textContent=(bionic?'Android Bionic ARM64EC · ':'')+t('驱动与 OpenGL 传输可分别选择。DXVK / VKD3D 直接使用 Vulkan ICD；可在 Wine 全局配置中单独设置。',
        'Choose the driver and OpenGL transport independently. DXVK / VKD3D use the Vulkan ICD selected in Wine global settings.');
      else if(displayChoice)summary.textContent=t('自动 GPU 依次尝试 Mesa Freedreno KGSL、Mesa Zink + Turnip、系统 GLES 和系统 Vulkan。',
        'Auto GPU tries Mesa Freedreno KGSL, Mesa Zink + Turnip, system GLES, then system Vulkan.');
      else if(native)summary.textContent=adaptive?t('自动 GPU 优先使用系统 GLES，驱动启动失败时尝试 Zink + 系统 Vulkan。','Auto GPU tries system GLES first, then Zink with system Vulkan if driver startup fails.'):t('原生纹理显示 · 首次启动可能较慢。','Native texture display · First launch may take a while.');
    }
    presentation.onchange=()=>{XP.saveSetting(displayKey,presentation.value);configureDisplay();};
    configureDisplay();
    function paint(result){
      last=result;log.textContent=[result.log,result.gpuLog,result.dxvkLog].filter(Boolean).join('\n');
      if(result.wineResolution&&result.wineResolution!==wineResolution){wineResolution=result.wineResolution;sizedResolution='';}
      if(result.wineStage!==stage){stage=result.wineStage||'';stageTime=performance.now();}
      updateProgress();
      const native=isNative();
      const driver=result.gpuReady===false&&!result.ended?(result.chromiumFeatures||result.wineGL==='failed'?
        t('GPU 加速未启用','GPU acceleration inactive'):t('正在验证 GPU 加速','Verifying GPU acceleration')):
        (result.gpuRenderer||(result.renderer==='software'?'CPU':t('等待 GPU 客户端连接','Waiting for a GPU client')));
      state.textContent=[result.distribution||'Linux ARM64',driver,result.ended?t('已退出，状态码 ','Exited, code ')+(result.code??'?'):t('正在运行','Running')].join(' · ');
      if(native){
        const playing=!result.ended&&result.frames>0&&!result.displayMetrics?.issue;
        if(playing!==nativePlaying){nativePlaying=playing;sizedResolution='';}
        summary.hidden=state.hidden=start.hidden=playing;
        log.hidden=playing&&progress.hidden;
        renderer.hidden=playing||!adaptive;backend.hidden=playing||!direct||renderer.value==='software';
        drivers.hidden=presentation.hidden=playing;
        if(playing)texture.show(result);
        else {
          texture.hide();
          if(!result.ended)state.textContent=[result.displayMetrics?.issue||t('正在等待应用画面…','Waiting for the first frame…'),driver].join(' · ');
        }
      }
      sizeWineWindow();
      if(!native&&!result.ended&&wineSize()&&x11SizedResolution!==wineResolution){
        XP.linux?.open('x11',wineSize());x11SizedResolution=wineResolution;
      }
      stop.disabled=!!result.ended;start.disabled=drivers.disabled=renderer.disabled=backend.disabled=presentation.disabled=!result.ended;
    }
    async function poll(){
      if(closed)return;
      try{const result=await request('status');if(closed)return;paint(result);if(!result.ended)timer=setTimeout(poll,isNative()&&!result.frames?300:1000);}
      catch(error){if(!closed){state.textContent=error.message;start.disabled=drivers.disabled=renderer.disabled=backend.disabled=presentation.disabled=false;}}
    }
    start.onclick=async()=>{
      if(busy||closed)return;busy=true;last={};stage=/wine|proton/i.test(pkg.id+' '+pkg.name)?'prepare':'';stageTime=performance.now();updateProgress();start.disabled=drivers.disabled=renderer.disabled=backend.disabled=presentation.disabled=true;clearTimeout(timer);session=crypto.randomUUID();
      try{
        if(!XP.nativeAvailable)throw Error(t('请在 Android 版 Winoid 中启动 Linux 应用。','Launch Linux apps in Winoid for Android.'));
        await settingsReady;
        sizedResolution='';x11SizedResolution='';sizeWineWindow();
        if(!isNative()&&pkg.launcher.display==='x11'){XP.linux?.open('x11',wineSize());x11SizedResolution=wineResolution;}
        if(!bionic&&!await XP.prepareArm64Runtime(s=>{state.textContent=XP.arm64PreparationText(s);},()=>closed)){if(!closed)start.disabled=drivers.disabled=renderer.disabled=backend.disabled=presentation.disabled=false;return;}
        const launcher=XP.validateLinuxLauncher(pkg.launcher);
        state.textContent=t('正在准备 Linux 应用…','Preparing Linux app…');
        const selection=direct?{gpuTransport:backend.value,renderer:renderer.value}:{renderer:renderer.value};
        const prepared=await request('prepare',{appId:pkg.id,launcher:{...launcher,...selection}, ...(displayChoice?{displayMode:presentation.value}:{})});
        if(closed)return;
        if(!prepared.cached){
          const payload=await read();if(closed)return;
          const archive=payload.resources?.['linux.zip'];
          if(!(archive instanceof Blob)||archive.size!==launcher.size||payload.launcher.sha256!==launcher.sha256)throw Error(t('Linux 资源不完整。','Incomplete Linux resources.'));
          const chunkSize=524288;
          let data=await encode(archive.slice(0,chunkSize));
          for(let offset=0;offset<archive.size&&!closed;offset+=chunkSize){
            const next=offset+chunkSize;
            const [reply,encoded]=await Promise.all([request('chunk',{offset,data}),
              next<archive.size?encode(archive.slice(next,next+chunkSize)):null]);
            if(closed||reply?.cancelled)return;
            data=encoded;
            state.textContent=t('正在准备资源 ','Preparing resources ')+Math.round(Math.min(next,archive.size)*100/archive.size)+'%';
          }
          if(closed)return;
        }
        state.textContent=bionic?t('正在启动 Android Bionic Wine…','Starting Android Bionic Wine…'):t('正在启动 Linux ARM64 环境…','Starting Linux ARM64…');
        const native=isNative();
        const result=await request('start',native?texture.resolution():{});if(closed){await request('stop');return;}paint(result);
        if(!result.ended)timer=setTimeout(poll,native?250:1000);
      }catch(error){if(!closed){
        const reason=error.code||error.message;
        state.textContent=reason==='linux_gpu_unavailable'?t('GPU 初始化失败，请切换驱动或选择 CPU 兼容。可复制诊断查看原因。','GPU initialization failed. Switch drivers or select CPU compatibility. Copy diagnostics for details.'):
          reason==='wine_bionic_android9'?t('Bionic Wine 需要 ARM64 设备和 Android 9 或更高版本。','Bionic Wine requires ARM64 and Android 9 or later.'):
          reason==='wine_bionic_package'?t('Bionic Wine 运行库校验失败，请重新安装 Bionic ARM64EC 包。','Bionic Wine runtime validation failed. Reinstall the Bionic ARM64EC package.'):
          reason==='wine_storage_permission'?t('请授予 Winoid 文件访问权限，以映射 Download 和 exagear。','Allow Winoid file access to map Download and exagear.'):reason;
        start.disabled=drivers.disabled=renderer.disabled=backend.disabled=presentation.disabled=false;stop.disabled=true;
      }}
      finally{busy=false;if(start.disabled===false){stage='';updateProgress();}}
    };
    stop.onclick=async()=>{clearTimeout(timer);try{paint(await request('stop'));}catch(error){state.textContent=error.message;}};
    display.onclick=()=>XP.linux?.open('x11',wineSize())||XP.launch('x11');
    copy.onclick=async()=>{try{const result=session?await request('diagnostics'):last;await navigator.clipboard.writeText(JSON.stringify(result,null,2));copy.textContent=t('已复制','Copied');}catch(error){state.textContent=error.message;}};
    function close(e){
      if(e.detail.id!==win.id)return;
      closed=true;clearTimeout(timer);clearInterval(progressTimer);texture?.hide();
      if(session)XP.browserPost('apeLinux',{action:'stop',session});
      document.removeEventListener('xp:windowclosed',close);
    }
    document.addEventListener('xp:windowclosed',close);
    return win;
  };
})();
