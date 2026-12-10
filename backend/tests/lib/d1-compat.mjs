// D1 的最小兼容实现（node:sqlite 驱动），用于在没有 workerd 的环境里跑端到端测试。
// 只实现 CloudDrop 用到的那一小撮 API：prepare/bind/first/all/run/batch。
import { DatabaseSync } from 'node:sqlite';

function normalizeParam(v) {
  if (v === undefined || v === null) return null;
  if (typeof v === 'boolean') return v ? 1 : 0;
  if (typeof v === 'bigint') return Number(v);
  return v;
}

class Stmt {
  constructor(db, sql, params = []) {
    this.db = db;
    this.sql = sql;
    this.params = params;
  }

  bind(...params) {
    return new Stmt(this.db, this.sql, params.map(normalizeParam));
  }

  _prepared() {
    return this.db.prepare(this.sql);
  }

  async first() {
    const stmt = this._prepared();
    const row = stmt.get(...this.params);
    return row === undefined ? null : row;
  }

  async all() {
    const stmt = this._prepared();
    const rows = stmt.all(...this.params);
    return { success: true, results: rows, meta: { changes: 0, rows_read: rows.length } };
  }

  async run() {
    const stmt = this._prepared();
    const r = stmt.run(...this.params);
    return {
      success: true,
      results: [],
      meta: { changes: Number(r.changes || 0n), last_row_id: Number(r.lastInsertRowid || 0n) },
    };
  }
}

export class D1Compat {
  constructor(file) {
    this.db = new DatabaseSync(file);
    this.db.exec('PRAGMA foreign_keys = ON;');
  }

  prepare(sql) {
    return new Stmt(this.db, sql);
  }

  async batch(statements) {
    const out = [];
    this.db.exec('BEGIN');
    try {
      for (const s of statements) out.push(await s.run());
      this.db.exec('COMMIT');
    } catch (e) {
      this.db.exec('ROLLBACK');
      throw e;
    }
    return out;
  }

  async exec(sql) {
    this.db.exec(sql);
    return { count: 0 };
  }

  close() {
    this.db.close();
  }
}
