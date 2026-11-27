#!/usr/bin/env bash
# 把 Android/Gradle 工具链缓存重定向到项目内 .cache/，适配 DSH workspace-write 沙箱。
# 用法：source scripts/env.sh（Makefile / 脚本内部也 source）；可重复执行。
# 参考：../SANDBOX.md
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CACHE="${PHONEDOCK_CACHE_DIR:-$ROOT/.cache}"
SDK="${ANDROID_SDK_PATH:-/Users/lucas/Library/Android/sdk}"

# Gradle：用户级缓存/守护进程/JDK 自动下载全部落在项目内
export GRADLE_USER_HOME="$CACHE/gradle"
export GRADLE_OPTS="-Dorg.gradle.daemon=true -Dfile.encoding=UTF-8"

# Android SDK：只读使用，不写入
export ANDROID_HOME="$SDK"
export ANDROID_SDK_ROOT="$SDK"
export PATH="$SDK/platform-tools:$SDK/cmdline-tools/latest/bin:$PATH"

# Android 用户目录：默认 ~/.android 在沙箱中不可写
export ANDROID_USER_HOME="$CACHE/android-home"

# Kotlin / Gradle 临时目录
export TMPDIR="$CACHE/tmp"

mkdir -p "$GRADLE_USER_HOME" "$ANDROID_USER_HOME" "$CACHE/tmp"

# 复用宿主已有调试签名与 adb 授权文件，避免重装 APK 时签名不一致
for f in debug.keystore debug.keystore.lock adbkey adbkey.pub; do
  if [ -f "$HOME/.android/$f" ] && [ ! -f "$ANDROID_USER_HOME/$f" ]; then
    cp -p "$HOME/.android/$f" "$ANDROID_USER_HOME/$f" 2>/dev/null || true
  fi
done

# adb 客户端使用宿主 adb server，不依赖 ANDROID_USER_HOME 下的 keys
export ADB_SERVER_SOCKET=tcp:127.0.0.1:5037
