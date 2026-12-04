import { html, mount, join, qs, on, formData } from './dom.js';
import { get, post, del, enc } from './api.js';
import { icon } from './icons.js';
import { plural, timeAgo } from './format.js';
import { avatar, loginPrompt } from './components.js';
import { isAdmin, isAuthed, state } from './store.js';
import { navigate } from './router.js';
import { busy, confirmDialog, handleError, modal, toastOk } from './ui.js';

export const REPORT_REASONS = {
  SPAM: 'Spam sau reclamă', OFFENSIVE: 'Limbaj ofensator', OFF_TOPIC: 'Nu e despre produs', FAKE: 'Conținut fals sau înșelător', OTHER: 'Alt motiv',
};
const PAGE_SIZE = 5;
const VISIBLE_ANSWERS = 3;
const DEFAULT_LIMITS = { questionMin: 10, questionMax: 300, answerMin: 2, answerMax: 600 };

/** Dialogul de raportare, comun pentru recenzii, intrebari si raspunsuri. Intoarce motivul sau undefined. */
export function askReportReason({ title, intro }) {
  return modal({
    title,
    content: html`<p class="muted">${intro}</p>
      <form id="rep-form" class="stack stack-sm">${join(Object.entries(REPORT_REASONS), ([k, v], i) => html`<label class="check"><input type="radio" name="reason" value="${k}" ${i === 0 ? 'checked' : ''}> ${v}</label>`)}</form>`,
    footer: html`<button class="btn btn-ghost" type="button" data-close>Renunță</button><button class="btn btn-danger" type="submit" form="rep-form">Trimite raportul</button>`,
    onMount: (dlg, close) => qs('#rep-form', dlg).addEventListener('submit', (ev) => { ev.preventDefault(); close(formData(ev.target).reason); }),
  });
}

/** Lista raspunsurilor afisate: primele cateva, sau toate daca intrebarea a fost extinsa. */
export function visibleAnswers(answers, expanded) {
  return expanded ? answers : answers.slice(0, VISIBLE_ANSWERS);
}

/** Adauga pagina noua fara dubluri (intre timp pot aparea intrebari noi care deplaseaza paginile). */
export function mergeQuestions(current, incoming) {
  const seen = new Set(current.map((q) => q.id));
  return current.concat(incoming.filter((q) => !seen.has(q.id)));
}

function authorLine(author) {
  const name = author?.name || 'Membru';
  return html`<span class="qa-author">${avatar(author?.avatar, name, 'xs')}${author?.id
    ? html`<a href="/membru/${enc(author.id)}">${name}</a>` : html`<span>${name}</span>`}${author?.tierIcon ? html`<span aria-hidden="true">${author.tierIcon}</span>` : ''}</span>`;
}

export async function productQuestions(root, { reward, signal, alive }) {
  const box = qs('[data-qa-box]', root);
  const countEl = qs('[data-qa-count]', root);
  const st = { page: 0, total: 0, items: [], limits: DEFAULT_LIMITS, answering: null, expanded: new Set() };
  const offs = [];
  let disposed = false;
  const live = () => !disposed && alive();
  const loginPath = `/produs/${reward.id}#intrebari`;
  const requireLogin = () => {
    if (isAuthed()) return false;
    navigate(`/autentificare?next=${enc(loginPath)}`);
    return true;
  };

  async function load(append = false) {
    const token = state.sessionId;
    const d = await get(`/rewards/${enc(reward.id)}/questions?page=${st.page}&size=${PAGE_SIZE}`, { signal });
    if (!live() || state.sessionId !== token) return;
    st.total = d.total || 0;
    st.limits = { ...DEFAULT_LIMITS, ...(d.limits || {}) };
    st.items = append ? mergeQuestions(st.items, d.items || []) : d.items || [];
    render();
  }

  function askBlock() {
    if (!isAuthed()) return loginPrompt('Intră în cont ca să pui o întrebare despre acest premiu.', loginPath);
    const { questionMin, questionMax } = st.limits;
    return html`<form class="qa-ask stack stack-sm" id="qa-ask-form" novalidate>
      <label for="qa-ask"><strong>Ai o întrebare?</strong> <span class="small muted">Răspund membrii care au primit premiul și echipa RewardHub.</span></label>
      <textarea class="textarea" id="qa-ask" name="body" rows="2" minlength="${questionMin}" maxlength="${questionMax}" required placeholder="De exemplu: ce mărimi sunt disponibile?"></textarea>
      <div class="row-between small">
        <span class="hint"><span data-qa-len>0</span>/${questionMax}</span>
        <button class="btn btn-primary btn-sm" type="submit">${icon('send')} Întreabă</button>
      </div>
      <span class="error" data-qa-error hidden></span>
    </form>`;
  }

  function answerItem(a) {
    return html`<div class="qa-a ${a.official ? 'is-official' : ''}">
      <span class="qa-mark qa-mark-a" aria-hidden="true">R</span>
      <div class="grow stack stack-xs">
        <div class="qa-meta small">
          ${authorLine(a.author)}
          ${a.official ? html`<span class="tag tag-gold">${icon('shield')} Răspuns oficial</span>` : ''}
          ${a.verified ? html`<span class="tag tag-success">${icon('check')} A primit premiul</span>` : ''}
          <span class="muted">${timeAgo(a.createdAt)}</span>
        </div>
        <p class="qa-body">${a.body}</p>
        <div class="qa-actions">
          ${a.mine
            ? html`${a.helpfulCount ? html`<span class="small muted">${plural(a.helpfulCount, 'membru l-a găsit util', 'membri l-au găsit util')}</span>` : ''}
              <button class="btn btn-ghost btn-sm" type="button" data-qa-del-a="${a.id}">${icon('trash')} Șterge</button>`
            : html`<button class="btn btn-ghost btn-sm" type="button" data-qa-helpful="${a.id}" aria-pressed="${String(Boolean(a.votedHelpful))}">${icon('thumbsUp')} Util${a.helpfulCount ? html` · <span class="tnum">${a.helpfulCount}</span>` : ''}</button>
              <button class="btn btn-ghost btn-sm" type="button" data-qa-report-a="${a.id}">${icon('flag')} Raportează</button>`}
        </div>
      </div>
    </div>`;
  }

  function answerForm(q) {
    const { answerMin, answerMax } = st.limits;
    return html`<form class="qa-answer-form stack stack-sm" id="qa-answer-form" data-question="${q.id}" novalidate>
      <label for="qa-answer-text" class="small"><strong>Răspunsul tău</strong>${isAdmin() ? html` <span class="muted">· apare ca răspuns oficial când sesiunea are verificarea în doi pași</span>` : ''}</label>
      <textarea class="textarea" id="qa-answer-text" name="body" rows="3" minlength="${answerMin}" maxlength="${answerMax}" required placeholder="Împărtășește ce știi despre acest premiu."></textarea>
      <span class="error" data-qa-answer-error hidden></span>
      <div class="row">
        <button class="btn btn-primary btn-sm" type="submit">Publică răspunsul</button>
        <button class="btn btn-ghost btn-sm" type="button" data-qa-answer-cancel>Renunță</button>
      </div>
    </form>`;
  }

  function questionItem(q) {
    const expanded = st.expanded.has(q.id);
    const shown = visibleAnswers(q.answers || [], expanded);
    const hiddenCount = (q.answers || []).length - shown.length;
    const answeredByMe = (q.answers || []).some((a) => a.mine);
    const canAnswer = isAuthed() && (!q.mine || isAdmin()) && !answeredByMe;
    return html`<article class="qa" data-question-id="${q.id}">
      <div class="qa-q">
        <span class="qa-mark" aria-hidden="true">Î</span>
        <div class="grow stack stack-xs">
          <p class="qa-body qa-question">${q.body}</p>
          <div class="qa-meta small">${authorLine(q.author)}<span class="muted">${timeAgo(q.createdAt)} · ${plural(q.answerCount, 'răspuns', 'răspunsuri')}</span></div>
        </div>
      </div>
      ${shown.length ? html`<div class="qa-answers">${join(shown, answerItem)}</div>`
        : html`<p class="small muted qa-empty">Încă nu există răspunsuri.${q.mine ? ' Te anunțăm imediat ce apare unul.' : ''}</p>`}
      ${hiddenCount > 0 || expanded && (q.answers || []).length > VISIBLE_ANSWERS
        ? html`<button class="btn btn-link btn-sm" type="button" data-qa-expand="${q.id}" aria-expanded="${String(expanded)}">${expanded ? 'Arată mai puține răspunsuri' : `Vezi încă ${plural(hiddenCount, 'răspuns', 'răspunsuri')}`}</button>` : ''}
      <div class="qa-actions">
        ${canAnswer && st.answering !== q.id ? html`<button class="btn btn-secondary btn-sm" type="button" data-qa-answer="${q.id}">${icon('message')} Răspunde</button>` : ''}
        ${q.mine
          ? html`<button class="btn btn-ghost btn-sm" type="button" data-qa-del-q="${q.id}">${icon('trash')} Șterge întrebarea</button>`
          : html`<button class="btn btn-ghost btn-sm" type="button" data-qa-report-q="${q.id}">${icon('flag')} Raportează</button>`}
      </div>
      ${st.answering === q.id ? answerForm(q) : ''}
    </article>`;
  }

  function render() {
    // Re-randarea (de exemplu dupa un vot) nu trebuie sa piarda textul inceput.
    const askDraft = qs('#qa-ask', box)?.value || '';
    const answerDraft = qs('#qa-answer-text', box)?.value || '';
    const hasMore = (st.page + 1) * PAGE_SIZE < st.total && st.items.length < st.total;
    if (countEl) countEl.textContent = st.total ? plural(st.total, 'întrebare', 'întrebări') : '';
    mount(box, html`<div class="stack stack-lg">
      ${askBlock()}
      ${st.items.length ? html`<div class="qa-list">${join(st.items, questionItem)}</div>`
        : html`<p class="muted">Nicio întrebare încă. Dacă vrei să afli ceva înainte să revendici premiul, întreabă comunitatea.</p>`}
      ${hasMore ? html`<div class="load-more"><button class="btn btn-secondary" type="button" data-qa-more>Mai multe întrebări</button></div>` : ''}
    </div>`);
    const ask = qs('#qa-ask', box);
    if (ask && askDraft) { ask.value = askDraft; updateLength(ask); }
    const answer = qs('#qa-answer-text', box);
    if (answer && answerDraft) answer.value = answerDraft;
  }

  function updateLength(textarea) {
    const len = qs('[data-qa-len]', box);
    if (len) len.textContent = String(textarea.value.length);
  }

  const findQuestion = (id) => st.items.find((q) => q.id === id);
  const findAnswer = (id) => {
    for (const q of st.items) {
      const a = (q.answers || []).find((x) => x.id === id);
      if (a) return { q, a };
    }
    return null;
  };
  const showError = (el, message) => { if (el) { el.textContent = message; el.hidden = false; } };

  offs.push(on(box, 'input', '#qa-ask', (e, t) => updateLength(t)));
  offs.push(on(box, 'submit', '#qa-ask-form', async (e, form) => {
    e.preventDefault();
    const body = String(formData(form).body || '').trim();
    const err = qs('[data-qa-error]', form);
    if (body.length < st.limits.questionMin) return showError(err, `Întrebarea trebuie să aibă cel puțin ${st.limits.questionMin} caractere.`);
    await busy(qs('[type=submit]', form), async () => {
      try {
        const token = state.sessionId;
        await post(`/rewards/${enc(reward.id)}/questions`, { body });
        if (!live() || state.sessionId !== token) return;
        qs('#qa-ask', form).value = '';
        toastOk('Întrebarea a fost publicată. Te anunțăm când primești un răspuns.', { icon: '💬' });
        st.page = 0;
        await load();
      } catch (ex) { if (live()) showError(err, ex.message); }
    });
  }));
  offs.push(on(box, 'click', '[data-qa-answer]', (e, b) => {
    st.answering = b.dataset.qaAnswer;
    render();
    qs('#qa-answer-text', box)?.focus();
  }));
  offs.push(on(box, 'click', '[data-qa-answer-cancel]', () => {
    st.answering = null;
    const text = qs('#qa-answer-text', box);
    if (text) text.value = '';
    render();
  }));
  offs.push(on(box, 'submit', '#qa-answer-form', async (e, form) => {
    e.preventDefault();
    const body = String(formData(form).body || '').trim();
    const err = qs('[data-qa-answer-error]', form);
    if (body.length < st.limits.answerMin) return showError(err, 'Scrie un răspuns.');
    const questionId = form.dataset.question;
    await busy(qs('[type=submit]', form), async () => {
      try {
        const token = state.sessionId;
        const created = await post(`/questions/${enc(questionId)}/answers`, { body });
        if (!live() || state.sessionId !== token) return;
        const q = findQuestion(questionId);
        if (q) {
          q.answers = [...(q.answers || []), created];
          q.answerCount = (q.answerCount || 0) + 1;
          st.expanded.add(questionId);
        }
        st.answering = null;
        qs('#qa-answer-text', form).value = '';
        render();
        toastOk(created.official ? 'Răspunsul oficial a fost publicat.' : 'Mulțumim! Răspunsul tău a fost publicat.', { icon: '💬' });
      } catch (ex) { if (live()) showError(err, ex.message); }
    });
  }));
  offs.push(on(box, 'click', '[data-qa-expand]', (e, b) => {
    const id = b.dataset.qaExpand;
    if (st.expanded.has(id)) st.expanded.delete(id); else st.expanded.add(id);
    render();
  }));
  offs.push(on(box, 'click', '[data-qa-helpful]', async (e, b) => {
    if (requireLogin()) return;
    await busy(b, async () => {
      try {
        const token = state.sessionId;
        const res = await post(`/answers/${enc(b.dataset.qaHelpful)}/helpful`);
        if (!live() || state.sessionId !== token) return;
        const found = findAnswer(b.dataset.qaHelpful);
        if (found) { found.a.votedHelpful = res.helpful; found.a.helpfulCount = res.helpfulCount; }
        render();
      } catch (ex) { if (live()) handleError(ex); }
    });
  }));
  const remove = (kind) => async (e, b) => {
    const question = kind === 'q';
    const id = question ? b.dataset.qaDelQ : b.dataset.qaDelA;
    const ok = await confirmDialog({
      title: question ? 'Ștergi întrebarea?' : 'Ștergi răspunsul?',
      body: question ? 'Întrebarea dispare definitiv, împreună cu răspunsurile primite.' : 'Răspunsul dispare definitiv.',
      confirmText: 'Șterge',
      danger: true,
    });
    if (!ok || !live()) return;
    await busy(b, async () => {
      try {
        const token = state.sessionId;
        const res = await del(question ? `/questions/${enc(id)}` : `/answers/${enc(id)}`);
        if (!live() || state.sessionId !== token) return;
        toastOk(res.message);
        st.page = 0;
        await load();
      } catch (ex) { if (live()) handleError(ex); }
    });
  };
  offs.push(on(box, 'click', '[data-qa-del-q]', remove('q')));
  offs.push(on(box, 'click', '[data-qa-del-a]', remove('a')));
  const report = (kind) => async (e, b) => {
    if (requireLogin()) return;
    const question = kind === 'q';
    const reason = await askReportReason({
      title: question ? 'Raportează întrebarea' : 'Raportează răspunsul',
      intro: 'Ne ajuți să păstrăm discuțiile utile și corecte. Alege motivul:',
    });
    if (!reason || !live()) return;
    try {
      const id = question ? b.dataset.qaReportQ : b.dataset.qaReportA;
      const res = await post(question ? `/questions/${enc(id)}/report` : `/answers/${enc(id)}/report`, { reason });
      if (!live()) return;
      toastOk(res.message, { icon: '🛡️' });
      b.disabled = true;
    } catch (ex) { if (live()) handleError(ex); }
  };
  offs.push(on(box, 'click', '[data-qa-report-q]', report('q')));
  offs.push(on(box, 'click', '[data-qa-report-a]', report('a')));
  offs.push(on(box, 'click', '[data-qa-more]', (e, b) => busy(b, async () => {
    st.page += 1;
    try { await load(true); } catch (ex) { st.page -= 1; if (live()) handleError(ex); }
  })));

  try {
    await load();
  } catch (err) {
    if (err?.name !== 'AbortError' && live()) mount(box, html`<p class="muted">Nu am putut încărca întrebările. ${err.message}</p>`);
  }
  return () => { disposed = true; offs.forEach((off) => off()); };
}
