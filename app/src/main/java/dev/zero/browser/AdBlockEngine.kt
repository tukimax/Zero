package dev.zero.browser

internal class NetworkEngine(
    private val hostRules: Map<String, List<NetworkRule>>,
    private val tokenRules: Map<String, List<NetworkRule>>,
    private val fallbackRules: List<NetworkRule>,
    genericCosmetic: List<CosmeticRule>,
    private val cosmeticByDomain: Map<String, List<CosmeticRule>>,
    private val entityCosmetic: List<CosmeticRule>,
    private val genericExceptionSelectors: Set<String>,
    pageExceptions: List<NetworkRule>,
    val networkCount: Int,
    val cosmeticCount: Int
) {
    private val pageCache = LinkedHashMap<String, Int>(64, .75f, true)
    private val cosmeticCache = LinkedHashMap<String, String>(16, .75f, true)
    private var cssChars = 0

    fun clearCaches() {
        synchronized(pageCache) { pageCache.clear() }
        synchronized(cosmeticCache) { cosmeticCache.clear(); cssChars = 0 }
    }

    private val pageRulesByHost: Map<String, List<NetworkRule>>
    private val pageRulesFallback: List<NetworkRule>

    // Generic cosmetic selectors that apply unconditionally, and their CSS,
    // computed once instead of on every page load.
    private val genericBaseSelectors: Set<String>
    private val genericBaseCss: String
    private val genericSize: Int
    private val genericConditional: List<CosmeticRule>

    init {
        val byHost = HashMap<String, MutableList<NetworkRule>>()
        val fallback = ArrayList<NetworkRule>()
        for (r in pageExceptions) {
            val anchor = r.hostAnchor
            if (anchor != null) byHost.getOrPut(anchor) { ArrayList(1) }.add(r) else fallback.add(r)
        }
        pageRulesByHost = byHost
        pageRulesFallback = fallback

        val base = LinkedHashSet<String>()
        val conditional = ArrayList<CosmeticRule>()
        for (r in genericCosmetic) {
            if (!r.exception && r.domains.excludes.isEmpty()) base.add(r.selector)
            else conditional.add(r)
        }
        base.removeAll(genericExceptionSelectors)
        genericBaseSelectors = base
        genericConditional = conditional
        genericSize = base.sumOf { it.length + HIDE.length }
        genericBaseCss = buildCss(base)
    }

    private fun buildCss(
        selectors: Set<String>, base: Set<String> = emptySet(), exceptions: Set<String> = emptySet()
    ): String {
        val sb = StringBuilder(minOf((selectors.size + base.size) * 24, MAX_CSS_CHARS))
        // One rule per selector: an invalid selector then only drops itself.
        for (selector in selectors) {
            if (sb.length + selector.length + HIDE.length > MAX_CSS_CHARS) return sb.toString()
            sb.append(selector).append(HIDE)
        }
        for (selector in base) {
            if (selector in exceptions || selector in selectors) continue
            if (sb.length + selector.length + HIDE.length > MAX_CSS_CHARS) break
            sb.append(selector).append(HIDE)
        }
        return sb.toString()
    }

    // A rule belongs to exactly one bucket. Only token buckets can be hit twice.
    private inline fun candidatesFor(lower: String, host: String, visit: (NetworkRule) -> Unit) {
        var h = host
        while (h.isNotEmpty()) {
            hostRules[h]?.forEach(visit)
            val i = h.indexOf('.')
            if (i < 0) break
            h = h.substring(i + 1)
        }
        if (tokenRules.isNotEmpty()) {
            var seen: HashSet<String>? = null
            val len = lower.length
            var i = 0
            while (i < len) {
                while (i < len && !(lower[i] in 'a'..'z' || lower[i] in '0'..'9')) i++
                val start = i
                while (i < len && (lower[i] in 'a'..'z' || lower[i] in '0'..'9')) i++
                val l = i - start
                if (l < 3) continue
                val token = lower.substring(start, i)
                val rules = tokenRules[token] ?: continue
                if (seen == null) seen = HashSet()
                if (seen.add(token)) rules.forEach(visit)
            }
        }
        fallbackRules.forEach(visit)
    }

    /** A page exception is matched against the document URL, never a resource URL. */
    private fun pageOptions(pageUrl: String, pageHost: String, cache: Boolean): Int {
        if (pageUrl.isEmpty() || pageHost.isEmpty() || (pageRulesByHost.isEmpty() && pageRulesFallback.isEmpty())) return 0
        val key = if (cache && pageUrl.length <= 4096) "$pageHost|$pageUrl" else null
        if (key != null) synchronized(pageCache) { pageCache[key]?.let { return it } }
        var result = 0
        val lower = pageUrl.lowercase()
        fun applyRule(rule: NetworkRule) {
            val target = if (rule.options.matchCase) pageUrl else lower
            if (rule.appliesToPage(target, pageHost)) result = result or rule.options.pageExceptions
        }
        var h = pageHost
        while (h.isNotEmpty()) {
            pageRulesByHost[h]?.forEach { applyRule(it) }
            val i = h.indexOf('.')
            if (i < 0) break
            h = h.substring(i + 1)
        }
        pageRulesFallback.forEach { applyRule(it) }
        if (key != null) synchronized(pageCache) {
            pageCache[key] = result
            if (pageCache.size > 128) pageCache.remove(pageCache.keys.first())
        }
        return result
    }

    fun match(url: String, hostRaw: String, pageUrl: String, pageHostRaw: String, type: ReqType,
              cache: Boolean = true, popup: Boolean = false): Boolean {
        val host = normalizeHost(hostRaw)
        val pageHost = normalizeHost(pageHostRaw)
        var block = false
        var siteSpecific = false
        var third: Boolean? = null
        val ph = pageHost.ifEmpty { host }
        // Fold the URL once per request, just as the parser folds each pattern
        // once. Keep the original URL available for $match-case.
        val lower = url.lowercase()
        candidatesFor(lower, host) { r ->
            if (!r.exception && block && (siteSpecific || r.domains.includes.isEmpty())) return@candidatesFor
            if (third == null && r.options.thirdParty != null) third = NetworkRule.isThirdParty(host, ph)
            val target = if (r.options.matchCase) url else lower
            if (!r.matches(target, host, ph, type, popup, third)) return@candidatesFor
            if (r.exception) return false
            block = true
            siteSpecific = r.domains.includes.isNotEmpty()
        }
        if (!block) return false
        val page = pageOptions(pageUrl, pageHost, cache)
        return (page and ALLOW_DOCUMENT) == 0 && (siteSpecific || (page and ALLOW_GENERIC_BLOCK) == 0)
    }

    fun cosmetic(pageUrl: String, hostRaw: String, cache: Boolean = true): String {
        val host = normalizeHost(hostRaw)
        if (host.isEmpty()) return ""
        val page = pageOptions(pageUrl, host, cache)
        if ((page and (ALLOW_DOCUMENT or ALLOW_ELEMENT_HIDE)) != 0) return ""
        val generichide = (page and ALLOW_GENERIC_HIDE) != 0
        val cacheKey = "$host|$generichide"
        if (cache) synchronized(cosmeticCache) { cosmeticCache[cacheKey]?.let { return it } }
        val result = computeCosmetic(host, generichide)
        if (cache) synchronized(cosmeticCache) {
            if (cosmeticCache.put(cacheKey, result) == null) cssChars += result.length
            while (cosmeticCache.size > 48 || cssChars > MAX_CSS_CHARS * 2) {
                val oldest = cosmeticCache.values.iterator()
                cssChars -= oldest.next().length
                oldest.remove()
            }
        }
        return result
    }

    private fun computeCosmetic(host: String, generichide: Boolean): String {
        val selectors = LinkedHashSet<String>()
        val exceptions = HashSet<String>()
        fun add(r: CosmeticRule) {
            if (!r.domains.applies(host)) return
            if (r.exception) exceptions.add(r.selector) else selectors.add(r.selector)
        }
        var h = host
        while (h.isNotEmpty()) {
            cosmeticByDomain[h]?.forEach { add(it) }
            val i = h.indexOf('.')
            if (i < 0) break
            h = h.substring(i + 1)
        }
        entityCosmetic.forEach { add(it) }
        for (r in genericConditional) if (!generichide || r.exception) add(r)
        selectors.removeAll(exceptions)
        selectors.removeAll(genericExceptionSelectors)

        if (generichide) return buildCss(selectors)
        if (exceptions.none { it in genericBaseSelectors }) {
            if (selectors.isEmpty()) return genericBaseCss
            if (genericSize + selectors.sumOf { it.length + HIDE.length } <= MAX_CSS_CHARS) {
                selectors.removeAll(genericBaseSelectors)
                return if (selectors.isEmpty()) genericBaseCss else buildCss(selectors) + genericBaseCss
            }
        }
        // A duplicate near the end of a large generic list may fall outside
        // the CSS budget. Emit the site's own rules first, then fill the rest.
        return buildCss(selectors, genericBaseSelectors, exceptions)
    }

    private companion object {
        const val MAX_CSS_CHARS = 1024 * 1024
        const val HIDE = "{display:none!important}\n"
    }
}

internal val EMPTY_ENGINE = NetworkEngine(
    emptyMap(), emptyMap(), emptyList(), emptyList(), emptyMap(), emptyList(), emptySet(),
    emptyList(), 0, 0
)
