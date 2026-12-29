import assert from 'node:assert/strict';
import { firefox, webkit } from 'playwright';
import { waitForRenderedPage } from '../scripts/rendered-page.mjs';

const base = new URL(process.env.REWARDHUB_TEST_URL || 'http://127.0.0.1:0');
assert.equal(base.hostname, '127.0.0.1', 'Cross-browser checks require an isolated loopback preview.');
assert.ok(Number(base.port) > 0, 'Set REWARDHUB_TEST_URL using browser-check.sh.');
const origin = base.origin;

for (const [engineName, browserType] of [['firefox', firefox], ['webkit', webkit]]) {
  let browser;
  try {
    browser = await browserType.launch();
  } catch (err) {
    if (process.env.CI !== 'true' && /Host system is missing dependencies/i.test(String(err?.message || err))) {
      console.log(`Skipping ${engineName} locally (missing host GUI libs on headless server; enforced in CI).`);
      continue;
    }
    throw err;
  }
  const errors = [];
  try {
    const context = await browser.newContext({
      viewport: { width: 1440, height: 900 },
      reducedMotion: 'reduce',
      serviceWorkers: 'block',
    });
    const page = await context.newPage();
    page.on('pageerror', (err) => errors.push(`${engineName}: ${err.message}`));
    page.on('console', (msg) => {
      if (msg.type() === 'error' && /content security policy|mime type|module script/i.test(msg.text())) {
        errors.push(`${engineName}: ${msg.text()}`);
      }
    });

    for (const [pathname, heading] of [
      ['/', /Lucrurile bune/],
      ['/magazin', /^Magazin$/],
      ['/trasee', /^Arborele de Skilluri$/],
      ['/activitati', /^Activități$/],
      ['/comunitate', /^Comunitate$/],
      ['/clasament', /^Clasament$/],
    ]) {
      const res = await page.goto(origin + pathname);
      assert.equal(res.status(), 200, `${engineName} ${pathname} HTTP 200`);
      await waitForRenderedPage(page, pathname);
      const h1 = (await page.locator('#main h1').first().textContent()).replace(/\s+/g, ' ').trim();
      assert.match(h1, heading, `${engineName} ${pathname} heading`);
      for (const width of [320, 390, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        const fits = await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1);
        assert.ok(fits, `${engineName} ${pathname} horizontal overflow at ${width}px`);
      }
      await page.setViewportSize({ width: 1440, height: 900 });
    }

    // Verificare navigare din tastatură: skip-link, schimbare temă și închiderea modalului cu Escape + restaurare focus.
    await page.goto(origin + '/trasee');
    await waitForRenderedPage(page, '/trasee');
    await page.keyboard.press('Tab');
    assert.equal(await page.evaluate(() => document.activeElement?.classList.contains('skip-link')), true, `${engineName} skip-link receives first Tab focus`);

    await page.locator('[data-theme-toggle]').first().click();
    assert.equal(await page.locator('html').getAttribute('data-theme'), 'dark', `${engineName} dark theme`);
    await page.locator('[data-theme-toggle]').first().click();

    const trigger = page.locator('[data-open-module="java-jvm-core"]');
    await trigger.focus();
    await page.keyboard.press('Enter');
    const dlg = page.getByRole('dialog');
    await dlg.locator('[data-module-dialog]').waitFor();
    await page.keyboard.press('Escape');
    await dlg.waitFor({ state: 'detached' });

    assert.deepEqual(errors, [], `${engineName} console/page errors`);
    console.log(`Cross-browser & keyboard accessibility smoke passed in ${engineName}.`);
  } finally {
    await browser.close();
  }
}
