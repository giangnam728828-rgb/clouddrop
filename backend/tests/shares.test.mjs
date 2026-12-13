import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createEnv } from './lib/env.mjs';
import { handleRestoreFileShare } from '../worker/src/handlers/shares.js';
import { handlePublicShare, handlePublicDownload, handlePublicFileContent, handlePublicArchiveManifest } from '../worker/src/handlers/public.js';
import { hashToken } from '../worker/src/handlers/uploads.js';
import worker from '../worker/src/index.js';

const backendDir = fileURLToPath(new URL('../', import.meta.url));

async function withEnv(run, overrides = {}) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'clouddrop-shares-'));
  const env = await createEnv({
    backendDir,
    dataDir,
    fresh: true,
    overrides: { PUBLIC_SHARE_BASE_URL: 'https://clouddrop-2oy.pages.dev', ...overrides },
  });
  try {
    await run(env);
  } finally {
    env.__close();
    fs.rmSync(dataDir, { recursive: true, force: true });
  }
}

async function insertReadyFile(env, {
  id, collectionId = null, name = 'test.zip', expiresAt = null,
  mimeType = 'application/zip', sizeBytes = 4,
}) {
  await env.DB.prepare(
    "INSERT INTO files (id, collection_id, original_name, object_key, mime_type, size_bytes, reserved_bytes, status, created_at, uploaded_at, expires_at) " +
      "VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0, 'ready', ?7, ?7, ?8)",
  ).bind(id, collectionId, name, 'objects/' + id, mimeType, sizeBytes, Date.now(), expiresAt).run();
}

test('恢复分享：文件仍在但集合记录丢失时，为现有文件重建分享', async () => {
  await withEnv(async (env) => {
    await insertReadyFile(env, { id: 'file_orphan' });

    const response = await handleRestoreFileShare(env, 'file_orphan');
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.ok, true);
    assert.ok(body.share.token);
    assert.ok(body.share.url.endsWith('/s/' + body.share.token));

    const row = await env.DB.prepare('SELECT collection_id FROM files WHERE id = ?1').bind('file_orphan').first();
    assert.equal(row.collection_id, body.share.id);

    const publicResponse = await handlePublicShare(env, body.share.token);
    assert.equal(publicResponse.status, 200);
    const publicBody = await publicResponse.json();
    assert.equal(publicBody.files.length, 1);
    assert.equal(publicBody.files[0].id, 'file_orphan');
  });
});

test('恢复分享：集合仍存在但旧密钥失效时，轮换密钥并保留集合文件', async () => {
  await withEnv(async (env) => {
    const oldToken = 'old-token-that-is-no-longer-valid';
    const oldHash = await hashToken(oldToken);
    await env.DB.prepare(
      "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
        "VALUES ('col_existing', ?1, 'existing collection', ?2, NULL, NULL, 'active')",
    ).bind(oldHash, Date.now()).run();
    await insertReadyFile(env, { id: 'file_existing', collectionId: 'col_existing' });

    const response = await handleRestoreFileShare(env, 'file_existing');
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.ok, true);
    assert.notEqual(body.share.token, oldToken);

    const oldResponse = await handlePublicShare(env, oldToken);
    assert.equal(oldResponse.status, 404);
    const newResponse = await handlePublicShare(env, body.share.token);
    assert.equal(newResponse.status, 200);
    const newBody = await newResponse.json();
    assert.equal(newBody.files[0].id, 'file_existing');
  });
});

test('公开分享 API 路由：新生成的 token 可以经 Worker 路由读取', async () => {
  await withEnv(async (env) => {
    const token = 'RouteCheckToken_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
    const hash = await hashToken(token);
    const createdAt = Date.now();
    await env.DB.prepare(
      "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
        "VALUES ('col_route_check', ?1, 'route check', ?2, NULL, NULL, 'active')",
    ).bind(hash, createdAt).run();
    await insertReadyFile(env, { id: 'file_route_check', collectionId: 'col_route_check' });

    const response = await worker.fetch(
      new Request('https://clouddrop-api.example.workers.dev/api/public/share/' + token),
      env,
    );
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.ok, true);
    assert.equal(body.files[0].id, 'file_route_check');
  });
});

test('公开文件下载使用边缘缓存，Range 命中缓存，撤销分享立即失效', async () => {
  const previousFetch = globalThis.fetch;
  const previousCaches = Object.getOwnPropertyDescriptor(globalThis, 'caches');
  const entries = new Map();
  const cache = {
    async match(request) {
      const key = new URL(request.url).pathname;
      const stored = entries.get(key);
      if (!stored) return undefined;
      const range = request.headers.get('range');
      if (!range) return stored.clone();
      const match = /^bytes=(\d+)-(\d*)$/.exec(range);
      if (!match) return undefined;
      const all = new Uint8Array(await stored.clone().arrayBuffer());
      const start = Number(match[1]);
      const end = match[2] ? Math.min(Number(match[2]), all.length - 1) : all.length - 1;
      const headers = new Headers(stored.headers);
      headers.set('content-length', String(end - start + 1));
      headers.set('content-range', `bytes ${start}-${end}/${all.length}`);
      return new Response(all.slice(start, end + 1), { status: 206, headers });
    },
    async put(request, response) {
      assert.equal(response.status, 200);
      entries.set(new URL(request.url).pathname, response.clone());
    },
  };
  Object.defineProperty(globalThis, 'caches', { configurable: true, value: { default: cache } });
  let originFetches = 0;
  globalThis.fetch = async () => {
    originFetches++;
    return new Response('cache-me', {
      status: 200,
      headers: { 'content-type': 'text/plain', 'content-length': '8' },
    });
  };

  try {
    await withEnv(async (env) => {
      const token = 'EdgeCacheToken_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
      const tokenHash = await hashToken(token);
      await env.DB.prepare(
        "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
          "VALUES ('col_edge_cache', ?1, 'Edge cache', ?2, NULL, NULL, 'active')",
      ).bind(tokenHash, Date.now()).run();
      await insertReadyFile(env, {
        id: 'file_edge_cache', collectionId: 'col_edge_cache', name: 'cache.txt',
        mimeType: 'text/plain', sizeBytes: 8,
      });

      const ctx = { pending: [], waitUntil(promise) { this.pending.push(promise); } };
      const first = await handlePublicDownload(
        new Request(`https://api.example.test/api/public/share/${token}/files/file_edge_cache/download`),
        env, token, 'file_edge_cache', ctx,
      );
      assert.equal(first.status, 200);
      assert.equal(first.headers.get('x-clouddrop-edge-cache'), 'MISS');
      assert.equal(await first.text(), 'cache-me');
      await Promise.all(ctx.pending);

      const second = await handlePublicDownload(
        new Request(`https://api.example.test/api/public/share/${token}/files/file_edge_cache/download`, {
          headers: { range: 'bytes=2-5' },
        }),
        env, token, 'file_edge_cache', { waitUntil() {} },
      );
      assert.equal(second.status, 206);
      assert.equal(second.headers.get('x-clouddrop-edge-cache'), 'HIT');
      assert.equal(second.headers.get('content-range'), 'bytes 2-5/8');
      assert.equal(await second.text(), 'che-');
      assert.equal(originFetches, 1);

      await env.DB.prepare('UPDATE collections SET revoked_at = ?2 WHERE id = ?1')
        .bind('col_edge_cache', Date.now()).run();
      const revoked = await handlePublicDownload(
        new Request(`https://api.example.test/api/public/share/${token}/files/file_edge_cache/download`),
        env, token, 'file_edge_cache', { waitUntil() {} },
      );
      assert.equal(revoked.status, 410);
    }, {
      DEV_LOCAL_R2: '0',
      PUBLIC_EDGE_CACHE_ENABLED: '1',
      B2_ENDPOINT: 'https://s3.us-east-005.backblazeb2.com',
      B2_REGION: 'us-east-005',
      B2_BUCKET_NAME: 'clouddrop-files',
      B2_ACCESS_KEY_ID: 'test-key-id',
      B2_SECRET_ACCESS_KEY: 'test-secret-key',
    });
  } finally {
    globalThis.fetch = previousFetch;
    if (previousCaches) Object.defineProperty(globalThis, 'caches', previousCaches);
    else delete globalThis.caches;
  }
});

test('公开文本读取接口支持分页，并且只读取分享内的文件', async () => {
  await withEnv(async (env) => {
    const token = 'AITextReaderToken_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
    const tokenHash = await hashToken(token);
    await env.DB.prepare(
      "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
        "VALUES ('col_ai_text', ?1, 'AI text', ?2, NULL, NULL, 'active')",
    ).bind(tokenHash, Date.now()).run();

    const contents = new TextEncoder().encode('Hello CloudDrop');
    await insertReadyFile(env, {
      id: 'file_ai_text', collectionId: 'col_ai_text', name: 'notes.txt',
      mimeType: 'text/plain; charset=utf-8', sizeBytes: contents.byteLength,
    });
    await env.BUCKET.put('objects/file_ai_text', contents, { httpMetadata: { contentType: 'text/plain; charset=utf-8' } });

    const first = await handlePublicFileContent(
      new Request(`https://api.example.test/api/public/share/${token}/files/file_ai_text/content?format=json&offset=0&limit=5`),
      env, token, 'file_ai_text',
    );
    assert.equal(first.status, 200);
    const firstBody = await first.json();
    assert.equal(firstBody.content, 'Hello');
    assert.equal(firstBody.nextOffset, 5);
    assert.equal(firstBody.truncated, true);

    const second = await handlePublicFileContent(
      new Request(`https://api.example.test/api/public/share/${token}/files/file_ai_text/content?format=json&offset=${firstBody.nextOffset}&limit=5`),
      env, token, 'file_ai_text',
    );
    const secondBody = await second.json();
    assert.equal(secondBody.content, ' Clou');
    assert.equal(secondBody.nextOffset, 10);
  }, { DEV_LOCAL_R2: '1' });
});

test('公开文本读取接口经 Worker 路由可用，且不会读出分享集合之外的文件', async () => {
  await withEnv(async (env) => {
    const token = 'AIRoutedTextReader_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
    const tokenHash = await hashToken(token);
    await env.DB.prepare(
      "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
        "VALUES ('col_ai_route', ?1, 'AI route', ?2, NULL, NULL, 'active')",
    ).bind(tokenHash, Date.now()).run();
    const data = new TextEncoder().encode('safe');
    await insertReadyFile(env, {
      id: 'file_ai_route', collectionId: 'col_ai_route', name: 'safe.txt',
      mimeType: 'text/plain', sizeBytes: data.byteLength,
    });
    await env.BUCKET.put('objects/file_ai_route', data);

    const response = await worker.fetch(
      new Request(`https://clouddrop-api.example.workers.dev/api/public/share/${token}/files/file_ai_route/content?format=json`),
      env,
    );
    assert.equal(response.status, 200);
    assert.equal((await response.json()).content, 'safe');

    const outside = await worker.fetch(
      new Request(`https://clouddrop-api.example.workers.dev/api/public/share/${token}/files/not-in-share/content?format=json`),
      env,
    );
    assert.equal(outside.status, 404);
  }, { DEV_LOCAL_R2: '1' });
});

test('恢复分享：不存在的文件返回 404', async () => {
  await withEnv(async (env) => {
    const response = await handleRestoreFileShare(env, 'missing-file');
    assert.equal(response.status, 404);
  });
});


test('ZIP inline 预览由 Worker 代理 Range 字节流，不再要求浏览器访问 B2 CORS', async () => {
  await withEnv(async (env) => {
    const token = 'ProxyRangePreviewToken_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
    const tokenHash = await hashToken(token);
    await env.DB.prepare(
      "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
        "VALUES ('col_proxy_range', ?1, 'proxy range', ?2, NULL, NULL, 'active')",
    ).bind(tokenHash, Date.now()).run();
    await insertReadyFile(env, { id: 'file_proxy_range', collectionId: 'col_proxy_range', name: 'bundle.zip', sizeBytes: 10 });

    const originalFetch = globalThis.fetch;
    let upstreamRequest;
    globalThis.fetch = async (url, init) => {
      upstreamRequest = { url: String(url), headers: new Headers(init?.headers) };
      return new Response(new Uint8Array([1, 2, 3]), {
        status: 206,
        headers: {
          'content-type': 'application/zip',
          'content-length': '3',
          'content-range': 'bytes 0-2/10',
          'accept-ranges': 'bytes',
        },
      });
    };
    try {
      const response = await handlePublicDownload(
        new Request('https://api.example.test/api/public/share/' + token + '/files/file_proxy_range/download?inline=1', {
          headers: { range: 'bytes=0-2' },
        }),
        env,
        token,
        'file_proxy_range',
      );
      assert.equal(response.status, 206);
      assert.equal(response.headers.get('content-range'), 'bytes 0-2/10');
      assert.equal(response.headers.get('accept-ranges'), 'bytes');
      assert.match(response.headers.get('content-disposition'), /^inline;/);
      assert.equal(upstreamRequest.headers.get('range'), 'bytes=0-2');
      assert.match(upstreamRequest.url, /^https:\/\/s3\.us-east-005\.backblazeb2\.com\//);
      assert.deepEqual(Array.from(new Uint8Array(await response.arrayBuffer())), [1, 2, 3]);
    } finally {
      globalThis.fetch = originalFetch;
    }
  }, {
    DEV_LOCAL_R2: '0',
    B2_ENDPOINT: 'https://s3.us-east-005.backblazeb2.com',
    B2_REGION: 'us-east-005',
    B2_ACCESS_KEY_ID: 'test-access-key',
    B2_SECRET_ACCESS_KEY: 'test-secret-key',
    B2_BUCKET_NAME: 'clouddrop-files',
  });
});

test('常规公开下载仍保持 attachment，不影响原下载行为', async () => {
  await withEnv(async (env) => {
    const token = 'AttachmentPreviewToken_0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ';
    const tokenHash = await hashToken(token);
    await env.DB.prepare(
      "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
        "VALUES ('col_attachment', ?1, 'attachment', ?2, NULL, NULL, 'active')",
    ).bind(tokenHash, Date.now()).run();
    await insertReadyFile(env, { id: 'file_attachment', collectionId: 'col_attachment', name: 'normal.zip' });

    const response = await handlePublicDownload(
      new Request('https://api.example.test/api/public/share/' + token + '/files/file_attachment/download'),
      env,
      token,
      'file_attachment',
    );
    assert.equal(response.status, 302);
    const signed = new URL(response.headers.get('location'));
    assert.match(signed.searchParams.get('response-content-disposition'), /^attachment;/);
  }, {
    DEV_LOCAL_R2: '0',
    B2_ENDPOINT: 'https://s3.us-east-005.backblazeb2.com',
    B2_REGION: 'us-east-005',
    B2_ACCESS_KEY_ID: 'test-access-key',
    B2_SECRET_ACCESS_KEY: 'test-secret-key',
    B2_BUCKET_NAME: 'clouddrop-files',
  });
});
