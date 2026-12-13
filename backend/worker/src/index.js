// CloudDrop Worker 入口：路由 + 鉴权 + CORS + 定时任务
import { requireAdmin, hashIp, issueToken, verifyPassword } from './auth.js';
import { runCleanup } from './cleanup.js';
import { fail, json, ok, randomToken, safeLog, sha256hex } from './util.js';
import { quotaSnapshot, getSetting, setSetting } from './settings.js';
import { b2Config, isLocalMode, localPutPart } from './r2.js';
import {
  handleAbort,
  handleComplete,
  handleGetSession,
  handleInit,
  handlePresignParts,
  handleReportParts,
  hashToken,
} from './handlers/uploads.js';
import { handleAdminDownload, handleDelete, handleList, handlePatchExpiry } from './handlers/files.js';
import { handleCreate, handleList as handleShareList, handleRevoke, handleRotate, handleRestoreFileShare } from './handlers/shares.js';
import { handlePublicArchiveEntry, handlePublicArchiveManifest, handlePublicDownload, handlePublicFileContent, handlePublicShare } from './handlers/public.js';

const CORS = {
  'access-control-allow-origin': '*',
  'access-control-allow-methods': 'GET,POST,PATCH,DELETE,OPTIONS',
  'access-control-allow-headers': 'authorization,content-type',
  'access-control-max-age': '86400',
};

function withCors(res) {
  const headers = new Headers(res.headers);
  for (const [k, v] of Object.entries(CORS)) headers.set(k, v);
  return new Response(res.body, { status: res.status, headers });
}

// ---------------- 基础接口 ----------------
async function handleHealth(env) {
  let db = 'error';
  try {
    await env.DB.prepare('SELECT 1 AS x').first();
    db = 'ok';
  } catch {
    db = 'error';
  }
  const localMode = isLocalMode(env);
  let storageStatus = localMode ? 'local' : 'missing';
  if (!localMode) {
    try {
      b2Config(env);
      storageStatus = 'configured';
    } catch {
      storageStatus = 'missing';
    }
  }
  return json({
    ok: db === 'ok' && storageStatus !== 'missing',
    service: 'clouddrop-api',
    version: env.APP_VERSION || '1.0.0',
    time: Date.now(),
    db,
    r2: storageStatus === 'local' ? 'configured' : storageStatus,
    storage: { provider: localMode ? 'local-r2-emulator' : 'backblaze-b2', status: storageStatus },
    localMode,
  });
}

async function handleLogin(request, env) {
  const ip = request.headers.get('cf-connecting-ip') || request.headers.get('x-forwarded-for') || 'unknown';
  const ipHash = await hashIp(env, ip);
  const windowSec = Number(env.LOGIN_WINDOW_SECONDS || 900);
  const maxFailures = Number(env.LOGIN_MAX_FAILURES || 5);
  const since = Date.now() - windowSec * 1000;

  const failures = await env.DB.prepare(
    'SELECT COUNT(*) AS c FROM login_attempts WHERE ip_hash = ?1 AND success = 0 AND attempted_at > ?2',
  )
    .bind(ipHash, since)
    .first();
  const failedCount = Number(failures?.c || 0);
  if (failedCount >= maxFailures) {
    return json(
      { ok: false, error: { code: 'RATE_LIMITED', message: '登录尝试次数过多，请稍后再试' } },
      429,
      { 'retry-after': String(windowSec) },
    );
  }

  let body;
  try {
    body = await request.json();
  } catch {
    return fail('BAD_JSON', '请求体不是合法 JSON');
  }
  const password = typeof body.password === 'string' ? body.password : '';
  if (!password) return fail('MISSING_PASSWORD', '请输入管理员密码');
  if (!env.ADMIN_PASSWORD_HASH) return fail('ADMIN_NOT_CONFIGURED', '服务端未配置管理员密码', 503);

  const good = await verifyPassword(password, env.ADMIN_PASSWORD_HASH);
  const ts = Date.now();
  await env.DB.prepare('INSERT INTO login_attempts (ip_hash, attempted_at, success) VALUES (?1, ?2, ?3)')
    .bind(ipHash, ts, good ? 1 : 0)
    .run();

  if (!good) {
    return fail('INVALID_CREDENTIALS', '密码错误', 401, {
      remainingAttempts: Math.max(0, maxFailures - failedCount - 1),
    });
  }

  const sid = randomToken(18);
  const configuredTtl = Number(env.SESSION_TTL_SECONDS);
  const ttl = Number.isFinite(configuredTtl) && configuredTtl > 0 ? configuredTtl : 2592000;
  const { token, exp } = await issueToken(env, sid, ttl);
  await env.DB.prepare('INSERT INTO sessions (id, token_hash, created_at, expires_at, revoked_at) VALUES (?1, ?2, ?3, ?4, NULL)')
    .bind(sid, await sha256hex(token), ts, exp)
    .run();
  await env.DB.prepare('DELETE FROM login_attempts WHERE ip_hash = ?1 AND success = 0').bind(ipHash).run();

  return ok({ token, expiresAt: exp, ttlSeconds: ttl });
}

async function handleMe(env, session) {
  const shares = await env.DB.prepare('SELECT COUNT(*) AS c FROM collections').first();
  return ok({
    admin: true,
    sessionId: session.id,
    expiresAt: session.expires_at,
    version: env.APP_VERSION || '1.0.0',
    shareCount: Number(shares?.c || 0),
  });
}

async function handleLogout(env, tokenHash) {
  await env.DB.prepare('UPDATE sessions SET revoked_at = ?2 WHERE token_hash = ?1').bind(tokenHash, Date.now()).run();
  return ok({ loggedOut: true });
}

async function handleStats(env) {
  const statusAgg = await env.DB.prepare(
    'SELECT status, COUNT(*) AS c, COALESCE(SUM(size_bytes),0) AS s FROM files GROUP BY status',
  ).all();
  const quota = await quotaSnapshot(env);
  const sessionAgg = await env.DB.prepare('SELECT status, COUNT(*) AS c FROM upload_sessions GROUP BY status').all();
  const ts = Date.now();
  const shareTotal = await env.DB.prepare('SELECT COUNT(*) AS c FROM collections').first();
  const shareActive = await env.DB.prepare(
    'SELECT COUNT(*) AS c FROM collections WHERE revoked_at IS NULL AND (expires_at IS NULL OR expires_at > ?1)',
  )
    .bind(ts)
    .first();
  const today = new Date().toISOString().slice(0, 10);
  const r2 = await env.DB.prepare('SELECT class_a, class_b, egress_bytes FROM r2_usage WHERE day = ?1').bind(today).first();
  const alertThreshold = await getSetting(env, 'r2_daily_class_a_alert', 10000);

  const byStatus = {};
  for (const row of statusAgg.results || []) {
    byStatus[row.status] = { count: Number(row.c || 0), bytes: Number(row.s || 0) };
  }
  const sessionsByStatus = {};
  for (const row of sessionAgg.results || []) {
    sessionsByStatus[row.status] = Number(row.c || 0);
  }

  const activeTasks =
    (sessionsByStatus.initiated || 0) + (sessionsByStatus.uploading || 0) + (sessionsByStatus.completing || 0);

  return ok({
    storage: {
      usedBytes: quota.used,
      limitBytes: quota.limit,
      remainingBytes: quota.remaining,
      percent: quota.percent,
      filesReady: byStatus.ready?.count || 0,
      filesReadyBytes: byStatus.ready?.bytes || 0,
    },
    tasks: {
      active: activeTasks,
      byStatus: sessionsByStatus,
      failed: byStatus.failed?.count || 0,
    },
    shares: { total: Number(shareTotal?.c || 0), active: Number(shareActive?.c || 0) },
    r2: {
      day: today,
      classA: Number(r2?.class_a || 0),
      classB: Number(r2?.class_b || 0),
      egressBytes: Number(r2?.egress_bytes || 0),
      alert: Number(r2?.class_a || 0) > alertThreshold,
      alertThreshold,
    },
    serverTime: ts,
    version: env.APP_VERSION || '1.0.0',
    localMode: isLocalMode(env),
  });
}

// ---------------- 设置（额度可调） ----------------
async function handleGetSettings(env) {
  const rows = await env.DB.prepare('SELECT key, value FROM settings').all();
  const out = {};
  for (const r of rows.results || []) out[r.key] = r.value;
  return ok({ settings: out });
}

async function handlePatchSettings(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return fail('BAD_JSON', '请求体不是合法 JSON');
  }
  const allowed = ['max_active_storage_bytes', 'max_file_size_bytes', 'max_upload_parts', 'r2_daily_class_a_alert'];
  const changed = {};
  for (const key of allowed) {
    if (!(key in body)) continue;
    const val = Number(body[key]);
    if (!Number.isFinite(val) || val <= 0) return fail('INVALID_SETTING', `${key} 必须是正整数`);
    await setSetting(env, key, Math.trunc(val));
    changed[key] = Math.trunc(val);
  }
  if (!Object.keys(changed).length) return fail('NO_SETTINGS', '没有可更新的设置项', 400);
  return ok({ changed });
}

// ---------------- 本地开发模式 ----------------
async function handleDevPut(request, env, sessionId, partNumber) {
  if (!isLocalMode(env)) return fail('NOT_FOUND', '接口不存在', 404);
  const session = await env.DB.prepare('SELECT id, total_parts FROM upload_sessions WHERE id = ?1').bind(sessionId).first();
  if (!session) return fail('SESSION_NOT_FOUND', '上传任务不存在', 404);
  const n = Number(partNumber);
  if (!Number.isInteger(n) || n < 1 || n > session.total_parts) return fail('PART_OUT_OF_RANGE', 'partNumber 越界', 400);
  const result = await localPutPart(env, sessionId, n, request);
  return json({ partNumber: n, etag: result.etag, size: result.size }, 200, { etag: `"${result.etag}"` });
}

async function handleDevGet(request, env, fileId) {
  if (!isLocalMode(env)) return fail('NOT_FOUND', '接口不存在', 404);
  const file = await env.DB.prepare('SELECT id, object_key, original_name, mime_type FROM files WHERE id = ?1')
    .bind(fileId)
    .first();
  if (!file) return fail('FILE_NOT_FOUND', '文件不存在', 404);
  const obj = await env.BUCKET.get(file.object_key);
  if (!obj) return fail('OBJECT_MISSING', '本地模拟对象不存在', 404);
  const filename = String(file.original_name || 'download').replace(/[^\w.\-\u4e00-\u9fff ]+/g, '_');
  const inline = new URL(request.url).searchParams.get('inline') === '1';
  return new Response(obj.body, {
    status: 200,
    headers: {
      'content-type': file.mime_type || 'application/octet-stream',
      'content-length': String(obj.size || 0),
      'content-disposition': `${inline ? 'inline' : 'attachment'}; filename*=UTF-8''${encodeURIComponent(filename)}`,
      'cache-control': 'no-store',
    },
  });
}

// ---------------- 路由表 ----------------
const ROUTES = [
  { m: 'GET', re: /^\/api\/health$/, h: (r, e) => handleHealth(e) },
  { m: 'POST', re: /^\/api\/admin\/login$/, h: (r, e) => handleLogin(r, e) },
  { m: 'GET', re: /^\/api\/admin\/me$/, h: (r, e, c, g, auth) => handleMe(e, auth.session) },
  { m: 'POST', re: /^\/api\/admin\/logout$/, h: (r, e, c, g, auth) => handleLogout(e, auth.tokenHash) },
  { m: 'GET', re: /^\/api\/admin\/stats$/, h: (r, e) => handleStats(e) },
  { m: 'GET', re: /^\/api\/admin\/settings$/, h: (r, e) => handleGetSettings(e) },
  { m: 'PATCH', re: /^\/api\/admin\/settings$/, h: (r, e) => handlePatchSettings(r, e) },
  { m: 'GET', re: /^\/api\/admin\/files$/, h: (r, e) => handleList(r, e) },
  { m: 'POST', re: /^\/api\/admin\/files\/([^/]+)\/share\/restore$/, h: (r, e, c, g) => handleRestoreFileShare(e, g[1]) },
  { m: 'DELETE', re: /^\/api\/admin\/files\/([^/]+)$/, h: (r, e, c, g) => handleDelete(e, g[1]) },
  { m: 'PATCH', re: /^\/api\/admin\/files\/([^/]+)\/expiry$/, h: (r, e, c, g) => handlePatchExpiry(r, e, g[1]) },
  { m: 'GET', re: /^\/api\/admin\/files\/([^/]+)\/download$/, h: (r, e, c, g) => handleAdminDownload(r, e, g[1]) },
  { m: 'POST', re: /^\/api\/admin\/uploads\/init$/, h: (r, e) => handleInit(r, e) },
  { m: 'GET', re: /^\/api\/admin\/uploads\/([^/]+)$/, h: (r, e, c, g) => handleGetSession(e, g[1]) },
  { m: 'POST', re: /^\/api\/admin\/uploads\/([^/]+)\/parts\/presign$/, h: (r, e, c, g) => handlePresignParts(r, e, g[1]) },
  { m: 'POST', re: /^\/api\/admin\/uploads\/([^/]+)\/parts$/, h: (r, e, c, g) => handleReportParts(r, e, g[1]) },
  { m: 'POST', re: /^\/api\/admin\/uploads\/([^/]+)\/complete$/, h: (r, e, c, g) => handleComplete(r, e, g[1]) },
  { m: 'POST', re: /^\/api\/admin\/uploads\/([^/]+)\/abort$/, h: (r, e, c, g) => handleAbort(e, g[1]) },
  { m: 'POST', re: /^\/api\/admin\/shares$/, h: (r, e) => handleCreate(r, e) },
  { m: 'POST', re: /^\/api\/admin\/shares\/([^/]+)\/rotate$/, h: (r, e, c, g) => handleRotate(e, g[1]) },
  { m: 'GET', re: /^\/api\/admin\/shares$/, h: (r, e) => handleShareList(e) },
  { m: 'DELETE', re: /^\/api\/admin\/shares\/([^/]+)$/, h: (r, e, c, g) => handleRevoke(e, g[1]) },
  {
    m: 'GET',
    re: /^\/api\/public\/share\/([^/]+)\/archives\/([^/]+)\/manifest$/,
    h: (r, e, c, g) => handlePublicArchiveManifest(r, e, g[1], g[2]),
  },
  {
    m: 'GET',
    re: /^\/api\/public\/share\/([^/]+)\/archives\/([^/]+)\/entries\/([^/]+)$/,
    h: (r, e, c, g) => handlePublicArchiveEntry(r, e, g[1], g[2], g[3]),
  },
  { m: 'GET', re: /^\/api\/public\/share\/([^/]+)$/, h: (r, e, c, g) => handlePublicShare(e, g[1]) },
  {
    m: 'GET',
    re: /^\/api\/public\/share\/([^/]+)\/files\/([^/]+)\/content$/,
    h: (r, e, c, g) => handlePublicFileContent(r, e, g[1], g[2]),
  },
  {
    m: 'GET',
    re: /^\/api\/public\/share\/([^/]+)\/files\/([^/]+)\/download$/,
    h: (r, e, c, g) => handlePublicDownload(r, e, g[1], g[2], c),
  },
  { m: 'PUT', re: /^\/api\/dev\/put\/([^/]+)\/([^/]+)$/, h: (r, e, c, g) => handleDevPut(r, e, g[1], g[2]) },
  { m: 'GET', re: /^\/api\/dev\/get\/([^/]+)$/, h: (r, e, c, g) => handleDevGet(r, e, g[1]) },
  {
    m: 'POST',
    re: /^\/api\/dev\/cron$/,
    h: async (r, e) => {
      if (!isLocalMode(e)) return fail('NOT_FOUND', '接口不存在', 404);
      return ok({ cleanup: await runCleanup(e) });
    },
  },
];

const PUBLIC_PATHS = [/^\/api\/health$/, /^\/api\/admin\/login$/, /^\/api\/public\//, /^\/api\/dev\//];

export default {
  async fetch(request, env, ctx) {
    const started = Date.now();
    const url = new URL(request.url);
    const path = url.pathname;

    if (request.method === 'OPTIONS') {
      return withCors(new Response(null, { status: 204 }));
    }

    let response;
    try {
      for (const route of ROUTES) {
        if (route.m !== request.method) continue;
        const g = route.re.exec(path);
        if (!g) continue;

        let auth = null;
        const needAdmin = path.startsWith('/api/admin/') && !PUBLIC_PATHS.some((re) => re.test(path));
        if (needAdmin) {
          auth = await requireAdmin(request, env);
          if (auth.error) {
            response = auth.error;
            break;
          }
        }
        response = await route.h(request, env, ctx || {}, g, auth || {});
        break;
      }
      if (!response) response = fail('NOT_FOUND', '接口不存在', 404);
    } catch (e) {
      console.log(JSON.stringify({ note: 'request_failed', path, error: String(e.message || e).slice(0, 140) }));
      response = fail('INTERNAL_ERROR', '服务内部错误', 500);
    }
    safeLog({ method: request.method, path, status: response.status, ms: Date.now() - started });
    return withCors(response);
  },

  async scheduled(event, env, ctx) {
    ctx.waitUntil(
      (async () => {
        try {
          const summary = await runCleanup(env);
          console.log(JSON.stringify({ note: 'cleanup', summary }));
        } catch (e) {
          console.log(JSON.stringify({ note: 'cleanup_failed', error: String(e.message || e).slice(0, 160) }));
        }
      })(),
    );
  },
};
