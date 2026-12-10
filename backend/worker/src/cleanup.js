// 定时清理：过期文件 / 已撤销分享 / 僵死上传 / 过期会话
import { abortMultipart, deleteObject, isLocalMode, localDeleteAllParts } from './r2.js';
import { countR2Op } from './settings.js';

async function removeObjectBytes(env, key) {
  if (isLocalMode(env)) {
    try {
      await env.BUCKET.delete(key);
    } catch {
      /* 本地模式忽略 */
    }
    return;
  }
  await deleteObject(env, key);
}

export async function runCleanup(env) {
  const ts = Date.now();
  const summary = {
    expiredFiles: 0,
    revokedFiles: 0,
    staleSessions: 0,
    prunedSessions: 0,
    prunedCollections: 0,
    prunedAttempts: 0,
    prunedAdminSessions: 0,
    errors: [],
  };

  // 1) 逻辑已过期的文件 → 物理删除 B2 对象 + 删除 D1 记录
  const expired = await env.DB.prepare(
    "SELECT id, object_key, collection_id FROM files WHERE status = 'ready' AND expires_at IS NOT NULL AND expires_at <= ?1 LIMIT 200",
  )
    .bind(ts)
    .all();
  for (const f of expired.results || []) {
    try {
      await removeObjectBytes(env, f.object_key);
      await env.DB.prepare('DELETE FROM files WHERE id = ?1').bind(f.id).run();
      summary.expiredFiles++;
    } catch (e) {
      summary.errors.push(`expired:${f.id}:${String(e.message || e).slice(0, 80)}`);
    }
  }

  // 2) 已撤销的分享：保留期过后删除其文件
  const revoked = await env.DB.prepare(
    "SELECT id FROM collections WHERE revoked_at IS NOT NULL AND revoked_at <= ?1 LIMIT 50",
  )
    .bind(ts)
    .all();
  for (const c of revoked.results || []) {
    const rows = await env.DB.prepare("SELECT id, object_key FROM files WHERE collection_id = ?1 AND status = 'ready'")
      .bind(c.id)
      .all();
    for (const f of rows.results || []) {
      try {
        await removeObjectBytes(env, f.object_key);
        await env.DB.prepare('DELETE FROM files WHERE id = ?1').bind(f.id).run();
        summary.revokedFiles++;
      } catch (e) {
        summary.errors.push(`revoked:${f.id}:${String(e.message || e).slice(0, 80)}`);
      }
    }
    const left = await env.DB.prepare('SELECT COUNT(*) AS c FROM files WHERE collection_id = ?1').bind(c.id).first();
    if (Number(left?.c || 0) === 0) {
      await env.DB.prepare('DELETE FROM collections WHERE id = ?1').bind(c.id).run();
      summary.prunedCollections++;
    }
  }

  // 3) 长期未完成的上传 → 中止 + 释放配额
  const staleHours = Number(env.STALE_UPLOAD_HOURS || 24);
  const staleBefore = ts - staleHours * 3600 * 1000;
  const stale = await env.DB.prepare(
    "SELECT id, file_id, object_key, r2_upload_id, status FROM upload_sessions WHERE status IN ('initiated','uploading') AND updated_at <= ?1 LIMIT 100",
  )
    .bind(staleBefore)
    .all();
  for (const s of stale.results || []) {
    try {
      if (isLocalMode(env)) await localDeleteAllParts(env, s.id);
      else await abortMultipart(env, s.object_key, s.r2_upload_id);
      await countR2Op(env, 'a');
      await env.DB.batch([
        env.DB.prepare("UPDATE upload_sessions SET status = 'expired', updated_at = ?2 WHERE id = ?1").bind(s.id, ts),
        env.DB.prepare('DELETE FROM upload_parts WHERE session_id = ?1').bind(s.id),
        env.DB.prepare('DELETE FROM files WHERE id = ?1').bind(s.file_id),
      ]);
      summary.staleSessions++;
    } catch (e) {
      summary.errors.push(`stale:${s.id}:${String(e.message || e).slice(0, 80)}`);
    }
  }

  // 4) 已结束的上传会话记录（7 天）
  const oldSession = ts - 7 * 24 * 3600 * 1000;
  const p1 = await env.DB.prepare(
    "DELETE FROM upload_sessions WHERE status IN ('completed','aborted','expired') AND updated_at <= ?1",
  )
    .bind(oldSession)
    .run();
  summary.prunedSessions = Number(p1.meta?.changes || 0);

  // 5) 空集合清理
  const p2 = await env.DB.prepare(
    'DELETE FROM collections WHERE NOT EXISTS (SELECT 1 FROM files f WHERE f.collection_id = collections.id)',
  ).run();
  summary.prunedCollections += Number(p2.meta?.changes || 0);

  // 6) 过期的分享集合（逻辑过期，保留记录以便提示"已过期"）→ 标记状态
  await env.DB.prepare(
    "UPDATE collections SET status = 'expired' WHERE status = 'active' AND expires_at IS NOT NULL AND expires_at <= ?1",
  )
    .bind(ts)
    .run();

  // 7) 登录尝试记录（30 天）
  const p3 = await env.DB.prepare('DELETE FROM login_attempts WHERE attempted_at <= ?1')
    .bind(ts - 30 * 24 * 3600 * 1000)
    .run();
  summary.prunedAttempts = Number(p3.meta?.changes || 0);

  // 8) 管理员会话（过期或已登出 1 天后）
  const p4 = await env.DB.prepare(
    'DELETE FROM sessions WHERE expires_at <= ?1 OR (revoked_at IS NOT NULL AND revoked_at <= ?1)',
  )
    .bind(ts - 24 * 3600 * 1000)
    .run();
  summary.prunedAdminSessions = Number(p4.meta?.changes || 0);

  // 9) 对象存储用量记录（90 天）
  await env.DB.prepare('DELETE FROM r2_usage WHERE day < ?1')
    .bind(new Date(ts - 90 * 24 * 3600 * 1000).toISOString().slice(0, 10))
    .run();

  return summary;
}
