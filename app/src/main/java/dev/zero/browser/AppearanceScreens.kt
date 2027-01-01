package dev.zero.browser

import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File

internal fun ScreenActivity.circle(color: Int, selected: Boolean): View {
    val v = View(this)
    v.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        if (selected) setStroke(dp(3), ACCENT) else setStroke(dp(1), 0xFFDDDDDD.toInt())
    }
    return v
}

internal fun ScreenActivity.readerScreen() {
    toggleRow("Require confirmation to show reader", "Show reader when clicking on the address bar's reader mode icon", "reader_confirm", false)
    header("Appearance")
    val themeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(6))
    }
    val selectedTheme = store.prefInt("reader_theme", 0).coerceIn(0, readerThemes.lastIndex)
    readerThemes.forEachIndexed { i, theme ->
        val c = circle(android.graphics.Color.parseColor(theme.first), i == selectedTheme)
        c.setOnClickListener {
            store.edit().putInt("reader_theme", i).apply(); changed = true; renderScreen()
        }
        themeRow.addView(c, LinearLayout.LayoutParams(dp(40), dp(30)).apply { setMargins(dp(4), 0, dp(4), 0) })
    }
    list.addView(themeRow, -1, dp(48))
    val size = store.prefInt("reader_size", 17).coerceIn(12, 32)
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
            setText(store.prefString("reader_css", ""))
            minLines = 4; gravity = Gravity.TOP
        }
        AlertDialog.Builder(this).setTitle("Custom reader CSS").setView(input)
            .setPositiveButton("OK") { _, _ ->
                store.edit().putString("reader_css", input.text.toString()).apply(); changed = true; renderScreen()
            }.setNegativeButton("Cancel", null).show()
    }
}

internal fun ScreenActivity.toolbarScreen() {
    val preview = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(-1, 20, true, 0xFFDDDDDD.toInt())
        setPadding(dp(6), dp(6), dp(6), dp(6))
    }
    // Preview follows the selected mode, like Via.
    fun addrRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = round(0xFFF0F0F0.toInt(), 20)
            setPadding(dp(10), 0, dp(6), 0)
        }
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_search) }, dp(28), dp(36))
        row.addView(label("Webpage", 14f), LinearLayout.LayoutParams(0, dp(36), 1f))
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_reload) }, dp(32), dp(36))
        return row
    }
    fun tabIcon(): View = FrameLayout(this).apply {
        addView(label("1", 11f).apply {
            gravity = Gravity.CENTER
            background = round(0, 5, true, 0xFF222222.toInt())
        }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
    }
    fun navRow(): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf(R.drawable.i_back, R.drawable.i_forward, R.drawable.i_home).forEach { r ->
            row.addView(ImageView(this).apply { setImageResource(r) }, LinearLayout.LayoutParams(0, dp(36), 1f))
        }
        row.addView(tabIcon(), LinearLayout.LayoutParams(0, dp(36), 1f))
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_menu) }, LinearLayout.LayoutParams(0, dp(36), 1f))
        return row
    }
    fun singleRow(): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(addrRow(), LinearLayout.LayoutParams(0, dp(38), 1.6f))
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_home) }, LinearLayout.LayoutParams(0, dp(36), 1f))
        row.addView(tabIcon(), LinearLayout.LayoutParams(0, dp(36), 1f))
        row.addView(ImageView(this).apply { setImageResource(R.drawable.i_menu) }, LinearLayout.LayoutParams(0, dp(36), 1f))
        return row
    }
    fun page() = View(this).apply { setBackgroundColor(0xFFF0F0F0.toInt()) }
    when (store.prefInt("toolbar_mode", 0).coerceIn(0, 3)) {
        1 -> { preview.addView(singleRow(), -1, dp(42)); preview.addView(page(), LinearLayout.LayoutParams(-1, 0, 1f)) }
        2 -> { preview.addView(page(), LinearLayout.LayoutParams(-1, 0, 1f)); preview.addView(singleRow(), -1, dp(42)) }
        3 -> {
            preview.addView(page(), LinearLayout.LayoutParams(-1, 0, 1f))
            preview.addView(addrRow(), LinearLayout.LayoutParams(-1, dp(38)).apply { setMargins(dp(6), dp(4), dp(6), 0) })
            preview.addView(navRow(), -1, dp(38))
        }
        else -> {
            preview.addView(addrRow(), LinearLayout.LayoutParams(-1, dp(38)).apply { setMargins(dp(6), dp(2), dp(6), dp(4)) })
            preview.addView(page(), LinearLayout.LayoutParams(-1, 0, 1f))
            preview.addView(navRow(), -1, dp(38))
        }
    }
    list.addView(preview, LinearLayout.LayoutParams(-1, dp(182)).apply { setMargins(dp(28), dp(10), dp(28), dp(12)) })
    val modes = arrayOf("Sandwich", "Toolbar at top", "Toolbar at bottom", "Two-row toolbar")
    chooseRow("Toolbar UI mode", null, modes[store.prefInt("toolbar_mode", 0).coerceIn(0, 3)], modes) {
        store.edit().putInt("toolbar_mode", modes.indexOf(it)).apply()
    }
    val hideModes = arrayOf("Always show", "Scroll to hide/show", "Press to hide/show")
    addRow("Auto-hide toolbars", hideModes[store.prefInt("autohide", 0).coerceIn(0, 2)]) {
        autoHideDialog(hideModes)
    }
    val tabBarOn = store.prefBool("tabbar", false)
    // applyToolbarLayout places the tab bar in every toolbar mode.
    addRow("Enable tab bar", null, end = if (tabBarOn) R.drawable.i_select_on else R.drawable.i_select_off) {
        store.edit().putBoolean("tabbar", !tabBarOn).apply()
        changed = true; renderScreen()
    }
    val urlModes = arrayOf("Title", "URL", "Domain")
    chooseRow("URL field content", null, urlModes[store.prefInt("urlcontent", 0).coerceIn(0, 2)], urlModes) {
        store.edit().putInt("urlcontent", urlModes.indexOf(it)).apply()
    }
    val colorAuto = store.prefInt("uicolor", 0) == 0
    addRow("Color mode", "Auto-adjust color of toolbars", end = if (colorAuto) R.drawable.i_select_on else R.drawable.i_select_off) {
        store.edit().putInt("uicolor", if (colorAuto) 1 else 0).apply()
        changed = true; renderScreen()
    }
}

internal fun ScreenActivity.autoHideDialog(modes: Array<String>) {
    val cur = store.prefInt("autohide", 0).coerceIn(0, 2)
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(10), dp(18), dp(14))
    }
    lateinit var dialog: AlertDialog
    modes.forEachIndexed { i, name ->
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setOnClickListener {
                store.edit().putInt("autohide", i).apply()
                changed = true; dialog.dismiss(); renderScreen()
            }
        }
        // Phone outline illustration: bars shown, hidden on scroll, or a
        // press target at the bottom.
        val phone = FrameLayout(this).apply {
            background = round(0, 10, true, if (i == cur) ACCENT else 0xFF555555.toInt())
        }
        if (i == 0) {
            phone.addView(View(this).apply { setBackgroundColor(0xFFE8EEFF.toInt()) },
                FrameLayout.LayoutParams(-1, dp(14), Gravity.TOP))
            phone.addView(View(this).apply { setBackgroundColor(0xFFE8EEFF.toInt()) },
                FrameLayout.LayoutParams(-1, dp(14), Gravity.BOTTOM))
        } else if (i == 2) {
            phone.addView(View(this).apply {
                background = round(0, 8, true, 0xFF555555.toInt())
            }, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(10)
            })
        }
        cell.addView(phone, dp(56), dp(104))
        cell.addView(label(name, 11f).apply {
            gravity = Gravity.CENTER; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (i == cur) ACCENT else TEXT)
            setPadding(dp(2), dp(8), dp(2), 0)
        }, -1, -2)
        row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
    }
    dialog = AlertDialog.Builder(this).setTitle("Auto-hide toolbars").setView(row).create()
    dialog.window?.setBackgroundDrawable(round(-1, 24))
    dialog.show()
}

internal fun ScreenActivity.customizeMenuScreen() {
    // Via: added items first (hold and drag to rearrange, tap to remove),
    // then not-added items (tap to add). Saved as "save menus".
    val all = menuItems.map { it.first }
    val addedPref = store.prefString("menu_added", "")
    val added = if (addedPref.isEmpty()) defaultMenuAdded.toMutableList()
        else addedPref.split(",").filter { it in all }.toMutableList()
    val order = store.prefString("menu", "").split(",")
    added.sortBy { order.indexOf(it).let { i -> if (i < 0) 999 else i } }
    val notAdded = all.filter { it !in added }
    val icons = menuItems.toMap()
    val width = resources.displayMetrics.widthPixels / 5
    fun save() {
        store.edit()
            .putString("menu", added.joinToString(","))
            .putString("menu_added", added.joinToString(","))
            .apply()
        changed = true
    }
    note("Hold and drag to rearrange items")
    val grid = GridLayout(this).apply { columnCount = 5 }
    added.forEach { name ->
        val cell = label(name, 10.5f).apply {
            gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(5), dp(2), 0)
            setCompoundDrawablesWithIntrinsicBounds(0, icons[name] ?: R.drawable.i_page, 0, 0)
            compoundDrawablePadding = dp(4)
            setOnClickListener { added.remove(name); save(); renderScreen() }
            setOnLongClickListener { startDragAndDrop(null, View.DragShadowBuilder(this), name, 0); true }
            setOnDragListener { _, event ->
                val from = event.localState as? String
                if (event.action == DragEvent.ACTION_DROP && from != null && from != name) {
                    val to = added.indexOf(name)
                    val fromIdx = added.indexOf(from)
                    added.remove(from)
                    val insertAt = if (to < 0) added.size else if (fromIdx in 0 until to) to - 1 else to
                    added.add(insertAt.coerceIn(0, added.size), from)
                    save(); post { renderScreen() }
                }
                true
            }
        }
        grid.addView(cell, ViewGroup.LayoutParams(width, dp(74)))
    }
    list.addView(grid, -1, -2)
    if (notAdded.isNotEmpty()) {
        note("Hold and drag or tap to add item")
        val grid2 = GridLayout(this).apply { columnCount = 5 }
        notAdded.forEach { name ->
            val cell = label(name, 10.5f).apply {
                gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(5), dp(2), 0)
                alpha = 0.45f
                setCompoundDrawablesWithIntrinsicBounds(0, icons[name] ?: R.drawable.i_page, 0, 0)
                compoundDrawablePadding = dp(4)
                setOnClickListener { added.add(name); save(); renderScreen() }
            }
            grid2.addView(cell, ViewGroup.LayoutParams(width, dp(74)))
        }
        list.addView(grid2, -1, -2)
    }
}

internal fun ScreenActivity.customizeContextScreen() {
    val enabled = enabledContextItems().map { it.first }.toSet()
    contextItems.forEach { (name, icon) ->
        val on = name in enabled
        addRow(name, icon = icon, end = if (on) R.drawable.i_select_on else R.drawable.i_select_off) {
            val next = enabledContextItems().map { it.first }.toMutableSet()
            if (!next.remove(name)) next.add(name)
            val ordered = contextItems.map { it.first }.filter { it in next }
            store.edit().putString("ctxmenu", ordered.joinToString(",")).apply()
            changed = true; renderScreen()
        }
    }
    header("Search by image")
    val enginesList = arrayOf("Google Lens", "Bing", "TinEye", "Yandex", "Baidu", "SauceNAO", "IQDB", "3D IQDB", "WhatAnime", "Ascii2D")
    val current = store.prefString("image_search", "Google Lens")
    enginesList.forEach { name ->
        addRow(name, end = if (name == current) R.drawable.i_select_on else R.drawable.i_select_off) {
            store.edit().putString("image_search", name).apply(); changed = true; renderScreen()
        }
    }
}

internal fun ScreenActivity.fontScreen() {
    val current = store.prefString("font", "")
    val presets = listOf("" to "Default", "sans" to "Sans serif", "serif" to "Serif", "mono" to "Monospace")
    presets.forEach { (key, label) ->
        addRow(label, end = if (current == key) R.drawable.i_select_on else R.drawable.i_select_off) {
            store.edit().putString("font", key).apply(); changed = true; renderScreen()
        }
    }
    val custom = customFonts()
    custom.forEach { (name, path) ->
        val key = "custom:$path"
        addRow(name, "Custom font", end = if (current == key) R.drawable.i_select_on else R.drawable.i_select_off) {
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

internal fun ScreenActivity.customFonts(): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    try {
        val arr = org.json.JSONArray(store.prefString("custom_fonts", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(o.optString("name") to o.optString("path"))
        }
    } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in customFonts", err) }
    return out
}

internal fun ScreenActivity.saveCustomFonts(list: List<Pair<String, String>>) {
    val arr = org.json.JSONArray()
    list.forEach { arr.put(org.json.JSONObject().apply { put("name", it.first); put("path", it.second) }) }
    store.edit().putString("custom_fonts", arr.toString()).apply()
}

internal fun ScreenActivity.removeCustomFont(name: String, path: String) {
    val remaining = customFonts().filterNot { it.first == name && it.second == path }
    saveCustomFonts(remaining)
    if (remaining.none { it.second == path }) {
        if (store.prefString("font", "") == "custom:$path") store.edit().remove("font").apply()
        if (isUserFont(path)) onIo(BrowserIo.writes, work = {
            val file = File(applicationContext.userFilesDir(), path)
            check(!file.exists() || file.delete())
        }, failed = { Toast.makeText(this, "Unable to remove font file", Toast.LENGTH_SHORT).show() }) {}
    }
}

internal fun ScreenActivity.pickFont() {
    pickDocument(16, "*/*", types = arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream"))
}

val gestureActions = listOf(
    "" to listOf("None"),
    "Tab actions" to listOf("New tab", "Last tab", "Next tab", "Go back",
        "Go forward", "Close tab", "Close all tabs", "Duplicate tab"),
    "Feature actions" to listOf("Open bookmark", "Open bookmarks dialog", "Open history",
        "Show tabs panel", "Open downloads", "Open settings", "Find in page", "Translate",
        "Read aloud", "Reader mode"),
    "Address bar actions" to listOf("Input URL"),
    "Webpage actions" to listOf("Save page", "Reload", "View source", "Add bookmark",
        "Page up", "Page down", "Scroll to top", "Scroll to bottom")
)

internal fun ScreenActivity.gesturesScreen() {
    toggleRow("Back/Forward gesture", null, "gesture_bf", true)
    toggleRow("Use volume keys to scroll", null, "vol_scroll", false)
    addRow("Video player gestures", null) { open("Video player gestures") }
    addRow("Keyboard shortcuts", null) { open("Keyboard shortcuts") }
    header("Toolbar")
    note("Tap to set a long-press action, long-press to view it, or swipe to set a swipe action")
    gesturePill("toolbar_lp", "toolbar_swipe",
        listOf(R.drawable.i_back, R.drawable.i_forward, R.drawable.i_home,
            R.drawable.i_tab_count, R.drawable.i_menu))
    header("Floating button")
    note("Set actions for swipe left, swipe up, tap, swipe down and swipe right, in that order. Drag slowly to move the button.")
    gesturePill("floating_btn", null,
        listOf(R.drawable.i_back, R.drawable.i_tab_rect, R.drawable.i_search,
            R.drawable.i_reload, R.drawable.i_forward))
}

private fun ScreenActivity.gesturePill(tapPrefix: String, swipePrefix: String?, icons: List<Int>) {
    val pill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = round(0xFFF7F7F7.toInt(), 24, true, 0xFFDDDDDD.toInt())
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }
    icons.forEachIndexed { i, res ->
        var downX = 0f
        pill.addView(icon(res) {
            open("Select action:$tapPrefix$i")
        }.apply {
            setOnLongClickListener {
                val cur = store.prefString("$tapPrefix$i", "None")
                Toast.makeText(context, cur, Toast.LENGTH_SHORT).show()
                true
            }
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> downX = e.x
                    android.view.MotionEvent.ACTION_UP -> {
                        if (swipePrefix != null && kotlin.math.abs(e.x - downX) > dp(40)) {
                            open("Select action:$swipePrefix$i")
                            return@setOnTouchListener true
                        }
                    }
                }
                false
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
    }
    list.addView(pill, LinearLayout.LayoutParams(-1, dp(56)).apply {
        setMargins(dp(14), dp(4), dp(14), dp(8))
    })
}

internal fun ScreenActivity.selectActionScreen(prefKey: String) {
    val cur = store.prefString(prefKey, "None")
    gestureActions.forEach { (group, actions) ->
        if (group.isNotEmpty()) header(group)
        actions.forEach { action ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
            }
            val iconRes = when (action) {
                "None" -> R.drawable.i_block
                "New tab" -> R.drawable.i_plus
                "Last tab", "Go back" -> R.drawable.i_back
                "Next tab", "Go forward" -> R.drawable.i_forward
                "Close tab" -> R.drawable.i_close
                "Close all tabs" -> R.drawable.i_close_all
                "Duplicate tab" -> R.drawable.i_layers
                "Open bookmark", "Open bookmarks dialog" -> R.drawable.i_star
                "Open history" -> R.drawable.i_clock
                "Show tabs panel" -> R.drawable.i_tab_rect
                "Open downloads" -> R.drawable.i_download
                "Open settings" -> R.drawable.i_gear
                "Find in page" -> R.drawable.i_find
                "Translate" -> R.drawable.i_translate
                "Read aloud" -> R.drawable.i_aloud
                "Reader mode" -> R.drawable.i_page
                "Input URL" -> R.drawable.i_search
                "Save page" -> R.drawable.i_save
                "Reload" -> R.drawable.i_reload
                "View source" -> R.drawable.i_code
                "Add bookmark" -> R.drawable.i_addstar
                "Page up", "Scroll to top" -> R.drawable.i_up
                "Page down", "Scroll to bottom" -> R.drawable.i_down
                else -> R.drawable.i_block
            }
            row.addView(android.widget.ImageView(this).apply { setImageResource(iconRes) }, dp(28), dp(48))
            row.addView(label(action, 14.5f).apply { setPadding(dp(14), 0, 0, 0) },
                LinearLayout.LayoutParams(0, dp(48), 1f))
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(if (action == cur) R.drawable.i_select_on else R.drawable.i_select_off)
            }, dp(28), dp(48))
            row.setOnClickListener {
                store.edit().putString(prefKey, action).apply()
                changed = true
                onBackPressed()
            }
            list.addView(row, -1, dp(48))
        }
    }
}

internal fun ScreenActivity.videoGesturesScreen() {
    toggleRow("Enable video player gestures",
        "Allow swipe to adjust video progress, screen brightness, device volume when playing video in full screen if possible",
        "video_gestures", true)
    header("Gestures")
    toggleRow("Swipe to seek", null, "video_gesture_seek", true)
    toggleRow("Hold to speed up", null, "video_gesture_hold", true)
    toggleRow("Adjust volume", null, "video_gesture_volume", true)
    toggleRow("Adjust brightness", null, "video_gesture_brightness", true)
}

internal fun ScreenActivity.keyboardShortcutsScreen() {
    toggleRow("Enable keyboard shortcuts", null, "shortcuts", true)
    listOf(
        "Ctrl + t" to "New tab", "Ctrl + Tab" to "Next tab",
        "Ctrl + Shift + Tab" to "Last tab", "Alt + [" to "Go back",
        "Alt + ]" to "Go forward", "Ctrl + w" to "Close tab",
        "Alt + f" to "Menu", "Ctrl + Shift + b" to "Bookmarks",
        "Ctrl + h" to "History", "Ctrl + f" to "Find in page",
        "Ctrl + l" to "Input URL", "F5 / Ctrl + r" to "Reload",
        "Ctrl + u" to "View source", "Ctrl + d" to "Add bookmark"
    ).forEach { (key, action) ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
        }
        row.addView(label(key, 14.5f).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(0, dp(48), 1f))
        row.addView(label(action, 14.5f), -2, dp(48))
        list.addView(row, -1, dp(48))
    }
}

