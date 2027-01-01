package dev.zero.browser

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.*

internal fun ScreenActivity.generalScreen() {
    addRow("User-agent", store.prefString("ua", "Default"), click = { open("User-agent") })
    addRow("Clear data") { clearDataDialog("Clear data", "11001") { mask ->
        wipe(mask) { ok ->
            if (!isDestroyed && !isFinishing) Toast.makeText(this,
                if (ok) "Data cleared" else "Some browsing data could not be cleared", Toast.LENGTH_SHORT).show()
        }
    } }
    addRow("Ad blocking") { open("Ad blocking") }
    addRow("Site configuration") { open("Site configuration") }
    addRow("Password manager") { open("Password manager") }
    addRow("Night mode") { open("Night mode") }
    addRow("Reader mode") { open("Reader mode") }
    addRow("Toolbar settings") { open("Toolbar settings") }
    addRow("Customize menu") { open("Customize menu") }
    addRow("Customize context menu") { open("Customize context menu") }
    add(two("Language", "English"), enabled = false)
    addRow("Homepage", store.prefString("home", "").ifEmpty { "Default" }) { homepageDialog() }
    addRow("Search settings") { open("Search settings") }
    addRow("Orientation", arrayOf("System", "Auto", "Portrait", "Landscape")[store.prefInt("orientation", 0).coerceIn(0, 3)]) {
        AlertDialog.Builder(this).setTitle("Orientation")
            .setSingleChoiceItems(arrayOf("System", "Auto", "Portrait", "Landscape"), store.prefInt("orientation", 0).coerceIn(0, 3)) { d, i ->
                d.dismiss(); store.edit().putInt("orientation", i).apply(); changed = true; renderScreen()
            }.show()
    }
    val location = Downloads.location(this)
    addRow("Download location", if (Downloads.isContentPath(location)) Uri.parse(location).lastPathSegment else location) {
        val folders = Downloads.locations() + "Choose folder…"
        AlertDialog.Builder(this).setTitle("Download location")
            .setItems(folders.toTypedArray()) { _, i ->
                if (i == folders.lastIndex) {
                    try {
                        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                        ), 18)
                    }
                    catch (_: Exception) { Toast.makeText(this, "No folder picker available", Toast.LENGTH_SHORT).show() }
                } else {
                    onIo(BrowserIo.writes, work = { Downloads.selectLocation(applicationContext, folders[i]) },
                        failed = { Toast.makeText(this, "Unable to select folder", Toast.LENGTH_SHORT).show() }) {
                        changed = true; renderScreen()
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }
    chooseRow("Download manager", null, if (store.prefInt("dlmanager", 0) == 0) "Built-in download manager" else "System download manager",
        arrayOf("Built-in download manager", "System download manager")) {
        store.edit().putInt("dlmanager", if (it.startsWith("Built-in")) 0 else 1).apply()
    }
    addRow("Clear data on exit", exitSummary()) {
        clearDataDialog("Clear data on exit", store.prefString("exit", "0000")) {
            store.edit().putString("exit", it).apply(); changed = true; renderScreen()
        }
    }
    addRow("Font") { open("Font") }
    addRow("Gestures", "Gestures, shortcuts, function keys") { open("Gestures") }
    addRow("Import/export bookmarks") {
        AlertDialog.Builder(this).setTitle("Import/export bookmarks")
            .setItems(arrayOf("Export bookmarks", "Import bookmarks")) { _, i ->
                if (i == 0) pickDocument(14, "text/html", "zero-bookmarks.html")
                else pickDocument(15, "text/html")
            }.show()
    }
    addRow("Import data", "Restore from a Zero backup file") {
        pickDocument(11, "*/*")
    }
    addRow("Export data", "Export bookmarks, favorites, history and portable settings") { exportDataDialog() }
    addRow("Restore tabs on startup", arrayOf("Don't restore", "Always restore", "Ask first")[store.prefInt("restore", 0).coerceIn(0, 2)]) {
        AlertDialog.Builder(this).setTitle("Restore tabs on startup")
            .setSingleChoiceItems(arrayOf("Don't restore", "Always restore", "Ask first"), store.prefInt("restore", 0).coerceIn(0, 2)) { d, i ->
                d.dismiss()
                store.edit().putInt("restore", i).apply()
                if (i == 0) sessionPrefs.edit().remove("tabs").apply()
                changed = true; renderScreen()
            }.show()
    }
    toggleRow("Show toast to undo closing tab", "Available for regular web pages outside Incognito", "undo", false)
    addRow("Set as default browser") {
        try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        catch (_: Exception) { Toast.makeText(this, "Unable to open settings", Toast.LENGTH_SHORT).show() }
    }
}

internal fun ScreenActivity.exitSummary(): String {
    val m = (store.prefString("exit", "0000")).padEnd(5, '0')
    val names = ArrayList<String>()
    if (m[0] == '1') names.add("Cache")
    if (m[1] == '1') names.add("History")
    if (m[2] == '1') names.add("Web storage")
    if (m[3] == '1') names.add("Cookies")
    if (m[4] == '1') names.add("Form data")
    return if (names.isEmpty()) "Off" else names.joinToString(", ")
}

internal fun ScreenActivity.homepageDialog() {
    val current = store.prefString("home", "")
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
                        val home = if (u.isEmpty() || "://" in u) u else "https://$u"
                        if (home.isNotEmpty() && siteUri(home) == null) {
                            Toast.makeText(this, "Invalid URL", Toast.LENGTH_SHORT).show()
                            return@setPositiveButton
                        }
                        store.edit().putString("home", home).apply()
                        changed = true; renderScreen()
                    }.setNegativeButton("Cancel", null).show()
            }
        }.show()
}

internal fun ScreenActivity.exportDataDialog() {
    val names = arrayOf("Bookmarks", "Favorites", "History", "Settings")
    val checked = booleanArrayOf(true, true, false, true)
    AlertDialog.Builder(this).setTitle("Export data • Unencrypted file")
        .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
        .setPositiveButton("OK") { _, _ ->
            if (checked.none { it }) {
                Toast.makeText(this, "Select data to export", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            exportMask = checked.copyOf()
            pickDocument(10, "application/json", "zero-backup.json")
        }.setNegativeButton("Cancel", null).show()
}

internal fun ScreenActivity.clearDataDialog(title: String, current: String, done: (String) -> Unit) {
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
        }.setNegativeButton("Cancel", null).show()
}

internal fun ScreenActivity.userAgentScreen() {
    val names = SiteConfig.allUserAgentNames(this)
    val selected = store.prefString("ua", "Default")
    names.forEach { name ->
        addRow(name, end = if (name == selected) R.drawable.i_select_on else R.drawable.i_select_off) {
            store.edit().putString("ua", name).apply(); changed = true; renderScreen()
        }
    }
    header("Advanced")
    val desktop = store.prefString("desktop_ua", "Default")
    addRow("User-agent in desktop mode", desktop) {
        val arr = arrayOf("Default", "Windows (Chrome)", "Windows (IE 11)", "macOS")
        AlertDialog.Builder(this).setTitle("User-agent in desktop mode")
            .setSingleChoiceItems(arr, arr.indexOf(desktop).coerceAtLeast(0)) { d, i ->
                d.dismiss(); store.edit().putString("desktop_ua", arr[i]).apply(); changed = true; renderScreen()
            }.show()
    }
}

internal fun ScreenActivity.addUserAgentDialog() {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
    val name = EditText(this).apply { hint = "Title" }
    val ua = EditText(this).apply { hint = "User-agent" }
    box.addView(name); box.addView(ua)
    AlertDialog.Builder(this).setTitle("Add user-agent").setView(box)
        .setPositiveButton("OK") { _, _ ->
            val n = name.text.toString().trim(); val u = ua.text.toString().trim()
            if (n.length in 1..128 && n !in userAgents && u.length in 1..4096 && u.all { it.code in 32..126 }) {
                SiteConfig.addCustomUserAgent(this, n, u)
                store.edit().putString("ua", n).apply()
                changed = true; renderScreen()
            } else Toast.makeText(this, "Check the name and user-agent value", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("Cancel", null).show()
}

internal fun ScreenActivity.searchSettingsScreen() {
    val curEngine = store.prefString("engine", "Google")
    addRow("Search engine", curEngine) { open("Search engine") }
    val enabled = enabledSuggestionSources()
    val sub = suggestionSources.filter { it in enabled }.joinToString("/").ifEmpty { "None" }
    addRow("Search suggestions", sub) {
        val checked = suggestionSources.map { it in enabled }.toBooleanArray()
        // Via style: rounded dialog, blue circle checks, Cancel/OK.
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(-1, 24)
            setPadding(dp(24), dp(22), dp(24), dp(14))
        }
        box.addView(label("Search suggestions", 18f).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        box.addView(label("When using the address bar, suggest", 15f).apply {
            setPadding(0, dp(18), 0, dp(10))
        })
        suggestionSources.forEachIndexed { i, name ->
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                isClickable = true
            }
            val dot = ImageView(this).apply {
                setImageResource(if (checked[i]) R.drawable.i_select_on else R.drawable.i_select_off)
            }
            row.addView(dot, dp(28), dp(28))
            row.addView(label(if (name == "Search engine")
                "Send typed searches to the selected engine (Google, Bing or DuckDuckGo)" else name, 16f)
                .apply { setPadding(dp(16), 0, 0, 0) })
            row.setOnClickListener {
                checked[i] = !checked[i]
                dot.setImageResource(if (checked[i]) R.drawable.i_select_on else R.drawable.i_select_off)
            }
            box.addView(row)
        }
        lateinit var dlg: AlertDialog
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END; setPadding(0, dp(14), 0, 0)
        }
        buttons.addView(label("Cancel", 15f).apply {
            setTextColor(0xFF6B97EB.toInt()); setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { dlg.dismiss() }
        })
        buttons.addView(label("OK", 15f).apply {
            setTextColor(0xFF6B97EB.toInt()); setPadding(dp(16), dp(10), dp(8), dp(10))
            setOnClickListener {
                val picked = suggestionSources.filterIndexed { i, _ -> checked[i] }
                store.edit().putString("suggest_sources", picked.joinToString(","))
                    .putBoolean("suggest_on", "Search engine" in picked)
                    .putInt("suggest", if ("Search engine" in picked) 1 else 0).apply()
                dlg.dismiss(); changed = true; renderScreen()
            }
        })
        box.addView(buttons)
        dlg = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(box) }).create()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.show()
    }
    addRow("Search toolbar", if (store.prefBool("search_toolbar", true)) "Enabled" else "Disabled") {
        open("Search toolbar")
    }
}

internal fun ScreenActivity.searchEngineScreen() {
    val cur = store.prefString("engine", "Google")
    val custom = customEngines()
    allEngines().forEach { (name, _) ->
        val shortcut = engineShortcuts[name] ?: custom[name]?.second ?: ""
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
        }
        row.addView(android.widget.ImageView(this).apply {
            setImageResource(if (name == cur) R.drawable.i_select_on else R.drawable.i_select_off)
            setPadding(0, dp(12), dp(14), dp(12))
        }, dp(46), dp(48))
        row.addView(label(if (shortcut.isEmpty()) name else "$name\n$shortcut", 14.5f).apply {
            setPadding(0, dp(6), 0, dp(6))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.setOnClickListener {
            store.edit().putString("engine", name).apply(); changed = true; renderScreen()
        }
        if (name in custom) row.setOnLongClickListener {
            AlertDialog.Builder(this).setTitle(name)
                .setItems(arrayOf("Delete")) { _, _ ->
                    val arr = org.json.JSONArray()
                    custom.filterKeys { it != name }.forEach { (n, v) ->
                        arr.put(org.json.JSONObject().put("name", n).put("url", v.first).put("shortcut", v.second))
                    }
                    store.edit().putString("custom_engines", arr.toString()).apply()
                    if (cur == name) store.edit().putString("engine", "Google").apply()
                    changed = true; renderScreen()
                }.show()
            true
        }
        list.addView(row, -1, dp(56))
    }
}

internal fun ScreenActivity.newSearchEngineScreen() {
    val title = EditText(this).apply { hint = "Title"; background = null; setSingleLine() }
    val url = EditText(this).apply { hint = "URL"; background = null }
    val shortcut = EditText(this).apply { hint = "Search shortcut"; background = null; setSingleLine() }
    listOf(title, url, shortcut).forEach { field ->
        list.addView(field, LinearLayout.LayoutParams(-1, dp(52)).apply {
            setMargins(dp(16), dp(8), dp(16), 0)
        })
        list.addView(View(this).apply { setBackgroundColor(0xFFDDDDDD.toInt()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) })
    }
    note("Use an HTTPS search URL, for example https://example.com/search?q=%s. A shortcut is optional and can have up to 16 characters without spaces.")
    saveNewEngine = {
        val name = title.text.toString().trim()
        var u = url.text.toString().trim()
        val sc = shortcut.text.toString().trim()
        if (name.length !in 1..128 || name.any { it.isISOControl() } || u.isEmpty() || allEngines().keys.any { it.equals(name, true) }) {
            Toast.makeText(this, "Enter a unique title and a search URL", Toast.LENGTH_SHORT).show()
        } else if (sc.length > 16 || sc.any { it.isWhitespace() || it.isISOControl() } || sc in allShortcuts()) {
            Toast.makeText(this, "Enter a unique shortcut or leave it empty", Toast.LENGTH_SHORT).show()
        } else {
            if ("://" !in u) u = "https://$u"
            if (!u.contains("%s") && !u.endsWith("=") && !u.endsWith("/")) u += if (u.contains("?")) "&q=" else "?q="
            val arr = try { org.json.JSONArray(store.prefString("custom_engines", "[]")) } catch (_: Exception) { null }
            if (arr == null || !validEngineUrl(u)) {
                Toast.makeText(this, "Invalid HTTPS search URL or engine list", Toast.LENGTH_SHORT).show()
            } else {
                arr.put(org.json.JSONObject().put("name", name).put("url", u).put("shortcut", sc))
                store.edit().putString("custom_engines", arr.toString()).putString("engine", name).apply()
                changed = true
                finish()
            }
        }
    }
}

internal fun ScreenActivity.searchToolbarScreen() {
    toggleRow("Enable search toolbar", null, "search_toolbar", true)
    header("Search engines")
    val order = toolbarEngines().toMutableList()
    val enabled = enabledToolbarEngines().toMutableSet()
    val defaultEngine = store.prefString("engine", "Google")
    order.forEach { name ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(8), dp(6)); minimumHeight = dp(56)
        }
        row.addView(TextView(this).apply {
            text = if (name == defaultEngine) two(name, "Default") else name
            textSize = 14.5f; setTextColor(TEXT)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label("≡", 20f).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnLongClickListener { startDragAndDrop(null, View.DragShadowBuilder(row), name, 0); true }
        })
        row.addView(ImageView(this).apply {
            setImageResource(if (name in enabled) R.drawable.i_select_on else R.drawable.i_select_off)
            scaleType = ImageView.ScaleType.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener {
                if (!enabled.remove(name)) enabled.add(name)
                store.edit().putString("toolbar_engines", order.filter { it in enabled }.joinToString(",")).apply()
                changed = true; renderScreen()
            }
        }, dp(48), dp(48))
        row.setOnDragListener { _, event ->
            val from = event.localState as? String
            if (event.action == DragEvent.ACTION_DROP && from != null && from != name) {
                val to = order.indexOf(name)
                val fromIdx = order.indexOf(from)
                order.remove(from)
                val insertAt = if (to < 0) order.size else if (fromIdx in 0 until to) to - 1 else to
                order.add(insertAt.coerceIn(0, order.size), from)
                store.edit().putString("toolbar_order", order.joinToString(",")).apply()
                changed = true
                row.post { renderScreen() }
            }
            true
        }
        list.addView(row, -1, -2)
    }
}

internal fun ScreenActivity.privacyScreen() {
    toggleRow("Do not track", null, "dnt", true) { changed = true }
    toggleRow("Disable WebRTC", null, "webrtc_off", false)
    toggleRow("Do not sell or share data", "Request the website not to sell or share my data to protect privacy (experimental)", "gpc", false)
}

internal fun ScreenActivity.advancedScreen() {
    toggleRow("Enable force zoom", null, "forcezoom", false)
    toggleRow("Show sniffer button automatically", null, "sniffer_btn", false)
    if (debuggingAllowed()) toggleRow("Enable webpage debugging", null, "webdebug", false) { on ->
        try { WebView.setWebContentsDebuggingEnabled(on) } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in advancedScreen", err) }
    }
    toggleRow("Disable Custom Tabs", "Open links from other apps as regular browser tabs", "disable_custom_tabs", false)
    val allowSsl = SiteConfig.allowSsl(this)
    fun setSslOption(enabled: Boolean) {
        store.edit().putBoolean("allowssl", enabled).apply()
        changed = true
        renderScreen()
    }
    addRow("Ignore SSL certificate warnings",
        "Hide certificate alerts. On Android 10 or newer, also accept matching, valid certificates verified by a CA you installed.",
        end = if (allowSsl) R.drawable.i_select_on else R.drawable.i_select_off) {
        if (allowSsl) setSslOption(false)
        else AlertDialog.Builder(this).setTitle("Ignore SSL certificate warnings?")
            .setMessage("A certificate authority you installed can inspect your traffic. Password saving and filling will be disabled. Unverified connections will still be blocked.")
            .setPositiveButton("Enable") { _, _ -> setSslOption(true) }
            .setNegativeButton("Cancel", null).show()
    }
}

internal fun ScreenActivity.nightScreen() {
    addRow("Night filter for web contents") { nightFilterDialog() }
    toggleRow("Force dark for web contents", "When enabled, webpages will be forced to darken, which may cause some pages to behave abnormally.", "force_dark", false)
}

internal fun ScreenActivity.nightFilterDialog() {
    var dim = store.prefInt("night_dim", 20).coerceIn(0, 80)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(18), dp(22), dp(10))
    }
    val preview = label("Less is more.", 14f).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(34), dp(16), dp(34))
    }
    fun drawPreview() {
        val shade = (255 - dim * 255 / 100).coerceIn(40, 255)
        preview.background = round(android.graphics.Color.rgb(shade, shade, shade), 18)
        preview.setTextColor(if (shade < 140) -1 else TEXT)
    }
    drawPreview()
    val slider = SeekBar(this).apply {
        max = 80; progress = dim
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                dim = value; drawPreview()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }
    box.addView(preview, -1, -2)
    box.addView(slider, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
    AlertDialog.Builder(this).setView(box)
        .setPositiveButton("OK") { _, _ ->
            store.edit().putInt("night_dim", dim).putBoolean("night_filter", true).apply()
            changed = true
        }
        .setNegativeButton("Cancel", null).show()
}
