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
    /** 取插件的 auth / fallback 配置（含插件内容 hash）。 */
    @JvmStatic external fun nativeGetAuthConfig(pluginId: String): String
    @JvmStatic external fun nativeTcpPing(host: String, port: Int): Boolean
    @JvmStatic external fun nativeResolveHost(host: String): String
    @JvmStatic external fun nativeSetBindIface(iface: String): Unit

    /** HAR / 小黄鸟原始会话：解析、打分、字段识别、YAML 生成全部在 C++。 */
    @JvmStatic external fun nativeHarAnalyze(raw: String, rawOnly: Boolean): String
    @JvmStatic external fun nativeHarCheckFromPlugin(checkJson: String, globalHeadersJson: String): String
    @JvmStatic external fun nativeHarBuildYaml(specJson: String): String
}
