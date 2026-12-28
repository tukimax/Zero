package dev.zero.browser

import android.content.Context
import android.webkit.WebView

internal class TabState(val incognito: Boolean = false) {
    var page = false
    var reader = false
    var readerOriginalUrl: String? = null
    var pickerActive = false
    var pickerToken: String? = null
    var passToken: String? = null
    var fillPrompted = false
    @Volatile var pageUrl = ""
    var insecure = false
    var savedLoading = false
    var lastHost = ""
    var profileSupported = false
    var injectedEarly = false
    var swipeDownX = 0f
    var swipeDownY = 0f
    var swipeEdge = 0
}


internal const val INCOGNITO_PROFILE = "zero_incognito"
internal val TEXT_SIZES = intArrayOf(50, 67, 80, 90, 100, 110, 125, 150, 175, 200)

/** WebView that forwards scroll changes to the activity for auto-hide toolbars. */
internal class ZeroWebView(private val owner: MainActivity) : WebView(owner) {
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        owner.handleWebScroll(this, t, oldt)
    }
}
