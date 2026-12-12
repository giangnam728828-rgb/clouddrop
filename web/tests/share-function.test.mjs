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
    assert.match(html, /说明\.md/);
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
