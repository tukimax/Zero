package dev.zero.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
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
        fun row(t: String, enabled: Boolean, icon: Int = 0, click: () -> Unit = {}): TextView {
            val view = label(t).apply {
                alpha = if (enabled) 1f else .35f
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawablePadding = dp(24)
                if (enabled) setOnClickListener { click() }
            }
            box.addView(view, -1, dp(56))
            return view
        }
        row("‹   $title", true) { finish() }
        when (title) {
            "Settings" -> {
                val search = EditText(this).apply {
                    hint = "Search"; textSize = 16f; setSingleLine()
                    background = round(0xFFEFEFEF.toInt(), 28); setPadding(dp(20), 0, dp(20), 0)
                }
                box.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) })
                val rows = listOf(
                    row("General", true, R.drawable.i_wrench) {
                        startActivity(Intent(this, ScreenActivity::class.java).putExtra("title", "General"))
                    } to "general search engine",
                    row("Customization", false, R.drawable.i_palette) to "customization",
                    row("Privacy", false, R.drawable.i_shield) to "privacy",
                    row("Advanced", false, R.drawable.i_sliders) to "advanced",
                    row("Scripts", false, R.drawable.i_code) to "scripts")
                search.addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable) {
                        rows.forEach { (v, words) -> v.visibility = if (words.contains(s.toString().trim(), true)) View.VISIBLE else View.GONE }
                    }
                    override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                })
            }
            "General" -> {
                val store = getSharedPreferences("zero", MODE_PRIVATE)
                row("Homepage", true) {
                    val input = EditText(this).apply { hint = "Kosong = default"; setText(store.getString("home", "")) }
                    AlertDialog.Builder(this).setTitle("Homepage").setView(input).setPositiveButton("OK") { _, _ ->
                        val u = input.text.toString().trim()
                        store.edit().putString("home", if (u.isEmpty() || "://" in u) u else "https://$u").apply()
                    }.show()
                }
                row("Restore tabs on startup", true) {
                    AlertDialog.Builder(this).setTitle("Restore tabs")
                        .setSingleChoiceItems(arrayOf("Don't restore", "Always restore", "Ask first"), store.getInt("restore", 0)) { d, i ->
                            store.edit().putInt("restore", i).apply(); d.dismiss()
                        }.show()
                }
                row("Clear data", true) { clearData("Clear data", "1100") { wipe(it) } }
                row("Clear data on exit", true) {
                    clearData("Clear data on exit", store.getString("exit", "0000")!!) { store.edit().putString("exit", it).apply() }
                }
                fun choose(name: String, key: String, def: Int, vararg options: String) = row(name, true) {
                    AlertDialog.Builder(this).setTitle(name)
                        .setSingleChoiceItems(arrayOf(*options), store.getInt(key, def)) { d, i ->
                            store.edit().putInt(key, i).apply(); d.dismiss()
                        }.show()
                }
                choose("Orientation", "orientation", 0, "System", "Auto", "Portrait", "Landscape")
                choose("Undo closing tab", "undo", 0, "Off", "On")
                choose("Google search suggestions", "suggest", 1, "Off", "On")
                row("Set as default browser", true) {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                }
                row("Search engine", true) {
                val prefs = getSharedPreferences("zero", MODE_PRIVATE)
                val names = engines.keys.toTypedArray()
                AlertDialog.Builder(this).setTitle("Search engine")
                    .setSingleChoiceItems(names, names.indexOf(prefs.getString("engine", "Google"))) { d, i ->
                        prefs.edit().putString("engine", names[i]).apply(); d.dismiss()
                    }.show()
                }
            }
            else -> row("Belum ada data (tahap berikutnya)", false)
        }
        setContentView(ScrollView(this).apply { addView(box) })
    }

    private fun clearData(title: String, current: String, done: (String) -> Unit) {
        val names = arrayOf("Cache", "History", "Web storage", "Cookies (login)")
        val picked = BooleanArray(4) { current[it] == '1' }
        AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(names, picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("OK") { _, _ -> done(picked.joinToString("") { if (it) "1" else "0" }) }
            .setNegativeButton("Cancel", null).show()
    }
}
