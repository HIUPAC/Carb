import { pointsApiOrigin } from './carb-points-config.mjs';

const TIERS = [50, 100, 500];
const isToken = value => typeof value === 'string' && /^[A-Za-z0-9_-]{43}$/.test(value);
const profileError = '无法读取或保存积分账户，请检查 Carb 资料目录后重试。';

class ServiceError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

function validTier(tier) {
  return tier && TIERS.includes(tier.points) && typeof tier.price === 'string'
    && /^(?:0|[1-9]\d*)\.\d{2}$/.test(tier.price) && Number(tier.price) > 0
    && typeof tier.sku_id === 'string' && tier.sku_id.length > 0;
}

function readQr(response) {
  const url = new URL(response.qr_url);
  const expires = Date.parse(response.expires_at);
  if (url.origin !== 'https://mobilecodec.alipay.com' || url.username || url.password
      || !Number.isFinite(expires)) throw new Error('支付服务返回了无效的付款码，请重试。');
  return { url: url.href, expires };
}

export function balanceStatus(previous, current) {
  if (previous !== undefined && current > previous) {
    return '可用积分增加了 ' + (current - previous).toLocaleString('zh-CN') + '，当前余额 ' + current.toLocaleString('zh-CN') + '。';
  }
  return '余额已更新 · ' + new Date().toLocaleTimeString('zh-CN');
}

export function createWallet({ origin, storage, fetcher, locks, uuid }) {
  const base = new URL(origin);
  const localService = ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname);
  if (base.username || base.password || (base.protocol !== 'https:' &&
      !(base.protocol === 'http:' && localService))) {
    throw new Error('积分服务地址配置有误。');
  }
  const key = 'carb.desktop-points.v1.' + base.origin;
  const exclusive = task => locks ? locks.request(key, task) : task();
  const read = () => {
    try {
      const raw = storage.getItem(key);
      if (raw === null) return {};
      const state = JSON.parse(raw);
      if (!isToken(state.token)) throw new Error();
      if (state.pending && (!validTier(state.pending) || typeof state.pending.request_id !== 'string')) throw new Error();
      return state;
    } catch {
      throw new Error(profileError);
    }
  };
  const save = state => {
    try { storage.setItem(key, JSON.stringify(state)); }
    catch { throw new Error(profileError); }
  };
  async function api(path, token, data) {
    const headers = {};
    if (token) headers.Authorization = 'Bearer ' + token;
    if (data !== undefined) headers['Content-Type'] = 'application/json';
    let response;
    try {
      response = await fetcher(base.origin + '/v1/' + path, {
        method: data === undefined ? 'GET' : 'POST', headers,
        body: data === undefined ? undefined : JSON.stringify(data),
        cache: 'no-store', credentials: 'omit', redirect: 'error', referrerPolicy: 'no-referrer',
        signal: AbortSignal.timeout(15000),
      });
    } catch {
      throw new ServiceError(0, '暂时无法连接积分服务，请稍后重试。');
    }
    if (!response.ok) {
      if (response.status === 503) {
        const body = await response.json().catch(() => null);
        if (body?.detail === '支付宝商户配置尚未就绪') {
          const tip = localService
            ? '请配置 %LOCALAPPDATA%\\CarbPoints\\merchant.json，然后重启本机积分服务。'
            : '请联系服务管理员完成配置。';
          throw new ServiceError(503, body.detail + '。' + tip);
        }
      }
      const errors = {
        401: '积分账户凭证无效，请恢复账户。',
        409: '套餐或售价已变更，请重新选择。',
        410: '付款码已过期，请先刷新余额，再按需重新购买。',
        422: '充值信息无效，请重新选择套餐。',
        429: '请求过于频繁，请稍后重试。',
      };
      throw new ServiceError(response.status, errors[response.status] || '积分服务暂不可用，请稍后重试。');
    }
    return response.json();
  }
  async function balance(token) {
    const value = await api('balance', token);
    if (![value.total, value.remaining].every(n => Number.isSafeInteger(n) && n >= 0) || value.remaining > value.total) {
      throw new Error('余额数据异常，请稍后刷新。');
    }
    return value;
  }
  return {
    read,
    balance,
    account: () => exclusive(async () => {
      const state = read();
      if (state.token) return state.token;
      const { token } = await api('account', null, {});
      if (!isToken(token)) throw new Error('积分账户创建失败。');
      save({ token });
      return token;
    }),
    restore: token => exclusive(async () => {
      if (!isToken(token)) throw new Error('请输入完整的积分账户恢复码。');
      const verified = await balance(token);
      const state = read();
      if (state.token !== token) {
        if (state.pending) throw new Error('请先完成当前积分账户的付款查看。');
        save({ token });
      }
      return verified;
    }),
    async packages(token) {
      const { packages } = await api('packages', token);
      if (!Array.isArray(packages) || !packages.every(validTier)
          || new Set(packages.map(p => p.points)).size !== packages.length) {
        throw new Error('套餐数据异常，请稍后刷新。');
      }
      return packages;
    },
    reserve: (token, tier) => exclusive(() => {
      const state = read();
      if (state.token !== token) throw new Error('积分账户已切换，请重新打开。');
      if (state.pending) return state.pending;
      if (!validTier(tier)) throw new Error('请选择可购买的套餐。');
      const pending = { request_id: uuid(), points: tier.points, sku_id: tier.sku_id, price: tier.price };
      save({ token, pending });
      return pending;
    }),
    checkout: async (token, pending) => readQr(await api('purchases', token, pending)),
    finish: (token, id) => exclusive(() => {
      const state = read();
      if (state.token === token && state.pending?.request_id === id) save({ token });
    }),
  };
}

let activeDialog;

export function openPoints() {
  if (activeDialog?.open) { activeDialog.focus(); return; }
  const dialog = document.createElement('dialog');
  activeDialog = dialog;
  dialog.className = 'carb-points';
  dialog.setAttribute('aria-labelledby', 'carb-points-title');
  // All interpolated service data is assigned later through DOM properties.
  dialog.innerHTML = `
    <header><h2 id="carb-points-title">积分充值</h2><button type="button" data-close aria-label="关闭">×</button></header>
    <section class="cp-wallet"><div>可用积分<strong data-balance>—</strong></div><button type="button" data-refresh>刷新余额</button></section>
    <p role="status" data-status></p>
    <section data-catalog><h3>选择积分套餐</h3><div class="cp-plans" data-plans></div>
      <button type="button" class="cp-primary" data-buy disabled>支付宝付款</button></section>
    <section data-pending hidden><h3 data-order></h3><p data-qr-hint></p>
      <img class="cp-qr" data-qr alt="用支付宝扫一扫付款" referrerpolicy="no-referrer" hidden>
      <div class="cp-actions"><button type="button" data-retry>重新获取付款码</button>
      <button type="button" data-finish>返回套餐</button></div></section>
    <details data-account><summary>积分账户备份与恢复</summary>
      <p>换电脑或重装前请保存恢复码。持有码的人可以访问这个积分账户。</p>
      <button type="button" data-reveal>查看我的恢复码</button>
      <input data-backup aria-label="我的恢复码" readonly hidden>
      <label>恢复已有账户<input data-code type="password" autocomplete="off" spellcheck="false" placeholder="输入恢复码"></label>
      <button type="button" data-restore>恢复账户</button></details>`;
  document.body.append(dialog);
  dialog.showModal();
  const el = name => dialog.querySelector('[data-' + name + ']');
  const status = message => { if (dialog.open) el('status').textContent = message; };
  let wallet, token, packages = [], selected, pending, qr, poll, expiryTimer, refreshJob, lastBalance;
  let busy = false;
  const stopWatching = () => { clearTimeout(poll); clearTimeout(expiryTimer); };
  const setBusy = value => {
    busy = value;
    for (const name of ['buy', 'retry', 'finish', 'restore', 'refresh', 'reveal']) el(name).disabled = value;
    el('buy').disabled = value || !selected || !token;
    el('reveal').disabled = value || !token;
  };
  const guarded = action => async () => {
    if (busy) return;
    setBusy(true);
    try { await action(); }
    catch (error) { status(error.message || '操作失败，请稍后重试。'); }
    finally { if (dialog.open) setBusy(false); }
  };
  function renderPlans() {
    const container = el('plans');
    container.replaceChildren();
    for (const points of TIERS) {
      const tier = packages.find(item => item.points === points);
      const button = document.createElement('button');
      button.type = 'button';
      button.disabled = !tier;
      button.setAttribute('aria-pressed', String(!!tier && selected?.points === points));
      const label = document.createElement('strong');
      label.textContent = points + ' 积分';
      const price = document.createElement('span');
      price.textContent = tier ? '¥' + tier.price : '暂不可购';
      button.append(label, price);
      button.onclick = () => {
        if (busy) return;
        selected = tier;
        for (const plan of container.children) plan.setAttribute('aria-pressed', String(plan === button));
        setBusy(false);
      };
      container.append(button);
    }
  }
  async function list() {
    packages = [];
    selected = null;
    renderPlans();
    const available = await wallet.packages(token);
    if (!dialog.open) return;
    packages = available;
    renderPlans();
    if (!packages.length) status('当前没有可购买的积分套餐。');
  }
  async function refresh() {
    if (!token || !dialog.open) return;
    if (refreshJob) return refreshJob;
    const owner = token;
    refreshJob = wallet.balance(owner).then(value => {
      if (dialog.open && token === owner) {
        el('balance').textContent = value.remaining.toLocaleString('zh-CN');
        status(balanceStatus(lastBalance, value.remaining));
        lastBalance = value.remaining;
      }
    });
    try { await refreshJob; } finally { refreshJob = undefined; }
  }
  function watch(expires) {
    stopWatching();
    let count = 0;
    const next = async () => {
      if (!dialog.open || !qr || Date.now() >= expires) return;
      try { await refresh(); } catch (error) { status(error.message); }
      if (qr?.expires !== expires || !dialog.open) return;
      if (++count < 12) poll = setTimeout(next, 5000);
      else el('qr-hint').textContent = '如果已经付款，可点击「刷新余额」查看最新积分。';
    };
    poll = setTimeout(next, 3500);
    expiryTimer = setTimeout(() => {
      if (!dialog.open || qr?.expires !== expires) return;
      qr = null;
      el('qr').hidden = true;
      el('qr-hint').textContent = '付款码已过期。已经付款可刷新余额，需要继续购买可返回套餐。';
    }, Math.max(0, Math.min(expires - Date.now(), 2147483647)));
  }
  function renderPending() {
    stopWatching();
    qr = null;
    el('qr').hidden = true;
    el('qr').removeAttribute('src');
    el('catalog').hidden = !!pending;
    el('pending').hidden = !pending;
    if (!pending) return;
    el('order').textContent = pending.points + ' 积分 · ¥' + pending.price;
    el('qr-hint').textContent = '正在获取本次付款码…';
  }
  async function checkout() {
    pending = await wallet.reserve(token, selected);
    if (!dialog.open) return;
    renderPending();
    try {
      const result = await wallet.checkout(token, pending);
      if (!dialog.open) return;
      if (result.expires <= Date.now()) throw new ServiceError(410, '付款码已过期。');
      qr = result;
      el('qr').src = qr.url;
      el('qr').hidden = false;
      el('qr-hint').textContent = '用支付宝扫一扫。付款后余额会自动刷新，也可以点击「刷新余额」。';
      watch(qr.expires);
    } catch (error) {
      if (!dialog.open) return;
      if ([409, 410, 422].includes(error.status)) {
        await wallet.finish(token, pending.request_id);
        pending = null;
        renderPending();
        await Promise.allSettled([list(), refresh()]);
      } else {
        el('qr-hint').textContent = '可使用同一笔充值请求重新获取付款码。';
      }
      throw error;
    }
  }
  async function start() {
    wallet ??= createWallet({ origin: pointsApiOrigin, storage: localStorage, fetcher: fetch,
      locks: navigator.locks, uuid: () => crypto.randomUUID() });
    token = await wallet.account();
    if (!dialog.open) return;
    pending = wallet.read().pending;
    renderPending();
    const results = await Promise.allSettled([refresh(), pending ? checkout() : list()]);
    const failed = results.find(result => result.status === 'rejected');
    if (failed) throw failed.reason;
  }
  el('close').onclick = () => dialog.close();
  el('buy').onclick = guarded(checkout);
  el('retry').onclick = guarded(checkout);
  el('refresh').onclick = guarded(async () => {
    if (!token || (!pending && !packages.length)) await start();
    else await refresh();
  });
  el('finish').onclick = guarded(async () => {
    if (!window.confirm('返回后仍可刷新余额。若已付款，请等积分到账后再购买。确定返回套餐吗？')) return;
    await wallet.finish(token, pending.request_id);
    pending = null;
    renderPending();
    await Promise.all([refresh(), list()]);
  });
  el('qr').onerror = () => {
    el('qr').hidden = true;
    el('qr-hint').textContent = '付款码图片加载失败，请重新获取。';
  };
  el('reveal').onclick = () => {
    const field = el('backup');
    field.hidden = !field.hidden;
    field.value = field.hidden ? '' : token;
    el('reveal').textContent = field.hidden ? '查看我的恢复码' : '隐藏恢复码';
    if (!field.hidden) { field.focus(); field.select(); }
  };
  const hideBackup = () => {
    el('backup').hidden = true;
    el('backup').value = '';
    el('reveal').textContent = '查看我的恢复码';
  };
  el('account').ontoggle = () => { if (!el('account').open) { hideBackup(); el('code').value = ''; } };
  el('restore').onclick = guarded(async () => {
    const candidate = el('code').value.trim();
    if (token && token !== candidate && !window.confirm('请先保存当前账户的恢复码。确定切换到输入的积分账户吗？')) return;
    if (!wallet) throw new Error('积分服务配置不可用。');
    const current = await wallet.restore(candidate);
    if (!dialog.open) return;
    token = candidate;
    lastBalance = current.remaining;
    el('code').value = '';
    hideBackup();
    el('balance').textContent = current.remaining.toLocaleString('zh-CN');
    status('积分账户已恢复。');
    await list();
  });
  const onFocus = () => {
    if (pending && !busy && dialog.open) refresh().catch(error => status(error.message));
  };
  window.addEventListener('focus', onFocus);
  dialog.addEventListener('close', () => {
    stopWatching();
    window.removeEventListener('focus', onFocus);
    dialog.remove();
    if (activeDialog === dialog) activeDialog = null;
  }, { once: true });
  renderPlans();
  if (pointsApiOrigin) {
    guarded(start)();
  } else {
    el('refresh').disabled = true;
    el('account').hidden = true;
    status('积分充值服务尚未开通。服务开通后，可在这里选择套餐并扫码付款。');
  }
}
