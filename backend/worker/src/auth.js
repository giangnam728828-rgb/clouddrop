// 管理员认证：PBKDF2 密码校验 + HMAC 会话令牌 + D1 会话表（支持即时登出）
import { b64url, b64urlDecode, fail, sha256hex, timingSafeEqual } from './util.js';

const enc = new TextEncoder();
// Cloudflare Workers 的 WebCrypto 实现把 PBKDF2 迭代次数硬上限压到 100000，
// 超过会抛 OperationError（Node 上无此限制）。因此生产默认值取 100000。
export const DEFAULT_ITERATIONS = 100000;

async function pbkdf2(password, salt, iterations) {
  const key = await crypto.subtle.importKey('raw', enc.encode(password), 'PBKDF2', false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits(
    { name: 'PBKDF2', salt, iterations, hash: 'SHA-256' },
    key,
    256,
  );
  return new Uint8Array(bits);
}

/** 生成可存进 Worker Secret 的密码哈希： pbkdf2$sha256$<iter>$<saltB64url>$<hashB64url> */
export async function hashPassword(password, { iterations = DEFAULT_ITERATIONS, salt } = {}) {
  const s = salt || crypto.getRandomValues(new Uint8Array(16));
  const bits = await pbkdf2(password, s, iterations);
  return `pbkdf2$sha256$${iterations}$${b64url(s)}$${b64url(bits)}`;
}

export async function verifyPassword(password, stored) {
  const parts = String(stored || '').split('$');
  if (parts.length !== 5 || parts[0] !== 'pbkdf2' || parts[1] !== 'sha256') return false;
  const iterations = Number(parts[2]);
  if (!Number.isFinite(iterations) || iterations < 1000) return false;
  let salt;
  let expected;
  try {
    salt = b64urlDecode(parts[3]);
    expected = b64urlDecode(parts[4]);
  } catch {
    return false;
  }
  const actual = await pbkdf2(password, salt, iterations);
  return timingSafeEqual(actual, expected);
}

async function hmacSign(secret, data) {
  const key = await crypto.subtle.importKey('raw', enc.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const sig = await crypto.subtle.sign('HMAC', key, enc.encode(data));
  return b64url(new Uint8Array(sig));
}

export async function issueToken(env, sid, ttlSeconds) {
  const iat = Date.now();
  const ttl = Number.isFinite(ttlSeconds) && ttlSeconds > 0 ? ttlSeconds : 2592000;
  const exp = iat + ttl * 1000;
  const payload = b64url(enc.encode(JSON.stringify({ sid, iat, exp, v: 1 })));
  const sig = await hmacSign(env.SESSION_SECRET, payload);
  return { token: `v1.${payload}.${sig}`, iat, exp };
}

export async function parseToken(env, token) {
  const m = /^v1\.([A-Za-z0-9_-]+)\.([A-Za-z0-9_-]+)$/.exec(String(token || ''));
  if (!m) return null;
  const expected = await hmacSign(env.SESSION_SECRET, m[1]);
  if (!timingSafeEqual(expected, m[2])) return null;
  let payload;
  try {
    payload = JSON.parse(new TextDecoder().decode(b64urlDecode(m[1])));
  } catch {
    return null;
  }
  if (!payload || typeof payload.exp !== 'number' || payload.exp < Date.now()) return null;
  if (typeof payload.sid !== 'string' || !payload.sid) return null;
  return payload;
}

/** 管理员鉴权中间件：返回 { session } 或 { error: Response } */
export async function requireAdmin(request, env) {
  const header = request.headers.get('authorization') || '';
  const m = /^Bearer\s+(\S+)$/i.exec(header);
  if (!m) return { error: fail('UNAUTHORIZED', '需要管理员登录', 401) };
  const token = m[1];
  const payload = await parseToken(env, token);
  if (!payload) return { error: fail('UNAUTHORIZED', '登录已过期，请重新登录', 401) };
  const tokenHash = await sha256hex(token);
  const row = await env.DB.prepare('SELECT id, expires_at, revoked_at FROM sessions WHERE token_hash = ?1')
    .bind(tokenHash)
    .first();
  if (!row) return { error: fail('UNAUTHORIZED', '会话无效，请重新登录', 401) };
  if (row.revoked_at) return { error: fail('UNAUTHORIZED', '会话已登出，请重新登录', 401) };
  if (row.expires_at <= Date.now()) return { error: fail('UNAUTHORIZED', '会话已过期，请重新登录', 401) };
  return { session: row, tokenHash };
}

/** 计算 IP 哈希（单向，不保存原始 IP） */
export async function hashIp(env, ip) {
  const salt = env.IP_HASH_SALT || 'clouddrop-default-salt';
  return (await sha256hex(`${salt}|${ip || 'unknown'}`)).slice(0, 32);
}
