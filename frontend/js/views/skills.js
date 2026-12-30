import { html, mount, join, qs, on, vars, esc } from '../dom.js';
import { get, post, enc, isAbort } from '../api.js';
import { icon } from '../icons.js';
import { date, num, plural, timeAgo } from '../format.js';
import { apAmount, countdownEl, emptyState, loginPrompt, progress, skeletonPage } from '../components.js';
import { SKILLS_DESCRIPTION, setMeta, skillsSchema } from '../seo.js';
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
    description: SKILLS_DESCRIPTION,
    path: '/trasee',
    jsonld: skillsSchema(),
  });
  mount(root, skeletonPage());
  const ownerToken = state.sessionId;
  let disposed = false;
  const active = () => !disposed && alive() && state.sessionId === ownerToken;
  const dialogs = new Set();

  let data;
  let duels;
  try {
    [data, duels] = await Promise.all([
      get('/skills', { signal }),
      get('/duels', { signal }).catch(() => ({ openDuels: [], myDuels: [], stats: null, config: {} })),
    ]);
  } catch (err) {
    if (isAbort(err)) return undefined;
    throw err;
  }
  if (!active()) return undefined;

  let trackFilter = query.track && (data.tracks || []).some((t) => t.id === query.track) ? query.track : 'ALL';
  let duelTrack = query.duelTrack && ['MIXED', ...(data.tracks || []).map((t) => t.id)].includes(query.duelTrack) ? query.duelTrack : 'MIXED';
  let targetOpponentId = query.challenge && /^user-[a-z0-9_-]{4,40}$/i.test(query.challenge) ? query.challenge : '';
  let targetOpponentName = (query.name || '').slice(0, 60);
  let selectedLine = data.bugHunter?.selectedLine || null;
  let selectedFix = data.bugHunter?.selectedFix ?? null;
  let bugResult = null;

  async function refreshOverview() {
    if (!active()) return;
    try {
      [data, duels] = await Promise.all([
        get('/skills', { signal }),
        get('/duels', { signal }).catch(() => duels),
      ]);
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
          <span class="kpi-label">Bug-uri & Arhitectură</span>
          <span class="kpi-value">🐞 ${num(summary.bugHunterSolves || 0)} · 🏛️ ${num(summary.archLabsSolved || 0)}/${num(summary.totalArchLabs || 4)}</span>
          <span class="kpi-sub">Bug Hunter & System Design</span>
        </div>
        <div class="kpi">
          <span class="kpi-label">Cotă module azi</span>
          <span class="kpi-value">${num(summary.dailyRewardsLeft ?? 3)}/${num(summary.dailyRewardLimit || 3)}</span>
          <span class="kpi-sub">recompense disponibile azi</span>
        </div>
      </div>

      ${bh ? bugHunterSection(bh, authed) : ''}
      ${duelArenaSection(authed)}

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

      <div class="arch-lab-bar row-between">
        <div class="stack stack-xs min-w-0">
          <div class="row">
            <span class="xsmall strong uppercase muted">🏛️ Laborator System Design</span>
            ${t.labCompleted ? html`<span class="tag tag-success">Optim rezolvat</span>` : html`<span class="tag tag-gold">+120 AP</span>`}
          </div>
          <span class="small muted">${t.labUnlocked ? 'Analizează un caz real de producție și alege arhitectura optimă.' : 'Se deblochează după promovarea Nivelului 1 (Inițiat).'}</span>
        </div>
        <div class="row">
          ${t.labId ? (t.labUnlocked
            ? html`<button class="btn ${t.labCompleted ? 'btn-secondary' : 'btn-primary'} btn-sm" type="button" data-open-lab="${t.labId}">${t.labCompleted ? 'Revezi lab' : 'Deschide lab'}</button>`
            : html`<button class="btn btn-ghost btn-sm" type="button" disabled>${icon('lock')} Niv. 1 necesar</button>`) : ''}
          ${t.certificateUnlocked ? html`<button class="btn btn-outline btn-sm" type="button" data-open-cert="${t.id}">📜 ${t.certificateArchitect ? 'Diplomă Arhitect' : 'Certificat'} SVG</button>` : ''}
        </div>
      </div>
    </article>`;
  }

  function duelArenaSection(authed) {
    const dStats = duels?.stats;
    const dCfg = duels?.config || {};
    const openList = duels?.openDuels || [];
    const myList = duels?.myDuels || [];
    const tracks = data.tracks || [];
    return html`<section class="card card-pad stack duel-arena" id="arena" aria-labelledby="duel-h">
      <div class="row-between">
        <div>
          <div class="row">
            <span class="tag tag-brand">⚔️ Tech Duel 1v1 · Asincron</span>
            <span class="tag tag-gold">Victorie +${num(dCfg.winReward || 45)} AP · Egal +${num(dCfg.drawReward || 25)} AP</span>
          </div>
          <h2 class="card-title mt-1" id="duel-h">Arena de Dueluri Tehnice</h2>
          <p class="small muted">5 întrebări contra-cronometru pe același set tehnic, fără miză în AP. Maxim ${num(dCfg.dailyRewardLimit || 2)} dueluri recompensate pe zi.</p>
        </div>
        ${dStats ? html`<div class="row">
          <span class="tag tag-success">🏆 ${num(dStats.wins)} victorii / ${num(dStats.played)} jucate</span>
          <span class="tag">Cotă bonus azi: ${num(dStats.dailyRewardsLeft)}/${num(dStats.dailyRewardLimit)}</span>
        </div>` : ''}
      </div>

      ${targetOpponentId ? html`<div class="callout row-between">
        <span>⚔️ Provocare directă pregătită pentru <strong>${targetOpponentName || targetOpponentId}</strong>.</span>
        <button class="btn btn-ghost btn-sm" type="button" data-clear-duel-target>Anulează ținta</button>
      </div>` : ''}

      <div class="duel-controls row-between">
        <label class="row small">
          <span class="strong">Specializare:</span>
          <select class="select" id="duel-track" aria-label="Specializare Tech Duel" data-duel-track>
            <option value="MIXED" ${duelTrack === 'MIXED' ? 'selected' : ''}>⚡ Mix Poliglot (toate traseele)</option>
            ${join(tracks, (t) => html`<option value="${t.id}" ${duelTrack === t.id ? 'selected' : ''}>${t.icon} ${t.title}</option>`)}
          </select>
        </label>
        <button class="btn btn-primary" type="button" data-duel-start ${!authed ? 'disabled' : ''}>
          ⚔️ ${targetOpponentId ? 'Trimite provocarea 1v1' : 'Lansează provocare în Arenă'}
        </button>
      </div>

      <div class="grid-2">
        <div class="stack stack-sm">
          <strong class="small">🌐 Provocări deschise în Arenă (${openList.length})</strong>
          ${openList.length ? html`<div class="duel-list">${join(openList.slice(0, 6), (d) => html`<div class="duel-row row-between">
            <div class="stack stack-xs min-w-0">
              <div class="row"><span class="strong">${d.challengerName}</span>${d.targetedToMe ? html`<span class="tag tag-hot">Pentru tine</span>` : ''}</div>
              <span class="xsmall muted">${d.trackLabel} · ${timeAgo(d.createdAt)}</span>
            </div>
            ${d.canAccept ? html`<button class="btn btn-gold btn-sm" type="button" data-duel-accept="${d.id}">Acceptă 1v1</button>`
              : d.isChallenger ? html`<span class="tag">Așteaptă adversar (${d.challengerScore}/5)</span>`
                : html`<span class="xsmall muted">Intră în cont</span>`}
          </div>`)}</div>` : html`<p class="small muted">Nicio provocare deschisă acum. Fii primul care lansează una!</p>`}
        </div>

        <div class="stack stack-sm">
          <strong class="small">📜 Duelurile mele recente (${myList.length})</strong>
          ${myList.length ? html`<div class="duel-list">${join(myList.slice(0, 6), (d) => html`<div class="duel-row row-between">
            <div class="stack stack-xs min-w-0">
              <div class="row">
                <span class="strong">${d.isChallenger ? `vs. ${d.opponentName || 'În așteptare'}` : `vs. ${d.challengerName}`}</span>
                ${d.status === 'COMPLETED'
                  ? html`<span class="tag ${d.won ? 'tag-success' : d.draw ? 'tag-brand' : ''}">${d.won ? 'Victorie' : d.draw ? 'Egalitate' : 'Încheiat'} (${d.challengerScore}–${d.opponentScore})</span>`
                  : html`<span class="tag">${d.status === 'OPEN' ? `Deschis (${d.challengerScore}/5)` : 'În desfășurare'}</span>`}
              </div>
              <span class="xsmall muted">${d.trackLabel}${d.myReward ? ` · +${num(d.myReward)} AP` : ''}</span>
            </div>
            ${d.canResume ? html`<button class="btn btn-primary btn-sm" type="button" data-duel-resume="${d.id}">Continuă</button>` : ''}
          </div>`)}</div>` : html`<p class="small muted">${authed ? 'Nu ai participat încă la niciun duel.' : 'Autentifică-te pentru a-ți vedea palmaresul 1v1.'}</p>`}
        </div>
      </div>
    </section>`;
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

  async function openLabModal(labId) {
    if (!active()) return;
    let lab;
    try {
      lab = await get(`/skills/labs/${enc(labId)}`, { signal });
    } catch (err) {
      if (active() && !isAbort(err)) handleError(err);
      return;
    }
    if (!active()) return;

    let picked = lab.completed && lab.optimalIndex != null ? lab.optimalIndex : null;
    let submission = lab.completed ? {
      optimal: true,
      optimalIndex: lab.optimalIndex,
      selectedIndex: lab.optimalIndex,
      options: lab.options,
      message: 'Ai rezolvat deja optim acest scenariu de arhitectură.',
    } : null;

    await modal({
      title: `🏛️ ${lab.title}`,
      size: 'lg',
      content: html`<div data-lab-dialog></div>`,
      footer: html`<div class="row-between grow" data-lab-footer></div>`,
      onMount: (dlg, close) => {
        dialogs.add(close);
        dlg.addEventListener('close', () => dialogs.delete(close), { once: true });
        const bodyEl = qs('[data-lab-dialog]', dlg);
        const footEl = qs('[data-lab-footer]', dlg);

        const draw = () => {
          const authed = isAuthed();
          const opts = submission?.options || lab.options || [];
          mount(bodyEl, html`<div class="stack">
            <div class="row">
              <span class="tag tag-brand">${lab.trackIcon} ${lab.trackTitle}</span>
              ${lab.completed || submission?.optimal ? html`<span class="tag tag-success">Arhitectură optimă</span>`
                : html`<span class="tag tag-gold">+${num(lab.rewardPoints)} AP</span>`}
            </div>
            <p class="small">${lab.scenario}</p>
            <section class="callout stack stack-xs">
              <strong>⚖️ Cerințe obligatorii în producție:</strong>
              <ul class="perks-list mt-1">${join(lab.constraints || [], (c) => html`<li>${icon('check')}<span>${c}</span></li>`)}</ul>
            </section>
            ${submission ? html`<div class="callout ${submission.optimal ? 'is-success' : 'is-warning'}">
              ${icon(submission.optimal ? 'check' : 'alert')}
              <strong>${submission.message}</strong>
            </div>` : ''}
            <div class="quiz-opts" role="group" aria-label="Variante de arhitectură">
              ${join(opts, (opt, idx) => {
                const isPicked = picked === idx;
                const isRight = submission && opt.optimal;
                const isWrong = submission && isPicked && !opt.optimal;
                return html`<div class="stack stack-xs">
                  <button type="button"
                    class="quiz-opt ${isRight ? 'is-correct' : ''} ${isWrong ? 'is-wrong' : ''}"
                    data-lab-opt="${idx}"
                    aria-pressed="${String(isPicked)}"
                    ${submission || !authed || !lab.unlocked ? 'disabled' : ''}>
                    <span class="k">${LETTERS[idx] || String(idx + 1)}</span>
                    <span>${opt.label}</span>
                  </button>
                  ${submission && opt.tradeoff ? html`<p class="small muted skill-explanation">${opt.optimal ? '✅ ' : '⚠️ '}${opt.tradeoff}</p>` : ''}
                </div>`;
              })}
            </div>
          </div>`);

          mount(footEl, html`
            <span class="small muted">${submission ? (submission.optimal ? 'Scenariu validat.' : 'Revizuiește compromisurile și reîncearcă.') : 'Alege arhitectura de producție optimă.'}</span>
            <div class="row">
              <button class="btn btn-ghost" type="button" data-close>${submission ? 'Închide' : 'Renunță'}</button>
              ${submission && !submission.optimal ? html`<button class="btn btn-secondary" type="button" data-lab-retry>${icon('refresh')} Încearcă din nou</button>` : ''}
              ${!submission && authed && lab.unlocked ? html`<button class="btn btn-primary" type="button" data-lab-submit ${picked != null ? '' : 'disabled'}>Evaluează arhitectura</button>` : ''}
            </div>`);
        };

        draw();
        on(dlg, 'click', '[data-lab-opt]', (e, btn) => {
          if (submission) return;
          picked = Number(btn.dataset.labOpt);
          draw();
        });
        on(dlg, 'click', '[data-lab-retry]', () => {
          picked = null;
          submission = null;
          draw();
        });
        on(dlg, 'click', '[data-lab-submit]', (e, btn) => busy(btn, async () => {
          try {
            if (!active() || picked == null) return;
            const r = await post(`/skills/labs/${enc(lab.id)}/submit`, { version: lab.version, optionIndex: picked }, { signal });
            if (!active()) return;
            submission = r;
            if (r.optimal) {
              lab.completed = true;
              toastOk(r.message, { icon: '🏛️' });
              await celebrate(r, { confettiOn: r.rewardPoints > 0 });
              await refreshOverview();
              render();
            } else {
              toast(r.message, { icon: '⚖️' });
            }
            draw();
          } catch (err) {
            if (!active() || isAbort(err)) return;
            handleError(err);
            if (err.code === 'LAB_CHANGED') close(false);
          }
        }));
      },
    });
  }

  function buildCertificateSvg(track) {
    const memberName = state.user?.name || 'Membru Generația Tech';
    const accent = safeColor(track.color);
    const badgeLabel = track.certificateArchitect ? 'DIPLOMĂ DE ARHITECT & SYSTEM DESIGN' : `CERTIFICAT DE PROGRES · ${track.rankTitle.toUpperCase()}`;
    const issued = date(new Date().toISOString());
    const code = track.certificateCode || 'GT-VERIFIED';
    return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 800 500" width="800" height="500">
  <rect width="800" height="500" rx="18" fill="#101216"/>
  <rect x="18" y="18" width="764" height="464" rx="12" fill="none" stroke="${esc(accent)}" stroke-width="3"/>
  <rect x="30" y="30" width="740" height="440" rx="8" fill="none" stroke="#2b303a" stroke-width="1"/>
  <text x="400" y="82" text-anchor="middle" fill="${esc(accent)}" font-family="system-ui,sans-serif" font-size="14" font-weight="700" letter-spacing="2">REWARDHUB · GENERAȚIA TECH</text>
  <text x="400" y="118" text-anchor="middle" fill="#f2f4f8" font-family="system-ui,sans-serif" font-size="22" font-weight="700">${esc(badgeLabel)}</text>
  <text x="400" y="170" text-anchor="middle" fill="#a2acbb" font-family="system-ui,sans-serif" font-size="15">Se acordă membrului</text>
  <text x="400" y="218" text-anchor="middle" fill="#ffffff" font-family="system-ui,sans-serif" font-size="34" font-weight="700">${esc(memberName)}</text>
  <line x1="200" y1="238" x2="600" y2="238" stroke="#333945" stroke-width="1.5"/>
  <text x="400" y="282" text-anchor="middle" fill="#c8ced9" font-family="system-ui,sans-serif" font-size="18">Specializare: ${esc(track.title)}</text>
  <text x="400" y="318" text-anchor="middle" fill="#a2acbb" font-family="system-ui,sans-serif" font-size="15">Module promovate: ${esc(String(track.completedModules))}/${esc(String(track.totalModules))} · System Design Lab: ${track.labCompleted ? 'Promovat' : 'În progres'} · ${esc(String(track.skillXp))} XP tehnic</text>
  <text x="120" y="425" text-anchor="start" fill="#a2acbb" font-family="monospace" font-size="13">Cod: ${esc(code)}</text>
  <text x="680" y="425" text-anchor="end" fill="#a2acbb" font-family="system-ui,sans-serif" font-size="13">Emis: ${esc(issued)}</text>
</svg>`;
  }

  async function openCertModal(trackId) {
    const track = (data.tracks || []).find((t) => t.id === trackId);
    if (!track || !track.certificateUnlocked) return;
    const svg = buildCertificateSvg(track);
    const dataUri = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
    await modal({
      title: `📜 Certificat Tehnic · ${track.title}`,
      size: 'lg',
      content: html`<div class="stack">
        <img class="cert-preview" src="${dataUri}" alt="Certificat ${track.title}">
        <p class="xsmall muted">Generat local în format vectorial SVG (fără servicii externe). Promovează toate cele 3 module și Laboratorul System Design pentru Diploma completă de Arhitect.</p>
      </div>`,
      footer: html`<div class="row-between grow" data-cert-footer>
        <span class="xsmall mono muted">${track.certificateCode || ''}</span>
        <div class="row">
          <button class="btn btn-ghost" type="button" data-close>Închide</button>
          <button class="btn btn-primary" type="button" data-download-cert>${icon('download')} Descarcă SVG</button>
        </div>
      </div>`,
      onMount: (dlg, close) => {
        dialogs.add(close);
        dlg.addEventListener('close', () => dialogs.delete(close), { once: true });
        on(dlg, 'click', '[data-download-cert]', () => {
          const blob = new Blob([svg], { type: 'image/svg+xml;charset=utf-8' });
          const url = URL.createObjectURL(blob);
          const a = document.createElement('a');
          a.href = url;
          a.download = `certificat-${track.id.toLowerCase()}.svg`;
          document.body.append(a);
          a.click();
          a.remove();
          setTimeout(() => URL.revokeObjectURL(url), 1500);
        });
      },
    });
  }

  async function openDuelModal(duel) {
    if (!active() || !duel?.questions?.length) return;
    let picks = Array.from({ length: duel.questions.length }, () => null);
    let submission = null;
    const startedMs = Date.now();
    let timerId = null;

    await modal({
      title: `⚔️ Tech Duel 1v1 · ${duel.trackLabel}`,
      size: 'lg',
      content: html`<div data-duel-dialog></div>`,
      footer: html`<div class="row-between grow" data-duel-footer></div>`,
      onMount: (dlg, close) => {
        dialogs.add(close);
        dlg.addEventListener('close', () => {
          clearInterval(timerId);
          dialogs.delete(close);
        }, { once: true });
        const bodyEl = qs('[data-duel-dialog]', dlg);
        const footEl = qs('[data-duel-footer]', dlg);

        const draw = () => {
          const allAnswered = picks.every((p) => p !== null);
          const resById = new Map((submission?.results || []).map((r) => [r.id, r]));
          const secs = Math.floor((Date.now() - startedMs) / 1000);
          mount(bodyEl, html`<div class="stack">
            <div class="row-between">
              <span class="tag tag-brand">${duel.isChallenger ? 'Runda ta de deschidere' : `Contra: ${duel.challengerName}`}</span>
              ${!submission ? html`<span class="tag mono" data-duel-timer>⏱️ ${secs}s</span>`
                : html`<span class="tag tag-success">Scor: ${submission.score}/${submission.totalQuestions}</span>`}
            </div>
            ${submission ? html`<div class="callout ${submission.won || submission.phase === 'OPEN' ? 'is-success' : ''}">
              ${icon('check')}<strong>${submission.message}</strong>
            </div>` : ''}
            <div class="stack stack-lg">
              ${join(duel.questions, (q, qi) => {
                const r = resById.get(q.id);
                return html`<div class="stack stack-sm skill-question-block">
                  <p class="strong">${qi + 1}. ${q.question}</p>
                  <div class="quiz-opts" role="group" aria-label="Duel întrebarea ${qi + 1}">
                    ${join(q.options, (opt, oi) => html`<button type="button"
                      class="quiz-opt ${r && r.correctIndex === oi ? 'is-correct' : ''} ${r && picks[qi] === oi && !r.correct ? 'is-wrong' : ''}"
                      data-duel-q="${qi}" data-duel-opt="${oi}"
                      aria-pressed="${String(picks[qi] === oi)}"
                      ${submission ? 'disabled' : ''}>
                      <span class="k">${LETTERS[oi] || String(oi + 1)}</span>
                      <span>${opt}</span>
                    </button>`)}
                  </div>
                  ${r?.explanation ? html`<p class="small muted skill-explanation">${r.correct ? '✅ ' : '💡 '}${r.explanation}</p>` : ''}
                </div>`;
              })}
            </div>
          </div>`);

          mount(footEl, html`
            <span class="small muted">${submission ? 'Duel actualizat în Arenă.' : `Răspunsuri: ${picks.filter((p) => p !== null).length}/${duel.questions.length}`}</span>
            <div class="row">
              <button class="btn btn-ghost" type="button" data-close>${submission ? 'Închide' : ' mai târziu'}</button>
              ${!submission ? html`<button class="btn btn-primary" type="button" data-duel-submit ${allAnswered ? '' : 'disabled'}>Trimite runda 1v1</button>` : ''}
            </div>`);
        };

        draw();
        timerId = setInterval(() => {
          const el = qs('[data-duel-timer]', dlg);
          if (el && !submission) el.textContent = `⏱️ ${Math.floor((Date.now() - startedMs) / 1000)}s`;
        }, 1000);

        on(dlg, 'click', '[data-duel-opt]', (e, btn) => {
          if (submission) return;
          picks[Number(btn.dataset.duelQ)] = Number(btn.dataset.duelOpt);
          draw();
        });

        on(dlg, 'click', '[data-duel-submit]', (e, btn) => busy(btn, async () => {
          try {
            if (!active()) return;
            const r = await post(`/duels/${enc(duel.id)}/submit`, { answers: picks }, { signal });
            if (!active()) return;
            clearInterval(timerId);
            submission = r;
            toastOk(r.message, { icon: '⚔️' });
            if (r.rewardPoints > 0 || r.badgesUnlocked?.length) {
              await celebrate(r, { confettiOn: r.won });
            }
            await refreshOverview();
            render();
            draw();
          } catch (err) {
            if (active() && !isAbort(err)) handleError(err);
          }
        }));
      },
    });
  }

  render();
  if (location.hash === '#bughunter' || location.hash === '#arena') {
    qs(location.hash, root)?.scrollIntoView({ block: 'start' });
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
    on(root, 'click', '[data-open-lab]', (e, btn) => {
      openLabModal(btn.dataset.openLab);
    }),
    on(root, 'click', '[data-open-cert]', (e, btn) => {
      openCertModal(btn.dataset.openCert);
    }),
    on(root, 'change', '[data-duel-track]', (e, sel) => {
      duelTrack = sel.value;
    }),
    on(root, 'click', '[data-clear-duel-target]', () => {
      targetOpponentId = '';
      targetOpponentName = '';
      setQuery({ challenge: '', name: '' });
      render();
    }),
    on(root, 'click', '[data-duel-start]', (e, btn) => busy(btn, async () => {
      try {
        const d = await post('/duels/start', { trackId: duelTrack, targetOpponentId: targetOpponentId || null }, { signal });
        if (!active()) return;
        if (targetOpponentId) {
          targetOpponentId = '';
          targetOpponentName = '';
          setQuery({ challenge: '', name: '' });
        }
        await refreshOverview();
        render();
        await openDuelModal(d);
      } catch (err) {
        if (active() && !isAbort(err)) handleError(err);
      }
    })),
    on(root, 'click', '[data-duel-accept]', (e, btn) => busy(btn, async () => {
      try {
        const d = await post(`/duels/${enc(btn.dataset.duelAccept)}/accept`, {}, { signal });
        if (!active()) return;
        await refreshOverview();
        render();
        await openDuelModal(d);
      } catch (err) {
        if (active() && !isAbort(err)) handleError(err);
      }
    })),
    on(root, 'click', '[data-duel-resume]', (e, btn) => busy(btn, async () => {
      try {
        const d = await get(`/duels/${enc(btn.dataset.duelResume)}`, { signal });
        if (!active()) return;
        await openDuelModal(d);
      } catch (err) {
        if (active() && !isAbort(err)) handleError(err);
      }
    })),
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
