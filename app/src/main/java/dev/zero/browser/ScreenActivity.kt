package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.*
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.*

val engines = linkedMapOf(
    "Google" to "https://www.google.com/search?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q=",
    "Bing" to "https://www.bing.com/search?q=")

/* >sub-layar  @berfungsi  ?toggle mati  !toggle nyala  #judul  Nama~Nilai  (lainnya: belum berfungsi) */
private val screens = mapOf(
    "Settings" to ">General|>Customization|>Privacy|>Advanced|>Scripts",
    "General" to ">User-agent|@Clear data|>Ad blocking|>Site configuration|>Password manager|>Night mode|>Reader mode|>Toolbar settings|>Customize menu|>Customize context menu|Language~System|@Homepage|>Search settings|@Orientation|Download location~/sdcard/Download|Download manager~System download manager|External video player~System sharing|@Clear data on exit|>Font|>Gestures|@Import/export bookmarks|Import data|Export data~Bookmarks, settings, scripts and ad filters|@Restore tabs on startup|@Show toast to undo closing tab|@Set as default browser",
    "Search settings" to "@Search engine|@Search suggestions|Search toolbar~Enabled",
    "Privacy" to "!Do not track|?Disable WebRTC|?Do not sell or share data",
    "Advanced" to "?Enable force zoom|?Show sniffer button automatically|?Enable webpage debugging|?Disable Custom Tabs|Ignore SSL certificate warnings~Connection may be insecure",
    "User-agent" to "!Default|?Android (Phone)|?Android (Tablet)|?Windows (Chrome)|?Windows (IE 11)|?macOS|?iPhone|?iPad|?Symbian|#Advanced|User-agent in desktop mode~Default",
    "Ad blocking" to "!Ad blocking|!Enable built-in filters|Custom filters~Including custom filters and marked ads|Filter subscriptions~Adblock Plus filter lists|!Expand webpage content automatically",
    "Site configuration" to "All sites|#Content|Text size~100%|User-agent~Default|Desktop site~Off|Images~Allowed|#Basics|Ad blocking~On|#Permissions|Microphone~Ask first|Camera~Ask first|Clipboard~Allowed|Open app~Ask first|Page redirection~Allowed|Location~Blocked|#Advanced|JavaScript~Allowed|Cookies~Allowed|Pop-ups~Allowed|Go back without reloading~On",
    "Password manager" to "!Offer to save passwords|Passwords|Sites that never save passwords|Import passwords~From a CSV file|Export passwords~Delete the file after use",
    "Night mode" to "Night filter for web contents|!Force dark for web contents",
    "Reader mode" to "?Require confirmation to show reader|#Appearance|Theme~White|Text size~17px|Custom reader CSS",
    "Toolbar settings" to "Toolbar UI mode~Sandwich|Auto-hide toolbars~Always show|?Enable tab bar|URL field content~Title|!Color mode",
    "Customize context menu" to "!Open in background|!Open in new tab|!View image|?Save image|!Download image|?Copy image|!Share image|!Search by image|!Picture mode|!Page info|!Mark as ad|?Copy link text|!Select text|!Scan QR code|!Copy link|!Share",
    "Font" to "!Default|Add font",
    "Gestures" to "!Back/Forward gesture|?Use volume keys to scroll|Video player gestures|Keyboard shortcuts|Toolbar~Long-press and swipe actions|Floating button~Change actions",
    "Scripts" to "Add script|Update")

class ScreenActivity : Activity() {
    private val store by lazy { getSharedPreferences("zero", MODE_PRIVATE) }
    private lateinit var list: LinearLayout
    private var title0 = "Settings"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title0 = intent.getStringExtra("title") ?: "Settings"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val head = LinearLayout(this)
        head.addView(icon(R.drawable.i_back) { finish() }, dp(52), dp(56))
        head.addView(label(title0, 20f), -2, dp(56))
        root.addView(head)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (title0 == "Settings") root.addView(searchBox(), LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) })
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        when (title0) {
            "Customization" -> customization(root)
            "Downloads" -> downloads(root)
            "Customize menu" -> customizeMenu()
            "Customize context menu" -> contextItems.forEach { (name, icon) -> add(name, icon, false, R.drawable.i_on) }
            else -> screens[title0]?.split("|")?.forEach { row(it) }
        }
        setContentView(root)
    }

    private fun add(text: CharSequence, icon: Int = 0, enabled: Boolean = true, end: Int = 0, click: () -> Unit = {}) {
        list.addView(label("").apply {
            this.text = text; alpha = if (enabled) 1f else .4f
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, end, 0); compoundDrawablePadding = dp(24)
            minHeight = dp(60); setPadding(dp(16), dp(8), dp(16), dp(8))
            if (enabled) setOnClickListener { click() }
        }, -1, -2)
    }

    private fun two(name: String, value: String): CharSequence = SpannableString("$name\n$value").apply {
        setSpan(RelativeSizeSpan(.85f), name.length, length, 0)
        setSpan(ForegroundColorSpan(0xFF777777.toInt()), name.length, length, 0)
    }

    private fun open(name: String) = startActivity(Intent(this, ScreenActivity::class.java).putExtra("title", name))

    private fun row(spec: String) {
        val name = spec.trimStart('>', '@', '?', '!', '#').substringBefore('~')
        when (spec[0]) {
            '>' -> add(name, mapOf("General" to R.drawable.i_wrench, "Customization" to R.drawable.i_palette,
                "Privacy" to R.drawable.i_shield, "Advanced" to R.drawable.i_sliders, "Scripts" to R.drawable.i_code)[name]
                ?.takeIf { title0 == "Settings" } ?: 0) { open(name) }
            '@' -> working(name)
            '?' -> add(name, enabled = false, end = R.drawable.i_off)
            '!' -> add(name, enabled = false, end = R.drawable.i_on)
            '#' -> add(name, enabled = false)
            else -> add(if ('~' in spec) two(name, spec.substringAfter('~')) else name, enabled = false)
        }
    }

    private fun choose(name: String, key: String, def: Int, options: Array<String>) =
        add(two(name, options[store.getInt(key, def)])) {
            AlertDialog.Builder(this).setTitle(name)
                .setSingleChoiceItems(options, store.getInt(key, def)) { d, i ->
                    store.edit().putInt(key, i).apply(); d.dismiss(); recreate()
                }.show()
        }

    private fun working(name: String) {
        when (name) {
            "Clear data" -> add(name) { clearData(name, "1100") { wipe(it) } }
            "Clear data on exit" -> add(name) {
                clearData(name, store.getString("exit", "0000")!!) { store.edit().putString("exit", it).apply() }
            }
            "Orientation" -> choose(name, "orientation", 0, arrayOf("System", "Auto", "Portrait", "Landscape"))
            "Restore tabs on startup" -> choose(name, "restore", 0, arrayOf("Don't restore", "Always restore", "Ask first"))
            "Show toast to undo closing tab" -> choose(name, "undo", 0, arrayOf("Off", "On"))
            "Search suggestions" -> choose(name, "suggest", 1, arrayOf("Off", "On"))
            "Search engine" -> {
                val current = store.getString("engine", "Google")!!
                add(two(name, current)) {
                    val names = engines.keys.toTypedArray()
                    AlertDialog.Builder(this).setTitle(name).setSingleChoiceItems(names, names.indexOf(current)) { d, i ->
                        store.edit().putString("engine", names[i]).apply(); d.dismiss(); recreate()
                    }.show()
                }
            }
            "Homepage" -> add(two(name, store.getString("home", "")!!.ifEmpty { "Default" })) {
                val input = EditText(this).apply { hint = "Kosong = default"; setText(store.getString("home", "")) }
                AlertDialog.Builder(this).setTitle(name).setView(input).setPositiveButton("OK") { _, _ ->
                    val u = input.text.toString().trim()
                    store.edit().putString("home", if (u.isEmpty() || "://" in u) u else "https://$u").apply(); recreate()
                }.show()
            }
            "Import/export bookmarks" -> add(name) { startActivity(Intent(this, LibraryActivity::class.java)) }
            "Set as default browser" -> add(name) {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        }
    }

    private fun searchBox() = EditText(this).apply {
        hint = "Search"; setSingleLine(); background = round(0xFFEFEFEF.toInt(), 28); setPadding(dp(20), 0, dp(20), 0)
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                list.removeAllViews()
                val q = s.toString().trim()
                if (q.isEmpty()) screens["Settings"]!!.split("|").forEach { row(it) }
                else screens.forEach { (screen, specs) ->
                    specs.split("|").map { it.trimStart('>', '@', '?', '!', '#').substringBefore('~') }
                        .filter { it.contains(q, true) }.forEach { name -> add(two(name, screen)) { open(screen) } }
                }
            }
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
    }

    private fun strip(names: List<String>, click: (String) -> Unit = {}) = HorizontalScrollView(this).apply {
        val line = LinearLayout(this@ScreenActivity)
        names.forEach { n ->
            line.addView(label(n, 14f).apply { gravity = Gravity.CENTER; setOnClickListener { click(n) } }, -2, dp(52))
        }
        addView(line)
    }

    private fun customization(root: LinearLayout) {
        list.gravity = Gravity.CENTER_HORIZONTAL; list.setPadding(dp(24), dp(80), dp(24), dp(80))
        list.addView(ImageView(this).apply { setImageResource(R.drawable.logo) }, dp(96), dp(96))
        list.addView(View(this).apply { background = round(-1, 28, true) }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(24) })
        val tabs = linkedMapOf(
            "Logo" to listOf("Logo\nDefault", "Width\nAdaptive", "Height\n72px", "Corner radius\n50%"),
            "Search bar" to listOf("Corner radius\n100%", "Opacity\n0%", "Border width\n1px", "Border opacity\n24%", "Bar style\nRectangle"),
            "Background" to listOf("Color", "Image"),
            "Favorites" to listOf("Width\n48px", "Height\nAdaptive", "Corner radius\n100%", "Icon style\nIcon first", "Icon color\nColorful"),
            "Advanced" to listOf("Search location\nAddress bar", "Bar effect\nTransparent", "Search part\nShow", "Custom CSS", "Clear icons"))
        val options = FrameLayout(this)
        fun show(tab: String) { options.removeAllViews(); options.addView(strip(tabs[tab]!!).apply { alpha = .4f }) }
        show("Logo")
        root.addView(options, -1, dp(60))
        root.addView(strip(tabs.keys.toList()) { show(it) })
    }

    private fun customizeMenu() {
        list.removeAllViews()
        add("Tahan lalu geser untuk mengurutkan  •  ketuk di sini untuk RESET") {
            store.edit().remove("menu").apply(); customizeMenu()
        }
        val names = orderedMenu().map { it.first }.toMutableList()
        val icons = menuItems.toMap()
        val width = resources.displayMetrics.widthPixels / 5
        val grid = GridLayout(this).apply { columnCount = 5 }
        names.forEach { name ->
            val cell = label(name, 11f).apply {
                gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(8), dp(2), 0)
                setCompoundDrawablesWithIntrinsicBounds(0, icons[name]!!, 0, 0); compoundDrawablePadding = dp(6)
                setOnLongClickListener { startDragAndDrop(null, View.DragShadowBuilder(this), name, 0); true }
                setOnDragListener { _, event ->
                    val from = event.localState as? String
                    if (event.action == DragEvent.ACTION_DROP && from != null && from != name) {
                        val to = names.indexOf(name)
                        names.remove(from); names.add(to, from)
                        store.edit().putString("menu", names.joinToString(",")).apply()
                        post { customizeMenu() }
                    }
                    true
                }
            }
            grid.addView(cell, android.view.ViewGroup.LayoutParams(width, dp(84)))
        }
        list.addView(grid)
    }

    private fun downloads(root: LinearLayout) {
        root.addView(strip(listOf("All", "Documents", "Archives", "APK", "Images", "Video")), 1)
        add("Buka daftar unduhan sistem", R.drawable.i_download) {
            startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
        }
        root.addView(strip(listOf("New", "Edit")).apply { alpha = .4f })
    }

    private fun clearData(title: String, current: String, done: (String) -> Unit) {
        val names = arrayOf("Cache", "History", "Web storage", "Cookies (login)")
        val picked = BooleanArray(4) { current[it] == '1' }
        AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(names, picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("OK") { _, _ -> done(picked.joinToString("") { if (it) "1" else "0" }) }
            .setNegativeButton("Cancel", null).show()
    }
}
