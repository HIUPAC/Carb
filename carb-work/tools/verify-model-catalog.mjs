import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { createInterface } from 'node:readline';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const root = path.resolve(import.meta.dirname, '../..');
const version = JSON.parse(await fs.readFile(path.join(root, 'app/asar/package.json'), 'utf8')).version;
const archive = await readAsar(process.env.CARB_QA_ASAR ?? path.join(root, '.build/Carb-' + version + '/resources/app.asar'));
const temp = await fs.mkdtemp(path.join(os.tmpdir(), 'carb-catalog-'));
const load = name => import(pathToFileURL(path.join(temp, 'node_modules/@harness', name)).href);
try {
  // The source snapshot supplies first-party JS. The actual package supplies its pinned third-party dependencies.
  for (const [name, bytes] of archive.entries) {
    if (!name.startsWith('node_modules/')) continue;
    const dest = path.join(temp, name);
    await fs.mkdir(path.dirname(dest), { recursive: true });
    await fs.writeFile(dest, bytes);
  }
  await fs.cp(path.join(root, 'app/asar/node_modules/@harness'), path.join(temp, 'node_modules/@harness'), { recursive: true });
  const { ModelConnectionService, discoverConnectionModels } = await load('server/dist/model-connections.js');
  const { ModelListCache } = await load('server/dist/model-list-cache.js');
  const { CodexAdapter } = await load('adapter-codex/dist/adapter.js');
  const { methods } = await load('contracts/dist/protocol.js');
  assert.equal(methods['models.list'].params.parse({ provider: 'codex', refresh: true }).refresh, true);
  assert.deepEqual(methods['connections.models'].params.parse({ connectionId: 'a', preferCached: true }),
    { connectionId: 'a', preferCached: true });
  let secret = 'fixture-key';
  const connection = { id:'a', baseUrl:'https://example.test/v1', preset:'custom', transport:'openai-compatible' };
  const service = new ModelConnectionService({});
  service.resolveForRuntime = () => ({ ...connection, apiKey:secret });
  const requests = [];
  const api = async (url, options) => {
    assert.equal(url.origin, 'https://example.test');
    assert.equal(options.headers.authorization, 'Bearer fixture-key');
    requests.push(url.href);
    return Response.json(url.searchParams.has('after')
      ? { data: [{ id:'future-chat' }, { id:'alias' }, { id:'disabled', available:false }] }
      : { data:[{ id:'alias' }], last_id:'cursor1', has_more:true });
  };
  const [first, second] = await Promise.all([service.models('a',api), service.models('a',api)]);
  assert.deepEqual(first, second);
  assert.deepEqual(first.models.map(m=>m.id), ['alias','future-chat']);
  assert.equal(requests.length, 2);
  const http = status => async () => new Response(null, { status });
  assert.deepEqual(await service.models('a', http(403), true), first);
  assert.equal((await service.models('a',http(503))).stale, true);
  assert.equal((await service.models('a',http(503),true)).stale, true);
  secret = 'another-account-key';
  await assert.rejects(service.models('a',http(503),true), /503/);
  secret = 'fixture-key';
  await service.models('a',api);
  await assert.rejects(service.models('a',http(403)), /403/);
  await assert.rejects(service.models('a',http(503)), /503/);
  for (const preferCached of [false, true]) {
    const picker = new ModelConnectionService({});
    picker.resolveForRuntime = service.resolveForRuntime;
    const before = requests.length;
    for (let open = 0; open < 6; open++) await picker.models('a', api, preferCached);
    assert.equal(requests.length - before, preferCached ? 2 : 12);
  }
  console.log('Six catalog reads from cold, two pages per catalog: 12 provider GETs live, 2 with the picker cache.');

  await service.models('a', api, true);
  const realNow = Date.now;
  try {
    const expired = realNow() + 60_001;
    Date.now = () => expired;
    const before = requests.length;
    assert.deepEqual(await service.models('a', api, true), first);
    assert.equal(requests.length - before, 2, 'An expired catalog is fetched again.');
  } finally { Date.now = realNow; }

  let finishOld;
  const oldRequest = service.models('a', () => new Promise(resolve => { finishOld = resolve; }));
  const joined = service.models('a', http(404), true);
  secret = 'rotated-during-refresh';
  const rotated = await service.models('a', async () => Response.json({ data: ['rotated'] }), true);
  finishOld(Response.json({ data: ['old'] }));
  await Promise.all([assert.rejects(oldRequest, /connection changed/), assert.rejects(joined, /connection changed/)]);
  assert.deepEqual(await service.models('a', http(404), true), rotated);
  await assert.rejects(service.models('other-connection', http(403), true), /403/);

  let records = [{ ...connection, enabled: true, displayName: 'Fixture', credentialRef: path.basename(temp) }];
  const edited = new ModelConnectionService({
    modelConnections: () => records,
    updateModelConnections: value => { records = value; },
  });
  edited.resolveForRuntime = () => ({ ...records[0], apiKey: 'fixture-key' });
  const waiting = edited.models('a', () => new Promise(resolve => { finishOld = resolve; }), true);
  edited.upsert({ ...records[0], baseUrl: 'https://example.test/next/v1' });
  finishOld(Response.json({ data: ['before-edit'] }));
  await assert.rejects(waiting, /connection changed/);
  const afterEdit = await edited.models('a', async url => {
    assert.equal(url.href, 'https://example.test/next/v1/models');
    return Response.json({ data: ['after-edit'] });
  }, true);
  assert.equal(afterEdit.models[0].id, 'after-edit');
  const saved = await discoverConnectionModels({ ...connection, preset:'openrouter',baseUrl:'https://openrouter.ai/api/v1' }, 'fixture', async url => {
    assert.equal(url.href,'https://openrouter.ai/api/v1/models/user');
    return Response.json({data:[]});
  });
  assert.deepEqual(saved.models, []);
  const cache = new ModelListCache({ list: async (_p,_a,options) => [options.refresh ? 'new' : 'old'] });
  assert.deepEqual(await cache.list('codex'), ['old']);
  assert.deepEqual(await cache.list('codex',undefined,true), ['new']);
  assert.deepEqual(await cache.list('codex'), ['new']);
  cache.forgetProvider('codex');
  assert.equal(cache.peek('codex'), undefined);
  let finish;
  const switched = new ModelListCache({ list: () => new Promise(resolve => { finish = resolve; }) });
  const old = switched.list('codex');
  await Promise.resolve();
  switched.forgetProvider('codex');
  finish(['old-account-id']);
  await assert.rejects(old,/source changed/);
  cache.dispose(); switched.dispose();

  const fixture = path.join(temp, 'fixture.cjs');
  await fs.writeFile(fixture, `
    const rl = require('node:readline').createInterface({ input:process.stdin });
    function model(id, hidden=false) { return { id,displayName:id,isDefault:false,hidden }; }
    rl.on('line', line => {
      const q=JSON.parse(line); if (!q.id && q.id!==0) return;
      let result={};
      if (q.method==='model/list') result=q.params.cursor==='second'
        ? { data:[model('future-cli'),model('gpt-5.2')], nextCursor:null }
        : { data:[model('gpt-5.2'),model('hidden',true)], nextCursor:'second' };
      process.stdout.write(JSON.stringify({jsonrpc:'2.0',id:q.id,result})+'\\n');
    });`);
  const adapter = new CodexAdapter({ spawn: () => spawn(process.execPath, [fixture], { stdio:'pipe', windowsHide:true }) });
  try { await adapter.start(); assert.deepEqual((await adapter.listModels()).map(model => model.id), ['gpt-5.2','future-cli']); }
  finally { await adapter.dispose(); }
  if (process.argv.includes('--live-codex')) {
    const { resolveCodexRuntime, codexAppServerSpawner } = await load('proc/dist/carb-codex-runtime.js');
    const runtime = await resolveCodexRuntime();
    assert(runtime);
    console.log('Selected runtime: ' + runtime.version + ' (' + (runtime.packaged ? 'OpenAI Windows package' : 'standalone CLI') + ')');
    const spawnCli = await codexAppServerSpawner();
    const replies = new Map();
    const observeSpawn = (...args) => {
      const child = spawnCli(...args);
      createInterface({ input: child.stdout }).on('line', line => {
        const result = JSON.parse(line).result;
        if (result?.thread?.id && result.model) replies.set(result.thread.id, result.model);
        const page = result?.data;
        if (Array.isArray(page)) console.log('Raw Codex catalog order: ' + page.filter(row => !row.hidden).map(row => row.id).join(', '));
      });
      return child;
    };
    const live = new CodexAdapter({ spawn: observeSpawn });
    try {
      await live.start();
      const models = await live.listModels();
      assert(models.length > 0 && models.every(model => model.id && model.displayName));
      console.log('Carb picker order (' + models.length + ' visible): ' + models.map(row => row.id).join(', '));
      const session = new CodexAdapter({ spawn: observeSpawn });
      try {
        await session.start();
        for (const selected of models.slice(0, 2)) {
          const thread = await session.startThread(temp, { model: selected.id, ephemeral: true });
          assert.equal(replies.get(thread.id), selected.id);
          console.log('Independent session confirmed ' + replies.get(thread.id) + ' in ephemeral thread/start.');
        }
      } finally { await session.dispose(); }
      const normal = new CodexAdapter();
      try { await normal.start(); assert.deepEqual((await normal.listModels()).map(m=>m.id), models.map(m=>m.id)); }
      finally { await normal.dispose(); }
    } finally { await live.dispose(); }
  }
  console.log('Verified catalog pagination, custom IDs, explicit refresh, scoped transient fallback, account changes and current Codex adapter.');
} finally {
  assert.equal(path.dirname(temp), os.tmpdir());
  await fs.rm(temp, { recursive: true, force: true, maxRetries: 5 });
}
