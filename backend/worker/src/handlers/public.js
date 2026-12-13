// 公开访问：分享页元数据 + 文件下载；ZIP 在线预览由 Worker 同源代理字节流。
import { getObjectRange, isLocalMode, presignDownloadUrl } from '../r2.js';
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

const TEXT_EXTENSIONS = new Set([
  'txt', 'md', 'markdown', 'json', 'xml', 'csv', 'tsv', 'yaml', 'yml', 'log',
  'ini', 'conf', 'js', 'mjs', 'cjs', 'ts', 'tsx', 'jsx', 'css', 'html', 'htm',
  'kt', 'kts', 'java', 'py', 'sh', 'bash', 'toml', 'properties', 'gradle', 'sql', 'svg',
]);

function utf8CodePointLength(firstByte) {
  return firstByte >= 0xf0 && firstByte <= 0xf4 ? 4
    : firstByte >= 0xe0 && firstByte <= 0xef ? 3
    : firstByte >= 0xc2 && firstByte <= 0xdf ? 2 : 1;
}

function trailingUtf8BytesNeeded(bytes) {
  let lead = bytes.length - 1;
  while (lead >= 0 && (bytes[lead] & 0xc0) === 0x80) lead--;
  if (lead < 0) return 0;
  return Math.max(0, utf8CodePointLength(bytes[lead]) - (bytes.length - lead));
}

const ARCHIVE_EXTENSIONS = /\.(?:zip|apk|jar|docx|xlsx|pptx|odt|ods|odp|epub)$/i;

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
  if (!ARCHIVE_EXTENSIONS.test(file.original_name || '')) return { error: fail('NOT_AN_ARCHIVE', '这个文件不是受支持的压缩格式', 415) };
  const size = Number(file.size_bytes || 0);
  if (!Number.isSafeInteger(size) || size < 22) return { error: fail('INVALID_ARCHIVE', '压缩文件大小无效', 422) };

  // Read only the requested byte ranges. The previous implementation fetched
  // the entire archive into Worker memory for every manifest/entry request,
  // which made large ZIP previews slow and expensive.
  let localBytes = null;
  const readRange = async (start, end) => {
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end < start || end >= size) {
      throw new Error('ZIP_RANGE_INVALID');
    }
    if (!isLocalMode(env)) return getObjectRange(env, file.object_key, start, end);

    // Local development uses a filesystem/R2 emulator without ranged reads.
    // Cache its bytes only for this request; production never takes this path.
    if (!localBytes) {
      const obj = await env.BUCKET.get(file.object_key);
      if (!obj) throw new Error('ZIP_OBJECT_MISSING');
      localBytes = new Uint8Array(await new Response(obj.body).arrayBuffer());
      if (localBytes.byteLength !== size) throw new Error('ZIP_OBJECT_LENGTH_MISMATCH');
    }
    return localBytes.slice(start, end + 1);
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
      aiUrl: entry.directory || entry.encrypted || ![0, 8].includes(entry.method) || entry.uncompressedSize > 16 * 1024 * 1024 ? null : new URL(`${entryBase}/${entry.id}?format=ai`, base).toString(),
      textUrl: !entry.directory && /\.(?:txt|md|markdown|json|xml|csv|yaml|yml|log|html|htm|css|js|mjs|ts|tsx|jsx|java|kt|gradle|properties|toml|ini|sh|bat|py|sql|svg)$/i.test(entry.name)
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

// GET /api/public/share/:token/files/:fileId/content
// Bounded UTF-8 content reader for AI and other non-browser clients.
export async function handlePublicFileContent(request, env, token, fileId) {
  const { col, error } = await loadShare(env, token);
  if (error) return error;

  const file = await env.DB.prepare(
    "SELECT id, object_key, original_name, mime_type, size_bytes, expires_at, status FROM files WHERE id = ?1 AND collection_id = ?2",
  ).bind(fileId, col.id).first();
  if (!file) return fail('FILE_NOT_FOUND', '文件不存在或不属于该分享', 404);
  if (file.status !== 'ready') return fail('FILE_NOT_READY', '文件尚未上传完成', 409);
  if (file.expires_at !== null && file.expires_at !== undefined && file.expires_at <= now()) {
    return fail('FILE_EXPIRED', '该文件已过期', 410);
  }

  const ext = extOf(file.original_name).toLowerCase();
  if (!TEXT_EXTENSIONS.has(ext)) {
    return fail('CONTENT_NOT_TEXT', '该文件不是支持直接读取的 UTF-8 文本格式；请使用 inlineUrl 读取原始文件', 415, {
      inlineUrl: new URL(`/api/public/share/${encodeURIComponent(token)}/files/${encodeURIComponent(fileId)}/download?inline=1`, request.url).toString(),
    });
  }

  const url = new URL(request.url);
  const size = Number(file.size_bytes || 0);
  const offsetRaw = url.searchParams.get('offset') || '0';
  const limitRaw = url.searchParams.get('limit') || String(256 * 1024);
  const offset = Number(offsetRaw);
  const requestedLimit = Number(limitRaw);
  if (!Number.isSafeInteger(offset) || offset < 0 || offset > size) return fail('INVALID_OFFSET', 'offset 必须是文件范围内的非负整数', 400);
  if (!Number.isSafeInteger(requestedLimit) || requestedLimit <= 0) return fail('INVALID_LIMIT', 'limit 必须是正整数', 400);
  const limit = Math.min(requestedLimit, 1024 * 1024);
  const fetchLength = Math.min(Math.max(0, size - offset), limit);

  let bytes = new Uint8Array(0);
  if (fetchLength > 0) {
    if (isLocalMode(env)) {
      const obj = await env.BUCKET.get(file.object_key);
      if (!obj) return fail('OBJECT_MISSING', '存储中的文件不存在', 404);
      const all = new Uint8Array(await new Response(obj.body).arrayBuffer());
      if (all.byteLength !== size) throw new Error('OBJECT_LENGTH_MISMATCH');
      bytes = all.slice(offset, offset + fetchLength);
      // Use the emulator's local bytes only for the few continuation bytes
      // needed to finish a UTF-8 character at the page boundary.
      const extra = trailingUtf8BytesNeeded(bytes);
      if (extra > 0 && offset + bytes.length < size) {
        bytes = all.slice(offset, Math.min(size, offset + fetchLength + extra));
      }
    } else {
      bytes = await getObjectRange(env, file.object_key, offset, offset + fetchLength - 1);
      const extra = trailingUtf8BytesNeeded(bytes);
      if (extra > 0 && offset + bytes.length < size) {
        const extraBytes = await getObjectRange(
          env, file.object_key, offset + bytes.length,
          Math.min(size - 1, offset + bytes.length + extra - 1),
        );
        const combined = new Uint8Array(bytes.length + extraBytes.length);
        combined.set(bytes);
        combined.set(extraBytes, bytes.length);
        bytes = combined;
      }
    }
  }

  // Keep UTF-8 code points intact when a caller reads by byte offset.
  let start = 0;
  if (offset > 0) {
    while (start < Math.min(3, bytes.length) && (bytes[start] & 0xc0) === 0x80) start++;
  }
  let end = bytes.length;
  if (end > start) {
    let lead = end - 1;
    while (lead >= start && (bytes[lead] & 0xc0) === 0x80) lead--;
    if (lead >= start && end - lead < utf8CodePointLength(bytes[lead])) end = lead;
  }

  const content = new TextDecoder('utf-8', { fatal: false }).decode(bytes.subarray(start, end));
  const actualOffset = offset + start;
  const nextOffset = offset + end;
  const truncated = nextOffset < size;
  const format = url.searchParams.get('format');
  if (format === 'text') {
    return new Response(content, {
      status: 200,
      headers: {
        'content-type': 'text/plain; charset=utf-8',
        'cache-control': 'no-store',
        'x-content-type-options': 'nosniff',
        'x-clouddrop-file-size': String(size),
        'x-clouddrop-offset': String(actualOffset),
        'x-clouddrop-next-offset': String(nextOffset),
        'x-clouddrop-truncated': String(truncated),
        'access-control-allow-origin': '*',
      },
    });
  }

  return ok({
    file: { id: file.id, name: file.original_name, mimeType: file.mime_type, sizeBytes: size },
    encoding: 'utf-8',
    offset: actualOffset,
    nextOffset,
    bytesReturned: end - start,
    truncated,
    content,
  }, { 'cache-control': 'no-store' });
}

function publicDownloadDisposition(fileName, inline) {
  const safeName = String(fileName || 'download').replace(/[^\w.\-\u4e00-\u9fff ]+/g, '_');
  return `${inline ? 'inline' : 'attachment'}; filename*=UTF-8''${encodeURIComponent(safeName)}`;
}

function parseSingleByteRange(value, size) {
  const match = /^bytes=(\d*)-(\d*)$/i.exec(String(value || '').trim());
  if (!match || (!match[1] && !match[2]) || size <= 0) return null;
  let start;
  let end;
  if (!match[1]) {
    const suffix = Number(match[2]);
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return null;
    start = Math.max(0, size - suffix);
    end = size - 1;
  } else {
    start = Number(match[1]);
    end = match[2] ? Number(match[2]) : size - 1;
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end < start) return null;
    if (start >= size) return null;
    end = Math.min(end, size - 1);
  }
  return { start, end };
}

function publicDownloadResponse(source, file, inline, cacheStatus) {
  const headers = new Headers(source.headers);
  headers.set('content-type', headers.get('content-type') || file.mime_type || 'application/octet-stream');
  headers.set('content-disposition', publicDownloadDisposition(file.original_name, inline));
  headers.set('accept-ranges', 'bytes');
  headers.set('cache-control', 'no-store');
  headers.set('x-content-type-options', 'nosniff');
  headers.set('access-control-allow-origin', '*');
  if (cacheStatus) headers.set('x-clouddrop-edge-cache', cacheStatus);
  return new Response(source.body, { status: source.status, statusText: source.statusText, headers });
}

/**
 * Private per-Worker edge cache for public-share downloads.
 * Share/file authorization is checked before every cache lookup, so revoking a
 * share or expiring a file takes effect immediately even while bytes remain cached.
 */
async function handleEdgeCachedDownload(request, env, col, file, inline, ctx) {
  const cache = globalThis.caches?.default;
  // Cache API has no effect on workers.dev. Keep it explicitly disabled unless
  // the API is also reachable through a custom-domain/zone route.
  if (String(env.PUBLIC_EDGE_CACHE_ENABLED || '0') !== '1' || !cache || isLocalMode(env) || !ctx || typeof ctx.waitUntil !== 'function') return null;

  const size = Number(file.size_bytes || 0);
  const maxBytes = Number(env.PUBLIC_EDGE_CACHE_MAX_BYTES || 128 * 1024 * 1024);
  if (!Number.isSafeInteger(size) || size <= 0 || !Number.isSafeInteger(maxBytes) || size > maxBytes) return null;

  const configuredTtl = Number(env.PUBLIC_EDGE_CACHE_TTL_SECONDS || 21600);
  if (!Number.isSafeInteger(configuredTtl) || configuredTtl <= 0) return null;
  const expiryTimes = [file.expires_at, col.expires_at]
    .filter((value) => value !== null && value !== undefined)
    .map(Number)
    .filter((value) => Number.isFinite(value) && value > 0);
  const secondsToExpiry = expiryTimes.length
    ? Math.floor((Math.min(...expiryTimes) - now()) / 1000)
    : configuredTtl;
  const ttl = Math.min(configuredTtl, secondsToExpiry);
  if (ttl <= 0) return null;

  // The object ID is immutable for a completed upload. The synthetic host
  // creates a stable key independent of the short-lived B2 presigned URL.
  const cacheUrl = new URL(request.url);
  cacheUrl.pathname = `/__clouddrop-internal-cache/objects/${encodeURIComponent(file.id)}`;
  cacheUrl.search = '';
  const cacheKey = new Request(cacheUrl.toString());
  const rangeHeader = request.headers.get('range');
  if (rangeHeader && request.headers.has('if-range')) return null;

  try {
    const lookup = rangeHeader
      ? new Request(cacheKey.url, { headers: { range: rangeHeader } })
      : cacheKey;
    const cached = await cache.match(lookup);
    if (cached) return publicDownloadResponse(cached, file, inline, 'HIT');

    const signedUrl = await presignDownloadUrl(env, file.object_key, file.original_name, false);
    const populate = async () => {
      const origin = await fetch(signedUrl, { method: 'GET', redirect: 'follow' });
      if (!origin.ok || origin.status !== 200 || !origin.body) {
        await origin.body?.cancel();
        return;
      }
      const headers = new Headers(origin.headers);
      headers.delete('content-disposition');
      headers.set('content-type', headers.get('content-type') || file.mime_type || 'application/octet-stream');
      headers.set('content-length', headers.get('content-length') || String(size));
      headers.set('accept-ranges', 'bytes');
      headers.set('cache-control', `public, max-age=${ttl}`);
      const cacheable = new Response(origin.body, { status: 200, headers });
      await cache.put(cacheKey, cacheable);
    };

    if (rangeHeader) {
      const range = parseSingleByteRange(rangeHeader, size);
      if (!range) return null;
      const bytes = await getObjectRange(env, file.object_key, range.start, range.end);
      ctx.waitUntil(populate().catch(() => {}));
      return new Response(bytes, {
        status: 206,
        headers: {
          'content-type': file.mime_type || 'application/octet-stream',
          'content-length': String(bytes.byteLength),
          'content-range': `bytes ${range.start}-${range.end}/${size}`,
          'accept-ranges': 'bytes',
          'content-disposition': publicDownloadDisposition(file.original_name, inline),
          'cache-control': 'no-store',
          'x-content-type-options': 'nosniff',
          'access-control-allow-origin': '*',
          'x-clouddrop-edge-cache': 'MISS',
        },
      });
    }

    const origin = await fetch(signedUrl, { method: 'GET', redirect: 'follow' });
    if (!origin.ok || origin.status !== 200) return publicDownloadResponse(origin, file, inline, 'BYPASS');
    const headers = new Headers(origin.headers);
    headers.delete('content-disposition');
    headers.set('content-type', headers.get('content-type') || file.mime_type || 'application/octet-stream');
    headers.set('content-length', headers.get('content-length') || String(size));
    headers.set('accept-ranges', 'bytes');
    headers.set('cache-control', `public, max-age=${ttl}`);
    const cacheable = new Response(origin.body, { status: 200, headers });
    ctx.waitUntil(cache.put(cacheKey, cacheable.clone()).catch(() => {}));
    return publicDownloadResponse(cacheable, file, inline, 'MISS');
  } catch {
    // A cache failure must never prevent the existing direct-download path.
    return null;
  }
}

// GET /api/public/share/:token/files/:fileId/download
export async function handlePublicDownload(request, env, token, fileId, ctx) {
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
  const cached = await handleEdgeCachedDownload(request, env, col, file, inline, ctx);
  if (cached) return cached;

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
    if (range && !ifRange) {
      const parsedRange = parseSingleByteRange(range, Number(file.size_bytes || 0));
      if (parsedRange) {
        const bytes = await getObjectRange(env, file.object_key, parsedRange.start, parsedRange.end);
        return publicDownloadResponse(new Response(bytes, {
          status: 206,
          headers: {
            'content-type': file.mime_type || 'application/octet-stream',
            'content-length': String(bytes.byteLength),
            'content-range': `bytes ${parsedRange.start}-${parsedRange.end}/${Number(file.size_bytes || 0)}`,
            'accept-ranges': 'bytes',
          },
        }), file, true, 'BYPASS');
      }
    }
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
