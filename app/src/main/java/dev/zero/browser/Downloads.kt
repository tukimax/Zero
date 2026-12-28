package dev.zero.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

object Downloads {
    const val ACTION_START = "dev.zero.browser.DL_START"
    const val ACTION_PAUSE = "dev.zero.browser.DL_PAUSE"
    const val ACTION_RESUME = "dev.zero.browser.DL_RESUME"
    const val ACTION_CANCEL = "dev.zero.browser.DL_CANCEL"
    const val ACTION_UPDATE = "dev.zero.browser.DL_UPDATE"
    const val EXTRA_ID = "id"
    const val EXTRA_DONE = "done"
    const val EXTRA_TOTAL = "total"
    const val EXTRA_STATUS = "status"
    const val EXTRA_SPEED = "speed"
    const val EXTRA_ETA = "eta"

    fun dir(c: Context): File =
        (c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(c.filesDir, "downloads")).also { it.mkdirs() }

    fun sanitizeName(name: String): String {
        var n = name.trim().replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1f]"), "_")
        if (n.isEmpty() || n == "." || n == "..") n = "download"
        if (n.length > 120) {
            val dot = n.lastIndexOf('.')
            n = if (dot > 0 && n.length - dot <= 12) n.substring(0, 120 - (n.length - dot)) + n.substring(dot) else n.substring(0, 120)
        }
        return n
    }

    fun uniqueFile(dir: File, name: String): File {
        val clean = sanitizeName(name)
        var f = File(dir, clean)
        if (!f.exists()) return f
        val dot = clean.lastIndexOf('.')
        val base = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        var i = 1
        while (true) {
            f = File(dir, "$base ($i)$ext")
            if (!f.exists()) return f
            i++
        }
    }

    fun guessMime(url: String, name: String?): String {
        val path = name ?: try { Uri.parse(url).path ?: "" } catch (_: Exception) { url }
        val ext = path.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mpd" -> "application/dash+xml"
            else -> "application/octet-stream"
        }
    }

    fun headersKey(id: Long) = "dl_h_$id"

    fun enqueue(
        c: Context,
        url: String,
        name: String? = null,
        mime: String? = null,
        userAgent: String? = null,
        cookie: String? = null,
        referer: String? = null
    ): Long {
        val db = Db(c)
        val d = dir(c)
        val guessed = name ?: URLUtil.guessFileName(url, null, mime)
        val file = uniqueFile(d, guessed)
        val m = mime?.takeIf { it.isNotBlank() } ?: guessMime(url, file.name)
        val id = try {
            db.addDownload(url, file.name, file.absolutePath, m)
        } finally { db.close() }
        val h = JSONObject()
        if (!userAgent.isNullOrEmpty()) h.put("ua", userAgent)
        if (!cookie.isNullOrEmpty()) h.put("cookie", cookie)
        if (!referer.isNullOrEmpty()) h.put("referer", referer)
        c.zeroPrefs.edit().putString(headersKey(id), h.toString()).apply()
        sendAction(c, ACTION_START, id, foreground = true)
        return id
    }

    fun sendAction(c: Context, action: String, id: Long, foreground: Boolean = false) {
        val i = Intent(c, DownloadService::class.java).setAction(action).putExtra(EXTRA_ID, id)
        try {
            if (foreground && Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        } catch (_: Exception) {
            try { c.startService(i) } catch (err: Exception) { ZLog.w("Downloads", "Error in sendAction", err) }
        }
    }

    fun pause(c: Context, id: Long) {
        sendAction(c, ACTION_PAUSE, id)
    }

    fun resume(c: Context, id: Long) {
        sendAction(c, ACTION_RESUME, id, foreground = true)
    }

    fun start(c: Context, id: Long) {
        sendAction(c, ACTION_START, id, foreground = true)
    }

    fun delete(c: Context, id: Long, file: File?) {
        sendAction(c, ACTION_CANCEL, id)
        try { file?.delete() } catch (err: Exception) { ZLog.w("Downloads", "Error in delete", err) }
        val db = Db(c)
        try { db.deleteDownload(id) } finally { db.close() }
        c.zeroPrefs.edit().remove(headersKey(id)).apply()
    }

    fun headers(c: Context, id: Long): JSONObject = try {
        JSONObject(c.zeroPrefs.getString(headersKey(id), "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }
}

class DownloadService : Service() {
    private inner class Flags {
        val pause = AtomicBoolean(false)
        val cancel = AtomicBoolean(false)
    }

    private val workers = ConcurrentHashMap<Long, Flags>()
    private val lastProgress = ConcurrentHashMap<Long, String>()
    private val db by lazy { Db(this) }

    companion object {
        private const val CHANNEL = "zero_downloads"
        private const val NOTIF_ID = 7101
        val activeIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Download progress and background downloads"
                    }
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(Downloads.EXTRA_ID, -1L) ?: -1L
        when (intent?.action) {
            Downloads.ACTION_START -> if (id >= 0) startWorker(id)
            Downloads.ACTION_RESUME -> if (id >= 0) startWorker(id)
            Downloads.ACTION_PAUSE -> if (id >= 0) pauseWorker(id)
            Downloads.ACTION_CANCEL -> if (id >= 0) cancelWorker(id)
        }
        return START_NOT_STICKY
    }

    private fun ensureForeground() {
        try {
            startForeground(NOTIF_ID, buildNotification())
        } catch (err: Exception) { ZLog.w("Downloads", "Error in ensureForeground", err) }
    }

    private fun buildNotification(): Notification {
        val count = workers.size
        val title = if (count > 1) "Downloading $count files" else "Downloading"
        val text = lastProgress.values.lastOrNull() ?: "Preparing download…"
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(R.drawable.ic_fg)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    private fun refreshNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (workers.isEmpty()) {
                nm.cancel(NOTIF_ID)
            } else {
                nm.notify(NOTIF_ID, buildNotification())
            }
        } catch (err: Exception) { ZLog.w("Downloads", "Error in refreshNotification", err) }
    }

    private fun startWorker(id: Long) {
        if (workers.containsKey(id)) return
        val item = db.getDownload(id) ?: return
        if (item.status == DownloadStatus.DONE) return
        val f = Flags()
        workers[id] = f
        activeIds.add(id)
        ensureForeground()
        lastProgress[id] = "Starting ${item.name}"
        refreshNotification()
        thread(name = "zero-dl-$id") { runDownload(id, f) }
    }

    private fun pauseWorker(id: Long) {
        workers[id]?.pause?.set(true)
    }

    private fun cancelWorker(id: Long) {
        val f = workers[id]
        if (f != null) {
            f.cancel.set(true)
        } else {
            activeIds.remove(id)
            if (workers.isEmpty()) {
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }

    private data class ConnResult(val con: HttpURLConnection, val code: Int)

    private fun openWithRedirects(startUrl: String, headers: JSONObject, rangeStart: Long): ConnResult {
        var current = startUrl
        for (i in 0 until 6) {
            val con = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 30000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", headers.optString("ua", "Mozilla/5.0 (Linux; Android) Zero Browser"))
                headers.optString("cookie").takeIf { it.isNotEmpty() }?.let { setRequestProperty("Cookie", it) }
                headers.optString("referer").takeIf { it.isNotEmpty() }?.let { setRequestProperty("Referer", it) }
                if (rangeStart > 0) setRequestProperty("Range", "bytes=$rangeStart-")
            }
            val code = con.responseCode
            if (code in 300..399) {
                val loc = con.getHeaderField("Location")
                if (!loc.isNullOrEmpty()) {
                    current = URL(URL(current), loc).toString()
                    con.disconnect()
                    continue
                }
            }
            return ConnResult(con, code)
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun runDownload(id: Long, f: Flags) {
        var file: File? = null
        var done = 0L
        var total = 0L
        try {
            val item = db.getDownload(id) ?: return
            file = File(item.path)
            file.parentFile?.mkdirs()
            var existing = if (file.exists()) file.length() else 0L
            val headers = Downloads.headers(this, id)
            db.updateDownloadStatus(id, DownloadStatus.RUNNING)
            broadcast(id, existing, item.total, DownloadStatus.RUNNING, 0, 0)
            val res = openWithRedirects(item.url, headers, existing)
            val con = res.con
            if (res.code != 200 && res.code != 206) {
                con.disconnect()
                throw IllegalStateException("HTTP ${res.code}")
            }
            val append = if (res.code == 206 && existing > 0) true else false
            if (!append) {
                existing = 0
                file.delete()
            }
            done = existing
            val cl = con.contentLengthLong
            total = if (cl > 0) (if (append) existing + cl else cl) else 0L
            db.updateDownloadProgress(id, done, total, DownloadStatus.RUNNING)
            broadcast(id, done, total, DownloadStatus.RUNNING, 0, 0)
            con.inputStream.use { input ->
                FileOutputStream(file, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastTime = System.currentTimeMillis()
                    var lastBytes = done
                    var lastDb = 0L
                    while (true) {
                        if (f.cancel.get()) return
                        if (f.pause.get()) {
                            out.flush()
                            db.updateDownloadProgress(id, done, total, DownloadStatus.PAUSED)
                            broadcast(id, done, total, DownloadStatus.PAUSED, 0, 0)
                            lastProgress[id] = "Paused ${item.name}"
                            return
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastTime >= 500) {
                            val dt = (now - lastTime) / 1000.0
                            val speed = ((done - lastBytes) / dt).toLong().coerceAtLeast(0)
                            val eta = if (speed > 0 && total > 0) ((total - done) / speed).coerceAtLeast(0) else 0
                            broadcast(id, done, total, DownloadStatus.RUNNING, speed, eta)
                            lastTime = now; lastBytes = done
                            if (now - lastDb >= 1000) {
                                db.updateDownloadProgress(id, done, total, DownloadStatus.RUNNING)
                                lastDb = now
                            }
                            lastProgress[id] = "${item.name} • ${done * 100 / (if (total > 0) total else done.coerceAtLeast(1))}%"
                            refreshNotification()
                        }
                    }
                    out.flush()
                }
            }
            if (f.cancel.get()) return
            if (total <= 0) total = done
            db.updateDownloadProgress(id, done, total, DownloadStatus.DONE)
            broadcast(id, done, total, DownloadStatus.DONE, 0, 0)
            lastProgress.remove(id)
            notifyComplete(item.name, id)
        } catch (t: Throwable) {
            if (f.cancel.get()) return
            if (f.pause.get()) {
                db.updateDownloadProgress(id, done, total, DownloadStatus.PAUSED)
                broadcast(id, done, total, DownloadStatus.PAUSED, 0, 0)
            } else {
                db.updateDownloadProgress(id, done, total, DownloadStatus.FAILED)
                broadcast(id, done, total, DownloadStatus.FAILED, 0, 0)
            }
        } finally {
            workers.remove(id)
            activeIds.remove(id)
            lastProgress.remove(id)
            if (workers.isEmpty()) {
                stopForegroundCompat()
                stopSelf()
            } else refreshNotification()
        }
    }

    private fun broadcast(id: Long, done: Long, total: Long, status: Int, speed: Long, eta: Long) {
        val i = Intent(Downloads.ACTION_UPDATE).setPackage(packageName)
            .putExtra(Downloads.EXTRA_ID, id)
            .putExtra(Downloads.EXTRA_DONE, done)
            .putExtra(Downloads.EXTRA_TOTAL, total)
            .putExtra(Downloads.EXTRA_STATUS, status)
            .putExtra(Downloads.EXTRA_SPEED, speed)
            .putExtra(Downloads.EXTRA_ETA, eta)
        sendBroadcast(i)
    }

    private fun notifyComplete(name: String, id: Long) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val item = db.getDownload(id)
            val intent = Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val open = PendingIntent.getActivity(this, id.toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
            val n = b.setSmallIcon(R.drawable.ic_fg)
                .setContentTitle("Download complete")
                .setContentText(name)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            if (item != null) {
                nm.notify(7200 + (id % 1000).toInt(), n)
            } else nm.notify(name.hashCode(), n)
        } catch (err: Exception) { ZLog.w("Downloads", "Error in notifyComplete", err) }
    }

    override fun onDestroy() {
        workers.values.forEach { it.cancel.set(true) }
        super.onDestroy()
    }
}
