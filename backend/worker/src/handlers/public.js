// 公开访问：分享页元数据 + 文件下载；ZIP 在线预览由 Worker 同源代理字节流。
import { isLocalMode, presignDownloadUrl } from '../r2.js';
import { fail, json, now, ok } from '../util.js';
import { extOf } from './files.js';
import { hashToken } from './uploads.js';

async function loadShare(env, token) {
  if (!token || token.length < 20) return { error: fail('SHARE_NOT_FOUND', '分享链接无效', 404) };
  const tokenHash = await hashToken(token);
  const col = await env.DB.prepare(
    'SELECT id, title, created_at, expires_at, revoked_at, status, share_token_hash FROM collections WHERE share_token_hash = ?1',
  )
    .bind(tokenHash)
    .first();
  if (!col) return { error: fail('SHARE_NOT_FOUND', '分享链接不存在或已失效', 404) };
  if (col.revoked_at) return { error: fail('SHARE_REVOKED', '该分享链接已被撤销', 410) };
  const ts = now();
  if (col.expires_at !== null && col.expires_at !== undefined && col.expires_at <= ts) {
    return { error: fail('SHARE_EXPIRED', '该分享链接已过期', 410) };
  }
  return { col };
}

// GET /api/public/share/:token
export async function handlePublicShare(env, token) {
  const { col, error } = await loadShare(env, token);
  if (error) return error;
  const ts = now();
  const rows = await env.DB.prepare(
    "SELECT id, original_name, mime_type, size_bytes, created_at, uploaded_at, expires_at " +
      "FROM files WHERE collection_id = ?1 AND status = 'ready' ORDER BY original_name ASC",
  )
    .bind(col.id)
    .all();
  const files = (rows.results || [])
    .filter((f) => f.expires_at === null || f.expires_at === undefined || f.expires_at > ts)
    .map((f) => ({
      id: f.id,
      name: f.original_name,
      ext: extOf(f.original_name),
      mimeType: f.mime_type,
      sizeBytes: Number(f.size_bytes || 0),
      createdAt: f.created_at,
      uploadedAt: f.uploaded_at ?? null,
      expiresAt: f.expires_at ?? null,
      permanent: f.expires_at === null || f.expires_at === undefined,
      remainingMs: f.expires_at === null || f.expires_at === undefined ? null : Math.max(0, f.expires_at - ts),
    }));

  if (!files.length) return fail('SHARE_EMPTY', '该分享下的文件已全部过期或被删除', 410);

  return ok(
    {
      share: {
        title: col.title,
        createdAt: col.created_at,
        expiresAt: col.expires_at ?? null,
        permanent: col.expires_at === null || col.expires_at === undefined,
        remainingMs: col.expires_at === null || col.expires_at === undefined ? null : Math.max(0, col.expires_at - ts),
        fileCount: files.length,
        totalBytes: files.reduce((a, f) => a + f.sizeBytes, 0),
      },
      files,
      downloadBase: `/api/public/share/${token}/files`,
    },
    200,
    { 'cache-control': 'no-store' },
  );
}

// GET /api/public/share/:token/files/:fileId/download
export async function handlePublicDownload(request, env, token, fileId) {
  const { col, error } = await loadShare(env, token);
  if (error) return error;
  const ts = now();
  const file = await env.DB.prepare(
    "SELECT id, object_key, original_name, mime_type, size_bytes, expires_at, status FROM files WHERE id = ?1 AND collection_id = ?2",
  )
    .bind(fileId, col.id)
    .first();
  if (!file) return fail('FILE_NOT_FOUND', '文件不存在或不属于该分享', 404);
  if (file.status !== 'ready') return fail('FILE_NOT_READY', '文件尚未上传完成', 409);
  if (file.expires_at !== null && file.expires_at !== undefined && file.expires_at <= ts) {
    return fail('FILE_EXPIRED', '该文件已过期', 410);
  }

  const inline = new URL(request.url).searchParams.get('inline') === '1';
  if (isLocalMode(env)) {
    const target = new URL(`/api/dev/get/${file.id}`, request.url);
    if (inline) target.searchParams.set('inline', '1');
    return Response.redirect(target.toString(), 302);
  }
  const url = await presignDownloadUrl(env, file.object_key, file.original_name, inline);

  // ZIP.js uses fetch() with Range headers. Redirecting the browser to private B2
  // makes that request depend on bucket CORS rules. For inline preview, fetch the
  // signed object from the Worker instead and stream the response back same-origin.
  // Normal downloads remain direct redirects to avoid proxying large downloads.
  if (inline) {
    const headers = new Headers();
    const range = request.headers.get('range');
    const ifRange = request.headers.get('if-range');
    if (range) headers.set('range', range);
    if (ifRange) headers.set('if-range', ifRange);
    const upstream = await fetch(url, { method: 'GET', headers, redirect: 'follow' });
    const responseHeaders = new Headers();
    for (const name of ['content-type', 'content-length', 'content-range', 'etag', 'last-modified']) {
      const value = upstream.headers.get(name);
      if (value) responseHeaders.set(name, value);
    }
    responseHeaders.set('accept-ranges', upstream.headers.get('accept-ranges') || 'bytes');
    responseHeaders.set('cache-control', 'no-store');
    responseHeaders.set('content-disposition', `inline; filename*=UTF-8''${encodeURIComponent(file.original_name || 'archive')}`);
    return new Response(upstream.body, { status: upstream.status, statusText: upstream.statusText, headers: responseHeaders });
  }

  return new Response(null, {
    status: 302,
    headers: { location: url, 'cache-control': 'no-store', 'access-control-allow-origin': '*' },
  });
}
