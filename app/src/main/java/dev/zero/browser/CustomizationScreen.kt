package dev.zero.browser

import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import java.io.File

internal fun ScreenActivity.buildCustomization(): View {
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(0xFF212121.toInt()) }
    val headWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    head.addView(icon(R.drawable.i_back) { finish() }.apply {
        setColorFilter(-1)
    }, dp(44), dp(48))
    head.addView(label("Customization", 17f).apply {
        setPadding(0, 0, 0, 0); setTextColor(-1); typeface = Typeface.DEFAULT_BOLD
    }, -2, dp(48))
    headWrap.addView(head, -1, dp(48))
    root.addView(headWrap)
    val preview = WebView(this).apply {
        setBackgroundColor(-1)
        settings.javaScriptEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        webViewClient = object : WebViewClient() {
            private val loader = zeroAssetLoader()
            override fun shouldInterceptRequest(view: WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                return loader.shouldInterceptRequest(Uri.parse(u)) ?: android.webkit.WebResourceResponse(
                    "text/plain", "utf-8", "".byteInputStream())
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (customPreview === view) customPreview = null
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                return true
            }
        }
    }
    customPreview = preview
    val card = FrameLayout(this).apply {
        background = round(-1, 24)
        clipToOutline = true
        addView(preview, FrameLayout.LayoutParams(-1, -1))
    }
    root.addView(card, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(12), dp(4), dp(12), dp(10)) })
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, 0)
        background = GradientDrawable().apply {
            setColor(0xFFF4F4F4.toInt())
            cornerRadii = floatArrayOf(dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(), 0f, 0f, 0f, 0f)
        }
    }
    customPanel = panel
    root.addView(panel, -1, dp(168))
    refreshCustomPreview()
    showCustomTab("Logo")
    return root
}

internal fun ScreenActivity.refreshCustomPreview() {
    val p = customPreview ?: return
    val generation = ++previewGeneration
    previewRequest?.cancel(true)
    previewRequest = onIo(work = { HomePage.buildHtml(applicationContext, false) }) { html ->
        if (customPreview === p && generation == previewGeneration)
            p.loadDataWithBaseURL(HOME_URL, html, "text/html", "utf-8", null)
    }
}

internal fun ScreenActivity.showCustomTab(tab: String) {
    customTab = tab
    val panel = customPanel ?: return
    panel.removeAllViews()
    val optionsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(4))
    }
    fun chooseOpt(title: String, key: String, def: String, values: Array<String>, onSet: ((String) -> Unit)? = null) {
        val cur = store.prefString(key, def)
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
        val cur = store.prefInt(key, def)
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
            val color = store.prefString("bg_color", "#FFFFFF")
            val bgImg = store.prefString("bg_image", "")
            val palette = listOf(
                "#FFFFFF", "#2F6BFF", "#263238", "#8D6E63", "#D2691E", "#E8C39E",
                "#B03030", "#E8912D", "#E9C46A", "#A8C686", "#4DB6AC", "#5B7DB1",
                "#7E57C2", "#BA68C8", "#C9A227", "#90A4AE", "#6D4C41", "#C62828",
                "#E5989B", "#F2B705", "#556B2F", "#D2B48C", "#4A4E69", "#000000"
            )
            fun circle(bg: GradientDrawable, selected: Boolean, click: () -> Unit): View {
                val wrap = FrameLayout(this).apply {
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    if (selected) background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(dp(2), 0xFF999999.toInt())
                    }
                    setOnClickListener { click() }
                }
                wrap.addView(View(this).apply { background = bg }, dp(46), dp(46))
                return wrap
            }
            optionsRow.addView(circle(GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(android.graphics.Color.parseColor(palette[0]))
                setStroke(dp(1), 0xFFCCCCCC.toInt())
            }, bgImg.isEmpty() && color.equals(palette[0], true)) {
                clearBackgroundImage(palette[0])
                changed = true; refreshCustomPreview(); showCustomTab(customTab)
            })
            // Image picker circle, second like the reference.
            val imgWrap = FrameLayout(this).apply {
                setPadding(dp(3), dp(3), dp(3), dp(3))
                if (bgImg.isNotEmpty()) background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setStroke(dp(2), 0xFF999999.toInt())
                }
                setOnClickListener {
                    val choices = if (bgImg.isEmpty()) arrayOf("Choose image") else arrayOf("Choose image", "Remove image")
                    AlertDialog.Builder(this@showCustomTab).setTitle("Background image").setItems(choices) { _, i ->
                        if (i == 1) {
                            clearBackgroundImage()
                            changed = true; refreshCustomPreview(); showCustomTab(customTab)
                        } else {
                            pickDocument(17, "image/*")
                        }
                    }.show()
                }
            }
            imgWrap.addView(ImageView(this).apply {
                setImageResource(R.drawable.i_image)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(-1); setStroke(dp(1), 0xFF333333.toInt())
                }
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }, dp(46), dp(46))
            optionsRow.addView(imgWrap)
            for (hex in palette.drop(1)) {
                optionsRow.addView(circle(GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(android.graphics.Color.parseColor(hex))
                }, bgImg.isEmpty() && color.equals(hex, true)) {
                    clearBackgroundImage(hex)
                    changed = true; refreshCustomPreview(); showCustomTab(customTab)
                })
            }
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
            optionsRow.addView(optionCard("Search part", if (store.prefBool("search_show", true)) "Show" else "Hide") {
                val now = !store.prefBool("search_show", true)
                store.edit().putBoolean("search_show", now).apply(); changed = true; refreshCustomPreview(); showCustomTab(customTab)
            })
            optionsRow.addView(optionCard("Custom CSS", "Edit") {
                val input = EditText(this).apply {
                    setText(store.prefString("custom_css", ""))
                    gravity = Gravity.TOP or Gravity.START; typeface = Typeface.MONOSPACE; minLines = 4
                }
                AlertDialog.Builder(this).setTitle("Custom CSS").setView(input)
                    .setPositiveButton("OK") { _, _ ->
                        store.edit().putString("custom_css", input.text.toString()).apply(); changed = true; refreshCustomPreview()
                    }.setNegativeButton("Cancel", null).show()
            })
            optionsRow.addView(optionCard("Clear icons", "") {
                AlertDialog.Builder(this).setTitle("Clear icons")
                    .setMessage("Remove all custom favorite icons and cached site icons?")
                    .setPositiveButton("Clear") { _, _ ->
                        onIo(BrowserIo.writes, work = { applicationContext.clearWebsiteIcons(includeFavorites = true) },
                            failed = { Toast.makeText(this, "Some icons could not be cleared", Toast.LENGTH_SHORT).show() }) {
                            changed = true; refreshCustomPreview(); showCustomTab(customTab)
                        }
                    }.setNegativeButton("Cancel", null).show()
            })
            optionsRow.addView(optionCard("Reset", "") {
                AlertDialog.Builder(this).setTitle("Reset")
                    .setMessage("Reset homepage customization to defaults?")
                    .setPositiveButton("Reset") { _, _ ->
                        resetHomeCustomization()
                        changed = true; refreshCustomPreview(); showCustomTab(customTab)
                    }.setNegativeButton("Cancel", null).show()
            })
        }
    }
    val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(optionsRow) }
    panel.addView(scroll, -1, dp(112))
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
        setPadding(dp(8), dp(10), dp(8), dp(6))
        minimumWidth = dp(78)
        setOnClickListener { click() }
    }
    val iconRes = when (title) {
        "Logo" -> R.drawable.i_home
        "Width" -> R.drawable.i_expand
        "Height" -> R.drawable.i_textsize
        "Corner radius" -> R.drawable.i_rotate
        "Opacity", "Border opacity" -> R.drawable.i_layers
        "Border width", "Bar style" -> R.drawable.i_menu
        "Icon style" -> R.drawable.i_star
        "Icon color" -> R.drawable.i_palette
        "Search location" -> R.drawable.i_search
        "Bar effect" -> R.drawable.i_eye
        "Search part" -> R.drawable.i_apps
        "Custom CSS" -> R.drawable.i_code
        "Clear icons" -> R.drawable.i_trash
        "Reset" -> R.drawable.i_reload
        else -> R.drawable.i_sliders
    }
    v.addView(ImageView(this).apply {
        setImageResource(iconRes); scaleType = ImageView.ScaleType.CENTER
    }, dp(30), dp(30))
    v.addView(label(title, 11.5f).apply { gravity = Gravity.CENTER; setTextColor(0xFF333333.toInt()); setPadding(0, dp(6), 0, 0) }, -2, -2)
    v.addView(label(value, 11f).apply {
        gravity = Gravity.CENTER; setTextColor(0xFF222222.toInt()); setPadding(0, dp(3), 0, 0)
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }, ViewGroup.LayoutParams(dp(80), -2))
    return v
}

internal fun ScreenActivity.resetHomeCustomization() {
    clearBackgroundImage()
    val ed = store.edit()
    listOf("logo_type", "logo_width", "logo_height", "logo_radius", "search_radius", "search_opacity",
        "search_border_width", "search_border_opacity", "search_style", "bg_color", "bg_image",
        "fav_width", "fav_height", "fav_radius", "fav_style", "fav_color", "search_location",
        "bar_effect", "search_show", "custom_css").forEach { ed.remove(it) }
    ed.apply()
}

private fun ScreenActivity.clearBackgroundImage(color: String? = null) {
    val old = store.prefString("bg_image", "")
    val edit = store.edit().remove("bg_image")
    if (color != null) edit.putString("bg_color", color)
    edit.apply()
    if (old.startsWith("home_bg") && old == File(old).name) {
        val app = applicationContext
        BrowserIo.writes.execute { File(app.userFilesDir(), old).delete() }
    }
}

