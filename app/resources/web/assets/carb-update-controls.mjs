const translations = {
  'zh-CN': ['软件更新', '自动更新', '手动更新', '自动下载新版本，在任务完成且电脑空闲时重启 Carb。', '检查更新', '安装并重启', '关闭', '当前已是最新版本。', '正在检查更新…', '正在下载', '更新已就绪', '更新失败', '任务完成后再重试。'],
  ja: ['ソフトウェア更新', '自動更新', '手動更新', '新しいバージョンをダウンロードし、タスク完了後、操作していない時に Carb を再起動します。', '更新を確認', 'インストールして再起動', '閉じる', '最新バージョンです。', '更新を確認中…', 'ダウンロード中', '更新の準備ができました', '更新に失敗しました', 'タスク完了後に再度お試しください。'],
  en: ['Software updates', 'Automatic updates', 'Manual updates', 'Download new versions and restart Carb when tasks have finished and the computer is idle.', 'Check for updates', 'Install and restart', 'Close', 'Carb is up to date.', 'Checking for updates…', 'Downloading', 'Update ready', 'Update failed', 'Try again after active tasks have finished.'],
};
function copy(language) { return translations[language] ?? translations.en; }
function bridge() { return window.carb ?? window.harness; }
const releases = 'https://github.com/HIUPAC/Carb/releases/latest';
function releaseLabel(language) {
  return language === 'zh-CN' ? '下载最新版本' : language === 'ja' ? '最新版をダウンロード' : 'Download latest release';
}
function modeHint(language, mode) {
  if (mode !== 'manual') return copy(language)[3];
  if (language === 'zh-CN') return '点击“检查更新”后才会下载新版本。下载完成后，由你选择何时安装并重启。';
  if (language === 'ja') return '「更新を確認」を選択したときだけダウンロードします。インストールと再起動のタイミングは自分で決められます。';
  return 'Select “Check for updates” to download a new version. You choose when to install it and restart Carb.';
}
function loadStyles() {
  if (document.querySelector('link[data-carb-update-style]')) return;
  const style = document.createElement('link');
  style.dataset.carbUpdateStyle = '';
  style.rel = 'stylesheet';
  style.href = new URL('./carb-update-controls.css', import.meta.url).href;
  document.head.append(style);
}

export function onboardingUpdateMode(react, jsx, language) {
  const api = bridge(), t = copy(language);
  const [mode, setMode] = react.useState(null);
  const [error, setError] = react.useState('');
  react.useEffect(() => {
    if (!api?.setUpdateMode) return;
    loadStyles();
    let alive = true;
    api.getUpdateState().then(state => { if (alive) setMode(state.mode); }).catch(() => { if (alive) setError(t[11]); });
    return () => { alive = false; };
  }, [api, language]);
  if (!api?.setUpdateMode) return null;
  const choose = async event => {
    const value = event.target.value;
    try { setMode(await api.setUpdateMode(value)); setError(''); } catch { setError(t[11]); }
  };
  return jsx.jsxs('fieldset', { className: 'carb-update-mode', children: [
    jsx.jsx('legend', { children: t[0] }),
    ...['automatic', 'manual'].map((value, i) => jsx.jsxs('label', { children: [
      jsx.jsx('input', { type: 'radio', name: 'carb-update-mode', value, checked: mode === value, disabled: !mode, onChange: choose }),
      t[i + 1],
    ] }, value)),
    jsx.jsx('p', { children: error || modeHint(language, mode), role: error ? 'alert' : undefined }),
  ] });
}

export async function openUpdateSettings(language) {
  const api = bridge();
  if (!api?.setUpdateMode) return;
  const existing = document.querySelector('dialog.carb-update-dialog[open]');
  if (existing) { existing.focus(); return; }
  loadStyles();
  const t = copy(language);
  const modal = document.createElement('dialog');
  modal.className = 'carb-update-dialog';
  modal.setAttribute('aria-labelledby', 'carb-update-title');
  modal.innerHTML = '<h2 id="carb-update-title"></h2><div class="carb-update-mode"><label><input name="carb-update-pref" type="radio" value="automatic"><span></span></label><label><input name="carb-update-pref" type="radio" value="manual"><span></span></label><p></p></div><p data-status role="status"></p><footer><button data-check></button><button data-install hidden></button><button data-close autofocus></button></footer>';
  const el = selector => modal.querySelector(selector);
  const radios = [...modal.querySelectorAll('input')];
  el('h2').textContent = t[0];
  const hint = el('.carb-update-mode p');
  hint.setAttribute('aria-live', 'polite');
  const check = el('[data-check]'), install = el('[data-install]'), status = el('[data-status]');
  const manualDownload = document.createElement('button');
  manualDownload.textContent = releaseLabel(language);
  manualDownload.title = releases;
  manualDownload.onclick = async () => {
    try { await api.openTaskExternal(releases); }
    catch { status.textContent = manualDownload.textContent + ' · ' + releases; }
  };
  check.before(manualDownload);
  check.textContent = t[4]; install.textContent = t[5]; el('[data-close]').textContent = t[6];
  const showError = error => { status.textContent = t[11] + ' · ' + (error?.message || releases); };
  let savedMode;
  const render = state => {
    if (!modal.open) return;
    savedMode = state.mode;
    hint.textContent = modeHint(language, savedMode);
    for (const radio of radios) { radio.checked = radio.value === state.mode; radio.disabled = false; }
    check.disabled = ['checking', 'downloading', 'preparing', 'ready'].includes(state.status);
    install.hidden = state.status !== 'ready';
    const version = 'Carb ' + state.currentVersion;
    const messages = { current: t[7], checking: t[8], downloading: t[9] + ' ' + (state.progress ?? 0) + '%',
      ready: t[10] + ' · ' + state.version, error: t[11] + ' · ' + (state.error ?? ''), preparing: t[9] + ' 100%' };
    status.textContent = messages[state.status] ? version + ' · ' + messages[state.status] : version;
  };
  for (const [i, radio] of radios.entries()) {
    radio.nextElementSibling.textContent = t[i + 1];
    radio.disabled = true;
    radio.onchange = async () => {
      for (const input of radios) input.disabled = true;
      try {
        savedMode = await api.setUpdateMode(radio.value);
        render(await api.getUpdateState());
      } catch (error) {
        for (const input of radios) { input.checked = input.value === savedMode; input.disabled = false; }
        hint.textContent = modeHint(language, savedMode);
        showError(error);
      }
    };
  }
  check.onclick = async () => {
    check.disabled = true;
    try { render(await api.checkForUpdates()); } catch (error) { check.disabled = false; showError(error); }
  };
  install.onclick = async () => {
    install.disabled = true;
    try {
      if (!await api.installUpdate()) {
        const state = await api.getUpdateState();
        if (state.status === 'error') render(state);
        else status.textContent = t[12];
      }
    } catch (error) { showError(error); }
    finally { install.disabled = false; }
  };
  el('[data-close]').onclick = () => modal.close();
  document.body.append(modal);
  modal.showModal();
  const unsubscribe = api.onUpdateState(render);
  modal.addEventListener('close', () => { unsubscribe(); modal.remove(); }, { once: true });
  try { render(await api.getUpdateState()); } catch (error) { showError(error); }
}
