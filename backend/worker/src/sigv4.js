// AWS Signature V4（自研，零依赖）。R2 与 S3 兼容。
// 支持两种用法：
//   1) presign()     —— 生成预签名 URL（上传/下载直连 R2）
//   2) signRequest() —— 给 Worker 自己调用 S3 API 的请求签名
import { hex, sha256hex } from './util.js';

const enc = new TextEncoder();

/** RFC3986 编码（SigV4 要求 %20 而不是 +，且 '*' 不豁免） */
export function rfc3986(str) {
  return encodeURIComponent(String(str)).replace(/[!'()*]/g, (c) => '%' + c.charCodeAt(0).toString(16).toUpperCase());
}

/** 把 /bucket/a b/c.txt 编码成 RFC3986 单次编码路径（S3 不做二次编码） */
export function encodePath(path) {
  return String(path)
    .split('/')
    .map((seg) => rfc3986(seg))
    .join('/');
}

export function amzDate(date = new Date()) {
  const p = (n) => String(n).padStart(2, '0');
  return (
    `${date.getUTCFullYear()}${p(date.getUTCMonth() + 1)}${p(date.getUTCDate())}` +
    `T${p(date.getUTCHours())}${p(date.getUTCMinutes())}${p(date.getUTCSeconds())}Z`
  );
}

async function hmac(key, msg) {
  const raw = typeof key === 'string' ? enc.encode(key) : key;
  const ck = await crypto.subtle.importKey('raw', raw, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const data = typeof msg === 'string' ? enc.encode(msg) : msg;
  return new Uint8Array(await crypto.subtle.sign('HMAC', ck, data));
}

async function signingKey(secret, dateStamp, region, service) {
  const kDate = await hmac('AWS4' + secret, dateStamp);
  const kRegion = await hmac(kDate, region);
  const kService = await hmac(kRegion, service);
  return hmac(kService, 'aws4_request');
}

/** 规范化查询串：按 key 再按 value 排序，全部 RFC3986 编码 */
export function canonicalQuery(params = {}) {
  const pairs = [];
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null) continue;
    pairs.push([rfc3986(k), rfc3986(String(v))]);
  }
  pairs.sort((a, b) => {
    if (a[0] !== b[0]) return a[0] < b[0] ? -1 : 1;
    if (a[1] !== b[1]) return a[1] < b[1] ? -1 : 1;
    return 0;
  });
  return pairs.map(([k, v]) => `${k}=${v}`).join('&');
}

/**
 * 生成预签名 URL。
 * 注意：预签名请求的 payload hash 固定为 UNSIGNED-PAYLOAD（S3 规定）。
 */
export async function presign(opts) {
  const {
    host,
    path,
    method = 'GET',
    query = {},
    accessKeyId,
    secretAccessKey,
    region = 'auto',
    service = 's3',
    expiresIn = 900,
    date = new Date(),
  } = opts;

  const stamp = amzDate(date);
  const dateStamp = stamp.slice(0, 8);
  const scope = `${dateStamp}/${region}/${service}/aws4_request`;
  const params = {
    ...query,
    'X-Amz-Algorithm': 'AWS4-HMAC-SHA256',
    'X-Amz-Credential': `${accessKeyId}/${scope}`,
    'X-Amz-Date': stamp,
    'X-Amz-Expires': String(expiresIn),
    'X-Amz-SignedHeaders': 'host',
  };
  const cq = canonicalQuery(params);
  const canonicalUri = encodePath(path);
  const canonicalRequest = [
    method,
    canonicalUri,
    cq,
    `host:${host}\n`,
    'host',
    'UNSIGNED-PAYLOAD',
  ].join('\n');
  const stringToSign = ['AWS4-HMAC-SHA256', stamp, scope, await sha256hex(canonicalRequest)].join('\n');
  const key = await signingKey(secretAccessKey, dateStamp, region, service);
  const signature = hex(await hmac(key, stringToSign));
  return `https://${host}${canonicalUri}?${cq}&X-Amz-Signature=${signature}`;
}

/** 给发往 S3 的真实请求签名（含 body 时对 body 做 SHA256） */
export async function signRequest(opts) {
  const {
    host,
    path,
    method = 'GET',
    query = {},
    headers = {},
    body = null,
    accessKeyId,
    secretAccessKey,
    region = 'auto',
    service = 's3',
    date = new Date(),
  } = opts;

  const stamp = amzDate(date);
  const dateStamp = stamp.slice(0, 8);
  const scope = `${dateStamp}/${region}/${service}/aws4_request`;
  const bodyBytes = body == null ? new Uint8Array(0) : typeof body === 'string' ? enc.encode(body) : body;
  const payloadHash = await sha256hex(bodyBytes);

  const merged = { ...headers, host, 'x-amz-content-sha256': payloadHash, 'x-amz-date': stamp };
  const lower = {};
  for (const [k, v] of Object.entries(merged)) if (v !== undefined && v !== null) lower[k.toLowerCase()] = String(v).trim();
  const names = Object.keys(lower).sort();
  const canonicalHeaders = names.map((n) => `${n}:${lower[n]}\n`).join('');
  const signedHeaders = names.join(';');

  const cq = canonicalQuery(query);
  const canonicalUri = encodePath(path);
  const canonicalRequest = [method, canonicalUri, cq, canonicalHeaders, signedHeaders, payloadHash].join('\n');
  const stringToSign = ['AWS4-HMAC-SHA256', stamp, scope, await sha256hex(canonicalRequest)].join('\n');
  const key = await signingKey(secretAccessKey, dateStamp, region, service);
  const signature = hex(await hmac(key, stringToSign));

  const outHeaders = { ...lower };
  outHeaders.authorization =
    `AWS4-HMAC-SHA256 Credential=${accessKeyId}/${scope}, SignedHeaders=${signedHeaders}, Signature=${signature}`;

  return { url: `https://${host}${canonicalUri}${cq ? '?' + cq : ''}`, headers: outHeaders, body: bodyBytes };
}
