# LuminaAuth

校园网自动登录 Android 应用。连上目标校园网 WiFi 后自动完成 Portal 认证（DrCOM / 锐捷 / 深澜 / H3C 等），不用每次手动开浏览器输账号密码。认证差异全部由 **外置 YAML 插件** 描述，插件是纯数据，不含可执行代码。

插件引擎（YAML 解析、字段/键名校验、host 白名单、原始 `request: |` 拆分、模板展开、check/login 状态机、gzip 响应匹配）由 **C++ (`app/src/main/cpp/plugin_engine.cpp`)** 实现；其中插件 YAML 里的正则匹配/校验由同仓库里的 **Rust `regex` 桥接模块**（`app/src/main/rust/lumina-regex/`，线性时间、无回溯型 ReDoS）完成。Kotlin 侧 `PluginLoader` / `PluginRuntime` 只保留 JNI 映射薄层。Compose UI 与 Android 系统组件（前台服务 `AutoLoginService`）按平台约束保留 Kotlin。WebView 兜底执行器、Pending 状态、认证编排状态机与结果归类位于 **C++ (`app/src/main/cpp/fallback_engine.cpp`)**，Kotlin 侧 `fallback/` 只保留 Android WebView、Activity、Service、通知、Provider 与 SharedPreferences 平台壳。

- 包名 `com.luminaauth` · minSdk 29 / targetSdk 34 / compileSdk 37（miuix 0.9.5-rc07 的 AAR 要求 minCompileMinorSdk=2，compileSdk 以 `app/build.gradle.kts` 为准）
- 当前版本 **vc336 / 1.1.9**，固定 release 证书，支持直接覆盖升级
- UI：Jetpack Compose + miuix-kmp + 液态玻璃（Dock 参考 HyperIsland）

## 功能

- **自动认证**：匹配校园网 WiFi 后自动登录，断线自动重连
- **插件外置**：APK 不内置任何插件，`.plugin.yaml` 单独分发、随时导入
- **SSID 由 App 管**：插件不再写死网络名，校园网 WiFi 名称在设置里配置
- **WiFi 扫码选择**：高级设置点「选择」直接列出周围 WiFi，勾选加入列表，每 12 秒自动刷新
- **事件驱动检测（默认）**：系统网络回调只当信号，收到后重新读取 SSID 并与目标列表核对，命中才认证；普通模式不再后台轮巡登录
- **通知检测**：可切换为监听系统「登录到 WLAN 网络」通知触发认证
- **增强模式**：Root / Shizuku 提权，后台检测更可靠，可一次性切换默认网络
- **前台服务**：常驻通知实时显示状态，单条通知增量更新
- **应用内更新**：按本机架构选 GitHub Release APK；自研 32 并发 Range 分片下载器，按 128KB～分块动态切约 64 块，单块断线独立续传重试，下载线程池仅下载期间存活、结束即释放；下载到独立临时文件，校验文件长度和 GitHub Release 资产 SHA-256 摘要（摘要缺失或校验不匹配拒绝安装）后再替换
- **认证提速**：IP 就绪即走、250ms 轮询、通知模式跳过等待
- **会话保活**：事件驱动模式下认证成功后才启动低频探活，不做无意义轮询
- **液态玻璃 UI**：设置页同款玻璃顶栏、玻璃对话框、可下沉 Dock；运营商（ISP）选项栏、主题模式选项栏与底部 Dock 同源（同款模糊、折射镜头、按压弹性指示块、边缘高光与投影）
- **插件生成失败上报**：失败弹窗提供「在 GitHub 提交 Issues」，征得同意后抓取本次校园网认证会话（密码脱敏）并让用户自选保存位置，再提示附到 Issue
- **高级设置**：参考 HyperIsland「应用适配」布局改为 WiFi / 插件 两个可滑动切换的子页，顶栏玻璃分段标签条，子页右侧带滚动时渐显、停止后渐隐的滚动条
- **日志页**：时间 `[HH:mm:ss.SSS]`、模块名分色、错误行标红，长按某一行直接复制该行（不再依赖系统选中工具栏）；列表按滚动方向动态逐条加载，复制/导出为当前缓存内的完整日志
- **一键探测生成插件**：连着校园 WiFi 直接探测门户，自动跟随 302/JS 跳转、解析登录表单或 ePortal/DrCOM 入口，生成登录请求和在线检测；不需要抓包。点击后会要求填写一次账号密码：先用 12 位随机凭据确认失败页，再用真实账号提交一次，并用独立探测确认是否在线；密码不保存、不写日志
- **认证方式编排与 WebView 兜底**：插件可用 `auth.order` 声明 `http` / `webview_headless`（无窗口 Service，`:webview` 进程）/ `webview_activity`（常规兜底为透明离屏 Activity；`manual_required` 时显示完整可见页面与「已完成验证」按钮）的优先级；HTTP 软失败或校验未通过自动流转下一方式，表单依赖 JS 加密或登录页只有空容器时也能完成认证
- **生成器启发式**：一键探测只轻量 GET HTML，不启动 WebView 即可判断并写入 `order`：能还原成 POST/GET 请求的表单统一优先 HTTP → `[http, webview_headless, webview_activity]`（包括依赖 JS token/加密/JS 提交的表单，HTTP 失败或校验不通过后自动回退 WebView）；表单在 iframe 内（自动写入 `iframe_selector` 并把 iframe 主机加入 `allowed_hosts`）、字段没有 `name` 或无法还原为 HTTP 请求的表单 → `[webview_headless, webview_activity]`（没有可用的 POST/GET 请求，仅 WebView，生成占位 login 步骤）；纯 SPA 容器（`#app` / `#root` / Next / Nuxt / Vue / React / Angular / ES module 等）→ `[webview_headless, webview_activity]`（仅 WebView，自动生成占位 login 步骤与通用选择器）；验证码/滑块且表单可还原 → `[http, webview_activity]` + `manual_required: true`，表单无法还原 → `[webview_activity]` + `manual_required: true`；探测不到表单且不是 SPA → 不生成 `auth.order`（标记 unsupported）。生成页提供「优先方式」手动切换（自动 / HTTP 优先 / WebView 优先 / 仅 WebView）
- **运营商识别与手动映射**：从 SSID、门户页和账号 `@后缀` 识别电信/移动/联通/教育网等；可在生成页手动增删 ISP 映射。确认账号需要 `@运营商` 后缀时，才生成 `${isp}` 模板并显示运营商栏，避免把没有后缀的账号改坏
- **手动登录地址**：保留登录页面/完整 GET 登录接口解析，账号密码可用 `${username}` / `${password}` 占位
- **生成页紧凑布局**：登录请求与字段映射合并为「登录配置」，检测请求与关键字合并为「检测配置」；手动 URL 默认收起，运营商映射改为上下全宽输入；请求选择改用懒加载列表，只有可见行参与组合
- **长时间运行稳定**：冷启动清空日志缓存；普通/详细日志共用同一个 1000 条环形缓冲，超出覆盖最旧记录；日志页不做分页，首屏取最近 100 行，向上滑按序号拉更早的 20 条并逐条进入列表、向下滑拉更新的日志，界面窗口最多保留 1000 条、超出丢最旧，离开视口的行由 LazyColumn 自动回收；日志监听随页面/生命周期启停并做 300ms 合并刷新，页面不可见时不做任何日志拉取
- **HTTP 状态码检测**：一键生成默认用 `generate_204` 探测（在线 204 / 离线 302 或 200），也保留正文关键字判定，可在检测请求卡片里切换
- **记住密码 / 主题配色 / 高刷渲染 / 崩溃日志捕获**

## 安装与首次使用

1. 安装 `LuminaAuth-1.1.9-vc336-<abi>.apk`（不确定架构就装 `universal`）。
2. 打开 App，授予定位（读 WiFi 名）、通知、电池优化等权限。
3. 到「设置 → 高级设置 → 插件 → 导入插件」导入 `drcom-default.plugin.yaml`，点选为「使用中」。
4. 在设置里填写校园网 WiFi 名称（多个用逗号分隔），然后打开「自动认证」。

> 插件不再随 APK 内置；没导入插件时登录会以“插件未配置”失败，插件卡片会直接提示。

## 插件 YAML 速查

插件只能访问 `sandbox.hosts` 白名单内的主机。`check` / `login.steps` 支持两种写法：

- **手写请求头（推荐）**：`method` + `url` + `headers`，自己挑要发的头，发了什么一眼能看清
- **整段粘贴**：`request: |`，把浏览器抓到的 HTTP 会话原样贴进去，第一行是请求行，`Host` 用于补全相对路径

`Host` 和 `Content-Length` 由传输层重写，其余头（包括 `Accept-Encoding`）原样发送。

```yaml
id: campus-drcom
name: 我的校园网认证
version: 1

timing:
  ip_poll_ms: 250
  max_ip_wait_ms: 3000
  skip_network_ready_on_notify: true

network:
  ssid:
    - "***"                     # 校园网 WiFi 名（隐私，示例打码）
    - "***-5G"
  auth_over_wifi: true
  bind_process: true
  promote_network: true
  root_set_default: true
  preferred_ifaces:
    - wlan0
    - rmnet
    - eth0

detect:
  retry_count: 3
  retry_delay_ms: 3000

sandbox:
  hosts:
    - "***.***.***.***:801"     # 认证网关（隐私，示例打码）
    - "***.***.***.***:1333"

fields:
  - id: username
    name: 用户名
    type: text
    required: true
  - id: password
    name: 密码
    type: password
    required: true

# 运营商选项：id 即 ${isp} 的值；声明了就在主页显示选择栏
isps:
  - id: telecom
    name: 电信
    default: true
  - id: mobile
    name: 移动
  - id: unicom
    name: 联通

check:
  method: GET
  url: http://***.***.***.***:1333/drcom/chkstatus?callback=dr1002&jsVersion=4.X&v=3328&lang=zh
  headers:
    User-Agent: Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36 EdgA/157.0.0.0
    Accept: "*/*"
    Referer: http://***.***.***.***:1333/
    Accept-Encoding: gzip, deflate
    Accept-Language: zh-CN,zh;q=0.9
  online_when:
    contains: '"result":1'
  offline_when:
    contains: '"result":0'

login:
  steps:
    - name: auth
      method: GET
      url: http://***.***.***.***:801/eportal/portal/login?callback=dr1003&login_method=1&user_account=%2C1%2C${username}%40${isp}&user_password=${password}&wlan_user_ip=${ip}&wlan_user_ipv6=&wlan_user_mac=${mac}&wlan_ac_ip=&wlan_ac_name=&jsVersion=4.1.3&terminal_type=2&lang=zh-cn&v=${rand}&lang=zh
      headers:
        User-Agent: Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36 EdgA/157.0.0.0
        Accept: "*/*"
        Referer: http://***.***.***.***:1333/
        Accept-Encoding: gzip, deflate
        Accept-Language: zh-CN,zh;q=0.9
      success_when:
        json:
          path: result
          equals: "1"
      already_online_when:
        contains: "已经在线"
      fail:
        json_path: msg
```

> 上面所有 `***` 都是打码占位：IP、WiFi 名属于隐私信息，换成你自己网关地址和 SSID 后再保存。

### 认证方式优先级与 WebView 兜底（vc328 起）

插件顶层可加 `auth` 与 `fallback.webview`，声明 HTTP / WebView 的尝试顺序与页面填写规则。旧插件没有 `auth` 时默认 `order: [http]`；如果只写了 `fallback.webview.enabled: true` 而没有 `auth`，自动补为 `[http, webview_headless, webview_activity]`。

```yaml
auth:
  order: [http, webview_headless, webview_activity]   # 必填；只允许这三项，不重复，按顺序尝试
  continue_on_verify_failed: false                    # 默认 false：校验未通过即停止；生成器对多方式 order 写 true，校验失败后继续尝试下一方式（含 headless → activity）
  remember_last_success: true                         # 记住上次成功的方法（插件 id + hash + SSID），下次优先；生成器对多方式 order 写 false，保证按 order 固定尝试（尤其 HTTP 优先）不被重排
  timeouts_ms:
    http: 10000
    webview_headless: 15000                           # A 总超时（默认 15000）
    webview_activity: 30000                           # C 总超时（默认 30000）
  manual_required: false                              # 验证码/滑块场景由生成器标记 true：前台 WebView 显示完整页面供手动完成验证

fallback:
  webview:
    enabled: true
    login_page_url: "http://10.0.0.1/login"            # 可选：真正展示登录表单的页面地址；为空时回退到 login.steps[0].url
    allowed_hosts: [10.0.0.1, portal.school.edu.cn]   # WebView 仅允许主框架停留在这几个主机（自动合并登录页 host 与接口 host）
    username_selector: "#username"
    password_selector: "#password"
    submit_selector: "button[type=submit]"
    wait_for_selector: ""                             # 可选：等这个元素出现再注入
    iframe_selector: ""                               # 可选：同源 iframe 用 contentDocument，跨域自动改为加载 iframe.src
    extra_fields:
      - selector: "#isp_select"
        value: "${isp}"
        event: change                                 # select 走 change；radio/checkbox 也可点选；默认 change
    success:                                          # 可选；不写时提交后等待约 1.2s，交给服务侧连续 check 3 次判定
      url_contains: "success"
      text_contains: "登录成功"
    fail:                                             # fail 优先于 success
      text_contains: [密码错误, 账号或密码错误, 验证码错误]
      selector_exists: ".captcha, .slider-verify"
    timeout_ms: 30000
    retry: 1
```

字段与校验规则：

- `auth` 存在但缺 `order`、`order` 为空/重复/出现未知值（如 `webview`、`curl`）会直接拒绝加载并指出 `auth.order` 的具体问题。
- `order` 含 `webview_headless` 或 `webview_activity` 时，必须同时写 `fallback.webview.enabled: true`；只有 `http` 时可省略整个 `fallback`。
- `fallback` 可写在顶层，也可写在 `auth.fallback` 下，两处只能出现一处。
- `timeouts_ms` 只接受 `http` / `webview_headless` / `webview_activity`；`webview_headless` 内部加载 8s、DOM 4s、verify 8s 且总超时硬限制 15s（默认），`webview_activity` 受 `timeout_ms` 与 `timeouts_ms.webview_activity` 较小值约束。
- 统一结果码与流转：`PAGE_SUCCESS` 后服务侧连续 check 3 次（间隔 1.5s）通过才 `DONE`，否则 `VERIFY_FAILED`；无窗口 WebView 返回 `PAGE_SUCCESS` 但 check 不通时直接 `VERIFY_FAILED`，不再转前台 Activity。`TIMEOUT_LOAD/TIMEOUT_DOM/TIMEOUT_TOTAL/JS_BLOCKED/PAGE_ERROR/RENDER_GONE/NO_FORM/INJECT_FAILED/TIMEOUT_VERIFY/HTTP_*` 为软失败，继续 `order` 下一方式；`PASSWORD_WRONG/CAPTCHA/HOST_NOT_ALLOWED/NO_WEBVIEW/SSL_ERROR/ACCOUNT_LOCKED/USER_CANCEL` 为硬失败立即终止，其中 `NO_WEBVIEW` 跳过剩余所有 WebView 方式。
- WebView 兼容与安全：`getCurrentWebViewPackage()==null` 时判 `NO_WEBVIEW`；白名单主机的 SSL 证书错误（校园网自签名/过期证书）自动放行，非白名单子资源取消但不再中断整页；提交后允许主框架跳转到外部认证成功页/校园主页继续判定（不再注入凭据）；`onRenderProcessGone` 返回 true 处理 `RENDER_GONE`；不开启 `addJavascriptInterface`、禁用文件访问、`mixedContentMode=ALWAYS_ALLOW`、开启图片与第三方 Cookie、UA 追加 `LuminaAuthFallback/1.0`。选择器会按可见性/字段特征选输入框并优先在密码框所在表单/容器内找账号框；未配置 `iframe_selector` 时自动扫描同源 iframe，跨域 iframe 改加载 `iframe.src`（需主机在白名单）；验证码只在元素可见时判定；`extra_fields` 支持 `select`/`radio`/`checkbox`，`${isp}`/`${username}`/`${password}` 会展开。
- 前台 Activity（`webview_activity`）弹通知后等待 5 分钟：该 5 分钟只限制用户点通知之前，Activity 接管进入 `RUNNING_ACTIVITY` 后按本次 Activity 超时重新计时；超时/点「忽略」/用户取消都会清掉内存请求、取消通知并标记 `CANCELLED`；点通知进入 Activity 时会先校验状态必须是 `WAITING_USER`。普通兜底为 1dp 透明离屏自动提交；`auth.manual_required: true`（验证码/滑块）时显示完整可见的 WebView 页面，只预填账号密码不自动提交，用户完成验证后点底部「已完成验证，点击继续」再进入在线校验，手动模式总时长 120 秒。
- `remember_last_success` 只在 `SUCCESS` 且 check 通过后写入，记录插件 id + 内容 hash + SSID + 上次成功方法；插件 YAML 或 SSID 变化自动失效清除，不会改写 YAML。

字段规则：

- `timing` / `detect` 可整段省略，缺省值等价旧行为；`network` 里除 `ssid` 外的策略键也都可选。
- `ssid` 为空或整段删掉 = 不按网络名匹配，不会误触发任何 WiFi。
- `login.steps` 至少一步；模板变量 `${username}` `${password}` `${isp}` `${ip}` `${mac}` `${rand}`，以及 `capture` 捕获出的变量。
- `method`/`url` 和 `request: |` 二选一，同时写会直接报错；`url` 的主机必须出现在 `sandbox.hosts` 里（含端口）。
- `isps` 每项 `id` 是 `${isp}` 展开的值，`name` 是主页选择栏上的文字，`default` 标一项作默认；只有存在 2 个及以上选项时才在主页显示运营商选择栏，只有一项或未声明 ISP 时不显示。
- `success_when` 支持 `contains` / `regex` / `json.path` + `json.equals`；未知键会报错并指出具体键名。`regex` 由 Rust `regex` 引擎执行（线性时间），不支持反向引用和环视，这类写法会在加载插件时直接报错。
- YAML 支持块格式（缩进列表/映射）以及行内流式写法 `[...]` / `{...}`（如 `order: [http, webview_headless]`、`text_contains: [密码错误]`、`extra_fields: [{selector: "#isp", value: "${isp}", event: change}]`）。

## 网络通道说明

| 能力 | 普通模式 | 增强模式（Root / Shizuku） |
| --- | --- | --- |
| 指定发包网卡 / 绑定本进程流量 | ✅ | ✅ |
| 请求系统重评估所选通道（3s 冷却，只一次） | ✅（可能被系统拒绝） | ✅ |
| 一次性切全局默认网络（`ndc`） | ❌ | ✅（失败自动回退） |
| 守护式锁路由 | 不做 | 不做 |

普通 App 无权改全局默认路由；想让整机流量强制走某条通道，需要增强模式 + Root，且系统仍可能自行回切。

## 构建

```bash
JAVA_HOME=/path/to/jdk-17 PATH=$JAVA_HOME/bin:$PATH \
ANDROID_HOME=/path/to/android-sdk \
./gradlew assembleRelease --offline
```

- R8 开启（`isMinifyEnabled` / `isShrinkResources`），keep 规则见 `app/proguard-rules.pro` 与 `R8-类名映射.md`；
- 4GB 内存机器请保持 `gradle.properties` 的 `-Xmx1792m`、`android.enableR8.fullMode=false`，否则 R8 阶段会被 OOM 杀掉；
- 签名：仓库不包含 `keystore` 或口令；构建时通过 `LUMINA_KEYSTORE_PATH`、`LUMINA_STORE_PASSWORD`、`LUMINA_KEY_PASSWORD` 注入本地签名材料，alias 为 `schoolautologin`，`v1 + v2`，v3-only 在 MIUI 会报安装失败 (33)；
- 离线依赖：`libs-maven/`（Compose 1.13 等），联网构建可忽略。
- Rust 正则桥接：`app/src/main/rust/lumina-regex/` 的 `regex` crate 及依赖已 vendor 在目录内，CMake 会用 `cargo --offline --locked` 编译静态库并链入 `liblumina-native.so`；构建机需安装 stable Rust（`cargo` 在 PATH 中）并添加 `aarch64-linux-android`、`x86_64-linux-android` 两个 target（`rustup target add ...`）。
- 字体：全应用使用 MiSans（`res/font/misans_*.ttf` 四个字重 + `misans.xml`），由 `theme/MiSans.kt` 注入 `MiuixTheme(textStyles = ...)`，XML 主题侧由 `android:fontFamily` 兜底；ttf 为 [MiSans 官方](https://hyperos.mi.com/font) 字体的**子集**，保留 GB2312 全部汉字、ASCII/Latin-1、常用标点与数学/几何符号（约 8800 个码位），生僻字会回退系统字体。
- miuix 图标走 `icon.symbol`（`MiuixIcons.Symbol`）而非已废弃的 `icon.extended`，统一入口为 `ui/icons/MiuixIcons.kt`。
- 校验脚本：`tools/dex_missing_check.py <apk>` 扫描 dex 里「被引用但未定义」的类（等价于运行期 `NoClassDefFoundError`），`tools/subset_misans.py` 重新生成字体子集（需 `fonttools`）。

## 日志与排错

日志页：自动滚动 / 复制 / 导出 / 清空，540dp 固定预览框内独立滚动；时间用 `[]` 框起，模块名分色、错误行标红，普通日志与详细日志共用同一个 1000 条环形缓冲，按时间先后统一排序、样式不再区分。冷启动会清空缓存；日志页取消分页，改为按滚动方向动态逐条加载：首屏取最近 100 行，向上滑按序号向前拉约 20 条（逐条进入列表，拉到环形缓冲最早一条即停），向下滑拉更新日志，停在底部时新日志自动追加；界面只维护已加载窗口的起止游标，最多保留 1000 条、超出丢弃最旧已加载项，页面不可见时不拉取。长按某一行直接复制该行，复制/导出按钮取的是当前缓存内的全部日志（跨进程一次取回）。

进程划分：`:autologin` 持有服务、日志缓冲、配置、插件引擎与 WebView 兜底内存请求（`FallbackProvider`，密码只存在内存、按 requestId 通过 Provider 取，不进 Intent）；`:webview` 只运行无窗口 `WebViewWorkerService` 与透明 `WebViewFallbackActivity`，启动第一件事设置 `WebView.setDataDirectorySuffix("webview_fallback")`，不初始化 Compose/Miuix/插件引擎。日志缓冲与配置都放在 `:autologin` 进程（`AutoLoginService` / `AutoLoginReceiver` / `BootReceiver` 同进程），界面进程通过 `content://<包名>.logbridge` 的 `call("log_range", start, count)` 按游标拉取、`call("log_bounds")` 取边界；认证会话走 `content://<包名>.sessionbridge`，界面自己没抓到会话时回退读服务进程那份，避免 Issue 附件是空文件。配置读写走 `files/xprefs/*.json` 的跨进程 KV（`CrossPrefs`），不再依赖 `SharedPreferences MODE_PRIVATE`。

- `PLUGIN active_fallback reason=no_plugins`：还没导入插件；
- `PLUGIN load_fail ... err=...`：插件解析失败，会写明哪个键、第几项；
- `AUTH_FLOW rid=... pluginId=... effective_order=... attempt_index=... method=... stage=... result=... reason=... elapsed_ms=... host=... selector_hit=...`：认证编排每一跳的结构化结果（不含密码与整页文本）；
- `FALLBACK rid=... stage=headless/activity/wait_user ... result=... reason=...`：WebView 兜底加载/注入/校验/取消日志；
- `AUTH begin ... notify=true`：本次是否通知模式触发；
- `NET promote ch=... result=requested / denied / root:set:<id>`：网络重评估结果；
- `NET bind_process ok=0`：进程绑定失败（通道不可用或被系统限制）。

## License

GPL-3.0-or-later（见 `LICENSE`）

首次启动引导（OOBE）部分参照 [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) 的 `library/provision` 模块（AGPL-3.0，Copyright (C) 2023-2026 HyperCeiler Contributions）重写为 Kotlin + Jetpack Compose：内嵌的 `glow.glsl` 着色器原文（`OobeGlowShader.kt`）与 `provision_icon_arrow.xml`、`provision_next_lite.xml` 两张矢量图原样沿用，页面布局尺寸、混色参数与动画曲线按原版复刻。OOBE 部分按 AGPL-3.0 分发（许可全文见 `LICENSE-AGPL-3.0`），保留 HyperCeiler 署名；与项目其余 GPL-3.0-or-later 代码依据 GPLv3 第 13 条组合分发。
