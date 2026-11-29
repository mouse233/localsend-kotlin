# Changelog

## [v1.0.0] - 2026-11-29

The first stable release of LocalSend Kotlin.

### Changed

- Target Android 16 (API 36) with Android 5.0 (API 21) as the minimum supported version.
- Store newly generated TLS private keys and certificates as password-protected PKCS#12 entries.
- Run Android 5.0 compatibility tests with hardware acceleration and save test screenshots to internal storage when external storage is unavailable.

### Fixed

- Clean up partial files in custom receive folders without crashing when a transfer is cancelled or its checksum fails.
- Reject registration and upload requests with missing required fields, and ignore incomplete multicast announcements so device discovery keeps working.

## 中文说明

### v1.0.0（2026-11-29）

LocalSend Kotlin 的首个正式版。

#### 调整

- 目标 SDK 升至 Android 16（API 36），最低支持 Android 5.0（API 21）。
- 新生成的 TLS 私钥和证书以受密码保护的 PKCS#12 条目保存。
- Android 5.0 兼容性测试启用硬件加速。外部存储不可用时，测试截图改存应用内部目录。

#### 修复

- 修复在自定义接收目录中清理未完成文件时可能崩溃的问题，覆盖取消传输和校验失败的情况。
- 拒绝缺少必填字段的注册和上传请求，并忽略字段不完整的组播公告，避免设备发现停止刷新。

## [v0.8.0-alpha] - 2026-10-15

### Added

- Added the read-only LocalSend v2 `GET /api/localsend/v2/info` endpoint, including the device identity, fingerprint, and download capability (issue #54).

### Changed

- Made English the fallback for unsupported system languages while retaining Simplified Chinese and English language selection.
- Kept automatic AndroidX Core updates within the Android 5.0 (API 21) compatibility constraints.
- Clarified the advertised protocol version and the limits of protocol conformance in the documentation.

### Fixed

- Localized transfer progress, notifications, discovery errors, history placeholders, and verification icon accessibility descriptions.
- Kept dialog action buttons in the selected app language, independently of the system or device manufacturer's language.

## 中文说明

### v0.8.0-alpha（2026-10-15）

#### 新增

- 新增只读的 LocalSend v2 `GET /api/localsend/v2/info` 接口，返回设备身份、指纹和下载能力（issue #54）。

#### 调整

- 不支持的系统语言改为回退到英文，同时保留简体中文和 English 语言选项。
- 限制 AndroidX Core 的自动更新范围，保持 Android 5.0（API 21）兼容要求。
- 在文档中明确对外声明的协议版本和协议符合性的验证范围。

#### 修复

- 补全传输进度、通知、设备发现错误、历史记录占位文本和验证图标无障碍描述的中英文文案。
- 对话框操作按钮遵循应用所选语言，不再受系统或设备厂商语言影响。

## [v0.7.9-alpha] - 2026-09-06

### Fixed

- Preserved completed, failed, and cancelled outgoing transfer states when a later transfer finishes.

## 中文说明

### v0.7.9-alpha（2026-09-06）

#### 修复

- 修复后续发送完成时错误覆盖之前已完成、失败或取消的发送记录状态。

## [v0.7.8-alpha] - 2026-09-05

### Added

- Added a Favorites entry point with manual device creation.
- Added direct probing of saved favorite endpoints before regular network discovery.

### Fixed

- Preserved saved favorite addresses and ports while matching devices by certificate fingerprint.

## 中文说明

### v0.7.8-alpha（2026-09-05）

#### 新增

- 新增收藏设备入口，支持手动添加设备。
- 常规网络发现前优先直接探测已保存的收藏地址。

#### 修复

- 收藏设备改为通过证书指纹匹配，并保持已保存的地址和端口不被发现结果覆盖。

## [v0.7.7-alpha] - 2026-09-04

### Fixed

- Made the Send text prompt readable in dark mode.
- Replaced the default launcher icon with a unique adaptive icon that respects launcher masks.
- Replaced the Android 5.0–6.0 notification icon with a monochrome transfer glyph.

## 中文说明

### v0.7.7-alpha（2026-09-04）

#### 修复

- 修复深色模式下“发送文本”提示文字的可读性。
- 替换默认应用图标为原创自适应图标，并适配不同启动器的遮罩形状。
- Android 5.0–6.0 的通知图标改为单色传输符号。

## [v0.7.6-alpha] - 2026-08-29

### Added

- Added an Android Quick Settings tile named LocalSend Kotlin that toggles the background transfer service (PR #39).
- Registered LocalSend Kotlin as an Android system share target for single files, multiple files, and text content.

### Fixed

- Replaced deprecated foreground-service stop calls with the modern API on Android 7.0 and later while retaining the Android 5.0–6.0 compatibility path.

## 中文说明

### v0.7.6-alpha（2026-08-29）

#### 新增

- 新增名为 LocalSend Kotlin 的 Android 系统快捷设置磁贴，可切换后台传输服务（PR #39）。
- 注册为 Android 系统分享入口，支持分享单个文件、多个文件和文本内容。

#### 修复

- Android 7.0 及以上改用新版前台服务停止 API，同时保留 Android 5.0–6.0 的兼容分支。

## [v0.7.5-alpha] - 2026-08-28

### Added

- Added a dedicated Transfer Center for active sending and receiving sessions.
- Added a bottom-sheet queue for files selected before choosing a target device.

### Changed

- Moved transfer activity and history details out of the home screen so it focuses on device information and nearby devices.
- Added preparation and checksum progress for outgoing transfers, with cancellation available before and during sending.
- Kept cancelled and failed states visible in both session summaries and individual file entries.
- Stabilized language selection across English, Simplified Chinese, System Default, and application restarts.
- Allowed long English settings titles and descriptions to wrap instead of being clipped.

## 中文说明

### v0.7.5-alpha（2026-08-28）

#### 新增

- 新增独立的传输中心，用于查看正在发送和接收的会话。
- 新增文件选择后的底部队列面板，可在选择目标设备前管理文件。

#### 调整

- 将传输状态和历史详情从主页移出，使主页专注于设备信息和附近设备。
- 新增发送端准备阶段和校验和计算进度，并支持在发送前和发送过程中取消。
- 失败和取消状态会保留在会话摘要及具体文件条目中。
- 稳定 English、简体中文、系统默认三种语言选项在切换和重启后的显示状态。
- 英文设置项标题和描述过长时会自动换行，不再被截断。

## [v0.7.4-alpha] - 2026-08-27

### Changed

- Excluded embedded dependency metadata from release APKs so F-Droid can verify developer-signed reproducible builds.

## 中文说明

### v0.7.4-alpha（2026-08-27）

#### 调整

- 移除 release APK 中嵌入的依赖元数据，以便 F-Droid 验证开发者签名的可复现构建。

## [v0.7.3-alpha] - 2026-08-27

### Fixed

- Fixed light-theme navigation bars on Android 7.1 and lower by using a dark navigation background so the system's white navigation buttons remain readable.

## 中文说明

### v0.7.3-alpha（2026-08-27）

#### 修复

- 修复 Android 7.1 及更低版本浅色主题下导航栏背景过亮的问题，改用深色导航栏背景以确保系统白色导航按钮清晰可见。

## [v0.7.2-alpha] - 2026-08-27

### Added

- Added favorite devices matched by TLS certificate fingerprint, with trusted-device indicators in the nearby-device list.
- Added a Favorites shortcut, editable favorite name/address/port fields, and favorite deletion with confirmation.
- Added optional automatic saving of files received from favorite devices.
- Added device-type icons for mobile, desktop, web, headless, and server devices.

### Changed

- Replaced nearby-device text actions with compact themed icon actions for refresh, manual send, and Favorites.
- Refined favorite and device dialogs with wider content, balanced margins, compact list spacing, and consistent themed controls.

## 中文说明

### v0.7.2-alpha（2026-08-27）

#### 新增

- 新增按 TLS 证书指纹识别的收藏设备，并在附近设备列表显示受信任标识。
- 新增收藏夹快捷入口，支持编辑收藏设备名称、地址、端口，以及带确认的删除操作。
- 新增自动保存来自收藏设备的文件选项。
- 新增移动设备、桌面设备、Web、无界面程序和服务器设备图标。

#### 调整

- 将附近设备的文字操作改为紧凑的主题色图标操作，包括刷新、手动发送和收藏夹。
- 优化收藏夹和设备对话框，统一加宽内容区域、左右边距、列表间距和主题控件样式。

## [v0.7.1-alpha] - 2026-08-26

### Added

- Added preset theme colors and dark mode with system, enabled, and disabled options.
- Added an optional keep-screen-awake mode during active transfers.

### Changed

- Refined settings lists with adaptive two- and three-line rows, consistent alignment, spacing, and themed switches.
- Applied the selected theme color consistently to controls, dialogs, and system bars.

### Fixed

- Fixed verification icons using an unreadable day-mode color in dark mode.
- Fixed dialogs appearing too close to the screen edges by applying Material Design spacing constraints.

## 中文说明

### v0.7.1-alpha（2026-08-26）

#### 新增

- 新增预设主题色，并支持跟随系统、启用、禁用三种深色模式。
- 新增传输期间保持屏幕唤醒的可选设置。

#### 调整

- 按自适应两行/三行列表规范优化设置页，统一条目对齐、间距和开关样式。
- 将所选主题色统一应用到控件、对话框和系统栏。

#### 修复

- 修复深色模式下验证界面的图标使用日间颜色而难以辨认的问题。
- 修复对话框贴近屏幕边缘的问题，应用 Material Design 间距规范。

## [v0.7.0-alpha] - 2026-08-26

### Added

- Added a Material Design 1 floating content action menu for sending files, folders, media, text, and clipboard content.
- Added receive history entries for text messages without creating temporary `.txt` files.
- Added full-message history details with copy support and link opening for URI messages.
- Added link detection and an Open action for incoming URI messages.

### Changed

- Refined the floating action menu animation, mini FAB shadows, and dialog layouts.
- Preserved the LocalSend message acknowledgement flow until the receiver closes, copies, or opens a message.

## 中文说明

### v0.7.0-alpha（2026-08-26）

#### 新增

- 新增符合 Material Design 1 的浮动内容菜单，可发送文件、文件夹、媒体、文本和剪贴板内容。
- 接收历史新增文本消息记录，不再创建临时 `.txt` 文件。
- 新增文本消息历史详情对话框，支持完整显示、复制；URI 消息支持打开链接。
- 接收链接消息时新增“打开”操作，并自动识别 URI。

#### 调整

- 优化浮动菜单动画、mini FAB 阴影和对话框布局。
- 保留 LocalSend 消息确认流程，接收端关闭、复制或打开消息后才结束等待并响应发送端。

## [v0.6.5-alpha] - 2026-08-26

### Added

- Added optional receive PIN protection with LocalSend v2.1 interoperability.
- Added sender-side PIN prompts when sending to a PIN-protected receiver.
- PINs accept any non-empty text after trimming surrounding whitespace, including Chinese characters.

### Fixed

- Fixed PIN retry requests being misread by the embedded HTTP server when the initial unauthorized request used a keep-alive connection.

## 中文说明

### v0.6.5-alpha（2026-08-26）

#### 新增

- 新增可选的接收 PIN 保护，并支持与 LocalSend v2.1 客户端互操作。
- 向启用 PIN 保护的接收端发送文件时，发送方会弹出 PIN 输入框。
- PIN 支持去除首尾空白后的任意非空文本，包括中文字符。

#### 修复

- 修复首次未授权请求使用 keep-alive 连接时，内置 HTTP 服务端错误解析 PIN 重试请求的问题。

## [v0.6.4-alpha] - 2026-08-25

### Added

- Added per-transfer receive settings for selecting files, renaming files, choosing a temporary directory, and saving photos and videos to the system gallery.
- Added file-type icons and editable file rows to the receive settings screen.

### Changed

- Added verification and receive settings actions to the incoming request dialog while retaining the native reject and accept button styling.
- Improved receive settings layout, bilingual text, and temporary gallery-saving behavior across Android versions.

## 中文说明

### v0.6.4-alpha（2026-08-25）

#### 新增

- 新增单次接收设置，可选择文件、修改文件名、选择临时保存目录，以及将照片和视频保存到系统相册。
- 接收设置页面新增文件类型图标和可编辑的文件条目。

#### 调整

- 在接收请求对话框中加入验证和接收设置入口，同时保留原生拒绝、接收按钮样式。
- 优化接收设置页面布局、中英文文案和不同 Android 版本下的临时相册保存行为。

## [v0.6.3-alpha] - 2026-08-25

### Added

- Added manual `IP:port` sending with HTTP/HTTPS probing.
- Added customizable device type and device model settings.
- Added selectable network interfaces with per-interface IPv4/IPv6 address display and listeners.
- Added an option to hide IPv6 bind addresses on the main screen without disabling IPv6 listening.

### Changed

- Updated the main screen to show all selected bind addresses without repeating interface names.
- Reworked the network-interface picker and settings rows for consistent spacing and touchable areas.

### Fixed

- Fixed the receive-directory action so Android shows the full list of compatible file manager apps.

## 中文说明

### v0.6.3-alpha（2026-08-25）

#### 新增

- 新增输入 `IP:端口` 手动发送，并自动探测 HTTP/HTTPS。
- 新增自定义设备类型和设备型号设置。
- 新增网络接口多选，可显示并监听各接口的 IPv4/IPv6 地址。
- 新增主页隐藏 IPv6 绑定地址选项；该选项不会关闭 IPv6 监听。

#### 调整

- 主页显示所有已选绑定地址，不再重复显示接口名称。
- 重做网络接口选择器和设置项间距，统一可触摸区域。

#### 修复

- 修复打开接收目录时 Android 未显示完整兼容文件管理器列表的问题。

## [v0.6.2-alpha] - 2026-08-25

### Changed

- Modernized the Android build toolchain to AGP 9.3.2, Gradle 9.7.1, Kotlin 2.4.0, and compile SDK 36.
- Updated AndroidX Core, OkHttp, Gson, and RecyclerView dependencies while retaining Android 5.0 (API 21) as the minimum supported version.
- Updated GitHub Actions to use Node.js 24-compatible action versions and separated API 21 instrumentation tests into a manual workflow.
- Refreshed the README technology-stack and build-environment documentation.

### Fixed

- Clarified the API-level intent of the cleartext-traffic manifest setting so Android Studio no longer reports a compatibility warning.

## 中文说明

### v0.6.2-alpha（2026-08-25）

#### 调整

- 将 Android 构建工具链升级到 AGP 9.3.2、Gradle 9.7.1、Kotlin 2.4.0 和 compile SDK 36。
- 更新 AndroidX Core、OkHttp、Gson 和 RecyclerView 依赖，同时继续支持 Android 5.0（API 21）及以上系统。
- 更新 GitHub Actions 到兼容 Node.js 24 的 action 版本，并将 API 21 仪器测试拆分为手动触发的独立工作流。
- 更新 README 中的技术栈和构建环境说明。

#### 修复

- 明确标注明文流量 Manifest 属性的 API 级别意图，消除 Android Studio 的兼容性警告。

## [v0.6.1-alpha] - 2026-08-25

### Changed

- Defer TLS identity loading away from the startup path and reuse one process-wide identity.
- Load verification codes and the Material icon font off the UI thread so the verification screen opens immediately.
- Group Dependabot Gradle minor and patch updates while keeping major updates in separate pull requests.

## 中文说明

### v0.6.1-alpha（2026-08-25）

#### 调整

- 将 TLS 身份加载移出启动关键路径，并在进程内复用同一身份实例。
- 在后台加载安全码和 Material 图标字体，验证页面可立即打开。
- Dependabot 仅合并 Gradle 的 minor/patch 更新，major 更新保持独立 PR。

## [v0.6.0-alpha] - 2026-08-25

### Added

- English interface support with an in-app language selector for System Default, Simplified Chinese, and English.
- Device verification using matching text codes or Material icon sequences before sending or accepting files.
- Sequential multi-file sending queue with per-file progress and a session-wide cancel action.
- Device name and bind address on the main screen for easier nearby-device identification.

### Changed

- Added clear Material icons to settings options, changelog, checksum controls, and verified-device entries.
- Receive history now shows the actual saved location and opens the configured receive directory.
- CI now cancels superseded runs, validates the Gradle Wrapper, uses job timeouts, and retains pull-request debug APKs for seven days.

### Fixed

- Completed English translations for the verification screen.
- Kept nearby-device rows at their original height while vertically centering the verification badge.
- Improved transfer queue cancellation labels and removed progress-row flickering during active transfers.

## 中文说明

### v0.6.0-alpha（2026-08-25）

#### 新增

- 支持英文界面；可在应用内选择系统默认、简体中文或 English。
- 新增设备验证：发送或接收前可通过文本安全码或 Material 图标序列核对对端设备。
- 支持多文件按队列依次发送，显示单文件进度，并可一键取消整个会话。
- 主页显示设备名称和绑定地址，便于识别附近设备。

#### 调整

- 为设置项、更新日志、校验和控制和已验证设备补充清晰的 Material 图标。
- 接收历史显示实际保存位置，“打开目录”会进入已配置的接收目录。
- CI 会取消过期运行、验证 Gradle Wrapper、限制任务时长，并将 PR 的调试 APK 保留 7 天。

#### 修复

- 补全验证页面的英文翻译。
- 附近设备条目保持原有高度，验证盾牌垂直居中。
- 优化传输队列的取消文案，并消除传输时进度条目闪烁。

## [v0.5.0-alpha] - 2026-08-24

### Added

- A dedicated settings screen for device identity, receiving behavior, sending checksums, and network discovery.
- Configurable receive directory, automatic saving, receive history, and checksum verification for incoming files.
- Server, port, encryption, and multicast-address controls for local network discovery.
- An About section with version, changelog, source code, feedback, license, and third-party license entries.

### Changed

- Reworked the main toolbar actions into history and settings icon buttons.
- Refined settings-page hierarchy, iconography, spacing, and native editing dialogs.

### Fixed

- Avoided a crash on some Android document providers after selecting a receive directory.
- Kept discovery broadcasts on the manufacturer name instead of the full device model.
- Moved network restarts off the settings UI thread to keep server and encryption switches responsive.

## 中文说明

### v0.5.0-alpha（2026-08-24）

#### 新增

- 新增独立设置页面，涵盖设备身份、接收行为、发送校验和与网络发现。
- 支持配置接收目录、自动保存、接收历史和接收文件校验和验证。
- 支持配置局域网发现服务器、端口、加密和多播地址。
- 新增“关于”分段，提供版本、更新日志、源代码、问题反馈、许可证和第三方许可证入口。

#### 调整

- 主页工具栏改用历史和设置图标按钮。
- 优化设置页的层级、图标、间距和原生编辑对话框。

#### 修复

- 修复部分 Android 文档提供方在选择接收目录后导致的崩溃。
- 发现广播恢复为使用设备厂商名，而非完整设备型号。
- 将网络重启移出设置页主线程，服务器和加密开关不再卡顿。

## [v0.4.0-alpha] - 2026-08-24

### Added

- Receive history for completed incoming files, including the sender, time, size, and saved file reference.
- A history page with direct file opening, per-item actions, file details, history clearing, and a shortcut to the receive directory.

### Changed

- Replaced the main-screen received-file list with the dedicated history entry point.
- Refined the history list density, system navigation controls, overflow menu, and file-detail layout.

### Fixed

- History entries now report “File does not exist” when the stored file has been deleted.
- Directory opening now targets `Download/LocalSend Kotlin` instead of the Downloads root.

## 中文说明

### v0.4.0-alpha（2026-08-24）

#### 新增

- 为已完成接收的文件增加历史记录，保存发送设备、时间、大小和文件引用。
- 新增历史页面，支持打开文件、单项操作、查看文件详情、清空历史和打开接收目录。

#### 调整

- 移除主页的“已接收文件”列表，改为独立的历史入口。
- 优化历史列表密度、系统返回控件、更多菜单和文件详情布局。

#### 修复

- 历史文件被删除后，打开时明确提示“文件不存在”。
- “打开目录”改为定位至 `Download/LocalSend Kotlin`，不再仅打开下载根目录。

## [v0.3.0-alpha] - 2026-08-24

### Added

- Multi-file selection and sequential send queues.
- Multi-file receive sessions with independent per-file progress rows.
- Individual-file cancellation as well as whole-session cancellation while receiving.

### Changed

- Refresh now clears the existing nearby-device list before sending a fresh discovery announcement.
- Receiving status uses aggregate session progress instead of repeatedly switching between file names.

## 中文说明

### v0.3.0-alpha（2026-08-24）

#### 新增

- 支持多选文件并按队列依次发送。
- 支持多文件接收会话，并为每个文件显示独立进度。
- 接收时支持取消单个文件或整个会话。

#### 调整

- 刷新设备时先清空现有附近设备列表，再发送新的发现广播。
- 接收状态改为显示整个会话的总进度，不再在多个文件名之间反复切换。

## [v0.2.0-alpha] - 2026-08-23

### Added

- Background file sending and receiving through a foreground service.
- Notification actions for accepting, rejecting, and cancelling transfers.
- Transfer notifications with percentage, completed size, transfer speed, and ETA.
- Service and transfer state restoration when the Activity returns to the foreground.
- Reliable cancellation handling without treating cancelled uploads as completed transfers.

### Fixed

- Prevented progress callbacks from flooding the main thread and causing background-transfer ANRs.
- Kept the receiving service available after cancelling a transfer.

## 中文说明

### v0.2.0-alpha（2026-08-23）

#### 新增

- 通过前台服务支持后台发送和接收文件。
- 通知栏支持接受、拒绝和取消传输。
- 传输通知显示百分比、已完成大小、传输速度和预计剩余时间。
- Activity 回到前台时恢复服务和传输状态。
- 完善取消处理，避免已取消的上传被误判为已完成。

#### 修复

- 限制进度回调频率，避免后台传输时主线程消息堆积导致 ANR。
- 取消传输后保留接收服务，仍可继续接收下一次发送。

## [v0.1.1-alpha] - 2026-08-22

### Fixed

- Fixed file receiving on Android 5.1 by capturing the peer TLS certificate fingerprint after the TLS handshake completes. Thanks to [**@FXDaily**](https://github.com/FXDaily).
- Added a deterministic TLS fingerprint regression test for the NanoHTTPD/SSL handshake flow.

## 中文说明

### v0.1.1-alpha（2026-08-22）

#### 修复

- 修复 Android 5.1 上接收文件时因 TLS 握手完成监听时序导致请求被错误拒绝的问题。
- 增加稳定的 TLS 指纹回归测试，覆盖 NanoHTTPD/SSL 握手流程。
- 感谢 [**@FXDaily**](https://github.com/FXDaily) 贡献 TLS 证书指纹处理和 Android 5.1 文件接收修复。

## [v0.1.0-alpha] - 2026-08-22

### Added

- LocalSend v2 LAN discovery with UDP multicast and HTTPS scan fallback.
- File sending and receiving with streaming I/O and progress display.
- Receive confirmation dialog and sender/receiver cancellation.
- TLS certificate fingerprint verification for peer connections.
- Saving received files to `Download/LocalSend Kotlin`.
- Received-file list with an Open action.
- API 21-compatible network binding and legacy storage handling.
- Apache-2.0 licensing, bilingual documentation, and GitHub Actions CI.

### Known limitations

- Foreground Activity use is the primary supported mode.
- Multi-file queues, resumable transfers, and transfer history are not implemented.
- Older Android versions and additional vendor ROMs need more real-device testing.
- Android 4.4 (API 19) is not currently supported.

## 中文说明

### v0.1.0-alpha（2026-08-22）

#### 新增

- LocalSend v2 局域网发现，支持 UDP 多播和 HTTPS 扫描回退。
- 基于流式 I/O 的文件发送、接收和进度显示。
- 接收确认对话框，以及发送端/接收端取消传输。
- 连接对端证书指纹校验。
- 将接收文件保存到 `Download/LocalSend Kotlin`。
- 已接收文件列表和打开按钮。
- API 21 网络绑定兼容和旧版存储处理。
- Apache-2.0 许可证、双语文档和 GitHub Actions CI。

#### 已知限制

- 当前主要支持前台 Activity 使用。
- 尚未实现多文件队列、断点续传和传输历史。
- 旧版 Android 和更多厂商 ROM 仍需要更多实机测试。
- 当前不支持 Android 4.4（API 19）。
