import assert from 'node:assert/strict';
import { tmpdir } from 'node:os';
import { test } from 'node:test';
import { TerminalManager, platformShell } from '../../app/asar/node_modules/@harness/server/dist/terminal.js';

test('GitHub login runs the resolved binary directly and attaches duplicate clicks to the existing attempt', () => {
    const launches = [];
    const terminal = new TerminalManager({ onOutput() {}, onExit() {} }, {
        spawnPty(file, args, options) {
            const launch = { file, args, options };
            launches.push(launch);
            return {
                onData(fn) { launch.data = fn; return { dispose() {} }; },
                onExit(fn) { launch.exit = fn; },
                resize() {},
            };
        },
    });
    const command = {
        file: 'C:\\Program Files\\GitHub CLI\\gh.exe',
        args: ['auth', 'login', '--hostname', 'github.com', '--web'],
        env: { GH_PROMPT_DISABLED: '1' },
    };
    const cwd = tmpdir();
    const start = () => terminal.run('login:github-cli', command, cwd, 24, 5);
    const first = start();
    assert.equal(start(), first);
    assert.equal(launches.length, 1);
    assert.equal(launches[0].file, command.file);
    assert.deepEqual(launches[0].args, command.args);
    assert.equal(launches[0].options.env.GH_PROMPT_DISABLED, '1');
    assert.equal(launches[0].options.cwd, cwd);
    launches[0].data('device code expired');
    launches[0].exit({ exitCode: 1 });
    assert.equal(terminal.status(first).exitCode, 1);
    assert.equal(terminal.status(first).output, 'device code expired');
    assert.notEqual(start(), first);
    assert.equal(launches.length, 2);
    launches[1].exit({ exitCode: 0 });

    terminal.run('install:github-cli', 'example-installer --help', cwd, 80, 24);
    assert.equal(launches[2].file, platformShell());
    assert.equal(launches[2].args.at(-1), 'example-installer --help');
    assert.equal(launches[2].options.env.GH_PROMPT_DISABLED, process.env.GH_PROMPT_DISABLED);
    launches[2].exit({ exitCode: 0 });
});
