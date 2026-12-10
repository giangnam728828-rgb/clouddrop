#!/usr/bin/env node
// CloudDrop 后端端到端测试（真实 SQLite + 真实文件字节流 + 真实 HTTP 语义）
// 用法：
//   node scripts/e2e.mjs                 # 默认 140MiB（强制多分片）
//   node scripts/e2e.mjs --size 524288000 # 500MB
//   node scripts/e2e.mjs --size 1073741824 # 1GB
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { Readable } from 'node:stream';
import { fileURLToPath } from 'node:url';
import { createEnv } from '../tests/lib/env.mjs';

const backendDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const args = process.argv.slice(2);
const argOf = (n, d) => {
  const i = args.indexOf(n);
  return i >= 0 && args[i + 1] ? args[i + 1] : d;
};

const MiB = 1024 * 1024;
const sizeBytes = Number(argOf('--size', String(140 * MiB)));
const workDir = argOf('--work', path.join('/tmp', `clouddrop-e2e-${sizeBytes}`));
const origin = 'http://local.test';
const dataDir = path.join(workDir, 'data');

fs.rmSync(workDir, { recursive: true, force: true });
fs.mkdirSync(dataDir, { recursive: true });

const env = await createEnv({
  backendDir,
  dataDir,
  fresh: true,
  overrides: { DEV_LOCAL_R2: '1', ADMIN_PASSWORD_HASH: await devPasswordHash() },
});
const worker = (await import('../worker/src/index.js')).default;

async function devPasswordHash() {
  const { hashPassword } = await import('../worker/src/auth.js');
  return hashPassword('clouddrop-dev-2026', { iterations: 21000 });
}

const results = [];
let currentSection = '';

function section(name) {
  currentSection = name;
  console.log(`\n── ${name} ──`);
}

function ok(name, extra = '') {
  results.push({ name, ok: true, section: currentSection });
  console.log(`  ✓ ${name}${extra ? '  ' + extra : ''}`);
}

function bad(name, detail = '') {
  results.push({ name, ok: false, section: currentSection, detail });
  console.log(`  ✗ ${name}${detail ? '  ' + detail : ''}`);
}

function expect(name, cond, detail = '') {
  if (cond) ok(name);
  else bad(name, detail);
}

async function call(method, p, { token, body, headers = {} } = {}) {
  const h = { ...headers };
  if (token) h.authorization = `Bearer ${token}`;
  let payload;
  if (body !== undefined) {
    h['content-type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  const res = await worker.fetch(new Request(origin + p, { method, headers: h, body: payload }), env, { waitUntil() {} });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: res.status, json, text, res, headers: res.headers };
}

async function putPart(url, filePath, start, length) {
  const stream = fs.createReadStream(filePath, { start, end: start + length - 1 });
  const res = await worker.fetch(
    new Request(url, {
      method: 'PUT',
      body: Readable.toWeb(stream),
      duplex: 'half',
      headers: { 'content-type': 'application/octet-stream' },
    }),
    env,
    { waitUntil() {} },
  );
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: res.status, json };
}

async function hashFile(p) {
  return new Promise((resolve, reject) => {
    const h = crypto.createHash('sha256');
    fs.createReadStream(p)
      .on('data', (d) => h.update(d))
      .on('end', () => resolve(h.digest('hex')))
      .on('error', reject);
  });
}

async function hashWebStream(webStream) {
  const h = crypto.createHash('sha256');
  for await (const chunk of Readable.fromWeb(webStream)) h.update(chunk);
  return h.digest('hex');
}

/** 下载并校验：跟随 302 → 读流 → sha256 */
async function downloadAndHash(p) {
  const res = await worker.fetch(new Request(origin + p), env, { waitUntil() {} });
  if (res.status !== 302) {
    return { status: res.status, body: await res.text() };
  }
  const loc = res.headers.get('location');
  const full = loc.startsWith('http') ? loc : origin + loc;
  const fileRes = await worker.fetch(new Request(full), env, { waitUntil() {} });
  if (fileRes.status !== 200) return { status: fileRes.status, body: await fileRes.text() };
  const sha256 = await hashWebStream(fileRes.body);
  return { status: 200, sha256, location: loc };
}

/** 完整上传一个文件（init → 逐片 presign/PUT/上报 → complete） */
async function uploadFile(token, { filePath, name, mimeType, expiresAt = null, collectionId = null, onPart }) {
  const size = fs.statSync(filePath).size;
  const init = await call('POST', '/api/admin/uploads/init', {
    token,
    body: { fileName: name, mimeType, sizeBytes: size, expiresAt, collectionId },
  });
  if (init.status !== 200) return { error: init };
  const { sessionId, partSize, totalParts, fileId } = init.json;
  const uploaded = [];
  const t0 = Date.now();
  for (let n = 1; n <= totalParts; n++) {
    const pre = await call('POST', `/api/admin/uploads/${sessionId}/parts/presign`, { token, body: { partNumbers: [n] } });
    if (pre.status !== 200 || !pre.json || !pre.json.parts) return { error: pre };
    const start = (n - 1) * partSize;
    const length = Math.min(partSize, size - start);
    const put = await putPart(pre.json.parts[0].url, filePath, start, length);
    if (put.status !== 200) return { error: { status: put.status, json: put.json } };
    uploaded.push({ partNumber: n, etag: put.json.etag, size: put.json.size });
    const rep = await call('POST', `/api/admin/uploads/${sessionId}/parts`, {
      token,
      body: { parts: [{ partNumber: n, etag: put.json.etag }] },
    });
    if (rep.status !== 200) return { error: rep };
    if (onPart) onPart(n, totalParts);
  }
  const complete = await call('POST', `/api/admin/uploads/${sessionId}/complete`, { token, body: { parts: uploaded } });
  return { init: init.json, complete, fileId, elapsedMs: Date.now() - t0, partSize, totalParts, size };
}

function makeTestFile(p, size) {
  const fd = fs.openSync(p, 'w');
  const block = crypto.randomBytes(MiB);
  let written = 0;
  while (written < size) {
    const n = Math.min(MiB, size - written);
    fs.writeSync(fd, block, 0, n);
    written += n;
  }
  fs.closeSync(fd);
  return p;
}

// ============================================================
section(`准备测试数据（${(sizeBytes / MiB).toFixed(0)} MiB 随机文件）`);
const bigFile = makeTestFile(path.join(workDir, 'big.bin'), sizeBytes);
const smallFile = path.join(workDir, '小文件.txt');
fs.writeFileSync(smallFile, 'CloudDrop 端到端测试 ' + new Date().toISOString() + '\n'.repeat(100));
const bigSha = await hashFile(bigFile);
const smallSha = await hashFile(smallFile);
ok('测试文件已生成并计算 SHA-256', `big=${bigSha.slice(0, 12)}…`);

// ============================================================
section('1. 健康检查');
{
  const r = await call('GET', '/api/health');
  expect('GET /api/health 返回 200', r.status === 200, String(r.status));
  expect('数据库连通', r.json && r.json.db === 'ok', JSON.stringify(r.json));
  expect('本地 R2 模式已启用', r.json && r.json.localMode === true);
}

// ============================================================
section('2. 管理员登录与限流');
let token = '';
{
  const wrong = await call('POST', '/api/admin/login', { body: { password: 'wrong-password' } });
  expect('错误密码被拒绝（401）', wrong.status === 401, String(wrong.status));
  expect('返回剩余尝试次数', wrong.json && wrong.json.error && wrong.json.error.remainingAttempts >= 0);

  const good = await call('POST', '/api/admin/login', { body: { password: 'clouddrop-dev-2026' } });
  expect('正确密码登录成功', good.status === 200 && good.json && good.json.ok, String(good.status));
  token = good.json.token;
  expect('签发了会话令牌', typeof token === 'string' && token.startsWith('v1.'));

  const me = await call('GET', '/api/admin/me', { token });
  expect('GET /api/admin/me 有效', me.status === 200 && me.json.admin === true, String(me.status));

  const noAuth = await call('GET', '/api/admin/files');
  expect('无令牌访问受保护接口被拒（401）', noAuth.status === 401, String(noAuth.status));

  const badToken = await call('GET', '/api/admin/files', { token: 'v1.aaa.bbb' });
  expect('伪造令牌被拒（401）', badToken.status === 401, String(badToken.status));
}

// ============================================================
section('3. 单文件分片上传（直传 R2 的本地等价路径）');
let shareToken = '';
let firstFileId = '';
{
  const expiresAt = Date.now() + 7 * 24 * 3600 * 1000;
  const up = await uploadFile(token, {
    filePath: bigFile,
    name: 'big.bin',
    mimeType: 'application/octet-stream',
    expiresAt,
  });
  if (up.error) {
    bad('上传流程完成', JSON.stringify(up.error).slice(0, 300));
  } else {
    const c = up.complete.json;
    expect(
      `分片上传完成（${up.totalParts} 片 × ${(up.partSize / MiB).toFixed(0)}MiB）`,
      up.complete.status === 200 && c.ok,
      String(up.complete.status),
    );
    expect('上传后文件状态为 ready', c.file && c.file.status === 'ready');
    expect('自动生成了分享链接', Boolean(c.share && c.share.token && c.share.url), JSON.stringify(c.share));
    expect('分享 URL 形如 /s/<token>', /\/s\/[A-Za-z0-9_-]{40,}$/.test(c.share.url || ''), c.share.url);
    shareToken = c.share.token;
    firstFileId = c.file.id;
    const perSec = up.size / (up.elapsedMs / 1000);
    ok('传输吞吐统计', `${(up.size / MiB).toFixed(0)}MiB / ${(up.elapsedMs / 1000).toFixed(2)}s ≈ ${(perSec / MiB).toFixed(0)} MiB/s`);
  }
}

// ============================================================
section('4. 断点续传：中断后只补缺失分片');
{
  const up = await call('POST', '/api/admin/uploads/init', {
    token,
    body: { fileName: 'resume.bin', mimeType: 'application/octet-stream', sizeBytes: fs.statSync(bigFile).size, expiresAt: null },
  });
  expect('init 成功', up.status === 200, String(up.status));
  const { sessionId, partSize, totalParts } = up.json;
  const size = fs.statSync(bigFile).size;

  // 只上传第 1 片和第 3 片，然后模拟"App 被杀"
  const uploaded = [];
  for (const n of [1, 3]) {
    const pre = await call('POST', `/api/admin/uploads/${sessionId}/parts/presign`, { token, body: { partNumbers: [n] } });
    const start = (n - 1) * partSize;
    const length = Math.min(partSize, size - start);
    const put = await putPart(pre.json.parts[0].url, bigFile, start, length);
    uploaded.push({ partNumber: n, etag: put.json.etag, size: put.json.size });
    await call('POST', `/api/admin/uploads/${sessionId}/parts`, { token, body: { parts: [{ partNumber: n, etag: put.json.etag }] } });
  }

  const restored = await call('GET', `/api/admin/uploads/${sessionId}`, { token });
  expect('恢复查询 200', restored.status === 200, String(restored.status));
  const known = (restored.json.uploadedParts || []).map((p) => p.partNumber).sort();
  expect('已上传分片被持久化（[1,3]）', JSON.stringify(known) === JSON.stringify([1, 3]), JSON.stringify(known));
  expect('未上传分片不会被误报', known.length === 2);

  // 提前 complete 应被拒绝（缺片）
  const early = await call('POST', `/api/admin/uploads/${sessionId}/complete`, { token, body: { parts: uploaded } });
  expect('缺片时 complete 被拒绝（409）', early.status === 409, String(early.status));
  expect('拒绝原因明确', early.json && early.json.error && early.json.error.code === 'PART_VALIDATION_FAILED', JSON.stringify(early.json && early.json.error));

  // 只补第 2 片（总片数 3）
  const missing = [];
  for (let n = 1; n <= totalParts; n++) if (!known.includes(n)) missing.push(n);
  for (const n of missing) {
    const pre = await call('POST', `/api/admin/uploads/${sessionId}/parts/presign`, { token, body: { partNumbers: [n] } });
    const start = (n - 1) * partSize;
    const length = Math.min(partSize, size - start);
    const put = await putPart(pre.json.parts[0].url, bigFile, start, length);
    uploaded.push({ partNumber: n, etag: put.json.etag, size: put.json.size });
  }
  uploaded.sort((a, b) => a.partNumber - b.partNumber);
  const done = await call('POST', `/api/admin/uploads/${sessionId}/complete`, { token, body: { parts: uploaded } });
  expect('补齐缺失分片后完成成功', done.status === 200 && done.json.ok, String(done.status));
  const dl = await downloadAndHash(`/api/public/share/${done.json.share.token}/files/${done.json.file.id}/download`);
  expect('续传后的文件字节完全一致', dl.sha256 === bigSha, `${dl.sha256} vs ${bigSha}`);
  // 清理
  await call('DELETE', `/api/admin/files/${done.json.file.id}`, { token });
}

// ============================================================
section('5. 公开分享访问（无账号、无令牌）');
{
  const pub = await call('GET', `/api/public/share/${shareToken}`);
  expect('无鉴权即可访问分享', pub.status === 200 && pub.json.ok, String(pub.status));
  expect('返回文件列表', Array.isArray(pub.json.files) && pub.json.files.length === 1);
  expect('响应不含 object_key', pub.text.includes('object_key') === false, '泄露了 object_key');
  expect('响应不含 R2 凭据', !/R2_SECRET|AKIA|accessKeyId/i.test(pub.text));
  expect('返回剩余保存时间', typeof pub.json.share.remainingMs === 'number');
}

// ============================================================
section('6. 单文件下载（302 预签名直连）');
{
  const res = await worker.fetch(new Request(`${origin}/api/public/share/${shareToken}/files/${firstFileId}/download`), env, {
    waitUntil() {},
  });
  expect('下载接口返回 302 重定向', res.status === 302, String(res.status));
  const loc = res.headers.get('location');
  const isStorageTarget = Boolean(loc) && (loc.startsWith('/api/dev/get/') || loc.includes('/api/dev/get/'));
  expect('重定向目标是存储端而非 Worker', isStorageTarget, String(loc));

  const dl = await downloadAndHash(`/api/public/share/${shareToken}/files/${firstFileId}/download`);
  expect('下载内容 SHA-256 与源文件一致', dl.sha256 === bigSha, `${dl.sha256} vs ${bigSha}`);
}

// ============================================================
section('7. 多文件分享集合');
let collectionToken = '';
let collectionId = '';
{
  const created = await call('POST', '/api/admin/shares', { token, body: { title: '多文件测试集合', expiresAt: null } });
  expect('创建空集合成功', created.status === 200 && created.json.ok, String(created.status));
  collectionToken = created.json.share.token;
  collectionId = created.json.share.id;
  expect('集合分享令牌为 256bit（43 字符 base64url）', /^[A-Za-z0-9_-]{43}$/.test(collectionToken), collectionToken);

  const up1 = await uploadFile(token, { filePath: smallFile, name: '说明.txt', mimeType: 'text/plain', collectionId });
  const up2 = await uploadFile(token, { filePath: bigFile, name: 'big-2.bin', mimeType: 'application/octet-stream', collectionId });
  expect('第一个文件上传入集合', up1.complete && up1.complete.status === 200);
  expect('第二个文件上传入集合', up2.complete && up2.complete.status === 200);
  expect('集合内不再重复下发令牌', up2.complete.json.share.token === null);

  const pub = await call('GET', `/api/public/share/${collectionToken}`);
  expect('集合分享可访问', pub.status === 200, String(pub.status));
  expect('集合内文件数为 2', pub.json.files.length === 2, String(pub.json.files && pub.json.files.length));
  expect('集合总大小正确', pub.json.share.totalBytes === fs.statSync(smallFile).size + sizeBytes);

  const dl2 = await downloadAndHash(`/api/public/share/${collectionToken}/files/${up2.complete.json.file.id}/download`);
  expect('集合内大文件下载一致', dl2.sha256 === bigSha);
  const dl1 = await downloadAndHash(`/api/public/share/${collectionToken}/files/${up1.complete.json.file.id}/download`);
  expect('集合内小文件下载一致', dl1.sha256 === smallSha);
}

// ============================================================
section('8. 修改保存期限 / 永久保存');
{
  const permanent = await call('PATCH', `/api/admin/files/${firstFileId}/expiry`, { token, body: { expiresAt: null } });
  expect('改为永久保存成功', permanent.status === 200 && permanent.json.permanent === true, String(permanent.status));

  const pub = await call('GET', `/api/public/share/${shareToken}`);
  expect('分享页显示为永久', pub.json.share.permanent === true);

  const future = Date.now() + 90 * 24 * 3600 * 1000;
  const changed = await call('PATCH', `/api/admin/files/${firstFileId}/expiry`, { token, body: { expiresAt: future } });
  expect('改为 90 天后到期成功', changed.status === 200 && changed.json.expiresAt === future);

  const past = await call('PATCH', `/api/admin/files/${firstFileId}/expiry`, { token, body: { expiresAt: Date.now() - 1000 } });
  expect('不允许改成过去时间（400）', past.status === 400, String(past.status));
}

// ============================================================
section('9. 撤销分享链接');
{
  const revoke = await call('DELETE', `/api/admin/shares/${collectionId}`, { token });
  expect('撤销成功', revoke.status === 200 && revoke.json.revoked === true, String(revoke.status));
  const pub = await call('GET', `/api/public/share/${collectionToken}`);
  expect('撤销后分享返回 410', pub.status === 410, String(pub.status));
  expect('撤销后错误码为 SHARE_REVOKED', pub.json && pub.json.error && pub.json.error.code === 'SHARE_REVOKED');
  const dl = await call('GET', `/api/public/share/${collectionToken}/files/whatever/download`);
  expect('撤销后下载也被拒绝', dl.status === 410, String(dl.status));
}

// ============================================================
section('10. 删除文件（R2 对象 + D1 记录同步删除）');
{
  const before = await call('GET', `/api/admin/files?q=big-2`, { token });
  const target = (before.json.items || [])[0];
  expect('能查到待删除文件', Boolean(target), JSON.stringify(before.json.total));

  const del = await call('DELETE', `/api/admin/files/${target.id}`, { token });
  expect('删除成功', del.status === 200, String(del.status) + ' ' + del.text.slice(0, 120));

  const after = await call('GET', `/api/admin/files?q=big-2`, { token });
  expect('D1 记录已删除', (after.json.items || []).length === 0, String((after.json.items || []).length));

  const obj = await env.BUCKET.head(target.id ? `objects/${target.id}.bin` : '');
  expect('R2 对象已物理删除', obj === null, JSON.stringify(obj));
}

// ============================================================
section('11. 存储配额保护');
{
  const settings = await call('GET', '/api/admin/settings', { token });
  const originalLimit = Number(settings.json.settings.max_active_storage_bytes);

  await call('PATCH', '/api/admin/settings', { token, body: { max_active_storage_bytes: 1 } });
  const blocked = await call('POST', '/api/admin/uploads/init', {
    token,
    body: { fileName: 'quota.bin', mimeType: 'application/octet-stream', sizeBytes: 10 * MiB, expiresAt: null },
  });
  expect('超额时拒绝新上传（409）', blocked.status === 409, String(blocked.status));
  expect('错误码为 STORAGE_QUOTA_EXCEEDED', blocked.json && blocked.json.error && blocked.json.error.code === 'STORAGE_QUOTA_EXCEEDED');
  expect('返回当前占用与上限', blocked.json.error.limitBytes === 1 && typeof blocked.json.error.usedBytes === 'number');

  await call('PATCH', '/api/admin/settings', { token, body: { max_active_storage_bytes: originalLimit } });
  const stats = await call('GET', '/api/admin/stats', { token });
  expect('统计接口返回存储使用量', typeof stats.json.storage.usedBytes === 'number');
  expect('统计接口返回任务数', typeof stats.json.tasks.active === 'number');
  expect('统计接口返回 R2 用量', typeof stats.json.r2.classA === 'number');
}

// ============================================================
section('12. 过期逻辑与定时清理');
{
  const up = await call('POST', '/api/admin/uploads/init', {
    token,
    body: { fileName: 'expire-me.txt', mimeType: 'text/plain', sizeBytes: fs.statSync(smallFile).size, expiresAt: null },
  });
  const { sessionId, partSize, totalParts } = up.json;
  const uploaded = [];
  for (let n = 1; n <= totalParts; n++) {
    const pre = await call('POST', `/api/admin/uploads/${sessionId}/parts/presign`, { token, body: { partNumbers: [n] } });
    const put = await putPart(pre.json.parts[0].url, smallFile, 0, fs.statSync(smallFile).size);
    uploaded.push({ partNumber: n, etag: put.json.etag, size: put.json.size });
  }
  const done = await call('POST', `/api/admin/uploads/${sessionId}/complete`, { token, body: { parts: uploaded } });
  const fileId = done.json.file.id;
  const tok = done.json.share.token;

  // 手动把到期时间改成 1 秒后，等过期
  await call('PATCH', `/api/admin/files/${fileId}/expiry`, { token, body: { expiresAt: Date.now() + 800 } });
  await new Promise((r) => setTimeout(r, 1200));

  const pub = await call('GET', `/api/public/share/${tok}`);
  expect('逻辑过期后立即拒绝访问', pub.status === 410, String(pub.status) + ' ' + pub.text.slice(0, 80));

  const cron = await call('POST', '/api/dev/cron', {});
  expect('清理任务执行成功', cron.status === 200 && cron.json.ok, String(cron.status));
  expect('清理了过期文件', cron.json.cleanup.expiredFiles >= 1, JSON.stringify(cron.json.cleanup));

  const rows = await env.DB.prepare('SELECT COUNT(*) AS c FROM files WHERE id = ?1').bind(fileId).first();
  expect('过期文件的 D1 记录已删除', Number(rows.c) === 0, String(rows.c));
}

// ============================================================
section('13. 登出后令牌立即失效');
{
  const out = await call('POST', '/api/admin/logout', { token });
  expect('登出成功', out.status === 200, String(out.status));
  const after = await call('GET', '/api/admin/me', { token });
  expect('登出后旧令牌被拒绝（401）', after.status === 401, String(after.status));
}

// ============================================================
const failed = results.filter((r) => !r.ok);
console.log('\n' + '═'.repeat(56));
console.log(`结果：${results.length - failed.length}/${results.length} 通过`);
if (failed.length) {
  console.log('失败项：');
  for (const f of failed) console.log(`  ✗ [${f.section}] ${f.name} ${f.detail || ''}`);
}
console.log(`峰值内存 RSS：${(process.memoryUsage().rss / MiB).toFixed(0)} MiB`);
console.log(`数据目录：${workDir}`);
console.log('═'.repeat(56));

env.__close();
process.exit(failed.length ? 1 : 0);
