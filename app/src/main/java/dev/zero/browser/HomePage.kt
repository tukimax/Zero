package dev.zero.browser

import android.content.Context
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import java.io.File
import java.net.URLEncoder

const val HOME_URL = "https://appassets.androidplatform.net/"

fun Context.userFilesDir(): File = File(filesDir, "user").also { it.mkdirs() }

fun Context.zeroAssetLoader(): WebViewAssetLoader = WebViewAssetLoader.Builder()
    .setDomain("appassets.androidplatform.net")
    .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
    .addPathHandler("/user/", WebViewAssetLoader.InternalStoragePathHandler(this, userFilesDir()))
    .build()

object HomePage {
    private fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")

    private fun hue(s: String): Int {
        var h = 0
        for (ch in s) h = (h * 31 + ch.code) and 0x7fffffff
        return h % 360
    }

    fun buildHtml(c: Context, interactive: Boolean = true): String {
        val p = c.zeroPrefs
        val logoType = p.getString("logo_type", "Default") ?: "Default"
        val logoHeight = p.getInt("logo_height", 72)
        val logoWidth = p.getString("logo_width", "Adaptive") ?: "Adaptive"
        val logoRadius = p.getInt("logo_radius", 50)
        val searchRadius = p.getInt("search_radius", 100)
        val searchOpacity = p.getInt("search_opacity", 0)
        val searchBorderWidth = p.getInt("search_border_width", 1)
        val searchBorderOpacity = p.getInt("search_border_opacity", 24)
        val searchStyle = p.getString("search_style", "Rectangle") ?: "Rectangle"
        val bgColor = p.getString("bg_color", "#FFFFFF") ?: "#FFFFFF"
        val bgImage = p.getString("bg_image", "") ?: ""
        val favWidth = p.getInt("fav_width", 48)
        val favHeight = p.getString("fav_height", "Adaptive") ?: "Adaptive"
        val favRadius = p.getInt("fav_radius", 100)
        val favStyle = p.getString("fav_style", "Icon first") ?: "Icon first"
        val favColor = p.getString("fav_color", "Colorful") ?: "Colorful"
        val barEffect = p.getString("bar_effect", "Transparent") ?: "Transparent"
        val searchShow = p.getBoolean("search_show", true)
        val customCss = p.getString("custom_css", "") ?: ""

        val db = Db(c)
        val favs = try { db.list("b", limit = 8, fav = true) } finally { db.close() }

        val bgFile = File(c.userFilesDir(), bgImage)
        val bgCss = if (bgImage.isNotEmpty() && bgFile.exists()) {
            "background-image:url('${HOME_URL}user/${URLEncoder.encode(bgImage, "UTF-8")}?v=${bgFile.lastModified()}');"
        } else ""
        val searchBg = when (barEffect) {
            "Solid" -> "#FFFFFF"
            "Blur" -> "rgba(255,255,255,${(searchOpacity.coerceAtLeast(35)) / 100.0})"
            else -> "rgba(255,255,255,${searchOpacity / 100.0})"
        }
        val blur = if (barEffect == "Blur") "backdrop-filter:blur(16px);-webkit-backdrop-filter:blur(16px);" else ""
        val radius = if (searchStyle == "Pill") "999px" else "$searchRadius%"
        val favHeightCss = if (favHeight == "Adaptive" || favHeight == "Adaptive") "auto" else favHeight
        val favTileRadius = "$favRadius%"
        val favFlexDir = if (favStyle == "Text first") "column-reverse" else "column"

        val favHtml = StringBuilder()
        if (favs.isEmpty()) {
            favHtml.append("<div class=\"empty\">Bookmark a page and mark it as favorite to show it here</div>")
        } else {
            favHtml.append("<div class=\"favorites\">")
            for (e in favs) {
                val host = try { android.net.Uri.parse(e.url).host ?: e.title } catch (_: Exception) { e.title }
                val letter = (e.title.trim().firstOrNull() ?: host.firstOrNull() ?: '?').uppercaseChar().toString()
                val tileBg = if (favColor == "Monochrome") "#2F5BEA" else "hsl(${hue(host)}, 65%, 52%)"
                val tile = "<div class=\"fav-icon\" style=\"background:$tileBg\">${esc(letter)}</div>"
                val title = "<div class=\"fav-title\">${esc(e.title)}</div>"
                val inner = if (favStyle == "Text first") title + tile else tile + title
                if (interactive) {
                    favHtml.append("<a class=\"fav\" href=\"${esc(e.url)}\">$inner</a>")
                } else {
                    favHtml.append("<div class=\"fav\">$inner</div>")
                }
            }
            favHtml.append("</div>")
        }

        val click = if (interactive) "onclick=\"if(window.ZeroHome)ZeroHome.search();\"" else ""
        val searchHtml = if (searchShow) """
            <div class="search" style="border-radius:$radius;background:$searchBg;border:${searchBorderWidth}px solid rgba(0,0,0,${searchBorderOpacity / 100.0});$blur" $click>
              <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path fill="#777" d="M9.5 3a6.5 6.5 0 1 0 4.03 11.6l4.43 4.44 1.42-1.42-4.44-4.43A6.5 6.5 0 0 0 9.5 3zm0 2a4.5 4.5 0 1 1 0 9 4.5 4.5 0 0 1 0-9z"/></svg>
              <span>Search or type URL</span>
            </div>
        """.trimIndent() else ""

        val logoStyle = if (logoType == "Minimal") {
            "background:transparent;color:#2F5BEA;border:3px solid #2F5BEA;"
        } else "background:linear-gradient(135deg,#2F5BEA,#6F8DE0);color:#fff;"

        return """<!DOCTYPE html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;padding:0;min-height:100%;}
body{min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;
  font-family:-apple-system,Roboto,'Segoe UI',sans-serif;color:#222;
  background-color:${esc(bgColor)};$bgCss background-size:cover;background-position:center;background-attachment:fixed;
  padding:24px 20px 90px;}
.logo{width:${if (logoWidth == "Adaptive") "${logoHeight}px" else logoWidth};height:${logoHeight}px;border-radius:${logoRadius}%;display:flex;align-items:center;justify-content:center;
  font-size:${(logoHeight * 0.48).toInt()}px;font-weight:800;letter-spacing:-2px;$logoStyle box-shadow:0 8px 24px rgba(47,91,234,.22);}
.search{width:100%;max-width:520px;height:52px;display:flex;align-items:center;gap:10px;padding:0 18px;margin-top:22px;cursor:pointer;font-size:15px;color:#888}
.search svg{flex:0 0 auto}
.favorites{display:flex;flex-wrap:wrap;justify-content:center;gap:18px 22px;margin-top:28px;max-width:520px;width:100%}
.fav{display:flex;flex-direction:${favFlexDir};align-items:center;gap:8px;width:${favWidth + 20}px;min-height:${if (favHeightCss == "auto") "auto" else favHeightCss};text-decoration:none;color:#333;font-size:12px}
.fav-icon{width:${favWidth}px;height:${if (favHeightCss == "auto") favWidth else "${favWidth}"}px;max-height:${if (favHeightCss == "auto") "none" else favHeightCss};border-radius:${favTileRadius};display:flex;align-items:center;justify-content:center;color:#fff;font-weight:700;font-size:${(favWidth * 0.4).toInt()}px;box-shadow:0 4px 12px rgba(0,0,0,.12)}
.fav-title{text-align:center;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;width:100%}
.empty{margin-top:28px;color:#999;font-size:13px;text-align:center;max-width:320px;line-height:1.5}
$customCss
</style></head>
<body>
  <div class="logo">Z</div>
  $searchHtml
  $favHtml
</body></html>"""
    }
}
