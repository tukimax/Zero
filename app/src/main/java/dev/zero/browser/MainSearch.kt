package dev.zero.browser

import android.app.Dialog
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.JsonReader
import android.util.JsonToken
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*

private fun MainActivity.suggest(q: String, done: (List<String>) -> Unit): java.util.concurrent.Future<*>? {
    if (state(web).incognito || "Search engine" !in enabledSuggestionSources()) return null
    // Never send pasted links, credentials, engine shortcuts or address-like strings.
    if (q.length !in 3..128 || q.any { it in "./\\:@?#=%&" || it.isISOControl() } ||
        q.substringBefore(' ') in allShortcuts() || q.startsWith("localhost", true) ||
        q.none { it.isLetter() }) return null
    val engine = prefs.prefString("engine", "Google")
    if (allEngines()[engine] != engines[engine]) return null
    val endpoint = when (engine) {
        "Google" -> "https://suggestqueries.google.com/complete/search?client=firefox&q="
        "Bing" -> "https://api.bing.com/osjson.aspx?query="
        "DuckDuckGo" -> "https://duckduckgo.com/ac/?type=list&q="
        else -> return null
    }
    return onIo(BrowserIo.network, work = {
        val con = java.net.URL(endpoint + Uri.encode(q)).openConnection() as java.net.HttpURLConnection
        try {
            con.instanceFollowRedirects = false
            con.useCaches = false
            con.connectTimeout = 3500; con.readTimeout = 3500
            if (Thread.currentThread().isInterrupted || con.responseCode != 200) emptyList()
            else {
                val body = con.inputStream.use { it.readTextLimited(64 * 1024) }
                JsonReader(body.reader()).use { json ->
                    json.beginArray()
                    require(json.peek() == JsonToken.STRING)
                    json.nextString() // Original query
                    json.beginArray()
                    val suggestions = ArrayList<String>(5)
                    while (suggestions.size < 5 && json.hasNext()) {
                        require(json.peek() == JsonToken.STRING)
                        val word = json.nextString().trim()
                        if (word.length in 1..256 && word.none { it.isISOControl() }) suggestions.add(word)
                    }
                    suggestions
                }
            }
        } finally { con.disconnect() }
    }, ready = done)
}

internal fun MainActivity.openSearch(prefill: String? = null) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val owner = web
    val tab = state(owner)
    val page = tab.page
    val navigation = tab.navigation
    val sources = if (tab.incognito) enabledSuggestionSources() - setOf("Search engine", "History", "Search history")
        else enabledSuggestionSources()
    val url = if (page) tab.snapshot?.originalUrl ?: tab.location() else ""
    val query = searchQuery(url)?.second ?: url
    val input = EditText(this).apply {
        hint = "Search or type URL"; textSize = 15f; background = null; gravity = Gravity.TOP
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        imeOptions = EditorInfo.IME_ACTION_GO
        if (tab.incognito && Build.VERSION.SDK_INT >= 26) {
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        filters = arrayOf(android.text.InputFilter.LengthFilter(32768))
        maxLines = 1; setHorizontallyScrolling(true)
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }
    fun submit(t: String) {
        dialog.dismiss()
        if (isCurrent(owner, navigation)) open(t)
    }
    // Suggestions are search terms. A provider's response must not select a
    // different engine, navigate directly to a host or open a saved page.
    fun submitSearch(term: String) {
        if (!isCurrent(owner, navigation)) return
        val engine = allEngines()[prefs.prefString("engine", "Google")]
        val address = engine?.let { siteUri(engineUrl(it, term), httpsOnly = true) }
        if (address == null) { toast("Invalid search address"); return }
        recordSearch(term)
        submit(address.toString())
    }
    fun go() = submit(input.text.toString())
    input.setOnEditorActionListener { _, _, _ -> go(); true }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = round(-1, 20)
        setOnClickListener { dialog.dismiss() }
    }
    val row = LinearLayout(this)
    val space = View(this)
    var big = false
    row.addView(ImageView(this).apply { setImageResource(R.drawable.i_search); scaleType = ImageView.ScaleType.CENTER }, dp(42), dp(46))
    row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(icon(R.drawable.i_close) { input.setText("") }, dp(38), dp(46))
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
    row.addView(toggle, dp(38), dp(46))
    row.addView(icon(R.drawable.i_forward) { go() }, dp(42), dp(46))
    content.addView(row)
    val suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun suggestRow(iconRes: Int, text: String, fill: String, click: () -> Unit): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(6), 0)
            addView(ImageView(this@openSearch).apply {
                setImageResource(iconRes); setPadding(dp(6), dp(6), dp(6), dp(6))
            }, dp(36), dp(36))
            addView(label(text, 14f).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(10), 0, 0, 0)
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(R.drawable.i_fill) {
                input.setText(fill); input.setSelection(input.length())
            }, dp(42), dp(46))
        }
    var generation = 0
    val debounce = Handler(Looper.getMainLooper())
    var pending: Runnable? = null
    var localRequest: java.util.concurrent.Future<*>? = null
    var remoteRequest: java.util.concurrent.Future<*>? = null
    fun cancelRequests() {
        pending?.let { debounce.removeCallbacks(it) }
        localRequest?.cancel(true)
        remoteRequest?.cancel(true)
    }
    input.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            suggestions.removeAllViews()
            val t = s.toString()
            val gen = ++generation
            cancelRequests()
            if (sources.isEmpty() || t.isBlank() || t.length > 2048) return
            val task = Runnable {
                fun valid() = gen == generation && pageVisible && dialog.isShowing && isCurrent(owner, navigation)
                if (!valid()) return@Runnable
                // Snapshot WebView titles/URLs on the UI thread, then query SQLite.
                val openTabs = if ("Open tabs" in sources) tabs.asSequence().filter {
                    it !== tab && it.page && it.incognito == tab.incognito && !it.localPage && !it.location().startsWith("zero-saved:")
                }.map { it.label() to it.location() }.filter { (title, u) ->
                    title.contains(t, true) || u.contains(t, true)
                }.take(6).toList() else emptyList()
                val app = applicationContext
                localRequest = onIo(work = {
                    val local = ArrayList<Pair<String, String>>() // title to url/query
                    if (sources.any { it == "Favorites" || it == "Bookmarks" || it == "History" }) Db(app).use { db ->
                        if ("Favorites" in sources) db.list("b", t, 3, fav = true).forEach { local.add(it.title to it.url) }
                        if ("Bookmarks" in sources) db.list("b", t, 3).forEach { e ->
                            if (local.none { it.second == e.url }) local.add(e.title to e.url)
                        }
                        if ("History" in sources) db.list("h", t, 5).forEach { e ->
                            if (local.none { it.second == e.url }) local.add(e.title to e.url)
                        }
                    }
                    val pastSearches = if ("Search history" in sources) {
                        try {
                            val arr = org.json.JSONArray(prefs.prefString("search_history", "[]"))
                            List(arr.length()) { arr.getString(it) }
                                .filter { it.contains(t, true) && !it.equals(t, true) }.take(3)
                        } catch (_: Exception) { emptyList() }
                    } else emptyList()
                    local to pastSearches
                }) { (local, pastSearches) ->
                        if (!valid()) return@onIo
                        (local + openTabs).distinctBy { it.second }.take(6).forEach { (title, u) ->
                            suggestions.addView(suggestRow(R.drawable.i_clock, "$title\n$u", u) { submit(u) }, -1, dp(54))
                        }
                        pastSearches.forEach { word ->
                            suggestions.addView(suggestRow(R.drawable.i_clock, word, word) { submitSearch(word) }, -1, dp(50))
                        }
                        if ("Search engine" in sources) remoteRequest = suggest(t) { words ->
                            if (valid()) words.forEach { word ->
                                suggestions.addView(suggestRow(R.drawable.i_search, word, word) { submitSearch(word) }, -1, dp(50))
                            }
                        }
                }
            }
            pending = task
            debounce.postDelayed(task, 250)
        }
        override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
    })
    if (page) {
        val current = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(6), 0) }
        current.addView(ImageView(this).apply {
            setImageResource(R.drawable.i_clock); setPadding(dp(6), dp(6), dp(6), dp(6))
        }, dp(36), dp(36))
        current.addView(label("${tab.title}\n$url", 13f).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        current.addView(icon(R.drawable.i_fill) { input.setText(url); input.setSelection(input.length()) }, dp(42), dp(52))
        content.addView(current)
    }
    content.addView(ScrollView(this).apply { addView(suggestions) })
    dialog.setContentView(content)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        if (tab.incognito) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setGravity(when {
            !page && prefs.prefString("search_location", "Address bar") == "Homepage" -> Gravity.CENTER
            prefs.prefInt("toolbar_mode", 0) in 2..3 -> Gravity.BOTTOM
            else -> Gravity.TOP
        })
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    input.setText(prefill ?: query); input.requestFocus(); if (prefill == null) input.selectAll() else input.setSelection(input.length())
    showTabDialog(owner, dialog) {
        generation++
        cancelRequests()
    }
    dialog.window?.setLayout(-1, -2)
}


/** Records a search query for the "Search history" suggestion source. */
internal fun MainActivity.recordSearch(query: String) {
    val q = query.trim()
    if (q.isEmpty() || q.length > 2048 || state(web).incognito || "Search history" !in enabledSuggestionSources()) return
    try {
        val arr = org.json.JSONArray(prefs.prefString("search_history", "[]"))
        val out = org.json.JSONArray()
        out.put(q)
        for (i in 0 until arr.length()) {
            val v = arr.getString(i)
            if (!v.equals(q, true) && out.length() < 50) out.put(v)
        }
        prefs.edit().putString("search_history", out.toString()).apply()
    } catch (_: Exception) {}
}

internal var MainActivity.searchBarView: View?
    get() = holder.findViewWithTag("zero-search-toolbar")
    set(value) {
        holder.findViewWithTag<View>("zero-search-toolbar")?.let { holder.removeView(it) }
        if (value != null) holder.addView(value)
    }

private fun searchQuery(url: String): Pair<String, String>? {
    val uri = siteUri(url, httpsOnly = true) ?: return null
    for ((name, prefix) in engines) {
        val engine = Uri.parse(prefix)
        if (!uri.sameWebOrigin(engine) || uri.encodedPath != engine.encodedPath) continue
        val key = engine.query?.substringBefore('=') ?: continue
        val query = uri.getQueryParameter(key)?.takeIf { it.isNotBlank() && it.length <= 2048 } ?: continue
        return name to query
    }
    return null
}

/** Chip bar of enabled search engines, shown over search result pages. */
internal fun MainActivity.updateSearchToolbar(url: String?) {
    val tab = state(web)
    if (!tab.page || tab.localPage || tab.failedNavigation || fullscreen || !prefs.prefBool("search_toolbar", true)) {
        searchBarView = null
        return
    }
    val (current, query) = searchQuery(url ?: tab.location()) ?: run { searchBarView = null; return }
    val enabled = enabledToolbarEngines()
    if (enabled.isEmpty()) { searchBarView = null; return }
    val key = listOf(current, query, enabled)
    if ((searchBarView as? ViewGroup)?.getChildAt(0)?.tag == key) return
    val chips = LinearLayout(this).apply {
        tag = key
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(10), dp(6), dp(10), dp(6))
        setBackgroundColor(-1)
    }
    enabled.forEach { name ->
        val selected = name == current
        chips.addView(label(name, 13f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(7), dp(16), dp(7))
            setTextColor(if (selected) ACCENT else TEXT)
            background = round(if (selected) 0xFFE8EEFF.toInt() else 0, 18, true,
                if (selected) ACCENT else 0xFFDDDDDD.toInt())
            setOnClickListener {
                if (!selected) engines[name]?.let { open(it + Uri.encode(query)) }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), 0, dp(4), 0) })
    }
    val scroll = HorizontalScrollView(this).apply {
        tag = "zero-search-toolbar"
        isHorizontalScrollBarEnabled = false
        addView(chips)
    }
    scroll.layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
    searchBarView = scroll
}
