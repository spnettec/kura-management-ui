/* SPDX-License-Identifier: EPL-2.0 */
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {createInterface} from 'node:readline';
import {readFile, mkdtemp, rm, chmod} from 'node:fs/promises';
import {join} from 'node:path';

const [work, java, playwrightPackage] = process.argv.slice(2);
const {chromium, expect} = createRequire(playwrightPackage)('@playwright/test');
const run = await mkdtemp(join(work, 'state/run-')); await chmod(run, 0o700);
const cp = (await readFile(join(work, 'server-classpath.txt'), 'utf8')).trim();
const server = spawn(java, ['-cp', cp, 'org.eclipse.kura.management.local.internal.key.GenerationUiFixtureServer', join(work, 'web'), run, join(work, 'tls.p12')], {stdio: ['ignore', 'pipe', 'pipe']});
let browser; const errors = [], cases = []; let diagnostic = '';
server.stderr.on('data', bytes => { diagnostic = (diagnostic + bytes.toString()).slice(-2000); });
const lines = createInterface({input:server.stdout});
const ready = new Promise((resolve, reject) => {
  const timer = setTimeout(() => reject(new Error(`fixture readiness timed out; process exit=${server.exitCode}; ${diagnostic}`)), 15000);
  lines.on('line', line => { if (line.startsWith('FIXTURE_READY ')) { clearTimeout(timer); resolve(line.slice(14)); } });
  server.once('exit', code => { clearTimeout(timer); reject(new Error(`fixture exited ${code}; ${diagnostic}`)); });
});
const STORAGE = 'yofc.kura.gateway-key-generation.workflow.v1';
const PASS = 'correct horse battery fixture';
let base;
async function open(locale = 'en', options = {}) {
  const context = await browser.newContext({ignoreHTTPSErrors:true, ...options});
  const page = await context.newPage(); page.setDefaultTimeout(10000);
  page.on('pageerror', error => errors.push(error.message));
  await page.goto(`${base}/?locale=${locale}`);
  await expect(page.locator('form')).toHaveCount(3);
  return {context, page};
}
async function metrics(page) { return page.evaluate(() => fetch('/fixture/state').then(r => r.json())); }
async function source(page) { await page.getByRole('button', {name:'Read current key fingerprints', exact:true}).click(); await expect(page.getByRole('button', {name:'Prepare new key set', exact:true})).toBeEnabled(); }
async function passwords(page) { await page.locator('form').nth(0).locator('input[type=password]').nth(0).fill(PASS); await page.locator('form').nth(0).locator('input[type=password]').nth(1).fill(PASS); }
async function prepare(page) { await source(page); await passwords(page); await page.getByRole('button', {name:'Prepare new key set', exact:true}).click(); }
async function downloaded(page) {
  const button = page.locator('form').nth(1).getByRole('button').nth(0); await expect(button).toBeEnabled();
  const waiting = page.waitForEvent('download'); await button.click(); const download = await waiting;
  const raw = await readFile(await download.path(), 'utf8'); assert.equal(JSON.parse(raw).format, 'yofc-kura-gateway-key-generations-v1'); return raw;
}
async function upload(page, raw) {
  const b = JSON.parse(raw);
  // A reordered JSON file must retain the same identity, without requiring byte order.
  const reordered = JSON.stringify({encrypted:b.encrypted, operationId:b.operationId, format:b.format}, null, 2);
  await page.locator('input[type=file]').setInputFiles({name:'original-backup.json',mimeType:'application/json',buffer:Buffer.from(reordered)});
  await expect(page.getByRole('status')).toContainText('original encrypted file is selected');
  await page.locator('form').nth(1).locator('input[type=password]').fill(PASS);
}
async function verified(page) {
  await page.getByRole('button', {name:'Verify uploaded backup',exact:true}).click();
  await expect(page.getByRole('button', {name:'Review publication readiness',exact:true})).toBeEnabled();
}
try {
  base = await ready; browser = await chromium.launch({headless:true,channel:process.env.KURA_BROWSER_CHANNEL||undefined});
  {
    const {context,page} = await open();
    await expect(page.getByRole('heading', {name:'Prepare and authorize a key change'})).toBeVisible();
    assert.deepEqual(await metrics(page), {writes:0, issued:0, reads:0});
    await expect(page.locator('form').nth(0).locator('input[type=password]').nth(0)).toHaveAttribute('required', '');
    await source(page);
    await page.getByRole('button', {name:'Prepare new key set',exact:true}).click();
    assert.equal((await metrics(page)).writes, 0);
    assert.equal(await page.locator('form').nth(0).locator('input[type=password]').nth(0).evaluate(el => el === document.activeElement), true);
    await passwords(page); const confirmation = page.locator('form').nth(0).locator('input[type=password]').nth(1);
    await confirmation.fill('different valid fixture passphrase'); await page.getByRole('button', {name:'Prepare new key set',exact:true}).click();
    await expect(confirmation).toBeFocused(); await expect(confirmation).toHaveAttribute('aria-invalid','true'); assert.equal((await metrics(page)).writes,0);
    await confirmation.fill(PASS); await expect(confirmation).not.toHaveAttribute('aria-invalid','true');
    await page.getByRole('button', {name:'Prepare new key set',exact:true}).click();
    const raw = await downloaded(page); await upload(page,raw); await verified(page);
    await page.getByRole('button', {name:'Review publication readiness',exact:true}).click();
    await expect(page.getByRole('button', {name:'Issue fixed handoff credential',exact:true})).toBeEnabled();
    await page.getByRole('button', {name:'Issue fixed handoff credential',exact:true}).click();
    assert.equal((await metrics(page)).issued, 0);
    await page.getByRole('checkbox').check(); await page.getByRole('button', {name:'Issue fixed handoff credential',exact:true}).click();
    const credential = page.getByRole('button', {name:'Read my original handoff credential',exact:true}); await expect(credential).toBeEnabled();
    await credential.click(); const secret = page.locator('input[readonly]'); await expect(secret).toHaveValue(/^KURA-HANDOFF-1\./);
    const stored = await page.evaluate(key => localStorage.getItem(key), STORAGE);
    assert.ok(!stored.includes(PASS) && !stored.includes('KURA-HANDOFF-1') && !stored.includes('encrypted'));
    await expect(page.getByRole('link', {name:'Open independent HTTPS handoff'})).toHaveAttribute('href', /^https:\/\/127\.0\.0\.1:9443\/handoff$/);
    await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pagehide'))); await expect(secret).toHaveValue('');
    assert.equal((await metrics(page)).writes, 2); assert.equal((await metrics(page)).issued, 1);
    await context.close(); cases.push('native forms, validation, actual GWT RPC, download/reordered upload/verify/plan/consent/issuance, secret lifecycle');
  }
  {
    const {context,page} = await open(); await prepare(page); const raw = await downloaded(page);
    const bad = JSON.parse(raw); bad.encrypted = 'YW5vdGhlcg==';
    await page.locator('input[type=file]').setInputFiles({name:'wrong.json',mimeType:'application/json',buffer:Buffer.from(JSON.stringify(bad))});
    await expect(page.getByRole('status')).toContainText('Select the exact downloaded backup');
    await page.locator('form').nth(1).locator('input[type=password]').fill(PASS);
    await page.getByRole('button', {name:'Verify uploaded backup',exact:true}).click();
    assert.equal((await metrics(page)).writes,1);
    assert.equal(await page.evaluate(key => JSON.parse(localStorage.getItem(key)).verificationSent,STORAGE),false);
    await upload(page,raw); await verified(page); assert.equal((await metrics(page)).writes,2);
    await context.close(); cases.push('wrong encrypted upload does not create a verification intent and can be corrected');
  }
  for (const mode of ['lose','lose erase']) {
    const {context,page} = await open(); await page.evaluate(mode => fetch('/fixture/mode',{method:'POST',body:mode}),mode);
    await prepare(page); await expect(page.getByRole('status')).toContainText('original outcome is uncertain');
    const before = await page.evaluate(key => localStorage.getItem(key),STORAGE); await page.reload();
    await expect(page.getByRole('button', {name:'Query my original workflow',exact:true})).toBeEnabled();
    await page.getByRole('button', {name:'Query my original workflow',exact:true}).click();
    await expect(page.getByRole('status')).toContainText(mode.includes('erase') ? 'original outcome is uncertain' : 'Prepared only');
    await expect(page.getByRole('button', {name:'Prepare new key set',exact:true})).toBeDisabled();
    await expect(page.getByRole('button', {name:'Create a new request for the unsent step',exact:true})).toHaveCount(0);
    assert.equal((await metrics(page)).writes,1); assert.equal(await page.evaluate(key => localStorage.getItem(key),STORAGE),before);
    await context.close(); cases.push(mode.includes('erase') ? 'missing Root original after response loss stays query-only across reload' : 'lost response recovers only the original prepared result across reload');
  }
  for (const step of ['preparationId','verificationId','handoffId']) {
    const {context,page}=await open(); let raw;
    const mode=async value=>page.evaluate(value=>fetch('/fixture/mode',{method:'POST',body:value}),value);
    const replace=page.getByRole('button',{name:'Create a new request for the unsent step',exact:true});
    if(step==='preparationId') { await mode('block'); await prepare(page); }
    else {
      await prepare(page); raw=await downloaded(page); await upload(page,raw);
      if(step==='verificationId') { await mode('block'); await page.getByRole('button',{name:'Verify uploaded backup',exact:true}).click(); }
      else {
        await verified(page); await page.getByRole('button',{name:'Review publication readiness',exact:true}).click();
        await expect(page.getByRole('button',{name:'Issue fixed handoff credential',exact:true})).toBeEnabled();
        await page.getByRole('checkbox').check(); await mode('block'); await page.getByRole('button',{name:'Issue fixed handoff credential',exact:true}).click();
      }
    }
    await expect(page.getByRole('status')).toContainText('original step was not sent'); await expect(replace).toBeEnabled();
    const original=await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE), before=await metrics(page);
    await page.reload();await page.getByRole('button',{name:'Query my original workflow',exact:true}).click();await expect(replace).toBeEnabled();
    await expect(replace).toHaveAttribute('type','button');
    const help=await replace.getAttribute('aria-describedby'); await expect(page.locator(`[id="${help}"]`)).toContainText('will not be sent until you submit');
    await replace.focus(); await page.keyboard.press('Enter');
    await expect(page.getByRole('status')).toContainText('A new request is ready'); await expect(replace).toHaveCount(0);
    const next=await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE);
    assert.notEqual(next[step],original[step]);assert.equal(next.closedAttempts.length,1); assert.equal(next.closedAttempts[0].step,step);
    for(const name of ['preparationId','verificationId','handoffId','publicationId','startOperationId']) { assert.equal(next.closedAttempts[0][name],original[name]); }
    assert.equal((await metrics(page)).writes,before.writes);assert.equal((await metrics(page)).issued,before.issued);
    assert.ok(!JSON.stringify(next).includes(PASS)&&!JSON.stringify(next).includes('encrypted')&&!JSON.stringify(next).includes('KURA-HANDOFF-1'));
    if(step==='preparationId') { await expect(page.getByRole('button',{name:'Read current key fingerprints',exact:true})).toBeFocused(); }
    else if(step==='verificationId') { await expect(page.locator('input[type=file]')).toBeFocused(); assert.equal(next.preparationId,original.preparationId); }
    else { await expect(page.getByRole('button',{name:'Review publication readiness',exact:true})).toBeFocused();assert.equal(next.publicationId,original.publicationId);assert.equal(next.startOperationId,original.startOperationId); }
    await mode('unblock');
    if(step==='preparationId') { await prepare(page); await downloaded(page); }
    else if(step==='verificationId') { await upload(page,raw);await verified(page); }
    else {
      await page.getByRole('button',{name:'Review publication readiness',exact:true}).click();await expect(page.getByRole('button',{name:'Issue fixed handoff credential',exact:true})).toBeEnabled();
      await page.getByRole('checkbox').check();await page.getByRole('button',{name:'Issue fixed handoff credential',exact:true}).click();
      await expect(page.getByRole('button',{name:'Read my original handoff credential',exact:true})).toBeEnabled();
    }
    assert.equal((await metrics(page)).writes,before.writes+(step==='handoffId'?0:1));assert.equal((await metrics(page)).issued,before.issued+(step==='handoffId'?1:0));
    await context.close();cases.push(`${step}: original no-dispatch receipt across reload, explicit new intent, original ID history and keyboard focus; no automatic writer`);
  }
  {
    const {context,page}=await open();await page.evaluate(()=>fetch('/fixture/mode',{method:'POST',body:'block'}));await prepare(page);
    const replace=page.getByRole('button',{name:'Create a new request for the unsent step',exact:true});await expect(replace).toBeEnabled();
    const before=await page.evaluate(key=>localStorage.getItem(key),STORAGE);
    await page.evaluate(()=>{Storage.prototype.setItem=function(){throw new DOMException('fixture quota','QuotaExceededError');};});
    await replace.click();await expect(page.getByRole('status')).toContainText('workflow record changed or cannot be saved');
    assert.equal(await page.evaluate(key=>localStorage.getItem(key),STORAGE),before);assert.equal((await metrics(page)).writes,0);assert.equal((await metrics(page)).issued,0);
    await context.close();cases.push('storage failure while replacing an unsent step preserves its original identifiers and never writes');
  }
  {
    const {context,page} = await open(); await source(page); await passwords(page);
    await page.evaluate(() => { Storage.prototype.setItem = function() { throw new DOMException('fixture quota','QuotaExceededError'); }; });
    await page.getByRole('button', {name:'Prepare new key set',exact:true}).click();
    await expect(page.getByRole('status')).toContainText('workflow record changed or cannot be saved');
    assert.equal((await metrics(page)).writes,0); await context.close(); cases.push('browser storage failure blocks the first mutating RPC');
  }
  {
    const {context,page} = await open(); await source(page); await passwords(page);
    const second = await context.newPage(); second.setDefaultTimeout(10000); await second.goto(`${base}/?locale=en`); await source(second); await passwords(second);
    await Promise.all([page,second].map(p => p.locator('form').nth(0).locator('button[type=submit]').evaluate(el => el.click())));
    await expect.poll(async () => (await metrics(page)).writes).toBe(1);
    await expect.poll(async () => [await page.getByRole('status').innerText(), await second.getByRole('status').innerText()].join(' ')).toContain('workflow record changed or cannot be saved');
    assert.equal((await metrics(page)).writes,1); await context.close(); cases.push('two browser tabs share one fixed workflow and send at most once');
  }
  {
    const {context,page} = await open('zh_CN',{viewport:{width:390,height:844}});
    await expect(page.getByRole('heading', {name:'准备并授权密钥换代'})).toBeVisible();
    await expect(page.getByRole('button', {name:'读取当前密钥指纹',exact:true})).toBeVisible();
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth + 1),false);
    await context.close(); cases.push('Chinese labels and mobile native form layout');
  }
  async function issued(page){await prepare(page);const raw=await downloaded(page);await upload(page,raw);await verified(page);await page.getByRole('button',{name:'Review publication readiness',exact:true}).click();await expect(page.getByRole('button',{name:'Issue fixed handoff credential',exact:true})).toBeEnabled();await page.getByRole('checkbox').check();await page.getByRole('button',{name:'Issue fixed handoff credential',exact:true}).click();await expect(page.getByRole('button',{name:'Read my original handoff credential',exact:true})).toBeEnabled();}
  const reissueName='Prepare reissuance of revoked unused authorization';
  for(const scenario of ['reissue','storage-failure','changed-disposition','missing-original']){
    const {context,page}=await open();await issued(page);const original=await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE);
    const mode=value=>page.evaluate(value=>fetch('/fixture/mode',{method:'POST',body:value}),value);
    const query=async()=>{await page.getByRole('button',{name:'Query my original workflow',exact:true}).click();};
    const reissue=page.getByRole('button',{name:reissueName,exact:true});
    await mode('expired');await query();await expect(reissue).toHaveCount(0);
    await mode('revoking');await query();await expect(reissue).toHaveCount(0);
    if(scenario==='missing-original'){
      await mode('erase-grant');await query();await expect(page.getByRole('status')).toContainText('original outcome is uncertain');await expect(reissue).toHaveCount(0);
    }else{
      await mode('revoke');await query();await expect(reissue).toBeEnabled();await expect(page.getByRole('status')).toContainText('permanently revoked');
      if(scenario==='storage-failure')await page.evaluate(()=>{Storage.prototype.setItem=function(){throw new DOMException('fixture quota','QuotaExceededError');};});
      if(scenario==='changed-disposition')await mode('expired');
      await reissue.focus();await page.keyboard.press('Enter');
      if(scenario==='reissue'){
        await expect(page.getByRole('status')).toContainText('Fresh handoff and operation IDs are ready');
        const next=await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE);
        for(const key of ['preparationId','verificationId'])assert.equal(next[key],original[key]);
        for(const key of ['handoffId','publicationId','startOperationId'])assert.notEqual(next[key],original[key]);
        assert.equal(next.closedAttempts[0].step,'revokedHandoff');for(const key of ['preparationId','verificationId','handoffId','publicationId','startOperationId'])assert.equal(next.closedAttempts[0][key],original[key]);
        assert.equal(next.verificationSent,true);assert.equal(next.issuanceSent,false);await expect(page.getByRole('checkbox')).not.toBeChecked();
        await expect(page.getByRole('button',{name:'Review publication readiness',exact:true})).toBeFocused();assert.equal((await metrics(page)).writes,2);assert.equal((await metrics(page)).issued,1);
        await page.getByRole('button',{name:'Review publication readiness',exact:true}).click();await expect(page.getByRole('button',{name:'Issue fixed handoff credential',exact:true})).toBeEnabled();
        await page.getByRole('checkbox').check();await page.getByRole('button',{name:'Issue fixed handoff credential',exact:true}).click();await expect(page.getByRole('button',{name:'Read my original handoff credential',exact:true})).toBeEnabled();
        assert.equal((await metrics(page)).writes,2);assert.equal((await metrics(page)).issued,2);
      }else{
        await expect(page.getByRole('status')).toContainText(scenario==='storage-failure'?'workflow record changed or cannot be saved':'original outcome is uncertain');
        assert.deepEqual(await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE),original);
      }
    }
    assert.equal((await metrics(page)).writes,2);if(scenario!=='reissue')assert.equal((await metrics(page)).issued,1);
    await context.close();cases.push(scenario+': only positive unused revocation permits fresh handoff IDs; preparation/verification and original history retained, no automatic issuer');
  }
  for(const step of ['preparationId','verificationId','handoffId']){
    const {context,page}=await open();const mode=value=>page.evaluate(value=>fetch('/fixture/mode',{method:'POST',body:value}),value);let raw;
    if(step==='preparationId'){await mode('before-intake');await prepare(page);}
    else{
      await prepare(page);raw=await downloaded(page);await upload(page,raw);
      if(step==='verificationId'){await mode('before-intake');await page.getByRole('button',{name:'Verify uploaded backup',exact:true}).click();}
      else{await verified(page);await page.getByRole('button',{name:'Review publication readiness',exact:true}).click();await expect(page.getByRole('button',{name:'Issue fixed handoff credential',exact:true})).toBeEnabled();await page.getByRole('checkbox').check();await mode('before-intake');await page.getByRole('button',{name:'Issue fixed handoff credential',exact:true}).click();}
    }
    await expect(page.getByRole('status')).toContainText('original outcome is uncertain');const original=await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE),before=await metrics(page);
    const replace=page.getByRole('button',{name:'Create a new request for the unconsumed step',exact:true});await expect(replace).toHaveCount(0);
    await mode('close-unconsumed');await page.getByRole('button',{name:'Query my original workflow',exact:true}).click();await expect(replace).toBeEnabled();
    await expect(page.getByRole('status')).toContainText('original request was not admitted');await replace.focus();await page.keyboard.press('Enter');
    await expect(page.getByRole('status')).toContainText(step==='handoffId'?'Fresh handoff and operation IDs are ready':'closed original identifiers are kept');
    const next=await page.evaluate(key=>JSON.parse(localStorage.getItem(key)),STORAGE);assert.notEqual(next[step],original[step]);assert.equal(next.closedAttempts[0].resultSource,'ROOT_ADMISSION_CLOSED');
    for(const key of ['preparationId','verificationId','handoffId','publicationId','startOperationId'])assert.equal(next.closedAttempts[0][key],original[key]);
    if(step==='handoffId')for(const key of ['publicationId','startOperationId'])assert.notEqual(next[key],original[key]);
    assert.equal((await metrics(page)).writes,before.writes);assert.equal((await metrics(page)).issued,before.issued);await mode('healthy');
    if(step==='preparationId'){await prepare(page);await downloaded(page);}
    else if(step==='verificationId'){await upload(page,raw);await verified(page);}
    else{await page.getByRole('button',{name:'Review publication readiness',exact:true}).click();await expect(page.getByRole('button',{name:'Issue fixed handoff credential',exact:true})).toBeEnabled();await page.getByRole('checkbox').check();await page.getByRole('button',{name:'Issue fixed handoff credential',exact:true}).click();await expect(page.getByRole('button',{name:'Read my original handoff credential',exact:true})).toBeEnabled();}
    assert.equal((await metrics(page)).writes,before.writes+(step==='handoffId'?0:1));assert.equal((await metrics(page)).issued,before.issued+(step==='handoffId'?1:0));await context.close();
    cases.push(step+': retained private intent settles through the production Root-admission closure path before manual fresh-ID workflow continuation');
  }
  assert.deepEqual(errors,[]);
  console.log(JSON.stringify({tests:cases.length,cases,productionWidget:true,actualGwtRpc:true,actualHttps:true,rootReplies:'synthetic',humanMainSessionAcceptance:false}));
} finally {
  if (browser) await browser.close(); lines.close();
  if (server.exitCode === null) { const exited = new Promise(resolve => server.once('exit',resolve)); server.kill('SIGTERM'); await Promise.race([exited,new Promise(resolve => setTimeout(resolve,5000))]); if (server.exitCode === null) server.kill('SIGKILL'); }
  await rm(run,{recursive:true,force:true});
}
