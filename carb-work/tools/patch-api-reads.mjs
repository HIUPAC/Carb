import assert from 'node:assert/strict';
import { replaceOnce } from './prepare-brand.mjs';

// This transform runs after the attachment and artifact integrations. Keep the
// single-file reader as the authority for path, encoding and paging rules.
export function patchApiReads(source) {
  if (source.includes('const CONCURRENT_READS = 4;')) return source;
  source = replaceOnce(source, 'const TOOL_DEFINITIONS = [', `const CONCURRENT_READS = 4;
const parallelReadTools = new Set(['read_file', 'list_directory']);
const TOOL_DEFINITIONS = [
  {
    type: 'function',
    function: {
      name: 'read_files',
      description: 'Read 1–4 known independent UTF-8 files together, in the given order. Use this when comparing files or inspecting related project sources. The same workspace and attachment rules as read_file apply. Long files include a cursor for read_file.',
      parameters: {
        type: 'object',
        properties: { paths: { type: 'array', minItems: 1, maxItems: CONCURRENT_READS, items: { type: 'string' } } },
        required: ['paths'], additionalProperties: false,
      },
    },
  },`);
  source = replaceOnce(source, 'function textPage(content, startLine = 1, startColumn = 1) {', 'function textPage(content, startLine = 1, startColumn = 1, outputLimit = MAX_TOOL_OUTPUT) {');
  source = replaceOnce(source, 'offset + MAX_TOOL_OUTPUT - 120', 'offset + outputLimit - 120');

  const readBranch = "      } else if (call.function.name === 'read_file') {\n";
  const listBranch = "      } else if (call.function.name === 'list_directory') {";
  const readStart = source.indexOf(readBranch);
  const readEnd = source.indexOf(listBranch, readStart);
  assert(readStart >= 0 && readEnd > readStart, 'Missing direct API single-file reader');
  const readBody = source.slice(readStart + readBranch.length, readEnd);
  const method = replaceOnce(readBody.replace(/^        /gmu, '    '),
    'result = textPage(content, args.start_line, args.start_column);',
    'return textPage(content, args.start_line, args.start_column, outputLimit);');
  source = replaceOnce(source, readBranch + readBody, `      } else if (call.function.name === 'read_files') {
        if (!Array.isArray(args.paths) || !args.paths.length || args.paths.length > CONCURRENT_READS ||
            args.paths.some(value => typeof value !== 'string' || !value.trim())) {
          throw new Error('read_files requires between one and four file paths.');
        }
        // Budget each result including its label so truncation cannot discard
        // the last path, an error, or the cursor needed to continue reading.
        const perFile = Math.floor(MAX_TOOL_OUTPUT / args.paths.length) - 2;
        const parts = await Promise.all(args.paths.map(async (file, index) => {
          const label = '[' + (index + 1) + '] ' + JSON.stringify(file).slice(0, 160) + '\\n';
          const limit = perFile - label.length;
          try { return label + await this.#readFilePage({ path: file }, signal, limit); }
          catch (error) {
            failed = true;
            return label + ('Tool error: ' + (error instanceof Error ? error.message : String(error))).slice(0, limit);
          }
        }));
        result = parts.join('\\n\\n');
      } else if (call.function.name === 'read_file') {
        result = await this.#readFilePage(args, signal);
`);
  source = replaceOnce(source, '  async #executeTool(', '  async #readFilePage(args, signal, outputLimit) {\n' + method + '  }\n\n  async #executeTool(');

  source = replaceOnce(source, '        for (const call of calls) {\n          let result =', '        const runCall = async call => {\n          let result =');
  return replaceOnce(source, `          this.messages.push({ role: 'tool', tool_call_id: call.id, content: result });
        }
        if (toolError) throw toolError;`, `          return { role: 'tool', tool_call_id: call.id, content: result };
        };
        // Only contiguous, side-effect-free observations may overlap. Each
        // write, command, prompt or other tool is a barrier in provider order.
        for (let index = 0; index < calls.length;) {
          const first = calls[index++];
          if (!parallelReadTools.has(first.function.name)) {
            this.messages.push(await runCall(first));
            continue;
          }
          const batch = [first];
          while (batch.length < CONCURRENT_READS && index < calls.length && parallelReadTools.has(calls[index].function.name)) {
            batch.push(calls[index++]);
          }
          this.messages.push(...await Promise.all(batch.map(runCall)));
        }
        if (toolError) throw toolError;`);
}
