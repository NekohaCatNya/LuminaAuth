# LuminaAuth

![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Release](https://img.shields.io/badge/Release-v1.2.0-blue?logo=github&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.10-7F52FF?logo=kotlin&logoColor=white)
![Rust](https://img.shields.io/badge/Rust-1.101.0-000000?logo=rust&logoColor=white)
![C++](https://img.shields.io/badge/C%2B%2B-17-00599C?logo=cplusplus&logoColor=white)

校园网自动登录 Android 应用。连接目标校园网 WiFi 后自动完成 Portal 认证（DrCOM / 锐捷 / 深澜 / H3C 等），插件为外置 `.plugin.yaml` 纯数据文件，APK 不内置任何插件。

## 功能

- 自动认证：事件驱动 / 通知检测，断线自动重连；支持 Root / Shizuku 增强模式
- 插件生成：一键探测门户并生成插件，也支持导入 `.plugin.yaml` 或手动填写登录地址
- 认证兜底：按 `http` → `webview_headless` → `webview_activity` 顺序尝试，支持验证码/滑块手动页面
- 应用内更新：按本机架构匹配 Release，Range 分片下载并校验 SHA-256
- 液态玻璃 UI：Jetpack Compose + miuix-kmp，含主题配色、日志页、高级设置与 OOBE 引导
- 隐私保护：账号密码不保存，YAML 插件与会话导出自动脱敏

## 安装与使用

1. 安装 `LuminaAuth-1.2.0-vc344-<abi>.apk`（不确定架构就装 `universal`，支持覆盖升级）。
2. 打开 App，授予定位（读取 WiFi 名）、通知、电池优化等权限。
3. 到「设置 → 高级设置 → 插件」导入自己的 `.plugin.yaml` 并设为「使用中」。
4. 填写校园网 WiFi 名称（多个用逗号分隔），开启「自动认证」。

## 版本与技术栈

| 项目 | 版本 |
| --- | --- |
| 当前版本 | **1.2.0 / vc344** |
| Android | 10+（minSdk 29 / targetSdk 34 / compileSdk 37.2） |
| Kotlin | 2.4.10（Jetpack Compose） |
| Rust | 1.101.0（`regex` 正则桥接，vendor 离线构建） |
| C++ | C++17（插件引擎与 WebView 兜底引擎） |

- 包名 `com.luminaauth`，固定 release 证书，支持直接覆盖升级。
- 构建：`./gradlew assembleRelease --offline`；需要 JDK 17、Android SDK、NDK 25.2.9519653、CMake 3.22.1、stable Rust 及 `aarch64-linux-android` / `x86_64-linux-android` target。
- 签名材料不随仓库分发，通过 `LUMINA_KEYSTORE_PATH`、`LUMINA_STORE_PASSWORD`、`LUMINA_KEY_PASSWORD` 注入（alias `schoolautologin`，v1 + v2 签名）。
- `.hc/`、`keystore`、`*.plugin.yaml` 等敏感文件不打包、不提交。

## 插件要点

- 插件只能访问 `sandbox.hosts` 白名单内的主机。
- `check` / `login.steps` 支持手写 `method + url + headers`，或整段粘贴 `request: |`。
- `auth.order` 可声明 `http` / `webview_headless` / `webview_activity` 的尝试顺序。
- `regex` 由 Rust `regex` 引擎执行（线性时间），不支持反向引用与环视。

## License

GPL-3.0-or-later（见 `LICENSE`）。

首次启动引导（OOBE）部分参照 [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) 的 `library/provision` 模块（AGPL-3.0），按 AGPL-3.0 分发并保留署名；许可全文见 `LICENSE-AGPL-3.0`。
