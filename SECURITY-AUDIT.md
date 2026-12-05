# Audit RewardHub

Evaluare începută la 11 noiembrie 2026, actualizată la 5 decembrie 2026. Operator confirmat de proprietar — Dragne Alexandru Mihai, 984.alexmihai@proton.me.

## Limitarea operațiilor PostgreSQL — 5 decembrie 2026

Timeout-ul nginx nu garanta oprirea operațiilor SQL, iar poolul limita numai numărul conexiunilor și așteptarea pentru una liberă. Fiecare conexiune nouă primește acum `lock_timeout=5s`, `statement_timeout=10s` și `idle_in_transaction_session_timeout=15s`, prin inițializarea Hikari. Nu sunt schimbate setările globale PostgreSQL, rolurile sau celelalte aplicații de pe VPS. Nu există migrare de schemă. Limitele sunt per statement/obținere de lock, nu un termen total al cererii. [PostgreSQL](https://www.postgresql.org/docs/18/runtime-config-client.html#RUNTIME-CONFIG-CLIENT-STATEMENT), [HikariCP](https://github.com/brettwooldridge/HikariCP#configuration-knobs-baby).

Timeout-urile și indisponibilitatea conexiunilor primesc 503 `SERVICE_BUSY`, cu un cod de corelare și fără mesaje ori cauze SQL. Conflictele de lock din operații păstrează 409 `BUSY`. A fost acoperit și SQLSTATE `55P03`, lăsat neclasificat de traducătorul JDBC implicit. Un eșec al bazei în filtrul de autentificare elimină identitatea parțială și oprește cererea cu 503. Nicio scriere nu este repetată automat; un rezultat necunoscut în apropierea commitului trebuie verificat înainte de repetarea manuală.

Suita completă a trecut 288 de teste backend pe Java 25. Cele cinci teste noi verifică setările a două conexiuni distincte și faptul că o conexiune directă păstrează valorile serverului; anularea reală la 10 secunde; rollbackul soldului și registrului deja scrise; anularea unui lock; blocarea autentificării la 5 secunde fără executarea mutației; terminarea unei tranzacții inactive și funcționarea cererilor următoare. Testul de redacție include erori de timeout și SQL neclasificat. Toate folosesc PostgreSQL izolat și date sintetice, iar endpointurile de probă există numai în codul testelor.

Revizuirea CISO urmărește epuizarea poolului prin interogări/blocaje, tranzacțiile financiare parțiale și repetarea unei operații cu rezultat necunoscut. Primele două sunt acoperite de anulări și rollback; ultima păstrează verificarea manuală și idempotency pentru checkout. O compromitere completă a backendului păstrează aria de impact documentată anterior; aceste limite nu împiedică executarea de SQL de către un backend deja compromis. ALE și MTTD nu sunt măsurate. Evenimentele de indisponibilitate au coduri de corelare, dar alerta automată rămâne restantă.

Runbookul pentru valuri de 503/409 și revenire se află în `deploy/README.md`. Repetiția efectivă a anulat debitări sub timeout și a confirmat recuperarea, fără reluări automate. Revenirea fără migrări se face prin aplicația precedentă dacă amprentele datelor sunt identice; dumpul vechi nu se restaurează după reluarea scrierilor. Nu se introduc furnizori externi sau schimbări de chei. Cerințele de notificare, contractele și contactul operatorului rămân cele documentate anterior. Testarea capacității sub încărcare rămâne necesară.

Verificarea Chromium completă prin nginx a trecut cu noul JAR și PostgreSQL izolat, inclusiv autentificare/MFA, comenzi, solduri, izolarea conturilor și administrare. JAR-ul a fost inspectat: include limitele implicite, iar controllerele de probă din teste lipsesc. Frontendul aplicației nu este modificat în această etapă.

Publicat ca `fa5425d`, în același release, cu revenire la `3d05e2d`. Backupul consistent din `/var/backups/gtshop` a fost restaurat fără rețea și comparat integral. Toate cele 38 de tabele, inclusiv istoricul Flyway, au rămas identice în restaurare și după pornirea aplicației, înainte de redeschidere. Schema rămâne V15, cu 3 conturi, 16 comenzi, 16 achiziții și 12 premii. Configurația privată și frontendul publicat au rămas identice.

Trei răspunsuri 200 consecutive au confirmat redeschiderea. Verificarea publică a trecut 40 de combinații de pagină/lățime și 11 sonde API GET, inclusiv cookie-ul CSRF, accesul anonim 401, clientul vechi 426 și hashurile modulelor. Nu s-au trimis scrieri de test producției. Originea HTTPS respinge accesul direct la API; HTTP redirecționează cu 301. Setul existent de backup a fost înlocuit, fără directoare suplimentare. Nu s-a făcut push și nu s-a declanșat CI.

## Corectarea verificării vizuale — 5 decembrie 2026

Verificatorul temporar de publicare folosea un predicat asincron în `waitForFunction`. În versiunea Playwright folosită, un Promise poate încheia așteptarea înainte ca valoarea sa să devină adevărată: reproducerea `async () => false`, cu timeout de 300 ms, a întors `false` după 15 ms. Acest lucru permitea capturi ale HTML-ului SEO sau ale scheletului de încărcare, fără a proba randarea finală.

Remedierea persistentă este în `frontend/scripts/rendered-page.mjs:4`: importul modulului se așteaptă separat, iar predicatul de polling întoarce sincron un boolean, verificat explicit. `frontend/scripts/public-check.mjs` confirmă și titlul paginii, eliminarea scheletelor, imaginile decodate și lipsa overflow-ului. Blochează orice metodă de modificare a API-ului și eșuează dacă a fost încercată o asemenea cerere. Verificarea manuală prin Playwright CLI și sonda nouă au confirmat interfața randată.

Comanda repetabilă este `npm run check:public`. Cele 40 de combinații de pagină/lățime și cele 11 sonde GET au trecut din nou; cookie-ul CSRF, accesul anonim 401, clientul vechi 426 și hashurile modulelor sunt valide. Dovezile noi, inclusiv capturile light/dark/mobile, sunt în `output/playwright/public/`. Lint, cele 16 teste frontend, cele 2 teste de tooling și verificarea celor 52 de module au trecut. Nicio rută sau bibliotecă a aplicației publicate nu a fost modificată în această corecție a verificatorului.

Revizuirea JavaScript a urmărit și stocarea credentialelor, inserțiile DOM și semnalele dintre taburi: credentialul rămâne HttpOnly, semnalele persistente conțin numai un nonce, iar template-urile escapează valorile înaintea inserării. Referințele skillului utilizat acoperă frontendul JavaScript; verificările backendului Java rămân cele documentate în etapele Spring și sesiuni.

## Durata sesiunilor administrative — 5 decembrie 2026

Sesiunile ADMIN au acum maximum 8 ore și expiră după 15 minute fără activitate. Implementarea este publicată ca `3d05e2d` și verificată pe VPS. Conturile obișnuite păstrează politica existentă. Termenul este verificat server-side, pentru cookie și Bearer, inclusiv pe sesiunile vechi folosind `created_at` și `last_seen_at`. Tokenurile administrative noi sunt limitate și în JWT. Nu există migrare de schemă sau chei noi.

Registrul de sesiuni este verificat sub blocarea rândului. Ora reală este citită după obținerea blocării: o cerere care a așteptat până după expirare nu poate reînvia sesiunea. Bootstrapul, CSRF și pollingul notificărilor nu actualizează activitatea. Browserul trimite un puls cu CSRF numai după interacțiuni de utilizator, cel mult o dată pe minut per tab administrativ. Operațiile și citirile interactive actualizează registrul la cel mult un minut pentru ADMIN, respectiv cinci minute pentru ceilalți; termenul administrativ folosește ultima activitate înregistrată.

Schimbarea parolei și logout-all păstrează limita absolută a sesiunii administrative anterioare, înainte de revocare și emiterea noului JWT. Rotirile repetate nu pot acorda alte opt ore. O sesiune deja expirată este refuzată înaintea rotației. Autentificarea completă, inclusiv MFA când este activ, pornește o sesiune nouă.

`X-Session-Expires-At` comunică termenul efectiv. Bootstrapul și metadatele cookie folosesc minimum dintre expirarea JWT, limita absolută și limita de inactivitate. Cookie-ul nou păstrează expirarea absolută, astfel încât activitatea validă nu cere reemiterea JWT-ului. Clientul verifică termenul pe server la expirarea locală, fără să-l prelungească: activitatea din alt tab păstrează pagina și datele curente, iar absența unei sesiuni valide sau eșecul verificării elimină starea privată. La expirare, DOM-ul privat este golit înainte de încărcarea rutei noi, inclusiv secțiunile personale din paginile publice.

Au trecut 283 de teste backend pe Java 25, incluzând 10 teste noi: limite pe sesiuni vechi/noi, polling, activitate reală, rotații repetate, schimbarea parolei, metadate/cookie și cererea blocată până după expirare. Cele 16 teste frontend includ expirare, continuarea unei sesiuni active în alt tab, rețea indisponibilă și actualizarea termenului. Cele 2 teste de tooling, lint și verificarea celor 52 de module au trecut. Chromium complet prin nginx include profilul expirat și eliminarea istoricului personal Wordle, plus fluxurile comerciale/MFA/admin existente. OSV verifică aceleași 115 artefacte fără constatări și fără excepții; npm și Gitleaks au trecut.

Publicarea a înlocuit `b3f6281` în același release. Backupul consistent, în același `/var/backups/gtshop`, a fost restaurat fără rețea și comparat integral. Cele 37 de tabele ale aplicației și istoricul Flyway au rămas identice în copia restaurată și după pornirea aplicației, înainte de redeschidere: 3 conturi, 16 comenzi, 16 achiziții și 12 premii. Schema rămâne V15; configurația privată și cheile JWT/MFA sunt neschimbate.

Trei răspunsuri 200 consecutive au confirmat redeschiderea. Chromium public a trecut 40 de combinații de pagină/lățime cu randare completă, capturi light/dark/mobile și imagini decodate. Cele 11 sonde GET pentru API-uri publice și acces anonim, cookie-ul CSRF, hashurile modulelor și răspunsurile 401/426 au trecut. Nicio scriere de test nu a fost trimisă producției. Originea directă rămâne închisă. Backupul curent permite revenirea la `b3f6281`; remote-ul nu a fost actualizat și CI nu a fost declanșat.

Riscul urmărit este folosirea îndelungată a unei sesiuni administrative furate sau lăsate deschise și păstrarea datelor pe ecran după expirare. Un atacator care poate folosi credentialul poate genera activitate; limita absolută rămâne obligatorie și nu poate fi resetată prin rotație. Un script compromis în aceeași origine poate încă executa acțiuni până la expirare. Backendul păstrează aceeași arie de impact la compromitere completă; ALE, MTTD, alertarea și furnizorii rămân cele documentate anterior. Runbookul de revocare și revenire se aplică fără restaurarea automată a unui dump după redeschidere.

Politica urmează separarea dintre expirare inactivă și absolută, impusă pe server: [OWASP Session Management](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html#session-expiration). Taburile vechi trebuie reîncărcate pentru noul cronometru din interfață; limitele serverului se aplică imediat.

## Platformă Spring — 5 decembrie 2026

Spring Boot 4.1.3 este publicat pe VPS ca `b3f6281`, după implementarea și verificarea locală din `f20512a`. Ramura 4.1 are suport OSS activ. BOM-ul gestionează Spring Framework 7.0.11, Spring Security 7.1.3, Tomcat 11.0.27, Hibernate 7.4.15 și Flyway 12.4. Aplicația folosește Jackson 3.1.8 și springdoc 3.2.1; JJWT păstrează dependența sa Jackson 2, gestionată separat de BOM. Commons Lang rămâne fixat la 3.21.0 pentru a nu pierde remedierea deja verificată.

Cele trei constatări Spring condiționate au dispărut din inventarul scanat. `scripts/dependency-exceptions.json` este gol; scanarea OSV verifică 115 artefacte runtime fără rezultate raportate și fără excepții. Auditul npm raportează zero vulnerabilități. Aceste rezultate sunt limitate la inventarele și baza de avertizări verificate, nu reprezintă absența tuturor vulnerabilităților.

Starterele MVC/Flyway și testele au fost adaptate modulelor Boot 4. Codul aplicației a trecut la API-ul Jackson 3, cu opțiunile de compatibilitate pentru contractul JSON existent. Testele suplimentare verifică date ISO, precizia valorilor temporale din PostgreSQL, solduri numerice, câmpuri opționale omise, lipsa câmpurilor private și generarea OpenAPI/Swagger. Fluxul browserului păstrează HttpOnly, CSRF, MFA și controalele de identitate între taburi.

Dovezi: 271 de teste existente plus 2 teste de compatibilitate pe Java 25; toate cele 273 de teste pe Java 21. JDK-ul 21 de verificare a fost descărcat separat, verificat SHA-256 și eliminat după execuție. Cele 12 teste frontend, 2 de tooling, ESLint, 52 de module, buildul cu 21 de pagini și fluxurile Chromium complete prin nginx au trecut. Gitleaks 8.30.1 a verificat istoricul și sursele curente. Nu a fost actualizat remote-ul și CI nu a fost rulat pentru aceste commituri.

Repetiția a folosit doar DDL-ul și istoricul tehnic Flyway din producție, într-un PostgreSQL separat, populat cu un cont și o comandă sintetice. A pornit aplicația instalată, apoi Boot 4, apoi aplicația precedentă. Cele 37 de tabele au rămas identice la fiecare schimbare. JWT-ul existent, profilul și comanda au funcționat după upgrade; secretul MFA criptat a permis autentificarea TOTP pe noua versiune, iar JWT-ul nou a funcționat după revenire. Nu se introduc migrări de schemă; versiunea rămâne V15.

Publicarea a reutilizat release-ul și `/var/backups/gtshop`. Dumpul consistent a fost restaurat fără rețea și comparat integral: cele 37 de tabele ale aplicației și istoricul Flyway au rămas identice. Aceeași comparație a trecut după pornirea Boot 4, înainte de redeschidere. Schema rămâne V15, cu 3 conturi, 16 comenzi, 16 achiziții și 12 premii. Configurația privată este identică arhivei de revenire; cheile JWT/MFA nu au fost schimbate.

Redeschiderea a fost confirmată prin trei răspunsuri 200 consecutive. Chromium public a trecut 40 de combinații de pagină/lățime, așteptând randarea JS completă; capturile light/dark și mobile au imaginile decodate. Nu s-au executat scrieri API. Politica cookie-ului CSRF, lipsa tokenului persistent, bootstrapul anonim, 401/426, hashurile modulelor și cele 11 sonde GET pentru API-urile publice/controlul accesului au trecut. Originea directă rămâne închisă, iar portul backend rămâne pe loopback. Backupul curent permite revenirea la `9986ddc`.

Revizuirea CISO urmărește regresii de autorizare/CSRF, expunerea datelor prin serializare și indisponibilitatea sau modificarea bazei la pornire. Testele de acces și contract, repetiția de upgrade/revenire și backupul verificat sunt controalele acestei etape. Un compromis complet păstrează aria de impact documentată mai jos; ALE și MTTD nu sunt măsurate. Runbookul de mentenanță/revenire a fost repetat pe date sintetice, inclusiv păstrarea sesiunii și MFA. După reluarea scrierilor, un dump vechi nu se restaurează automat. Nu sunt introduși furnizori externi cu acces la date și nu se schimbă cheile. Cerințele operaționale, contractuale și de notificare rămân cele documentate anterior.

Surse: [ghidul oficial Boot 4](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide), [matricea springdoc](https://springdoc.org/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot) și inventarul Maven efectiv rezolvat la verificare.

## Sesiuni browser — 5 decembrie 2026

SEC-07 este remediată și publicată pe VPS la 5 decembrie 2026, în release-ul `9986ddc`. Browserul primește JWT-ul numai în `__Host-rh-session`, cu `Secure`, `HttpOnly`, `SameSite=Strict`, `Path=/` și fără `Domain`. Loginul, înscrierea, confirmarea MFA și rotația parolei/sesiunii nu returnează JWT în JSON. Bootstrapul expune numai metadatele sesiunii și profilul. Credencialul vechi `gt.session` este eliminat din browser; `localStorage` păstrează pentru sincronizare numai un nonce fără date personale. Utilizatorii interfeței vechi trebuie să reîncarce pagina și să se autentifice din nou.

CSRF este verificat inclusiv la login și la cererile implicite cu cookie. Se folosește repository-ul Spring cu cookie `__Host-rh-csrf` HttpOnly și token XOR mascat obținut printr-un GET fără cache. Rotația are loc numai la emiterea reală a sesiunii și la logout. O regresie verifică două scrieri autentificate consecutive: reconstruirea autentificării JWT nu mai șterge cookie-ul CSRF după prima scriere.

Fiecare cerere asociată unei sesiuni trimite identificatorul public așteptat. Un tab cu identitate veche primește `SESSION_CHANGED` înainte de a citi sau modifica datele noului cont. Clientul verifică proprietarul și înainte de trimitere, și după răspuns, serializează scrierile între taburi prin Web Locks și elimină datele private la semnalele BroadcastChannel/storage. Nu reîncearcă automat mutațiile. Logout-ul nereușit păstrează sesiunea vizibilă și cere reîncercare, iar logout-ul confirmat și ștergerea contului elimină cookie-ul.

Clienții API Bearer sunt păstrați. Selectarea acestui transport ignoră complet cookie-urile ambientale, astfel încât un script nu poate transforma cookie-ul într-un JWT exportabil printr-un endpoint de rotație. Cererile fetch ale interfeței vechi, fără transport explicit, primesc `CLIENT_UPDATE_REQUIRED` (426). Scripturile Node care folosesc API-ul declară și ele transportul. Tokenurile Bearer existente nu sunt revocate în masă de această publicare; rămân supuse expirării, versiunii contului și registrului de sesiuni.

Dovezi locale: 271 de teste backend pe Java 25, apoi cele 8 teste ale transportului browser după restrângerea filtrului de migrare la API; 12 teste frontend, 2 de tooling, ESLint și verificarea celor 52 de module. Chromium prin nginx și PostgreSQL izolat a trecut fluxurile comerciale, MFA, administrarea, izolarea conturilor și deconectarea cu rețea întreruptă. Buildul are 21 de pagini verificate. Gitleaks a verificat istoricul și sursele curente, cu arhiva 8.30.1 verificată SHA-256. Auditul npm nu are vulnerabilități raportate; cele trei excepții Spring de mai jos rămân condiționate și expiră la 11 decembrie. Nu a fost actualizat remote-ul și nu s-a executat CI pentru aceste commituri.

Publicarea a reutilizat release-ul și directorul de backup existente. Dumpul consistent a fost restaurat într-un PostgreSQL fără rețea, iar numărul de rânduri și amprentele tuturor celor 37 de tabele au fost identice. După pornirea noii aplicații, comparația integrală a trecut din nou înainte de redeschidere. Schema a rămas V15, cu 3 conturi, 16 comenzi, 16 achiziții și 12 premii. Cheile JWT/MFA nu au fost schimbate.

Prima sondă după redeschiderea nginx a primit încă 503 în timpul reload-ului asincron. Nu s-a restaurat baza după reluarea traficului. Trei sonde ulterioare consecutive au confirmat 200. Chromium public a trecut 40 de combinații de pagină/lățime (320–1440 px), fără scrieri API, erori JavaScript/CSP sau overflow. Au fost verificate bootstrapul anonim, cookie-ul CSRF Secure/HttpOnly/Strict și fără Domain, API-ul privat 401 și clientul vechi 426. Modulele servite public, JAR-ul și manifestul instalat corespund artefactelor verificate; originea directă rămâne închisă.

Riscul principal rămas pentru această schimbare este executarea unui script autorizat compromis: HttpOnly împiedică citirea cookie-ului, dar nu acțiunile din aceeași origine. Durata JWT rămâne 7 zile; limitele de inactivitate și durata conturilor privilegiate sunt restante. Nu există migrări noi, furnizori noi sau rotații de secrete. Aria unui compromis complet al backendului, lipsa unui MTTD măsurat și cerințele operaționale rămân cele documentate mai jos.

Repetiția procedurală pentru o sesiune compromisă a urmărit izolarea API-ului, revocarea prin registru/versiune, verificarea accesului refuzat și reconectarea. Testele izolate confirmă logout-all și invalidarea vechii credențiale. Revenirea acestei etape păstrează mentenanța până la verificarea aplicației precedente; dacă datele sunt identice și nu există migrări, nu necesită restaurarea bazei. După redeschiderea scrierilor nu se restaurează automat dumpul vechi. Aceasta nu înlocuiește exercițiul operațional complet de incident și alertare.

## Reevaluare din 4 decembrie 2026

Verdict CISO: **MITIGATE THEN SHIP**. Redesignul și remedierile au trecut verificările izolate și au fost publicate pe VPS la 4 decembrie 2026, cu autorizarea explicită a proprietarului. Riscurile restante de mai jos nu au fost eliminate prin publicare. La această reevaluare, SEC-07 și SEC-08 erau prioritare; SEC-07 a fost remediată la 5 decembrie. Cele trei avertizări Spring au excepții condiționate care expiră la 11 decembrie 2026. Nu reprezintă o certificare ASVS sau absența tuturor vulnerabilităților.

Evaluarea acoperă autentificarea, MFA, revocarea sesiunilor, autorizarea între conturi, prețurile și concurența tranzacțiilor, conținutul comunitar, validarea și escaparea, exportul/ștergerea, cache-ul privat, nginx/CSP, dependențele și secretele din Git. Testele folosesc PostgreSQL separat și date sintetice. Verificările funcționale de producție au folosit numai citiri publice și controale anonime de acces; nu au fost executate înscrieri, comenzi sau atacuri de încărcare. La publicare, datele au fost comparate prin agregate și amprente per tabel, iar backupul complet a fost restaurat numai pentru verificarea integrității, într-un container fără rețea și fără a conecta aplicația la acea copie.

### Publicarea din 4 decembrie 2026

Release-ul `f18d611` rulează în directorul existent. CI pe Java 21 și 25 este verde. Repetiția V9 → V15 și revenirea la V9 au folosit schema live cu date sintetice și au păstrat toate cele 25 de tabele existente. În mentenanță, dumpul complet a fost restaurat fără rețea și comparat prin număr de rânduri și amprente. După migrarea live, aceleași coloane au rămas identice: 3 conturi, 16 comenzi, 16 achiziții și 12 premii. V10–V15 sunt aplicate cu succes.

Cheia `MFA_SECRET` separată a fost generată înainte de prima activare TOTP și păstrată numai în configurația privată. Backupul și configurația pentru revenire folosesc același `/var/backups/gtshop`, cu acces root. Artefactele instalate au trecut verificarea SHA-256. API-ul a fost redeschis după health și comparația datelor. Chromium public a trecut homepage light/dark, catalog, produs, Wordle, bresle, clasament, ajutor și autentificare la 320–1440 px, fără scrieri API sau erori JavaScript/CSP. API-urile private răspund cu 401. Conexiunea directă la IP-ul public al originii s-a închis fără răspuns HTTP; accesul local de loopback rămâne permis de regula existentă.

Prima încercare de mentenanță s-a oprit înainte de backup/migrare: Cloudflare respingea user-agentul implicit Python cu 403. Aplicația veche a rămas activă. Verificarea cu un user-agent explicit a confirmat mentenanța, apoi publicarea s-a încheiat. Controalele Cloudflare nu au fost dezactivate.

### Probleme remediate

| ID | Prioritate | Scenariu și impact | Remediere și dovadă |
| --- | --- | --- | --- |
| SEC-34 | P2 | Când tabela de limitare atingea capacitatea, verificarea unei chei necunoscute indica disponibilitate, deși eșecurile ei nu mai puteau fi memorate. Un atac distribuit putea pierde plafonul per cont nou | Cheile noi sunt refuzate la capacitate. Contoarele deja urmărite își păstrează regulile; curățarea eliberează capacitatea. `RateLimiterTest` verifică refuzul și revenirea |
| SEC-35 | P2 | Cererile de parolă sau MFA puteau trece verificarea limitei, aștepta blocarea contului, apoi verifica alte coduri după atingerea pragului de eșecuri | Pragul este recitit după blocare. `AuthThrottleTest` simulează eșecurile intervenite în așteptare și verifică refuzul înainte de parolă, cod sau emiterea unei sesiuni |
| SEC-36 | P2 | Mesajele SQL și lanțurile de excepții puteau trimite datele unui rând respins în logurile HTTP sau ale taskurilor periodice | `SafeLog` păstrează codul de corelare, tipul și locul erorii, fără mesaj/cauze. Handlerul de integritate nu mai scrie mesajul driverului, iar loggerul SQL brut Hibernate este oprit. `ErrorLoggingTest` verifică logurile și răspunsurile cu valori sintetice sensibile |
| SEC-37 | P2 | Toolingul ESLint folosea un minimatch afectat de avertizări moderate | ESLint 10.16.0 și lockfile actualizat; auditul npm nu mai raportează vulnerabilități, inclusiv în dependențele de dezvoltare |
| SEC-38 | P1 | Platforma Spring 3.5 nu mai avea suport OSS, iar trei avertizări necesitau excepții condiționate | Boot 4.1.3 și biblioteci compatibile publicate ca `b3f6281`; 115 artefacte runtime scanate fără constatări și fără excepții. Upgrade/revenire, contracte API și domeniu public verificate |
| SEC-39 | P1 | Sesiunile administrative aveau durata generală de șapte zile, fără expirare inactivă | Limită server de 8 ore/15 minute, polling exclus din activitate, JWT-uri noi plafonate și rotații fără resetarea limitei. Publicat ca `3d05e2d`, verificat prin 10 teste suplimentare |
| SEC-40 | P2 | La expirare, paginile publice puteau păstra secțiuni private; redirecționarea păstra DOM-ul până la încărcarea modulului nou | Cronometru cu verificare server, eliminarea imediată a DOM-ului privat și rerandarea rutelor publice. Regresii în Chromium pentru profil și istoricul Wordle |
| SEC-41 | P2 | Interogările și lockurile puteau continua după timeout-ul HTTP, ocupând conexiuni sau păstrând tranzacții deschise | Limite per conexiune 5s/10s/15s, răspunsuri controlate și rollback verificat prin cinci teste noi. Testarea capacității și alertarea rămân restante |

### Dependențe și secrete

Inventarul OSV verifică 95 de artefacte runtime. Rămân trei avertizări Spring condiționate: `GHSA-549f-4rpc-3rw9`, `GHSA-j9f9-w8pj-32f8` și `GHSA-pc63-qcmh-9cmg`. Prima cere `EscapedErrors` și randarea HTML a erorilor; aplicația folosește controllere JSON, fără acel wrapper și fără JSP. Testul `bindingErrorsReturnOnlyJsonMessagesWithoutRejectedValues` verifică un input HTML malițios. Celelalte două cer fragmente HTML prin SSE, respectiv view-uri XSLT, pe care codul nu le folosește. Aceste constatări au fost revizuite pentru configurația curentă; bibliotecile nu sunt declarate reparate prin excepții. Remediul OSS pentru CVE-2026-59281 este Spring Framework 7.0.9+, iar 6.2.20 este disponibil prin suport enterprise. [Buletinul Spring](https://spring.io/security/cve-2026-59281/)

Scanarea Gitleaks folosește versiunea 8.30.1, arhiva verificată SHA-256, redacție completă și configurația repo-ului. Excepția existentă este limitată la trei parole sintetice din testele izolate. Nu au fost extinse excepțiile pentru a ascunde rezultate. Semnalările acestor parole într-o scanare fără configurația repo-ului sunt fixture-uri, nu credențiale de producție.

Verificarea locală pe Java 25 a trecut 263 de teste backend, inclusiv 5 teste noi de regresie. Cele 8 teste frontend, cele 2 teste de tooling, verificarea celor 52 de fișiere JavaScript și ESLint au trecut. Fluxurile Chromium prin nginx includ navigare la 320–1440 px, homepage light/dark, checkout, izolarea conturilor, MFA, moderare și administrarea catalogului/promoțiilor. Buildul verifică permisiunile pentru nginx și datele structurate din 21 de pagini generate. Istoricul Git și directoarele de cod curente au trecut scanarea de secrete.

### Model de amenințări și impact

| STRIDE | Scenariu actual | Probabilitate | Impact |
| --- | --- | --- | --- |
| Spoofing și elevation of privilege | Un script autorizat compromis execută acțiuni în sesiunea browserului, inclusiv pe un cont administrativ; HttpOnly împiedică citirea cookie-ului | Medie, condiționată de XSS sau compromiterea unui script autorizat | Ridicat |
| Tampering | Conturi multiple revendică bonusuri și premii fără identitate/email confirmat, de la surse distribuite | Medie | Ridicat pentru stoc și costul premiilor |
| Information disclosure și DoS | Compromiterea backendului sau epuizarea resurselor afectează datele conturilor și disponibilitatea pe VPS-ul comun | Medie | Ridicat |

Un compromis complet al backendului poate expune toate conturile și datele de livrare aflate atunci în baza aplicației, hashurile de parolă, activitatea și voucherele. Secretele MFA sunt criptate, dar compromiterea simultană a procesului și cheii permite decriptarea. Numărul actual al persoanelor afectabile și ALE/costul unui incident nu au fost măsurate; cele 3 conturi din verificările din noiembrie nu sunt un inventar curent. Estimarea FAIR necesită frecvențe și costuri reale.

### Detectare și răspuns

Serviciul `gtshop` este activ sub `gtshopapp`, cu `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome`, `PrivateTmp`, `RestrictSUIDSGID`, `LockPersonality` și capabilități eliminate. Directorul existent `/var/backups/gtshop` are permisiuni `0700 root:root`. Pagina publică a răspuns cu 200 și headere CSP cu nonce, HSTS, `nosniff`, DENY și Permissions-Policy. Aceste verificări nu confirmă automat existența unei copii externe sau funcționarea alertării.

MTTD actual: nemăsurat. Ținte: 5 minute pentru indisponibilitate, 15 minute pentru abuz de cont sau economie. Operatorul trebuie să conecteze alertele pentru 5xx repetate, creșterea 401/429, erori cu cod de corelare, ajustări administrative neplanificate și abateri între sold/registru/stoc. Responsabilul de intervenție și canalul de escaladare trebuie confirmate; jurnalul singur nu este alertă.

Runbookul rămâne în `deploy/README.md`: conservarea dovezilor cu acces restrâns, izolarea API-ului afectat, revocarea sesiunilor, rotația credențialelor compromise, verificarea registrului și restaurarea/verificarea înaintea redeschiderii. Exercițiul complet de compromitere rămâne neexecutat. Pentru un incident cu risc pentru drepturile persoanelor, notificarea autorității are termenul GDPR de cel mult 72 de ore de la luarea la cunoștință; comunicarea către persoane are condiții distincte. [Comisia Europeană](https://commission.europa.eu/law/law-topic/data-protection/information-business-and-organisations/obligations_en)

Șablon pentru operator: „La [moment] am identificat [incident] în intervalul [perioadă]. Sunt afectate [categorii de date și persoane], cu [consecințe probabile]. Am aplicat [măsuri]; recomandăm [acțiuni]. Contact: 984.alexmihai@proton.me. Următoarea actualizare: [moment].” Completarea și transmiterea se decid după stabilirea faptelor.

### Condiții rămase pentru publicare

- Confirmarea emailului și eligibilitate verificată pentru beneficii; limitele per IP nu elimină conturile multiple.
- Menținerea limitelor administrative publicate la 5 decembrie: 15 minute fără activitate și maximum 8 ore; politica conturilor obișnuite rămâne neschimbată.
- Menținerea actualizărilor platformei Spring 4.1 publicate la 5 decembrie; scanările curente nu mai necesită cele trei excepții.
- Backup extern cu retenție și restaurare periodică, alertare operațională și exercițiu de incident.
- Calibrarea limitelor de execuție SQL/blocare și teste de capacitate în afara producției; auditul nu a măsurat rezistența la DoS distribuit.
- Cloudflare, furnizorul VPS și GitHub rămân furnizorii în scop. Nu au fost adăugați furnizori; DPAs, reviziile lor și retenția datelor rămân de confirmat de operator.

Referințe de control: [OWASP ASVS](https://asvs.owasp.org/) și [validarea permisiunilor la fiecare cerere](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html). Constatările istorice și verificările pe funcții sunt păstrate mai jos.

## Domeniu și dovezi

Au fost inspectate codul, migrările, testele, istoricul Git, artefactul publicat, vhost-ul proiectului, configurația de încredere Cloudflare, izolarea systemd și metadatele PostgreSQL. Cererile către producție au verificat pagini și răspunsuri publice. Înscrierile, comenzile și celelalte operații de test au folosit baze izolate.

La începutul evaluării, artefactul live identificat în `/opt/gtshop` folosea Spring Boot 3.4.1, Spring Security 6.4.2 și Tomcat 10.1.34. `/magazin` răspundea cu 404, iar `/RewardHub/api/gamification/config` cu 500. Versiunea nouă a fost ulterior publicată cu Spring Boot 3.5.16, Tomcat 10.1.61 și remediile de biblioteci din repo.

Au fost găsite 3 conturi și 16 achiziții în baza live la verificarea inițială. S-a exportat schema, apoi s-au executat V2–V6 într-un PostgreSQL izolat cu un cont și o achiziție sintetice. Proprietarul aplicației avea drept de CREATE în schemă, însă 7 tabele aparțineau rolului `postgres`. Scriptul existent pentru transferul proprietății a fost inclus în exercițiul de migrare.

## Constatări și remedieri

| ID | Prioritate | Constatare | Stare |
| --- | --- | --- | --- |
| SEC-01 | P0 | Versiunea live era mult în urma controalelor de acces și migrărilor din repo | Release nou publicat și verificat pe domeniu |
| SEC-02 | P0 | Înregistrarea cu un email configurat putea acorda ADMIN fără dovada deținerii emailului | Promovarea automată eliminată din înregistrare, login și inițializare. Regresie verificată |
| SEC-03 | P1 | Originea HTTPS putea fi accesată direct prin IP, ocolind Cloudflare | Filtrul bazat pe peer-ul de origine aplicat live în vhost. Domeniul public răspunde, conexiunea directă este respinsă |
| SEC-04 | P1 | Rate limiterul putea depăși capacitatea, iar curățarea după fereastra altei rute putea elimina limite zilnice active | Capacitate strictă, ceas monotonic, ferestre păstrate per cheie și test de regresie |
| SEC-05 | P1 | Tomcat inclus de BOM avea remedieri publicate ulterior | Actualizat la 10.1.61, teste backend executate |
| SEC-06 | P1 | Inventarul Maven a semnalat versiuni afectate de Jackson, pgJDBC, Log4j API și Commons Lang | Versiunile corectate sunt fixate explicit în pom. Scanare OSV și teste repetate |
| SEC-07 | P1 | Tokenul Bearer era persistent în localStorage și accesibil scripturilor de aceeași origine | Cookie HttpOnly/Secure/Strict, CSRF, transport API separat și migrare coordonată publicate și verificate la 5 decembrie |
| SEC-08 | P1 | Conturile neconfirmate primesc AP care pot fi folosite pentru premii | Confirmarea emailului și eligibilitatea pentru beneficii sunt restante. Rate limitingul și limitele existente reduc numai o parte din abuz |
| SEC-09 | P2 | Redirecționările și linkurile interne puteau accepta ambiguități cu slash-uri și backslash-uri | Validare de origine și cale normalizată, teste pentru formele periculoase |
| SEC-10 | P2 | Răspunsurile întârziate ale unei sesiuni puteau actualiza indicatorii contului următor | Actualizări condiționate de tokenul cererii, resetarea stării la schimbarea contului. Verificări extinse la notificări și la emiterea tokenului după schimbarea parolei/logout-all |
| SEC-11 | P2 | Pagina de coș putea citi starea înainte de încheierea adăugării | Citirile așteaptă modificările aceleiași sesiuni. Regresie unitară și browser |
| SEC-12 | P2 | CSP live permitea scripturi inline fără nonce | CSP publicată cu nonce per răspuns și surse explicite pentru integrarea Cloudflare |
| SEC-13 | P2 | Verificarea legacy a voucherului trimite codul în query string | Interfața nouă folosește POST. GET este păstrat pentru compatibilitate, iar logarea parametrilor vechi trebuie urmărită |
| SEC-14 | P2 | Nu a fost confirmat un program complet de backup și alertare pentru acest proiect | Backup complet și restaurare izolată executate. Automatizarea, retenția și copia externă rămân de configurat |
| SEC-15 | P2 | JavaScript-ul vechi, imaginile și service workerul nu corespundeau noii interfețe | Resurse locale completate, iconuri PWA valide și fallback offline. API-urile și datele personale sunt excluse din cache-ul workerului |
| SEC-16 | P2 | CI verifica numai sintaxa fișierului JavaScript vechi | Verificări de module, rute, browser, dependențe și secrete pregătite în workflow |
| SEC-17 | P1 | Logout-ul din interfață elimina numai copia locală, iar tokenul copiat rămânea utilizabil | Sesiuni server-side legate de JWT, revocare individuală și logout server-side publicate. Verificate cu PostgreSQL izolat și în CI |
| SEC-18 | P2 | Înmulțirea procentelor cu totaluri mari putea depăși `int`, producând reduceri negative sau greșite | Calcule intermediare pe `long`, cu două teste la limitele permise pentru coș. Remediere verificată local și în CI |
| SEC-19 | P2 | Soluția Wordle era recalculată din secret și conținut, astfel încât o rotație putea schimba o rundă existentă sau grila ei | V10 salvează cuvântul zilei la prima încercare validă și leagă rundele noi de el. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-20 | P2 | Quiz-ul rezolvat era reconstruit din banca actuală; schimbarea variantelor sub același ID putea evalua altă opțiune decât cea afișată | V11 salvează rezultatul complet în tranzacția răspunsului. Formularul nou verifică amprenta variantelor vizibile. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-21 | P2 | Lista comenzilor încărca și returna inutil adrese, coduri de voucher și alte detalii private pentru toate comenzile paginii | API de rezumate dedicate și încărcare în lot; datele sensibile rămân în detaliul autorizat. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-22 | P2 | Un răspuns întârziat de anulare putea redesena datele unei comenzi după navigare sau schimbarea contului; dialogul vechi rămânea deschis | Sesiune și pagină verificate înainte și după confirmare/cerere, semnal de anulare și închiderea dialogurilor. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-23 | P2 | Formularele administrative vechi puteau suprascrie metadate editate concurent sau un stoc redus între timp prin cumpărare | Versiune obligatorie pentru metadate și valoare așteptată separată pentru înlocuirea stocului. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-24 | P2 | Conținutul administrativ putea rămâne în DOM în timpul încărcării paginii următoare după schimbarea contului | Eliminarea imediată a nodului paginii administrative, închiderea confirmărilor și verificarea sesiunii la fiecare acțiune. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-25 | P2 | O ciornă veche putea suprascrie condițiile unui cod promo; două creări simultane ale aceluiași cod puteau produce 500 | Versiune obligatorie fără contoarele de utilizare și serializarea codului normalizat. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-26 | P2 | Generatorul zilnic putea suprapune o ofertă manuală programată; notificările wishlist sub blocări de produse puteau inversa ordinea față de checkout | Protocol comun de blocare și verificare a intervalelor; fan-out numai după commit, actorul auditului blocat primul. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-27 | P1 | Autentificarea era limitată numai per IP; ghicirea distribuită pe multe adrese contra aceluiași cont nu avea plafon | Prag per cont și sursă (5 eșecuri/15 min) și prag global per cont (30/oră), identic pentru adresele fără cont, într-o tabelă separată de limitele API. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-28 | P2 | Rotirea adreselor IPv6 din același /64 ocolea limitele per IP și putea umple tabela limitatorului, care refuză apoi cheile noi | Cheile per sursă grupează IPv6 pe prefixul /64. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-29 | P2 | Parolele frecvente sau derivate din email/nume („Password123!”) erau acceptate | Listă locală de parole frecvente, secvențe evidente și verificarea emailului și numelui la înscriere și la schimbarea parolei. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-30 | P2 | Ruta GET pentru verificarea voucherului din SEC-13 rămăsese activă, iar codul ajungea în jurnalele de acces | Ruta GET eliminată; verificarea folosește numai POST. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-31 | P1 | Conturile de administrator erau protejate doar de parolă | TOTP RFC 6238 cu 10 coduri de recuperare, secret criptat AES-GCM legat de cont, fără refolosirea codurilor și cu 5 încercări per pas de verificare. API-ul de administrare cere o sesiune confirmată cu al doilea factor. Publicat la 4 decembrie 2026, cu verificări izolate și publice |
| SEC-32 | P3 | Ștergerea unui cont elimina voturile „util” ale acestuia, dar contoarele publice ale recenziilor rămâneau umflate | Contoarele recenziilor și răspunsurilor votate se scad în aceeași tranzacție cu ștergerea contului. Publicat la 4 decembrie 2026, după verificări izolate |
| SEC-33 | P3 | Topul public al breslelor includea id-ul și linkul de profil și pentru membrii cu profil privat | Profilurile private apar doar cu nume și avatar, fără id sau link, inclusiv în topul provocărilor săptămânale. Publicat la 4 decembrie 2026, după verificări izolate |

Riscurile de bibliotecă sunt analizate după configurația aplicației. De exemplu, remediile Tomcat pentru HTTP/2, AJP sau WebSocket au condiții proprii de exploatare. Inventarul de versiuni identifică pachetele care necesită actualizare, iar atingerea unui endpoint vulnerabil se evaluează separat. [Buletine Apache Tomcat](https://tomcat.apache.org/security-10.html)

Spring Boot 3.5.16 este ultima versiune OSS a generației sale. Două avertizări Spring MVC rămân urmărite explicit în `scripts/dependency-exceptions.json`, cu revizuire până la 11 decembrie 2026. Aplicația nu folosește SSE cu fragmente de view sau `XsltView`, condițiile descrise de acele buletine. Migrarea la Boot 4 rămâne în plan. [Spring Boot 3.5.16](https://spring.io/blog/2026/06/25/spring-boot-3-5-16-available-now/), [SSE](https://spring.io/security/cve-2026-47890/), [XsltView](https://spring.io/security/cve-2026-47884/)

## Date și limite de încredere

Un compromis al contului de administrator poate afecta catalogul, inventarul, soldurile și toate comenzile. Un compromis al backendului poate expune emailuri, hashuri de parolă, activitatea membrilor și datele de livrare stocate. Accesul complet la VPS ar extinde incidentul la serviciile și secretele accesibile atacatorului pe gazda comună.

Rolul PostgreSQL al aplicației nu este superuser și nu poate crea roluri sau baze. Serviciul live folosește un utilizator dedicat, `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome` și `PrivateTmp`. Portul backendului este legat de loopback.

API-ul nou are autorizare implicită, validează utilizatorul și versiunea tokenului la fiecare cerere și calculează prețurile pe server. Cererile de checkout folosesc idempotency key. Aceste controale sunt acoperite de testele de integrare, inclusiv acces între conturi, stoc, revocare și roluri. În producție, accesul anonim la API-ul de administrare răspunde cu 401.

Etapa de sesiuni adaugă verificarea identificatorului JWT în baza de date. Sunt stocate numai identificatorul aleatoriu și metadate minime despre dispozitiv, fără token Bearer, IP sau user-agent complet. Blocarea contului serializează emiterea sesiunilor și verificarea parolei față de schimbările concurente. Limita de 10 sesiuni a fost verificată prin autentificări simultane. Revocarea oprește cererile autentificate ulterior, fără a anula o operație deja autorizată și aflată în curs. Migrarea V7 cere reautentificarea tokenurilor emise înaintea acestei etape.

Preferințele de notificare sunt legate exclusiv de contul autentificat. Atât emisiile individuale, cât și inserările în masă pentru favorite și anunțuri țin cont de opțiunile salvate. Comenzile, soldurile, cadourile, recomandările și deciziile de moderare rămân active. Migrarea V8 este aditivă și păstrează alertele existente. Preferințele sunt incluse în exportul de date și se elimină prin cascadă la ștergerea contului.

Migrarea V9 adaugă un singur obiectiv de economisire per cont. API-ul folosește exclusiv identitatea autentificată și aceeași logică de preț ca checkout-ul, inclusiv limitele ofertelor per utilizator. Obiectivul nu acordă AP, nu rezervă stoc și nu declanșează achiziții. Verificările alertelor blochează contul pentru a preveni duplicatele; loturile sunt limitate și parcurg obiectivele după ultima verificare. Alegerea și ștergerea sunt limitate împreună la 30 de operații pe zi. Exportul și ștergerea contului includ noua stare.

Migrarea V10 este publicată în actualizarea V10–V15. Cuvântul, tema și explicația zilei sunt comune tuturor participanților și rămân stabile după prima încercare validă, inclusiv între instanțe cu chei diferite. Citirile și încercările invalide nu creează o rundă comună. Soluția nu este expusă participanților înaintea încheierii rundei proprii. Pentru victoriile vechi se poate folosi ultima încercare; pentru înfrângerile fără soluție salvată se păstrează scorul și se marchează grila ca indisponibilă.

Istoricul Wordle este privat implicit și folosește exclusiv contul autentificat. Listele sunt paginate, cu cel mult 30 de runde pe pagină. Rundele neîncheiate și cele viitoare sunt excluse, inclusiv din statisticile personale. Replay-ul este o citire, fără operații de creditare sau progres în misiuni. Lista nu include soluții sau încercări în clar; distribuirea include numai scorul și marcajele. Dialogurile Wordle se închid la schimbarea paginii ori contului, pentru a elimina rezultatele private ale sesiunii precedente.

Caietul de quiz din V11 este privat, cu paginare limitată la 20 de rezultate și filtre parametrizate în SQL. Soluțiile și variantele nu sunt incluse în liste; detaliul cere un răspuns propriu deja trimis. Statisticile și detaliile exclud datele viitoare. Salvarea folosește aceeași tranzacție și blocare a contului ca recompensa zilnică. Citirile și exercițiile de recapitulare nu acordă AP sau progres în misiuni. Datele intră în export și se elimină prin cascadă la ștergerea contului. Cererile și dialogurile paginii de activități sunt legate de sesiunea care le-a deschis, pentru a evita afișarea rezultatelor în contul schimbat între timp.

CSP permite scripturile proprii, nonce-uri generate per răspuns și beaconul Cloudflare deja folosit pe domeniu. Paginile HTML răspund cu un document proaspăt pentru a păstra potrivirea dintre nonce și scripturile inserate de Cloudflare. Reîncărcarea paginilor a fost verificată în browser. [Integrarea CSP cu JavaScript Detections](https://developers.cloudflare.com/cloudflare-challenges/challenge-types/javascript-detections/)

Istoricul comenzilor folosește identitatea autentificată atât pentru selecția comenzilor, cât și pentru încărcarea produselor lor. Căutarea și filtrele sunt parametrizate; direcția sortării provine exclusiv din două constante. Lista nu returnează vouchere, adresă, telefon, note, promo sau cheia de idempotency. Paginarea este limitată la 50 de rezumate și folosește offset pe `long`, iar citirile sunt limitate per cont. Cererile frontend vechi se anulează și verifică generația paginii și sesiunea înainte de afișarea răspunsului.

Repetarea comenzilor folosește numai comenzi ale contului autentificat și cantități citite de pe server. Câmpuri trimise de client pentru preț, cantitate sau proprietar nu pot suprascrie selecția. Planul include coșul existent și calculul curent al prețurilor; confirmarea îl recalculează sub blocarea contului și a resurselor. Nu există adăugare parțială. Cantitățile istorice prea mari și depășirea numărului de linii sunt respinse înainte de calculele pe `int`. Previzualizarea nu include date de livrare sau vouchere. Operația modifică doar coșul, fără recompense, debitări, rezervări sau comenzi noi.

## Model de amenințări

| Amenințare STRIDE | Scenariu prioritar | Probabilitate estimată | Impact |
| --- | --- | --- | --- |
| Spoofing și elevation of privilege | Cont administrativ obținut fără confirmarea identității sau sesiune furată prin script | Ridicată înainte de remedierea promovării | Ridicat |
| Tampering și repudiation | Modificări de sold, comenzi sau stoc, inclusiv cereri concurente | Medie | Ridicat |
| Information disclosure și DoS | Date private expuse printr-un control de acces lipsă sau epuizarea resurselor API | Medie | Ridicat |

Acestea sunt estimări calitative pentru prioritizare. Pierderea anuală estimată și costul unui incident nu pot fi calculate credibil fără valoarea premiilor, costul operațional și frecvențe măsurate.

## Detectare și răspuns

Timpul actual până la detectare nu a fost măsurat. Pentru acest proiect nu a fost identificată o regulă completă cu alertă și responsabil confirmat. Operatorul de contact este cunoscut, iar rotația de intervenție rămâne de stabilit.

Regulile propuse urmăresc un obiectiv de alertare de 5 minute pentru indisponibilitate și 15 minute pentru abuz de cont sau economie. Pragurile se calibrează după trafic.

- Răspunsuri 5xx repetate sau health indisponibil în trei verificări consecutive.
- Creșterea respingerilor de autentificare și a răspunsurilor 429.
- Ajustări administrative de AP și schimbări ale rolurilor în afara unei intervenții cunoscute.
- Solduri sau stocuri incompatibile cu registrul și comenzile confirmate.
- Eșecul copiei de siguranță sau al verificării restaurării.

Procedura de intervenție este în `deploy/README.md`. Exercițiile executate au verificat migrarea schemei reale cu date sintetice, funcționarea noii aplicații și restaurarea unui dump complet de producție. Exercițiul complet de răspuns la compromitere rămâne de executat.

## Confidențialitate și furnizori

Datele implicate includ informații de cont, activitate, conținut comunitar și adrese de livrare. Operatorul și contactul au fost adăugate în interfață după confirmarea proprietarului. Retenția jurnalelor, backupurilor și comenzilor, temeiurile de prelucrare și relațiile cu furnizorii necesită completare.

Pentru incidentele care îndeplinesc condițiile articolului 33 GDPR, notificarea autorității se face fără întârzieri nejustificate și, când este fezabil, în cel mult 72 de ore de la luarea la cunoștință. Comunicarea către persoanele afectate are condițiile distincte din articolul 34. [Regulamentul UE 2016/679](https://eur-lex.europa.eu/eli/reg/2016/679/oj/eng)

Furnizorii observați sunt Cloudflare, găzduirea VPS și GitHub pentru surse/CI. Nu au fost adăugați furnizori de email, plăți sau curierat. Contractele de prelucrare și evaluările furnizorilor nu au fost puse la dispoziție pentru verificare.

## Rezultate și limite

Înregistrările următoare păstrează starea și verificările de la etapele inițiale. Funcțiile descrise atunci ca locale sunt publicate în release-ul din 4 decembrie 2026.

- Suita backend completă a trecut 169 de teste pe Java 21 și 25 în GitHub Actions, inclusiv sesiunile, obiectivul de economisire și limitele numerice ale prețurilor. Suita locală pe Java 25 a trecut aceleași teste.
- Testele frontend acoperă escapare, linkuri, CSV și concurența dintre adăugare și citirea coșului.
- Browserul verifică fluxuri reale prin nginx și PostgreSQL izolat, inclusiv CSP, rutare, acces, administrare și offline.
- Gitleaks a scanat istoricul Git disponibil. Cele 14 potriviri inițiale erau parole sintetice din teste. Excepția este restrânsă la acele valori și căi de test.
- Inventarul runtime a fost verificat prin OSV. Excepțiile documentate se referă numai la condițiile Spring MVC descrise mai sus.
- Backupul complet realizat înaintea publicării a fost restaurat într-un container eliminat la final. Cele 3 conturi, 16 achiziții și 12 premii au fost verificate. Fișierul este accesibil numai root în `/var/backups/gtshop/gtshop-predeploy.dump`. Copia se află pe același VPS.
- CI a trecut pe GitHub pentru Java 21 și 25, inclusiv testele de browser și scanările. După publicare, domeniul a fost verificat în Chromium. O permisiune prea restrictivă a directorului frontend și integrarea nonce-urilor Cloudflare au fost corectate în timpul verificării publicării.
- Actualizarea V7–V8 a păstrat integral datele existente în 22 de tabele. Dumpul curent a fost restaurat și comparat înainte de migrare. Au rămas 3 conturi, 16 achiziții, 16 comenzi și 12 premii. Directorul de backup existent a fost reutilizat fără subdirectoare noi.
- Parserul inventarului Maven elimină secvențele ANSI înainte de scanare și are două teste de regresie. OSV verifică 95 de biblioteci runtime. Două avertizări condiționale rămân documentate, fără constatări noi nerevizuite.
- Extinderea testului de browser a produs răspunsuri 429 pe runnerul rapid. Testul navighează prin interfață și își limitează cererile automate la un ritm sub plafonul nginx. Limitele aplicației au rămas active. Verificarea ulterioară a trecut integral în CI.
- Etapa Wordle nepublicată a trecut local 181 de teste backend și 7 teste JavaScript. Browserul verifică o rundă încheiată, filtrarea, replay-ul, copierea fără soluție, lipsa derulării orizontale la 320 px și schimbarea efectivă a contului din alt tab, care închide dialogul privat. Nu a fost făcut push pentru aceste modificări.
- Etapa caietului de quiz a trecut local 189 de teste backend și 7 teste JavaScript. Cele opt teste noi verifică izolarea conturilor, schimbarea conținutului, paginarea și filtrele, trimiterea concurentă, exportul și ștergerea. Browserul verifică rezultatul păstrat după reîncărcare, recapitularea fără cereri de recompensă și schimbarea contului atât în timpul trimiterii, cât și cu dialogul deschis. Interfața a fost verificată la 320, 390, 768 și 1440 px. Ultima rulare GitHub existentă pentru `d66c3c8` este verde; etapa nouă nu a fost trimisă pe remote.
- O problemă de interfață separată elimina valorile booleene interpolate în atributele ARIA. Conversia explicită păstrează acum stările selectate și de validare în opt module existente. Verificarea de browser a trecut din nou, inclusiv filtrarea catalogului după reîncărcare, diferența vizuală a categoriei alese, selecția de comparație, filtrele istoricului și taburile clasamentului și comunității. Cele 7 teste JavaScript și verificarea celor 45 de module au trecut. Backendul nu a fost modificat în această etapă.

- Etapa istoricului comenzilor a trecut 197 de teste backend și 7 teste JavaScript local. Cele opt teste noi verifică autorizarea, minimizarea datelor, filtrele combinate, caracterele speciale din căutări, zilele de 23/25 de ore, sortarea stabilă, limitele paginării și cota per cont. Browserul a trecut prin filtre păstrate după reîncărcare, navigare spre produs și înapoi, căutări suprapuse și schimbarea contului cu un răspuns vechi în curs, la lățimi de la 320 la 1440 px. CI-ul existent pentru `644c4d9` este verde; modificările etapei rămân locale.

- Corecția paginii de detalii a trecut verificarea completă de browser cu o comandă fizică și o adresă sintetice în PostgreSQL izolat. Schimbarea contului cu dialogul deschis nu trimite cererea. Pentru anularea confirmată, serverul a procesat o singură cerere, răspunsul întârziat nu a reapărut în contul următor, iar revenirea proprietarului a confirmat statusul și rambursarea exactă. Cele 7 teste JavaScript și verificarea modulelor au trecut din nou. Această etapă nu schimbă backendul sau migrările.

- Etapa repetării comenzilor a trecut 207 teste backend și 8 teste JavaScript local. Cele 10 teste noi de integrare verifică autorizarea, prețurile și reducerile actuale, păstrarea coșului, produsele neeligibile, versiunile depășite, datele suplimentare ale clientului, confirmările simultane și limitele numerice. Browserul verifică schimbarea contului, modificarea coșului și a stocului în timpul previzualizării, blocarea confirmării, adăugarea validă și absența debitării ori a comenzilor noi. Dialogul a fost verificat la 320, 390, 768 și 1440 px. CI-ul existent pentru `0c2420e` este verde; etapa nouă rămâne locală.

- Contractul de editare a produselor a trecut 17 teste de administrare local, dintre care opt noi. Sunt verificate rolurile, versiunile absente sau vechi, o cumpărare reală urmată de editarea descrierii, stocul absolut condiționat, editările concurente, crearea simultană a produselor cu același nume și regulile speciale ale insignei. Nu au fost folosite datele de producție.

- Editorul de catalog a trecut suita completă de 215 teste backend și verificările JavaScript locale. Browserul verifică formularul cu previzualizare la 320, 390, 768 și 1440 px, crearea inactivă, activarea, modificarea imaginii și regulilor, o cumpărare în timpul editării, conflictul care păstrează ciorna, ajustarea stocului fără pierderea textului nesalvat și dezactivarea. Schimbarea către un cont obișnuit închide confirmarea fără modificarea stocului și elimină imediat datele administrative. Etapa nu a fost publicată.

Etapa contractului promoțiilor a trecut local 223 de teste backend. Cele opt teste noi verifică autorizarea, versiunile, utilizarea reală fără resetarea contorului, expirarea explicită, concurența între editări/creări/oferte, programările incompatibile cu generatorul și notificările numai după commit. PostgreSQL a fost izolat și toate datele au fost sintetice.

Interfața promoțiilor a trecut verificarea completă de browser prin nginx și PostgreSQL izolat. Sunt acoperite ofertele imediate și programate, încheierea/anularea, codurile create inactive și activate explicit, cumpărarea reală cu plafon, editarea fără pierderea utilizării, conflictul cu păstrarea ciornei, eliminarea plafonului/expirării, trecerea la reducere fixă și dezactivarea. Filtrele se păstrează după reîncărcare. Schimbarea contului închide confirmarea fără cerere și elimină ciorna promo. Formularele au trecut la 320, 390, 768 și 1440 px, iar browserul administrativ a folosit America/New_York pentru a verifica programările în Europe/Bucharest. Cele 10 teste JavaScript și verificarea celor 49 de module au trecut. Gitleaks nu a găsit secrete în frontendul complet. Nu au fost adăugate migrări sau dependențe și etapa rămâne locală.

Testele de încărcare și extinderea auditului la celelalte aplicații de pe VPS rămân de planificat. Prioritățile restante sunt protecția identității, backupurile periodice și alertarea.

Sezoanele de clasament (V13) și întrebările pe produse (V14) au fost proiectate cu controale proprii. Un sezon se revendică prin `INSERT … ON CONFLICT` în aceeași tranzacție cu creditările. Testul cu patru închideri simultane plătește fiecare premiu o singură dată, iar premiile nu adaugă XP. Întrebările și răspunsurile sunt curățate, limitate ca lungime și afișate prin șabloane escapate. Au plafoane zilnice (5 întrebări, 20 de răspunsuri) și rate limit. Marcajul oficial cere sesiune de administrare confirmată cu 2FA și rolul ADMIN curent din bază. Raportările ajung în coada de moderare, iar ascunderile și aprobările se notează în jurnalul administrativ. Conturile suspendate dispar din discuții, iar exportul GDPR include noile date. Nu se acordă AP pentru întrebări, deci nu există stimulent pentru mesaje de umplutură.

Provocările de breaslă (V15) atribuie fiecare mișcare de puncte breslei din momentul tranzacției, în coloana nouă `point_transactions.guild_id`. Schimbarea breslei nu mută contribuțiile deja făcute și nu permite strângerea aceleiași activități în două bresle. Ținta se fixează la crearea săptămânii, după membrii activi din cele 28 de zile anterioare, deci nu poate fi coborâtă în timpul săptămânii. Închiderea revendică rândurile cu `UPDATE … WHERE closed_at IS NULL RETURNING` în aceeași tranzacție cu creditările. Cheia primară `(week_start, user_id)` limitează premiul la unul pe membru și săptămână, chiar dacă membrul a contribuit în mai multe bresle. Conturile suspendate și cele de administrator nu contribuie și nu primesc premii, iar testul cu închideri simultane plătește o singură dată. Premiul nu adaugă XP, deci nu alimentează provocarea următoare. Endpointul public citește doar agregate. Exportul GDPR include premiile și breasla fiecărei tranzacții.
