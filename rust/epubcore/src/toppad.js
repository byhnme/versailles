(function(p,s){
var w=window,f=w.__fvTop;
if(!f){
  f=w.__fvTop={p:0,s:0,m:new Map(),q:0};
  f.move=function(e,to,now){
    var from=f.m.get(e)||0; if(from===to)return;
    // transisi milik situs dimatikan sesaat supaya tidak menambah jeda
    var t=e.style.getPropertyValue('transition'), pr=e.style.getPropertyPriority('transition');
    e.style.setProperty('transition','none','important');
    if(to){f.m.set(e,to);e.style.setProperty('translate','0 '+to+'px','important')}
    else{f.m.delete(e);e.style.removeProperty('translate')}
    e.getBoundingClientRect();
    if(t)e.style.setProperty('transition',t,pr);else e.style.removeProperty('transition');
    // lama geraknya sama dengan bilah aplikasi (muncul 300 ms, sembunyi 240 ms)
    if(e.animate&&!now){
      var a=e.__fvA=e.animate([{translate:'0 '+from+'px'},{translate:'0 '+to+'px'}],{duration:f.s?300:240,easing:'ease-in-out'});
      a.onfinish=function(){e.__fvA=null;f.later()};
    }
  };
  // geseran yang dibutuhkan elemen menempel, dari posisi aslinya di layar
  // geseran yang dibutuhkan elemen menempel, dari posisi aslinya di layar (top) tanpa geseran kita
  f.want=function(e,top){
    if(!f.p)return 0;
    var c=getComputedStyle(e), ct=parseFloat(c.top);
    if(c.position==='fixed'){
      // menu fixed tanpa "top": ikut terdorong ruang di puncak halaman, jadi dinaikkan saat bilah hilang
      if(Math.abs(top-f.p)<=2)return f.s?0:-f.p;
      // semua yang berada di daerah bilah, termasuk yang berjarak dari tepi atas
      return f.s&&(top<f.p-2||(ct>=0&&ct<f.p-2))?f.p:0;
    }
    if(c.position==='sticky')return f.s&&ct>=0&&ct<f.p&&top<=ct+1?f.p:0;
    return 0;
  };
  f.fit=function(e,now){
    if(e.nodeType!==1||f.m.has(e)||e===document.body||e===document.documentElement)return;
    var c=getComputedStyle(e).position;
    if(c!=='fixed'&&c!=='sticky')return;
    for(var a=e.parentElement;a;a=a.parentElement)if(f.m.has(a))return;
    var r=e.getBoundingClientRect();
    if(!r.height||r.height>=innerHeight/2)return;
    var to=f.want(e,r.top); if(to)f.move(e,to,now);
  };
  // header yang diubah situs langsung diberi posisi yang benar sebelum sempat tergambar
  f.seen=function(list){
    if(f.p&&f.s)list.forEach(function(m){
      f.fit(m.target,true);
      Array.prototype.forEach.call(m.addedNodes,function(e){f.fit(e,true)});
    });
    f.later();
  };
  f.run=function(){
    f.q=0;
    var changed=f.s!==f.last||f.p!==f.lastP;
    f.m.forEach(function(off,e){
      if(e.__fvA&&e.__fvA.playState==='running'&&!changed)return;
      if(e.__fvA){e.__fvA.cancel();e.__fvA=null}
      f.move(e,e.isConnected?f.want(e,e.getBoundingClientRect().top-off):0);
    });
    f.last=f.s; f.lastP=f.p;
    if(!f.p)return;
    // saat bilah berubah seluruh halaman diperiksa (termasuk yang tembus sentuhan); saat menggulir cukup daerah atas
    if(changed)Array.prototype.forEach.call(document.body.getElementsByTagName('*'),function(e){f.fit(e)});
    else [1,f.p+1].forEach(function(y){[0.1,0.5,0.9].forEach(function(x){
      for(var e=document.elementFromPoint(innerWidth*x,y);e;e=e.parentElement)f.fit(e);
    })});
  };
  f.later=function(){if(!f.q){f.q=1;requestAnimationFrame(f.run)}};
  addEventListener('scroll',f.later,{passive:true,capture:true});
  addEventListener('resize',f.later);
  // header yang baru muncul atau diubah situs langsung diperiksa, tanpa menunggu guliran
  new MutationObserver(f.seen).observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:['class','style']});
}
f.p=p; f.s=s;
var st=document.getElementById('__fvTopCss');
if(!p){if(st)st.remove()}else{
  if(!st){st=document.createElement('style');st.id='__fvTopCss';(document.head||document.documentElement).appendChild(st)}
  st.textContent='html{padding-top:'+p+'px!important}';
}
f.run(); setTimeout(f.run,800);
})
