package dev.zero.browser

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Credential(
    val id: Long,
    val site: String,
    val username: String,
    val password: String,
    val note: String = ""
)

/** Display a single line without allowing a supplied username to reorder a prompt. */
internal fun loginLabel(username: String): String = username.take(256)
    .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it == '\u2028' || it == '\u2029' }
    .ifBlank { "(none)" }

object PasswordVault {
    private const val KEY = "password_vault"
    private const val ALIAS = "zero_vault_key"
    private const val MAX_CSV_RECORDS = 50000

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    } catch (_: Exception) { null }

    private fun decrypt(stored: String): String? = try {
        val parts = stored.split(":")
        if (parts.size != 2) null else {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        }
    } catch (_: Exception) { null }

    /** Retain a non-standard port so an unrelated service cannot receive a login. */
    fun normalizeSite(site: String): String {
        val v = site.trim().removePrefix("*.")
        val uri = siteUri(if (v.contains("://")) v else "https://$v") ?: return ""
        val host = uri.webHost?.lowercase()?.takeIf { it.isNotBlank() } ?: return ""
        val port = uri.webPort
        return if (port < 0 || port == 443 || (uri.scheme == "http" && port == 80)) host else "$host:$port"
    }

    /** null = stored vault exists but cannot be decrypted/parsed. Callers that
     *  write must refuse, so a key problem never wipes saved passwords. */
    private fun loadOrNull(c: Context): MutableList<Credential>? {
        val raw = try { c.vaultPrefs.getString(KEY, null) } catch (_: Exception) { return null }
            ?: return mutableListOf()
        val json = decrypt(raw) ?: return null
        return try {
            val arr = JSONArray(json)
            val out = mutableListOf<Credential>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Credential(o.optLong("id", System.nanoTime() + i),
                    normalizeSite(o.optString("site", "")), o.optString("username", ""),
                    o.optString("password", ""), o.optString("note", "")))
            }
            out
        } catch (err: Exception) {
            ZLog.w("PasswordVault", "Error in load", err)
            null
        }
    }

    /** A cheap check that runs before looking for a login form on every page. */
    fun exists(c: Context): Boolean = c.vaultPrefs.contains(KEY)

    fun load(c: Context): List<Credential> = checkNotNull(loadOrNull(c)) { "Password vault is unavailable" }

    /** Called only after a successful read on the serialized vault executor. */
    private fun save(c: Context, list: List<Credential>): Boolean {
        val arr = JSONArray()
        list.forEach { x ->
            arr.put(JSONObject().apply {
                put("id", x.id); put("site", x.site); put("username", x.username)
                put("password", x.password); put("note", x.note)
            })
        }
        val enc = encrypt(arr.toString()) ?: return false
        return try {
            c.vaultPrefs.edit().putString(KEY, enc).commit()
        } catch (_: Exception) { false }
    }

    private fun validLogin(host: String, user: String, pass: String, note: String) =
        host.isNotEmpty() && user.length <= 4096 && pass.length in 1..16384 && note.length <= 65536

    fun add(c: Context, site: String, username: String, password: String, note: String = ""): Long {
        val host = normalizeSite(site)
        if (!validLogin(host, username, password, note)) return -1L
        val list = loadOrNull(c) ?: return -1L
        val id = maxOf(System.currentTimeMillis(), (list.maxOfOrNull { it.id } ?: 0L) + 1)
        list.removeAll { it.site.equals(host, true) && it.username == username }
        list.add(Credential(id, host, username, password, note))
        return if (save(c, list)) id else -1L
    }

    fun remove(c: Context, id: Long): Boolean {
        val list = loadOrNull(c) ?: return false
        if (!list.removeAll { it.id == id }) return false
        return save(c, list)
    }

    fun update(c: Context, cred: Credential): Boolean {
        val list = loadOrNull(c) ?: return false
        val normalized = cred.copy(site = normalizeSite(cred.site))
        val idx = list.indexOfFirst { it.id == cred.id }
        if (idx < 0 || !validLogin(normalized.site, cred.username, cred.password, cred.note)) return false
        if (list.any { it.id != cred.id && it.site == normalized.site && it.username == cred.username }) return false
        list[idx] = normalized
        return save(c, list)
    }

    /** Exact host match only: a credential for example.com is not offered on
     *  subdomains or lookalike hosts. */
    fun forHost(c: Context, host: String): List<Credential> {
        val h = normalizeSite(host)
        if (h.isEmpty()) return emptyList()
        return load(c).filter { it.site.equals(h, true) }
    }

    fun neverSave(c: Context): MutableList<String> =
        c.zeroPrefs.prefString("never_save_sites", "").lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

    fun setNeverSave(c: Context, list: List<String>) {
        c.zeroPrefs.edit().putString("never_save_sites", list.joinToString("\n")).apply()
    }

    fun isNeverSave(c: Context, host: String): Boolean {
        if (host.isEmpty()) return true
        val name = if (':' in host) siteUri("https://$host")?.webHost ?: return true else host
        for (s in neverSave(c)) {
            val p = normalizeSite(s.trimStart('*', '.'))
            if (p.isEmpty()) continue
            if (host.equals(p, true) || host.endsWith(".$p", true) ||
                name.equals(p, true) || name.endsWith(".$p", true)) return true
        }
        return false
    }

    /** CSV helper: site,username,password,note */
    fun exportCsv(c: Context, output: java.io.Writer) {
        val logins = load(c)
        if (logins.size >= MAX_CSV_RECORDS) throw ExportLimitException() // Include the header.
        output.write("site,username,password,note\n")
        for (x in logins) {
            output.append(csv(x.site)).append(',').append(csv(x.username)).append(',')
                .append(csv(x.password)).append(',').append(csv(x.note)).append('\n')
        }
    }

    fun importCsv(c: Context, text: String): Int {
        require(text.length <= CSV_LIMIT)
        val records = parseCsvRecords(text).filter { rec -> rec.any { it.isNotBlank() } }
        if (records.isEmpty()) return 0
        // Detect a header row (Chrome: name,url,username,password,note) and map columns by name.
        val header = records[0].map { it.trim().removePrefix("\uFEFF").lowercase() }
        val known = setOf("name", "url", "site", "username", "user", "login", "password", "pass", "note", "notes", "extra")
        val hasHeader = header.any { it in known } &&
            header.any { it == "password" || it == "pass" } &&
            header.any { it == "url" || it == "site" || it == "name" }
        var siteIdx = 0; var userIdx = 1; var passIdx = 2; var noteIdx = 3
        var start = 0
        if (hasHeader) {
            start = 1
            fun col(vararg names: String): Int {
                for (name in names) {
                    val index = header.indexOf(name)
                    if (index >= 0) return index
                }
                return -1
            }
            siteIdx = col("url", "site", "name")
            userIdx = col("username", "user", "login")
            passIdx = col("password", "pass")
            noteIdx = col("note", "notes", "extra")
            if (siteIdx < 0 || passIdx < 0) return 0
        }
        val list = loadOrNull(c) ?: return -1
        val byLogin = list.associateByTo(linkedMapOf()) { it.site to it.username }
        var nextId = maxOf(System.currentTimeMillis(), (list.maxOfOrNull { it.id } ?: 0L) + 1)
        var count = 0
        for (r in start until records.size) {
            val cols = records[r]
            fun at(i: Int): String = if (i in cols.indices) cols[i] else ""
            var site = at(siteIdx)
            var user = at(userIdx)
            var pass = at(passIdx)
            var note = at(noteIdx)
            if (!hasHeader && cols.size >= 4 && webUri(cols[1]) != null && webUri(cols[0]) == null) {
                // Headerless Chrome order: name,url,username,password[,note]
                site = cols[1]; user = cols[2]; pass = cols[3]; note = if (cols.size > 4) cols[4] else ""
            }
            val host = normalizeSite(site)
            if (!validLogin(host, user, pass, note)) continue
            byLogin[host to user] = Credential(nextId++, host, user, pass, note)
            count++
        }
        if (count == 0) return 0
        return if (save(c, byLogin.values.toList())) count else -1
    }

    /** Full CSV record parser: quoted fields may contain commas and newlines. */
    private fun parseCsvRecords(text: String): List<List<String>> {
        val records = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cur = StringBuilder()
        var q = false
        var i = if (text.startsWith('\uFEFF')) 1 else 0
        fun endField() { require(row.size < 64 && cur.length <= 65536); row.add(cur.toString()); cur.setLength(0) }
        fun endRow() { require(records.size < MAX_CSV_RECORDS); endField(); records.add(row); row = ArrayList() }
        while (i < text.length) {
            val ch = text[i]
            if (q) {
                if (ch == '"' && i + 1 < text.length && text[i + 1] == '"') { cur.append('"'); i += 2; continue }
                if (ch == '"') { q = false; i++; continue }
                cur.append(ch); i++
            } else {
                when (ch) {
                    '"' -> if (cur.isEmpty()) { q = true; i++ } else { cur.append(ch); i++ }
                    ',' -> { endField(); i++ }
                    '\r' -> { if (i + 1 < text.length && text[i + 1] == '\n') i++; endRow(); i++ }
                    '\n' -> { endRow(); i++ }
                    else -> { cur.append(ch); i++ }
                }
            }
        }
        require(!q) { "Unterminated CSV field" }
        if (cur.isNotEmpty() || row.isNotEmpty()) endRow()
        return records
    }

    private fun csv(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

}
