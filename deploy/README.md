# Publicarea și operarea RewardHub

Versiunea activă este `a6c6a06`, cu aceleași artefacte de aplicație ca `d6fb58e` (confirmarea emailului, recuperare prin Resend și interfață rafinată), cu schema V16. Alinierea metadatelor la `a6c6a06` a urmat [CI #40 verde](https://github.com/Alexandru2984/gtvault/actions/runs/47562710100). Setul de revenire păstrează `fa5425d`; JAR-ul precedent funcționează pe schema aditivă V16, dar nu impune noua confirmare. Folosește JAR-ul și frontendul din `/opt/gtshop/releases/rewardhub-20261111T023316Z-930f404/`. Sursele generează `target/gt-shop-3.0.0.jar` și `target/frontend/`. Directorul existent `/var/backups/gtshop` conține fișierele de revenire ale aplicației.

## Local release with V19 and V20 (30 December 2026)

The prepared sources include weekly sprints, architecture labs, technical duels (V19) and targeted announcements and activity eligibility (V20). Both migrations add tables, columns or indexes to the prior schema. Follow the established owner-controlled release and verified-backup procedure before activation. The operations health service also checks AP balance endpoints and supports optional incident and recovery email through the existing Resend credentials. See the [operations installation and alert configuration](ops/README.md).

## Automatizarea backupului — etapă locală din 6 decembrie 2026

[Scriptul, unitățile, verificările CI și runbookul](ops/README.md) pregătesc backup zilnic criptat, restaurare izolată înainte de publicarea fiecărei copii, șapte arhive păstrate în directorul existent și health local la două minute. Etapa nu este activată în producție. Instalatorul cere checkout curat și toate joburile CI verzi pentru SHA-ul exact; push-ul aparține proprietarului, conform regulii curente din `AGENTS.md`.

Copia externă, păstrarea cheii separat de VPS și trimiterea alertelor către operator rămân neconfirmate. Existența unor scripturi generale pe VPS nu demonstrează programarea sau succesul lor recent. Nu echivala această etapă locală cu o recuperare verificată după pierderea întregului VPS.


## Publicarea din 4 decembrie 2026

Versiunea publicată atunci a fost `f18d611`, cu V1–V15 aplicate. A înlocuit `c866738` în același director de release, după CI verde pe Java 21 și 25. Frontendul a fost reconstruit cu catalogul public real. Repetiția migrării și revenirea la V9 au folosit schema live și date sintetice. Backupul complet a fost restaurat fără rețea și comparat înainte de migrarea live; după pornire, coloanele vechi din toate cele 25 de tabele au rămas identice. Au fost păstrate 3 conturi, 16 comenzi, 16 achiziții și 12 premii.

Directorul existent de backup păstrează un singur set pentru revenirea acestei actualizări: `gtshop-predeploy.dump`, `backend.previous.jar`, `frontend.previous.tar.gz`, `REVISION.previous` și `config.previous.tar.gz`. Arhiva de configurație include fișierul privat, unitatea/drop-in-ul systemd și fișierele nginx ale proiectului. `deployment.json` și `verification.json` consemnează revizia, amprentele și verificările. Fișierele sunt restrânse la root. `MFA_SECRET` separat a fost generat în configurația privată înainte de prima activare 2FA.

Verificările publice Chromium au trecut fără scrieri API, iar health și SHA-256 sunt valide. Înainte de mentenanță, verifică mai întâi că sonda publică primește 200; Cloudflare poate respinge user-agentul implicit Python. Sonda folosită la această publicare a declarat `Mozilla/5.0 (compatible; RewardHubDeployment/1.0)`. După reload, confirmă trei răspunsuri 503 consecutive pe catalog înainte de oprirea aplicației. Nu dezactiva protecțiile Cloudflare pentru a valida publicarea.

## Publicarea HttpOnly din 5 decembrie 2026

Versiunea publicată atunci a fost `9986ddc`, în același director de release, cu schema V15. Nu s-au executat migrări și nu s-au rotit cheile JWT/MFA. Cele 37 de tabele au fost comparate integral după restaurarea izolată a dumpului și din nou după pornirea aplicației, înainte de reluarea scrierilor. Au rămas 3 conturi, 16 comenzi, 16 achiziții și 12 premii. La această etapă, setul de revenire păstra `f18d611`; actualizarea platformei l-a înlocuit cu `9986ddc`.

Verificările locale includ 271 de teste backend pe Java 25, cele 8 teste ale transportului după ajustarea filtrului, 12 teste frontend, 2 de tooling, lint, build, fluxurile Chromium complete, audit npm/OSV și Gitleaks. Remote-ul nu a fost modificat și CI nu a fost declanșat pentru aceste commituri. Verificarea publică a trecut 40 de combinații de pagină/lățime, cu zero scrieri API; cookie-ul CSRF și codurile 200/401/426 au fost confirmate.

Reload-ul de redeschidere a lăsat prima sondă pe un worker care încă răspundea 503. Configurația normală era deja instalată; trei răspunsuri 200 consecutive și verificările de browser au confirmat redeschiderea. La actualizările viitoare confirmă și redeschiderea prin sonde repetate de citire, cu timp limitat. Nu reveni la un dump vechi după reluarea traficului pentru un răspuns tranzitoriu al sondei.

## Actualizarea platformei Spring

Spring Boot 4.1.3 este publicat ca `b3f6281`, după verificarea codului din `f20512a`. Sunt folosite Framework 7.0.11, Security 7.1.3, Tomcat 11.0.27, Hibernate 7.4.15, Flyway 12.4, Jackson 3.1.8 și springdoc 3.2.1. `spring.jackson.use-jackson2-defaults=true` păstrează opțiunile de serializare ale API-ului. JJWT păstrează Jackson 2 din BOM; nu se adaugă modulul Boot de compatibilitate Jackson 2. Commons Lang 3.21.0 rămâne fixat explicit peste versiunea din BOM.

Nu există migrări noi. Verificarea izolată a pornit aplicația precedentă pe DDL-ul live și istoric Flyway, a creat doar date sintetice, a trecut la noua platformă și a revenit. A verificat cele 37 de tabele, JWT-ul existent, comanda, secretul MFA criptat/autentificarea TOTP și acceptarea noului JWT după revenire. În producție se compară și istoricul Flyway, pe lângă tabelele aplicației. Nu se rulează `repair`, `clean` sau modificări automate Hibernate.

Păstrează configurația privată și cheile JWT/MFA. Confirmă mentenanța prin trei răspunsuri 503 consecutive, verifică dumpul prin restaurare fără rețea, apoi înlocuiește artefactele. După health și comparația integrală, redeschide API-ul și așteaptă trei răspunsuri 200 consecutive. Un worker nginx vechi poate răspunde tranzitoriu cu 503 după reload. Verificările publice rămân exclusiv citiri anonime, inclusiv randarea completă a rutei JS înainte de capturi.

Au trecut local 271+2 teste pe Java 25, 273 pe Java 21, 12 frontend, 2 de tooling, lint și fluxurile complete Chromium. Inventarul OSV are 115 artefacte, fără rezultate raportate și fără excepții; auditul npm și Gitleaks au trecut. Nu s-au actualizat ramuri remote și CI nu a fost declanșat.

Publicarea a verificat restaurarea fără rețea și păstrarea integrală a celor 37 de tabele ale aplicației plus istoricul Flyway, atât în dumpul restaurat, cât și după pornirea noii aplicații. Schema și toate rândurile au rămas identice. Configurația privată nu a fost modificată. `deployment.json` include comparațiile, reviziile, inventarul și dovada repetiției de upgrade/revenire. Setul curent permite revenirea la `9986ddc` și folosește același director de backup, fără serii noi de directoare.

Chromium public a trecut 40 de combinații de pagină/lățime, cu randare JS completă și imagini decodate pentru capturi, plus light/dark. Cele 11 sonde GET pentru API-urile publice și controlul accesului au trecut; nu s-au testat scrieri în producție. Cookie-urile, modulele publice și hashurile artefactelor au fost verificate. Portul 8087 rămâne pe loopback, iar accesul direct la originea publică se închide fără răspuns HTTP.

## Limitele sesiunilor administrative

Versiunea `3d05e2d`, publicată la 5 decembrie, limitează ADMIN la 8 ore și 15 minute fără activitate, pentru cookie și Bearer. Nu adaugă migrări: folosește `created_at`, `last_seen_at` și `expires_at`; schema rămâne V15. Sesiunile vechi sunt supuse acelorași verificări la următoarea cerere. Pot necesita reconectare imediat dacă au depășit limita. Pentru conturile obișnuite durata nu este modificată.

Bootstrapul, CSRF și pollingul notificărilor nu prelungesc inactivitatea. Activitatea se înregistrează cel mult o dată pe minut pentru ADMIN. Browserul transmite pulsuri `POST /api/auth/activity` numai după interacțiuni, cu CSRF, identificatorul așteptat și limitare de rată. Backendul revalidează după blocarea registrului; un puls întârziat nu poate reactiva o sesiune expirată. Logout-all și schimbarea parolei nu resetează plafonul de opt ore al autentificării administrative.

`X-Session-Expires-At` este termenul efectiv și este expus și clienților Bearer din originile CORS deja permise. Răspunsul Bearer de login păstrează expirarea absolută în JSON; clienții trebuie să respecte și inactivitatea și răspunsul 401. Metadatele browserului/bootstrapului folosesc termenul efectiv; cookie-ul HttpOnly păstrează expirarea absolută. Clientul elimină starea și DOM-ul privat la expirare, iar activitatea din alt tab este verificată fără resetarea paginii. Reîncarcă taburile vechi pentru noua logică a interfeței.

Verificările locale au trecut 283 de teste backend pe Java 25, 16 frontend, 2 de tooling, lint și fluxurile complete Chromium. Testele simulează expirarea exclusiv pe conturi sintetice și verifică profilul, secțiunile private Wordle, cookie-urile și rotațiile. Producția se verifică prin citiri anonime, comparații și restaurarea izolată a backupului; nu prin modificarea sesiunilor reale ca fixture-uri. Remote-ul nu este actualizat și nu se declanșează CI.

Publicarea limitelor a păstrat toate cele 37 de tabele și istoricul Flyway, verificate în restaurarea fără rețea și după pornire, înainte de redeschidere. Au rămas 3 conturi, 16 comenzi, 16 achiziții și 12 premii. Configurația privată este identică arhivei de revenire. Nu există migrări sau modificări de secrete. Setul curent de revenire din același director păstrează `b3f6281`.

Verificarea publică a trecut 40 de combinații randate complet, 11 sonde GET, cookie-urile și hashurile modulelor. Testele de expirare, activitate și rotație au folosit numai baze și conturi sintetice. Un tab administrativ vechi trebuie reîncărcat pentru noul cronometru; serverul refuză imediat sesiunile care au depășit limita. Nu se restaurează automat un dump după reluarea scrierilor.

## Verificarea publică repetabilă

După redeschiderea API-ului rulează `npm run check:public` din repo. Comanda verifică domeniul public prin citiri anonime, pentru 40 de combinații de pagină/lățime și 11 sonde API. Nu este adăugată workflow-ului CI, astfel încât rulările obișnuite de CI nu trimit trafic către producție. Orice tentativă de modificare a API-ului este blocată și provoacă eșecul verificării.

Randarea se verifică printr-un predicat sincron. Importul routerului este așteptat separat; un predicat `async` în `waitForFunction` nu constituie o dovadă că pagina s-a randat. Capturile verifică și imaginile decodate, iar verificările includ titlurile, lipsa scheletelor și overflow-ului, politica CSRF, răspunsurile 401/426 și hashurile modulelor servite. Dovezile sunt salvate în `output/playwright/public/`, exclus din Git. Verificarea corectată din 5 decembrie a trecut integral, fără operații de modificare a API-ului.

## Verificare izolată

Sunt necesare Java 21 sau 25, Maven, Docker, Node 24, nginx, Python 3, curl și OpenSSL.

```bash
mvn -B verify
npm ci --ignore-scripts
npm run check:frontend
npm run test:frontend
npm run test:tooling
npx playwright install chromium
bash frontend/scripts/browser-check.sh
```

Ultima comandă pornește PostgreSQL, backendul și nginx pe porturi de loopback, creează numai conturi sintetice și verifică interfața generată. Procesele și containerul proprii sunt eliminate la final. Logurile și capturile rămân în `test-results/browser/`.

Buildul HTML pentru catalog se poate executa și cu un API pornit separat.

```bash
REWARDHUB_CATALOG_URL=http://127.0.0.1:8087/RewardHub/api/rewards npm run build:frontend
```

Datele produselor sunt un snapshot de build. După modificarea catalogului, reconstruiește paginile și sitemapul. Interfața interactivă continuă să citească stocul și prețurile curente din API.

După verificare, `bash deploy/package-release.sh` creează un pachet în `target/`, cu JAR, frontend, configurația nginx, procedura de operare, revizia Git și hashurile fișierelor.

## Configurația observată pe VPS

| Componentă | Locație |
| --- | --- |
| Serviciu | `gtshop.service`, utilizator `gtshopapp` |
| Configurație privată | `/etc/gtshop/app.env`, acces root și grupul serviciului |
| JAR publicat anterior | `/opt/gtshop/gt-shop-2.0.0.jar` |
| Release activ | `/opt/gtshop/releases/rewardhub-20261111T023316Z-930f404/` |
| Frontend publicat anterior | `/var/www/gtshop` |
| Vhost | `/etc/nginx/sites-available/gtshop` |
| API | `127.0.0.1:8087`, context `/RewardHub` |
| Bază | PostgreSQL 18, baza `gtshop`, rolul `gtshop_user` |

Secretul JWT, parola bazei și restul setărilor private se citesc din configurația serviciului. Configurația verificată avea un JWT_SECRET peste minimul cerut. Aceste valori rămân în afara release-ului și a logurilor de test.

## Prima migrare de la versiunea live

1. Pregătește release-ul într-un director nou și salvează hashurile artefactelor. Copiază JAR-ul ca fișier nou înainte de pornirea sa.
2. Verifică erorile și operațiile în curs. Activează o fereastră de mentenanță pentru API-ul acestui vhost și oprește serviciul, astfel încât backupul și migrarea să aibă un punct consistent.
3. Salvează unitatea systemd, vhost-ul, configurația privată și un dump complet al bazei în directorul existent `/var/backups/gtshop`, folosind fișierele de revenire ale aplicației. Protejează backupul și verifică restaurarea într-o bază izolată înainte de schimbarea bazei live.
4. Verifică proprietarii tabelelor, emailurile duplicate după normalizare, soldurile negative, prețurile și voucher-ele duplicate. La audit, verificările de date executate au trecut. Repetă-le pe starea curentă.
5. Execută `deploy/db/00-transfer-ownership.sql` cu rolul administrativ PostgreSQL, numai pentru tabelele acestei aplicații. La această instalare, schema live exista fără istoric Flyway. Baseline V1 și migrările V2–V6 au fost verificate cu schema exportată și date sintetice.
6. Configurează `ExecStart` către JAR-ul nou din directorul release-ului și păstrează utilizatorul dedicat și izolarea systemd. Pornește aplicația și urmărește Flyway, validarea Hibernate și health pe loopback.
7. Include `rewardhub-http.conf` o singură dată în contextul `http` al nginx. În vhost-ul HTTPS al proiectului, folosește `rewardhub-site.conf` și un `root` către `target/frontend` din release. Păstrează setările TLS și ACME ale domeniului. Înlocuiește vechile locații ale proiectului când integrezi noul fișier.
8. Verifică `nginx -t`, apoi publică vhost-ul și resursele împreună. Confirmă catalogul, înscrierea/autentificarea cu un cont controlat, accesul privat, comenzile existente și răspunsurile pentru căi lipsă.
9. Confirmă accesul prin Cloudflare, respingerea originii directe și starea API-ului. Încheie mentenanța după verificări.

În serviciul actual există un `ReadOnlyPaths=/opt/gtshop`. Dacă release-ul este instalat în alt director, ajustează și calea disponibilă serviciului. Directorul `frontend/` din surse poate servi pentru dezvoltare, iar publicarea folosește directorul generat pentru metadatele HTML.

Fișierul `rewardhub-site.conf` depinde de variabila `$from_cloudflare_origin`, definită de configurația de încredere Cloudflare deja prezentă pe VPS. Aceasta verifică peer-ul conexiunii înainte de rescrierea IP-ului real. Testul izolat definește propria regulă numai pentru loopback. Buildul setează accesul de citire și traversare pentru procesul nginx, inclusiv când este executat cu umask restrictiv.

## Actualizări în directorul existent

La cererea operatorului, actualizările ulterioare reutilizează directorul release-ului și `/var/backups/gtshop`. Păstrează un singur set de fișiere de revenire pentru actualizarea curentă, fără directoare suplimentare de backup. Cu serviciul oprit, înlocuiește JAR-ul prin rename al unui fișier nou, păstrând copia versiunii precedente în directorul de backup. Păstrează frontendul precedent într-o singură arhivă protejată și publică buildul complet verificat, cu directoare 0755 și fișiere 0644.

Pentru V7–V8, registrul de sesiuni și preferințele sunt tabele noi. Înainte de publicare verifică restaurarea dumpului curent și păstrarea conturilor, soldurilor, comenzilor și catalogului. Închide scrierile API pe durata înlocuirii și migrării. Verifică health, inventarul Flyway, hashurile și accesul public înainte de a considera actualizarea încheiată.

## Revenire în caz de eșec

Pentru un eșec înainte de redeschiderea API-ului, păstrează mentenanța și oprește aplicația nouă. Fără migrări și cu amprentele datelor identice, revino numai la aplicația și configurația precedente. Dacă schema ori datele diferă, investighează înainte de restaurare și confirmă compatibilitatea versiunii vechi. Verifică aplicația precedentă înainte de redeschidere.

După reluarea scrierilor, restaurarea unui dump vechi poate pierde comenzi sau activitate nouă. În acest caz, conservă starea curentă și alege remedierea înainte sau reconcilierea explicită a datelor. Revenirea numai la JAR-ul anterior nu inversează migrările Flyway.

## Limite PostgreSQL pentru conexiunile aplicației

Publicat ca `fa5425d`, numai backendul, fără migrări sau schimbări de configurație privată/frontend. Au trecut 288 de teste backend și verificarea Chromium completă în baza sintetică. Backupul restaurat fără rețea și baza live au avut aceleași amprente pentru toate cele 38 de tabele înainte de redeschidere. Verificarea publică a trecut 40 de layouturi și 11 sonde API GET, fără scrieri. Setul existent permite revenirea la `3d05e2d`.

Fiecare conexiune Hikari nouă execută `connection-init-sql`: `lock_timeout=5s`, `statement_timeout=10s`, `idle_in_transaction_session_timeout=15s`. Poolul păstrează limita existentă de 10 conexiuni și așteptarea de maximum 5 secunde pentru una liberă. Valorile nu sunt aplicate global și nu schimbă rolurile, baza sau celelalte aplicații de pe VPS. Așteptarea fără tranzacție nu închide conexiunile inactive din pool.

Limita de 10 secunde se aplică fiecărui statement, iar cea de 5 secunde fiecărei obțineri de lock. Nu reprezintă un termen total al cererii HTTP. O tranzacție deschisă și inactivă 15 secunde pierde conexiunea, iar PostgreSQL anulează modificările neconfirmate. Conexiunile recreate primesc aceleași limite. Conexiunea Flyway folosește același pool: o migrare viitoare mai lungă necesită o repetiție și o fereastră de mentenanță, cu limitele evaluate explicit.

Un timeout de statement sau o conexiune indisponibilă produce 503 `SERVICE_BUSY`, cu un cod de corelare fără SQL sau valori personale. Conflictele de lock din operații rămân 409 `BUSY`; un blocaj la verificarea sesiunii produce 503 și nu permite continuarea ca utilizator autentificat parțial. Clientul nu repetă automat scrierile. Verifică rezultatul unei operații înaintea repetării manuale: pierderea conexiunii în apropierea commitului poate lăsa rezultatul necunoscut clientului.

La un val de 503/409, verifică health și frecvența evenimentului `Database operation unavailable`, apoi numărul tranzacțiilor active și vârsta lor din `pg_stat_activity`, fără textul interogărilor sau parametri. Corelează identificatorii erorilor cu locul din cod și verifică soldurile/registrul/comenzile. Nu mări automat limitele și nu relansa comenzi. Dacă regresia a început la publicare, folosește mentenanța și procedura de revenire de mai sus. Alertarea automată și măsurarea timpului de detectare rămân restante.

Repetiția izolată acoperă o debitare și o înregistrare în registru deja trimise bazei, urmate de anularea statementului ori a lockului: ambele dispar prin rollback. Un lock pe sesiune refuză cererea înainte de debitare. O conexiune inactivă în tranzacție este terminată fără păstrarea schimbării neconfirmate; cererile următoare funcționează. Testele folosesc exclusiv PostgreSQL separat și conturi sintetice.

## Administratori

Înregistrarea creează un cont USER. După verificarea identității persoanei și a contului exact, operatorul poate acorda rolul printr-o sesiune administrativă PostgreSQL. În aceeași intervenție se incrementează `token_version` și se consemnează motivul și identificatorul contului. Revocarea folosește aceeași procedură. Emailul declarat la înscriere nu acordă privilegii.

## Verificare în doi pași — V12

V12 adaugă `user_mfa`, `user_mfa_recovery_codes` și coloana `user_sessions.mfa_at`. Migrarea este aditivă și nu modifică datele existente.

Administrarea cere o sesiune confirmată cu codul TOTP sau cu un cod de recuperare. După publicare, un administrator autentificat doar cu parola vede în `/admin` pașii de activare. Activarea din setări confirmă sesiunea curentă și închide celelalte sesiuni ale contului. Pentru o urgență se poate porni temporar cu `ADMIN_MFA_REQUIRED=false`, apoi se revine la valoarea implicită.

Secretele TOTP sunt criptate AES-GCM cu o cheie derivată din `MFA_SECRET` sau, dacă lipsește, din `JWT_SECRET`. Rotirea cheii folosite face secretele existente indisponibile. În acest caz membrii intră cu un cod de recuperare și reconfigurează aplicația. Recomandare: setează un `MFA_SECRET` separat de cel puțin 32 de caractere înainte de prima activare și nu îl mai schimba.

Dacă un administrator pierde atât telefonul, cât și codurile, operatorul verifică identitatea persoanei. Apoi, într-o sesiune PostgreSQL administrativă, șterge rândul contului din `user_mfa` și incrementează `users.token_version`. Ștergerea elimină prin cascadă și codurile de recuperare. Intervenția se consemnează, iar persoana activează din nou 2FA la următoarea autentificare.

Nginx limitează `/auth/mfa/verify` în aceeași zonă cu autentificarea și înregistrarea. Aplicația permite 5 încercări pentru fiecare pas de verificare, valabil 5 minute, iar eșecurile intră în limitele per cont.

## Sesiuni revocabile

Migrarea V7 adaugă registrul de sesiuni. JWT-urile emise anterior nu au o intrare în registru și necesită autentificare nouă după publicare. Fiecare cont poate avea maximum 10 sesiuni active. O autentificare suplimentară o închide pe cea mai veche. Din setările contului se pot verifica dispozitivul estimat, ultima utilizare și expirarea, apoi închide individual celelalte sesiuni.

Logout-ul confirmat revocă sesiunea curentă în baza de date. Schimbarea parolei și deconectarea celorlalte dispozitive invalidează toate tokenurile anterioare și emit o sesiune nouă pentru dispozitivul curent. O cerere deja autorizată înaintea revocării poate încă termina operația în curs. Metadatele sesiunilor expirate sunt eliminate zilnic. Lista nu păstrează IP-uri sau user-agent complet.

## Sesiuni browser HttpOnly

Actualizarea din 5 decembrie este publicată ca `9986ddc` și verificată pe domeniul public. Nu adaugă migrări; schema rămâne V15. Backendul și frontendul trebuie înlocuite în aceeași fereastră de mentenanță. Păstrează cheile JWT/MFA și configurația bazei. Implicit, `SESSION_COOKIE_SECURE=true`; valoarea `false` este destinată exclusiv preview-ului HTTP izolat.

Browserul folosește `__Host-rh-session` și `__Host-rh-csrf`, ambele HttpOnly/Secure/SameSite=Strict, fără Domain și cu Path=/. `GET /api/auth/session` reface starea în memorie, iar `GET /api/auth/csrf` furnizează tokenul mascat pentru `X-XSRF-TOKEN`. Clientul trimite `X-Session-Transport: cookie` și, când are sesiune, identificatorul public `X-Session-ID`. JWT-ul nu este expus în răspunsurile de autentificare pentru browser. Răspunsurile CSRF/session nu se cachează.

`gt.session` este eliminat la încărcare. Taburile vechi trebuie reîncărcate și utilizatorul se reconectează. Un fetch vechi către API, fără transport declarat, primește 426 `CLIENT_UPDATE_REQUIRED`. Semnalele dintre taburi conțin numai un nonce; starea personală se elimină înainte de bootstrap. `SESSION_CHANGED` sau `CSRF_INVALID` cere verificarea stării înainte de repetarea manuală a acțiunii. Clientul nu repetă automat comenzile sau alte scrieri.

Clienții API care păstrează JWT declară `X-Session-Transport: bearer` și trimit `Authorization: Bearer …` pentru acces privat. Acest mod nu folosește cookie-ul browserului. Clienții fără Fetch Metadata, precum curl, rămân compatibili cu Bearer. Scripturile Node declară transportul explicit. JWT-urile existente rămân valabile conform expirării/registrului, până la revocare; durata implicită de 7 zile nu este schimbată.

La verificarea publică se folosesc numai GET-uri anonime: catalog 200, bootstrap neautentificat, CSRF cu atributele cookie-ului și API privat 401. Înscrierea, MFA, logout-ul, ștergerea și checkout-ul se verifică numai în baza sintetică. Backupul și amprentele tuturor tabelelor se verifică înainte de redeschidere. Fără migrări și cu date identice, revenirea se face prin aplicația precedentă; restaurarea unui dump după reluarea scrierilor necesită reconciliere explicită.

## Obiectivul de economisire

Obiectivul de economisire folosește tabelul adăugat de V9, cu maximum un premiu țintă per cont. Verificarea alertelor rulează la intervale de 60 de secunde, în loturi de maximum 100, cu tranzacție separată per cont. Configurația `rewardhub.goals-alerts-delay-ms` schimbă intervalul; testele folosesc un interval mare și declanșează verificările explicit. Alerta respectă categoria de progres și se trimite o singură dată pentru selecția curentă. Selectarea repetată a aceluiași premiu păstrează această stare. Schimbarea sau eliminarea obiectivului nu afectează AP, inventarul ori comenzile.

La actualizare, reload-ul nginx este asincron. Confirmă răspunsul de mentenanță în mai multe cereri consecutive înainte de oprirea backendului și crearea dumpului consistent.

## Wordle — V10

V10 adaugă cuvintele zilnice salvate și o referință opțională pe rundele personale. Coloanele existente ale rundelor sunt păstrate. O victorie veche se poate reconstrui din ultima încercare; o înfrângere fără soluție salvată păstrează scorul, fără a inventa marcajele. Migrarea este publicată la 4 decembrie 2026. La verificarea conservării datelor, compară coloanele existente ale `wordle_games` separat de noua coloană `puzzle_date`.

Istoricul personal este disponibil prin `GET /api/games/wordle/history` și `GET /api/games/wordle/history/{date}`. Ambele cer autentificare, se limitează la rundele proprii încheiate și exclud datele viitoare. Listele au maximum 30 de intrări; accesul la istoric și replay împarte o limită de 60 de cereri pe minut per cont. Replay-ul nu acordă din nou AP sau progres în misiuni. Exportul personal include data ultimei actualizări și referința rundei, fără soluția unui joc neterminat.

## Quiz — V11

V11 adaugă `quiz_attempts`, fără modificarea tabelelor existente. Nu reconstruiește răspunsuri istorice. La trimiterea validă, întrebarea, variantele amestecate, alegerea, răspunsul corect, explicația și recompensa de quiz se salvează în aceeași tranzacție cu progresul și creditarea. Cheia cont/zi și blocarea contului previn rezultatele și recompensele duplicate. Reîncărcarea quiz-ului rezolvat folosește această copie, inclusiv după schimbarea băncii de conținut.

`GET /api/gamification/quiz/history` acceptă `page`, `size` (maximum 20), `result=ALL|CORRECT|WRONG` și `category`. Sumarul rămâne pentru întregul caiet. `GET /api/gamification/quiz/history/{date}` returnează explicația unei întrebări rezolvate de contul autentificat. Ambele exclud datele viitoare și împart 60 de cereri/minut per cont. Recapitularea interactivă este locală în browser, fără API de acordare a AP. Exportul personal include copia salvată, iar ștergerea contului o elimină prin cascadă.

Formularul trimite `questionVersion`, o amprentă a conținutului vizibil care detectează schimbarea variantelor, inclusiv când identificatorul întrebării rămâne același. Amprenta nu conține răspunsul sau explicația ascunsă și nu este un control de autorizare. Câmpul rămâne opțional pentru compatibilitatea cu clienții anteriori. Funcția este publicată la 4 decembrie 2026.

## Istoricul comenzilor

`GET /api/orders` returnează rezumate private, fără adresa de livrare, coduri de voucher, note, cod promo sau alte câmpuri interne. Acestea rămân disponibile în detaliul autorizat `GET /api/orders/{id}`. Lista păstrează ID-ul, statusul, data, totalul, tipul de livrare și produsele istorice. Disponibilitatea produsului în catalog controlează afișarea legăturii; produsele retrase păstrează numele din comandă.

Parametrii sunt `q` (maximum 80 de caractere, ID sau numele istoric al produsului), `status=ALL|PLACED|PROCESSING|SHIPPED|DELIVERED|FULFILLED|CANCELLED`, `delivery=ALL|PHYSICAL|DIGITAL`, `from`, `to` (AAAA-LL-ZZ), `sort=NEWEST|OLDEST`, `page` și `size` (maximum 50). Comenzile mixte intră la `PHYSICAL`. Perioada include ambele zile în fusul orar configurat al aplicației, implicit Europe/Bucharest, inclusiv schimbările de oră. Căutarea tratează `%`, `_` și `!` literal. Paginile peste ultima pagină sunt aduse la ultima pagină validă, fără conversii de offset la `int`.

Citirea este limitată la 60 de cereri/minut per cont. Produsele sunt încărcate într-un singur lot pentru comenzile paginii. Modificarea nu adaugă tabele sau migrări și nu schimbă operațiile de plată, livrare sau anulare. Frontendul și backendul se livrează coordonat. Funcția este publicată la 4 decembrie 2026.

Pagina de detalii leagă citirea, copierea și anularea de sesiunea și navigarea care au deschis comanda. Confirmarea se închide la părăsirea paginii sau schimbarea contului. O cerere de anulare deja procesată pe server rămâne efectuată, dar răspunsul ei întârziat nu poate afișa datele vechii comenzi în pagina altui cont. La revenire, comanda este recitită de pe server.

## Repetarea comenzilor

`GET /api/cart/repeat-order/{id}` previzualizează adăugarea cantităților unei comenzi proprii la coșul actual. Se pot folosi inclusiv comenzi anulate. Produsele deja alese sunt păstrate, iar liniile istorice ale aceluiași produs sunt cumulate. Prețurile, ofertele, limitele per utilizator, reducerea de nivel, stocul și eligibilitatea sunt calculate cu același `QuoteService` ca la checkout. Prețul istoric și codul promo vechi nu sunt reutilizate; adresa, voucherele și notele nu sunt copiate.

`POST /api/cart/repeat-order/{id}` primește `{"version":"amprenta de 64 de caractere hexazecimale din previzualizare"}`. Sub blocarea contului, serverul recalculează planul și blochează produsele și ofertele în aceeași ordine ca checkout-ul. Amprenta leagă contul, comanda, cantitățile existente și rezultatul calculului. Ea detectează schimbări și nu înlocuiește autentificarea. `REPEAT_CHANGED` (409) cere revederea planului și o nouă confirmare; nu se reîncearcă automat POST-ul.

Repetarea este integrală. Un produs retras, stocul insuficient, nivelul neeligibil, o insignă deja deținută sau depășirea limitelor blochează toată operația. Limitele de 20 de produse diferite și 99 de unități per produs sunt verificate înaintea calculelor, apoi se aplică și limitele curente ale fiecărui produs. `REPEAT_UNAVAILABLE` (409) păstrează coșul neschimbat. Un sold insuficient nu împiedică păstrarea produselor în coș; checkout-ul va verifica din nou fondurile și disponibilitatea.

Previzualizarea are 60 de cereri/minut per cont. Confirmarea împarte limita de 60/minut a operațiilor de coș. Confirmările simultane ale aceleiași stări nu pot cumula repetat cantitățile: prima modifică coșul, iar celelalte primesc o versiune depășită. Nu sunt debitate AP, rezervate stocuri, consumate oferte sau create comenzi. La o eroare de rețea, utilizatorul poate verifica direct coșul; nu se promite memorarea permanentă a cheii unei cereri.

Frontendul așteaptă operațiile de coș în curs înainte de previzualizare/confirmare și leagă dialogul de pagina și sesiunea care l-au deschis. La navigare sau schimbarea contului, dialogul se închide și cererile se anulează. Etapa nu adaugă migrări sau dependențe și este publicată la 4 decembrie 2026.

## Editarea catalogului

`GET /api/admin/rewards/{id}` returnează `product` și `version`. `PUT /api/admin/rewards/{id}` cere această versiune în corpul cererii. Lipsa unei versiuni valide răspunde cu `PRODUCT_VERSION_REQUIRED` (400), iar o modificare concurentă a metadatelor cu `PRODUCT_CHANGED` (409). Clientul trebuie să reîncarce datele și să verifice formularul înainte de o nouă salvare. Versiunea include ID-ul și metadatele produsului, fără stoc: o vânzare nu blochează editarea descrierii și nu poate fi suprascrisă de formularul de metadate.

La o înlocuire absolută a stocului prin PUT este obligatoriu și `expectedStock`, valoarea citită inițial. Lipsa sa răspunde cu `STOCK_VERSION_REQUIRED` (400), iar o diferență cu stocul curent cu `STOCK_CHANGED` (409). Ajustările obișnuite folosesc în continuare `POST /api/admin/rewards/{id}/stock`, cu `delta` și motiv. Acestea se aplică stocului curent sub blocarea produsului.

Clienții administrativi care folosesc PUT trebuie actualizați înaintea publicării. Nu există migrări noi. Produsele nou create primesc un ID cu prefix lizibil și sufix aleatoriu, pentru a evita coliziunea la creări simultane cu același nume. Căile, ID-urile și datele produselor existente sunt păstrate. Funcția este publicată la 4 decembrie 2026.

Interfața `/admin/rewards` oferă căutare, filtre de vizibilitate, sortare și paginare locală. „Produs nou” pornește cu vizibilitate inactivă și permite selectarea unei imagini din biblioteca existentă. Editorul include nume, descrieri, preț, categorie, imagine, livrare, limită de cantitate, nivel, activare și marcaj „nou”, cu previzualizare live. Încărcarea fișierelor noi nu face parte din această etapă. Datele speciale ale insignei Hero rămân protejate.

Formularul de metadate nu trimite `stockCount` la editare. Ajustarea de stoc are formular și confirmare separate, cere motiv în interfață și păstrează ciorna metadatelor. Un conflict păstrează valorile introduse, blochează salvarea și cere reîncărcare explicită. Ieșirea printr-o legătură internă sau reîncărcarea browserului avertizează asupra metadatelor nesalvate. Ciornele nu se persistă în browser. Schimbarea contului elimină formularul și confirmările vechi, iar răspunsurile întârziate nu pot actualiza pagina altui cont.

Modificările catalogului actualizează API-ul folosit de aplicație. Fișierele HTML pentru SEO și sitemap-ul rămân cele generate la build și trebuie reconstruite conform procedurii existente când se schimbă catalogul.

## Răspuns la incident

1. Notează momentul constatării, simptomele, versiunea și operațiile cunoscute. Conservă logurile și copiile existente cu acces restrâns.
2. Limitează ruta sau contul afectat. Pentru un compromis activ al aplicației, păstrează API-ul în mentenanță până la stabilirea extinderii incidentului.
3. Revocă sesiunile afectate prin versiunea tokenului. Dacă secretul JWT sau credentialele bazei au fost expuse, rotește valorile și verifică serviciile care le folosesc.
4. Verifică rolurile, ajustările AP, comenzile, inventarul și accesul la datele personale. Compară registrul AP cu soldurile și cu operațiile autorizate.
5. Evaluează datele și persoanele afectate împreună cu operatorul. Documentează decizia și termenele de comunicare aplicabile.
6. Restaurează dintr-un punct verificat sau aplică o remediere, apoi verifică fluxurile și alertele înainte de reluarea traficului.

Pentru pregătirea unei comunicări, adună perioada incidentului, categoriile de date, numărul estimat de persoane, consecințele probabile, măsurile luate și adresa de contact `984.alexmihai@proton.me`. Transmiterea comunicărilor este o acțiune distinctă a operatorului.

Exercițiul de migrare executat în această etapă a folosit schema live și date sintetice. Separat, dumpul complet din `/var/backups/gtshop/gtshop-predeploy.dump` a fost restaurat și verificat într-un container izolat, cu aceleași 3 conturi, 16 achiziții și 12 premii. Directorul este protejat pentru root. Copia externă, programul periodic și exercițiul de răspuns la compromitere rămân în plan.


## Administrarea promoțiilor

`GET /api/admin/promo-codes/{id}` întoarce `{promo, version}`. `PUT` cere versiunea de 64 de caractere hexazecimale; absența ei produce `PROMO_VERSION_REQUIRED` (400), iar o editare concurentă produce `PROMO_CHANGED` (409). Versiunea include condițiile codului și exclude utilizările curente. Cumpărarea nu invalidează editarea descrierii, iar utilizările nu pot fi resetate prin formular. Limita nouă trebuie să acopere utilizările deja confirmate. Codul distribuit nu poate fi redenumit.

`clearExpiry: true` elimină explicit expirarea și nu poate fi trimis împreună cu o dată. `maxDiscount: 0` elimină plafonul procentual. Data expirată existentă poate fi păstrată când se dezactivează sau se editează descrierea; o dată nouă trebuie să fie în viitor. Clienții vechi care folosesc PUT trebuie adaptați înainte de publicare. Nu există migrare nouă în această etapă.

Crearea aceluiași cod normalizat este serializată prin advisory lock tranzacțional PostgreSQL, inclusiv între administratori diferiți. Oferta automată și cea manuală blochează produsele în aceeași ordine ca checkout-ul și verifică suprapunerile sub blocare. O programare manuală pentru mai târziu în aceeași zi împiedică generarea unei oferte automate suprapuse pentru acel produs.

Notificările wishlist pentru modificările catalogului, ofertele automate/manuale și revenirea stocului după anulare rulează numai după commit, într-o tranzacție separată. Nu mențin blocate produsele în timpul inserării notificărilor. Eșecul este logat fără date despre destinatari și nu schimbă rezultatul operației deja confirmate; nu există încă outbox persistent sau relivrare automată. Auditul catalogului rămâne atomic, iar contul actorului este blocat înaintea produselor/codurilor.


Interfața adaugă `/admin/deals` și `/admin/promos` în navigarea administrativă. Ofertele pot fi create imediat, programate, încheiate sau anulate înaintea începerii. Condițiile unei oferte existente rămân fixe; pentru alte condiții se creează o ofertă nouă. Lista afișează maximum cele 200 de oferte întoarse de backend, inclusiv cele încheiate în ultimele 30 de zile. Codurile pot fi create inactive, editate, dezactivate, căutate și copiate. Filtrele și paginarea se aplică datelor încărcate și sunt păstrate în URL.

Formularele au previzualizare live și avertizare pentru modificări nesalvate. Conflictul unui cod păstrează ciorna, blochează salvarea și cere încărcarea explicită a versiunii curente. Simularea reducerii promo folosește suma de după ofertele flash și nivel, aplică rotunjirea/plafonul/minimul, dar nu promite eligibilitatea unui anumit cont și nu consumă codul. Checkout-ul rămâne autoritar. Ciornele nu sunt stocate în browser, iar schimbarea contului închide confirmările și elimină pagina privată.

Câmpurile de programare și expirare folosesc explicit `Europe/Bucharest`. Orele inexistente sau ambigue la schimbarea orei sunt respinse, independent de fusul browserului. La editarea unui cod, o dată existentă neschimbată își păstrează precizia. Nu se adaugă dependențe sau migrări.

Notificarea wishlist pentru o ofertă manuală se declanșează la creare dacă oferta începe imediat și produsul are stoc. Pornirea ulterioară a unei oferte programate nu are încă un mecanism persistent de notificare; acesta rămâne în plan împreună cu deduplicarea și reîncercările.

## Confirmarea emailului și recuperarea parolei — V16

Publicat ca `d6fb58e` la 5 decembrie 2026, după 306 teste backend, 17 frontend, 2 de tooling și fluxurile complete în browser. Restaurarea izolată a dumpului a păstrat toate cele 38 de tabele vechi. După migrarea live, coloanele și rândurile vechi au aceleași amprente, cu o intrare nouă Flyway pentru V16 și cinci tabele noi; sunt 43 de tabele în total, inclusiv istoricul Flyway. Soldurile, conturile, comenzile și catalogul au rămas intacte. Configurația privată păstrează valorile anterioare și adaugă numai parametrii de email și credentialul systemd.

Trei răspunsuri 200 consecutive au confirmat redeschiderea. Cele 55 de combinații de pagină/lățime și 11 sonde GET au trecut pe domeniul public, inclusiv formularele noi, noindex, HttpOnly/CSRF, accesul anonim 401, clientul vechi 426 și hashurile JS/CSS/fonturilor. Nicio scriere de test nu a fost trimisă producției și migrarea nu a creat mesaje de email. Originea HTTPS refuză API-ul direct; HTTP redirecționează. Backupul folosește același director și un singur set pentru `fa5425d`.

V16 este aditivă: adaugă starea confirmării în `users`, evidența bonusurilor de invitație și tabelele `auth_email_tokens`, `auth_email_jobs`, `auth_email_limits`, `auth_signup_claims`. Conturile existente rămân neconfirmate, cu soldurile și comenzile intacte; bonusul lor de înscriere este marcat deja acordat. Nu trimite automat emailuri la migrare. Cererile de confirmare sunt inițiate de utilizator. Conturile noi pornesc cu zero AP și primesc bonusul numai după confirmare.

Confirmarea cere tokenul din email și parola contului, închide toate sesiunile precedente și cere autentificare normală, inclusiv MFA dacă este configurat. Tokenul de confirmare expiră la 24 de ore de la solicitare; cel de resetare la 30 de minute. Sunt aleatorii (256 biți), au hash SHA-256 în registru, sunt legate de cont/scop/email și sunt consumate sub blocare. Resetarea verifică și versiunea contului, schimbă parola și revocă sesiunile; nu dezactivează MFA și nu autentifică automat. Un link de confirmare nu poate reseta parola.

Browserul elimină fragmentul cu tokenul din URL și îl păstrează doar în memoria paginii. GET-ul nu consumă linkul: acțiunea cere trimiterea formularului cu CSRF. Linkurile sunt construite exclusiv din `PUBLIC_BASE_URL`, niciodată din Host sau un URL trimis de client. `SERVICE_BUSY` și erorile de rețea nu declanșează repetări automate.

API-urile noi sunt POST `/auth/email/request`, `/auth/email/verify`, `/auth/password/forgot`, `/auth/password/reset`. Confirmarea primește `{token,password}`, resetarea `{token,password}`. Cererile de email primesc același răspuns pentru adrese cunoscute/necunoscute; contul este căutat în worker. Limitele sunt comune per IP, plus cel mult trei solicitări pe oră/adresă/scop și minimum 60 de secunde între ele. Limitarea per adresă este silențioasă. Coada este limitată la 500 de mesaje, iar registrul solicitărilor la 20.000 de chei.

Workerul trimite cel mult un mesaj pe secundă, în afara tranzacției SQL, prin Resend HTTPS, cu timeout de conectare de 3 secunde și cerere de 6 secunde. Nu urmează redirecturi. Folosește o cheie de idempotency stabilă la retry și cel mult șase încercări, cu întârziere crescătoare. Destinatarul și tokenul din coadă sunt criptate AES-GCM cu `SecretBox`, context separat per mesaj. După acceptarea furnizorului, jobul este șters; tokenul rămâne valid până la consum sau expirare. Nu loga corpuri de email, răspunsuri brute ale furnizorului, destinatari, parole sau tokenuri. Acceptarea furnizorului nu garantează plasarea în inbox.

Configurația live folosește `MAIL_ENABLED=true`, `MAIL_DELIVERY_ENABLED=true`, `MAIL_FROM=RewardHub <noreply@micutu.com>` și `RESEND_API_KEY_FILE=/run/credentials/gtshop.service/resend-api-key`. Cheia se încarcă prin `LoadCredential=resend-api-key:/etc/gtshop/resend-api-key`, fișier root 0400. Păstrează toate cheile existente, în special JWT/MFA. `RESEND_API_KEY` este disponibil pentru dezvoltare; nu pune cheia în repo, comenzi, loguri sau istoric de shell. Endpointul implicit este fix `https://api.resend.com/emails`; un endpoint HTTP pe loopback este acceptat numai în preview cu cookie Secure dezactivat. Testele folosesc o cutie poștală sintetică, fără relay.

Bonusurile de invitație cer ambele emailuri confirmate și se acordă o singură dată. Cel care invită primește bonus pentru maximum 20 de prieteni. Revendicările sunt serializate, cu conturile blocate în ordinea ID-urilor; un lot periodic de maximum 50 rezolvă invitațiile rămase în așteptare. Ștergerea și refacerea aceleiași adrese nu repetă bonusurile de înscriere/invitație timp de 90 de zile. Pentru asta se păstrează HMAC-ul adresei și momentele revendicărilor, fără email în clar, inclusiv după ștergerea contului. Cheia HMAC derivă din materialul MFA, cu fallback JWT; rotirea sa afectează și această protecție. Registrele de limitare expiră după o zi fără solicitări; curățarea rulează orar. Verificarea emailului nu identifică o persoană unică și nu elimină abuzul cu mai multe adrese controlate.

La indisponibilitatea Resend, conturile și sesiunile existente rămân accesibile, iar operațiile cu AP cer în continuare confirmare. Verifică frecvența evenimentului `Identity mail delivery failed`, numărul joburilor și vârsta celui mai vechi, folosind numai agregate, fără payloaduri. Praguri propuse: trei erori în 10 minute sau cel mai vechi job eligibil peste cinci minute; alertarea automată și timpul efectiv până la detectare nu sunt încă măsurate. O cheie cu acces numai la trimitere nu permite citirea setărilor domeniului prin API.

La o cheie compromisă, oprește workerul (`MAIL_DELIVERY_ENABLED=false`), rotește cheia în fișierul privat, repornește serviciul și verifică acceptarea prin adresa de simulare a furnizorului. Nu roti cheia MFA pentru o problemă Resend. Pentru linkuri suspecte, șterge tokenurile contului și revocă sesiunile sub blocarea contului; nu publica hashuri sau linkuri în tichete. Dacă trebuie revenit la JAR-ul precedent, V16 poate rămâne în bază; aplicația precedentă nu impune noua confirmare, deci păstrează mentenanța până la decizia de remediere. După redeschidere, nu restaura dumpul vechi peste comenzi sau activitate nouă.
