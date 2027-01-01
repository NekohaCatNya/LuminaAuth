package com.luminaauth.plugin

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.luminaauth.security.SecureStorage
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Discovers and manages plugins:
 *  - external plugins imported into app-specific external storage
 *    (getExternalFilesDir, no storage permission required)
 * Also persists the active plugin id.
 */
object PluginManager {

    private const val PLUGIN_DIR = "plugins"
    private const val PREFS = "plugin_prefs"
    private const val KEY_ACTIVE = "active_plugin_id"
    private const val KEY_GENERATED = "generated_plugin_ids"
    private const val KEY_LEGACY_MIGRATED = "plaintext_plugins_migrated_v1"

    private data class ScanCache(val stamp: String, val plugins: List<Plugin>)

    @Volatile
    private var cache: ScanCache? = null

    fun list(context: Context): List<Plugin> {
        val generatedIds = generatedIds(context)
        val dir = externalDir(context)
        val listed = try {
            dir.listFiles()
        } catch (e: Exception) {
            com.luminaauth.LogBuffer.addDetail("PLUGIN", "external_scan_fail err=${e.message}")
            return cache?.plugins ?: emptyList()
        }
        if (listed == null) {
            // 目录不可读时不置迁移标记，避免把尚未迁移的旧明文插件永久锁死。
            com.luminaauth.LogBuffer.addDetail("PLUGIN", "external_scan_fail err=null_listing")
            return cache?.plugins ?: emptyList()
        }
        val files = listed.filter { it.isFile && isPluginFileName(it.name) }.sortedBy { it.name }
        val stamp = buildStamp(files, generatedIds)
        cache?.takeIf { it.stamp == stamp }?.let { return it.plugins }

        val result = ArrayList<Plugin>()
        val prefs = com.luminaauth.store.CrossPrefs.of(context, PREFS)
        val allowLegacy = !prefs.getBoolean(KEY_LEGACY_MIGRATED, false)
        var migrationFailed = false
        // 插件不再随 APK 内置：只扫描用户导入的外部插件目录。
        try {
            files.forEach { f ->
                try {
                    val raw = try {
                        f.readText(Charsets.UTF_8)
                    } catch (t: Exception) {
                        if (allowLegacy) migrationFailed = true
                        throw t
                    }
                    val yamlText: String
                    if (SecureStorage.isEncrypted(raw)) {
                        yamlText = SecureStorage.decryptText(context, raw, pluginAad(f.name))
                            ?: throw IOException("plugin_decrypt_failed")
                    } else {
                        if (!allowLegacy) {
                            // 一次性迁移完成后，外部再塞入的明文插件一律拒绝，避免绕过加密入口。
                            com.luminaauth.LogBuffer.addDetail(
                                "SECURITY", "legacy_plaintext_plugin_rejected file=${f.name}",
                            )
                            return@forEach
                        }
                        yamlText = raw
                        // 旧版明文插件先原子加密覆盖，再解析；即使解析失败也不留明文。
                        try {
                            writeEncryptedPlugin(context, f, yamlText)
                        } catch (t: Exception) {
                            migrationFailed = true
                            throw t
                        }
                    }
                    var plugin = PluginLoader.load(yamlText, f.name, PluginSource.EXTERNAL)
                    if (plugin.id in generatedIds || isGeneratedByDescription(plugin.description)) {
                        plugin = plugin.copy(source = PluginSource.GENERATED)
                        if (plugin.id !in generatedIds) rememberGenerated(context, plugin.id)
                    }
                    if (result.none { it.id == plugin.id }) result.add(plugin)
                } catch (e: Exception) {
                    com.luminaauth.LogBuffer.addDetail(
                        "PLUGIN", "load_fail file=${f.name} err=${e.message}",
                    )
                }
            }
        } finally {
            // 全部扫描/迁移结束才置位；若加密写入失败则不置位，保留下次重试机会。
            if (allowLegacy && !migrationFailed) {
                prefs.edit().putBoolean(KEY_LEGACY_MIGRATED, true).apply()
            }
        }
        val frozen = result.toList()
        cache = ScanCache(stamp, frozen)
        return frozen
    }

    private fun buildStamp(files: List<File>, generatedIds: Set<String>): String {
        val sb = StringBuilder()
        files.forEach { f ->
            sb.append(f.name).append(':').append(f.length()).append(':')
                .append(f.lastModified()).append(';')
        }
        sb.append("|g=").append(generatedIds.sorted().joinToString(","))
        return sb.toString()
    }

    private fun pluginAad(fileName: String): String = "plugin:$fileName"

    /**
     * 绝不抛异常的取用当前插件：登录链路在后台线程调用它，抛出即可能演变成
     * 未捕获异常并终止进程。全部插件不可用时返回全空兜底对象，让上层以
     * “插件未配置”这类可读文案正常失败，而不是崩溃。
     */
    fun active(context: Context): Plugin {
        return try {
            val all = list(context)
            if (all.isEmpty()) {
                com.luminaauth.LogBuffer.addDetail("PLUGIN", "active_fallback reason=no_plugins")
                emptyPlugin()
            } else {
                val id = com.luminaauth.store.CrossPrefs.of(context, PREFS)
                    .getString(KEY_ACTIVE, null)
                all.firstOrNull { it.id == id }
                    ?: all.first()
            }
        } catch (t: Throwable) {
            com.luminaauth.LogBuffer.addDetail(
                "PLUGIN", "active_fail err=${t.javaClass.simpleName} ${t.message}",
            )
            emptyPlugin()
        }
    }

    /** 全空兜底插件：仅在插件资源全部不可用时返回，绝不为 null。 */
    private fun emptyPlugin(): Plugin = Plugin(
        id = "", name = "", version = 0, description = "",
        ssidPatterns = emptyList(), hosts = emptyList(), fields = emptyList(),
        isps = emptyList(), check = null, loginSteps = emptyList(), headers = emptyMap(),
        source = PluginSource.BUILTIN, fileName = "",
    )

    fun setActive(context: Context, id: String) {
        com.luminaauth.store.CrossPrefs.of(context, PREFS)
            .edit().putString(KEY_ACTIVE, id).apply()
        com.luminaauth.LogBuffer.add("PLUGIN", "active id=$id")
    }

    /** Directory scanned for externally imported plugin documents. */
    fun pluginDir(context: Context): File = externalDir(context)

    /** Re-scan plugins; repair the active selection when it disappeared. */
    fun reload(context: Context) {
        val all = list(context)
        val id = com.luminaauth.store.CrossPrefs.of(context, PREFS)
            .getString(KEY_ACTIVE, null)
        if (all.isNotEmpty() && all.none { it.id == id }) {
            setActive(context, all.first().id)
        }
    }

    /** Default target SSIDs declared by the active plugin. */
    fun defaultSsids(context: Context): List<String> =
        runCatching { active(context).ssidPatterns }.getOrDefault(emptyList())

    /** Default login base URL (query stripped) declared by the active plugin. */
    fun defaultLoginUrl(context: Context): String =
        runCatching {
            active(context).loginSteps.firstOrNull()?.url?.substringBefore('?')
        }.getOrNull().orEmpty()

    /** Import a plugin document from a content [uri]; validates before saving. */
    fun import(context: Context, uri: Uri): Plugin {
        val rawName = queryDisplayName(context, uri) ?: "imported.plugin.yaml"
        val safeName = sanitizeFileName(rawName).let { n ->
            if (isPluginFileName(n)) n else "$n.plugin.yaml"
        }
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalArgumentException("cannot read selected file")

        val plugin = PluginLoader.load(text, safeName, PluginSource.EXTERNAL)
        val all = list(context)
        if (all.any { it.id == plugin.id }) {
            throw IllegalArgumentException("plugin id ${plugin.id} already exists")
        }
        val dir = externalDir(context)
        writeEncryptedPlugin(context, File(dir, safeName), text)
        com.luminaauth.LogBuffer.add("PLUGIN", "import id=${plugin.id} file=$safeName")
        return plugin
    }

    /** 导入用户选择的原始 YAML 文本，校验通过后只以 AES 密文落盘。 */
    fun importYaml(context: Context, rawYaml: String): Plugin {
        if (rawYaml.isBlank()) throw IllegalArgumentException("YAML 内容为空")
        val plugin = PluginLoader.load(rawYaml, "imported.plugin.yaml", PluginSource.EXTERNAL)
        val dir = externalDir(context)
        val safeId = plugin.id.map { ch ->
            if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-') ch else '_'
        }.joinToString("").trim('.').ifEmpty { "imported" }
        val outFile = File(dir, "$safeId.plugin.yaml")
        writeEncryptedPlugin(context, outFile, rawYaml)
        com.luminaauth.LogBuffer.add("PLUGIN", "import id=${plugin.id} file=${outFile.name}")
        return plugin
    }

    /**
     * 保存 HAR 生成的插件文本：先交给 C++ 引擎完整校验（键名、host 白名单、步骤合法性），
     * 通过后才落盘，避免把半成品写进插件目录。
     */
    fun saveGenerated(context: Context, fileName: String, text: String): Plugin {
        val base = sanitizeFileName(fileName).let { n ->
            if (isPluginFileName(n)) n else "$n.plugin.yaml"
        }
        val plugin = PluginLoader.load(text, base, PluginSource.EXTERNAL)
        if (list(context).any { it.id == plugin.id }) {
            throw IllegalArgumentException("插件 id 已存在：${plugin.id}")
        }
        val dir = externalDir(context)
        var target = File(dir, base)
        var suffix = 2
        while (target.exists()) {
            val stem = base.substringBeforeLast(".plugin.yaml").substringBeforeLast(".plugin.yml")
            target = File(dir, "$stem-$suffix.plugin.yaml")
            suffix++
        }
        writeEncryptedPlugin(context, target, text)
        val ids = generatedIds(context).toMutableSet()
        ids.add(plugin.id)
        com.luminaauth.store.CrossPrefs.of(context, PREFS)
            .edit().putStringSet(KEY_GENERATED, ids).apply()
        com.luminaauth.LogBuffer.add("PLUGIN", "generate id=${plugin.id} file=${target.name}")
        return plugin.copy(source = PluginSource.GENERATED)
    }

    /** Delete an external plugin file. Built-in plugins cannot be deleted. */
    fun delete(context: Context, plugin: Plugin) {
        if (plugin.source != PluginSource.EXTERNAL && plugin.source != PluginSource.GENERATED) return
        File(externalDir(context), plugin.fileName).delete()
        cache = null
        if (plugin.source == PluginSource.GENERATED) {
            val ids = generatedIds(context).toMutableSet()
            if (ids.remove(plugin.id)) {
                com.luminaauth.store.CrossPrefs.of(context, PREFS)
                    .edit().putStringSet(KEY_GENERATED, ids).apply()
            }
        }
        com.luminaauth.LogBuffer.add("PLUGIN", "delete id=${plugin.id}")
    }

    private fun isGeneratedByDescription(desc: String): Boolean {
        val d = desc.trim()
        return d == "一键探测自动生成" || d == "手动地址生成" || d == "由导入会话自动生成" ||
            d.endsWith("自动生成") && (d.contains("探测") || d.contains("会话") || d.contains("手动地址"))
    }

    private fun rememberGenerated(context: Context, id: String) {
        val ids = generatedIds(context).toMutableSet()
        if (ids.add(id)) {
            com.luminaauth.store.CrossPrefs.of(context, PREFS)
                .edit().putStringSet(KEY_GENERATED, ids).apply()
        }
    }

    private fun generatedIds(context: Context): Set<String> =
        com.luminaauth.store.CrossPrefs.of(context, PREFS)
            .getStringSet(KEY_GENERATED, emptySet())?.toSet() ?: emptySet()

    // ---------------- internals ----------------

    private fun writeEncryptedPlugin(context: Context, target: File, yamlText: String) {
        val encrypted = SecureStorage.encryptText(context, yamlText, pluginAad(target.name))
            ?: throw IOException("plugin_encrypt_failed")
        val dir = target.parentFile ?: throw IOException("plugin_dir_unavailable")
        if (!dir.exists() && !dir.mkdirs()) throw IOException("plugin_dir_unavailable")
        val tmp = File(dir, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.writeText(encrypted, Charsets.UTF_8)
            cache = null
            try {
                Files.move(
                    tmp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun externalDir(context: Context): File {
        val dir = context.getExternalFilesDir(PLUGIN_DIR)
        if (dir != null && !dir.exists()) dir.mkdirs()
        return dir ?: File(context.filesDir, PLUGIN_DIR).apply { if (!exists()) mkdirs() }
    }

    private fun isPluginFileName(name: String): Boolean =
        name.endsWith(".plugin.yaml") || name.endsWith(".plugin.yml")

    private fun sanitizeFileName(name: String): String {
        val base = name.substringBeforeLast('/').substringAfterLast('/')
        val cleaned = base.map { if (it.isLetterOrDigit() || it in "._-") it else '_' }.joinToString("")
        return cleaned.trim('.').ifEmpty { "imported.plugin.yaml" }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
        } catch (e: Exception) {
            null
        }
    }
}
