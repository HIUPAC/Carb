import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, readdir, stat } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const appRoot = path.join(root, 'app');
const packageMetadata = JSON.parse(await readFile(path.join(root, 'package.json'), 'utf8'));
const version = packageMetadata.version;
assert.match(version, /^\d+\.\d+\.\d+$/, 'Repository version must be a numeric three-part version');
const manifest = JSON.parse(await readFile(path.join(appRoot, 'snapshot-manifest.json'), 'utf8'));
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
assert.equal(manifest.version, version, 'Snapshot version must match package.json');
assert.equal(manifest.sourceRelease, `Carb-${version}`);
assert.equal(manifest.sourceAsar.path, 'resources/app.asar');
assert.match(manifest.sourceAsar.sha256, /^[a-f0-9]{64}$/);
assert.match(manifest.sourceAsar.headerSha256, /^[a-f0-9]{64}$/);
assert.equal(manifest.files.length, manifest.fileCount);
let totalBytes = 0;
const members = new Set();
for (const record of manifest.files) {
  assert(!path.isAbsolute(record.path) && !record.path.includes('\\'));
  assert(!record.source.split('/').includes('..') && !path.isAbsolute(record.source) && !/^[a-z]:[\\/]/i.test(record.source) && !record.source.includes('\\'),
    'Snapshot source must be relative to the release payload: ' + record.path);
  const full = path.resolve(appRoot, record.path);
  assert(full.startsWith(appRoot + path.sep), 'Snapshot path escapes app/');
  assert(!members.has(record.path), 'Duplicate snapshot member: ' + record.path);
  members.add(record.path);
  const bytes = await readFile(full);
  assert.equal(bytes.length, record.bytes, 'Snapshot length changed: ' + record.path);
  assert.equal(sha256(bytes), record.sha256, 'Snapshot hash changed: ' + record.path);
  totalBytes += bytes.length;
}
assert.equal(totalBytes, manifest.totalBytes);
assert(!members.has('asar/node_modules/@anthropic-ai/claude-agent-sdk/sdk.mjs'));
const appMetadata = JSON.parse(await readFile(path.join(appRoot, 'asar/package.json'), 'utf8'));
assert.equal(appMetadata.version, version, 'Application snapshot version must match package.json');
assert.equal(appMetadata.productName, 'Carb');

const release = JSON.parse(await readFile(path.join(root, `release/windows-x64-${version}.json`), 'utf8'));
assert.equal(release.version, version, 'Release version must match package.json');
assert.equal(release.tag, `v${version}`);
assert.equal(release.platform, 'windows-x64');
assert.equal(release.installer.filename, `Carb-Setup-${version}-win-x64.exe`);
assert.equal(release.portable.filename, `Carb-${version}-win-x64-portable.zip`);
assert.equal(release.portable.rootDirectory, `Carb-${version}`);
for (const kind of ['installer', 'portable']) {
  const asset = release[kind];
  assert.match(asset.sha256, /^[a-f0-9]{64}$/);
  assert.equal(asset.url, 'https://github.com/HIUPAC/Carb/releases/download/' + release.tag + '/' + asset.filename);
  assert(asset.bytes > 0);
  const sidecar = await readFile(path.join(root, 'release', asset.filename + '.sha256'), 'utf8');
  assert.equal(sidecar.trim(), asset.sha256 + '  ' + asset.filename);
}
const releaseBase = 'https://gitee.com/hiupac/card/releases';
assert.equal(release.distribution.host, 'github');
assert.equal(release.distribution.releasePage, 'https://github.com/HIUPAC/Carb/releases/tag/' + release.tag);
assert.equal(release.distribution.giteeReleasePage, releaseBase + '/tag/' + release.tag);
assert.deepEqual(release.installer.parts, []);
const feedBytes = await readFile(path.join(root, 'release/windows-x64.json'));
const current = JSON.parse(await readFile(path.join(root, 'release/windows-x64-current.json')));
assert.deepEqual(current, release);
if (packageMetadata.repository.url === 'https://gitee.com/hiupac/card.git') {
  // Preserve the last complete Gitee-hosted installer feed for older clients.
  assert.equal(sha256(feedBytes), 'c5e616111c738e4ea5a476e44431bc889233409a6a09769f8a9621a6b0c4ab31');
  const feed = JSON.parse(feedBytes);
  assert.equal(feed.version, '5.6.14');
  assert.equal(feed.tag, 'v' + feed.version);
  assert.equal(feed.distribution.releasePage, releaseBase + '/tag/' + feed.tag);
  assert.equal(feed.installer.url, feed.distribution.releasePage);
  assert(feed.installer.parts.length > 0);
  for (const [i, part] of feed.installer.parts.entries()) {
    assert.equal(part.filename, feed.installer.filename + '.part' + String(i + 1).padStart(2, '0'));
    assert.equal(part.url, releaseBase + '/download/' + feed.tag + '/' + part.filename);
    assert.match(part.sha256, /^[a-f0-9]{64}$/);
    assert(Number.isInteger(part.bytes) && part.bytes > 0 && part.bytes < 100_000_000);
  }
  assert.equal(feed.installer.parts.reduce((sum, part) => sum + part.bytes, 0), feed.installer.bytes);
  for (const asset of [feed.installer, feed.portable]) {
    const sidecar = await readFile(path.join(root, 'release', asset.filename + '.sha256'), 'utf8');
    assert.equal(sidecar.trim(), asset.sha256 + '  ' + asset.filename);
  }
} else {
  assert.equal(packageMetadata.repository.url, 'https://github.com/HIUPAC/Carb.git');
  assert.deepEqual(JSON.parse(feedBytes), release);
}
const payloadManifest = release.installer.filename.replace(/\.exe$/, '.manifest.json');
const payload = JSON.parse(await readFile(path.join(root, 'release', payloadManifest), 'utf8'));
const checksums = await readFile(path.join(root, 'release/SHA256SUMS.txt'), 'utf8');
const indexName = 'artifacts-' + version + '.json';
const index = JSON.parse(await readFile(path.join(root, 'release', indexName)));
assert.equal(index.version, version);
assert.equal(index.tag, release.tag);
assert.deepEqual(index.distribution, release.distribution);
const assets = index.artifacts;
assert.deepEqual(assets.windowsInstaller, release.installer);
assert.deepEqual(assets.windowsPortable, release.portable);
assert.equal(assets.macArm64.filename, 'Carb-' + version + '-mac-arm64.zip');
assert.equal(assets.macIntel.filename, 'Carb-' + version + '-mac-x64.zip');
assert.equal(assets.android.filename, 'Carb-' + version + '-android.apk');
assert.equal(assets.android.applicationId, 'com.icewheel.carb');
assert.equal(assets.android.certificateSha256, 'bd1a18b72e417ef458a56135fbfb07635fa2a43351025e8a87988f33a84e9ea1');
const gradle = await readFile(path.join(root, 'android/app/build.gradle.kts'), 'utf8');
assert(gradle.includes('versionName = "' + version + '"'));
for (const field of ['versionCode', 'targetSdk', 'minSdk']) {
  assert(gradle.includes(field + ' = ' + assets.android[field]), field);
}
const site = await readFile(path.join(root, 'docs/index.html'), 'utf8');
const notes = await readFile(path.join(root, 'docs/RELEASE-v' + version + '.md'), 'utf8');
const expected = [];
for (const asset of Object.values(assets)) {
  assert(Number.isSafeInteger(asset.bytes) && asset.bytes > 0);
  assert.match(asset.sha256, /^[a-f0-9]{64}$/);
  assert.equal(asset.url, 'https://github.com/HIUPAC/Carb/releases/download/' + release.tag + '/' + asset.filename);
  assert(site.includes('href="' + asset.url + '"'), 'Missing download on landing page: ' + asset.filename);
  assert(notes.includes(asset.url) && notes.includes(asset.sha256), 'Incomplete release notes: ' + asset.filename);
  const row = asset.sha256 + '  ' + asset.filename;
  assert.equal((await readFile(path.join(root, 'release', asset.filename + '.sha256'), 'utf8')).trim(), row);
  expected.push(row);
}
for (const file of [payloadManifest, 'windows-x64-' + version + '.json', indexName]) {
  const bytes = await readFile(path.join(root, 'release', file));
  expected.push(sha256(bytes) + '  ' + file);
}
assert.deepEqual(checksums.trim().split(/\r?\n/), expected);
assert.equal(payload.version, release.version);
assert.equal(payload.installer, release.installer.filename);
assert.equal(payload.bytes, release.installer.bytes);
assert.equal(payload.sha256, release.installer.sha256);
assert.equal(payload.signatureStatus, release.installer.signatureStatus);
assert.equal(payload.payloadFileCount, payload.files.length);
assert.equal(payload.files.length, release.portable.files);
assert.equal(payload.files.reduce((sum, file) => sum + file.bytes, 0), payload.payloadBytes);
const payloadMembers = new Map(payload.files.map(record => [record.path, record]));
assert.equal(payloadMembers.size, payload.files.length, 'Duplicate payload manifest member');
assert.equal(payloadMembers.get(manifest.sourceAsar.path)?.sha256, manifest.sourceAsar.sha256,
  'Snapshot ASAR must match the release payload');
for (const record of manifest.files) {
  if (record.source.includes('::')) continue;
  const original = payloadMembers.get(record.source);
  assert(original, 'Snapshot source is missing from the release payload: ' + record.source);
  assert.equal(record.bytes, original.bytes, 'Snapshot source length changed: ' + record.path);
  assert.equal(record.sha256, original.sha256, 'Snapshot source hash changed: ' + record.path);
}

const documents = ['README.md', 'CONTRIBUTING.md', 'CHANGELOG.md',
  'app/README.md', 'carb-work/README.md', 'android/README.md', 'docs/BUILD.md', 'docs/WINDOWS-UPDATES.md',
  'docs/LICENSING.md', `docs/RELEASE-v${version}.md`, 'THIRD_PARTY_NOTICES.md'];
let localLinks = 0;
for (const filename of documents) {
  const full = path.join(root, filename);
  const text = await readFile(full, 'utf8');
  assert(!text.includes('\uFFFD'), 'Invalid Unicode in ' + filename);
  assert.equal((text.match(/^```/gm) ?? []).length % 2, 0, 'Unbalanced code fences: ' + filename);
  for (const match of text.matchAll(/\[[^\]]+\]\(([^\s)]+)\)/g)) {
    const target = match[1];
    if (/^(?:https?:|mailto:|#)/i.test(target)) continue;
    await stat(path.resolve(path.dirname(full), decodeURIComponent(target.split('#')[0])));
    localLinks++;
  }
}
assert((await readFile(path.join(root, 'LICENSE'), 'utf8')).includes('Apache License'));
assert((await readFile(path.join(root, 'NOTICE'), 'utf8')).includes('TasteCode'));
const overlay = await readdir(path.join(root, 'carb-work/overlay/asar/node_modules/@harness/server/dist'));
assert(overlay.includes('carb-skill-source.js'), 'Maintained overlay code is missing');
console.log(JSON.stringify({passed: true, version: release.version,
  snapshotFiles: members.size, snapshotBytes: totalBytes, localLinks,
  releaseAssets: Object.keys(assets),
  scope: 'Snapshot, release metadata, links and checksums in the repository.'}, null, 2));
