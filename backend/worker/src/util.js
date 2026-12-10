// CloudDrop 通用工具
const enc = new TextEncoder();

export const NO_STORE_CACHE = 'no-store';

export function json(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store',
      ...extraHeaders,
    },
  });
}

export function ok(data = {}, extraHeaders = {}) {
  return json({ ok: true, ...data }, 200, extraHeaders);
}

export function fail(code, message, status = 400, extra = {}) {
  return json({ ok: false, error: { code, message, ...extra } }, status);
}

export const now = () => Date.now();

export function toInt(value, fallback) {
  const n = Number(value);
  return Number.isFinite(n) ? Math.trunc(n) : fallback;
}

export function clampInt(value, min, max, fallback) {
  const n = toInt(value, fallback);
  if (n < min) return min;
  if (n > max) return max;
  return n;
}

export function hex(bytes) {
  const b = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let s = '';
  for (let i = 0; i < b.length; i++) s += b[i].toString(16).padStart(2, '0');
  return s;
}

export function b64url(bytes) {
  const b = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let bin = '';
  const CHUNK = 0x8000;
  for (let i = 0; i < b.length; i += CHUNK) {
    bin += String.fromCharCode.apply(null, b.subarray(i, i + CHUNK));
  }
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function b64urlDecode(str) {
  const s = String(str).replace(/-/g, '+').replace(/_/g, '/');
  const pad = s.length % 4 ? '='.repeat(4 - (s.length % 4)) : '';
  const bin = atob(s + pad);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export async function sha256(data) {
  const bytes = typeof data === 'string' ? enc.encode(data) : data;
  return new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
}

export async function sha256hex(data) {
  return hex(await sha256(data));
}

export function timingSafeEqual(a, b) {
  const x = typeof a === 'string' ? enc.encode(a) : a;
  const y = typeof b === 'string' ? enc.encode(b) : b;
  if (x.length !== y.length) return false;
  let r = 0;
  for (let i = 0; i < x.length; i++) r |= x[i] ^ y[i];
  return r === 0;
}

/** 密码学安全随机 token（默认 32 字节 = 256 bit） */
export function randomToken(bytes = 32) {
  const b = new Uint8Array(bytes);
  crypto.getRandomValues(b);
  return b64url(b);
}

export function randomId(prefix = '') {
  return prefix + crypto.randomUUID().replace(/-/g, '');
}

export function isoOrNull(ms) {
  return typeof ms === 'number' && Number.isFinite(ms) ? new Date(ms).toISOString() : null;
}

/** 从 URLSearchParams / Request 里安全取整数 */
export function queryInt(params, name, fallback, min, max) {
  const raw = params.get(name);
  if (raw === null) return fallback;
  return clampInt(raw, min, max, fallback);
}

export function queryStr(params, name, fallback = '') {
  const raw = params.get(name);
  return raw === null ? fallback : String(raw);
}

/** 日志白名单：绝不打印 token / 密码 / presigned URL / object_key */
export function safeLog(fields) {
  const allowed = ['method', 'path', 'status', 'ms', 'requestId', 'ipHash', 'note'];
  const out = {};
  for (const k of allowed) if (fields[k] !== undefined) out[k] = fields[k];
  console.log(JSON.stringify(out));
}
