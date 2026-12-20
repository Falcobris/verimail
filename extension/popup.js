import { formatRelativeTime } from './lib.js';

const els = {
  account: document.getElementById('account'),
  status: document.getElementById('status'),
  pageInfo: document.getElementById('page-info'),
  notice: document.getElementById('notice'),
  codes: document.getElementById('codes'),
  autoFill: document.getElementById('auto-fill'),
  refresh: document.getElementById('refresh'),
  openOptions: document.getElementById('open-options'),
};

const POPUP_REFRESH_MS = 2000;
const HEALTH_REFRESH_MS = 5000;
const CODES_WINDOW_MINUTES = 30;

const state = {
  tabId: null,
  tabUrl: '',
  tabHost: '',
  pageStatus: null,
  health: null,
  healthError: null,
  codes: [],
  codesError: null,
  refreshing: false,
  lastHealthAt: 0,
  lastSignature: '',
  noticeTimer: null,
};

function hostFromUrl(url) {
  try {
    return new URL(url).hostname.replace(/^www\./i, '');
  } catch {
    return '';
  }
}

function isWebUrl(url) {
  return /^https?:\/\//i.test(url || '');
}

function showNotice(text, kind = 'info') {
  els.notice.textContent = text;
  els.notice.className = `notice ${kind}`;
  els.notice.hidden = false;
  clearTimeout(state.noticeTimer);
  state.noticeTimer = setTimeout(() => {
    els.notice.hidden = true;
  }, 3500);
}

async function getActiveTab() {
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    return tab || null;
  } catch {
    return null;
  }
}

async function loadPageStatus() {
  if (!state.tabId || !isWebUrl(state.tabUrl)) return null;
  try {
    const res = await chrome.tabs.sendMessage(state.tabId, { type: 'get-page-status' });
    return res && res.ok && res.otpFields > 0 ? res : null;
  } catch {
    return null;
  }
}

async function loadHostFromContentScript() {
  if (!state.tabId || !isWebUrl(state.tabUrl)) return '';
  try {
    const res = await chrome.tabs.sendMessage(state.tabId, { type: 'get-host' });
    if (res?.ok && res.host) return String(res.host).replace(/^www\./i, '');
  } catch {
    // ignore
  }
  return '';
}

async function refreshHealth(force = false) {
  if (!force && state.health && Date.now() - state.lastHealthAt < HEALTH_REFRESH_MS) return;
  state.lastHealthAt = Date.now();
  try {
    const res = await chrome.runtime.sendMessage({ type: 'check-health' });
    if (res?.ok && res.health) {
      state.health = res.health;
      state.healthError = null;
    } else {
      state.health = null;
      state.healthError = res?.error || 'Не удалось подключиться к локальному серверу.';
    }
  } catch (err) {
    state.health = null;
    state.healthError = String(err?.message || err || 'Не удалось подключиться к локальному серверу.');
  }
}

async function refreshCodes() {
  const host = state.pageStatus?.host || state.tabHost || '';
  try {
    const res = await chrome.runtime.sendMessage({
      type: 'get-recent-codes',
      host,
      minutes: CODES_WINDOW_MINUTES,
      limit: 20,
    });
    if (res?.ok) {
      state.codes = Array.isArray(res.codes) ? res.codes : [];
      state.codesError = null;
    } else {
      state.codes = [];
      state.codesError = res?.error || 'Не удалось получить коды.';
    }
  } catch (err) {
    state.codes = [];
    state.codesError = String(err?.message || err || 'Не удалось получить коды.');
  }
}

async function refreshAll(forceHealth = false) {
  if (state.refreshing) return;
  state.refreshing = true;
  try {
    if (state.tabId === null) {
      const tab = await getActiveTab();
      state.tabId = tab?.id ?? null;
      state.tabUrl = tab?.url || '';
      state.tabHost = isWebUrl(state.tabUrl) ? hostFromUrl(state.tabUrl) : '';
    }

    const [pageStatus, contentHost] = await Promise.all([
      loadPageStatus(),
      loadHostFromContentScript(),
    ]);
    state.pageStatus = pageStatus;
    if (!state.tabHost && contentHost) state.tabHost = contentHost;

    await Promise.all([refreshHealth(forceHealth), refreshCodes()]);
    render();
  } finally {
    state.refreshing = false;
  }
}

function renderAccountAndStatus() {
  if (state.health) {
    const account = state.health.account || 'Яндекс Почта';
    els.account.textContent = `${account} · ${state.health.connected ? 'подключено' : 'нет связи с почтой'}`;
    if (state.health.error) {
      els.status.textContent = `Почта пока не читается:\n${state.health.error}`;
      els.status.className = 'status warn';
      els.status.hidden = false;
    } else {
      els.status.hidden = true;
    }
    return;
  }

  if (state.healthError) {
    els.account.textContent = 'Сервер не запущен';
    els.status.textContent = state.healthError;
    els.status.className = 'status error';
    els.status.hidden = false;
    return;
  }

  els.account.textContent = 'Проверяем сервер…';
  els.status.hidden = true;
}

function renderPageInfo() {
  const host = state.pageStatus?.host || state.tabHost;
  if (state.pageStatus) {
    els.pageInfo.textContent = `Сайт: ${host} · поле для кода найдено`;
  } else if (!isWebUrl(state.tabUrl) && !state.tabHost) {
    els.pageInfo.textContent = 'Вставка на этой странице недоступна';
  } else {
    els.pageInfo.textContent = `Сайт: ${host || '—'} · поле для кода не найдено`;
  }
}

function makeButton(label, action, primary = false) {
  const btn = document.createElement('button');
  btn.type = 'button';
  btn.className = primary ? 'btn primary' : 'btn';
  btn.dataset.action = action;
  btn.textContent = label;
  return btn;
}

function createCodeCard(entry, canFill) {
  const card = document.createElement('article');
  card.className = 'code-card';
  card.dataset.id = entry.id;

  const row = document.createElement('div');
  row.className = 'code-row';

  const codeBtn = document.createElement('button');
  codeBtn.type = 'button';
  codeBtn.className = 'code-value';
  codeBtn.dataset.action = 'copy';
  codeBtn.title = 'Скопировать код';
  codeBtn.textContent = entry.code;
  row.appendChild(codeBtn);

  if (entry.matchScore >= 90) {
    const badge = document.createElement('span');
    badge.className = 'match-badge';
    badge.textContent = 'для этого сайта';
    row.appendChild(badge);
  } else if (entry.matchScore >= 45) {
    const badge = document.createElement('span');
    badge.className = 'match-badge';
    badge.textContent = 'похоже на этот сайт';
    row.appendChild(badge);
  }

  const time = document.createElement('span');
  time.className = 'time';
  time.textContent = formatRelativeTime(entry.receivedAtMs);
  if (entry.receivedAtMs) {
    time.title = new Date(entry.receivedAtMs).toLocaleString('ru-RU');
  }
  row.appendChild(time);
  card.appendChild(row);

  const meta = document.createElement('div');
  meta.className = 'meta';
  const sender = entry.fromName || entry.fromAddress || entry.fromDomain || '';
  meta.textContent = [sender, entry.subject].filter(Boolean).join(' — ') || 'Письмо без темы';
  card.appendChild(meta);

  const actions = document.createElement('div');
  actions.className = 'actions';
  if (canFill) {
    actions.appendChild(makeButton('Вставить', 'fill', true));
    actions.appendChild(makeButton('Копировать', 'copy', false));
  } else {
    actions.appendChild(makeButton('Копировать', 'copy', true));
  }
  card.appendChild(actions);

  return card;
}

function renderCodes() {
  const canFill = Boolean(state.pageStatus && state.pageStatus.otpFields > 0);
  els.codes.textContent = '';

  if (state.codes.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    if (state.codesError) {
      empty.textContent = 'Не удалось загрузить коды. Проверьте, что локальный сервер запущен.';
    } else {
      empty.textContent =
        'За последние 30 минут кодов не найдено.\nЗапросите код на сайте — письмо появится здесь автоматически.';
    }
    empty.style.whiteSpace = 'pre-line';
    els.codes.appendChild(empty);
    return;
  }

  for (const entry of state.codes) {
    els.codes.appendChild(createCodeCard(entry, canFill));
  }
}

function render() {
  const minuteBucket = Math.floor(Date.now() / 60_000);
  const signature = JSON.stringify({
    minuteBucket,
    codes: state.codes.map((c) => [c.id, c.code, c.matchScore, c.receivedAtMs]),
    codesError: state.codesError,
    pageStatus: state.pageStatus ? [state.pageStatus.host, state.pageStatus.otpFields] : null,
    host: state.tabHost,
    tabUrl: state.tabUrl,
    health: state.health
      ? [state.health.connected, state.health.error, state.health.account]
      : null,
    healthError: state.healthError,
  });
  if (signature === state.lastSignature) return;
  state.lastSignature = signature;

  renderAccountAndStatus();
  renderPageInfo();
  renderCodes();
}

async function copyToClipboard(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    try {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      const ok = document.execCommand('copy');
      ta.remove();
      return ok;
    } catch {
      return false;
    }
  }
}

async function handleCopy(entry) {
  const ok = await copyToClipboard(entry.code);
  if (ok) showNotice(`Код ${entry.code} скопирован в буфер обмена.`, 'success');
  else showNotice('Не удалось скопировать код. Выделите его вручную.', 'error');
}

async function handleFill(entry) {
  if (!state.tabId) {
    await handleCopy(entry);
    return;
  }

  let res = null;
  try {
    res = await chrome.tabs.sendMessage(state.tabId, {
      type: 'fill-code',
      code: entry.code,
      subject: entry.subject || '',
      fromName: entry.fromName || '',
    });
  } catch {
    res = null;
  }

  if (res?.ok) {
    if (res.changed) showNotice('Код вставлен в поле на странице.', 'success');
    else showNotice('Этот код уже стоит в поле.', 'info');
    state.pageStatus = await loadPageStatus();
    render();
    return;
  }

  if (res?.reason === 'fields_not_empty') {
    const ok = await copyToClipboard(entry.code);
    showNotice(
      ok
        ? 'Поле уже заполнено другим значением — код скопирован в буфер обмена.'
        : 'Поле уже заполнено другим значением.',
      'info',
    );
    return;
  }

  // Поле не найдено (или страница недоступна для расширения) — копируем код.
  const ok = await copyToClipboard(entry.code);
  showNotice(
    ok
      ? 'Поле для кода не найдено — код скопирован в буфер обмена.'
      : 'Поле для кода не найдено.',
    'info',
  );
}

els.codes.addEventListener('click', async (event) => {
  const btn = event.target.closest('button[data-action]');
  if (!btn) return;
  const card = btn.closest('[data-id]');
  if (!card) return;
  const entry = state.codes.find((c) => c.id === card.dataset.id);
  if (!entry) return;

  if (btn.dataset.action === 'copy') await handleCopy(entry);
  else if (btn.dataset.action === 'fill') await handleFill(entry);
});

els.refresh.addEventListener('click', () => {
  refreshAll(true);
});

els.openOptions.addEventListener('click', () => {
  chrome.runtime.openOptionsPage();
});

els.autoFill.addEventListener('change', async () => {
  await chrome.storage.local.set({ autoFill: els.autoFill.checked });
  showNotice(
    els.autoFill.checked ? 'Автоподстановка включена.' : 'Автоподстановка выключена.',
    'info',
  );
});

async function init() {
  try {
    const stored = await chrome.storage.local.get({ autoFill: true });
    els.autoFill.checked = stored.autoFill !== false;
  } catch {
    // ignore
  }

  await refreshAll(true);
  setInterval(() => {
    refreshAll(false);
  }, POPUP_REFRESH_MS);
}

init().catch((err) => {
  showNotice(String(err?.message || err || 'Ошибка запуска'), 'error');
});
