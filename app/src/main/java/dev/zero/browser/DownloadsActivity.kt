package dev.zero.browser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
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
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.text.DateFormat
import java.util.Calendar

class DownloadsActivity : Activity() {
    private val prefs by lazy { zeroPrefs }
    private val db by lazy { Db(this) }
    private var filter = "All"
    private lateinit var list: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var chips: LinearLayout
    private lateinit var search: EditText
    private var selected: MutableSet<Long>? = null
    private val live = mutableMapOf<Long, Live>()
    private val filters = listOf("All", "Documents", "Archives", "APK", "Images", "Video")

    private data class Live(val done: Long, val total: Long, val status: Int, val speed: Long, val eta: Long)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Downloads.ACTION_UPDATE) return
            val id = intent.getLongExtra(Downloads.EXTRA_ID, -1L)
            if (id < 0) return
            live[id] = Live(
                intent.getLongExtra(Downloads.EXTRA_DONE, 0),
                intent.getLongExtra(Downloads.EXTRA_TOTAL, 0),
                intent.getIntExtra(Downloads.EXTRA_STATUS, DownloadStatus.RUNNING),
                intent.getLongExtra(Downloads.EXTRA_SPEED, 0),
                intent.getLongExtra(Downloads.EXTRA_ETA, 0)
            )
            refresh()
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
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
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) = refresh()
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(dp(14), dp(4), dp(14), dp(6)) })
        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        chips = LinearLayout(this)
        chipScroll.addView(chips)
        root.addView(chipScroll, -1, dp(38))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(20)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        footer = LinearLayout(this)
        root.addView(footer, -1, dp(46))
        setContentView(root)
        renderChips()
        refresh()
    }

    private fun renderChips() {
        chips.removeAllViews()
        filters.forEach { name ->
            val active = name == filter
            val chip = label(name, 13f).apply {
                gravity = Gravity.CENTER; setPadding(dp(13), 0, dp(13), 0)
                setTextColor(if (active) 0xFF2F5BEA.toInt() else 0xFF555555.toInt())
                background = round(if (active) 0xFFE8EEFF.toInt() else 0xFFF2F2F2.toInt(), 16)
                setOnClickListener { filter = name; renderChips(); refresh() }
            }
            chips.addView(chip, -2, dp(30))
            (chip.layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, dp(6), 0)
        }
    }

    override fun onResume() {
        super.onResume()
        val filterIntent = IntentFilter(Downloads.ACTION_UPDATE)
        ContextCompat.registerReceiver(this, receiver, filterIntent, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Mark orphaned running downloads as paused after process restarts.
        for (d in db.listDownloads()) {
            if (d.status == DownloadStatus.RUNNING && d.id !in DownloadService.activeIds) {
                db.updateDownloadStatus(d.id, DownloadStatus.PAUSED)
            }
        }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(receiver) } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in onPause", err) }
    }

    private fun categoryOf(d: DownloadItem): String {
        val name = d.name.lowercase()
        val ext = name.substringAfterLast('.', "")
        val mime = d.mime.lowercase()
        if (ext == "apk" || mime.contains("android.package-archive")) return "APK"
        if (mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svg", "avif")) return "Images"
        if (mime.startsWith("video/") || ext in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "flv", "m4v", "ts", "wmv")) return "Video"
        if (ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "iso") || mime.contains("zip") || mime.contains("rar") || mime.contains("compressed")) return "Archives"
        if (mime.startsWith("text/") || mime.contains("pdf") || mime.contains("msword") || mime.contains("office") ||
            mime.contains("opendocument") || ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "odt", "ods", "epub", "csv", "json", "xml", "md")) return "Documents"
        return "Documents"
    }

    private fun refresh() {
        list.removeAllViews()
        val all = db.listDownloads()
        val q = search.text.toString().trim()
        val filtered = all.filter { d ->
            (filter == "All" || categoryOf(d) == filter) &&
                (q.isEmpty() || d.name.contains(q, true) || d.url.contains(q, true))
        }
        renderFooter(all, filtered)
        if (filtered.isEmpty()) {
            list.addView(label("No downloads yet", 16f).apply { gravity = Gravity.CENTER; setTextColor(0xFF999999.toInt()) }, -1, dp(150))
        }
        var lastDay = ""
        for (d in filtered) {
            val day = dayLabel(d.time)
            if (day != lastDay) {
                lastDay = day
                list.addView(label(day, 12.5f).apply { setTextColor(0xFF2F5BEA.toInt()) }, -1, dp(32))
            }
            list.addView(rowView(d))
        }
    }

    private fun dayLabel(time: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = time }
        val today = Calendar.getInstance()
        val yest = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        return when {
            sameDay(cal, today) -> "Today"
            sameDay(cal, yest) -> "Yesterday"
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(time)
        }
    }

    private fun effective(d: DownloadItem): Live {
        val l = live[d.id]
        if (l != null) return l
        return Live(d.done, d.total, d.status, 0, 0)
    }

    private fun rowView(d: DownloadItem): View {
        val l = effective(d)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(10), dp(6))
            minimumHeight = dp(62)
        }
        val sel = selected
        if (sel != null) {
            row.addView(label(if (d.id in sel) "●" else "○", 14f).apply {
                setTextColor(if (d.id in sel) 0xFF2F5BEA.toInt() else 0xFF999999.toInt())
                gravity = Gravity.CENTER
            }, dp(24), dp(40))
        }
        val iconView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageDrawable(iconFor(d))
        }
        row.addView(iconView, dp(40), dp(40))
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(6), 0) }
        mid.addView(label(d.name, 14f).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0) })
        val status = TextView(this).apply {
            textSize = 11.5f; setTextColor(0xFF777777.toInt()); setPadding(0, dp(1), 0, 0); setSingleLine()
        }
        status.text = statusText(d, l)
        mid.addView(status, -1, -2)
        val showProgress = l.status == DownloadStatus.RUNNING || l.status == DownloadStatus.PAUSED || l.status == DownloadStatus.QUEUED
        if (showProgress) {
            val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            pb.max = 1000
            if (l.total > 0) pb.progress = ((l.done * 1000 / l.total).coerceIn(0, 1000)).toInt()
            else if (l.status == DownloadStatus.RUNNING) pb.isIndeterminate = true
            mid.addView(pb, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(4) })
        }
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        if (selected == null) {
            when (l.status) {
                DownloadStatus.RUNNING -> row.addView(icon(R.drawable.i_off) {
                    Downloads.pause(this, d.id); refresh()
                }, dp(38), dp(38))
                DownloadStatus.PAUSED, DownloadStatus.QUEUED -> row.addView(icon(R.drawable.i_reload) {
                    if (l.status == DownloadStatus.QUEUED) Downloads.start(this, d.id) else Downloads.resume(this, d.id)
                    refresh()
                }, dp(38), dp(38))
                DownloadStatus.FAILED -> row.addView(icon(R.drawable.i_reload) {
                    redownload(d)
                }, dp(38), dp(38))
                DownloadStatus.DONE -> row.addView(icon(R.drawable.i_forward) { openWith(d) }, dp(38), dp(38))
            }
        }
        row.setOnClickListener {
            val s = selected
            if (s != null) {
                if (!s.remove(d.id)) s.add(d.id)
                refresh()
            } else if (l.status == DownloadStatus.DONE) openWith(d)
            else if (l.status == DownloadStatus.PAUSED || l.status == DownloadStatus.FAILED) {
                if (l.status == DownloadStatus.FAILED) redownload(d) else Downloads.resume(this, d.id)
                refresh()
            }
        }
        row.setOnLongClickListener {
            if (selected == null) menu(row, d); else {
                val s = selected!!
                if (!s.remove(d.id)) s.add(d.id)
                refresh()
            }
            true
        }
        return row
    }

    private fun statusText(d: DownloadItem, l: Live): String {
        val size = if (l.total > 0) "${fmtSize(l.done)} / ${fmtSize(l.total)}" else if (l.done > 0) fmtSize(l.done) else fmtSize(d.total)
        return when (l.status) {
            DownloadStatus.RUNNING -> {
                val parts = mutableListOf(size)
                if (l.speed > 0) parts.add(fmtSize(l.speed) + "/s")
                if (l.eta > 0) parts.add(fmtEta(l.eta) + " left")
                parts.joinToString(" • ")
            }
            DownloadStatus.PAUSED -> "Paused • $size"
            DownloadStatus.QUEUED -> "Queued • $size"
            DownloadStatus.DONE -> "Completed • ${fmtSize(if (l.total > 0) l.total else l.done)}"
            DownloadStatus.FAILED -> "Failed • tap to retry"
            else -> size
        }
    }

    private fun fmtSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return if (i == 0) "${bytes} B" else String.format("%.1f %s", v, units[i])
    }

    private fun fmtEta(sec: Long): String {
        if (sec <= 0) return ""
        return if (sec < 60) "${sec}s" else "${sec / 60}m ${sec % 60}s"
    }

    private fun iconFor(d: DownloadItem): Drawable? {
        val cat = categoryOf(d)
        if (cat == "APK") {
            try {
                val f = File(d.path)
                if (f.exists()) {
                    val pm = packageManager
                    val info = pm.getPackageArchiveInfo(f.absolutePath, 0)?.applicationInfo
                    if (info != null) {
                        info.sourceDir = f.absolutePath
                        info.publicSourceDir = f.absolutePath
                        return info.loadIcon(pm)
                    }
                }
            } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in iconFor", err) }
        }
        val res = when (cat) {
            "Images" -> R.drawable.i_image
            "Video" -> R.drawable.i_music
            "Archives" -> R.drawable.i_layers
            "APK" -> R.drawable.i_download
            else -> R.drawable.i_page
        }
        return ContextCompat.getDrawable(this, res)
    }

    private fun openWith(d: DownloadItem) {
        val file = File(d.path)
        if (!file.exists()) {
            Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        val mime = d.mime.ifEmpty { Downloads.guessMime(d.url, d.name) }
        if (mime == "application/vnd.android.package-archive" || d.name.endsWith(".apk", true)) {
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, "Allow installing unknown apps to install this APK", Toast.LENGTH_LONG).show()
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in openWith", err) }
                return
            }
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "No app can open this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(d: DownloadItem) {
        val file = File(d.path)
        if (!file.exists()) { Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show(); return }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val mime = d.mime.ifEmpty { Downloads.guessMime(d.url, d.name) }
            val i = Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share"))
        } catch (_: Exception) { Toast.makeText(this, "Unable to share", Toast.LENGTH_SHORT).show() }
    }

    private fun redownload(d: DownloadItem) {
        File(d.path).delete()
        live.remove(d.id)
        db.updateDownloadProgress(d.id, 0, 0, DownloadStatus.QUEUED)
        Downloads.start(this, d.id)
        refresh()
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
                val oldFile = File(d.path)
                val newFile = File(oldFile.parentFile, newName)
                if (newFile.exists() && newFile.absolutePath != oldFile.absolutePath) {
                    Toast.makeText(this, "A file with that name already exists", Toast.LENGTH_SHORT).show()
                } else {
                    val ok = oldFile.renameTo(newFile)
                    if (ok) {
                        db.updateDownloadFile(d.id, newName, newFile.absolutePath)
                        refresh()
                    } else Toast.makeText(this, "Rename failed", Toast.LENGTH_SHORT).show()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete(items: List<DownloadItem>) {
        val msg = if (items.size == 1) "Delete \"${items[0].name}\"?\nThe downloaded file will also be deleted permanently."
        else "Delete ${items.size} files?\nThe downloaded files will also be deleted permanently."
        AlertDialog.Builder(this).setTitle("Delete download").setMessage(msg)
            .setPositiveButton("Delete") { _, _ ->
                items.forEach { d ->
                    live.remove(d.id)
                    Downloads.delete(this, d.id, File(d.path))
                }
                selected = null
                refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun copyLink(d: DownloadItem) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("download link", d.url))
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
    }

    private fun menu(anchor: View, d: DownloadItem) {
        val names = mutableListOf("Open with", "Rename", "Re-download", "Copy download link", "Share", "Delete")
        PopupMenu(this, anchor).apply {
            names.forEach { menu.add(it) }
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Open with" -> openWith(d)
                    "Rename" -> rename(d)
                    "Re-download" -> redownload(d)
                    "Copy download link" -> copyLink(d)
                    "Share" -> share(d)
                    "Delete" -> confirmDelete(listOf(d))
                }
                true
            }
        }.show()
    }

    private fun newDownload() {
        val input = EditText(this).apply {
            hint = "https://example.com/file.zip"
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("New download").setView(input)
            .setPositiveButton("Download") { _, _ ->
                var url = input.text.toString().trim()
                if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    try {
                        Downloads.enqueue(this, url, null, null, Settings.Global.getString(contentResolver, "http_agent"))
                        refresh()
                    } catch (e: Exception) { Toast.makeText(this, "Unable to start download", Toast.LENGTH_SHORT).show() }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun renderFooter(all: List<DownloadItem>, filtered: List<DownloadItem>) {
        footer.removeAllViews()
        fun button(name: String, click: () -> Unit) =
            footer.addView(label(name, 14f).apply {
                gravity = Gravity.CENTER; setTextColor(0xFF2F5BEA.toInt())
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        val s = selected
        if (s != null) {
            button("Select all") { s.addAll(filtered.map { it.id }); refresh() }
            button("Delete") {
                val items = all.filter { it.id in s }
                if (items.isNotEmpty()) confirmDelete(items)
            }
            button("Done") { selected = null; refresh() }
            return
        }
        button("New") { newDownload() }
        button("Edit") { selected = mutableSetOf(); refresh() }
    }

    override fun onDestroy() {
        try { db.close() } catch (err: Exception) { ZLog.w("DownloadsActivity", "Error in onDestroy", err) }
        super.onDestroy()
    }
}
