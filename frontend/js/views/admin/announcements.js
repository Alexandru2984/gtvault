import { get, post } from '../../api.js';
import { html, mount, join, qs, on, formData } from '../../dom.js';
import { emptyState, skeletonPage, tierName } from '../../components.js';
import { dateTime, num } from '../../format.js';
import { icon } from '../../icons.js';
import { busy, handleError, toastOk } from '../../ui.js';

const GUILDS = [['', 'Toate breslele'], ['JAVA_KNIGHTS', 'Cavalerii Java'], ['PYTHON_WIZARDS', 'Vrăjitorii Python'],
  ['DEVOPS_TITANS', 'Titanii DevOps & Cloud'], ['FRONTEND_NINJAS', 'Maeștrii Frontend']];
const TIERS = [['', 'Orice nivel'], ['SILVER', 'Silver+'], ['GOLD', 'Gold+'], ['PLATINUM', 'Platinum+'], ['DIAMOND', 'Diamond']];
const guildName = (id) => GUILDS.find(([key]) => key === id)?.[1] || id;
const options = (list) => join(list, ([value, label]) => html`<option value="${value}">${label}</option>`);

/** Anunțuri țintite: previzualizare cu numărul exact de destinatari, confirmare legată de versiune și istoric. */
export async function adminAnnouncements(root, { signal, active, openDialog }) {
  mount(root, skeletonPage());
  let history = await get('/admin/announcements', { signal });
  if (!active()) return undefined;
  const offs = [];

  function audienceText(a) {
    const parts = [a.target_guild || a.guild ? guildName(a.target_guild || a.guild) : 'toate breslele'];
    if (a.min_tier || a.minTier) parts.push(`nivel ${tierName(a.min_tier || a.minTier)}+`);
    if (a.verified_only || a.verifiedOnly) parts.push('doar email confirmat');
    return parts.join(' · ');
  }

  function renderHistory() {
    mount(qs('[data-ann-history]', root), history.length
      ? html`<div class="admin-card-list">${join(history, (a) => html`<article class="card admin-item stack-sm">
          <div class="admin-item-head"><strong>${a.title}</strong><span class="tag">${icon('users')} ${num(a.recipients_count)}</span></div>
          ${a.body ? html`<p>${a.body}</p>` : ''}
          <p class="small muted">${audienceText(a)} · ${a.admin_name || 'Administrator'} · ${dateTime(a.created_at)}${a.link ? html` · ${a.link}` : ''}</p>
        </article>`)}</div>`
      : emptyState({ icon: '📣', title: 'Niciun anunț țintit încă', text: 'Anunțurile trimise de aici apar în istoric și în jurnal.' }));
  }

  mount(root, html`<div class="stack">
    <p class="muted">Anunțurile ajung în notificările membrilor activi care nu au dezactivat anunțurile. Trimiterea cere o previzualizare cu numărul exact de destinatari.</p>
    <form class="card card-pad form-grid" data-ann-form novalidate>
      <label class="field span-2">Titlu <input class="input" name="title" required minlength="3" maxlength="140" autocomplete="off"></label>
      <label class="field span-2">Mesaj <textarea class="textarea" name="body" rows="3" maxlength="500"></textarea></label>
      <label class="field">Link intern <input class="input" name="link" maxlength="122" placeholder="#/magazin" pattern="#/[A-Za-z0-9_\\/\\-]{0,120}" aria-describedby="ann-link-hint"><span class="hint" id="ann-link-hint">Opțional, o pagină din site, de forma #/trasee.</span></label>
      <label class="field">Breasla <select class="select" name="guild">${options(GUILDS)}</select></label>
      <label class="field">Nivel minim <select class="select" name="minTier">${options(TIERS)}</select></label>
      <label class="check"><input type="checkbox" name="verifiedOnly" checked> Doar membrii cu email confirmat</label>
      <div class="span-2" data-ann-error></div>
      <div class="span-2"><button class="btn btn-primary" type="submit">${icon('eye')} Previzualizează destinatarii</button></div>
    </form>
    <h2>Istoric</h2><div data-ann-history></div>
  </div>`);
  renderHistory();

  const form = qs('[data-ann-form]', root);
  const draft = () => {
    const value = formData(form);
    return { title: value.title, body: value.body, link: value.link, guild: value.guild, minTier: value.minTier,
      verifiedOnly: form.elements.namedItem('verifiedOnly').checked };
  };

  offs.push(on(root, 'submit', '[data-ann-form]', (event) => {
    event.preventDefault();
    if (!active()) return;
    if (!form.reportValidity()) return;
    const button = qs('[type="submit"]', form);
    busy(button, async () => {
      try {
        const body = draft();
        const preview = await post('/admin/announcements/preview', body, { signal });
        if (!active()) return;
        mount(qs('[data-ann-error]', root), '');
        if (!preview.recipients) {
          mount(qs('[data-ann-error]', root), html`<p class="callout is-warning" role="alert">Niciun membru nu corespunde filtrelor alese.</p>`);
          return;
        }
        const confirmed = await openDialog({
          title: `Trimiți anunțul către ${num(preview.recipients)} membri?`,
          content: html`<div class="stack-sm"><article class="card card-pad stack-sm"><strong>📣 ${preview.title}</strong>${preview.body ? html`<p>${preview.body}</p>` : ''}${preview.link ? html`<p class="small muted">${preview.link}</p>` : ''}</article>
            <p class="small muted">Public: ${audienceText(preview)}. Dacă publicul sau textul se schimbă până la confirmare, trimiterea este refuzată.</p></div>`,
          footer: html`<button class="btn btn-ghost" type="button" data-close>Renunță</button><button class="btn btn-primary" type="button" data-confirm-ann>${icon('send')} Trimite anunțul</button>`,
          onMount: (dlg, close) => qs('[data-confirm-ann]', dlg).addEventListener('click', () => close(true)),
        });
        if (confirmed !== true || !active()) return;
        const result = await post('/admin/announcements', { ...body, previewVersion: preview.previewVersion }, { signal });
        if (!active()) return;
        toastOk(result.message || 'Anunțul a fost trimis.');
        form.reset();
        history = await get('/admin/announcements', { signal });
        if (active()) renderHistory();
      } catch (error) {
        if (!active()) return;
        if (error.code === 'ANNOUNCEMENT_CHANGED') mount(qs('[data-ann-error]', root), html`<p class="callout is-warning" role="alert">${error.message}</p>`);
        else handleError(error);
      }
    });
  }));
  return () => offs.forEach((off) => off());
}
