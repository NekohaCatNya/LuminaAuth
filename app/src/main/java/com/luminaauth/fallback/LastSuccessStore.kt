package com.luminaauth.fallback

import android.content.Context
import com.luminaauth.NativeBridge
import com.luminaauth.store.CrossPrefs
import org.json.JSONObject

/**
 * remember_last_success：只在 :autologin 进程写；记录“插件 id + 内容 hash + SSID + 上次成功方法”。
 * 插件内容 hash 变化或 SSID 变化即视为失效并清除，不改写 YAML。
 */
object LastSuccessStore {
    private const val PREF = "fallback_last_success"
    private const val KEY = "record"

    data class Record(val pluginId: String, val hash: String, val ssid: String, val method: String)

    fun get(context: Context, pluginId: String, hash: String, ssid: String): String? {
        val prefs = CrossPrefs.of(context, PREF)
        val raw = prefs.getString(KEY, null) ?: return null
        // JSON 解析与字段校验在 C++ 侧完成，Kotlin 只读写 SharedPreferences。
        val res = runCatching {
            JSONObject(NativeBridge.nativeFallbackLastSuccessCheck(raw, pluginId, hash, ssid))
        }.getOrNull()
        if (res == null || !res.optBoolean("valid", false)) {
            prefs.edit().remove(KEY).apply()
            return null
        }
        return res.optString("method", "").takeIf { it.isNotEmpty() }
    }

    fun save(context: Context, pluginId: String, hash: String, ssid: String, method: String) {
        val json = NativeBridge.nativeFallbackLastSuccessBuild(pluginId, hash, ssid, method)
        CrossPrefs.of(context, PREF).edit().putString(KEY, json).apply()
    }

    fun clear(context: Context) {
        CrossPrefs.of(context, PREF).edit().remove(KEY).apply()
    }
}
