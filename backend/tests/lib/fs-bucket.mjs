// 文件系统版 R2 绑定（get/put/head/delete/list），用于本地端到端测试。
// 真实字节写盘、真实流式读取，不是内存假象。
import fs from 'node:fs';
import { mkdir, rm, stat, readdir } from 'node:fs/promises';
import path from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';

export function createFsBucket(rootDir) {
  const fileOf = (key) => path.join(rootDir, encodeURIComponent(String(key)));

  async function ensureDir(p) {
    await mkdir(path.dirname(p), { recursive: true });
  }

  return {
    async put(key, body, opts = {}) {
      const p = fileOf(key);
      await ensureDir(p);
      if (body instanceof ReadableStream) {
        await pipeline(Readable.fromWeb(body), fs.createWriteStream(p));
      } else if (typeof body === 'string') {
        await fs.promises.writeFile(p, body);
      } else if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) {
        await fs.promises.writeFile(p, Buffer.from(body instanceof ArrayBuffer ? body : body.buffer));
      } else {
        await fs.promises.writeFile(p, Buffer.from([]));
      }
      const st = await stat(p);
      return { key, size: st.size, etag: `"fs-${st.size}-${st.mtimeMs}"`, httpMetadata: opts.httpMetadata || {} };
    },

    async get(key) {
      const p = fileOf(key);
      try {
        const st = await stat(p);
        if (!st.isFile()) return null;
        return {
          key,
          size: st.size,
          body: Readable.toWeb(fs.createReadStream(p)),
          httpMetadata: {},
        };
      } catch {
        return null;
      }
    },

    async head(key) {
      try {
        const st = await stat(fileOf(key));
        return { key, size: st.size };
      } catch {
        return null;
      }
    },

    async delete(key) {
      await rm(fileOf(key), { force: true });
    },

    async list(opts = {}) {
      const prefix = opts.prefix || '';
      const limit = opts.limit || 1000;
      const objects = [];
      let entries = [];
      try {
        entries = await readdir(rootDir);
      } catch {
        return { objects, truncated: false };
      }
      for (const name of entries) {
        let decoded;
        try {
          decoded = decodeURIComponent(name);
        } catch {
          decoded = name;
        }
        if (!decoded.startsWith(prefix)) continue;
        const st = await stat(path.join(rootDir, name));
        objects.push({ key: decoded, size: st.size });
        if (objects.length >= limit) break;
      }
      return { objects, truncated: false };
    },
  };
}
