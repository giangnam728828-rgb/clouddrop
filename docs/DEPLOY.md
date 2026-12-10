# CloudDrop 部署说明（Cloudflare Workers + D1 + Backblaze B2）

本项目使用 Cloudflare Workers 运行 API、D1 保存元数据、Backblaze B2 保存文件、Cloudflare Pages 提供分享网页。生产环境不需要 Cloudflare R2，也不需要为 Cloudflare R2 绑定付款方式。

## 1. 已写入项目的非敏感配置

当前项目已预填：
- D1 数据库：`clouddrop`
- D1 Database ID：`1ea0aee2-d44d-43cf-ba20-e6e3e80be7f2`
- B2 S3 Endpoint：`https://s3.us-east-005.backblazeb2.com`
- B2 Region（SigV4）：`us-east-005`
- B2 Bucket：`clouddrop-files`

Endpoint 和 Region 必须属于同一个 Backblaze 区域。代码使用 S3 path-style 地址：`https://s3.us-east-005.backblazeb2.com/clouddrop-files/<object-key>`。

## 2. Backblaze B2 准备

1. Bucket `clouddrop-files` 保持 **Private**，不要开启公开访问。
2. 创建一个仅对此 Bucket 有 **Read and Write** 权限的 Application Key。
3. 保存 Key ID 和 Application Key（Secret）。它们只放进 GitHub Secrets，不写进仓库，也不要发到聊天里。
4. 分享网页使用浏览器 Range GET 下载并本地打包 ZIP，因此需要给 Bucket 配置 S3-compatible CORS：
   - Allowed Origin：`https://clouddrop.pages.dev`
   - Allowed Methods：`GET`、`HEAD`
   - Allowed Headers：`*`
   - Expose Headers：`ETag`、`Content-Length`、`Content-Range`、`Accept-Ranges`
   - Max Age：`3600`
   
   CORS 不会让 Private Bucket 变成公开桶；实际下载仍通过短时效预签名 URL 授权。Android 原生直传不依赖浏览器 CORS。

## 3. GitHub Actions Secrets

进入仓库 **Settings → Secrets and variables → Actions → New repository secret**，添加：

| Secret 名称 | 内容 |
|---|---|
| `CLOUDFLARE_API_TOKEN` | Cloudflare Account API Token |
| `CLOUDFLARE_ACCOUNT_ID` | Cloudflare Account ID |
| `B2_ACCESS_KEY_ID` | Backblaze Application Key ID |
| `B2_SECRET_ACCESS_KEY` | Backblaze Application Key（Secret） |
| `ADMIN_PASSWORD` | 你设置的管理员登录密码（仅存于 GitHub Secret） |
| `SESSION_SECRET` | 独立随机密钥，至少 32 字节 |
| `IP_HASH_SALT` | 另一条独立随机盐值 |

Cloudflare Token 至少需要覆盖当前账号的 Workers Scripts 编辑、D1 编辑和 Pages 编辑权限。首次创建 Worker 时若遇到权限错误，再按 Cloudflare 提示补足首次创建所需的 Worker 权限。生产部署不需要 R2 权限。

管理员密码请作为 GitHub Secret `ADMIN_PASSWORD` 保存（建议至少 16 位）。部署 Workflow 会在 GitHub 临时运行器中调用密码哈希脚本，并只把 PBKDF2 哈希写入 Worker Secret `ADMIN_PASSWORD_HASH`；明文不会写进仓库，也不会发送给 Worker。

另生成两条互不相同的随机值，分别填入 `SESSION_SECRET` 和 `IP_HASH_SALT`。在有 OpenSSL 的电脑或 Termux 终端中分别运行一次下面的命令，每次使用不同输出：

```bash
openssl rand -base64 48
```

如果没有终端，可用可信密码管理器生成两条不同的高强度随机密码。

GitHub Actions 会将这五项 Worker 运行时密钥通过 Wrangler Secret Bulk 安全注入 Worker，不会提交到 Git 仓库。

## 4. 首次部署 Worker 和 D1

1. 确认 Cloudflare 账号已启用 Workers，并设置了 `workers.dev` 子域。
2. 确认上面的 GitHub Secrets 都已保存。
3. 打开仓库 **Actions → Deploy Cloudflare → Run workflow**。
4. 第一次先选择：
   - Deploy Worker：开启
   - Deploy Pages：关闭
5. 运行后检查 D1 migration 和 Worker 部署步骤。成功后记录输出中的 Worker URL，格式类似 `https://clouddrop-api.<你的 workers.dev 子域>.workers.dev`。

检查：

```bash
curl https://<实际 Worker URL>/api/health
```

应看到 `db: "ok"`、`r2: "configured"`、`storage.provider: "backblaze-b2"`、`storage.status: "configured"`。这里保留了旧版 API 的 `r2` 字段名以兼容旧客户端，它表示对象存储配置已就绪，不代表使用 Cloudflare R2。

## 5. 部署 Pages 分享网页

1. 在 Cloudflare Pages 中创建名为 `clouddrop` 的项目，Production branch 选 `main`。也可在本机用 Wrangler 创建：`npx wrangler pages project create clouddrop --production-branch=main`。
2. 在 GitHub 仓库 **Settings → Secrets and variables → Actions → Variables** 新建变量：
   - Name：`CLOUDDROP_API_BASE`
   - Value：上一步部署得到的完整 Worker URL，例如 `https://clouddrop-api.<你的 workers.dev 子域>.workers.dev`
3. 再次运行 **Actions → Deploy Cloudflare → Run workflow**，这次打开 Deploy Pages。Workflow 会把该变量写入网页配置后构建并部署。

## 6. Android APK 默认服务器地址

目前 APK 源码中的默认地址仍是占位符。等 Worker URL 确定后，需要把同一个实际 URL 注入 Android 构建配置，再运行 Android Build / Release。不要在服务器 URL 尚未确定时猜测 workers.dev 子域。

## 7. 本地开发

生产环境不绑定 Cloudflare R2。为了让本地开发仍可使用 Wrangler 的本地 R2 模拟器，`wrangler.toml` 中单独设置了 `local` 环境；`npm run dev` 使用该环境。生产部署不使用这个本地绑定。

## 8. 大文件传输和验证

CloudDrop 的上传数据应由 Android 直接 PUT 到 B2 的预签名分片 URL，不经过 Worker 中转。Worker 负责签发 URL、核验 B2 分片清单、完成 multipart upload 并写入 D1。

首次上线后必须用真实 B2 Bucket 做以下验证，不能只以本地模拟测试代替：
- 小文件直传、下载和分享链接；
- 大于一个分片大小的文件，验证多分片上传、断点续传、合并和下载；
- 分享网页 ZIP64 打包，确认 CORS 暴露 Range/长度相关响应头；
- 删除文件和过期清理，确认 B2 对象也被正确删除。

注意：B2 Bucket 默认启用版本控制语义。通过 S3 DeleteObject 删除当前版本后，旧版本可能仍保留并继续占用存储；如果需要彻底回收空间，需按 Backblaze 的版本清理机制另行处理。

## 9. 账单与安全边界

- Bucket 保持 Private；不要把 Application Key 写入 Android APK，因为 APK 是可被反编译的客户端。
- 只给 Application Key 授予此 Bucket 所需的对象读写权限。
- 设置存储容量上限、监控 B2 用量，并确认超出免费额度后的价格；免费额度不等于永远零费用。
- Cloudflare D1、Workers 和 Pages 与 B2 是独立服务，分别受各自套餐和用量限制。
