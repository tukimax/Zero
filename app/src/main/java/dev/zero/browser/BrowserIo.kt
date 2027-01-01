package dev.zero.browser

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import java.net.IDN
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal object BrowserIo {
    val reads: ExecutorService = Executors.newFixedThreadPool(2)
    // History writes, clearing history and replacing saved pages must stay ordered.
    val writes: ExecutorService = Executors.newSingleThreadExecutor()
    val vault: ExecutorService = Executors.newSingleThreadExecutor()
    // Shared by translation (up to three parallel batches) and other requests.
    val network: ExecutorService = Executors.newFixedThreadPool(4)
}

internal fun <T> Activity.onIo(
    executor: ExecutorService = BrowserIo.reads,
    work: () -> T,
    failed: () -> Unit = {},
    ready: (T) -> Unit
): Future<*> = executor.submit {
    try {
        val value = work()
        if (!Thread.currentThread().isInterrupted) runOnUiThread {
            if (!isFinishing && !isDestroyed) ready(value)
        }
    } catch (e: Exception) {
        if (!Thread.currentThread().isInterrupted) {
            // Exceptions from providers and network clients may include sensitive URLs.
            ZLog.w("IO", "Operation failed: ${e.javaClass.simpleName}")
            runOnUiThread { if (!isFinishing && !isDestroyed) failed() }
        }
    }
}

internal const val IMPORT_LIMIT = 16 * 1024 * 1024
internal const val CSV_LIMIT = 4 * 1024 * 1024

internal class ExportLimitException : IOException()

/** Check the encoded size before opening a content provider in truncate mode. */
internal fun Context.exportDocument(uri: Uri, limit: Int = IMPORT_LIMIT, write: (Writer) -> Unit) {
    val bytes = object : ByteArrayOutputStream(8192) {
        override fun write(b: Int) {
            if (size() >= limit) throw ExportLimitException()
            super.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > limit - size()) throw ExportLimitException()
            super.write(b, off, len)
        }
    }
    bytes.bufferedWriter(Charsets.UTF_8).use(write)
    check(hasDocumentGrant(uri, write = true))
    checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { bytes.writeTo(it) }
}

internal fun InputStream.copyLimitedTo(output: OutputStream, limit: Int) {
    val buffer = ByteArray(16 * 1024)
    var remaining = limit
    while (true) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        val n = read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (n < 0) return
        if (n == 0) throw IOException("Empty input read")
        if (n > remaining) throw IOException("File exceeds the size limit")
        output.write(buffer, 0, n)
        remaining -= n
    }
}

internal fun InputStream.readLimited(limit: Int): ByteArray =
    ByteArrayOutputStream().also { copyLimitedTo(it, limit) }.toByteArray()

internal fun InputStream.readTextLimited(limit: Int = IMPORT_LIMIT): String {
    // Reject malformed UTF-8 before it can replace characters in imported logins.
    val bytes = object : ByteArrayOutputStream() {
        fun text() = buf.decodeToString(0, size(), throwOnInvalidSequence = true)
    }
    copyLimitedTo(bytes, limit)
    return bytes.text()
}

internal fun Context.documentInput(uri: Uri): InputStream {
    check(hasDocumentGrant(uri))
    return contentResolver.openInputStream(uri) ?: throw IOException("Document unavailable")
}

/** A page can change the value returned by injected JavaScript. Read only the
 * expected flat string array, without recursively building page-supplied objects. */
internal fun String.pageStrings(maxItems: Int, maxChars: Int): List<String> = JsonReader(reader()).use { json ->
    val values = ArrayList<String>()
    json.beginArray()
    while (json.hasNext()) {
        require(values.size < maxItems && json.peek() == JsonToken.STRING)
        val value = json.nextString()
        require(value.length <= maxChars)
        values.add(value)
    }
    json.endArray()
    require(json.peek() == JsonToken.END_DOCUMENT)
    values
}

internal fun Context.isExternalContent(uri: Uri): Boolean {
    if (uri.scheme != "content" || uri.toString().length > 32768) return false
    val raw = uri.encodedAuthority ?: return false
    val authority = raw.substringAfterLast('@')
    if (raw != authority && raw.substringBeforeLast('@').toIntOrNull() == null) return false
    return authority.isNotEmpty() && authority.all { it.isLetterOrDigit() || it in ".-_" } &&
        !authority.equals("$packageName.fileprovider", true)
}

/** Require the document grant even if unrelated app permissions also allow access. */
internal fun Context.hasDocumentGrant(uri: Uri, write: Boolean = false): Boolean {
    if (!isExternalContent(uri)) return false
    val flag = if (write) android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        else android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
    return try {
        checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(), flag) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: RuntimeException) { false }
}

/** Validate addresses which will be used directly, without a search fallback. */
internal fun webUri(text: String, httpsOnly: Boolean = false): Uri? {
    if (text.isEmpty() || text.length > 32768 || text.any {
        it <= ' ' || it == '\\' || it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
    }) return null
    val parsed = try { URI(text) } catch (_: Exception) { return null }
    if (parsed.scheme?.lowercase() != "https" && (httpsOnly || parsed.scheme?.lowercase() != "http")) return null
    val authority = parsed.rawAuthority ?: return null
    if (authority.isEmpty() || authority.length > 512 || '%' in authority || '@' in authority) return null
    // URI also accepts registry authorities. Require an unambiguous host and
    // optional decimal port before handing this to Android Uri or WebView.
    val literal = authority.startsWith('[')
    val host = if (literal) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    val suffix = authority.removePrefix(host)
    if (suffix.isNotEmpty() && (!suffix.startsWith(':') || suffix.length !in 2..6 ||
        !suffix.drop(1).all { it in '0'..'9' } || suffix.drop(1).toInt() !in 1..65535)) return null
    val ascii = when {
        literal -> if (parsed.host != null) host else return null
        host.any { it.code > 127 } -> try { IDN.toASCII(host) } catch (_: IllegalArgumentException) { return null }
        else -> host
    }
    if (!literal && (ascii.trimEnd('.').length !in 1..253 || ".." in ascii || ascii.startsWith('.') ||
            ascii.any { !it.isLetterOrDigit() && it !in "._-" } ||
            ascii.split('.').any { it.length > 63 })) return null
    val uri = Uri.parse(text).normalizeScheme()
    return if (host == ascii) uri else uri.buildUpon().encodedAuthority(ascii + suffix).build()
}

// Older versions of android.net.Uri can mistake the first colon of IPv6 for a port.
internal val Uri.webHost: String?
    get() = encodedAuthority?.takeIf { it.startsWith('[') && ']' in it }
        ?.let { it.substringBefore(']') + "]" } ?: host

internal val Uri.webPort: Int
    get() {
        val authority = encodedAuthority ?: return -1
        return if (authority.startsWith('[')) authority.substringAfter("]:", "").toIntOrNull() ?: -1
        else port
    }

internal fun Uri.isBrowserAsset() = webHost?.trimEnd('.').equals(ASSET_HOST, true)

internal fun siteUri(text: String, httpsOnly: Boolean = false): Uri? =
    webUri(text, httpsOnly)?.takeUnless { it.isBrowserAsset() }

internal fun Uri.sameWebOrigin(other: Uri): Boolean {
    fun portOf(uri: Uri) = uri.webPort.takeIf { it >= 0 } ?: if (uri.scheme == "https") 443 else 80
    val name = webHost ?: return false
    return scheme == other.scheme && name.equals(other.webHost, true) && portOf(this) == portOf(other)
}
