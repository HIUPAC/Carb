import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdir, mkdtemp, readFile, realpath, rm, stat, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { pathToFileURL } from 'node:url';
import * as preview from '../../app/asar/dist/carb-viewed-image-preview.mjs';

const work = await mkdtemp(path.join(os.tmpdir(), 'carb-viewed-image-test-'));
const formerHome = process.env.CODEX_HOME;
try {
  const codex = path.join(work, 'provider');
  process.env.CODEX_HOME = codex;
  const sessions = path.join(codex, 'sessions');
  await mkdir(sessions, { recursive: true });
  const sessionId = randomUUID(), threadId = 'external:codex:' + sessionId;
  const itemIds = [randomUUID(), randomUUID()].map(id => 'exec-' + id);
  const file = path.join(sessions, 'rollout-date-' + sessionId + '.jsonl');
  const notCurrent = path.join(work, 'carb-ui-qa.png');
  await writeFile(notCurrent, 'overwritten by the last capture');
  const input = 'image((await tools.view_image({path:"same.png"})).image_url)';
  const header = { type: 'session_meta', payload: { id: sessionId, cwd: work } };
  const rows = [header, { type: 'turn_context', payload: { turn_id: 'turn' } }];
  const contents = itemIds.map((id, n) => {
    const call = 'call_' + n;
    const image = Buffer.from('89504e470d0a1a0a0000000' + n, 'hex');
    const output = [{ type: 'input_image', image_url: 'data:image/png;base64,' + image.toString('base64') }];
    rows.push({ type: 'response_item', payload: { type: 'custom_tool_call', name: 'exec', input, call_id: call } },
      { type: 'event_msg', payload: { type: 'item_completed', turn_id: 'turn', item: { type: 'ImageView', id, path: notCurrent } } },
      { type: 'response_item', payload: { type: 'custom_tool_call_output', output, call_id: call } });
    return image;
  });
  const rollout = rows.map(row => JSON.stringify(row)).join('\n') + '\n';
  await writeFile(file, rollout);
  const db = new DatabaseSync(path.join(work, 'carb.db'));
  db.exec(`CREATE TABLE threads(id TEXT, provider TEXT, provider_session_id TEXT, account_id TEXT);
    CREATE TABLE provider_history(thread_id TEXT, provider TEXT, session_id TEXT, metadata TEXT);
    CREATE TABLE provider_accounts(provider TEXT, id TEXT, home TEXT, managed INTEGER);
    CREATE TABLE events(seq INTEGER PRIMARY KEY,thread_id TEXT,payload TEXT,at INTEGER);
    CREATE TABLE provider_history_events(event_seq INTEGER,active INTEGER);`);
  const thread = db.prepare('INSERT INTO threads VALUES(?,?,?,?)');
  thread.run(threadId,'codex',null,null);
  db.prepare('INSERT INTO provider_history VALUES(?,?,?,?)').run(threadId,'codex',sessionId,JSON.stringify({locator:file}));
  thread.run('carb-native','codex',sessionId,null);
  thread.run('carb-named','codex',sessionId,'second');
  thread.run('wrong-provider','claude-code',sessionId,null);
  const pasted=path.join(work,'pasted-files');
  await mkdir(pasted);
  const stableFile=path.join(pasted,randomUUID()+'-original.png');
  await writeFile(stableFile,'stable');
  const saveEvent = db.prepare('INSERT INTO events(thread_id,payload,at) VALUES(?,?,?)');
  function logged(id,value,at) {
    saveEvent.run('wrong-provider',JSON.stringify({type:'item.completed',item:{
      id,type:'tool_call',status:'completed',text:'image view\n'+path.basename(value),attachments:[value]
    }}),at);
  }
  logged('pasted',stableFile,Date.now());
  logged('old-selection',notCurrent,0);
  logged('recent-selection',notCurrent,Date.now()+10);
  db.prepare('INSERT INTO provider_accounts VALUES(?,?,?,?)').run('codex','second',path.join(work,'other-account'),0);
  const mismatched = randomUUID();
  const wrongFile = path.join(sessions, 'rollout-date-' + mismatched + '.jsonl');
  await writeFile(wrongFile, rollout);
  thread.run('mismatched-header','codex',mismatched,null);
  const external = path.join(work,'untrusted.jsonl');
  await writeFile(external,rollout);
  const externalId = randomUUID();
  thread.run('external-locator','codex',externalId,null);
  db.prepare('INSERT INTO provider_history VALUES(?,?,?,?)').run('external-locator','codex',externalId,JSON.stringify({locator:external}));
  db.close();
  const scheme='carb-attachment', secret = randomBytes(32);
  const main = await readFile(new URL('../../app/asar/dist/main.js',import.meta.url),'utf8');
  const preload = await readFile(new URL('../../app/asar/dist/preload.cjs',import.meta.url),'utf8');
  assert.ok(preload.includes('ipcRenderer.invoke("harness:previewViewedImage",reference,context)'));
  let registered;
  const caller = {};
  const check = sender => { if (sender !== caller) throw Error('foreign renderer'); };
  const start = main.indexOf('ipcMain.handle("harness:previewViewedImage"');
  const end = main.indexOf('ipcMain.handle("harness:revealPath"',start);
  assert.ok(start >= 0 && end > start);
  const handler = main.slice(start,end).replace('await import("./carb-viewed-image-preview.mjs")','preview');
  const confined = async (root,file) => {
    try {
      const rel=path.relative(await realpath(root),await realpath(file));
      if (rel.startsWith('..') || path.isAbsolute(rel) || !(await stat(file)).isFile()) return;
      return realpath(file);
    } catch {}
  };
  const sourceCode=main.slice(main.indexOf('function carbViewedAttachmentSource(){'),main.indexOf('function configureAttachmentPreviews(){'));
  const source=Function('productDataPath','path11','app','pickedImagePaths','confinedFile','previewMedia',
    sourceCode+'return carbViewedAttachmentSource()')(work,path,{getPath:()=>work},
    {resolve: async file => file === notCurrent ? file : undefined},confined,
    file => file.endsWith('.png') ? {mediaType:'image',mimeType:'image/png'} : undefined);
  Function('ipcMain','requireOwnRenderer','preview','productDataPath','ATTACHMENT_PREVIEW_SCHEME',
    'attachmentPreviewSecret','carbViewedAttachmentSource','pickedAttachment',handler)(
    {handle(name,fn){registered=fn}},check,preview,work,scheme,secret,()=>source,file=>({path:file,mediaType:'image'}));
  const request = (reference,context) => registered({sender:caller},reference,context);
  const snapshots = await Promise.all(itemIds.map(itemId => request(notCurrent,{threadId,itemId})));
  assert.ok(snapshots.every(asset => asset?.previewUrl && asset?.mediaType==='image'));
  assert.notEqual(snapshots[0].previewUrl,snapshots[1].previewUrl);
  const fetchImage = (url,key=secret,method='GET') => preview.viewedSnapshotResponse(new Request(url,{method}),work,scheme,key,source);
  for (let i=0; i<2; i++) {
    const response=await fetchImage(snapshots[i].previewUrl);
    assert.equal(response.status,200); assert.equal(response.headers.get('Content-Type'),'image/png');
    assert.deepEqual(Buffer.from(await response.arrayBuffer()),contents[i]);
  }
  const url = snapshots[0].previewUrl;
  assert.equal((await fetchImage(url,randomBytes(32))).status,404);
  assert.equal((await fetchImage(url+'?other')).status,404);
  assert.equal((await fetchImage(url.replace(/\/[\w-]{43}\//,'/'+'0'.repeat(43)+'/'))).status,404);
  assert.equal((await fetchImage(url,secret,'HEAD')).body,null);
  assert.equal(await request(notCurrent,{threadId,itemId:'missing'}),undefined);
  assert.equal((await request('different.png',{threadId:'wrong-provider',itemId:'pasted'})).path,await realpath(stableFile));
  assert.equal(await request(stableFile,{threadId,itemId:'pasted'}),undefined);
  assert.equal(await request(notCurrent,{threadId:'wrong-provider',itemId:'old-selection'}),undefined);
  const liveFallback=await request('different.png',{threadId:'wrong-provider',itemId:'recent-selection'});
  assert.equal(liveFallback.path,notCurrent);
  assert.equal(await (await fetchImage(liveFallback.previewUrl)).text(),'overwritten by the last capture');
  await writeFile(notCurrent,'subsequent image bytes');
  assert.equal((await fetchImage(liveFallback.previewUrl)).status,404);
  for (const id of ['no-such-thread','external-locator','mismatched-header','carb-named','wrong-provider','../escape']) {
    assert.equal(await request(notCurrent,{threadId:id,itemId:itemIds[0]}),undefined,id);
  }
  assert.ok((await request('same.png',{threadId:'carb-native',itemId:itemIds[0]})).previewUrl);
  await assert.rejects(registered({sender:{}},notCurrent),/foreign renderer/);
  assert.equal((await request(pathToFileURL(notCurrent).href)).path,notCurrent);
  const pastedFile=path.join(pasted,'pasted.png');
  await writeFile(pastedFile,'example');
  assert.equal((await request('pasted.png')).path,await realpath(pastedFile));
  assert.equal((await request(pathToFileURL(pastedFile).href)).path,await realpath(pastedFile));
  assert.equal(await request('../pasted.png'),undefined);
  assert.equal(await request(path.join(work,'untrusted.jsonl')),undefined);
  assert.equal(await request('file://attacker.example/photo.png'),undefined);
  console.log('Viewed-image bridge: distinct immutable results for reused paths, native/imported history, scoped authorization, signatures, HEAD, picker and paste compatibility passed.');
} finally {
  if (formerHome===undefined) delete process.env.CODEX_HOME; else process.env.CODEX_HOME=formerHome;
  await rm(work,{recursive:true,force:true});
}
