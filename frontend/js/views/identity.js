import { html, mount, on, qs } from '../dom.js';
import { post, isAbort } from '../api.js';
import { state, isAuthed, refreshUser } from '../store.js';
import { setMeta } from '../seo.js';
import { passwordField, passwordProblem } from './auth.js';
import { takeIdentityToken } from '../identity-links.js';
import { busy } from '../ui.js';

export default function identity({ root, signal, alive }) {
  const path = location.pathname.replace(/\/$/, '');
  const reset = path === '/reseteaza-parola';
  const forgot = path === '/recupereaza-cont';
  let token = forgot ? null : takeIdentityToken();
  const title = forgot ? 'Ai uitat parola?' : reset ? 'Alege o parolă nouă' : 'Confirmă adresa de email';
  setMeta({ title, noindex: true, description: 'Confirmarea emailului și recuperarea contului RewardHub.' });
  const requestedFor = state.user?.email;
  mount(root, html`<div class="identity-layout">
    <aside class="identity-aside">
      <a class="identity-wordmark" href="/">RewardHub <span>Generația Tech</span></a>
      <h2>${forgot || reset ? 'Înapoi la ce ai început.' : 'Un pas mic. Contul tău, confirmat.'}</h2>
      <p>${forgot || reset ? 'Premiile, progresul și comenzile tale rămân în cont. Schimbi doar parola cu care intri.'
    : 'Confirmă că adresa îți aparține, apoi poți primi și folosi punctele AP.'}</p>
      <a class="identity-product" href="/magazin"><img src="/images/products/tricou.svg" alt="Tricou Generația Tech" width="280" height="280"><span>Din colecția Generația Tech</span></a>
    </aside>
    <section class="identity-panel" aria-labelledby="identity-h">
      <a class="quiet-link" href="/autentificare">Înapoi la autentificare</a>
      <h1 id="identity-h">${title}</h1>
      <div data-identity-content>
        ${forgot ? requestForm('RESET', '') : reset ? (token ? resetForm() : missingLink(true))
    : token ? html`<p>Apasă mai jos pentru a confirma adresa. Linkul poate fi folosit o singură dată.</p>
        <form data-verify class="stack">${passwordField('current-password')}<a class="quiet-link" href="/recupereaza-cont">Ai uitat parola?</a>
        <div class="form-error" role="alert" hidden></div><button class="btn btn-primary btn-lg" type="submit">Confirmă emailul</button></form>`
      : html`<p>${requestedFor ? html`Verifică mesajele primite la <strong>${requestedFor}</strong>.` : 'Deschide linkul primit prin email pentru a confirma adresa.'}
          ${isAuthed() && !state.user?.emailVerified ? ' Până atunci, poți explora catalogul și îți poți gestiona contul.' : ''}</p>
        ${requestForm('VERIFY', requestedFor || '')}`}
      </div>
    </section>
  </div>`);

  function showError(form, error) {
    if (!alive() || isAbort(error)) return;
    const box = qs('.form-error', form);
    box.textContent = error.message || 'Cererea nu a putut fi finalizată. Încearcă din nou.';
    box.hidden = false;
  }
  function complete(heading, text) {
    if (!alive()) return;
    token = null;
    mount(qs('[data-identity-content]', root), html`<div class="identity-success" role="status"><h2>${heading}</h2><p>${text}</p>
      ${isAuthed() ? html`<p class="hint">În această filă rămâne deschis contul curent. Pentru a intra în contul pentru care ai folosit linkul, deconectează-te mai întâi.</p>` : ''}
      <a class="btn btn-primary" href="${isAuthed() ? '/profil' : '/autentificare'}">${isAuthed() ? 'Deschide contul' : 'Intră în cont'}</a></div>`);
  }
  const offs = [
    on(root, 'submit', '[data-email-request]', async (event, form) => {
      event.preventDefault();
      if (!form.reportValidity()) return;
      const email = form.elements.email.value.trim();
      const purpose = form.dataset.emailRequest;
      qs('.form-error', form).hidden = true;
      await busy(qs('[type=submit]', form), async () => {
        try {
          const result = await post(purpose === 'RESET' ? '/auth/password/forgot' : '/auth/email/request', { email }, { signal });
          if (!alive()) return;
          const status = qs('[data-request-status]', form);
          status.textContent = result.message;
          status.hidden = false;
        } catch (error) { showError(form, error); }
      });
    }),
    on(root, 'submit', '[data-verify]', async (event, form) => {
      event.preventDefault();
      if (!form.reportValidity()) return;
      await busy(qs('[type=submit]', form), async () => {
        try {
          await post('/auth/email/verify', { token, password: form.elements.password.value }, { signal });
          if (!alive()) return;
          await refreshUser();
          complete('Email confirmat', 'Intră din nou în cont pentru a continua. Sesiunile de dinaintea confirmării au fost închise.');
        } catch (error) {
          if (!alive()) return;
          if (error.code === 'EMAIL_LINK_INVALID') {
            token = null;
            mount(qs('[data-identity-content]', root), html`<p class="identity-link-error" role="alert">${error.message}</p>${requestForm('VERIFY', requestedFor || '')}`);
          } else showError(form, error);
        }
      });
    }),
    on(root, 'submit', '[data-reset]', async (event, form) => {
      event.preventDefault();
      if (!form.reportValidity()) return;
      const password = form.elements.password.value;
      const problem = passwordProblem(password);
      if (problem) return showError(form, { message: problem });
      if (password !== form.elements.confirmPassword.value) return showError(form, { message: 'Cele două parole trebuie să fie identice.' });
      await busy(qs('[type=submit]', form), async () => {
        try {
          await post('/auth/password/reset', { token, password }, { signal });
          complete('Parola a fost schimbată', 'Sesiunile anterioare au fost închise. Intră cu parola nouă și codul de verificare în doi pași, dacă l-ai configurat.');
        } catch (error) {
          if (!alive()) return;
          if (error.code === 'EMAIL_LINK_INVALID') {
            token = null;
            mount(qs('[data-identity-content]', root), html`<p class="identity-link-error" role="alert">${error.message}</p><a class="btn btn-primary" href="/recupereaza-cont">Cere un link nou</a>`);
          } else showError(form, error);
        }
      });
    }),
    on(root, 'click', '[data-toggle-pw]', (event, button) => {
      const input = qs('#f-password', root);
      input.type = input.type === 'password' ? 'text' : 'password';
      button.setAttribute('aria-pressed', String(input.type === 'text'));
      button.setAttribute('aria-label', input.type === 'text' ? 'Ascunde parola' : 'Arată parola');
    }),
  ];
  return () => { token = null; offs.forEach((off) => off()); };
}

function requestForm(purpose, email) {
  return html`<form class="stack" data-email-request="${purpose}">
    ${purpose === 'RESET' ? html`<p>Îți trimitem un link valabil 30 de minute. Parola rămâne activă până când alegi una nouă.</p>`
    : html`<p>Nu găsești mesajul? Verifică și folderul spam sau cere un link nou. Linkul de confirmare este valabil 24 de ore.</p>`}
    <div class="field"><label for="identity-email">Email</label><input class="input" id="identity-email" name="email" type="email" autocomplete="email" maxlength="254" value="${email}" required></div>
    <div class="form-error" role="alert" hidden></div><p class="identity-request-status" data-request-status role="status" hidden></p>
    <button class="btn btn-primary btn-lg" type="submit">${purpose === 'RESET' ? 'Trimite linkul de resetare' : 'Trimite linkul de confirmare'}</button>
  </form>`;
}
function missingLink(reset) {
  return html`<p>Linkul lipsește sau nu este valid. Deschide linkul complet din email ori cere unul nou.</p>
    <a class="btn btn-primary" href="${reset ? '/recupereaza-cont' : '/confirma-email'}">Cere un link nou</a>`;
}
function resetForm() {
  return html`<form class="stack" data-reset>${passwordField('new-password')}
    <div class="field"><label for="identity-confirm">Repetă parola nouă</label><input class="input" id="identity-confirm" name="confirmPassword" type="password" autocomplete="new-password" maxlength="128" required></div>
    <div class="form-error" role="alert" hidden></div><button class="btn btn-primary btn-lg" type="submit">Salvează parola nouă</button></form>`;
}
