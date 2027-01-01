package dev.zero.browser

import android.app.AlertDialog
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.webkit.WebView
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Future
import org.json.JSONArray

// A previous opt-in covered only the text near the viewport.
private const val PAGE_TRANSLATE_CONFIGURED = "translate_full_page_configured"
internal const val AUTO_TRANSLATE_PAGE = "translate_full_page_auto_"
/** Requests per scan. A long document is scanned again after they are applied. */
internal const val TRANSLATE_REQUESTS = 40
internal const val TRANSLATE_ITEMS = 250
internal const val TRANSLATE_PART = 4096
internal const val GOOGLE_QUERY_LIMIT = 7200
private const val PARALLEL_TRANSLATIONS = 3
/** Safety valve for a page that keeps changing its text forever. */
private const val MAX_TRANSLATION_REQUESTS = 2000
private const val PAGE_TOO_LARGE = "Page too large to translate in full"

internal class TranslationJob(
    val view: WebView,
    val navigation: Long,
    val url: String,
    val target: String,
    val bilingual: Boolean,
    val provider: String
) {
    val token = UUID.randomUUID().toString()
    // The Microsoft endpoint accepts about 50,000 characters per request.
    // Google's GET is bounded by the encoded URL length instead.
    val batchChars = if (provider == "Microsoft") 40000 else 3200
    @Volatile var cancelled = false
    val connections = mutableSetOf<HttpURLConnection>()
    // The budget belongs to one scan, so every chunk of a long document gets
    // its own. The extra allowance covers retries of a misaligned response.
    private var remainingRequests = 0
    private var totalRequests = 0
    var idleDelay = 2000L
    var applied = 0

    @Synchronized fun startScan() { remainingRequests = TRANSLATE_REQUESTS + 8 }

    // Workers can also reserve requests to recover a misaligned Google response.
    @Synchronized fun reserve(count: Int = 1): Boolean {
        if (cancelled || remainingRequests < count || totalRequests + count > MAX_TRANSLATION_REQUESTS) return false
        remainingRequests -= count
        totalRequests += count
        return true
    }

    // The queue and the badge are owned by the UI thread. A slot remains active
    // until WebView acknowledges insertion, even after its HTTP request finishes.
    val futures = mutableMapOf<Int, Future<*>>()
    var pending: Runnable? = null
    var batchCount = 0
    var nextBatch = 0
    var active = 0
    var slices = 0
    var waits = 0
    var idle = false
}

internal fun MainActivity.cancelTranslation() {
    val job = translation ?: return
    translation = null
    job.cancelled = true
    job.pending?.let { holder.removeCallbacks(it) }
    job.futures.values.forEach { it.cancel(true) }
    val connections = synchronized(job.connections) { job.connections.toList() }
    if (connections.isNotEmpty()) BrowserIo.reads.execute {
        for (connection in connections) try { connection.disconnect() } catch (_: RuntimeException) {}
    }
    if (liveTab(job.view) != null && job.view.settings.javaScriptEnabled) {
        try { job.view.evaluateJavascript(job.pageCall("dispose()"), null) } catch (_: RuntimeException) {}
    }
    translateBadge?.clearAnimation()
    translateBadge?.visibility = android.view.View.GONE
}

private fun MainActivity.validTranslation(job: TranslationJob): Boolean {
    if (translation !== job || job.cancelled) return false
    val tab = state(job.view)
    if (!isCurrent(job.view, job.navigation) || tab.failedNavigation || tab.localPage ||
        tab.openingSavedId != null || !job.view.settings.javaScriptEnabled ||
        job.view.url != job.url || tab.pageUrl != job.url) {
        cancelTranslation()
        return false
    }
    return true
}

/** Translate web page dialog (target: Indonesian / English only) with
 *  in-page translation, like the reference: Target language, Display mode
 *  (Translation only / Bilingual), Translation provider (Google /
 *  Microsoft), Automatically translate this site, Restore original. */
internal fun MainActivity.translate(fromBall: Boolean = false) {
    val owner = web
    val tab = state(owner)
    val navigation = tab.navigation
    if (!tab.page || tab.failedNavigation || tab.localPage || tab.openingSavedId != null || !owner.settings.javaScriptEnabled ||
        owner.url != tab.pageUrl || siteUri(tab.pageUrl) == null) { toast("Translation is unavailable on this page"); return }
    // The floating button appears only after Translate is chosen from the menu.
    translateBtnEnabled = true
    translateBtnUrl = ""
    updateTranslateButton(try { web.url ?: "" } catch (_: Exception) { "" })
    // Via: choosing Translate from the menu translates directly once it has
    // been configured; the dialog is for settings (ball tap / first time).
    if (!fromBall && !tab.incognito && !tab.hasTranslatedText && translation == null &&
        prefs.prefBool(PAGE_TRANSLATE_CONFIGURED, false)) {
        runTranslate(
            prefs.prefString("translate_target", "id"),
            prefs.prefString("translate_mode", "Translation only") == "Bilingual",
            prefs.prefString("translate_provider", "Microsoft")
        )
        return
    }
    val host = currentHost()
    var target = prefs.prefString("translate_target", "id").takeIf { it == "en" } ?: "id"
    var mode = prefs.prefString("translate_mode", "Translation only").takeIf { it == "Bilingual" } ?: "Translation only"
    var provider = prefs.prefString("translate_provider", "Microsoft").takeIf { it == "Google" } ?: "Microsoft"
    val canAuto = !tab.incognito && !tab.insecure && host.isNotEmpty()
    val autoKey = AUTO_TRANSLATE_PAGE + host
    var auto = canAuto && prefs.prefBool(autoKey, false)

    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(-1, 24)
        setPadding(dp(22), dp(18), dp(22), dp(10))
    }
    box.addView(label("Translate web page", 16f).apply {
        typeface = Typeface.DEFAULT_BOLD; setPadding(0, 0, 0, dp(10))
    }, -1, -2)

    lateinit var dialog: AlertDialog
    fun row(title: String, value: () -> String, click: () -> Unit): android.widget.TextView {
        val r = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(13), 0, dp(13))
            setOnClickListener { click() }
        }
        r.addView(label(title, 14.5f), LinearLayout.LayoutParams(0, -2, 1f))
        val v = label(value(), 14.5f).apply { setTextColor(0xFF333333.toInt()) }
        r.addView(v, -2, -2)
        box.addView(r, -1, -2)
        return v
    }
    lateinit var targetValue: android.widget.TextView
    targetValue = row("Target language", { if (target == "id") "Bahasa Indonesia" else "English" }) {
        val langs = arrayOf("Bahasa Indonesia", "English")
        val picker = AlertDialog.Builder(this).setTitle("Target language")
            .setSingleChoiceItems(langs, if (target == "id") 0 else 1) { d, i ->
                d.dismiss()
                target = if (i == 0) "id" else "en"
                targetValue.text = langs[i]
            }.create()
        showTabDialog(owner, picker)
    }
    lateinit var modeValue: android.widget.TextView
    modeValue = row("Display mode", { mode }) {
        val modes = arrayOf("Translation only", "Bilingual")
        val picker = AlertDialog.Builder(this).setSingleChoiceItems(modes, modes.indexOf(mode).coerceAtLeast(0)) { d, i ->
            d.dismiss(); mode = modes[i]
            modeValue.text = mode
        }.create()
        showTabDialog(owner, picker)
    }
    lateinit var providerValue: android.widget.TextView
    providerValue = row("Translation provider", { provider }) {
        val providers = arrayOf("Google", "Microsoft")
        val picker = AlertDialog.Builder(this).setSingleChoiceItems(providers, providers.indexOf(provider).coerceAtLeast(0)) { d, i ->
            d.dismiss(); provider = providers[i]
            providerValue.text = provider
        }.create()
        showTabDialog(owner, picker)
    }
    val autoRow = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(6))
    }
    val autoCheck = android.widget.CheckBox(this).apply {
        isChecked = auto
        setOnCheckedChangeListener { _, checked ->
            auto = checked
        }
    }
    autoRow.addView(autoCheck, -2, -2)
    autoRow.addView(label("Automatically translate this site", 13f).apply {
        setTextColor(MUTED); setPadding(dp(6), 0, 0, 0)
    }, -2, -2)
    if (canAuto) box.addView(autoRow, -1, -2)
    box.addView(label("The selected provider receives text from the entire page, including later updates. Forms and editable fields are excluded.", 13f).apply {
        setTextColor(MUTED); setPadding(0, dp(6), 0, dp(6))
    })

    val buttons = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(4))
    }
    if (tab.hasTranslatedText || translation != null) buttons.addView(label("Restore original", 14f).apply {
        setTextColor(0xFFC0392B.toInt()); setPadding(0, dp(8), dp(8), dp(8))
        setOnClickListener {
            dialog.dismiss()
            if (isCurrent(owner, navigation)) {
                cancelTranslation()
                tab.skipAutoTranslate = true
                if (canAuto && !auto) prefs.edit().remove(autoKey).apply()
                reloadPage()
            }
        }
    }, LinearLayout.LayoutParams(0, -2, 1f))
    buttons.addView(label("Cancel", 14f).apply {
        setTextColor(ACCENT); setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { dialog.dismiss() }
    }, -2, -2)
    buttons.addView(label("Translate", 14f).apply {
        setTextColor(ACCENT); setPadding(dp(12), dp(8), 0, dp(8))
        setOnClickListener {
            dialog.dismiss()
            if (!isCurrent(owner, navigation)) return@setOnClickListener
            if (!tab.incognito) {
                val ed = prefs.edit().putBoolean(PAGE_TRANSLATE_CONFIGURED, true)
                    .putString("translate_target", target).putString("translate_mode", mode)
                    .putString("translate_provider", provider)
                if (canAuto) {
                    if (auto) ed.putBoolean(autoKey, true)
                    else ed.remove(autoKey)
                }
                ed.apply()
            }
            runTranslate(target, mode == "Bilingual", provider)
        }
    }, -2, -2)
    box.addView(buttons, -1, -2)

    dialog = AlertDialog.Builder(this).setView(android.widget.ScrollView(this).apply { addView(box) }).create()
    dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
    showTabDialog(owner, dialog)
}

internal fun MainActivity.runTranslate(target: String, bilingual: Boolean, provider: String) {
    val view = currentWebOrNull() ?: return
    val tab = state(view)
    val url = view.url ?: return
    if (target !in setOf("id", "en") || provider !in setOf("Google", "Microsoft") ||
        !tab.page || tab.failedNavigation || tab.localPage || tab.openingSavedId != null || !view.settings.javaScriptEnabled ||
        url != tab.pageUrl || siteUri(url) == null) return
    cancelTranslation()
    val job = TranslationJob(view, tab.navigation, url, target, bilingual, provider)
    translation = job
    translateBtnEnabled = true
    translateBtnUrl = ""
    updateTranslateButton(url)
    toast("Translating…")
    showTranslationProgress()
    scanTranslation(job, initial = true)
}

private fun MainActivity.showTranslationProgress() {
    translateBadge?.apply {
        if (animation != null) return@apply
        setImageResource(R.drawable.i_badge_loading)
        visibility = android.view.View.VISIBLE
        startAnimation(android.view.animation.RotateAnimation(
            0f, 360f,
            android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f,
            android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f
        ).apply {
            duration = 900
            repeatCount = android.view.animation.Animation.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
        })
    }
}

private fun MainActivity.finishTranslateBadge(ok: Boolean) {
    translateBadge?.apply {
        clearAnimation()
        setImageResource(if (ok) R.drawable.i_check_badge else R.drawable.i_badge_error)
        visibility = android.view.View.VISIBLE
    }
}

private fun MainActivity.translationFailed(job: TranslationJob, reason: String = "Translation failed") {
    if (!validTranslation(job)) return
    val partial = state(job.view).hasTranslatedText
    cancelTranslation()
    finishTranslateBadge(false)
    toast(if (partial && reason != PAGE_TOO_LARGE) "Page partly translated. Tap Translate to continue." else reason)
}

private fun MainActivity.translationJs(job: TranslationJob, script: String, ready: (String) -> Unit) {
    if (!validTranslation(job)) return
    try {
        job.view.evaluateJavascript(script) { result ->
            if (!validTranslation(job)) return@evaluateJavascript
            if (result == null || result == "null" || result.length > 160000) translationFailed(job)
            else ready(result)
        }
    } catch (_: RuntimeException) { translationFailed(job) }
}

private fun MainActivity.scheduleTranslation(job: TranslationJob, delay: Long, action: () -> Unit) {
    job.pending?.let { holder.removeCallbacks(it) }
    val task = Runnable {
        job.pending = null
        if (validTranslation(job)) action()
    }
    job.pending = task
    holder.postDelayed(task, delay)
}

// Scrolling only speeds up the check for newly loaded content. The initial
// translation and its final verification never wait for a scroll event.
internal fun MainActivity.checkTranslationUpdates(w: WebView) {
    val job = translation?.takeIf { it.view === w && it.idle } ?: return
    watchTranslation(job, 220)
}

private fun MainActivity.watchTranslation(job: TranslationJob, delay: Long = job.idleDelay) {
    scheduleTranslation(job, delay) {
        if (!pageVisible || !job.idle) return@scheduleTranslation
        job.idle = false
        translationJs(job, job.pageCall("changed()")) { changed ->
            when (changed) {
                "false" -> {
                    job.idle = true
                    watchTranslation(job)
                }
                "true" -> scanTranslation(job)
                else -> translationFailed(job)
            }
        }
    }
}

private fun MainActivity.scanTranslation(job: TranslationJob, initial: Boolean = false) {
    if (job.active != 0) return
    val script = if (initial) job.pageTranslatorScript() else job.pageCall("scan()")
    translationJs(job, script) { result ->
        // WebView returns JSON. Bound continuation messages as well as page text.
        // The slices and chunks of one document share this counter; the page
        // script enforces its own node limit and reports "limit" when reached.
        if (result == "\"more\"") {
            if (++job.slices <= 6000) scanTranslation(job)
            else translationFailed(job, PAGE_TOO_LARGE)
            return@translationJs
        }
        job.slices = 0
        when (result) {
            "\"wait\"", "\"empty\"" -> {
                showTranslationProgress()
                val empty = result == "\"empty\""
                if (++job.waits <= (if (empty) 4 else 60)) {
                    scheduleTranslation(job, 250) { scanTranslation(job) }
                } else if (!empty && state(job.view).hasTranslatedText) {
                    // A live page never settles. Keep the translated text and
                    // keep watching instead of cancelling the whole job.
                    job.waits = 0
                    job.idle = true
                    finishTranslateBadge(true)
                    watchTranslation(job)
                } else translationFailed(job, if (empty) "No text to translate" else "Page is still changing")
            }
            "\"limit\"" -> translationFailed(job, PAGE_TOO_LARGE)
            "\"done\"" -> {
                // The viewport pass and the full pass found only translated text.
                job.waits = 0
                job.idle = true
                state(job.view).hasTranslatedText = true
                // Back off while repeated passes find nothing new. Scrolling or
                // newly applied text returns to the short interval.
                job.idleDelay = if (job.applied > 0) 2000L else (job.idleDelay * 2).coerceAtMost(12000L)
                job.applied = 0
                finishTranslateBadge(true)
                watchTranslation(job)
            }
            else -> {
                val count = result.toIntOrNull()
                if (count == null || count !in 1..TRANSLATE_REQUESTS) {
                    translationFailed(job)
                    return@translationJs
                }
                job.waits = 0
                job.startScan()
                job.batchCount = count
                job.nextBatch = 0
                showTranslationProgress()
                dispatchTranslations(job)
            }
        }
    }
}

private fun MainActivity.dispatchTranslations(job: TranslationJob) {
    if (!validTranslation(job)) return
    while (job.active < PARALLEL_TRANSLATIONS && job.nextBatch < job.batchCount && job.reserve()) {
        val index = job.nextBatch++
        job.active++
        requestTranslation(job, index)
    }
    if (job.active != 0 || job.cancelled) return
    if (job.nextBatch < job.batchCount) {
        translationFailed(job, "Translation limit reached")
    } else {
        // Let the page react to text replacement before checking for missed,
        // replaced or lazily inserted nodes.
        scheduleTranslation(job, 160) { scanTranslation(job) }
    }
}

private fun MainActivity.requestTranslation(job: TranslationJob, index: Int) {
    translationJs(job, job.pageCall("take($index)")) { raw ->
        if (raw == "[]") {
            // These nodes disappeared or became ineligible while waiting.
            job.active--
            dispatchTranslations(job)
            return@translationJs
        }
        job.futures[index] = onIo(BrowserIo.network, work = {
            val texts = raw.pageStrings(TRANSLATE_ITEMS, TRANSLATE_PART)
            require(texts.isNotEmpty() && texts.sumOf { it.length } <= job.batchChars)
            require(texts.all { it.isNotBlank() && '\n' !in it && '\r' !in it })
            JSONArray(translateBatch(texts, job)).toString()
                .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
                .also { require(it.length <= 256000) }
        }, failed = { translationFailed(job) }) { output ->
            job.futures.remove(index)
            translationJs(job, job.pageCall("apply($index,$output)")) applied@{ result ->
                val count = result.toIntOrNull()
                if (count == null || count < 0) {
                    translationFailed(job)
                    return@applied
                }
                if (count > 0) { state(job.view).hasTranslatedText = true; job.applied += count }
                job.active--
                dispatchTranslations(job)
            }
        }
    }
}

private fun translateBatch(batch: List<String>, job: TranslationJob, depth: Int = 0): List<String> {
    val result = requestBatch(batch, job)
    if (result.size == batch.size) {
        // Keep a string the provider left empty or answered oversized. Erasing
        // page text, or failing the whole page over one string, would be worse
        // than leaving that string untranslated.
        return result.mapIndexed { i, text -> if (text.isBlank() || text.length > 16384) batch[i] else text }
    }
    // Google can join adjacent lines. Never assign a shifted response to DOM
    // nodes. Retry smaller groups on the same provider within the same budget.
    check(job.provider == "Google" && batch.size > 1 && depth < 2 && job.reserve(2))
    val mid = batch.size / 2
    return translateBatch(batch.subList(0, mid), job, depth + 1) +
        translateBatch(batch.subList(mid, batch.size), job, depth + 1)
}

private fun requestBatch(batch: List<String>, job: TranslationJob): List<String> {
    check(!job.cancelled && !Thread.currentThread().isInterrupted)
    val microsoft = job.provider == "Microsoft"
    val endpoint = if (microsoft)
        "https://edge.microsoft.com/translate/translatetext?api-version=3.0&to=${job.target}&isEnterpriseClient=false"
    else "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${job.target}&dt=t&q=" +
        java.net.URLEncoder.encode(batch.joinToString("\n"), "UTF-8").also { check(it.length <= GOOGLE_QUERY_LIMIT) }
    val conn = URL(endpoint).openConnection() as HttpURLConnection
    try {
        synchronized(job.connections) {
            check(!job.cancelled)
            job.connections.add(conn)
        }
        check(!job.cancelled && !Thread.currentThread().isInterrupted)
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = 8000; conn.readTimeout = 12000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        if (microsoft) {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            // The endpoint takes a plain JSON array of strings and needs no
            // token. Objects such as {"Text": "..."} are rejected with HTTP 400.
            val payload = JSONArray().apply { batch.forEach { put(it) } }
                .toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(payload.size)
            check(!job.cancelled)
            conn.outputStream.use { it.write(payload) }
        }
        check(!job.cancelled && conn.responseCode == 200)
        val root = JSONArray(conn.inputStream.use { it.readTextLimited(512 * 1024) })
        if (microsoft) {
            check(root.length() == batch.size)
            return List(root.length()) {
                root.getJSONObject(it).getJSONArray("translations").getJSONObject(0).opt("text") as String
            }
        }
        return googleLines(root.getJSONArray(0), batch)
    } finally {
        synchronized(job.connections) { job.connections.remove(conn) }
        conn.disconnect()
    }
}

private fun googleLines(parts: JSONArray, batch: List<String>): List<String> {
    val text = buildString {
        for (i in 0 until parts.length()) append(parts.getJSONArray(i).opt(0) as String)
    }.trimEnd('\r', '\n')
    if (batch.size == 1) return listOf(text)
    val lines = text.lines()
    if (lines.size == batch.size) return lines

    // Some responses preserve line breaks only in the source segments. Use
    // them only when the full echoed source matches the exact request.
    val source = batch.joinToString("\n")
    val restored = StringBuilder()
    var offset = 0
    for (i in 0 until parts.length()) {
        val part = parts.getJSONArray(i)
        val echo = part.opt(1) as? String ?: return lines
        if (!source.startsWith(echo, offset)) return lines
        offset += echo.length
        val value = part.opt(0) as String
        restored.append(value)
        if (echo.endsWith('\n') && !value.endsWith('\n')) restored.append('\n')
    }
    return if (offset == source.length) restored.toString().trimEnd('\r', '\n').lines() else lines
}

/** Floating translate button: draggable, half-hides at the side edge,
 *  tap opens the translate dialog. It disappears after a reload of the
 *  same page and returns on the next navigation. */
internal fun MainActivity.updateTranslateButton(url: String) {
    val show = translateBtnEnabled && siteUri(url) != null && state(web).page && !state(web).localPage && !fullscreen &&
        url != translateBtnUrl
    var b = translateBtn
    if (!show) {
        b?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        return
    }
    if (b == null) {
        val container = android.widget.FrameLayout(this)
        val img = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.i_translate_float)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFF6B97EB.toInt())
            }
            elevation = dp(4).toFloat()
            setPadding(dp(11), dp(11), dp(11), dp(11))
            alpha = 0.7f
            // Not clickable: the container owns touch, otherwise the icon
            // swallows drags and only the thin ring around it can be dragged.
            isClickable = false
            isFocusable = false
        }
        container.addView(img, android.widget.FrameLayout.LayoutParams(dp(44), dp(44), android.view.Gravity.CENTER))
        val badge = android.widget.ImageView(this).apply {
            visibility = android.view.View.GONE
            isClickable = false
            isFocusable = false
        }
        container.addView(badge, android.widget.FrameLayout.LayoutParams(dp(17), dp(17),
            android.view.Gravity.BOTTOM or android.view.Gravity.END))
        translateBadge = badge
        b = container
        container.setOnClickListener { translate(fromBall = true) }
        var downX = 0f; var downY = 0f; var startTx = 0f; var startTy = 0f; var moved = false
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startTx = v.translationX; startTy = v.translationY
                    moved = false; v.alpha = 1f
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (kotlin.math.hypot(dx, dy) > dp(6)) moved = true
                    if (moved) { v.translationX = startTx + dx; v.translationY = startTy + dy }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                        v.translationX = startTx; v.translationY = startTy
                    } else if (!moved) {
                        v.performClick()
                    } else {
                        val parent = v.parent as? android.view.View
                        if (parent != null && parent.width > 0) {
                            val centerX = v.left + v.translationX + v.width / 2f
                            // Snap to nearest edge, half-hidden like the reference.
                            // Via snaps fully to the edge (left=0 or width-44),
                            // never half-hidden and never in the middle.
                            val snappedTx = if (centerX < parent.width / 2f) {
                                -(v.left - dp(6)).toFloat()
                            } else {
                                dp(6).toFloat()
                            }
                            // Keep the dropped vertical position, clamped inside the holder.
                            val maxTy = (parent.height - v.height - dp(90)).toFloat().coerceAtLeast(0f)
                            v.translationY = v.translationY.coerceIn(0f, maxTy)
                            v.animate().translationX(snappedTx).alpha(0.7f).setDuration(260)
                                .setInterpolator(android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start()
                            prefs.edit()
                                .putFloat("translate_tx", snappedTx)
                                .putFloat("translate_ty", v.translationY)
                                .apply()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        translateBtn = b
    }
    if (b.parent == null) {
        val lp = android.widget.FrameLayout.LayoutParams(
            dp(56), dp(56), android.view.Gravity.TOP or android.view.Gravity.END
        ).apply { setMargins(dp(10), dp(90), dp(10), dp(10)) }
        holder.addView(b, lp)
        b.translationX = prefs.prefFloat("translate_tx", dp(6).toFloat())
        b.translationY = prefs.prefFloat("translate_ty", (holder.height * 0.7f).coerceAtLeast(0f))
        b.alpha = 0.7f
    }
    b.bringToFront()
}

internal fun MainActivity.hideTranslateButton() {
    translateBadge?.clearAnimation()
    translateBadge?.visibility = android.view.View.GONE
    translateBtn?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
}
