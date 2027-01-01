package dev.zero.browser

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewDatabase

data class Entry(
    val id: Long,
    val title: String,
    val url: String,
    val time: Long,
    val folder: String,
    val fav: Boolean = false,
    val extra: String = ""
)

private fun Cursor.entry() = Entry(
    getLong(0), getString(1).orEmpty(), getString(2).orEmpty(), getLong(3),
    getString(4).orEmpty(), getInt(5) != 0, getString(6).orEmpty()
)

internal const val PAGE_SIZE = 300
internal data class ListPage<T>(val items: List<T>, val offset: Int, val hasNext: Boolean)

/** Fetch one extra row instead of counting the whole result set on every change. */
internal fun <T> readPage(start: Int, query: (limit: Int, offset: Int) -> List<T>): ListPage<T> {
    var at = start.coerceAtLeast(0)
    var rows = query(PAGE_SIZE + 1, at)
    // Deleting a page or clearing the collection can move the end before this offset.
    if (rows.isEmpty() && at > 0) {
        at = (at - PAGE_SIZE).coerceAtLeast(0)
        rows = query(PAGE_SIZE + 1, at)
        if (rows.isEmpty() && at > 0) { at = 0; rows = query(PAGE_SIZE + 1, at) }
    }
    return ListPage(rows.take(PAGE_SIZE), at, rows.size > PAGE_SIZE)
}

data class DownloadItem(
    val id: Long,
    val url: String,
    val name: String,
    val path: String,
    val mime: String,
    val total: Long,
    val done: Long,
    val status: Int,
    val time: Long
)

private fun Cursor.downloadItem() = DownloadItem(
    getLong(0), getString(1).orEmpty(), getString(2).orEmpty(), getString(3).orEmpty(),
    getString(4).orEmpty(), getLong(5), getLong(6), getInt(7), getLong(8)
)

object DownloadStatus {
    const val QUEUED = 0
    const val RUNNING = 1
    const val PAUSED = 2
    const val DONE = 3
    const val FAILED = 4
}

/**
 * One helper and connection pool for the whole process, so readers never block
 * behind a writer from another thread and writers queue instead of failing with
 * SQLiteDatabaseLockedException. Callers keep the `Db(c).use { }` shape: [close]
 * is a no-op, because a caller that finishes first must not pull the database
 * out from under another thread.
 *
 * type: "b" = bookmark, "h" = history, "s" = saved page
 */
class Db private constructor(c: Context) : SQLiteOpenHelper(c.applicationContext, "zero.db", null, 5) {
    companion object {
        operator fun invoke(c: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(c).also { created ->
                created.setWriteAheadLoggingEnabled(true)
                instance = created
            }
        }
        // History is the only table that grows without bound.
        private const val MAX_HISTORY = 50_000
        private const val HISTORY_PRUNE_INTERVAL = 6 * 3600_000L
        private val nextDownloadId = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() * 1000L)
        @Volatile private var instance: Db? = null
        @Volatile private var nextHistoryPrune = 0L
    }

    override fun onCreate(d: SQLiteDatabase) {
        createItems(d)
        createDownloads(d)
        createIndexes(d)
    }

    override fun onUpgrade(d: SQLiteDatabase, old: Int, neu: Int) {
        if (old < 2) ensureColumn(d, "item", "folder", "TEXT DEFAULT ''")
        if (old < 3) ensureColumn(d, "item", "fav", "INTEGER DEFAULT 0")
        if (old < 4) ensureColumn(d, "item", "extra", "TEXT DEFAULT ''")
        createDownloads(d)
        if (old < 5) {
            ensureColumn(d, "download", "validator", "TEXT DEFAULT ''")
            createIndexes(d)
        }
    }

    // The helper lives as long as the process; see the class comment.
    override fun close() {}

    private fun ensureColumn(d: SQLiteDatabase, table: String, column: String, def: String) {
        var exists = false
        d.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIndex = c.getColumnIndex("name")
            while (c.moveToNext()) if (nameIndex >= 0 && c.getString(nameIndex) == column) exists = true
        }
        if (!exists) d.execSQL("ALTER TABLE $table ADD COLUMN $column $def")
    }

    private fun createItems(d: SQLiteDatabase) =
        d.execSQL("CREATE TABLE IF NOT EXISTS item(id INTEGER PRIMARY KEY, type TEXT, title TEXT, url TEXT, time INTEGER, fav INTEGER DEFAULT 0, folder TEXT DEFAULT '', extra TEXT DEFAULT '')")

    private fun createDownloads(d: SQLiteDatabase) =
        d.execSQL("CREATE TABLE IF NOT EXISTS download(id INTEGER PRIMARY KEY, url TEXT, name TEXT, path TEXT, mime TEXT, total INTEGER DEFAULT 0, done INTEGER DEFAULT 0, status INTEGER DEFAULT 0, time INTEGER, validator TEXT DEFAULT '')")

    private fun createIndexes(d: SQLiteDatabase) {
        d.execSQL("CREATE INDEX IF NOT EXISTS item_url ON item(type, url)")
        d.execSQL("CREATE INDEX IF NOT EXISTS item_time ON item(type, time DESC)")
        d.execSQL("CREATE INDEX IF NOT EXISTS item_favorites ON item(type, fav, folder COLLATE NOCASE, time DESC)")
        d.execSQL("CREATE INDEX IF NOT EXISTS item_folder ON item(type, folder COLLATE NOCASE, time DESC)")
        d.execSQL("CREATE INDEX IF NOT EXISTS download_time ON download(time DESC)")
    }

    fun list(
        type: String,
        q: String = "",
        limit: Int = PAGE_SIZE,
        fav: Boolean = false,
        byName: Boolean = false,
        folder: String? = null,
        offset: Int = 0
    ): List<Entry> {
        val out = mutableListOf<Entry>()
        forEachEntry(type, q, limit, fav, byName, folder, offset) { out.add(it) }
        return out
    }

    /** Exports can consume a cursor one row at a time without retaining every title and URL. */
    internal fun forEachEntry(
        type: String, q: String = "", limit: Int = -1, fav: Boolean = false,
        byName: Boolean = false, folder: String? = null, offset: Int = 0,
        visit: (Entry) -> Unit
    ) {
        require(limit >= -1 && offset >= 0)
        val sql = StringBuilder("SELECT id,title,url,time,folder,fav,extra FROM item WHERE type=?")
        val args = mutableListOf(type)
        if (q.isNotEmpty()) {
            sql.append(" AND (title LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\')")
            val like = "%" + q.take(2048).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            args.add(like); args.add(like)
        }
        if (fav) sql.append(" AND fav=1")
        if (folder != null) { sql.append(" AND folder=?"); args.add(folder) }
        val order = when {
            type == "b" && byName -> " ORDER BY folder COLLATE NOCASE, title COLLATE NOCASE"
            type == "b" -> " ORDER BY folder COLLATE NOCASE, time DESC"
            else -> " ORDER BY time DESC"
        }
        // Ties are common after an import. Order them consistently across pages.
        sql.append(order).append(", id ASC LIMIT ").append(limit).append(" OFFSET ").append(offset)
        readableDatabase.rawQuery(sql.toString(), args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                visit(c.entry())
            }
        }
    }

    fun folders(): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT DISTINCT folder FROM item WHERE type='b' AND folder<>'' ORDER BY folder COLLATE NOCASE", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) ?: "")
        }
        return out
    }

    /** Runs [block] in a single transaction; rolls back on exception. */
    fun <T> inTransaction(block: () -> T): T {
        val d = writableDatabase
        if (d.inTransaction()) return block()
        d.beginTransaction()
        try {
            val r = block()
            d.setTransactionSuccessful()
            return r
        } finally {
            d.endTransaction()
        }
    }

    fun findByTypeUrl(type: String, url: String): Entry? {
        readableDatabase.rawQuery(
            "SELECT id,title,url,time,folder,fav,extra FROM item WHERE type=? AND url=?",
            arrayOf(type, url)
        ).use { c ->
            if (c.moveToFirst()) return c.entry()
        }
        return null
    }

    /** Upsert by (type,url): re-adding keeps the existing favorite flag and,
     *  unless a folder is explicitly given, its folder. */
    fun add(type: String, title: String, url: String, folder: String = "", extra: String = ""): Long =
        inTransaction {
            val old = findByTypeUrl(type, url)
            if (old != null) {
                writableDatabase.update("item", ContentValues().apply {
                    put("title", title)
                    put("time", System.currentTimeMillis())
                    put("folder", if (folder.isNotEmpty()) folder else old.folder)
                    put("fav", if (old.fav) 1 else 0)
                    put("extra", if (extra.isNotEmpty()) extra else old.extra)
                }, "id=?", arrayOf(old.id.toString()))
                old.id
            } else {
                writableDatabase.insertOrThrow("item", null, ContentValues().apply {
                    put("folder", folder); put("type", type); put("title", title); put("url", url)
                    put("time", System.currentTimeMillis()); put("extra", extra)
                })
            }
        }

    /** Return the old filename only once its replacement has been committed. */
    fun replaceSaved(title: String, url: String, file: String): String? =
        inTransaction {
            val old = findByTypeUrl("s", url)?.extra
            add("s", title, url, extra = file)
            old
        }

    fun getSaved(id: Long): Entry? {
        readableDatabase.rawQuery("SELECT id,title,url,time,folder,fav,extra FROM item WHERE type='s' AND id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return c.entry()
        }
        return null
    }

    fun edit(id: Long, title: String, url: String, folder: String) {
        check(writableDatabase.update("item", ContentValues().apply {
            put("title", title); put("url", url); put("folder", folder)
        }, "type='b' AND id=?", arrayOf(id.toString())) == 1)
    }

    fun favorite(id: Long, fav: Boolean = true) {
        check(writableDatabase.update("item", ContentValues().apply { put("fav", if (fav) 1 else 0) },
            "type='b' AND id=?", arrayOf(id.toString())) == 1)
    }

    fun delete(id: Long, type: String) {
        writableDatabase.delete("item", "id=? AND type=?", arrayOf(id.toString(), type))
    }
    fun setTime(id: Long, time: Long) {
        writableDatabase.update("item", ContentValues().apply { put("time", time) }, "id=?", arrayOf(id.toString()))
    }
    fun clear(type: String) { writableDatabase.delete("item", "type=?", arrayOf(type)) }

    /** Keeps the newest [limit] visits. Throttled, because it runs with every history write. */
    fun pruneHistory(limit: Int = MAX_HISTORY) {
        val now = System.currentTimeMillis()
        if (now < nextHistoryPrune) return
        nextHistoryPrune = now + HISTORY_PRUNE_INTERVAL
        writableDatabase.execSQL(
            "DELETE FROM item WHERE type='h' AND id NOT IN (SELECT id FROM item WHERE type='h' ORDER BY time DESC, id ASC LIMIT ?)",
            arrayOf(limit)
        )
    }
    fun deleteSince(type: String, since: Long): Int =
        writableDatabase.delete("item", "type=? AND time>=?", arrayOf(type, since.toString()))
    fun countSince(type: String, since: Long): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM item WHERE type=? AND time>=?",
            arrayOf(type, since.toString())).use { return if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun addDownload(url: String, name: String, path: String, mime: String): Long {
        val values = ContentValues().apply {
            // Do not reuse a deleted worker's row ID while it is stopping.
            put("id", nextDownloadId.incrementAndGet())
            put("url", url); put("name", name); put("path", path); put("mime", mime)
            put("total", 0L); put("done", 0L); put("status", DownloadStatus.QUEUED)
            put("time", System.currentTimeMillis())
        }
        return writableDatabase.insertOrThrow("download", null, values)
    }

    fun downloadValidator(id: Long): String? = readableDatabase.rawQuery(
        "SELECT validator FROM download WHERE id=?", arrayOf(id.toString())
    ).use { if (it.moveToFirst()) it.getString(0)?.takeIf { value -> value.isNotBlank() } else null }

    fun pauseOrphan(id: Long, status: Int): Boolean = synchronized(Downloads.fileLock(id)) {
        if ((status != DownloadStatus.RUNNING && status != DownloadStatus.QUEUED) ||
            (id in DownloadService.activeIds && !Downloads.isDeleting(id))) return@synchronized false
        writableDatabase.update("download", ContentValues().apply { put("status", DownloadStatus.PAUSED) },
            "id=? AND status=?", arrayOf(id.toString(), status.toString())) == 1
    }

    fun getDownload(id: Long): DownloadItem? {
        readableDatabase.rawQuery("SELECT id,url,name,path,mime,total,done,status,time FROM download WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return c.downloadItem()
        }
        return null
    }

    internal fun downloadPage(start: Int, matches: ((DownloadItem) -> Boolean)?): ListPage<DownloadItem> =
        readPage(start) { limit, offset ->
            val out = ArrayList<DownloadItem>(limit)
            val sql = "SELECT id,url,name,path,mime,total,done,status,time FROM download ORDER BY time DESC, id ASC"
            // Category checks depend on both extension and MIME type. Apply them
            // before paging, off the UI thread, without retaining skipped rows.
            val query = if (matches == null) "$sql LIMIT $limit OFFSET $offset" else sql
            var skip = if (matches == null) 0 else offset
            readableDatabase.rawQuery(query, null).use { c ->
                while (out.size < limit && c.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                    val item = c.downloadItem()
                    if (matches != null && !matches(item)) continue
                    if (skip > 0) skip-- else out.add(item)
                }
            }
            out
        }

    /** Store a new response's validator and byte counts together. Omit the validator
     * for progress ticks, or pass an empty string to clear it. */
    fun updateDownloadProgress(id: Long, done: Long, total: Long, status: Int, validator: String? = null): Boolean =
        writableDatabase.update("download", ContentValues().apply {
            put("done", done); put("total", total); put("status", status)
            if (validator != null) put("validator", validator)
        }, "id=?", arrayOf(id.toString())) == 1

    fun hasDownloadInTree(tree: String): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM download WHERE substr(path,1,length(?))=? LIMIT 1", arrayOf("$tree/", "$tree/")
    ).use { it.moveToFirst() }

    fun updateDownloadFile(id: Long, name: String, path: String, newFile: Boolean = false) {
        val values = ContentValues().apply {
            put("name", name)
            put("path", path)
            if (newFile) {
                put("status", DownloadStatus.QUEUED)
                put("done", 0L)
                put("total", 0L)
                put("validator", "")
            }
        }
        check(writableDatabase.update("download", values, "id=?", arrayOf(id.toString())) == 1)
    }

    fun deleteDownload(id: Long) { writableDatabase.delete("download", "id=?", arrayOf(id.toString())) }
}

internal object BrowsingData {
    @Volatile var historyEpoch = 0L
        private set

    fun invalidateHistory(c: Context) {
        historyEpoch++
        c.zeroPrefs.edit().remove("search_history").remove("home_return_url").apply()
        c.sessionPrefs.edit().remove("tabs").apply()
        NetLog.clear()
        Sniffer.clear()
        AdBlock.clearCaches()
        SiteConfig.invalidateCache()
    }
}

/** Mask: cache, history, web storage, cookies, form data. Called on the main thread. */
internal fun Context.wipe(mask: String, done: (Boolean) -> Unit) {
    if ('1' !in mask) { done(true); return }
    val app = applicationContext
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    var success = true
    fun safely(action: () -> Unit) {
        try { action() } catch (e: Exception) { success = false; ZLog.w("Data", "Clear failed", e) }
    }
    if (mask.getOrNull(0) == '1') safely {
        val cache = WebView(this)
        try { cache.clearCache(true) } finally { cache.destroy() }
    }
    if (mask.getOrNull(1) == '1') BrowsingData.invalidateHistory(app)
    if (mask.getOrNull(2) == '1') {
        safely { android.webkit.WebStorage.getInstance().deleteAllData() }
        PrivateBrowsing.activeProfiles.forEach { safely { it.webStorage.deleteAllData() } }
    }
    if (mask.getOrNull(4) == '1') safely {
        WebViewDatabase.getInstance(this).apply {
            clearFormData()
            clearHttpAuthUsernamePassword()
        }
    }
    if (mask.getOrNull(3) == '1' || mask.getOrNull(1) == '1') Downloads.forgetHeaders()
    val managers = if (mask.getOrNull(3) == '1')
        listOf(CookieManager.getInstance()) + PrivateBrowsing.activeProfiles.map { it.cookieManager }
    else emptyList()
    // Do not flush, navigate or report completion until removeAllCookies has finished.
    fun finish() {
        BrowserIo.writes.execute {
            if (mask.getOrNull(0) == '1' || mask.getOrNull(1) == '1') safely { app.clearWebsiteIcons() }
            if (mask.getOrNull(1) == '1') safely { Db(app).use { it.clear("h") } }
            managers.forEach { safely { it.flush() } }
            main.post { done(success) }
        }
    }
    var remaining = managers.size
    if (remaining == 0) finish()
    else for (manager in managers) {
        try {
            manager.removeAllCookies { if (--remaining == 0) finish() }
        } catch (_: Exception) {
            success = false
            if (--remaining == 0) finish()
        }
    }
}
