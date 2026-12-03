# Y700 HUD Lockscreen PoC

[![Platform](https://img.shields.io/badge/Platform-Android%2016%20%2F%20arm64--v8a-3DDC84)](https://github.com/Yuka-Mio/y700-hud-lockscreen-poc)
[![Device](https://img.shields.io/badge/Tested%20on-Legion%20Y700%20Gen%204-1f6feb)](https://github.com/Yuka-Mio/y700-hud-lockscreen-poc)
[![AI-Assisted](https://img.shields.io/badge/AI--Assisted-Code-8A2BE2)](https://github.com/Yuka-Mio/y700-hud-lockscreen-poc)
[![Download APK](https://img.shields.io/badge/⬇%20Download-APK-2ea44f)](https://github.com/Yuka-Mio/y700-hud-lockscreen-poc/releases/latest)

> 🤖 **本仓库由 AI 辅助生成，由 Google Antigravity（谷歌反重力）制作。**
> Git 提交作者为本仓库维护者，AI 参与情况记录在每条提交信息的 `AI-Assisted: true` 与 `Assisted-by: Google Antigravity` 尾注中。

在 **联想拯救者 Y700 四代（Lenovo Legion Y700 Gen 4）** 上实现的《明日方舟：终末地》风格 3D 锁屏 HUD 概念验证工程：原生 Vulkan 渲染层（`libendfield_watch.so`）+ 系统悬浮窗 / 通知监听 / 天气 / 歌词等 Android 侧能力。

> ⚠️ **适配范围：仅在 Y700 四代（Snapdragon 8 Elite / Adreno 830 / Android 16 / 2560×1600 / 165 Hz）上验证，未适配其他设备。** 所有热区坐标、布局锚点与 DPI 假设均按该机型标定，换机型需自行重新测量。

---

## 下载 APK

| 项目 | 值 |
| :--- | :--- |
| 直链 | https://github.com/Yuka-Mio/y700-hud-lockscreen-poc/releases/latest/download/y700-hud-poc.apk |
| 版本 | `v1.0-poc`（`versionCode 1`） |
| 大小 | 5,406,978 字节（5.16 MB） |
| 签名 | 自动生成的 debug keystore（`androiddebugkey`），非正式发布签名 |
| 系统要求 | Android 13+（`minSdk 33`），arm64-v8a |

```bash
# 命令行安装
adb install -r y700-hud-poc.apk
```

安装后需手动授予「悬浮窗 / 通知使用权 / 无障碍 / 设备管理器」等权限，否则锁屏层不会生效。

---

## 目录结构

```text
y700-hud-lockscreen-poc/
├── app/src/main/
│   ├── AndroidManifest.xml             # 包名 com.y700.hudlock.poc，minSdk 33 / targetSdk 36
│   ├── java/com/y700/hudlock/poc/      # 19 个 Java 源文件
│   │   ├── HudLockActivity.java        # 锁屏主界面、触摸热区与交互分发
│   │   ├── NativeWatchSurfaceView.java # SurfaceView 承载 Vulkan 原生渲染
│   │   ├── NativeWatchDynamicWidgets.java # 动态贴图槽位内容绘制
│   │   ├── HudRightButtonsController.java # 右侧工业按键阵
│   │   ├── HudTopArcRenderer.java      # 顶部弧形栏
│   │   ├── HudNotificationListener.java# 通知轮播
│   │   ├── HudWeatherService.java      # 天气（Open-Meteo）
│   │   └── HudLyricsService.java       # 同步歌词（LRCLIB）
│   ├── assets/                         # HUD 网页层、图标、字体、场景贴图
│   └── res/                            # drawable / values / xml / raw
├── docs/
│   ├── PLAYER-HITBOX-FIX.md            # 播放器热区修复报告（含标定坐标与校验图）
│   └── images/                         # 热区校验截图
├── build_and_install.ps1               # 直接调用 aapt2 / d8 / zipalign / apksigner 的构建脚本
├── decode_watch_sprites.mjs            # 精灵图解码工具
├── decode_extra_sprites.mjs
└── rollback.ps1
```

> 本工程**不使用 Gradle**。构建脚本直接调用 Android SDK Build-Tools，因此没有 `build.gradle` / `gradlew`。

---

## 构建

### 环境要求

| 依赖 | 版本 / 路径 |
| :--- | :--- |
| Android SDK Build-Tools | `36.0.0`（默认路径 `C:\Android\Sdk\build-tools\36.0.0`） |
| Android Platform | `android-36`（`C:\Android\Sdk\platforms\android-36\android.jar`） |
| ADB | `C:\Android\Sdk\platform-tools\adb.exe` |

### 编译并安装

```powershell
# 编译 + 安装到已连接的设备
.\build_and_install.ps1

# 只编译，不安装
.\build_and_install.ps1 -BuildOnly
```

产物：`build/y700-hud-poc.apk`（使用 `build/debug.keystore` 自动生成的 debug 签名，不涉及任何私钥）。

签名密钥由脚本在 `build/` 下临时生成并复用于本机 `~/.android/debug.keystore`，**不会**进入版本库。

---

## 运行时权限

| 权限 | 用途 |
| :--- | :--- |
| `SYSTEM_ALERT_WINDOW` | 锁屏悬浮层 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | 常驻前台服务 |
| `ACCESS_NOTIFICATION_POLICY` / `POST_NOTIFICATIONS` | 通知轮播与免打扰联动 |
| `RECORD_AUDIO` | 麦克风音量驱动（音浪效果） |
| `WRITE_SETTINGS` | 亮度 / 音量调节 |
| `INTERNET` / `ACCESS_WIFI_STATE` | 天气与歌词接口 |
| `com.zui.weather.permission.READ_CONTENT_PROVIDER` | 联想系统天气数据源 |

---

## 变更记录

- **2026-12-03 · 播放器热区修复** —— 修正上一首 / 播放暂停 / 下一首三个按键的坐标右偏 `137 px` 导致的连锁误触发，并解除电源键重叠与双击歌词劫持。详见 [docs/PLAYER-HITBOX-FIX.md](docs/PLAYER-HITBOX-FIX.md)。

---

## 版权与免责声明

- 《明日方舟》《明日方舟：终末地》及其相关商标、角色、美术资产、语音与字体版权归 **鹰角网络（HYPERGRYPH）** 及其各自权利人所有。
- 本工程 `assets/` 与 `res/raw/` 中的部分贴图、语音与字体**来源于上述游戏资源**，其著作权归原权利人所有。本仓库收录这些文件**仅用于个人技术研究与学习交流**，**不构成任何形式的授权、许可或再分发许可**；请勿将本仓库中的素材用于商业用途或再次分发。
- 仓库中的 APK 由上述素材与本工程代码共同打包，同样受本条约束。
- 字体 `HarmonyOS_Sans` 版权归华为技术有限公司所有，遵循其公开授权条款使用。
- 本项目为非官方粉丝技术项目，与鹰角网络、联想均无关联，亦未获其授权或背书。
- 代码按 **MIT License** 提供，**不附带任何明示或暗示担保**；因使用本工程导致的设备异常、数据丢失或法律风险由使用者自行承担。

---

<div align="center">

**🤖 AI 辅助生成 · 由 Google Antigravity 制作**

</div>
