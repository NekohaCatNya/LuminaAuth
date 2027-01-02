package com.luminaauth.store

import android.content.Context
import android.content.SharedPreferences
import com.luminaauth.security.SecureStorage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 跨进程可见的键值存储。
 *
 * 为什么不用 SharedPreferences：认证服务与界面可能跑在不同进程（:autologin），
 * SharedPreferences 只有单进程内存缓存 + MODE_MULTI_PROCESS 在 API 23+ 已失效，
 * 会出现「改了设置要杀进程才生效」。这里改成「单个 JSON 文件 + 原子写入 +
 * 按 mtime/长度失效的进程内缓存」，两个进程读写同一份文件，读到就是最新值。
 *
 * 写入用 临时文件 + rename，保证任何时刻读到的都是完整 JSON。
 */
class CrossPrefs private constructor(private val file: File) {

    private val lock = Any()

    /** 本进程内的写入监听（跨进程变化靠 mtime 失效，不在这里回调）。 */
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(String?) -> Unit>()
    private var cache: MutableMap<String, Any?> = HashMap()
    private var stamp: Long = Long.MIN_VALUE

    // ---------------- 读取 ----------------

    fun getString(key: String, def: String? = null): String? {
        ensureFresh()
        val v = snapshot()[key]
        return v as? String ?: def
    }

    fun getLong(key: String, def: Long = 0L): Long {
        ensureFresh()
        return when (val v = snapshot()[key]) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: def
            else -> def
        }
    }

    fun getInt(key: String, def: Int = 0): Int {
        ensureFresh()
        return when (val v = snapshot()[key]) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: def
            else -> def
        }
    }

    fun getBoolean(key: String, def: Boolean = false): Boolean {
        ensureFresh()
        return when (val v = snapshot()[key]) {
            is Boolean -> v
            is String -> v.toBooleanStrictOrNull() ?: def
            else -> def
        }
    }

    fun getStringSet(key: String, def: Set<String> = emptySet()): Set<String> {
        ensureFresh()
        val raw = snapshot()[key]
        return when (raw) {
            is Set<*> -> raw.filterIsInstance<String>().toSet()
            is List<*> -> raw.filterIsInstance<String>().toSet()
            else -> def
        }
    }

    fun contains(key: String): Boolean {
        ensureFresh()
        return snapshot().containsKey(key)
    }

    fun all(): Map<String, Any?> {
        ensureFresh()
        return snapshot().toMap()
    }

    /**
     * 订阅本进程写入：主题/配色改完立刻重组，不必等下次冷启动。
     * 跨进程写入由 [ensureFresh] 的 mtime 失效覆盖，不回调。
     */
    fun addListener(l: (String?) -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: (String?) -> Unit) {
        listeners.remove(l)
    }

    // ---------------- 写入 ----------------

    fun edit(): Editor = Editor(this)

    class Editor internal constructor(private val owner: CrossPrefs) {
        private val changes = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        fun putString(key: String, value: String?): Editor = apply {
            if (value == null) removals.add(key) else changes[key] = value
        }

        fun putLong(key: String, value: Long): Editor = apply { changes[key] = value }

        fun putInt(key: String, value: Int): Editor = apply { changes[key] = value }

        fun putBoolean(key: String, value: Boolean): Editor = apply { changes[key] = value }

        fun putStringSet(key: String, value: Set<String>?): Editor = apply {
            if (value == null) removals.add(key) else changes[key] = value.toList()
        }

        fun remove(key: String): Editor = apply { removals.add(key) }

        fun clear(): Editor = apply { clearAll = true }

        /** 立即落盘（跨进程需要立刻可见，不能像 SharedPreferences.apply 那样延迟）。 */
        fun apply() {
            owner.write(this)
        }

        fun commit(): Boolean {
            owner.write(this)
            return true
        }

        /** 本次写入涉及到的第一个 key（只用于通知重组，够用）。 */
        internal fun touchedKey(): String? =
            changes.keys.firstOrNull() ?: removals.firstOrNull()

        internal fun applyTo(base: MutableMap<String, Any?>): MutableMap<String, Any?> {
            val next = if (clearAll) LinkedHashMap() else LinkedHashMap(base)
            removals.forEach { next.remove(it) }
            changes.forEach { (k, v) -> next[k] = v }
            return next
        }
    }

    private fun write(editor: Editor) {
        synchronized(lock) {
            // 以磁盘上的最新内容为基底：服务与界面两个进程可能同时在写，
            // 用进程内缓存做基底会把对方刚写进去的键覆盖掉。
            val base: MutableMap<String, Any?> = if (file.exists()) {
                runCatching { decode(file.readText(Charsets.UTF_8)) }.getOrElse { LinkedHashMap(cache) }
            } else {
                LinkedHashMap()
            }
            val next = editor.applyTo(base)
            val dir = file.parentFile
            if (dir != null && !dir.exists()) dir.mkdirs()
            val encoded = encode(next).toByteArray(Charsets.UTF_8)
            // 临时文件名带 pid + 纳秒，避免界面进程与 :autologin 进程同时写时互相覆盖同名 .tmp。
            val tmp = File(
                file.parentFile,
                file.name + ".tmp-" + android.os.Process.myPid() + "-" + System.nanoTime()
            )
            try {
                writeSynced(tmp, encoded)
                if (!tmp.renameTo(file)) {
                    // rename 失败（极少数 ROM）时退化为直接覆写
                    writeSynced(file, encoded)
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
            cache = next
            stamp = stampOf()
        }
        val touched = editor.touchedKey()
        if (touched != null) {
            for (l in listeners) runCatching { l(touched) }
        }
    }

    private fun writeSynced(target: File, bytes: ByteArray) {
        target.outputStream().use { out ->
            out.write(bytes)
            out.flush()
            // 凭据与设置落盘后再 rename，降低掉电/进程被杀后读到空文件的概率。
            runCatching { out.fd.sync() }
        }
    }

    private fun snapshot(): Map<String, Any?> = cache

    private fun stampOf(): Long =
        if (file.exists()) file.lastModified() * 1_000_003L + file.length() else -1L

    private fun ensureFresh() {
        val current = stampOf()
        if (current == stamp) return
        synchronized(lock) {
            if (current == stamp) return
            cache = if (current < 0) {
                HashMap()
            } else {
                runCatching { decode(file.readText(Charsets.UTF_8)) }.getOrElse { HashMap() }
            }
            stamp = current
        }
    }

    private fun encode(map: Map<String, Any?>): String {
        val o = JSONObject()
        map.forEach { (k, v) ->
            when (v) {
                null -> Unit
                is String, is Boolean, is Number -> o.put(k, v)
                is Collection<*> -> o.put(k, JSONArray(v.filterIsInstance<String>()))
                else -> o.put(k, v.toString())
            }
        }
        return o.toString()
    }

    private fun decode(text: String): MutableMap<String, Any?> {
        if (text.isBlank()) return HashMap()
        val o = JSONObject(text)
        val out = HashMap<String, Any?>(o.length())
        for (key in o.keys()) {
            when (val v = o.opt(key)) {
                is JSONArray -> out[key] = (0 until v.length()).map { v.optString(it) }
                is Number, is Boolean, is String -> out[key] = v
                null -> Unit
                else -> out[key] = v.toString()
            }
        }
        return out
    }

    companion object {
        private val instances = ConcurrentHashMap<String, CrossPrefs>()

        /** 取某个名字的跨进程存储；首次创建时会从旧的 SharedPreferences 迁移一次。 */
        fun of(context: Context, name: String): CrossPrefs {
            val key = name
            instances[key]?.let { return it }
            synchronized(instances) {
                instances[key]?.let { return it }
                val dir = File(context.applicationContext.filesDir, "xprefs")
                val file = File(dir, "$name.json")
                val store = CrossPrefs(file)
                if (!file.exists()) {
                    val migrated = migrateFrom(context, name, store)
                    // 凭据加密暂时失败时不缓存半迁移状态，下次访问重新尝试旧 SP -> 加密文件。
                    if (!migrated) return store
                }
                instances[key] = store
                return store
            }
        }

        /** 老版本已经存进 SharedPreferences 的数据，第一次建文件时搬过来，不能丢账号/开关。 */
        private fun migrateFrom(context: Context, name: String, store: CrossPrefs): Boolean {
            val sp: SharedPreferences = runCatching {
                context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
            }.getOrNull() ?: return true
            val all = runCatching { sp.all }.getOrNull() ?: return true
            if (all.isEmpty()) return true
            val e = store.edit()
            var credentialEncryptFailed = false
            all.forEach { (k, v) ->
                when (v) {
                    is String -> {
                        if (k == "username" || k == "password") {
                            val aad = if (k == "username") "credential:username" else "credential:password"
                            val enc = SecureStorage.encryptText(context, v, aad)
                            if (enc == null) credentialEncryptFailed = true else e.putString(k, enc)
                        } else {
                            e.putString(k, v)
                        }
                    }
                    is Boolean -> e.putBoolean(k, v)
                    is Int -> e.putInt(k, v)
                    is Long -> e.putLong(k, v)
                    is Float -> e.putLong(k, v.toLong())
                    is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
                }
            }
            // 凭据加密失败时不要落盘/清旧 SP，保留旧数据等待下次重试，绝不把明文写进 xprefs。
            if (credentialEncryptFailed) return false
            if (name == "app_prefs") e.putBoolean("credentials_encrypted_v1", true)
            e.apply()
            // 迁移完成后清掉旧 SharedPreferences，避免旧凭据明文残留在 shared_prefs 中。
            runCatching { sp.edit().clear().apply() }
            return true
        }
    }
}
