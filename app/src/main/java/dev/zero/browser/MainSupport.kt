package dev.zero.browser

import android.app.Dialog
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebView
import java.util.UUID

internal const val MAX_SAVED_TABS = 256
internal const val MAX_TAB_CHARS = 256 * 1024

/** A private, unguessable history entry. Only the owning WebView can request its bytes. */
internal class PageSnapshot(
    val originalUrl: String,
    val body: ByteArray,
    val savedId: Long? = null,
    val readerText: String? = null,
    val source: Boolean = false,
    val closeOnBack: Boolean = false
) {
    val address = "${HOME_URL}snapshot/${UUID.randomUUID()}"
}

/** A tab can be parked without retaining a renderer or the Activity's view tree. */
internal class TabState(val incognito: Boolean = false, var pendingUrl: String? = null) {
    @Volatile var view: WebView? = null
    var history: Bundle? = null
    var lastAccess = 0L
    @Volatile var historyEpoch = BrowsingData.historyEpoch
    var navigation = 0L
        private set
    var openingSavedId: Long? = null
    var savedRequest: java.util.concurrent.Future<*>? = null
    var title = ""
    var reloadAfterBack = false
    var clearHistoryOnHome = false
    var finishedNavigation = -1L
    var failedNavigation = false
    var returnToCaller = false
    @Volatile var adblockBypassUrl: String? = null
    var popup = false
    @Volatile var popupSource: String? = null
    var historyNoCookies = false
    var pageColor: Int? = null
    var appliedFilters = ""
    var filterTask: java.util.concurrent.Future<*>? = null
    var appliedTools = ""
    var appliedPassToken: String? = null
    // Even a partially translated document needs the Restore original action.
    var hasTranslatedText = false
    var skipAutoTranslate = false
    @Volatile var page = pendingUrl != null && pendingUrl != HOME_URL
    @Volatile var snapshot: PageSnapshot? = null
    // Recent local pages (log -> warning -> back) stay reachable in history.
    @Volatile var snapshots: List<PageSnapshot> = emptyList()
    val localPage get() = snapshot != null
    val readerText get() = snapshot?.readerText
    val reader get() = readerText != null
    val savedId get() = snapshot?.savedId
    val savedAddress get() = (openingSavedId ?: savedId)?.let { "zero-saved://$it" }
    val sourceUrl get() = snapshot?.takeIf { it.source }?.originalUrl
    var localDesktop: Boolean? = null
    var localImages: Boolean? = null
    var localZoom: Int? = null
    // Values last pushed to the view's WebSettings; see applySiteSettings.
    var appliedAgent: String? = null
    var appliedThirdParty: Boolean? = null
    var appliedDark: Boolean? = null
    var pickerActive = false
    @Volatile var pickerToken: String? = null
    @Volatile var passToken: String? = null
    var fillPrompted = false
    @Volatile var pageUrl = pendingUrl.orEmpty()
    @Volatile var insecure = false
    var pendingCertificate: android.webkit.SslErrorHandler? = null
    var userCertificate = false
    var cancelPrompt: (() -> Unit)? = null
    val dialogs = mutableSetOf<Dialog>()
    var startupDialog: Dialog? = null
    var loginDialog: android.app.AlertDialog? = null
    var savingLoginFor: String? = null
    @Volatile var lastHost = ""
    // A file being captured from the page for a blob: or data: download.
    @Volatile var pageFile: PageFile? = null
    // The main-frame destination that was allowed but has not committed yet.
    // An HTTP authentication prompt may be shown for it, and only for it.
    @Volatile var authUrl: String? = null
    var injectedEarly = false
    @Volatile var downloadUrl = ""
    var swipeDownX = 0f
    var swipeDownY = 0f
    var swipeEdge = 0

    fun location(): String = if (!page) HOME_URL else sourceUrl?.let { "view-source:$it" }
        ?: snapshot?.originalUrl ?: pendingUrl ?: view?.url ?: pageUrl

    fun snapshotFor(url: String): PageSnapshot? =
        snapshots.lastOrNull { it.address == url.substringBefore('#') }

    fun retainSnapshot(s: PageSnapshot) {
        snapshots = (snapshots.filter { it.address != s.address } + s).takeLast(4)
    }

    fun retainOnlyCurrentSnapshot() {
        snapshots = listOfNotNull(snapshot)
    }

    fun clearSnapshots() {
        snapshots = emptyList()
    }

    fun beginNavigation(sameDocument: Boolean = false): Long {
        val wasFinished = sameDocument && finishedNavigation == navigation
        savedRequest?.cancel(true)
        savedRequest = null
        openingSavedId = null
        authUrl = null
        navigation++
        if (wasFinished) finishedNavigation = navigation
        return navigation
    }

    fun leaveLocalPage() {
        snapshot = null
    }

    fun cancelCertificateCheck() {
        val handler = pendingCertificate ?: return
        pendingCertificate = null
        handler.cancel()
    }

    fun dismissLogin() {
        val dialog = loginDialog
        loginDialog = null
        savingLoginFor = null
        dialog?.dismiss()
    }

    fun label(): String = if (!page) "Homepage" else title.ifBlank { location().ifBlank { "Tab" } }
}

internal val TEXT_SIZES = intArrayOf(50, 67, 80, 90, 100, 110, 125, 150, 175, 200)

/** WebView that forwards scroll changes to the activity for auto-hide toolbars. */
internal class ZeroWebView(private val owner: MainActivity, val tab: TabState, val noCookies: Boolean) : WebView(owner) {
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        owner.handleWebScroll(this, t, oldt)
    }

    override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        // A keyboard that learns from typed text must not remember what was
        // typed into page forms during Incognito.
        if (tab.incognito && android.os.Build.VERSION.SDK_INT >= 26) {
            outAttrs.imeOptions = outAttrs.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        return connection
    }
}

internal fun MainActivity.isCurrent(w: WebView, navigation: Long): Boolean =
    !isFinishing && !isDestroyed && !exiting && currentWebOrNull() === w && state(w).navigation == navigation

internal fun MainActivity.canPrompt(w: WebView, navigation: Long): Boolean {
    if (!pageVisible || !isCurrent(w, navigation) || pendingPermission != null || upload != null) return false
    val tab = state(w)
    return tab.openingSavedId == null && tab.cancelPrompt == null && tab.loginDialog == null && tab.pendingCertificate == null &&
        tab.dialogs.none { it.isShowing }
}

/** Dialogs opened by browser controls belong to the document visible at the time. */
internal fun MainActivity.showTabDialog(
    w: WebView, dialog: Dialog, keepDuringStartup: Boolean = false, dismissed: (() -> Unit)? = null
): Boolean {
    val tab = liveTab(w) ?: return false
    if (!isCurrent(w, tab.navigation)) return false
    if (tab.incognito) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    dialog.setOnDismissListener {
        tab.dialogs.remove(dialog)
        if (tab.startupDialog === dialog) tab.startupDialog = null
        dismissed?.invoke()
    }
    return try {
        dialog.show()
        tab.dialogs.add(dialog)
        if (keepDuringStartup) tab.startupDialog = dialog
        true
    } catch (_: WindowManager.BadTokenException) {
        dismissed?.invoke()
        false
    }
}

/** Resolve WebView callbacks before the document or its owning tab disappears. */
internal fun MainActivity.cancelPageRequests(
    w: WebView, nextUrl: String? = null, keepStartup: Boolean = nextUrl != null
) {
    val tab = state(w)
    if (translation?.view === w) cancelTranslation()
    tab.cancelCertificateCheck()
    tab.cancelPrompt?.invoke()
    if (pendingIconPick?.owner === w) pendingIconPick = null
    if (tab.dialogs.isNotEmpty()) {
        // The startup choice survives both loading and failure of the home
        // document. Tab switches, disposal and explicit navigation dismiss it.
        val keep = tab.startupDialog.takeIf { keepStartup }
        for (dialog in tab.dialogs.toList()) if (dialog !== keep) {
            tab.dialogs.remove(dialog)
            dialog.dismiss()
        }
    }
    // A submitted form often navigates immediately. Retain its save prompt only
    // for an HTTPS response from the same host and port. Never carry a fill prompt.
    if (tab.loginDialog != null && (tab.savingLoginFor == null || nextUrl == null ||
            siteUri(nextUrl, true) == null || tab.savingLoginFor != PasswordVault.normalizeSite(nextUrl))) {
        tab.dismissLogin()
    }
    cancelSitePermission(w)
    if (uploadOwner === w) cancelUpload()
    // Leaving the page ends any capture of a blob: or data: download from it.
    state(w).pageFile?.let { discardPageFile(w, it) }
}

internal fun MainActivity.needsCookieIsolation(host: String?): Boolean =
    !host.isNullOrBlank() && prefs.prefBool("site_cookies", true) && !SiteConfig.effective(this, host).cookies

internal fun android.content.Context.debuggingAllowed(): Boolean =
    (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
