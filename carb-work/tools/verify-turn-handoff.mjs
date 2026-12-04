import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const archive = await readAsar(process.argv[2]);
const dir = await mkdtemp(path.join(tmpdir(), 'carb-turn-test-'));
try {
  for (const [name, bytes] of archive.entries) {
    if (!/^node_modules\/(?:@harness\/server|sax|argparse|js-yaml)\//.test(name)) continue;
    const target = path.join(dir, name);
    await mkdir(path.dirname(target), {recursive: true});
    await writeFile(target, bytes);
  }
  const module = path.join(dir, 'node_modules/@harness/server/dist/api-runtime.js');
  const {OpenAiCompatibleSession} = await import(pathToFileURL(module));
  const stream = frame => new Response(frame, {headers: {'content-type':'text/event-stream'}});
  const responses = [
    new Response(JSON.stringify({choices:[{message:{content:'Checking files', tool_calls:[
      {id:'list', type:'function', function:{name:'list_directory', arguments:'{"path":"."}'}}
    ]}}]}), {headers:{'content-type':'application/json'}}),
    stream('data: {"choices":[{"delta":{"content":"Complete"},"finish_reason":"stop"}]}\n\n'),
    stream('data: {"choices":[{"delta":{"content":"Cut mid-response"}}]}\n\n'),
    stream('data: {"choices":[{"delta":{"content":"Recovered"}}]}\n\ndata: [DONE]\n\n'),
  ];
  const session = new OpenAiCompatibleSession({
    connection:{id:'fixture', transport:'openai-compatible',baseUrl:'http://127.0.0.1:1/v1',defaultModel:'fixture'},
    apiKey:'fixture',workspacePath:dir,fetchImpl:async()=>{assert(responses.length);return responses.shift();},
  });
  const outcomes=[], phases=[];
  await new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>reject(Error('Queued turns did not finish')),10000);
    session.on('event',event=>{
      if(event.type==='item.completed' && event.item.role==='assistant') phases.push([event.item.text,event.item.phase]);
      if(event.type!=='turn.completed') return;
      outcomes.push(event.status);
      try {
        if(outcomes.length<3) session.sendTurn(session.thread.id,'Next queued turn');
        else {clearTimeout(timer); resolve();}
      } catch(error){clearTimeout(timer);reject(error);}
    });
    session.sendTurn(session.thread.id,'Inspect the workspace');
  });
  assert.deepEqual(outcomes,['completed','failed','completed']);
  assert.deepEqual(phases.find(([text])=>text==='Checking files'),['Checking files','commentary']);
  assert.deepEqual(phases.find(([text])=>text==='Recovered'),['Recovered','final_answer']);
  await session.dispose();
  console.log('Queued handoff, interrupted stream, tool commentary and recovery passed.');
} finally {
  await rm(dir,{recursive:true,force:true});
}
