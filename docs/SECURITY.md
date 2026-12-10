# CloudDrop 安全说明

## 1. 威胁模型

| 角色 | 能做什么 |
|---|---|
| 拿到分享链接的人 | 查看该分享的文件清单、下载其中未过期的文件 |
| 没有链接的人 | 无法枚举、无法猜测（256 位随机 + 哈希比对） |
| 管理员（你） | 全部管理接口、删除、改期限、撤销分享 |
| 攻击者拿到仓库 | 拿不到任何凭据：仓库里只有 `.dev.vars` 示例与占位符 |
| 攻击者拿到 D1 数据 | 拿到的是分享密钥的 SHA-256，不能反推链接 |

## 2. 密钥与凭据

| 凭据 | 存放位置 | 是否进仓库 |
|---|---|---|
| `B2_ACCESS_KEY_ID` / `B2_SECRET_ACCESS_KEY` | Worker Secret | 否 |
| `ADMIN_PASSWORD_HASH`（PBKDF2-SHA256，21 万次迭代） | Worker Secret | 否 |
| `SESSION_SECRET`（HMAC 会话签名） | Worker Secret | 否 |
| `IP_HASH_SALT` | Worker Secret | 否 |
| 管理员会话令牌 | Android Keystore（AES-256-GCM）加密后存本机 | 否 |
| Release 签名证书 | GitHub Secrets（base64）+ 离线备份 | 否 |

- Android 端**没有**任何 B2 凭据：它只拿到 15 分钟有效的预签名 URL。
- 网页端**没有**任何凭据：只调公开接口，下载走 302。
- 生产环境 `DEV_LOCAL_R2` 必须为 `"0"`，否则 `/api/dev/*` 会存在（仍受开关保护）。

## 3. 认证设计

- 单管理员。密码只以 PBKDF2-SHA256（盐 16 字节、迭代 210000）哈希形式存在。
- 会话令牌：`v1.<base64url(payload)>.<HMAC-SHA256(SESSION_SECRET)>`，payload 含 `sid/iat/exp`。
- 服务端 D1 存 `sid` 与**令牌的 SHA-256**；登出写 `revoked_at`，旧令牌立即失效。
- 登录限流：同一 IP 15 分钟内失败 5 次 → 429 并返回 `Retry-After`。
- IP 不落库，只存 `HMAC(IP_HASH_SALT, ip)` 的前 16 字节。
- 会话默认 30 天；App 端用 Keystore 密钥加密存储，卸载即销毁。

## 4. 分享链接

- 密钥 = `crypto.getRandomValues(32 字节)` → base64url 43 字符（256 bit）。
- D1 只存 `SHA-256(token)`，用唯一索引查询，比对走恒定时间比较逻辑。
- 无法通过 `file_xxx` / 序号推出分享链接。
- 撤销后公开接口立即返回 `410`；物理文件由清理任务按策略删除。
- 逻辑过期先于物理删除生效：即使对象还在 B2，链接也打不开。

## 5. 传输

- 全站 HTTPS。
- 上传：App → Worker（只取签名）→ **直传 Backblaze B2**。分片 15 分钟内有效，逐片签名，URL 不可复用跨分片。
- 下载：Worker 返回 302 到 1 小时有效的预签名 GET（带 `response-content-disposition`）。
- B2 Bucket 私有：无公开域名、无未授权列表权限。
- CORS 只允许分享页域名访问 B2（GET/HEAD）。

## 6. 日志

`safeLog()` 只输出白名单字段：`method / path / status / ms / requestId / ipHash`。
**不打印**：请求体、密码、完整令牌、预签名 URL、object_key、B2 密钥。
异常日志只保留错误类型与截断后的消息。

## 7. 额度与拒绝服务

- 上传创建前**原子预占配额**（`INSERT ... SELECT ... WHERE 已用 + 本次 <= 上限`），并发也超不了。
- 达到上限返回 `409 STORAGE_QUOTA_EXCEEDED`，不做自动扩容、不触发付费。
- 登录限流 + 单次 presign 最多 200 片，避免被刷成签名工厂。
- 应用级额度 ≠ Cloudflare 账户账单硬上限，这一点在部署文档里明确写了。

## 8. 已知边界（诚实说明）

1. **分享链接是 bearer token**：拿到链接的人都能下载，这是产品设计（免登录）。泄露只能撤销重建。
2. **管理员只有一个**：没有多用户、没有审计日志、没有二次验证。
3. **App 卸载后分享链接无法再取回**：服务端只存哈希。文件仍在，可删除重传，或直接记住链接。
4. **ZIP 打包在浏览器做**：超大文件受浏览器能力限制，不支持流式保存的浏览器会降级为逐个下载。
5. **B2 免费额度与计费按 Backblaze 账户和套餐规则计算**：本项目只做应用级保护，超量仍需你自己在控制台处理。
6. **本地开发模式**（`DEV_LOCAL_R2=1`）会让分片经过 Worker，仅限本机调试。

## 9. 自查清单（发布前）

```bash
# 1. 仓库里不能出现密钥
git grep -nE "B2_SECRET|AKIA|BEGIN (RSA|PRIVATE) KEY|password *=" -- . ':!*.md'

# 2. 生产开关必须是 0
grep DEV_LOCAL_R2 backend/wrangler.toml

# 3. 健康检查显示 storage.provider 为 backblaze-b2 且 storage.status 为 configured
curl https://<worker>/api/health

# 4. 公开接口不泄露内部路径
curl https://<worker>/api/public/share/<token> | grep -c object_key   # 应为 0

# 5. APK 签名指纹与上一次发布一致
apksigner verify --print-certs app-release.apk
```
