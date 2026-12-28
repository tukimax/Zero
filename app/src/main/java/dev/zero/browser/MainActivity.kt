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

class MainActivity : Activity() {
    internal val tabs = mutableListOf<WebView>()
    internal val tabStates = HashMap<WebView, TabState>()
    internal val scriptHandlers = HashMap<WebView, MutableList<ScriptHandler>>()
    internal lateinit var web: WebView
    internal val db by lazy { Db(this) }
    internal val prefs by lazy { zeroPrefs }
    internal val assetLoader by lazy { zeroAssetLoader() }
    internal lateinit var root: LinearLayout
    internal lateinit var header: LinearLayout
    internal lateinit var footer: LinearLayout
    internal lateinit var holder: FrameLayout
    internal lateinit var toolbar: LinearLayout
    internal lateinit var navbar: LinearLayout
    internal lateinit var address: TextView
    internal lateinit var reload: ImageView
    internal lateinit var lead: ImageView
    internal lateinit var progress: ProgressBar
    internal lateinit var count: TextView
    internal lateinit var tabStrip: LinearLayout
    internal lateinit var tabStripScroll: HorizontalScrollView
    internal var floatingBtn: ImageView? = null
    internal var snifferBtn: ImageView? = null
    internal var upload: ValueCallback<Array<Uri>>? = null
    internal var video: View? = null
    internal var videoDone: WebChromeClient.CustomViewCallback? = null
    internal var fullscreen = false
    internal var tts: TextToSpeech? = null
    internal var ttsReady = false
    internal var readText: String? = null
    internal var passDialogShowing = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        AdBlock.init(applicationContext)
        WebView.setWebContentsDebuggingEnabled(prefs.prefBool("webdebug", false))
        CookieManager.getInstance().setAcceptCookie(true)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        holder = FrameLayout(this)
        toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        lead = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.i_search)
        }
        toolbar.addView(lead, dp(46), dp(48))
        address = label("Homepage", 15f).apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), 0, dp(2), 0)
        }
        toolbar.addView(address, LinearLayout.LayoutParams(0, dp(48), 1f))
        reload = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.i_qr)
        }
        toolbar.addView(reload, dp(46), dp(48))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        navbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun addNav(v: View) {
            navbar.addView(v, LinearLayout.LayoutParams(0, dp(46), 1f))
            attachNavGestures(v)
        }
        addNav(icon(R.drawable.i_back) { goBack() })
        addNav(icon(R.drawable.i_forward) { if (web.canGoForward()) web.goForward() })
        addNav(icon(R.drawable.i_home) { goHome() })
        count = label("1", 11f).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, 0)
            background = round(0, 5, true, 0xFF222222.toInt())
        }
        addNav(FrameLayout(this).apply {
            addView(count, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener { showTabs() }
        })
        addNav(icon(R.drawable.i_menu) { showMenu() })
        tabStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabStripScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(tabStrip)
        }
        root.addView(header)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(footer)
        setContentView(root)
        applyToolbarLayout()
        applyChromeColors()
        address.setOnClickListener { openSearch() }
        lead.setOnClickListener { if (state(web).page) pageInfo() else openSearch() }
        reload.setOnClickListener { if (state(web).page) web.reload() else scanQr() }

        val restoreMode = prefs.getInt("restore", 0)
        val saved = prefs.getString("tabs", "")!!.split("\n").filter { it.isNotBlank() }
        if (state == null) wipe((prefs.getString("exit", "0000") ?: "0000").padEnd(5, '0'))
        val startUrl = intent?.dataString
        if (startUrl != null) {
            newTab(startUrl)
        } else if (state == null && saved.isNotEmpty() && restoreMode == 1) {
            saved.forEach { newTab(it) }
        } else {
            newTab()
            if (state == null && saved.isNotEmpty() && restoreMode == 2) {
                AlertDialog.Builder(this).setMessage("Restore previous tabs?")
                    .setPositiveButton("Restore") { _, _ ->
                        val current = web
                        saved.forEach { newTab(it) }
                        if (!state(current).page) closeTab(current)
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    internal fun state(w: WebView): TabState = tabStates.getOrPut(w) { TabState() }

    internal fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        applyOrientation()
        applyChromeColors()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        i.dataString?.let { newTab(it) }
    }

    // ------------------------------------------------------------------ WebView setup

    internal fun handleWebScroll(v: WebView, y: Int, oldY: Int) {
        if (prefs.getInt("autohide", 0) != 1 || fullscreen || v !== web || !state(v).page) return
        if (y > oldY + dp(8) && y > dp(20)) {
            header.visibility = View.GONE
            footer.visibility = View.GONE
        } else if (y < oldY - dp(8) || y <= 0) {
            header.visibility = View.VISIBLE
            footer.visibility = View.VISIBLE
        }
    }

    internal fun applyGlobalSettings() {
        applyOrientation()
        WebView.setWebContentsDebuggingEnabled(prefs.prefBool("webdebug", false))
        applyToolbarLayout()
        applyChromeColors()
        for (w in tabs) {
            applySiteSettings(w, currentHostOf(w).ifEmpty { state(w).lastHost })
            refreshDocumentScripts(w)
        }
        updateFloatingButton()
        updateSnifferButton()
        updateTabStrip()
    }

    // ------------------------------------------------------------------ Bridges

    // ------------------------------------------------------------------ Tabs / homepage

    // ------------------------------------------------------------------ Search screen

    // ------------------------------------------------------------------ Downloads

    // ------------------------------------------------------------------ Long press / context menu

    // ------------------------------------------------------------------ Page tools

    // ------------------------------------------------------------------ Mark as ad

    // ------------------------------------------------------------------ Misc actions

        startActivityForResult(Intent(this, LibraryActivity::class.java).putExtra("tab", tab), 3)

    // ------------------------------------------------------------------ Menus

    // ------------------------------------------------------------------ Nav gestures / keyboard

    internal var navDownX = 0f
    internal var navDownY = 0f

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (prefs.prefBool("vol_scroll", false) && state(web).page) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> { web.pageDown(false); return true }
                KeyEvent.KEYCODE_VOLUME_UP -> { web.pageUp(false); return true }
            }
        }
        if (prefs.prefBool("shortcuts", true) && event != null && event.isCtrlPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_F -> { findInPage(); return true }
                KeyEvent.KEYCODE_R -> { if (state(web).page) web.reload(); return true }
                KeyEvent.KEYCODE_T -> { newTab(); return true }
                KeyEvent.KEYCODE_W -> { if (tabs.size > 1) closeTab(web); return true }
                KeyEvent.KEYCODE_L -> { openSearch(); return true }
                KeyEvent.KEYCODE_H -> { goHome(); return true }
                KeyEvent.KEYCODE_D -> { if (state(web).page) { val u = web.url; if (u != null) db.add("b", web.title ?: u, u); toast("Bookmark saved") }; return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (prefs.prefBool("vol_scroll", false) && state(web).page &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) return true
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------------ Lifecycle / results

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        when (code) {
            1 -> {
                upload?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data))
                upload = null
            }
            2 -> { if (state(web).page) web.reload() }
            3 -> {
                val current = web
                val bg = data?.getStringArrayListExtra("bg") ?: emptyList()
                bg.forEach { newTab(it) }
                web = current
                render()
                val url = data?.getStringExtra("url")
                if (url != null) {
                    if (data?.getBooleanExtra("new", false) == true) newTab(url) else {
                        web = current
                        open(url)
                    }
                }
                updateChrome()
            }
            4 -> {
                if (result == RESULT_OK) {
                    val openUrl = data?.getStringExtra("open_url")
                    if (openUrl != null) { newTab(openUrl) }
                    else {
                        applyGlobalSettings()
                        val st = state(web)
                        if (!st.page) loadHome(web) else {
                            applySiteSettings(web, currentHost())
                            refreshDocumentScripts(web)
                            web.reload()
                        }
                    }
                }
            }
            6 -> {
                if (result == RESULT_OK) {
                    val text = data?.getStringExtra("text")?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        if (state(web).page) newTab(text) else open(text)
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val saved = tabs.filter { state(it).page && !state(it).incognito && !state(it).reader }
            .mapNotNull { try { it.url } catch (_: Exception) { null } }
        prefs.edit().putString("tabs", saved.joinToString("\n")).apply()
    }

    override fun onDestroy() {
        try { tts?.stop(); tts?.shutdown() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onDestroy", err) }
        tts = null
        for (w in tabs) {
            try { w.destroy() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onDestroy", err) }
        }
        try { ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE) } catch (err: Throwable) { ZLog.w("MainActivity", "Error in onDestroy", err) }
        try { db.close() } catch (err: Exception) { ZLog.w("MainActivity", "Error in onDestroy", err) }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            fullscreen -> toggleFullscreen()
            state(web).pickerActive -> cancelPicker()
            state(web).reader -> toggleReader()
            state(web).page -> goBack()
            tabs.size > 1 -> closeTab(web)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

}
