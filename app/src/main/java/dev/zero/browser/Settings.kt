package dev.zero.browser

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebSettings
import org.json.JSONObject

val Context.zeroPrefs get() = getSharedPreferences("zero", Context.MODE_PRIVATE)

// Every edit to a SharedPreferences file rewrites the whole XML at the next
// lifecycle flush. Large values therefore get files of their own, so changing a
// small setting never rewrites megabytes of scripts or filters on the main thread.
internal val Context.scriptPrefs get() = getSharedPreferences("zero_scripts", Context.MODE_PRIVATE)
internal val Context.filterPrefs get() = getSharedPreferences("zero_filters", Context.MODE_PRIVATE)
internal val Context.vaultPrefs get() = getSharedPreferences("zero_vault", Context.MODE_PRIVATE)
internal val Context.sessionPrefs get() = getSharedPreferences("zero_session", Context.MODE_PRIVATE)

/** Type-tolerant preference accessors: a value stored under the wrong type
 *  (legacy migration, hand-edited or imported backup) must never crash. */
// Android copies the complete preferences map for getAll(). Only use it to
// recover legacy values which actually have the wrong type.
fun SharedPreferences.prefBool(key: String, def: Boolean): Boolean = try {
    getBoolean(key, def)
} catch (_: ClassCastException) {
    when (val v = all[key]) {
        is Number -> v.toInt() != 0
        is String -> when (v.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> def }
        else -> def
    }
}

fun SharedPreferences.prefInt(key: String, def: Int): Int = try {
    getInt(key, def)
} catch (_: ClassCastException) {
    when (val v = all[key]) {
        is Number -> v.toInt()
        is Boolean -> if (v) 1 else 0
        is String -> v.toIntOrNull() ?: def
        else -> def
    }
}

fun SharedPreferences.prefFloat(key: String, def: Float): Float = try {
    getFloat(key, def)
} catch (_: ClassCastException) {
    when (val v = all[key]) {
        is Number -> v.toFloat()
        is String -> v.toFloatOrNull() ?: def
        else -> def
    }
}

fun SharedPreferences.prefString(key: String, def: String): String = try {
    getString(key, def) ?: def
} catch (_: ClassCastException) {
    all[key]?.toString() ?: def
}

/** User-agent presets. "Default" means the WebView's own user-agent. */
val userAgents: LinkedHashMap<String, String?> = linkedMapOf(
    "Default" to null,
    "Android (Phone)" to "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
    "Android (Tablet)" to "Mozilla/5.0 (Linux; Android 13; Pixel Tablet) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
    "Windows (Chrome)" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
    "Windows (IE 11)" to "Mozilla/5.0 (Windows NT 10.0; WOW64; Trident/7.0; rv:11.0) like Gecko",
    "macOS" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15",
    "iPhone" to "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1",
    "iPad" to "Mozilla/5.0 (iPad; CPU OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1",
    "Symbian" to "Mozilla/5.0 (Symbian/3; Series60/5.2 NokiaN8-00; Profile/MIDP-2.1 Configuration/CLDC-1.1) AppleWebKit/533.4 (KHTML, like Gecko) NokiaBrowser/7.3.1.37 Mobile Safari/533.4 3gpp-gba"
)

data class SiteSettings(
    val textZoom: Int = 100,
    val userAgent: String = "Default",
    val desktop: Boolean = false,
    val images: Boolean = true,
    val adblock: Boolean = true,
    val js: Boolean = true,
    val cookies: Boolean = true,
    val popups: String = "Ask first",
    val imagesWifiOnly: Boolean = false,
    val openApp: String = "Ask first",
    val redirect: Boolean = true,
    val microphone: String = "Ask first",
    val camera: String = "Ask first",
    val location: String = "Blocked",
    val clipboard: String = "Allow",
    val protectedMedia: String = "Ask first",
    val goBackNoReload: Boolean = true
)

/** Clipboard choices are Allow / Block / Ask first; older stored values
 *  ("Allowed"/"Blocked") are migrated on read. */
fun normalizeClipboard(v: String): String = when (v) {
    "Allowed" -> "Allow"
    "Blocked" -> "Block"
    "Allow", "Block", "Ask first" -> v
    else -> "Allow"
}

fun normalizePopups(v: Any?): String = when (v) {
    is Boolean -> if (v) "Ask first" else "Block"
    "Allow", "Block", "Ask first" -> v as String
    "Allowed" -> "Allow"
    "Blocked" -> "Block"
    else -> "Ask first"
}

fun normalizeTri(v: String): String = when (v) {
    "Blocked" -> "Block"
    "Allowed" -> "Allow"
    "Allow", "Block", "Ask first" -> v
    else -> "Ask first"
}

object SiteConfig {
    fun allowSsl(c: Context): Boolean = c.zeroPrefs.prefBool("allowssl", false)

    private val effectiveCache = HashMap<String, SiteSettings>()
    private var siteSnapshot: JSONObject? = null
    private var defaultSnapshot: SiteSettings? = null
    @Synchronized fun invalidateCache() {
        effectiveCache.clear()
        siteSnapshot = null
        defaultSnapshot = null
    }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("site_") ||
            key in setOf("sites", "textsize", "ua", "images", "adblock")) invalidateCache()
        if (key == null || key in pageLoadKeys) pageLoads.incrementAndGet()
    }

    // Settings that only take effect when the page is loaded again (document
    // scripts, user agent, JavaScript and layout policy). Returning from the
    // settings screens reloads the current page only when one of them changed.
    private val pageLoadKeys = setOf(
        "dnt", "gpc", "webrtc_off", "forcezoom", "expand_content", "font", "custom_fonts", "ua", "desktop_ua",
        "custom_uas", "sites", "site_js", "site_desktop", "site_images_wifi"
    )
    private val pageLoads = java.util.concurrent.atomic.AtomicLong()
    fun pageEpoch(): Long = pageLoads.get()

    fun observe(settings: SharedPreferences) {
        settings.registerOnSharedPreferenceChangeListener(settingsListener)
    }
    private const val KEY_SITES = "sites"

    fun defaults(c: Context): SiteSettings {
        val p = c.zeroPrefs
        return SiteSettings(
            textZoom = p.prefInt("textsize", 100).coerceIn(50, 200),
            userAgent = p.prefString("ua", "Default"),
            desktop = p.prefBool("site_desktop", false),
            images = p.prefBool("images", true),
            adblock = p.prefBool("adblock", true),
            js = p.prefBool("site_js", true),
            cookies = p.prefBool("site_cookies", true),
            popups = normalizePopups(p.prefString("site_popups", "Ask first")),
            imagesWifiOnly = p.prefBool("site_images_wifi", false),
            openApp = normalizeTri(p.prefString("site_open_app", "Ask first")),
            redirect = p.prefBool("site_redirect", true),
            microphone = normalizeTri(p.prefString("site_mic", "Ask first")),
            camera = normalizeTri(p.prefString("site_cam", "Ask first")),
            location = normalizeTri(p.prefString("site_loc", "Block")),
            clipboard = normalizeClipboard(p.prefString("site_clip", "Allow")),
            protectedMedia = normalizeTri(p.prefString("site_drm", "Ask first")),
            goBackNoReload = p.prefBool("site_goback", true)
        )
    }

    /** Parses a stored JSON object; if it is corrupt, salvages every intact
     *  "key":{...} entry instead of dropping all site configuration, and
     *  keeps the raw text under a backup key for inspection. */
    internal fun parseObjectSalvage(c: Context, prefKey: String): JSONObject {
        val raw = c.zeroPrefs.prefString(prefKey, "{}")
        if (raw.isBlank()) return JSONObject()
        try { return JSONObject(raw) } catch (_: Exception) {}
        try {
            if (!c.zeroPrefs.contains(prefKey + "_corrupt_backup")) {
                c.zeroPrefs.edit().putString(prefKey + "_corrupt_backup", raw).apply()
            }
        } catch (_: Exception) {}
        val out = JSONObject()
        var i = 0
        while (i < raw.length) {
            val keyStart = raw.indexOf('"', i)
            if (keyStart < 0) break
            val keyEnd = raw.indexOf('"', keyStart + 1)
            if (keyEnd < 0) break
            val key = raw.substring(keyStart + 1, keyEnd)
            var j = keyEnd + 1
            while (j < raw.length && (raw[j].isWhitespace() || raw[j] == ':')) j++
            if (j >= raw.length) break
            if (raw[j] == '{') {
                var depth = 0
                var k = j
                var inStr = false
                var esc = false
                while (k < raw.length) {
                    val ch = raw[k]
                    if (esc) esc = false
                    else if (ch == '\\' && inStr) esc = true
                    else if (ch == '"') inStr = !inStr
                    else if (!inStr && ch == '{') depth++
                    else if (!inStr && ch == '}') { depth--; if (depth == 0) { k++; break } }
                    k++
                }
                try { out.put(key, JSONObject(raw.substring(j, k))) } catch (_: Exception) {}
                i = k
            } else if (raw[j] == '"') {
                val vEnd = raw.indexOf('"', j + 1)
                if (vEnd < 0) break
                try { out.put(key, raw.substring(j + 1, vEnd)) } catch (_: Exception) {}
                i = vEnd + 1
            } else {
                i = keyEnd + 1
            }
        }
        return out
    }

    private fun all(c: Context): JSONObject = parseObjectSalvage(c, KEY_SITES)

    private fun saveAll(c: Context, obj: JSONObject) {
        c.zeroPrefs.edit().putString(KEY_SITES, obj.toString()).apply()
        invalidateCache()
    }

    // Only readers share the parsed object. Edits start with a separate copy.
    @Synchronized private fun override(c: Context, host: String): JSONObject? {
        if (host.isEmpty()) return null
        val snapshot = siteSnapshot ?: all(c).also { siteSnapshot = it }
        return snapshot.optJSONObject(normalizeHost(host))
    }

    fun hosts(c: Context): List<String> = all(c).keys().asSequence().sorted().toList()

    fun hasOverride(c: Context, host: String): Boolean = override(c, host) != null

    @Synchronized fun effective(c: Context, host: String?): SiteSettings {
        val key = normalizeHost(host.orEmpty())
        effectiveCache[key]?.let { return it }
        if (effectiveCache.size >= 512) effectiveCache.clear()
        return computeEffective(c, key).also { effectiveCache[key] = it }
    }

    private fun computeEffective(c: Context, host: String?): SiteSettings {
        val base = defaultSnapshot ?: defaults(c).also { defaultSnapshot = it }
        if (host.isNullOrEmpty()) return base
        val o = override(c, host) ?: return base
        return base.copy(
            textZoom = o.optInt("textZoom", base.textZoom).coerceIn(50, 200),
            userAgent = o.optString("userAgent", base.userAgent),
            desktop = o.optBoolean("desktop", base.desktop),
            images = o.optBoolean("images", base.images),
            adblock = o.optBoolean("adblock", base.adblock),
            js = o.optBoolean("js", base.js),
            cookies = base.cookies && o.optBoolean("cookies", true),
            popups = if (o.has("popups")) normalizePopups(o.opt("popups")) else base.popups,
            imagesWifiOnly = o.optBoolean("imagesWifiOnly", base.imagesWifiOnly),
            openApp = normalizeTri(o.optString("openApp", base.openApp)),
            redirect = o.optBoolean("redirect", base.redirect),
            microphone = normalizeTri(o.optString("microphone", base.microphone)),
            camera = normalizeTri(o.optString("camera", base.camera)),
            location = normalizeTri(o.optString("location", base.location)),
            clipboard = normalizeClipboard(o.optString("clipboard", base.clipboard)),
            protectedMedia = normalizeTri(o.optString("protectedMedia", base.protectedMedia)),
            goBackNoReload = o.optBoolean("goBackNoReload", base.goBackNoReload)
        )
    }

    /** host == null edits the "All sites" defaults. */
    fun set(c: Context, host: String?, field: String, value: Any?) {
        val p = c.zeroPrefs
        if (host.isNullOrEmpty()) {
            when (field) {
                "textZoom" -> p.edit().putInt("textsize", (value as? Number)?.toInt() ?: return).apply()
                "userAgent" -> p.edit().putString("ua", value as? String ?: return).apply()
                "images" -> p.edit().putBoolean("images", value as? Boolean ?: return).apply()
                "adblock" -> p.edit().putBoolean("adblock", value as? Boolean ?: return).apply()
                "desktop" -> p.edit().putBoolean("site_desktop", value as? Boolean ?: return).apply()
                "js" -> p.edit().putBoolean("site_js", value as? Boolean ?: return).apply()
                "cookies" -> p.edit().putBoolean("site_cookies", value as? Boolean ?: return).apply()
                "popups" -> p.edit().putString("site_popups", value as? String ?: return).apply()
                "imagesWifiOnly" -> p.edit().putBoolean("site_images_wifi", value as? Boolean ?: return).apply()
                "openApp" -> p.edit().putString("site_open_app", value as? String ?: return).apply()
                "redirect" -> p.edit().putBoolean("site_redirect", value as? Boolean ?: return).apply()
                "microphone" -> p.edit().putString("site_mic", value as? String ?: return).apply()
                "camera" -> p.edit().putString("site_cam", value as? String ?: return).apply()
                "location" -> p.edit().putString("site_loc", value as? String ?: return).apply()
                "clipboard" -> p.edit().putString("site_clip", value as? String ?: return).apply()
                "protectedMedia" -> p.edit().putString("site_drm", value as? String ?: return).apply()
                "goBackNoReload" -> p.edit().putBoolean("site_goback", value as? Boolean ?: return).apply()
            }
            invalidateCache()
            return
        }
        val key = normalizeHost(host)
        if (key.isEmpty()) return
        val all = all(c)
        val o = all.optJSONObject(key) ?: JSONObject()
        o.put(field, value)
        all.put(key, o)
        saveAll(c, all)
    }

    /** Creates an (empty) override entry so an added site shows in the list. */
    fun ensureHost(c: Context, host: String) {
        val key = normalizeHost(host)
        if (key.isEmpty()) return
        val all = all(c)
        if (!all.has(key)) {
            all.put(key, JSONObject())
            saveAll(c, all)
        }
    }

    /** Raw override value for one field, or null when the site follows defaults. */
    fun overrideField(c: Context, host: String, field: String): Any? {
        val o = override(c, host) ?: return null
        return if (o.has(field)) o.opt(field) else null
    }

    fun removeField(c: Context, host: String, field: String) {
        val key = normalizeHost(host)
        val all = all(c)
        val o = all.optJSONObject(key) ?: return
        o.remove(field)
        if (o.length() == 0) all.remove(key) else all.put(key, o)
        saveAll(c, all)
    }

    fun clear(c: Context, host: String) {
        val all = all(c)
        all.remove(normalizeHost(host))
        saveAll(c, all)
    }

    private class UserAgentList(val raw: String, val values: LinkedHashMap<String, String>)
    // Resolved on every navigation through userAgentString().
    @Volatile private var userAgentList: UserAgentList? = null

    fun customUserAgents(c: Context): LinkedHashMap<String, String> {
        val raw = c.zeroPrefs.prefString("custom_uas", "{}")
        userAgentList?.takeIf { it.raw == raw }?.let { return LinkedHashMap(it.values) }
        val out = linkedMapOf<String, String>()
        try {
            val o = parseObjectSalvage(c, "custom_uas")
            for (k in o.keys()) out[k] = o.optString(k)
        } catch (err: Exception) { ZLog.w("Settings", "Error in customUserAgents", err) }
        userAgentList = UserAgentList(raw, out)
        return LinkedHashMap(out)
    }

    fun addCustomUserAgent(c: Context, name: String, ua: String) {
        val o = parseObjectSalvage(c, "custom_uas")
        o.put(name, ua)
        c.zeroPrefs.edit().putString("custom_uas", o.toString()).apply()
        userAgentList = null
    }

    fun allUserAgentNames(c: Context): List<String> = userAgents.keys.toList() + customUserAgents(c).keys.filter { it !in userAgents }

    fun userAgentValue(c: Context, name: String): String? =
        if (userAgents.containsKey(name)) userAgents[name] else customUserAgents(c)[name]

    fun userAgentString(c: Context, host: String?, desktop: Boolean? = null): String {
        val s = effective(c, host)
        val p = c.zeroPrefs
        val mobile = s.userAgent.isEmpty() || s.userAgent == "Default" ||
            s.userAgent.startsWith("Android") || s.userAgent == "iPhone"
        val name = if ((desktop ?: s.desktop) && mobile) {
            (p.prefString("desktop_ua", "Windows (Chrome)"))
                .let { if (it == "Default") "Windows (Chrome)" else it }
        } else s.userAgent.ifEmpty { "Default" }
        val preset = userAgentValue(c, name) ?: userAgentValue(c, "Default")
        return preset ?: defaultUserAgent(c)
    }

    @Volatile private var cachedDefault: String? = null
    fun defaultUserAgent(c: Context): String {
        cachedDefault?.let { return it }
        val ua = try { WebSettings.getDefaultUserAgent(c) } catch (_: Exception) { "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36" }
        cachedDefault = ua
        return ua
    }
}
