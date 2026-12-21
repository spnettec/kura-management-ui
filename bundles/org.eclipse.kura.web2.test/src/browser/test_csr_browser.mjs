import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {createInterface} from 'node:readline';
import {readFile,mkdtemp,chmod,writeFile} from 'node:fs/promises';
import {join} from 'node:path';

const [work,java,playwrightPackage]=process.argv.slice(2);
const {chromium,expect}=createRequire(playwrightPackage)('@playwright/test');
const state=await mkdtemp(join(work,'state/run-'));await chmod(state,0o700);
const cp=(await readFile(join(work,'server-classpath.txt'),'utf8')).trim();
const server=spawn(java,['-cp',cp,'org.eclipse.kura.web.server.remote.CsrUiFixtureServer',join(work,'web'),state,join(work,'tls.p12')],{stdio:['ignore','pipe','pipe']});
const errors=[],cases=[];let diagnostic='',browser,base;
server.stderr.on('data',value=>{diagnostic=(diagnostic+value.toString()).slice(-3000);});
const lines=createInterface({input:server.stdout});
const ready=new Promise((resolve,reject)=>{
  const timer=setTimeout(()=>reject(new Error(`fixture timeout: ${diagnostic}`)),15000);
  lines.on('line',line=>{if(line.startsWith('FIXTURE_READY ')){clearTimeout(timer);resolve(line.slice(14));}});
  server.once('exit',code=>{clearTimeout(timer);reject(new Error(`fixture exit ${code}: ${diagnostic}`));});
});
ready.catch(()=>{});
const prefix='yofc.kura.remote-csr.reference.v1:';
const metrics=page=>page.evaluate(()=>fetch('/fixture/state').then(response=>response.json()));
const mode=(page,value)=>page.evaluate(value=>fetch('/fixture/mode',{method:'POST',body:value}).then(response=>{if(!response.ok)throw new Error('fixture mode');}),value);
const references=page=>page.evaluate(prefix=>Object.keys(localStorage).filter(key=>key.startsWith(prefix)).map(key=>({key,value:localStorage.getItem(key)})),prefix);
async function open(locale='en',initialize){
  const context=await browser.newContext({ignoreHTTPSErrors:true});
  if(initialize)await context.addInitScript(initialize);
  const page=await context.newPage();page.setDefaultTimeout(10000);page.on('pageerror',error=>errors.push(error.message));
  await page.goto(base+'/?locale='+locale);await expect(page.locator('form')).toHaveCount(1);
  return {context,page};
}
const generate=page=>page.getByRole('button',{name:'Generate key and CSR',exact:true});
const read=page=>page.getByRole('button',{name:'Refresh saved requests',exact:true});
const fresh=page=>page.getByRole('button',{name:'Start a new key request',exact:true});
async function submit(page,gateway='fixture-gateway'){
  await page.getByLabel('Gateway identifier',{exact:true}).fill(gateway);await generate(page).click();
}
async function unknown(page){await expect(page.getByRole('status')).toContainText('result is unknown');await expect(generate(page)).toBeDisabled();await expect(fresh(page)).toBeDisabled();}
try{
  base=await ready;browser=await chromium.launch({headless:true,channel:process.env.KURA_BROWSER_CHANNEL||undefined});
  {
    const {context,page}=await open();
    await page.getByLabel('Gateway identifier',{exact:true}).fill('invalid/gateway');await generate(page).click();
    assert.equal((await metrics(page)).attempts,0);assert.deepEqual(await references(page),[]);
    assert.equal(await page.getByLabel('Gateway identifier',{exact:true}).evaluate(input=>input.validity.patternMismatch),true);
    cases.push('native validation prevents dispatch before any reference');await context.close();
  }
  {
    const {context,page}=await open();let beforeDispatch=false;
    await page.route('**/csrfixture/remoteManagement',async route=>{
      const body=route.request().postData()||'';
      if(body.includes('prepareIdentityInContext')){
        const saved=await references(page);assert.equal(saved.length,1);const fields=saved[0].value.split('\n');
        assert.equal(fields[4],'UNKNOWN');assert.ok(body.includes(fields[1])&&body.includes(fields[2]));beforeDispatch=true;
      }
      await route.continue();
    });
    await submit(page);await expect(page.getByRole('status')).toContainText('CSR has been verified');
    assert.ok(beforeDispatch);assert.equal((await metrics(page)).attempts,1);assert.equal((await metrics(page)).requests,1);
    const saved=await references(page);assert.equal(saved.length,1);assert.ok(saved[0].value.endsWith('OBSERVED\n'));
    assert.ok(!/PRIVATE|CERTIFICATE|TOKEN|password/.test(saved[0].value));
    await expect(page.getByLabel('Original request ID',{exact:true})).toHaveAttribute('readonly','');
    cases.push('reference persisted and verified before one original CSR RPC');await context.close();
  }
  {
    const {context,page}=await open();await mode(page,'lose');await submit(page,'lost-reply');await unknown(page);
    const saved=await references(page),id=await page.getByLabel('Original request ID',{exact:true}).inputValue();
    const before=await metrics(page);assert.equal(before.requests,1);assert.match(id,/^[0-9a-f-]{36}$/);
    await page.reload();await unknown(page);await expect(page.getByLabel('Original request ID',{exact:true})).toHaveValue(id);
    assert.deepEqual(await references(page),saved);assert.equal((await metrics(page)).attempts,1);
    await read(page).click();await expect(page.getByRole('status')).toContainText('CSR has been verified');
    const after=await metrics(page);assert.equal(after.attempts,1);assert.equal(after.lists,1);assert.equal(after.keySha256,before.keySha256);
    await expect(fresh(page)).toBeEnabled();await context.close();cases.push('lost reply and reload recover only by scoped read, without regeneration');
  }
  {
    const {context,page}=await open();await mode(page,'lose');await submit(page,'wrong-runtime');await unknown(page);
    const saved=await references(page);await mode(page,'swap');const before=await metrics(page);
    await read(page).click();await expect(page.getByRole('status')).toContainText('differs from the original request');
    assert.equal((await metrics(page)).lists,before.lists);assert.equal((await metrics(page)).attempts,1);
    assert.deepEqual(await references(page),saved);await expect(fresh(page)).toBeDisabled();
    cases.push('another runtime is checked without sending the old request context to its request store');await context.close();
  }
  {
    const {context,page}=await open();await mode(page,'before');await submit(page,'before-dispatch');await unknown(page);
    const saved=await references(page);await page.reload();await unknown(page);await read(page).click();await unknown(page);
    const state=await metrics(page);assert.equal(state.attempts,1);assert.equal(state.requests,0);assert.equal(state.lists,0);
    assert.deepEqual(await references(page),saved);cases.push('absent server context retains UNKNOWN and never authorizes replacement');await context.close();
  }
  {
    const {context,page}=await open();await mode(page,'lose');
    const other=await context.newPage();other.on('pageerror',error=>errors.push(error.message));await other.goto(base+'/?locale=en');await expect(other.locator('form')).toHaveCount(1);
    await page.getByLabel('Gateway identifier',{exact:true}).fill('race-a');await other.getByLabel('Gateway identifier',{exact:true}).fill('race-b');
    await Promise.all([generate(page).click(),generate(other).click()]);
    await expect.poll(async()=>(await metrics(page)).attempts).toBe(1);
    assert.equal((await references(page)).length,1);assert.equal((await metrics(page)).requests,1);
    await expect(generate(page)).toBeDisabled();await expect(generate(other)).toBeDisabled();
    cases.push('two tabs reserve one original request with Web Locks');await context.close();
  }
  {
    const {context,page}=await open('en',()=>{Object.defineProperty(navigator,'locks',{value:undefined,configurable:true});});
    await submit(page,'missing-locks');await expect(page.getByRole('status')).toContainText('cannot be safely saved');
    assert.equal((await metrics(page)).attempts,0);assert.deepEqual(await references(page),[]);
    cases.push('missing locking capability refuses a new write');await context.close();
  }
  {
    const {context,page}=await open('en',()=>{const original=Storage.prototype.setItem;Storage.prototype.setItem=function(key,value){if(key.startsWith('yofc.kura.remote-csr.reference.v1:'))throw new DOMException('fixture quota','QuotaExceededError');return original.call(this,key,value);};});
    await submit(page,'unavailable-storage');await expect(page.getByRole('status')).toContainText('cannot be safely saved');
    assert.equal((await metrics(page)).attempts,0);cases.push('storage failure prevents CSR dispatch');await context.close();
  }
  {
    const {context,page}=await open('en',()=>{localStorage.setItem('yofc.kura.remote-csr.reference.v1:'+location.origin+'/csrfixture/','retained malformed reference');});
    await expect(page.getByRole('status')).toContainText('cannot be safely saved');await expect(generate(page)).toBeDisabled();await expect(fresh(page)).toBeDisabled();
    assert.equal((await metrics(page)).attempts,0);assert.equal((await references(page))[0].value,'retained malformed reference');
    cases.push('malformed original metadata is retained and blocks replacement');await context.close();
  }
  {
    const {context,page}=await open();let release,held;
    const gate=new Promise(resolve=>{release=resolve;});
    await page.route('**/csrfixture/remoteManagement',async route=>{
      if((route.request().postData()||'').includes('prepareIdentityInContext')){
        const response=await route.fetch();held=true;await gate;await route.fulfill({response});
      }else await route.continue();
    });
    await submit(page,'late-reply');
    await expect(read(page)).toBeEnabled({timeout:20000});
    await expect(page.getByRole('status')).toContainText('result is unknown',{timeout:20000});
    assert.ok(held);await expect(fresh(page)).toBeDisabled();const before=await metrics(page);
    await read(page).click();await expect(page.getByRole('status')).toContainText('CSR has been verified');
    await fresh(page).click();await expect(page.getByLabel('Original request ID',{exact:true})).toHaveValue('');
    const late=page.waitForResponse(response=>(response.request().postData()||'').includes('prepareIdentityInContext'));late.catch(()=>{});
    release();await late;await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
    await expect(page.getByLabel('Original request ID',{exact:true})).toHaveValue('');
    assert.deepEqual(await references(page),[]);assert.equal((await metrics(page)).attempts,1);assert.equal((await metrics(page)).keySha256,before.keySha256);
    cases.push('timeout retains original; readonly observation permits explicit acknowledgment; late callback is ignored');await context.close();
  }
  {
    const {context,page}=await open('zh_CN');await page.setViewportSize({width:390,height:900});
    await page.getByLabel('网关标识',{exact:true}).fill('中文/invalid');await page.getByRole('button',{name:'生成密钥与证书申请',exact:true}).click();
    assert.equal((await metrics(page)).attempts,0);
    await page.getByLabel('网关标识',{exact:true}).fill('bilingual-fixture');await page.getByRole('button',{name:'生成密钥与证书申请',exact:true}).click();
    await expect(page.getByRole('status')).toContainText('已在原网关核验原 CSR');
    await expect(page.getByLabel('原请求 ID',{exact:true})).not.toHaveValue('');
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'narrow view must not overflow horizontally on a SHA256 fingerprint');
    await page.screenshot({path:join(work,'csr-zh-mobile.png'),fullPage:true});
    cases.push('Chinese labels, native identifier validation and mobile rendering');await context.close();
  }
  assert.deepEqual(errors,[]);
  await writeFile(join(work,'browser-summary.json'),JSON.stringify({cases,source:'production widget and RPC; synthetic authenticated session and isolated CSR data',stateRetained:state,pageErrors:errors},null,2)+'\n');
  console.log(JSON.stringify({passed:cases.length,cases,stateRetained:state,pageErrors:errors},null,2));
}catch(error){
  await writeFile(join(work,'browser-failure.json'),JSON.stringify({error:String(error),stack:error.stack,cases,diagnostic,stateRetained:state,pageErrors:errors},null,2)+'\n');throw error;
}finally{if(browser)await browser.close();server.kill('SIGTERM');}
