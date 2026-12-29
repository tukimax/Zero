package dev.zero.browser

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebSettings
import org.json.JSONObject

val Context.zeroPrefs get() = getSharedPreferences("zero", Context.MODE_PRIVATE)

fun SharedPreferences.prefBool(key: String, def: Boolean): Boolean = try {
    getBoolean(key, def)
} catch (_: ClassCastException) {
    try { getInt(key, if (def) 1 else 0) != 0 } catch (_: Exception) { def }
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
    val popups: Boolean = true,
    val openApp: String = "Ask first",
    val redirect: Boolean = true,
    val microphone: String = "Ask first",
    val camera: String = "Ask first",
    val location: String = "Blocked",
    val clipboard: String = "Allowed",
    val goBackNoReload: Boolean = true
)

object SiteConfig {
    private const val KEY_SITES = "sites"
    private const val KEY_ALLOW_SSL = "allowssl"

    fun defaults(c: Context): SiteSettings {
        val p = c.zeroPrefs
        return SiteSettings(
            textZoom = p.getInt("textsize", 100),
            userAgent = p.getString("ua", "Default") ?: "Default",
            desktop = p.getBoolean("site_desktop", false),
            images = p.getBoolean("images", true),
            adblock = p.getBoolean("adblock", true),
            js = p.getBoolean("site_js", true),
            cookies = p.getBoolean("site_cookies", true),
            popups = p.getBoolean("site_popups", true),
            openApp = p.getString("site_open_app", "Ask first") ?: "Ask first",
            redirect = p.getBoolean("site_redirect", true),
            microphone = p.getString("site_mic", "Ask first") ?: "Ask first",
            camera = p.getString("site_cam", "Ask first") ?: "Ask first",
            location = p.getString("site_loc", "Blocked") ?: "Blocked",
            clipboard = p.getString("site_clip", "Allowed") ?: "Allowed",
            goBackNoReload = p.getBoolean("site_goback", true)
        )
    }

    private fun all(c: Context): JSONObject {
        val raw = c.zeroPrefs.getString(KEY_SITES, "{}") ?: "{}"
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    private fun saveAll(c: Context, obj: JSONObject) {
        c.zeroPrefs.edit().putString(KEY_SITES, obj.toString()).apply()
    }

    private fun override(c: Context, host: String): JSONObject? {
        if (host.isEmpty()) return null
        val all = all(c)
        return all.optJSONObject(host.lowercase())
    }

    fun hosts(c: Context): List<String> = all(c).keys().asSequence().sorted().toList()

    fun hasOverride(c: Context, host: String): Boolean = override(c, host) != null

    fun effective(c: Context, host: String?): SiteSettings {
        val base = defaults(c)
        if (host.isNullOrEmpty()) return base
        val o = override(c, host) ?: return base
        return base.copy(
            textZoom = o.optInt("textZoom", base.textZoom),
            userAgent = o.optString("userAgent", base.userAgent),
            desktop = o.optBoolean("desktop", base.desktop),
            images = o.optBoolean("images", base.images),
            adblock = o.optBoolean("adblock", base.adblock),
            js = o.optBoolean("js", base.js),
            cookies = o.optBoolean("cookies", base.cookies),
            popups = o.optBoolean("popups", base.popups),
            openApp = o.optString("openApp", base.openApp),
            redirect = o.optBoolean("redirect", base.redirect),
            microphone = o.optString("microphone", base.microphone),
            camera = o.optString("camera", base.camera),
            location = o.optString("location", base.location),
            clipboard = o.optString("clipboard", base.clipboard),
            goBackNoReload = o.optBoolean("goBackNoReload", base.goBackNoReload)
        )
    }

    /** host == null edits the "All sites" defaults. */
    fun set(c: Context, host: String?, field: String, value: Any?) {
        val p = c.zeroPrefs
        if (host.isNullOrEmpty()) {
            when (field) {
                "textZoom" -> p.edit().putInt("textsize", value as Int).apply()
                "userAgent" -> p.edit().putString("ua", value as String).apply()
                "images" -> p.edit().putBoolean("images", value as Boolean).apply()
                "adblock" -> p.edit().putBoolean("adblock", value as Boolean).apply()
                "desktop" -> p.edit().putBoolean("site_desktop", value as Boolean).apply()
                "js" -> p.edit().putBoolean("site_js", value as Boolean).apply()
                "cookies" -> p.edit().putBoolean("site_cookies", value as Boolean).apply()
                "popups" -> p.edit().putBoolean("site_popups", value as Boolean).apply()
                "openApp" -> p.edit().putString("site_open_app", value as String).apply()
                "redirect" -> p.edit().putBoolean("site_redirect", value as Boolean).apply()
                "microphone" -> p.edit().putString("site_mic", value as String).apply()
                "camera" -> p.edit().putString("site_cam", value as String).apply()
                "location" -> p.edit().putString("site_loc", value as String).apply()
                "clipboard" -> p.edit().putString("site_clip", value as String).apply()
                "goBackNoReload" -> p.edit().putBoolean("site_goback", value as Boolean).apply()
            }
            return
        }
        val key = host.lowercase()
        val all = all(c)
        val o = all.optJSONObject(key) ?: JSONObject()
        o.put(field, value)
        all.put(key, o)
        saveAll(c, all)
    }

    fun clear(c: Context, host: String) {
        val all = all(c)
        all.remove(host.lowercase())
        saveAll(c, all)
    }

    fun desktopDefault(c: Context): Boolean = c.zeroPrefs.getBoolean("site_desktop", false)
    fun allowSsl(c: Context): Boolean = c.zeroPrefs.getBoolean(KEY_ALLOW_SSL, false)

    fun customUserAgents(c: Context): LinkedHashMap<String, String> {
        val out = linkedMapOf<String, String>()
        try {
            val o = JSONObject(c.zeroPrefs.getString("custom_uas", "{}") ?: "{}")
            for (k in o.keys()) out[k] = o.optString(k)
        } catch (err: Exception) { ZLog.w("Settings", "Error in customUserAgents", err) }
        return out
    }

    fun addCustomUserAgent(c: Context, name: String, ua: String) {
        val o = try { JSONObject(c.zeroPrefs.getString("custom_uas", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        o.put(name, ua)
        c.zeroPrefs.edit().putString("custom_uas", o.toString()).apply()
    }

    fun allUserAgentNames(c: Context): List<String> = userAgents.keys.toList() + customUserAgents(c).keys.filter { it !in userAgents }

    fun userAgentValue(c: Context, name: String): String? =
        if (userAgents.containsKey(name)) userAgents[name] else customUserAgents(c)[name]

    fun userAgentString(c: Context, host: String?): String {
        val s = effective(c, host)
        val p = c.zeroPrefs
        val mobile = s.userAgent.isEmpty() || s.userAgent == "Default" ||
            s.userAgent.startsWith("Android") || s.userAgent == "iPhone"
        val name = if (s.desktop && mobile) {
            (p.getString("desktop_ua", "Windows (Chrome)") ?: "Windows (Chrome)")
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
