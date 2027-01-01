/* Desktop-owned form popups. Native controls retain their data/events, never their Android picker UI. */
(() => {
  'use strict';
  const XP = window.XP, E = XP.element, t = XP.t, screen = document.getElementById('screen');
  const selector = 'select,input[type=color],input[type=date],input[type=time],input[type=datetime-local],input[type=month],input[type=week]';
  const controls = new WeakMap();
  let popup = null, serial = 0;
  const button = (text, fn, cls = '') => { const b = E('button', 'xp-button ' + cls, text); b.type = 'button'; b.onclick = fn; return b; };
  function label(source) {
    return source.getAttribute('aria-label') || source.title || source.labels?.[0]?.querySelector('span')?.textContent || t('选择', 'Choose');
  }
  function commit(source, value) {
    if (!source.isConnected || source.disabled || source.readOnly) return;
    const old = source.value;
    source.value = value;
    if (source.value !== old) {
      source.dispatchEvent(new Event('input', {bubbles: true}));
      source.dispatchEvent(new Event('change', {bubbles: true}));
    }
    controls.get(source)?.sync();
  }
  function closePopup(restore = false) {
    if (!popup) return false;
    const old = popup; popup = null;
    old.list.remove(); old.proxy.setAttribute('aria-expanded', 'false'); old.proxy.removeAttribute('aria-activedescendant');
    if (restore && old.proxy.isConnected) old.proxy.focus({preventScroll: true});
    return true;
  }
  function openSelect(source, proxy) {
    if (source.disabled || !source.isConnected) return;
    if (popup?.source === source) { closePopup(true); return; }
    closePopup();
    const list = E('div', 'xp-popup xp-control-list'); list.id = 'xp-control-list-' + (++serial);
    list.setAttribute('role', 'listbox'); list.setAttribute('aria-label', label(source));
    proxy.setAttribute('aria-controls', list.id); proxy.setAttribute('aria-expanded', 'true');
    const choices = [], options = [...source.options];
    let lastGroup = null;
    for (const option of options) {
      if (option.hidden) continue;
      const group = option.parentElement?.tagName === 'OPTGROUP' ? option.parentElement : null;
      if (group && group !== lastGroup) { list.append(E('div', 'xp-control-group', group.label)); lastGroup = group; }
      const item = button(option.label, () => {
        if (!source.isConnected || source.disabled || option.disabled || group?.disabled || !source.contains(option)) { closePopup(); return; }
        if (source.multiple) {
          option.selected = !option.selected;
          source.dispatchEvent(new Event('input', {bubbles:true})); source.dispatchEvent(new Event('change', {bubbles:true}));
          controls.get(source)?.sync(); closePopup(); openSelect(source, proxy);
        } else { commit(source, option.value); closePopup(true); }
      }, 'xp-control-option');
      item.id = list.id + '-' + option.index; item.setAttribute('role', 'option');
      item.disabled = option.disabled || !!group?.disabled;
      item.setAttribute('aria-selected', String(option.selected));
      item.classList.toggle('selected', option.selected); list.append(item); choices.push(item);
    }
    screen.append(list);
    const scale = XP.scale || 1, r = proxy.getBoundingClientRect(), area = screen.getBoundingClientRect();
    const maxHeight = Math.max(60, Math.min(240, screen.clientHeight - 40));
    list.style.maxHeight = maxHeight + 'px';
    list.style.minWidth = Math.min(Math.max(r.width / scale, 120), screen.clientWidth - 8) + 'px';
    list.style.maxWidth = (screen.clientWidth - 8) + 'px';
    const x = Math.max(2, Math.min((r.left - area.left) / scale, screen.clientWidth - list.offsetWidth - 3));
    const below = (r.bottom - area.top) / scale, above = (r.top - area.top) / scale - list.offsetHeight;
    list.style.left = x + 'px'; list.style.top = Math.max(2, below + list.offsetHeight < screen.clientHeight - 30 ? below : above) + 'px';
    popup = {source, proxy, list, choices, index: Math.max(0, choices.findIndex(b => b.classList.contains('selected'))), owner: source.closest('.xp-window')};
    highlight(popup.index);
  }
  function highlight(index) {
    if (!popup || !popup.choices.length) return;
    const choices = popup.choices;
    let next = Math.max(0, Math.min(index, choices.length - 1));
    if (choices[next].disabled) { const enabled = choices.findIndex((b, i) => i >= next && !b.disabled); next = enabled >= 0 ? enabled : choices.findIndex(b => !b.disabled); }
    if (next < 0) return;
    popup.index = next;
    choices.forEach((b, i) => b.classList.toggle('highlight', i === next));
    popup.proxy.setAttribute('aria-activedescendant', choices[next].id);
    // Keep scrolling local: scrollIntoView can pan the whole fixed desktop.
    const b = choices[next], l = popup.list;
    if (b.offsetTop < l.scrollTop) l.scrollTop = b.offsetTop;
    else if (b.offsetTop + b.offsetHeight > l.scrollTop + l.clientHeight) l.scrollTop = b.offsetTop + b.offsetHeight - l.clientHeight;
  }
  function selectKey(event, source, proxy) {
    if (event.key === 'Escape' && popup) { event.preventDefault(); event.stopImmediatePropagation(); closePopup(true); return; }
    if ([' ', 'Enter', 'F4', 'ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
      event.preventDefault(); event.stopPropagation();
      if (popup?.source !== source) { openSelect(source, proxy); return; }
      if (event.key === 'Enter' || event.key === ' ') { popup.choices[popup.index]?.click(); return; }
      if (event.key === 'F4') { closePopup(true); return; }
      const delta = event.key === 'ArrowUp' ? -1 : 1;
      let next = event.key === 'Home' ? 0 : event.key === 'End' ? popup.choices.length - 1 : popup.index + delta;
      while (next >= 0 && next < popup.choices.length && popup.choices[next].disabled) next += delta;
      if (next >= 0 && next < popup.choices.length) highlight(next);
    } else if (popup?.source === source && event.key.length === 1 && !event.ctrlKey && !event.altKey && !event.metaKey) {
      const found = popup.choices.findIndex(b => !b.disabled && b.textContent.toLowerCase().startsWith(event.key.toLowerCase()));
      if (found >= 0) { event.preventDefault(); highlight(found); }
    }
  }
  function colorDialog(source, proxy) {
    const box = E('div', 'xp-control-dialog'), swatches = E('div', 'xp-color-swatches'), preview = E('div', 'xp-color-preview');
    const hex = E('input', 'xp-input'); hex.type = 'text'; hex.maxLength = 7; hex.value = source.value; hex.setAttribute('aria-label', t('十六进制颜色', 'Hex color'));
    let value = source.value;
    const error = E('div', 'app-inline-error'); error.setAttribute('role', 'status');
    const set = v => { if (/^#[\da-f]{6}$/i.test(v)) { value = v; hex.value = v; preview.style.backgroundColor = v; error.textContent = ''; } };
    for (const c of ['#000000','#808080','#c0c0c0','#ffffff','#800000','#ff0000','#808000','#ffff00','#008000','#00ff00','#008080','#00ffff','#000080','#0000ff','#800080','#ff00ff','#3a6ea5','#245edb','#ece9d8','#316ac5','#ff8000','#804000','#ffb6c1','#87ceeb']) {
      const b = button('', () => set(c), 'xp-color-swatch'); b.style.backgroundColor = c; b.title = c; b.setAttribute('aria-label', c); swatches.append(b);
    }
    const rgb = E('div', 'xp-color-rgb'), inputs = ['R','G','B'].map((name,i) => {
      const row = E('label', '', name), n = E('input', 'xp-input'); n.type = 'number'; n.min = '0'; n.max = '255'; n.value = parseInt(value.slice(1+i*2,3+i*2),16); n.setAttribute('aria-label', name);
      n.oninput = () => { if (inputs.every(f => f.value !== '' && +f.value >= 0 && +f.value <= 255)) { set('#'+inputs.map(f=>(+f.value).toString(16).padStart(2,'0')).join('')); } };
      row.append(n); rgb.append(row); return n;
    });
    hex.oninput = () => { set(hex.value); if (/^#[\da-f]{6}$/i.test(hex.value)) inputs.forEach((n,i) => n.value = parseInt(value.slice(1+i*2,3+i*2),16)); };
    swatches.addEventListener('click',()=>inputs.forEach((n,i)=>n.value=parseInt(value.slice(1+i*2,3+i*2),16)));
    set(value); box.append(swatches, preview, E('label', '', t('颜色值（#RRGGBB）：','Color (#RRGGBB):')), hex, rgb, error);
    const actions = E('div', 'xp-control-actions'); let win;
    actions.append(button(t('确定','OK'),()=>{if(!/^#[\da-f]{6}$/i.test(hex.value)){error.textContent=t('请输入六位十六进制颜色。','Enter a six-digit hex color.');return;}commit(source,hex.value);win.close();}),button(t('取消','Cancel'),()=>win.close())); box.append(actions);
    win = XP.openWindow({id:'desktop-color-picker',title:t('颜色','Color'),icon:'paint',width:365,height:345,resizable:false,modal:true,content:box,onClose:()=>{if(proxy.isConnected)proxy.focus({preventScroll:true});}});
  }
  function dateDialog(source, proxy) {
    const kind = source.type, now = new Date(), raw = source.value;
    let date = /^\d{4}-\d{2}/.test(raw) ? new Date(raw.slice(0,10) + (raw.length >= 10 ? 'T12:00:00' : '-01T12:00:00')) : now;
    if(kind==='week'&&/^\d{4}-W\d{2}$/.test(raw)){const jan4=new Date(Number(raw.slice(0,4)),0,4,12);jan4.setDate(jan4.getDate()-(jan4.getDay()||7)+1+(Number(raw.slice(6))-1)*7);date=jan4;}
    if (!Number.isFinite(date.getTime())) date = now;
    let chosen = new Date(date.getFullYear(),date.getMonth(),date.getDate()), shown = new Date(chosen.getFullYear(), chosen.getMonth(),1);
    const box = E('div','xp-control-dialog'), tools = E('div','xp-date-tools'), heading = E('strong'), grid = E('div','xp-date-grid'), time = E('div','xp-date-time'), error = E('div','app-inline-error'), actions = E('div','xp-control-actions');
    const pad = n => String(n).padStart(2,'0'), dayValue = d => d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate());
    function render() {
      heading.textContent = shown.toLocaleDateString(XP.lang==='en'?'en-US':'zh-CN',{year:'numeric',month:'long'}); grid.replaceChildren();
      for (const d of t('日,一,二,三,四,五,六','Su,Mo,Tu,We,Th,Fr,Sa').split(',')) grid.append(E('b','',d));
      for(let i=0;i<shown.getDay();i++)grid.append(E('span'));
      for(let d=1, count=new Date(shown.getFullYear(),shown.getMonth()+1,0).getDate();d<=count;d++) {
        const current=new Date(shown.getFullYear(),shown.getMonth(),d), b=button(String(d),()=>{chosen=current;render();},'xp-date-day'); b.setAttribute('aria-label',dayValue(current));
        b.classList.toggle('selected',dayValue(current)===dayValue(chosen)); grid.append(b);
      }
    }
    tools.append(button('◀',()=>{shown.setMonth(shown.getMonth()-1);render();}),heading,button('▶',()=>{shown.setMonth(shown.getMonth()+1);render();}));
    if(kind!=='time'){box.append(tools,grid);render();}
    const tm = kind==='time'?raw:raw.split('T')[1]||'', hour=E('input','xp-input'), minute=E('input','xp-input'), seconds=E('input','xp-input');
    const showSeconds=source.step==='any'||Number(source.step||60)<60||tm.split(':').length>2;
    [hour,minute,seconds].forEach((n,i)=>{n.type='number';n.min='0';n.max=i===2?'59.999':i?'59':'23';if(i===2)n.step='any';n.value=Number(tm.split(':')[i] || (i===2?0:i?now.getMinutes():now.getHours()));n.setAttribute('aria-label',i===2?t('秒','Second'):i?t('分钟','Minute'):t('小时','Hour'));});
    if(['time','datetime-local'].includes(kind)){time.append(E('span','',t('时间：','Time:')),hour,E('span','',':'),minute);if(showSeconds)time.append(E('span','',':'),seconds);box.append(time);}
    let win;
    actions.append(button(t('确定','OK'),()=>{
      let value = dayValue(chosen);
      if(['time','datetime-local'].includes(kind)) {
        if(!hour.value||!minute.value||!hour.checkValidity()||!minute.checkValidity()||(showSeconds&&(!seconds.value||!seconds.checkValidity()))){error.textContent=t('请输入有效的时间。','Enter a valid time.');return;}
        const parts=seconds.value.split('.'), secondValue=pad(Number(parts[0]))+(parts[1]?'.'+parts[1]:'');
        const clock=pad(+hour.value)+':'+pad(+minute.value)+(showSeconds?':'+secondValue:'');value=kind==='time'?clock:value+'T'+clock;
      } else if(kind==='month')value=value.slice(0,7);
      else if(kind==='week') {const d=new Date(Date.UTC(chosen.getFullYear(),chosen.getMonth(),chosen.getDate()));d.setUTCDate(d.getUTCDate()+4-(d.getUTCDay()||7));value=d.getUTCFullYear()+'-W'+pad(Math.ceil((((d-new Date(Date.UTC(d.getUTCFullYear(),0,1)))/86400000)+1)/7));}
      const probe=source.cloneNode();probe.value=value;
      if(!probe.checkValidity()){error.textContent=t('日期或时间不在允许范围内。','The date or time is outside the allowed range.');return;}
      commit(source,value);win.close();
    }),button(t('取消','Cancel'),()=>win.close())); box.append(error,actions);
    win=XP.openWindow({id:'desktop-date-picker',title:t('选择日期和时间','Choose Date and Time'),icon:'settings',width:350,height:kind==='time'?170:405,resizable:false,modal:true,content:box,onClose:()=>{if(proxy.isConnected)proxy.focus({preventScroll:true});}});
  }
  function enhance(source) {
    if (controls.has(source) || !source.parentElement || source.closest('.xp-control-host')) return;
    const host=E('span','xp-control-host'), proxy=button('',()=>activate(source,proxy),'xp-control-button');
    const isSelect=source.tagName==='SELECT';
    host.dataset.kind=isSelect?'select':source.type;
    if(source.classList.contains('app-paint-width'))host.classList.add('xp-control-paint-width');
    if(source.parentElement.classList.contains('wp-formatbar'))host.style.width=source.getAttribute('aria-label')===t('字号','Font size')?'44px':'123px';
    source.before(host);host.append(source,proxy);source.classList.add('xp-control-source');source.tabIndex=-1;source.setAttribute('aria-hidden','true');
    if(isSelect){proxy.setAttribute('role','combobox');proxy.setAttribute('aria-haspopup','listbox');proxy.setAttribute('aria-expanded','false');proxy.onkeydown=ev=>selectKey(ev,source,proxy);}
    function sync() {
      host.hidden=source.hidden;
      proxy.disabled=source.disabled || source.readOnly;
      proxy.setAttribute('aria-label',label(source));
      if(isSelect) { proxy.textContent=[...source.selectedOptions].map(o=>o.label).join(', '); }
      else if(source.type==='color'){proxy.textContent=source.value;proxy.style.setProperty('--control-color',source.value);}
      else proxy.textContent=source.value.replace('T',' ') || t('选择日期 / 时间…','Choose date / time…');
    }
    controls.set(source,{host,proxy,sync});sync();
    source.addEventListener('input',sync);source.addEventListener('change',sync);
    // Label activation and assistive/programmatic clicks must follow the same desktop route.
    for(const type of ['mousedown','click','keydown'])source.addEventListener(type,event=>{event.preventDefault();event.stopImmediatePropagation();if(type==='click')activate(source,proxy);if(type==='keydown'&&isSelect)selectKey(event,source,proxy);});
  }
  function activate(source,proxy){if(source.disabled||source.readOnly||!source.isConnected)return;controls.get(source)?.sync();if(source.tagName==='SELECT')openSelect(source,proxy);else if(source.type==='color')colorDialog(source,proxy);else dateDialog(source,proxy);}
  function scan(root) {if(root.nodeType!==1)return;if(root.matches(selector))enhance(root);root.querySelectorAll(selector).forEach(enhance);}
  scan(screen);
  const observer=new MutationObserver(records=>{
    const changed=new Set();
    for(const record of records){if(record.type==='childList')for(const node of record.addedNodes)scan(node);const source=record.target.closest?.(selector);if(source)changed.add(source);}
    for(const source of changed)controls.get(source)?.sync();
    if(popup&&(!popup.source.isConnected||popup.source.disabled||popup.owner?.hidden||popup.owner?.classList.contains('inactive')))closePopup();
  });
  observer.observe(screen,{childList:true,subtree:true,attributes:true,attributeFilter:['class','disabled','label','value','selected','hidden','aria-label','title'],characterData:true});
  document.addEventListener('pointerdown',event=>{if(event.pointerType==='touch'&&XP.getSetting('inputMode','direct')==='trackpad')return;if(popup&&!popup.list.contains(event.target)&&!controls.get(popup.source)?.host.contains(event.target))closePopup();},true);
  document.addEventListener('keydown',event=>{if(popup&&event.key==='Escape'){event.preventDefault();event.stopImmediatePropagation();closePopup(true);}else if(popup&&event.key==='Tab')closePopup();},true);
  window.addEventListener('resize',()=>closePopup());window.addEventListener('blur',()=>closePopup());
  document.addEventListener('scroll',event=>{if(popup&&event.target!==popup.list&&!popup.list.contains(event.target))closePopup();},true);
  const back=XP.handleBack;XP.handleBack=()=>closePopup(true)||back();
  XP.controls={closePopup,refresh:root=>scan(root||screen)};
})();
