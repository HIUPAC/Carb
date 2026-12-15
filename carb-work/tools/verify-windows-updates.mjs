import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtemp, readFile, readdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { createWindowsUpdates, downloadInstaller, getFeed, newer, releasedInstaller } from '../../app/asar/dist/carb-win-updates.mjs';

const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const pieces = [Buffer.from('first verified part'), Buffer.from('and another')];
const bytes = Buffer.concat(pieces);
const version = '5.6.17', tag = 'v' + version;
const repo = 'https://gitee.com/hiupac/card/releases/';
const name = 'Carb-Setup-' + version + '-win-x64.exe';
const parts = pieces.map((chunk, index) => {
  const filename = name + '.part0' + (index + 1);
  return { filename, bytes: chunk.length, sha256: sha(chunk), url: repo + 'download/' + tag + '/' + filename };
});
const manifest = { version, tag, platform: 'windows-x64', distribution: { host: 'gitee', releasePage: repo + 'tag/' + tag },
  installer: { filename: name, sha256: sha(bytes), bytes: bytes.length, url: repo + 'tag/' + tag, parts } };
const github = 'https://github.com/HIUPAC/Carb/releases/';
const githubManifest = {
  ...manifest, distribution: { host: 'github', releasePage: github + 'tag/' + tag },
  installer: { ...manifest.installer, parts: [], url: github + 'download/' + tag + '/' + name },
};
const contents = data => Response.json({ type: 'file', path: 'release/windows-x64-current.json',
  encoding: 'base64', content: Buffer.from(JSON.stringify(data)).toString('base64') });

test('GitHub single-file releases are pinned to the Carb repo, exact tag, name and size', () => {
  const release = releasedInstaller(githubManifest, '5.6.16');
  assert.deepEqual(release.parts, [githubManifest.installer]);
  for (const url of [githubManifest.installer.url + '?redirect=1',
    githubManifest.installer.url.replace('HIUPAC', 'other'),
    githubManifest.installer.url.replace('https:', 'http:'),
    githubManifest.installer.url.replace(tag, 'latest')]) {
    assert.throws(() => releasedInstaller({ ...githubManifest, installer: { ...githubManifest.installer, url } }, '5.6.16'));
  }
  assert.throws(() => releasedInstaller({ ...githubManifest, distribution: { ...githubManifest.distribution, host: 'constructor' } }, '5.6.16'));
  assert.throws(() => releasedInstaller({ ...githubManifest, installer: { ...githubManifest.installer, parts } }, '5.6.16'));
});

test('Missing, stale, broken and untrusted feeds fall back only to the canonical sources', async () => {
  const bad = { ...githubManifest, installer: { ...githubManifest.installer, url: 'https://example.org/other.exe' } };
  for (const firstResponse of [Response.error(), contents({ ...manifest, version: '5.6.14', tag: 'v5.6.14' }),
    new Response('bad json'), contents(bad), new Response('x'.repeat(524289))]) {
    const visits = [];
    const result = await getFeed(async (url, options) => {
      assert.equal(options.credentials, 'omit');
      assert.equal(options.redirect, 'error');
      assert.equal(options.cache, 'no-store');
      assert(!options.signal.aborted);
      visits.push(url);
      return visits.length === 1 ? firstResponse : Response.json(githubManifest);
    }, new AbortController().signal, '5.6.16');
    assert.deepEqual(result, githubManifest);
    assert.deepEqual(visits, ['https://gitee.com/api/v5/repos/hiupac/card/contents/release/windows-x64-current.json?ref=master',
      'https://raw.githubusercontent.com/HIUPAC/Carb/main/release/windows-x64.json']);
  }
  const fallback = await getFeed(async url => url.includes('/raw/master/') ? Response.json(manifest) : Response.error(),
    new AbortController().signal, '5.6.16');
  assert.deepEqual(fallback, manifest);
  await assert.rejects(getFeed(async () => Response.json(bad), new AbortController().signal, '5.6.16'));
  const controller = new AbortController();
  let attempts = 0;
  await assert.rejects(getFeed(async () => { attempts++; controller.abort(); throw new Error('aborted'); },
    controller.signal, '5.6.16'), { name: 'AbortError' });
  assert.equal(attempts, 1);
});

test('A matching Gitee version cannot mask an available GitHub update and works if GitHub is offline', async () => {
  const previous = JSON.parse(JSON.stringify(githubManifest).replaceAll('5.6.17', '5.6.16'));
  for (const online of [true, false]) {
    let attempts = 0;
    const answer = await getFeed(async url => {
      attempts++;
      if (url.includes('/contents/')) return contents(previous);
      if (online) return Response.json(githubManifest);
      throw new Error('offline');
    }, new AbortController().signal, previous.version);
    assert.equal(attempts, 2);
    assert.deepEqual(answer, online ? githubManifest : previous);
  }
});

test('Only newer stable Carb releases use the publisher release assets', () => {
  assert.equal(newer('5.10.0','5.6.17'), true);
  assert.equal(releasedInstaller(manifest,version), null);
  assert.equal(releasedInstaller(manifest,'6.0.0'), null);
  assert.equal(releasedInstaller({ ...manifest, distribution: { host: 'local' } },'5.6.16'), null);
  assert.throws(() => newer('5.6.17-beta','5.6.16'));
  assert.throws(() => releasedInstaller({ ...manifest, tag: 'v5.6.18' }, '5.6.16'));
  const untrusted = structuredClone(manifest);
  untrusted.installer.parts[1].url = 'https://example.com/update.exe';
  assert.throws(() => releasedInstaller(untrusted, '5.6.16'));
  const single = structuredClone(manifest);
  single.installer.parts = [];
  single.installer.url = repo + 'download/' + tag + '/' + name;
  assert.equal(releasedInstaller(single, '5.6.16').parts.length, 1);
});

test('Download verifies each part and combined bytes, removing incomplete files', async () => {
  const dir = await mkdtemp(path.join(tmpdir(),'carb-update-hashes-'));
  try {
    const release = releasedInstaller(manifest, '5.6.16');
    const fetcher = url => Promise.resolve(new Response(pieces[parts.findIndex(part => part.url === url)]));
    const file = await downloadInstaller(release, dir, fetcher, new AbortController().signal, () => {});
    assert.deepEqual(await readFile(file), bytes);
    const corrupt = url => Promise.resolve(new Response(url === parts[0].url ? pieces[0] : Buffer.alloc(pieces[1].length)));
    await assert.rejects(downloadInstaller(release,dir,corrupt,undefined,()=>{}), /SHA-256/);
    await assert.rejects(downloadInstaller({ ...release, sha256: 'a'.repeat(64) },dir,fetcher,undefined,()=>{}), /SHA-256/);
    assert.deepEqual(await readdir(dir), [path.basename(file)]);
  } finally { await rm(dir,{ recursive: true,force:true }); }
});

test('Onboarding and manual mode gate background updates; idle automatic mode downloads and applies once', async () => {
  const dir = await mkdtemp(path.join(tmpdir(),'carb-update-mode-'));
  let feedCount=0, launches=0, quits=0, ready=false, safe=false, requests=0;
  const options = { directory:dir,currentVersion:'5.6.16',executable:'Carb.exe',isWorkbenchReady:()=>ready,safeToRestart:()=>safe,
    quit:()=>{quits++;}, readFeed:async()=>{feedCount++;return manifest;},
    fetcher:async url=>{requests++;return new Response(pieces[parts.findIndex(part=>part.url===url)]);},
    launch:async data=>{assert.deepEqual(await readFile(data.installer),bytes);launches++;} };
  let control;
  try {
    control=await createWindowsUpdates(options);
    await control.check('background');
    assert.equal(feedCount,0);
    await control.setMode('manual');
    await control.dispose();
    control=await createWindowsUpdates(options);
    assert.equal(control.state().mode,'manual');
    ready=true;
    await control.check('background');
    assert.equal(feedCount,0);
    await Promise.all([control.check(),control.check()]);
    assert.equal(requests,2);
    assert.equal(control.state().status,'ready');
    assert.equal(launches,0);
    assert.equal(await control.install(),false);
    await control.setMode('automatic');
    safe=true;
    await control.check('background');
    for(let i=0;i<100&&quits===0;i++) await new Promise(resolve=>setTimeout(resolve,10));
    assert.equal(launches,1); assert.equal(quits,1);
    await control.check('background');
    assert.equal(launches,1);
  } finally { await control?.dispose(); await rm(dir,{recursive:true,force:true}); }
});
