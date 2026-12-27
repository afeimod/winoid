/* Persistent user backgrounds store only native opaque asset IDs, never base64/path data. */
(() => {
  'use strict';
  const XP=window.XP,E=XP.element,t=XP.t,screen=document.getElementById('screen');
  const tr=(zh,en)=>t(zh,en),request=(action,fields={})=>XP.browserRequest('desktopMedia',{action,...fields});
  let video=null,loadedId=null,loadedUrl=null,applyGeneration=0;
  const setting=()=>XP.getSetting('customWallpaper',null);
  function removeVideo(){if(!video)return;video.pause();video.removeAttribute('src');video.load();video.remove();video=null;}
  async function apply(){const generation=++applyGeneration;const cfg=setting();if(XP.getSetting('wallpaper','bliss')!=='custom'||!cfg?.assetId){removeVideo();loadedId=null;loadedUrl=null;return;}
    try{let url=loadedId===cfg.assetId?loadedUrl:null;if(!url){const value=await request('openBackground',{assetId:cfg.assetId});url=new URL(value.url,location.href);if(url.origin!==location.origin||!url.pathname.startsWith('/__media/'))throw new Error('invalid_background_url');url=url.href;}if(generation!==applyGeneration)return;loadedId=cfg.assetId;loadedUrl=url;
      if(String(cfg.mime||'').startsWith('video/')){if(!video){video=document.createElement('video');video.className='xp-custom-wallpaper-video';video.muted=true;video.loop=true;video.autoplay=true;video.playsInline=true;video.setAttribute('aria-hidden','true');video.tabIndex=-1;screen.insertBefore(video,screen.firstChild);}if(video.src!==url)video.src=url;video.play().catch(()=>{});screen.style.backgroundImage='none';}
      else{removeVideo();screen.style.backgroundImage='url("'+url.replace(/["\\\\]/g,'')+'")';screen.style.backgroundPosition='center center';screen.style.backgroundSize='cover';screen.style.backgroundRepeat='no-repeat';}
    }catch(err){removeVideo();loadedId=null;loadedUrl=null;console.warn('XP background unavailable',err);}
  }
  function renderProperties(panel,draft){
    const section=E('section','app-custom-wallpaper'),title=E('h3','',tr('自定义图片 / 视频背景','Custom Picture / Video Background')),note=E('p','app-setting-note',tr('选择已授权手机存储中的图片或视频。只保存应用私有媒体副本的标识，不会把媒体数据写进桌面设置。','Choose a picture or video from authorized phone storage. Only a private media asset ID is stored in settings; media bytes are kept outside desktop settings.'));
    const selected=E('div','app-background-selection'),actions=E('div','app-background-actions'),choose=E('button','xp-button',tr('浏览图片和视频…','Browse Pictures and Videos…')),clear=E('button','xp-button',tr('使用内置背景','Use Built-in Background'));
    choose.type=clear.type='button';
    const label=()=>{const item=draft.stagedBackground;if(item)selected.textContent=item.entry.name+' · '+(item.entry.mime||'');else if(draft.customWallpaper?.assetId)selected.textContent=(draft.customWallpaper.name||tr('自定义背景','Custom background'))+' · '+draft.customWallpaper.mime;else selected.textContent=tr('未选择自定义背景。','No custom background selected.');};
    choose.onclick=async()=>{try{if(!XP.image?.chooseStorage)throw new Error(tr('图片浏览器尚未就绪。','The picture browser is unavailable.'));const result=await XP.image.chooseStorage({allowVideo:true});if(!result)return;draft.stagedBackground=result;draft.wallpaper='custom';label();}catch(err){XP.dialog({title:tr('自定义背景','Custom Background'),message:String(err.message||err),icon:'warning'});}};
    clear.onclick=()=>{draft.stagedBackground=null;draft.customWallpaper=null;draft.wallpaper=draft.theme==='win12'?'win12':'bliss';label();};
    actions.append(choose,clear);section.append(title,note,selected,actions);panel.append(section);label();return section;
  }
  async function commit(draft){
    const old=setting();let next=null;
    if(draft.wallpaper==='custom'){
      if(draft.stagedBackground){const {session,entry}=draft.stagedBackground,result=await request('importBackground',{session,id:entry.id});if(!result?.assetId||!result?.url)throw new Error(tr('背景媒体未能保存。','Could not store the background media.'));next={assetId:String(result.assetId),mime:String(result.mime||entry.mime||''),name:String(result.name||entry.name||'').slice(0,180),size:Number(result.size)||0};}
      else next=draft.customWallpaper||old;
      if(!next?.assetId)throw new Error(tr('请先选择图片或视频。','Choose a picture or video first.'));
    }
    try{XP.saveSetting('customWallpaper',next);if(old?.assetId&&old.assetId!==next?.assetId)request('removeBackground',{assetId:old.assetId}).catch(()=>{});draft.customWallpaper=next;draft.stagedBackground=null;return next;}
    catch(err){if(next?.assetId&&next.assetId!==old?.assetId)request('removeBackground',{assetId:next.assetId}).catch(()=>{});throw err;}
  }
  XP.background={renderProperties,commit,apply,open:()=>XP.launch('display',{tab:'desktop'})};
  const baseApply=XP.applySettings;
  XP.applySettings=function(){const result=baseApply?.();apply();return result;};
  if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',apply,{once:true});else apply();
})();
