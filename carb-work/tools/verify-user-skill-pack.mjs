import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { createHash } from 'node:crypto';
import { access, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { promisify } from 'node:util';
import { installDesignSkillOnce, userVisibleSkills, withoutBundledCommands } from '../../app/asar/node_modules/@harness/server/dist/carb-user-skills.js';

const resources = path.resolve(import.meta.dirname, '../../app/resources');
const studio = 'binglun-design-studio';
const archive = path.join(resources, 'user-skill-packs', studio + '.zip');

test('a new user receives one complete studio and keeps edits or removal across launches', async t => {
    const root = await mkdtemp(path.join(os.tmpdir(), 'carb-studio-'));
    t.after(() => rm(root, { recursive: true, force: true }));
    const destination = path.join(root, studio);
    await Promise.all([installDesignSkillOnce(root, archive), installDesignSkillOnce(root, archive)]);
    const entries = await readdir(root, { withFileTypes: true });
    assert.deepEqual(entries.filter(entry => entry.isDirectory()).map(entry => entry.name), [studio]);
    const manifest = await readFile(path.join(destination, 'validation/files.sha256'), 'utf8');
    for (const line of manifest.trim().split(/\r?\n/)) {
        const [, digest, filename] = /^(\w{64})  (.+)$/.exec(line);
        const bytes = await readFile(path.join(destination, filename));
        assert.equal(createHash('sha256').update(bytes).digest('hex'), digest, filename);
    }
    const kit = await promisify(execFile)(process.execPath, [path.join(destination, 'scripts/kit.mjs'), 'check']);
    assert.equal(JSON.parse(kit.stdout).files, 1594);
    const skill = path.join(destination, 'SKILL.md');
    await writeFile(skill, 'user changes');
    await installDesignSkillOnce(root, archive);
    assert.equal(await readFile(skill, 'utf8'), 'user changes');
    await rm(destination, { recursive: true });
    await installDesignSkillOnce(root, archive);
    await assert.rejects(access(destination), { code: 'ENOENT' });
});

test('an existing installation survives the first launch with a bundled archive', async t => {
    const root = await mkdtemp(path.join(os.tmpdir(), 'carb-studio-existing-'));
    t.after(() => rm(root, { recursive: true, force: true }));
    const folder = path.join(root, studio);
    await mkdir(folder);
    await writeFile(path.join(folder, 'SKILL.md'), 'custom studio');
    await installDesignSkillOnce(root, archive);
    assert.deepEqual(await readdir(folder), ['SKILL.md']);
    assert.equal(await readFile(path.join(folder, 'SKILL.md'), 'utf8'), 'custom studio');
});

test('settings hide shipped skills, retain installed skills and prefer the active workspace studio', () => {
    const library = path.resolve('user/skills'), bundled = path.join(resources, 'default-skills');
    const folder = (name, scope, where, extra = {}) => ({
        id: path.join(where, 'SKILL.md'), name, scope, source: { type: 'folder', path: where }, ...extra,
    });
    const mine = folder('docx', 'user', path.join(library, 'docx'));
    const installed = folder(studio, 'user', path.join(library, studio), { enabled: false });
    const external = folder(studio, 'user', path.resolve('provider', studio));
    const local = folder(studio, 'project', path.resolve('project', studio));
    const hidden = [
        folder('docx', 'system', path.resolve('provider/docx')),
        folder('docx', 'admin', path.resolve('admin/docx')),
        folder('docx', 'user', path.join(bundled, 'skills/docx')),
        folder('cinetic', 'user', path.resolve('ignored'), { id: 'carb:cinetic' }),
    ];
    assert.deepEqual(userVisibleSkills([...hidden, external, mine, installed], bundled, library), [mine, installed]);
    assert.deepEqual(userVisibleSkills([installed, local, ...hidden, external], bundled, library), [local]);
});

test('the slash menu hides the shipped plugin aliases and keeps a custom command with the same name', () => {
    const shipped = [{ name: 'docx', aliases: ['carb:docx'] }];
    const own = { name: 'docx', source: 'user' }, other = { name: 'review', aliases: ['review:docx'] };
    const inventory = { loading: false, commands: [...shipped, { name: 'carb:docx' }, own, other] };
    assert.deepEqual(withoutBundledCommands(inventory, shipped), { loading: false, commands: [own, other] });
});
