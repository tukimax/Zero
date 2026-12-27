package dev.zero.browser

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun Context.round(color: Int, radius: Int, stroke: Boolean = false, line: Int = 0xFFBBBBBB.toInt()) = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(radius).toFloat()
    if (stroke) setStroke(dp(if (line == 0xFFBBBBBB.toInt()) 1 else 2), line)
}

fun Context.icon(res: Int, click: () -> Unit) = ImageView(this).apply {
    setImageResource(res); scaleType = ImageView.ScaleType.CENTER
    setOnClickListener { click() }
}

fun Context.label(t: String, size: Float = 16f) = TextView(this).apply {
    text = t; textSize = size; setTextColor(0xFF222222.toInt())
    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
}

fun Activity.sheet(content: View): Dialog = Dialog(this).apply {
    requestWindowFeature(Window.FEATURE_NO_TITLE)
    content.background = round(-1, 24)
    setContentView(content)
    window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(Gravity.BOTTOM); setLayout(-1, -2)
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
    "Share" to R.drawable.i_share, "Customize menu" to R.drawable.i_apps)

fun Context.orderedMenu(): List<Pair<String, Int>> {
    val saved = getSharedPreferences("zero", Context.MODE_PRIVATE).getString("menu", "")!!.split(",")
    return menuItems.sortedBy { saved.indexOf(it.first).let { i -> if (i < 0) 999 else i } }
}

val contextItems = listOf(
    "Open in background" to R.drawable.i_bgtab, "Open in new tab" to R.drawable.i_newtab,
    "View image" to R.drawable.i_eye, "Download image" to R.drawable.i_download,
    "Share image" to R.drawable.i_share, "Picture mode" to R.drawable.i_image,
    "Page info" to R.drawable.i_info, "Mark as ad" to R.drawable.i_block,
    "Select text" to R.drawable.i_select, "Scan QR code" to R.drawable.i_qr,
    "Copy link" to R.drawable.i_link, "Share" to R.drawable.i_share)
