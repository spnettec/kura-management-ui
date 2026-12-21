/* SPDX-License-Identifier: EPL-2.0 */
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {createInterface} from 'node:readline';
import {readFile,mkdtemp,rm,chmod} from 'node:fs/promises';
import {join} from 'node:path';
const [work,java,playwrightPackage]=process.argv.slice(2);
const {chromium,expect}=createRequire(playwrightPackage)('@playwright/test');
const run=await mkdtemp(join(work,'state/run-'));await chmod(run,0o700);
const cp=(await readFile(join(work,'server-classpath.txt'),'utf8')).trim();
const server=spawn(java,['-cp',cp,'org.eclipse.kura.management.local.internal.key.AdmissionUiFixtureServer',join(work,'web'),run,join(work,'tls.p12')],{stdio:['ignore','pipe','pipe']});
let browser,base,diagnostic='';const errors=[],cases=[];
server.stderr.on('data',bytes=>{diagnostic=(diagnostic+bytes.toString()).slice(-2000);});
const lines=createInterface({input:server.stdout});
const ready=new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>reject(new Error('fixture readiness timeout: '+diagnostic)),15000);
    lines.on('line',line=>{if(line.startsWith('FIXTURE_READY ')){clearTimeout(timer);resolve(line.slice(14));}});
    server.once('exit',code=>{clearTimeout(timer);reject(new Error('fixture exited '+code+': '+diagnostic));});
});
async function open(kind='LEGACY',locale='en',options={}) {
    const context=await browser.newContext({ignoreHTTPSErrors:true,...options}),page=await context.newPage();page.setDefaultTimeout(10000);
    page.on('pageerror',error=>errors.push(error.message));await page.goto(`${base}/?locale=${locale}&kind=${kind}`);
    await expect(page.getByRole('combobox')).toBeEnabled();return {page,context};
}
const closeName='Confirm not admitted and close',keepName='Keep reservation';
const closeButton=page=>page.getByRole('button',{name:closeName,exact:true});
const check=page=>page.getByRole('button',{name:'Check original reservations',exact:true});
const metrics=page=>page.evaluate(()=>fetch('/fixture/state').then(r=>r.json()));
const mode=(page,value)=>page.evaluate(value=>fetch('/fixture/mode',{method:'POST',body:value}),value);
async function confirm(page) {
    await closeButton(page).click();const dialog=page.getByRole('dialog');await expect(dialog).toBeVisible();
    await expect(dialog.getByRole('button',{name:keepName,exact:true})).toBeFocused();return dialog;
}
try {
    base=await ready;browser=await chromium.launch({headless:true,channel:process.env.KURA_BROWSER_CHANNEL||undefined});
    {
        const {page,context}=await open();await expect(page.getByRole('heading',{name:'Original key reservations'})).toBeVisible();
        const original=await metrics(page);assert.equal(original.reservations,1);assert.equal(original.closes,0);assert.equal(original.keyWriters,0);
        await expect(page.getByLabel('Original reservation',{exact:true})).toBeEnabled();
        let dialog=await confirm(page);assert.equal(await dialog.getAttribute('role'),null);assert.equal(await dialog.getAttribute('aria-modal'),null);
        assert.equal(await dialog.evaluate(d=>getComputedStyle(d).overscrollBehavior),'contain');
        await page.keyboard.press('Escape');await expect(page.getByRole('dialog')).toHaveCount(0);await expect(closeButton(page)).toBeFocused();
        dialog=await confirm(page);await page.keyboard.press('Tab');await expect(dialog.getByRole('button',{name:closeName,exact:true})).toBeFocused();
        await page.keyboard.press('Shift+Tab');await page.keyboard.press('Enter');await expect(page.getByRole('dialog')).toHaveCount(0);
        assert.equal((await metrics(page)).closes,0);assert.equal((await metrics(page)).reservations,1);
        await context.close();cases.push('read-only metadata, native label/dialog, safe autofocus, Tab/Shift-Tab, Escape and Keep never close');
    }
    for(const kind of ['LEGACY','GENERATION','HANDOFF']) {
        const {page,context}=await open(kind);const original=await metrics(page);
        const dialog=await confirm(page);await dialog.getByRole('button',{name:closeName,exact:true}).click();
        await expect(page.getByRole('status')).toContainText('Confirmed not admitted.');await expect(check(page)).toBeFocused();
        await check(page).click();await expect(closeButton(page)).toBeDisabled();
        await expect(page.getByText('Not admitted. Keep the original ID and local records; review the original workflow before manually making a new request.',{exact:true})).toBeVisible();
        await page.reload();await expect(page.getByRole('combobox')).toBeEnabled();await expect(closeButton(page)).toBeDisabled();
        const after=await metrics(page);assert.equal(after.identity,original.identity);assert.equal(after.reservations,1);assert.equal(after.closes,1);assert.equal(after.keyWriters,0);
        await context.close();cases.push(kind+' original closes to durable NoDispatch, survives reload and never becomes a key writer');
    }
    for(const value of ['unknown','bad-proof']) {
        const {page,context}=await open();const original=await metrics(page);await mode(page,value);await check(page).click();
        await expect(closeButton(page)).toBeDisabled();await expect(check(page)).toBeEnabled();
        if(value!=='owning'){await expect(page.getByText('The outcome is unconfirmed. Keep the original ID; closing and resending are blocked.',{exact:true})).toBeVisible();}
        const after=await metrics(page);assert.equal(after.identity,original.identity);assert.equal(after.closes,0);assert.equal(after.keyWriters,0);assert.equal(after.reservations,1);
        await context.close();cases.push(value+' cannot enable metadata close or resend');
    }
    {
        const {page,context}=await open();await mode(page,'lose-close');let dialog=await confirm(page);
        await dialog.getByRole('button',{name:closeName,exact:true}).click();await expect(page.getByRole('status')).toContainText('could not be confirmed');
        await expect(closeButton(page)).toBeDisabled();assert.equal((await metrics(page)).closes,1);
        await mode(page,'healthy');await check(page).click();await expect(closeButton(page)).toBeEnabled();
        dialog=await confirm(page);await page.keyboard.press('Escape');await expect(page.getByRole('dialog')).toHaveCount(0);assert.equal((await metrics(page)).closes,1);
        dialog=await confirm(page);await dialog.getByRole('button',{name:closeName,exact:true}).click();await expect(page.getByRole('status')).toContainText('Confirmed not admitted.');
        const after=await metrics(page);assert.equal(after.closes,2);assert.equal(after.reservations,1);assert.equal(after.keyWriters,0);
        await context.close();cases.push('lost close reply needs original read and explicit idempotent metadata close; stale confirm plus Escape sends nothing');
    }
    {
        const {page,context}=await open('LEGACY','zh_CN',{viewport:{width:390,height:844}});
        await expect(page.getByRole('heading',{name:'原密钥操作预留'})).toBeVisible();
        await expect(page.getByLabel('原预留记录',{exact:true})).toBeEnabled();
        await page.getByRole('button',{name:'确认未受理并关闭',exact:true}).click();
        const dialog=page.getByRole('dialog');await expect(dialog.getByRole('button',{name:'保留预留',exact:true})).toBeFocused();
        await page.screenshot({path:join(work,'admission-zh-mobile.png')});
        assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1),false,JSON.stringify(await page.evaluate(()=>({width:innerWidth,scroll:document.documentElement.scrollWidth,overflow:[...document.querySelectorAll('*')].filter(e=>e.getBoundingClientRect().right>innerWidth+1).map(e=>({tag:e.tagName,cls:e.className,rect:e.getBoundingClientRect().toJSON()}))}))));
        await page.keyboard.press('Escape');assert.equal((await metrics(page)).closes,0);await context.close();cases.push('Chinese mobile layout and safe native confirmation');
    }
    for(const kind of ['LEGACY','GENERATION','HANDOFF']){
        const {page,context}=await open(kind);await mode(page,'owning');await check(page).click();await expect(closeButton(page)).toBeEnabled();
        const before=await metrics(page);assert.ok(Object.keys(before.privateIntent).length>0);let dialog=await confirm(page);
        await dialog.getByRole('button',{name:closeName,exact:true}).click();await expect(page.getByRole('status')).toContainText('Confirmed not admitted.');await expect(check(page)).toBeFocused();
        let after=await metrics(page);assert.deepEqual(after.privateIntent,before.privateIntent);assert.equal(after.retainedClosures,1);assert.equal(after.keyWriters,0);assert.equal(after.reservations,1);
        await page.reload();await expect(page.getByRole('combobox')).toBeEnabled();await expect(closeButton(page)).toBeDisabled();
        after=await metrics(page);assert.deepEqual(after.privateIntent,before.privateIntent);assert.equal(after.retainedClosures,1);await context.close();cases.push(kind+' complete retained private intent closes only with original Root non-admission and remains unchanged after reload');
    }
    assert.deepEqual(errors,[]);
    console.log(JSON.stringify({tests:cases.length,cases,productionWidget:true,actualGwtRpc:true,actualHttps:true,rootReplies:'synthetic',humanMainSessionAcceptance:false,nativeKeyWrites:0,oldClosedScenariosReplayed:false}));
} finally {
    if(browser)await browser.close();lines.close();
    if(server.exitCode===null){const exited=new Promise(resolve=>server.once('exit',resolve));server.kill('SIGTERM');await Promise.race([exited,new Promise(resolve=>setTimeout(resolve,5000))]);if(server.exitCode===null)server.kill('SIGKILL');}
    await rm(run,{recursive:true,force:true});
}
