import assert from 'node:assert/strict';
import { access, cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const repo = path.resolve(import.meta.dirname, '../..');
const resources = path.join(repo, 'app/resources/default-skills');
const { version } = JSON.parse(await readFile(path.join(repo, 'app/asar/package.json')));
const archive = process.env.CARB_TEST_APP_ASAR || path.join(repo, '.build', 'Carb-' + version, 'resources/app.asar');
const hasPayload = await access(archive).then(() => true, () => false);

test('normal chats load computer-use and an API model can run it only with the selected approval mode', {
    skip: process.platform !== 'win32' || (!hasPayload && 'Requires the extracted Windows release or CARB_TEST_APP_ASAR'),
    timeout: 60000,
}, async t => {
    const temp = await mkdtemp(path.join(os.tmpdir(), 'carb-computer-session-'));
    t.after(() => rm(temp, { recursive: true, force: true }));
    const { entries } = await readAsar(archive);
    const directories = new Set();
    for (const [name, bytes] of entries) {
        if (!name.startsWith('node_modules/')) continue;
        const file = path.join(temp, name), dir = path.dirname(file);
        if (!directories.has(dir)) { await mkdir(dir, { recursive: true }); directories.add(dir); }
        await writeFile(file, bytes);
    }
    const server = 'node_modules/@harness/server/dist';
    await cp(path.join(repo, 'app/asar', server), path.join(temp, server), { recursive: true });
    const { Orchestrator } = await import(pathToFileURL(path.join(temp, server, 'orchestrator.js')));
    const { Store } = await import(pathToFileURL(path.join(temp, server, 'store.js')));
    const store = new Store(':memory:');
    const project = path.join(temp, 'workspace');
    await mkdir(project);
    for (const [key, value] of Object.entries({ HARNESS_DEFAULT_SKILLS_DIR: resources, CARB_GLOBAL_SKILLS_DIR: path.join(temp, 'skills'), HARNESS_DATA_DIR: temp, HARNESS_CONFIG_DIR: temp })) {
        const previous = process.env[key];
        process.env[key] = value;
        t.after(() => { if (previous === undefined) delete process.env[key]; else process.env[key] = previous; });
    }
    const model = { id: 'studio-test', enabled: true, transport: 'openai-compatible', baseUrl: 'http://127.0.0.1:1/v1', defaultModel: 'fixture' };
    const records = [];
    let answer = 'deny', complete;
    const handlers = { defaultSkillsRoot: resources, onLog() {}, onEvent(threadId, event) {
        records.push(event);
        if (event.type === 'approval.requested') queueMicrotask(() => app.respondToApproval(threadId, event.request.id, answer));
        if (event.type === 'turn.completed') complete(event);
    } };
    const app = new Orchestrator(store, { ...handlers, resolveModelConnection: () => ({ connection: model, apiKey: 'fixture' }) });
    try {
        const helperCommand = 'powershell.exe -NoProfile -NonInteractive -File "%HARNESS_DEFAULT_SKILLS_DIR%\\skills\\computer-use\\scripts\\window.ps1" -Action Windows -ProcessName CarbFixtureAbsent';
        let step = 0;
        const results = [];
        t.mock.method(globalThis, 'fetch', async (url, options) => {
            assert.equal(new URL(url).hostname, '127.0.0.1');
            const body = JSON.parse(options.body);
            assert.ok(body.messages.some(m => m.role === 'system' && m.content.includes('computer-use') && m.content.includes(resources)));
            assert.ok(body.tools.some(tool => tool.function.name === 'run_command'));
            const calls = [
                { name: 'skill_list', arguments: JSON.stringify({ query: 'computer-use' }) },
                { name: 'skill_read', arguments: JSON.stringify({ skill_id: 'bundled:computer-use' }) },
                { name: 'run_command', arguments: JSON.stringify({ command: helperCommand }) },
            ];
            const last = body.messages.at(-1);
            if (last.role === 'tool') results.push(last.content);
            const call = calls[step++];
            const message = call ? { content: '', tool_calls: [{ id: 'call-' + step, type: 'function', function: call }] } : { content: 'Done.' };
            return Response.json({ choices: [{ message }] });
        });
        for (answer of ['deny', 'approve']) {
            step = 0; results.length = 0; records.length = 0;
            const normal = await app.startThread('api', project, { connectionId: model.id });
            const done = new Promise(resolve => { complete = resolve; });
            await app.submitTurn(normal.id, '查看指定应用的窗口。');
            const outcome = await done;
            assert.equal(outcome.status, 'completed', JSON.stringify(outcome));
            assert.ok(results.some(s => s.includes('bundled:computer-use')));
            assert.ok(results.some(s => s.includes('scripts/window.ps1')));
            assert.equal(records.filter(e => e.type === 'approval.requested' && e.request.kind === 'command').length, 1);
            if (answer === 'deny') {
                assert.match(results.at(-1), /did not approve/);
                assert.ok(!records.some(e => e.item?.type === 'command'));
            } else {
                assert.match(results.at(-1), /Exit code: 0\s*\[\]/);
                assert.ok(records.some(e => e.item?.type === 'command' && e.item.exitCode === 0));
            }
            await app.close(normal.id);
        }
        const prepared = new Map();
        const cli = new Orchestrator(store, { ...handlers, runtimeFor: provider => ({ async start(_workspace, options) {
            prepared.set(provider, options);
            throw new Error('captured CLI start without contacting an external account');
        } }) });
        try {
            const catalogProviders = ['codex', 'cursor', 'grok', 'acp'];
            for (const provider of [...catalogProviders, 'claude-code']) {
                await assert.rejects(cli.startThread(provider, project), /captured CLI start/);
            }
            for (const provider of catalogProviders) assert.ok(prepared.get(provider).instructions.includes('computer-use'), provider);
            assert.equal(prepared.get('claude-code').skillPlugin, resources);
        } finally { await cli.disposeAll(); }
    } finally { await app.disposeAll(); store.close(); }
});
