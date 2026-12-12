# XMPro Desktop（Windows 桌面版）

> **致谢与版权声明**
> 本桌面版基于原作者 **[angusdevgo/XMPro](https://github.com/angusdevgo/XMPro)** 构建，直接复用其 Android 端的纯 Kotlin 核心接口、签名协议与数据层代码（零修改 `android/` 目录，便于持续同步上游更新）。
>
> 同时感谢上游参考项目：
> - [angusdevgo/XMPro](https://github.com/angusdevgo/XMPro)（原项目）
> - [teikengstudio/XMPlus](https://github.com/teikengstudio/XMPlus)
> - [sld272/Ximalaya-Downloader-Next](https://github.com/sld272/Ximalaya-Downloader-Next)
>
> 本项目遵循原项目的 **[AGPL-3.0-or-later](../LICENSE)** 开源协议，仅供个人学习与自用。

## 特性

- **原生轻量架构**：本地 Kotlin/JVM 后端（仅监听 `127.0.0.1:18923`）+ 原生 Windows WebView2 壳程序（`xmpro-shell.exe`），关闭窗口自动最小化到系统托盘后台继续播放，进入托盘后自动切换低内存模式。
- **核心听书能力**：
  - 发现页（排行榜 / 推荐 / 各分类频道）、搜索（专辑 / 声音）
  - 专辑 100 集分段选集、待播队列、0.5×–3.0× 倍速、定时关闭、跳过片头片尾
  - 左侧导航直达 **发现 / 历史 / 搜索 / 书单（订阅、听更新、收藏、书签） / 账号与设置**
  - 从历史、搜索或书签起播时自动加载所属专辑上下文，切下一集顺播同专辑下一集
  - 云端与本地进度同步、听时余额查询与自动领取
- **账号与兼容**：
  - 支持从 Android 版 XMPro 导出的 Cookie 或完整备份 JSON 直接导入，支持多账号切换
  - 凭据使用 AES-256-GCM 加密保存在本机 `%LOCALAPPDATA%\XMProDesktop\`
- **快捷键**：
  - `Space`：播放 / 暂停
  - `←` / `→`：后退 / 前进 15 秒

## 构建环境

- Windows 10 / 11（64 位，系统自带 WebView2 Runtime 与 .NET Framework 4.x `csc.exe`）
- JDK 17（`JAVA_HOME` 指向 JDK 17，或安装 Eclipse Temurin JDK 17）

## 构建与运行

1. 在仓库根目录运行一键构建脚本：

   ```bat
   desktop\build-desktop.bat
   ```

   该脚本会先用仓库自带的 Gradle Wrapper 编译 `desktop` 后端，再编译原生 WebView2 托盘壳程序 `xmpro-shell.exe`（并嵌入 `xmpro.ico` 图标）。

2. 无黑框静默启动：

   双击 `desktop\launch-xmpro.vbs`（也可右键为其创建桌面快捷方式，图标选择 `desktop\xmpro.ico`）。

3. 登录账号：

   在 Android 版 XMPro 中导出 Cookie 或备份 JSON，在桌面端 **账号与设置** 中导入即可使用。
