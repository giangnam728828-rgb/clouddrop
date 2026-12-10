# CloudDrop 部署说明（Cloudflare Workers + D1 + Backblaze B2）

本项目使用 Cloudflare Workers 运行 API、D1 保存元数据、Backblaze B2 保存文件、Cloudflare Pages 提供分享网页。生产环境不使用 Cloudflare R2。服务商免费额度和价格可能变化，超额可能产生费用。

## 1. 已写入项目的非敏感配置

当前项目已预填：
- D1 数据库：`clouddrop`
- D1 Database ID：`1ea0aee2-d44d-43cf-ba20-e6e3e80be7f2`
- B2 S3 Endpoint：`https://s3.us-east-005.backblazeb2.com`
- B2 Region（SigV4）：`us-east-005`
- B2 Bucket：`clouddrop-files`
- Worker API：`https://clouddrop-api.2127795416.workers.dev`
- Pages 分享页：`https://clouddrop-2oy.pages.dev`

## 2. Backblaze B2 准备

1. Bucket `clouddrop-files` 保持 **Private**，不要开启公开访问。
2. Worker 使用的 Application Key 只授予该 Bucket 所需的对象读写权限，不要加入 bucket 管理权限。
3. B2 CORS 必须允许 Pages 分享页跨域读取预签名下载。设置方式和安全注意事项见 [B2-CORS.md](B2-CORS.md)。
4. CORS 只影响浏览器跨域读取，不会把 Private Bucket 变成 Public；实际文件访问仍由短时效 S3 SigV4 预签名 URL 授权。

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

Cloudflare Token 至少需要覆盖当前账号的 Workers Scripts 编辑、D1 编辑和 Pages 编辑权限。生产部署不需要 R2 权限。

管理员密码请作为 GitHub Secret `ADMIN_PASSWORD` 保存（建议至少 16 位）。部署 Workflow 会在 GitHub 临时运行器中调用密码哈希脚本，并只把 PBKDF2 哈希写入 Worker Secret `ADMIN_PASSWORD_HASH`；明文不会写进仓库，也不会发送给 Worker。

另生成两条互不相同的随机值，分别填入 `SESSION_SECRET` 和 `IP_HASH_SALT`。不要将任何 Secret 写入仓库或聊天。

## 4. 部署 Worker 和 D1

1. 确认 Cloudflare 账号已启用 Workers，并设置了 `workers.dev` 子域。
2. 确认上面的 GitHub Secrets 都已保存。
3. 打开仓库 **Actions → Deploy Cloudflare → Run workflow**，保持 Deploy Worker 开启。
4. 部署会先运行后端测试、应用 D1 迁移，再部署 Worker 并注入运行时 Secret。

健康检查地址：

```text
https://clouddrop-api.2127795416.workers.dev/api/health
```

应看到 `ok: true`、`db: "ok"`、`storage.provider: "backblaze-b2"`、`storage.status: "configured"`、`localMode: false`。

## 5. 部署 Pages 分享网页

Pages 单独由 **Deploy Pages** 工作流管理：
- 推送 `web/**` 到 `main` 会自动构建和部署。
- 工作流会检查名为 `clouddrop` 的 Pages 项目；不存在时才创建，存在时复用，不会重复创建。
- API 地址固定从 `web/src/assets/config.js` 读取，必须与 Android 默认地址一致。
- 也可在 Actions 中手动运行 **Deploy Pages** 工作流。

生产地址：`https://clouddrop-2oy.pages.dev`。部署完成后工作流会检查首页、分享路由和实际打包的 API 地址。

## 6. Android 默认 API 与 APK

Android 默认地址保存在 `android/app/src/main/kotlin/app/clouddrop/android/data/AppSettings.kt`。修改生产 API 时，网页 `config.js` 和 Android 默认地址必须同步变更。

推送 Android 代码到 `main` 后：
- **Android Build** 运行单元测试并生成 Debug APK。
- **Android Release Candidate** 使用仓库中已有的签名 Secret 生成签名 Release APK，并上传 Actions Artifact。
- 正式发布时再创建版本 Tag（例如 `v1.0.2`），由 **Android Release** 工作流发布 GitHub Release。

每次正式升级必须递增 `versionCode`，且必须沿用同一签名证书；不要把签名密钥写入仓库。

## 7. 本地开发

```bash
cd backend && node scripts/dev-node.mjs --port 8787
```

本地 Worker 使用独立的 R2 模拟器环境；生产环境只使用 Backblaze B2，不会因本地配置而创建 Cloudflare R2 资源。

## 8. 大文件传输和验证

首次上线后必须使用真实 B2 Bucket 验证：
- 小文件直传、下载和分享链接；
- 大于一个分片大小的文件，验证多分片上传、断点续传、合并和下载；
- 分享网页 ZIP64 打包，确认 B2 CORS 允许 Pages 域名；
- 删除文件和过期清理，确认 B2 对象也被正确删除。

注意：B2 Bucket 默认启用版本控制语义。通过 S3 DeleteObject 删除当前版本后，旧版本可能仍保留并继续占用存储；如果需要彻底回收空间，需按 Backblaze 的版本清理机制另行处理。

## 9. 账单与安全边界

- Bucket 保持 Private；不要把 Application Key 写入 Android APK，因为 APK 是可被反编译的客户端。
- Worker 专用 Application Key 只保留对象读写权限；不要为了设置 CORS 而扩大它的权限。
- 设置存储容量上限、监控 B2 用量，并确认超出免费额度后的价格；免费额度不等于永远零费用。
- Cloudflare D1、Workers、Pages 与 B2 分别受各自套餐和用量限制。
