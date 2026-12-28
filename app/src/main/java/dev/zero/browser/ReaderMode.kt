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

internal fun MainActivity.toggleReader() {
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

internal fun MainActivity.doReader() {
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

internal fun MainActivity.escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

