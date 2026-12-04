import assert from 'node:assert/strict';
import {execFile} from 'node:child_process';
import {mkdtemp, readFile, rm} from 'node:fs/promises';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import {promisify} from 'node:util';
import {githubDeviceState} from '../../app/resources/web/assets/carb-github-sign-in.js';

test('classifies device authorization errors and only shows a current labeled code', () => {
    for (const [log,reason] of [
        ['expired_token','expired'], ['access_denied','denied'], ['dial tcp: i/o timeout','connection'],
        ['HTTP 429','rate'], ['error saving token','credentials'], ['unknown failure','other'],
    ]) {
        const state = githubDeviceState({phase:'failed',log:'one-time code: ABCD-1234\n' + log});
        assert.equal(state.reason,reason);
        assert.equal(state.code,undefined);
    }
    const pending = githubDeviceState({phase:'running',log:'First copy your one-time code: \x1b[1mABCD-1234\x1b[0m\nOpen this URL: https://github.com/login/device'});
    assert.equal(pending.code,'ABCD-1234');
    assert.equal(pending.hasDevicePage,true);
    const copied = githubDeviceState({phase:'running',log:'✓ One-time code (WXYZ-7890) copied to clipboard\nPress Enter to open https://github.com/login/device...'});
    assert.equal(copied.code,'WXYZ-7890');
    assert.equal(copied.waitingForEnter,true);
    assert.equal(copied.hasDevicePage,true);
    assert.equal(githubDeviceState({phase:'running',log:'random ABCD-1234 https://github.com/login/device.attacker.example'}).hasDevicePage,false);
    assert.equal(githubDeviceState({phase:'running',log:'random ABCD-1234'}).code,undefined);
});

async function exercise() {
    const language = new URL(location.href).searchParams.get('language');
    localStorage.setItem('test.uiLanguage', language);
    const {React,DOM,ListSchema} = await import('/assets/index-dY3kjCLH.js');
    const {PullRequestsView} = await import('/assets/PullRequestsView-Cnb0xbKF.js');
    const events = new Map(), operations = [], urls = [], codes = [];
    let status = 'connection', terminalId, log = '', exitCode = null, revision = 0, checks = 0;
    const emit = (type,value) => { for (const fn of events.get(type) || []) fn(value); };
    const transport = {
        on(type,fn) { if (!events.has(type)) events.set(type,new Set()); events.get(type).add(fn); return () => events.get(type).delete(fn); },
        onState() { return () => {}; }, onSequenceGap() { return () => {}; },
        async request(method, args) {
            operations.push(method);
            if (method === 'pullRequests.list') {
                if (args.refresh) checks++;
                return ListSchema.parse({account:{available:true,authenticated:status === 'ready',...(status !== 'ready' && {errorKind:status})},items:[],truncated:false,fetchedAt:Date.now()});
            }
            if (method === 'pullRequests.setup') {
                if (args.action !== 'login') throw Error('Wrong action');
                terminalId = 'terminal-' + ++revision; log = ''; exitCode = null;
                return {terminalId};
            }
            if (method === 'terminal.status') return {status:exitCode === null?'running':'exited',output:log,outputOffset:0,exitCode};
            if (method === 'terminal.close') { exitCode = 1; emit('terminal.exit',{terminalId,exitCode});return {}; }
            throw Error('Unexpected method ' + method);
        },
    };
    window.harness = {openExternal:async url => { urls.push(url); },writeClipboardText:async text => {codes.push(text);}};
    const container = document.querySelector('#root'), errors=[];
    const root = DOM.createRoot(container,{onUncaughtError:error => errors.push(error.message)});
    root.render(React.createElement(PullRequestsView,{transport,onSetupTerminalOpen:()=>{throw Error('unexpected terminal');}}));
    const wait = () => new Promise(resolve => setTimeout(resolve,100));
    const zh = language === 'zh-CN';
    const panel = () => container.querySelector('section[aria-label=GitHub]');
    const body = () => panel()?.textContent || '';
    const click = (en,cn) => {
        const wanted=zh?cn:en;
        const found=[...panel().querySelectorAll('button')].find(button => button.textContent === wanted);
        if (!found) throw Error('Missing button ' + wanted);
        found.click();
    };
    const output = text => {
        const offset = log.length; log += text;
        emit('terminal.output',{terminalId,data:text,outputOffset:offset});
    };
    await wait();
    const networkOnly = body().includes(zh?'无法连接 GitHub':'Cannot connect to GitHub') && panel().querySelectorAll('button').length === 1;
    status = 'rate_limited'; window.dispatchEvent(new Event('online')); await wait();
    const rateOnly = body().includes(zh?'请求过于频繁':'request limit reached') && panel().querySelectorAll('button').length === 1;
    status = 'auth_required'; click('Check again','重新检查'); await wait();
    click('Sign in','登录'); await wait();
    output('! First copy your one-time code: ABCD-1234\n'); await wait();
    const unopened = urls.length === 0;
    output('Open this URL to continue in your web browser: https://github.com/login/device\n'); await wait();
    output('\n'); await wait();
    click('Copy code','复制验证码'); await wait();
    const pending = body().includes('ABCD-1234') && urls.length === 1;
    click('Open GitHub','打开 GitHub'); await wait();
    output('authentication failed: expired_token\n'); exitCode = 1; emit('terminal.exit',{terminalId,exitCode}); await wait();
    const expired = body().includes(zh?'验证码已过期':'code expired') && !body().includes('ABCD-1234');
    click('Sign in again','重新登录'); await wait();
    click('Cancel','取消'); await wait();
    const canceled = body().includes(zh?'已取消':'canceled');
    click('Sign in again','重新登录'); await wait();
    output('One-time code (EFGH-5678) copied to clipboard\nOpen this URL: https://github.com/login/device\n'); await wait();
    status = 'ready'; exitCode = 0; emit('terminal.exit',{terminalId,exitCode}); await wait();
    const loaded = !panel() && !!container.querySelector('.pr-list-message');
    root.unmount();
    return {networkOnly,rateOnly,unopened,pending,expired,canceled,loaded,urls,codes,checks,revision,errors,input:operations.includes('terminal.input')};
}

test('PR screen handles connection checks, opens only the official page, retries and refreshes on success', async () => {
    const root = path.resolve(import.meta.dirname,'../../app/resources/web/assets');
    const chrome = process.env.CARB_TEST_CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
    const index = 'index-dY3kjCLH.js';
    const main = await readFile(path.join(root,index),'utf8');
    const bootstrap = '(0,Zs.createRoot)(GP).render((0,Z.jsx)(y.StrictMode,{children:(0,Z.jsxs)(WP,{children:[(0,Z.jsx)(XN,{}),Sd?(0,Z.jsx)(JP,{}):null]})}));';
    assert(main.includes(bootstrap));
    const fixture = main.replace(bootstrap,'') + '\nexport {y as React,Zs as DOM,ll as ListSchema};';
    const server = http.createServer(async (req,res) => {
        try {
            const url = new URL(req.url,'http://127.0.0.1');
            if (url.pathname === '/') {
                res.setHeader('Content-Type','text/html;charset=utf-8');
                res.end('<meta charset=utf-8><div id=root></div><pre id=result></pre><script type=module src="/exercise.js"></script>'); return;
            }
            res.setHeader('Content-Type','text/javascript;charset=utf-8');
            if (url.pathname === '/exercise.js') {
                res.end('try{document.querySelector("#result").textContent=JSON.stringify(await ('+exercise.toString()+')())}catch(e){document.querySelector("#result").textContent=JSON.stringify({error:e.stack})}'); return;
            }
            if (!/^\/assets\/[-a-zA-Z0-9_.]+$/.test(url.pathname)) return res.writeHead(404).end();
            const name = url.pathname.slice(8);
            if (name.endsWith('.css')) res.setHeader('Content-Type','text/css');
            res.end(name === index ? fixture : await readFile(path.join(root,name)));
        } catch { res.writeHead(404).end(); }
    });
    await new Promise(resolve => server.listen(0,'127.0.0.1',resolve));
    const profile = await mkdtemp(path.join(os.tmpdir(),'carb-github-ui-'));
    try {
        for (const language of ['en','zh-CN']) {
            const {stdout} = await promisify(execFile)(chrome,[
                '--headless=new','--disable-gpu','--disable-background-networking','--disable-sync','--no-first-run',
                '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1','--user-data-dir='+profile,
                '--dump-dom','--virtual-time-budget=8000','http://127.0.0.1:'+server.address().port+'/?language='+language,
            ],{timeout:30000,windowsHide:true,maxBuffer:4*1024*1024});
            const json = stdout.match(/<pre id="result">([\s\S]*?)<\/pre>/)?.[1];
            assert.ok(json,'No browser result');
            const r=JSON.parse(json.replaceAll('&quot;','"').replaceAll('&amp;','&').replaceAll('&lt;','<').replaceAll('&gt;','>'));
            assert.equal(r.error,undefined,r.error);
            assert.deepEqual([r.networkOnly,r.rateOnly,r.unopened,r.pending,r.expired,r.canceled,r.loaded],[true,true,true,true,true,true,true]);
            assert.deepEqual(r.urls,Array(3).fill('https://github.com/login/device'));
            assert.deepEqual(r.codes,['ABCD-1234']);
            assert.deepEqual([r.checks,r.revision,r.errors,r.input],[3,3,[],false]);
        }
    } finally {
        server.closeAllConnections(); server.close();
        await rm(profile,{recursive:true,force:true,maxRetries:5,retryDelay:200});
    }
});
