package dev.zero.browser

import org.json.JSONObject

/** Only the document that created a queue can consume or release its batches. */
internal fun TranslationJob.pageCall(operation: String): String =
    "(function(){var p=window.__zeroTranslation;return p&&p.token==='$token'?p.$operation:null})()"

/** Keep DOM references in the renderer. Only one bounded array of unique strings
 *  crosses into the app for each request. The original text survives a mode change.
 *  The walk is resumable: every pass starts with the viewport, then covers the
 *  rest of the document in chunks, each translated before the walk continues. */
internal fun TranslationJob.pageTranslatorScript(): String = """
(function(){
  // WebView can report a new URL before the previous document is replaced.
  if(location.href!==${JSONObject.quote(url)}) return null;
  var href=location.href, key='$provider:$target:$bilingual', google=${provider == "Google"};
  var ITEMS=$TRANSLATE_ITEMS, REQUESTS=$TRANSLATE_REQUESTS, PART=${minOf(TRANSLATE_PART, batchChars)}, CHARS=$batchChars, GLIMIT=$GOOGLE_QUERY_LIMIT;
  // One scan call walks one slice and yields to rendering. A chunk is what it
  // collects before translation; the walk resumes afterwards.
  var SLICE_NODES=3000, SLICE_MEASURE=400, MAX_NODES=3000000;
  var CHUNK_ITEMS=(REQUESTS-2)*ITEMS, CHUNK_CHARS=(REQUESTS-1)*(google ? GLIMIT : CHARS);
  var done=window.__zeroDone || (window.__zeroDone=new WeakMap());
  var excluded='[translate="no" i],.notranslate,[hidden],[aria-hidden="true" i],'+
    '[contenteditable]:not([contenteditable="false" i]),[role="textbox"],[role="searchbox"],'+
    'form,input,select,textarea,datalist,script,style,noscript,template,iframe,object';
  var letters;
  try { letters=new RegExp('\\p{L}','u'); } catch(e) { letters=/[a-zA-Z\u00c0-\ud7ff\uf900-\uffef]/; }
  // stage 0 is a pass over the viewport only, stage 1 covers the whole document.
  var walker=null, stage=0, chunkOpen=false, viewportOnly=false, groups, positions, hiddenCache, rankCache, batches=[];
  var scanned, measures, nodes, chars, uniqueChars, matched, limited, capped;
  // Our own writes are not changes to the page's text.
  function ours(m){
    var saved=done.get(m.target), a=m.attributeName;
    if(!saved) return false;
    if(m.type==='characterData') return !!saved.text && saved.text.output===m.target.nodeValue;
    return m.type==='attributes' && !!saved[a] && saved[a].output===m.target.getAttribute(a);
  }
  var dirty=false, dirtyText=false, changes=new MutationObserver(function(list){
    var foreign=false;
    for(var i=0;i<list.length;i++){
      var m=list[i], a=m.attributeName;
      if(ours(m)) continue;
      foreign=true; dirty=true;
      // Changed text needs another pass before this one may finish. Class and
      // style changes only affect visibility: they schedule one more pass but
      // must not keep a dynamic page from ever settling.
      if(m.type!=='attributes'||a==='title'||a==='alt'||a==='aria-label') dirtyText=true;
    }
    // One missed mutation already requires a new pass; stop watching until then.
    if(foreign) changes.disconnect();
  });
  var attrs=['title','alt','aria-label','hidden','aria-hidden','translate','contenteditable','open','class','style'];
  function observe(){
    // A menu may reveal existing text just by changing a class.
    changes.observe(document,{subtree:true,childList:true,characterData:true,attributes:true,attributeFilter:attrs});
  }

  // Elements whose subtree is never rendered are skipped without visiting
  // their children. On a long forum page that is most of the document.
  function skipped(el){
    var tag=el.tagName;
    if(tag==='SCRIPT'||tag==='STYLE'||tag==='NOSCRIPT'||tag==='TEMPLATE') return true;
    var known=hiddenCache.get(el);
    if(known===undefined){
      known=el.closest(excluded)!==null || getComputedStyle(el).display==='none';
      hiddenCache.set(el,known);
    }
    return known;
  }
  var filter={
    acceptNode:function(n){
      if(n.nodeType===3){
        var p=n.parentElement;
        return p && letters.test(n.nodeValue) ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT;
      }
      return skipped(n) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT;
    }
  };

  // The rectangle sets the order only. Rendered text above and below the
  // viewport belongs to the same queue as the text currently on screen.
  function measure(el){
    if(el.isContentEditable || el.closest(excluded)) return -1;
    var style=getComputedStyle(el);
    // display:contents has no box of its own, but its text can be rendered.
    while(style.display==='contents' && el.parentElement){
      if(style.visibility!=='visible') return -1;
      el=el.parentElement; style=getComputedStyle(el);
    }
    if(style.visibility!=='visible' || style.display==='none' || style.opacity==='0') return -1;
    if(typeof el.checkVisibility==='function' && !el.checkVisibility({checkOpacity:true})) return -1;
    var rect=el.getBoundingClientRect();
    if(!rect.width || !rect.height) return -1;
    return rect.bottom>0 && rect.top<innerHeight ? 0 : 2;
  }
  // Siblings and attributes often share a box. Reuse its measurement only
  // within one synchronous read, never across network requests or DOM writes.
  // The full pass reuses the ranks measured by the viewport pass before it.
  function position(el){
    if(!el) return -1;
    if(!positions.has(el)){
      var rank;
      if(rankCache.has(el)) rank=rankCache.get(el);
      else {
        rank=measure(el); measures++;
        if(stage===0) rankCache.set(el,rank);
      }
      positions.set(el,rank);
    }
    return positions.get(el);
  }
  function collect(node,attr,text){
    if(!text) return;
    var saved=done.get(node), entry=saved && saved[attr], original=text;
    if(entry && entry.output===text){
      if(entry.key===key){ matched=true; return; }
      original=entry.original;
    }
    if(!letters.test(original)) return;
    var rank=position(attr==='text' ? node.parentElement : node);
    if(rank<0) return;
    // The first pass of every scan covers the viewport, so visible text is
    // translated before the rest of a long document.
    if(viewportOnly && rank!==0) return;
    if(original.length>131072) return;
    var source=original.trim().replace(/\s+/g,' ');
    if(attr!=='text') rank++;
    var group=groups.get(source);
    if(!group){
      group={source:source,rank:rank,items:[],parts:[],left:0};
      groups.set(source,group);
      uniqueChars+=source.length;
    }
    group.rank=Math.min(group.rank,rank);
    group.items.push({node:node,attr:attr,text:text,original:original});
    nodes++;
    chars+=google ? encoded(source) : original.length;
  }

  // Bound the GET URL after UTF-8 form encoding, including Cyrillic and CJK.
  function cost(s,i){
    var c=s.charCodeAt(i);
    if(c>127) return c<2048 ? 6 : 9;
    return /[a-zA-Z0-9*_. -]/.test(s[i]) ? 1 : 3;
  }
  function encoded(s){
    var total=0;
    for(var i=0;i<s.length;i++) total+=cost(s,i);
    return total;
  }
  function pack(){
    var batch, size=0, encodedSize=0;
    // Keep the first Microsoft response small without spending an extra
    // request just because the last batch would have been half empty.
    var firstItems=groups.size<=ITEMS ? ITEMS :
      Math.max(32,groups.size%ITEMS || ITEMS);
    function add(group){
      var before=batches.length, used=batch ? batch.length : 0, previousSize=size, previousBytes=encodedSize;
      var s=group.source, start=0, gap='';
      while(start<s.length){
        var end=Math.min(s.length,start+PART), bytes=0;
        if(google){
          for(var i=start;i<end;i++){
            var width=cost(s,i);
            if(bytes+width>GLIMIT){ end=i; break; }
            bytes+=width;
          }
        }
        if(end<s.length){
          var space=s.lastIndexOf(' ',end);
          if(space>start+(end-start)/2) end=space;
          if(/[\ud800-\udbff]/.test(s[end-1])) end--;
        }
        var part=s.slice(start,end);
        var first=!google && batches.length===1;
        if(!batch || batch.length>=(first ? firstItems : ITEMS) ||
           size+part.length>(first && uniqueChars>CHARS ? PART : CHARS) ||
           (google && encodedSize+3+bytes>GLIMIT)){
          if(batches.length===REQUESTS){
            // Never send the beginning of a paragraph that cannot fit. The
            // groups left over are collected again by a later pass.
            batches.length=before;
            batch=batches[before-1];
            if(batch) batch.length=used;
            size=previousSize; encodedSize=previousBytes;
            return;
          }
          batch=[]; batches.push(batch); size=0; encodedSize=0;
        }
        batch.push({group:group,index:group.left++,source:part,gap:gap});
        size+=part.length;
        encodedSize+=bytes+(batch.length>1 ? 3 : 0);
        gap=s[end]===' ' ? ' ' : '';
        start=end+gap.length;
      }
    }
    for(var rank=0;rank<4;rank++){
      groups.forEach(function(group){ if(group.rank===rank) add(group); });
    }
  }
  function scan(){
    if(href!==location.href) return null;
    if(!document.body) return 'wait';
    positions=new WeakMap(); measures=0;
    if(!walker){
      dirty=false; dirtyText=false;
      scanned=0; matched=false; limited=false;
      hiddenCache=new WeakMap();
      // Every pass starts with the viewport so visible text is translated
      // first, then continues from the top of the document.
      if(stage===0){ viewportOnly=true; rankCache=new WeakMap(); }
      else viewportOnly=false;
      walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT|NodeFilter.SHOW_ELEMENT,filter);
      chunkOpen=false;
    }
    if(!chunkOpen){
      groups=new Map(); batches=[]; nodes=chars=uniqueChars=0; capped=false;
      chunkOpen=true;
      // Text that changed while the previous chunk was being translated must
      // not be missed, because this walk resumes instead of starting over.
      observe();
    }
    var end=false;
    for(var step=0; step<SLICE_NODES && measures<SLICE_MEASURE; step++){
      var n=walker.nextNode();
      if(!n){ end=true; break; }
      if(++scanned>MAX_NODES){ limited=true; break; }
      if(n.nodeType===3) collect(n,'text',n.nodeValue);
      else {
        if(n.hasAttribute('title')) collect(n,'title',n.getAttribute('title'));
        if(n.hasAttribute('alt')) collect(n,'alt',n.getAttribute('alt'));
        if(n.hasAttribute('aria-label')) collect(n,'aria-label',n.getAttribute('aria-label'));
      }
      if(nodes>=CHUNK_ITEMS || chars>=CHUNK_CHARS){ capped=true; break; }
    }
    // The slice is used up: the same chunk continues in the next call.
    if(!end && !limited && !capped) return 'more';
    if(end){
      walker=null;
      if(viewportOnly) stage=1;
    }
    chunkOpen=false;
    if(groups.size){
      // The observer stays attached while the batches are translated, so a
      // change behind the walker is still noticed before the pass ends.
      pack();
      groups=null;
      if(batches.length) return batches.length;
    }
    if(limited) return 'limit';
    // A full chunk, or the end of the viewport pass: the walk continues later.
    if(!end || viewportOnly) return 'more';
    if(dirtyText || document.readyState==='loading') return 'wait';
    stage=0;
    observe();
    return matched ? 'done' : 'empty';
  }
  function current(item){
    var n=item.node, attr=item.attr;
    if(!n.isConnected || n.ownerDocument!==document) return false;
    if(attr==='text') return n.nodeValue===item.text;
    return (attr==='title' || attr==='alt' || attr==='aria-label') && n.getAttribute(attr)===item.text;
  }
  function eligible(item){
    return current(item) && position(item.attr==='text' ? item.node.parentElement : item.node)>=0;
  }
  function take(index){
    if(href!==location.href || !batches[index]) return null;
    positions=new WeakMap();
    var live=batches[index].filter(function(part){ return part.group.items.some(eligible); });
    batches[index]=live;
    return live.map(function(part){ return part.source; });
  }
  function apply(index,values){
    var batch=batches[index];
    if(href!==location.href || !batch || batch.length!==values.length) return -1;
    batches[index]=null;
    positions=new WeakMap();
    var writes=[];
    for(var i=0;i<batch.length;i++){
      var part=batch[i], group=part.group;
      group.parts[part.index]=part.gap+values[i].trim();
      // A long paragraph can span several out-of-order HTTP responses.
      if(--group.left!==0) continue;
      var translated=group.parts.join('');
      for(var j=0;j<group.items.length;j++){
        var item=group.items[j];
        if(eligible(item)) writes.push({item:item,value:translated});
      }
      group.items=[];
    }
    // Finish layout reads before modifying any text in this batch.
    var applied=0;
    for(var k=0;k<writes.length;k++){
      var write=writes[k], item=write.item;
      if(!current(item)) continue;
      var n=item.node, attr=item.attr, original=item.original, core=original.trim();
      var value=$bilingual ? core+' ('+write.value+')' : write.value;
      var offset=original.indexOf(core);
      var output=original.slice(0,offset)+value+original.slice(offset+core.length);
      if(output!==item.text){
        if(attr==='text') n.nodeValue=output;
        else n.setAttribute(attr,output);
      }
      var saved=done.get(n) || Object.create(null);
      saved[attr]={key:key,original:original,output:output};
      done.set(n,saved);
      applied++;
    }
    return applied;
  }
  window.__zeroTranslation={
    token:'$token', scan:scan, take:take, apply:apply,
    changed:function(){ return dirty; },
    dispose:function(){ changes.disconnect(); delete window.__zeroTranslation; }
  };
  return scan();
})()
""".trimIndent()
