import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import vm from 'node:vm';

const assets = new URL('../../app/resources/web/assets/', import.meta.url);
const main = await readFile(new URL('index-dY3kjCLH.js', assets), 'utf8');
const thread = await readFile(new URL('Thread-DfWOIudl.js', assets), 'utf8');

test('two history cards with the same filename request their own image, even after a file was picked', async () => {
  const calls = [];
  const picked = { previewUrl: 'picked-now' };
  const lookup = main.slice(main.indexOf('async function Bd(e, view)'), main.indexOf('async function Vd(e){if(!Y)return;'));
  const bridge = {
    async previewViewedImage(reference, view) {
      calls.push({reference, view});
      return view.itemId === 'missing' ? undefined : {previewUrl: view.threadId + '/' + view.itemId};
    },
  };
  const read = vm.runInNewContext(lookup + '\nBd', {Y: bridge, zd: () => picked, yd: new Map()});
  const reference = 'screenshot.png';
  assert.equal(await read(reference), picked);
  for (const view of [
    {threadId:'chat-a', itemId:'one'}, {threadId:'chat-a', itemId:'two'}, {threadId:'chat-b', itemId:'one'},
  ]) {
    assert.equal((await read(reference, view)).previewUrl, view.threadId + '/' + view.itemId);
  }
  assert.equal(await read(reference, {threadId:'chat-a', itemId:'missing'}), undefined);
  assert.equal(calls.length, 4);
});

test('live and previously imported image-view labels both open an image card', () => {
  const isView = vm.runInNewContext(thread.slice(thread.indexOf('function Ki(item)'), thread.indexOf('function qi(e)')) + '\nKi');
  for (const text of ['image view\nimage.png', 'View image\nC:/original/image.png']) {
    assert.equal(isView({type:'tool_call', text}), true);
    assert.equal(isView({type:'message', text}), false);
  }
  assert.equal(isView({type:'tool_call', text:'search\nimage.png'}), false);
});
