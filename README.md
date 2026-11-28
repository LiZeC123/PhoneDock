# PhoneDock（手机坞）

把手机变成局域网里的“能力提供者”：手机端只负责提供系统能力，电脑端通过 HTTP 调用并自己做判断。

## 能做什么

| 能力 | 内容 |
|---|---|
| 设备信息 | 型号、厂商、系统版本、电量与充电状态、存储空间、局域网地址与端口、运行时长 |
| 手电筒 | 通过接口远程开关闪光灯 |
| 相册 | 图片/视频的元数据分页查询（全量 / 按 `GENERATION_MODIFIED` 增量）、按需 SHA-256、原图下载、缩略图 |
| 能力发现 | `GET /v1/capabilities` 返回的 JSON **本身就是对接文档**：协议约定、鉴权规则、错误码目录、每个接口的参数与响应结构 |
| 鉴权 | 4 位数字 Token，错误尝试过多会被临时锁定 |
| 请求日志 | 最近 200 条请求记录，设置页可查看、清空 |
| 常驻服务 | 前台服务 + 通知，息屏/切后台仍可请求 |
| 设置页 | 改端口、开关相册能力、重置 Token、查看日志 |
| 首页 | 服务状态一目了然，访问地址与 Token 可一键复制 |
| 访问控制 | 仅局域网可达；所有接口都需要 Token |

## 使用

1. 在手机上安装并打开 PhoneDock。
2. 点 **启动服务**，屏幕上会显示访问地址（如 `http://192.168.1.215:8765`）和 4 位 Token。
3. 第一次使用相册功能前，点 **授予相册权限** 并允许。
4. 首次启动服务会请求通知权限，允许后会出现「PhoneDock 运行中」常驻通知。
5. 手机与电脑连同一个 Wi-Fi，在电脑上访问接口即可，例如：

```bash
curl -H "Authorization: Bearer 2179" http://192.168.1.215:8765/v1/device/info
```

相册的增量同步与按需校验（`kind` 必须明确指定 `image` 或 `video`）：

```bash
# 1. 取当前水位（每轮开始时记录，整轮成功结束后作为下一轮的 checkpoint）
curl -H "Authorization: Bearer 2179" http://192.168.1.215:8765/v1/album/version

# 2. 增量：用上一轮保存的 checkpoint 拉新增/修改（首次同步省略此参数，拉全量）
curl -H "Authorization: Bearer 2179" \
  "http://192.168.1.215:8765/v1/album/media?kind=image&sinceGenerationModified=1200&limit=100"

# 3. 只校验哈希，不传文件内容
curl -H "Authorization: Bearer 2179" \
  "http://192.168.1.215:8765/v1/album/media/1000111077/hash?kind=video"
```

服务在前台服务里常驻，切后台或息屏仍可访问；要停止请在 App 里点「停止服务」。

设置页可以改端口、关闭相册能力、重置 Token、查看最近的请求日志。

## 小米 / MIUI 用户注意

MIUI 的后台清理会在锁屏或划掉任务时把整个进程杀掉（日志里是 `am_kill ... SwipeUpClean`），
连前台服务和通知一起没了。建议做三件事：

1. 设置 → 应用设置 → 应用管理 → PhoneDock → **自启动**：允许
2. 同一页 → **省电策略**：无限制
3. 设置 → 省电与电池 → **锁屏后清理内存**：关闭（不同 MIUI 版本位置略有差异）

另外可以在最近任务里给 PhoneDock 加锁，避免误划。服务已被系统杀掉时，打开 App 重新点「启动服务」即可。

## 当前进度

- ✅ **M1 骨架**：设备信息、能力发现、鉴权与限流（真机验收通过）
- ✅ **M2 相册**：图片/视频元数据、原图、缩略图（真机验收通过）
- ✅ **M4 命令通道**：手电筒（待真机验收）
- ✅ **M5 运行时**：前台服务 + WifiLock、设置页、请求日志、自签 release APK（待真机验收）
- ✅ **M6 增量与哈希**：`GENERATION_MODIFIED` 水位、增量分页、按需 SHA-256（PC 端单测通过，待真机验收）
- ⏳ **M3 视频**：37.9 MB 视频已验证；≥100 MB + 息屏场景待验证

## 文档

- 技术方案与实现细节：[DEV.md](DEV.md)
- 开发环境与构建：[ENVIRONMENT.md](ENVIRONMENT.md)
- 验证与验收记录：[VERIFY.md](VERIFY.md)

## APP 图标

芯片图标 by Tailwind Labs on <a href="https://icon-icons.com/zh/authors/982-tailwind-labs">Icon-Icons.com</a>