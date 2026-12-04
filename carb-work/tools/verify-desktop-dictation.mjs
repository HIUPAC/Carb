import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { insertDictation, prepareVoiceSamples } from '../../app/resources/web/assets/carb-dictation.mjs';
import { WindowsDictation } from '../../app/asar/node_modules/@harness/server/dist/windows-dictation.js';
import { VoiceService } from '../../app/asar/node_modules/@harness/server/dist/voice.js';

assert.deepEqual(insertDictation('我去学校。', '想', 1), { text: '我想去学校。', cursor: 2 });
assert.equal(insertDictation('call today', 'Carb', 5).text, 'call Carb today');
assert.equal(insertDictation('在用。', 'GPT-6.2', 2).text, '在用GPT-6.2。');
assert.equal(prepareVoiceSamples(new Float32Array(24000), 24000).length, 0);
const quiet = new Float32Array(24000).fill(0.02, 12000, 14400);
const leveled = prepareVoiceSamples(quiet, 24000);
assert.equal(leveled.length, 14400);
assert(Math.abs(Math.max(...leveled) - 0.06) < 0.000001);

const cloud = { status: async () => ({ available: true }), transcribe: () => 'cloud text' };
const service = new VoiceService(cloud, { available: async language => language === 'zh-CN' });
assert.deepEqual(await service.status('api', 'zh-CN'), { available: true, engine: 'windows' });
assert.deepEqual(await service.status('codex', 'en'), { available: true, engine: 'codex' });
assert.equal((await service.status('api', 'en')).available, false);
assert.equal(await service.transcribe({ provider: 'codex', engine: 'codex' }), 'cloud text');
await assert.rejects(service.transcribe({ provider: 'api', engine: 'codex' }));
if (process.argv[2]) {
  const recognizer = new WindowsDictation();
  assert(await recognizer.available('zh-CN'));
  const transcript = await recognizer.transcribe('zh-CN', await readFile(process.argv[2]));
  assert(transcript.includes('公园散步'), 'Expected Mandarin test clip to be recognized');
  console.log('Windows offline result:', transcript);
}
console.log('Passed dictation routing, digital silence, low microphone level and bilingual insertion.');
