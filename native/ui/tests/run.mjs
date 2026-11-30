import {chromium} from '@playwright/test';
import {createServer} from 'node:http';
import {readFile,mkdir,writeFile} from 'node:fs/promises';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';
const root=path.resolve(fileURLToPath(new URL('..',import.meta.url)));
export async function runUI({outputDir=path.join(root,'tests','artifacts')}={}){
 await mkdir(outputDir,{recursive:true});
 const icon='data:image/png;base64,'+(await readFile(path.join(root,'assets','icon.png'))).toString('base64');
 const mime={'.html':'text/html','.js':'text/javascript','.css':'text/css','.png':'image/png','.webp':'image/webp','.ttf':'font/ttf'};
 const server=createServer(async(req,res)=>{try{const url=new URL(req.url,'http://local');const file=path.resolve(root,'.'+decodeURIComponent(url.pathname==='/'?'/index.html':url.pathname));if(!file.startsWith(root+path.sep))throw new Error('path');const bytes=await readFile(file);res.writeHead(200,{'content-type':mime[path.extname(file)]||'application/octet-stream'});res.end(bytes);}catch{res.writeHead(404);res.end();}});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const url='http://127.0.0.1:'+server.address().port;
 const browser=await chromium.launch({headless:true,channel:'chrome'});const results=[];let page;
 const check=async(name,fn)=>{await fn();results.push({name,passed:true});};
 async function open(options={}){
  if(page)await page.close();
  page=await browser.newPage({viewport:options.viewport||(options.android?{width:393,height:851}:{width:1280,height:900}),isMobile:!!options.android,hasTouch:!!options.android,reducedMotion:options.reduced?'reduce':'no-preference'});
  const errors=[];page.on('pageerror',e=>errors.push(e.message));
  await page.addInitScript(({icon,options})=>{
   localStorage.setItem('language',options.lang||'ru');if(options.noMotion)localStorage.setItem('motion','off');
   window.__calls=[];window.__events={};window.__quoteCount=0;window.__picked=0;window.__fail=false;window.__jobs=[];
   window.__TAURI__={event:{listen:async(name,cb)=>{window.__events[name]=cb;return()=>{};}},core:{invoke:async(cmd,args={})=>{
    window.__calls.push({cmd,args});
    if(cmd==='app_info')return{version:'5.0.0',outputDir:'C:/Drawings',hasConfiguredKey:true,offline:false};
    if(cmd==='account'){if(window.__fail)throw 'network';return {balance:54.62,currency:'RUB'};}
    if(cmd==='quote'){window.__quoteCount++;const description=args.request.description;if(description==='slow'){await new Promise(r=>setTimeout(r,1000));return{credits:99,currency:'RUB'};}if(description==='fast')return{credits:3,currency:'RUB'};if(window.__fail)throw 'network';return{credits:4.5,currency:'RUB'};}
    if(cmd==='pick_images'){const n=args.multiple?2:1;return Array.from({length:n},()=>({path:'C:/photos/'+(++window.__picked)+'.png',thumbnail:icon}));}
    if(cmd==='list_jobs')return window.__jobs;
    if(cmd==='image_data')return icon;
    if(cmd==='save_image')return true;
    if(cmd==='window_action')return {maximized:args.action==='toggleMaximize'};
    if(cmd==='ui_ready')return null;
    if(cmd==='generate'){
     if(window.__fail)throw 'submit_uncertain';
     let job={id:'r_test',description:args.request.description,createdAt:'2026-11-30T12:00:00Z',stage:'generating',remoteId:'task_test',cost:4.5,imagePath:null,error:null};window.__events['job-progress']?.({payload:job});
     await new Promise(r=>setTimeout(r,150));job={...job,stage:'completed',imagePath:'C:/Drawings/test.png'};window.__jobs=[job];return job;
    }
    if(cmd==='resume_job'||cmd==='restore_job')return window.__jobs[0];
    throw new Error('Unexpected command '+cmd);
   }}};
   if(options.android){const tauri=window.__TAURI__;window.ChiikawizatorAndroid={onmessage:null,postMessage(raw){const {id,command,args}=JSON.parse(raw);tauri.core.invoke(command,args).then(result=>this.onmessage?.({data:JSON.stringify({id,result})}),error=>this.onmessage?.({data:JSON.stringify({id,error:String(error)})}));}};delete window.__TAURI__;}
  },{icon,options});
  await page.goto(url+(options.demo?'?demo=1':''));await page.waitForFunction(()=>window.__CHIIKAWIZATOR_READY__?.ready===true);await page.waitForTimeout(750);assert.deepEqual(errors,[]);return errors;
 }
 try{
  for(const lang of ['ru','en','ja'])await check('Locale '+lang+' boots, fonts, commands, no removed UI',async()=>{
   await open({lang});assert.equal(await page.locator('html').getAttribute('lang'),lang);assert.equal(await page.locator('[data-character]').count(),10);
   assert.equal(await page.locator('body').innerText().then(t=>/Elyum|Codex|Subscription|Навыки|Skills/.test(t)),false);
   const missing=await page.evaluate(()=>[...document.querySelectorAll('[data-t]')].filter(el=>el.textContent===el.dataset.t).map(el=>el.dataset.t));assert.deepEqual(missing,[]);
   assert.ok((await page.locator('#balance-value').textContent()).match(/54/));assert.ok((await page.locator('#quote-value').textContent()).match(/4/));
   await page.screenshot({path:path.join(outputDir,'create-'+lang+'.png')});
  });
  await check('Text, photos, classic/full preserve description and references',async()=>{
   await open();await page.locator('#description').fill('My original scene');await page.locator('[data-character=rakko]').click();
   await page.locator('#mode-photo').click();await page.locator('#add-photos').click();assert.equal(await page.locator('.photo-thumb').count(),2);
   await page.locator('[name=photoStyle][value=creature]').check();await page.locator('details.advanced').click();await page.locator('#add-reference').click();
   await page.locator('#mode-text').click();assert.equal(await page.locator('#description').inputValue(),'My original scene');await page.locator('#mode-photo').click();
   assert.equal(await page.locator('.photo-thumb').count(),2);assert.equal(await page.locator('[name=photoStyle][value=creature]').isChecked(),true);
   assert.equal(await page.locator('[data-character=rakko]').getAttribute('aria-pressed'),'true');assert.equal(await page.locator('#reference-preview').isVisible(),true);
   await page.screenshot({path:path.join(outputDir,'photos-ru.png')});
  });
  await check('Slow stale quote cannot replace newer estimate',async()=>{
   await open();await page.locator('#description').fill('slow');await page.waitForTimeout(400);await page.locator('#description').fill('fast');await page.waitForTimeout(1300);
   assert.ok((await page.locator('#quote-value').textContent()).includes('3'));assert.ok(!(await page.locator('#quote-value').textContent()).includes('99'));
  });
  await check('Generation command has sources, request settings; result and gallery show image',async()=>{
   await open();await page.locator('#description').fill('Shared scene');await page.locator('#mode-photo').click();await page.locator('#add-photos').click();await page.locator('[name=photoStyle][value=creature]').check();
   await page.waitForFunction(()=>!document.querySelector('#generate').disabled);await page.locator('#generate').click();await page.waitForFunction(()=>document.querySelector('#result-image').getAttribute('src')?.startsWith('data:'));
   assert.equal(await page.locator('#result-image').isVisible(),true);assert.equal(await page.locator('#export').isEnabled(),true);
   const calls=await page.evaluate(()=>window.__calls.filter(c=>c.cmd==='generate'));assert.equal(calls.length,1);assert.equal(calls[0].args.request.photos.length,2);assert.equal(calls[0].args.request.fullCreature,true);assert.equal(calls[0].args.request.maxCost,4.5);assert.equal('skill' in calls[0].args.request,false);
   await page.locator('[data-view=history]').click();await page.waitForFunction(()=>document.querySelector('.history-card img'));assert.equal(await page.locator('.history-card').count(),1);await page.locator('.history-card').click();assert.equal(await page.locator('#result-image').isVisible(),true);
  });
  await check('Ambiguous submission shown, no automatic paid retry',async()=>{
   await open();await page.locator('#description').fill('Test');await page.waitForFunction(()=>!document.querySelector('#generate').disabled);await page.evaluate(()=>window.__fail=true);await page.locator('#generate').click();
   await page.waitForTimeout(1000);assert.equal(await page.locator('#result-message').isVisible(),true);assert.ok((await page.locator('#result-message').textContent()).includes('отправке'));
   assert.equal(await page.evaluate(()=>window.__calls.filter(c=>c.cmd==='generate').length),1);await page.evaluate(()=>window.__fail=false);await page.locator('#refresh-balance').click();assert.ok((await page.locator('#balance-value').textContent()).includes('54'));
  });
  await check('Window buttons and titlebar avoid duplicate drag handlers',async()=>{
   await open();for(const action of ['minimize','toggleMaximize','close'])await page.locator('[data-window='+action+']').click();
   const actions=await page.evaluate(()=>window.__calls.filter(c=>c.cmd==='window_action').map(c=>c.args.action));assert.deepEqual(actions,['minimize','toggleMaximize','close']);
   assert.equal(await page.locator('.titlebar').getAttribute('data-tauri-drag-region'),'');
  });
  await check('Visible scrolling, middle drag, keyboard mode selection',async()=>{
   await open();await page.locator('#mode-text').focus();await page.keyboard.press('ArrowRight');assert.equal(await page.locator('#mode-photo').getAttribute('aria-selected'),'true');
   await page.locator('details.advanced').click();await page.locator('#main').evaluate(el=>el.scrollTop=0);
   const b=await page.locator('#main').boundingBox();await page.mouse.move(b.x+b.width-20,b.y+500);await page.mouse.down({button:'middle'});await page.mouse.move(b.x+b.width-20,b.y+250);await page.mouse.up({button:'middle'});
   assert.ok(await page.locator('#main').evaluate(el=>el.scrollTop>0));assert.equal(await page.locator('#main').evaluate(el=>getComputedStyle(el).overflowY),'auto');assert.equal(await page.locator('.middle-scrolling').count(),0);
  });
  await check('Reduced motion and explicit demo do not produce network generation',async()=>{
   await open({reduced:true,demo:true});assert.equal(await page.evaluate(()=>window.__CHIIKAWIZATOR_READY__.reducedMotion),true);assert.equal(await page.locator('#demo-banner').isVisible(),true);
   await page.locator('#description').fill('Demo');await page.waitForTimeout(450);assert.equal(await page.locator('#generate').isDisabled(),true);
   assert.equal(await page.evaluate(()=>window.__calls.filter(c=>['generate','account','quote'].includes(c.cmd)).length),0);
  });
  await check('Browser without native bridge fails visibly without fabricated balance',async()=>{
   if(page)await page.close();page=await browser.newPage();await page.goto(url);await page.waitForTimeout(700);assert.equal(await page.locator('#demo-banner').isVisible(),false);assert.equal(await page.locator('#generate').isDisabled(),true);assert.equal((await page.locator('#balance-value').textContent()).trim(),'—');assert.equal(await page.locator('#connection-message').isVisible(),true);
  });
  await check('Android bridge, touch layout, photos and results preserve desktop contract',async()=>{
   await open({android:true,lang:'en'});assert.equal(await page.evaluate(()=>window.__CHIIKAWIZATOR_READY__.platform),'android');assert.equal(await page.locator('.titlebar').isVisible(),false);
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
   await page.locator('#mode-photo').click();await page.locator('#add-photos').click();assert.equal(await page.locator('.photo-thumb').count(),2);
   await page.locator('[name=photoStyle][value=creature]').check();await page.locator('#description').fill('Together at a picnic');await page.waitForFunction(()=>!document.querySelector('#generate').disabled);
   await page.locator('#generate').click();await page.waitForFunction(()=>document.querySelector('#result-image').getAttribute('src')?.startsWith('data:'));assert.equal(await page.locator('#result-image').isVisible(),true);
   const calls=await page.evaluate(()=>window.__calls.filter(c=>c.cmd==='generate'));assert.equal(calls.length,1);assert.equal(calls[0].args.request.photos.length,2);assert.equal(calls[0].args.request.fullCreature,true);
   await page.screenshot({path:path.join(outputDir,'android-result.png')});
   for(const lang of ['ru','ja']){await page.locator('#language').selectOption(lang);assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);await page.locator('[data-view=settings]').click();await page.screenshot({path:path.join(outputDir,'android-settings-'+lang+'.png')});}
  });
  await check('Desktop compact windows keep chrome, form, result and scrolling reachable',async()=>{
   for(const viewport of [{width:940,height:640},{width:940,height:680},{width:1024,height:720}])for(const lang of ['ru','en','ja']){
    await open({viewport,lang,noMotion:true});
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
    assert.equal(await page.locator('#main').evaluate(el=>el.scrollWidth<=el.clientWidth),true);
    for(const action of ['minimize','toggleMaximize','close']){
     const button=page.locator('[data-window='+action+']');const box=await button.boundingBox();
     assert.ok(box&&box.x>=0&&box.y>=0&&box.x+box.width<=viewport.width&&box.y+box.height<=viewport.height);
     await button.click();
    }
    assert.deepEqual(await page.evaluate(()=>window.__calls.filter(c=>c.cmd==='window_action').map(c=>c.args.action)),['minimize','toggleMaximize','close']);
    await page.locator('#mode-photo').click();await page.locator('#add-photos').click();await page.locator('details.advanced').click();await page.locator('#add-reference').click();
    await page.locator('#description').fill('Small window scene');await page.waitForFunction(()=>!document.querySelector('#generate').disabled);
    await page.locator('#generate').scrollIntoViewIfNeeded();assert.ok(await page.locator('#main').evaluate(el=>el.scrollTop>0));
    const generate=await page.locator('#generate').boundingBox();assert.ok(generate&&generate.y>=46&&generate.y+generate.height<=viewport.height-30);
    await page.locator('#generate').click();await page.waitForFunction(()=>!document.querySelector('#result-image').hidden);
    await page.locator('#export').scrollIntoViewIfNeeded();assert.equal(await page.locator('#export').isEnabled(),true);await page.locator('#export').click();
    const exportButton=await page.locator('#export').boundingBox();assert.ok(exportButton&&exportButton.y>=46&&exportButton.y+exportButton.height<=viewport.height-30);
    for(const selector of ['.creation-card','.result-card']){const box=await page.locator(selector).boundingBox();assert.ok(box&&box.x>=0&&box.x+box.width<=viewport.width);}
    assert.equal(await page.locator('#main').evaluate(el=>el.scrollWidth<=el.clientWidth),true);
    await page.locator('#main').evaluate(el=>el.scrollTop=0);
    await page.screenshot({path:path.join(outputDir,`desktop-${viewport.width}x${viewport.height}-${lang}.png`)});
   }
  });
  const report={ok:true,checks:results.length,results};await writeFile(path.join(outputDir,'report.json'),JSON.stringify(report,null,2));return report;
 }catch(error){await page?.screenshot({path:path.join(outputDir,'failure.png')}).catch(()=>{});await writeFile(path.join(outputDir,'report.json'),JSON.stringify({ok:false,results,error:String(error)},null,2));throw error;}
 finally{await browser.close();await new Promise(resolve=>server.close(resolve));}
}
if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)){runUI().then(r=>console.log(JSON.stringify(r))).catch(e=>{console.error(e);process.exitCode=1;});}
