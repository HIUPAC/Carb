import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';
import test from 'node:test';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const root = path.resolve(import.meta.dirname, '../..');
const { version } = JSON.parse(await readFile(path.join(root, 'app/asar/package.json')));
const archive = process.env.CARB_TEST_APP_ASAR || path.join(root, '.build', 'Carb-' + version, 'resources/app.asar');

test('Codex writer contention uses the original durable queue and only retries a matching native thread', async t => {
    const temp = await mkdtemp(path.join(os.tmpdir(), 'carb-queue-'));
    t.after(() => rm(temp, { recursive: true, force: true }));
    const { entries } = await readAsar(archive);
    const dirs = new Set();
    for (const [relative, content] of entries) {
        if (!relative.startsWith('node_modules/')) continue;
        const target = path.join(temp, relative);
        if (!dirs.has(path.dirname(target))) {
            await mkdir(path.dirname(target), { recursive: true });
            dirs.add(path.dirname(target));
        }
        await writeFile(target, content);
    }
    const moduleDir = 'node_modules/@harness/server/dist';
    for (const name of ['orchestrator.js', 'store.js'])
        await cp(path.join(root, 'app/asar', moduleDir, name), path.join(temp, moduleDir, name));
    const { Store } = await import(pathToFileURL(path.join(temp, moduleDir, 'store.js')));
    const { Orchestrator } = await import(pathToFileURL(path.join(temp, moduleDir, 'orchestrator.js')));
    const db = path.join(temp, 'fixture.sqlite');
    const id = randomUUID();
    let store = new Store(db);
    store.addProject(temp);
    store.addThread({ id, projectPath: temp, provider: 'codex', title: 'Fixture' });
    let failure;
    let attempts = 0;
    const errors = [];
    const conflict = nativeThreadId => Object.assign(new Error('provider refused resume'), {
        code: 'CARB_CODEX_THREAD_WRITER_BUSY', nativeThreadId,
    });
    const handlers = {
        codexWriterRetryMs: 60000,
        onEvent: (_, e) => { if (e.type === 'thread.error') errors.push(e.message); },
        onLog() {},
        runtimeFor: () => ({
            resume: async threadId => {
                assert.equal(threadId, id);
                attempts++;
                throw failure;
            },
        }),
    };
    let app = new Orchestrator(store, handlers);
    try {
        failure = conflict(randomUUID());
        await assert.rejects(app.submitTurn(id, 'private fixture'), /provider refused/);
        failure = new Error('not signed in');
        await assert.rejects(app.submitTurn(id, 'private fixture'), /not signed in/);
        assert.deepEqual(app.queue(id).items, []);
        assert.deepEqual(store.codexWriterWaits(), []);

        failure = conflict(id);
        const a = randomUUID(), b = randomUUID();
        const submit = (text, key) => app.submitTurn(id, text, [], { model: 'fixture' }, key);
        const [one, replay] = await Promise.all([submit('first', a), submit('first', a)]);
        assert.equal(one.queuedTurn.waitReason, 'external_writer');
        assert.deepEqual(one, replay);
        assert.equal((await submit('second', b)).queuedTurn.id, b);
        assert.deepEqual(app.queue(id).items.map(item => item.id), [a, b]);
        await app.steerQueuedTurn(id, a);
        assert.equal(app.queue(id).items.length, 2);
        assert.deepEqual(store.codexWriterWaits(), [id]);
        // Crash window after resume succeeded and the first row was claimed,
        // before any turn was acknowledged. Reopening restores the same row.
        assert.ok(store.claimQueuedTurn(id, a, 'normal'));
        await app.disposeAll();
        store.close();
        store = new Store(db);
        app = new Orchestrator(store, handlers);
        assert.deepEqual(app.queue(id).items.map(item => [item.id, item.waitReason]), [[a, 'external_writer'], [b, 'external_writer']]);
        app.deleteQueuedTurn(id, a);
        assert.deepEqual(store.codexWriterWaits(), [id]);
        app.deleteQueuedTurn(id, b);
        assert.deepEqual(store.codexWriterWaits(), []);
        assert.deepEqual(app.queue(id).items, []);

        await submit('held', randomUUID());
        await app.interrupt(id);
        assert.equal(app.queue(id).items[0].waitReason, undefined);
        assert.deepEqual(store.codexWriterWaits(), []);
        app.deleteQueuedTurn(id, app.queue(id).items[0].id);
        const last = randomUUID();
        await submit('last', last);
        failure = new Error('account credentials expired');
        await app.steerQueuedTurn(id, last);
        assert.equal(errors.at(-1), 'Could not resume queued prompts: account credentials expired');
        assert.equal(app.queue(id).items[0].waitReason, undefined);
        const stoppedAt = attempts;
        await pause(25);
        assert.equal(attempts, stoppedAt);
    } finally {
        await app.disposeAll();
        store.close();
    }
});
