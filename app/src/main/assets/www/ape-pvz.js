// The trusted desktop renders a fixed 640x480 SDL surface. APE-supplied HTML never runs here.
(() => {
  'use strict';
  const {element:E,t}=XP;
  const readChunk=blob=>new Promise((resolve,reject)=>{
    const reader=new FileReader();
    reader.onload=()=>resolve(reader.result.split(',')[1]);
    reader.onerror=()=>reject(reader.error);
    reader.readAsDataURL(blob);
  });
  const keys={Enter:13,Backspace:8,Escape:27,Tab:9,Delete:127,ArrowRight:1073741903,ArrowLeft:1073741904,ArrowDown:1073741905,ArrowUp:1073741906};
  XP.launchPvz=(pkg,read)=>{
    const id='ape-'+pkg.id,session=crypto.randomUUID();
    const root=E('div','pvz-window'),canvas=E('canvas','ape-frame pvz-screen');
    const message=E('div','pvz-loading',t('准备游戏…','Preparing game…'));
    const saved=XP.getSetting('pvzOptions',{}),options={renderer:['auto','android','software'].includes(saved.renderer)?saved.renderer:'auto',speed:[1000,1500,2000,3000].includes(saved.speed)?saved.speed:1000,performance:saved.performance!==false};
    const save=()=>XP.saveSetting('pvzOptions',options);
    const renderSelect=E('select','pvz-select'),speedSelect=E('select','pvz-select'),info=E('span','pvz-info');
    for(const [value,label] of [['auto',t('自动 GPU','Auto GPU')],['android',t('Android GPU','Android GPU')],['software',t('CPU 兼容','CPU compatibility')]]){const o=E('option','',label);o.value=value;renderSelect.append(o);}
    for(const speed of [1000,1500,2000,3000]){const o=E('option','',(speed/1000)+'×');o.value=speed;speedSelect.append(o);}
    renderSelect.value=options.renderer;speedSelect.value=String(options.speed);
    renderSelect.title=t('渲染方式，切换后重新启动游戏','Renderer. Changing it restarts the game');
    speedSelect.title=t('游戏速度','Game speed');
    info.setAttribute('aria-live','off');
    const boost=E('button','xp-button',t('性能提示 开','Performance hints On'));
    const updateBoost=()=>{boost.textContent=options.performance?t('性能提示 开','Hints On'):t('性能提示 关','Hints Off');boost.setAttribute('aria-pressed',String(options.performance));};
    updateBoost();boost.title=t('Android 性能提示，重新启动后生效','Android performance hints. Applies on restart');
    boost.onclick=()=>{options.performance=!options.performance;save();updateBoost();};
    const bar=E('div','pvz-tools'),full=E('button','xp-button pvz-fullscreen','⛶'),keyboard=E('button','xp-button','⌨');
    const rendererControl=E('span','pvz-control pvz-renderer-control'),speedControl=E('span','pvz-control pvz-speed-control');
    rendererControl.append(renderSelect);speedControl.append(speedSelect);
    boost.classList.add('pvz-boost');
    bar.setAttribute('role','toolbar');bar.setAttribute('aria-label',t('游戏控制','Game controls'));
    for(const type of ['pointerdown','dblclick','contextmenu'])bar.addEventListener(type,event=>event.stopPropagation());
    full.title=t('切换全屏','Toggle fullscreen');keyboard.title=t('输入玩家名','Enter player name');
    bar.append(keyboard,full,rendererControl,speedControl,boost,info);root.append(canvas,message);
    canvas.width=640;canvas.height=480;canvas.tabIndex=0;
    const context=canvas.getContext('2d',{alpha:false});
    let closed=false,playing=false,last='0',timer,held,nativeMode=false,generation=0,archive,fellBack=false,layoutSeq=0,layoutTimer,statusAt=0;
    const request=(action,data)=>XP.browserRequest('apePvz',{session,action,...data});
    const post=(op,x,y=0)=>{if(playing&&!closed)XP.browserPost('apePvz',{action:'input',session,op,x,y});};
    const win=XP.openWindow({id,title:pkg.name,icon:pkg.icon,width:800,height:630,minWidth:320,minHeight:260,windowClass:'ape-window',content:root,titlebarContent:bar,
      windowMenuItems:()=>[
        {label:keyboard.title,action:()=>keyboard.click()},
        {label:win.desktopFullscreen?t('退出全屏','Exit full screen'):full.title,action:()=>full.click()},
        {separator:true},
        ...Array.from(renderSelect.options,option=>({label:t('渲染：','Renderer: ')+option.text,checked:options.renderer===option.value,action:()=>{renderSelect.value=option.value;renderSelect.onchange();}})),
        {separator:true},
        ...Array.from(speedSelect.options,option=>({label:t('速度：','Speed: ')+option.text,checked:String(options.speed)===option.value,action:()=>{speedSelect.value=option.value;speedSelect.onchange();}})),
        {separator:true},
        {label:boost.textContent,checked:options.performance,action:()=>boost.click()}
      ]});
    function close(event){
      if(event.detail.id!==id)return;
      document.removeEventListener('xp:windowclosed',close);
      closed=true;generation++;clearTimeout(timer);clearInterval(layoutTimer);XP.browserPost('apePvz',{action:'stop',session});
    }
    document.addEventListener('xp:windowclosed',close);
    speedSelect.onchange=()=>{
      options.speed=Number(speedSelect.value);save();
      if(playing)request('configure',{speed:options.speed}).then(showStats).catch(failure);
    };
    renderSelect.onchange=()=>{options.renderer=renderSelect.value;save();fellBack=false;restart().catch(failure);};
    full.onclick=()=>win.setDesktopFullscreen(!win.desktopFullscreen);
    keyboard.onclick=()=>XP.dialog({title:t('玩家名','Player name'),message:t('输入英文字母或数字','Enter letters or numbers'),input:'',
      buttons:[{label:t('输入','Type'),onClick:text=>win.pvzInput({action:'text',text})},{label:t('取消','Cancel')}]});
    win.pvzInput=event=>{
      if(event.action==='text'||event.command==='paste'){
        for(const ch of String(event.text||'').slice(0,32)){
          const code=ch.charCodeAt(0);
          if(code>=32&&code<=126){post(6,code);post(7,code);}
        }
        return true;
      }
      const key=event.key||'',code=keys[key]||(key.length===1?key.charCodeAt(0):0);
      if(!code||event.ctrlKey||event.altKey||event.metaKey)return false;
      post(event.type==='up'||event.type==='keyup'?7:6,code);return true;
    };
    canvas.onkeydown=canvas.onkeyup=event=>{
      if(win.pvzInput(event)){event.preventDefault();event.stopPropagation();}
    };
    for(const type of ['touchstart','touchmove','touchend','touchcancel'])canvas.addEventListener(type,e=>e.stopPropagation(),{passive:true});
    canvas.oncontextmenu=e=>e.preventDefault();
    function point(event){
      const r=canvas.getBoundingClientRect();
      return [Math.max(0,Math.min(639,Math.floor((event.clientX-r.left)*640/r.width))),
        Math.max(0,Math.min(479,Math.floor((event.clientY-r.top)*480/r.height)))];
    }
    canvas.onpointerdown=event=>{
      if(held||!playing)return;
      event.preventDefault();win.focus();canvas.focus({preventScroll:true});
      if(event.isTrusted)canvas.setPointerCapture(event.pointerId);
      held={id:event.pointerId,op:event.button===2?4:2};
      const xy=point(event);post(1,...xy);post(held.op,...xy);
    };
    canvas.onpointermove=event=>{if(!held||held.id===event.pointerId)post(1,...point(event));};
    canvas.onpointerup=canvas.onpointercancel=canvas.onlostpointercapture=event=>{
      if(held?.id!==event.pointerId)return;
      post(held.op+1,...point(event));held=null;
    };
    function failure(error){
      if(closed)return;
      playing=false;nativeMode=false;message.hidden=false;
      message.classList.add('pvz-failed');
      const explanations={pvz_wrong_package:t('安装包与本版 Winoid 不匹配，请使用配套 APE。','Install the matching APE package.'),
        pvz_arm64_required:t('此游戏需要 ARM64 设备。','ARM64 is required.'),pvz_storage:t('可用空间不足，请清理后重试。','Not enough space to unpack the game.'),
        pvz_gpu_unavailable:t('Android GPU 显示组件初始化失败，可切换 CPU 兼容模式重试。','Android GPU display initialization failed. Try CPU compatibility mode.'),
        pvz_launch_failed:t('启动失败，实际错误见下方诊断。','Launch failed. See the actual error below.')};
      message.textContent=explanations[error.code]||error.message;
      XP.browserPost('apePvz',{action:'stop',session});
      const turn=generation,details=E('pre','pvz-diagnostics'),retry=E('button','xp-button',t('重试','Retry')),settings=E('button','xp-button',t('显示设置','Display settings')),copy=E('button','xp-button',t('复制诊断','Copy diagnostics'));
      details.textContent=error.message;message.append(details,settings,retry,copy);
      retry.onclick=()=>restart().catch(failure);
      settings.onclick=event=>XP.showContextMenu(event.clientX,event.clientY,Array.from(renderSelect.options,option=>({label:option.text,checked:options.renderer===option.value,action:()=>{renderSelect.value=option.value;renderSelect.onchange();}})));
      request('diagnostics').then(value=>{if(!closed&&turn===generation&&!playing)details.textContent=JSON.stringify(value,null,2);}).catch(()=>{});
      copy.onclick=async()=>{try{await navigator.clipboard.writeText(details.textContent);copy.textContent=t('已复制','Copied');}catch{details.focus();}};
    }
    let useBridge=false,startedAt=0;
    function exitMessage(status){
      const {code,issue,frames}=status;
      if(!issue&&code===0&&frames>1)return t('游戏已退出。','Game closed.');
      const reasons={resources:t('无法读取游戏资源。','Could not read game resources.'),
        libraries:t('无法加载游戏依赖库。','Could not load game libraries.'),
        permission:t('系统拒绝访问游戏文件。','Game file access denied.'),
        graphics:t('图形初始化失败。','Graphics initialization failed.'),
        stream:t('游戏画面数据异常。','Invalid display stream.')};
      const reason=reasons[issue]||([159,-31].includes(code)?t('系统限制了运行库调用。','System call rejected.'):
        frames?t('游戏进程意外退出。','Game exited unexpectedly.'):t('游戏在首帧前退出。','Game exited before its first frame.'));
      return reason+' '+t('退出码 ','Exit code ')+(code??'?')+' · '+t('帧数 ','Frames ')+(frames||0);
    }
    async function bridgeFrame(){
      let offset=0,bytes,part;
      do {
        part=await request('frame',{last,offset});
        if(closed)return;
        if(part.cancelled)throw Error(t('游戏会话已关闭。','Game session closed.'));
        if(part.ended)throw Error(exitMessage(part));
        if(!part.data&&!offset)return;
        const raw=atob(part.data||'');
        bytes??=new Uint8ClampedArray(640*480*4);
        if(!raw.length||offset+raw.length>bytes.length)throw Error(t('游戏画面数据异常。','Invalid frame.'));
        for(let i=0;i<raw.length;i++)bytes[offset++]=raw.charCodeAt(i);
      }while(part.more);
      if(offset!==bytes.length)throw Error(t('游戏画面不完整。','Incomplete frame.'));
      return {bytes,sequence:String(part.sequence)};
    }
    async function readFrame(){
      if(!useBridge){
        try {
          const response=await fetch('ape-pvz/frame?id='+session+'&last='+last,{cache:'no-store',headers:{'X-Winoid-APE':'1'}});
          if(response.ok){
            const data=await response.arrayBuffer();
            if(!data.byteLength)return;
            if(data.byteLength===640*480*4)return {bytes:new Uint8ClampedArray(data),sequence:response.headers.get('X-Sequence')||'0'};
          }
        }catch{/* Retry through the trusted Android message channel. */}
        useBridge=true;
      }
      if(!closed)return bridgeFrame();
    }
    function showStats(status){
      const mode=status.mode==='android'?'Android GLES':status.mode==='software'?'CPU':'';
      if(!mode)return;
      const fps=Number(status.fps)||0,driver=String(status.renderer||'');
      info.textContent=mode+' · '+fps.toFixed(1)+' FPS · '+options.speed/1000+'×';
      info.title=driver+(status.performanceHint?' · Android ADPF':'')+(fellBack?' · '+t('原生 GPU 未能启动，已启用 CPU 兼容。','Native GPU failed to start. CPU compatibility is active.'):'');
      root.dataset.renderer=status.mode;
    }
    function geometry(){
      const rounded=node=>{const r=node.getBoundingClientRect();return {x:r.left,y:r.top,width:r.width,height:r.height};};
      const shown=node=>node?.isConnected&&!node.hidden&&!node.closest('[hidden]')&&getComputedStyle(node).display!=='none'&&getComputedStyle(node).visibility!=='hidden';
      const r=rounded(canvas),own=win.el,z=Number(getComputedStyle(own).zIndex)||0,occluders=[];
      const nodes=[...document.querySelectorAll('.xp-window')].filter(n=>n!==own&&shown(n)&&(Number(getComputedStyle(n).zIndex)||0)>=z);
      nodes.push(win.el.querySelector('.xp-titlebar'),message,...document.querySelectorAll('#start-menu,#programs-menu,#context-menu,#tray-popup,#notification,#taskbar,.xp-popup'));
      for(const node of nodes){if(!shown(node))continue;const q=rounded(node),x=Math.max(q.x,r.x),y=Math.max(q.y,r.y),right=Math.min(q.x+q.width,r.x+r.width),bottom=Math.min(q.y+q.height,r.y+r.height);if(right>x&&bottom>y)occluders.push({x,y,width:right-x,height:bottom-y});if(occluders.length===64)break;}
      return {session,seq:++layoutSeq,viewport:{width:innerWidth,height:innerHeight},rect:r,occluders,
        visible:!document.hidden&&!win.minimized&&shown(own)&&!document.querySelector('.xp-window[aria-modal="true"]'),
        trackpad:XP.getSetting('inputMode','direct')==='trackpad',cursor:XP.cursorState?.()||{visible:false}};
    }
    function layout(){if(nativeMode&&!closed)XP.browserPost('apePvzLayout',geometry());}
    layoutTimer=setInterval(layout,150);
    async function frame(turn){
      if(closed||turn!==generation)return;
      try {
        if(nativeMode){
          const status=await request('status');
          if(closed||turn!==generation)return;
          if(status.ended)throw Error(exitMessage(status));
          showStats(status);
          if(status.frames>0){message.hidden=true;playing=true;layout();}
          else if(performance.now()-startedAt>30000)throw Error(t('GPU 首帧超时。','No GPU frame received.'));
        }else if(!win.minimized&&!document.hidden){
          const next=await readFrame();
          if(closed||turn!==generation)return;
          if(next){
            context.putImageData(new ImageData(next.bytes,640,480),0,0);
            last=next.sequence;message.hidden=true;playing=true;
          }else if(!playing&&performance.now()-startedAt>30000){
            throw Error(t('等待游戏首帧超时（30 秒）。','No game frame received within 30 seconds.'));
          }
          if(performance.now()-statusAt>1000){statusAt=performance.now();request('status').then(s=>{if(turn===generation)showStats(s);}).catch(()=>{});}
        }else if(!playing)startedAt=performance.now();
        if(!closed&&turn===generation)timer=setTimeout(()=>frame(turn),nativeMode?250:win.minimized||document.hidden?500:16);
      }catch(error){
        if(turn!==generation||closed)return;
        if(nativeMode&&options.renderer==='auto'&&!fellBack){fellBack=true;restart('software').catch(failure);}
        else failure(error);
      }
    }
    async function restart(force){
      const turn=++generation;clearTimeout(timer);playing=false;nativeMode=false;last='0';useBridge=false;
      message.classList.remove('pvz-failed');
      message.hidden=false;message.textContent=t('准备游戏…','Preparing game…');
      if(!XP.nativeAvailable)throw Error(t('请使用 ARM64 版 Winoid 0.7.2 打开。','Open in Winoid 0.7.2 on Android ARM64.'));
      archive??=(await read()).resources?.['pvz.zip'];
      if(!(archive instanceof Blob))throw Error(t('缺少游戏运行包。','Missing game archive.'));
      const alive=()=>!closed&&turn===generation;
      if(!alive())return;
      const {cached,cancelled}=await request('prepare',{size:archive.size});
      if(!alive()||cancelled)return;
      if(!cached){
        const chunk=512*1024;
        for(let offset=0;offset<archive.size;offset+=chunk){
          message.textContent=t('首次准备游戏 ','Preparing game ')+Math.floor(100*offset/archive.size)+'%';
          const data=await readChunk(archive.slice(offset,offset+chunk));
          if(!alive()||(await request('chunk',{offset,data})).cancelled||!alive())return;
        }
      }
      message.textContent=t('启动游戏…','Starting…');
      const renderer=(force||options.renderer)==='software'?'software':'android';
      let started;
      try {started=await request('start',{renderer,speed:options.speed,performance:options.performance,layout:geometry()});}
      catch(error){if(renderer==='android'&&options.renderer==='auto'&&!fellBack&&alive()){fellBack=true;return restart('software');}throw error;}
      if(!alive()||started.cancelled)return;
      nativeMode=started.renderer==='android';
      if(nativeMode){root.dataset.renderer='android';layout();}
      startedAt=performance.now();statusAt=startedAt;frame(turn);
    }
    restart().catch(failure);
    return win;
  };
})();
