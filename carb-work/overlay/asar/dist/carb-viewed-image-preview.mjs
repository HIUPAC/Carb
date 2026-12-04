import { createHmac, timingSafeEqual } from 'node:crypto';
import { open, realpath, stat } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { CODEX_ACCOUNT_HOME } from '../node_modules/@harness/adapter-codex/dist/account-home.js';
import { allowedFile, jsonLines } from '../node_modules/@harness/adapter-codex/dist/rollout-files.js';

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const locating = new Map();

function validContext(context) {
  return typeof context?.threadId === 'string' && context.threadId.length <= 180 &&
    /^[\w:-]+$/.test(context.threadId) && typeof context.itemId === 'string' &&
    /^[\w:-]{1,180}$/.test(context.itemId);
}

async function locateThread(dataDir, threadId) {
  const { DatabaseSync } = await import('node:sqlite');
  const db = new DatabaseSync(path.join(dataDir, 'carb.db'), { readOnly: true });
  let row;
  try {
    row = db.prepare(`SELECT t.provider_session_id, t.account_id, h.session_id, h.metadata,
      a.id AS known_account, a.home, a.managed
      FROM threads t LEFT JOIN provider_history h ON h.thread_id=t.id AND h.provider='codex'
      LEFT JOIN provider_accounts a ON a.id=t.account_id AND a.provider='codex'
      WHERE t.id=? AND t.provider='codex'`).get(threadId);
  } finally {
    db.close();
  }
  if (!row) return;
  const sessionId = row.provider_session_id || row.session_id || threadId;
  if (!uuid.test(sessionId)) return;
  let home = CODEX_ACCOUNT_HOME.defaultHome();
  if (row.account_id && row.account_id !== 'default') {
    if (!row.known_account || !/^[a-z0-9][a-z0-9-]{0,63}$/.test(row.account_id)) return;
    home = row.managed ? path.join(dataDir, 'accounts', 'codex', row.account_id) : row.home;
  }
  if (typeof home !== 'string' || !path.isAbsolute(home)) return;
  let candidate;
  if (row.metadata && row.session_id === sessionId) {
    try { candidate = JSON.parse(row.metadata)?.locator; } catch { /* Older metadata. */ }
  }
  if (typeof candidate !== 'string' || !path.isAbsolute(candidate) || !await allowedFile(home, candidate)) {
    const { locateCodexRollout } = await import('../node_modules/@harness/adapter-codex/dist/subagent-transcript.js');
    candidate = await locateCodexRollout(home, sessionId);
  }
  if (!candidate) return;
  const file = await realpath(candidate);
  if (!await allowedFile(home, file)) return;
  let seen = 0;
  for await (const record of jsonLines(file)) {
    if (record.type === 'session_meta') return record.payload?.id === sessionId ? file : undefined;
    if (++seen >= 4) return;
  }
}

async function imageFor(dataDir, context) {
  if (!validContext(context)) return;
  const key = dataDir + '\0' + context.threadId;
  let pending = locating.get(key);
  if (!pending) {
    pending = locateThread(dataDir, context.threadId).finally(() => locating.delete(key));
    locating.set(key, pending);
  }
  try {
    const file = await pending;
    if (file) {
      const { readViewedImageSnapshot } = await import('./carb-viewed-image-snapshot.mjs');
      return await readViewedImageSnapshot(file, context.itemId);
    }
  } catch { /* A missing profile, old index or unfinished tool output has no preview. */ }
}

function sign(encoded, secret) {
  return createHmac('sha256', secret).update('viewed-image\0').update(encoded).digest();
}

function fileVersion(file, info, secret) {
  return sign(JSON.stringify([file, ...[info.dev,info.ino,info.size,info.mtimeNs,info.ctimeNs].map(String)]),secret).toString('base64url');
}

export async function viewedSnapshotPreview(reference, context, dataDir, scheme, secret, source) {
  if (!validContext(context)) return;
  const ids = [context.threadId,context.itemId];
  if (!await imageFor(dataDir, context)) {
    const file = await recordedAttachmentPath(context,dataDir,source.roots,source.grants,source.confinedFile);
    if (!file || source.media(file)?.mediaType !== 'image') return;
    const info = await stat(file,{bigint:true}).catch(() => undefined);
    if (!info?.isFile() || info.size > 25n * 1024n * 1024n) return;
    ids.push(fileVersion(file,info,secret));
    reference = file;
  }
  const encoded = Buffer.from(JSON.stringify(ids)).toString('base64url');
  const url = scheme + '://viewed-image/' + sign(encoded, secret).toString('base64url') + '/' + encoded;
  const name = typeof reference === 'string' ? reference.split(/[\\/]/).at(-1) : undefined;
  return { path: reference, name: name || 'image.png', mediaType: 'image', previewUrl: url };
}

export async function viewedSnapshotResponse(request, dataDir, scheme, secret, source) {
  const url = new URL(request.url);
  if (url.hostname !== 'viewed-image') return;
  if (url.protocol !== scheme + ':' || url.username || url.password || url.port || url.search || url.hash) {
    return new Response(null, { status: 404 });
  }
  const parts = /^\/([\w-]{43})\/([\w-]{1,1200})$/.exec(url.pathname);
  if (!parts || !timingSafeEqual(sign(parts[2], secret), Buffer.from(parts[1], 'base64url'))) {
    return new Response(null, { status: 404 });
  }
  let ids;
  try { ids = JSON.parse(Buffer.from(parts[2], 'base64url').toString('utf8')); } catch {}
  const context = { threadId: ids?.[0], itemId: ids?.[1] };
  let bytes, mimeType;
  if (ids?.length === 3 && source) {
    let handle;
    try {
      const file = await recordedAttachmentPath(context,dataDir,source.roots,source.grants,source.confinedFile);
      const media = file && source.media(file);
      if (media?.mediaType !== 'image') return new Response(null,{status:404});
      handle = await open(file,'r');
      const before = await handle.stat({bigint:true});
      if (!before.isFile() || before.size > 25n * 1024n * 1024n ||
          fileVersion(file,before,secret) !== ids[2]) return new Response(null,{status:404});
      bytes = Buffer.alloc(Number(before.size));
      let offset = 0;
      while (offset < bytes.length) {
        const result = await handle.read(bytes,offset,bytes.length-offset,offset);
        if (!result.bytesRead) return new Response(null,{status:404});
        offset += result.bytesRead;
      }
      if (fileVersion(file,await handle.stat({bigint:true}),secret) !== ids[2]) return new Response(null,{status:404});
      mimeType = media.mimeType;
    } catch { return new Response(null,{status:404}); }
    finally { await handle?.close().catch(() => {}); }
  } else {
    const image = await imageFor(dataDir,context);
    if (!image) return new Response(null, { status: 404 });
    bytes = Buffer.from(image.data, 'base64');
    mimeType = image.mimeType;
  }
  return new Response(request.method === 'HEAD' ? null : bytes, {
    headers: { 'Content-Type': mimeType, 'Content-Length': String(bytes.length),
      'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' }
  });
}

// Some providers do not store image bytes. Use only the reference in this exact
// completed tool event. Ordinary temp files can change between consecutive views.
export async function recordedAttachmentPath(context, dataDir, roots, grants, confinedFile) {
  if (!validContext(context)) return;
  try {
    const { DatabaseSync } = await import('node:sqlite');
    const db = new DatabaseSync(path.join(dataDir, 'carb.db'), { readOnly: true });
    let row;
    try {
      row = db.prepare(`SELECT e.payload,e.at FROM events e JOIN threads t ON t.id=e.thread_id
        LEFT JOIN provider_history_events p ON p.event_seq=e.seq
        WHERE e.thread_id=? AND COALESCE(p.active,1)=1 AND instr(e.payload,?)>0 AND json_valid(e.payload)
        AND json_extract(e.payload,'$.item.id')=? AND json_extract(e.payload,'$.type')='item.completed'
        ORDER BY e.seq DESC LIMIT 1`).get(context.threadId,JSON.stringify(context.itemId),context.itemId);
    } finally { db.close(); }
    if (!row) return;
    const item = JSON.parse(row.payload).item;
    if (item.type !== 'tool_call' || item.status !== 'completed' || typeof item.text !== 'string') return;
    const [title, ...detail] = item.text.split('\n');
    if (!['image view','view image'].includes(title.toLowerCase().trim())) return;
    const value = item.attachments?.[0] ?? detail.join('\n').trim();
    if (typeof value !== 'string' || !value) return;
    // Carb writes these names with a fresh UUID and exclusive creation.
    const leaf = value.split(/[\\/]/).at(-1);
    if (leaf?.length > 37 && leaf[36] === '-' && uuid.test(leaf.slice(0,36))) {
      const immutable = await currentAttachmentPath(value, roots, undefined, confinedFile);
      if (immutable) return immutable;
    }
    const picked = await currentAttachmentPath(value, [], grants, confinedFile);
    if (!picked) return;
    const info = await stat(picked);
    if (Number.isFinite(row.at) && info.mtimeMs <= row.at) return picked;
  } catch { /* Old or removed event; the renderer keeps its placeholder. */ }
}

// Only file-picker grants and the application's dedicated attachment directories
// can serve current file contents. A tool snapshot is always addressed by its item.
export async function currentAttachmentPath(value, roots, grants, confinedFile) {
  if (typeof value !== 'string' || !value || value.length > 32768 || value.includes('\0')) return;
  if (value.startsWith('file:')) {
    try {
      const url = new URL(value);
      if (url.hostname || url.search || url.hash) return;
      value = fileURLToPath(url);
    } catch { return; }
  }
  const absolute = path.isAbsolute(value);
  if (absolute) {
    const grant = await grants?.resolve(value) ?? await grants?.resolve(path.normalize(value));
    if (grant) return grant;
  } else if (value !== path.basename(value) || /[\\/:]/.test(value) || value === '.' || value === '..') {
    return;
  }
  for (const root of roots) {
    const candidate = absolute ? path.resolve(value) : path.join(root, value);
    if (path.dirname(candidate) !== path.normalize(root)) continue;
    const file = await confinedFile(root, candidate);
    if (file && (await stat(file).catch(() => undefined))?.nlink === 1) return file;
  }
}
