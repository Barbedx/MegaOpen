#pragma once

// The recovery image's one page (decision 3): choose a file, upload, start
// the main image. The SHA-256 is computed here in plain JS (an http:// page on
// the AP has no crypto.subtle) and sent as X-Sha256; the board checks it and
// the image before it boots it. ~3 kB, no external anything.
static const char RECOVERY_PAGE[] = R"HTML(<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>MegaOpen recovery</title>
<style>body{font:16px system-ui,sans-serif;margin:2em auto;max-width:30em;padding:0 1em}
button,input{font:inherit;margin:.4em 0;padding:.5em}#s{white-space:pre-wrap;color:#444}</style></head>
<body><h2>MegaOpen recovery</h2>
<p id="i">...</p>
<p><input type="file" id="f" accept=".bin"><br><button id="u">Upload</button></p>
<p><button id="m">Start the main image</button></p>
<p id="s"></p>
<script>
const $=id=>document.getElementById(id),say=t=>$('s').textContent=t;
function sha256(b){const K=[],H=[1779033703,3144134277,1013904242,2773480762,1359893119,2600822924,528734635,1541459225];
let n=2,c=0;while(c<64){let p=1;for(let d=2;d*d<=n;d++)if(n%d==0){p=0;break}if(p){K[c++]=(Math.pow(n,1/3)%1)*4294967296|0}n++}
const l=b.length,t=((l+9+63)>>6)<<6,m=new Uint8Array(t);m.set(b);m[l]=128;const v=new DataView(m.buffer);
v.setUint32(t-8,Math.floor(l/536870912));v.setUint32(t-4,l*8>>>0);const w=new Int32Array(64),r=(x,s)=>x>>>s|x<<32-s;
for(let o=0;o<t;o+=64){for(let i=0;i<16;i++)w[i]=v.getInt32(o+i*4);
for(let i=16;i<64;i++){const a=w[i-15],e=w[i-2];w[i]=(r(a,7)^r(a,18)^a>>>3)+w[i-7]+(r(e,17)^r(e,19)^e>>>10)+w[i-16]|0}
let[a,b2,c2,d,e,f,g,h]=H;for(let i=0;i<64;i++){const t1=h+(r(e,6)^r(e,11)^r(e,25))+(e&f^~e&g)+K[i]+w[i]|0,
t2=(r(a,2)^r(a,13)^r(a,22))+(a&b2^a&c2^b2&c2)|0;h=g;g=f;f=e;e=d+t1|0;d=c2;c2=b2;b2=a;a=t1+t2|0}
H[0]=H[0]+a|0;H[1]=H[1]+b2|0;H[2]=H[2]+c2|0;H[3]=H[3]+d|0;H[4]=H[4]+e|0;H[5]=H[5]+f|0;H[6]=H[6]+g|0;H[7]=H[7]+h|0}
return H.map(x=>(x>>>0).toString(16).padStart(8,'0')).join('')}
async function info(){try{const j=await(await fetch('/status')).json();
$('i').textContent='Recovery ('+(j.why=='manual'?'entered by hand':'after crashes')+'), firmware '+j.fw+', main image: '+(j.main?'present':'none');
$('m').disabled=!j.main}catch(e){$('i').textContent='no answer'}}
$('u').onclick=async()=>{const f=$('f').files[0];if(!f)return say('Choose a .bin file first.');
say('Reading...');const b=new Uint8Array(await f.arrayBuffer());say('Checking...');const h=sha256(b);
say('Uploading '+b.length+' bytes...');try{const r=await fetch('/ota',{method:'POST',body:b,headers:{'X-MegaOpen':'1','X-Sha256':h,'Content-Type':'application/octet-stream'}});
const t=await r.text();say(r.ok?'Written and checked. The main image starts now.':'Refused: '+t)}catch(e){say('Upload failed: '+e)}};
$('m').onclick=async()=>{const r=await fetch('/start-main',{method:'POST',headers:{'X-MegaOpen':'1'}});say(r.ok?'Starting the main image.':'Refused: '+await r.text())};
info();
</script></body></html>)HTML";
