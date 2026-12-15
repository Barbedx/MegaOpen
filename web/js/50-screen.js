/* ---------- Екран ---------- */
/* пояснення до типу панелі — sc.panelHint.<id>; нема — лише назва */
const panelHint=id=>tHas('sc.panelHint.'+id)?': '+t('sc.panelHint.'+id):'';
const clkSrcT=s=>tHas('sc.clk.'+s)?t('sc.clk.'+s):s;
const mk=f=>$(`[data-k="/api/media|${f}"]`);
/* картинку видно лише біля вузьких рядків (info, text); інакше розкладка її накриває */
const paneSeen=l=>l==='info'||l==='text';
/* відмова для файлу екранів: e.file_failed і e.bad_json кажуть про файл авто і запит, тут — свої слова */
const SCR_E={file_failed:'sc.scrFileFailed',bad_json:'bd.notJson'};
const scrErr=x=>SCR_E[x.message]?(x.status?x.status+' · ':'')+t(SCR_E[x.message]):errT(x);
/* параметри розкладки — поля з каталогу (layouts[].params), той самий рендер, що й консоль */
function lpHTML(me){return (layoutOf(me.layout).params||[]).map(f=>row(fieldLabel(f),fieldCtrl(f,'/api/media|'+f.n,me[f.n]),f.hint?esc(f.hint):'')).join('')}
/* /api/media плоско, як ключі полів: pane — 'auto' або сцена */
const mediaFlat=me=>({...me,pane:me.pane?(me.pane.auto?'auto':me.pane.scene):undefined,paneSpeed:me.pane&&me.pane.speed,paneCycleS:me.pane&&me.pane.cycleS});
SCR.screen={title:'nav.screen',async render(m){
 if(!has('display')){m.innerHTML=notBuilt(t('nav.screen'),t('sc.noPanel'));return}
 const[me,se,di]=await Promise.all([API.get('/api/media'),API.get('/api/settings'),API.get('/api/display')]);
 const ams=has('ble')&&!!(byId(CAT.bleModes,se.bleMode)||{}).ams;this.ams=ams;
 const panel=byId(CAT.panels,di.type)||{id:di.type,name:di.type,caps:[]},lays=CAT.layouts.filter(l=>(l.panels||[]).includes(di.type)),hasPane=(panel.caps||[]).includes('pane');
 const srcs=enumList('mediaSrc').filter(e=>e.pick&&(ams||!e.ams)).map(e=>[e.v,e.name]),pv=mediaFlat(me).pane;
 m.innerHTML=
 card(t('sc.panel'),
  row(t('sc.show'),sel('/api/settings|screenMode',regOpts('screenMode'),se.screenMode,'data-str'),'',t('sc.showH'))+
  `<div class="glasswrap"><canvas id="glass" class="glassC" role="img" aria-label="${esc(t('sc.preview'))}"></canvas><small class="muted" id="glassW"></small></div>`+
  row(t('sc.layout'),sel('/api/media|layout',lays.map(l=>[l.id,l.name]),me.layout,'data-str'),lays.length<CAT.layouts.length?esc(t('sc.onlyLayouts',panel.name,lays.map(l=>l.name.split(' · ')[0].toLowerCase()).join(', '))):'')+
  '<div id="lp">'+lpHTML(me)+'</div>'+
  row(t('k.set.splashMode'),seg('/api/settings|splashMode',regOpts('splashMode'),se.splashMode))+
  row(t('sc.textSrc'),seg('/api/settings|mediaSource',srcs,srcs.some(s=>s[0]===se.mediaSource)?se.mediaSource:srcs[0][0]),'<span id="srcNow"></span>',
   ams?t('sc.srcAuto'):t('sc.srcNoBle')),'cGlass','full')+
 /* екрани з редактора (docs/screen-profile.md): файл на плату, профіль на скло */
 card(t('sc.scr'),row('','',esc(t('sc.scrH')))+
  `<div class="fr"><input type="file" id="scrF" accept=".json,application/json" class="in" style="flex:1" aria-label="${esc(t('sc.scrFile'))}"><button class="btn" type="button" id="scrDl">${t('sc.scrDl')}</button></div>`+
  '<div id="scrRes"></div><div id="scrList"></div>','cScr','custom')+
 card(t('sc.car'),
  row(t('sc.carWhat'),seg('/api/settings|carPreset',regOpts('carPreset'),se.carPreset),'',t('sc.carWhatH'))+
  `<div class="row muted" id="carHint"${se.carPreset==='trip'?'':' hidden'}>${esc(t('sc.carHint'))}</div>`+[1,2,3].map(i=>row(t('sc.row',i),sel('/api/settings|carSig'+i,regOpts('carSig'+i),se['carSig'+i],'data-str'))).join(''))+
 (hasPane?card(t('sc.pane'),
  row(t('sc.state'),'<span id="paneSt" class="chip off">…</span>')+
  `<div class="row muted" id="paneHid"${paneSeen(me.layout)?' hidden':''}>${esc(t('sc.paneHidden'))}</div>`+
  `<div class="pad">${seg('/api/media|pane',[['auto',t('k.scene.auto')],...CAT.scenes.map(s=>[s.id,s.name])],pv,'wrap')}</div>`+
  row(t('sc.animSpeed'),num('/api/media|paneSpeed',(me.pane||{}).speed,'min="1" max="6"'))+
  row(t('sc.cycle'),num('/api/media|paneCycleS',(me.pane||{}).cycleS,'min="5" max="600"'))+
  /* біля картинки (і в «Дані авто + картинка»): рядок B3 52 і текст на самій картинці, AffaDisplay 2.0 */
  setById(se,'boxPicOnly',t('sc.boxPicOnlyH'))+setById(se,'paneLine',t('sc.paneLineH'))+setById(se,'paneValue')+
  `<details class="sub" id="drawD"><summary>${t('sc.draw')}</summary><div class="drawbox">
   <canvas class="ed" id="ed" width="48" height="48" aria-label="${esc(t('sc.editor'))}"></canvas>
   <div class="seg" id="edTool" data-v="pen"><button type="button" data-val="pen" class="on">${t('sc.pen')}</button><button type="button" data-val="erase">${t('sc.erase')}</button></div>
   <div class="fr" style="padding:0;border:0"><button class="btn sm" type="button" id="edClr">${t('sc.clear')}</button><button class="btn sm" type="button" id="edInv">${t('sc.invert')}</button><button class="btn sm" type="button" id="edGrab">${t('sc.grab')}</button></div>
   <button class="btn pri" type="button" id="edGo">${t('sc.showOnPanel')}</button></div></details>`):'')+
 card(t('sc.clock'),
  row(t('sc.autoTime'),sw('/api/media|autoTime',me.autoTime),'',t('sc.autoTimeH',ams?t('sc.autoTimeCts'):''))+
  row(t('sc.clockNow'),'<span id="clkSrc" class="chip off">…</span>')+
  row(t('sc.setManual'),`<button class="btn" id="clkNow" type="button">${t('sc.likeThis')}</button>`))+
 (ams&&has('ancs')?card(t('sc.ntf'),row(t('sc.ntfShow'),sw('/api/settings|ancsPopup',se.ancsPopup))+'<div id="ntf"></div>'):'')+
 card(t('sc.panelType'),
  row(t('sc.type'),sel('rb:/api/settings|displayType',CAT.panels.map(p=>[p.id,p.name+panelHint(p.id)]),se.displayType,'data-str'+rbA('rb:',se.displayType,t('sc.typeLbl'))))+
  /* роль на шині (display/PanelRole.h); код магнітоли є лише в ролі «доповнення» — інакше його нема в se */
  row(t('sc.role'),sel('rb:/api/settings|panelRole',regOpts('panelRole'),se.panelRole,'data-str'+rbA('rb:',se.panelRole,t('sc.roleLbl'))),'',t('sc.roleH'))+
  setById(se,'menuRowEdit')+
  setById(se,'radioCode'));
 $$('.card',m).forEach(c=>saver(c,genericSave));
 $('[data-k="/api/settings|carPreset"]').addEventListener('change',e=>$('#carHint').hidden=e.currentTarget.dataset.v!=='trip');
 mk('layout').addEventListener('change',e=>{const h=$('#paneHid');if(h)h.hidden=paneSeen(e.target.value);const cur={...this.me,layout:e.target.value};$('#lp').innerHTML=lpHTML(cur);this.me=cur;this.fill(cur)});
 $('#clkNow').onclick=e=>{const hm=clockStr().replace(':','');run(e.target,()=>API.post('/api/display/clock?time='+hm),t('sc.timeSet',clockStr()))};
 if(hasPane)this.editor(me);
 this.scrBind().catch(e=>sv(svOf($('#scrList')),'bad',errT(e)));
 this.me=me;this.fill(me);if(ams&&has('ancs'))this.ntf();
},editor(me){const ed=$('#ed'),x=ed.getContext('2d');let px=me.pane&&me.pane.scene==='custom'?hex2px(me.pane.bits):new Uint8Array(2304),down=false;
 const draw=()=>{const cs=getComputedStyle(document.documentElement);x.fillStyle=cs.getPropertyValue('--glass');x.fillRect(0,0,48,48);x.fillStyle=cs.getPropertyValue('--glassT');for(let i=0;i<2304;i++)if(px[i])x.fillRect(i%48,Math.floor(i/48),1,1)};
 const at=e=>{const r=ed.getBoundingClientRect(),cx=Math.floor((e.clientX-r.left)/r.width*48),cy=Math.floor((e.clientY-r.top)/r.height*48);if(cx<0||cy<0||cx>47||cy>47)return;px[cy*48+cx]=$('#edTool').dataset.v==='pen'?1:0;draw()};
 ed.addEventListener('pointerdown',e=>{down=true;ed.setPointerCapture(e.pointerId);at(e)});ed.addEventListener('pointermove',e=>{if(down)at(e)});ed.addEventListener('pointerup',()=>down=false);
 $('#edClr').onclick=()=>{px.fill(0);draw()};$('#edInv').onclick=()=>{px=px.map(b=>b^1);draw()};
 $('#edGrab').onclick=async()=>{const r=await API.get('/api/media');if(r.pane&&r.pane.bits)px=hex2px(r.pane.bits);draw()};
 /* bits= зберігає малюнок і вмикає сцену custom; tick() одразу показує її вибраною */
 $('#edGo').onclick=e=>run(e.target,async()=>{const r=await API.post('/api/media',{bits:px2hex(px)});await this.tick();return r});draw()},
/* екрани з редактора: POST /api/screens тілом файлу (перевіряє прошивка, її слова — списком),
   ?active=<id> на скло, active= порожнє — екрани прошивки; ?file=1 — збережений файл */
scrBind(){
 const res=$('#scrRes');
 $('#scrDl').onclick=e=>run(e.target,()=>download('/api/screens?file=1','screens.json'));
 $('#scrF').onchange=async e=>{const f=e.target.files[0],s=svOf(e.target);res.innerHTML='';if(!f)return;sv(s,'busy');
  try{const r=await API.post('/api/screens',await f.text());sv(s,'ok',t('sc.scrSaved',r.count))}
  catch(x){const b=x.body,er=b&&Array.isArray(b.errors)?b.errors:null;sv(s,'bad',er?t('sc.scrBad'):scrErr(x));
   if(er)res.innerHTML=`<ul class="pad" style="margin:0;padding-left:32px">${er.map(l=>`<li class="mono">${esc(l)}</li>`).join('')}${b.count>er.length?`<li class="muted">${esc(t('sc.scrMore',b.count-er.length))}</li>`:''}</ul>`}
  e.target.value='';this.scr().catch(()=>{})};
 $('#scrList').onclick=e=>{const b=e.target.closest('[data-scr]');if(!b)return;const s=svOf(b);b.disabled=true;sv(s,'busy');
  API.post('/api/screens?active='+encodeURIComponent(b.dataset.scr)).then(()=>sv(s,'ok',t('sc.scrShown')),x=>{b.disabled=false;sv(s,'bad',scrErr(x))}).then(()=>this.scr()).catch(()=>{})};
 return this.scr()},
async scr(){const s=await API.get('/api/screens'),el=$('#scrList');if(!el)return;
 const it=(id,name,sub)=>row(esc(name),id===s.active?chipH('ok',t('sc.scrOn')):`<button class="btn sm" type="button" data-scr="${esc(id)}">${t('sc.scrPick')}</button>`,sub);
 const ps=s.profiles||[];$('#scrDl').disabled=!s.bytes;
 el.innerHTML=!s.ready?`<div class="row muted">${esc(t('sc.scrNoFs'))}</div>`:
  it('',t('sc.scrOff'),'')+ps.map(p=>it(p.id,p.name||p.id,esc(p.id+' · '+p.mode))).join('')+
  (ps.length?'':`<div class="row muted">${esc(s.bytes?t('sc.scrEmpty'):t('sc.scrNone'))}</div>`)+
  (s.bytes?row(t('sc.scrStored'),'',esc(fmtB(s.bytes))):'')},
fill(me){glassDraw(me);const ps=$('#paneSt'),pn=me.pane;
 if(ps&&pn){if(pn.hiddenBy)setChip(ps,'off',t('sc.hidden',nameOf(CAT.layouts,pn.hiddenBy)));else setChip(ps,pn.on===false?'off':'ok',(pn.auto?t('k.scene.auto')+' · ':'')+nameOf(CAT.scenes,pn.scene))}
 const sn=$('#srcNow'),src=enumOf('mediaSrc',me.sourceActive);if(sn)sn.textContent=t('sc.now',src?src.name:me.sourceActive||DASH);
 /* clockSrc/clockAt: хто востаннє виставив час панелі і на скільки */
 const cs=$('#clkSrc');if(cs)setChip(cs,me.clockSrc?'ok':!me.autoTime?'off':'warn',me.clockSrc?clkSrcT(me.clockSrc)+' · '+me.clockAt:!me.autoTime?t('sc.autoOff'):t('sc.waitTime'));
 /* усі поля екрана з ключем /api/media|… — без окремого списку полів */
 const f=mediaFlat(me);$$('[data-k^="/api/media|"]').forEach(el=>put(el,f[el.dataset.k.split('|')[1]]))},
async ntf(){const nt=await API.get('/api/notifications');const el=$('#ntf');if(el)el.innerHTML=(nt.items||[]).map(n=>`<div class="nt"><b>${esc(n.app)}</b> · ${esc(n.title)}<small>${esc(n.message)}</small></div>`).join('')||`<div class="nt muted">${esc(t('sc.ntfNone'))}</div>`},
/* поки розкладку не збережено (dirty), тримаємо свою: інакше блок параметрів перемалюється з-під поля, яке редагують */
async tick(){if(!has('display'))return;let me=await API.get('/api/media');const lc=mk('layout');if(this.me&&lc&&lc.dataset.dirty)me={...me,layout:this.me.layout};
 if(this.me&&this.me.layout!==me.layout&&$('#lp')){$('#lp').innerHTML=lpHTML(me)}this.me=me;this.fill(me);this.n=(this.n||0)+1;if(this.n%5===0&&onScreen($('#cScr')))this.scr().catch(()=>{});if(this.ams&&has('ancs')&&this.n%5===0)this.ntf()}};
