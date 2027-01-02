package dev.zero.browser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svg", "avif")
private val audioExtensions = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav", "opus")
private val videoExtensions = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "flv", "m4v", "ts", "wmv")
private val archiveExtensions = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "iso")

class DownloadsActivity : Activity() {
    private var filter = "All"
    private lateinit var list: ListView
    private val rows = GroupedAdapter<DownloadItem>("No downloads yet", ::rowView)
    private var items = emptyList<DownloadItem>()
    private var generation = 0
    private var resumed = false
    private var pending: java.util.concurrent.Future<*>? = null
    private var filtering = false
    private var refreshAgain = false
    private var offset = 0
    private var hasNext = false
    private val filterTask = Runnable { refresh(0, resetScroll = true) }
    private lateinit var footer: LinearLayout
    private lateinit var chips: LinearLayout
    private lateinit var search: EditText
    private var selected: MutableSet<Long>? = null
    private val live = mutableMapOf<Long, DownloadProgress>()
    private class RowRef(val item: DownloadItem, val status: TextView, val bar: ProgressBar?, val statusKind: Int)
    private val rowRefs = mutableMapOf<Long, RowRef>()
    private val apkIconCache = android.util.LruCache<String, Drawable>(24)
    private val loadingIcons = mutableSetOf<String>()
    private val filters = listOf("All", "Documents", "Archives", "APK", "Images", "Video", "Audio")

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Downloads.ACTION_UPDATE) return
            val id = intent.getLongExtra(Downloads.EXTRA_ID, -1L)
            if (id < 0) return
            val previous = live[id]
            val value = DownloadService.progressFor(id) ?: DownloadProgress(
                intent.getLongExtra(Downloads.EXTRA_DONE, 0),
                intent.getLongExtra(Downloads.EXTRA_TOTAL, 0),
                intent.getIntExtra(Downloads.EXTRA_STATUS, DownloadStatus.RUNNING),
                intent.getLongExtra(Downloads.EXTRA_SPEED, 0),
                intent.getLongExtra(Downloads.EXTRA_ETA, 0)
            )
            live[id] = value
            updateRow(id)
            if (filtering || (value.status == DownloadStatus.RUNNING && previous?.status == value.status)) return
            // Let an in-flight query finish. Frequent updates from other pages
            // must not restart a filter scan before it can deliver its results.
            if (pending != null) refreshAgain = true else refresh()
        }
    }

    private fun releaseRow(row: View) {
        val ref = row.tag as? RowRef ?: return
        if (rowRefs[ref.item.id] === ref) rowRefs.remove(ref.item.id)
        row.tag = null
    }

    /** Update one row's status/progress in place; full rebuild only when the
     *  row shape (progress bar / action button) would change. */
    private fun updateRow(id: Long) {
        val ref = rowRefs[id] ?: return
        val l = effective(ref.item)
        val showProgress = l.status == DownloadStatus.RUNNING
        if (showProgress != (ref.bar != null) || l.status != ref.statusKind) { rows.notifyDataSetChanged(); return }
        ref.status.text = statusText(l)
        ref.bar?.let { pb ->
            if (l.total > 0) {
                pb.isIndeterminate = false
                pb.progress = (l.done * 1000.0 / l.total).toInt().coerceIn(0, 1000)
            } else if (l.status == DownloadStatus.RUNNING) pb.isIndeterminate = true
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        filter = state?.getString("filter")?.takeIf { it in filters } ?: "All"
        offset = state?.getInt("offset", 0)?.coerceAtLeast(0) ?: 0
        if (state == null && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 33) } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in onCreate", err) }
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(-1) }
        val headWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(R.drawable.i_back) { finish() }, dp(44), dp(48))
        head.addView(label("Downloads", 18f).apply { setPadding(0, 0, 0, 0) }, -2, dp(48))
        headWrap.addView(head, -1, dp(48))
        headWrap.addView(View(this).apply { setBackgroundColor(0xFFEEEEEE.toInt()) }, -1, dp(1))
        root.addView(headWrap)
        search = EditText(this).apply {
            hint = "Search"; setSingleLine(); textSize = 14f; background = round(0xFFEFEFEF.toInt(), 24)
            setPadding(dp(16), 0, dp(16), 0)
            this.filters = arrayOf(android.text.InputFilter.LengthFilter(2048))
            setText(state?.getString("query").orEmpty())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    generation++
                    pending?.cancel(true)
                    pending = null
                    filtering = true
                    selected?.clear()
                    offset = 0
                    list.visibility = View.INVISIBLE
                    footer.removeAllViews()
                    search.removeCallbacks(filterTask)
                    search.postDelayed(filterTask, 160)
                }
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(dp(14), dp(4), dp(14), dp(6)) })
        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        chips = LinearLayout(this).apply { setPadding(dp(14), 0, dp(14), 0) }
        chipScroll.addView(chips)
        root.addView(chipScroll, -1, dp(38))
        list = ListView(this).apply {
            divider = null; setPadding(0, dp(4), 0, dp(20)); adapter = rows
            setRecyclerListener { recycled -> releaseRow(recycled) }
        }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        footer = LinearLayout(this)
        root.addView(footer, -1, dp(46))
        setContentView(root)
        renderChips()
    }

    private fun renderChips() {
        chips.removeAllViews()
        filters.forEach { name ->
            val active = name == filter
            val chip = label(name, 13f).apply {
                gravity = Gravity.CENTER; setPadding(dp(13), 0, dp(13), 0)
                setTextColor(if (active) 0xFF2F5BEA.toInt() else 0xFF333333.toInt())
                background = round(-1, 16, true, if (active) 0xFF2F5BEA.toInt() else 0xFFDDDDDD.toInt())
                setOnClickListener { filter = name; renderChips(); refresh(0, resetScroll = true) }
            }
            chips.addView(chip, -2, dp(30))
            (chip.layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, dp(6), 0)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        val filterIntent = IntentFilter(Downloads.ACTION_UPDATE)
        ContextCompat.registerReceiver(this, receiver, filterIntent, ContextCompat.RECEIVER_NOT_EXPORTED)
        live.clear()
        refresh()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        generation++
        search.removeCallbacks(filterTask)
        pending?.cancel(true)
        pending = null
        live.clear()
        try { unregisterReceiver(receiver) } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in onPause", err) }
    }

    private fun categoryOf(d: DownloadItem): String {
        val name = d.name.lowercase()
        val ext = name.substringAfterLast('.', "")
        val mime = d.mime.lowercase()
        if (ext == "apk" || mime.contains("android.package-archive")) return "APK"
        if (mime.startsWith("image/") || ext in imageExtensions) return "Images"
        if (mime.startsWith("audio/") || ext in audioExtensions) return "Audio"
        if (mime.startsWith("video/") || ext in videoExtensions) return "Video"
        if (ext in archiveExtensions || mime.contains("zip") || mime.contains("rar") || mime.contains("compressed")) return "Archives"
        return "Documents"
    }

    private fun refresh(start: Int = offset, resetScroll: Boolean = false) {
        if (!resumed) return
        search.removeCallbacks(filterTask)
        filtering = false
        refreshAgain = false
        val scroll = resetScroll || start != offset || list.visibility != View.VISIBLE
        if (scroll) {
            selected?.clear()
            list.visibility = View.INVISIBLE
            footer.removeAllViews()
        }
        offset = start
        val q = search.text.toString().trim()
        val category = filter
        fun matches(d: DownloadItem) = (category == "All" || categoryOf(d) == category) &&
            (q.isEmpty() || d.name.contains(q, true) || d.url.contains(q, true))
        val predicate = if (category == "All" && q.isEmpty()) null else ::matches
        val version = ++generation
        pending?.cancel(true)
        pending = onIo(work = {
            Db(applicationContext).use { db ->
                val page = db.downloadPage(start, predicate)
                page.copy(items = page.items.map { d ->
                    val abandoned = d.status == DownloadStatus.RUNNING ||
                        (d.status == DownloadStatus.QUEUED && Downloads.request(d.id) == null)
                    if (abandoned && d.id !in DownloadService.activeIds && db.pauseOrphan(d.id, d.status))
                        d.copy(status = DownloadStatus.PAUSED) else d
                })
            }
        }, failed = {
            if (version == generation) {
                pending = null
                if (scroll) {
                    offset = 0
                    hasNext = false
                    items = emptyList()
                    renderList()
                }
                errorToast("Unable to load downloads")
                if (refreshAgain) refresh()
            }
        }) { result ->
            if (version != generation) return@onIo
            pending = null
            offset = result.offset
            hasNext = result.hasNext
            items = result.items
            // Recover progress even after a rotation or missed broadcast. A re-download
            // keeps the old completed database row until the server accepts the request.
            live.keys.retainAll(DownloadService.activeIds)
            for (item in items) {
                val progress = DownloadService.progressFor(item.id)
                if (progress == null) live.remove(item.id) else live[item.id] = progress
            }
            renderList()
            if (scroll || result.offset != start) list.setSelection(0)
            if (refreshAgain) refresh()
        }
    }

    private fun renderList() {
        rowRefs.clear()
        selected?.retainAll(items.mapTo(hashSetOf()) { it.id })
        renderFooter(items)
        val days = DayLabels()
        rows.submit(items) { days.label(it.time) }
        list.visibility = View.VISIBLE
    }

    private fun errorToast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun resume(d: DownloadItem) {
        if (d.url.isEmpty() && Downloads.request(d.id) == null) { errorToast("This download can no longer be started from its source"); return }
        live.remove(d.id)
        if (!Downloads.resume(this, d.id)) errorToast("Unable to resume download")
    }

    private fun effective(d: DownloadItem): DownloadProgress {
        val l = live[d.id] ?: return DownloadProgress(d.done, d.total, d.status, 0, 0)
        // The worker has not read the previous transfer's counts while queued.
        return if (l.status == DownloadStatus.QUEUED) l.copy(done = d.done, total = d.total) else l
    }

    private fun rowView(d: DownloadItem, recycled: View?): View {
        val l = effective(d)
        val row = recycled as? LinearLayout ?: LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(10), dp(6))
            minimumHeight = dp(62)
            addView(label("", 14f).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0) }, dp(24), dp(40))
            addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }, dp(40), dp(40))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(6), 0)
                addView(label("", 14f).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0) })
                addView(TextView(context).apply {
                    textSize = 11.5f; setTextColor(MUTED); setPadding(0, dp(1), 0, 0); setSingleLine()
                })
                addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 },
                    LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(5); bottomMargin = dp(3) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(R.drawable.i_download) {}, dp(42), dp(42))
        }
        releaseRow(row)
        val sel = selected
        (row.getChildAt(0) as TextView).apply {
            visibility = if (sel == null) View.GONE else View.VISIBLE
            text = if (sel?.contains(d.id) == true) "●" else "○"
            setTextColor(if (sel?.contains(d.id) == true) ACCENT else MUTED)
        }
        bindIcon(row.getChildAt(1) as ImageView, d)
        val mid = row.getChildAt(2) as LinearLayout
        (mid.getChildAt(0) as TextView).text = d.name
        val status = mid.getChildAt(1) as TextView
        status.text = statusText(l)
        val showProgress = l.status == DownloadStatus.RUNNING
        val bar = mid.getChildAt(2) as ProgressBar
        bar.visibility = if (showProgress) View.VISIBLE else View.GONE
        if (showProgress) {
            bar.isIndeterminate = l.total <= 0
            if (l.total > 0) bar.progress = (l.done * 1000.0 / l.total).toInt().coerceIn(0, 1000)
        }
        row.tag = RowRef(d, status, bar.takeIf { showProgress }, l.status).also { rowRefs[d.id] = it }
        val canPause = showProgress || l.status == DownloadStatus.QUEUED
        (row.getChildAt(3) as ImageView).apply {
            visibility = if (sel == null && l.status != DownloadStatus.DONE) View.VISIBLE else View.GONE
            setImageResource(if (canPause) R.drawable.i_pause else R.drawable.i_download)
            setOnClickListener {
                if (canPause) {
                    if (!Downloads.pause(this@DownloadsActivity, d.id)) errorToast("Unable to pause download")
                } else resume(d)
            }
        }
        row.setOnClickListener {
            val s = selected
            if (s != null) {
                if (!s.remove(d.id)) s.add(d.id)
                renderFooter(items)
                rows.notifyDataSetChanged()
            } else if (l.status == DownloadStatus.DONE) openWith(d)
            else if (l.status == DownloadStatus.PAUSED || l.status == DownloadStatus.FAILED) {
                resume(d)
            }
        }
        row.setOnLongClickListener {
            val s = selected
            if (s == null) menu(d) else {
                if (!s.remove(d.id)) s.add(d.id)
                renderFooter(items)
                rows.notifyDataSetChanged()
            }
            true
        }
        return row
    }

    private fun statusText(l: DownloadProgress): String {
        val size = if (l.total > 0) "${fmtDownloadSize(l.done)}/${fmtDownloadSize(l.total)}"
            else fmtDownloadSize(l.done)
        return when (l.status) {
            DownloadStatus.RUNNING -> {
                val parts = mutableListOf(size)
                if (l.speed > 0) parts.add(fmtDownloadSize(l.speed) + "/s")
                if (l.eta > 0) parts.add(fmtEta(l.eta) + " left")
                parts.joinToString(" · ")
            }
            DownloadStatus.PAUSED -> "$size · Paused"
            DownloadStatus.QUEUED -> "$size · Queued"
            DownloadStatus.DONE -> fmtDownloadSize(if (l.total > 0) l.total else l.done)
            DownloadStatus.FAILED -> "$size · Failed"
            else -> size
        }
    }

    private fun fmtEta(sec: Long): String {
        if (sec <= 0) return ""
        return if (sec < 60) "$sec secs" else "${sec / 60} mins ${sec % 60} secs"
    }

    private fun bindIcon(target: ImageView, d: DownloadItem) {
        val cat = categoryOf(d)
        target.tag = d.path
        val res = when (cat) {
            "Images" -> R.drawable.i_image_file
            "Video" -> R.drawable.i_music
            "Archives" -> R.drawable.i_archive
            "APK" -> R.drawable.i_apk
            else -> R.drawable.i_page
        }
        target.setImageResource(res)
        if (cat != "APK" || d.status != DownloadStatus.DONE || Downloads.isContentPath(d.path) ||
            d.id in DownloadService.activeIds || Downloads.isDeleting(d.id)) return
        apkIconCache.get(d.path)?.let { target.setImageDrawable(it); return }
        if (!loadingIcons.add(d.path)) return
        onIo(work = {
            val pm = packageManager
            pm.getPackageArchiveInfo(d.path, 0)?.applicationInfo?.apply {
                sourceDir = d.path
                publicSourceDir = d.path
            }?.loadIcon(pm)
        }, failed = { loadingIcons.remove(d.path) }) { icon ->
            loadingIcons.remove(d.path)
            if (icon != null && d.id !in DownloadService.activeIds && !Downloads.isDeleting(d.id)) {
                apkIconCache.put(d.path, icon)
                if (target.tag == d.path) target.setImageDrawable(icon)
            }
        }
    }

    private fun withFile(d: DownloadItem, ready: (Uri, String) -> Unit) {
        onIo(work = {
            val item = checkNotNull(Db(applicationContext).use { it.getDownload(d.id) })
            check(item.status == DownloadStatus.DONE && item.id !in DownloadService.activeIds && !Downloads.isDeleting(item.id) &&
                Downloads.pathExists(applicationContext, item.path))
            val uri = if (Downloads.isContentPath(item.path)) Uri.parse(item.path)
                else FileProvider.getUriForFile(applicationContext, "$packageName.fileprovider", File(item.path))
            uri to item.mime.ifEmpty { Downloads.guessMime(item.url, item.name) }
        }, failed = { errorToast("File unavailable") }) { (uri, mime) ->
            if (resumed && d.id !in DownloadService.activeIds && !Downloads.isDeleting(d.id)) ready(uri, mime)
        }
    }

    private fun openWith(d: DownloadItem) = withFile(d) { uri, mime ->
        if (mime == "application/vnd.android.package-archive" || d.name.endsWith(".apk", true)) {
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, "Allow installing unknown apps to install this APK", Toast.LENGTH_LONG).show()
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in openWith", err) }
                return@withFile
            }
        }
        try {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "No app can open this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(d: DownloadItem) = withFile(d) { uri, mime ->
        try {
            val i = Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = ClipData.newRawUri(d.name, uri)
            startActivity(Intent.createChooser(i, "Share"))
        } catch (_: Exception) { Toast.makeText(this, "Unable to share", Toast.LENGTH_SHORT).show() }
    }

    private fun redownload(d: DownloadItem) {
        if (d.url.isEmpty() && Downloads.request(d.id)?.privateUrl == null) { errorToast("This download can no longer be started from its source"); return }
        AlertDialog.Builder(this).setTitle("Re-download?")
            .setMessage("Start from the beginning and replace the current file?\n${d.name}")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Re-download") { _, _ ->
                live.remove(d.id)
                apkIconCache.remove(d.path)
                if (!Downloads.redownload(this, d.id)) errorToast("Unable to restart download")
            }.show()
    }

    private fun rename(d: DownloadItem) {
        if (d.id in DownloadService.activeIds) {
            Toast.makeText(this, "Pause the download before renaming", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply { setText(d.name); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Rename")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val newName = Downloads.sanitizeName(input.text.toString())
                onIo(BrowserIo.writes, work = {
                    Downloads.rename(applicationContext, d.id, newName)
                }, failed = { errorToast("Rename failed") }) { apkIconCache.remove(d.path); refresh() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete(items: List<DownloadItem>) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(6), dp(22), dp(4))
        }
        box.addView(label(
            if (items.size == 1) "Delete this downloaded task?"
            else "Delete these ${items.size} downloaded tasks?", 14.5f
        ).apply { setPadding(0, dp(8), 0, dp(18)) })
        val includeFile = CheckBox(this).apply {
            text = if (items.size == 1) "Also delete the completed file" else "Also delete completed files"
            textSize = 13.5f; setTextColor(0xFF888888.toInt())
        }
        box.addView(includeFile)
        if (items.any { effective(it).status != DownloadStatus.DONE })
            box.addView(label("Incomplete files will be removed.", 13f))
        AlertDialog.Builder(this).setTitle("Delete").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val removeFile = includeFile.isChecked
                items.forEach { live.remove(it.id); apkIconCache.remove(it.path) }
                selected = null
                renderList()
                onIo(BrowserIo.network, work = {
                    var failed = false
                    for (item in items) try { Downloads.delete(applicationContext, item.id, removeFile) }
                    catch (_: Exception) { failed = true }
                    check(!failed)
                }, failed = { errorToast("Unable to delete download"); refresh() }) { refresh() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun menu(d: DownloadItem) {
        val done = effective(d).status == DownloadStatus.DONE
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(-1, 24)
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        // Built before the rows, because each row dismisses it when tapped.
        val dialog = AlertDialog.Builder(this).setView(menu).create()
        fun item(iconRes: Int, text: String, red: Boolean = false, click: () -> Unit) =
            menu.addView(menuRow(dialog, iconRes, text, red, click))
        if (done) {
            item(R.drawable.i_expand, "Open with") { openWith(d) }
            item(R.drawable.i_pencil, "Rename") { rename(d) }
        }
        if (d.url.isNotEmpty() || Downloads.request(d.id)?.privateUrl != null) {
            item(R.drawable.i_reload, "Re-download") { redownload(d) }
        }
        if (d.url.isNotEmpty()) item(R.drawable.i_link, "Copy download link") { copyText(d.url, "Link copied", sensitive = true) }
        if (done) item(R.drawable.i_share, "Share") { share(d) }
        item(R.drawable.i_trash, "Delete", red = true) { confirmDelete(listOf(d)) }
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        dialog.show()
    }

    private fun newDownload() {
        val input = EditText(this).apply {
            hint = "https://example.com/file.zip"
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("New download").setView(input)
            .setPositiveButton("Download") { _, _ ->
                var url = input.text.toString().trim()
                if (url.isNotEmpty() && "://" !in url) url = "https://$url"
                if (siteUri(url) != null) {
                    onIo(BrowserIo.writes, work = { Downloads.enqueue(applicationContext, url) },
                        failed = { errorToast("Unable to start download") }) { refresh(0, resetScroll = true) }
                } else errorToast("Invalid download address")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun renderFooter(filtered: List<DownloadItem>) {
        footer.removeAllViews()
        footer.background = null
        fun button(name: String, click: () -> Unit) =
            footer.addView(label(name, 14.5f).apply {
                gravity = Gravity.CENTER; setPadding(dp(4), 0, dp(4), 0); setTextColor(TEXT)
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        val s = selected
        if (s != null) {
            button(when {
                s.size == filtered.size && filtered.isNotEmpty() -> "Deselect all"
                hasNext || offset > 0 -> "Select page"
                else -> "Select all"
            }) {
                if (s.size == filtered.size) s.clear() else s.addAll(filtered.map { it.id })
                renderFooter(filtered)
                rows.notifyDataSetChanged()
            }
            button(if (s.isEmpty()) "Delete" else "Delete (${s.size})") {
                val items = filtered.filter { it.id in s }
                if (items.isNotEmpty()) confirmDelete(items)
            }
            button("Done") { selected = null; renderList() }
            return
        }
        if (offset > 0) button("Previous") { refresh((offset - PAGE_SIZE).coerceAtLeast(0)) }
        button("New") { newDownload() }
        button("Edit") { selected = mutableSetOf(); renderList() }
        if (hasNext) button("Next") { refresh(offset + PAGE_SIZE) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("filter", filter)
        outState.putInt("offset", offset)
        outState.putString("query", search.text.toString())
    }

    override fun onDestroy() {
        search.removeCallbacks(filterTask)
        pending?.cancel(true)
        super.onDestroy()
    }
}
