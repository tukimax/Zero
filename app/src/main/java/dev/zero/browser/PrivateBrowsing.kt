package dev.zero.browser

import android.content.Context
import android.webkit.CookieManager
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/** Profile names are never reused across sessions. Called on the UI thread. */
internal object PrivateBrowsing {
    private const val PREFIX = "zero_incognito"
    private var initialized = false
    private val profiles = mutableMapOf<Pair<Boolean, Boolean>, Profile>()
    val activeProfiles get() = profiles.values.toList()

    fun initialize() {
        if (initialized || !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        initialized = true
        // A process can die without onDestroy. Delete abandoned profiles before
        // anything loads them into memory, including the legacy fixed-name one.
        try {
            val store = ProfileStore.getInstance()
            for (name in store.allProfileNames.toList()) {
                if (name == PREFIX || name.startsWith("${PREFIX}_")) remove(name)
            }
        } catch (e: Exception) { ZLog.w("Private", "Profile cleanup unavailable", e) }
    }

    private fun remove(name: String) {
        try {
            ProfileStore.getInstance().deleteProfile(name)
        } catch (_: IllegalStateException) {
            // A loaded profile may only be deletable in a fresh process.
        } catch (e: Exception) { ZLog.w("Private", "Could not delete private profile", e) }
    }

    fun attach(w: ZeroWebView): Boolean {
        val key = w.tab.incognito to w.noCookies
        if (!key.first && !key.second) return true
        return try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return false
            val name = profiles[key]?.name ?: "${PREFIX}_${UUID.randomUUID()}"
            WebViewCompat.setProfile(w, name)
            val isolated = WebViewCompat.getProfile(w)
            check(isolated.name == name)
            if (profiles[key] == null) {
                isolated.cookieManager.setAcceptCookie(!w.noCookies && w.context.zeroPrefs.prefBool("site_cookies", true))
                profiles[key] = isolated
            }
            true
        } catch (e: Exception) {
            ZLog.w("Private", "Cannot isolate this tab", e)
            false
        }
    }

    fun applyCookiePolicy(context: Context) {
        val allow = context.zeroPrefs.prefBool("site_cookies", true)
        CookieManager.getInstance().setAcceptCookie(allow)
        profiles.forEach { (key, profile) -> profile.cookieManager.setAcceptCookie(allow && !key.second) }
    }

    fun end(includeRegular: Boolean = false) {
        Downloads.endPrivateSession()
        SiteConfig.invalidateCache()
        profiles.keys.filter { it.first || includeRegular }.forEach { key ->
            profiles.remove(key)?.let { clear(it) }
        }
    }

    private fun clear(old: Profile) {
        val name = old.name
        try { old.webStorage.deleteAllData() } catch (e: Exception) { ZLog.w("Private", "Storage cleanup failed", e) }
        try { old.geolocationPermissions.clearAll() } catch (e: Exception) { ZLog.w("Private", "Location cleanup failed", e) }
        try {
            old.cookieManager.removeAllCookies { remove(name) }
        } catch (_: Exception) { remove(name) }
    }
}
