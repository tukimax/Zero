package dev.zero.browser

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebView

/** Only one system permission dialog may be outstanding for an Activity. */
internal class SitePermission(
    val owner: WebView,
    val code: Int,
    val request: PermissionRequest?,
    val cancel: () -> Unit
) {
    var dialog: AlertDialog? = null
    var finish: () -> Unit = {}
}

internal fun MainActivity.cancelSitePermission(w: WebView, alreadyCancelled: Boolean = false) {
    val pending = pendingPermission?.takeIf { it.owner === w } ?: return
    pendingPermission = null
    pending.dialog?.dismiss()
    if (!alreadyCancelled) pending.cancel()
}

private fun MainActivity.validOrigin(w: WebView, origin: String, navigation: Long): Boolean {
    if (!pageVisible || !isCurrent(w, navigation)) return false
    val tab = state(w)
    if (!tab.page || tab.insecure || tab.localPage || tab.failedNavigation ||
        w.url != tab.pageUrl || w.certificate == null) return false
    val page = siteUri(w.url.orEmpty(), httpsOnly = true) ?: return false
    val requester = siteUri(origin, httpsOnly = true) ?: return false
    return page.sameWebOrigin(requester)
}

internal fun MainActivity.requestSitePermission(
    w: WebView,
    origin: String,
    request: PermissionRequest? = null,
    location: GeolocationPermissions.Callback? = null
) {
    val navigation = state(w).navigation
    fun respond(resources: List<String>) {
        try {
            when {
                request == null -> location?.invoke(origin, resources.isNotEmpty(), false)
                resources.isEmpty() -> request.deny()
                else -> request.grant(resources.toTypedArray())
            }
        } catch (_: IllegalStateException) { /* The renderer already withdrew the request. */ }
    }
    if (!canPrompt(w, navigation) || !validOrigin(w, origin, navigation)) {
        respond(emptyList())
        return
    }
    val tab = state(w)
    val host = currentHostOf(w)
    val settings = SiteConfig.effective(this, host)
    val camera = PermissionRequest.RESOURCE_VIDEO_CAPTURE
    val microphone = PermissionRequest.RESOURCE_AUDIO_CAPTURE
    val drm = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
    val geo = "location"
    val wanted = if (request == null) listOf(geo) else request.resources.filter {
        it == camera || it == microphone || it == drm
    }.distinct()
    fun mode(resource: String): String = normalizeTri(when (resource) {
        camera -> settings.camera
        microphone -> settings.microphone
        drm -> settings.protectedMedia
        else -> settings.location
    })
    val allowed = wanted.filter { !tab.incognito && mode(it) == "Allow" }
    val ask = wanted.filter { it !in allowed && mode(it) != "Block" }
    if (allowed.isEmpty() && ask.isEmpty()) { respond(emptyList()); return }
    // Protected media needs no Android permission; granting it provisions the
    // device's DRM component.
    fun permissions(resource: String) = when (resource) {
        camera -> listOf(Manifest.permission.CAMERA)
        microphone -> listOf(Manifest.permission.RECORD_AUDIO)
        drm -> emptyList()
        else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    if (++permissionCode > 65535) permissionCode = 100
    val pending = SitePermission(w, permissionCode, request) { respond(emptyList()) }
    pendingPermission = pending
    fun approve(resources: List<String>) {
        if (pendingPermission !== pending) return
        if (!validOrigin(w, origin, navigation)) { cancelSitePermission(w); return }
        pending.finish = {
            if (pendingPermission === pending) {
                pendingPermission = null
                respond(if (validOrigin(w, origin, navigation)) {
                    resources.filter { permissions(it).isEmpty() || permissions(it).any(::granted) }
                } else emptyList())
            }
        }
        val missing = resources.filterNot { permissions(it).any(::granted) }
            .flatMap { permissions(it) }.distinct()
        if (missing.isEmpty()) pending.finish()
        else try {
            requestPermissions(missing.toTypedArray(), pending.code)
        } catch (_: Exception) { pending.finish() }
    }
    if (ask.isEmpty()) { approve(allowed); return }
    val names = ask.joinToString(" and ") {
        when (it) { camera -> "camera"; microphone -> "microphone"; drm -> "protected media (DRM)"; else -> "location" }
    }
    pending.dialog = AlertDialog.Builder(this).setTitle("Permission request")
        .setMessage("Allow $origin to use your $names?")
        .setPositiveButton("Allow") { _, _ -> approve(allowed + ask) }
        .setNegativeButton("Block") { _, _ -> approve(allowed) }
        .setOnCancelListener { approve(allowed) }.create()
    if (tab.incognito) pending.dialog?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    try { pending.dialog?.show() } catch (_: RuntimeException) { cancelSitePermission(w) }
}
