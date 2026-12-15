// Launch a packaged Windows build with a disposable user directory and the built-in startup harness.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

assert.equal(process.platform, 'win32', 'Run on Windows');
const version = JSON.parse(await readFile(new URL('../package.json', import.meta.url))).version;
const runtime = resolve(process.argv[2] || '.build/Carb-' + version);
const dir = await mkdtemp(join(tmpdir(), 'carb-release-check-'));
const web = join(dir, 'resources', 'web');
const index = join(web, 'index.html');
const env = Object.fromEntries(Object.entries(process.env).filter(([k]) => !/^(CARB_|HARNESS_|ELECTRON_RUN_AS_NODE$)/i.test(k)));
const ports = [createServer(), createServer()];
for (const server of ports) {
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
}
const [corePort, port] = ports.map(s => s.address().port);
await Promise.all(ports.map(server => new Promise(done => server.close(done))));
const debug = async path => (await fetch('http://127.0.0.1:' + port + path, { signal: AbortSignal.timeout(2000) })).json();

async function connect(url) {
  assert.equal(new URL(url).host, '127.0.0.1:' + port);
  const socket = new WebSocket(url);
  await once(socket, 'open');
  const pending = new Map();
  let seq = 0;
  socket.addEventListener('message', event => {
    const data = JSON.parse(event.data);
    pending.get(data.id)?.(data);
    pending.delete(data.id);
  });
  return {
    close: () => socket.close(),
    send: (method, params = {}) => new Promise((resolve, reject) => {
      const id = ++seq;
      const timer = setTimeout(() => { pending.delete(id); reject(new Error(method + ' timed out')); }, 7000);
      pending.set(id, data => {
        clearTimeout(timer);
        if (data.error) reject(new Error(data.error.message));
        else resolve(data.result);
      });
      socket.send(JSON.stringify({ id, method, params }));
    }),
  };
}

let child, closed, page, logs = '';
async function wait(fn, label, limit = 15000) {
  const end = Date.now() + limit;
  let error;
  while (Date.now() < end && child.exitCode === null) {
    try {
      const result = await fn();
      if (result) return result;
    } catch (e) { error = e; }
    await delay(120);
  }
  throw new Error(label + ' failed. ' + (error?.message || 'Exit code ' + child.exitCode));
}

async function evaluate(expression) {
  const response = await page.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (response.exceptionDetails) throw new Error(response.exceptionDetails.exception?.description || 'Renderer error');
  return response.result.value;
}
const click = selector => evaluate('document.querySelector(' + JSON.stringify(selector) + ').click()');
const exists = selector => evaluate('Boolean(document.querySelector(' + JSON.stringify(selector) + '))');
const dialog = 'dialog.carb-update-dialog[open]';
const updateEntry = "Array.from(document.querySelectorAll('.settings__nav button')).find(b => ['检查更新', 'Check for updates', '更新を確認'].includes(b.textContent.trim()))";
async function openSettings() {
  await wait(() => evaluate('!!(' + updateEntry + ')'), 'Updates entry');
  await evaluate(updateEntry + '.click()');
  await wait(() => exists(dialog + ' input:checked:enabled'), 'Windows update preference');
  const text = await evaluate("document.querySelector('dialog.carb-update-dialog').innerText");
  assert(text.includes('Carb ' + version), 'Wrong version displayed in update dialog');
  assert.match(text, /下载最新版本|Download latest release|最新版をダウンロード/);
}
try {
  await cp(join(runtime, 'resources/web'), web, { recursive: true });
  const html = await readFile(index, 'utf8');
  assert(html.includes('ws://127.0.0.1:16481'));
  assert.doesNotMatch(html, /carb-points|connect-src[^;]*https?:/i);
  await writeFile(index, html.replaceAll('ws://127.0.0.1:16481', 'ws://127.0.0.1:' + corePort));
  Object.assign(env, {
    CARB_DESKTOP_DATA_DIR: join(dir, 'profile'), CARB_DATA_DIR: join(dir, 'profile'),
    CARB_GLOBAL_SKILLS_DIR: join(dir, 'skills'), CARB_STARTUP_RENDERER: index,
    HARNESS_DEBUG_PORT: String(port), HARNESS_STARTUP_STARTED_AT: String(Date.now()),
    HARNESS_STARTUP_SETTLE_MS: '180000',
  });
  child = spawn(join(runtime, 'Carb.exe'), [], { env, cwd: runtime, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
  closed = once(child, 'exit');
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', s => { logs = (logs + s).slice(-64000); });
  }
  const target = await wait(async () => {
    if (logs.includes('[startup] projects-ready')) {
      return (await debug('/json/list')).find(t => t.type === 'page' && t.url.endsWith('/index.html'));
    }
  }, 'Carb startup', 75000);
  page = await connect(target.webSocketDebuggerUrl);
  await wait(() => exists('button.account-card__settings'), 'Account settings');
  await click('button.account-card__settings');
  await openSettings();
  assert.doesNotMatch(await evaluate('document.body.innerText'), /积分充值|购买积分|永久买断|Buy points|ポイント購入/i);
  await click(dialog + ' input[value=manual]');
  await wait(() => evaluate("(async () => (await window.carb.getUpdateState()).mode === 'manual')()"), 'Save manual mode');
  await click(dialog + ' [data-close]');
  await wait(async () => !await exists('dialog.carb-update-dialog'), 'Close settings');
  await openSettings();
  assert(await exists(dialog + ' input[value=manual]:checked'));
  const hint = await evaluate("document.querySelector('dialog .carb-update-mode p').textContent");
  assert.match(hint, /由你选择|You choose|自分で決め/);
  if (process.env.RELEASE_CHECK_SCREENSHOT) {
    const shot = await page.send('Page.captureScreenshot', { format: 'png' });
    await writeFile(process.env.RELEASE_CHECK_SCREENSHOT, Buffer.from(shot.data, 'base64'));
  }
  await click(dialog + ' [data-close]');
  console.log('Carb ' + version + ' passed startup, purchase removal and manual update preference checks.');
} catch (error) {
  console.error(error.message, Array.from(logs.matchAll(/\[startup\] [a-z-]+/g), m => m[0]).slice(-6));
  if (page) console.error('Settings:', await evaluate("Array.from(document.querySelectorAll('.settings__nav button')).map(b=>b.textContent)").catch(() => []));
  process.exitCode = 1;
} finally {
  page?.close();
  if (child?.pid && child.exitCode === null) {
    try {
      const browser = await connect((await debug('/json/version')).webSocketDebuggerUrl);
      await browser.send('Browser.close').catch(() => {});
      browser.close();
    } catch { /* The test app may already be closing. */ }
    await Promise.race([closed, delay(10000, null, { ref: false })]);
    if (child.exitCode === null && child.signalCode === null) {
      child.kill();
      await closed;
    }
  }
  await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 500 });
}
