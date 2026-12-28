package dev.zero.browser

import android.util.Log

/** Small logging facade so swallowed errors are always visible in logcat. */
object ZLog {
    private const val PREFIX = "Zero/"

    fun w(tag: String, message: String, t: Throwable? = null) {
        if (t != null) Log.w(PREFIX + tag, message, t) else Log.w(PREFIX + tag, message)
    }

    fun e(tag: String, message: String, t: Throwable? = null) {
        if (t != null) Log.e(PREFIX + tag, message, t) else Log.e(PREFIX + tag, message)
    }
}
