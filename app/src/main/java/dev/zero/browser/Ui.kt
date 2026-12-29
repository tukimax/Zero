package dev.zero.browser

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*

val ACCENT = 0xFF2F5BEA.toInt()
val MUTED = 0xFF777777.toInt()
val TEXT = 0xFF222222.toInt()

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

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

fun Activity.sheet(content: View): Dialog = Dialog(this).apply {
    requestWindowFeature(Window.FEATURE_NO_TITLE)
    content.background = round(-1, 20)
    setContentView(content)
    window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(Gravity.BOTTOM); setLayout(-1, -2); setDimAmount(.2f)
    }
    show()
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
    "Share" to R.drawable.i_share, "Customize menu" to R.drawable.i_apps,
    "Reader mode" to R.drawable.i_page, "Print" to R.drawable.i_code)

fun Context.orderedMenu(): List<Pair<String, Int>> {
    val saved = getSharedPreferences("zero", Context.MODE_PRIVATE).getString("menu", "")!!.split(",")
    return menuItems.sortedBy { saved.indexOf(it.first).let { i -> if (i < 0) 999 else i } }
}

val contextItems = listOf(
    "Open in background" to R.drawable.i_bgtab, "Open in new tab" to R.drawable.i_newtab,
    "View image" to R.drawable.i_eye, "Save image" to R.drawable.i_save,
    "Download image" to R.drawable.i_download, "Copy image" to R.drawable.i_image,
    "Share image" to R.drawable.i_share, "Search by image" to R.drawable.i_search,
    "Picture mode" to R.drawable.i_image, "Page info" to R.drawable.i_info,
    "Mark as ad" to R.drawable.i_block, "Copy link text" to R.drawable.i_link,
    "Select text" to R.drawable.i_select, "Scan QR code" to R.drawable.i_qr,
    "Copy link" to R.drawable.i_link, "Share" to R.drawable.i_share
)

val contextDefaults: Map<String, Boolean> = mapOf(
    "Open in background" to true, "Open in new tab" to true, "View image" to true,
    "Save image" to false, "Download image" to true, "Copy image" to false,
    "Share image" to true, "Search by image" to true, "Picture mode" to true,
    "Page info" to true, "Mark as ad" to true, "Copy link text" to false,
    "Select text" to true, "Scan QR code" to true, "Copy link" to true, "Share" to true
)

fun Context.enabledContextItems(): List<Pair<String, Int>> {
    val raw = getSharedPreferences("zero", Context.MODE_PRIVATE).getString("ctxmenu", null)
    if (raw == null) return contextItems.filter { contextDefaults[it.first] == true }
    val set = raw.split(",").filter { it.isNotEmpty() }.toSet()
    return contextItems.filter { it.first in set }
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
    dialog.show()
    dialog.window?.setLayout(dp(250), -2)
}
