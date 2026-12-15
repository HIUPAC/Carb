// Assert the removal in the shipped snapshot, the staging overlays and the Android client.
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const retired = ['carb-points.css', 'carb-points-config.mjs', 'carb-points.mjs'];
const tokens = /carb-points(?:[."'-]|$)|carbpoints\.ps1|积分充值|购买积分|永久买断|buy points|ポイント購入|\/v1\/purchases|PointsPanel|BuyoutPanel|POINTS_API_ORIGIN/i;
const read = path => readFile(join(root, path), 'utf8');
const clean = async file => assert(!tokens.test(await read(file)), 'Retired purchase integration in ' + file);
const payload = JSON.parse(await read('release/Carb-Setup-' + JSON.parse(await read('package.json')).version + '-win-x64.manifest.json'));
const snapshot = JSON.parse(await read('app/snapshot-manifest.json'));
for (const record of [...payload.files, ...snapshot.files]) {
  assert(!tokens.test(record.path), 'Retired asset in package: ' + record.path);
}
for (const dir of ['app', 'carb-work/overlay']) {
  const assets = dir + '/resources/web/assets';
  const entries = await readdir(join(root, assets));
  for (const name of retired) assert(!entries.includes(name), name + ' must stay removed');
  const settings = entries.filter(name => /^Settings-.*\.js$/.test(name));
  assert(settings.length > 0, 'Missing settings renderer');
  for (const name of settings) await clean(assets + '/' + name);
}
for (const file of ['app/resources/web/index.html', 'carb-work/tools/stage-carb.mjs',
  'android/app/build.gradle.kts', 'android/app/src/main/AndroidManifest.xml']) await clean(file);
const html = await read('app/resources/web/index.html');
assert.equal(html.match(/connect-src\s+([^;]*)/)?.[1].trim(), "'self' ws://127.0.0.1:16481",
  'Desktop renderer connections must stay on the local core');
for (const relativePath of ['asar/dist/carb-win-updates.mjs', 'resources/web/assets/carb-update-controls.mjs',
  'resources/web/assets/carb-update-controls.css']) {
  assert.equal(await read('app/' + relativePath), await read('carb-work/overlay/' + relativePath),
    'Overlay is out of sync: ' + relativePath);
}
const installer = await read('carb-work/installer/Carb.iss');
const deletion = installer.split('[InstallDelete]')[1]?.split(/\n\[/)[0] || '';
for (const file of ['Configure-CarbPoints.ps1', ...retired.map(name => 'resources\\web\\assets\\' + name)]) {
  assert(deletion.includes('Type: files; Name: "{app}\\' + file + '"'), 'Upgrade must retire ' + file);
}
const code = join(root, 'android/app/src/main/java');
for (const file of await readdir(code, { recursive: true })) {
  if (file.endsWith('.kt')) await clean(relative(root, join(code, file)));
}
console.log('Verified the removal of purchase UI, network configuration, Android routes and legacy installer files.');
