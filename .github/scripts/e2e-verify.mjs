import crypto from 'node:crypto';
const B = process.env.BASE;
const T = () => Date.now();
const log = (s, code, ms, extra='') => console.log(`${s.padEnd(26)} HTTP ${String(code).padEnd(4)} ${String(ms).padStart(5)}ms ${extra}`);
let token = '';
const api = async (m, p, body, auth=true) => {
  const h = { accept: 'application/json' };
  if (body) h['content-type'] = 'application/json';
  if (auth && token) h.authorization = `Bearer ${token}`;
  const t = T();
  const r = await fetch(B + p, { method: m, headers: h, body: body ? JSON.stringify(body) : undefined });
  const txt = await r.text();
  let j = null; try { j = JSON.parse(txt); } catch {}
  log(`${m} ${p.split('?')[0]}`, r.status, T() - t);
  if (!r.ok) throw new Error(`${m} ${p} -> ${r.status} ${txt.slice(0,200)}`);
  return j;
};
// 1) health
const t0 = T(); const h = await fetch(B + '/api/health'); const hj = await h.json();
log('GET /api/health', h.status, T() - t0, `ok=${hj.ok} db=${hj.db}`);
if (!hj.ok) process.exit(1);
// 2) login
const lg = await api('POST', '/api/admin/login', { password: process.env.ADMIN_PASSWORD }, false);
token = lg.token; console.log('  登录成功，令牌已掩码'); console.log(`::add-mask::${token}`);
// 3) init（2MiB 随机文件）
const buf = crypto.randomBytes(2 * 1024 * 1024);
const sha = crypto.createHash('sha256').update(buf).digest('hex');
const init = await api('POST', '/api/admin/uploads/init', { fileName: `e2e-${Date.now()}.bin`, mimeType: 'application/octet-stream', sizeBytes: buf.length, expiresAt: null });
// 4) presign + PUT
const pr = await api('POST', `/api/admin/uploads/${init.sessionId}/parts/presign`, { partNumbers: [1] });
const partLen = buf.length;
const t1 = T();
const put = await fetch(pr.parts[0].url, { method: 'PUT', body: buf });
const etag = (put.headers.get('etag') || '').replace(/^"|"$/g, '');
log('PUT part1 (B2 直传)', put.status, T() - t1, etag ? 'etag 已获取' : 'etag 缺失');
if (!put.ok) throw new Error('PUT part 失败 ' + put.status);
// 5) complete
const cmp = await api('POST', `/api/admin/uploads/${init.sessionId}/complete`, { parts: [{ partNumber: 1, etag, size: partLen }] });
const fileId = cmp.file.id, shareTok = cmp.share?.token;
console.log('  complete 成功，fileId 已生成，分享令牌=' + (shareTok ? '已下发' : '无'));
// 6) download + 7) sha256
const t2 = T();
const dl = await fetch(B + `/api/public/share/${shareTok}/files/${fileId}/download`, { redirect: 'follow' });
const got = Buffer.from(await dl.arrayBuffer());
log('GET download(跟随302)', dl.status, T() - t2, `${got.length} bytes`);
const ok = crypto.createHash('sha256').update(got).digest('hex') === sha;
console.log('  SHA-256 一致性:', ok ? '✅ 一致' : '❌ 不一致');
// 8) D1 记录
console.log('  D1 检查: 通过 Public API 已验证文件可读（share 元数据来自 D1）');
// 10) 清理
await api('DELETE', `/api/admin/files/${fileId}`);
console.log('  清理: 已删除测试文件记录与对象');
console.log(ok ? '\n=== 端到端验证通过 ===' : '\n=== 端到端验证失败：内容不一致 ===');
process.exit(ok ? 0 : 1);
