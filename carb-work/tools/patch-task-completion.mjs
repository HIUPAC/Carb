import { replaceOnce } from './prepare-brand.mjs';
import { patchApiReads } from './patch-api-reads.mjs';
import { patchApiExactEdits } from './patch-api-exact-edits.mjs';

// The orchestrator already supplies the shared style to provider adapters.
// Apply it to direct API sessions and resumed sessions as well.
export function patchTaskCompletion(source) {
  if (!source.includes('class OpenAiCompatibleSession')) return source;
  if (!source.includes('import { TASK_WORKFLOW_INSTRUCTIONS }')) {
    source = "import { TASK_WORKFLOW_INSTRUCTIONS } from './reply-style.js';\n" + source;
    const anchor = '    this.messages = restoreMessages(resumeState?.messages, defaultInstructions);';
    source = replaceOnce(source, anchor, anchor + `
    const workflowSystem = this.messages.find(message => message.role === 'system');
    if (!workflowSystem.content.includes(TASK_WORKFLOW_INSTRUCTIONS)) workflowSystem.content += '\\n\\n' + TASK_WORKFLOW_INSTRUCTIONS;`);
  }
  source = patchApiReads(source);
  source = patchApiExactEdits(source);
  if (source.includes("import { REPLY_STYLE_INSTRUCTIONS }")) return source;
  source = "import { REPLY_STYLE_INSTRUCTIONS } from './reply-style.js';\n" + source;
  return replaceOnce(source,
    '    this.messages = restoreMessages(resumeState?.messages, defaultInstructions);',
    `    this.messages = restoreMessages(resumeState?.messages, defaultInstructions);
    const completionSystem = this.messages.find(message => message.role === 'system');
    if (completionSystem && !String(completionSystem.content).includes(REPLY_STYLE_INSTRUCTIONS)) completionSystem.content += '\\n\\n' + REPLY_STYLE_INSTRUCTIONS;`,
    'direct API task completion instructions');
}
