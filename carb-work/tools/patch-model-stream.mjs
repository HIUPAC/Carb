import { replaceOnce } from './prepare-brand.mjs';

const originalTimer = `    let idleTimer;
    const resetIdleTimer = () => {
      clearTimeout(idleTimer);
      idleTimer = setTimeout(() => controller.abort(new Error('The model service stopped responding. Try again or choose a different model.')), SERVICE_IDLE_MS);
      idleTimer.unref?.();
    };`;
const timer = `    const idleTimer = setTimeout(() => controller.abort(new Error('The model service stopped responding. Try again or choose a different model.')), SERVICE_IDLE_MS);
    idleTimer.unref();`;

const originalText = `    const appendText = (delta) => {
      if (typeof delta !== 'string' || !delta) return;
      message.content += delta;
      textItemId ??= \`item-\${randomUUID()}\`;
      if (message.content === delta) {
        this.#emitItem(turnId, { id: textItemId, turnId, type: 'message', status: 'started', role: 'assistant', text: '', createdAt: now() });
      }
      this.#emitDelta(turnId, textItemId, delta);
    };`;
const batchedText = `    let pendingText = '';
    const flushText = () => {
      if (!pendingText) return;
      const delta = pendingText;
      pendingText = '';
      this.#emitDelta(turnId, textItemId, delta);
    };
    const appendText = (delta) => {
      if (typeof delta !== 'string' || !delta) return;
      message.content += delta;
      if (!textItemId) {
        textItemId = \`item-\${randomUUID()}\`;
        this.#emitItem(turnId, { id: textItemId, turnId, type: 'message', status: 'started', role: 'assistant', text: '', createdAt: now() });
        this.#emitDelta(turnId, textItemId, delta);
      } else {
        // Flush before the next read. Fragments already in this packet can
        // share one event without a timer or a delay for the first token.
        pendingText += delta;
        if (pendingText.length >= 16_384) flushText();
      }
    };`;

const parser = String.raw`    let eventName;
    const dataLines = [];
    const lineParts = [];
    const acceptLine = (line) => {
      if (line) {
        if (line.startsWith('data:')) dataLines.push(line.slice(5).trim());
        else if (eventName === undefined && line.startsWith('event:')) eventName = line.slice(6).trim();
        return;
      }
      const payload = dataLines.join('\n');
      const type = eventName;
      dataLines.length = 0;
      eventName = undefined;
      if (!payload) return;
      if (payload === '[DONE]') { streamDone = true; return; }
      let chunk;
      try { chunk = JSON.parse(payload); }
      catch { throw new Error('The model service returned invalid streaming data.'); }
      acceptChunk(chunk, type);
    };
    const acceptLines = (text) => {
      // Scan each decoded fragment once. A large unfinished line is joined
      // only when its newline arrives, even when split across many reads.
      let start = 0;
      while (!streamDone && start < text.length) {
        const end = text.indexOf('\n', start);
        if (end < 0) {
          lineParts.push(text.slice(start));
          break;
        }
        let line = text.slice(start, end);
        if (lineParts.length) {
          lineParts.push(line);
          line = lineParts.join('');
          lineParts.length = 0;
        }
        acceptLine(line.endsWith('\r') ? line.slice(0, -1) : line);
        start = end + 1;
      }
    };
`;
const originalRead = String.raw`        resetIdleTimer();
        receivedBytes += value.byteLength;
        if (receivedBytes > MAX_RESPONSE_BYTES) throw new Error('The model response exceeded the 8 MB limit.');
        buffered += decoder.decode(value, { stream: true });
        if (json) continue;
        let match;
        while (!streamDone && (match = /\r?\n\r?\n/u.exec(buffered))) {
          const frame = buffered.slice(0, match.index);
          buffered = buffered.slice(match.index + match[0].length);
          acceptFrame(frame);
        }
      }
      buffered += decoder.decode();`;
const incrementalRead = `        idleTimer.refresh();
        receivedBytes += value.byteLength;
        if (receivedBytes > MAX_RESPONSE_BYTES) throw new Error('The model response exceeded the 8 MB limit.');
        const text = decoder.decode(value, { stream: true });
        if (json) buffered += text;
        else {
          acceptLines(text);
          flushText();
        }
      }`;

export function patchModelStream(source) {
  if (source.includes('    const acceptLines = (text) => {')) return source;
  source = replaceOnce(source, originalTimer, timer);
  source = replaceOnce(source, '    resetIdleTimer();\n    let response;', '    let response;');
  source = replaceOnce(source, originalText, batchedText);
  const start = source.indexOf('    const acceptFrame = (frame) => {');
  const end = source.indexOf('    try {\n      while (!streamDone)', start);
  if (start < 0 || end < start) throw new Error('Missing model SSE frame reader');
  source = replaceOnce(source, source.slice(start, end), parser);
  source = replaceOnce(source, originalRead, incrementalRead);
  source = replaceOnce(source, 'try { chunk = JSON.parse(buffered); }', 'try { chunk = JSON.parse(buffered + decoder.decode()); }');
  source = replaceOnce(source, '      } else if (!streamDone && buffered.trim()) acceptFrame(buffered);',
    String.raw`      } else if (!streamDone) acceptLines(decoder.decode() + '\n\n');
      flushText();`);
  return replaceOnce(source, '      void reader.cancel().catch(() => {});\n      if (controller.signal.aborted)',
    '      flushText();\n      void reader.cancel().catch(() => {});\n      if (controller.signal.aborted)');
}
