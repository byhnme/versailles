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
  f.run=function(){
    f.q=0; var want=f.s?f.p:0;
    f.m.forEach(function(off,e){
      var top=e.getBoundingClientRect().top-off;
      f.move(e,e.isConnected&&top<=1?want:0);
    });
    if(!want)return;
    [0.1,0.5,0.9].forEach(function(x){
      var e=document.elementFromPoint(innerWidth*x,1);
      for(;e&&e!==document.body&&e!==document.documentElement;e=e.parentElement){
        var c=getComputedStyle(e).position;
        if((c==='fixed'||c==='sticky')&&!f.m.has(e)){
          var r=e.getBoundingClientRect();
          if(r.top<=1&&r.height<innerHeight/2){f.move(e,want);break}
        }
      }
    });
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
