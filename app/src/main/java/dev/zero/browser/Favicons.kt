package dev.zero.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.LruCache
import android.widget.ImageView
import java.io.File

/** Site icons, one PNG per host. */
private const val MAX_ICON_PX = 128
private const val MAX_ICON_BYTES = 512 * 1024
private val faviconCache = object : LruCache<String, Bitmap>(3 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}
private val invalidHostChars = Regex("[^a-z0-9.-]")
private val iconGeneration = java.util.concurrent.atomic.AtomicLong()

internal fun trimFaviconCache() = faviconCache.evictAll()

/** Inspect and decode the same bounded input, even for a changing content provider. */
internal fun decodeIcon(bytes: ByteArray, maximum: Int = 512): Bitmap? {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    if (info.outWidth !in 1..32768 || info.outHeight !in 1..32768 ||
        info.outWidth.toLong() * info.outHeight > 128_000_000L || maximum <= 0) return null
    var sample = 1
    while (maxOf(info.outWidth, info.outHeight) / sample > maximum) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun Context.faviconFile(url: String): File? {
    val host = Uri.parse(url).webHost?.lowercase()?.replace(invalidHostChars, "_") ?: return null
    if (host.length !in 1..240 || host.startsWith("fav_")) return null
    return File(File(filesDir, "icons"), "$host.png")
}

fun Context.saveFavicon(url: String, icon: Bitmap) {
    // Downscale/copy on the caller thread (the source bitmap may be recycled
    // by the WebView), then write to disk in the background.
    val copy = try {
        val scale = MAX_ICON_PX.toFloat() / maxOf(icon.width, icon.height)
        if (scale < 1f) {
            Bitmap.createScaledBitmap(
                icon,
                maxOf(1, (icon.width * scale).toInt()),
                maxOf(1, (icon.height * scale).toInt()),
                true
            )
        } else {
            icon.copy(Bitmap.Config.ARGB_8888, false) ?: return
        }
    } catch (err: Exception) {
        ZLog.w("Favicons", "Cannot copy icon", err)
        return
    }
    val file = faviconFile(url) ?: run { copy.recycle(); return }
    val generation = iconGeneration.get()
    faviconCache.put(file.name, copy)
    BrowserIo.writes.execute {
        try {
            if (generation != iconGeneration.get() || faviconCache.get(file.name) !== copy) return@execute
            file.parentFile?.mkdirs()
            file.outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (err: Exception) {
            ZLog.w("Favicons", "Cannot save icon", err)
        }
    }
}

fun Context.favicon(url: String): Bitmap? {
    val file = faviconFile(url) ?: return null
    val generation = iconGeneration.get()
    faviconCache.get(file.name)?.let { return it }
    if (file.length() !in 1..MAX_ICON_BYTES) return null
    return try {
        decodeIcon(file.inputStream().use { it.readLimited(MAX_ICON_BYTES) }, MAX_ICON_PX)
            ?.also {
                synchronized(faviconCache) {
                    if (iconGeneration.get() == generation && faviconCache.get(file.name) == null) faviconCache.put(file.name, it)
                }
            }
    } catch (err: Exception) {
        ZLog.w("Favicons", "Cannot decode icon", err)
        null
    }
}

internal fun ImageView.bindFavicon(url: String?, placeholder: Int) {
    tag = url
    setImageResource(placeholder)
    val file = url?.let { context.faviconFile(it) } ?: return
    faviconCache.get(file.name)?.let { setImageBitmap(it); return }
    val app = context.applicationContext
    val target = java.lang.ref.WeakReference(this)
    BrowserIo.reads.execute {
        val icon = app.favicon(url) ?: return@execute
        target.get()?.post { target.get()?.takeIf { it.tag == url }?.setImageBitmap(icon) }
    }
}

private fun File.iconData(): String? = try {
    if (length() !in 1..MAX_ICON_BYTES) null else
        "data:image/png;base64," + Base64.encodeToString(inputStream().use { it.readLimited(MAX_ICON_BYTES) }, Base64.NO_WRAP)
} catch (_: Exception) { null }

fun Context.faviconData(url: String): String? =
    faviconFile(url)?.iconData()

/** User-chosen icon for one homepage favorite, stored per bookmark id. */
private fun Context.favoriteIconFile(id: Long): File =
    File(File(filesDir, "icons").apply { mkdirs() }, "fav_$id.png")

fun Context.saveFavoriteIcon(id: Long, icon: Bitmap) {
    val copy = try {
        val scale = 256f / maxOf(icon.width, icon.height)
        if (scale < 1f) Bitmap.createScaledBitmap(
            icon, maxOf(1, (icon.width * scale).toInt()),
            maxOf(1, (icon.height * scale).toInt()), true)
        else icon.copy(Bitmap.Config.ARGB_8888, false) ?: return
    } catch (_: Exception) { return }
    try { favoriteIconFile(id).outputStream().use { check(copy.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
    finally { copy.recycle() }
}

fun Context.favoriteIcon(id: Long): Bitmap? {
    val file = favoriteIconFile(id).takeIf { it.exists() && it.length() in 1..MAX_ICON_BYTES } ?: return null
    return try { decodeIcon(file.inputStream().use { it.readLimited(MAX_ICON_BYTES) }, 256) } catch (_: Exception) { null }
}

fun Context.favoriteIconData(id: Long): String? =
    favoriteIconFile(id).iconData()

internal fun Context.clearWebsiteIcons(includeFavorites: Boolean = false) {
    synchronized(faviconCache) {
        iconGeneration.incrementAndGet()
        faviconCache.evictAll()
    }
    var failed = false
    File(filesDir, "icons").listFiles()?.forEach {
        if ((includeFavorites || !it.name.startsWith("fav_")) && !it.delete() && it.exists()) failed = true
    }
    check(!failed)
}

fun Context.deleteFavoriteIcon(id: Long) {
    try { favoriteIconFile(id).delete() } catch (_: Exception) {}
}
