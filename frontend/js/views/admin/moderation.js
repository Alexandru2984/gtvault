import { get, post, enc } from '../../api.js';
import { html, mount, join, qs, on, formData } from '../../dom.js';
import { emptyState, skeletonPage, stars, PROPOSAL_STATUS } from '../../components.js';
import { dateTime, num } from '../../format.js';
import { icon } from '../../icons.js';
import { setQuery } from '../../router.js';
import { busy, handleError, toastOk } from '../../ui.js';
import { REPORT_REASONS } from '../../product-questions.js';

const TABS = { intrebari: 'Fără răspuns', raportate: 'Raportate', propuneri: 'Propuneri' };
const KIND = { question: 'Întrebare', answer: 'Răspuns', review: 'Recenzie' };
const HIDE_TITLE = { question: 'Ascunzi întrebarea?', answer: 'Ascunzi răspunsul?', review: 'Ascunzi recenzia?' };
const moderateUrl = (kind, id) => `/admin/${kind === 'question' ? 'questions' : kind === 'answer' ? 'answers' : 'reviews'}/${enc(id)}/moderate`;
const reasonsText = (csv) => String(csv || '').split(',').filter(Boolean).map((r) => REPORT_REASONS[r] || r).join(' · ');

/** Coada de moderare: intrebari fara raspuns, continut raportat si propuneri in asteptare. */
export async function adminModeration(root, { query, signal, active, openDialog }) {
  let tab = Object.hasOwn(TABS, query.tab) ? query.tab : 'intrebari';
  let data = null;
  const offs = [];
  mount(root, skeletonPage());

  async function load() {
    const [unanswered, qa, reviews, proposals] = await Promise.all([
      get('/admin/qa/unanswered', { signal }),
      get('/admin/qa/reported', { signal }),
      get('/admin/reviews/reported', { signal }),
      get('/admin/proposals?status=PENDING', { signal }),
    ]);
    if (!active()) return;
    const reported = [...qa, ...reviews.map((r) => ({ ...r, kind: 'review', body: r.comment }))]
      .sort((a, b) => Number(b.reports) - Number(a.reports) || Date.parse(b.last_report_at) - Date.parse(a.last_report_at));
    data = { unanswered, reported, proposals };
    render();
  }

  const productLink = (row, anchor) => html`<a href="/produs/${enc(row.reward_id)}#${anchor}">${row.reward_name}</a>`;

  function unansweredItem(q) {
    return html`<article class="card admin-item stack-sm">
      <div class="admin-item-head"><strong>${productLink(q, 'intrebari')}</strong><span class="small muted">${dateTime(q.created_at)}</span></div>
      <p class="qa-question">${q.body}</p>
      <p class="small muted">Întrebat de ${q.user_name}</p>
      <form class="stack stack-sm" data-mod-answer="${q.id}" novalidate>
        <label class="field"><span class="sr-only">Răspuns oficial</span>
          <textarea class="textarea" name="body" rows="2" minlength="2" maxlength="600" required placeholder="Răspunsul oficial al echipei"></textarea></label>
        <div><button class="btn btn-primary btn-sm" type="submit">${icon('send')} Răspunde oficial</button></div>
      </form>
    </article>`;
  }

  function reportedItem(row) {
    return html`<article class="card admin-item stack-sm">
      <div class="admin-item-head">
        <span class="row"><span class="tag">${KIND[row.kind]}</span>${row.hidden ? html`<span class="tag tag-danger">Ascuns</span>` : ''}</span>
        <span class="tag tag-danger">${icon('flag')} ${num(row.reports)}</span>
      </div>
      <p class="small">${productLink(row, row.kind === 'review' ? 'recenzii' : 'intrebari')} · ${row.user_name} · ${dateTime(row.created_at)}</p>
      ${row.kind === 'answer' && row.question ? html`<p class="small muted">La întrebarea: „${row.question}”</p>` : ''}
      ${row.kind === 'review' ? html`<div>${stars(row.rating)}</div>` : ''}
      <p class="qa-body">${row.body}</p>
      <p class="small muted">Motive: ${reasonsText(row.reasons)}</p>
      <div class="row">
        ${!row.hidden ? html`<button class="btn btn-danger btn-sm" type="button" data-mod-hide="${row.id}" data-kind="${row.kind}">${icon('eyeOff')} Ascunde</button>` : ''}
        <button class="btn btn-secondary btn-sm" type="button" data-mod-approve="${row.id}" data-kind="${row.kind}">${icon('check')} ${row.hidden ? 'Fă vizibil' : 'E în regulă'}</button>
      </div>
    </article>`;
  }

  function proposalItem(p) {
    return html`<article class="card admin-item stack-sm">
      <div class="admin-item-head"><strong>${p.title}</strong><span class="tag">${num(p.votes_count)} voturi</span></div>
      <p class="small muted">${p.category} · ${p.user_name} · ${dateTime(p.created_at)}</p>
      <p class="qa-body">${p.description}</p>
      <form class="form-grid" data-mod-proposal="${p.id}">
        <label class="field">Decizie <select class="select" name="status">
          ${join(['APPROVED', 'IMPLEMENTED', 'REJECTED'], (s) => html`<option value="${s}">${PROPOSAL_STATUS[s].label}</option>`)}</select></label>
        <label class="field">Notă pentru autor <input class="input" name="note" maxlength="255"></label>
        <div class="span-2"><button class="btn btn-primary btn-sm" type="submit">Salvează decizia</button></div>
      </form>
    </article>`;
  }

  function render() {
    if (!active() || !data) return;
    setQuery({ tab: tab === 'intrebari' ? undefined : tab });
    const counts = { intrebari: data.unanswered.length, raportate: data.reported.filter((r) => !r.hidden).length, propuneri: data.proposals.length };
    const list = tab === 'intrebari' ? data.unanswered : tab === 'raportate' ? data.reported : data.proposals;
    const renderItem = tab === 'intrebari' ? unansweredItem : tab === 'raportate' ? reportedItem : proposalItem;
    const empty = { intrebari: 'Toate întrebările au răspuns', raportate: 'Nimic raportat', propuneri: 'Nicio propunere în așteptare' }[tab];
    mount(root, html`<div class="stack">
      <p class="muted">Răspunsurile date de aici apar pe pagina produsului ca răspunsuri oficiale. Ascunderile și aprobările sunt consemnate în jurnal.</p>
      <div class="tabs" role="tablist" aria-label="Coada de moderare">
        ${join(Object.entries(TABS), ([key, label]) => html`<button type="button" role="tab" data-mod-tab="${key}" aria-selected="${String(key === tab)}">${label}${counts[key] ? html` <span class="count-pill">${num(counts[key])}</span>` : ''}</button>`)}
      </div>
      ${list.length ? html`<div class="admin-card-list">${join(list, renderItem)}</div>` : emptyState({ icon: '✅', title: empty })}
    </div>`);
  }

  async function act(button, request, message) {
    await busy(button, async () => {
      try {
        const result = await request();
        if (!active()) return;
        toastOk(result?.message || message);
        await load();
      } catch (error) {
        if (active()) handleError(error);
      }
    });
  }

  offs.push(on(root, 'click', '[data-mod-tab]', (e, b) => { tab = b.dataset.modTab; render(); }));
  offs.push(on(root, 'submit', '[data-mod-answer]', (e, form) => {
    e.preventDefault();
    const body = String(formData(form).body || '').trim();
    if (body.length < 2) { qs('textarea', form).focus(); return; }
    act(qs('[type=submit]', form), () => post(`/questions/${enc(form.dataset.modAnswer)}/answers`, { body }), 'Răspunsul oficial a fost publicat.');
  }));
  offs.push(on(root, 'click', '[data-mod-hide]', async (e, b) => {
    const reason = await openDialog({
      title: HIDE_TITLE[b.dataset.kind],
      content: html`<form id="mod-hide-form" class="stack"><p class="muted">Autorul primește o notificare cu motivul. Acțiunea apare în jurnal.</p>
        <label class="field">Motiv (opțional) <input class="input" name="reason" maxlength="200"></label></form>`,
      footer: html`<button class="btn btn-ghost" type="button" data-close>Renunță</button><button class="btn btn-danger" type="submit" form="mod-hide-form">Ascunde</button>`,
      onMount: (dlg, close) => qs('#mod-hide-form', dlg).addEventListener('submit', (ev) => { ev.preventDefault(); close({ reason: formData(ev.target).reason || '' }); }),
    });
    if (!reason || !active()) return;
    act(b, () => post(moderateUrl(b.dataset.kind, b.dataset.modHide), { hidden: true, reason: reason.reason }), 'Conținutul a fost ascuns.');
  }));
  offs.push(on(root, 'click', '[data-mod-approve]', (e, b) => {
    act(b, () => post(moderateUrl(b.dataset.kind, b.dataset.modApprove), { hidden: false }), 'Rapoartele au fost închise.');
  }));
  offs.push(on(root, 'submit', '[data-mod-proposal]', (e, form) => {
    e.preventDefault();
    const body = formData(form);
    act(qs('[type=submit]', form), () => post(`/admin/proposals/${enc(form.dataset.modProposal)}/status`, body), 'Decizia a fost salvată.');
  }));

  await load();
  return () => offs.forEach((off) => off());
}
