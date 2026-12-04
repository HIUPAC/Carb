import assert from 'node:assert/strict';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';
import { patchApiTurnTiming } from './patch-api-turn-timing.mjs';

const repo = path.resolve(import.meta.dirname, '../..');
const runtimePath = 'node_modules/@harness/server/dist/api-runtime.js';
const prefix = '[api-timing] ';

test('the API runtime logs numeric per-turn timing on success, provider failure and cancellation', { timeout: 20000 }, async t => {
  const version = JSON.parse(await readFile(path.join(repo, 'app/asar/package.json'))).version;
  const source = await readFile(path.join(repo, 'app/asar', runtimePath), 'utf8');
  assert.equal(patchApiTurnTiming(source), source, 'snapshot should already include the maintenance patch');
  const archivePath = process.argv[2] || path.join(repo, '.build', 'Carb-' + version, 'resources/app.asar');
  const { entries } = await readAsar(archivePath);
  const dir = await mkdtemp(path.join(tmpdir(), 'carb-api-timing-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  for (const [name, bytes] of entries) {
    if (!/^node_modules\/(?:@harness\/server|argparse|js-yaml|sax)\//.test(name)) continue;
    const target = path.join(dir, name);
    await mkdir(path.dirname(target), { recursive: true });
    let contents = bytes;
    if (name === runtimePath) {
      const patched = patchApiTurnTiming(bytes.toString('utf8'));
      assert.equal(patchApiTurnTiming(patched), patched, 'patch must be idempotent');
      if (process.argv[2]) assert.equal(bytes.toString('utf8'), patched, 'specified candidate must contain timing');
      contents = patched;
    }
    await writeFile(target, contents);
  }
  const { createApiRuntime } = await import(pathToFileURL(path.join(dir, runtimePath)));
  const logs = [];
  let clock = 0;
  t.mock.method(performance, 'now', () => clock);
  let fetchImpl;
  let throwOnSummary = false;
  const api = createApiRuntime({
    resolveConnection: () => ({ connection: { id: 'fixture', enabled: true, transport: 'openai-compatible',
      baseUrl: 'http://127.0.0.1:1/v1', defaultModel: 'fixture' }, apiKey: 'fixture' }),
    fetchImpl: (...args) => fetchImpl(...args),
    onLog(line) {
      if (!line.startsWith(prefix)) return;
      logs.push(JSON.parse(line.slice(prefix.length)));
      if (throwOnSummary) throw Error('diagnostic sink temporarily unavailable');
    },
  });
  const { session, thread } = await api.start(dir, { connectionId: 'fixture' });
  t.after(() => session.dispose());
  function runTurn() {
    return new Promise(resolve => {
      const finish = event => {
        if (event.type === 'turn.completed') {
          session.off('event', finish);
          resolve(event.status);
        }
      };
      session.on('event', finish);
      session.sendTurn(thread.id, 'Private fixture text');
    });
  }
  function reply(message) {
    return new Response(JSON.stringify({ choices: [{ message }] }), { headers: { 'content-type': 'application/json' } });
  }
  session.on('event', event => {
    if (event.type === 'user_input.requested') {
      clock += 95;
      session.respondToUserInput(event.request.id, { color: ['A'] });
    }
  });
  const replies = [
    { tool_calls: [{ id: 'x', type: 'function', function: { name: 'request_user_input',
      arguments: JSON.stringify({ questions: [{ id: 'color', question: 'Choose?', options: [{ label: 'A' }, { label: 'B' }] }] }) } }] },
    { content: 'Done.' },
  ];
  fetchImpl = () => { clock += 5; return reply(replies.shift()); };
  assert.equal(await runTurn(), 'completed');
  assert.deepEqual(logs[0], { providerRequests: 2, providerMs: 10, otherMs: 95, totalMs: 105 });
  fetchImpl = () => { clock += 7; throw Error('offline fixture'); };
  assert.equal(await runTurn(), 'failed');
  assert.deepEqual(logs[1], { providerRequests: 1, providerMs: 7, otherMs: 0, totalMs: 7 });
  fetchImpl = (_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true });
    clock += 11;
    session.interrupt();
  });
  assert.equal(await runTurn(), 'interrupted');
  assert.deepEqual(logs[2], { providerRequests: 1, providerMs: 11, otherMs: 0, totalMs: 11 });
  throwOnSummary = true;
  fetchImpl = () => reply({ content: 'Done.' });
  assert.equal(await runTurn(), 'completed');
  assert.equal(logs.length, 4, 'exactly one summary should be emitted for each turn');
});
