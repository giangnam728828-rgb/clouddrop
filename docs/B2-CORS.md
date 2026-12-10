# Backblaze B2 CORS（CloudDrop Pages 分享下载）

本项目的网页分享页为 `https://clouddrop-2oy.pages.dev`，文件仍保存在 **Private** 的 `clouddrop-files` 桶中。CORS 只允许该网页从浏览器读取已签名授权的下载响应，不会把桶改成 Public，也不会替代 S3 SigV4 预签名 URL。

## 需要的 S3 CORS 规则

仓库文件 [scripts/b2-pages-cors.json](../scripts/b2-pages-cors.json) 是目标规则：

- Allowed origin：`https://clouddrop-2oy.pages.dev`（不带末尾斜杠）
- Allowed methods：`GET`、`HEAD`
- Allowed headers：`*`
- Expose headers：`ETag`、`Content-Length`、`Content-Range`、`Accept-Ranges`
- Max age：`3600` 秒

网页 ZIP64 通过浏览器流式读取 B2 预签名下载地址。当前实现使用 GET 流式读取；允许 Range 相关请求头和暴露响应长度/范围信息，也为浏览器的下载能力留好兼容性。

## 设置前先检查权限与现有规则

**不要把 CORS 管理权限加到 Worker 正在使用的 B2 key 上。** Worker 运行时 key 应保持仅限 `clouddrop-files` 的对象读写权限。Backblaze 文档说明，S3-compatible `PutBucketCors` 属于 `writeBuckets` 能力，而 bucket-restricted app key 不支持 `writeBuckets`。

优先使用你自己的 Backblaze 管理员/桶管理权限完成设置。如果你的账户使用 Enterprise Web Console 并且能看到 Bucket → Settings → CORS Rules，可选择只作用于 **S3-compatible API** 的自定义 Origin `https://clouddrop-2oy.pages.dev`。这一界面功能目前属于 Backblaze Private Preview，普通账户不一定有。

如果使用 AWS CLI：
1. 创建一个**临时、单用途**的 Backblaze Application Key，必须具备执行 `PutBucketCors` 的 `writeBuckets` 能力。该能力不能附加在 bucket-restricted app key 上；不要使用 Worker 日常 key。只在本地终端使用，不放进 GitHub Secrets，也不要发到聊天里。
2. 先读取并备份现有 CORS 配置，避免覆盖已有规则：
   
   ```bash
   export AWS_ACCESS_KEY_ID='临时 key ID'
   export AWS_SECRET_ACCESS_KEY='临时 application key'
   aws s3api get-bucket-cors --bucket clouddrop-files \
     --endpoint-url https://s3.us-east-005.backblazeb2.com --region us-east-005
   ```

3. 若当前没有规则，可直接应用仓库中的规则；若已有规则，先把新规则合并进原有 `CORSRules`，不要丢掉现有规则。注意 `PutBucketCors` 会替换整份 CORS 配置：
   
   ```bash
   aws s3api put-bucket-cors --bucket clouddrop-files \
     --endpoint-url https://s3.us-east-005.backblazeb2.com --region us-east-005 \
     --cors-configuration file://scripts/b2-pages-cors.json
   aws s3api get-bucket-cors --bucket clouddrop-files \
     --endpoint-url https://s3.us-east-005.backblazeb2.com --region us-east-005
   ```

4. 确认规则正确后，立即在 Backblaze 控制台撤销临时 app key，并在本地终端清除环境变量：
   
   ```bash
   unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY
   ```

## 上线后验证

1. 从 Android 上传一个无敏感内容的小测试文件并创建分享链接。
2. 在浏览器中打开 `https://clouddrop-2oy.pages.dev/s/<分享密钥>`，确认文件信息能加载。
3. 点击单文件下载，确认文件可下载。
4. 点击「全部下载（ZIP）」；ZIP 完成后解压，并核对文件大小/内容。
5. 如果出现浏览器 CORS 错误，先用 B2 的 GetBucketCors 确认 S3-compatible API 的规则是否包含上述 origin 和 GET/HEAD，再查看下载请求是否拿到预签名 URL。

不要为了修复 CORS 把 bucket 改成 Public，也不要将 B2 Application Key 打包进 APK。
