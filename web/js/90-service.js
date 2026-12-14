/* ---------- Сервіс ---------- */
/* межі числа з реєстру налаштувань (CAT.settings): ті самі, що перевіряє прошивка */
const regOf=id=>(CAT.settings||[]).find(x=>x.id===id)||{};
const regRange=id=>{const f=regOf(id);return f.type==='int'?`min="${f.min}" max="${f.max}"${f.step?` step="${f.step}"`:''}`:''};
const regOpts=id=>(regOf(id).enum||[]).map(o=>[o.v,o.name]);
SCR.service={title:'nav.service',async render(m){
 const D=has('display'),V=has('vehicle'),CP=has('capture');
 const[me,msgs,can,se]=await Promise.all([getIf(D,'/api/media'),API.get('/api/messages'),getIf(V,'/api/can'),API.get('/api/settings')]);
 /* режим розробника живе в браузері; плата знає його лише до перезапуску (devMode) */
 if(DEV&&!se.devMode)API.post('/api/settings',{devMode:true}).catch(()=>{});
 const MS=msgs.messages||[];this.n=0;this.paused=false;this.lines=[];this.tagF='all';this.since=0;this.busy=false;this.boot=undefined;this.drop=undefined;
 const PK=CAT.panelKeys.filter(k=>k.src==='wheel');
 m.innerHTML=
 card(t('sv.log'),`<div class="pad"><div class="seg wrap" id="lgTag" data-v="all">${['all',...CAT.logTags].map(g=>`<button type="button" class="${g==='all'?'on':''}" data-val="${esc(g)}">${g==='all'?t('sv.all'):esc(g)}</button>`).join('')}</div></div>`+
  row(t('sv.level'),sel('/api/settings|logLevel',regOpts('logLevel'),se.logLevel,'data-str'),t('bd.volatile'))+
  `<div class="fr"><button class="btn" type="button" id="lgP">${t('sv.pause')}</button><button class="btn" type="button" id="lgC">${t('sv.clear')}</button><button class="btn" type="button" id="lgD">${t('bd.download')}</button></div><div class="log" id="lg"></div>`,'','full')+
 (D? card(t('sv.wire'),row('','',t('sv.wireH'))+
  `<div class="fr">${sel('wK',PK.map(a=>[a.wire,a.name]),PK.length?PK[0].wire:'','data-nosave data-str id="wK"')}<button class="btn" type="button" data-wire="0">${t('sv.click')}</button><button class="btn" type="button" data-wire="1">${t('sv.hold')}</button></div>`,'','custom')+
 card(t('sv.test'),row('','',t('sv.testH'))+`<div class="fr"><input class="in" id="iT" placeholder="${esc(t('sv.title'))}" value="Test"><input class="in" id="iA" placeholder="${esc(t('sv.artist'))}" value="MegaOpen"></div><div class="fr"><input class="in" type="number" id="iE" value="30" style="width:80px" aria-label="${esc(t('sv.elapsed'))}"><input class="in" type="number" id="iD" value="200" style="width:80px" aria-label="${esc(t('sv.duration'))}"><button class="btn pri" type="button" id="iGo">${t('sv.show')}</button><button class="btn" type="button" id="spGo">${t('sv.splash')}</button></div>`,'','custom')+
 card(t('sv.hu'),row('','',t('sv.huH'))+`<div class="kv"><div><small>${t('sv.huT')}</small><b id="huT"></b></div><div><small>${t('sv.huA')}</small><b id="huA"></b></div><div><small>${t('sv.huN')}</small><b id="huN"></b></div><div><small>${t('sv.huS')}</small><b id="huS"></b></div></div>`+
  row(t('sv.titleFirst'),sw('/api/settings|huTitleFirst',se.huTitleFirst))+
  `<div class="fr"><button class="btn dng" type="button" id="huF">${t('sv.forget')}</button></div>`):'')+
 card(t('sv.huWire'),`<details class="sub"><summary>${t('sv.msgs',MS.length)}</summary><div class="tw"><table><thead><tr><th>${t('sv.thName')}</th><th>cmd</th><th>${t('sv.thMs')}</th><th>${t('sv.thOn')}</th><th></th></tr></thead><tbody id="msgs">${MS.map(x=>`<tr data-id="${x.id}"><td>${esc(x.name)}</td><td class="mono">${h2(x.cmd)}</td><td class="num">${x.interval}</td><td><label class="cbh"><input type="checkbox" class="cb" data-en${x.enabled?' checked':''} aria-label="${esc(t('sv.enabled'))}"></label></td><td><button class="btn sm" type="button" data-send${x.ready?'':' disabled'}>▶</button></td></tr>`).join('')}</tbody></table></div></details>
  <details class="sub"><summary>${t('sv.key')}</summary><div class="fr"><input class="in code" id="kc" placeholder="16" maxlength="2">${sel('ks',[[1,t('sv.press')],[2,t('sv.long')]],1,'data-nosave id="ks"')}<button class="btn pri" type="button" id="kGo">${t('sv.send')}</button></div><div class="pad"><div class="seg wrap" id="cat">${CAT.huKeys.map(k=>`<button type="button" data-kc="${esc(k.code)}">${esc(k.code)} ${esc(k.name)}</button>`).join('')}</div></div></details>
  <details class="sub"><summary>${t('sv.raw')}</summary><div class="fr"><input class="in code" id="rC" placeholder="cmd" maxlength="2"><input class="in" id="rD" placeholder="${esc(t('sv.rawPh'))}"><button class="btn pri" type="button" id="rGo">${t('sv.send')}</button></div></details>
  <details class="sub" id="ringD"><summary>${t('sv.ring')}</summary><pre class="json" id="ring"></pre></details>`,'','custom')+
 (V?card(t('sv.canb'),'<div class="kv" id="cb"></div>'+
  row(t('sv.ecc'),`<button class="btn sm" type="button" id="eccGo">${t('sv.eccGo')}</button>`,'',t('sv.eccH'))+'<pre class="json" id="ecc" hidden></pre>'):'')+
 (CP?card(t('sv.cap'),row(t('sv.capRing'),sw('/api/settings|cap.ring',se['cap.ring']),t('sv.capRingH'))+row(t('k.set.cap.fill'),num('/api/settings|cap.fill',se['cap.fill'],regRange('cap.fill')))+row(t('k.set.cap.fileMB'),num('/api/settings|cap.fileMB',se['cap.fileMB'],regRange('cap.fileMB')))+row(t('k.set.cap.autoProtect'),sw('/api/settings|cap.autoProtect',se['cap.autoProtect']))+
  `<div class="fr"><button class="btn dng" type="button" id="capFmt">${t('sv.capFmt')}</button></div>`):'');
 $$('.card:not(.custom)',m).forEach(c=>saver(c,genericSave,'[data-k]'));
 // лог: опитування /api/logs?since= раз на секунду замість WebSocket; more — плата
 // віддала не все (до 200 рядків за раз), lost — кільце витіснило рядки раніше, ніж сторінка їх забрала
 const lg=$('#lg'),lnTxt=l=>l.lost?t('sv.lost',l.lost):l.drop?t('sv.drop',l.drop):`${(l.t/1000).toFixed(1)} ${l.l} [${l.tag}] ${l.msg}`;
 const draw=()=>{lg.innerHTML=this.lines.filter(l=>l.lost||l.drop||this.tagF==='all'||l.tag===this.tagF).slice(-400).map(l=>`<span class="${l.lost||l.drop?'W':l.l[0]}">${esc(lnTxt(l))}</span>`).join('\n');lg.scrollTop=lg.scrollHeight};
 const poll=async()=>{if(this.busy)return;this.busy=true;try{let got=0;for(let i=0;i<10;i++){const r=await API.get('/api/logs?since='+this.since);
   /* інший boot — плата перезапустилась: спочатку, з since=0, без позначки пропуску */
   if(this.boot!==undefined&&r.boot!==this.boot){this.boot=r.boot;this.since=0;this.drop=r.dropped;continue}
   this.boot=r.boot;if(this.drop!==undefined&&r.dropped>this.drop){this.lines.push({drop:r.dropped-this.drop});got++}this.drop=r.dropped;
   /* перше опитування починає з найстаршого рядка в кільці: що було до нього — не пропуск */
   if(r.lost&&this.since)this.lines.push({lost:r.lost});this.since=r.next;this.lines.push(...r.lines);got+=r.lines.length+(r.lost?1:0);if(!r.more)break}
  if(got){if(this.lines.length>2000)this.lines.splice(0,this.lines.length-2000);if(!this.paused)draw()}}catch(e){}finally{this.busy=false}};
 await poll();const lt=setInterval(poll,1000);leave=()=>clearInterval(lt);
 $('#lgTag').addEventListener('change',()=>{this.tagF=$('#lgTag').dataset.v;draw()});
 $('#lgP').onclick=e=>{this.paused=!this.paused;e.target.textContent=this.paused?t('sv.resume'):t('sv.pause');if(!this.paused)draw()};
 $('#lgC').onclick=()=>{this.lines=[];draw()};
 $('#lgD').onclick=e=>sv(svOf(e.target),'ok',saveText('log.txt',this.lines.map(lnTxt).join('\n'))+t('sv.lines',this.lines.length));
 // коліщатко, тестовий трек, ГУ
 if(D){ $$('[data-wire]',m).forEach(b=>b.onclick=()=>run(b,()=>API.post('/api/display/key?wire=1&code='+$('#wK').value+'&hold='+b.dataset.wire)));
 /* утримання коліщатка не має форми на шині: каталог каже wireHold:false */
 const wH=()=>{$('[data-wire="1"]',m).disabled=(PK.find(k=>k.wire===$('#wK').value)||{}).wireHold===false};$('#wK').addEventListener('change',wH);wH();
 $('#iGo').onclick=e=>run(e.target,()=>API.post('/api/media',{title:$('#iT').value,artist:$('#iA').value,elapsed:+$('#iE').value,duration:+$('#iD').value}));
 $('#spGo').onclick=e=>run(e.target,()=>API.post('/api/media',{splashNow:true}));
 $('#huF').onclick=e=>ask(e.target,t('sv.forgetAsk'),()=>run(e.target,()=>API.post('/api/settings',{huForget:true}),t('sv.forgotten')))}
 /* таблиця реєстру huMessages: рядок i = повідомлення i, [увімк]; лише в RAM, тож шлемо всі рядки */
 $('#msgs').addEventListener('change',e=>{if(e.target.dataset.en===undefined)return;
  run(e.target,()=>API.post('/api/settings',{huMessages:$$('#msgs tr').map(tr=>[$('[data-en]',tr).checked])}))});
 $('#msgs').addEventListener('click',e=>{const b=e.target.closest('[data-send]');if(!b)return;const id=b.closest('tr').dataset.id;run(b,()=>API.post('/api/messages/send?id='+id),t('sv.sent'))});
 $('#cat').onclick=e=>{const b=e.target.closest('[data-kc]');if(b)$('#kc').value=b.dataset.kc};
 $('#kGo').onclick=e=>run(e.target,()=>API.post('/api/canbox/key?code='+$('#kc').value+'&state='+$('#ks').value));
 $('#rGo').onclick=e=>run(e.target,()=>API.post('/api/canbox/raw?cmd='+$('#rC').value+'&data='+encodeURIComponent($('#rD').value)).then(r=>({note:r.bytes})));
 if(V){$('#eccGo').onclick=e=>run(e.target,async()=>{const r=await API.get('/api/can/ecc');const p=$('#ecc');p.hidden=false;p.textContent=(r.seen||[]).map(x=>t('sv.eccRow',x.count,x.type,x.dir,x.where,h2(x.raw))).join('\n')||t('sv.eccNone');return {note:t('sv.samples')}});}
 if(CP)$('#capFmt').onclick=e=>ask(e.target,t('sv.capFmtAsk'),()=>run(e.target,()=>API.post('/api/cap/format?confirm=cap'),t('sv.erased')),'cap');
 await this.tick();
},async tick(){this.n++;const D=has('display');const[me,can]=await Promise.all([getIf(D,'/api/media'),getIf(has('vehicle'),'/api/can')]);if(!$('#lg'))return;
 if(me){const hx=n=>n?'0x'+h2(n):DASH,src=enumOf('mediaSrc',me.sourceActive);$('#huT').textContent=hx(me.huTitleCmd||me.huLearnedTitle);$('#huA').textContent=hx(me.huArtistCmd||me.huLearnedArtist);$('#huN').textContent=fmtN(me.huFrames||0);$('#huS').textContent=src?src.name:me.sourceActive||DASH}
 if(can){$('#cb').innerHTML=[[t('sv.canState'),can.state],[t('sv.canErr'),can.rxErr+' / '+can.txErr],[t('sv.canBus'),can.busErr],[t('sv.canRx'),fmtN(can.twaiRx)],[t('sv.canTx'),fmtN(can.twaiTxOk)+' / '+can.twaiTxFail],[t('sv.canPins'),can.rxPin+' / '+can.txPin]].map(([a,b])=>`<div><small>${a}</small><b>${esc(b)}</b></div>`).join('');}
 if($('#ringD').open&&this.n%2===0){const r=await API.get('/api/canbox/last');$('#ring').textContent=(r.frames||[]).map(x=>t('sv.ageS',(x.ageMs/1000).toFixed(1))+'  '+x.dir+' '+x.cmd+' '+x.data+(x.ascii?'  '+x.ascii:'')).join('\n')||t('sv.empty')}
}};
