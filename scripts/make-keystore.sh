#!/usr/bin/env bash
# 生成自用发布签名（DEV.md §11：自签 keystore，仅侧载）。
# 用法：scripts/make-keystore.sh [密码]
# 产物：keystore/phonedock.jks（已在 .gitignore 中忽略）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KEYSTORE="$ROOT/keystore/phonedock.jks"
PASSWORD="${1:-phonedock}"
ALIAS="phonedock"

mkdir -p "$ROOT/keystore"

if [ -f "$KEYSTORE" ]; then
  echo "keystore 已存在：$KEYSTORE（如需重建请先删除）"
  exit 0
fi

keytool -genkeypair -v \
  -keystore "$KEYSTORE" \
  -alias "$ALIAS" \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass "$PASSWORD" -keypass "$PASSWORD" \
  -dname "CN=PhoneDock, OU=Self, O=Self, L=Local, C=CN"

echo "已生成：$KEYSTORE"
echo "如需改密码，可通过环境变量 PHONEDOCK_STORE_PASSWORD / PHONEDOCK_KEY_PASSWORD 传入构建。"
