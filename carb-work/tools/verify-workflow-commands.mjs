import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createHash } from 'node:crypto';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import http from 'node:http';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const repo = path.resolve(import.meta.dirname, '../..');
const version = JSON.parse(await readFile(path.join(repo, 'app/asar/package.json'))).version;
const baseline = path.join(repo, '.build', 'Carb-' + version, 'resources/app.asar');
const candidate = process.argv[2];
const runtimePath = 'node_modules/@harness/server/dist/api-runtime.js';
const snapshotFiles = new Set([runtimePath, 'node_modules/@harness/server/dist/reply-style.js']);
const temp = await mkdtemp(path.join(tmpdir(), 'carb-commands-'));
const root = path.join(temp, 'project');
const requestLatencyMs = 100;

async function loadRuntime(name, archivePath, useSnapshot) {
  const target = path.join(temp, name);
  const { entries } = await readAsar(archivePath);
  for (const [file, contents] of entries) {
    if (!/^node_modules\/(?:@harness\/server|argparse|js-yaml|sax)\//.test(file)) continue;
    const filename = path.join(target, file);
    await mkdir(path.dirname(filename), { recursive: true });
    await writeFile(filename, useSnapshot && snapshotFiles.has(file) ? await readFile(path.join(repo, 'app/asar', file)) : contents);
  }
  return (await import(pathToFileURL(path.join(target, runtimePath)))).createApiRuntime;
}

// Three separate processes, whose inputs depend on outputs of the preceding step.
const shellFixture = `const fs = require('node:fs');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const [kind, action] = process.argv.slice(2);
if (action === 'fail') process.exit(17);
fs.appendFileSync('sequence.txt', action + '\\n');
if (kind === 'page') {
  if (action === 'prepare') fs.writeFileSync('style.css', 'body{color:#24382f}');
  if (action === 'build') {
    const css = fs.readFileSync('style.css','utf8');
    fs.writeFileSync('result.txt','<!doctype html><meta charset=utf-8><style>'+css+'</style><h1>行程手记</h1><p>上海至泉州</p>');
  }
  if (action === 'verify') assert.match(fs.readFileSync('result.txt','utf8'), /<style>body\\{color:#24382f\\}<\\/style><h1>行程手记<\\/h1>/);
} else {
  if (action === 'prepare') fs.writeFileSync('expenses.csv', '交通,42\\n午餐,28\\n');
  if (action === 'build') {
    const total = fs.readFileSync('expenses.csv','utf8').trim().split('\\n').reduce((sum,r) => sum + Number(r.split(',')[1]), 0);
    fs.writeFileSync('result.txt', '本日开支 '+total+' 元');
  }
  if (action === 'verify') assert.equal(fs.readFileSync('result.txt','utf8'), '本日开支 70 元');
}
if (action === 'verify') fs.writeFileSync('verified.txt',createHash('sha256').update(fs.readFileSync('result.txt')).digest('hex'));
`;
let plan;
const modelServer = http.createServer(async (req, res) => {
  try {
    assert.equal(req.method, 'POST');
    assert.equal(req.url, '/v1/chat/completions');
    let body = '';
    for await (const chunk of req) body += chunk;
    const payload = JSON.parse(body);
    const commandTool = payload.tools.find(tool => tool.function.name === 'run_command');
    assert.ok(commandTool);
    if (plan.requireBatch) assert.ok(commandTool.function.parameters.properties.commands, 'new schema must be offered to the model');
    const tools = payload.messages.filter(message => message.role === 'tool');
    plan.lastReceipt = tools.at(-1)?.content;
    const idx = plan.requests++;
    if (plan.latency) await delay(requestLatencyMs);
    assert.ok(idx <= plan.calls.length, 'unexpected extra request');
    const message = idx === plan.calls.length ? { content: 'Done.' } : {
      tool_calls: [{ id: 'step-' + idx, type: 'function', function: { name: 'run_command', arguments: JSON.stringify(plan.calls[idx]) } }],
    };
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ choices: [{ message }] }));
  } catch (error) {
    if (plan) plan.error = error;
    res.writeHead(500).end();
  }
});

const command = (kind, phase) => ['node', 'steps.cjs', kind, phase].join(' ');
async function context(factory, label) {
  const dir = path.join(root, label);
  await mkdir(dir, { recursive: true });
  await writeFile(path.join(dir, 'steps.cjs'), shellFixture);
  const connection = { id: 'local-test', enabled: true, transport: 'openai-compatible',
    baseUrl: 'http://127.0.0.1:' + modelServer.address().port + '/v1', defaultModel: 'fixture' };
  const api = factory({ resolveConnection: () => ({ connection, apiKey: 'loopback-fixture' }) });
  const { session, thread } = await api.start(dir, { connectionId: connection.id, approval: 'ask' });
  return { dir, session, thread };
}

async function run(ctx, calls, { latency = false, onApproval = () => 'approve', requireBatch = true } = {}) {
  const { session, thread } = ctx;
  plan = { calls, latency, requests: 0, requireBatch };
  const approvals = [], started = [];
  const { promise, resolve, reject } = Promise.withResolvers();
  const timer = setTimeout(() => { session.interrupt(); reject(Error('fixture timed out')); }, 12000);
  const listener = event => {
    if (event.type === 'item.started' && event.item.type === 'command') started.push(event.item.command);
    if (event.type === 'approval.requested') {
      approvals.push(event.request.command);
      queueMicrotask(() => {
        try {
          const action = onApproval(approvals.length);
          if (action === 'interrupt') session.interrupt();
          else session.respondToApproval(event.request.id, action);
        } catch (error) { reject(error); }
      });
    }
    if (event.type === 'turn.completed') resolve(event);
  };
  session.on('event', listener);
  const tick = performance.now();
  try {
    session.sendTurn(thread.id, 'Process the synthetic local fixture.');
    const event = await promise;
    if (plan.error) throw plan.error;
    return { event, approvals, started, requests: plan.requests, lastReceipt: plan.lastReceipt,
      wallMs: Math.round(performance.now() - tick) };
  } finally {
    clearTimeout(timer);
    session.off('event', listener);
  }
}

try {
  modelServer.listen(0, '127.0.0.1');
  await once(modelServer, 'listening');
  const [oldFactory, newFactory] = await Promise.all([
    loadRuntime('original', baseline, false), loadRuntime('candidate', candidate || baseline, !candidate),
  ]);
  const results = [];
  for (const kind of ['page', 'expense']) {
    const cmds = ['prepare','build','verify'].map(phase => command(kind, phase));
    const hashes = new Set();
    for (const mode of (kind === 'page' ? ['single','batch'] : ['batch','single'])) {
      const batch = mode === 'batch';
      const ctx = await context(batch ? newFactory : oldFactory, kind + '-' + mode);
      try {
        const measured = await run(ctx, batch ? [{ commands: cmds }] : cmds.map(command => ({ command })),
          { latency: true, requireBatch: batch });
        assert.equal(measured.event.status, 'completed');
        assert.deepEqual(measured.approvals, cmds);
        assert.deepEqual(measured.started, cmds);
        assert.equal(measured.requests, batch ? 2 : 4);
        if (batch) assert.match(measured.lastReceipt, /Step 3\/3: Exit code: 0/);
        assert.equal(await readFile(path.join(ctx.dir,'sequence.txt'),'utf8'), 'prepare\nbuild\nverify\n');
        const hash = createHash('sha256').update(await readFile(path.join(ctx.dir, 'result.txt'))).digest('hex');
        assert.equal(await readFile(path.join(ctx.dir, 'verified.txt'), 'utf8'), hash);
        hashes.add(hash);
        results.push({ kind, mode, requests: measured.requests, approvals: measured.approvals.length, wallMs: measured.wallMs });
      } finally { await ctx.session.dispose(); }
    }
    assert.equal(hashes.size, 1, 'baseline and candidate artifacts must have identical bytes');
  }
  for (const [scenario, secondAction] of [['failure','fail'], ['denial','build'], ['interrupt','build']]) {
    const ctx = await context(newFactory, scenario);
    const cmds = ['prepare', secondAction, 'verify'].map(phase => command('page', phase));
    try {
      const measured = await run(ctx, [{ commands: cmds }], { onApproval: n => n !== 2 || scenario === 'failure' ? 'approve' : scenario === 'denial' ? 'deny' : 'interrupt' });
      assert.deepEqual(measured.approvals, cmds.slice(0,2));
      assert.deepEqual(measured.started, cmds.slice(0,scenario === 'failure' ? 2 : 1));
      assert.equal(measured.event.status, scenario === 'interrupt' ? 'interrupted' : 'completed');
      assert.equal(await readFile(path.join(ctx.dir,'sequence.txt'),'utf8'), 'prepare\n');
      if (scenario !== 'interrupt') {
        assert.equal(measured.event.toolStats.failedToolCalls, 1);
        assert.match(measured.lastReceipt, /Remaining steps not run: 1/);
      } else {
        const next = await run(ctx, []);
        assert.equal(next.event.status, 'completed');
        assert.equal(next.requests, 1);
      }
    } finally { await ctx.session.dispose(); }
  }
  console.log(JSON.stringify({ transport: 'loopback HTTP', requestLatencyMs, results, safeguards: ['ordered approvals','nonzero exit','denial','interrupt and next turn'] }));
} finally {
  modelServer.closeAllConnections();
  await new Promise(resolve => modelServer.close(resolve));
  await rm(temp, { recursive: true, force: true });
}
