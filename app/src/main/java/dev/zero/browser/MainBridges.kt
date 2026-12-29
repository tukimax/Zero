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

internal fun MainActivity.handlePasswordFound(w: WebView, token: String, user: String, pass: String) {
    val st = state(w)
    if (w !== web || !st.page || st.incognito || st.reader || st.savedLoading || passDialogShowing) return
    if (!prefs.prefBool("save_passwords", true) || SiteConfig.allowSsl(this)) return
    if (token.isEmpty() || token != st.passToken) {
        ZLog.w("MainActivity", "Rejected ZeroPass.found with invalid page token")
        return
    }
    val url = try { w.url ?: "" } catch (e: Exception) { "" }
    if (!url.startsWith("https://")) {
        ZLog.w("MainActivity", "Rejected ZeroPass.found on non-HTTPS page")
        return
    }
    // The site name must come from the tab URL, never from page-supplied data.
    val host = currentHostOf(w).lowercase(Locale.ROOT)
    if (host.isEmpty() || PasswordVault.isNeverSave(this, host)) return
    // Consume the one-time token for this document before showing the dialog.
    st.passToken = null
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

internal fun MainActivity.maybeOfferPasswordFill(w: WebView) {
    if (w !== web || !prefs.prefBool("save_passwords", true) || state(w).incognito || SiteConfig.allowSsl(this)) return
    val host = currentHostOf(w)
    if (host.isEmpty() || PasswordVault.isNeverSave(this, host)) return
    if (state(w).fillPrompted) return
    val creds = PasswordVault.forHost(this, host)
    if (creds.isEmpty()) return
    if (w.url?.startsWith("https://") != true) return
    w.evaluateJavascript("(function(){try{return document.querySelectorAll('input[type=password]').length>0}catch(e){return false}})()") { res ->
        if (res == "true" && w === web && state(w).page) {
            if (state(w).fillPrompted) return@evaluateJavascript
            state(w).fillPrompted = true
            val cred = creds.first()
            AlertDialog.Builder(this).setTitle("Fill password?")
                .setMessage("Use saved login for ${cred.site} (${cred.username})?")
                .setPositiveButton("Fill") { _, _ ->
                    // The tab may have navigated while the dialog was open: check again.
                    if (w !== web || currentHostOf(w) != host || w.url?.startsWith("https://") != true) {
                        toast("Page changed, password not filled")
                        return@setPositiveButton
                    }
                    val js = "(function(){try{if(location.protocol!=='https:'||location.hostname.toLowerCase()!==${JSONObject.quote(host.lowercase(Locale.ROOT))})return;var p=document.querySelector('input[type=password]');var u=p&&(p.form||document).querySelector('input[type=email],input[type=text],input[name*=user i],input[autocomplete=username]');if(u)u.value=${JSONObject.quote(cred.username)};if(p)p.value=${JSONObject.quote(cred.password)};if(u)u.dispatchEvent(new Event('input',{bubbles:true}));if(p)p.dispatchEvent(new Event('input',{bubbles:true}));}catch(e){}})()"
                    w.evaluateJavascript(js, null)
                }.setNegativeButton("Not now", null).show()
        }
    }
}

internal fun MainActivity.handlePickerCancel(w: WebView, token: String) {
    val st = state(w)
    if (w !== web || !st.pickerActive || token.isEmpty() || token != st.pickerToken) {
        ZLog.w("MainActivity", "Rejected ZeroPicker.cancel with invalid token")
        return
    }
    st.pickerActive = false
    st.pickerToken = null
}

internal fun MainActivity.handlePickerSave(w: WebView, selector: String, token: String) {
    val st = state(w)
    if (w !== web || !st.page || !st.pickerActive || token.isEmpty() || token != st.pickerToken) {
        ZLog.w("MainActivity", "Rejected ZeroPicker.save with invalid token")
        return
    }
    st.pickerActive = false
    st.pickerToken = null
    val clean = selector.trim()
    if (clean.isEmpty() || clean.length > 500 ||
        clean.any { it.code < 0x20 || it == '\u007f' || it == '\u2028' || it == '\u2029' } ||
        clean.contains("##") || clean.contains("#@#") || clean.contains("#?#") ||
        clean.contains("#\$#") || clean.contains("#%#") || clean.contains("+js(")) {
        ZLog.w("MainActivity", "Rejected invalid picker selector")
        return
    }
    val host = currentHostOf(w).lowercase(Locale.ROOT)
    if (host.isEmpty()) { toast("Cannot determine site"); return }
    val rule = "$host##$clean"
    AdBlock.appendCustomRule(this, rule) {
        toast("Ad rule saved")
        if (st.page) w.reload()
    }
}



internal class HomeBridge(private val owner: MainActivity, private val w: WebView) {
    @JavascriptInterface
    fun search() {
        owner.runOnUiThread {
            val url = try { w.url ?: "" } catch (e: Exception) { "" }
            val st = owner.state(w)
            // Only the local homepage WebView may use this bridge.
            if (w === owner.web && !st.page && !st.savedLoading && (url.startsWith(HOME_URL) || url == "about:blank" || url.startsWith("data:"))) owner.openSearch()
            else ZLog.w("MainActivity", "Blocked ZeroHome.search from $url")
        }
    }
}

internal class PickerBridge(private val owner: MainActivity, private val w: WebView) {
    @JavascriptInterface
    fun save(selector: String?, token: String?) {
        owner.runOnUiThread { owner.handlePickerSave(w, selector ?: "", token ?: "") }
    }

    @JavascriptInterface
    fun cancel(token: String?) {
        owner.runOnUiThread { owner.handlePickerCancel(w, token ?: "") }
    }
}

internal class PassBridge(private val owner: MainActivity, private val w: WebView) {
    @JavascriptInterface
    fun found(token: String?, user: String?, pass: String?) {
        owner.runOnUiThread { owner.handlePasswordFound(w, token ?: "", user ?: "", pass ?: "") }
    }
}
