// Starea globala a aplicatiei: sesiune, sold, cos, wishlist, notificari. Evenimente simple pub/sub.
import { get, configureApi, withSessionLock, resetCsrf } from './api.js';

const CHANGE_KEY = 'gt.auth-change';
let generation = 0;
let lastSignal = null;
let expiryTimer = null;
const channel = typeof window.BroadcastChannel === 'function' ? new window.BroadcastChannel('rewardhub-session') : null;
const listeners = new Map();

export const state = {
  sessionId: null,
  expiresAt: 0,
  user: null,
  tier: null,
  cartCount: 0,
  wishlist: new Set(),
  unread: 0,
  badgeCatalog: null,
};

export function on(event, fn) {
  if (!listeners.has(event)) listeners.set(event, new Set());
  listeners.get(event).add(fn);
  return () => listeners.get(event)?.delete(fn);
}

export function emit(event, payload) {
  for (const fn of listeners.get(event) || []) {
    try { fn(payload); } catch (e) { console.error(e); }
  }
}

function storage() {
  try { return window.localStorage; } catch { return null; }
}

// ------------------------------------------------------------------ sesiune

function announceSession() {
  lastSignal = crypto.randomUUID();
  channel?.postMessage(lastSignal);
  try { storage()?.setItem(CHANGE_KEY, lastSignal); } catch { /* BroadcastChannel și revenirea în tab rămân active */ }
}

function removeLegacyCredential() {
  try { storage()?.removeItem('gt.session'); } catch { /* stocare indisponibilă */ }
}
removeLegacyCredential();

export function loadSession({ expired = false } = {}) {
  const request = generation;
  return withSessionLock(async () => {
    if (generation !== request) return false;
    try {
      const auth = await get('/auth/session', { auth: false });
      if (generation !== request) return false;
      const previous = state.sessionId;
      if (auth.authenticated) {
        startSession(auth, { broadcast: false });
        if (previous && previous !== auth.sessionId) emit('account-change');
      } else endSession(expired ? 'expired' : null, { broadcast: false });
      return auth.authenticated;
    } catch { return false; }
  });
}

function armExpiration() {
  clearTimeout(expiryTimer);
  if (!state.sessionId) return;
  expiryTimer = setTimeout(async () => {
    if (state.expiresAt > Date.now()) { armExpiration(); return; }
    const owner = state.sessionId;
    // Un alt tab poate fi activ. Verificarea serverului nu prelungește termenul.
    try { await loadSession({ expired: true }); } catch { /* datele private se elimină și dacă verificarea nu poate porni */ }
    if (state.sessionId === owner && state.expiresAt <= Date.now()) endSession('expired');
  }, Math.max(0, Math.min(60_000, state.expiresAt - Date.now())));
  expiryTimer?.unref?.();
}

function updateDeadline(value, owner) {
  const expiry = Date.parse(value);
  if (state.sessionId !== owner || !Number.isFinite(expiry)) return;
  state.expiresAt = expiry;
  armExpiration();
}

function clearAccountData() {
  state.tier = null;
  state.cartCount = 0;
  state.wishlist = new Set();
  state.unread = 0;
  state.badgeCatalog = null;
}

/** Doar metadatele sesiunii; identificatorul nu poate autentifica o cerere. */
export function startSession(auth, { broadcast = true } = {}) {
  if (!auth.sessionId || !auth.user) return;
  const changed = state.sessionId !== auth.sessionId;
  if (changed) { generation++; resetCsrf(); }
  if (state.user?.id !== auth.user?.id) clearAccountData();
  state.sessionId = auth.sessionId;
  state.expiresAt = Date.parse(auth.expiresAt) || 0;
  state.user = auth.user;
  armExpiration();
  removeLegacyCredential();
  if (changed) {
    emit('session', state.user);
    if (broadcast) announceSession();
  }
  emit('user', state.user);
}

export function endSession(reason, { broadcast = true } = {}) {
  clearTimeout(expiryTimer);
  expiryTimer = null;
  const had = !!state.sessionId;
  generation++;
  resetCsrf();
  state.sessionId = null;
  state.expiresAt = 0;
  state.user = null;
  clearAccountData();
  removeLegacyCredential();
  if (had) emit('session', null, reason);
  emit('user', null);
  emit('cart', 0);
  emit('wishlist', state.wishlist);
  emit('unread', 0);
  if (had && broadcast) announceSession();
  if (had && reason) emit('expired', reason);
}

export const isAuthed = () => !!state.sessionId && state.expiresAt > Date.now();
export const isAdmin = () => isAuthed() && state.user?.role === 'ADMIN';

export async function syncSession() {
  endSession(null, { broadcast: false });
  emit('account-change');
  await loadSession();
  emit('account-change');
  if (isAuthed()) refreshAll();
}

configureApi({
  getSession: () => state.sessionId,
  unauthorized: () => endSession('expired'),
  changed: () => { syncSession(); },
  authenticated: startSession,
  loggedOut: () => endSession(),
  deadline: updateDeadline,
});

function receiveSignal(value) {
  if (value && value === lastSignal) return;
  lastSignal = value;
  syncSession();
}
channel?.addEventListener('message', (event) => receiveSignal(event.data));
window.addEventListener('storage', (event) => {
  if (event.key === CHANGE_KEY) receiveSignal(event.newValue);
});

// ------------------------------------------------------------------ profil si sold

export function setUser(user) {
  if (!user) return;
  state.user = { ...state.user, ...user };

  emit('user', state.user);
}

export function setBalance(n) {
  if (!state.user || typeof n !== 'number') return;
  const changed = state.user.activityPoints !== n;
  state.user = { ...state.user, activityPoints: n };

  emit('user', state.user);
  if (changed) emit('balance', n);
}

export async function refreshUser() {
  if (!isAuthed()) return null;
  const token = state.sessionId;
  try {
    const [me, stats] = await Promise.all([get('/user/me'), get('/user/stats')]);
    if (state.sessionId !== token) return null;
    state.tier = stats?.tier || null;
    setUser(me);
    emit('tier', state.tier);
    return me;
  } catch {
    return null;
  }
}

export async function refreshCart() {
  if (!isAuthed()) return;
  const token = state.sessionId;
  try {
    const cart = await get('/cart');
    if (state.sessionId === token) setCartCount(cart?.itemCount || 0);
  } catch { /* indicatorul cosului nu e critic */ }
}

export function setCartCount(n) {
  state.cartCount = n || 0;
  emit('cart', state.cartCount);
}

export async function refreshWishlist() {
  if (!isAuthed()) return;
  const token = state.sessionId;
  try {
    const ids = await get('/wishlist/ids');
    if (state.sessionId !== token) return;
    state.wishlist = new Set(Array.isArray(ids) ? ids : []);
    emit('wishlist', state.wishlist);
  } catch { /* ignorat */ }
}

export async function refreshUnread() {
  if (!isAuthed()) return;
  const token = state.sessionId;
  try {
    const r = await get('/notifications/unread-count');
    if (state.sessionId === token) setUnread(r?.unread || 0);
  } catch { /* ignorat */ }
}

export function setUnread(n) {
  state.unread = Math.max(0, n || 0);
  emit('unread', state.unread);
}

export function refreshAll() {
  if (!isAuthed()) return Promise.resolve();
  return Promise.all([refreshUser(), refreshCart(), refreshWishlist(), refreshUnread()]);
}

/** Catalogul de insigne (titluri, iconite) pentru a afisa frumos insignele deblocate. */
export async function badgeCatalog() {
  if (state.badgeCatalog) return state.badgeCatalog;
  if (!isAuthed()) return new Map();
  const token = state.sessionId;
  try {
    const r = await get('/gamification/badges');
    const badges = new Map((r?.badges || []).map((b) => [b.code, b]));
    if (state.sessionId === token) state.badgeCatalog = badges;
    return badges;
  } catch {
    return new Map();
  }
}

// ------------------------------------------------------------------ cod de recomandare din link

const REF_KEY = 'gt.ref';

export function captureReferral() {
  const params = new URLSearchParams(location.search);
  const ref = (params.get('ref') || '').trim().toUpperCase();
  if (/^GT-[A-Z0-9]{4,12}$/.test(ref)) {
    try { storage()?.setItem(REF_KEY, JSON.stringify({ code: ref, at: Date.now() })); } catch { /* ignorat */ }
    params.delete('ref');
    const qs = params.toString();
    history.replaceState(history.state, '', location.pathname + (qs ? `?${qs}` : '') + location.hash);
  }
}

export function pendingReferral() {
  try {
    const r = JSON.parse(storage()?.getItem(REF_KEY) || 'null');
    if (r && Date.now() - r.at < 30 * 86400_000) return r.code;
  } catch { /* ignorat */ }
  return '';
}

export function clearReferral() {
  try { storage()?.removeItem(REF_KEY); } catch { /* ignorat */ }
}

// ------------------------------------------------------------------ preferinte

export function pref(key, fallback = null) {
  try {
    const v = storage()?.getItem(`gt.pref.${key}`);
    return v == null ? fallback : JSON.parse(v);
  } catch { return fallback; }
}

export function setPref(key, value) {
  try { storage()?.setItem(`gt.pref.${key}`, JSON.stringify(value)); } catch { /* ignorat */ }
}
