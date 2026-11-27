# PhoneDock（手机坞）技术方案 v1.1

> 文档状态：v1 方案已定稿；§17–§21 为 M1/M2 实现阶段的补充记录；§23 为 v1.1 增量同步与按需哈希扩展  
> 适用版本：v1（Android 13+）  
> 关联决策：命名、范围、协议、复杂度评估均已在前期讨论中确认

---

## 1. 项目概述

**PhoneDock** 是一个常驻 Android 局域网的“能力提供者”。手机端只做一件事：把 Android 系统能力（相册、设备信息、后续的剪贴板/通知/硬件开关等）封装成一组带版本号的 HTTP 接口，由 PC 端作为唯一决策者进行调用。

**核心设计原则：**

1. **手机端哑终端化**：不维护“已导入”状态、不处理墓碑、不做差分。只负责“查询”和“读取”；v1.1 起仅在调用方显式请求哈希接口时流式计算一次 SHA-256（不缓存、不后台预计算）。
2. **PC 端权威化**：所有业务判断（去重、归档、删除传播、墓碑）全部在 PC 端完成。
3. **能力插件化**：每个能力独立 package，通过注册表挂载路由；新增能力不触碰核心代码。
4. **协议一次定型**：`/v1/` 前缀、统一信封、GET/POST 双通道、能力发现接口，为后续扩展留足空间。

---

## 2. 命名与标识

| 项 | 值 |
|---|---|
| 英文名 | PhoneDock |
| 中文名 | 手机坞 |
| 包名 | `com.example.phonedock`（占位符，创建项目时替换为实际反向域名） |
| 默认端口 | `8765` |
| 协议前缀 | `/v1/` |
| 配对 scheme（预留） | `phonedock://pair?ip=&port=&token=` |

---

## 3. v1 范围

### 3.1 纳入 v1

| 能力 | 内容 |
|---|---|
| `device` | 健康检查、设备信息、连通性探测 |
| `album` | 图片 + 视频的元数据分页查询（全量 / 按 `GENERATION_MODIFIED` 增量）、按需 SHA-256、原文件流式下载、缩略图 |
| 命令通道骨架 | POST + JSON body 协议层，实现零风险验证命令 `POST /v1/device/ping` 与 `POST /v1/device/flashlight` |
| 认证 | 4 位随机数字 token，Bearer 头校验，失败限流 |
| 运行时 | Foreground Service（`dataSync` 类型）、手动启停、WifiLock |
| 调试 | 请求日志（最近 200 条）、设置页查看/清空 |
| 配对 | 页面显示 IP + 端口 + token，PC 端手动输入 |

### 3.2 明确推迟

| 项 | 推迟到 | 原因 |
|---|---|---|
| Range / 断点续传 | v1.2（未排期） | 局域网大视频中断重传可接受，先验证主链路；v1.1 优先做增量同步 |
| mDNS / 二维码配对 | v2 | 手动输入足够，避免 v1 手机端做太多 |
| 视频以外的媒体类型（音频、文档） | v2 | `MediaKind` 抽象已留好扩展位 |
| 高成本系统开关（Wi-Fi/蓝牙/勿扰） | 按需 | 授权引导与系统限制差异大，逐个评估 |
| 开机自启 | 不做 | 自用可控，手动启动更符合预期 |

---

## 4. 技术栈与依赖

| 项 | 选型 | 说明 |
|---|---|---|
| 语言 | Kotlin | AI 开发不限定语言，Kotlin 协程与流式 IO 最顺手 |
| minSdk / targetSdk | 33 / 35 | 仅支持 Android 13+，省去旧存储权限分支 |
| HTTP 服务器 | NanoHTTPD | 单依赖、支持流式响应、线程池可配 |
| JSON | Moshi 或 kotlinx.serialization | 二选一，推荐 kotlinx.serialization（Kotlin 原生） |
| 异步 | Kotlin Coroutines | MediaStore 查询与文件流走 `Dispatchers.IO` |
| 持久化 | SharedPreferences | 仅存 token、端口配置；不存媒体状态 |
| 构建 | Gradle（Kotlin DSL）+ 自签 keystore | 自用侧载，`adb install -r` 更新 |
| PC 端联调 | `curl` + 现有 Go 工具 | 先用 curl 打通，再接业务 |

> Native 库说明：v1 全部为纯 Java/Kotlin 依赖，不涉及 16KB page size 问题；未来若引入 native 库需重新评估 targetSdk 35 的兼容要求。

---

## 5. 架构设计

### 5.1 分层

```
┌─────────────────────────────────────────────┐
│  UI 层（MainActivity / SettingsActivity）    │
│  显示 IP、端口、token、启停开关、请求日志      │
├─────────────────────────────────────────────┤
│  Service 层（DockService）                   │
│  Foreground Service，持有 HttpServer 生命周期 │
├─────────────────────────────────────────────┤
│  核心层（core/）                             │
│  Router · Auth · Envelope · ErrorCode ·      │
│  RequestLog · CapabilityRegistry             │
├─────────────────────────────────────────────┤
│  能力层（capabilities/）                     │
│  device/ · album/ · （未来：clipboard/…）    │
├─────────────────────────────────────────────┤
│  系统层                                      │
│  MediaStore · ContentResolver · CameraManager│
└─────────────────────────────────────────────┘
```

### 5.2 能力注册表

```kotlin
interface Capability {
    val name: String
    val version: String
    val description: String
    val requiredPermissions: List<String>
    fun routes(): List<Route>
}

data class Route(
    val method: HttpMethod,   // GET / POST
    val path: String,         // 不含 /v1 前缀，如 "/album/media"
    val handler: suspend (Request) -> Envelope
)

class CapabilityRegistry {
    private val capabilities = mutableListOf<Capability>()
    fun register(cap: Capability) { ... }
    fun all(): List<Capability> { ... }
    fun routes(): List<Route> { ... }
}
```

启动时注册 `DeviceCapability` 与 `AlbumCapability`；`GET /v1/capabilities` 直接从注册表生成响应。新增能力只需新增 package 并注册一行，核心层零改动。

### 5.3 目录结构

```
app/src/main/java/com/example/phonedock/
├── core/
│   ├── HttpServer.kt          // NanoHTTPD 封装，挂载 Router
│   ├── Router.kt              // 路径匹配、method 分发、异常兜底
│   ├── Auth.kt                // token 校验 + 失败限流
│   ├── Envelope.kt            // 统一响应信封
│   ├── ErrorCode.kt           // 错误码常量
│   ├── RequestLog.kt          // 内存环形日志（200 条）
│   └── CapabilityRegistry.kt
├── capabilities/
│   ├── device/
│   │   ├── DeviceCapability.kt
│   │   ├── DeviceInfo.kt
│   │   └── FlashlightController.kt
│   └── album/
│       ├── AlbumCapability.kt
│       ├── MediaKind.kt       // IMAGE / VIDEO
│       ├── MediaQuery.kt      // MediaStore 统一查询
│       └── ThumbnailLoader.kt
├── service/
│   └── DockService.kt         // Foreground Service
└── ui/
    ├── MainActivity.kt
    └── SettingsActivity.kt
```

---

## 6. 通信协议规范

### 6.1 通用约定

- 所有接口挂 `/v1/` 前缀。
- 请求与响应均为 JSON（文件流接口除外）。
- 认证：`Authorization: Bearer <token>`，`/v1/device/info` 与 `/v1/capabilities` 同样需要认证（避免暴露设备信息）。
- 传输：局域网明文 HTTP，Manifest 配置 `usesCleartextTraffic` 或 `network_security_config` 放行局域网段。

### 6.2 统一响应信封

```json
{
  "code": 0,
  "message": "ok",
  "data": { }
}
```

- HTTP 状态码只表达传输层语义：`200` 正常、`401` 未认证、`404` 路径不存在、`429` 限流、`500` 内部错误。
- 业务错误一律 `HTTP 200` + 信封内 `code != 0`。

### 6.3 错误码

| code | 含义 |
|---|---|
| 0 | 成功 |
| 1001 | 参数错误（缺参、类型错误、越界） |
| 1002 | 分页参数越界 |
| 2001 | 未携带 token |
| 2002 | token 错误 |
| 2003 | 认证失败次数超限，已临时锁定 |
| 3001 | 媒体不存在或已被删除 |
| 3002 | 所需权限未授予 |
| 3003 | 能力未启用 |
| 5001 | 内部错误（含 IO 异常） |

### 6.4 认证与限流

- 启动时用 `SecureRandom` 生成 `1000..9999` 的 4 位数字 token，存 SharedPreferences，重启不变；设置页可“重置 token”。
- 失败限流：按客户端 IP 维护内存滑动窗口，**1 分钟内失败 ≥ 10 次**则锁定该 IP 60 秒，期间返回 `429` + `code=2003`。4 位数字仅 9000 种组合，限流是必要兜底。

### 6.5 能力发现

> 实现阶段已把该接口扩展为**自描述文档**，字段清单见 §22；
> 下面是最早的契约，`capabilities[]` 仍然保留 `name/version/description/requiredPermissions/endpoints`。

`GET /v1/capabilities`

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "appVersion": "1.0.0",
    "capabilities": [
      {
        "name": "device",
        "version": "1.0",
        "description": "设备信息与基础命令",
        "requiredPermissions": [],
        "endpoints": [
          { "method": "GET",  "path": "/v1/device/info" },
          { "method": "POST", "path": "/v1/device/ping" },
          { "method": "POST", "path": "/v1/device/flashlight" }
        ]
      },
      {
        "name": "album",
        "version": "1.1",
        "description": "图片与视频元数据（全量/增量）、按需 SHA-256、原文件、缩略图",
        "requiredPermissions": ["READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO"],
        "endpoints": [
          { "method": "GET", "path": "/v1/album/media" },
          { "method": "GET", "path": "/v1/album/version" },
          { "method": "GET", "path": "/v1/album/media/{id}/hash" },
          { "method": "GET", "path": "/v1/album/media/{id}/content" },
          { "method": "GET", "path": "/v1/album/media/{id}/thumbnail" }
        ]
      }
    ]
  }
}
```

### 6.6 设备信息

`GET /v1/device/info`

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "model": "Pixel 7",
    "manufacturer": "Google",
    "androidVersion": "13",
    "appVersion": "1.0.0",
    "batteryLevel": 87,
    "batteryCharging": true,
    "storageFreeBytes": 12345678901,
    "storageTotalBytes": 128000000000,
    "ip": "192.168.1.23",
    "port": 8765,
    "uptimeSeconds": 3600
  }
}
```

### 6.7 媒体元数据查询（全量 / 增量）

`GET /v1/album/media?kind=image&sinceGenerationModified=1200&offset=0&limit=500`

| 参数 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `kind` | string | 无（必填） | `image` / `video`；**不支持 `all`** |
| `sinceGenerationModified` | int64 | 无 | 可选。只返回 `GENERATION_MODIFIED` **严格大于**该值的新增/变更记录；通常传 `/v1/album/version` 的水位 |
| `offset` | int | 0 | 分页偏移 |
| `limit` | int | 500 | 上限 1000 |

响应（`kind=image`，视频查询的 item 形状相同，`durationMs` 为毫秒整数）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "total": 12345,
    "offset": 0,
    "limit": 500,
    "items": [
      {
        "id": 12345,
        "kind": "image",
        "displayName": "IMG_20240101_123456.jpg",
        "mimeType": "image/jpeg",
        "size": 2345678,
        "dateAdded": 1704067200,
        "dateModified": 1704067200,
        "generationModified": 1201,
        "width": 4032,
        "height": 3024,
        "durationMs": null
      }
    ]
  }
}
```

- `kind` 必须明确指定 `image` 或 `video`：图片与视频分别落在两个 MediaStore collection，v1.1 起不再做跨表归并分页；缺省或 `all` 返回 `1001`。
- `sinceGenerationModified` 缺省时返回全量，按 `dateAdded` 倒序；携带时只返回 `GENERATION_MODIFIED > since` 的记录，按 `generationModified` 升序返回，`total` 为**过滤后**的数量。
- `items[].generationModified` 是该条记录自己的 `GENERATION_MODIFIED`。PC 端应以 `id + kind + size + generationModified` 作为轻量指纹做预筛，最终以内容哈希为准。
- 不要把某条 item 的 `generationModified` 直接当作下一轮的 `since`：同一 generation 可能对应多条记录，推荐水位流程见 §23.3。
- 不返回路径——路径对 CAS 差分无意义，且避免泄露目录结构。

### 6.8 媒体库版本

`GET /v1/album/version`

```json
{ "code": 0, "message": "ok", "data": { "version": 1200 } }
```

- `version` 为图片与视频两个 collection 中最大的 `GENERATION_MODIFIED`，空库返回 `0`；只增不减。
- 作为 `sinceGenerationModified` 的水位使用，需要同时具备两个媒体读权限（`3002` 表示缺少权限）。
- 删除不会产生 generation（MediaStore 没有墓碑），删除对账仍需全量列表比对（§23.1）。

### 6.9 媒体哈希（SHA-256）

`GET /v1/album/media/{id}/hash?kind=image|video`

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": 12345,
    "kind": "image",
    "size": 5412777,
    "sha256": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
  }
}
```

- 服务端流式读取文件计算 SHA-256（64 位小写十六进制），**不返回文件内容**；用于业务方按需校验少量大体积资源，避免整份传输。
- `size` 是实际读取并参与哈希的字节数，正常情况下等于元数据里的 `size`。
- 会完整读取文件，耗时与文件大小成正比；与原文件下载共用传输锁（§9.4），客户端应放宽读超时。
- 媒体不存在返回 `3001`；读文件失败返回 `5001`；不传 `kind` 或传 `all` 返回 `1001`。

### 6.10 原文件下载

`GET /v1/album/media/{id}/content?kind=image|video`

- 响应头：`Content-Type: <mimeType>`、`Content-Length: <size>`。
- 响应体：`ContentResolver.openInputStream` 流式写入，**绝不整文件读入内存**。
- v1 不支持 `Range`；PC 端拉完后计算 SHA-256，失败重传整份；只需校验、不想传输时改用 §6.9 哈希接口。
- 该接口单独放宽超时（见 10.2）。

### 6.11 缩略图

`GET /v1/album/media/{id}/thumbnail?kind=image|video&size=320`

- 使用 `ContentResolver.loadThumbnail(uri, Size(size, size), null)`（API 29+）。
- 响应 `Content-Type: image/jpeg`，固定尺寸缩放，v1 只支持 `size=320`，其他值返回 `1001`。
- 视频与图片共用同一接口，靠 `kind` 区分。

### 6.12 命令通道

`POST /v1/device/ping`

请求：`{ "echo": "任意字符串" }`  
响应：`{ "code": 0, "message": "ok", "data": { "echo": "任意字符串", "serverTime": 1704067200 } }`

`POST /v1/device/flashlight`

请求：`{ "on": true }`  
响应：`{ "code": 0, "message": "ok", "data": { "on": true } }`  
失败（无闪光灯/被占用）：`code=5001`，`message` 说明原因。

> 这两个命令用于验证 POST 通道与 JSON body 解析链路；后续命令型能力按同一模式扩展，不预设清单。

---

## 7. 能力详细设计

### 7.1 `device` 能力

- `GET /v1/device/info`：聚合 `Build`、`BatteryManager`、`StatFs`、`WifiManager` 信息。
- `POST /v1/device/ping`：回显 + 服务器时间。
- `POST /v1/device/flashlight`：`CameraManager.setTorchMode`，需处理“无闪光灯”“相机被占用”两种异常。

### 7.2 `album` 能力

**MediaKind 抽象：**

```kotlin
enum class MediaKind(val apiValue: String, val permission: String) {
    IMAGE("image", MediaPermissions.IMAGES),
    VIDEO("video", MediaPermissions.VIDEO)
}
```

> v1.1 起删除 `ALL`：所有接口必须明确指定媒体类型，图片与视频分别查询各自的 collection，不再做跨表归并分页。

**MediaQuery：**

- 统一投影：`_ID, DISPLAY_NAME, MIME_TYPE, SIZE, DATE_ADDED, DATE_MODIFIED, GENERATION_MODIFIED, WIDTH, HEIGHT, DURATION`。
- 全量模式按 `dateAdded` 倒序；增量模式（`GENERATION_MODIFIED > since`）按 `generationModified` 升序，`total` 为过滤后的数量。
- 版本接口取两个 collection 的 `MAX(GENERATION_MODIFIED)`；哈希接口按 64 KiB 缓冲流式计算 SHA-256。
- 查询在 `Dispatchers.IO` 执行，单次 `limit ≤ 1000`，避免 Cursor 过大。
- `GENERATION_MODIFIED` 在个别 ROM 上不可用时，启动后一次性探测并降级为 `DATE_MODIFIED`：接口保持可用，但同一秒内的多次修改可能漏检。

**ThumbnailLoader：**

- 优先 `loadThumbnail`；捕获 `IOException` 返回 `3001`。
- 缩略图不缓存到磁盘（v1），依赖系统缩略图缓存。

**权限缺失处理：**

- `media` / `hash` / `content` / `thumbnail` 按 `kind` 检查对应的媒体读权限；`version` 跨两个 collection，需要两个权限都具备。未授予时返回 `3002`，`message` 指明缺少哪个权限；`/v1/capabilities` 中该能力的 `requiredPermissions` 照常展示，PC 端可据此提示用户。

---

## 8. 权限矩阵

| 权限 | 用途 | 申请时机 |
|---|---|---|
| `INTERNET` | HTTP 服务 | 安装时 |
| `ACCESS_NETWORK_STATE` | 获取 IP / 网络状态 | 安装时 |
| `ACCESS_WIFI_STATE` | 获取局域网 IP | 安装时 |
| `FOREGROUND_SERVICE` | 前台服务 | 安装时 |
| `FOREGROUND_SERVICE_DATA_SYNC` | `dataSync` 类型前台服务（targetSdk 34+ 必需） | 安装时 |
| `POST_NOTIFICATIONS` | 前台服务通知（Android 13+ 运行时） | 首次启动引导授予 |
| `READ_MEDIA_IMAGES` | 图片查询与读取 | 首次启用 `album` 能力时 |
| `READ_MEDIA_VIDEO` | 视频查询与读取 | 首次启用 `album` 能力时 |
| `CAMERA` | 手电筒（`setTorchMode` 不需要 CAMERA 权限，但部分厂商 ROM 要求） | 首次调用 flashlight 时按需申请；若 ROM 不要求则跳过 |

> 设置页提供“能力开关”：关闭 `album` 后，相关接口返回 `3003`，权限可引导用户去系统设置撤销。

---

## 9. 运行时与生命周期

### 9.1 Foreground Service

- `DockService` 声明 `android:foregroundServiceType="dataSync"`。
- 启动时 `startForeground` 挂常驻通知：“PhoneDock 运行中 · 端口 8765”，点击回 `MainActivity`。
- 用户通过 `MainActivity` 的开关手动启停；不做开机自启。
- 服务 `onDestroy` 时关闭 `HttpServer`、释放 `WifiLock`、清空线程池。

### 9.2 Wi-Fi 保活

- 服务运行期间持有 `WifiManager.WifiLock(WIFI_MODE_FULL_HIGH_PERF)`，防止息屏断流。
- 不使用 `WakeLock`（HTTP 请求由客户端驱动，无需 CPU 常醒）。

### 9.3 端口与 IP

- 默认端口 `8765`，设置页可改，改后需重启服务生效。
- `MainActivity` 通过 `WifiManager` 获取局域网 IP，显示 `http://<ip>:8765` 与 token。
- 监听 `0.0.0.0`，靠 token 鉴权；v1 不做 IP 白名单。

### 9.4 并发

- NanoHTTPD 线程池上限 8。
- 全文件读取接口串行化（`Semaphore(1)`）：`content` 与 `hash` 共用同一把锁，避免多路大文件同时读盘导致发热与 IO 争抢；元数据/版本/缩略图接口不受限。

---

## 10. 传输与可靠性

### 10.1 流式写

- 内容接口使用 NanoHTTPD 的 `newFixedLengthResponse(Status.OK, mime, inputStream, length)`，确保边读边写。
- 缓冲区 8KB，读完后关闭 `InputStream`。

### 10.2 超时

| 端 | 项 | 值 |
|---|---|---|
| 手机端 NanoHTTPD | socket 读超时 | 30s（元数据）/ 300s（content 接口单独配置） |
| PC 端 HTTP client | 连接超时 | 10s |
| PC 端 HTTP client | 读超时 | 30s（元数据、version）/ 600s（content、hash） |

### 10.3 大文件策略（v1）

- 不做 Range；中断后 PC 端重传整份。
- PC 端边下载边计算 SHA-256，传完即得哈希，省一次读盘。
- 新增按需哈希接口（§6.9）：只需校验少量大文件时不用下载整份；全量同步仍建议边下载边算，避免二次读盘。
- 单文件超过 2GB 时 PC 端记录警告日志（MediaStore 单文件一般不会到此量级）。

### 10.4 错误与重试

- 手机端 IO 异常统一返回 `5001`，不泄露堆栈。
- PC 端对 `5001` 和网络超时做最多 3 次重试（指数退避 1s/2s/4s），仍失败则标记该媒体为“待重试”，不阻塞整批同步。

---

## 11. 安全设计

| 项 | 措施 |
|---|---|
| 认证 | 4 位数字 token + Bearer 头；失败限流（1 分钟 10 次，锁 60 秒） |
| 传输 | 局域网明文 HTTP；Manifest 配置 `network_security_config` 仅放行 `192.168.0.0/16`、`10.0.0.0/8`、`172.16.0.0/12` |
| 信息暴露 | `/v1/device/info` 需认证；不返回路径、不返回 IMEI/MAC 等敏感标识 |
| 能力隔离 | 每个能力声明 `requiredPermissions`；未授予时返回 `3002`，不降级读取 |
| 日志 | 请求日志仅存内存（最近 200 条），不落盘；设置页可一键清空 |
| 分发 | 自签 keystore，仅侧载；不使用 Play 商店，不涉及上架合规 |

> 4 位 token 在局域网内属于“防误触”级别，不是强安全边界。文档明确此定位；若未来有更高安全需求，v2 可升级为 6 位字母数字或二维码配对。

---

## 12. PC 端对接指南

### 12.1 连通性验证

```bash
# 1. 能力发现
curl -H "Authorization: Bearer 1234" http://192.168.1.23:8765/v1/capabilities

# 2. 设备信息
curl -H "Authorization: Bearer 1234" http://192.168.1.23:8765/v1/device/info

# 3. 媒体库版本（增量水位）
curl -H "Authorization: Bearer 1234" http://192.168.1.23:8765/v1/album/version

# 4. 媒体列表（图片第一页，全量）
curl -H "Authorization: Bearer 1234" \
  "http://192.168.1.23:8765/v1/album/media?kind=image&offset=0&limit=500"

# 5. 增量：只取水位之后新增/修改的记录
curl -H "Authorization: Bearer 1234" \
  "http://192.168.1.23:8765/v1/album/media?kind=video&sinceGenerationModified=1200&offset=0&limit=500"

# 6. 按需校验哈希（不传文件内容）
curl -H "Authorization: Bearer 1234" \
  "http://192.168.1.23:8765/v1/album/media/12345/hash?kind=image"

# 7. 下载原图
curl -H "Authorization: Bearer 1234" \
  -o /tmp/out.jpg \
  "http://192.168.1.23:8765/v1/album/media/12345/content?kind=image"

# 8. 缩略图
curl -H "Authorization: Bearer 1234" \
  -o /tmp/thumb.jpg \
  "http://192.168.1.23:8765/v1/album/media/12346/thumbnail?kind=video&size=320"

# 9. 命令通道
curl -X POST -H "Authorization: Bearer 1234" \
  -H "Content-Type: application/json" \
  -d '{"echo":"hello"}' \
  http://192.168.1.23:8765/v1/device/ping
```

### 12.2 同步循环建议（PC 端）

1. `GET /v1/capabilities` 确认 `album` 能力存在且权限已授予。
2. `GET /v1/album/version` 取本轮水位 `V`（记下它，本轮结束才会用到）。
3. 分别对 `image`、`video` 循环 `GET /v1/album/media?kind=<kind>&sinceGenerationModified=<checkpoint>&offset=0&limit=500`，用 `id + kind + size + generationModified` 与本地元数据库比对，筛出“新面孔 / 有变化”。首次同步省略 `sinceGenerationModified` 拉全量。
4. 少量大文件先 `GET .../hash?kind=...` 判断是否已归档；需要归档的再 `GET .../content` 拉取，边下边算 SHA-256。
5. 哈希已在 CAS 库 → 只更新元数据；哈希在墓碑集合 → 丢弃；否则 → 归档并记录。
6. 缩略图按需拉取（列表展示时），不参与归档判断。
7. **整轮成功结束后**才把 checkpoint 记为 `V`（本轮开始时的水位）。扫描期间新写入的记录 generation > V，下一轮会再取一次（幂等），不会漏；**不要**用最后一条 item 的 `generationModified` 当水位（§23.3）。
8. 删除不会产生 generation：仍需周期性做全量列表（不带 `sinceGenerationModified`）对账，对“本地有、手机端元数据列表中没有”的条目，仅更新 `phone_present=false`，**不删除归档**。归档删除只由 PC 端显式操作触发，并写入墓碑。

---

## 13. 里程碑计划

| 里程碑 | 内容 | 验收标准 |
|---|---|---|
| **M1 骨架** | Gradle 工程、NanoHTTPD、Router、Envelope、Auth、`device` 能力（info/ping） | `curl /v1/capabilities` 与 `/v1/device/info` 返回正确信封；错误 token 返回 `2002` |
| **M2 相册图片** | `MediaKind` 抽象、`MediaQuery`、图片元数据分页、内容流式下载、图片缩略图 | PC 端拉取 500 张图片元数据并下载 10 张原图，SHA-256 校验通过 |
| **M3 视频** | 视频查询、视频内容下载、视频缩略图、大文件超时配置 | 下载一个 ≥100MB 视频，哈希校验通过，传输期间息屏不断流 |
| **M4 命令通道** | POST 解析、`/device/ping`、`/device/flashlight`、POST 错误码 | `curl -X POST` 回显正确；手电筒可开关；非法 body 返回 `1001` |
| **M5 运行时与收尾** | Foreground Service、WifiLock、设置页、请求日志、APK 签名与安装脚本 | 息屏 10 分钟后 PC 端仍可请求；日志页可见最近请求；`adb install -r` 升级成功 |
| **M6 增量与哈希（v1.1）** | `GENERATION_MODIFIED` 水位、增量分页、能力版本 1.1、按需 SHA-256 | `version` 返回水位；带水位只返回新增/修改；`hash` 与本地 `sha256sum` 一致；`kind=all` 返回 `1001` |

---

## 14. 风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| 4 位 token 被暴力尝试 | 局域网内他人可枚举 | 失败限流（10 次/分钟锁 60 秒）；文档注明“防误触级别” |
| Android 15 `dataSync` 前台服务 6 小时限制 | 长时间运行可能被系统停止 | 自用场景单次同步通常远小于 6 小时；超限时通知用户重启服务；备选切换 `specialUse` 类型（侧载无审核顾虑） |
| 用户拒绝 `POST_NOTIFICATIONS` | 前台服务通知不显示 | 首次启动引导授予；拒绝时仍可运行，但设置页提示“通知未授权，服务可能被系统回收” |
| 大视频传输超时 | 重传代价高 | content 接口单独 300s/600s 超时；Range 待后续版本 |
| NanoHTTPD 流式写误用 | 大文件 OOM | 代码评审强制检查：content 接口必须用 `InputStream` 响应，禁止 `readBytes()` |
| 厂商 ROM 限制手电筒 | flashlight 失败 | 返回 `5001` + 明确 message；PC 端按能力发现结果决定是否展示该命令 |
| 媒体权限被撤销 | album 接口失败 | 返回 `3002`；PC 端提示用户重新授权 |

---

## 15. 未来扩展方向

| 能力 | 说明 | 预估复杂度 |
|---|---|---|
| `clipboard` | 读写剪贴板（Android 10+ 后台读剪贴板受限，需前台） | 低 |
| `notification` | 读通知（需 `NotificationListenerService` 引导授权） | 中 |
| `files` | 通用文件浏览与下载（`SAF` 或指定目录） | 中 |
| `sms` | 读短信（敏感权限，需显式开关） | 中 |
| `camera` | 远程触发拍照（需 `CAMERA` 权限与前台界面配合） | 高 |
| `sensor` | 加速度/陀螺仪/光线传感器读数 | 低 |
| Range 支持 | content 接口断点续传 | 中 |
| mDNS / 二维码配对 | 免手动输入 | 低 |

所有扩展均遵循同一模式：新增 `capabilities/<name>/` package，实现 `Capability` 接口，注册一行，核心层零改动。

---

## 16. 附录：决策记录

| # | 决策 | 结论 |
|---|---|---|
| 1 | 架构方向 | 手机端 HTTP 网关（哑终端），PC 端权威决策 |
| 2 | 命名 | PhoneDock / 手机坞，包名占位符 `com.example.phonedock` |
| 3 | 最低版本 | minSdk 33（Android 13），targetSdk 35 |
| 4 | 语言 | 不限定，推荐 Kotlin |
| 5 | HTTP 服务器 | NanoHTTPD |
| 6 | 认证 | 4 位随机数字 token + Bearer + 失败限流 |
| 7 | 协议 | `/v1/` 前缀、统一信封、GET/POST 双通道、能力发现 |
| 8 | 配对 | v1 手动输入 IP + 端口 + token |
| 9 | 媒体范围 | v1 图片 + 视频，`MediaKind` 抽象 |
| 10 | 视频复杂度控制 | 手机端提供缩略图；Range 推迟到后续版本 |
| 11 | 命令通道 | v1 纳入 POST 协议层，实现 ping + flashlight 验证 |
| 12 | 状态管理 | 手机端无状态；PC 端维护元数据库与墓碑 |
| 13 | 运行时 | Foreground Service（`dataSync`）、手动启停、WifiLock |
| 14 | 端口 | 默认 8765，可配置 |
| 15 | v1.1 取消 `kind=all` | 所有接口必须显式 `image` / `video`，删除跨表归并分页 | 增量水位需要单 collection 内稳定排序；归并分页引入额外复杂度，而调用方本就需要按类型分别同步 |
| 16 | 手机端是否计算哈希 | 新增**按需** SHA-256 接口，不做后台/缓存计算 | 少量大文件“只校验不传输”的收益大于手机端算力成本；不改变“PC 端权威”原则 |
| 17 | `version` 的口径 | image + video 两个 collection 的最大 `GENERATION_MODIFIED`，空库为 0 | 与 `sinceGenerationModified` 同源、可直接比较；不额外持久化同步状态 |

---

---

## 17. 实现结构（v1.1）

```
app/src/main/java/top/lizec/phonedock/
├── core/                         # 纯 JVM，不 import Android
│   ├── ErrorCode.kt              # 业务码（§6.3 + 1004）
│   ├── Json.kt                   # 全局 Json 配置
│   ├── Envelope.kt               # 统一信封 + okData/badRequest
│   ├── ApiResult.kt              # Json / Stream 两种响应；Envelope.asResult()
│   ├── Route.kt                  # HttpMethod / ApiRequest / Route
│   ├── Router.kt                 # method + 路径段匹配，支持 {id}
│   ├── Auth.kt                   # Bearer + 按 IP 滑动窗口限流（时钟可注入）
│   ├── RequestLog.kt             # 200 条环形内存日志
│   ├── PermissionChecker.kt      # 权限检查抽象
│   ├── Capability.kt             # 能力接口
│   ├── CapabilityRegistry.kt     # 注册表 + /v1/capabilities 生成
│   └── DockHttpServer.kt         # NanoHTTPD 封装（认证→路由→信封/流→日志）
├── capabilities/album/           # 相册能力
│   ├── MediaKind.kt              # IMAGE/VIDEO + 权限名（无 ALL）
│   ├── MediaItem.kt              # 领域模型 + 对外 payload（含 generationModified、version、hash）
│   ├── MediaSource.kt            # 读取抽象（分页/版本/哈希/原文件/缩略图）
│   ├── Sha256.kt                 # 纯 JVM 流式 SHA-256（单测覆盖已知向量）
│   ├── AlbumCapability.kt        # 路由、参数校验、权限门禁、传输串行锁、流式响应
│   └── MediaStoreMediaSource.kt  # 唯一接触 MediaStore / SQL 的文件
├── capabilities/device/          # DeviceInfo / Provider / TorchController / Camera 实现
├── service/DockService.kt        # 前台服务：dataSync + WifiLock + 常驻通知，持有 HTTP 服务
├── runtime/                      # DockSettings（token/端口/能力开关）、DockRuntime（装配）、NetworkAddress
├── PhoneDockApp.kt               # Application，持有 runtime
├── MainActivity.kt               # 首页：状态、地址、token、启停（经 Service）、相册授权、设置入口
└── SettingsActivity.kt           # 设置页：端口、相册能力开关、Token 重置、请求日志
```

关键职责：

- **`DockHttpServer`**：认证 → 路径解析 → 路由 → handler；handler 返回 `ApiResult`，JSON 走信封，
  流走 `newFixedLengthResponse(IStatus, mime, InputStream, length)`，由 NanoHTTPD 边读边写。
  线程池固定 8；`Content-Length > 64 KiB` 的请求先丢弃 body 再回 `1001`，避免连接被重置。
- **`Auth`**：token 每次比对时从 provider 读取，因此重置 token 立即生效，无需重启服务。
- **`CapabilityRegistry`**：`/v1/capabilities` 由注册表实时生成，能力声明与实现不会漂移。
- **`AlbumCapability`**：参数校验 → 权限门禁 → `MediaSource`；`content` 与 `hash` 共用 `Semaphore(1)` 串行，
  `ReleaseOnClose` 在流关闭时释放，异常断开也不会泄漏；`hash` 在计算完成后立即释放。
- **`MediaStoreMediaSource`**：分页不依赖 provider 的 LIMIT（该 ROM 会拒绝 `LIMIT` token），
  sortOrder 只给 `ORDER BY`，offset/limit 由游标 `moveToPosition` + 计数完成；投影含
  `_id/display_name/mime_type/_size/date_added/date_modified/generation_modified/width/height`（视频另加 `duration`），
  列缺失时降级为默认值。`kind` 由调用方指定、不再从 MIME 推断。增量查询用
  `generation_modified > ?` 过滤并按 `generation_modified ASC, _id ASC` 排序；`GENERATION_MODIFIED`
  首次使用时探测，不可用则全程降级为 `date_modified`。版本接口分别取两个 collection 的
  `MAX(generation_modified)`；哈希接口按 64 KiB 缓冲流式读取并返回小写十六进制摘要。

---

## 18. 实现与 v1 方案的差异

| # | 方案原文 | 实际实现 | 原因 |
|---|---|---|---|
| 1 | 错误码表无“路径不存在” | 新增 `1004`，HTTP 404 时信封带 `code=1004` | 404 需要可判断的业务码，避免误用 1001 |
| 2 | §11 用 `network_security_config` 只放行局域网段 | `usesCleartextTraffic=true`，不做 IP 白名单 | 该配置只能写域名/单个 IP，无法表达 CIDR；§9.3 也明确 v1 不做 IP 白名单 |
| 3 | M5 才用 Foreground Service | M1/M2 由 `MainActivity` 直接持有服务 | 先打通协议链路；迁移到 Service 时 `DockRuntime` 的装配代码可原样复用 |
| 4 | `uptimeSeconds` 含义未写明 | 服务启动至今的秒数 | 对“服务是否稳定”更有意义 |
| 5 | 未规定请求体上限 | 64 KiB，超限返回 `1001`；超限时先丢弃 body（≤1 MiB），更大则断连 | 不读掉 body 会导致客户端收到 connection reset（真机实测） |
| 6 | 认证与路径校验顺序未写明 | 先认证再解析路径 | 未授权时不泄露“哪个接口存在” |
| 7 | token 重置是否需重启未写明 | 无需重启，动态读取 | 减少一次服务抖动 |
| 8 | §6.7 原方案支持 `kind=all` 归并分页 | v1.1 已移除：`kind` 必填，images / video 分别查询 | 增量水位需要单 collection 内稳定排序；归并分页复杂且调用方本就按类型同步 |
| 9 | content/thumbnail/hash 的 `kind` 是否必填未写明 | 必须显式 `image`/`video`，缺省或 `all` 返回 `1001` | `all` 无法定位具体 collection 与 MIME |
| 10 | 未提 Android 14+ 的“仅选中照片” | 把 `READ_MEDIA_VISUAL_USER_SELECTED` 视作已授予 | 新机型只返回用户可见子集，不报 3002 |
| 11 | 只说“文件传输串行化” | `content` 与 `hash` 共用 `Semaphore(1)`，`thumbnail` 不占 | 两者都是一次完整读盘；缩略图很小，占锁会拖慢列表加载 |
| 12 | 未规定 `total` 的取法 | 每次请求额外做一次 count 查询 | MediaStore 无聚合接口；v1 数据量可接受 |
| 13 | §10.4 错误“不泄露堆栈” | `5001` 的 message 追加异常类名（如 `内部错误（IllegalArgumentException）`） | 真机排查需要线索；不含堆栈与路径，完整栈只进 logcat |
| 14 | 未规定投影列 | 投影不含 `media_type`；`kind` 由调用方指定（v1.1 起不再由 MIME 推断） | 该 ROM 的 `images` 查询投影 `media_type` 直接抛 `IllegalArgumentException`（真机实测） |
| 15 | 分页用 `LIMIT/OFFSET` | sortOrder 只给 `ORDER BY`，分页在游标本地完成 | 该 ROM 解析 sortOrder 时拒绝 `LIMIT` token（`Invalid token LIMIT`，真机实测） |
| 16 | 手电筒按 ROM 情况申请 CAMERA | 不声明 CAMERA；`setTorchMode` 失败统一转 5001 并给出可读原因 | `setTorchMode` 本身不需要 CAMERA；声明了反而在部分 ROM 上要求运行时授权 |
| 17 | 未规定通知权限被拒时的行为 | 拒绝 POST_NOTIFICATIONS 仍可启动服务，只是没有常驻通知 | 通知只是可见性，不影响服务与接口 |
| 18 | 能力开关未规定实现 | 设置页开关直接让 `album` 接口返回 `3003`，权限不撤销 | 撤销权限需要跳系统页，体验差；开关语义在接口层更可控 |
| 19 | M5 才进前台服务 | 已按 §9.1 落地：`DockService`（`dataSync`）+ `WifiLock(WIFI_MODE_FULL_HIGH_PERF)` + 常驻通知；Activity 只负责发启停 Intent | 息屏/切后台仍可长传，满足 M3 验收前提 |
| 20 | 未定义增量同步机制 | 新增 `sinceGenerationModified`（`GENERATION_MODIFIED >`）、item 携带 `generationModified`、`/album/version` 水位 | 避免每轮全量翻页；generation 全卷单调、跨 image/video 可比较 |
| 21 | 未提供“只校验不传输”的手段 | 新增 `GET /album/media/{id}/hash`，流式计算 SHA-256、不缓存 | 少量大文件只校验不传输；与“手机端哑终端”原则的关系见 §23.5 |
| 22 | 未规定 generation 列不可用时怎么办 | 首次使用时探测，不可用则降级为 `date_modified` | 个别 ROM 可能拒绝新列；降级后接口仍可用，同一秒内多次修改可能漏检 |
| 23 | 未规定版本接口的权限 | `/album/version` 需要图片与视频两个读权限 | 版本是跨两个 collection 的水位，缺任一都无法给出完整水位 |
| 24 | 未规定哈希与下载的并发关系 | 共用 `Semaphore(1)`，等待超过 30 秒返回 `5001` | 避免两个全文件读取同时打盘 |

---

## 19. 响应样例（单测断言过的形状）

```json
// GET /v1/device/info
{"code":0,"message":"ok","data":{"model":"TestPhone","manufacturer":"TestCorp","androidVersion":"13",
 "appVersion":"1.0","batteryLevel":87,"batteryCharging":true,"storageFreeBytes":12345678901,
 "storageTotalBytes":128000000000,"ip":"192.168.1.23","port":8765,"uptimeSeconds":3600}}

// POST /v1/device/ping  {"echo":"hello"}
{"code":0,"message":"ok","data":{"echo":"hello","serverTime":1700000000}}

// GET /v1/album/media?kind=image&offset=0&limit=1
{"code":0,"message":"ok","data":{"total":12345,"offset":0,"limit":1,"items":[{"id":12345,
 "kind":"image","displayName":"IMG_20240101_123456.jpg","mimeType":"image/jpeg","size":2345678,
 "dateAdded":1704067200,"dateModified":1704067200,"generationModified":1201,"width":4032,
 "height":3024,"durationMs":null}]}}

// GET /v1/album/version
{"code":0,"message":"ok","data":{"version":1201}}

// GET /v1/album/media/12345/hash?kind=image
{"code":0,"message":"ok","data":{"id":12345,"kind":"image","size":5412777,
 "sha256":"9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"}}

// kind 缺失 / kind=all（v1.1 起）
{"code":1001,"message":"kind 必须是 image / video","data":null}

// 错误 token
HTTP/1.1 401  {"code":2002,"message":"token 错误","data":null}

// 未知路径
HTTP/1.1 404  {"code":1004,"message":"接口不存在：/v1/nope","data":null}

// 分页越界
{"code":1002,"message":"limit 必须在 1..1000 之间","data":null}

// 权限缺失
{"code":3002,"message":"缺少权限：android.permission.READ_MEDIA_IMAGES","data":null}
```

---

## 20. 可测性设计

由于真机操作一律由人工执行，PC 端必须能回归协议层：

1. **核心层不依赖 Android**：`Router`、`Auth`、`Envelope`、`RequestLog`、`Capability` 全是纯 Kotlin。
2. **系统能力藏在接口后**：`DeviceInfoProvider`、`MediaSource`、`PermissionChecker`，
   测试用假实现即可覆盖分页、权限、错误码等分支；纯计算逻辑（如 `Sha256`）单独抽成 JVM 类，直接用已知向量断言。
3. **服务器可独立启动**：`DockHttpServer(port = 0)` 用系统临时端口，测试发真实 HTTP 请求，
   覆盖“认证 → 路由 → 信封/流 → 日志”全链路。
4. **测不到的部分**（只能真机）：MediaStore 的 SQL/列行为（含 `GENERATION_MODIFIED` 探测与降级）、`loadThumbnail`、ContentResolver 返回、大文件哈希耗时。
5. 测试清单与结果见 [VERIFY.md](VERIFY.md)。

---

## 21. 状态与后续

| 里程碑 | 状态 |
|---|---|
| M1 骨架 | ✅ 完成，真机通过（超限 body 一项待复验） |
| M2 相册 | ✅ 真机验收通过（图片 109 / 视频 6，原图与视频下载字节一致；v1.1 已取消 all，需按类型分别查询） |
| M3 视频 | 代码路径已实现（同一套 `MediaKind`），待大文件与息屏保活验收 |
| M4 命令通道 | ✅ 实现完成（`POST /device/flashlight`），待真机验收 |
| M5 运行时 | ✅ 实现完成（前台服务 + WifiLock、设置页、日志页、自签 release APK），待真机验收 |
| M6 增量与哈希（v1.1） | ✅ 协议、实现与单测完成；`GENERATION_MODIFIED` 列行为与真机哈希待人工验收 |

已知风险：

- `duration` 列、`loadThumbnail`、游标分页的深 offset 表现只能真机验证；
  M2 首次真机验收即在此层出现 `5001`（`Invalid column media_type`），已改为按 collection 查询，待复验。
- 全量模式仍按 `dateAdded` 倒序；深 offset（如 offset=5000）要读 5000+ 行，属于已知代价；v1 自用可接受。
- `count` 查询每次全表计数，媒体量很大时需要缓存或 `Bundle` 分页参数。
- `GENERATION_MODIFIED` 的列行为、`MAX(generation_modified)` 性能与降级路径只能在真机确认；
  哈希接口的大文件耗时（尤其 ≥100 MB 视频）也需真机测量。
- 长传输（≥100 MB）依赖 M5 的 Foreground Service + WifiLock；当前服务挂在 Activity 上。
- Range/断点续传仍未实现；`Accept-Ranges: none` 已在响应头声明。

---

## 22. 自描述能力文档（`/v1/capabilities`）

目标：**响应文本本身就能交给其他业务当文档用**，而且不会和代码漂移。

### 22.1 字段结构

| 字段 | 来源 |
|---|---|
| `apiVersion` / `appVersion` | 常量 + `PackageManager.versionName` |
| `server` | 本次请求的端口、IP、服务运行时长（运行时） |
| `protocol` | `DockHttpServer` 的常量（basePath、body 上限、读超时、线程数） |
| `auth` | `AuthPolicy`（头名、scheme、token 位数与取值范围、限流阈值/窗口/锁定时长） |
| `envelope` | 信封字段说明 + HTTP 状态码语义 |
| `errors` | 遍历 `ErrorCode` 枚举生成（码、HTTP 状态、名称、说明） |
| `capabilities[]` | 遍历 `CapabilityRegistry` → 每个能力的 `name/version/description/requiredPermissions/enabled/endpoints` |
| `capabilities[].endpoints[]` | 每条 `Route` 自带的 `EndpointDoc`：方法、路径、summary、description、查询参数、请求体字段、响应类型、**响应结构**、MIME、错误码、备注 |

> 文档不描述自身（不包含 `metaEndpoints` 之类的自引用内容）：调用方关心的是真实接口，
> 文档接口的契约由本文件与测试保证即可。

### 22.2 「从代码生成」的四个关键点

1. **路径与方法**：直接来自 `Route`，`/v1` 前缀由 `CapabilityRegistry` 统一拼接，不会写错。
2. **查询参数**：`QueryParamSpec` 同时用于**参数校验**和文档生成（默认值、允许值、最小/最大值），
   改默认值或范围时，校验逻辑与文档一起变。
3. **响应结构**：`Schema.of(SomePayload.serializer())` 从 kotlinx.serialization 描述符递归生成
   `type/fields/items/enum/nullable/optional`，改 data class 字段，文档自动更新。
4. **错误码**：`ErrorCode` 是枚举（含 `httpStatus`/`defaultMessage`/`description`），
   `errors` 目录由 `ErrorCode.entries` 生成；接口级 `errors` 列表引用枚举常量。
5. **能力开关**：`capabilities[].enabled` 直接读 `Capability.isEnabled()`，关闭相册后文档同步显示 `false`。

### 22.3 一致性由测试兜底

`server/CapabilitiesDocTest`（8 条）与 `core/SchemaTest`（4 条）覆盖：

- 错误目录必须等于 `ErrorCode.entries` 的集合（新增错误码不写文档会失败）；
- 每个端点必须有非空 `summary`/`description`、路径以 `/v1` 开头、`errors` 非空；
- `responseSchema.fields` 必须与真实响应 `data` 的字段集合完全一致（`device/info`、`album/media` 及其 `items`、
  `album/version`、`album/media/{id}/hash`）；
- 文档中的查询参数默认值/边界/允许值必须与实现一致（含必填的 `kind` 与可选的 `sinceGenerationModified`）；
- 能力开关变化必须反映到 `enabled`；

### 22.4 实际体量

当前（device 3 个端点 + album 5 个端点）文档 JSON 约 **11 KB**，随能力数量线性增长。

---

## 23. 增量同步与按需哈希（v1.1）

> 目标：外部调用者可以只拉“新增/变更”的媒体，不必每轮全量翻页；少量大体积资源可只取 SHA-256，不传输内容。

### 23.1 水位与 generation

- MediaStore 为每条媒体维护 `GENERATION_MODIFIED`（API 30+）：记录最近一次新增/元数据变更时全卷的 generation。generation 单调递增、可安全地算术比较，且 image 与 video 共用同一套编号。
- `GET /v1/album/version` 返回 `max(GENERATION_MODIFIED)`（image 与 video 两个 collection 取最大），空库为 0。
- 该值只增不减，可用来快速判断“媒体库是否有变化”。
- **删除不产生 generation**：MediaStore 没有可供读取的墓碑，删除对账仍需周期性全量列表比对（§12.2 第 8 步）。

### 23.2 分页接口契约

| 项 | 约定 |
|---|---|
| `kind` | **必填**，仅 `image` / `video`；缺省、`all` 或其他值 → `1001` |
| `sinceGenerationModified` | 可选，int64 ≥ 0；语义为 `GENERATION_MODIFIED > since`，缺省表示全量。通常传上一轮保存的 checkpoint；**首次同步不要传** |
| 增量排序 | `generationModified ASC, id ASC`；翻页期间新写入的记录只追加在末尾 |
| 全量排序 | `dateAdded DESC, id DESC`（保持 v1 行为） |
| `total` | 当前过滤条件下的总数（增量模式下不是整库总数） |
| `items[].generationModified` | 每条记录自己的 `GENERATION_MODIFIED` |
| 参数错误 | `sinceGenerationModified` 非整数/负数 → `1001`；`offset` 为负或 `limit` 不在 `1..1000` → `1002` |

### 23.3 推荐同步循环（水位使用方式）

```text
V = GET /v1/album/version                  # 本轮开始时的水位，先记下
for kind in [image, video]:
    offset = 0
    loop:
        if checkpoint is null:             # 首次同步：全量
            page = GET /v1/album/media?kind={kind}&offset={offset}&limit=500
        else:                              # 后续：只拉 checkpoint 之后的变更
            page = GET /v1/album/media?kind={kind}&sinceGenerationModified={checkpoint}&offset={offset}&limit=500
        process(page.items)                # 用 id + kind + size + generationModified 预筛
        offset += page.items.size
    until page.items is empty
checkpoint = V                             # 整轮成功结束后才前移
```

- **首次同步必须省略 `sinceGenerationModified`**：`checkpoint` 为空表示还没有同步过任何记录；此时带一个水位只会拿到“该水位之后”的记录，会漏掉存量媒体。
- **整轮结束才把 checkpoint 前移到本轮开始时的 `V`**。扫描期间新写入的记录 generation > `V`，下一轮会再取一次（处理逻辑需幂等），不会漏；扫描期间被修改的记录 generation 也 > `V`，同样会在下一轮重取。
- 不要把某条 item 的 `generationModified` 当作下一轮水位：同一 generation 可能对应多条记录，用 `>` 会跳过同批的其余记录。
- 处理条目时，先用 `id + kind + size + generationModified` 与本地元数据比对；是否需要真正校验内容由业务方决定（哈希接口或下载）。

### 23.4 哈希接口契约

| 项 | 约定 |
|---|---|
| 路径 | `GET /v1/album/media/{id}/hash?kind=image\|video` |
| 响应 `data` | `{ "id": long, "kind": "image"\|"video", "size": long, "sha256": string }` |
| 算法 | SHA-256，`sha256` 为 64 位小写十六进制 |
| 读取方式 | 64 KiB 缓冲流式读取，不整文件读入内存 |
| `size` | 实际读取并参与哈希的字节数（正常等于元数据 `size`） |
| 并发 | 与原文件下载共用 `Semaphore(1)`；等待超过 30 秒返回 `5001` |
| 失败 | 媒体不存在 `3001`；读文件失败 `5001`；参数/权限错误同其他 album 接口 |

适用场景：少量大视频的“是否已归档”校验。全量同步仍建议边下载边算哈希（§10.3），避免二次读盘。

### 23.5 与 v1 原则的关系

- 手机端仍然不维护“已导入/墓碑”状态，不做差分决策，不持久化任何同步状态。
- 哈希是调用方显式请求的一次性计算，不缓存、不后台预计算；默认链路（元数据 + 下载 + PC 端算哈希）完全不受影响。
- 增量水位完全来自 MediaStore 的 `GENERATION_MODIFIED`；PhoneDock 只做透传与比较。

### 23.6 兼容性

- album 能力版本 `1.0 → 1.1`。
- **不兼容变更**：`kind=all` 被移除，调用方需分别请求 `image` 与 `video`；`/v1/album/media` 的 `kind` 变为必填。
- 新增字段 `items[].generationModified`、新增接口 `version` / `hash` 对旧调用方无影响（忽略即可）。
- 若 ROM 不支持 `GENERATION_MODIFIED`，服务端一次性探测后降级为 `DATE_MODIFIED`：版本与过滤仍可用，但同一秒内的多次修改可能漏检；接口契约不变。


*本文档为 PhoneDock v1 的最终技术方案；§17–§21 为实现阶段的补充记录，§23 为 v1.1 增量同步与按需哈希扩展。开发过程中如遇未覆盖的边界情况，以“手机端哑终端、PC 端权威、能力插件化、协议一次定型”四条原则为准进行裁决。*
