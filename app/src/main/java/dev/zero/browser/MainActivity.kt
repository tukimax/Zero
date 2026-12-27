package dev.zero.browser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.http.SslError
import android.os.*
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.*
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale

class MainActivity : Activity() {
    private class TabState(val incognito: Boolean = false) {
        var page = false
        var reader = false
        var readerOriginalUrl: String? = null
        var pickerActive = false
        var insecure = false
        var savedLoading = false
        var lastHost = ""
        var profileSupported = false
        var injectedEarly = false
        var swipeDownX = 0f
        var swipeDownY = 0f
        var swipeEdge = 0
    }

    private inner class ZeroWebView(context: Context) : WebView(context) {
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            handleWebScroll(this, t, oldt)
        }
    }

    private val tabs = mutableListOf<WebView>()
    private val tabStates = HashMap<WebView, TabState>()
    private val scriptHandlers = HashMap<WebView, MutableList<ScriptHandler>>()
    private lateinit var web: WebView
    private val db by lazy { Db(this) }
    private val prefs by lazy { zeroPrefs }
    private val assetLoader by lazy { zeroAssetLoader() }
    private lateinit var root: LinearLayout
    private lateinit var header: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var holder: FrameLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var navbar: LinearLayout
    private lateinit var address: TextView
    private lateinit var reload: ImageView
    private lateinit var lead: ImageView
    private lateinit var progress: ProgressBar
    private lateinit var count: TextView
    private lateinit var tabStrip: LinearLayout
    private lateinit var tabStripScroll: HorizontalScrollView
    private var floatingBtn: ImageView? = null
    private var snifferBtn: ImageView? = null
    private var upload: ValueCallback<Array<Uri>>? = null
    private var video: View? = null
    private var videoDone: WebChromeClient.CustomViewCallback? = null
    private var fullscreen = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var readText: String? = null
    private var pickerBridge: PickerBridge? = null
    private var passDialogShowing = false

    companion object {
        private const val INCOGNITO_PROFILE = "zero_incognito"
        private val TEXT_SIZES = intArrayOf(50, 67, 80, 90, 100, 110, 125, 150, 175, 200)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        AdBlock.init(applicationContext)
        WebView.setWebContentsDebuggingEnabled(prefs.prefBool("webdebug", false))
        CookieManager.getInstance().setAcceptCookie(true)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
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
        addNav(icon(R.drawable.i_forward) { if (web.canGoForward()) web.goForward() })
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
        address.setOnClickListener { openSearch() }
        lead.setOnClickListener { if (state(web).page) pageInfo() else openSearch() }
        reload.setOnClickListener { if (state(web).page) web.reload() else scanQr() }

        val restoreMode = prefs.getInt("restore", 0)
        val saved = prefs.getString("tabs", "")!!.split("\n").filter { it.isNotBlank() }
        if (state == null) wipe((prefs.getString("exit", "0000") ?: "0000").padEnd(5, '0'))
        val startUrl = intent?.dataString
        if (startUrl != null) {
            newTab(startUrl)
        } else if (state == null && saved.isNotEmpty() && restoreMode == 1) {
            saved.forEach { newTab(it) }
        } else {
            newTab()
            if (state == null && saved.isNotEmpty() && restoreMode == 2) {
                AlertDialog.Builder(this).setMessage("Restore previous tabs?")
                    .setPositiveButton("Restore") { _, _ ->
                        val current = web
                        saved.forEach { newTab(it) }
                        if (!state(current).page) closeTab(current)
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun currentHostOf(w: WebView): String {
        val u = try { w.url ?: "" } catch (_: Exception) { "" }
        return try { Uri.parse(u).host ?: "" } catch (_: Exception) { "" }
    }

    private fun state(w: WebView): TabState = tabStates.getOrPut(w) { TabState() }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun applyToolbarLayout() {
        header.removeAllViews()
        footer.removeAllViews()
        val mode = prefs.getInt("toolbar_mode", 0)
        val showTabBar = prefs.prefBool("tabbar", false)
        when (mode) {
            1 -> {
                header.addView(toolbar)
                header.addView(progress, -1, dp(2))
                if (showTabBar) header.addView(tabStripScroll, -1, dp(32))
                header.addView(navbar)
            }
            2 -> {
                if (showTabBar) footer.addView(tabStripScroll, -1, dp(32))
                footer.addView(toolbar)
                footer.addView(progress, -1, dp(2))
                footer.addView(navbar)
            }
            else -> {
                header.addView(toolbar)
                header.addView(progress, -1, dp(2))
                if (showTabBar) header.addView(tabStripScroll, -1, dp(32))
                footer.addView(navbar)
            }
        }
        header.visibility = if (fullscreen) View.GONE else View.VISIBLE
        footer.visibility = if (fullscreen) View.GONE else View.VISIBLE
    }

    private fun applyChromeColors() {
        val mode = prefs.getInt("uicolor", 0)
        val dark = when (mode) {
            2 -> true
            1 -> false
            else -> prefs.prefBool("night_filter", false) || prefs.prefBool("force_dark", false)
        }
        val bg = if (dark) 0xFF1B1B1B.toInt() else Color.WHITE
        val fg = if (dark) Color.WHITE else TEXT
        root.setBackgroundColor(bg)
        header.setBackgroundColor(bg)
        footer.setBackgroundColor(bg)
        toolbar.setBackgroundColor(bg)
        navbar.setBackgroundColor(bg)
        address.setTextColor(fg)
        count.setTextColor(fg)
        val tint = ColorStateList.valueOf(fg)
        listOf(lead, reload).forEach { it.imageTintList = tint }
        for (i in 0 until navbar.childCount) tintIcons(navbar.getChildAt(i), tint)
        for (i in 0 until tabStrip.childCount) (tabStrip.getChildAt(i) as? TextView)?.setTextColor(if (i == tabs.indexOf(web)) ACCENT else fg)
    }

    private fun tintIcons(v: View, tint: ColorStateList) {
        if (v is ImageView) { v.imageTintList = tint; return }
        if (v is ViewGroup) for (i in 0 until v.childCount) tintIcons(v.getChildAt(i), tint)
    }

    private fun applyOrientation() {
        try {
            requestedOrientation = intArrayOf(-1, 10, 1, 0)[prefs.getInt("orientation", 0).coerceIn(0, 3)]
        } catch (_: Exception) { }
    }

    override fun onResume() {
        super.onResume()
        applyOrientation()
        applyChromeColors()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        i.dataString?.let { newTab(it) }
    }

    // ------------------------------------------------------------------ WebView setup

    private fun createWeb(incognito: Boolean = false): WebView {
        val w = ZeroWebView(this)
        val st = TabState(incognito)
        tabStates[w] = st
        if (incognito) {
            try {
                ProfileStore.getInstance().getOrCreateProfile(INCOGNITO_PROFILE)
                WebViewCompat.setProfile(w, INCOGNITO_PROFILE)
                st.profileSupported = true
            } catch (_: Throwable) { st.profileSupported = false }
        }
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
            mixedContentMode = if (SiteConfig.allowSsl(this@MainActivity)) WebSettings.MIXED_CONTENT_ALWAYS_ALLOW else WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        if (incognito && !st.profileSupported) {
            w.settings.domStorageEnabled = false
            w.settings.databaseEnabled = false
        }
        try { CookieManager.getInstance().setAcceptThirdPartyCookies(w, !incognito) } catch (_: Exception) { }
        w.setBackgroundColor(Color.WHITE)
        w.addJavascriptInterface(HomeBridge(w), "ZeroHome")
        val pb = PickerBridge(w)
        pickerBridge = pb
        w.addJavascriptInterface(pb, "ZeroPicker")
        w.addJavascriptInterface(PassBridge(w), "ZeroPass")

        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (url.startsWith("https://appassets.androidplatform.net/")) {
                    return try { assetLoader.shouldInterceptRequest(request.url) } catch (_: Exception) { null }
                }
                if (!url.startsWith("http://") && !url.startsWith("https://")) return null
                val reqHost = try { request.url.host ?: "" } catch (_: Exception) { "" }
                val headers: Map<String, String> = try { request.requestHeaders ?: emptyMap() } catch (_: Exception) { emptyMap() }
                val referer = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: ""
                val stt = state(view)
                val pageUrl = if (request.isForMainFrame) url else referer.ifEmpty { try { view.url ?: "" } catch (_: Exception) { "" } }
                val pageHost = if (request.isForMainFrame) reqHost else (try { if (pageUrl.isNotEmpty()) Uri.parse(pageUrl).host ?: "" else "" } catch (_: Exception) { "" }).ifEmpty { stt.lastHost }
                val type = AdBlock.classifyType(url, headers, request.isForMainFrame)
                var blocked = false
                try {
                    if (prefs.prefBool("adblock", true) && pageHost.isNotEmpty() && SiteConfig.effective(this@MainActivity, pageHost).adblock) {
                        blocked = AdBlock.isBlocked(url, reqHost, pageUrl, pageHost, type)
                    }
                } catch (_: Exception) { }
                try {
                    NetLog.add(NetEntry(System.currentTimeMillis(), url, if (request.isForMainFrame) "GET" else "GET", type.name.lowercase(), blocked, pageHost))
                    val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value?.lowercase() ?: ""
                    if (Sniffer.mediaMime(url, accept)) {
                        if (Sniffer.add(url, if (accept.length < 60) accept else "", pageHost)) {
                            runOnUiThread { updateSnifferButton() }
                        }
                    }
                } catch (_: Exception) { }
                if (blocked) {
                    AdBlock.noteBlocked()
                    if (request.isForMainFrame) {
                        val html = AdBlock.blockedPageHtml(url)
                        return WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), html.byteInputStream())
                    }
                    return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArray(0).inputStream())
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                val stt = state(view)
                stt.injectedEarly = false
                if (url == HOME_URL) {
                    stt.page = false; stt.reader = false; stt.readerOriginalUrl = null
                    stt.lastHost = ""; stt.savedLoading = false
                    if (view === web) updateChrome()
                    return
                }
                if (url.startsWith("http")) {
                    try { stt.lastHost = Uri.parse(url).host ?: stt.lastHost } catch (_: Exception) { }
                }
                if (view === web) {
                    updateChrome(url)
                    progress.visibility = if (stt.page) View.VISIBLE else View.INVISIBLE
                }
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    val js = buildDocumentJs()
                    if (js.isNotEmpty()) view.evaluateJavascript(js, null)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                val stt = state(view)
                if (url == HOME_URL && !stt.page) {
                    try { view.clearHistory() } catch (_: Exception) { }
                    if (view === web) updateChrome()
                    return
                }
                if (stt.page && !stt.incognito && !stt.reader && !stt.savedLoading && url.startsWith("http")) {
                    try { db.add("h", view.title ?: url, url) } catch (_: Exception) { }
                }
                if (stt.page) {
                    applySiteSettings(view, stt.lastHost)
                    if (!stt.injectedEarly) {
                        stt.injectedEarly = true
                        injectPageTools(view, url)
                    }
                    if (!stt.reader && !stt.savedLoading) maybeOfferPasswordFill(view)
                }
                updateSnifferButton()
                if (view === web) {
                    progress.visibility = View.INVISIBLE
                    updateChrome(url)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (view === web) updateChrome(url)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https") {
                    if (uri.host == "appassets.androidplatform.net") return true
                    val stt = state(view)
                    val host = uri.host ?: ""
                    val previousHost = stt.lastHost
                    if (stt.reader) { stt.reader = false; stt.readerOriginalUrl = null }
                    if (!stt.page) {
                        stt.page = true
                        stt.reader = false
                        stt.readerOriginalUrl = null
                        stt.lastHost = host
                        stt.savedLoading = false
                        applySiteSettings(view, host)
                        updateChrome(uri.toString())
                    } else if (host != previousHost) {
                        val sc = SiteConfig.effective(this@MainActivity, previousHost.ifEmpty { host })
                        if (!sc.redirect && !request.hasGesture() && previousHost.isNotEmpty()) return true
                        stt.lastHost = host
                        stt.savedLoading = false
                        applySiteSettings(view, host)
                    } else if (stt.savedLoading) {
                        stt.savedLoading = false
                    }
                    return false
                }
                if (scheme == "about" || scheme == "javascript" || scheme == "data" || scheme == "blob") return false
                if (scheme == "intent") return true
                handleExternalScheme(view, uri, request.hasGesture())
                return true
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError?) {
                if (prefs.prefBool("allowssl", false)) {
                    state(view).insecure = true
                    handler.proceed()
                    toast("Insecure connection")
                    if (view === web) updateChrome()
                } else {
                    handler.cancel()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Certificate error")
                        .setMessage("This connection is not secure. The site's certificate is not trusted.")
                        .setPositiveButton("Back to safety", null)
                        .setNegativeButton("Site settings") { _, _ -> screen("Site configuration") }
                        .show()
                }
            }

        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (view === web && state(view).page) updateChrome()
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                val stt = state(view)
                if (view === web) {
                    progress.progress = newProgress
                    progress.visibility = if (stt.page && newProgress < 100) View.VISIBLE else View.INVISIBLE
                }
                if (stt.page && newProgress >= 25 && !stt.injectedEarly) {
                    stt.injectedEarly = true
                    injectPageTools(view, view.url ?: "")
                }
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val host = state(view).lastHost
                if (!SiteConfig.effective(this@MainActivity, host).popups) {
                    toast("Pop-up blocked")
                    return false
                }
                try {
                    val transport = resultMsg.obj as WebView.WebViewTransport
                    val temp = WebView(this@MainActivity)
                    temp.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(t: WebView, req: WebResourceRequest): Boolean {
                            val u = req.url.toString()
                            if (u.startsWith("http://") || u.startsWith("https://")) newTab(u)
                            try { t.destroy() } catch (_: Exception) { }
                            return true
                        }
                    }
                    transport.webView = temp
                    resultMsg.sendToTarget()
                    return true
                } catch (_: Exception) { return false }
            }

            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                upload?.onReceiveValue(null); upload = cb
                return try { startActivityForResult(p.createIntent(), 1); true } catch (_: Exception) { upload = null; false }
            }

            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (video != null) { cb.onCustomViewHidden(); return }
                video = view; videoDone = cb
                view.setBackgroundColor(Color.BLACK)
                (window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(-1, -1))
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }

            override fun onHideCustomView() = hideVideo()

            override fun onPermissionRequest(request: PermissionRequest) {
                try {
                    val origin = request.origin?.toString() ?: ""
                    val host = try { Uri.parse(origin).host ?: state(web).lastHost } catch (_: Exception) { state(web).lastHost }
                    val sc = SiteConfig.effective(this@MainActivity, host)
                    val wantsVideo = request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    var allow = true
                    var ask = false
                    if (wantsVideo) when (sc.camera) { "Allow" -> {}; "Block" -> allow = false; else -> ask = true }
                    if (wantsAudio) when (sc.microphone) { "Allow" -> {}; "Block" -> allow = false; else -> ask = true }
                    if (!allow) { request.deny(); return }
                    if (!ask) { request.grant(request.resources); return }
                    val perms = (if (wantsVideo) "camera" else "") + (if (wantsVideo && wantsAudio) " and " else "") + (if (wantsAudio) "microphone" else "")
                    AlertDialog.Builder(this@MainActivity).setTitle("Permission request")
                        .setMessage("Allow $host to use your $perms?")
                        .setPositiveButton("Allow") { _, _ -> try { request.grant(request.resources) } catch (_: Exception) { } }
                        .setNegativeButton("Block") { _, _ -> try { request.deny() } catch (_: Exception) { } }
                        .setOnCancelListener { try { request.deny() } catch (_: Exception) { } }
                        .show()
                } catch (_: Exception) {
                    try { request.deny() } catch (_: Exception) { }
                }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                if (origin == null || callback == null) return
                val host = try { Uri.parse(origin).host ?: "" } catch (_: Exception) { "" }
                val setting = SiteConfig.effective(this@MainActivity, host).location
                when (setting) {
                    "Allow" -> callback.invoke(origin, true, false)
                    "Ask first" -> AlertDialog.Builder(this@MainActivity).setTitle("Location request")
                        .setMessage("Allow $host to access your location?")
                        .setPositiveButton("Allow") { _, _ -> callback.invoke(origin, true, false) }
                        .setNegativeButton("Block") { _, _ -> callback.invoke(origin, false, false) }
                        .setOnCancelListener { callback.invoke(origin, false, false) }
                        .show()
                    else -> callback.invoke(origin, false, false)
                }
            }

            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
                if (message == null || result == null) return false
                AlertDialog.Builder(this@MainActivity).setMessage(message).setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }

            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
                if (message == null || result == null) return false
                AlertDialog.Builder(this@MainActivity).setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }

            override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                if (result == null) return false
                val input = EditText(this@MainActivity).apply { setText(defaultValue ?: "") }
                AlertDialog.Builder(this@MainActivity).setMessage(message ?: "").setView(input)
                    .setPositiveButton("OK") { _, _ -> result.confirm(input.text.toString()) }
                    .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }
        }
        w.setOnLongClickListener { longPress(w) }
        w.setDownloadListener { url, agent, disposition, mime, _ ->
            download(url, agent, disposition, mime, try { w.url } catch (_: Exception) { null })
        }
        w.setOnTouchListener(edgeSwipeListener(w))
        // setup scripts
        refreshDocumentScripts(w)
        return w
    }

    private fun handleWebScroll(v: WebView, y: Int, oldY: Int) {
        if (prefs.getInt("autohide", 0) != 1 || fullscreen || v !== web || !state(v).page) return
        if (y > oldY + dp(8) && y > dp(20)) {
            header.visibility = View.GONE
            footer.visibility = View.GONE
        } else if (y < oldY - dp(8) || y <= 0) {
            header.visibility = View.VISIBLE
            footer.visibility = View.VISIBLE
        }
    }

    private fun edgeSwipeListener(w: WebView): View.OnTouchListener {
        return object : View.OnTouchListener {
            override fun onTouch(v: View?, e: MotionEvent?): Boolean {
                if (e == null || !prefs.prefBool("gesture_bf", true)) return false
                val st = state(w)
                var consume = false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        st.swipeDownX = e.rawX
                        st.swipeDownY = e.rawY
                        st.swipeEdge = if (e.rawX < dp(30)) 1 else if (e.rawX > w.width - dp(30)) 2 else 0
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (st.swipeEdge != 0) {
                            val dx = Math.abs(e.rawX - st.swipeDownX)
                            val dy = Math.abs(e.rawY - st.swipeDownY)
                            if (dx > dp(30) && dx > dy * 1.5) consume = true
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (st.swipeEdge != 0) {
                            val dx = e.rawX - st.swipeDownX
                            val dy = Math.abs(e.rawY - st.swipeDownY)
                            st.swipeEdge = 0
                            if (Math.abs(dx) > dp(70) && dy < dp(80)) {
                                if (dx > 0) goBack() else if (w.canGoForward()) w.goForward()
                                consume = true
                            }
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> st.swipeEdge = 0
                }
                return consume
            }
        }
    }

    private fun loadUrlWithHeaders(w: WebView, url: String) {
        val headers = HashMap<String, String>()
        if (prefs.prefBool("dnt", true)) headers["DNT"] = "1"
        if (prefs.prefBool("gpc", false)) headers["Sec-GPC"] = "1"
        if (headers.isEmpty()) w.loadUrl(url) else w.loadUrl(url, headers)
    }

    private fun buildDocumentJs(): String {
        val sb = StringBuilder()
        if (prefs.prefBool("dnt", true)) {
            sb.append("try{Object.defineProperty(navigator,'doNotTrack',{value:'1',configurable:true});Object.defineProperty(window,'doNotTrack',{value:'1',configurable:true});}catch(e){}\n")
        }
        if (prefs.prefBool("gpc", false)) {
            sb.append("try{Object.defineProperty(navigator,'globalPrivacyControl',{value:true,configurable:true});}catch(e){}\n")
        }
        if (prefs.prefBool("webrtc_off", false)) {
            sb.append("try{var __zb=function(){throw new Error('WebRTC disabled')};window.RTCPeerConnection=__zb;window.webkitRTCPeerConnection=__zb;window.RTCDataChannel=undefined;}catch(e){}\n")
        }
        if (prefs.prefBool("forcezoom", false)) {
            sb.append("try{document.addEventListener('DOMContentLoaded',function(){try{var m=document.querySelector('meta[name=viewport]');if(m){var c=m.getAttribute('content')||'';c=c.replace(/user-scalable\\s*=\\s*no/gi,'user-scalable=yes').replace(/maximum-scale\\s*=\\s*[0-9.]+/gi,'maximum-scale=5');m.setAttribute('content',c)}}catch(e){}});}catch(e){}\n")
        }
        val defaults = SiteConfig.defaults(this)
        val defaultNoCookies = !defaults.cookies
        val noCookieHosts = SiteConfig.hosts(this).filter { !SiteConfig.effective(this, it).cookies }
        val allowCookieHosts = if (defaultNoCookies) SiteConfig.hosts(this).filter { SiteConfig.effective(this, it).cookies } else emptyList()
        if (noCookieHosts.isNotEmpty() || defaultNoCookies) {
            val blockedArr = noCookieHosts.joinToString(",") { JSONObject.quote(it) }
            val allowedArr = allowCookieHosts.joinToString(",") { JSONObject.quote(it) }
            sb.append("(function(){try{var hs=[").append(blockedArr).append("];var allow=[").append(allowedArr)
                .append("];var def=").append(if (defaultNoCookies) "true" else "false")
                .append(";var h=location.hostname.toLowerCase();function m(p){return h===p||h.endsWith('.'+p)}var bad=hs.some(m)||(def&&!allow.some(m));if(bad){Object.defineProperty(document,'cookie',{configurable:true,get:function(){return ''},set:function(){}});}}catch(e){}})();\n")
        }
        if (prefs.prefBool("expand_content", true)) {
            sb.append("try{window.addEventListener('DOMContentLoaded',function(){setTimeout(function(){try{var els=document.querySelectorAll('article,main,section,[class*=content],[class*=article],[class*=post]');for(var i=0;i<els.length;i++){var e=els[i];var cs=getComputedStyle(e);if(((cs.maxHeight&&cs.maxHeight!=='none')||cs.overflow==='hidden')&&((e.innerText||'').length>300)){e.style.maxHeight='none';e.style.overflow='visible';}}}catch(e){}},900)});}catch(e){}\n")
        }
        val fontCss = fontCss()
        if (fontCss.isNotEmpty()) {
            sb.append("try{window.addEventListener('DOMContentLoaded',function(){try{var s=document.createElement('style');s.id='zero-font';s.textContent=")
                .append(JSONObject.quote(fontCss)).append(";document.documentElement.appendChild(s)}catch(e){}});}catch(e){}\n")
        }
        for (s in Scripts.load(this)) {
            if (s.enabled && s.code.isNotBlank()) sb.append(Scripts.wrapped(s)).append("\n")
        }
        return sb.toString()
    }

    private fun fontCss(): String {
        val font = prefs.getString("font", "") ?: ""
        if (font.isEmpty()) return ""
        val family: String
        var face = ""
        when {
            font == "serif" -> family = "serif"
            font == "sans" -> family = "sans-serif"
            font == "mono" -> family = "monospace"
            font.startsWith("custom:") -> {
                val path = font.removePrefix("custom:")
                val file = File(userFilesDir(), path)
                if (!file.exists()) return ""
                val ext = file.extension.lowercase()
                val fmt = if (ext == "otf") "opentype" else "truetype"
                face = "@font-face{font-family:'ZeroCustom';src:url('${HOME_URL}user/${URLEncoder.encode(path, "UTF-8")}?v=${file.lastModified()}') format('$fmt');font-display:swap;}"
                family = "'ZeroCustom'"
            }
            else -> return ""
        }
        return face + "body,body p,body div,body span,body a,body li,body h1,body h2,body h3,body h4,body h5,body h6,body blockquote,body td,body th,body article,body section{font-family:$family !important;}"
    }

    private fun refreshDocumentScripts(w: WebView) {
        scriptHandlers[w]?.forEach { try { it.remove() } catch (_: Exception) { } }
        scriptHandlers[w]?.clear()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val js = buildDocumentJs()
        if (js.isEmpty()) return
        try {
            val h = WebViewCompat.addDocumentStartJavaScript(w, js, setOf("*"))
            scriptHandlers.getOrPut(w) { mutableListOf() }.add(h)
        } catch (_: Throwable) { }
    }

    private fun applySiteSettings(w: WebView, host: String?) {
        val st = state(w)
        val sc = SiteConfig.effective(this, host?.ifEmpty { null })
        val s = w.settings
        s.javaScriptEnabled = sc.js
        if (st.incognito && !st.profileSupported) {
            s.domStorageEnabled = false
            s.databaseEnabled = false
        } else {
            s.domStorageEnabled = true
            s.databaseEnabled = true
        }
        s.blockNetworkImage = !sc.images
        s.textZoom = sc.textZoom.coerceIn(50, 200)
        s.userAgentString = SiteConfig.userAgentString(this, host?.ifEmpty { null })
        s.mixedContentMode = if (SiteConfig.allowSsl(this)) WebSettings.MIXED_CONTENT_ALWAYS_ALLOW else WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportZoom(true)
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        val forceDark = prefs.prefBool("force_dark", false)
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, forceDark)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                WebSettingsCompat.setForceDark(s, if (forceDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF)
            } else if (Build.VERSION.SDK_INT >= 29) {
                @Suppress("DEPRECATION")
                s.forceDark = if (forceDark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
            }
        } catch (_: Throwable) { }
    }

    private fun applyGlobalSettings() {
        applyOrientation()
        WebView.setWebContentsDebuggingEnabled(prefs.prefBool("webdebug", false))
        applyToolbarLayout()
        applyChromeColors()
        for (w in tabs) {
            applySiteSettings(w, currentHostOf(w).ifEmpty { state(w).lastHost })
            refreshDocumentScripts(w)
        }
        updateFloatingButton()
        updateSnifferButton()
        updateTabStrip()
    }

    private fun applyDarkModeCss(js: StringBuilder, night: Boolean) {
        val css = "html{filter:invert(92%) hue-rotate(180deg)}img,video,picture,canvas,svg{filter:invert(100%) hue-rotate(180deg)}"
        js.append("try{var s=document.getElementById('zero-night');if(").append(if (night) "true" else "false").append("){if(!s){s=document.createElement('style');s.id='zero-night';(document.head||document.documentElement).appendChild(s)}s.textContent=")
            .append(JSONObject.quote(css)).append("}else if(s){s.remove()}}catch(e){}\n")
    }

    private fun injectPageTools(w: WebView, url: String) {
        val st = state(w)
        if (!st.page) return
        val host = try { Uri.parse(url).host ?: "" } catch (_: Exception) { "" }.ifEmpty { st.lastHost }
        val js = StringBuilder()
        applyDarkModeCss(js, prefs.prefBool("night_filter", false))
        val adEnabled = prefs.prefBool("adblock", true) && host.isNotEmpty() &&
            SiteConfig.effective(this, host).adblock && !AdBlock.isPageWhitelisted(url, host)
        if (adEnabled) {
            val (css, scriptletJs) = try { AdBlock.cosmetic(url, host) } catch (_: Exception) { "" to "" }
            if (css.isNotEmpty()) {
                js.append("try{var s=document.getElementById('zero-ab');if(!s){s=document.createElement('style');s.id='zero-ab';(document.head||document.documentElement).appendChild(s)}s.textContent=")
                    .append(JSONObject.quote(css)).append("}catch(e){}\n")
            }
            if (scriptletJs.isNotEmpty()) {
                js.append("try{if(!window.__zeroAdScripts){window.__zeroAdScripts=1;").append(scriptletJs).append("}}catch(e){}\n")
            }
        }
        val fontCss = fontCss()
        if (fontCss.isNotEmpty()) {
            js.append("try{var s=document.getElementById('zero-font');if(!s){s=document.createElement('style');s.id='zero-font';(document.head||document.documentElement).appendChild(s)}s.textContent=")
                .append(JSONObject.quote(fontCss)).append("}catch(e){}\n")
        }
        if (prefs.prefBool("save_passwords", true) && !st.incognito && !SiteConfig.allowSsl(this) && host.isNotEmpty()) {
            js.append("try{if(window.top===window&&!window.__zeroPassHook){window.__zeroPassHook=1;document.addEventListener('submit',function(e){try{var f=e.target;if(!f||!f.querySelector)return;var p=f.querySelector('input[type=password]');if(!p||!p.value)return;var u=f.querySelector('input[type=email],input[type=text],input[name*=user i],input[autocomplete=username]');if(window.ZeroPass)window.ZeroPass.found(location.hostname||'',(u&&u.value)||'',p.value);}catch(x){}},true);}}catch(e){}\n")
        }
        if (js.isNotEmpty()) {
            try { w.evaluateJavascript("(function(){\n$js\n})();", null) } catch (_: Exception) { }
        }
    }

    private fun hideVideo() {
        video?.let { (it.parent as? ViewGroup)?.removeView(it) }
        video = null
        videoDone?.onCustomViewHidden()
        videoDone = null
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (fullscreen) {
            header.visibility = View.GONE
            footer.visibility = View.GONE
        } else if (prefs.getInt("autohide", 0) != 1) {
            header.visibility = View.VISIBLE
            footer.visibility = View.VISIBLE
        }
    }

    // ------------------------------------------------------------------ Bridges

    private inner class HomeBridge(private val w: WebView) {
        @JavascriptInterface
        fun search() {
            runOnUiThread { if (w === web && !state(w).page) openSearch() }
        }
    }

    private inner class PickerBridge(private val w: WebView) {
        @JavascriptInterface
        fun save(selector: String?) {
            runOnUiThread { handlePickerSave(w, selector ?: "") }
        }

        @JavascriptInterface
        fun cancel() {
            runOnUiThread { state(w).pickerActive = false }
        }
    }

    private inner class PassBridge(private val w: WebView) {
        @JavascriptInterface
        fun found(hostArg: String?, user: String?, pass: String?) {
            runOnUiThread { handlePasswordFound(w, hostArg ?: "", user ?: "", pass ?: "") }
        }
    }

    private fun handlePasswordFound(w: WebView, hostArg: String, user: String, pass: String) {
        if (w !== web || !state(w).page || state(w).incognito || passDialogShowing) return
        if (!prefs.prefBool("save_passwords", true) || SiteConfig.allowSsl(this)) return
        val host = hostArg.lowercase().ifEmpty { currentHostOf(w) }
        if (host.isEmpty() || PasswordVault.isNeverSave(this, host)) return
        passDialogShowing = true
        fun done() { passDialogShowing = false }
        AlertDialog.Builder(this).setTitle("Save password?")
            .setMessage("Save the password for $host?\nUsername: ${user.ifEmpty { "(none)" }}")
            .setPositiveButton("Save") { _, _ ->
                PasswordVault.add(this, host, user, pass)
                toast("Password saved")
                done()
            }
            .setNeutralButton("Never for this site") { _, _ ->
                val l = PasswordVault.neverSave(this); if (host !in l) l.add(host); PasswordVault.setNeverSave(this, l)
                done()
            }
            .setNegativeButton("Not now") { _, _ -> done() }
            .setOnCancelListener { done() }
            .show()
    }

    private fun maybeOfferPasswordFill(w: WebView) {
        if (w !== web || !prefs.prefBool("save_passwords", true) || state(w).incognito || SiteConfig.allowSsl(this)) return
        val host = currentHostOf(w)
        if (host.isEmpty() || PasswordVault.isNeverSave(this, host)) return
        if (prefs.getBoolean("pass_fill_prompted_$host", false)) return
        val creds = PasswordVault.forHost(this, host)
        if (creds.isEmpty()) return
        if (w.url?.startsWith("https://") != true) return
        w.evaluateJavascript("(function(){try{return document.querySelectorAll('input[type=password]').length>0}catch(e){return false}})()") { res ->
            if (res == "true" && w === web && state(w).page) {
                prefs.edit().putBoolean("pass_fill_prompted_$host", true).apply()
                val cred = creds.first()
                AlertDialog.Builder(this).setTitle("Fill password?")
                    .setMessage("Use saved login for ${cred.site} (${cred.username})?")
                    .setPositiveButton("Fill") { _, _ ->
                        val js = "(function(){try{var p=document.querySelector('input[type=password]');var u=document.querySelector('input[type=email],input[type=text],input[name*=user i],input[autocomplete=username]');if(u)u.value=${JSONObject.quote(cred.username)};if(p)p.value=${JSONObject.quote(cred.password)};if(u)u.dispatchEvent(new Event('input',{bubbles:true}));if(p)p.dispatchEvent(new Event('input',{bubbles:true}));}catch(e){}})()"
                        w.evaluateJavascript(js, null)
                    }.setNegativeButton("Not now", null).show()
            }
        }
    }

    private fun handlePickerSave(w: WebView, selector: String) {
        val st = state(w)
        if (!st.pickerActive) return
        st.pickerActive = false
        val clean = selector.trim().replace("\n", " ").replace("\r", " ")
        if (clean.isEmpty()) return
        val host = currentHostOf(w)
        if (host.isEmpty()) { toast("Cannot determine site"); return }
        val rule = "$host##$clean"
        AdBlock.appendCustomRule(this, rule) {
            toast("Ad rule saved")
            if (st.page) w.reload()
        }
    }

    // ------------------------------------------------------------------ Tabs / homepage

    private fun newTab(url: String? = null, incognito: Boolean = false) {
        val w = createWeb(incognito)
        tabs.add(w)
        web = w
        render()
        if (url != null) open(url)
        else {
            val homeUrl = prefs.getString("home", "") ?: ""
            if (homeUrl.isNotEmpty()) open(homeUrl) else loadHome(w)
        }
    }

    private fun loadHome(w: WebView) {
        val st = state(w)
        st.page = false; st.reader = false; st.readerOriginalUrl = null
        st.insecure = false; st.savedLoading = false; st.lastHost = ""; st.pickerActive = false
        applySiteSettings(w, "")
        try {
            w.stopLoading()
            w.loadDataWithBaseURL(HOME_URL, HomePage.buildHtml(this, true), "text/html", "utf-8", null)
        } catch (_: Exception) { }
        if (w === web) updateChrome()
    }

    private fun showHome(w: WebView = web) {
        loadHome(w)
    }

    private fun goHome() {
        val custom = prefs.getString("home", "") ?: ""
        if (custom.isNotEmpty()) open(custom) else {
            loadHome(web)
            updateChrome()
        }
    }

    private fun render() {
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

    private fun currentHost(): String = if (state(web).page) currentHostOf(web) else ""

    private fun updateChrome(url: String? = null) {
        if (!::web.isInitialized) return
        val st = state(web)
        count.text = tabs.size.toString()
        if (!st.page) {
            address.text = "Homepage"
            lead.setImageResource(R.drawable.i_search)
            reload.setImageResource(R.drawable.i_qr)
            progress.visibility = View.INVISIBLE
        } else {
            val u = url ?: try { web.url ?: "" } catch (_: Exception) { "" }
            val title = try { web.title ?: "" } catch (_: Exception) { "" }
            val text = when {
                st.reader -> title.ifEmpty { u }
                prefs.getInt("urlcontent", 0) == 1 -> u
                else -> title.ifEmpty { u }
            }
            address.text = text
            lead.setImageResource(when {
                st.insecure || u.startsWith("http://") -> R.drawable.i_info
                u.startsWith("https://") -> R.drawable.i_shield
                else -> R.drawable.i_info
            })
            reload.setImageResource(R.drawable.i_reload)
        }
        applyChromeColors()
        updateTabStrip()
    }

    private fun updateTabStrip() {
        tabStrip.removeAllViews()
        if (!prefs.prefBool("tabbar", false)) return
        tabs.forEach { w ->
            val st = state(w)
            val title = if (!st.page) (if (st.incognito) "Homepage • Incognito" else "Homepage")
            else (try { w.title } catch (_: Exception) { null } ?: try { w.url } catch (_: Exception) { null } ?: "Tab")
            val tv = label(title, 11f).apply {
                setSingleLine(); ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(10), 0, dp(10), 0)
                gravity = Gravity.CENTER
                setTextColor(if (w === web) ACCENT else 0xFF666666.toInt())
                background = round(if (w === web) 0xFFE8EEFF.toInt() else 0xFFF4F4F4.toInt(), 14)
                setOnClickListener { web = w; render(); if (state(w).page) applySiteSettings(w, currentHostOf(w)) }
            }
            tabStrip.addView(tv, LinearLayout.LayoutParams(-2, dp(26)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
    }

    private fun updateFloatingButton() {
        val show = prefs.prefBool("floating", false) && !fullscreen
        if (!show) {
            floatingBtn?.let { (it.parent as? ViewGroup)?.removeView(it) }
            return
        }
        var b = floatingBtn
        if (b == null) {
            b = ImageView(this).apply {
                setImageResource(R.drawable.i_menu)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
                elevation = dp(4).toFloat()
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener { performFloatingAction() }
            }
            floatingBtn = b
        }
        if (b.parent == null) {
            val lp = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(dp(14), dp(14), dp(14), dp(14))
            }
            holder.addView(b, lp)
        }
        b.bringToFront()
    }

    private fun performFloatingAction() {
        when (prefs.getString("floating_action", "Menu") ?: "Menu") {
            "New tab" -> newTab()
            "Home" -> goHome()
            "Search" -> openSearch()
            else -> showMenu()
        }
    }

    private fun updateSnifferButton() {
        val show = prefs.prefBool("sniffer_btn", false) && Sniffer.list().isNotEmpty() && !fullscreen
        if (!show) {
            snifferBtn?.let { (it.parent as? ViewGroup)?.removeView(it) }
            return
        }
        var b = snifferBtn
        if (b == null) {
            b = ImageView(this).apply {
                setImageResource(R.drawable.i_music)
                imageTintList = ColorStateList.valueOf(ACCENT)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(dp(1), 0xFFDDDDDD.toInt()) }
                elevation = dp(4).toFloat()
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setOnClickListener { screen("Resource sniffer") }
            }
            snifferBtn = b
        }
        if (b.parent == null) {
            val lp = FrameLayout.LayoutParams(dp(38), dp(38), Gravity.TOP or Gravity.END).apply {
                setMargins(dp(10), dp(10), dp(10), dp(10))
            }
            holder.addView(b, lp)
        }
        b.bringToFront()
    }

    private fun closeTab(w: WebView, showAgain: Boolean = false) {
        val i = tabs.indexOf(w)
        if (i < 0) return
        val closedUrl = if (state(w).page && !state(w).reader && !state(w).incognito) try { w.url } catch (_: Exception) { null } else null
        val incognito = state(w).incognito
        tabs.removeAt(i)
        tabStates.remove(w)
        scriptHandlers.remove(w)?.forEach { try { it.remove() } catch (_: Exception) { } }
        (w.parent as? ViewGroup)?.removeView(w)
        try { w.destroy() } catch (_: Exception) { }
        if (tabs.isEmpty()) {
            newTab()
        } else {
            if (w === web) web = tabs[i.coerceAtMost(tabs.lastIndex)]
            render()
        }
        if (closedUrl != null && prefs.prefBool("undo", false) && !incognito) offerUndo(closedUrl)
        if (incognito) cleanupIncognitoIfUnused()
        if (showAgain) showTabs()
    }

    private fun cleanupIncognitoIfUnused() {
        if (tabs.any { state(it).incognito }) return
        try {
            ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE)
        } catch (_: Throwable) { }
    }

    private fun offerUndo(url: String) {
        lateinit var bar: TextView
        bar = label("Tab closed  •  UNDO", 14f).apply {
            background = round(0xFF333333.toInt(), 24)
            setTextColor(Color.WHITE)
            setOnClickListener {
                (bar.parent as? ViewGroup)?.removeView(bar)
                newTab(url)
            }
        }
        holder.addView(bar, FrameLayout.LayoutParams(-2, dp(44), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(dp(12), 0, dp(12), dp(14))
        })
        bar.postDelayed({ (bar.parent as? ViewGroup)?.removeView(bar) }, 4000)
    }

    private fun goBack() {
        val st = state(web)
        if (!st.page) return
        if (st.reader) { toggleReader(); return }
        if (web.canGoBack()) web.goBack() else showHome()
    }

    private fun open(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (t.startsWith("zero-saved://")) {
            val id = t.removePrefix("zero-saved://").toLongOrNull()
            if (id != null) openSaved(web, id)
            return
        }
        val url = normalize(t)
        val host = try { Uri.parse(url).host ?: "" } catch (_: Exception) { "" }
        val st = state(web)
        st.page = true; st.reader = false; st.readerOriginalUrl = null
        st.insecure = false; st.lastHost = host; st.savedLoading = false; st.pickerActive = false
        applySiteSettings(web, host)
        loadUrlWithHeaders(web, url)
        updateChrome()
    }

    private fun normalize(t: String): String {
        val engineName = prefs.getString("engine", "Google") ?: "Google"
        val engine = engines[engineName] ?: engines["Google"]!!
        return when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.startsWith("file://") || t.startsWith("content://") -> "https://www.google.com/search?q=" + Uri.encode(t)
            ' ' !in t && '.' in t -> "https://$t"
            else -> engine + Uri.encode(t)
        }
    }

    private fun openSaved(w: WebView, id: Long) {
        val e = db.getSaved(id)
        if (e == null) { toast("Saved page not found"); return }
        val file = File(File(filesDir, "saved"), e.extra)
        if (!file.exists()) { toast("Saved page file is missing"); return }
        val html = try { file.readText() } catch (_: Exception) { toast("Unable to open saved page"); return }
        val st = state(w)
        st.page = true; st.reader = false; st.readerOriginalUrl = null; st.savedLoading = true
        st.lastHost = try { Uri.parse(e.url).host ?: "" } catch (_: Exception) { "" }
        st.insecure = false
        w.loadDataWithBaseURL(e.url, html, "text/html", "utf-8", null)
        updateChrome()
    }

    // ------------------------------------------------------------------ Search screen

    private fun suggest(q: String, done: (List<String>) -> Unit) {
        if (!prefs.prefBool("suggest_on", prefs.getInt("suggest", 1) == 1)) return
        Thread {
            try {
                val link = "https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&q=" + Uri.encode(q)
                val con = java.net.URL(link).openConnection() as java.net.HttpURLConnection
                con.connectTimeout = 6000; con.readTimeout = 6000
                val body = con.inputStream.bufferedReader().use { it.readText() }
                con.disconnect()
                val array = org.json.JSONArray(body).getJSONArray(1)
                val result = List(minOf(array.length(), 5)) { array.getString(it) }
                runOnUiThread { done(result) }
            } catch (_: Exception) { }
        }.start()
    }

    private fun openSearch() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val page = state(web).page
        val url = if (page) try { web.url ?: "" } catch (_: Exception) { "" } else ""
        val isSearch = engines.values.any { url.startsWith(it.substringBefore('?')) }
        val query = if (isSearch) try { Uri.parse(url).getQueryParameter("q") ?: url } catch (_: Exception) { url } else url
        val input = EditText(this).apply {
            hint = "Search or type URL"; textSize = 15f; background = null; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            imeOptions = EditorInfo.IME_ACTION_GO
            maxLines = 1; setHorizontallyScrolling(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        fun go() { val t = input.text.toString(); dialog.dismiss(); open(t) }
        input.setOnEditorActionListener { _, _, _ -> go(); true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(-1, 20)
            setOnClickListener { dialog.dismiss() }
        }
        val row = LinearLayout(this)
        val space = View(this)
        var big = false
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_search); scaleType = ImageView.ScaleType.CENTER }, dp(42), dp(46))
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(icon(R.drawable.i_close) { input.setText("") }, dp(38), dp(46))
        lateinit var toggle: ImageView
        toggle = icon(R.drawable.i_expand) {
            big = !big
            (input.parent as ViewGroup).removeView(input); row.removeView(space)
            if (big) {
                row.addView(space, 1, LinearLayout.LayoutParams(0, 1, 1f))
                content.addView(input, 1, LinearLayout.LayoutParams(-1, -2))
            } else row.addView(input, 1, LinearLayout.LayoutParams(0, -2, 1f))
            input.maxLines = if (big) 20 else 1
            input.setHorizontallyScrolling(!big)
            input.requestFocus()
            toggle.setImageResource(if (big) R.drawable.i_collapse else R.drawable.i_expand)
            dialog.window?.setLayout(-1, if (big) -1 else -2)
        }
        row.addView(toggle, dp(38), dp(46))
        row.addView(icon(R.drawable.i_forward) { go() }, dp(42), dp(46))
        content.addView(row)
        val suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                suggestions.removeAllViews()
                val t = s.toString()
                if (t.isBlank() || t == query) return
                db.list("h", t, 5).forEach { e ->
                    suggestions.addView(label("${e.title}\n${e.url}", 13f).apply {
                        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                        setOnClickListener { dialog.dismiss(); open(e.url) }
                    }, -1, dp(50))
                }
                suggest(t) { words ->
                    if (input.text.toString() == t) words.forEach { word ->
                        suggestions.addView(label(word, 14f).apply {
                            setOnClickListener { dialog.dismiss(); open(word) }
                        }, -1, dp(44))
                    }
                }
            }
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
        if (page) {
            val current = LinearLayout(this)
            current.addView(label("${try { web.title } catch (_: Exception) { null } ?: ""}\n$url", 13f).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(0, dp(52), 1f))
            current.addView(icon(R.drawable.i_fill) { input.setText(url); input.setSelection(url.length) }, dp(42), dp(52))
            content.addView(current)
        }
        content.addView(suggestions)
        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.TOP); setLayout(-1, -2)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        input.setText(query); input.requestFocus(); input.selectAll()
        dialog.show()
    }

    // ------------------------------------------------------------------ Downloads

    private fun download(url: String, agent: String, disposition: String?, mime: String?, referer: String? = null, forceBuiltin: Boolean = false) {
        if (!url.startsWith("http")) { toast("This download type is not supported"); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7) } catch (_: Exception) { }
        }
        val builtin = forceBuiltin || prefs.getInt("dlmanager", 0) == 0
        if (builtin) {
            val cookie = try { cookieManagerFor(web).getCookie(url) } catch (_: Exception) { null }
            Downloads.enqueue(this, url, null, mime, agent, cookie, referer)
            toast("Download started")
            return
        }
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
            toast("Grant storage permission, then download again")
            return
        }
        val name = URLUtil.guessFileName(url, disposition, mime)
        val req = DownloadManager.Request(Uri.parse(url))
            .addRequestHeader("User-Agent", agent)
            .setMimeType(mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        try { cookieManagerFor(web).getCookie(url)?.let { req.addRequestHeader("Cookie", it) } } catch (_: Exception) { }
        referer?.takeIf { it.isNotEmpty() }?.let { req.addRequestHeader("Referer", it) }
        (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
        toast("Downloading $name")
    }

    private fun cookieManagerFor(w: WebView): CookieManager {
        if (state(w).incognito && state(w).profileSupported) {
            try { return WebViewCompat.getProfile(w).cookieManager ?: CookieManager.getInstance() } catch (_: Throwable) { }
        }
        return CookieManager.getInstance()
    }

    // ------------------------------------------------------------------ Long press / context menu

    private fun longPress(w: WebView): Boolean {
        val hit = w.hitTestResult
        when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> contextMenu(hit.extra, null)
            WebView.HitTestResult.IMAGE_TYPE -> contextMenu(null, hit.extra)
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val handler = Handler(Looper.getMainLooper()) { msg -> contextMenu(msg.data.getString("url"), hit.extra); true }
                w.requestFocusNodeHref(handler.obtainMessage())
            }
            else -> return false
        }
        return true
    }

    private fun shareText(text: String) {
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share"))
        } catch (_: Exception) { }
    }

    private fun copyText(text: String, msg: String = "Copied") {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", text))
        toast(msg)
    }

    private fun searchImageUrl(engine: String, image: String): String {
        val e = Uri.encode(image)
        return when (engine) {
            "Bing" -> "https://www.bing.com/images/searchbyimage/upload?cbir=sbi&imgurl=$e"
            "TinEye" -> "https://tineye.com/search?url=$e"
            "Yandex" -> "https://yandex.com/images/search?rpt=imageview&url=$e"
            "Baidu" -> "https://graph.baidu.com/details?isfromtusoupc=1&tn=pc&carousel=0&image=$e"
            "SauceNAO" -> "https://saucenao.com/search.php?url=$e"
            "IQDB" -> "https://iqdb.org/?url=$e"
            "3D IQDB" -> "https://3d.iqdb.org/?url=$e"
            "WhatAnime" -> "https://trace.moe/?url=$e"
            "Ascii2D" -> "https://ascii2d.net/search/url/$e"
            else -> "https://lens.google.com/uploadbyurl?url=$e"
        }
    }

    private fun contextMenu(link: String?, image: String?) {
        val actions = mutableMapOf<String, () -> Unit>()
        val pageUrl = try { web.url } catch (_: Exception) { null } ?: currentHost()
        if (state(web).page) {
            actions["Page info"] = { pageInfo() }
            actions["Mark as ad"] = { startPicker() }
            actions["Picture mode"] = { showPageImages(image) }
            actions["Select text"] = { selectPageText() }
            actions["Scan QR code"] = { scanQr() }
        }
        if (link != null) {
            actions["Open in background"] = {
                val current = web; newTab(link); web = current; render()
            }
            actions["Open in new tab"] = { newTab(link) }
            actions["Copy link"] = { copyText(link, "Link copied") }
            actions["Copy link text"] = { copyText(link, "Link copied") }
            actions["Share"] = { shareText(link) }
        }
        if (image != null) {
            actions["View image"] = { newTab(image) }
            actions["Save image"] = { download(image, web.settings.userAgentString, null, null, pageUrl, true) }
            actions["Download image"] = { download(image, web.settings.userAgentString, null, null, pageUrl) }
            actions["Copy image"] = { copyText(image, "Image link copied") }
            actions["Share image"] = { shareText(image) }
            actions["Search by image"] = {
                val e = prefs.getString("image_search", "Google Lens") ?: "Google Lens"
                newTab(searchImageUrl(e, image))
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(-1, 20); setPadding(0, dp(6), 0, dp(6))
        }
        lateinit var dialog: Dialog
        enabledContextItems().forEach { (name, icon) ->
            val action = actions[name]
            box.addView(label(name, 14.5f).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0); compoundDrawablePadding = dp(16)
                if (action == null) alpha = .35f else setOnClickListener { dialog.dismiss(); action() }
            }, -1, dp(44))
        }
        dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(ScrollView(this).apply { addView(box) })
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(dp(245), -2)
    }

    // ------------------------------------------------------------------ Page tools

    private fun pageInfo() {
        if (!state(web).page) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        val title = try { web.title } catch (_: Exception) { null } ?: ""
        val url = try { web.url } catch (_: Exception) { null } ?: ""
        box.addView(label("$title\n$url", 14f).apply { maxLines = 4 }, -1, -2)
        fun link(name: String, onClick: () -> Unit) {
            box.addView(label(name, 13.5f).apply {
                setTextColor(ACCENT)
                setOnClickListener { onClick() }
            }, -1, dp(46))
        }
        link("View certificate") {
            val text = web.certificate?.let { "Issued to: ${it.issuedTo.cName}\nIssued by: ${it.issuedBy.cName}\nValid until: ${it.validNotAfterDate}" }
                ?: "No certificate information"
            AlertDialog.Builder(this@MainActivity).setTitle("Certificate").setMessage(text).show()
        }
        link("View cookies") {
            val text = try { cookieManagerFor(web).getCookie(url) ?: "No cookies" } catch (_: Exception) { "No cookies" }
            AlertDialog.Builder(this@MainActivity).setTitle("Cookies").setMessage(text).show()
        }
        link("Site settings") {
            val h = currentHost()
            if (h.isNotEmpty()) startActivityForResult(Intent(this, ScreenActivity::class.java).putExtra("title", "Site: $h").putExtra("host", h), 4)
        }
        sheet(box).window?.setGravity(Gravity.TOP)
    }

    private fun toggleNightFilter() {
        val now = !prefs.prefBool("night_filter", false)
        prefs.edit().putBoolean("night_filter", now).apply()
        applyChromeColors()
        if (state(web).page) injectPageTools(web, web.url ?: "")
        toast(if (now) "Night filter on" else "Night filter off")
    }

    private fun toggleDesktop() {
        val st = state(web)
        if (!st.page) return
        val host = currentHost()
        if (host.isEmpty()) return
        val now = !SiteConfig.effective(this, host).desktop
        SiteConfig.set(this, host, "desktop", now)
        applySiteSettings(web, host)
        refreshDocumentScripts(web)
        web.reload()
        toast(if (now) "Desktop site enabled" else "Desktop site disabled")
    }

    private fun toggleImages() {
        val host = currentHost().ifEmpty { null }
        val now = !SiteConfig.effective(this, host).images
        SiteConfig.set(this, host, "images", now)
        applySiteSettings(web, host ?: "")
        if (state(web).page) web.reload()
        toast(if (now) "Images allowed" else "Images blocked")
    }

    private fun textSizeDialog() {
        val labels = TEXT_SIZES.map { "$it%" }.toTypedArray()
        val current = SiteConfig.effective(this, currentHost().ifEmpty { null }).textZoom
        val idx = TEXT_SIZES.indexOf(current).let { if (it < 0) TEXT_SIZES.indexOf(100) else it }
        AlertDialog.Builder(this).setTitle("Text size")
            .setSingleChoiceItems(labels, idx) { d, i ->
                d.dismiss()
                val v = TEXT_SIZES[i]
                prefs.edit().putInt("textsize", v).apply()
                val host = currentHost()
                if (host.isNotEmpty()) SiteConfig.set(this, host, "textZoom", v)
                applySiteSettings(web, host)
                toast("Text size ${v}%")
            }.show()
    }

    private fun findInPage() {
        if (!state(web).page) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val input = EditText(this).apply { hint = "Find in page"; setSingleLine(); textSize = 14f; setPadding(dp(6), 0, dp(6), 0) }
        val status = TextView(this).apply { textSize = 11.5f; setTextColor(MUTED); setPadding(dp(6), 0, 0, 0) }
        box.addView(input, LinearLayout.LayoutParams(0, dp(42), 1f))
        box.addView(status, -2, -2)
        var query = ""
        web.setFindListener { active, total, _ -> status.text = if (total == 0) "0/0" else "${active + 1}/$total" }
        val dialog = AlertDialog.Builder(this).setTitle("Find in page").setView(box)
            .setPositiveButton("Next") { _, _ -> if (query.isNotEmpty()) web.findNext(true) }
            .setNeutralButton("Previous") { _, _ -> if (query.isNotEmpty()) web.findNext(false) }
            .setNegativeButton("Close") { _, _ -> }
            .setOnDismissListener {
                web.clearMatches()
                try { web.setFindListener { _, _, _ -> } } catch (_: Exception) { }
            }.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (query.isNotEmpty()) web.findNext(true) }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { if (query.isNotEmpty()) web.findNext(false) }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.dismiss() }
            input.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
        dialog.show()
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                query = s.toString()
                if (query.isEmpty()) { web.clearMatches(); status.text = "" } else web.findAllAsync(query)
            }
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
    }

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        header.visibility = if (fullscreen) View.GONE else View.VISIBLE
        footer.visibility = if (fullscreen) View.GONE else View.VISIBLE
        if (fullscreen) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            applyToolbarLayout()
        }
        holder.requestApplyInsets()
        updateFloatingButton()
        updateSnifferButton()
    }

    private fun printPage() {
        if (!state(web).page) return
        try {
            val pm = getSystemService(PRINT_SERVICE) as PrintManager
            pm.print("Zero", web.createPrintDocumentAdapter("Zero"), PrintAttributes.Builder().build())
        } catch (_: Exception) { toast("Unable to print this page") }
    }

    private fun translate() {
        if (!state(web).page) return
        val url = web.url ?: return
        val langs = listOf("English" to "en", "Indonesian" to "id", "Arabic" to "ar", "Chinese (Simplified)" to "zh-CN",
            "Japanese" to "ja", "Korean" to "ko", "Spanish" to "es", "French" to "fr", "German" to "de",
            "Hindi" to "hi", "Portuguese" to "pt", "Russian" to "ru")
        val names = langs.map { it.first }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Translate to")
            .setSingleChoiceItems(names, 0) { d, i ->
                d.dismiss()
                val code = langs[i].second
                newTab("https://translate.google.com/translate?sl=auto&tl=$code&u=" + Uri.encode(url))
            }.show()
    }

    private fun viewSource() {
        if (!state(web).page) return
        web.evaluateJavascript("(function(){try{return document.documentElement.outerHTML}catch(e){return ''}})()") { result ->
            val html = parseJsString(result)
            if (html.isNullOrEmpty()) { toast("Unable to read page source"); return@evaluateJavascript }
            val tv = TextView(this).apply {
                setText(html); textSize = 12f; typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setHorizontallyScrolling(true)
            }
            val scroll = ScrollView(this, null)
            val hscroll = HorizontalScrollView(this)
            hscroll.addView(tv)
            scroll.addView(hscroll)
            AlertDialog.Builder(this).setTitle("View source")
                .setView(scroll)
                .setPositiveButton("Copy") { _, _ -> copyText(html, "Source copied") }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun selectPageText() {
        if (!state(web).page) return
        web.evaluateJavascript("(function(){try{return (document.body&&document.body.innerText||'').trim()}catch(e){return ''}})()") { result ->
            val text = parseJsString(result)
            if (text.isNullOrBlank()) { toast("No text found"); return@evaluateJavascript }
            val tv = TextView(this).apply {
                setText(text); textSize = 15f; setTextIsSelectable(true)
                setLineSpacing(0f, 1.25f); setPadding(dp(18), dp(14), dp(18), dp(14))
            }
            val scroll = ScrollView(this).apply { addView(tv) }
            AlertDialog.Builder(this).setTitle("Select text").setView(scroll)
                .setPositiveButton("Copy all") { _, _ -> copyText(text, "Text copied") }
                .setNeutralButton("Share") { _, _ -> shareText(text) }
                .setNegativeButton("Close", null).show()
        }
    }

    private fun showPageImages(highlight: String? = null) {
        if (!state(web).page) return
        web.evaluateJavascript("(function(){try{var out=[];var imgs=document.querySelectorAll('img');for(var i=0;i<imgs.length&&out.length<80;i++){var s=imgs[i].currentSrc||imgs[i].src;if(s&&s.indexOf('data:')!==0&&out.indexOf(s)<0)out.push(s)}return JSON.stringify(out)}catch(e){return '[]'}})()") { result ->
            val raw = parseJsString(result) ?: "[]"
            val urls = mutableListOf<String>()
            try { val arr = org.json.JSONArray(raw); for (i in 0 until arr.length()) urls.add(arr.getString(i)) } catch (_: Exception) { }
            if (urls.isEmpty()) { toast("No images found on this page"); return@evaluateJavascript }
            val items = urls.map { it.substringAfterLast('/').substringBefore('?').ifEmpty { it } }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Picture mode (${urls.size} images)")
                .setItems(items) { _, i -> newTab(urls[i]) }.setNegativeButton("Close", null).show()
        }
    }

    private fun saveCurrentPage() {
        val st = state(web)
        if (!st.page) return
        val url = try { web.url } catch (_: Exception) { null } ?: return
        val title = try { web.title } catch (_: Exception) { null } ?: url
        web.evaluateJavascript("(function(){try{return document.documentElement.outerHTML}catch(e){return ''}})()") { result ->
            val html = parseJsString(result)
            if (html.isNullOrEmpty()) { toast("Unable to save page"); return@evaluateJavascript }
            try {
                val dir = File(filesDir, "saved").also { it.mkdirs() }
                val name = "saved_" + System.currentTimeMillis() + ".html"
                File(dir, name).writeText(html)
                db.addSaved(title, url, name)
                toast("Page saved")
            } catch (_: Exception) { toast("Unable to save page") }
        }
    }

    private fun parseJsString(result: String?): String? {
        if (result == null || result == "null") return null
        return try {
            val v = org.json.JSONTokener(result).nextValue()
            v as? String ?: result
        } catch (_: Exception) { result }
    }

    private fun toggleReader() {
        val st = state(web)
        if (!st.page) return
        if (st.reader) {
            val orig = st.readerOriginalUrl
            st.reader = false; st.readerOriginalUrl = null
            if (!orig.isNullOrEmpty()) {
                st.page = true
                applySiteSettings(web, try { Uri.parse(orig).host ?: "" } catch (_: Exception) { "" })
                loadUrlWithHeaders(web, orig)
            } else loadHome(web)
            updateChrome()
            return
        }
        if (prefs.prefBool("reader_confirm", false)) {
            AlertDialog.Builder(this).setTitle("Reader mode").setMessage("Show reader view for this page?")
                .setPositiveButton("Show") { _, _ -> doReader() }.setNegativeButton("Cancel", null).show()
        } else doReader()
    }

    private fun doReader() {
        val st = state(web)
        val original = try { web.url } catch (_: Exception) { null } ?: return
        val extract = "(function(){try{" +
            "function score(el){try{var text=(el.innerText||'').trim();if(text.length<200)return 0;var ps=el.querySelectorAll('p');var plen=0;for(var i=0;i<ps.length;i++){plen+=(ps[i].innerText||'').length}var links=el.querySelectorAll('a');var llen=0;for(var i=0;i<links.length;i++){llen+=(links[i].innerText||'').length}return plen*1.2+ps.length*25+text.length*0.15-llen*0.6}catch(e){return 0}}" +
            "var best=null,bestScore=0;var cands=document.querySelectorAll('article,main,[role=main],[class*=article],[class*=post],[class*=content],[class*=entry],div,section');for(var i=0;i<cands.length;i++){var s=score(cands[i]);if(s>bestScore){bestScore=s;best=cands[i]}}" +
            "var title=document.title||'';var byline='';var el=document.querySelector('meta[name=author]');if(el)byline=el.getAttribute('content')||'';" +
            "var content=best?best.innerHTML:(document.body?document.body.innerHTML:'');if(content.length>600000)content=content.slice(0,600000);" +
            "return JSON.stringify({title:title,byline:byline,content:content,score:bestScore});}catch(e){return ''}})()"
        web.evaluateJavascript(extract) { result ->
            val jsonStr = parseJsString(result)
            if (jsonStr.isNullOrEmpty()) { toast("Reader mode is not available for this page"); return@evaluateJavascript }
            try {
                val o = JSONObject(jsonStr)
                val content = o.optString("content", "")
                if (content.isBlank() || o.optDouble("score", 0.0) < 100.0) {
                    toast("Reader mode could not find readable content")
                    return@evaluateJavascript
                }
                val title = o.optString("title", "").ifBlank { original }
                val byline = o.optString("byline", "")
                val themeIdx = prefs.getInt("reader_theme", 0).coerceIn(0, 4)
                val themes = arrayOf("#FFFFFF" to "#222222", "#F7F0E3" to "#3A2E1F", "#DDF5E3" to "#1F3A29", "#3A3A3A" to "#EDEDED", "#000000" to "#FFFFFF")
                val (bg, fg) = themes[themeIdx]
                val size = prefs.getInt("reader_size", 17).coerceIn(12, 32)
                val customCss = prefs.getString("reader_css", "") ?: ""
                val font = fontCss()
                val fontFamily = if (font.contains("ZeroCustom")) "'ZeroCustom',sans-serif" else if (prefs.getString("font", "") == "serif") "Georgia,serif" else if (prefs.getString("font", "") == "mono") "monospace" else "-apple-system,Roboto,'Segoe UI',sans-serif"
                val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                    "<style>body{margin:0 auto;padding:24px 20px 48px;max-width:760px;background:$bg;color:$fg;font:${size}px/1.65 $fontFamily;word-wrap:break-word}" +
                    "h1{font-size:1.6em;line-height:1.25;margin:0 0 8px}.meta{font-size:.78em;opacity:.65;margin-bottom:20px}" +
                    "img,video,iframe{max-width:100%;height:auto;border-radius:8px}a{color:#2F5BEA}pre{overflow:auto;padding:12px;background:rgba(128,128,128,.12);border-radius:8px}" +
                    "blockquote{margin:16px 0;padding:4px 16px;border-left:3px solid #2F5BEA;opacity:.9}" +
                    ".content h1,.content h2,.content h3{line-height:1.3}" +
                    (if (prefs.getString("font", "")?.startsWith("custom:") == true) "@font-face{font-family:'ZeroCustom';src:url('${HOME_URL}user/${URLEncoder.encode((prefs.getString("font", "") ?: "").removePrefix("custom:"), "UTF-8")}') format('truetype');}" else "") +
                    "</style><style>$customCss</style></head><body><h1>${escapeHtml(title)}</h1>" +
                    (if (byline.isNotEmpty()) "<div class='meta'>${escapeHtml(byline)}</div>" else "<div class='meta'>${escapeHtml(original)}</div>") +
                    "<div class='content'>$content</div><hr><p class='meta'>Source: <a href='${escapeHtml(original)}'>${escapeHtml(original)}</a></p></body></html>"
                st.page = true; st.reader = true; st.readerOriginalUrl = original; st.savedLoading = false
                web.loadDataWithBaseURL(original, html, "text/html", "utf-8", null)
                updateChrome(original)
            } catch (_: Exception) { toast("Reader mode failed") }
        }
    }

    private fun escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    // ------------------------------------------------------------------ Mark as ad

    private fun startPicker() {
        val st = state(web)
        if (!st.page) return
        st.pickerActive = true
        web.evaluateJavascript(PICKER_JS, null)
    }

    private fun cancelPicker() {
        val st = state(web)
        st.pickerActive = false
        try { web.evaluateJavascript("try{if(window.__zeroPickerCancel)window.__zeroPickerCancel()}catch(e){}", null) } catch (_: Exception) { }
    }

    // ------------------------------------------------------------------ Misc actions

    private fun readAloud() {
        if (!state(web).page) return
        if (ttsReady && tts?.isSpeaking == true) {
            tts?.stop(); toast("Stopped reading"); return
        }
        web.evaluateJavascript("(function(){try{return ((document.body&&document.body.innerText)||'').replace(/\\s+/g,' ').trim().slice(0,6000)}catch(e){return ''}})()") { result ->
            val text = parseJsString(result)
            if (text.isNullOrBlank()) { toast("No text to read"); return@evaluateJavascript }
            readText = text
            if (tts == null) {
                tts = TextToSpeech(this) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        try { tts?.setLanguage(Locale.getDefault()) } catch (_: Exception) { }
                        val pending = readText
                        if (!pending.isNullOrBlank()) speakText(pending)
                    } else toast("Text-to-speech is not available")
                }
            } else if (ttsReady) speakText(text)
        }
    }

    private fun speakText(text: String) {
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "zero-read")
            toast("Reading aloud")
        } catch (_: Exception) { toast("Unable to read aloud") }
    }

    private fun addToHomeScreen() {
        if (!state(web).page) return
        val url = try { web.url } catch (_: Exception) { null } ?: return
        val title = (try { web.title } catch (_: Exception) { null } ?: url).take(60)
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                val mgr = getSystemService(ShortcutManager::class.java)
                if (mgr == null || !mgr.isRequestPinShortcutSupported) {
                    toast("Shortcuts are not supported by this launcher"); return
                }
                val icon = Icon.createWithResource(this, R.drawable.ic_launcher)
                val shortcut = ShortcutInfo.Builder(this, "zero_" + System.currentTimeMillis())
                    .setShortLabel(title).setLongLabel(title).setIcon(icon)
                    .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url)))
                    .build()
                mgr.requestPinShortcut(shortcut, null)
                toast("Shortcut requested")
            } catch (_: Exception) { toast("Unable to add shortcut") }
        } else toast("Requires Android 8.0 or newer")
    }

    private fun scanQr() {
        try { startActivityForResult(Intent(this, QrActivity::class.java), 6) }
        catch (_: Exception) { toast("Unable to open QR scanner") }
    }

    private fun orientationDialog() {
        AlertDialog.Builder(this).setTitle("Orientation")
            .setSingleChoiceItems(arrayOf("System", "Auto", "Portrait", "Landscape"), prefs.getInt("orientation", 0).coerceIn(0, 3)) { d, i ->
                d.dismiss(); prefs.edit().putInt("orientation", i).apply(); applyOrientation()
            }.show()
    }

    private fun clearDataDialog() {
        val names = arrayOf("Cache", "Form data", "History", "Web storage", "Cookies (Login status)")
        val picked = booleanArrayOf(true, true, true, false, false)
        AlertDialog.Builder(this).setTitle("Clear data")
            .setMultiChoiceItems(names, picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("OK") { _, _ ->
                val mask = charArrayOf(
                    if (picked[0]) '1' else '0', if (picked[2]) '1' else '0',
                    if (picked[3]) '1' else '0', if (picked[4]) '1' else '0',
                    if (picked[1]) '1' else '0'
                ).concatToString()
                wipe(mask)
                if (mask[0] == '1' || mask[3] == '1' || mask[4] == '1') {
                    // reload current page after clearing cookies/cache
                    if (state(web).page) web.reload() else loadHome(web)
                }
                toast("Data cleared")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun handleExternalScheme(w: WebView, uri: Uri, hasGesture: Boolean) {
        val host = state(w).lastHost
        val sc = SiteConfig.effective(this, host)
        fun launch() {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: Exception) { toast("No app can handle this link") }
        }
        when (sc.openApp) {
            "Allow" -> launch()
            "Block" -> toast("App launch blocked for this site")
            else -> if (hasGesture) {
                AlertDialog.Builder(this).setTitle("Open app?").setMessage("Open this link with an external app?\n$uri")
                    .setPositiveButton("Open") { _, _ -> launch() }
                    .setNegativeButton("Cancel", null).show()
            } else toast("App launch blocked")
        }
    }

    private fun screen(title: String) {
        startActivityForResult(Intent(this, ScreenActivity::class.java)
            .putExtra("title", title).putExtra("host", currentHost()), 4)
    }

    private fun library(tab: String) =
        startActivityForResult(Intent(this, LibraryActivity::class.java).putExtra("tab", tab), 3)

    // ------------------------------------------------------------------ Menus

    private fun showTabs() {
        val listView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
        lateinit var dialog: Dialog
        tabs.forEach { w ->
            val st = state(w)
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val title = if (!st.page) (if (st.incognito) "Homepage (Incognito)" else "Homepage")
            else (try { w.title } catch (_: Exception) { null } ?: try { w.url } catch (_: Exception) { null } ?: "Tab")
            val name = label((if (st.incognito) "🕶 " else "") + title, 14.5f).apply {
                setSingleLine(); ellipsize = TextUtils.TruncateAt.END
                if (w === web) setTextColor(ACCENT)
                setOnClickListener { web = w; render(); dialog.dismiss() }
            }
            row.addView(name, LinearLayout.LayoutParams(0, dp(46), 1f))
            row.addView(icon(R.drawable.i_close) {
                dialog.dismiss()
                closeTab(w)
                if (tabs.isNotEmpty()) showTabs()
            }, dp(46), dp(46))
            listView.addView(row)
        }
        val addRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        addRow.addView(icon(R.drawable.i_plus) { dialog.dismiss(); newTab() }, -1, dp(46))
        listView.addView(addRow)
        dialog = sheet(ScrollView(this).apply { addView(listView) })
    }

    private fun showMenu() {
        lateinit var dialog: Dialog
        val page = state(web).page
        val actions = hashMapOf<String, (() -> Unit)?>()
        actions["Night mode"] = { toggleNightFilter() }
        actions["Bookmarks"] = { library("b") }
        actions["History"] = { library("h") }
        actions["Downloads"] = { startActivity(Intent(this, DownloadsActivity::class.java)) }
        actions["Incognito mode"] = { newTab(incognito = true); toast("Incognito tab opened") }
        actions["Add bookmark"] = if (page) { {
            val url = try { web.url } catch (_: Exception) { null }
            if (url != null) { db.add("b", try { web.title } catch (_: Exception) { null } ?: url, url); toast("Bookmark saved") }
        } } else null
        actions["Desktop site"] = if (page) { { toggleDesktop() } } else null
        actions["Resource sniffer"] = { screen("Resource sniffer") }
        actions["Reload"] = { if (page) web.reload() else loadHome(web) }
        actions["Settings"] = { screen("Settings") }
        actions["Find in page"] = if (page) { { findInPage() } } else null
        actions["Save"] = if (page) { { saveCurrentPage() } } else null
        actions["Saved pages"] = { library("s") }
        actions["Translate"] = if (page) { { translate() } } else null
        actions["View source"] = if (page) { { viewSource() } } else null
        actions["Full-screen"] = { toggleFullscreen() }
        actions["Show images"] = { toggleImages() }
        actions["User-agent"] = { screen("User-agent") }
        actions["Network log"] = { screen("Network log") }
        actions["Scan QR code"] = { scanQr() }
        actions["Add to home screen"] = if (page) { { addToHomeScreen() } } else null
        actions["Read aloud"] = if (page) { { readAloud() } } else null
        actions["Orientation"] = { orientationDialog() }
        actions["Ad blocking"] = { screen("Ad blocking") }
        actions["Mark as ad"] = if (page) { { startPicker() } } else null
        actions["Text size"] = { textSizeDialog() }
        actions["Clear data"] = { clearDataDialog() }
        actions["Share"] = if (page) { { try { web.url?.let { shareText(it) } } catch (_: Exception) { } } } else null
        actions["Customize menu"] = { screen("Customize menu") }
        actions["Reader mode"] = if (page) { { toggleReader() } } else null
        actions["Print"] = if (page) { { printPage() } } else null

        val items = orderedMenu().map { (name, icon) -> Triple(name, icon, actions[name]) }
        val width = resources.displayMetrics.widthPixels
        val pages = LinearLayout(this)
        items.chunked(10).forEach { chunk ->
            val grid = GridLayout(this).apply { columnCount = 5 }
            chunk.forEach { (name, icon, action) ->
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                cell.addView(ImageView(this).apply { setImageResource(icon) }, dp(30), dp(30))
                cell.addView(label(name, 10.5f).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.05f) }, -1, -2)
                if (action == null) cell.alpha = .35f
                cell.setOnClickListener { action?.let { dialog.dismiss(); it() } }
                grid.addView(cell, ViewGroup.LayoutParams(width / 5, dp(84)))
            }
            pages.addView(grid, width, -2)
        }
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(pages) }
        var currentPage = 0
        val dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun drawDots() {
            dots.removeAllViews()
            for (i in 0 until pages.childCount) dots.addView(View(this).apply {
                background = round(if (i == currentPage) 0xFF999999.toInt() else 0xFFE0E0E0.toInt(), 4)
            }, LinearLayout.LayoutParams(dp(5), dp(5)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        drawDots()
        var startX = -1f
        val swipe = View.OnTouchListener { _, e ->
            if (startX < 0 || e.action == MotionEvent.ACTION_DOWN) startX = e.rawX
            if (e.action == MotionEvent.ACTION_UP) {
                val moved = e.rawX - startX
                startX = -1f
                if (moved < -dp(40)) currentPage++ else if (moved > dp(40)) currentPage--
                currentPage = currentPage.coerceIn(0, pages.childCount - 1)
                drawDots()
                scroller.post { scroller.smoothScrollTo(currentPage * width, 0) }
                Math.abs(moved) > dp(40)
            } else false
        }
        scroller.setOnTouchListener(swipe)
        for (i in 0 until pages.childCount) (pages.getChildAt(i) as GridLayout).let { g ->
            for (j in 0 until g.childCount) g.getChildAt(j).setOnTouchListener(swipe)
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, dp(6)) }
        content.addView(scroller)
        content.addView(dots, -1, dp(16))
        val foot = LinearLayout(this).apply { gravity = Gravity.END }
        foot.addView(icon(R.drawable.i_power) {
            wipe((prefs.getString("exit", "0000") ?: "0000").padEnd(5, '0'))
            finishAndRemoveTask()
        }, dp(64), dp(42))
        foot.addView(icon(R.drawable.i_down) { dialog.dismiss() }, dp(64), dp(42))
        content.addView(foot)
        dialog = sheet(content)
    }

    // ------------------------------------------------------------------ Nav gestures / keyboard

    private var navDownX = 0f
    private var navDownY = 0f

    private fun attachNavGestures(v: View) {
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { navDownX = e.rawX; navDownY = e.rawY }
                MotionEvent.ACTION_UP -> {
                    if (prefs.prefBool("toolbar_swipe", true)) {
                        val dx = e.rawX - navDownX
                        val dy = Math.abs(e.rawY - navDownY)
                        if (Math.abs(dx) > dp(60) && dy < dp(60) && Math.abs(dx) > dy * 1.5) {
                            if (dx > 0) goBack() else if (web.canGoForward()) web.goForward()
                            return@setOnTouchListener true
                        }
                    }
                }
            }
            false
        }
        v.setOnLongClickListener {
            val action = prefs.getString("toolbar_longpress", "None") ?: "None"
            if (action == "None") false else {
                when (action) {
                    "New tab" -> newTab()
                    "Show tabs" -> showTabs()
                    "Reload" -> if (state(web).page) web.reload() else loadHome(web)
                }
                true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (prefs.prefBool("vol_scroll", false) && state(web).page) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> { web.pageDown(false); return true }
                KeyEvent.KEYCODE_VOLUME_UP -> { web.pageUp(false); return true }
            }
        }
        if (prefs.prefBool("shortcuts", true) && event != null && event.isCtrlPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_F -> { findInPage(); return true }
                KeyEvent.KEYCODE_R -> { if (state(web).page) web.reload(); return true }
                KeyEvent.KEYCODE_T -> { newTab(); return true }
                KeyEvent.KEYCODE_W -> { if (tabs.size > 1) closeTab(web); return true }
                KeyEvent.KEYCODE_L -> { openSearch(); return true }
                KeyEvent.KEYCODE_H -> { goHome(); return true }
                KeyEvent.KEYCODE_D -> { if (state(web).page) { val u = web.url; if (u != null) db.add("b", web.title ?: u, u); toast("Bookmark saved") }; return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (prefs.prefBool("vol_scroll", false) && state(web).page &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) return true
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------------ Lifecycle / results

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        when (code) {
            1 -> {
                upload?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data))
                upload = null
            }
            2 -> { if (state(web).page) web.reload() }
            3 -> {
                val current = web
                val bg = data?.getStringArrayListExtra("bg") ?: emptyList()
                bg.forEach { newTab(it) }
                web = current
                render()
                val url = data?.getStringExtra("url")
                if (url != null) {
                    if (data?.getBooleanExtra("new", false) == true) newTab(url) else {
                        web = current
                        open(url)
                    }
                }
                updateChrome()
            }
            4 -> {
                if (result == RESULT_OK) {
                    val openUrl = data?.getStringExtra("open_url")
                    if (openUrl != null) { newTab(openUrl) }
                    else {
                        applyGlobalSettings()
                        val st = state(web)
                        if (!st.page) loadHome(web) else {
                            applySiteSettings(web, currentHost())
                            refreshDocumentScripts(web)
                            web.reload()
                        }
                    }
                }
            }
            6 -> {
                if (result == RESULT_OK) {
                    val text = data?.getStringExtra("text")?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        if (state(web).page) newTab(text) else open(text)
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val saved = tabs.filter { state(it).page && !state(it).incognito && !state(it).reader }
            .mapNotNull { try { it.url } catch (_: Exception) { null } }
        prefs.edit().putString("tabs", saved.joinToString("\n")).apply()
    }

    override fun onDestroy() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) { }
        tts = null
        for (w in tabs) {
            try { w.destroy() } catch (_: Exception) { }
        }
        try { ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE) } catch (_: Throwable) { }
        try { db.close() } catch (_: Exception) { }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            fullscreen -> toggleFullscreen()
            state(web).pickerActive -> cancelPicker()
            state(web).reader -> toggleReader()
            state(web).page -> goBack()
            tabs.size > 1 -> closeTab(web)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ Mark as ad JS

    private val PICKER_JS = """
(function(){
try{
 if(window.__zeroPickerOn){return}
 window.__zeroPickerOn=true;
 var host=document.createElement('div');
 host.id='zero-picker-host';
 host.style.cssText='position:fixed;left:0;top:0;right:0;bottom:0;pointer-events:none;z-index:2147483647;';
 (document.documentElement||document.body).appendChild(host);
 var root=host.attachShadow?host.attachShadow({mode:'open'}):host;
 var style=document.createElement('style');
 style.textContent='.box{position:fixed;border:2px solid #ff1744;background:rgba(255,23,68,.12);pointer-events:none;z-index:1;box-sizing:border-box}'+
 '.bar{position:fixed;left:0;right:0;bottom:0;display:flex;align-items:center;gap:8px;padding:10px 12px;background:#1f1f1f;color:#fff;font:13px -apple-system,Roboto,sans-serif;pointer-events:auto;box-shadow:0 -4px 16px rgba(0,0,0,.25);z-index:2}'+
 '.sel{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-family:monospace;color:#ffd54f}'+
 '.cnt{color:#bbb;font-size:11px;white-space:nowrap}'+
 '.btn{border:0;border-radius:8px;padding:8px 10px;background:#3a3a3a;color:#fff;font:12px sans-serif;cursor:pointer}'+
 '.btn.save{background:#2F5BEA}.btn.cancel{background:#444}';
 root.appendChild(style);
 var overlay=document.createElement('div'); root.appendChild(overlay);
 var bar=document.createElement('div'); bar.className='bar';
 bar.innerHTML='<span class="sel">body</span><span class="cnt"></span>'+
  '<button class="btn" data-act="expand">Expand</button>'+
  '<button class="btn" data-act="shrink">Shrink</button>'+
  '<button class="btn save" data-act="save">Save</button>'+
  '<button class="btn cancel" data-act="cancel">Cancel</button>';
 root.appendChild(bar);
 var selEl=bar.querySelector('.sel'); var cntEl=bar.querySelector('.cnt');
 var current=null, selector='body', historyStack=[];
 function cssEscape(s){if(window.CSS&&window.CSS.escape){return window.CSS.escape(String(s))}return String(s).replace(/[^a-zA-Z0-9_-]/g,function(c){return '\\'+c})}
 function isStable(c){return c&&c.length<60&&!/[0-9a-f]{6,}/i.test(c)&&!/^(active|hover|open|selected|show|visible|hidden|focus|focus-visible|expanded|collapsed)${'$'}/i.test(c)}
 function selectorFor(el){
  if(!el||el.nodeType!==1)return 'body';
  if(el===document.documentElement)return 'html';
  if(el===document.body)return 'body';
  var tag=el.tagName.toLowerCase();
  if(el.id){try{var idSel='#'+cssEscape(el.id);if(document.querySelectorAll(idSel).length===1)return idSel}catch(e){}}
  var classes=Array.prototype.slice.call(el.classList||[]).filter(isStable);
  if(classes.length){
   try{
    var cand='.'+cssEscape(classes[0]);
    var withTag=tag+cand;
    if(document.querySelectorAll(withTag).length>0)return withTag;
    if(document.querySelectorAll(cand).length>0)return cand;
   }catch(e){}
  }
  var parts=[]; var cur=el; var guard=0;
  while(cur&&cur.nodeType===1&&cur!==document.documentElement&&guard<6){
   var part=cur.tagName.toLowerCase();
   var cl=Array.prototype.slice.call(cur.classList||[]).filter(isStable)[0];
   if(cl)part+='.'+cssEscape(cl);
   var parent=cur.parentElement;
   if(parent){
    var same=[]; for(var i=0;i<parent.children.length;i++){if(parent.children[i].tagName===cur.tagName)same.push(parent.children[i])}
    if(same.length>1)part+=':nth-of-type('+(same.indexOf(cur)+1)+')';
   }
   parts.unshift(part);
   var full=parts.join(' > ');
   try{if(document.querySelectorAll(full).length===1)return full}catch(e){}
   cur=parent; guard++;
  }
  return parts.join(' > ')||tag;
 }
 function layout(){
  overlay.innerHTML='';
  var matches=[];
  if(current&&selector){
   try{matches=Array.prototype.slice.call(document.querySelectorAll(selector))}catch(e){matches=[]}
  }
  for(var i=0;i<matches.length&&i<250;i++){
   var r=matches[i].getBoundingClientRect();
   if(r.width<=0||r.height<=0)continue;
   var d=document.createElement('div'); d.className='box';
   d.style.left=r.left+'px'; d.style.top=r.top+'px'; d.style.width=r.width+'px'; d.style.height=r.height+'px';
   overlay.appendChild(d);
  }
  selEl.textContent=selector||'body';
  cntEl.textContent=matches.length+' matched';
 }
 function pick(el){
  if(!el||el===host||el.nodeType!==1)return;
  current=el; selector=selectorFor(el); historyStack=[]; layout();
 }
 function expand(){
  if(current&&current.parentElement&&current!==document.documentElement){
   historyStack.push(current); current=current.parentElement; selector=selectorFor(current); layout();
  }
 }
 function shrink(){
  if(historyStack.length){current=historyStack.pop();selector=selectorFor(current);layout();return}
  if(current&&current.firstElementChild){current=current.firstElementChild;selector=selectorFor(current);layout()}
 }
 function isPicker(e){
  try{var p=e.composedPath?e.composedPath():[];return p.indexOf(host)>=0||e.target===host}catch(x){return false}
 }
 function block(e){
  if(isPicker(e))return;
  e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
  pick(e.target);
 }
 function prevent(e){ if(isPicker(e))return; e.preventDefault(); e.stopPropagation(); }
 document.addEventListener('click',block,true);
 document.addEventListener('mousedown',prevent,true);
 document.addEventListener('drop',prevent,true);
 document.addEventListener('submit',prevent,true);
 function onScroll(){layout()}
 window.addEventListener('scroll',onScroll,true);
 window.addEventListener('resize',onScroll,true);
 function cleanup(){
  window.removeEventListener('scroll',onScroll,true);
  window.removeEventListener('resize',onScroll,true);
  document.removeEventListener('click',block,true);
  document.removeEventListener('mousedown',prevent,true);
  document.removeEventListener('drop',prevent,true);
  document.removeEventListener('submit',prevent,true);
  try{if(host.parentNode)host.parentNode.removeChild(host)}catch(e){}
  window.__zeroPickerOn=false;
  window.__zeroPickerCancel=null;
 }
 window.__zeroPickerCancel=function(){cleanup();try{if(window.ZeroPicker)window.ZeroPicker.cancel()}catch(e){}};
 root.addEventListener('click',function(e){
  var t=e.target;
  var act=t&&t.getAttribute?t.getAttribute('data-act'):null;
  if(!act)return;
  e.preventDefault(); e.stopPropagation();
  if(act==='expand'){expand()}
  else if(act==='shrink'){shrink()}
  else if(act==='cancel'){cleanup();try{if(window.ZeroPicker)window.ZeroPicker.cancel()}catch(x){}}
  else if(act==='save'){var s=selector;cleanup();try{if(window.ZeroPicker)window.ZeroPicker.save(s)}catch(x){}}
 },true);
 current=document.body; selector='body'; layout();
}catch(e){}
})();
"""
}
