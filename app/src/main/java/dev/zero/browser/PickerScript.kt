package dev.zero.browser

internal val PICKER_JS = """
(function(){
try{
 if(window.__zeroPickerOn){return}
 var TOKEN=__ZERO_PICKER_TOKEN__;
 window.__zeroPickerOn=true;
 var host=document.createElement('div');
 host.id='zero-picker-host';
 host.style.cssText='position:fixed;left:0;top:0;right:0;bottom:0;pointer-events:none;z-index:2147483647;';
 (document.documentElement||document.body).appendChild(host);
 var root=host.attachShadow?host.attachShadow({mode:'open'}):host;
 var style=document.createElement('style');
 style.textContent='.box{position:fixed;border:2px solid #ff1744;background:rgba(255,23,68,.12);pointer-events:none;z-index:1;box-sizing:border-box}'+
 '.bar{position:fixed;left:0;right:0;bottom:0;display:flex;align-items:center;gap:8px;padding:10px 12px;background:#1f1f1f;color:#fff;font:13px -apple-system,Roboto,sans-serif;pointer-events:auto;box-shadow:0 -4px 16px rgba(0,0,0,.25);z-index:2}'+
 '.sel{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-family:monospace;color:#ffd54f}'+
 '.cnt{color:#bbb;font-size:11px;white-space:nowrap}'+
 '.btn{border:0;border-radius:8px;padding:8px 10px;background:#3a3a3a;color:#fff;font:12px sans-serif;cursor:pointer}'+
 '.btn.save{background:#2F5BEA}.btn.cancel{background:#444}';
 root.appendChild(style);
 var overlay=document.createElement('div'); root.appendChild(overlay);
 var bar=document.createElement('div'); bar.className='bar';
 bar.innerHTML='<span class="sel">body</span><span class="cnt"></span>'+
  '<button class="btn" data-act="expand">Expand</button>'+
  '<button class="btn" data-act="shrink">Shrink</button>'+
  '<button class="btn save" data-act="save">Save</button>'+
  '<button class="btn cancel" data-act="cancel">Cancel</button>';
 root.appendChild(bar);
 var selEl=bar.querySelector('.sel'); var cntEl=bar.querySelector('.cnt');
 var current=null, selector='body', historyStack=[];
 function cssEscape(s){if(window.CSS&&window.CSS.escape){return window.CSS.escape(String(s))}return String(s).replace(/[^a-zA-Z0-9_-]/g,function(c){return '\\'+c})}
 function isStable(c){return c&&c.length<60&&!/[0-9a-f]{6,}/i.test(c)&&!/^(active|hover|open|selected|show|visible|hidden|focus|focus-visible|expanded|collapsed)${'$'}/i.test(c)}
 function selectorFor(el){
  if(!el||el.nodeType!==1)return 'body';
  if(el===document.documentElement)return 'html';
  if(el===document.body)return 'body';
  var tag=el.tagName.toLowerCase();
  if(el.id){try{var idSel='#'+cssEscape(el.id);if(document.querySelectorAll(idSel).length===1)return idSel}catch(e){}}
  var classes=Array.prototype.slice.call(el.classList||[]).filter(isStable);
  if(classes.length){
   try{
    var cand='.'+cssEscape(classes[0]);
    var withTag=tag+cand;
    if(document.querySelectorAll(withTag).length>0)return withTag;
    if(document.querySelectorAll(cand).length>0)return cand;
   }catch(e){}
  }
  var parts=[]; var cur=el; var guard=0;
  while(cur&&cur.nodeType===1&&cur!==document.documentElement&&guard<6){
   var part=cur.tagName.toLowerCase();
   var cl=Array.prototype.slice.call(cur.classList||[]).filter(isStable)[0];
   if(cl)part+='.'+cssEscape(cl);
   var parent=cur.parentElement;
   if(parent){
    var same=[]; for(var i=0;i<parent.children.length;i++){if(parent.children[i].tagName===cur.tagName)same.push(parent.children[i])}
    if(same.length>1)part+=':nth-of-type('+(same.indexOf(cur)+1)+')';
   }
   parts.unshift(part);
   var full=parts.join(' > ');
   try{if(document.querySelectorAll(full).length===1)return full}catch(e){}
   cur=parent; guard++;
  }
  return parts.join(' > ')||tag;
 }
 function layout(){
  overlay.innerHTML='';
  var matches=[];
  if(current&&selector){
   try{matches=Array.prototype.slice.call(document.querySelectorAll(selector))}catch(e){matches=[]}
  }
  for(var i=0;i<matches.length&&i<250;i++){
   var r=matches[i].getBoundingClientRect();
   if(r.width<=0||r.height<=0)continue;
   var d=document.createElement('div'); d.className='box';
   d.style.left=r.left+'px'; d.style.top=r.top+'px'; d.style.width=r.width+'px'; d.style.height=r.height+'px';
   overlay.appendChild(d);
  }
  selEl.textContent=selector||'body';
  cntEl.textContent=matches.length+' matched';
 }
 function pick(el){
  if(!el||el===host||el.nodeType!==1)return;
  current=el; selector=selectorFor(el); historyStack=[]; layout();
 }
 function expand(){
  if(current&&current.parentElement&&current!==document.documentElement){
   historyStack.push(current); current=current.parentElement; selector=selectorFor(current); layout();
  }
 }
 function shrink(){
  if(historyStack.length){current=historyStack.pop();selector=selectorFor(current);layout();return}
  if(current&&current.firstElementChild){current=current.firstElementChild;selector=selectorFor(current);layout()}
 }
 function isPicker(e){
  try{var p=e.composedPath?e.composedPath():[];return p.indexOf(host)>=0||e.target===host}catch(x){return false}
 }
 function block(e){
  if(isPicker(e))return;
  e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
  pick(e.target);
 }
 function prevent(e){ if(isPicker(e))return; e.preventDefault(); e.stopPropagation(); }
 document.addEventListener('click',block,true);
 document.addEventListener('mousedown',prevent,true);
 document.addEventListener('drop',prevent,true);
 document.addEventListener('submit',prevent,true);
 function onScroll(){layout()}
 window.addEventListener('scroll',onScroll,true);
 window.addEventListener('resize',onScroll,true);
 function cleanup(){
  window.removeEventListener('scroll',onScroll,true);
  window.removeEventListener('resize',onScroll,true);
  document.removeEventListener('click',block,true);
  document.removeEventListener('mousedown',prevent,true);
  document.removeEventListener('drop',prevent,true);
  document.removeEventListener('submit',prevent,true);
  try{if(host.parentNode)host.parentNode.removeChild(host)}catch(e){}
  window.__zeroPickerOn=false;
  window.__zeroPickerCancel=null;
 }
 window.__zeroPickerCancel=function(){cleanup();try{if(window.ZeroPicker)window.ZeroPicker.cancel(TOKEN)}catch(e){}};
 root.addEventListener('click',function(e){
  var t=e.target;
  var act=t&&t.getAttribute?t.getAttribute('data-act'):null;
  if(!act)return;
  e.preventDefault(); e.stopPropagation();
  if(act==='expand'){expand()}
  else if(act==='shrink'){shrink()}
  else if(act==='cancel'){cleanup();try{if(window.ZeroPicker)window.ZeroPicker.cancel(TOKEN)}catch(x){}}
  else if(act==='save'){var s=selector;cleanup();try{if(window.ZeroPicker)window.ZeroPicker.save(s,TOKEN)}catch(x){}}
 },true);
 current=document.body; selector='body'; layout();
}catch(e){}
})();
"""
