package dev.zero.browser

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputFilter
import android.view.Gravity
import android.widget.*

internal fun ScreenActivity.adblockScreen() {
    val enabled = store.prefBool("adblock", true)
    addRow("Ad blocking", "${AdBlock.blockedCount()} ads blocked", end = if (enabled) R.drawable.i_select_on else R.drawable.i_select_off) {
        val now = !store.prefBool("adblock", true)
        store.edit().putBoolean("adblock", now).apply()
        changed = true
        if (now) AdBlock.refresh(this, automatic = true)
        renderScreen()
    }
    toggleRow("Enable built-in filters", "Built-in filters only block common ads", "adblock_builtin", true) {
        AdBlock.rebuildAsync(this)
    }
    addRow("Custom filters", "Adblock Plus rules and ads marked on webpages") { open("Custom filters") }
    addRow("Filter subscriptions", "Subscribe to Adblock Plus filter lists") { open("Filter subscriptions") }
    note(AdBlock.stats(this))
    toggleRow("Expand webpage content automatically", "Expand collapsed content automatically when open a webpage", "expand_content", false)
}

internal fun ScreenActivity.customFiltersScreen() {
    val input = EditText(this).apply {
        setText(AdBlock.customFilters(this@customFiltersScreen))
        val limit = maxOf(text.length, AdBlock.MAX_CUSTOM)
        // A partial paste could drop the domain or type restriction at the
        // end of a filter. Reject the entire edit, keeping any selected text.
        filters = arrayOf(InputFilter { _, start, end, dest, from, to ->
            if (end - start <= limit - (dest.length - (to - from))) null
            else {
                Toast.makeText(context, "Filter limit reached. No text was added.", Toast.LENGTH_SHORT).show()
                dest.subSequence(from, to)
            }
        })
        hint = "One Adblock Plus filter per line"
        gravity = Gravity.TOP or Gravity.START
        typeface = Typeface.MONOSPACE
        textSize = 13.5f
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = null
    }
    customFilterInput = input
    list.addView(input, LinearLayout.LayoutParams(-1, dp(520)))
}

internal fun ScreenActivity.addSubscriptionDialog() {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
    val name = EditText(this).apply { hint = "Name" }
    val url = EditText(this).apply { hint = "https://example.com/filters.txt"; setSingleLine() }
    box.addView(name); box.addView(url)
    AlertDialog.Builder(this).setTitle("Add subscription").setView(box)
        .setPositiveButton("Add") { _, _ ->
            val u = url.text.toString().trim()
            if (siteUri(u, httpsOnly = true) != null) {
                Toast.makeText(this, "Adding subscription…", Toast.LENGTH_SHORT).show()
                AdBlock.addSubscription(this, name.text.toString().trim().ifEmpty { u }, u) { ok ->
                    if (isFinishing || isDestroyed) return@addSubscription
                    if (!ok) Toast.makeText(this, "Could not add or update this list", Toast.LENGTH_SHORT).show()
                    changed = true
                    renderScreen()
                }
                changed = true
                renderScreen()
            } else Toast.makeText(this, "Enter a valid HTTPS URL", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("Cancel", null).show()
}

internal fun ScreenActivity.updateSubscriptionsUi(only: String? = null) {
    Toast.makeText(this, "Updating filter lists…", Toast.LENGTH_SHORT).show()
    AdBlock.refresh(this, only) { ok, failed ->
        if (isFinishing || isDestroyed) return@refresh
        changed = true
        Toast.makeText(this, "Updated $ok lists" + if (failed > 0) ", $failed failed" else "", Toast.LENGTH_SHORT).show()
        renderScreen()
    }
}

internal fun ScreenActivity.subscriptionsScreen() {
    val intervals = arrayOf("Never", "1 day", "3 days", "7 days")
    val curInterval = store.prefString("adblock_update_interval", "Never")
    addRow("Update interval", curInterval) {
        AlertDialog.Builder(this).setTitle("Update interval")
            .setSingleChoiceItems(intervals, intervals.indexOf(curInterval).coerceAtLeast(0)) { d, i ->
                d.dismiss(); store.edit().putString("adblock_update_interval", intervals[i]).apply()
                changed = true; renderScreen()
            }.show()
    }
    header("Filter subscriptions")
    val subs = AdBlock.subscriptions(this)
    subs.forEach { s ->
        val valid = siteUri(s.url, true) != null
        val sub = if (valid) "${s.rules} filters, updated ${updatedLabel(s.updated)}" else "Edit to use HTTPS"
        addRow(s.name, sub, end = if (s.enabled) R.drawable.i_select_on else R.drawable.i_select_off) {
            if (!valid) { subscriptionMenu(s); return@addRow }
            AdBlock.setSubscriptionEnabled(this, s.url, !s.enabled) {
                if (isFinishing || isDestroyed) return@setSubscriptionEnabled
                changed = true
                renderScreen()
            }
            changed = true
            renderScreen()
        }
        val row = list.getChildAt(list.childCount - 1)
        row.setOnLongClickListener {
            subscriptionMenu(s)
            true
        }
    }
}

internal fun updatedLabel(updated: Long): String {
    if (updated <= 0) return "never"
    return DayLabels().label(updated)
}

internal fun ScreenActivity.subscriptionMenu(s: AdSubscription) {
    val menu = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(-1, 24)
        setPadding(dp(6), dp(10), dp(6), dp(10))
    }
    // Built before the rows, because each row dismisses it when tapped.
    val dialog = AlertDialog.Builder(this).setView(menu).create()
    fun item(iconRes: Int, text: String, red: Boolean = false, click: () -> Unit) =
        menu.addView(menuRow(dialog, iconRes, text, red, click))
    item(R.drawable.i_eye, "Preview") {
        onIo(work = { AdBlock.subscriptionPreview(applicationContext, s.url) }) { text ->
            val scroll = ScrollView(this).apply {
                addView(label(text, 11f).apply {
                    typeface = Typeface.MONOSPACE; setPadding(dp(18), dp(12), dp(18), dp(12))
                })
            }
            AlertDialog.Builder(this).setTitle(s.name).setView(scroll).setPositiveButton("OK", null).show()
        }
    }
    item(R.drawable.i_reload, "Update") { updateSubscriptionsUi(s.url) }
    item(R.drawable.i_pencil, "Edit") {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val name = EditText(this).apply { hint = "Name"; setText(s.name) }
        val url = EditText(this).apply { hint = "https://example.com/filters.txt"; setText(s.url); setSingleLine() }
        box.addView(name); box.addView(url)
        AlertDialog.Builder(this).setTitle("Edit subscription").setView(box)
            .setPositiveButton("Save") { _, _ ->
                if (AdBlock.renameSubscription(this, s.url, name.text.toString().trim(), url.text.toString().trim())) {
                    changed = true; renderScreen()
                } else Toast.makeText(this, "Enter a unique HTTPS URL", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancel", null).show()
    }
    item(R.drawable.i_link, "Copy link") { copyText(s.url, "Link copied") }
    item(R.drawable.i_trash, "Delete", red = true) {
        AdBlock.removeSubscription(this, s.url); changed = true; renderScreen()
    }
    dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
    dialog.show()
}

// ------------------------------------------------------------------ Site configuration

internal data class SiteSettingDef(
    val key: String, val label: String, val kind: String,
    val descOn: String, val descOff: String = descOn
)

// kind: "bool" (toggle), "tri" (Allow/Block/Ask first), "clipboard" (same
// choices, enforced in the page), "cookies" (toggle + third-party toggle)
internal val siteSettingDefs = listOf(
    SiteSettingDef("desktop", "Desktop site", "bool", ""),
    SiteSettingDef("images", "Images", "images", "Allow sites to load images"),
    SiteSettingDef("adblock", "Ad blocking", "bool", ""),
    SiteSettingDef("microphone", "Microphone", "toggleTri",
        "Ask first before allowing sites to use your microphone", "Disabled"),
    SiteSettingDef("camera", "Camera", "toggleTri",
        "Ask first before allowing sites to use your camera", "Disabled"),
    SiteSettingDef("clipboard", "Clipboard", "clipboard", "Allow sites to use your clipboard"),
    SiteSettingDef("openApp", "Open app", "tri", "Ask first before allowing sites to open your app"),
    SiteSettingDef("redirect", "Page redirection", "bool",
        "Allow page redirection to any URL", "Ask first before page redirection to cross-origin URL"),
    SiteSettingDef("location", "Location", "toggleTri",
        "Ask first before allowing sites to know your location", "Blocked"),
    SiteSettingDef("protectedMedia", "Protected media", "tri",
        "Ask first before allowing sites to play DRM-protected audio and video"),
    SiteSettingDef("js", "JavaScript", "bool", "Allow sites to run JavaScript"),
    SiteSettingDef("cookies", "Cookies", "cookies", "Allow sites to save and read cookie data"),
    SiteSettingDef("popups", "Pop-ups", "popups", "Allowed", "Ask first before allowing sites to show pop-ups"),
    SiteSettingDef("goBackNoReload", "Go back without reloading", "bool", "")
)

internal fun siteSettingValue(s: SiteSettings, key: String): String = when (key) {
    "desktop" -> if (s.desktop) "On" else "Off"
    "images" -> if (!s.images) "Blocked" else if (s.imagesWifiOnly) "Wi-Fi only" else "Allowed"
    "adblock" -> if (s.adblock) "On" else "Off"
    "microphone" -> s.microphone
    "camera" -> s.camera
    "clipboard" -> when (s.clipboard) { "Allow" -> "Allowed"; "Block" -> "Blocked"; else -> s.clipboard }
    "openApp" -> s.openApp
    "redirect" -> if (s.redirect) "Allowed" else "Ask first before cross-origin redirection"
    "location" -> if (s.location == "Block") "Blocked" else s.location
    "protectedMedia" -> s.protectedMedia
    "js" -> if (s.js) "Allowed" else "Blocked"
    "cookies" -> if (s.cookies) "Allowed" else "Blocked"
    "popups" -> if (s.popups == "Allow") "Allowed" else s.popups
    "goBackNoReload" -> if (s.goBackNoReload) "On" else "Off"
    else -> ""
}

internal fun siteSettingBool(s: SiteSettings, key: String): Boolean = when (key) {
    "desktop" -> s.desktop
    "images" -> s.images
    "adblock" -> s.adblock
    "redirect" -> s.redirect
    "js" -> s.js
    "cookies" -> s.cookies
    "popups" -> s.popups != "Block"
    "goBackNoReload" -> s.goBackNoReload
    else -> false
}

internal fun ScreenActivity.siteConfigScreen() {
    val s = SiteConfig.defaults(this)
    addRow("All sites") { open("All sites") }
    header("Content")
    addRow("Text size", "${s.textZoom}%") { open("Site setting: textZoom") }
    addRow("User-agent", s.userAgent) { open("Site setting: userAgent") }
    fun settingRow(key: String) {
        val def = siteSettingDefs.first { it.key == key }
        addRow(def.label, siteSettingValue(s, key)) { open("Site setting: $key") }
    }
    settingRow("desktop")
    settingRow("images")
    header("Basics")
    settingRow("adblock")
    header("Permissions")
    settingRow("microphone")
    settingRow("camera")
    settingRow("clipboard")
    settingRow("openApp")
    settingRow("redirect")
    settingRow("location")
    settingRow("protectedMedia")
    header("Advanced")
    settingRow("js")
    settingRow("cookies")
    settingRow("popups")
    settingRow("goBackNoReload")
    note("These are the defaults for every website. Open All sites to add a site, or a setting to add a site exception.")
}

internal fun ScreenActivity.allSitesScreen() {
    addRow("Add site", icon = R.drawable.i_plus) { addSiteDialog { host -> open("Site: $host") } }
    val hosts = SiteConfig.hosts(this)
    if (hosts.isEmpty()) {
        note("No sites added yet. Tap + to add a site and configure it separately.")
    }
    hosts.forEach { host ->
        val effective = SiteConfig.effective(this, host)
        val bits = ArrayList<String>()
        if (!effective.adblock) bits.add("Ad blocking off")
        if (!effective.js) bits.add("JavaScript off")
        if (!effective.images) bits.add("Images blocked")
        if (!effective.cookies) bits.add("Cookies blocked")
        if (effective.desktop) bits.add("Desktop site")
        addRow(host, bits.joinToString(", ").ifEmpty { "Custom configuration" }) { open("Site: $host") }
    }
}

/** "New" dialog for adding a site by host name, like www.example.com. */
internal fun ScreenActivity.addSiteDialog(onAdded: (String) -> Unit) {
    val input = EditText(this).apply {
        hint = "www.example.com"; setSingleLine(); textSize = 15f
        setPadding(dp(20), dp(12), dp(20), dp(12))
    }
    AlertDialog.Builder(this).setTitle("New").setView(input)
        .setPositiveButton("OK") { _, _ ->
            val host = normalizeSiteHost(input.text.toString())
            if (host == null) {
                Toast.makeText(this, "Invalid site", Toast.LENGTH_SHORT).show()
            } else {
                SiteConfig.ensureHost(this, host)
                changed = true
                onAdded(host)
            }
        }
        .setNegativeButton("Cancel", null).show()
}

internal fun normalizeSiteHost(raw: String): String? {
    val text = raw.trim().removePrefix("//")
    val uri = siteUri(if ("://" in text) text else "https://$text") ?: return null
    return uri.webHost?.let(::normalizeHost)?.takeIf { it.isNotEmpty() && !it.startsWith('-') }
}

internal fun ScreenActivity.siteSettingScreen(key: String) {
    if (key == "textZoom") { textSizeScreen(); return }
    if (key == "userAgent") { userAgentSettingScreen(); return }
    val def = siteSettingDefs.firstOrNull { it.key == key } ?: run { note("This screen is not available."); return }
    val s = SiteConfig.defaults(this)
    when (def.kind) {
        "bool", "cookies" -> {
            val on = siteSettingBool(s, key)
            addRow(def.label, if (on) def.descOn else def.descOff, end = if (on) R.drawable.i_select_on else R.drawable.i_select_off) {
                SiteConfig.set(this, null, key, !on); changed = true; renderScreen()
            }
            if (def.kind == "cookies") {
                val block3p = store.prefBool("site_cookies_3p", false)
                add("Block third-party cookies", enabled = on,
                    end = if (!on || block3p) R.drawable.i_select_on else R.drawable.i_select_off) {
                    store.edit().putBoolean("site_cookies_3p", !block3p).apply(); changed = true; renderScreen()
                }
                note("Sites with blocked cookies open in a separate tab and require WebView profile support. Blocking cookies globally applies to every site.")
            }
        }
        "toggleTri" -> {
            val value = siteSettingValue(s, key)
            val on = value != "Block" && value != "Blocked"
            addRow(def.label, if (on) def.descOn else def.descOff, end = if (on) R.drawable.i_select_on else R.drawable.i_select_off) {
                SiteConfig.set(this, null, key, if (on) "Block" else "Ask first"); changed = true; renderScreen()
            }
        }
        "popups" -> addRow(def.label, s.popups) { chooseSiteSettingValue(def, null) }
        else -> {
            // clipboard / open app / images: one row, tap to choose
            addRow(def.label, def.descOn) { chooseSiteSettingValue(def, null) }
        }
    }
    if (def.kind != "cookies" || s.cookies) {
        addRow("Add site exception", icon = R.drawable.i_plus) {
            addSiteDialog { host -> chooseSiteSettingValue(def, host) }
        }
        val exceptions = SiteConfig.hosts(this).filter { SiteConfig.overrideField(this, it, key) != null }
        exceptions.forEach { host ->
            addRow(host, siteSettingValue(SiteConfig.effective(this, host), key)) {
                chooseSiteSettingValue(def, host, allowRemove = true)
            }
        }
    }
}

internal fun ScreenActivity.textSizeScreen() {
    val s = SiteConfig.defaults(this)
    addRow("Text size", "${s.textZoom}%")
    val slider = SeekBar(this).apply {
        max = 150; progress = (s.textZoom - 50).coerceIn(0, 150)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) {
                    SiteConfig.set(this@textSizeScreen, null, "textZoom", value + 50)
                    changed = true
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) { renderScreen() }
        })
    }
    list.addView(slider, -1, -2)
    list.addView(label("Less is more.", 13f).apply {
        background = round(0xFFEFEFEF.toInt(), 12)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(6), dp(14), dp(10)) })
    addRow("Add site exception", icon = R.drawable.i_plus) {
        addSiteDialog { host -> chooseTextSize(host) }
    }
    SiteConfig.hosts(this).filter { SiteConfig.overrideField(this, it, "textZoom") != null }.forEach { host ->
        addRow(host, "${SiteConfig.effective(this, host).textZoom}%") { chooseTextSize(host, allowRemove = true) }
    }
}

internal fun ScreenActivity.chooseTextSize(host: String, allowRemove: Boolean = false) {
    val values = TEXT_SIZES
    val labels = values.map { "$it%" }.toTypedArray()
    val items = if (allowRemove) labels + "Remove exception" else labels
    val current = "${SiteConfig.effective(this, host).textZoom}%"
    AlertDialog.Builder(this).setTitle("Text size")
        .setSingleChoiceItems(items, labels.indexOf(current).coerceAtLeast(0)) { d, i ->
            d.dismiss()
            if (allowRemove && i == items.lastIndex) SiteConfig.removeField(this, host, "textZoom")
            else SiteConfig.set(this, host, "textZoom", values[i])
            changed = true; renderScreen()
        }.show()
}

internal fun ScreenActivity.userAgentSettingScreen() {
    val s = SiteConfig.defaults(this)
    addRow("User-agent", s.userAgent) { open("User-agent") }
    addRow("Add site exception", icon = R.drawable.i_plus) {
        addSiteDialog { host -> chooseUserAgent(host) }
    }
    SiteConfig.hosts(this).filter { SiteConfig.overrideField(this, it, "userAgent") != null }.forEach { host ->
        addRow(host, SiteConfig.effective(this, host).userAgent) { chooseUserAgent(host, allowRemove = true) }
    }
}

internal fun ScreenActivity.chooseUserAgent(host: String, allowRemove: Boolean = false) {
    val names = SiteConfig.allUserAgentNames(this).toTypedArray()
    val items = if (allowRemove) names + "Remove exception" else names
    val current = SiteConfig.effective(this, host).userAgent
    AlertDialog.Builder(this).setTitle("User-agent")
        .setSingleChoiceItems(items, names.indexOf(current).coerceAtLeast(0)) { d, i ->
            d.dismiss()
            if (allowRemove && i == items.lastIndex) SiteConfig.removeField(this, host, "userAgent")
            else SiteConfig.set(this, host, "userAgent", names[i])
            changed = true; renderScreen()
        }.show()
}

internal fun ScreenActivity.chooseSiteSettingValue(def: SiteSettingDef, host: String?, allowRemove: Boolean = false) {
    val current = siteSettingValue(SiteConfig.effective(this, host), def.key)
    val options: Array<String> = when (def.kind) {
        "images" -> arrayOf("Show images", "Block images", "Show images only via Wi-Fi")
        "bool", "cookies" -> when (def.key) {
            "desktop", "adblock", "goBackNoReload" -> arrayOf("On", "Off")
            "redirect" -> arrayOf("Allowed", "Ask first before cross-origin redirection")
            else -> arrayOf("Allowed", "Blocked")
        }
        else -> arrayOf("Allow", "Block", "Ask first")
    }
    val items = if (allowRemove) options + "Remove exception" else options
    val currentOption = when (def.kind) {
        "images" -> {
            val eff = SiteConfig.effective(this, host)
            if (!eff.images) "Block images" else if (eff.imagesWifiOnly) "Show images only via Wi-Fi" else "Show images"
        }
        "clipboard" -> SiteConfig.effective(this, host).clipboard
        "popups" -> SiteConfig.effective(this, host).popups
        else -> if (def.key == "location") SiteConfig.effective(this, host).location else current
    }
    AlertDialog.Builder(this).setTitle(def.label)
        .setSingleChoiceItems(items, options.indexOf(currentOption).coerceAtLeast(0)) { d, i ->
            d.dismiss()
            if (allowRemove && i == items.lastIndex && host != null) {
                SiteConfig.removeField(this, host, def.key)
                if (def.kind == "images") SiteConfig.removeField(this, host, "imagesWifiOnly")
            } else {
                val picked = options[i]
                if (def.kind == "images") {
                    SiteConfig.set(this, host, "images", picked != "Block images")
                    SiteConfig.set(this, host, "imagesWifiOnly", picked == "Show images only via Wi-Fi")
                } else {
                    val value: Any = when (def.kind) {
                        "bool", "cookies" -> picked == "On" || picked == "Allowed"
                        else -> picked
                    }
                    SiteConfig.set(this, host, def.key, value)
                }
            }
            changed = true; renderScreen()
        }.show()
}

internal fun ScreenActivity.siteEditorScreen(host: String?) {
    val s = SiteConfig.effective(this, host)
    val enabled = host == null || store.prefBool("site_enabled_$host", true)
    if (host != null) {
        addRow("Enable site configuration for $host", null,
            end = if (enabled) R.drawable.i_select_on else R.drawable.i_select_off) {
            store.edit().putBoolean("site_enabled_$host", !enabled).apply()
            changed = true; renderScreen()
        }
    }
    header("Content")
    val zoomLabels = TEXT_SIZES.map { "$it%" }.toTypedArray()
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
    chooseRow("Images", null,
        if (!s.images) "Block images" else if (s.imagesWifiOnly) "Show images only via Wi-Fi" else "Show images",
        arrayOf("Show images", "Block images", "Show images only via Wi-Fi")) {
        SiteConfig.set(this, host, "images", it != "Block images")
        SiteConfig.set(this, host, "imagesWifiOnly", it == "Show images only via Wi-Fi")
    }
    header("Basics")
    chooseRow("Ad blocking", null, if (s.adblock) "On" else "Off", arrayOf("On", "Off")) {
        SiteConfig.set(this, host, "adblock", it == "On")
    }
    header("Permissions")
    chooseRow("Microphone", null, s.microphone, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "microphone", it) }
    chooseRow("Camera", null, s.camera, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "camera", it) }
    chooseRow("Clipboard", null, s.clipboard, arrayOf("Allow", "Block", "Ask first")) { SiteConfig.set(this, host, "clipboard", it) }
    chooseRow("Open app", null, s.openApp, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "openApp", it) }
    chooseRow("Page redirection", null, if (s.redirect) "Allowed" else "Ask first", arrayOf("Allowed", "Ask first")) {
        SiteConfig.set(this, host, "redirect", it == "Allowed")
    }
    chooseRow("Location", null, s.location, arrayOf("Ask first", "Allow", "Block")) { SiteConfig.set(this, host, "location", it) }
    chooseRow("Protected media", "DRM-protected audio and video", s.protectedMedia, arrayOf("Ask first", "Allow", "Block")) {
        SiteConfig.set(this, host, "protectedMedia", it)
    }
    header("Advanced")
    chooseRow("JavaScript", null, if (s.js) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
        SiteConfig.set(this, host, "js", it == "Allowed")
    }
    if (host != null && !SiteConfig.defaults(this).cookies) {
        add(two("Cookies", "Blocked for all sites"), enabled = false)
    } else chooseRow("Cookies", null, if (s.cookies) "Allowed" else "Blocked", arrayOf("Allowed", "Blocked")) {
        SiteConfig.set(this, host, "cookies", it == "Allowed")
    }
    chooseRow("Pop-ups", null, s.popups, arrayOf("Allow", "Block", "Ask first")) {
        SiteConfig.set(this, host, "popups", it)
    }
    chooseRow("Go back without reloading", null, if (s.goBackNoReload) "On" else "Off", arrayOf("On", "Off")) {
        SiteConfig.set(this, host, "goBackNoReload", it == "On")
    }
    if (host != null && SiteConfig.hasOverride(this, host)) {
        addRow("Reset site settings", "Remove all overrides for $host") {
            SiteConfig.clear(this, host); changed = true; renderScreen()
        }
    }
    if (host != null && !enabled) {
        // Via: rows grey out while site configuration is disabled.
        for (i in 1 until list.childCount) {
            list.getChildAt(i).alpha = .45f
            list.getChildAt(i).isEnabled = false
        }
    }
}

