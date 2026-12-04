import { replaceOnce } from './prepare-brand.mjs';

// Preserve the single-command wire format. Gate every command with the same
// approval and cancellation as a standalone call, even within one model reply.
export function patchCommandBatches(source) {
  if (source.includes('async #runApprovedCommand(')) return source;
  source = replaceOnce(source,
    "parameters: { type: 'object', properties: { command: { type: 'string' } }, required: ['command'], additionalProperties: false },",
    `parameters: {
        type: 'object',
        properties: {
          command: { type: 'string', description: 'One shell command.' },
          commands: { type: 'array', minItems: 1, maxItems: 4, items: { type: 'string' },
            description: 'Instead of command, supply up to four already-known steps. They run in order as separate processes with individual approvals. Execution stops at the first failed step.' },
        }, additionalProperties: false,
      },`);
  const start = source.indexOf("        if (typeof args.command !== 'string'");
  const end = source.indexOf("        failed = commandResult.failed;", start) + "        failed = commandResult.failed;".length;
  if (start < 0 || end <= start) throw new Error('Missing API command execution branch');
  const original = source.slice(start, end);
  const approval = original.split('\n').find(line => line.includes('await this.#requestApproval('));
  if (!approval) throw new Error('Missing shell approval');
  source = replaceOnce(source, original, `        if (args.commands === undefined) {
          if (typeof args.command !== 'string' || !args.command.trim()) throw new Error('A command is required.');
          const execution = await this.#runApprovedCommand(turnId, args.command, signal);
          result = execution.result;
          failed = execution.failed;
        } else {
          const commands = args.commands;
          if (args.command !== undefined || !Array.isArray(commands) || !commands.length || commands.length > 4 ||
              commands.some(command => typeof command !== 'string' || !command.trim())) {
            throw new Error('Supply one command or an array of 1–4 nonempty commands.');
          }
          const receipts = [];
          const limit = Math.floor(MAX_TOOL_OUTPUT / commands.length) - 120;
          for (const [index, command] of commands.entries()) {
            let execution;
            try {
              execution = await this.#runApprovedCommand(turnId, command, signal);
            } catch (error) {
              signal.throwIfAborted();
              execution = { result: 'Tool error: ' + (error instanceof Error ? error.message : String(error)), failed: true };
            }
            const output = execution.result.length > limit ? execution.result.slice(0, limit) + '\\n[Output truncated]' : execution.result;
            receipts.push('Step ' + (index + 1) + '/' + commands.length + ': ' + output);
            if (execution.failed) {
              failed = true;
              receipts.push('Remaining steps not run: ' + (commands.length - index - 1));
              break;
            }
          }
          result = receipts.join('\\n');
        }`);
  return replaceOnce(source, '  async #runCommand(turnId, command, signal) {',
    `  async #runApprovedCommand(turnId, command, signal) {
    signal.throwIfAborted();
    ${approval.trim().replace('command: args.command', 'command')}
    signal.throwIfAborted();
    return this.#runCommand(turnId, command, signal);
  }

  async #runCommand(turnId, command, signal) {`);
}
