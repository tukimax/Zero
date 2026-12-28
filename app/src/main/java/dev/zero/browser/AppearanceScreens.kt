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

internal fun ScreenActivity.toolbarScreen() {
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

internal fun ScreenActivity.customizeMenuScreen() {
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

internal fun ScreenActivity.customizeContextScreen() {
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

internal fun ScreenActivity.fontScreen() {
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

internal fun ScreenActivity.customFonts(): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    try {
        val arr = org.json.JSONArray(store.getString("custom_fonts", "[]") ?: "[]")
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
    val list = customFonts().filterNot { it.first == name && it.second == path }.toMutableList()
    saveCustomFonts(list)
    try { File(userFilesDir(), path).delete() } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in removeCustomFont", err) }
    if ((store.getString("font", "") ?: "") == "custom:$path") store.edit().putString("font", "").apply()
}

internal fun ScreenActivity.pickFont() {
    val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream"))
    startActivityForResult(i, 16)
}

internal fun ScreenActivity.gesturesScreen() {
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

