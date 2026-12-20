/**
 * Сквозной тест расширения в настоящем Chrome (headless).
 *
 * Поднимает:
 *  - локальный API-сервер-заглушку (тот же контракт /health и /codes),
 *  - тестовый сайт с полями для кода,
 *  - Chrome с загруженным расширением.
 *
 * Запуск: npm run test:e2e (нужен Chromium от Playwright: npm run e2e:install).
 */
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { once } from 'node:events';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXT_DIR = path.resolve(__dirname, '..');

const PAGES = {
  '/single': `<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><title>Вход</title></head>
<body>
  <h1>Введите код из письма</h1>
  <form>
    <label for="code">Код подтверждения</label>
    <input id="code" name="code" type="text" inputmode="numeric" maxlength="6"
           autocomplete="one-time-code" aria-label="Код подтверждения">
  </form>
  <script>
    window.__events = [];
    const el = document.getElementById('code');
    for (const t of ['input', 'change']) {
      el.addEventListener(t, () => window.__events.push([t, el.value]));
    }
  </script>
</body></html>`,
  '/group': `<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><title>Подтверждение</title></head>
<body>
  <form>
    <p>Введите код подтверждения из письма</p>
    <div id="otp-group">
      ${Array.from({ length: 6 }, (_, i) => `<input maxlength="1" inputmode="numeric" aria-label="Цифра ${i + 1}">`).join('\n      ')}
    </div>
  </form>
  <script>
    window.__groupEvents = 0;
    document.querySelectorAll('#otp-group input').forEach((el) => {
      el.addEventListener('input', () => { window.__groupEvents += 1; });
    });
  </script>
</body></html>`,
  '/manual': `<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><title>Ручная вставка</title></head>
<body>
  <h1>Введите код из письма</h1>
  <input id="code" name="code" inputmode="numeric" maxlength="6" autocomplete="one-time-code">
</body></html>`,
  '/plain': `<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><title>Без полей</title></head>
<body><h1>Здесь нет полей для кода</h1></body></html>`,
  '/iframe': `<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><title>Форма в iframe</title></head>
<body>
  <h1>Подтверждение в iframe</h1>
  <iframe id="otp-frame" src="/group" style="width: 520px; height: 240px; border: 0"></iframe>
</body></html>`,
};

function startSiteServer() {
  const server = http.createServer((req, res) => {
    const pathname = new URL(req.url || '/', 'http://localhost').pathname;
    const html = PAGES[pathname];
    if (!html) {
      res.statusCode = 404;
      res.end('not found');
      return;
    }
    res.setHeader('Content-Type', 'text/html; charset=utf-8');
    res.setHeader('Cache-Control', 'no-store');
    res.end(html);
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({ server, port });
    });
  });
}

/**
 * Мини-заглушка локального API с тем же контрактом, что у Java-сервера.
 */
async function startMockApi() {
  const codes = [];
  const ids = new Set();
  const health = {
    connected: true,
    account: 'test@example.com',
    lastSyncAt: new Date().toISOString(),
    error: null,
    folders: ['INBOX', 'Spam'],
  };

  const server = http.createServer((req, res) => {
    const url = new URL(req.url || '/', 'http://localhost');
    const origin = req.headers.origin;
    const allowed =
      origin &&
      /^(?:chrome-extension|moz-extension|safari-web-extension):\/\/[A-Za-z0-9._-]+$/.test(origin);

    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (allowed) {
      res.setHeader('Access-Control-Allow-Origin', origin);
      res.setHeader('Vary', 'Origin');
      res.setHeader('Access-Control-Allow-Methods', 'GET, OPTIONS');
      res.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-Api-Token');
      res.setHeader('Access-Control-Max-Age', '600');
      if (req.headers['access-control-request-private-network'] === 'true') {
        res.setHeader('Access-Control-Allow-Private-Network', 'true');
      }
    }

    const sendJson = (status, body) => {
      res.statusCode = status;
      res.setHeader('Content-Type', 'application/json; charset=utf-8');
      res.end(JSON.stringify(body));
    };

    if (req.method === 'OPTIONS') {
      if (origin && !allowed) return sendJson(403, { error: 'origin_not_allowed' });
      res.statusCode = 204;
      return res.end();
    }
    if (req.method !== 'GET') return sendJson(405, { error: 'method_not_allowed' });

    if (url.pathname === '/health') {
      return sendJson(200, {
        ok: true,
        serverTime: new Date().toISOString(),
        codes: codes.length,
        ...health,
      });
    }
    if (url.pathname === '/codes') {
      const sinceRaw = url.searchParams.get('since');
      const sinceMs = sinceRaw ? Date.parse(sinceRaw) : Number.NEGATIVE_INFINITY;
      const limitRaw = Number.parseInt(url.searchParams.get('limit') || '20', 10) || 20;
      const limit = Math.min(Math.max(limitRaw, 1), 100);
      const list = codes
        .filter((entry) => entry.receivedAtMs >= sinceMs)
        .sort((a, b) => b.receivedAtMs - a.receivedAtMs)
        .slice(0, limit);
      return sendJson(200, { serverTime: new Date().toISOString(), codes: list });
    }
    return sendJson(404, { error: 'not_found' });
  });

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');

  return {
    server,
    baseUrl: `http://127.0.0.1:${server.address().port}`,
    add(entry) {
      if (!entry || !entry.id || !entry.code || ids.has(entry.id)) return null;
      ids.add(entry.id);
      const receivedAtMs = Number.isFinite(entry.receivedAtMs)
        ? entry.receivedAtMs
        : Date.now();
      const record = {
        confidence: 'medium',
        subject: '',
        fromName: '',
        fromAddress: '',
        fromDomain: '',
        domains: [],
        folder: '',
        uid: null,
        ...entry,
        receivedAtMs,
        receivedAt: new Date(receivedAtMs).toISOString(),
      };
      codes.push(record);
      return record;
    },
  };
}

async function useLocalBrowserIfPresent() {
  if (process.env.PLAYWRIGHT_BROWSERS_PATH) return;
  const localBrowsers = path.resolve(__dirname, '..', '..', '.browsers');
  try {
    await fs.access(localBrowsers);
    process.env.PLAYWRIGHT_BROWSERS_PATH = localBrowsers;
  } catch {
    // используем браузеры Playwright по умолчанию
  }
}

async function waitFor(fn, { timeout = 9000, interval = 120, label = 'условие' } = {}) {
  const started = Date.now();
  let lastError = null;
  while (Date.now() - started < timeout) {
    try {
      const result = await fn();
      if (result) return result;
      lastError = null;
    } catch (err) {
      lastError = err;
    }
    await new Promise((resolve) => setTimeout(resolve, interval));
  }
  throw new Error(
    `Не дождались: ${label}${lastError ? ` (${lastError.message})` : ''}`,
  );
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function main() {
  await useLocalBrowserIfPresent();

  const mockApi = await startMockApi();
  const apiBase = mockApi.baseUrl;

  const { server: siteServer, port: sitePort } = await startSiteServer();
  const siteBase = `http://localhost:${sitePort}`;

  const userDataDir = await fs.mkdtemp(path.join(os.tmpdir(), 'verimail-e2e-'));
  let context = null;

  const addCode = (id, code, overrides = {}) => {
    const added = mockApi.add({
      id,
      code,
      confidence: 'high',
      subject: `Код подтверждения ${code}`,
      fromName: 'Test Site',
      fromAddress: 'noreply@localhost',
      fromDomain: 'localhost',
      domains: ['localhost'],
      receivedAtMs: Date.now(),
      ...overrides,
    });
    assert.ok(added, `код ${id} должен добавиться`);
    return added;
  };

  try {
    try {
      context = await chromium.launchPersistentContext(userDataDir, {
        // channel: 'chromium' — полноценный Chromium с поддержкой расширений
        // в headless-режиме (в отличие от фирменного Chrome 137+).
        channel: 'chromium',
        headless: true,
        args: [
          `--disable-extensions-except=${EXT_DIR}`,
          `--load-extension=${EXT_DIR}`,
          '--no-first-run',
          '--no-default-browser-check',
          '--disable-dev-shm-usage',
        ],
      });
    } catch (err) {
      throw new Error(
        `Не удалось запустить Chromium для теста. Установите его командой ` +
          `"npm run e2e:install". Исходная ошибка: ${err?.message || err}`,
      );
    }

    let [serviceWorker] = context.serviceWorkers();
    if (!serviceWorker) {
      serviceWorker = await context.waitForEvent('serviceworker', { timeout: 15000 });
    }
    const extensionId = new URL(serviceWorker.url()).host;
    console.log(`Расширение загружено: ${extensionId}`);

    await serviceWorker.evaluate(
      async ({ serverUrl }) => {
        await chrome.storage.local.set({
          serverUrl,
          apiToken: '',
          autoFill: true,
          watchMinutes: 10,
        });
      },
      { serverUrl: apiBase },
    );

    // -----------------------------------------------------------------------
    // 1. Устаревший код не вставляется; свежий код приходит позже — вставляется.
    // -----------------------------------------------------------------------
    addCode('old:1', '111111', {
      subject: 'Старый код',
      receivedAtMs: Date.now() - 10 * 60_000,
    });

    const singlePage = await context.newPage();
    await singlePage.goto(`${siteBase}/single`);
    await sleep(3200);
    assert.equal(
      await singlePage.inputValue('#code'),
      '',
      'устаревший код не должен вставляться',
    );

    // Более свежий чужой код и чуть менее свежий код этого сайта.
    addCode('other:1', '555555', {
      subject: 'Код другого сервиса',
      fromName: 'Other Service',
      fromAddress: 'noreply@other.example',
      fromDomain: 'other.example',
      domains: ['other.example'],
      receivedAtMs: Date.now(),
    });
    addCode('site:1', '222222', {
      receivedAtMs: Date.now() - 500,
    });

    await singlePage.waitForFunction(
      () => document.getElementById('code').value === '222222',
      null,
      { timeout: 9000 },
    );
    console.log('✔ свежий код выбран по совпадению сайта и вставлен');

    const events = await singlePage.evaluate(() => window.__events);
    assert.ok(
      events.some(([type, value]) => type === 'input' && value === '222222'),
      'должно отправляться событие input',
    );
    assert.ok(
      events.some(([type, value]) => type === 'change' && value === '222222'),
      'должно отправляться событие change',
    );

    const toastText = await singlePage.evaluate(() => {
      const host = document.querySelector('[data-verimail="toast"]');
      return host?.shadowRoot?.textContent || '';
    });
    assert.match(toastText, /Код из почты вставлен/, 'должен появиться тост');
    assert.match(toastText, /222222/);
    console.log('✔ событие input/change и уведомление на странице работают');

    // Более новый код этого же сайта заменяет ранее вставленный.
    addCode('site:2', '333333', { receivedAtMs: Date.now() });
    await singlePage.waitForFunction(
      () => document.getElementById('code').value === '333333',
      null,
      { timeout: 9000 },
    );
    console.log('✔ новый код заменяет ранее вставленный');

    // Код, введённый пользователем вручную, не перезаписывается.
    await singlePage.fill('#code', '999999');
    addCode('site:3', '444444', { receivedAtMs: Date.now() });
    await sleep(3200);
    assert.equal(
      await singlePage.inputValue('#code'),
      '999999',
      'введённое пользователем значение не должно перезаписываться',
    );
    console.log('✔ ручной ввод не перезаписывается');

    // -----------------------------------------------------------------------
    // 2. Группа однозначных полей.
    // -----------------------------------------------------------------------
    addCode('group:1', '777888', { receivedAtMs: Date.now() });
    const groupPage = await context.newPage();
    await groupPage.goto(`${siteBase}/group`);
    await waitFor(
      async () => {
        const values = await groupPage.$$eval('#otp-group input', (els) =>
          els.map((el) => el.value).join(''),
        );
        return values === '777888';
      },
      { label: 'заполнение группы полей кодом 777888' },
    );
    const groupEvents = await groupPage.evaluate(() => window.__groupEvents);
    assert.ok(groupEvents >= 6, 'для каждой ячейки должно быть событие input');
    console.log('✔ группа однозначных полей заполнена');

    // -----------------------------------------------------------------------
    // 3. Поле для кода внутри iframe.
    // -----------------------------------------------------------------------
    addCode('frame:1', '888999', { receivedAtMs: Date.now() });
    const iframePage = await context.newPage();
    await iframePage.goto(`${siteBase}/iframe`);
    const frame = iframePage.frameLocator('#otp-frame');
    await waitFor(
      async () => {
        const values = await frame.locator('input').evaluateAll((els) =>
          els.map((el) => el.value).join(''),
        );
        return values === '888999';
      },
      { label: 'заполнение поля в iframe кодом 888999' },
    );
    console.log('✔ поле в iframe заполнено');

    // -----------------------------------------------------------------------
    // 4. Попап: список кодов, статус подключения, копирование.
    // -----------------------------------------------------------------------
    const popupPage = await context.newPage();
    await popupPage.goto(`chrome-extension://${extensionId}/popup.html`);
    await popupPage.waitForSelector('.code-card', { timeout: 9000 });

    const accountText = await popupPage.textContent('#account');
    assert.match(accountText, /test@example\.com/);
    assert.match(accountText, /подключено/);

    const cardCodes = await popupPage.$$eval('.code-value', (els) =>
      els.map((el) => el.textContent.trim()),
    );
    assert.ok(cardCodes.includes('888999'), 'в попапе должен быть свежий код 888999');
    assert.ok(cardCodes.includes('222222'), 'в попапе должны быть коды за 30 минут');

    await popupPage.locator('.code-card').first().locator('.btn[data-action="copy"]').click();
    await popupPage.waitForSelector('#notice:not([hidden])', { timeout: 3000 });
    const noticeText = await popupPage.textContent('#notice');
    assert.match(noticeText, /скопирован/i);
    console.log('✔ попап показывает коды, статус и копирует код');

    // Имитируем реальный сценарий: попап открыт поверх вкладки сайта.
    // Выключаем автоподстановку, очищаем поля и делаем вкладку /group активной,
    // затем перезагружаем страницу попапа (она остаётся фоновой вкладкой).
    await serviceWorker.evaluate(async () => {
      await chrome.storage.local.set({ autoFill: false });
    });
    await sleep(600);
    await groupPage.$$eval('#otp-group input', (els) => {
      els.forEach((el) => {
        el.value = '';
      });
    });
    await serviceWorker.evaluate(async () => {
      const tabs = await chrome.tabs.query({});
      const tab = tabs.find((t) => typeof t.url === 'string' && t.url.includes('/group'));
      if (!tab) throw new Error('вкладка /group не найдена');
      await chrome.tabs.update(tab.id, { active: true });
    });
    await popupPage.reload();
    await popupPage.waitForSelector('.code-card', { timeout: 9000 });
    await waitFor(
      async () => (await popupPage.textContent('#page-info'))?.includes('поле для кода найдено'),
      { label: 'попап видит поле для кода на активной вкладке' },
    );

    const badgeCount = await popupPage.locator('.match-badge').count();
    assert.ok(badgeCount >= 1, 'коды этого сайта должны быть помечены');
    const fillButtons = await popupPage.locator('button[data-action="fill"]').count();
    assert.ok(fillButtons >= 1, 'для активной вкладки с полем должна быть кнопка «Вставить»');

    const targetCard = popupPage
      .locator('.code-card')
      .filter({ has: popupPage.locator('.code-value', { hasText: '888999' }) })
      .first();
    await targetCard.locator('button[data-action="fill"]').click();
    await popupPage.waitForSelector('#notice:not([hidden])', { timeout: 3000 });
    assert.match(await popupPage.textContent('#notice'), /Код вставлен в поле/i);
    await waitFor(
      async () => {
        const values = await groupPage.$$eval('#otp-group input', (els) =>
          els.map((el) => el.value).join(''),
        );
        return values === '888999';
      },
      { label: 'вставка кода кнопкой из попапа' },
    );
    console.log('✔ кнопка «Вставить» в попапе заполняет поле на активной вкладке');

    // Тот же сценарий, но поле для кода находится только внутри iframe.
    addCode('frame:2', '999000', { receivedAtMs: Date.now() });
    const iframeFrame = iframePage.frameLocator('#otp-frame');
    await iframeFrame.locator('input').evaluateAll((els) => {
      els.forEach((el) => {
        el.value = '';
      });
    });
    await serviceWorker.evaluate(async () => {
      const tabs = await chrome.tabs.query({});
      const tab = tabs.find((t) => typeof t.url === 'string' && t.url.includes('/iframe'));
      if (!tab) throw new Error('вкладка /iframe не найдена');
      await chrome.tabs.update(tab.id, { active: true });
    });
    await popupPage.reload();
    await waitFor(
      async () => (await popupPage.textContent('#page-info'))?.includes('поле для кода найдено'),
      { label: 'попап видит поле для кода внутри iframe' },
    );
    const iframeCard = popupPage
      .locator('.code-card')
      .filter({ has: popupPage.locator('.code-value', { hasText: '999000' }) })
      .first();
    await iframeCard.locator('button[data-action="fill"]').click();
    await waitFor(
      async () => {
        const values = await iframeFrame.locator('input').evaluateAll((els) =>
          els.map((el) => el.value).join(''),
        );
        return values === '999000';
      },
      { label: 'вставка кода из попапа в поле внутри iframe' },
    );
    console.log('✔ попап заполняет поле для кода внутри iframe');

    // -----------------------------------------------------------------------
    // 5. Страница настроек: сохранённый адрес и проверка подключения.
    // -----------------------------------------------------------------------
    const optionsPage = await context.newPage();
    await optionsPage.goto(`chrome-extension://${extensionId}/options.html`);
    await waitFor(
      async () => (await optionsPage.inputValue('#server-url')) === apiBase,
      { label: 'загрузка адреса сервера в настройках' },
    );
    await optionsPage.click('#check');
    await optionsPage.waitForSelector('#result:not([hidden]) .result-title', {
      timeout: 6000,
    });
    const optionsResult = await optionsPage.textContent('#result');
    assert.match(optionsResult, /Подключение работает/);
    assert.match(optionsResult, /test@example\.com/);
    assert.match(optionsResult, /INBOX, Spam/);
    console.log('✔ страница настроек проверяет подключение');

    // -----------------------------------------------------------------------
    // 6. Автоподстановка выключена: поле остаётся пустым,
    //    ручная вставка через сообщение расширения работает.
    // -----------------------------------------------------------------------
    await serviceWorker.evaluate(async () => {
      await chrome.storage.local.set({ autoFill: false });
    });
    addCode('manual:1', '654321', { receivedAtMs: Date.now() });
    const manualPage = await context.newPage();
    await manualPage.goto(`${siteBase}/manual`);
    await sleep(3200);
    assert.equal(
      await manualPage.inputValue('#code'),
      '',
      'при выключенной автоподстановке поле должно оставаться пустым',
    );

    const manualResponse = await serviceWorker.evaluate(async () => {
      const tabs = await chrome.tabs.query({});
      const tab = tabs.find((t) => typeof t.url === 'string' && t.url.includes('/manual'));
      if (!tab) throw new Error('вкладка /manual не найдена');
      return chrome.tabs.sendMessage(tab.id, {
        type: 'fill-code',
        code: '654321',
        subject: 'Ручная вставка',
        fromName: 'Test Site',
      });
    });
    assert.equal(manualResponse?.ok, true);
    assert.equal(manualResponse?.changed, true);
    assert.equal(await manualPage.inputValue('#code'), '654321');
    console.log('✔ ручная вставка по сообщению расширения работает');

    // -----------------------------------------------------------------------
    // 7. Сервер недоступен: попап показывает понятную ошибку.
    // -----------------------------------------------------------------------
    await new Promise((resolve) => mockApi.server.close(resolve));
    await popupPage.reload();
    await waitFor(
      async () => (await popupPage.textContent('#account'))?.includes('Сервер не запущен'),
      { label: 'сообщение о недоступном сервере в попапе' },
    );
    const errorStatus = await popupPage.textContent('#status');
    assert.match(errorStatus, /Не удалось подключиться/);
    console.log('✔ попап сообщает о недоступном сервере');

    console.log('\nВсе сквозные проверки пройдены.');
  } finally {
    if (context) {
      await context.close().catch(() => {});
    }
    siteServer.close();
    if (mockApi.server.listening) {
      await new Promise((resolve) => mockApi.server.close(resolve));
    }
    await fs.rm(userDataDir, { recursive: true, force: true }).catch(() => {});
  }
}

main().catch((err) => {
  console.error('\nСквозной тест провален:');
  console.error(err);
  process.exitCode = 1;
});
