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

internal fun MainActivity.longPress(w: WebView): Boolean {
    val hit = w.hitTestResult
    if (!state(w).page) {
        // Homepage: the only links are favorites (their icon makes it an image link).
        if (hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE && hit.type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return false
        val handler = Handler(Looper.getMainLooper()) { msg -> msg.data.getString("url")?.let { favoriteMenu(it) }; true }
        w.requestFocusNodeHref(handler.obtainMessage())
        return true
    }
    when (hit.type) {
        WebView.HitTestResult.SRC_ANCHOR_TYPE -> contextMenu(hit.extra, null)
        WebView.HitTestResult.IMAGE_TYPE -> contextMenu(null, hit.extra)
        WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
            val handler = Handler(Looper.getMainLooper()) { msg -> contextMenu(msg.data.getString("url"), hit.extra); true }
            w.requestFocusNodeHref(handler.obtainMessage())
        }
        else -> return false
    }
    return true
}

internal fun MainActivity.shareText(text: String) {
    try {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share"))
    } catch (err: Exception) { ZLog.w("MainActivity", "Error in shareText", err) }
}

internal fun MainActivity.copyText(text: String, msg: String = "Copied") {
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", text))
    toast(msg)
}

internal fun MainActivity.searchImageUrl(engine: String, image: String): String {
    val e = Uri.encode(image)
    return when (engine) {
        "Bing" -> "https://www.bing.com/images/searchbyimage/upload?cbir=sbi&imgurl=$e"
        "TinEye" -> "https://tineye.com/search?url=$e"
        "Yandex" -> "https://yandex.com/images/search?rpt=imageview&url=$e"
        "Baidu" -> "https://graph.baidu.com/details?isfromtusoupc=1&tn=pc&carousel=0&image=$e"
        "SauceNAO" -> "https://saucenao.com/search.php?url=$e"
        "IQDB" -> "https://iqdb.org/?url=$e"
        "3D IQDB" -> "https://3d.iqdb.org/?url=$e"
        "WhatAnime" -> "https://trace.moe/?url=$e"
        "Ascii2D" -> "https://ascii2d.net/search/url/$e"
        else -> "https://lens.google.com/uploadbyurl?url=$e"
    }
}

internal fun MainActivity.contextMenu(link: String?, image: String?) {
    val actions = mutableMapOf<String, () -> Unit>()
    val pageUrl = try { web.url } catch (_: Exception) { null } ?: currentHost()
    if (state(web).page) {
        actions["Page info"] = { pageInfo() }
        actions["Mark as ad"] = { startPicker() }
        actions["Picture mode"] = { showPageImages(image) }
        actions["Select text"] = { selectPageText() }
        actions["Scan QR code"] = { scanQr() }
    }
    if (link != null) {
        actions["Open in background"] = {
            val current = web; newTab(link); web = current; render()
        }
        actions["Open in new tab"] = { newTab(link) }
        actions["Copy link"] = { copyText(link, "Link copied") }
        actions["Copy link text"] = { copyText(link, "Link copied") }
        actions["Share"] = { shareText(link) }
    }
    if (image != null) {
        actions["View image"] = { newTab(image) }
        actions["Save image"] = { download(image, web.settings.userAgentString, null, null, pageUrl, true) }
        actions["Download image"] = { download(image, web.settings.userAgentString, null, null, pageUrl) }
        actions["Copy image"] = { copyText(image, "Image link copied") }
        actions["Share image"] = { shareText(image) }
        actions["Search by image"] = {
            val e = prefs.getString("image_search", "Google Lens") ?: "Google Lens"
            newTab(searchImageUrl(e, image))
        }
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = round(-1, 20); setPadding(0, dp(6), 0, dp(6))
    }
    lateinit var dialog: Dialog
    enabledContextItems().forEach { (name, icon) ->
        val action = actions[name]
        box.addView(label(name, 14.5f).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0); compoundDrawablePadding = dp(16)
            if (action == null) alpha = .35f else setOnClickListener { dialog.dismiss(); action() }
        }, -1, dp(44))
    }
    dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setContentView(ScrollView(this).apply { addView(box) })
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    dialog.show()
    dialog.window?.setLayout(dp(245), -2)
}

internal fun MainActivity.pageInfo() {
    if (!state(web).page) return
    val activity = this
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
    val title = try { web.title } catch (_: Exception) { null } ?: ""
    val url = try { web.url } catch (_: Exception) { null } ?: ""
    box.addView(label("$title\n$url", 14f).apply { maxLines = 4 }, -1, -2)
    fun link(name: String, onClick: () -> Unit) {
        box.addView(label(name, 13.5f).apply {
            setTextColor(ACCENT)
            setOnClickListener { onClick() }
        }, -1, dp(46))
    }
    link("View certificate") {
        val text = web.certificate?.let { "Issued to: ${it.issuedTo.cName}\nIssued by: ${it.issuedBy.cName}\nValid until: ${it.validNotAfterDate}" }
            ?: "No certificate information"
        AlertDialog.Builder(activity).setTitle("Certificate").setMessage(text).show()
    }
    link("View cookies") {
        val text = try { cookieManagerFor(web).getCookie(url) ?: "No cookies" } catch (_: Exception) { "No cookies" }
        AlertDialog.Builder(activity).setTitle("Cookies").setMessage(text).show()
    }
    link("Site settings") {
        val h = currentHost()
        if (h.isNotEmpty()) startActivityForResult(Intent(this, ScreenActivity::class.java).putExtra("title", "Site: $h").putExtra("host", h), 4)
    }
    sheet(box).window?.setGravity(Gravity.TOP)
}

internal fun MainActivity.showTabs() {
    val listView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
    lateinit var dialog: Dialog
    tabs.forEach { w ->
        val st = state(w)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = if (!st.page) (if (st.incognito) "Homepage (Incognito)" else "Homepage")
        else (try { w.title } catch (_: Exception) { null } ?: try { w.url } catch (_: Exception) { null } ?: "Tab")
        val name = label((if (st.incognito) "🕶 " else "") + title, 14.5f).apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END
            if (w === web) setTextColor(ACCENT)
            setOnClickListener { web = w; render(); dialog.dismiss() }
        }
        row.addView(name, LinearLayout.LayoutParams(0, dp(46), 1f))
        row.addView(icon(R.drawable.i_close) {
            dialog.dismiss()
            closeTab(w)
            if (tabs.isNotEmpty()) showTabs()
        }, dp(46), dp(46))
        listView.addView(row)
    }
    val addRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    addRow.addView(icon(R.drawable.i_plus) { dialog.dismiss(); newTab() }, -1, dp(46))
    listView.addView(addRow)
    dialog = sheet(ScrollView(this).apply { addView(listView) })
}

internal fun MainActivity.showMenu() {
    lateinit var dialog: Dialog
    val page = state(web).page
    val actions = hashMapOf<String, (() -> Unit)?>()
    actions["Night mode"] = { toggleNightFilter() }
    actions["Bookmarks"] = { library("b") }
    actions["History"] = { library("h") }
    actions["Downloads"] = { startActivity(Intent(this, DownloadsActivity::class.java)) }
    actions["Incognito mode"] = {
        if (state(web).incognito) {
            val normal = tabs.lastOrNull { !state(it).incognito }
            if (normal != null) { web = normal; render() } else newTab()
            toast("Incognito off")
        } else { newTab(incognito = true); toast("Incognito on") }
    }
    actions["Add bookmark"] = if (page) { { addBookmarkDialog() } } else null
    actions["Desktop site"] = if (page) { { toggleDesktop() } } else null
    actions["Resource sniffer"] = { screen("Resource sniffer") }
    actions["Reload"] = { if (page) web.reload() else loadHome(web) }
    actions["Settings"] = { screen("Settings") }
    actions["Find in page"] = if (page) { { findInPage() } } else null
    actions["Save"] = if (page) { { saveCurrentPage() } } else null
    actions["Saved pages"] = { library("s") }
    actions["Translate"] = if (page) { { translate() } } else null
    actions["View source"] = if (page) { { viewSource() } } else null
    actions["Full-screen"] = { toggleFullscreen() }
    actions["Show images"] = { toggleImages() }
    actions["User-agent"] = { screen("User-agent") }
    actions["Network log"] = { screen("Network log") }
    actions["Scan QR code"] = { scanQr() }
    actions["Add to home screen"] = if (page) { { addToHomeScreen() } } else null
    actions["Read aloud"] = if (page) { { readAloud() } } else null
    actions["Orientation"] = { orientationDialog() }
    actions["Ad blocking"] = { screen("Ad blocking") }
    actions["Mark as ad"] = if (page) { { startPicker() } } else null
    actions["Text size"] = { textSizeDialog() }
    actions["Clear data"] = { clearDataDialog() }
    actions["Share"] = if (page) { { try { web.url?.let { shareText(it) } } catch (err: Exception) { ZLog.w("MainActivity", "Error in showMenu", err) } } } else null
    actions["Customize menu"] = { screen("Customize menu") }
    actions["Reader mode"] = if (page) { { toggleReader() } } else null
    actions["Print"] = if (page) { { printPage() } } else null

    val desktopOn = page && SiteConfig.effective(this, currentHost()).desktop
    val incognitoOn = state(web).incognito
    val night = prefs.prefBool("night_filter", false)
    val items = orderedMenu().map { (name, icon) ->
        val shown = when {
            name == "Night mode" && night -> R.drawable.i_sun
            name == "Desktop site" && desktopOn -> R.drawable.i_phone
            name == "Incognito mode" && incognitoOn -> R.drawable.i_ghost_on
            else -> icon
        }
        Triple(if (name == "Night mode" && night) "Day mode" else name, shown, actions[name])
    }
    val width = resources.displayMetrics.widthPixels
    val pages = LinearLayout(this)
    items.chunked(10).forEach { chunk ->
        val grid = GridLayout(this).apply { columnCount = 5 }
        chunk.forEach { (name, icon, action) ->
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(ImageView(this).apply { setImageResource(icon) }, dp(30), dp(30))
            cell.addView(label(name, 10.5f).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.05f) }, -1, -2)
            if (action == null) cell.alpha = .35f
            cell.setOnClickListener { action?.let { dialog.dismiss(); it() } }
            grid.addView(cell, ViewGroup.LayoutParams(width / 5, dp(84)))
        }
        pages.addView(grid, width, -2)
    }
    val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(pages) }
    var currentPage = 0
    val dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
    fun drawDots() {
        dots.removeAllViews()
        for (i in 0 until pages.childCount) dots.addView(View(this).apply {
            background = round(if (i == currentPage) 0xFF999999.toInt() else 0xFFE0E0E0.toInt(), 4)
        }, LinearLayout.LayoutParams(dp(5), dp(5)).apply { setMargins(dp(2), 0, dp(2), 0) })
    }
    drawDots()
    var startX = -1f
    val swipe = View.OnTouchListener { _, e ->
        if (startX < 0 || e.action == MotionEvent.ACTION_DOWN) startX = e.rawX
        if (e.action == MotionEvent.ACTION_UP) {
            val moved = e.rawX - startX
            startX = -1f
            if (moved < -dp(40)) currentPage++ else if (moved > dp(40)) currentPage--
            currentPage = currentPage.coerceIn(0, pages.childCount - 1)
            drawDots()
            scroller.post { scroller.smoothScrollTo(currentPage * width, 0) }
            Math.abs(moved) > dp(40)
        } else false
    }
    scroller.setOnTouchListener(swipe)
    for (i in 0 until pages.childCount) (pages.getChildAt(i) as GridLayout).let { g ->
        for (j in 0 until g.childCount) g.getChildAt(j).setOnTouchListener(swipe)
    }
    val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, dp(6)) }
    content.addView(scroller)
    content.addView(dots, -1, dp(16))
    val foot = LinearLayout(this).apply { gravity = Gravity.END }
    foot.addView(icon(R.drawable.i_power) {
        wipe((prefs.getString("exit", "0000") ?: "0000").padEnd(5, '0'))
        finishAndRemoveTask()
    }, dp(64), dp(42))
    foot.addView(icon(R.drawable.i_down) { dialog.dismiss() }, dp(64), dp(42))
    content.addView(foot)
    dialog = sheet(content)
    if (night) {
        content.background = round(0xFF1F1F1F.toInt(), 24)
        val light = 0xFFD6D6D6.toInt()
        tintIcons(content, android.content.res.ColorStateList.valueOf(light))
        fun colorText(v: View) {
            if (v is TextView) v.setTextColor(light)
            if (v is ViewGroup) for (i in 0 until v.childCount) colorText(v.getChildAt(i))
        }
        colorText(content)
    }
}


internal fun MainActivity.addBookmarkDialog() {
    val pageUrl = try { web.url } catch (_: Exception) { null } ?: return
    val pageTitle = try { web.title } catch (_: Exception) { null } ?: pageUrl
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), 0) }
    val title = android.widget.EditText(this).apply { hint = "Title"; textSize = 14f; setSingleLine(); setText(pageTitle) }
    val url = android.widget.EditText(this).apply { hint = "URL"; textSize = 14f; setSingleLine(); setText(pageUrl) }
    var folder = ""
    val folderView = label("Root folder", 14f).apply { setPadding(dp(4), 0, 0, 0) }
    folderView.setOnClickListener {
        val saved = (prefs.getString("folders", "") ?: "").lines().map { it.trim() }
        val names = (listOf("Root folder") + (db.folders() + saved).filter { it.isNotEmpty() }.distinct()).toTypedArray()
        AlertDialog.Builder(this).setTitle("Folder").setItems(names) { _, i ->
            folder = if (i == 0) "" else names[i]
            folderView.text = names[i]
        }.show()
    }
    val homepage = android.widget.CheckBox(this).apply { text = "Add to homepage"; textSize = 13f }
    box.addView(title); box.addView(url)
    box.addView(folderView, -1, dp(48))
    box.addView(homepage)
    val dialog = AlertDialog.Builder(this).setTitle("Add bookmark").setView(box)
        .setPositiveButton("OK") { _, _ ->
            val u = url.text.toString().trim()
            if (u.isNotEmpty()) {
                val id = db.add("b", title.text.toString().ifBlank { u }, u, folder)
                if (homepage.isChecked) db.favorite(id)
                toast("Bookmark saved")
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    dialog.show()
}

internal fun MainActivity.favoriteMenu(href: String) {
    val entry = db.list("b", "", limit = 100000).firstOrNull { it.fav && it.url.trimEnd('/') == href.trimEnd('/') } ?: return
    iconMenu(listOf(
        Triple("Open in background", R.drawable.i_bgtab, { val current = web; newTab(entry.url); web = current; render() }),
        Triple("Open in new tab", R.drawable.i_newtab, { newTab(entry.url); Unit }),
        Triple("Sort", R.drawable.i_sort, { sortFavorite(entry.id) }),
        Triple("Edit", R.drawable.i_pencil, { editFavorite(entry) }),
        Triple("Delete", R.drawable.i_trash, { db.favorite(entry.id, false); loadHome(web) }),
        Triple("Copy link", R.drawable.i_link, { copyText(entry.url) }),
        Triple("Share", R.drawable.i_share, { shareText(entry.url) }),
        Triple("Customize menu", R.drawable.i_sliders, { screen("Customize context menu") })
    ))
}

private fun MainActivity.sortFavorite(id: Long) {
    AlertDialog.Builder(this).setTitle("Sort").setItems(arrayOf("Move to first", "Move to last")) { _, i ->
        db.setTime(id, if (i == 0) System.currentTimeMillis() else 0L)
        loadHome(web)
    }.show()
}

private fun MainActivity.editFavorite(entry: Entry) {
    val row = LinearLayout(this).apply { setPadding(dp(18), dp(8), dp(18), 0) }
    val image = android.widget.ImageView(this).apply {
        val site = favicon(entry.url)
        if (site != null) setImageBitmap(site) else setImageResource(R.drawable.i_star)
        setPadding(dp(10), dp(10), dp(10), dp(10)); background = round(0xFFF5F5F5.toInt(), 28)
    }
    val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
    val title = android.widget.EditText(this).apply { textSize = 14f; setSingleLine(); setText(entry.title) }
    val url = android.widget.EditText(this).apply { textSize = 14f; setSingleLine(); setText(entry.url) }
    fields.addView(title); fields.addView(url)
    row.addView(image, dp(48), dp(48))
    row.addView(fields, LinearLayout.LayoutParams(0, -2, 1f))
    val dialog = AlertDialog.Builder(this).setTitle("Edit favorite").setView(row)
        .setPositiveButton("OK") { _, _ ->
            val u = url.text.toString().trim()
            if (u.isNotEmpty()) { db.edit(entry.id, title.text.toString().ifBlank { u }, u, entry.folder); loadHome(web) }
        }
        .setNegativeButton("Cancel", null)
        .setNeutralButton("Delete") { _, _ -> db.favorite(entry.id, false); loadHome(web) }
        .create()
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    dialog.show()
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFB3303A.toInt())
}
