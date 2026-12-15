/* ---------- Плата ---------- */
/* пояснення ролі BLE — bd.ble.<id>; нової ролі в словнику нема — порожньо */
const bleHint=id=>tHas('bd.ble.'+id)?t('bd.ble.'+id):'';
const bars=r=>{const n=r>-55?4:r>-67?3:r>-78?2:1;return `<span class="sig">${[1,2,3,4].map(i=>`<i class="${i<=n?'on':''}" style="height:${i*4}px"></i>`).join('')}</span>`};
/* усі налаштування з реєстру прошивки (CAT.settings): ті самі, що в меню на щитку;
   ті, що вже є на сторінці (data-k в `have`), не дублюються; reboot -> смуга перезавантаження.
   Одиниця — уже в назві («Брязкіт, мс»), тож поруч не дописується; лише значення «лише читати» несе її */
const setById=(se,id,hint)=>{const f=(CAT.settings||[]).find(x=>x.id===id);return f&&id in se?setField(se,f,hint):''};
const allSettings=(se,have)=>{let h='';for(const f of CAT.settings||[]){
 if(f.type==='group'){h+=`<div class="row muted"><b>${esc(f.label)}</b></div>`;continue}
 if(f.type==='table')continue;/* таблиці малює своя сторінка (сповіщення — «Авто — наживо») */
 if(!(f.id in se)||have.includes(`|${f.id}"`))continue;
 h+=setField(se,f)}
 return h};
/* ---------- Хмара (docs/design/cloud-sync.md §2.5, §2.6) ----------
   Одна картка cCloud: усе, що плата кладе в GitHub (налаштування, конфіг авто, файл апки, логи, CAN-запис).
   GET /api/cloud: conn (підключення) і cats (категорії; форма — test/fixtures/cloud/*.json).
   Кнопки дій — рівно acts[] категорії: сторінка своїх не додає. Токен назад не приходить, лише hasToken.
   Невідомий стан чи дія — як є. 70-car.js бере звідси чип CAN-запису */
const CL_ARROW={both:'↕',up:'↑'};
/* слова — функціями: англійська приходить після завантаження скрипта (i18nLoad) */
const CL_ST=()=>({same:['ok',t('cl.st.same')],waiting:['ok',t('cl.st.waiting')],ahead:['warn',t('cl.st.ahead')],behind:['warn',t('cl.st.behind')],sending:['warn',t('cl.st.sending')],
 conflict:['bad',t('cl.st.conflict')],stopped:['bad',t('cl.st.stopped')],unknown:['off',t('cl.st.unknown')],off:['off',t('cl.st.off')]});
const CL_CONN=()=>({ok:['ok',t('cl.conn.ok')],off:['off',t('cl.conn.off')],no_token:['warn',t('cl.conn.no_token')],offline:['warn',t('cl.conn.offline')],refused:['bad',t('cl.conn.refused')],paused:['off',t('cl.conn.paused')]});
const CL_VIA=()=>({wifi:t('cl.via.wifi'),app:t('cl.via.app'),none:t('cl.via.none')});
const CL_CAT=()=>({settings:t('cl.cat.settings'),car:t('cl.cat.car'),app:t('cl.cat.app'),logs:t('cl.cat.logs'),can:t('cl.cat.can')});
const CL_ACT=()=>({check:t('cl.act.check'),pull:t('cl.act.pull'),push:t('cl.act.push')});
const CL_ASK=()=>({pull:t('cl.act.pullQ'),push:t('cl.act.pushQ')});
const CL_FIX=()=>({no_token:t('cl.fix.no_token'),refused:t('cl.fix.refused'),offline:t('cl.fix.offline')});
const clW=(m,k)=>{const w=m()[k];return w==null?String(k==null?'':k):w};
const clSt=(m,k)=>m()[k]||['off',String(k)];
/* скільки тому: с, хв, год, дні; null — ще ні */
const clDur=s=>s<60?t('cl.dS',s):s<3600?t('cl.dM',Math.floor(s/60)):s<86400?t('cl.dH',Math.floor(s/3600)):t('cl.dD',Math.floor(s/86400));
const clAgo=s=>s==null?t('cl.never'):t('cl.ago',clDur(Math.max(0,Math.round(s))));
const clSeen=iso=>{const ms=Date.parse(iso||'');return isNaN(ms)?DASH:clAgo((Date.now()-ms)/1000)};
const clMB=b=>{const m=(b||0)/1048576;return m&&m<10?m.toFixed(1):String(Math.round(m))};
/* чип категорії: стан; помилка при «доброму» стані робить його жовтим */
const clChip=x=>{const[c,w]=clSt(CL_ST,x.state);return [x.err&&c!=='bad'?'warn':c,w]};
/* рядок під категорією: що є в цій категорії (файли, черга, CAN за день), випробування, коли востаннє, помилка */
const clDetail=x=>{const p=[];
 if('files' in x){p.push(t('cl.files',x.files));if(x.queuedB)p.push(t('cl.queued',fmtB(x.queuedB)));if(x.lostB)p.push(t('cl.lost',fmtB(x.lostB)))}
 if('todayB' in x){p.push(t('cl.canToday',clMB(x.todayB),x.limitMB));if(x.budget)p.push(t('cl.canBudget'))}
 if(x.trial)p.push(t('cl.trial'));
 if(x.state!=='off'&&x.okAgoS!=null)p.push(clAgo(x.okAgoS));
 if(x.err)p.push(errLine(x.err));
 return p.join(' · ')};
const clK=(id,f)=>'/api/cloud|cats.'+id+'.'+f;
function clCatRows(x){const id=esc(x.id);
 return row(esc(clW(CL_CAT,x.id))+` <span class="muted" aria-hidden="true">${CL_ARROW[x.dir]||''}</span>`,sw(clK(x.id,'on'),x.on),`<span class="chip off" id="clS-${id}">…</span> <span id="clW-${id}"></span>`)+
  `<div class="fr" id="clA-${id}" hidden></div>`+
  ('autoPull' in x?row(t('cl.autoPull'),sw(clK(x.id,'autoPull'),x.autoPull)):'')+
  (x.id==='app'?row('','',esc(t('cl.appNote'))):'')+
  ('limitMB' in x?row(t('cl.canLimit'),num(clK(x.id,'limitMB'),x.limitMB,'min="1" max="5000" style="max-width:8em"')):'');
}
/* текстові поля (репо, токен, назва) ідуть на change (Enter або вихід з поля), не на кожну літеру:
   назва переписує device.json у GitHub, а пів токена плата відкидає */
function cloudCard(v){const c=v.conn;
 return card(t('cl.title'),
  row(t('cl.conn'),'<span id="clConn" class="chip off">…</span>','<span id="clConnW"></span>')+
  `<div class="fr"><button class="btn pri" type="button" id="clSync">${t('cl.syncNow')}</button></div>`+
  row(t('cl.repo'),`<input class="in" type="text" id="clRepo" data-nosave value="${esc(c.repo)}" placeholder="owner/name" autocomplete="off">`)+
  row(t('cl.token'),`<span id="clTokSt"></span> <button class="btn sm" type="button" id="clTokB">${t('cl.tokenChange')}</button><input class="in" type="password" id="clTok" data-nosave placeholder="github_pat_…" autocomplete="off" hidden>`,'',t('cl.tokenH'))+
  row(t('cl.self'),`<b id="clName"></b> <button class="btn sm" type="button" id="clRen">${t('cl.rename')}</button><input class="in" type="text" id="clNameIn" data-nosave maxlength="24" value="${esc(c.name)}" placeholder="${esc(c.device)}" autocomplete="off" hidden>`,'<span id="clFolder"></span>',t('cl.nameH'))+
  row(t('cl.devices'),`<button class="btn sm" type="button" id="clDevB">${t('cl.devRefresh')}</button>`,'',t('cl.devShare'))+'<div id="clDev"></div>'+
  `<div class="row muted"><b>${t('cl.what')}</b></div>`+(v.cats||[]).map(clCatRows).join('')+
  '<div class="row" id="clErr" hidden><div class="l"><b id="clErrT"></b><small id="clErrW"></small></div></div>','cCloud','custom')}
SCR.board={title:'nav.board',async render(m){
 const B=has('ble');
 const[st,se,lg,cl,fw]=await Promise.all([API.get('/api/status'),API.get('/api/settings'),getIf(has('logfs'),'/api/logs'),getIf(has('logpush'),'/api/cloud'),getIf(has('ghota'),'/api/fw')]);
 const ssid2=se.ssid2||'',un=t('bd.unchanged');
 m.innerHTML=
 card(t('bd.wifi'),row(t('bd.now'),'<span id="wNow" class="chip off">…</span>','<span id="wNowW"></span>')+
  `<div class="fr"><button class="btn pri" type="button" id="wScan">${t('bd.scan')}</button></div><div id="wList"></div>`+
  `<div id="wForm">${row(t('bd.net'),txt('rb:/api/wifi|ssid',se.ssid,'SSID','in','text',rbA('rb:',se.ssid,'WiFi',true)))}${row(t('bd.pass'),txt('rb:/api/wifi|pass','',un,'in','password',rbA('rb:','',t('bd.passLbl'))))}
  ${row(t('bd.net2'),txt('rb:/api/wifi|ssid2',ssid2,t('bd.net2Ph'),'in','text',rbA('rb:',ssid2,t('bd.net2'),true)))}${row(t('bd.pass2'),txt('rb:/api/wifi|pass2','',un,'in','password',rbA('rb:','',t('bd.pass2Lbl'))))}</div>`+
  row(t('bd.noNet'),`<span class="mono">${esc(st.apName||'')}</span>`,t('bd.apAt'),t('bd.apH'))+
  row(t('bd.wifiAuto'),sw('/api/settings|wifiAuto',se.wifiAuto),'',t('bd.wifiAutoH'))+
  row(t('bd.apPass'),txt('rb:/api/settings|apPass','',un,'in','password',rbA('rb:','',t('bd.apPassLbl'))+' minlength="8"'),t('bd.min8')),'cWifi')+
 (B?card('Bluetooth',row(t('bd.role'),sel('rb:/api/settings|bleMode',CAT.bleModes.map(b=>[b.id,b.name]),se.bleMode,'data-str'+rbA('rb:',se.bleMode,t('bd.roleLbl'))),`<span id="bHint">${esc(bleHint(se.bleMode))}</span>`)+
  `<div id="bLive"${se.bleMode==='off'?' hidden':''}>${row(t('bd.state'),'<span id="bSt" class="chip off">…</span>','<span id="bName"></span>')}<div class="fr"><button class="btn dng" type="button" id="bForget">${t('bd.forget')}</button></div></div>`):'')+
 card(t('bd.update'),`<div class="kv"><div><small>${t('bd.fw')}</small><b>${esc(st.tag||se.fw)}</b></div><div><small>${t('bd.build')}</small><b>${esc(se.build)}</b></div><div><small>${t('bd.boot')}</small><b>${esc(st.boots)}</b></div></div>`+
  (has('ghota')?row(t('bd.gh'),'<span id="ghSt" class="chip off">…</span>','<span id="ghW"></span>',t('bd.ghH'))+
   row(t('bd.ghPre'),sw('/api/fw/channel|pre',fw&&fw.pre),'',t('bd.ghPreH'))+
   `<div class="fr"><button class="btn" type="button" id="ghChk">${t('bd.check')}</button><button class="btn pri" type="button" id="ghGo" hidden>${t('bd.updateBtn')}</button></div><div class="pad" id="ghP" hidden><div class="bar big"><i id="ghBar"></i></div></div>`+
   row(t('bd.gh.link'),`<a class="btn pri" id="ghA" href="#" target="_blank" rel="noopener" download>${t('bd.gh.linkBin')}</a> <a class="btn" id="ghR" href="#" target="_blank" rel="noopener">${t('bd.gh.linkPage')}</a>`,t('bd.gh.linkW'),'','ghL')+
   row('','',t('bd.orFile')):'')+
  `<div class="fr"><input type="file" id="otaF" accept=".bin" class="in" style="flex:1"><button class="btn pri" type="button" id="otaGo">${t('bd.updateBtn')}</button></div><div class="pad" id="otaP" hidden><div class="bar big"><i id="otaBar"></i></div></div>`,'cOta','custom')+
 /* хмара (docs/design/cloud-sync.md §2.5): підключення, цей пристрій, інші в репо, що синхронізувати */
 (cl?cloudCard(cl):'')+
 /* «Журнал» (docs/design/logging.md): рівень, рядки стану, приймачі; рівні окремих тегів рядками */
 card(t('bd.journal'),setById(se,'logLevel',t('bd.logLevelH'))+setById(se,'logStatus')+
  setById(se,'logWeb')+setById(se,'logFlash',t('bd.logFlashH'))+setById(se,'logPush')+setById(se,'logSerial')+
  row(t('bd.logTags'),'','',t('bd.logTagsH'))+`<div id="ltRows"></div>`+
  `<div class="fr"><select class="in" id="ltTag" data-nosave aria-label="${esc(t('bd.logTag'))}"></select><select class="in" id="ltLvl" data-nosave aria-label="${esc(t('bd.logLvl'))}">${enumOpts('logLevels').map(o=>`<option value="${esc(o[0])}">${esc(o[1])}</option>`).join('')}</select><button class="btn" type="button" id="ltAdd">${t('bd.logTagAdd')}</button></div>`,'cLog')+
 (has('logfs')?card(t('bd.log'),row('','',t('bd.logH'))+`<div id="logs">${(lg.files||[]).map(f=>row(f.n?t('bd.bootN',f.n):t('bd.bootThis'),`<button class="btn sm" type="button" data-n="${f.n}">${t('bd.download')}</button>`,fmtB(f.size))).join('')}</div>`,'','custom'):'')+
 '<div id="allSlot"></div>'+
 card(t('bd.toFile'),row('','',t('bd.toFileH'))+
  `<div class="fr"><button class="btn" type="button" id="cfgSave">${t('bd.saveFile')}</button><input type="file" id="cfgF" accept=".json,application/json" class="in" style="flex:1" aria-label="${esc(t('bd.fileLbl'))}"></div><div id="cfgPrev"></div>`,'cCfg','custom')+
 card(t('bd.ui'),row(t('bd.dev'),`<input type="checkbox" class="sw" id="devSw" data-nosave${DEV?' checked':''}>`,t('bd.devH')),'','custom')+
 card(t('bd.danger'),`<div class="fr"><button class="btn" type="button" id="rbt">${t('bd.restart')}</button><button class="btn dng" type="button" id="fac">${t('bd.factory')}</button></div>`,'','custom');
 $('#allSlot').outerHTML=fold(t('bd.all'),row('','',t('bd.allH'))+allSettings(se,m.innerHTML),'cAll');
 saver($('#cWifi'),genericSave,'[data-k]');
 saver($('#cAll'),genericSave,'[data-k]');
 this.logTags(se.logTags||'');
 this.cl=!!cl;if(cl)this.cloudBind(cl);
 if(B){saver($('[data-k="rb:/api/settings|bleMode"]').closest('.card'),genericSave,'[data-k]');
 $('[data-k="rb:/api/settings|bleMode"]').addEventListener('change',e=>{$('#bHint').textContent=bleHint(e.target.value)});
 $('#bForget').onclick=e=>ask(e.target,t('bd.forgetAsk'),()=>run(e.target,()=>API.post('/api/ble/unbond')).then(()=>this.tick()))}
 $('#devSw').onchange=e=>{DEV=e.target.checked;try{localStorage.setItem('mo-dev',DEV?'1':'0')}catch(x){}devUi();API.post('/api/settings',{devMode:DEV}).catch(()=>{})};
 $('#wScan').onclick=e=>run(e.target,async()=>{$('#wList').innerHTML=`<div class="row muted">${t('bd.scanning')}</div>`;const r=await API.post('/api/wifi/scan');
  $('#wList').innerHTML=r.networks.sort((a,b)=>b.rssi-a.rssi).map(n=>`<button class="net" type="button" data-ssid="${esc(n.ssid)}">${bars(n.rssi)}<b>${esc(n.ssid)}</b><span class="muted">${n.secure?t('bd.secure'):t('bd.open')} · ${n.rssi}</span></button>`).join('');return {note:t('bd.nNets',r.count)}});
 $('#wList').onclick=e=>{const b=e.target.closest('[data-ssid]');if(!b)return;const i=$('[data-k="rb:/api/wifi|ssid"]');i.value=b.dataset.ssid;i.dispatchEvent(new Event('input',{bubbles:true}));$('[data-k="rb:/api/wifi|pass"]').focus()};
 $('#otaGo').onclick=async e=>{const f=$('#otaF').files[0];const b=e.target;if(!f){sv(svOf(b),'bad',t('bd.pickBin'));return}b.disabled=true;$('#otaP').hidden=false;const s=svOf(b);
  const onP=p=>{$('#otaBar').style.width=p+'%';sv(s,'busy');s.textContent=p+'%'};
  try{await reboot(()=>upload(f,onP),undefined,t('bd.newFw',f.name))}catch(err){sv(s,'bad',errT(err))}b.disabled=false};
 if(has('ghota')){saver($('#cOta'),genericSave,'[data-k]');$('#ghChk').onclick=e=>run(e.target,async()=>{await API.post('/api/fw/check');await this.gh()},t('bd.checking'));
  $('#ghGo').onclick=e=>ask(e.target,t('bd.ghAsk',this.ghTag),()=>run(e.target,async()=>{await API.post('/api/fw/install');await this.gh()},t('bd.downloading')))}
 if(has('logfs'))$('#logs').onclick=e=>{const b=e.target.closest('[data-n]');if(b)run(b,()=>download('/api/logs/file?n='+b.dataset.n,'boot-'+b.dataset.n+'.log'))};
 this.fw=se.fw;this.cfgBind();
 $('#rbt').onclick=e=>ask(e.target,t('bd.rebootAsk'),()=>reboot().catch(err=>sv(svOf(e.target),'bad',errT(err))));
 $('#fac').onclick=e=>ask(e.target,t('bd.factoryAsk'),()=>reboot('/api/factory?confirm=factory',undefined,t('bd.factoryWhy')).catch(err=>sv(svOf(e.target),'bad',errT(err))),'factory');
 this.bleOff=!B||se.bleMode==='off';await this.tick();
},
/* файл налаштувань: GET /api/config у файл; з файлу — /api/config?dry=1 (що зміниться, або всі помилки), потім POST */
cfgBind(){
 $('#cfgSave').onclick=e=>run(e.target,async()=>{const c=await API.get('/api/config');const d=new Date().toISOString().slice(0,10);
  return {note:saveText('megaopen-settings-'+d+'.json',JSON.stringify(c,null,1))}});
 const prev=$('#cfgPrev'),lbl=id=>{const f=(CAT.settings||[]).find(x=>x.id===id);return f&&f.label?f.label:id};
 $('#cfgF').onchange=async e=>{const f=e.target.files[0];prev.innerHTML='';if(!f)return;let doc;
  try{doc=JSON.parse(await f.text())}catch(x){sv(svOf(e.target),'bad',t('bd.notJson'));return}
  sv(svOf(e.target),'busy');let p;
  try{p=await API.post('/api/config?dry=1',doc)}catch(x){sv(svOf(e.target),'bad',t('bd.fileBad'));
   prev.innerHTML=row(t('bd.nothingChanged'),'',errLines(x.message).map(esc).join('<br>'));return}
  sv(svOf(e.target),'ok',t('bd.checked'));
  const ch=p.changes||[],fw=p.fileFw&&p.fileFw!==this.fw?row(t('bd.otherFw'),chipH('warn',p.fileFw),t('bd.otherFwH')):'';
  prev.innerHTML=fw+row(ch.length?t('bd.willChange',ch.length):t('bd.noChange'),p.reboot?chipH('warn',t('bd.needRestart')):'',ch.map(lbl).map(esc).join(' · '))+
   (p.knobs?row(t('bd.knobs'),'',t('bd.knobsFile')+((p.clamped||[]).length?t('bd.clamped',p.clamped.map(esc).join(', ')):'')):'')+
   (p.map||p.hu||p.formulas||p.rules?row(t('bd.carFile'),'',t('bd.carFileH',[p.map&&t('bd.partMap'),p.hu&&t('bd.partHu'),p.formulas&&t('bd.partFormulas'),p.rules&&t('bd.partRules')].filter(Boolean).join(', '))):'')+
   (p.picture?row(t('bd.picFile'),'',t('bd.picFileH')):'')+
   ((p.skipped||[]).length?row(t('bd.skipped'),chipH('off',String(p.skipped.length)),p.skipped.map(lbl).map(esc).join(' · ')):'')+
   (p.unknown?row(t('bd.unknown'),chipH('off',String(p.unknown)),t('bd.unknownH')):'')+
   `<div class="fr"><button class="btn pri" type="button" id="cfgGo">${t('bd.apply')}</button><button class="btn" type="button" id="cfgNo">${t('bd.cancel')}</button></div>`;
  $('#cfgNo').onclick=()=>{prev.innerHTML='';e.target.value=''};
  $('#cfgGo').onclick=b=>run(b.target,async()=>{const r=await API.post('/api/config',doc);prev.innerHTML='';e.target.value='';
   const part=(r&&r.partial)||[];
   if(part.length)prev.innerHTML=row(t('bd.partial'),chipH('warn',String(part.length)),part.map(errLine).map(esc).join('<br>'));
   if(r&&r.pendingReboot){prev.innerHTML+=row(t('bd.applied'),`<button class="btn" type="button" id="cfgRb">${t('bd.restart')}</button>`,t('bd.appliedH'));$('#cfgRb').onclick=x=>reboot().catch(err=>sv(svOf(x.target),'bad',errT(err)))}
   return {note:part.length?t('bd.notePartial'):t('bd.noteApplied')}})}},
/* GhOta: стан з /api/fw; phase -> чип, підпис, смуга. written триває мить: плата перезавантажується сама, як після файлу.
   queued: натиснуте чекає, поки журнал на GitHub допише свою частину, і йде наступним, саме */
async gh(){const v=await API.get('/api/fw');if(!$('#ghSt'))return;this.ghTag=v.latest;
 const busy=v.phase==='checking'||v.phase==='downloading',pct=v.size?Math.floor(v.got/v.size*100):0;
 const[st,tx,w]=v.queued?['warn',t('bd.gh.queued'),t('bd.gh.queuedW')]:{idle:['off',t('bd.gh.idle'),t('bd.gh.this',v.tag||v.fw)],checking:['warn',t('bd.gh.checking'),''],current:['ok',t('bd.gh.current'),t('bd.gh.latestThis',v.latest,v.tag||v.fw)],
  available:['warn',t('bd.gh.available',v.latest),t('bd.gh.this',v.tag||v.fw)+' · '+fmtB(v.size)],downloading:['warn',t('bd.gh.dl',pct),t('bd.gh.of',fmtB(v.got),fmtB(v.size))],
  written:['warn',t('bd.gh.written',v.latest),t('bd.gh.writtenW')],
  rebooting:['ok',t('bd.gh.rebooting'),t('bd.gh.rebootingW',v.latest)],failed:['bad',t('bd.gh.failed'),v.err?errLine(v.err):'']}[v.phase]||['off',v.phase,''];
 setChip('#ghSt',st,tx);$('#ghW').textContent=w;$('#ghChk').disabled=busy||v.phase==='written'||v.phase==='rebooting';
 const go=$('#ghGo');go.hidden=v.phase!=='available';go.textContent=t('bd.gh.updateTo',v.latest);
 /* пряме посилання на образ і сторінка релізу: з телефона, коли плата сама не може скачати; лише https, лише GitHub */
 const lk=(v.phase==='available'||v.phase==='failed')&&/^https:\/\//.test(v.url||'')&&v.latest;
 $('#ghL').hidden=!lk;if(lk){$('#ghA').href=v.url;$('#ghA').setAttribute('download',v.asset||'');$('#ghR').href='https://github.com/'+v.repo+'/releases/tag/'+encodeURIComponent(v.latest)}
 $('#ghP').hidden=v.phase!=='downloading'||!!v.queued;$('#ghBar').style.width=pct+'%';
 if(v.phase==='rebooting'&&!REBOOTING)reboot(async()=>{},undefined,t('bd.gh.from',v.latest))},
/* рівні окремих тегів: рядок "tag=LVL tag=LVL" (logTags) рядками; теги — ті, що плата бачила (/api/logs/tags) */
async logTags(spec){const box=$('#ltRows');if(!box)return;
 const parse=s=>s.split(/[\s,;]+/).filter(Boolean).map(x=>x.split('=')).filter(p=>p.length===2&&p[0]);
 let rows=parse(spec);
 const save=async b=>{const v=rows.map(p=>p[0]+'='+p[1]).join(' ');await run(b,()=>API.post('/api/settings',{logTags:v}),t('lv.saved'));draw()};
 const draw=()=>{box.innerHTML=rows.length?rows.map((p,i)=>row(`<span class="mono">${esc(p[0])}</span>`,`<span class="mono">${esc(p[1])}</span> <button class="btn sm" type="button" data-rm="${i}" aria-label="${esc(t('bd.logTagRm'))}">✕</button>`)).join(''):`<div class="row muted">${esc(t('bd.logTagsNone'))}</div>`};
 draw();
 const r=await getIf(true,'/api/logs/tags');const tags=((r&&r.tags)||[]).map(x=>x.tag).sort();
 $('#ltTag').innerHTML=tags.map(x=>`<option value="${esc(x)}">${esc(x)}</option>`).join('');
 box.onclick=e=>{const b=e.target.closest('[data-rm]');if(!b)return;rows.splice(+b.dataset.rm,1);save(b)};
 $('#ltAdd').onclick=e=>{const tg=$('#ltTag').value,lv=$('#ltLvl').value;if(!tg)return;
  rows=rows.filter(p=>p[0]!==tg);rows.push([tg,lv]);save(e.target)}},
/* Хмара: кнопки, поля, вимикачі. Вимикачі й ліміт CAN — автозбереженням, одним POST {cats:{id:{…}}} */
cloudBind(v){const box=$('#cCloud');
 saver(box,async(ks,scope)=>{const body={};for(const k of ks){const el=scope.querySelector(`[data-k="${k}"]`);const x=val(el);if(x!==undefined)setPath(body,k.split('|')[1],x)}
  if(Object.keys(body).length){await API.post('/api/cloud',body);await this.cloud()}},'[data-k]');
 const field=(id,key,done)=>$(id).addEventListener('change',e=>{const el=e.target,x=el.value.trim();if(key==='token'&&!x)return;
  run(el,async()=>{await API.post('/api/cloud',{[key]:x});if(done)done(el);await this.cloud()})});
 field('#clRepo','repo');
 field('#clTok','token',el=>{el.value='';el.hidden=true});
 field('#clNameIn','name',el=>{el.hidden=true;$('#clName').hidden=$('#clRen').hidden=false});
 $('#clTokB').onclick=e=>{e.target.hidden=true;const i=$('#clTok');i.hidden=false;i.focus()};
 $('#clRen').onclick=e=>{e.target.hidden=$('#clName').hidden=true;const i=$('#clNameIn');i.hidden=false;i.focus()};
 $('#clSync').onclick=e=>run(e.target,async()=>{await API.post('/api/cloud/act',{what:'sync'});await this.cloud()});
 $('#clDevB').onclick=e=>run(e.target,async()=>{const d=await this.devices(true);if(d&&d.state==='err')throw new Error(d.err)});
 /* дії категорії: взяти й надіслати файла конфігу питають спершу (заміна з одного боку) */
 box.addEventListener('click',e=>{const b=e.target.closest('[data-what]');if(!b)return;const body={cat:b.dataset.cat,what:b.dataset.what};
  const go=()=>run(b,async()=>{await API.post('/api/cloud/act',body);await this.cloud()});
  const x=byId((this.clV||{}).cats,body.cat),q=CL_ASK()[body.what];
  if(q&&x&&x.dir==='both')ask(b,q,go);else go()});
 this.clDraw(v);
 this.devices(false).catch(e=>{const d=$('#clDev');if(d)d.innerHTML=`<div class="row muted">${esc(errT(e))}</div>`})},
async cloud(){const v=await API.get('/api/cloud');if($('#clConn'))this.clDraw(v)},
clDraw(v){this.clV=v;const c=v.conn,cats=v.cats||[],ago=cats.map(x=>x.okAgoS).filter(s=>s!=null);
 const[cc,cw]=clSt(CL_CONN,c.state);setChip('#clConn',cc,cw);
 $('#clConnW').textContent=[clW(CL_VIA,c.via),ago.length?clAgo(Math.min(...ago)):'',c.busy?'…':''].filter(Boolean).join(' · ');
 $('#clTokSt').textContent=c.hasToken?t('cl.tokenSet'):t('cl.tokenNone');
 const ti=$('#clTok');if(!c.hasToken)ti.hidden=false;$('#clTokB').hidden=!ti.hidden;
 $('#clName').textContent=c.name||c.device;$('#clFolder').textContent=t('cl.folder',c.device);
 put($('#clRepo'),c.repo);put($('#clNameIn'),c.name);
 for(const x of cats){const el=$('#clS-'+x.id);if(!el)continue;
  for(const f of['on','autoPull','limitMB'])if(f in x)put($(`[data-k="${clK(x.id,f)}"]`),x[f]);
  const[st,w]=clChip(x);setChip(el,st,w);$('#clW-'+x.id).textContent=clDetail(x);
  const a=$('#clA-'+x.id),acts=x.acts||[],sig=acts.join();
  if(a.dataset.sig!==sig){a.dataset.sig=sig;a.hidden=!acts.length;
   a.innerHTML=acts.map(w=>`<button class="btn sm" type="button" data-cat="${esc(x.id)}" data-what="${esc(w)}">${esc(clW(CL_ACT,w))}</button>`).join('')}}
 /* помилка підключення: що сталося (код плати словами або стан) і що зробити */
 const e=$('#clErr');e.hidden=c.state==='ok'||c.state==='off';
 if(!e.hidden){$('#clErrT').textContent=t('cl.err')+': '+(c.err?errLine(c.err):clSt(CL_CONN,c.state)[1]);$('#clErrW').textContent=CL_FIX()[c.state]||''}},
/* пристрої в репо (§2.6): плата читає корінь лише на вимогу. refresh=1 одразу каже loading — опитуємо до ok/err.
   Перший показ без списку теж просить прочитати */
async devices(refresh){let d=await API.get('/api/cloud/devices'+(refresh?'?refresh=1':''));
 if(!refresh&&d.state!=='loading'&&!(d.list||[]).length)d=await API.get('/api/cloud/devices?refresh=1');
 for(let i=0;d.state==='loading'&&i<30;i++){this.devDraw(d);await sleep(1000);if(!$('#clDev'))return;d=await API.get('/api/cloud/devices')}
 this.devDraw(d);return d},
devDraw(d){const box=$('#clDev');if(!box)return;const list=d.list||[];
 const line=w=>`<div class="row muted"><small>${esc(w)}</small></div>`;
 box.innerHTML=list.map(x=>row(`${x.self?'●':'○'} ${esc(x.name||x.id)}`,'',[`<span class="mono">${esc(x.id)}</span>`,esc(x.fw||DASH),esc(x.self?t('cl.devThis'):clSeen(x.seen))].join(' · '))).join('')+
  (d.state==='loading'?line(t('cl.devLoading')):d.state==='err'?line(errLine(d.err)):!list.some(x=>!x.self)?line(t('cl.devNone')):'')},
async tick(){const[st,ble]=await Promise.all([API.get('/api/status'),getIf(has('display')&&has('ble')&&!this.bleOff,'/api/ble')]);if(!$('#wNow'))return;
 if(has('ghota'))await this.gh();
 if(this.cl)await this.cloud();
 wifiChip($('#wNow'),$('#wNowW'),st,t('bd.noNets'));
 if(this.bleOff||!ble)return;
 setChip('#bSt',ble.connected?'ok':ble.bonded?'warn':'off',ble.connected?t('bd.bt.connected'):ble.bonded?t('bd.bt.bonded'):t('bd.bt.none'));
 $('#bName').textContent=ble.connected?ble.address||'':t('bd.bt.visible');$('#bForget').disabled=!ble.bonded}};
