package dev.zero.browser

enum class ReqType { DOCUMENT, SUBDOCUMENT, STYLESHEET, SCRIPT, IMAGE, FONT, MEDIA, OBJECT, XHR, WEBSOCKET, PING, OTHER }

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
internal const val T_OBJECT = 1 shl 12

// ABP page exceptions apply to requests made by the document, separately
// from the resource types matched by a normal network exception.
internal const val ALLOW_DOCUMENT = 1
internal const val ALLOW_GENERIC_BLOCK = 1 shl 1
internal const val ALLOW_ELEMENT_HIDE = 1 shl 2
internal const val ALLOW_GENERIC_HIDE = 1 shl 3

/** Canonical host form used at every engine entry point. */
internal fun normalizeHost(host: String): String = host.trim().lowercase().trimEnd('.')

internal fun typeBit(type: ReqType): Int = when (type) {
    ReqType.DOCUMENT -> T_DOC
    ReqType.SUBDOCUMENT -> T_SUB
    ReqType.STYLESHEET -> T_STYLE
    ReqType.SCRIPT -> T_SCRIPT
    ReqType.IMAGE -> T_IMAGE
    ReqType.FONT -> T_FONT
    ReqType.MEDIA -> T_MEDIA
    ReqType.OBJECT -> T_OBJECT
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
        if (this === ANY) return true
        if (host.isEmpty()) return false
        // A more specific domain can opt back in below an excluded parent.
        var excluded = 0
        for (e in excludes) if (e.length > excluded && domMatch(host, e)) excluded = e.length
        if (includes.isEmpty()) return excluded == 0
        for (i in includes) if (i.length > excluded && domMatch(host, i)) return true
        return false
    }

    companion object {
        val ANY = DomainCond(emptyList(), emptyList())

        private fun domMatch(host: String, p: String): Boolean {
            if (p.endsWith(".*")) {
                val base = p.dropLast(2)
                if (!host.contains(base) || ':' in host) return false
                val suffix = NetworkRule.registrable(host).substringAfter('.', "")
                if (suffix.isEmpty()) return false
                val domain = host.removeSuffix(".$suffix")
                return domain == base || domain.endsWith(".$base")
            }
            return host.endsWith(p) && (host.length == p.length || host[host.length - p.length - 1] == '.')
        }
    }
}

/** Match ABP wildcards iteratively. Only the last star can need more input. */
private fun wildcardMatch(
    text: String, offset: Int, pattern: String, start: Int, end: Int, anchorEnd: Boolean,
    search: Boolean = false
): Boolean {
    var i = offset
    var p = start
    var retry = if (search) start else -1
    var next = offset
    while (i < text.length) {
        val c = text[i]
        when {
            p == end && !anchorEnd -> return true
            p < end && pattern[p] == '*' -> { retry = ++p; next = i }
            p < end && (if (pattern[p] == '^')
                c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' && c !in "_.%-"
                else pattern[p] == c) -> { p++; i++ }
            retry < 0 -> return false
            else -> { p = retry; i = ++next }
        }
    }
    while (p < end && (pattern[p] == '*' || pattern[p] == '^')) p++
    return p == end
}

internal class RuleOptions {
    var typeMask = 0
    var notTypeMask = 0
    var domains = DomainCond.ANY
    var thirdParty: Boolean? = null
    var matchCase = false
    var pageExceptions = 0
}

internal sealed interface AbpRule {
    val domains: DomainCond
    val exception: Boolean
}

internal class NetworkRule(
    val pattern: String,
    override val exception: Boolean,
    val options: RuleOptions,
    val hostAnchor: String?
) : AbpRule {
    override val domains get() = options.domains
    /** "||host^" rules may block a whole page; other rules without a type only block resources. */
    private val hostOnly = HOST_ONLY.matches(pattern)

    /** Reject unrelated requests without scanning the complete pattern. */
    private val literal = when {
        hostOnly && hostAnchor != null && !options.matchCase -> ""
        pattern.none { it == '*' || it == '^' || it == '|' } -> pattern
        else -> pattern.split('*', '^', '|').maxByOrNull { it.length }.orEmpty()
    }

    private fun matchesPattern(url: String, host: String): Boolean {
        if (pattern == "*") return true
        if (hostOnly && hostAnchor != null && !options.matchCase)
            return host == hostAnchor || host.endsWith(".$hostAnchor")
        if (literal.length + 2 == pattern.length && pattern.startsWith('|') && pattern.endsWith('|'))
            return url == literal
        if (literal.isNotEmpty() && literal !in url) return false
        if (literal.length == pattern.length) return true
        val anchorEnd = pattern.endsWith('|') && !pattern.endsWith("||")
        val end = if (anchorEnd) pattern.lastIndex else pattern.length
        if (pattern.startsWith("||")) {
            val scheme = url.indexOf("://")
            if (scheme < 0) return false
            var start = scheme + 3
            val hostEnd = start + host.length
            while (start < hostEnd && start < url.length) {
                if (wildcardMatch(url, start, pattern, 2, end, anchorEnd)) return true
                val dot = url.indexOf('.', start)
                if (dot < 0 || dot >= hostEnd) break
                start = dot + 1
            }
            return false
        }
        val anchored = pattern.startsWith('|')
        return wildcardMatch(url, 0, pattern, if (anchored) 1 else 0, end, anchorEnd, search = !anchored)
    }

    fun matches(url: String, host: String, pageHost: String, type: ReqType, popup: Boolean = false,
                thirdParty: Boolean? = null): Boolean {
        val o = options
        val bit = if (popup) T_DOC or T_POPUP else typeBit(type)
        if (!exception && type == ReqType.DOCUMENT && (o.typeMask and bit) == 0 && !hostOnly) return false
        if (o.typeMask != 0 && (o.typeMask and bit) == 0) return false
        if ((o.notTypeMask and bit) != 0) return false
        if (o.thirdParty != null) {
            val third = thirdParty ?: isThirdParty(host, pageHost)
            if (o.thirdParty != third) return false
        }
        return domains.applies(pageHost) && matchesPattern(url, host)
    }

    fun appliesToPage(url: String, host: String): Boolean =
        options.thirdParty != true && domains.applies(host) && matchesPattern(url, host)

    companion object {
        private val HOST_ONLY = Regex("^\\|\\|(?:[A-Za-z0-9_.-]+|\\[[a-fA-F0-9:.]+\\])\\^?$")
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
    override val domains: DomainCond,
    override val exception: Boolean
) : AbpRule
