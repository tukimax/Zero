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
    internal val store by lazy { zeroPrefs }
    internal lateinit var list: LinearLayout
    internal var title0 = "Settings"
    internal var changed = false
    internal var currentHost = ""
    internal var search: EditText? = null
    internal var exportMask = booleanArrayOf(true, true, true, true)
    internal var customPreview: WebView? = null
    internal var customTab = "Logo"
    internal var customPanel: LinearLayout? = null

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
        addRow(name, sub, end = if (on) R.drawable.i_on else R.drawable.i_off) {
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

    internal val readerThemes = arrayOf(
        Triple("#FFFFFF", "#222222", "White"),
        Triple("#F7F0E3", "#3A2E1F", "Sepia"),
        Triple("#DDF5E3", "#1F3A29", "Green"),
        Triple("#3A3A3A", "#EDEDED", "Dark"),
        Triple("#000000", "#FFFFFF", "Black")
    )

    // ------------------------------------------------------------------ Ad blocking

    // ------------------------------------------------------------------ Passwords

    // ------------------------------------------------------------------ Font + gestures + scripts

    // ------------------------------------------------------------------ Monitor screens

    // ------------------------------------------------------------------ Customization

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
                    if (old.isNotEmpty() && old.startsWith("home_bg")) try { File(dir, old).delete() } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in onActivityResult", err) }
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
