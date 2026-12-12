import { test } from 'node:test';
import assert from 'node:assert/strict';
import { onRequestGet } from '../functions/s/[token].js';

const token = 'ReadableShareToken_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
const payload = {
  ok: true,
  share: { title: '角色素材包', fileCount: 2, totalBytes: 3072 },
  files: [
    { id: 'file_image', name: '角色立绘.png', sizeBytes: 2048 },
    { id: 'file_notes', name: '说明.md', sizeBytes: 1024 },
  ],
};

function makeContext(url) {
  const html = '<!doctype html><html><head><meta name="robots" content="noindex, nofollow"></head><body><div id="app" aria-live="polite"></div><script src="/assets/share.js?v=1.1.2" type="module"></script></body></html>';
  const env = {
    ASSETS: {
      fetch: async () => new Response(html, {
        status: 200,
        headers: { 'content-type': 'text/html; charset=utf-8', etag: '"static"' },
      }),
    },
  };
  return { request: new Request(url), env, params: { token } };
}

test('share HTML server-renders file names and direct preview links for non-JS readers', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => Response.json(payload);
  try {
    const response = await onRequestGet(makeContext('https://clouddrop-2oy.pages.dev/s/' + token));
    const html = await response.text();
    assert.equal(response.status, 200);
    assert.match(html, /角色立绘\.png/);
    assert.ok(html.includes('说明.md'));
    assert.match(html, /在线读取\/预览/);
    assert.match(html, /format=json/);
    assert.match(html, /noindex, follow/);
    assert.doesNotMatch(html, /<script src="\/assets\/share\.js\?v=1\.1\.0"/);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('share route exposes a machine-readable JSON manifest', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => Response.json(payload);
  try {
    const response = await onRequestGet(makeContext('https://clouddrop-2oy.pages.dev/s/' + token + '?format=json'));
    const body = await response.json();
    assert.equal(response.status, 200);
    assert.match(response.headers.get('content-type'), /application\/json/);
    assert.equal(body.files[0].name, '角色立绘.png');
    assert.equal(body.files[1].name, '说明.md');
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('ZIP share HTML does not block on archive extraction; JSON request loads direct content URLs', async () => {
  const originalFetch = globalThis.fetch;
  const zipPayload = {
    ok: true,
    share: { title: '桌宠素材', fileCount: 1, totalBytes: 4096 },
    files: [{ id: 'archive_1', name: 'pet-assets.zip', sizeBytes: 4096 }],
  };
  const archivePayload = {
    ok: true,
    archive: { id: 'archive_1', name: 'pet-assets.zip', entryCount: 2 },
    entries: [
      { id: '0', path: '说明/素材说明.md', directory: false, sizeBytes: 100, readable: true, url: 'https://api.example.test/entry/0', textUrl: 'https://api.example.test/entry/0?format=text' },
      { id: '1', path: '立绘/角色.png', directory: false, sizeBytes: 3996, readable: true, url: 'https://api.example.test/entry/1', textUrl: null },
    ],
  };
  const requested = [];
  globalThis.fetch = async (url) => {
    requested.push(String(url));
    return String(url).includes('/archives/archive_1/manifest')
      ? Response.json(archivePayload)
      : Response.json(zipPayload);
  };
  try {
    const htmlResponse = await onRequestGet(makeContext('https://clouddrop-2oy.pages.dev/s/' + token));
    const html = await htmlResponse.text();
    assert.match(html, /在线读取\/预览/);
    assert.doesNotMatch(html, /ZIP 内部文件/);
    assert.equal(requested.length, 1, 'ordinary share HTML must not trigger a full ZIP manifest read');

    const jsonResponse = await onRequestGet(makeContext('https://clouddrop-2oy.pages.dev/s/' + token + '?format=json'));
    const body = await jsonResponse.json();
    assert.equal(body.archives.archive_1.entries.length, 2);
    assert.equal(body.archives.archive_1.entries[1].url, 'https://clouddrop-2oy.pages.dev/entry/1');
    assert.equal(body.archives.archive_1.entries[0].textUrl, 'https://clouddrop-2oy.pages.dev/entry/0?format=text');
  } finally {
    globalThis.fetch = originalFetch;
  }
});
