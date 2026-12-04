import assert from 'node:assert/strict';
import { chmod, link, readFile, stat, unlink, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { patchApiExactEdits } from './patch-api-exact-edits.mjs';

// Called by verify-api-read-batches.mjs, using the same released baseline,
// local API sessions, actual workspace files and optional candidate package.
export async function verifyApiExactEdits({ Before, After, run, reply, call, results, repo, workspace, oldCode, newCode }) {
  assert.equal(patchApiExactEdits(patchApiExactEdits(oldCode)), patchApiExactEdits(oldCode));
  assert.equal(patchApiExactEdits(newCode), newCode);
  const apply = async (Session, name, args, { approve = true, options, inspect, beforeApproval } = {}) => {
    let approvals = 0;
    const turn = await run(Session, (request, round) => {
      if (round === 1) inspect?.(request);
      return reply(round === 1 ? [call(name, args, 'test')] : undefined);
    }, (event, session) => {
      if (event.type === 'approval.requested') {
        assert.equal(event.request.kind, 'file_change');
        approvals++;
        queueMicrotask(async () => {
          await beforeApproval?.();
          session.respondToApproval(event.request.id, approve ? 'approve' : 'decline');
        });
      }
    }, [], options);
    return { turn, approvals, result: results(turn)[0]?.content };
  };

  for (const [asset, name, oldText, newText] of [
    ['app/resources/web/assets/carb-theme.css', 'theme.css', '--bg-raised: var(--surface-2);', '--bg-raised: var(--surface);'],
    ['CONTRIBUTING.md', 'notes.md', '## 报告问题', '## 反馈问题'],
  ]) {
    const source = await readFile(path.join(repo, asset), 'utf8');
    const old = source.includes(oldText) ? oldText : oldText.replaceAll('\n', '\r\n');
    const replacement = old.endsWith('\r\n') ? newText.replaceAll('\n', '\r\n') : newText;
    assert.equal(source.split(old).length, 2, 'Real file fixture must have one match');
    const expected = source.replace(old, () => replacement);
    const target = path.join(workspace, name);
    const full = { path: name, content: expected };
    const exact = { path: name, old_text: old, new_text: replacement };
    for (const [Session, tool, args] of [[Before, 'write_file', full], [After, 'edit_file', exact]]) {
      await writeFile(target, source);
      const change = await apply(Session, tool, args, { inspect: body => assert(body.tools.some(t => t.function.name === tool)) });
      assert.equal(change.approvals, 1);
      assert.equal(change.turn.terminal.status, 'completed');
      assert.equal(change.turn.terminal.toolStats.failedToolCalls, 0);
      assert.equal(await readFile(target, 'utf8'), expected);
    }
    console.log(`${name}: same output bytes, model-generated UTF-8 JSON arguments ${Buffer.byteLength(JSON.stringify(full))} -> ${Buffer.byteLength(JSON.stringify(exact))} bytes (write_file -> edit_file)`);
  }

  const name = 'exact-note.md';
  const target = path.join(workspace, name);
  const original = '\uFEFF开头😀\r\n重复重复\r\n尾词\r\n';
  const exact = (old, replacement, filename = name) => ({ path: filename, old_text: old, new_text: replacement });
  await writeFile(target, original);
  await chmod(target, 0o640);
  const mode = (await stat(target)).mode & 0o7777;
  const good = await apply(After, 'edit_file', exact('尾词', '$&新句'));
  assert.equal(good.turn.terminal.toolStats.failedToolCalls, 0);
  assert.equal((await stat(target)).mode & 0o7777, mode);
  assert.equal(await readFile(target, 'utf8'), original.replace('尾词', () => '$&新句'));
  const remove = await apply(After, 'edit_file', exact('$&新句', ''));
  assert.equal(remove.turn.terminal.toolStats.failedToolCalls, 0);
  assert.equal(await readFile(target, 'utf8'), original.replace('尾词', ''));

  await writeFile(target, 'aaa only');
  await writeFile(path.join(workspace, 'bytes.bin'), Buffer.from([0xc3, 0x28]));
  await writeFile(path.join(workspace, 'zero.bin'), Buffer.from('a\u0000b'));
  await writeFile(path.join(workspace, 'large.txt'), 'z'.repeat(1024 * 1024));
  await link(target, path.join(workspace, 'duplicate-hardlink'));
  const linked = await apply(After, 'edit_file', exact('only', 'x'));
  assert.equal(linked.turn.terminal.toolStats.failedToolCalls, 1);
  await unlink(path.join(workspace, 'duplicate-hardlink'));
  for (const args of [
    exact('aa', 'x'), exact('absent', 'x'), exact('', 'x'), exact('only', '\u0000'),
    exact('a', 'x', 'missing.md'), exact('a', 'x', '../outside.md'), exact('a', 'x', 'zero.bin'),
    exact('a', 'x', 'bytes.bin'), exact('z'.repeat(1024 * 1024), 'z'.repeat(1024 * 1024) + 'y', 'large.txt'),
  ]) {
    const invalid = await apply(After, 'edit_file', args, { options: { approval: 'auto' } });
    assert.equal(invalid.turn.terminal.toolStats.failedToolCalls, 1);
    assert.match(invalid.result, /^Tool error:/u);
  }
  await writeFile(path.join(workspace, 'large.txt'), 'A' + 'z'.repeat(1024 * 1024 - 1));
  const oversize = await apply(After, 'edit_file', exact('A', 'AA', 'large.txt'), { options: { approval: 'auto' } });
  assert.equal(oversize.turn.terminal.toolStats.failedToolCalls, 1);
  const refused = await apply(After, 'edit_file', exact('only', 'changed'), { approve: false });
  assert.equal(refused.approvals, 1);
  assert.equal(refused.turn.terminal.toolStats.failedToolCalls, 1);
  const contract = await apply(After, 'edit_file', exact('only', 'changed'), {
    options: { documentOutput: 'new-report.md' },
    inspect: body => assert(!body.tools.some(t => t.function.name === 'edit_file')),
  });
  assert.match(contract.result, /disabled/u);
  assert.equal(contract.approvals, 0);
  assert.equal(await readFile(target, 'utf8'), 'aaa only');

  const stale = await apply(After, 'edit_file', exact('only', 'changed'), {
    beforeApproval: () => writeFile(target, 'different content during approval'),
  });
  assert.equal(stale.turn.terminal.toolStats.failedToolCalls, 1);
  assert.equal(await readFile(target, 'utf8'), 'different content during approval');

  const keys = Array.from({ length: 12 }, (_, i) => '<' + i + '>');
  const text = keys.join('\n');
  await writeFile(target, text);
  const changes = await Promise.all(keys.map((key, i) => apply(After, 'edit_file', exact(key, '[' + i + ']'), { options: { approval: 'auto' } })));
  assert(changes.every(c => c.turn.terminal.toolStats.failedToolCalls === 0 && c.approvals === 0));
  assert.equal(await readFile(target, 'utf8'), text.replaceAll('<', '[').replaceAll('>', ']'));
  await writeFile(target, 'old\n' + text);
  const mixed = await Promise.all([
    ...keys.map((key, i) => apply(After, 'edit_file', exact(key, '[' + i + ']'), { options: { approval: 'auto' } })),
    apply(After, 'write_file', { path: name, content: 'new\n' + text }, { options: { approval: 'auto' } }),
  ]);
  assert(mixed.every(c => c.turn.terminal.toolStats.failedToolCalls === 0));
  assert((await readFile(target, 'utf8')).startsWith('new\n'));
  console.log('Exact edits verified: BOM, CRLF, file mode, literal replacement, empty replacement, overlapping matches, file and output bounds, approval, document-tool exclusion and concurrent file updates.');
}
