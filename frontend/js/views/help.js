import { html, join, mount } from '../dom.js';
import { setMeta, SITE } from '../seo.js';

export const HELP_DESCRIPTION = 'Cum câștigi puncte de activitate, comanzi premii și îți gestionezi contul RewardHub.';

const questions = [
  ['De ce trebuie să confirm emailul?', html`Confirmarea arată că adresa îți aparține și activează operațiile cu AP. Deschide <a href="/confirma-email">linkul din email</a>, introdu parola contului și confirmă. Apoi intră din nou în cont. Primul cont eligibil primește 1.000 AP; invitațiile acordă bonusuri după confirmarea ambelor adrese, cu cel mult 20 de recomandări premiate pentru cel care invită.`],
  ['Nu am primit emailul sau am uitat parola. Ce fac?', html`Verifică folderul spam și adresa introdusă. Poți <a href="/confirma-email">cere confirmarea din nou</a> sau <a href="/recupereaza-cont">reseta parola</a>. Linkurile expiră după 24 de ore pentru confirmare și 30 de minute pentru resetare. Resetarea reușită închide sesiunile, iar verificarea în doi pași rămâne activă.`],
  ['Primesc bonusul dacă îmi refac contul?', html`Ștergerea și refacerea contului cu aceeași adresă nu repetă bonusurile de înscriere sau invitație timp de 90 de zile. Soldurile și comenzile conturilor existente nu se resetează la confirmarea emailului.`],
  ['Cum câștig puncte de activitate?', html`Revendică recompensa zilnică, răspunde la quiz și termină misiunile din <a href="/activitati">Activități</a>. Poți juca și <a href="/wordle">Tech Wordle</a>. Soldul și mișcările apar în <a href="/istoric">istoricul de puncte</a>.`],
  ['Cum folosesc punctele?', html`Alege o recompensă din <a href="/magazin">magazin</a> și adaug-o în coș. Verifică totalul înainte de a plasa comanda.`],
  ['Unde găsesc voucherul sau AWB-ul?', html`Deschide comanda din <a href="/comenzi">Comenzile mele</a>. Codul digital apare lângă produs, iar AWB-ul apare după ce echipa îl adaugă la expediere.`],
  ['Cum verific un cod digital?', html`Deschide <a href="/vouchere">verificatorul de vouchere</a> și introdu codul primit. Vezi produsul și dacă voucherul este activ, folosit sau anulat.`],
  ['Pot anula o comandă?', html`Deschide comanda și verifică dacă apare opțiunea de anulare. Pentru o comandă eligibilă, punctele revin în sold după anulare.`],
  ['Cum funcționează sezoanele de clasament?', html`Fiecare lună calendaristică este un sezon. La final, primii 10 membri după XP-ul strâns în lună, cu minimum 300 XP, primesc AP: 500, 300, 200, apoi câte 100. Urmărește clasamentul live în tabul <a href="/clasament?p=season">Sezoane</a>.`],
  ['Ce este provocarea săptămânii a breslei?', html`În fiecare săptămână, toate breslele primesc același tip de obiectiv: XP, quiz-uri corecte, cuvinte Wordle, zile de prezență sau misiuni. Ținta crește cu numărul de membri activi. Dacă breasla ta o atinge, fiecare membru cu contribuția minimă primește 150 AP în prima oră după încheierea săptămânii, duminică la miezul nopții. Progresul este pe pagina <a href="/bresle">Bresle</a>.`],
  ['Pot întreba ceva despre un premiu înainte să-l revendic?', html`Da. Pe pagina fiecărui premiu găsești secțiunea „Întrebări și răspunsuri”. Răspund membrii care au primit premiul și echipa RewardHub, iar răspunsurile echipei sunt marcate ca oficiale. Primești o notificare când apare un răspuns.`],
  ['Cum îmi protejez contul cu verificarea în doi pași?', html`În <a href="/profil?tab=setari">setările contului</a> pornești configurarea, adaugi cheia într-o aplicație de autentificare și salvezi cele 10 coduri de recuperare. La fiecare autentificare îți cerem și codul de 6 cifre din aplicație.`],
  ['Cum îmi schimb parola sau descarc datele?', html`Găsești ambele opțiuni în <a href="/profil?tab=setari">setările contului</a>. Tot acolo poți deconecta celelalte sesiuni sau cere ștergerea contului.`],
];

/** Continutul paginii, folosit si la generarea HTML-ului static pentru motoarele de cautare. */
export function helpContent() {
  return html`<section class="stack narrow">
    <h1>Întrebări frecvente</h1>
    ${join(questions, ([question, answer]) => html`<details class="card card-pad"><summary class="strong">${question}</summary><p class="muted mt-1">${answer}</p></details>`)}
    <p>Ai nevoie de ajutor cu o comandă? Scrie la <a href="mailto:984.alexmihai@proton.me">984.alexmihai@proton.me</a> și include numărul comenzii.</p>
  </section>`;
}

/** Date structurate FAQPage; linkurile interne devin absolute. */
export function helpSchema(origin) {
  return {
    '@context': 'https://schema.org',
    '@type': 'FAQPage',
    mainEntity: questions.map(([name, answer]) => ({
      '@type': 'Question',
      name,
      acceptedAnswer: { '@type': 'Answer', text: String(answer).replace(/href="\//g, `href="${origin}/`) },
    })),
  };
}

export default function help({ root }) {
  setMeta({ title: 'Întrebări frecvente', description: HELP_DESCRIPTION, jsonld: helpSchema(SITE.origin) });
  mount(root, helpContent());
}
