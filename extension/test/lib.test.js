import test from 'node:test';
import assert from 'node:assert/strict';
import {
  baseDomain,
  brandMatches,
  domainMatches,
  filterCodesSince,
  formatRelativeTime,
  isLocalServerUrl,
  matchScore,
  normalizeHost,
  normalizeServerUrl,
  rankCodes,
} from '../lib.js';

test('normalizeHost приводит URL и хост к нижнему регистру без www', () => {
  assert.equal(normalizeHost('https://www.GitHub.com/login?x=1'), 'github.com');
  assert.equal(normalizeHost('WWW.Example.COM.'), 'example.com');
  assert.equal(normalizeHost('http://localhost:3000/auth'), 'localhost');
  assert.equal(normalizeHost(''), '');
});

test('baseDomain определяет регистрируемый домен', () => {
  assert.equal(baseDomain('accounts.google.com'), 'google.com');
  assert.equal(baseDomain('www.example.co.uk'), 'example.co.uk');
  assert.equal(baseDomain('localhost'), 'localhost');
  assert.equal(baseDomain('127.0.0.1'), '127.0.0.1');
});

test('domainMatches сравнивает по границе метки', () => {
  assert.equal(domainMatches('github.com', 'github.com'), true);
  assert.equal(domainMatches('github.com', 'noreply.github.com'), true);
  assert.equal(domainMatches('app.github.com', 'github.com'), true);
  assert.equal(domainMatches('github.com', 'evilgithub.com'), false);
  assert.equal(domainMatches('github.com', 'github.com.evil.net'), false);
  assert.equal(domainMatches('github.com', ''), false);
});

test('brandMatches ищет название сайта в теме и отправителе', () => {
  assert.equal(
    brandMatches('github.com', { subject: 'Your GitHub verification code', fromName: '' }),
    true,
  );
  assert.equal(
    brandMatches('github.com', { subject: 'Код', fromName: 'GitHub' }),
    true,
  );
  assert.equal(
    brandMatches('github.com', { subject: 'Код', fromName: 'Other', fromAddress: 'noreply@other.com' }),
    false,
  );
  // Слишком короткие и общие названия не считаем брендом.
  assert.equal(brandMatches('vk.com', { subject: 'VK code' }), false);
  assert.equal(brandMatches('mail.example.com', { subject: 'mail code' }), false);
});

test('matchScore оценивает совпадение письма со страницей', () => {
  const exact = {
    fromDomain: 'github.com',
    domains: ['github.com'],
    subject: 'Код',
    confidence: 'high',
  };
  assert.equal(matchScore(exact, 'github.com'), 105);
  assert.equal(matchScore(exact, 'gist.github.com'), 95);

  const sub = {
    fromDomain: 'mail.example.com',
    domains: ['mail.example.com'],
    subject: 'Код',
    confidence: 'medium',
  };
  assert.equal(matchScore(sub, 'example.com'), 90);

  const brand = {
    fromDomain: 'sendgrid.net',
    domains: ['sendgrid.net'],
    subject: 'Your GitHub code',
    confidence: 'medium',
  };
  assert.equal(matchScore(brand, 'github.com'), 45);

  const unrelated = {
    fromDomain: 'other.example',
    domains: ['other.example'],
    subject: 'Код',
    confidence: 'high',
  };
  assert.equal(matchScore(unrelated, 'github.com'), 5);
  assert.equal(matchScore(exact, ''), 0);
});

test('rankCodes ставит совпавший сайт выше более свежего чужого кода', () => {
  const now = Date.now();
  const codes = [
    {
      id: 'other',
      code: '111111',
      fromDomain: 'other.example',
      domains: ['other.example'],
      subject: 'Code',
      confidence: 'high',
      receivedAtMs: now,
    },
    {
      id: 'mine',
      code: '222222',
      fromDomain: 'github.com',
      domains: ['github.com'],
      subject: 'Code',
      confidence: 'medium',
      receivedAtMs: now - 5000,
    },
  ];
  const ranked = rankCodes(codes, 'github.com');
  assert.deepEqual(
    ranked.map((c) => c.id),
    ['mine', 'other'],
  );
  assert.ok(ranked[0].matchScore > ranked[1].matchScore);

  // При одинаковой релевантности — свежий выше.
  const same = rankCodes(
    [
      { ...codes[1], id: 'old', code: '333333', receivedAtMs: now - 5000 },
      { ...codes[1], id: 'new', code: '444444', receivedAtMs: now },
    ],
    'github.com',
  );
  assert.deepEqual(
    same.map((c) => c.id),
    ['new', 'old'],
  );
});

test('filterCodesSince отсекает старые коды', () => {
  const codes = [
    { id: 'a', receivedAtMs: 1000 },
    { id: 'b', receivedAtMs: 2000 },
    { id: 'c', receivedAtMs: 3000 },
  ];
  assert.deepEqual(
    filterCodesSince(codes, 2000).map((c) => c.id),
    ['b', 'c'],
  );
  assert.equal(filterCodesSince(codes, NaN).length, 3);
  assert.deepEqual(filterCodesSince(null, 1000), []);
});

test('normalizeServerUrl и isLocalServerUrl', () => {
  assert.equal(normalizeServerUrl(''), 'http://127.0.0.1:8765');
  assert.equal(normalizeServerUrl('127.0.0.1:9000/'), 'http://127.0.0.1:9000');
  assert.equal(normalizeServerUrl('http://localhost:8765///'), 'http://localhost:8765');
  assert.equal(isLocalServerUrl('http://127.0.0.1:8765'), true);
  assert.equal(isLocalServerUrl('http://localhost:8765'), true);
  assert.equal(isLocalServerUrl('https://example.com'), false);
  assert.equal(isLocalServerUrl('не адрес'), false);
});

test('formatRelativeTime', () => {
  const now = Date.parse('2025-01-01T12:00:00Z');
  assert.equal(formatRelativeTime(now - 10_000, now), 'только что');
  assert.equal(formatRelativeTime(now - 5 * 60_000, now), '5 мин назад');
});
