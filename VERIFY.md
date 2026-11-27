# PhoneDock 验证与验收记录

> 记录“验证了什么、怎么验证、结果如何”。环境见 [ENVIRONMENT.md](ENVIRONMENT.md)，
> 技术方案见 [DEV.md](DEV.md)，功能见 [README.md](README.md)。

---

## 0. 分工约定

| 侧 | 谁来做 | 允许的动作 |
|---|---|---|
| PC 端 | 可由代理执行 | 构建、单测、Lint、Release 打包、依赖解析、APK 静态检查，以及对**已由人工启动的手机服务**发 HTTP 请求 |
| 手机端 | **一律人工执行** | adb 安装/启动、授权、卸载、真机功能验收 |
| 只读诊断 | 代理可执行（2026-11-27 起） | `adb logcat`、`dumpsys`、`screencap`、`adb shell content query` 等只读操作 |

代理不执行会改变手机状态的操作（install/am start/授权/卸载）。原因：真机是本机资源，且 MIUI 上 adb 安装/授权有策略拦截。

---

## 1. PC 端测试矩阵

`make build` / `./gradlew :app:testDebugUnitTest`，共 **93 个用例**：

| 测试类 | 数量 | 覆盖点 |
|---|---|---|
| `core/RouterTest` | 7 | 字面量/参数路径、方法不匹配、段数不匹配、重复与非法路由 |
| `core/AuthTest` | 11 | Bearer 解析、缺失不计次、10 次失败锁 60s、按 IP 隔离、窗口过期、成功清零、动态 token |
| `core/RequestLogTest` | 4 | 环形容量、最新在前、字段记录、清空 |
| `core/EnvelopeTest` | 3 | 信封结构、`data=null`、载荷序列化 |
| `server/DockHttpServerTest` | 22 | **真实 socket**：401/404/405/429/5001、`device/info`、ping、**手电筒开/关/非法 body/失败**、能力发现、query、路径参数、日志、超限 body 不断连 |
| `server/AlbumHttpTest` | 30 | **真实 socket**：`kind` 必填（缺省/`all`/非法值→1001）、分页与参数校验、`generationModified` 透出、`sinceGenerationModified` 过滤与边界、`version` 水位与权限、`hash` 摘要/3001/kind/权限/释放传输锁、原文件流、缩略图尺寸限制、能力关闭 3003、能力发现（album 1.1 五个端点）、日志、传输锁释放 |
| `capabilities/album/Sha256Test` | 3 | 纯 JVM：空输入 / `abc` / 100 KB（跨 64 KiB 缓冲）的已知 SHA-256 向量与字节计数 |
| `server/CapabilitiesDocTest` | 8 | **自描述文档**：协议/鉴权/运行时长、错误目录完整性、端点说明完整性、参数默认值/边界/必填项、响应结构 vs 真实字段（含 `version` 与 `hash`）、能力开关、自身端点 |
| `core/SchemaTest` | 4 | 序列化描述符 → 结构说明：字段、基本类型、可空/可选、数组与枚举 |
| `ExampleUnitTest` | 1 | 模板用例 |

策略：`core/` 与 `capabilities/` 不依赖 Android API；`MediaSource`、`PermissionChecker`、`DeviceInfoProvider`、`TorchController` 都是接口；
集成测试用 `DockHttpServer(port = 0)` 起真实服务发真实 HTTP 请求。**测不到**：MediaStore SQL/列行为、`loadThumbnail`、CameraManager、Service 生命周期。

---

## 2. PC 端验收结果

| 项 | 结果 |
|---|---|
| 干净构建 | ✅ `make build` |
| 单元测试 | ✅ 93/93 |
| Lint | ✅ 0 error / 22 warning（版本可升级、KTX 风格类，非阻塞） |
| Release | ✅ 已自签，2.58 MB，`apksigner verify` 通过（`CN=PhoneDock`） |
| APK 权限 | ✅ INTERNET、ACCESS_NETWORK_STATE、ACCESS_WIFI_STATE、READ_MEDIA_IMAGES/VIDEO/VISUAL_USER_SELECTED、FOREGROUND_SERVICE(+DATA_SYNC)、POST_NOTIFICATIONS、WAKE_LOCK |
| 流式响应 | ✅ 原图/视频走 `ApiResult.Stream`，测试断言字节与 `Content-Length` 一致 |
| v1.1 协议 | ✅ `kind` 必填、`sinceGenerationModified` 过滤、`items[].generationModified`、`/album/version`、`/album/media/{id}/hash`、自描述文档同步（单测） |

---

## 3. 真机验收记录

### 3.1 M1 骨架（2026-11-27，App 前台，`192.168.1.215:8765`，token `2179`）

| # | 用例 | 结果 |
|---|---|---|
| 1 | `GET /v1/capabilities` | ✅ 200 |
| 2 | `GET /v1/device/info` | ✅ `22101317C` / Xiaomi / Android 13 / 电量 / 存储 / IP / uptime |
| 3 | `POST /v1/device/ping` | ✅ 回显 + `serverTime` |
| 4 | 中文 + emoji echo | ✅ UTF-8 正确 |
| 5 | 非法 JSON body | ✅ `1001` |
| 6 | 缺 token / 错 token | ✅ 401 + `2001` / 401 + `2002` |
| 7 | 未知路径 / DELETE | ✅ 404 + `1004` / 405 |
| 8 | 20 并发 | ✅ 20/20 200 |
| 9 | keep-alive 复用 | ✅ 第二次 `time_connect=0` |
| 10 | 10 次顺序延迟 | ✅ 平均 47.7 ms |
| 11 | 70 KB body | ⏸ 未复验（已修复 + 单测覆盖） |
| 12 | 429 限流 | ⏸ 真机未触发（会锁 IP 60 s），单测覆盖 |

### 3.2 M2 相册（2026-11-27，已通过）

| # | 用例 | 结果 |
|---|---|---|
| 1 | `kind=image&limit=2` | ✅ `total=109`，字段完整，`durationMs=null` |
| 2 | `kind=video&limit=2` | ✅ `total=6`，`durationMs=14553/22067` |
| 3 | `kind=all&limit=3` | ✅ `total=115`，按 `dateAdded` 倒序归并（**历史记录**；v1.1 起 `all` 已移除） |
| 4 | 分页 `offset=2&limit=2` | ✅ 切片正确 |
| 5 | 原图 `id=1000112680` | ✅ 5,412,777 B、`Content-Length` 一致、JPEG 4000×3000、1.36 MB/s |
| 6 | 视频 `id=1000111077` | ✅ 37,940,488 B、MP4、26 s（1.46 MB/s） |
| 7 | 缩略图 | ✅ 修复后 240×320、24,729 B（首次实测 ROM 返回 428×571，已加二次缩放） |
| 8 | 负例 | ✅ `kind=audio`→1001、`limit=5000`→1002、`offset=-1`→1002、`size=640`→1001、无 kind→1001、id 不存在→3001 |

> v1.1 起 `/v1/album/media` 的 `kind` 必填且只接受 `image` / `video`；上表用例 3 仅作为历史记录，当前契约见 [DEV.md](DEV.md) §6.7 与 §23。

**踩坑记录（两台都是同一台 ROM 的 MediaProvider 限制）**

1. `IllegalArgumentException: Invalid column media_type` —— `images`/`video` 查询不能投影 `media_type`。
   修复：投影去掉该列；v1.1 起 `kind` 直接由调用方指定，不再由 `mime_type` 推断。
2. `IllegalArgumentException: Invalid token LIMIT` —— 该 ROM 会解析 `sortOrder` 并拒绝 `LIMIT`。
   修复：sortOrder 只给 `ORDER BY`，offset/limit 用游标 `moveToPosition` + 计数完成。

两条都通过 `adb logcat` 定位、`adb shell content query` 交叉验证；对应单测无法覆盖（不执行 SQL）。

### 3.3 M3 视频（部分验证）

| 项 | 结果 |
|---|---|
| 37.9 MB 视频完整下载 | ✅ 字节数一致、MP4 可识别、26 s、1.46 MB/s |
| 56.5 MB 视频完整下载（M5 前台服务下） | ✅ 字节数一致、**7.6 s、7.44 MB/s**（WifiLock 生效后吞吐明显提升） |
| ≥100 MB 视频 + 息屏 10 分钟 | ⏸ 待测 |

### 3.4 M4 / M5（2026-11-27，部分验证通过）

> 首次息屏测试失败的原因不在服务实现，而是 MIUI 的 `SwipeUpClean` 清理策略；处理见 §3.4 第 9 行与 README。

| # | 用例 | 结果 |
|---|---|---|
| 1 | `/v1/capabilities` 含 `POST /v1/device/flashlight` | ✅ |
| 2 | 手电筒开 / 关 | ✅ `{"data":{"on":true}}` / `{"on":false}`，闪光灯实际亮灭 |
| 3 | 手电筒非法 body | ✅ `1001` |
| 4 | 前台服务 | ✅ `dumpsys activity services`：`isForeground=true foregroundId=1`，类型为 `dataSync` |
| 5 | 常驻通知 | ✅ 通知栏可见；`channel=phonedock-service`，`flags=0x62`（ongoing + 不可清除 + 前台服务） |
| 6 | WifiLock | ✅ `dumpsys wifi`：`WifiLock{PhoneDock:WifiLock type=3}`（FULL_HIGH_PERF） |
| 7 | 服务运行期无异常日志 | ✅ logcat 无本应用 E/F 级日志 |
| 8 | 设置页界面（端口 / 相册开关 / Token / 日志） | ⏸ 待人工界面验收 |
| 9 | 息屏后仍可请求 | ❌ 失败：锁屏后连接被拒。`logcat -b events` 显示 `am_kill ... SwipeUpClean`，进程、服务、通知全部被 MIUI 清理 |
| 10 | 自签 release APK | ✅ 构建与 `apksigner verify` 通过（`CN=PhoneDock`），待真机安装 |

### 3.5 M6 增量与哈希（PC 单测通过，真机待验收）

| # | 用例 | 结果 |
|---|---|---|
| 1 | `kind` 必填 | ✅ 单测：缺省 / `all` / `audio` → `1001` |
| 2 | `sinceGenerationModified` 过滤 | ✅ 单测：严格大于水位、等于水位返回空页、非法值 → `1001` |
| 3 | item 携带 `generationModified` | ✅ 单测：字段与值正确透出 |
| 4 | `GET /v1/album/version` | ✅ 单测：返回两个 collection 的最大水位、双权限检查、能力关闭 `3003` |
| 5 | SHA-256 算法与 `/album/media/{id}/hash` | ✅ JVM `Sha256Test`：空输入 / `abc` / 100 KB 已知向量与字节计数；HTTP 契约：摘要/size 透出、`3001`、kind 校验、`3003`、计算后释放传输锁 |
| 6 | 自描述文档 | ✅ 单测：8 个端点、必填/边界参数、`device/info`/`media`/`items`/`version`/`hash` 结构与真实响应字段一致（文档约 11 KB） |
| 7 | 真机 `GENERATION_MODIFIED` 投影与 `MAX` 性能 | ⏸ 待人工（本次无设备连接） |
| 8 | 真机 hash 与 `sha256sum` 比对（图片 + 37.9 MB 视频） | ⏸ 待人工 |
| 9 | 真机增量循环（新增/修改一张图后水位上涨，带 `since` 只返回该图） | ⏸ 待人工 |
| 10 | ROM 不支持 generation 列时的 `DATE_MODIFIED` 降级 | ⏸ 无法构造，留作已知风险 |

---

## 4. 验收步骤（人工执行）

### 4.1 安装与启动

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

打开 App（建议顺带把 release 签名版也装一次：`adb install -r app/build/outputs/apk/release/app-release.apk`），
点 **启动服务**，首次会请求通知权限（允许后才有常驻通知），再点 **授予相册权限**。

### 4.2 M4：手电筒

```bash
TOKEN=2179; IP=192.168.1.215
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"on":true}' http://$IP:8765/v1/device/flashlight; echo   # 预期 {"data":{"on":true}}
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"on":false}' http://$IP:8765/v1/device/flashlight; echo  # 预期 {"data":{"on":false}}
```

### 4.3 M5：运行时与设置

1. 拉下通知栏，应看到「PhoneDock 运行中 · 端口 8765」常驻通知。
2. 息屏 2 分钟后从电脑请求 `/v1/device/info`，应仍正常（有 WifiLock）。
3. 打开 App → **设置**：改端口、关相册能力（再请求 `album` 应返回 `3003`）、重置 Token、查看请求日志。
4. 关掉 App 界面（从最近任务划掉）后服务仍在；在 App 里点「停止服务」才真正停止。

### 4.4 M3 大文件（可选）

```bash
# 找一个大视频的 id
curl -s -H "Authorization: Bearer $TOKEN" "http://$IP:8765/v1/album/media?kind=video&limit=10"
# 下载并计时（息屏状态下执行）
curl -s -o /tmp/pd-big.mp4 -w "time=%{time_total}s size=%{size_download}\n" \
  -H "Authorization: Bearer $TOKEN" "http://$IP:8765/v1/album/media/<id>/content?kind=video"
```

### 4.5 M6：增量与哈希（人工）

```bash
TOKEN=2179; IP=192.168.1.215

# 1. 当前水位
V=$(curl -s -H "Authorization: Bearer $TOKEN" http://$IP:8765/v1/album/version \
  | python3 -c 'import json,sys;print(json.load(sys.stdin)["data"]["version"])')
echo "version=$V"

# 2. 用当前水位增量查询：没有新增/修改时预期空页
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://$IP:8765/v1/album/media?kind=image&sinceGenerationModified=$V&limit=5"

# 3. 在手机上拍一张新照片后重新取水位（应 > V），再带 since=$V 查询，应只返回新照片

# 4. 哈希与本地 sha256sum 比对
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://$IP:8765/v1/album/media/1000112680/hash?kind=image"
curl -s -o /tmp/orig.jpg -H "Authorization: Bearer $TOKEN" \
  "http://$IP:8765/v1/album/media/1000112680/content?kind=image"
shasum -a 256 /tmp/orig.jpg

# 5. 负例
curl -s -H "Authorization: Bearer $TOKEN" "http://$IP:8765/v1/album/media?kind=all"   # 1001
curl -s -H "Authorization: Bearer $TOKEN" "http://$IP:8765/v1/album/media/999/hash?kind=image"  # 3001
```

---

## 5. 待验证 / 遗留

| 项 | 状态 |
|---|---|
| 缩略图尺寸 ≤320 | ✅ 已复验（240×320） |
| M1 第 11 项（70 KB body → 1001） | ✅ 已复验（返回 `1001`，连接未重置） |
| M4 手电筒 | ✅ 已复验（开/关/非法 body） |
| M5 前台服务 / 通知 / WifiLock | ✅ 已复验（dumpsys 证据见 3.4） |
| M5 设置页界面与能力开关 | ⏸ 待人工验收 |
| M5 息屏后仍可请求 | ❌ 首测失败（MIUI `SwipeUpClean` 杀进程）；已加 `stopWithTask=false` + `START_STICKY`，并需按 README 调整 MIUI 省电/自启动设置后复测 |
| M3 ≥100 MB 视频 + 息屏 | ⏸ 待测 |
| M6 增量查询 / `version` / `hash` 真机验收 | ⏸ 待人工（PC 单测覆盖，见 3.5） |
| `GENERATION_MODIFIED` 列不可用时的降级 | 无法构造，仅代码路径；真实 ROM 上未经验证 |
| 大库 `MAX(generation_modified)` 与 `ORDER BY generation_modified DESC` 耗时 | 待真机评估（媒体量 >1 万时） |
| 429 限流真机验证 | 未做（会锁 IP 60 s），单测覆盖 |
| `count` 每次全表查询 | 媒体量大时需缓存或改 `Bundle` 分页参数 |
