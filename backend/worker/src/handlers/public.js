// 公开访问：分享页元数据 + 文件下载；ZIP 在线预览由 Worker 同源代理字节流。
import { getObjectBytes, isLocalMode, presignDownloadUrl } from '../r2.js';
import { readZipDirectory, readZipEntry } from '../zip.js';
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
    { 'cache-control': 'no-store' },
  );
}


async function loadArchive(env, token, fileId) {
  const { col, error } = await loadShare(env, token);
  if (error) return { error };
  const file = await env.DB.prepare(
    "SELECT id, object_key, original_name, mime_type, size_bytes, expires_at, status FROM files WHERE id = ?1 AND collection_id = ?2",
  ).bind(fileId, col.id).first();
  if (!file) return { error: fail('FILE_NOT_FOUND', '压缩包不存在或不属于该分享', 404) };
  if (file.status !== 'ready') return { error: fail('FILE_NOT_READY', '文件尚未上传完成', 409) };
  if (file.expires_at !== null && file.expires_at !== undefined && file.expires_at <= now()) {
    return { error: fail('FILE_EXPIRED', '该文件已过期', 410) };
  }
  if (!/\.zip$/i.test(file.original_name || '')) return { error: fail('NOT_A_ZIP', '这个文件不是 ZIP 压缩包', 415) };
  const size = Number(file.size_bytes || 0);
  if (!Number.isSafeInteger(size) || size < 22) return { error: fail('INVALID_ZIP', 'ZIP 文件大小无效', 422) };
  // Read the archive once through the authenticated Worker-to-B2 request.
  // This deliberately avoids presigned Range GETs, which have produced
  // SignatureDoesNotMatch on this bucket. The archive is capped at 64 MiB.
  let archiveBytes;
  if (isLocalMode(env)) {
    const obj = await env.BUCKET.get(file.object_key);
    if (!obj) throw new Error('ZIP_OBJECT_MISSING');
    archiveBytes = new Uint8Array(await obj.arrayBuffer());
  } else {
    archiveBytes = await getObjectBytes(env, file.object_key, 64 * 1024 * 1024);
  }
  if (archiveBytes.byteLength !== size) throw new Error('ZIP_OBJECT_LENGTH_MISMATCH');
  const readRange = async (start, end) => {
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end < start || end >= archiveBytes.length) {
      throw new Error('ZIP_RANGE_INVALID');
    }
    return archiveBytes.slice(start, end + 1);
  };
  return { file, readRange, size };
}

function archiveEntryMime(name) {
  const ext = String(name || '').split('.').pop().toLowerCase();
  const types = {
    txt: 'text/plain; charset=utf-8', md: 'text/markdown; charset=utf-8', markdown: 'text/markdown; charset=utf-8',
    json: 'application/json; charset=utf-8', xml: 'application/xml; charset=utf-8', csv: 'text/csv; charset=utf-8',
    yaml: 'text/plain; charset=utf-8', yml: 'text/plain; charset=utf-8', log: 'text/plain; charset=utf-8',
    html: 'text/html; charset=utf-8', htm: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8',
    js: 'text/javascript; charset=utf-8', svg: 'image/svg+xml', png: 'image/png', jpg: 'image/jpeg',
    jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', avif: 'image/avif', bmp: 'image/bmp',
    pdf: 'application/pdf', mp4: 'video/mp4', webm: 'video/webm', mov: 'video/quicktime',
    mp3: 'audio/mpeg', wav: 'audio/wav', ogg: 'audio/ogg', flac: 'audio/flac',
  };
  return types[ext] || 'application/octet-stream';
}

// GET /api/public/share/:token/archives/:fileId/manifest
export async function handlePublicArchiveManifest(request, env, token, fileId) {
  try {
    const loaded = await loadArchive(env, token, fileId);
    if (loaded.error) return loaded.error;
    const entries = await readZipDirectory(loaded.size, loaded.readRange);
    const base = new URL(request.url);
    const entryBase = `/api/public/share/${encodeURIComponent(token)}/archives/${encodeURIComponent(fileId)}/entries`;
    const publicEntries = entries.map((entry) => ({
      id: entry.id,
      path: entry.name,
      name: entry.name.split('/').filter(Boolean).pop() || entry.name,
      directory: entry.directory,
      compressedSize: entry.compressedSize,
      sizeBytes: entry.uncompressedSize,
      compression: entry.method === 0 ? 'stored' : entry.method === 8 ? 'deflate' : 'unsupported',
      encrypted: entry.encrypted,
      readable: !entry.directory && !entry.encrypted && (entry.method === 0 || entry.method === 8) && entry.uncompressedSize <= 64 * 1024 * 1024,
      url: entry.directory ? null : new URL(`${entryBase}/${entry.id}`, base).toString(),
      textUrl: !entry.directory && /\\.(?:txt|md|markdown|json|xml|csv|yaml|yml|log|html|htm|css|js|mjs|ts|tsx|jsx|java|kt|gradle|properties|toml|ini|sh|bat|py|sql|svg)$/i.test(entry.name)
        ? new URL(`${entryBase}/${entry.id}?format=text`, base).toString()
        : null,
    }));
    return ok({
      archive: { id: loaded.file.id, name: loaded.file.original_name, sizeBytes: loaded.size, entryCount: entries.length },
      entries: publicEntries,
    }, { 'cache-control': 'no-store' });
  } catch (error) {
    return fail('ZIP_DIRECTORY_READ_FAILED', String(error?.message || error), 422);
  }
}

// GET /api/public/share/:token/archives/:fileId/entries/:entryId
export async function handlePublicArchiveEntry(request, env, token, fileId, entryId) {
  try {
    const index = Number(entryId);
    if (!Number.isSafeInteger(index) || index < 0 || index > 100000) return fail('INVALID_ENTRY_ID', 'ZIP 条目编号无效', 400);
    const loaded = await loadArchive(env, token, fileId);
    if (loaded.error) return loaded.error;
    const entries = await readZipDirectory(loaded.size, loaded.readRange);
    const entry = entries[index];
    if (!entry || entry.id !== String(index)) return fail('ENTRY_NOT_FOUND', 'ZIP 条目不存在', 404);
    const bytes = await readZipEntry(entry, loaded.readRange);
    const mimeType = archiveEntryMime(entry.name);
    const format = new URL(request.url).searchParams.get('format');
    const ext = String(entry.name || '').split('.').pop().toLowerCase();
    const textExtensions = new Set([
      'txt', 'md', 'markdown', 'json', 'xml', 'csv', 'yaml', 'yml', 'log',
      'html', 'htm', 'css', 'js', 'mjs', 'ts', 'tsx', 'jsx', 'java', 'kt',
      'gradle', 'properties', 'toml', 'ini', 'sh', 'bat', 'py', 'sql', 'svg',
    ]);
    if (format === 'text') {
      if (!textExtensions.has(ext)) return fail('ENTRY_NOT_TEXT', '该条目不是受支持的文本文件', 415);
      const text = new TextDecoder('utf-8', { fatal: false }).decode(bytes);
      return new Response(text, {
        status: 200,
        headers: {
          'content-type': 'text/plain; charset=utf-8',
          'content-length': String(bytes.byteLength),
          'content-disposition': `inline; filename*=UTF-8''${encodeURIComponent(entry.name.split('/').pop() || 'text.txt')}`,
          'cache-control': 'no-store',
          'x-content-type-options': 'nosniff',
          'access-control-allow-origin': '*',
        },
      });
    }
    if (format === 'ai') {
      if (textExtensions.has(ext)) {
        const text = new TextDecoder('utf-8', { fatal: false }).decode(bytes);
        return ok({
          file: { name: entry.name, mimeType, sizeBytes: bytes.byteLength },
          encoding: 'utf-8',
          content: text,
        }, { 'cache-control': 'no-store' });
      }
      if (bytes.byteLength > 16 * 1024 * 1024) {
        return fail('AI_INLINE_TOO_LARGE', '该文件超过 16 MB，不适合内嵌到 JSON；请使用原始文件 URL 分段读取', 413, {
          sizeBytes: bytes.byteLength,
          rawUrl: new URL(request.url).toString().replace(/[?&]format=ai(?:&|$)/, ''),
        });
      }
      let binary = '';
      const chunkSize = 0x8000;
      for (let offset = 0; offset < bytes.length; offset += chunkSize) {
        binary += String.fromCharCode(...bytes.subarray(offset, Math.min(offset + chunkSize, bytes.length)));
      }
      return ok({
        file: { name: entry.name, mimeType, sizeBytes: bytes.byteLength },
        encoding: 'base64',
        content: btoa(binary),
      }, { 'cache-control': 'no-store' });
    }
    const headers = {
      'content-type': mimeType,
      'content-length': String(bytes.byteLength),
      'content-disposition': `inline; filename*=UTF-8''${encodeURIComponent(entry.name.split('/').pop() || 'file')}`,
      'cache-control': 'no-store',
      'x-content-type-options': 'nosniff',
      'access-control-allow-origin': '*',
    };
    return new Response(bytes, { status: 200, headers });
  } catch (error) {
    return fail('ZIP_ENTRY_READ_FAILED', String(error?.message || error), 422);
  }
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
