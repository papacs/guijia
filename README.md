<p align="center"><img src="docs/banner.png" alt="归家 GuiJia · 把老照片送回家" width="100%"></p>

<p align="center">
  <strong>手机留近照，家里的电脑收原片。</strong><br>
  <sub>Automatic photo and video archiving from Android to Windows over your home network.</sub>
</p>
<p align="center">
  <a href="docs/testing.md"><img alt="Preview 0.2.3" src="https://img.shields.io/badge/Preview-0.2.3-16493F"></a>
  <img alt="Android 10 or newer" src="https://img.shields.io/badge/Android-10%2B-14675A">
  <img alt="Windows 10 or 11 x64" src="https://img.shields.io/badge/Windows-10%20%2F%2011%20x64-245A7B">
  <a href="LICENSE"><img alt="MIT License" src="https://img.shields.io/badge/license-MIT-F4BF72"></a>
</p>
<p align="center">
  <a href="QUICKSTART.md">使用指南</a> · <a href="#从源码构建">从源码构建</a> · <a href="docs/design.md">工作原理</a> · <a href="docs/testing.md">测试记录</a> · <a href="https://github.com/papacs/guijia/issues">反馈问题</a>
</p>

## 手机又满了，哪些照片可以放心挪走？

归家让你给相册定一个保留期。比如最近 30 天的照片留在手机，较早的照片和视频等家里电脑在线时再传过去。原件按设备、年月和类别存进普通文件夹，以后用资源管理器就能打开。

**不需要 NAS、云账号或订阅。** 安卓手机连上 Wi-Fi，Windows 电脑保持唤醒，归家就有机会在后台完成归档。每台手机自己选择允许访问的相册。

> [!IMPORTANT]
> **0.2.3 Preview · 当前提供源码，尚未发布正式签名安装包。** 默认只复制。要腾出手机空间，请先用可丢弃的样本测试，再考虑开启「校验后自动移除」。移除可能绕过回收站。重要照片至少再留一份独立副本。

![归家电脑接收端，使用模拟数据展示两位成员、归档量和磁盘空间](docs/desktop-preview.png)

## 三步配好一台手机

| | 操作 | 以后会发生什么 |
| --- | --- | --- |
| **01　选目录** | 电脑打开 `GuiJia.exe`，选本机归档盘 | 勾选登录时静默启动，关掉管理窗口也能接收 |
| **02　扫一次码** | 电脑点「添加家人手机」，手机安装 APK 后扫码 | 电脑可给成员改名、查看每台设备的归档记录 |
| **03　选相册和天数** | 在手机授权相机、截图或微信保存的公共目录，先点「立即归档」 | 后续由 Android 在 Wi-Fi 和电量条件允许时调度 |

第一台手机配好后，点「给家人安装」即可分享同一个 APK。每部手机单独扫码。换机时在原成员的「查看记录」里添加设备即可。

<details>
<summary><b>展开查看家庭成员和迁移记录</b></summary>

![成员名下多台手机与最近归档，演示数据](docs/family-preview.png)

电脑端「查看记录 → 迁移日志」可按手机和最近 7、30、62 天筛选。电脑实际新增量和手机报告的移除量分开显示。同一设备重复内容可以复用电脑里的原件，两个数字可能不同。

![按时间和手机筛选迁移日志，演示数据](docs/log-preview.png)

</details>

## 把「已传完」和「可以移除」分开

1. **先确认电脑在线。** 手机只扫描已授权文件夹的当前层，跳过隐藏项和不支持的文件。可以保留 7、15、30 或 90 天，也可设置剩余空间低于 20% 时才归档。
2. **中途出门也能接着传。** 文件按 4 MiB 分块，电脑保存已接收进度。下次连接时重新核对内容，按已有偏移续传。
3. **移除前再读一遍。** 开启自动移除后，手机重新检查原件和授权，电脑重新读取归档文件并核对 SHA-256。校验失败、文件变化或授权失效时保留原件。

手机之间没有互相浏览文件的接口。**能访问电脑归档目录的用户仍可查看原件。** 只在可信家庭网络放行归家，无需开放公网端口。详见[数据路径与安全边界](docs/design.md)。

## 昨晚没传，先看哪里？

| 现象 | 从这里查起 |
| --- | --- |
| 手机没有自动记录 | 打开「运行记录与排查」，查看系统是否登记任务、是否等待充电、是否有后台限制 |
| 手机提示未连接，电脑没有日志 | 点「检测电脑连接」。检查电脑睡眠、访客网络隔离和接收开关 |
| 已经连接却没传文件 | 看保留日期、低空间规则、文件夹授权，以及文件是否已核验 |
| 电脑有新文件，手机没腾出空间 | 检查自动移除开关、跳过原因和结束报告。默认只复制 |

电脑锁屏可以接收，睡眠、关机或退出托盘期间无法接收。手机请求的调度周期为 15 分钟，系统可能延后。归家不会为写日志或检查更新单独唤醒手机。

## 从源码构建

在 Windows x64 准备 PowerShell 7、Go 1.26.5、JDK 17、Android SDK Platform 35、Build Tools 35.0.0 和 WebView2。设置 `ANDROID_HOME`，将 Go 和 Java 加入 PATH。首次构建需要下载依赖。

```powershell
git clone https://github.com/papacs/guijia.git
Set-Location guijia
./scripts/build.ps1 -TestWebView
```

构建脚本会运行 Go 测试、Android 单元测试和 Lint，校验 APK 签名并生成 `dist/`。Gradle 8.9 Wrapper 已包含在仓库中，依赖缓存齐全后可追加 `-Offline`。

| 目录 | 内容 |
| --- | --- |
| [android](android) | Kotlin、Jetpack Compose、JobScheduler、SQLite 和系统文件夹授权 |
| [desktop](desktop) | Go 接收服务、Windows 托盘、按需启动的 Wails 管理窗口 |
| [scripts](scripts) | 构建、打包、模拟界面检查 |
| [docs](docs) | 设计说明、测试方法、发布清单 |

手机预览版包名为 `app.guijia.preview`。本机构建使用 Android 测试签名。保管好本机密钥，同一家庭使用同一构建来源。升级时把新版 APK 和 `GuiJia-update.json` 放在电脑接收程序旁，手机点「手机端更新」检查和下载，最后在系统中确认安装。详见[升级说明](QUICKSTART.md#手机如何升级)。

## 一起把它做得更省心

最有帮助的反馈是一次可复现的经历。比如某款手机锁屏后任务没有启动，或一段大视频在换 Wi-Fi 后无法续传。欢迎附上机型、系统版本和脱敏后的日志提示[提交 Issue](https://github.com/papacs/guijia/issues/new)。请勿上传真实照片、配对二维码、证书或配置文件。

如果归家让你少插了一次数据线，欢迎点一颗 **Star**，也欢迎把项目分享给家里负责清理相册的人。

[MIT License](LICENSE) · [第三方组件](docs/third-party.md) · [发布前检查](docs/release.md)
