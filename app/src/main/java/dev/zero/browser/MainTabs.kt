package dev.zero.browser

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import java.io.File
import java.util.Locale

private val addressBreaks = Regex("[\r\n]+")
private val privateIp = Regex("^(10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|192\\.168\\.\\d{1,3}\\.\\d{1,3}|172\\.(1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})$")

internal fun MainActivity.currentHostOf(w: WebView): String =
    state(w).let { Uri.parse(it.snapshot?.originalUrl ?: it.location()).webHost?.lowercase(Locale.ROOT).orEmpty() }

internal fun MainActivity.currentHost(): String = if (state(web).page) currentHostOf(web) else ""

private fun MainActivity.homeAddress(): String {
    val value = prefs.prefString("home", "").trim()
    if (value.isEmpty()) return HOME_URL
    return siteUri(if ("://" in value) value else "https://$value")?.toString() ?: HOME_URL
}

internal fun MainActivity.newTab(
    url: String? = null,
    incognito: Boolean = currentWebOrNull()?.let { state(it).incognito } ?: false,
    background: Boolean = false
): TabState? {
    if (isDestroyed || isFinishing || exiting) return null
    val tab = TabState(incognito, url ?: homeAddress())
    tabs.add(tab)
    if (background && currentWebOrNull() != null) {
        updateChrome()
    } else if (!selectTab(tab)) {
        tabs.remove(tab)
        if (currentWebOrNull() == null && (tab.pendingUrl != HOME_URL || incognito)) newTab(HOME_URL, incognito = false)
        else updateChrome()
        return null
    }
    return tab
}

internal fun MainActivity.restoreTabs(urls: List<String>, background: Boolean = false) {
    // Materialize only the selected tab. Leave the other URLs dormant until selected.
    val incognito = background && state(web).incognito
    val restored = urls.take(MAX_SAVED_TABS).map { TabState(incognito, it) }
    tabs.addAll(restored)
    if (background) return
    restored.lastOrNull()?.let { if (!selectTab(it)) newTab(HOME_URL, incognito = false) }
}

internal fun MainActivity.selectTab(tab: TabState): Boolean {
    if (tab !in tabs || isDestroyed || isFinishing || exiting) return false
    val previous = currentWebOrNull()
    val existing = tab.view
    val target = existing ?: createWeb(tab) ?: return false
    if (previous != null && previous !== target) {
        readText = null
        tts?.stop()
        cancelPageRequests(previous)
        hideTranslateButton()
        translateBtnEnabled = false
        hideFindBar()
        hideRedirectPrompt()
        if (video != null) hideVideo()
        previous.onPause()
    }
    web = target
    tab.lastAccess = ++tabAccess
    if (tab.incognito) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    pageBgColor = tab.pageColor
    render()
    if (existing == null) {
        val saved = tab.history?.takeIf {
            tab.historyEpoch == BrowsingData.historyEpoch && (target as ZeroWebView).noCookies == tab.historyNoCookies
        }
        tab.history = null
        val local = tab.snapshot
        val url = tab.pendingUrl ?: HOME_URL
        tab.pendingUrl = null
        if (saved != null) applySiteSettings(target, Uri.parse(url).webHost.orEmpty())
        val restored = saved != null && try { target.restoreState(saved) != null } catch (_: Exception) { false }
        when {
            restored -> updateChrome()
            local != null -> loadSnapshot(target, local)
            url == HOME_URL -> loadHome(target)
            else -> open(url)
        }
    }
    if (currentWebOrNull() !== target) return true
    target.onResume()
    if (existing != null && tab.page && !tab.localPage && tab.openingSavedId == null && tab.finishedNavigation == tab.navigation) {
        injectPageTools(target, tab.pageUrl)
        updateTranslateButton(tab.pageUrl)
        maybeOfferPasswordFill(target)
    }
    val memory = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    parkInactiveTabs(if (memory.isLowRamDevice) 2 else 4)
    return true
}

/** Retain only a few recently used renderers. A parked tab's state stays in memory. */
internal fun MainActivity.parkInactiveTabs(limit: Int) {
    val inactive = tabs.filter { it.view != null && it.view !== web }.sortedByDescending { it.lastAccess }
    for (tab in inactive.drop((limit - 1).coerceAtLeast(0))) {
        val w = tab.view ?: continue
        // Disk reads can still be in flight. A saved page must reopen from its
        // database ID even when the replaced WebView was still on the homepage.
        val saved = tab.savedAddress
        tab.pendingUrl = saved ?: tab.location().takeIf { tab.page && siteUri(it) != null } ?: HOME_URL
        if (saved == null && tab.page && !tab.localPage && tab.pendingUrl != HOME_URL &&
            tab.historyEpoch == BrowsingData.historyEpoch && limit > 1) {
            val bundle = Bundle()
            try {
                if (w.saveState(bundle) != null) {
                    tab.history = bundle
                    tab.historyNoCookies = (w as ZeroWebView).noCookies
                }
            } catch (_: Exception) {}
        }
        disposeWeb(tab)
        if (saved != null) {
            tab.history = null
            tab.page = true
            tab.pageUrl = saved
            tab.title = "Saved page"
            tab.leaveLocalPage()
        }
        tab.lastSnapshot = tab.snapshot
    }
    // Do not accumulate unbounded serialized back/forward lists either.
    tabs.filter { it.history != null }.sortedByDescending { it.lastAccess }
        .drop(if (limit > 1) 8 else 0).forEach { it.history = null }
    var budget = if (limit > 1) 4 * 1024 * 1024 else 0
    for (tab in tabs.filter { it.view == null && it.localPage }.sortedByDescending { it.lastAccess }) {
        val snapshot = tab.snapshot ?: continue
        val bytes = snapshot.body.size + (snapshot.readerText?.length ?: 0) * 2
        if (bytes <= budget) budget -= bytes else {
            tab.lastSnapshot = null
            tab.leaveLocalPage()
            if (tab.pendingUrl == HOME_URL) {
                tab.page = false
                tab.title = ""
            }
        }
    }
}

internal fun MainActivity.disposeWeb(tab: TabState, rendererGone: Boolean = false) {
    val w = tab.view ?: return
    tab.view = null
    cancelPageRequests(w)
    tab.filterTask?.cancel(true)
    tab.filterTask = null
    tab.beginNavigation()
    tab.passToken = null
    tab.pickerActive = false
    tab.pickerToken = null
    if (w === currentWebForVideo) hideVideo()
    if (isWebInitialized() && w === web) {
        readText = null
        tts?.stop()
        hideTranslateButton()
        translateBtnEnabled = false
        hideRedirectPrompt()
        hideFindBar()
    }
    val handlers = scriptHandlers.remove(w)
    if (!rendererGone) {
        handlers?.forEach { try { it.remove() } catch (_: Exception) {} }
        if (tab.userCertificate) w.clearSslPreferences()
        try { w.stopLoading() } catch (_: Exception) {}
    }
    tab.userCertificate = false
    (w.parent as? ViewGroup)?.removeView(w)
    try { w.destroy() } catch (e: Exception) { ZLog.w("Tabs", "WebView cleanup failed", e) }
}

internal fun MainActivity.rendererGone(w: WebView) {
    val tab = liveTab(w) ?: return
    val active = w === web
    val retry = tab.savedAddress ?: tab.snapshot?.originalUrl
        ?: tab.pageUrl.takeIf { siteUri(it) != null }
    disposeWeb(tab, rendererGone = true)
    tab.history = null
    tab.leaveLocalPage()
    tab.lastSnapshot = null
    tab.pendingUrl = if (active) HOME_URL else retry ?: HOME_URL
    if (!active || isFinishing || isDestroyed) return
    // Do not automatically re-enter a page which may have crashed the renderer.
    if (!selectTab(tab)) {
        closeTabs(listOf(tab))
        return
    }
    if (retry != null && retry != HOME_URL) {
        val owner = web
        val dialog = AlertDialog.Builder(this).setTitle("Page stopped")
            .setMessage("The web renderer stopped. Reload this page?")
            .setPositiveButton("Reload") { _, _ ->
                if (currentWebOrNull() === owner && tab.view === owner && !tab.page) open(retry)
            }
            .setNegativeButton("Cancel", null).create()
        showTabDialog(owner, dialog, keepDuringStartup = true)
    }
}

internal fun MainActivity.loadHome(w: WebView, resetHistory: Boolean = false) {
    val st = liveTab(w) ?: return
    cancelPageRequests(w)
    st.beginNavigation()
    st.clearHistoryOnHome = resetHistory
    st.failedNavigation = false
    st.page = false
    st.pageUrl = HOME_URL
    st.leaveLocalPage()
    st.insecure = false
    st.passToken = null
    st.popupSource = null
    st.title = ""
    st.lastHost = ""
    st.pickerActive = false
    st.reloadAfterBack = false
    applySiteSettings(w, "")
    w.stopLoading()
    // The local response is generated in shouldInterceptRequest, off the UI thread.
    if (w.url == HOME_URL) w.reload() else w.loadUrl(HOME_URL)
    if (w === web) updateChrome()
}

internal fun MainActivity.goHome() {
    toolbarsHidden = false
    syncBars()
    val address = homeAddress()
    if (address == HOME_URL) loadHome(web) else open(address)
}

internal fun MainActivity.render() {
    toolbarsHidden = false
    syncBars()
    for (i in holder.childCount - 1 downTo 0) {
        val c = holder.getChildAt(i)
        if (c is WebView && c !== web) holder.removeViewAt(i)
    }
    if (web.parent !== holder) {
        (web.parent as? ViewGroup)?.removeView(web)
        holder.addView(web, 0, FrameLayout.LayoutParams(-1, -1))
    }
    updateChrome()
    updateFloatingButton()
    updateSnifferButton()
}

internal fun MainActivity.closeTab(w: WebView) {
    liveTab(w)?.let { closeTabs(listOf(it)) }
}

internal fun MainActivity.closeTabs(closing: List<TabState>) {
    if (closing.isEmpty()) return
    val removing = closing.toSet()
    val current = state(web)
    val index = tabs.indexOf(current)
    val undo = closing.singleOrNull()?.takeIf {
        it.page && !it.incognito && !it.localPage &&
            it.historyEpoch == BrowsingData.historyEpoch && prefs.prefBool("undo", false)
    }?.location()?.takeIf { siteUri(it) != null }
    tabs.removeAll(removing)
    closing.forEach {
        disposeWeb(it)
        it.history = null
        it.snapshot = null
        it.lastSnapshot = null
    }
    if (closing.any { it.incognito } && tabs.none { it.incognito }) PrivateBrowsing.end()
    when {
        tabs.isEmpty() -> newTab(incognito = false)
        current in removing -> {
            val next = tabs[index.coerceIn(0, tabs.lastIndex)]
            if (!selectTab(next)) newTab(incognito = false)
        }
        else -> updateChrome()
    }
    if (undo != null && currentWebOrNull()?.let { !state(it).incognito } == true) offerUndo(undo)
}

internal fun MainActivity.offerUndo(url: String) {
    val epoch = BrowsingData.historyEpoch
    val bar = label("Tab closed  •  UNDO", 14f).apply {
        background = round(0xFF333333.toInt(), 24)
        setTextColor(Color.WHITE)
        setOnClickListener {
            (it.parent as? ViewGroup)?.removeView(it)
            if (epoch == BrowsingData.historyEpoch && !state(web).incognito) newTab(url, incognito = false)
        }
    }
    holder.addView(bar, FrameLayout.LayoutParams(-2, dp(44), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        setMargins(dp(12), 0, dp(12), dp(14))
    })
    bar.postDelayed({ (bar.parent as? ViewGroup)?.removeView(bar) }, 4000)
}

internal fun MainActivity.goBack(): Boolean {
    val owner = currentWebOrNull() ?: return false
    val st = state(owner)
    if (st.openingSavedId != null) {
        cancelOpeningSaved(owner, st)
        return true
    }
    if (!st.clearHistoryOnHome && moveInHistory(-1)) return true
    when {
        st.reader -> st.snapshot?.originalUrl?.let { open(it) }
        st.returnToCaller -> if (tabs.size == 1) finish() else closeTab(owner)
        (st.sourceUrl != null || st.popup) && tabs.size > 1 -> closeTab(owner)
        // A direct launch may have no previous entry. Don't put the page the
        // user just left behind the fallback homepage and create a Back loop.
        st.page -> loadHome(owner, resetHistory = true)
        tabs.size > 1 -> closeTab(owner)
        else -> return false
    }
    return true
}

internal fun MainActivity.goForward() {
    moveInHistory(1)
}

/** Apply the destination's policy before WebView restores a cached document. */
private fun MainActivity.moveInHistory(step: Int): Boolean {
    val w = currentWebOrNull() as? ZeroWebView ?: return false
    val st = w.tab
    val history = w.copyBackForwardList()
    var index = history.currentIndex + step
    while (index in 0 until history.size) {
        val offset = index - history.currentIndex
        val url = history.getItemAtIndex(index)?.url.orEmpty()
        index += step
        val snapshot = st.snapshotFor(url)
        val uri = webUri(url) ?: continue
        val home = url == HOME_URL
        if (uri.isBrowserAsset() && !home && snapshot == null) continue
        if (!home && snapshot == null && needsCookieIsolation(uri.webHost) != w.noCookies) {
            newTab(url, st.incognito)
            return true
        }
        // Apply the destination's reload policy, not the page being left.
        val host = if (home) "" else snapshot?.let { Uri.parse(it.originalUrl).webHost } ?: uri.webHost
        st.reloadAfterBack = step < 0 && !home && snapshot == null &&
            !SiteConfig.effective(this, host).goBackNoReload
        st.beginNavigation()
        st.authUrl = url
        st.snapshot = snapshot
        st.page = !home
        st.insecure = true
        st.passToken = null
        st.pickerActive = false
        st.pickerToken = null
        cancelPageRequests(w)
        applySiteSettings(w, host)
        w.goBackOrForward(offset)
        return true
    }
    return false
}

internal fun MainActivity.reloadPage() {
    val w = currentWebOrNull() ?: return
    val tab = state(w)
    if (tab.openingSavedId != null) return
    when {
        !tab.page -> loadHome(w)
        tab.localPage -> {
            w.settings.javaScriptEnabled = false
            w.reload()
        }
        siteUri(w.url.orEmpty()) != null -> w.reload()
        else -> loadHome(w)
    }
}

internal fun MainActivity.open(text: String) {
    val t = text.replace(addressBreaks, " ").trim()
    if (t.isEmpty() || t.length > 32768) { toast("Invalid address"); return }
    if (t.startsWith("zero-saved://")) {
        val id = t.removePrefix("zero-saved://").toLongOrNull()
        if (id != null) openSaved(web, id)
        return
    }
    val url = normalize(t)
    val uri = webUri(url)
    if (uri == null) { toast("Invalid web address"); return }
    val host = uri.webHost.orEmpty()
    if (uri.isBrowserAsset()) { loadHome(web); return }
    val st = state(web)
    // WebView cannot switch profiles after loading anything. Keep the old
    // page in its original tab when crossing a cookie-policy boundary.
    if (needsCookieIsolation(host) != (web as ZeroWebView).noCookies) {
        newTab(uri.toString(), st.incognito)
        return
    }
    cancelPageRequests(web)
    st.beginNavigation()
    st.clearHistoryOnHome = false
    st.failedNavigation = false
    st.page = true
    st.leaveLocalPage()
    st.pageUrl = uri.toString()
    st.title = ""
    st.popupSource = null
    st.insecure = true; st.lastHost = host; st.pickerActive = false
    st.passToken = null; st.reloadAfterBack = false
    applySiteSettings(web, host)
    loadUrlWithHeaders(web, uri.toString())
    updateChrome(uri.toString())
}

internal fun MainActivity.normalize(t: String): String {
    val engineName = prefs.prefString("engine", "Google")
    val choices = allEngines()
    val engine = choices[engineName]
    fun search(): String {
        if (engine == null) return ""
        recordSearch(t)
        return engineUrl(engine, t)
    }
    val space = t.indexOf(' ')
    if (space > 0) {
        val name = allShortcuts()[t.substring(0, space)]
        val query = t.substring(space + 1).trim()
        if (name != null && query.isNotEmpty()) {
            val template = choices[name] ?: return ""
            recordSearch(query)
            return engineUrl(template, query)
        }
    }
    val value = if (t.startsWith("//")) t.trimStart('/') else t
    if (value.substringBefore(' ').contains("://")) return webUri(value.replace(" ", "%20"))?.toString().orEmpty()
    if (' ' in value) return search()
    val hostPort = value.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
    val host = (if (hostPort.startsWith("[")) hostPort.substringBefore(']').removePrefix("[")
        else hostPort.substringBefore(':')).lowercase(Locale.ROOT)
    return when {
        host == "localhost" || host == "::1" || privateIp.matches(host) -> "http://$value"
        '.' in host || (hostPort.startsWith('[') && ':' in host) -> "https://$value"
        else -> search()
    }
}

internal const val MAX_SAVED_PAGE_BYTES = 8 * 1024 * 1024

/** Use a sandboxed response, never the source site's origin or a data: history URL. */
internal fun MainActivity.loadSnapshot(w: WebView, snapshot: PageSnapshot) {
    val tab = liveTab(w) ?: return
    cancelPageRequests(w)
    tab.beginNavigation()
    tab.clearHistoryOnHome = false
    tab.failedNavigation = false
    tab.page = true
    tab.snapshot = snapshot
    tab.lastSnapshot = snapshot
    tab.insecure = true
    tab.passToken = null
    tab.pickerActive = false
    tab.pageUrl = snapshot.address
    tab.lastHost = Uri.parse(snapshot.originalUrl).webHost.orEmpty()
    tab.title = ""
    tab.popupSource = null
    w.stopLoading()
    w.settings.javaScriptEnabled = false
    applyFormPolicy(w, tab)
    w.loadUrl(snapshot.address)
    if (currentWebOrNull() === w) updateChrome()
}

private fun MainActivity.cancelOpeningSaved(w: WebView, tab: TabState) {
    tab.beginNavigation(sameDocument = true)
    // stopLoading() can leave a different document committed in the renderer.
    // Do not reuse the previous page's security state for that document.
    if (w.url != tab.pageUrl || webUri(tab.pageUrl) == null) {
        loadHome(w)
        return
    }
    applyFormPolicy(w, tab)
    if (currentWebOrNull() === w) {
        progress.visibility = View.INVISIBLE
        updateChrome()
        if (tab.finishedNavigation == tab.navigation) injectPageTools(w, tab.pageUrl)
    }
}

internal fun MainActivity.openSaved(w: WebView, id: Long) {
    val st = liveTab(w) ?: return
    if (w === currentWebOrNull() && st.pickerActive) cancelPicker()
    cancelPageRequests(w)
    val navigation = st.beginNavigation(sameDocument = true)
    st.openingSavedId = id
    st.filterTask?.cancel(true)
    st.appliedFilters = ""
    applyFormPolicy(w, st)
    w.stopLoading()
    val app = applicationContext
    st.savedRequest = onIo(work = {
        val entry = Db(app).use { it.getSaved(id) } ?: error("Missing page")
        require(siteUri(entry.url) != null && entry.extra == File(entry.extra).name && entry.extra.endsWith(".html"))
        val file = File(File(app.filesDir, "saved"), entry.extra)
        val prefix = "<!doctype html><meta charset=utf-8><base href=\"${escapeHtml(entry.url)}\">".byteInputStream()
        val bytes = java.io.SequenceInputStream(prefix, file.inputStream()).use {
            it.readLimited(MAX_SAVED_PAGE_BYTES + 256 * 1024)
        }
        PageSnapshot(entry.url, bytes, savedId = id)
    }, failed = {
        if (st.view === w && st.navigation == navigation && st.openingSavedId == id) {
            cancelOpeningSaved(w, st)
            if (currentWebOrNull() === w) toast("Unable to open saved page")
        }
    }) { snapshot ->
        if (st.view === w && st.navigation == navigation && st.openingSavedId == id && !exiting) {
            st.savedRequest = null
            loadSnapshot(w, snapshot)
        }
    }
}
