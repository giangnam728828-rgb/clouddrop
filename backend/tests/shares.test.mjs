import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createEnv } from './lib/env.mjs';
import { handleRestoreFileShare } from '../worker/src/handlers/shares.js';
import { handlePublicShare } from '../worker/src/handlers/public.js';
import { hashToken } from '../worker/src/handlers/uploads.js';
import worker from '../worker/src/index.js';

const backendDir = fileURLToPath(new URL('../', import.meta.url));

async function withEnv(run) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'clouddrop-shares-'));
  const env = await createEnv({
    backendDir,
    dataDir,
    fresh: true,
    overrides: { PUBLIC_SHARE_BASE_URL: 'https://clouddrop-2oy.pages.dev' },
  });
  try {
    await run(env);
  } finally {
    env.__close();
    fs.rmSync(dataDir, { recursive: true, force: true });
  }
}

async function insertReadyFile(env, { id, collectionId = null, name = 'test.zip', expiresAt = null }) {
  await env.DB.prepare(
    "INSERT INTO files (id, collection_id, original_name, object_key, mime_type, size_bytes, reserved_bytes, status, created_at, uploaded_at, expires_at) " +
      "VALUES (?1, ?2, ?3, ?4, 'application/zip', 4, 0, 'ready', ?5, ?5, ?6)",
  ).bind(id, collectionId, name, 'objects/' + id, Date.now(), expiresAt).run();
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

test('恢复分享：不存在的文件返回 404', async () => {
  await withEnv(async (env) => {
    const response = await handleRestoreFileShare(env, 'missing-file');
    assert.equal(response.status, 404);
  });
});
