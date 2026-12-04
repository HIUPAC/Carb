import assert from 'node:assert/strict';
import { appendFile, cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { pathToFileURL } from 'node:url';
import { readViewedImageSnapshot } from '../../app/asar/dist/carb-viewed-image-snapshot.mjs';
import { readAsar } from './asar-files.mjs';

const root = path.resolve(import.meta.dirname, '../..');
const images = await Promise.all(['bg_48.png', 'bg_96.png'].map(name =>
    readFile(path.join(root, 'app/resources/default-skills/skills/ppt-master/scripts/assets', name), 'base64')));
const wrapped = 'image((await tools.view_image({path:"same.png"})).image_url)';
const assigned = 'text(await tools.inspect()); const shot = await tools.view_image({path: path.join("a)","b")});\nimage(shot.image_url);';
const begin = (id, input = wrapped) => ({
    type: 'response_item', payload: { type: 'custom_tool_call', name: 'exec', call_id: id, input },
});
const view = (id, extra) => ({
    type: 'event_msg', payload: { type: 'item_completed', turn_id: 'turn', item: { type: 'ImageView', path: 'same.png', id, ...extra } },
});
const imagePart = (data, type = 'image/png') => ({ type: 'input_image', image_url: 'data:' + type + ';base64,' + data });
const end = (id, output = [imagePart(images[0])]) => ({
    type: 'response_item', payload: { type: 'custom_tool_call_output', call_id: id, output },
});
const lines = rows => rows.map(row => JSON.stringify(row)).join('\n') + '\n';
async function fixture(t) {
    const temp = await mkdtemp(path.join(os.tmpdir(), 'carb-viewed-image-'));
    t.after(() => rm(temp, { recursive: true, force: true }));
    return temp;
}

test('independently restores two real image payloads associated with the same temporary filename', async t => {
    const file = path.join(await fixture(t), 'rollout.jsonl');
    await writeFile(file, lines([
        { type: 'turn_context', payload: { turn_id: 'turn' } },
        begin('callA'), view('exec-A'), end('callA'),
        begin('callB', assigned), view('exec-B'), end('callB', [{type:'input_text',text:'ok'}, imagePart(images[1])]),
    ]));
    assert.notEqual(images[0], images[1]);
    const result = await Promise.all(['exec-A','exec-B','exec-A'].map(id => readViewedImageSnapshot(file, id)));
    assert.deepEqual(result.map(x => x?.data), [images[0], images[1], images[0]]);
    assert(result.every(x => x.mimeType === 'image/png'));
    assert.equal(await readViewedImageSnapshot(file,'callA'), undefined);
    assert.equal(await readViewedImageSnapshot(file,'exec-C'), undefined);
    await appendFile(file, lines([
        { type:'response_item', payload:{ type:'function_call', name:'view_image', call_id:'callC' } },
        view('exec-C'), {type:'response_item',payload:{...end('callC').payload,type:'function_call_output'}},
    ]));
    assert.equal((await readViewedImageSnapshot(file,'exec-C')).data, images[0]);
});

test('requires an unambiguous view, call ID and image output from the same turn', async t => {
    const file = path.join(await fixture(t), 'rollout.jsonl');
    const rows = [
        { type:'turn_context',payload:{turn_id:'turn'} },
        begin('a'), begin('b'), view('overlap'), end('a'), end('b'),
        begin('c'), view('multi-1'), view('multi-2'), end('c'),
        begin('d'), view('multi-output'), end('d',images.map(data => imagePart(data))),
        begin('e'), view('mismatch'), end('unrelated'),
        {type:'event_msg',payload:{type:'task_complete'}}, end('e'),
        begin('f'), view('invalid-mime'), end('f',[imagePart(images[0],'image/jpeg')]),
        begin('g','const x=await tools.view_image({}); image(other.image_url);'), view('wrong-value'), end('g'),
        begin('h','text("image((await tools.view_image({})).image_url)"); image(other.image_url);'), view('quoted'), end('h'),
        begin('i','/* image((await tools.view_image({})).image_url) */ image(other.image_url)'), view('comment'), end('i'),
        begin('j', wrapped + '; image(other.image_url)'), view('multi-source'), end('j'),
        begin('k'), view('duplicate'), end('k'), begin('l'), view('duplicate'), end('l'),
        begin('m'), view('explicit-wrong',{call_id:'other'}), end('m'),
        begin('n'), begin('o',assigned), view('native-1',{call_id:'n'}), view('native-2',{callId:'o'}),
        end('o',[imagePart(images[1])]), end('n'),
    ];
    await writeFile(file, lines(rows));
    for (const id of ['overlap','multi-1','multi-2','multi-output','mismatch','invalid-mime','wrong-value','quoted',
        'comment','multi-source','duplicate','explicit-wrong','missing']) {
        assert.equal(await readViewedImageSnapshot(file, id), undefined, id);
    }
    assert.equal((await readViewedImageSnapshot(file, 'native-1')).data, images[0]);
    assert.equal((await readViewedImageSnapshot(file, 'native-2')).data, images[1]);
});

test('live and historical adapters preserve the provider item identity, display name and local reference', async t => {
    const temp = await fixture(t);
    const source = path.join(root,'app/asar/node_modules/@harness/adapter-codex');
    const target = path.join(temp,'node_modules/@harness/adapter-codex');
    await cp(source, target, { recursive:true });
    const { version } = JSON.parse(await readFile(path.join(root,'app/asar/package.json')));
    const archive = process.env.CARB_TEST_APP_ASAR || path.join(root,'.build','Carb-' + version,'resources/app.asar');
    const {entries} = await readAsar(archive);
    const directories = new Set();
    for (const [name, content] of entries) {
        if (!name.startsWith('node_modules/zod/')) continue;
        const dest = path.join(temp, name);
        const dir = path.dirname(dest);
        if (!directories.has(dir)) {
            await mkdir(dir, {recursive:true});
            directories.add(dir);
        }
        await writeFile(dest, content);
    }
    const {mapThreadItem} = await import(pathToFileURL(path.join(target,'dist/map-item.js')));
    const {historyItem} = await import(pathToFileURL(path.join(target,'dist/history-items.js')));
    const base = {id:'exec-1',turnId:'turn',status:'completed',createdAt:1};
    for (const [reference, display, absolute] of [
        ['file:///C:/dir/a%20b.png','a b.png','C:\\dir\\a b.png'],
        ['C:\\dir\\a.png','a.png','C:\\dir\\a.png'],
        ['/tmp/a.png','a.png','/tmp/a.png'],
        ['a.png','a.png',undefined], ['https://other/a.png','',undefined], ['file://server/dir/a.png','',undefined],
    ]) {
        const live = mapThreadItem({type:'imageView',id:base.id,path:reference},base);
        const replay = historyItem({type:'ImageView',id:base.id,path:reference},base)[0].item;
        assert.deepEqual(live,replay);
        assert.equal(live.id,base.id);
        assert.equal(live.text, display ? 'image view\n' + display : 'image view');
        assert.deepEqual(live.attachments, absolute ? [absolute] : undefined);
    }
});
