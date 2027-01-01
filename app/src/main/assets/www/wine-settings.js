(() => {
  'use strict';
  const {element:E,t}=XP;
  XP.openWineSettings=()=>{
    const root=E('div','wine-global-settings'),notice=E('p','',t('所有 Wine / Proton APE 共用此配置。停止 Wine 会话后保存，下次启动生效。','Shared by every Wine / Proton APE. Stop Wine sessions before saving; changes apply on the next launch.'));
    const form=E('form'),message=E('p','app-inline-error'),actions=E('div','xp-control-actions');
    const save=E('button','xp-button',t('保存','Save')),reset=E('button','xp-button',t('恢复默认','Restore defaults'));
    save.type='submit';save.disabled=true;reset.type='button';reset.disabled=true;
    actions.append(reset,save);form.append(actions);root.append(notice,form,message);
    XP.openWindow({id:'wine-global-settings',title:t('Wine 全局配置','Wine global settings'),icon:'settings',width:650,height:650,minWidth:340,minHeight:320,content:root});
    let catalog,settings;
    const request=(action,extra={})=>{
      if(!XP.nativeAvailable)throw Error(t('请在 Android APK 中配置 Wine。','Configure Wine in the Android APK.'));
      return XP.browserRequest('apeLinux',{action,...extra});
    };
    function field(group,label,key,options,object=settings){
      const row=E('label','wine-setting-row'),caption=E('span','',label);
      let input;
      if(options){input=E('select','xp-input');for(const option of options){const [value,text]=Array.isArray(option)?option:[option,option];input.add(new Option(text,value));}input.value=object[key];}
      else if(typeof object[key]==='boolean'){input=E('input');input.type='checkbox';input.checked=object[key];}
      else{input=E('input','xp-input');input.type='text';input.value=object[key];input.maxLength=1024;}
      input.name=key;input.setAttribute('aria-label',label);
      input.onchange=()=>{object[key]=input.type==='checkbox'?input.checked:input.value;};
      row.append(caption,input);group.append(row);return input;
    }
    function section(title,parent=form){const group=E('fieldset');group.append(E('legend','',title));parent.append(group);return group;}
    function render(){
      form.replaceChildren();
      if(catalog.components.dxvk.includes('dxvk-1.10.3')&&catalog.components.wowbox64.includes('wowbox64-0.4.2')){
        const compatibility=section(t('游戏兼容配置','Game compatibility'));
        const pal4=E('button','xp-button',t('仙剑奇侠传四兼容配置','PAL4 compatibility settings'));pal4.type='button';
        pal4.onclick=()=>{
          Object.assign(settings,{locale:'zh_CN.utf8',fonts:true,graphics:'dxvk',dxvk:'dxvk-1.10.3',
            translator:'wowbox64',wowbox64:'wowbox64-0.4.2',resolution:'1024x768'});
          for(const key of ['WINEESYNC','WINEFSYNC'])if(key in settings.environment)settings.environment[key]='0';
          render();message.textContent=t('已选择中文、DXVK 1.10.3 和 WowBox64。保存后重新启动 Wine / Proton。',
            'Selected Chinese, DXVK 1.10.3 and WowBox64. Save and restart Wine / Proton.');
        };
        compatibility.append(pal4);
      }
      const display=section(t('显示','Display'));
      const presets=['800x600','1024x768','1280x720','1280x800','1366x768','1600x900','1920x1080','2560x1440','2560x1600'];
      const resolution=settings.resolution||'auto',mode={resolutionMode:resolution==='auto'||presets.includes(resolution)?resolution:'custom'};
      const selector=field(display,t('分辨率','Resolution'),'resolutionMode',[
        ['auto',t('跟随窗口','Fit window')],...presets.map(value=>[value,value.replace('x',' × ')]),['custom',t('自定义','Custom')]
      ],mode);
      const custom=E('div','wine-resolution-custom'),dimensions=resolution.split('x');
      const width=E('input','xp-input'),height=E('input','xp-input');
      for(const [input,label,name,min,max,value] of [[width,t('宽度（像素）','Width (pixels)'),'resolutionWidth',640,2560,dimensions[0]],
        [height,t('高度（像素）','Height (pixels)'),'resolutionHeight',360,1600,dimensions[1]]]){
        input.type='number';input.name=name;input.min=min;input.max=max;input.step=1;input.required=true;input.value=Number(value)|| (input===width?1280:720);
        input.setAttribute('aria-label',label);const row=E('label','wine-setting-row');row.append(E('span','',label),input);custom.append(row);
      }
      const updateResolution=()=>{
        custom.hidden=mode.resolutionMode!=='custom';width.disabled=height.disabled=custom.hidden;
        settings.resolution=custom.hidden?mode.resolutionMode:width.value+'x'+height.value;
      };
      selector.addEventListener('change',updateResolution);width.oninput=height.oninput=updateResolution;updateResolution();
      display.append(custom,E('p','',t('同时应用于 X11 和 Android 原生显示。X11 画面随窗口拉伸铺满；保存后下次启动生效。自定义范围：宽 640–2560，高 360–1600。',
        'Applies to X11 and Android native display. X11 stretches to fill the window. Takes effect on the next launch. Custom size: width 640–2560, height 360–1600.')));
      const general=section(t('语言与字体','Language and fonts'));
      field(general,t('Wine 语言','Wine language'),'locale',catalog.locales);
      field(general,t('中文字体补丁','Chinese font patch'),'fonts');
      const graphics=section(t('Direct3D','Direct3D'));
      const backend=field(graphics,t('D3D 8–11 实现','D3D 8–11 backend'),'graphics',[['dxvk','DXVK'],['wined3d','WineD3D']]);
      const dxvk=field(graphics,t('DXVK 版本','DXVK version'),'dxvk',catalog.components.dxvk);
      const wined3d=field(graphics,t('WineD3D 版本','WineD3D version'),'wined3d',[['builtin',t('Wine 内置','Wine built-in')],...catalog.components.wined3d]);
      const update=()=>{dxvk.disabled=settings.graphics!=='dxvk';wined3d.disabled=settings.graphics!=='wined3d';};
      backend.addEventListener('change',update);update();
      field(graphics,t('D3D 12 · VKD3D 版本','D3D 12 · VKD3D version'),'vkd3d',[['builtin',t('Wine 内置','Wine built-in')],...catalog.components.vkd3d]);
      if('WINOID_WINE_VULKAN' in settings.environment){
        const vulkan=section('Vulkan');
        field(vulkan,t('Vulkan 驱动','Vulkan driver'),'WINOID_WINE_VULKAN',[
          ['renderer',t('跟随驱动选择','Follow driver selection')],['turnip','Mesa Turnip'],
          ['system',t('Android 系统 / 包内桥接','Android system / package bridge')],
          ['custom',t('已安装的自定义驱动','Installed custom driver')],['loader',t('Vulkan 加载器自动发现','Vulkan loader discovery')]
        ],settings.environment);
        field(vulkan,t('自定义 ICD 路径（可选）','Custom ICD path (optional)'),'WINOID_WINE_VULKAN_ICD',null,settings.environment);
        vulkan.append(E('p','',t('ICD 路径使用 Linux 环境内的路径。驱动须与 Wine 的 libc 匹配；glibc Wine 使用 Android Bionic 驱动时需要兼容桥。Vulkan 不依赖 VirGL。',
          'Use an ICD path inside the Linux environment. The driver must match Wine’s libc; glibc Wine needs a compatible bridge for Android Bionic drivers. Vulkan does not depend on VirGL.')));
      }
      const translation=section(t('CPU 转译','CPU translation'));
      const translator=field(translation,t('x86 转译器','x86 translator'),'translator',[['builtin',t('随 APE 提供的 FEX','APE bundled FEX')],['fexcore','FEXCore'],['wowbox64','WowBox64']]);
      const fex=field(translation,t('FEXCore 版本','FEXCore version'),'fexcore',catalog.components.fexcore);
      const box=field(translation,t('WowBox64 版本','WowBox64 version'),'wowbox64',catalog.components.wowbox64);
      const updateTranslator=()=>{fex.disabled=settings.translator==='builtin';box.disabled=settings.translator!=='wowbox64';};
      translator.addEventListener('change',updateTranslator);updateTranslator();
      translation.append(E('p','',t('ARM64EC 的 x64 转译保留 FEX；WowBox64 用于 32 位程序。','ARM64EC keeps FEX for x64; WowBox64 handles 32-bit programs.')));
      const advanced=E('details');advanced.append(E('summary','',t('Wine、图形与 Box64 性能参数','Wine, graphics and Box64 performance options')));form.append(advanced);
      const environment=section(t('启动环境','Launch environment'),advanced);
      for(const key of Object.keys(settings.environment).sort())if(!['WINOID_WINE_VULKAN','WINOID_WINE_VULKAN_ICD'].includes(key))field(environment,key,key,catalog.choices[key],settings.environment);
      form.append(actions);save.disabled=false;reset.disabled=false;
    }
    reset.onclick=()=>{settings={...catalog.defaults,environment:{...catalog.environment}};render();message.textContent=t('已恢复默认值，保存后生效。','Defaults restored. Save to apply.');};
    form.onsubmit=async event=>{
      event.preventDefault();save.disabled=true;reset.disabled=true;message.textContent='';
      for(const input of form.elements)if(input.name&&!input.disabled)input.dispatchEvent(new Event('change'));
      try{const result=await request('wineSettingsSave',{settings});settings=result.settings;render();message.textContent=t('已保存，所有 Wine APE 下次启动时应用。','Saved. Applies to every Wine APE on its next launch.');}
      catch(error){message.textContent=String(error.message||error).includes('wine_settings_running')?t('请先停止正在运行的 Wine 会话，再保存配置。','Stop running Wine sessions before saving.'):String(error.message||error);}
      finally{save.disabled=false;reset.disabled=false;}
    };
    Promise.resolve().then(()=>request('wineSettingsGet')).then(result=>{catalog=result.catalog;settings=result.settings;render();}).catch(error=>{message.textContent=String(error.message||error);});
  };
})();
