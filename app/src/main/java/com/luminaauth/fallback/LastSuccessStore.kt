package com.luminaauth.fallback

import android.content.Context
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
        val rec = runCatching {
            val o = JSONObject(raw)
            Record(
                o.optString("pluginId"),
                o.optString("hash"),
                o.optString("ssid"),
                o.optString("method"),
            )
        }.getOrNull()
        if (rec == null || rec.pluginId != pluginId || rec.hash != hash || rec.ssid != ssid) {
            prefs.edit().remove(KEY).apply()
            return null
        }
        return rec.method.takeIf { it.isNotEmpty() }
    }

    fun save(context: Context, pluginId: String, hash: String, ssid: String, method: String) {
        val o = JSONObject().apply {
            put("pluginId", pluginId)
            put("hash", hash)
            put("ssid", ssid)
            put("method", method)
        }
        CrossPrefs.of(context, PREF).edit().putString(KEY, o.toString()).apply()
    }

    fun clear(context: Context) {
        CrossPrefs.of(context, PREF).edit().remove(KEY).apply()
    }
}
