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

internal fun ScreenActivity.buildCustomization(): View {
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

internal fun ScreenActivity.refreshCustomPreview() {
    val p = customPreview ?: return
    try {
        p.loadDataWithBaseURL(HOME_URL, HomePage.buildHtml(this, false), "text/html", "utf-8", null)
    } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in refreshCustomPreview", err) }
}

internal fun ScreenActivity.showCustomTab(tab: String) {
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

internal fun ScreenActivity.optionCard(title: String, value: String, click: () -> Unit): View {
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

internal fun ScreenActivity.resetHomeCustomization() {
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

