import { html, mount, join, on, vars } from '../dom.js';
import { get, post, isAbort } from '../api.js';
import { icon } from '../icons.js';
import { date, num, plural } from '../format.js';
import { avatar, countdownEl, progress, skeletonPage } from '../components.js';
import { setMeta } from '../seo.js';
import { isAuthed } from '../store.js';
import { busy, confirmDialog, handleError, toastOk } from '../ui.js';

const HEX = /^#[0-9a-fA-F]{3,8}$/;
const UNITS = {
  XP: ['XP', 'XP'], QUIZ: ['quiz corect', 'quiz-uri corecte'], WORDLE: ['cuvânt ghicit', 'cuvinte ghicite'],
  DAILY: ['zi de prezență', 'zile de prezență'], QUEST: ['misiune', 'misiuni'],
};
/** Cantitatea in unitatea provocarii: „1.250 XP”, „1 misiune”, „20 de zile de prezență”. */
export const amount = (kind, n) => (kind === 'XP' || !UNITS[kind] ? `${num(n)} XP` : plural(n, ...UNITS[kind]));

export default async function guilds({ root, signal, alive }) {
  setMeta({ title: 'Bresle', description: 'Cavalerii Java, Vrăjitorii Python și celelalte bresle Generația Tech se întrec săptămânal în XP. Alege-ți tabăra!' });
  mount(root, skeletonPage());
  let data;
  let mine = null;
  let challenges = null;
  async function load() {
    [data, mine, challenges] = await Promise.all([
      get('/guilds', { signal }),
      isAuthed() ? get('/guilds/me', { signal }).catch(() => null) : null,
      get('/guilds/challenges', { signal }).catch((err) => { if (isAbort(err)) throw err; return null; }),
    ]);
  }

  function challengeSection() {
    if (!challenges?.guilds?.length) return '';
    const c = challenges.challenge;
    const my = challenges.mine;
    const myGuild = my && challenges.guilds.find((g) => g.id === my.guildId);
    const last = challenges.lastWeek;
    return html`<section class="card card-pad stack guild-challenge" aria-labelledby="gc-h">
      <div class="row-between">
        <div class="stack stack-xs"><span class="eyebrow">🛡️ Provocarea săptămânii</span>
          <h2 id="gc-h" class="h3">${myGuild ? myGuild.goal : 'Un obiectiv comun pentru fiecare breaslă'}</h2></div>
        ${countdownEl(c.endsAt, { prefix: 'Se termină în' })}
      </div>
      <p class="small muted">${c.description} Dacă breasla atinge obiectivul, fiecare membru cu cel puțin ${amount(c.kind, c.minContribution)} primește <strong>${num(c.reward)} AP</strong> la final. Contează breasla în care erai când ai câștigat punctele.</p>
      ${my ? html`<div class="gc-mine" data-gc-mine>
          <div><strong>${amount(c.kind, my.contribution)}</strong><span class="small muted">contribuția ta${my.rank ? ` · locul ${my.rank} în breaslă` : ''}</span></div>
          ${my.eligible ? html`<span class="tag tag-success">${icon('check')} Eligibil pentru premiu</span>`
            : html`<span class="small">Încă ${amount(c.kind, my.missing)} și intri la premiu.</span>`}
        </div>` : !isAuthed() ? html`<p class="small"><a href="/inregistrare">Creează un cont</a> și ajută-ți breasla să ajungă la obiectiv.</p>` : ''}
      <div class="gc-list">${join(challenges.guilds, (g) => html`<div class="gc-row ${g.id === my?.guildId ? 'is-mine' : ''}" data-vars="${vars({ '--c': HEX.test(g.color) ? g.color : null })}">
          <div class="row-between small"><span class="strong">${g.icon} ${g.name}</span><span class="tnum">${num(g.progress)} / ${num(g.target)}</span></div>
          ${progress(g.percent, g.completed ? 'is-success' : '', `Progresul breslei ${g.name}`)}
          <div class="row-between xsmall muted"><span>${g.goal}</span>${g.completed ? html`<span class="tag tag-success">${icon('check')} Îndeplinită</span>`
            : html`<span>${plural(g.contributors, 'membru a contribuit', 'membri au contribuit')}</span>`}</div>
        </div>`)}</div>
      ${myGuild?.topContributors?.length ? html`<div class="stack stack-sm"><span class="small strong">Cei mai activi din ${myGuild.name}</span>
        <ol class="gc-top">${join(myGuild.topContributors, (m) => html`<li class="${m.me ? 'is-me' : ''}"><span class="tnum muted">${m.rank}.</span>${avatar(m.avatar, m.name, 'xs')}${m.id
          ? html`<a href="/membru/${encodeURIComponent(m.id)}">${m.name}</a>` : html`<span>${m.name}</span>`}<span class="grow"></span><span class="tnum small">${amount(c.kind, m.contribution)}</span></li>`)}</ol></div>` : ''}
      ${last ? html`<div class="gc-last small"><span class="muted">Săptămâna trecută:</span>
        ${join(last.guilds, (g) => html`<span class="tag ${g.completed ? 'tag-success' : ''}" title="${g.goal}"><span aria-hidden="true">${g.icon} ${g.completed ? '✓' : '✗'}</span><span class="sr-only">${g.name}: ${g.completed ? 'obiectiv îndeplinit' : 'obiectiv neîndeplinit'}</span></span>`)}
        ${last.myReward ? html`<span>· ai primit <strong>${num(last.myReward.prize)} AP</strong></span>` : ''}</div>` : ''}
    </section>`;
  }
  try {
    await load();
  } catch (err) {
    if (isAbort(err)) return;
    throw err;
  }
  if (!alive()) return;

  function render() {
    const list = data.guilds || [];
    mount(root, html`<div class="page">
      <div class="page-head">
        <div><h1>Bresle</h1><p>Tot XP-ul câștigat de membri contează pentru breaslă. Clasamentul săptămânal se resetează în ${countdownEl(data.weekEndsAt)}.</p></div>
        <a class="btn btn-ghost btn-sm" href="/clasament">${icon('trophy')} Clasament individual</a>
      </div>
      ${challengeSection()}
      ${mine && !mine.canSwitch && mine.canSwitchAt ? html`<div class="callout">${icon('info')}<span>Ești în <strong>${mine.icon} ${mine.name}</strong>. Poți schimba breasla după ${date(mine.canSwitchAt)}.</span></div>` : ''}
      <div class="grid-2">${join(list, (g) => {
        const isMine = mine?.id === g.id;
        return html`<article class="card card-pad guild-card ${isMine ? 'is-mine' : ''}" data-vars="${vars({ '--c': HEX.test(g.color) ? g.color : null })}">
          <div class="row row-nowrap">
            <span class="guild-icon" aria-hidden="true">${g.icon}</span>
            <div class="grow"><h2 class="card-title">${g.name}</h2><span class="small muted">Locul ${g.rank} săptămâna asta</span></div>
            ${g.rank === 1 ? html`<span class="tag tag-gold">👑 Lider</span>` : ''}
          </div>
          <p class="small muted">${g.description}</p>
          <div class="guild-stats">
            <div><strong>${num(g.weeklyXp)}</strong><span>XP săptămâna asta</span></div>
            <div><strong>${num(g.members)}</strong><span>${g.members === 1 ? 'membru' : 'membri'}</span></div>
            <div><strong>${num(g.totalXp)}</strong><span>XP total</span></div>
          </div>
          ${g.topMembers?.length ? html`<div class="row-between">
            <div class="avatars">${join(g.topMembers.slice(0, 5), (m) => m.id
              ? html`<a href="/membru/${encodeURIComponent(m.id)}" title="${m.name} · ${num(m.xp)} XP">${avatar(m.avatar, m.name, 'sm')}</a>`
              : html`<span title="${m.name} · ${num(m.xp)} XP">${avatar(m.avatar, m.name, 'sm')}</span>`)}</div>
            <span class="xsmall muted">Top: ${g.topMembers[0].name}</span>
          </div>` : html`<p class="xsmall muted">${plural(0, 'membru', 'membri')} încă — fii primul!</p>`}
          ${isMine ? html`<span class="tag tag-success">${icon('check')} Breasla ta</span>`
            : isAuthed() ? html`<button class="btn btn-secondary" type="button" data-join="${g.id}" data-name="${g.name}" ${mine && !mine.canSwitch ? 'disabled' : ''}>Intră în breaslă</button>`
            : html`<a class="btn btn-secondary" href="/inregistrare">Alătură-te</a>`}
        </article>`;
      })}</div>
    </div>`);
  }
  render();

  return on(root, 'click', '[data-join]', async (e, b) => {
    const ok = await confirmDialog({ title: `Te muți în ${b.dataset.name}?`, body: 'XP-ul tău de acum înainte contează pentru noua breaslă. Contribuția de până acum la provocarea săptămânii rămâne la breasla actuală. Poți schimba din nou peste 7 zile.', confirmText: 'Mă mut' });
    if (!ok) return;
    await busy(b, async () => {
      try {
        const r = await post('/guilds/select', { guildId: b.dataset.join });
        toastOk(r.message, { icon: r.guild?.icon || '🛡️' });
        await load();
        if (alive()) render();
      } catch (err) { handleError(err); }
    });
  });
}
