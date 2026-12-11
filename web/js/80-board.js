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
SCR.board={title:'nav.board',async render(m){
 const B=has('ble');
 const[st,se,lg,lp,fw,sy]=await Promise.all([API.get('/api/status'),API.get('/api/settings'),getIf(has('logfs'),'/api/logs'),getIf(has('logpush'),'/api/logpush'),getIf(has('ghota'),'/api/fw'),getIf(has('logpush'),'/api/cfgsync')]);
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
 /* логи в GitHub (LogPush): токен ніколи не повертається, лише hasToken */
 (lp?card(t('bd.push'),row(t('bd.pushSt'),'<span id="pSt" class="chip off">…</span>','<span id="pW"></span>',t('bd.pushH'))+
  row(t('bd.pushOn'),sw('/api/logpush|on',lp.on))+row(t('bd.pushTok'),txt('/api/logpush|token','',lp.hasToken?t('bd.pushTokSet'):'github_pat_…','in','password'),'',t('bd.pushTokH'))+
  row(t('bd.pushRepo'),txt('/api/logpush|repo',lp.repo,'owner/name'),t('bd.pushDev',lp.device))+
  (lp.canMB!==undefined?row(t('bd.pushCan'),sw('/api/logpush|can',lp.can),'',t('bd.pushCanH'))+
   row(t('bd.pushCanMB'),txt('/api/logpush|canMB',lp.canMB,'200','in','number','min="1" max="5000" style="max-width:8em"'),'<span id="pCan"></span>'):'')+
  `<div class="fr"><button class="btn" type="button" id="pNow">${t('bd.pushNow')}</button></div>`,'cPush'):'')+
 /* конфіг авто (/cfg/car.json) і його копія в тому ж репозиторії (CfgSync) */
 (sy?card(t('bd.sync'),row(t('bd.syncSt'),'<span id="sySt" class="chip off">…</span>','<span id="syW"></span>',t('bd.syncH',sy.path))+
  row(t('bd.syncOn'),sw('/api/cfgsync|on',sy.on))+row(t('bd.syncAuto'),sw('/api/cfgsync|auto',sy.auto),'',t('bd.syncAutoH'))+
  `<div class="fr"><button class="btn" type="button" id="syChk">${t('bd.check')}</button><button class="btn" type="button" id="syPull">${t('bd.syncPull')}</button><button class="btn" type="button" id="syPush">${t('bd.syncPush')}</button></div>`+
  /* налаштування плати (settings.json): беруться з GitHub самі; тут стан і кнопки на випадок конфлікту */
  (sy.settings?row(t('bd.syncSet'),'<span id="ssSt" class="chip off">…</span>','<span id="ssW"></span>',t('bd.syncSetH',sy.settings.path))+
   `<div class="fr"><button class="btn" type="button" id="ssChk">${t('bd.check')}</button><button class="btn" type="button" id="ssPull">${t('bd.syncPull')}</button><button class="btn" type="button" id="ssPush">${t('bd.syncPush')}</button></div>`:''),'cSync'):'')+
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
 this.sy=!!sy;if(sy){saver($('#cSync'),genericSave,'[data-k]');
  const act=(id,what,ask)=>$(id).onclick=e=>{if(ask&&!confirm(t(ask)))return;run(e.target,async()=>{await API.post('/api/cfgsync',{do:what});await this.sync()})};
  act('#syChk','check');act('#syPull','pull','bd.syncPullQ');act('#syPush','push','bd.syncPushQ');
  if(sy.settings){const sact=(id,what,ask)=>$(id).onclick=e=>{if(ask&&!confirm(t(ask)))return;run(e.target,async()=>{await API.post('/api/cfgsync',{do:what,file:'settings'});await this.sync()})};
   sact('#ssChk','check');sact('#ssPull','pull','bd.syncSetPullQ');sact('#ssPush','push','bd.syncSetPushQ')}}
 this.lp=!!lp;if(lp){saver($('#cPush'),genericSave,'[data-k]');$('#pNow').onclick=e=>run(e.target,async()=>{await API.post('/api/logpush',{now:true});await this.push()})}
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
/* LogPush: стан з /api/logpush -> чип і рядок (файли, надіслано, у черзі, помилка) */
async push(){const v=await API.get('/api/logpush');if(!$('#pSt'))return;
 const[st,tx]={off:['off',t('bd.push.off')],waiting:['ok',t('bd.push.waiting')],pushing:['warn',t('bd.push.pushing')],stopped:['bad',t('bd.push.stopped')]}[v.state]||['off',v.state];
 setChip('#pSt',v.err&&v.state!=='stopped'?'warn':st,tx);
 $('#pW').textContent=t('bd.push.stats',v.files,fmtB(v.sent),fmtB(v.queued))+(v.okAgoMs?' · '+t('bd.push.ago',Math.round(v.okAgoMs/1000)):'')+(v.lost?' · '+t('bd.push.lost',fmtB(v.lost)):'')+(v.err?' · '+errLine(v.err):'')
 if($('#pCan'))$('#pCan').textContent=v.can?t('bd.push.can',fmtB(v.canToday),v.canMB)+(v.canBudget?' · '+t('bd.push.canFull'):''):''},
/* CfgSync: хто новіший (плата чи GitHub), відбитки обох копій, помилка */
async sync(){const v=await API.get('/api/cfgsync');if(!$('#sySt'))return;
 const m={same:['ok','bd.sync.same'],push:['warn','bd.sync.push'],pull:['warn','bd.sync.pull'],conflict:['bad','bd.sync.conflict'],unknown:['off','bd.sync.unknown']}[v.verdict]||['off','bd.sync.unknown'];
 const off=!v.on?'bd.sync.off':!v.ready?'bd.sync.noToken':'';
 setChip('#sySt',off?'off':v.busy?'warn':m[0],t(off||(v.busy?'bd.sync.busy':m[1])));
 const s7=x=>x?x.slice(0,7):'—';
 $('#syW').textContent=(v.checkedAgoMs?t('bd.sync.shas',s7(v.local),s7(v.remote))+' · '+t('bd.push.ago',Math.round(v.checkedAgoMs/1000)):'')+(v.err?' · '+errLine(v.err):'');
 if(v.settings&&$('#ssSt')){const x=v.settings,mm={same:['ok','bd.sync.same'],push:['warn','bd.sync.push'],pull:['warn','bd.sync.pull'],conflict:['bad','bd.sync.conflict'],unknown:['off','bd.sync.unknown']}[x.verdict]||['off','bd.sync.unknown'];
  const o=!v.on?'bd.sync.off':!x.ready?'bd.sync.noToken':'';
  setChip('#ssSt',o?'off':x.trial?'warn':x.busy?'warn':mm[0],t(o||(x.trial?'bd.sync.trial':x.busy?'bd.sync.busy':mm[1])));
  $('#ssW').textContent=(x.checkedAgoMs?t('bd.sync.shas',(x.local||'').slice(0,7)||'—',(x.remote||'').slice(0,7)||'—')+' · '+t('bd.push.ago',Math.round(x.checkedAgoMs/1000)):'')+(x.err?' · '+errLine(x.err):'')}},
async tick(){const[st,ble]=await Promise.all([API.get('/api/status'),getIf(has('display')&&has('ble')&&!this.bleOff,'/api/ble')]);if(!$('#wNow'))return;
 if(has('ghota'))await this.gh();
 if(this.lp)await this.push();
 if(this.sy)await this.sync();
 wifiChip($('#wNow'),$('#wNowW'),st,t('bd.noNets'));
 if(this.bleOff||!ble)return;
 setChip('#bSt',ble.connected?'ok':ble.bonded?'warn':'off',ble.connected?t('bd.bt.connected'):ble.bonded?t('bd.bt.bonded'):t('bd.bt.none'));
 $('#bName').textContent=ble.connected?ble.address||'':t('bd.bt.visible');$('#bForget').disabled=!ble.bonded}};
