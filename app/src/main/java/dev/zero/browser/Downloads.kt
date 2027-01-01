package dev.zero.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class DownloadProgress(val done: Long, val total: Long, val status: Int, val speed: Long, val eta: Long)

object Downloads {
    const val ACTION_START = "dev.zero.browser.DL_START"
    const val ACTION_PAUSE = "dev.zero.browser.DL_PAUSE"
    const val ACTION_RESUME = "dev.zero.browser.DL_RESUME"
    const val ACTION_REDOWNLOAD = "dev.zero.browser.DL_REDOWNLOAD"
    const val ACTION_UPDATE = "dev.zero.browser.DL_UPDATE"
    const val EXTRA_ID = "id"
    const val EXTRA_DONE = "done"
    const val EXTRA_TOTAL = "total"
    const val EXTRA_STATUS = "status"
    const val EXTRA_SPEED = "speed"
    const val EXTRA_ETA = "eta"

    const val APP_DIR = "App downloads"
    private const val TREE = "download_tree"
    private const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val folderLock = Any()
    private val unsafeNameChars = Regex("[/\\\\:*?\"<>|\\x00-\\x1f\\x7f-\\x9f\u061c\u200e\u200f\u2028-\u202e\u2066-\u2069]")
    private val simpleMime = Regex("[\\w.+-]+/[\\w.+-]+")
    fun isContentPath(path: String) = path.startsWith("content://")

    fun locations() = if (Build.VERSION.SDK_INT >= 29) listOf("Download", "Download/Zero", APP_DIR) else listOf(APP_DIR)

    fun location(c: Context): String {
        val tree = c.zeroPrefs.prefString(TREE, "")
        if (isContentPath(tree)) return tree
        val choices = locations()
        val stored = c.zeroPrefs.prefString("download_dir", choices.first())
        return stored.takeIf { it in choices } ?: choices.first()
    }

    fun selectLocation(c: Context, value: String) = synchronized(folderLock) {
        val old = c.zeroPrefs.prefString(TREE, "")
        val ed = c.zeroPrefs.edit()
        if (isContentPath(value)) {
            val uri = Uri.parse(value)
            require(c.isExternalContent(uri) && DocumentsContract.isTreeUri(uri) && uri.pathSegments.size == 2 &&
                uri.encodedQuery == null && uri.encodedFragment == null)
            c.contentResolver.takePersistableUriPermission(uri, TREE_FLAGS)
            ed.putString(TREE, value)
        } else {
            require(value in locations())
            ed.remove(TREE).putString("download_dir", value)
        }
        check(ed.commit())
        if (old != value) releaseUnusedFolder(c, old)
    }

    /** A previous grant must survive until the last document in that tree is removed. */
    private fun releaseUnusedFolder(c: Context, path: String) {
        if (!isContentPath(path)) return
        try {
            val uri = Uri.parse(path)
            if (!DocumentsContract.isTreeUri(uri)) return
            val tree = DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority), DocumentsContract.getTreeDocumentId(uri))
            synchronized(folderLock) {
                if (tree.toString() != c.zeroPrefs.prefString(TREE, "") && !Db(c).use { it.hasDownloadInTree(tree.toString()) })
                    c.contentResolver.releasePersistableUriPermission(tree, TREE_FLAGS)
            }
        } catch (_: Exception) { ZLog.w("Downloads", "Could not release old folder grant") }
    }

    private fun validDocument(c: Context, parent: Uri, uri: Uri): Boolean {
        if (!c.isExternalContent(uri) || uri.encodedAuthority != parent.encodedAuthority ||
            !DocumentsContract.isTreeUri(uri) || uri.pathSegments.size != 4 ||
            uri.encodedQuery != null || uri.encodedFragment != null) return false
        val treeId = DocumentsContract.getTreeDocumentId(parent)
        return treeId == DocumentsContract.getTreeDocumentId(uri) && DocumentsContract.getDocumentId(uri) != treeId
    }

    private fun destination(c: Context, name: String, mime: String): Pair<String, String> {
        val folder = location(c)
        if (isContentPath(folder)) {
            val tree = Uri.parse(folder)
            require(c.isExternalContent(tree) && DocumentsContract.isTreeUri(tree))
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val uri = checkNotNull(DocumentsContract.createDocument(c.contentResolver, parent, mime, name))
            require(validDocument(c, tree, uri))
            return uri.toString() to displayName(c, uri.toString(), name)
        }
        if (folder != APP_DIR) return checkNotNull(createPublicDownload(c, name, mime, folder))
        val dir = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(c.filesDir, "downloads")
        check(dir.isDirectory || dir.mkdirs())
        val file = uniqueFile(dir, name)
        return file.absolutePath to file.name
    }

    /** Creates a pending MediaStore entry in Download/; returns URI to actual display name. */
    private fun createPublicDownload(c: Context, name: String, mime: String, folder: String): Pair<String, String>? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "$folder/")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            uri.toString() to displayName(c, uri.toString(), name)
        } catch (err: Exception) {
            ZLog.w("Downloads", "Error in createPublicDownload", err)
            null
        }
    }

    // An inaccessible provider is not evidence of a missing file. Let the
    // caller report the error instead of creating a second destination.
    fun pathExists(c: Context, path: String): Boolean {
        if (!isContentPath(path)) {
            val file = File(path)
            if (file.isFile) return true
            // An unmounted volume must not cause an existing destination to be replaced.
            check(!file.exists() && (file.parentFile?.isDirectory == true ||
                file.parentFile == File(c.filesDir, "downloads") ||
                Environment.getExternalStorageState(file) == Environment.MEDIA_MOUNTED))
            return false
        }
        val uri = Uri.parse(path)
        require(c.isExternalContent(uri))
        val tree = DocumentsContract.isTreeUri(uri)
        if (tree) check(c.hasDocumentGrant(uri))
        return try {
            checkNotNull(c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null))
                .use { cursor ->
                    val found = cursor.moveToFirst()
                    val extras = cursor.extras
                    check(!extras.getBoolean(DocumentsContract.EXTRA_LOADING) && !extras.containsKey(DocumentsContract.EXTRA_ERROR))
                    // A remote or removable tree can return an empty cursor
                    // while offline. Keep the original URI, grant and metadata.
                    check(found || !tree) { "Download document unavailable" }
                    found
                }
        } catch (e: java.io.FileNotFoundException) {
            if (tree) throw e // A removable volume or remote document may just be offline.
            false
        }
    }

    // A failed stat must not turn Resume into a truncating write. A streaming
    // provider with no known length can still be used via explicit Re-download.
    private fun fileSize(file: File): Long = java.io.FileInputStream(file).use { it.channel.size() }

    internal fun pathLength(c: Context, path: String): Long {
        if (!isContentPath(path)) return fileSize(File(path))
        val uri = Uri.parse(path)
        require(c.isExternalContent(uri))
        return checkNotNull(c.contentResolver.openFileDescriptor(uri, "r")).use {
            it.statSize.also { size -> check(size >= 0L) }
        }
    }

    internal fun deletePath(c: Context, path: String): Boolean =
        try {
            if (isContentPath(path)) {
                val uri = Uri.parse(path)
                require(c.isExternalContent(uri))
                if (DocumentsContract.isTreeUri(uri) || DocumentsContract.isDocumentUri(c, uri))
                    DocumentsContract.deleteDocument(c.contentResolver, uri)
                else c.contentResolver.delete(uri, null, null) > 0
            } else File(path).let { it.isFile && it.delete() }
        } catch (_: Exception) { false }

    /** Marks a finished MediaStore download visible to other apps. No-op for File paths. */
    fun publishPath(c: Context, path: String) {
        if (Build.VERSION.SDK_INT < 29 || Uri.parse(path).authority != MediaStore.AUTHORITY) return
        check(c.contentResolver.update(Uri.parse(path),
            ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1)
    }

    /** Hides a MediaStore download again while it is (re)written. No-op for File paths. */
    fun hidePath(c: Context, path: String) {
        if (Build.VERSION.SDK_INT < 29 || Uri.parse(path).authority != MediaStore.AUTHORITY) return
        check(c.contentResolver.update(Uri.parse(path),
            ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 1) }, null, null) == 1)
    }

    /** A non-null offset always means Resume, including a verified empty file.
     * Inspect the actual output descriptor before writing: the file can change
     * while the HTTP response is in flight. */
    internal fun openOutput(c: Context, path: String, offset: Long?): OutputStream {
        if (!isContentPath(path)) {
            val file = File(path)
            if (offset == null) return FileOutputStream(file)
            val stream = FileOutputStream(file, true)
            try {
                check(stream.channel.size() == offset)
                return stream
            } catch (e: Exception) {
                stream.close()
                throw e
            }
        }
        val uri = Uri.parse(path)
        require(c.isExternalContent(uri))
        if (DocumentsContract.isTreeUri(uri)) check(c.hasDocumentGrant(uri, write = true))
        val pfd = c.contentResolver.openFileDescriptor(uri, if (offset == null) "wt" else "rw")
            ?: throw IllegalStateException("Unable to open download destination")
        // AutoCloseOutputStream owns the descriptor and preserves FileOutputStream's bulk writes.
        try {
            if (offset != null) check(pfd.statSize == offset)
            val stream = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
            if (offset != null) check(stream.channel.position(offset).position() == offset)
            else if (pfd.statSize > 0L) stream.channel.truncate(0L).position(0L)
            return stream
        } catch (e: Exception) {
            pfd.close()
            throw e
        }
    }

    /** Renames a download; returns the (possibly unchanged) path, or null on failure. */
    private fun renamePath(c: Context, path: String, newName: String): String? {
        if (!isContentPath(path)) {
            return synchronized(folderLock) {
                val oldFile = File(path)
                val newFile = File(oldFile.parentFile, newName)
                if (!oldFile.isFile || newFile.exists()) null
                else if (oldFile.renameTo(newFile)) newFile.absolutePath else null
            }
        }
        return try {
            val original = Uri.parse(path)
            require(c.isExternalContent(original))
            if (DocumentsContract.isTreeUri(original) || DocumentsContract.isDocumentUri(c, original)) {
                val renamed = DocumentsContract.renameDocument(c.contentResolver, original, newName) ?: return null
                return renamed.takeIf { validDocument(c, original, it) }?.toString()
            }
            val n = c.contentResolver.update(original,
                ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, newName) }, null, null)
            if (n > 0) path else null
        } catch (_: Exception) { null }
    }

    /** Actual display name after a rename (the system may have de-duplicated it). */
    fun displayName(c: Context, path: String, fallback: String): String {
        if (!isContentPath(path)) return File(path).name.ifEmpty { fallback }
        return try {
            c.contentResolver.query(Uri.parse(path), arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0)?.takeIf { n -> n.isNotEmpty() }?.let(::sanitizeName) ?: fallback else fallback }
                ?: fallback
        } catch (_: Exception) { fallback }
    }

    fun sanitizeName(name: String): String {
        var n = name.trim().replace(unsafeNameChars, "_")
        if (n.isEmpty() || n == "." || n == "..") n = "download"
        // Cap by UTF-8 bytes (filesystem limit is bytes, not chars), keeping the extension.
        val maxBytes = 200
        if (n.toByteArray(Charsets.UTF_8).size > maxBytes) {
            val dot = n.lastIndexOf('.')
            val ext = if (dot > 0 && n.length - dot <= 12) n.substring(dot) else ""
            val base = if (ext.isNotEmpty()) n.substring(0, dot) else n
            val budget = maxBytes - ext.toByteArray(Charsets.UTF_8).size
            val sb = StringBuilder()
            var used = 0
            var i = 0
            while (i < base.length) {
                val cp = base.codePointAt(i)
                val ch = String(Character.toChars(cp))
                val len = ch.toByteArray(Charsets.UTF_8).size
                if (used + len > budget) break
                sb.append(ch); used += len; i += Character.charCount(cp)
            }
            n = sb.toString().ifEmpty { "download" } + ext
        }
        return n
    }

    /** Reserves the name by creating a placeholder file, so two simultaneous
     *  enqueues with the same name can never share a path. */
    fun uniqueFile(dir: File, name: String): File {
        val clean = sanitizeName(name)
        val dot = clean.lastIndexOf('.')
        val base = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        var i = 0
        while (true) {
            val f = File(dir, if (i == 0) clean else "$base ($i)$ext")
            if (f.createNewFile()) return f
            check(++i <= 10000) { "No available file name" }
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

    // Keep only a live cookie source, never a copy of a Cookie header. A
    // private link has no on-disk representation and expires with the session.
    internal data class RequestInfo(
        val userAgent: String?,
        val cookies: CookieManager?,
        val referer: String?,
        val privateUrl: String?,
        val privateValidator: String? = null,
        // A file captured from the page for a blob: or data: download.
        val localFile: String? = null
    )

    private val requests = ConcurrentHashMap<Long, RequestInfo>()
    private val deleting = ConcurrentHashMap.newKeySet<Long>()
    internal fun isDeleting(id: Long) = id in deleting
    // Only lock while reserving, renaming or deleting a destination, never during network I/O.
    private val fileLocks = Array(32) { Any() }
    internal fun fileLock(id: Long): Any = fileLocks[(id and 31L).toInt()]
    internal fun request(id: Long): RequestInfo? = requests[id]
    internal fun forget(id: Long) { requests.remove(id) }
    @Volatile internal var privateSession = 0L
        private set

    @Synchronized fun endPrivateSession() {
        privateSession++
        requests.entries.filter { it.value.privateUrl != null }.forEach { requests.remove(it.key, it.value) }
    }

    @Synchronized fun forgetHeaders() {
        requests.forEach { (id, info) -> requests.replace(id, info, info.copy(cookies = null, referer = null)) }
    }

    @Synchronized internal fun setPrivateValidator(id: Long, validator: String?) {
        val info = requests[id] ?: return
        if (info.privateUrl != null) requests.replace(id, info, info.copy(privateValidator = validator))
    }

    internal fun destinationForRetry(c: Context, db: Db, item: DownloadItem): DownloadItem {
        if (pathExists(c, item.path)) return item
        return synchronized(folderLock) {
            val (path, name) = destination(c, sanitizeName(item.name), item.mime)
            try {
                // A new, empty file can reuse the old path. Reset its metadata in
                // the same database write, even when the names are identical.
                db.updateDownloadFile(item.id, name, path, newFile = true)
                if (item.url.isEmpty()) setPrivateValidator(item.id, null)
                releaseUnusedFolder(c, item.path)
                item.copy(path = path, name = name, status = DownloadStatus.QUEUED, total = 0L, done = 0L)
            } catch (e: Exception) {
                deletePath(c, path)
                throw e
            }
        }
    }

    internal fun rename(c: Context, id: Long, name: String) = synchronized(fileLock(id)) {
        Db(c).use { db ->
            val current = checkNotNull(db.getDownload(id))
            check(current.status == DownloadStatus.DONE && id !in DownloadService.activeIds && !isDeleting(id))
            val clean = sanitizeName(name)
            if (clean == current.name) return@use
            val path = checkNotNull(renamePath(c, current.path, clean))
            try {
                db.updateDownloadFile(id, displayName(c, path, clean), path)
            } catch (e: Exception) {
                renamePath(c, path, sanitizeName(current.name))
                throw e
            }
        }
    }

    fun enqueue(
        c: Context,
        url: String,
        name: String? = null,
        mime: String? = null,
        userAgent: String? = null,
        cookies: CookieManager? = null,
        referer: String? = null,
        session: Long? = null,
        localFile: File? = null
    ): Long = synchronized(folderLock) {
        // A file captured from a page has no address of its own.
        val address = if (localFile != null) "" else requireNotNull(siteUri(url)).toString()
        val guessed = sanitizeName(name ?: URLUtil.guessFileName(address, null, mime))
        val m = mime?.substringBefore(';')?.takeIf {
            it.length <= 256 && !it.equals(DocumentsContract.Document.MIME_TYPE_DIR, true) &&
                it.matches(simpleMime)
        }
            ?: guessMime(address, guessed)
        val (destPath, destName) = destination(c, guessed, m)
        var id = -1L
        try {
            id = Db(c).use { it.addDownload(if (session == null) address else "", destName, destPath, m) }
            synchronized(this) {
                check(session == null || session == privateSession)
                requests[id] = RequestInfo(userAgent, cookies, referer.takeIf { session == null }, address.takeIf { session != null },
                    localFile = localFile?.path)
            }
            check(sendAction(c, ACTION_START, id, foreground = true))
            id
        } catch (e: Exception) {
            forget(id)
            val removed = deletePath(c, destPath)
            if (id >= 0) Db(c).use { db ->
                if (removed) db.deleteDownload(id)
                else db.updateDownloadProgress(id, 0L, 0L, DownloadStatus.FAILED)
            }
            throw e
        }
    }

    private fun sendAction(c: Context, action: String, id: Long, foreground: Boolean = false): Boolean {
        val i = Intent(c, DownloadService::class.java).setAction(action).putExtra(EXTRA_ID, id)
        return try {
            (if (foreground && Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)) != null
        } catch (_: Exception) {
            false
        }
    }

    fun pause(c: Context, id: Long) = sendAction(c, ACTION_PAUSE, id)
    fun resume(c: Context, id: Long) = sendAction(c, ACTION_RESUME, id, foreground = true)

    /** Called off the UI thread. Do not hold a file or database lock while waiting for close. */
    fun delete(c: Context, id: Long, includeFile: Boolean) {
        if (!deleting.add(id)) return
        try {
            val closed = synchronized(fileLock(id)) { DownloadService.cancelActive(id) }
            if (closed != null) check(closed.await(35, TimeUnit.SECONDS))
            synchronized(fileLock(id)) {
                Db(c).use { db ->
                    val item = db.getDownload(id) ?: return@use
                    db.pauseOrphan(id, item.status)
                    if ((includeFile || item.status != DownloadStatus.DONE) && !deletePath(c, item.path)) {
                        // An empty tree query can also mean the document is offline.
                        check(!DocumentsContract.isTreeUri(Uri.parse(item.path)) && !pathExists(c, item.path))
                    }
                    db.deleteDownload(id)
                    forget(id)
                    releaseUnusedFolder(c, item.path)
                }
            }
        } finally {
            deleting.remove(id)
        }
    }

    /** Wait for a previous worker to close its file before truncating and restarting. */
    fun redownload(c: Context, id: Long) = sendAction(c, ACTION_REDOWNLOAD, id, foreground = true)
}

class DownloadService : Service() {
    private inner class Flags(val id: Long) {
        val pause = AtomicBoolean(false)
        val cancel = AtomicBoolean(false)
        @Volatile var deleted = false
        var started = false // guarded by Downloads.fileLock
        val closed = CountDownLatch(1)
        @Volatile var terminal = false
        @Volatile var progress: DownloadProgress? = null
        var task: Runnable? = null // main thread only
        var afterClose: (() -> Unit)? = null // main thread only
        @Volatile var connection: HttpURLConnection? = null
        fun interrupt() {
            connection?.let { con -> BrowserIo.reads.execute {
                try { con.disconnect() } catch (_: Exception) {}
            } }
        }

        // The caller holds fileLock(id). A worker that has not taken that
        // lock yet will see deleted and never open the file.
        fun cancelForDeletion(): CountDownLatch? {
            deleted = true
            cancel.set(true)
            if (started) {
                interrupt()
                return closed
            }
            main.post { if (workers[id] === this) interruptWorker(id, this) }
            return null
        }
    }

    private val pool = ThreadPoolExecutor(3, 3, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>())
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var stopping = false
    private var latestStart = 0
    private val workers = ConcurrentHashMap<Long, Flags>()
    private val lastProgress = ConcurrentHashMap<Long, String>()
    /** Pending main-thread commands: true = restart from zero, false = resume. */
    private val pendingStarts = mutableMapOf<Long, Boolean>()

    companion object {
        private const val CHANNEL = "zero_downloads"
        private const val NOTIF_ID = 7101
        private const val COMPLETE_ID = 7200
        private val unsatisfiedRange = Regex("bytes\\s+\\*/(\\d+)", RegexOption.IGNORE_CASE)
        private val contentRange = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
        private val active = ConcurrentHashMap<Long, Flags>()
        val activeIds: Set<Long> get() = active.keys
        internal fun progressFor(id: Long): DownloadProgress? = active[id]?.takeUnless { it.deleted }?.progress

        internal fun cancelActive(id: Long): CountDownLatch? = active[id]?.cancelForDeletion()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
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
        // Must be called promptly when started via startForegroundService,
        // even if the worker already exists or the item is gone.
        latestStart = startId
        val id = intent?.getLongExtra(Downloads.EXTRA_ID, -1L) ?: -1L
        // startForeground must run even while this instance is stopping: a
        // startForegroundService() call that never reaches it crashes the app.
        if (!ensureForeground()) {
            pauseIfAbandoned(id)
            stopTransfers()
            return START_NOT_STICKY
        }
        if (stopping) {
            pauseIfAbandoned(id)
            stopTransfers()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            Downloads.ACTION_START -> if (id >= 0) startWorker(id, initial = true)
            Downloads.ACTION_RESUME -> if (id >= 0) startWorker(id)
            Downloads.ACTION_PAUSE -> if (id >= 0) pauseWorker(id)
            Downloads.ACTION_REDOWNLOAD -> if (id >= 0) redownloadWorker(id)
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun pauseIfAbandoned(id: Long) {
        if (id < 0 || id in activeIds || Downloads.isDeleting(id)) return
        BrowserIo.writes.submit {
            Db(applicationContext).use { db ->
                val item = db.getDownload(id) ?: return@use
                if (id in activeIds || Downloads.isDeleting(id)) return@use
                val status = if (db.pauseOrphan(id, item.status)) DownloadStatus.PAUSED else item.status
                if (id !in activeIds) broadcast(id, item.done, item.total, status, 0, 0)
            }
        }
    }

    private fun ensureForeground(): Boolean = try {
        startForeground(NOTIF_ID, buildNotification())
        true
    } catch (err: Exception) {
        ZLog.w("Downloads", "Unable to start foreground service", err)
        false
    }

    private fun buildNotification(): Notification {
        val count = workers.size
        val title = if (count > 1) "Downloading $count files" else "Downloading"
        // ConcurrentHashMap has no stable order; report the most recent download.
        val text = workers.keys.maxOrNull()?.let { lastProgress[it] } ?: lastProgress.values.lastOrNull() ?: "Preparing download…"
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
            if (stopping) return
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (workers.isNotEmpty()) nm.notify(NOTIF_ID, buildNotification())
        } catch (err: Exception) { ZLog.w("Downloads", "Error in refreshNotification", err) }
    }

    /** All start/stop decisions are serialized on the service's main thread. */
    private fun startWorker(id: Long, restart: Boolean = false, initial: Boolean = false) {
        if (stopping || Downloads.isDeleting(id)) return
        val current = workers[id]
        if (current != null) {
            if (!current.deleted && (current.pause.get() || current.terminal || current.closed.count == 0L))
                pendingStarts.putIfAbsent(id, restart)
            return
        }
        val f = Flags(id)
        val previous = active.putIfAbsent(id, f)
        if (previous != null) {
            if (previous.deleted) return
            // A service that timed out may still be closing this file. Keep the
            // new foreground service alive until the old worker has released it.
            pendingStarts[id] = restart || pendingStarts[id] == true
            previous.afterClose = { startPending(id, previous) }
            return
        }
        workers[id] = f
        if (workers.size > pool.maximumPoolSize) {
            f.progress = DownloadProgress(0, 0, DownloadStatus.QUEUED, 0, 0)
            broadcast(id, 0, 0, DownloadStatus.QUEUED, 0, 0)
        }
        val task = Runnable {
            try {
                Db(applicationContext).use { db -> runDownload(db, id, f, restart, initial) }
            } catch (e: Exception) {
                ZLog.w("Downloads", "Worker failed: ${e.javaClass.simpleName}")
            } finally {
                f.closed.countDown()
                main.post { finishWorker(id) }
            }
        }
        f.task = task
        pool.execute(task)
    }

    private fun interruptWorker(id: Long, f: Flags) {
        // A queued transfer can be paused even if all three connections stay busy.
        if (f.task?.let { pool.remove(it) } == true) {
            f.closed.countDown()
            finishWorker(id)
        } else f.interrupt()
    }

    private fun pauseWorker(id: Long) {
        pendingStarts.remove(id)
        workers[id]?.let { it.pause.set(true); interruptWorker(id, it) } ?: pauseIfAbandoned(id)
    }

    private fun redownloadWorker(id: Long) {
        val f = workers[id]
        if (f != null) {
            if (f.deleted) return
            pendingStarts[id] = true
            f.cancel.set(true)
            interruptWorker(id, f)
        } else {
            startWorker(id, restart = true)
        }
    }

    private fun finishWorker(id: Long) {
        val flags = workers.remove(id) ?: return
        flags.task = null
        active.remove(id, flags)
        lastProgress.remove(id)
        startPending(id, flags)
        flags.afterClose?.invoke()
        flags.afterClose = null
        if (!flags.terminal && !flags.deleted) pauseIfAbandoned(id)
    }

    private fun startPending(id: Long, previous: Flags) {
        val restart = pendingStarts.remove(id)
        if (restart != null && !previous.deleted) startWorker(id, restart)
        stopIfIdle()
    }

    private fun stopIfIdle() {
        if (stopping) return
        if (workers.isEmpty() && pendingStarts.isEmpty()) {
            stopForegroundCompat()
            stopSelf(latestStart)
        } else if (workers.isNotEmpty()) refreshNotification()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }

    private data class ConnResult(val con: HttpURLConnection, val code: Int, val resource: String?)

    // Validators only identify a representation at one URL. A redirect can
    // change the file even on the same host. Keep signed redirect URLs off disk.
    private fun resourceKey(uri: Uri): String {
        val address = uri.toString().substringBefore('#')
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(address.toByteArray())
        return android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP) + ":"
    }

    private fun openWithRedirects(id: Long, startUrl: String, rangeStart: Long, validator: String?, f: Flags): ConnResult {
        val origin = requireNotNull(siteUri(startUrl))
        var address = origin
        var originalOrigin = true
        repeat(6) {
            check(!stopping && !f.pause.get() && !f.cancel.get())
            val url = URL(address.toString())
            val info = Downloads.request(id)
            originalOrigin = originalOrigin && address.sameWebOrigin(origin)
            val resource = if (originalOrigin) resourceKey(address) else null
            val con = (url.openConnection() as HttpURLConnection).apply {
                f.connection = this
                connectTimeout = 20000
                readTimeout = 30000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", info?.userAgent?.takeIf { ua ->
                    originalOrigin && ua.length in 1..4096 && ua.all { it.code in 32..126 }
                } ?: "Mozilla/5.0 (Linux; Android) Zero Browser")
                if (originalOrigin && origin.scheme == "https" && info != null) {
                    // Resolve again for each path so WebView can enforce cookie scopes.
                    if (SiteConfig.effective(applicationContext, address.webHost).cookies) {
                        info.cookies?.getCookie(url.toString())?.takeIf { it.length <= 65536 && '\n' !in it && '\r' !in it }
                            ?.let { setRequestProperty("Cookie", it) }
                    }
                    info.referer?.let { siteUri(it, httpsOnly = true) }?.takeIf { it.sameWebOrigin(origin) }
                        ?.let { setRequestProperty("Referer", it.toString().substringBefore('#')) }
                }
                if (rangeStart > 0 && resource != null && validator != null && validator.startsWith(resource)) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                    setRequestProperty("If-Range", validator.substring(resource.length))
                }
            }
            check(!stopping && !f.pause.get() && !f.cancel.get())
            val code = con.responseCode
            if (code !in setOf(301, 302, 303, 307, 308)) return ConnResult(con, code, resource)
            val next = URL(url, checkNotNull(con.getHeaderField("Location")))
            con.disconnect()
            address = requireNotNull(siteUri(next.toString(), httpsOnly = address.scheme == "https"))
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun validator(con: HttpURLConnection): String? {
        val tag = con.getHeaderField("ETag")
        if (tag != null) return tag.takeIf {
            it.length in 2..512 && it.startsWith('"') && it.endsWith('"') &&
                it.substring(1, it.lastIndex).all { ch -> ch.code in 33..126 && ch != '"' }
        }
        // A modification date is a strong validator only when sufficiently
        // earlier than the server's Date (RFC 9110, section 8.8.2.2).
        val modified = con.lastModified
        return con.getHeaderField("Last-Modified")?.takeIf { value ->
            modified > 0L && con.date - modified >= 60000L &&
                value.length in 1..512 && value.all { it.code in 32..126 }
        }
    }

    private fun runDownload(db: Db, id: Long, f: Flags, restart: Boolean, initial: Boolean) {
        val original = synchronized(Downloads.fileLock(id)) {
            if (f.deleted || Downloads.isDeleting(id)) return
            f.started = true
            db.getDownload(id)
        } ?: return
        if (original.status == DownloadStatus.DONE && !restart) return
        val privateDownload = original.url.isEmpty()
        var done = original.done
        var total = original.total
        var untouched: DownloadItem? = original
        var checkingResume = !restart && !initial
        fun report(status: Int, speed: Long = 0L, eta: Long = 0L) {
            f.progress = DownloadProgress(done, total, status, speed, eta)
            if (!f.deleted || !Downloads.isDeleting(id)) broadcast(id, done, total, status, speed, eta)
        }
        fun progress(status: Int, validator: String? = null) {
            if (untouched?.status != DownloadStatus.DONE) {
                val stored = validator?.takeUnless { privateDownload }
                check(db.updateDownloadProgress(id, done, total, status, stored))
                if (privateDownload && validator != null) Downloads.setPrivateValidator(id, validator.ifEmpty { null })
            }
            f.terminal = status != DownloadStatus.RUNNING
            report(status)
        }
        fun checkRunning() = check(!stopping && !f.cancel.get() && !f.pause.get())
        try {
            checkRunning()
            val url = if (privateDownload) checkNotNull(Downloads.request(id)?.privateUrl) else original.url
            // The initial destination was already reserved by enqueue. Some
            // document providers only expose it to queries after the first write.
            val item = if (initial && original.status == DownloadStatus.QUEUED && original.done == 0L) original
            else synchronized(Downloads.fileLock(id)) {
                checkRunning()
                Downloads.destinationForRetry(this, db, original)
            }
            val itemPath = item.path
            untouched = item
            done = item.done
            total = item.total
            checkRunning()
            if (item.status != DownloadStatus.DONE) {
                Downloads.hidePath(this, itemPath)
                check(db.updateDownloadProgress(id, done, total, DownloadStatus.RUNNING))
            }
            // A blob: URL is readable only inside its page, so its bytes were
            // captured to a local file before the download was queued.
            val local = Downloads.request(id)?.localFile?.let { File(it) }
            if (local != null) { copyLocalFile(id, f, db, item, local); return }
            if (restart) total = 0L
            val previous = when {
                restart -> null
                privateDownload -> Downloads.request(id)?.privateValidator
                else -> db.downloadValidator(id)
            }
            // A newly reserved file can be a write-only stream. For an existing
            // file, even a missing validator must never silently truncate it.
            val fresh = (initial || item !== original) && item.status == DownloadStatus.QUEUED &&
                item.done == 0L && previous == null
            checkingResume = !restart && !fresh
            val existing = if (checkingResume) Downloads.pathLength(this, itemPath) else 0L
            if (checkingResume) {
                // Bytes beyond our last checkpoint could have been appended by
                // another app. The server's validator cannot authenticate them.
                check(existing == item.done && (total <= 0 || existing <= total))
                check(existing == 0L || previous != null)
            }
            done = existing
            report(DownloadStatus.RUNNING)
            val res = openWithRedirects(id, url, existing, previous, f)
            val con = res.con
            checkRunning()
            val received = res.resource?.let { key -> validator(con)?.let { key + it } }
            val length = con.contentLengthLong
            check(con.contentEncoding.isNullOrBlank() || con.contentEncoding.equals("identity", true))
            if (res.code == 416) {
                // A worker can die after its final write but before publishing.
                val size = unsatisfiedRange
                    .matchEntire(con.getHeaderField("Content-Range").orEmpty().trim())?.groupValues?.get(1)?.toLongOrNull()
                check(existing > 0 && size == existing && (total <= 0 || total == existing) &&
                    received != null && received == previous && Downloads.pathLength(this, itemPath) == existing)
                total = existing
            } else {
                val append = res.code == 206
                if (append) {
                    check(existing > 0)
                    val match = contentRange
                        .matchEntire(con.getHeaderField("Content-Range").orEmpty().trim())?.groupValues
                    val start = match?.get(1)?.toLongOrNull()
                    val end = match?.get(2)?.toLongOrNull()
                    val size = match?.get(3)?.toLongOrNull()
                    check(size != null && size > existing && start == existing && end == size - 1 &&
                        (length < 0 || length == size - existing) && received != null && received == previous &&
                        (total <= 0 || size == total))
                    total = size
                } else {
                    // A 200 in response to Range can mean the resource changed.
                    check(res.code == 200 && existing == 0L && con.getHeaderField("Content-Range") == null) { "HTTP ${res.code}" }
                    total = length.coerceAtLeast(0)
                }
                con.inputStream.use { input ->
                    checkRunning()
                    // Re-download from byte zero, but keep a completed file
                    // visible and intact until the server accepts the request.
                    val output = synchronized(Downloads.fileLock(id)) {
                        checkRunning()
                        if (item.status == DownloadStatus.DONE) Downloads.hidePath(this, itemPath)
                        val offset = if (checkingResume) existing else null
                        Downloads.openOutput(this, itemPath, offset).also { untouched = null }
                    }
                    output.use { out ->
                        checkingResume = false
                        progress(DownloadStatus.RUNNING, received.orEmpty())
                        val buf = ByteArray(64 * 1024)
                        var lastTime = android.os.SystemClock.elapsedRealtime()
                        var lastBytes = done
                        var lastDb = lastTime
                        while (true) {
                            checkRunning()
                            val n = input.read(buf)
                            if (n < 0) break
                            checkRunning()
                            check(n > 0 && (length < 0 && !append || n <= total - done))
                            out.write(buf, 0, n)
                            done += n
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastTime >= 500) {
                                val dt = (now - lastTime) / 1000.0
                                val speed = ((done - lastBytes) / dt).toLong().coerceAtLeast(0)
                                val eta = if (speed > 0 && total > 0) ((total - done) / speed).coerceAtLeast(0) else 0
                                report(DownloadStatus.RUNNING, speed, eta)
                                lastTime = now; lastBytes = done
                                if (now - lastDb >= 1000) {
                                    check(db.updateDownloadProgress(id, done, total, DownloadStatus.RUNNING))
                                    lastDb = now
                                }
                                val name = if (privateDownload) "Private download" else item.name
                                lastProgress[id] = if (total > 0) "$name • ${(done * 100.0 / total).toInt()}%" else name
                                if (now - lastDb < 500) refreshNotification()
                            }
                        }
                        out.flush()
                    }
                }
            }
            checkingResume = false
            checkRunning()
            check(total <= 0 || done == total) { "Incomplete download" }
            if (total <= 0) total = done
            synchronized(Downloads.fileLock(id)) {
                checkRunning()
                Downloads.publishPath(this, itemPath)
                progress(DownloadStatus.DONE, "")
                if (!privateDownload) Downloads.forget(id)
                notifyComplete(if (privateDownload) "Private download" else item.name, id)
            }
        } catch (_: Exception) {
            val kept = untouched
            if (kept != null) {
                done = kept.done
                total = kept.total
            }
            if (kept?.status == DownloadStatus.DONE) {
                try { Downloads.publishPath(this, kept.path) } catch (_: Exception) {}
                progress(DownloadStatus.DONE)
                if (!stopping && !f.pause.get() && !f.cancel.get()) main.post {
                    android.widget.Toast.makeText(applicationContext, "Re-download failed. Original file kept.", android.widget.Toast.LENGTH_SHORT).show()
                }
            } else {
                val paused = stopping || f.pause.get() || f.cancel.get()
                progress(if (paused) DownloadStatus.PAUSED else DownloadStatus.FAILED)
                if (checkingResume && !paused && kept != null) main.post {
                    android.widget.Toast.makeText(applicationContext,
                        "Cannot safely resume. Check the file and connection or choose Re-download.",
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        } finally {
            f.connection?.disconnect()
            f.connection = null
        }
    }

    /** Copies a file captured from a page into the reserved destination, then
     *  finishes like a completed transfer. Called from runDownload(). */
    private fun copyLocalFile(id: Long, f: Flags, db: Db, item: DownloadItem, source: File) {
        val path = item.path
        fun checkRunning() = check(!stopping && !f.cancel.get() && !f.pause.get())
        var done = 0L
        synchronized(Downloads.fileLock(id)) {
            checkRunning()
            source.inputStream().use { input ->
                Downloads.openOutput(this, path, null).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        checkRunning()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                    }
                    output.flush()
                }
            }
            // Only the worker deletes the source, and only once the copy is complete.
            source.delete()
            checkRunning()
            check(db.updateDownloadProgress(id, done, done, DownloadStatus.DONE))
            Downloads.publishPath(this, path)
            Downloads.forget(id)
            f.terminal = true
            f.progress = DownloadProgress(done, done, DownloadStatus.DONE, 0, 0)
            broadcast(id, done, done, DownloadStatus.DONE, 0, 0)
            lastProgress.remove(id)
            notifyComplete(item.name, id)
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
        try { sendBroadcast(i) } catch (_: RuntimeException) { ZLog.w("Downloads", "Cannot broadcast progress") }
    }

    private fun notifyComplete(name: String, id: Long) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val intent = Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // The id is a timestamp, so id.toInt() and id % 1000 would collide.
            val open = PendingIntent.getActivity(this, (id xor (id ushr 32)).toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
            val n = b.setSmallIcon(R.drawable.ic_fg)
                .setContentTitle("Download complete")
                .setContentText(name)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify("complete-$id", COMPLETE_ID, n)
        } catch (err: Exception) { ZLog.w("Downloads", "Error in notifyComplete", err) }
    }

    private fun pauseAllWorkers() {
        if (stopping) return
        stopping = true
        pendingStarts.clear()
        for (f in workers.values.toList()) {
            f.pause.set(true)
            interruptWorker(f.id, f)
        }
        pool.shutdown()
    }

    private fun stopTransfers() {
        pauseAllWorkers()
        stopForegroundCompat()
        stopSelf()
    }

    // Android 15 imposes a time budget on dataSync foreground services.
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopTransfers()
    }

    override fun onDestroy() {
        pauseAllWorkers()
        super.onDestroy()
    }
}
