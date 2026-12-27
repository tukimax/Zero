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
