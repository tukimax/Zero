package dev.zero.browser

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object AdBlock {
    // Adblock Plus compatible default filter lists.
    const val EASYLIST = "https://easylist-downloads.adblockplus.org/easylist.txt"
    const val EASYPRIVACY = "https://easylist-downloads.adblockplus.org/easyprivacy.txt"
    const val ANTIADBLOCK = "https://easylist-downloads.adblockplus.org/antiadblockfilters.txt"
    private const val OLD_UBLOCK = "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt"
    private const val OLD_UBLOCK_PRIVACY = "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/privacy.txt"
    private const val OLD_EASYLIST = "https://easylist.to/easylist/easylist.txt"
    private const val KEY_SUBS = "adblock_subs"
    private const val KEY_SUBS_VERSION = "adblock_subs_version"
    private const val KEY_CUSTOM = "custom_filters"
    private const val KEY_STATS = "adblock_stats"
    private val blockedCounter = AtomicLong(0)

    @Volatile private var engine: NetworkEngine = EMPTY_ENGINE
    @Volatile private var appContext: Context? = null
    @Volatile private var initialized = false
    @Volatile private var lastUpdate = 0L

    fun blockedCount(): Long = blockedCounter.get()
    fun noteBlocked() { blockedCounter.incrementAndGet() }

    fun init(c: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            appContext = c.applicationContext
        }
        val app = c.applicationContext
        // Built-in + custom filters are parsed synchronously so blocking works offline right away.
        try {
            engine = buildEngine(app, includeCachedSubs = false)
        } catch (err: Exception) { ZLog.w("AdBlock", "Error in init", err) }
        Thread {
            try {
                engine = buildEngine(app, includeCachedSubs = true)
                val subs = subscriptions(app)
                val now = System.currentTimeMillis()
                var changed = false
                val days = when (app.zeroPrefs.getString("adblock_update_interval", "3 days")) {
                    "Never" -> 0
                    "1 day" -> 1
                    "7 days" -> 7
                    else -> 3
                }
                val stale = days * 24L * 60 * 60 * 1000
                for (s in subs) {
                    if (!s.enabled) continue
                    val cf = cacheFile(app, s.url)
                    if (!cf.exists() || (days > 0 && now - s.updated > stale)) {
                        try {
                            val text = download(s.url)
                            cf.writeText(text, Charsets.UTF_8)
                            s.updated = now
                            s.rules = ruleCount(text)
                            changed = true
                        } catch (err: Exception) { ZLog.w("AdBlock", "Error in init", err) }
                    } else if (s.rules == 0 && s.updated > 0) {
                        val n = ruleCount(cf.readText(Charsets.UTF_8))
                        if (n > 0) { s.rules = n; changed = true }
                    }
                }
                if (changed) { saveDownloadInfo(app, subs); engine = buildEngine(app, includeCachedSubs = true); lastUpdate = now }
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in init", err) }
        }.start()
    }

    private fun ruleCount(text: String): Int = text.lineSequence().count { l ->
        val t = l.trim()
        t.isNotEmpty() && !t.startsWith("!") && !t.startsWith("[")
    }

    private fun cacheFile(c: Context, url: String): File {
        val dir = File(c.filesDir, "adblock").also { it.mkdirs() }
        return File(dir, Integer.toHexString(url.hashCode()) + ".txt")
    }

    fun subscriptions(c: Context): MutableList<AdSubscription> {
        val prefs = c.zeroPrefs
        val raw = prefs.getString(KEY_SUBS, "")
        val existing = mutableListOf<AdSubscription>()
        if (!raw.isNullOrEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    existing.add(AdSubscription(
                        o.optString("name", "Filter list"), o.optString("url", ""),
                        o.optBoolean("enabled", false), o.optLong("updated", 0L), o.optInt("rules", 0)
                    ))
                }
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in subscriptions", err) }
        }
        if (raw.isNullOrEmpty() || prefs.getInt(KEY_SUBS_VERSION, 1) < 2) {
            val oldDefaults = setOf(OLD_UBLOCK, OLD_UBLOCK_PRIVACY, OLD_EASYLIST)
            val newDefaults = setOf(EASYLIST, EASYPRIVACY, ANTIADBLOCK)
            val custom = existing.filter { it.url !in oldDefaults && it.url !in newDefaults && it.url.isNotBlank() }
            val list = mutableListOf(
                AdSubscription("EasyList", EASYLIST, true),
                AdSubscription("EasyPrivacy", EASYPRIVACY, true),
                AdSubscription("Anti-Adblock", ANTIADBLOCK, true)
            )
            list.addAll(custom)
            saveSubscriptions(c, list)
            prefs.edit().putInt(KEY_SUBS_VERSION, 2).apply()
            return list
        }
        return existing
    }

    fun saveSubscriptions(c: Context, list: List<AdSubscription>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("name", s.name); put("url", s.url); put("enabled", s.enabled)
                put("updated", s.updated); put("rules", s.rules)
            })
        }
        c.zeroPrefs.edit().putString(KEY_SUBS, arr.toString()).apply()
    }

    /** Re-reads the list before saving, so toggles or removals made during a download survive. */
    private fun saveDownloadInfo(c: Context, done: List<AdSubscription>) = synchronized(this) {
        val latest = subscriptions(c)
        for (d in done) latest.firstOrNull { it.url == d.url }?.let { it.updated = d.updated; it.rules = d.rules }
        saveSubscriptions(c, latest)
    }

    private fun fetchAndRebuild(c: Context, url: String, done: (() -> Unit)? = null) {
        val app = c.applicationContext
        Thread {
            try {
                val text = download(url)
                cacheFile(app, url).writeText(text, Charsets.UTF_8)
                saveDownloadInfo(app, listOf(AdSubscription("", url, true, System.currentTimeMillis(), ruleCount(text))))
                engine = buildEngine(app, includeCachedSubs = true)
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in fetchAndRebuild", err) }
            Handler(Looper.getMainLooper()).post { done?.invoke() }
        }.start()
    }

    @Synchronized fun addSubscription(c: Context, name: String, url: String, done: (() -> Unit)? = null) {
        val list = subscriptions(c)
        if (list.none { it.url == url }) {
            list.add(AdSubscription(name.ifBlank { url }, url, true))
            saveSubscriptions(c, list)
            fetchAndRebuild(c, url, done)
        } else {
            Handler(Looper.getMainLooper()).post { done?.invoke() }
        }
    }

    @Synchronized fun removeSubscription(c: Context, url: String) {
        val list = subscriptions(c)
        list.removeAll { it.url == url }
        saveSubscriptions(c, list)
        cacheFile(c, url).delete()
        rebuildAsync(c) { }
    }

    @Synchronized fun setSubscriptionEnabled(c: Context, url: String, enabled: Boolean, done: (() -> Unit)? = null) {
        val list = subscriptions(c)
        list.firstOrNull { it.url == url }?.enabled = enabled
        saveSubscriptions(c, list)
        val cf = cacheFile(c, url)
        if (enabled && !cf.exists()) fetchAndRebuild(c, url, done)
        else rebuildAsync(c) { done?.invoke() }
    }

    fun customFilters(c: Context): String = c.zeroPrefs.getString(KEY_CUSTOM, "") ?: ""

    fun saveCustomFilters(c: Context, text: String) {
        c.zeroPrefs.edit().putString(KEY_CUSTOM, text).apply()
        rebuildAsync(c) { }
    }

    fun appendCustomRule(c: Context, rule: String, onReady: () -> Unit) {
        val app = c.applicationContext
        val old = customFilters(app)
        if (old.lines().any { it.trim() == rule.trim() }) {
            Handler(Looper.getMainLooper()).post { onReady() }
            return
        }
        val text = if (old.isBlank()) rule else old.trimEnd() + "\n" + rule
        app.zeroPrefs.edit().putString(KEY_CUSTOM, text).apply()
        rebuildAsync(app) { onReady() }
    }

    fun rebuildAsync(c: Context, done: () -> Unit = {}) {
        val app = c.applicationContext
        Thread {
            try {
                val e = buildEngine(app, includeCachedSubs = true)
                engine = e
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in rebuildAsync", err) }
            Handler(Looper.getMainLooper()).post { done() }
        }.start()
    }

    fun updateAll(c: Context, callback: (ok: Int, failed: Int) -> Unit) {
        val app = c.applicationContext
        Thread {
            var ok = 0
            var failed = 0
            val subs = subscriptions(app)
            val now = System.currentTimeMillis()
            for (s in subs) {
                if (!s.enabled) continue
                try {
                    val text = download(s.url)
                    cacheFile(app, s.url).writeText(text, Charsets.UTF_8)
                    s.updated = now
                    s.rules = ruleCount(text)
                    ok++
                } catch (_: Exception) { failed++ }
            }
            saveDownloadInfo(app, subs)
            try { engine = buildEngine(app, includeCachedSubs = true); lastUpdate = now } catch (err: Exception) { ZLog.w("AdBlock", "Error in updateAll", err) }
            Handler(Looper.getMainLooper()).post { callback(ok, failed) }
        }.start()
    }

    private fun download(url: String): String {
        var current = url
        for (i in 0 until 5) {
            val con = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000; readTimeout = 30000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Zero Browser/0.4 (Android)")
            }
            val code = con.responseCode
            if (code in 300..399) {
                val loc = con.getHeaderField("Location") ?: break
                current = URL(URL(current), loc).toString()
                con.disconnect()
                continue
            }
            if (code !in 200..299) { con.disconnect(); throw IllegalStateException("HTTP $code") }
            val len = con.contentLengthLong
            if (len > 30L * 1024 * 1024) { con.disconnect(); throw IllegalStateException("Too large") }
            try {
                return con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally { con.disconnect() }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun buildEngine(c: Context, includeCachedSubs: Boolean): NetworkEngine {
        val b = EngineBuilder()
        val p = c.zeroPrefs
        val sources = ArrayList<() -> String>()
        if (p.getBoolean("adblock", true) && p.getBoolean("adblock_builtin", true)) {
            sources.add { c.assets.open("builtin-filters.txt").bufferedReader().use { it.readText() } }
        }
        val custom = customFilters(c)
        if (custom.isNotBlank()) sources.add { custom }
        if (includeCachedSubs) {
            for (s in subscriptions(c)) {
                if (!s.enabled) continue
                val f = cacheFile(c, s.url)
                if (f.exists()) sources.add { f.readText(Charsets.UTF_8) }
            }
        }
        fun each(action: (String) -> Unit) = sources.forEach { source ->
            try { action(source()) } catch (err: Exception) { ZLog.w("AdBlock", "Error in buildEngine", err) }
        }
        each { b.scanBadFilters(it) }
        each { b.parse(it) }
        val e = b.build()
        p.edit().putString(KEY_STATS, "${e.networkCount} network, ${e.cosmeticCount} cosmetic, ${e.scriptletCount} scriptlet rules").apply()
        return e
    }

    fun stats(c: Context): String = c.zeroPrefs.getString(KEY_STATS, "No filters loaded") ?: "No filters loaded"

    fun isPageWhitelisted(pageUrl: String, pageHost: String): Boolean = engine.isPageWhitelisted(pageUrl, pageHost)

    fun isBlocked(url: String, host: String, pageUrl: String, pageHost: String, type: ReqType): Boolean =
        engine.match(url, host, pageUrl, pageHost, type)

    fun cosmetic(pageUrl: String, host: String): Pair<String, String> = engine.cosmetic(pageUrl, host)

    fun classifyType(url: String, headers: Map<String, String>?, mainFrame: Boolean): ReqType {
        if (mainFrame) return ReqType.DOCUMENT
        val h = headers ?: emptyMap()
        val dest = h.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest", true) || it.key.equals("X-Requested-With", true) }?.value?.lowercase() ?: ""
        when (dest) {
            "script", "worker", "sharedworker" -> return ReqType.SCRIPT
            "style" -> return ReqType.STYLESHEET
            "image" -> return ReqType.IMAGE
            "font" -> return ReqType.FONT
            "video", "audio", "track" -> return ReqType.MEDIA
            "iframe", "frame", "fencedframe" -> return ReqType.SUBDOCUMENT
            "empty" -> return ReqType.XHR
            "document" -> return ReqType.SUBDOCUMENT
        }
        if (dest == "xmlhttprequest") return ReqType.XHR
        val accept = h.entries.firstOrNull { it.key.equals("Accept", true) }?.value?.lowercase() ?: ""
        if ("text/css" in accept) return ReqType.STYLESHEET
        if ("text/html" in accept) return ReqType.SUBDOCUMENT
        if ("javascript" in accept || "ecmascript" in accept) return ReqType.SCRIPT
        if ("image/" in accept) return ReqType.IMAGE
        if ("font/" in accept) return ReqType.FONT
        if ("video/" in accept || "audio/" in accept) return ReqType.MEDIA
        if ("application/json" in accept || "text/plain" in accept) return ReqType.XHR
        val path = try { Uri.parse(url).path ?: "" } catch (_: Exception) { "" }
        val ext = path.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "js", "mjs" -> ReqType.SCRIPT
            "css" -> ReqType.STYLESHEET
            "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "avif" -> ReqType.IMAGE
            "woff", "woff2", "ttf", "otf", "eot" -> ReqType.FONT
            "mp4", "webm", "mp3", "m4a", "ogg", "wav", "flac", "m3u8", "mpd", "mov", "mkv", "avi", "aac", "opus" -> ReqType.MEDIA
            "html", "htm" -> ReqType.SUBDOCUMENT
            "json", "xml" -> ReqType.XHR
            else -> ReqType.OTHER
        }
    }

    /** Blocker page returned for blocked main-frame navigations. */
    fun blockedPageHtml(url: String): String =
        "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>body{font-family:sans-serif;background:#fff;color:#222;display:flex;min-height:100vh;align-items:center;justify-content:center;margin:0;padding:24px;text-align:center}div{max-width:420px}h2{margin:0 0 12px}p{color:#666;font-size:14px;word-break:break-all}</style></head><body><div><h2>Page blocked</h2><p>This page was blocked by your ad blocker.</p><p>${url.replace("&", "&amp;").replace("<", "&lt;")}</p></div></body></html>"
}
