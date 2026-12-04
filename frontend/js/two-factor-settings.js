import { html, mount, join, on, qs } from './dom.js';
import { get, post } from './api.js';
import { date } from './format.js';
import { icon } from './icons.js';
import { state } from './store.js';
import { busy, copyText, downloadBlob, handleError, modal, toastOk } from './ui.js';

const CODE = /^(\d{6}|[A-Za-z0-9]{10})$/;
const cleanCode = (value) => String(value || '').replace(/[\s-]/g, '');

/** Cheia Base32 grupata cate 4 caractere, mai usor de copiat manual. */
export const groupKey = (secret) => String(secret || '').replace(/(.{4})(?=.)/g, '$1 ');

export function recoveryText(codes, email) {
  return [
    'RewardHub · coduri de recuperare pentru verificarea în doi pași',
    email ? `Cont: ${email}` : '',
    `Generate: ${new Date().toISOString().slice(0, 10)}`,
    '',
    'Fiecare cod funcționează o singură dată. Păstrează-le offline, într-un loc sigur.',
    '',
    ...codes,
    '',
  ].filter((line, i) => line !== '' || i > 2).join('\n');
}

function credentialsDialog({ title, body, confirmText, danger = false, needsPassword = true }) {
  return modal({
    title,
    content: html`<form class="stack" id="mfa-cred" novalidate>
      <p class="muted">${body}</p>
      ${needsPassword ? html`<div class="field"><label for="mfa-pw">Parola curentă</label>
        <input class="input" id="mfa-pw" name="password" type="password" autocomplete="current-password" maxlength="128" required></div>` : ''}
      <div class="field"><label for="mfa-code">Cod din aplicație sau cod de recuperare</label>
        <input class="input input-code" id="mfa-code" name="code" autocomplete="one-time-code" autocapitalize="characters" spellcheck="false" maxlength="11" required placeholder="123456"></div>
      <div class="form-error" role="alert" hidden></div>
    </form>`,
    footer: html`<button class="btn btn-ghost" type="button" data-close>Renunță</button>
      <button class="btn ${danger ? 'btn-danger' : 'btn-primary'}" type="submit" form="mfa-cred">${confirmText}</button>`,
    onMount: (dlg, close) => {
      const form = qs('#mfa-cred', dlg);
      form.addEventListener('submit', (e) => {
        e.preventDefault();
        const err = qs('.form-error', form);
        const password = needsPassword ? form.elements.password.value : '';
        const code = cleanCode(form.elements.code.value);
        if (needsPassword && !password) {
          err.textContent = 'Introdu parola curentă.';
          err.hidden = false;
          form.elements.password.focus();
          return;
        }
        if (!CODE.test(code)) {
          err.textContent = 'Introdu cele 6 cifre din aplicație sau un cod de recuperare.';
          err.hidden = false;
          form.elements.code.focus();
          return;
        }
        close({ password, code });
      });
    },
  });
}

function showRecoveryCodes(codes, { alive }) {
  const text = recoveryText(codes, state.user?.email);
  return modal({
    title: 'Codurile tale de recuperare',
    dismissible: false,
    content: html`<div class="stack">
      <p class="muted">Dacă pierzi telefonul, intri în cont cu unul dintre aceste coduri. Fiecare funcționează <strong>o singură dată</strong> și nu le mai putem afișa după ce închizi fereastra.</p>
      <ol class="recovery-codes" aria-label="Coduri de recuperare">${join(codes, (c) => html`<li><code>${c}</code></li>`)}</ol>
      <div class="row">
        <button class="btn btn-secondary btn-sm" type="button" data-copy-codes>${icon('copy')} Copiază</button>
        <button class="btn btn-secondary btn-sm" type="button" data-download-codes>${icon('download')} Descarcă .txt</button>
      </div>
      <label class="check"><input type="checkbox" data-saved> <span>Am salvat codurile într-un loc sigur.</span></label>
    </div>`,
    footer: html`<button class="btn btn-primary" type="button" data-done disabled>Gata</button>`,
    onMount: (dlg, close) => {
      const done = qs('[data-done]', dlg);
      qs('[data-saved]', dlg).addEventListener('change', (e) => { done.disabled = !e.target.checked; });
      done.addEventListener('click', () => close(true));
      qs('[data-copy-codes]', dlg).addEventListener('click', () => copyText(codes.join('\n'), 'Codurile au fost copiate.'));
      qs('[data-download-codes]', dlg).addEventListener('click', () => {
        if (!alive()) return;
        downloadBlob(new Blob([text], { type: 'text/plain;charset=utf-8' }), 'rewardhub-coduri-recuperare.txt');
      });
    },
  });
}

export async function twoFactorSettings(root, { signal, alive }) {
  let disposed = false;
  let generation = 0;
  let setup = null;
  const live = () => !disposed && alive();

  async function refresh() {
    const request = ++generation;
    const token = state.sessionId;
    const s = await get('/auth/mfa', { signal });
    if (!live() || request !== generation || state.sessionId !== token) return;
    if (s.enabled) setup = null;
    const required = s.requiredForAdmin
      ? html`<p class="notice notice-warn small">${icon('alert')} Contul are rol de administrator: administrarea funcționează numai după activarea verificării în doi pași.</p>` : '';
    let content;
    if (s.enabled) {
      const low = s.recoveryCodesLeft <= 3;
      content = html`<p class="row"><span class="tag tag-success">${icon('check')} Activă</span>${s.enabledAt ? html`<span class="small muted">din ${date(s.enabledAt)}</span>` : ''}</p>
        <p class="small ${low ? 'text-warn' : 'muted'}">${s.recoveryCodesLeft} coduri de recuperare disponibile${low ? ' — generează coduri noi cât timp ai acces la aplicație.' : '.'}</p>
        <div class="row">
          <button class="btn btn-secondary btn-sm" type="button" data-mfa-regen>${icon('refresh')} Coduri noi de recuperare</button>
          <button class="btn btn-danger-soft btn-sm" type="button" data-mfa-off>Dezactivează</button>
        </div>`;
    } else if (setup) {
      content = html`<ol class="mfa-steps">
          <li>Deschide o aplicație de autentificare (Google Authenticator, Microsoft Authenticator, Aegis, Bitwarden, 1Password).</li>
          <li>Adaugă contul cu butonul de mai jos (pe telefon) sau introdu manual cheia.</li>
          <li>Scrie codul de 6 cifre afișat de aplicație.</li>
        </ol>
        <a class="btn btn-secondary btn-sm" href="${setup.uri}" data-external>${icon('external')} Adaugă în aplicația de pe acest dispozitiv</a>
        <div class="field">
          <span class="label" id="mfa-key-label">Cheie de configurare</span>
          <div class="row row-nowrap"><code class="secret-key grow" aria-labelledby="mfa-key-label">${groupKey(setup.secret)}</code>
            <button class="btn btn-ghost btn-sm btn-icon" type="button" data-copy-key aria-label="Copiază cheia">${icon('copy')}</button></div>
          <span class="hint">Tip: bazată pe timp (TOTP), 6 cifre, 30 de secunde · Cont: ${setup.account}</span>
        </div>
        <form class="stack" id="mfa-confirm" novalidate>
          <div class="field"><label for="mfa-first">Codul din aplicație</label>
            <input class="input input-code" id="mfa-first" name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="7" required placeholder="123456"></div>
          <div class="form-error" role="alert" hidden></div>
          <div class="row">
            <button class="btn btn-primary" type="submit">Activează</button>
            <button class="btn btn-ghost" type="button" data-mfa-cancel>Renunță</button>
          </div>
        </form>`;
    } else {
      content = html`<p class="small muted">La autentificare îți cerem, pe lângă parolă, un cod generat de telefon. Chiar dacă cineva îți află parola, nu poate intra fără el.</p>
        <form class="stack" id="mfa-start" novalidate>
          <input type="text" name="username" autocomplete="username" value="${state.user?.email || ''}" hidden>
          <div class="field"><label for="mfa-start-pw">Confirmă parola</label>
            <input class="input" id="mfa-start-pw" name="password" type="password" autocomplete="current-password" maxlength="128" required></div>
          <div class="form-error" role="alert" hidden></div>
          <button class="btn btn-primary" type="submit">${icon('lock')} Pornește configurarea</button>
        </form>`;
    }
    mount(root, html`<h2 class="card-title">${icon('lock')} Verificare în doi pași</h2>${required}${content}`);
  }

  const formError = (form, message) => {
    const err = qs('.form-error', form);
    err.textContent = message;
    err.hidden = false;
  };

  const offs = [
    on(root, 'submit', '#mfa-start', async (e, form) => {
      e.preventDefault();
      const password = form.elements.password.value;
      if (!password) return formError(form, 'Introdu parola curentă.');
      await busy(qs('[type=submit]', form), async () => {
        try {
          const token = state.sessionId;
          const result = await post('/auth/mfa/setup', { password });
          if (!live() || state.sessionId !== token) return;
          setup = result;
          await refresh();
          qs('#mfa-first', root)?.focus();
        } catch (err) { if (live()) formError(form, err.message); }
      });
    }),
    on(root, 'submit', '#mfa-confirm', async (e, form) => {
      e.preventDefault();
      const code = cleanCode(form.elements.code.value);
      if (!/^\d{6}$/.test(code)) return formError(form, 'Codul are 6 cifre.');
      await busy(qs('[type=submit]', form), async () => {
        try {
          const token = state.sessionId;
          const r = await post('/auth/mfa/enable', { code });
          if (!live() || state.sessionId !== token) return;
          setup = null;
          await showRecoveryCodes(r.recoveryCodes || [], { alive: live });
          if (!live()) return;
          toastOk(r.message, { icon: '🔐' });
          await refresh();
          root.dispatchEvent(new CustomEvent('mfa-changed', { bubbles: true }));
        } catch (err) { if (live()) formError(form, err.message); }
      });
    }),
    on(root, 'click', '[data-mfa-cancel]', () => { setup = null; refresh().catch(handleError); }),
    on(root, 'click', '[data-copy-key]', () => setup && copyText(setup.secret, 'Cheia a fost copiată.')),
    on(root, 'click', '[data-mfa-regen]', async (e, b) => {
      const creds = await credentialsDialog({
        title: 'Coduri noi de recuperare',
        body: 'Codurile vechi nu vor mai funcționa. Confirmă cu parola și un cod valid.',
        confirmText: 'Generează',
      });
      if (!creds || !live()) return;
      await busy(b, async () => {
        try {
          const token = state.sessionId;
          const r = await post('/auth/mfa/recovery-codes', creds);
          if (!live() || state.sessionId !== token) return;
          await showRecoveryCodes(r.recoveryCodes || [], { alive: live });
          if (live()) await refresh();
        } catch (err) { if (live()) handleError(err); }
      });
    }),
    on(root, 'click', '[data-mfa-off]', async (e, b) => {
      const creds = await credentialsDialog({
        title: 'Dezactivezi verificarea în doi pași?',
        body: 'Contul va fi protejat doar de parolă. Pentru administratori, administrarea se blochează până la reactivare.',
        confirmText: 'Dezactivează',
        danger: true,
      });
      if (!creds || !live()) return;
      await busy(b, async () => {
        try {
          const token = state.sessionId;
          const r = await post('/auth/mfa/disable', creds);
          if (!live() || state.sessionId !== token) return;
          toastOk(r.message);
          await refresh();
          root.dispatchEvent(new CustomEvent('mfa-changed', { bubbles: true }));
        } catch (err) { if (live()) handleError(err); }
      });
    }),
  ];

  try { await refresh(); } catch (err) {
    offs.forEach((off) => off());
    throw err;
  }
  return { refresh, cleanup: () => { disposed = true; offs.forEach((off) => off()); } };
}
