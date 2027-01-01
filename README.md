# LocalSend Kotlin

[![Latest stable GitHub release](https://img.shields.io/github/v/release/mouse233/localsend-kotlin?label=GitHub%20Release&logo=github)](https://github.com/mouse233/localsend-kotlin/releases/latest) [![F-Droid version](https://img.shields.io/f-droid/v/io.github.mouse233.localsendkotlin?label=F-Droid&logo=fdroid)](https://f-droid.org/packages/io.github.mouse233.localsendkotlin/) [![Apache 2.0 license](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE) ![Android 5.0+ (API 21+)](https://img.shields.io/badge/Android-5.0%2B%20(API%2021%2B)-3DDC84?logo=android&logoColor=white) ![Kotlin 2.2.10](https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?logo=kotlin&logoColor=white)

[English](README.md) | [简体中文](docs/README.zh-CN.md)

An unofficial, lightweight native Android LocalSend client written in Kotlin. This project is not affiliated with or endorsed by the official LocalSend project. It aims to interoperate with the official LocalSend clients and provide secure file transfer on local networks, including older Android devices.

> App version: **v1.0.3** · [Releases and test builds](https://github.com/mouse233/localsend-kotlin/releases)
>
> The core workflow is usable, but compatibility across Android versions, vendor-specific background policies, and long-running transfers still needs more real-device validation.

<a href="https://github.com/mouse233/localsend-kotlin/releases/latest"><img src="https://raw.githubusercontent.com/rubenpgrady/get-it-on-github/main/get-it-on-github.png" alt="Get it on GitHub" height="60"></a>&nbsp;&nbsp;<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.mouse233.localsendkotlin%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fmouse233%2Flocalsend-kotlin%22%2C%22author%22%3A%22mouse233%22%2C%22name%22%3A%22LocalSend%20Kotlin%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%2C%5C%22versionDetection%5C%22%3Atrue%7D%22%7D"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="60"></a>&nbsp;&nbsp;<a href="https://f-droid.org/packages/io.github.mouse233.localsendkotlin/"><img src="https://f-droid.org/badge/get-it-on.png" alt="Get it on F-Droid" height="60"></a>

<img src="docs/images/app-overview.jpg" alt="LocalSend Kotlin home screen, Transfer center, and Settings" width="600">

## Implemented

- **Device discovery**: LocalSend v2 UDP multicast, selectable network interfaces, IPv4 scan fallback, and `/info` device metadata.
- **File & content transfer**: Send and receive files, folders, media, text, and clipboard items; single- or multiple-recipient sending with per-device progress; Transfer center actions (open, show in folder, share, add to queue, cancel, retry) and receive history.
- **Security**: HTTPS with certificate-fingerprint verification, optional receive PIN, and SHA-256 checksums.
- **System integration**: Foreground-service background transfers, Quick Settings tile (Android 7.0+), and system share target support.
- **Customization**: English and Simplified Chinese UI/changelogs, theme colors, dark mode, favorite devices, and transfer preferences.

## Not implemented yet

- Receiving files through browser links.
- Multi-threaded transfers.
- Large-file performance optimizations.
- Experimental Android 4.x support.

## Technology stack

- **Build** uses Gradle 9.9.3 with the Kotlin DSL and Android Gradle Plugin 9.5.3 with built-in Kotlin 2.2.10.
- **UI** uses Android Activities and Views with XML layouts, AndroidX Core KTX 1.17.0, and RecyclerView 1.4.0. Markwon 4.6.2 renders the in-app Markdown changelog.
- **Networking** uses OkHttp 5.5.1 for HTTP/HTTPS requests and streaming uploads, and NanoHTTPD 2.3.1 for the embedded server.
- **Protocol and TLS** use kotlinx.serialization for JSON and Bouncy Castle 1.70 for device certificates.
- **Storage** uses Android's Storage Access Framework for selecting files and directories, and MediaStore for saving to public Downloads on Android 10 and later.
- **Tests** use JUnit 4 for local unit tests and AndroidX Test with Espresso for instrumentation tests.

See the [Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties), [version catalog](gradle/libs.versions.toml), and [app build configuration](app/build.gradle.kts).

## Compatibility

| Item | Current setting |
| --- | --- |
| Minimum Android version | Android 5.0 (API 21) |
| Compile SDK | Android 17 (API 37.0) |
| Target SDK | Android 16 (API 36) |
| JVM target | Java 8 bytecode |
| Default port | TCP/UDP `53317` |
| Protocol | LocalSend v2; advertised protocol version `2.0` |

The Quick Settings tile is available on Android 7.0 (API 24) and later. On Android 5.0–6.0 (API 21–23), the app continues to work normally without the system tile because those versions do not provide the platform API.

Both devices must be on the same local network. Guest networks, AP/client isolation, multicast filtering, or vendor firewalls may prevent discovery or the TCP connection.

## Build

Requirements:

- Android Studio (a recent stable release is recommended)
- Android SDK Platform 37.0 (`platforms;android-37.0`)
- JDK 17, as used by CI

From the project root:

```bash
./gradlew assembleDebug
```

Before submitting changes, run the validation suite:

```bash
./gradlew lintDebug test assembleDebug
```

On Windows PowerShell, use `./gradlew.bat` in place of `./gradlew`.

`Android CI` runs lint, unit tests, and a debug build for pushes to `main` and pull requests targeting it. The `API 21 Compatibility` workflow runs instrumentation tests on an Android 5.0 emulator when triggered manually.

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Debug builds appear as `lkdebug`, use the `.debug` application ID suffix, and install beside a release build with separate settings and data.

The project can also be opened in Android Studio and run with the `app` configuration.

## Usage

1. Open LocalSend Kotlin on one device and a compatible LocalSend client on the other.
2. Connect both devices to the same Wi-Fi/LAN and allow network access.
3. Tap **+** and choose **File** to add files to the send queue.
4. Tap the target device under **Nearby devices**, or switch the **Send mode** button next to Favorites to **Multiple recipients** to send the same queue to multiple devices concurrently (or use **Manual send** with `IP:port`).
5. Accept the transfer on the receiving device if prompted.
6. Monitor live status and progress directly on device cards or open **View transfers** for per-file progress, cancellation, retry, open, show in folder, share, or re-queue actions. Received files appear in **History** when history is enabled. Open a file’s **More actions** menu in History to share it.

**View transfers** opens the Transfer center. Send and receive sessions are sorted by when they started, with the newest first by default. You can change the order in the Transfer center or Settings. By default, finished sessions are kept in memory until the transfer service stops. To save future finished sessions across restarts, use **Settings → Keep transfer sessions** and choose 1 hour, 1 day, 7 days, 30 days, or Forever. Timed retention starts at completion. Selecting **This run only** clears saved sessions. Choose **Remove this session** from a finished session’s menu to remove its entire file list, or **Clear finished sessions** to remove all successful, failed, and cancelled sessions. Both actions preserve active and queued transfers, entries in **History**, and received files. Deleting or clearing entries in **History** leaves Transfer center sessions intact. File actions on restored records depend on the file still being accessible. The Transfer center marks an incoming file as failed when its size or checksum does not match.

In **Settings → Receive**, turning on **Auto-save** disables **Auto-save from favorites** because the broader setting also covers favorites. Turning **Auto-save** off restores access to the saved favorites setting when encryption is enabled.

When the available networks change, for example after connecting to Wi-Fi or switching to another network, discovery restarts on the interfaces that exist now and the bind address follows. A file that is being received is not interrupted: the restart waits until that file is done.

The **Refresh** button checks the network before clearing the device list and sending a new multicast announcement. If discovery needs to restart, the new listener announces itself when it starts. During an incoming file transfer, the refresh waits until reception finishes.

## File storage and permissions

- Android 10 (API 29) and later uses MediaStore to save received files to `Download/LocalSend Kotlin` without requesting legacy storage permission.
- Android 5.0 through Android 9 (API 21–28) requires `WRITE_EXTERNAL_STORAGE` to write to the default public `Download/LocalSend Kotlin` folder.
- You can choose a different receive folder in Settings using the system picker.
- **Show in folder** in the Transfer center opens the containing folder when your file manager supports it. If opening the folder fails, LocalSend Kotlin copies the path when it can determine one.

## Protocol and security

The implementation covers LocalSend v2 device information, device registration, prepare-upload, upload, and cancellation endpoints. HTTPS uses a locally generated device certificate and pins the peer certificate fingerprint for outbound device communication; the server also validates the client fingerprint at the LocalSend layer. It does not depend on a public CA and is intended for local-network use, not as a public HTTPS service.

`GET /api/localsend/v2/info` returns `alias`, protocol `version`, optional `deviceModel` and `deviceType`, `fingerprint`, and `download` (`false`, because the browser download API is not implemented). This read-only query requires no receive PIN and does not register the caller. It uses the configured HTTP/HTTPS port; HTTPS retains the server's client-certificate requirement. The fingerprint is the SHA-256 hash of the server certificate in HTTPS mode, or the saved random device identity in HTTP mode. Clients verifying a trusted HTTPS device should compare the actual TLS certificate fingerprint with their saved value.

The v2.2 specification below is a reference. The client implements the main v2 discovery and upload workflows. Complete conformance to all protocol requirements has yet to be verified. The browser download API is not implemented and is advertised as `download: false`. The app version (`1.0.3`) and the advertised protocol version (`2.0`) are separate values.

- [LocalSend v2.2 protocol reference](docs/LocalSend-Protocol-v2.2.md)
- [Original project design notes](docs/LocalSend-Kotlin-PROJECT.md)

## License

LocalSend Kotlin is licensed under the [Apache License 2.0](LICENSE). Third-party dependencies retain their respective licenses; see [NOTICE](NOTICE) for a summary.

## Current limitations

- The main validation environments are Android 16–17 real devices; older Android versions and additional vendor ROMs still need testing.
- Android 4.4 (API 19) is not currently supported. It may be considered as an experimental target later, but API 21 remains the current minimum because older systems have greater TLS, certificate, storage, and network-compatibility risks.
- Transfers continue through normal backgrounding and lock-screen use while the foreground service is running. Swiping the app task away intentionally stops the service and active transfers.
- Resumable transfers are not implemented.
- AP isolation, multicast filtering, or client isolation can prevent devices from communicating.

## Reporting issues

When reporting an issue, include the Android version, device model, both client versions, and steps to reproduce the issue.

## Contributors

- [@FXDaily](https://github.com/FXDaily) fixed file receiving on Android 5.1 by reading the peer's TLS certificate fingerprint after the handshake. [PR #1](https://github.com/mouse233/localsend-kotlin/pull/1)
- [@jpantonow](https://github.com/jpantonow) updated how TLS private keys and certificate chains are stored in the PKCS#12 keystore. [PR #58](https://github.com/mouse233/localsend-kotlin/pull/58)
- [@mmmoutong](https://github.com/mmmoutong) fixed cancellation in custom receive folders and added validation for incoming LocalSend requests and multicast announcements. [PR #60](https://github.com/mouse233/localsend-kotlin/pull/60)

Thanks to the original [LocalSend project](https://github.com/localsend/localsend) for the protocol and device verification icons. See the [full GitHub contributor list](https://github.com/mouse233/localsend-kotlin/graphs/contributors).
