const MAX_DIRECTORY_BYTES = 16 * 1024 * 1024;
const MAX_ENTRY_BYTES = 64 * 1024 * 1024;
const utf8 = new TextDecoder('utf-8', { fatal: false });

function u16(view, offset) { return view.getUint16(offset, true); }
function u32(view, offset) { return view.getUint32(offset, true); }
function u64(view, offset) {
  const value = view.getBigUint64(offset, true);
  if (value > BigInt(Number.MAX_SAFE_INTEGER)) throw new Error('ZIP64 数值超出安全范围');
  return Number(value);
}
function bytesView(bytes) { return new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength); }

async function readExact(readRange, start, end) {
  if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end < start) {
    throw new Error('ZIP 字节范围无效');
  }
  const value = await readRange(start, end);
  const bytes = value instanceof Uint8Array ? value : new Uint8Array(value);
  if (bytes.byteLength !== end - start + 1) throw new Error('ZIP 存储端没有返回完整的分段数据');
  return bytes;
}

function zip64Values(extra, needUncompressed, needCompressed, needOffset) {
  const view = bytesView(extra);
  let p = 0;
  while (p + 4 <= extra.length) {
    const id = u16(view, p);
    const size = u16(view, p + 2);
    const start = p + 4;
    if (start + size > extra.length) break;
    if (id === 0x0001) {
      let cursor = start;
      const end = start + size;
      const out = {};
      if (needUncompressed) { if (cursor + 8 > end) throw new Error('ZIP64 文件大小字段缺失'); out.uncompressedSize = u64(view, cursor); cursor += 8; }
      if (needCompressed) { if (cursor + 8 > end) throw new Error('ZIP64 压缩大小字段缺失'); out.compressedSize = u64(view, cursor); cursor += 8; }
      if (needOffset) { if (cursor + 8 > end) throw new Error('ZIP64 文件偏移字段缺失'); out.localOffset = u64(view, cursor); }
      return out;
    }
    p = start + size;
  }
  throw new Error('ZIP64 扩展字段缺失');
}

export async function readZipDirectory(fileSize, readRange) {
  if (!Number.isSafeInteger(fileSize) || fileSize < 22) throw new Error('文件太小，不是有效 ZIP');
  const tailStart = Math.max(0, fileSize - 22 - 65535);
  const tail = await readExact(readRange, tailStart, fileSize - 1);
  const tailView = bytesView(tail);
  let eocd = -1;
  for (let p = tail.length - 22; p >= 0; p--) {
    if (u32(tailView, p) === 0x06054b50) {
      const commentLength = u16(tailView, p + 20);
      if (p + 22 + commentLength === tail.length) { eocd = p; break; }
    }
  }
  if (eocd < 0) throw new Error('找不到 ZIP 目录结束记录');
  let entriesCount = u16(tailView, eocd + 10);
  let directorySize = u32(tailView, eocd + 12);
  let directoryOffset = u32(tailView, eocd + 16);

  if (entriesCount === 0xffff || directorySize === 0xffffffff || directoryOffset === 0xffffffff) {
    const absoluteEocd = tailStart + eocd;
    const locator = await readExact(readRange, absoluteEocd - 20, absoluteEocd - 1);
    const lv = bytesView(locator);
    if (u32(lv, 0) !== 0x07064b50) throw new Error('ZIP64 定位记录缺失');
    const zip64Offset = u64(lv, 8);
    const record = await readExact(readRange, zip64Offset, zip64Offset + 55);
    const zv = bytesView(record);
    if (u32(zv, 0) !== 0x06064b50) throw new Error('ZIP64 目录结束记录无效');
    entriesCount = u64(zv, 32);
    directorySize = u64(zv, 40);
    directoryOffset = u64(zv, 48);
  }
  if (entriesCount > 100000) throw new Error('压缩包条目超过 100000 个，暂不在线展开');
  if (directorySize > MAX_DIRECTORY_BYTES) throw new Error('ZIP 目录超过 16 MB 安全上限');
  if (directoryOffset + directorySize > fileSize) throw new Error('ZIP 目录偏移超出文件范围');

  const directory = directorySize ? await readExact(readRange, directoryOffset, directoryOffset + directorySize - 1) : new Uint8Array();
  const view = bytesView(directory);
  const entries = [];
  let p = 0;
  for (let index = 0; index < entriesCount; index++) {
    if (p + 46 > directory.length || u32(view, p) !== 0x02014b50) throw new Error('ZIP 中央目录结构损坏');
    const flags = u16(view, p + 8);
    const method = u16(view, p + 10);
    let compressedSize = u32(view, p + 20);
    let uncompressedSize = u32(view, p + 24);
    const nameLength = u16(view, p + 28);
    const extraLength = u16(view, p + 30);
    const commentLength = u16(view, p + 32);
    let localOffset = u32(view, p + 42);
    const end = p + 46 + nameLength + extraLength + commentLength;
    if (end > directory.length) throw new Error('ZIP 目录字段长度无效');
    const nameBytes = directory.subarray(p + 46, p + 46 + nameLength);
    const extra = directory.subarray(p + 46 + nameLength, p + 46 + nameLength + extraLength);
    if (uncompressedSize === 0xffffffff || compressedSize === 0xffffffff || localOffset === 0xffffffff) {
      const values = zip64Values(extra, uncompressedSize === 0xffffffff, compressedSize === 0xffffffff, localOffset === 0xffffffff);
      if (values.uncompressedSize !== undefined) uncompressedSize = values.uncompressedSize;
      if (values.compressedSize !== undefined) compressedSize = values.compressedSize;
      if (values.localOffset !== undefined) localOffset = values.localOffset;
    }
    const name = utf8.decode(nameBytes);
    entries.push({
      id: String(index),
      name,
      flags,
      method,
      compressedSize,
      uncompressedSize,
      localOffset,
      directory: name.endsWith('/'),
      encrypted: Boolean(flags & 1),
    });
    p = end;
  }
  return entries;
}

async function collectLimited(stream, expectedSize) {
  const reader = stream.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_ENTRY_BYTES || total > expectedSize) {
        await reader.cancel();
        throw new Error('解压后的文件超过 64 MB 安全上限或声明大小');
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  if (total !== expectedSize) throw new Error('ZIP 条目解压后大小与目录记录不一致');
  const result = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) { result.set(chunk, offset); offset += chunk.byteLength; }
  return result;
}

export async function readZipEntry(entry, readRange) {
  if (entry.directory) throw new Error('不能读取文件夹条目');
  if (entry.encrypted) throw new Error('这个 ZIP 条目已加密，暂不支持在线读取');
  if (entry.uncompressedSize > MAX_ENTRY_BYTES || entry.compressedSize > MAX_ENTRY_BYTES) {
    throw new Error('单个条目超过 64 MB 在线读取上限');
  }
  if (entry.method !== 0 && entry.method !== 8) throw new Error('暂不支持此 ZIP 压缩算法（仅支持 Stored 和 Deflate）');
  const local = await readExact(readRange, entry.localOffset, entry.localOffset + 29);
  const lv = bytesView(local);
  if (u32(lv, 0) !== 0x04034b50) throw new Error('ZIP 本地文件头无效');
  const nameLength = u16(lv, 26);
  const extraLength = u16(lv, 28);
  const dataStart = entry.localOffset + 30 + nameLength + extraLength;
  const compressed = entry.compressedSize
    ? await readExact(readRange, dataStart, dataStart + entry.compressedSize - 1)
    : new Uint8Array();
  if (entry.method === 0) {
    if (compressed.byteLength !== entry.uncompressedSize) throw new Error('ZIP Stored 条目大小不匹配');
    return compressed;
  }
  if (typeof DecompressionStream !== 'function') throw new Error('当前运行环境不支持 Deflate 解压');
  let stream;
  try {
    stream = new Blob([compressed]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
  } catch {
    throw new Error('当前运行环境不支持 ZIP Deflate 解压格式');
  }
  return collectLimited(stream, entry.uncompressedSize);
}
