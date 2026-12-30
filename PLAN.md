# Plan de produs RewardHub

Updated 30 December 2026.

## Starea verificată

The local 30 December release adds four work packages. Dependency updates and automated accessibility, asset-budget and multi-browser checks (`9d438d5`), weekly technical sprints, architecture labs, SVG certificates, Tech Duels and quiz resources (V19, `5a7ffb3`), targeted announcements, activity-based reward eligibility, AP ledger checks and administrative CSV export (V20, `2f4f9a0`), and AP ledger monitoring with optional deduplicated Resend alerts (`f93a331`). Production deployment requires owner-controlled publication and CI for the exact revision.

Verification also produced `eb0f65e` for the minimatch dependency fix and `51e27df` for authenticated CSV downloads, formula escaping, announcement confirmation, activity-day time-zone consistency, mobile duel layout and keyboard focus. The complete backend suite passed 319 tests, the affected backend classes passed 35 additional tests after remediation, frontend and tooling checks passed 19 and two tests respectively, and the systemd operations rehearsal passed 23 backup and 19 health checks. Chromium workflows through isolated nginx and Firefox/WebKit smoke checks passed, including keyboard navigation, modal focus, and the new administrative and gamification flows. Details are in [SECURITY-AUDIT.md](SECURITY-AUDIT.md).

Etapa locală din 29 decembrie 2026 completează traseele tehnice interactive (**Arborele de Skilluri** pe `/trasee` cu 4 specializări × 3 trepte și provocarea zilnică **Code Bug Hunter**, schema `V17`), colecțiile tematice de premii și recomandările explicate transparent în magazin, alertele deduplicate la pornirea ofertelor programate și pentru obiectivele de economisire (schema `V18`), instrucțiunile de utilizare specifice fiecărui premiu digital și roadmap-ul public al propunerilor din `/comunitate`, împreună cu remedierile de securitate `SEC-42`–`SEC-47` (canonizarea limitării la login, reguli de portofel/notificări/anulare pentru conturi neconfirmate, confidențialitatea autorilor/destinatarilor cu profil privat, eliminarea overflow-ului de paginare, headerele nginx `COOP`/`CORP`, actualizarea Tomcat la `11.0.30` și dezactivarea decompresiei/JWE în `JwtTokenProvider`). Verificarea locală completă a trecut 313 teste backend pe PostgreSQL 18.6, 17 teste unitare frontend, 2 teste de tooling, 55 de module ES, 22 de pagini SEO statice și suita completă E2E Chromium prin nginx la 320–1440 px, fără modificarea serviciului live sau `git push`.

Backendul folosește Java și Spring Boot, PostgreSQL și Flyway. Frontendul modular este în `frontend/`. Domeniul public trece prin Cloudflare și vhost-ul nginx `gtshop`.

Redesignul editorial folosește alb, grafit și cobalt, ilustrații SVG locale refăcute, catalog aerisit și teme light/dark. Pagina principală, navigarea, catalogul și componentele comune au fost verificate în Chromium la 320–1440 px, împreună cu fluxurile comerciale și de administrare. Auditul din 4 decembrie este în `SECURITY-AUDIT.md`: include remedieri pentru limitarea autentificării și logarea datelor, plus riscurile rămase. Versiunea `f18d611` a fost publicată pe VPS la 4 decembrie 2026, cu migrările V10–V15. Backupul a fost restaurat și verificat fără rețea, iar valorile coloanelor vechi din cele 25 de tabele au fost păstrate. Au rămas 3 conturi, 16 comenzi, 16 achiziții și 12 premii. Verificarea publică Chromium a trecut la 320–1440 px, fără operații de scriere.

Platforma activă este Spring Boot 4.1.3, actualizată cu limitele administrative în `3d05e2d`, publicată la 5 decembrie fără migrări sau rotații de chei. Scanarea celor 115 artefacte runtime nu mai raportează constatări și nu folosește excepții. Cele 273 de teste au fost executate pe Java 21 și 25 (271+2 pe 25); verificarea publică a trecut 40 de combinații randate complet și 11 sonde API, fără scrieri.

Etapa `3d05e2d` adaugă expirarea administrativă pe server, fără resetarea limitei prin rotație și fără prelungire prin polling. Datele private se elimină la expirare, inclusiv din rutele publice. Au trecut 283 de teste backend pe Java 25, 16 frontend, fluxurile Chromium și verificările publice numai prin citire. Cele 37 de tabele și istoricul Flyway sunt păstrate integral, fără migrări sau rotații de chei.

La 5 decembrie 2026 a fost publicată etapa HttpOnly/CSRF (`9986ddc`), fără migrări noi și fără rotația cheilor existente. Restaurarea fără rețea și comparația integrală a celor 37 de tabele au trecut. Chromium public a verificat 40 de combinații de pagină/lățime, numai cu citiri. Cele 271 de teste backend, 12 frontend și fluxurile complete izolate au trecut local; remote-ul nu a fost actualizat, conform regulilor repo-ului.

Noua aplicație a fost publicată pe `shop.micutu.com` la 11 noiembrie 2026, după confirmarea proprietarului și trecerea CI pe Java 21 și 25. Migrarea V2–V6, cele 3 conturi, cele 16 achiziții și soldurile existente au fost verificate. Filtrarea originii, interfața și API-ul funcționează în producție.

Actualizarea următoare a publicat sesiunile revocabile și preferințele de notificare, cu migrările V7–V8. Datele celor 22 de tabele existente au fost comparate integral înainte și după pornire. Dumpul curent a fost restaurat într-un PostgreSQL fără acces la rețea. CI a trecut pe Java 21 și 25, iar domeniul public a fost verificat din nou în browser. S-a reutilizat directorul release-ului și un singur set de fișiere de revenire în directorul de backup existent.

Obiectivul de economisire și corecția reducerilor pentru totaluri mari au fost publicate cu V9. Restaurarea dumpului și păstrarea integrală a celor 24 de tabele existente au fost verificate. Au rămas 3 conturi, 16 achiziții, 16 comenzi și 12 premii. Site-ul public a trecut verificările de browser, inclusiv acțiunea de obiectiv pentru vizitatori și protejarea API-ului privat.

Sursele includ V10 pentru stabilitatea cuvântului Wordle, istoricul personal paginat, filtre și replay fără recompensare suplimentară. Verificarea inițială a acestei funcții a trecut 181 de teste backend pe Java 25, 7 teste JavaScript și fluxurile reale de browser prin nginx. Funcția este publicată pe VPS împreună cu V10–V15.

Actualizarea din 4 decembrie include limitarea autentificării per cont, parole frecvente respinse, verificarea în doi pași obligatorie pentru administrare (V12), sezoane lunare de clasament (V13) și întrebări pe paginile de produs, cu moderare (V14). Aceste funcții sunt publicate; producția este la V15.

## Etapa 1 · Securitate și funcționare

| Lucrare | Stare | Criteriu de acceptare |
| --- | --- | --- |
| Eliminarea promovării la ADMIN pe baza emailului declarat | Implementată | Înscrierea și autentificarea păstrează rolul USER. Rolurile se modifică explicit de operator |
| Limitarea memoriei pentru rate limiting | Implementată | Număr finit de chei, ferestre separate și teste de regresie |
| Actualizarea Tomcat și a bibliotecilor cu remedieri disponibile | Implementată | Build verificat și inventar Maven scanat |
| Închiderea accesului direct la origine | Aplicată live | Cloudflare răspunde cu 200, conexiunea directă este respinsă |
| Interfață modulară responsive | Implementată | Navigare funcțională la 320, 390, 768, 1023, 1024 și 1440 px |
| Coș sincronizat cu operațiile în curs | Implementată | Adăugarea urmată imediat de deschiderea coșului afișează produsul |
| Rute pentru administrare, ajutor și erori | Implementate | Paginile se încarcă prin navigare și acces direct |
| Migrare de la schema live | Verificată cu date sintetice | V2–V6 pornesc din schema exportată și păstrează o achiziție veche de test |
| Publicarea coordonată a aplicației noi | Executată | Backup restaurabil, migrare, health și verificări publice trecute |
| Backup complet și restaurare cu date reale | Verificate | 3 conturi, 16 achiziții și 12 premii restaurate într-un PostgreSQL izolat |
| Copii de siguranță periodice și retenție | De configurat | Copii protejate, copie externă VPS-ului și verificări automate de restaurare |

## Etapa 2 · Funcții disponibile în versiunea pregătită

- Catalog cu căutare, categorii, sortare, stoc și oferte flash.
- Pagini de produs, recenzii verificate, voturi utile și raportare.
- Favorite pe server cu alerte pentru preț și disponibilitate.
- Coș, cote de preț server-side, reduceri de nivel și coduri promo.
- Checkout cu adresă de livrare, verificarea totalului și idempotency key.
- Istoric de comenzi, vouchere, copiere, anulare eligibilă și rambursare.
- Streak, freeze, quiz, Wordle, roată, cufere, misiuni și insigne.
- Bresle, clasamente, propuneri, voturi, notificări și recomandări.
- Profil, vizibilitate publică, schimbare parolă, export de date și ștergere de cont.
- Administrare pentru comenzi, membri, ajustări de puncte, stoc și jurnal.
- Comparație pentru maximum trei premii, cu link care păstrează selecția.
- Export CSV pentru întregul istoric, cu escaparea textului introdus de utilizatori.
- Verificator public de vouchere care trimite codul în corpul cererii.
- Instalare PWA și pagină de recuperare când conexiunea lipsește.
- Sesiuni active pe server, cu dispozitiv estimat, ultima utilizare și revocare individuală.
- Preferințe sincronizate pentru reduceri, reveniri în stoc, progres, comunitate și anunțuri.

Comparația, exportul CSV și verificatorul public au fost adăugate în această etapă. Frontendul aflat deja în lucru a fost completat și integrat cu API-urile existente.

## Etapa 3 · Identitate și încredere

1. Confirmarea adresei de email cu token cu expirare și utilizare unică.
2. Resetarea parolei cu răspuns uniform, limite de încercări și invalidarea sesiunilor.
3. MFA pentru administratori, cu coduri de recuperare și jurnal de modificări — publicată la 4 decembrie 2026. TOTP pentru orice cont, 10 coduri de recuperare de unică folosință, secret criptat, iar API-ul de administrare cere o sesiune confirmată cu codul.
4. Listă de sesiuni și revocare individuală, inclusiv data ultimei utilizări — publicate și verificate. Logout-ul revocă tokenul pe server. Maximum 10 sesiuni active per cont.
5. Sesiune în cookie HttpOnly, împreună cu CSRF și SameSite=Strict — publicată și verificată la 5 decembrie 2026 (`9986ddc`). Transportul API Bearer este separat, credencialul vechi din browser este eliminat, iar schimbarea contului între taburi este verificată pe server și client. Limitele administrative de 8 ore și 15 minute fără activitate sunt publicate ca `3d05e2d` și verificate la 5 decembrie. Rotațiile păstrează limita absolută; interfața elimină datele private la expirare.
6. Reward eligibility by earned XP and distinct days with positive XP-earning transactions is implemented locally in V20. Pricing and checkout both enforce the configured thresholds.
7. Invitații cu limite configurabile și istoric de acordare a bonusurilor.
8. Migrarea la Spring Boot 4.1.3 cu suport OSS activ — publicată și verificată la 5 decembrie 2026 (`b3f6281`), împreună cu Jackson 3, Security 7, Tomcat 11 și Flyway 12. Cele trei excepții Spring au fost eliminate. Upgrade-ul/revenirea au fost repetate cu date sintetice, inclusiv JWT/MFA. Cele 37 de tabele și istoricul Flyway au rămas identice la publicare; schema rămâne V15.

Serviciul de email și regulile pentru acordarea premiilor vor fi alese înainte de activarea funcțiilor care depind de ele. Confirmarea prin email trebuie legată de accesul la beneficii, altfel conturile multiple pot exploata în continuare bonusul inițial.

## Etapa 4 · Motive să revii

| Funcție | Comportament propus |
| --- | --- |
| Obiectiv de economisire | Implementat și verificat. Premiu țintă pe server, estimare prin calculul checkout, progres AP și o alertă per selecție când devine eligibil |
| Weekly technical sprints | Implemented locally in V19. Rotating weekly objectives, server-derived progress and one 180 AP claim per member per week |
| Sezoane de clasament | Publicate la 4 decembrie 2026. Luni calendaristice (ora României), top 10 după XP-ul lunii, minimum 300 XP, premii de 500/300/200/100 AP fără XP suplimentar, arhivă publică, numărătoare inversă și podiumuri pe profil |
| Trasee de învățare | Implementate și verificate local (V17). Arbore de Skilluri pe Java, Frontend, Python și DevOps (12 module pe 3 trepte secvențiale + bonus de finalizare a traseului) și provocarea zilnică Code Bug Hunter |
| Explicații după quiz | Caiet privat publicat la 4 decembrie 2026: întrebări și alegeri salvate, filtre pe categorie și greșeli, statistici și recapitulare interactivă fără AP. Curated learning resources are included locally in V19 |
| Architecture labs and certificates | V19 adds system-design cases unlocked by the first completed module, a one-time 120 AP reward per completed lab and downloadable SVG certificates based on current track progress |
| Technical duels | V19 adds asynchronous challenges with five technical questions and capped rewards (two rewarded duels per day) |
| Istoric Wordle | Publicat la 4 decembrie 2026. Paginare, filtre, replay pentru rundele încheiate și distribuire cu scor și grilă fără litere |
| Provocări de breaslă | Publicate la 4 decembrie 2026. Un obiectiv săptămânal rotit (XP, quiz-uri, Wordle, zile de prezență, misiuni), cu țintă după membrii activi. Contribuția rămâne la breasla din momentul câștigului. Membrii cu contribuție minimă primesc 150 AP dacă breasla atinge ținta, cel mult un premiu pe săptămână |
| Preferințe de notificare | Implementată selectarea a cinci categorii de alerte în aplicație. Agregarea periodică rămâne de evaluat |
| Colecții de premii | Implementate și verificate local. 4 colecții tematice în magazin și secțiunea „Pentru tine” cu motiv explicat pe baza traseului tehnic, ofertelor active și soldului AP |
| Alerte de obiectiv | Implementate și verificate local (V18). Notificări deduplicate când premiul țintă sau din favorite revine în stoc ori intră într-o ofertă imediată sau programată |

Fiecare recompensă nouă va avea plafon, reguli de eligibilitate și protecție la cereri simultane. Indicatorii de produs vor urmări activarea, revenirea la 7 zile și comenzile finalizate, cu date agregate.

Obiectivul se alege din pagina produsului sau din Favorite și apare și pe pagina principală. Se păstrează pe server, se poate elimina și nu rezervă AP sau stoc. Prețul include oferta pentru care contul este eligibil și reducerea de nivel, fără cod promo. Alertele țin cont de stoc, nivel, premiile deja deținute și preferința de progres. Verificarea periodică procesează maximum 100 de obiective într-un lot, cu prioritate pentru cele neverificate de mult timp.

Caietul de quiz păstrează numai răspunsurile trimise după activarea V11. Întrebarea, variantele, alegerea și explicația rămân cele de la rezolvare, inclusiv după actualizarea conținutului. Utilizatorul poate filtra greșelile pe categorii și relua local întrebarea, fără schimbarea rezultatului sau acordarea altor AP. Răspunsurile vechi nu sunt reconstruite din banca actuală. Formularul nou verifică și versiunea conținutului vizibil înainte de trimitere.

## Etapa 5 · Magazin și comunitate

Contractul administrativ pentru promoții este întărit și publicat: editări condiționate de versiune, contoare păstrate la cumpărare, eliminarea explicită a expirării și coduri duplicate respinse controlat. Generatorul zilnic evită ofertele programate suprapuse, iar notificările wishlist rulează după commit. Interfața de administrare a promoțiilor este publicată la 4 decembrie 2026.

- Editor de produse — publicat la 4 decembrie 2026. Creare și editare cu previzualizare live, imagini din biblioteca locală, activare, marcaj „nou”, tip de livrare, nivel minim și limite. Stocul se ajustează separat; versiunile vechi nu pot suprascrie modificările concurente.
- Editor de oferte și coduri promo — publicat la 4 decembrie 2026. Oferte imediate/programate, încheiere și anulare confirmate, coduri procentuale sau fixe, plafon, minim, expirare, utilizări, activare și simularea reducerii. Filtrele și paginarea se păstrează în URL; conflictele păstrează ciorna, iar schimbarea contului elimină pagina și confirmările.
- Notificări deduplicate la începutul ofertelor programate — implementate și verificate local (V18). Workerul `ScheduledDealAlerts` marchează atomic `notified_at` la activarea ofertelor programate și trimite alerte deduplicate pentru favorite și obiective.
- Cozi de moderare pentru recenzii și propuneri, cu motiv și istoric — publicate la 4 decembrie 2026. Secțiunea „Moderare” reunește întrebările fără răspuns, conținutul raportat și propunerile în așteptare; autorul primește motivul, iar decizia apare în jurnal.
- Targeted member announcements implemented locally in V20, with guild, minimum tier and email-verification filters, preview of the recipient count, confirmation, in-app delivery and audited history.
- Căutare și filtrare în istoricul comenzilor, cu legături către produs — publicate la 4 decembrie 2026. Căutare după ID și numele istoric al produsului, status, livrare, perioadă și sortare; rezumate fără adrese sau vouchere.
- Repetarea unei comenzi — publicată la 4 decembrie 2026. Previzualizare la prețurile actuale, păstrarea produselor existente în coș și confirmare legată de starea verificată. Dacă repetarea integrală nu este posibilă, coșul rămâne neschimbat; plata rămâne în checkout.
- Rezervări de stoc cu expirare, pentru a limita blocarea inventarului.
- Instrucțiuni de livrare specifice fiecărui premiu digital — implementate și verificate local în detaliul comenzii și în verificatorul public de vouchere.
- Integrare reală cu furnizorul de transport ales și actualizări verificate de status.
- Întrebări despre produse, cu raportare, moderare și limite de publicare — publicate la 4 decembrie 2026. Răspunsurile celor care au primit premiul sunt marcate, iar ale echipei apar ca oficiale. Există voturi „util”, raportare, cel mult 5 întrebări și 20 de răspunsuri pe zi, notificări pentru autor și export GDPR.
- Listă publică de funcții cerute și statusul deciziilor de produs — implementată și verificată local în `/comunitate` („Roadmap public de premii & decizii” cu filtre după stadiu și categorie).
- Administrative order CSV implemented locally in V20, limited to 5,000 orders, filtered by status, protected by admin authorization and journaled. It excludes email addresses, phone numbers and street addresses.

## Etapa 6 · Calitate, SEO și CI

Verificarea locală include backendul cu PostgreSQL real, teste pentru securitatea frontendului și fluxuri de browser prin nginx. Workflow-ul pregătit rulează pe Java 21 și 25, folosește permisiuni GitHub de citire și versiuni de Actions fixate prin SHA.

Buildul frontend generează HTML pentru catalog și produsele active, titluri și canonical pentru paginile publice, sitemap și robots. Metadatele pentru paginile private sunt completate prin `X-Robots-Tag` și aplicație. Paginile generate trebuie reconstruite când se schimbă catalogul.

Pagina de ajutor publică FAQPage, iar produsele publică Product și BreadcrumbList. Schema produselor este comună paginii live și HTML-ului static, generat din aceeași sursă. Build-ul respinge JSON-LD invalid, paginile fără canonical unic sau h1 și paginile lipsă din sitemap. ESLint (fixat pe 10.13.0) rulează în CI pentru identificatori nedefiniți, importuri nefolosite și cod inaccesibil. Dependabot propune săptămânal actualizări pentru Maven și npm, iar lunar pentru Actions, după 14 zile de la publicarea versiunii. Publicate la 4 decembrie 2026.

De continuat după publicare cu măsurători din trafic real.

Stările de selecție din catalog, favorite, comparație, istoric, clasament, comunitate și profil, precum și validarea codului promo, sunt corectate local. Valorile ARIA sunt explicite, astfel încât stilurile active și cititoarele de ecran primesc aceeași stare. Browserul verifică filtrele după reîncărcare, culorile selecției, taburile și valorile atributelor pe paginile vizitate.

- Compressed asset and font budgets implemented as automated checks. Real mobile Core Web Vitals measurements remain pending.
- Selected WCAG AA contrast pairs and keyboard smoke checks implemented. Complete keyboard and screen-reader review remains pending.
- Firefox and WebKit public-route and keyboard smoke checks added to CI.
- Search Console, sitemap trimis și verificarea paginilor indexate.
- Teste de încărcare pe un mediu izolat și verificarea limitelor poolului DB.
- API availability, stale email queue, verified backups and AP ledger balance-end discrepancies are monitored by the local operations code. Optional Resend incident and recovery notifications are deduplicated. Production delivery, aggregate 5xx, rejected-authentication and administrative-action alerting remain pending.
- Politici de retenție pentru loguri, backupuri și datele asociate comenzilor.

## Reguli de livrare

Fiecare etapă verificată are commit separat, cu identitatea Git existentă a utilizatorului. Mesajele nu includ coautori sau atribuire către asistent. Funcțiile externe se livrează după alegerea serviciului și configurarea credentialelor sale.

Push-ul este făcut exclusiv de proprietar. Modificările noi rămân în commituri locale, fără actualizarea ramurilor remote prin Git sau API.
