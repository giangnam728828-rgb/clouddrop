#!/usr/bin/env node
// 构建静态站：把 src/ 里的文件拷到 dist/，并把 zip.js 从 node_modules vendor 进去
// （避免运行期依赖任何 CDN，零预算 + 可离线自托管）
import { cp, mkdir, rm, readdir, stat, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import path from 'node:path';

const root = path.dirname(new URL(import.meta.url).pathname);
const src = path.join(root, 'src');
const dist = path.join(root, 'dist');

// zip-no-worker-deflate：自包含（含 deflate），无需配置 worker 脚本，最适合静态站
const ZIP_CANDIDATES = [
  'node_modules/@zip.js/zip.js/dist/zip-no-worker-deflate.min.js',
  'node_modules/@zip.js/zip.js/dist/zip-full.min.js',
  'node_modules/@zip.js/zip.js/dist/zip.min.js',
];

await rm(dist, { recursive: true, force: true });
await mkdir(path.join(dist, 'vendor'), { recursive: true });
await cp(src, dist, { recursive: true });

// 只让分享页和公开分享 API 经过 Pages Functions；其余静态资源继续走 CDN。
await writeFile(
  path.join(dist, '_routes.json'),
  JSON.stringify({ version: 1, include: ['/s/*', '/api/public/share/*'], exclude: [] }, null, 2) + '\n',
);

let vendored = false;
for (const rel of ZIP_CANDIDATES) {
  const from = path.join(root, rel);
  if (existsSync(from)) {
    await cp(from, path.join(dist, 'vendor', 'zip.min.js'));
    vendored = true;
    const info = await stat(from);
    console.log(`zip.js vendored: ${rel} (${Math.round(info.size / 1024)} KB)`);
    break;
  }
}
if (!vendored) {
  console.warn('警告：未找到 zip.js 构建产物，请先 npm install');
  process.exitCode = 1;
}

const files = await readdir(dist, { recursive: true });
console.log(`dist/ 生成完成，共 ${files.length} 项：`);
for (const f of files.slice(0, 40)) console.log('  ' + f);
