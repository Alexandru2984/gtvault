import { html, mount, join, on } from '../dom.js';
import { get, enc, isAbort } from '../api.js';
import { icon } from '../icons.js';
import { countdown, num } from '../format.js';
import { avatar, emptyState, skeletonPage } from '../components.js';
import { setMeta } from '../seo.js';
import { setQuery } from '../router.js';
import { isAuthed } from '../store.js';
import { handleError } from '../ui.js';

const PERIODS = { week: 'Săptămâna asta', month: 'Luna asta', season: 'Sezoane', all: 'Din totdeauna', streak: 'Streak' };
const SEASON_ID = /^\d{4}-(0[1-9]|1[0-2])$/;
const MEDALS = ['🏆', '🥈', '🥉'];

export default async function leaderboard({ root, query, signal, alive }) {
  setMeta({ title: 'Clasament', description: 'Cei mai activi membri ai comunității Generația Tech: clasament săptămânal, lunar, general și după streak.' });
  let selected = SEASON_ID.test(query.sezon || '') ? query.sezon : null;
  let period = selected ? 'season' : PERIODS[query.p] ? query.p : 'week';
  let generation = 0;
  let timer = null;
  mount(root, skeletonPage());

  async function load() {
    const request = ++generation;
    clearInterval(timer);
    try {
      if (period === 'season') {
        const [seasons, live, finalStandings] = await Promise.all([
          get('/leaderboard/seasons', { signal }),
          get('/leaderboard?period=month&limit=10', { signal }),
          selected ? get(`/leaderboard/seasons/${enc(selected)}`, { signal }).catch((err) => {
            if (err.status === 404) return null;
            throw err;
          }) : null,
        ]);
        if (!alive() || request !== generation) return;
        renderSeasons(seasons, live, finalStandings);
        return;
      }
      const d = await get(`/leaderboard?period=${period}&limit=50`, { signal });
      if (!alive() || request !== generation) return;
      render(d);
    } catch (err) {
      if (!isAbort(err)) handleError(err);
    }
  }

  const tabs = () => html`<div class="tabs" role="tablist" aria-label="Perioada">
      ${join(Object.entries(PERIODS), ([k, v]) => html`<button type="button" role="tab" data-period="${k}" aria-selected="${String(k === period)}">${v}</button>`)}
    </div>`;

  function renderSeasons(seasons, live, finalStandings) {
    const c = seasons.current;
    const ends = Date.parse(c.endsAt);
    const mine = seasons.mine || [];
    const prizes = c.prizes || [];
    const ladder = [
      ...prizes.slice(0, 3).map((ap, i) => ({ place: `Locul ${i + 1}`, icon: MEDALS[i], ap })),
      ...(prizes.length > 3 ? [{ place: `Locurile 4–${prizes.length}`, icon: '🎖️', ap: prizes[3] }] : []),
    ];
    const entries = live.entries || [];
    mount(root, html`<div class="page">
      <div class="page-head">
        <div><h1>Clasament</h1><p>Fiecare lună este un sezon. Primii ${prizes.length} membri după XP câștigat primesc AP, iar podiumul rămâne în arhivă.</p></div>
        <a class="btn btn-secondary btn-sm" href="/bresle">${icon('shield')} Clasamentul breslelor</a>
      </div>
      ${tabs()}
      <section class="card card-pad season-hero" aria-labelledby="season-h">
        <div class="season-head">
          <div>
            <p class="eyebrow">Sezon în desfășurare</p>
            <h2 id="season-h">${c.label}</h2>
            <p class="small muted">Se încheie în <strong data-season-countdown>${countdown(ends - Date.now())}</strong> · minimum ${num(c.minXp)} XP pentru premii</p>
          </div>
          <div class="season-pool"><span class="small muted">Premii totale</span><strong>${num(c.prizePool)} AP</strong></div>
        </div>
        <ol class="season-ladder">${join(ladder, (r) => html`<li><span aria-hidden="true">${r.icon}</span><span>${r.place}</span><strong>${num(r.ap)} AP</strong></li>`)}</ol>
        <p class="small muted">Contează doar XP-ul din activitate (streak, quiz, Wordle, misiuni, recenzii, voturi). Câștigurile la roată și cufere, cadourile și premiile de sezon nu intră în calcul.</p>
      </section>
      <section class="stack" aria-labelledby="live-h">
        <h2 class="h3" id="live-h">Clasament live · ${c.label}</h2>
        ${entries.length ? html`<ol class="card lb-list">${join(entries, (e) => row(e, 'XP', prizes[e.rank - 1]))}</ol>`
          : emptyState({ icon: '🏁', title: 'Sezonul abia a început', text: 'Primul care câștigă XP luna aceasta urcă pe podium.', action: html`<a class="btn btn-primary" href="/activitati">Câștigă XP</a>` })}
        ${live.me && !entries.some((e) => e.isMe) ? html`<div class="me-sticky card"><ol class="lb-list">${row(live.me, 'XP')}</ol></div>` : ''}
      </section>
      ${mine.length ? html`<section class="card card-pad stack" aria-labelledby="mine-h">
        <h2 class="card-title" id="mine-h">🏅 Rezultatele tale</h2>
        <ul class="season-mine">${join(mine, (m) => html`<li><a href="/clasament?sezon=${m.seasonId}" data-season="${m.seasonId}">${MEDALS[m.rank - 1] || '🎖️'} Locul ${m.rank} · ${m.label}</a><span class="small muted">${num(m.xp)} XP · +${num(m.prize)} AP</span></li>`)}</ul>
      </section>` : ''}
      ${finalStandings ? html`<section class="card card-pad stack" aria-labelledby="final-h" data-final>
        <div class="row row-between"><h2 class="card-title" id="final-h">Clasament final · ${finalStandings.label}</h2>
          <button class="btn btn-ghost btn-sm" type="button" data-season-close>${icon('x')} Închide</button></div>
        <p class="small muted">${num(finalStandings.participants)} participanți</p>
        <ol class="lb-list">${join(finalStandings.standings, (e) => standingRow(e))}</ol>
      </section>` : selected ? html`<p class="notice small">Sezonul ${selected} nu a fost încă închis sau nu există.</p>` : ''}
      <section class="stack" aria-labelledby="past-h">
        <h2 class="h3" id="past-h">Sezoane încheiate</h2>
        ${seasons.past?.length ? html`<div class="season-grid">${join(seasons.past, (p) => html`<article class="card card-pad stack stack-sm season-card">
          <div class="row row-between"><h3 class="h4">${p.label}</h3><span class="small muted">${num(p.participants)} participanți</span></div>
          ${p.podium.length ? html`<ol class="season-podium">${join(p.podium, (e) => html`<li><span aria-hidden="true">${MEDALS[e.rank - 1]}</span>${avatar(e.avatar, e.name, 'sm')}<a class="ellipsis" href="/membru/${encodeURIComponent(e.id)}">${e.name}</a><span class="small muted">${num(e.xp)} XP</span></li>`)}</ol>`
            : html`<p class="small muted">Nimeni nu a atins pragul de ${num(c.minXp)} XP.</p>`}
          <a class="btn btn-secondary btn-sm" href="/clasament?sezon=${p.id}" data-season="${p.id}">Vezi clasamentul final</a>
        </article>`)}</div>` : html`<p class="small muted">Primul sezon se încheie pe ${new Date(ends).toLocaleDateString('ro-RO', { day: 'numeric', month: 'long', timeZone: 'Europe/Bucharest' })}. Podiumul lui va apărea aici.</p>`}
      </section>
      ${!isAuthed() ? html`<p class="small muted center"><a href="/inregistrare">Creează-ți cont</a> ca să intri în sezon.</p>` : ''}
    </div>`);
    const clock = root.querySelector('[data-season-countdown]');
    timer = setInterval(() => {
      if (!alive() || !clock.isConnected) { clearInterval(timer); return; }
      const left = ends - Date.now();
      clock.textContent = countdown(left);
      if (left <= 0) { clearInterval(timer); load(); }
    }, 1000);
    if (finalStandings) root.querySelector('[data-final]')?.scrollIntoView({ block: 'start', behavior: 'smooth' });
  }

  function standingRow(e) {
    return html`<li><a class="lb-row" href="/membru/${encodeURIComponent(e.id)}">
      <span class="lb-rank">${MEDALS[e.rank - 1] || e.rank}</span>
      ${avatar(e.avatar, e.name)}
      <span class="lb-name"><span class="ellipsis">${e.name}</span><span>${e.tierIcon}</span></span>
      <span class="lb-value">${num(e.xp)} <span class="small muted">XP</span><br><span class="small text-success">+${num(e.prize)} AP</span></span>
    </a></li>`;
  }

  function render(d) {
    const entries = d.entries || [];
    const unit = period === 'streak' ? 'zile' : 'XP';
    const top = entries.slice(0, 3);
    const rest = entries.slice(3);
    const meInList = entries.some((e) => e.isMe);
    mount(root, html`<div class="page">
      <div class="page-head">
        <div><h1>Clasament</h1><p>${period === 'streak' ? 'Cele mai lungi streak-uri active.' : 'XP câștigat din activitate. XP-ul nu se cheltuie, deci clasamentul arată efortul real.'}</p></div>
        <a class="btn btn-secondary btn-sm" href="/bresle">${icon('shield')} Clasamentul breslelor</a>
      </div>
      ${tabs()}
      ${entries.length ? html`
        <div class="card card-pad">
          <div class="podium">${join([top[1], top[0], top[2]], (e, i) => e ? html`<a class="podium-place p${[2, 1, 3][i]}" href="/membru/${encodeURIComponent(e.id)}">
            ${avatar(e.avatar, e.name, 'lg')}
            <span class="podium-name ellipsis">${e.name}${e.isMe ? ' (tu)' : ''}</span>
            <span class="small muted">${e.tierIcon} ${num(e.value)} ${unit}</span>
            <span class="podium-block">${[2, 1, 3][i]}</span>
          </a>` : html`<span></span>`)}</div>
        </div>
        ${rest.length ? html`<ol class="card lb-list">${join(rest, (e) => row(e, unit))}</ol>` : ''}
        ${d.me && !meInList ? html`<div class="me-sticky card"><ol class="lb-list">${row(d.me, unit)}</ol></div>` : ''}
      ` : emptyState({ icon: '🏁', title: 'Clasamentul e gol deocamdată', text: 'Primul care câștigă XP în perioada asta ajunge pe podium!', action: html`<a class="btn btn-primary" href="/activitati">Câștigă XP</a>` })}
      ${!isAuthed() ? html`<p class="small muted center"><a href="/inregistrare">Creează-ți cont</a> ca să apari în clasament.</p>` : ''}
    </div>`);
  }

  function row(e, unit, prize) {
    return html`<li><a class="lb-row ${e.isMe ? 'is-me' : ''}" href="/membru/${encodeURIComponent(e.id)}">
      <span class="lb-rank">${e.rank}</span>
      ${avatar(e.avatar, e.name)}
      <span class="lb-name"><span class="ellipsis">${e.name}</span>${e.isMe ? html`<span class="tag tag-brand">tu</span>` : ''}<span title="${e.tier}">${e.tierIcon}</span></span>
      <span class="lb-value">${num(e.value)} <span class="small muted">${unit}</span>${prize ? html`<br><span class="small text-success">🎁 ${num(prize)} AP</span>` : ''}</span>
    </a></li>`;
  }

  await load();
  const offs = [
    on(root, 'click', '[data-period]', (e, b) => {
      period = b.dataset.period;
      selected = null;
      setQuery({ p: period === 'week' ? '' : period, sezon: '' });
      for (const t of root.querySelectorAll('[data-period]')) t.setAttribute('aria-selected', String(t === b));
      load();
    }),
    on(root, 'click', '[data-season]', (e, a) => {
      if (e.metaKey || e.ctrlKey || e.shiftKey || e.button) return;
      e.preventDefault();
      e.stopPropagation();
      selected = a.dataset.season;
      setQuery({ p: '', sezon: selected });
      load();
    }),
    on(root, 'click', '[data-season-close]', () => {
      selected = null;
      setQuery({ p: 'season', sezon: '' });
      load();
    }),
  ];
  return () => { clearInterval(timer); offs.forEach((off) => off()); };
}

