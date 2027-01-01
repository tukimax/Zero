package dev.zero.browser

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.Date

internal fun ScreenActivity.passwordManagerScreen() {
    if (SiteConfig.allowSsl(this)) {
        add(two("Offer to save passwords", "Saving and filling are paused while Ignore SSL certificate warnings is on."),
            enabled = false, end = R.drawable.i_select_off)
    } else toggleRow("Offer to save passwords", null, "save_passwords", true)
    addRow("Passwords") { open("Passwords") }
    val count = list.getChildAt(list.childCount - 1) as TextView
    onIo(BrowserIo.vault, work = { PasswordVault.load(applicationContext).size },
        failed = { count.text = two("Passwords", "Vault unavailable") }) { size ->
        count.text = two("Passwords", "$size saved")
    }
    addRow("Sites that never save passwords", "${PasswordVault.neverSave(this).size} sites") { open("Never save sites") }
    addRow("Import passwords", "Import passwords from a CSV file") {
        pickDocument(12, "*/*")
    }
    addRow("Export passwords", "After you're done using the passwords file, delete it to avoid data leakage") {
        AlertDialog.Builder(this).setTitle("Export passwords")
            .setMessage("Saved passwords will be exported as plain text in a CSV file. Keep the file safe and delete it after use. Continue?")
            .setPositiveButton("Continue") { _, _ ->
                pickDocument(13, "text/csv", "zero-passwords.csv")
            }.setNegativeButton("Cancel", null).show()
    }
}

internal fun ScreenActivity.passwordsScreen() {
    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    addRow("Add password", "Save a username and password for a site") { credentialDialog(null) }
    val generation = screenGeneration
    onIo(BrowserIo.vault, work = { PasswordVault.load(applicationContext) },
        failed = { if (generation == screenGeneration) note("Unable to read the password vault.") }) { creds ->
        if (generation == screenGeneration) showCredentials(creds)
    }
}

private fun ScreenActivity.writeCredential(action: () -> Boolean) {
    fun failure() = Toast.makeText(this, "Unable to update the password vault", Toast.LENGTH_SHORT).show()
    onIo(BrowserIo.vault, work = action, failed = { failure() }) { ok ->
        if (ok) { changed = true; renderScreen() } else failure()
    }
}

private fun <T> ScreenActivity.addInPages(items: List<T>, render: (T) -> Unit) {
    val generation = screenGeneration
    fun append(start: Int) {
        val end = minOf(items.size, start + 50)
        items.subList(start, end).forEach(render)
        if (end < items.size) addRow("Show more") {
            if (generation != screenGeneration) return@addRow
            list.removeViewAt(list.childCount - 1)
            append(end)
        }
    }
    append(0)
}

private fun ScreenActivity.showCredentials(creds: List<Credential>) {
    if (creds.isEmpty()) note("No passwords saved yet.")
    addInPages(creds) { c ->
        addRow("${c.site}\n${loginLabel(c.username)}", "••••••••") {
            credentialDialog(c)
        }
        list.getChildAt(list.childCount - 1).setOnLongClickListener {
            AlertDialog.Builder(this).setTitle("Delete password")
                .setMessage("Delete password for ${c.site} (${loginLabel(c.username)})?")
                .setPositiveButton("Delete") { _, _ -> writeCredential { PasswordVault.remove(applicationContext, c.id) } }
                .setNegativeButton("Cancel", null).show()
            true
        }
    }
}

internal fun ScreenActivity.credentialDialog(existing: Credential?) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
    val site = EditText(this).apply { hint = "Site (example.com)"; setText(existing?.site ?: "") }
    val user = EditText(this).apply { hint = "Username"; setText(existing?.username ?: "") }
    val pass = EditText(this).apply {
        hint = "Password"; setText(existing?.password ?: "")
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    val note = EditText(this).apply { hint = "Note (optional)"; setText(existing?.note ?: "") }
    box.addView(site); box.addView(user); box.addView(pass); box.addView(note)
    val builder = AlertDialog.Builder(this).setTitle(if (existing == null) "Add password" else "Edit password").setView(box)
        .setPositiveButton("Save") { _, _ ->
            val st = site.text.toString().trim()
            val u = user.text.toString().trim()
            val p = pass.text.toString()
            if (st.isNotEmpty() && p.isNotEmpty()) {
                val host = PasswordVault.normalizeSite(st)
                val notes = note.text.toString()
                writeCredential {
                    if (existing == null) PasswordVault.add(applicationContext, host, u, p, notes) >= 0
                    else PasswordVault.update(applicationContext, existing.copy(site = host, username = u, password = p, note = notes))
                }
            } else Toast.makeText(this, "Enter a site and password", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("Cancel", null)
    if (existing != null) {
        builder.setNeutralButton("Delete") { _, _ ->
            writeCredential { PasswordVault.remove(applicationContext, existing.id) }
        }
    }
    builder.create().apply {
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        show()
    }
}

internal fun ScreenActivity.neverSaveScreen() {
    addRow("Add site", "Example: example.com or *.example.com") {
        val input = EditText(this).apply { hint = "example.com" }
        AlertDialog.Builder(this).setTitle("Never save passwords for").setView(input)
            .setPositiveButton("Add") { _, _ ->
                val v = PasswordVault.normalizeSite(input.text.toString())
                if (v.isNotEmpty()) {
                    val l = PasswordVault.neverSave(this)
                    if (v !in l) l.add(v)
                    PasswordVault.setNeverSave(this, l); changed = true; renderScreen()
                } else Toast.makeText(this, "Invalid site", Toast.LENGTH_SHORT).show()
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

private fun ScreenActivity.editScripts(edit: (List<UserScript>) -> List<UserScript>) {
    onIo(BrowserIo.writes, work = { Scripts.change(applicationContext, edit) }, failed = {
        Toast.makeText(this, "Unable to save scripts. Check the 4 MB total limit.", Toast.LENGTH_SHORT).show()
        renderScreen()
    }) { changed = true; renderScreen() }
}

internal fun ScreenActivity.scriptsScreen() {
    addRow("Add script", "Create a user script with domain restrictions") { scriptEditor(null) }
    addRow("Update", "Update enabled scripts from their HTTPS sources") {
        AlertDialog.Builder(this).setTitle("Update scripts?")
            .setMessage("Updated code can read and change pages on matching sites. Continue only if you trust the sources.")
            .setPositiveButton("Update") { _, _ ->
                onIo(BrowserIo.network, work = { Scripts.updateFromSources(applicationContext) }, failed = {
                    Toast.makeText(this, "Unable to update scripts", Toast.LENGTH_SHORT).show()
                }) { (count, failed) ->
                    if (count > 0) changed = true
                    val message = if (count == 0 && failed == 0) "No script changes" else "Updated: $count • Failed: $failed"
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                    renderScreen()
                }
            }.setNegativeButton("Cancel", null).show()
    }
    val listScripts = Scripts.load(this)
    if (listScripts.isEmpty()) {
        note("No scripts yet. Tap \"Add script\" to add one. Scripts run before page load on matching domains.")
        return
    }
    listScripts.forEach { s ->
        val domains = s.domains.ifBlank { "*" }
        addRow(s.name, "Domains: $domains • ${if (s.enabled) "Enabled" else "Disabled"}", end = if (s.enabled) R.drawable.i_select_on else R.drawable.i_select_off) {
            editScripts { scripts -> scripts.map { if (it.id == s.id) it.copy(enabled = !it.enabled) else it } }
        }
        list.getChildAt(list.childCount - 1).setOnLongClickListener {
            AlertDialog.Builder(this).setTitle(s.name)
                .setItems(arrayOf("Edit", "Delete")) { _, which ->
                    if (which == 0) scriptEditor(s) else {
                        editScripts { scripts -> scripts.filterNot { it.id == s.id } }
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
    AlertDialog.Builder(this).setTitle(if (existing == null) "Add script" else "Edit script")
        .setMessage("Only use trusted code. Scripts can read page data, including passwords.")
        .setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton("Save") { _, _ ->
            val n = name.text.toString().trim().ifEmpty { "Script" }
            val c = code.text.toString()
            val u = url.text.toString().trim()
            val sites = domains.text.toString().trim().ifEmpty { "*" }
            if (c.isBlank() && u.isBlank()) {
                Toast.makeText(this, "Enter JavaScript code or a source URL", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            if ((u.isNotEmpty() && siteUri(u, true) == null) || !Scripts.validDomains(sites)) {
                Toast.makeText(this, "Check the domains and HTTPS source URL", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            if (n.length > 256 || c.toByteArray().size > 2 * 1024 * 1024) {
                Toast.makeText(this, "Name or script too long (2 MB per script)", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            val item = UserScript(existing?.id ?: System.currentTimeMillis(), n, sites, c, existing?.enabled ?: true, u)
            editScripts { list ->
                if (existing == null) list + item
                else {
                    check(existing in list)
                    list.map { if (it.id == item.id) item else it }
                }
            }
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
    addInPages(items) { s ->
        addRow(s.url.substringAfterLast('/').ifEmpty { s.url }.take(80), "Tap to open • ${s.mime.ifEmpty { "media" }}\n${s.url.take(512)}") {
            finishWithResult(Intent().putExtra("open_url", s.url).putExtra("new", true))
        }
    }
}

internal fun ScreenActivity.networkLogScreen() {
    list.addView(label(
        "Long-press a request to add an Adblock Plus rule.\n" +
            "Edit rules in Settings > Ad blocking > Custom filters. Allow rules take priority.",
        13f
    ).apply {
        gravity = Gravity.CENTER; setTextColor(0xFF555555.toInt())
        setPadding(dp(18), dp(14), dp(18), dp(14))
    }, -1, -2)
    val filters = arrayOf("All", "JS", "CSS", "Image", "Blocked", "Other")
    list.addView(label(netLogFilter, 14f).apply {
        setPadding(dp(10), 0, dp(10), 0); gravity = Gravity.CENTER_VERTICAL
        background = round(-1, 4, true, 0xFFF2A93B.toInt())
        setOnClickListener {
            AlertDialog.Builder(this@networkLogScreen)
                .setSingleChoiceItems(filters, filters.indexOf(netLogFilter).coerceAtLeast(0)) { d, i ->
                    d.dismiss(); netLogFilter = filters[i]; renderScreen()
                }.show()
        }
    }, LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(dp(8), dp(2), dp(8), dp(8)) })

    // Use the same type as the filter engine even when a URL extension and
    // Sec-Fetch-Dest disagree (e.g. an XHR fetching a .js file).
    fun typeBadge(e: NetEntry): String = when (e.type) {
        ReqType.SCRIPT -> "js"
        ReqType.STYLESHEET -> "css"
        ReqType.SUBDOCUMENT -> "frame"
        ReqType.DOCUMENT -> ""
        ReqType.IMAGE, ReqType.FONT, ReqType.MEDIA, ReqType.XHR -> {
            val ext = Uri.parse(e.url).path.orEmpty().substringAfterLast('.', "").lowercase()
            if (AdBlock.extensionType(ext) == e.type) ext else if (e.type == ReqType.IMAGE) "img" else e.type.name.lowercase()
        }
        else -> e.type.name.lowercase()
    }
    fun matches(e: NetEntry): Boolean {
        if (netLogSearch.isNotEmpty() && !e.url.contains(netLogSearch, true)) return false
        return when (netLogFilter) {
            "JS" -> e.type == ReqType.SCRIPT
            "CSS" -> e.type == ReqType.STYLESHEET
            "Image" -> e.type == ReqType.IMAGE
            "Blocked" -> e.blocked
            "Other" -> e.type != ReqType.SCRIPT && e.type != ReqType.STYLESHEET && e.type != ReqType.IMAGE
            else -> true
        }
    }
    val items = NetLog.all().filter { matches(it) }
    if (items.isEmpty()) {
        note("No network requests recorded yet.")
        return
    }
    val df = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
    fun badge(text: String, color: Int): View = label(text, 10.5f).apply {
        setTextColor(-1); gravity = Gravity.CENTER
        background = round(color, 3)
        setPadding(dp(5), dp(1), dp(5), dp(1))
    }
    addInPages(items) { e ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(label(df.format(Date(e.time)), 12.5f).apply {
            setPadding(0, 0, dp(6), 0); setTextColor(0xFF333333.toInt())
        })
        top.addView(badge(if (e.blocked) "blocked" else "load", if (e.blocked) 0xFFB03A2E.toInt() else 0xFFD98880.toInt()))
        val tb = typeBadge(e)
        if (tb.isNotEmpty()) {
            top.addView(View(this), LinearLayout.LayoutParams(dp(5), 1))
            top.addView(badge(tb, 0xFF5B8DEF.toInt()))
        }
        row.addView(top, -1, -2)
        row.addView(label(e.url.take(512), 13f).apply {
            setPadding(0, dp(2), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }, -1, -2)
        row.setOnClickListener {
            if (siteUri(e.url) != null) finishWithResult(Intent().putExtra("open_url", e.url))
            else netLogMenu(e)
        }
        row.setOnLongClickListener {
            netLogMenu(e)
            true
        }
        list.addView(row, -1, -2)
    }
}

/** Recheck the captured request without sending it again. A page exception or a
 * subscription can still allow a request after a custom block has been saved. */
private fun ScreenActivity.checkRequest(e: NetEntry, host: String, ready: (Boolean) -> Unit) {
    val app = applicationContext
    onIo(work = {
        e.pageHost.isNotEmpty() && SiteConfig.effective(app, e.pageHost).adblock &&
            AdBlock.isBlocked(e.url, host, e.pageUrl, e.pageHost, e.type, cache = false, popup = e.popup)
    }, failed = { Toast.makeText(this, "Unable to check filters", Toast.LENGTH_SHORT).show() }, ready = ready)
}

private fun ScreenActivity.netLogMenu(e: NetEntry) {
    val address = siteUri(e.url)
    val uri = address ?: if (e.url.startsWith("ws://") || e.url.startsWith("wss://"))
        siteUri("https://" + e.url.substringAfter("://")) else null
    val host = normalizeHost(uri?.webHost.orEmpty())
    val generation = screenGeneration
    fun show(blocked: Boolean) {
        if (generation == screenGeneration && hasWindowFocus()) showRequestMenu(e, host, address != null, blocked)
    }
    if (host.isEmpty()) show(e.blocked)
    else AdBlock.afterRebuild {
        if (!isFinishing && !isDestroyed && generation == screenGeneration) checkRequest(e, host, ::show)
    }
}

private fun ScreenActivity.showRequestMenu(e: NetEntry, host: String, canOpen: Boolean, blocked: Boolean) {
    fun saveRule(rule: String, block: Boolean, opposite: String? = null) {
        val saved = AdBlock.appendCustomRule(this, rule, opposite) {
            if (isFinishing || isDestroyed) return@appendCustomRule
            checkRequest(e, host) { nowBlocked ->
                val message = when {
                    nowBlocked == block -> if (block) "Block rule saved" else "Allow rule saved"
                    !SiteConfig.effective(this, e.pageHost).adblock -> "Rule saved. Ad blocking is off for this site."
                    block -> "Rule saved. This request is still allowed. Check filter exceptions."
                    else -> "Rule saved. This request is still blocked."
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
        if (saved) changed = true
        else Toast.makeText(this, "Unable to add filter. Check its format and size.", Toast.LENGTH_SHORT).show()
    }
    val menu = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(-1, 24)
        setPadding(dp(6), dp(10), dp(6), dp(10))
    }
    // Built before the rows, because each row dismisses it when tapped.
    val dialog = AlertDialog.Builder(this).setView(menu).create()
    fun item(iconRes: Int, text: String, red: Boolean = false, click: () -> Unit) =
        menu.addView(menuRow(dialog, iconRes, text, red, click))
    if (canOpen) item(R.drawable.i_layers, "Open in background") {
        finishWithResult(Intent().putExtra("open_url", e.url).putExtra("background", true))
    }
    if (canOpen) item(R.drawable.i_plus, "Open in new tab") {
        finishWithResult(Intent().putExtra("open_url", e.url).putExtra("new", true))
    }
    if (host.isNotEmpty()) item(R.drawable.i_shield, if (blocked) "Allow domain" else "Block domain") {
        val domain = "||$host^"
        if (blocked) saveRule("@@$domain", false, domain) else saveRule(domain, true, "@@$domain")
    }
    if (host.isNotEmpty()) item(R.drawable.i_block, "Block link") {
        val url = e.url.substringBefore('#')
        val options = if (e.type == ReqType.DOCUMENT) "document,match-case" else "match-case"
        if (url.length > 2046 || url.any { it == '*' || it == '^' || it == '|' }) {
            Toast.makeText(this, "Could not add an exact link filter", Toast.LENGTH_SHORT).show()
        } else saveRule("|$url|\$$options", true)
    }
    if (canOpen) item(R.drawable.i_download, "Download") {
        AlertDialog.Builder(this).setTitle("Download file?").setMessage(e.url)
            .setPositiveButton("Download") { _, _ ->
                onIo(BrowserIo.writes, work = { Downloads.enqueue(applicationContext, e.url) },
                    failed = { Toast.makeText(this, "Unable to start download", Toast.LENGTH_SHORT).show() }) {
                    Toast.makeText(this, "Download started", Toast.LENGTH_SHORT).show()
                }
            }.setNegativeButton("Cancel", null).show()
    }
    item(R.drawable.i_trash, "Clear", red = true) {
        NetLog.clear(); renderScreen()
    }
    item(R.drawable.i_link, "Copy link") { copyText(e.url, "URL copied", sensitive = true) }
    item(R.drawable.i_share, "Share") { shareText(e.url) }
    item(R.drawable.i_sliders, "Customize menu") { open("Customize context menu") }
    dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
    dialog.show()
}
