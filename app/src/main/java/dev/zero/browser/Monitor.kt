package dev.zero.browser

import android.net.Uri

data class NetEntry(
    val time: Long,
    val url: String,
    val method: String,
    val type: String,
    val blocked: Boolean,
    val page: String
)

data class SniffEntry(
    val time: Long,
    val url: String,
    val mime: String,
    val page: String
)

object NetLog {
    private val items = ArrayDeque<NetEntry>()
    private const val MAX = 800

    @Synchronized
    fun add(entry: NetEntry) {
        items.addFirst(entry)
        while (items.size > MAX) items.removeLast()
    }

    @Synchronized
    fun all(): List<NetEntry> = items.toList()

    @Synchronized
    fun clear() = items.clear()
}

object Sniffer {
    private val items = ArrayDeque<SniffEntry>()
    private const val MAX = 200
    private val mediaExts = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "avi", "flv", "3gp",
        "m3u8", "mpd", "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac"
    )

    fun mediaMime(url: String, mime: String): Boolean {
        val m = mime.lowercase()
        if (m.startsWith("video/") || m.startsWith("audio/") ||
            m.contains("mpegurl") || m.contains("dash+xml")) return true
        val path = try { Uri.parse(url).path ?: "" } catch (_: Exception) { url }
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in mediaExts
    }

    @Synchronized
    fun add(url: String, mime: String, page: String): Boolean {
        if (url.startsWith("data:") || url.startsWith("blob:")) return false
        if (items.any { it.url == url }) return false
        items.addFirst(SniffEntry(System.currentTimeMillis(), url, mime, page))
        while (items.size > MAX) items.removeLast()
        return true
    }

    @Synchronized
    fun list(): List<SniffEntry> = items.toList()

    @Synchronized
    fun clear() = items.clear()
}
