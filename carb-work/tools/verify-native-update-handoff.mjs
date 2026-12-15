import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { copyFile, mkdir, mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { setTimeout as delay } from 'node:timers/promises';
import { createWindowsUpdates } from '../../app/asar/dist/carb-win-updates.mjs';

const version = '6.0.0';
const filename = 'Carb-Setup-' + version + '-win-x64.exe';
const repository = 'https://gitee.com/hiupac/card/releases';
const digest = bytes => createHash('sha256').update(bytes).digest('hex');

async function simulatePublishedUpdate(directory, host) {
  const bytes = await readFile(path.join(directory, 'release', filename));
  const chunks = [bytes.subarray(0, 100000), bytes.subarray(100000)];
  const tag = 'v' + version;
  const releasePage = repository + '/tag/' + tag;
  const parts = chunks.map((chunk, i) => {
    const name = filename + '.part0' + (i + 1);
    return { filename: name, bytes: chunk.length, sha256: digest(chunk), url: repository + '/download/' + tag + '/' + name };
  });
  const manifest = { version, tag, platform: 'windows-x64', distribution: { host: 'gitee', releasePage },
    installer: { filename, bytes: bytes.length, sha256: digest(bytes), url: releasePage, parts } };
  const feed = { type: 'file', path: 'release/windows-x64-current.json', encoding: 'base64', content: Buffer.from(JSON.stringify(manifest)).toString('base64') };
  const github = 'https://github.com/HIUPAC/Carb/releases';
  const single = { ...manifest, distribution: { host: 'github', releasePage: github + '/tag/' + tag },
    installer: { ...manifest.installer, url: github + '/download/' + tag + '/' + filename, parts: [] } };
  const requests = [];
  let quitCalled = false;
  const controller = await createWindowsUpdates({ directory: path.join(directory, 'profile'), currentVersion: '5.6.16',
    executable: process.execPath, isWorkbenchReady: () => true, safeToRestart: () => true,
    fetcher: async url => {
      requests.push(url);
      if (url.includes('/api/v5/')) {
        assert(url.endsWith('/release/windows-x64-current.json?ref=master'));
        return host === 'gitee' ? Response.json(feed) : Response.error();
      }
      if (host === 'github') {
        if (url === single.installer.url) return new Response(bytes);
        assert.equal(url, 'https://raw.githubusercontent.com/HIUPAC/Carb/main/release/windows-x64.json');
        return Response.json(single);
      }
      const index = parts.findIndex(part => part.url === url);
      assert(index >= 0);
      return new Response(chunks[index]);
    },
    quit: () => { quitCalled = true; } });
  assert.equal((await controller.check('background')).status, 'ready');
  assert(quitCalled);
  assert.equal(requests.length, 3);
}

async function nativeTest(host) {
  assert(process.platform === 'win32', 'The native handoff test requires Windows');
  const root = path.resolve(import.meta.dirname, '../..');
  const directory = await mkdtemp(path.join(tmpdir(), 'carb-handoff-'));
  const fixture = path.join(directory, 'new version');
  const portable = path.join(directory, 'existing portable');
  const release = path.join(directory, 'release');
  const installerSource = path.join(root, 'carb-work', 'installer');
  const compiler = process.env.CARB_ISCC || process.env.ISCC || 'ISCC.exe';
  const nativeCompiler = path.join(process.env.SystemRoot, 'Microsoft.NET/Framework64/v4.0.30319/csc.exe');
  try {
    for (const dest of [fixture, portable, release]) await mkdir(dest);
    // Unique identity and disposable data/shortcut paths isolate the fixture from an installed copy.
    const id = randomUUID();
    const base = await readFile(path.join(installerSource, 'Carb.iss'), 'utf8');
    const script = base.replace(/^AppId=.+$/m, 'AppId={{' + id + '}').replace(/^SetupMutex=.+$/m, 'SetupMutex=CarbFixture.' + id);
    assert(script.includes('AppId={{' + id + '}') && script.includes('SetupMutex=CarbFixture.' + id));
    await writeFile(path.join(directory, 'fixture.iss'), script);
    for (const file of ['ChineseSimplified.isl', 'Particles.iss', 'Uninstall.iss']) await copyFile(path.join(installerSource, file), path.join(directory, file));
    const csharp = 'using System;using System.IO;class Fixture{static void Main(){File.WriteAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"relaunched.txt"),"6.0.0");}}';
    await writeFile(path.join(directory, 'fixture.cs'), csharp);
    execFileSync(nativeCompiler, ['/nologo', '/target:winexe', '/out:' + path.join(fixture, 'Carb.exe'), path.join(directory, 'fixture.cs')], { windowsHide: true });
    execFileSync(compiler, ['/Q', '/DAppVersion=' + version, '/DPayloadDir=' + fixture, '/DOutputDir=' + release,
      '/DIconFile=' + path.join(root, 'carb-work/payload-metadata/carb.ico'), '/DCarbDataDir=' + path.join(directory, 'profile'),
      '/DCarbShortcutName=CarbFixture-' + id, '/DCarbAppUserModelId=CarbFixture.' + id, path.join(directory, 'fixture.iss')], { windowsHide: true });
    const currentExe = path.join(portable, 'Carb.exe');
    await copyFile(process.execPath, currentExe);
    await writeFile(path.join(portable, 'existing-user-file'), 'preserve');
    const retired = ['Configure-CarbPoints.ps1', ...['carb-points.mjs', 'carb-points-config.mjs', 'carb-points.css']
      .map(file => 'resources/web/assets/' + file)];
    await mkdir(path.join(portable, 'resources/web/assets'), { recursive: true });
    for (const file of retired) await writeFile(path.join(portable, file), 'retired');
    const guard = path.join(directory, 'test-node.cjs');
    await writeFile(guard, 'if (process.argv.length < 2) process.exit(1);');
    execFileSync(currentExe, [import.meta.filename, '--controller', directory, host], { windowsHide: true,
      env: { ...process.env, NODE_OPTIONS: '--require "' + guard.split(path.sep).join('/') + '"' }, timeout: 50000 });
    const marker = path.join(portable, 'relaunched.txt');
    const deadline = Date.now() + 30000;
    while (Date.now() < deadline && !await stat(marker).catch(() => null)) await delay(100);
    assert.equal(await readFile(marker, 'utf8'), version);
    assert.equal(await readFile(path.join(portable, 'existing-user-file'), 'utf8'), 'preserve');
    assert.equal(await stat(path.join(portable, 'uninstall-target.txt')).catch(() => null), null);
    for (const file of retired) {
      await assert.rejects(stat(path.join(portable, file)), { code: 'ENOENT' });
    }
    console.log(host, 'Verified background download, checksum, native handoff, in-place Inno update and restart.');
  } finally {
    assert.equal(path.dirname(directory), tmpdir());
    await rm(directory, { recursive: true, force: true, maxRetries: 8, retryDelay: 200 });
  }
}

if (process.argv[2] === '--controller') await simulatePublishedUpdate(process.argv[3], process.argv[4]);
else for (const host of ['gitee', 'github']) await nativeTest(host);
