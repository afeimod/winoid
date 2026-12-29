/* Built-in ARM64 userspace management. Native code owns unpacking and diagnostics. */
(() => {
  'use strict';
  const {element:E,t}=XP;
  XP.openArm64Runtime=()=>{
    const previous=XP.getWindow('arm64-runtime');if(previous){previous.focus();return previous;}
    const root=E('div','arm64-panel'),description=E('p','',t('内置 ARM64 Linux 运行环境供游戏与终端共用。可在这里准备环境、运行自检，并查看 FEX 和 Wine 模块状态。','Games and the terminal share this embedded ARM64 Linux userspace. Prepare it, run diagnostics and inspect optional FEX and Wine modules here.'));
    const status=E('p'),output=E('pre'),actions=E('div','arm64-actions');status.setAttribute('role','status');
    const buttons=[];
    async function load(action){
      buttons.forEach(b=>b.disabled=true);status.textContent=t('正在处理…','Working…');
      try {
        if(!XP.nativeAvailable)throw Error(t('请在 Android 版 Winoid 中使用。','Open Winoid on Android.'));
        const s=await XP.browserRequest('arm64Runtime',{action});
        status.textContent=!s.supported?t('此设备不支持 ARM64。','ARM64 is unavailable.'):s.ready?t('ARM64 环境已就绪','ARM64 userspace is ready'):t('运行组件已内置，等待首次准备。','Runtime components are bundled and ready to unpack.');
        const installed=value=>value?t('已检测到','Detected'):t('未安装','Not installed');
        output.textContent=['ARM64 · glibc '+s.glibc,'X11 DISPLAY='+s.display,'FEX '+installed(s.fex),'Wine '+installed(s.wine),t('x86_64 根文件系统 ','x86_64 rootfs ')+installed(s.x86Rootfs),'',t('运行目录 ','Runtime ')+s.root,t('用户目录 ','Home ')+s.home,t('模块目录 ','Modules ')+s.modules,'',s.selfTest||'',s.selfTestPassed===false?t('自检失败，请保留输出。','Diagnostic failed. Keep this output.'):''].filter(Boolean).join('\n');
      }catch(error){status.textContent=error.message;}
      finally{buttons.forEach(b=>b.disabled=false);}
    }
    for(const [action,label] of [['prepare',t('准备环境','Prepare')],['selfTest',t('运行自检','Run diagnostics')],['state',t('刷新状态','Refresh')]]){
      const b=E('button','xp-button',label);b.onclick=()=>load(action);buttons.push(b);actions.append(b);
    }
    const terminal=E('button','xp-button',t('打开终端','Open terminal'));terminal.onclick=()=>XP.launch('terminal');actions.append(terminal);
    const usage=E('pre');usage.textContent='winoid-arm64 help\nwinoid-arm64 shell\nwinoid-arm64 run /absolute/program\nwinoid-arm64 fex --version\nwinoid-arm64 exe /absolute/program.exe';
    const note=E('p','',t('FEX、Wine 和 x86 根文件系统需另行安装兼容模块。EXE 的运行还取决于模块依赖、X11、音频及设备支持。','FEX, Wine and an x86 rootfs require compatible modules. EXE support also depends on their libraries, X11, audio and the device.'));
    root.append(description,actions,status,output,usage,note);
    const win=XP.openWindow({id:'arm64-runtime',title:t('ARM64 运行环境','ARM64 Runtime'),icon:'linux-terminal',width:700,height:540,minWidth:340,minHeight:280,content:root});
    load('state');return win;
  };
})();
