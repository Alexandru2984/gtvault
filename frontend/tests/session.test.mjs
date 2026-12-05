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
let failSession = false;
let deadlineHeader = null;
const requests = [];
globalThis.fetch = async (url, options) => {
  requests.push(options);
  if (url.endsWith('/auth/session')) {
    if (failSession) throw new Error('Synthetic connection failure');
    return Response.json(holdSession ? await holdSession : current);
  }
  if (url.endsWith('/user/me')) return Response.json(current.user, { headers: deadlineHeader ? { 'X-Session-Expires-At': deadlineHeader } : {} });
  if (url.endsWith('/wishlist/ids') || url.endsWith('/gamification/badges')) return Response.json([]);
  return Response.json({});
};
const { state, startSession, endSession, loadSession, on } = await import('../js/store.js');
const { get } = await import('../js/api.js');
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

const flush = () => new Promise((resolve) => setImmediate(resolve));

test('a server-confirmed expiration clears personal state and reports the expired session', async (t) => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout'], now: Date.parse('2026-12-05T12:00:00Z') });
  let expired = 0;
  const off = on('expired', () => expired++);
  startSession({ ...auth('timer'), expiresAt: new Date(Date.now() + 1000).toISOString() });
  state.cartCount = 42;
  current = { authenticated: false };
  t.mock.timers.tick(1001);
  await flush();
  assert.equal(state.sessionId, null);
  assert.equal(state.user, null);
  assert.equal(state.cartCount, 0);
  assert.equal(expired, 1);
  off();
});

test('activity in another tab refreshes the deadline without resetting the private page state', async (t) => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout'], now: Date.parse('2026-12-05T12:00:00Z') });
  startSession({ ...auth('shared'), expiresAt: new Date(Date.now() + 1000).toISOString() });
  state.cartCount = 42;
  current = { ...auth('shared'), expiresAt: new Date(Date.now() + 600_000).toISOString() };
  t.mock.timers.tick(1001);
  await flush();
  assert.equal(state.sessionId, 'session-shared');
  assert.equal(state.cartCount, 42);
  assert.equal(state.expiresAt, Date.parse(current.expiresAt));
  endSession();
});

test('an expired private page clears even when the deadline check cannot reach the server', async (t) => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout'], now: Date.parse('2026-12-05T12:00:00Z') });
  startSession({ ...auth('offline'), expiresAt: new Date(Date.now() + 1000).toISOString() });
  failSession = true;
  t.mock.timers.tick(1001);
  await flush();
  failSession = false;
  assert.equal(state.user, null);
  assert.equal(state.sessionId, null);
});

test('the response deadline refreshes only the current cookie identity', async () => {
  current = auth('active');
  startSession(current);
  deadlineHeader = new Date(Date.now() + 900_000).toISOString();
  await get('/user/me');
  assert.equal(state.expiresAt, Date.parse(deadlineHeader));
  assert.equal(state.sessionId, 'session-active');
  deadlineHeader = null;
  endSession();
});
