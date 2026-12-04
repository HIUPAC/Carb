import { open } from 'node:fs/promises';

// Index only offsets into signed-in Codex's own rollout. Image bytes never go
// into chat history or this cache. The caller owns thread and file authorization.
const indexes = new Map();
const maxImageBytes = 16 * 1024 * 1024;
const maxLineBytes = Math.ceil(maxImageBytes / 3) * 4 + 512 * 1024;
const maxItems = 20_000;

function imageResult(payload, expectedCall) {
    if (!['function_call_output', 'custom_tool_call_output'].includes(payload?.type) ||
        payload.call_id !== expectedCall || !Array.isArray(payload.output)) return;
    const images = payload.output.filter(part => part?.type === 'input_image');
    if (images.length !== 1 || typeof images[0].image_url !== 'string') return;
    const uri = images[0].image_url;
    const prefix = /^data:(image\/(?:png|jpeg|gif|webp));base64,/i.exec(uri);
    if (!prefix) return;
    const data = uri.slice(prefix[0].length);
    const padding = data.endsWith('==') ? 2 : Number(data.endsWith('='));
    if (data.length < 16 || data.length * 3 / 4 - padding > maxImageBytes ||
        data.length % 4 || /[^a-zA-Z0-9+/=]/.test(data) || data.slice(0,-2).includes('=') ||
        (data.at(-2) === '=' && data.at(-1) !== '=')) return;
    const mimeType = prefix[1].toLowerCase();
    const header = Buffer.from(data.slice(0,24),'base64');
    const valid = mimeType === 'image/png' ? header.subarray(0,8).equals(Buffer.from('89504e470d0a1a0a','hex'))
        : mimeType === 'image/jpeg' ? header[0] === 255 && header[1] === 216 && header[2] === 255
        : mimeType === 'image/gif' ? /^GIF8[79]a/.test(header.toString('ascii'))
        : header.toString('ascii',0,4) === 'RIFF' && header.toString('ascii',8,12) === 'WEBP';
    if (valid) return { mimeType, data };
}

function isViewInvocation(payload) {
    if (payload.name === 'view_image' || payload.name === 'functions.view_image') return true;
    if (payload.name !== 'exec' || typeof payload.input !== 'string') return false;
    // The wrapper may also run text-only commands. Match the single image it
    // explicitly returned from view_image. Never evaluate rollout JavaScript.
    const code = payload.input.replace(/"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|\x60(?:[^\x60\\]|\\.)*\x60|\/\/[^\r\n]*|\/\*[\s\S]*?\*\//g, ' ');
    const views = [...code.matchAll(/\btools\s*\.\s*view_image\s*\(/g)];
    if (views.length !== 1 || code.match(/\bimage\s*\(/g)?.length !== 1 ||
        /\bgeneratedImage\s*\(/.test(code)) return false;
    const view = views[0];
    let end = view.index + view[0].length, depth = 1;
    while (depth && end < code.length) {
        const token = code[end++];
        if (token === '(') depth++;
        if (token === ')') depth--;
    }
    if (depth) return false;
    const before = code.slice(0, view.index), after = code.slice(end);
    if (/\bimage\s*\(\s*\(\s*await\s+$/.test(before) &&
        /^\s*\)\s*\.\s*image_url\s*\)/.test(after)) return true;
    const assigned = /\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*await\s+$/.exec(before);
    const returned = /^(?:\s*;|\s*[\r\n])\s*image\s*\(\s*([A-Za-z_$][\w$]*)\s*\.\s*image_url\s*\)/.exec(after);
    return Boolean(assigned && returned && assigned[1] === returned[1]);
}

async function indexRollout(handle, size) {
    const result = new Map(), active = new Map(), seen = new Set();
    let turn, offset = 0, length = 0, parts = [];
    function record(bytes, at) {
        if (!bytes) { active.clear(); return; }
        // Unrelated reasoning, user and system content does not need decoding.
        const prefix = bytes.subarray(0,3072).toString('utf8');
        if (!/"(?:turn_context|task_started|turn_started|task_complete|task_failed|turn_aborted|item_completed|(?:custom_tool|function)_call(?:_output)?)"/.test(prefix)) return;
        let row;
        try { row = JSON.parse(bytes.toString('utf8')); } catch { active.clear(); return; }
        const p = row?.payload;
        if (!p) return;
        if (row.type === 'turn_context' || (row.type === 'event_msg' && ['task_started','turn_started'].includes(p.type))) {
            if (p.turn_id && turn !== p.turn_id) { active.clear(); turn = p.turn_id; }
            return;
        }
        if (row.type === 'event_msg' && ['task_complete','task_failed','turn_aborted'].includes(p.type)) { active.clear(); turn = undefined; return; }
        if (row.type === 'response_item' && ['function_call','custom_tool_call'].includes(p.type)) {
            if (typeof p.call_id !== 'string') { active.clear(); return; }
            if (active.size >= 512) { active.clear(); return; }
            const exclusive = active.size === 0;
            for (const previous of active.values()) previous.exclusive = false;
            active.set(p.call_id,{ eligible: isViewInvocation(p), exclusive });
            return;
        }
        if (row.type === 'event_msg' && p.type === 'item_completed' &&
            ['ImageView','imageView'].includes(p.item?.type) && typeof p.item.id === 'string') {
            const id = p.item.id;
            if (seen.has(id)) { result.delete(id); for (const entry of active.values()) entry.eligible = false; return; }
            if (seen.size >= maxItems) return;
            seen.add(id);
            if (turn && p.turn_id && turn !== p.turn_id) return;
            // Some provider versions identify the originating call directly.
            // Otherwise only a single, non-overlapping invocation can match.
            const linked = p.item.call_id ?? p.item.callId ?? p.call_id ?? p.callId ??
                (active.has(id) ? id : undefined);
            if (!linked && active.size !== 1) {
                for (const candidate of active.values()) candidate.eligible = false;
                return;
            }
            const entry = linked ? active.get(linked) : active.values().next().value;
            if (!entry) return;
            if (entry.itemId || (!linked && !entry.exclusive)) entry.eligible = false;
            entry.linked = Boolean(linked);
            entry.itemId = id;
            return;
        }
        if (row.type === 'response_item' && ['function_call_output','custom_tool_call_output'].includes(p.type)) {
            const entry = active.get(p.call_id);
            active.delete(p.call_id);
            if (entry?.eligible && (entry.exclusive || entry.linked) && entry.itemId && imageResult(p,p.call_id)) {
                result.set(entry.itemId,{at, length:bytes.length, callId:p.call_id});
            }
        }
    }
    if (!size) return result;
    // Bounds apply to the assembled line, including unrelated very large tool
    // outputs. A partial trailing write is retried after the file changes.
    let position = 0;
    while (position < size) {
        const buffer = Buffer.allocUnsafe(Math.min(size - position, 256 * 1024));
        const { bytesRead } = await handle.read(buffer, 0, buffer.length, position);
        if (!bytesRead) break;
        position += bytesRead;
        const chunk = buffer.subarray(0, bytesRead);
        let start = 0;
        while (start < chunk.length) {
            const nl = chunk.indexOf(10,start), end = nl < 0 ? chunk.length : nl;
            length += end - start;
            if (length > maxLineBytes) parts = undefined;
            else if (parts && end > start) parts.push(chunk.subarray(start,end));
            if (nl < 0) break;
            record(parts && Buffer.concat(parts,length),offset);
            offset += length + 1; length = 0; parts = []; start = nl + 1;
        }
    }
    if (length && parts) record(Buffer.concat(parts,length),offset);
    return result;
}

export async function readViewedImageSnapshot(rolloutPath, itemId) {
    if (typeof itemId !== 'string' || !itemId || itemId.length > 512) return;
    let handle;
    try {
        handle = await open(rolloutPath,'r');
        const stat = await handle.stat({bigint:true});
        if (!stat.isFile() || stat.size > BigInt(Number.MAX_SAFE_INTEGER)) return;
        const stamp = [stat.dev,stat.ino,stat.size,stat.mtimeNs,stat.ctimeNs].join(':');
        let cached = indexes.get(rolloutPath);
        if (cached?.stamp !== stamp) {
            cached = {stamp,index:indexRollout(handle,Number(stat.size))};
            indexes.set(rolloutPath,cached);
            if (indexes.size > 8) indexes.delete(indexes.keys().next().value);
        }
        const entry = (await cached.index).get(itemId);
        if (!entry) return;
        const bytes = Buffer.alloc(entry.length);
        let offset = 0;
        while (offset < bytes.length) {
            const {bytesRead} = await handle.read(bytes,offset,bytes.length-offset,entry.at+offset);
            if (!bytesRead) return;
            offset += bytesRead;
        }
        return imageResult(JSON.parse(bytes.toString('utf8'))?.payload,entry.callId);
    } catch { return undefined; }
    finally { await handle?.close().catch(()=>{}); }
}
