package dev.zero.browser

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONObject
import java.io.File
import java.util.UUID

// Upper bound for a file assembled from what a page holds in memory.
private const val MAX_PAGE_FILE_BYTES = 256L * 1024 * 1024
private const val MAX_DATA_URL_CHARS = 64 * 1024 * 1024
private const val PAGE_FILE_CHUNK = 512 * 1024
private val pageFileMime = Regex("[\\w.+-]+/[\\w.+-]+")
// How long a captured file may wait for its download before it is garbage.
private const val PAGE_FILE_TTL = 24 * 3600_000L

/** Bytes captured from a page before a download is queued.
 *  [lock] guards [bytes] and [failed]; chunk() writes on the WebView bridge thread. */
internal class PageFile(val file: File, val token: String = UUID.randomUUID().toString()) {
    val lock = Any()
    var bytes = 0L
    var failed = false
}

/**
 * A blob: URL only exists inside the page that created it, so WebView hands the
 * app an address it cannot open. The page reads the bytes and passes them
 * through this token-gated bridge. Nothing is saved until the user confirms the
 * download, exactly like any other file.
 */
internal class PageFileBridge(private val owner: MainActivity, private val w: ZeroWebView) {
    // JavascriptInterface methods run on the bridge thread. Reject an unknown
    // token there, before any UI work is queued.
    @JavascriptInterface
    fun chunk(token: String?, data: String?) {
        val file = w.tab.pageFile?.takeIf { it.token == token } ?: return
        if (data == null || data.length > PAGE_FILE_CHUNK * 2) return
        owner.writePageFileChunk(file, data)
    }

    @JavascriptInterface
    fun done(token: String?, name: String?, mime: String?, size: Long) {
        val file = w.tab.pageFile?.takeIf { it.token == token } ?: return
        owner.runOnUiThread { owner.confirmPageFile(w, file, name.orEmpty(), mime.orEmpty(), size) }
    }

    @JavascriptInterface
    fun fail(token: String?) {
        val file = w.tab.pageFile?.takeIf { it.token == token } ?: return
        owner.runOnUiThread { owner.discardPageFile(w, file, "Unable to read the file from the page") }
    }
}

private fun MainActivity.newPageFile(): PageFile? = try {
    val dir = File(cacheDir, "page-files").also { it.mkdirs() }
    PageFile(File(dir, "file_${UUID.randomUUID()}.part"))
} catch (_: Exception) { null }

/** Deletes abandoned captures from an earlier process. */
internal fun Context.cleanPageFiles() {
    val dir = File(cacheDir, "page-files")
    val cutoff = System.currentTimeMillis() - PAGE_FILE_TTL
    BrowserIo.reads.execute { dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() } }
}

internal fun MainActivity.writePageFileChunk(file: PageFile, data: String) {
    synchronized(file.lock) {
        if (file.failed) return
        try {
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            if (file.bytes + bytes.size > MAX_PAGE_FILE_BYTES) throw IllegalStateException("File too large")
            java.io.FileOutputStream(file.file, true).use { it.write(bytes) }
            file.bytes += bytes.size
        } catch (_: Exception) {
            file.failed = true
            file.file.delete()
        }
    }
}

internal fun MainActivity.discardPageFile(w: WebView, file: PageFile, message: String? = null) {
    synchronized(file.lock) {
        file.failed = true
        file.file.delete()
    }
    liveTab(w)?.takeIf { it.pageFile === file }?.pageFile = null
    if (message != null) toast(message)
}

/** The page reads the blob in slices so that even a large file never needs one
 *  huge string. The download attribute supplies the file name when present. */
private fun blobScript(url: String, token: String): String = """
(function(){try{
  var token=${JSONObject.quote(token)},url=${JSONObject.quote(url)},step=$PAGE_FILE_CHUNK,limit=$MAX_PAGE_FILE_BYTES;
  var B=window.ZeroPageFile;
  if(!B||!/^blob:/.test(url)||window.__zeroPageFileBusy)return false;
  var name='';
  var links=document.querySelectorAll('a[download][href^="blob:"]');
  for(var i=0;i<links.length;i++){if(links[i].href===url){name=links[i].getAttribute('download')||'';break;}}
  window.__zeroPageFileBusy=true;
  var finish=function(){window.__zeroPageFileBusy=false};
  // Fetch at once: pages often revoke the URL shortly after the click.
  fetch(url).then(function(r){if(!r.ok)throw new Error('http');return r.blob()}).then(function(b){
    if(b.size>limit)throw new Error('size');
    var offset=0;
    function next(){
      if(offset>=b.size){finish();B.done(token,name,b.type,offset);return;}
      var end=Math.min(b.size,offset+step);
      var reader=new FileReader();
      reader.onload=function(){
        var text=String(reader.result),comma=text.indexOf(',');
        offset=end;
        B.chunk(token,text.slice(comma+1));
        setTimeout(next,0);
      };
      reader.onerror=function(){finish();B.fail(token);};
      reader.readAsDataURL(b.slice(offset,end));
    }
    next();
  }).catch(function(){finish();B.fail(token);});
  return true;
}catch(e){return false}})()
""".trimIndent()

internal fun MainActivity.startBlobDownload(w: ZeroWebView, url: String) {
    val tab = w.tab
    if (!canPrompt(w, tab.navigation) || !tab.page || tab.localPage || tab.failedNavigation || tab.pageFile != null) return
    val file = newPageFile() ?: return
    tab.pageFile = file
    val started = try {
        w.evaluateJavascript(blobScript(url, file.token)) { result ->
            if (liveTab(w)?.pageFile === file && result != "true") discardPageFile(w, file, "Unable to read the file from the page")
        }; true
    } catch (_: RuntimeException) { false }
    if (!started) discardPageFile(w, file, "Unable to read the file from the page")
}

/** A data: URL already carries its bytes, so no page script is needed. */
internal fun MainActivity.startDataDownload(w: ZeroWebView, url: String) {
    val tab = w.tab
    if (!canPrompt(w, tab.navigation) || !tab.page || tab.localPage || tab.failedNavigation || tab.pageFile != null ||
        url.length > MAX_DATA_URL_CHARS) return
    val comma = url.indexOf(',')
    if (comma < 5) return
    val parts = url.substring(5, comma).split(';')
    val type = parts.firstOrNull()?.lowercase()?.takeIf { it.matches(pageFileMime) }
    val file = newPageFile() ?: return
    tab.pageFile = file
    onIo(BrowserIo.writes, work = {
        val payload = url.substring(comma + 1)
        val bytes = if ("base64" in parts) Base64.decode(payload, Base64.NO_WRAP)
            else Uri.decode(payload).toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_PAGE_FILE_BYTES) throw IllegalStateException("Unsupported file size")
        synchronized(file.lock) {
            file.file.writeBytes(bytes)
            file.bytes = bytes.size.toLong()
        }
        bytes.size.toLong()
    }, failed = { discardPageFile(w, file, "Unable to read the file from the page") }) { size ->
        confirmPageFile(w, file, "", type.orEmpty(), size)
    }
}

/** Same confirmation as any other download: the name is editable, the size and
 *  origin are shown, and only then is the file queued for the download service. */
internal fun MainActivity.confirmPageFile(w: ZeroWebView, file: PageFile, hint: String, mime: String, size: Long) {
    val tab = liveTab(w) ?: return
    if (tab.pageFile !== file) return
    synchronized(file.lock) {
        if (file.failed || file.bytes != size || size !in 1..MAX_PAGE_FILE_BYTES) {
            discardPageFile(w, file, "Unable to read the file from the page")
            return
        }
    }
    val page = siteUri(tab.pageUrl) ?: run { discardPageFile(w, file); return }
    val type = mime.lowercase().takeIf { it.length <= 256 && it.matches(pageFileMime) }
    val extension = type?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
    val name = Downloads.sanitizeName(hint.trim().ifEmpty { "download" + (extension?.let { ".$it" } ?: ".bin") })
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(4), dp(22), dp(2)) }
    val nameInput = EditText(this).apply {
        setText(name); setSingleLine(); textSize = 14.5f; background = null; setPadding(0, dp(8), 0, dp(8))
    }
    box.addView(nameInput, -1, -2)
    box.addView(View(this).apply { setBackgroundColor(0xFFDDDDDD.toInt()) }, -1, dp(1))
    box.addView(label("File size: ${fmtDownloadSize(size)}", 12.5f).apply {
        setTextColor(0xFF888888.toInt()); setPadding(0, dp(10), 0, dp(4))
    })
    box.addView(label("From: ${page.scheme}://${page.authority}", 13f))
    if (tab.incognito) box.addView(label("The file and its name will remain in Downloads.", 13f))
    val dialog = showWebPrompt(w, AlertDialog.Builder(this)
        .setTitle("Would you like to download this file?").setView(box), "OK", "Cancel") { accepted ->
        if (!accepted || tab.pageFile !== file) { discardPageFile(w, file); return@showWebPrompt }
        val finalName = Downloads.sanitizeName(nameInput.text.toString().trim().ifEmpty { name })
        tab.pageFile = null
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7) } catch (_: RuntimeException) {}
        }
        // The download worker takes ownership of the file and deletes it after copying.
        onIo(BrowserIo.writes, work = { Downloads.enqueue(applicationContext, "", finalName, type, localFile = file.file) },
            failed = { discardPageFile(w, file); toast("Unable to start download. Check the download folder.") }) {
            showStartingDownload()
        }
    }
    if (dialog == null) { discardPageFile(w, file); return }
    dialog.window?.setBackgroundDrawable(round(-1, 24))
}
