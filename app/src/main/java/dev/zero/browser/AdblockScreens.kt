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

internal fun ScreenActivity.adblockScreen() {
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

internal fun ScreenActivity.customFiltersScreen() {
    note("One filter per line. Supports Adblock Plus / uBlock Origin compatible network rules, cosmetic filters (domain##selector), exceptions (@@) and common scriptlets. Rules marked with \"Mark as ad\" are saved here.")
    val activity = this
    val input = EditText(this).apply {
        setText(AdBlock.customFilters(activity))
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

internal fun ScreenActivity.addSubscriptionDialog() {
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

internal fun ScreenActivity.updateSubscriptionsUi() {
    Toast.makeText(this, "Updating filter lists…", Toast.LENGTH_SHORT).show()
    AdBlock.updateAll(this) { ok, failed ->
        changed = true
        Toast.makeText(this, "Updated $ok lists" + if (failed > 0) ", $failed failed" else "", Toast.LENGTH_SHORT).show()
        renderScreen()
    }
}

internal fun ScreenActivity.subscriptionsScreen() {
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

internal fun ScreenActivity.siteConfigScreen() {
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

internal fun ScreenActivity.siteEditorScreen(host: String?) {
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

