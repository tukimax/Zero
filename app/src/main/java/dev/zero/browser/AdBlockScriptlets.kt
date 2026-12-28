package dev.zero.browser

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private fun jsArg(a: String, rawValue: Boolean = false): String {
        val s = a.trim()
        if (s.length >= 2 && s.startsWith("/") && s.lastIndexOf('/') > 0) {
            val last = s.lastIndexOf('/')
            val flags = s.substring(last + 1)
            if (flags.all { it in "gimsuy" }) return s
        }
        if (s == "undefined" || s == "null" || s == "true" || s == "false") return s
        if (s.matches(Regex("-?\\d+(\\.\\d+)?"))) return s
        if (s.length >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return JSONObject.quote(s.substring(1, s.length - 1))
        }
        return JSONObject.quote(s)
}

internal fun buildScriptletJs(rules: List<ScriptletRule>): String {
    if (rules.isEmpty()) return ""
    val calls = StringBuilder()
    for (r in rules) {
        val name = when (r.name.lowercase()) {
            "set", "set-constant", "trusted-set-constant" -> "setConst"
            "aopr", "abort-on-property-read" -> "aopr"
            "aopw", "abort-on-property-write" -> "aopw"
            "nostif", "no-setTimeout-if" -> "nostif"
            "nosiif", "no-setInterval-if" -> "nosiif"
            "nowoif", "no-window-open-if" -> "nowoif"
            "nowebrtc" -> "nowebrtc"
            "prevent-fetch", "no-fetch-if" -> "noFetchIf"
            "no-xhr-if" -> "noXhrIf"
            "ra", "remove-attr" -> "removeAttr"
            "rmnt", "remove-node-text" -> "removeNodeText"
            "set-cookie", "cookie-remover" -> "cookieRemover"
            "json-prune", "trusted-json-prune" -> "jsonPrune"
            "aeld", "addEventListener-defuser" -> "aeld"
            "noeval" -> "noeval"
            "noeval-if" -> "noevalIf"
            else -> null
        } ?: continue
        val args = r.args.joinToString(",") { jsArg(it) }
        calls.append("try{__zp.").append(name).append("(").append(args).append(")}catch(e){}\n")
    }
    if (calls.isEmpty()) return ""
    return "(function(){try{\n" + SCRIPTLET_RUNTIME + "\n" + calls + "}catch(e){}})();"
}

private val SCRIPTLET_RUNTIME = """
var __zp=(function(){
function toConst(v){if(v==='undefined')return undefined;if(v==='null')return null;if(v==='true')return true;if(v==='false')return false;
if(typeof v==='string'){if(v==='noopFunc')return function(){};if(v==='trueFunc')return function(){return true};if(v==='falseFunc')return function(){return false};
if(v==='emptyStr')return '';if(v==='emptyArr')return [];if(v==='emptyObj')return {};if(v==='noopPromiseResolve')return function(){return Promise.resolve()};}
return v;}
function partsOf(path){return String(path).split('.').filter(Boolean)}
function hookSet(obj,parts,value){
 if(!parts.length){return}
 var key=parts[0];
 if(parts.length===1){
   try{Object.defineProperty(obj,key,{configurable:true,enumerable:true,get:function(){return value},set:function(){}});return}catch(e){}
   try{obj[key]=value}catch(e){}
   return;
 }
 var val;
 try{val=obj[key]}catch(e){val=undefined}
 if(val&&typeof val==='object'){hookSet(val,parts.slice(1),value);return}
 var stored=val;
 try{
   Object.defineProperty(obj,key,{configurable:true,enumerable:true,
     get:function(){return stored},
     set:function(v){stored=v;try{if(v&&typeof v==='object')hookSet(v,parts.slice(1),value)}catch(e){}}
   });
 }catch(e){return}
 if(stored&&typeof stored==='object'){hookSet(stored,parts.slice(1),value)}
}
function hookGetThrow(obj,parts){
 if(!parts.length)return;
 var key=parts[0];
 if(parts.length===1){try{Object.defineProperty(obj,key,{configurable:true,get:function(){throw new ReferenceError('blocked')},set:function(){}})}catch(e){}return}
 var val;try{val=obj[key]}catch(e){val=undefined}
 if(val&&typeof val==='object'){hookGetThrow(val,parts.slice(1));return}
 var stored=val;
 try{Object.defineProperty(obj,key,{configurable:true,get:function(){return stored},set:function(v){stored=v;if(v&&typeof v==='object'){try{hookGetThrow(v,parts.slice(1))}catch(e){}}}})}catch(e){}
}
function hookSetThrow(obj,parts){
 if(!parts.length)return;
 var key=parts[0];
 if(parts.length===1){try{Object.defineProperty(obj,key,{configurable:true,get:function(){return undefined},set:function(){throw new ReferenceError('blocked')}})}catch(e){}return}
 var val;try{val=obj[key]}catch(e){val=undefined}
 if(val&&typeof val==='object'){hookSetThrow(val,parts.slice(1));return}
 var stored=val;
 try{Object.defineProperty(obj,key,{configurable:true,get:function(){return stored},set:function(v){stored=v;if(v&&typeof v==='object'){try{hookSetThrow(v,parts.slice(1))}catch(e){}}}})}catch(e){}
}
function matchOne(pat,str){
 if(pat instanceof RegExp){try{return pat.test(str)}catch(e){return false}}
 var s=String(pat);
 if(s.length>2&&s[0]==='/'&&s.lastIndexOf('/')>0){var last=s.lastIndexOf('/');try{return new RegExp(s.substring(1,last),s.substring(last+1)).test(str)}catch(e){return false}}
 if(s==='')return true;
 return str.indexOf(s)!==-1;
}
function matchAny(patterns,args){
 if(!patterns.length)return true;
 var str=Array.prototype.slice.call(args).join(' ');
 for(var i=0;i<patterns.length;i++){if(matchOne(patterns[i],str))return true}
 return false;
}
return {
 setConst:function(path,value){try{hookSet(window,partsOf(path),toConst(value))}catch(e){}},
 aopr:function(path){try{hookGetThrow(window,partsOf(path))}catch(e){}},
 aopw:function(path){try{hookSetThrow(window,partsOf(path))}catch(e){}},
 nostif:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.setTimeout;
   window.setTimeout=function(fn){try{var args=Array.prototype.slice.call(arguments,2);if(pats.length&&matchAny(pats,[String(fn)].concat(args).concat([arguments[1]]))){return 0}}catch(e){}return orig.apply(window,arguments)}},
 nosiif:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.setInterval;
   window.setInterval=function(fn){try{var args=Array.prototype.slice.call(arguments,2);if(pats.length&&matchAny(pats,[String(fn)].concat(args).concat([arguments[1]]))){return 0}}catch(e){}return orig.apply(window,arguments)}},
 nowoif:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.open;
   window.open=function(url){try{if(pats.length&&matchOne(pats[0],String(url||''))){return null}}catch(e){}return orig.apply(window,arguments)}},
 nowebrtc:function(){try{var bad=function(){throw new Error('WebRTC blocked')};window.RTCPeerConnection=bad;window.webkitRTCPeerConnection=bad;window.RTCDataChannel=undefined}catch(e){}},
 noFetchIf:function(){var pats=Array.prototype.slice.call(arguments);var orig=window.fetch;
   window.fetch=function(input){try{var u=typeof input==='string'?input:(input&&input.url)||String(input);if(pats.length&&pats.some(function(p){return matchOne(p,u)})){return Promise.reject(new Error('blocked'))}}catch(e){}return orig.apply(window,arguments)}},
 noXhrIf:function(){var pats=Array.prototype.slice.call(arguments);var X=window.XMLHttpRequest;if(!X)return;var O=X.prototype.open,S=X.prototype.send;
   X.prototype.open=function(m,u){this.__zurl=String(u);return O.apply(this,arguments)};
   X.prototype.send=function(){try{if(this.__zurl&&pats.some(function(p){return matchOne(p,this.__zurl||'')},this)){this.abort();return}}catch(e){}return S.apply(this,arguments)}},
 removeAttr:function(attr,selector){try{var sel=selector||('['+attr+']');var run=function(){var els=document.querySelectorAll(sel);for(var i=0;i<els.length;i++){try{els[i].removeAttribute(attr)}catch(e){}}};
   run();setInterval(run,800)}catch(e){}},
 removeNodeText:function(selector,pattern){try{setInterval(function(){try{var els=document.querySelectorAll(selector);for(var i=0;i<els.length;i++){if(matchOne(pattern,els[i].textContent||'')){els[i].textContent=''}}}catch(e){}},800)}catch(e){}},
 cookieRemover:function(pattern){try{var d=Object.getOwnPropertyDescriptor(Document.prototype,'cookie');
   if(d&&d.set&&d.get){Object.defineProperty(document,'cookie',{configurable:true,get:function(){return d.get.call(document)},set:function(v){if(matchOne(pattern,String(v))){return}d.set.call(document,v)}})}
 }catch(e){}},
 jsonPrune:function(){var args=Array.prototype.slice.call(arguments);var prune=args.length?String(args[0]).split(/\s+/):[];
   if(!window.JSON||!JSON.parse)return;var orig=JSON.parse;
   function del(o){if(!o||typeof o!=='object')return;for(var i=0;i<prune.length;i++){var k=prune[i].split('.').pop();try{delete o[k]}catch(e){}}
     for(var p in o){try{del(o[p])}catch(e){}}}
   JSON.parse=function(){var r=orig.apply(JSON,arguments);try{del(r)}catch(e){}return r}},
 aeld:function(type,pattern){try{var orig=EventTarget.prototype.addEventListener;
   EventTarget.prototype.addEventListener=function(t,fn){try{if((!type||t===type)&&pattern&&matchOne(pattern,String(fn))){return}}catch(e){}return orig.apply(this,arguments)}}catch(e){}},
 noeval:function(){try{window.eval=function(){throw new Error('blocked')}}catch(e){}},
 noevalIf:function(pattern){try{var orig=window.eval;window.eval=function(s){if(matchOne(pattern,String(s))){throw new Error('blocked')}return orig.call(window,s)}}catch(e){}}
};
})();
"""
