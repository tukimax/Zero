package dev.zero.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UserScript(
    val id: Long,
    val name: String,
    val domains: String = "*",
    val code: String,
    val enabled: Boolean = true,
    val url: String = ""
)

object Scripts {
    private const val KEY = "scripts"

    fun load(c: Context): MutableList<UserScript> {
        val out = mutableListOf<UserScript>()
        val raw = c.zeroPrefs.getString(KEY, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val code = o.optString("code", "")
                val url = o.optString("url", "")
                if (code.isEmpty() && url.isEmpty()) continue
                out.add(UserScript(
                    o.optLong("id", System.nanoTime()), o.optString("name", "Script"),
                    o.optString("domains", "*"), code, o.optBoolean("enabled", true), url
                ))
            }
        } catch (err: Exception) { ZLog.w("Scripts", "Error in load", err) }
        return out
    }

    fun save(c: Context, list: List<UserScript>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("name", s.name); put("domains", s.domains)
                put("code", s.code); put("enabled", s.enabled); put("url", s.url)
            })
        }
        c.zeroPrefs.edit().putString(KEY, arr.toString()).apply()
    }

    fun wrapped(s: UserScript): String {
        val domains = JSONObject.quote(s.domains.trim())
        return """(function(){try{
var __zp=($domains).split(/[\s,]+/).filter(Boolean),__zh=location.hostname.toLowerCase();
function __zm(p){p=p.toLowerCase();if(!p||p==='*'){return true}if(p.indexOf('*.')===0){p=p.substring(2)}
return __zh===p||__zh.endsWith('.'+p)}
if(__zp.length&&!__zp.some(__zm)){return}
try{
${s.code}
}catch(e){}
}catch(e){}})();"""
    }

    fun updateFromSources(c: Context, done: (Int) -> Unit) {
        val app = c.applicationContext
        Thread {
            var changed = 0
            val list = load(app)
            val updated = list.map { s ->
                if (s.url.startsWith("http://") || s.url.startsWith("https://")) {
                    try {
                        val con = (URL(s.url).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 15000; readTimeout = 15000
                            setRequestProperty("User-Agent", "Zero Browser")
                        }
                        if (con.responseCode in 200..299) {
                            val text = con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            if (text.isNotBlank() && text != s.code) {
                                changed++
                                s.copy(code = text)
                            } else s
                        } else s
                    } catch (_: Exception) { s }
                } else s
            }
            if (changed > 0) save(app, updated)
            Handler(Looper.getMainLooper()).post { done(changed) }
        }.start()
    }
}
