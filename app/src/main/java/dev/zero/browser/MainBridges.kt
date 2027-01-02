package dev.zero.browser

import android.app.AlertDialog
import android.os.SystemClock
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.util.Locale

private fun TabState.showLoginDialog(dialog: AlertDialog, saveFor: String? = null) {
    loginDialog?.dismiss()
    loginDialog = dialog
    savingLoginFor = saveFor
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    dialog.setOnDismissListener {
        if (loginDialog === dialog) {
            loginDialog = null
            savingLoginFor = null
        }
    }
    try { dialog.show() } catch (_: WindowManager.BadTokenException) { dismissLogin() }
}

internal fun MainActivity.handlePasswordFound(w: WebView, token: String, user: String, pass: String) {
    val st = liveTab(w) ?: return
    if (!canPrompt(w, st.navigation) || !st.page || st.incognito || st.localPage ||
        !w.settings.javaScriptEnabled || st.insecure || st.failedNavigation) return
    if (SiteConfig.allowSsl(this) || !prefs.prefBool("save_passwords", true) ||
        user.length > 4096 || pass.length !in 1..16384) return
    if (token.isEmpty() || token != st.passToken) {
        ZLog.w("MainActivity", "Rejected ZeroPass.found with invalid page token")
        return
    }
    val url = try { w.url ?: "" } catch (e: Exception) { "" }
    if (url != st.pageUrl || siteUri(url, httpsOnly = true) == null || w.certificate == null) {
        ZLog.w("MainActivity", "Rejected ZeroPass.found on non-HTTPS page")
        return
    }
    // The site name must come from the tab URL, never from page-supplied data.
    val host = PasswordVault.normalizeSite(url)
    if (host.isEmpty() || PasswordVault.isNeverSave(this, host)) return
    // Consume the one-time token for this document before showing the dialog.
    st.passToken = null
    fun valid() = pageVisible && isCurrent(w, st.navigation) && !st.insecure && !st.failedNavigation &&
        !st.localPage && w.url == st.pageUrl && w.certificate != null && st.savingLoginFor == host &&
        siteUri(st.pageUrl, httpsOnly = true) != null &&
        PasswordVault.normalizeSite(st.pageUrl) == host && !SiteConfig.allowSsl(this) &&
        prefs.prefBool("save_passwords", true) && !PasswordVault.isNeverSave(this, host)
    val dialog = AlertDialog.Builder(this).setTitle("Save password?")
        .setMessage("Save the password for $host?\nUsername: ${loginLabel(user)}")
        .setPositiveButton("Save") { _, _ ->
            if (!valid()) return@setPositiveButton
            onIo(BrowserIo.vault, work = { PasswordVault.add(applicationContext, host, user, pass) },
                failed = { toast("Unable to save password") }) { id ->
                toast(if (id >= 0) "Password saved" else "Unable to save password")
            }
        }
        .setNeutralButton("Never for this site") { _, _ ->
            if (!valid()) return@setNeutralButton
            val l = PasswordVault.neverSave(this); if (host !in l) l.add(host); PasswordVault.setNeverSave(this, l)
        }
        .setNegativeButton("Not now", null)
        .create()
    st.showLoginDialog(dialog, host)
}

internal fun MainActivity.maybeOfferPasswordFill(w: WebView) {
    val tab = liveTab(w) ?: return
    if (!canPrompt(w, tab.navigation) ||
        SiteConfig.allowSsl(this) || !prefs.prefBool("save_passwords", true) || tab.incognito || tab.localPage ||
        !w.settings.javaScriptEnabled || tab.insecure || tab.failedNavigation || tab.fillPrompted || !PasswordVault.exists(this)) return
    val url = w.url ?: return
    if (tab.pageUrl != url || siteUri(url, httpsOnly = true) == null) return
    val navigation = tab.navigation
    val host = PasswordVault.normalizeSite(url)
    if (host.isEmpty() || PasswordVault.isNeverSave(this, host)) return
    fun valid() = pageVisible && isCurrent(w, navigation) && w.url == url && tab.pageUrl == url &&
        w.certificate != null && w.settings.javaScriptEnabled && !tab.insecure && !tab.localPage &&
        tab.savingLoginFor == null && tab.cancelPrompt == null && pendingPermission == null && upload == null &&
        !tab.failedNavigation && !SiteConfig.allowSsl(this) && prefs.prefBool("save_passwords", true) &&
        !PasswordVault.isNeverSave(this, host)
    w.evaluateJavascript("(function(){try{return document.querySelectorAll('input[type=password]').length>0}catch(e){return false}})()") { res ->
        if (res != "true" || !valid() || tab.fillPrompted) return@evaluateJavascript
        tab.fillPrompted = true
        onIo(BrowserIo.vault, work = { PasswordVault.forHost(applicationContext, host) }) { creds ->
            if (!valid() || !canPrompt(w, navigation) || creds.isEmpty()) return@onIo
            fun fillWith(cred: Credential) {
                if (!valid()) return
                val dialog = AlertDialog.Builder(this).setTitle("Fill password?")
                .setMessage("Use saved login for ${cred.site} (${loginLabel(cred.username)})?")
                .setPositiveButton("Fill") { _, _ ->
                    // The tab may have navigated while the dialog was open: check again.
                    if (!valid()) {
                        toast("Page changed, password not filled")
                        return@setPositiveButton
                    }
                    // Assign through the prototype setter: a direct el.value = x is
                    // recorded by React's value tracker, which then drops the event.
                    val js = "(function(){try{if(location.protocol!=='https:'||location.host.toLowerCase()!==${JSONObject.quote(host)})return;var p=document.querySelector('input[type=password]');if(!p||!p.getClientRects().length)return;var u=(p.form||document).querySelector('input[type=email],input[type=text],input[name*=user i],input[autocomplete=username]');var set=function(el,v){try{Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(el,v)}catch(e){el.value=v}};var fire=function(el){el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}))};if(u)set(u,${JSONObject.quote(cred.username)});set(p,${JSONObject.quote(cred.password)});if(u)fire(u);fire(p);}catch(e){}})()"
                    w.evaluateJavascript(js, null)
                }.setNegativeButton("Not now", null).create()
                tab.showLoginDialog(dialog)
            }
            if (creds.size == 1) fillWith(creds.first())
            else tab.showLoginDialog(AlertDialog.Builder(this).setTitle("Choose account")
                .setItems(creds.map { loginLabel(it.username) }.toTypedArray()) { _, i ->
                    fillWith(creds[i])
                }.setNegativeButton("Not now", null).create())
        }
    }
}

internal fun MainActivity.handlePickerCancel(w: WebView, token: String) {
    val st = liveTab(w) ?: return
    if (w !== web || !st.pickerActive || token.isEmpty() || token != st.pickerToken) {
        ZLog.w("MainActivity", "Rejected ZeroPicker.cancel with invalid token")
        return
    }
    st.pickerActive = false
    st.pickerToken = null
}

internal fun MainActivity.handlePickerSave(w: WebView, selector: String, token: String) {
    val st = liveTab(w) ?: return
    val navigation = st.navigation
    if (w !== web || !st.page || st.localPage || st.incognito || st.failedNavigation ||
        st.pageUrl != w.url || !st.pickerActive || token.isEmpty() || token != st.pickerToken) {
        ZLog.w("MainActivity", "Rejected ZeroPicker.save with invalid token")
        return
    }
    st.pickerActive = false
    st.pickerToken = null
    val clean = selector.trim()
    if (clean.length > 500 || !AbpFilters.validSelector(clean)) {
        toast("Unable to save this selector. Choose another element.")
        return
    }
    val host = currentHostOf(w).lowercase(Locale.ROOT)
    if (host.isEmpty()) { toast("Cannot determine site"); return }
    val rule = "$host##$clean"
    val accepted = AdBlock.appendCustomRule(this, rule) {
        if (!isCurrent(w, navigation)) return@appendCustomRule
        // Reapply cosmetic rules in place, including when the rule was already
        // saved. Reloading would discard form edits or repeat a POST.
        if (SiteConfig.effective(this, host).adblock) {
            st.appliedFilters = ""
            injectPageTools(w, st.pageUrl)
            toast("Ad rule saved")
        } else toast("Rule saved. Ad blocking is off for this site.")
    }
    if (!accepted) toast("Unable to add rule. Check the custom filter limit.")
}

// JavascriptInterface methods run on WebView's bridge thread. Reject stale
// tokens before queuing UI work and validate ownership again on that thread.
internal class PickerBridge(private val owner: MainActivity, private val w: ZeroWebView) {
    @JavascriptInterface
    fun save(selector: String?, token: String?) {
        if (token?.length != 36 || token != w.tab.pickerToken || selector == null || selector.length !in 1..500) return
        owner.runOnUiThread { owner.handlePickerSave(w, selector, token) }
    }

    @JavascriptInterface
    fun cancel(token: String?) {
        if (token?.length != 36 || token != w.tab.pickerToken) return
        owner.runOnUiThread { owner.handlePickerCancel(w, token) }
    }
}

internal class PassBridge(private val owner: MainActivity, private val w: ZeroWebView) {
    @JavascriptInterface
    fun found(token: String?, user: String?, pass: String?) {
        if (token?.length != 36 || token != w.tab.passToken || (user?.length ?: 0) > 4096 ||
            pass == null || pass.length !in 1..16384) return
        owner.runOnUiThread { owner.handlePasswordFound(w, token, user.orEmpty(), pass) }
    }
}


/**
 * One video command at a time. videoCommand() runs it in the top document itself and
 * leaves it here for the frame that owns the fullscreen video, which reaches it through
 * VideoBridge.poll() (WebView's bridge thread) and acknowledges it when applied.
 */
internal object VideoCommand {
    const val SEEK = "seek"
    const val RATE = "rate"
    const val RESTORE = "restore"
    // A command no frame applied in time is dropped, so it cannot fire on a video later.
    private const val TTL = 1500L
    private var nextId = 0
    private var queued: String? = null
    private var queuedId = 0
    private var postedAt = 0L

    /** UI thread. Returns the command as JSON for the top document. */
    @Synchronized fun post(op: String, value: Double): JSONObject =
        JSONObject().put("id", ++nextId).put("op", op).put("value", value).also {
            queued = it.toString(); queuedId = nextId; postedAt = SystemClock.elapsedRealtime()
        }

    @Synchronized fun poll(): String {
        val c = queued ?: return ""
        if (SystemClock.elapsedRealtime() - postedAt > TTL) { queued = null; return "" }
        return c
    }

    @Synchronized fun ack(id: Int) {
        if (queuedId == id) queued = null
    }

    @Synchronized fun clear() { queued = null }
}

internal class VideoBridge {
    @JavascriptInterface
    fun poll(): String = VideoCommand.poll()

    @JavascriptInterface
    fun ack(id: Int) = VideoCommand.ack(id)
}
