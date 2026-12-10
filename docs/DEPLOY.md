# CloudDrop 部署说明（Cloudflare 免费额度）

> 全程零预算。所有命令在 Cloudflare 控制台或本机终端执行，无需信用卡（R2 开通可能需要验证支付方式，
> 但免费额度内的用量不会产生费用）。

---

## 0. 你需要准备

| 项目 | 说明 |
|---|---|
| Cloudflare 账号 | 免费账号即可 |
| 一个 Workers 子域 | 首次部署 Worker 时自动分配，形如 `xxx.workers.dev` |
| Node.js 18+ | 本地跑 wrangler |
| 一个强密码 | 管理员密码，至少 16 位，**不要写进任何文件** |

安装 wrangler 并登录：

```bash
npm install -g wrangler
wrangler login
```

---

## 1. 创建 R2 存储桶（保持私有）

```bash
wrangler r2 bucket create clouddrop-files
```

**不要**开启公开访问（Public Access）。CloudDrop 只用预签名 URL 访问对象。

### 1.1 给浏览器下载配 CORS（网页分享页必需）

网页端用 `fetch` 读 R2 做 ZIP64 流式打包，必须允许 Pages 域名跨域：

```bash
cat > r2-cors.json <<'JSON'
[
  {
    "AllowedOrigins": ["https://clouddrop.pages.dev"],
    "AllowedMethods": ["GET", "HEAD"],
    "AllowedHeaders": ["*"],
    "ExposeHeaders": ["Content-Length", "Content-Range", "Accept-Ranges", "ETag"],
    "MaxAgeSeconds": 3600
  }
]
JSON

wrangler r2 bucket cors put clouddrop-files --file r2-cors.json
```

> 如果你用了自定义域名，把 `AllowedOrigins` 改成实际域名（可写多条）。
> Android App 直传分片用的是预签名 PUT，**不经过浏览器**，不需要 CORS。

### 1.2 创建 R2 API 令牌

控制台 → R2 → **Manage R2 API Tokens** → Create API Token：

- 权限：**Object Read & Write**
- 资源：只选 `clouddrop-files` 这个桶（最小权限）
- 记下三样东西：`Access Key ID`、`Secret Access Key`、`Account ID`

---

## 2. 创建 D1 数据库

```bash
wrangler d1 create clouddrop
```

把输出里的 `database_id` 填进 `backend/wrangler.toml`：

```toml
[[d1_databases]]
binding = "DB"
database_name = "clouddrop"
database_id = "这里换成你的 id"
```

执行建表：

```bash
cd backend
wrangler d1 migrations apply clouddrop --remote
```

---

## 3. 设置 Worker Secrets（关键，绝不写进仓库）

先生成管理员密码哈希：

```bash
cd backend
ADMIN_PASSWORD='你的强密码' node scripts/hash-password.mjs
```

输出形如 `pbkdf2$sha256$210000$xxxx$yyyy`，然后逐条写入：

```bash
wrangler secret put ADMIN_PASSWORD_HASH     # 粘贴上面那行
wrangler secret put SESSION_SECRET          # 随机 32+ 字节，可用 openssl rand -base64 48
wrangler secret put IP_HASH_SALT            # 随机字符串，用于 IP 单向哈希
wrangler secret put R2_ACCOUNT_ID
wrangler secret put R2_ACCESS_KEY_ID
wrangler secret put R2_SECRET_ACCESS_KEY
wrangler secret put R2_BUCKET_NAME          # 可选，默认 clouddrop-files
```

生成随机值：

```bash
openssl rand -base64 48
```

---

## 4. 配置并部署 Worker

编辑 `backend/wrangler.toml` 顶部的 `[vars]`：

```toml
PUBLIC_SHARE_BASE_URL = "https://clouddrop.pages.dev"   # 你的 Pages 地址
MAX_ACTIVE_STORAGE_BYTES = ...  # 实际上额度存在 D1 的 settings 表，可用接口/ApP 调整
```

> `DEV_LOCAL_R2` 必须保持 `"0"`。它是本地开发用的开关，生产打开会让分片走 Worker，
> 既违反"不经 Worker 转发大文件"的设计，也会吃掉 Workers 免费额度。

```bash
cd backend
wrangler deploy
```

部署成功后会打印 Worker 地址，例如：

```
https://clouddrop-api.your-subdomain.workers.dev
```

自检：

```bash
curl https://clouddrop-api.your-subdomain.workers.dev/api/health
# {"ok":true,"service":"clouddrop-api","db":"ok","r2":"configured","localMode":false,...}
```

`r2` 为 `configured` 才说明三个 R2 Secret 都到位了。

### 4.1 首次登录测试

```bash
curl -X POST https://clouddrop-api.your-subdomain.workers.dev/api/admin/login \
  -H 'content-type: application/json' \
  -d '{"password":"你的强密码"}'
```

返回 `{"ok":true,"token":"v1.xxx.xxx",...}` 即部署成功。

---

## 5. 部署分享页（Cloudflare Pages）

1. 修改 `web/src/assets/config.js`，把 Worker 地址填进去：

```js
window.CLOUDDROP_API_BASE = "https://clouddrop-api.your-subdomain.workers.dev";
```

2. 构建并部署：

```bash
cd web
npm install
npm run build
wrangler pages project create clouddrop --production-branch=main
wrangler pages deploy dist --project-name=clouddrop --branch=main
```

3. 打开 `https://clouddrop.pages.dev/s/<任意密钥>` 验证页面能正常显示错误提示（说明 API 已连通）。

> `_redirects` 已包含 `/s/* → /s.html`，不需要额外路由配置。

---

## 6. 定时清理

`wrangler.toml` 里已配置 `crons = ["17 3 * * *"]`（每天 UTC 03:17）。部署后自动生效。

清理内容：过期文件（连同 R2 对象）、已撤销分享的文件、超过 24 小时未完成的上传会话、
7 天前的已结束会话、空的分享集合、30 天前的登录记录、过期会话、90 天前的 R2 用量记录。

永久保存的文件（`expires_at IS NULL`）**永远不会**被自动删除。

---

## 7. GitHub Actions 部署（可选）

在仓库 **Settings → Secrets and variables → Actions** 添加：

| Secret | 内容 |
|---|---|
| `CLOUDFLARE_API_TOKEN` | 控制台创建的 API Token，权限：Workers Scripts:Edit、D1:Edit、Cloudflare Pages:Edit、R2:Edit |
| `CLOUDFLARE_ACCOUNT_ID` | 账号 ID |

然后手动触发 `Deploy Cloudflare` workflow，或在 `main` 分支推送 `backend/**`、`web/**` 的改动。

> `cloudflare-deploy.yml` 里加了 `if: github.actor == github.repository_owner`，
> 来自 Fork 的 PR 拿不到 Secret，也无法触发部署。

---

## 8. 调整额度

额度存在 D1 的 `settings` 表，默认：

| key | 默认值 | 含义 |
|---|---|---|
| `max_active_storage_bytes` | 8589934592（8 GiB） | 活跃文件总大小上限 |
| `max_file_size_bytes` | 5497558138880（5 TiB） | 单文件上限 |
| `max_upload_parts` | 10000 | 单文件分片数上限 |
| `r2_daily_class_a_alert` | 10000 | R2 Class A 每日告警阈值 |

改额度（登录后拿 token）：

```bash
curl -X PATCH https://clouddrop-api.your-subdomain.workers.dev/api/admin/settings \
  -H "authorization: Bearer <token>" -H 'content-type: application/json' \
  -d '{"max_active_storage_bytes":5368709120}'
```

App 的设置页也能看到当前占用和上限，但改额度请用上面的接口或直接更新 D1。

---

## 9. 账单保护的实际边界

- 本项目**不会**自动升级付费计划，达到应用级上限时会返回 `STORAGE_QUOTA_EXCEEDED`。
- 但 Cloudflare 的免费额度是**账户级**的：D1 行数、Workers 请求数超限后会被限流，
  不会自动扣费；R2 超过 10GB 存储会按量计费（约 $0.015/GB-月）。
- 想彻底避免扣费：在控制台把 R2 的用量告警打开，或不定时检查 `r2_usage` 表里的每日计数。

---

## 10. 常见问题

| 现象 | 原因与处理 |
|---|---|
| `/api/health` 返回 `r2: "missing"` | 三个 R2 Secret 没设置完，重新 `wrangler secret put` |
| 网页能开、下载 403 | R2 CORS 没配对，或 `AllowedOrigins` 与 Pages 域名不一致 |
| 打包 ZIP 报 `HttpReader` 错误 | 浏览器 fetch 被 CORS 拦截，检查 `ExposeHeaders` 是否包含 `Content-Range` |
| App 上传返回 409 `STORAGE_QUOTA_EXCEEDED` | 额度不足，删文件或调大 `max_active_storage_bytes` |
| 登录返回 429 | 15 分钟内失败 5 次，等一会儿或换 IP |
| 部署后 `/api/dev/*` 返回 404 | 正常：本地开发接口在生产默认关闭 |
