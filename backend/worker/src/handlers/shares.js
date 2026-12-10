// 分享集合：创建 / 列表 / 撤销
import { hashToken, shareUrl } from './uploads.js';
import { fail, now, ok, randomId, randomToken, toInt } from '../util.js';

// POST /api/admin/shares
// body: { collectionId?, fileIds?, title?, expiresAt? }
export async function handleCreate(request, env) {
  let body = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }
  const ts = now();
  const fileIds = Array.isArray(body.fileIds) ? body.fileIds.filter((x) => typeof x === 'string') : [];
  let expiresAt = body.expiresAt === undefined ? undefined : body.expiresAt === null ? null : toInt(body.expiresAt, 0);
  if (expiresAt !== undefined && expiresAt !== null && expiresAt <= ts) {
    return fail('INVALID_EXPIRY', '保存期限必须晚于当前时间');
  }

  let collectionId = typeof body.collectionId === 'string' && body.collectionId ? body.collectionId : null;

  if (collectionId) {
    const col = await env.DB.prepare('SELECT id, revoked_at FROM collections WHERE id = ?1').bind(collectionId).first();
    if (!col) return fail('COLLECTION_NOT_FOUND', '分享集合不存在', 404);
    if (col.revoked_at) return fail('COLLECTION_REVOKED', '该分享已撤销，请新建分享', 409);
  } else {
    const id = randomId('col_');
    const token = randomToken(32);
    const tokenHash = await hashToken(token);
    const title = typeof body.title === 'string' ? body.title.slice(0, 200) : null;
    await env.DB.prepare(
      'INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) ' +
        "VALUES (?1, ?2, ?3, ?4, ?5, NULL, 'active')",
    )
      .bind(id, tokenHash, title, ts, expiresAt ?? null)
      .run();
    collectionId = id;
    if (fileIds.length) {
      await attachFiles(env, collectionId, fileIds);
    }
    return ok({
      share: {
        id: collectionId,
        token,
        url: shareUrl(env, token),
        createdAt: ts,
        expiresAt: expiresAt ?? null,
        fileIds,
      },
    });
  }

  if (fileIds.length) await attachFiles(env, collectionId, fileIds);
  const col = await env.DB.prepare('SELECT id, created_at, expires_at, title FROM collections WHERE id = ?1')
    .bind(collectionId)
    .first();
  // 已有集合的指纹不可再取回明文 token（库里只有哈希）：客户端应使用当初保存的链接
  return ok({
    share: {
      id: collectionId,
      token: null,
      url: null,
      createdAt: col?.created_at ?? ts,
      expiresAt: col?.expires_at ?? null,
      title: col?.title ?? null,
      fileIds,
      tokenAvailable: false,
      note: '该集合的分享链接在创建时已下发，服务端只保存哈希，无法再次取回',
    },
  });
}

async function attachFiles(env, collectionId, fileIds) {
  const cols = await env.DB.prepare('SELECT id, expires_at FROM files WHERE id IN (' + fileIds.map((_, i) => `?${i + 2}`).join(',') + ')')
    .bind(collectionId, ...fileIds)
    .all();
  const rows = cols.results || [];
  await env.DB.batch(
    fileIds.map((fid) => env.DB.prepare('UPDATE files SET collection_id = ?2 WHERE id = ?1').bind(fid, collectionId)),
  );
  // 集合有效期取成员最晚，任一永久则永久
  const agg = await env.DB.prepare(
    'SELECT SUM(CASE WHEN expires_at IS NULL THEN 1 ELSE 0 END) AS permanent, MAX(expires_at) AS maxExp FROM files WHERE collection_id = ?1',
  )
    .bind(collectionId)
    .first();
  const newExpiry = Number(agg?.permanent || 0) > 0 ? null : (agg?.maxExp ?? null);
  if (newExpiry !== null) {
    await env.DB.prepare('UPDATE collections SET expires_at = ?2 WHERE id = ?1 AND revoked_at IS NULL')
      .bind(collectionId, newExpiry)
      .run();
  }
  return rows;
}

// POST /api/admin/shares/:id/rotate
// 重新签发链接：只返回一次新的明文 token，数据库仍只保存哈希。
// 管理员显式操作才会轮换；旧链接会立即失效。
export async function handleRotate(env, collectionId) {
  const col = await env.DB.prepare(
    'SELECT id, title, expires_at FROM collections WHERE id = ?1',
  ).bind(collectionId).first();
  if (!col) return fail('SHARE_NOT_FOUND', '分享不存在', 404);

  const ts = now();
  if (col.expires_at !== null && col.expires_at !== undefined && col.expires_at <= ts) {
    return fail('SHARE_EXPIRED', '该分享已过期，请先延长文件保存期限', 410);
  }

  const available = await env.DB.prepare(
    "SELECT COUNT(*) AS c FROM files WHERE collection_id = ?1 AND status = 'ready' " +
      'AND (expires_at IS NULL OR expires_at > ?2)',
  ).bind(collectionId, ts).first();
  if (Number(available?.c || 0) === 0) {
    return fail('SHARE_EMPTY', '分享中没有仍然有效的文件', 410);
  }

  const token = randomToken(32);
  const tokenHash = await hashToken(token);
  await env.DB.prepare(
    "UPDATE collections SET share_token_hash = ?2, revoked_at = NULL, status = 'active' WHERE id = ?1",
  ).bind(collectionId, tokenHash).run();

  return ok({
    share: {
      id: collectionId,
      token,
      url: shareUrl(env, token),
      title: col.title ?? null,
      expiresAt: col.expires_at ?? null,
      rotatedAt: ts,
    },
  });
}

// POST /api/admin/files/:id/share/restore
// 从仍存在的云端文件恢复分享。若原集合还存在就轮换密钥；
// 若集合记录已丢失（files.collection_id 被外键置空），则为该文件新建集合。
export async function handleRestoreFileShare(env, fileId) {
  const file = await env.DB.prepare(
    'SELECT id, original_name, collection_id, expires_at, status FROM files WHERE id = ?1',
  ).bind(fileId).first();
  if (!file) return fail('FILE_NOT_FOUND', '云端文件不存在或已删除', 404);
  if (file.status !== 'ready') return fail('FILE_NOT_READY', '文件尚未上传完成，暂时不能创建分享链接', 409);

  if (file.collection_id) {
    const existing = await env.DB.prepare('SELECT id FROM collections WHERE id = ?1')
      .bind(file.collection_id).first();
    if (existing) return handleRotate(env, file.collection_id);
  }

  const ts = now();
  if (file.expires_at !== null && file.expires_at !== undefined && file.expires_at <= ts) {
    return fail('FILE_EXPIRED', '文件已过期，请先调整保存期限', 410);
  }

  const collectionId = randomId('col_');
  const token = randomToken(32);
  const tokenHash = await hashToken(token);
  await env.DB.prepare(
    "INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) " +
      "VALUES (?1, ?2, ?3, ?4, ?5, NULL, 'active')",
  ).bind(collectionId, tokenHash, file.original_name, ts, file.expires_at ?? null).run();

  await env.DB.prepare('UPDATE files SET collection_id = ?2 WHERE id = ?1')
    .bind(file.id, collectionId).run();

  return ok({
    share: {
      id: collectionId,
      token,
      url: shareUrl(env, token),
      title: file.original_name,
      expiresAt: file.expires_at ?? null,
      restored: true,
      rotatedAt: ts,
    },
  });
}

// GET /api/admin/shares
export async function handleList(env) {
  const rows = await env.DB.prepare(
    'SELECT c.id, c.title, c.created_at, c.expires_at, c.revoked_at, c.status, ' +
      '(SELECT COUNT(*) FROM files f WHERE f.collection_id = c.id) AS file_count, ' +
      '(SELECT COALESCE(SUM(f.size_bytes),0) FROM files f WHERE f.collection_id = c.id) AS total_bytes ' +
      'FROM collections c ORDER BY c.created_at DESC LIMIT 200',
  ).all();
  const ts = now();
  return ok({
    items: (rows.results || []).map((r) => ({
      id: r.id,
      title: r.title,
      createdAt: r.created_at,
      expiresAt: r.expires_at ?? null,
      revoked: Boolean(r.revoked_at),
      revokedAt: r.revoked_at ?? null,
      status: r.status,
      fileCount: Number(r.file_count || 0),
      totalBytes: Number(r.total_bytes || 0),
      expired: r.expires_at !== null && r.expires_at !== undefined ? r.expires_at <= ts : false,
    })),
  });
}

// DELETE /api/admin/shares/:id （撤销分享链接，不动文件本体）
export async function handleRevoke(env, collectionId) {
  const col = await env.DB.prepare('SELECT id, revoked_at FROM collections WHERE id = ?1').bind(collectionId).first();
  if (!col) return fail('SHARE_NOT_FOUND', '分享不存在', 404);
  if (col.revoked_at) return ok({ revoked: true, alreadyRevoked: true, id: collectionId });
  const ts = now();
  await env.DB.prepare("UPDATE collections SET revoked_at = ?2, status = 'revoked' WHERE id = ?1")
    .bind(collectionId, ts)
    .run();
  return ok({ revoked: true, id: collectionId, revokedAt: ts });
}
