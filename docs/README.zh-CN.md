# LocalSend Kotlin

[![GitHub 最新稳定版](https://img.shields.io/github/v/release/mouse233/localsend-kotlin?label=GitHub%20Release&logo=github)](https://github.com/mouse233/localsend-kotlin/releases/latest) [![F-Droid 版本](https://img.shields.io/f-droid/v/io.github.mouse233.localsendkotlin?label=F-Droid&logo=fdroid)](https://f-droid.org/packages/io.github.mouse233.localsendkotlin/) [![Apache 2.0 许可证](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](../LICENSE) ![Android 5.0 及以上（API 21+）](https://img.shields.io/badge/Android-5.0%2B%20(API%2021%2B)-3DDC84?logo=android&logoColor=white) ![Kotlin 2.2.10](https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?logo=kotlin&logoColor=white)

[English](../README.md) | [简体中文](README.zh-CN.md)

一个使用 Kotlin 编写的非官方 Android LocalSend 客户端。本项目与原版 LocalSend 项目没有隶属、赞助或官方授权关系，目标是与原版客户端互操作，并支持在局域网内安全地发送和接收文件。

> 应用版本：**v1.0.3** · [下载正式版和测试版](https://github.com/mouse233/localsend-kotlin/releases)
>
> 基本功能已经可以使用，但跨 Android 版本、不同厂商后台策略和长时间传输仍需要更多实机验证。

<a href="https://github.com/mouse233/localsend-kotlin/releases/latest"><img src="https://raw.githubusercontent.com/rubenpgrady/get-it-on-github/main/get-it-on-github.png" alt="Get it on GitHub" height="60"></a>&nbsp;&nbsp;<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.mouse233.localsendkotlin%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fmouse233%2Flocalsend-kotlin%22%2C%22author%22%3A%22mouse233%22%2C%22name%22%3A%22LocalSend%20Kotlin%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%2C%5C%22versionDetection%5C%22%3Atrue%7D%22%7D"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="60"></a>&nbsp;&nbsp;<a href="https://f-droid.org/packages/io.github.mouse233.localsendkotlin/"><img src="https://f-droid.org/badge/get-it-on.png" alt="通过 F-Droid 获取" height="60"></a>

## 已实现功能

- **设备发现**：LocalSend v2 UDP 多播、可选网络接口、IPv4 扫描回退与 `/info` 设备信息接口。
- **文件与内容传输**：支持收发文件、文件夹、媒体、文本和剪贴板；支持单/多接收者发送与设备行实时进度、传输中心操作（打开、在文件夹中显示、分享、加入队列、取消、重试）以及接收历史记录。
- **传输安全**：HTTPS 与证书指纹校验、可选接收 PIN 保护以及 SHA-256 校验和。
- **系统集成**：前台服务后台传输（支持锁屏与屏幕常亮）、快捷设置磁贴（Android 7.0+）及系统分享接收入口。
- **界面与设置**：简体中文和英文界面与更新日志、主题色、深色模式、收藏设备及接收/传输设置。

## 未实现功能

- 通过浏览器链接接收文件。
- 多线程传输。
- 大文件性能优化。
- 实验性 Android 4.x 支持。

## 技术栈

- **构建**使用 Gradle 9.9.3（Kotlin DSL）和 Android Gradle Plugin 9.5.3（内置 Kotlin 2.2.10）。
- **界面**使用 Android Activity、原生 View、XML 布局、AndroidX Core KTX 1.17.0 和 RecyclerView 1.4.0。应用内的 Markdown 更新日志由 Markwon 4.6.2 渲染。
- **网络**使用 OkHttp 5.5.1 发起 HTTP/HTTPS 请求并流式上传，使用 NanoHTTPD 2.3.1 提供内嵌服务。
- **协议与 TLS** 使用 kotlinx.serialization 编解码 JSON，使用 Bouncy Castle 1.70 生成设备证书。
- **存储**使用 Android 存储访问框架选择文件和目录，在 Android 10 及以上通过 MediaStore 保存到公共下载目录。
- **测试**使用 JUnit 4 运行本地单元测试，使用 AndroidX Test 和 Espresso 运行设备端测试。

版本与配置见 [Gradle Wrapper](../gradle/wrapper/gradle-wrapper.properties)、[版本目录](../gradle/libs.versions.toml)和[应用构建脚本](../app/build.gradle.kts)。

## 兼容性

| 项目 | 当前设置 |
| --- | --- |
| 最低 Android 版本 | Android 5.0（API 21） |
| 编译 SDK | Android 17（API 37.0） |
| 目标 SDK | Android 16（API 36） |
| JVM 目标 | Java 8 字节码 |
| 默认端口 | TCP/UDP `53317` |
| 协议 | LocalSend v2；对外声明的协议版本为 `2.0` |

系统快捷设置磁贴支持 Android 7.0（API 24）及以上版本。Android 5.0–6.0（API 21–23）仍可正常使用应用，只是这些系统没有提供快捷设置磁贴 API。

两台设备需要连接到同一个局域网。部分路由器、访客网络、AP 隔离或厂商防火墙可能会阻止多播或设备之间的 TCP 连接。

## 构建项目

要求：

- Android Studio（建议使用较新的稳定版本）
- Android SDK Platform 37.0（`platforms;android-37.0`）
- JDK 17（与 CI 一致）

在项目根目录执行：

```bash
./gradlew assembleDebug
```

提交修改前建议运行完整验证：

```bash
./gradlew lintDebug test assembleDebug
```

在 Windows PowerShell 中，将 `./gradlew` 换成 `./gradlew.bat`。

向 `main` 推送或提交目标为 `main` 的 PR 时，`Android CI` 会运行 lint、单元测试和调试构建。手动触发 `API 21 Compatibility` 可在 Android 5.0 模拟器上运行设备端测试。

生成的调试 APK 位于：

```text
app/build/outputs/apk/debug/app-debug.apk
```

调试版在桌面上显示为 `lkdebug`，应用 ID 带 `.debug` 后缀，可与正式版同时安装，设置和数据互不影响。

也可以直接使用 Android Studio 打开项目并运行 `app` 配置。

## 使用方法

1. 在一台设备上打开 LocalSend Kotlin，在另一台设备上打开兼容的 LocalSend 客户端。
2. 确认两台设备连接到同一个 Wi-Fi/局域网，并允许应用访问网络。
3. 点击「+」，在「文件」中选择要加入发送队列的文件。
4. 在“附近设备”中点击目标设备，或点击收藏按钮旁的「发送模式」切换为「多个接收者」将同一队列并发发送给多台设备（也可以点击“手动发送”并输入目标 `IP:端口`）。
5. 如果接收端弹出提示，在接收端确认传输。
6. 可直接在设备卡片上查看实时状态与发送进度条，或在「查看传输」中查看明细、取消传输、重试、打开、在文件夹中显示、分享或重新加入发送队列。启用历史记录后，可在「历史」中查看已接收的文件。

点击“查看传输”可打开传输中心。收发会话统一按发起时间排序，默认最新在前。可以在传输中心或设置中更改顺序。默认仅在传输服务运行期间保留记录。若要在重启应用后查看此后结束的会话，可在设置的「保留传输中心会话」中选择从结束时起保留 1 小时、1 天、7 天、30 天或永久。选回「仅本次运行」会清除已保存的会话。在已结束会话的菜单中选择「移除此会话」会移除该会话的全部文件条目。「清空已结束会话」会移除所有已成功、已失败和已取消的会话。两项操作都会保留正在传输和排队的会话、「历史」中的接收记录及已接收的文件。在「历史」中删除单条或清空记录也会保留传输中心的会话。重新打开应用后，文件操作仍需要原文件可访问。启用接收历史记录后，可在“历史”中打开文件的更多操作菜单来分享。接收时，文件长度不符或未通过已开启的校验和验证，传输中心会将该文件标记为失败。

在「设置 → 接收」中，开启「自动保存」后，也会自动保存来自收藏设备的文件，因此「自动保存收藏设备文件」会置灰。关闭「自动保存」后，只要加密已开启，就可以继续操作收藏设备的开关，原来的开关状态会保留。

可用网络发生变化时（例如连接 Wi-Fi 或切换到其他网络后），设备发现会改为监听当前的接口，绑定地址也随之更新。正在接收的文件不会被中断：会等该文件接收结束后再重新绑定。

点击主页的“刷新”后，应用会先检查网络，再清空设备列表并重新发送多播公告。如果需要重新绑定，新监听器会在启动时发送公告。正在接收文件时，刷新会等到接收结束后执行。

## 文件保存和权限

- Android 10（API 29）及以上默认通过 MediaStore 保存到 `Download/LocalSend Kotlin`，无需申请旧版存储权限。
- Android 5.0 至 Android 9（API 21–28）需授予 `WRITE_EXTERNAL_STORAGE` 权限，才能保存到默认的公共 `Download/LocalSend Kotlin` 目录。
- 可以在设置中通过系统目录选择器更改接收目录。
- 文件管理器支持时，传输中心的「在文件夹中显示」会打开文件所在的目录。如果打开失败且能确定目录路径，LocalSend Kotlin 会复制该路径。

## 协议与安全说明

项目实现了 LocalSend v2 的设备信息、设备注册、准备上传、文件上传和取消接口。HTTPS 使用本地生成的设备证书，并对主动连接的设备固定校验证书指纹；服务端也会在 LocalSend 协议层校验客户端指纹。因此应用不依赖公共 CA 证书，也不应把局域网 HTTPS 地址当作普通公网 HTTPS 服务使用。

`GET /api/localsend/v2/info` 返回 `alias`、协议 `version`、可选的 `deviceModel` 和 `deviceType`、`fingerprint` 以及 `download`（目前为 `false`，因为尚未实现浏览器下载 API）。此只读查询无需接收 PIN，也不会注册调用方。接口使用设置中的 HTTP/HTTPS 端口；HTTPS 仍要求调用方提供客户端证书。HTTPS 模式的指纹为服务端证书的 SHA-256 哈希，HTTP 模式则使用已保存的随机设备标识。校验可信 HTTPS 设备时，客户端应将实际 TLS 证书指纹与已保存的指纹进行比较。

下方 v2.2 规范作为实现参考。客户端已实现 v2 的主要发现和上传流程，尚未验证所有协议要求的完整符合性。浏览器下载 API 尚未实现，对外声明为 `download: false`。应用版本（`1.0.3`）与对外声明的协议版本（`2.0`）是两个独立的值。

- [LocalSend v2.2 协议参考](LocalSend-Protocol-v2.2.md)
- [项目早期设计说明](LocalSend-Kotlin-PROJECT.md)

## 许可证

LocalSend Kotlin 使用 [Apache License 2.0](../LICENSE) 发布。第三方依赖仍遵循各自的许可证，概要说明见 [NOTICE](../NOTICE)。

## 当前限制

- 当前主要验证环境为 Android 16–17 实机；旧版 Android 和更多厂商 ROM 仍需要进一步测试。
- 当前不支持 Android 4.4（API 19）。未来可以将其作为实验性目标，但由于旧系统在 TLS、证书、存储和网络兼容性方面存在更大风险，目前仍将 API 21 作为最低版本。
- 正常切到后台或锁屏时，前台服务会继续传输；从最近任务中划掉应用会按设计停止服务和当前传输。
- 尚未实现断点续传。
- 如果网络启用了 AP 隔离、组播过滤或设备间客户端隔离，可能需要切换到允许设备互访的网络。

## 问题反馈

欢迎在实际设备上测试并反馈问题。请提供 Android 版本、设备型号、双方客户端版本和复现步骤。

## Contributors 鸣谢列表

- [@FXDaily](https://github.com/FXDaily) 将对端证书指纹的读取移到 TLS 握手完成后，修复了 Android 5.1 上的文件接收问题。 [PR #1](https://github.com/mouse233/localsend-kotlin/pull/1)
- [@jpantonow](https://github.com/jpantonow) 更新了 TLS 私钥和证书链在 PKCS#12 密钥库中的保存方式。 [PR #58](https://github.com/mouse233/localsend-kotlin/pull/58)
- [@mmmoutong](https://github.com/mmmoutong) 修复了在自定义接收目录中取消传输时的崩溃，并为收到的 LocalSend 请求和组播公告增加了字段校验。 [PR #60](https://github.com/mouse233/localsend-kotlin/pull/60)

感谢 [LocalSend 原项目](https://github.com/localsend/localsend) 提供协议和设备验证图标。更多贡献记录见 [GitHub 贡献者列表](https://github.com/mouse233/localsend-kotlin/graphs/contributors)。
