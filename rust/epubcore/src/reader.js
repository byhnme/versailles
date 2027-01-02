(function(){
if(window.__reader){window.__reader();return 2}
var SKIP=/^(SCRIPT|STYLE|NOSCRIPT|NAV|ASIDE|FORM|BUTTON|INPUT|SELECT|TEXTAREA|IFRAME|SVG|FOOTER|VIDEO|CANVAS)$/i;
var JUNK=/(^|[-_ ])(ads?|advert|share|sharing|social|comments?|related|recommend|promo|sidebar|breadcrumb|subscribe|newsletter|popup|banner|menu|toolbar|pagination)([-_ ]|$)/i;
var INLINE=/^(A|B|STRONG|I|EM|U|S|SPAN|FONT|SUP|SUB|SMALL|BIG|MARK|CODE|ABBR|CITE|Q|TIME|LABEL)$/;
function hidden(e){var c=getComputedStyle(e);return c.display==='none'||c.visibility==='hidden'}
function junk(e){return SKIP.test(e.tagName)||JUNK.test((e.getAttribute('class')||'')+' '+(e.id||''))||hidden(e)}
/* wadah isi: teks paragraf dan teks langsung terbanyak, dikurangi yang penuh tautan */
var best=null,score=0;
document.querySelectorAll('article,main,section,div,td').forEach(function(e){
  var n=0;
  e.childNodes.forEach(function(c){
    if(c.nodeType===3)n+=c.textContent.trim().length;
    else if(/^(P|PRE|BLOCKQUOTE)$/.test(c.tagName))n+=c.textContent.trim().length});
  if(n<=score||junk(e))return;
  var links=0;e.querySelectorAll('a').forEach(function(a){links+=a.textContent.length});
  n*=1-Math.min(.9,links/(e.textContent.length||1));
  if(n>score){score=n;best=e}});
if(score<300)return 0;
/* Wattpad dkk. memecah satu bab ke beberapa wadah kembar: ambil semuanya, berurutan */
function inJunk(e){for(var p=e.parentElement;p&&p!==document.body;p=p.parentElement)if(junk(p))return true;return false}
function prose(e){var n=0;e.childNodes.forEach(function(c){if(c.nodeType===3||/^(P|PRE|BLOCKQUOTE)$/.test(c.tagName))n+=c.textContent.trim().length});return n}
var parts=[best];
if(best.className)parts=Array.prototype.filter.call(document.getElementsByTagName(best.tagName),function(e){
  return e===best||(e.className===best.className&&!e.contains(best)&&!best.contains(e)&&prose(e)>=200&&!junk(e)&&!inJunk(e))});
/* gambar besar tepat sebelum isi (gambar kepala bab): <img> atau latar CSS, boleh di dalam tombol */
function headJunk(e){for(var p=e;p&&p!==document.body;p=p.parentElement){
  if(/^(NAV|ASIDE|FOOTER)$/.test(p.tagName)||JUNK.test((p.getAttribute('class')||'')+' '+(p.id||'')))return true}return false}
var lead='';
Array.prototype.forEach.call(document.querySelectorAll('img,[style*="background-image"]'),function(e){
  if(!(parts[0].compareDocumentPosition(e)&Node.DOCUMENT_POSITION_PRECEDING)||parts[0].contains(e)||e.contains(parts[0])||headJunk(e))return;
  var wide=e.getBoundingClientRect().width>=innerWidth*.6;
  if(e.tagName==='IMG'){if(wide||e.naturalWidth>=400)lead=srcOf(e)||lead;return}
  var m=/url\(["']?([^"')]+)/.exec(e.style.backgroundImage);
  if(m&&wide)lead=new URL(m[1],location.href).href});
var oldBody=document.body,oldHead=Array.from(document.head.childNodes),oldY=scrollY,root=document.documentElement,oldStyle=root.getAttribute('style'),oldClass=root.getAttribute('class');
var out=document.createElement('article'),line=null;
function srcOf(i){
  var set=i.getAttribute('data-srcset')||i.getAttribute('srcset')||'';
  var c=[i.getAttribute('data-src'),i.getAttribute('data-original'),i.getAttribute('data-lazy-src'),i.currentSrc,i.getAttribute('src'),set.trim().split(/\s+/)[0]];
  for(var k=0;k<c.length;k++)if(c[k]&&!/^data:image\/(gif|svg)/i.test(c[k]))return new URL(c[k],location.href).href;
  return ''}
function addImg(src){flush();var img=document.createElement('img');img.src=src;out.appendChild(img)}
function flush(){if(line&&line.textContent.trim())out.appendChild(line);line=null}
function add(node){if(!line)line=document.createElement('p');line.appendChild(node)}
function walk(n){
  if(n.nodeType===3){var t=n.textContent.replace(/\s+/g,' ');if(t.trim()||line)add(document.createTextNode(t));return}
  if(n.nodeType!==1)return;
  var tag=n.tagName;
  /* gambar malas-muat sering masih disembunyikan: jangan disaring lewat hidden() */
  if(tag==='IMG'){
    var src=srcOf(n),w=+n.getAttribute('width')||0,lazy=src!==(n.currentSrc||n.src);
    if(src&&!JUNK.test((n.getAttribute('class')||'')+' '+(n.id||''))&&!(w&&w<100)&&(lazy||!n.naturalWidth||n.naturalWidth>=200))addImg(src);
    return}
  if(junk(n))return;
  if(tag==='BR'){flush();return}
  if(tag==='PRE'&&!n.querySelector('p,div,img')){flush();var pre=document.createElement('pre');pre.textContent=n.textContent;out.appendChild(pre);return}
  if(/^(H[1-6]|BLOCKQUOTE|LI)$/.test(tag)){
    flush();var t2=n.textContent.replace(/\s+/g,' ').trim();
    if(t2){var el=document.createElement(tag==='BLOCKQUOTE'?'blockquote':tag==='LI'?'p':'h2');el.textContent=(tag==='LI'?'• ':'')+t2;out.appendChild(el)}
    return}
  if(/^(B|STRONG|I|EM)$/.test(tag)&&!n.querySelector('p,div,br,img')){var k=document.createElement(tag);k.textContent=n.textContent;add(k);return}
  var block=!INLINE.test(tag);
  if(block)flush();
  n.childNodes.forEach(walk);
  if(block)flush()}
if(lead)addImg(lead);
parts.forEach(function(e){e.childNodes.forEach(walk);flush()});
var h1=document.querySelector('h1'),title=document.title.trim()||(h1&&h1.textContent.trim())||'';
if(!out.querySelector('img')){var og=document.querySelector('meta[property="og:image"]');
  if(og&&og.content){var cover=document.createElement('img');cover.src=new URL(og.content,location.href).href;out.prepend(cover)}}
var head=document.createElement('h1');head.textContent=title;
var first=out.querySelector('h2');if(first&&first.textContent===title)first.remove();
out.prepend(head);
var css=document.createElement('style');
css.textContent=':root{color-scheme:light dark}html{background:#fff;-webkit-text-size-adjust:100%}body{margin:0;padding:16px 16px 96px;font:17px/1.6 Roboto,sans-serif;color:#222;overflow-wrap:anywhere}article{max-width:38em;margin:0 auto}h1{font-size:22px;line-height:1.35;margin:0 0 20px}h2{font-size:1.15em;line-height:1.35;margin:1.6em 0 .8em}p{margin:0 0 1.7em}img{display:block;width:100%;height:auto;margin:0 0 1.2em}blockquote{margin:1.2em 0;padding-left:14px;border-left:3px solid #8886}pre{white-space:pre-wrap;font-size:.85em}@media(prefers-color-scheme:dark){html{background:#121212}body{color:#ddd}}';
var meta=document.createElement('meta');meta.name='viewport';meta.content='width=device-width,initial-scale=1';
document.documentElement.removeAttribute('style');document.documentElement.removeAttribute('class');
document.head.replaceChildren(meta,css);
var body=document.createElement('body');body.appendChild(out);document.body.replaceWith(body);
window.__reader=function(){
  document.head.replaceChildren.apply(document.head,oldHead);
  if(oldStyle!==null)root.setAttribute('style',oldStyle);
  if(oldClass!==null)root.setAttribute('class',oldClass);
  document.body.replaceWith(oldBody);window.__reader=null;scrollTo(0,oldY)};
scrollTo(0,0);return 1})()
