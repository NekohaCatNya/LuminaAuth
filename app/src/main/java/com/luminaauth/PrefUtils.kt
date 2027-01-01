package com.luminaauth

import android.content.Context
import com.luminaauth.plugin.PluginManager
import com.luminaauth.security.SecureStorage
import com.luminaauth.store.CrossPrefs

object PrefUtils {
    private const val PREF_NAME = "app_prefs"
    private const val KEY_AUTO_AUTH = "auto_auth"
    private const val KEY_POLL_INTERVAL = "poll_interval_ms"
    private const val KEY_WAIT_TIME = "wait_time_ms"
    private const val KEY_ENHANCED_MODE = "enhanced_mode"
    private const val KEY_SSID_LIST = "ssid_list"
    private const val KEY_LOGIN_URL = "login_url"
    private const val KEY_REMEMBER_PWD = "remember_pwd"
    private const val KEY_NOTIFY_DETECT = "notify_detect"
    private const val KEY_DETECT_MODE = "detect_mode"

    /** 检测方式：事件驱动（网络变化时复核 SSID）/ 通知检测 */
    const val MODE_EVENT = "event"
    const val MODE_NOTIFY = "notify"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_AUTH_STATE = "auth_status"
    private const val KEY_AUTH_STATE_TIME = "auth_status_ts"
    private const val KEY_WIFI_DISCONNECT_TS = "wifi_disconnect_ts"
    private const val KEY_NET_CHANNEL = "net_channel"
    private const val KEY_ISP = "isp"
    private const val KEY_UI_FOREGROUND = "ui_foreground"
    private const val KEY_SERVICE_RUNNING = "service_running"
    private const val KEY_LISTENER_CONNECTED = "listener_connected"
    /** 应用内首次启动引导是否已经走完 */
    private const val KEY_FIRST_RUN_DONE = "first_run_done"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "password"
    private const val KEY_CREDENTIALS_MIGRATED = "credentials_encrypted_v1"
    private const val AAD_USERNAME = "credential:username"
    private const val AAD_PASSWORD = "credential:password"
    const val DEFAULT_POLL_INTERVAL_MS = 10000L
    const val DEFAULT_WAIT_TIME_MS = 5000L
    const val PALETTE_KEY_PREFIX = "palette_"

    /** 跨进程存储：服务（:autologin）与界面读写的必须是同一份配置。 */
    @JvmStatic
    fun prefs(context: Context): CrossPrefs =
        CrossPrefs.of(context, PREF_NAME)

    private fun pluginDefaultSsidList(context: Context): String =
        PluginManager.defaultSsids(context).joinToString(",")

    private fun pluginDefaultLoginUrl(context: Context): String =
        PluginManager.defaultLoginUrl(context)

    @JvmStatic fun getPollIntervalMs(context: Context): Long =
        prefs(context).getLong(KEY_POLL_INTERVAL, DEFAULT_POLL_INTERVAL_MS)

    @JvmStatic fun setPollIntervalMs(context: Context, v: Long) =
        prefs(context).edit().putLong(KEY_POLL_INTERVAL, v).apply()

    @JvmStatic fun getWaitTimeMs(context: Context): Long =
        prefs(context).getLong(KEY_WAIT_TIME, DEFAULT_WAIT_TIME_MS)

    @JvmStatic fun setWaitTimeMs(context: Context, v: Long) =
        prefs(context).edit().putLong(KEY_WAIT_TIME, v).apply()

    @JvmStatic fun isAutoAuthEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_AUTH, false)

    @JvmStatic fun setAutoAuthEnabled(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_AUTO_AUTH, v).apply()

    @JvmStatic fun isEnhancedModeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENHANCED_MODE, false)

    @JvmStatic fun setEnhancedModeEnabled(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_ENHANCED_MODE, v).apply()

    @JvmStatic fun getDetectMode(context: Context): String {
        val saved = prefs(context).getString(KEY_DETECT_MODE, null)
        if (saved == MODE_EVENT || saved == MODE_NOTIFY) return saved!!
        // 老版本没有 detect_mode：统一按事件驱动处理
        return MODE_EVENT
    }

    @JvmStatic fun setDetectMode(context: Context, mode: String) {
        val m = if (mode == MODE_NOTIFY) MODE_NOTIFY else MODE_EVENT
        prefs(context).edit()
            .putString(KEY_DETECT_MODE, m)
            // 兼容旧代码/旧版本的布尔开关
            .putBoolean(KEY_NOTIFY_DETECT, m == MODE_NOTIFY)
            .apply()
    }

    @JvmStatic fun isNotifyDetectEnabled(context: Context): Boolean =
        getDetectMode(context) == MODE_NOTIFY

    @JvmStatic fun setNotifyDetectEnabled(context: Context, v: Boolean) =
        setDetectMode(context, if (v) MODE_NOTIFY else MODE_EVENT)

    @JvmStatic fun isRememberPwdEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REMEMBER_PWD, false)

    @JvmStatic fun setRememberPwdEnabled(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_REMEMBER_PWD, v).apply()

    @JvmStatic fun clearConfig(context: Context) =
        prefs(context).edit()
            .remove(KEY_USERNAME)
            .remove(KEY_PASSWORD)
            .remove(KEY_ISP)
            .apply()

    @JvmStatic fun getSsidList(context: Context): String {
        val persisted = prefs(context).getString(KEY_SSID_LIST, null)
        if (!persisted.isNullOrBlank()) return persisted
        return pluginDefaultSsidList(context)
    }

    @JvmStatic fun getSsidArray(context: Context): Array<String> {
        val list = getSsidList(context)
        if (list.isBlank()) return emptyArray()
        return list.split(",").toTypedArray()
    }

    @JvmStatic fun setSsidList(context: Context, ssidList: String) =
        prefs(context).edit().putString(KEY_SSID_LIST, ssidList).apply()

    @JvmStatic fun resetSsidList(context: Context) =
        prefs(context).edit().remove(KEY_SSID_LIST).apply()

    @JvmStatic fun addSsid(context: Context, ssid: String) {
        if (ssid.isBlank()) return
        val current = getSsidList(context)
        for (s in current.split(",")) {
            if (s.trim().equals(ssid.trim(), ignoreCase = true)) return
        }
        val newList = if (current.isEmpty()) ssid.trim() else "$current,${ssid.trim()}"
        setSsidList(context, newList)
    }

    @JvmStatic fun removeSsid(context: Context, ssid: String) {
        if (ssid.isBlank()) return
        val current = getSsidList(context)
        val sb = StringBuilder()
        for (s in current.split(",")) {
            if (!s.trim().equals(ssid.trim(), ignoreCase = true)) {
                if (sb.isNotEmpty()) sb.append(",")
                sb.append(s.trim())
            }
        }
        setSsidList(context, sb.toString())
    }

    @JvmStatic fun getLoginUrl(context: Context): String {
        val url = prefs(context).getString(KEY_LOGIN_URL, null)
        if (url != null && url.contains("/a79.htm")) {
            resetLoginUrl(context)
            return pluginDefaultLoginUrl(context)
        }
        if (!url.isNullOrBlank()) return url
        return pluginDefaultLoginUrl(context)
    }

    @JvmStatic fun setLoginUrl(context: Context, url: String) =
        prefs(context).edit().putString(KEY_LOGIN_URL, url).apply()

    @JvmStatic fun resetLoginUrl(context: Context) =
        prefs(context).edit().remove(KEY_LOGIN_URL).apply()

    @JvmStatic fun saveConfig(
        context: Context, username: String, password: String, ispSuffix: String?,
    ): Boolean {
        // 用户名与密码都必须 AES 加密后再写入跨进程配置，失败时绝不落明文。
        val encUser = SecureStorage.encryptText(context, username, AAD_USERNAME) ?: return false
        val encPass = SecureStorage.encryptText(context, password, AAD_PASSWORD) ?: return false
        prefs(context).edit()
            .putString(KEY_USERNAME, encUser)
            .putString(KEY_PASSWORD, encPass)
            .putString(KEY_ISP, ispSuffix ?: "")
            .putBoolean(KEY_CREDENTIALS_MIGRATED, true)
            .apply()
        return true
    }

    /**
     * 一次性迁移旧版明文凭据；迁移完成后标记 credentials_encrypted_v1，
     * 之后 loadConfig 不再接受任何明文 username/password。
     * 即使当前没有凭据，首次启动也会置位标记，关闭“之后伪造明文仍可迁移”的窗口。
     */
    @JvmStatic fun migrateLegacyConfig(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_CREDENTIALS_MIGRATED, false)) return
        val rawUser = p.getString(KEY_USERNAME, null)
        val rawPass = p.getString(KEY_PASSWORD, null)
        if (rawUser == null && rawPass == null) {
            // 旧 SP 里仍有凭据说明跨进程迁移因加密失败被推迟，先不要置迁移完成标记。
            if (hasLegacySpCredentials(context)) return
            p.edit().putBoolean(KEY_CREDENTIALS_MIGRATED, true).apply()
            return
        }
        val encUser: String? = if (rawUser != null) {
            if (SecureStorage.isEncrypted(rawUser)) {
                SecureStorage.decryptText(context, rawUser, AAD_USERNAME) ?: return
                rawUser
            } else {
                SecureStorage.encryptText(context, rawUser, AAD_USERNAME) ?: return
            }
        } else null
        val encPass: String? = if (rawPass != null) {
            if (SecureStorage.isEncrypted(rawPass)) {
                SecureStorage.decryptText(context, rawPass, AAD_PASSWORD) ?: return
                rawPass
            } else {
                SecureStorage.encryptText(context, rawPass, AAD_PASSWORD) ?: return
            }
        } else null
        val e = p.edit().putBoolean(KEY_CREDENTIALS_MIGRATED, true)
        if (encUser != null) e.putString(KEY_USERNAME, encUser)
        if (encPass != null) e.putString(KEY_PASSWORD, encPass)
        e.apply()
    }

    private fun hasLegacySpCredentials(context: Context): Boolean = runCatching {
        val sp = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        sp.contains(KEY_USERNAME) || sp.contains(KEY_PASSWORD)
    }.getOrDefault(false)

    @JvmStatic fun loadConfig(context: Context): Array<String>? {
        migrateLegacyConfig(context)
        val p = prefs(context)
        val rawUser = p.getString(KEY_USERNAME, null) ?: return null
        val rawPass = p.getString(KEY_PASSWORD, null) ?: return null
        if (!SecureStorage.isEncrypted(rawUser) || !SecureStorage.isEncrypted(rawPass)) {
            // 迁移标记已置位说明明文是迁移后被重新写入的，直接拒绝。
            if (p.getBoolean(KEY_CREDENTIALS_MIGRATED, false)) {
                LogBuffer.addDetail("SECURITY", "legacy_plaintext_credential_rejected")
            }
            return null
        }
        val u = SecureStorage.decryptText(context, rawUser, AAD_USERNAME) ?: return null
        val pw = SecureStorage.decryptText(context, rawPass, AAD_PASSWORD) ?: return null
        // 旧版本可能没有写 isp 这一项，不能因此把已保存的账号密码判成无效
        val i = p.getString(KEY_ISP, "") ?: ""
        return arrayOf(u, pw, i)
    }

    /** 单独读/写运营商选项，避免切换运营商时把用户名密码一起覆盖成空值。 */
    @JvmStatic fun getIsp(context: Context): String =
        prefs(context).getString(KEY_ISP, "") ?: ""

    @JvmStatic fun setIsp(context: Context, ispSuffix: String) =
        prefs(context).edit().putString(KEY_ISP, ispSuffix).apply()

    @JvmStatic fun getThemeMode(context: Context): Int =
        prefs(context).getInt(KEY_THEME_MODE, 0)

    @JvmStatic fun isMonetEnabled(context: Context): Boolean =
        prefs(context).getBoolean("monet_enabled", false)

    @JvmStatic fun setMonetEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean("monet_enabled", enabled).apply()

    @JvmStatic fun setThemeMode(context: Context, mode: Int) =
        prefs(context).edit().putInt(KEY_THEME_MODE, mode).apply()

    @JvmStatic fun getPaletteColor(context: Context, key: String, defArgb: Long): Long =
        prefs(context).getLong(key, defArgb)

    @JvmStatic fun setPaletteColor(context: Context, key: String, argb: Long) =
        prefs(context).edit().putLong(key, argb).apply()

    @JvmStatic fun resetPaletteColor(context: Context, key: String) =
        prefs(context).edit().remove(key).apply()

    @JvmStatic fun resetAllPaletteColors(context: Context) {
        val sp = prefs(context)
        val editor = sp.edit()
        for (key in sp.all().keys) {
            if (key.startsWith(PALETTE_KEY_PREFIX)) editor.remove(key)
        }
        editor.apply()
    }

    // 跨进程运行态标记：界面/服务分属两个进程时，静态字段彼此不可见，改用落盘标记。
    @JvmStatic fun setUpForeground(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_UI_FOREGROUND, v).apply()

    @JvmStatic fun isUiForeground(context: Context): Boolean =
        prefs(context).getBoolean(KEY_UI_FOREGROUND, false)

    @JvmStatic fun setServiceRunning(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_SERVICE_RUNNING, v).apply()

    @JvmStatic fun isServiceRunning(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SERVICE_RUNNING, false)

    @JvmStatic fun setListenerConnected(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_LISTENER_CONNECTED, v).apply()

    @JvmStatic fun isListenerConnectedFlag(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LISTENER_CONNECTED, false)

    @JvmStatic fun isFirstRunDone(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FIRST_RUN_DONE, false)

    @JvmStatic fun setFirstRunDone(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_FIRST_RUN_DONE, v).apply()

    /** 是否还要显示首次启动引导；老版本已有配置/插件的老用户不弹 */
    @JvmStatic fun isOobePending(context: Context): Boolean {
        if (isFirstRunDone(context)) return false
        val p = prefs(context)
        if (p.contains(KEY_AUTO_AUTH) || p.contains(KEY_SSID_LIST) || p.contains(KEY_THEME_MODE)) return false
        return PluginManager.list(context).isEmpty()
    }

    @JvmStatic fun saveAuthState(context: Context, statusOrdinal: Int, timestamp: Long) =
        prefs(context).edit()
            .putInt(KEY_AUTH_STATE, statusOrdinal)
            .putLong(KEY_AUTH_STATE_TIME, timestamp)
            .apply()

    @JvmStatic fun loadAuthState(context: Context): Int =
        prefs(context).getInt(KEY_AUTH_STATE, -1)

    @JvmStatic fun getAuthStateTime(context: Context): Long =
        prefs(context).getLong(KEY_AUTH_STATE_TIME, 0L)

    @JvmStatic fun saveWifiDisconnectTs(context: Context, ts: Long) =
        prefs(context).edit().putLong(KEY_WIFI_DISCONNECT_TS, ts).apply()

    @JvmStatic fun getWifiDisconnectTs(context: Context): Long =
        prefs(context).getLong(KEY_WIFI_DISCONNECT_TS, 0L)

    // 0=WiFi（默认）, 1=移动数据, 2=以太网
    @JvmStatic fun getNetChannel(context: Context): Int =
        prefs(context).getInt(KEY_NET_CHANNEL, 0)

    @JvmStatic fun setNetChannel(context: Context, v: Int) =
        prefs(context).edit().putInt(KEY_NET_CHANNEL, v).apply()
}
