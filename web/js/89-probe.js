/* ---------- Проби дисплея AFFA3 (docs/affa3-protocol.md §4) ----------
   Картка на «Сервісі» (режим розробника). Сесія: шина панелі пишеться в кільце
   й у запис (cap, шина 1) лише поки сесія увімкнена (POST /api/display/probe arm=,
   сама гасне через 20 хв), щоб скло не забирала медіа — утримання без строку
   (/api/display/release ms=0), на початку стрілка в 48×48, бо пробуємо «текст
   при картинці». Проба: кадр(и) проби одразу (мітка Pnn у журналі) → фото → вердикт →
   «Pnn END» → перевірка registered. Кожен крок — мітка в лозі й у записі. */
const PB_ARM=1200;
/* стрілка 48×48 з OEM-логу навігатора (navi start.csv, другий кадр 1F1), 288 Б */
const PB_ARROW='00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 0C 00 00 00 00 00 1C 00 00 00 00 00 78 00 00 00 00 01 E8 00 00 00 00 07 D0 00 00 00 00 1F 90 00 00 00 00 7F 20 00 00 00 01 FE 20 00 00 00 07 FC 40 00 00 00 1F F8 40 00 00 00 7F F0 80 00 00 01 FF E0 80 00 00 07 FF C1 00 00 00 3F FF 81 00 00 00 0F FF 02 00 00 00 03 FE 02 00 00 00 00 FC 04 00 00 00 00 38 04 00 00 00 00 10 08 00 00 00 00 08 08 00 00 00 00 04 10 00 00 00 00 04 10 00 00 00 00 02 20 00 00 00 00 02 20 00 00 00 00 01 40 00 00 00 00 01 40 00 00 00 00 00 80 00 00 00 00 00 80 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 03 3D E1 E6 33 80 04 A1 01 29 4A 40 04 B9 C1 C9 7A 40 04 A1 01 29 4A 40 03 21 01 26 4B 80 00 00 00 00 00 00'.split(' ').map(h=>parseInt(h,16));
const pbA=s=>[...s].map(c=>c.charCodeAt(0)&127);
/* повідомлення з PCI першого кадру, як воно йде на шину (бібліотека додає лише 2n) */
const pbMsg=p=>p.length<=7?[p.length,...p]:[0x10|(p.length>>8),p.length&255,...p];
/* текст: <cmd> icon bank2 src fmt loc + комірки (CarminatDisplay::setTextStyled, loc — §3.3) */
const pbT=(cells,o={})=>[o.cmd??0x77,o.icon??0x55,o.bank2??0x55,o.src??0xFF,o.fmt??0x60,o.loc??0x01,...(Array.isArray(cells)?cells:pbA(cells))];
/* картинка 1F1: заголовок стартовий (як бібліотека) або OEM у веденні ([11]=12, нулі) */
const PB_HDR_BOOT=[0x21,0x0B,0x00,0x25,0x41,0x42,0x43,0x44,0x45,0x46,0x00,0x01,0x30,0x30];
const PB_HDR_NAV=[0x21,0x0B,0,0,0,0,0,0,0,0,0,0x12,0x30,0x30];
const pbPic=h=>({id:'1F1',b:[...h,...PB_ARROW]});
const R1='ROW1ABCD',R2='ROW2EFGH',R3='ROW3IJKL',R16=R1+R2;
const tx=(cells,o)=>({id:'151',b:pbT(cells,o)});
const info=(loc,cells)=>({id:'151',b:[0x76,0x60,loc,...pbA(cells.padEnd(8,' '))]});
/* log: проба пише свої байти в журнал (нові проби з прошивки) */
const pb=(id,g,sends,tick,log)=>({id,g,sends,tick:!!tick,log:!!log});
/* вулиця біля картинки (реверс прошивки Carminat, docs/affa3-reverse.md §6.5,
   гілка research/affa3-reverse): B3 52 · 15-байтне поле (3E 00 = «>» поточна вулиця,
   інакше нулі) · назва (15 символів, 14 після «>») · 00; шлеться ПІСЛЯ картинки
   ведення ([11]=12), панель сама переносить на 2-й рядок */
const pbStreet=(name,flag=true)=>({id:'151',b:[0xB3,0x52,...(flag?[0x3E,0x00]:[0,0]),...Array(13).fill(0),...pbA(name),0x00]});
/* текст / число на картинці без бітмапа: 29 0B [2]режим (1 текст, 2 число) [3]число [4..8] 5 символів 00 00 */
const pbPicText=(mode,num,txt)=>({id:'151',b:[0x29,0x0B,mode,num,...pbA(txt.padEnd(5,'\0').slice(0,5)),0x00,0x00]});
const PB_HDR_NAVTXT=[0x21,0x0B,0x01,0x01,...pbA('250 M'),0,0,0x12,0x30,0x30];
/* ---- проби з байтів прошивки OEM (RENAULT_SH1 6.0.4; docs/OEM-FIRMWARE.md в AffaDisplay).
   Нічого вигаданого: кожен кадр — те, що будує названа функція. Картинка — чиста стрілка:
   та сама з navi start, але рядки 40..47 (пікселі напису «OFF ROAD») нулі. Кожна проба
   пише свої байти в журнал (мітки по 16 байтів). */
const PB_ARROW_CLEAN=PB_ARROW.map((b,i)=>i<240?b:0);
const pbPicC=h=>({id:'1F1',b:[...h,...PB_ARROW_CLEAN]});
/* та сама стрілка, дзеркально (кожен рядок 6 байтів задом наперед, біти теж): друга фаза анімації */
const pbRev8=b=>{let r=0;for(let i=0;i<8;i++)r=(r<<1)|((b>>i)&1);return r};
const PB_ARROW_MIRROR=PB_ARROW_CLEAN.map((_,i)=>{const row=Math.floor(i/6),col=i%6;return pbRev8(PB_ARROW_CLEAN[row*6+5-col])});
/* картинка без боксу (21 0B тип 10), wait — пауза перед кадром, мс */
const pbPicOnly=(bits,wait)=>({id:'1F1',b:[...PB_HDR_PLAIN,...bits],wait});
/* заголовок картинки FUN_090f87a4: [2] режим, [3] число, [4..8] текст, [11] тип, [12..13] 30 30 */
const PB_HDR_PLAIN=[0x21,0x0B,0,0,0,0,0,0,0,0,0,0x10,0x30,0x30];               /* тип 10, поза веденням */
const PB_HDR_300=[0x21,0x0B,0x01,0x00,...pbA('300m'),0x00,0x00,0x00,0x12,0x30,0x30]; /* режим 1, «300m», ведення */
/* вікно з рядками біля картинки FUN_090f76d8: 21 05 FF 50 90 49, нулі до байта 32, три слоти
   рядків (завжди три), кожен по центру в 17 (FUN_090f764c: (17-n)/2 пробілів) і 0D; порожній
   слот — лише 0D; решта 00 до 0x69 байтів. Далі картинка з типом 10. */
const pbRowC=s=>s?' '.repeat((17-s.length)>>1)+s:'';
const pbBox17=rows=>{const b=[0x21,0x05,0xFF,0x50,0x90,0x49,...Array(26).fill(0)];
 for(let i=0;i<3;i++)b.push(...pbA(pbRowC(rows[i]||'')),0x0D);while(b.length<0x69)b.push(0);return {id:'151',b}};
/* вулиця з префіксом FUN_090f72ae: B3 52, поле префікса 15 байтів (текст, решта 00), вулиця, 00.
   «3» + «REPUBLIQUE PLACE DE LA» — фото OEM-магнітоли (власник); «>» — префікс Becker.
   Порядок як у FUN_090f76d8 і navi start: спершу 151 (вулиця), потім 1F1 (картинка) */
const pbStreetP=(pre,name)=>{const f=pbA(pre);while(f.length<15)f.push(0);return {id:'151',b:[0xB3,0x52,...f,...pbA(name),0x00]}};
/* власний текст з поля вводу картки (ASCII, до 14 після «>») */
const pbCustom=()=>{const el=document.getElementById('pbText');return ((el&&el.value)||'LITOMSKA, ULIC').slice(0,14)};
/* порядок: точні проби з реверсу першими, далі за власником простий текст 77 при картинці */
const PB_STEPS=[
 pb('S1','S',[pbPic(PB_HDR_NAV),pbStreet('LITOMSKA, ULIC')]),
 pb('S2','S',()=>[pbPic(PB_HDR_NAV),pbStreet(pbCustom())]),
 pb('S3','S',[pbPic(PB_HDR_NAV),pbStreet('LITOMSKA, ULICA')]),
 pb('S4','S',[pbPic(PB_HDR_NAV),pbStreet('LITOMSKA, ULICA',false)]),
 pb('S5','S',[pbStreet('LITOMSKA, ULIC')]),
 pb('S6','S',[pbStreetP('3','REPUBLIQUE PLACE DE LA'),pbPicC(PB_HDR_NAV)],false,true),
 pb('S7','S',[pbStreetP('>','LITOMSKA, ULICA 12345'),pbPicC(PB_HDR_NAV)],false,true),
 pb('X1','X',[pbPicText(1,1,'250 M')]),
 pb('X2','X',[pbPicText(2,7,'')]),
 pb('X3','X',[pbPic(PB_HDR_NAVTXT)]),
 pb('X4','X',[pbPicC(PB_HDR_300)],false,true),
 pb('T1','T',[tx(R1)]),
 pb('T2','T',[tx(R16)]),
 pb('T3','T',[tx([...pbA(R1),0x0D,...pbA(R2)])]),
 pb('T4','T',[tx([...pbA(R1),0x10,...pbA(R2)])]),
 pb('T5','T',[tx(R1,{loc:0x21}),tx(R2,{loc:0x24})]),
 pb('T6','T',[tx(R1,{loc:0x20}),tx(R2,{loc:0x24})]),
 pb('T7','T',[tx(R1,{loc:0x20}),tx(R2,{loc:0x25})]),
 pb('T8','T',[tx(R16,{loc:0x21})]),
 pb('T9','T',[tx(R16,{loc:0x03})]),
 pb('T10','T',[tx(R16,{loc:0x02})]),
 pb('T11','T',[tx(R1,{loc:0x23}),tx(R2,{loc:0x26})]),
 ...[0x7F,0x7E,0x7D,0x7C,0x7B,0x7A,0x79,0x78,0x75,0x73,0x72,0x71].map(c=>pb('C'+h2(c),'C',[tx(R16,{cmd:c})])),
 pb('I1','I',[info(0x40,R1),info(0x44,R2),info(0x48,R3)]),
 pb('I2','I',[info(0x20,R1),info(0x24,R2)]),
 pb('I3','I',[info(0x21,R1),info(0x24,R2)]),
 pb('N1','N',[pbPic(PB_HDR_NAV)]),
 pb('N2','N',[pbPic(PB_HDR_BOOT)]),
 pb('P1','P',[pbBox17(['MEGANE CC','12.6 V']),pbPicC(PB_HDR_PLAIN)],false,true),
 pb('P2','P',[pbBox17(['MEGANE CC','12.6 V','92 C']),pbPicC(PB_HDR_PLAIN)],false,true),
 /* бокс один раз, далі лише картинки 21 0B (тип 10) без боксу: чи лишається текст? (варіант Б екранів-боксів) */
 pb('P3','P',[pbBox17(['MEGANE CC','12.6 V','92 C']),pbPicC(PB_HDR_PLAIN),...[0,1,2,3,4,5,6,7].map(i=>pbPicOnly(i%2?PB_ARROW_CLEAN:PB_ARROW_MIRROR,400))],false,true),
];
/* Лише байти OEM (власник, форма #304, 2026-12-13): крок, що шле кадр, якого OEM не слав,
   вимкнено, не видалено. Доказ — 24 записи re/captures (151 шле лише 77 55 55 FF 60 01 + 8
   комірок, 76 60 41/44/48 + 8, B3 52) або образ RENAULT_SH1_6.0.4 (B3 52: FUN_090f72ae,
   3E 00 + ≤14 або 00 + ≤15; 29 0B / 21 0B: FUN_090f878e, режим 1 лише з [3]=00; бокс 21 05
   FF 50 90 49 + картинка тип 10: FUN_090f76d8). Повернути крок — прибрати його рядок тут. */
const PB_OFF={
 S3:'3E 00 + 15 chars; OEM cuts at 14 (FUN_090f72ae)',
 S6:"field '3' + 22 chars; OEM field 3E 00 or 00, name <=14/15",
 S7:'3E 00 + 21 chars; OEM name <=14',
 X1:'29 0B 01 01: OEM mode 1 has [3]=00 (FUN_090f878e)',
 X3:'21 0B 01 01: OEM mode 1 has [3]=00 (FUN_090f878e)',
 T2:'77 with 16 cells; OEM 8',T8:'77 with 16 cells, loc 21; OEM 8, loc 01',
 T9:'77 with 16 cells, loc 03; OEM 8, loc 01',T10:'77 with 16 cells, loc 02; OEM 8, loc 01',
 T3:'77 with 17 cells + 0D; OEM 8',T4:'77 with 17 cells + 10; OEM 8',
 T5:'77 loc 21/24; OEM loc 01',T6:'77 loc 20/24; OEM loc 01',T7:'77 loc 20/25; OEM loc 01',T11:'77 loc 23/26; OEM loc 01',
 I1:'76 60 40; OEM loc 41/44/48',I2:'76 60 20/24; OEM loc 41/44/48',I3:'76 60 21/24; OEM loc 41/44/48',
};
for(const s of PB_STEPS){if(s.g==='C')PB_OFF[s.id]='first byte '+s.id.slice(1)+' on 151 never sent by OEM (77, 76 only)';if(PB_OFF[s.id])s.off=PB_OFF[s.id]}
const PB_GROUPS=['P','S','X','T','C','I','N'];
const pbSends=s=>typeof s.sends==='function'?s.sends():s.sends;
const PB_V=['yes','other','no','lost'],PB_ICON={yes:'✓',other:'~',no:'✗',lost:'⚡'};
const pbLoad=()=>{try{return JSON.parse(localStorage.getItem('mo-probe')||'{}')}catch(e){return {}}};
const pbSave=st=>{try{localStorage.setItem('mo-probe',JSON.stringify(st))}catch(e){}};
const pbHex=b=>b.map(h2).join(' ');
const pbVText=r=>r?r.p+' '+PB_ICON[r.v]+' '+t('pb.v.'+r.v)+(r.note?' · '+r.note:''):'';
const pbRow=(s,st)=>`<div class="row" data-pb="${s.id}"><div class="l"><b>${s.id}</b><small>${esc(t('pb.s.'+s.id))}</small><small class="mono muted">${esc(pbSends(s).map(x=>x.id+': '+(x.b.length>20?pbHex(pbMsg(x.b).slice(0,10))+' … ('+x.b.length+' B)':pbHex(pbMsg(x.b)))).join(' | '))}</small>${s.off?`<small class="mono muted">${esc(t('pb.offStep')+': '+s.off)}</small>`:''}<small class="nsv" data-v>${esc(pbVText(st[s.id]))}</small></div><div class="c"><span class="fr"><button class="btn sm pri" type="button" data-send="${s.id}" aria-label="${esc(t('pb.send'))}"${s.off?' disabled':''}>▶</button>${PB_V.map(v=>`<button class="btn sm" type="button" data-verdict="${v}" title="${esc(t('pb.v.'+v))}" aria-label="${esc(t('pb.v.'+v))}">${PB_ICON[v]}</button>`).join('')}</span></div></div>`;
function pbCard(){const st=pbLoad();
 return card(t('pb.card'),row('','',t('pb.h'))+
  row(t('pb.link'),`<span class="chip off" id="pbLink">…</span>`,t('pb.linkSub'))+
  row(t('pb.sess'),`<span class="chip off" id="pbSess">…</span>`,t('pb.sessSub'))+
  `<div class="fr"><button class="btn pri" type="button" id="pbOn">${t('pb.on')}</button><button class="btn" type="button" id="pbOff">${t('pb.off')}</button><button class="btn" type="button" id="pbResync">${t('pb.resync')}</button><button class="btn" type="button" id="pbTick">${t('pb.tick')}</button></div>`+
  `<div class="fr"><input class="in grow" id="pbText" placeholder="${esc(t('pb.textPh'))}" maxlength="14" aria-label="${esc(t('pb.textPh'))}"></div>`+
  `<div class="fr"><input class="in grow" id="pbNote" placeholder="${esc(t('pb.notePh'))}" maxlength="60" aria-label="${esc(t('pb.notePh'))}"></div>`+
  `<div class="pad"><b class="mono" id="pbNow">—</b> <span class="muted" id="pbWhat"></span></div>`+
  PB_GROUPS.map(g=>`<details class="sub"${g==='S'?' open':''}><summary>${esc(t('pb.g.'+g))}</summary>${row('','',t('pb.gh.'+g))}${PB_STEPS.filter(s=>s.g===g).map(s=>pbRow(s,st)).join('')}</details>`).join('')+
  `<details class="sub"><summary>${t('pb.frames')}</summary>${row('','',t('pb.framesH'))}<div class="fr"><label class="cbh"><input type="checkbox" class="cb" id="pbAll"> ${t('pb.all')}</label></div><div class="log" id="pbLog"></div></details>`,
  'pbCard','custom full')}
function pbBind(m){const st=pbLoad();let seq=0,cur=null,tickT=null,phase=false,lines=[];
 const link=async()=>{try{const d=await API.get('/api/display');setChip('#pbLink',d.registered?'ok':d.synced?'warn':'bad',d.registered?t('pb.ok'):d.synced?t('pb.sync'):t('pb.down'));return d.registered}catch(e){setChip('#pbLink','bad',t('pb.down'));return false}};
 /* шум (картинка і синхронізація) ховається, поки не відмічено «усе» */
 const NOISE=new Set([0x1F1,0x5F1,0x3AF,0x3CF]);
 const draw=()=>{const all=$('#pbAll').checked,lg=$('#pbLog');if(!lg)return;
  lg.innerHTML=lines.filter(l=>l.mark||all||!NOISE.has(l.id)).slice(-300).map(l=>l.mark?`<span class="W">${esc(l.mark)}</span>`:`<span class="${l.d==='T'?'I':'D'}">${esc((l.ms/1000).toFixed(3)+' '+(l.d==='T'?'TX>':'<RX')+' '+l.id.toString(16).toUpperCase().padStart(3,'0')+'  '+l.hex)}</span>`).join('\n');lg.scrollTop=lg.scrollHeight};
 const probe=async(q={})=>{const r=await API.post('/api/display/probe',{since:seq,...q});
  if(r.lost)lines.push({mark:t('pb.lostN',r.lost)});
  for(const f of r.f||[])lines.push({ms:f[1],d:f[2],id:f[3],hex:f[4]});
  seq=r.seq;if(lines.length>1500)lines.splice(0,lines.length-1500);
  setChip('#pbSess',r.on?'ok':'off',r.on?t('pb.sessOn',Math.ceil(r.left/60000)):t('pb.sessOff'));
  if((r.f||[]).length||r.lost)draw();return r};
 const mark=async txt=>{lines.push({mark:txt});draw();return probe({mark:txt,arm:PB_ARM})};
 /* 302 Б картинки ділять пул бібліотеки з медіа-панеллю: зайнято — ще раз */
 const raw=async x=>{for(let i=0;;i++){try{return await API.post('/api/display/raw',{id:x.id,data:pbHex(pbMsg(x.b))})}catch(e){if(e.status!==503||i>=6)throw e;await sleep(300)}}};
 const text=s=>API.post('/api/display/text?'+new URLSearchParams({text:s}));
 const tickStop=()=>{if(tickT){clearInterval(tickT);tickT=null}const b=$('#pbTick');if(b)b.classList.remove('pri')};
 const tickStart=()=>{tickStop();phase=false;tickT=setInterval(()=>{phase=!phase;raw({id:'151',b:[0x25,0x00,phase?0x03:0x00,0x00]}).catch(()=>{})},820);$('#pbTick').classList.add('pri')};
 const nextP=()=>{st._n=(st._n||0)+1;pbSave(st);return 'P'+String(st._n).padStart(2,'0')};
/* інша проба без вердикту попередньої: та закривається як пропущена (без вердикту), нова йде одразу */
 const send=async s=>{if(s.off)throw new Error(t('pb.offStep')+': '+s.off);if(cur){tickStop();await mark(cur.p+' '+cur.id+' = skipped');cur=null}
  const p=nextP();cur={p,id:s.id};$('#pbNow').textContent=p+' · '+s.id;$('#pbWhat').textContent=t('pb.s.'+s.id);
  /* одразу, без «Pnn RDY» на склі: мітка в журналі каже, що далі */
  await mark(p+' '+s.id+' rdy');
  await mark(p+' '+s.id+' send');
  /* байти в журнал: корисне навантаження кадру (без PCI), по 16 байтів на мітку */
  if(s.log){const xs=pbSends(s),later=xs.filter(x=>x.wait);
   for(const x of xs.filter(x=>!x.wait))for(let o=0;o<x.b.length;o+=16)await mark(s.id+' '+x.id+'@'+h2(o)+' '+pbHex(x.b.slice(o,o+16)));
   /* кадри з паузою (анімація): один рядок замість сотні міток, щоб пауза між ними була справжня */
   if(later.length)await mark(s.id+' then '+later.length+'x '+later[0].id+' hdr '+pbHex(later[0].b.slice(0,14))+' every '+later[0].wait+' ms')}
  for(const x of pbSends(s)){if(x.wait)await sleep(x.wait);await raw(x)}if(s.tick)tickStart();
  await sleep(1000);const ok=await link();return {note:ok?t('pb.sent',p):t('pb.lost')}};
 const verdict=async(id,v,btn)=>{if(!cur||cur.id!==id)throw new Error(t('pb.sendFirst'));
  const note=$('#pbNote').value.trim(),p=cur.p;tickStop();
  st[id]={v,note,p,t:Date.now()};pbSave(st);const r=$(`[data-pb="${id}"] [data-v]`,m);if(r)r.textContent=pbVText(st[id]);
  await mark(p+' '+id+' = '+v+(note?' '+note:''));await text(p+' END');cur=null;$('#pbNote').value='';
  await sleep(1500);const ok=await link();await mark(p+' '+id+' end '+(ok?'alive':'lost'));
  return {note:ok?t('pb.alive',p):t('pb.lost')}};
 m.addEventListener('click',e=>{const b=e.target.closest('[data-send]');if(b&&b.closest('#pbCard')){const s=PB_STEPS.find(x=>x.id===b.dataset.send);if(s)run(b,()=>send(s));return}
  const v=e.target.closest('[data-verdict]');if(v&&v.closest('#pbCard')){const row=v.closest('[data-pb]');if(row)run(v,()=>verdict(row.dataset.pb,v.dataset.verdict,v))}});
 $('#pbOn').onclick=e=>run(e.target,async()=>{await mark('session on');await API.post('/api/display/release?ms=0');await text('PROBE ON');await sleep(800);await raw(pbPic(PB_HDR_BOOT));return {note:t('pb.onDone')}});
 $('#pbOff').onclick=e=>run(e.target,async()=>{tickStop();cur=null;await mark('session off');await probe({arm:0});await API.post('/api/display/release?ms=10000');await API.post('/api/display/clear');return {note:t('pb.offDone')}});
 $('#pbResync').onclick=e=>run(e.target,()=>API.post('/api/display/resync'));
 $('#pbTick').onclick=()=>{if(tickT)tickStop();else tickStart()};
 $('#pbAll').onchange=draw;
 link();probe().catch(()=>{});
 const lt=setInterval(link,2000),ft=setInterval(()=>probe().catch(()=>{}),1000);
 const prev=leave;leave=()=>{if(prev)prev();clearInterval(lt);clearInterval(ft);tickStop()}}
