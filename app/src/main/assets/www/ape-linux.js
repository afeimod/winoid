/* Linux launch declarations are handled by the trusted desktop, never package HTML. */
(() => {
  'use strict';
  const {element:E,t}=XP;
  XP.validateLinuxLauncher=value=>{
    if(!value||value.type!=='linux-arm64'||value.resource!=='linux.zip'||
        typeof value.entry!=='string'||!value.entry||value.entry.length>1024||/[\\\0]/.test(value.entry)||
        value.entry.split('/').some(p=>!p||p==='.'||p==='..')||
        !/^[a-f0-9]{64}$/.test(value.sha256)||
        ![value.size,value.unpackedSize].every(n=>Number.isSafeInteger(n)&&n>0)||
        !['x11','terminal'].includes(value.display)||
        !['android','android-compat','zink','software'].includes(value.renderer)||
        !Array.isArray(value.args)||value.args.length>128||
        value.args.some(s=>typeof s!=='string'||s.length>2048||s.includes('\0'))||
        value.args.reduce((n,s)=>n+s.length,0)>8192)throw Error(t('Linux 启动清单无效。','Invalid Linux launcher manifest.'));
    return value;
  };
  const encode=blob=>new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(reader.result.split(',')[1]);reader.onerror=()=>reject(reader.error);reader.readAsDataURL(blob);});
  XP.launchLinuxApe=(pkg,read)=>{
    const root=E('div','linux-ape-window'),summary=E('p','',t('此应用使用共享 Linux ARM64 环境。','This app uses the shared Linux ARM64 environment.'));
    const state=E('p'),log=E('pre','linux-ape-log'),bar=E('div','arm64-actions');state.setAttribute('role','status');
    const start=E('button','xp-button',t('启动应用','Launch app')),stop=E('button','xp-button',t('停止','Stop'));
    const display=E('button','xp-button',t('打开 X11 显示','Open X11 display')),copy=E('button','xp-button',t('复制诊断','Copy diagnostics'));
    const renderer=E('select','xp-input');renderer.setAttribute('aria-label',t('渲染方式','Renderer'));
    for(const [value,label] of [['android','Mesa KGSL'],['zink','Zink + Turnip'],['android-compat',t('GPU 兼容（实验）','GPU compatibility (experimental)')],['software',t('CPU 兼容','CPU compatibility')]]){const option=E('option','',label);option.value=value;renderer.append(option);}
    renderer.value=pkg.launcher.renderer;stop.disabled=true;display.hidden=pkg.launcher.display!=='x11';
    bar.append(renderer,start,stop,display,copy);root.append(summary,bar,state,log);
    let session='',closed=false,timer,busy=false,last={};
    const request=(action,fields={})=>XP.browserRequest('apeLinux',{session,action,...fields});
    const win=XP.openWindow({id:'ape-'+pkg.id,title:pkg.name,icon:pkg.icon,width:760,height:530,minWidth:340,minHeight:280,windowClass:'ape-window',content:root});
    function paint(result){
      last=result;log.textContent=[result.log,result.gpuLog].filter(Boolean).join('\n');
      const driver=result.gpuRenderer|| (result.renderer==='software'?'CPU':t('等待 GPU 客户端连接','Waiting for a GPU client'));
      state.textContent=[result.distribution||'Linux ARM64',driver,result.ended?t('已退出，状态码 ','Exited, code ')+(result.code??'?'):t('正在运行','Running')].join(' · ');
      stop.disabled=!!result.ended;start.disabled=!result.ended;renderer.disabled=!result.ended;
    }
    async function poll(){
      if(closed)return;
      try{const result=await request('status');if(closed)return;paint(result);if(!result.ended)timer=setTimeout(poll,1000);}
      catch(error){if(!closed){state.textContent=error.message;start.disabled=false;renderer.disabled=false;}}
    }
    start.onclick=async()=>{
      if(busy||closed)return;busy=true;start.disabled=true;renderer.disabled=true;clearTimeout(timer);session=crypto.randomUUID();
      try{
        if(!XP.nativeAvailable)throw Error(t('请在 Android 版 Winoid 中启动 Linux 应用。','Launch Linux apps in Winoid for Android.'));
        if(!await XP.prepareArm64Runtime(s=>{state.textContent=XP.arm64PreparationText(s);},()=>closed))return;
        const payload=await read();if(closed)return;
        XP.validateLinuxLauncher(payload.launcher);
        const archive=payload.resources?.['linux.zip'];
        if(!(archive instanceof Blob)||archive.size!==payload.launcher.size)throw Error(t('Linux 资源不完整。','Incomplete Linux resources.'));
        state.textContent=t('正在准备 Linux 应用…','Preparing Linux app…');
        const prepared=await request('prepare',{appId:pkg.id,launcher:{...payload.launcher,renderer:renderer.value}});
        if(closed)return;
        if(!prepared.cached)for(let offset=0;offset<archive.size;offset+=524288){
          await request('chunk',{offset,data:await encode(archive.slice(offset,offset+524288))});
          if(closed)return;state.textContent=t('正在准备资源 ','Preparing resources ')+Math.round(Math.min(offset+524288,archive.size)*100/archive.size)+'%';
        }
        state.textContent=t('正在启动 Ubuntu ARM64 环境…','Starting Ubuntu ARM64…');
        const result=await request('start');if(closed){await request('stop');return;}paint(result);timer=setTimeout(poll,1000);
      }catch(error){if(!closed){state.textContent=error.code||error.message;start.disabled=false;stop.disabled=true;renderer.disabled=false;}}
      finally{busy=false;}
    };
    stop.onclick=async()=>{clearTimeout(timer);try{paint(await request('stop'));}catch(error){state.textContent=error.message;}};
    display.onclick=()=>XP.launch('x11');
    copy.onclick=async()=>{try{const result=session?await request('diagnostics'):last;await navigator.clipboard.writeText(JSON.stringify(result,null,2));copy.textContent=t('已复制','Copied');}catch(error){state.textContent=error.message;}};
    const close=win.close;win.close=function(...args){closed=true;clearTimeout(timer);if(session)XP.browserPost('apeLinux',{action:'stop',session});return close.apply(this,args);};
    return win;
  };
})();
