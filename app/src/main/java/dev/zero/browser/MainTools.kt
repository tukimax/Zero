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

internal fun MainActivity.download(url: String, agent: String, disposition: String?, mime: String?, referer: String? = null, forceBuiltin: Boolean = false) {
    if (!url.startsWith("http")) { toast("This download type is not supported"); return }
    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
        try { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7) } catch (err: Exception) { ZLog.w("MainActivity", "Error in download", err) }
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
    try { cookieManagerFor(web).getCookie(url)?.let { req.addRequestHeader("Cookie", it) } } catch (err: Exception) { ZLog.w("MainActivity", "Error in download", err) }
    referer?.takeIf { it.isNotEmpty() }?.let { req.addRequestHeader("Referer", it) }
    (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
    toast("Downloading $name")
}

internal fun MainActivity.cookieManagerFor(w: WebView): CookieManager {
    if (state(w).incognito && state(w).profileSupported) {
        try { return WebViewCompat.getProfile(w).cookieManager ?: CookieManager.getInstance() } catch (err: Throwable) { ZLog.w("MainActivity", "Error in cookieManagerFor", err) }
    }
    return CookieManager.getInstance()
}

internal fun MainActivity.toggleNightFilter() {
    val now = !prefs.prefBool("night_filter", false)
    prefs.edit().putBoolean("night_filter", now).apply()
    applyChromeColors()
    if (state(web).page) injectPageTools(web, web.url ?: "")
    toast(if (now) "Night filter on" else "Night filter off")
}

internal fun MainActivity.toggleDesktop() {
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

internal fun MainActivity.toggleImages() {
    val host = currentHost().ifEmpty { null }
    val now = !SiteConfig.effective(this, host).images
    SiteConfig.set(this, host, "images", now)
    applySiteSettings(web, host ?: "")
    if (state(web).page) web.reload()
    toast(if (now) "Images allowed" else "Images blocked")
}

internal fun MainActivity.textSizeDialog() {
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

internal fun MainActivity.findInPage() {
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
            try { web.setFindListener { _, _, _ -> } } catch (err: Exception) { ZLog.w("MainActivity", "Error in findInPage", err) }
        }.create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (query.isNotEmpty()) web.findNext(true) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { if (query.isNotEmpty()) web.findNext(false) }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.dismiss() }
        input.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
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

internal fun MainActivity.toggleFullscreen() {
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

internal fun MainActivity.printPage() {
    if (!state(web).page) return
    try {
        val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print("Zero", web.createPrintDocumentAdapter("Zero"), PrintAttributes.Builder().build())
    } catch (_: Exception) { toast("Unable to print this page") }
}

internal fun MainActivity.translate() {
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

internal fun MainActivity.viewSource() {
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

internal fun MainActivity.selectPageText() {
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

internal fun MainActivity.showPageImages(highlight: String? = null) {
    if (!state(web).page) return
    web.evaluateJavascript("(function(){try{var out=[];var imgs=document.querySelectorAll('img');for(var i=0;i<imgs.length&&out.length<80;i++){var s=imgs[i].currentSrc||imgs[i].src;if(s&&s.indexOf('data:')!==0&&out.indexOf(s)<0)out.push(s)}return JSON.stringify(out)}catch(e){return '[]'}})()") { result ->
        val raw = parseJsString(result) ?: "[]"
        val urls = mutableListOf<String>()
        try { val arr = org.json.JSONArray(raw); for (i in 0 until arr.length()) urls.add(arr.getString(i)) } catch (err: Exception) { ZLog.w("MainActivity", "Error in showPageImages", err) }
        if (urls.isEmpty()) { toast("No images found on this page"); return@evaluateJavascript }
        val items = urls.map { it.substringAfterLast('/').substringBefore('?').ifEmpty { it } }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Picture mode (${urls.size} images)")
            .setItems(items) { _, i -> newTab(urls[i]) }.setNegativeButton("Close", null).show()
    }
}

internal fun MainActivity.saveCurrentPage() {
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

internal fun MainActivity.parseJsString(result: String?): String? {
    if (result == null || result == "null") return null
    return try {
        val v = org.json.JSONTokener(result).nextValue()
        v as? String ?: result
    } catch (_: Exception) { result }
}

internal fun MainActivity.startPicker() {
    val st = state(web)
    if (!st.page) return
    val token = UUID.randomUUID().toString()
    st.pickerActive = true
    st.pickerToken = token
    web.evaluateJavascript(PICKER_JS.replace("__ZERO_PICKER_TOKEN__", JSONObject.quote(token)), null)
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
    web.evaluateJavascript("(function(){try{return ((document.body&&document.body.innerText)||'').replace(/\\s+/g,' ').trim().slice(0,6000)}catch(e){return ''}})()") { result ->
        val text = parseJsString(result)
        if (text.isNullOrBlank()) { toast("No text to read"); return@evaluateJavascript }
        readText = text
        if (tts == null) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    try { tts?.setLanguage(Locale.getDefault()) } catch (err: Exception) { ZLog.w("MainActivity", "Error in readAloud", err) }
                    val pending = readText
                    if (!pending.isNullOrBlank()) speakText(pending)
                } else toast("Text-to-speech is not available")
            }
        } else if (ttsReady) speakText(text)
    }
}

internal fun MainActivity.speakText(text: String) {
    try {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "zero-read")
        toast("Reading aloud")
    } catch (_: Exception) { toast("Unable to read aloud") }
}

internal fun MainActivity.addToHomeScreen() {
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

internal fun MainActivity.scanQr() {
    try { startActivityForResult(Intent(this, QrActivity::class.java), 6) }
    catch (_: Exception) { toast("Unable to open QR scanner") }
}

internal fun MainActivity.orientationDialog() {
    AlertDialog.Builder(this).setTitle("Orientation")
        .setSingleChoiceItems(arrayOf("System", "Auto", "Portrait", "Landscape"), prefs.getInt("orientation", 0).coerceIn(0, 3)) { d, i ->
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
            wipe(mask)
            if (mask[0] == '1' || mask[3] == '1' || mask[4] == '1') {
                // reload current page after clearing cookies/cache
                if (state(web).page) web.reload() else loadHome(web)
            }
            toast("Data cleared")
        }.setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.handleExternalScheme(w: WebView, uri: Uri, hasGesture: Boolean) {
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

internal fun MainActivity.screen(title: String) {
    startActivityForResult(Intent(this, ScreenActivity::class.java)
        .putExtra("title", title).putExtra("host", currentHost()), 4)
}

internal fun MainActivity.library(tab: String) = startActivityForResult(Intent(this, LibraryActivity::class.java).putExtra("tab", tab), 3)
