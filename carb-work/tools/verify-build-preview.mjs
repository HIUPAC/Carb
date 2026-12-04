import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { randomUUID } from 'node:crypto';
import { execFile } from 'node:child_process';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

// node verify-build-preview.mjs <packaged app.asar> <Chrome/Edge executable>
// Only the model replies and the SQLite conversation are fixtures. Use the
// released orchestration/preview code and actually open its link in Chromium.
const [archivePath, browser] = process.argv.slice(2);
assert(archivePath && browser, 'Pass the released app.asar and a local Chromium executable');
const { entries, sha256 } = await readAsar(archivePath);
const dir = await mkdtemp(path.join(tmpdir(), 'carb-preview-regression-'));
const tool = name => import(pathToFileURL(path.join(dir, 'node_modules/@harness', name)));
const execute = promisify(execFile);
const plans = [{ name: 'desktop', width: 1440, height: 1000 }, { name: 'mobile', width: 390, height: 844 }];
const pageName = 'public/guide.html';
const styleName = 'public/guide.css';
const plan = { version: 1, kind: 'static', cwd: 'public', entry: 'guide.html', url: 'http://127.0.0.1:4173/', viewports: plans };
const source = '<!doctype html><html lang="en"><meta name="viewport" content="width=device-width"><title>Guide</title><link rel="stylesheet" href="guide.css"><main><h1>Orchard guide</h1></main></html>';
const styles = 'main {color: #072b19; padding: 24px;}';

function approved(design, workspace) {
  const brief = design.writeDesignBrief(workspace, {
    originalRequest: 'Build an orchard guide.', subject: 'Orchard', pageType: 'website', scope: 'one page',
    primaryGoal: 'Read', audience: 'Visitors', offer: 'Guide', primaryAction: 'Read', creativeControl: 'Editorial',
    requiredContent: ['Orchard guide'], constraints: [], brandInputs: [], assumptions: [], unresolved: [], explicitAnswers: [],
  });
  const brand = design.writeBrandSystem(workspace, {
    version: 1, creativeDirection: { summary: 'Clear', keywords: ['quiet'], avoid: [] },
    typefaces: [{ family: 'Arial', source: 'local', roles: ['body'], weights: [400] }],
    colorPalette: [{ name: 'Ink', value: '#072b19', usage: 'Type' }], interfaceDirection: 'Simple',
    imageDirection: { summary: 'Type-led', treatment: 'Plain', subjects: [], avoid: [] },
    motionDirection: { summary: 'Still', principles: [], avoid: [] }, voice: { summary: 'Clear', avoid: [] },
  });
  const page = design.writePageBlueprint(workspace, {
    version: 1, page: { title: 'Guide', route: '/', description: 'Notes from the orchard.' }, navigation: [],
    sections: [{ id: 'intro', purpose: 'Introduce', copy: { heading: 'Orchard guide', body: [], callsToAction: [] }, layout: 'Open column', componentNeeds: [], assetNeeds: [] }],
    responsive: [], interactions: [], acceptanceCriteria: [],
  });
  const assets = design.writeAssetManifest(workspace, { version: 1, assets: [] });
  return {
    originalRequest: brief.originalRequest, phase: 'build', suspended: true, askedQuestions: false, explicitAnswers: [],
    approvedBrief: brief, approvedBrand: brand, approvedPage: page, approvedAssets: assets, referenceDeck: [],
    assetSnapshot: design.snapshotDesignAssets(workspace, assets), buildFileBaseline: design.designWorkspaceFileBaseline(workspace),
    designSourceBaseline: design.designSourceQualityBaseline(workspace),
  };
}

async function capture(url, viewports, evidence) {
  assert.equal(new URL(url).hostname, '127.0.0.1');
  const doc = await fetch(url);
  assert.equal(doc.status, 200);
  assert.equal(await doc.text(), source);
  const css = await fetch(new URL('guide.css', url));
  assert.equal(css.status, 200);
  assert.equal(await css.text(), styles);
  assert.deepEqual(viewports, plans.map(({ width, height }) => ({ width, height })));
  return Promise.all(viewports.map(async ({ width, height }) => {
    const png = path.join(evidence, width + '.png');
    await execute(browser, [
      '--headless=new', '--no-first-run', '--disable-extensions', '--disable-background-networking', '--disable-sync',
      '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1',
      '--user-data-dir=' + path.join(evidence, 'profile-' + width), '--window-size=' + width + ',' + height,
      '--screenshot=' + png, url,
    ], { windowsHide: true, timeout: 30_000, maxBuffer: 8 * 1024 * 1024 });
    const bytes = await readFile(png);
    assert.equal(bytes.readUInt32BE(0), 0x89504e47);
    assert.deepEqual([bytes.readUInt32BE(16), bytes.readUInt32BE(20)], [width, height]);
    return { path: png, width, height };
  }));
}

async function checkFlow(name, deps, hint, expectedPhases) {
  const { Store, Orchestrator, design } = deps;
  const workspace = path.join(dir, name);
  const evidence = path.join(dir, 'evidence-' + name);
  await mkdir(workspace);
  await mkdir(evidence);
  const state = approved(design, workspace);
  const id = randomUUID();
  const store = new Store(path.join(dir, name + '.sqlite'));
  store.addProject(workspace);
  store.addThread({ id, projectPath: workspace, provider: 'codex', title: 'Local preview fixture' });
  store.setDesignRun(id, state);
  const session = new EventEmitter();
  session.capabilities = { images: true };
  session.dispose = async () => {};
  session.interrupt = async () => {};
  const phases = [], sequence = [];
  let latestUrl, timer, failure;
  let finish, fail;
  const complete = new Promise((resolve, reject) => { finish = resolve; fail = reject; });
  const noticeError = error => { failure = error; fail(error); };
  session.sendTurn = async (threadId, prompt, attachments) => {
    assert.equal(threadId, id);
    const phase = store.designRun(id)?.phase;
    phases.push(phase);
    const turnId = randomUUID();
    setImmediate(async () => {
      try {
        assert.equal(phase, expectedPhases[phases.length - 1], 'Unexpected phase ' + phase + ': ' + prompt.slice(-600));
        const started = Date.now();
        session.emit('event', { type: 'turn.started', turn: { id: turnId, threadId, status: 'running', createdAt: started } });
        let output;
        if (phase === 'build') {
          assert(prompt.includes('staticEntry'));
          await mkdir(path.join(workspace, 'public'));
          await writeFile(path.join(workspace, pageName), source);
          await writeFile(path.join(workspace, styleName), styles);
          const files = [pageName, styleName];
          if (hint === 'public/folder.html') {
            await mkdir(path.join(workspace, hint));
            files.push(hint);
          }
          output = { status: 'complete', summary: 'Finished the local page.', files, checks: [], ...(hint ? { staticEntry: hint } : {}) };
        } else if (phase === 'preview') {
          assert(!latestUrl);
          output = plan;
        } else {
          assert.equal(phase, 'review');
          sequence.push('review');
          assert(latestUrl);
          assert.equal(attachments.length, 2);
          output = { version: 1, verdict: 'pass', summary: 'Fixture review accepted both captures.', findings: [] };
        }
        const message = { id: randomUUID(), turnId, type: 'message', role: 'assistant', phase: 'final_answer', status: 'completed', text: JSON.stringify(output), createdAt: started };
        session.emit('event', { type: 'item.completed', item: message });
        session.emit('event', { type: 'turn.completed', turnId, status: 'completed', completedAt: Date.now() });
      } catch (error) { noticeError(error); }
    });
    return turnId;
  };
  const app = new Orchestrator(store, {
    runtimeFor: () => ({ resume: async () => ({ thread: { id, provider: 'codex', workspacePath: workspace, createdAt: Date.now() }, session }) }),
    onLog() {},
    onEvent(_threadId, event) {
      if (event.type === 'thread.error') return noticeError(Error(event.message));
      if (event.type !== 'item.completed') return;
      const text = event.item.text ?? '';
      const url = /\[打开网页预览\]\(([^)]+)\)/u.exec(text)?.[1];
      if (url) { latestUrl = url; sequence.push('link'); }
      if (text.startsWith('Website built.')) {
        if (!text.includes('Visual review passed')) return noticeError(Error(text));
        sequence.push('complete');
        finish();
      }
    },
    async capturePreview(url, sizes) {
      try {
        assert.equal(url, latestUrl, 'Link should be emitted before capture');
        sequence.push('capture');
        return await capture(url, sizes, evidence);
      } catch (error) { noticeError(error); throw error; }
    },
  });
  try {
    timer = setTimeout(() => noticeError(Error(name + ' timeout: ' + JSON.stringify({ phases, sequence }))), 45_000);
    await Promise.all([app.submitTurn(id, 'continue'), complete]);
    if (failure) throw failure;
    assert.deepEqual(phases, expectedPhases);
    assert.deepEqual(sequence, ['link', 'capture', 'review', 'complete']);
    assert.equal(design.readVisualReview(workspace).verdict, 'pass');
    console.log(name + ': ' + phases.join(' -> ') + '; clickable HTML + CSS loaded, desktop/mobile screenshots passed through Review.');
  } finally {
    clearTimeout(timer);
    await app.disposeAll();
    store.close();
  }
}

try {
  const dirs = new Set();
  for (const [name, contents] of entries) {
    if (!name.startsWith('node_modules/')) continue;
    const target = path.join(dir, name), folder = path.dirname(target);
    if (!dirs.has(folder)) { await mkdir(folder, { recursive: true }); dirs.add(folder); }
    await writeFile(target, contents);
  }
  process.env.HARNESS_DATA_DIR = dir;
  process.env.HARNESS_CONFIG_DIR = dir;
  process.env.CARB_GLOBAL_SKILLS_DIR = path.join(dir, 'skills');
  const [{ Orchestrator }, { Store }, design] = await Promise.all([
    tool('server/dist/orchestrator.js'), tool('server/dist/store.js'), tool('design-agent/dist/index.js'),
  ]);
  const deps = { Orchestrator, Store, design };
  const build = { status: 'complete', summary: 'Ready', files: [pageName, styleName], checks: [] };
  for (const unsupported of ['unlisted.html', styleName]) {
    assert.equal(design.parseBuildPhaseOutput(JSON.stringify({ ...build, staticEntry: unsupported })).staticEntry, undefined);
  }
  await checkFlow('explicit-entry', deps, pageName, ['build', 'review']);
  await checkFlow('legacy', deps, undefined, ['build', 'preview', 'review']);
  await checkFlow('bad-entry', deps, 'public/folder.html', ['build', 'preview', 'review']);
  console.log('Verified released ASAR ' + sha256);
} finally {
  await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
}
