import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { chromium } from 'playwright';
import { waitForRenderedPage } from './rendered-page.mjs';

// Verificare manuală a domeniului public: toate operațiile asupra API-ului trebuie să fie citiri.
const origin = 'https://shop.micutu.com';
const output = 'output/playwright/public';
const paths = new Map([
  ['/', /Lucrurile bune/], ['/magazin', /^Magazin$/], ['/trasee', /^Arborele de Skilluri$/],
  ['/produs/rew-templatecv', /^Template CV$/],
  ['/wordle', /Wordle/], ['/bresle', /Bresle/], ['/clasament', /Clasament/],
  ['/ajutor', /Întrebări frecvente/], ['/autentificare', /Intră în cont/],
  ['/recupereaza-cont', /Ai uitat parola/], ['/confirma-email', /Confirmă adresa de email/],
  ['/reseteaza-parola', /Alege o parolă nouă/],
]);
const browser = await chromium.launch();
const errors = [], probes = [], api = {};
let writes = 0;
try {
  await mkdir(output, { recursive: true });
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce', serviceWorkers: 'block' });
  let next = 0;
  await context.route('**/RewardHub/api/**', async (route) => {
    if (!['GET', 'HEAD', 'OPTIONS'].includes(route.request().method())) {
      writes++;
      await route.abort();
      return;
    }
    const delay = Math.max(0, next - performance.now());
    next = Math.max(next, performance.now()) + 100;
    if (delay) await new Promise((resolve) => setTimeout(resolve, delay));
    await route.continue();
  });
  const page = await context.newPage();
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error' && /content security policy|mime type|module script/i.test(message.text())) errors.push(message.text());
  });
  async function ready(path) {
    const response = await page.goto(origin + path);
    assert.equal(response.status(), 200, path);
    if (['/recupereaza-cont', '/confirma-email', '/reseteaza-parola'].includes(path)) {
      assert.match(response.headers()['x-robots-tag'], /noindex/);
    }
    await waitForRenderedPage(page, path);
    const heading = (await page.locator('#main h1').first().textContent()).replace(/\s+/g, ' ').trim();
    assert.match(heading, paths.get(path), path);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `${path} overflow`);
    return heading;
  }
  for (const width of [320, 390, 768, 1024, 1440]) {
    await page.setViewportSize({ width, height: 1000 });
    for (const path of paths.keys()) probes.push({ width, path, status: 200, heading: await ready(path), javascriptRendered: true });
    console.log(`Rendered pages verified at ${width}px.`);
  }
  async function imagesReady() {
    await page.locator('#main img').evaluateAll(async (images) => {
      if (!images.length) throw new Error('No rendered images found.');
      await Promise.all(images.map(async (img) => { img.loading = 'eager'; await img.decode(); }));
    });
  }
  await ready('/');
  await page.locator('.landing-intro .hero-feature img').waitFor();
  await imagesReady();
  await page.screenshot({ path: `${output}/desktop.png`, fullPage: true });
  assert.equal(await page.locator('#main .skel').count(), 0);
  await page.locator('[data-theme-toggle]').first().click();
  assert.equal(await page.locator('html').getAttribute('data-theme'), 'dark');
  await page.screenshot({ path: `${output}/dark.png`, fullPage: true });
  await page.locator('[data-theme-toggle]').first().click();
  await page.setViewportSize({ width: 320, height: 850 });
  await ready('/magazin');
  await page.locator('.pcard img').first().waitFor();
  await imagesReady();
  await page.screenshot({ path: `${output}/mobile.png`, fullPage: true });
  assert.equal(await page.evaluate(() => localStorage.getItem('gt.session')), null);
  const headers = { 'X-Session-Transport': 'cookie' };
  const bootstrap = await context.request.get(origin + '/RewardHub/api/auth/session', { headers });
  assert.equal(bootstrap.status(), 200);
  assert.deepEqual(await bootstrap.json(), { authenticated: false });
  assert.match(bootstrap.headers()['cache-control'], /no-store/);
  const csrf = await context.request.get(origin + '/RewardHub/api/auth/csrf', { headers });
  assert.equal(csrf.status(), 200);
  assert.equal((await csrf.json()).headerName, 'X-XSRF-TOKEN');
  const cookie = (await context.cookies()).find((value) => value.name === '__Host-rh-csrf');
  assert.ok(cookie?.httpOnly && cookie.secure && cookie.sameSite === 'Strict' && cookie.path === '/');
  assert.ok(!/Domain=/i.test(csrf.headersArray().find((header) => header.name.toLowerCase() === 'set-cookie').value));
  assert.equal(await page.evaluate(() => document.cookie.includes('__Host-rh-csrf=')), false);
  const stale = await context.request.get(origin + '/RewardHub/api/rewards', { headers: { 'Sec-Fetch-Mode': 'cors' } });
  assert.equal(stale.status(), 426);
  assert.equal((await stale.json()).error, 'CLIENT_UPDATE_REQUIRED');
  for (const [path, status] of Object.entries({ '/rewards': 200, '/rewards/collections': 200, '/skills': 200, '/proposals/roadmap': 200, '/flash-deals': 200, '/leaderboard': 200, '/guilds': 200, '/guilds/challenges': 200, '/community/activity': 200, '/community/stats': 200, '/games/wordle': 200, '/auth/session': 200, '/user/me': 401, '/admin/stats': 401 })) {
    const response = await context.request.get(origin + '/RewardHub/api' + path, { headers });
    assert.equal(response.status(), status, path);
    await response.json();
    api[path] = status;
  }
  for (const name of ['js/api.js', 'js/store.js', 'js/main.js', 'js/session-settings.js', 'js/identity-links.js',
    'js/views/identity.js', 'js/views/skills.js', 'css/app.css', 'images/type/ibm-plex-sans-latin.woff2', 'images/type/ibm-plex-sans-latin-ext.woff2']) {
    const response = await context.request.get(origin + '/' + name);
    assert.equal(response.status(), 200);
    const served = createHash('sha256').update(await response.body()).digest('hex');
    assert.equal(served, createHash('sha256').update(await readFile(`frontend/${name}`)).digest('hex'));
  }
  assert.equal(writes, 0, 'No API mutation may be attempted during a public check.');
  assert.deepEqual(errors, []);
  await writeFile(`${output}/verification.json`, JSON.stringify({ probes, api, writes, scriptErrors: errors,
    anonymousSession: false, privateApi: 401, staleClient: 426, secureHttpOnlyCsrf: true, javascriptRendered: true,
    renderPredicate: 'synchronous boolean', sourceHashes: true, allImagesDecoded: true, checkedAt: new Date().toISOString() }, null, 2));
  console.log(`Public checks passed: ${probes.length} rendered layouts, 11 API reads, cookie policy and asset hashes; no API writes.`);
} finally { await browser.close(); }
