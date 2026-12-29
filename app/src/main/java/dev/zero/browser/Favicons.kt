package dev.zero.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.File

/** Site icons, one PNG per host. */
private fun Context.faviconFile(url: String): File? {
    val host = Uri.parse(url).host?.lowercase()?.replace(Regex("[^a-z0-9.-]"), "_") ?: return null
    return File(File(filesDir, "icons").apply { mkdirs() }, "$host.png")
}

fun Context.saveFavicon(url: String, icon: Bitmap) {
    try { faviconFile(url)?.outputStream()?.use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    catch (err: Exception) { ZLog.w("Favicons", "Cannot save icon", err) }
}

fun Context.favicon(url: String): Bitmap? =
    faviconFile(url)?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

fun Context.faviconData(url: String): String? = faviconFile(url)?.takeIf { it.exists() }?.let {
    "data:image/png;base64," + Base64.encodeToString(it.readBytes(), Base64.NO_WRAP)
}
