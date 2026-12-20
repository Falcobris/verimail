import {
  DEFAULT_CONFIG,
  filterCodesSince,
  normalizeServerUrl,
  rankCodes,
} from './lib.js';

const CODE_WINDOW_MINUTES = 15;
const CACHE_TTL_MS = 1000;

let codesCache = { key: '', at: 0, codes: [] };

class ApiError extends Error {}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max);
}

async function getConfig() {
  const stored = await chrome.storage.local.get({
    serverUrl: DEFAULT_CONFIG.serverUrl,
    apiToken: DEFAULT_CONFIG.apiToken,
    autoFill: DEFAULT_CONFIG.autoFill,
    watchMinutes: DEFAULT_CONFIG.watchMinutes,
  });
  const watchMinutes = Number(stored.watchMinutes);
  return {
    serverUrl: normalizeServerUrl(stored.serverUrl),
    apiToken: String(stored.apiToken || ''),
    autoFill: stored.autoFill !== false,
    watchMinutes:
      Number.isFinite(watchMinutes) && watchMinutes > 0
        ? watchMinutes
        : DEFAULT_CONFIG.watchMinutes,
  };
}

async function requestJson(config, path, timeoutMs = 6000) {
  const url = `${config.serverUrl}${path}`;
  const headers = { Accept: 'application/json' };
  if (config.apiToken) headers['X-Api-Token'] = config.apiToken;

  let response;
  try {
    response = await fetch(url, {
      headers,
      cache: 'no-store',
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch (err) {
    if (err?.name === 'TimeoutError' || err?.name === 'AbortError') {
      throw new ApiError(`Сервер не ответил за ${Math.round(timeoutMs / 1000)} с (${url}).`);
    }
    throw new ApiError(
      `Не удалось подключиться к ${url}. Проверьте, что локальный сервер запущен (npm start в папке server).`,
    );
  }

  let data = null;
  try {
    data = await response.json();
  } catch {
    data = null;
  }

  if (response.status === 401) {
    throw new ApiError(
      'Сервер отклонил запрос: неверный API-токен. Проверьте поле «API-токен» в настройках расширения и verimail.api-token в local_config/application.yml.',
    );
  }
  if (!response.ok) {
    const detail = data?.error ? `: ${data.error}` : '';
    throw new ApiError(`Ошибка сервера (${response.status})${detail}.`);
  }
  if (!data || typeof data !== 'object') {
    throw new ApiError('Сервер вернул некорректный ответ.');
  }
  return data;
}

async function fetchCodes(config, { sinceMs, limit = 20 }) {
  const now = Date.now();
  const querySince = Math.min(Number(sinceMs) || now, now - CODE_WINDOW_MINUTES * 60_000);
  const cacheKey = `${config.serverUrl}|${config.apiToken}`;

  if (codesCache.key === cacheKey && now - codesCache.at < CACHE_TTL_MS) {
    return filterCodesSince(codesCache.codes, sinceMs)
      .sort((a, b) => Number(b.receivedAtMs) - Number(a.receivedAtMs))
      .slice(0, limit);
  }

  const data = await requestJson(
    config,
    `/codes?since=${encodeURIComponent(new Date(querySince).toISOString())}&limit=100`,
  );
  const codes = Array.isArray(data.codes) ? data.codes : [];
  codesCache = { key: cacheKey, at: Date.now(), codes };
  return filterCodesSince(codes, sinceMs)
    .sort((a, b) => Number(b.receivedAtMs) - Number(a.receivedAtMs))
    .slice(0, limit);
}

async function handleMessage(message) {
  const config = await getConfig();

  switch (message.type) {
    case 'get-config':
      return { ok: true, config };

    case 'check-health': {
      const health = await requestJson(config, '/health');
      return { ok: true, health, config };
    }

    case 'get-code': {
      if (!config.autoFill) return { ok: true, autoFill: false, codes: [] };
      const sinceMs = Number(message.sinceMs);
      if (!Number.isFinite(sinceMs)) return { ok: false, error: 'bad_request' };
      const codes = await fetchCodes(config, {
        sinceMs: Math.min(sinceMs, Date.now()),
        limit: 20,
      });
      return {
        ok: true,
        autoFill: true,
        codes: rankCodes(codes, message.host || ''),
      };
    }

    case 'get-recent-codes': {
      const minutes = clamp(Number(message.minutes) || 30, 1, 240);
      const limit = clamp(Number(message.limit) || 20, 1, 50);
      const since = Date.now() - minutes * 60_000;
      const data = await requestJson(
        config,
        `/codes?since=${encodeURIComponent(new Date(since).toISOString())}&limit=${limit}`,
      );
      const codes = Array.isArray(data.codes) ? data.codes : [];
      return {
        ok: true,
        codes: rankCodes(codes, message.host || ''),
        serverTime: data.serverTime || null,
      };
    }

    default:
      return { ok: false, error: 'unknown_message' };
  }
}

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (!message || typeof message.type !== 'string') return undefined;
  handleMessage(message)
    .then((result) => sendResponse(result))
    .catch((err) => {
      sendResponse({ ok: false, error: err?.message || String(err) });
    });
  return true;
});

// Сбрасываем кэш при изменении настроек.
chrome.storage.onChanged.addListener((changes, areaName) => {
  if (areaName === 'local' && (changes.serverUrl || changes.apiToken)) {
    codesCache = { key: '', at: 0, codes: [] };
  }
});
