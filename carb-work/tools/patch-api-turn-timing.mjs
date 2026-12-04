import { replaceOnce } from './prepare-brand.mjs';

const turnStart = '  async #runTurn(turnId, controller, document, artifact) {';
const request = '        const response = await this.#complete(turnId, controller.signal, document);';
const completion = "      this.emit('event', { type: 'turn.completed', turnId, status: finalStatus, completedAt: now(), toolStats: { failedToolCalls } });";

const measuredStart = `${turnStart}
    const turnStartedAt = performance.now();
    let providerRequests = 0;
    let providerElapsed = 0;`;
const measuredRequest = `        const requestStartedAt = performance.now();
        providerRequests++;
        let response;
        try {
          response = await this.#complete(turnId, controller.signal, document);
        } finally {
          providerElapsed += performance.now() - requestStartedAt;
        }`;
const measuredCompletion = `      const totalMs = Math.round(performance.now() - turnStartedAt);
      const providerMs = Math.round(providerElapsed);
      // The remainder includes tool execution, approvals, user input and local processing.
      try {
        this.onLog('[api-timing] ' + JSON.stringify({ providerRequests, providerMs, otherMs: totalMs - providerMs, totalMs }));
      } catch {
        // A diagnostic sink must never prevent turn completion or queue handoff.
      }
${completion}`;

export function patchApiTurnTiming(source) {
  for (const [before, after] of [[turnStart, measuredStart], [request, measuredRequest], [completion, measuredCompletion]]) {
    if (!source.includes(after)) source = replaceOnce(source, before, after);
  }
  return source;
}
