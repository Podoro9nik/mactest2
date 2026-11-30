import { animate, createTimeline, stagger, createSpring } from './vendor/anime.esm.min.js';
import { LANGUAGES, KEYS, translate, errorKey } from './i18n.js';

const $ = id => document.getElementById(id);
const demo = new URLSearchParams(location.search).get('demo') === '1';
const android = Boolean(window.ChiikawizatorAndroid?.postMessage);
const native = android || Boolean(window.__TAURI__?.core?.invoke);
document.documentElement.classList.toggle('android',android);
let messageId=0;
const pendingMessages=new Map();
const nativeListeners=new Map();
if(android)window.ChiikawizatorAndroid.onmessage=event=>{
  let value;try{value=JSON.parse(event.data);}catch{return;}
  if(value.event){for(const callback of nativeListeners.get(value.event)||[])callback({payload:value.payload});return;}
  const pending=pendingMessages.get(value.id);if(!pending)return;
  pendingMessages.delete(value.id);clearTimeout(pending.timer);
  if(value.error)pending.reject(value.error);else pending.resolve(value.result);
};
function androidInvoke(command,args){return new Promise((resolve,reject)=>{
  const id=String(++messageId);const timer=setTimeout(()=>{pendingMessages.delete(id);reject(command==='generate'?'submit_uncertain':'timeout');},command==='pick_images'?30*60*1000:15*60*1000);
  pendingMessages.set(id,{resolve,reject,timer,generation:['generate','resume_job','restore_job'].includes(command)});
  window.ChiikawizatorAndroid.postMessage(JSON.stringify({id,command,args}));
});}
async function listenNative(event,callback){
  if(android){const callbacks=nativeListeners.get(event)||new Set();callbacks.add(callback);nativeListeners.set(event,callbacks);return()=>callbacks.delete(callback);}
  return window.__TAURI__?.event?.listen(event,callback);
}
const storage = {get(key){try{return localStorage.getItem(key);}catch{return null;}},set(key,value){try{localStorage.setItem(key,value);}catch{}}};
let language = LANGUAGES.includes(storage.get('language')) ? storage.get('language') : 'ru';
let mode='text', character='own', photos=[], reference=null, activeJob=null, jobs=[], generationBusy=false, quoteValue=null, quoteLoading=false, quoteRevision=0, quoteTimer, balanceValue=null, accountBusy=false, currentView='create', imageRevision=0, info=null, loadingAnimation=null, toastTimer, resultError=null, loadedImageId=null;
let motionEnabled=storage.get('motion')!=='off';
const reduced=matchMedia('(prefers-reduced-motion: reduce)');
const t=(key,values)=>translate(language,key,values);
const validPrice=value=>typeof value==='number'&&Number.isFinite(value)&&value>=0;
const validImage=value=>typeof value==='string'&&/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/=\r\n]+$/.test(value);
const cash=value=>new Intl.NumberFormat(language,{style:'currency',currency:'RUB',minimumFractionDigits:2,maximumFractionDigits:2}).format(value);
const motion=()=>motionEnabled&&!reduced.matches;
const animations=new Set();
function runAnimation(targets,params){if(!motion())return null;const a=animate(targets,params);animations.add(a);a.then?.(()=>animations.delete(a));return a;}
function reveal(targets){if(!motion())return;runAnimation(targets,{opacity:{from:0,to:1},translateY:{from:10,to:0},duration:460,delay:stagger(40),ease:'out(3)'});}
function stopMotion(){for(const a of animations)a.complete?.();animations.clear();loadingAnimation?.pause();loadingAnimation=null;}
function toast(key){clearTimeout(toastTimer);$('toast').textContent=t(key);$('toast').hidden=false;reveal($('toast'));toastTimer=setTimeout(()=>$('toast').hidden=true,3600);}
function showError(error,id='form-error'){const el=$(id);el.dataset.error=errorKey(error);el.textContent=t(el.dataset.error);el.hidden=false;}
function clearError(id='form-error'){const el=$(id);el.hidden=true;delete el.dataset.error;el.textContent='';}
function request(){return {mode,description:$('description').value,photos:photos.map(p=>p.path),customReference:reference?.path||null,character,background:$('background').value,emotion:$('emotion').value,strength:Number($('strength').value),fullCreature:document.querySelector('[name=photoStyle]:checked').value==='creature',aspectRatio:$('aspectRatio').value,resolution:$('resolution').value,maxCost:quoteValue};}
async function invoke(command,args={}) {
  if(demo)return demoInvoke(command,args);
  if(!native)throw 'native_required';
  if(android)return androidInvoke(command,args);
  return window.__TAURI__.core.invoke(command,args);
}
let demoPhoto=0;
async function demoInvoke(command,args){
  if(command==='app_info')return {version:'5.0.0',outputDir:'Demo / Drawings',hasConfiguredKey:false,offline:true};
  if(command==='account')return {balance:250,currency:'RUB'};
  if(command==='quote')return {credits:7.5,currency:'RUB'};
  if(command==='list_jobs')return [];
  if(command==='pick_images')return [{path:'demo-photo-'+(++demoPhoto)+'.png',thumbnail:'assets/characters/'+(demoPhoto%2?'hachiware':'chiikawa')+'.png'}];
  if(command==='window_action'||command==='ui_ready')return null;
  throw 'native_required';
}
function updatePrice(){
  $('quote-value').textContent=quoteLoading?t('calculating'):validPrice(quoteValue)?cash(quoteValue):t('quoteUnavailable');
  const validInput=mode==='photo'?photos.length>0:$('description').value.trim().length>0;
  $('generate').disabled=demo||generationBusy||quoteLoading||!validPrice(quoteValue)||!validInput;
  $('generate').setAttribute('aria-busy',String(generationBusy));
  $('generate').querySelector('span').textContent=t(generationBusy?'generating':'generate');
}
function scheduleQuote(){
  clearTimeout(quoteTimer);const revision=++quoteRevision;quoteValue=null;quoteLoading=false;updatePrice();
  if(generationBusy||(!demo&&!native)||mode==='photo'&&!photos.length)return;
  quoteLoading=true;updatePrice();
  quoteTimer=setTimeout(async()=>{
    try{
      const value=await invoke('quote',{request:request()});
      if(revision!==quoteRevision)return;
      if(!validPrice(value.credits)||value.currency!=='RUB')throw 'unknown_price';
      quoteValue=value.credits;
    }catch(error){if(revision!==quoteRevision)return;quoteValue=null;showError(error);}
    finally{if(revision===quoteRevision){quoteLoading=false;updatePrice();}}
  },300);
}
async function refreshBalance(){
  if(accountBusy)return;accountBusy=true;$('refresh-balance').disabled=true;$('check-account').disabled=true;
  const spin=runAnimation($('#refresh-balance svg')||$('refresh-balance').querySelector('svg'),{rotate:360,duration:850,loop:true,ease:'linear'});
  try{const result=await invoke('account');if(!validPrice(result.balance)||result.currency!=='RUB')throw 'network';balanceValue=result.balance;$('balance-value').textContent=cash(balanceValue);clearError('connection-message');}
  catch(error){balanceValue=null;$('balance-value').textContent='—';showError(error,'connection-message');}
  finally{accountBusy=false;$('refresh-balance').disabled=false;$('check-account').disabled=false;spin?.pause();animations.delete(spin);$('refresh-balance').querySelector('svg').style.transform='';}
}
function setLanguage(value,persist=true){
  language=LANGUAGES.includes(value)?value:'ru';if(persist)storage.set('language',language);
  document.documentElement.lang=language;document.title=t('appName');$('language').value=language;$('settings-language').value=language;
  document.querySelectorAll('[data-t]').forEach(el=>el.textContent=t(el.dataset.t));
  document.querySelectorAll('[data-label]').forEach(el=>{el.setAttribute('aria-label',t(el.dataset.label));el.title=t(el.dataset.label);});
  document.querySelectorAll('[data-placeholder]').forEach(el=>el.placeholder=t(el.dataset.placeholder));
  document.querySelectorAll('[data-error]').forEach(el=>el.textContent=t(el.dataset.error));
  $('page-label').textContent=t(currentView);$('result-image').alt=t('resultAlt');$('empty-friends').alt=t('trioAlt');$('photo-style-help').textContent=t(document.querySelector('[name=photoStyle]:checked').value==='creature'?'creatureHelp':'classicHelp');
  $('key-status').textContent=t(info?.hasConfiguredKey?'configured':'unconfigured');
  $('balance-value').textContent=validPrice(balanceValue)?cash(balanceValue):'—';
  renderIdeas();renderCharacters();renderPhotos();renderReference();renderHistory();renderJob(false);updatePrice();
}
function setView(view){
  currentView=['create','history','settings'].includes(view)?view:'create';
  document.querySelectorAll('.view').forEach(el=>el.hidden=el.id!=='view-'+currentView);
  document.querySelectorAll('[data-view]').forEach(el=>{if(el.dataset.view===currentView)el.setAttribute('aria-current','page');else el.removeAttribute('aria-current');});
  $('page-label').textContent=t(currentView);$('main').scrollTop=0;history.replaceState(null,'','#'+currentView);
  reveal(document.querySelectorAll('#view-'+currentView+' > .page-heading, #view-'+currentView+' > .settings-card, #view-'+currentView+' .history-card'));
  if(currentView==='history')refreshHistory();
}
function setMode(value){
  if(generationBusy)return;mode=value==='photo'?'photo':'text';$('photo-inputs').hidden=mode!=='photo';
  document.querySelectorAll('[data-mode]').forEach(el=>{const selected=el.dataset.mode===mode;el.setAttribute('aria-selected',String(selected));el.tabIndex=selected?0:-1;});
  $('mode-panel').setAttribute('aria-labelledby','mode-'+mode);clearError();scheduleQuote();if(mode==='photo')reveal($('photo-inputs'));
}
function renderIdeas(){
  $('idea-buttons').replaceChildren();
  for(let i=1;i<=3;i++){const button=document.createElement('button');button.type='button';button.textContent=t('idea'+i);button.addEventListener('click',()=>{if(generationBusy)return;$('description').value=t('ideaPrompt'+i);$('description-count').textContent=$('description').value.length+' / 1200';clearError();scheduleQuote();$('description').focus();runAnimation($('description'),{backgroundColor:['#fff0d4','#fffcf8'],duration:650,ease:'out(3)'});});$('idea-buttons').append(button);}
}
const characterIds=['own','trio','chiikawa','hachiware','usagi','momonga','rakko','kurimanju','shisa','furuhonya'];
const characterImage=id=>'assets/characters/'+(id==='trio'?'trio-fullbody':id)+(['momonga','rakko','kurimanju','shisa','furuhonya'].includes(id)?'.webp':'.png');
function renderCharacters(){
  $('character-grid').replaceChildren();
  for(const id of characterIds){const button=document.createElement('button');button.type='button';button.className='character-choice';button.dataset.character=id;button.setAttribute('aria-pressed',String(character===id));button.setAttribute('aria-label',t(id));
    if(id==='own'){const own=document.createElement('span');own.className='own-character';own.textContent='✧';button.append(own);}else{const img=document.createElement('img');img.src=characterImage(id);img.alt='';button.append(img);}
    const name=document.createElement('span');name.textContent=t(id);button.append(name);
    if(character===id){const mark=document.createElement('i');mark.className='selected-mark';mark.textContent='✓';mark.setAttribute('aria-hidden','true');button.append(mark);}
    button.addEventListener('click',()=>{if(generationBusy)return;character=id;renderCharacters();scheduleQuote();const selected=$('character-grid').querySelector('[aria-pressed=true]');selected.focus();runAnimation(selected,{scale:[.93,1],duration:400,ease:createSpring({stiffness:260,damping:18})});});$('character-grid').append(button);}
}
function basename(path){return String(path).split(/[\\/]/).pop();}
function renderPhotos(){
  $('photo-thumbnails').replaceChildren();
  photos.forEach((photo,index)=>{const wrap=document.createElement('div');wrap.className='photo-thumb';const img=document.createElement('img');img.src=photo.thumbnail;img.alt=t('photoNumber',{n:index+1});const button=document.createElement('button');button.type='button';button.textContent='×';button.setAttribute('aria-label',t('removePhoto',{n:index+1}));button.addEventListener('click',()=>{if(generationBusy)return;photos.splice(index,1);renderPhotos();scheduleQuote();$('add-photos').focus();});wrap.append(img,button);$('photo-thumbnails').append(wrap);});$('add-photos').disabled=generationBusy||photos.length>=8;
}
async function pickPhotos(isReference=false){
  if(generationBusy)return;
  try{const picked=await invoke('pick_images',{multiple:!isReference});if(!Array.isArray(picked))throw 'image_invalid';if(!picked.length)return;
    if(picked.some(p=>typeof p.path!=='string'||!(validImage(p.thumbnail)||(demo&&p.thumbnail.startsWith('assets/')))))throw 'image_invalid';
    clearError();
    if(isReference){reference=picked[0];renderReference();reveal($('reference-preview'));}else{const unique=picked.filter(p=>!photos.some(old=>old.path===p.path));const available=8-photos.length;photos.push(...unique.slice(0,available));renderPhotos();reveal($('photo-thumbnails').children);if(unique.length>available)showError('too_many_photos');}
    scheduleQuote();
  }catch(error){showError(error);}
}
function renderReference(){$('reference-preview').hidden=!reference;if(reference){$('reference-image').src=reference.thumbnail;$('reference-name').textContent=basename(reference.path);}}
function jobStage(job){return ['preparing','uploading','generating','downloading','completed','failed'].includes(job?.stage)?job.stage:'generating';}
function busy(value){generationBusy=value;$('creation-fields').disabled=value;$('restore-form').querySelector('button').disabled=value;$('refresh-job').disabled=value;$('create-form').setAttribute('aria-busy',String(value));updatePrice();if(!value){loadingAnimation?.pause();animations.delete(loadingAnimation);loadingAnimation=null;}}
function progress(job){
  if(!job||typeof job.id!=='string')return;activeJob=job;renderJob(false);const index=jobs.findIndex(x=>x.id===job.id);if(index>=0)jobs[index]=job;else jobs.unshift(job);if(currentView==='history')renderHistory();
}
async function renderJob(load=true){
  const stage=activeJob?jobStage(activeJob):null;const complete=stage==='completed'&&Boolean(activeJob?.imagePath);
  const showImage=complete&&loadedImageId===activeJob?.id; const loading=(generationBusy&&!complete&&!activeJob?.error)||(complete&&load&&!showImage);
  $('result-state').textContent=t(stage||'ready');$('result-empty').hidden=loading||showImage;$('result-loading').hidden=!loading;$('result-image').hidden=!showImage;
  $('result-actions').hidden=!activeJob;$('export').disabled=!complete;$('refresh-job').disabled=generationBusy;$('job-id').textContent=activeJob?.remoteId||activeJob?.id||'';
  if(activeJob?.error||resultError)showError(activeJob?.error||resultError,'result-message');else clearError('result-message');
  $('result-stage').classList.toggle('has-image',showImage);
  if(loading){$('loading-stage').textContent=t(stage||'preparing');$('progress-fill').style.width=({preparing:12,uploading:28,generating:62,downloading:92}[stage]||12)+'%';
    if(!loadingAnimation&&motion())loadingAnimation=runAnimation(document.querySelectorAll('.orbit-star'),{translateY:[-6,6],rotate:[-12,12],duration:1100,delay:stagger(200),alternate:true,loop:true,ease:'inOut(2)'});
  }
  if(complete&&load){
    const revision=++imageRevision;const id=activeJob.id;
    try{const data=await invoke('image_data',{jobId:id});if(revision!==imageRevision||activeJob?.id!==id)return;if(!validImage(data))throw 'download_failed';$('result-image').src=data;loadedImageId=id;renderJob(false);reveal($('result-image'));}
    catch(error){if(revision!==imageRevision)return;resultError=error;$('result-loading').hidden=true;$('result-image').hidden=true;$('result-empty').hidden=false;showError(error,'result-message');}
  }
}
async function generate(event){
  event.preventDefault();if(generationBusy||demo)return;
  if(mode==='photo'&&!photos.length){showError('photos_required');return;}
  if(mode==='text'&&!$('description').value.trim()){showError('description_required');$('description').focus();return;}
  if(!validPrice(quoteValue)||quoteLoading){showError('unknown_price');return;}
  const input=request();resultError=null;clearError();clearError('result-message');activeJob=null;loadedImageId=null;++imageRevision;$('result-image').removeAttribute('src');busy(true);renderJob(false);reveal($('result-loading'));
  if(android)document.querySelector('.result-pane').scrollIntoView({behavior:motion()?'smooth':'auto',block:'start'});
  try{activeJob=await invoke('generate',{request:input});await renderJob(true);}
  catch(error){resultError=error;showError(error,'result-message');if(!activeJob)showError(error);await refreshHistory();}
  finally{busy(false);renderJob(false);await refreshBalance();await refreshHistory();scheduleQuote();}
}
async function resume(jobId){
  if(generationBusy||demo)return;resultError=null;clearError('result-message');busy(true);renderJob(false);
  try{activeJob=await invoke('resume_job',{jobId});await renderJob(true);}catch(error){resultError=error;showError(error,'result-message');}
  finally{busy(false);renderJob(false);refreshHistory();refreshBalance();}
}
let historyRevision=0;
async function refreshHistory(){
  const revision=++historyRevision;$('refresh-history').disabled=true;
  try{const result=await invoke('list_jobs');if(revision!==historyRevision)return;jobs=Array.isArray(result)?result:[];$('history-status').textContent='';renderHistory();}
  catch(error){if(revision===historyRevision){$('history-status').dataset.error=errorKey(error);$('history-status').textContent=t(errorKey(error));}}
  finally{if(revision===historyRevision)$('refresh-history').disabled=false;}
}
function renderHistory(){
  $('history-list').replaceChildren();
  if(!jobs.length){const empty=document.createElement('div');empty.className='empty-history';const image=document.createElement('img');image.src=characterImage('hachiware');image.alt='';const text=document.createElement('p');text.textContent=t('historyEmpty');empty.append(image,text);$('history-list').append(empty);return;}
  for(const job of jobs){const card=document.createElement('button');card.type='button';card.className='history-card';const placeholder=document.createElement('div');placeholder.className='history-placeholder';placeholder.textContent='✦';card.append(placeholder);const caption=document.createElement('div');caption.className='history-caption';const text=document.createElement('p');text.textContent=job.description||t('untitled');const date=document.createElement('time');date.dateTime=job.createdAt||'';const d=new Date(job.createdAt);date.textContent=Number.isNaN(d.valueOf())?'':new Intl.DateTimeFormat(language,{dateStyle:'medium'}).format(d);const status=document.createElement('span');status.textContent=t(jobStage(job));caption.append(text,date,status);card.append(caption);card.addEventListener('click',()=>{if(generationBusy){toast('error_generation_in_progress');return;}resultError=null;activeJob=job;setView('create');renderJob(true);});$('history-list').append(card);
    if(job.stage==='completed'&&job.imagePath)invoke('image_data',{jobId:job.id}).then(data=>{if(!card.isConnected||!validImage(data))return;const image=document.createElement('img');image.src=data;image.alt='';placeholder.replaceWith(image);}).catch(()=>{});
  }
}
function attachInteractions(){
  document.querySelectorAll('[data-view]').forEach(button=>button.addEventListener('click',()=>setView(button.dataset.view)));
  document.querySelectorAll('[data-mode]').forEach(button=>button.addEventListener('click',()=>setMode(button.dataset.mode)));
  document.querySelector('.mode-tabs').addEventListener('keydown',event=>{if(['ArrowLeft','ArrowRight','Home','End'].includes(event.key)){event.preventDefault();const next=event.key==='Home'?'text':event.key==='End'?'photo':mode==='text'?'photo':'text';setMode(next);$('mode-'+next).focus();}});
  $('language').addEventListener('change',event=>setLanguage(event.target.value));$('settings-language').addEventListener('change',event=>setLanguage(event.target.value));
  $('description').addEventListener('input',()=>{$('description-count').textContent=$('description').value.length+' / 1200';clearError();scheduleQuote();});
  for(const id of ['background','emotion','aspectRatio','resolution'])$(id).addEventListener('change',()=>{clearError();scheduleQuote();});
  $('strength').addEventListener('input',()=>{$('strength-value').textContent=$('strength').value+'%';scheduleQuote();});
  document.querySelectorAll('[name=photoStyle]').forEach(el=>el.addEventListener('change',()=>{$('photo-style-help').textContent=t(el.value==='creature'?'creatureHelp':'classicHelp');scheduleQuote();}));
  $('add-photos').addEventListener('click',()=>pickPhotos());$('add-reference').addEventListener('click',()=>pickPhotos(true));$('remove-reference').addEventListener('click',()=>{if(generationBusy)return;reference=null;renderReference();scheduleQuote();$('add-reference').focus();});
  $('create-form').addEventListener('submit',generate);$('refresh-job').addEventListener('click',()=>activeJob&&resume(activeJob.id));
  $('refresh-balance').addEventListener('click',refreshBalance);$('check-account').addEventListener('click',async()=>{await refreshBalance();scheduleQuote();});$('refresh-history').addEventListener('click',refreshHistory);
  $('export').addEventListener('click',async()=>{if(!activeJob)return;$('export').disabled=true;try{if(await invoke('save_image',{jobId:activeJob.id}))toast('saved');}catch(error){resultError=error;showError(error,'result-message');}finally{$('export').disabled=false;}});
  $('restore-form').addEventListener('submit',async event=>{event.preventDefault();if(generationBusy||demo)return;busy(true);$('restore-status').textContent=t('preparing');try{activeJob=await invoke('restore_job',{jobId:$('restore-id').value.trim()});$('restore-status').textContent='';setView('create');await renderJob(true);}catch(error){$('restore-status').textContent=t(errorKey(error));}finally{busy(false);renderJob(false);refreshHistory();refreshBalance();}});
  document.querySelectorAll('[data-window]').forEach(button=>button.addEventListener('click',async()=>{try{const state=await invoke('window_action',{action:button.dataset.window});if(typeof state?.maximized==='boolean')document.querySelector('.window-shell').classList.toggle('maximized',state.maximized);}catch{toast('error_native_required');}}));
  $('motion-enabled').checked=motionEnabled;$('motion-enabled').addEventListener('change',()=>{motionEnabled=$('motion-enabled').checked;storage.set('motion',motionEnabled?'on':'off');if(!motion())stopMotion();else reveal(document.querySelectorAll('.settings-row'));});reduced.addEventListener('change',()=>{if(!motion())stopMotion();});
  document.querySelectorAll('details').forEach(el=>el.addEventListener('toggle',()=>{if(el.open)reveal(el.querySelector('.advanced-content')||el.querySelector('form'));}));
  const hovered=new WeakMap();
  document.addEventListener('pointerover',event=>{const target=event.target.closest('button');if(!target||target.disabled||event.pointerType==='touch'||!motion()||target.contains(event.relatedTarget))return;hovered.get(target)?.pause();hovered.set(target,runAnimation(target,{translateY:-1.5,duration:220,ease:'out(3)'}));});
  document.addEventListener('pointerout',event=>{const target=event.target.closest('button');if(!target||target.contains(event.relatedTarget))return;hovered.get(target)?.pause();if(motion())hovered.set(target,runAnimation(target,{translateY:0,scale:1,duration:320,ease:createSpring({stiffness:300,damping:22})}));else target.style.transform='';});
  document.addEventListener('pointerdown',event=>{const target=event.target.closest('button');if(!target||target.disabled||!motion()||event.button!==0)return;hovered.get(target)?.pause();hovered.set(target,runAnimation(target,{scale:.97,duration:100,ease:'out(2)'}));});
  document.addEventListener('pointerup',event=>{const target=event.target.closest('button');if(!target||!motion())return;hovered.get(target)?.pause();hovered.set(target,runAnimation(target,{scale:1,duration:280,ease:createSpring({stiffness:300,damping:18})}));});
  let middle=null;
  $('main').addEventListener('pointerdown',event=>{if(event.button!==1)return;event.preventDefault();middle={pointer:event.pointerId,y:event.clientY,top:$('main').scrollTop};$('main').setPointerCapture(event.pointerId);$('main').classList.add('middle-scrolling');});
  $('main').addEventListener('pointermove',event=>{if(middle&&event.pointerId===middle.pointer)$('main').scrollTop=middle.top+middle.y-event.clientY;});
  const stopMiddle=()=>{middle=null;$('main').classList.remove('middle-scrolling');};$('main').addEventListener('pointerup',stopMiddle);$('main').addEventListener('pointercancel',stopMiddle);$('main').addEventListener('lostpointercapture',stopMiddle);window.addEventListener('blur',stopMiddle);$('main').addEventListener('auxclick',event=>{if(event.button===1)event.preventDefault();});
}
async function start(){
  $('demo-banner').hidden=!demo;setLanguage(language,false);attachInteractions();
  if(native&&!demo){await listenNative('job-progress',event=>progress(event.payload));await listenNative('window-state',event=>document.querySelector('.window-shell').classList.toggle('maximized',Boolean(event.payload?.maximized)));await listenNative('job-finished',event=>{if([...pendingMessages.values()].some(p=>p.generation))return;if(event.payload?.job)progress(event.payload.job);busy(false);renderJob(true);refreshHistory();refreshBalance();});}
  try{info=await invoke('app_info');$('app-version').textContent=info.version;$('footer-version').textContent='Chiikawizator '+info.version;$('output-directory').textContent=info.outputDir;$('key-status').textContent=t(info.hasConfiguredKey?'configured':'unconfigured');if(info.activeJob){progress(info.activeJob);busy(Boolean(info.busy));if(!info.busy)renderJob(true);}}catch(error){showError(error,'connection-message');}
  if(info?.offline&&LANGUAGES.includes(info.testLanguage))setLanguage(info.testLanguage,false);
  setView(location.hash.slice(1)||'create');scheduleQuote();refreshBalance();refreshHistory();
  await document.fonts.ready;
  if(motion()){const entrance=createTimeline({defaults:{duration:480,ease:'out(3)'}});entrance.add('.main-nav button',{opacity:{from:0,to:1},translateX:{from:-8,to:0},delay:stagger(70)},0).add('.page-heading',{opacity:{from:0,to:1},translateY:{from:8,to:0}},80).add('.creation-card, .result-pane',{opacity:{from:0,to:1},translateY:{from:14,to:0},delay:stagger(100)},160);animations.add(entrance);entrance.then?.(()=>animations.delete(entrance));}
  const report={ready:true,language,anime:true,version:info?.version,characters:characterIds.length,skills:false,customTitlebar:!android,platform:android?'android':'desktop',reducedMotion:!motion(),demo};
  window.__CHIIKAWIZATOR_READY__=report;
  await invoke('ui_ready',{report}).catch(()=>{});
}
start().catch(error=>{showError(error,'connection-message');window.__CHIIKAWIZATOR_READY__={ready:false,error:'startup_failed'};});
