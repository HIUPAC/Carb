import assert from 'node:assert/strict';
import { execFile, spawn } from 'node:child_process';
import { mkdtemp, open, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { promisify } from 'node:util';
import { test } from 'node:test';
import { loadDefaultSkills } from '../../app/asar/node_modules/@harness/server/dist/default-skills.js';
import { userVisibleSkills, withoutBundledCommands } from '../../app/asar/node_modules/@harness/server/dist/carb-user-skills.js';

const resources = path.resolve(import.meta.dirname, '../../app/resources/default-skills');
const helper = path.join(resources, 'skills/computer-use/scripts/window.ps1');

test('normal session discovery includes computer use while settings and slash suggestions hide it', () => {
    const bundle = loadDefaultSkills(resources);
    const item = bundle.skills.find(skill => skill.name === 'computer-use');
    assert.ok(item?.enabled);
    assert.match(bundle.catalog, /computer-use/);
    assert.deepEqual(userVisibleSkills([item], resources, os.tmpdir()), []);
    const command = bundle.commands.find(command => command.name === 'computer-use');
    assert.ok(command?.aliases.includes('carb:computer-use'));
    assert.deepEqual(withoutBundledCommands({ commands: [command] }, bundle.commands).commands, []);
});

test('Windows desktop can fill and submit a local form using its visible controls', { skip: process.platform !== 'win32', timeout: 60000 }, async () => {
    const temp = await mkdtemp(path.join(os.tmpdir(), 'carb-window-test-'));
    const fixture = path.join(temp, 'fixture.ps1');
    const fixtureText = `
param([string]$Folder)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationFramework
Add-Type -TypeDefinition 'using System; using System.Runtime.InteropServices; public static class FixtureWindow { [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hwnd, int command); }'
$markup = [xml]@'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
        Title="Carb window skill verification" Height="230" Width="400" ShowActivated="False">
    <StackPanel Margin="20">
        <TextBox x:Name="TitleField" AutomationProperties.Name="Project title" />
        <PasswordBox x:Name="SecretField" AutomationProperties.Name="Protected secret" />
        <Button x:Name="ApplyButton" Content="Apply draft" />
    </StackPanel>
</Window>
'@
$form = [Windows.Markup.XamlReader]::Load([Xml.XmlNodeReader]::new($markup))
$field = $form.FindName('TitleField')
$form.FindName('SecretField').Password = 'hidden value'
$form.FindName('ApplyButton').Add_Click({ [IO.File]::WriteAllText((Join-Path $Folder 'applied.txt'), $field.Text) })
$timer = New-Object Windows.Threading.DispatcherTimer
$timer.Interval = [TimeSpan]::FromMilliseconds(150)
$timer.Add_Tick({ if (Test-Path -LiteralPath (Join-Path $Folder 'close')) { $form.Close() } })
$form.Add_ContentRendered({
    $handle = [Windows.Interop.WindowInteropHelper]::new($form).Handle
    [void][FixtureWindow]::ShowWindow($handle,5)
    $timer.Start()
    [IO.File]::WriteAllText((Join-Path $Folder 'ready'), [string]$handle.ToInt64())
})
$form.ShowDialog() | Out-Null
$timer.Stop()
`;
    await writeFile(fixture, fixtureText);
    const shell = ['-NoProfile', '-NonInteractive', '-File'];
    const child = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-STA', '-File', fixture, temp], { windowsHide: true, stdio: 'ignore' });
    const closed = new Promise(resolve => child.once('exit', resolve));
    async function waitForFile(name) {
        for (let attempt = 0; attempt < 100; attempt++) {
            if (child.exitCode !== null) throw new Error('Desktop fixture exited early');
            try { return await readFile(path.join(temp, name), 'utf8'); }
            catch (error) { if (error.code !== 'ENOENT') throw error; }
            await delay(100);
        }
        throw new Error('Desktop fixture did not produce ' + name);
    }
    const run = async args => JSON.parse((await promisify(execFile)('powershell.exe', [...shell, helper, ...args], { windowsHide: true, timeout: 12000 })).stdout);
    try {
        const handle = await waitForFile('ready');
        const windows = await run(['-Action', 'Windows', '-ProcessName', 'powershell']);
        const actual = windows.filter(window => window.processId === child.pid);
        assert.ok(actual.some(window => String(window.windowHandle) === handle), JSON.stringify({ fixture: child.pid, handle, actual }));
        const target = ['-ProcessId', String(child.pid), '-WindowHandle', handle];
        const { controls } = await run(['-Action', 'Inspect', ...target]);
        const input = controls.find(control => control.name === 'Project title' && control.actions.includes('SetValue'));
        const submit = controls.find(control => control.name === 'Apply draft' && control.actions.includes('Invoke'));
        assert.ok(input && submit, JSON.stringify(controls));
        assert.doesNotMatch(JSON.stringify(controls), /Protected secret|hidden value/);
        await assert.rejects(run(['-Action', 'Invoke', ...target, '-ControlKey', 'obsolete']));
        const content = '设计草案 100% & "review"';
        const draft = path.join(temp, 'source text.txt');
        await writeFile(draft, content);
        await run(['-Action', 'SetValue', ...target, '-ControlKey', input.key, '-TextFile', draft]);
        assert.equal((await run(['-Action', 'ReadValue', ...target, '-ControlKey', input.key])).value, content);
        await run(['-Action', 'Invoke', ...target, '-ControlKey', submit.key]);
        assert.equal(await waitForFile('applied.txt'), content);
    } finally {
        await (await open(path.join(temp, 'close'), 'w')).close();
        const stillRunning = await Promise.race([closed.then(() => false), delay(3000, true, { ref: false })]);
        if (stillRunning) { child.kill(); await closed; }
        await rm(temp, { recursive: true, force: true });
    }
});
