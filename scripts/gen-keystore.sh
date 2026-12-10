#!/usr/bin/env bash
# 生成 CloudDrop 的固定签名证书（只需做一次，之后永远复用同一份）
# 用法：bash scripts/gen-keystore.sh [输出目录]
#
# 重要：签名证书一旦用于发布，就不能更换，否则 Android 无法覆盖安装。
# 请把生成的 .jks 与密码离线备份。
set -euo pipefail

OUT_DIR="${1:-$PWD/.signing}"
mkdir -p "$OUT_DIR"
chmod 700 "$OUT_DIR"

KS="$OUT_DIR/clouddrop-release.jks"
ALIAS="clouddrop"

if [ -f "$KS" ]; then
  echo "已存在证书：$KS（不覆盖，避免签名链断裂）"
  exit 0
fi

# 密码从环境变量读取，绝不写进文件或日志
PASS="${CLOUDDROP_KEYSTORE_PASSWORD:-}"
if [ -z "$PASS" ]; then
  PASS="$(openssl rand -base64 32 | tr -d '/+=\n' | cut -c1-28)"
  echo "已随机生成签名密码（请立刻保存到密码管理器，这里只显示一次）："
  echo "  $PASS"
fi

keytool -genkeypair \
  -keystore "$KS" \
  -alias "$ALIAS" \
  -keyalg RSA -keysize 4096 -validity 10950 \
  -storetype PKCS12 \
  -storepass "$PASS" -keypass "$PASS" \
  -dname "CN=CloudDrop, OU=Personal, O=CloudDrop, L=Local, ST=Local, C=CN"

echo
echo "证书已生成：$KS"
echo "别名：$ALIAS"
echo
echo "接下来把下面两样东西写进 GitHub 仓库 Secrets（不要提交到仓库）："
echo "  KEYSTORE_BASE64      <- base64 -w0 $KS"
echo "  KEYSTORE_PASSWORD    <- 上面那个密码"
echo "  KEY_ALIAS            <- $ALIAS"
echo "  KEY_PASSWORD         <- 与 KEYSTORE_PASSWORD 相同"
echo
echo "并记录签名证书指纹（用于核对后续版本是否同一个签名）："
keytool -list -v -keystore "$KS" -storepass "$PASS" -alias "$ALIAS" | grep -E "SHA256:|SHA1:" | head -4
