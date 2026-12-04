import assert from 'node:assert/strict';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';
import { patchModelStream } from './patch-model-stream.mjs';

const repo = path.resolve(import.meta.dirname, '../..');
const member = 'node_modules/@harness/server/dist/api-runtime.js';
const baseline = await readAsar(process.argv[2] || process.env.CARB_PERFORMANCE_BASELINE_ASAR || path.join(repo, '.build/Carb-5.6.14/resources/app.asar'));
const version = JSON.parse(await readFile(path.join(repo, 'app/asar/package.json'))).version;
const candidate = await readAsar(process.argv[3] || process.env.CARB_TEST_APP_ASAR || path.join(repo, '.build/Carb-' + version + '/resources/app.asar'));
const oldCode = baseline.entries.get(member).toString();
const newCode = candidate.entries.get(member).toString();
assert.equal(newCode, await readFile(path.join(repo, 'app/asar', member), 'utf8'), 'Candidate and source snapshot differ');
assert.notEqual(patchModelStream(oldCode), oldCode, 'Supply a pre-change archive for the comparison');
assert.equal(patchModelStream(newCode), newCode, 'Candidate must contain the streaming patch');
const dir = await mkdtemp(path.join(tmpdir(), 'carb-model-stream-'));

async function loadRuntime(root, archive, runtime) {
  for (const [name, data] of archive.entries) {
    if (!/^node_modules\/(?:@harness\/server|js-yaml|argparse|sax)\//u.test(name)) continue;
    const file = path.join(root, name);
    await mkdir(path.dirname(file), { recursive: true });
    await writeFile(file, name === member ? runtime : data);
  }
  return (await import(pathToFileURL(path.join(root, member)))).createApiRuntime;
}

async function open(create, transport, fetchImpl) {
  const runtime = create({
    resolveConnection: id => ({ apiKey: 'fixture', connection: { id, enabled: true, transport,
      baseUrl: 'http://127.0.0.1:1/v1', defaultModel: 'fixture' } }),
    fetchImpl,
  });
  return (await runtime.start(dir, { connectionId: 'fixture' })).session;
}
function turn(session, observe = () => {}) {
  const events = [];
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => { session.interrupt(); reject(Error('Fixture turn timed out')); }, 10000);
    function listen(event) {
      events.push(event);
      observe(event);
      if (event.type === 'turn.completed') {
        clearTimeout(timeout);
        session.off('event', listen);
        resolve({ status: event.status, events });
      }
    }
    session.on('event', listen);
    session.sendTurn(session.thread.id, 'fixture prompt');
  });
}
const encoder = new TextEncoder();
const sseHeaders = { 'content-type': 'text/event-stream' };
function stream(text, chunkBytes = Infinity) {
  const bytes = encoder.encode(text);
  let offset = 0;
  return new Response(new ReadableStream({
    pull(controller) {
      if (offset === bytes.length) { controller.close(); return; }
      const end = Math.min(offset + chunkBytes, bytes.length);
      controller.enqueue(bytes.subarray(offset, end));
      offset = end;
    },
  }), { headers: sseHeaders });
}
const frame = data => 'data: ' + JSON.stringify(data) + '\r\n\r\n';
const chatText = content => frame({ choices: [{ delta: { content } }] });
function assistantDeltas(events) {
  const message = events.find(e => e.type === 'item.started' && e.item.role === 'assistant');
  return events.filter(e => e.type === 'item.delta' && e.itemId === message.item.id).map(e => e.textDelta);
}

try {
  const Before = await loadRuntime(path.join(dir, 'before'), baseline, oldCode);
  const After = await loadRuntime(path.join(dir, 'after'), candidate, newCode);
  const content = '流式测试🙂';
  const replies = [
    ['openai-compatible', ': ping\r\n\r\n' + chatText(content) + 'data: [DONE]'],
    ['openai-responses', 'event: response.output_text.delta\r\ndata: {\r\ndata: "delta":' + JSON.stringify(content) +
      '}\r\n\r\nevent: response.completed\ndata: {}\n\n'],
    ['anthropic-messages', frame({ type: 'content_block_delta', delta: { type: 'text_delta', text: content } }) +
      'event: message_stop\ndata: {}'],
  ];
  for (const [transport, text] of replies) {
    const session = await open(After, transport, () => stream(text, 1));
    const { events, status } = await turn(session);
    assert.equal(status, 'completed');
    assert.equal(assistantDeltas(events).join(''), content);
    assert.equal(session.snapshot().messages.at(-1).content, content);
    await session.dispose();
  }
  let round = 0;
  const tools = await open(After, 'openai-compatible', (_url, request) => {
    if (++round === 1) return stream(frame({ choices: [{ delta: { tool_calls: [
      { id: 'list', index: 0, function: { name: 'list_directory', arguments: '{"path":' } },
    ] } }] }) + frame({ choices: [{ delta: { tool_calls: [
      { index: 0, function: { arguments: '"."}' } },
    ] }, finish_reason: 'tool_calls' }] }), 7);
    const last = JSON.parse(request.body).messages.at(-1);
    assert.equal(last.tool_call_id, 'list');
    assert.match(last.content, /before/u);
    return Response.json({ choices: [{ message: { content: 'tool done' } }] });
  });
  assert.equal((await turn(tools)).status, 'completed');
  assert.equal(round, 2);
  await tools.dispose();

  let output;
  let abortFetch = false;
  const recovery = await open(After, 'openai-compatible', (_url, { signal }) => {
    if (abortFetch) {
      return new Promise((_resolve, reject) => {
        signal.addEventListener('abort', () => reject(signal.reason), { once: true });
        recovery.interrupt();
      });
    }
    return output();
  });
  output = () => stream(chatText('a') + chatText('b') + 'data: invalid\n\n');
  let result = await turn(recovery);
  assert.equal(result.status, 'failed');
  assert.equal(assistantDeltas(result.events).join(''), 'ab');
  output = () => stream(chatText('incomplete'));
  assert.equal((await turn(recovery)).status, 'failed');
  abortFetch = true;
  assert.equal((await turn(recovery)).status, 'interrupted');
  abortFetch = false;
  // The first delta must reach the listener even if the server holds the rest.
  let wire;
  output = () => new Response(new ReadableStream({
    start(controller) { wire = controller; wire.enqueue(encoder.encode(chatText('first'))); },
  }), { headers: sseHeaders });
  result = await turn(recovery, event => {
    if (event.type === 'item.delta' && event.textDelta === 'first') {
      wire.enqueue(encoder.encode(chatText(' last') + 'data: [DONE]\n\n'));
      wire.close();
    }
  });
  assert.equal(result.status, 'completed');
  assert.equal(assistantDeltas(result.events).join(''), 'first last');
  await recovery.dispose();

  const largeText = 'x'.repeat(1024 * 1024);
  const burst = chatText('a').repeat(4096) + 'data: [DONE]\n\n';
  const large = chatText(largeText) + 'data: [DONE]\n\n';
  const measurements = {};
  for (const [name, factory] of [['before', Before], ['after', After]]) {
    const session = await open(factory, 'openai-compatible', () => output());
    output = () => stream(burst);
    result = await turn(session);
    assert.equal(result.status, 'completed');
    const deltas = assistantDeltas(result.events);
    assert.equal(deltas.join(''), 'a'.repeat(4096));
    if (name === 'after') assert.equal(deltas.length, 2);
    const samples = [];
    for (let i = 0; i < 3; i++) {
      // Start each sample with identical prompt history.
      const largeSession = await open(factory, 'openai-compatible', () => stream(large, 1024));
      const start = performance.now();
      const sample = await turn(largeSession);
      samples.push(performance.now() - start);
      assert.equal(sample.status, 'completed');
      assert.equal(assistantDeltas(sample.events).join(''), largeText);
      await largeSession.dispose();
    }
    await session.dispose();
    measurements[name] = { burstDeltaEvents: deltas.length, fragmented1MiBMedianMs: +samples.sort((a, b) => a - b)[1].toFixed(1) };
  }
  console.log('All transports, split UTF-8 and CRLF, first token, tool results, malformed/truncated stream, cancellation and recovery passed.');
  console.log(JSON.stringify(measurements));
} finally {
  await rm(dir, { recursive: true, force: true });
}
