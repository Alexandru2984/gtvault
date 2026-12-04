import assert from 'node:assert/strict';
import test from 'node:test';

const saved = new Map([['gt.session', JSON.stringify({ token: 'legacy-credential-must-be-removed' })]]);
const handlers = new Map();
globalThis.window = {
  localStorage: {
    getItem: (key) => saved.get(key) ?? null,
    setItem: (key, value) => saved.set(key, value),
    removeItem: (key) => saved.delete(key),
  },
  addEventListener: (name, fn) => handlers.set(name, fn),
};
let current;
let holdSession = null;
const requests = [];
globalThis.fetch = async (url, options) => {
  requests.push(options);
  if (url.endsWith('/auth/session')) return Response.json(holdSession ? await holdSession : current);
  if (url.endsWith('/user/me')) return Response.json(current.user);
  if (url.endsWith('/wishlist/ids') || url.endsWith('/gamification/badges')) return Response.json([]);
  return Response.json({});
};
const { state, startSession, loadSession } = await import('../js/store.js');
const auth = (id) => ({ authenticated: true, sessionId: `session-${id}`, expiresAt: new Date(Date.now() + 3600000).toISOString(), user: { id, name: `Member ${id}`, email: `${id}@rewardhub.test` } });

test('bootstrap uses the HttpOnly cookie and stores only an account-change signal', async () => {
  assert.equal(saved.has('gt.session'), false);
  current = auth('a');
  await loadSession();
  assert.equal(state.user.id, 'a');
  assert.equal(state.sessionId, 'session-a');
  assert.equal(state.token, undefined);
  current = auth('b');
  startSession(current);
  assert.match(saved.get('gt.auth-change'), /^[a-f0-9-]{36}$/);
  const persisted = JSON.stringify([...saved]);
  assert.ok(!persisted.includes('session-b') && !persisted.includes('Member') && !persisted.includes('@rewardhub'));
  assert.ok(!JSON.stringify(state).includes('legacy-credential'));
  assert.equal(requests[0].credentials, 'same-origin');
  assert.equal(requests[0].headers.Authorization, undefined);
});

test('a stale bootstrap response cannot restore the account that just changed', async () => {
  let release;
  holdSession = new Promise((resolve) => { release = resolve; });
  const pending = loadSession();
  await new Promise((resolve) => setImmediate(resolve));
  current = auth('c');
  startSession(current);
  release(auth('b'));
  await pending;
  holdSession = null;
  assert.equal(state.user.id, 'c');
  assert.equal(state.sessionId, 'session-c');
});

test('cross-tab notifications remove private state before reloading the current cookie identity', async () => {
  current = auth('d');
  handlers.get('storage')({ key: 'gt.auth-change' });
  assert.equal(state.user, null);
  assert.equal(state.sessionId, null);
  for (let i = 0; i < 10 && state.user?.id !== 'd'; i++) await new Promise((resolve) => setImmediate(resolve));
  assert.equal(state.user.id, 'd');
  assert.equal(saved.has('gt.session'), false);
});
