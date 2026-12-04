import assert from 'node:assert/strict';
import { cp, mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { performance } from 'node:perf_hooks';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';
import { patchApiReads } from './patch-api-reads.mjs';
import { verifyApiExactEdits } from './verify-api-exact-edits.mjs';

// Pass a pre-change release archive for the comparison; an optional second
// archive exercises a packaged candidate instead of the maintained snapshot.
const repo = fileURLToPath(new URL('../../', import.meta.url));
const member = 'node_modules/@harness/server/dist/api-runtime.js';
const source = await readAsar(process.argv[2]);
const candidate = process.argv[3] ? await readAsar(process.argv[3]) : undefined;
const oldCode = source.entries.get(member).toString();
const newCode = candidate?.entries.get(member)?.toString() ?? await readFile(path.join(repo, 'app/asar', member), 'utf8');
assert(!oldCode.includes("name: 'read_files'"), 'First archive must predate batch reads.');
assert.equal(patchApiReads(patchApiReads(oldCode)), patchApiReads(oldCode));
assert.equal(patchApiReads(newCode), newCode);
const dir = await mkdtemp(path.join(tmpdir(), 'carb-read-batches-'));
const workspace = path.join(dir, 'project');
const delayMs = 75;

function call(name, args, id) {
  return { id, type: 'function', function: { name, arguments: JSON.stringify(args) } };
}
function reply(calls) {
  const message = calls ? { content: '', tool_calls: calls } : { content: 'Done' };
  return Response.json({ choices: [{ message, finish_reason: calls ? 'tool_calls' : 'stop' }] });
}
async function run(Session, fetchReply, onEvent = () => {}, attachments = [], options = {}) {
  const requests = [];
  const events = [];
  const { transport = 'openai-compatible', ...sessionOptions } = options;
  const session = new Session({
    connection: { id: 'local', baseUrl: 'http://127.0.0.1:1/v1', transport, defaultModel: 'fallback' },
    apiKey: 'fixture',
    workspacePath: workspace,
    options: { model: 'chosen', effort: 'high', approval: 'ask', ...sessionOptions },
    fetchImpl: async (_url, options) => {
      const body = JSON.parse(options.body);
      requests.push(body);
      assert.equal(body.model, 'chosen');
      assert.equal(body.reasoning_effort ?? body.reasoning?.effort ?? body.output_config?.effort, 'high');
      return fetchReply(body, requests.length);
    },
  });
  const start = performance.now();
  let timer;
  try {
    const terminal = await new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(Error('Timed out waiting for the API turn')), 5000);
      session.on('event', event => {
        events.push(event);
        onEvent(event, session);
        if (event.type === 'turn.completed') resolve(event);
      });
      session.sendTurn(session.thread.id, 'Review the requested project files.', attachments);
    });
    return { ms: performance.now() - start, terminal, requests, events, messages: session.snapshot().messages };
  } finally {
    clearTimeout(timer);
    await session.dispose();
  }
}
function results(turn) { return turn.messages.filter(m => m.role === 'tool'); }

try {
  for (const [root, release] of [[dir, source], [path.join(dir, 'candidate'), candidate]]) {
    if (!release) continue;
    for (const [name, data] of release.entries) {
      if (!/^node_modules\/(?:@harness\/server|js-yaml|argparse|sax)\//u.test(name)) continue;
      const file = path.join(root, name);
      await mkdir(path.dirname(file), { recursive: true });
      await writeFile(file, data);
    }
  }
  if (!candidate) {
    const server = 'node_modules/@harness/server';
    await cp(path.join(repo, 'app/asar', server), path.join(dir, 'candidate', server), { recursive: true });
  }
  const Before = (await import(pathToFileURL(path.join(dir, member)))).OpenAiCompatibleSession;
  const After = (await import(pathToFileURL(path.join(dir, 'candidate', member)))).OpenAiCompatibleSession;
  await mkdir(workspace);
  const cases = {
    'website HTML/CSS/JS': ['home.html', 'theme.css', 'navigation.js'],
    'daily notes comparison': ['meeting.md', 'tasks.md', 'budget.csv', 'handover.txt'],
  };
  const files = Object.values(cases).flat();
  await Promise.all(files.map(name => writeFile(path.join(workspace, name), 'fixture for ' + name)));

  for (const [name, paths] of Object.entries(cases)) {
    const compare = async Session => run(Session, async (body, round) => {
      // A compatible provider that selects at most one tool per inference.
      // Choose a batched read when advertised and individual reads otherwise.
      await delay(delayMs);
      const hasBatch = body.tools.some(t => t.function.name === 'read_files');
      if (hasBatch) return reply(round === 1 ? [call('read_files', { paths }, 'batch')] : undefined);
      return reply(round <= paths.length ? [call('read_file', { path: paths[round - 1] }, 'file' + round)] : undefined);
    });
    const rounds = [];
    for (let trial = 0; trial < 3; trial++) {
      const before = await compare(Before);
      const after = await compare(After);
      for (const turn of [before, after]) {
        assert.equal(turn.terminal.status, 'completed');
        const text = results(turn).map(m => m.content).join('\n');
        for (const file of paths) assert(text.includes('fixture for ' + file));
      }
      assert.equal(before.requests.length, paths.length + 1);
      assert.equal(after.requests.length, 2);
      rounds.push([before.ms, after.ms]);
    }
    const median = index => Math.round(rounds.map(pair => pair[index]).sort((a, b) => a - b)[1]);
    console.log(`${name}: requests ${paths.length + 1} -> 2, median ${median(0)} -> ${median(1)} ms (three runs, simulated ${delayMs} ms/request, real local file I/O)`);
  }

  const mixed = [
    ...Array.from({ length: 6 }, (_, i) => call('read_file', { path: files[i] }, 'read' + i)),
    call('list_directory', { path: '.' }, 'list'),
    call('write_file', { path: files[0], content: 'changed' }, 'write'),
    call('read_file', { path: files[0] }, 'after'),
  ];
  const peaks = [];
  for (const Session of [Before, After]) {
    await writeFile(path.join(workspace, files[0]), 'unchanged');
    let active = 0, peak = 0, approvals = 0;
    const batch = await run(Session, (_, round) => reply(round === 1 ? mixed : undefined), (event, session) => {
      if (event.type === 'approval.requested') {
        approvals++;
        assert.equal(active, 0, 'Earlier reads must finish before requesting approval');
        queueMicrotask(() => session.respondToApproval(event.request.id, 'approve'));
      }
      if (event.item?.type === 'tool_call' && ['read_file','list_directory'].includes(event.item.text?.split(':')[0])) {
        active += event.type === 'item.started' ? 1 : -1;
        peak = Math.max(peak, active);
      }
    });
    assert.equal(batch.terminal.status, 'completed');
    assert.equal(approvals, 1);
    assert.equal(active, 0);
    assert.deepEqual(results(batch).map(m => m.tool_call_id), mixed.map(t => t.id));
    assert.equal(results(batch)[0].content, 'unchanged');
    assert.equal(results(batch).at(-1).content, 'changed');
    peaks.push(peak);
  }
  assert.deepEqual(peaks, [1, 4]);

  const ext = path.join(dir, 'attached.md');
  const denied = path.join(dir, 'unattached.md');
  const long = 'line\n' + '长😀'.repeat(9000);
  await Promise.all([writeFile(ext, 'explicit attachment'), writeFile(denied, 'private fixture'), writeFile(path.join(workspace, 'long.txt'), long)]);
  const partial = await run(After, (body, round) => {
    if (round === 1) return reply([call('read_files', { paths: ['long.txt', ext, denied, 'absent.txt'] }, 'partial')]);
    if (round === 2) {
      const text = body.messages.at(-1).content;
      assert(text.includes('explicit attachment') && !text.includes('private fixture'));
      assert(text.includes('[4]') && text.length <= 16000 && text.match(/Tool error:/gu)?.length === 2);
      const cursor = /start_line (\d+), start_column (\d+)/u.exec(text);
      assert(cursor);
      return reply([call('read_file', { path: 'long.txt', start_line: +cursor[1], start_column: +cursor[2] }, 'continue')]);
    }
    return reply();
  }, undefined, [ext]);
  assert.equal(partial.terminal.status, 'completed');
  assert.equal(results(partial).length, 2);
  assert.equal(partial.terminal.toolStats.failedToolCalls, 1);
  const firstPage = results(partial)[0].content.split('\n\n[More text:')[0].split('\n').slice(1).join('\n');
  const nextPage = results(partial)[1].content.split('\n\n[More text:')[0];
  assert(long.startsWith(firstPage + nextPage));

  const stopCalls = [call('read_file', { path: files[0] }, 'r'), call('write_file', { path: files[0], content: 'unexpected' }, 'w')];
  const cancelled = await run(After, () => reply(stopCalls), (event, session) => {
    if (event.type === 'approval.requested') queueMicrotask(() => session.interrupt());
  });
  assert.equal(cancelled.terminal.status, 'interrupted');
  assert.deepEqual(results(cancelled).map(m => m.tool_call_id), ['r','w']);
  assert.equal(await readFile(path.join(workspace, files[0]), 'utf8'), 'changed');
  const plain = await run(After, () => reply());
  assert.equal(plain.requests.length, 1);
  assert.equal(plain.terminal.status, 'completed');
  console.log('Verified ordered receipts, file-write barrier and approval, interrupt, partial errors, confinement, attachment access, paging and model controls. Concurrent read peak 1 -> 4; plain answer remains one request.');
  await verifyApiExactEdits({ Before, After, run, reply, call, results, repo, workspace, oldCode, newCode });
  for (const transport of ['openai-responses', 'anthropic-messages']) {
    const target = 'transport.md';
    await writeFile(path.join(workspace, target), 'old text');
    const flow = await run(After, (body, round) => {
      for (const name of ['read_files', 'edit_file']) assert(body.tools.some(t => t.name === name));
      const name = round === 1 ? 'edit_file' : 'read_files';
      const args = round === 1 ? { path: target, old_text: 'old', new_text: 'new' } : { paths: [target] };
      if (transport === 'openai-responses') {
        if (round > 1) assert.equal(body.input.at(-1).type, 'function_call_output');
        const output = round <= 2
          ? [{ type: 'function_call', call_id: 'call-' + round, name, arguments: JSON.stringify(args) }]
          : [{ type: 'message', content: [{ type: 'output_text', text: 'Done' }] }];
        return Response.json({ output });
      }
      if (round > 1) assert.equal(body.messages.at(-1).content[0].type, 'tool_result');
      const content = round <= 2
        ? [{ type: 'tool_use', id: 'call-' + round, name, input: args }]
        : [{ type: 'text', text: 'Done' }];
      return Response.json({ type: 'message', content });
    }, undefined, [], { transport, approval: 'auto' });
    assert.equal(flow.terminal.status, 'completed');
    assert.equal(flow.terminal.toolStats.failedToolCalls, 0);
    assert.match(results(flow)[1].content, /new text/u);
  }
  console.log('Also verified edit/read tool schemas, receipts and selected effort for Responses and Anthropic Messages.');
} finally {
  await rm(dir, { recursive: true, force: true });
}
