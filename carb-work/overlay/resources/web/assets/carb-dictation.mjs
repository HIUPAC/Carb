const eastAsian = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/u;
function wordGap(left, right) {
  if (!left || !right || /\s$/u.test(left) || /^\s/u.test(right)) return '';
  const a = Array.from(left).at(-1), b = Array.from(right)[0];
  if (eastAsian.test(a) || eastAsian.test(b) || /[([{“‘《（【]$/u.test(a) || /^[\p{P}]/u.test(b)) return '';
  return ' ';
}

export function insertDictation(draft, transcript, cursor) {
  const text = transcript.trim();
  if (!text) return;
  const at = Math.max(0, Math.min(draft.length, cursor));
  const before = draft.slice(0, at), after = draft.slice(at);
  const inserted = wordGap(before, text) + text + wordGap(text, after);
  return { text: before + inserted + after, cursor: before.length + inserted.length };
}

// Keep a quarter second around speech so soft onsets and final consonants survive.
export function prepareVoiceSamples(samples, rate) {
  const frame = Math.max(1, Math.round(rate / 100));
  let first = samples.length, last = 0, peak = 0;
  for (let start = 0; start < samples.length; start += frame) {
    const end = Math.min(start + frame, samples.length);
    let power = 0;
    for (let i = start; i < end; i++) {
      const value = samples[i];
      power += value * value;
      peak = Math.max(peak, Math.abs(value));
    }
    if (power / (end - start) > 1e-7) {
      first = Math.min(first, start);
      last = end;
    }
  }
  if (!last) return new Float32Array();
  const pad = Math.round(rate / 4);
  const speech = samples.subarray(Math.max(0, first - pad), Math.min(samples.length, last + pad));
  const gain = Math.min(3, 0.85 / peak);
  if (gain > 1.05) for (let i = 0; i < speech.length; i++) speech[i] *= gain;
  return speech;
}
