# CloudDrop 安装与构建说明

## 一、直接安装（推荐）

1. 打开本仓库的 **Releases** 页面，下载最新正式版 `app-release.apk`。
2. 也可以从 GitHub Actions 的 **Android Release Candidate** 工作流下载最新签名候选版 APK。
3. 手机上点开安装；首次安装需要在系统里允许「安装未知来源应用」。

要求：Android 8.0（API 26）及以上。正式 APK 使用固定签名证书；后续版本保持相同证书即可覆盖升级。

> Debug 包（`clouddrop-debug-apk`）来自 Actions 的 Artifacts，包名带 `.debug` 后缀，
> 与正式包可共存，仅用于测试。Release Candidate 是签名正式包，不是 Debug 包。

## 二、从源码构建

```bash
git clone https://github.com/<你的账号>/clouddrop.git
cd clouddrop/android

# 需要 JDK 17+ 和 Android SDK（platform 36、build-tools 36.0.0）
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew testDebugUnitTest     # 单元测试
./gradlew assembleDebug         # 产物：app/build/outputs/apk/debug/
```

### 签名 Release 包

```bash
# 1) 首次生成签名证书（务必离线备份 .jks 与密码）
CLOUDDROP_KEYSTORE_PASSWORD='你的强密码' bash ../scripts/gen-keystore.sh

# 2) 用环境变量提供签名信息（不要写进 gradle.properties）
export CLOUDDROP_KEYSTORE=$PWD/.signing/clouddrop-release.jks
export CLOUDDROP_KEYSTORE_PASSWORD='你的强密码'
export CLOUDDROP_KEY_ALIAS=clouddrop
export CLOUDDROP_KEY_PASSWORD='你的强密码'

./gradlew assembleRelease
```

## 三、覆盖安装的硬约束

| 约束 | 值 | 说明 |
|---|---|---|
| applicationId | `app.clouddrop.android` | **永不修改**，改了就是另一个应用 |
| 签名证书 | 首次发布用的那份 `.jks` | **永不更换**，换了无法覆盖安装 |
| versionCode | 每次发布递增 | 否则系统拒绝升级 |

核对签名是否一致：

```bash
apksigner verify --print-certs app-release.apk | grep SHA-256
# 应与上一次发布完全一致
```

> 若签名不一致，Android 会提示「应用未安装」，此时只能卸载重装——会丢失本地任务记录。
> 因此签名证书务必固定并备份。

## 四、首次使用

1. 安装后打开 App → **设置**。
2. 生产 Worker 地址已内置为 `https://clouddrop-api.2127795416.workers.dev`，通常无需手动填写。
3. 输入管理员密码 → 登录。
4. 回到**首页** → 上传文件 / 上传文件夹。
5. 上传完成后到**任务**页复制分享链接，发给任何人即可打开下载。

如果曾经在旧版本里保存过占位地址，升级后会自动回退到内置生产地址；你手动输入的其他自定义地址会保留。

## 五、常见问题

| 现象 | 处理 |
|---|---|
| 登录提示「密码错误」 | 检查 Worker 的 `ADMIN_PASSWORD_HASH` 是否由部署工作流根据 `ADMIN_PASSWORD` 生成 |
| 上传卡在 0% | 检查手机网络；分片直连 Backblaze B2，需要能访问 `*.backblazeb2.com` |
| 提示「登录已失效」 | 重新在设置里登录（会话 30 天过期） |
| 断网后任务变「已暂停」 | 网络恢复后可继续；也可手动点「继续」 |
| 空间不足 | 到文件页删除旧文件，或在设置里查看当前占用 |

