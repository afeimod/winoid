import http from 'node:http';
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../app/src/main/assets/www');
const port = Number(process.env.WINOID_PREVIEW_PORT || 4173);
const mime = { '.html':'text/html; charset=utf-8','.css':'text/css; charset=utf-8','.js':'text/javascript; charset=utf-8','.png':'image/png','.jpg':'image/jpeg','.webp':'image/webp','.ico':'image/x-icon','.cur':'image/x-icon','.wav':'audio/wav','.svg':'image/svg+xml' };
const server = http.createServer(async (req, res) => {
  if (req.method !== 'GET' && req.method !== 'HEAD') { res.writeHead(405); res.end(); return; }
  let pathname;
  try { pathname = decodeURIComponent(new URL(req.url, 'http://localhost').pathname); } catch { res.writeHead(400); res.end(); return; }
  const shop = /^\/apeshop\/(index\.json|[a-z][a-z0-9-]{0,31}\/[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\.ape)$/.exec(pathname);
  if (shop && !['index.json','widgets/winoid.clock.ape','tools/winoid.html.ape'].includes(shop[1])) { res.writeHead(404);res.end();return; }
  const file = shop ? path.resolve(root, '../../../../../apeshop', shop[1]==='index.json'?'bundled.json':shop[1]) : path.resolve(root, '.' + (pathname === '/' ? '/index.html' : pathname));
  if (!shop && !file.startsWith(root + path.sep)) { res.writeHead(403); res.end(); return; }
  try {
    const info = await stat(file);
    if (!info.isFile()) throw new Error('not file');
    res.writeHead(200, { 'Content-Type':mime[path.extname(file)] || 'application/octet-stream', 'Cache-Control':'no-store', 'X-Content-Type-Options':'nosniff', 'Content-Length':info.size });
    if (req.method === 'HEAD') res.end(); else createReadStream(file).pipe(res);
  } catch { res.writeHead(404); res.end('Not found'); }
});
server.listen(port, '127.0.0.1', () => console.log(`winoid preview: http://127.0.0.1:${port}`));
for (const signal of ['SIGINT','SIGTERM']) process.on(signal, () => server.close(() => process.exit(0)));
