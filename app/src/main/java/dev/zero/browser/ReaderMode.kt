package dev.zero.browser

import android.app.AlertDialog

internal fun MainActivity.toggleReader() {
    val st = state(web)
    if (!st.page) return
    if (st.reader) {
        goBack()
        return
    }
    if (st.localPage || st.failedNavigation || !web.settings.javaScriptEnabled) {
        toast("Reader mode is unavailable on this page"); return
    }
    val target = web
    val navigation = st.navigation
    if (prefs.prefBool("reader_confirm", false)) {
        val dialog = AlertDialog.Builder(this).setTitle("Reader mode").setMessage("Show reader view for this page?")
            .setPositiveButton("Show") { _, _ -> if (isCurrent(target, navigation)) doReader() }.setNegativeButton("Cancel", null).create()
        showTabDialog(target, dialog)
    } else doReader()
}

internal fun MainActivity.doReader() {
    val target = web
    val st = state(target)
    val original = try { target.url } catch (_: Exception) { null } ?: return
    if (original != st.pageUrl || siteUri(original) == null || st.localPage ||
        st.failedNavigation || !target.settings.javaScriptEnabled) return
    val navigation = st.navigation
    val extract = """
        (function(){try{
          var scores=new Map(),ps=document.querySelectorAll('p,div,li,td,article,section,blockquote,pre,h1,h2,h3,h4'),best=null,score=0;
          for(var i=0;i<ps.length&&i<8000;i++){
            var p=ps[i],len=(p.textContent||'').trim().length;
            if(len<24||p.children.length>8||p.closest('form,nav,footer,aside,header,[hidden]')) continue;
            var parent=p.parentElement;
            for(var depth=0;parent&&depth<5;depth++,parent=parent.parentElement){
              var n=(scores.get(parent)||0)+len/(depth+1);
              scores.set(parent,n);
              if(n>score){score=n;best=parent;}
            }
          }
          var root=best||document.querySelector('article,main,[role=main]')||document.body;
          while(root&&root!==document.body&&root.parentElement&&(root.textContent||'').trim().length<((document.body.textContent||'').trim().length*0.6))root=root.parentElement;
          if(!root||(root.textContent||'').trim().length<150||root.innerHTML.length>600000)return null;
          var copy=root.cloneNode(true);
          copy.querySelectorAll('script,style,link,base,meta,form,input,textarea,iframe,object,embed,svg,nav,footer,aside,[hidden]').forEach(function(el){el.remove()});
          copy.querySelectorAll('img,picture,figure,video').forEach(function(el){el.remove()});
          var author=document.querySelector('meta[name=author]');
          return [(document.title||'').slice(0,2048),(author&&author.content||'').slice(0,512),
            copy.innerHTML,(copy.textContent||'').slice(0,100000)];
        }catch(e){return null}})()
    """.trimIndent()
    fun valid() = isCurrent(target, navigation) && target.url == original
    target.evaluateJavascript(extract) { result ->
        if (!valid()) return@evaluateJavascript
        if (result == null || !result.startsWith('[') || result.length > 1600000) {
            toast("Reader mode could not find readable content"); return@evaluateJavascript
        }
        onIo(work = {
            val fields = result.pageStrings(4, 600000)
            require(fields.size == 4 && fields[2].isNotBlank())
            val title = fields[0].take(2048).ifBlank { original }
            val byline = fields[1].take(512)
            val content = fields[2]
            val themeIdx = prefs.prefInt("reader_theme", 0).coerceIn(0, 4)
            val themes = arrayOf("#FFFFFF" to "#222222", "#F7F0E3" to "#3A2E1F", "#DDF5E3" to "#1F3A29", "#3A3A3A" to "#EDEDED", "#000000" to "#FFFFFF")
            val (bg, fg) = themes[themeIdx]
            val size = prefs.prefInt("reader_size", 17).coerceIn(12, 32)
            val customCss = prefs.prefString("reader_css", "").take(64000).replace("</style", "<\\/style", ignoreCase = true)
            val font = fontCss()
            val fontFamily = "-apple-system,Roboto,'Segoe UI',sans-serif"
            val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'; " +
                "img-src data: https:; font-src $HOME_URL; form-action 'none'\"><meta name='referrer' content='no-referrer'>" +
                "<base href=\"${escapeHtml(original)}\"><title>${escapeHtml(title)}</title><style>body{margin:0 auto;padding:24px 20px 48px;max-width:760px;background:$bg;color:$fg;font:${size}px/1.65 $fontFamily;word-wrap:break-word}" +
                "h1{font-size:1.6em;line-height:1.25;margin:0 0 8px}.meta{font-size:.78em;opacity:.65;margin-bottom:20px}" +
                "img,video,iframe{max-width:100%;height:auto;border-radius:8px}a{color:#2F5BEA}pre{overflow:auto;padding:12px;background:rgba(128,128,128,.12);border-radius:8px}" +
                "blockquote{margin:16px 0;padding:4px 16px;border-left:3px solid #2F5BEA;opacity:.9}" +
                ".content h1,.content h2,.content h3{line-height:1.3}" +
                font +
                "</style><style>$customCss</style></head><body><h1>${escapeHtml(title)}</h1>" +
                (if (byline.isNotEmpty()) "<div class='meta'>${escapeHtml(byline)}</div>" else "<div class='meta'>${escapeHtml(original)}</div>") +
                "<div class='content'>$content</div><hr><p class='meta'>Source: <a href='${escapeHtml(original)}'>${escapeHtml(original)}</a></p></body></html>"
            PageSnapshot(original, html.toByteArray(), readerText = fields[3].take(100000))
        }, failed = { if (valid()) toast("Reader mode failed") }) { snapshot ->
            if (valid()) loadSnapshot(target, snapshot)
        }
    }
}

internal fun MainActivity.escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

