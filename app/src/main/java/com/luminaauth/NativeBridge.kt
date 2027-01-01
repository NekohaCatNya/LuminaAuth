package com.luminaauth

import com.luminaauth.plugin.HttpsTransport

object NativeBridge {
    private var sNativeAvailable = false

    init {
        try {
            System.loadLibrary("lumina-native")
            nativeInit()
            runCatching { nativeRegisterHttpsTransport(HttpsTransport::class.java) }
            sNativeAvailable = true
        } catch (_: UnsatisfiedLinkError) {
            sNativeAvailable = false
        }
    }

    @JvmStatic
    fun isNativeAvailable(): Boolean = sNativeAvailable

    @JvmStatic external fun nativeInit()

    /** AES-256-GCM（Rust）：密钥由 Rust 在 keyDir 下生成并保存，aadContext 绑定用途/字段，失败返回 null。 */
    @JvmStatic external fun nativeSecureEncrypt(
        keyDir: String, aadContext: String, plaintext: ByteArray,
    ): ByteArray?
    @JvmStatic external fun nativeSecureDecrypt(
        keyDir: String, aadContext: String, ciphertext: ByteArray,
    ): ByteArray?
    @JvmStatic external fun nativeRegisterHttpsTransport(clazz: Class<*>)
    @JvmStatic external fun nativeAddLog(line: String, isDetail: Boolean)
    @JvmStatic external fun nativeGetAllText(isDetail: Boolean): String
    @JvmStatic external fun nativeGetTailText(isDetail: Boolean, maxLines: Int): String
    /** 追加一条「已经格式化好」的日志行（跨进程转发时不再重复加时间戳）。 */
    @JvmStatic external fun nativeAddLogRaw(line: String)
    /** 当前环形缓冲可用的最早 / 最新序号，返回 [first, last]，空缓冲为 [0, 0]。 */
    @JvmStatic external fun nativeLogBounds(): LongArray
    /** 按序号区间取日志，返回 "seq\t行\n" 文本。 */
    @JvmStatic external fun nativeLogRange(startSeq: Long, count: Int): String
    @JvmStatic external fun nativeClear(isDetail: Boolean)
    @JvmStatic external fun nativeParseDrcom(body: String): String
    /**
     * 原生 socket HTTP：返回 {"code":200,"body":"...","error":""}，error 非空即传输层失败。
     * [headers] 是插件声明好的请求头块（每行 "Name: Value"），由 Kotlin 侧统一拼装。
     */
    @JvmStatic external fun nativeHttpRequest(
        method: String, url: String, body: String?, referer: String?, headers: String?, timeoutMs: Int
    ): String

    /** 插件体系：YAML 解析/校验在 C++，返回描述 JSON。 */
    @JvmStatic external fun nativePluginLoad(yaml: String, fileName: String, source: String): String
    @JvmStatic external fun nativePluginCheck(pluginId: String, stateJson: String): String
    @JvmStatic external fun nativePluginLogin(pluginId: String, stateJson: String): String
    /** 可取消的登录调用：先注册 token，超时后 cancel，工作线程结束 release。 */
    @JvmStatic external fun nativeRegisterCancelToken(token: Long)
    @JvmStatic external fun nativeCancelRequest(token: Long)
    @JvmStatic external fun nativeReleaseCancelToken(token: Long)
    @JvmStatic external fun nativePluginLoginCancelable(pluginId: String, stateJson: String, token: Long): String
    /** 取插件的 auth / fallback 配置（含插件内容 hash）。 */
    @JvmStatic external fun nativeGetAuthConfig(pluginId: String): String
    @JvmStatic external fun nativeTcpPing(host: String, port: Int): Boolean
    @JvmStatic external fun nativeResolveHost(host: String): String
    @JvmStatic external fun nativeSetBindIface(iface: String): Unit

    /** HAR / 小黄鸟原始会话：解析、打分、字段识别、YAML 生成全部在 C++。 */
    @JvmStatic external fun nativeHarAnalyze(raw: String, rawOnly: Boolean): String
    @JvmStatic external fun nativeHarCheckFromPlugin(checkJson: String, globalHeadersJson: String): String
    @JvmStatic external fun nativeHarBuildYaml(specJson: String): String

    // WebView 兜底核心（C++）：Runner 状态机 / 页面 JS 与规则判定 / Pending 状态 / 编排纯逻辑。
    @JvmStatic external fun nativeFallbackRunnerCreate(requestJson: String): Long
    @JvmStatic external fun nativeFallbackRunnerEvent(handle: Long, eventJson: String): String
    @JvmStatic external fun nativeFallbackRunnerDestroy(handle: Long): Boolean
    @JvmStatic external fun nativeFallbackTimeouts(requestJson: String, headless: Boolean): String

    @JvmStatic external fun nativeFallbackPendingBegin(requestJson: String, requestId: String): Boolean
    @JvmStatic external fun nativeFallbackPendingGetRequest(requestId: String): String
    @JvmStatic external fun nativeFallbackPendingClear(requestId: String)
    @JvmStatic external fun nativeFallbackPendingMarkState(requestId: String, state: String): Boolean
    @JvmStatic external fun nativeFallbackPendingMarkRunning(requestId: String): Boolean
    @JvmStatic external fun nativeFallbackPendingCancel(requestId: String, reason: String): Boolean
    @JvmStatic external fun nativeFallbackPendingReport(
        requestId: String, stage: String, code: String, detail: String, selectorHit: Boolean
    ): Boolean
    @JvmStatic external fun nativeFallbackPendingStateJson(requestId: String): String
    @JvmStatic external fun nativeFallbackPendingCurrentId(): String
    @JvmStatic external fun nativeFallbackPendingSelectorHit(requestId: String): Boolean
    @JvmStatic external fun nativeFallbackPendingIsCancelled(requestId: String): Boolean
    @JvmStatic external fun nativeFallbackPendingAwait(requestId: String, stage: String, timeoutMs: Long): String
    @JvmStatic external fun nativeFallbackPendingAwaitActivity(requestId: String, waitUserMs: Long, runningMs: Long): String

    @JvmStatic external fun nativeFallbackEffectiveOrder(orderJson: String, remembered: String): String
    @JvmStatic external fun nativeFallbackMergeConfig(configJson: String, hostsJson: String, loginUrl: String): String
    @JvmStatic external fun nativeFallbackCodeMessage(code: String): String
    @JvmStatic external fun nativeFallbackClassifyFailText(text: String): String
    @JvmStatic external fun nativeFallbackMapHttpFailure(reason: String): String
    @JvmStatic external fun nativeFallbackLastSuccessCheck(
        recordJson: String, pluginId: String, hash: String, ssid: String
    ): String
    @JvmStatic external fun nativeFallbackLastSuccessBuild(
        pluginId: String, hash: String, ssid: String, method: String
    ): String

    // Coordinator：认证编排状态机（HTTP/验证/headless/activity 决策全部在 C++）
    @JvmStatic external fun nativeFallbackCoordinatorCreate(inputJson: String): Long
    @JvmStatic external fun nativeFallbackCoordinatorEvent(handle: Long, eventJson: String): String
    @JvmStatic external fun nativeFallbackCoordinatorDestroy(handle: Long): Boolean
}
