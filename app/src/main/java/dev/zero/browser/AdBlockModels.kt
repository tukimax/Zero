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

internal const val T_DOC = 1 shl 0
internal const val T_SUB = 1 shl 1
internal const val T_SCRIPT = 1 shl 2
internal const val T_IMAGE = 1 shl 3
internal const val T_STYLE = 1 shl 4
internal const val T_FONT = 1 shl 5
internal const val T_MEDIA = 1 shl 6
internal const val T_XHR = 1 shl 7
internal const val T_WS = 1 shl 8
internal const val T_PING = 1 shl 9
internal const val T_OTHER = 1 shl 10
internal const val T_POPUP = 1 shl 11
internal const val T_ALL = (1 shl 12) - 1

internal fun typeBit(type: ReqType): Int = when (type) {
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

internal class DomainCond(val includes: List<String>, val excludes: List<String>) {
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

internal class RuleOptions {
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

internal class NetworkRule(
    val raw: String,
    val pattern: String,
    val exception: Boolean,
    val options: RuleOptions,
    val hostAnchor: String?
) {
    @Volatile private var compiled: Regex? = null

    /** "||host^" rules may block a whole page; other rules without a type only block resources. */
    private val hostOnly = HOST_ONLY.matches(pattern)

    /** Longest plain substring: a cheap check before running the regex. */
    private val literal = pattern.split('*', '^', '|').maxByOrNull { it.length } ?: ""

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
        if (!exception && type == ReqType.DOCUMENT && (o.typeMask and T_DOC) == 0 && !hostOnly) return false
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
        if (literal.isNotEmpty() && !url.contains(literal, ignoreCase = !o.matchCase)) return false
        return regex().containsMatchIn(url)
    }

    companion object {
        private val HOST_ONLY = Regex("^\\|\\|[A-Za-z0-9_.-]+\\^?$")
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

internal class CosmeticRule(
    val selector: String,
    val cond: DomainCond,
    val exception: Boolean,
    val generic: Boolean,
    val entity: Boolean
)

internal class ScriptletRule(
    val name: String,
    val args: List<String>,
    val cond: DomainCond,
    val exception: Boolean,
    val generic: Boolean,
    val entity: Boolean
)
