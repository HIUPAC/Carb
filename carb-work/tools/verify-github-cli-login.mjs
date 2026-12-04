import assert from 'node:assert/strict';
import { copyFile, cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { readAsar } from './asar-files.mjs';

const root = fileURLToPath(new URL('../..', import.meta.url));
const temporary = await mkdtemp(path.join(os.tmpdir(), 'carb-gh-qa-'));
const environment = { ...process.env };
try {
    const modules = path.join(temporary, 'node_modules');
    const src = path.join(root, 'app/asar/node_modules/@harness');
    for (const name of ['proc', 'contracts']) {
        await cp(path.join(src, name), path.join(modules, '@harness', name), { recursive: true });
    }
    // The source snapshot intentionally omits third-party libraries.
    if (process.env.CARB_QA_NODE_MODULES) {
        await cp(path.join(process.env.CARB_QA_NODE_MODULES, 'zod'), path.join(modules, 'zod'), { recursive: true });
    } else {
        const runtime = process.env.CARB_INSTALL_PAYLOAD ?? path.join(root, '.build/Carb-5.6.16');
        const archive = await readAsar(path.join(runtime, 'resources/app.asar'));
        for (const [name, bytes] of archive.entries) {
            if (!name.startsWith('node_modules/zod/') || !/\.(?:json|js|cjs|mjs)$/.test(name)) continue;
            const file = path.join(temporary, name);
            await mkdir(path.dirname(file), { recursive: true });
            await writeFile(file, bytes);
        }
    }
    const serverDir=path.join(modules,'@harness/server/dist');
    await mkdir(serverDir,{recursive:true});
    await writeFile(path.join(modules,'@harness/server/package.json'), '{"type":"module"}');
    for (const name of ['pull-requests.js', 'pull-request-images.js']) {
        await copyFile(path.join(src, 'server/dist', name), path.join(serverDir, name));
    }
    const { PullRequestService, githubSetupCommand, resolveGithubCli, runGh } =
        await import(pathToFileURL(path.join(serverDir, 'pull-requests.js')));
    const { PullRequestAccountSchema } =
        await import(pathToFileURL(path.join(modules, '@harness/contracts/dist/pull-requests.js')));

    let perform = () => { throw new Error('unexpected query'); };
    let available = false;
    const service = new PullRequestService({
        installed: async () => available,
        run: async args => { assert.deepEqual(args, ['api', 'user']); return perform(); },
        resolveProjects: async () => new Map(),
    });
    assert.equal((await service.list([],true)).account.available,false);
    available = true;
    for (const [message, errorKind] of [
        ['To get started with GitHub CLI, please run: gh auth login','auth_required'],
        ['gh: Bad credentials (HTTP 401)','auth_required'],
        ['error connecting to api.github.com','connection'],
        ['Post https://example.invalid: proxyconnect tcp: dial tcp 127.0.0.1:5029: connectex: Connection refused','connection'],
        ['Get https://example.invalid: tls: failed to verify certificate: x509: certificate signed by unknown authority','connection'],
        ['GitHub did not respond in time','connection'],
        ['gh: API rate limit exceeded (HTTP 403). Try gh auth login.','rate_limited'],
        ['gh: Too Many Requests (HTTP 429)','rate_limited'],
        ['gh: forbidden by organization policy (HTTP 403)','service'],
        ['error connecting to api.github.com; try gh auth login','connection'],
        ['gh: Service Unavailable (HTTP 503)','service'],
        ['unknown private upstream diagnostic','service'],
    ]) {
        perform = () => { throw Error(message); };
        const account = (await service.list([],true)).account;
        assert.equal(PullRequestAccountSchema.parse(account).errorKind,errorKind,message);
        assert.equal(account.authenticated,false);
        assert(!account.error.includes(message));
    }
    let release;
    let firstStarted;
    const started=new Promise(resolve=>{ firstStarted=resolve; });
    let calls=0;
    const concurrent=new PullRequestService({installed:async()=>true,run:async()=>{
        if (++calls===1) {
            firstStarted();
            await new Promise(resolve=>{ release=resolve; });
            throw Error('gh auth login');
        }
        throw Error('GitHub did not respond in time');
    }});
    const old=concurrent.list([], true);
    await started;
    const next=concurrent.list([], true), duplicate=concurrent.list([], true);
    release();
    assert.equal((await old).account.errorKind,'auth_required');
    assert.equal((await next).account.errorKind,'connection');
    assert.deepEqual(await duplicate, await next);
    assert.equal(calls,2);
    perform = () => '{"login":"provider-test"}';
    assert.deepEqual(await service.account(true), {available:true,authenticated:true,login:'provider-test'});
    assert.equal(await githubSetupCommand('install', 'win32'), 'winget install --id GitHub.cli');
    const server = await readFile(path.join(src,'server/dist/server.js'),'utf8');
    assert.ok(server.includes('const command = await githubSetupCommand(p.action);'));
    if (process.platform === 'win32') {
        // Only the isolated Node executable can run. No credentials, network calls or OAuth requests.
        const bin = path.join(temporary, 'Programs & command QA', 'GitHub CLI');
        const fake = path.join(bin, 'gh.exe');
        await mkdir(bin, { recursive: true });
        await copyFile(process.execPath,fake);
        for (const key of ['ProgramFiles(x86)','ProgramW6432','APPDATA','GH_TOKEN','GITHUB_TOKEN']) delete process.env[key];
        process.env.PROGRAMFILES=path.dirname(bin);
        process.env.LOCALAPPDATA=temporary;
        process.env.USERPROFILE=temporary;
        process.env.ProgramData=temporary;
        process.env.PATH=temporary;
        const resolved=await resolveGithubCli();
        assert.equal(path.normalize(resolved),fake);
        const command=await githubSetupCommand('login');
        assert.deepEqual(command,{file:fake,args:['auth','login','--hostname','github.com','--web'],env:{GH_PROMPT_DISABLED:'1'}});
        const actual=await runGh(['-e','console.log(JSON.stringify([process.execPath,process.env.GH_HOST]))']);
        assert.deepEqual(JSON.parse(actual),[fake,'github.com']);
        const shimBin=path.join(temporary,'shim & folder');
        await mkdir(shimBin);
        const shimFile=path.join(shimBin,'gh.cmd');
        await writeFile(shimFile,'@exit /b 0\r\n');
        process.env.PATH=shimBin;
        assert.equal((await resolveGithubCli()).toLowerCase(),shimFile.toLowerCase());
        const shimCommand=await githubSetupCommand('login');
        assert.match(shimCommand,/^set GH_PROMPT_DISABLED=1&&powershell\.exe /);
        const script=Buffer.from(shimCommand.split(' ').at(-1),'base64').toString('utf16le');
        assert.ok(script.toLowerCase().includes(shimFile.toLowerCase()) && script.includes("'--web'"));
    }
    console.log('GitHub PR setup: signed out, unreachable proxy/TLS, GitHub service failures, retry after recovery, shared CLI and fixed device arguments passed.');
} finally {
    for (const key of Object.keys(process.env)) if (!(key in environment)) delete process.env[key];
    Object.assign(process.env, environment);
    await rm(temporary,{recursive:true,force:true});
}
