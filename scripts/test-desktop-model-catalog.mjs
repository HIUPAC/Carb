import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { catalogModelRequest, connectionModels, defaultModelVisibility } from '../app/resources/web/assets/carb-model-catalog.mjs';

const models = Array.from({ length: 33 }, (_, index) => ({
  id: 'deployment-' + index, displayName: 'Deployment ' + index, isDefault: index === 0
}));
models[31].id = 'gpt-5.4';
models[32].id = 'tenant/gpt-6.2';
const rows = connectionModels(models, 'private/manual');
assert.deepEqual(rows.map(row => row.id), [...models.map(row => row.id), 'private/manual']);
assert.deepEqual(rows.filter(row => row.isDefault).map(row => row.id), ['private/manual']);
assert.equal(models[0].isDefault, true);
assert.deepEqual(defaultModelVisibility(rows.map(model => ({ model, key: model.id }))).hidden, new Set());
assert.deepEqual(defaultModelVisibility([
  { key: 'old', model: { deprecated: true } },
  { key: 'saved', model: { deprecated: true, isDefault: true } }
]).hidden, new Set(['old']));
assert.deepEqual(connectionModels([], '').map(model => model.id), []);
assert.deepEqual(connectionModels(models.slice(0, 2), models[1].id).map(model => model.isDefault), [false, true]);
assert.deepEqual(connectionModels(models.slice(0, 2)).map(model => model.id), ['deployment-0', 'deployment-1']);

const log = [];
const transport = { request(method, params) { log.push([method, params]); } };
const request = catalogModelRequest(transport, true);
const a = { provider: 'codex', accountId: 'A' };
const b = { provider: 'codex', accountId: 'B' };
request(a); request(b); request(a);
catalogModelRequest(transport, false)(a);
assert.deepEqual(log, [
  ['models.list', { ...a, refresh: true }], ['models.list', { ...b, refresh: true }],
  ['models.list', a], ['models.list', a]
]);
log.length = 0;
const apiA = { provider: 'api', connectionId: 'a' };
const apiB = { provider: 'api', connectionId: 'b' };
request(apiA); request(apiB); request(apiA);
catalogModelRequest(transport, false)(apiB);
assert.deepEqual(log, [
  ['connections.models', { connectionId: 'a' }], ['connections.models', { connectionId: 'b' }],
  ['connections.models', { connectionId: 'a', preferCached: true }],
  ['connections.models', { connectionId: 'b', preferCached: true }]
]);
for (const directory of ['app/resources/web/assets', 'carb-work/overlay/resources/web/assets']) {
  const root = new URL('../' + directory + '/', import.meta.url);
  const asset = filename => readFile(new URL(filename, root), 'utf8');
  const [renderer, settings, wizard, connections] = await Promise.all([
    asset('index-dY3kjCLH.js'), asset('Settings-CdgxHJV3.js'), asset('Onboarding-Bx0aaqrc.js'), asset('test-api-connections.js')
  ]);
  assert.match(renderer, /__carbConnectionModels\(result\?\.models\?\?\[\],connection.defaultModel\)/);
  assert.match(renderer, /__carbCatalogRequest\(t,modelRefresh.current.catalog\)/);
  assert.match(renderer, /await listModels\(\{provider:`api`,connectionId:connection.id\}\)/);
  const workflow = await asset('test-document-workflow.js');
  assert.match(workflow, /rpc\('connections.models', \{ connectionId: selected.id, preferCached \}\)/);
  assert.match(workflow, /refresh.addEventListener\('click', \(\) => void loadModels\(false\)\)/);
  assert.match(settings, /onConnectionsChanged\(true\)/);
  assert.match(wizard, /carb-open-api-connections/);
  assert.match(connections, /connections.previewModels/);
  assert.match(connections, /carb-open-api-connections/);
}
console.log('Model visibility, per-account refresh, manual/default choices, and renderer entry points passed.');
