-- CloudDrop D1 schema v1
-- 时间统一 Unix 毫秒（UTC）INTEGER；expires_at IS NULL 表示永久。

CREATE TABLE IF NOT EXISTS collections (
  id               TEXT PRIMARY KEY,
  share_token_hash TEXT NOT NULL UNIQUE,   -- 只存分享密钥的 SHA-256，不存明文
  title            TEXT,
  created_at       INTEGER NOT NULL,
  expires_at       INTEGER,                -- NULL = 永久
  revoked_at       INTEGER,
  status           TEXT NOT NULL DEFAULT 'active'  -- active | revoked | expired | empty
);

CREATE TABLE IF NOT EXISTS files (
  id             TEXT PRIMARY KEY,
  collection_id  TEXT REFERENCES collections(id) ON DELETE SET NULL,
  original_name  TEXT NOT NULL,
  object_key     TEXT NOT NULL UNIQUE,
  mime_type      TEXT,
  size_bytes     INTEGER NOT NULL,
  reserved_bytes INTEGER NOT NULL DEFAULT 0,   -- 配额预留（= size_bytes，删除即释放）
  status         TEXT NOT NULL,                -- pending | uploading | ready | expired | deleted | failed
  created_at     INTEGER NOT NULL,
  uploaded_at    INTEGER,
  expires_at     INTEGER,
  checksum       TEXT
);

CREATE TABLE IF NOT EXISTS upload_sessions (
  id            TEXT PRIMARY KEY,
  file_id       TEXT NOT NULL UNIQUE REFERENCES files(id) ON DELETE CASCADE,
  r2_upload_id  TEXT NOT NULL,
  object_key    TEXT NOT NULL,
  part_size     INTEGER NOT NULL,
  total_parts   INTEGER NOT NULL,
  status        TEXT NOT NULL,   -- initiated | uploading | completing | completed | aborted | expired
  created_at    INTEGER NOT NULL,
  updated_at    INTEGER NOT NULL
);

-- 断点续传的核心：已成功的分片。没有这张表就无法「只重传失败分片」。
CREATE TABLE IF NOT EXISTS upload_parts (
  session_id  TEXT NOT NULL REFERENCES upload_sessions(id) ON DELETE CASCADE,
  part_number INTEGER NOT NULL,
  etag        TEXT NOT NULL,
  size_bytes  INTEGER NOT NULL DEFAULT 0,
  uploaded_at INTEGER NOT NULL,
  PRIMARY KEY (session_id, part_number)
);

CREATE TABLE IF NOT EXISTS login_attempts (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  ip_hash      TEXT NOT NULL,
  attempted_at INTEGER NOT NULL,
  success      INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS sessions (
  id         TEXT PRIMARY KEY,          -- sid（不透明随机串）
  token_hash TEXT NOT NULL UNIQUE,      -- 令牌的 SHA-256
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  revoked_at INTEGER
);

CREATE TABLE IF NOT EXISTS settings (
  key        TEXT PRIMARY KEY,
  value      TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS r2_usage (
  day          TEXT PRIMARY KEY,       -- YYYY-MM-DD (UTC)
  class_a      INTEGER NOT NULL DEFAULT 0,
  class_b      INTEGER NOT NULL DEFAULT 0,
  egress_bytes INTEGER NOT NULL DEFAULT 0
);

-- ---------- 索引（避免全表扫描） ----------
CREATE UNIQUE INDEX IF NOT EXISTS idx_collections_token   ON collections(share_token_hash);
CREATE INDEX IF NOT EXISTS        idx_collections_expiry  ON collections(expires_at) WHERE expires_at IS NOT NULL;
CREATE INDEX IF NOT EXISTS        idx_collections_status  ON collections(status, created_at DESC);
CREATE INDEX IF NOT EXISTS        idx_files_collection    ON files(collection_id);
CREATE INDEX IF NOT EXISTS        idx_files_status_expiry ON files(status, expires_at);
CREATE INDEX IF NOT EXISTS        idx_files_created       ON files(created_at DESC);
CREATE INDEX IF NOT EXISTS        idx_files_active        ON files(status) WHERE status IN ('pending','uploading','ready');
CREATE INDEX IF NOT EXISTS        idx_sessions_status_upd ON upload_sessions(status, updated_at);
CREATE INDEX IF NOT EXISTS        idx_parts_session       ON upload_parts(session_id, part_number);
CREATE INDEX IF NOT EXISTS        idx_attempts_ip_time    ON login_attempts(ip_hash, attempted_at);
CREATE INDEX IF NOT EXISTS        idx_sessions_expiry     ON sessions(expires_at);
CREATE INDEX IF NOT EXISTS        idx_sessions_token      ON sessions(token_hash);

-- ---------- 默认设置（额度可在 App/接口里调整） ----------
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES ('max_active_storage_bytes', '8589934592', 0);
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES ('max_file_size_bytes', '5497558138880', 0);
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES ('max_upload_parts', '10000', 0);
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES ('r2_daily_class_a_alert', '10000', 0);
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES ('schema_version', '1', 0);
