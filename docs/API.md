# CloudDrop API 文档

所有接口返回 JSON；成功为 `{"ok":true,...}`，失败为
`{"ok":false,"error":{"code":"...","message":"..."}}`，并带对应 HTTP 状态码。

- 基础地址：`https://clouddrop-api.<你的子域>.workers.dev`
- 鉴权：除登录与公开接口外，全部需要 `Authorization: Bearer <token>`
- 时间：所有时间戳为 **Unix 毫秒（UTC）整数**；`expiresAt = null` 表示永久
- 失败码：`UNAUTHORIZED`(401)、`SHARE_EXPIRED`/`SHARE_REVOKED`/`FILE_EXPIRED`(410)、`STORAGE_QUOTA_EXCEEDED`(409) 等

---

## 健康检查

### `GET /api/health`
```json
{"ok":true,"service":"clouddrop-api","version":"1.0.0","time":1730000000000,
 "db":"ok","r2":"configured","storage":{"provider":"backblaze-b2","status":"configured"},"localMode":false}

> `r2` 是为兼容旧版 App 保留的字段；生产对象存储实际为 Backblaze B2。以 `storage.provider` 和 `storage.status` 为准。
```

---

## 管理员

### `POST /api/admin/login`
```json
{"password":"..."}
→ {"ok":true,"token":"v1.<payload>.<sig>","expiresAt":1730000000000,"ttlSeconds":2592000}
```
- 同一 IP 15 分钟内失败 5 次 → `429 RATE_LIMITED`（带 `Retry-After`）
- 失败响应含 `remainingAttempts`

### `GET /api/admin/me`
```json
{"ok":true,"admin":true,"sessionId":"...","expiresAt":...,"version":"1.0.0","shareCount":2}
```

### `POST /api/admin/logout`
立即吊销当前会话（写 `sessions.revoked_at`），之后旧令牌返回 401。

### `GET /api/admin/stats`
```json
{"ok":true,
 "storage":{"usedBytes":123456,"limitBytes":8589934592,"remainingBytes":...,"percent":0.014,
            "filesReady":3,"filesReadyBytes":...},
 "tasks":{"active":1,"byStatus":{"initiated":1,"uploading":0},"failed":0},
 "shares":{"total":2,"active":2},
 "r2":{"day":"2026-12-11","classA":12,"classB":0,"egressBytes":0,"alert":false,"alertThreshold":10000},
 "serverTime":..., "version":"1.0.0","localMode":false}
```

### `GET /api/admin/settings` / `PATCH /api/admin/settings`
可改：`max_active_storage_bytes`、`max_file_size_bytes`、`max_upload_parts`、`r2_daily_class_a_alert`。其中 `r2` / `r2_daily_class_a_alert` 是历史兼容字段，计数仅为应用侧操作估算，不是 Backblaze 账单或 Class A/B 的精确用量。

---

## 文件

### `GET /api/admin/files`
查询参数：`q`（名称模糊）、`ext`（扩展名）、`sort`（`created_at|size_bytes|name`）、`order`（`asc|desc`）、`limit`(≤200)、`offset`。

```json
{"ok":true,"items":[{"id":"file_...","name":"a.zip","ext":"zip","sizeBytes":123,
  "status":"ready","createdAt":...,"uploadedAt":...,"expiresAt":null,"permanent":true,
  "remainingMs":null,"collectionId":"col_...","collectionStatus":"active","collectionRevoked":false}],
 "total":1,"limit":50,"offset":0,"sort":"created_at","order":"desc"}
```

### `DELETE /api/admin/files/:id`
删除 B2 对象 + D1 记录；集合空了会一起删掉（分享链接随之失效）。

### `PATCH /api/admin/files/:id/expiry`
```json
{"expiresAt": 1735689600000}   // 或 null 表示永久
```

### `GET /api/admin/files/:id/download`
`302` 跳转到 B2 预签名下载地址（1 小时有效）。

---

## 上传（分片直传 Backblaze B2）

### `POST /api/admin/uploads/init`
```json
{"fileName":"big.bin","mimeType":"application/octet-stream","sizeBytes":1073741824,
 "expiresAt":1735689600000,"collectionId":"col_可选"}
→ {"ok":true,"sessionId":"ups_...","fileId":"file_...","uploadId":"...",
   "partSize":67108864,"totalParts":16,"lastPartSize":67108864,
   "partMode":"r2","expiresAt":...}
```

> `partMode: "r2"` 是旧版兼容枚举，生产实际使用 Backblaze B2 S3 兼容接口。
- 分片规则：默认 64 MiB；`ceil(size/64MiB) > max_upload_parts` 时按 `size/maxParts` 向上取整到 8 MiB 倍数（≥5 MiB）
- 创建前**原子预占配额**，超额返回 `409 STORAGE_QUOTA_EXCEEDED`（含 `usedBytes/limitBytes/requestedBytes`）

### `GET /api/admin/uploads/:id`
断点续传对账用：
```json
{"ok":true,"session":{"id":"ups_...","partSize":...,"totalParts":16,"status":"uploading"},
 "file":{...},"uploadedParts":[{"partNumber":1,"etag":"...","size":67108864,"uploadedAt":...}]}
```

### `POST /api/admin/uploads/:id/parts/presign`
```json
{"partNumbers":[1,2,3]}
→ {"ok":true,"parts":[{"partNumber":1,"method":"PUT","url":"https://s3.us-east-005.backblazeb2.com/clouddrop-files/objects/...","expiresIn":900}],"expiresIn":900}
```
URL 15 分钟有效。App 直接把分片 PUT 到这个地址，**不经过 Worker**。

### `POST /api/admin/uploads/:id/parts`
```json
{"parts":[{"partNumber":1,"etag":"\"abc\""}]}
```
分批上报，写入 `upload_parts`（断点续传的依据）。

### `POST /api/admin/uploads/:id/complete`
```json
{"parts":[{"partNumber":1,"etag":"abc","size":67108864}, ...],"checksum":"可选 sha256"}
→ {"ok":true,"file":{"id":"file_...","status":"ready",...},
   "share":{"collectionId":"col_...","token":"<明文，仅此一次>","url":"https://clouddrop.pages.dev/s/<token>"}}
```
服务端会：
1. 校验分片数量、连续性、每片大小、总字节数
2. 真实模式下再用 `ListParts` 核对 B2 上的 ETag 与总大小
3. 调 `CompleteMultipartUpload`
4. 若文件还没有集合，自动创建并返回分享链接

### `POST /api/admin/uploads/:id/abort`
中止上传：`AbortMultipartUpload` + 释放配额。

---

## 分享

### `POST /api/admin/shares`
```json
{"title":"合集名","fileIds":["file_a","file_b"],"expiresAt":null}
```
- 不传 `collectionId` → 新建集合，返回 `token` 和 `url`（**明文只返回一次**）
- 传了 `collectionId` → 只把文件挂进去，`token` 为 `null`（服务端只存哈希，无法再给链接）

### `GET /api/admin/shares`
集合列表（含文件数、总字节、是否撤销/过期）。

### `DELETE /api/admin/shares/:id`
撤销分享：置 `revoked_at`，公开接口立即返回 410。文件本体保留，由清理任务按策略删除。

---

## 公开访问（无需鉴权）

### `GET /api/public/share/:token`
```json
{"ok":true,
 "share":{"title":"...","createdAt":...,"expiresAt":null,"permanent":true,"remainingMs":null,
          "fileCount":2,"totalBytes":123},
 "files":[{"id":"file_...","name":"a.pdf","ext":"pdf","mimeType":"...","sizeBytes":123,
           "expiresAt":...,"remainingMs":...}],
 "downloadBase":"/api/public/share/<token>/files"}
```
错误：`404 SHARE_NOT_FOUND`、`410 SHARE_REVOKED`、`410 SHARE_EXPIRED`、`410 SHARE_EMPTY`。
响应**不含** `object_key`、B2 凭据或任何内部路径。

### `GET /api/public/share/:token/files/:fileId/download`
文件过期或分享撤销 → 410。默认使用 B2 预签名下载；支持 `Range: bytes=start-end` 的单范围请求，用于 ZIP/PDF 等在线预览。若 API 同时绑定到自有域名或 Cloudflare Zone Route，可设置 `PUBLIC_EDGE_CACHE_ENABLED=1` 启用 Worker Cache API，对不超过 128 MiB 的文件进行缓存（默认最长 6 小时，可用 `PUBLIC_EDGE_CACHE_MAX_BYTES` 和 `PUBLIC_EDGE_CACHE_TTL_SECONDS` 调整）。**注意：Cloudflare 的 Cache API 在 `workers.dev` 部署上不生效，因此当前 `workers.dev` 生产地址保持关闭；缓存只在自有域名/Zone Route 部署时启用。** 每次缓存查找前仍会检查分享状态和文件有效期；缓存按数据中心本地保存，不承诺跨区域首访命中。

支持单一字节范围请求（`Range: bytes=start-end`）。在线预览和 ZIP/PDF 查看器可使用 Range；响应会提供 `Content-Range` 和 `Accept-Ranges`。

### `GET /api/public/share/:token/files/:fileId/content`
供 AI / 阅读工具读取纯文本文件，支持 `txt/md/json/xml/csv/tsv/yaml/log/js/ts/py/sql` 等 UTF-8 文本格式。参数：

- `format=json`（默认）：返回 `file`、`encoding`、`content`、`offset`、`nextOffset`、`truncated`。
- `format=text`：直接返回 `text/plain; charset=utf-8`，分页游标通过响应头 `x-clouddrop-next-offset` 获取。
- `offset`：字节偏移，默认 0。
- `limit`：请求字节数，默认 256 KiB，最大 1 MiB。

客户端应持续以 `nextOffset` 读取，直至 `truncated=false`。非文本文件返回 `415 CONTENT_NOT_TEXT`，并提供 `inlineUrl`。

### `GET /api/public/share/:token/archives/:fileId/manifest`
解析 ZIP、APK、JAR、DOCX、XLSX、PPTX、ODT、ODS、ODP、EPUB 等 ZIP 容器，返回条目清单。可读取条目会提供 `aiUrl`（`format=ai`）；文本条目另提供 `textUrl`。服务端只按需读取 B2 字节范围，不会为每个条目请求重新下载完整压缩包。

### 分享页机器可读清单：`GET /s/:token?format=json`
Pages 返回带 `schemaVersion`、`aiReader` 指引和每个文件 `ai` 字段的 JSON：
- 文本文件：`ai.contentUrl`，按 offset/limit 分段读取。
- ZIP 类文档：`ai.archiveManifestUrl`，读取目录后再访问条目 `aiUrl`。
- PDF 等二进制文件：`ai.inlineUrl`，取得原始文件字节。

---

## 本地开发专用（生产关闭）

仅当 `DEV_LOCAL_R2=1` 时存在：

- `PUT /api/dev/put/:sessionId/:partNumber` —— 本地模拟分片上传（真实字节落盘）
- `GET /api/dev/get/:fileId` —— 本地模拟下载
- `POST /api/dev/cron` —— 手动触发清理任务

生产环境这三个地址返回 404。
