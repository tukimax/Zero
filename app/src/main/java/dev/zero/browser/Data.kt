package dev.zero.browser

import android.content.ContentValues
import android.content.Context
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

object DownloadStatus {
    const val QUEUED = 0
    const val RUNNING = 1
    const val PAUSED = 2
    const val DONE = 3
    const val FAILED = 4
}

/** type: "b" = bookmark, "h" = history, "s" = saved page */
class Db(c: Context) : SQLiteOpenHelper(c, "zero.db", null, 4) {
    override fun onCreate(d: SQLiteDatabase) {
        createItems(d)
        createDownloads(d)
    }

    override fun onUpgrade(d: SQLiteDatabase, old: Int, neu: Int) {
        if (old < 2) ensureColumn(d, "item", "folder", "TEXT DEFAULT ''")
        if (old < 3) ensureColumn(d, "item", "fav", "INTEGER DEFAULT 0")
        if (old < 4) ensureColumn(d, "item", "extra", "TEXT DEFAULT ''")
        createDownloads(d)
    }

    private fun ensureColumn(d: SQLiteDatabase, table: String, column: String, def: String) {
        var exists = false
        d.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIndex = c.getColumnIndex("name")
            while (c.moveToNext()) if (nameIndex >= 0 && c.getString(nameIndex) == column) exists = true
        }
        if (!exists) try { d.execSQL("ALTER TABLE $table ADD COLUMN $column $def") } catch (err: Exception) { ZLog.w("Data", "Error in ensureColumn", err) }
    }

    private fun createItems(d: SQLiteDatabase) =
        d.execSQL("CREATE TABLE IF NOT EXISTS item(id INTEGER PRIMARY KEY, type TEXT, title TEXT, url TEXT, time INTEGER, fav INTEGER DEFAULT 0, folder TEXT DEFAULT '', extra TEXT DEFAULT '')")

    private fun createDownloads(d: SQLiteDatabase) =
        d.execSQL("CREATE TABLE IF NOT EXISTS download(id INTEGER PRIMARY KEY, url TEXT, name TEXT, path TEXT, mime TEXT, total INTEGER DEFAULT 0, done INTEGER DEFAULT 0, status INTEGER DEFAULT 0, time INTEGER)")

    fun list(
        type: String,
        q: String = "",
        limit: Int = 300,
        fav: Boolean = false,
        byName: Boolean = false,
        folder: String? = null
    ): List<Entry> {
        val out = mutableListOf<Entry>()
        val sql = StringBuilder("SELECT id,title,url,time,folder,fav,extra FROM item WHERE type=? AND (title LIKE ? OR url LIKE ?)")
        val args = mutableListOf(type, "%$q%", "%$q%")
        if (fav) sql.append(" AND fav=1")
        if (folder != null) { sql.append(" AND folder=?"); args.add(folder) }
        val order = when {
            type == "b" && byName -> " ORDER BY folder COLLATE NOCASE, title COLLATE NOCASE"
            type == "b" -> " ORDER BY folder COLLATE NOCASE, time DESC"
            else -> " ORDER BY time DESC"
        }
        sql.append(order).append(" LIMIT ").append(limit)
        readableDatabase.rawQuery(sql.toString(), args.toTypedArray()).use { c ->
            while (c.moveToNext()) out.add(
                Entry(
                    c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getLong(3),
                    c.getString(4) ?: "", c.getInt(5) != 0, c.getString(6) ?: ""
                )
            )
        }
        return out
    }

    fun folders(): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT DISTINCT folder FROM item WHERE type='b' AND folder<>'' ORDER BY folder COLLATE NOCASE", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) ?: "")
        }
        return out
    }

    fun add(type: String, title: String, url: String, folder: String = "", extra: String = ""): Long {
        writableDatabase.delete("item", "type=? AND url=?", arrayOf(type, url))
        return writableDatabase.insert("item", null, ContentValues().apply {
            put("folder", folder); put("type", type); put("title", title); put("url", url)
            put("time", System.currentTimeMillis()); put("extra", extra)
        })
    }

    fun addSaved(title: String, url: String, file: String): Long {
        writableDatabase.delete("item", "type=? AND url=?", arrayOf("s", url))
        return writableDatabase.insert("item", null, ContentValues().apply {
            put("type", "s"); put("title", title); put("url", url)
            put("folder", ""); put("extra", file); put("time", System.currentTimeMillis())
        })
    }

    fun getSaved(id: Long): Entry? {
        readableDatabase.rawQuery("SELECT id,title,url,time,folder,fav,extra FROM item WHERE type='s' AND id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return Entry(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getLong(3), c.getString(4) ?: "", c.getInt(5) != 0, c.getString(6) ?: "")
        }
        return null
    }

    fun edit(id: Long, title: String, url: String, folder: String) {
        writableDatabase.update("item", ContentValues().apply {
            put("title", title); put("url", url); put("folder", folder)
        }, "id=$id", null)
    }

    fun favorite(id: Long, fav: Boolean = true) {
        writableDatabase.update("item", ContentValues().apply { put("fav", if (fav) 1 else 0) }, "id=$id", null)
    }

    fun renameFolder(old: String, neu: String) {
        writableDatabase.update("item", ContentValues().apply { put("folder", neu) }, "type='b' AND folder=?", arrayOf(old))
    }

    fun delete(id: Long) { writableDatabase.delete("item", "id=$id", null) }
    fun setTime(id: Long, time: Long) {
        writableDatabase.update("item", ContentValues().apply { put("time", time) }, "id=$id", null)
    }
    fun clear(type: String) { writableDatabase.delete("item", "type=?", arrayOf(type)) }

    fun addDownload(url: String, name: String, path: String, mime: String): Long {
        val values = ContentValues().apply {
            put("url", url); put("name", name); put("path", path); put("mime", mime)
            put("total", 0L); put("done", 0L); put("status", DownloadStatus.QUEUED)
            put("time", System.currentTimeMillis())
        }
        return writableDatabase.insert("download", null, values)
    }

    fun getDownload(id: Long): DownloadItem? {
        readableDatabase.rawQuery("SELECT id,url,name,path,mime,total,done,status,time FROM download WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return DownloadItem(
                c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "",
                c.getString(4) ?: "", c.getLong(5), c.getLong(6), c.getInt(7), c.getLong(8)
            )
        }
        return null
    }

    fun listDownloads(): List<DownloadItem> {
        val out = mutableListOf<DownloadItem>()
        readableDatabase.rawQuery("SELECT id,url,name,path,mime,total,done,status,time FROM download ORDER BY time DESC", null).use { c ->
            while (c.moveToNext()) out.add(DownloadItem(
                c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "",
                c.getString(4) ?: "", c.getLong(5), c.getLong(6), c.getInt(7), c.getLong(8)
            ))
        }
        return out
    }

    fun updateDownloadProgress(id: Long, done: Long, total: Long, status: Int) {
        writableDatabase.update("download", ContentValues().apply {
            put("done", done); put("total", total); put("status", status)
        }, "id=?", arrayOf(id.toString()))
    }

    fun updateDownloadStatus(id: Long, status: Int) {
        writableDatabase.update("download", ContentValues().apply { put("status", status) }, "id=?", arrayOf(id.toString()))
    }

    fun updateDownloadFile(id: Long, name: String, path: String) {
        writableDatabase.update("download", ContentValues().apply { put("name", name); put("path", path) }, "id=?", arrayOf(id.toString()))
    }

    fun updateDownloadMeta(id: Long, url: String, name: String, path: String, mime: String) {
        writableDatabase.update("download", ContentValues().apply {
            put("url", url); put("name", name); put("path", path); put("mime", mime)
        }, "id=?", arrayOf(id.toString()))
    }

    fun deleteDownload(id: Long) { writableDatabase.delete("download", "id=?", arrayOf(id.toString())) }
}

/** mask: cache, history, web storage, cookies, form data */
fun Context.wipe(mask: String) {
    if (mask.getOrNull(0) == '1') WebView(this).apply { clearCache(true); clearFormData(); destroy() }
    if (mask.getOrNull(1) == '1') Db(this).clear("h")
    if (mask.getOrNull(2) == '1') android.webkit.WebStorage.getInstance().deleteAllData()
    if (mask.getOrNull(3) == '1') {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
    if (mask.getOrNull(4) == '1') {
        WebViewDatabase.getInstance(this).clearFormData()
        WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword()
    }
}
