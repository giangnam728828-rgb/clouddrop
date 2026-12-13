// Backblaze B2 访问层：S3 兼容 API（真实模式） + 本地开发模式（wrangler dev，使用本地 R2 模拟绑定）
import { presign, signRequest } from './sigv4.js';
import { MiB } from './parts.js';

export function b2Config(env) {
  const endpoint = String(env.B2_ENDPOINT || '').trim();
  const region = String(env.B2_REGION || '').trim();
  const accessKeyId = env.B2_ACCESS_KEY_ID;
  const secretAccessKey = env.B2_SECRET_ACCESS_KEY;
  const bucket = env.B2_BUCKET_NAME || 'clouddrop-files';

  if (!endpoint || !region) throw new Error('B2_ENDPOINT_OR_REGION_MISSING');
  if (!accessKeyId || !secretAccessKey) throw new Error('B2_CREDENTIALS_MISSING');

  let parsed;
  try {
    parsed = new URL(endpoint.includes('://') ? endpoint : `https://${endpoint}`);
  } catch {
    throw new Error('B2_ENDPOINT_INVALID');
  }
  const expectedHost = `s3.${region}.backblazeb2.com`;
  if (parsed.protocol !== 'https:' || parsed.host !== expectedHost || parsed.pathname !== '/' || parsed.search) {
    throw new Error('B2_ENDPOINT_REGION_MISMATCH');
  }
  return { host: parsed.host, region, accessKeyId, secretAccessKey, bucket };
}

/** 本地开发模式：DEV_LOCAL_R2=1 时用本地 R2 模拟绑定模拟分片（生产必须为 0） */
export function isLocalMode(env) {
  return String(env.DEV_LOCAL_R2 || '0') === '1';
}

export function objectPath(env, key) {
  const cfg = b2Config(env);
  return `/${cfg.bucket}/${key}`;
}

/** 把对象键前缀规范化，防止路径穿越 */
export function safeObjectKey(fileId, originalName) {
  const ext = (() => {
    const i = String(originalName || '').lastIndexOf('.');
    if (i <= 0 || i === String(originalName).length - 1) return '';
    const raw = String(originalName).slice(i + 1).toLowerCase();
    return /^[a-z0-9]{1,10}$/.test(raw) ? '.' + raw : '';
  })();
  return `objects/${fileId}${ext}`;
}

async function s3Fetch(env, { method, key, query = {}, body = null, headers = {} }) {
  const cfg = b2Config(env);
  const path = `/${cfg.bucket}/${key}`;
  const signed = await signRequest({
    host: cfg.host,
    path,
    method,
    query,
    body,
    headers,
    accessKeyId: cfg.accessKeyId,
    secretAccessKey: cfg.secretAccessKey,
    region: cfg.region,
  });
  const init = { method, headers: signed.headers };
  if (method !== 'GET' && method !== 'HEAD' && body != null) init.body = signed.body;
  return fetch(signed.url, init);
}

function xmlValue(xml, tag) {
  const re = new RegExp(`<(?:[\\w.-]+:)?${tag}>([\\s\\S]*?)</(?:[\\w.-]+:)?${tag}>`);
  const m = re.exec(String(xml || ''));
  return m ? m[1].trim() : null;
}

function xmlBlocks(xml, tag) {
  const re = new RegExp(`<(?:[\\w.-]+:)?${tag}>([\\s\\S]*?)</(?:[\\w.-]+:)?${tag}>`, 'g');
  const out = [];
  let m;
  const text = String(xml || '');
  while ((m = re.exec(text))) out.push(m[1]);
  return out;
}

function xmlEscape(str) {
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

export async function createMultipart(env, key, mimeType) {
  const res = await s3Fetch(env, {
    method: 'POST',
    key,
    query: { uploads: '' },
    headers: mimeType ? { 'content-type': mimeType } : {},
  });
  const text = await res.text();
  if (!res.ok) {
    throw new Error(`CREATE_MULTIPART_FAILED ${res.status} ${text.slice(0, 400)}`);
  }
  const uploadId = xmlValue(text, 'UploadId');
  if (!uploadId) throw new Error('CREATE_MULTIPART_NO_UPLOAD_ID');
  return uploadId;
}

export async function putObject(env, key, body, mimeType) {
  const res = await s3Fetch(env, {
    method: 'PUT',
    key,
    body,
    headers: mimeType ? { 'content-type': mimeType } : {},
  });
  if (!res.ok) throw new Error(`PUT_OBJECT_FAILED ${res.status}`);
  return res.headers.get('etag');
}

/** 列出已上传分片（分页拉全） */
export async function listParts(env, key, uploadId) {
  const collected = [];
  let marker = 0;
  for (let guard = 0; guard < 50; guard++) {
    const res = await s3Fetch(env, {
      method: 'GET',
      key,
      query: { uploadId, 'max-parts': '1000', 'part-number-marker': String(marker) },
    });
    const text = await res.text();
    if (!res.ok) throw new Error(`LIST_PARTS_FAILED ${res.status} ${text.slice(0, 300)}`);
    if (xmlValue(text, 'IsTruncated') === 'true' || /<IsTruncated>\s*true\s*</i.test(text)) {
      // 继续
    }
    for (const block of xmlBlocks(text, 'Part')) {
      const partNumber = Number(xmlValue(block, 'PartNumber'));
      const etag = xmlValue(block, 'ETag');
      const size = Number(xmlValue(block, 'Size'));
      if (Number.isFinite(partNumber) && etag) {
        collected.push({ partNumber, etag: etag.replace(/^"|"$/g, ''), size });
      }
    }
    const truncated = /<IsTruncated>\s*true\s*</i.test(text) || xmlValue(text, 'IsTruncated') === 'true';
    if (!truncated) break;
    const next = Number(xmlValue(text, 'NextPartNumberMarker'));
    if (!Number.isFinite(next) || next === marker) break;
    marker = next;
  }
  return collected.sort((a, b) => a.partNumber - b.partNumber);
}

export async function completeMultipart(env, key, uploadId, parts) {
  const body =
    '<CompleteMultipartUpload xmlns="http://s3.amazonaws.com/doc/2006-03-01/">' +
    parts
      .map(
        (p) =>
          `<Part><ETag>${xmlEscape(String(p.etag).replace(/^"|"$/g, ''))}</ETag><PartNumber>${Number(
            p.partNumber,
          )}</PartNumber></Part>`,
      )
      .join('') +
    '</CompleteMultipartUpload>';
  const res = await s3Fetch(env, {
    method: 'POST',
    key,
    query: { uploadId },
    body,
    headers: { 'content-type': 'application/xml' },
  });
  const text = await res.text();
  if (!res.ok) throw new Error(`COMPLETE_MULTIPART_FAILED ${res.status} ${text.slice(0, 400)}`);
  return text;
}

export async function abortMultipart(env, key, uploadId) {
  const res = await s3Fetch(env, { method: 'DELETE', key, query: { uploadId } });
  if (!res.ok && res.status !== 404) {
    const text = await res.text().catch(() => '');
    throw new Error(`ABORT_MULTIPART_FAILED ${res.status} ${text.slice(0, 200)}`);
  }
  return true;
}

export async function deleteObject(env, key) {
  const res = await s3Fetch(env, { method: 'DELETE', key });
  if (!res.ok && res.status !== 404) throw new Error(`DELETE_OBJECT_FAILED ${res.status}`);
  return true;
}

export async function headObject(env, key) {
  const res = await s3Fetch(env, { method: 'HEAD', key });
  if (!res.ok) return null;
  return {
    size: Number(res.headers.get('content-length') || 0),
    etag: res.headers.get('etag'),
    contentType: res.headers.get('content-type'),
  };
}

/** 生成上传分片的预签名 URL（15 分钟） */
export async function presignPartUrl(env, key, uploadId, partNumber) {
  if (isLocalMode(env)) return null; // 本地模式走 Worker 自己的 /api/dev/put
  const cfg = b2Config(env);
  const ttl = Number(env.UPLOAD_URL_TTL_SECONDS || 900);
  return presign({
    host: cfg.host,
    path: `/${cfg.bucket}/${key}`,
    method: 'PUT',
    query: { partNumber: String(partNumber), uploadId },
    accessKeyId: cfg.accessKeyId,
    secretAccessKey: cfg.secretAccessKey,
    region: cfg.region,
    expiresIn: ttl,
  });
}

/** 通过 Worker 端 SigV4 Authorization 读取完整对象，不使用预签名 URL 或 Range。 */
export async function getObjectBytes(env, key, maxBytes = 64 * 1024 * 1024) {
  const response = await s3Fetch(env, { method: 'GET', key });
  if (!response.ok) {
    const detail = await response.text().catch(() => '');
    throw new Error(`OBJECT_GET_FAILED ${response.status} ${detail.slice(0, 160)}`);
  }
  const declared = Number(response.headers.get('content-length') || 0);
  if (declared > maxBytes) {
    await response.body?.cancel();
    throw new Error(`OBJECT_TOO_LARGE ${declared} ${maxBytes}`);
  }
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (bytes.byteLength > maxBytes) throw new Error(`OBJECT_TOO_LARGE ${bytes.byteLength} ${maxBytes}`);
  if (declared && bytes.byteLength !== declared) throw new Error('OBJECT_LENGTH_MISMATCH');
  return bytes;
}

/** 从 B2 对象读取闭区间字节范围，供 ZIP 中央目录和单文件按需提取使用。 */
export async function getObjectRange(env, key, start, end) {
  const first = Number(start);
  const last = Number(end);
  if (!Number.isSafeInteger(first) || !Number.isSafeInteger(last) || first < 0 || last < first) {
    throw new Error('INVALID_OBJECT_RANGE');
  }

  // Do not include Range in the SigV4 signed-header list. Some S3-compatible
  // gateways normalize the Range header before signature verification, causing
  // SignatureDoesNotMatch even though the byte-range itself is valid.
  // A host-only presigned GET still authenticates the object request; Range is
  // an ordinary, unsigned request header and is applied by the object store.
  const cfg = b2Config(env);
  const url = await presign({
    host: cfg.host,
    path: `/${cfg.bucket}/${key}`,
    method: 'GET',
    accessKeyId: cfg.accessKeyId,
    secretAccessKey: cfg.secretAccessKey,
    region: cfg.region,
    expiresIn: 60,
  });
  const response = await fetch(url, {
    method: 'GET',
    headers: { range: `bytes=${first}-${last}` },
    redirect: 'follow',
  });
  if (response.status !== 206) {
    const detail = await response.text().catch(() => '');
    throw new Error(`OBJECT_RANGE_FAILED ${response.status} ${detail.slice(0, 160)}`);
  }
  const contentRange = response.headers.get('content-range') || '';
  const match = /^bytes (\\d+)-(\\d+)\\/(\\d+|\\*)$/i.exec(contentRange);
  if (match && (Number(match[1]) !== first || Number(match[2]) !== last)) {
    await response.body?.cancel();
    throw new Error('OBJECT_RANGE_HEADER_MISMATCH');
  }
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (bytes.byteLength !== last - first + 1) throw new Error('OBJECT_RANGE_LENGTH_MISMATCH');
  return bytes;
}

/** 生成下载的预签名 URL（1 小时） */
export async function presignDownloadUrl(env, key, fileName, inline) {
  if (isLocalMode(env)) return null;
  const cfg = b2Config(env);
  const ttl = Number(env.DOWNLOAD_URL_TTL_SECONDS || 3600);
  const safeName = String(fileName || 'download').replace(/[^\w.\-\u4e00-\u9fff ]+/g, '_');
  const disposition = `${inline ? 'inline' : 'attachment'}; filename*=UTF-8''${encodeURIComponent(safeName)}`;
  return presign({
    host: cfg.host,
    path: `/${cfg.bucket}/${key}`,
    method: 'GET',
    query: { 'response-content-disposition': disposition },
    accessKeyId: cfg.accessKeyId,
    secretAccessKey: cfg.secretAccessKey,
    region: cfg.region,
    expiresIn: ttl,
  });
}

// ---------------- 本地开发模式（真实字节流，不是假成功） ----------------

export function localPartKey(sessionId, partNumber) {
  return `__parts__/${sessionId}/${String(partNumber).padStart(5, '0')}`;
}

export async function localPutPart(env, sessionId, partNumber, request) {
  const key = localPartKey(sessionId, partNumber);
  let digestHex = null;
  let body = request.body;
  // crypto.DigestStream 只在 workerd 里存在；Node 环境下退化为按大小生成 ETag
  if (typeof crypto.DigestStream === 'function') {
    try {
      const [a, b] = request.body.tee();
      body = a;
      const ds = new crypto.DigestStream('SHA-256');
      b.pipeTo(ds).catch(() => {});
      const digest = await ds.digest;
      digestHex = Array.from(new Uint8Array(digest))
        .map((x) => x.toString(16).padStart(2, '0'))
        .join('');
    } catch {
      digestHex = null;
    }
  }
  const obj = await env.BUCKET.put(key, body, {
    httpMetadata: { contentType: 'application/octet-stream' },
  });
  const etag = digestHex || `local-${obj?.size ?? 0}-${partNumber}`;
  const stored = await env.BUCKET.head(key);
  return { etag, size: Number(stored?.size || obj?.size || 0) };
}

/** 本地模式合并分片：流式拼接，内存恒定 */
export async function localCompleteMultipart(env, sessionId, key, partNumbers) {
  const stream = new ReadableStream({
    async start(controller) {
      for (const pn of partNumbers) {
        const obj = await env.BUCKET.get(localPartKey(sessionId, pn));
        if (!obj) {
          controller.error(new Error(`LOCAL_PART_MISSING ${pn}`));
          return;
        }
        const reader = obj.body.getReader();
        try {
          while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            controller.enqueue(value);
          }
        } finally {
          reader.releaseLock();
        }
      }
      controller.close();
    },
  });
  await env.BUCKET.put(key, stream);
  await localDeleteParts(env, sessionId, partNumbers);
  return true;
}

export async function localDeleteParts(env, sessionId, partNumbers) {
  for (const pn of partNumbers) {
    try {
      await env.BUCKET.delete(localPartKey(sessionId, pn));
    } catch {
      /* 忽略清理失败 */
    }
  }
}

export async function localDeleteAllParts(env, sessionId) {
  try {
    const listed = await env.BUCKET.list({ prefix: `__parts__/${sessionId}/`, limit: 1000 });
    for (const obj of listed.objects || []) await env.BUCKET.delete(obj.key);
  } catch {
    /* 忽略 */
  }
}

export const PART_STREAM_CHUNK = 8 * MiB;
