// 文件管理：列表 / 删除 / 改期限 / 管理员下载
import { deleteObject, isLocalMode, presignDownloadUrl } from '../r2.js';
import { fail, json, now, ok, clampInt, toInt } from '../util.js';
import { handleAbort } from './uploads.js';

const SORTABLE = {
  created_at: 'f.created_at',
  size_bytes: 'f.size_bytes',
  name: 'f.original_name',
};

export function extOf(name) {
  const s = String(name || '');
  const i = s.lastIndexOf('.');
  if (i <= 0 || i === s.length - 1) return '';
  const ext = s.slice(i + 1).toLowerCase();
  return /^[a-z0-9]{1,10}$/.test(ext) ? ext : '';
}

function shapeFile(row) {
  const expiresAt = row.expires_at ?? null;
  const remainingMs = expiresAt === null ? null : Math.max(0, expiresAt - now());
  return {
    id: row.id,
    name: row.original_name,
    ext: extOf(row.original_name),
    mimeType: row.mime_type,
    sizeBytes: Number(row.size_bytes || 0),
    status: row.status,
    createdAt: row.created_at,
    uploadedAt: row.uploaded_at ?? null,
    expiresAt,
    permanent: expiresAt === null,
    remainingMs,
    collectionId: row.collection_id ?? null,
    collectionStatus: row.collection_status ?? null,
    collectionRevoked: Boolean(row.collection_revoked_at),
  };
}

// GET /api/admin/files
export async function handleList(request, env) {
  const url = new URL(request.url);
  const sp = url.searchParams;
  const q = (sp.get('q') || '').trim().slice(0, 120);
  const ext = (sp.get('ext') || '').trim().toLowerCase().replace(/^\./, '');
  const sortKey = SORTABLE[sp.get('sort')] ? sp.get('sort') : 'created_at';
  const order = (sp.get('order') || 'desc').toLowerCase() === 'asc' ? 'ASC' : 'DESC';
  const limit = clampInt(sp.get('limit'), 1, 200, 50);
  const offset = Math.max(0, toInt(sp.get('offset'), 0));

  const where = ["f.status IN ('pending','uploading','ready','expired')"];
  const params = [];
  if (q) {
    where.push('f.original_name LIKE ?');
    params.push(`%${q}%`);
  }
  if (ext) {
    where.push('lower(f.original_name) LIKE ?');
    params.push(`%.${ext}`);
  }
  const whereSql = where.join(' AND ');
  const sql =
    'SELECT f.id, f.original_name, f.mime_type, f.size_bytes, f.status, f.created_at, f.uploaded_at, f.expires_at, ' +
    'f.collection_id, c.status AS collection_status, c.revoked_at AS collection_revoked_at ' +
    'FROM files f LEFT JOIN collections c ON c.id = f.collection_id ' +
    `WHERE ${whereSql} ORDER BY ${SORTABLE[sortKey]} ${order} LIMIT ? OFFSET ?`;

  const rows = await env.DB.prepare(sql)
    .bind(...params, limit, offset)
    .all();
  const totalRow = await env.DB.prepare(`SELECT COUNT(*) AS c FROM files f WHERE ${whereSql}`)
    .bind(...params)
    .first();

  return ok({
    items: (rows.results || []).map(shapeFile),
    total: Number(totalRow?.c || 0),
    limit,
    offset,
    sort: sortKey,
    order: order.toLowerCase(),
  });
}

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

// DELETE /api/admin/files/:id
export async function handleDelete(env, fileId) {
  const file = await env.DB.prepare('SELECT id, object_key, collection_id, status FROM files WHERE id = ?1')
    .bind(fileId)
    .first();
  if (!file) return fail('FILE_NOT_FOUND', '文件不存在或已删除', 404);

  const session = await env.DB.prepare('SELECT id, status FROM upload_sessions WHERE file_id = ?1').bind(fileId).first();
  if (session && ['initiated', 'uploading', 'completing'].includes(session.status)) {
    await handleAbort(env, session.id);
  }

  try {
    await removeObjectBytes(env, file.object_key);
  } catch (e) {
    return fail('R2_DELETE_FAILED', `删除对象存储文件失败：${String(e.message || e).slice(0, 200)}`, 502);
  }

  // 物理删除记录，同步 D1
  await env.DB.batch([
    env.DB.prepare('DELETE FROM upload_parts WHERE session_id IN (SELECT id FROM upload_sessions WHERE file_id = ?1)').bind(fileId),
    env.DB.prepare('DELETE FROM upload_sessions WHERE file_id = ?1').bind(fileId),
    env.DB.prepare('DELETE FROM files WHERE id = ?1').bind(fileId),
  ]);

  // 集合空了就一起删（分享链接随之失效）
  if (file.collection_id) {
    const left = await env.DB.prepare('SELECT COUNT(*) AS c FROM files WHERE collection_id = ?1')
      .bind(file.collection_id)
      .first();
    if (Number(left?.c || 0) === 0) {
      await env.DB.prepare('DELETE FROM collections WHERE id = ?1').bind(file.collection_id).run();
    }
  }
  return ok({ deleted: fileId });
}

// PATCH /api/admin/files/:id/expiry  body { expiresAt: number|null }
export async function handlePatchExpiry(request, env, fileId) {
  let body;
  try {
    body = await request.json();
  } catch {
    return fail('BAD_JSON', '请求体不是合法 JSON');
  }
  if (!('expiresAt' in body)) return fail('MISSING_EXPIRES_AT', '缺少 expiresAt 字段');
  const raw = body.expiresAt;
  const expiresAt = raw === null ? null : toInt(raw, 0);
  if (expiresAt !== null && expiresAt <= now()) {
    return fail('INVALID_EXPIRY', '新的到期时间必须晚于当前时间');
  }
  const file = await env.DB.prepare('SELECT id, collection_id FROM files WHERE id = ?1').bind(fileId).first();
  if (!file) return fail('FILE_NOT_FOUND', '文件不存在', 404);

  await env.DB.prepare('UPDATE files SET expires_at = ?2 WHERE id = ?1').bind(fileId, expiresAt).run();

  if (file.collection_id) {
    // 集合有效期 = 成员里最晚的；有成员永久则集合永久
    const agg = await env.DB.prepare(
      'SELECT COUNT(*) AS c, SUM(CASE WHEN expires_at IS NULL THEN 1 ELSE 0 END) AS permanent, MAX(expires_at) AS maxExp FROM files WHERE collection_id = ?1',
    )
      .bind(file.collection_id)
      .first();
    const newExpiry = Number(agg?.permanent || 0) > 0 ? null : (agg?.maxExp ?? null);
    await env.DB.prepare('UPDATE collections SET expires_at = ?2 WHERE id = ?1')
      .bind(file.collection_id, newExpiry)
      .run();
  }

  return ok({ id: fileId, expiresAt, permanent: expiresAt === null });
}

// GET /api/admin/files/:id/download
export async function handleAdminDownload(request, env, fileId) {
  const file = await env.DB.prepare('SELECT id, object_key, original_name, mime_type, status FROM files WHERE id = ?1')
    .bind(fileId)
    .first();
  if (!file) return fail('FILE_NOT_FOUND', '文件不存在', 404);
  if (file.status !== 'ready') return fail('FILE_NOT_READY', '文件尚未上传完成', 409);

  if (isLocalMode(env)) {
    return Response.redirect(new URL(`/api/dev/get/${file.id}`, request.url).toString(), 302);
  }
  const signed = await presignDownloadUrl(env, file.object_key, file.original_name, false);
  return new Response(null, { status: 302, headers: { location: signed, 'cache-control': 'no-store' } });
}
