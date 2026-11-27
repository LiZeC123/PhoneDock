# PhoneDock 环境说明

> 本文只记录“在这台机器上怎么把开发和验收环境跑起来”。
> 功能见 [README.md](README.md)，技术方案见 [DEV.md](DEV.md)，验证记录见 [VERIFY.md](VERIFY.md)。

---

## 1. 机器与工具链（2026-11-27 实测）

| 项 | 值 |
|---|---|
| OS | macOS 26.7.3 (Darwin 25.x)，arm64 |
| 沙箱策略 | DSH `workspace-write`（仅工作区与 `/tmp` 可写） |
| JDK | 启动 JVM 17.0.12（`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home`）；Gradle 守护进程 JVM **25**（由 `gradle/gradle-daemon-jvm.properties` 指定，自动命中 `~/Library/Java/JavaVirtualMachines/openjdk-25`） |
| Gradle | Wrapper 9.6.0（分发包来自 `mirrors.cloud.tencent.com`，带 sha256 校验） |
| AGP / Kotlin | AGP 9.5.2 / Kotlin 2.2.10（Compose 编译器插件同版本） |
| Compose BOM | 2026.02.01 |
| SDK 级别 | compileSdk 37、targetSdk 37、minSdk 33 |
| 包名 | `top.lizec.phonedock` |
| Android SDK | `/Users/lucas/Library/Android/sdk`（`local.properties` 的 `sdk.dir` 指向它）：platforms `android-37.0`、build-tools `36.0.0`、platform-tools `37.0.3`、system-images `android-37.0`、emulator 已装 |
| 依赖源 | `settings.gradle.kts` 优先 aliyun 镜像，回退 google()/mavenCentral()/gradlePluginPortal() |
| 项目缓存 | 项目内 `.cache/`，首次全量约 **1.1 GB** |
| 版本管理 | 目前**不是** git 仓库；`.gitignore` 已含 `.cache/`、`local.properties`、`/.idea/*` |

真机（仅记录，不由代理操作）：Redmi/Xiaomi `22101317C`，Android 13（API 33），1080×2400 @440dpi，
无线 adb 连接（序列号 `adb-cdbdbd2d0422-jQobMS._adb-tls-connect._tcp`）；手机 `wlan0` `192.168.1.215/24`，
Mac `en0` `192.168.1.31`，同网段。

---

## 2. 沙箱适配

沙箱下 `$HOME` 不可写，Android 工具链默认会写 `~/.gradle`、`~/.android`、
`~/Library/Application Support/kotlin/daemon`，必须重定向。实现见 `scripts/env.sh`：

```bash
source scripts/env.sh   # 每条构建命令前都要 source（或走 Makefile）
```

| 变量 | 值 | 原因 |
|---|---|---|
| `GRADLE_USER_HOME` | `<root>/.cache/gradle` | `~/.gradle` 不可写；依赖、wrapper、JDK 自动下载都进项目 |
| `ANDROID_USER_HOME` | `<root>/.cache/android-home` | `~/.android` 不可写；并复用宿主 `debug.keystore`、`adbkey`，保证重装 APK 签名一致 |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | `/Users/lucas/Library/Android/sdk`（可用 `ANDROID_SDK_PATH` 覆盖） | SDK 只读使用 |
| `PATH` | 追加 `platform-tools`、`cmdline-tools/latest/bin` | 直接使用 `adb` |
| `TMPDIR` | `<root>/.cache/tmp` | 临时文件统一 |
| `ADB_SERVER_SOCKET` | `tcp:127.0.0.1:5037` | 复用宿主已运行的 adb server |
| `PHONEDOCK_CACHE_DIR` | 可选 | 覆盖缓存根目录 |

### 2.1 Kotlin 编译守护进程

未处理时 `compileDebugKotlin` 会打印异常并降级为进程内编译（构建仍成功，但日志脏、慢）：

```
e: java.nio.file.FileSystemException: ~/Library/Application Support/kotlin/daemon/kotlin-daemon-client-tsmarker*.tmp: Operation not permitted
e: Daemon compilation failed: Could not connect to Kotlin compile daemon
Using fallback strategy: Compile without Kotlin daemon
```

已在 `gradle.properties` 固定：

```properties
kotlin.compiler.execution.strategy=in-process
```

### 2.2 未受影响的环节

依赖下载、配置缓存、R8/资源压缩、Lint、单元测试在沙箱内均正常；`/tmp` 可写。

---

## 3. 构建与常用命令

```bash
source scripts/env.sh

make env-check   # 检查缓存变量指向项目内、缓存可写
make build       # clean + assembleDebug + 单元测试
make test        # 单元测试
make lint        # lintDebug
make release     # assembleRelease（有 keystore 时自动签名）
make sign-key    # 生成自用签名 keystore/phonedock.jks
make apk         # 生成已签名的 release APK
make install     # adb install -r debug APK（人工确认后执行）
make clean       # gradle clean
make clean-cache # 删除 .cache（下次构建重新下载，约 1.1 GB）
```

产物：

| 产物 | 路径 |
|---|---|
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` |
| AndroidTest APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| Release | `app/build/outputs/apk/release/app-release.apk`（已签名；无 keystore 时是 `app-release-unsigned.apk`） |
| Lint 报告 | `app/build/reports/lint-results-debug.html` |
| 单测报告 | `app/build/reports/tests/testDebugUnitTest/index.html` |

等价的直接命令：

```bash
./gradlew clean :app:assembleDebug :app:testDebugUnitTest
```

---

## 4. 真机安装的环境限制

### 4.1 设备序列号会变

无线调试下序列号形如 `adb-<id>._adb-tls-connect._tcp`，脚本与文档里不要写死，用 `adb devices` 取。

### 4.2 MIUI 拦截“安装时授权”

`./gradlew :app:connectedDebugAndroidTest` 会失败在安装测试 APK：

```
java.lang.SecurityException: You need the android.permission.INSTALL_GRANT_RUNTIME_PERMISSIONS
permission to use the PackageManager.INSTALL_GRANT_RUNTIME_PERMISSIONS flag
```

绕法二选一：

1. 手动安装 + `am instrument`：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w \
  -e class top.lizec.phonedock.ExampleInstrumentedTest \
  top.lizec.phonedock.test/androidx.test.runner.AndroidJUnitRunner
```

2. 开发者选项里打开“USB 调试（安全设置）”后再跑 `connectedDebugAndroidTest`（取决于 MIUI 版本）。

> 该场景下 Gradle 仍可能显示 `BUILD SUCCESSFUL`，要以任务输出里是否出现 `AndroidTestRunner failed` 为准。

### 4.3 进程与端口排查

`ps` 在沙箱中不可用；查端口用 `lsof -nP -iTCP:<port> -sTCP:LISTEN`，查设备用 `adb devices`。

---

## 5. 缓存与空间

- `.cache` 约 1.1 GB（Gradle 依赖 + wrapper + Android 构建缓存）。
- 签名：`keystore/phonedock.jks`（`scripts/make-keystore.sh` 生成，口令默认 `phonedock`，
  可用 `PHONEDOCK_STORE_PASSWORD` / `PHONEDOCK_KEY_PASSWORD` 覆盖）；该目录已在 `.gitignore`。
- 清理：`make clean-cache`，下次构建自动重建。
- 缓存已被 `.gitignore` 排除，不会进版本库。
