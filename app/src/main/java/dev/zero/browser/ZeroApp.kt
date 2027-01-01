package dev.zero.browser

import android.app.Application
import android.content.SharedPreferences

class ZeroApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val p = zeroPrefs
        val legacy = p.all
        val cleanup = p.edit().remove("home_return_url").remove("mixed_content")
        // Old download headers could contain cookies and private referrers.
        legacy.keys.filter { it.startsWith("dl_h_") }.forEach { cleanup.remove(it) }
        (legacy["site_popups"] as? Boolean)?.let { cleanup.putString("site_popups", normalizePopups(it)) }
        cleanup.apply()
        // Migrate legacy preference types without overwriting an existing choice:
        // only convert a key in place, or seed the new key if it is absent.
        if (p.contains("undo") && legacy["undo"] !is Boolean) {
            p.edit().putBoolean("undo", p.prefBool("undo", false)).apply()
        }
        if (!p.contains("suggest_on")) {
            if (p.contains("suggest")) {
                p.edit().putBoolean("suggest_on", p.prefBool("suggest", true)).apply()
            }
        } else if (legacy["suggest_on"] !is Boolean) {
            p.edit().putBoolean("suggest_on", p.prefBool("suggest_on", true)).apply()
        }
        // Large values used to live in the main preferences file (see Settings.kt).
        movePref(p, scriptPrefs, "scripts")
        movePref(p, filterPrefs, "custom_filters")
        movePref(p, vaultPrefs, "password_vault")
        movePref(p, sessionPrefs, "tabs")
        SiteConfig.observe(p)
        if (scriptPrefs.contains("scripts")) BrowserIo.reads.execute { Scripts.load(this) }
        AdBlock.init(this)
        cleanPageFiles()
    }

    /** Copies a value to another file durably before removing the original, so a
     *  process death in between can neither lose nor corrupt it. */
    private fun movePref(from: SharedPreferences, to: SharedPreferences, key: String) {
        if (!from.contains(key)) return
        val editor = to.edit()
        when (val value = from.all[key]) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            else -> return
        }
        if (editor.commit()) from.edit().remove(key).commit()
    }
}
