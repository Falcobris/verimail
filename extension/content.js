(() => {
  'use strict';

  const POLL_INTERVAL_MS = 2500;
  const LOOKBACK_BEFORE_OTP_MS = 90_000;
  const TOAST_DURATION_MS = 4000;
  const SCAN_INTERVAL_MS = 2000;
  const SHADOW_SCAN_INTERVAL_MS = 5000;

  const OTP_HINTS_RE = new RegExp(
    '(?<![a-z0-9])(?:code|otp|pin|passcode|verification|verify|confirm|2fa|mfa|one[\\s_-]?time|two[\\s_-]?factor)(?![a-z0-9])' +
      '|(?:код[а-яё]*|парол[а-яё]*|подтвержд[а-яё]*|одноразов[а-яё]*)',
    'i',
  );

  const EXCLUDED_TYPES = new Set([
    'hidden', 'checkbox', 'radio', 'submit', 'button', 'reset', 'file',
    'password', 'email', 'search', 'url', 'date', 'datetime-local', 'month',
    'week', 'time', 'color', 'range', 'image',
  ]);

  const state = {
    config: { autoFill: true, watchMinutes: 10 },
    host: getPageHost(),
    otpFirstSeenAt: null,
    watchSinceMs: 0,
    targets: [],
    pollTimer: null,
    pollInFlight: false,
    scanTimer: null,
    initialTimer: null,
    lastFilled: null,
    lastToastAt: 0,
    lastShadowScanAt: 0,
    lastHref: location.href,
    observer: null,
    shutDown: false,
  };

  // ---------------------------------------------------------------------------
  // Вспомогательное
  // ---------------------------------------------------------------------------

  function getPageHost() {
    try {
      if (window.top && window.top.location && window.top.location.hostname) {
        return window.top.location.hostname;
      }
    } catch {
      // Кросс-доменный iframe: доступа к window.top нет.
    }
    if (document.referrer) {
      try {
        const url = new URL(document.referrer);
        if (url.hostname) return url.hostname;
      } catch {
        // ignore
      }
    }
    return location.hostname || '';
  }

  function isExtensionInvalidated(err) {
    return /Extension context invalidated|message port closed|receiving end does not exist/i.test(
      String(err?.message || err || ''),
    );
  }

  function sendMessage(message) {
    return new Promise((resolve, reject) => {
      try {
        chrome.runtime.sendMessage(message, (response) => {
          const lastError = chrome.runtime.lastError;
          if (lastError) {
            reject(new Error(lastError.message || 'runtime error'));
            return;
          }
          resolve(response);
        });
      } catch (err) {
        reject(err);
      }
    });
  }

  function shutdown() {
    if (state.shutDown) return;
    state.shutDown = true;
    stopPolling();
    if (state.scanTimer) clearTimeout(state.scanTimer);
    if (state.initialTimer) clearInterval(state.initialTimer);
    state.scanTimer = null;
    state.initialTimer = null;
    try {
      state.observer?.disconnect();
    } catch {
      // ignore
    }
    state.observer = null;
  }

  // ---------------------------------------------------------------------------
  // Поиск полей для кода
  // ---------------------------------------------------------------------------

  function normalizeHintText(value) {
    return String(value || '')
      .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replace(/[_\-.:/]+/g, ' ');
  }

  function isExcludedInput(input) {
    if (!(input instanceof HTMLInputElement)) return true;
    if (input.disabled || input.readOnly) return true;
    const type = (input.getAttribute('type') || 'text').toLowerCase();
    if (EXCLUDED_TYPES.has(type)) return true;
    if (input.getAttribute('aria-hidden') === 'true') return true;
    return false;
  }

  function isVisible(input) {
    if (!input.isConnected) return false;
    if (typeof input.checkVisibility === 'function') {
      try {
        if (
          !input.checkVisibility({
            checkOpacity: true,
            checkVisibilityCSS: true,
          })
        ) {
          return false;
        }
      } catch {
        // ignore — проверим вручную ниже
      }
    }
    const style = window.getComputedStyle(input);
    if (style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) === 0) {
      return false;
    }
    const rect = input.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0;
  }

  function getHintText(input) {
    const className = typeof input.className === 'string' ? input.className : '';
    return normalizeHintText(
      [
        input.name,
        input.id,
        input.placeholder,
        input.getAttribute('aria-label'),
        input.getAttribute('autocomplete'),
        input.getAttribute('data-testid'),
        input.getAttribute('data-test-id'),
        input.getAttribute('data-qa'),
        className,
      ]
        .filter(Boolean)
        .join(' '),
    );
  }

  function getMaxLength(input) {
    const attr = Number.parseInt(input.getAttribute('maxlength') || '', 10);
    if (Number.isFinite(attr) && attr > 0) return attr;
    // У type="number" атрибут maxlength не работает, но сайты иногда его ставят через JS.
    return -1;
  }

  function isNumericInput(input) {
    const type = (input.getAttribute('type') || 'text').toLowerCase();
    const inputmode = (input.getAttribute('inputmode') || '').toLowerCase();
    return (
      inputmode === 'numeric' ||
      inputmode === 'tel' ||
      type === 'tel' ||
      type === 'number'
    );
  }

  function findSingleTargets(inputs) {
    const targets = [];
    for (const input of inputs) {
      if (isExcludedInput(input) || !isVisible(input)) continue;
      const maxLen = getMaxLength(input);
      if (maxLen === 1) continue; // одиночные ячейки разбираем как группу

      const autocomplete = (input.getAttribute('autocomplete') || '').toLowerCase();
      const hint = getHintText(input);
      const hasHint = OTP_HINTS_RE.test(hint);
      const numeric = isNumericInput(input);
      const lengthOk = maxLen === -1 || (maxLen >= 3 && maxLen <= 10);

      if (autocomplete.includes('one-time-code') && lengthOk) {
        targets.push({ type: 'single', inputs: [input] });
        continue;
      }

      if (hasHint && lengthOk && (numeric || maxLen >= 3)) {
        targets.push({ type: 'single', inputs: [input] });
        continue;
      }

      // inputmode="numeric" без слов «код» в атрибутах, но с подсказкой рядом.
      if (numeric && maxLen >= 4 && maxLen <= 8) {
        const scope =
          input.closest('form, [role="dialog"], dialog, fieldset') ||
          input.parentElement?.parentElement ||
          input.parentElement;
        const scopeText = normalizeHintText(
          scope ? (scope.innerText || scope.textContent || '').slice(0, 1000) : '',
        );
        if (OTP_HINTS_RE.test(scopeText)) {
          targets.push({ type: 'single', inputs: [input] });
        }
      }
    }
    return targets;
  }

  function findGroupTargets(inputs) {
    const singleChar = inputs.filter((input) => {
      if (isExcludedInput(input) || !isVisible(input)) return false;
      if (getMaxLength(input) !== 1) return false;
      const type = (input.getAttribute('type') || 'text').toLowerCase();
      return type === 'text' || type === 'tel' || type === 'number';
    });
    if (singleChar.length < 4) return [];

    const singleSet = new Set(singleChar);
    const groups = [];
    const used = new Set();

    for (const input of singleChar) {
      if (used.has(input)) continue;
      const parent = input.parentElement;
      if (!parent) continue;

      let container = null;
      let candidates = [];

      const siblings = [...parent.querySelectorAll('input')].filter((el) => singleSet.has(el));
      if (siblings.length >= 4 && siblings.length <= 8) {
        container = parent;
        candidates = siblings;
      } else if (parent.parentElement) {
        const cousins = [...parent.parentElement.querySelectorAll('input')].filter((el) =>
          singleSet.has(el),
        );
        if (cousins.length >= 4 && cousins.length <= 8) {
          container = parent.parentElement;
          candidates = cousins;
        }
      }
      if (!container || candidates.length < 4) continue;

      const containerHint = normalizeHintText(
        [
          getHintText(input),
          container.getAttribute('aria-label') || '',
          (container.textContent || '').slice(0, 200),
        ].join(' '),
      );
      let hasHint = OTP_HINTS_RE.test(containerHint);
      if (!hasHint) {
        const scope =
          container.closest('form, [role="dialog"], dialog, main') || container.parentElement;
        const scopeText = normalizeHintText(
          scope ? (scope.innerText || scope.textContent || '').slice(0, 1500) : '',
        );
        hasHint = OTP_HINTS_RE.test(scopeText);
      }

      const allNumeric = candidates.every((el) => isNumericInput(el));
      const hasAutocomplete = candidates.some((el) =>
        (el.getAttribute('autocomplete') || '').toLowerCase().includes('one-time-code'),
      );
      if (!hasHint && !allNumeric && !hasAutocomplete) continue;

      candidates.forEach((el) => used.add(el));
      groups.push({ type: 'group', inputs: candidates });
    }
    return groups;
  }

  function buildTargets(inputs) {
    // В порядке документа: группы и одиночные поля.
    return [...findGroupTargets(inputs), ...findSingleTargets(inputs)];
  }

  function scanTargets() {
    const lightInputs = [...document.querySelectorAll('input')];
    let targets = buildTargets(lightInputs);

    if (targets.length === 0) {
      const now = Date.now();
      if (now - state.lastShadowScanAt >= SHADOW_SCAN_INTERVAL_MS) {
        state.lastShadowScanAt = now;
        const shadowInputs = [];
        for (const el of document.querySelectorAll('*')) {
          if (el.shadowRoot) {
            shadowInputs.push(...el.shadowRoot.querySelectorAll('input'));
          }
        }
        if (shadowInputs.length > 0) targets = buildTargets(shadowInputs);
      }
    }

    return targets;
  }

  function refreshTargets() {
    const targets = scanTargets();
    state.targets = targets;

    if (targets.length > 0) {
      if (state.otpFirstSeenAt === null) {
        state.otpFirstSeenAt = Date.now();
        state.watchSinceMs = state.otpFirstSeenAt - LOOKBACK_BEFORE_OTP_MS;
        state.lastFilled = null;
      }
    } else if (state.otpFirstSeenAt !== null) {
      state.otpFirstSeenAt = null;
      state.watchSinceMs = 0;
      state.lastFilled = null;
      stopPolling();
    }

    return targets;
  }

  // ---------------------------------------------------------------------------
  // Вставка кода
  // ---------------------------------------------------------------------------

  function setNativeValue(input, value) {
    const descriptor = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
    if (descriptor && descriptor.set) descriptor.set.call(input, value);
    else input.value = value;

    try {
      input.dispatchEvent(
        new InputEvent('input', {
          bubbles: true,
          cancelable: false,
          inputType: 'insertText',
          data: value,
        }),
      );
    } catch {
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
    input.dispatchEvent(new Event('change', { bubbles: true }));
    try {
      input.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: value.slice(-1) }));
    } catch {
      // ignore
    }
  }

  function canAcceptValue(input, code) {
    const maxLen = getMaxLength(input);
    if (maxLen > 0 && code.length > maxLen) return false;

    const type = (input.getAttribute('type') || 'text').toLowerCase();
    const inputmode = (input.getAttribute('inputmode') || '').toLowerCase();
    if ((type === 'number' || inputmode === 'numeric') && /[^0-9]/.test(code)) return false;

    const pattern = input.getAttribute('pattern');
    if (pattern) {
      try {
        if (!new RegExp(`^(?:${pattern})$`).test(code)) return false;
      } catch {
        // некорректный pattern на сайте — игнорируем
      }
    }
    return true;
  }

  function targetAlreadyHasCode(target, code) {
    if (target.type === 'group') {
      return (
        target.inputs.length === code.length &&
        target.inputs.every((input, index) => input.value === code[index])
      );
    }
    return target.inputs[0].value === code;
  }

  function isFieldReusable(input, previousValues) {
    if (input.value === '') return true;
    return Boolean(previousValues && previousValues.get(input) === input.value);
  }

  function fillCode(code, { force = false } = {}) {
    const targets = refreshTargets();
    if (targets.length === 0) {
      return { ok: false, reason: 'no_fields', changed: false };
    }

    const previousValues = state.lastFilled?.inputValues || new Map();

    // Активное поле — в приоритете.
    const ordered = [...targets].sort((a, b) => {
      const aActive = a.inputs.includes(document.activeElement) ? 0 : 1;
      const bActive = b.inputs.includes(document.activeElement) ? 0 : 1;
      return aActive - bActive;
    });

    for (const target of ordered) {
      const reusable = target.inputs.every(
        (input) => force || isFieldReusable(input, previousValues),
      );
      if (!reusable) continue;

      if (targetAlreadyHasCode(target, code)) {
        // Код уже стоит в поле — не дёргаем события повторно.
        if (force) {
          const inputValues = new Map(target.inputs.map((el) => [el, el.value]));
          state.lastFilled = { code, receivedAtMs: state.lastFilled?.receivedAtMs ?? null, inputValues };
        }
        return { ok: true, changed: false, reason: 'already_filled' };
      }

      if (target.type === 'group') {
        if (!/^\d+$/.test(code) || code.length !== target.inputs.length) continue;
        const inputValues = new Map();
        target.inputs.forEach((input, index) => {
          const char = code[index];
          setNativeValue(input, char);
          inputValues.set(input, char);
        });
        if (force) target.inputs[target.inputs.length - 1].focus({ preventScroll: true });
        state.lastFilled = { code, receivedAtMs: state.lastFilled?.receivedAtMs ?? null, inputValues };
        return { ok: true, changed: true, reason: 'filled' };
      }

      const input = target.inputs[0];
      if (!canAcceptValue(input, code)) continue;
      setNativeValue(input, code);
      if (force) {
        try {
          input.focus({ preventScroll: true });
        } catch {
          input.focus();
        }
      }
      state.lastFilled = {
        code,
        receivedAtMs: state.lastFilled?.receivedAtMs ?? null,
        inputValues: new Map([[input, code]]),
      };
      return { ok: true, changed: true, reason: 'filled' };
    }

    return { ok: false, reason: 'fields_not_empty', changed: false };
  }

  // ---------------------------------------------------------------------------
  // Всплывающее уведомление (Shadow DOM, чтобы не конфликтовать со стилями сайта)
  // ---------------------------------------------------------------------------

  let toastHost = null;

  function ensureToast() {
    if (toastHost && toastHost.isConnected) return toastHost.shadowRoot;
    toastHost = document.createElement('div');
    toastHost.setAttribute('data-verimail', 'toast');
    toastHost.style.cssText =
      'all: initial; position: fixed; right: 16px; bottom: 16px; z-index: 2147483647; pointer-events: none;';
    const root = toastHost.attachShadow({ mode: 'open' });
    root.innerHTML = `
      <style>
        :host { all: initial; }
        .toast {
          box-sizing: border-box;
          max-width: 340px;
          padding: 12px 14px;
          border-radius: 12px;
          background: #16181d;
          color: #f5f7fa;
          box-shadow: 0 10px 30px rgba(0, 0, 0, 0.35);
          font: 13px/1.4 -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif;
          opacity: 0;
          transform: translateY(10px);
          transition: opacity .2s ease, transform .2s ease;
        }
        .toast.show { opacity: 1; transform: translateY(0); }
        .title { font-weight: 600; margin-bottom: 2px; }
        .detail { color: #b9c0cb; overflow-wrap: anywhere; }
        .badge {
          display: inline-block;
          margin-right: 6px;
          padding: 1px 6px;
          border-radius: 6px;
          background: #2b6cb0;
          color: #fff;
          font-weight: 600;
          letter-spacing: .04em;
        }
      </style>
      <div class="toast" role="status" aria-live="polite">
        <div class="title"></div>
        <div class="detail"></div>
      </div>
    `;
    (document.body || document.documentElement).appendChild(toastHost);
    return root;
  }

  function showToast({ code, subject, fromName, fromAddress, manual = false }) {
    const now = Date.now();
    if (now - state.lastToastAt < 400) return;
    state.lastToastAt = now;

    let root;
    try {
      root = ensureToast();
    } catch {
      return;
    }
    const toast = root.querySelector('.toast');
    const title = root.querySelector('.title');
    const detail = root.querySelector('.detail');
    if (!toast || !title || !detail) return;

    title.textContent = manual ? 'Код вставлен из почты' : 'Код из почты вставлен';
    detail.textContent = '';
    const badge = document.createElement('span');
    badge.className = 'badge';
    badge.textContent = code;
    detail.appendChild(badge);
    const source = fromName || fromAddress || '';
    const note = subject || source;
    if (note) {
      const span = document.createElement('span');
      span.textContent = note.slice(0, 80);
      detail.appendChild(span);
    }

    toast.classList.add('show');
    clearTimeout(showToast._timer);
    showToast._timer = setTimeout(() => {
      try {
        toast.classList.remove('show');
      } catch {
        // ignore
      }
    }, TOAST_DURATION_MS);
  }

  // ---------------------------------------------------------------------------
  // Опрос сервера и автоподстановка
  // ---------------------------------------------------------------------------

  function stopPolling() {
    if (state.pollTimer) {
      clearInterval(state.pollTimer);
      state.pollTimer = null;
    }
  }

  function isWatchExpired() {
    return (
      state.otpFirstSeenAt !== null &&
      Date.now() - state.otpFirstSeenAt > state.config.watchMinutes * 60_000
    );
  }

  function startPolling() {
    if (state.shutDown || !state.config.autoFill || state.pollTimer) return;
    if (state.otpFirstSeenAt === null) return;
    if (isWatchExpired()) {
      stopPolling();
      return;
    }

    // Сразу проверяем свежие коды, затем периодически.
    pollOnce();
    state.pollTimer = setInterval(() => {
      if (state.shutDown || state.otpFirstSeenAt === null || isWatchExpired()) {
        stopPolling();
        return;
      }
      if (document.visibilityState === 'visible') pollOnce();
    }, POLL_INTERVAL_MS);
  }

  async function pollOnce() {
    if (state.pollInFlight || state.shutDown || !state.config.autoFill) return;
    state.pollInFlight = true;
    try {
      const targets = refreshTargets();
      if (targets.length === 0) return;

      const response = await sendMessage({
        type: 'get-code',
        host: state.host,
        sinceMs: state.watchSinceMs,
      });
      if (!response || !response.ok || !response.autoFill) return;

      const codes = Array.isArray(response.codes) ? response.codes : [];
      if (codes.length === 0) return;
      const best = codes[0];
      if (!best || !best.code || best.confidence === 'low') return;

      const result = fillCode(best.code, { force: false });
      if (result.ok && result.changed) {
        state.lastFilled.receivedAtMs = best.receivedAtMs ?? null;
        showToast(best);
      }
    } catch (err) {
      if (isExtensionInvalidated(err)) shutdown();
    } finally {
      state.pollInFlight = false;
    }
  }

  // ---------------------------------------------------------------------------
  // Наблюдение за страницей
  // ---------------------------------------------------------------------------

  function scheduleScan(delay = 150) {
    if (state.shutDown || state.scanTimer) return;
    state.scanTimer = setTimeout(() => {
      state.scanTimer = null;
      try {
        const targets = refreshTargets();
        if (targets.length > 0 && state.config.autoFill) startPolling();
      } catch (err) {
        if (isExtensionInvalidated(err)) shutdown();
      }
    }, delay);
  }

  function handleNavigation() {
    if (location.href === state.lastHref) return;
    state.lastHref = location.href;
    state.host = getPageHost();
    state.otpFirstSeenAt = null;
    state.watchSinceMs = 0;
    state.targets = [];
    state.lastFilled = null;
    stopPolling();
    scheduleScan(50);
  }

  function startObserver() {
    if (state.shutDown || typeof MutationObserver !== 'function') return;
    state.observer = new MutationObserver(() => scheduleScan(150));
    state.observer.observe(document.documentElement, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: [
        'type',
        'maxlength',
        'inputmode',
        'autocomplete',
        'hidden',
        'aria-hidden',
        'disabled',
        'readonly',
      ],
    });
  }

  async function init() {
    try {
      const stored = await chrome.storage.local.get({ autoFill: true, watchMinutes: 10 });
      state.config.autoFill = stored.autoFill !== false;
      const watchMinutes = Number(stored.watchMinutes);
      state.config.watchMinutes =
        Number.isFinite(watchMinutes) && watchMinutes > 0 ? watchMinutes : 10;
    } catch {
      // storage недоступен — работаем с настройками по умолчанию
    }

    if (state.shutDown) return;

    startObserver();
    scheduleScan(0);

    // Периодическая проверка: ловит поля, появившиеся без мутаций (shadow DOM,
    // изменение атрибутов через JS) и смену шага в SPA.
    state.initialTimer = setInterval(() => {
      if (state.shutDown) return;
      handleNavigation();
      if (document.visibilityState !== 'visible') return;
      try {
        const targets = refreshTargets();
        if (targets.length > 0 && state.config.autoFill) startPolling();
      } catch (err) {
        if (isExtensionInvalidated(err)) shutdown();
      }
    }, SCAN_INTERVAL_MS);

    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible' && state.config.autoFill) {
        scheduleScan(0);
        if (state.otpFirstSeenAt !== null) pollOnce();
      }
    });

    document.addEventListener('focusin', (event) => {
      if (!(event.target instanceof HTMLInputElement)) return;
      if (isWatchExpired()) {
        // Пользователь вернулся к полю спустя долгое время — начинаем новое окно наблюдения.
        state.otpFirstSeenAt = Date.now();
        state.watchSinceMs = state.otpFirstSeenAt - LOOKBACK_BEFORE_OTP_MS;
        state.lastFilled = null;
      }
      scheduleScan(100);
    });
  }

  chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
    if (!message || typeof message.type !== 'string') return undefined;

    if (message.type === 'get-host') {
      sendResponse({ ok: true, host: state.host });
      return undefined;
    }

    if (message.type === 'fill-code') {
      const code = String(message.code || '').trim();
      if (!code) {
        sendResponse({ ok: false, reason: 'empty_code', changed: false });
        return undefined;
      }
      try {
        const result = fillCode(code, { force: true });
        if (result.reason === 'no_fields') {
          // Не отвечаем: возможно, поле для кода находится в другом фрейме.
          return undefined;
        }
        if (result.ok && result.changed) {
          state.lastFilled.receivedAtMs = state.lastFilled?.receivedAtMs ?? null;
          showToast({
            code,
            manual: true,
            subject: message.subject || '',
            fromName: message.fromName || '',
          });
        }
        sendResponse(result);
      } catch (err) {
        sendResponse({ ok: false, reason: 'error', error: String(err?.message || err) });
      }
      return undefined;
    }

    if (message.type === 'get-page-status') {
      try {
        const targets = refreshTargets();
        if (targets.length === 0) {
          // Пусть отвечает фрейм, в котором реально есть поле для кода.
          return undefined;
        }
        const otpFields = targets.reduce((sum, t) => sum + t.inputs.length, 0);
        sendResponse({
          ok: true,
          host: state.host,
          otpFields,
          autoFill: state.config.autoFill,
          lastFilledCode: state.lastFilled?.code || null,
        });
      } catch (err) {
        sendResponse({ ok: false, error: String(err?.message || err) });
      }
      return undefined;
    }

    return undefined;
  });

  chrome.storage.onChanged.addListener((changes, areaName) => {
    if (areaName !== 'local') return;
    if (changes.autoFill) {
      state.config.autoFill = changes.autoFill.newValue !== false;
      if (!state.config.autoFill) stopPolling();
      else scheduleScan(0);
    }
    if (changes.watchMinutes) {
      const watchMinutes = Number(changes.watchMinutes.newValue);
      if (Number.isFinite(watchMinutes) && watchMinutes > 0) {
        state.config.watchMinutes = watchMinutes;
      }
    }
  });

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init, { once: true });
  } else {
    init();
  }
})();
