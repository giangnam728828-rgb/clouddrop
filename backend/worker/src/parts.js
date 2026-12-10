// 分片计划：Android 端与后端共用同一套规则（测试覆盖）
export const MiB = 1024 * 1024;
export const DEFAULT_PART_SIZE = 64 * MiB;
export const MIN_PART_SIZE = 5 * MiB; // R2/S3 非末片下限
export const MAX_PART_SIZE = 5 * 1024 * MiB; // 单分片上限 5 GiB
export const DEFAULT_MAX_PARTS = 10000;

/**
 * 计算分片大小与片数。
 * 规则：默认 64 MiB；若分片数超过上限，则按 size/maxParts 向上取整到 8 MiB 的倍数。
 */
export function computePartPlan(sizeBytes, options = {}) {
  const maxParts = options.maxParts || DEFAULT_MAX_PARTS;
  const defaultPartSize = options.defaultPartSize || DEFAULT_PART_SIZE;
  const minPartSize = options.minPartSize || MIN_PART_SIZE;
  const maxPartSize = options.maxPartSize || MAX_PART_SIZE;
  const step = options.step || 8 * MiB;

  if (!Number.isFinite(sizeBytes) || sizeBytes <= 0) {
    throw new Error('INVALID_SIZE');
  }
  if (!Number.isFinite(maxParts) || maxParts < 1) {
    throw new Error('INVALID_MAX_PARTS');
  }

  let partSize = defaultPartSize;
  let totalParts = Math.ceil(sizeBytes / partSize);

  if (totalParts > maxParts) {
    const raw = Math.ceil(sizeBytes / maxParts);
    partSize = Math.ceil(raw / step) * step;
    if (partSize < minPartSize) partSize = minPartSize;
    if (partSize > maxPartSize) partSize = maxPartSize;
    totalParts = Math.ceil(sizeBytes / partSize);
  }
  if (totalParts > maxParts) throw new Error('TOO_MANY_PARTS');
  if (totalParts < 1) throw new Error('INVALID_SIZE');

  const lastPartSize = sizeBytes - partSize * (totalParts - 1);
  return { partSize, totalParts, lastPartSize };
}

/** 第 n 个分片（1 基）在文件中的字节区间 */
export function partRange(partNumber, partSize, sizeBytes) {
  const start = (partNumber - 1) * partSize;
  const end = Math.min(start + partSize, sizeBytes);
  return { start, end, length: end - start };
}

/** 校验客户端提交的 parts 是否完整、连续、首尾正确 */
export function validateParts(parts, totalParts, sizeBytes, partSize) {
  if (!Array.isArray(parts) || parts.length !== totalParts) return { ok: false, reason: 'PART_COUNT_MISMATCH' };
  const seen = new Set();
  let sum = 0;
  for (const p of parts) {
    const n = Number(p.partNumber);
    if (!Number.isInteger(n) || n < 1 || n > totalParts) return { ok: false, reason: 'PART_NUMBER_OUT_OF_RANGE' };
    if (seen.has(n)) return { ok: false, reason: 'DUPLICATE_PART' };
    seen.add(n);
    if (!p.etag || typeof p.etag !== 'string') return { ok: false, reason: 'MISSING_ETAG' };
    const expected = partRange(n, partSize, sizeBytes).length;
    if (Number(p.size) !== expected) return { ok: false, reason: 'PART_SIZE_MISMATCH', partNumber: n };
    sum += expected;
  }
  if (sum !== sizeBytes) return { ok: false, reason: 'TOTAL_SIZE_MISMATCH' };
  return { ok: true };
}
