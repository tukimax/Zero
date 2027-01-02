package dev.zero.browser

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.net.http.X509TrustManagerExtensions
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.EditText
import android.widget.FrameLayout
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

private val noStore = mapOf("Cache-Control" to "no-store")
private val homeHeaders = noStore + mapOf(
    "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:; " +
        "font-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
    "Referrer-Policy" to "no-referrer"
)
private val blockedDocumentHeaders = noStore + mapOf(
    "Content-Security-Policy" to "sandbox; default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'",
    "Referrer-Policy" to "no-referrer",
    "X-Content-Type-Options" to "nosniff"
)
// A valid 1x1 GIF returned for blocked images. A page can request hundreds of
// them, so it is decoded once instead of on every request.
private val blankGif = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", android.util.Base64.DEFAULT)

private fun denied() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", noStore, "".byteInputStream())

/** WebView supplies only the leaf. Require an exact SAN and a chain to an
 * explicit Android user trust anchor. Never fetch a replacement certificate. */
private fun verifiedByUserCa(leaf: X509Certificate, host: String): Boolean {
    leaf.checkValidity()
    if (leaf.basicConstraints >= 0) return false
    val name = host.removeSurrounding("[", "]")
    val kind = if (':' in name || name.all { it in '0'..'9' || it == '.' }) 7 else 2
    if (leaf.subjectAlternativeNames?.any { san ->
            san.getOrNull(0) == kind && name.equals(san.getOrNull(1) as? String, ignoreCase = true)
        } != true) return false
    val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
    val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
    val trust = X509TrustManagerExtensions(managers.trustManagers.filterIsInstance<X509TrustManager>().single())
    val chain = trust.checkServerTrusted(arrayOf(leaf), leaf.publicKey.algorithm, name)
    return chain.size > 1 && chain.first() == leaf && trust.isUserAddedCertificate(chain.last())
}

private fun MainActivity.checkCertificate(w: ZeroWebView, handler: SslErrorHandler, error: SslError?) {
    val tab = w.tab
    val navigation = tab.navigation
    val url = error?.url
    val uri = url?.let { siteUri(it, httpsOnly = true) }
    if (error == null || url == null || uri == null || !tab.page || tab.localPage || tab.view !== w ||
        tab.openingSavedId != null ||
        url.substringBefore('#') != tab.pageUrl.substringBefore('#')) {
        handler.cancel()
        return
    }
    cancelPageRequests(w, keepStartup = true)
    tab.insecure = true
    tab.passToken = null
    applyFormPolicy(w, tab)
    tab.pendingCertificate = handler
    fun finish(trusted: Boolean) {
        if (tab.pendingCertificate !== handler) return
        tab.pendingCertificate = null
        val current = isCurrent(w, navigation)
        val allow = SiteConfig.allowSsl(this)
        if (trusted && current && allow && !tab.failedNavigation && !tab.localPage) {
            tab.userCertificate = true
            handler.proceed()
        } else {
            handler.cancel()
            if (tab.view === w && tab.navigation == navigation) tab.failedNavigation = true
            if (current && !allow) toast("Connection blocked: untrusted certificate")
        }
        if (current) updateChrome()
    }
    if (!isCurrent(w, navigation) || !SiteConfig.allowSsl(this) || Build.VERSION.SDK_INT < 29 ||
        error.primaryError != SslError.SSL_UNTRUSTED ||
        (0..SslError.SSL_INVALID).any { it != SslError.SSL_UNTRUSTED && error.hasError(it) }) {
        finish(false)
        return
    }
    val leaf = error.certificate?.x509Certificate ?: run { finish(false); return }
    val host = uri.webHost ?: run { finish(false); return }
    onIo(work = { verifiedByUserCa(leaf, host) }, failed = { finish(false) }) { finish(it) }
}

private fun PageSnapshot.response(): WebResourceResponse {
    // The sandbox gives this document an opaque origin, even when restored by WebView.
    val images = if (readerText != null) "data: https:" else "data:"
    val fonts = if (readerText != null) HOME_URL else "data:"
    val headers = noStore + mapOf(
        "Content-Security-Policy" to "sandbox; default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; " +
            "img-src $images; font-src $fonts; form-action 'none'; frame-ancestors 'none'",
        "Referrer-Policy" to "no-referrer",
        "X-Content-Type-Options" to "nosniff"
    )
    return WebResourceResponse("text/html", "utf-8", 200, "OK", headers, body.inputStream())
}

/** WebView calls this on a worker thread. Read only the tab's published fields. */
private fun MainActivity.intercept(w: ZeroWebView, request: WebResourceRequest): WebResourceResponse? {
    val tab = w.tab
    if (tab.view !== w) return denied()
    val uri = request.url
    val url = uri.toString()
    val host = uri.webHost.orEmpty()
    val main = request.isForMainFrame
    if (tab.savedId != null && !main) return denied()
    if (uri.isBrowserAsset()) {
        return try {
            val path = uri.path.orEmpty()
            when {
                request.method != "GET" -> denied()
                url == HOME_URL && main -> WebResourceResponse("text/html", "utf-8", 200, "OK", homeHeaders,
                    HomePage.buildHtml(applicationContext).byteInputStream())
                main -> tab.snapshotFor(url)?.response() ?: denied()
                !url.startsWith(HOME_URL) -> denied()
                !tab.page && path.startsWith("/user/home_bg") && '/' !in path.removePrefix("/user/") &&
                    prefs.prefString("bg_image", "") == path.removePrefix("/user/") ->
                    assetLoader.shouldInterceptRequest(uri)?.apply { responseHeaders = noStore } ?: denied()
                path.startsWith("/user/") && isUserFont(path.removePrefix("/user/")) &&
                    prefs.prefString("font", "") == "custom:${path.removePrefix("/user/")}" -> {
                    val font = assetLoader.shouldInterceptRequest(uri) ?: return denied()
                    val origin = request.requestHeaders.entries.firstOrNull { it.key.equals("Origin", true) }?.value
                    val requester = origin?.let { siteUri(it) }
                    if (!(origin == "null" && tab.reader) &&
                        (requester == null || siteUri(tab.pageUrl)?.sameWebOrigin(requester) != true)) {
                        font.data?.close()
                        return denied()
                    }
                    font.responseHeaders = noStore + ("Access-Control-Allow-Origin" to checkNotNull(origin))
                    font
                }
                else -> denied()
            }
        } catch (_: Exception) { denied() }
    }
    val socket = !main && (uri.scheme == "ws" || uri.scheme == "wss")
    if (uri.scheme != "http" && uri.scheme != "https" && !socket) return null
    if (url.length > 32768 || host.length !in 1..254 || (main && siteUri(url) == null)) return denied()
    // Also cover requests (including POST) that bypass shouldOverrideUrlLoading.
    if ((!w.noCookies || main) && needsCookieIsolation(host) != w.noCookies) return denied()
    val headers = request.requestHeaders.orEmpty()
    val popupSource = tab.popupSource.takeIf { main }
    val pageUrl = popupSource ?: if (main) url else tab.snapshot?.originalUrl ?: tab.pageUrl
    val pageHost = popupSource?.let { Uri.parse(it).webHost } ?: if (main) host else tab.lastHost
    val type = AdBlock.classifyType(url, headers, main)
    val bypass = main && tab.adblockBypassUrl == url
    if (bypass) tab.adblockBypassUrl = null
    val blocked = !bypass && pageHost.isNotEmpty() && SiteConfig.effective(this, pageHost).adblock &&
        AdBlock.isBlocked(url, host, pageUrl, pageHost, type, cache = !tab.incognito, popup = popupSource != null)
    if (!tab.incognito && tab.view === w && tab.historyEpoch == BrowsingData.historyEpoch) {
        NetLog.add(NetEntry(System.currentTimeMillis(), url, request.method ?: "GET", type, blocked,
            pageHost, pageUrl, popupSource != null))
        val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty()
        if (!blocked && !socket && Sniffer.mediaMime(url, accept) && Sniffer.add(url, accept.take(60), pageHost)) {
            runOnUiThread { if (currentWebOrNull() === w) updateSnifferButton() }
        }
    }
    if (!blocked) return null
    if (!tab.incognito) AdBlock.noteBlocked()
    if (type == ReqType.WEBSOCKET) return denied()
    // Valid, empty replacement resources keep sites that depend on load events working.
    val (mime, body) = when {
        main -> "text/html" to AdBlock.blockedPageHtml(url)
        type == ReqType.SCRIPT -> "application/javascript" to ""
        type == ReqType.STYLESHEET -> "text/css" to ""
        type == ReqType.SUBDOCUMENT || type == ReqType.DOCUMENT -> "text/html" to "<!doctype html><html></html>"
        type == ReqType.IMAGE -> "image/gif" to ""
        else -> "text/plain" to ""
    }
    val bytes = if (type == ReqType.IMAGE) blankGif else body.toByteArray()
    val responseHeaders = if (mime == "text/html") blockedDocumentHeaders else noStore
    return WebResourceResponse(mime, "utf-8", 200, "OK", responseHeaders, bytes.inputStream())
}

private fun MainActivity.allowedDestination(w: ZeroWebView, url: String, uri: Uri?): Boolean {
    if (url == "about:blank" && w.tab.popup) return true
    if (uri == null) return false
    return if (uri.isBrowserAsset()) url == HOME_URL || w.tab.snapshotFor(url) != null
    else needsCookieIsolation(uri.webHost) == w.noCookies
}

private fun MainActivity.blockNavigation(w: ZeroWebView) {
    w.settings.javaScriptEnabled = false
    w.tab.passToken = null
    if (currentWebOrNull() === w) toast("Page blocked by the tab's privacy settings")
    loadHome(w, resetHistory = true)
}

/** A navigation, Android cancellation and the dialog button can race one another. */
internal fun MainActivity.showWebPrompt(
    w: WebView, builder: AlertDialog.Builder, positive: String, negative: String? = null,
    sensitive: Boolean = false, neutral: String? = null, onNeutral: (() -> Unit)? = null,
    answer: (Boolean) -> Unit
): AlertDialog? {
    val tab = state(w)
    val navigation = tab.navigation
    if (!canPrompt(w, navigation)) {
        answer(false)
        return null
    }
    // A download can leave the previous document in the WebView without committing the URL.
    val document = w.url
    var answered = false
    fun resolve(accepted: Boolean) {
        if (answered) return
        answered = true
        tab.cancelPrompt = null
        answer(accepted && pageVisible && isCurrent(w, navigation) && w.url == document && !tab.failedNavigation)
    }
    builder.setPositiveButton(positive) { _, _ -> resolve(true) }
    if (negative != null) builder.setNegativeButton(negative) { _, _ -> resolve(false) }
    // The neutral button accepts like the positive one and then remembers the choice.
    if (neutral != null) builder.setNeutralButton(neutral) { _, _ ->
        resolve(true)
        onNeutral?.invoke()
    }
    val dialog = builder.setOnCancelListener { resolve(false) }.setOnDismissListener { resolve(false) }.create()
    if (sensitive || tab.incognito) dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    tab.cancelPrompt = { dialog.dismiss(); resolve(false) }
    return try { dialog.show(); dialog } catch (_: RuntimeException) { resolve(false); null }
}

/** WebView cancels HTTP authentication unless the app answers. The dialog names
 *  the origin that is asking, and only that origin may ask: a sub-resource from
 *  another host must not be able to prompt for the user's credentials. */
private fun MainActivity.httpAuth(w: ZeroWebView, handler: HttpAuthHandler, host: String, realm: String) {
    val tab = w.tab
    fun refuse() { try { handler.cancel() } catch (_: RuntimeException) {} }
    if (!canPrompt(w, tab.navigation) || !tab.page || tab.localPage || tab.failedNavigation) { refuse(); return }
    val asker = host.removeSurrounding("[", "]")
    fun matches(uri: Uri?) = uri?.webHost.equals(asker, true)
    val target = siteUri(w.url.orEmpty())?.takeIf { matches(it) }
        ?: tab.authUrl?.let { siteUri(it) }?.takeIf { matches(it) }
    if (target == null) { refuse(); return }
    val origin = "${target.scheme}://${target.authority}"
    // The realm is server-supplied text; keep it to one short line.
    val label = realm.replace(Regex("\\s+"), " ").trim().take(120)
    val box = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), 0)
    }
    val user = EditText(this).apply { hint = "Username"; setSingleLine() }
    val pass = EditText(this).apply {
        hint = "Password"; setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    box.addView(user); box.addView(pass)
    showWebPrompt(w, AlertDialog.Builder(this).setTitle("Sign in")
        .setMessage(if (label.isEmpty()) "Sign in to $origin" else "Sign in to $origin\n“$label”")
        .setView(box), "Sign in", "Cancel", sensitive = true) { ok ->
        if (ok) try { handler.proceed(user.text.toString(), pass.text.toString()) } catch (_: RuntimeException) {}
        else refuse()
    }
}

internal fun MainActivity.createWeb(tab: TabState, noCookies: Boolean =
    needsCookieIsolation(tab.snapshot?.originalUrl?.let { siteUri(it)?.webHost }
        ?: tab.pendingUrl?.let { siteUri(it)?.webHost })): WebView? {
    val activity = this
    val w = try { ZeroWebView(this, tab, noCookies) } catch (_: RuntimeException) {
        toast("Unable to open a tab. Check Android System WebView.")
        if (currentWebOrNull() == null) finish()
        return null
    }
    if (!PrivateBrowsing.attach(w)) {
        w.destroy()
        toast(if (tab.incognito) "Incognito requires a WebView with profile isolation"
            else "Cannot isolate cookies on this WebView. Block cookies for all sites to continue.")
        return null
    }
    tab.view = w
    // Settings belong to this new view; the next applySiteSettings() pushes them.
    tab.appliedAgent = null
    tab.appliedThirdParty = null
    tab.appliedDark = null
    w.settings.apply {
        javaScriptEnabled = false
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        setSupportMultipleWindows(true)
        javaScriptCanOpenWindowsAutomatically = false
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = true
        displayZoomControls = false
        setSupportZoom(true)
        if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (tab.incognito) cacheMode = WebSettings.LOAD_NO_CACHE
    }
    w.setBackgroundColor(Color.WHITE)
    if (!tab.incognito) {
        w.addJavascriptInterface(PickerBridge(this, w), "ZeroPicker")
        w.addJavascriptInterface(PassBridge(this, w), "ZeroPass")
    }
    // Only answers with the token of a download the user started on this page.
    w.addJavascriptInterface(PageFileBridge(this, w), "ZeroPageFile")
    w.addJavascriptInterface(VideoBridge(), "ZeroVideo")
    w.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            try { intercept(w, request) } catch (_: Exception) { denied() }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            // Callbacks from the stopped document can still be queued while
            // the saved page is read. Only explicit navigation may cancel it.
            if (tab.view !== view || tab.openingSavedId != null) return
            cancelPageRequests(view, url)
            if (tab.userCertificate) {
                view.clearSslPreferences()
                tab.userCertificate = false
            }
            if (currentWebOrNull() === view) {
                readText = null
                tts?.stop()
                if (currentWebForVideo === view) hideVideo()
                hideRedirectPrompt()
                hideFindBar()
                translateBtnUrl = url
                translateBtnEnabled = false
                hideTranslateButton()
                pageBgColor = null
            }
            tab.beginNavigation()
            tab.pageColor = null
            tab.historyEpoch = BrowsingData.historyEpoch
            tab.failedNavigation = false
            tab.injectedEarly = false
            tab.appliedFilters = ""
            tab.filterTask?.cancel(true)
            tab.appliedTools = ""
            tab.appliedPassToken = null
            tab.hasTranslatedText = false
            tab.title = ""
            tab.pageUrl = url
            tab.downloadUrl = ""
            tab.page = url != HOME_URL
            tab.snapshot = tab.snapshotFor(url)
            val uri = webUri(url)
            val internal = uri?.isBrowserAsset() == true
            tab.insecure = internal || uri?.scheme != "https"
            if (!allowedDestination(w, url, uri)) {
                // A server redirect or a restored history item can skip shouldOverrideUrlLoading.
                blockNavigation(w)
                return
            }
            if (tab.page) tab.clearHistoryOnHome = false
            tab.passToken = if (!tab.insecure && tab.page && !tab.incognito && !SiteConfig.allowSsl(activity) &&
                prefs.prefBool("save_passwords", true)) UUID.randomUUID().toString() else null
            tab.fillPrompted = false
            tab.pickerActive = false
            tab.pickerToken = null
            tab.lastHost = if (tab.localPage) currentHostOf(view) else if (tab.page) uri?.webHost.orEmpty() else ""
            applySiteSettings(view, tab.lastHost)
            if (currentWebOrNull() === view) {
                updateChrome(url)
                progress.visibility = if (tab.page) View.VISIBLE else View.INVISIBLE
            }
            if (uri != null && !internal && view.settings.javaScriptEnabled && scriptHandlers[view].isNullOrEmpty()) {
                injectDocumentFallback(view, tab.lastHost)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (tab.view !== view || tab.openingSavedId != null || view.url != url || tab.pageUrl != url ||
                tab.finishedNavigation == tab.navigation || exiting) return
            tab.finishedNavigation = tab.navigation
            if (tab.userCertificate) view.clearSslPreferences()
            if (url == HOME_URL && tab.clearHistoryOnHome) {
                tab.clearHistoryOnHome = false
                tab.clearSnapshots()
                view.clearHistory()
            }
            if (webUri(url) != null) tab.popupSource = null
            val current = currentWebOrNull() === view
            if (current) {
                progress.visibility = View.INVISIBLE
                updateChrome(url)
                updateSnifferButton()
            }
            if (!tab.page || tab.failedNavigation || tab.localPage || siteUri(url) == null || url == tab.downloadUrl) return
            if (!tab.incognito && !isDownloadUrl(url)) {
                val app = applicationContext
                val title = (view.title ?: url).take(4096)
                val epoch = tab.historyEpoch
                BrowserIo.writes.execute {
                    if (epoch == BrowsingData.historyEpoch) try {
                        Db(app).use { it.add("h", title, url); it.pruneHistory() }
                    } catch (_: Exception) { ZLog.w("History", "Could not save visit") }
                }
            }
            injectPageTools(view, url)
            if (!current) return
            samplePageBg()
            maybeOfferPasswordFill(view)
            if (translation != null) checkTranslationUpdates(view)
            else if (!tab.skipAutoTranslate && !tab.incognito &&
                !tab.insecure && prefs.prefBool(AUTO_TRANSLATE_PAGE + tab.lastHost, false)) {
                runTranslate(prefs.prefString("translate_target", "id"),
                    prefs.prefString("translate_mode", "Translation only") == "Bilingual",
                    prefs.prefString("translate_provider", "Microsoft"))
            }
            tab.skipAutoTranslate = false
            updateTranslateButton(url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (tab.view !== view || tab.openingSavedId != null || url == null || view.url != url) return
            val uri = webUri(url)
            if (!allowedDestination(w, url, uri)) {
                blockNavigation(w)
                return
            }
            if (tab.reloadAfterBack) {
                tab.reloadAfterBack = false
                if (!isReload && siteUri(url) != null) view.post {
                    if (tab.view === view && tab.openingSavedId == null && view.url == url && tab.pageUrl == url && !tab.localPage &&
                        !tab.failedNavigation) view.reload()
                }
            }
            if (url != tab.pageUrl && uri != null) {
                cancelPageRequests(view, url)
                val sameOrigin = siteUri(tab.pageUrl)?.sameWebOrigin(uri) == true
                tab.beginNavigation(sameDocument = sameOrigin)
                tab.pageUrl = url
                tab.page = url != HOME_URL
                tab.snapshot = tab.snapshotFor(url)
                tab.insecure = tab.failedNavigation || tab.userCertificate || uri.isBrowserAsset() || uri.scheme != "https"
                tab.lastHost = if (tab.localPage) currentHostOf(view) else if (tab.page) uri.webHost.orEmpty() else ""
                if (!sameOrigin) {
                    tab.passToken = null
                    tab.pickerToken = null
                    tab.pickerActive = false
                    tab.appliedTools = ""
                    applySiteSettings(view, tab.lastHost)
                } else applyFormPolicy(view, tab)
                if (tab.page && !uri.isBrowserAsset()) injectPageTools(view, url)
            }
            if (currentWebOrNull() === view) updateChrome(url)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (tab.view !== view || tab.openingSavedId != null) return true
            val uri = request.url
            val url = uri.toString()
            if (url.length > 32768) return true
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (!request.isForMainFrame) {
                return scheme !in setOf("https", "http", "about", "data", "blob")
            }
            if (scheme == "zero-blocked") {
                activity.showBlockedPage(Uri.decode(url.removePrefix("zero-blocked:")))
                return true
            }
            if (scheme == "zero-continue") {
                val target = Uri.decode(url.removePrefix("zero-continue:"))
                if (tab.localPage && siteUri(target) != null) {
                    // The user explicitly chose to load this blocked URL once.
                    tab.adblockBypassUrl = target
                    view.loadUrl(target)
                }
                return true
            }
            if (scheme == "http" || scheme == "https") {
                val destination = webUri(url) ?: return true
                val host = destination.webHost ?: return true
                if (destination.isBrowserAsset()) {
                    if (url == "${HOME_URL}search" && !tab.page && view.url == HOME_URL &&
                        currentWebOrNull() === view && request.hasGesture()) openSearch()
                    if (tab.snapshotFor(url) === tab.snapshot && tab.snapshot != null) return false
                    return true
                }
                if (tab.localPage) {
                    if (currentWebOrNull() === view && request.hasGesture() && request.method == "GET")
                        newTab(url, tab.incognito)
                    return true
                }
                val from = tab.lastHost
                if ((request.isRedirect || !request.hasGesture()) && from.isNotEmpty() && !SiteConfig.effective(activity, from).redirect &&
                    siteUri(tab.pageUrl)?.sameWebOrigin(destination) != true) {
                    showRedirectPrompt(view, url, from, host)
                    return true
                }
                if (needsCookieIsolation(host) != w.noCookies) {
                    if (currentWebOrNull() === view && request.method == "GET") newTab(url, tab.incognito)
                    return true
                }
                // An HTTP auth prompt for this destination is allowed until it commits.
                tab.authUrl = url
                applySiteSettings(view, host)
                return false
            }
            if (scheme in setOf("about", "javascript", "data", "blob", "file", "content", "zero-saved")) return true
            if (view !== currentWebOrNull() || !request.hasGesture() || tab.localPage || !tab.page ||
                tab.failedNavigation || tab.pageUrl != view.url || siteUri(tab.pageUrl) == null) return true
            val parsed = if (scheme == "intent") {
                try { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) } catch (_: Exception) { return true }
            } else null
            handleExternalScheme(view, uri, request.hasGesture(), parsed)
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (tab.view === view && tab.openingSavedId == null && request.isForMainFrame && request.url.toString() == tab.pageUrl) {
                cancelPageRequests(view, keepStartup = true)
                tab.failedNavigation = true
                tab.insecure = true
                tab.passToken = null
                applyFormPolicy(view, tab)
                if (currentWebOrNull() === view) updateChrome()
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError?) {
            checkCertificate(w, handler, error)
        }

        override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
            httpAuth(w, handler, host, realm)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            rendererGone(view)
            return true
        }
    }
    w.webChromeClient = object : WebChromeClient() {
        override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
            if (tab.view !== view || tab.openingSavedId != null || tab.incognito || !tab.page || tab.localPage || tab.failedNavigation ||
                tab.historyEpoch != BrowsingData.historyEpoch || icon == null) return
            val url = view.url?.takeIf { it == tab.pageUrl && siteUri(it) != null } ?: return
            applicationContext.saveFavicon(url, icon)
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (tab.view !== view || tab.openingSavedId != null || !tab.page) return
            tab.title = title.orEmpty().take(1024)
            if (currentWebOrNull() === view) updateChrome()
        }

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (tab.view !== view || tab.openingSavedId != null) return
            if (currentWebOrNull() === view) {
                progress.progress = newProgress
                progress.visibility = if (tab.page && newProgress < 100) View.VISIBLE else View.INVISIBLE
            }
            if (!tab.injectedEarly && tab.page && newProgress >= 25 && view.url == tab.pageUrl) {
                tab.injectedEarly = true
                injectPageTools(view, tab.pageUrl)
            }
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!canPrompt(view, tab.navigation) || !tab.page || tab.localPage || tab.failedNavigation ||
                siteUri(tab.pageUrl) == null || tab.pageUrl != view.url) return false
            val host = tab.lastHost
            val mode = SiteConfig.effective(activity, host).popups
            if (mode == "Block" || (!isUserGesture && mode != "Allow")) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val navigation = tab.navigation
            fun complete(allow: Boolean) {
                if (allow && isCurrent(view, navigation)) {
                    val child = TabState(tab.incognito).apply { popup = true; popupSource = tab.pageUrl }
                    val popup = createWeb(child, w.noCookies)
                    if (popup != null) {
                        tabs.add(child)
                        applySiteSettings(popup, host)
                        if (selectTab(child)) transport.webView = popup
                        else { tabs.remove(child); disposeWeb(child) }
                    }
                }
                try { resultMsg.sendToTarget() } catch (_: IllegalStateException) {}
            }
            if (mode == "Ask first") {
                // Without a remembered choice, every target="_blank" link would prompt.
                val always = if (tab.incognito) null else
                    Pair("Always allow") { SiteConfig.set(activity, host, "popups", "Allow") }
                showWebPrompt(w, AlertDialog.Builder(activity).setTitle("Pop-up").setMessage("Allow pop-up from $host?"),
                    "Allow", "Block", neutral = always?.first, onNeutral = always?.second, answer = ::complete)
            } else complete(true)
            return true
        }

        override fun onCloseWindow(window: WebView) {
            if (tab.popup && tab.view === window) closeTab(window)
        }

        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
            if (!canPrompt(view, tab.navigation) || !tab.page || tab.localPage ||
                tab.failedNavigation || view.url != tab.pageUrl || siteUri(tab.pageUrl) == null) return false
            upload = cb
            uploadOwner = view
            uploadNavigation = tab.navigation
            uploadCode = nextFileRequestCode()
            return try {
                startActivityForResult(p.createIntent(), uploadCode)
                true
            } catch (_: Exception) { cancelUpload(); true }
        }

        override fun onShowCustomView(view: View, cb: CustomViewCallback) {
            if (video != null || currentWebOrNull() !== w) { cb.onCustomViewHidden(); return }
            currentWebForVideo = w
            video = view
            videoDone = cb
            view.setBackgroundColor(Color.BLACK)
            val container = VideoFrame(activity).apply { setBackgroundColor(Color.BLACK) }
            container.addView(view, FrameLayout.LayoutParams(-1, -1))
            (window.decorView as ViewGroup).addView(container, ViewGroup.LayoutParams(-1, -1))
            videoContainer = container
            @Suppress("DEPRECATION")
            beforeVideoUi = window.decorView.systemUiVisibility
            attachVideoGestures(container)
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        override fun onHideCustomView() {
            if (currentWebForVideo === w) hideVideo()
        }

        override fun onPermissionRequest(request: PermissionRequest) =
            requestSitePermission(w, request.origin?.toString().orEmpty(), request)

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (pendingPermission?.request === request) cancelSitePermission(w, alreadyCancelled = true)
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
            if (callback != null) requestSitePermission(w, origin.orEmpty(), location = callback)
        }

        override fun onGeolocationPermissionsHidePrompt() {
            if (pendingPermission?.request == null) cancelSitePermission(w, alreadyCancelled = true)
        }

        private fun dialogOrigin(view: WebView, url: String?): String? {
            if (!isCurrent(view, tab.navigation) || !tab.page || tab.localPage || tab.failedNavigation ||
                view.url != tab.pageUrl) return null
            val origin = siteUri(url.orEmpty()) ?: return null
            if (siteUri(tab.pageUrl)?.sameWebOrigin(origin) != true) return null
            return "${origin.scheme}://${origin.authority}"
        }

        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            val origin = dialogOrigin(view, url) ?: run { result.cancel(); return true }
            showWebPrompt(w, AlertDialog.Builder(activity).setTitle(origin).setMessage(message?.take(4096)), "OK") {
                if (it) result.confirm() else result.cancel()
            }
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            val origin = dialogOrigin(view, url) ?: run { result.cancel(); return true }
            showWebPrompt(w, AlertDialog.Builder(activity).setTitle(origin).setMessage(message?.take(4096)), "OK", "Cancel") {
                if (it) result.confirm() else result.cancel()
            }
            return true
        }

        override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            val origin = dialogOrigin(view, url)
            if (origin == null || !canPrompt(view, tab.navigation)) {
                result.confirm()
                return true
            }
            val builder = AlertDialog.Builder(activity).setTitle("Leave $origin?")
                .setMessage("Changes you made may not be saved.")
            showWebPrompt(view, builder, "Leave", "Stay") {
                if (it) result.confirm() else result.cancel()
            }
            return true
        }

        override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
            val origin = dialogOrigin(view, url) ?: run { result.cancel(); return true }
            val input = EditText(activity).apply { setText(defaultValue?.take(4096)) }
            showWebPrompt(w, AlertDialog.Builder(activity).setTitle(origin).setMessage(message?.take(4096)).setView(input),
                "OK", "Cancel", sensitive = true) {
                if (it) result.confirm(input.text.toString()) else result.cancel()
            }
            return true
        }
    }
    w.setOnLongClickListener { currentWebOrNull() === w && longPress(w) }
    w.setDownloadListener { url, agent, disposition, mime, size ->
        if (currentWebOrNull() === w && tab.page && !tab.localPage && !tab.failedNavigation) {
            tab.downloadUrl = url
            // Only the page itself can read a blob: URL; a data: URL needs no network.
            when {
                url.startsWith("blob:") -> startBlobDownload(w, url)
                url.startsWith("data:") -> startDataDownload(w, url)
                else -> download(url, agent.orEmpty(), disposition, mime, w.url, source = w, size = size)
            }
        }
    }
    w.setOnTouchListener(edgeSwipeListener(w))
    refreshDocumentScripts(w)
    return w
}

internal fun MainActivity.cancelUpload() {
    val cb = upload
    upload = null
    uploadOwner = null
    uploadNavigation = -1
    try { cb?.onReceiveValue(null) } catch (_: Exception) {}
}

internal fun MainActivity.hideVideo() {
    if (video == null) return
    // Before detaching: dropping a queued seek or rate must not drop the restore that follows.
    VideoCommand.clear()
    detachVideoGestures()
    videoContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
    videoContainer = null
    video?.let { (it.parent as? ViewGroup)?.removeView(it) }
    video = null
    currentWebForVideo = null
    val done = videoDone
    videoDone = null
    try { done?.onCustomViewHidden() } catch (_: Exception) {}
    @Suppress("DEPRECATION")
    window.decorView.systemUiVisibility = beforeVideoUi
    // syncBars() keeps the auto-hide state the page had before the video.
    syncBars()
    applyChromeColors()
}

private val downloadExtensions = setOf(
    "zip", "apk", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "dmg", "exe", "msi",
    "mp3", "m4a", "aac", "ogg", "flac", "wav", "mp4", "mkv", "webm", "avi", "mov",
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub"
)

internal fun isDownloadUrl(url: String): Boolean =
    Uri.parse(url).path.orEmpty().substringAfterLast('.', "").lowercase() in downloadExtensions
