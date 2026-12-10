// 设置与配额
export async function getSetting(env, key, fallback) {
  const row = await env.DB.prepare('SELECT value FROM settings WHERE key = ?1').bind(key).first();
  if (!row) return fallback;
  const n = Number(row.value);
  return Number.isFinite(n) ? n : fallback;
}

export async function setSetting(env, key, value) {
  await env.DB.prepare(
    'INSERT INTO settings (key, value, updated_at) VALUES (?1, ?2, ?3) ' +
      'ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at',
  )
    .bind(key, String(value), Date.now())
    .run();
}

/** 已预留的活跃存储字节数（含进行中上传，防止并发超配额） */
export async function activeStorageBytes(env) {
  const row = await env.DB.prepare(
    "SELECT COALESCE(SUM(reserved_bytes), 0) AS used FROM files WHERE status IN ('pending','uploading','ready')",
  ).first();
  return Number(row?.used || 0);
}

export async function quotaSnapshot(env) {
  const limit = await getSetting(env, 'max_active_storage_bytes', 8589934592);
  const used = await activeStorageBytes(env);
  return { limit, used, remaining: Math.max(0, limit - used), percent: limit > 0 ? used / limit : 0 };
}

export async function countR2Op(env, kind, count = 1) {
  const day = new Date().toISOString().slice(0, 10);
  const col = kind === 'a' ? 'class_a' : 'class_b';
  try {
    await env.DB.prepare(
      `INSERT INTO r2_usage (day, class_a, class_b, egress_bytes) VALUES (?1, ?2, ?3, 0) ` +
        `ON CONFLICT(day) DO UPDATE SET ${col} = ${col} + excluded.${col}`,
    )
      .bind(day, kind === 'a' ? count : 0, kind === 'b' ? count : 0)
      .run();
  } catch {
    /* 计数失败不影响主流程 */
  }
}
