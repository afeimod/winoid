// Rasterize identical artwork for Chromium's hardware cursors and Android BitmapFactory.
import { chromium } from 'playwright';
import { mkdir, writeFile } from 'node:fs/promises';
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM });
try {
  const page = await browser.newPage();
  const artwork = await page.evaluate(() => {
    const themes = {
      ink: ['#35435b', '#091020', '#ffffff', 'M2 2L2 20L7 15L10 22L14 20L11 14H19Z'],
      glacier: ['#b8f5ff', '#338aff', '#092b67', 'M2 2L5 21L10 14L21 12Z'],
      mint: ['#dcffdf', '#29dbac', '#083e40', 'M2 2L4 20Q5 22 7 20L10 14L19 13Q21 12 19 10Z'],
      iris: ['#ffe2fe', '#a477ff', '#341367', 'M2 2L3 21L8 15L13 22L16 19L11 13L20 12Z'],
      amber: ['#fff8bb', '#ff9228', '#522206', 'M2 2L2 21L8 16L12 22L15 20L11 14H20Z'],
      rose: ['#ffe6e8', '#ed438b', '#66082d', 'M2 2L3 20Q4 22 6 20L10 14L20 12Q21 11 19 10Z'],
      ivory: ['#ffffff', '#f7e6aa', '#141113', 'M2 2V21L8 15L12 22L16 20L12 14L21 13Z'],
      ocean: ['#29677e', '#072943', '#9cf8ff', 'M2 2L4 21L10 14L20 11L12 9Z'],
      cherry: ['#ffe8e2', '#e52f41', '#530b1c', 'M2 2L2 21L8 15L12 21L16 19L12 13L21 12Z'],
      citrus: ['#f8ffe0', '#9bdc32', '#22330d', 'M2 2L5 21L10 14L21 12L12 9Z'],
      copper: ['#ffe2ac', '#bc643b', '#3f201b', 'M2 2L3 21L8 15L13 21L16 18L12 12H20Z'],
      aurora: ['#adfff0', '#b655ec', '#20234f', 'M2 2L3 20Q4 22 6 20L10 14L20 12L12 8Z'],
      graphite: ['#46505c', '#161a21', '#fff4d1', 'M2 2V21L8 15L13 22L16 19L11 13H21Z'],
      cobalt: ['#c9ddff', '#2554fd', '#0c225a', 'M2 2L4 20L9 15L14 21L17 18L12 13L21 11Z']
    };
    const paths = {
      pointer: 'M10 17V5a2 2 0 0 1 4 0v8q2-4 4-1q3-2 4 1q5-1 4 5l-2 10H12L5 18q-2-5 2-4Z',
      text: 'M10 4H22V7H18V25H22V28H10V25H14V7H10Z',
      move: 'M16 2L21 8H18V14H24V11L30 16L24 21V18H18V24H21L16 30L11 24H14V18H8V21L2 16L8 11V14H14V8H11Z'
    };
    const result = {};
    for (const [name, [light, dark, outline, arrow]] of Object.entries(themes)) {
      for (const kind of ['default', 'progress', ...Object.keys(paths), 'ew-resize', 'ns-resize', 'nwse-resize', 'nesw-resize']) {
        const canvas = document.createElement('canvas');
        const size = canvas.width = canvas.height = kind === 'default' ? 24 : 32;
        const ctx = canvas.getContext('2d');
        const gradient = ctx.createLinearGradient(0, 0, 8, size);
        gradient.addColorStop(0, light); gradient.addColorStop(1, dark);
        if (kind.endsWith('-resize')) {
          ctx.translate(16, 16);
          ctx.rotate(({ew:0, ns:2, nwse:1, nesw:-1})[kind.split('-')[0]] * Math.PI / 4);
          ctx.translate(-16, -16);
        }
        const path = new Path2D(['default', 'progress'].includes(kind) ? arrow : paths[kind] || 'M2 16L9 9V14H23V9L30 16L23 23V18H9V23Z');
        ctx.lineJoin = 'round'; ctx.lineWidth = 3; ctx.strokeStyle = outline; ctx.stroke(path);
        ctx.fillStyle = gradient; ctx.fill(path);
        if (kind === 'progress') {
          ctx.beginPath(); ctx.arc(23, 23, 6, 0, Math.PI * 2);
          ctx.fillStyle = '#222938'; ctx.fill(); ctx.strokeStyle = '#fff'; ctx.lineWidth = 2; ctx.stroke();
          ctx.beginPath(); ctx.arc(23, 23, 5, -.9, 2.6);
          ctx.lineCap = 'round'; ctx.strokeStyle = light; ctx.stroke();
        }
        result[name + '/' + kind] = canvas.toDataURL().split(',')[1];
      }
    }
    return result;
  });
  for (const [key, png] of Object.entries(artwork)) {
    const file = new URL('../app/src/main/assets/www/assets/cursors/' + key + '.png', import.meta.url);
    await mkdir(new URL('.', file), { recursive: true });
    await writeFile(file, Buffer.from(png, 'base64'));
  }
} finally { await browser.close(); }
