package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.*
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import java.io.File
import java.text.DateFormat
import java.util.Date

val engines = linkedMapOf(
    "Google" to "https://www.google.com/search?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q=",
    "Bing" to "https://www.bing.com/search?q="
)

class ScreenActivity : Activity() {
    private val store by lazy { zeroPrefs }
    private lateinit var list: LinearLayout
    private var title0 = "Settings"
    private var changed = false
    private var currentHost = ""
    private var search: EditText? = null
    private var exportMask = booleanArrayOf(true, true, true, true)
    private var customPreview: WebView? = null
    private var customTab = "Logo"
    private var customPanel: LinearLayout? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title0 = intent.getStringExtra("title") ?: "Settings"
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
        head.addView(label(title0, 16f).apply { setPadding(dp(4), 0, 0, 0); typeface = Typeface.DEFAULT_BOLD }, -2, dp(48))
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        when (title0) {
            "User-agent" -> head.addView(icon(R.drawable.i_plus) { addUserAgentDialog() }, dp(44), dp(48))
            "Font" -> head.addView(icon(R.drawable.i_plus) { pickFont() }, dp(44), dp(48))
            "Filter subscriptions" -> {
                head.addView(icon(R.drawable.i_plus) { addSubscriptionDialog() }, dp(40), dp(48))
                head.addView(label("UPDATE", 13f).apply {
                    setTextColor(ACCENT); setPadding(dp(4), 0, dp(12), 0)
                    setOnClickListener { updateSubscriptionsUi() }
                }, -2, dp(48))
            }
            "Customize menu" -> head.addView(label("RESET", 13f).apply {
                setTextColor(0xFFC0392B.toInt()); setPadding(dp(8), 0, dp(12), 0); setOnClickListener {
                    store.edit().remove("menu").apply(); changed = true; renderScreen()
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
        if (changed) setResult(RESULT_OK)
        super.finish()
    }

    private fun open(name: String) {
        startActivityForResult(Intent(this, ScreenActivity::class.java).putExtra("title", name).putExtra("host", currentHost), 5)
    }

    private fun add(text: CharSequence, icon: Int = 0, enabled: Boolean = true, end: Int = 0, click: () -> Unit = {}) {
        list.addView(label("", 12.5f).apply {
            this.text = text
            alpha = if (enabled) 1f else .4f
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, end, 0)
            compoundDrawablePadding = dp(18)
            minHeight = dp(56)
            setPadding(dp(16), dp(7), dp(16), dp(7))
            if (enabled) setOnClickListener { click() }
        }, -1, -2)
    }

    private fun addRow(name: String, sub: String? = null, icon: Int = 0, end: Int = 0, click: () -> Unit = {}) {
        add(if (sub.isNullOrEmpty()) name else two(name, sub), icon, true, end, click)
    }

    private fun two(name: String, value: String): CharSequence = SpannableString("$name\n$value").apply {
        setSpan(RelativeSizeSpan(.82f), name.length, length, 0)
        setSpan(ForegroundColorSpan(0xFF777777.toInt()), name.length, length, 0)
    }

    private fun header(text: String) {
        list.addView(label(text, 12.5f).apply {
            setTextColor(ACCENT); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.BOTTOM; setPadding(dp(16), dp(10), dp(16), dp(3))
        }, -1, dp(34))
    }

    private fun note(text: String) {
        list.addView(label(text, 11.5f).apply {
            setTextColor(MUTED); setPadding(dp(16), dp(6), dp(16), dp(6)); gravity = Gravity.TOP
            setLineSpacing(0f, 1.2f)
        }, -1, -2)
    }

    private fun toggleRow(name: String, sub: String? = null, key: String, def: Boolean, onChange: ((Boolean) -> Unit)? = null) {
        val on = store.prefBool(key, def)
        addRow(name, sub, end = if (on) R.drawable.i_on else R.drawable.i_off) {
            val now = !store.prefBool(key, def)
            store.edit().putBoolean(key, now).apply()
            changed = true
            onChange?.invoke(now)
            renderScreen()
        }
    }

    private fun chooseRow(name: String, sub: String?, current: String, options: Array<String>, onPick: (String) -> Unit) {
        add(if (sub.isNullOrEmpty()) two(name, current) else two(name, "$current • $sub")) {
            val idx = options.indexOf(current).let { if (it < 0) 0 else it }
            AlertDialog.Builder(this).setTitle(name)
                .setSingleChoiceItems(options, idx) { d, i ->
                    d.dismiss(); onPick(options[i]); changed = true; renderScreen()
                }.show()
        }
    }

    private fun renderScreen() {
        list.removeAllViews()
        when (title0) {
            "Settings" -> settingsHome()
            "General" -> generalScreen()
            "User-agent" -> userAgentScreen()
            "Search settings" -> searchSettingsScreen()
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
            "Site configuration" -> siteConfigScreen()
            "Password manager" -> passwordManagerScreen()
            "Passwords" -> passwordsScreen()
            "Never save sites" -> neverSaveScreen()
            "Font" -> fontScreen()
            "Gestures" -> gesturesScreen()
            "Scripts" -> scriptsScreen()
            "Resource sniffer" -> snifferScreen()
            "Network log" -> networkLogScreen()
            else -> when {
                title0.startsWith("Site: ") -> siteEditorScreen(title0.removePrefix("Site: ").ifEmpty { null })
                else -> {
                    note("This screen is not available.")
                }
            }
        }
    }

    // ------------------------------------------------------------------ Settings home

    private fun settingsHome() {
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
                list.addView(label(r.name, 17f).apply {
                    setCompoundDrawablesRelativeWithIntrinsicBounds(r.icon, 0, 0, 0)
                    compoundDrawablePadding = dp(18); setPadding(dp(18), 0, dp(18), 0)
                    setOnClickListener { open(r.screen) }
                }, -1, dp(64))
            }
            return
        }
        val index = listOf(
            "Search engine" to "Search settings", "Search suggestions" to "Search settings", "Search toolbar" to "Search settings",
            "Search engine" to "Search settings", "User-agent" to "User-agent", "Clear data" to "General",
            "Ad blocking" to "Ad blocking", "Site configuration" to "Site configuration", "Password manager" to "Password manager",
            "Night mode" to "Night mode", "Night filter" to "Night mode", "Force dark" to "Night mode",
            "Reader mode" to "Reader mode", "Toolbar settings" to "Toolbar settings", "Customize menu" to "Customize menu",
            "Customize context menu" to "Customize context menu", "Language" to "General", "Homepage" to "General",
            "Orientation" to "General", "Download location" to "General", "Download manager" to "General",
            "External video player" to "General", "Clear data on exit" to "General", "Font" to "Font",
            "Gestures" to "Gestures", "Import/export bookmarks" to "General", "Import data" to "General",
            "Export data" to "General", "Restore tabs on startup" to "General", "Show toast to undo closing tab" to "General",
            "Set as default browser" to "General", "Do not track" to "Privacy", "Disable WebRTC" to "Privacy",
            "Do not sell or share data" to "Privacy", "Force zoom" to "Advanced", "Show sniffer button" to "Advanced",
            "Enable webpage debugging" to "Advanced", "Disable Custom Tabs" to "Advanced", "Ignore SSL certificate warnings" to "Advanced",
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

    private fun generalScreen() {
        addRow("User-agent", store.getString("ua", "Default"), click = { open("User-agent") })
        addRow("Clear data") { clearDataDialog("Clear data", "11001") { wipe(it) } }
        addRow("Ad blocking") { open("Ad blocking") }
        addRow("Site configuration") { open("Site configuration") }
        addRow("Password manager") { open("Password manager") }
        addRow("Night mode") { open("Night mode") }
        addRow("Reader mode") { open("Reader mode") }
        addRow("Toolbar settings") { open("Toolbar settings") }
        addRow("Customize menu") { open("Customize menu") }
        addRow("Customize context menu") { open("Customize context menu") }
        addRow("Language", "English") {
            AlertDialog.Builder(this).setTitle("Language")
                .setSingleChoiceItems(arrayOf("English"), 0) { d, _ -> d.dismiss() }.show()
        }
        addRow("Homepage", store.getString("home", "")!!.ifEmpty { "Default" }) { homepageDialog() }
        addRow("Search settings") { open("Search settings") }
        addRow("Orientation", arrayOf("System", "Auto", "Portrait", "Landscape")[store.getInt("orientation", 0).coerceIn(0, 3)]) {
            AlertDialog.Builder(this).setTitle("Orientation")
                .setSingleChoiceItems(arrayOf("System", "Auto", "Portrait", "Landscape"), store.getInt("orientation", 0)) { d, i ->
                    d.dismiss(); store.edit().putInt("orientation", i).apply(); changed = true; renderScreen()
                }.show()
        }
        addRow("Download location", Downloads.dir(this).absolutePath) {
            AlertDialog.Builder(this).setTitle("Download location").setMessage(Downloads.dir(this).absolutePath).setPositiveButton("OK", null).show()
        }
        chooseRow("Download manager", null, if (store.getInt("dlmanager", 0) == 0) "Built-in download manager" else "System download manager",
            arrayOf("Built-in download manager", "System download manager")) {
            store.edit().putInt("dlmanager", if (it.startsWith("Built-in")) 0 else 1).apply()
        }
        addRow("External video player", "System sharing") {
            AlertDialog.Builder(this).setMessage("When selecting an external video player to play the video, use")
                .setSingleChoiceItems(arrayOf("System sharing"), 0) { d, _ -> d.dismiss() }.show()
        }
        addRow("Clear data on exit", exitSummary()) {
            clearDataDialog("Clear data on exit", store.getString("exit", "0000") ?: "0000") {
                store.edit().putString("exit", it).apply(); changed = true; renderScreen()
            }
        }
        addRow("Font") { open("Font") }
        addRow("Gestures", "Gestures, shortcuts, function keys") { open("Gestures") }
        addRow("Import/export bookmarks") {
            AlertDialog.Builder(this).setTitle("Import/export bookmarks")
                .setItems(arrayOf("Export bookmarks", "Import bookmarks")) { _, i ->
                    if (i == 0) startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/html").putExtra(Intent.EXTRA_TITLE, "zero-bookmarks.html"), 14)
                    else startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/html"), 15)
                }.show()
        }
        addRow("Import data", "Restore from a Zero backup file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), 11)
        }
        addRow("Export data", "Export bookmarks, settings, scripts and ad filters") { exportDataDialog() }
        addRow("Restore tabs on startup", arrayOf("Don't restore", "Always restore", "Ask first")[store.getInt("restore", 0)]) {
            AlertDialog.Builder(this).setTitle("Restore tabs on startup")
                .setSingleChoiceItems(arrayOf("Don't restore", "Always restore", "Ask first"), store.getInt("restore", 0)) { d, i ->
                    d.dismiss(); store.edit().putInt("restore", i).apply(); changed = true; renderScreen()
                }.show()
        }
        toggleRow("Show toast to undo closing tab", "The toast will not be shown if incognito mode is on", "undo", false) {
            store.edit().putBoolean("undo", it).apply()
        } // store also read as int below for backward compatibility
        addRow("Set as default browser") {
            try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
            catch (_: Exception) { Toast.makeText(this, "Unable to open settings", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun exitSummary(): String {
        val m = (store.getString("exit", "0000") ?: "0000").padEnd(5, '0')
        val names = ArrayList<String>()
        if (m[0] == '1') names.add("Cache")
        if (m[1] == '1') names.add("History")
        if (m[2] == '1') names.add("Web storage")
        if (m[3] == '1') names.add("Cookies")
        if (m[4] == '1') names.add("Form data")
        return if (names.isEmpty()) "Off" else names.joinToString(", ")
    }

    private fun homepageDialog() {
        val current = store.getString("home", "") ?: ""
        val options = arrayOf("Default", "Custom URL")
        AlertDialog.Builder(this).setTitle("Homepage")
            .setSingleChoiceItems(options, if (current.isEmpty()) 0 else 1) { d, i ->
                d.dismiss()
                if (i == 0) {
                    store.edit().putString("home", "").apply(); changed = true; renderScreen()
                } else {
                    val input = EditText(this).apply { hint = "https://example.com"; setText(current); setSelection(text.length) }
                    AlertDialog.Builder(this).setTitle("Custom URL").setView(input)
                        .setPositiveButton("OK") { _, _ ->
                            val u = input.text.toString().trim()
                            store.edit().putString("home", if (u.isEmpty() || "://" in u) u else "https://$u").apply()
                            changed = true; renderScreen()
                        }.setNegativeButton("Cancel", null).show()
                }
            }.show()
    }

    private fun exportDataDialog() {
        val names = arrayOf("Bookmarks", "Favorites", "History", "Settings", "Passwords")
        val checked = booleanArrayOf(true, true, true, true, false)
        AlertDialog.Builder(this).setTitle("Export data")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                if (i == 4) checked[4] = false else checked[i] = on
            }
            .setPositiveButton("OK") { _, _ ->
                exportMask = booleanArrayOf(checked[0], checked[1], checked[2], checked[3])
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "zero-backup.json"), 10)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun clearDataDialog(title: String, current: String, done: (String) -> Unit) {
        // order: cache, form, history, web storage, cookies
        val m = current.padEnd(5, '0')
        val names = arrayOf("Cache", "Form data", "History", "Web storage", "Cookies (Login status)")
        val picked = booleanArrayOf(m[0] == '1', m[4] == '1', m[1] == '1', m[2] == '1', m[3] == '1')
        AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(names, picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("OK") { _, _ ->
                val mask = charArrayOf(
                    if (picked[0]) '1' else '0', // cache
                    if (picked[2]) '1' else '0', // history
                    if (picked[3]) '1' else '0', // web storage
                    if (picked[4]) '1' else '0', // cookies
                    if (picked[1]) '1' else '0'  // form data
                ).concatToString()
                done(mask)
                Toast.makeText(this, "Done", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun userAgentScreen() {
        val names = SiteConfig.allUserAgentNames(this)
        val selected = store.getString("ua", "Default") ?: "Default"
        names.forEach { name ->
            addRow(name, end = if (name == selected) R.drawable.i_on else R.drawable.i_off) {
                store.edit().putString("ua", name).apply(); changed = true; renderScreen()
            }
        }
        header("Advanced")
        val desktop = store.getString("desktop_ua", "Windows (Chrome)") ?: "Windows (Chrome)"
        addRow("User-agent in desktop mode", desktop) {
            val arr = names.toTypedArray()
            AlertDialog.Builder(this).setTitle("User-agent in desktop mode")
                .setSingleChoiceItems(arr, arr.indexOf(desktop).coerceAtLeast(0)) { d, i ->
                    d.dismiss(); store.edit().putString("desktop_ua", arr[i]).apply(); changed = true; renderScreen()
                }.show()
        }
    }

    private fun addUserAgentDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val name = EditText(this).apply { hint = "Name" }
        val ua = EditText(this).apply { hint = "User-agent string" }
        box.addView(name); box.addView(ua)
        AlertDialog.Builder(this).setTitle("Add user-agent").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val n = name.text.toString().trim(); val u = ua.text.toString().trim()
                if (n.isNotEmpty() && u.isNotEmpty()) {
                    SiteConfig.addCustomUserAgent(this, n, u)
                    store.edit().putString("ua", n).apply()
                    changed = true; renderScreen()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun searchSettingsScreen() {
        val enginesArr = engines.keys.toTypedArray()
        val curEngine = store.getString("engine", "Google") ?: "Google"
        addRow("Search engine", curEngine) {
            AlertDialog.Builder(this).setTitle("Search engine")
                .setSingleChoiceItems(enginesArr, enginesArr.indexOf(curEngine).coerceAtLeast(0)) { d, i ->
                    d.dismiss(); store.edit().putString("engine", enginesArr[i]).apply(); changed = true; renderScreen()
                }.show()
        }
        addRow("Search suggestions", "Favorites/Bookmarks/Open tabs/History/Search engine", end = if (store.getBoolean("suggest_on", true)) R.drawable.i_on else R.drawable.i_off) {
            val now = !store.getBoolean("suggest_on", true)
            store.edit().putBoolean("suggest_on", now).apply()
            // Keep the legacy int key in sync with the toggle.
            store.edit().putInt("suggest", if (now) 1 else 0).apply()
            changed = true; renderScreen()
        }
        addRow("Search toolbar", if (store.getBoolean("search_toolbar", true)) "Enabled" else "Disabled") {
            val opts = arrayOf("Enabled", "Disabled")
            val cur = if (store.getBoolean("search_toolbar", true)) 0 else 1
            AlertDialog.Builder(this).setTitle("Search toolbar").setSingleChoiceItems(opts, cur) { d, i ->
                d.dismiss(); store.edit().putBoolean("search_toolbar", i == 0).apply(); changed = true; renderScreen()
            }.show()
        }
    }

    private fun privacyScreen() {
        toggleRow("Do not track", null, "dnt", true) { changed = true }
        toggleRow("Disable WebRTC", null, "webrtc_off", false)
        toggleRow("Do not sell or share data", "Request the website not to sell or share my data to protect privacy (experimental)", "gpc", false)
    }

    private fun advancedScreen() {
        toggleRow("Enable force zoom", null, "forcezoom", false)
        toggleRow("Show sniffer button automatically", null, "sniffer_btn", false)
        toggleRow("Enable webpage debugging", null, "webdebug", false) { on ->
            try { WebView.setWebContentsDebuggingEnabled(on) } catch (_: Exception) { }
        }
        toggleRow("Disable Custom Tabs", "Skip redirect page when third-party apps open links via Custom Tabs", "disable_custom_tabs", false)
        val allowSsl = store.getBoolean("allowssl", false)
        addRow("Ignore SSL certificate warnings", (if (allowSsl) "Enabled • " else "") + "Be careful, ignoring ssl certificate warnings may make connection to website insecure",
            end = if (allowSsl) R.drawable.i_on else R.drawable.i_off) {
            if (!allowSsl) {
                AlertDialog.Builder(this).setTitle("Ignore SSL certificate warnings")
                    .setMessage("Ignoring SSL certificate warnings makes your connection insecure and may allow attackers to intercept data. Continue?")
                    .setPositiveButton("Enable") { _, _ ->
                        store.edit().putBoolean("allowssl", true).apply(); changed = true; renderScreen()
                    }.setNegativeButton("Cancel", null).show()
            } else {
                store.edit().putBoolean("allowssl", false).apply(); changed = true; renderScreen()
            }
        }
    }

    private fun nightScreen() {
        toggleRow("Night filter for web contents", null, "night_filter", false)
        toggleRow("Force dark for web contents", "When enabled, webpages will be forced to darken, which may cause some pages to behave abnormally.", "force_dark", false)
    }

    private val readerThemes = arrayOf(
        Triple("#FFFFFF", "#222222", "White"),
        Triple("#F7F0E3", "#3A2E1F", "Sepia"),
        Triple("#DDF5E3", "#1F3A29", "Green"),
        Triple("#3A3A3A", "#EDEDED", "Dark"),
        Triple("#000000", "#FFFFFF", "Black")
    )

    private fun circle(color: Int, selected: Boolean): View {
        val v = View(this)
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (selected) setStroke(dp(3), ACCENT) else setStroke(dp(1), 0xFFDDDDDD.toInt())
        }
        return v
    }

    private fun readerScreen() {
        toggleRow("Require confirmation to show reader", "Show reader when clicking on the address bar's reader mode icon", "reader_confirm", false)
        header("Appearance")
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        val selectedTheme = store.getInt("reader_theme", 0).coerceIn(0, readerThemes.lastIndex)
        readerThemes.forEachIndexed { i, theme ->
            val c = circle(android.graphics.Color.parseColor(theme.first), i == selectedTheme)
            c.setOnClickListener {
                store.edit().putInt("reader_theme", i).apply(); changed = true; renderScreen()
            }
            themeRow.addView(c, LinearLayout.LayoutParams(dp(40), dp(30)).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        list.addView(themeRow, -1, dp(48))
        val size = store.getInt("reader_size", 17).coerceIn(12, 32)
        val sizeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(6)) }
        val title = label("Text size", 15f).apply { setPadding(0, 0, 0, 0) }
        sizeBox.addView(title)
        val sizeLabel = label("${size}px", 14f).apply {
            setTextColor(MUTED)
            background = round(0xFFEFEFEF.toInt(), 10); setPadding(dp(12), dp(7), dp(12), dp(7))
        }
        sizeBox.addView(sizeLabel)
        val seek = SeekBar(this).apply { max = 20; progress = size - 12 }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                if (fromUser) {
                    sizeLabel.text = "${value + 12}px"
                    store.edit().putInt("reader_size", value + 12).apply(); changed = true
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        sizeBox.addView(seek, LinearLayout.LayoutParams(-1, dp(34)))
        list.addView(sizeBox, -1, -2)
        val theme = readerThemes[selectedTheme]
        val preview = TextView(this).apply {
            text = "Less is more."
            setTextColor(android.graphics.Color.parseColor(theme.second))
            setBackgroundColor(android.graphics.Color.parseColor(theme.first))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            textSize = (size * 0.85f).coerceIn(12f, 26f)
        }
        list.addView(preview, LinearLayout.LayoutParams(-1, dp(62)).apply { setMargins(dp(16), dp(4), dp(16), dp(6)) })
        addRow("Custom reader CSS") {
            val input = EditText(this).apply {
                setText(store.getString("reader_css", "") ?: "")
                minLines = 4; gravity = Gravity.TOP
            }
            AlertDialog.Builder(this).setTitle("Custom reader CSS").setView(input)
                .setPositiveButton("OK") { _, _ ->
                    store.edit().putString("reader_css", input.text.toString()).apply(); changed = true; renderScreen()
                }.setNegativeButton("Cancel", null).show()
        }
    }

    private fun toolbarScreen() {
        val preview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(-1, 20, true, 0xFFDDDDDD.toInt())
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(ImageView(this).apply { setImageResource(R.drawable.i_search) }, dp(32), dp(36))
        top.addView(label("Webpage", 14f), LinearLayout.LayoutParams(0, dp(36), 1f))
        top.addView(ImageView(this).apply { setImageResource(R.drawable.i_reload) }, dp(32), dp(36))
        preview.addView(top, -1, dp(38))
        preview.addView(View(this).apply { setBackgroundColor(0xFFF0F0F0.toInt()) }, -1, dp(90))
        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf(R.drawable.i_back, R.drawable.i_forward, R.drawable.i_home, R.drawable.i_apps, R.drawable.i_menu).forEach { r ->
            bottom.addView(ImageView(this).apply { setImageResource(r) }, LinearLayout.LayoutParams(0, dp(36), 1f))
        }
        preview.addView(bottom, -1, dp(38))
        list.addView(preview, LinearLayout.LayoutParams(-1, dp(182)).apply { setMargins(dp(28), dp(10), dp(28), dp(12)) })
        chooseRow("Toolbar UI mode", null, arrayOf("Sandwich", "Top", "Bottom")[store.getInt("toolbar_mode", 0).coerceIn(0, 2)], arrayOf("Sandwich", "Top", "Bottom")) {
            store.edit().putInt("toolbar_mode", arrayOf("Sandwich", "Top", "Bottom").indexOf(it)).apply()
        }
        chooseRow("Auto-hide toolbars", null, arrayOf("Always show", "On scroll")[store.getInt("autohide", 0).coerceIn(0, 1)], arrayOf("Always show", "On scroll")) {
            store.edit().putInt("autohide", arrayOf("Always show", "On scroll").indexOf(it)).apply()
        }
        toggleRow("Enable tab bar", null, "tabbar", false)
        chooseRow("URL field content", null, arrayOf("Title", "URL")[store.getInt("urlcontent", 0).coerceIn(0, 1)], arrayOf("Title", "URL")) {
            store.edit().putInt("urlcontent", arrayOf("Title", "URL").indexOf(it)).apply()
        }
        chooseRow("Color mode", "Auto-adjust color of toolbars",
            arrayOf("Auto", "Light", "Dark")[store.getInt("uicolor", 0).coerceIn(0, 2)], arrayOf("Auto", "Light", "Dark")) {
            store.edit().putInt("uicolor", arrayOf("Auto", "Light", "Dark").indexOf(it)).apply()
        }
    }

    private fun customizeMenuScreen() {
        note("Hold and drag to rearrange items")
        val names = orderedMenu().map { it.first }.toMutableList()
        val icons = menuItems.toMap()
        val width = resources.displayMetrics.widthPixels / 5
        val grid = GridLayout(this).apply { columnCount = 5 }
        names.forEach { name ->
            val cell = label(name, 10.5f).apply {
                gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(5), dp(2), 0)
                setCompoundDrawablesWithIntrinsicBounds(0, icons[name] ?: R.drawable.i_page, 0, 0)
                compoundDrawablePadding = dp(4)
                setOnLongClickListener { startDragAndDrop(null, View.DragShadowBuilder(this), name, 0); true }
                setOnDragListener { _, event ->
                    val from = event.localState as? String
                    if (event.action == DragEvent.ACTION_DROP && from != null && from != name) {
                        val to = names.indexOf(name)
                        names.remove(from)
                        if (to >= 0) names.add(to, from) else names.add(from)
                        store.edit().putString("menu", names.joinToString(",")).apply()
                        changed = true
                        post { renderScreen() }
                    }
                    true
                }
            }
            grid.addView(cell, ViewGroup.LayoutParams(width, dp(74)))
        }
        list.addView(grid, -1, -2)
    }

    private fun customizeContextScreen() {
        val enabled = enabledContextItems().map { it.first }.toSet()
        contextItems.forEach { (name, icon) ->
            val on = name in enabled
            addRow(name, icon = icon, end = if (on) R.drawable.i_on else R.drawable.i_off) {
                val next = enabledContextItems().map { it.first }.toMutableSet()
                if (!next.remove(name)) next.add(name)
                val ordered = contextItems.map { it.first }.filter { it in next }
                store.edit().putString("ctxmenu", ordered.joinToString(",")).apply()
                changed = true; renderScreen()
            }
        }
        header("Search by image")
        val enginesList = arrayOf("Google Lens", "Bing", "TinEye", "Yandex", "Baidu", "SauceNAO", "IQDB", "3D IQDB", "WhatAnime", "Ascii2D")
        val current = store.getString("image_search", "Google Lens") ?: "Google Lens"
        enginesList.forEach { name ->
            addRow(name, end = if (name == current) R.drawable.i_on else R.drawable.i_off) {
                store.edit().putString("image_search", name).apply(); changed = true; renderScreen()
            }
        }
    }

    // ------------------------------------------------------------------ Ad blocking

    private fun adblockScreen() {
        val enabled = store.prefBool("adblock", true)
        addRow("Ad blocking", "Enabled: ${AdBlock.blockedCount()} ads blocked", end = if (enabled) R.drawable.i_on else R.drawable.i_off) {
            val now = !store.prefBool("adblock", true)
            store.edit().putBoolean("adblock", now).apply()
            changed = true
            AdBlock.rebuildAsync(this)
            renderScreen()
        }
        toggleRow("Enable built-in filters", "Built-in filters only block common ads", "adblock_builtin", true) {
            AdBlock.rebuildAsync(this)
        }
        addRow("Custom filters", "Including custom filters and marked ads") { open("Custom filters") }
        addRow("Filter subscriptions", "Subscribe to Adblock Plus filter lists") { open("Filter subscriptions") }
        toggleRow("Expand webpage content automatically", "Expand collapsed content automatically when open a webpage", "expand_content", true)
    }

    private fun customFiltersScreen() {
        note("One filter per line. Supports Adblock Plus / uBlock Origin compatible network rules, cosmetic filters (domain##selector), exceptions (@@) and common scriptlets. Rules marked with \"Mark as ad\" are saved here.")
        val input = EditText(this).apply {
            setText(AdBlock.customFilters(this@ScreenActivity))
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 12.5f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = 10
            background = round(0xFFF4F4F4.toInt(), 12, true, 0xFFDDDDDD.toInt())
        }
        list.addView(input, LinearLayout.LayoutParams(-1, dp(290)).apply { setMargins(dp(14), dp(8), dp(14), dp(6)) })
        addRow("Save filters") {
            AdBlock.saveCustomFilters(this, input.text.toString())
            changed = true
            Toast.makeText(this, "Custom filters saved", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addSubscriptionDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val name = EditText(this).apply { hint = "Name" }
        val url = EditText(this).apply { hint = "https://example.com/filters.txt"; setSingleLine() }
        box.addView(name); box.addView(url)
        AlertDialog.Builder(this).setTitle("Add subscription").setView(box)
            .setPositiveButton("Add") { _, _ ->
                val u = url.text.toString().trim()
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    Toast.makeText(this, "Adding subscription…", Toast.LENGTH_SHORT).show()
                    AdBlock.addSubscription(this, name.text.toString().trim().ifEmpty { u }, u) {
                        changed = true
                        renderScreen()
                    }
                    changed = true
                    renderScreen()
                } else Toast.makeText(this, "Enter a valid http(s) URL", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun updateSubscriptionsUi() {
        Toast.makeText(this, "Updating filter lists…", Toast.LENGTH_SHORT).show()
        AdBlock.updateAll(this) { ok, failed ->
            changed = true
            Toast.makeText(this, "Updated $ok lists" + if (failed > 0) ", $failed failed" else "", Toast.LENGTH_SHORT).show()
            renderScreen()
        }
    }

    private fun subscriptionsScreen() {
        val intervals = arrayOf("Never", "1 day", "3 days", "7 days")
        val curInterval = store.getString("adblock_update_interval", "3 days") ?: "3 days"
        addRow("Update interval", curInterval) {
            AlertDialog.Builder(this).setTitle("Update interval")
                .setSingleChoiceItems(intervals, intervals.indexOf(curInterval).coerceAtLeast(0)) { d, i ->
                    d.dismiss(); store.edit().putString("adblock_update_interval", intervals[i]).apply()
                    changed = true; renderScreen()
                }.show()
        }
        header("Filter subscriptions")
        val subs = AdBlock.subscriptions(this)
        val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        subs.forEach { s ->
            val updated = if (s.updated > 0) "updated ${df.format(Date(s.updated))}" else "has not been updated"
            val sub = "${s.rules} filters, $updated"
            addRow(s.name, sub, end = if (s.enabled) R.drawable.i_on else R.drawable.i_off) {
                AdBlock.setSubscriptionEnabled(this, s.url, !s.enabled) {
                    changed = true
                    renderScreen()
                }
                changed = true
                renderScreen()
            }
            val row = list.getChildAt(list.childCount - 1)
            row.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle("Remove subscription")
                    .setMessage("Remove \"${s.name}\"?")
                    .setPositiveButton("Remove") { _, _ ->
                        AdBlock.removeSubscription(this, s.url); changed = true; renderScreen()
                    }.setNegativeButton("Cancel", null).show()
                true
            }
        }
    }

    private fun siteConfigScreen() {
        if (currentHost.isNotEmpty()) {
            addRow("Current site: $currentHost", "Configure settings for this website") { open("Site: $currentHost") }
        }
        addRow("All sites", "Default settings for every website") { open("Site: ") }
        val hosts = SiteConfig.hosts(this)
        if (hosts.isNotEmpty()) {
            header("Configured sites")
            hosts.forEach { host ->
                val effective = SiteConfig.effective(this, host)
                val bits = ArrayList<String>()
                if (!effective.adblock) bits.add("Ad blocking off")
                if (!effective.js) bits.add("JavaScript off")
                if (!effective.images) bits.add("Images blocked")
                if (effective.desktop) bits.add("Desktop site")
                addRow(host, bits.joinToString(", ").ifEmpty { "Custom configuration" }) { open("Site: $host") }
            }
        }
        note("Site-specific settings override the defaults for all sites.")
    }

    private fun siteEditorScreen(host: String?) {
        val label = host ?: "All sites"
        val s = SiteConfig.effective(this, host)
        header("Content")
        val zoomValues = intArrayOf(50, 67, 80, 90, 100, 110, 125, 150, 175, 200)
        val zoomLabels = zoomValues.map { "$it%" }.toTypedArray()
        chooseRow("Text size", null, "${s.textZoom}%", zoomLabels) { picked ->
            val v = picked.removeSuffix("%").toIntOrNull() ?: 100
            SiteConfig.set(this, host, "textZoom", v)
        }
        val uaNames = SiteConfig.allUserAgentNames(this).toTypedArray()
        addRow("User-agent", s.userAgent) {
            AlertDialog.Builder(this).setTitle("User-agent")
                .setSingleChoiceItems(uaNames, uaNames.indexOf(s.userAgent).coerceAtLeast(0)) { d, i ->
                    d.dismiss(); SiteConfig.set(this, host, "userAgent", uaNames[i]); changed = true; renderScreen()
                }.show()
        }
        chooseRow("Desktop site", null, if (s.desktop) "On" else "Off", arrayOf("Off", "On")) {
            SiteConfig.set(this, host, "desktop", it == "On")
        }
        chooseRow("Images", null, if (s.images) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
            SiteConfig.set(this, host, "images", it == "Allowed")
        }
        header("Basics")
        chooseRow("Ad blocking", null, if (s.adblock) "On" else "Off", arrayOf("On", "Off")) {
            SiteConfig.set(this, host, "adblock", it == "On")
        }
        header("Permissions")
        chooseRow("Microphone", null, s.microphone, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "microphone", it) }
        chooseRow("Camera", null, s.camera, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "camera", it) }
        chooseRow("Clipboard", null, s.clipboard, arrayOf("Allowed", "Blocked")) { SiteConfig.set(this, host, "clipboard", it) }
        chooseRow("Open app", null, s.openApp, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "openApp", it) }
        chooseRow("Page redirection", null, if (s.redirect) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
            SiteConfig.set(this, host, "redirect", it == "Allowed")
        }
        chooseRow("Location", null, s.location, arrayOf("Ask first", "Allow", "Blocked")) { SiteConfig.set(this, host, "location", it) }
        header("Advanced")
        chooseRow("JavaScript", null, if (s.js) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
            SiteConfig.set(this, host, "js", it == "Allowed")
        }
        chooseRow("Cookies", null, if (s.cookies) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
            SiteConfig.set(this, host, "cookies", it == "Allowed")
        }
        chooseRow("Pop-ups", null, if (s.popups) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
            SiteConfig.set(this, host, "popups", it == "Allowed")
        }
        chooseRow("Go back without reloading", null, if (s.goBackNoReload) "On" else "Off", arrayOf("On", "Off")) {
            SiteConfig.set(this, host, "goBackNoReload", it == "On")
        }
        if (host != null && SiteConfig.hasOverride(this, host)) {
            addRow("Reset site settings", "Remove all overrides for $host") {
                SiteConfig.clear(this, host); changed = true; renderScreen()
            }
        }
    }

    // ------------------------------------------------------------------ Passwords

    private fun passwordManagerScreen() {
        toggleRow("Offer to save passwords", null, "save_passwords", true)
        addRow("Passwords", "${PasswordVault.load(this).size} saved") { open("Passwords") }
        addRow("Sites that never save passwords", "${PasswordVault.neverSave(this).size} sites") { open("Never save sites") }
        addRow("Import passwords", "Import passwords from a CSV file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
        }
        addRow("Export passwords", "After you're done using the passwords file, delete it to avoid data leakage") {
            AlertDialog.Builder(this).setTitle("Export passwords")
                .setMessage("Saved passwords will be exported as plain text in a CSV file. Keep the file safe and delete it after use. Continue?")
                .setPositiveButton("Continue") { _, _ ->
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/csv").putExtra(Intent.EXTRA_TITLE, "zero-passwords.csv"), 13)
                }.setNegativeButton("Cancel", null).show()
        }
    }

    private fun passwordsScreen() {
        addRow("Add password", "Save a username and password for a site") { credentialDialog(null) }
        val creds = PasswordVault.load(this)
        if (creds.isEmpty()) note("No passwords saved yet.")
        creds.forEach { c ->
            addRow("${c.site}\n${c.username}", "••••••••") {
                credentialDialog(c)
            }
            list.getChildAt(list.childCount - 1).setOnLongClickListener {
                AlertDialog.Builder(this).setTitle("Delete password")
                    .setMessage("Delete password for ${c.site} (${c.username})?")
                    .setPositiveButton("Delete") { _, _ -> PasswordVault.remove(this, c.id); changed = true; renderScreen() }
                    .setNegativeButton("Cancel", null).show()
                true
            }
        }
    }

    private fun credentialDialog(existing: Credential?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val site = EditText(this).apply { hint = "Site (example.com)"; setText(existing?.site ?: "") }
        val user = EditText(this).apply { hint = "Username"; setText(existing?.username ?: "") }
        val pass = EditText(this).apply { hint = "Password"; setText(existing?.password ?: "") }
        val note = EditText(this).apply { hint = "Note (optional)"; setText(existing?.note ?: "") }
        box.addView(site); box.addView(user); box.addView(pass); box.addView(note)
        val builder = AlertDialog.Builder(this).setTitle(if (existing == null) "Add password" else "Edit password").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val st = site.text.toString().trim()
                val u = user.text.toString().trim()
                val p = pass.text.toString()
                if (st.isNotEmpty() && p.isNotEmpty()) {
                    val host = try { Uri.parse(st).host ?: st } catch (_: Exception) { st }
                    if (existing == null) PasswordVault.add(this, host, u, p, note.text.toString())
                    else PasswordVault.update(this, existing.copy(site = host, username = u, password = p, note = note.text.toString()))
                    changed = true; renderScreen()
                }
            }.setNegativeButton("Cancel", null)
        if (existing != null) {
            builder.setNeutralButton("Delete") { _, _ ->
                PasswordVault.remove(this, existing.id); changed = true; renderScreen()
            }
        }
        builder.show()
    }

    private fun neverSaveScreen() {
        addRow("Add site", "Example: example.com or *.example.com") {
            val input = EditText(this).apply { hint = "example.com" }
            AlertDialog.Builder(this).setTitle("Never save passwords for").setView(input)
                .setPositiveButton("Add") { _, _ ->
                    val v = input.text.toString().trim()
                    if (v.isNotEmpty()) {
                        val l = PasswordVault.neverSave(this)
                        if (v !in l) l.add(v)
                        PasswordVault.setNeverSave(this, l); changed = true; renderScreen()
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        val sites = PasswordVault.neverSave(this)
        if (sites.isEmpty()) note("No sites in the list.")
        sites.forEach { s ->
            addRow(s) {
                AlertDialog.Builder(this).setTitle("Remove site").setMessage("Remove $s from the never-save list?")
                    .setPositiveButton("Remove") { _, _ ->
                        val l = PasswordVault.neverSave(this); l.remove(s); PasswordVault.setNeverSave(this, l); changed = true; renderScreen()
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    // ------------------------------------------------------------------ Font + gestures + scripts

    private fun fontScreen() {
        val current = store.getString("font", "") ?: ""
        val presets = listOf("" to "Default", "serif" to "Serif", "sans" to "Sans-serif", "mono" to "Monospace")
        presets.forEach { (key, label) ->
            addRow(label, end = if (current == key) R.drawable.i_on else R.drawable.i_off) {
                store.edit().putString("font", key).apply(); changed = true; renderScreen()
            }
        }
        val custom = customFonts()
        custom.forEach { (name, path) ->
            val key = "custom:$path"
            addRow(name, "Custom font", end = if (current == key) R.drawable.i_on else R.drawable.i_off) {
                store.edit().putString("font", key).apply(); changed = true; renderScreen()
            }
            list.getChildAt(list.childCount - 1).setOnLongClickListener {
                AlertDialog.Builder(this).setTitle("Remove font").setMessage("Remove font \"$name\"?")
                    .setPositiveButton("Remove") { _, _ ->
                        removeCustomFont(name, path); changed = true; renderScreen()
                    }.setNegativeButton("Cancel", null).show()
                true
            }
        }
        note("Tap + to add a .ttf or .otf font file. Long-press a custom font to remove it.")
    }

    private fun customFonts(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        try {
            val arr = org.json.JSONArray(store.getString("custom_fonts", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(o.optString("name") to o.optString("path"))
            }
        } catch (_: Exception) { }
        return out
    }

    private fun saveCustomFonts(list: List<Pair<String, String>>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(org.json.JSONObject().apply { put("name", it.first); put("path", it.second) }) }
        store.edit().putString("custom_fonts", arr.toString()).apply()
    }

    private fun removeCustomFont(name: String, path: String) {
        val list = customFonts().filterNot { it.first == name && it.second == path }.toMutableList()
        saveCustomFonts(list)
        try { File(userFilesDir(), path).delete() } catch (_: Exception) { }
        if ((store.getString("font", "") ?: "") == "custom:$path") store.edit().putString("font", "").apply()
    }

    private fun pickFont() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream"))
        startActivityForResult(i, 16)
    }

    private fun gesturesScreen() {
        toggleRow("Back/Forward gesture", null, "gesture_bf", true)
        toggleRow("Use volume keys to scroll", null, "vol_scroll", false)
        toggleRow("Video player gestures", null, "video_gestures", true)
        toggleRow("Keyboard shortcuts", null, "shortcuts", true)
        header("Toolbar")
        note("Tap to set a long-press action, long-press to view it, or swipe to set a swipe action")
        toggleRow("Toolbar swipe actions", "Swipe right to go back, swipe left to go forward", "toolbar_swipe", true)
        val lpOptions = arrayOf("None", "New tab", "Show tabs", "Reload")
        chooseRow("Toolbar long-press action", null, store.getString("toolbar_longpress", "None") ?: "None", lpOptions) {
            store.edit().putString("toolbar_longpress", it).apply()
        }
        header("Floating button")
        toggleRow("Floating button", null, "floating", false)
        chooseRow("Floating button action", null, store.getString("floating_action", "Menu") ?: "Menu",
            arrayOf("Menu", "New tab", "Home", "Search")) {
            store.edit().putString("floating_action", it).apply()
        }
    }

    private fun scriptsScreen() {
        addRow("Add script", "Create a user script with domain restrictions") { scriptEditor(null) }
        addRow("Update", "Reload scripts and update those with a source URL") {
            Scripts.updateFromSources(this) { changedCount ->
                changed = true
                Toast.makeText(this, if (changedCount > 0) "Updated $changedCount scripts" else "Scripts are up to date", Toast.LENGTH_SHORT).show()
                renderScreen()
            }
        }
        val listScripts = Scripts.load(this)
        if (listScripts.isEmpty()) {
            note("No scripts yet. Tap \"Add script\" to add one. Scripts run before page load on matching domains.")
            return
        }
        listScripts.forEach { s ->
            val domains = s.domains.ifBlank { "*" }
            addRow(s.name, "Domains: $domains • ${if (s.enabled) "Enabled" else "Disabled"}", end = if (s.enabled) R.drawable.i_on else R.drawable.i_off) {
                val l = Scripts.load(this).map { if (it.id == s.id) it.copy(enabled = !it.enabled) else it }
                Scripts.save(this, l); changed = true; renderScreen()
            }
            list.getChildAt(list.childCount - 1).setOnLongClickListener {
                AlertDialog.Builder(this).setTitle(s.name)
                    .setItems(arrayOf("Edit", "Delete")) { _, which ->
                        if (which == 0) scriptEditor(s) else {
                            Scripts.save(this, Scripts.load(this).filterNot { it.id == s.id }); changed = true; renderScreen()
                        }
                    }.show()
                true
            }
        }
        note("Tap a script to enable or disable it. Long-press to edit or delete it.")
    }

    private fun scriptEditor(existing: UserScript?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val name = EditText(this).apply { hint = "Name"; setText(existing?.name ?: "") }
        val domains = EditText(this).apply {
            hint = "Domains (* or example.com, *.example.org)"
            setText(existing?.domains ?: "*")
        }
        val url = EditText(this).apply { hint = "Source URL (optional, for Update)"; setText(existing?.url ?: "") }
        val code = EditText(this).apply {
            hint = "JavaScript code"; setText(existing?.code ?: "")
            gravity = Gravity.TOP or Gravity.START; typeface = Typeface.MONOSPACE; minLines = 5
        }
        box.addView(name); box.addView(domains); box.addView(url); box.addView(code)
        AlertDialog.Builder(this).setTitle(if (existing == null) "Add script" else "Edit script").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim().ifEmpty { "Script" }
                val c = code.text.toString()
                val u = url.text.toString().trim()
                if (c.isBlank() && u.isBlank()) {
                    Toast.makeText(this, "Enter JavaScript code or a source URL", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val item = UserScript(
                    existing?.id ?: System.currentTimeMillis(), n,
                    domains.text.toString().trim().ifEmpty { "*" }, c, existing?.enabled ?: true, u
                )
                val list = Scripts.load(this).toMutableList()
                val idx = list.indexOfFirst { it.id == item.id }
                if (idx >= 0) list[idx] = item else list.add(item)
                Scripts.save(this, list); changed = true; renderScreen()
            }.setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ Monitor screens

    private fun snifferScreen() {
        addRow("Clear list", "${Sniffer.list().size} resources") {
            Sniffer.clear(); renderScreen()
        }
        val items = Sniffer.list()
        if (items.isEmpty()) {
            note("No media resources found yet. Play a video or audio page, then open this screen again.")
            return
        }
        items.forEach { s ->
            addRow(s.url.substringAfterLast('/').ifEmpty { s.url }.take(80), "Tap to open • ${s.mime.ifEmpty { "media" }}\n${s.url}") {
                setResult(RESULT_OK, Intent().putExtra("open_url", s.url).putExtra("new_tab", true))
                finish()
            }
        }
    }

    private fun networkLogScreen() {
        addRow("Clear log", "${NetLog.all().size} requests recorded") {
            NetLog.clear(); renderScreen()
        }
        val items = NetLog.all()
        if (items.isEmpty()) {
            note("No network requests recorded yet.")
            return
        }
        val df = DateFormat.getTimeInstance(DateFormat.MEDIUM)
        items.forEach { e ->
            val tag = if (e.blocked) "BLOCKED" else e.type.uppercase()
            addRow(e.url, "${df.format(Date(e.time))} • ${e.method} • $tag") {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("url", e.url))
                Toast.makeText(this, "URL copied", Toast.LENGTH_SHORT).show()
            }
            val row = list.getChildAt(list.childCount - 1)
            (row as? TextView)?.apply { textSize = 13f; maxLines = 4; ellipsize = TextUtils.TruncateAt.END }
        }
    }

    // ------------------------------------------------------------------ Customization

    private fun buildCustomization(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(-1) }
        val headWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(R.drawable.i_back) { finish() }, dp(44), dp(48))
        head.addView(label("Customization", 18f).apply { setPadding(0, 0, 0, 0) }, -2, dp(48))
        headWrap.addView(head, -1, dp(48))
        headWrap.addView(View(this).apply { setBackgroundColor(0xFFEEEEEE.toInt()) }, -1, dp(1))
        root.addView(headWrap)
        val preview = WebView(this).apply {
            setBackgroundColor(-1)
            settings.javaScriptEnabled = false
            webViewClient = object : WebViewClient() {
                private val loader = zeroAssetLoader()
                override fun shouldInterceptRequest(view: WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                    val u = request?.url?.toString() ?: return null
                    return loader.shouldInterceptRequest(Uri.parse(u))
                }
            }
        }
        customPreview = preview
        val card = FrameLayout(this).apply {
            background = round(-1, 20)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            addView(preview, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(card, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(10), dp(6), dp(10), dp(6)) })
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(3), 0, 0) }
        customPanel = panel
        root.addView(panel, -1, dp(224))
        refreshCustomPreview()
        showCustomTab("Logo")
        return root
    }

    private fun refreshCustomPreview() {
        val p = customPreview ?: return
        try {
            p.loadDataWithBaseURL(HOME_URL, HomePage.buildHtml(this, false), "text/html", "utf-8", null)
        } catch (_: Exception) { }
    }

    private fun showCustomTab(tab: String) {
        customTab = tab
        val panel = customPanel ?: return
        panel.removeAllViews()
        val optionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        data class Opt(val name: String, val value: String, val edit: () -> Unit)

        fun chooseOpt(title: String, key: String, def: String, values: Array<String>, onSet: ((String) -> Unit)? = null) {
            val cur = store.getString(key, def) ?: def
            optionsRow.addView(optionCard(title, cur) {
                AlertDialog.Builder(this).setTitle(title)
                    .setSingleChoiceItems(values, values.indexOf(cur).coerceAtLeast(0)) { d, i ->
                        d.dismiss()
                        if (onSet != null) onSet(values[i]) else store.edit().putString(key, values[i]).apply()
                        changed = true; refreshCustomPreview(); showCustomTab(customTab)
                    }.show()
            })
        }
        fun chooseInt(title: String, key: String, def: Int, values: IntArray, suffix: String) {
            val cur = store.getInt(key, def)
            val labels = values.map { "$it$suffix" }.toTypedArray()
            optionsRow.addView(optionCard(title, "${cur}$suffix") {
                AlertDialog.Builder(this).setTitle(title)
                    .setSingleChoiceItems(labels, values.indexOf(cur).coerceAtLeast(0)) { d, i ->
                        d.dismiss(); store.edit().putInt(key, values[i]).apply(); changed = true; refreshCustomPreview(); showCustomTab(customTab)
                    }.show()
            })
        }
        when (tab) {
            "Logo" -> {
                chooseOpt("Logo", "logo_type", "Default", arrayOf("Default", "Minimal"))
                chooseOpt("Width", "logo_width", "Adaptive", arrayOf("Adaptive", "48px", "72px", "96px"))
                chooseInt("Height", "logo_height", 72, intArrayOf(48, 72, 96, 120), "px")
                chooseInt("Corner radius", "logo_radius", 50, intArrayOf(0, 25, 50, 100), "%")
            }
            "Search bar" -> {
                chooseInt("Corner radius", "search_radius", 100, intArrayOf(0, 25, 50, 100), "%")
                chooseInt("Opacity", "search_opacity", 0, intArrayOf(0, 10, 25, 50, 75, 100), "%")
                chooseInt("Border width", "search_border_width", 1, intArrayOf(0, 1, 2, 3), "px")
                chooseInt("Border opacity", "search_border_opacity", 24, intArrayOf(0, 24, 50, 100), "%")
                chooseOpt("Bar style", "search_style", "Rectangle", arrayOf("Rectangle", "Pill"))
            }
            "Background" -> {
                val color = store.getString("bg_color", "#FFFFFF") ?: "#FFFFFF"
                optionsRow.addView(optionCard("Color", color) {
                    val names = arrayOf("White", "Black", "Blue", "Green", "Purple", "Custom hex…")
                    val colors = arrayOf("#FFFFFF", "#000000", "#2F5BEA", "#2E7D32", "#6A1B9A", "")
                    AlertDialog.Builder(this).setTitle("Background color")
                        .setSingleChoiceItems(names, -1) { d, i ->
                            d.dismiss()
                            if (i == 5) {
                                val input = EditText(this).apply { hint = "#RRGGBB"; setText(color) }
                                AlertDialog.Builder(this).setTitle("Background color").setView(input)
                                    .setPositiveButton("OK") { _, _ ->
                                        val v = input.text.toString().trim()
                                        if (Regex("^#[0-9a-fA-F]{6}$").matches(v)) {
                                            store.edit().putString("bg_color", v).apply(); changed = true; refreshCustomPreview(); showCustomTab(customTab)
                                        }
                                    }.setNegativeButton("Cancel", null).show()
                            } else {
                                store.edit().putString("bg_color", colors[i]).apply(); changed = true; refreshCustomPreview(); showCustomTab(customTab)
                            }
                        }.show()
                })
                val bgImg = store.getString("bg_image", "") ?: ""
                optionsRow.addView(optionCard("Image", bgImg.ifEmpty { "None" }) {
                    val choices = if (bgImg.isEmpty()) arrayOf("Choose image") else arrayOf("Choose image", "Remove image")
                    AlertDialog.Builder(this).setTitle("Background image").setItems(choices) { _, i ->
                        if (i == 1) {
                            store.edit().putString("bg_image", "").apply(); changed = true; refreshCustomPreview(); showCustomTab(customTab)
                        } else {
                            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 17)
                        }
                    }.show()
                })
            }
            "Favorites" -> {
                chooseInt("Width", "fav_width", 48, intArrayOf(32, 48, 64), "px")
                chooseOpt("Height", "fav_height", "Adaptive", arrayOf("Adaptive", "48px", "64px"))
                chooseInt("Corner radius", "fav_radius", 100, intArrayOf(0, 25, 50, 100), "%")
                chooseOpt("Icon style", "fav_style", "Icon first", arrayOf("Icon first", "Text first"))
                chooseOpt("Icon color", "fav_color", "Colorful", arrayOf("Colorful", "Monochrome"))
            }
            "Advanced" -> {
                chooseOpt("Search location", "search_location", "Address bar", arrayOf("Address bar", "Homepage"))
                chooseOpt("Bar effect", "bar_effect", "Transparent", arrayOf("Transparent", "Solid", "Blur"))
                optionsRow.addView(optionCard("Search part", if (store.getBoolean("search_show", true)) "Show" else "Hide") {
                    val now = !store.getBoolean("search_show", true)
                    store.edit().putBoolean("search_show", now).apply(); changed = true; refreshCustomPreview(); showCustomTab(customTab)
                })
                optionsRow.addView(optionCard("Custom CSS", "Edit") {
                    val input = EditText(this).apply {
                        setText(store.getString("custom_css", "") ?: "")
                        gravity = Gravity.TOP or Gravity.START; typeface = Typeface.MONOSPACE; minLines = 4
                    }
                    AlertDialog.Builder(this).setTitle("Custom CSS").setView(input)
                        .setPositiveButton("OK") { _, _ ->
                            store.edit().putString("custom_css", input.text.toString()).apply(); changed = true; refreshCustomPreview()
                        }.setNegativeButton("Cancel", null).show()
                })
                optionsRow.addView(optionCard("Clear icons", "Reset") {
                    AlertDialog.Builder(this).setTitle("Clear icons")
                        .setMessage("Reset homepage customization and remove all favorite icons from the homepage?")
                        .setPositiveButton("Reset") { _, _ ->
                            resetHomeCustomization()
                            changed = true; refreshCustomPreview(); showCustomTab(customTab)
                        }.setNegativeButton("Cancel", null).show()
                })
            }
        }
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(optionsRow) }
        panel.addView(scroll, -1, dp(142))
        val tabRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("Logo", "Search bar", "Background", "Favorites", "Advanced").forEach { t ->
            tabRow.addView(label(t, 13f).apply {
                gravity = Gravity.CENTER
                setTextColor(if (t == tab) ACCENT else 0xFF555555.toInt())
                setOnClickListener { showCustomTab(t) }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        panel.addView(tabRow, -1, dp(40))
    }

    private fun optionCard(title: String, value: String, click: () -> Unit): View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            minimumWidth = dp(76)
            setOnClickListener { click() }
        }
        v.addView(label(title, 11f).apply { gravity = Gravity.CENTER; setTextColor(0xFF444444.toInt()); setPadding(0, 0, 0, 0) }, -2, -2)
        v.addView(label(value, 11f).apply {
            gravity = Gravity.CENTER; setTextColor(0xFF222222.toInt()); setPadding(0, dp(3), 0, 0)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, ViewGroup.LayoutParams(dp(80), -2))
        return v
    }

    private fun resetHomeCustomization() {
        val ed = store.edit()
        listOf("logo_type", "logo_width", "logo_height", "logo_radius", "search_radius", "search_opacity",
            "search_border_width", "search_border_opacity", "search_style", "bg_color", "bg_image",
            "fav_width", "fav_height", "fav_radius", "fav_style", "fav_color", "search_location",
            "bar_effect", "search_show", "custom_css").forEach { ed.remove(it) }
        ed.apply()
        val db = Db(this)
        try {
            db.list("b", limit = 100000, fav = true).forEach { db.favorite(it.id, false) }
        } finally { db.close() }
    }

    // ------------------------------------------------------------------ Pickers / results

    override fun onActivityResult(requestCode: Int, result: Int, data: Intent?) {
        super.onActivityResult(requestCode, result, data)
        if (requestCode == 5) {
            if (result == RESULT_OK) {
                val openUrl = data?.getStringExtra("open_url")
                if (openUrl != null) {
                    setResult(RESULT_OK, data)
                    finish()
                    return
                }
                changed = true
            }
            renderScreen()
            return
        }
        if (result != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            when (requestCode) {
                10 -> {
                    contentResolver.openOutputStream(uri)!!.bufferedWriter(Charsets.UTF_8).use {
                        it.write(Backup.exportJson(this, exportMask[0], exportMask[1], exportMask[2], exportMask[3]))
                    }
                    Toast.makeText(this, "Data exported", Toast.LENGTH_SHORT).show()
                }
                11 -> {
                    val text = contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val ok = Backup.importJson(this, text)
                    changed = true
                    Toast.makeText(this, if (ok) "Data imported" else "Invalid backup file", Toast.LENGTH_SHORT).show()
                    AdBlock.rebuildAsync(this)
                    renderScreen()
                }
                12 -> {
                    val text = contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val n = PasswordVault.importCsv(this, text)
                    changed = true
                    Toast.makeText(this, "Imported $n passwords", Toast.LENGTH_SHORT).show()
                    renderScreen()
                }
                13 -> {
                    contentResolver.openOutputStream(uri)!!.bufferedWriter(Charsets.UTF_8).use { it.write(PasswordVault.exportCsv(this)) }
                    Toast.makeText(this, "Passwords exported. Delete the file after use.", Toast.LENGTH_LONG).show()
                }
                14 -> {
                    contentResolver.openOutputStream(uri)!!.bufferedWriter(Charsets.UTF_8).use { it.write(BookmarkHtml.export(this)) }
                    Toast.makeText(this, "Bookmarks exported", Toast.LENGTH_SHORT).show()
                }
                15 -> {
                    val text = contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val n = BookmarkHtml.import(this, text)
                    changed = true
                    Toast.makeText(this, "Imported $n bookmarks", Toast.LENGTH_SHORT).show()
                    renderScreen()
                }
                16 -> {
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "font"
                    val ext = if (name.endsWith(".otf", true)) "otf" else "ttf"
                    val file = File(userFilesDir(), "font_" + System.currentTimeMillis() + "." + ext)
                    contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
                    val list = customFonts().toMutableList()
                    list.add(name to file.name)
                    saveCustomFonts(list)
                    store.edit().putString("font", "custom:${file.name}").apply()
                    changed = true
                    Toast.makeText(this, "Font added", Toast.LENGTH_SHORT).show()
                    renderScreen()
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
                    val old = store.getString("bg_image", "") ?: ""
                    if (old.isNotEmpty() && old.startsWith("home_bg")) try { File(dir, old).delete() } catch (_: Exception) { }
                    val file = File(dir, "home_bg.$ext")
                    contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
                    store.edit().putString("bg_image", file.name).apply()
                    changed = true
                    refreshCustomPreview()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Unable to read or write file", Toast.LENGTH_SHORT).show()
        }
    }
}
