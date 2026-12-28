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

object PasswordVault {
    private const val KEY = "password_vault"
    private const val ALIAS = "zero_vault_key"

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

    private fun encrypt(c: Context, plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    } catch (_: Throwable) { null }

    private fun decrypt(c: Context, stored: String): String? = try {
        val parts = stored.split(":")
        if (parts.size != 2) null else {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        }
    } catch (_: Throwable) { null }

    fun load(c: Context): MutableList<Credential> {
        val out = mutableListOf<Credential>()
        val raw = c.zeroPrefs.getString(KEY, null) ?: return out
        val json = decrypt(c, raw) ?: return out
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Credential(o.optLong("id", System.nanoTime()), o.optString("site", ""), o.optString("username", ""), o.optString("password", ""), o.optString("note", "")))
            }
        } catch (err: Exception) { ZLog.w("PasswordVault", "Error in load", err) }
        return out
    }

    fun save(c: Context, list: List<Credential>) {
        val arr = JSONArray()
        list.forEach { x ->
            arr.put(JSONObject().apply {
                put("id", x.id); put("site", x.site); put("username", x.username); put("password", x.password); put("note", x.note)
            })
        }
        val enc = encrypt(c, arr.toString())
        if (enc != null) c.zeroPrefs.edit().putString(KEY, enc).apply()
    }

    fun add(c: Context, site: String, username: String, password: String, note: String = ""): Long {
        val id = System.currentTimeMillis()
        val list = load(c)
        // replace same site+username
        list.removeAll { it.site.equals(site, true) && it.username == username }
        list.add(Credential(id, site, username, password, note))
        save(c, list)
        return id
    }

    fun remove(c: Context, id: Long) {
        val list = load(c)
        list.removeAll { it.id == id }
        save(c, list)
    }

    fun update(c: Context, cred: Credential) {
        val list = load(c)
        val idx = list.indexOfFirst { it.id == cred.id }
        if (idx >= 0) list[idx] = cred else list.add(cred)
        save(c, list)
    }

    fun forHost(c: Context, host: String): List<Credential> =
        load(c).filter { it.site.equals(host, true) || host.equals(it.site, true) || host.endsWith("." + it.site, true) }

    fun neverSave(c: Context): MutableList<String> =
        (c.zeroPrefs.getString("never_save_sites", "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

    fun setNeverSave(c: Context, list: List<String>) {
        c.zeroPrefs.edit().putString("never_save_sites", list.joinToString("\n")).apply()
    }

    fun isNeverSave(c: Context, host: String): Boolean {
        if (host.isEmpty()) return true
        for (s in neverSave(c)) {
            val p = s.lowercase().trimStart('*', '.')
            if (p.isNotEmpty() && (host.equals(p, true) || host.endsWith(".$p", true))) return true
        }
        return false
    }

    /** CSV helper: site,username,password,note */
    fun exportCsv(c: Context): String {
        val sb = StringBuilder("site,username,password,note\n")
        for (x in load(c)) {
            sb.append(csv(x.site)).append(',').append(csv(x.username)).append(',')
                .append(csv(x.password)).append(',').append(csv(x.note)).append('\n')
        }
        return sb.toString()
    }

    fun importCsv(c: Context, text: String): Int {
        var count = 0
        val list = load(c)
        val lines = text.lines()
        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val cols = parseCsv(t)
            if (cols.size < 3) continue
            val (site, user, pass) = if (cols.size >= 4 && (cols[0].startsWith("http") || cols[1].startsWith("http"))) {
                Triple(cols[1], cols[2], cols[3])
            } else Triple(cols[0], cols[1], cols[2])
            if (site.equals("site", true) && user.equals("username", true)) continue
            val host = try { android.net.Uri.parse(site).host ?: site } catch (_: Exception) { site }
            if (host.isEmpty() || pass.isEmpty()) continue
            list.removeAll { it.site.equals(host, true) && it.username == user }
            list.add(Credential(System.currentTimeMillis() + count, host, user, pass, if (cols.size > 4) cols[4] else ""))
            count++
        }
        if (count > 0) save(c, list)
        return count
    }

    private fun csv(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun parseCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (q) {
                if (ch == '"' && i + 1 < line.length && line[i + 1] == '"') { cur.append('"'); i += 2; continue }
                if (ch == '"') { q = false; i++; continue }
                cur.append(ch); i++
            } else {
                if (ch == '"') { q = true; i++; continue }
                if (ch == ',') { out.add(cur.toString()); cur.setLength(0); i++; continue }
                cur.append(ch); i++
            }
        }
        out.add(cur.toString())
        return out
    }
}
