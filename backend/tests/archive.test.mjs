import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readZipDirectory, readZipEntry } from '../worker/src/zip.js';

function makeStoredZip(name, value) {
  const encoder = new TextEncoder();
  const nameBytes = encoder.encode(name);
  const data = encoder.encode(value);
  const local = new Uint8Array(30 + nameBytes.length + data.length);
  const lv = new DataView(local.buffer);
  lv.setUint32(0, 0x04034b50, true);
  lv.setUint16(4, 20, true);
  lv.setUint16(8, 0, true);
  lv.setUint32(18, data.length, true);
  lv.setUint32(22, data.length, true);
  lv.setUint16(26, nameBytes.length, true);
  local.set(nameBytes, 30);
  local.set(data, 30 + nameBytes.length);

  const central = new Uint8Array(46 + nameBytes.length);
  const cv = new DataView(central.buffer);
  cv.setUint32(0, 0x02014b50, true);
  cv.setUint16(4, 20, true);
  cv.setUint16(6, 20, true);
  cv.setUint16(10, 0, true);
  cv.setUint32(20, data.length, true);
  cv.setUint32(24, data.length, true);
  cv.setUint16(28, nameBytes.length, true);
  cv.setUint32(42, 0, true);
  central.set(nameBytes, 46);

  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(8, 1, true);
  ev.setUint16(10, 1, true);
  ev.setUint32(12, central.length, true);
  ev.setUint32(16, local.length, true);

  const all = new Uint8Array(local.length + central.length + eocd.length);
  all.set(local, 0);
  all.set(central, local.length);
  all.set(eocd, local.length + central.length);
  return all;
}

function rangeReader(bytes) {
  return async (start, end) => bytes.slice(start, end + 1);
}

test('reads ZIP central directory using bounded byte ranges and extracts a stored file', async () => {
  const bytes = makeStoredZip('characters/readme.md', '# Character assets');
  const readRange = rangeReader(bytes);
  const entries = await readZipDirectory(bytes.length, readRange);
  assert.equal(entries.length, 1);
  assert.equal(entries[0].name, 'characters/readme.md');
  assert.equal(entries[0].method, 0);
  const extracted = await readZipEntry(entries[0], readRange);
  assert.equal(new TextDecoder().decode(extracted), '# Character assets');
});

test('rejects encrypted ZIP entries rather than returning unreadable bytes', async () => {
  const bytes = makeStoredZip('secret.txt', 'secret');
  const entries = await readZipDirectory(bytes.length, rangeReader(bytes));
  entries[0].encrypted = true;
  await assert.rejects(() => readZipEntry(entries[0], rangeReader(bytes)), /已加密/);
});

test('rejects malformed central directories', async () => {
  const bytes = new Uint8Array(64);
  await assert.rejects(() => readZipDirectory(bytes.length, rangeReader(bytes)), /目录结束记录/);
});
