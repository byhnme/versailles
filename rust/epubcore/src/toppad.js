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
  f.want=function(e,top){
    if(!f.p)return 0;
    if(top<=1)return f.s?f.p:0;
    // menu fixed tanpa "top": ikut terdorong ruang di puncak halaman, jadi dinaikkan saat bilah hilang
    if(Math.abs(top-f.p)<=2&&getComputedStyle(e).position==='fixed')return f.s?0:-f.p;
    return 0;
  };
  // header yang diubah situs (mis. baru dimunculkan saat gulir naik) langsung diberi posisi yang benar sebelum
  // sempat tergambar, walau masih di luar layar karena animasi situs
  f.seen=function(list){
    if(f.p&&f.s)list.forEach(function(m){
      [m.target].concat(Array.prototype.slice.call(m.addedNodes)).forEach(function(e){
        if(e.nodeType!==1||f.m.has(e)||e===document.body||e===document.documentElement)return;
        var c=getComputedStyle(e), t=parseFloat(c.top);
        if((c.position==='fixed'||c.position==='sticky')&&t>=0&&t<=1&&e.offsetHeight<innerHeight/2){
          // sticky yang masih di tempat asalnya dalam halaman tidak digeser
          if(c.position==='fixed'||e.getBoundingClientRect().top<=1)f.move(e,f.p,true);
        }
      });
    });
    f.later();
  };
  f.run=function(){
    f.q=0;
    f.m.forEach(function(off,e){
      if(e.__fvA&&e.__fvA.playState==='running'&&f.s===f.last)return;
      if(e.__fvA){e.__fvA.cancel();e.__fvA=null}
      f.move(e,e.isConnected?f.want(e,e.getBoundingClientRect().top-off):0);
    });
    f.last=f.s;
    if(!f.p)return;
    [1,f.p+1].forEach(function(y){[0.1,0.5,0.9].forEach(function(x){
      var e=document.elementFromPoint(innerWidth*x,y);
      for(;e&&e!==document.body&&e!==document.documentElement;e=e.parentElement){
        var c=getComputedStyle(e).position;
        if((c==='fixed'||c==='sticky')&&!f.m.has(e)){
          var r=e.getBoundingClientRect(), to=r.height<innerHeight/2?f.want(e,r.top):0;
          if(to){f.move(e,to);break}
        }
      }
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
