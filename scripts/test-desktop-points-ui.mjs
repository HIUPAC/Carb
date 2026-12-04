import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { copyFile, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { promisify } from 'node:util';
import { balanceStatus, createWallet, openPoints } from '../carb-work/overlay/resources/web/assets/carb-points.mjs';
import { applyDesktopPoints, installPointsAdminTool } from '../carb-work/tools/apply-desktop-points.mjs';

const original = 'a'.repeat(43);
const recovered = 'b'.repeat(43);
const tier = { points: 50, price: '6.80', sku_id: 'merchant-sku-3' };
const qr = { qr_url: 'https://mobilecodec.alipay.com/show.htm?code=checkout', expires_at: '2030-01-01T00:00:00Z' };
const response = (value, status = 200) => Response.json(value, { status });

function fixture(handler, origin = 'https://points.example') {
  const values = new Map();
  const calls = [];
  let counter = 0;
  const storage = {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
  };
  let previous = Promise.resolve();
  const locks = { request: (_name, task) => {
    const next = previous.then(task);
    previous = next.catch(() => {});
    return next;
  } };
  const options = {
    origin, storage, locks, uuid: () => '00000000-0000-4000-a000-' + String(++counter).padStart(12, '0'),
    fetcher: async (url, options) => {
      const path = new URL(url).pathname;
      const data = options.body ? JSON.parse(options.body) : null;
      calls.push({ path, data, options });
      if (path === '/v1/account') return response({ token: original });
      return handler(path, data, options);
    },
  };
  return { calls, options, wallet: () => createWallet(options) };
}

test('opening the wallet twice resolves to the same persisted account', async () => {
  const app = fixture();
  const [a, b] = await Promise.all([app.wallet().account(), app.wallet().account()]);
  assert.equal(a, original);
  assert.equal(a, b);
  assert.equal(app.calls.length, 1);
  assert.equal(app.calls[0].options.credentials, 'omit');
});

test('uses authenticated catalog prices, and rejects malformed or duplicate tiers', async () => {
  let packages = [tier];
  const app = fixture((_path, _data, { headers }) => {
    assert.equal(headers.Authorization, 'Bearer ' + original);
    return response({ packages });
  });
  const wallet = app.wallet();
  assert.deepEqual(await wallet.packages(await wallet.account()), [tier]);
  for (const malformed of [[tier, tier], [{ ...tier, points: 200 }], [{ ...tier, price: '0.00' }]]) {
    packages = malformed;
    await assert.rejects(wallet.packages(original));
  }
});

test('persisting the request before checkout allows exact retries after disconnect and restart', async () => {
  let failed = false;
  const app = fixture((path) => {
    assert.equal(path, '/v1/purchases');
    if (!failed) { failed = true; throw new TypeError('offline'); }
    return response(qr);
  });
  const wallet = app.wallet();
  const token = await wallet.account();
  const first = await wallet.reserve(token, tier);
  await assert.rejects(wallet.checkout(token, first));
  const reopened = app.wallet();
  const same = await reopened.reserve(token, { ...tier, points: 500 });
  assert.deepEqual(same, first);
  assert.deepEqual(await reopened.checkout(token, same), { url: qr.qr_url, expires: Date.parse(qr.expires_at) });
  assert.deepEqual(app.calls[1].data, app.calls[2].data);
  await reopened.finish(token, 'another-id');
  assert.equal(reopened.read().pending.request_id, first.request_id);
  await reopened.finish(token, same.request_id);
  const next = await reopened.reserve(token, tier);
  assert.notEqual(next.request_id, first.request_id);
});

test('a failed restore leaves the account intact, and a pending checkout survives a restore attempt', async () => {
  let valid = false;
  const app = fixture(() => valid ? response({ total: 90, remaining: 72 }) : response({}, 401));
  const wallet = app.wallet();
  await wallet.account();
  await assert.rejects(wallet.restore(recovered));
  assert.equal(wallet.read().token, original);
  const pending = await wallet.reserve(original, tier);
  valid = true;
  await assert.rejects(wallet.restore(recovered));
  assert.deepEqual(wallet.read().pending, pending);
  await wallet.finish(original, pending.request_id);
  assert.equal((await wallet.restore(recovered)).remaining, 72);
  assert.equal(wallet.read().token, recovered);
});

test('does not invent a zero balance for a failed quota lookup, and rejects untrusted QR images', async () => {
  const app = fixture(path => path === '/v1/balance' ? response({ total: 60 }) :
    response({ ...qr, qr_url: 'https://other.example/qr' }));
  const wallet = app.wallet();
  const token = await wallet.account();
  await assert.rejects(wallet.balance(token));
  await assert.rejects(wallet.checkout(token, await wallet.reserve(token, tier)));
  assert.ok(wallet.read().pending);
});

test('blocks purchase when profile cannot persist account or pending request', async () => {
  const app = fixture();
  const wallet = app.wallet();
  await wallet.account();
  app.options.storage.setItem = () => { throw new Error('no space'); };
  await assert.rejects(wallet.reserve(original, tier));
  assert.deepEqual(app.calls.map(call => call.path), ['/v1/account']);
});

test('explains missing merchant setup locally and keeps unrelated service errors generic', async () => {
  let detail = '支付宝商户配置尚未就绪';
  const handler = () => response({ detail }, 503);
  const local = fixture(handler, 'http://127.0.0.1:18787').wallet();
  const remote = fixture(handler).wallet();
  await assert.rejects(local.packages(original), /%LOCALAPPDATA%\\CarbPoints\\merchant\.json.+重启/);
  await assert.rejects(remote.packages(original), /联系服务管理员完成配置/);
  detail = '其他错误';
  await assert.rejects(local.packages(original), /积分服务暂不可用/);
});

test('only a confirmed increase over an earlier balance displays a credit change', () => {
  assert.match(balanceStatus(undefined, 500), /余额已更新/);
  assert.match(balanceStatus(500, 500), /余额已更新/);
  assert.match(balanceStatus(500, 480), /余额已更新/);
  assert.equal(balanceStatus(480, 530), '可用积分增加了 50，当前余额 530。');
});

test('an unconfigured release opens all three disabled tiers without fetching or touching a wallet', t => {
  const fields = new Map();
  function element() {
    return {
      children: [], setAttribute() {}, addEventListener() {},
      append(...nodes) { this.children.push(...nodes); }, replaceChildren() { this.children = []; },
      showModal() { this.open = true; },
      querySelector(selector) {
        if (!fields.has(selector)) fields.set(selector, element());
        return fields.get(selector);
      },
    };
  }
  t.mock.method(globalThis, 'fetch', () => { throw new Error('Unexpected request'); });
  const globals = { document: { createElement: element, body: element() }, window: { addEventListener() {} } };
  for (const [name, value] of Object.entries(globals)) {
    Object.defineProperty(globalThis, name, { value, configurable: true });
    t.after(() => { delete globalThis[name]; });
  }
  openPoints();
  const tiers = fields.get('[data-plans]').children;
  assert.deepEqual(tiers.map(button => button.children[0].textContent), ['50 积分', '100 积分', '500 积分']);
  assert.ok(tiers.every(button => button.disabled));
  assert.equal(fields.get('[data-refresh]').disabled, true);
  assert.equal(fields.get('[data-account]').hidden, true);
  assert.match(fields.get('[data-status]').textContent, /尚未开通/);
  assert.equal(globalThis.fetch.mock.callCount(), 0);
});

test('official and local builds set isolated service origins and exact renderer policies', async t => {
  const root = await mkdtemp(path.join(os.tmpdir(), 'carb-renderer-test-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  const web = path.join(root, 'resources/web');
  const assets = path.join(web, 'assets');
  await mkdir(assets, { recursive: true });
  const source = new URL('../app/resources/web/', import.meta.url);
  await copyFile(new URL('index.html', source), path.join(web, 'index.html'));
  await copyFile(new URL('assets/Settings-CdgxHJV3.js', source), path.join(assets, 'Settings-CdgxHJV3.js'));
  const getIndex = () => readFile(path.join(web, 'index.html'), 'utf8');
  const local = 'http://127.0.0.1:18787';
  await applyDesktopPoints(web, undefined, { localTest: true });
  assert.ok((await getIndex()).includes('content="' + local + '"'));
  await applyDesktopPoints(web);
  const idle = await getIndex();
  assert.ok(idle.includes('name="carb-points-api-origin" content=""'));
  assert.ok(!idle.includes(local));
  assert.match(idle, /ws:\/\/127\.0\.0\.1:\d+/);
  await assert.rejects(applyDesktopPoints(web, local));
  await applyDesktopPoints(web, 'https://merchant.example');
  assert.match(await getIndex(), /connect-src [^";]* https:\/\/merchant\.example[;"]/);
  if (process.platform === 'win32') {
    const run = promisify(execFile);
    await installPointsAdminTool(root);
    await writeFile(path.join(root, 'Carb.exe'), '');
    const ps = (...args) => run('powershell.exe', ['-NoProfile', '-NonInteractive', '-File', path.join(root, 'Configure-CarbPoints.ps1'), ...args]);
    await ps('https://payments.example:8443');
    const configured = await getIndex();
    assert.equal(configured.match(/https:\/\/payments\.example:8443/g).length, 2);
    assert.ok(!configured.includes('https://merchant.example'));
    await assert.rejects(ps('http://bad.example'));
    assert.equal(await getIndex(), configured);
    await ps('-Disable');
    assert.equal(await getIndex(), idle);
  }
});
