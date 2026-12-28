package dev.zero.browser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.http.SslError
import android.os.*
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.*
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

internal fun MainActivity.suggest(q: String, done: (List<String>) -> Unit) {
    if (!prefs.prefBool("suggest_on", prefs.getInt("suggest", 1) == 1)) return
    Thread {
        try {
            val link = "https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&q=" + Uri.encode(q)
            val con = java.net.URL(link).openConnection() as java.net.HttpURLConnection
            con.connectTimeout = 6000; con.readTimeout = 6000
            val body = con.inputStream.bufferedReader().use { it.readText() }
            con.disconnect()
            val array = org.json.JSONArray(body).getJSONArray(1)
            val result = List(minOf(array.length(), 5)) { array.getString(it) }
            runOnUiThread { done(result) }
        } catch (err: Exception) { ZLog.w("MainActivity", "Error in suggest", err) }
    }.start()
}

internal fun MainActivity.openSearch() {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val page = state(web).page
    val url = if (page) try { web.url ?: "" } catch (_: Exception) { "" } else ""
    val isSearch = engines.values.any { url.startsWith(it.substringBefore('?')) }
    val query = if (isSearch) try { Uri.parse(url).getQueryParameter("q") ?: url } catch (_: Exception) { url } else url
    val input = EditText(this).apply {
        hint = "Search or type URL"; textSize = 15f; background = null; gravity = Gravity.TOP
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        imeOptions = EditorInfo.IME_ACTION_GO
        maxLines = 1; setHorizontallyScrolling(true)
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }
    fun go() { val t = input.text.toString(); dialog.dismiss(); open(t) }
    input.setOnEditorActionListener { _, _, _ -> go(); true }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = round(-1, 20)
        setOnClickListener { dialog.dismiss() }
    }
    val row = LinearLayout(this)
    val space = View(this)
    var big = false
    row.addView(ImageView(this).apply { setImageResource(R.drawable.i_search); scaleType = ImageView.ScaleType.CENTER }, dp(42), dp(46))
    row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(icon(R.drawable.i_close) { input.setText("") }, dp(38), dp(46))
    lateinit var toggle: ImageView
    toggle = icon(R.drawable.i_expand) {
        big = !big
        (input.parent as ViewGroup).removeView(input); row.removeView(space)
        if (big) {
            row.addView(space, 1, LinearLayout.LayoutParams(0, 1, 1f))
            content.addView(input, 1, LinearLayout.LayoutParams(-1, -2))
        } else row.addView(input, 1, LinearLayout.LayoutParams(0, -2, 1f))
        input.maxLines = if (big) 20 else 1
        input.setHorizontallyScrolling(!big)
        input.requestFocus()
        toggle.setImageResource(if (big) R.drawable.i_collapse else R.drawable.i_expand)
        dialog.window?.setLayout(-1, if (big) -1 else -2)
    }
    row.addView(toggle, dp(38), dp(46))
    row.addView(icon(R.drawable.i_forward) { go() }, dp(42), dp(46))
    content.addView(row)
    val suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    input.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            suggestions.removeAllViews()
            val t = s.toString()
            if (t.isBlank() || t == query) return
            db.list("h", t, 5).forEach { e ->
                suggestions.addView(label("${e.title}\n${e.url}", 13f).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                    setOnClickListener { dialog.dismiss(); open(e.url) }
                }, -1, dp(50))
            }
            suggest(t) { words ->
                if (input.text.toString() == t) words.forEach { word ->
                    suggestions.addView(label(word, 14f).apply {
                        setOnClickListener { dialog.dismiss(); open(word) }
                    }, -1, dp(44))
                }
            }
        }
        override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
    })
    if (page) {
        val current = LinearLayout(this)
        current.addView(label("${try { web.title } catch (_: Exception) { null } ?: ""}\n$url", 13f).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        current.addView(icon(R.drawable.i_fill) { input.setText(url); input.setSelection(url.length) }, dp(42), dp(52))
        content.addView(current)
    }
    content.addView(suggestions)
    dialog.setContentView(content)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(Gravity.TOP); setLayout(-1, -2)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    input.setText(query); input.requestFocus(); input.selectAll()
    dialog.show()
}

