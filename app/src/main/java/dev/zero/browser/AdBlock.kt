package dev.zero.browser

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Skip oversized lines without letting readLine() allocate an entire subscription. */
private fun Reader.filterLines(): Sequence<String> = sequence {
    val buffer = CharArray(16 * 1024)
    val line = CharArray(MAX_FILTER_LINE)
    var size = 0
    while (true) {
        val count = this@filterLines.read(buffer)
        if (count < 0) break
        if (count == 0) throw IOException("Empty filter read")
        for (i in 0 until count) {
            val ch = buffer[i]
            if (ch == '\u0000') throw IOException("Invalid filter data")
            if (ch == '\n' || ch == '\r') {
                if (size in 1..line.size) yield(line.concatToString(0, size))
                size = 0
            } else if (size < line.size) line[size++] = ch
            else if (size == line.size) {
                // Dropping an opening directive could activate an entire
                // unsupported branch. Keep the previous subscription instead.
                val prefix = line.concatToString().removePrefix("\uFEFF").trimStart()
                if (prefix.isEmpty() || prefix == "!" || prefix.startsWith("!#"))
                    throw IOException("Oversized filter directive")
                size++
            }
        }
    }
    if (size in 1..line.size) yield(line.concatToString(0, size))
}

object AdBlock {
    // Adblock Plus compatible default filter lists.
    const val EASYLIST = "https://easylist-downloads.adblockplus.org/easylist.txt"
    const val EASYPRIVACY = "https://easylist-downloads.adblockplus.org/easyprivacy.txt"
    const val ANTIADBLOCK = "https://easylist-downloads.adblockplus.org/antiadblockfilters.txt"
    private const val KEY_SUBS = "adblock_subs"
    private const val KEY_SUBS_VERSION = "adblock_subs_version"
    private const val KEY_CUSTOM = "custom_filters"
    private const val KEY_STATS = "adblock_stats"
    private val blockedCounter = AtomicLong(0)
    private const val MAX_LIST_BYTES = 16 * 1024 * 1024
    private const val MAX_BUILD_BYTES = 64L * 1024 * 1024
    internal const val MAX_CUSTOM = 512 * 1024

    @Volatile private var engine: NetworkEngine = EMPTY_ENGINE
    @Volatile var engineVersion = 0L
        private set
    @Volatile private var initialized = false
    internal var onChanged: (() -> Unit)? = null
    // Parsing filter lists is heavy and must not compete with page rendering.
    private fun background(name: String) = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, name)
    }
    private val builds = background("zero-filters")
    private val updates = background("zero-filter-updates")
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var building = false
    private var rebuildGeneration = 0L
    private val callbacks = ArrayList<() -> Unit>()
    private var deliveryPosted = false
    private var engineChanged = false
    private val pendingUpdates = mutableMapOf<Pair<String?, Boolean>, MutableList<(Int, Int) -> Unit>>()
    private val firstLoad = java.util.concurrent.CountDownLatch(1)

    fun blockedCount(): Long = blockedCounter.get()
    fun noteBlocked() { blockedCounter.incrementAndGet() }

    @Synchronized fun init(c: Context) {
        if (initialized) return
        initialized = true
        val app = c.applicationContext
        builds.execute {
            val loaded = try {
                engine = buildEngine(app, includeCachedSubs = false)
                engineVersion++
                true
            } catch (e: Exception) {
                ZLog.w("AdBlock", "Offline filters unavailable", e)
                false
            }
            try {
                if (subscriptions(app).any { it.enabled && cacheFile(app, it.url).isFile }) rebuildAsync(app)
            } finally {
                firstLoad.countDown()
                deliverCallbacks(loaded)
            }
        }
        updates.execute {
            // Ignore old hashCode-based filenames: two different sources could share one.
            val obsolete = Regex("(?:[0-9a-f]{1,8}\\.txt|filter[0-9-]+\\.tmp)")
            File(app.filesDir, "adblock").listFiles()?.filter { obsolete.matches(it.name) }?.forEach { it.delete() }
        }
        if (app.zeroPrefs.prefBool("adblock", true)) refresh(app, automatic = true)
    }

    private fun cacheFile(c: Context, url: String): File {
        val dir = File(c.filesDir, "adblock").also { it.mkdirs() }
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(dir, android.util.Base64.encodeToString(key,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING) + ".txt")
    }

    @Synchronized fun subscriptions(c: Context): MutableList<AdSubscription> {
        val prefs = c.zeroPrefs
        val raw = prefs.prefString(KEY_SUBS, "")
        val existing = mutableListOf<AdSubscription>()
        if (!raw.isNullOrEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("url", "")
                    existing.add(AdSubscription(
                        o.optString("name", "Filter list"), url,
                        o.optBoolean("enabled", false) && siteUri(url, true) != null,
                        o.optLong("updated", 0L), o.optInt("rules", 0)
                    ))
                }
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in subscriptions", err) }
        }
        val defaults = listOf(
            "EasyList" to EASYLIST,
            "EasyPrivacy" to EASYPRIVACY,
            "Adblock Warning Removal" to ANTIADBLOCK
        )
        if (raw.isNullOrEmpty()) {
            val list = defaults.map { (name, url) -> AdSubscription(name, url, true) }.toMutableList()
            saveSubscriptions(c, list)
            prefs.edit().putInt(KEY_SUBS_VERSION, 4).apply()
            return list
        }
        if (prefs.prefInt(KEY_SUBS_VERSION, 1) < 4) {
            // Migration only. Remove exact matches from older installations
            // before the updater or the filter engine sees the subscriptions.
            val retiredDefaults = setOf(
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/quick-fixes.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/privacy.txt"
            )
            // Keep custom subscriptions and the user's on/off choices.
            val list = existing.filter { it.url !in retiredDefaults }.toMutableList()
            for ((name, url) in defaults) {
                val prev = list.firstOrNull { it.url == url }
                if (prev == null) list.add(AdSubscription(name, url, true))
                else if (prev.name == "Anti-Adblock") prev.name = name
            }
            // Defaults first, in the reference order.
            val ordered = defaults.mapNotNull { (_, url) -> list.firstOrNull { it.url == url } } +
                list.filter { sub -> defaults.none { it.second == sub.url } }
            saveSubscriptions(c, ordered.toMutableList())
            prefs.edit().putInt(KEY_SUBS_VERSION, 4).apply()
            return ordered.toMutableList()
        }
        return existing
    }

    private fun saveSubscriptions(c: Context, list: List<AdSubscription>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("name", s.name); put("url", s.url); put("enabled", s.enabled)
                put("updated", s.updated); put("rules", s.rules)
            })
        }
        c.zeroPrefs.edit().putString(KEY_SUBS, arr.toString()).apply()
    }

    @Synchronized fun addSubscription(c: Context, name: String, url: String, done: (Boolean) -> Unit) {
        val list = subscriptions(c)
        if (siteUri(url, true) != null && list.size < 64 && list.none { it.url == url }) {
            list.add(AdSubscription(name.ifBlank { url }.take(256), url, true))
            saveSubscriptions(c, list)
            refresh(c, url) { ok, _ -> done(ok == 1) }
        } else main.post { done(false) }
    }

    @Synchronized fun removeSubscription(c: Context, url: String) {
        val list = subscriptions(c)
        list.removeAll { it.url == url }
        saveSubscriptions(c, list)
        discardCache(c.applicationContext, url)
        rebuildAsync(c)
    }

    private fun discardCache(app: Context, url: String) {
        updates.execute {
            // A user can add the URL back while an earlier refresh is finishing.
            if (subscriptions(app).none { it.url == url }) cacheFile(app, url).delete()
        }
    }

    @Synchronized fun setSubscriptionEnabled(c: Context, url: String, enabled: Boolean, done: (() -> Unit)? = null) {
        val list = subscriptions(c)
        if (enabled && siteUri(url, true) == null) { main.post { done?.invoke() }; return }
        list.firstOrNull { it.url == url }?.enabled = enabled
        saveSubscriptions(c, list)
        if (enabled) {
            // Activate a cached list immediately, even while another update is queued.
            rebuildAsync(c)
            refresh(c, url, automatic = true) { _, _ -> done?.invoke() }
        } else rebuildAsync(c, done)
    }

    fun customFilters(c: Context): String = c.filterPrefs.prefString(KEY_CUSTOM, "")

    @Synchronized fun saveCustomFilters(c: Context, text: String): Boolean {
        val old = customFilters(c)
        if (text == old) return true
        if (text.length > maxOf(MAX_CUSTOM, old.length) || '\u0000' in text ||
            text.lineSequence().any { it.length > MAX_FILTER_LINE }) return false
        c.filterPrefs.edit().putString(KEY_CUSTOM, text).apply()
        rebuildAsync(c)
        return true
    }

    @Synchronized fun appendCustomRule(
        c: Context, rule: String, opposite: String? = null, onReady: () -> Unit
    ): Boolean {
        val app = c.applicationContext
        if (rule.isBlank() || '\n' in rule || '\r' in rule || AbpFilters.rule(rule) == null) return false
        val old = customFilters(app)
        val text = AbpFilters.withRule(old, rule, opposite)
        if (text == old) {
            afterRebuild(onReady)
            return true
        }
        if (text.length > MAX_CUSTOM) return false
        app.filterPrefs.edit().putString(KEY_CUSTOM, text).apply()
        rebuildAsync(app, onReady)
        return true
    }

    /** Run on the UI thread once pending edits have reached the active engine. */
    @Synchronized internal fun afterRebuild(action: () -> Unit) {
        callbacks.add(action)
        deliverCallbacks()
    }

    // A new edit can arrive between the worker publishing its engine and the
    // UI handling the post. Keep the callbacks queued until the UI rechecks.
    @Synchronized private fun deliverCallbacks(changed: Boolean = false) {
        if (changed) engineChanged = true
        if (building || deliveryPosted || (initialized && firstLoad.count != 0L)) return
        if (callbacks.isEmpty() && !engineChanged) return
        deliveryPosted = true
        main.post {
            val (ready, notify) = synchronized(this) {
                deliveryPosted = false
                if (building) return@post
                val actions = callbacks.toList()
                callbacks.clear()
                val notify = engineChanged
                engineChanged = false
                actions to notify
            }
            for (action in ready) try { action() }
            catch (e: RuntimeException) { ZLog.w("AdBlock", "Filter callback failed", e) }
            if (notify) onChanged?.invoke()
        }
    }

    @Synchronized fun rebuildAsync(c: Context, done: (() -> Unit)? = null) {
        val app = c.applicationContext
        rebuildGeneration++
        if (done != null) callbacks.add(done)
        if (building) return
        building = true
        builds.execute {
            while (true) {
                val generation = synchronized(this) { rebuildGeneration }
                val next = try { buildEngine(app, includeCachedSubs = true) }
                catch (e: Exception) { ZLog.w("AdBlock", "Filter rebuild failed", e); null }
                val published = synchronized(this) {
                    if (generation != rebuildGeneration) false
                    else {
                        if (next != null) { engine = next; engineVersion++ }
                        building = false
                        deliverCallbacks(next != null)
                        true
                    }
                }
                if (published) break
            }
        }
    }

    fun refresh(c: Context, only: String? = null, automatic: Boolean = false,
                callback: ((ok: Int, failed: Int) -> Unit)? = null) {
        val app = c.applicationContext
        val key = only to automatic
        synchronized(pendingUpdates) {
            val listeners = pendingUpdates[key]
            if (listeners != null) {
                if (callback != null) listeners.add(callback)
                return
            }
            pendingUpdates[key] = listOfNotNull(callback).toMutableList()
        }
        updates.execute {
            var ok = 0
            var failed = 0
            val days = when (app.zeroPrefs.prefString("adblock_update_interval", "Never")) {
                "1 day" -> 1
                "3 days" -> 3
                "7 days" -> 7
                else -> 0
            }
            val selected = try { subscriptions(app) } catch (_: Exception) {
                failed++
                emptyList()
            }
            for (s in selected) {
                if (only != null && s.url != only || (!s.enabled && (automatic || only == null))) continue
                try {
                    val file = cacheFile(app, s.url)
                    if (automatic && file.length() in 1..MAX_LIST_BYTES && (days == 0 ||
                            System.currentTimeMillis() - s.updated in 0 until days * 86400000L)) continue
                    val count = download(s.url, file)
                    synchronized(this) {
                        val latest = subscriptions(app)
                        val entry = latest.firstOrNull { it.url == s.url }
                        if (entry != null) {
                            entry.updated = System.currentTimeMillis()
                            entry.rules = count
                            saveSubscriptions(app, latest)
                        }
                    }
                    ok++
                } catch (_: Exception) { failed++ }
            }
            val listeners = synchronized(pendingUpdates) { pendingUpdates.remove(key).orEmpty() }
            if (ok > 0) rebuildAsync(app)
            listeners.forEach { listener -> afterRebuild { listener(ok, failed) } }
        }
    }

    private fun download(url: String, target: File): Int {
        var current = url
        for (i in 0 until 5) {
            val address = requireNotNull(siteUri(current, httpsOnly = true))
            val con = (URL(address.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000; readTimeout = 30000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Zero Browser (Android)")
            }
            try {
                val code = con.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = con.getHeaderField("Location") ?: break
                    current = URL(con.url, loc).toString()
                    continue
                }
                val length = con.contentLengthLong
                check(code == 200 && length <= MAX_LIST_BYTES)
                check(con.contentType?.contains("html", ignoreCase = true) != true)
                val tmp = File.createTempFile("filter", ".tmp", target.parentFile)
                try {
                    con.inputStream.use { input -> tmp.outputStream().use { input.copyLimitedTo(it, MAX_LIST_BYTES) } }
                    check(length < 0 || tmp.length() == length)
                    val count = java.io.InputStreamReader(tmp.inputStream(), Charsets.UTF_8.newDecoder()).use { reader ->
                        AbpFilters.lines(reader.filterLines()).count { line ->
                            require(!line.startsWith("<html", true) && !line.startsWith("<!doctype", true) &&
                                !line.startsWith("<?xml", true))
                            AbpFilters.rule(line) != null
                        }
                    }
                    check(count > 0 && tmp.renameTo(target))
                    return count
                } finally { tmp.delete() }
            } finally { try { con.disconnect() } catch (_: RuntimeException) {} }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun buildEngine(c: Context, includeCachedSubs: Boolean): NetworkEngine {
        val heap = Runtime.getRuntime().maxMemory()
        val ruleLimit = (heap / 1500L).coerceIn(40_000L, 250_000L).toInt()
        val p = c.zeroPrefs
        val raw = customFilters(c)
        // Never turn the partial last line of a legacy list into a broader rule.
        val custom = if (raw.length <= MAX_CUSTOM) raw else raw.substring(0,
            raw.lastIndexOfAny(charArrayOf('\n', '\r'), MAX_CUSTOM).coerceAtLeast(0))
        val files = if (includeCachedSubs) subscriptions(c).filter { it.enabled }.map { cacheFile(c, it.url) }
            else emptyList()
        var unreadable: File? = null
        retry@ while (true) {
            val b = EngineBuilder(ruleLimit)
            var limited = raw.length > MAX_CUSTOM
            if (custom.isNotBlank()) b.parse(custom)
            if (p.prefBool("adblock_builtin", true)) {
                c.assets.open("builtin-filters.txt").bufferedReader().use { b.parse(it.filterLines()) }
            }
            var remaining = MAX_BUILD_BYTES
            for (f in files) {
                if (f == unreadable || !f.isFile) continue
                val bytes = f.length()
                if (bytes > MAX_LIST_BYTES || bytes > remaining) { limited = true; continue }
                remaining -= bytes
                try {
                    java.io.InputStreamReader(f.inputStream(), Charsets.UTF_8.newDecoder()).use { b.parse(it.filterLines()) }
                } catch (e: IOException) {
                    // A partial list may be missing its exceptions. Discard this
                    // builder and retry once without the unreadable file. A second
                    // failure leaves the last published engine in place.
                    if (unreadable != null) throw e
                    unreadable = f
                    ZLog.w("AdBlock", "Cannot read subscription")
                    continue@retry
                }
            }
            val e = b.build()
            val limitNote = if (b.truncated || limited) " (filter limit reached)" else ""
            val readNote = if (unreadable != null) " (one list unreadable; update subscriptions)" else ""
            p.edit().putString(KEY_STATS, "${e.networkCount} network, ${e.cosmeticCount} cosmetic rules$limitNote$readNote").apply()
            return e
        }
    }

    fun subscriptionPreview(c: Context, url: String): String {
        val f = cacheFile(c, url)
        if (!f.exists()) return "This list has not been downloaded yet."
        return try {
            f.bufferedReader().use { r -> r.filterLines().take(60).joinToString("\n") { it.take(1024) } }
        } catch (_: Exception) { "Could not read this list." }
    }

    @Synchronized fun renameSubscription(c: Context, url: String, name: String, newUrl: String): Boolean {
        val list = subscriptions(c)
        val sub = list.firstOrNull { it.url == url } ?: return false
        if (siteUri(newUrl, true) == null || list.any { it !== sub && it.url == newUrl }) return false
        sub.name = name.ifBlank { sub.name }.take(256)
        if (newUrl != url) {
            sub.url = newUrl; sub.updated = 0L; sub.rules = 0
        }
        saveSubscriptions(c, list)
        if (newUrl != url) {
            discardCache(c.applicationContext, url)
            rebuildAsync(c)
            if (sub.enabled) refresh(c, newUrl)
        }
        return true
    }

    fun stats(c: Context): String = c.zeroPrefs.prefString(KEY_STATS, "No filters loaded")

    fun clearCaches() = engine.clearCaches()

    fun isBlocked(url: String, host: String, pageUrl: String, pageHost: String, type: ReqType,
                  cache: Boolean = true, popup: Boolean = false): Boolean {
        if (initialized && firstLoad.count != 0L) firstLoad.await(150, java.util.concurrent.TimeUnit.MILLISECONDS)
        return engine.match(url.substringBefore('#'), host, pageUrl.substringBefore('#'), pageHost, type, cache, popup)
    }

    fun cosmetic(pageUrl: String, host: String, cache: Boolean): String = engine.cosmetic(pageUrl.substringBefore('#'), host, cache)

    fun classifyType(url: String, headers: Map<String, String>?, mainFrame: Boolean): ReqType {
        if (mainFrame) return ReqType.DOCUMENT
        if (url.startsWith("ws://", true) || url.startsWith("wss://", true)) return ReqType.WEBSOCKET
        val h = headers.orEmpty()
        fun header(name: String) = h[name] ?: h.entries.firstOrNull { it.key.equals(name, true) }?.value
        // Sec-Fetch-Dest describes the request itself; X-Requested-With only
        // marks XHR, so it must not shadow a real destination.
        val dest = header("Sec-Fetch-Dest")?.lowercase()
        when (dest) {
            "script", "worker", "sharedworker", "serviceworker" -> return ReqType.SCRIPT
            "style" -> return ReqType.STYLESHEET
            "image" -> return ReqType.IMAGE
            "object", "embed" -> return ReqType.OBJECT
            "font" -> return ReqType.FONT
            "video", "audio", "track" -> return ReqType.MEDIA
            "iframe", "frame", "fencedframe", "document" -> return ReqType.SUBDOCUMENT
            "websocket" -> return ReqType.WEBSOCKET
            "ping", "beacon" -> return ReqType.PING
        }
        // WebView may omit WebSockets and beacons entirely. Use explicit
        // handshake and link-auditing headers when they are available.
        if (header("Upgrade").equals("websocket", true) ||
            header("Sec-Fetch-Mode").equals("websocket", true)) return ReqType.WEBSOCKET
        if (header("Ping-To") != null || header("Ping-From") != null ||
            header("Content-Type")?.substringBefore(';')?.trim().equals("text/ping", true)) return ReqType.PING
        if (dest == "empty" || dest == "xmlhttprequest" ||
            (dest == null && header("X-Requested-With").equals("XMLHttpRequest", true))) return ReqType.XHR
        val accept = header("Accept")?.lowercase().orEmpty()
        if ("text/css" in accept) return ReqType.STYLESHEET
        if ("text/html" in accept) return ReqType.SUBDOCUMENT
        if ("javascript" in accept || "ecmascript" in accept) return ReqType.SCRIPT
        if ("image/" in accept) return ReqType.IMAGE
        if ("font/" in accept) return ReqType.FONT
        if ("video/" in accept || "audio/" in accept) return ReqType.MEDIA
        if ("application/json" in accept || "text/plain" in accept) return ReqType.XHR
        val path = try { Uri.parse(url).path ?: "" } catch (_: Exception) { "" }
        return extensionType(path.substringAfterLast('.', "").lowercase())
    }

    internal fun extensionType(ext: String): ReqType = when (ext) {
        "js", "mjs" -> ReqType.SCRIPT
        "css" -> ReqType.STYLESHEET
        "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "avif" -> ReqType.IMAGE
        "woff", "woff2", "ttf", "otf", "eot" -> ReqType.FONT
        "mp4", "webm", "mp3", "m4a", "ogg", "wav", "flac", "m3u8", "mpd", "mov", "mkv", "avi", "aac", "opus" -> ReqType.MEDIA
        "html", "htm" -> ReqType.SUBDOCUMENT
        "json", "xml" -> ReqType.XHR
        else -> ReqType.OTHER
    }

    /** Blocker page returned for blocked main-frame navigations. */
    fun blockedPageHtml(url: String): String =
        "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>body{font-family:sans-serif;background:#fff;color:#222;display:flex;min-height:100vh;align-items:center;justify-content:center;margin:0;padding:24px;text-align:center}div{max-width:420px}h2{margin:0 0 12px}p{color:#666;font-size:14px;word-break:break-all}</style></head><body><div><h2>Page blocked</h2><p>This page was blocked by your ad blocker.</p><p>${url.replace("&", "&amp;").replace("<", "&lt;")}</p></div></body></html>"
}
