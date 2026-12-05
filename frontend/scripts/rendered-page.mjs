import assert from 'node:assert/strict';

/** Importul este așteptat separat: un predicat async pentru waitForFunction este tratat drept Promise truthy. */
export async function waitForRenderedPage(page, pathname) {
  const reader = await page.evaluateHandle(async () => (await import('/js/router.js')).currentRoute);
  try {
    const ready = await page.waitForFunction((currentRoute) => {
      const route = currentRoute();
      return !!route && route.path === location.pathname && route.cleanup !== null;
    }, reader);
    assert.equal(await ready.jsonValue(), true, 'The JavaScript route must finish rendering.');
    await ready.dispose();
  } finally { await reader.dispose(); }
  assert.equal(new URL(page.url()).pathname, pathname);
  await page.waitForFunction(() => document.querySelectorAll('#main .skel').length === 0);
  await page.evaluate(() => document.fonts.ready);
}
