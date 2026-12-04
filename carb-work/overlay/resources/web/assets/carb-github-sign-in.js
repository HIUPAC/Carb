const devicePage = 'https://github.com/login/device';
const openedForTransport = new WeakMap();
const terminalEscapes = /\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|[\x00-\x09\x0b\x0c\x0e-\x1f\x7f]/g;

export function githubDeviceState(session) {
    const log = (session?.log || '').replace(terminalEscapes, '');
    const phase = session?.phase || 'idle';
    const code = phase === 'running'
        ? /\b(?:one[- ]time|device|verification|user)[ \t]+code[ \t]*(?::[ \t]*|\([ \t]*)([A-Z0-9]{4}-[A-Z0-9]{4})(?![\w-])/i.exec(log)?.[1]?.toUpperCase()
        : undefined;
    const waitingForEnter = phase === 'running' && /press\s+enter\s+to\s+open/i.test(log);
    const hasDevicePage = /https:\/\/github\.com\/login\/device(?:\.{3}|…)?(?:\s|$)/i.test(log);
    let reason;
    if (phase === 'failed') {
        if (/expired_token|expired|verification code has timed out/i.test(log)) reason = 'expired';
        else if (/access_denied|authorization_declined|user (?:has )?denied|denied by (?:the )?user/i.test(log)) reason = 'denied';
        else if (/timed? ?out|deadline exceeded|no such host|could not resolve|failed to connect|error connecting|dial (?:tcp|udp)|connectex|connection (?:refused|reset)|proxyconnect|TLS handshake|certificate|network is unreachable|unexpected EOF/i.test(log)) reason = 'connection';
        else if (/credential (?:store|manager)|saving (?:credentials|token)|write.*(?:hosts\.yml|config\.yml)|permission denied/i.test(log)) reason = 'credentials';
        else if (/rate limit|slow_down|HTTP 429/i.test(log)) reason = 'rate';
        else reason = 'other';
    }
    return { phase, code, waitingForEnter, hasDevicePage, reason };
}

function openDevicePage() {
    if (window.harness?.openExternal) return window.harness.openExternal(devicePage);
    const link = document.createElement('a');
    link.href = devicePage;
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    link.click();
    return Promise.resolve();
}

async function copyDeviceCode(code) {
    if (window.harness?.writeClipboardText) return window.harness.writeClipboardText(code);
    await navigator.clipboard.writeText(code);
}

export function createGithubSignIn(React, { subscribe, sessionFor, start, cancel, clear, key }) {
    const h = React.createElement;
    const loginKey = key('login');
    const snapshot = () => sessionFor(loginKey) ?? null;
    return function GithubSignIn({ transport, account, refresh, language, openTerminal }) {
        const session = React.useSyncExternalStore(subscribe, snapshot);
        const { phase, code, waitingForEnter, hasDevicePage, reason } = githubDeviceState(session);
        const [busy, setBusy] = React.useState(false);
        const [feedback, setFeedback] = React.useState('');
        const refreshed = React.useRef(null);
        const say = (en, zh) => language === 'zh-CN' ? zh : en;
        const running = phase === 'running';
        const checkOnly = ['connection', 'service', 'rate_limited'].includes(account.errorKind);
        React.useEffect(() => {
            if (!code || !hasDevicePage || waitingForEnter || !session?.terminalId || openedForTransport.get(transport) === session.terminalId) return;
            openedForTransport.set(transport, session.terminalId);
            Promise.resolve().then(openDevicePage).catch(() => setFeedback('open'));
        }, [code, session?.terminalId, transport, hasDevicePage, waitingForEnter]);
        React.useEffect(() => {
            if (phase !== 'succeeded' || refreshed.current === session.terminalId) return;
            refreshed.current = session.terminalId;
            Promise.resolve(refresh(true)).finally(() => {
                if (snapshot()?.terminalId === session.terminalId && snapshot()?.phase === 'succeeded') clear(loginKey);
            }).catch(() => {});
        }, [phase, session?.terminalId, refresh]);
        React.useEffect(() => {
            if (account.errorKind !== 'connection') return;
            const check = () => { void refresh(true); };
            window.addEventListener('online', check);
            return () => window.removeEventListener('online', check);
        }, [account.errorKind, refresh]);
        async function act(operation) {
            setBusy(true);
            setFeedback('');
            try {
                if (operation === 'login') await start(transport, 'login');
                else if (operation === 'cancel') await cancel(transport, loginKey);
                else await refresh(true);
            } catch { setFeedback(operation); }
            finally { setBusy(false); }
        }
        const button = (label, onClick, disabled = false) =>
            h('button', { key:label, type:'button', className:'pr-button is-secondary', onClick, disabled }, label);
        let title, detail;
        const buttons = [];
        if (running) {
            title = say('Sign in with GitHub CLI', '通过 GitHub CLI 登录');
            detail = code
                ? say('Enter this one-time code on GitHub, then approve access. This page will refresh automatically.', '在 GitHub 页面输入下方一次性验证码，再确认授权。完成后这里会自动刷新。')
                : say('Requesting a one-time code from GitHub…', '正在向 GitHub 请求一次性验证码…');
            if (code) {
                buttons.push(button(say('Open GitHub', '打开 GitHub'), () => {
                    setFeedback('');
                    Promise.resolve().then(openDevicePage).catch(() => setFeedback('open'));
                }));
            }
            if (code) buttons.push(button(say('Copy code', '复制验证码'), () => {
                copyDeviceCode(code).then(() => setFeedback('copied'), () => setFeedback('copy'));
            }));
            if (waitingForEnter) {
                detail = say('Your GitHub CLI is waiting for Enter. Continue in the terminal, then enter the code on GitHub.', '当前 GitHub CLI 正在等待回车。请在终端里按回车，然后在 GitHub 页面输入验证码。');
                buttons.push(button(say('Continue in terminal', '在终端继续'), openTerminal));
            }
            buttons.push(button(say('Cancel', '取消'), () => act('cancel'), busy || session?.canceling));
        } else {
            if (phase === 'failed') {
                title = say('GitHub sign-in failed', 'GitHub 登录失败');
                const reasons = {
                    expired:say('The one-time code expired. Start again to get a new code.', '一次性验证码已过期。重新登录即可获取新验证码。'),
                    denied:say('Authorization was declined on GitHub. Start again when you are ready to approve access.', 'GitHub 上的授权已被拒绝。你可以重新登录并确认授权。'),
                    connection:say('GitHub could not be reached. Check your network or proxy, then try again.', '无法连接 GitHub。请检查网络或代理，然后重试。'),
                    credentials:say('GitHub CLI could not save the credentials locally. Check the permissions for its configuration and credential store.', 'GitHub CLI 无法在本机保存凭据。请检查配置目录和凭据管理器权限。'),
                    rate:say('GitHub temporarily limited requests. Wait a moment, then try again.', 'GitHub 暂时限制了请求。请稍后重试。'),
                    other:say('GitHub CLI could not finish authorization.', 'GitHub CLI 未能完成授权。'),
                };
                detail = reasons[reason];
                if (reason === 'other' && Number.isInteger(session.exitCode)) detail += say(' Exit code ', ' 退出码 ') + session.exitCode + '.';
            } else if (checkOnly) {
                if (account.errorKind === 'rate_limited') {
                    title = say('GitHub request limit reached', 'GitHub 请求过于频繁');
                    detail = say('Wait for GitHub to allow more requests, then check again.', '请稍后重新检查，继续使用已有的 GitHub 登录状态。');
                } else {
                    title = account.errorKind === 'connection' ? say('Cannot connect to GitHub', '无法连接 GitHub') : say('Cannot verify GitHub account', '无法验证 GitHub 账户');
                    detail = account.errorKind === 'connection'
                        ? say('Check your network or proxy, then check the existing GitHub session again.', '请检查网络或代理，然后重新检查已有的 GitHub 登录状态。')
                        : say('GitHub could not verify the current session. Check again in a moment.', 'GitHub 暂时无法验证当前登录状态。请稍后重新检查。');
                }
            } else if (phase === 'succeeded') {
                title = say('Checking your GitHub account…', '正在检查 GitHub 登录状态…');
            } else {
                title = phase === 'canceled' ? say('GitHub sign-in canceled', '已取消 GitHub 登录') : say('Connect GitHub', '连接 GitHub');
                detail = say('Sign in on GitHub to load your pull requests.', '登录 GitHub 后即可查看你的拉取请求。');
            }
            if (!checkOnly && phase !== 'succeeded') {
                buttons.push(button(phase === 'failed' || phase === 'canceled' ? say('Sign in again', '重新登录') : say('Sign in', '登录'), () => act('login'), busy));
            }
            buttons.push(button(say('Check again', '重新检查'), () => act('check'), busy));
        }
        const notice = {
            open:say('Open https://github.com/login/device in your browser.', '请在浏览器中打开 https://github.com/login/device。'),
            copy:say('Select the code above to copy it manually.', '请选择上方验证码并手动复制。'),
            copied:say('Code copied.', '验证码已复制。'),
            login:say('Could not start GitHub CLI. Check that it is installed and try again.', '无法启动 GitHub CLI。请确认已安装，然后重试。'),
            cancel:say('Could not cancel sign-in. Try again.', '暂时无法取消登录，请重试。'),
            check:say('Could not check the session. Try again.', '暂时无法检查登录状态，请重试。'),
        }[feedback];
        return h('section', { className:'pr-list-message', 'aria-label':'GitHub' },
            h('strong', null, title), detail && h('p', {role:phase === 'failed' ? 'alert' : 'status'}, detail),
            code && h('code', {style:{userSelect:'all',fontSize:'1.25rem',letterSpacing:'0.08em'}}, code),
            h('div', {style:{display:'flex',gap:'0.5rem',justifyContent:'center',flexWrap:'wrap'}}, buttons),
            notice && h('p', {role:'status'}, notice));
    };
}
