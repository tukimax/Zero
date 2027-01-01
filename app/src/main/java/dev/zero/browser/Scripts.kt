package dev.zero.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

data class UserScript(
    val id: Long,
    val name: String,
    val domains: String = "*",
    val code: String,
    val enabled: Boolean = true,
    val url: String = ""
) {
    internal val byteCount by lazy { code.toByteArray(Charsets.UTF_8).size }
}

object Scripts {
    private const val KEY = "scripts"
    private const val MAX_UPDATE_BYTES = 2 * 1024 * 1024
    private const val MAX_TOTAL = 4 * 1024 * 1024
    private val updating = AtomicBoolean()
    private class Cache(val raw: String, val entries: List<UserScript>)
    @Volatile private var cache: Cache? = null
    @Volatile internal var version = 0L
        private set
    private val separators = Regex("[\\s,]+")

    fun load(c: Context): List<UserScript> {
        val raw = c.scriptPrefs.prefString(KEY, "[]")
        cache?.takeIf { it.raw == raw }?.let { return it.entries }
        val out = mutableListOf<UserScript>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val code = o.optString("code", "")
                val url = o.optString("url", "")
                if (code.isEmpty() && url.isEmpty()) continue
                out.add(UserScript(
                    o.optLong("id", System.nanoTime()), o.optString("name", "Script"),
                    o.optString("domains", "*"), code, o.optBoolean("enabled", true), url
                ))
            }
        } catch (_: Exception) {
            ZLog.w("Scripts", "Could not read user scripts")
            return emptyList()
        }
        cache = Cache(raw, out)
        return out
    }

    /** Serialize all read/modify/write operations, including the final update merge. */
    @Synchronized internal fun change(c: Context, edit: (List<UserScript>) -> List<UserScript>) {
        val current = load(c)
        check(cache?.raw == c.scriptPrefs.prefString(KEY, "[]"))
        val list = edit(current)
        if (current == list) return
        require(list.size <= maxOf(current.size, 100))
        require(list.all { next -> next.byteCount <= MAX_UPDATE_BYTES ||
            current.any { it.id == next.id && it.code == next.code } })
        val size = list.sumOf { it.byteCount.toLong() }
        require(size <= MAX_TOTAL || size <= current.sumOf { it.byteCount.toLong() })
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("name", s.name); put("domains", s.domains)
                put("code", s.code); put("enabled", s.enabled); put("url", s.url)
            })
        }
        val raw = arr.toString()
        check(c.scriptPrefs.edit().putString(KEY, raw).commit())
        cache = Cache(raw, list)
        version++
    }

    private fun domains(value: String): Set<String> {
        if (value.length !in 1..2048) return emptySet()
        val hosts = linkedSetOf<String>()
        for (part in value.split(separators)) {
            if (part.isEmpty()) continue
            if (part == "*") hosts.add(part) else {
                val raw = part.removePrefix("*.")
                val uri = siteUri("https://$raw") ?: return emptySet()
                val host = uri.webHost?.lowercase()?.removeSuffix(".") ?: return emptySet()
                if (uri.webPort != -1 || !uri.encodedPath.isNullOrEmpty() || uri.encodedQuery != null ||
                    uri.encodedFragment != null || '_' in host || host.split('.').any { it.startsWith('-') || it.endsWith('-') })
                    return emptySet()
                hosts.add(host)
            }
            if (hosts.size > 64) return emptySet()
        }
        return hosts
    }

    internal fun validDomains(value: String): Boolean = domains(value).isNotEmpty()

    internal fun matches(s: UserScript, host: String): Boolean {
        val name = host.lowercase().trimEnd('.')
        return domains(s.domains).any { it == "*" || name == it || name.endsWith(".$it") }
    }

    internal fun origins(s: UserScript): Set<String> {
        val hosts = domains(s.domains)
        if ("*" in hosts) return setOf("*")
        val rules = mutableSetOf<String>()
        for (host in hosts) for (scheme in listOf("https", "http")) {
            rules.add("$scheme://$host")
            if (':' !in host && host.any { it in 'a'..'z' }) rules.add("$scheme://*.$host")
        }
        return rules
    }

    internal fun enabled(c: Context): List<UserScript> {
        var budget = MAX_TOTAL
        return load(c).asSequence().filter { it.enabled && it.code.isNotBlank() && it.byteCount <= MAX_UPDATE_BYTES }
            .filter { if (it.byteCount > budget) false else { budget -= it.byteCount; true } }
            .take(100).toList()
    }

    fun wrapped(s: UserScript): String {
        val hosts = domains(s.domains)
        if (hosts.isEmpty()) return ""
        val domains = JSONObject.quote(hosts.joinToString(","))
        return """(function(){try{
var __zh=location.hostname.toLowerCase().replace(/\.$/,'');
if(!/^https?:$/.test(location.protocol)||__zh==='appassets.androidplatform.net')return;
if(!($domains).split(',').some(function(p){return p==='*'||__zh===p||__zh.endsWith('.'+p)}))return;
try{
${s.code}
}catch(e){}
}catch(e){}})();"""
    }

    /** An update may only redirect within the configured HTTPS origin. */
    private fun fetchHttps(url: String): String? {
        val source = siteUri(url, true) ?: return null
        var current = source
        repeat(4) {
            if (!source.sameWebOrigin(current)) return null
            val con = (URL(current.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 15000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", "Zero Browser")
            }
            try {
                when (con.responseCode) {
                    200 -> {
                        val length = con.contentLengthLong
                        if (length > MAX_UPDATE_BYTES || con.contentType?.contains("html", true) == true) return null
                        val bytes = con.inputStream.use { it.readLimited(MAX_UPDATE_BYTES) }
                        if (length >= 0L && length != bytes.size.toLong()) return null
                        return bytes.decodeToString(throwOnInvalidSequence = true)
                    }
                    301, 302, 303, 307, 308 -> {
                        val loc = con.getHeaderField("Location") ?: return null
                        current = siteUri(URL(con.url, loc).toString(), true) ?: return null
                    }
                    else -> return null
                }
            } finally { con.disconnect() }
        }
        return null
    }

    internal fun updateFromSources(c: Context): Pair<Int, Int> {
        check(updating.compareAndSet(false, true))
        try {
            val before = load(c).filter { it.enabled && it.url.isNotBlank() }.take(100).associateBy { it.id }
            val fetched = HashMap<Long, String>()
            var failed = 0
            var budget = MAX_TOTAL
            for (s in before.values) {
                val text = try { fetchHttps(s.url) } catch (_: Exception) { null }
                if (text.isNullOrBlank()) { failed++; continue }
                if (text != s.code) {
                    val size = text.toByteArray(Charsets.UTF_8).size
                    if (size > budget) { failed++; continue }
                    fetched[s.id] = text
                    budget -= size
                }
            }
            var changed = 0
            if (fetched.isNotEmpty()) change(c) { latest ->
                latest.map { cur ->
                    val text = fetched[cur.id]
                    if (text != null && cur == before[cur.id]) {
                        changed++
                        cur.copy(code = text)
                    } else cur
                }
            }
            return changed to failed
        } finally { updating.set(false) }
    }
}
