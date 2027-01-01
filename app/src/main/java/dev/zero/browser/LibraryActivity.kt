package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File

class LibraryActivity : Activity() {
    private var type = "b"
    private val background = arrayListOf<String>()
    private lateinit var list: ListView
    private val rows = GroupedAdapter<Entry>("Nothing here yet", ::bindRow)
    private var load: java.util.concurrent.Future<*>? = null
    private var generation = 0
    private val searchTask = Runnable { refresh(0, resetScroll = true) }
    private var offset = 0
    private var hasNext = false
    private var folders = emptyList<String>()
    private var visible = emptyList<Entry>()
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
        type = (state?.getString("tab") ?: intent.getStringExtra("tab"))?.takeIf { it in listOf("b", "h", "s") } ?: "b"
        folderFilter = state?.getString("folder")
        offset = state?.getInt("offset", 0)?.coerceAtLeast(0) ?: 0
        state?.getStringArrayList("background")?.let { background.addAll(it); send(Intent()) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(-1) }
        val headWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(R.drawable.i_back) { finish() }, dp(44), dp(48))
        tabRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("b" to "Bookmarks", "h" to "History", "s" to "Saved pages").forEach { (key, name) ->
            val tab = label(name, 14.5f).apply {
                gravity = Gravity.CENTER; setPadding(dp(10), 0, dp(10), 0)
                setOnClickListener { type = key; selected = null; folderFilter = null; refresh(0, resetScroll = true) }
            }
            tabs[key] = tab
            tabRow.addView(tab, LinearLayout.LayoutParams(-2, dp(48)).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        head.addView(tabRow)
        headWrap.addView(head, -1, dp(48))
        headWrap.addView(View(this).apply { setBackgroundColor(0xFFEEEEEE.toInt()) }, -1, dp(1))
        root.addView(headWrap)
        search = EditText(this).apply {
            hint = "Search"; setSingleLine(); textSize = 14f; background = null
            setPadding(dp(16), 0, dp(16), 0)
            filters = arrayOf(android.text.InputFilter.LengthFilter(2048))
            setText(state?.getString("query").orEmpty())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    generation++
                    load?.cancel(true)
                    selected?.clear()
                    offset = 0
                    list.visibility = View.INVISIBLE
                    footer.removeAllViews()
                    search.removeCallbacks(searchTask)
                    search.postDelayed(searchTask, 180)
                }
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            })
        }
        search.background = round(0xFFEFEFEF.toInt(), 24)
        root.addView(search, LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(dp(14), dp(4), dp(14), dp(4)) })
        folderBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val folderScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(folderBar)
        }
        root.addView(folderScroll, -1, dp(38))
        list = ListView(this).apply { adapter = rows; divider = null; setPadding(0, 0, 0, dp(16)) }
        var downX = 0f; var downY = 0f
        root.addView(list.apply {
            var dragging = false
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dx = e.x - downX; val dy = e.y - downY
                        if (!dragging && kotlin.math.abs(dx) > dp(12) &&
                            kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5) dragging = true
                        if (dragging) {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            list.translationX = dx * 0.85f
                            return@setOnTouchListener true
                        }
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            val dx = e.x - downX
                            val order = listOf("b", "h", "s")
                            val next = order.indexOf(type) + if (dx < 0) 1 else -1
                            if (e.actionMasked == android.view.MotionEvent.ACTION_UP && kotlin.math.abs(dx) > dp(70) && next in order.indices) {
                                val dir = if (dx < 0) -1f else 1f
                                list.animate().translationX(dir * v.width)
                                    .setDuration(160).withEndAction {
                                        type = order[next]; selected = null; folderFilter = null
                                        refresh(0, resetScroll = true)
                                        list.translationX = -dir * v.width
                                        list.animate().translationX(0f).setDuration(200).start()
                                    }.start()
                            } else {
                                list.animate().translationX(0f).setDuration(200).start()
                            }
                            dragging = false
                            return@setOnTouchListener true
                        }
                    }
                }
                false
            }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        footer = LinearLayout(this)
        root.addView(footer, -1, dp(46))
        setContentView(root)
        refresh()
    }

    private fun allFolders(db: Db): List<String> {
        val stored = (prefs.prefString("folders", "")).lines().map { it.trim() }.filter { it.isNotEmpty() }
        return (db.folders() + stored).filter { it.isNotBlank() }.distinct().sortedBy { it.lowercase() }
    }

    private fun renderFolderBar() {
        folderBar.removeAllViews()
        (folderBar.parent as? View)?.visibility = if (type == "b" && folders.isNotEmpty()) View.VISIBLE else View.GONE
        if (type != "b" || folders.isEmpty()) return
        val names = listOf<String?>(null) + folders
        if (folders.size > 32) {
            // A large bookmark import can contain thousands of different folders.
            val picker = label("Folder: ${folderFilter ?: "All"}  ▾", 13f).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = resources.displayMetrics.widthPixels
                setOnClickListener {
                    val options = names.map { it ?: "All" }.toTypedArray()
                    AlertDialog.Builder(this@LibraryActivity).setTitle("Folder")
                        .setSingleChoiceItems(options, names.indexOf(folderFilter)) { dialog, which ->
                            dialog.dismiss()
                            folderFilter = names[which]
                            selected?.clear()
                            refresh(0, resetScroll = true)
                        }.show()
                }
            }
            folderBar.addView(picker, -2, dp(38))
            return
        }
        names.forEach { f ->
            val active = folderFilter == f
            val chip = label(f ?: "All", 12.5f).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0)
                setTextColor(if (active) ACCENT else 0xFF555555.toInt())
                background = round(if (active) 0xFFE8EEFF.toInt() else 0xFFF2F2F2.toInt(), 15)
                setOnClickListener { folderFilter = f; selected?.clear(); refresh(0, resetScroll = true) }
            }
            folderBar.addView(chip, -2, dp(28))
            (chip.layoutParams as LinearLayout.LayoutParams).setMargins(dp(4), 0, 0, 0)
        }
    }

    private fun refresh(start: Int = offset, resetScroll: Boolean = false) {
        search.removeCallbacks(searchTask)
        tabs.forEach { (key, v) -> v.setTextColor(if (key == type) ACCENT else 0xFF999999.toInt()) }
        val current = type
        val query = search.text.toString()
        val folder = folderFilter.takeIf { current == "b" }
        val token = ++generation
        load?.cancel(true)
        list.visibility = View.INVISIBLE
        footer.removeAllViews()
        fun display(page: ListPage<Entry>, options: List<String>) {
            if (token != generation) return
            val scroll = resetScroll || page.offset != offset
            offset = page.offset
            hasNext = page.hasNext
            val entries = page.items
            folders = options
            if (folderFilter !in options) folderFilter = null
            visible = entries
            selected?.retainAll(entries.mapTo(hashSetOf()) { it.id })
            renderFolderBar()
            drawFooter(entries)
            val days = DayLabels()
            rows.submit(entries) { if (current == "b") it.folder.ifEmpty { "Bookmarks" } else days.label(it.time) }
            if (scroll) list.setSelection(0)
            list.visibility = View.VISIBLE
        }
        load = onIo(work = {
            Db(applicationContext).use { db ->
                val options = if (current == "b") allFolders(db) else emptyList()
                val byName = current == "b" && prefs.prefBool("byName", false)
                val selectedFolder = folder?.takeIf { it in options }
                readPage(if (folder == selectedFolder) start else 0) { limit, at ->
                    db.list(current, query, limit = limit, byName = byName, folder = selectedFolder, offset = at)
                } to options
            }
        }, failed = {
            if (token == generation) {
                display(ListPage(emptyList(), 0, false), emptyList())
                Toast.makeText(this, "Unable to load entries", Toast.LENGTH_SHORT).show()
            }
        }) { (page, options) -> display(page, options) }
    }

    private fun bindRow(e: Entry, recycled: View?): View {
        val row = recycled as? LinearLayout ?: LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            addView(ImageView(context), dp(22), dp(22))
            addView(label("", 14f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, dp(54), 1f))
            addView(ImageView(context), dp(22), dp(22))
        }
        val placeholder = when (type) {
            "h" -> R.drawable.i_clock
            "s" -> R.drawable.i_page
            else -> R.drawable.i_star
        }
        (row.getChildAt(0) as ImageView).bindFavicon(e.url.takeUnless { type == "s" }, placeholder)
        (row.getChildAt(1) as TextView).text = if (type == "b") e.title else "${e.title}\n${e.url}"
        (row.getChildAt(2) as ImageView).apply {
            visibility = if (selected == null) View.GONE else View.VISIBLE
            setImageResource(if (selected?.contains(e.id) == true) R.drawable.i_select_on else R.drawable.i_select_off)
        }
        fun toggle() {
            val s = selected ?: return
            if (!s.remove(e.id)) s.add(e.id)
            drawFooter(visible)
            rows.notifyDataSetChanged()
        }
        row.setOnClickListener {
            if (selected != null) toggle()
            else open(if (type == "s") "zero-saved://${e.id}" else e.url, false)
        }
        row.setOnLongClickListener { if (selected == null) menu(e) else toggle(); true }
        return row
    }

    private fun write(action: (Db) -> Unit) {
        onIo(BrowserIo.writes, work = { Db(applicationContext).use(action) },
            failed = { Toast.makeText(this, "Unable to save changes", Toast.LENGTH_SHORT).show(); refresh() }) { refresh() }
    }

    private fun drawFooter(entries: List<Entry>) {
        footer.removeAllViews()
        fun button(name: String, click: () -> Unit) =
            footer.addView(label(name, 14f).apply {
                gravity = Gravity.CENTER; setPadding(dp(4), 0, dp(4), 0); setTextColor(ACCENT); setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        val s = selected
        if (s != null) {
            button(when {
                s.size == entries.size && entries.isNotEmpty() -> "Deselect all"
                hasNext || offset > 0 -> "Select page"
                else -> "Select all"
            }) {
                if (s.size == entries.size) s.clear() else s.addAll(entries.map { it.id })
                rows.notifyDataSetChanged(); drawFooter(visible)
            }
            footer.addView(label(if (s.isEmpty()) "Delete" else "Delete (${s.size})", 14f).apply {
                gravity = Gravity.CENTER
                setTextColor(if (s.isEmpty()) 0xFFAAAAAA.toInt() else 0xFFC0392B.toInt())
                setOnClickListener {
                    val ids = entries.map { it.id }.filter { it in s }
                    val token = generation
                    if (ids.isNotEmpty()) confirm("Delete ${ids.size} item" + (if (ids.size > 1) "s" else "") + "?") {
                        if (token != generation) return@confirm
                        deleteEntries(ids)
                        selected = null
                    }
                }
            }, LinearLayout.LayoutParams(0, -1, 1f))
            button("Done") { selected = null; rows.notifyDataSetChanged(); drawFooter(visible) }
            return
        }
        if (offset > 0) button("Previous") { refresh((offset - PAGE_SIZE).coerceAtLeast(0)) }
        if (type == "h") {
            footer.addView(label("Clear", 14f).apply {
                gravity = Gravity.CENTER; setTextColor(0xFFC0392B.toInt())
                setOnClickListener { clearHistoryMenu() }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
        if (type == "b") button("More") { more() }
        button("Edit") { selected = mutableSetOf(); rows.notifyDataSetChanged(); drawFooter(visible) }
        if (hasNext) button("Next") { refresh(offset + PAGE_SIZE) }
    }

    private fun clearHistoryMenu() {
        val now = System.currentTimeMillis()
        fun startOfDay(daysAgo: Int) = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            add(java.util.Calendar.DATE, -daysAgo)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val ranges = listOf(
            "All time" to 0L,
            "Last 7 days" to startOfDay(6),
            "Today and yesterday" to startOfDay(1),
            "Today" to startOfDay(0),
            "The last hour" to now - 3600000L
        )
        onIo(work = {
            Db(applicationContext).use { db ->
                ranges.map { (name, since) -> "$name (${db.countSince("h", since)})" }.toTypedArray()
            }
        }) { labels ->
            if (type != "h") return@onIo
            AlertDialog.Builder(this).setItems(labels) { _, which ->
                BrowsingData.invalidateHistory(this)
                write { it.deleteSince("h", ranges[which].second) }
            }.show()
        }
    }

    private fun deleteEntries(ids: List<Long>) {
        val kind = type
        write { db ->
            val files = mutableListOf<File>()
            db.inTransaction {
                ids.forEach { id ->
                    if (kind == "s") db.getSaved(id)?.extra?.takeIf { it.isNotBlank() }?.let {
                        files.add(File(File(filesDir, "saved"), File(it).name))
                    }
                    db.delete(id, kind)
                }
            }
            files.forEach { it.delete() }
            if (kind == "b") ids.forEach { deleteFavoriteIcon(it) }
        }
    }

    private fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK") { _, _ -> yes() }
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
                            val name = input.text.toString().trim().lineSequence().first().take(1024)
                            if (name.isNotEmpty()) {
                                val list = (prefs.prefString("folders", "")).lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                                if (name !in list) list.add(name)
                                prefs.edit().putString("folders", list.joinToString("\n")).apply()
                                refresh()
                            }
                        }.setNegativeButton("Cancel", null).show()
                }
                2 -> {
                    val cur = prefs.prefBool("byName", false)
                    AlertDialog.Builder(this).setTitle("Sort bookmarks by")
                        .setSingleChoiceItems(arrayOf("Date added", "Name"), if (cur) 1 else 0) { d, which ->
                            d.dismiss(); prefs.edit().putBoolean("byName", which == 1).apply(); refresh(0, resetScroll = true)
                        }.show()
                }
                3 -> pickDocument(11, "text/html")
                4 -> pickDocument(10, "text/html", "zero-bookmarks.html")
            }
        }.show()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK || code !in 10..11) return
        if (!hasDocumentGrant(uri, write = code == 10)) {
            Toast.makeText(this, "Unsupported file location", Toast.LENGTH_SHORT).show()
            return
        }
        BrowserIo.writes.execute {
            var toast: String? = null
            try {
                if (code == 10) {
                    exportDocument(uri) { BookmarkHtml.export(this, it) }
                    toast = "Bookmarks exported"
                } else if (code == 11) {
                    val text = documentInput(uri).use { it.readTextLimited() }
                    val n = BookmarkHtml.import(this, text)
                    toast = "Imported $n bookmarks"
                }
            } catch (_: ExportLimitException) { toast = "Too many bookmarks or file exceeds 16 MiB" }
            catch (_: Exception) { toast = "Unable to read or write file" }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                toast?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
                refresh()
            }
        }
    }

    private fun send(i: Intent) = setResult(RESULT_OK, i.putStringArrayListExtra("bg", background))
    private fun open(url: String, newTab: Boolean) {
        send(Intent().putExtra("url", url).putExtra("new", newTab)); finish()
    }

    private fun menu(e: Entry) {
        val openUrl = if (type == "s") "zero-saved://${e.id}" else e.url
        val items = mutableListOf<Triple<String, Int, () -> Unit>>(
            Triple("Open in background", R.drawable.i_bgtab, {
                if (background.size < MAX_SAVED_TABS && background.sumOf { it.length } + openUrl.length <= MAX_TAB_CHARS) {
                    background.add(openUrl)
                    send(Intent())
                } else Toast.makeText(this, "Return to the browser to open these tabs first", Toast.LENGTH_SHORT).show()
            }),
            Triple("Open in new tab", R.drawable.i_newtab, { open(openUrl, true) })
        )
        if (type == "b") {
            items.add(Triple("Edit", R.drawable.i_pencil, { editor(e) }))
            items.add(Triple(if (e.fav) "Remove from homepage" else "Add to homepage", R.drawable.i_homeadd,
                { write { it.favorite(e.id, !e.fav) } }))
        }
        items.add(Triple("Delete", R.drawable.i_trash, { confirm("Delete this item?") { deleteEntries(listOf(e.id)) } }))
        items.add(Triple("Copy link", R.drawable.i_link, { copyText(e.url, "Link copied") }))
        items.add(Triple("Share", R.drawable.i_share, { shareText(e.url) }))
        iconMenu(items)
    }

    private fun editor(e: Entry?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val title = EditText(this).apply { hint = "Title"; setText(e?.title ?: "") }
        val url = EditText(this).apply { hint = "URL"; setText(e?.url ?: "https://") }
        val folder = EditText(this).apply { hint = "Folder (optional)"; setText(e?.folder ?: "") }
        box.addView(title); box.addView(url); box.addView(folder)
        if (folders.isNotEmpty()) box.addView(label("Choose folder", 13f).apply {
            setTextColor(ACCENT)
            setOnClickListener {
                val options = folders.toTypedArray()
                AlertDialog.Builder(this@LibraryActivity).setTitle("Folder")
                    .setItems(options) { _, which -> folder.setText(options[which]) }.show()
            }
        }, -1, dp(44))
        AlertDialog.Builder(this).setTitle("Bookmark").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val u = siteUri(url.text.toString().trim())?.toString()
                if (u != null) {
                    val t = title.text.toString().ifBlank { u }.take(4096)
                    val f = folder.text.toString().trim().lineSequence().first().take(1024)
                    if (f.isNotEmpty()) {
                        val list = (prefs.prefString("folders", "")).lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                        if (f !in list) { list.add(f); prefs.edit().putString("folders", list.joinToString("\n")).apply() }
                    }
                    write { db -> if (e == null) db.add("b", t, u, f) else db.edit(e.id, t, u, f) }
                } else Toast.makeText(this, "Invalid URL", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancel", null).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", type)
        outState.putString("folder", folderFilter)
        outState.putInt("offset", offset)
        outState.putString("query", search.text.toString())
        if (background.isNotEmpty()) outState.putStringArrayList("background", ArrayList(background))
    }

    override fun onDestroy() {
        search.removeCallbacks(searchTask)
        list.animate().cancel()
        load?.cancel(true)
        super.onDestroy()
    }
}
