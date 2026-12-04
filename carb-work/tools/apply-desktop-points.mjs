import assert from 'node:assert/strict';
import { copyFile, readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { replaceOnce } from './prepare-brand.mjs';

const overlay = new URL('../overlay/resources/web/assets/', import.meta.url);
const configName = 'carb-points-config.mjs';
const configPattern = /^export const pointsApiOrigin = (['"])([^'"]+)\1;\s*$/;
const metaPattern = /<meta name="carb-points-api-origin" content="([^"]*)">/;
const qrOrigin = 'https://mobilecodec.alipay.com';
const localOrigin = 'http://127.0.0.1:18787';
const adminTool = new URL('../../scripts/configure-desktop-points.ps1', import.meta.url);

function checkedOrigin(value, localTest = false) {
  if (!value) return '';
  const url = new URL(value);
  assert(value === url.origin || value === url.origin + '/', 'Expected a service origin without a path or credentials');
  assert(/^(?:https?):\/\/(?:[a-z0-9.-]+|\[[a-f0-9:]+\])(?::[0-9]+)?$/i.test(url.origin), 'Unexpected service hostname');
  assert(url.protocol === 'https:' || (localTest && url.protocol === 'http:' && url.hostname === '127.0.0.1'),
    'Use HTTPS for the merchant service, or --local for the local test build');
  return url.origin;
}

function configurePolicy(index, oldOrigin, origin) {
  function update(directive, remove, add) {
    const match = new RegExp('\\b' + directive + ' ([^";]+)').exec(index);
    assert(match, 'Missing renderer CSP ' + directive);
    const sources = match[1].split(/\s+/).filter(item => item && item !== remove);
    if (add) sources.push(add);
    const policy = directive + ' ' + [...new Set(sources)].join(' ');
    index = replaceOnce(index, match[0], policy);
  }
  update('connect-src', oldOrigin, origin);
  update('img-src', null, qrOrigin);
  const meta = '<meta name="carb-points-api-origin" content="' + origin + '">';
  if (metaPattern.test(index)) index = index.replace(metaPattern, meta);
  else index = replaceOnce(index, '</head>', '  ' + meta + '\n  </head>');
  const css = '<link rel="stylesheet" href="./assets/carb-points.css">';
  if (!index.includes(css)) index = replaceOnce(index, '</head>', '  ' + css + '\n  </head>');
  return index;
}

export async function applyDesktopPoints(web, requestedOrigin, { localTest = false } = {}) {
  const origin = checkedOrigin(localTest ? localOrigin : requestedOrigin, localTest);
  const assets = path.join(web, 'assets');
  const settingsPath = path.join(assets, 'Settings-CdgxHJV3.js');
  const indexPath = path.join(web, 'index.html');
  const configPath = path.join(assets, configName);
  const [index, existingSettings, oldConfig, js, css] = await Promise.all([
    readFile(indexPath, 'utf8'), readFile(settingsPath, 'utf8'),
    readFile(configPath, 'utf8').catch(error => {
      if (error.code !== 'ENOENT') throw error;
      return null;
    }),
    readFile(new URL('carb-points.mjs', overlay)), readFile(new URL('carb-points.css', overlay)),
  ]);
  // Earlier test builds stored their single origin in a generated module instead.
  const oldOrigin = checkedOrigin(index.match(metaPattern)?.[1] ?? oldConfig?.match(configPattern)?.[2], true);
  const settingsImport = 'import { openPoints as __carbOpenPoints } from "./carb-points.mjs";';
  const label = '(__testLocale() === "zh-CN" ? "积分充值" : __testLocale() === "ja" ? "ポイント購入" : "Buy points")';
  const anchor = '__carbUpdatesSettingsButton(),i.showDebug?';
  const button = '__carbUpdatesSettingsButton(),__carbSettingsLinkButton(' + label + ',__carbOpenPoints),i.showDebug?';
  const settings = existingSettings.includes(settingsImport)
    ? existingSettings : settingsImport + '\n' + replaceOnce(existingSettings, anchor, button);
  assert(settings.includes(button), 'Missing points button in desktop Settings');
  const updatedIndex = configurePolicy(index, oldOrigin, origin);

  await writeFile(path.join(assets, 'carb-points.mjs'), js);
  await writeFile(path.join(assets, 'carb-points.css'), css);
  await copyFile(new URL(configName, overlay), configPath);
  await writeFile(indexPath, updatedIndex);
  await writeFile(settingsPath, settings);
  return origin;
}

export async function installPointsAdminTool(payload) {
  await copyFile(adminTool, path.join(payload, 'Configure-CarbPoints.ps1'));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [, , payload, origin] = process.argv;
  assert(payload && process.argv.length <= 4, 'Usage: node carb-work/tools/apply-desktop-points.mjs <prepared-runtime> [https-origin | --local]');
  const localTest = origin === '--local';
  const applied = await applyDesktopPoints(path.resolve(payload, 'resources/web'), origin, { localTest });
  if (!localTest) await installPointsAdminTool(path.resolve(payload));
  console.log('Carb Windows points service: ' + (applied || 'not yet configured'));
}
