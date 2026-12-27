package dev.zero.browser

import android.content.Context
import android.text.Html
import android.text.TextUtils
import org.json.JSONArray
import org.json.JSONObject

object Backup {
    private val SECRET_KEYS = setOf("password_vault")

    fun exportJson(c: Context, bookmarks: Boolean, favorites: Boolean, history: Boolean, settings: Boolean): String {
        val root = JSONObject()
        root.put("app", "Zero")
        root.put("version", 1)
        val db = Db(c)
        try {
            if (bookmarks || favorites || history) {
                val arr = JSONArray()
                val seen = HashSet<String>()
                fun addEntries(type: String, onlyFav: Boolean?) {
                    db.list(type, limit = 100000).forEach { e ->
                        if (type == "b") {
                            if (onlyFav == true && !e.fav) return@forEach
                            if (onlyFav == null && favorites && !bookmarks && !e.fav) return@forEach
                        }
                        val key = type + "|" + e.url
                        if (!seen.add(key)) return@forEach
                        arr.put(JSONObject().apply {
                            put("type", type); put("title", e.title); put("url", e.url)
                            put("time", e.time); put("folder", e.folder); put("fav", e.fav)
                        })
                    }
                }
                if (bookmarks) addEntries("b", null)
                if (favorites) addEntries("b", true)
                if (history) addEntries("h", null)
                root.put("items", arr)
            }
            if (settings) {
                val prefs = c.zeroPrefs
                val obj = JSONObject()
                for ((k, v) in prefs.all) {
                    if (k in SECRET_KEYS || v == null) continue
                    when (v) {
                        is Boolean, is Int, is Long, is Float, is String -> obj.put(k, v)
                    }
                }
                root.put("settings", obj)
            }
        } finally { db.close() }
        return root.toString(2)
    }

    fun importJson(c: Context, text: String): Boolean {
        return try {
            val root = JSONObject(text)
            val db = Db(c)
            try {
                val items = root.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val o = items.getJSONObject(i)
                        val type = o.optString("type", "b")
                        if (type != "b" && type != "h") continue
                        val url = o.optString("url", "")
                        if (url.isEmpty()) continue
                        val id = db.add(type, o.optString("title", url), url, o.optString("folder", ""), o.optString("extra", ""))
                        if (type == "b" && o.optBoolean("fav", false)) db.favorite(id, true)
                    }
                }
            } finally { db.close() }
            val settings = root.optJSONObject("settings")
            if (settings != null) {
                val ed = c.zeroPrefs.edit()
                for (k in settings.keys()) {
                    if (k in SECRET_KEYS) continue
                    val v = settings.get(k)
                    when (v) {
                        is Boolean -> ed.putBoolean(k, v)
                        is Int -> ed.putInt(k, v)
                        is Long -> ed.putLong(k, v)
                        is Double -> ed.putFloat(k, v.toFloat())
                        is String -> ed.putString(k, v)
                    }
                }
                ed.apply()
            }
            true
        } catch (_: Exception) { false }
    }
}

object BookmarkHtml {
    fun export(c: Context): String {
        val sb = StringBuilder("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<DL><p>\n")
        val db = Db(c)
        try {
            db.list("b", limit = 100000).groupBy { it.folder }.forEach { (folder, entries) ->
                if (folder.isNotEmpty()) sb.append("<DT><H3>").append(TextUtils.htmlEncode(folder)).append("</H3>\n<DL><p>\n")
                entries.forEach { e ->
                    sb.append("<DT><A HREF=\"").append(TextUtils.htmlEncode(e.url)).append("\">")
                        .append(TextUtils.htmlEncode(e.title)).append("</A>\n")
                }
                if (folder.isNotEmpty()) sb.append("</DL><p>\n")
            }
        } finally { db.close() }
        sb.append("</DL><p>\n")
        return sb.toString()
    }

    fun import(c: Context, text: String): Int {
        val db = Db(c)
        var count = 0
        try {
            fun plain(t: String) = Html.fromHtml(t, Html.FROM_HTML_MODE_LEGACY).toString()
            val stack = ArrayDeque<String>()
            var pendingFolder: String? = null
            val token = Regex("<DL[^>]*>|</DL>|<H3[^>]*>.*?</H3>|<A\\s[^>]*?HREF=\"([^\"]*)\"[^>]*>(.*?)</A>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            token.findAll(text).forEach { m ->
                val raw = m.value
                when {
                    raw.startsWith("</", true) -> { if (stack.isNotEmpty()) stack.removeLast(); pendingFolder = null }
                    raw.startsWith("<DL", true) -> {
                        val pf = pendingFolder
                        if (pf != null) { stack.addLast(pf); pendingFolder = null } else stack.addLast("")
                    }
                    raw.startsWith("<H3", true) -> {
                        pendingFolder = plain(raw.substringAfter('>').substringBeforeLast('<')).trim()
                    }
                    raw.startsWith("<A", true) -> {
                        val url = m.groupValues.getOrNull(1)?.let { plain(it) } ?: ""
                        val title = m.groupValues.getOrNull(2)?.let { plain(it) } ?: url
                        if (url.isNotEmpty()) {
                            val folder = stack.lastOrNull { it.isNotEmpty() } ?: ""
                            db.add("b", title.ifBlank { url }, url, folder)
                            count++
                        }
                    }
                }
            }
        } finally { db.close() }
        return count
    }
}
