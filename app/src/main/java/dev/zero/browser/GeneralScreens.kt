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

internal fun ScreenActivity.generalScreen() {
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

internal fun ScreenActivity.exitSummary(): String {
    val m = (store.getString("exit", "0000") ?: "0000").padEnd(5, '0')
    val names = ArrayList<String>()
    if (m[0] == '1') names.add("Cache")
    if (m[1] == '1') names.add("History")
    if (m[2] == '1') names.add("Web storage")
    if (m[3] == '1') names.add("Cookies")
    if (m[4] == '1') names.add("Form data")
    return if (names.isEmpty()) "Off" else names.joinToString(", ")
}

internal fun ScreenActivity.homepageDialog() {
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

internal fun ScreenActivity.exportDataDialog() {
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
            Toast.makeText(this, "Done", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("Cancel", null).show()
}

internal fun ScreenActivity.userAgentScreen() {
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

internal fun ScreenActivity.addUserAgentDialog() {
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

internal fun ScreenActivity.searchSettingsScreen() {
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

internal fun ScreenActivity.privacyScreen() {
    toggleRow("Do not track", null, "dnt", true) { changed = true }
    toggleRow("Disable WebRTC", null, "webrtc_off", false)
    toggleRow("Do not sell or share data", "Request the website not to sell or share my data to protect privacy (experimental)", "gpc", false)
}

internal fun ScreenActivity.advancedScreen() {
    toggleRow("Enable force zoom", null, "forcezoom", false)
    toggleRow("Show sniffer button automatically", null, "sniffer_btn", false)
    toggleRow("Enable webpage debugging", null, "webdebug", false) { on ->
        try { WebView.setWebContentsDebuggingEnabled(on) } catch (err: Exception) { ZLog.w("ScreenActivity", "Error in advancedScreen", err) }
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

internal fun ScreenActivity.nightScreen() {
    toggleRow("Night filter for web contents", null, "night_filter", false)
    toggleRow("Force dark for web contents", "When enabled, webpages will be forced to darken, which may cause some pages to behave abnormally.", "force_dark", false)
}

