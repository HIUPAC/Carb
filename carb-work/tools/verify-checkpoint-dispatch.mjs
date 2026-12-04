import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { cp, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { setImmediate as nextIteration } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { promisify } from 'node:util';
import { readAsar } from './asar-files.mjs';

const root = path.resolve(import.meta.dirname, '../..');
const version = JSON.parse(await readFile(path.join(root, 'app/asar/package.json'))).version;
const baseline = process.env.CARB_CHECKPOINT_BASELINE_ASAR;
const archive = baseline || process.env.CARB_TEST_APP_ASAR || path.join(root, '.build/Carb-' + version, 'resources/app.asar');
const run = promisify(execFile);
const temp = await mkdtemp(path.join(os.tmpdir(), 'carb-checkpoint-start-'));
const git = async (cwd, ...args) => (await run('git', args, { cwd, windowsHide: true })).stdout.trim();
let app, store;
try {
    const { entries } = await readAsar(archive);
    const directories = new Set();
    for (const [name, bytes] of entries) {
        if (!name.startsWith('node_modules/')) continue;
        const target = path.join(temp, name), directory = path.dirname(target);
        if (!directories.has(directory)) {
            await mkdir(directory, { recursive: true });
            directories.add(directory);
        }
        await writeFile(target, bytes);
    }
    const dist = 'node_modules/@harness/server/dist';
    if (!baseline && !process.env.CARB_TEST_APP_ASAR) {
        await cp(path.join(root, 'app/asar', dist), path.join(temp, dist), { recursive: true });
    }
    process.env.HARNESS_DATA_DIR = temp;
    process.env.HARNESS_CONFIG_DIR = temp;
    const load = name => import(pathToFileURL(path.join(temp, dist, name)));
    const { Store } = await load('store.js');
    const { Orchestrator } = await load('orchestrator.js');
    const { snapshotBase, NotARepositoryForCheckpoint } = await load('checkpoint.js');
    const project = path.join(temp, 'project'), part = path.join(project, 'part');
    await mkdir(part, { recursive: true });
    await assert.rejects(snapshotBase(project), NotARepositoryForCheckpoint);
    await git(project, 'init', '--quiet');
    assert.equal((await snapshotBase(project)).head, undefined);
    await writeFile(path.join(project, 'top.txt'), 'original');
    await writeFile(path.join(part, 'inner.txt'), 'original');
    await git(project, 'add', '.');
    await git(project, '-c', 'user.name=Carb Fixture', '-c', 'user.email=fixture@invalid', '-c', 'commit.gpgsign=false',
        'commit', '--quiet', '-m', 'fixture');
    const head = await git(project, 'rev-parse', 'HEAD');
    assert.deepEqual(await snapshotBase(project), { head, tree: await git(project, 'rev-parse', 'HEAD^{tree}') });

    let dispatched = 0;
    store = new Store(':memory:');
    app = new Orchestrator(store, {
        onEvent() {}, onLog() {},
        runtimeFor: () => ({
            async start(_directory, options) {
                const thread = { id: options.threadId, provider: 'api', createdAt: Date.now() };
                const session = new EventEmitter();
                session.capabilities = { images: true };
                session.sendTurn = async threadId => {
                    dispatched++;
                    const turnId = randomUUID();
                    session.emit('event', { type: 'turn.started', turn: { id: turnId, threadId, status: 'running', createdAt: Date.now() } });
                    session.emit('event', { type: 'turn.completed', turnId, status: 'completed' });
                    return turnId;
                };
                session.interrupt = async () => {};
                session.dispose = async () => {};
                return { thread, session };
            },
        }),
    });
    const threads = await Promise.all(Array.from({ length: 8 }, () => app.startThread('api', project)));
    const batch = () => Promise.all(threads.map(({ id }, i) => app.submitTurn(id, 'Task ' + i)));
    async function trace(name, work) {
        const directory = path.join(temp, 'trace-' + name);
        await mkdir(directory);
        const previous = process.env.GIT_TRACE2_EVENT;
        process.env.GIT_TRACE2_EVENT = directory;
        try { await work(); } finally {
            if (previous === undefined) delete process.env.GIT_TRACE2_EVENT;
            else process.env.GIT_TRACE2_EVENT = previous;
        }
        const traces = await Promise.all((await readdir(directory)).map(file => readFile(path.join(directory, file), 'utf8')));
        return traces.map(log => log.trim().split(/\r?\n/).map(line => JSON.parse(line)).find(e => e.event === 'start').argv);
    }
    const calls = await trace('batch', batch);
    const statuses = calls.filter(argv => argv.includes('status')).length;
    if (!baseline) {
        assert.equal(statuses, 1, 'co-started turns in the same directory use one snapshot');
        for (const [i, { id }] of threads.entries()) {
            const rows = app.checkpoints(id);
            assert.deepEqual(rows.map(row => [row.threadId, row.label, row.commit]), [[id, 'Task ' + i, head]]);
        }
        const namespaceRef = 'refs/harness/checkpoints/' + store.checkpointNamespace + '/' + head;
        assert.equal(await git(project, 'rev-parse', namespaceRef), head);
    }
    const timings = [];
    for (let i = 0; i < 5; i++) {
        const start = performance.now();
        await batch();
        timings.push(Math.round(performance.now() - start));
    }
    console.log(JSON.stringify({ threads: threads.length, gitProcesses: calls.length, statusCalls: statuses,
        milliseconds: timings, medianMs: timings.toSorted((a, b) => a - b)[2] }));
    if (!baseline) {
        const overlap = await trace('overlap', async () => {
            const first = app.sendTurn(threads[0].id, 'Start the capture');
            await nextIteration();
            await Promise.all([first, app.sendTurn(threads[1].id, 'Arrived after capture began')]);
        });
        assert.equal(overlap.filter(argv => argv.includes('status')).length, 2);

        const worktree = path.join(temp, 'worktree');
        await git(project, 'worktree', 'add', '--quiet', '--detach', worktree, head);
        const [scoped, isolated] = await Promise.all([app.startThread('api', part), app.startThread('api', worktree)]);
        await writeFile(path.join(project, 'top.txt'), 'changed at the root');
        await writeFile(path.join(part, 'inner.txt'), 'changed in the subdirectory');
        await writeFile(path.join(worktree, 'top.txt'), 'changed in the worktree');
        await Promise.all([app.submitTurn(threads[0].id, 'Root edits'), app.submitTurn(scoped.id, 'Scoped edits'),
            app.submitTurn(isolated.id, 'Worktree edits')]);
        const rootCommit = app.checkpoints(threads[0].id).at(-1).commit;
        const scopedCommit = app.checkpoints(scoped.id).at(-1).commit;
        assert.equal(await git(project, 'show', rootCommit + ':top.txt'), 'changed at the root');
        assert.equal(await git(project, 'show', scopedCommit + ':top.txt'), 'original');
        assert.equal(await git(project, 'show', scopedCommit + ':part/inner.txt'), 'changed in the subdirectory');
        assert.equal(await git(project, 'show', app.checkpoints(isolated.id)[0].commit + ':top.txt'), 'changed in the worktree');
        assert.equal(await git(project, 'diff', '--cached', '--name-only'), '');
        const beforeStop = dispatched;
        const stopping = threads.slice(0, 2).map(({ id }) => assert.rejects(app.sendTurn(id, 'Stop before dispatch'), /cancelled by panic stop/));
        await Promise.all([...stopping, app.panicStop()]);
        assert.equal(dispatched, beforeStop);
        const fresh = path.join(temp, 'new-project');
        await mkdir(fresh);
        const newlyTracked = await app.startThread('api', fresh);
        await app.submitTurn(newlyTracked.id, 'No repository yet');
        assert.deepEqual(app.checkpoints(newlyTracked.id), []);
        await git(fresh, 'init', '--quiet');
        await writeFile(path.join(fresh, 'first.txt'), 'retry');
        await app.submitTurn(newlyTracked.id, 'Retry after git init');
        assert.equal(await git(fresh, 'show', app.checkpoints(newlyTracked.id)[0].commit + ':first.txt'), 'retry');
        console.log('Verified durable per-thread checkpoints, fresh captures, worktree and subdirectory scope, user index, stop during capture and recovery after git init.');
    }
} finally {
    try { await app?.disposeAll(); } finally {
        store?.close();
        await rm(temp, { recursive: true, force: true });
    }
}
