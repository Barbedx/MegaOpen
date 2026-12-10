/* BoardLauncher 1.27: lightweight Canvas 2D vehicle view. No WebGL/GLB. */
(function () {
'use strict';
var $ = function(id){return document.getElementById(id);};
var bridge = window.Android || {};
var canvas = $('cv'), ctx = canvas.getContext('2d', {alpha:true});
if (!ctx) { if(bridge.error)bridge.error('Canvas 2D недоступний'); return; }
var keys=['FL','FR','RL','RR','TG'], state={speed:0,steer:0,doors:{},demo:false,lightsAuto:false,lampMask:0,lampKnown:0};
var opts={hex:'#20407a',name:'Bleu Extrême',fin:'metallic',rim:'silver'}, lamps={position:'warm',low:'warm',fog:'warm'};
function read(k){try{return JSON.parse(localStorage.getItem(k)||'{}');}catch(e){return {};}}
function save(k,v){try{localStorage.setItem(k,JSON.stringify(v));}catch(e){}}
var old=read('megane-look'); Object.keys(opts).forEach(function(k){if(typeof old[k]==='string')opts[k]=old[k];});
if(!/^#[0-9a-f]{6}$/i.test(opts.hex))opts.hex='#20407a';
var oldLamps=read('megane-lamp-colors');Object.keys(lamps).forEach(function(k){if(oldLamps[k]==='warm'||oldLamps[k]==='cold')lamps[k]=oldLamps[k];});
var palette=[['Bleu Extrême','#20407a','metallic'],['Bleu Roy','#22489c','solid'],['Bleu Encre','#1a2436','metallic'],['Bleu Ottoman','#2b4a62','metallic'],['Noir Nacré','#0d0e11','pearl'],['Gris Platine','#a6abb1','metallic'],['Gris Eclipse','#4b4f55','metallic'],['Gris Hologramme','#7d8995','pearl'],['Blanc Glacier','#e7eaed','solid'],['Rouge de Feu','#9a141b','metallic'],['Rouge Vif','#c2171d','solid'],['Vert Cuivre','#3b4a37','metallic'],['Beige Poivré','#8c7f6b','metallic'],['Jaune Sirius (RS)','#e8b800','metallic'],['Gris Boréal','#5d6670','metallic']];
var active=true, raf=0,last=0,lastDraw=0,frames=0,phase=0,speed=0,stop=2,moving=false,reported=null,travel=0,steer=0,brake=0,manualMask=null,doorPhase={},view={x:0,y:0,s:1,a:0},W=1,H=1;
keys.forEach(function(k){doorPhase[k]=0;});
function clamp(x,a,b){return Math.max(a,Math.min(b,x));}
function ease(x){return x<.5?4*x*x*x:1-4*Math.pow(1-x,3);}
function mix(a,b,x){return a+(b-a)*x;}
function shade(hex,f){var n=parseInt(hex.slice(1),16),rgb=[n>>16&255,n>>8&255,n&255];return 'rgb('+rgb.map(function(v){return Math.round(f>=0?mix(v,255,f):v*(1+f));}).join(',')+')';}
function tint(k){return lamps[k]==='warm'?'#ffd6a0':'#e1efff';}
var paths={};
function p(d){return paths[d]||(paths[d]=new Path2D(d));}
function shape(d,fill,stroke,width){var path=p(d);if(fill){ctx.fillStyle=fill;ctx.fill(path);}if(stroke){ctx.strokeStyle=stroke;ctx.lineWidth=width||1;ctx.stroke(path);}}
function line(d,color,width){shape(d,null,color,width);}
function ellipse(x,y,rx,ry,color){ctx.fillStyle=color;ctx.beginPath();ctx.ellipse(x,y,rx,ry,0,0,Math.PI*2);ctx.fill();}
function linear(x1,y1,x2,y2,stops){var g=ctx.createLinearGradient(x1,y1,x2,y2);stops.forEach(function(s){g.addColorStop(s[0],s[1]);});return g;}
function glow(x,y,r,col,a){var g=ctx.createRadialGradient(x,y,0,x,y,r);g.addColorStop(0,col);g.addColorStop(.25,col);g.addColorStop(1,'rgba(0,0,0,0)');ctx.save();ctx.globalAlpha*=a;ellipse(x,y,r,r,g);ctx.restore();}
function rect(x,y,w,h,fill){ctx.fillStyle=fill;ctx.fillRect(x,y,w,h);}
function resize(){var w=Math.max(1,canvas.clientWidth),h=Math.max(1,canvas.clientHeight),ratio=Math.min(window.devicePixelRatio||1,1.5,1280/w,800/h);var bw=Math.max(1,Math.round(w*ratio)),bh=Math.max(1,Math.round(h*ratio));if(canvas.width!==bw||canvas.height!==bh){canvas.width=bw;canvas.height=bh;} W=w;H=h;ctx.setTransform(bw/w,0,0,bh/h,0,0);}
function road(a,mask){if(a<=.001)return;ctx.save();ctx.globalAlpha=a;var hy=H*.24,cx=W*.5-steer*W*.055,ground=linear(0,hy,0,H,[[0,'#10141c'],[1,'#303740']]);rect(0,0,W,H,linear(0,0,0,H,[[0,'#080c14'],[.27,'#253249'],[.55,'#12161e'],[1,'#13161c']]));
// Low-cost fixed skyline; no per-building geometry or textures.
for(var i=0;i<31;i++){var bw=W/29,bh=H*(.025+((i*37)%11)/115);rect(i*bw-4,hy-bh,bw*.73,bh,i%3===0?'#121925':'#10151d');}
var spread=W*.77;ctx.beginPath();ctx.moveTo(cx-8,hy);ctx.lineTo(cx+8,hy);ctx.lineTo(W*.5+spread,H);ctx.lineTo(W*.5-spread,H);ctx.closePath();ctx.fillStyle=ground;ctx.fill();
function point(lane,z){return [mix(cx,W*.5+lane*spread,z),hy+(H-hy)*z];}
function laneLine(lane,color,w){var f=point(lane,0),t=point(lane,1);ctx.beginPath();ctx.moveTo(f[0],f[1]);ctx.lineTo(t[0],t[1]);ctx.strokeStyle=color;ctx.lineWidth=w;ctx.stroke();}
laneLine(-1,'#a7b0ba',1.6);laneLine(1,'#a7b0ba',1.6);
[-1/3,1/3].forEach(function(lane){for(var j=0;j<12;j++){var d=((j/12+travel)%1),z=d*d,z2=Math.min(1,Math.pow(d+.038,2));var f=point(lane,z),t=point(lane,z2);ctx.beginPath();ctx.moveTo(f[0],f[1]);ctx.lineTo(t[0],t[1]);ctx.strokeStyle='#d9e2e9';ctx.lineWidth=mix(.5,4.5,z);ctx.stroke();}});
// Lane guidance is a softly fading blue strip, not an expensive shader.
var l=point(-.18,.72),r=point(.18,.72);ctx.beginPath();ctx.moveTo(cx,hy);ctx.lineTo(r[0],r[1]);ctx.lineTo(l[0],l[1]);ctx.closePath();ctx.fillStyle=linear(0,hy,0,r[1],[[0,'rgba(56,110,245,0)'],[.8,'rgba(56,110,245,.13)'],[1,'rgba(56,110,245,.04)']]);ctx.fill();
for(var j=0;j<9;j++){var d=((j/9+travel)%1),z=d*d*.70;var f=point(-.15,z),t=point(.15,z);ctx.beginPath();ctx.moveTo(f[0],f[1]);ctx.lineTo((f[0]+t[0])/2,f[1]+3+z*9);ctx.lineTo(t[0],t[1]);ctx.strokeStyle='rgba(85,133,255,'+(z*.60+.12)+')';ctx.lineWidth=.8+z*2;ctx.stroke();}
if(mask&16||mask&8){var beam=ctx.createRadialGradient(W*.5,H*.55,4,W*.5,H*.48,H*((mask&16)?0.42:0.27));beam.addColorStop(0,lamps.low==='warm'?'rgba(255,214,160,.14)':'rgba(225,239,255,.14)');beam.addColorStop(1,'rgba(0,0,0,0)');ctx.fillStyle=beam;ctx.fillRect(0,hy,W,H-hy);}
ctx.restore();}
// Orthographic top-view estate silhouette, with long roof, tapered bonnet,
// rear quarter glass, tall tail lamps, wheel arches and four independent doors.
var shell='M-52 -183 Q-70 -179 -76 -157 L-80 -126 Q-76 -104 -75 -86 L-78 102 Q-78 123 -76 145 L-72 169 Q-68 184 -49 188 L49 188 Q68 184 72 169 L76 145 Q78 123 78 102 L75 -86 Q76 -104 80 -126 L76 -157 Q70 -179 52 -183 Q0 -190 -52 -183Z';
function paintGradient(){return linear(-82,0,82,0,[[0,shade(opts.hex,-.40)],[.11,shade(opts.hex,.05)],[.28,shade(opts.hex,.30)],[.45,shade(opts.hex,opts.fin==='matte'?0.09:0.20)],[.68,opts.hex],[.91,shade(opts.hex,-.15)],[1,shade(opts.hex,-.50)]]);}
function glassGradient(){return linear(-60,-120,60,100,[[0,'#43586a'],[.17,'#203441'],[.42,'#101b26'],[.72,'#132431'],[1,'#2d4251']]);}
function lampShape(d,on,col,x,y,r){shape(d,on?col:'#455460',on?'#ffffff':'#85929c',on?0.9:0.65);if(on)glow(x,y,r,col,.49);}
function carTop(mask){var paint=paintGradient(),glass=glassGradient(),edge=shade(opts.hex,-.54),highlight=shade(opts.hex,.47);
ctx.save();ctx.shadowColor='rgba(0,0,0,.75)';ctx.shadowBlur=10;ctx.shadowOffsetY=8;ellipse(3,7,91,191,'rgba(0,0,0,.48)');ctx.restore();
// Four tires and rims, front tires steer.
[-1,1].forEach(function(s){[-118,121].forEach(function(y){ctx.save();ctx.translate(s*71,y);if(y<0)ctx.rotate(steer*.25);shape('M-13 -26 Q-13 -30 -9 -31 H9 Q13 -30 13 -26 V26 Q13 30 9 31 H-9 Q-13 30 -13 26Z','#080b10','#343d45',1.3);line('M-9 -23V23 M9 -23V23','#272e34',1);var rim=opts.rim==='black'?'#222930':opts.rim==='graphite'?'#68747e':'#aab8c2';rect(s===-1?-13:9,-16,4,32,rim);ctx.restore();});});
// Main stamped body and front/rear bumper trim.
shape(shell,paint,edge,2.2);shape('M-55 -184 Q0 -190 55 -184 L68 -175 Q0 -179 -68 -175Z',shade(opts.hex,-.34),edge,.8);shape('M-58 180 Q0 184 58 180 L50 189 H-50Z',shade(opts.hex,-.45));
// Sculpted hood, front grille and diamond badge.
shape('M-60 -160 Q0 -173 60 -160 L56 -91 Q0 -107 -56 -91Z',linear(0,-165,0,-85,[[0,shade(opts.hex,-.20)],[.38,shade(opts.hex,.26)],[1,shade(opts.hex,.03)]]),edge,1.1);
line('M-56 -151L-46 -103 M56 -151L46 -103',highlight,1);line('M-61 -166Q0 -178 61 -166',highlight,1.2);
shape('M-38 -178H-8L-12 -169H-42Z M38 -178H8L12 -169H42Z','#111920','#6c7a83',.8);line('M-35 -174H-13 M13 -174H35','#83909a',1);
shape('M0 -181 L6 -175 L0 -168 L-6 -175Z','#c6d0d7','#28313a',.8);shape('M0 -177L2 -175L0 -172L-2 -175Z','#35404a');
// Passenger glazing, roof and the long rear cargo windows.
shape('M-55 -90 Q0 -106 55 -90 L62 -63 Q0 -69 -62 -63Z',glass,'#73828d',1.5);line('M-48 -85Q0 -96 48 -85','#a1b4c0',1.1);line('M-49 -66L-7 -72 M4 -71L49 -66','#71818b',1.3);
shape('M-61 -61 Q0 -66 61 -61 L65 115 Q0 131 -65 115Z',glass,'#141d27',1.5);
shape('M-50 -51 Q0 -55 50 -51 L52 117 Q0 126 -52 117Z',linear(-52,-40,52,100,[[0,shade(opts.hex,-.15)],[.3,shade(opts.hex,.23)],[.65,opts.hex],[1,shade(opts.hex,-.20)]]),edge,1.1);
// Roof rails and long station-wagon rear quarter windows.
[-1,1].forEach(function(s){ctx.save();ctx.scale(s,1);shape('M55 61L68 67L69 117L57 123Z',glass,'#6c7b86',.9);line('M52 -31L54 104','#1b232c',5);line('M52 -31L54 104','#929da5',1.1);line('M66 125L69 144',highlight,1);ctx.restore();});
shape('M-55 128 Q0 138 55 128 L60 163 Q0 172 -60 163Z',glass,'#788994',1.3);line('M-40 157L30 160','#7d8a95',1.4);line('M-55 170Q0 179 55 170',highlight,1.3);
// Draw open door recess, then each independently pivoted door. The doors
// occupy only the edge of the cabin: no box overlays covering the windows.
function door(k,s,y,len){var open=ease(doorPhase[k]);ctx.save();ctx.scale(s,1);if(open>.001){shape('M58 '+(y+1)+'H77V'+(y+len-1)+'H57Z','#101820','#3c4851',1);if(open>.05)glow(86,y+len*.8,30,'#e1efff',.22*open);}
ctx.translate(74,y);ctx.rotate(-open*.80);var d='M-13 0L3 3 Q5 '+(len*.5)+' 3 '+(len-3)+'L-13 '+len+'Z';// bounded dynamic path names (fixed lengths)
shape(d,paint,edge,1.3);shape('M-12 5H-4V'+(len-7)+'H-12Z',glass,'#83919c',.65);line('M0 10L0 '+(len-10),highlight,.9);line('M1 '+(len-18)+'V'+(len-9),'#b9c6ce',2.2);if(open>.05)glow(4,len-5,12,'#f3f8ff',.8*open);ctx.restore();}
door('FL',-1,-62,62);door('FR',1,-62,62);door('RL',-1,2,58);door('RR',1,2,58);
[-1,1].forEach(function(s){ctx.save();ctx.scale(s,1);shape('M72 -67L83 -73Q96 -76 99 -66L96 -58L77 -59Z',paint,edge,1.1);line('M82 -61L95 -63','#a9b6bf',1.5);ctx.restore();});
if(doorPhase.TG>.001){var op=ease(doorPhase.TG);shape('M-62 129Q0 139 62 129V179H-62Z','#121a24','#58646d',1.2);ctx.save();ctx.translate(0,op*35);shape('M-62 132Q0 139 62 132L62 174Q0 184 -62 174Z',paint,edge,1.4);shape('M-53 135Q0 142 53 135V164Q0 173 -53 164Z',glass,'#758692',1);ctx.restore();}
// Optical segments: inner position lamps, central headlamps, outer indicators,
// fog lamps, rear vertical lamps and third brake light. Live CAN phase is exact.
var pos=!!(mask&28),head=!!(mask&24),high=!!(mask&16),fog=!!(mask&32),stopOn=!!(mask&64);
[-1,1].forEach(function(s){ctx.save();ctx.scale(s,1);var turn=!!(mask&(s===-1?1:2));shape('M39 -173 Q65 -174 71 -160 L75 -141 L59 -145 L40 -159Z','#a3b2be','#d1dae2',1);lampShape('M41 -171L53 -168L53 -158L42 -161Z',pos,tint('position'),46,-165,10);lampShape('M55 -168L66 -164L70 -151L56 -156Z',head,tint('low'),62,-160,high?20:12);lampShape('M69 -160L74 -143L66 -147Z',turn,'#ff9a12',71,-151,15);ellipse(57,-178,6,3,fog?tint('fog'):'#45505a');if(fog)glow(57,-178,12,tint('fog'),.6);
shape('M66 123Q76 126 75 142L71 171L61 174L64 147Z','#61212b','#a84a51',.8);lampShape('M67 127L73 130L73 143L65 141Z',turn,'#ff9a12',70,136,18);lampShape('M65 145L73 147L70 169L62 171Z',pos||stopOn,stopOn?'#ff4245':'#c62636',68,157,stopOn?18:9);ctx.restore();});
shape('M-24 173H24V177H-24Z',stopOn?'#ff4a4f':'#542229');if(stopOn)glow(0,175,13,'#ff4245',.55);
}

// Pre-rendered perspective projection of the original GLB. Only current and recent
// door combinations are decoded; no geometry, WebGL, or per-frame pixel processing.
var spriteCache={},spriteOrder=[],driveCurrent=null,drivePrevious=null,driveChanged=0,driveNow=0;
function spriteFor(bits){
 var key=('0'+bits).slice(-2),e=spriteCache[key];if(e)return e;
 e={key:key,ready:false,stamp:''};spriteCache[key]=e;spriteOrder.push(key);
 var img=new Image();img.onload=function(){
  try{var raw=document.createElement('canvas');raw.width=768;raw.height=384;var c=raw.getContext('2d');c.drawImage(img,0,0);e.base=c.getImageData(0,0,384,384);e.labels=c.getImageData(384,0,384,384);e.canvas=document.createElement('canvas');e.canvas.width=e.canvas.height=384;e.ctx=e.canvas.getContext('2d');e.ready=true;raw.width=raw.height=1;}
  catch(err){e.failed=true;if(bridge.log)bridge.log('2D sprite: '+err.message);}wake();
 };img.onerror=function(){e.failed=true;if(bridge.log)bridge.log('2D sprite not found: '+key);wake();};
 img.src=typeof window.__huSpriteUrl==='function'?window.__huSpriteUrl(key):'drive2d/'+key+'.png';return e;
}
function trimSprites(keep){for(var i=0;spriteOrder.length>3&&i<spriteOrder.length;){var k=spriteOrder[i],e=spriteCache[k];if(e===driveCurrent||e===drivePrevious||e===keep){i++;continue;}if(e.canvas)e.canvas.width=e.canvas.height=1;delete spriteCache[k];spriteOrder.splice(i,1);}}
function coloredSprite(e,mask){if(!e||!e.ready)return null;var stamp=opts.hex+':'+opts.fin+':'+opts.rim+':'+(mask&95);if(e.stamp===stamp)return e.canvas;
 var src=e.base.data,ids=e.labels.data,d=e.ctx.createImageData(384,384),out=d.data,n=parseInt(opts.hex.slice(1),16),col=[n>>16&255,n>>8&255,n&255],rim=opts.rim==='black'?.24:opts.rim==='graphite'?.55:1;
 out.set(src);for(var i=0;i<out.length;i+=4){if(!src[i+3])continue;var id=Math.round(ids[i]/32),val=src[i]/132;
  if(id===1){for(var j=0;j<3;j++)out[i+j]=col[j]*val+Math.max(0,val-1)*(opts.fin==='matte'?30:85);}
  else if(id===2){for(var j=0;j<3;j++)out[i+j]=src[i+j]*rim;}
  else if((id===3&&(mask&1))||(id===4&&(mask&2))){out[i]=255;out[i+1]=166;out[i+2]=32;}
  else if((id===5&&(mask&92))||(id===6&&(mask&64))){var bright=!!(mask&64);out[i]=bright?255:195;out[i+1]=bright?48:25;out[i+2]=bright?42:30;}
 }
 e.ctx.putImageData(d,0,0);e.stamp=stamp;return e.canvas;
}
function driveBits(){var b=0;keys.forEach(function(k,i){if(state.doors[k])b|=1<<i;});return b;}
function carDrive(mask){
 var want=spriteFor(driveBits());if(want.ready&&want!==driveCurrent){drivePrevious=driveCurrent;driveCurrent=want;driveChanged=driveNow;}
 if(!driveCurrent){var fallback=spriteFor(0);if(fallback.ready)driveCurrent=fallback;}
 trimSprites(want);if(!driveCurrent)return false;
 // Ground contact and door courtesy lighting; all geometry remains in the sprite.
 ctx.save();ctx.shadowColor='rgba(0,0,0,.55)';ctx.shadowBlur=13;ctx.shadowOffsetY=5;ellipse(0,110,88,27,'rgba(0,0,0,.52)');ctx.restore();
 keys.slice(0,4).forEach(function(k,i){if(doorPhase[k]>.05)glow((i%2?1:-1)*96,i<2?-26:24,27,'#e1efff',.28*doorPhase[k]);});
 var blend=drivePrevious?ease(clamp((driveNow-driveChanged)/260,0,1)):1;
 if(blend<1){var old=coloredSprite(drivePrevious,mask);if(old){ctx.save();ctx.globalAlpha*=1-blend;ctx.drawImage(old,-192,-192);ctx.restore();}}
 var cur=coloredSprite(driveCurrent,mask);if(cur){ctx.save();ctx.globalAlpha*=blend;ctx.drawImage(cur,-192,-192);ctx.restore();}
 if(blend>=1)drivePrevious=null;
 // A subtle glow on the actual rear light sections; the pixels themselves are recolored above.
 [-1,1].forEach(function(side){if(mask&(side<0?1:2))glow(side*79,55,16,'#ff9a12',.30);if(mask&64)glow(side*79,69,17,'#ff3434',.28);});
 return true;
}
spriteFor(0);
function currentMask(now){if(!state.demo)return (state.lampMask||0)&(state.lampKnown||0)&127;var blink=(now%640)<320;if(manualMask!==null)return blink?manualMask:manualMask&~3;var m=state.lightsAuto&&phase>.5?12:0;if(blink&&speed>3&&Math.abs(state.steer)>900)m|=state.steer<0?1:2;if(brake>.25)m|=64;return m;}
function draw(now){resize();ctx.clearRect(0,0,W,H);driveNow=now;var a=ease(phase),mask=currentMask(now);road(a,mask);var parkScale=Math.min(W/460,H/575),driveScale=Math.min(W/760,H/680);var laneShift=steer*W*.035,dx=W*.5-laneShift,dy=H*.73-135*driveScale;
 var ps=Math.max(.05,mix(parkScale,parkScale*.82,a)),py=mix(H*.46,H*.49,a),pa=mix(-.83,-.28,a);view={x:W*.5,y:py,s:ps,a:pa,drive:false};
 if(a>.5)view={x:dx,y:dy,s:driveScale,a:0,drive:true};
 var hasSprite=!!(driveCurrent&&driveCurrent.ready)||spriteFor(0).ready;
 if(a<.999||!hasSprite){ctx.save();ctx.globalAlpha=hasSprite?1-a:1;ctx.translate(W*.5,py);ctx.rotate(pa);ctx.scale(ps,ps);carTop(mask);ctx.restore();}
 if(a>.001){ctx.save();ctx.globalAlpha=a;ctx.translate(dx,dy);ctx.scale(driveScale,driveScale);carDrive(mask);ctx.restore();}
 frames++;$('warn').style.display=keys.some(function(k){return !!state.doors[k];})&&speed>1?'block':'none';}
function report(){if(reported!==moving){reported=moving;if(bridge.driveProgress)bridge.driveProgress(phase,moving);}}
function wake(){if(active&&!raf){last=0;lastDraw=0;raf=requestAnimationFrame(tick);}}
function tick(now){raf=0;if(!active)return;var dt=last?Math.min(.12,(now-last)/1000):0;last=now;var prev=speed;speed+=(Math.max(0,state.speed)-speed)*(1-Math.pow(.001,dt));if(Math.abs(speed-state.speed)<.03)speed=Math.max(0,state.speed);steer+=(clamp(state.steer/2000,-1,1)-steer)*(1-Math.pow(.003,dt));if(speed>.3)stop=0;else stop+=dt;moving=speed>.3||(phase>0&&stop<1.4);report();phase=clamp(phase+(moving?dt:-dt)/1.35,0,1);if(speed>0)travel=(travel+dt*Math.min(2.5,speed/55))%1;brake+=( (prev-speed>dt*3?1:0)-brake)*(1-Math.pow(.005,dt));var anim=false;keys.forEach(function(k){var target=state.doors[k]?1:0,d=target-doorPhase[k];doorPhase[k]=Math.abs(d)<.001?target:clamp(doorPhase[k]+clamp(d,-dt*2.7,dt*2.7),0,1);if(doorPhase[k]!==target)anim=true;});if(!lastDraw||now-lastDraw>=31){draw(now);lastDraw=now;}var blink=state.demo&&((manualMask!==null&&(manualMask&3))||(manualMask===null&&speed>3&&Math.abs(state.steer)>900));if(speed>.3||phase>0||anim||blink||Math.abs(speed-state.speed)>.03||Math.abs(steer-clamp(state.steer/2000,-1,1))>.01||brake>.02){raf=requestAnimationFrame(tick);}else{draw(now);last=0;}}
function sync(){ $('customCol').value=opts.hex;$('hexOut').textContent=opts.hex.toUpperCase();$('swNow').style.background=opts.hex;document.querySelectorAll('.swb').forEach(function(b){b.classList.toggle('on',b.dataset.h===opts.hex);});document.querySelectorAll('#segFin button').forEach(function(b){b.classList.toggle('on',b.dataset.v===opts.fin);});document.querySelectorAll('#segRim button').forEach(function(b){b.classList.toggle('on',b.dataset.v===opts.rim);});document.querySelectorAll('[data-lamp-color]').forEach(function(b){b.classList.toggle('on',lamps[b.dataset.lampColor]===b.dataset.v);});save('megane-look',Object.assign({},old,opts));save('megane-lamp-colors',lamps);wake();}
palette.forEach(function(c){var b=document.createElement('button'),i=document.createElement('i'),t=document.createElement('span');b.className='swb';b.dataset.h=c[1];i.style.background=c[1];t.textContent=c[0];b.appendChild(i);b.appendChild(t);b.onclick=function(){opts.name=c[0];opts.hex=c[1];opts.fin=c[2];sync();};$('swg').appendChild(b);});
$('customCol').oninput=function(e){opts.hex=e.target.value;opts.name='Свій колір';sync();};document.querySelectorAll('#segFin button').forEach(function(b){b.onclick=function(){opts.fin=b.dataset.v;sync();};});document.querySelectorAll('#segRim button').forEach(function(b){b.onclick=function(){opts.rim=b.dataset.v;sync();};});document.querySelectorAll('[data-lamp-color]').forEach(function(b){b.onclick=function(){lamps[b.dataset.lampColor]=b.dataset.v;sync();};});
function popup(on){$('colPop').classList.toggle('open',on);if(bridge.popup)bridge.popup(on);}
$('btnClosePop').onclick=function(){popup(false);};$('btnColor').onclick=function(){popup(true);};
var hold=0,down=null;function clearHold(){if(hold)clearTimeout(hold);hold=0;down=null;}
function hit(e){var r=canvas.getBoundingClientRect(),x=(e.clientX-r.left)*W/r.width-view.x,y=(e.clientY-r.top)*H/r.height-view.y,c=Math.cos(view.a),s=Math.sin(view.a);return {x:(x*c+y*s)/view.s,y:(-x*s+y*c)/view.s};}
canvas.addEventListener('pointerdown',function(e){if(!e.isPrimary||e.button!==0)return;clearHold();if($('colPop').classList.contains('open')){popup(false);return;}var q=hit(e);if(view.drive?(Math.abs(q.x)<165&&q.y>-85&&q.y<140):(Math.abs(q.x)<100&&Math.abs(q.y)<195)){down={x:e.clientX,y:e.clientY,q:q};hold=setTimeout(function(){clearHold();popup(true);},2000);}});
canvas.addEventListener('pointermove',function(e){if(down&&Math.hypot(e.clientX-down.x,e.clientY-down.y)>8)clearHold();});canvas.addEventListener('pointerup',function(){if(down&&state.demo){var q=down.q,k=null;if(view.drive){if(q.y>18&&Math.abs(q.x)<64)k='TG';else if(Math.abs(q.x)>48&&q.y>-67&&q.y<72)k=(q.y<-12?'F':'R')+(q.x<0?'L':'R');}else{if(q.y>128)k='TG';else if(Math.abs(q.x)>52&&q.y>=-62&&q.y<60)k=(q.y<0?'F':'R')+(q.x<0?'L':'R');}if(k&&bridge.door)bridge.door(k);}clearHold();});['pointercancel','pointerleave','lostpointercapture'].forEach(function(n){canvas.addEventListener(n,clearHold);});canvas.addEventListener('contextmenu',function(e){e.preventDefault();});
window.HU={update:function(s){var changed=false;['speed','steer','demo','lightsAuto','lampMask','lampKnown'].forEach(function(k){if(typeof s[k]===typeof state[k]){var v=k==='speed'?Math.max(0,Number(s[k])||0):s[k];if(v!==state[k]){state[k]=v;changed=true;}}});if(s.doors){if(keys.some(function(k){return !!state.doors[k]!==!!s.doors[k];}))changed=true;state.doors=s.doors;}if(changed)wake();},setDemoLampMask:function(m){var next=m===null||m===undefined?null:(Number(m)||0)&127;if(next!==manualMask){manualMask=next;wake();}},setGraphics:function(){},setActive:function(v){active=!!v;if(active){reported=null;wake();}else{if(raf)cancelAnimationFrame(raf);raf=0;clearHold();}},resetView:function(){wake();},getGraphics:function(){return {mode:'simple',fps:30,model:'2d',modelTriangles:0,targetTriangles:0,loading:false,renderer:'canvas2d'};},stats:function(){return {frames:frames,active:active,triangles:0,renderer:'canvas2d',scheduled:!!raf,phase:phase,doorPhase:Object.assign({},doorPhase),lampMask:currentMask(performance.now())};},lampState:function(){return {mask:state.lampMask,known:state.lampKnown,demo:state.demo,look:Object.assign({},lamps)};}};
window.addEventListener('resize',wake);$('hint').style.opacity=0;$('loading').style.display='none';sync();draw(performance.now());if(bridge.ready)bridge.ready(keys.join(','));
})();
