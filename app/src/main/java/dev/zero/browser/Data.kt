package dev.zero.browser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Entry(val id: Long, val title: String, val url: String, val time: Long, val folder: String)

/** type: "b" = bookmark, "h" = riwayat */
class Db(c: Context) : SQLiteOpenHelper(c, "zero.db", null, 2) {
    override fun onCreate(d: SQLiteDatabase) =
        d.execSQL("CREATE TABLE item(id INTEGER PRIMARY KEY, type TEXT, title TEXT, url TEXT, time INTEGER, fav INTEGER DEFAULT 0, folder TEXT DEFAULT '')")
    override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) {
        d.execSQL("ALTER TABLE item ADD COLUMN folder TEXT DEFAULT ''")
    }

    fun list(type: String, q: String = "", limit: Int = 300, fav: Boolean = false, byName: Boolean = false): List<Entry> {
        val out = mutableListOf<Entry>()
        readableDatabase.rawQuery(
            "SELECT id,title,url,time,folder FROM item WHERE type=? AND (title LIKE ? OR url LIKE ?)" +
                (if (fav) " AND fav=1" else "") + " ORDER BY folder, " + (if (byName) "title COLLATE NOCASE" else "time DESC") + " LIMIT $limit",
            arrayOf(type, "%$q%", "%$q%")
        ).use { while (it.moveToNext()) out.add(Entry(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getString(4) ?: "")) }
        return out
    }
    fun add(type: String, title: String, url: String, folder: String = "") {
        writableDatabase.delete("item", "type=? AND url=?", arrayOf(type, url))
        writableDatabase.insert("item", null, ContentValues().apply {
            put("folder", folder); put("type", type); put("title", title); put("url", url); put("time", System.currentTimeMillis())
        })
    }
    fun edit(id: Long, title: String, url: String, folder: String) {
        writableDatabase.update("item", ContentValues().apply { put("title", title); put("url", url); put("folder", folder) }, "id=$id", null)
    }
    fun favorite(id: Long) { writableDatabase.execSQL("UPDATE item SET fav=1 WHERE id=$id") }
    fun delete(id: Long) { writableDatabase.delete("item", "id=$id", null) }
    fun clear(type: String) { writableDatabase.delete("item", "type=?", arrayOf(type)) }
}

/** mask: cache, riwayat, web storage, cookies */
fun Context.wipe(mask: String) {
    if (mask.getOrNull(0) == '1') android.webkit.WebView(this).apply { clearCache(true); destroy() }
    if (mask.getOrNull(1) == '1') Db(this).clear("h")
    if (mask.getOrNull(2) == '1') android.webkit.WebStorage.getInstance().deleteAllData()
    if (mask.getOrNull(3) == '1') android.webkit.CookieManager.getInstance().removeAllCookies(null)
}
