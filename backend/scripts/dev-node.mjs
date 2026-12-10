#!/usr/bin/env node
// 本地开发服务器（无 workerd 环境可用）：把 Worker 的 fetch 桥接到 Node http
// 用法：node scripts/dev-node.mjs [--port 8787] [--static ../web/dist]
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { Readable } from 'node:stream';
import { fileURLToPath } from 'node:url';
import { createEnv } from '../tests/lib/env.mjs';

const backendDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const args = process.argv.slice(2);
const argOf = (name, def) => {
  const i = args.indexOf(name);
  return i >= 0 && args[i + 1] ? args[i + 1] : def;
};

const port = Number(argOf('--port', '8787'));
const staticDir = argOf('--static', path.join(backendDir, '..', 'web', 'dist'));
const dataDir = argOf('--data', path.join(backendDir, '.local-data'));

const env = await createEnv({ backendDir, dataDir, overrides: { DEV_LOCAL_R2: '1' } });
const worker = (await import('../worker/src/index.js')).default;

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
};

function serveStatic(req, res, pathname) {
  let rel = decodeURIComponent(pathname);
  if (rel === '/' || rel === '') rel = '/index.html';
  let file = path.join(staticDir, rel);
  if (!file.startsWith(staticDir)) {
    res.writeHead(403).end('forbidden');
    return;
  }
  if (!fs.existsSync(file) || fs.statSync(file).isDirectory()) {
    // Pages 风格回退：/s/xxx → s.html
    if (rel.startsWith('/s/')) file = path.join(staticDir, 's.html');
    else if (rel === '/s') file = path.join(staticDir, 's.html');
    else {
      res.writeHead(404, { 'content-type': 'text/plain; charset=utf-8' }).end('not found');
      return;
    }
  }
  const ext = path.extname(file);
  res.writeHead(200, { 'content-type': MIME[ext] || 'application/octet-stream' });
  fs.createReadStream(file).pipe(res);
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, `http://127.0.0.1:${port}`);
    if (url.pathname.startsWith('/api/')) {
      const headers = new Headers();
      for (const [k, v] of Object.entries(req.headers)) {
        if (v === undefined) continue;
        headers.set(k, Array.isArray(v) ? v.join(',') : String(v));
      }
      const init = { method: req.method, headers };
      if (req.method !== 'GET' && req.method !== 'HEAD') {
        init.body = Readable.toWeb(req);
        init.duplex = 'half';
      }
      const response = await worker.fetch(new Request(url, init), env, { waitUntil() {} });
      const outHeaders = {};
      for (const [k, v] of response.headers) outHeaders[k] = v;
      res.writeHead(response.status, outHeaders);
      if (response.body) {
        for await (const chunk of Readable.fromWeb(response.body)) res.write(chunk);
      }
      res.end();
      return;
    }
    serveStatic(req, res, url.pathname);
  } catch (e) {
    console.error('dev-node error:', e && e.message);
    res.writeHead(500, { 'content-type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ ok: false, error: { code: 'DEV_SERVER_ERROR', message: String((e && e.message) || e) } }));
  }
});

server.listen(port, '127.0.0.1', () => {
  console.log(`CloudDrop 本地开发服务已启动：http://127.0.0.1:${port}`);
  console.log(`  静态站：${staticDir}`);
  console.log(`  数据目录：${dataDir}`);
  console.log(`  本地 R2 模式：DEV_LOCAL_R2=${env.DEV_LOCAL_R2}`);
  console.log('  注意：这是本地开发运行时，不是 Cloudflare 真实环境。');
});

for (const sig of ['SIGINT', 'SIGTERM']) {
  process.on(sig, () => {
    server.close(() => process.exit(0));
  });
}
