# CloudDrop · 个人大文件中转站

> 上传一次，得到一个公开链接。任何人打开就能看、就能下——不用注册、不用登录、不用装 App。<br>
> Android 原生 App（Kotlin + Jetpack Compose）+ Cloudflare Workers + D1 + Backblaze B2 + Pages。服务均有免费额度，但超额可能产生费用。

---

## 为什么做它

在不同 AI 平台、不同 App 之间搬文件很麻烦：有的限制大小、有的要登录、有的链接会过期。
CloudDrop 只做一件事：**一次上传，链接直达**。

- 分享页不需要账号，浏览器打开即可下载
- 大文件分片直传 Backblaze B2，**不经过 Worker 中转**，断网/退出 App 都能续传
- 一个链接可以挂多个文件，网页端一键打包 **ZIP64**（浏览器本地流式打包，不占服务器）
- 分享密钥是 256 位密码学随机数，数据库只存哈希，**无法通过文件编号猜出**

## 功能清单

| 模块 | 内容 |
|---|---|
| Android | 首页 / 上传 / 文件管理 / 上传任务 / 设置 五个页面；浅色+深色主题 |
| 上传 | 单文件、多文件、文件夹（SAF）；自定义名称与保存期限（1/7/30/90 天、永久、自定义） |
| 续传 | 64MiB 分片（按 10000 片上限自动加大）、并发 1-5、暂停/继续/取消/重试、杀进程后恢复 |
| 分享 | 单文件链接、多文件集合链接、复制/打开/撤销、到期自动失效 |
| 网页 | 文件信息、单文件下载、全部打包 ZIP64（流式）、过期/撤销提示、失败重试 |
| 后端 | Workers API、D1 记录、Backblaze B2 私有桶 + S3 SigV4 预签名直传、定时清理、配额保护 |
| 安全 | 单管理员、PBKDF2 密码、HMAC 会话令牌、登录限流、Keystore 保存令牌 |

## 目录结构

```
CloudDrop/
├── android/                   # 原生 Android App（Kotlin + Compose + M3）
│   ├── app/src/main/kotlin/app/clouddrop/android/
│   │   ├── data/              # API、SQLite、Keystore、设置
│   │   ├── upload/            # 分片引擎、前台服务、WorkManager
│   │   └── ui/                # 五个页面 + 主题
│   └── app/src/test/          # JVM 单元测试
├── backend/
│   ├── worker/src/            # Worker 源码（路由/鉴权/SigV4/上传/分享/清理）
│   ├── migrations/            # D1 建表 SQL
│   ├── tests/                 # node --test 单元测试
│   ├── scripts/               # 本地运行时 + 端到端测试 + 密码哈希
│   └── wrangler.toml
├── web/                       # Cloudflare Pages 分享页（纯静态 + zip.js）
├── .github/workflows/         # 构建 / 发布 / 部署三条流水线
└── docs/                      # 安装、部署、API、安全
```

## 快速开始

1. **部署后端**：见 [docs/DEPLOY.md](docs/DEPLOY.md)（B2 私有桶 → D1 库 → GitHub Secrets → 部署 Worker → Pages）
2. **构建/安装 App**：见 [docs/INSTALL.md](docs/INSTALL.md)，或直接下载 GitHub Releases 里的 APK
3. **在 App 里**：设置 → 填 Worker 地址 → 登录管理员 → 首页上传文件 → 复制分享链接

## 本地开发

```bash
# 后端单元测试（SigV4 / 分片 / 认证）
cd backend && npm test

# 后端端到端测试（真实 SQLite + 真实字节流：上传→续传→分享→下载→清理）
cd backend && node scripts/e2e.mjs                  # 140MiB
cd backend && node scripts/e2e.mjs --size 1073741824 # 1GB

# 本地起后端 + 网页（无需 workerd，适合容器/手机环境）
cd backend && node scripts/dev-node.mjs --port 8787
# 浏览器打开 http://127.0.0.1:8787
```

## 免费额度与费用

CloudDrop 将文件存储放在 Backblaze B2，API 和元数据分别使用 Cloudflare Workers 与 D1，分享页使用 Pages。各服务的免费额度、计费方式和限制彼此独立，可能调整；请以服务商控制台和官方价格页为准。应用内的活跃存储上限只是 CloudDrop 自身保护，不是服务商账单硬上限。

- Backblaze B2：对象存储和出站流量按其当前免费额度及价格规则计算。
- Cloudflare Workers：受请求数、CPU 时间等套餐限制。
- Cloudflare D1：受数据库读取、写入和存储套餐限制。
- Cloudflare Pages：静态网页托管。

详见 [docs/DEPLOY.md](docs/DEPLOY.md)。
 
## 安全要点

- Backblaze B2 Bucket 保持私有，只通过短期 S3 SigV4 预签名 URL 访问（上传 15 分钟、下载 1 小时）
- B2 Application Key / 管理员密码哈希 / 会话签名密钥只存在于 **Worker Secrets**
- 数据库只保存分享密钥的 **SHA-256**，不保存明文
- 任何 API 日志都不打印密码、完整令牌、预签名 URL
- 详见 [docs/SECURITY.md](docs/SECURITY.md)

## 许可

[MIT](LICENSE)
