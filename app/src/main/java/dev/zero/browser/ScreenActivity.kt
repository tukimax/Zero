package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.*
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import java.io.File

val engines = linkedMapOf(
    "Baidu" to "https://www.baidu.com/s?wd=",
    "Google" to "https://www.google.com/search?q=",
    "Bing" to "https://www.bing.com/search?q=",
    "Metaso" to "https://metaso.cn/?q=",
    "Sogou" to "https://www.sogou.com/web?query=",
    "Toutiao" to "https://so.toutiao.com/search?keyword=",
    "ShenMa" to "https://m.sm.cn/s?q=",
    "360 Search" to "https://www.so.com/s?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q="
)

/** Search engines shown in the search toolbar, in user order. */
fun android.content.Context.toolbarEngines(): List<String> {
    val saved = zeroPrefs.prefString("toolbar_order", "").split(",").filter { it in engines }.distinct()
    return saved + engines.keys.filter { it !in saved }
}

fun android.content.Context.enabledToolbarEngines(): List<String> {
    val raw = zeroPrefs.prefString("toolbar_engines", "")
    val enabled = if (!zeroPrefs.contains("toolbar_engines")) engines.keys - "DuckDuckGo" else raw.split(",").filter { it in engines }.toSet()
    return toolbarEngines().filter { it in enabled }
}

val engineShortcuts = mapOf(
    "Baidu" to "bd", "Google" to "gg", "Bing" to "bn", "Metaso" to "mt",
    "Sogou" to "sg", "Toutiao" to "tt", "ShenMa" to "sm", "360 Search" to "qh",
    "DuckDuckGo" to "dd"
)

/** The query may replace one %s placeholder or follow an existing prefix.
 *  Changing the search term must never change the destination origin. */
internal fun validEngineUrl(template: String): Boolean {
    if (template.length !in 1..4096 || template.indexOf("%s") != template.lastIndexOf("%s")) return false
    fun sample(word: String) = siteUri(if ("%s" in template) template.replace("%s", word) else template + word, true)
    val first = sample("zero") ?: return false
    return sample("search")?.sameWebOrigin(first) == true
}

internal fun engineUrl(template: String, query: String): String {
    val encoded = Uri.encode(query)
    return if ("%s" in template) template.replace("%s", encoded) else template + encoded
}

// Parsed on every address-bar keystroke, so the result is keyed on the stored text.
private var customEngineCache: Pair<String, Map<String, Pair<String, String>>>? = null

/** User-added search engines: name -> (URL template, shortcut). */
fun android.content.Context.customEngines(): Map<String, Pair<String, String>> {
    val raw = zeroPrefs.prefString("custom_engines", "[]")
    customEngineCache?.takeIf { it.first == raw }?.let { return it.second }
    val out = linkedMapOf<String, Pair<String, String>>()
    try {
        val arr = org.json.JSONArray(raw)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val url = o.optString("url")
            if (name.length !in 1..128 || name in engines || !validEngineUrl(url)) continue
            out[name] = url to o.optString("shortcut", "").take(16)
        }
    } catch (_: Exception) {}
    customEngineCache = raw to out
    return out
}

fun android.content.Context.allEngines(): Map<String, String> =
    engines + customEngines().mapValues { it.value.first }

fun android.content.Context.allShortcuts(): Map<String, String> {
    val out = engineShortcuts.entries.associate { it.value to it.key }.toMutableMap()
    customEngines().forEach { (name, v) -> if (v.second.isNotBlank() && v.second !in out) out[v.second] = name }
    return out
}

val suggestionSources = listOf("Favorites", "Bookmarks", "Open tabs", "History", "Search engine", "Search history")

fun android.content.Context.enabledSuggestionSources(): Set<String> {
    val p = zeroPrefs
    val selected = if (p.contains("suggest_sources")) {
        p.prefString("suggest_sources", "").split(",").filter { it in suggestionSources }.toSet()
    } else suggestionSources.dropLast(1).toSet()
    return if (p.contains("suggest_sources") && p.prefBool("suggest_on", true)) selected else selected - "Search engine"
}

class ScreenActivity : Activity() {
    internal val store by lazy { zeroPrefs }
    internal lateinit var list: LinearLayout
    internal var title0 = "Settings"
    internal var changed = false
    internal var resultDelivered = false
    internal var currentHost = ""
    internal var search: EditText? = null
    internal var exportMask = booleanArrayOf(true, true, false, true)
    internal var screenGeneration = 0
    internal var previewRequest: java.util.concurrent.Future<*>? = null
    internal var previewGeneration = 0
    internal var customPreview: WebView? = null
    internal var customTab = "Logo"
    internal var customPanel: LinearLayout? = null
    internal var customFilterInput: EditText? = null
    internal var saveNewEngine: (() -> Unit)? = null
    internal var netLogFilter = "All"
    internal var netLogSearch = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        changed = state?.getBoolean("changed") == true
        state?.getBooleanArray("exportMask")?.takeIf { it.size == 4 }?.let { exportMask = it }
        title0 = intent.getStringExtra("title") ?: "Settings"
        val displayTitle = if (title0.startsWith("Site setting: "))
            when (title0.removePrefix("Site setting: ")) {
                "textZoom" -> "Text size"
                "userAgent" -> "User-agent"
                else -> siteSettingDefs.firstOrNull { it.key == title0.removePrefix("Site setting: ") }?.label ?: title0
            }
        else if (title0.startsWith("Select action:")) "Select action"
        else title0
        currentHost = intent.getStringExtra("host") ?: ""
        if (title0 == "Customization") {
            setContentView(buildCustomization())
            return
        }
        if (title0 == "Downloads") {
            startActivity(Intent(this, DownloadsActivity::class.java))
            finish()
            return
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(-1) }
        val headWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(R.drawable.i_arrow) { finish() }, dp(48), dp(48))
        head.addView(label(displayTitle, 16f).apply { setPadding(dp(4), 0, 0, 0); typeface = Typeface.DEFAULT_BOLD }, -2, dp(48))
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        when (title0) {
            "User-agent" -> head.addView(icon(R.drawable.i_plus) { addUserAgentDialog() }, dp(44), dp(48))
            "Search engine" -> head.addView(icon(R.drawable.i_plus) { open("New search engine") }, dp(44), dp(48))
            "New search engine" -> head.addView(label("SAVE", 13f).apply {
                setTextColor(TEXT); setPadding(dp(4), 0, dp(14), 0)
                setOnClickListener { saveNewEngine?.invoke() }
            }, -2, dp(48))
            "All sites" -> head.addView(icon(R.drawable.i_plus) { addSiteDialog { host -> open("Site: $host") } }, dp(44), dp(48))
            "Font" -> head.addView(icon(R.drawable.i_plus) { pickFont() }, dp(44), dp(48))
            "Custom filters" -> {
                head.addView(icon(R.drawable.i_help) {
                    AlertDialog.Builder(this).setTitle("Custom filters")
                        .setMessage("Use Adblock Plus syntax, one rule per line. Start comments with !.\n\n" +
                            "Block a host:\n||ads.example.com^\n\n" +
                            "Block third-party scripts:\n||ads.example.com^\$script,third-party\n\n" +
                            "Allow a script on one site:\n@@||ads.example.com/app.js\$script,domain=example.org\n\n" +
                            "Hide an element:\nexample.org##.ad-banner\n\n" +
                            "Allow a hidden element:\nexample.org#@#.ad-banner\n\n" +
                            "“Mark as ad” saves rules here. Unsupported rules are skipped.")
                        .setPositiveButton("OK", null).show()
                }, dp(44), dp(48))
                head.addView(label("SAVE", 13f).apply {
                    setTextColor(TEXT); setPadding(dp(4), 0, dp(14), 0)
                    setOnClickListener {
                        customFilterInput?.let {
                            val saved = AdBlock.saveCustomFilters(this@ScreenActivity, it.text.toString())
                            if (saved) changed = true
                            Toast.makeText(this@ScreenActivity, if (saved) "Custom filters saved" else "Filter limit reached", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, -2, dp(48))
            }
            "Network log" -> {
                head.addView(icon(R.drawable.i_search) {
                    val input = EditText(this).apply {
                        hint = "Filter by URL"; setText(netLogSearch); setSingleLine()
                    }
                    AlertDialog.Builder(this).setTitle("Search").setView(input)
                        .setPositiveButton("OK") { _, _ -> netLogSearch = input.text.toString().trim(); renderScreen() }
                        .setNegativeButton("Cancel", null).show()
                }, dp(44), dp(48))
                head.addView(icon(R.drawable.i_reload) { renderScreen() }, dp(44), dp(48))
            }
            "Filter subscriptions" -> {
                head.addView(icon(R.drawable.i_plus) { addSubscriptionDialog() }, dp(40), dp(48))
                head.addView(label("UPDATE", 13f).apply {
                    setTextColor(ACCENT); setPadding(dp(4), 0, dp(12), 0)
                    setOnClickListener { updateSubscriptionsUi() }
                }, -2, dp(48))
            }
            "Customize menu" -> head.addView(label("RESET", 13f).apply {
                setTextColor(0xFFC0392B.toInt()); setPadding(dp(8), 0, dp(12), 0); setOnClickListener {
                    store.edit().remove("menu").remove("menu_added").apply(); changed = true; renderScreen()
                }
            }, -2, dp(48))
            "Site configuration" -> if (currentHost.isNotEmpty()) head.addView(label("RESET", 13f).apply {
                setTextColor(0xFFC0392B.toInt()); setPadding(dp(8), 0, dp(12), 0); setOnClickListener {
                    SiteConfig.clear(this@ScreenActivity, currentHost)
                    store.edit().remove("site_enabled_$currentHost").apply()
                    changed = true; renderScreen()
                }
            }, -2, dp(48))
            "Customize context menu" -> head.addView(label("RESET", 13f).apply {
                setTextColor(0xFFC0392B.toInt()); setPadding(dp(8), 0, dp(12), 0); setOnClickListener {
                    store.edit().remove("ctxmenu").apply(); changed = true; renderScreen()
                }
            }, -2, dp(48))
        }
        headWrap.addView(head, -1, dp(48))
        headWrap.addView(View(this).apply { setBackgroundColor(0xFFEEEEEE.toInt()) }, -1, dp(1))
        root.addView(headWrap)
        if (title0 == "Settings") {
            val box = EditText(this).apply {
                hint = "Search"; setSingleLine(); textSize = 14f; background = round(0xFFEFEFEF.toInt(), 24)
                setPadding(dp(16), 0, dp(16), 0)
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable) = renderScreen()
                    override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                })
            }
            search = box
            root.addView(box, LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(dp(14), dp(4), dp(14), dp(6)) })
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        renderScreen()
    }

    override fun finish() {
        // Never overwrite a result that already carries data (e.g. open_url).
        if (changed && !resultDelivered) setResult(RESULT_OK)
        super.finish()
    }

    internal fun finishWithResult(data: Intent) {
        resultDelivered = true
        setResult(RESULT_OK, data)
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBooleanArray("exportMask", exportMask)
        outState.putBoolean("changed", changed)
    }

    override fun onDestroy() {
        previewRequest?.cancel(true)
        try {
            customPreview?.let { preview ->
                (preview.parent as? ViewGroup)?.removeView(preview)
                preview.stopLoading()
                preview.webViewClient = WebViewClient()
                preview.destroy()
            }
        } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in onDestroy", err) }
        customPreview = null
        super.onDestroy()
    }

    internal fun open(name: String) {
        startActivityForResult(Intent(this, ScreenActivity::class.java).putExtra("title", name).putExtra("host", currentHost), 5)
    }

    internal fun add(text: CharSequence, icon: Int = 0, enabled: Boolean = true, end: Int = 0, click: () -> Unit = {}) {
        list.addView(label("", 14.5f).apply {
            this.text = text
            alpha = if (enabled) 1f else .4f
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, end, 0)
            compoundDrawablePadding = dp(18)
            minHeight = dp(56)
            setPadding(dp(16), dp(7), dp(16), dp(7))
            if (enabled) setOnClickListener { click() }
        }, -1, -2)
    }

    internal fun addRow(name: String, sub: String? = null, icon: Int = 0, end: Int = 0, click: () -> Unit = {}) {
        add(if (sub.isNullOrEmpty()) name else two(name, sub), icon, true, end, click)
    }

    internal fun two(name: String, value: String): CharSequence = SpannableString("$name\n$value").apply {
        setSpan(RelativeSizeSpan(.82f), name.length, length, 0)
        setSpan(ForegroundColorSpan(0xFF777777.toInt()), name.length, length, 0)
    }

    internal fun header(text: String) {
        list.addView(label(text, 12.5f).apply {
            setTextColor(ACCENT); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.BOTTOM; setPadding(dp(16), dp(10), dp(16), dp(3))
        }, -1, dp(34))
    }

    internal fun note(text: String) {
        list.addView(label(text, 11.5f).apply {
            setTextColor(MUTED); setPadding(dp(16), dp(6), dp(16), dp(6)); gravity = Gravity.TOP
            setLineSpacing(0f, 1.2f)
        }, -1, -2)
    }

    internal fun toggleRow(name: String, sub: String? = null, key: String, def: Boolean, onChange: ((Boolean) -> Unit)? = null) {
        val on = store.prefBool(key, def)
        addRow(name, sub, end = if (on) R.drawable.i_select_on else R.drawable.i_select_off) {
            val now = !store.prefBool(key, def)
            store.edit().putBoolean(key, now).apply()
            changed = true
            onChange?.invoke(now)
            renderScreen()
        }
    }

    internal fun chooseRow(name: String, sub: String?, current: String, options: Array<String>, onPick: (String) -> Unit) {
        add(if (sub.isNullOrEmpty()) two(name, current) else two(name, "$current • $sub")) {
            val idx = options.indexOf(current).let { if (it < 0) 0 else it }
            AlertDialog.Builder(this).setTitle(name)
                .setSingleChoiceItems(options, idx) { d, i ->
                    d.dismiss(); onPick(options[i]); changed = true; renderScreen()
                }.show()
        }
    }

    internal fun renderScreen() {
        screenGeneration++
        list.removeAllViews()
        when (title0) {
            "Settings" -> settingsHome()
            "General" -> generalScreen()
            "User-agent" -> userAgentScreen()
            "Search settings" -> searchSettingsScreen()
            "Search engine" -> searchEngineScreen()
            "New search engine" -> newSearchEngineScreen()
            "Search toolbar" -> searchToolbarScreen()
            "Privacy" -> privacyScreen()
            "Advanced" -> advancedScreen()
            "Night mode" -> nightScreen()
            "Reader mode" -> readerScreen()
            "Toolbar settings" -> toolbarScreen()
            "Customize menu" -> customizeMenuScreen()
            "Customize context menu" -> customizeContextScreen()
            "Ad blocking" -> adblockScreen()
            "Custom filters" -> customFiltersScreen()
            "Filter subscriptions" -> subscriptionsScreen()
            "Site configuration" -> if (currentHost.isNotEmpty()) siteEditorScreen(currentHost)
                else siteConfigScreen()
            "All sites" -> allSitesScreen()
            "Password manager" -> passwordManagerScreen()
            "Passwords" -> passwordsScreen()
            "Never save sites" -> neverSaveScreen()
            "Font" -> fontScreen()
            "Gestures" -> gesturesScreen()
            "Video player gestures" -> videoGesturesScreen()
            "Keyboard shortcuts" -> keyboardShortcutsScreen()
            "Scripts" -> scriptsScreen()
            "Resource sniffer" -> snifferScreen()
            "Network log" -> networkLogScreen()
            else -> when {
                title0.startsWith("Site setting: ") -> siteSettingScreen(title0.removePrefix("Site setting: "))
                title0.startsWith("Site: ") -> siteEditorScreen(title0.removePrefix("Site: ").ifEmpty { null })
                title0.startsWith("Select action:") -> selectActionScreen(title0.removePrefix("Select action:"))
                else -> {
                    note("This screen is not available.")
                }
            }
        }
    }

    // ------------------------------------------------------------------ Settings home

    internal fun settingsHome() {
        val q = search?.text?.toString()?.trim()?.lowercase() ?: ""
        data class HomeRow(val name: String, val icon: Int, val screen: String)
        val main = listOf(
            HomeRow("General", R.drawable.i_wrench, "General"),
            HomeRow("Customization", R.drawable.i_palette, "Customization"),
            HomeRow("Privacy", R.drawable.i_shield, "Privacy"),
            HomeRow("Advanced", R.drawable.i_sliders, "Advanced"),
            HomeRow("Scripts", R.drawable.i_code, "Scripts")
        )
        if (q.isEmpty()) {
            main.forEach { r ->
                list.addView(label(r.name, 14f).apply {
                    setCompoundDrawablesRelativeWithIntrinsicBounds(r.icon, 0, 0, 0)
                    compoundDrawablePadding = dp(18); setPadding(dp(18), 0, dp(18), 0)
                    setOnClickListener { open(r.screen) }
                }, -1, dp(64))
            }
            return
        }
        val index = listOf(
            "Search engine" to "Search settings", "Search suggestions" to "Search settings", "Search toolbar" to "Search settings",
            "User-agent" to "User-agent", "Clear data" to "General",
            "Ad blocking" to "Ad blocking", "Site configuration" to "Site configuration", "Password manager" to "Password manager",
            "Night mode" to "Night mode", "Night filter" to "Night mode", "Force dark" to "Night mode",
            "Reader mode" to "Reader mode", "Toolbar settings" to "Toolbar settings", "Customize menu" to "Customize menu",
            "Customize context menu" to "Customize context menu", "Language" to "General", "Homepage" to "General",
            "Orientation" to "General", "Download location" to "General", "Download manager" to "General",
            "Video player gestures" to "Video player gestures", "Clear data on exit" to "General", "Font" to "Font",
            "Gestures" to "Gestures", "Import/export bookmarks" to "General", "Import data" to "General",
            "Export data" to "General", "Restore tabs on startup" to "General", "Show toast to undo closing tab" to "General",
            "Set as default browser" to "General", "Do not track" to "Privacy", "Disable WebRTC" to "Privacy",
            "Do not sell or share data" to "Privacy", "Force zoom" to "Advanced", "Show sniffer button" to "Advanced",
            "Disable Custom Tabs" to "Advanced", "Ignore SSL certificate warnings" to "Advanced",
            "Custom filters" to "Custom filters", "Filter subscriptions" to "Filter subscriptions", "Scripts" to "Scripts"
        )
        var shown = 0
        index.filter { it.first.contains(q, true) || it.second.contains(q, true) }.distinctBy { it.first + "|" + it.second }.forEach { (name, screen) ->
            addRow(name, screen) { open(screen) }
            shown++
        }
        if (shown == 0) note("No settings match \"$q\"")
    }

    // ------------------------------------------------------------------ General + sub screens

    internal val readerThemes = arrayOf(
        Triple("#FFFFFF", "#222222", "White"),
        Triple("#F7F0E3", "#3A2E1F", "Sepia"),
        Triple("#DDF5E3", "#1F3A29", "Green"),
        Triple("#3A3A3A", "#EDEDED", "Dark"),
        Triple("#000000", "#FFFFFF", "Black")
    )

    // ------------------------------------------------------------------ Pickers / results

    override fun onActivityResult(requestCode: Int, result: Int, data: Intent?) {
        super.onActivityResult(requestCode, result, data)
        if (requestCode == 5) {
            if (result == RESULT_OK) {
                val openUrl = data?.getStringExtra("open_url")
                if (openUrl != null) {
                    resultDelivered = true
                    setResult(RESULT_OK, data)
                    finish()
                    return
                }
                changed = true
            }
            renderScreen()
            return
        }
        if (result != RESULT_OK || requestCode !in 10..18) return
        val uri = data?.data ?: return
        val granted = if (requestCode == 18) isExternalContent(uri)
            else hasDocumentGrant(uri, write = requestCode == 10 || requestCode == 13 || requestCode == 14)
        if (!granted) {
            Toast.makeText(this, "Unsupported file location", Toast.LENGTH_SHORT).show()
            return
        }
        val mask = exportMask.copyOf()
        // File I/O (backup/bookmarks/CSV/font/background) off the main thread.
        val executor = if (requestCode == 12 || requestCode == 13) BrowserIo.vault else BrowserIo.writes
        executor.execute {
            var toast: String? = null
            var longToast = false
            var refresh = false
            var markChanged = false
            var refreshPreview = false
            try {
                when (requestCode) {
                    10 -> {
                        exportDocument(uri) { Backup.exportJson(this, mask[0], mask[1], mask[2], mask[3], it) }
                        toast = "Data exported"
                    }
                    11 -> {
                        val text = documentInput(uri).use { it.readTextLimited() }
                        val ok = Backup.importJson(this, text)
                        markChanged = ok; refresh = ok
                        toast = if (ok) "Data imported" else "Invalid backup file"
                    }
                    12 -> {
                        val text = documentInput(uri).use { it.readTextLimited(CSV_LIMIT) }
                        val n = PasswordVault.importCsv(this, text)
                        markChanged = n > 0; refresh = n > 0
                        toast = if (n < 0) "Unable to update password vault" else "Imported $n passwords"
                    }
                    13 -> {
                        exportDocument(uri, CSV_LIMIT) { PasswordVault.exportCsv(this, it) }
                        toast = "Passwords exported. Delete the file after use."
                        longToast = true
                    }
                    14 -> {
                        exportDocument(uri) { BookmarkHtml.export(this, it) }
                        toast = "Bookmarks exported"
                    }
                    15 -> {
                        val text = documentInput(uri).use { it.readTextLimited() }
                        val n = BookmarkHtml.import(this, text)
                        markChanged = true; refresh = true
                        toast = "Imported $n bookmarks"
                    }
                    16 -> {
                        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "font"
                        val ext = if (name.endsWith(".otf", true)) "otf" else "ttf"
                        val file = File(userFilesDir(), "font_" + System.currentTimeMillis() + "." + ext)
                        importAsset(uri, file, image = false)
                        val list = customFonts().toMutableList()
                        list.add(name to file.name)
                        saveCustomFonts(list)
                        store.edit().putString("font", "custom:${file.name}").apply()
                        markChanged = true; refresh = true
                        toast = "Font added"
                    }
                    17 -> {
                        val dir = userFilesDir()
                        val mime = contentResolver.getType(uri) ?: ""
                        val path = uri.lastPathSegment ?: ""
                        val ext = when {
                            mime.contains("png") || path.endsWith(".png", true) -> "png"
                            mime.contains("webp") || path.endsWith(".webp", true) -> "webp"
                            mime.contains("gif") || path.endsWith(".gif", true) -> "gif"
                            else -> "jpg"
                        }
                        val old = store.prefString("bg_image", "")
                        val file = File(dir, "home_bg_${System.nanoTime()}.$ext")
                        importAsset(uri, file, image = true)
                        if (old.startsWith("home_bg") && old == File(old).name && old != file.name) {
                            try { File(dir, old).delete() } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in onActivityResult", err) }
                        }
                        store.edit().putString("bg_image", file.name).apply()
                        markChanged = true; refreshPreview = true
                    }
                    18 -> {
                        Downloads.selectLocation(this, uri.toString())
                        markChanged = true; refresh = true
                    }
                }
            } catch (_: ExportLimitException) {
                toast = if (requestCode == 13) "Too many passwords or CSV exceeds 4 MiB"
                    else "Too many entries or file exceeds 16 MiB"
                longToast = true
            } catch (e: Exception) {
                toast = "Unable to read or write file"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (markChanged) changed = true
                toast?.let { Toast.makeText(this, it, if (longToast) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
                if (refreshPreview) refreshCustomPreview()
                if (refresh && title0 != "Customization") renderScreen()
            }
        }
    }

    private fun importAsset(uri: Uri, file: File, image: Boolean) {
        try {
            documentInput(uri).use { input ->
                file.outputStream().use { input.copyLimitedTo(it, IMPORT_LIMIT) }
            }
            if (image) {
                val info = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, info)
                require(info.outWidth in 1..8192 && info.outHeight in 1..8192 &&
                    info.outWidth.toLong() * info.outHeight <= 20_000_000L)
            } else {
                val signature = java.io.DataInputStream(file.inputStream()).use { it.readInt() }
                require(signature == 0x00010000 || signature == 0x4f54544f || signature == 0x74746366)
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}
