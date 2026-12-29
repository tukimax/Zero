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
import java.util.UUID

internal fun MainActivity.createWeb(incognito: Boolean = false): WebView {
    val activity = this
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
        mixedContentMode = if (SiteConfig.allowSsl(activity)) WebSettings.MIXED_CONTENT_ALWAYS_ALLOW else WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }
    if (incognito && !st.profileSupported) {
        w.settings.domStorageEnabled = false
        w.settings.databaseEnabled = false
    }
    try { CookieManager.getInstance().setAcceptThirdPartyCookies(w, !incognito) } catch (err: Exception) { ZLog.w("MainActivity", "Error in createWeb", err) }
    w.setBackgroundColor(Color.WHITE)
    w.addJavascriptInterface(HomeBridge(this, w), "ZeroHome")
    w.addJavascriptInterface(PickerBridge(this, w), "ZeroPicker")
    w.addJavascriptInterface(PassBridge(this, w), "ZeroPass")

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
            val pageUrl = if (request.isForMainFrame) url else referer.ifEmpty { stt.pageUrl }
            val pageHost = if (request.isForMainFrame) reqHost else (try { if (pageUrl.isNotEmpty()) Uri.parse(pageUrl).host ?: "" else "" } catch (_: Exception) { "" }).ifEmpty { stt.lastHost }
            val type = AdBlock.classifyType(url, headers, request.isForMainFrame)
            var blocked = false
            try {
                if (prefs.prefBool("adblock", true) && pageHost.isNotEmpty() && SiteConfig.effective(activity, pageHost).adblock) {
                    blocked = AdBlock.isBlocked(url, reqHost, pageUrl, pageHost, type)
                }
            } catch (err: Exception) { ZLog.w("MainActivity", "Error in shouldInterceptRequest", err) }
            try {
                NetLog.add(NetEntry(System.currentTimeMillis(), url, if (request.isForMainFrame) "GET" else "GET", type.name.lowercase(), blocked, pageHost))
                val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value?.lowercase() ?: ""
                if (Sniffer.mediaMime(url, accept)) {
                    if (Sniffer.add(url, if (accept.length < 60) accept else "", pageHost)) {
                        runOnUiThread { updateSnifferButton() }
                    }
                }
            } catch (err: Exception) { ZLog.w("MainActivity", "Error in shouldInterceptRequest", err) }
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
            stt.pageUrl = url
            stt.passToken = UUID.randomUUID().toString()
            stt.fillPrompted = false
            stt.pickerActive = false
            stt.pickerToken = null
            if (url == HOME_URL) {
                stt.page = false; stt.reader = false; stt.readerOriginalUrl = null
                stt.lastHost = ""; stt.savedLoading = false
                if (view === web) updateChrome()
                return
            }
            if (url.startsWith("http")) {
                try { stt.lastHost = Uri.parse(url).host ?: stt.lastHost } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPageStarted", err) }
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
                try { view.clearHistory() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPageFinished", err) }
                if (view === web) updateChrome()
                return
            }
            if (stt.page && !stt.incognito && !stt.reader && !stt.savedLoading && url.startsWith("http")) {
                try { db.add("h", view.title ?: url, url) } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPageFinished", err) }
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
            if (url != null) state(view).pageUrl = url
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
                    val sc = SiteConfig.effective(activity, previousHost.ifEmpty { host })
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
                AlertDialog.Builder(activity)
                    .setTitle("Certificate error")
                    .setMessage("This connection is not secure. The site's certificate is not trusted.")
                    .setPositiveButton("Back to safety", null)
                    .setNegativeButton("Site settings") { _, _ -> screen("Site configuration") }
                    .show()
            }
        }

    }
    w.webChromeClient = object : WebChromeClient() {
        override fun onReceivedIcon(view: WebView, icon: android.graphics.Bitmap?) {
            val url = view.url ?: return
            if (icon != null && state(view).page && !state(view).incognito) saveFavicon(url, icon)
        }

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
            if (!SiteConfig.effective(activity, host).popups) {
                toast("Pop-up blocked")
                return false
            }
            try {
                val transport = resultMsg.obj as WebView.WebViewTransport
                val temp = WebView(activity)
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(t: WebView, req: WebResourceRequest): Boolean {
                        val u = req.url.toString()
                        if (u.startsWith("http://") || u.startsWith("https://")) newTab(u)
                        try { t.destroy() } catch (err: Exception) { ZLog.w("MainActivity", "Error in shouldOverrideUrlLoading", err) }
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
                val sc = SiteConfig.effective(activity, host)
                val wantsVideo = request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                var allow = true
                var ask = false
                if (wantsVideo) when (sc.camera) { "Allow" -> {}; "Block" -> allow = false; else -> ask = true }
                if (wantsAudio) when (sc.microphone) { "Allow" -> {}; "Block" -> allow = false; else -> ask = true }
                if (!allow) { request.deny(); return }
                if (!ask) { request.grant(request.resources); return }
                val perms = (if (wantsVideo) "camera" else "") + (if (wantsVideo && wantsAudio) " and " else "") + (if (wantsAudio) "microphone" else "")
                AlertDialog.Builder(activity).setTitle("Permission request")
                    .setMessage("Allow $host to use your $perms?")
                    .setPositiveButton("Allow") { _, _ -> try { request.grant(request.resources) } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPermissionRequest", err) } }
                    .setNegativeButton("Block") { _, _ -> try { request.deny() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPermissionRequest", err) } }
                    .setOnCancelListener { try { request.deny() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPermissionRequest", err) } }
                    .show()
            } catch (_: Exception) {
                try { request.deny() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onPermissionRequest", err) }
            }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
            if (origin == null || callback == null) return
            val host = try { Uri.parse(origin).host ?: "" } catch (_: Exception) { "" }
            val setting = SiteConfig.effective(activity, host).location
            when (setting) {
                "Allow" -> callback.invoke(origin, true, false)
                "Ask first" -> AlertDialog.Builder(activity).setTitle("Location request")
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
            AlertDialog.Builder(activity).setMessage(message).setPositiveButton("OK") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
            if (message == null || result == null) return false
            AlertDialog.Builder(activity).setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
            if (result == null) return false
            val input = EditText(activity).apply { setText(defaultValue ?: "") }
            AlertDialog.Builder(activity).setMessage(message ?: "").setView(input)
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

internal fun MainActivity.hideVideo() {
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

