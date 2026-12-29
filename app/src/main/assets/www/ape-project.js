// Resolve static references in an inert template. The viewer receives values, never storage IDs.
XP.htmlResources = async function(html,{root,session}) {
  const files = Object.create(null), directories = new Map(), queued = new Set();
  const text = /\.(css|m?js|svg)$/i;
  let remaining = 16*1024*1024, pages = 48;
  function enqueue(ref,base='') {
    if (!ref || queued.size >= 128 || /^([a-z]+:|\/\/|#)/i.test(ref.trim())) return;
    try {
      const url = new URL(ref.startsWith('/') ? '.'+ref : ref, 'https://local.invalid/root/'+(ref.startsWith('/')?'':base));
      if (url.origin !== 'https://local.invalid' || !url.pathname.startsWith('/root/')) return;
      const path = decodeURIComponent(url.pathname.slice(6)), parts = path.split('/');
      if (parts.length>12 || parts.some(p=>!p || p==='.' || p==='..' || /[\\:\0]/.test(p))) return;
      if (text.test(path) || /\.(png|jpe?g|webp|gif|ico|avif|woff2?|ttf|otf|mp3|ogg|wav|mp4|webm)$/i.test(path)) queued.add(path);
    } catch { /* Invalid URLs are not local resources. */ }
  }
  function css(source,base) {
    for (const m of source.matchAll(/(?:url\(\s*|@import\s+)["']?([^"'()\n]+?)(?:["']|\s*\))/gi)) enqueue(m[1],base);
  }
  const template = document.createElement('template');
  template.innerHTML = html;
  for (const el of template.content.querySelectorAll('link[rel~=stylesheet],script[src],img,source,video,audio,track,style,[style],[srcset]')) {
    if (el.localName==='style') css(el.textContent);
    if (el.hasAttribute('style')) css(el.getAttribute('style'));
    for (const key of ['src','poster','href']) enqueue(el.getAttribute(key));
    for (const item of (el.getAttribute('srcset')||'').split(',')) enqueue(item.trim().split(/\s/)[0]);
  }
  async function children(id) {
    if (directories.has(id)) return directories.get(id);
    const entries = new Map();
    if (session) {
      let offset = 0;
      do {
        if (--pages < 0) throw Error('Listing limit');
        const result = await XP.storage.list({session,id,offset,limit:200});
        if (result.session !== session) throw Error('Storage changed');
        for (const file of result.entries) entries.set(file.name,file);
        offset = result.nextOffset;
      } while (offset != null);
    } else for (const node of XP.fs.list(id)) entries.set(node.name,node);
    directories.set(id,entries);
    return entries;
  }
  for (const path of queued) {
    if (remaining<=0) break;
    try {
      let id = root, file;
      for (const part of path.split('/')) {
        file = (await children(id)).get(part);
        if (!file) break;
        id = file.id;
      }
      if (!file || file.kind==='directory' || file.type==='folder' || file.size>remaining) continue;
      let value;
      if (session) {
        const data = await XP.storage.read({session,id,maxBytes:remaining});
        if (data.session!==session || data.encoding!=='base64') continue;
        value = 'data:application/octet-stream;base64,'+data.base64;
      } else value = XP.fs.read(id);
      const encoded = /^data:[^,]*;base64,/i.exec(value);
      if (encoded) {
        const base64 = value.slice(encoded[0].length);
        if (text.test(path)) value = new TextDecoder().decode(Uint8Array.from(atob(base64),ch=>ch.charCodeAt(0)));
        else value = {base64};
      }
      const size = typeof value==='string' ? new TextEncoder().encode(value).length : Math.ceil(value.base64.length*0.75);
      if (size>remaining) continue;
      remaining-=size;
      files[path]=value;
      if (/\.css$/i.test(path)) css(value,path);
    } catch { /* Render the rest of the page if one resource is missing. */ }
  }
  return files;
};
