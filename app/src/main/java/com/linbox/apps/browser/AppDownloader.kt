package com.linbox.apps.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.linbox.LinBoxApp
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ===========================================================================
// v1.3.0：应用内下载引擎（用户："下载为何调用的是自带浏览器？用我的项目
// 浏览器直接下载啊，加入下载进度条在手机状态栏"）
// ===========================================================================

/**
 * 应用内 HTTP 下载引擎 + 状态栏进度通知，整体替换系统 DownloadManager：
 *
 * - **全程应用内**：HttpURLConnection 直连（Cookie/Referer/UA 转发，登录态
 *   可用），不再经 DownloadManager —— 完成通知由本应用发出、点击直接
 *   FileProvider 打开文件（chooser 选应用），不再跳系统下载器/自带浏览器；
 * - **状态栏进度条**：下载中通知 setProgress（大小已知显示百分比与
 *   "已下载/总大小"，未知显示不确定进度），可从通知「取消」或划掉即取消；
 * - **落盘**：下载到 cacheDir 临时文件 → 完成后 [BrowserDownloads.saveTempFileTo]
 *   三级回退（公共 Downloads 直写 → MediaStore.Downloads → 应用专属目录），
 *   支持 `Download/<subdir>/…` 子目录（资源嗅探批量下载保留站点目录结构）；
 * - **限并发**：最多 3 个并行下载，其余排队（批量嗅探下载不冲垮网络）。
 */
object AppDownloader {

    private const val CHANNEL_ID = "linbox_downloads"
    private const val ACTION_CANCEL = "com.linbox.browser.ACTION_CANCEL_DOWNLOAD"

    /** 通知 id（>0；0 会显示不出来）。 */
    private val nextId = AtomicInteger(1)

    enum class Status { QUEUED, CONNECTING, DOWNLOADING, SAVING, CANCELLING, COMPLETED, FAILED, CANCELLED }

    data class Task(
        val id: Int,
        val filename: String,
        val status: Status = Status.QUEUED,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = -1L,
        val detail: String = "",
        val destination: String? = null
    ) {
        val terminal: Boolean get() = status in setOf(Status.COMPLETED, Status.FAILED, Status.CANCELLED)
        val canCancel: Boolean get() = status in setOf(Status.QUEUED, Status.CONNECTING, Status.DOWNLOADING)
    }

    private class Control {
        val cancelled = AtomicBoolean(false)
        var connection: HttpURLConnection? = null // guarded by taskLock
    }

    private const val HISTORY_LIMIT = 100
    private val taskLock = Any()
    private val records = linkedMapOf<Int, Task>()
    private val active = mutableMapOf<Int, Control>()
    private val mutableTasks = MutableStateFlow<List<Task>>(emptyList())
    val tasks: StateFlow<List<Task>> = mutableTasks.asStateFlow()

    /** Must hold taskLock; trim terminal history only, never queued/running work. */
    private fun publishLocked() {
        val obsolete = records.values.filter { it.terminal }.dropLast(HISTORY_LIMIT).map { it.id }
        obsolete.forEach { records.remove(it) }
        mutableTasks.value = records.values.toList().asReversed()
    }

    private fun updateTask(id: Int, change: (Task) -> Task) = synchronized(taskLock) {
        records[id]?.takeUnless { it.terminal || it.status == Status.CANCELLING }?.let {
            records[id] = change(it)
            publishLocked()
        }
    }

    private fun finishTask(id: Int, status: Status, detail: String = "", destination: String? = null) = synchronized(taskLock) {
        records[id]?.let { records[id] = it.copy(status = status, detail = detail, destination = destination) }
        active.remove(id)
        publishLocked()
    }

    /** Removes history from the list only; downloaded files and active work are untouched. */
    fun clearFinished() = synchronized(taskLock) {
        records.entries.removeAll { it.value.terminal }
        publishLocked()
    }

    /** 下载线程池：3 并发（批量嗅探限流）。 */
    private val pool: ExecutorService = Executors.newFixedThreadPool(3)

    /** 单个下载任务描述（[BrowserDownloads.startConfirmed] 与嗅探批量共用）。 */
    data class Job(
        val url: String,
        val filename: String,
        val mime: String?,
        val userAgent: String?,
        val cookie: String?,
        val referer: String?,
        /** 落盘子目录（空 = Download 根；嗅探批量 = Sniffer/<host>/<dir>）。 */
        val subdir: String = "",
        val apeListing: String? = null
    )

    /** Allocate the public handle before entering the worker queue. */
    fun enqueue(job: Job) {
        val id = nextId.incrementAndGet()
        val control = Control()
        synchronized(taskLock) {
            active[id] = control
            records[id] = Task(id, job.filename)
            publishLocked()
        }
        try {
            pool.execute { run(job, id, control) }
        } catch (e: Exception) {
            finishTask(id, Status.FAILED, e.message ?: "无法加入下载队列")
        }
    }

    fun enqueueAll(jobs: List<Job>) {
        jobs.forEach { enqueue(it) }
    }

    private fun run(originalJob: Job, id: Int, control: Control) {
        if (control.cancelled.get()) {
            synchronized(taskLock) { active.remove(id) }
            return
        }
        val ctx = LinBoxApp.get()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel(nm)
        val tmp = File(ctx.cacheDir, "appdl_${System.currentTimeMillis()}_${id}.tmp")
        val cancelPi = PendingIntent.getBroadcast(ctx, id,
            Intent(ctx, DownloadCancelReceiver::class.java).setAction(ACTION_CANCEL).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        var job = originalJob
        var retried = false
        var lastNotify = 0L
        fun checkCancelled() { if (control.cancelled.get()) throw InterruptedException() }
        fun progress(done: Long, total: Long, force: Boolean = false) {
            checkCancelled()
            val now = System.currentTimeMillis()
            if (!force && now - lastNotify < 400 && !(done >= total && total > 0)) return
            lastNotify = now
            updateTask(id) { it.copy(status = if (done > 0) Status.DOWNLOADING else Status.CONNECTING,
                downloadedBytes = done, totalBytes = total) }
            val text = when {
                total > 0 -> "${BrowserDownloads.fmtBytes(done)} / ${BrowserDownloads.fmtBytes(total)}"
                done > 0 -> BrowserDownloads.fmtBytes(done)
                else -> "连接中…"
            }
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(job.filename)
                .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(if (total > 0) 100 else 0,
                    if (total > 0) ((done.toDouble() / total * 100).toInt().coerceIn(0, 100)) else 0, total <= 0)
                .addAction(android.R.drawable.ic_delete, "取消", cancelPi).setDeleteIntent(cancelPi).build()
            // Serialize with cancellation so a progress notification cannot reappear after cancel.
            synchronized(taskLock) { if (!control.cancelled.get()) runCatching { nm.notify(id, n) } }
        }
        try {
            while (true) {
                var connection: HttpURLConnection? = null
                try {
                    checkCancelled()
                    progress(0, -1, force = true)
                    val conn = open(job.url, job, control).also { connection = it }
                    checkCancelled()
                    val total = runCatching { conn.contentLengthLong }.getOrDefault(-1L)
                    if (total == 0L) throw IllegalStateException("空文件")
                    val responseMime = conn.contentType?.substringBefore(';')?.trim()
                    val mime = responseMime?.takeUnless { it.equals("application/octet-stream", true) }
                        ?: job.mime?.takeUnless { it.equals("application/octet-stream", true) }
                        ?: BrowserDownloads.mimeForUrl(job.url)
                    val filename = BrowserDownloads.ensureExtension(job.filename, mime, conn.getHeaderField("Content-Disposition"), job.url)
                    if (filename.endsWith(".ape", true) && responseMime.equals("text/html", true)) {
                        throw IllegalStateException("链接返回了网页，请在 LinBrowser 中打开分享页后下载")
                    }
                    updateTask(id) { it.copy(filename = filename, totalBytes = total, status = Status.DOWNLOADING) }
                    var done = 0L
                    conn.inputStream.use { ins: InputStream ->
                        FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                checkCancelled()
                                val count = ins.read(buf)
                                if (count < 0) break
                                out.write(buf, 0, count)
                                done += count
                                progress(done, total)
                            }
                            out.flush()
                        }
                    }
                    checkCancelled()
                    if (tmp.length() <= 0L) throw IllegalStateException("空文件")
                    if (total > 0 && done < total) throw IllegalStateException("连接中断（$done/$total）")
                    // Saving is a commit boundary: cancellation wins before it, then the UI disables cancel.
                    synchronized(taskLock) {
                        checkCancelled()
                        records[id]?.let { records[id] = it.copy(status = Status.SAVING, downloadedBytes = done, totalBytes = total) }
                        publishLocked()
                    }
                    val saved = BrowserDownloads.saveTempFileTo(ctx, tmp, filename, mime, job.subdir)
                    if (saved == null) {
                        tmp.delete()
                        finishTask(id, Status.FAILED, "存储不可用")
                        runCatching { notifyFailed(nm, id, filename, "存储不可用") }
                    } else {
                        com.winoid.desktop.ApeDownloads.completed(ctx, saved, done, job.apeListing)
                        finishTask(id, Status.COMPLETED, destination = saved.display)
                        runCatching { notifyDone(nm, id, filename, saved) }
                    }
                    return
                } catch (e: Exception) {
                    tmp.delete()
                    if (control.cancelled.get() || e is InterruptedException) {
                        finishTask(id, Status.CANCELLED)
                        runCatching { nm.cancel(id) }
                        BrowserDownloads.toast(ctx, "已取消：${job.filename}")
                        return
                    }
                    // A single HTTPS retry shares the same handle, history row and cancellation token.
                    if (!retried && job.url.startsWith("http://") && e !is IllegalStateException) {
                        retried = true
                        job = job.copy(url = "https://" + job.url.substring(7))
                        updateTask(id) { it.copy(status = Status.CONNECTING, downloadedBytes = 0, totalBytes = -1, detail = "正在尝试 HTTPS") }
                    } else {
                        val reason = (e.message ?: e.javaClass.simpleName).take(100)
                        finishTask(id, Status.FAILED, reason)
                        runCatching { notifyFailed(nm, id, job.filename, reason) }
                        return
                    }
                } finally {
                    runCatching { connection?.disconnect() }
                    synchronized(taskLock) { control.connection = null }
                }
            }
        } finally {
            tmp.delete()
            synchronized(taskLock) { active.remove(id) }
        }
    }

    /** 打开连接：每一跳按目标完整 URL 取 Cookie，禁止 HTTPS 降级。 */
    private fun open(url: String, job: Job, control: Control): HttpURLConnection {
        var currentUrl = URL(url)
        repeat(8) {
            if (currentUrl.protocol !in setOf("http", "https")) {
                throw IllegalStateException("不支持的下载协议")
            }
            val conn = currentUrl.openConnection() as HttpURLConnection
            try {
                synchronized(taskLock) {
                    if (control.cancelled.get()) throw InterruptedException()
                    control.connection = conn
                }
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "*/*")
                conn.setRequestProperty("Accept-Encoding", "identity")
                job.userAgent?.let { conn.setRequestProperty("User-Agent", it) }
                // A Cookie header is already filtered for one URL. Reusing the
                // snapshot by host would leak Secure/Path-scoped cookies after
                // redirects (and when retrying an HTTP job as HTTPS).
                if (BrowserEngine.currentPreferences.acceptCookies) {
                    CookieManager.getInstance().getCookie(currentUrl.toExternalForm())
                        ?.takeIf { it.isNotBlank() }
                        ?.let { conn.setRequestProperty("Cookie", it) }
                }
                job.referer?.let { conn.setRequestProperty("Referer", it) }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw IllegalStateException("HTTP $code：缺少重定向地址")
                    val nextUrl = URL(currentUrl, location)
                    if (currentUrl.protocol == "https" && nextUrl.protocol != "https") {
                        throw IllegalStateException("已阻止 HTTPS 下载降级重定向")
                    }
                    conn.disconnect()
                    currentUrl = nextUrl
                    return@repeat
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                return conn
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    // ---- 通知 ----

    private fun ensureChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "文件下载", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "LinBrowser 应用内下载进度"
                    setShowBadge(false)
                }
            )
        }
    }

    /** 落盘结果（直写/应用目录 = File；MediaStore = content Uri）。 */
    data class Saved(val file: File?, val uri: Uri?, val display: String)

    private fun notifyDone(nm: NotificationManager, id: Int, name: String, saved: Saved) {
        val ctx = LinBoxApp.get()
        // 点击打开：FileProvider（直写 File / 应用专属目录）或 MediaStore uri
        val openUri: Uri? = when {
            saved.uri != null -> saved.uri
            saved.file != null -> runCatching {
                FileProvider.getUriForFile(
                    ctx, ctx.packageName + ".fileprovider", saved.file
                )
            }.getOrNull()
            else -> null
        }
        val openPi = if (openUri != null) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    openUri,
                    if (saved.file != null) {
                        BrowserDownloads.guessMime(name)
                    } else {
                        ctx.contentResolver.getType(openUri) ?: "application/octet-stream"
                    }
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                PendingIntent.getActivity(
                    ctx, id, Intent.createChooser(intent, "选择打开方式"),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }.getOrNull()
        } else null

        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("下载完成")
            .setContentText("${name} → ${saved.display}")
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .apply { openPi?.let { setContentIntent(it) } }
            .build()
        runCatching { nm.notify(id, n) }
        BrowserDownloads.toast(ctx, "下载完成：$name")
    }

    private fun notifyFailed(nm: NotificationManager, id: Int, name: String, reason: String) {
        val ctx = LinBoxApp.get()
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("下载失败")
            .setContentText("$name（$reason）")
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(id, n) }
        BrowserDownloads.toast(ctx, "下载失败：$name（$reason）")
    }

    /** 取消指定通知 id 的活跃下载（[DownloadCancelReceiver] 回调）。 */
    fun cancelById(id: Int) {
        val connection = synchronized(taskLock) {
            val task = records[id] ?: return
            if (!task.canCancel) return
            val control = active[id] ?: return
            control.cancelled.set(true)
            records[id] = task.copy(status = if (task.status == Status.QUEUED) Status.CANCELLED else Status.CANCELLING)
            publishLocked()
            control.connection
        }
        // Disconnect outside the state lock; readers and UI never wait on a network operation.
        if (connection != null) {
            kotlin.concurrent.thread(name = "download-cancel-$id", isDaemon = true) { runCatching { connection.disconnect() } }
        }
        val ctx = LinBoxApp.get()
        runCatching { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id) }
    }
}

/** 通知「取消」action / 划掉通知 → 取消下载。 */
class DownloadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        if (id > 0) AppDownloader.cancelById(id)
    }
}
