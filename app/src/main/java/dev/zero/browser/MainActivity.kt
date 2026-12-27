package dev.zero.browser

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.*
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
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
    private lateinit var lead: ImageView
    private lateinit var favorites: LinearLayout
    private val db by lazy { Db(this) }
    private val prefs by lazy { getSharedPreferences("zero", MODE_PRIVATE) }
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
        lead = icon(R.drawable.i_search) { if (web.tag == true) pageInfo() else openSearch() }
        top.addView(lead, dp(52), dp(52))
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
        favorites = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        home.addView(favorites, -1, -2)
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
        if (state == null) wipe(prefs.getString("exit", "0000")!!)
        val saved = prefs.getString("tabs", "")!!.split("\n").filter { it.isNotEmpty() }
        val restore = prefs.getInt("restore", 0)
        fun restoreTabs() = saved.forEach { newTab(it) }
        newTab(intent?.dataString)
        if (state == null && saved.isNotEmpty()) {
            if (restore == 1) restoreTabs()
            if (restore == 2) AlertDialog.Builder(this).setMessage("Pulihkan tab sebelumnya?")
                .setPositiveButton("OK") { _, _ -> restoreTabs() }.setNegativeButton("Cancel", null).show()
        }
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = intArrayOf(-1, 10, 1, 0)[prefs.getInt("orientation", 0)]
    }

    private fun offerUndo(url: String) {
        val bar = label("Tab ditutup  •  URUNGKAN", 14f).apply { background = round(0xFFEFEFEF.toInt(), 24) }
        bar.setOnClickListener { holder.removeView(bar); newTab(url) }
        holder.addView(bar, FrameLayout.LayoutParams(-2, dp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        bar.postDelayed({ holder.removeView(bar) }, 4000)
    }

    private fun suggest(q: String, done: (List<String>) -> Unit) {
        if (prefs.getInt("suggest", 1) == 0) return
        Thread {
            try {
                val link = "https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&q=" + Uri.encode(q)
                val body = java.net.URL(link).openStream().bufferedReader().use { it.readText() }
                val array = org.json.JSONArray(body).getJSONArray(1)
                val result = List(minOf(array.length(), 5)) { array.getString(it) }
                runOnUiThread { done(result) }
            } catch (e: Exception) { }
        }.start()
    }

    override fun onStop() {
        super.onStop()
        prefs.edit().putString("tabs", tabs.filter { it.tag == true }.mapNotNull { it.url }.joinToString("\n")).apply()
    }

    private fun updateLead(url: String?) {
        lead.setImageResource(when {
            web.tag != true -> R.drawable.i_search
            url?.startsWith("https://") == true -> R.drawable.i_shield
            else -> R.drawable.i_info
        })
    }

    private fun pageInfo() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        box.addView(label("${web.title}\n${web.url}", 15f).apply { maxLines = 4 }, -1, -2)
        fun link(name: String, text: () -> String) {
            box.addView(label(name, 14f).apply {
                setTextColor(0xFF6F8DE0.toInt())
                setOnClickListener { AlertDialog.Builder(this@MainActivity).setTitle(name).setMessage(text()).show() }
            }, -1, dp(52))
        }
        link("View certificate") {
            web.certificate?.let { "Untuk: ${it.issuedTo.cName}\nOleh: ${it.issuedBy.cName}\nBerlaku sampai: ${it.validNotAfterDate}" }
                ?: "Tidak ada sertifikat"
        }
        link("View cookies") { CookieManager.getInstance().getCookie(web.url) ?: "Tidak ada cookies" }
        sheet(box).window?.setGravity(Gravity.TOP)
    }

    private fun showFavorites() {
        favorites.removeAllViews()
        db.list("b", limit = 6, fav = true).forEach { e ->
            favorites.addView(label(e.title, 14f).apply {
                setSingleLine(); gravity = Gravity.CENTER; setOnClickListener { open(e.url) }
            }, -1, dp(40))
        }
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
        val suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                suggestions.removeAllViews()
                val t = s.toString()
                if (t.isBlank() || t == query) return
                db.list("h", t, 5).forEach { e ->
                    suggestions.addView(label("${e.title}\n${e.url}", 14f).apply {
                        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                        setOnClickListener { dialog.dismiss(); open(e.url) }
                    }, -1, dp(60))
                }
                suggest(t) { words ->
                    if (input.text.toString() == t) words.forEach { word ->
                        suggestions.addView(label(word, 15f).apply {
                            setOnClickListener { dialog.dismiss(); open(word) }
                        }, -1, dp(52))
                    }
                }
            }
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
        if (page) {
            val current = LinearLayout(this)
            current.addView(label("${web.title}\n$url", 14f).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(0, dp(64), 1f))
            current.addView(icon(R.drawable.i_fill) { input.setText(url); input.setSelection(url.length) }, dp(48), dp(64))
            content.addView(current)
        }
        content.addView(suggestions)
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
        updateLead(url)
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
        updateLead(web.url)
        if (!page) showFavorites()
    }

    private fun goHome() {
        val custom = prefs.getString("home", "")!!
        if (custom.isNotEmpty()) open(custom) else showHome()
    }
    private fun showHome() { web.stopLoading(); web.tag = false; render() }
    private fun goBack() {
        if (web.tag != true) return
        if (web.canGoBack()) web.goBack() else showHome()
    }

    private fun newTab(url: String? = null) {
        web = createWeb(); tabs.add(web); render()
        val target = url ?: prefs.getString("home", "")!!
        if (target.isNotEmpty()) open(target)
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
                if (v === web && v.tag == true) { address.text = url; updateLead(url) }
            }
            override fun onPageFinished(v: WebView, url: String) {
                if (v.tag == true && url.startsWith("http")) db.add("h", v.title ?: url, url)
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
        w.setOnLongClickListener { longPress(w) }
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

    private fun longPress(w: WebView): Boolean {
        val hit = w.hitTestResult
        when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> contextMenu(hit.extra, null)
            WebView.HitTestResult.IMAGE_TYPE -> contextMenu(null, hit.extra)
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val handler = Handler(Looper.getMainLooper()) { contextMenu(it.data.getString("url"), hit.extra); true }
                w.requestFocusNodeHref(handler.obtainMessage())
            }
            else -> return false
        }
        return true
    }

    private fun contextMenu(link: String?, image: String?) {
        lateinit var dialog: Dialog
        val actions = mutableMapOf<String, () -> Unit>("Page info" to { pageInfo() })
        if (link != null) {
            actions["Open in background"] = { val current = web; newTab(link); web = current; render() }
            actions["Open in new tab"] = { newTab(link) }
            actions["Copy link"] = {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("url", link))
            }
            actions["Share"] = {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Share"))
            }
        }
        if (image != null) {
            actions["View image"] = { open(image) }
            actions["Download image"] = { download(image, web.settings.userAgentString, null, null) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(-1, 24); setPadding(0, dp(8), 0, dp(8))
        }
        contextItems.forEach { (name, icon) ->
            val action = actions[name]
            box.addView(label(name, 15f).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0); compoundDrawablePadding = dp(20)
                if (action == null) alpha = .35f else setOnClickListener { dialog.dismiss(); action() }
            }, -1, dp(48))
        }
        dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(ScrollView(this).apply { addView(box) })
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(dp(260), -2)
    }

    private fun library(tab: String) =
        startActivityForResult(Intent(this, LibraryActivity::class.java).putExtra("tab", tab), 3)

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
            row.addView(icon(R.drawable.i_close) { dialog.dismiss()
                val closed = if (w.tag == true) w.url else null
                closeTab(w)
                if (prefs.getInt("undo", 0) == 1 && closed != null) offerUndo(closed) else showTabs() }, dp(52), dp(52))
            list.addView(row)
        }
        list.addView(icon(R.drawable.i_plus) { dialog.dismiss(); newTab() }, -1, dp(52))
        dialog = sheet(ScrollView(this).apply { addView(list) })
    }

    private class Item(val name: String, val icon: Int, val action: (() -> Unit)? = null)

    private fun showMenu() {
        lateinit var dialog: Dialog
        val actions = mutableMapOf<String, () -> Unit>(
            "Bookmarks" to { library("b") }, "History" to { library("h") }, "Saved pages" to { library("s") },
            "Add bookmark" to {
                if (web.tag == true) { db.add("b", web.title ?: web.url!!, web.url!!); toast("Bookmark disimpan") }
            },
            "Reload" to { web.reload() },
            "Share" to {
                if (web.tag == true) startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, web.url), "Share"))
            })
        listOf("Downloads", "Settings", "User-agent", "Ad blocking", "Customize menu").forEach { actions[it] = { screen(it) } }
        val items = orderedMenu().map { (name, icon) -> Item(name, icon, actions[name]) }
        val width = resources.displayMetrics.widthPixels
        val pages = LinearLayout(this)
        items.chunked(10).forEach { page ->
            val grid = GridLayout(this).apply { columnCount = 5 }
            page.forEach { item ->
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                cell.addView(ImageView(this).apply { setImageResource(item.icon) }, dp(28), dp(28))
                cell.addView(label(item.name, 11f).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
                if (item.action == null) cell.alpha = .35f
                cell.setOnClickListener { item.action?.let { dialog.dismiss(); it() } }
                grid.addView(cell, ViewGroup.LayoutParams(width / 5, dp(88)))
            }
            pages.addView(grid, width, -2)
        }
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(pages) }
        var page = 0
        var startX = -1f
        val swipe = View.OnTouchListener { _, e ->
            if (startX < 0 || e.action == MotionEvent.ACTION_DOWN) startX = e.rawX
            if (e.action == MotionEvent.ACTION_UP) {
                val moved = e.rawX - startX
                startX = -1f
                if (moved < -dp(40)) page++ else if (moved > dp(40)) page--
                page = page.coerceIn(0, pages.childCount - 1)
                scroller.post { scroller.smoothScrollTo(page * width, 0) }
                Math.abs(moved) > dp(40)
            } else false
        }
        scroller.setOnTouchListener(swipe)
        for (i in 0 until pages.childCount) (pages.getChildAt(i) as GridLayout).let { g ->
            for (j in 0 until g.childCount) g.getChildAt(j).setOnTouchListener(swipe)
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(20), 0, dp(8)) }
        content.addView(scroller)
        val foot = LinearLayout(this).apply { gravity = Gravity.END }
        foot.addView(icon(R.drawable.i_power) { wipe(prefs.getString("exit", "0000")!!); finishAndRemoveTask() }, dp(72), dp(48))
        foot.addView(icon(R.drawable.i_close) { dialog.dismiss() }, dp(72), dp(48))
        content.addView(foot)
        dialog = sheet(content)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == 3) {
            data?.getStringArrayListExtra("bg")?.forEach { val current = web; newTab(it); web = current }
            val url = data?.getStringExtra("url")
            render()
            if (url != null) { if (data?.getBooleanExtra("new", false) == true) newTab(url) else open(url) }
        }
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
