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

enum class ReqType { DOCUMENT, SUBDOCUMENT, STYLESHEET, SCRIPT, IMAGE, FONT, MEDIA, XHR, WEBSOCKET, PING, OTHER }

private const val T_DOC = 1 shl 0
private const val T_SUB = 1 shl 1
private const val T_SCRIPT = 1 shl 2
private const val T_IMAGE = 1 shl 3
private const val T_STYLE = 1 shl 4
private const val T_FONT = 1 shl 5
private const val T_MEDIA = 1 shl 6
private const val T_XHR = 1 shl 7
private const val T_WS = 1 shl 8
private const val T_PING = 1 shl 9
private const val T_OTHER = 1 shl 10
private const val T_POPUP = 1 shl 11
private const val T_ALL = (1 shl 12) - 1

private fun typeBit(type: ReqType): Int = when (type) {
    ReqType.DOCUMENT -> T_DOC
    ReqType.SUBDOCUMENT -> T_SUB
    ReqType.STYLESHEET -> T_STYLE
    ReqType.SCRIPT -> T_SCRIPT
    ReqType.IMAGE -> T_IMAGE
    ReqType.FONT -> T_FONT
    ReqType.MEDIA -> T_MEDIA
    ReqType.XHR -> T_XHR
    ReqType.WEBSOCKET -> T_WS
    ReqType.PING -> T_PING
    ReqType.OTHER -> T_OTHER
}

data class AdSubscription(
    var name: String,
    var url: String,
    var enabled: Boolean = true,
    var updated: Long = 0L,
    var rules: Int = 0
)

private class DomainCond(val includes: List<String>, val excludes: List<String>) {
    fun applies(host: String): Boolean {
        if (host.isEmpty()) return includes.isEmpty() && excludes.isEmpty()
        for (e in excludes) if (domMatch(host, e)) return false
        if (includes.isEmpty()) return true
        for (i in includes) if (domMatch(host, i)) return true
        return false
    }

    companion object {
        private val regexCache = ConcurrentHashMap<String, Regex>()

        fun domMatch(host: String, raw: String): Boolean {
            var p = raw.trim().lowercase()
            if (p.isEmpty()) return false
            if (p == "*") return true
            if (p.startsWith("~")) p = p.substring(1)
            val h = host.lowercase()
            if (p.endsWith(".*")) {
                val base = p.dropLast(2)
                if (h.startsWith("$base.") || h.contains(".$base.")) return true
                return false
            }
            if (p.startsWith("*.")) {
                val base = p.substring(2)
                return h == base || h.endsWith(".$base")
            }
            if ('*' in p) {
                val rx = regexCache.getOrPut(p) {
                    Regex("^" + Regex.escape(p).replace("\\*", ".*") + "$")
                }
                return rx.matches(h)
            }
            return h == p || h.endsWith(".$p")
        }
    }
}

private class RuleOptions {
    var typeMask = 0
    var notTypeMask = 0
    var includeDomains: List<String>? = null
    var excludeDomains: List<String> = emptyList()
    var denyAllow: List<String> = emptyList()
    var thirdParty: Boolean? = null
    var matchCase = false
    var important = false
    var badfilter = false
    var skip = false
    var documentOption = false
    var elemhide = false
    var generichide = false
    var specifichide = false
}

private class NetworkRule(
    val raw: String,
    val pattern: String,
    val exception: Boolean,
    val options: RuleOptions,
    val hostAnchor: String?
) {
    @Volatile private var compiled: Regex? = null

    fun regex(): Regex {
        compiled?.let { return it }
        val p = if (options.matchCase) pattern else pattern.lowercase()
        val sb = StringBuilder()
        var i = 0
        var end = p.length
        var endAnchor = false
        if (p.endsWith("|") && !p.endsWith("||")) { endAnchor = true; end-- }
        if (p.startsWith("||")) {
            sb.append("^[a-z][a-z0-9+.-]*://(?:[^/?#]*\\.)?")
            i = 2
        } else if (p.startsWith("|")) {
            sb.append("^")
            i = 1
        }
        while (i < end) {
            val c = p[i]
            when (c) {
                '*' -> sb.append(".*")
                '^' -> sb.append("(?:[^a-z0-9_.%-]|${'$'})")
                '|' -> sb.append("\\|")
                else -> sb.append(escapeRegex(c))
            }
            i++
        }
        if (endAnchor) sb.append("${'$'}")
        val opts = if (options.matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
        val r = Regex(sb.toString(), opts)
        compiled = r
        return r
    }

    private fun escapeRegex(c: Char): String = when (c) {
        '\\', '.', '+', '?', '(', ')', '[', ']', '{', '}', '^', '$' -> "\\$c"
        else -> c.toString()
    }

    fun matches(url: String, host: String, pageHost: String, type: ReqType): Boolean {
        val o = options
        val bit = typeBit(type)
        if (o.typeMask != 0 && (o.typeMask and bit) == 0) return false
        if ((o.notTypeMask and bit) != 0) return false
        if (o.thirdParty != null) {
            val third = isThirdParty(host, pageHost)
            if (o.thirdParty != third) return false
        }
        val inc = o.includeDomains
        if (inc != null && inc.isNotEmpty()) {
            if (pageHost.isEmpty()) return false
            var ok = false
            for (d in inc) if (DomainCond.domMatch(pageHost, d)) { ok = true; break }
            if (!ok) return false
        }
        for (d in o.excludeDomains) {
            if (pageHost.isNotEmpty() && DomainCond.domMatch(pageHost, d)) return false
        }
        for (d in o.denyAllow) {
            if (DomainCond.domMatch(host, d)) return false
        }
        return regex().containsMatchIn(url)
    }

    companion object {
        private val cc2 = setOf(
            "co", "com", "net", "org", "gov", "ac", "edu", "mil", "sch", "or", "ne", "go", "web",
            "id", "uk", "au", "jp", "br", "in", "kr", "cn", "de", "fr", "ru", "it", "es", "nl", "pl",
            "ca", "us", "tr", "vn", "th", "my", "sg", "ph", "pk", "sa", "ae", "eg", "ng", "za", "mx", "ar", "cl"
        )

        fun registrable(host: String): String {
            val h = host.lowercase().trimEnd('.')
            if (h.isEmpty()) return ""
            if (h == "localhost" || ':' in h) return h
            val parts = h.split('.')
            if (parts.size <= 2) return h
            if (parts.all { it.all { ch -> ch.isDigit() } }) return h
            val last = parts.last()
            if (last.length == 2 && parts[parts.size - 2] in cc2 && parts.size >= 3) {
                return parts.takeLast(3).joinToString(".")
            }
            return parts.takeLast(2).joinToString(".")
        }

        fun isThirdParty(host: String, pageHost: String): Boolean {
            if (host.isEmpty() || pageHost.isEmpty()) return false
            return registrable(host) != registrable(pageHost)
        }
    }
}

private class CosmeticRule(
    val selector: String,
    val cond: DomainCond,
    val exception: Boolean,
    val generic: Boolean,
    val entity: Boolean
)

private class ScriptletRule(
    val name: String,
    val args: List<String>,
    val cond: DomainCond,
    val exception: Boolean,
    val generic: Boolean,
    val entity: Boolean
)

private class NetworkEngine(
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
            for (chunk in clean.chunked(64)) {
                sb.append(chunk.joinToString(","))
                sb.append("{display:none!important}\n")
            }
            sb.toString()
        }
        val js = buildScriptletJs(scriptlets.values.toList())
        return css to js
    }
}

private class EngineBuilder {
    private val hostRules = HashMap<String, MutableList<NetworkRule>>()
    private val tokenRules = HashMap<String, MutableList<NetworkRule>>()
    private val fallbackRules = ArrayList<NetworkRule>()
    private val genericCosmetic = ArrayList<CosmeticRule>()
    private val cosmeticByDomain = HashMap<String, MutableList<CosmeticRule>>()
    private val entityCosmetic = ArrayList<CosmeticRule>()
    private val genericExceptionSelectors = HashSet<String>()
    private val genericScriptlets = ArrayList<ScriptletRule>()
    private val scriptletsByDomain = HashMap<String, MutableList<ScriptletRule>>()
    private val entityScriptlets = ArrayList<ScriptletRule>()
    private val cosmeticExceptions = ArrayList<NetworkRule>()
    private var networkCount = 0
    private var cosmeticCount = 0
    private var scriptletCount = 0

    fun parse(text: String) {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("!") && !it.startsWith("[") }.toList()
        val badKeys = HashSet<String>()
        for (l in lines) {
            val idx = l.lastIndexOf("${'$'}")
            if (idx > 0 && l.substring(idx + 1).contains("badfilter")) {
                badKeys.add(badKey(l))
            }
        }
        for (line in lines) {
            if (line.startsWith("!#")) continue
            if (line.contains("#@#+js(") || line.contains("##+js(")) { parseScriptlet(line); continue }
            if (line.contains("#@#")) { parseCosmetic(line, true); continue }
            if (line.contains("#?#") || line.contains("#\$#") || line.contains("#%#")) continue
            if (line.contains("##")) { parseCosmetic(line, false); continue }
            parseNetwork(line, badKeys)
        }
    }

    private fun badKey(line: String): String {
        return line.lowercase().replace("badfilter", "").replace(",,", ",").trimEnd(',')
    }

    private fun parseCosmetic(line: String, exception: Boolean) {
        val sep = if (exception) "#@#" else "##"
        val idx = line.indexOf(sep)
        if (idx < 0) return
        val left = line.substring(0, idx).trim()
        val selector = line.substring(idx + sep.length).trim()
        if (selector.isEmpty() || selector.startsWith("+js(")) return
        val cond = parseDomains(left)
        if (cond == null) return
        val generic = cond.includes.isEmpty()
        val entity = cond.includes.any { it.contains("*") }
        val rule = CosmeticRule(selector, cond, exception, generic, entity)
        if (exception && cond.includes.isEmpty() && cond.excludes.isEmpty()) {
            genericExceptionSelectors.add(selector)
            return
        }
        if (generic) {
            genericCosmetic.add(rule)
            cosmeticCount++
            return
        }
        if (entity) {
            entityCosmetic.add(rule)
            cosmeticCount++
            return
        }
        for (d in cond.includes) {
            cosmeticByDomain.getOrPut(d) { ArrayList() }.add(rule)
        }
        cosmeticCount++
    }

    private fun parseScriptlet(line: String) {
        val exc = line.contains("#@#+js(")
        val marker = if (exc) "#@#+js(" else "##+js("
        val idx = line.indexOf(marker)
        if (idx < 0) return
        val left = line.substring(0, idx).trim()
        val body = line.substring(idx + marker.length).trim().removeSuffix(")")
        if (body.isEmpty()) return
        val args = splitScriptletArgs(body)
        if (args.isEmpty()) return
        val name = args[0].trim()
        val cond = parseDomains(left) ?: return
        val generic = cond.includes.isEmpty()
        val entity = cond.includes.any { it.contains("*") }
        val rule = ScriptletRule(name, args.drop(1), cond, exc, generic, entity)
        if (generic) { genericScriptlets.add(rule); scriptletCount++; return }
        if (entity) { entityScriptlets.add(rule); scriptletCount++; return }
        for (d in cond.includes) scriptletsByDomain.getOrPut(d) { ArrayList() }.add(rule)
        scriptletCount++
    }

    private fun parseDomains(left: String): DomainCond? {
        if (left.isEmpty()) return DomainCond(emptyList(), emptyList())
        val inc = ArrayList<String>()
        val exc = ArrayList<String>()
        for (tok in left.split(',')) {
            var d = tok.trim().lowercase()
            if (d.isEmpty()) continue
            if (d.contains("/") || d.contains(" ") || d.contains("#") || d.contains("|")) return null
            var neg = false
            if (d.startsWith("~")) { neg = true; d = d.substring(1) }
            if (d.isEmpty()) continue
            if (neg) exc.add(d) else inc.add(d)
        }
        if (inc.isEmpty() && exc.isEmpty()) return null
        return DomainCond(inc, exc)
    }

    private fun splitScriptletArgs(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote = '\u0000'
        var depth = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { cur.append(c); cur.append(s[i + 1]); i += 2; continue }
            if (quote != '\u0000') {
                cur.append(c)
                if (c == quote) quote = '\u0000'
                i++; continue
            }
            if (c == '"' || c == '\'') { quote = c; cur.append(c); i++; continue }
            if (c == '(') depth++
            if (c == ')') depth--
            if (c == ',' && depth <= 0) { out.add(cur.toString().trim()); cur.setLength(0); i++; continue }
            cur.append(c); i++
        }
        out.add(cur.toString().trim())
        return out
    }

    private fun parseNetwork(line: String, badKeys: Set<String>) {
        val raw = line
        var exception = false
        var body = line
        if (body.startsWith("@@")) { exception = true; body = body.substring(2) }
        if (body.isEmpty()) return
        if (body.startsWith("/") && body.endsWith("/") && body.length > 2) return // regex filters are rare; skip
        var pattern = body
        var optStr = ""
        val dollar = body.lastIndexOf('$')
        if (dollar > 0) {
            val candidate = body.substring(dollar + 1)
            if (candidate.isNotEmpty() && candidate.all { it.isLetterOrDigit() || it in "~,|=/_.*-^+:%\\\"'()[]{}" }) {
                pattern = body.substring(0, dollar)
                optStr = candidate
            }
        }
        if (pattern.isEmpty()) return
        val opts = RuleOptions()
        if (optStr.isNotEmpty()) {
            if (hasUnsupportedModifier(optStr)) return
            for (rawOpt in optStr.split(',')) {
                val o = rawOpt.trim()
                if (o.isEmpty()) continue
                val eq = o.indexOf('=')
                var name = (if (eq >= 0) o.substring(0, eq) else o).trim()
                val value = if (eq >= 0) o.substring(eq + 1).trim() else ""
                var neg = false
                if (name.startsWith("~")) { neg = true; name = name.substring(1) }
                name = name.lowercase()
                when (name) {
                    "third-party", "3p" -> opts.thirdParty = !neg
                    "first-party", "1p" -> opts.thirdParty = neg
                    "strict3p", "strict-third-party" -> opts.thirdParty = true
                    "strict1p", "strict-first-party" -> opts.thirdParty = false
                    "match-case" -> opts.matchCase = true
                    "important" -> opts.important = true
                    "badfilter" -> opts.badfilter = true
                    "domain", "from" -> {
                        if (name == "from") return
                        val inc = ArrayList<String>()
                        val exc = ArrayList<String>()
                        value.split('|').forEach { d0 ->
                            var d = d0.trim().lowercase()
                            if (d.isEmpty()) return@forEach
                            if (d.startsWith("~")) exc.add(d.substring(1)) else inc.add(d)
                        }
                        if (inc.isNotEmpty()) opts.includeDomains = inc
                        if (exc.isNotEmpty()) opts.excludeDomains = exc
                    }
                    "denyallow" -> {
                        opts.denyAllow = value.split('|').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                    }
                    "elemhide", "ehide" -> { opts.elemhide = true; if (!neg) opts.typeMask = opts.typeMask }
                    "generichide", "ghide" -> opts.generichide = true
                    "specifichide", "shide" -> opts.specifichide = true
                    "document", "doc" -> {
                        if (neg) opts.notTypeMask = opts.notTypeMask or T_DOC
                        else { opts.typeMask = opts.typeMask or T_DOC; opts.documentOption = true }
                    }
                    "popup", "popunder" -> {
                        if (neg) opts.notTypeMask = opts.notTypeMask or T_POPUP else opts.typeMask = opts.typeMask or T_POPUP
                    }
                    "all" -> { opts.typeMask = T_ALL; opts.documentOption = true }
                    "script" -> applyType(opts, T_SCRIPT, neg)
                    "image" -> applyType(opts, T_IMAGE, neg)
                    "stylesheet", "css" -> applyType(opts, T_STYLE, neg)
                    "font" -> applyType(opts, T_FONT, neg)
                    "media" -> applyType(opts, T_MEDIA, neg)
                    "xmlhttprequest", "xhr" -> applyType(opts, T_XHR, neg)
                    "subdocument", "frame" -> applyType(opts, T_SUB, neg)
                    "websocket" -> applyType(opts, T_WS, neg)
                    "ping", "beacon" -> applyType(opts, T_PING, neg)
                    "other", "object", "object-subrequest", "inline-script", "inline-font", "webrtc", "csp_report" -> applyType(opts, T_OTHER, neg)
                    "redirect", "redirect-rule", "empty", "mp4", "nooptext", "noopjs", "noopcss", "noopframe", "noophtml", "noopmp3", "noopmp4", "noopvmap", "noopvast", "noopfont", "noopimage", "noopmedia" -> { }
                    else -> {
                        if (!neg) opts.skip = true
                    }
                }
            }
        }
        if (opts.skip) return
        val key = badKey(raw)
        if (opts.badfilter || key in badKeys) return
        val hostAnchor = extractHostAnchor(pattern)
        val compiledPattern = if (pattern.startsWith("||")) pattern else pattern
        val rule = NetworkRule(raw, compiledPattern, exception, opts, hostAnchor)
        if (exception && (opts.elemhide || opts.generichide || opts.specifichide)) {
            cosmeticExceptions.add(rule)
            return
        }
        networkCount++
        if (hostAnchor != null) {
            hostRules.getOrPut(hostAnchor) { ArrayList() }.add(rule)
            return
        }
        val token = longestToken(pattern)
        if (token != null) tokenRules.getOrPut(token) { ArrayList() }.add(rule)
        else fallbackRules.add(rule)
    }

    private fun applyType(o: RuleOptions, bit: Int, neg: Boolean) {
        if (neg) o.notTypeMask = o.notTypeMask or bit else o.typeMask = o.typeMask or bit
    }

    private fun hasUnsupportedModifier(opts: String): Boolean {
        val parts = opts.split(',')
        for (p in parts) {
            var n = p.trim().lowercase()
            if (n.startsWith("~")) n = n.substring(1)
            val eq = n.indexOf('=')
            if (eq >= 0) n = n.substring(0, eq)
            if (n in setOf(
                    "replace", "csp", "removeparam", "queryprune", "cookie", "permissions", "urlskip",
                    "uritransform", "jsonprune", "xmlprune", "header", "ipaddress", "method", "to",
                    "native", "name", "rewrite", "genericblock"
                )) return true
        }
        return false
    }

    private fun extractHostAnchor(pattern: String): String? {
        if (!pattern.startsWith("||")) return null
        val rest = pattern.substring(2)
        val sb = StringBuilder()
        for (c in rest) {
            if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') sb.append(c) else break
        }
        var h = sb.toString().lowercase().trim('.')
        if (h.isEmpty() || '.' !in h) return null
        if (h.any { !(it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') }) return null
        if (h.split('.').any { it.isEmpty() || it.startsWith("-") || it.endsWith("-") }) return null
        return h
    }

    private fun longestToken(pattern: String): String? {
        var best: String? = null
        var cur = StringBuilder()
        for (c in pattern.lowercase()) {
            if (c in 'a'..'z' || c in '0'..'9') {
                cur.append(c)
                if (best == null || cur.length > best!!.length) best = cur.toString()
            } else cur.setLength(0)
        }
        val b = best
        return if (b != null && b.length >= 3) b else null
    }

    fun build(): NetworkEngine = NetworkEngine(
        hostRules, tokenRules, fallbackRules, genericCosmetic, cosmeticByDomain, entityCosmetic,
        genericExceptionSelectors, genericScriptlets, scriptletsByDomain, entityScriptlets,
        cosmeticExceptions, networkCount, cosmeticCount, scriptletCount
    )
}

private val EMPTY_ENGINE = NetworkEngine(
    emptyMap(), emptyMap(), emptyList(), emptyList(), emptyMap(), emptyList(), emptySet(),
    emptyList(), emptyMap(), emptyList(), emptyList(), 0, 0, 0
)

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
                if (changed) { saveSubscriptions(app, subs); engine = buildEngine(app, includeCachedSubs = true); lastUpdate = now }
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

    private fun fetchAndRebuild(c: Context, url: String, done: (() -> Unit)? = null) {
        val app = c.applicationContext
        Thread {
            try {
                val text = download(url)
                cacheFile(app, url).writeText(text, Charsets.UTF_8)
                val list = subscriptions(app)
                list.firstOrNull { it.url == url }?.let {
                    it.updated = System.currentTimeMillis()
                    it.rules = ruleCount(text)
                }
                saveSubscriptions(app, list)
                engine = buildEngine(app, includeCachedSubs = true)
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in fetchAndRebuild", err) }
            Handler(Looper.getMainLooper()).post { done?.invoke() }
        }.start()
    }

    fun addSubscription(c: Context, name: String, url: String, done: (() -> Unit)? = null) {
        val list = subscriptions(c)
        if (list.none { it.url == url }) {
            list.add(AdSubscription(name.ifBlank { url }, url, true))
            saveSubscriptions(c, list)
            fetchAndRebuild(c, url, done)
        } else {
            Handler(Looper.getMainLooper()).post { done?.invoke() }
        }
    }

    fun removeSubscription(c: Context, url: String) {
        val list = subscriptions(c)
        list.removeAll { it.url == url }
        saveSubscriptions(c, list)
        cacheFile(c, url).delete()
        rebuildAsync(c) { }
    }

    fun setSubscriptionEnabled(c: Context, url: String, enabled: Boolean, done: (() -> Unit)? = null) {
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
            saveSubscriptions(app, subs)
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
        if (p.getBoolean("adblock", true) && p.getBoolean("adblock_builtin", true)) {
            try {
                val t = c.assets.open("builtin-filters.txt").bufferedReader().use { it.readText() }
                b.parse(t)
            } catch (err: Exception) { ZLog.w("AdBlock", "Error in buildEngine", err) }
        }
        val custom = customFilters(c)
        if (custom.isNotBlank()) b.parse(custom)
        if (includeCachedSubs) {
            for (s in subscriptions(c)) {
                if (!s.enabled) continue
                val f = cacheFile(c, s.url)
                if (f.exists()) try { b.parse(f.readText(Charsets.UTF_8)) } catch (err: Exception) { ZLog.w("AdBlock", "Error in buildEngine", err) }
            }
        }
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
            "empty" -> return ReqType.PING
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
        "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>body{font-family:sans-serif;background:#fff;color:#222;display:flex;min-height:100vh;align-items:center;justify-content:center;margin:0;padding:24px;text-align:center}div{max-width:420px}h2{margin:0 0 12px}p{color:#666;font-size:14px;word-break:break-all}</style></head><body><div><h2>Page blocked</h2><p>This page was blocked by your ad blocker.</p><p>$url</p></div></body></html>"
}

// --------------------------------------------------------------------- scriptlet runtime

private fun jsArg(a: String, rawValue: Boolean = false): String {
        val s = a.trim()
        if (s.length >= 2 && s.startsWith("/") && s.lastIndexOf('/') > 0) {
            val last = s.lastIndexOf('/')
            val flags = s.substring(last + 1)
            if (flags.all { it in "gimsuy" }) return s
        }
        if (s == "undefined" || s == "null" || s == "true" || s == "false") return s
        if (s.matches(Regex("-?\\d+(\\.\\d+)?"))) return s
        if (s.length >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return JSONObject.quote(s.substring(1, s.length - 1))
        }
        return JSONObject.quote(s)
}

private fun buildScriptletJs(rules: List<ScriptletRule>): String {
    if (rules.isEmpty()) return ""
    val calls = StringBuilder()
    for (r in rules) {
        val name = when (r.name.lowercase()) {
            "set", "set-constant", "trusted-set-constant" -> "setConst"
            "aopr", "abort-on-property-read" -> "aopr"
            "aopw", "abort-on-property-write" -> "aopw"
            "nostif", "no-setTimeout-if" -> "nostif"
            "nosiif", "no-setInterval-if" -> "nosiif"
            "nowoif", "no-window-open-if" -> "nowoif"
            "nowebrtc" -> "nowebrtc"
            "prevent-fetch", "no-fetch-if" -> "noFetchIf"
            "no-xhr-if" -> "noXhrIf"
            "ra", "remove-attr" -> "removeAttr"
            "rmnt", "remove-node-text" -> "removeNodeText"
            "set-cookie", "cookie-remover" -> "cookieRemover"
            "json-prune", "trusted-json-prune" -> "jsonPrune"
            "aeld", "addEventListener-defuser" -> "aeld"
            "noeval" -> "noeval"
            "noeval-if" -> "noevalIf"
            else -> null
        } ?: continue
        val args = r.args.joinToString(",") { jsArg(it) }
        calls.append("try{__zp.").append(name).append("(").append(args).append(")}catch(e){}\n")
    }
    if (calls.isEmpty()) return ""
    return "(function(){try{\n" + SCRIPTLET_RUNTIME + "\n" + calls + "}catch(e){}})();"
}

private val SCRIPTLET_RUNTIME = """
var __zp=(function(){
function toConst(v){if(v==='undefined')return undefined;if(v==='null')return null;if(v==='true')return true;if(v==='false')return false;
if(typeof v==='string'){if(v==='noopFunc')return function(){};if(v==='trueFunc')return function(){return true};if(v==='falseFunc')return function(){return false};
if(v==='emptyStr')return '';if(v==='emptyArr')return [];if(v==='emptyObj')return {};if(v==='noopPromiseResolve')return function(){return Promise.resolve()};}
return v;}
function partsOf(path){return String(path).split('.').filter(Boolean)}
function hookSet(obj,parts,value){
 if(!parts.length){return}
 var key=parts[0];
 if(parts.length===1){
   try{Object.defineProperty(obj,key,{configurable:true,enumerable:true,get:function(){return value},set:function(){}});return}catch(e){}
   try{obj[key]=value}catch(e){}
   return;
 }
 var val;
 try{val=obj[key]}catch(e){val=undefined}
 if(val&&typeof val==='object'){hookSet(val,parts.slice(1),value);return}
 var stored=val;
 try{
   Object.defineProperty(obj,key,{configurable:true,enumerable:true,
     get:function(){return stored},
     set:function(v){stored=v;try{if(v&&typeof v==='object')hookSet(v,parts.slice(1),value)}catch(e){}}
   });
 }catch(e){return}
 if(stored&&typeof stored==='object'){hookSet(stored,parts.slice(1),value)}
}
function hookGetThrow(obj,parts){
 if(!parts.length)return;
 var key=parts[0];
 if(parts.length===1){try{Object.defineProperty(obj,key,{configurable:true,get:function(){throw new ReferenceError('blocked')},set:function(){}})}catch(e){}return}
 var val;try{val=obj[key]}catch(e){val=undefined}
 if(val&&typeof val==='object'){hookGetThrow(val,parts.slice(1));return}
 var stored=val;
 try{Object.defineProperty(obj,key,{configurable:true,get:function(){return stored},set:function(v){stored=v;if(v&&typeof v==='object'){try{hookGetThrow(v,parts.slice(1))}catch(e){}}}})}catch(e){}
}
function hookSetThrow(obj,parts){
 if(!parts.length)return;
 var key=parts[0];
 if(parts.length===1){try{Object.defineProperty(obj,key,{configurable:true,get:function(){return undefined},set:function(){throw new ReferenceError('blocked')}})}catch(e){}return}
 var val;try{val=obj[key]}catch(e){val=undefined}
 if(val&&typeof val==='object'){hookSetThrow(val,parts.slice(1));return}
 var stored=val;
 try{Object.defineProperty(obj,key,{configurable:true,get:function(){return stored},set:function(v){stored=v;if(v&&typeof v==='object'){try{hookSetThrow(v,parts.slice(1))}catch(e){}}}})}catch(e){}
}
function matchOne(pat,str){
 if(pat instanceof RegExp){try{return pat.test(str)}catch(e){return false}}
 var s=String(pat);
 if(s.length>2&&s[0]==='/'&&s.lastIndexOf('/')>0){var last=s.lastIndexOf('/');try{return new RegExp(s.substring(1,last),s.substring(last+1)).test(str)}catch(e){return false}}
 if(s==='')return true;
 return str.indexOf(s)!==-1;
}
function matchAny(patterns,args){
 if(!patterns.length)return true;
 var str=Array.prototype.slice.call(args).join(' ');
 for(var i=0;i<patterns.length;i++){if(matchOne(patterns[i],str))return true}
 return false;
}
return {
 setConst:function(path,value){try{hookSet(window,partsOf(path),toConst(value))}catch(e){}},
 aopr:function(path){try{hookGetThrow(window,partsOf(path))}catch(e){}},
 aopw:function(path){try{hookSetThrow(window,partsOf(path))}catch(e){}},
 nostif:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.setTimeout;
   window.setTimeout=function(fn){try{var args=Array.prototype.slice.call(arguments,2);if(pats.length&&matchAny(pats,[String(fn)].concat(args).concat([arguments[1]]))){return 0}}catch(e){}return orig.apply(window,arguments)}},
 nosiif:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.setInterval;
   window.setInterval=function(fn){try{var args=Array.prototype.slice.call(arguments,2);if(pats.length&&matchAny(pats,[String(fn)].concat(args).concat([arguments[1]]))){return 0}}catch(e){}return orig.apply(window,arguments)}},
 nowoif:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.open;
   window.open=function(url){try{if(pats.length&&matchOne(pats[0],String(url||''))){return null}}catch(e){}return orig.apply(window,arguments)}},
 nowebrtc:function(){try{var bad=function(){throw new Error('WebRTC blocked')};window.RTCPeerConnection=bad;window.webkitRTCPeerConnection=bad;window.RTCDataChannel=undefined}catch(e){}},
 noFetchIf:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.fetch;
   window.fetch=function(input){try{var u=typeof input==='string'?input:(input&&input.url)||String(input);if(pats.length&&pats.some(function(p){return matchOne(p,u)})){return Promise.reject(new Error('blocked'))}}catch(e){}return orig.apply(window,arguments)}},
 noXhrIf:function(){var pats=Array.prototype.slice.call(arguments);var X=window.XMLHttpRequest;if(!X)return;var O=X.prototype.open,S=X.prototype.send;
   X.prototype.open=function(m,u){this.__zurl=String(u);return O.apply(this,arguments)};
   X.prototype.send=function(){try{if(this.__zurl&&pats.some(function(p){return matchOne(p,this.__zurl||'')},this)){this.abort();return}}catch(e){}return S.apply(this,arguments)}},
 removeAttr:function(attr,selector){try{var sel=selector||('['+attr+']');var run=function(){var els=document.querySelectorAll(sel);for(var i=0;i<els.length;i++){try{els[i].removeAttribute(attr)}catch(e){}}};
   run();setInterval(run,800)}catch(e){}},
 removeNodeText:function(selector,pattern){try{setInterval(function(){try{var els=document.querySelectorAll(selector);for(var i=0;i<els.length;i++){if(matchOne(pattern,els[i].textContent||'')){els[i].textContent=''}}}catch(e){}},800)}catch(e){}},
 cookieRemover:function(pattern){try{var d=Object.getOwnPropertyDescriptor(Document.prototype,'cookie');
   if(d&&d.set&&d.get){Object.defineProperty(document,'cookie',{configurable:true,get:function(){return d.get.call(document)},set:function(v){if(matchOne(pattern,String(v))){return}d.set.call(document,v)}})}
 }catch(e){}},
 jsonPrune:function(){var args=Array.prototype.slice.call(arguments);var prune=args.length?String(args[0]).split(/\s+/):[];
   if(!window.JSON||!JSON.parse)return;var orig=JSON.parse;
   function del(o){if(!o||typeof o!=='object')return;for(var i=0;i<prune.length;i++){var k=prune[i].split('.').pop();try{delete o[k]}catch(e){}}
     for(var p in o){try{del(o[p])}catch(e){}}}
   JSON.parse=function(){var r=orig.apply(JSON,arguments);try{del(r)}catch(e){}return r}},
 aeld:function(type,pattern){try{var orig=EventTarget.prototype.addEventListener;
   EventTarget.prototype.addEventListener=function(t,fn){try{if((!type||t===type)&&pattern&&matchOne(pattern,String(fn))){return}}catch(e){}return orig.apply(this,arguments)}}catch(e){}},
 noeval:function(){try{window.eval=function(){throw new Error('blocked')}}catch(e){}},
 noevalIf:function(pattern){try{var orig=window.eval;window.eval=function(s){if(matchOne(pattern,String(s))){throw new Error('blocked')}return orig.call(window,s)}}catch(e){}}
};
})();
"""
