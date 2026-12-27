// Render the desktop restart animation to a silent, seekable Android cold-start clip.
// Run with node tools/generate-win12-boot.mjs (Playwright Chromium and ffmpeg).
import { chromium } from 'playwright';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { fileURLToPath } from 'node:url';
import { readFile } from 'node:fs/promises';
import { extname, join } from 'node:path';
const assets = fileURLToPath(new URL('../app/src/main/assets/', import.meta.url));
const types = {'.html':'text/html','.js':'text/javascript','.css':'text/css','.svg':'image/svg+xml','.png':'image/png','.webp':'image/webp'};
const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH});
const fps = 30;
try {
  const page = await browser.newPage({viewport:{width:1280,height:720}, reducedMotion:'no-preference'});
  await page.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.origin !== 'https://desktop.local') return route.abort();
    const path = join(assets,'www',url.pathname);
    const body = await readFile(path).catch(() => null);
    if (!body) return route.abort();
    await route.fulfill({body,contentType:types[extname(path)] || 'application/octet-stream'});
  });
  await page.addInitScript(() => {
    localStorage.setItem('winoid.setting.welcomed','true');
    localStorage.setItem('winoid.setting.theme','"win12"');
  });
  await page.goto('https://desktop.local/index.html');
  const duration = await page.evaluate(async () => {
    const overlay = document.getElementById('session-overlay');
    XP.win12.boot(overlay);
    const splash = overlay.querySelector('.w12-boot');
    window.timelineTracks = splash.getAnimations({subtree:true});
    for (const track of timelineTracks) { track.pause(); track.currentTime = 0; }
    await splash.querySelector('img').decode();
    await document.fonts.ready;
    return timelineTracks.find(a => a.animationName === 'w12-boot-fade').effect.getTiming().duration;
  });
  const encoder = spawn('ffmpeg',['-loglevel','error','-y','-f','image2pipe','-framerate',String(fps),'-i','pipe:0',
    '-an','-c:v','libx264','-threads','3','-profile:v','baseline','-level','3.1','-crf','15','-pix_fmt','yuv420p',
    '-movflags','+faststart',join(assets,'boot/win12-startup.mp4')],{stdio:['pipe','inherit','inherit']});
  const done = once(encoder,'close');
  try {
    for (let i=0; i<Math.round(duration*fps/1000); i++) {
      await page.evaluate(time => { for (const track of timelineTracks) track.currentTime = time; }, i*1000/fps);
      if (!encoder.stdin.write(await page.screenshot())) await once(encoder.stdin,'drain');
    }
  } finally { encoder.stdin.end(); }
  const [code] = await done;
  if (code !== 0) throw new Error('ffmpeg failed with code ' + code);
} finally { await browser.close(); }
