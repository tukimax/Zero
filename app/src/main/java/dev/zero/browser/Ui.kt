package dev.zero.browser

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.PersistableBundle
import android.view.*
import android.widget.*

val ACCENT = 0xFF2F5BEA.toInt()
val MUTED = 0xFF777777.toInt()
val TEXT = 0xFF222222.toInt()

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

internal fun Activity.pickDocument(code: Int, mime: String, filename: String? = null, types: Array<String>? = null): Boolean {
    val action = if (filename == null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT
    val picker = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
    if (filename != null) picker.putExtra(Intent.EXTRA_TITLE, filename)
    if (types != null) picker.putExtra(Intent.EXTRA_MIME_TYPES, types)
    return try { startActivityForResult(picker, code); true }
    catch (_: RuntimeException) { Toast.makeText(this, "File picker unavailable", Toast.LENGTH_SHORT).show(); false }
}

internal fun Activity.shareText(text: String) {
    if (text.length > 128000) {
        Toast.makeText(this, "Text is too long to share", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share"))
    } catch (_: RuntimeException) { Toast.makeText(this, "Unable to share", Toast.LENGTH_SHORT).show() }
}

internal fun Activity.copyText(text: String, msg: String = "Copied", sensitive: Boolean = false) {
    val message = if (text.length > 128000) "Text is too long to copy" else try {
        val clip = ClipData.newPlainText("text", text)
        if (sensitive || (this is MainActivity && currentWebOrNull()?.let { state(it).incognito } == true)) {
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        msg
    } catch (_: RuntimeException) { "Unable to copy" }
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

fun Context.round(color: Int, radius: Int, stroke: Boolean = false, line: Int = 0xFFBBBBBB.toInt()) = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(radius).toFloat()
    if (stroke) setStroke(dp(if (line == 0xFFBBBBBB.toInt()) 1 else 2), line)
}

fun Context.icon(res: Int, click: () -> Unit) = ImageView(this).apply {
    setImageResource(res); scaleType = ImageView.ScaleType.CENTER
    setOnClickListener { click() }
}

fun Context.label(t: String, size: Float = 15f) = TextView(this).apply {
    text = t; textSize = size; setTextColor(TEXT)
    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
}

/** A grouped list that only inflates visible rows. Supply already sorted data. */
internal class GroupedAdapter<T : Any>(
    private val empty: String,
    private val bind: (T, View?) -> View
) : BaseAdapter() {
    private val rows = ArrayList<Pair<String, T?>>()

    fun submit(items: List<T>, group: (T) -> String) {
        rows.clear()
        var previous: String? = null
        for (item in items) {
            val current = group(item)
            if (current != previous) rows.add(current to null)
            previous = current
            rows.add("" to item)
        }
        if (rows.isEmpty()) rows.add(empty to null)
        notifyDataSetChanged()
    }

    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position].second
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 2
    override fun getItemViewType(position: Int) = if (getItem(position) == null) 0 else 1
    override fun isEnabled(position: Int) = getItem(position) != null
    override fun areAllItemsEnabled() = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val (heading, item) = rows[position]
        if (item != null) return bind(item, convertView)
        return (convertView as? TextView ?: parent.context.label("", 12.5f)).apply {
            text = heading
            setTextColor(0xFF888888.toInt())
            gravity = if (rows.size == 1) Gravity.CENTER else Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(if (rows.size == 1) 150 else 32)
        }
    }
}

internal class DayLabels {
    private val calendar = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    private val today = calendar.timeInMillis
    private val yesterday = calendar.apply { add(java.util.Calendar.DATE, -1) }.timeInMillis
    private val format = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
    fun label(time: Long) = when {
        time >= today -> "Today"
        time >= yesterday -> "Yesterday"
        else -> format.format(java.util.Date(time))
    }
}

internal fun MainActivity.sheet(content: View, secure: Boolean = false): Dialog = Dialog(this).apply {
    requestWindowFeature(Window.FEATURE_NO_TITLE)
    if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    content.background = round(-1, 20)
    setContentView(content)
    window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(Gravity.BOTTOM); setLayout(-1, -2); setDimAmount(.2f)
    }
    showTabDialog(web, this)
}

val menuItems = listOf(
    "Night mode" to R.drawable.i_night, "Bookmarks" to R.drawable.i_star, "History" to R.drawable.i_clock,
    "Downloads" to R.drawable.i_download, "Incognito mode" to R.drawable.i_ghost, "Add bookmark" to R.drawable.i_addstar,
    "Desktop site" to R.drawable.i_desktop, "Resource sniffer" to R.drawable.i_music, "Reload" to R.drawable.i_reload,
    "Settings" to R.drawable.i_gear, "Find in page" to R.drawable.i_find, "Save" to R.drawable.i_save,
    "Saved pages" to R.drawable.i_layers, "Translate" to R.drawable.i_translate, "View source" to R.drawable.i_code,
    "Full-screen" to R.drawable.i_full, "Show images" to R.drawable.i_image, "User-agent" to R.drawable.i_devices,
    "Network log" to R.drawable.i_netlog, "Scan QR code" to R.drawable.i_qr, "Add to home screen" to R.drawable.i_addhome,
    "Read aloud" to R.drawable.i_aloud, "Orientation" to R.drawable.i_rotate, "Ad blocking" to R.drawable.i_block,
    "Mark as ad" to R.drawable.i_pencil, "Text size" to R.drawable.i_textsize, "Clear data" to R.drawable.i_trash,
    "Share" to R.drawable.i_share, "Customize menu" to R.drawable.i_apps, "Reader mode" to R.drawable.i_page
)

/** Default: every item is in the menu. */
val defaultMenuAdded: List<String> = menuItems.map { item -> item.first }

fun Context.orderedMenu(): List<Pair<String, Int>> {
    val prefs = zeroPrefs
    val saved = prefs.prefString("menu", "").split(",")
    val added = if (prefs.contains("menu_added")) prefs.prefString("menu_added", "").split(",").toSet()
        else defaultMenuAdded.toSet()
    return menuItems
        .filter { it.first in added }
        .sortedBy { saved.indexOf(it.first).let { i -> if (i < 0) 999 else i } }
}

val contextItems = listOf(
    "Open in background" to R.drawable.i_bgtab, "Open in new tab" to R.drawable.i_newtab,
    "View image" to R.drawable.i_eye, "Save image" to R.drawable.i_save,
    "Download image" to R.drawable.i_download, "Copy image" to R.drawable.i_image,
    "Share image" to R.drawable.i_share, "Search by image" to R.drawable.i_search,
    "Picture mode" to R.drawable.i_image, "Page info" to R.drawable.i_info,
    "Mark as ad" to R.drawable.i_block, "Copy link text" to R.drawable.i_link,
    "Select text" to R.drawable.i_select, "Scan QR code" to R.drawable.i_qr,
    "Copy link" to R.drawable.i_link, "Share" to R.drawable.i_share,
    "More options" to R.drawable.i_menu, "Customize menu" to R.drawable.i_sliders
)

val contextDefaults: Map<String, Boolean> = mapOf(
    "Open in background" to true, "Open in new tab" to true, "View image" to true,
    "Save image" to false, "Download image" to true, "Copy image" to false,
    "Share image" to true, "Search by image" to true, "Picture mode" to true,
    "Page info" to true, "Mark as ad" to true, "Copy link text" to false,
    "Select text" to true, "Scan QR code" to true, "Copy link" to true, "Share" to true
)

fun Context.enabledContextItems(): List<Pair<String, Int>> {
    if (!zeroPrefs.contains("ctxmenu")) return contextItems.filter { contextDefaults[it.first] == true }
    val raw = zeroPrefs.prefString("ctxmenu", "")
    val set = raw.split(",").filter { it.isNotEmpty() }.toSet()
    return contextItems.filter { it.first in set }
}

/** A row of the icon-and-label menus (subscriptions, network log, downloads).
 *  The menu is dismissed before its action runs, so nothing stacks on top of it. */
internal fun Context.menuRow(dialog: Dialog, iconRes: Int, text: String, red: Boolean = false, click: () -> Unit): View =
    LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(12), dp(24), dp(12))
        setOnClickListener { dialog.dismiss(); click() }
        addView(ImageView(this@menuRow).apply {
            setImageResource(iconRes)
            if (red) imageTintList = android.content.res.ColorStateList.valueOf(0xFFC0392B.toInt())
        }, dp(26), dp(26))
        addView(label(text, 15f).apply {
            setPadding(dp(16), 0, 0, 0)
            if (red) setTextColor(0xFFC0392B.toInt())
        }, -2, -2)
    }

/** Rounded card menu with icons. It stays open until an item or the outside is tapped. */
fun android.app.Activity.iconMenu(items: List<Triple<String, Int, () -> Unit>>) {
    val dialog = android.app.Dialog(this)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val box = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(10))
    }
    items.forEach { (name, icon, action) ->
        val color = if (name == "Delete") 0xFFB3303A.toInt() else 0xFF222222.toInt()
        box.addView(label(name, 14f).apply {
            setTextColor(color); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(18), 0, dp(18), 0)
            val drawable = getDrawable(icon)?.mutate()?.apply { setTint(color) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null)
            compoundDrawablePadding = dp(18)
            setOnClickListener { dialog.dismiss(); action() }
        }, -1, dp(50))
    }
    dialog.setContentView(android.widget.ScrollView(this).apply { background = round(-1, 24); addView(box) })
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    if (this is MainActivity) showTabDialog(web, dialog) else dialog.show()
    dialog.window?.setLayout(dp(250), -2)
}
