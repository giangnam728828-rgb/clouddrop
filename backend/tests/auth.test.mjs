import { test } from 'node:test';
import assert from 'node:assert/strict';
import { hashPassword, verifyPassword, issueToken, parseToken, hashIp } from '../worker/src/auth.js';
import { randomToken, sha256hex, timingSafeEqual, b64urlDecode, b64url } from '../worker/src/util.js';

const env = { SESSION_SECRET: 'test-secret-do-not-use-in-prod', IP_HASH_SALT: 'salt' };

test('密码：PBKDF2 哈希可校验，错误密码被拒', async () => {
  const stored = await hashPassword('S3cret!密码');
  assert.match(stored, /^pbkdf2\$sha256\$210000\$/);
  assert.equal(await verifyPassword('S3cret!密码', stored), true);
  assert.equal(await verifyPassword('wrong', stored), false);
  assert.equal(await verifyPassword('', stored), false);
});

test('密码：每次加盐不同，结果不同', async () => {
  const a = await hashPassword('same');
  const b = await hashPassword('same');
  assert.notEqual(a, b);
  assert.equal(await verifyPassword('same', a), true);
  assert.equal(await verifyPassword('same', b), true);
});

test('密码：格式损坏时安全失败', async () => {
  for (const bad of ['', 'plain', 'pbkdf2$sha256$x$y$z', 'pbkdf2$sha1$210000$AA$BB', null, undefined]) {
    assert.equal(await verifyPassword('whatever', bad), false);
  }
});

test('会话令牌：签发→校验，篡改被拒', async () => {
  const { token, exp } = await issueToken(env, 'sid-1', 3600);
  assert.match(token, /^v1\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/);
  assert.ok(exp > Date.now());
  const payload = await parseToken(env, token);
  assert.equal(payload.sid, 'sid-1');

  const parts = token.split('.');
  const tampered = `${parts[0]}.${parts[1]}.${parts[2].slice(0, -2)}AA`;
  assert.equal(await parseToken(env, tampered), null);

  const forgedPayload = b64url(new TextEncoder().encode(JSON.stringify({ sid: 'evil', iat: Date.now(), exp: Date.now() + 1e6 })));
  assert.equal(await parseToken(env, `v1.${forgedPayload}.${parts[2]}`), null);
  assert.equal(await parseToken({ SESSION_SECRET: 'other-secret' }, token), null);
});

test('会话令牌：过期即失效', async () => {
  const now = Date.now();
  const payload = b64url(
    new TextEncoder().encode(JSON.stringify({ sid: 'sid-2', iat: now - 2000, exp: now - 1000, v: 1 })),
  );
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(env.SESSION_SECRET),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  const signature = b64url(new Uint8Array(await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(payload))));
  assert.equal(await parseToken(env, `v1.${payload}.${signature}`), null);
});

test('会话令牌：畸形输入不抛异常', async () => {
  for (const bad of ['', 'v1', 'v1.a', 'v1.a.b', 'v2.a.b', null, undefined, 'x'.repeat(500)]) {
    assert.equal(await parseToken(env, bad), null);
  }
});

test('随机 token：256 bit 且不重复', () => {
  const a = randomToken(32);
  const b = randomToken(32);
  assert.notEqual(a, b);
  assert.equal(b64urlDecode(a).length, 32);
  assert.ok(a.length >= 43);
});

test('哈希与恒定时间比较', async () => {
  const h1 = await sha256hex('abc');
  const h2 = await sha256hex('abc');
  assert.equal(h1, h2);
  assert.equal(h1.length, 64);
  assert.equal(timingSafeEqual(h1, h2), true);
  assert.equal(timingSafeEqual(h1, await sha256hex('abd')), false);
  assert.equal(timingSafeEqual('a', 'ab'), false);
});

test('IP 哈希：同一 IP 稳定、不同 IP 不同', async () => {
  const a = await hashIp(env, '1.2.3.4');
  const b = await hashIp(env, '1.2.3.4');
  const c = await hashIp(env, '1.2.3.5');
  assert.equal(a, b);
  assert.notEqual(a, c);
  assert.equal(a.length, 32);
});
