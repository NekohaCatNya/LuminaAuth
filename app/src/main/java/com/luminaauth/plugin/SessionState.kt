package com.luminaauth.plugin

/**
 * Per-run state for one plugin execution.
 * Holds user inputs, the selected ISP suffix, discovered runtime values and
 * variables captured from earlier responses (for multi-step flows).
 */
class SessionState(
    val plugin: Plugin,
    val inputs: MutableMap<String, String> = HashMap(),
    initialIspSuffix: String? = null,
) {
    var ispSuffix: String = initialIspSuffix?.takeIf { it.isNotEmpty() }
        ?: plugin.isps.firstOrNull { it.default }?.id
        ?: plugin.isps.firstOrNull()?.id
        ?: LEGACY_ISP

    var ip: String? = null
    /** 当前 wlan0 的 MAC（12 位十六进制，无冒号）；拿不到时退回全 0。 */
    var mac: String = "000000000000"
    /** Optional base override applied to the first login request URL. */
    var loginUrlOverride: String? = null
    var rand: Int = (1000..9999).random()
    val vars: MutableMap<String, String> = HashMap()

    var outcome: Outcome = Outcome.NONE
    /** Machine-readable reason token, e.g. "already_online" / "http_denied". */
    var reason: String = ""
    /** Human-readable detail (server msg or error text). */
    var detail: String = ""

    /** Resolve a template key against inputs, captured vars and runtime values. */
    fun resolve(key: String): String? {
        return when (key) {
            "isp" -> ispSuffix
            "ip" -> ip
            "rand" -> rand.toString()
            "mac" -> mac
            else -> inputs[key] ?: vars[key]
        }
    }
}

enum class Outcome {
    NONE,
    ONLINE,
    OFFLINE,
    UNREACHABLE,
    SUCCESS,
    ALREADY_ONLINE,
    FAIL,
    ERROR,
}
