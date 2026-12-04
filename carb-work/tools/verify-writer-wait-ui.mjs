import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { promisify } from 'node:util';

const assets = path.resolve(import.meta.dirname, '../../app/resources/web/assets');
const chrome = process.env.CARB_TEST_CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe';

async function exerciseComposer() {
  localStorage.setItem('test.uiLanguage',new URL(location.href).searchParams.get('language'));
  const { Composer, React, DOM, QueueItem } = await import('/assets/index-dY3kjCLH.js');
  const container = document.querySelector('#root');
  const errors = [];
  const root = DOM.createRoot(container, {onUncaughtError:e=>errors.push(e.message)});
  const invoked = [], fixture = {id:'first',text:'Demo',attachments:[],createdAt:1};
  const paint = () => new Promise(resolve => setTimeout(resolve, 100));
  const display = async (items, canSteer) => {
    root.render(React.createElement(Composer, {
      queuedTurns:items.map(item=>QueueItem.parse(item)), canSteerQueue:canSteer,
      branches:[], projects:[], models:[], errors:[], attachments:[], provider:'codex', approval:'ask',
      visibility:'visible', sendAvailability:'ready', modelChoice:{}, projectName:'Fixture', projectPath:'C:/Fixture',
      onRetryWriterWait:async id=>{invoked.push('retry:'+id);},
      onDeleteQueuedTurn:async id=>{invoked.push('delete:'+id);return true;},
      onSteerQueuedTurn:id=>invoked.push('steer:'+id),
    }));
    await paint();
    if (errors.length) throw Error(errors.join('\n'));
  };
  await display([fixture],true);
  const ordinary = !container.querySelector('.queue-writer-wait') && !!container.querySelector('.queue-row__steer');
  const waiting = {...fixture,waitReason:'external_writer'};
  await display([waiting, {...waiting,id:'second'}],true);
  const notice = container.querySelector('.queue-writer-wait');
  const visible = notice?.querySelector('[role="status"]')?.textContent;
  const noSteer = !container.querySelector('.queue-row .queue-row__steer');
  notice.querySelector('button').click();
  await paint();
  const retained = container.querySelectorAll('.queue-row').length;
  container.querySelector('.queue-row .queue-row__action:last-child').click();
  await paint();
  await display([],false);
  const cleared = !container.querySelector('.queue-writer-wait');
  root.unmount();
  return {ordinary,visible,noSteer,retained,invoked,cleared};
}

test('composer keeps the blocked FIFO item visible and cancellable', {skip:!existsSync(chrome)&&'Requires local Chromium'}, async () => {
  const indexName = 'index-dY3kjCLH.js';
  const main = await readFile(path.join(assets,indexName),'utf8');
  const bootstrap = '(0,Zs.createRoot)(GP).render((0,Z.jsx)(y.StrictMode,{children:(0,Z.jsxs)(WP,{children:[(0,Z.jsx)(XN,{}),Sd?(0,Z.jsx)(JP,{}):null]})}));';
  assert.ok(main.includes(bootstrap));
  const fixture = main.replace(bootstrap,'')+'\nexport {qC as Composer,y as React,Zs as DOM,J as QueueItem};';
  const server = http.createServer(async (req,res) => {
    try {
      const url = new URL(req.url,'http://127.0.0.1');
      if(url.pathname === '/') {
        res.setHeader('Content-Type','text/html;charset=utf-8');
        res.end('<meta charset=utf-8><div id=root></div><pre id=result></pre><script type=module src="/exercise.mjs"></script>'); return;
      }
      res.setHeader('Content-Type','text/javascript;charset=utf-8');
      if(url.pathname === '/exercise.mjs') {
        res.end('const output=document.querySelector("#result");try{output.textContent=JSON.stringify(await ('+exerciseComposer.toString()+')())}catch(error){output.textContent=JSON.stringify({error:error.stack})}');return;
      }
      if(!/^\/assets\/[-a-zA-Z0-9_.]+$/.test(url.pathname)){res.writeHead(404).end();return;}
      const name=url.pathname.slice(8);
      if(name.endsWith('.css'))res.setHeader('Content-Type','text/css');
      res.end(name===indexName?fixture:await readFile(path.join(assets,name)));
    } catch {res.writeHead(404).end();}
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const profile=await mkdtemp(path.join(os.tmpdir(),'carb-queue-ui-'));
  try {
    for (const language of ['zh-CN','en']) {
      const {stdout}=await promisify(execFile)(chrome,[
        '--headless=new','--disable-gpu','--disable-background-networking','--disable-sync','--no-first-run',
        '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1','--user-data-dir='+profile,
        '--dump-dom','--virtual-time-budget=8000','http://127.0.0.1:'+server.address().port+'/?language='+language,
      ],{timeout:30000,maxBuffer:4*1024*1024,windowsHide:true});
      const raw=stdout.match(/<pre id="result">([\s\S]*?)<\/pre>/)?.[1];
      assert.ok(raw, 'No test result from Chromium');
      const result=JSON.parse(raw.replaceAll('&quot;','"').replaceAll('&amp;','&').replaceAll('&lt;','<').replaceAll('&gt;','>'));
      assert.equal(result.error,undefined,result.error);
      assert.match(result.visible,language==='zh-CN'?/原对话/:/this conversation/i);
      assert.deepEqual([result.ordinary,result.noSteer,result.retained,result.invoked,result.cleared],[true,true,2,['retry:first','delete:first'],true]);
    }
  } finally {
    server.close();server.closeAllConnections();
    if(path.dirname(profile)===os.tmpdir() && path.basename(profile).startsWith('carb-queue-ui-')) {
      await rm(profile,{recursive:true,force:true,maxRetries:5,retryDelay:200});
    }
  }
});
