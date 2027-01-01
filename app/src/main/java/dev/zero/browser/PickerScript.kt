package dev.zero.browser

internal val PICKER_JS = """
(function(){
try{
 if(window.__zeroPickerOn){return false}
 var TOKEN=__ZERO_PICKER_TOKEN__;
 window.__zeroPickerOn=true;
 var host=document.createElement('div');
 host.id='zero-picker-host';
 host.style.cssText='position:fixed;left:0;top:0;right:0;bottom:0;pointer-events:none;z-index:2147483647;';
 (document.documentElement||document.body).appendChild(host);
 var root=host.attachShadow?host.attachShadow({mode:'open'}):host;
 var style=document.createElement('style');
 style.textContent='.box{position:fixed;border:4px solid #ff0000;pointer-events:none;z-index:1;box-sizing:border-box}'+
 '.bar{position:fixed;left:0;right:0;bottom:0;background:rgba(255,255,255,.92);color:#222;font:14px Roboto,sans-serif;pointer-events:auto;z-index:2}'+
 '.bar.top{bottom:auto;top:0}'+
 '.sel{display:block;text-align:center;color:#777;font-size:12px;padding:8px 12px 0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}'+
 '.row{display:flex}'+
 '.btn{flex:1;height:48px;border:0;background:transparent;color:#222;font:14px Roboto,sans-serif;padding:0;cursor:pointer}';
 root.appendChild(style);
 var overlay=document.createElement('div'); root.appendChild(overlay);
 var bar=document.createElement('div'); bar.className='bar';
 bar.innerHTML='<span class="sel"></span><div class="row">'+
  '<button class="btn" data-act="move"><svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#222" stroke-width="2" style="pointer-events:none"><path d="M4 15l8-7 8 7"/></svg></button>'+
  '<button class="btn" data-act="expand">Expand</button>'+
  '<button class="btn" data-act="shrink">Shrink</button>'+
  '<button class="btn" data-act="save">Save</button>'+
  '<button class="btn" data-act="cancel">Cancel</button></div>';
 root.appendChild(bar);
 var selEl=bar.querySelector('.sel');
 var current=null, selector='', historyStack=[];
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
   try{matches=document.querySelectorAll(selector)}catch(e){matches=[]}
  }
  for(var i=0;i<matches.length&&i<250;i++){
   var r=matches[i].getBoundingClientRect();
   if(r.width<=0||r.height<=0)continue;
   var d=document.createElement('div'); d.className='box';
   d.style.left=r.left+'px'; d.style.top=r.top+'px'; d.style.width=r.width+'px'; d.style.height=r.height+'px';
   overlay.appendChild(d);
  }
  selEl.textContent=selector?selector+'  ('+matches.length+')':'Tap an element';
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
  if(!e.isTrusted||isPicker(e))return;
  e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
  pick(e.target);
 }
 function prevent(e){ if(isPicker(e))return; e.preventDefault(); e.stopPropagation(); }
 document.addEventListener('click',block,true);
 document.addEventListener('mousedown',prevent,true);
 document.addEventListener('drop',prevent,true);
 document.addEventListener('submit',prevent,true);
 var frame=0;
 function onScroll(){
  if(!frame)frame=requestAnimationFrame(function(){frame=0;layout()});
 }
 window.addEventListener('scroll',onScroll,true);
 window.addEventListener('resize',onScroll,true);
 function cleanup(){
  if(frame)cancelAnimationFrame(frame);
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
  if(!e.isTrusted)return;
  var t=e.target;
  var act=t&&t.getAttribute?t.getAttribute('data-act'):null;
  if(!act)return;
  e.preventDefault(); e.stopPropagation();
  if(act==='move'){bar.classList.toggle('top')}
  else if(act==='expand'){expand()}
  else if(act==='shrink'){shrink()}
  else if(act==='cancel'){cleanup();try{if(window.ZeroPicker)window.ZeroPicker.cancel(TOKEN)}catch(x){}}
  else if(act==='save'){
   var s=selector;if(!s||s==='body'||s==='html')return;
   if(s.length>500){selEl.textContent='Selector too long. Choose another element.';return}
   cleanup();try{if(window.ZeroPicker)window.ZeroPicker.save(s,TOKEN)}catch(x){}
  }
 },true);
 layout();
 return true;
}catch(e){
 try{if(window.__zeroPickerCancel)window.__zeroPickerCancel();else if(host)host.remove()}catch(x){}
 window.__zeroPickerOn=false;
 return false;
}
})();
"""
