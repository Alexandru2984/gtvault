import { html, mount, join, qs, on, vars } from '../dom.js';
import { get, post, enc, isAbort } from '../api.js';
import { icon } from '../icons.js';
import { num, plural } from '../format.js';
import { apAmount, countdownEl, emptyState, loginPrompt, progress, skeletonPage } from '../components.js';
import { setMeta } from '../seo.js';
import { setQuery } from '../router.js';
import { isAuthed, state } from '../store.js';
import { busy, celebrate, handleError, modal, toast, toastOk } from '../ui.js';

const HEX = /^#[0-9a-fA-F]{3,8}$/;
const safeColor = (c, fallback = '#244bea') => (HEX.test(c || '') ? c : fallback);
const LETTERS = ['A', 'B', 'C', 'D', 'E', 'F'];
const SEVERITY_TAG = {
  CRITIC: 'tag-hot',
  RIDICAT: 'tag-warning',
  MEDIU: 'tag-info',
};

export default async function skills({ root, query, signal, alive }) {
  setMeta({
    title: 'Arborele de Skilluri & Code Bug Hunter',
    description: 'Parcurge traseele tehnice Java, Frontend, Python și DevOps, rezolvă provocarea zilnică Code Bug Hunter și câștigă puncte de activitate (AP).',
  });
  mount(root, skeletonPage());
  const ownerToken = state.sessionId;
  let disposed = false;
  const active = () => !disposed && alive() && state.sessionId === ownerToken;
  const dialogs = new Set();

  let data;
  try {
    data = await get('/skills', { signal });
  } catch (err) {
    if (isAbort(err)) return undefined;
    throw err;
  }
  if (!active()) return undefined;

  let trackFilter = query.track && (data.tracks || []).some((t) => t.id === query.track) ? query.track : 'ALL';
  let selectedLine = data.bugHunter?.selectedLine || null;
  let selectedFix = data.bugHunter?.selectedFix ?? null;
  let bugResult = null;

  async function refreshOverview() {
    if (!active()) return;
    try {
      data = await get('/skills', { signal });
    } catch { /* păstrăm starea curentă */ }
  }

  function render() {
    if (!active()) return;
    const summary = data.summary || {};
    const tracks = data.tracks || [];
    const visibleTracks = trackFilter === 'ALL' ? tracks : tracks.filter((t) => t.id === trackFilter);
    const bh = data.bugHunter;
    const authed = isAuthed();

    mount(root, html`<div class="page skills-page">
      <div class="page-head">
        <div>
          <span class="eyebrow">Învățare aplicată · Generația Tech</span>
          <h1>Arborele de Skilluri</h1>
          <p>Aprofundează concepte reale de inginerie software, deblochează nivelurile de la Inițiat la Arhitect și vânează vulnerabilități zilnice în cod.</p>
        </div>
        ${bh?.resetsAt ? countdownEl(bh.resetsAt, { prefix: 'Provocare nouă în' }) : ''}
      </div>

      ${!authed ? loginPrompt('Intră în cont pentru a-ți salva progresul pe traseele tehnice și pentru a primi AP din module și Code Bug Hunter.', '/trasee') : ''}

      <div class="kpis">
        <div class="kpi">
          <span class="kpi-label">Module promovate</span>
          <span class="kpi-value">${num(summary.completedModules || 0)}/${num(summary.totalModules || 12)}</span>
          <span class="kpi-sub">${num(summary.masteryPercent || 0)}% arbore completat</span>
        </div>
        <div class="kpi">
          <span class="kpi-label">Specializare dominantă</span>
          <span class="kpi-value">${summary.dominantTrack ? html`${summary.dominantTrack.icon} ${summary.dominantTrack.title.split('&')[0].trim()}` : 'În formare'}</span>
          <span class="kpi-sub">${summary.dominantTrack ? 'după XP tehnic acumulat' : 'promovează primul modul'}</span>
        </div>
        <div class="kpi">
          <span class="kpi-label">Bug-uri vânate</span>
          <span class="kpi-value">🐞 ${num(summary.bugHunterSolves || 0)}</span>
          <span class="kpi-sub">în Code Bug Hunter</span>
        </div>
        <div class="kpi">
          <span class="kpi-label"> Cotă module azi</span>
          <span class="kpi-value">${num(summary.dailyRewardsLeft ?? 3)}/${num(summary.dailyRewardLimit || 3)}</span>
          <span class="kpi-sub">recompense disponibile azi</span>
        </div>
      </div>

      ${bh ? bugHunterSection(bh, authed) : ''}

      <section class="section" id="arbore" aria-labelledby="tree-h">
        <div class="section-head">
          <div>
            <h2 id="tree-h">Trasee tehnice & certificări interne</h2>
            <p class="small muted">Fiecare traseu are 3 trepte secvențiale: Inițiat → Practicant → Arhitect (+bonus la finalizarea traseului).</p>
          </div>
          <div class="chips" role="group" aria-label="Filtrează traseele">
            <button class="chip" type="button" data-track-filter="ALL" aria-pressed="${String(trackFilter === 'ALL')}">Toate (${tracks.length})</button>
            ${join(tracks, (t) => html`<button class="chip" type="button" data-track-filter="${t.id}" aria-pressed="${String(trackFilter === t.id)}">${t.icon} ${t.title.split('&')[0].trim()} <span class="n">${t.completedModules}/${t.totalModules}</span></button>`)}
          </div>
        </div>
        ${visibleTracks.length ? html`<div class="skill-tracks-grid">${join(visibleTracks, trackCard)}</div>`
          : emptyState({ icon: '🧭', title: 'Niciun traseu selectat' })}
      </section>
    </div>`);
  }

  function bugHunterSection(bh, authed) {
    const done = Boolean(bh.alreadyPlayed || bugResult);
    const res = bugResult || bh;
    const buggyLine = done ? res.buggyLine : null;
    const correctFix = done ? res.correctFix : null;
    const pickedLine = done ? res.selectedLine : selectedLine;
    const pickedFix = done ? res.selectedFix : selectedFix;
    const solved = done ? Boolean(res.solved) : false;
    const won = done ? (res.rewardPoints || 0) : 0;

    return html`<section class="card card-pad stack bug-hunter-card" id="bughunter" aria-labelledby="bh-h">
      <div class="row-between">
        <div class="row">
          <span class="tag ${SEVERITY_TAG[bh.severity] || 'tag-warning'}">${icon('bug')} Code Bug Hunter · ${bh.severity}</span>
          <span class="tag tag-brand">${bh.trackIcon} ${bh.language}</span>
        </div>
        <div class="row">
          <span class="tag tag-gold">Până la +${num(bh.fullReward)} AP</span>
          ${bh.solversToday ? html`<span class="xsmall muted">${plural(bh.solversToday, 'membru l-a', 'membri l-au')} rezolvat azi</span>` : ''}
        </div>
      </div>

      <div>
        <h2 class="card-title" id="bh-h">${bh.title}</h2>
        <p class="small muted mt-1">${bh.context}</p>
      </div>

      <div class="stack stack-sm">
        <div class="row-between small">
          <strong>1. ${done ? 'Linia cu vulnerabilitatea / eroarea:' : 'Atinge linia din cod care conține problema:'}</strong>
          ${pickedLine ? html`<span class="tag ${done ? (pickedLine === buggyLine ? 'tag-success' : 'tag-danger') : 'tag-brand'}">Linia ${pickedLine}${done && pickedLine !== buggyLine ? ` (corect: linia ${buggyLine})` : ''}</span>`
            : html`<span class="xsmall muted">Nicio linie selectată</span>`}
        </div>
        <div class="code-viewer" role="group" aria-label="Linii de cod sursă">
          ${join(bh.lines || [], (lineText, idx) => {
            const ln = idx + 1;
            const isPicked = pickedLine === ln;
            const isBuggy = done && buggyLine === ln;
            const isWrongPick = done && isPicked && buggyLine !== ln;
            return html`<button type="button"
              class="code-line ${isPicked && !done ? 'is-selected' : ''} ${isBuggy ? 'is-buggy' : ''} ${isWrongPick ? 'is-wrong' : ''}"
              data-bug-line="${ln}"
              aria-pressed="${String(isPicked)}"
              ${done || !authed ? 'disabled' : ''}>
              <span class="code-ln">${ln}</span>
              <code class="code-src">${lineText || ' '}</code>
            </button>`;
          })}
        </div>
      </div>

      <div class="stack stack-sm">
        <strong class="small">2. ${done ? 'Remedierea corectă:' : 'Alege remedierea corectă:'}</strong>
        <div class="quiz-opts" role="group" aria-label="Variante de remediere">
          ${join(bh.fixes || [], (fixText, idx) => {
            const isPicked = pickedFix === idx;
            const isRight = done && correctFix === idx;
            const isWrong = done && isPicked && correctFix !== idx;
            return html`<button type="button"
              class="quiz-opt ${isRight ? 'is-correct' : ''} ${isWrong ? 'is-wrong' : ''}"
              data-bug-fix="${idx}"
              aria-pressed="${String(isPicked)}"
              ${done || !authed ? 'disabled' : ''}>
              <span class="k">${LETTERS[idx] || String(idx + 1)}</span>
              <span>${fixText}
                ${done && isPicked ? html`<span class="small strong quiz-option-note">Alegerea ta</span>` : ''}
                ${done && isRight ? html`<span class="small strong quiz-option-note">Remedierea corectă</span>` : ''}
              </span>
            </button>`;
          })}
        </div>
      </div>

      ${done ? html`<div class="callout ${solved ? 'is-success' : won > 0 ? '' : 'is-warning'}">
        ${icon(solved ? 'check' : 'info')}
        <div class="stack stack-xs">
          <strong>${solved ? `Rezolvat complet! +${num(won)} AP` : won > 0 ? `Remediere corectă! +${num(won)} AP (bug-ul era la linia ${buggyLine})` : `Bug-ul se afla la linia ${buggyLine}.`}</strong>
          <p class="small">${res.explanation || bh.explanation || ''}</p>
        </div>
      </div>` : html`<div class="row-between">
        <span class="small muted">Linie exactă + remediere = ${apAmount(bh.fullReward)} · doar remedierea = +${num(bh.partialReward)} AP</span>
        <button class="btn btn-primary" type="button" data-bug-submit ${!authed || !selectedLine || selectedFix == null ? 'disabled' : ''}>
          ${icon('bug')} Trimite analiza
        </button>
      </div>`}
    </section>`;
  }

  function trackCard(t) {
    const color = safeColor(t.color);
    return html`<article class="card card-pad skill-track-card stack" data-vars="${vars({ '--c': color })}">
      <div class="row-between">
        <div class="row row-nowrap">
          <span class="skill-track-icon" aria-hidden="true">${t.icon}</span>
          <div class="min-w-0">
            <div class="row">
              <h3 class="h3">${t.title}</h3>
              <span class="tag ${t.mastered ? 'tag-gold' : 'tag-brand'}">${t.mastered ? '🏆 ' : ''}${t.rankTitle}</span>
            </div>
            <p class="small muted">${t.subtitle}</p>
          </div>
        </div>
        <span class="tag" title="Bonus acordat la promovarea tuturor modulelor traseului">+${num(t.trackBonus)} AP bonus final</span>
      </div>

      <div class="stack stack-xs">
        <div class="row-between xsmall">
          <span>Progres traseu: <strong>${t.completedModules}/${t.totalModules} module</strong></span>
          <span class="muted">${num(t.skillXp)} XP tehnic</span>
        </div>
        ${progress(t.masteryPercent || 0, t.mastered ? 'is-gold' : '', `Progres ${t.title}`)}
      </div>

      <ol class="skill-nodes">
        ${join(t.modules || [], (m) => html`<li class="skill-node ${m.completed ? 'is-done' : m.unlocked ? 'is-open' : 'is-locked'}">
          <div class="skill-node-badge" aria-hidden="true">${m.completed ? icon('check') : m.unlocked ? m.tier : icon('lock')}</div>
          <div class="skill-node-body stack stack-xs">
            <div class="row-between">
              <div class="row">
                <span class="xsmall strong uppercase muted">Nivelul ${m.tier} · ${m.tierLabel}</span>
                ${m.completed ? html`<span class="tag tag-success">Promovat (${m.score}/${m.totalQuestions})</span>`
                  : html`<span class="tag tag-gold">+${num(m.rewardPoints)} AP</span>`}
              </div>
              <span class="xsmall muted">minim ${m.passScore}/${m.totalQuestions} corecte</span>
            </div>
            <strong>${m.title}</strong>
            <p class="small muted">${m.summary}</p>
            <div class="row-between mt-1">
              <div class="row">${join(m.topics || [], (tp) => html`<span class="tag">${tp}</span>`)}</div>
              ${m.unlocked
                ? html`<button class="btn ${m.completed ? 'btn-secondary' : 'btn-primary'} btn-sm" type="button" data-open-module="${m.id}">
                    ${m.completed ? 'Recapitulează' : 'Începe modulul'}
                  </button>`
                : html`<button class="btn btn-ghost btn-sm" type="button" disabled>${icon('lock')} Blocat</button>`}
            </div>
          </div>
        </li>`)}
      </ol>
    </article>`;
  }

  async function openModuleModal(moduleId) {
    if (!active()) return;
    let mod;
    try {
      mod = await get(`/skills/modules/${enc(moduleId)}`, { signal });
    } catch (err) {
      if (active() && !isAbort(err)) handleError(err);
      return;
    }
    if (!active()) return;

    let picks = Array.from({ length: mod.questions.length }, () => null);
    let submission = null;

    await modal({
      title: `${mod.trackIcon} ${mod.title}`,
      size: 'lg',
      content: html`<div data-module-dialog></div>`,
      footer: html`<div class="row-between grow" data-module-footer></div>`,
      onMount: (dlg, close) => {
        dialogs.add(close);
        dlg.addEventListener('close', () => dialogs.delete(close), { once: true });
        const bodyEl = qs('[data-module-dialog]', dlg);
        const footEl = qs('[data-module-footer]', dlg);

        const draw = () => {
          const authed = isAuthed();
          const allAnswered = picks.every((p) => p !== null);
          const resultById = new Map((submission?.results || []).map((r) => [r.id, r]));

          mount(bodyEl, html`<div class="stack">
            <div class="row">
              <span class="tag tag-brand">Nivelul ${mod.tier} · ${mod.tierLabel}</span>
              <span class="tag">${mod.trackTitle}</span>
              ${mod.completed ? html`<span class="tag tag-success">Deja promovat</span>`
                : html`<span class="tag tag-gold">+${num(mod.rewardPoints)} AP${mod.trackBonus ? ` (+${num(mod.trackBonus)} AP bonus traseu)` : ''}</span>`}
            </div>

            <section class="callout stack stack-xs">
              <strong>📚 Reține înainte de test:</strong>
              <ul class="perks-list mt-1">
                ${join(mod.takeaways || [], (tk) => html`<li>${icon('check')}<span>${tk}</span></li>`)}
              </ul>
            </section>

            ${submission ? html`<div class="callout ${submission.passed ? 'is-success' : 'is-warning'}">
              ${icon(submission.passed ? 'check' : 'alert')}
              <div>
                <strong>${submission.message}</strong>
                <div class="xsmall muted">Scor obținut: ${submission.score}/${submission.totalQuestions} (prag promovare: ${submission.passScore}/${submission.totalQuestions})</div>
              </div>
            </div>` : ''}

            ${!authed ? loginPrompt('Autentifică-te pentru a trimite răspunsurile și a debloca nivelul următor.', '/trasee') : ''}

            <div class="stack stack-lg">
              ${join(mod.questions, (q, qi) => {
                const res = resultById.get(q.id);
                return html`<div class="stack stack-sm skill-question-block">
                  <p class="strong">${qi + 1}. ${q.question}</p>
                  <div class="quiz-opts" role="group" aria-label="Întrebarea ${qi + 1}">
                    ${join(q.options, (opt, oi) => {
                      const picked = picks[qi] === oi;
                      const isCorrect = res && res.correctIndex === oi;
                      const isWrong = res && picked && !res.correct;
                      return html`<button type="button"
                        class="quiz-opt ${isCorrect ? 'is-correct' : ''} ${isWrong ? 'is-wrong' : ''}"
                        data-mod-q="${qi}" data-mod-opt="${oi}"
                        aria-pressed="${String(picked)}"
                        ${submission || !authed || !mod.unlocked ? 'disabled' : ''}>
                        <span class="k">${LETTERS[oi] || String(oi + 1)}</span>
                        <span>${opt}</span>
                      </button>`;
                    })}
                  </div>
                  ${res ? html`<p class="small muted skill-explanation">${res.correct ? '✅ ' : '💡 '}${res.explanation}</p>` : ''}
                </div>`;
              })}
            </div>
          </div>`);

          mount(footEl, html`
            <span class="small muted">${submission
              ? (submission.passed ? 'Modul finalizat cu succes.' : 'Poți relua imediat testul.')
              : `Răspunsuri alese: ${picks.filter((p) => p !== null).length}/${mod.questions.length}`}</span>
            <div class="row">
              <button class="btn btn-ghost" type="button" data-close>${submission ? 'Închide' : 'Renunță'}</button>
              ${submission && !submission.passed ? html`<button class="btn btn-secondary" type="button" data-mod-retry>${icon('refresh')} Încearcă din nou</button>` : ''}
              ${!submission && authed && mod.unlocked ? html`<button class="btn btn-primary" type="button" data-mod-submit ${allAnswered ? '' : 'disabled'}>Verifică răspunsurile</button>` : ''}
            </div>`);
        };

        draw();

        on(dlg, 'click', '[data-mod-opt]', (e, btn) => {
          if (submission) return;
          const qi = Number(btn.dataset.modQ);
          const oi = Number(btn.dataset.modOpt);
          picks[qi] = oi;
          draw();
        });

        on(dlg, 'click', '[data-mod-retry]', () => {
          picks = Array.from({ length: mod.questions.length }, () => null);
          submission = null;
          draw();
          dlg.querySelector('.modal-body')?.scrollTo({ top: 0, behavior: 'smooth' });
        });

        on(dlg, 'click', '[data-mod-submit]', (e, btn) => busy(btn, async () => {
          try {
            if (!active()) return;
            const r = await post(`/skills/modules/${enc(mod.id)}/submit`, { version: mod.version, answers: picks }, { signal });
            if (!active()) return;
            submission = r;
            if (r.passed) {
              mod.completed = true;
              toastOk(r.message, { icon: '🧬' });
              await celebrate(r, { confettiOn: r.rewardPoints > 0 });
              await refreshOverview();
              render();
            } else {
              toast(r.message, { icon: '📚' });
            }
            draw();
            dlg.querySelector('.modal-body')?.scrollTo({ top: 0, behavior: 'smooth' });
          } catch (err) {
            if (!active() || isAbort(err)) return;
            handleError(err);
            if (err.code === 'MODULE_CHANGED') {
              close(false);
            }
          }
        }));
      },
    });
  }

  render();
  if (location.hash === '#bughunter') {
    qs('#bughunter', root)?.scrollIntoView({ block: 'start' });
  }

  const offs = [
    on(root, 'click', '[data-track-filter]', (e, btn) => {
      trackFilter = btn.dataset.trackFilter;
      setQuery({ track: trackFilter === 'ALL' ? '' : trackFilter });
      render();
    }),
    on(root, 'click', '[data-bug-line]', (e, btn) => {
      if (data.bugHunter?.alreadyPlayed || bugResult) return;
      selectedLine = Number(btn.dataset.bugLine);
      render();
    }),
    on(root, 'click', '[data-bug-fix]', (e, btn) => {
      if (data.bugHunter?.alreadyPlayed || bugResult) return;
      selectedFix = Number(btn.dataset.bugFix);
      render();
    }),
    on(root, 'click', '[data-bug-submit]', (e, btn) => busy(btn, async () => {
      const bh = data.bugHunter;
      if (!bh || !selectedLine || selectedFix == null) return;
      try {
        const r = await post('/skills/bug-hunter/submit', {
          challengeId: bh.challengeId,
          version: bh.version,
          line: selectedLine,
          fixIndex: selectedFix,
        }, { signal });
        if (!active()) return;
        bugResult = r;
        if (r.rewardPoints > 0) toastOk(r.message, { icon: '🐞' });
        else toast(r.message, { icon: '🔎' });
        await celebrate(r, { confettiOn: r.solved });
        await refreshOverview();
        render();
      } catch (err) {
        if (!active() || isAbort(err)) return;
        handleError(err);
        if (err.code === 'CHALLENGE_CHANGED' || err.code === 'ALREADY_ANSWERED') {
          bugResult = null;
          await refreshOverview();
          render();
        }
      }
    })),
    on(root, 'click', '[data-open-module]', (e, btn) => {
      openModuleModal(btn.dataset.openModule);
    }),
  ];

  return () => {
    disposed = true;
    for (const close of [...dialogs]) close();
    offs.forEach((off) => off());
  };
}

/** Componentă compactă pentru Matricea de Skilluri afișată pe Profil și Profilul Public. */
export function skillMatrixCard(skillsData, { editable = false } = {}) {
  if (!skillsData || !Array.isArray(skillsData.tracks)) return '';
  return html`<section class="card card-pad stack" aria-labelledby="sk-mat-h">
    <div class="row-between">
      <h2 class="card-title" id="sk-mat-h">🧬 Arbore de skilluri (${num(skillsData.completedModules || 0)}/${num(skillsData.totalModules || 12)})</h2>
      ${editable ? html`<a class="small strong" href="/trasee">Continuă traseele →</a>`
        : skillsData.bugHunterWins ? html`<span class="tag">🐞 ${plural(skillsData.bugHunterWins, 'bug vânat', 'bug-uri vânate')}</span>` : ''}
    </div>
    <div class="skill-matrix">
      ${join(skillsData.tracks, (t) => html`<div class="skill-matrix-row" data-vars="${vars({ '--c': safeColor(t.color) })}">
        <div class="row-between small">
          <span class="strong">${t.icon} ${t.title}</span>
          <span class="muted">${t.rankTitle} · ${t.level}/${t.totalModules}</span>
        </div>
        ${progress(t.masteryPercent || 0, t.level === t.totalModules ? 'is-gold progress-sm' : 'progress-sm', t.title)}
      </div>`)}
    </div>
  </section>`;
}
