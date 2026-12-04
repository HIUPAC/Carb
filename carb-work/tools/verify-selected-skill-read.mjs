import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import { syncBuiltinESMExports } from 'node:module';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const repo = path.resolve(import.meta.dirname, '../..');
const member = 'node_modules/@harness/server/dist/carb-skill-runtime.js';
const baseline = process.env.CARB_PERFORMANCE_BASELINE_ASAR ?? path.join(repo, '.build/Carb-5.6.14/resources/app.asar');

test('reading a selected skill opens only its current manifest and the requested reference', async t => {
  const dir = await fs.mkdtemp(path.join(tmpdir(), 'carb-skill-read-'));
  t.after(() => fs.rm(dir, { recursive: true, force: true }));
  const { entries } = await readAsar(baseline);
  for (const [name, bytes] of entries) {
    if (!/^node_modules\/(?:argparse|js-yaml)\//.test(name)) continue;
    const target = path.join(dir, name);
    await fs.mkdir(path.dirname(target), { recursive: true });
    await fs.writeFile(target, bytes);
  }
  await fs.writeFile(path.join(dir, 'package.json'), '{"type":"module"}');
  await fs.writeFile(path.join(dir, 'carb-global-skills.js'), entries.get('node_modules/@harness/server/dist/carb-global-skills.js'));
  const snapshot = await fs.readFile(path.join(repo, 'app/asar', member));
  if (process.argv[2]) assert.deepEqual((await readAsar(process.argv[2])).entries.get(member), snapshot);
  await fs.writeFile(path.join(dir, 'before.js'), entries.get(member));
  await fs.writeFile(path.join(dir, 'after.js'), snapshot);
  const skills = path.join(dir, 'skills');
  await fs.mkdir(skills);
  const count = 40;
  for (let i = 0; i < count; i++) {
    const folder = path.join(skills, 'skill-' + i);
    await fs.mkdir(folder);
    await fs.writeFile(path.join(folder, 'SKILL.md'), `---\nname: Skill ${i}\n---\nBody ${i}\n`);
  }
  const target = path.join(skills, 'skill-12');
  await fs.writeFile(path.join(target, 'guide.txt'), 'Verified reference');
  const options = { globalSkillsRoot: skills, defaultSkillsRoot: null };
  const before = (await import(pathToFileURL(path.join(dir, 'before.js')))).createSkillRuntime(undefined, options);
  const after = (await import(pathToFileURL(path.join(dir, 'after.js')))).createSkillRuntime(undefined, options);
  const request = { skill_id: 'global:skill-12' };
  assert.deepEqual(await after.list({ query: 'Skill 12' }), await before.list({ query: 'Skill 12' }));
  const open = fs.open;
  let opens = 0;
  const mocked = t.mock.method(fs, 'open', (...args) => {
    opens++;
    return open(...args);
  });
  syncBuiltinESMExports();
  t.after(() => { mocked.mock.restore(); syncBuiltinESMExports(); });
  async function measure(runtime, expected) {
    opens = 0;
    const start = performance.now();
    const result = await runtime.read(request);
    const duration = performance.now() - start;
    assert.equal(opens, expected);
    return { result, duration };
  }
  const timings = { before: [], after: [] };
  for (let i = 0; i < 5; i++) {
    const order = i % 2 ? ['after', 'before'] : ['before', 'after'];
    const results = {};
    for (const label of order) {
      const measured = await measure(label === 'before' ? before : after, label === 'before' ? count + 1 : 1);
      timings[label].push(measured.duration);
      results[label] = measured.result;
    }
    assert.deepEqual(results.after, results.before);
  }
  const median = values => Math.round(values.sort((a, b) => a - b)[2] * 10) / 10;
  t.diagnostic(`40 skills, opens per read 41 -> 1, 5-run median ${median(timings.before)} -> ${median(timings.after)} ms`);
  opens = 0;
  assert.equal((await after.read({ ...request, path: 'guide.txt' })).content, 'Verified reference');
  assert.equal(opens, 2);
  await fs.writeFile(path.join(target, 'SKILL.md'), 'Edited instructions');
  assert.equal((await after.read(request)).content, 'Edited instructions');
  await fs.writeFile(path.join(skills, '.carb-disabled.json'), '["skill-12"]');
  await assert.rejects(after.read(request), /unavailable/);
  await fs.writeFile(path.join(skills, '.carb-disabled.json'), '[]');
  await assert.rejects(after.read({ ...request, path: '../other' }), /inside the selected skill/);
  await assert.rejects(after.read(request, AbortSignal.abort()));
  await fs.unlink(path.join(target, 'SKILL.md'));
  await assert.rejects(after.read({ ...request, path: 'guide.txt' }), /unavailable/);
});
