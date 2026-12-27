package dev.zero.browser

import android.app.Application

class ZeroApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val p = zeroPrefs
        // Migrate the legacy int preference "undo" to a boolean preference.
        try {
            p.getBoolean("undo", false)
        } catch (_: ClassCastException) {
            val v = try { p.getInt("undo", 0) } catch (_: Exception) { 0 }
            p.edit().putBoolean("undo", v != 0).apply()
        }
        // Sync legacy search suggestion key if needed.
        if (!p.contains("suggest_on") && p.contains("suggest")) {
            val on = try { p.getInt("suggest", 1) != 0 } catch (_: Exception) { true }
            p.edit().putBoolean("suggest_on", on).apply()
        }
        AdBlock.init(this)
    }
}
