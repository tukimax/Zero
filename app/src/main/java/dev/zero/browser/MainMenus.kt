package dev.zero.browser

import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.*
import android.webkit.WebView
import android.widget.*
import org.json.JSONObject
import java.util.Locale

internal fun MainActivity.longPress(w: WebView): Boolean {
    val hit = w.hitTestResult
    val navigation = state(w).navigation
    if (!state(w).page) {
        // Homepage: the only links are favorites (their icon makes it an image link).
        if (hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE && hit.type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return false
        val handler = Handler(Looper.getMainLooper()) { msg ->
            if (isCurrent(w, navigation)) msg.data.getString("url")?.let { favoriteMenu(it) }
            true
        }
        w.requestFocusNodeHref(handler.obtainMessage())
        return true
    }
    when (hit.type) {
        WebView.HitTestResult.SRC_ANCHOR_TYPE -> contextMenu(hit.extra, null)
        WebView.HitTestResult.IMAGE_TYPE -> contextMenu(null, hit.extra)
        WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
            val handler = Handler(Looper.getMainLooper()) { msg ->
                if (isCurrent(w, navigation)) contextMenu(msg.data.getString("url"), hit.extra)
                true
            }
            w.requestFocusNodeHref(handler.obtainMessage())
        }
        else -> return false
    }
    return true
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
    val owner = web
    val navigation = state(owner).navigation
    val tab = state(owner)
    val pageUrl = if (tab.localPage) null else owner.url
    if (state(web).page) {
        actions["Page info"] = { pageInfo() }
        if (!tab.localPage && !tab.incognito && !tab.failedNavigation && tab.openingSavedId == null &&
            owner.settings.javaScriptEnabled) actions["Mark as ad"] = { startPicker() }
        if (owner.settings.javaScriptEnabled) actions["Picture mode"] = { showPageImages(image) }
        if (owner.settings.javaScriptEnabled || tab.reader) actions["Select text"] = { selectPageText() }
        actions["Scan QR code"] = { scanQr() }
    }
    if (link != null && link.length <= 32768) {
        if (siteUri(link) != null) {
            actions["Open in background"] = { newTab(link, background = true) }
            actions["Open in new tab"] = { newTab(link) }
        }
        actions["Copy link"] = { copyText(link, "Link copied") }
        if (owner.settings.javaScriptEnabled) actions["Copy link text"] = {
            web.evaluateJavascript(
                "(function(){var list=document.links;for(var i=0;i<list.length&&i<5000;i++){" +
                "var a=list[i];if(a.href===${JSONObject.quote(link)})return (a.innerText||a.textContent||'').trim().slice(0,65536)}return ''})()") { res ->
                if (!isCurrent(owner, navigation)) return@evaluateJavascript
                val text = parseJsString(res)
                copyText(if (text.isNullOrEmpty()) link else text, "Link text copied")
            }
        }
        actions["Share"] = { shareText(link) }
    }
    if (image != null && siteUri(image) != null) {
        actions["View image"] = { newTab(image) }
        actions["Save image"] = { download(image, web.settings.userAgentString, null, null, pageUrl, true) }
        actions["Download image"] = { download(image, web.settings.userAgentString, null, null, pageUrl) }
        actions["Copy image"] = { copyText(image, "Image link copied") }
        actions["Share image"] = { shareText(image) }
        actions["Search by image"] = {
            val e = prefs.prefString("image_search", "Google Lens")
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
            if (action == null) alpha = .35f else setOnClickListener {
                dialog.dismiss()
                if (isCurrent(owner, navigation)) action()
            }
        }, -1, dp(44))
    }
    dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setContentView(ScrollView(this).apply { addView(box) })
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    if (!showTabDialog(owner, dialog)) return
    dialog.window?.setLayout(dp(245), -2)
}

internal fun MainActivity.pageInfo() {
    if (!state(web).page) return
    val activity = this
    val owner = web
    val navigation = state(owner).navigation
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
    val title = web.title.orEmpty().take(1024)
    val url = state(owner).location()
    box.addView(label("$title\n$url", 14f).apply { maxLines = 4 }, -1, -2)
    fun link(name: String, onClick: () -> Unit) {
        box.addView(label(name, 13.5f).apply {
            setTextColor(ACCENT)
            setOnClickListener { if (isCurrent(owner, navigation)) onClick() }
        }, -1, dp(46))
    }
    if (!state(owner).localPage) link("View certificate") {
        val text = web.certificate?.let { "Issued to: ${it.issuedTo.cName}\nIssued by: ${it.issuedBy.cName}\nValid until: ${it.validNotAfterDate}" }
            ?: "No certificate information"
        showTabDialog(owner, AlertDialog.Builder(activity).setTitle("Certificate").setMessage(text).create())
    }
    if (!state(owner).localPage && !state(owner).failedNavigation && !state(owner).insecure &&
        siteUri(url, true) != null) link("View cookies") {
        val manager = try { cookieManagerFor(owner) } catch (_: Exception) { return@link }
        onIo(work = { manager.getCookie(url)?.take(32768) ?: "No cookies" }) { text ->
            if (!pageVisible || !isCurrent(owner, navigation) || owner.url != url || state(owner).insecure) return@onIo
            val dialog = AlertDialog.Builder(activity).setTitle("Cookies").setMessage(text).create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            showTabDialog(owner, dialog)
        }
    }
    if (!state(owner).incognito && !state(owner).localPage) link("Site settings") {
        val h = currentHost()
        if (h.isNotEmpty()) startActivityForResult(Intent(this, ScreenActivity::class.java).putExtra("title", "Site: $h").putExtra("host", h), 4)
    }
    sheet(box).window?.setGravity(Gravity.TOP)
}

internal fun MainActivity.showTabs() {
    val listView = ListView(this).apply { divider = null; setPadding(0, dp(8), 0, dp(8)) }
    lateinit var dialog: Dialog
    val snapshot = tabs.toList()
    listView.addFooterView(icon(R.drawable.i_plus) { dialog.dismiss(); newTab() }.apply { minimumHeight = dp(46) })
    listView.adapter = object : BaseAdapter() {
        override fun getCount() = snapshot.size
        override fun getItem(position: Int) = snapshot[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val st = getItem(position)
            val row = convertView as? LinearLayout ?: LinearLayout(this@showTabs).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(context).apply { setPadding(dp(14), dp(10), dp(4), dp(10)) }, dp(46), dp(46))
                addView(label("", 14.5f).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0, dp(46), 1f))
                addView(icon(R.drawable.i_close) {}, dp(46), dp(46))
            }
            val fav = row.getChildAt(0) as ImageView
            fav.bindFavicon(if (st.page && !st.incognito) st.location() else null, R.drawable.i_globe_tab)
            (row.getChildAt(1) as TextView).apply {
                text = (if (st.incognito) "Incognito • " else "") + st.label()
                setTextColor(if (st.view === web) ACCENT else TEXT)
                setOnClickListener { if (selectTab(st)) dialog.dismiss() }
                setOnLongClickListener { tabMenu(st) { dialog.dismiss() }; true }
            }
            row.getChildAt(2).setOnClickListener {
                dialog.dismiss()
                if (st in tabs) closeTabs(listOf(st))
                if (tabs.isNotEmpty()) showTabs()
            }
            return row
        }
    }
    dialog = sheet(listView, secure = snapshot.any { it.incognito })
    listView.setSelection(snapshot.indexOf(state(web)).coerceAtLeast(0))
}

internal fun MainActivity.tabMenu(w: TabState, closeSheet: () -> Unit) {
    // No applicable items (single homepage tab): long-press does nothing.
    if (w !in tabs || (tabs.size == 1 && !w.page)) return
    val index = tabs.indexOf(w)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    lateinit var dialog: Dialog
    fun item(text: String, iconRes: Int, red: Boolean = false, action: () -> Unit) {
        box.addView(label(text, 14.5f).apply {
            if (red) setTextColor(0xFFC0392B.toInt())
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setCompoundDrawablesWithIntrinsicBounds(iconRes, 0, 0, 0)
            compoundDrawablePadding = dp(14)
            if (red) compoundDrawableTintList =
                android.content.res.ColorStateList.valueOf(0xFFC0392B.toInt())
            setOnClickListener { dialog.dismiss(); closeSheet(); action() }
        })
    }
    if (tabs.size > 1) item("Close all tabs", R.drawable.i_close_all, red = true) {
        closeTabs(tabs.toList())
    }
    if (tabs.size > 1) item("Close other tabs", R.drawable.i_close, red = true) {
        if (selectTab(w)) closeTabs(tabs.filter { it !== w })
    }
    if (index > 0) item("Close tabs to the top", R.drawable.i_up, red = true) {
        if (selectTab(w)) closeTabs(tabs.take(index))
    }
    if (index < tabs.size - 1) item("Close tabs to the bottom", R.drawable.i_down, red = true) {
        if (selectTab(w)) closeTabs(tabs.drop(index + 1))
    }
    if (w.page && w.sourceUrl == null) item("Duplicate tab", R.drawable.i_layers) {
        newTab(w.savedAddress ?: w.location(), w.incognito)
    }
    if (w.page) item("Copy link", R.drawable.i_link) {
        copyText(w.location(), "Link copied", sensitive = w.incognito)
    }
    dialog = AlertDialog.Builder(this).setView(box).create()
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    showTabDialog(web, dialog)
}

internal fun MainActivity.showMenu() {
    val owner = currentWebOrNull() ?: return
    val tab = state(owner)
    val url = tab.location()
    val navigation = tab.navigation
    if (tab.page && siteUri(url) != null) {
        onIo(work = {
            Db(applicationContext).use { db ->
                db.findByTypeUrl("b", url) ?: db.findByTypeUrl("b", if (url.endsWith('/')) url.dropLast(1) else "$url/")
            }
        }, failed = { if (isCurrent(owner, navigation)) showMenuContent(null) }) { entry ->
            if (isCurrent(owner, navigation)) showMenuContent(entry)
        }
    } else showMenuContent(null)
}

private fun MainActivity.showMenuContent(existingBookmark: Entry?) {
    lateinit var dialog: Dialog
    val owner = web
    val tab = state(owner)
    val navigation = tab.navigation
    val page = tab.page
    val online = page && !tab.localPage && !tab.failedNavigation && tab.openingSavedId == null
    val scriptable = online && owner.settings.javaScriptEnabled && owner.url == tab.pageUrl && siteUri(tab.pageUrl) != null
    val actions = hashMapOf<String, (() -> Unit)?>()
    actions["Night mode"] = { toggleNightFilter() }
    actions["Bookmarks"] = { library("b") }
    actions["History"] = { library("h") }
    actions["Downloads"] = { startActivity(Intent(this, DownloadsActivity::class.java)) }
    actions["Incognito mode"] = {
        if (state(web).incognito) {
            closeTabs(tabs.filter { it.incognito })
            toast("Incognito off")
        } else {
            newTab(incognito = true)
            if (state(web).incognito) toast("Incognito on")
        }
    }
    actions["Add bookmark"] = if (!page || tab.sourceUrl != null) null
        else if (existingBookmark != null) { { editBookmarkDialog(existingBookmark) } }
        else { { addBookmarkDialog() } }
    actions["Desktop site"] = if (online) { { toggleDesktop() } } else null
    if (!state(web).incognito) actions["Resource sniffer"] = { screen("Resource sniffer") }
    actions["Reload"] = { reloadPage() }
    actions["Settings"] = { screen("Settings") }
    actions["Find in page"] = if (page) { { findInPage() } } else null
    actions["Save"] = if (scriptable) { { saveCurrentPage() } } else null
    actions["Saved pages"] = { library("s") }
    actions["Translate"] = if (scriptable) { { translate() } } else null
    actions["View source"] = if (scriptable) { { viewSource() } } else null
    actions["Full-screen"] = { toggleFullscreen() }
    actions["Show images"] = { toggleImages() }
    actions["User-agent"] = { screen("User-agent") }
    if (!state(web).incognito) actions["Network log"] = { screen("Network log") }
    actions["Scan QR code"] = { scanQr() }
    actions["Add to home screen"] = if (page && tab.sourceUrl == null) { { addToHomeScreen() } } else null
    actions["Read aloud"] = if (tab.reader || scriptable) { { readAloud() } } else null
    actions["Orientation"] = { orientationDialog() }
    actions["Ad blocking"] = { screen("Ad blocking") }
    actions["Mark as ad"] = if (scriptable && !tab.incognito) { { startPicker() } } else null
    actions["Text size"] = { textSizeDialog() }
    actions["Clear data"] = { clearDataDialog() }
    actions["Share"] = if (page) { { shareText(tab.location()) } } else null
    actions["Customize menu"] = { screen("Customize menu") }
    actions["Reader mode"] = if (tab.reader || scriptable) { { toggleReader() } } else null
    val desktopOn = online && (tab.localDesktop ?: SiteConfig.effective(this, currentHost()).desktop)
    val incognitoOn = state(web).incognito
    val night = prefs.prefBool("night_filter", false)
    val items = orderedMenu().map { (name, icon) ->
        val shown = when {
            name == "Night mode" && night -> R.drawable.i_sun
            name == "Desktop site" && desktopOn -> R.drawable.i_phone
            name == "Incognito mode" && incognitoOn -> R.drawable.i_ghost_on
            name == "Add bookmark" && existingBookmark != null -> R.drawable.i_bookmark_added
            else -> icon
        }
        Triple(when {
            name == "Night mode" && night -> "Day mode"
            name == "Add bookmark" && existingBookmark != null -> "Bookmark added"
            else -> name
        }, shown, actions[name])
    }
    val width = resources.displayMetrics.widthPixels
    val pages = LinearLayout(this)
    items.chunked(10).ifEmpty { listOf(listOf(Triple("Settings", R.drawable.i_gear, actions["Settings"]))) }.forEach { chunk ->
        val grid = GridLayout(this).apply { columnCount = 5 }
        chunk.forEach { (name, icon, action) ->
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(ImageView(this).apply { setImageResource(icon) }, dp(30), dp(30))
            cell.addView(label(name, 10.5f).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.05f) }, -1, -2)
            if (action == null) cell.alpha = .35f
            cell.setOnClickListener { action?.let { dialog.dismiss(); if (isCurrent(owner, navigation)) it() } }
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
        dialog.dismiss()
        if (!isCurrent(owner, navigation)) return@icon
        persistTabs()
        exiting = true
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        cancelTranslation()
        tabs.forEach { tab -> tab.view?.let { cancelPageRequests(it); it.stopLoading() } }
        wipe(prefs.prefString("exit", "00000")) { ok ->
            if (!ok) toast("Some browsing data could not be cleared")
            if (!isDestroyed) finishAndRemoveTask()
        }
    }, dp(64), dp(42))
    foot.addView(icon(R.drawable.i_down) { dialog.dismiss() }, dp(64), dp(42))
    content.addView(foot)
    dialog = sheet(content)
    if (prefs.prefInt("toolbar_mode", 0) == 1) dialog.window?.setGravity(Gravity.TOP)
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


private fun MainActivity.changeBookmark(message: String? = null, action: (Db) -> Unit) {
    val owner = web
    val navigation = state(owner).navigation
    onIo(BrowserIo.writes, work = { Db(applicationContext).use(action) },
        failed = { toast("Unable to update bookmark") }) {
        if (message != null) toast(message)
        if (isCurrent(owner, navigation) && !state(owner).page) loadHome(owner)
    }
}

internal fun MainActivity.addBookmarkDialog(favorite: Boolean = false) = bookmarkDialog(null, favorite)

internal fun MainActivity.editBookmarkDialog(entry: Entry) = bookmarkDialog(entry)

private fun MainActivity.bookmarkDialog(existing: Entry?, favorite: Boolean = false) {
    val owner = web
    val pageUrl = existing?.url ?: state(owner).location()
    if (siteUri(pageUrl) == null) return
    val pageTitle = existing?.title ?: try { web.title } catch (_: Exception) { null } ?: pageUrl
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), 0) }
    val title = android.widget.EditText(this).apply {
        textSize = 14.5f; setSingleLine(); setText(pageTitle); background = null
        setPadding(0, dp(10), 0, dp(10))
    }
    val url = android.widget.EditText(this).apply {
        textSize = 14.5f; setSingleLine(); setText(pageUrl); background = null
        setPadding(0, dp(10), 0, dp(10))
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
    }
    var folder = existing?.folder ?: ""
    val folderView = label(folder.ifEmpty { "Root folder" }, 14.5f).apply {
        setPadding(0, dp(14), 0, dp(14))
    }
    folderView.setOnClickListener {
        onIo(work = {
            val saved = prefs.prefString("folders", "").lines().map { it.trim() }
            val folders = Db(applicationContext).use { it.folders() }
            (listOf("Root folder") + (folders + saved).filter { it.isNotEmpty() }.distinct()).toTypedArray()
        }) { names ->
            if (!folderView.isAttachedToWindow) return@onIo
            val picker = AlertDialog.Builder(this).setTitle("Folder").setItems(names) { _, i ->
                folder = if (i == 0) "" else names[i]
                folderView.text = names[i]
            }.create()
            showTabDialog(owner, picker)
        }
    }
    var toHomepage = existing?.fav ?: favorite
    val homeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(8))
    }
    val homeCircle = android.widget.ImageView(this)
    val homeLabel = label("Add to homepage", 14f)
    fun drawHome() {
        homeCircle.setImageResource(if (toHomepage) R.drawable.i_select_on else R.drawable.i_select_off)
        homeLabel.setTextColor(if (toHomepage) TEXT else 0xFF999999.toInt())
    }
    drawHome()
    homeRow.addView(homeCircle, dp(26), dp(26))
    homeRow.addView(homeLabel.apply { setPadding(dp(14), 0, 0, 0) })
    homeRow.setOnClickListener { toHomepage = !toHomepage; drawHome() }
    fun divider() = View(this).apply { setBackgroundColor(0xFFE3E3E3.toInt()) }
    box.addView(title); box.addView(divider(), -1, 1)
    box.addView(url); box.addView(divider(), -1, 1)
    box.addView(folderView); box.addView(divider(), -1, 1)
    box.addView(homeRow)
    val builder = AlertDialog.Builder(this)
        .setTitle(if (existing == null) "Add bookmark" else "Edit bookmark").setView(box)
        .setPositiveButton("OK") { _, _ ->
            val u = siteUri(url.text.toString().trim())?.toString()
            if (u == null) {
                toast("Invalid URL")
            } else {
                val name = title.text.toString().ifBlank { u }.take(4096)
                changeBookmark("Bookmark saved") { db ->
                    db.inTransaction {
                        if (existing == null) {
                            val id = db.add("b", name, u, folder)
                            if (toHomepage) db.favorite(id)
                        } else {
                            db.edit(existing.id, name, u, folder)
                            db.favorite(existing.id, toHomepage)
                        }
                    }
                }
            }
        }
        .setNegativeButton("Cancel", null)
    if (existing != null) builder.setNeutralButton("Delete") { _, _ ->
        changeBookmark("Bookmark deleted") { it.delete(existing.id, "b"); deleteFavoriteIcon(existing.id) }
    }
    val dialog = builder.create()
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    if (!showTabDialog(owner, dialog)) return
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFB3303A.toInt())
}

private fun favoriteKey(raw: String): String {
    val withScheme = if (raw.contains("://")) raw else "https://$raw"
    val uri = siteUri(withScheme) ?: return raw
    val host = uri.webHost?.lowercase(Locale.ROOT) ?: return raw
    val defaultPort = if (uri.scheme == "https") 443 else 80
    val port = uri.webPort.takeIf { it >= 0 && it != defaultPort }?.let { ":$it" }.orEmpty()
    val path = uri.encodedPath.orEmpty().ifEmpty { "/" }
    val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
    val fragment = uri.encodedFragment?.let { "#$it" }.orEmpty()
    return "${uri.scheme}://$host$port$path$query$fragment"
}

internal fun MainActivity.favoriteMenu(href: String) {
    if (siteUri(href) == null) return
    val owner = web
    val navigation = state(owner).navigation
    val key = favoriteKey(href)
    onIo(work = {
        Db(applicationContext).use { db ->
            db.list("b", limit = 8, fav = true).firstOrNull { favoriteKey(it.url) == key }
        }
    }) { entry ->
        if (entry != null && isCurrent(owner, navigation)) showFavoriteMenu(entry)
    }
}

private fun MainActivity.showFavoriteMenu(entry: Entry) {
    iconMenu(listOf(
        Triple("Open in background", R.drawable.i_bgtab, { newTab(entry.url, background = true); Unit }),
        Triple("Open in new tab", R.drawable.i_newtab, { newTab(entry.url); Unit }),
        Triple("Sort", R.drawable.i_sort, { sortFavorite(entry.id) }),
        Triple("Edit", R.drawable.i_pencil, { editFavorite(entry) }),
        Triple("Delete", R.drawable.i_trash, { changeBookmark { it.favorite(entry.id, false) } }),
        Triple("Copy link", R.drawable.i_link, { copyText(entry.url) }),
        Triple("Share", R.drawable.i_share, { shareText(entry.url) }),
        Triple("Customize menu", R.drawable.i_sliders, { screen("Customize context menu") })
    ))
}

private fun MainActivity.sortFavorite(id: Long) {
    val dialog = AlertDialog.Builder(this).setTitle("Sort").setItems(arrayOf("Move to first", "Move to last")) { _, i ->
        changeBookmark { it.setTime(id, if (i == 0) System.currentTimeMillis() else 0L) }
    }.create()
    showTabDialog(web, dialog)
}

private fun MainActivity.editFavorite(entry: Entry) {
    val owner = web
    val navigation = state(owner).navigation
    val row = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
    }
    // Icon picker: dashed "+" circle until the user picks their own icon.
    var pendingIcon: android.graphics.Bitmap? = null
    var existingIcon: Bitmap? = null
    var pendingLetter = false
    var removeIcon = false
    val image = android.widget.ImageView(this).apply {
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    fun drawIcon() {
        val custom = pendingIcon ?: if (removeIcon) null else existingIcon
        if (custom != null) {
            image.clearColorFilter()
            image.background = null
            image.setImageBitmap(custom)
        } else {
            image.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setStroke(dp(1), 0xFFBBBBBB.toInt(), dp(4).toFloat(), dp(3).toFloat())
            }
            image.setImageResource(R.drawable.i_plus)
            image.setColorFilter(0xFF999999.toInt())
        }
    }
    drawIcon()
    onIo(work = { applicationContext.favoriteIcon(entry.id) }) {
        if (image.isAttachedToWindow) { existingIcon = it; drawIcon() }
    }
    val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
    val title = android.widget.EditText(this).apply {
        textSize = 14.5f; setSingleLine(); setText(entry.title); background = null
        setPadding(0, dp(10), 0, dp(10))
    }
    val url = android.widget.EditText(this).apply {
        textSize = 14.5f; setSingleLine(); setText(entry.url); background = null
        setPadding(0, dp(10), 0, dp(10))
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
    }
    fun divider() = View(this).apply { setBackgroundColor(0xFFE3E3E3.toInt()) }
    fields.addView(title); fields.addView(divider(), -1, 1)
    fields.addView(url); fields.addView(divider(), -1, 1)
    image.setOnClickListener {
        val hasCustom = pendingIcon != null || (!removeIcon && existingIcon != null)
        val options = if (hasCustom)
            arrayOf("Website icon", "Letter icon", "Choose from gallery", "Remove custom icon")
        else arrayOf("Website icon", "Letter icon", "Choose from gallery")
        val picker = AlertDialog.Builder(this).setTitle("Favorite icon").setItems(options) { _, i ->
            when (i) {
                0 -> {
                    onIo(work = { applicationContext.favicon(entry.url) }) { site ->
                        if (!image.isAttachedToWindow) return@onIo
                        if (site != null) { pendingIcon = site; pendingLetter = false; removeIcon = false; drawIcon() }
                        else toast("No website icon yet")
                    }
                }
                1 -> {
                    pendingIcon = letterIcon(title.text.toString())
                    pendingLetter = true
                    removeIcon = false; image.clearColorFilter(); drawIcon()
                }
                2 -> pickIcon(image) { bmp ->
                    pendingIcon = bmp; pendingLetter = false; removeIcon = false; drawIcon()
                }
                3 -> { pendingIcon = null; pendingLetter = false; removeIcon = true; drawIcon() }
            }
        }.create()
        showTabDialog(owner, picker)
    }
    row.addView(image, dp(56), dp(56))
    row.addView(fields, LinearLayout.LayoutParams(0, -2, 1f))
    val dialog = AlertDialog.Builder(this).setTitle("Edit favorite").setView(row)
        .setPositiveButton("OK") { _, _ ->
            if (!isCurrent(owner, navigation)) return@setPositiveButton
            val u = siteUri(url.text.toString().trim())?.toString()
            if (u != null) {
                val newTitle = title.text.toString().ifBlank { u }.take(4096)
                onIo(BrowserIo.writes, work = {
                    Db(applicationContext).use { it.edit(entry.id, newTitle, u, entry.folder) }
                    val iconToSave = if (pendingLetter) letterIcon(newTitle) else pendingIcon
                    iconToSave?.let { saveFavoriteIcon(entry.id, it) }
                    if (removeIcon) deleteFavoriteIcon(entry.id)
                }, failed = { toast("Unable to save favorite") }) {
                    if (isCurrent(owner, navigation)) loadHome(owner)
                }
            } else toast("Invalid URL")
        }
        .setNegativeButton("Cancel", null)
        .setNeutralButton("Delete") { _, _ -> changeBookmark { it.favorite(entry.id, false) } }
        .create()
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    if (!showTabDialog(owner, dialog) { if (pendingIconPick?.target === image) pendingIconPick = null }) return
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFB3303A.toInt())
}
