package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File
import java.text.DateFormat

class LibraryActivity : Activity() {
    private val db by lazy { Db(this) }
    private var type = "b"
    private val background = arrayListOf<String>()
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private lateinit var footer: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var folderBar: LinearLayout
    private var selected: MutableSet<Long>? = null
    private var folderFilter: String? = null
    private val prefs by lazy { zeroPrefs }
    private val tabs = mutableMapOf<String, TextView>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        type = intent.getStringExtra("tab") ?: "b"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(-1) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(R.drawable.i_back) { finish() }, dp(52), dp(56))
        tabRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("b" to "Bookmarks", "h" to "History", "s" to "Saved pages").forEach { (key, name) ->
            tabs[key] = label(name, 16f).apply {
                gravity = Gravity.CENTER
                setOnClickListener { type = key; selected = null; folderFilter = null; refresh() }
            }
            tabRow.addView(tabs[key], -2, dp(56))
            (tabs[key]!!.layoutParams as LinearLayout.LayoutParams).setMargins(dp(10), 0, dp(10), 0)
        }
        head.addView(tabRow)
        root.addView(head)
        search = EditText(this).apply {
            hint = "Search"; setSingleLine(); background = null
            setPadding(dp(20), 0, dp(20), 0)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) = refresh()
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            })
        }
        search.background = round(0xFFEFEFEF.toInt(), 28)
        root.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) })
        folderBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val folderScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(folderBar)
        }
        root.addView(folderScroll, -1, dp(44))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(20)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        footer = LinearLayout(this)
        root.addView(footer, -1, dp(52))
        setContentView(root)
        refresh()
    }

    private fun allFolders(): List<String> {
        val stored = (prefs.getString("folders", "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        return (db.folders() + stored).filter { it.isNotBlank() }.distinct().sortedBy { it.lowercase() }
    }

    private fun renderFolderBar() {
        folderBar.removeAllViews()
        if (type != "b") return
        val folders = allFolders()
        if (folders.isEmpty()) return
        val names = listOf<String?>(null) + folders
        names.forEach { f ->
            val active = folderFilter == f
            val chip = label(f ?: "All", 13f).apply {
                gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0)
                setTextColor(if (active) ACCENT else 0xFF555555.toInt())
                background = round(if (active) 0xFFE8EEFF.toInt() else 0xFFF2F2F2.toInt(), 17)
                setOnClickListener { folderFilter = f; refresh() }
            }
            folderBar.addView(chip, -2, dp(34))
            (chip.layoutParams as LinearLayout.LayoutParams).setMargins(dp(6), 0, 0, 0)
        }
    }

    private fun refresh() {
        tabs.forEach { (key, v) -> v.setTextColor(if (key == type) ACCENT else 0xFF999999.toInt()) }
        renderFolderBar()
        list.removeAllViews()
        val entries = db.list(
            type, search.text.toString(),
            byName = type == "b" && prefs.getBoolean("byName", false),
            folder = if (type == "b") folderFilter else null
        )
        drawFooter(entries)
        if (entries.isEmpty()) {
            list.addView(label("Nothing here yet", 18f).apply {
                gravity = Gravity.CENTER; setTextColor(0xFF999999.toInt())
            }, -1, dp(200))
            return
        }
        var day = ""
        entries.forEach { e ->
            val group = if (type == "h") DateFormat.getDateInstance().format(e.time)
            else if (type == "s") DateFormat.getDateInstance().format(e.time)
            else e.folder.ifEmpty { "Bookmarks" }
            if (group != day) {
                day = group
                list.addView(label(group, 13f).apply { setTextColor(ACCENT) }, -1, dp(36))
            }
            val mark = selected?.let { if (e.id in it) "●  " else "○  " } ?: ""
            val title = when (type) {
                "h" -> "${e.title}\n${e.url}"
                "s" -> "${e.title}\n${e.url}"
                else -> e.title
            }
            val icon = when (type) {
                "h" -> R.drawable.i_clock
                "s" -> R.drawable.i_page
                else -> R.drawable.i_star
            }
            val row = label(mark + title, 15f).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawablePadding = dp(14)
                setOnClickListener {
                    val s = selected
                    if (s == null) {
                        if (type == "s") open("zero-saved://${e.id}", false) else open(e.url, false)
                    } else {
                        if (!s.remove(e.id)) s.add(e.id); refresh()
                    }
                }
                setOnLongClickListener { if (selected == null) { menu(this, e); true } else {
                    val s = selected!!
                    if (!s.remove(e.id)) s.add(e.id); refresh(); true
                } }
            }
            list.addView(row, -1, dp(64))
        }
    }

    private fun drawFooter(entries: List<Entry>) {
        footer.removeAllViews()
        fun button(name: String, click: () -> Unit) =
            footer.addView(label(name, 15f).apply {
                gravity = Gravity.CENTER; setTextColor(ACCENT); setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        val s = selected
        if (s != null) {
            button("Select all") { s.addAll(entries.map { it.id }); refresh() }
            button("Delete") {
                if (s.isNotEmpty()) confirm("Delete ${s.size} item" + (if (s.size > 1) "s" else "") + "?") {
                    s.forEach { id -> deleteEntry(id) }
                    selected = null
                }
            }
            button("Done") { selected = null; refresh() }
            return
        }
        if (type == "h") button("Delete all") { confirm("Delete all history?") { db.clear("h") } }
        if (type == "b") button("More") { more() }
        if (type != "s") button("Edit") { selected = mutableSetOf(); refresh() }
        else button("Edit") { selected = mutableSetOf(); refresh() }
    }

    private fun deleteEntry(id: Long) {
        val found = db.list(type, "", limit = 100000).firstOrNull { it.id == id }
        if (type == "s" && found != null && found.extra.isNotEmpty()) {
            try { File(File(filesDir, "saved"), found.extra).delete() } catch (_: Exception) { }
        }
        db.delete(id)
    }

    private fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK") { _, _ -> yes(); refresh() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun more() {
        val items = arrayOf("Add bookmark", "New folder", "Sort by date / name", "Import bookmarks", "Export bookmarks")
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> editor(null)
                1 -> {
                    val input = EditText(this).apply { hint = "Folder name" }
                    AlertDialog.Builder(this).setTitle("New folder").setView(input)
                        .setPositiveButton("OK") { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) {
                                val list = (prefs.getString("folders", "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                                if (name !in list) list.add(name)
                                prefs.edit().putString("folders", list.joinToString("\n")).apply()
                                refresh()
                            }
                        }.setNegativeButton("Cancel", null).show()
                }
                2 -> {
                    val cur = prefs.getBoolean("byName", false)
                    AlertDialog.Builder(this).setTitle("Sort bookmarks by")
                        .setSingleChoiceItems(arrayOf("Date added", "Name"), if (cur) 1 else 0) { d, which ->
                            d.dismiss(); prefs.edit().putBoolean("byName", which == 1).apply(); refresh()
                        }.show()
                }
                3 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/html"), 11)
                4 -> startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/html")
                    .putExtra(Intent.EXTRA_TITLE, "zero-bookmarks.html"), 10)
            }
        }.show()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        try {
            if (code == 10) {
                contentResolver.openOutputStream(uri)!!.bufferedWriter(Charsets.UTF_8).use { it.write(BookmarkHtml.export(this)) }
                Toast.makeText(this, "Bookmarks exported", Toast.LENGTH_SHORT).show()
            } else if (code == 11) {
                val text = contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val n = BookmarkHtml.import(this, text)
                Toast.makeText(this, "Imported $n bookmarks", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) { Toast.makeText(this, "Unable to read or write file", Toast.LENGTH_SHORT).show() }
        refresh()
    }

    private fun send(i: Intent) = setResult(RESULT_OK, i.putStringArrayListExtra("bg", background))
    private fun open(url: String, newTab: Boolean) {
        send(Intent().putExtra("url", url).putExtra("new", newTab)); finish()
    }

    private fun menu(anchor: TextView, e: Entry) {
        val names = mutableListOf("Open in background", "Open in new tab", "Delete", "Copy link", "Share")
        if (type == "b") names.addAll(2, listOf("Edit", if (e.fav) "Remove from homepage" else "Add to homepage"))
        val popup = PopupMenu(this, anchor, Gravity.END)
        names.forEach { popup.menu.add(it) }
        popup.setOnMenuItemClickListener {
            when (it.title.toString()) {
                "Open in background" -> { background.add(e.url); send(Intent()) }
                "Open in new tab" -> open(e.url, true)
                "Edit" -> editor(e)
                "Add to homepage" -> { db.favorite(e.id, true); Toast.makeText(this, "Added to homepage", Toast.LENGTH_SHORT).show(); refresh() }
                "Remove from homepage" -> { db.favorite(e.id, false); Toast.makeText(this, "Removed from homepage", Toast.LENGTH_SHORT).show(); refresh() }
                "Delete" -> { confirm("Delete this item?") { deleteEntry(e.id) } }
                "Copy link" -> {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", e.url))
                    Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
                }
                "Share" -> startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.url), "Share"))
            }
            true
        }
        popup.show()
    }

    private fun editor(e: Entry?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val title = EditText(this).apply { hint = "Title"; setText(e?.title ?: "") }
        val url = EditText(this).apply { hint = "URL"; setText(e?.url ?: "https://") }
        val folder = EditText(this).apply { hint = "Folder (optional)"; setText(e?.folder ?: "") }
        box.addView(title); box.addView(url); box.addView(folder)
        val folders = allFolders()
        if (folders.isNotEmpty()) {
            box.addView(label("Folders: " + folders.joinToString(", "), 12f).apply { setTextColor(MUTED) }, -1, -2)
        }
        AlertDialog.Builder(this).setTitle("Bookmark").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val u = url.text.toString().trim()
                val t = title.text.toString().ifBlank { u }
                val f = folder.text.toString().trim()
                if (u.isNotEmpty()) {
                    if (f.isNotEmpty()) {
                        val list = (prefs.getString("folders", "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                        if (f !in list) { list.add(f); prefs.edit().putString("folders", list.joinToString("\n")).apply() }
                    }
                    if (e == null) db.add("b", t, u, f) else db.edit(e.id, t, u, f)
                    refresh()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    override fun onDestroy() {
        try { db.close() } catch (_: Exception) { }
        super.onDestroy()
    }
}
