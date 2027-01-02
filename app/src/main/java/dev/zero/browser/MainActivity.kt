package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.view.*
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.*
import androidx.webkit.ScriptHandler

class MainActivity : Activity() {
    internal val tabs = mutableListOf<TabState>()
    internal var tabAccess = 0L
    internal val scriptHandlers = HashMap<WebView, MutableList<ScriptHandler>>()
    internal lateinit var web: WebView
    internal fun currentWebOrNull(): WebView? = if (::web.isInitialized && liveTab(web) != null) web else null
    internal fun state(w: WebView): TabState = (w as ZeroWebView).tab
    internal fun liveTab(w: WebView): TabState? = (w as? ZeroWebView)?.tab?.takeIf { it.view === w }
    internal val prefs by lazy { zeroPrefs }
    internal val assetLoader by lazy { zeroAssetLoader() }
    internal lateinit var root: LinearLayout
    internal lateinit var header: LinearLayout
    internal lateinit var footer: LinearLayout
    internal lateinit var holder: FrameLayout
    internal var findBar: View? = null
    internal var findOwner: WebView? = null
    internal var pageBgColor: Int? = null
    internal lateinit var toolbar: LinearLayout
    internal lateinit var navbar: LinearLayout
    internal lateinit var address: TextView
    internal lateinit var reload: ImageView
    internal lateinit var lead: ImageView
    internal lateinit var progress: ProgressBar
    internal lateinit var count: TextView
    internal lateinit var tabStrip: LinearLayout
    internal lateinit var tabStripScroll: HorizontalScrollView
    internal var floatingBtn: ImageView? = null
    internal var translateBtn: android.widget.FrameLayout? = null
    internal var translateBadge: ImageView? = null
    internal var translateBtnUrl = ""
    internal var translateBtnEnabled = false
    internal var translation: TranslationJob? = null
    internal var snifferBtn: ImageView? = null
    internal var upload: ValueCallback<Array<Uri>>? = null
    internal var uploadOwner: WebView? = null
    internal var uploadNavigation = -1L
    private var fileRequestCode = 999
    internal var uploadCode = -1
    internal var video: View? = null
    internal var currentWebForVideo: WebView? = null
    internal var videoDone: WebChromeClient.CustomViewCallback? = null
    internal var videoContainer: VideoFrame? = null
    internal var beforeVideoUi = 0
    internal var fullscreen = false
    // Hidden by the auto-hide gesture or the floating button; see syncBars().
    internal var toolbarsHidden = false
    internal var imeVisible = false
    internal var tts: TextToSpeech? = null
    internal var ttsReady = false
    internal var readText: String? = null
    internal var pageVisible = false
        private set
    internal var redirectBar: View? = null
    internal class IconPick(val code: Int, val owner: WebView, val navigation: Long, val target: View, val ready: (Bitmap) -> Unit)
    internal var pendingIconPick: IconPick? = null
    internal var pendingPermission: SitePermission? = null
    internal var permissionCode = 100
    private var historyEpoch = BrowsingData.historyEpoch
    private var scriptVersion = Scripts.version
    // Preference epoch when Settings was opened; see SiteConfig.pageEpoch().
    internal var settingsEpoch = 0L
    private var incomingPending = false

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        pendingPermission?.takeIf { it.code == code }?.finish?.invoke()
    }
    internal var exiting = false
    // Tabs saved by a previous session that this launch did not restore
    // (process-death recreation or an external link). They are merged back
    // on every onStop so this session cannot silently overwrite them.
    internal var pendingSavedTabs: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fileRequestCode = savedInstanceState?.getInt("fileRequestCode", 999) ?: 999
        permissionCode = savedInstanceState?.getInt("permissionCode", 100) ?: 100
        try {
            PrivateBrowsing.initialize()
            PrivateBrowsing.applyCookiePolicy(this)
            WebView.setWebContentsDebuggingEnabled(debuggingAllowed() && prefs.prefBool("webdebug", false))
        } catch (_: RuntimeException) {
            toast("Unable to start Android System WebView")
            finish()
            return
        }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            // Hide the navbar while the keyboard is up.
            if (::footer.isInitialized) {
                imeVisible = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(i)
                    .isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
                syncBars()
            }
            i
        }
        header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        holder = FrameLayout(this)
        toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        lead = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.i_search)
        }
        toolbar.addView(lead, dp(46), dp(48))
        address = label("Homepage", 15f).apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), 0, dp(2), 0)
        }
        toolbar.addView(address, LinearLayout.LayoutParams(0, dp(48), 1f))
        reload = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.i_qr)
        }
        toolbar.addView(reload, dp(46), dp(48))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        navbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun addNav(v: View) {
            navbar.addView(v, LinearLayout.LayoutParams(0, dp(46), 1f))
            attachNavGestures(v)
        }
        addNav(icon(R.drawable.i_back) { goBack() })
        addNav(icon(R.drawable.i_forward) { goForward() })
        addNav(icon(R.drawable.i_home) { goHome() })
        count = label("1", 11f).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, 0)
            background = round(0, 5, true, 0xFF222222.toInt())
        }
        addNav(FrameLayout(this).apply {
            addView(count, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener { showTabs() }
        })
        addNav(icon(R.drawable.i_menu) { showMenu() })
        tabStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabStripScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(tabStrip)
        }
        root.addView(header)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(footer)
        setContentView(root)
        applyToolbarLayout()
        applyChromeColors()
        address.setOnClickListener { if (currentWebOrNull() != null) openSearch() }
        address.setOnLongClickListener {
            // Via: Copy link / Paste / Paste & Go pill without opening search.
            val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            val box = LinearLayout(this).apply {
                background = round(-1, 28); setPadding(dp(10), dp(4), dp(10), dp(4))
            }
            lateinit var dlg: android.app.Dialog
            fun item(text: String, enabled: Boolean, action: () -> Unit) {
                box.addView(label(text, 14f).apply {
                    gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10))
                    if (!enabled) alpha = .35f else setOnClickListener { dlg.dismiss(); action() }
                })
            }
            item("Copy link", currentWebOrNull()?.let { state(it).page } == true) {
                copyText(state(web).location(), "Link copied")
            }
            item("Paste", !clip.isNullOrEmpty()) { openSearch(clip) }
            item("Paste & Go", !clip.isNullOrEmpty()) { clip?.let { open(it) } }
            dlg = android.app.Dialog(this)
            dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            dlg.setContentView(box)
            dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
            dlg.window?.setGravity(Gravity.TOP or Gravity.START)
            dlg.window?.attributes = dlg.window?.attributes?.apply { x = dp(8); y = dp(52) }
            dlg.show()
            true
        }
        lead.setOnClickListener { currentWebOrNull()?.let {
            when {
                !state(it).page -> openSearch()
                progress.visibility == View.VISIBLE -> toggleReader()
                else -> pageInfo()
            }
        } }
        reload.setOnClickListener { currentWebOrNull()?.let { if (state(it).page) reloadPage() else scanQr() } }

        incomingPending = savedInstanceState == null
        val mask = if (savedInstanceState == null) prefs.prefString("exit", "00000") else "00000"
        if ('1' in mask) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        wipe(mask) { ok ->
            if (isDestroyed || isFinishing) return@wipe
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            if (!ok) toast("Some browsing data could not be cleared")
            startBrowsing(savedInstanceState != null)
        }
    }

    private fun openIncoming(i: Intent): Boolean {
        incomingPending = false
        if (i.action != Intent.ACTION_VIEW) return false
        val uri = i.dataString?.let { siteUri(it) } ?: return false
        val tab = newTab(uri.toString(), incognito = false) ?: return true
        tab.returnToCaller = !prefs.prefBool("disable_custom_tabs", false) && try {
            i.hasExtra("android.support.customtabs.extra.SESSION") || i.hasExtra("android.support.customtabs.extra.SESSION_ID")
        } catch (_: RuntimeException) { false }
        return true
    }

    private fun savedTabUrls(): List<String> {
        // The active tab is last. An older session may exceed either limit;
        // never open the tail of a cut-off URL as a separate address.
        val text = sessionPrefs.prefString("tabs", "").takeLast(MAX_TAB_CHARS + 1)
        val separators = charArrayOf('\n', '\r')
        val urls = LinkedHashSet<String>()
        var end = text.length
        while (end > 0 && urls.size < MAX_SAVED_TABS) {
            val start = text.lastIndexOfAny(separators, end - 1) + 1
            if (start == 0 && text.length > MAX_TAB_CHARS) break
            siteUri(text.substring(start, end))?.let { urls.add(it.toString()) }
            end = start - 1
        }
        return urls.toList().asReversed()
    }

    private fun startBrowsing(recreated: Boolean) {
        historyEpoch = BrowsingData.historyEpoch
        val restoreMode = prefs.prefInt("restore", 0).coerceIn(0, 2)
        val saved = if (restoreMode == 0) emptyList() else savedTabUrls()
        if (incomingPending && openIncoming(intent)) {
            pendingSavedTabs = saved
        } else if (saved.isNotEmpty() && (restoreMode == 1 || recreated)) {
            restoreTabs(saved)
        } else {
            newTab()
            if (saved.isNotEmpty() && restoreMode == 2 && currentWebOrNull() != null) {
                pendingSavedTabs = saved
                val owner = web
                val dialog = AlertDialog.Builder(this).setMessage("Restore previous tabs?")
                    .setPositiveButton("Restore") { _, _ ->
                        if (currentWebOrNull() !== owner || pendingSavedTabs !== saved) return@setPositiveButton
                        val current = state(owner)
                        pendingSavedTabs = emptyList()
                        restoreTabs(saved)
                        if (!current.page) closeTabs(listOf(current))
                    }.setNegativeButton("Cancel") { _, _ -> pendingSavedTabs = emptyList() }
                    .setOnCancelListener { pendingSavedTabs = emptyList() }.create()
                showTabDialog(owner, dialog, keepDuringStartup = true)
            }
        }
    }

    internal fun isWebInitialized(): Boolean = ::web.isInitialized

    internal fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    /** Bottom bar shown when page redirection is set to ask first and a page
     *  tries to redirect cross-origin: "Allow page redirection to host?" */
    internal fun showRedirectPrompt(target: WebView, url: String, fromHost: String, toHost: String) {
        val source = liveTab(target) ?: return
        val navigation = source.navigation
        if (!isCurrent(target, navigation)) return
        hideRedirectPrompt()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(0xFF3A3A3A.toInt(), 28)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            elevation = dp(6).toFloat()
        }
        bar.addView(label("›", 20f).apply {
            setTextColor(0xFFCCCCCC.toInt()); setPadding(dp(2), 0, dp(10), 0)
            setOnClickListener {
                val dialog = AlertDialog.Builder(this@MainActivity).setTitle("Page redirection")
                    .setItems(if (source.incognito) arrayOf("Allow once", "Block")
                        else arrayOf("Allow once", "Always allow from $fromHost", "Block")) { _, i ->
                        if (!isCurrent(target, navigation) || redirectBar !== bar) return@setItems
                        hideRedirectPrompt()
                        when (i) {
                            0 -> loadRedirect(target, url, toHost)
                            1 -> if (!source.incognito) {
                                SiteConfig.set(this@MainActivity, fromHost, "redirect", true)
                                loadRedirect(target, url, toHost)
                            }
                        }
                    }.create()
                showTabDialog(target, dialog)
            }
        })
        val destination = siteUri(url) ?: return
        bar.addView(label("Allow page redirection to ${destination.scheme}://${destination.authority}?", 13.5f).apply {
            setTextColor(-1); setPadding(0, 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(label("ALLOW ONCE", 13f).apply {
            setTextColor(0xFF7FA8FF.toInt()); typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(6), dp(4), dp(6))
            setOnClickListener { hideRedirectPrompt(); if (isCurrent(target, navigation)) open(url) }
        })
        val params = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(12))
        }
        holder.addView(bar, params)
        redirectBar = bar
        bar.postDelayed({ if (redirectBar === bar) hideRedirectPrompt() }, 15000)
    }

    internal fun loadRedirect(target: WebView, url: String, toHost: String) {
        if (currentWebOrNull() === target && siteUri(url)?.webHost == toHost) open(url)
    }

    internal fun hideRedirectPrompt() {
        redirectBar?.let { (it.parent as? ViewGroup)?.removeView(it) }
        redirectBar = null
    }

    override fun onStart() {
        super.onStart()
        pageVisible = true
    }

    // The two-argument callback on API 26+ delegates to this API 24 callback.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        val container = videoContainer ?: return
        if (isInPictureInPictureMode) container.chrome?.visibility = View.GONE
        else if (container.locked) container.chrome?.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || !::root.isInitialized) return
        AdBlock.onChanged = {
            currentWebOrNull()?.let { injectPageTools(it, state(it).pageUrl) }
        }
        if (video == null) applyOrientation()
        applyToolbarLayout()
        val active = currentWebOrNull() ?: return
        syncHistoryClear()
        if (scriptVersion != Scripts.version) {
            scriptVersion = Scripts.version
            tabs.forEach { tab -> tab.view?.let { refreshDocumentScripts(it) } }
        }
        active.onResume()
        checkTranslationUpdates(active)
        injectPageTools(active, state(active).pageUrl)
        if (state(active).finishedNavigation == state(active).navigation) maybeOfferPasswordFill(active)
        samplePageBg()
        updateChrome()
    }

    internal fun syncHistoryClear() {
        if (historyEpoch == BrowsingData.historyEpoch) return
        historyEpoch = BrowsingData.historyEpoch
        pendingSavedTabs = emptyList()
        tabs.forEach { tab ->
            tab.history = null
            tab.retainOnlyCurrentSnapshot()
            tab.view?.clearHistory()
        }
        updateSnifferButton()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        incomingPending = true
        if (currentWebOrNull() != null) openIncoming(i)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (currentWebOrNull() != null) parkInactiveTabs(1)
            trimFaviconCache()
            AdBlock.clearCaches()
        }
    }

    // ------------------------------------------------------------------ WebView setup

    internal fun handleWebScroll(v: WebView, y: Int, oldY: Int) {
        if (y != oldY) checkTranslationUpdates(v)
        if (v !== currentWebOrNull() || prefs.prefInt("autohide", 0) != 1 || fullscreen || !state(v).page) return
        if (y > oldY + dp(8) && y > dp(20)) {
            toolbarsHidden = true; syncBars()
        } else if (y < oldY - dp(8) || y <= 0) {
            toolbarsHidden = false; syncBars()
        }
    }

    /** One place decides the bars. Full-screen, the auto-hide gesture, the find
     *  bar and the keyboard each hide them; none may undo what another one did. */
    internal fun syncBars() {
        if (!::header.isInitialized || !::footer.isInitialized) return
        header.visibility = if (fullscreen || toolbarsHidden) View.GONE else View.VISIBLE
        footer.visibility = if (fullscreen || toolbarsHidden || findBar != null || imeVisible) View.GONE else View.VISIBLE
    }

    internal fun applyGlobalSettings() {
        applyOrientation()
        SiteConfig.invalidateCache()
        scriptVersion = Scripts.version
        PrivateBrowsing.applyCookiePolicy(this)
        WebView.setWebContentsDebuggingEnabled(debuggingAllowed() && prefs.prefBool("webdebug", false))
        applyToolbarLayout()
        applyChromeColors()
        val allowSsl = SiteConfig.allowSsl(this)
        for (tab in tabs.toList()) {
            val w = tab.view ?: continue
            if (!allowSsl) {
                tab.cancelCertificateCheck()
                w.clearSslPreferences()
            }
            if (allowSsl || !prefs.prefBool("save_passwords", true)) {
                tab.passToken = null
                tab.dismissLogin()
            }
            val host = if (tab.page) currentHostOf(w).ifEmpty { tab.lastHost } else ""
            if (tab.page && !tab.localPage && needsCookieIsolation(host) != (w as ZeroWebView).noCookies) {
                tab.pendingUrl = tab.savedAddress ?: tab.location().takeIf { siteUri(it) != null } ?: HOME_URL
                tab.history = null
                tab.clearSnapshots()
                val wasCurrent = w === web
                disposeWeb(tab)
                if (wasCurrent && !selectTab(tab)) closeTabs(listOf(tab))
                continue
            }
            applySiteSettings(w, host)
            refreshDocumentScripts(w)
        }
        updateFloatingButton()
        updateSnifferButton()
        updateTabStrip()
    }

    // ------------------------------------------------------------------ Nav gestures / keyboard

    internal var navDownX = 0f
    internal var navDownY = 0f

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (currentWebOrNull() == null) return super.onKeyDown(keyCode, event)
        if (video != null) return super.onKeyDown(keyCode, event)
        if (prefs.prefBool("vol_scroll", false) && state(web).page) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> { web.pageDown(false); return true }
                KeyEvent.KEYCODE_VOLUME_UP -> { web.pageUp(false); return true }
            }
        }
        if (prefs.prefBool("shortcuts", true) && event != null) {
            if (keyCode == KeyEvent.KEYCODE_F5) { performGestureAction("Reload"); return true }
            if (event.isAltPressed) when (keyCode) {
                KeyEvent.KEYCODE_LEFT_BRACKET -> { goBack(); return true }
                KeyEvent.KEYCODE_RIGHT_BRACKET -> { goForward(); return true }
                KeyEvent.KEYCODE_F -> { showMenu(); return true }
            }
            if (!event.isCtrlPressed) return super.onKeyDown(keyCode, event)
            when (keyCode) {
                KeyEvent.KEYCODE_TAB -> {
                    val delta = if (event.isShiftPressed) -1 else 1
                    selectTab(tabs[(tabs.indexOf(state(web)) + delta + tabs.size) % tabs.size])
                    return true
                }
                KeyEvent.KEYCODE_B -> if (event.isShiftPressed) { library("b"); return true }
                KeyEvent.KEYCODE_U -> { viewSource(); return true }
                KeyEvent.KEYCODE_F -> { findInPage(); return true }
                KeyEvent.KEYCODE_R -> { reloadPage(); return true }
                KeyEvent.KEYCODE_T -> { newTab(); return true }
                KeyEvent.KEYCODE_W -> { if (tabs.size > 1) closeTab(web); return true }
                KeyEvent.KEYCODE_L -> { openSearch(); return true }
                KeyEvent.KEYCODE_H -> { library("h"); return true }
                KeyEvent.KEYCODE_D -> { if (state(web).page) addBookmarkDialog(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (currentWebOrNull() == null) return super.onKeyUp(keyCode, event)
        if (video == null && prefs.prefBool("vol_scroll", false) && state(web).page &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) return true
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------------ Lifecycle / results

    internal fun nextFileRequestCode(): Int {
        fileRequestCode = if (fileRequestCode >= 65535) 1000 else fileRequestCode + 1
        return fileRequestCode
    }

    internal fun pickIcon(target: View, ready: (Bitmap) -> Unit) {
        val owner = currentWebOrNull() ?: return
        if (!target.isAttachedToWindow) return
        val code = nextFileRequestCode()
        pendingIconPick = IconPick(code, owner, state(owner).navigation, target, ready)
        if (!pickDocument(code, "image/*")) pendingIconPick = null
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == uploadCode) {
            val callback = upload ?: return
            val owner = uploadOwner
            val value = try {
                if (owner != null && isCurrent(owner, uploadNavigation) && result == RESULT_OK &&
                    owner.url == state(owner).pageUrl && !state(owner).failedNavigation)
                    WebChromeClient.FileChooserParams.parseResult(result, data)
                        ?.take(100)?.filter { hasDocumentGrant(it) }
                        ?.takeIf { it.isNotEmpty() }?.toTypedArray()
                else null
            } catch (_: RuntimeException) { null }
            upload = null
            uploadOwner = null
            uploadNavigation = -1L
            try { callback.onReceiveValue(value) } catch (_: RuntimeException) {}
            return
        }
        val pick = pendingIconPick
        if (pick != null && code == pick.code) {
            pendingIconPick = null
            fun valid() = pick.target.isAttachedToWindow && isCurrent(pick.owner, pick.navigation)
            if (result != RESULT_OK || !valid()) return
            val uri = data?.data
            if (uri == null || !hasDocumentGrant(uri)) { toast("Unsupported image location"); return }
            onIo(work = {
                val bytes = documentInput(uri).use { it.readLimited(IMPORT_LIMIT) }
                checkNotNull(decodeIcon(bytes))
            }, failed = { if (valid()) toast("Unable to load icon") }) { bitmap ->
                if (valid()) pick.ready(bitmap)
            }
            return
        }
        if (currentWebOrNull() == null) return
        when (code) {
            3 -> {
                syncHistoryClear()
                val bg = data?.getStringArrayListExtra("bg") ?: emptyList()
                if (bg.isNotEmpty()) restoreTabs(bg, background = true)
                val url = data?.getStringExtra("url")
                if (url != null) {
                    if (data?.getBooleanExtra("new", false) == true) newTab(url) else {
                        open(url)
                    }
                } else if (!state(web).page) loadHome(web)
                updateChrome()
            }
            4 -> {
                if (result == RESULT_OK) {
                    val openUrl = data?.getStringExtra("open_url")
                    val original = web
                    val cleared = historyEpoch != BrowsingData.historyEpoch
                    syncHistoryClear()
                    applyGlobalSettings()
                    if (openUrl != null && siteUri(openUrl) != null) {
                        val owner = currentWebOrNull() ?: return
                        val navigation = state(owner).navigation
                        val background = data?.getBooleanExtra("background", false) == true
                        AdBlock.afterRebuild {
                            if (isCurrent(owner, navigation)) newTab(openUrl, background = background)
                        }
                    } else if (currentWebOrNull() === original && (!state(original).page ||
                            (!cleared && settingsEpoch != SiteConfig.pageEpoch()))) {
                        // A new page load is needed for settings that the running
                        // document cannot pick up. Changing a toolbar or gesture
                        // setting must not discard a half-filled form.
                        val navigation = state(original).navigation
                        AdBlock.afterRebuild {
                            if (isCurrent(original, navigation)) reloadPage()
                        }
                    }
                }
            }
            6 -> {
                if (result == RESULT_OK) {
                    val text = data?.getStringExtra("text")?.trim().orEmpty()
                    if (text.isNotEmpty()) previewScan(text)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("fileRequestCode", fileRequestCode)
        outState.putInt("permissionCode", permissionCode)
    }

    override fun onStop() {
        pageVisible = false
        super.onStop()
        AdBlock.onChanged = null
        if (currentWebOrNull() == null) return
        if (!isInPictureInPictureMode) web.onPause()
        if (!exiting) persistTabs()
    }

    internal fun persistTabs() {
        if (prefs.prefInt("restore", 0) == 0) {
            sessionPrefs.edit().remove("tabs").apply()
            return
        }
        syncHistoryClear()
        val current = tabs.filter { it.page && !it.incognito && !it.localPage && it.openingSavedId == null &&
            !it.returnToCaller && it.historyEpoch == BrowsingData.historyEpoch }
            .sortedBy { it.view === web }
            .map { it.location() }.filter { siteUri(it) != null }
        var remaining = MAX_TAB_CHARS + 1 // The first URL needs no separator.
        val saved = (pendingSavedTabs + current).asReversed().asSequence().distinct().filter {
            val size = it.length + 1
            if (size > remaining) false else { remaining -= size; true }
        }.take(MAX_SAVED_TABS).toList().asReversed()
        sessionPrefs.edit().putString("tabs", saved.joinToString("\n")).apply()
    }

    override fun onDestroy() {
        try { tts?.stop(); tts?.shutdown() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onDestroy", err) }
        tts = null
        cancelUpload()
        cancelTranslation()
        if (video != null) hideVideo()
        tabs.forEach { disposeWeb(it) }
        tabs.clear()
        PrivateBrowsing.end(includeRegular = true)
        pendingIconPick = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentWebOrNull() == null) { finish(); return }
        when {
            video != null -> hideVideo()
            findBar != null -> hideFindBar()
            fullscreen -> toggleFullscreen()
            state(web).pickerActive -> cancelPicker()
            state(web).snapshot?.closeOnBack == true && tabs.size > 1 -> closeTabs(listOf(state(web)))
            !goBack() -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

}
