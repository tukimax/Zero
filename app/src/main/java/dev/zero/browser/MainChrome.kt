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

internal fun MainActivity.applyToolbarLayout() {
    header.removeAllViews()
    footer.removeAllViews()
    val mode = prefs.getInt("toolbar_mode", 0)
    val showTabBar = prefs.prefBool("tabbar", false)
    when (mode) {
        1 -> {
            header.addView(toolbar)
            header.addView(progress, -1, dp(2))
            if (showTabBar) header.addView(tabStripScroll, -1, dp(32))
            header.addView(navbar)
        }
        2 -> {
            if (showTabBar) footer.addView(tabStripScroll, -1, dp(32))
            footer.addView(toolbar)
            footer.addView(progress, -1, dp(2))
            footer.addView(navbar)
        }
        else -> {
            header.addView(toolbar)
            header.addView(progress, -1, dp(2))
            if (showTabBar) header.addView(tabStripScroll, -1, dp(32))
            footer.addView(navbar)
        }
    }
    header.visibility = if (fullscreen) View.GONE else View.VISIBLE
    footer.visibility = if (fullscreen) View.GONE else View.VISIBLE
}

internal fun MainActivity.applyChromeColors() {
    val mode = prefs.getInt("uicolor", 0)
    val dark = when (mode) {
        2 -> true
        1 -> false
        else -> prefs.prefBool("night_filter", false) || prefs.prefBool("force_dark", false)
    }
    val bg = if (dark) 0xFF1B1B1B.toInt() else Color.WHITE
    val fg = if (dark) Color.WHITE else TEXT
    root.setBackgroundColor(bg)
    @Suppress("DEPRECATION")
    run {
        window.statusBarColor = bg
        window.navigationBarColor = bg
        var light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (android.os.Build.VERSION.SDK_INT >= 26) light = light or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val flags = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (dark) flags and light.inv() else flags or light
    }
    header.setBackgroundColor(bg)
    footer.setBackgroundColor(bg)
    toolbar.setBackgroundColor(bg)
    navbar.setBackgroundColor(bg)
    address.setTextColor(fg)
    count.setTextColor(fg)
    val tint = ColorStateList.valueOf(fg)
    listOf(lead, reload).forEach { it.imageTintList = tint }
    for (i in 0 until navbar.childCount) tintIcons(navbar.getChildAt(i), tint)
    for (i in 0 until tabStrip.childCount) (tabStrip.getChildAt(i) as? TextView)?.setTextColor(if (i == tabs.indexOf(web)) ACCENT else fg)
}

internal fun MainActivity.tintIcons(v: View, tint: ColorStateList) {
    if (v is ImageView) { v.imageTintList = tint; return }
    if (v is ViewGroup) for (i in 0 until v.childCount) tintIcons(v.getChildAt(i), tint)
}

internal fun MainActivity.applyOrientation() {
    try {
        requestedOrientation = intArrayOf(-1, 10, 1, 0)[prefs.getInt("orientation", 0).coerceIn(0, 3)]
    } catch (err: Exception) { ZLog.w("MainActivity", "Error in applyOrientation", err) }
}

internal fun MainActivity.updateChrome(url: String? = null) {
    if (!isWebInitialized()) return
    val st = state(web)
    count.text = tabs.size.toString()
    if (!st.page) {
        address.text = "Homepage"
        lead.setImageResource(R.drawable.i_search)
        reload.setImageResource(R.drawable.i_qr)
        progress.visibility = View.INVISIBLE
    } else {
        val u = url ?: try { web.url ?: "" } catch (_: Exception) { "" }
        val title = try { web.title ?: "" } catch (_: Exception) { "" }
        val text = when {
            st.reader -> title.ifEmpty { u }
            prefs.getInt("urlcontent", 0) == 1 -> u
            else -> title.ifEmpty { u }
        }
        address.text = text
        lead.setImageResource(when {
            st.insecure || u.startsWith("http://") -> R.drawable.i_info
            u.startsWith("https://") -> R.drawable.i_shield
            else -> R.drawable.i_info
        })
        reload.setImageResource(R.drawable.i_reload)
    }
    applyChromeColors()
    updateTabStrip()
}

internal fun MainActivity.updateTabStrip() {
    tabStrip.removeAllViews()
    if (!prefs.prefBool("tabbar", false)) return
    tabs.forEach { w ->
        val st = state(w)
        val title = if (!st.page) (if (st.incognito) "Homepage • Incognito" else "Homepage")
        else (try { w.title } catch (_: Exception) { null } ?: try { w.url } catch (_: Exception) { null } ?: "Tab")
        val tv = label(title, 11f).apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(10), 0)
            gravity = Gravity.CENTER
            setTextColor(if (w === web) ACCENT else 0xFF666666.toInt())
            background = round(if (w === web) 0xFFE8EEFF.toInt() else 0xFFF4F4F4.toInt(), 14)
            setOnClickListener { web = w; render(); if (state(w).page) applySiteSettings(w, currentHostOf(w)) }
        }
        tabStrip.addView(tv, LinearLayout.LayoutParams(-2, dp(26)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    }
}

internal fun MainActivity.updateFloatingButton() {
    val show = prefs.prefBool("floating", false) && !fullscreen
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
        floatingBtn = b
    }
    if (b.parent == null) {
        val lp = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(dp(14), dp(14), dp(14), dp(14))
        }
        holder.addView(b, lp)
    }
    b.bringToFront()
}

internal fun MainActivity.performFloatingAction() {
    when (prefs.getString("floating_action", "Menu") ?: "Menu") {
        "New tab" -> newTab()
        "Home" -> goHome()
        "Search" -> openSearch()
        else -> showMenu()
    }
}

internal fun MainActivity.updateSnifferButton() {
    val show = prefs.prefBool("sniffer_btn", false) && Sniffer.list().isNotEmpty() && !fullscreen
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
            if (e == null || !prefs.prefBool("gesture_bf", true)) return false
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
                            if (dx > 0) goBack() else if (w.canGoForward()) w.goForward()
                            consume = true
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> st.swipeEdge = 0
            }
            return consume
        }
    }
}

internal fun MainActivity.attachNavGestures(v: View) {
    v.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { navDownX = e.rawX; navDownY = e.rawY }
            MotionEvent.ACTION_UP -> {
                if (prefs.prefBool("toolbar_swipe", true)) {
                    val dx = e.rawX - navDownX
                    val dy = Math.abs(e.rawY - navDownY)
                    if (Math.abs(dx) > dp(60) && dy < dp(60) && Math.abs(dx) > dy * 1.5) {
                        if (dx > 0) goBack() else if (web.canGoForward()) web.goForward()
                        return@setOnTouchListener true
                    }
                }
            }
        }
        false
    }
    v.setOnLongClickListener {
        val action = prefs.getString("toolbar_longpress", "None") ?: "None"
        if (action == "None") false else {
            when (action) {
                "New tab" -> newTab()
                "Show tabs" -> showTabs()
                "Reload" -> if (state(web).page) web.reload() else loadHome(web)
            }
            true
        }
    }
}

