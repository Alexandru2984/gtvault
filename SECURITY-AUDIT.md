# Audit RewardHub

Evaluare începută la 11 noiembrie 2026, cu verificări locale până la 14 noiembrie 2026. Operator confirmat de proprietar — Dragne Alexandru Mihai, 984.alexmihai@proton.me.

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
| SEC-07 | P1 | Tokenul Bearer este persistent în localStorage și rămâne accesibil scripturilor de aceeași origine | Escapare, redirecționări validate și CSP strict pregătite. Sesiunea HttpOnly și CSRF sunt în plan |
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
| SEC-19 | P2 | Soluția Wordle era recalculată din secret și conținut, astfel încât o rotație putea schimba o rundă existentă sau grila ei | V10 salvează cuvântul zilei la prima încercare validă și leagă rundele noi de el. Verificat local, nepublicat |
| SEC-20 | P2 | Quiz-ul rezolvat era reconstruit din banca actuală; schimbarea variantelor sub același ID putea evalua altă opțiune decât cea afișată | V11 salvează rezultatul complet în tranzacția răspunsului. Formularul nou verifică amprenta variantelor vizibile. Verificat local, nepublicat |
| SEC-21 | P2 | Lista comenzilor încărca și returna inutil adrese, coduri de voucher și alte detalii private pentru toate comenzile paginii | API de rezumate dedicate și încărcare în lot; datele sensibile rămân în detaliul autorizat. Verificat local, nepublicat |
| SEC-22 | P2 | Un răspuns întârziat de anulare putea redesena datele unei comenzi după navigare sau schimbarea contului; dialogul vechi rămânea deschis | Sesiune și pagină verificate înainte și după confirmare/cerere, semnal de anulare și închiderea dialogurilor. Verificat local, nepublicat |
| SEC-23 | P2 | Formularele administrative vechi puteau suprascrie metadate editate concurent sau un stoc redus între timp prin cumpărare | Versiune obligatorie pentru metadate și valoare așteptată separată pentru înlocuirea stocului. Verificat local, nepublicat |
| SEC-24 | P2 | Conținutul administrativ putea rămâne în DOM în timpul încărcării paginii următoare după schimbarea contului | Eliminarea imediată a nodului paginii administrative, închiderea confirmărilor și verificarea sesiunii la fiecare acțiune. Verificat local, nepublicat |
| SEC-25 | P2 | O ciornă veche putea suprascrie condițiile unui cod promo; două creări simultane ale aceluiași cod puteau produce 500 | Versiune obligatorie fără contoarele de utilizare și serializarea codului normalizat. Verificat local, nepublicat |
| SEC-26 | P2 | Generatorul zilnic putea suprapune o ofertă manuală programată; notificările wishlist sub blocări de produse puteau inversa ordinea față de checkout | Protocol comun de blocare și verificare a intervalelor; fan-out numai după commit, actorul auditului blocat primul. Verificat local, nepublicat |
| SEC-27 | P1 | Autentificarea era limitată numai per IP; ghicirea distribuită pe multe adrese contra aceluiași cont nu avea plafon | Prag per cont și sursă (5 eșecuri/15 min) și prag global per cont (30/oră), identic pentru adresele fără cont, într-o tabelă separată de limitele API. Verificat local, nepublicat |
| SEC-28 | P2 | Rotirea adreselor IPv6 din același /64 ocolea limitele per IP și putea umple tabela limitatorului, care refuză apoi cheile noi | Cheile per sursă grupează IPv6 pe prefixul /64. Verificat local, nepublicat |
| SEC-29 | P2 | Parolele frecvente sau derivate din email/nume („Password123!”) erau acceptate | Listă locală de parole frecvente, secvențe evidente și verificarea emailului și numelui la înscriere și la schimbarea parolei. Verificat local, nepublicat |
| SEC-30 | P2 | Ruta GET pentru verificarea voucherului din SEC-13 rămăsese activă, iar codul ajungea în jurnalele de acces | Ruta GET eliminată; verificarea folosește numai POST. Verificat local, nepublicat |
| SEC-31 | P1 | Conturile de administrator erau protejate doar de parolă | TOTP RFC 6238 cu 10 coduri de recuperare, secret criptat AES-GCM legat de cont, fără refolosirea codurilor și cu 5 încercări per pas de verificare. API-ul de administrare cere o sesiune confirmată cu al doilea factor. Verificat local și în browser, nepublicat |
| SEC-32 | P3 | Ștergerea unui cont elimina voturile „util” ale acestuia, dar contoarele publice ale recenziilor rămâneau umflate | Contoarele recenziilor și răspunsurilor votate se scad în aceeași tranzacție cu ștergerea contului. Verificat local, nepublicat |
| SEC-33 | P3 | Topul public al breslelor includea id-ul și linkul de profil și pentru membrii cu profil privat | Profilurile private apar doar cu nume și avatar, fără id sau link, inclusiv în topul provocărilor săptămânale. Verificat local, nepublicat |

Riscurile de bibliotecă sunt analizate după configurația aplicației. De exemplu, remediile Tomcat pentru HTTP/2, AJP sau WebSocket au condiții proprii de exploatare. Inventarul de versiuni identifică pachetele care necesită actualizare, iar atingerea unui endpoint vulnerabil se evaluează separat. [Buletine Apache Tomcat](https://tomcat.apache.org/security-10.html)

Spring Boot 3.5.16 este ultima versiune OSS a generației sale. Două avertizări Spring MVC rămân urmărite explicit în `scripts/dependency-exceptions.json`, cu revizuire până la 11 decembrie 2026. Aplicația nu folosește SSE cu fragmente de view sau `XsltView`, condițiile descrise de acele buletine. Migrarea la Boot 4 rămâne în plan. [Spring Boot 3.5.16](https://spring.io/blog/2026/06/25/spring-boot-3-5-16-available-now/), [SSE](https://spring.io/security/cve-2026-47890/), [XsltView](https://spring.io/security/cve-2026-47884/)

## Date și limite de încredere

Un compromis al contului de administrator poate afecta catalogul, inventarul, soldurile și toate comenzile. Un compromis al backendului poate expune emailuri, hashuri de parolă, activitatea membrilor și datele de livrare stocate. Accesul complet la VPS ar extinde incidentul la serviciile și secretele accesibile atacatorului pe gazda comună.

Rolul PostgreSQL al aplicației nu este superuser și nu poate crea roluri sau baze. Serviciul live folosește un utilizator dedicat, `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome` și `PrivateTmp`. Portul backendului este legat de loopback.

API-ul nou are autorizare implicită, validează utilizatorul și versiunea tokenului la fiecare cerere și calculează prețurile pe server. Cererile de checkout folosesc idempotency key. Aceste controale sunt acoperite de testele de integrare, inclusiv acces între conturi, stoc, revocare și roluri. În producție, accesul anonim la API-ul de administrare răspunde cu 401.

Etapa de sesiuni adaugă verificarea identificatorului JWT în baza de date. Sunt stocate numai identificatorul aleatoriu și metadate minime despre dispozitiv, fără token Bearer, IP sau user-agent complet. Blocarea contului serializează emiterea sesiunilor și verificarea parolei față de schimbările concurente. Limita de 10 sesiuni a fost verificată prin autentificări simultane. Revocarea oprește cererile autentificate ulterior, fără a anula o operație deja autorizată și aflată în curs. Migrarea V7 cere reautentificarea tokenurilor emise înaintea acestei etape.

Preferințele de notificare sunt legate exclusiv de contul autentificat. Atât emisiile individuale, cât și inserările în masă pentru favorite și anunțuri țin cont de opțiunile salvate. Comenzile, soldurile, cadourile, recomandările și deciziile de moderare rămân active. Migrarea V8 este aditivă și păstrează alertele existente. Preferințele sunt incluse în exportul de date și se elimină prin cascadă la ștergerea contului.

Migrarea V9 adaugă un singur obiectiv de economisire per cont. API-ul folosește exclusiv identitatea autentificată și aceeași logică de preț ca checkout-ul, inclusiv limitele ofertelor per utilizator. Obiectivul nu acordă AP, nu rezervă stoc și nu declanșează achiziții. Verificările alertelor blochează contul pentru a preveni duplicatele; loturile sunt limitate și parcurg obiectivele după ultima verificare. Alegerea și ștergerea sunt limitate împreună la 30 de operații pe zi. Exportul și ștergerea contului includ noua stare.

Migrarea V10 este pregătită local. Cuvântul, tema și explicația zilei sunt comune tuturor participanților și rămân stabile după prima încercare validă, inclusiv între instanțe cu chei diferite. Citirile și încercările invalide nu creează o rundă comună. Soluția nu este expusă participanților înaintea încheierii rundei proprii. Pentru victoriile vechi se poate folosi ultima încercare; pentru înfrângerile fără soluție salvată se păstrează scorul și se marchează grila ca indisponibilă.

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
