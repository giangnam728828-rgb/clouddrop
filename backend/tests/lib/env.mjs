// 本地运行时环境工厂：把 wrangler.toml + .dev.vars 变成 Worker 的 env
// 用于没有 workerd 的环境（如 proot 容器）做真实端到端测试
import fs from 'node:fs';
import path from 'node:path';
import { D1Compat } from './d1-compat.mjs';
import { createFsBucket } from './fs-bucket.mjs';

function parseIniLike(text) {
  const out = {};
  for (const line of text.split(/\r?\n/)) {
    const t = line.trim();
    if (!t || t.startsWith('#') || t.startsWith('[')) continue;
    const i = t.indexOf('=');
    if (i < 0) continue;
    const k = t.slice(0, i).trim();
    let v = t.slice(i + 1).trim();
    if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) v = v.slice(1, -1);
    out[k] = v;
  }
  return out;
}

function parseTomlVars(text) {
  const out = {};
  let inVars = false;
  for (const line of text.split(/\r?\n/)) {
    const t = line.trim();
    if (t.startsWith('[')) {
      inVars = t === '[vars]';
      continue;
    }
    if (!inVars || !t || t.startsWith('#')) continue;
    const i = t.indexOf('=');
    if (i < 0) continue;
    const k = t.slice(0, i).trim();
    let v = t.slice(i + 1).trim();
    // 去掉行内注释：引号内的 # 不算注释
    if (v.startsWith('"') || v.startsWith("'")) {
      const quote = v[0];
      const end = v.indexOf(quote, 1);
      v = end > 0 ? v.slice(0, end + 1) : v;
      v = v.slice(1, -1);
    } else {
      const hash = v.indexOf('#');
      if (hash >= 0) v = v.slice(0, hash).trim();
    }
    out[k] = v;
  }
  return out;
}

export async function createEnv({ backendDir, dataDir, overrides = {}, fresh = false }) {
  fs.mkdirSync(dataDir, { recursive: true });
  const dbFile = path.join(dataDir, 'clouddrop.db');
  if (fresh && fs.existsSync(dbFile)) fs.rmSync(dbFile);

  const DB = new D1Compat(dbFile);

  const migrationsDir = path.join(backendDir, 'migrations');
  const sqlFiles = fs.existsSync(migrationsDir)
    ? fs.readdirSync(migrationsDir).filter((f) => f.endsWith('.sql')).sort()
    : [];
  for (const f of sqlFiles) {
    DB.db.exec(fs.readFileSync(path.join(migrationsDir, f), 'utf8'));
  }

  const BUCKET = createFsBucket(path.join(dataDir, 'bucket'));

  const tomlPath = path.join(backendDir, 'wrangler.toml');
  const tomlVars = fs.existsSync(tomlPath) ? parseTomlVars(fs.readFileSync(tomlPath, 'utf8')) : {};
  const devVarsPath = path.join(backendDir, '.dev.vars');
  const devVars = fs.existsSync(devVarsPath) ? parseIniLike(fs.readFileSync(devVarsPath, 'utf8')) : {};

  const env = {
    DB,
    BUCKET,
    ...tomlVars,
    ...devVars,
    ...overrides,
    __close() {
      DB.close();
    },
  };
  return env;
}
