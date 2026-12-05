import assert from 'node:assert/strict';
import test from 'node:test';

test('identity links erase fragments, keep tokens in memory once and bind them to their route', async () => {
  const token = 'A'.repeat(43);
  globalThis.location = new URL('https://shop.rewardhub.test/confirma-email#token=' + token);
  globalThis.history = {
    state: null,
    replaceState(_state, _title, url) { globalThis.location = new URL(url, location.origin); },
  };
  const { takeIdentityToken, captureIdentityLink } = await import('../js/identity-links.js');
  assert.equal(location.hash, '');
  assert.equal(takeIdentityToken(), token);
  assert.equal(takeIdentityToken(), null);
  location = new URL('https://shop.rewardhub.test/reseteaza-parola#token=' + token);
  captureIdentityLink();
  location = new URL('https://shop.rewardhub.test/confirma-email');
  assert.equal(takeIdentityToken(), null);
  location = new URL('https://shop.rewardhub.test/confirma-email#token=invalid');
  captureIdentityLink();
  assert.equal(location.hash, '');
  assert.equal(takeIdentityToken(), null);
});
