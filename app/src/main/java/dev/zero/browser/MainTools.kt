package dev.zero.browser

import android.Manifest
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.*
import androidx.webkit.WebViewCompat
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

internal fun MainActivity.download(url: String, agent: String, disposition: String?, mime: String?, referer: String? = null,
    forceBuiltin: Boolean = false, source: WebView? = null, size: Long = -1) {
    val target = source ?: web
    val tab = liveTab(target) ?: return
    if (!canPrompt(target, tab.navigation) || tab.failedNavigation) return
    val address = siteUri(url) ?: run { toast("This download type is not supported"); return }
    val folder = Downloads.location(this)
    val builtin = forceBuiltin || tab.incognito || Downloads.isContentPath(folder) || prefs.prefInt("dlmanager", 0) == 0
    confirmDownload(address.toString(), agent, disposition, mime, referer, target, size, builtin, folder)
}

private fun MainActivity.systemDownload(uri: Uri, name: String, agent: String, mime: String?, folder: String) {
    // System DownloadManager persists request headers and controls redirects.
    // It gets only a public URL and a non-sensitive user agent.
    onIo(BrowserIo.writes, work = {
        val req = DownloadManager.Request(uri)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        if (!mime.isNullOrBlank() && mime.length <= 256 && mime.all { it.code in 32..126 }) req.setMimeType(mime)
        if (agent.length in 1..4096 && agent.all { it.code in 32..126 }) req.addRequestHeader("User-Agent", agent)
        if (folder == Downloads.APP_DIR) req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name)
        else req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
            if (folder == "Download/Zero") "Zero/$name" else name)
        check((getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req) >= 0)
    }, failed = { toast("Unable to start download") }) { toast("Downloading $name") }
}

private fun MainActivity.confirmDownload(
    url: String, agent: String, disposition: String?, mime: String?,
    referer: String?, source: WebView, size: Long, builtin: Boolean, folder: String
) {
    val tab = liveTab(source) ?: return
    val navigation = tab.navigation
    val guessed = Downloads.sanitizeName(try { URLUtil.guessFileName(url, disposition?.take(4096), mime) }
        catch (_: RuntimeException) { "download" })
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(4), dp(22), dp(2))
    }
    val nameInput = EditText(this).apply {
        setText(guessed); setSingleLine(); textSize = 14.5f
        background = null; setPadding(0, dp(8), 0, dp(8))
    }
    box.addView(nameInput, -1, -2)
    box.addView(View(this).apply { setBackgroundColor(0xFFDDDDDD.toInt()) }, -1, dp(1))
    val sizeLabel = label(if (size > 0) "File size: ${fmtDownloadSize(size)}" else "File size: unknown", 12.5f).apply {
        setTextColor(0xFF888888.toInt()); setPadding(0, dp(10), 0, dp(4))
    }
    box.addView(sizeLabel)
    val uri = siteUri(url) ?: return
    val host = uri.webHost ?: return
    box.addView(label("From: ${uri.scheme}://${uri.authority}", 13f))
    if (tab.incognito) box.addView(label("The file and its name will remain in Downloads. The private link expires when Incognito closes.", 13f))
    val builder = AlertDialog.Builder(this)
        .setTitle("Would you like to download this file?")
        .setView(box)
        .setNeutralButton("Copy link") { _, _ ->
            if (pageVisible && isCurrent(source, navigation)) copyText(url, "Link copied", sensitive = tab.incognito)
        }
    val dialog = showWebPrompt(source, builder, "OK", "Cancel") { accepted ->
        if (!accepted) return@showWebPrompt
        val name = Downloads.sanitizeName(nameInput.text.toString().trim().ifEmpty { guessed })
        if (!builtin) {
            systemDownload(uri, name, agent, mime, folder)
            return@showWebPrompt
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7) } catch (_: RuntimeException) {}
        }
        val allowCookies = !tab.localPage && !(source as ZeroWebView).noCookies && uri.scheme == "https" &&
            SiteConfig.effective(this, host).cookies &&
            SiteConfig.effective(this, tab.lastHost).cookies &&
            (siteUri(tab.pageUrl)?.sameWebOrigin(uri) == true ||
                (!tab.incognito && !prefs.prefBool("site_cookies_3p", false)))
        val manager = if (allowCookies) try { cookieManagerFor(source) } catch (_: Exception) { null } else null
        val session = if (tab.incognito) Downloads.privateSession else null
        onIo(BrowserIo.writes, work = {
            Downloads.enqueue(applicationContext, url, name, mime, agent, manager, referer, session)
        }, failed = { toast("Unable to start download. Check the download folder.") }) { showStartingDownload() }
    } ?: return
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(ACCENT)
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(ACCENT)
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(ACCENT)
}

internal fun fmtDownloadSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble(); var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "$bytes B" else String.format("%.1f %s", v, units[i])
}

internal fun MainActivity.showStartingDownload() {
    val pill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = round(0xFF3A3A3A.toInt(), 28)
        setPadding(dp(18), dp(12), dp(18), dp(12))
        elevation = dp(6).toFloat()
    }
    pill.addView(ImageView(this).apply {
        setImageResource(R.drawable.i_download)
        imageTintList = ColorStateList.valueOf(-1)
    }, dp(22), dp(22))
    pill.addView(label("Starting download...", 13.5f).apply {
        setTextColor(-1); setPadding(dp(12), 0, dp(18), 0)
    })
    pill.addView(label("VIEW", 13.5f).apply {
        setTextColor(0xFF7FA8FF.toInt()); typeface = Typeface.DEFAULT_BOLD
        setOnClickListener {
            (pill.parent as? ViewGroup)?.removeView(pill)
            startActivity(Intent(this@showStartingDownload, DownloadsActivity::class.java))
        }
    })
    val lp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        bottomMargin = dp(26)
    }
    holder.addView(pill, lp)
    pill.bringToFront()
    pill.postDelayed({ (pill.parent as? ViewGroup)?.removeView(pill) }, 5000)
}

internal fun MainActivity.cookieManagerFor(w: WebView): CookieManager {
    val tab = checkNotNull(liveTab(w))
    return if (tab.incognito || (w as ZeroWebView).noCookies) WebViewCompat.getProfile(w).cookieManager
        else CookieManager.getInstance()
}

internal fun MainActivity.toggleNightFilter() {
    val now = !prefs.prefBool("night_filter", false)
    prefs.edit().putBoolean("night_filter", now).apply()
    applyChromeColors()
    if (state(web).page) {
        injectPageTools(web, web.url ?: "")
    }
    toast(if (now) "Night filter on" else "Night filter off")
}

internal fun MainActivity.toggleDesktop() {
    val st = state(web)
    if (!st.page || st.localPage) return
    val host = currentHost()
    if (host.isEmpty()) return
    val now = !(st.localDesktop ?: SiteConfig.effective(this, host).desktop)
    if (st.incognito) st.localDesktop = now else SiteConfig.set(this, host, "desktop", now)
    applySiteSettings(web, host)
    refreshDocumentScripts(web)
    reloadPage()
    toast(if (now) "Desktop site enabled" else "Desktop site disabled")
}

internal fun MainActivity.toggleImages() {
    val host = currentHost().ifEmpty { null }
    val tab = state(web)
    val now = !(tab.localImages ?: SiteConfig.effective(this, host).images)
    if (tab.incognito) tab.localImages = now else SiteConfig.set(this, host, "images", now)
    applySiteSettings(web, host ?: "")
    if (tab.page) reloadPage()
    toast(if (now) "Images allowed" else "Images blocked")
}

internal fun MainActivity.textSizeDialog() {
    val labels = TEXT_SIZES.map { "$it%" }.toTypedArray()
    val tab = state(web)
    val current = tab.localZoom ?: SiteConfig.effective(this, currentHost().ifEmpty { null }).textZoom
    val idx = TEXT_SIZES.indexOf(current).let { if (it < 0) TEXT_SIZES.indexOf(100) else it }
    val dialog = AlertDialog.Builder(this).setTitle("Text size")
        .setSingleChoiceItems(labels, idx) { d, i ->
            d.dismiss()
            val v = TEXT_SIZES[i]
            if (tab.view !== web) return@setSingleChoiceItems
            val host = currentHost()
            if (tab.incognito) tab.localZoom = v
            else if (host.isNotEmpty()) SiteConfig.set(this, host, "textZoom", v)
            else prefs.edit().putInt("textsize", v).apply()
            applySiteSettings(web, host)
            toast("Text size ${v}%")
        }.create()
    showTabDialog(web, dialog)
}

internal fun MainActivity.findInPage() {
    if (!state(web).page) return
    hideFindBar()
    val target = web
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = round(0xE6FFFFFF.toInt(), 18); elevation = dp(8).toFloat()
        setPadding(dp(14), dp(6), dp(6), dp(6))
    }
    val input = EditText(this).apply {
        hint = "Find in page"; setSingleLine(); textSize = 15f
        background = null; setPadding(0, 0, dp(6), 0)
    }
    val status = TextView(this).apply { textSize = 13f; setTextColor(MUTED); setPadding(dp(4), 0, dp(4), 0) }
    bar.addView(input, LinearLayout.LayoutParams(0, dp(44), 1f))
    bar.addView(status, -2, -2)
    bar.addView(icon(R.drawable.i_up) { target.findNext(false) }, dp(44), dp(44))
    bar.addView(icon(R.drawable.i_down) { target.findNext(true) }, dp(44), dp(44))
    bar.addView(icon(R.drawable.i_close) { hideFindBar() }, dp(44), dp(44))
    findBar = bar
    findOwner = target
    syncBars()
    // Via: rounded translucent bar floating over the page bottom.
    holder.addView(bar, FrameLayout.LayoutParams(-1, -2).apply {
        gravity = Gravity.BOTTOM
        setMargins(dp(8), 0, dp(8), dp(8))
    })
    var query = ""
    target.setFindListener { active, total, _ ->
        status.text = if (query.isEmpty()) "" else if (total == 0) "0/0" else "${active + 1}/$total"
    }
    input.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            query = s.toString()
            if (query.isEmpty()) { target.clearMatches(); status.text = "" } else target.findAllAsync(query)
        }
        override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
    })
    input.setOnEditorActionListener { _, _, _ -> if (query.isNotEmpty()) target.findNext(true); true }
    input.requestFocus()
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
}

internal fun MainActivity.hideFindBar() {
    val bar = findBar ?: return
    findBar = null
    syncBars()
    (bar.parent as? ViewGroup)?.removeView(bar)
    findOwner?.takeIf { liveTab(it) != null }?.let { it.clearMatches(); it.setFindListener(null) }
    findOwner = null
}

internal fun MainActivity.toggleFullscreen() {
    fullscreen = !fullscreen
    toolbarsHidden = false
    syncBars()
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
    updateSearchToolbar(null)
    updateFloatingButton()
    updateSnifferButton()
}

internal fun MainActivity.viewSource() {
    val target = web
    val tab = state(target)
    val navigation = tab.navigation
    val url = target.url ?: return
    fetchDocument(target, 1_500_000, truncate = true) { parts, total ->
        onIo(work = {
            PageSnapshot(url, sourceHtml(url, parts.joinToString(""), total).toByteArray(), source = true)
        }) { snapshot ->
            if (!isCurrent(target, navigation) || target.url != url) return@onIo
            val source = TabState(tab.incognito).apply { this.snapshot = snapshot; page = true }
            val view = createWeb(source, (target as ZeroWebView).noCookies) ?: return@onIo
            tabs.add(source)
            if (selectTab(source)) loadSnapshot(view, snapshot)
            else { tabs.remove(source); disposeWeb(source) }
        }
    }
}

/** Bound the result of every WebView IPC call. Never combine parts from different pages. */
private fun MainActivity.fetchDocument(
    target: WebView, limit: Int, truncate: Boolean, ready: (List<String>, Int) -> Unit
) {
    val tab = liveTab(target) ?: return
    val url = target.url ?: return
    val navigation = tab.navigation
    if (!tab.page || tab.localPage || tab.failedNavigation || !target.settings.javaScriptEnabled ||
        tab.pageUrl != url || siteUri(url) == null) { toast("Page source is unavailable"); return }
    val key = "__zeroSrc" + UUID.randomUUID().toString().replace("-", "")
    fun valid() = isCurrent(target, navigation) && target.url == url
    fun release() {
        if (liveTab(target) === tab && tab.navigation == navigation) target.evaluateJavascript("delete window.$key", null)
    }
    target.evaluateJavascript(
        "(function(){try{var s=document.documentElement.outerHTML;window.$key=s.slice(0,$limit);return s.length}catch(e){return -1}})()"
    ) length@{ lenResult ->
        if (!valid()) { release(); return@length }
        val total = lenResult?.toIntOrNull() ?: -1
        if (total <= 0 || (!truncate && total > limit)) {
            release()
            toast(if (total > limit) "Page is too large to save" else "Unable to read page source")
            return@length
        }
        val cap = minOf(total, limit)
        val parts = ArrayList<String>()
        fun fetchSlice(from: Int) {
            if (from >= cap) {
                release()
                ready(parts, total)
                return
            }
            val to = minOf(from + 65536, cap)
            target.evaluateJavascript(
                "(function(){try{return window.$key.slice($from,$to)}catch(e){return ''}})()"
            ) { part ->
                if (!valid()) { release(); return@evaluateJavascript }
                val piece = parseJsString(part)
                if (piece == null || piece.length != to - from) {
                    release(); toast("Unable to read page source"); return@evaluateJavascript
                }
                parts.add(piece)
                fetchSlice(to)
            }
        }
        fetchSlice(0)
    }
}

private fun MainActivity.sourceHtml(url: String, html: String, total: Int): String {
    val escaped = html.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    val truncated = if (total > html.length) "<div class=note>Truncated: showing ${html.length} of $total characters</div>" else ""
    val lines = if (html.count { it == '\n' } <= 20000) escaped.lineSequence().mapIndexed { i, line ->
        "<span class=ln>${i + 1}</span>$line"
    }.joinToString("\n") else escaped
    return """<!doctype html><html><head><meta charset=utf-8>
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<meta name=viewport content="width=device-width,initial-scale=1">
<title>view-source:${escapeHtml(url)}</title>
<style>
body{margin:0;font-family:monospace;font-size:12px;background:#fff;color:#222}
.bar{position:sticky;top:0;background:#f0f0f0;padding:6px 8px;font-family:sans-serif;font-size:13px;border-bottom:1px solid #ddd}
pre{margin:0;padding:8px 8px 8px 52px;white-space:pre-wrap;word-break:break-all;position:relative}
#wrap:not(:checked)~pre{white-space:pre;word-break:normal}
.ln{position:absolute;left:0;width:42px;text-align:right;color:#999;user-select:none}
.note{padding:8px;color:#888;font-family:sans-serif}
</style></head><body>
<input type=checkbox id=wrap checked><label for=wrap>Line wrap</label>
$truncated<pre id=src>$lines</pre>
</body></html>"""
}

internal fun MainActivity.selectPageText() {
    if (!state(web).page) return
    val target = web
    val navigation = state(target).navigation
    fun display(text: String?) {
        if (!pageVisible || !isCurrent(target, navigation)) return
        if (text.isNullOrBlank() || text.length > 100000) { toast("No text found"); return }
        val tv = TextView(this).apply {
            setText(text); textSize = 15f; setTextIsSelectable(true)
            setLineSpacing(0f, 1.25f); setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        val dialog = AlertDialog.Builder(this).setTitle("Select text").setView(scroll)
            .setPositiveButton("Copy all") { _, _ -> if (isCurrent(target, navigation)) copyText(text, "Text copied") }
            .setNeutralButton("Share") { _, _ -> if (isCurrent(target, navigation)) shareText(text) }
            .setNegativeButton("Close", null).create()
        showTabDialog(target, dialog)
    }
    val reader = state(target).readerText
    if (reader != null) display(reader)
    else target.evaluateJavascript("(function(){try{return (document.body&&document.body.innerText||'').trim().slice(0,100000)}catch(e){return ''}})()") { display(parseJsString(it)) }
}

internal fun MainActivity.showPageImages(highlight: String? = null) {
    if (!state(web).page) return
    val target = web
    val navigation = state(target).navigation
    target.evaluateJavascript(
        "(function(){var out=[],seen=new Set(),len=0,imgs=document.images;" +
        "for(var i=0;i<imgs.length&&i<5000&&out.length<250;i++){var s=imgs[i].currentSrc||imgs[i].src;" +
        "if(s&&s.length<=8192&&/^https?:/i.test(s)&&!seen.has(s)){len+=s.length;if(len>125000)break;" +
        "seen.add(s);out.push(s)}}return out;})()"
    ) { result ->
        fun valid() = pageVisible && isCurrent(target, navigation)
        if (!valid()) return@evaluateJavascript
        onIo(work = {
            require(result != null && result.length <= 512000)
            result.pageStrings(250, 8192).mapNotNullTo(ArrayList<String>()) { siteUri(it)?.toString() }
        }, failed = { if (valid()) toast("Unable to read page images") }) { urls ->
            if (!valid()) return@onIo
            if (highlight != null && urls.remove(highlight)) urls.add(0, highlight)
            if (urls.isEmpty()) { toast("No images found on this page"); return@onIo }
            // Via: new tab showing every page image full-width.
            val esc = { u: String -> u.replace("&", "&amp;").replace("\"", "&quot;") }
            val html = "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>" +
                "<title>${esc(target.title.orEmpty())}</title>" +
                "<style>body{margin:0;background:#f2f4f8}img{display:block;width:100%;height:auto;margin:0 auto 4px}</style>" +
                "</head><body>" + urls.joinToString("") { "<img src=\"${esc(it)}\">" } + "</body></html>"
            newTab()
            loadSnapshot(web, PageSnapshot(target.url ?: "about:blank", html.toByteArray(), closeOnBack = true))
        }
    }
}

internal fun MainActivity.saveCurrentPage() {
    val target = web
    val st = state(target)
    if (!st.page) return
    val url = target.url ?: return
    val navigation = st.navigation
    val title = (target.title ?: url).take(4096)
    fun save() {
        if (!isCurrent(target, navigation) || target.url != url) return
        fetchDocument(target, MAX_SAVED_PAGE_BYTES, truncate = false) { parts, _ ->
            onIo(BrowserIo.writes, work = {
                val dir = File(filesDir, "saved").also { it.mkdirs() }
                val page = File.createTempFile("saved_", ".html", dir)
                var committed = false
                try {
                    page.bufferedWriter().use { out -> parts.forEach { out.write(it) } }
                    require(page.length() in 1L..MAX_SAVED_PAGE_BYTES.toLong())
                    val old = Db(applicationContext).use { it.replaceSaved(title, url, page.name) }
                    committed = true
                    if (old != null && old != page.name && old == File(old).name && old.endsWith(".html"))
                        File(dir, old).delete()
                } finally { if (!committed) page.delete() }
            }, failed = { toast("Unable to save page (8 MB limit)") }) { toast("Page saved") }
        }
    }
    if (st.incognito) {
        val dialog = AlertDialog.Builder(this).setTitle("Save private page?")
            .setMessage("This page and its address will remain in Saved pages after Incognito closes.")
            .setPositiveButton("Save") { _, _ -> save() }.setNegativeButton("Cancel", null).create()
        showTabDialog(target, dialog)
    } else save()
}

internal fun MainActivity.parseJsString(result: String?): String? {
    if (result == null || result.length > 640000 || !result.startsWith('"')) return null
    return try {
        org.json.JSONTokener(result).nextValue() as? String
    } catch (_: Exception) { null }
}

internal fun MainActivity.startPicker() {
    val target = web
    val st = state(target)
    if (!st.page || st.localPage || st.openingSavedId != null || st.failedNavigation || !target.settings.javaScriptEnabled ||
        st.pickerActive || st.pageUrl != target.url || siteUri(st.pageUrl) == null) return
    if (st.incognito) { toast("Custom ad rules are unavailable in Incognito"); return }
    val token = UUID.randomUUID().toString()
    st.pickerActive = true
    st.pickerToken = token
    target.evaluateJavascript(PICKER_JS.replace("__ZERO_PICKER_TOKEN__", JSONObject.quote(token))) { result ->
        if (result != "true" && st.view === target && st.pickerToken == token) {
            st.pickerActive = false
            st.pickerToken = null
            if (currentWebOrNull() === target) toast("Unable to select elements on this page")
        }
    }
}

internal fun MainActivity.cancelPicker() {
    val st = state(web)
    st.pickerActive = false
    st.pickerToken = null
    try { web.evaluateJavascript("try{if(window.__zeroPickerCancel)window.__zeroPickerCancel()}catch(e){}", null) } catch (e: Exception) { ZLog.w("MainActivity", "cancelPicker failed", e) }
}

internal fun MainActivity.readAloud() {
    if (!state(web).page) return
    if (ttsReady && tts?.isSpeaking == true) {
        tts?.stop(); toast("Stopped reading"); return
    }
    val target = web
    val navigation = state(target).navigation
    if (!state(target).reader && (state(target).localPage || state(target).failedNavigation ||
        !target.settings.javaScriptEnabled || state(target).pageUrl != target.url)) {
        toast("Read aloud is unavailable on this page")
        return
    }
    val max = TextToSpeech.getMaxSpeechInputLength()
    fun read(text: String?) {
        if (!isCurrent(target, navigation)) return
        if (text.isNullOrBlank() || text.length > max) { toast("No text to read"); return }
        readText = text
        if (tts == null) {
            tts = TextToSpeech(applicationContext) { status ->
                if (isDestroyed || isFinishing) return@TextToSpeech
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    try { tts?.setLanguage(Locale.getDefault()) } catch (err: Exception) { ZLog.w("MainActivity", "Error in readAloud", err) }
                    val pending = readText
                    if (!pending.isNullOrBlank()) speakText(pending)
                } else {
                    tts?.shutdown(); tts = null; readText = null
                    toast("Text-to-speech is not available")
                }
            }
        } else if (ttsReady) speakText(text)
    }
    val reader = state(target).readerText
    if (reader != null) read(reader.take(max))
    else target.evaluateJavascript("(function(){try{return ((document.body&&document.body.innerText)||'').slice(0,10000).replace(/\\s+/g,' ').trim().slice(0,$max)}catch(e){return ''}})()") { read(parseJsString(it)) }
}

internal fun MainActivity.speakText(text: String) {
    try {
        readText = null
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "zero-read")
        toast(if (result == TextToSpeech.SUCCESS) "Reading aloud" else "Unable to read aloud")
    } catch (_: Exception) { toast("Unable to read aloud") }
}

internal fun MainActivity.addToHomeScreen() {
    val owner = web
    val tab = state(owner)
    if (!tab.page) return
    val navigation = tab.navigation
    val url = tab.location()
    val page = siteUri(url) ?: return
    val title = (try { web.title } catch (_: Exception) { null } ?: url).take(60)
    if (Build.VERSION.SDK_INT < 26) { toast("Requires Android 8.0 or newer"); return }

    // Edit dialog: site icon on the left, editable title and URL.
    var siteIcon: Bitmap? = owner.favicon?.takeIf { !it.isRecycled && it.width <= 512 && it.height <= 512 }
        ?.copy(Bitmap.Config.ARGB_8888, false)
    var iconBitmap: Bitmap? = siteIcon
    var customIcon = false
    var letterMode = false
    val iconView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(6), dp(6), dp(6), dp(6))
    }
    fun showIcon() {
        val bmp = iconBitmap
        if (bmp != null) iconView.setImageBitmap(bmp)
        else iconView.setImageBitmap(letterIcon(title))
    }
    showIcon()
    // Fetch the site's own icon (apple-touch-icon / icon link, else
    // /favicon.ico) so the shortcut does not use a generic letter.
    if (!tab.incognito && !tab.insecure && !tab.localPage && !tab.failedNavigation && owner.settings.javaScriptEnabled &&
        page.scheme == "https" && owner.url == tab.pageUrl) owner.evaluateJavascript(
        "(function(){var ls=document.querySelectorAll('link[rel~=apple-touch-icon],link[rel~=icon]');" +
        "var best='';for(var i=0;i<ls.length&&i<50;i++){if(ls[i].href&&ls[i].href.length<=4096)best=ls[i].href;}return best;})()"
    ) { raw ->
        if (!isCurrent(owner, navigation)) return@evaluateJavascript
        val href = parseJsString(raw)?.takeIf { it.length <= 4096 }?.let { siteUri(it, true) }
            ?.takeIf { page.sameWebOrigin(it) }?.toString()
            ?: "https://${page.authority}/favicon.ico"
        onIo(BrowserIo.network, work = { downloadIcon(href) ?: applicationContext.favicon(url) }) { bmp ->
            if (bmp == null || !iconView.isAttachedToWindow || !isCurrent(owner, navigation)) return@onIo
            siteIcon = bmp
            if (!customIcon) { iconBitmap = bmp; showIcon() }
        }
    }

    val titleInput = EditText(this).apply {
        setText(title); setSelection(text.length); textSize = 14.5f
        background = null; maxLines = 1
    }
    val urlInput = EditText(this).apply {
        setText(url); textSize = 14.5f; background = null; maxLines = 1
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    }
    val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fields.addView(titleInput, -1, dp(48))
    fields.addView(View(this).apply { setBackgroundColor(0xFFDDDDDD.toInt()) }, -1, 1)
    fields.addView(urlInput, -1, dp(48))
    fields.addView(View(this).apply { setBackgroundColor(0xFFDDDDDD.toInt()) }, -1, 1)
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(4))
    }
    iconView.setOnClickListener {
        val picker = AlertDialog.Builder(this).setTitle("Shortcut icon")
            .setItems(arrayOf("Website icon", "Letter icon", "Choose from gallery")) { _, i ->
                when (i) {
                    0 -> { customIcon = false; letterMode = false; iconBitmap = siteIcon; showIcon() }
                    1 -> { customIcon = true; letterMode = true; iconBitmap = letterIcon(titleInput.text.toString()); showIcon() }
                    2 -> pickIcon(iconView) { bmp ->
                        customIcon = true; letterMode = false; iconBitmap = bmp; showIcon()
                    }
                }
            }.create()
        showTabDialog(owner, picker)
    }
    body.addView(iconView, dp(64), dp(64))
    body.addView(fields, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) })

    val dialog = AlertDialog.Builder(this).setTitle("Add shortcut").setView(body)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("OK") { _, _ ->
            if (!isCurrent(owner, navigation)) return@setPositiveButton
            val name = titleInput.text.toString().trim().ifEmpty { title }.take(80)
            val target = urlInput.text.toString().trim().ifEmpty { url }
            // Regenerate a letter icon from the edited name, so it never
            // shows the first letter of the pre-edit title.
            pinShortcut(name, target, if (letterMode) letterIcon(name) else iconBitmap ?: letterIcon(name))
        }.create()
    showTabDialog(owner, dialog) { if (pendingIconPick?.target === iconView) pendingIconPick = null }
}

internal fun MainActivity.pinShortcut(name: String, url: String, bitmap: Bitmap) {
    if (Build.VERSION.SDK_INT < 26 || siteUri(url) == null || name.isBlank()) { toast("Invalid shortcut"); return }
    try {
        val mgr = getSystemService(ShortcutManager::class.java)
        if (mgr == null || !mgr.isRequestPinShortcutSupported) {
            toast("Shortcuts are not supported by this launcher"); return
        }
        // Pad into the adaptive-icon safe zone so launchers do not crop it.
        val size = 432
        val padded = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(padded)
        canvas.drawColor(-1)
        val inset = (size * 0.18f).toInt()
        canvas.drawBitmap(bitmap, null, Rect(inset, inset, size - inset, size - inset), null)
        val shortcut = ShortcutInfo.Builder(this, "zero_" + System.currentTimeMillis())
            .setShortLabel(name).setLongLabel(name)
            .setIcon(Icon.createWithAdaptiveBitmap(padded))
            .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url)))
            .build()
        toast(if (mgr.requestPinShortcut(shortcut, null)) "Shortcut requested" else "Unable to add shortcut")
    } catch (_: Exception) { toast("Unable to add shortcut") }
}

internal fun letterIcon(title: String): Bitmap {
    val size = 192
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(0xFF7FA8C9.toInt())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = -1; textSize = size * 0.45f; textAlign = Paint.Align.CENTER
    }
    val letter = title.trim().firstOrNull()?.uppercase() ?: "Z"
    canvas.drawText(letter, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
    return bmp
}

private fun downloadIcon(href: String): Bitmap? {
    if (siteUri(href, httpsOnly = true) == null) return null
    var con: java.net.HttpURLConnection? = null
    return try {
        con = java.net.URL(href).openConnection() as java.net.HttpURLConnection
        con.connectTimeout = 6000; con.readTimeout = 6000
        con.instanceFollowRedirects = false
        con.useCaches = false
        con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Zero")
        if (con.responseCode != 200 || con.contentLengthLong > 1024 * 1024) return null
        decodeIcon(con.inputStream.use { it.readLimited(1024 * 1024) })
    } catch (_: Exception) { null } finally { try { con?.disconnect() } catch (_: Exception) {} }
}

internal fun MainActivity.scanQr() {
    try { startActivityForResult(Intent(this, QrActivity::class.java), 6) }
    catch (_: Exception) { toast("Unable to open QR scanner") }
}

internal fun MainActivity.previewScan(text: String) {
    if (text.length > 8192 || text.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) {
        toast("Invalid QR code")
        return
    }
    val uri = siteUri(text)
    val target = web
    val navigation = state(target).navigation
    val dialog = AlertDialog.Builder(this).setTitle("Scanned QR code")
        .setMessage(if (uri == null) text else "Site: ${uri.authority}\n\n$uri")
        .setNegativeButton("Cancel", null)
        .setNeutralButton("Copy") { _, _ -> copyText(text) }
    if (uri != null) dialog.setPositiveButton("Open") { _, _ ->
        if (isCurrent(target, navigation)) {
            if (state(target).page) newTab(uri.toString()) else open(uri.toString())
        }
    }
    showTabDialog(target, dialog.create())
}

internal fun MainActivity.orientationDialog() {
    AlertDialog.Builder(this).setTitle("Orientation")
        .setSingleChoiceItems(arrayOf("System", "Auto", "Portrait", "Landscape"), prefs.prefInt("orientation", 0).coerceIn(0, 3)) { d, i ->
            d.dismiss(); prefs.edit().putInt("orientation", i).apply(); applyOrientation()
        }.show()
}

internal fun MainActivity.clearDataDialog() {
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
            wipe(mask) { ok ->
                if (isFinishing || isDestroyed) return@wipe
                syncHistoryClear()
                toast(if (ok) "Data cleared" else "Some browsing data could not be cleared")
            }
        }.setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.handleExternalScheme(w: WebView, uri: Uri, hasGesture: Boolean, parsed: Intent? = null) {
    val tab = liveTab(w) ?: return
    val navigation = tab.navigation
    if (!hasGesture || !canPrompt(w, navigation)) return
    val host = tab.lastHost
    val dest = if (parsed == null) uri else parsed.data ?: return
    val scheme = dest.scheme?.lowercase() ?: return
    if (scheme in setOf("content", "file", "javascript", "data", "intent", "zero-saved", "android.resource", "about", "blob")) return
    if (scheme in setOf("https", "http") && siteUri(dest.toString()) == null) return
    if (parsed?.`package` == packageName) return
    val sc = SiteConfig.effective(this, host)
    fun launch() {
        if (!isCurrent(w, navigation)) return
        try {
            // Forward a fresh browsable intent, without page-supplied extras or grants.
            startActivity(Intent(Intent.ACTION_VIEW, dest).addCategory(Intent.CATEGORY_BROWSABLE).apply {
                parsed?.`package`?.let { setPackage(it) }
            })
        } catch (_: Exception) {
            val fallback = parsed?.getStringExtra("browser_fallback_url")
            if (fallback != null && siteUri(fallback, httpsOnly = true) != null) open(fallback)
            else toast("No app can handle this link")
        }
    }
    when (if (tab.incognito && sc.openApp == "Allow") "Ask first" else sc.openApp) {
        "Allow" -> launch()
        "Block" -> toast("App launch blocked for this site")
        else -> {
            val builder = AlertDialog.Builder(this).setTitle("Open app?")
                .setMessage("Open this link from $host with an external app?\n$dest")
            showWebPrompt(w, builder, "Open", "Cancel") { if (it) launch() }
        }
    }
}

internal fun MainActivity.screen(title: String) {
    settingsEpoch = SiteConfig.pageEpoch()
    startActivityForResult(Intent(this, ScreenActivity::class.java)
        .putExtra("title", title).putExtra("host", if (state(web).incognito) "" else currentHost()), 4)
}

internal fun MainActivity.library(tab: String) = startActivityForResult(Intent(this, LibraryActivity::class.java).putExtra("tab", tab), 3)
