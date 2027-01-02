(function(p,s){
var w=window,f=w.__fvTop;
if(!f){
  f=w.__fvTop={p:0,s:0,m:new Map(),q:0};
  f.move=function(e,to){
    var from=f.m.get(e)||0; if(from===to)return;
    if(to){f.m.set(e,to);e.style.setProperty('translate','0 '+to+'px','important')}
    else{f.m.delete(e);e.style.removeProperty('translate')}
    if(e.animate)e.animate([{translate:'0 '+from+'px'},{translate:'0 '+to+'px'}],{duration:300,easing:'ease-out'});
  };
  // geseran yang dibutuhkan elemen menempel, dari posisi aslinya di layar
  f.want=function(e,top){
    if(!f.p)return 0;
    if(top<=1)return f.s?f.p:0;
    // menu fixed tanpa "top": ikut terdorong ruang di puncak halaman, jadi dinaikkan saat bilah hilang
    if(Math.abs(top-f.p)<=2&&getComputedStyle(e).position==='fixed')return f.s?0:-f.p;
    return 0;
  };
  f.run=function(){
    f.q=0;
    f.m.forEach(function(off,e){
      f.move(e,e.isConnected?f.want(e,e.getBoundingClientRect().top-off):0);
    });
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
}
f.p=p; f.s=s;
var st=document.getElementById('__fvTopCss');
if(!p){if(st)st.remove()}else{
  if(!st){st=document.createElement('style');st.id='__fvTopCss';(document.head||document.documentElement).appendChild(st)}
  st.textContent='html{padding-top:'+p+'px!important}';
}
f.run(); setTimeout(f.run,800);
})
