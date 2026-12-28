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

internal fun MainActivity.currentHostOf(w: WebView): String {
    val u = try { w.url ?: "" } catch (_: Exception) { "" }
    return try { Uri.parse(u).host ?: "" } catch (_: Exception) { "" }
}

internal fun MainActivity.newTab(url: String? = null, incognito: Boolean = false) {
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

internal fun MainActivity.loadHome(w: WebView) {
    val st = state(w)
    st.page = false; st.reader = false; st.readerOriginalUrl = null
    st.insecure = false; st.savedLoading = false; st.lastHost = ""; st.pickerActive = false
    applySiteSettings(w, "")
    try {
        w.stopLoading()
        w.loadDataWithBaseURL(HOME_URL, HomePage.buildHtml(this, true), "text/html", "utf-8", null)
    } catch (err: Exception) { ZLog.w("MainActivity", "Error in loadHome", err) }
    if (w === web) updateChrome()
}

internal fun MainActivity.showHome(w: WebView = web) {
    loadHome(w)
}

internal fun MainActivity.goHome() {
    val custom = prefs.getString("home", "") ?: ""
    if (custom.isNotEmpty()) open(custom) else {
        loadHome(web)
        updateChrome()
    }
}

internal fun MainActivity.render() {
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

internal fun MainActivity.currentHost(): String = if (state(web).page) currentHostOf(web) else ""

internal fun MainActivity.closeTab(w: WebView, showAgain: Boolean = false) {
    val i = tabs.indexOf(w)
    if (i < 0) return
    val closedUrl = if (state(w).page && !state(w).reader && !state(w).incognito) try { w.url } catch (_: Exception) { null } else null
    val incognito = state(w).incognito
    tabs.removeAt(i)
    tabStates.remove(w)
    scriptHandlers.remove(w)?.forEach { try { it.remove() } catch (err: Exception) { ZLog.w("MainActivity", "Error in closeTab", err) } }
    (w.parent as? ViewGroup)?.removeView(w)
    try { w.destroy() } catch (err: Exception) { ZLog.w("MainActivity", "Error in closeTab", err) }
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

internal fun MainActivity.cleanupIncognitoIfUnused() {
    if (tabs.any { state(it).incognito }) return
    try {
        ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE)
    } catch (err: Throwable) { ZLog.w("MainActivity", "Error in cleanupIncognitoIfUnused", err) }
}

internal fun MainActivity.offerUndo(url: String) {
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

internal fun MainActivity.goBack() {
    val st = state(web)
    if (!st.page) return
    if (st.reader) { toggleReader(); return }
    if (web.canGoBack()) web.goBack() else showHome()
}

internal fun MainActivity.open(text: String) {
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

internal fun MainActivity.normalize(t: String): String {
    val engineName = prefs.getString("engine", "Google") ?: "Google"
    val engine = engines[engineName] ?: engines["Google"]!!
    return when {
        t.startsWith("http://") || t.startsWith("https://") -> t
        t.startsWith("file://") || t.startsWith("content://") -> "https://www.google.com/search?q=" + Uri.encode(t)
        ' ' !in t && '.' in t -> "https://$t"
        else -> engine + Uri.encode(t)
    }
}

internal fun MainActivity.openSaved(w: WebView, id: Long) {
    val e = db.getSaved(id)
    if (e == null) { toast("Saved page not found"); return }
    val file = File(File(filesDir, "saved"), File(e.extra).name)
    if (!file.exists()) { toast("Saved page file is missing"); return }
    val html = try { file.readText() } catch (_: Exception) { toast("Unable to open saved page"); return }
    val st = state(w)
    st.page = true; st.reader = false; st.readerOriginalUrl = null; st.savedLoading = true
    st.lastHost = try { Uri.parse(e.url).host ?: "" } catch (_: Exception) { "" }
    st.insecure = false
    w.loadDataWithBaseURL(e.url, html, "text/html", "utf-8", null)
    updateChrome()
}

