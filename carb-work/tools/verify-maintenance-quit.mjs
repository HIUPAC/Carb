import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import vm from 'node:vm';

const source = await readFile(new URL('../../app/asar/dist/main.js', import.meta.url), 'utf8');
const listenerStart = 'app.on("second-instance",';
const from = source.indexOf(listenerStart);
const to = source.indexOf('),app.on("before-quit"', from);
const guards = source.slice(source.indexOf('function isCarbUpgradeQuit(args)'), source.indexOf('function canUninstallTest()'));
assert.ok(from >= 0 && to > from && guards.includes('function isTestUninstallQuit'));
const callback = source.slice(from + listenerStart.length, to);
const executable = 'D:/Carb/Carb.exe';

function deliver(ready, running, args, data = {}) {
    const actions = [];
    const handler = vm.runInNewContext(guards + '\n(' + callback + ')', {
        app: {quit() { actions.push('quit'); }},
        process: {execPath:executable},
        samePath: (a,b) => a === b,
        updateWorkbenchReady: ready,
        runningAgents: running,
        showMainWindow: () => actions.push('show'),
    });
    handler(null, args, '', data);
    return actions;
}

test('maintenance quit rechecks work at delivery even when the old compatibility flag is present', () => {
    const args = ['--carb-quit-for-upgrade',executable,'--carb-quit-for-uninstall',executable];
    assert.deepEqual(deliver(true,1,args), []);
    assert.deepEqual(deliver(true,undefined,args), []);
    assert.deepEqual(deliver(false,0,args), []);
    assert.deepEqual(deliver(true,0,args), ['quit']);
    const data = {testUninstallExecutable:executable,carbUpgradeQuit:true};
    assert.deepEqual(deliver(true,1,[],data), []);
    assert.deepEqual(deliver(true,0,[],data), ['quit']);
    assert.deepEqual(deliver(true,0,['--carb-quit-for-upgrade','elsewhere']), ['show']);
    assert.deepEqual(deliver(true,0,[]), ['show']);
    assert.deepEqual(deliver(true,1,['--carb-quit-for-uninstall',executable]), ['quit']);
});
