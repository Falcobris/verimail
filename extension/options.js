import { DEFAULT_CONFIG, isLocalServerUrl, normalizeServerUrl } from './lib.js';

const els = {
  serverUrl: document.getElementById('server-url'),
  apiToken: document.getElementById('api-token'),
  autoFill: document.getElementById('auto-fill'),
  watchMinutes: document.getElementById('watch-minutes'),
  save: document.getElementById('save'),
  check: document.getElementById('check'),
  reset: document.getElementById('reset'),
  result: document.getElementById('result'),
};

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max);
}

function showResult(kind, title, lines = []) {
  els.result.textContent = '';
  els.result.className = `result ${kind}`;
  els.result.hidden = false;

  const heading = document.createElement('div');
  heading.className = 'result-title';
  heading.textContent = title;
  els.result.appendChild(heading);

  if (lines.length > 0) {
    const list = document.createElement('ul');
    for (const line of lines) {
      const item = document.createElement('li');
      item.textContent = line;
      list.appendChild(item);
    }
    els.result.appendChild(list);
  }
}

function readForm() {
  const serverUrl = normalizeServerUrl(els.serverUrl.value);
  const apiToken = els.apiToken.value.trim();
  const autoFill = els.autoFill.checked;
  const rawWatch = Number.parseInt(els.watchMinutes.value, 10);
  const watchMinutes = Number.isFinite(rawWatch) ? clamp(rawWatch, 1, 60) : DEFAULT_CONFIG.watchMinutes;
  return { serverUrl, apiToken, autoFill, watchMinutes };
}

function fillForm(config) {
  els.serverUrl.value = normalizeServerUrl(config.serverUrl);
  els.apiToken.value = config.apiToken || '';
  els.autoFill.checked = config.autoFill !== false;
  els.watchMinutes.value = String(config.watchMinutes || DEFAULT_CONFIG.watchMinutes);
}

async function load() {
  const stored = await chrome.storage.local.get({
    serverUrl: DEFAULT_CONFIG.serverUrl,
    apiToken: DEFAULT_CONFIG.apiToken,
    autoFill: DEFAULT_CONFIG.autoFill,
    watchMinutes: DEFAULT_CONFIG.watchMinutes,
  });
  fillForm(stored);
}

async function save({ silent = false } = {}) {
  const config = readForm();

  if (!/^https?:\/\//i.test(config.serverUrl)) {
    showResult('error', 'Некорректный адрес сервера', [
      'Адрес должен начинаться с http:// или https://, например http://127.0.0.1:8765.',
    ]);
    return null;
  }

  await chrome.storage.local.set(config);
  els.serverUrl.value = config.serverUrl;
  els.watchMinutes.value = String(config.watchMinutes);

  if (!isLocalServerUrl(config.serverUrl)) {
    showResult('warn', 'Настройки сохранены, но адрес не локальный', [
      'Расширение имеет разрешение на доступ только к http://127.0.0.1 и http://localhost.',
      'Для другого адреса запросы к серверу будут заблокированы браузером.',
    ]);
    return config;
  }

  if (!silent) {
    showResult('success', 'Настройки сохранены', [
      'Изменения уже действуют на открытых страницах.',
    ]);
  }
  return config;
}

async function checkHealth() {
  showResult('info', 'Проверяем подключение…');
  let res;
  try {
    res = await chrome.runtime.sendMessage({ type: 'check-health' });
  } catch (err) {
    showResult('error', 'Не удалось выполнить проверку', [String(err?.message || err)]);
    return;
  }

  if (!res?.ok) {
    showResult('error', 'Локальный сервер недоступен', [
      res?.error || 'Запустите сервер командой npm start в папке server.',
    ]);
    return;
  }

  const health = res.health;
  const lines = [];
  if (health.account) lines.push(`Почта: ${health.account}`);
  lines.push(`IMAP-соединение: ${health.connected ? 'подключено' : 'нет соединения'}`);
  if (health.lastSyncAt) {
    lines.push(`Последняя синхронизация: ${new Date(health.lastSyncAt).toLocaleString('ru-RU')}`);
  }
  if (Array.isArray(health.folders) && health.folders.length > 0) {
    lines.push(`Папки: ${health.folders.join(', ')}`);
  }
  lines.push(`Кодов в памяти сервера: ${health.codes ?? 0}`);

  if (health.error) {
    showResult('warn', 'Сервер работает, но почта не читается', [health.error, ...lines]);
  } else {
    showResult('success', 'Подключение работает', lines);
  }
}

els.save.addEventListener('click', async () => {
  await save();
});

els.check.addEventListener('click', async () => {
  els.check.disabled = true;
  try {
    const config = await save({ silent: true });
    if (!config) return;
    await checkHealth();
  } finally {
    els.check.disabled = false;
  }
});

els.reset.addEventListener('click', async () => {
  fillForm(DEFAULT_CONFIG);
  await chrome.storage.local.set({
    serverUrl: DEFAULT_CONFIG.serverUrl,
    apiToken: DEFAULT_CONFIG.apiToken,
    autoFill: DEFAULT_CONFIG.autoFill,
    watchMinutes: DEFAULT_CONFIG.watchMinutes,
  });
  showResult('success', 'Настройки сброшены к значениям по умолчанию', []);
});

els.autoFill.addEventListener('change', () => {
  chrome.storage.local.set({ autoFill: els.autoFill.checked });
});

load().catch((err) => {
  showResult('error', 'Не удалось загрузить настройки', [String(err?.message || err)]);
});
