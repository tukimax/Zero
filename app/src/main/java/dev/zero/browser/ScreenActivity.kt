package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.*

val engines = linkedMapOf(
    "Google" to "https://www.google.com/search?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q=",
    "Bing" to "https://www.bing.com/search?q=")

/** Kerangka layar: Settings, Bookmarks, History, Saved pages. */
class ScreenActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val title = intent.getStringExtra("title") ?: "Settings"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        fun row(t: String, enabled: Boolean, click: () -> Unit = {}) {
            box.addView(label(t).apply {
                alpha = if (enabled) 1f else .35f
                if (enabled) setOnClickListener { click() }
            }, -1, dp(56))
        }
        row("‹   $title", true) { finish() }
        if (title == "Settings") {
            val prefs = getSharedPreferences("zero", MODE_PRIVATE)
            row("Search engine", true) {
                val names = engines.keys.toTypedArray()
                AlertDialog.Builder(this).setTitle("Search engine")
                    .setSingleChoiceItems(names, names.indexOf(prefs.getString("engine", "Google"))) { d, i ->
                        prefs.edit().putString("engine", names[i]).apply(); d.dismiss()
                    }.show()
            }
            listOf("General", "Customization", "Privacy", "Advanced", "Scripts").forEach { row(it, false) }
        } else row("Belum ada data (tahap berikutnya)", false)
        setContentView(ScrollView(this).apply { addView(box) })
    }
}
