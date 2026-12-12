> [!NOTE]
> 本仓库派生自原作者 **[angusdevgo/XMPro](https://github.com/angusdevgo/XMPro)**，在保持 `android/` 原版代码零修改的前提下新增了 **Windows 桌面版**，详见 [desktop/README.md](desktop/README.md)。

<div align="center">
  <img width="140" height="140" src="assets/branding/xmpro.png" alt="XMPro">
  <h1>XMPro</h1>
  <p>喜马拉雅第三方 Android 收听客户端 · Kotlin + Jetpack Compose</p>

  [![Android CI](https://github.com/angusdevgo/XMPro/actions/workflows/android.yml/badge.svg)](https://github.com/angusdevgo/XMPro/actions/workflows/android.yml)
  [![GitHub release](https://img.shields.io/github/release/angusdevgo/XMPro)](https://github.com/angusdevgo/XMPro/releases/latest)
  [![GitHub downloads](https://img.shields.io/github/downloads/angusdevgo/XMPro/total)](https://github.com/angusdevgo/XMPro/releases)
  [![License](https://img.shields.io/badge/license-AGPL--3.0--or--later-blue)](LICENSE)
</div>

<br/>

## 项目说明

XMPro 是基于喜马拉雅极速版内容接口的第三方 Android 客户端，使用 Kotlin 与 Jetpack Compose 实现，界面遵循 Material 3 设计规范。

项目仅面向 Android 平台，仅构建 `arm64-v8a` 单一 ABI。

## 功能

**播放**

| 能力 | 说明 |
| :--- | :--- |
| 选集区间 | 长篇专辑按每 100 集分段，定位到任意区段；播放队列限定在该段内，切集不会越界 |
| 待播队列 | 播放页可展开队列并切换曲目，队列同样支持分段筛选 |
| 后台播放 | 由 Media3 `MediaSessionService` 承载，通知栏与锁屏显示标题、作者、封面与进度，支持上一集下一集 |
| 跳过头尾 | 智能模式基于音频静音检测跳过首尾空白；手动模式按全集比例设置裁剪点，适配不同时长节目 |
| 倍速与定时 | 播放倍速 0.5×–3.0× 可调，选择会记住；定时关闭到点暂停 |
| 音质 | 默认自动选择最高可用档位，也可手动锁定 |
| 评论 | 播放页可查看当前声音的评论，滚到底自动加载下一页 |

**内容**

| 能力 | 说明 |
| :--- | :--- |
| 书单分类 | 听更新、订阅、历史、收藏四类列表独立维护 |
| 书签 | 在任意播放位置记录，可从记录处继续播放 |
| 主播主页 | 由关注或粉丝列表进入，展示该主播的专辑列表 |
| 进度同步 | 播放进度定期写入云端历史，本地与云端取较新者作为续播位置 |

**听时**

| 能力 | 说明 |
| :--- | :--- |
| 余额查询 | 显示当前设备可用听时；该额度按设备计算，不随账号变化 |
| 福利任务 | 展示各档位时长与最近到账时间，可查看接口返回的完整字段 |
| 自动领取 | 余额低于阈值时自动补充；失败时展示服务端返回的原因 |

**账号与外观**

| 能力 | 说明 |
| :--- | :--- |
| 多账号 | 账号卡或列表点击即切换，无需重新登录；非当前账号仅提供切换入口 |
| 凭据迁移 | 导出已登录账号的 Cookie，可在其他设备导入登录 |
| 频道管理 | 首页频道支持排序、隐藏与恢复默认 |
| 外观 | Android 12+ 动态取色，内置 7 套预设主题；支持深色与 OLED 纯黑 |
| 备份恢复 | 导出配置与书单，导入即恢复，可选择是否包含登录信息 |

## 相对 XMPlus 的取舍

XMPlus 为 Flutter 跨平台实现，覆盖 Windows 与 Android。本项目只面向 Android，实现语言与部分功能范围随之调整。

| 类别 | 内容 |
| :--- | :--- |
| 新增 | 选集区间按 100 集分段并以网格呈现；待播队列支持同一套区间；应用内更新带 SHA-256 校验；账号免重登切换；Cookie 导出用于跨设备登录；福利任务与听时接口诊断面板 |
| 优化 | 跳过头尾增加静音检测的智能模式，手动模式改按比例设置；播放请求加入序号校验，丢弃过期响应；历史与搜索结果播放改为加载所属专辑队列；时间戳统一按服务端时间校正；领取与请求失败直接展示服务端原因 |
| 修复 | 深色模式切换即时生效；片头跳过在起播时生效；已登录状态下可新增手机号账号；听时较高时切专辑被拒（ret=4）；操作按钮不再被压缩换行 |
| 去除 | 下载与离线收听；FFmpeg / FFprobe 原生媒体工具链与转码；Windows 桌面端；多 ABI 构建，仅保留 `arm64-v8a` |

## 技术栈

| 项目 | 版本 / 说明 |
| :--- | :--- |
| 语言 | Kotlin 2.0.20 |
| UI | Jetpack Compose，Material 3 |
| 播放 | AndroidX Media3（ExoPlayer + MediaSessionService） |
| 构建 | Gradle 8.9、AGP 8.7.3 |
| SDK | `compileSdk` 35、`minSdk` 24（Android 7.0） |
| ABI | `arm64-v8a` |

源码组织：

```
api/       接口封装、签名与协议解析
data/      持久化、多账号与听时账本
model/     数据模型
player/    播放控制与音频处理
ui/        Compose 界面与视图模型
updater/   版本检查、下载与校验
```

## 安装

从 [Releases](https://github.com/angusdevgo/XMPro/releases) 下载：

```
XMPro-<版本>-android-arm64-v8a.apk
SHA256SUMS
```

设备需为 `arm64-v8a` 架构、Android 7.0 及以上。应用内检查更新会下载安装包并与 `SHA256SUMS` 比对，校验通过后交由系统安装器处理。

## 构建

```sh
./android/gradlew -p android :app:assembleDebug
./android/gradlew -p android :app:testDebugUnitTest
```

`debug` 与 `release` 用**同一个 applicationId、同一把签名**，所以任何一个包都能直接覆盖安装到已有的旧版本上，数据、登录态、`state.json` 全部保留；不存在「debug 包是另一个 App」的情况。

签名材料不入库，二选一提供：

- 环境变量（CI 用这套，也适合临时覆盖）：

  ```sh
  export ANDROID_KEYSTORE_PATH=/path/to/release.jks
  export ANDROID_KEYSTORE_PASSWORD=...
  export ANDROID_KEY_ALIAS=...
  export ANDROID_KEY_PASSWORD=...
  ```

- `android/keystore.properties`（本机长期使用，已在 `.gitignore`）：键名与上面四个环境变量一致。

缺签名时 `assembleDebug` / `assembleRelease` / `bundle*` / `install*` **直接构建失败**并提示缺哪一项 —— 有意为之，避免产出一个盖错章、装不上去的包。跑单测（`testDebugUnitTest`）不需要签名。

校验两个包确实同源：

```sh
apksigner verify --print-certs android/app/build/outputs/apk/debug/app-debug.apk   | grep SHA-256
apksigner verify --print-certs android/app/build/outputs/apk/release/app-release.apk | grep SHA-256
```

推送 `v*` 标签会触发 CI：使用仓库 secrets 签名，校验签名、包名与版本号，随后将安装包与校验文件上传至 Releases。

### 构建环境

| 项目 | 要求 |
| :--- | :--- |
| JDK | 17（`JAVA_HOME` 指向它，`compileOptions` 为 17） |
| Android SDK | Platform 35、Build-Tools 35（`ANDROID_HOME` 或 `local.properties` 里的 `sdk.dir`） |
| Gradle | 用仓库自带的 wrapper，不需要单独安装 |
| ABI | 只打包 `arm64-v8a`，x86 / armeabi-v7a 设备装不上 |

产物位置：

```
android/app/build/outputs/apk/debug/app-debug.apk
android/app/build/outputs/apk/release/app-release.apk
```

`assembleRelease` 未提供签名参数时会产出未签名包，装上会报签名校验失败，先按上面的环境变量注入签名再打包。改完代码 Gradle 报 `UP-TO-DATE` 却没更新安装包时，`touch` 一下目标源文件再编。

## 调试

### MuMu 模拟器

MuMu 装好后管理程序在安装目录的 `nx_main/`，下文以 `D:\Data\MuMuPlayer\nx_main\MuMuManager.exe` 为例（记作 `MM`）。实例 0 就是「MuMu安卓设备」。

```sh
MM="D:/Data/MuMuPlayer/nx_main/MuMuManager.exe"

# 1. 启动实例（命令秒回，系统起来还要 30~60 秒）
"$MM" control -v 0 launch

# 2. 等到真的开机完成，看到 "is_android_started": true 再往下走
"$MM" info -v 0 | grep is_android_started

# 3. 取模拟器 IP —— 桥接模式下每次启动都可能变，必须现查
"$MM" sh -v 0 "ip -4 addr show | grep inet"
#     inet 192.168.1.70/24 ... wlan0

# 4. 宿主机连上去（adbd 在 5555 监听；16384 / 7555 是旧版本端口，连不上）
adb connect 192.168.1.70:5555

# 5. 装包并拉起
adb -s 192.168.1.70:5555 install -r android/app/build/outputs/apk/debug/app-debug.apk
adb -s 192.168.1.70:5555 shell am start -n teikengstudio.xmpro/teikengstudio.xmpro.MainActivity
```

- `"$MM" adb -v 0 -c connect` 常报 `vm not ready, can not connect adb`，即使实例已经开机也一样；不要在这个命令上耗时间，直接走上面的 IP 直连。
- MuMu 的系统是 `x86_64,arm64-v8a,x86`，自带 ARM 转译，所以只打 `arm64-v8a` 的 APK 能正常装、正常跑。别的模拟器若没有 ARM 支持会报 `INSTALL_FAILED_NO_MATCHING_ABIS`。
- 关掉模拟器 Wi-Fi 会切断桥接，`adb` 立刻掉线且重启后端口不再监听；测断网请改用 `"$MM" sh -v 0 "<命令>"` 旁路执行。
- 不需要 adb 的场合可以一直用 `"$MM" sh -v 0 "<shell 命令>"`，它在实例内部直接跑 shell。
- 用完关机：`"$MM" control -v 0 shutdown`。

### 安装到手机

```sh
adb devices                              # 确认设备号
adb -s <设备号> install -r android/app/build/outputs/apk/release/app-release.apk
```

- `install -r` 覆盖安装保留数据；加 `-k` 卸载时保留数据（一般用不上）。
- **锁屏 / 息屏时 `adb install` 会无限挂住、一句输出都没有**：ColorOS 不在锁屏弹安装确认窗，安装会话就这么等着。先解锁再装；不想解锁时走推送 + 提权安装，几百毫秒返回结果：

  ```sh
  MSYS_NO_PATHCONV=1 adb push <apk> /data/local/tmp/x.apk
  adb shell su -c "pm install -r -t /data/local/tmp/x.apk"
  ```

  没 root 就只能解锁后在弹窗上点确认。判断是不是卡在这里：`adb shell dumpsys power | grep mWakefulness`，输出 `Dozing` 即锁屏。
- `adb install --no-streaming` 能避免 USB 流通道僵住，但绕不过确认窗。
- Git Bash / MSYS 会把 `/data/local/tmp` 改写成 `D:/Tool/Git/data/local/tmp`，远程路径前记得加 `MSYS_NO_PATHCONV=1`。
- 本地包与 CI 产物同签名同包名，直接 `install -r` 覆盖即可，不用先卸载。只有历史遗留的 `teikengstudio.xmpro.debug` 包（旧版 debug 后缀）需要手动 `adb uninstall teikengstudio.xmpro.debug`。
- 无线调试：手机开启「无线调试」后 `adb pair <ip>:<配对端口>`，再 `adb connect <ip>:<调试端口>`。

### 常用调试命令

```sh
adb logcat -c                                       # 清日志
adb logcat -s XMProQueue:V                          # 只看某个 tag
adb exec-out screencap -p > shot.png                # 截图到本地
adb shell dumpsys media_session                     # 看播放状态与媒体按键
```

运行期数据落在 `Android/data/teikengstudio.xmpro/files/xmpro/`（`state.json` 存状态、播放会话与队列，音频在 `xmpro/audio`），`adb shell cat` 只读不改即可查看。

## 许可

[AGPL-3.0-or-later](LICENSE)

- [teikengstudio/XMPlus](https://github.com/teikengstudio/XMPlus)：功能与实现参考。
- [sld272/Ximalaya-Downloader-Next](https://github.com/sld272/Ximalaya-Downloader-Next)：登录与签名算法参考。
- 感谢 [LINUX DO](https://linux.do/) 社区提供的技术交流环境。

本项目与喜马拉雅官方无关，仅供个人学习与自用，请使用自有账号并遵守服务条款。
