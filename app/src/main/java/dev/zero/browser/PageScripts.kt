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

internal fun MainActivity.loadUrlWithHeaders(w: WebView, url: String) {
    val headers = HashMap<String, String>()
    if (prefs.prefBool("dnt", true)) headers["DNT"] = "1"
    if (prefs.prefBool("gpc", false)) headers["Sec-GPC"] = "1"
    if (headers.isEmpty()) w.loadUrl(url) else w.loadUrl(url, headers)
}

internal fun MainActivity.buildDocumentJs(): String {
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

internal fun MainActivity.fontCss(): String {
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

internal fun MainActivity.refreshDocumentScripts(w: WebView) {
    scriptHandlers[w]?.forEach { try { it.remove() } catch (err: Exception) { ZLog.w("MainActivity", "Error in refreshDocumentScripts", err) } }
    scriptHandlers[w]?.clear()
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    val js = buildDocumentJs()
    if (js.isEmpty()) return
    try {
        val h = WebViewCompat.addDocumentStartJavaScript(w, js, setOf("*"))
        scriptHandlers.getOrPut(w) { mutableListOf() }.add(h)
    } catch (err: Throwable) { ZLog.w("MainActivity", "Error in refreshDocumentScripts", err) }
}

internal fun MainActivity.applySiteSettings(w: WebView, host: String?) {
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
    } catch (err: Throwable) { ZLog.w("MainActivity", "Error in applySiteSettings", err) }
}

internal fun MainActivity.applyDarkModeCss(js: StringBuilder, night: Boolean) {
    val invert = "html{filter:invert(92%) hue-rotate(180deg)}img,video,picture,canvas,svg,iframe{filter:invert(100%) hue-rotate(180deg)}"
    // Only light pages are inverted: inverting a dark site would turn it white.
    js.append("try{var s=document.getElementById('zero-night');if(s){s.remove()}if(").append(night).append("){")
        .append("var bg=function(e){while(e&&e.nodeType===1){var m=getComputedStyle(e).backgroundColor.match(/[\\d.]+/g);")
        .append("if(m&&!(m.length>3&&+m[3]<0.5))return(0.299*m[0]+0.587*m[1]+0.114*m[2])/255;e=e.parentElement}return null};")
        .append("var l=bg(document.elementFromPoint(innerWidth/2,innerHeight/2)||document.body);if(l===null)l=bg(document.body);")
        .append("if(l===null||l>0.5){s=document.createElement('style');s.id='zero-night';s.textContent=")
        .append(JSONObject.quote(invert))
        .append(";(document.head||document.documentElement).appendChild(s)}}}catch(e){}\n")
}

internal fun MainActivity.injectPageTools(w: WebView, url: String) {
    val st = state(w)
    if (!st.page) return
    val host = try { Uri.parse(url).host ?: "" } catch (_: Exception) { "" }.ifEmpty { st.lastHost }
    val js = StringBuilder()
    applyDarkModeCss(js, prefs.prefBool("night_filter", false))
    // A desktop user-agent alone is not enough: pages with width=device-width stay in mobile layout.
    if (SiteConfig.effective(this, host.ifEmpty { null }).desktop) {
        js.append("try{var v=document.querySelector('meta[name=viewport]');if(!v){v=document.createElement('meta');v.name='viewport';(document.head||document.documentElement).appendChild(v)}if(v.content!=='width=1100')v.content='width=1100';}catch(e){}\n")
    }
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
        val token = st.passToken ?: UUID.randomUUID().toString().also { st.passToken = it }
        js.append("(function(){var __zt=").append(JSONObject.quote(token))
            .append(";try{if(window.top===window&&!window.__zeroPassHook){window.__zeroPassHook=1;document.addEventListener('submit',function(e){try{var f=e.target;if(!f||!f.querySelector)return;var p=f.querySelector('input[type=password]');if(!p||!p.value)return;var u=f.querySelector('input[type=email],input[type=text],input[name*=user i],input[autocomplete=username]');if(window.ZeroPass)window.ZeroPass.found(__zt,(u&&u.value)||'',p.value);}catch(x){}},true);}}catch(e){}})();\n")
    }
    if (js.isNotEmpty()) {
        try { w.evaluateJavascript("(function(){\n$js\n})();", null) } catch (e: Exception) { ZLog.w("MainActivity", "injectPageTools evaluateJavascript failed", e) }
    }
}

