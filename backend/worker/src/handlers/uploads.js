// 上传会话：init / 查询 / 分片签名 / 分片上报 / complete / abort
import { computePartPlan, validateParts, partRange, DEFAULT_MAX_PARTS } from '../parts.js';
import {
  abortMultipart,
  completeMultipart,
  createMultipart,
  isLocalMode,
  listParts,
  localCompleteMultipart,
  localDeleteAllParts,
  presignPartUrl,
  safeObjectKey,
} from '../r2.js';
import { activeStorageBytes, countR2Op, getSetting } from '../settings.js';
import { fail, isoOrNull, now, ok, randomId, randomToken, sha256hex, toInt } from '../util.js';

const MAX_NAME = 255;

export function sanitizeFileName(name) {
  const s = String(name || '')
    .replace(/[\\/\u0000-\u001f\u007f]/g, '_')
    .trim();
  return s.slice(0, MAX_NAME) || 'unnamed';
}

export function shareUrl(env, token) {
  const base = String(env.PUBLIC_SHARE_BASE_URL || 'https://clouddrop.pages.dev').replace(/\/+$/, '');
  return `${base}/s/${token}`;
}

async function createCollection(env, { title, expiresAt }) {
  const id = randomId('col_');
  const token = randomToken(32); // 256 bit，CSPRNG
  const tokenHash = await hashToken(token);
  const ts = now();
  await env.DB.prepare(
    'INSERT INTO collections (id, share_token_hash, title, created_at, expires_at, revoked_at, status) ' +
      "VALUES (?1, ?2, ?3, ?4, ?5, NULL, 'active')",
  )
    .bind(id, tokenHash, title || null, ts, expiresAt ?? null)
    .run();
  return { id, token };
}

export async function hashToken(token) {
  return sha256hex(String(token));
}

// ---------------- POST /api/admin/uploads/init ----------------
export async function handleInit(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return fail('BAD_JSON', '请求体不是合法 JSON');
  }

  const sizeBytes = toInt(body.sizeBytes, -1);
  if (sizeBytes <= 0) return fail('INVALID_SIZE', '文件大小必须大于 0');

  const maxFileSize = await getSetting(env, 'max_file_size_bytes', 5497558138880);
  if (sizeBytes > maxFileSize) {
    return fail('FILE_TOO_LARGE', `文件超过单文件上限（${maxFileSize} 字节）`, 413, { maxFileSizeBytes: maxFileSize });
  }

  const expiresAt = body.expiresAt === null || body.expiresAt === undefined ? null : toInt(body.expiresAt, 0);
  if (expiresAt !== null && expiresAt <= now()) {
    return fail('INVALID_EXPIRY', '保存期限必须晚于当前时间');
  }

  const maxParts = await getSetting(env, 'max_upload_parts', DEFAULT_MAX_PARTS);
  let plan;
  try {
    plan = computePartPlan(sizeBytes, { maxParts });
  } catch (e) {
    const code = String(e.message || e);
    if (code === 'TOO_MANY_PARTS') {
      return fail('TOO_MANY_PARTS', `分片数量超过上限 ${maxParts}，请增大分片或减小文件`, 400, { maxParts });
    }
    return fail('INVALID_SIZE', '无法为该大小计算分片', 400);
  }

  const fileName = sanitizeFileName(body.fileName);
  const mimeType = String(body.mimeType || 'application/octet-stream').slice(0, 200);
  const fileId = randomId('file_');
  const objectKey = safeObjectKey(fileId, fileName);
  const collectionId = typeof body.collectionId === 'string' && body.collectionId ? body.collectionId : null;

  if (collectionId) {
    const col = await env.DB.prepare('SELECT id, revoked_at, status FROM collections WHERE id = ?1')
      .bind(collectionId)
      .first();
    if (!col) return fail('COLLECTION_NOT_FOUND', '分享集合不存在', 404);
    if (col.revoked_at) return fail('COLLECTION_REVOKED', '该分享集合已撤销，无法再上传', 409);
  }

  // 原子配额预留：超额时 INSERT 影响 0 行
  const limit = await getSetting(env, 'max_active_storage_bytes', 8589934592);
  const ts = now();
  const insertSql =
    'INSERT INTO files (id, collection_id, original_name, object_key, mime_type, size_bytes, status, created_at, expires_at, reserved_bytes) ' +
    "SELECT ?1, ?2, ?3, ?4, ?5, ?6, 'pending', ?7, ?8, ?6 " +
    "WHERE (SELECT COALESCE(SUM(reserved_bytes), 0) FROM files WHERE status IN ('pending','uploading','ready')) + ?6 <= ?9";
  const inserted = await env.DB.prepare(insertSql)
    .bind(fileId, collectionId, fileName, objectKey, mimeType, sizeBytes, ts, expiresAt, limit)
    .run();
  if (!inserted.meta || inserted.meta.changes !== 1) {
    const used = await activeStorageBytes(env);
    return fail(
      'STORAGE_QUOTA_EXCEEDED',
      '存储额度不足：请先删除文件或调整额度',
      409,
      { usedBytes: used, limitBytes: limit, requestedBytes: sizeBytes, remainingBytes: Math.max(0, limit - used) },
    );
  }

  const sessionId = randomId('ups_');
  const local = isLocalMode(env);
  let uploadId = `local-${sessionId}`;

  try {
    if (!local) {
      uploadId = await createMultipart(env, objectKey, mimeType);
      await countR2Op(env, 'a');
    }
  } catch (e) {
    // 回滚配额预留
    await env.DB.prepare('DELETE FROM files WHERE id = ?1').bind(fileId).run();
    return fail('R2_ERROR', `对象存储创建上传任务失败：${String(e.message || e).slice(0, 200)}`, 502);
  }

  await env.DB.prepare(
    'INSERT INTO upload_sessions (id, file_id, r2_upload_id, object_key, part_size, total_parts, status, created_at, updated_at) ' +
      "VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'initiated', ?7, ?7)",
  )
    .bind(sessionId, fileId, uploadId, objectKey, plan.partSize, plan.totalParts, ts)
    .run();

  return ok({
    sessionId,
    fileId,
    uploadId,
    partSize: plan.partSize,
    totalParts: plan.totalParts,
    lastPartSize: plan.lastPartSize,
    sizeBytes,
    expiresAt,
    partMode: local ? 'local' : 'r2',
  });
}

async function loadSession(env, sessionId) {
  return env.DB.prepare('SELECT * FROM upload_sessions WHERE id = ?1').bind(sessionId).first();
}

// ---------------- GET /api/admin/uploads/:id ----------------
export async function handleGetSession(env, sessionId) {
  const s = await loadSession(env, sessionId);
  if (!s) return fail('SESSION_NOT_FOUND', '上传任务不存在', 404);
  const parts = await env.DB.prepare(
    'SELECT part_number, etag, size_bytes, uploaded_at FROM upload_parts WHERE session_id = ?1 ORDER BY part_number ASC',
  )
    .bind(sessionId)
    .all();
  const file = await env.DB.prepare('SELECT id, size_bytes, status, original_name, expires_at FROM files WHERE id = ?1')
    .bind(s.file_id)
    .first();
  return ok({
    session: {
      id: s.id,
      fileId: s.file_id,
      partSize: s.part_size,
      totalParts: s.total_parts,
      status: s.status,
      createdAt: s.created_at,
      updatedAt: s.updated_at,
      partMode: isLocalMode(env) ? 'local' : 'r2',
    },
    file,
    uploadedParts: (parts.results || []).map((p) => ({
      partNumber: p.part_number,
      etag: p.etag,
      size: p.size_bytes,
      uploadedAt: p.uploaded_at,
    })),
  });
}

// ---------------- POST /api/admin/uploads/:id/parts/presign ----------------
export async function handlePresignParts(request, env, sessionId) {
  const s = await loadSession(env, sessionId);
  if (!s) return fail('SESSION_NOT_FOUND', '上传任务不存在', 404);
  if (s.status === 'aborted' || s.status === 'completed') {
    return fail('SESSION_CLOSED', '上传任务已结束', 409);
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return fail('BAD_JSON', '请求体不是合法 JSON');
  }
  const numbers = Array.isArray(body.partNumbers) ? body.partNumbers : [];
  if (!numbers.length) return fail('NO_PARTS', '未指定 partNumbers');
  if (numbers.length > 200) return fail('TOO_MANY_PARTS_REQUEST', '单次最多签发 200 个分片', 400);

  const origin = new URL(request.url).origin;
  const ttl = Number(env.UPLOAD_URL_TTL_SECONDS || 900);
  const local = isLocalMode(env);
  const out = [];
  for (const raw of numbers) {
    const n = Number(raw);
    if (!Number.isInteger(n) || n < 1 || n > s.total_parts) {
      return fail('PART_OUT_OF_RANGE', `partNumber 越界：${raw}`, 400, { totalParts: s.total_parts });
    }
    const url = local
      ? `${origin}/api/dev/put/${s.id}/${n}`
      : await presignPartUrl(env, s.object_key, s.r2_upload_id, n);
    out.push({ partNumber: n, method: 'PUT', url, expiresIn: ttl });
  }
  return ok({ parts: out, expiresIn: ttl });
}

// ---------------- POST /api/admin/uploads/:id/parts ----------------
export async function handleReportParts(request, env, sessionId) {
  const s = await loadSession(env, sessionId);
  if (!s) return fail('SESSION_NOT_FOUND', '上传任务不存在', 404);
  if (s.status === 'aborted' || s.status === 'completed') return fail('SESSION_CLOSED', '上传任务已结束', 409);
  let body;
  try {
    body = await request.json();
  } catch {
    return fail('BAD_JSON', '请求体不是合法 JSON');
  }
  const parts = Array.isArray(body.parts) ? body.parts : [];
  if (!parts.length) return fail('NO_PARTS', '未上报任何分片');
  const file = await env.DB.prepare('SELECT size_bytes FROM files WHERE id = ?1').bind(s.file_id).first();
  const sizeBytes = Number(file?.size_bytes || 0);
  const ts = now();
  const stmt = env.DB.prepare(
    'INSERT INTO upload_parts (session_id, part_number, etag, size_bytes, uploaded_at) VALUES (?1, ?2, ?3, ?4, ?5) ' +
      'ON CONFLICT(session_id, part_number) DO UPDATE SET etag = excluded.etag, size_bytes = excluded.size_bytes, uploaded_at = excluded.uploaded_at',
  );
  const batch = [];
  for (const p of parts) {
    const n = Number(p.partNumber);
    if (!Number.isInteger(n) || n < 1 || n > s.total_parts) {
      return fail('PART_OUT_OF_RANGE', `partNumber 越界：${p.partNumber}`, 400);
    }
    const etag = String(p.etag || '').replace(/^"|"$/g, '');
    if (!etag) return fail('MISSING_ETAG', `分片 ${n} 缺少 ETag`);
    const expected = partRange(n, s.part_size, sizeBytes).length;
    batch.push(stmt.bind(sessionId, n, etag, expected, ts));
  }
  await env.DB.batch(batch);
  await env.DB.prepare("UPDATE upload_sessions SET status = 'uploading', updated_at = ?2 WHERE id = ?1 AND status = 'initiated'")
    .bind(sessionId, ts)
    .run();
  return ok({ recorded: batch.length });
}

// ---------------- POST /api/admin/uploads/:id/complete ----------------
export async function handleComplete(request, env, sessionId) {
  const s = await loadSession(env, sessionId);
  if (!s) return fail('SESSION_NOT_FOUND', '上传任务不存在', 404);
  if (s.status === 'completed') return fail('SESSION_ALREADY_COMPLETED', '该上传任务已完成', 409);
  if (s.status === 'aborted') return fail('SESSION_ABORTED', '该上传任务已中止', 409);

  const file = await env.DB.prepare('SELECT * FROM files WHERE id = ?1').bind(s.file_id).first();
  if (!file) return fail('FILE_NOT_FOUND', '文件记录不存在', 404);
  const sizeBytes = Number(file.size_bytes);

  let body = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }

  // 优先用客户端提交的 parts，否则用库里已上报的
  let parts = Array.isArray(body.parts) ? body.parts : null;
  if (!parts) {
    const rows = await env.DB.prepare(
      'SELECT part_number, etag, size_bytes FROM upload_parts WHERE session_id = ?1 ORDER BY part_number ASC',
    )
      .bind(sessionId)
      .all();
    parts = (rows.results || []).map((r) => ({ partNumber: r.part_number, etag: r.etag, size: r.size_bytes }));
  }

  const normalized = parts.map((p) => ({
    partNumber: Number(p.partNumber),
    etag: String(p.etag || '').replace(/^"|"$/g, ''),
    size: Number(p.size),
  }));

  const check = validateParts(normalized, s.total_parts, sizeBytes, s.part_size);
  if (!check.ok) {
    return fail('PART_VALIDATION_FAILED', `分片校验失败：${check.reason}`, 409, {
      reason: check.reason,
      expectedParts: s.total_parts,
      expectedSize: sizeBytes,
      got: normalized.length,
      partNumber: check.partNumber,
    });
  }

  const local = isLocalMode(env);
  try {
    if (local) {
      await env.DB.prepare("UPDATE upload_sessions SET status = 'completing', updated_at = ?2 WHERE id = ?1")
        .bind(sessionId, now())
        .run();
      await localCompleteMultipart(
        env,
        s.id,
        s.object_key,
        normalized.map((p) => p.partNumber),
      );
    } else {
      // 用 B2 的真实分片列表复核，避免客户端谎报
      const remote = await listParts(env, s.object_key, s.r2_upload_id);
      await countR2Op(env, 'a');
      const remoteMap = new Map(remote.map((p) => [p.partNumber, p]));
      const missing = [];
      const mismatch = [];
      let sum = 0;
      for (const p of normalized) {
        const r = remoteMap.get(p.partNumber);
        if (!r) {
          missing.push(p.partNumber);
          continue;
        }
        if (String(r.etag).toLowerCase() !== String(p.etag).toLowerCase()) mismatch.push(p.partNumber);
        sum += Number(r.size || 0);
      }
      if (missing.length || mismatch.length) {
        return fail('PARTS_NOT_UPLOADED', 'B2 上找不到匹配的分片，请重传后再完成', 409, {
          missingParts: missing.slice(0, 100),
          mismatchParts: mismatch.slice(0, 100),
        });
      }
      if (sum !== sizeBytes) {
        return fail('REMOTE_SIZE_MISMATCH', 'B2 分片总字节与声明大小不一致', 409, {
          expectedSize: sizeBytes,
          remoteSize: sum,
        });
      }
      await env.DB.prepare("UPDATE upload_sessions SET status = 'completing', updated_at = ?2 WHERE id = ?1")
        .bind(sessionId, now())
        .run();
      await completeMultipart(env, s.object_key, s.r2_upload_id, normalized);
      await countR2Op(env, 'a', 1);
    }
  } catch (e) {
    await env.DB.prepare("UPDATE upload_sessions SET status = 'uploading', updated_at = ?2 WHERE id = ?1")
      .bind(sessionId, now())
      .run();
    return fail('COMPLETE_FAILED', `完成上传失败：${String(e.message || e).slice(0, 300)}`, 502);
  }

  const ts = now();
  const checksum = typeof body.checksum === 'string' ? body.checksum.slice(0, 128) : null;
  await env.DB.batch([
    env.DB.prepare("UPDATE files SET status = 'ready', uploaded_at = ?2, checksum = COALESCE(?3, checksum) WHERE id = ?1").bind(
      file.id,
      ts,
      checksum,
    ),
    env.DB.prepare("UPDATE upload_sessions SET status = 'completed', updated_at = ?2 WHERE id = ?1").bind(sessionId, ts),
    env.DB.prepare('DELETE FROM upload_parts WHERE session_id = ?1').bind(sessionId),
  ]);

  // 若文件还没有集合，则自动建分享（单文件上传即得链接）
  let share = null;
  let collectionId = file.collection_id;
  if (!collectionId) {
    const created = await createCollection(env, {
      title: file.original_name,
      expiresAt: file.expires_at ?? null,
    });
    collectionId = created.id;
    await env.DB.prepare('UPDATE files SET collection_id = ?2 WHERE id = ?1').bind(file.id, created.id).run();
    share = { collectionId: created.id, token: created.token, url: shareUrl(env, created.token) };
  } else {
    const col = await env.DB.prepare('SELECT id, revoked_at, expires_at FROM collections WHERE id = ?1')
      .bind(collectionId)
      .first();
    share = {
      collectionId,
      token: null,
      url: null,
      revoked: Boolean(col?.revoked_at),
      expiresAt: col?.expires_at ?? null,
    };
  }

  return ok({
    file: {
      id: file.id,
      name: file.original_name,
      sizeBytes,
      status: 'ready',
      uploadedAt: ts,
      expiresAt: file.expires_at ?? null,
      expiresAtIso: isoOrNull(file.expires_at ?? null),
    },
    share,
  });
}

// ---------------- POST /api/admin/uploads/:id/abort ----------------
export async function handleAbort(env, sessionId) {
  const s = await loadSession(env, sessionId);
  if (!s) return fail('SESSION_NOT_FOUND', '上传任务不存在', 404);
  const local = isLocalMode(env);
  try {
    if (local) await localDeleteAllParts(env, s.id);
    else if (s.status !== 'completed') await abortMultipart(env, s.object_key, s.r2_upload_id);
  } catch (e) {
    // 中止失败也要让本地状态一致，B2 侧残留由清理任务兜底
    console.log(JSON.stringify({ note: 'abort_partial_failure', sessionId: s.id }));
  }
  const ts = now();
  await env.DB.batch([
    env.DB.prepare("UPDATE upload_sessions SET status = 'aborted', updated_at = ?2 WHERE id = ?1").bind(sessionId, ts),
    env.DB.prepare("UPDATE files SET status = 'deleted', reserved_bytes = 0 WHERE id = ?1").bind(s.file_id),
    env.DB.prepare('DELETE FROM upload_parts WHERE session_id = ?1').bind(sessionId),
  ]);
  return ok({ aborted: true });
}
