# 第三方组件

[MIT](../LICENSE) 适用于本项目自有代码和文档。下列第三方组件保留各自的许可和版权。此处列出主要依赖及用途，完整版本以 [Android 构建文件](../android/app/build.gradle)、[Go 模块](../desktop/go.mod) 和 [go.sum](../desktop/go.sum) 为准。

| 组件 | 用于 | 许可 |
| --- | --- | --- |
| [Kotlin](https://github.com/JetBrains/kotlin)、[AndroidX](https://github.com/androidx/androidx) | Compose、Material 3、Activity、Lifecycle | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp) | HTTPS 上传、复核与手动更新 | Apache-2.0 |
| [ZXing](https://github.com/zxing/zxing)、[JourneyApps](https://github.com/journeyapps/zxing-android-embedded) | 扫码 | Apache-2.0 |
| [Wails](https://github.com/wailsapp/wails) | Windows 管理窗口 | MIT |
| [systray](https://github.com/getlantern/systray) | Windows 系统托盘 | Apache-2.0 |
| [go-qrcode](https://github.com/skip2/go-qrcode) | 配对二维码 | MIT |
| [winres](https://github.com/tc-hib/winres) | 构建程序图标资源 | [0BSD](https://github.com/tc-hib/winres/blob/v0.3.1/LICENSE) |
| [x/sys](https://pkg.go.dev/golang.org/x/sys/windows) | Windows 系统调用 | BSD-3-Clause |
| [Gradle Wrapper](https://github.com/gradle/gradle) | 获取并启动构建工具 | [Apache-2.0](gradle-license.txt) |

仓库包含 Gradle Wrapper 启动脚本和 JAR，另附 [Gradle NOTICE](gradle-notice.txt)。运行时需要系统提供的 Microsoft Edge WebView2。可选的界面冒烟测试在开发环境调用 Playwright 和 Chrome。

分发二进制包之前，请按实际打包版本核对直接及传递依赖，并附上所需版权声明、许可文本及适用的 NOTICE。
