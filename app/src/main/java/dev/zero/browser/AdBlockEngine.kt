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

internal class NetworkEngine(
    val hostRules: Map<String, List<NetworkRule>>,
    val tokenRules: Map<String, List<NetworkRule>>,
    val fallbackRules: List<NetworkRule>,
    val genericCosmetic: List<CosmeticRule>,
    val cosmeticByDomain: Map<String, List<CosmeticRule>>,
    val entityCosmetic: List<CosmeticRule>,
    val genericExceptionSelectors: Set<String>,
    val genericScriptlets: List<ScriptletRule>,
    val scriptletsByDomain: Map<String, List<ScriptletRule>>,
    val entityScriptlets: List<ScriptletRule>,
    val cosmeticExceptions: List<NetworkRule>,
    val networkCount: Int,
    val cosmeticCount: Int,
    val scriptletCount: Int
) {
    private val whitelistCache = ConcurrentHashMap<String, Boolean>()

    private fun candidatesFor(url: String, host: String): List<NetworkRule> {
        val out = ArrayList<NetworkRule>(64)
        var h = host.lowercase()
        while (h.isNotEmpty()) {
            hostRules[h]?.let { out.addAll(it) }
            val i = h.indexOf('.')
            if (i < 0) break
            h = h.substring(i + 1)
        }
        if (tokenRules.isNotEmpty()) {
            val lower = url.lowercase()
            val len = lower.length
            var i = 0
            while (i < len) {
                while (i < len && !(lower[i] in 'a'..'z' || lower[i] in '0'..'9')) i++
                val start = i
                while (i < len && (lower[i] in 'a'..'z' || lower[i] in '0'..'9')) i++
                val l = i - start
                if (l >= 3) tokenRules[lower.substring(start, i)]?.let { out.addAll(it) }
            }
        }
        if (fallbackRules.isNotEmpty()) out.addAll(fallbackRules)
        return out
    }

    fun isPageWhitelisted(pageUrl: String, pageHost: String): Boolean {
        if (pageUrl.isEmpty() || pageHost.isEmpty()) return false
        val key = pageHost + "|" + pageUrl
        whitelistCache[key]?.let { return it }
        var result = false
        for (r in candidatesFor(pageUrl, pageHost)) {
            if (!r.exception || !r.options.documentOption) continue
            if (r.matches(pageUrl, pageHost, pageHost, ReqType.DOCUMENT)) { result = true; break }
        }
        if (whitelistCache.size > 256) whitelistCache.clear()
        whitelistCache[key] = result
        return result
    }

    fun match(url: String, host: String, pageUrl: String, pageHost: String, type: ReqType): Boolean {
        if (pageHost.isNotEmpty() && isPageWhitelisted(pageUrl, pageHost)) return false
        val candidates = candidatesFor(url, host)
        var block = false
        var exception = false
        var important = false
        val ph = pageHost.ifEmpty { host }
        for (r in candidates) {
            if (!r.matches(url, host, ph, type)) continue
            if (r.exception) {
                exception = true
            } else if (r.options.important) {
                important = true
            } else {
                block = true
            }
        }
        return important || (block && !exception)
    }

    private fun cosmeticFlags(pageUrl: String, pageHost: String): Triple<Boolean, Boolean, Boolean> {
        var elemhide = false
        var generichide = false
        var specifichide = false
        if (cosmeticExceptions.isEmpty()) return Triple(false, false, false)
        val ph = pageHost.ifEmpty { return Triple(false, false, false) }
        val url = pageUrl.ifEmpty { "https://$ph/" }
        for (r in cosmeticExceptions) {
            if (!r.matches(url, ph, ph, ReqType.DOCUMENT)) continue
            if (r.options.elemhide) elemhide = true
            if (r.options.generichide) generichide = true
            if (r.options.specifichide) specifichide = true
        }
        return Triple(elemhide, generichide, specifichide)
    }

    fun cosmetic(pageUrl: String, host: String): Pair<String, String> {
        if (host.isEmpty()) return "" to ""
        val (elemhide, generichide, specifichide) = cosmeticFlags(pageUrl, host)
        if (elemhide) return "" to ""
        val selectors = LinkedHashSet<String>()
        val exceptions = HashSet<String>()
        val scriptlets = LinkedHashMap<String, ScriptletRule>()
        val scriptletExceptions = HashSet<String>()

        if (!generichide) {
            for (r in genericCosmetic) {
                if (!r.cond.applies(host)) continue
                if (r.exception) exceptions.add(r.selector) else selectors.add(r.selector)
            }
        }
        if (!specifichide) {
            var h = host.lowercase()
            while (h.isNotEmpty()) {
                cosmeticByDomain[h]?.forEach { r ->
                    if (!r.cond.applies(host)) return@forEach
                    if (r.exception) exceptions.add(r.selector) else selectors.add(r.selector)
                }
                val i = h.indexOf('.')
                if (i < 0) break
                h = h.substring(i + 1)
            }
            entityCosmetic.filter { it.entity && it.cond.applies(host) }.forEach { r ->
                if (r.exception) exceptions.add(r.selector) else selectors.add(r.selector)
            }
        }
        selectors.removeAll(exceptions)
        selectors.removeAll(genericExceptionSelectors)

        fun addScriptlet(r: ScriptletRule) {
            val key = r.name + "\u0000" + r.args.joinToString("\u0000")
            if (r.exception) scriptletExceptions.add(key) else scriptlets[key] = r
        }
        if (!generichide) {
            genericScriptlets.forEach { if (it.cond.applies(host)) addScriptlet(it) }
        }
        if (!specifichide) {
            var h = host.lowercase()
            while (h.isNotEmpty()) {
                scriptletsByDomain[h]?.forEach { r -> if (r.cond.applies(host)) addScriptlet(r) }
                val i = h.indexOf('.')
                if (i < 0) break
                h = h.substring(i + 1)
            }
            entityScriptlets.forEach { if (it.cond.applies(host)) addScriptlet(it) }
        }
        scriptletExceptions.forEach { scriptlets.remove(it) }

        val clean = selectors.filter { s ->
            s.isNotEmpty() && '\n' !in s &&
                !s.contains(":has-text(") && !s.contains(":contains(") && !s.contains(":upward(") &&
                !s.contains(":nth-ancestor(") && !s.contains(":matches-css") && !s.contains(":xpath(") &&
                !s.contains(":style(") && !s.contains(":remove(") && !s.contains(":watch-attr(") &&
                !s.contains(":matches-attr(") && !s.contains(":min-text-length(") && !s.contains(":others(") &&
                !s.contains(":if(") && !s.contains(":if-not(") && !s.contains("+js(")
        }
        val css = if (clean.isEmpty()) "" else {
            val sb = StringBuilder(clean.size * 24)
            // One rule per selector: an invalid selector then only drops itself.
            for (selector in clean) sb.append(selector).append("{display:none!important}\n")
            sb.toString()
        }
        val js = buildScriptletJs(scriptlets.values.toList())
        return css to js
    }
}

internal val EMPTY_ENGINE = NetworkEngine(
    emptyMap(), emptyMap(), emptyList(), emptyList(), emptyMap(), emptyList(), emptySet(),
    emptyList(), emptyMap(), emptyList(), emptyList(), 0, 0, 0
)
