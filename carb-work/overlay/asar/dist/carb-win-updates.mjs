import { createHash, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { mkdir, open, readFile, rename, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { spawn } from 'node:child_process';

const repositories = new Map([
  ['gitee', 'https://gitee.com/hiupac/card'],
  ['github', 'https://github.com/HIUPAC/Carb'],
]);
// Keep the legacy Gitee-only path compatible with clients that cannot accept a GitHub installer.
const contentsApi = 'https://gitee.com/api/v5/repos/hiupac/card/contents/release/windows-x64-current.json?ref=master';
const githubFeed = 'https://raw.githubusercontent.com/HIUPAC/Carb/main/release/windows-x64.json';
const rawFeed = repositories.get('gitee') + '/raw/master/release/windows-x64-current.json';
const hour = 3_600_000;
const limit = 2 * 1024 ** 3;

function requireCondition(test, message) {
  if (!test) throw new Error(message);
}

function versionNumbers(version) {
  requireCondition(typeof version === 'string' && /^(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})$/.test(version), 'Invalid Carb version');
  return version.split('.').map(Number);
}

export function newer(candidate, current) {
  const next = versionNumbers(candidate);
  const old = versionNumbers(current);
  for (let index = 0; index < 3; index++) {
    if (next[index] !== old[index]) return next[index] > old[index];
  }
  return false;
}

function verifyFile(file, expectedName) {
  requireCondition(file?.filename === expectedName && Number.isSafeInteger(file.bytes)
    && file.bytes > 0 && file.bytes <= limit && /^[a-f0-9]{64}$/.test(file.sha256), 'Invalid update file information');
}

export function releasedInstaller(manifest, currentVersion) {
  requireCondition(manifest?.platform === 'windows-x64' && manifest.tag === 'v' + manifest.version, 'Unexpected release platform or tag');
  if (!newer(manifest.version, currentVersion) || manifest.distribution?.host === 'local') return null;
  const tag = manifest.tag;
  const repository = repositories.get(manifest.distribution?.host);
  const releasePage = repository + '/releases/tag/' + tag;
  requireCondition(repository && manifest.distribution.releasePage === releasePage, 'Unexpected update publisher');
  const baseUrl = repository + '/releases/download/' + tag + '/';
  const file = manifest.installer;
  verifyFile(file, 'Carb-Setup-' + manifest.version + '-win-x64.exe');
  requireCondition(Array.isArray(file.parts) && file.parts.length <= 99 &&
    (!file.parts.length || manifest.distribution.host === 'gitee'), 'Invalid update part count');
  const parts = file.parts.length ? file.parts : [file];
  if (file.parts.length) requireCondition(file.url === releasePage || file.url === baseUrl + file.filename, 'Invalid installer page');
  let bytes = 0;
  for (const [index, part] of parts.entries()) {
    const filename = file.parts.length ? file.filename + '.part' + String(index + 1).padStart(2, '0') : file.filename;
    verifyFile(part, filename);
    requireCondition(part.url === baseUrl + filename, 'Unexpected update asset address');
    bytes += part.bytes;
  }
  requireCondition(bytes === file.bytes, 'Update parts do not match installer size');
  return { version: manifest.version, sha256: file.sha256, bytes, parts };
}

async function smallJson(response) {
  requireCondition(response.ok, 'Update server returned HTTP ' + response.status);
  let bytes = 0;
  const chunks = [];
  for await (const chunk of response.body) {
    bytes += chunk.length;
    requireCondition(bytes <= 512 * 1024, 'Update manifest is too large');
    chunks.push(chunk);
  }
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

export async function getFeed(fetcher, signal, currentVersion) {
  // A slow/unavailable origin must leave time for an independent mirror.
  let failure, matching;
  for (const url of [contentsApi, githubFeed, rawFeed]) {
    signal.throwIfAborted();
    if (url === rawFeed && matching) break;
    try {
      const response = await fetcher(url, {
        redirect: 'error', cache: 'no-store', credentials: 'omit',
        signal: AbortSignal.any([signal, AbortSignal.timeout(7_500)]),
      });
      const entry = await smallJson(response);
      let manifest = entry;
      if (url === contentsApi) {
        requireCondition(entry?.type === 'file' && entry.encoding === 'base64'
          && entry.path === 'release/windows-x64-current.json' && typeof entry.content === 'string', 'Incomplete update manifest');
        manifest = JSON.parse(Buffer.from(entry.content, 'base64').toString('utf8'));
      }
      // Old mirrors may still serve the previous release. Never call an old
      // feed "current" without trying the other official source.
      requireCondition(!newer(currentVersion, manifest?.version), 'Stale update manifest');
      requireCondition(releasedInstaller(manifest, '0.0.0'), 'Unpublished update manifest');
      if (url === contentsApi && currentVersion === manifest.version) {
        matching = manifest;
        continue;
      }
      return manifest;
    } catch (error) {
      signal.throwIfAborted();
      failure = error;
    }
  }
  if (matching) return matching;
  throw failure;
}

export async function downloadInstaller(release, directory, fetcher, signal, progress) {
  await mkdir(directory, { recursive: true });
  const target = path.join(directory, release.sha256 + '.exe');
  const pending = target + '.' + randomUUID() + '.tmp';
  const file = await open(pending, 'wx', 0o600);
  let bytes = 0;
  const full = createHash('sha256');
  try {
    try {
      for (const part of release.parts) {
        const response = await fetcher(part.url, { signal, credentials: 'omit', cache: 'no-store' });
        requireCondition(response.ok && (!response.url || new URL(response.url).protocol === 'https:'), 'Could not download the published update');
        const hash = createHash('sha256');
        let partBytes = 0;
        for await (const chunk of response.body) {
          partBytes += chunk.length;
          requireCondition(partBytes <= part.bytes, 'Downloaded update exceeds its declared size');
          hash.update(chunk);
          full.update(chunk);
          await file.writeFile(chunk);
          bytes += chunk.length;
          progress(Math.floor(bytes * 100 / release.bytes));
        }
        requireCondition(partBytes === part.bytes && hash.digest('hex') === part.sha256, 'Update part failed SHA-256 verification');
      }
      requireCondition(bytes === release.bytes && full.digest('hex') === release.sha256, 'Installer failed SHA-256 verification');
      await file.sync();
    } finally { await file.close(); }
    await rename(pending, target);
    return target;
  } finally { await rm(pending, { force: true }).catch(() => {}); }
}

async function writeJson(file, object) {
  const pending = file + '.' + randomUUID() + '.tmp';
  try {
    await writeFile(pending, JSON.stringify(object), { flag: 'wx', mode: 0o600 });
    await rename(pending, file);
  } finally { await rm(pending, { force: true }).catch(() => {}); }
}

async function readJson(file) {
  try { return JSON.parse(await readFile(file, 'utf8')); }
  catch (error) { if (error.code !== 'ENOENT') throw error; }
}

async function launchInstaller({ installer, release, directory, executable }) {
  const helper = path.join(directory, 'apply-update.ps1');
  const readyFile = path.join(directory, 'apply-' + randomUUID() + '.ready');
  await writeFile(helper, await readFile(new URL('./carb-apply-update.ps1', import.meta.url)));
  const powershell = path.join(process.env.SystemRoot, 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe');
  const child = spawn(powershell, ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', helper,
    '-Installer', installer, '-Sha256', release.sha256, '-Executable', executable, '-ParentId', String(process.pid),
    '-ReadyFile', readyFile, '-Bootstrap'], { cwd: directory, windowsHide: true, stdio: 'ignore', timeout: 20_000 });
  try {
    const [code] = await once(child, 'exit');
    requireCondition(code === 0 && /^\d+$/.test(await readFile(readyFile, 'utf8')), 'The Windows update helper did not start.');
  } finally {
    await rm(readyFile, { force: true }).catch(() => {});
  }
}

export async function createWindowsUpdates({ directory, currentVersion, fetcher, executable,
  quit, safeToRestart, isWorkbenchReady, report = () => {}, launch = launchInstaller, readFeed = getFeed }) {
  const cache = path.join(directory, 'updates');
  const preference = path.join(cache, 'preference.json');
  const attempt = path.join(cache, 'last-apply.json');
  await mkdir(cache, { recursive: true });
  let mode = 'automatic';
  let lastAttempt;
  try {
    const saved = await readJson(preference);
    if (saved) mode = saved.mode === 'automatic' ? 'automatic' : 'manual';
    lastAttempt = await readJson(attempt);
  } catch (error) { mode = 'manual'; report(error); }
  let state = { status: 'idle', currentVersion, mode };
  const listeners = new Set();
  let timer, currentJob, aborter, backgroundJob, release, installer;
  let started = false, stopped = false, installing = false;
  let preferenceWrites = Promise.resolve();
  const emit = (status, fields = {}) => {
    state = { status, currentVersion, mode, ...fields };
    for (const notify of listeners) notify({ ...state });
    return state;
  };
  const schedule = (delay = hour) => {
    clearTimeout(timer);
    if (started && !stopped && mode === 'automatic') {
      timer = setTimeout(() => { void check('background'); }, delay);
      timer.unref?.();
    }
  };
  const install = async (automatic = false) => {
    if (stopped || installing || state.status !== 'ready' || !safeToRestart(automatic)) return false;
    if (automatic && (mode !== 'automatic' || (lastAttempt?.sha256 === release.sha256 && Date.now() - lastAttempt.at < 6 * hour))) return false;
    installing = true;
    try {
      lastAttempt = { sha256: release.sha256, at: Date.now() };
      await writeJson(attempt, lastAttempt);
      if (stopped || !safeToRestart(automatic) || (automatic && mode !== 'automatic')) {
        lastAttempt = { sha256: release.sha256, at: 0 };
        await writeJson(attempt, lastAttempt);
        installing = false;
        return false;
      }
      await launch({ installer, release, directory: cache, executable });
      quit();
      return true;
    } catch (error) { installing = false; report(error); emit('error', { error: error.message }); return false; }
  };
  const check = (origin = 'user') => {
    if (stopped || (origin === 'background' && mode !== 'automatic')) return Promise.resolve(state);
    if (origin === 'background' && !isWorkbenchReady()) { schedule(30_000); return Promise.resolve(state); }
    if (currentJob) return currentJob;
    if (state.status === 'ready') {
      if (origin === 'background') void install(true);
      schedule(30_000);
      return Promise.resolve(state);
    }
    aborter = new AbortController();
    const signal = aborter.signal;
    backgroundJob = origin === 'background';
    currentJob = (async () => {
      try {
        emit('checking');
        const manifest = await readFeed(fetcher, AbortSignal.any([signal, AbortSignal.timeout(25_000)]), currentVersion);
        release = releasedInstaller(manifest, currentVersion);
        signal.throwIfAborted();
        if (!release) return emit('current');
        emit('downloading', { version: release.version, progress: 0 });
        installer = await downloadInstaller(release, cache, fetcher,
          AbortSignal.any([signal, AbortSignal.timeout(30 * 60_000)]), percent => {
            if (percent !== state.progress) emit('downloading', { version: release.version, progress: percent });
          });
        signal.throwIfAborted();
        emit('ready', { version: release.version });
        if (mode === 'automatic') await install(true);
      } catch (error) {
        if (signal.aborted) { emit('idle'); }
        else { report(error); emit('error', { error: error.message }); }
      } finally {
        currentJob = undefined;
        schedule(state.status === 'ready' ? 30_000 : hour);
      }
      return state;
    })();
    return currentJob;
  };
  return {
    state: () => ({ ...state }), subscribe: fn => { listeners.add(fn); return () => listeners.delete(fn); },
    check, install: () => install(false),
    start() { started = true; schedule(60_000); },
    resume() { schedule(15_000); },
    setMode(next) {
      requireCondition(['automatic', 'manual'].includes(next), 'Unknown update mode');
      const persist = preferenceWrites.then(async () => {
        await writeJson(preference, { mode: next });
        mode = next;
        if (mode === 'manual' && backgroundJob) aborter?.abort();
        state = { ...state, mode };
        for (const listener of listeners) listener({ ...state });
        schedule(15_000);
        return mode;
      });
      preferenceWrites = persist.catch(() => {});
      return persist;
    },
    prepareForQuit() { stopped = true; clearTimeout(timer); },
    async dispose() { stopped = true; clearTimeout(timer); aborter?.abort(); await currentJob; await preferenceWrites; listeners.clear(); }
  };
}
