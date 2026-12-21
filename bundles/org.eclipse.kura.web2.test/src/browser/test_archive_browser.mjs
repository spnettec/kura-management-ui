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
const server=spawn(java,['-cp',cp,'org.eclipse.kura.management.local.internal.key.ArchiveUiFixtureServer',join(work,'web'),run,join(work,'tls.p12')],{stdio:['ignore','pipe','pipe']});
let browser,base,diagnostic='';const errors=[],cases=[];
server.stderr.on('data',bytes=>{diagnostic=(diagnostic+bytes.toString()).slice(-4000);});
const lines=createInterface({input:server.stdout});
const ready=new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>reject(new Error('fixture readiness timeout: '+diagnostic)),15000);
    lines.on('line',line=>{if(line.startsWith('FIXTURE_READY ')){clearTimeout(timer);resolve(line.slice(14));}});
    server.once('exit',code=>{clearTimeout(timer);reject(new Error('fixture exited '+code+': '+diagnostic));});
});
const metrics=page=>page.evaluate(()=>fetch('/fixture/state').then(r=>r.json()));
const mode=(page,value)=>page.evaluate(value=>fetch('/fixture/mode',{method:'POST',body:value}),value);
const query=page=>page.getByRole('button',{name:'Preview / query original archive',exact:true});
const archive=page=>page.getByRole('button',{name:'Archive selected record',exact:true});
const continuation=page=>page.getByRole('button',{name:'Continue original metadata archive',exact:true});
const status=page=>page.getByRole('status');
async function open(kind='LEGACY',locale='en',options={}){
    const context=await browser.newContext({ignoreHTTPSErrors:true,...options}),page=await context.newPage();page.setDefaultTimeout(10000);
    page.on('pageerror',error=>errors.push(error.message));await page.goto(`${base}/?locale=${locale}&kind=${kind}`);
    const records=page.getByLabel(locale==='zh_CN'?'保留的历史记录':'Retained records',{exact:true});await expect(records).toBeEnabled();
    const original=await metrics(page);await records.selectOption(original.kind+':'+original.identity);
    return {page,context,original};
}
async function preview(page){await query(page).click();await expect(page.getByRole('progressbar')).toBeHidden();}
async function confirm(page,continuing=false){
    await (continuing?continuation(page):archive(page)).click();const dialog=page.getByRole('dialog');await expect(dialog).toBeVisible();
    await expect(dialog.getByRole('button',{name:'Cancel',exact:true})).toBeFocused();return dialog;
}
async function apply(page,continuing=false){
    const dialog=await confirm(page,continuing),response=page.waitForResponse(r=>r.url().endsWith('/gatewayKey')&&r.request().postData().includes('archiveRecord'));
    await dialog.getByRole('button',{name:continuing?'Confirm original metadata continuation':'Confirm archive',exact:true}).click();await response;
    await expect(page.getByRole('progressbar')).toBeHidden();
}
function preserved(value){assert.equal(value.keyWriters,0);assert.equal(value.originalsPreserved,true);}
try{
    base=await ready;browser=await chromium.launch({headless:true,channel:process.env.KURA_BROWSER_CHANNEL||undefined});
    {
        const {page,context}=await open();await expect(page.getByRole('heading',{name:'Key history archives'})).toBeVisible();
        await expect(archive(page)).toBeDisabled();await preview(page);const before=await metrics(page);preserved(before);assert.equal(before.firstWrites,0);
        let dialog=await confirm(page);assert.equal(await dialog.getAttribute('role'),null);assert.equal(await dialog.getAttribute('aria-modal'),null);
        assert.equal(await dialog.evaluate(d=>getComputedStyle(d).overscrollBehavior),'contain');
        await page.keyboard.press('Escape');await expect(page.getByRole('dialog')).toHaveCount(0);await expect(archive(page)).toBeFocused();
        dialog=await confirm(page);await page.keyboard.press('Tab');await expect(dialog.getByRole('button',{name:'Confirm archive',exact:true})).toBeFocused();
        await page.keyboard.press('Shift+Tab');await page.keyboard.press('Enter');await expect(page.getByRole('dialog')).toHaveCount(0);
        const after=await metrics(page);preserved(after);assert.equal(after.firstWrites,0);assert.equal(after.archiveRequests,0);
        await context.close();cases.push('read-only selection and preview; native dialog, labels, safe autofocus, Tab, Shift+Tab, Escape and Cancel');
    }
    for(const kind of ['LEGACY','GENERATION','HANDOFF','ADMISSION','NOT_DISPATCHED','NOT_DISPATCHED_BOUND']){
        const {page,context,original}=await open(kind);await preview(page);await expect(archive(page)).toBeEnabled();
        if(kind==='NOT_DISPATCHED')assert.equal((await metrics(page)).namespaceBound,false);
        await apply(page);await expect(status(page)).toContainText('Archive proof is confirmed.');await expect(archive(page)).toBeFocused();
        await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeDisabled();let after=await metrics(page);preserved(after);
        assert.equal(after.firstWrites,1);assert.equal(after.archiveRequests,1);assert.equal(after.continuations,0);assert.ok(after.archiveId);const archiveId=after.archiveId;
        await expect(page.getByText('Original archive ID: '+archiveId,{exact:false})).toBeVisible();
        await page.reload();await expect(page.getByLabel('Retained records',{exact:true})).toBeEnabled();
        await page.getByLabel('Retained records',{exact:true}).selectOption(original.kind+':'+original.identity);await preview(page);await expect(status(page)).toContainText('Archive proof is confirmed.');
        after=await metrics(page);preserved(after);assert.equal(after.archiveId,archiveId);assert.equal(after.firstWrites,1);assert.equal(after.archiveRequests,1);
        await context.close();cases.push(kind+' real GWT RPC archives once, keeps original bytes/IDs and survives reload');
    }
    for(const kind of ['LEGACY','NOT_DISPATCHED']){
        const {page,context}=await open(kind);await preview(page);await mode(page,'before');await apply(page);
        await expect(status(page)).toContainText('outcome is unconfirmed');const pending=await metrics(page);preserved(pending);assert.ok(pending.archiveId);assert.equal(pending.firstWrites,1);
        await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeDisabled();await mode(page,'healthy');await preview(page);
        await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeDisabled();await archive(page).evaluate(button=>button.click());await continuation(page).evaluate(button=>button.click());
        await archive(page).focus();await page.keyboard.press('Enter');await continuation(page).focus();await page.keyboard.press('Space');
        await expect(page.getByRole('dialog')).toHaveCount(0);const after=await metrics(page);preserved(after);assert.equal(after.archiveId,pending.archiveId);assert.equal(after.firstWrites,1);assert.equal(after.archiveRequests,1);
        await context.close();cases.push(kind+' missing Root original is query-only; aria-disabled handlers cannot resend or continue');
    }
    {
        const {page,context}=await open();await preview(page);await mode(page,'after-intent');await apply(page);await expect(status(page)).toContainText('may explicitly continue');
        const pending=await metrics(page);assert.equal(pending.firstWrites,1);assert.equal(pending.continuations,0);await mode(page,'healthy');await preview(page);
        await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeEnabled();assert.equal((await metrics(page)).continuations,0);
        const dialog=await confirm(page,true);await expect(dialog).toContainText(pending.archiveId);await page.keyboard.press('Escape');assert.equal((await metrics(page)).continuations,0);
        await apply(page,true);await expect(status(page)).toContainText('Archive proof is confirmed.');const after=await metrics(page);preserved(after);
        assert.equal(after.archiveId,pending.archiveId);assert.equal(after.firstWrites,1);assert.equal(after.continuations,1);assert.equal(after.archiveRequests,2);
        await context.close();cases.push('only explicit original metadata continuation finishes a retained Root intent under the same archive ID');
    }
    {
        const {page,context}=await open();await preview(page);await mode(page,'lose-http');await apply(page);await expect(status(page)).toContainText('outcome is unconfirmed');
        const before=await metrics(page);assert.equal(before.firstWrites,1);await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeDisabled();
        await preview(page);await expect(status(page)).toContainText('Archive proof is confirmed.');const after=await metrics(page);preserved(after);
        assert.equal(after.archiveId,before.archiveId);assert.equal(after.archiveRequests,1);assert.equal(after.firstWrites,1);
        await context.close();cases.push('lost HTTP reply clears write permission; only original query recovers the already recorded proof');
    }
    {
        const {page,context}=await open();await preview(page);await mode(page,'before');await apply(page);const before=await metrics(page);await mode(page,'offline');await preview(page);
        await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeDisabled();await expect(query(page)).toBeEnabled();
        await expect(page.getByText('Original archive ID: '+before.archiveId,{exact:false})).toBeVisible();preserved(await metrics(page));
        await context.close();cases.push('offline Root retains the saved original archive ID and permits only query');
    }
    {
        const {page,context}=await open();await preview(page);await mode(page,'stale');await apply(page);await expect(status(page)).toContainText('proof changed');
        assert.equal((await metrics(page)).firstWrites,0);await expect(archive(page)).toBeDisabled();await preview(page);await expect(archive(page)).toBeDisabled();
        await mode(page,'healthy');await preview(page);await expect(archive(page)).toBeEnabled();
        await confirm(page);await page.keyboard.press('Escape');await expect(page.getByRole('dialog')).toHaveCount(0);const after=await metrics(page);preserved(after);
        assert.equal(after.firstWrites,0);assert.equal(after.archiveRequests,1);await context.close();cases.push('changed proof requires a new preview; stale native dialog return value plus Escape never confirms');
    }
    for(const value of ['foreign-owner','deny-admin']){
        const {page,context}=await open();await mode(page,value);await preview(page);await expect(status(page)).toContainText('could not be confirmed');
        await expect(archive(page)).toBeDisabled();await expect(continuation(page)).toBeDisabled();const after=await metrics(page);preserved(after);assert.equal(after.firstWrites,0);assert.equal(after.archiveRequests,0);
        await context.close();cases.push(value+' real servlet authorization denies preview and mutation');
    }
    {
        const {page,context}=await open();await mode(page,'delay-review');const response=page.waitForResponse(r=>r.url().endsWith('/gatewayKey')),request=page.waitForRequest(r=>r.url().endsWith('/gatewayKey'));
        await query(page).click();await request;await page.evaluate(()=>window.archiveFixtureHide());await response;await page.evaluate(()=>window.archiveFixtureShow());
        await expect(page.getByRole('progressbar')).toBeHidden();await expect(archive(page)).toBeDisabled();const after=await metrics(page);preserved(after);assert.equal(after.archiveRequests,0);
        await context.close();cases.push('hidden view ignores a late preview and requires selection/review after reactivation');
    }
    {
        const {page,context}=await open();await preview(page);await mode(page,'delay-token');const dialog=await confirm(page);
        const response=page.waitForResponse(r=>r.url().endsWith('/xsrf')),request=page.waitForRequest(r=>r.url().endsWith('/xsrf'));await dialog.getByRole('button',{name:'Confirm archive',exact:true}).click();
        await request;await page.evaluate(()=>window.archiveFixtureHide());await response;const after=await metrics(page);preserved(after);assert.equal(after.archiveRequests,0);assert.equal(after.firstWrites,0);
        await context.close();cases.push('late XSRF response cannot dispatch after the view is hidden');
    }
    {
        const context=await browser.newContext({ignoreHTTPSErrors:true}),page=await context.newPage();await page.goto(`${base}/?locale=en&kind=LEGACY_PAGED`);
        const records=page.getByLabel('Retained records',{exact:true});await expect(records).toBeEnabled();await expect(records.locator('option')).toHaveCount(21);
        const first=await records.locator('option').evaluateAll(options=>options.slice(1).map(o=>o.value));await page.getByRole('button',{name:'Next history page',exact:true}).click();
        await expect(records.locator('option')).toHaveCount(4);await expect(page.getByRole('button',{name:'Next history page',exact:true})).toBeDisabled();
        const second=await records.locator('option').evaluateAll(options=>options.slice(1).map(o=>o.value));assert.equal(new Set([...first,...second]).size,23);
        await page.getByRole('button',{name:'Previous history page',exact:true}).click();await expect(records.locator('option')).toHaveCount(21);
        const after=await metrics(page);preserved(after);assert.equal(after.firstWrites,0);assert.equal(after.reviewRequests,0);assert.equal(after.archiveRequests,0);await context.close();
        cases.push('physical history uses 20-record pages with working previous/next and no Root metadata write');
    }
    {
        const {page,context}=await open('LEGACY','zh_CN',{viewport:{width:390,height:844}});
        await expect(page.getByRole('heading',{name:'密钥历史归档'})).toBeVisible();await page.getByRole('button',{name:'预览／查询原归档',exact:true}).click();
        await expect(page.getByRole('progressbar')).toBeHidden();await page.getByRole('button',{name:'归档所选记录',exact:true}).click();const dialog=page.getByRole('dialog');
        await expect(dialog).toBeVisible();await expect(dialog.getByRole('button',{name:'取消',exact:true})).toBeFocused();await page.screenshot({path:join(work,'archive-zh-mobile.png')});
        assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1),false);await page.keyboard.press('Escape');assert.equal((await metrics(page)).archiveRequests,0);
        await context.close();cases.push('Chinese mobile layout has no horizontal overflow and uses the native safe confirmation');
    }
    assert.deepEqual(errors,[]);
    console.log(JSON.stringify({tests:cases.length,cases,productionWidget:true,actualGwtRpc:true,actualHttps:true,rootReplies:'synthetic',humanMainSessionAcceptance:false,nativeKeyWrites:0,oldClosedScenariosReplayed:false}));
}finally{
    if(browser)await browser.close();lines.close();
    if(server.exitCode===null){const exited=new Promise(resolve=>server.once('exit',resolve));server.kill('SIGTERM');await Promise.race([exited,new Promise(resolve=>setTimeout(resolve,5000))]);if(server.exitCode===null)server.kill('SIGKILL');}
    await rm(run,{recursive:true,force:true});
}
