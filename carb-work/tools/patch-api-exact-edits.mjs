import assert from 'node:assert/strict';
import { replaceOnce } from './prepare-brand.mjs';

const definition = `  {
    type: 'function',
    function: {
      name: 'edit_file',
      description: 'For a localized change to an existing workspace UTF-8 file, send the unique verbatim old text and its replacement. Include enough context to match exactly once. Use write_file for new files or whole-file rewrites.',
      parameters: {
        type: 'object',
        properties: { path: { type: 'string' }, old_text: { type: 'string', minLength: 1 }, new_text: { type: 'string' } },
        required: ['path', 'old_text', 'new_text'], additionalProperties: false,
      },
    },
  },`;

const helpers = String.raw`// Serialize commits to the same file across API sessions. Approval waits stay
// outside the queue, so an unanswered prompt never blocks another turn.
const pendingFileWrites = new Map();
async function withFileWrite(absolute, operation) {
  const key = process.platform === 'win32' ? absolute.toLowerCase() : absolute;
  const previous = pendingFileWrites.get(key) ?? Promise.resolve();
  const result = previous.then(operation);
  const settled = result.then(() => {}, () => {});
  pendingFileWrites.set(key, settled);
  try { return await result; }
  finally { if (pendingFileWrites.get(key) === settled) pendingFileWrites.delete(key); }
}

function exactReplacement(before, oldText, newText) {
  const start = before.startsWith('\uFEFF') ? 1 : 0;
  const found = before.indexOf(oldText, start);
  if (found < 0) throw new Error('Old text was not found. Read the file and use its exact current text.');
  if (before.indexOf(oldText, found + 1) >= 0) throw new Error('Old text matches more than once. Include more surrounding text.');
  const updated = before.slice(0, found) + newText + before.slice(found + oldText.length);
  if (Buffer.byteLength(updated, 'utf8') > MAX_FILE_BYTES) throw new Error('The proposed file is larger than 1 MB.');
  return updated;
}

`;

const combinedWrite = String.raw`      } else if (call.function.name === 'write_file' || call.function.name === 'edit_file') {
        const edit = call.function.name === 'edit_file';
        if (edit && document) throw new Error('Editing existing files is disabled for this document workflow.');
        let content = args.content;
        if (edit) {
          if (!args.old_text || [args.old_text, args.new_text].some(text => typeof text !== 'string' ||
              text.includes('\0') || Buffer.byteLength(text, 'utf8') > MAX_FILE_BYTES || !text.isWellFormed())) {
            throw new Error('Provide a nonempty old_text and a UTF-8 new_text of at most 1 MB each.');
          }
        } else {
          if (typeof content !== 'string') throw new Error('The file contents must be text.');
          if (Buffer.byteLength(content, 'utf8') > MAX_FILE_BYTES) throw new Error('The proposed file is larger than 1 MB.');
        }
        const absolute = await resolveWorkspacePath(this.workspacePath, args.path, { allowMissing: !edit });
        let before = '';
        if (!document) {
          await this.#requestApproval({ id: 'approval-' + randomUUID(), kind: 'file_change', reason: edit ? 'The model wants to edit this file.' : 'The model wants to write this file.', path: absolute, createdAt: now() }, signal);
        }
        await withFileWrite(absolute, async () => {
          signal.throwIfAborted();
          if (document) {
@@documentBody@@
            return;
          }
          const confirmed = await resolveWorkspacePath(this.workspacePath, args.path, { allowMissing: !edit });
          if (!sameWorkspacePath(confirmed, absolute)) throw new Error('The target file changed while the action was awaiting approval.');
          const metadata = edit ? {} : undefined;
          before = await readTextFile(absolute, signal, metadata).catch(error => !edit && error?.code === 'ENOENT' ? '' : Promise.reject(error));
          if (edit) content = exactReplacement(before, args.old_text, args.new_text);
          else await mkdir(path.dirname(absolute), { recursive: true });
          await resolveWorkspacePath(this.workspacePath, args.path, { allowMissing: !edit });
          const temp = path.join(path.dirname(absolute), '.carb-' + randomUUID() + '.tmp');
          try {
            await writeFile(temp, content, { encoding: 'utf8', flag: 'wx', ...(edit ? { mode: 0o600 } : {}) });
            if (edit) {
              await chmod(temp, metadata.stat.mode & 0o7777);
              const current = await lstat(absolute);
              if (current.nlink !== 1 || ['dev', 'ino', 'size', 'mtimeMs', 'ctimeMs'].some(key => current[key] !== metadata.stat[key])) {
                throw new Error('The file changed during editing. Read it again before retrying.');
              }
            }
            signal.throwIfAborted();
            await rename(temp, absolute);
          } finally { await unlink(temp).catch(() => {}); }
        });
`;

export function patchApiExactEdits(source) {
  if (source.includes('const pendingFileWrites = new Map();')) return source;
  source = replaceOnce(source, 'const TOOL_DEFINITIONS = [', 'const TOOL_DEFINITIONS = [\n' + definition);
  source = replaceOnce(source, "tool.function.name !== 'run_command') : TOOL_DEFINITIONS;", "tool.function.name !== 'run_command' && tool.function.name !== 'edit_file') : TOOL_DEFINITIONS;");
  source = replaceOnce(source, 'import { link, lstat,', 'import { chmod, link, lstat,');
  source = replaceOnce(source, 'async function readTextFile(filename, signal) {', helpers + 'async function readTextFile(filename, signal, metadata) {');
  source = replaceOnce(source, "const content = new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, offset));", "if (metadata) metadata.stat = info;\n    const content = new TextDecoder('utf-8', { fatal: true, ignoreBOM: Boolean(metadata) }).decode(bytes.subarray(0, offset));");
  const start = source.indexOf("      } else if (call.function.name === 'write_file') {");
  const end = source.indexOf('        const beforeLines =', start);
  assert(start >= 0 && end > start, 'Missing API write operation');
  const original = source.slice(start, end);
  const doc = /        if \(document\) \{\n([\s\S]+?)\n        \} else \{\n          await this\.#requestApproval/u.exec(original);
  assert(doc && doc[1].includes('document.written = true;'), 'Missing restricted document writer');
  source = replaceOnce(source, original, combinedWrite.replace('@@documentBody@@', () => doc[1].replace(/^/gmu, '  ')));
  source = replaceOnce(source, 'const afterLines = args.content.length ? args.content.split(', 'const afterLines = content.length ? content.split(');
  return replaceOnce(source, 'result = `File written successfully: ${path.relative(this.workspacePath, absolute)}.`;', "result = (edit ? 'File edited successfully: ' : 'File written successfully: ') + path.relative(this.workspacePath, absolute) + '.';");
}
