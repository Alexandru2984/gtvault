// Client HTTP pentru API-ul RewardHub. Erorile au forma {success:false, error:COD, message}.

export const API_BASE = '/RewardHub/api';
const TIMEOUT_MS = 20000;

export class ApiError extends Error {
  constructor(status, code, message, body = null) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.body = body;
  }
}

let sessionProvider = () => null;
let onUnauthorized = () => {};
let onChanged = () => {};
let onAuthenticated = () => {};
let onLoggedOut = () => {};
let onDeadline = () => {};
let csrfProvider = null;
let csrfPending = null;
const cartWrites = new Map();
const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS']);

export function configureApi({ getSession, unauthorized, changed = () => {}, authenticated = () => {}, loggedOut = () => {}, deadline = () => {}, csrf = null }) {
  sessionProvider = getSession;
  onUnauthorized = unauthorized;
  onChanged = changed;
  onAuthenticated = authenticated;
  onLoggedOut = loggedOut;
  onDeadline = deadline;
  csrfProvider = csrf;
  csrfPending = null;
}

// Cookie-urile sunt comune taburilor. Serializăm scrierile și tranzițiile de cont înainte de fetch.
export function withSessionLock(action) {
  return globalThis.navigator?.locks?.request ? navigator.locks.request('rewardhub-session', action) : action();
}

export function resetCsrf() { csrfPending = null; }

function csrfToken() {
  if (csrfProvider) return csrfProvider();
  if (!csrfPending) {
    const request = fetch(API_BASE + '/auth/csrf', {
      headers: { Accept: 'application/json', 'X-Session-Transport': 'cookie' },
      credentials: 'same-origin', cache: 'no-store', signal: withTimeout(),
    }).then(async (res) => {
      if (!res.ok) throw new ApiError(res.status, 'CSRF_UNAVAILABLE', 'Nu am putut verifica cererea. Reîncarcă pagina.');
      const data = await res.json();
      if (typeof data.token !== 'string' || !data.token) throw new ApiError(0, 'CSRF_UNAVAILABLE', 'Reîncarcă pagina.');
      return data.token;
    });
    csrfPending = request;
    request.catch(() => { if (csrfPending === request) csrfPending = null; });
  }
  return csrfPending;
}

function withTimeout(signal) {
  const timeout = AbortSignal.timeout ? AbortSignal.timeout(TIMEOUT_MS) : null;
  if (!signal) return timeout;
  if (!timeout) return signal;
  return AbortSignal.any ? AbortSignal.any([signal, timeout]) : signal;
}

const FALLBACK = {
  0: 'Nu mă pot conecta la server. Verifică conexiunea la internet.',
  403: 'Nu ai acces la această acțiune.',
  404: 'Resursa nu a fost găsită.',
  429: 'Prea multe cereri. Mai încearcă peste câteva momente.',
  500: 'A apărut o eroare pe server. Încearcă din nou.',
  502: 'Serverul nu răspunde momentan. Încearcă din nou în câteva momente.',
  503: 'Serviciul este temporar indisponibil.',
};

/**
 * Cerere catre API. Cererile de modificare nu sunt reincercate automat (nu dublam comenzi sau plati);
 * pentru checkout se trimite Idempotency-Key.
 */
export function api(path, options = {}) {
  const owner = sessionProvider();
  const method = options.method || 'GET';
  const pending = path === '/cart' || path === '/checkout/quote' || /^\/cart\/repeat-order\//.test(path)
    ? [...cartWrites].filter(([, session]) => session === owner).map(([request]) => request) : [];
  const send = () => sendRequest(path, { ...options, method }, owner, pending);
  const request = SAFE_METHODS.has(method) ? send() : withSessionLock(send);
  if (/^\/cart(?:\/|$)/.test(path) && !SAFE_METHODS.has(method)) {
    cartWrites.set(request, owner);
    request.then(() => cartWrites.delete(request), () => cartWrites.delete(request));
  }
  return request;
}

function requireOwner(owner, signal) {
  if (signal?.aborted || sessionProvider() !== owner) throw new DOMException('Sesiunea sau pagina s-a schimbat.', 'AbortError');
}

async function sendRequest(path, { method, body, signal, idempotencyKey, accept = 'application/json' }, owner, pending) {
  await Promise.allSettled(pending);
  requireOwner(owner, signal);
  const headers = { Accept: accept, 'X-Session-Transport': 'cookie' };
  if (owner) headers['X-Session-ID'] = owner;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
  if (!SAFE_METHODS.has(method)) headers['X-XSRF-TOKEN'] = await csrfToken();
  requireOwner(owner, signal);

  let res;
  try {
    res = await fetch(API_BASE + path, {
      method, headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: withTimeout(signal), credentials: 'same-origin', cache: 'no-store',
    });
  } catch (err) {
    if (signal?.aborted) throw err;
    if (err?.name === 'TimeoutError') throw new ApiError(0, 'TIMEOUT', 'Serverul răspunde greu. Încearcă din nou.');
    throw new ApiError(0, 'NETWORK', FALLBACK[0]);
  }
  const type = res.headers.get('content-type') || '';
  let data = null;
  if (res.status !== 204) {
    if (type.includes('application/json')) {
      try { data = await res.json(); } catch { data = null; }
    } else if (!res.ok) await res.text().catch(() => '');
    else data = await res.blob();
  }
  requireOwner(owner, signal);
  if (res.ok) {
    if (data?.sessionId && /^\/auth\/(?:login|register|password|logout-all|mfa\/verify)$/.test(path)) {
      csrfPending = null;
      onAuthenticated(data);
    } else if (path === '/auth/logout' || path === '/user/account/delete' || (['/auth/password/reset', '/auth/email/verify'].includes(path) && data?.sessionClosed)) {
      csrfPending = null;
      onLoggedOut();
    }
    const deadline = res.headers.get('X-Session-Expires-At');
    if (owner && deadline && sessionProvider() === owner) onDeadline(deadline, owner);
    return data;
  }
  const code = data?.error || `HTTP_${res.status}`;
  const message = data?.message || FALLBACK[res.status] || (res.status >= 500 ? FALLBACK[500] : 'Cererea nu a putut fi procesată.');
  if (code === 'SESSION_CHANGED' || code === 'CSRF_INVALID') { csrfPending = null; onChanged(); }
  else if (res.status === 401 && owner) onUnauthorized();
  throw new ApiError(res.status, code, message, data);
}

export const get = (path, opts) => api(path, { ...opts, method: 'GET' });
export const post = (path, body, opts) => api(path, { ...opts, method: 'POST', body: body ?? {} });
export const put = (path, body, opts) => api(path, { ...opts, method: 'PUT', body: body ?? {} });
export const del = (path, opts) => api(path, { ...opts, method: 'DELETE' });

/** Construieste un query string ignorand valorile goale. */
export function query(params) {
  const sp = new URLSearchParams();
  for (const [k, v] of Object.entries(params || {})) {
    if (v !== undefined && v !== null && v !== '' && v !== false) sp.set(k, String(v));
  }
  const s = sp.toString();
  return s ? `?${s}` : '';
}

export const enc = encodeURIComponent;

export function newIdempotencyKey() {
  if (crypto.randomUUID) return crypto.randomUUID();
  const b = crypto.getRandomValues(new Uint8Array(16));
  return Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
}

export const isAbort = (err) => err?.name === 'AbortError';
