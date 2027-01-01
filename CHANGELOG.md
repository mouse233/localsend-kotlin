# Changelog

## [v1.0.3] - 2027-01-01

### Added

- In **Settings → Keep transfer sessions**, choose how long to keep each session once it finishes: 1 hour, 1 day, 7 days, 30 days, or forever. The default is **This run only**. Switching back to it clears saved sessions.
- Choose **Remove this session** to remove one finished session, or **Clear finished sessions** to remove them all. Both actions keep active and queued transfers, received files, and entries in **History**. Deleting a History entry also keeps its Transfer center session.
- Share a received file from its menu in **History**.

### Fixed

- Device discovery now refreshes when you join Wi-Fi or switch networks. If a file is being received, the app waits for it to finish before restarting discovery.
- **Show in folder** opens the containing folder for more files on removable storage and in nested Downloads folders. If the file manager cannot open the folder, the app copies its path when available.

### Changed

- Release builds now use R8 to reduce APK size. The app uses kotlinx.serialization for LocalSend messages and saved favorites, including entries saved by earlier versions.
- Debug builds install alongside the release app as **lkdebug** and use separate settings and data.

## [v1.0.2] - 2026-12-11

### Added

- Added a **Send mode** selector (**Single recipient** / **Multiple recipients**) next to Favorites on the main send screen. Tapping a device in **Multiple recipients** mode starts an independent concurrent upload without clearing the send queue.
- Added Transfer center file actions (**Open**, **Show in folder**, **Share**, **Add to queue**) on completed incoming and outgoing files, plus session-level **Show in folder**, **Add to queue**, and outgoing **Retry** actions (issue #63).
- Added summary text below **Open transfer center when sending** in Settings to note that it applies to Single recipient mode only.

### Changed

- Unified live per-device send status and progress bar display across both **Single recipient** and **Multiple recipients** modes without changing device row height, and cleared finished statuses when refreshing or rediscovering offline peers.
- Displayed only the peer device name on Transfer center session headers and updated menu button ripples to render above session cards.
- Reused shared SHA-256 checksum computations across concurrent multi-recipient uploads and managed temporary send files and URI grants with reference-counted session leases.
- Excluded device TLS identity and receive PIN data from system backups, required verified TLS fingerprints for favorite auto-save and known HTTPS peers, and deferred receive destination creation until upload starts.

### Fixed

- Serialized send resource cleanup with folder-scanning leases, guarded against rapid duplicate sends to an active peer, disabled opening files by tapping rows directly in Transfer center, and excluded synthetic Photo Picker paths from **Show in folder**.
- Hardened prepare-upload confirmation timeouts, session cleanup across cancellation/failure/expiry, keystore recovery, and discovery resource lifecycle on interrupted startup.
- Disabled **Auto-accept from favorites** in Settings when global **Auto-save received files** is enabled.

## [v1.0.1] - 2026-12-06

### Added

- Added start-time sorting for sending and receiving sessions, with newest first by default. The sort order is shared between the Transfer center and Settings.
- Added **Clear history** to remove finished sessions from the Transfer center while keeping active sessions.
- Added a **Transfer** section in Settings with a switch to open the Transfer center when sending. The switch is on by default.

### Changed

- Grouped files into session cards and showed each session's start time using the system date and time formats.
- Simplified the incoming file prompt to show **Reject** and **Accept** at the bottom, with settings and device verification under **Receive options**.
- Made session headers more compact and kept their height consistent when **Cancel all** appears. File rows now replace byte progress with the final result.
- Used medium weight for app bar titles across the app.
- Rendered the in-app changelog as Markdown and showed the English or Simplified Chinese changelog according to the app language.
- Simplified the device information summary to show the name, type, and model values, and removed the description below **Hide IPv6 bind addresses**.
- Updated Gradle to 9.9.3, Android Gradle Plugin to 9.5.3, and OkHttp to 5.5.1. The app now compiles against Android API 37.

### Fixed

- Kept sending and receiving sessions in start-time order as outgoing files finish preparation (issue #63).
- Showed newly queued sends in the Transfer center while an earlier send is waiting for the receiver.
- Fixed cancellation while waiting for the receiver to accept. **Cancel all** applies to the selected session, and cancelling the current send lets the queue advance.

## [v1.0.0] - 2026-11-29

The first stable release of LocalSend Kotlin.

### Changed

- Target Android 16 (API 36) with Android 5.0 (API 21) as the minimum supported version.
- Store newly generated TLS private keys and certificates as password-protected PKCS#12 entries.
- Run Android 5.0 compatibility tests with hardware acceleration and save test screenshots to internal storage when external storage is unavailable.

### Fixed

- Clean up partial files in custom receive folders without crashing when a transfer is cancelled or its checksum fails.
- Reject registration and upload requests with missing required fields, and ignore incomplete multicast announcements so device discovery keeps working.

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

## [v0.7.9-alpha] - 2026-09-06

### Fixed

- Preserved completed, failed, and cancelled outgoing transfer states when a later transfer finishes.

## [v0.7.8-alpha] - 2026-09-05

### Added

- Added a Favorites entry point with manual device creation.
- Added direct probing of saved favorite endpoints before regular network discovery.

### Fixed

- Preserved saved favorite addresses and ports while matching devices by certificate fingerprint.

## [v0.7.7-alpha] - 2026-09-04

### Fixed

- Made the Send text prompt readable in dark mode.
- Replaced the default launcher icon with a unique adaptive icon that respects launcher masks.
- Replaced the Android 5.0–6.0 notification icon with a monochrome transfer glyph.

## [v0.7.6-alpha] - 2026-08-29

### Added

- Added an Android Quick Settings tile named LocalSend Kotlin that toggles the background transfer service (PR #39).
- Registered LocalSend Kotlin as an Android system share target for single files, multiple files, and text content.

### Fixed

- Replaced deprecated foreground-service stop calls with the modern API on Android 7.0 and later while retaining the Android 5.0–6.0 compatibility path.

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

## [v0.7.4-alpha] - 2026-08-27

### Changed

- Excluded embedded dependency metadata from release APKs so F-Droid can verify developer-signed reproducible builds.

## [v0.7.3-alpha] - 2026-08-27

### Fixed

- Fixed light-theme navigation bars on Android 7.1 and lower by using a dark navigation background so the system's white navigation buttons remain readable.

## [v0.7.2-alpha] - 2026-08-27

### Added

- Added favorite devices matched by TLS certificate fingerprint, with trusted-device indicators in the nearby-device list.
- Added a Favorites shortcut, editable favorite name/address/port fields, and favorite deletion with confirmation.
- Added optional automatic saving of files received from favorite devices.
- Added device-type icons for mobile, desktop, web, headless, and server devices.

### Changed

- Replaced nearby-device text actions with compact themed icon actions for refresh, manual send, and Favorites.
- Refined favorite and device dialogs with wider content, balanced margins, compact list spacing, and consistent themed controls.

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

## [v0.7.0-alpha] - 2026-08-26

### Added

- Added a Material Design 1 floating content action menu for sending files, folders, media, text, and clipboard content.
- Added receive history entries for text messages without creating temporary `.txt` files.
- Added full-message history details with copy support and link opening for URI messages.
- Added link detection and an Open action for incoming URI messages.

### Changed

- Refined the floating action menu animation, mini FAB shadows, and dialog layouts.
- Preserved the LocalSend message acknowledgement flow until the receiver closes, copies, or opens a message.

## [v0.6.5-alpha] - 2026-08-26

### Added

- Added optional receive PIN protection with LocalSend v2.1 interoperability.
- Added sender-side PIN prompts when sending to a PIN-protected receiver.
- PINs accept any non-empty text after trimming surrounding whitespace, including Chinese characters.

### Fixed

- Fixed PIN retry requests being misread by the embedded HTTP server when the initial unauthorized request used a keep-alive connection.

## [v0.6.4-alpha] - 2026-08-25

### Added

- Added per-transfer receive settings for selecting files, renaming files, choosing a temporary directory, and saving photos and videos to the system gallery.
- Added file-type icons and editable file rows to the receive settings screen.

### Changed

- Added verification and receive settings actions to the incoming request dialog while retaining the native reject and accept button styling.
- Improved receive settings layout, bilingual text, and temporary gallery-saving behavior across Android versions.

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

## [v0.6.2-alpha] - 2026-08-25

### Changed

- Modernized the Android build toolchain to AGP 9.3.2, Gradle 9.7.1, Kotlin 2.4.0, and compile SDK 36.
- Updated AndroidX Core, OkHttp, Gson, and RecyclerView dependencies while retaining Android 5.0 (API 21) as the minimum supported version.
- Updated GitHub Actions to use Node.js 24-compatible action versions and separated API 21 instrumentation tests into a manual workflow.
- Refreshed the README technology-stack and build-environment documentation.

### Fixed

- Clarified the API-level intent of the cleartext-traffic manifest setting so Android Studio no longer reports a compatibility warning.

## [v0.6.1-alpha] - 2026-08-25

### Changed

- Defer TLS identity loading away from the startup path and reuse one process-wide identity.
- Load verification codes and the Material icon font off the UI thread so the verification screen opens immediately.
- Group Dependabot Gradle minor and patch updates while keeping major updates in separate pull requests.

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

## [v0.3.0-alpha] - 2026-08-24

### Added

- Multi-file selection and sequential send queues.
- Multi-file receive sessions with independent per-file progress rows.
- Individual-file cancellation as well as whole-session cancellation while receiving.

### Changed

- Refresh now clears the existing nearby-device list before sending a fresh discovery announcement.
- Receiving status uses aggregate session progress instead of repeatedly switching between file names.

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

## [v0.1.1-alpha] - 2026-08-22

### Fixed

- Fixed file receiving on Android 5.1 by capturing the peer TLS certificate fingerprint after the TLS handshake completes. Thanks to [**@FXDaily**](https://github.com/FXDaily).
- Added a deterministic TLS fingerprint regression test for the NanoHTTPD/SSL handshake flow.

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
