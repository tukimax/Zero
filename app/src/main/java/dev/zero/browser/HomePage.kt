package dev.zero.browser

import android.content.Context
import androidx.webkit.WebViewAssetLoader
import java.io.File
import java.net.URLEncoder

internal const val ASSET_HOST = "appassets.androidplatform.net"
const val HOME_URL = "https://$ASSET_HOST/"

fun Context.userFilesDir(): File = File(filesDir, "user").also { it.mkdirs() }

private val userFontName = Regex("font_[a-zA-Z0-9_-]{1,100}\\.(ttf|otf)", RegexOption.IGNORE_CASE)
private val hexColor = Regex("#[0-9a-fA-F]{6}")
internal fun isUserFont(path: String): Boolean = userFontName.matches(path)

fun Context.zeroAssetLoader(): WebViewAssetLoader = WebViewAssetLoader.Builder()
    .setDomain(ASSET_HOST)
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
        val logoType = p.prefString("logo_type", "Default")
        val logoHeight = p.prefInt("logo_height", 72).coerceIn(16, 256)
        val logoWidth = p.prefString("logo_width", "Adaptive")
            .takeIf { it in setOf("48px", "72px", "96px") } ?: "Adaptive"
        val logoRadius = p.prefInt("logo_radius", 50).coerceIn(0, 100)
        val searchRadius = p.prefInt("search_radius", 100).coerceIn(0, 100)
        val searchOpacity = p.prefInt("search_opacity", 0).coerceIn(0, 100)
        val searchBorderWidth = p.prefInt("search_border_width", 1).coerceIn(0, 8)
        val searchBorderOpacity = p.prefInt("search_border_opacity", 24).coerceIn(0, 100)
        val searchStyle = p.prefString("search_style", "Rectangle")
        val bgColor = p.prefString("bg_color", "#FFFFFF").takeIf { it.matches(hexColor) } ?: "#FFFFFF"
        val bgImage = p.prefString("bg_image", "")
        val favWidth = p.prefInt("fav_width", 48).coerceIn(16, 256)
        val favHeight = p.prefString("fav_height", "Adaptive").takeIf { it == "48px" || it == "64px" } ?: "Adaptive"
        val favRadius = p.prefInt("fav_radius", 100).coerceIn(0, 100)
        val favStyle = p.prefString("fav_style", "Icon first")
        val favColor = p.prefString("fav_color", "Colorful")
        val barEffect = p.prefString("bar_effect", "Transparent")
        val searchShow = p.prefBool("search_show", true)
        val customCss = p.prefString("custom_css", "").take(64000).replace("</style", "<\\/style", ignoreCase = true)

        val db = Db(c)
        val favs = try { db.list("b", limit = 8, fav = true) } finally { db.close() }

        val bgFile = File(c.userFilesDir(), bgImage)
        val bgCss = if (bgImage.startsWith("home_bg") && bgFile.name == bgImage && bgFile.isFile) {
            "background-image:url('${HOME_URL}user/${URLEncoder.encode(bgImage, "UTF-8")}?v=${bgFile.lastModified()}');"
        } else ""
        val searchBg = when (barEffect) {
            "Solid" -> "#FFFFFF"
            "Blur" -> "rgba(255,255,255,${(searchOpacity.coerceAtLeast(35)) / 100.0})"
            else -> "rgba(255,255,255,${searchOpacity / 100.0})"
        }
        val blur = if (barEffect == "Blur") "backdrop-filter:blur(16px);-webkit-backdrop-filter:blur(16px);" else ""
        val radius = if (searchStyle == "Pill") "999px" else "${searchRadius * 26 / 100}px"
        val favHeightCss = if (favHeight == "Adaptive") "auto" else esc(favHeight)
        val favTileRadius = "$favRadius%"
        val favMaxHeight = if (favHeightCss == "auto") "none" else favHeightCss

        val favHtml = StringBuilder()
        if (favs.isNotEmpty()) {
            favHtml.append("<div class=\"favorites\">")
            for (e in favs) {
                val address = siteUri(e.url)
                val host = address?.webHost ?: e.title
                val letter = (e.title.trim().firstOrNull() ?: host.firstOrNull() ?: '?').uppercaseChar().toString()
                val tileBg = if (favColor == "Monochrome") "#2F5BEA" else "hsl(${hue(host)}, 65%, 52%)"
                val site = c.favoriteIconData(e.id) ?: c.faviconData(e.url)
                val tile = if (site == null) "<div class=\"fav-icon\" style=\"background:$tileBg\">${esc(letter)}</div>"
                    else "<div class=\"fav-icon\" style=\"background:#f2f2f2\"><img src=\"$site\" width=\"55%\"></div>"
                val title = "<div class=\"fav-title\">${esc(e.title.take(256))}</div>"
                val inner = if (favStyle == "Text first") title + tile else tile + title
                if (interactive && address != null) {
                    favHtml.append("<a class=\"fav\" href=\"${esc(address.toString())}\">$inner</a>")
                } else {
                    favHtml.append("<div class=\"fav\">$inner</div>")
                }
            }
            favHtml.append("</div>")
        }

        val click = if (interactive) "href=\"${HOME_URL}search\" aria-label=\"Search\"" else ""
        val searchHtml = if (searchShow) """
            <a class="search" style="border-radius:$radius;background:$searchBg;border:${searchBorderWidth}px solid rgba(0,0,0,${searchBorderOpacity / 100.0});$blur" $click></a>
        """.trimIndent() else ""

        val logoStyle = if (logoType == "Minimal") {
            "background:transparent;color:#2F5BEA;border:3px solid #2F5BEA;"
        } else "background:#2F5BEA;color:#fff;"

        return """<!DOCTYPE html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;padding:0;min-height:100%;}
body{min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;
  font-family:-apple-system,Roboto,'Segoe UI',sans-serif;color:#222;
  background-color:${esc(bgColor)};$bgCss background-size:cover;background-position:center;background-attachment:fixed;
  padding:24px 18px 220px;}
.logo{width:${if (logoWidth == "Adaptive") "${logoHeight}px" else esc(logoWidth)};height:${logoHeight}px;border-radius:${logoRadius}%;display:flex;align-items:center;justify-content:center;
  font-size:${(logoHeight * 0.48).toInt()}px;font-weight:800;letter-spacing:-2px;$logoStyle }
.search{width:100%;max-width:520px;height:52px;display:flex;align-items:center;gap:10px;padding:0 18px;margin-top:22px;cursor:pointer;font-size:15px;color:#888}
.search svg{flex:0 0 auto}
.favorites{display:flex;flex-wrap:wrap;justify-content:flex-start;gap:18px 14px;margin-top:28px;padding:0 8px;max-width:520px;width:100%}
.fav{display:flex;flex-direction:column;align-items:center;gap:8px;width:${favWidth + 20}px;min-height:$favHeightCss;text-decoration:none;color:#333;font-size:12px}
.fav-icon{width:${favWidth}px;height:${favWidth}px;max-height:$favMaxHeight;border-radius:${favTileRadius};display:flex;align-items:center;justify-content:center;color:#fff;font-weight:700;font-size:${(favWidth * 0.4).toInt()}px;box-shadow:0 4px 12px rgba(0,0,0,.12)}
.fav-title{text-align:center;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;width:100%}
.empty{margin-top:28px;color:#999;font-size:13px;text-align:center;max-width:320px;line-height:1.5}
$customCss
</style></head>
<body>
  <div class="logo"><svg viewBox="30 30 48 48" width="70%" height="70%"><path fill="currentColor" d="M34,34H74V43L49,65H74V74H34V65L59,43H34Z"/></svg></div>
  $searchHtml
  $favHtml
</body></html>"""
    }
}
