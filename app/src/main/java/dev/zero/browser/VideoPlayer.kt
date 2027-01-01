package dev.zero.browser

import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

/** Keep taps and native player controls working until a gesture takes ownership. */
internal class VideoFrame(context: android.content.Context) : FrameLayout(context) {
    var gestures: ((MotionEvent) -> Boolean)? = null
    var cleanup: (() -> Unit)? = null
    var locked = false
    var chrome: android.widget.RelativeLayout? = null
    var toggleChrome: (() -> Unit)? = null
    private var claimed = false
    private var passThrough = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val listener = gestures ?: return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            claimed = false
            val controls = chrome
            passThrough = !locked && event.y > height - context.dp(64)
            if (controls != null && controls.visibility == VISIBLE) {
                for (i in 0 until controls.childCount) {
                    val button = controls.getChildAt(i)
                    if (button.isClickable && button.visibility == VISIBLE &&
                        event.x >= button.left && event.x < button.right &&
                        event.y >= button.top && event.y < button.bottom) passThrough = true
                }
            }
        }
        if (passThrough) return super.dispatchTouchEvent(event)
        if (locked) return true
        if (listener(event) && !claimed) {
            claimed = true
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        }
        if (!claimed) super.dispatchTouchEvent(event)
        return true
    }
}

internal fun MainActivity.attachVideoGestures(container: VideoFrame) {
    if (!isInPictureInPictureMode) applyOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
    if (!prefs.prefBool("video_gestures", true)) return
    val originalBrightness = window.attributes.screenBrightness
    val label = TextView(this).apply {
        setTextColor(-1); textSize = 16f; gravity = Gravity.CENTER
        background = round(0xAA000000.toInt(), 12)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        visibility = View.GONE
    }
    container.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    val audio = getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager
    var downX = 0f; var downY = 0f; var downAt = 0L
    var mode = 0 // 1 seek, 2 brightness, 3 volume, 4 hold-speed
    var startBrightness = 0f; var startVolume = 0; var seekSeconds = 0.0
    var lastTapAt = 0L; var lastTapX = 0f
    val holdRunnable = Runnable {
        if (videoContainer === container && container.isAttachedToWindow && mode == 0 &&
            !container.locked && !isInPictureInPictureMode && prefs.prefBool("video_gesture_hold", true)) {
            mode = 4
            videoJs("v.__zeroSpeed=v.playbackRate;v.playbackRate=2")
            label.text = "Playing at increased speed\n2X"
            label.visibility = View.VISIBLE
        }
    }
    fun showLabel(text: String) { label.text = text; label.visibility = View.VISIBLE }
    val hideLabel = Runnable { if (mode == 0) label.visibility = View.GONE }
    fun restoreSpeed() = videoJs("if(v.__zeroSpeed!==undefined){v.playbackRate=v.__zeroSpeed;delete v.__zeroSpeed}")
    val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    container.cleanup = {
        container.removeCallbacks(holdRunnable)
        label.removeCallbacks(hideLabel)
        if (mode == 4) restoreSpeed()
        mode = 0
        window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
    }
    container.gestures = { e ->
        val w = container.width.coerceAtLeast(1).toFloat()
        val h = container.height.coerceAtLeast(1).toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downAt = e.eventTime; mode = 0
                startBrightness = window.attributes.screenBrightness.let { if (it < 0) 0.5f else it }
                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                container.postDelayed(holdRunnable, 500)
                false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                container.removeCallbacks(holdRunnable)
                if (mode == 4) restoreSpeed()
                mode = -1
                false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX; val dy = e.y - downY
                if (mode == 0 && hypot(dx, dy) > dp(24)) {
                    container.removeCallbacks(holdRunnable)
                    mode = when {
                        abs(dx) > abs(dy) -> if (prefs.prefBool("video_gesture_seek", true)) 1 else -1
                        downX < w / 2 -> if (prefs.prefBool("video_gesture_brightness", true)) 2 else -1
                        else -> if (prefs.prefBool("video_gesture_volume", true)) 3 else -1
                    }
                }
                when (mode) {
                    1 -> {
                        seekSeconds = dx / w * 120.0
                        val s = abs(seekSeconds).toInt()
                        showLabel("Swipe to seek\n${if (seekSeconds >= 0) "+" else "-"}%02d:%02d".format(s / 60, s % 60))
                    }
                    2 -> {
                        val b = (startBrightness - dy / h).coerceIn(0.01f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = b }
                        showLabel("Adjust brightness\n${(b * 100).toInt()}%")
                    }
                    3 -> {
                        val vol = (startVolume - dy / h * maxVolume).toInt().coerceIn(0, maxVolume)
                        try {
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
                            showLabel("Adjust volume\n${vol * 100 / maxVolume}%")
                        } catch (_: SecurityException) { showLabel("Volume control unavailable") }
                    }
                }
                mode > 0
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                container.removeCallbacks(holdRunnable)
                val released = e.actionMasked == MotionEvent.ACTION_UP
                var consumed = mode > 0
                when (mode) {
                    1 -> if (released) videoJs("v.currentTime=Math.max(0,v.currentTime+($seekSeconds))")
                    4 -> restoreSpeed()
                    0 -> if (released) {
                        val now = e.eventTime
                        if (now - downAt < 250 && hypot(e.x - downX, e.y - downY) < dp(24)) {
                            if (lastTapAt > 0 && now - lastTapAt < 350 && abs(e.x - lastTapX) < w / 3 &&
                                prefs.prefBool("video_gesture_seek", true)) {
                                val delta = if (e.x < w / 2) -10 else 10
                                videoJs("v.currentTime=Math.max(0,v.currentTime+($delta))")
                                showLabel(if (delta > 0) "+10s" else "-10s")
                                lastTapAt = 0
                                consumed = true
                            } else { lastTapAt = now; lastTapX = e.x; container.toggleChrome?.invoke() }
                        }
                    }
                }
                mode = 0
                label.removeCallbacks(hideLabel)
                label.postDelayed(hideLabel, 500)
                consumed
            }
            else -> false
        }
    }
    attachVideoChrome(container)
}

internal fun MainActivity.videoJs(code: String) {
    try {
        val owner = currentWebForVideo ?: return
        if (currentWebOrNull() !== owner) return
        owner.evaluateJavascript(
            "(function(){var f=document.fullscreenElement;var v=f&&f.tagName==='VIDEO'?f:(f||document).querySelector('video');if(v){$code}})()", null)
    } catch (_: Exception) {}
}

internal fun MainActivity.detachVideoGestures() {
    videoContainer?.apply {
        cleanup?.invoke()
        gestures = null
        cleanup = null
        toggleChrome = null
    }
    if (!isFinishing && !isDestroyed) applyOrientation()
}

private fun MainActivity.attachVideoChrome(container: VideoFrame) {
    val chrome = android.widget.RelativeLayout(this).apply {
        visibility = View.GONE; layoutDirection = View.LAYOUT_DIRECTION_LTR
    }
    val title = TextView(this).apply {
        id = View.generateViewId()
        text = web.title ?: ""; setTextColor(-1); textSize = 14f; maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    chrome.addView(title, android.widget.RelativeLayout.LayoutParams(-1, -2).apply {
        rightMargin = dp(56)
    })
    fun sideIcon(res: Int, desc: String, action: () -> Unit): android.widget.ImageView {
        return android.widget.ImageView(this).apply {
            id = View.generateViewId()
            setImageResource(res); setColorFilter(-1)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = desc
            setOnClickListener { action() }
        }
    }
    fun sideParams(right: Boolean): android.widget.RelativeLayout.LayoutParams {
        return android.widget.RelativeLayout.LayoutParams(dp(40), dp(40)).apply {
            leftMargin = dp(16); rightMargin = dp(16)
            topMargin = dp(8); bottomMargin = dp(8)
            if (right) addRule(android.widget.RelativeLayout.ALIGN_PARENT_RIGHT)
            else addRule(android.widget.RelativeLayout.ALIGN_PARENT_LEFT)
        }
    }
    val hide = Runnable { if (!container.locked) chrome.visibility = View.GONE }
    val lock = sideIcon(R.drawable.i_lock, "Lock") {
        container.locked = !container.locked
        chrome.removeCallbacks(hide)
        if (!container.locked) chrome.postDelayed(hide, 4000)
        toast(if (container.locked) "Screen locked" else "Screen unlocked")
    }
    chrome.addView(lock, sideParams(true).apply {
        addRule(android.widget.RelativeLayout.CENTER_VERTICAL)
    })
    val orientation = sideIcon(R.drawable.i_rotate, "Orientation") {
        val options = arrayOf("Auto", "Landscape", "Portrait", "System")
        val dialog = android.app.AlertDialog.Builder(this).setItems(options) { _, which ->
            if (videoContainer !== container) return@setItems
            applyOrientation(when (which) {
                1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                3 -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            })
        }.create()
        showTabDialog(web, dialog)
    }
    chrome.addView(orientation, sideParams(true).apply {
        addRule(android.widget.RelativeLayout.BELOW, lock.id)
    })
    val center = View(this).apply { id = View.generateViewId() }
    chrome.addView(center, android.widget.RelativeLayout.LayoutParams(0, 0).apply {
        addRule(android.widget.RelativeLayout.CENTER_VERTICAL)
    })
    val gestures = sideIcon(R.drawable.i_hand, "Video player gestures") {
        val items = arrayOf("Adjust volume", "Adjust brightness", "Swipe to seek", "Hold to speed up")
        val keys = arrayOf("video_gesture_volume", "video_gesture_brightness", "video_gesture_seek", "video_gesture_hold")
        val checked = BooleanArray(items.size) { prefs.prefBool(keys[it], true) }
        val dialog = android.app.AlertDialog.Builder(this).setTitle("Video player gestures")
            .setMultiChoiceItems(items, checked) { _, which, isChecked ->
                if (videoContainer === container) prefs.edit().putBoolean(keys[which], isChecked).apply()
            }.setPositiveButton("OK", null).create()
        showTabDialog(web, dialog)
    }
    chrome.addView(gestures, sideParams(false).apply {
        addRule(android.widget.RelativeLayout.ABOVE, center.id)
    })
    val pip = sideIcon(R.drawable.i_pip, "Picture in picture") {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                if (!enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().build()))
                    toast("Picture in picture not available")
            } else {
                @Suppress("DEPRECATION")
                enterPictureInPictureMode()
            }
        } catch (_: Exception) { toast("Picture in picture not available") }
    }
    if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE))
        pip.visibility = View.GONE
    chrome.addView(pip, sideParams(false).apply {
        addRule(android.widget.RelativeLayout.BELOW, center.id)
    })
    container.addView(chrome, FrameLayout.LayoutParams(-1, -1))
    container.chrome = chrome
    val cleanup = container.cleanup
    container.cleanup = { chrome.removeCallbacks(hide); cleanup?.invoke() }
    container.toggleChrome = {
        chrome.visibility = if (chrome.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        chrome.removeCallbacks(hide)
        if (chrome.visibility == View.VISIBLE) chrome.postDelayed(hide, 4000)
    }
}
