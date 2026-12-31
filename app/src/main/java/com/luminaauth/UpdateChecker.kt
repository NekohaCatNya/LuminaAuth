// 应用内更新：查 GitHub Releases 最新版 → 自研 32 并发 Range 分片下载器 → 唤起系统安装器 → 启动时清理残留
package com.luminaauth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val SHARD_THREADS = 32
private const val MIN_CHUNK_BYTES = 128L * 1024L
private const val TARGET_CHUNKS = 64
private const val MAX_ATTEMPTS = 5
private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 15_000
private const val PROGRESS_INTERVAL_MS = 80L
private const val UA = "LuminaAuth-Updater/1.0"
private const val MAX_DOWNLOAD_BYTES = 512L * 1024L * 1024L

object UpdateChecker {
    const val REPO = "NekohaCatNya/LuminaAuth"
    const val REPO_URL = "https://github.com/$REPO"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val API_RELEASES = "https://api.github.com/repos/$REPO/releases?per_page=30"

    enum class Channel { Stable, Prerelease }

    sealed interface CheckResult {
        data class Success(val release: Release, val updateAvailable: Boolean) : CheckResult
        data object NotFound : CheckResult
        data object Failed : CheckResult
    }

    private val downloadLock = Any()

    @Volatile
    private var activeJob: DownloadJob? = null

    data class Release(
        val version: String,
        val apkUrl: String,
        val size: Long,
        val vc: Long = 0,
        val body: String = "",
        val sha256: String = "",
    )

    /** 查最新正式版；返回 null 表示已是最新或没找到可安装的 apk 资源。 */
    suspend fun checkLatest(context: Context, currentVersion: String, currentVc: Long = 0): Release? {
        val result = checkChannel(context, currentVersion, currentVc, Channel.Stable)
        return (result as? CheckResult.Success)?.takeIf { it.updateAvailable }?.release
    }

    /**
     * 检查指定通道的最新版本：
     * - [Channel.Stable] 走 GitHub `/releases/latest`，只认正式版；
     * - [Channel.Prerelease] 拉最新一页 Releases，从中挑版本号/VersionCode 最高的预发布版本。
     */
    suspend fun checkChannel(
        context: Context,
        currentVersion: String,
        currentVc: Long = 0,
        channel: Channel = Channel.Stable,
    ): CheckResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val apiUrl = when (channel) {
                Channel.Stable -> API_LATEST
                Channel.Prerelease -> API_RELEASES
            }
            conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "LuminaAuth-App")
                connectTimeout = 15000
                readTimeout = 15000
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            if (code == 404) return@withContext CheckResult.NotFound
            if (code != 200) return@withContext CheckResult.Failed
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = when (channel) {
                Channel.Stable -> JSONObject(body)
                Channel.Prerelease -> pickLatestPrerelease(JSONArray(body))
                    ?: return@withContext CheckResult.NotFound
            }
            val release = parseRelease(context, json) ?: return@withContext CheckResult.NotFound
            val update = isNewer(release.version, currentVersion, release.vc, currentVc)
            CheckResult.Success(release, update)
        } catch (_: Throwable) {
            CheckResult.Failed
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseTag(rawTag: String): Pair<String, Long> {
        val clean = rawTag.removePrefix("v").removePrefix("V").trim()
        val version = clean.substringBefore('-').trim()
        val vc = Regex("vc(\\d+)", RegexOption.IGNORE_CASE)
            .find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return version to vc
    }

    private fun pickLatestPrerelease(arr: JSONArray): JSONObject? {
        var best: JSONObject? = null
        var bestVersion = ""
        var bestVc = 0L
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optBoolean("draft", false)) continue
            if (!item.optBoolean("prerelease", false)) continue
            val rawTag = item.optString("tag_name")
            if (rawTag.isBlank()) continue
            val (version, vc) = parseTag(rawTag)
            if (version.isEmpty()) continue
            if (best == null || isPrereleaseNewer(version, vc, bestVersion, bestVc)) {
                best = item
                bestVersion = version
                bestVc = vc
            }
        }
        return best
    }

    private fun isPrereleaseNewer(version: String, vc: Long, bestVersion: String, bestVc: Long): Boolean {
        if (isNewer(version, bestVersion, vc, bestVc)) return true
        if (isNewer(bestVersion, version, bestVc, vc)) return false
        return vc > bestVc
    }

    private fun parseRelease(context: Context, json: JSONObject): Release? {
        val (tag, tagVc) = parseTag(json.optString("tag_name"))
        if (tag.isEmpty()) return null
        val releaseBody = json.optString("body").trim()
        val assets = json.optJSONArray("assets") ?: return null
        // 多架构发行版：必须挑与自身架构一致的包，否则装上去跑不起来
        val ownAbi = AppAbi.ownAbi(context)
        val urls = ArrayList<String>(assets.length())
        for (i in 0 until assets.length()) {
            val u = assets.getJSONObject(i).optString("browser_download_url")
            if (u.endsWith(".apk", ignoreCase = true)) urls.add(u)
        }
        val apkUrl = pickApk(urls, ownAbi) ?: return null
        var size = 0L
        var sha256 = ""
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("browser_download_url") == apkUrl) {
                size = a.optLong("size")
                sha256 = parseSha256Digest(a.optString("digest"))
                break
            }
        }
        LogBuffer.add("UPD", "asset abi=${ownAbi ?: "universal"} -> ${apkUrl.substringAfterLast('/')} sha256=${if (sha256.isEmpty()) "missing" else "ok"}")
        return Release(tag, apkUrl, size, tagVc, releaseBody, sha256)
    }

    /**
     * 选包优先级：与自身 ABI 完全匹配的分架构包 → universal 整合包 → 旧版无后缀的单一 apk。
     * ownAbi 为 null 表示自身就是整合包，直接优先 universal。
     */
    private fun pickApk(urls: List<String>, ownAbi: String?): String? {
        if (urls.isEmpty()) return null
        if (ownAbi != null) {
            urls.firstOrNull { it.endsWith("-$ownAbi.apk", ignoreCase = true) }?.let { return it }
        }
        urls.firstOrNull { it.endsWith("-universal.apk", ignoreCase = true) }?.let { return it }
        // 旧发行版只有一个不带架构后缀的 apk
        urls.firstOrNull { it.endsWith("-release.apk", ignoreCase = true) }?.let { return it }
        return urls.firstOrNull()
    }

    private fun isNewer(tag: String, current: String, tagVc: Long, currentVc: Long): Boolean {
        val tp = tag.split(".").mapNotNull { it.toIntOrNull() }
        val cp = current.split(".").mapNotNull { it.toIntOrNull() }
        val n = maxOf(tp.size, cp.size)
        for (i in 0 until n) {
            val t = tp.getOrElse(i) { 0 }
            val c = cp.getOrElse(i) { 0 }
            if (t > c) return true
            if (t < c) return false
        }
        if (tagVc > 0 && currentVc > 0 && tagVc > currentVc) return true
        return false
    }

    /**
     * 下载更新 APK：
     * - 手动解析 GitHub Release 重定向，得到 release-assets 直链后用 Range 分片；
     * - 最多 32 路并发连接，文件切成约 64 块（每块不小于 128KB），单块断线只重试该块剩余区间；
     * - 线程池只在下载期间存在，完成/失败/被新任务抢占即全部关闭，不再常驻额外下载进程和线程；
     * - 下载到独立 .part 临时文件，校验文件长度和 Release 提供的 SHA-256 后再原子改名成目标文件，避免旧任务覆盖新任务。
     * 回调都在主线程触发。
     */
    fun startDownload(
        url: String,
        dest: File,
        onProgress: (done: Long, total: Long) -> Unit,
        onDone: (File) -> Unit,
        onError: (Throwable) -> Unit,
        expectedSize: Long = 0L,
        expectedSha256: String = "",
    ): Int {
        dest.absoluteFile.parentFile?.mkdirs()
        val job: DownloadJob
        synchronized(downloadLock) {
            activeJob?.cancel()
            if (dest.exists()) dest.delete()
            job = DownloadJob(
                url = url,
                dest = dest,
                onProgress = onProgress,
                onDone = onDone,
                onError = onError,
                expectedSize = expectedSize.coerceAtLeast(0L),
                expectedSha256 = expectedSha256.trim().lowercase(),
                isCurrent = { target -> activeJob === target },
                clearCurrent = { target ->
                    synchronized(downloadLock) {
                        if (activeJob === target) activeJob = null
                    }
                },
                commit = { target, src, dst ->
                    synchronized(downloadLock) {
                        if (activeJob !== target || target.cancelled) {
                            false
                        } else {
                            if (dst.exists()) dst.delete()
                            src.renameTo(dst)
                        }
                    }
                },
            )
            activeJob = job
        }
        job.start()
        return 1
    }

    /** 唤起系统安装器；安装器读取完之前不能删文件，残留 APK 在下次 App 启动时清理 */
    fun install(context: Context, file: File) {
        val uri: Uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /** 清理上次更新残留的 APK 和中断的分片临时文件（在 App 启动时调用） */
    fun cleanupStale(context: Context) {
        try {
            val dirs = listOfNotNull(context.externalCacheDir, context.cacheDir)
            dirs.forEach { d ->
                d.listFiles()?.forEach { f ->
                    if (f.isFile && (f.name == "update.apk" ||
                            (f.name.startsWith("update.apk.") && f.name.endsWith(".part")))
                    ) {
                        f.delete()
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }
}

/**
 * 自研 Range 分片下载任务。回调都由主线程 Handler 派发；被新任务抢占后旧任务不再回调，
 * 只清理自己的 .part 临时文件，绝不会碰到新任务文件或目标 APK。
 */
private class DownloadJob(
    private val url: String,
    private val dest: File,
    private val onProgress: (Long, Long) -> Unit,
    private val onDone: (File) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val expectedSize: Long,
    private val expectedSha256: String,
    private val isCurrent: (DownloadJob) -> Boolean,
    private val clearCurrent: (DownloadJob) -> Unit,
    private val commit: (DownloadJob, File, File) -> Boolean,
) {
    @Volatile
    var cancelled: Boolean = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private val connections = Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())
    private val bytes = AtomicLong(0L)

    @Volatile
    private var totalBytes = 0L

    private var lastReportAt = 0L
    private var thread: Thread? = null
    private val work = File(
        dest.absoluteFile.parentFile ?: File("."),
        "${dest.name}.${UUID.randomUUID().toString().take(8)}.part",
    )

    fun start() {
        val t = Thread({ runJob() }, "lumina-update")
        t.isDaemon = true
        thread = t
        t.start()
    }

    fun cancel() {
        cancelled = true
        closeConnections()
        thread?.interrupt()
        runCatching { work.delete() }
    }

    fun checkActive() {
        if (cancelled) throw CancelledException()
    }

    fun openConnection(target: String): HttpURLConnection {
        val conn = (URL(target).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Accept-Encoding", "identity")
        }
        connections.add(conn)
        if (cancelled) {
            releaseConnection(conn)
            throw CancelledException()
        }
        return conn
    }

    fun releaseConnection(conn: HttpURLConnection?) {
        if (conn == null) return
        connections.remove(conn)
        runCatching { conn.disconnect() }
    }

    fun closeConnections() {
        val snapshot = connections.toTypedArray()
        for (conn in snapshot) {
            connections.remove(conn)
            runCatching { conn.disconnect() }
        }
    }

    fun addBytes(n: Long) {
        val done = bytes.addAndGet(n)
        reportProgress(done, force = false)
    }

    fun resetBytes() {
        bytes.set(0L)
        reportProgress(0L, force = true)
    }

    fun updateTotal(v: Long) {
        if (v > 0L && totalBytes != v) {
            totalBytes = v
            reportProgress(bytes.get(), force = true)
        }
    }

    fun reportProgress(done: Long, force: Boolean) {
        val self = this
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastReportAt < PROGRESS_INTERVAL_MS) return
            lastReportAt = now
            val total = totalBytes
            main.post {
                if (isCurrent(self)) onProgress(done, total)
            }
        }
    }

    private fun runJob() {
        var raf: RandomAccessFile? = null
        var channel: FileChannel? = null
        try {
            checkActive()
            if (!isValidSha256(expectedSha256)) throw IOException("missing or invalid expected SHA-256")
            val probe = resolveFinalUrl(url, this)
            checkActive()
            val totalForJob = when {
                probe.total > 0L -> {
                    if (expectedSize > 0L && probe.total != expectedSize) {
                        throw IOException("remote size ${probe.total} != release size $expectedSize")
                    }
                    probe.total
                }
                expectedSize > 0L -> expectedSize
                else -> 0L
            }
            if (totalForJob > MAX_DOWNLOAD_BYTES) throw IOException("download too large: $totalForJob")
            totalBytes = totalForJob
            reportProgress(0L, force = true)

            val r = RandomAccessFile(work, "rw")
            raf = r
            r.setLength(0L)
            val ch = r.channel
            channel = ch
            if (probe.supportsRange && probe.total > 0L) {
                try {
                    downloadByRanges(probe.finalUrl, probe.total, ch, this)
                } catch (e: RangeIgnoredException) {
                    checkActive()
                    // 极少数节点不认 Range：退回单流重新下载当前完整文件。
                    ch.truncate(0L)
                    resetBytes()
                    downloadSingle(probe.finalUrl, totalForJob, ch, this)
                }
            } else {
                downloadSingle(probe.finalUrl, totalForJob, ch, this)
            }
            checkActive()
            if (!isCurrent(this)) throw CancelledException()
            ch.close()
            r.close()
            channel = null
            raf = null
            if (totalForJob > 0L && work.length() != totalForJob) {
                throw IOException("download size mismatch: ${work.length()} != $totalForJob")
            }
            val actualSha256 = sha256OfFile(work)
            if (actualSha256 != expectedSha256) {
                throw IOException("SHA-256 mismatch: expected=$expectedSha256 actual=$actualSha256")
            }
            // 与 startDownload 共用同一把锁提交：被新任务抢占的旧任务绝不能再改名覆盖目标 APK。
            if (!commit(this, work, dest)) throw CancelledException()
            reportProgress(totalForJob.coerceAtLeast(dest.length()), force = true)
            val self = this
            main.post {
                if (isCurrent(self)) {
                    clearCurrent(self)
                    onDone(dest)
                }
            }
        } catch (t: Throwable) {
            val self = this
            if (!cancelled) {
                main.post {
                    if (isCurrent(self)) {
                        clearCurrent(self)
                        runCatching { dest.delete() }
                        onError(t)
                    }
                }
            }
        } finally {
            runCatching { channel?.close() }
            runCatching { raf?.close() }
            runCatching { work.delete() }
        }
    }
}


private data class Probe(val finalUrl: String, val total: Long, val supportsRange: Boolean)

private class CancelledException : IOException("download cancelled")

private class RangeIgnoredException : IOException("server ignored Range")

private class HttpStatusException(val code: Int, val retryable: Boolean) : IOException("HTTP $code")

/** 手动跟随 301/302/307/308，拿到最终直链；同时用 Range: bytes=0-0 探测总长度和 Range 支持。 */
private fun resolveFinalUrl(url: String, job: DownloadJob): Probe {
    var current = url
    for (hop in 0 until 8) {
        job.checkActive()
        val currentUrl = URL(current)
        if (!currentUrl.protocol.equals("https", ignoreCase = true)) {
            throw IOException("only https download url is allowed")
        }
        var conn: HttpURLConnection? = null
        try {
            conn = job.openConnection(current)
            conn.requestMethod = "GET"
            conn.setRequestProperty("Range", "bytes=0-0")
            conn.connect()
            job.checkActive()
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                if (loc.isNullOrBlank()) throw IOException("redirect $code without Location")
                val next = URL(currentUrl, loc).toString()
                if (!URL(next).protocol.equals("https", ignoreCase = true)) {
                    throw IOException("non-https redirect is not allowed")
                }
                current = next
                continue
            }
            if (code == 206) {
                ensureIdentityEncoding(conn)
                val cr = parseContentRange(conn.getHeaderField("Content-Range"))
                    ?: throw IOException("probe response missing valid Content-Range")
                if (cr.start != 0L || cr.end != 0L || cr.total <= 0L) {
                    throw IOException("bad probe Content-Range: ${conn.getHeaderField("Content-Range")}")
                }
                if (cr.total > MAX_DOWNLOAD_BYTES) throw IOException("download too large: ${cr.total}")
                return Probe(current, cr.total, true)
            }
            if (code == 200) {
                ensureIdentityEncoding(conn)
                val total = conn.contentLengthLong
                if (total > MAX_DOWNLOAD_BYTES) throw IOException("download too large: $total")
                return Probe(current, total, false)
            }
            throw HttpStatusException(code, false)
        } finally {
            job.releaseConnection(conn)
        }
    }
    throw IOException("too many redirects")
}

private fun ensureIdentityEncoding(conn: HttpURLConnection) {
    val enc = conn.getHeaderField("Content-Encoding")?.trim()?.lowercase()
    if (!enc.isNullOrEmpty() && enc != "identity") {
        throw IOException("unexpected Content-Encoding: $enc")
    }
}

private data class ContentRange(val start: Long, val end: Long, val total: Long)

private fun parseContentRange(header: String?): ContentRange? {
    val h = header?.trim().orEmpty()
    if (!h.startsWith("bytes", ignoreCase = true)) return null
    val rest = h.substringAfter("bytes", "").trim()
    val slash = rest.indexOf('/')
    val dash = rest.indexOf('-')
    if (slash <= 0 || dash <= 0 || dash >= slash) return null
    val start = rest.substring(0, dash).trim().toLongOrNull() ?: return null
    val end = rest.substring(dash + 1, slash).trim().toLongOrNull() ?: return null
    val total = rest.substring(slash + 1).trim().toLongOrNull() ?: return null
    if (start < 0L || end < start || total <= end) return null
    return ContentRange(start, end, total)
}

private fun isValidSha256(value: String): Boolean {
    if (value.length != 64) return false
    for (c in value) {
        if (!((c in '0'..'9') || (c in 'a'..'f'))) return false
    }
    return true
}

private fun parseSha256Digest(raw: String): String {
    val v = raw.trim().lowercase()
    if (!v.startsWith("sha256:")) return ""
    val hex = v.removePrefix("sha256:").trim()
    return if (isValidSha256(hex)) hex else ""
}

private fun downloadByRanges(finalUrl: String, total: Long, channel: FileChannel, job: DownloadJob) {
    // 大文件切成约 64 块（每块不小于 128KB），最多 32 路并发；单块失败只补传该块剩余区间，不拖垮全部进度。
    val chunkSize = maxOf(MIN_CHUNK_BYTES, (total + TARGET_CHUNKS - 1L) / TARGET_CHUNKS)
    val chunkCount = ((total + chunkSize - 1L) / chunkSize).toInt().coerceAtLeast(1)
    val threadCount = minOf(SHARD_THREADS, chunkCount)
    val pool = Executors.newFixedThreadPool(threadCount) { runnable ->
        Thread(runnable, "lumina-update-shard").apply { isDaemon = true }
    }
    val firstError = AtomicReference<Throwable?>(null)
    try {
        for (i in 0 until chunkCount) {
            val start = i.toLong() * chunkSize
            val end = minOf(total, start + chunkSize) - 1L
            pool.execute {
                if (job.cancelled || firstError.get() != null) return@execute
                try {
                    downloadChunk(finalUrl, channel, start, end, total, job, firstError)
                } catch (t: Throwable) {
                    if (job.cancelled) return@execute
                    if (firstError.compareAndSet(null, t)) {
                        // 任一确定失败就关掉其他连接，避免整体卡在慢分片上继续等超时。
                        job.closeConnections()
                    }
                }
            }
        }
        pool.shutdown()
        while (!pool.awaitTermination(100L, TimeUnit.MILLISECONDS)) {
            job.checkActive()
            val err = firstError.get()
            if (err != null) {
                job.closeConnections()
                pool.shutdownNow()
                // 必须等所有分片线程真正退出，回退单流时才能安全 truncate 并复用同一个 FileChannel。
                while (!pool.awaitTermination(100L, TimeUnit.MILLISECONDS)) {
                    job.checkActive()
                }
                throw err
            }
        }
        job.checkActive()
        firstError.get()?.let { throw it }
    } catch (t: Throwable) {
        pool.shutdownNow()
        throw t
    }
}

private fun downloadChunk(
    url: String,
    channel: FileChannel,
    start: Long,
    end: Long,
    total: Long,
    job: DownloadJob,
    abort: AtomicReference<Throwable?>,
) {
    var pos = start
    var attempt = 0
    val buf = ByteArray(64 * 1024)
    while (pos <= end) {
        job.checkActive()
        if (abort.get() != null) throw CancelledException()
        attempt++
        var conn: HttpURLConnection? = null
        try {
            conn = job.openConnection(url)
            job.checkActive()
            conn.setRequestProperty("Range", "bytes=$pos-$end")
            conn.connect()
            val code = conn.responseCode
            if (code == 200) throw RangeIgnoredException()
            if (code != 206) {
                val retryable = code == 408 || code == 429 || code >= 500
                throw HttpStatusException(code, retryable)
            }
            ensureIdentityEncoding(conn)
            val expectedLen = end - pos + 1L
            val cr = parseContentRange(conn.getHeaderField("Content-Range"))
            if (cr == null || cr.start != pos || cr.end != end || cr.total != total) {
                throw IOException(
                    "bad Content-Range: ${conn.getHeaderField("Content-Range")} expected bytes $pos-$end/$total"
                )
            }
            val contentLength = conn.contentLengthLong
            if (contentLength >= 0L && contentLength != expectedLen) {
                throw IOException("bad Content-Length: $contentLength expected $expectedLen")
            }
            conn.inputStream.use { input ->
                while (pos <= end) {
                    job.checkActive()
                    if (abort.get() != null) throw CancelledException()
                    val want = minOf(buf.size.toLong(), end - pos + 1L).toInt()
                    val n = input.read(buf, 0, want)
                    if (n < 0) throw EOFException("unexpected EOF at $pos/$end")
                    if (n == 0) continue
                    writeFully(channel, buf, 0, n, pos)
                    pos += n
                    job.addBytes(n.toLong())
                }
            }
            return
        } catch (t: Throwable) {
            if (job.cancelled) throw CancelledException()
            if (abort.get() != null) throw CancelledException()
            if (t is RangeIgnoredException) throw t
            val retryable = t !is HttpStatusException || t.retryable
            if (!retryable || attempt >= MAX_ATTEMPTS) throw t
            try {
                Thread.sleep(250L * attempt)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancelledException()
            }
        } finally {
            job.releaseConnection(conn)
        }
    }
}

/** 单流兜底：服务器不支持 Range 或只返回 200 时使用，失败重试会从头开始。 */
private fun downloadSingle(url: String, expectedTotal: Long, channel: FileChannel, job: DownloadJob) {
    var attempt = 0
    val buf = ByteArray(64 * 1024)
    while (true) {
        job.checkActive()
        attempt++
        var conn: HttpURLConnection? = null
        try {
            conn = job.openConnection(url)
            job.checkActive()
            conn.connect()
            val code = conn.responseCode
            if (code != 200) {
                val retryable = code == 408 || code == 429 || code >= 500
                throw HttpStatusException(code, retryable)
            }
            ensureIdentityEncoding(conn)
            val len = conn.contentLengthLong
            if (len > MAX_DOWNLOAD_BYTES) throw IOException("download too large: $len")
            if (len > 0L && expectedTotal > 0L && len != expectedTotal) {
                throw IOException("remote size $len != expected size $expectedTotal")
            }
            if (len > 0L) job.updateTotal(len)
            val targetTotal = if (len > 0L) len else expectedTotal
            conn.inputStream.use { input ->
                var pos = 0L
                while (true) {
                    job.checkActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    if (targetTotal > 0L && pos + n > targetTotal) {
                        throw IOException("remote data exceeds expected size $targetTotal")
                    }
                    if (targetTotal <= 0L && pos + n > MAX_DOWNLOAD_BYTES) {
                        throw IOException("download too large")
                    }
                    writeFully(channel, buf, 0, n, pos)
                    pos += n
                    job.addBytes(n.toLong())
                }
                if (targetTotal > 0L && pos != targetTotal) {
                    throw EOFException("unexpected EOF at $pos/$targetTotal")
                }
            }
            return
        } catch (t: Throwable) {
            if (job.cancelled) throw CancelledException()
            val retryable = t !is HttpStatusException || t.retryable
            if (!retryable || attempt >= MAX_ATTEMPTS) throw t
            runCatching { channel.truncate(0L) }
            job.resetBytes()
            try {
                Thread.sleep(250L * attempt)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancelledException()
            }
        } finally {
            job.releaseConnection(conn)
        }
    }
}

private fun writeFully(channel: FileChannel, buf: ByteArray, off: Int, len: Int, pos: Long) {
    val b = ByteBuffer.wrap(buf, off, len)
    var p = pos
    while (b.hasRemaining()) {
        val wrote = channel.write(b, p)
        if (wrote <= 0) throw IOException("file write stalled")
        p += wrote
    }
}

private fun sha256OfFile(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) md.update(buf, 0, n)
        }
    }
    val digest = md.digest()
    val hex = "0123456789abcdef"
    val out = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        out[i * 2] = hex[v ushr 4]
        out[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(out)
}
