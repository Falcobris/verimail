/**
 * Чистые вспомогательные функции расширения.
 * Используются в background.js, popup.js и тестах (Node).
 */

export const DEFAULT_CONFIG = Object.freeze({
  serverUrl: 'http://127.0.0.1:8765',
  apiToken: '',
  autoFill: true,
  watchMinutes: 10,
});

// Двухуровневые публичные суффиксы, для которых регистрируемый домен — три метки.
const MULTI_PART_SUFFIXES = new Set([
  'co.uk', 'org.uk', 'ac.uk', 'com.au', 'net.au', 'co.jp', 'ne.jp',
  'com.br', 'co.in', 'com.mx', 'com.tr', 'co.kr', 'com.cn', 'com.tw',
  'co.nz', 'co.za', 'com.sg', 'com.hk', 'com.ar', 'com.pl', 'co.il',
  'com.ua', 'com.vn', 'co.th', 'com.my', 'com.ph', 'com.pk', 'co.id',
  'com.co', 'com.pe', 'com.eg', 'com.sa', 'com.ng', 'co.ke',
]);

// Слова, которые не являются названием бренда сайта.
const GENERIC_LABELS = new Set([
  'www', 'app', 'web', 'site', 'portal', 'login', 'signin', 'signup',
  'auth', 'account', 'accounts', 'secure', 'verify', 'verification',
  'email', 'mail', 'office', 'cloud', 'online', 'service', 'services',
]);

export function normalizeServerUrl(input) {
  let url = String(input || '').trim();
  if (!url) return DEFAULT_CONFIG.serverUrl;
  if (!/^https?:\/\//i.test(url)) url = `http://${url}`;
  return url.replace(/\/+$/, '');
}

export function isLocalServerUrl(input) {
  try {
    const url = new URL(normalizeServerUrl(input));
    return ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname);
  } catch {
    return false;
  }
}

export function normalizeHost(input) {
  let value = String(input || '').trim().toLowerCase();
  if (!value) return '';
  if (value.includes('://')) {
    try {
      value = new URL(value).hostname;
    } catch {
      return '';
    }
  }
  return value.replace(/^www\./, '').replace(/\.$/, '').replace(/:\d+$/, '');
}

export function baseDomain(input) {
  const host = normalizeHost(input);
  if (!host || !host.includes('.')) return host;
  if (/^\d{1,3}(?:\.\d{1,3}){3}$/.test(host)) return host;
  const parts = host.split('.');
  const lastTwo = parts.slice(-2).join('.');
  if (MULTI_PART_SUFFIXES.has(lastTwo) && parts.length >= 3) {
    return parts.slice(-3).join('.');
  }
  return lastTwo;
}

function escapeRegExp(str) {
  return str.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/**
 * Совпадает ли домен письма (отправитель или ссылка) с доменом сайта.
 * Сравнение по границе метки: evil-github.com не совпадёт с github.com.
 */
export function domainMatches(pageHost, emailDomain) {
  const page = normalizeHost(pageHost);
  const mail = normalizeHost(emailDomain);
  if (!page || !mail) return false;
  if (page === mail) return true;
  return page.endsWith(`.${mail}`) || mail.endsWith(`.${page}`);
}

export function brandMatches(pageHost, entry) {
  const base = baseDomain(pageHost);
  const label = base.split('.')[0];
  if (!label || label.length < 4 || GENERIC_LABELS.has(label)) return false;
  const haystack = `${entry?.subject || ''} ${entry?.fromName || ''} ${entry?.fromAddress || ''}`.toLowerCase();
  const re = new RegExp(`(?<![a-z0-9])${escapeRegExp(label)}(?![a-z0-9])`, 'i');
  return re.test(haystack);
}

/**
 * Оценка соответствия кода странице: 100 — точный домен отправителя,
 * 90 — поддомен, 45 — название сайта в теме/имени отправителя, 0 — не совпало.
 */
export function matchScore(entry, pageHost) {
  const page = normalizeHost(pageHost);
  if (!page) return 0;

  const candidates = new Set();
  if (entry?.fromDomain) candidates.add(entry.fromDomain);
  for (const domain of entry?.domains || []) candidates.add(domain);

  let domainScore = 0;
  for (const domain of candidates) {
    const normalized = normalizeHost(domain);
    if (!normalized) continue;
    if (normalized === page) domainScore = Math.max(domainScore, 100);
    else if (page.endsWith(`.${normalized}`) || normalized.endsWith(`.${page}`)) {
      domainScore = Math.max(domainScore, 90);
    }
  }

  let score = domainScore;
  if (domainScore < 90 && brandMatches(page, entry)) score += 45;
  if (entry?.confidence === 'high') score += 5;
  return score;
}

/**
 * Сортирует коды: сначала самые релевантные странице, затем самые свежие.
 */
export function rankCodes(codes, pageHost) {
  return (Array.isArray(codes) ? codes : [])
    .map((entry, index) => ({
      entry: { ...entry, matchScore: matchScore(entry, pageHost) },
      index,
    }))
    .sort((a, b) => {
      const scoreDiff = b.entry.matchScore - a.entry.matchScore;
      if (scoreDiff !== 0) return scoreDiff;
      const timeDiff = (b.entry.receivedAtMs || 0) - (a.entry.receivedAtMs || 0);
      if (timeDiff !== 0) return timeDiff;
      return a.index - b.index;
    })
    .map((item) => item.entry);
}

export function filterCodesSince(codes, sinceMs) {
  const cutoff = Number.isFinite(sinceMs) ? sinceMs : 0;
  return (Array.isArray(codes) ? codes : []).filter((c) => Number(c.receivedAtMs) >= cutoff);
}

export function formatRelativeTime(receivedAtMs, nowMs = Date.now()) {
  const diff = Math.max(0, nowMs - Number(receivedAtMs || 0));
  if (diff < 60_000) return 'только что';
  if (diff < 3600_000) return `${Math.floor(diff / 60_000)} мин назад`;
  const date = new Date(Number(receivedAtMs));
  const hh = String(date.getHours()).padStart(2, '0');
  const mm = String(date.getMinutes()).padStart(2, '0');
  if (diff < 24 * 3600_000) return `${hh}:${mm}`;
  return date.toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit' });
}
