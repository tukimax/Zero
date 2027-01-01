package dev.zero.browser

import android.content.Context
import android.text.Html
import android.text.TextUtils
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.Writer

private const val MAX_BACKUP_ITEMS = 100000
private const val MAX_ITEM_TIME = 253402300799999L

object Backup {
    // Only portable preferences are eligible. Session URLs, credentials, file
    // grants, scripts, network endpoints and site permissions stay on device.
    private val flags = setOf(
        "byName", "expand_content", "floating", "force_dark", "forcezoom", "gesture_bf",
        "night_filter", "reader_confirm", "search_show", "search_toolbar", "shortcuts",
        "sniffer_btn", "tabbar", "toolbar_swipe", "undo", "video_gesture_brightness",
        "video_gesture_hold", "video_gesture_seek", "video_gesture_volume", "video_gestures",
        "vol_scroll", "disable_custom_tabs", "site_goback", "site_desktop", "site_images_wifi"
    )
    private val numbers = mapOf(
        "autohide" to 0..2, "fav_radius" to 0..100, "fav_width" to 16..256,
        "logo_height" to 16..256, "logo_radius" to 0..100, "night_dim" to 0..80,
        "orientation" to 0..3, "reader_size" to 12..32, "reader_theme" to 0..4,
        "search_border_opacity" to 0..100, "search_border_width" to 0..10,
        "search_opacity" to 0..100, "search_radius" to 0..100, "textsize" to 50..200,
        "toolbar_mode" to 0..3, "uicolor" to 0..2, "urlcontent" to 0..2
    )
    private val positions = setOf("floating_tx", "floating_ty", "translate_tx", "translate_ty")
    private val strings = setOf(
        "bar_effect", "bg_color", "ctxmenu", "fav_color", "fav_height", "fav_style",
        "logo_type", "logo_width", "menu", "menu_added", "search_location", "search_style",
        "toolbar_engines", "toolbar_order", "translate_mode", "translate_target"
    )
    private val gesture = Regex("(?:toolbar_lp|toolbar_swipe|floating_btn)[0-4]")
    private val hexColor = Regex("#[0-9a-fA-F]{6}")
    private val pixelSize = Regex("\\d{1,3}px")
    private fun portable(key: String) = key in flags || key in numbers || key in positions ||
        key in strings || gesture.matches(key)

    private fun value(key: String, v: Any): Any? = when {
        key in flags -> v as? Boolean
        key in numbers -> (v as? Int)?.takeIf { it in numbers.getValue(key) }
        key in positions -> (v as? Number)?.toFloat()?.takeIf { it.isFinite() && it in -10000f..10000f }
        key == "bg_color" -> (v as? String)?.takeIf { it.matches(hexColor) }
        key == "fav_height" || key == "logo_width" -> (v as? String)?.takeIf {
            it == "Adaptive" || it.matches(pixelSize)
        }
        gesture.matches(key) -> (v as? String)?.takeIf { action -> gestureActions.any { action in it.second } }
        else -> (v as? String)?.takeIf { it.length <= 4096 && it.none { ch -> ch.isISOControl() } }
    }

    fun exportJson(c: Context, bookmarks: Boolean, favorites: Boolean, history: Boolean, settings: Boolean, output: Writer) {
        require(bookmarks || favorites || history || settings)
        JsonWriter(output).use { json ->
            json.beginObject().name("app").value("Zero").name("version").value(1L)
            if (bookmarks || favorites || history) {
                json.name("items").beginArray()
                var count = 0
                Db(c).use { db ->
                    fun addEntries(type: String, onlyFav: Boolean = false) {
                        val seen = HashSet<String>()
                        db.forEachEntry(type, fav = onlyFav) { e ->
                            val url = siteUri(e.url)?.toString() ?: return@forEachEntry
                            if (!seen.add(url)) return@forEachEntry
                            if (++count > MAX_BACKUP_ITEMS || e.title.length > 32768 || e.folder.length > 1024)
                                throw ExportLimitException()
                            require(e.time in 0..MAX_ITEM_TIME)
                            json.beginObject().name("type").value(type).name("title").value(e.title)
                                .name("url").value(url).name("time").value(e.time)
                                .name("folder").value(e.folder).name("fav").value(favorites && e.fav).endObject()
                        }
                    }
                    if (bookmarks || favorites) addEntries("b", !bookmarks)
                    if (history) addEntries("h")
                }
                json.endArray()
            }
            if (settings) {
                json.name("settings").beginObject()
                for ((k, v) in c.zeroPrefs.all) {
                    if (!portable(k) || v == null) continue
                    when (val item = value(k, v)) {
                        is Boolean -> json.name(k).value(item)
                        is Number -> json.name(k).value(item)
                        is String -> json.name(k).value(item)
                    }
                }
                json.endObject()
            }
            json.endObject()
        }
    }

    private data class Item(val type: String, val title: String, val url: String,
                            val folder: String, val time: Long?, val fav: Boolean)

    private fun JsonReader.stringField(): String {
        require(peek() == JsonToken.STRING)
        return nextString()
    }

    private fun JsonReader.numberField(): String {
        require(peek() == JsonToken.NUMBER)
        return nextString()
    }

    private fun JsonReader.readItem(): Item {
        var type = ""
        var title = ""
        var url = ""
        var folder = ""
        var time: Long? = null
        var fav = false
        beginObject()
        while (hasNext()) {
            when (nextName()) {
                "type" -> type = stringField()
                "title" -> title = stringField()
                "url" -> url = stringField()
                "folder" -> folder = stringField()
                "time" -> time = numberField().toLong().also { require(it in 0..MAX_ITEM_TIME) }
                "fav" -> fav = nextBoolean()
                else -> skipValue()
            }
        }
        endObject()
        require(type == "b" || type == "h")
        require(title.length <= 32768 && folder.length <= 1024)
        val address = requireNotNull(siteUri(url)).toString()
        return Item(type, title.ifBlank { address }, address, folder, time, fav)
    }

    fun importJson(c: Context, text: String): Boolean {
        return try {
            if (text.length > IMPORT_LIMIT || !shallowJson(text)) return false
            // Validate before writing. Count rows while parsing so an untrusted
            // array cannot first allocate millions of JSON objects in memory.
            val items = mutableListOf<Item>()
            val settingsEdits = mutableListOf<Pair<String, Any>>()
            JsonReader(text.reader()).use { json ->
                var app = false
                var version = false
                var hasItems = false
                var hasSettings = false
                json.beginObject()
                while (json.hasNext()) {
                    when (json.nextName()) {
                        "app" -> { require(!app && json.stringField() == "Zero"); app = true }
                        "version" -> { require(!version && json.numberField() == "1"); version = true }
                        "items" -> {
                            require(!hasItems)
                            hasItems = true
                            json.beginArray()
                            while (json.hasNext()) {
                                require(items.size < MAX_BACKUP_ITEMS)
                                items.add(json.readItem())
                            }
                            json.endArray()
                        }
                        "settings" -> {
                            require(!hasSettings)
                            hasSettings = true
                            val keys = hashSetOf<String>()
                            json.beginObject()
                            while (json.hasNext()) {
                                val k = json.nextName()
                                if (!portable(k)) { json.skipValue(); continue }
                                require(keys.add(k))
                                val v: Any = when (k) {
                                    in flags -> json.nextBoolean()
                                    in numbers -> json.numberField().toInt()
                                    in positions -> json.numberField().toFloat()
                                    else -> json.stringField()
                                }
                                settingsEdits.add(k to requireNotNull(value(k, v)))
                            }
                            json.endObject()
                        }
                        else -> json.skipValue()
                    }
                }
                json.endObject()
                require(json.peek() == JsonToken.END_DOCUMENT && app && version && (hasItems || hasSettings))
            }
            fun commit(values: List<Pair<String, Any?>>): Boolean {
                if (values.isEmpty()) return true
                val ed = c.zeroPrefs.edit()
                for ((k, v) in values) {
                    when (v) {
                        null -> ed.remove(k)
                        is Boolean -> ed.putBoolean(k, v)
                        is Int -> ed.putInt(k, v)
                        is Long -> ed.putLong(k, v)
                        is Float -> ed.putFloat(k, v)
                        is String -> ed.putString(k, v)
                    }
                }
                return ed.commit()
            }
            val previous = c.zeroPrefs.all
            var prefsTouched = false
            try {
                Db(c).use { db ->
                    db.inTransaction {
                        for (item in items) {
                            val id = db.add(item.type, item.title, item.url, item.folder)
                            if (item.type == "b" && item.fav) db.favorite(id, true)
                            item.time?.let { db.setTime(id, it) }
                        }
                        prefsTouched = true
                        check(commit(settingsEdits))
                    }
                }
            } catch (e: Exception) {
                if (prefsTouched) commit(settingsEdits.map { (key, _) -> key to previous[key] })
                throw e
            }
            SiteConfig.invalidateCache()
            true
        } catch (_: Exception) { false }
    }

    private fun shallowJson(text: String): Boolean {
        var quoted = false
        var escaped = false
        var depth = 0
        for (ch in text) {
            if (escaped) escaped = false
            else if (quoted && ch == '\\') escaped = true
            else if (ch == '"') quoted = !quoted
            else if (!quoted && (ch == '{' || ch == '[')) {
                if (++depth > 12) return false
            } else if (!quoted && (ch == '}' || ch == ']')) {
                if (--depth < 0) return false
            }
        }
        return !quoted && depth == 0
    }
}

object BookmarkHtml {
    fun export(c: Context, output: Writer) {
        output.write("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<DL><p>\n")
        var folder = ""
        var count = 0
        Db(c).use { db ->
            db.forEachEntry("b") { e ->
                val url = siteUri(e.url)?.toString() ?: return@forEachEntry
                if (++count > MAX_BACKUP_ITEMS || e.title.length > 32768 || e.folder.length > 1024)
                    throw ExportLimitException()
                if (e.folder != folder) {
                    if (folder.isNotEmpty()) output.write("</DL><p>\n")
                    folder = e.folder
                    if (folder.isNotEmpty()) output.write("<DT><H3>${TextUtils.htmlEncode(folder)}</H3>\n<DL><p>\n")
                }
                output.append("<DT><A HREF=\"").append(TextUtils.htmlEncode(url)).append("\">")
                    .append(TextUtils.htmlEncode(e.title)).append("</A>\n")
            }
        }
        if (folder.isNotEmpty()) output.write("</DL><p>\n")
        output.write("</DL><p>\n")
    }

    fun import(c: Context, text: String): Int {
        require(text.length <= IMPORT_LIMIT)
        val db = Db(c)
        var count = 0
        try {
            fun plain(t: String) = if ('&' in t) Html.fromHtml(t, Html.FROM_HTML_MODE_LEGACY).toString() else t
            val stack = ArrayDeque<String>()
            var pendingFolder: String? = null
            // An HTML entity can be six characters. Apply the field limits to
            // the decoded values so our own escaped bookmarks round-trip.
            val token = Regex("""<DL[^<>]{0,1024}>|</DL>|<H3[^<>]{0,2048}>[^<]{0,6144}</H3>|<A\s[^<>]{0,4096}?\bHREF="([^"<>]{1,196608})"[^<>]{0,4096}>([^<]{0,196608})</A>""", RegexOption.IGNORE_CASE)
            db.inTransaction {
                token.findAll(text).forEach { m ->
                    val raw = m.value
                    when {
                        raw.startsWith("</", true) -> { if (stack.isNotEmpty()) stack.removeLast(); pendingFolder = null }
                        raw.startsWith("<DL", true) -> {
                            require(stack.size < 128)
                            stack.addLast(pendingFolder.orEmpty())
                            pendingFolder = null
                        }
                        raw.startsWith("<H3", true) -> {
                            pendingFolder = plain(raw.substringAfter('>').substringBeforeLast('<')).trim()
                                .also { require(it.length <= 1024) }
                        }
                        raw.startsWith("<A", true) -> {
                            val url = siteUri(plain(m.groupValues[1]))?.toString() ?: return@forEach
                            val title = plain(m.groupValues[2])
                            require(title.length <= 32768 && count < MAX_BACKUP_ITEMS)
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
