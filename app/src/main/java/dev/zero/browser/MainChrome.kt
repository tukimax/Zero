package dev.zero.browser

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.*
import android.webkit.WebView
import android.widget.*

internal fun MainActivity.applyToolbarLayout() {
    // Detach chrome views from any previous row container first, or
    // re-adding them crashes with "already has a parent".
    listOf<View>(toolbar, navbar, progress, tabStripScroll).forEach {
        (it.parent as? ViewGroup)?.removeView(it)
    }
    header.removeAllViews()
    footer.removeAllViews()
    val mode = prefs.prefInt("toolbar_mode", 0)
    val showTabBar = prefs.prefBool("tabbar", false)
    // Via layouts: top/bottom = one row (address pill + home/tab/menu,
    // no back/forward); two-row = address pill over full navbar at bottom;
    // sandwich = address top, navbar bottom.
    val single = mode == 1 || mode == 2
    navbar.getChildAt(0)?.visibility = if (single) View.GONE else View.VISIBLE
    navbar.getChildAt(1)?.visibility = if (single) View.GONE else View.VISIBLE
    toolbar.background = if (mode == 2 || mode == 3 || mode == 1)
        round(0xFFF0F0F0.toInt(), 24) else null
    fun singleRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(4), dp(4))
        }
        row.addView(toolbar, LinearLayout.LayoutParams(0, dp(44), 1.7f))
        row.addView(navbar, LinearLayout.LayoutParams(0, dp(44), 1f))
        return row
    }
    when (mode) {
        1 -> {
            header.addView(singleRow())
            header.addView(progress, -1, dp(2))
            if (showTabBar) header.addView(tabStripScroll, -1, dp(32))
        }
        2 -> {
            if (showTabBar) footer.addView(tabStripScroll, -1, dp(32))
            footer.addView(progress, -1, dp(2))
            footer.addView(singleRow())
        }
        3 -> {
            if (showTabBar) footer.addView(tabStripScroll, -1, dp(32))
            footer.addView(progress, -1, dp(2))
            footer.addView(toolbar, LinearLayout.LayoutParams(-1, dp(44)).apply {
                setMargins(dp(10), dp(6), dp(10), dp(2))
            })
            footer.addView(navbar, -1, dp(46))
        }
        else -> {
            header.addView(toolbar, -1, dp(48))
            header.addView(progress, -1, dp(2))
            if (showTabBar) header.addView(tabStripScroll, -1, dp(32))
            footer.addView(navbar, -1, dp(46))
        }
    }
    toolbarsHidden = false
    syncBars()
}

internal fun MainActivity.applyChromeColors() {
    val mode = prefs.prefInt("uicolor", 0)
    val dark = when (mode) {
        2 -> true
        1 -> false
        else -> prefs.prefBool("night_filter", false) || prefs.prefBool("force_dark", false)
    }
    // Via: chrome (toolbar/navbar/status/navigation bars) follows the
    // page background color sampled from the web page.
    val onPage = currentWebOrNull()?.let { state(it).page } == true
    val pageBg = if (mode == 0 && onPage) pageBgColor else null
    val bg = pageBg ?: if (dark) 0xFF1B1B1B.toInt() else Color.WHITE
    val lum = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255
    val fg = if (lum < 0.5) Color.WHITE else TEXT
    root.setBackgroundColor(bg)
    @Suppress("DEPRECATION")
    run {
        window.statusBarColor = bg
        window.navigationBarColor = bg
        var light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (android.os.Build.VERSION.SDK_INT >= 26) light = light or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val flags = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (lum < 0.5) flags and light.inv() else flags or light
    }
    header.setBackgroundColor(bg)
    footer.setBackgroundColor(bg)
    val tmode = prefs.prefInt("toolbar_mode", 0)
    if (tmode == 1 || tmode == 2 || tmode == 3) {
        // Address pill keeps its rounded shape, tinted from page color.
        val pill = if (lum < 0.5) 0xFF2A2A2A.toInt() else 0xFFF0F0F0.toInt()
        toolbar.background = round(pill, 24)
    } else toolbar.setBackgroundColor(bg)
    navbar.setBackgroundColor(bg)
    address.setTextColor(fg)
    count.setTextColor(fg)
    count.background = round(0, 5, true, fg)
    val tint = ColorStateList.valueOf(fg)
    listOf(lead, reload).forEach { it.imageTintList = tint }
    for (i in 0 until navbar.childCount) tintIcons(navbar.getChildAt(i), tint)
}

internal fun MainActivity.tintIcons(v: View, tint: ColorStateList) {
    if (v is ImageView) { v.imageTintList = tint; return }
    if (v is ViewGroup) for (i in 0 until v.childCount) tintIcons(v.getChildAt(i), tint)
}

internal fun MainActivity.applyOrientation(orientation: Int? = null) {
    try {
        requestedOrientation = orientation ?: intArrayOf(-1, 10, 1, 0)[prefs.prefInt("orientation", 0).coerceIn(0, 3)]
    } catch (err: Exception) { ZLog.w("MainActivity", "Error in applyOrientation", err) }
}

internal fun MainActivity.updateChrome(url: String? = null) {
    if (currentWebOrNull() == null) return
    val st = state(web)
    count.text = tabs.size.toString()
    if (!st.page) {
        address.text = if (st.incognito) "Homepage • Incognito" else "Homepage"
        lead.setImageResource(R.drawable.i_search)
        reload.setImageResource(R.drawable.i_qr)
        progress.visibility = View.INVISIBLE
    } else {
        val u = if (st.localPage) st.location() else url ?: st.location()
        val title = st.title
        val text = when {
            st.reader -> "Reader • ${title.ifEmpty { u }}"
            st.savedId != null -> "Saved • ${title.ifEmpty { u }}"
            st.sourceUrl != null -> u
            prefs.prefInt("urlcontent", 0) == 1 -> u
            prefs.prefInt("urlcontent", 0) == 2 -> Uri.parse(u).webHost ?: u
            else -> title.ifEmpty { u }
        }
        address.text = if (st.incognito) "Incognito • $text" else text
        lead.setImageResource(when {
            progress.visibility == View.VISIBLE -> R.drawable.i_page
            st.insecure || st.failedNavigation || st.localPage || u.startsWith("http://") -> R.drawable.i_info
            u.startsWith("https://") && web.certificate != null -> R.drawable.i_shield
            else -> R.drawable.i_info
        })
        reload.setImageResource(R.drawable.i_reload)
    }
    applyChromeColors()
    updateTabStrip()
    updateSearchToolbar(url)
}

internal fun MainActivity.updateTabStrip() {
    if (!prefs.prefBool("tabbar", false)) { tabStrip.removeAllViews(); return }
    while (tabStrip.childCount > tabs.size) tabStrip.removeViewAt(tabStrip.childCount - 1)
    tabs.forEachIndexed { index, st ->
        val active = st.view === web
        val title = when {
            st.incognito && !state(web).incognito -> "Incognito"
            st.incognito -> "Incognito • ${st.label()}"
            else -> st.label()
        }
        val tv = (tabStrip.getChildAt(index) as? TextView) ?: label("", 11f).apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(220)
            setPadding(dp(10), 0, dp(10), 0); gravity = Gravity.CENTER
            setOnClickListener { (it.tag as? TabState)?.let { tab -> selectTab(tab) } }
            tabStrip.addView(this, LinearLayout.LayoutParams(-2, dp(26)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        if (tv.tag !== st || tv.isSelected != active) {
            tv.tag = st
            tv.isSelected = active
            tv.setTextColor(if (active) ACCENT else 0xFF666666.toInt())
            tv.background = round(if (active) 0xFFE8EEFF.toInt() else 0xFFF4F4F4.toInt(), 14)
        }
        if (tv.text != title) tv.text = title
    }
}

internal fun MainActivity.updateFloatingButton() {
    val pressHide = prefs.prefInt("autohide", 0) == 2
    val show = (prefs.prefBool("floating", false) || pressHide) && !fullscreen
    if (!show) {
        floatingBtn?.let { (it.parent as? ViewGroup)?.removeView(it) }
        return
    }
    var b = floatingBtn
    if (b == null) {
        b = ImageView(this).apply {
            setImageResource(R.drawable.i_menu)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            elevation = dp(4).toFloat()
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { performFloatingAction() }
        }
        // Draggable: move with the finger, snap to the nearest side edge
        // on release, and remember the position.
        var downX = 0f; var downY = 0f; var startTx = 0f; var startTy = 0f; var moved = false
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startTx = v.translationX; startTy = v.translationY; moved = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(8)) moved = true
                    if (moved) {
                        v.translationX = startTx + dx
                        v.translationY = startTy + dy
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    val slot = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                        if (dx < 0) 0 else 4
                    } else if (dy < 0) 1 else 3
                    if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                        v.translationX = startTx; v.translationY = startTy
                    } else if (!moved) {
                        v.performClick()
                    } else if (e.eventTime - e.downTime < 400L && maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) > dp(36)
                        && prefs.prefBool("floating", false) && prefs.contains("floating_btn$slot")) {
                        v.translationX = startTx; v.translationY = startTy
                        performGestureAction(prefs.prefString("floating_btn$slot", "None"))
                    } else {
                        val parent = v.parent as? View
                        if (parent != null && parent.width > 0) {
                            val centerX = v.left + v.translationX + v.width / 2f
                            // Snap horizontally to the nearest edge (default anchor is bottom-end).
                            val snappedTx = if (centerX < parent.width / 2f) {
                                -(v.left - dp(14)).toFloat()
                            } else 0f
                            v.animate().translationX(snappedTx).setDuration(180).start()
                            val maxTy = -(parent.height - v.height - dp(14)).coerceAtLeast(0).toFloat()
                            v.translationY = v.translationY.coerceIn(maxTy, 0f)
                            prefs.edit()
                                .putFloat("floating_tx", snappedTx)
                                .putFloat("floating_ty", v.translationY)
                                .apply()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        floatingBtn = b
    }
    if (b.parent == null) {
        val lp = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(dp(14), dp(14), dp(14), dp(14))
        }
        holder.addView(b, lp)
        b.translationX = prefs.prefFloat("floating_tx", 0f)
        b.translationY = prefs.prefFloat("floating_ty", 0f)
    }
    b.bringToFront()
}

internal fun MainActivity.performGestureAction(action: String) {
    val current = currentWebOrNull()?.let { state(it) } ?: return
    when (action) {
        "New tab" -> newTab()
        "Last tab", "Next tab" -> {
            val i = tabs.indexOf(state(web))
            val next = if (action == "Next tab") i + 1 else i - 1
            if (next in tabs.indices) selectTab(tabs[next])
        }
        "Go back" -> goBack()
        "Go forward" -> goForward()
        "Close tab" -> closeTab(web)
        "Close all tabs" -> closeTabs(tabs.toList())
        "Duplicate tab" -> if (current.sourceUrl == null)
            newTab(current.savedAddress ?: current.location(), current.incognito)
        "Open bookmark", "Open bookmarks dialog" -> library("b")
        "Open history" -> library("h")
        "Show tabs panel" -> showTabs()
        "Open downloads" -> startActivity(android.content.Intent(this, DownloadsActivity::class.java))
        "Open settings" -> screen("Settings")
        "Find in page" -> findInPage()
        "Translate" -> translate()
        "Read aloud" -> readAloud()
        "Reader mode" -> toggleReader()
        "Input URL" -> openSearch()
        "Save page" -> saveCurrentPage()
        "Reload" -> reloadPage()
        "View source" -> viewSource()
        "Add bookmark" -> addBookmarkDialog()
        "Page up" -> web.pageUp(false)
        "Page down" -> web.pageDown(false)
        "Scroll to top" -> web.scrollTo(0, 0)
        "Scroll to bottom" -> web.pageDown(true)
    }
}

internal fun MainActivity.performFloatingAction() {
    if (prefs.prefInt("autohide", 0) == 2 && !prefs.prefBool("floating", false)) {
        toolbarsHidden = !toolbarsHidden
        syncBars()
        return
    }
    if (prefs.contains("floating_btn2")) performGestureAction(prefs.prefString("floating_btn2", "None"))
    else showMenu()
}

internal fun MainActivity.updateSnifferButton() {
    val show = prefs.prefBool("sniffer_btn", false) && !state(web).incognito && Sniffer.hasItems() && !fullscreen
    if (!show) {
        snifferBtn?.let { (it.parent as? ViewGroup)?.removeView(it) }
        return
    }
    var b = snifferBtn
    if (b == null) {
        b = ImageView(this).apply {
            setImageResource(R.drawable.i_music)
            imageTintList = ColorStateList.valueOf(ACCENT)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(dp(1), 0xFFDDDDDD.toInt()) }
            elevation = dp(4).toFloat()
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { screen("Resource sniffer") }
        }
        snifferBtn = b
    }
    if (b.parent == null) {
        val lp = FrameLayout.LayoutParams(dp(38), dp(38), Gravity.TOP or Gravity.END).apply {
            setMargins(dp(10), dp(10), dp(10), dp(10))
        }
        holder.addView(b, lp)
    }
    b.bringToFront()
}

internal fun MainActivity.edgeSwipeListener(w: WebView): View.OnTouchListener {
    return object : View.OnTouchListener {
        override fun onTouch(v: View?, e: MotionEvent?): Boolean {
            if (e == null || currentWebOrNull() !== w || !prefs.prefBool("gesture_bf", true)) return false
            val st = state(w)
            var consume = false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    st.swipeDownX = e.rawX
                    st.swipeDownY = e.rawY
                    st.swipeEdge = if (e.rawX < dp(30)) 1 else if (e.rawX > w.width - dp(30)) 2 else 0
                }
                MotionEvent.ACTION_MOVE -> {
                    if (st.swipeEdge != 0) {
                        val dx = Math.abs(e.rawX - st.swipeDownX)
                        val dy = Math.abs(e.rawY - st.swipeDownY)
                        if (dx > dp(30) && dx > dy * 1.5) consume = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (st.swipeEdge != 0) {
                        val dx = e.rawX - st.swipeDownX
                        val dy = Math.abs(e.rawY - st.swipeDownY)
                        st.swipeEdge = 0
                        if (Math.abs(dx) > dp(70) && dy < dp(80)) {
                            if (dx > 0) goBack() else goForward()
                            consume = true
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> st.swipeEdge = 0
            }
            return consume
        }
    }
}

internal fun MainActivity.attachNavGestures(v: View) {
    val index = navbar.indexOfChild(v)
    val swipeKey = "toolbar_swipe$index"
    val pressKey = "toolbar_lp$index"
    var pressed = false
    v.setOnTouchListener { _, e ->
        if (currentWebOrNull() == null) return@setOnTouchListener true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { navDownX = e.rawX; navDownY = e.rawY; pressed = false }
            MotionEvent.ACTION_UP -> {
                if (!pressed && (prefs.contains(swipeKey) || prefs.prefBool("toolbar_swipe", true))) {
                    val dx = e.rawX - navDownX
                    val dy = Math.abs(e.rawY - navDownY)
                    if (Math.abs(dx) > dp(60) && dy < dp(60) && Math.abs(dx) > dy * 1.5) {
                        v.isPressed = false
                        v.cancelLongPress()
                        if (prefs.contains(swipeKey)) performGestureAction(prefs.prefString(swipeKey, "None"))
                        else if (dx > 0) goBack() else goForward()
                        return@setOnTouchListener true
                    }
                }
            }
        }
        false
    }
    v.setOnLongClickListener {
        val action = prefs.prefString(pressKey, prefs.prefString("toolbar_longpress", "None"))
        if (action == "None") false else {
            pressed = true
            if (action == "Show tabs") showTabs() else performGestureAction(action)
            true
        }
    }
}


internal fun MainActivity.samplePageBg() {
    val target = currentWebOrNull() ?: return
    val tab = state(target)
    val navigation = tab.navigation
    if (prefs.prefInt("uicolor", 0) != 0) return
    try {
        if (!tab.page || tab.localPage || tab.failedNavigation || !target.settings.javaScriptEnabled) {
            pageBgColor = null; applyChromeColors(); return
        }
        target.evaluateJavascript(
            "(function(){function bg(e){while(e&&e.nodeType===1){var c=getComputedStyle(e).backgroundColor;" +
            "var m=c&&c.match(/[\\d.]+/g);if(m&&!(m.length>3&&+m[3]<0.5))return c;e=e.parentElement}return ''}" +
            "var c=bg(document.body)||bg(document.documentElement);" +
            "if(!c){var el=document.elementFromPoint(innerWidth/2,10);c=bg(el)}" +
            "if(!c){var t=document.querySelector('meta[name=theme-color]');c=t?t.content:''}return c.slice(0,80)})()"
        ) { v ->
            if (!isCurrent(target, navigation)) return@evaluateJavascript
            val raw = v?.take(82)?.trim('"', ' ').orEmpty()
            pageBgColor = if (raw.startsWith("rgb")) {
                val channels = raw.substringAfter('(').substringBefore(')').split(',')
                val values = channels.take(3).mapNotNull { it.trim().toFloatOrNull()?.takeIf { f -> f.isFinite() }?.toInt()?.coerceIn(0, 255) }
                if (values.size == 3) Color.rgb(values[0], values[1], values[2]) else null
            } else try { Color.parseColor(raw) } catch (_: Exception) { null }
            tab.pageColor = pageBgColor
            applyChromeColors()
        }
    } catch (_: Exception) {}
}
