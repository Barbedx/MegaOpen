/* ---------- Авто ---------- */
/* швидкі мітки запису: слова сторінки (ca.quick, через «|»), не довідник прошивки */
const quickMarks=()=>t('ca.quick').split('|');
const fileRow=f=>`<div class="row" data-file="${f.f}"><div class="l"><b class="mono">${f.f}</b>${f.current?' '+chipH('rec',t('ca.writing')):''}<small>${esc(t('ca.fileSub',f.session,f.part,fmtB(f.size),fmtWall(f.wall)))}${f.protected?esc(t('ca.keep')):''}</small></div><div class="c"><button class="btn sm" type="button" data-dl>${t('bd.download')}</button><button class="btn sm${f.protected?' pri':''}" type="button" data-pr title="${esc(f.protected?t('ca.unlockT'):t('ca.lockT'))}">${f.protected?'🔒':'🔓'}</button><button class="btn sm dng" type="button" data-rm${f.current?' disabled':''}>✕</button></div></div>`;
/* рядок /api/can/ids: id — число, data — суцільний hex, changed — маска байтів */
const idRow=x=>{const bytes=(x.data.match(/../g)||[]);return {id:'0x'+Number(x.id).toString(16).toUpperCase().padStart(3,'0'),count:x.count,bytes,ch:bytes.map((b,i)=>x.changed>>i&1)}};
/* обмін з ГУ: напрямок (ca.hu.<R|J|T|V>), відомі команди від ГУ (ca.hucmd.<cmd>), поле тексту 0x99 (ca.hufld.<n>) */
const huW=(p,k)=>tHas(p+k)?t(p+k):'';
const huRow=x=>`<tr class="${x.dir==='R'?'':'muted'}"><td class="num">${(x.ageMs/1000).toFixed(1)}</td><td>${huW('ca.hu.',x.dir)||x.dir}</td><td class="mono">${x.cmd}${huW('ca.hucmd.',x.cmd)?' · '+huW('ca.hucmd.',x.cmd):''}</td><td>${x.text!==undefined?'<b>'+esc(huW('ca.hufld.',x.field)||t('ca.field',x.field))+':</b> '+esc(x.text):`<span class="mono">${esc((x.data.match(/../g)||[]).join(' '))}</span>`}</td></tr>`;
const fmtV=r=>r.v==null?DASH:r.kind==='b'?(r.v?t('ca.yes'):t('ca.no')):(+r.v).toFixed(r.dec)+(r.unit&&!/–/.test(r.unit)?' '+r.unit:'');
/* прив'язка сигналу до машини: CAN-рядок, константа або вимк. Одна на сигнал (POST /api/map {rows:[{id,src,k,can}]},
   id — назва сигналу); редагується в таблиці сигналів («Мапа» › «Сигнали»), рядок — GET /api/map?sig=<назва> */
const bindLbl=r=>r.src==='can'&&r.can?t('ca.byte',r.can.id,r.can.byte)+(r.can.len>1?'–'+(r.can.byte+r.can.len-1):''):r.src==='const'?t('ca.const',r.k):r.calc?t('ca.calc'):t('ca.unbound');
const bindEd=(r,cols)=>{const c=r.can||{id:'',byte:0,len:1,shift:0,mask:'FF',mul:1,div:1,add:0,le:false,signed:false};return `<tr class="bindEd" data-for="${r.id}"><td colspan="${cols}">${sheetHead(tHas('k.sig.'+r.id)?t('k.sig.'+r.id):r.name||r.id)}<div class="mg">
 <label>${t('ca.src')}${sel('#src',enumOpts('mapSrc').map(o=>r.calc&&o[0]==='off'?['off',t('ca.calc')]:o),r.src,'data-str')}</label>
 <label data-s="can">ID<input class="in" data-f="id" list="idl" value="${esc(c.id)}" placeholder="0x354" autocomplete="off"></label>
 <label data-s="can">${t('ca.byteL')}${num('#byte',c.byte,'min="0" max="7"')}</label><label data-s="can">${t('ca.len')}${num('#len',c.len,'min="1" max="4"')}</label>
 <label data-s="can">${t('ca.shift')}${num('#shift',c.shift,'min="0" max="31"')}</label><label data-s="can">${t('ca.mask')}${txt('#mask',c.mask,'FF','in')}</label>
 <label data-s="can">×${num('#mul',c.mul,'step="any"')}</label><label data-s="can">÷${num('#div',c.div,'step="any"')}</label><label data-s="can">+${num('#add',c.add,'step="any"')}</label>
 <label data-s="can" class="ck"><input type="checkbox" class="cb" data-f="le"${c.le?' checked':''}> ${t('ca.le')}</label><label data-s="can" class="ck"><input type="checkbox" class="cb" data-f="signed"${c.signed?' checked':''}> ${t('ca.signed')}</label>
 <label data-s="const">${t('ca.value')}${num('#k',r.k,'step="any"')}</label></div>
 <div class="mf" style="margin-top:8px"><span class="mw" data-raw style="color:var(--mute)">${esc(r.raw?r.raw+' → '+fmtV(r):'')}</span>${has('vehicle')?`<button class="btn sm" type="button" data-learn>${t('ca.learn')}</button>`:''}<button class="btn sm pri" type="button" data-save>${t('ca.save')}</button><button class="btn sm" type="button" data-close>✕</button></div></td></tr>`};
/* кнопки редактора прив'язки; done() — після збереження. learn: стан «запам'ятати / показати зміни» на сигнал */
const BIND={learn:{},
 vis(ed){const s=val($('[data-f="src"]',ed));$$('[data-s]',ed).forEach(l=>l.hidden=l.dataset.s!==s)},
 async click(b,ed,done){const id=ed.dataset.for,g=f=>val($(`[data-f="${f}"]`,ed));
  if(b.dataset.close!==undefined){ed.remove();return}
  if(b.dataset.save!==undefined){const src=g('src');
   const row={id,src,k:g('k')||0,can:src==='can'?{id:(g('id')||'').trim(),byte:g('byte'),len:g('len'),shift:g('shift')||0,mask:(g('mask')||'').replace(/^0x/i,''),mul:g('mul'),div:g('div'),add:g('add')||0,le:g('le'),signed:g('signed')}:null};
   run(b,()=>API.post('/api/map',{rows:[row]}),t('ca.saved')).then(r=>{if(r){ed.remove();done()}});return}
  if(b.dataset.learn!==undefined){const cid=val($('[data-f="id"]',ed)).trim().toUpperCase().replace('0X','0x');
   if(!this.learn[id]){await run(b,()=>API.post('/api/can/baseline'),t('ca.baseOk'));this.learn[id]=true;b.textContent=t('ca.showChanges');$('[data-raw]',ed).textContent=t('ca.doIt');return}
   const r=await API.get('/api/can/ids');const ch=r.ids.filter(x=>x.changed).map(idRow);const mine=ch.find(x=>x.id===cid);
   $('[data-raw]',ed).innerHTML=(mine?esc(t('ca.changedBytes',cid,mine.bytes.map((b,i)=>mine.ch[i]?i:null).filter(x=>x!==null).join(', '))):cid?esc(t('ca.notChanged',cid)):'')+esc(t('ca.changed'))+(ch.map(x=>`<a href="#" data-pick="${x.id}">${x.id}</a>`).join(' ')||esc(t('ca.nothing')));
   this.learn[id]=false;b.textContent=t('ca.learn')}},
 /* слухачі на таблиці: вибір ID зі змінених, зміна джерела */
 wire(tb){tb.addEventListener('click',e=>{const a=e.target.closest('[data-pick]');if(!a)return;e.preventDefault();$('[data-f="id"]',a.closest('tr.bindEd')).value=a.dataset.pick});
  tb.addEventListener('change',e=>{const ed=e.target.closest('tr.bindEd');if(ed&&e.target.dataset.f==='src')this.vis(ed)})},
 async ids(){const r=await API.get('/api/can/ids');const d=$('#idl');if(d)d.innerHTML=r.ids.map(idRow).map(x=>`<option value="${x.id}">${x.bytes.join(' ')}</option>`).join('')}};
SCR.car={title:'nav.car',async render(m){
 const C2=has('can2'),CP=has('capture'),V=has('vehicle');
 const DG=has('diag');
 const[c2,cp,cb,dg,cl,ob]=await Promise.all([getIf(C2,'/api/can2'),getIf(CP,'/api/cap'),getIf(V,'/api/can'),getIf(DG,'/api/diag'),getIf(has('logpush'),'/api/cloud'),getIf(DG,'/api/obd')]);
 /* CAN-запис у GitHub: лише чип, що веде в «Хмару» на «Платі» (вимикач і ліміт — там; clChip, clDetail — 80-board.js) */
 const clCan=cl&&byId(cl.cats,'can'),clCanC=clCan&&clChip(clCan);
 this.n=0;this.filesSig='';
 m.innerHTML=
 /* мапа: сигнали, поля ГУ, сповіщення — окрема сторінка (72-map.js) */
 card(t('map.title'),row(t('ca.mapRow'),`<a class="btn" href="#map">${t('ca.open')}</a>`,t('ca.mapSub')))+
 /* передачі (src/vehicle/Derived.h): наживо, як плата рахує; «Це N-та» пише поточне ratio в таблицю */
 (C2?card(t('ca.gears'),`<div class="kv"><div><small>${t('ca.gSpeed')}</small><b id="gV"></b></div><div><small>${t('ca.gRpm')}</small><b id="gR"></b></div><div><small>ratio</small><b id="gK"></b></div><div><small>${t('ca.gGear')}</small><b id="gG"></b></div><div><small>${t('ca.gClutch')}</small><b id="gC"></b></div></div>`+
  `<div class="tw"><table><thead><tr><th>#</th><th>${t('ca.gTable')}</th><th>${t('ca.gLearned')}</th><th></th></tr></thead><tbody id="gT">${[1,2,3,4,5,6].map(i=>`<tr data-g="${i}"><td>${i}</td><td>${num('/api/settings|gear'+i,'','min="0" max="999" style="max-width:6em"')}</td><td data-l class="mono"></td><td><button class="btn sm" type="button" data-set="${i}">${t('ca.gThis',i)}</button></td></tr>`).join('')}</tbody></table></div>`+
  row('','',t('ca.gearsH'))+`<div class="mono" id="gP"></div>`,'cGears'):'')+
 /* колеса (0x284/0x285): сирі швидкості наживо й прив'язка в мапі; перевірку шин робить застосунок (ItpmsAuto) */
 (C2?card(t('ca.tyres'),row(t('ca.tySt'),'<span id="tySt" class="chip off">…</span>','',t('ca.tyH'))+
  `<div class="kv">${[0,1,2,3].map(i=>`<div><small>${t('ca.tyWh.'+i)}</small><b id="tyR${i}"></b></div>`).join('')}<div><small>${t('ca.tySteer')}</small><b id="tyA"></b></div><div><small>${t('ca.gSpeed')}</small><b id="tyV"></b></div></div>`+
  `<div class="fr"><button class="btn pri" type="button" id="tyBind" hidden>${t('ca.tyBind')}</button></div>`,'cTyres'):'')+
 (C2?card('CAN A',row(t('ca.bus'),'<span id="cSt" class="chip off">…</span>','<span id="cStW"></span>')+
  `<div class="kv"><div><small>${t('ca.fps')}</small><b id="cFps"></b></div><div><small>${t('ca.total')}</small><b id="cFr"></b></div><div><small>rec / tec</small><b id="cErr"></b></div><div><small>${t('ca.overflows')}</small><b id="cOv"></b></div></div>`+
  row(t('ca.speed'),sel('/api/can2|bitrate',enumOpts('canRates'),c2.setting||0),'',t('ca.speedH'))):notBuilt('CAN A','CAN A'))+
 /* діагностика клімату (CarDiag): 21 C1 і 21 90 на CAN A, лише за вмикачем; проба — один прохід */
 (dg?card(t('ca.diag'),row(t('ca.diagOn'),sw('/api/diag|on',dg.on),t('ca.diagOnSub'),t('ca.diagH'))+row(t('ca.diagIv'),num('/api/diag|interval',dg.interval,'min="2" max="60"'))+(dg.session!==undefined?row(t('ca.diagSes'),sw('/api/diag|session',dg.session),'',t('ca.diagSesH')):'')+
  row(t('ca.diagSt'),'<span id="dSt" class="chip off">…</span>','<span id="dW"></span>')+`<div class="fr"><button class="btn" type="button" id="dProbe">${t('ca.diagProbe')}</button><button class="btn" type="button" id="dSweep">${t('ca.diagSweep')}</button></div>`+row('','',t('ca.diagSweepH'))+
  (dg.uch?row(t('ca.uchOn'),sw('/api/diag|uch',dg.uch.on),t('ca.diagOnSub'),t('ca.uchH'))+row(t('ca.uchSt'),'<span id="uSt" class="chip off">…</span>','<span id="uW"></span>')+`<div class="fr"><button class="btn" type="button" id="uProbe">${t('ca.uchProbe')}</button></div>`+row('','<span id="uR" class="muted"></span>'):'')+
  (dg.eng?row(t('ca.engOn'),sw('/api/diag|eng',dg.eng.on),t('ca.engOnSub'),t('ca.engH'))+row(t('ca.engSt'),'<span id="eSt" class="chip off">…</span>','<span id="eW"></span>')+`<div class="fr"><button class="btn" type="button" id="eProbe">${t('ca.engProbe')}</button></div>`+
   row(t('ca.engWatch'),sw('/api/diag|engWatch',!!(dg.eng.watch&&dg.eng.watch.on)),t('ca.engWatchSub'),t('ca.engWatchH'))+'<div class="tw" id="eLive"></div>':'')+
  row(t('ca.belt'),'<span id="bW"></span>','',t('ca.beltH'))+
  (ob?row(t('ca.obdOn'),sw('/api/obd|on',ob.on),t('ca.obdOnSub'),t('ca.obdH'))+row(t('ca.obdSt'),'<span id="oSt" class="chip off">…</span>','<span id="oW"></span>')+`<div class="fr"><button class="btn" type="button" id="oArm">${t('ca.obdArm')}</button></div>`+row('','',t('ca.obdArmH')):''),'cDiag'):'')+
 (CP?card(t('ca.rec'),`<div class="fr"><button class="btn rec big" id="cRec" type="button" style="flex:1">…</button></div>`+
  `<div class="fr"><input class="in" id="mkT" placeholder="${esc(t('ca.markPh'))}" maxlength="40" data-nosave><button class="btn pri" type="button" id="mkGo">${t('ca.mark')}</button></div>`+
  `<div class="pad"><div class="seg wrap" id="quick">${quickMarks().map(q=>`<button type="button" data-q="${esc(q)}">${esc(q)}</button>`).join('')}</div></div>`+
  `<div class="kv"><div><small>${t('ca.recorded')}</small><b id="pFr"></b></div><div><small>${t('ca.lost')}</small><b id="pDr"></b></div><div><small>${t('ca.marks')}</small><b id="pMk"></b></div><div><small>ID</small><b id="pId"></b></div><div><small>${t('ca.file')}</small><b id="pFile"></b></div><div><small>${t('ca.storage')}</small><b id="pSt"></b></div><div><small>${t('ca.unsent')}</small><b id="pUn"></b></div></div>`+
  '<div class="pad"><div class="bar big"><i id="pBar"></i></div></div>'+
  row(t('k.set.cap.autostart'),sw('/api/settings|cap.autostart',cp.settings.autostart),'',t('ca.autostartH'))+
  (clCan?row(t('cl.cat.can'),`<a class="chip ${clCanC[0]}" href="#board">${esc(clCanC[1])}</a>`,esc([clDetail(clCan),t('ca.pushWhere')].filter(Boolean).join(' · ')),t('ca.pushMoved')):'')+
  row(t('k.set.cap.mode'),seg('/api/settings|cap.mode',enumOpts('capModes'),cp.settings.mode))+
  /* S4: сегменти в RAM; на флеш — «Зберегти» (у русі ні: e.moving) і політика cap.spill */
  row(t('ca.capSave'),`<button class="btn" type="button" id="cSave">${t('ca.capSaveB')}</button>`,'',t('ca.capSaveH'))+
  row(t('k.set.cap.spill'),seg('/api/settings|cap.spill',enumOpts('capSpill'),cp.settings.spill),'',t('ca.spillH'))+
  row(t('k.set.cap.ramMB'),num('/api/settings|cap.ramMB',cp.settings.ramMB,'min="1" max="8"'),'',t('ca.ramH')))+
 card(t('ca.files'),row('','',t('ca.filesH'))+`<div id="files"></div><div class="fr"><button class="btn dng" type="button" id="fUnp">${t('ca.delUnp')}</button></div>`,'cFiles','custom'):C2?notBuilt(t('ca.rec'),t('ca.noRec')):'')+
 fold(t('ca.hu'),row(t('ca.show'),seg('#huIn',[['1',t('ca.fromHu')],['0',t('ca.everything')]],'1'),'',t('ca.huH'))+`<div class="tw"><table><thead><tr><th>${t('ca.ago')}</th><th>${t('ca.who')}</th><th>${t('ca.cmd')}</th><th>${t('ca.data')}</th></tr></thead><tbody id="huLog"></tbody></table></div>`,'cHu')+
 (V?fold(t('ca.ids'),row(t('ca.idTable'),sw('/api/can/sniff|on',!!cb.sniff),'',t('ca.idTableH'))+`<div class="fr"><button class="btn" type="button" id="idBase">${t('ca.baseline')}</button><button class="btn" type="button" id="idClr">${t('ca.clear')}</button></div><div class="tw"><table><thead><tr><th>ID</th><th>${t('ca.count')}</th><th>${t('ca.bytes')}</th></tr></thead><tbody id="ids"></tbody></table></div>`,'cIds'):'');
 $$('.card:not(.custom)',m).forEach(c=>saver(c,genericSave,'[data-k]'));
 const gt=$('#gT');if(gt)gt.onclick=e=>{const b=e.target.closest('[data-set]');if(!b)return;const i=+b.dataset.set;
  if(!this.gK){sv(svOf(b),'bad',t('ca.gNoRatio'));return}
  run(b,()=>API.post('/api/settings',{['gear'+i]:this.gK}),t('ca.gSaved',i,this.gK)).then(()=>this.gears())};
 if($('#tyBind'))$('#tyBind').onclick=e=>run(e.target,()=>API.post('/api/tyres',{bind:true}),t('ca.tyBound')).then(()=>this.tyres());
 if(dg)$('#dSweep').onclick=e=>ask(e.target,t('ca.diagSweepAsk'),()=>run(e.target,async()=>{await API.post('/api/diag',{sweep:true});setTimeout(()=>this.diag(),2000)},t('ca.diagSent')));
 if(dg&&dg.eng)$('#eProbe').onclick=e=>run(e.target,async()=>{await API.post('/api/diag',{engProbe:true});setTimeout(()=>this.diag(),2500)},t('ca.diagSent'));
 if(dg&&dg.uch)$('#uProbe').onclick=e=>run(e.target,async()=>{await API.post('/api/diag',{uchProbe:true});setTimeout(()=>this.diag(),2500)},t('ca.diagSent'));
 if(ob)$('#oArm').onclick=e=>{const go=()=>run(e.target,async()=>{await API.post('/api/obd',{arm:!this.obA});await this.obd()},t('c.done'));this.obA?go():ask(e.target,t('ca.obdArmAsk'),go)};
 if(dg)$('#dProbe').onclick=e=>run(e.target,async()=>{await API.post('/api/diag',{probe:true});setTimeout(()=>this.diag(),1500)},t('ca.diagSent'));
 if(CP){$('#cRec').onclick=e=>run(e.target,()=>API.post(e.target.classList.contains('on')?'/api/cap/stop':'/api/cap/start')).then(()=>this.tick(true));
 const mk=(tx,b)=>run(b,()=>API.post('/api/cap/mark?t='+encodeURIComponent(tx)),t('ca.marked',tx));
 $('#mkGo').onclick=e=>{const tx=$('#mkT').value.trim()||t('ca.markDefault');mk(tx,e.target).then(()=>$('#mkT').value='')};
 $('#mkT').onkeydown=e=>{if(e.key==='Enter')$('#mkGo').click()};
 $('#cSave').onclick=e=>run(e.target,()=>API.post('/api/cap/save').then(r=>({note:t('ca.capSaved',r.segments)}))).then(()=>this.files(true));
 $('#quick').onclick=e=>{const b=e.target.closest('[data-q]');if(b)mk(b.dataset.q,b)};
 $('#files').onclick=e=>{const b=e.target.closest('button');if(!b)return;const r=b.closest('[data-file]');if(!r)return;const f=r.dataset.file;
  if(b.dataset.dl!==undefined)run(b,()=>download('/api/cap/get?f='+f,f+'.bin'));
  else if(b.dataset.pr!==undefined)run(b,()=>API.post('/api/cap/protect?f='+f+'&on='+(b.classList.contains('pri')?0:1))).then(()=>this.files(true));
  else if(b.dataset.rm!==undefined)ask(b,t('ca.delAsk',f,b.parentElement.querySelector('.pri')?t('ca.withLock'):''),()=>run(b,()=>API.post('/api/cap/delete?f='+f),t('ca.deleted')).then(()=>this.files(true)))};
 $('#fUnp').onclick=e=>ask(e.target,t('ca.delUnpAsk'),()=>run(e.target,()=>API.post('/api/cap/delete_unprotected').then(r=>({note:t('ca.deletedN',r.deleted)}))).then(()=>this.files(true)))}
 if(V){$('#idBase').onclick=e=>run(e.target,()=>API.post('/api/can/baseline'),t('ca.baseSet'));
 $('#idClr').onclick=e=>run(e.target,()=>API.post('/api/can/reset'),t('ca.cleared'))}
 if(CP)await this.files(true);await this.tick(true);
},
async files(force){const l=(await API.get('/api/cap/list')).files||[];const sig=JSON.stringify(l.map(f=>[f.f,f.protected,f.current,Math.round(f.size/65536)]));const el=$('#files');if(!el)return;
 if(!force&&(sig===this.filesSig||el.parentElement.querySelector('.ask')))return;this.filesSig=sig;el.innerHTML=l.length?l.slice().reverse().map(fileRow).join(''):`<div class="row muted">${esc(t('ca.noFiles'))}</div>`},
/* CarDiag: стан (чип), остання відповідь і салон */
async diag(){if(!has('diag')||!$('#dSt'))return;const wOn=$('[data-k="/api/diag|engWatch"]');const v=await API.get('/api/diag'+(wOn&&wOn.checked?'?live=1':''));if(!$('#dSt'))return;
 const ok=v.last==='ok',bad=v.state==='fault'||v.state==='stopped'||v.last==='negative';
 setChip('#dSt',bad?'bad':ok?'ok':v.state==='off'?'off':'warn',t('ca.diag.'+v.state));
 $('#dW').textContent=(v.cabin!==undefined?t('ca.diagCabin',v.cabin.toFixed(1),v.sun):'')+(v.set!==undefined?' · '+t('ca.diagSet',v.set.toFixed(1)):'')+(v.last?' · '+v.last+(v.nrc?' 7F 21 '+v.nrc.toString(16).toUpperCase().padStart(2,'0'):''):'')+(v.reply?' · '+v.reply:'');
 /* поворотники (UCH 21 14 / 21 15) і ремені (0x651 байт 2): розібране і сирі байти */
 const u=v.uch;if(u&&$('#uSt')){const any=u.right&&(u.right.open||u.right.lamp||u.left.open||u.left.lamp);
  setChip('#uSt',u.state==='fault'||u.state==='stopped'||any?'bad':u.right?'ok':u.state==='off'?'off':'warn',t('ca.diag.'+(u.state==='pass'?'waiting':u.state)));
  const side=(x,mem)=>x.open?t('ca.uchOpen'):x.lamp?t('ca.uchLamp'):t('ca.uchOk');
  $('#uW').textContent=u.right?t('ca.uchSides',side(u.left),side(u.right))+(u.left.openMem||u.right.openMem?' · '+t('ca.uchMem',u.left.openMem?t('ca.uchOpen'):'—',u.right.openMem?t('ca.uchOpen'):'—'):'')+(u.curL!==undefined?' · '+t('ca.uchCur',u.curL,u.curR,u.vbat.toFixed(2)):''):(u.last?u.last+(u.nrc?' 7F 21 '+u.nrc.toString(16).toUpperCase().padStart(2,'0'):''):'');
  $('#uR').textContent=(u.r14?'21 14 → '+u.r14:'')+(u.r15?' · 21 15 → '+u.r15:'')}
 /* двигун (S3000 0x7E0): стоп-кадр — коди, АКБ, прапори аварійного режиму з шини */
 const en=v.eng;if(en&&$('#eSt')){const fl=en.flag181||en.flag551,pres=(en.dtc||[]).some(x=>x.status&0x20);
  setChip('#eSt',en.state==='fault'||en.state==='stopped'||fl||pres?'bad':en.dtc?'ok':en.state==='off'?'off':'warn',t('ca.diag.'+(en.state==='pass'?'waiting':en.state)));
  $('#eW').textContent=[en.dtc?(en.dtc.length?en.dtc.map(x=>x.code+(x.name?' '+x.name:'')).join(', '):t('ca.engNone')):'',en.vbat!==undefined?t('ca.engBatt',en.vbat.toFixed(2)):'',fl?t('ca.engFlag'):'',en.why?en.why:'',en.watch&&en.watch.on?t('ca.engWatchSt',t('ca.diag.'+en.watch.state),en.watch.ok,en.watch.timeouts):''].filter(Boolean).join(' · ');
  /* наживо (стеження): A0 і A2 повністю, назви з DDT */
  const lv=$('#eLive');if(lv){const L=en.live||{};lv.innerHTML=['A0','A2'].filter(k=>L[k]).map(k=>`<table><thead><tr><th colspan="2">21 ${k} ${esc(L[k].name)} · ${Math.round(L[k].agoMs/100)/10} s</th></tr></thead><tbody>${L[k].fields.map(f=>`<tr><td>${esc(f[0])}</td><td class="mono">${esc(f[1]+(f[2]?' '+f[2]:''))}</td></tr>`).join('')}</tbody></table>`).join('')}}
 const b=v.belt,f2=x=>x.toString(2).padStart(2,'0')+' '+t(x===0?'ca.yes':x===1?'ca.no':'ca.beltBad');
 if($('#bW'))$('#bW').textContent=b?`0x651 b2=${b.raw.toString(16).toUpperCase().padStart(2,'0')} · `+t('ca.beltF',f2(b.drv),f2(b.seat),f2(b.pass)):DASH;
 await this.obd()},
/* OBD-адаптер (CarDiag::obdView): вимикач, дозвіл запису, лічильники */
async obd(){if(!$('#oSt'))return;const o=await API.get('/api/obd');if(!$('#oSt'))return;this.obA=o.armed;
 setChip('#oSt',o.armed?'warn':o.on?'ok':'off',t('ca.obd.'+o.state)+(o.armed?' · '+t('ca.obdArmed',Math.ceil(o.armLeftS/60)):''));
 $('#oW').textContent=t('ca.obdW',o.ok,o.neg,o.timeouts,o.refused)+(o.lastTx?' · '+o.lastTx+' '+Math.round(o.lastAgoMs/1000)+' s':'')+(o.standing===false?' · '+t('ca.obdMoving'):'');
 const b=$('#oArm');if(b)b.textContent=t(o.armed?'ca.obdDisarm':'ca.obdArm')},
/* картка передач: значення наживо, таблиця з налаштувань, піки навчання */
async gears(){if(!$('#gT'))return;const g=await API.get('/api/gears');if(!$('#gT'))return;const nv=v=>v===null||v===undefined?DASH:v;
 $('#gV').textContent=g.speed===null?DASH:(g.speed/100).toFixed(1);$('#gR').textContent=nv(g.rpm);$('#gK').textContent=nv(g.ratio);
 $('#gG').textContent=g.gear===null?DASH:g.gear<0?'R':g.gear===0?'N':g.gear;$('#gC').textContent=(g.clutch?t('ca.gPressed'):'—')+(g.neutral?' · N':'');
 this.gK=g.ratio;
 $$('#gT tr').forEach((tr,i)=>{const inp=$('input',tr);if(inp&&document.activeElement!==inp&&inp.value!==String(g.table[i]))inp.value=g.table[i];
  const p=(g.peaks||[]).map(x=>x[0]).reduce((b,x)=>b===null||Math.abs(x-g.table[i])<Math.abs(b-g.table[i])?x:b,null);
  $('[data-l]',tr).textContent=p!==null&&g.table[i]&&Math.abs(p-g.table[i])*100<=g.table[i]*20?p:DASH});
 $('#gP').textContent=(g.peaks||[]).length?t('ca.gPeaks',g.peaks.map(x=>x[0]+' ('+x[1]+' s)').join(', ')):t('ca.gNoPeaks')},
/* картка коліс: прив'язка в мапі, сирі лічильники, кермо, швидкість (GET /api/tyres) */
async tyres(){if(!$('#tySt'))return;const v=await API.get('/api/tyres');if(!$('#tySt'))return;
 setChip('#tySt',v.bound?'ok':'warn',t(v.bound?'ca.tyBoundSt':'ca.tyUnbound'));
 v.wheels.forEach((w,i)=>{$('#tyR'+i).textContent=w===null?DASH:w});
 $('#tyA').textContent=v.steer===null?DASH:(v.steer/10).toFixed(1)+'°';$('#tyV').textContent=v.speed===null?DASH:(v.speed/100).toFixed(1);
 $('#tyBind').hidden=v.bound},
async tick(force){this.n++;await this.gears();await this.tyres();const[c2,cp]=await Promise.all([getIf(has('can2'),'/api/can2'),getIf(has('capture'),'/api/cap')]);if(!$('#cHu'))return;/* поки чекали — вже інша сторінка */
 if(c2){canChip($('#cSt'),c2);
 $('#cStW').textContent=c2.autobaud!=='manual'?t('ca.autobaud'):t('ca.manual',c2.setting/1000)+(c2.fps?'':t('ca.checkRate'));
 $('#cFps').textContent=fmtN(c2.fps);$('#cFr').textContent=fmtN(c2.frames);$('#cErr').textContent=c2.rec+' / '+c2.tec;$('#cOv').textContent=c2.hwOverflows;
 put($('[data-k="/api/can2|bitrate"]'),c2.setting||0)}
 if(cp){recBtn($('#cRec'),cp);
 $('#pFr').textContent=fmtN(cp.frames);$('#pDr').textContent=cp.dropped;$('#pMk').textContent=cp.markers;$('#pId').textContent=cp.ids;$('#pFile').textContent=cp.file?String(cp.file).padStart(4,'0'):DASH;
 $('#pSt').textContent=fmtB(cp.capBytes)+' / '+fmtB(cp.budget);$('#pUn').textContent=t('ca.unsentV',fmtB(cp.unsent||0),(cp.bytesPerRec||0).toFixed(1));const pb=$('#pBar');pb.style.width=(cp.capBytes/cp.budget*100)+'%';pb.style.background=cp.capBytes/cp.budget>cp.settings.fill/100*.95?'var(--warn)':'var(--acc)';
 put($('[data-k="/api/settings|cap.autostart"]'),cp.settings.autostart);put($('[data-k="/api/settings|cap.mode"]'),cp.settings.mode);put($('[data-k="/api/settings|cap.spill"]'),cp.settings.spill)}
 if(cp&&(this.n%10===0||force))await this.files();
 await this.diag();
 const hl=$('#cHu');if(hl&&hl.open){const r=await API.get('/api/canbox/last?in='+$('#huIn').dataset.v);const tb=$('#huLog');if(tb)tb.innerHTML=(r.frames||[]).map(huRow).join('')||`<tr><td colspan="4" class="muted">${esc(t('ca.empty'))}</td></tr>`}
 const ids=$('#cIds');if(ids&&ids.open&&$('[data-k="/api/can/sniff|on"]').checked){const r=await API.get('/api/can/ids');const tb=$('#ids');if(tb)tb.innerHTML=r.ids.map(idRow).map(x=>`<tr><td class="mono">${x.id}</td><td class="num">${fmtN(x.count)}</td><td class="mono">${x.bytes.map((b,i)=>x.ch[i]?`<span class="ch">${b}</span>`:b).join(' ')}</td></tr>`).join('')||`<tr><td colspan="3" class="muted">${esc(t('ca.empty'))}</td></tr>`}
}};
