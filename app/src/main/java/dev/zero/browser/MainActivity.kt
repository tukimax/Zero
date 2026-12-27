package dev.zero.browser

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.*
import android.text.InputType
import android.text.TextUtils
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.*

class MainActivity : Activity() {
    private val tabs = mutableListOf<WebView>()
    private lateinit var web: WebView
    private lateinit var holder: FrameLayout
    private lateinit var home: LinearLayout
    private lateinit var address: TextView
    private lateinit var reload: View
    private lateinit var progress: ProgressBar
    private lateinit var count: TextView
    private var upload: ValueCallback<Array<Uri>>? = null
    private var video: View? = null
    private var videoDone: WebChromeClient.CustomViewCallback? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        val top = LinearLayout(this)
        address = label("Homepage").apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setOnClickListener { openSearch() }
        }
        top.addView(icon(R.drawable.i_search) { openSearch() }, dp(52), dp(52))
        top.addView(address, LinearLayout.LayoutParams(0, dp(52), 1f))
        reload = icon(R.drawable.i_reload) { web.reload() }
        top.addView(reload, dp(52), dp(52))
        root.addView(top)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        root.addView(progress, -1, dp(3))

        holder = FrameLayout(this)
        home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(-1); isClickable = true; setPadding(dp(24), 0, dp(24), dp(80))
        }
        home.addView(ImageView(this).apply { setImageResource(R.drawable.logo) }, dp(96), dp(96))
        val box = View(this).apply { background = round(-1, 28, true); setOnClickListener { openSearch() } }
        home.addView(box, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(24) })
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this)
        fun add(v: View) = bar.addView(v, LinearLayout.LayoutParams(0, dp(52), 1f))
        add(icon(R.drawable.i_back) { goBack() })
        add(icon(R.drawable.i_forward) { if (web.canGoForward()) web.goForward() })
        add(icon(R.drawable.i_home) { goHome() })
        count = label("1", 12f).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, 0)
            background = round(0, 5, true, 0xFF222222.toInt())
        }
        add(FrameLayout(this).apply {
            addView(count, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            setOnClickListener { showTabs() }
        })
        add(icon(R.drawable.i_menu) { showMenu() })
        root.addView(bar)
        setContentView(root)
        newTab(intent?.dataString)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.dataString?.let { newTab(it) } }

    private fun openSearch() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val page = web.tag == true
        val url = if (page) web.url ?: "" else ""
        val isSearch = engines.values.any { url.startsWith(it.substringBefore('?')) }
        val query = if (isSearch) Uri.parse(url).getQueryParameter("q") ?: url else url
        val input = EditText(this).apply {
            hint = "Search"; textSize = 16f; background = null; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            imeOptions = EditorInfo.IME_ACTION_GO
            maxLines = 1; setHorizontallyScrolling(true)
            setPadding(dp(12), dp(14), dp(12), dp(14))
        }
        fun go() { val t = input.text.toString(); dialog.dismiss(); open(t) }
        input.setOnEditorActionListener { _, _, _ -> go(); true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(-1, 24)
            setOnClickListener { dialog.dismiss() }
        }
        val row = LinearLayout(this)
        val space = View(this)
        var big = false
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_search); scaleType = ImageView.ScaleType.CENTER }, dp(48), dp(52))
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(icon(R.drawable.i_close) { input.setText("") }, dp(44), dp(52))
        lateinit var toggle: ImageView
        toggle = icon(R.drawable.i_expand) {
            big = !big
            (input.parent as ViewGroup).removeView(input); row.removeView(space)
            if (big) {
                row.addView(space, 1, LinearLayout.LayoutParams(0, 1, 1f))
                content.addView(input, 1, LinearLayout.LayoutParams(-1, -2))
            } else row.addView(input, 1, LinearLayout.LayoutParams(0, -2, 1f))
            input.maxLines = if (big) 20 else 1
            input.setHorizontallyScrolling(!big)
            input.requestFocus()
            toggle.setImageResource(if (big) R.drawable.i_collapse else R.drawable.i_expand)
            dialog.window?.setLayout(-1, if (big) -1 else -2)
        }
        row.addView(toggle, dp(44), dp(52))
        row.addView(icon(R.drawable.i_forward) { go() }, dp(48), dp(52))
        content.addView(row)
        if (page) {
            val current = LinearLayout(this)
            current.addView(label("${web.title}\n$url", 14f).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(0, dp(64), 1f))
            current.addView(icon(R.drawable.i_fill) { input.setText(url); input.setSelection(url.length) }, dp(48), dp(64))
            content.addView(current)
        }
        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.TOP); setLayout(-1, -2)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        input.setText(query); input.requestFocus(); input.selectAll()
        dialog.show()
    }

    private fun open(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val engine = engines[getSharedPreferences("zero", MODE_PRIVATE).getString("engine", "Google")]!!
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            ' ' !in t && '.' in t -> "https://$t"
            else -> engine + Uri.encode(t)
        }
        home.visibility = View.GONE; web.visibility = View.VISIBLE
        web.tag = true
        reload.visibility = View.VISIBLE
        web.loadUrl(url)
    }

    /** tag = true berarti tab menampilkan halaman, bukan homepage. */
    private fun render() {
        val page = web.tag == true
        holder.removeAllViews()
        holder.addView(web, -1, -1)
        holder.addView(home, -1, -1)
        home.visibility = if (page) View.GONE else View.VISIBLE
        web.visibility = if (page) View.VISIBLE else View.INVISIBLE
        address.text = if (page) web.title ?: web.url else "Homepage"
        reload.visibility = if (page) View.VISIBLE else View.INVISIBLE
        progress.visibility = View.INVISIBLE
        count.text = tabs.size.toString()
    }

    private fun goHome() { web.stopLoading(); web.tag = false; render() }
    private fun goBack() {
        if (web.tag != true) return
        if (web.canGoBack()) web.goBack() else goHome()
    }

    private fun newTab(url: String? = null) {
        web = createWeb(); tabs.add(web); render()
        if (url != null) open(url)
    }

    private fun closeTab(w: WebView) {
        val i = tabs.indexOf(w); tabs.remove(w)
        holder.removeView(w); w.destroy()
        if (tabs.isEmpty()) newTab() else {
            if (w === web) web = tabs[i.coerceAtMost(tabs.lastIndex)]
            render()
        }
    }

    private fun createWeb() = WebView(this).also { w ->
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false
            useWideViewPort = true; loadWithOverviewMode = true
            builtInZoomControls = true; displayZoomControls = false
        }
        w.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) {
                if (v === web && v.tag == true) address.text = url
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.scheme == "http" || r.url.scheme == "https") return false
                if (r.hasGesture()) try {
                    startActivity(Intent(Intent.ACTION_VIEW, r.url).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (e: Exception) { toast("Tidak ada aplikasi untuk link ini") }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, title: String) {
                if (v === web && v.tag == true) address.text = title
            }
            override fun onProgressChanged(v: WebView, p: Int) {
                if (v !== web) return
                progress.progress = p
                progress.visibility = if (p < 100 && v.tag == true) View.VISIBLE else View.INVISIBLE
            }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                upload?.onReceiveValue(null); upload = cb
                try { startActivityForResult(p.createIntent(), 1) }
                catch (e: Exception) { upload = null; return false }
                return true
            }
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                video = view; videoDone = cb; view.setBackgroundColor(-16777216)
                (window.decorView as ViewGroup).addView(view, -1, -1)
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
            override fun onHideCustomView() = hideVideo()
        }
        w.setDownloadListener { url, agent, disposition, mime, _ -> download(url, agent, disposition, mime) }
    }

    private fun hideVideo() {
                video?.let { (window.decorView as ViewGroup).removeView(it) }
                video = null; videoDone?.onCustomViewHidden(); videoDone = null
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
    }

    private fun download(url: String, agent: String, disposition: String?, mime: String?) {
        if (!url.startsWith("http")) return toast("Jenis unduhan ini belum didukung")
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
            return toast("Beri izin, lalu unduh lagi")
        }
        val name = URLUtil.guessFileName(url, disposition, mime)
        val req = DownloadManager.Request(Uri.parse(url))
            .addRequestHeader("User-Agent", agent)
            .setMimeType(mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
        (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
        toast("Mengunduh $name")
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun screen(title: String) =
        startActivity(Intent(this, ScreenActivity::class.java).putExtra("title", title))

    private fun showTabs() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        lateinit var dialog: Dialog
        tabs.forEach { w ->
            val row = LinearLayout(this)
            val name = label(if (w.tag == true) w.title ?: "" else "Homepage").apply {
                setSingleLine(); ellipsize = TextUtils.TruncateAt.END
                if (w === web) setTextColor(0xFF6F8DE0.toInt())
                setOnClickListener { web = w; render(); dialog.dismiss() }
            }
            row.addView(name, LinearLayout.LayoutParams(0, dp(52), 1f))
            row.addView(icon(R.drawable.i_close) { dialog.dismiss(); closeTab(w); showTabs() }, dp(52), dp(52))
            list.addView(row)
        }
        list.addView(icon(R.drawable.i_plus) { dialog.dismiss(); newTab() }, -1, dp(52))
        dialog = sheet(ScrollView(this).apply { addView(list) })
    }

    private class Item(val name: String, val icon: Int, val action: (() -> Unit)? = null)

    private fun showMenu() {
        lateinit var dialog: Dialog
        val items = listOf(
            Item("Night mode", R.drawable.i_night), Item("Bookmarks", R.drawable.i_star) { screen("Bookmarks") },
            Item("History", R.drawable.i_clock) { screen("History") },
            Item("Downloads", R.drawable.i_download) { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) },
            Item("Incognito", R.drawable.i_ghost), Item("Add bookmark", R.drawable.i_plus),
            Item("Desktop site", R.drawable.i_desktop), Item("Sniffer", R.drawable.i_search),
            Item("Reload", R.drawable.i_reload) { web.reload() }, Item("Settings", R.drawable.i_gear) { screen("Settings") },
            Item("Find in page", R.drawable.i_search), Item("Save", R.drawable.i_download),
            Item("Saved pages", R.drawable.i_page) { screen("Saved pages") }, Item("Translate", R.drawable.i_page),
            Item("View source", R.drawable.i_code), Item("Full-screen", R.drawable.i_full),
            Item("Show images", R.drawable.i_image), Item("User-agent", R.drawable.i_desktop),
            Item("Network log", R.drawable.i_page), Item("Scan QR", R.drawable.i_full),
            Item("Add to home", R.drawable.i_plus), Item("Read aloud", R.drawable.i_page),
            Item("Orientation", R.drawable.i_reload), Item("Ad blocking", R.drawable.i_block),
            Item("Mark as ad", R.drawable.i_block), Item("Text size", R.drawable.i_page),
            Item("Clear data", R.drawable.i_trash),
            Item("Share", R.drawable.i_share) {
                if (web.tag == true) startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, web.url), "Share"))
            })
        val width = resources.displayMetrics.widthPixels
        val pages = LinearLayout(this)
        items.chunked(10).forEach { page ->
            val grid = GridLayout(this).apply { columnCount = 5 }
            page.forEach { item ->
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                cell.addView(ImageView(this).apply { setImageResource(item.icon) }, dp(28), dp(28))
                cell.addView(label(item.name, 11f).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
                if (item.action == null) cell.alpha = .35f
                else cell.setOnClickListener { dialog.dismiss(); item.action.invoke() }
                grid.addView(cell, ViewGroup.LayoutParams(width / 5, dp(88)))
            }
            pages.addView(grid, width, -2)
        }
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(pages) }
        scroller.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP) scroller.post {
                scroller.smoothScrollTo((scroller.scrollX + width / 2) / width * width, 0)
            }
            false
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(20), 0, dp(8)) }
        content.addView(scroller)
        val foot = LinearLayout(this).apply { gravity = Gravity.END }
        foot.addView(icon(R.drawable.i_power) { finishAndRemoveTask() }, dp(72), dp(48))
        foot.addView(icon(R.drawable.i_close) { dialog.dismiss() }, dp(72), dp(48))
        content.addView(foot)
        dialog = sheet(content)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == 1) {
            upload?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data))
            upload = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            video != null -> hideVideo()
            web.tag == true -> goBack()
            tabs.size > 1 -> closeTab(web)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onDestroy() { tabs.forEach { it.destroy() }; super.onDestroy() }
}
