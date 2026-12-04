import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import vm from 'node:vm';

const src = await readFile(new URL('../../app/resources/web/assets/index-dY3kjCLH.js', import.meta.url), 'utf8');
const start = src.indexOf(',Q_=new Map,$_=');
const end = src.indexOf('var Gv=class', start);
assert.ok(start >= 0 && end > start);
const reducers = 'var ' + src.slice(start + 1, end) + '\n({empty:$_, live:Dv, replay:Nv, prepend:Pv})';
const store = await readFile(new URL('../../app/asar/node_modules/@harness/server/dist/store.js', import.meta.url), 'utf8');
const notice = store.match(/const RESTART_INTERRUPTION_MESSAGE = '([^']+)'/)?.[1];
assert.ok(notice);
const begin = id => ({type:'turn.started',turn:{id,createdAt:1}});
const finish = (turnId,status) => ({type:'turn.completed',turnId,status});
const failure = message => ({type:'thread.error',threadId:'fixture',message});
const rows = events => events.map((event,seq) => ({seq:seq+1,event}));

for (const lang of ['zh-CN','en']) {
    test(lang + ' preserves a real restart in history and clears the current banner on the next turn', () => {
        const {empty,live,replay,prepend} = vm.runInNewContext(reducers,{
            crypto:{randomUUID}, __testLocale:() => lang, __testT:text => text,
        });
        const expected = lang === 'zh-CN' ? 'Carb 重启时中断了这一轮任务。请在此对话发送新消息继续。' : notice;
        const original = [begin('interrupted'),finish('interrupted','interrupted'),failure(notice)];
        const next = [begin('new'),finish('new','completed')];
        for (const state of [original.reduce(live,empty),replay(empty,rows(original))]) {
            assert.equal(state.error.message,expected);
            assert.equal(state.items.at(-1).text,expected);
            assert.equal(state.turnTiming.interrupted.interrupted,true);
            const running = live(state,next[0]);
            assert.equal(running.error,undefined);
            assert.equal(running.activeTurn.id,'new');
            assert.equal(live(running,next[1]).error,undefined);
        }
        const reopened = replay(empty,rows([...original,...next]));
        assert.equal(reopened.error,undefined);
        assert.ok(reopened.items.some(item => item.type === 'error' && item.text === expected));
        const paged = prepend(live(empty,next[0]),rows(original),'older');
        assert.equal(paged.error,undefined);
        assert.equal(paged.activeTurn.id,'new');
        assert.equal(paged.items.at(-1).text,expected);
        const unrelated = 'Other provider failure';
        assert.equal(live(reopened,failure(unrelated)).error.message,unrelated);
    });
}
