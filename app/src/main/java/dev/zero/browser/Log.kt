package dev.zero.browser

import android.util.Log

/** Provider and WebView exception text can contain URLs, paths or secrets. */
object ZLog {
    private const val PREFIX = "Zero/"

    fun w(tag: String, message: String, t: Throwable? = null) {
        Log.w(PREFIX + tag, if (t == null) message else "$message (${t.javaClass.simpleName})")
    }

    fun e(tag: String, message: String, t: Throwable? = null) {
        Log.e(PREFIX + tag, if (t == null) message else "$message (${t.javaClass.simpleName})")
    }
}
