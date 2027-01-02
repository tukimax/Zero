package dev.zero.browser

import android.net.Uri
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

internal fun MainActivity.loadUrlWithHeaders(w: WebView, url: String) {
    val headers = HashMap<String, String>()
    if (prefs.prefBool("dnt", true)) headers["DNT"] = "1"
    if (prefs.prefBool("gpc", false)) headers["Sec-GPC"] = "1"
    if (headers.isEmpty()) w.loadUrl(url) else w.loadUrl(url, headers)
}

private fun MainActivity.buildDocumentJs(): String {
    val sb = StringBuilder("(function(){if(!/^https?:$/.test(location.protocol)||location.hostname==='appassets.androidplatform.net')return;\n")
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
    // Off by default: it restyles collapsible panels on every page.
    if (prefs.prefBool("expand_content", false)) {
        sb.append("try{window.addEventListener('DOMContentLoaded',function(){setTimeout(function(){try{var els=document.querySelectorAll('article,main,section,[class*=content],[class*=article],[class*=post]');for(var i=0;i<els.length&&i<250;i++){var e=els[i];var cs=getComputedStyle(e);if(((cs.maxHeight&&cs.maxHeight!=='none')||cs.overflow==='hidden')&&((e.textContent||'').length>300)){e.style.maxHeight='none';e.style.overflow='visible';}}}catch(e){}},900)});}catch(e){}\n")
    }
    val fontCss = fontCss()
    if (fontCss.isNotEmpty()) {
        sb.append("try{window.addEventListener('DOMContentLoaded',function(){try{var s=document.createElement('style');s.id='zero-font';s.textContent=")
            .append(JSONObject.quote(fontCss)).append(";document.documentElement.appendChild(s)}catch(e){}});}catch(e){}\n")
    }
    return sb.append("})();").toString()
}

internal fun MainActivity.injectDocumentFallback(w: WebView, host: String) {
    val tab = liveTab(w) ?: return
    if (tab.localPage || tab.failedNavigation || !w.settings.javaScriptEnabled) return
    w.evaluateJavascript(buildDocumentJs(), null)
    if (!tab.incognito) for (s in Scripts.enabled(this)) {
        if (Scripts.matches(s, host)) w.evaluateJavascript(Scripts.wrapped(s), null)
    }
}

internal fun MainActivity.fontCss(): String {
    val font = prefs.prefString("font", "")
    if (font.isEmpty()) return ""
    val family: String
    var face = ""
    when {
        font == "serif" -> family = "serif"
        font == "sans" -> family = "sans-serif"
        font == "mono" -> family = "monospace"
        font.startsWith("custom:") -> {
            val path = font.removePrefix("custom:")
            if (!isUserFont(path)) return ""
            val fmt = if (path.endsWith(".otf", true)) "opentype" else "truetype"
            face = "@font-face{font-family:'ZeroCustom';src:url('${HOME_URL}user/${Uri.encode(path)}') format('$fmt');font-display:swap;}"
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
    fun register(js: String, origins: Set<String>) {
        if (origins.isEmpty()) return
        try {
            val h = WebViewCompat.addDocumentStartJavaScript(w, js, origins)
            scriptHandlers.getOrPut(w) { mutableListOf() }.add(h)
        } catch (_: RuntimeException) { ZLog.w("Scripts", "Unable to register document script") }
    }
    register(buildDocumentJs(), setOf("*"))
    register(VIDEO_BRIDGE_JS, setOf("*"))
    // A syntax error in one script must not disable the privacy controls or other scripts.
    if (!state(w).incognito && !scriptHandlers[w].isNullOrEmpty()) for (s in Scripts.enabled(this)) {
        register(Scripts.wrapped(s), Scripts.origins(s))
    }
}

internal fun MainActivity.isOnWifi(): Boolean = try {
    val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
} catch (_: Exception) { false }

internal fun MainActivity.applyFormPolicy(w: WebView, st: TabState) {
    val privateForms = !st.page || st.incognito || st.localPage || st.openingSavedId != null || st.insecure || st.failedNavigation ||
        SiteConfig.allowSsl(this) || !prefs.prefBool("save_passwords", true)
    if (Build.VERSION.SDK_INT >= 26) {
        w.importantForAutofill = if (privateForms) android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            else android.view.View.IMPORTANT_FOR_AUTOFILL_AUTO
    } else {
        @Suppress("DEPRECATION")
        w.settings.saveFormData = !privateForms
    }
}

internal fun MainActivity.applySiteSettings(w: WebView, host: String?) {
    val st = liveTab(w) ?: return
    val sc = SiteConfig.effective(this, host?.ifEmpty { null })
    val s = w.settings
    applyFormPolicy(w, st)
    s.javaScriptEnabled = sc.js && !host.isNullOrBlank() && !st.localPage
    s.javaScriptCanOpenWindowsAutomatically = sc.popups == "Allow"
    // First-party cookie policy belongs to the profile, third-party policy to the view.
    // This function runs several times per navigation and every setter is a
    // synchronous IPC, so only push a value that actually changed.
    val thirdParty = sc.cookies && !st.incognito && !(w as ZeroWebView).noCookies &&
        !prefs.prefBool("site_cookies_3p", false)
    if (st.appliedThirdParty != thirdParty) try {
        cookieManagerFor(w).setAcceptThirdPartyCookies(w, thirdParty)
        st.appliedThirdParty = thirdParty
    } catch (err: Exception) { ZLog.w("MainActivity", "Error applying cookie setting", err) }
    s.blockNetworkImage = !(st.localImages ?: sc.images) || (sc.imagesWifiOnly && !isOnWifi())
    s.textZoom = (st.localZoom ?: sc.textZoom).coerceIn(50, 200)
    val agent = SiteConfig.userAgentString(this, host, st.localDesktop)
    if (agent != st.appliedAgent && agent.length <= 4096 && agent.all { it.code in 32..126 }) {
        if (agent != s.userAgentString) s.userAgentString = agent
        st.appliedAgent = agent
    }
    val forceDark = prefs.prefBool("force_dark", false)
    if (st.appliedDark != forceDark) try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, forceDark)
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            WebSettingsCompat.setForceDark(s, if (forceDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF)
        } else if (Build.VERSION.SDK_INT >= 29) {
            @Suppress("DEPRECATION")
            s.forceDark = if (forceDark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }
        st.appliedDark = forceDark
    } catch (err: RuntimeException) { ZLog.w("MainActivity", "Dark mode unavailable", err) }
}

internal fun MainActivity.applyDarkModeCss(js: StringBuilder, night: Boolean) {
    // Sampling the page background costs a layout pass on every load. With the
    // filter off, only remove any style left from an earlier toggle.
    if (!night) {
        js.append("try{var s=document.getElementById('zero-night');if(s)s.remove()}catch(e){}\n")
        return
    }
    val dim = prefs.prefInt("night_dim", 20).coerceIn(0, 80)
    val bright = (100 - dim) / 100.0
    val invert = "html{filter:invert(92%) hue-rotate(180deg) brightness($bright)}img,video,picture,canvas,svg,iframe{filter:invert(100%) hue-rotate(180deg)}"
    // Only light pages are inverted: inverting a dark site would turn it white.
    // Detection samples the page background at many points (skipping media
    // elements) and votes, instead of trusting a single center point, which
    // misreads dark sites whose center happens to be a poster/card.
    // Decide once per document and remember it: re-running detection after
    // the invert is applied samples inverted colors, flips the decision,
    // and the page flickers light/dark on every re-injection.
    js.append("try{if(window.__zeroNight===undefined||(window.__zeroNight===0&&")
        .append(if (night) "1" else "0")
        .append(")){window.__zeroNight=").append(if (night) "1" else "0").append(";")
        .append("var lum=function(c){var m=c&&c.match(/[\\d.]+/g);if(!m||(m.length>3&&+m[3]<0.5))return null;return(0.299*m[0]+0.587*m[1]+0.114*m[2])/255};")
        .append("var bgOf=function(e){while(e&&e.nodeType===1){var l=lum(getComputedStyle(e).backgroundColor);if(l!==null)return l;e=e.parentElement}return null};")
        .append("var votes=[];var push=function(l,w){if(l!==null)for(var i=0;i<(w||1);i++)votes.push(l)};")
        // The page background outweighs a few bright content boxes.
        .append("push(bgOf(document.body),4);push(bgOf(document.documentElement),4);")
        .append("var meta=document.querySelector('meta[name=theme-color]');if(meta)push(lum(meta.content),2);")
        .append("for(var xi=1;xi<6;xi++)for(var yi=1;yi<6;yi++){var el=document.elementFromPoint(innerWidth*xi/6,innerHeight*yi/6);")
        .append("if(!el||/^(IMG|VIDEO|CANVAS|SVG|IFRAME|PICTURE)$/.test(el.tagName))continue;push(bgOf(el))}")
        .append("var dark=0,light=0;for(var i=0;i<votes.length;i++){if(votes[i]<0.35)dark++;else if(votes[i]>0.6)light++}")
        .append("window.__zeroNightDark=dark>0&&dark>=light;")
        .append("var apply=function(){var s=document.getElementById('zero-night');")
        .append("if(!window.__zeroNight){if(s)s.remove();return}")
        .append("if(window.__zeroNightDark){if(s)s.remove();")
        .append("return}")
        .append("if(!s){s=document.createElement('style');s.id='zero-night';s.textContent=")
        .append(JSONObject.quote(invert))
        .append(";(document.head||document.documentElement).appendChild(s)}};")
        .append("window.__zeroNightApply=apply;apply()}")
        .append("else{window.__zeroNight=").append(if (night) "1" else "0")
        .append(";if(window.__zeroNightApply)window.__zeroNightApply()}}catch(e){}\n")
}

internal fun MainActivity.injectPageTools(w: WebView, url: String) {
    val st = liveTab(w) ?: return
    if (!st.page || st.openingSavedId != null || st.failedNavigation || st.localPage || w.url != url || st.pageUrl != url ||
        !w.settings.javaScriptEnabled) return
    val host = siteUri(url)?.webHost ?: return
    val config = SiteConfig.effective(this, host)
    val night = prefs.prefBool("night_filter", false)
    val desktop = st.localDesktop ?: config.desktop
    val toolsKey = "$host:$night:${prefs.prefInt("night_dim", 20)}:${config.clipboard}:$desktop"
    val filterKey = "$url:${AdBlock.engineVersion}:${config.adblock}"
    if (st.appliedTools == toolsKey && st.appliedFilters == filterKey && st.appliedPassToken == st.passToken) return
    val js = StringBuilder()
    if (st.appliedTools != toolsKey) applyDarkModeCss(js, night)
    // Clipboard site setting: Allow (nothing), Block, or Ask first (confirm
    // once per page). Covers the async Clipboard API and copy/cut events.
    val clipMode = config.clipboard
    if (st.appliedTools != toolsKey && (clipMode == "Block" || clipMode == "Ask first")) {
        val ask = clipMode == "Ask first"
        js.append("try{if(!window.__zeroClip){window.__zeroClip=1;var ask=").append(ask).append(";")
            .append("var ok=function(){if(!ask)return false;if(window.__zeroClipOk===undefined)window.__zeroClipOk=confirm('Allow this site to use your clipboard?');return window.__zeroClipOk};")
            .append("var deny=function(){return Promise.reject(new DOMException('Clipboard blocked by site settings','NotAllowedError'))};")
            .append("if(navigator.clipboard){var c=navigator.clipboard;['writeText','readText','write','read'].forEach(function(m){if(c[m]){var orig=c[m].bind(c);try{Object.defineProperty(c,m,{value:function(){return ok()?orig.apply(null,arguments):deny()}})}catch(e){}}})}")
            .append("['copy','cut'].forEach(function(t){document.addEventListener(t,function(e){if(!ok()){e.preventDefault();e.stopPropagation()}},true)});")
            .append("}}catch(e){}\n")
    }
    // A desktop user-agent alone is not enough: pages with width=device-width stay in mobile layout.
    if (st.appliedTools != toolsKey && desktop) {
        js.append("try{var v=document.querySelector('meta[name=viewport]');if(!v){v=document.createElement('meta');v.name='viewport';(document.head||document.documentElement).appendChild(v)}if(v.content!=='width=1100')v.content='width=1100';}catch(e){}\n")
    }
    st.appliedTools = toolsKey
    if (st.appliedFilters != filterKey) {
        st.filterTask?.cancel(true)
        st.appliedFilters = filterKey
        val navigation = st.navigation
        if (!config.adblock) js.append("var s=document.getElementById('zero-ab');if(s)s.remove();\n")
        else st.filterTask = onIo(work = {
            val css = AdBlock.cosmetic(url, host, cache = !st.incognito)
            if (css.isEmpty()) "var s=document.getElementById('zero-ab');if(s)s.remove();"
            else "var s=document.getElementById('zero-ab');if(!s){s=document.createElement('style');s.id='zero-ab';" +
                "(document.head||document.documentElement).appendChild(s)}if(s.tagName==='STYLE')s.textContent=${JSONObject.quote(css)};"
        }) { code ->
            if (st.view === w && st.navigation == navigation && st.appliedFilters == filterKey &&
                w.url == url && !st.localPage && !st.failedNavigation && w.settings.javaScriptEnabled) {
                w.evaluateJavascript("(function(){try{$code}catch(e){}})()", null)
            }
        }
    }
    val token = st.passToken
    if (token != null && st.appliedPassToken != token && prefs.prefBool("save_passwords", true) &&
        !st.incognito && !st.insecure && !SiteConfig.allowSsl(this) && url.startsWith("https://")) {
        st.appliedPassToken = token
        val passJs = StringBuilder()
        passJs.append("(function(){var __zt=").append(JSONObject.quote(token))
            .append(";try{if(window.top===window&&!window.__zeroPassHook){window.__zeroPassHook=1;document.addEventListener('submit',__zCap,true);document.addEventListener('click',function(e){try{var b=e.target.closest&&e.target.closest('button[type=submit],input[type=submit]');if(b)__zCap({target:b.form||document});}catch(x){}},true);function __zCap(e){try{var f=e.target;if(!f||!f.querySelector)return;var p=f.querySelector('input[type=password]');if(!p||!p.value)return;var u=f.querySelector('input[type=email],input[type=text],input[name*=user i],input[autocomplete=username]');if(window.ZeroPass)window.ZeroPass.found(__zt,(u&&u.value)||'',p.value);}catch(x){}}}}catch(e){}})();\n")
        js.append(passJs)
    }
    if (js.isNotEmpty()) {
        try { w.evaluateJavascript("(function(){\n$js\n})();", null) } catch (e: Exception) { ZLog.w("MainActivity", "injectPageTools evaluateJavascript failed", e) }
    }
}

/**
 * The video a gesture acts on. A fullscreen iframe holds its video in its own frame,
 * so there is nothing to act on in this document. A video whose rate was replaced
 * comes first, so its restore finds it even when the page has several videos.
 */
internal const val VIDEO_FIND_JS = "function(){var f=document.fullscreenElement;if(f&&f.tagName==='IFRAME')return null;" +
    "if(f&&f.tagName==='VIDEO')return f;var v=null,p=null,l=f?f.querySelectorAll('video'):[];" +
    "if(!l.length)l=document.querySelectorAll('video');" +
    "for(var i=0;i<l.length;i++){if(l[i].__zRate!==undefined)return l[i];if(v===null)v=l[i];" +
    "if(p===null&&!l[i].paused&&l[i].getClientRects().length)p=l[i]}return p||v}"

/** Undoes a "rate" command: stops keeping the boosted rate, then puts the page's own back. */
internal const val VIDEO_RESTORE_JS = "function(v){v.__zBoost=undefined;" +
    "if(v.__zWatch){v.removeEventListener('ratechange',v.__zWatch);v.__zWatch=null}" +
    "if(v.__zRate!==undefined){v.playbackRate=v.__zRate;v.__zRate=undefined}}"

/**
 * Applies one VideoCommand to a video. A boosted rate is kept while it is held, for at most
 * four rate changes of the page, so a player with its own speed control still wins; a
 * watchdog restores the page's rate a minute later.
 */
internal const val VIDEO_APPLY_JS = "function(c,v){" +
    "if(c.op==='seek'){v.currentTime=Math.max(0,v.currentTime+c.value);return}" +
    "if(c.op==='restore'){($VIDEO_RESTORE_JS)(v);return}" +
    "if(c.op==='rate'){if(v.__zRate===undefined)v.__zRate=v.playbackRate;v.__zBoost=c.value;v.__zKeep=4;" +
    "if(!v.__zWatch){v.__zWatch=function(){if(v.__zBoost!==undefined&&v.playbackRate!==v.__zBoost&&v.__zKeep-->0)" +
    "v.playbackRate=v.__zBoost};" +
    "v.addEventListener('ratechange',v.__zWatch);" +
    "setTimeout(function(){if(v.__zBoost!==undefined)($VIDEO_RESTORE_JS)(v)},60000)}" +
    "v.playbackRate=c.value}}"

/**
 * Runs at document start in every frame. The top document receives each command through
 * evaluateJavascript, so only child frames poll, and only while they hold the fullscreen
 * element (or a rate they boosted that is still to be restored). Commands are JSON, never
 * eval'ed, so a page CSP cannot block them.
 */
internal const val VIDEO_BRIDGE_JS = "(function(){if(window.__zeroVideo)return;window.__zeroVideo=1;if(window.top===window)return;" +
    "var find=$VIDEO_FIND_JS,apply=$VIDEO_APPLY_JS,last=-1,boosted=false;" +
    "setInterval(function(){try{if(!window.ZeroVideo)return;var v=null,fs=!!document.fullscreenElement;" +
    "if(fs)v=find();else if(boosted){var l=document.querySelectorAll('video');" +
    "for(var i=0;i<l.length;i++)if(l[i].__zRate!==undefined){v=l[i];break}if(!v)boosted=false}" +
    "if(!v)return;var c=ZeroVideo.poll();if(!c)return;c=JSON.parse(c);if(!fs&&c.op!=='restore')return;" +
    "if(c.id!==last){last=c.id;if(c.op==='rate')boosted=true;else if(c.op==='restore')boosted=false;apply(c,v)}" +
    "ZeroVideo.ack(c.id)}catch(e){}},100)})()"
