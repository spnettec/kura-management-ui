// SPDX-License-Identifier: EPL-2.0
// Rebuild the offline guide from these reviewed Markdown files, screenshots and receipts only.
// From this directory, with Node 24 and a temporary directory for the renderer dependency
//   temp=$(mktemp -d)
//   npm install --ignore-scripts --no-audit --no-fund --prefix "$temp" marked@17.0.6
//   cp render-manual.mjs "$temp/"
//   node "$temp/render-manual.mjs" "$PWD" "$temp/YOFC-Console-Manual.html"
// Verify the new guide before replacing a published copy or updating delivery digests.
import fs from "node:fs";
import path from "node:path";
import {marked} from "marked";
const [D, output] = process.argv.slice(2);
if (!D || !output || !output.endsWith(".html")) {
  throw new Error("Usage: node render-manual.mjs <guide-directory> <new-output.html>");
}
const txt=f=>fs.readFileSync(path.join(D,f),'utf8');
const esc=s=>String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
const chapters=[
 ['README.md','guide','操作手册','现场操作'],
 ['service-guide.md','service-guide','服务安装与管理','组件与模块'],
 ['operations.md','operations','本机运维与选装功能','网关运维'],
 ['services.md','services','SSL、日志与脚本','本机运维'],
 ['migration.md','migration','实例和文件迁移','从 Web2 迁移'],
 ['deployment.md','deploy','构建与回退','安装与维护'],
 ['compatibility.md','compare','功能对照','原版兼容'],
 ['verification.md','checks','验证报告','现场记录']
];
const data=[
 ['administration','组件 PID、管理员权限和跨重启验证'],
 ['applications','Parallels 业务包实装、基础版独立运行与 IDEA 调试'],
 ['localization','服务管理、Bundle 语言资源与保留机验证'],
 ['default','上一版纯 React 默认发行与千资产验证'],
 ['parity','Web2 功能迁移与运行验证'],['services','SSL、日志与脚本实测'],['migration','实例管理和文件交换实测'],['artifacts','首轮软件包和 JAR 摘要'],['appliance','实机与推送'],['isolation','隔离操作记录'],['performance','耗时原始样本'],['tests','测试分组']
];
const icon=(d,size=18)=>'<svg width="'+size+'" height="'+size+'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="'+d+'"/></svg>';
const zoom=icon("M17 8V3h-5M17 3l-7 7M7 16v5h5M7 21l7-7");
const image=(p,alt)=>{
 if(!/^images\/[A-Za-z0-9-]+\.png$/.test(p))throw Error('Unexpected image '+p);
 return '<figure'+(p.includes('mobile')?' class="mobile"':'')+'><button class="shot" type="button" aria-label="放大 '+esc(alt)+'"><img loading="lazy" alt="'+esc(alt)+'" src="data:image/png;base64,'+fs.readFileSync(path.join(D,p)).toString('base64')+'"><span>'+zoom+'</span></button><figcaption>'+esc(alt)+'</figcaption></figure>';
};
const toc=[];
const sections=chapters.map(([name,key,label,short],j)=>{
 let md=txt(name).replace(/^\[[^\]\n]+\]\([\w-]+\.md\) · [^\n]+$/m,'');
 md=md.replace('[查看手机英文界面](images/mobile-home.png)','\n\n![手机上的英文概览](images/mobile-home.png)');
 let html=marked.parse(md);
 let i=0,sub=[];
 html=html.replace(/<h1>(.*?)<\/h1>/,(_,head)=>'<div class="kicker">0'+(j+1)+'　'+short+'</div><h1>'+head+'</h1>')
   .replace(/<h2>(.*?)<\/h2>/g,(_,head)=>{
    const id=key+'-'+(++i), title=head.replace(/<[^>]+>/g,'');
    sub.push('<a href="#'+id+'">'+title+'</a>');
    return '<h2 id="'+id+'">'+head+'</h2>';
   })
   .replace(/<p><img src="([^"]+)" alt="([^"]*)"\s*\/?><\/p>/g,(_,url,alt)=>image(url,alt))
   .replace(/<table>/g,'<div class="table" tabindex="0"><table>').replace(/<\/table>/g,'</table></div>')
   .replace(/<a href="https:\/\//g,'<a target="_blank" rel="noopener noreferrer" href="https://')
   .replace(/href="evidence\/([-\w]+)\.json"/g,'href="#proof-$1"');
 for(const [from,to]of chapters)html=html.replaceAll('href="'+from+'"','href="#'+to+'"');
 toc.push('<div class="part"><a class="chapter" href="#'+key+'"><span>0'+(j+1)+'</span>'+label+'</a>'+sub.join('')+'</div>');
 return '<section id="'+key+'">'+html+'</section>';
}).join('\n');
const appendix='<section id="proof"><div class="kicker">09　记录</div><h1>检查数据</h1><p>第一项记录当前网关的 PID 展示、普通服务修改和重启验证。第二项保留安装业务包时的清单与 IDEA 调试结果。其余各项记录此前的控制台迁移与验证。展开任一项即可在本地核对。</p>'+data.map(([name,label])=>'<details id="proof-'+name+'"><summary>'+label+'</summary><pre>'+esc(txt('evidence/'+name+'.json'))+'</pre></details>').join('')+'</section>';
toc.push('<div class="part"><a class="chapter" href="#proof"><span>09</span>检查数据</a></div>');
const doc=`<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>YOFC 网关控制台 · 现场操作手册</title>
<style>
:root{--navy:#102339;--ink:#162f46;--dim:#50697e;--green:#066955;--line:#dbe5ed;--paper:#f3f7fa;--bar:62px;--rail:256px;font:15px/1.85 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;color:var(--ink);background:var(--paper);scroll-padding-top:calc(var(--bar) + 28px)}
*{box-sizing:border-box}body,h1,h2,h3,p,figure{margin:0}a{color:var(--green);text-decoration-line:underline;text-decoration-color:#adcec4;text-underline-offset:4px}a:hover{text-decoration-color:currentColor}svg{flex-shrink:0;vertical-align:middle}
button{font:inherit;cursor:pointer;color:inherit;background:none;border:none}button:focus-visible,a:focus-visible,summary:focus-visible{outline:3px solid #2fae9b;outline-offset:3px}header{height:var(--bar);background:var(--navy);color:#fff;position:sticky;inset:0 0 auto;z-index:4}
.inner{display:flex;align-items:center;max-width:1390px;padding:0 38px;height:100%;margin:auto;gap:18px}
.brand{display:inline-flex;align-items:center;color:#fff;text-decoration:none;gap:16px;font-size:16px;font-weight:600}.brand b{font-weight:820;font-size:24px;letter-spacing:.04em}.brand span{border-left:1px solid #537086;line-height:22px;padding-left:16px}
.meta{margin-left:auto;font-size:13px;color:#c6d7e4;display:flex;align-items:center;gap:10px}.dot{width:7px;height:7px;background:#4bd2b4;border-radius:50%}.print{display:flex;align-items:center;gap:8px;padding:5px 13px;color:#eff5fb;font-size:13px;border:1px solid #4e6375;border-radius:6px}.print:hover,.menu:hover{background:#1d3952}.menu{display:none;padding:7px}
.layout{display:grid;grid-template-columns:var(--rail) minmax(0,1fr);gap:30px;max-width:1390px;margin:0 auto;padding:0 38px;min-height:90vh}
nav{position:sticky;top:var(--bar);height:calc(100vh - var(--bar));overflow:auto;scrollbar-width:thin;padding:22px 10px 56px 0;font-size:13px;line-height:1.55;z-index:3}
nav a{display:block;color:var(--dim);padding:6px 8px 6px 38px;text-decoration:none;border-radius:6px}nav a:hover{color:var(--green);background:#e5eeef}.part+.part{margin-top:10px;padding-top:10px;border-top:1px solid var(--line)}
nav .chapter{display:flex;align-items:center;color:var(--ink);gap:10px;font-size:15px;font-weight:680;padding:8px}.chapter span{font-size:12px;color:var(--green);font-variant-numeric:tabular-nums;min-width:20px}nav [aria-current]{background:#dbf1ea;color:#075e50;font-weight:650}
main{min-width:0;padding:32px 0 68px}section{background:white;padding:clamp(22px,3.4vw,52px);margin-bottom:28px;border:1px solid var(--line);border-radius:15px;box-shadow:0 4px 16px #17334c04;overflow-wrap:anywhere}
.kicker{font-size:13px;color:var(--green);font-weight:670;letter-spacing:.08em;margin-bottom:8px}h1,h2,h3{line-height:1.4;color:var(--navy);font-weight:680;text-wrap:pretty}
h1{font-size:clamp(25px,2.55vw,36px);margin-bottom:13px}h1+p{color:var(--dim);font-size:14px}
h2{font-size:22px;border-top:1px solid var(--line);padding-top:32px;margin:38px 0 18px}h3{font-size:18px;margin:26px 0 10px}ul,ol{padding-left:1.5em}li{padding-left:.28em}li+li{margin-top:10px}li::marker{color:var(--green);font-weight:650}p{margin:10px 0 14px}strong{font-weight:650}
.table{margin:15px 0 25px;overflow:auto;border:1px solid var(--line);border-radius:9px;font-size:14px;line-height:1.66}
table{border-collapse:collapse;text-align:left;width:100%;min-width:515px}th,td{vertical-align:top;padding:12px 14px}th{font-weight:630;background:#f2f7fa;color:#2b4b60}td{border-top:1px solid #e4ebf0}td:first-child{font-weight:580;min-width:116px}tr:hover td{background:#f9fcfc}
#compare table{min-width:795px;table-layout:fixed;font-size:13px}#compare th:first-child{width:23%}#compare th:nth-child(2){width:24%}#compare th:nth-child(3){width:9%}#compare td:nth-child(3){color:var(--green);font-weight:620}#compare code{background:none;padding:0}
code,pre{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:.9em;line-height:1.65}
code{color:#165064;background:#eff5f8;border-radius:4px;padding:.14em .34em}pre{background:var(--navy);color:#ddf3f6;padding:20px 24px;border-radius:9px;white-space:pre;overflow:auto;max-width:100%}pre code{color:inherit;font-size:inherit;background:none;padding:0}
figure{margin:24px 0 30px}.shot{display:block;position:relative;width:100%;padding:0;overflow:hidden;border:1px solid #d1dfe7;border-radius:11px;line-height:0;cursor:zoom-in;box-shadow:0 4px 12px #1630490d}.shot span,dialog button{position:absolute;right:10px;bottom:10px;border:1px solid #d1e2e7;border-radius:7px;background:#fff;color:#123b55;display:grid;place-items:center;width:36px;height:36px}
img{display:block;max-width:100%;height:auto}.shot img{width:100%}figcaption{font-size:13px;color:var(--dim);margin-top:9px;text-align:center}figure.mobile{width:min(255px,100%);margin:22px auto}
dialog{padding:0;border:none;border-radius:12px;max-width:96vw;background:white;overflow:auto;max-height:94vh}dialog::backdrop{background:#081b2edb}dialog img{cursor:zoom-out;max-height:92vh;object-fit:contain;margin:auto}dialog button{top:9px;right:9px;box-shadow:0 2px 6px #10233921}
details{border:1px solid var(--line);border-radius:9px;margin-bottom:12px;overflow:hidden}summary{padding:12px 18px;font-weight:630;color:var(--green);cursor:pointer}details pre{margin:0;max-height:510px;border-radius:0}
footer{display:flex;justify-content:space-between;color:var(--dim);font-size:13px}.backdrop{display:none}
@media(max-width:1060px){.layout{padding:0 20px;gap:18px;--rail:212px}.inner{padding:0 25px}section{padding:27px}nav{font-size:12.5px}nav a{padding-left:26px}}
@media(max-width:860px){:root{--bar:56px}.meta{display:none}.print{margin-left:auto}.inner{gap:12px;padding:0 13px}.menu{display:flex}.layout{display:block;padding:0 12px}nav{position:fixed;left:0;background:white;width:min(85vw,302px);padding:12px 14px 56px;box-shadow:6px 0 18px #12345615;display:none;font-size:14px}body.open nav{display:block}body.open .backdrop{display:block;position:fixed;inset:var(--bar) 0 0;z-index:2;background:#10233965}main{padding:15px 0}section{padding:22px 18px;margin-bottom:14px}h2{margin:28px 0 12px;font-size:19px;padding-top:24px}table{min-width:0}td,th{padding:9px 8px;font-size:13px}td:first-child{min-width:75px}table:has(th:nth-child(4)){min-width:545px}pre{padding:14px;font-size:12px}.brand{font-size:14px;gap:10px}.brand b{font-size:20px}.brand span{padding-left:10px}.shot span{width:25px;height:25px;bottom:5px;right:5px}.shot span svg{width:15px}}
@media(max-width:480px){.print span{display:none}.print{padding:7px}#guide table:first-of-type{min-width:360px}.table{font-size:13px}table:has(th:nth-child(3)){min-width:420px}}
@media screen and (max-width:720px){
  .table{border:0;overflow:visible}
  section .table table:has(th:first-child),#guide .table table,#compare .table table,tbody{display:block;width:100%;min-width:0}
  .table thead{position:absolute;clip-path:inset(50%);height:1px;width:1px;overflow:hidden}
  .table tr{display:block;border:1px solid #dbe6ed;border-radius:8px;overflow:hidden;margin-bottom:12px;padding-bottom:5px}
  .table td{display:grid;grid-template-columns:minmax(74px,28%) minmax(0,1fr);gap:10px;padding:7px 12px;min-width:0;line-height:1.65;text-align:left}
  .table td:before{content:attr(data-heading);font-size:12px;color:var(--dim);font-weight:540}
  .table td:first-child{display:block;background:#edf5f7;color:#0b554c;font-size:14px;font-weight:650;padding:10px 12px;border:0}
  .table td:first-child:before{content:none}
  .table td:nth-child(2){border:none}
  .table td:only-child{border:none}
  .table td>span{min-width:0;overflow-wrap:anywhere}
}
@media print{header,nav,.shot span,footer,#proof,dialog{display:none!important}main,.layout{display:block;padding:0}section{padding:0;margin:0;box-shadow:none;border:0;break-before:page}section:first-child{break-before:auto}h1,h2{break-after:avoid}tr,figure,pre{break-inside:avoid}html{font-size:10pt!important;background:white!important}.table{overflow:visible}table,#compare table{min-width:0;width:100%;font-size:8pt}td,th{padding:6px}pre{white-space:pre-wrap;overflow-wrap:anywhere;color:var(--navy);background:#f4f8fa}.shot img{max-height:135mm;object-fit:contain}.shot{box-shadow:none}.mobile .shot img{max-height:110mm}}
</style></head><body>
<header><div class="inner"><button class="menu" aria-label="目录" aria-controls="toc" aria-expanded="false">${icon('M3 6h18M3 12h18M3 18h18',21)}</button><a class="brand" href="#guide"><b>YOFC</b><span>网关控制台</span></a><div class="meta"><i class="dot"></i>离线手册　2026-12-21</div><button class="print" aria-label="打印手册">${icon('M6 9V3h12v6M6 18H3V9h18v9h-3M6 14h12v7H6zM16 11h2')}<span>打印手册</span></button></div></header>
<div class="layout"><nav id="toc" aria-label="章节">${toc.join('')}</nav><button class="backdrop" aria-label="关闭目录"></button><main>${sections}${appendix}<footer><span>YOFC · Kura 网关控制台</span><a href="#guide">返回顶部 ↑</a></footer></main></div>
<dialog aria-label="原始截图"><button aria-label="关闭截图">${icon("M5 5l14 14M5 19L19 5")}</button><img alt=""></dialog>
<script>
for(const t of document.querySelectorAll('table')){
 const labels=Array.from(t.tHead.rows[0].cells,c=>c.textContent);
 for(const row of t.tBodies[0].rows)for(const c of row.cells){
   c.dataset.heading=labels[c.cellIndex];const v=document.createElement('span');v.append(...c.childNodes);c.append(v)
 }
}
const menu=document.querySelector('.menu'),viewer=document.querySelector('dialog');
function toggle(state){document.body.classList.toggle('open',state);menu.setAttribute('aria-expanded',String(state))}
menu.onclick=()=>toggle(!document.body.classList.contains('open'));
document.querySelector('.backdrop').onclick=()=>toggle(false);
document.querySelector('nav').onclick=()=>toggle(false);
addEventListener('keydown',e=>{if(e.key==='Escape')toggle(false)});
const links=[...document.querySelectorAll('nav a')],targets=links.map(l=>document.getElementById(l.hash.slice(1)));
function mark(){let n=0;targets.forEach((v,i)=>{if(v.getBoundingClientRect().top<115)n=i});if(links[n].hasAttribute('aria-current'))return;links.forEach(l=>l.removeAttribute('aria-current'));links[n].setAttribute('aria-current','location');
const nav=document.querySelector('nav'),r=links[n].getBoundingClientRect();if(r.top<65||r.bottom>innerHeight-12)nav.scrollTop+=r.top-(innerHeight/2);}
addEventListener('scroll',mark,{passive:true});mark();
function expand(){const a=document.getElementById(location.hash.slice(1));if(a?.tagName==='DETAILS'){a.open=true;a.scrollIntoView()}}addEventListener('hashchange',expand);expand();
for(const b of document.querySelectorAll('.shot'))b.onclick=()=>{const i=b.querySelector('img'),p=viewer.querySelector('img');p.alt=i.alt;p.src=i.src;viewer.showModal()};
viewer.onclick=()=>viewer.close();
document.querySelector('.print').onclick=()=>{for(const i of document.images)i.loading='eager';window.print()};
</script></body></html>`;
fs.writeFileSync(output, doc, {flag: "wx"});
console.log(doc.length, "characters,",toc.length,'sections,',(doc.match(/data:image\/png/g)||[]).length,'screenshots');
