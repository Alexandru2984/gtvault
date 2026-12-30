import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { mkdir, readFile } from 'node:fs/promises';
import { chromium } from 'playwright';
import { promotionLocalTime, promotionInstant } from '../js/promotion-math.js';

const base = new URL(process.env.REWARDHUB_TEST_URL || 'http://127.0.0.1:0');
assert.equal(base.hostname, '127.0.0.1', 'Browser checks require an isolated loopback preview.');
assert.ok(Number(base.port) > 0, 'Set REWARDHUB_TEST_URL using browser-check.sh.');
const origin = base.origin;
const browser = await chromium.launch();
const errors = [];
const email = `browser-${Date.now()}@rewardhub.test`;
await mkdir('test-results/browser', { recursive: true });

// Toate contextele folosesc același IP. Păstrăm rata traficului automat sub limita nginx
// de 20 cereri API/s, inclusiv pe runner-ele care execută mult mai repede decât un utilizator.
let nextApiRequest = 0;
let nextAuthRequest = 0;
async function paceAuth(url) {
  if (!/\/auth\/(login|register|mfa\/verify|email\/verify|email\/request|password\/forgot|password\/reset)(?:\?|$)/.test(url)) return;
  const delay = Math.max(0, nextAuthRequest - performance.now());
  nextAuthRequest = Math.max(nextAuthRequest, performance.now()) + 6100;
  if (delay) await new Promise((resolve) => setTimeout(resolve, delay));
}
const mailSink = new URL(process.env.REWARDHUB_MAIL_SINK_URL);
assert.equal(mailSink.hostname, '127.0.0.1');
async function identityLink(email, purpose = 'VERIFY') {
  assert.ok(email.endsWith('@rewardhub.test'));
  const path = purpose === 'VERIFY' ? '/confirma-email' : '/reseteaza-parola';
  for (let attempt = 0; attempt < 75; attempt++) {
    const messages = await (await fetch(new URL('/messages?email=' + encodeURIComponent(email), mailSink))).json();
    const text = messages.findLast((message) => message.text.includes(path + '#token='))?.text;
    if (text) {
      const link = new URL(text.split(/\s/).find((word) => word.includes(path + '#token=')));
      assert.equal(link.origin, 'https://shop.micutu.com');
      return origin + link.pathname + link.hash;
    }
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  throw new Error('Synthetic identity email not delivered.');
}
async function fixtureSession(page) {
  const cookie = (await page.context().cookies()).find((c) => c.name === 'rh-session');
  assert.ok(cookie?.httpOnly, 'The browser credential must be HttpOnly');
  const response = await page.context().request.fetch(origin + '/RewardHub/api/auth/session', { headers: { 'X-Session-Transport': 'cookie' } });
  assert.equal(response.status(), 200);
  const metadata = await response.json();
  return JSON.stringify({ token: cookie.value, user: metadata.user, expiresAt: Date.parse(metadata.expiresAt) });
}

async function switchFixture(page, serialized) {
  const context = page.context();
  if (serialized) {
    const auth = typeof serialized === 'string' ? JSON.parse(serialized) : serialized;
    await context.addCookies([{ name: 'rh-session', value: auth.token, url: origin, httpOnly: true, sameSite: 'Strict' }]);
  } else {
    await context.clearCookies({ name: 'rh-session' });
  }
  await page.evaluate(() => localStorage.setItem('gt.auth-change', crypto.randomUUID()));
}

async function paceApi(context) {
  // Apelurile API de pregătire rămân Bearer și nu folosesc cookie-ul implicit al browserului.
  for (const method of ['get', 'post', 'put', 'patch', 'delete']) {
    const original = context.request[method].bind(context.request);
    context.request[method] = async (url, options = {}) => {
      await paceAuth(url);
      return original(url, { ...options, headers: { ...options.headers, 'X-Session-Transport': 'bearer' } });
    };
  }
  await context.route('**/RewardHub/api/**', async (route) => {
    await paceAuth(route.request().url());
    const now = performance.now();
    const delay = Math.max(0, nextApiRequest - now);
    nextApiRequest = Math.max(now, nextApiRequest) + 75;
    if (delay) await new Promise((resolve) => setTimeout(resolve, delay));
    await route.continue();
  });
}

// ------------------------------------------------------------------ verificare în doi pași (RFC 6238)
function base32Bytes(text) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  let bits = 0;
  let value = 0;
  const out = [];
  for (const ch of text.replace(/[\s=]/g, '').toUpperCase()) {
    value = (value << 5) | alphabet.indexOf(ch);
    bits += 5;
    if (bits >= 8) {
      out.push((value >>> (bits - 8)) & 0xff);
      bits -= 8;
    }
  }
  return Buffer.from(out);
}

function totpAt(secret, step) {
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(step));
  const hash = createHmac('sha1', base32Bytes(secret)).update(counter).digest();
  const offset = hash[hash.length - 1] & 0x0f;
  return String((hash.readUInt32BE(offset) & 0x7fffffff) % 1_000_000).padStart(6, '0');
}

// Serverul respinge refolosirea unui pas; așteptăm pasul următor când e nevoie.
const usedSteps = new Map();
async function freshTotp(secret) {
  let step = Math.floor(Date.now() / 30_000);
  const last = usedSteps.get(secret) ?? -1;
  if (step <= last) {
    await new Promise((resolve) => setTimeout(resolve, (last + 1) * 30_000 - Date.now() + 250));
    step = last + 1;
  }
  usedSteps.set(secret, step);
  return totpAt(secret, step);
}

async function apiCall(path, { body, token } = {}) {
  await paceAuth(path);
  const response = await fetch(origin + '/RewardHub/api' + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json', 'X-Session-Transport': 'bearer', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: JSON.stringify(body ?? {}),
  });
  const data = await response.json();
  assert.equal(response.status, 200, `${path}: ${JSON.stringify(data)}`);
  return data;
}

/** Administratorul de test își activează 2FA prin API, la fel ca din profil. */
async function enrollAdminMfa() {
  const login = await apiCall('/auth/login', { body: { email: 'admin@rewardhub.test', password: 'Parola-Release-123' } });
  assert.ok(login.token, 'admin starts without 2FA');
  const setup = await apiCall('/auth/mfa/setup', { token: login.token, body: { password: 'Parola-Release-123' } });
  const enabled = await apiCall('/auth/mfa/enable', { token: login.token, body: { code: await freshTotp(setup.secret) } });
  assert.equal(enabled.recoveryCodes.length, 10);
  return { secret: setup.secret, recoveryCodes: [...enabled.recoveryCodes] };
}

async function openSettings(page) {
  await page.getByRole('button', { name: 'Meniul contului', exact: true }).click();
  await page.locator('#user-menu a[href="/profil?tab=setari"]').click();
  await page.getByRole('heading', { name: 'Sesiuni active', exact: true }).waitFor();
}

function observe(page) {
  page.setDefaultTimeout(20_000);
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (entry) => {
    if (entry.type() === 'error' && /content security policy|mime type|module script/i.test(entry.text())) errors.push(entry.text());
  });
  page.on('response', (response) => {
    if (response.status() >= 429) errors.push(`${response.status()} ${new URL(response.url()).pathname}`);
  });
}

async function noOverflow(page, label) {
  const invalidStates = await page.locator('[aria-pressed], [aria-selected], [aria-invalid]').evaluateAll((nodes) => nodes.flatMap((node) =>
    ['aria-pressed', 'aria-selected', 'aria-invalid'].filter((attribute) => node.hasAttribute(attribute)
      && !['true', 'false', ...(attribute === 'aria-pressed' ? ['mixed'] : attribute === 'aria-invalid' ? ['grammar', 'spelling'] : [])].includes(node.getAttribute(attribute)))
      .map((attribute) => ({ tag: node.tagName, attribute, value: node.getAttribute(attribute) }))));
  assert.deepEqual(invalidStates, [], `${label}: control states must be explicit and valid`);
  const fits = await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
  if (!fits) {
    await page.screenshot({ path: 'test-results/browser/overflow.png', fullPage: true });
    console.error(label, await page.locator('body *').evaluateAll((nodes) => nodes
      .filter((n) => n.getBoundingClientRect().right > innerWidth + 1 && n.getBoundingClientRect().width > 0)
      .slice(0, 12).map((n) => ({ tag: n.tagName, class: n.className, text: n.textContent.slice(0, 80) }))));
  }
  assert.ok(fits, label);
}

const adminMfa = await enrollAdminMfa();

try {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 }, reducedMotion: 'reduce' });
  await paceApi(context);
  const page = await context.newPage();
  observe(page);
  await page.goto(origin + '/');
  await page.getByRole('heading', { name: 'Lucrurile bune vin din practică.', level: 1 }).waitFor();
  await page.locator('.hero-feature img').evaluate((img) => img.decode());
  for (const width of [320, 390, 768, 1024, 1440]) {
    await page.setViewportSize({ width, height: 1000 });
    await noOverflow(page, `homepage at ${width}`);
  }
  await page.screenshot({ path: 'test-results/browser/home-desktop.png', fullPage: true });
  await page.getByRole('button', { name: 'Schimbă tema', exact: true }).click();
  assert.equal(await page.locator('html').getAttribute('data-theme'), 'dark');
  await page.screenshot({ path: 'test-results/browser/home-dark.png', fullPage: true });
  await page.reload();
  await page.locator('.hero-feature').waitFor();
  assert.equal(await page.locator('html').getAttribute('data-theme'), 'dark');
  await page.getByRole('button', { name: 'Schimbă tema', exact: true }).click();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'test-results/browser/home-mobile.png', fullPage: true });
  await page.goto(origin + '/magazin');
  await page.getByRole('link', { name: 'Template CV', exact: true }).waitFor();
  await page.locator('#shop-cats [data-cat=""][aria-pressed="true"]').waitFor();
  const categoryButton = page.locator('#shop-cats [data-cat]:not([data-cat=""])').first();
  const categoryName = await categoryButton.getAttribute('data-cat');
  await categoryButton.click();
  await page.waitForFunction((category) => [...document.querySelectorAll('#shop-cats [aria-pressed="true"]')]
    .some((button) => button.dataset.cat === category), categoryName);
  const categoryColors = await page.locator('#shop-cats .chip').evaluateAll((nodes) => nodes.map((node) => ({ selected: node.getAttribute('aria-pressed') === 'true', background: getComputedStyle(node).backgroundColor })));
  assert.notEqual(categoryColors.find((node) => node.selected).background, categoryColors.find((node) => !node.selected).background);
  await page.locator('#shop-cats [data-cat=""]').click();
  await page.locator('#shop-cats [data-cat=""][aria-pressed="true"]').waitFor();
  await page.locator('[data-toggle="stoc"]').click();
  await page.waitForURL(/stoc=1/);
  await page.reload();
  await page.locator('[data-toggle="stoc"][aria-pressed="true"]').waitFor();
  await page.locator('[data-toggle="stoc"]').click();
  await page.getByRole('link', { name: 'Template CV', exact: true }).waitFor();
  for (const width of [320, 390, 768, 1023, 1024, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    assert.equal(await page.locator('.mainnav').isVisible(), width >= 1024, `main navigation at ${width}`);
    assert.equal(await page.locator('.tabbar').isVisible(), width < 1024, `mobile navigation at ${width}`);
    await noOverflow(page, `catalog at ${width}`);
  }
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole('button', { name: 'Compară Tricou GT', exact: true }).click();
  await page.getByRole('button', { name: 'Compară Sticker GT', exact: true }).click();
  await page.reload();
  await page.locator('[data-compare="rew-tricou"][aria-pressed="true"]').waitFor();
  await page.locator('[data-compare="rew-sticker"][aria-pressed="true"]').waitFor();
  await page.locator('[data-compare-link]').click();
  await page.locator('.compare-table').waitFor();
  assert.equal(await page.locator('thead a').count(), 2);
  assert.ok(page.url().includes('ids='));
  await page.getByRole('button', { name: 'Scoate Sticker GT din comparație' }).click();
  await page.waitForFunction(() => document.querySelectorAll('thead a').length === 1);

  await page.goto(origin + '/magazin');
  const careerChip = page.locator('#shop-collections [data-collection="career-boost"]');
  await careerChip.waitFor();
  await careerChip.click();
  await page.locator('#shop-collections [data-collection="career-boost"][aria-pressed="true"]').waitFor();
  assert.match(page.url(), /colectie=career-boost/);
  await page.getByRole('link', { name: 'Template CV', exact: true }).waitFor();
  await noOverflow(page, 'shop collection filter');
  const search = page.getByRole('searchbox', { name: 'Caută în magazin' });
  await search.fill('Template CV');
  await search.press('Enter');
  await page.waitForFunction(() => document.querySelectorAll('.pcard').length === 1);
  assert.ok(!page.url().includes('colectie='), 'text search clears collection filter');
  await page.getByRole('link', { name: 'Template CV', exact: true }).click();
  await page.getByRole('heading', { name: 'Template CV', level: 1 }).waitFor();

  assert.equal(await page.evaluate(() => localStorage.getItem('gt.session')), null);
  assert.ok(!(await page.evaluate(() => document.cookie)).includes('rh-session='));
  const initialProduct = await context.request.get(origin + '/produs/rew-templatecv');
  assert.equal(initialProduct.status(), 200);
  const initialHtml = await initialProduct.text();
  assert.ok(initialHtml.includes('<title>Template CV · RewardHub</title>'));
  assert.ok(initialHtml.includes('href="https://shop.micutu.com/produs/rew-templatecv"'));
  assert.ok(initialHtml.includes('"@type":"Product"'));
  assert.equal(initialProduct.headers()['cross-origin-opener-policy'], 'same-origin');
  assert.equal(initialProduct.headers()['cross-origin-resource-policy'], 'same-origin');
  const refreshedProduct = await context.request.get(origin + '/produs/rew-templatecv', {
    headers: { 'If-Modified-Since': initialProduct.headers()['last-modified'] },
  });
  assert.equal(refreshedProduct.status(), 200);
  assert.notEqual(refreshedProduct.headers()['content-security-policy'], initialProduct.headers()['content-security-policy']);
  assert.match(refreshedProduct.headers()['content-security-policy'], /'nonce-[a-f0-9]{32}'/);
  const sitemapXml = await (await context.request.get(origin + '/sitemap.xml')).text();
  assert.ok(sitemapXml.includes('/produs/rew-templatecv') && sitemapXml.includes('/trasee'));
  const skillsHtml = await (await context.request.get(origin + '/trasee')).text();
  assert.ok(skillsHtml.includes('<title>Arborele de Skilluri · RewardHub</title>') && skillsHtml.includes('"@type":"ItemList"'), 'static skill tracks page with structured data');
  assert.match(await page.locator('#page-jsonld').textContent(), /"BreadcrumbList"/, 'live product page publishes breadcrumbs');
  const helpHtml = await (await context.request.get(origin + '/ajutor')).text();
  assert.ok(helpHtml.includes('"@type":"FAQPage"') && helpHtml.includes('Cum funcționează sezoanele de clasament?'), 'static FAQ with structured data');
  assert.equal((await context.request.get(origin + '/js/missing.js')).status(), 404);
  assert.match((await context.request.get(origin + '/admin')).headers()['x-robots-tag'], /noindex/);

  await page.goto(origin + '/inregistrare/?next=/produs/rew-templatecv');
  await page.getByLabel('Nume afișat').fill('Tester Browser');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Parolă', { exact: true }).fill('Parola-Release-123');
  await page.getByRole('checkbox').check();
  const registered = page.waitForResponse((response) => response.url().endsWith('/auth/register'));
  await page.getByRole('button', { name: /Creează contul/ }).click();
  let webAuth = await (await registered).json();
  assert.equal(webAuth.token, undefined);
  assert.ok(webAuth.sessionId);
  assert.equal(webAuth.user.activityPoints, 0);
  assert.equal(webAuth.user.emailVerified, false);
  await page.waitForURL(origin + '/confirma-email');
  await page.goto(await identityLink(email));
  await page.waitForURL((url) => !url.hash);
  await page.getByRole('heading', { name: 'Confirmă adresa de email', exact: true }).waitFor();
  assert.equal(new URL(page.url()).hash, '');
  // GET-ul linkului nu confirma adresa; confirmarea cere un click si parola contului.
  const beforeConfirmation = await context.request.get(origin + '/RewardHub/api/user/me', {
    headers: { Authorization: `Bearer ${JSON.parse(await fixtureSession(page)).token}` },
  });
  assert.equal((await beforeConfirmation.json()).emailVerified, false);
  await page.getByLabel('Parolă', { exact: true }).fill('Parola-Release-123');
  await page.getByRole('button', { name: 'Confirmă emailul', exact: true }).click();
  await page.getByRole('heading', { name: 'Email confirmat', exact: true }).waitFor();
  await page.goto(origin + '/autentificare?next=/produs/rew-templatecv');
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByLabel('Parolă', { exact: true }).fill('Parola-Release-123');
  await page.getByRole('button', { name: 'Intră în cont', exact: true }).click();
  await page.waitForURL(origin + '/produs/rew-templatecv');
  assert.equal(await page.locator('#email-notice').textContent(), '');

  // Recuperare reala prin cutia sintetica: tokenul nu ramane in URL, iar cookie-ul vechi pierde accesul.
  const beforeReset = JSON.parse(await fixtureSession(page));
  await page.goto(origin + '/recupereaza-cont');
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByRole('button', { name: 'Trimite linkul de resetare', exact: true }).click();
  await page.locator('[data-request-status]:not([hidden])').waitFor();
  await page.goto(await identityLink(email, 'RESET'));
  await page.waitForURL((url) => !url.hash);
  await page.getByRole('heading', { name: 'Alege o parolă nouă', exact: true }).waitFor();
  assert.equal(new URL(page.url()).hash, '');
  await page.getByLabel('Parolă', { exact: true }).fill('Parola-Sigura-123');
  await page.getByLabel('Repetă parola nouă', { exact: true }).fill('Parola-Sigura-123');
  await page.getByRole('button', { name: 'Salvează parola nouă', exact: true }).click();
  await page.getByRole('heading', { name: 'Parola a fost schimbată', exact: true }).waitFor();
  assert.equal((await context.request.get(origin + '/RewardHub/api/user/me', { headers: { Authorization: `Bearer ${beforeReset.token}` } })).status(), 401);
  await page.goto(origin + '/autentificare?next=/produs/rew-templatecv');
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByLabel('Parolă', { exact: true }).fill('Parola-Sigura-123');
  await page.getByRole('button', { name: 'Intră în cont', exact: true }).click();
  await page.waitForURL(origin + '/produs/rew-templatecv');
  webAuth = await page.evaluate(async () => {
    const api = await import('/js/api.js');
    return api.post('/auth/password', { currentPassword: 'Parola-Sigura-123', newPassword: 'Parola-Release-123' });
  });
  assert.equal(await page.evaluate(() => localStorage.getItem('gt.session')), null);
  assert.ok(!(await page.evaluate(() => document.cookie)).includes('rh-session='));
  const rejected = await page.evaluate(async (id) => {
    const response = await fetch('/RewardHub/api/user/profile', {
      method: 'POST', credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-Session-Transport': 'cookie', 'X-Session-ID': id },
      body: JSON.stringify({ name: 'CSRF must not change this name' }),
    });
    return { status: response.status, error: (await response.json()).error };
  }, webAuth.sessionId);
  assert.equal(rejected.status, 403);
  assert.equal(rejected.error, 'CSRF_INVALID');

  // Expirarea elimină și paginile private, și secțiunile personale din paginile publice.
  const expiryContext = await browser.newContext({ viewport: { width: 390, height: 844 }, reducedMotion: 'reduce' });
  await paceApi(expiryContext);
  await expiryContext.addCookies(await context.cookies());
  const expiryPage = await expiryContext.newPage();
  observe(expiryPage);
  const expirePage = async () => {
    await expiryPage.waitForLoadState('networkidle');
    await expiryPage.route('**/RewardHub/api/auth/session', (route) => route.fulfill({ json: { authenticated: false } }));
    await expiryContext.clearCookies({ name: 'rh-session' });
    await expiryPage.evaluate(async () => {
      const { state, startSession } = await import('/js/store.js');
      startSession({ sessionId: state.sessionId, user: state.user, expiresAt: new Date(Date.now() + 50).toISOString() }, { broadcast: false });
    });
  };
  await expiryPage.goto(origin + '/profil');
  await expiryPage.getByRole('heading', { name: 'Tester Browser', exact: true }).waitFor();
  await expirePage();
  await expiryPage.waitForURL(/\/autentificare/);
  assert.ok(!(await expiryPage.locator('#main').textContent()).includes('Tester Browser'));
  await expiryPage.unroute('**/RewardHub/api/auth/session');
  await expiryContext.addCookies(await context.cookies());
  await expiryPage.goto(origin + '/wordle');
  await expiryPage.locator('[data-wordle-history]').waitFor();
  await expirePage();
  await expiryPage.waitForFunction(() => !document.querySelector('[data-wordle-history]'));
  assert.equal(new URL(expiryPage.url()).pathname, '/wordle');
  assert.equal(await expiryPage.evaluate(async () => (await import('/js/store.js')).state.user), null);
  await expiryContext.close();

  await page.locator('[data-wish]').first().click();
  await page.waitForFunction(() => document.querySelector('[data-wish]')?.getAttribute('aria-pressed') === 'true');
  const goalSaved = page.waitForResponse((r) => r.url().endsWith('/user/saving-goal') && r.request().method() === 'PUT');
  await page.locator('[data-goal-set]').click();
  const goalResponse = await goalSaved;
  assert.equal(goalResponse.status(), 200, await goalResponse.text());
  await page.locator('.site-footer a[href="/favorite"]').click();
  await page.locator('.saving-goal h3').filter({ hasText: 'Template CV' }).waitFor();
  await page.locator('[data-goal-status="READY"]').waitFor();
  for (const width of [320, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    await noOverflow(page, `saving goal at ${width}`);
  }
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'test-results/browser/goal-mobile.png', fullPage: true });
  await page.reload();
  await page.locator('.saving-goal h3').filter({ hasText: 'Template CV' }).waitFor();
  await page.locator('.saving-goal a[href="/produs/rew-templatecv"]').click();
  await page.getByRole('heading', { name: 'Template CV', level: 1 }).waitFor();
  await page.locator('[data-buy=cart]').click();
  await page.getByRole('link', { name: /^Coș/ }).click();
  await page.getByRole('heading', { name: 'Coșul tău', level: 1 }).waitFor();
  await page.getByRole('link', { name: /Finalizează comanda/ }).click();
  await page.getByRole('button', { name: /Plasează comanda/ }).click();
  await page.waitForURL(/\/comenzi\/ORD-/);
  const voucher = await page.locator('.voucher code').first().textContent();
  assert.match(voucher.trim(), /^GT-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$/);

  await page.locator('.site-footer a[href="/favorite"]').click();
  await page.locator('.saving-goal h3').filter({ hasText: 'Template CV' }).waitFor();
  await page.locator('[data-goal-clear]').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Elimină obiectivul', exact: true }).click();
  await page.getByRole('link', { name: 'Alege un premiu țintă', exact: true }).waitFor();

  await page.goto(origin + '/vouchere');
  await page.getByLabel('Cod voucher').fill(voucher.trim());
  const verified = page.waitForResponse((response) => response.url().endsWith('/vouchers/verify') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Verifică voucherul', exact: true }).click();
  assert.equal((await verified).status(), 200);
  await page.getByRole('heading', { name: 'Voucher activ' }).waitFor();
  await page.locator('.voucher-instructions').waitFor();

  await page.goto(origin + '/istoric');
  await page.locator('[data-f="all"][aria-pressed="true"]').waitFor();
  await page.locator('[data-f="orders"]').click();
  await page.locator('[data-f="orders"][aria-pressed="true"]').waitFor();
  await page.locator('[data-f="all"]').click();
  await page.locator('[data-f="all"][aria-pressed="true"]').waitFor();
  const downloadPromise = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Descarcă tot istoricul CSV' }).click();
  const download = await downloadPromise;
  assert.equal(download.suggestedFilename(), 'rewardhub-istoric-puncte.csv');
  await download.saveAs('test-results/browser/ledger.csv');

  await page.goto(origin + '/admin');
  await page.waitForURL(origin + '/profil');
  await page.goto(origin + '/autentificare?next=' + encodeURIComponent('/\\external.test/'));
  await page.waitForURL(origin + '/');
  const missing = await page.goto(origin + '/ruta-inexistenta');
  assert.equal(missing.status(), 404);
  await page.getByRole('heading', { name: 'Pagina nu a fost găsită' }).waitFor();

  let alternateSession;
  for (const [route, heading] of [
    ['/ajutor', 'Întrebări frecvente'], ['/confidentialitate', 'Confidențialitate'], ['/termeni', 'Reguli de utilizare'],
    ['/wordle', /Tech Wordle/], ['/clasament', 'Clasament'], ['/bresle', 'Bresle'], ['/activitati', 'Activități'],
    ['/comunitate', 'Comunitate'], ['/trasee', 'Arborele de Skilluri'],
  ]) {
    assert.equal((await context.request.get(origin + route)).status(), 200);
    const challengeResponse = route === '/bresle'
      ? page.waitForResponse((r) => r.url().endsWith('/guilds/challenges') && r.request().method() === 'GET') : null;
    await page.locator(`a[href="${route}"]:visible`).first().click();
    await page.getByRole('heading', { name: heading, level: 1 }).waitFor();
    await noOverflow(page, route);
    if (route === '/activitati') {
      await page.locator('#sprint .sprint-step').first().waitFor();
      await page.locator('#sprint').getByRole('progressbar', { name: /^Progres Sprintul/ }).waitFor();
    }
    if (route === '/clasament') {
      await page.getByRole('tab', { name: 'Săptămâna asta', selected: true }).waitFor();
      await page.getByRole('tab', { name: 'Luna asta' }).click();
      await page.getByRole('tab', { name: 'Luna asta', selected: true }).waitFor();
      await page.getByRole('tab', { name: 'Sezoane' }).click();
      await page.getByRole('tab', { name: 'Sezoane', selected: true }).waitFor();
      await page.getByText('Sezon în desfășurare').waitFor();
      const left = page.locator('[data-season-countdown]');
      const first = await left.textContent();
      assert.match(first, /^(\d+z )?\d{2}:\d{2}:\d{2}$/);
      await page.waitForFunction((value) => document.querySelector('[data-season-countdown]')?.textContent !== value, first);
      assert.match(page.url(), /p=season/);
      for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `seasons at ${width}`);
      }
      await page.setViewportSize({ width: 390, height: 844 });
      await page.screenshot({ path: 'test-results/browser/seasons-mobile.png', fullPage: true });
      await page.getByRole('tab', { name: 'Săptămâna asta' }).click();
      await page.getByRole('tab', { name: 'Săptămâna asta', selected: true }).waitFor();
    }
    if (route === '/bresle') {
      const response = await challengeResponse;
      assert.equal(response.status(), 200);
      const weekly = await response.json();
      const section = page.locator('.guild-challenge');
      await section.getByText('Provocarea săptămânii').waitFor();
      assert.equal(await section.locator('.gc-row').count(), weekly.guilds.length);
      assert.ok(weekly.mine, 'signed-in member sees their weekly contribution');
      const mineRow = section.locator('.gc-row.is-mine');
      assert.equal(await mineRow.count(), 1);
      const myGuild = weekly.guilds.find((g) => g.id === weekly.mine.guildId);
      assert.equal(await mineRow.getByRole('progressbar').getAttribute('aria-valuenow'), String(myGuild.percent));
      await section.locator('[data-gc-mine]').waitFor();
      assert.equal((await section.getByRole('heading', { level: 2 }).textContent()).trim(), myGuild.goal);
      for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `guild challenge at ${width}`);
      }
      await page.setViewportSize({ width: 390, height: 844 });
      await section.screenshot({ path: 'test-results/browser/guild-challenge-mobile.png' });
    }
    if (route === '/comunitate') {
      await page.getByRole('tab', { name: 'Top', selected: true }).waitFor();
      await page.getByRole('tab', { name: 'Noi' }).click();
      await page.getByRole('tab', { name: 'Noi', selected: true }).waitFor();
      await page.locator('.roadmap-card [data-status-filter="APPROVED"]').click();
      await page.locator('.roadmap-card [data-status-filter="APPROVED"][aria-pressed="true"]').waitFor();
      assert.match(page.url(), /status=APPROVED/);
      await noOverflow(page, 'community roadmap filter');
      await page.locator('.roadmap-card [data-status-filter="ALL"]').click();
      await page.locator('.roadmap-card [data-status-filter="ALL"][aria-pressed="true"]').waitFor();
    }
    if (route === '/trasee') {
      assert.match(await page.locator('#page-jsonld').textContent(), /"ItemList"/, 'live skill tracks page publishes ItemList');
      await page.locator('#arena [data-duel-start]').waitFor();
      await page.locator('.arch-lab-bar').first().waitFor();
      for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `skill tracks at ${width}`);
      }
      await page.setViewportSize({ width: 390, height: 844 });
      await page.locator('[data-track-filter="JAVA_BACKEND"]').click();
      await page.locator('[data-track-filter="JAVA_BACKEND"][aria-pressed="true"]').waitFor();
      assert.match(page.url(), /track=JAVA_BACKEND/);
      await page.locator('[data-track-filter="ALL"]').click();
      await page.locator('[data-track-filter="ALL"][aria-pressed="true"]').waitFor();

      await page.locator('[data-open-module="java-jvm-core"]').click();
      const moduleDialog = page.getByRole('dialog');
      await moduleDialog.locator('[data-module-dialog]').waitFor();
      for (const width of [320, 390]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `skill module modal at ${width}`);
        assert.ok(await moduleDialog.locator('.modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth));
      }
      await page.setViewportSize({ width: 390, height: 844 });
      for (const qIndex of [0, 1, 2]) {
        await moduleDialog.locator(`[data-mod-q="${qIndex}"][data-mod-opt="0"]`).click();
      }
      const modSubmit = page.waitForResponse((r) => r.url().endsWith('/skills/modules/java-jvm-core/submit') && r.request().method() === 'POST');
      await moduleDialog.locator('[data-mod-submit]').click();
      const firstAttempt = await modSubmit;
      assert.equal(firstAttempt.status(), 200);
      const graded = await firstAttempt.json();
      if (!graded.passed) {
        await moduleDialog.locator('[data-mod-retry]').click();
        for (const [index, result] of graded.results.entries()) {
          await moduleDialog.locator(`[data-mod-q="${index}"][data-mod-opt="${result.correctIndex}"]`).click();
        }
        const retry = page.waitForResponse((r) => r.url().endsWith('/skills/modules/java-jvm-core/submit') && r.request().method() === 'POST');
        await moduleDialog.locator('[data-mod-submit]').click();
        assert.equal((await (await retry).json()).passed, true);
      }
      await moduleDialog.locator('[data-module-footer]').getByRole('button', { name: 'Închide', exact: true }).click();
      await assert.doesNotReject(() => moduleDialog.waitFor({ state: 'detached' }));

      await page.locator('[data-open-lab="lab-java-checkout"]').click();
      const labDialog = page.getByRole('dialog');
      await labDialog.locator('[data-lab-opt="0"]').click();
      await noOverflow(page, 'architecture lab modal');
      const labSubmit = page.waitForResponse((r) => r.url().endsWith('/skills/labs/lab-java-checkout/submit') && r.request().method() === 'POST');
      await labDialog.locator('[data-lab-submit]').click();
      const labResult = await labSubmit;
      assert.equal(labResult.status(), 200);
      const labGrade = await labResult.json();
      if (!labGrade.optimal) {
        await labDialog.locator('[data-lab-retry]').click();
        await labDialog.locator(`[data-lab-opt="${labGrade.optimalIndex}"]`).click();
        const labRetry = page.waitForResponse((r) => r.url().endsWith('/skills/labs/lab-java-checkout/submit') && r.request().method() === 'POST');
        await labDialog.locator('[data-lab-submit]').click();
        assert.equal((await (await labRetry).json()).optimal, true);
      }
      await labDialog.locator('[data-lab-footer]').getByRole('button', { name: 'Închide', exact: true }).click();
      await page.locator('[data-open-cert="JAVA_BACKEND"]').click();
      const certificate = page.getByRole('dialog');
      await certificate.locator('img.cert-preview').waitFor();
      await noOverflow(page, 'SVG certificate modal');
      const svgFile = page.waitForEvent('download');
      await certificate.getByRole('button', { name: 'Descarcă SVG' }).click();
      const svgDownload = await svgFile;
      assert.equal(svgDownload.suggestedFilename(), 'certificat-java_backend.svg');
      const svg = await readFile(await svgDownload.path(), 'utf8');
      assert.ok(svg.startsWith('<svg') && svg.includes('Tester Browser') && svg.includes('GT-'));
      await certificate.locator('[data-cert-footer]').getByRole('button', { name: 'Închide', exact: true }).click();

      await page.locator('#arena [data-duel-start]').click();
      const duelDialog = page.getByRole('dialog');
      await duelDialog.locator('[data-duel-dialog]').waitFor();
      await noOverflow(page, 'technical duel modal');
      for (let index = 0; index < 5; index++) {
        await duelDialog.locator(`[data-duel-q="${index}"][data-duel-opt="0"]`).click();
      }
      const duelRound = page.waitForResponse((r) => /\/duels\/[^/]+\/submit$/.test(r.url()) && r.request().method() === 'POST');
      await duelDialog.locator('[data-duel-submit]').click();
      assert.equal((await duelRound).status(), 200);
      await duelDialog.locator('[data-duel-footer]').getByRole('button', { name: 'Închide', exact: true }).click();

      await page.locator('#bughunter [data-bug-line="1"]').click();
      await page.locator('#bughunter [data-bug-line="1"][aria-pressed="true"]').waitFor();
      await page.locator('#bughunter [data-bug-fix="0"]').click();
      await page.locator('#bughunter [data-bug-fix="0"][aria-pressed="true"]').waitFor();
      const bugSubmit = page.waitForResponse((r) => r.url().endsWith('/skills/bug-hunter/submit') && r.request().method() === 'POST');
      await page.locator('#bughunter [data-bug-submit]').click();
      assert.equal((await bugSubmit).status(), 200);
      await noOverflow(page, 'bug hunter result');
      await page.screenshot({ path: 'test-results/browser/skills-mobile.png', fullPage: true });
    }
    if (route === '/wordle') {
      const history = page.locator('.wordle-history');
      await history.getByText('Nu ai încă runde încheiate.', { exact: false }).waitFor();
      let finished;
      for (const [index, word] of ['ZZZZZ', 'QQQQQ', 'XXXXX', 'JJJJJ', 'VVVVV', 'WWWWW'].entries()) {
        const response = page.waitForResponse((r) => r.url().endsWith('/games/wordle/guess') && r.request().method() === 'POST');
        await page.keyboard.type(word);
        await page.keyboard.press('Enter');
        const result = await response;
        assert.equal(result.status(), 200);
        finished = await result.json();
        await page.waitForFunction((i) => document.querySelectorAll('#wd-board .wd-row')[i]
          ?.querySelectorAll('[data-state="HIT"], [data-state="NEAR"], [data-state="MISS"]').length === 5, index);
      }
      assert.equal(finished.status, 'LOST');
      const statsDialog = page.getByRole('dialog');
      await statsDialog.getByRole('heading', { name: 'Statistici Tech Wordle', exact: true }).waitFor();
      await statsDialog.getByRole('button', { name: 'Închide', exact: true }).click();
      await history.locator('[data-wordle-replay]').waitFor();
      await page.getByLabel('Rezultat', { exact: true }).selectOption('WON');
      await history.getByText('Nu ai runde care să corespundă acestui filtru.', { exact: true }).waitFor();
      await page.getByLabel('Rezultat', { exact: true }).selectOption('ALL');
      await history.locator('[data-wordle-replay]').click();
      const replay = page.getByRole('dialog');
      await replay.getByRole('table', { name: 'Grila rundei arhivate' }).waitFor();
      assert.equal(await replay.getByRole('cell').count(), 30);
      assert.equal(await replay.locator('[data-key]').count(), 0);
      await context.grantPermissions(['clipboard-read', 'clipboard-write']);
      await page.evaluate(() => Object.defineProperty(navigator, 'share', { configurable: true, value: undefined }));
      await replay.locator('[data-share-replay]').click();
      const shared = await page.evaluate(() => navigator.clipboard.readText());
      assert.ok(shared.includes('X/6'));
      assert.ok(!shared.includes(finished.answer) && !shared.includes('ZZZZZ'));
      for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `Wordle replay at ${width}`);
        assert.ok(await replay.evaluate((el) => el.getBoundingClientRect().width <= innerWidth));
        assert.ok(await replay.locator('.modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth));
      }
      await page.setViewportSize({ width: 390, height: 844 });
      await page.screenshot({ path: 'test-results/browser/wordle-history-mobile.png', fullPage: true });
      const originalSession = await fixtureSession(page);
      const adminChallengeResponse = await context.request.post(origin + '/RewardHub/api/auth/login', {
        data: { email: 'admin@rewardhub.test', password: 'Parola-Release-123' },
      });
      assert.equal(adminChallengeResponse.status(), 200);
      const adminChallenge = await adminChallengeResponse.json();
      assert.equal(adminChallenge.mfaRequired, true);
      assert.equal(adminChallenge.token, undefined, 'password alone does not open an admin session');
      const adminAuthResponse = await context.request.post(origin + '/RewardHub/api/auth/mfa/verify', {
        data: { challenge: adminChallenge.challenge, code: adminMfa.recoveryCodes.shift() },
      });
      assert.equal(adminAuthResponse.status(), 200);
      const adminAuth = await adminAuthResponse.json();
      alternateSession = JSON.stringify({ token: adminAuth.token, expiresAt: Date.parse(adminAuth.expiresAt), user: adminAuth.user });
      const actor = await context.newPage();
      await actor.goto(origin + '/offline.html');
      await switchFixture(actor, adminAuth);
      await history.getByText('Nu ai încă runde încheiate.', { exact: false }).waitFor();
      assert.equal(await page.getByRole('dialog').count(), 0, 'account switch closes private replay dialogs');
      await switchFixture(actor, originalSession);
      await history.locator('[data-wordle-replay]').waitFor();
      await actor.close();
      await page.reload();
      await history.locator('[data-wordle-replay]').waitFor();
    }
    if (route === '/activitati') {
      const notebook = page.locator('.quiz-notebook');
      await notebook.getByText('Caietul este gol.', { exact: false }).waitFor();
      const originalSession = await fixtureSession(page);
      const actor = await context.newPage();
      await actor.goto(origin + '/offline.html');
      // Serverul salvează răspunsul primului cont. Întârziem numai livrarea răspunsului,
      // pentru a verifica schimbarea contului în timp ce cererea este în curs.
      let releaseSubmit;
      let submitted;
      const submittedReady = new Promise((resolve) => { submitted = resolve; });
      const submitGate = new Promise((resolve) => { releaseSubmit = resolve; });
      await page.route('**/RewardHub/api/gamification/quiz/submit', async (route) => {
        const response = await route.fetch();
        assert.equal(response.status(), 200);
        submitted(await response.json());
        await submitGate;
        await route.fulfill({ response }).catch(() => {}); // schimbarea contului anulează pagina veche
      });
      await page.locator('#quiz [data-answer="0"]').click();
      const quizResult = await submittedReady;
      await switchFixture(actor, alternateSession);
      await notebook.getByText('Caietul este gol.', { exact: false }).waitFor();
      releaseSubmit();
      await page.unroute('**/RewardHub/api/gamification/quiz/submit');
      assert.equal(await notebook.locator('[data-quiz-review]').count(), 0);
      await switchFixture(actor, originalSession);
      await notebook.locator('[data-quiz-review]').waitFor();
      assert.equal(await page.locator('#quiz [data-answer="0"][aria-pressed="true"]').count(), 1);
      await page.getByLabel('Rezultatul la quiz', { exact: true }).selectOption(quizResult.isCorrect ? 'WRONG' : 'CORRECT');
      await notebook.getByText('Nu ai răspunsuri care să corespundă filtrelor alese.', { exact: true }).waitFor();
      await page.getByLabel('Rezultatul la quiz', { exact: true }).selectOption(quizResult.isCorrect ? 'CORRECT' : 'WRONG');
      await notebook.locator('[data-quiz-review]').waitFor();
      const category = await page.locator('#quiz .tag-brand').textContent();
      await page.getByLabel('Categoria quiz-ului', { exact: true }).selectOption(category);
      await notebook.locator('[data-quiz-review]').click();
      const review = page.getByRole('dialog');
      await review.getByText('Răspuns salvat', { exact: false }).waitFor();
      const correct = Number(await review.locator('.quiz-opt.is-correct').getAttribute('data-quiz-review-answer'));
      const options = await review.locator('.quiz-opt').count();
      let practiceWrites = 0;
      const watchPractice = (request) => { if (request.method() !== 'GET' && request.url().includes('/RewardHub/api/gamification/')) practiceWrites++; };
      page.on('request', watchPractice);
      await review.getByRole('button', { name: 'Testează-mă din nou', exact: true }).click();
      assert.equal(await review.locator('[data-quiz-review-feedback]').count(), 0);
      await review.locator(`[data-quiz-review-answer="${(correct + 1) % options}"]`).click();
      await review.getByText('Revezi explicația.', { exact: true }).waitFor();
      await review.getByRole('button', { name: 'Testează-mă din nou', exact: true }).click();
      await review.locator(`[data-quiz-review-answer="${correct}"]`).click();
      await review.getByText('Corect.', { exact: true }).waitFor();
      assert.equal(practiceWrites, 0, 'recap exercises never submit rewards or change stored answers');
      page.off('request', watchPractice);
      for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `quiz recap at ${width}`);
        assert.ok(await review.locator('.modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth));
      }
      await page.setViewportSize({ width: 390, height: 844 });
      await page.screenshot({ path: 'test-results/browser/quiz-recap-mobile.png' });
      await switchFixture(actor, alternateSession);
      await notebook.getByText('Caietul este gol.', { exact: false }).waitFor();
      assert.equal(await page.getByRole('dialog').count(), 0, 'account switch closes private quiz details');
      await switchFixture(actor, originalSession);
      await notebook.locator('[data-quiz-review]').waitFor();
      await actor.close();
      await page.reload();
      await notebook.locator('[data-quiz-review]').waitFor();
      assert.equal(await page.locator('#quiz [data-answer="0"][aria-pressed="true"]').count(), 1);
      for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        await noOverflow(page, `quiz notebook at ${width}`);
      }
      await page.setViewportSize({ width: 390, height: 844 });
      await notebook.screenshot({ path: 'test-results/browser/quiz-notebook-mobile.png' });
    }
  }
  await page.getByRole('button', { name: 'Meniul contului', exact: true }).click();
  await page.locator('#user-menu a[href="/comenzi"]').click();
  await page.locator('.order-card').waitFor();
  const orderId = await page.locator('.order-number').textContent();
  const createdAt = await page.locator('.order-card time').getAttribute('datetime');
  const calendarDay = await page.evaluate((instant) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Bucharest', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date(instant)), createdAt);
  const orderResults = page.locator('[data-orders-results]');
  assert.ok(!(await orderResults.textContent()).includes(voucher.trim()));
  await page.getByText('Filtre și sortare', { exact: true }).click();
  const orderSearch = page.getByRole('searchbox', { name: 'Caută în comenzile mele', exact: true });
  await orderSearch.fill('Template CV');
  await page.getByLabel('Statusul comenzii', { exact: true }).selectOption('FULFILLED');
  await page.getByLabel('Tipul de livrare', { exact: true }).selectOption('DIGITAL');
  await page.getByLabel('Comandate începând cu', { exact: true }).fill(calendarDay);
  await page.getByLabel('Comandate până la', { exact: true }).fill(calendarDay);
  await page.getByLabel('Ordinea comenzilor', { exact: true }).selectOption('OLDEST');
  await page.getByRole('button', { name: 'Aplică filtrele', exact: true }).click();
  await page.locator('.order-card').waitFor();
  assert.equal(new URL(page.url()).searchParams.get('q'), 'Template CV');
  for (const width of [320, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    await noOverflow(page, `order filters at ${width}`);
  }
  await page.reload();
  await page.locator('.order-card').waitFor();
  assert.equal(await orderSearch.inputValue(), 'Template CV');
  assert.equal(await page.getByLabel('Comandate până la', { exact: true }).inputValue(), calendarDay);
  await page.locator('.order-product-list').getByRole('link', { name: 'Template CV', exact: true }).click();
  await page.getByRole('heading', { name: 'Template CV', level: 1, exact: true }).waitFor();
  await page.goBack();
  await page.locator('.order-card').waitFor();
  assert.equal(await orderSearch.inputValue(), 'Template CV');
  await page.getByLabel('Statusul comenzii', { exact: true }).selectOption('CANCELLED');
  await page.getByRole('button', { name: 'Aplică filtrele', exact: true }).click();
  await page.getByRole('heading', { name: 'Nicio comandă nu corespunde filtrelor', exact: true }).waitFor();
  await page.locator('form [data-orders-reset]').click();
  await page.locator('.order-card').waitFor();
  await orderSearch.fill('%');
  await page.getByRole('button', { name: 'Aplică filtrele', exact: true }).click();
  await page.getByRole('heading', { name: 'Nicio comandă nu corespunde filtrelor', exact: true }).waitFor();
  await page.locator('form [data-orders-reset]').click();
  await page.locator('.order-card').waitFor();

  // Un răspuns vechi nu poate suprascrie o căutare mai recentă sau lista altui cont.
  async function delayedHistory(search) {
    let received, release, delivered;
    let intercepted = false;
    const ready = new Promise((resolve) => { received = resolve; });
    const gate = new Promise((resolve) => { release = resolve; });
    const done = new Promise((resolve) => { delivered = resolve; });
    const handler = async (route) => {
      if (intercepted || new URL(route.request().url()).searchParams.get('q') !== search) return route.fallback();
      intercepted = true;
      const response = await route.fetch();
      assert.equal(response.status(), 200);
      received();
      await gate;
      await route.fulfill({ response }).catch(() => {});
      delivered();
    };
    await page.route('**/RewardHub/api/orders?**', handler);
    await orderSearch.fill(search);
    await page.getByRole('button', { name: 'Aplică filtrele', exact: true }).click();
    await ready;
    return async () => { release(); await done; await page.unroute('**/RewardHub/api/orders?**', handler); };
  }
  const releaseOldSearch = await delayedHistory('căutare întârziată fără rezultat');
  await orderSearch.fill('Template CV');
  await page.getByRole('button', { name: 'Aplică filtrele', exact: true }).click();
  await page.locator('.order-card').waitFor();
  await releaseOldSearch();
  assert.equal(await page.locator('.order-card').count(), 1);
  const originalOrderSession = await fixtureSession(page);
  const releaseOldAccount = await delayedHistory(orderId);
  const orderActor = await context.newPage();
  await orderActor.goto(origin + '/offline.html');
  await switchFixture(orderActor, alternateSession);
  await page.getByRole('heading', { name: 'Nicio comandă nu corespunde filtrelor', exact: true }).waitFor();
  await releaseOldAccount();
  assert.equal(await page.locator('.order-card').count(), 0);
  assert.ok(!(await orderResults.textContent()).includes(orderId));
  await switchFixture(orderActor, originalOrderSession);
  await page.locator('.order-card').waitFor();
  await orderActor.close();
  await page.locator('form [data-orders-reset]').click();
  await page.locator('.order-card').waitFor();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'test-results/browser/orders-mobile.png', fullPage: true });
  await page.locator('[data-order-details]').click();
  await page.locator('.voucher code').waitFor();
  assert.equal(await page.locator('.voucher code').textContent(), voucher);

  // Comandă fizică reală în baza izolată: confirmarea și răspunsul anulării
  // trebuie să dispară când sesiunea proprietarului nu mai este activă.
  const ownerAuth = JSON.parse(originalOrderSession);
  const fixtureAdmin = JSON.parse(alternateSession);
  const ownerHeaders = { Authorization: `Bearer ${ownerAuth.token}` };
  const credited = await context.request.post(origin + `/RewardHub/api/admin/users/${ownerAuth.user.id}/points`, {
    headers: { Authorization: `Bearer ${fixtureAdmin.token}` },
    data: { amount: 1000, reason: 'Sold sintetic pentru verificarea izolării anulării' },
  });
  assert.equal(credited.status(), 200);
  assert.equal((await context.request.post(origin + '/RewardHub/api/cart/items', {
    headers: ownerHeaders, data: { rewardId: 'rew-sticker', quantity: 1 },
  })).status(), 200);
  const privateAddress = 'Strada Sintetică nr. 13';
  const physicalResponse = await context.request.post(origin + '/RewardHub/api/checkout', {
    headers: { ...ownerHeaders, 'Idempotency-Key': `browser-cancel-race-${Date.now()}` },
    data: { shipping: { name: 'Client Browser Sintetic', phone: '0722123456', address: privateAddress,
      city: 'Cluj-Napoca', county: 'cluj', postalCode: '400001' } },
  });
  assert.equal(physicalResponse.status(), 200);
  const physical = await physicalResponse.json();
  assert.equal(physical.order.canCancel, true);
  await page.goto(origin + `/comenzi/${physical.order.id}`);
  await page.getByRole('button', { name: 'Anulează comanda', exact: true }).waitFor();
  assert.ok((await page.locator('#main').textContent()).includes(privateAddress));
  const cancelActor = await context.newPage();
  await cancelActor.goto(origin + '/offline.html');
  let cancelRequests = 0;
  const cancelPath = `/orders/${physical.order.id}/cancel`;
  const watchCancellation = (request) => { if (request.method() === 'POST' && request.url().endsWith(cancelPath)) cancelRequests++; };
  page.on('request', watchCancellation);
  await page.getByRole('button', { name: 'Anulează comanda', exact: true }).click();
  await page.getByRole('dialog').getByRole('heading', { name: 'Anulezi comanda?', exact: true }).waitFor();
  await switchFixture(cancelActor, alternateSession);
  await page.getByRole('heading', { name: 'Comanda nu a fost găsită', exact: true }).waitFor();
  assert.equal(await page.getByRole('dialog').count(), 0, 'account switch dismisses order confirmation');
  assert.equal(cancelRequests, 0);
  await switchFixture(cancelActor, originalOrderSession);
  await page.getByRole('button', { name: 'Anulează comanda', exact: true }).waitFor();
  let cancelled, releaseCancellation, cancellationDelivered;
  const cancellationReady = new Promise((resolve) => { cancelled = resolve; });
  const cancellationGate = new Promise((resolve) => { releaseCancellation = resolve; });
  const cancellationDone = new Promise((resolve) => { cancellationDelivered = resolve; });
  const cancelHandler = async (route) => {
    const response = await route.fetch();
    assert.equal(response.status(), 200);
    cancelled(await response.json());
    await cancellationGate;
    await route.fulfill({ response }).catch(() => {});
    cancellationDelivered();
  };
  await page.route('**/RewardHub/api' + cancelPath, cancelHandler);
  await page.getByRole('button', { name: 'Anulează comanda', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Da, anulează', exact: true }).click();
  assert.equal((await cancellationReady).status, 'CANCELLED');
  await switchFixture(cancelActor, alternateSession);
  await page.getByRole('heading', { name: 'Comanda nu a fost găsită', exact: true }).waitFor();
  releaseCancellation();
  await cancellationDone;
  await page.unroute('**/RewardHub/api' + cancelPath, cancelHandler);
  assert.ok(!(await page.locator('#main').textContent()).includes(privateAddress));
  assert.equal(await page.getByRole('heading', { name: 'Comanda nu a fost găsită', exact: true }).count(), 1);
  assert.equal(cancelRequests, 1, 'only the confirmed request was sent');
  page.off('request', watchCancellation);
  await switchFixture(cancelActor, originalOrderSession);
  await page.getByRole('heading', { name: physical.order.id, exact: true }).waitFor();
  assert.equal(await page.locator('[data-cancel]').count(), 0);
  const refunded = await context.request.get(origin + '/RewardHub/api/user/me', { headers: ownerHeaders });
  assert.equal((await refunded.json()).activityPoints, physical.newBalance + physical.order.total);

  const repeatPath = `/cart/repeat-order/${physical.order.id}`;
  await page.locator('[data-repeat]').click();
  await page.getByRole('dialog').getByRole('heading', { name: 'Adaugă din nou în coș', exact: true }).waitFor();
  await switchFixture(cancelActor, alternateSession);
  await page.getByRole('heading', { name: 'Comanda nu a fost găsită', exact: true }).waitFor();
  assert.equal(await page.getByRole('dialog').count(), 0, 'account switch closes the repeat preview');
  assert.equal((await (await context.request.get(origin + '/RewardHub/api/cart', { headers: ownerHeaders })).json()).lines.length, 0);
  await switchFixture(cancelActor, originalOrderSession);
  await page.locator('[data-repeat]').waitFor();
  const planRequest = page.waitForResponse((response) => response.url().endsWith(repeatPath) && response.request().method() === 'GET');
  await page.locator('[data-repeat]').click();
  const initialRepeat = await (await planRequest).json();
  assert.equal(initialRepeat.canAdd, true);
  const stockBeforeRepeat = initialRepeat.quote.lines.find((line) => line.rewardId === 'rew-sticker').stockCount;
  const repeatDialog = page.getByRole('dialog');
  await repeatDialog.getByRole('heading', { name: 'Adaugă din nou în coș', exact: true }).waitFor();
  const beforeRepeatBalance = (await (await context.request.get(origin + '/RewardHub/api/user/me', { headers: ownerHeaders })).json()).activityPoints;
  const beforeRepeatOrders = (await (await context.request.get(origin + '/RewardHub/api/orders', { headers: ownerHeaders })).json()).totalItems;
  assert.equal((await context.request.post(origin + '/RewardHub/api/cart/items', {
    headers: ownerHeaders, data: { rewardId: 'rew-templatecv', quantity: 1 },
  })).status(), 200);
  const staleRepeat = page.waitForResponse((response) => response.url().endsWith(repeatPath) && response.request().method() === 'POST');
  await repeatDialog.getByRole('button', { name: 'Adaugă în coș', exact: true }).click();
  assert.equal((await staleRepeat).status(), 409);
  await repeatDialog.getByRole('alert').filter({ hasText: 'Coșul, prețurile sau disponibilitatea s-au schimbat.' }).waitFor();
  assert.ok((await repeatDialog.textContent()).includes('Template CV'));
  for (const width of [320, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    await noOverflow(page, `repeat preview at ${width}`);
    const fits = await repeatDialog.locator('.modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth);
    if (!fits) {
      await page.screenshot({ path: 'test-results/browser/repeat-overflow.png' });
      console.error(await repeatDialog.locator('.modal-body').evaluate((body) => [...body.querySelectorAll('*')]
        .filter((node) => node.getBoundingClientRect().right > body.getBoundingClientRect().right)
        .map((node) => ({ tag: node.tagName, class: node.className, text: node.textContent.slice(0, 70) }))));
    }
    assert.ok(fits, `repeat dialog body fits at ${width}`);
  }
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'test-results/browser/repeat-order-mobile.png' });

  // O schimbare de stoc invalidează confirmarea și afișează o previzualizare blocată.
  const stockHeaders = { Authorization: `Bearer ${fixtureAdmin.token}` };
  assert.equal((await context.request.post(origin + '/RewardHub/api/admin/rewards/rew-sticker/stock', {
    headers: stockHeaders, data: { delta: -stockBeforeRepeat, reason: 'Stoc sintetic pentru verificarea repetării' },
  })).status(), 200);
  const unavailable = page.waitForResponse((response) => response.url().endsWith(repeatPath) && response.request().method() === 'POST');
  await repeatDialog.getByRole('button', { name: 'Adaugă în coș', exact: true }).click();
  assert.equal((await unavailable).status(), 409);
  await repeatDialog.getByRole('alert').filter({ hasText: 'Comanda nu poate fi repetată integral.' }).waitFor();
  assert.equal(await repeatDialog.getByRole('button', { name: 'Adaugă în coș', exact: true }).isDisabled(), true);
  await repeatDialog.getByRole('button', { name: 'Închide', exact: true }).click();
  assert.equal((await context.request.post(origin + '/RewardHub/api/admin/rewards/rew-sticker/stock', {
    headers: stockHeaders, data: { delta: stockBeforeRepeat, reason: 'Restaurare stoc sintetic după verificare' },
  })).status(), 200);
  await page.locator('[data-repeat]').click();
  await repeatDialog.getByRole('button', { name: 'Adaugă în coș', exact: true }).waitFor();
  const repeated = page.waitForResponse((response) => response.url().endsWith(repeatPath) && response.request().method() === 'POST');
  await repeatDialog.getByRole('button', { name: 'Adaugă în coș', exact: true }).click();
  assert.equal((await repeated).status(), 200);
  await page.waitForURL(origin + '/cos');
  await page.getByRole('heading', { name: 'Coșul tău', exact: true }).waitFor();
  const repeatedCart = await (await context.request.get(origin + '/RewardHub/api/cart', { headers: ownerHeaders })).json();
  assert.equal(repeatedCart.lines.length, 2);
  assert.equal(repeatedCart.lines.find((line) => line.rewardId === 'rew-templatecv').quantity, 1);
  assert.equal(repeatedCart.lines.find((line) => line.rewardId === 'rew-sticker').quantity, 1);
  assert.equal(repeatedCart.lines.find((line) => line.rewardId === 'rew-sticker').stockCount, stockBeforeRepeat);
  assert.equal((await (await context.request.get(origin + '/RewardHub/api/user/me', { headers: ownerHeaders })).json()).activityPoints, beforeRepeatBalance);
  assert.equal((await (await context.request.get(origin + '/RewardHub/api/orders', { headers: ownerHeaders })).json()).totalItems, beforeRepeatOrders);
  await cancelActor.close();

  await page.locator('.site-footer a[href="/activitati"]').click();
  const claim = page.locator('[data-claim]');
  await claim.waitFor();
  await claim.click();
  await page.waitForFunction(() => !document.querySelector('[data-claim]') || document.querySelector('[data-claim]').disabled);

  const sessionToken = JSON.parse(await fixtureSession(page)).token;
  const secondLogin = await context.request.post(origin + '/RewardHub/api/auth/login', {
    data: { email, password: 'Parola-Release-123' },
  });
  assert.equal(secondLogin.status(), 200);
  const secondSession = (await secondLogin.json()).token;
  await openSettings(page);
  assert.equal(await page.locator('[data-revoke-session]').count(), 1);
  for (const width of [320, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    await noOverflow(page, `session settings at ${width}`);
  }
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'test-results/browser/sessions-mobile.png', fullPage: true });
  await page.locator('[data-revoke-session]').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Deconectează', exact: true }).click();
  await page.waitForFunction(() => document.querySelectorAll('[data-revoke-session]').length === 0);
  assert.equal((await context.request.get(origin + '/RewardHub/api/user/me', {
    headers: { Authorization: `Bearer ${secondSession}` },
  })).status(), 401);

  await page.getByRole('link', { name: 'Preferințe de notificare', exact: true }).click();
  const salesAlert = page.getByRole('checkbox', { name: /Reduceri la favorite/ });
  const progressAlert = page.getByRole('checkbox', { name: /Progres și realizări/ });
  await salesAlert.waitFor();
  await salesAlert.uncheck();
  await progressAlert.uncheck();
  const readAll = page.locator('[data-all-read]');
  if (await readAll.isVisible()) {
    const read = page.waitForResponse((r) => r.url().endsWith('/notifications/read-all'));
    await readAll.click();
    assert.equal((await read).status(), 200);
    assert.equal(await salesAlert.isChecked(), false, 'feed updates preserve unsaved preferences');
  }
  await page.getByRole('button', { name: 'Salvează preferințele', exact: true }).click();
  await page.getByRole('status').filter({ hasText: 'Preferințele au fost salvate.' }).waitFor();
  await page.reload();
  await salesAlert.waitFor();
  assert.equal(await salesAlert.isChecked(), false);
  assert.equal(await progressAlert.isChecked(), false);
  assert.equal(await page.getByRole('checkbox', { name: /Reveniri în stoc/ }).isChecked(), true);
  for (const width of [320, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    await noOverflow(page, `notification preferences at ${width}`);
  }
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'test-results/browser/notifications-mobile.png', fullPage: true });

  const adminContext = await browser.newContext({ viewport: { width: 390, height: 844 }, reducedMotion: 'reduce', timezoneId: 'America/New_York' });
  await paceApi(adminContext);
  const admin = await adminContext.newPage();
  observe(admin);
  await admin.goto(origin + '/autentificare');
  await admin.getByLabel('Email').fill('admin@rewardhub.test');
  await admin.getByLabel('Parolă', { exact: true }).fill('Parola-Release-123');
  await admin.getByRole('button', { name: 'Intră în cont', exact: true }).click();
  await admin.getByRole('heading', { name: 'Verificare în doi pași' }).waitFor();
  await noOverflow(admin, 'admin MFA login step');
  await admin.getByLabel('Cod de verificare').fill('000000');
  await admin.getByRole('button', { name: 'Verifică și intră', exact: true }).click();
  await admin.locator('[data-mfa] .form-error').getByText('Codul nu este valid').waitFor();
  await admin.getByLabel('Cod de verificare').fill(await freshTotp(adminMfa.secret));
  await admin.getByRole('button', { name: 'Verifică și intră', exact: true }).click();
  await admin.waitForURL(origin + '/');
  await admin.goto(origin + '/admin');
  await admin.locator('.admin-main h1').waitFor();
  await admin.locator('[data-ledger-health]').waitFor();
  await admin.locator('.admin-nav').getByRole('link', { name: 'Anunțuri', exact: true }).click();
  const announcement = admin.locator('[data-ann-form]');
  await announcement.waitFor();
  await announcement.locator('[name="title"]').fill('Anunț sintetic din browser');
  await announcement.locator('[name="body"]').fill('Verificarea operatorului.');
  await announcement.locator('[name="link"]').fill('#/trasee');
  for (const width of [320, 390, 768, 1440]) {
    await admin.setViewportSize({ width, height: 844 });
    await noOverflow(admin, `announcement editor at ${width}`);
  }
  await admin.setViewportSize({ width: 390, height: 844 });
  const previewResponse = admin.waitForResponse((response) => response.url().endsWith('/admin/announcements/preview'));
  await announcement.getByRole('button', { name: 'Previzualizează destinatarii' }).click();
  const preview = await previewResponse;
  assert.equal(preview.status(), 200);
  const previewData = await preview.json();
  assert.ok(previewData.recipients > 0);
  const announcementDialog = admin.getByRole('dialog');
  await announcementDialog.getByRole('heading', { name: /Trimiți anunțul către/ }).waitFor();
  await noOverflow(admin, 'announcement confirmation');
  const sentResponse = admin.waitForResponse((response) => response.url().endsWith('/admin/announcements') && response.request().method() === 'POST');
  await announcementDialog.getByRole('button', { name: 'Trimite anunțul' }).click();
  const sent = await sentResponse;
  assert.equal(sent.status(), 200);
  assert.equal((await sent.json()).recipients, previewData.recipients);
  await admin.locator('[data-ann-history]').getByText('Anunț sintetic din browser', { exact: true }).waitFor();

  await admin.locator('.admin-nav').getByRole('link', { name: 'Comenzi', exact: true }).click();
  const exported = admin.waitForEvent('download');
  await admin.getByRole('button', { name: 'Descarcă CSV' }).click();
  const csvDownload = await exported;
  assert.match(csvDownload.suggestedFilename(), /^comenzi-rewardhub-.*\.csv$/);
  const ordersCsv = await readFile(await csvDownload.path(), 'utf8');
  assert.ok(ordersCsv.startsWith('\uFEFF"ID comanda"'));
  assert.match(ordersCsv, /"Total AP"/);
  for (const section of ['orders', 'users', 'rewards', 'audit']) {
    await admin.locator(`.admin-nav a[href="/admin/${section}"]`).click();
    await admin.locator('.admin-main h1').waitFor();
    if (['orders', 'users'].includes(section)) {
      await admin.locator('.admin-item a').first().click();
      await admin.getByRole('link', { name: section === 'orders' ? 'Înapoi la comenzi' : 'Înapoi la membri' }).waitFor();
    }
    await noOverflow(admin, `admin ${section}`);
  }

  // Întrebări și răspunsuri: membrul întreabă, echipa răspunde oficial din Moderare, membrul votează și raportează.
  const qaText = `Se poate personaliza agenda cu numele meu? (${Date.now().toString(36)})`;
  const qaAnswer = 'Da, numele se tipărește pe copertă la cerere.';
  await page.goto(origin + '/produs/rew-agenda#intrebari');
  const qaSection = page.locator('#intrebari');
  await qaSection.getByLabel(/Ai o întrebare/).waitFor();
  assert.ok(await page.evaluate(() => {
    const box = document.getElementById('intrebari').getBoundingClientRect();
    return box.top < innerHeight && box.bottom > 0;
  }), 'the #intrebari anchor scrolls to the Q&A section');
  await qaSection.getByLabel(/Ai o întrebare/).fill('Scurt?');
  await qaSection.getByRole('button', { name: 'Întreabă', exact: true }).click();
  await qaSection.locator('[data-qa-error]').getByText('cel puțin 10 caractere').waitFor();
  await qaSection.getByLabel(/Ai o întrebare/).fill(qaText);
  await qaSection.getByRole('button', { name: 'Întreabă', exact: true }).click();
  const myQuestion = qaSection.locator('.qa', { hasText: qaText });
  await myQuestion.getByRole('button', { name: 'Șterge întrebarea', exact: true }).waitFor();
  assert.equal(await qaSection.getByLabel(/Ai o întrebare/).inputValue(), '');
  assert.equal(await myQuestion.getByRole('button', { name: 'Răspunde', exact: true }).count(), 0, 'members cannot answer their own question');

  await admin.locator('.admin-nav a[href="/admin/moderation"]').click();
  const pendingQuestion = admin.locator('.admin-item', { hasText: qaText });
  await pendingQuestion.getByPlaceholder('Răspunsul oficial al echipei').fill(qaAnswer);
  const officialAnswer = admin.waitForResponse((r) => /\/questions\/[^/]+\/answers$/.test(new URL(r.url()).pathname) && r.request().method() === 'POST');
  await pendingQuestion.getByRole('button', { name: 'Răspunde oficial', exact: true }).click();
  assert.equal((await officialAnswer).status(), 201);
  await pendingQuestion.waitFor({ state: 'detached' });
  await noOverflow(admin, 'admin moderation');

  await page.reload();
  const official = myQuestion.locator('.qa-a.is-official', { hasText: qaAnswer });
  await official.getByText('Răspuns oficial', { exact: true }).waitFor();
  await official.getByRole('button', { name: /^Util/ }).click();
  await official.locator('[data-qa-helpful][aria-pressed="true"]').waitFor();
  await official.getByRole('button', { name: 'Raportează', exact: true }).click();
  await page.getByRole('dialog').getByRole('heading', { name: 'Raportează răspunsul', exact: true }).waitFor();
  await page.getByRole('dialog').getByRole('button', { name: 'Trimite raportul', exact: true }).click();
  await official.locator('[data-qa-report-a]:disabled').waitFor();
  await page.setViewportSize({ width: 320, height: 760 });
  await noOverflow(page, 'product Q&A at 320px');
  await myQuestion.screenshot({ path: 'test-results/browser/qa-mobile.png' });
  await page.setViewportSize({ width: 390, height: 844 });

  await admin.goto(origin + '/admin/moderation?tab=raportate');
  await admin.getByRole('tab', { name: /Raportate/, selected: true }).waitFor();
  const reportedAnswer = admin.locator('.admin-item', { hasText: qaAnswer });
  await reportedAnswer.getByText('Motive: Spam sau reclamă').waitFor();
  await reportedAnswer.getByRole('button', { name: 'E în regulă', exact: true }).click();
  await reportedAnswer.waitFor({ state: 'detached' });
  await admin.getByRole('tab', { name: /Propuneri/ }).click();
  await admin.getByRole('tab', { name: /Propuneri/, selected: true }).waitFor();
  await admin.waitForURL(/\/admin\/moderation\?tab=propuneri$/);

  await page.reload();
  await myQuestion.getByRole('button', { name: 'Șterge întrebarea', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Șterge', exact: true }).click();
  await myQuestion.waitFor({ state: 'detached' });

  await admin.locator('.admin-nav a[href="/admin/rewards"]').click();
  await admin.getByRole('link', { name: 'Produs nou', exact: true }).click();
  const catalogForm = admin.locator('[data-product-editor]');
  await catalogForm.getByLabel('Nume produs', { exact: true }).fill('Produs Browser Catalog');
  await catalogForm.getByLabel('Descriere scurtă', { exact: true }).fill('Descriere pentru produsul de browser.');
  await catalogForm.getByLabel('Descriere completă', { exact: true }).fill('Detalii complete pentru produsul sintetic de browser.');
  await catalogForm.getByLabel('Preț în AP', { exact: true }).fill('333');
  await catalogForm.getByLabel('Categoria', { exact: true }).fill('Digital');
  await catalogForm.getByLabel('Stoc inițial', { exact: true }).fill('3');
  await catalogForm.getByLabel('Limită per comandă', { exact: true }).fill('2');
  await catalogForm.getByLabel('Nivel minim', { exact: true }).selectOption('GOLD');
  await catalogForm.getByLabel('Imagine din bibliotecă', { exact: true }).selectOption('images/products/cv.svg');
  await catalogForm.getByRole('checkbox', { name: 'Marchează ca nou', exact: true }).check();
  assert.equal(await catalogForm.getByRole('checkbox', { name: 'Produs activ în magazin', exact: true }).isChecked(), false);
  await admin.locator('[data-product-preview]').getByRole('heading', { name: 'Produs Browser Catalog', exact: true }).waitFor();
  for (const width of [320, 390, 768, 1440]) {
    await admin.setViewportSize({ width, height: 844 });
    await noOverflow(admin, `catalog creator at ${width}`);
  }
  await admin.setViewportSize({ width: 390, height: 844 });
  await admin.screenshot({ path: 'test-results/browser/catalog-editor-mobile.png', fullPage: true });
  const createdProduct = admin.waitForResponse((response) => new URL(response.url()).pathname.endsWith('/admin/rewards') && response.request().method() === 'POST');
  await catalogForm.getByRole('button', { name: 'Creează produsul', exact: true }).click();
  const createdProductResponse = await createdProduct;
  assert.equal(createdProductResponse.status(), 201);
  const catalogProduct = await createdProductResponse.json();
  const catalogId = catalogProduct.id;
  await admin.locator('[data-catalog-stock]').waitFor();
  const catalogSession = await fixtureSession(admin);
  const catalogHeaders = { Authorization: `Bearer ${JSON.parse(catalogSession).token}` };
  assert.equal((await context.request.get(origin + `/RewardHub/api/rewards/${catalogId}`)).status(), 404);
  async function saveCatalogProduct() {
    const written = admin.waitForResponse((response) => response.url().endsWith('/admin/rewards/' + catalogId) && response.request().method() === 'PUT');
    const reread = admin.waitForResponse((response) => response.url().endsWith('/admin/rewards/' + catalogId) && response.request().method() === 'GET');
    await catalogForm.getByRole('button', { name: 'Salvează produsul', exact: true }).click();
    const response = await written;
    assert.equal(response.status(), 200);
    assert.ok(!Object.hasOwn(response.request().postDataJSON(), 'stockCount'), 'metadata edits never overwrite live stock');
    await reread;
    await admin.locator('[data-catalog-stock]').waitFor();
    return response.json();
  }
  await catalogForm.getByLabel('Preț în AP', { exact: true }).fill('444');
  await catalogForm.getByRole('checkbox', { name: 'Produs activ în magazin', exact: true }).check();
  await catalogForm.getByRole('checkbox', { name: 'Marchează ca nou', exact: true }).uncheck();
  await catalogForm.getByLabel('Nivel minim', { exact: true }).selectOption('');
  await catalogForm.getByLabel('Imagine din bibliotecă', { exact: true }).selectOption('images/products/agenda.svg');
  await saveCatalogProduct();
  const publicCatalogProduct = await (await context.request.get(origin + `/RewardHub/api/rewards/${catalogId}`)).json();
  assert.equal(publicCatalogProduct.reward.price, 444);
  assert.equal(publicCatalogProduct.reward.image, 'images/products/agenda.svg');

  // O cumpărare reală în timpul editării nu trebuie să fie anulată de salvarea metadatelor.
  await catalogForm.getByLabel('Descriere scurtă', { exact: true }).fill('Descriere salvată după o cumpărare concurentă.');
  const catalogBuyerResponse = await context.request.post(origin + '/RewardHub/api/auth/register', {
    data: { email: `catalog-${Date.now()}@rewardhub.test`, name: 'Client Catalog', password: 'Parola-Release-123' },
  });
  assert.equal(catalogBuyerResponse.status(), 200);
  const unverifiedBuyer = await catalogBuyerResponse.json();
  const buyerLink = new URL(await identityLink(unverifiedBuyer.user.email));
  await apiCall('/auth/email/verify', { body: { token: buyerLink.hash.substring('#token='.length), password: 'Parola-Release-123' } });
  const catalogBuyer = await apiCall('/auth/login', { body: { email: unverifiedBuyer.user.email, password: 'Parola-Release-123' } });
  const buyerHeaders = { Authorization: `Bearer ${catalogBuyer.token}` };
  assert.equal((await context.request.post(origin + '/RewardHub/api/cart/items', { headers: buyerHeaders, data: { rewardId: catalogId, quantity: 1 } })).status(), 200);
  assert.equal((await context.request.post(origin + '/RewardHub/api/checkout', { headers: { ...buyerHeaders, 'Idempotency-Key': `catalog-purchase-${Date.now()}` }, data: {} })).status(), 200);
  assert.equal((await saveCatalogProduct()).stockCount, 2);
  await admin.locator('[data-stock-current]').filter({ hasText: '2' }).waitFor();

  await catalogForm.getByLabel('Preț în AP', { exact: true }).fill('600');
  const currentCatalogEditor = await (await adminContext.request.get(origin + `/RewardHub/api/admin/rewards/${catalogId}`, { headers: catalogHeaders })).json();
  assert.equal((await adminContext.request.put(origin + `/RewardHub/api/admin/rewards/${catalogId}`, {
    headers: catalogHeaders, data: { version: currentCatalogEditor.version, price: 555 },
  })).status(), 200);
  const conflictedSave = admin.waitForResponse((response) => response.url().endsWith('/admin/rewards/' + catalogId) && response.request().method() === 'PUT');
  await catalogForm.getByRole('button', { name: 'Salvează produsul', exact: true }).click();
  assert.equal((await conflictedSave).status(), 409);
  await admin.locator('[data-editor-error]').getByRole('alert').waitFor();
  assert.equal(await catalogForm.getByLabel('Preț în AP', { exact: true }).inputValue(), '600');
  assert.equal(await catalogForm.getByRole('button', { name: 'Salvează produsul', exact: true }).isDisabled(), true);
  await catalogForm.getByRole('button', { name: 'Încarcă produsul actual', exact: true }).click();
  await admin.getByRole('dialog').getByRole('button', { name: 'Renunță la modificări', exact: true }).click();
  await admin.waitForFunction(() => document.querySelector('[data-product-editor] [name="price"]')?.value === '555');

  await catalogForm.getByLabel('Descriere scurtă', { exact: true }).fill('Modificare nesalvată păstrată la ajustarea stocului.');
  const catalogStock = admin.locator('[data-catalog-stock]');
  await catalogStock.getByLabel('Diferență stoc', { exact: true }).fill('2');
  await catalogStock.getByLabel('Motiv ajustare', { exact: true }).fill('Lot sintetic pentru catalog');
  await catalogStock.getByRole('button', { name: 'Ajustează stocul', exact: true }).click();
  await admin.getByRole('dialog').getByRole('button', { name: 'Confirmă ajustarea', exact: true }).click();
  await admin.waitForFunction(() => document.querySelector('[data-stock-current]')?.textContent === '4');
  assert.equal(await catalogForm.getByLabel('Descriere scurtă', { exact: true }).inputValue(), 'Modificare nesalvată păstrată la ajustarea stocului.');
  await saveCatalogProduct();
  await catalogForm.getByRole('checkbox', { name: 'Produs activ în magazin', exact: true }).uncheck();
  await saveCatalogProduct();
  assert.equal((await context.request.get(origin + `/RewardHub/api/rewards/${catalogId}`)).status(), 404);

  // Schimbarea contului elimină și formularul administrativ, și confirmarea veche.
  await catalogForm.getByLabel('Nume produs', { exact: true }).fill('Ciornă administrativă nesalvată');
  await catalogStock.getByLabel('Diferență stoc', { exact: true }).fill('1');
  await catalogStock.getByLabel('Motiv ajustare', { exact: true }).fill('Cerere care nu trebuie trimisă');
  await catalogStock.getByRole('button', { name: 'Ajustează stocul', exact: true }).click();
  await admin.getByRole('dialog').getByRole('heading', { name: 'Confirmi ajustarea stocului?', exact: true }).waitFor();
  const ordinaryCatalogSession = await fixtureSession(page);
  const catalogActor = await adminContext.newPage();
  await catalogActor.goto(origin + '/offline.html');
  await switchFixture(catalogActor, ordinaryCatalogSession);
  await admin.waitForURL(origin + '/profil');
  assert.equal(await admin.getByRole('dialog').count(), 0);
  assert.ok(!(await admin.locator('#main').textContent()).includes('Ciornă administrativă nesalvată'));
  assert.equal((await (await adminContext.request.get(origin + `/RewardHub/api/admin/rewards/${catalogId}`, { headers: catalogHeaders })).json()).product.stockCount, 4);
  await switchFixture(catalogActor, catalogSession);
  await catalogActor.close();
  await admin.goto(origin + '/admin/rewards');
  await admin.getByRole('searchbox', { name: 'Caută produse', exact: true }).fill('Produs Browser Catalog');
  await admin.getByLabel('Vizibilitate', { exact: true }).selectOption('INACTIVE');
  await admin.getByRole('button', { name: 'Filtrează', exact: true }).click();
  assert.equal(await admin.locator('.admin-catalog-item').count(), 1);
  await noOverflow(admin, 'catalog filters');

  // Promoțiile folosesc catalog sintetic, cumpărări reale și confirmări legate de sesiunea admin.
  const promotionProduct = await (await adminContext.request.get(origin + `/RewardHub/api/admin/rewards/${catalogId}`, { headers: catalogHeaders })).json();
  assert.equal((await adminContext.request.put(origin + `/RewardHub/api/admin/rewards/${catalogId}`, { headers: catalogHeaders, data: { version: promotionProduct.version, active: true } })).status(), 200);
  await admin.goto(origin + '/admin/deals');
  await admin.getByRole('link', { name: 'Ofertă nouă', exact: true }).click();
  let promotionForm = admin.locator('[data-promotion-editor]');
  await promotionForm.getByLabel('Produs', { exact: true }).selectOption(catalogId);
  await promotionForm.getByLabel('Reducere procentuală', { exact: true }).fill('20');
  await promotionForm.getByLabel('Cantitate în ofertă', { exact: true }).fill('3');
  await promotionForm.getByLabel('Limită per membru', { exact: true }).fill('1');
  const offerEnd = promotionLocalTime(new Date(Date.now() + 2 * 3600000).toISOString());
  await promotionForm.getByLabel('Se încheie la', { exact: true }).fill(offerEnd);
  await admin.locator('[data-promotion-preview] .ap').filter({ hasText: '444' }).waitFor();
  for (const width of [320, 390, 768, 1440]) { await admin.setViewportSize({ width, height: 844 }); await noOverflow(admin, `offer editor at ${width}`); }
  const offerCreated = admin.waitForResponse((response) => response.url().endsWith('/admin/flash-deals') && response.request().method() === 'POST');
  await promotionForm.getByRole('button', { name: 'Creează oferta', exact: true }).click();
  const offerResponse = await offerCreated;
  assert.equal(offerResponse.status(), 201);
  const offer = await offerResponse.json();
  assert.equal(Date.parse(offer.endsAt), Date.parse(promotionInstant(offerEnd)));
  await admin.locator(`[data-end-deal="${offer.id}"]`).click();
  await admin.getByRole('dialog').getByRole('button', { name: 'Confirmă', exact: true }).click();
  await admin.getByRole('link', { name: 'Ofertă nouă', exact: true }).waitFor();
  await admin.locator('.promotion-item').filter({ hasText: 'Produs Browser Catalog' }).getByText('Încheiate', { exact: true }).waitFor();

  // Programare în viitor și anulare fără cerere rămasă după schimbarea contului.
  await admin.getByRole('link', { name: 'Ofertă nouă', exact: true }).click();
  await promotionForm.getByLabel('Produs', { exact: true }).selectOption(catalogId);
  await promotionForm.getByRole('checkbox', { name: 'Începe imediat', exact: true }).uncheck();
  await promotionForm.getByLabel('Începe la', { exact: true }).fill(promotionLocalTime(new Date(Date.now() + 86400000).toISOString()));
  await promotionForm.getByLabel('Se încheie la', { exact: true }).fill(promotionLocalTime(new Date(Date.now() + 90000000).toISOString()));
  const scheduleCreated = admin.waitForResponse((response) => response.url().endsWith('/admin/flash-deals') && response.request().method() === 'POST');
  await promotionForm.getByRole('button', { name: 'Creează oferta', exact: true }).click();
  const scheduledResponse = await scheduleCreated;
  assert.equal(scheduledResponse.status(), 201);
  const scheduledOffer = await scheduledResponse.json();
  await admin.locator(`[data-end-deal="${scheduledOffer.id}"]`).click();
  await admin.getByRole('dialog').getByRole('heading', { name: 'Anulezi oferta programată?', exact: true }).waitFor();
  const promotionActor = await adminContext.newPage();
  await promotionActor.goto(origin + '/offline.html');
  await switchFixture(promotionActor, ordinaryCatalogSession);
  await admin.waitForURL(origin + '/profil');
  assert.equal(await admin.getByRole('dialog').count(), 0);
  assert.equal(await admin.locator('.admin').count(), 0);
  const retainedOffers = await (await adminContext.request.get(origin + '/RewardHub/api/admin/flash-deals', { headers: catalogHeaders })).json();
  assert.ok(retainedOffers.some((row) => row.id === scheduledOffer.id));
  await switchFixture(promotionActor, catalogSession);
  await promotionActor.close();
  await admin.goto(origin + '/admin/deals');
  await admin.locator(`[data-end-deal="${scheduledOffer.id}"]`).click();
  const cancelledOffer = admin.waitForResponse((response) => response.url().endsWith(`/admin/flash-deals/${scheduledOffer.id}/end`));
  await admin.getByRole('dialog').getByRole('button', { name: 'Confirmă', exact: true }).click();
  assert.equal((await cancelledOffer).status(), 200);
  await admin.waitForFunction((id) => !document.querySelector(`[data-end-deal="${id}"]`), scheduledOffer.id);

  await admin.getByRole('link', { name: 'Coduri promo', exact: true }).click();
  await admin.getByRole('link', { name: 'Cod promo nou', exact: true }).click();
  const browserCode = `BROWSER${Date.now()}`;
  await promotionForm.getByLabel('Cod promo', { exact: true }).fill(browserCode.toLowerCase());
  await promotionForm.getByLabel('Descriere internă', { exact: true }).fill('Campanie sintetică în browser');
  await promotionForm.getByLabel('Valoarea reducerii', { exact: true }).fill('25');
  await promotionForm.getByLabel('Plafon reducere în AP (0 = fără)', { exact: true }).fill('120');
  await promotionForm.getByLabel('Comandă minimă în AP', { exact: true }).fill('300');
  await promotionForm.getByLabel('Număr maxim de utilizări', { exact: true }).fill('3');
  await promotionForm.getByRole('checkbox', { name: 'Are dată de expirare', exact: true }).check();
  await promotionForm.getByLabel('Expiră la', { exact: true }).fill(promotionLocalTime(new Date(Date.now() + 86400000).toISOString()));
  assert.equal(await promotionForm.getByRole('checkbox', { name: 'Cod activ', exact: true }).isChecked(), false);
  await promotionForm.getByRole('checkbox', { name: 'Cod activ', exact: true }).check();
  const promoPreviewBox = admin.locator('[data-promotion-preview]');
  await promoPreviewBox.getByText('120 AP', { exact: true }).waitFor();
  await admin.getByLabel('Sumă de test în AP', { exact: true }).fill('200');
  await promoPreviewBox.getByText('Comanda minimă este 300 AP.', { exact: true }).waitFor();
  await admin.getByLabel('Sumă de test în AP', { exact: true }).fill('1000');
  for (const width of [320, 390, 768, 1440]) { await admin.setViewportSize({ width, height: 844 }); await noOverflow(admin, `promo editor at ${width}`); }
  await admin.setViewportSize({ width: 390, height: 844 });
  await admin.screenshot({ path: 'test-results/browser/promo-editor-mobile.png', fullPage: true });
  const promoCreated = admin.waitForResponse((response) => response.url().endsWith('/admin/promo-codes') && response.request().method() === 'POST');
  await promotionForm.getByRole('button', { name: 'Creează codul', exact: true }).click();
  const promoCreatedResponse = await promoCreated;
  assert.equal(promoCreatedResponse.status(), 201);
  const browserPromo = await promoCreatedResponse.json();
  assert.equal(browserPromo.code, browserCode);
  await promotionForm.getByRole('button', { name: 'Salvează codul', exact: true }).waitFor();
  assert.equal(await promotionForm.getByLabel('Cod promo', { exact: true }).getAttribute('readonly'), '');
  await promotionForm.getByLabel('Descriere internă', { exact: true }).fill('Ciornă păstrată după cumpărare');
  assert.equal((await context.request.post(origin + '/RewardHub/api/cart/items', { headers: buyerHeaders, data: { rewardId: catalogId, quantity: 1 } })).status(), 200);
  const discountedPurchase = await context.request.post(origin + '/RewardHub/api/checkout', { headers: { ...buyerHeaders, 'Idempotency-Key': `promo-purchase-${Date.now()}` }, data: { promoCode: browserCode } });
  assert.equal(discountedPurchase.status(), 200);
  assert.equal((await discountedPurchase.json()).order.promoDiscount, 120);
  async function saveBrowserPromo() {
    const written = admin.waitForResponse((response) => response.url().endsWith('/admin/promo-codes/' + browserPromo.id) && response.request().method() === 'PUT');
    const reread = admin.waitForResponse((response) => response.url().endsWith('/admin/promo-codes/' + browserPromo.id) && response.request().method() === 'GET');
    await promotionForm.getByRole('button', { name: 'Salvează codul', exact: true }).click();
    const response = await written;
    assert.equal(response.status(), 200);
    await reread;
    await promotionForm.getByRole('button', { name: 'Salvează codul', exact: true }).waitFor();
    return response.json();
  }
  assert.equal((await saveBrowserPromo()).currentUses, 1);
  await promotionForm.getByLabel('Valoarea reducerii', { exact: true }).fill('30');
  const currentPromo = await (await adminContext.request.get(origin + `/RewardHub/api/admin/promo-codes/${browserPromo.id}`, { headers: catalogHeaders })).json();
  assert.equal((await adminContext.request.put(origin + `/RewardHub/api/admin/promo-codes/${browserPromo.id}`, { headers: catalogHeaders, data: { version: currentPromo.version, description: 'Modificare concurentă externă' } })).status(), 200);
  const promoConflict = admin.waitForResponse((response) => response.url().endsWith('/admin/promo-codes/' + browserPromo.id) && response.request().method() === 'PUT');
  await promotionForm.getByRole('button', { name: 'Salvează codul', exact: true }).click();
  assert.equal((await promoConflict).status(), 409);
  await admin.locator('[data-promotion-error]').getByRole('alert').waitFor();
  assert.equal(await promotionForm.getByLabel('Valoarea reducerii', { exact: true }).inputValue(), '30');
  assert.equal(await promotionForm.getByRole('button', { name: 'Salvează codul', exact: true }).isDisabled(), true);
  await promotionForm.getByRole('button', { name: 'Încarcă codul actual', exact: true }).click();
  await admin.getByRole('dialog').getByRole('button', { name: 'Renunță la modificări', exact: true }).click();
  await admin.waitForFunction(() => document.querySelector('[data-promotion-editor] [name="description"]')?.value === 'Modificare concurentă externă');
  await promotionForm.getByLabel('Plafon reducere în AP (0 = fără)', { exact: true }).fill('0');
  await promotionForm.getByRole('checkbox', { name: 'Are dată de expirare', exact: true }).uncheck();
  const clearedPromo = await saveBrowserPromo();
  assert.equal(clearedPromo.expiresAt, null);
  assert.equal(clearedPromo.maxDiscount, null);
  assert.equal(clearedPromo.currentUses, 1);
  await promotionForm.getByLabel('Tip reducere', { exact: true }).selectOption('points');
  await promotionForm.getByLabel('Valoarea reducerii', { exact: true }).fill('50');
  await promotionForm.getByRole('checkbox', { name: 'Cod activ', exact: true }).uncheck();
  assert.equal((await saveBrowserPromo()).discountPoints, 50);
  await admin.getByRole('link', { name: 'Înapoi la coduri promo', exact: true }).click();
  await admin.getByRole('searchbox', { name: 'Caută coduri', exact: true }).fill(browserCode);
  await admin.getByLabel('Stare promoție', { exact: true }).selectOption('INACTIVE');
  await admin.getByRole('button', { name: 'Filtrează', exact: true }).click();
  assert.equal(await admin.locator('.promotion-item').count(), 1);
  await noOverflow(admin, 'promotion listing');
  await admin.reload();
  await admin.getByRole('searchbox', { name: 'Caută coduri', exact: true }).waitFor();
  assert.equal(await admin.getByRole('searchbox', { name: 'Caută coduri', exact: true }).inputValue(), browserCode);
  assert.equal(await admin.getByLabel('Stare promoție', { exact: true }).inputValue(), 'INACTIVE');
  assert.equal(await admin.locator('.promotion-item').count(), 1);
  await admin.getByRole('link', { name: `Editează ${browserCode}`, exact: true }).click();
  await promotionForm.getByLabel('Descriere internă', { exact: true }).fill('Ciornă promo privată care trebuie eliminată');
  await admin.getByRole('link', { name: 'Înapoi la coduri promo', exact: true }).click();
  await admin.getByRole('dialog').getByRole('button', { name: 'Continuă editarea', exact: true }).click();
  assert.equal(await promotionForm.getByLabel('Descriere internă', { exact: true }).inputValue(), 'Ciornă promo privată care trebuie eliminată');
  const promoActor = await adminContext.newPage();
  await promoActor.goto(origin + '/offline.html');
  await switchFixture(promoActor, ordinaryCatalogSession);
  await admin.waitForURL(origin + '/profil');
  assert.equal(await admin.locator('.admin').count(), 0);
  assert.ok(!(await admin.locator('#main').textContent()).includes('Ciornă promo privată care trebuie eliminată'));
  await switchFixture(promoActor, catalogSession);
  await promoActor.close();

  await page.goto(origin + '/magazin');
  await page.locator('.pcard').last().waitFor();
  await page.screenshot({ path: 'test-results/browser/mobile.png', fullPage: true });
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.screenshot({ path: 'test-results/browser/desktop.png', fullPage: true });
  const brokenImages = await page.locator('img').evaluateAll((images) => images.filter((img) => img.complete && img.naturalWidth === 0).map((img) => img.getAttribute('src')));
  assert.deepEqual(brokenImages, []);

  await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  await page.reload();
  await page.getByRole('heading', { name: 'Magazin', level: 1 }).waitFor();
  await context.setOffline(true);
  await page.goto(origin + '/magazin');
  await page.getByRole('heading', { name: 'RewardHub este offline' }).waitFor();
  await context.setOffline(false);
  await page.getByRole('link', { name: 'Încearcă din nou' }).click();
  await page.locator('h1').waitFor();
  await openSettings(page);
  await page.locator('[data-logout-all]').click();
  const rotated = page.waitForResponse((r) => r.url().endsWith('/auth/logout-all'));
  await page.getByRole('dialog').getByRole('button', { name: 'Deconectează', exact: true }).click();
  const rotatedResponse = await rotated;
  assert.equal(rotatedResponse.status(), 200);
  const rotatedAuth = await rotatedResponse.json();
  assert.equal(rotatedAuth.token, undefined);
  const rotatedToken = JSON.parse(await fixtureSession(page)).token;
  assert.notEqual(rotatedToken, sessionToken);
  await page.waitForFunction(() => localStorage.getItem('gt.session') === null);
  assert.ok(rotatedAuth.sessionId);
  assert.equal((await context.request.get(origin + '/RewardHub/api/user/me', {
    headers: { Authorization: `Bearer ${sessionToken}` },
  })).status(), 401);
  await page.getByRole('button', { name: 'Meniul contului', exact: true }).click();
  const failLogout = (route) => route.abort('connectionfailed');
  await page.route('**/RewardHub/api/auth/logout', failLogout);
  await page.locator('[data-logout]').click();
  await page.getByText('Deconectarea nu a fost confirmată. Verifică conexiunea și încearcă din nou.', { exact: true }).waitFor();
  assert.equal(JSON.parse(await fixtureSession(page)).token, rotatedToken);
  assert.equal(await page.getByRole('button', { name: 'Meniul contului', exact: true }).count(), 1);
  await page.unroute('**/RewardHub/api/auth/logout', failLogout);
  if (!(await page.locator('[data-logout]').isVisible())) {
    await page.getByRole('button', { name: 'Meniul contului', exact: true }).click();
  }
  const loggedOut = page.waitForResponse((r) => r.url().endsWith('/auth/logout'));
  await page.locator('[data-logout]').click();
  assert.equal((await loggedOut).status(), 200);
  await page.waitForFunction(() => localStorage.getItem('gt.session') === null);
  assert.equal((await context.request.get(origin + '/RewardHub/api/user/me', {
    headers: { Authorization: `Bearer ${rotatedToken}` },
  })).status(), 401);
  const mfaContext = await browser.newContext({ viewport: { width: 320, height: 760 }, reducedMotion: 'reduce' });
  await paceApi(mfaContext);
  const mfaPage = await mfaContext.newPage();
  observe(mfaPage);
  // Contul principal este deja deconectat; înscrierile noi ar depăși limita per IP a aplicației.
  const mfaEmail = email;
  const mfaRegistration = await apiCall('/auth/login', { body: { email: mfaEmail, password: 'Parola-Release-123' } });
  await mfaPage.goto(origin + '/offline.html');
  await switchFixture(mfaPage, mfaRegistration);
  await mfaPage.goto(origin + '/profil?tab=setari');
  const mfaPanel = mfaPage.locator('[data-mfa-panel]');
  await mfaPanel.getByLabel('Confirmă parola').fill('Parola-Release-123');
  await mfaPanel.getByRole('button', { name: 'Pornește configurarea' }).click();
  const userSecret = (await mfaPanel.locator('.secret-key').textContent()).replace(/\s/g, '');
  assert.match(userSecret, /^[A-Z2-7]{32}$/);
  assert.match(await mfaPanel.getByRole('link', { name: /Adaugă în aplicația/ }).getAttribute('href'), /^otpauth:\/\/totp\/RewardHub:/);
  await noOverflow(mfaPage, 'MFA setup at 320');
  await mfaPanel.getByLabel('Codul din aplicație').fill(await freshTotp(userSecret));
  await mfaPanel.getByRole('button', { name: 'Activează', exact: true }).click();
  const codesDialog = mfaPage.getByRole('dialog');
  await codesDialog.getByRole('heading', { name: 'Codurile tale de recuperare' }).waitFor();
  const userCodes = await codesDialog.locator('.recovery-codes code').allTextContents();
  assert.equal(userCodes.length, 10);
  assert.ok(await codesDialog.getByRole('button', { name: 'Gata' }).isDisabled(), 'codes must be acknowledged');
  assert.ok(await codesDialog.evaluate((el) => el.scrollWidth <= el.clientWidth + 1));
  await codesDialog.getByRole('checkbox').check();
  await codesDialog.getByRole('button', { name: 'Gata' }).click();
  await mfaPanel.getByText('Activă', { exact: true }).waitFor();
  await mfaPanel.getByText('10 coduri de recuperare disponibile', { exact: false }).waitFor();
  await switchFixture(mfaPage, null);
  await mfaPage.goto(origin + '/autentificare');
  await mfaPage.getByLabel('Email').fill(mfaEmail);
  await mfaPage.getByLabel('Parolă', { exact: true }).fill('Parola-Release-123');
  await mfaPage.getByRole('button', { name: 'Intră în cont', exact: true }).click();
  await mfaPage.getByLabel('Cod de verificare').fill(userCodes[0].toLowerCase());
  await mfaPage.getByRole('button', { name: 'Verifică și intră', exact: true }).click();
  await mfaPage.waitForURL(origin + '/');
  await mfaPage.goto(origin + '/profil?tab=setari');
  await mfaPanel.getByText('9 coduri de recuperare disponibile', { exact: false }).waitFor();
  await mfaContext.close();

  assert.deepEqual(errors, []);
  console.log('Browser checks passed for two-factor login/enrollment/recovery, COOP/CORP headers, responsive navigation, valid control states, registration, shop collections, comparison, wishlist, saving goals, checkout, order search/filters/cancellation/repeat/account isolation, vouchers with instructions, CSV, daily rewards, quiz notebook/practice/account isolation, Wordle history/replay/sharing/account isolation, skill tracks/module modal/Code Bug Hunter, community roadmap, sessions, notification preferences, leaderboard seasons, weekly guild challenges, product Q&A/moderation, admin catalog/offers/promo codes and offline recovery.');
} catch (error) {
  if (errors.length) console.error('Browser HTTP or script errors', errors);
  throw error;
} finally {
  await browser.close();
}
