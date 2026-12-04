import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { patchTaskWebFile, taskWebPaths } from './patch-task-interactions.mjs';

const web = new URL('../../app/resources/web/', import.meta.url);
const overlay = new URL('../overlay/resources/web/', import.meta.url);
const filename = 'assets/FileTypeIcon-wZ1FByQI.js';
const shipped = await readFile(new URL(filename, web), 'utf8');
const classifier = await readFile(new URL('assets/file-reference-Do6RcPXZ.js', web), 'utf8');

test('renderer build patches the original icon table once and preserves the patched overlay', async () => {
  const upstream = 'var j={text:{kind:`text`,Icon:D},code:{kind:`code`,Icon:E}};function M({path:e}){let t=j[s(e)??`code`],n=t.Icon;return n}';
  const patched = patchTaskWebFile(filename, upstream);
  assert.notEqual(patched, upstream);
  assert.ok(patched.includes('text:{kind:`text`,Icon:D}'));
  assert.equal(patchTaskWebFile(filename, patched), patched);
  assert.ok(taskWebPaths.includes(filename));
  assert.equal(patchTaskWebFile(filename, shipped), shipped);
  assert.equal(await readFile(new URL(filename, overlay), 'utf8'), shipped);
});

function moduleUrl(source) {
  return 'data:text/javascript;base64,' + Buffer.from(source).toString('base64');
}

test('the shipped icon component renders classifier results and falls back for future kinds', async () => {
  // Load the renderer as an ES module without booting the Electron shell. Icon factories
  // yield their glyph names so the assertions cover both the span and the selected child.
  const runtime = moduleUrl(`
    export const Dn = () => ({ jsx(type, props) {
      if (!type) throw new Error('Missing JSX element type');
      return { type, props };
    } });
    export const ga = (_style, _slug, name) => name;
    export const Oi = 'Photo', _i = 'Terminal', bi = 'Config';
  `);
  const classified = moduleUrl(`
    import { t as classify } from '${moduleUrl(classifier)}';
    export function t(path) { return path.startsWith('kind:') ? path.slice(5) : classify(path); }
  `);
  const source = shipped
    .replace('./index-dY3kjCLH.js', runtime)
    .replace('./file-reference-Do6RcPXZ.js', classified)
    .replace('./IconCode-C1CZKZb-.js', moduleUrl("export const t = 'Code';"))
    .replace('./IconDatabase-CBWhX_ab.js', moduleUrl("export const t = 'Database';"));
  const { t: render } = await import(moduleUrl(source));
  const examples = [
    ...['pdf','doc','docx','ppt','pptx','xls','xlsx'].map(ext => ['资料/报告.' + ext, 'document', 'FileText']),
    ['C:\\资料\\项目.ZIP', 'archive', 'Archive'], ['示例.mp4:42', 'video', 'Video'], ['clip.MP3', 'audio', 'Music'],
    ['README.md', 'markdown', 'Markdown'], ['script.ts', 'typescript', 'BrandTypescript'],
    ['schema.sql', 'database', 'Database'], ['photo.png', 'image', 'Photo'], ['readme.txt', 'text', 'FileText'],
    ['unknown.extension', 'code', 'FileCode'], ['kind:future', 'code', 'FileCode'],
    ['kind:__proto__', 'code', 'FileCode'], ['kind:constructor', 'code', 'FileCode'],
  ];
  for (const [path, kind, glyph] of examples) {
    const icon = render({ path });
    assert.equal(icon.type, 'span', path);
    assert.equal(icon.props['data-file-icon'], kind, path);
    assert.equal(icon.props.children.type, glyph, path);
  }
});
