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

internal class EngineBuilder {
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
    private val badKeys = HashSet<String>()
    private val seen = HashSet<String>()

    /** Run over every list first, so $badfilter in one list also cancels rules from another. */
    fun scanBadFilters(text: String) {
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            val idx = l.lastIndexOf('$')
            if (!l.startsWith("!") && idx > 0 && l.substring(idx + 1).contains("badfilter")) badKeys.add(badKey(l))
        }
    }

    fun parse(text: String) {
        scanBadFilters(text)
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("!") && !it.startsWith("[") }.toList()
        for (line in lines) {
            if (line.startsWith("!#")) continue
            if (!seen.add(line)) continue // same rule already loaded from this or another list
            if (line.contains("#@#+js(") || line.contains("##+js(")) { parseScriptlet(line); continue }
            if (line.contains("#@#")) { parseCosmetic(line, true); continue }
            if (line.contains("#?#") || line.contains("#\$#") || line.contains("#%#")) continue
            if (line.contains("##")) { parseCosmetic(line, false); continue }
            parseNetwork(line, badKeys)
        }
    }

    private fun badKey(line: String): String {
        return line.lowercase().replace("badfilter", "").replace(",,", ",").replace("\$,", "\$").trimEnd(',').removeSuffix("\$")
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
                // redirect-rule only redirects what another rule already blocks.
                if (name == "redirect-rule") return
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
                    "redirect", "empty", "mp4", "nooptext", "noopjs", "noopcss", "noopframe", "noophtml", "noopmp3", "noopmp4", "noopvmap", "noopvast", "noopfont", "noopimage", "noopmedia" -> { }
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
        // Index by host only if the pattern really ends the host there, not in the middle of a name.
        val next = rest.getOrNull(sb.length)
        if (next != null && next !in "^/:?|") return null
        if (next == null && sb.endsWith(".")) return null
        var h = sb.toString().lowercase().trim('.')
        if (h.isEmpty() || '.' !in h) return null
        if (h.any { !(it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') }) return null
        if (h.split('.').any { it.isEmpty() || it.startsWith("-") || it.endsWith("-") }) return null
        return h
    }

    /**
     * The index key must be a whole word in every matching URL, so a run of letters that touches
     * an open end or a "*" of the pattern is not safe ("/adserv" also matches "/adserver").
     */
    private fun longestToken(pattern: String): String? {
        val p = pattern.lowercase()
        fun word(c: Char) = c in 'a'..'z' || c in '0'..'9'
        var best: String? = null
        var i = 0
        while (i < p.length) {
            if (!word(p[i])) { i++; continue }
            val start = i
            while (i < p.length && word(p[i])) i++
            val bounded = start > 0 && p[start - 1] != '*' && i < p.length && p[i] != '*'
            if (bounded && i - start >= 3 && i - start > (best?.length ?: 0)) best = p.substring(start, i)
        }
        return best
    }

    fun build(): NetworkEngine = NetworkEngine(
        hostRules, tokenRules, fallbackRules, genericCosmetic, cosmeticByDomain, entityCosmetic,
        genericExceptionSelectors, genericScriptlets, scriptletsByDomain, entityScriptlets,
        cosmeticExceptions, networkCount, cosmeticCount, scriptletCount
    )
}
