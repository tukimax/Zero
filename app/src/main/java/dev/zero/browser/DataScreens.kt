package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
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

internal fun ScreenActivity.passwordManagerScreen() {
    toggleRow("Offer to save passwords", null, "save_passwords", true)
    addRow("Passwords", "${PasswordVault.load(this).size} saved") { open("Passwords") }
    addRow("Sites that never save passwords", "${PasswordVault.neverSave(this).size} sites") { open("Never save sites") }
    addRow("Import passwords", "Import passwords from a CSV file") {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
    }
    addRow("Export passwords", "After you're done using the passwords file, delete it to avoid data leakage") {
        AlertDialog.Builder(this).setTitle("Export passwords")
            .setMessage("Saved passwords will be exported as plain text in a CSV file. Keep the file safe and delete it after use. Continue?")
            .setPositiveButton("Continue") { _, _ ->
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/csv").putExtra(Intent.EXTRA_TITLE, "zero-passwords.csv"), 13)
            }.setNegativeButton("Cancel", null).show()
    }
}

internal fun ScreenActivity.passwordsScreen() {
    addRow("Add password", "Save a username and password for a site") { credentialDialog(null) }
    val creds = PasswordVault.load(this)
    if (creds.isEmpty()) note("No passwords saved yet.")
    creds.forEach { c ->
        addRow("${c.site}\n${c.username}", "••••••••") {
            credentialDialog(c)
        }
        list.getChildAt(list.childCount - 1).setOnLongClickListener {
            AlertDialog.Builder(this).setTitle("Delete password")
                .setMessage("Delete password for ${c.site} (${c.username})?")
                .setPositiveButton("Delete") { _, _ -> PasswordVault.remove(this, c.id); changed = true; renderScreen() }
                .setNegativeButton("Cancel", null).show()
            true
        }
    }
}

internal fun ScreenActivity.credentialDialog(existing: Credential?) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
    val site = EditText(this).apply { hint = "Site (example.com)"; setText(existing?.site ?: "") }
    val user = EditText(this).apply { hint = "Username"; setText(existing?.username ?: "") }
    val pass = EditText(this).apply { hint = "Password"; setText(existing?.password ?: "") }
    val note = EditText(this).apply { hint = "Note (optional)"; setText(existing?.note ?: "") }
    box.addView(site); box.addView(user); box.addView(pass); box.addView(note)
    val builder = AlertDialog.Builder(this).setTitle(if (existing == null) "Add password" else "Edit password").setView(box)
        .setPositiveButton("Save") { _, _ ->
            val st = site.text.toString().trim()
            val u = user.text.toString().trim()
            val p = pass.text.toString()
            if (st.isNotEmpty() && p.isNotEmpty()) {
                val host = try { Uri.parse(st).host ?: st } catch (_: Exception) { st }
                if (existing == null) PasswordVault.add(this, host, u, p, note.text.toString())
                else PasswordVault.update(this, existing.copy(site = host, username = u, password = p, note = note.text.toString()))
                changed = true; renderScreen()
            }
        }.setNegativeButton("Cancel", null)
    if (existing != null) {
        builder.setNeutralButton("Delete") { _, _ ->
            PasswordVault.remove(this, existing.id); changed = true; renderScreen()
        }
    }
    builder.show()
}

internal fun ScreenActivity.neverSaveScreen() {
    addRow("Add site", "Example: example.com or *.example.com") {
        val input = EditText(this).apply { hint = "example.com" }
        AlertDialog.Builder(this).setTitle("Never save passwords for").setView(input)
            .setPositiveButton("Add") { _, _ ->
                val v = input.text.toString().trim()
                if (v.isNotEmpty()) {
                    val l = PasswordVault.neverSave(this)
                    if (v !in l) l.add(v)
                    PasswordVault.setNeverSave(this, l); changed = true; renderScreen()
                }
            }.setNegativeButton("Cancel", null).show()
    }
    val sites = PasswordVault.neverSave(this)
    if (sites.isEmpty()) note("No sites in the list.")
    sites.forEach { s ->
        addRow(s) {
            AlertDialog.Builder(this).setTitle("Remove site").setMessage("Remove $s from the never-save list?")
                .setPositiveButton("Remove") { _, _ ->
                    val l = PasswordVault.neverSave(this); l.remove(s); PasswordVault.setNeverSave(this, l); changed = true; renderScreen()
                }.setNegativeButton("Cancel", null).show()
        }
    }
}

internal fun ScreenActivity.scriptsScreen() {
    addRow("Add script", "Create a user script with domain restrictions") { scriptEditor(null) }
    addRow("Update", "Reload scripts and update those with a source URL") {
        Scripts.updateFromSources(this) { changedCount ->
            changed = true
            Toast.makeText(this, if (changedCount > 0) "Updated $changedCount scripts" else "Scripts are up to date", Toast.LENGTH_SHORT).show()
            renderScreen()
        }
    }
    val listScripts = Scripts.load(this)
    if (listScripts.isEmpty()) {
        note("No scripts yet. Tap \"Add script\" to add one. Scripts run before page load on matching domains.")
        return
    }
    listScripts.forEach { s ->
        val domains = s.domains.ifBlank { "*" }
        addRow(s.name, "Domains: $domains • ${if (s.enabled) "Enabled" else "Disabled"}", end = if (s.enabled) R.drawable.i_on else R.drawable.i_off) {
            val l = Scripts.load(this).map { if (it.id == s.id) it.copy(enabled = !it.enabled) else it }
            Scripts.save(this, l); changed = true; renderScreen()
        }
        list.getChildAt(list.childCount - 1).setOnLongClickListener {
            AlertDialog.Builder(this).setTitle(s.name)
                .setItems(arrayOf("Edit", "Delete")) { _, which ->
                    if (which == 0) scriptEditor(s) else {
                        Scripts.save(this, Scripts.load(this).filterNot { it.id == s.id }); changed = true; renderScreen()
                    }
                }.show()
            true
        }
    }
    note("Tap a script to enable or disable it. Long-press to edit or delete it.")
}

internal fun ScreenActivity.scriptEditor(existing: UserScript?) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
    val name = EditText(this).apply { hint = "Name"; setText(existing?.name ?: "") }
    val domains = EditText(this).apply {
        hint = "Domains (* or example.com, *.example.org)"
        setText(existing?.domains ?: "*")
    }
    val url = EditText(this).apply { hint = "Source URL (optional, for Update)"; setText(existing?.url ?: "") }
    val code = EditText(this).apply {
        hint = "JavaScript code"; setText(existing?.code ?: "")
        gravity = Gravity.TOP or Gravity.START; typeface = Typeface.MONOSPACE; minLines = 5
    }
    box.addView(name); box.addView(domains); box.addView(url); box.addView(code)
    AlertDialog.Builder(this).setTitle(if (existing == null) "Add script" else "Edit script").setView(box)
        .setPositiveButton("Save") { _, _ ->
            val n = name.text.toString().trim().ifEmpty { "Script" }
            val c = code.text.toString()
            val u = url.text.toString().trim()
            if (c.isBlank() && u.isBlank()) {
                Toast.makeText(this, "Enter JavaScript code or a source URL", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            val item = UserScript(
                existing?.id ?: System.currentTimeMillis(), n,
                domains.text.toString().trim().ifEmpty { "*" }, c, existing?.enabled ?: true, u
            )
            val list = Scripts.load(this).toMutableList()
            val idx = list.indexOfFirst { it.id == item.id }
            if (idx >= 0) list[idx] = item else list.add(item)
            Scripts.save(this, list); changed = true; renderScreen()
        }.setNegativeButton("Cancel", null).show()
}

internal fun ScreenActivity.snifferScreen() {
    addRow("Clear list", "${Sniffer.list().size} resources") {
        Sniffer.clear(); renderScreen()
    }
    val items = Sniffer.list()
    if (items.isEmpty()) {
        note("No media resources found yet. Play a video or audio page, then open this screen again.")
        return
    }
    items.forEach { s ->
        addRow(s.url.substringAfterLast('/').ifEmpty { s.url }.take(80), "Tap to open • ${s.mime.ifEmpty { "media" }}\n${s.url}") {
            setResult(Activity.RESULT_OK, Intent().putExtra("open_url", s.url).putExtra("new_tab", true))
            finish()
        }
    }
}

internal fun ScreenActivity.networkLogScreen() {
    addRow("Clear log", "${NetLog.all().size} requests recorded") {
        NetLog.clear(); renderScreen()
    }
    val items = NetLog.all()
    if (items.isEmpty()) {
        note("No network requests recorded yet.")
        return
    }
    val df = DateFormat.getTimeInstance(DateFormat.MEDIUM)
    items.forEach { e ->
        val tag = if (e.blocked) "BLOCKED" else e.type.uppercase()
        addRow(e.url, "${df.format(Date(e.time))} • ${e.method} • $tag") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("url", e.url))
            Toast.makeText(this, "URL copied", Toast.LENGTH_SHORT).show()
        }
        val row = list.getChildAt(list.childCount - 1)
        (row as? TextView)?.apply { textSize = 13f; maxLines = 4; ellipsize = TextUtils.TruncateAt.END }
    }
}

