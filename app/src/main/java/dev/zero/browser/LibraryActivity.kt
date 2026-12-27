package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.os.Bundle
import android.text.Editable
import android.text.Html
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.widget.*
import java.text.DateFormat

class LibraryActivity : Activity() {
    private val db by lazy { Db(this) }
    private var type = "b"
    private val background = arrayListOf<String>()
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private lateinit var footer: LinearLayout
    private var selected: MutableSet<Long>? = null
    private val prefs by lazy { getSharedPreferences("zero", MODE_PRIVATE) }
    private val tabs = mutableMapOf<String, TextView>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        type = intent.getStringExtra("tab") ?: "b"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val head = LinearLayout(this)
        head.addView(icon(R.drawable.i_back) { finish() }, dp(52), dp(56))
        listOf("b" to "Bookmarks", "h" to "History", "s" to "Saved pages").forEach { (key, name) ->
            tabs[key] = label(name, 16f).apply { setOnClickListener { type = key; selected = null; refresh() } }
            head.addView(tabs[key], -2, dp(56))
        }
        root.addView(head)
        search = EditText(this).apply {
            hint = "Search"; setSingleLine(); background = null
        }
        search.background = round(0xFFEFEFEF.toInt(), 28); search.setPadding(dp(20), 0, dp(20), 0)
        root.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) })
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) = refresh()
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        footer = LinearLayout(this)
        root.addView(footer, -1, dp(52))
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        tabs.forEach { (key, v) -> v.setTextColor(if (key == type) 0xFF222222.toInt() else 0xFF999999.toInt()) }
        list.removeAllViews()
        val entries = db.list(type, search.text.toString(), byName = type == "b" && prefs.getBoolean("byName", false))
        drawFooter(entries)
        if (entries.isEmpty()) list.addView(label("¯\\_(ツ)_/¯", 24f).apply { gravity = Gravity.CENTER }, -1, dp(240))
        var day = ""
        entries.forEach { e ->
            val date = DateFormat.getDateInstance().format(e.time)
            val group = if (type == "h") date else e.folder
            if (group != day) { day = group; list.addView(label(group, 13f), -1, dp(36)) }
            val mark = selected?.let { if (e.id in it) "●  " else "○  " } ?: ""
            val row = label(mark + if (type == "h") "${e.title}\n${e.url}" else e.title, 15f).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setOnClickListener {
                    val s = selected
                    if (s == null) open(e.url, false) else { if (!s.remove(e.id)) s.add(e.id); refresh() }
                }
                setOnLongClickListener { menu(this, e); true }
            }
            list.addView(row, -1, dp(60))
        }
    }

    private fun drawFooter(entries: List<Entry>) {
        footer.removeAllViews()
        fun button(name: String, click: () -> Unit) =
            footer.addView(label(name).apply { gravity = Gravity.CENTER; setOnClickListener { click() } },
                LinearLayout.LayoutParams(0, -1, 1f))
        val s = selected
        if (s != null) {
            button("Select all") { s.addAll(entries.map { it.id }); refresh() }
            button("Delete") { confirm("Hapus ${s.size} item?") { s.forEach { db.delete(it) }; selected = null } }
            button("Done") { selected = null; refresh() }
            return
        }
        if (type == "s") return
        if (type == "h") button("Clear") { confirm("Hapus semua riwayat?") { db.clear("h") } }
        else button("More") { more() }
        button("Edit") { selected = mutableSetOf(); refresh() }
    }

    private fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK") { _, _ -> yes(); refresh() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun more() {
        val items = arrayOf("Add bookmark", "Sort by date / name", "Import bookmarks", "Export bookmarks")
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> editor(null)
                1 -> { prefs.edit().putBoolean("byName", !prefs.getBoolean("byName", false)).apply(); refresh() }
                2 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/html"), 11)
                3 -> startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/html")
                    .putExtra(Intent.EXTRA_TITLE, "zero-bookmarks.html"), 10)
            }
        }.show()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        try {
            if (code == 10) contentResolver.openOutputStream(uri)!!.bufferedWriter().use { out ->
                out.write("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<DL><p>\n")
                db.list("b", limit = 100000).groupBy { it.folder }.forEach { (folder, entries) ->
                    if (folder.isNotEmpty()) out.write("<DT><H3>${TextUtils.htmlEncode(folder)}</H3>\n<DL><p>\n")
                    entries.forEach { out.write("<DT><A HREF=\"${TextUtils.htmlEncode(it.url)}\">${TextUtils.htmlEncode(it.title)}</A>\n") }
                    if (folder.isNotEmpty()) out.write("</DL><p>\n")
                }
                out.write("</DL><p>\n")
            } else {
                val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                var folder = ""
                fun plain(t: String) = Html.fromHtml(t, Html.FROM_HTML_MODE_LEGACY).toString()
                Regex("<H3[^>]*>([^<]*)</H3>|<A\\s[^>]*?HREF=\"([^\"]*)\"[^>]*>([^<]*)</A>|</DL>", RegexOption.IGNORE_CASE)
                    .findAll(text).forEach { m ->
                        val (name, url, title) = m.destructured
                        when {
                            m.value.startsWith("</") -> folder = ""
                            url.isNotEmpty() -> db.add("b", plain(title), plain(url), folder)
                            else -> folder = plain(name)
                        }
                    }
            }
            Toast.makeText(this, "Selesai", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { Toast.makeText(this, "Gagal membaca/menulis file", Toast.LENGTH_SHORT).show() }
        refresh()
    }

    private fun send(i: Intent) = setResult(RESULT_OK, i.putStringArrayListExtra("bg", background))
    private fun open(url: String, newTab: Boolean) {
        send(Intent().putExtra("url", url).putExtra("new", newTab)); finish()
    }

    private fun menu(anchor: TextView, e: Entry) {
        val names = mutableListOf("Open in background", "Open in new tab", "Delete", "Copy link", "Share")
        if (type == "b") names.addAll(2, listOf("Edit", "Add to homepage"))
        PopupMenu(this, anchor, Gravity.END).apply {
            names.forEach { menu.add(it) }
            setOnMenuItemClickListener {
                when (it.title.toString()) {
                    "Open in background" -> { background.add(e.url); send(Intent()) }
                    "Open in new tab" -> open(e.url, true)
                    "Edit" -> editor(e)
                    "Add to homepage" -> db.favorite(e.id)
                    "Delete" -> { db.delete(e.id); refresh() }
                    "Copy link" -> (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("url", e.url))
                    "Share" -> startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.url), "Share"))
                }
                true
            }
        }.show()
    }

    private fun editor(e: Entry?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val title = EditText(this).apply { hint = "Judul"; setText(e?.title ?: "") }
        val url = EditText(this).apply { hint = "URL"; setText(e?.url ?: "https://") }
        val folder = EditText(this).apply { hint = "Folder (boleh kosong)"; setText(e?.folder ?: "") }
        box.addView(title); box.addView(url); box.addView(folder)
        AlertDialog.Builder(this).setTitle("Bookmark").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val u = url.text.toString().trim()
                val t = title.text.toString().ifBlank { u }
                if (e == null) db.add("b", t, u, folder.text.toString().trim()) else db.edit(e.id, t, u, folder.text.toString().trim())
                refresh()
            }.setNegativeButton("Cancel", null).show()
    }
}
