package dev.zero.browser

internal const val MAX_FILTER_LINE = 8192
private const val MAX_UNINDEXED_RULES = 2048

/** The same Adblock Plus grammar is used for subscriptions, local filters and the picker. */
internal object AbpFilters {
    private val defaults = RuleOptions()
    private val types = mapOf(
        "document" to T_DOC, "subdocument" to T_SUB, "script" to T_SCRIPT, "image" to T_IMAGE,
        "stylesheet" to T_STYLE, "object" to T_OBJECT, "font" to T_FONT, "media" to T_MEDIA,
        "xmlhttprequest" to T_XHR, "websocket" to T_WS, "ping" to T_PING, "other" to T_OTHER,
        "popup" to T_POPUP
    )
    private val cssFunctions = setOf(
        "not", "has", "is", "where", "nth-child", "nth-last-child", "nth-of-type", "nth-last-of-type",
        "lang", "dir", "host", "host-context", "slotted", "part", "state"
    )

    private enum class Branch { ACTIVE, ELSE_ONLY, SKIP }

    private fun startsCondition(line: String) =
        line.startsWith("!#if") && (line.length == 4 || line[4].isWhitespace())

    fun lines(source: Sequence<String>): Sequence<String> = sequence {
        val branches = Array(33) { Branch.ACTIVE }
        var depth = 0
        for (raw in source) {
            val line = raw.removePrefix("\uFEFF").trim()
            if (line.isEmpty()) continue
            if (line.startsWith('!')) {
                // Evaluate only the ABP condition. Skip both branches of unknown
                // conditions and keep nested directives inside an inactive parent.
                when {
                    startsCondition(line) -> {
                        // Ignore excessive nesting, but still consume the entire
                        // stream for UTF-8 validation and resume after its end.
                        if (depth >= branches.lastIndex) { depth++; continue }
                        val branch = if (branches[depth] != Branch.ACTIVE) Branch.SKIP
                            else when (line.substring(4).trim()) {
                                "ext_abp" -> Branch.ACTIVE
                                "!ext_abp" -> Branch.ELSE_ONLY
                                else -> Branch.SKIP
                            }
                        branches[++depth] = branch
                    }
                    line == "!#else" && depth in 1..branches.lastIndex ->
                        branches[depth] = if (branches[depth] == Branch.ELSE_ONLY) Branch.ACTIVE else Branch.SKIP
                    line == "!#endif" && depth > 0 -> depth--
                }
                continue
            }
            if (depth > branches.lastIndex || branches[depth] != Branch.ACTIVE ||
                (line.startsWith('[') && '#' !in line)) continue
            yield(line)
        }
    }

    /** Browser actions always create unconditional rules. Preserve the header
     * and every conditional branch, even if the last !#endif is missing. */
    fun withRule(source: String, rule: String, opposite: String?): String {
        if (source.isBlank()) return rule
        var depth = 0
        var insertAt = -1
        var found = false
        return buildString(source.length + rule.length + 2) {
            for (raw in source.lineSequence()) {
                val line = raw.removePrefix("\uFEFF").trim()
                when {
                    startsCondition(line) -> {
                        if (insertAt < 0) insertAt = length
                        depth++
                    }
                    line == "!#endif" && depth > 0 -> depth--
                    depth == 0 -> {
                        if (opposite != null && line.equals(opposite, true)) continue
                        if (line.equals(rule, ignoreCase = opposite != null)) found = true
                    }
                }
                append(raw).append('\n')
            }
            if (!found) insert(if (insertAt < 0) length else insertAt, "$rule\n")
            setLength(length - 1)
        }
    }

    fun rule(line: String): AbpRule? {
        if (line.isEmpty() || line.length > MAX_FILTER_LINE || line.startsWith('!') || '\u0000' in line) return null
        val hash = line.indexOf('#')
        if (hash < 0) return network(line)
        val exception = line.startsWith("#@#", hash)
        val extended = line.startsWith("#?#", hash)
        if (!exception && !extended && !line.startsWith("##", hash)) return null
        val sites = domains(line.substring(0, hash).trim(), ',') ?: return null
        if (extended && sites.includes.isEmpty()) return null
        val raw = line.substring(hash + if (exception || extended) 3 else 2).trim()
        val selector = parseSelector(raw, extended, exception) ?: return null
        return CosmeticRule(selector, sites, exception)
    }

    fun validSelector(s: String): Boolean = parseSelector(s, extended = false, exception = false) != null

    /** Only CSS selectors are emitted into a style element. Quoted attribute
     * values can contain punctuation such as semicolons in a style attribute. */
    private fun parseSelector(s: String, extended: Boolean, exception: Boolean): String? {
        if (s.isEmpty() || s[0] in "^+>~!" || s.endsWith(',') || s.contains("</style", true)) return null
        var quote: Char? = null
        var escaped = false
        var attribute = false
        var depth = 0
        var colon = -1
        var converted: StringBuilder? = null
        var copied = 0
        for (i in s.indices) {
            val ch = s[i]
            if (ch.isISOControl() || ch == '\u2028' || ch == '\u2029') return null
            if (escaped) { escaped = false; continue }
            if (ch == '\\') { escaped = true; continue }
            if (quote != null) {
                if (ch == quote) quote = null
                continue
            }
            when (ch) {
                '\'', '"' -> quote = ch
                '{', '}', ';', '@', '/' -> return null
                '[' -> { if (attribute) return null; attribute = true }
                ']' -> { if (!attribute) return null; attribute = false }
                '^' -> if (!attribute) return null
                ':' -> if (!attribute) colon = i
                '(' -> {
                    if (attribute || ++depth > 16 || colon < 0) return null
                    val function = s.substring(colon + 1, i).lowercase()
                    // Convert the pseudo-class only. The same text in an
                    // attribute value is literal, including in an exception.
                    if ((extended || exception) && function == "-abp-has") {
                        val out = converted ?: StringBuilder(s.length).also { converted = it }
                        out.append(s, copied, colon).append(":has")
                        copied = i
                    } else if (function !in cssFunctions) return null
                    colon = -1
                }
                ')' -> if (attribute || --depth < 0) return null
            }
        }
        if (quote != null || escaped || attribute || depth != 0) return null
        val out = converted ?: return if (extended) null else s
        return out.append(s, copied, s.length).toString()
    }

    // WebView sends internationalized host names in ASCII. A Unicode
    // exclusion must match that name, or its rule would apply to extra sites.
    private fun asciiDomain(name: String): String? {
        if (name.all { it.code < 128 }) return name
        val ascii = try { java.net.IDN.toASCII(name) } catch (_: IllegalArgumentException) { return null }
        // An IDN mapping must never introduce a wildcard or separator into a pattern.
        return ascii.takeIf { value ->
            value.length in 1..253 && !value.startsWith('.') && ".." !in value &&
                value.all { it.isLetterOrDigit() || it in "._-" }
        }
    }

    private fun domains(text: String, separator: Char): DomainCond? {
        if (text.isEmpty()) return DomainCond.ANY
        if (text.count { it == separator } >= 512) return null
        val inc = ArrayList<String>()
        val exc = ArrayList<String>()
        for (raw in text.split(separator)) {
            val token = raw.trim()
            val neg = token.startsWith('~')
            if (".." in token) return null
            val domain = normalizeHost(token.removePrefix("~"))
            val entity = domain.endsWith(".*")
            val name = asciiDomain(domain.removeSuffix(".*"))?.lowercase() ?: return null
            if (name.isEmpty() || name.length > 253) return null
            if (name.startsWith('[')) {
                if (entity || !name.endsWith(']') || ':' !in name ||
                    name.substring(1, name.lastIndex).any { it !in "0123456789abcdef:." }) return null
            } else if (name.startsWith('.') || name.endsWith('.') ||
                name.any { !it.isLetterOrDigit() && it !in "._-" }) return null
            val canonical = if (entity) "$name.*" else name
            if (neg) exc.add(canonical) else inc.add(canonical)
        }
        return DomainCond(inc, exc)
    }

    /** Unknown options invalidate the entire rule, including negated ones.
     * Dropping a restriction would silently broaden a block or exception. */
    private fun options(text: String, exception: Boolean): RuleOptions? {
        if (text.isEmpty() || text.count { it == ',' } >= 32) return null
        val result = RuleOptions()
        for (part in text.split(',')) {
            val option = part.trim().lowercase()
            val neg = option.startsWith('~')
            val name = option.removePrefix("~")
            when {
                name.startsWith("domain=") -> {
                    if (neg || result.domains !== DomainCond.ANY) return null
                    val value = name.substringAfter('=')
                    if (value.isBlank()) return null
                    result.domains = domains(value, '|') ?: return null
                }
                name == "third-party" -> {
                    if (result.thirdParty != null) return null
                    result.thirdParty = !neg
                }
                option == "match-case" -> result.matchCase = true
                exception && option == "elemhide" -> result.pageExceptions = result.pageExceptions or ALLOW_ELEMENT_HIDE
                exception && option == "generichide" -> result.pageExceptions = result.pageExceptions or ALLOW_GENERIC_HIDE
                exception && option == "genericblock" -> result.pageExceptions = result.pageExceptions or ALLOW_GENERIC_BLOCK
                else -> {
                    val bit = types[name] ?: return null
                    if (neg) result.notTypeMask = result.notTypeMask or bit
                    else {
                        result.typeMask = result.typeMask or bit
                        if (exception && bit == T_DOC) result.pageExceptions = result.pageExceptions or ALLOW_DOCUMENT
                    }
                }
            }
        }
        return result.takeIf { (it.typeMask and it.notTypeMask) == 0 }
    }

    private fun network(line: String): NetworkRule? {
        val exception = line.startsWith("@@")
        val body = if (exception) line.substring(2) else line
        val dollar = body.lastIndexOf('$')
        var pattern = when {
            dollar < 0 -> body
            dollar == 0 -> "*" // e.g. $image,domain=example.com
            else -> body.substring(0, dollar)
        }
        if (pattern.isEmpty() || pattern.length > 2048 || pattern == "|" || pattern == "||" ||
            pattern.any { it.isWhitespace() || it.isISOControl() }) return null
        if (pattern.startsWith("||") && pattern.any { it.code >= 128 }) {
            val host = pattern.substring(2).takeWhile { it !in "^/:?|" }
            val ascii = asciiDomain(host) ?: return null
            if (host != ascii) pattern = "||$ascii" + pattern.substring(2 + host.length)
            if (pattern.length > 2048) return null
        }
        // Arbitrary subscription regexes do not run on the request thread.
        if (pattern.startsWith('/') && pattern.endsWith('/') && pattern.length > 2) return null
        val opts = if (dollar < 0) defaults else options(body.substring(dollar + 1), exception) ?: return null
        val stars = pattern.count { it == '*' }
        if (stars > 10 || (stars >= 5 && pattern.split('*', '^', '|').none { it.length >= 5 })) return null
        val key = if (opts.matchCase) pattern else pattern.lowercase()
        return NetworkRule(key, exception, opts, hostAnchor(key))
    }

    private fun hostAnchor(pattern: String): String? {
        if (pattern.startsWith("|http", true) && pattern.endsWith('|') && '*' !in pattern && '^' !in pattern) {
            val uri = try { java.net.URI(pattern.substring(1, pattern.lastIndex)) } catch (_: Exception) { return null }
            return uri.host?.let(::normalizeHost)
        }
        if (!pattern.startsWith("||")) return null
        val rest = pattern.substring(2)
        if (rest.startsWith('[')) {
            val end = rest.indexOf(']')
            if (end < 2 || (end < rest.lastIndex && rest[end + 1] !in "^/:?|")) return null
            return rest.substring(0, end + 1).lowercase()
        }
        val raw = rest.takeWhile { it.isLetterOrDigit() || it in "._-" }
        // Without a separator, ||example.com can match the start of a longer
        // host label. Such rules must not be indexed as an exact host suffix.
        val next = rest.getOrNull(raw.length) ?: return null
        if (next !in "^/:?|" || raw.endsWith('.')) return null
        val host = normalizeHost(raw)
        if ('.' !in host || host.split('.').any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }) return null
        return host
    }
}

internal class EngineBuilder(private val ruleLimit: Int = 250_000) {
    private val hostRules = HashMap<String, MutableList<NetworkRule>>()
    private val tokenRules = HashMap<String, MutableList<NetworkRule>>()
    private val fallbackRules = ArrayList<NetworkRule>()
    private val genericCosmetic = ArrayList<CosmeticRule>()
    private val cosmeticByDomain = HashMap<String, MutableList<CosmeticRule>>()
    private val entityCosmetic = ArrayList<CosmeticRule>()
    private val genericExceptionSelectors = HashSet<String>()
    private val pageExceptions = ArrayList<NetworkRule>()
    private var unindexedPages = 0
    private var unindexedBlocks = 0
    private var networkCount = 0
    private var cosmeticCount = 0
    private val seen = HashSet<String>()
    private var remainingChars = ruleLimit.toLong() * 128
    private var remainingDomains = ruleLimit.toLong() * 2
    // EasyList and EasyPrivacy place many exceptions after the blocking
    // rules. Keep room for them inside the same memory and lookup limits.
    private var reserved = minOf(4096, ruleLimit / 16)
    var truncated = false
        private set

    fun parse(text: String) = parse(text.lineSequence())

    fun parse(lines: Sequence<String>) {
        for (line in AbpFilters.lines(lines)) {
            if (line in seen) continue
            if (seen.size >= ruleLimit) { truncated = true; break }
            if (line.length > MAX_FILTER_LINE || line.length > remainingChars) { truncated = true; continue }
            val exceptionsOnly = seen.size >= ruleLimit - reserved || line.length > remainingChars - reserved * 128
            if (exceptionsOnly && !line.startsWith("@@") && "#@#" !in line) {
                truncated = true
                continue
            }
            val rule = AbpFilters.rule(line) ?: continue
            val count = rule.domains.includes.size + rule.domains.excludes.size
            if (count > remainingDomains ||
                (!rule.exception && (exceptionsOnly || count > remainingDomains - reserved * 2))) {
                truncated = true
                continue
            }
            when (rule) {
                is CosmeticRule -> addCosmetic(rule)
                is NetworkRule -> if (!addNetwork(rule)) { truncated = true; continue }
            }
            seen.add(line)
            remainingChars -= line.length
            remainingDomains -= count
            if (rule.exception && reserved > 0) reserved--
        }
    }

    private fun addCosmetic(rule: CosmeticRule) {
        val sites = rule.domains
        when {
            rule.exception && sites === DomainCond.ANY -> genericExceptionSelectors.add(rule.selector)
            sites.includes.isEmpty() -> genericCosmetic.add(rule)
            sites.includes.any { it.endsWith(".*") } -> entityCosmetic.add(rule)
            else -> for (d in sites.includes) cosmeticByDomain.getOrPut(d) { ArrayList(1) }.add(rule)
        }
        cosmeticCount++
    }

    private fun addNetwork(rule: NetworkRule): Boolean {
        val opts = rule.options
        val anchor = rule.hostAnchor
        val page = opts.pageExceptions != 0
        if (page && anchor == null && unindexedPages >= MAX_UNINDEXED_RULES) return false
        if (!page || opts.typeMask != 0) {
            if (anchor != null) hostRules.getOrPut(anchor) { ArrayList(1) }.add(rule)
            else {
                val token = longestToken(rule.pattern)
                if (token != null) tokenRules.getOrPut(token) { ArrayList(1) }.add(rule)
                else {
                    if (fallbackRules.size >= MAX_UNINDEXED_RULES ||
                        (!rule.exception && unindexedBlocks >= MAX_UNINDEXED_RULES * 15 / 16)) return false
                    if (!rule.exception) unindexedBlocks++
                    fallbackRules.add(rule)
                }
            }
        }
        if (page) {
            if (anchor == null) unindexedPages++
            pageExceptions.add(rule)
        }
        networkCount++
        return true
    }

    /** Only a whole word is a safe index key. "/adserv" can also match "/adserver". */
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

    fun build() = NetworkEngine(
        hostRules, tokenRules, fallbackRules, genericCosmetic, cosmeticByDomain, entityCosmetic,
        genericExceptionSelectors, pageExceptions, networkCount, cosmeticCount
    )
}
