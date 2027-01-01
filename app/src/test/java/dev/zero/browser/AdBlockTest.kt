package dev.zero.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockTest {
    private fun engine(rules: String) = EngineBuilder().apply { parse(rules) }.build()

    private fun NetworkEngine.blocks(url: String, type: ReqType = ReqType.SCRIPT): Boolean {
        val host = url.substringAfter("://").substringBefore('/')
        return match(url, host, "https://site.test/", "site.test", type)
    }

    @Test fun ruleWithoutTypeKeepsPageButBlocksResource() {
        val e = engine("-banner.")
        assertFalse(e.blocks("https://a.test/x-banner.html", ReqType.DOCUMENT))
        assertTrue(e.blocks("https://a.test/x-banner.js"))
    }

    @Test fun hostRuleStillBlocksPage() {
        assertTrue(engine("||bad.test^").blocks("https://bad.test/", ReqType.DOCUMENT))
    }

    @Test fun partialWordRuleMatches() {
        assertTrue(engine("/adserv").blocks("https://a.test/adserver.js"))
    }

    @Test fun cutOffHostRuleMatches() {
        assertTrue(engine("||ad.doubleclick.").blocks("https://ad.doubleclick.net/x.js"))
    }

    @Test fun redirectRuleAloneDoesNotBlock() {
        assertFalse(engine("||a.test/x.js\$script,redirect-rule=noopjs").blocks("https://a.test/x.js"))
    }

    @Test fun eachSelectorGetsItsOwnRule() {
        val css = engine("##.one\n##.two").cosmetic("https://site.test/", "site.test")
        assertTrue(css.contains(".one{display:none!important}"))
        assertTrue(css.contains(".two{display:none!important}"))
    }

    @Test fun emptyFetchDestIsXhr() {
        val type = AdBlock.classifyType("https://a.test/api", mapOf("Sec-Fetch-Dest" to "empty"), false)
        assertTrue(type == ReqType.XHR)
    }

    @Test fun onlyAdblockPlusExceptionsOverrideOtherLists() {
        val b = EngineBuilder()
        b.parse("[Adblock Plus 2.0]\n||a.test^")
        b.parse("||a.test^\$badfilter\n@@||a.test/x.js\$script,domain=site.test")
        val e = b.build()
        assertFalse(e.blocks("https://a.test/x.js"))
        assertTrue(e.blocks("https://a.test/y.js"))
    }

    @Test fun duplicateRuleIsStoredOnce() {
        val e = engine("||a.test^\n||a.test^\n##.ad\n##.ad")
        assertTrue(e.networkCount == 1 && e.cosmeticCount == 1)
    }
}
