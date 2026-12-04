import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { PassThrough } from 'node:stream';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const root = path.resolve(import.meta.dirname, '../..');
const temp = await mkdtemp(path.join(os.tmpdir(), 'carb-workflow-'));
const ignored = ['remoteControl/status/changed', 'thread/status/changed', 'account/updated', 'configWarning', 'item/plan/delta'];

async function checkProtocol(CodexAdapter, strict) {
    const child = new EventEmitter();
    const calls = [];
    const events = [];
    let suppressed = [];
    let wireDeltas = 0;
    const emitFrame = obj => child.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...obj }) + '\n');
    child.stdin = new PassThrough();
    child.stdout = new PassThrough();
    child.stderr = new PassThrough();
    child.kill = () => {
        child.exitCode = 0;
        child.emit('close', 0);
    };
    child.stdin.on('data', chunk => {
        const { id, method, params } = JSON.parse(chunk.toString());
        if (id === undefined) return;
        calls.push({ method, params });
        let result = {};
        if (method === 'initialize') {
            assert.equal(params.capabilities.experimentalApi, true);
            const optOut = params.capabilities.optOutNotificationMethods;
            if (optOut) {
                assert.deepEqual(optOut.toSorted(), ignored.toSorted());
                if (strict) {
                    emitFrame({ id, error: { code: -32602, message: 'unknown capability' } });
                    return;
                }
                suppressed = optOut;
            }
        } else if (method === 'thread/resume') {
            assert.equal(params.excludeTurns, true);
            result = { thread: { id: 'owned', createdAt: 1 }, model: 'fixture' };
        } else if (method === 'turn/start') {
            assert.equal(params.approvalPolicy, 'untrusted');
            assert.deepEqual(params.sandboxPolicy, { type: 'readOnly', networkAccess: false });
            const event = { threadId: 'owned', turnId: 'turn', itemId: 'plan', delta: 'x' };
            if (!suppressed.includes('item/plan/delta')) {
                for (let i = 0; i < 100; ++i) {
                    emitFrame({ method: 'item/plan/delta', params: event });
                    wireDeltas++;
                }
            }
            emitFrame({ method: 'item/agentMessage/delta', params: { ...event, itemId: 'message', delta: 'hello' } });
            result = { turn: { id: 'turn' } };
        } else if (method === 'turn/interrupt') {
            assert.deepEqual(params, { threadId: 'owned', turnId: 'turn' });
            emitFrame({ method: 'turn/completed', params: { threadId: 'owned', turn: { id: 'turn', status: 'interrupted' } } });
        }
        emitFrame({ id, result });
    });
    const adapter = new CodexAdapter({ spawn: () => child });
    adapter.on('event', event => events.push(event));
    try {
        await Promise.all([adapter.start(), adapter.start()]);
        await adapter.resumeThread('owned', temp, { approval: 'ask' });
        assert.equal(await adapter.sendTurn('owned', 'daily task'), 'turn');
        await adapter.interrupt('owned');
        assert.deepEqual(calls.map(call => call.method), [...Array(strict ? 2 : 1).fill('initialize'), 'thread/resume', 'turn/start', 'turn/interrupt']);
        assert.deepEqual(events.map(e => e.type), ['item.delta', 'turn.completed']);
        assert.equal(events[0].textDelta, 'hello');
        assert.equal(events[1].status, 'interrupted');
        assert.equal(wireDeltas, strict ? 100 : 0);
    } finally {
        await adapter.dispose();
    }
}

try {
    const { version } = JSON.parse(await readFile(path.join(root, 'app/asar/package.json')));
    const archive = process.env.CARB_TEST_APP_ASAR ?? path.join(root, '.build/Carb-' + version, 'resources/app.asar');
    const { entries } = await readAsar(archive);
    for (const [name, bytes] of entries) {
        if (!name.startsWith('node_modules/zod/')) continue;
        const dest = path.join(temp, name);
        await mkdir(path.dirname(dest), { recursive: true });
        await writeFile(dest, bytes);
    }
    await cp(path.join(root, 'app/asar/node_modules/@harness'), path.join(temp, 'node_modules/@harness'), { recursive: true });
    const { CodexAdapter } = await import(pathToFileURL(path.join(temp, 'node_modules/@harness/adapter-codex/dist/adapter.js')));
    await checkProtocol(CodexAdapter, false);
    await checkProtocol(CodexAdapter, true);
    console.log('Codex handshake: 100 ignored fixture updates reduced to 0 on native opt-out; strict peer fallback, resume, read-only turn and interrupt verified.');
} finally {
    await rm(temp, { recursive: true, force: true });
}
