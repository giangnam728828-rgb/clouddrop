import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  computePartPlan,
  partRange,
  validateParts,
  MiB,
  DEFAULT_PART_SIZE,
} from '../worker/src/parts.js';

test('分片：小文件用默认 64MiB，一片即可', () => {
  const plan = computePartPlan(1024);
  assert.equal(plan.partSize, DEFAULT_PART_SIZE);
  assert.equal(plan.totalParts, 1);
  assert.equal(plan.lastPartSize, 1024);
});

test('分片：64MiB 整片边界不产生空分片', () => {
  const plan = computePartPlan(64 * MiB);
  assert.equal(plan.totalParts, 1);
  assert.equal(plan.lastPartSize, 64 * MiB);
  const plan2 = computePartPlan(64 * MiB + 1);
  assert.equal(plan2.totalParts, 2);
  assert.equal(plan2.lastPartSize, 1);
});

test('分片：500MB / 1GB / 5GB 都用 64MiB', () => {
  for (const size of [500 * MiB, 1024 * MiB, 5 * 1024 * MiB]) {
    const plan = computePartPlan(size);
    assert.equal(plan.partSize, 64 * MiB);
    assert.ok(plan.totalParts <= 10000);
  }
});

test('分片：超过 10000 片时自动增大分片', () => {
  const size = 700 * 1024 * MiB; // 700GiB
  const plan = computePartPlan(size);
  assert.ok(plan.totalParts <= 10000, `parts=${plan.totalParts}`);
  assert.ok(plan.partSize > 64 * MiB);
  assert.equal(plan.partSize % (8 * MiB), 0, '分片大小应是 8MiB 的整数倍');
  assert.ok(plan.partSize >= 5 * MiB);
});

test('分片：5TiB 上限仍能装进 10000 片', () => {
  const size = 5 * 1024 * 1024 * MiB; // 5TiB
  const plan = computePartPlan(size);
  assert.ok(plan.totalParts <= 10000);
  assert.ok(plan.partSize <= 5 * 1024 * MiB);
});

test('分片：非法大小抛错', () => {
  assert.throws(() => computePartPlan(0), /INVALID_SIZE/);
  assert.throws(() => computePartPlan(-1), /INVALID_SIZE/);
});

test('partRange：区间正确且末片短于整片', () => {
  const size = 10 * MiB;
  const plan = computePartPlan(size, { defaultPartSize: 4 * MiB });
  assert.equal(plan.totalParts, 3);
  assert.deepEqual(partRange(1, plan.partSize, size), { start: 0, end: 4 * MiB, length: 4 * MiB });
  assert.deepEqual(partRange(3, plan.partSize, size), { start: 8 * MiB, end: 10 * MiB, length: 2 * MiB });
});

test('validateParts：完整分片通过', () => {
  const size = 10 * MiB;
  const plan = computePartPlan(size, { defaultPartSize: 4 * MiB });
  const parts = [1, 2, 3].map((n) => ({
    partNumber: n,
    etag: `etag-${n}`,
    size: partRange(n, plan.partSize, size).length,
  }));
  assert.equal(validateParts(parts, plan.totalParts, size, plan.partSize).ok, true);
});

test('validateParts：缺片/重复/尺寸不符都被拒绝', () => {
  const size = 10 * MiB;
  const plan = computePartPlan(size, { defaultPartSize: 4 * MiB });
  const okParts = [1, 2, 3].map((n) => ({
    partNumber: n,
    etag: `e${n}`,
    size: partRange(n, plan.partSize, size).length,
  }));
  assert.equal(validateParts(okParts.slice(0, 2), plan.totalParts, size, plan.partSize).reason, 'PART_COUNT_MISMATCH');
  const dup = [okParts[0], okParts[0], okParts[2]];
  assert.equal(validateParts(dup, plan.totalParts, size, plan.partSize).reason, 'DUPLICATE_PART');
  const badSize = [okParts[0], okParts[1], { ...okParts[2], size: 123 }];
  assert.equal(validateParts(badSize, plan.totalParts, size, plan.partSize).reason, 'PART_SIZE_MISMATCH');
  const noEtag = [okParts[0], okParts[1], { ...okParts[2], etag: '' }];
  assert.equal(validateParts(noEtag, plan.totalParts, size, plan.partSize).reason, 'MISSING_ETAG');
});
