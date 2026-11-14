# 🛍️ RewardHub — Magazin & Comunitate Generația Tech

[![Java](https://img.shields.io/badge/Java-21-orange.svg?style=flat-square&logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.16-brightgreen.svg?style=flat-square&logo=springboot)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-blue.svg?style=flat-square&logo=postgresql)](https://www.postgresql.org/)
[![Maven](https://img.shields.io/badge/Maven-3.9-red.svg?style=flat-square&logo=apachemaven)](https://maven.apache.org/)
[![CI/CD](https://img.shields.io/badge/CI%2FCD-GitHub%20Actions-blueviolet.svg?style=flat-square&logo=githubactions)](https://github.com/Alexandru2984/gtvault/actions)
[![Production](https://img.shields.io/badge/Production-shop.micutu.com-success.svg?style=flat-square)](https://shop.micutu.com)

**RewardHub** este platforma oficială de gamification și recompense a comunității **Generația Tech**. Utilizatorii și cursanții își pot valorifica punctele de activitate (AP) obținute prin participare, rezolvarea de quiz-uri zilnice și menținerea unui daily streak activ, transformându-le în premii fizice, cursuri și vouchere digitale exclusive.

Versiunea pregătită are frontendul în `frontend/`, iar publicarea folosește HTML-ul și resursele generate în `target/frontend/`. Planul etapizat, starea auditului și procedura de operare sunt disponibile în [PLAN.md](PLAN.md), [SECURITY-AUDIT.md](SECURITY-AUDIT.md) și [deploy/README.md](deploy/README.md). Regulile curente pentru puncte sunt furnizate de `/RewardHub/api/gamification/config`.

---

## 🏛️ Arhitectură & Tehnologii

```
[ Client / Browser ] (Desktop & Mobile)
         │
         ▼  HTTPS (Port 443)
[ Cloudflare Tunnel (`cloudflared`) ]
         │
         ▼  Reverse Proxy
[ Nginx (127.0.0.1:443 / SSL) ]
   ├── /opt/gtshop/releases/.../frontend/ ──> [ Frontend Static: HTML5 / Modern CSS / Vanilla JS ]
   └── /RewardHub/api/ (Proxy Pass) ──> [ Spring Boot 3.5.16 (Java 21/25) on Port 8087 ]
                                                │
                                                ▼  JPA / Hibernate (DDL validate)
                                       [ PostgreSQL 18 Database `gtshop` + Flyway ]
```

### Stack Tehnic
- **Backend:** Java 21/25, Spring Boot 3.5.16, Spring Data JPA, Spring Security, JWT (RFC 7519), OpenAPI 3 / Swagger dezactivat implicit.
- **Bază de date:** PostgreSQL 18 (tranzacții atomice, pessimistic locks `SELECT FOR UPDATE`, migrări Flyway).
- **Frontend:** JavaScript modular, History API, CSS Grid/Flexbox, dialoguri native, navigare mobilă și PWA.
- **Infrastructură:** Ubuntu Linux VPS, Systemd (`gtshop.service`), Nginx cu proxy loopback, Cloudflare Tunnels (`cloudflared`).
- **CI / CD & Calitate:** Maven 3.9, JUnit 5, Mockito, GitHub Actions CI Pipeline.

---

## ✨ Funcționalități Cheie

### 1. 🛍️ Catalog de Recompense & Coș de Cumpărături
- **3 Categorii Principale:** Premii fizice (tricouri, accesorii, stickere), Cursuri / Mentorat și Premii digitale.
- **Filtrare dinamică & Căutare:** Căutare debounced în timp real după nume, descriere sau categorie.
- **Modale Detaliate:** Prezentare produs, stare stoc în timp real și buton direct de cumpărare („Cumpără acum”).

### 2. ⚡ Modul Gamification: Daily Streak & Calendar
- **Activitate Consecutivă:** Urmărește numărul de zile consecutive în care cursantul s-a autentificat.
- **Recompense Progresive:**
  - Ziua 1: **+50 AP**
  - Ziua 2: **+75 AP**
  - Ziua 3: **+100 AP**
  - Ziua 4: **+150 AP**
  - Ziua 5: **+200 AP**
  - Ziua 6: **+250 AP**
  - Ziua 7+: **+500 AP** (Bonus Săptămânal Maxim)
- **Prevenire Exploatare:** Blocare la nivel de server pe baza datei calendaristice curente.

### 3. 🧠 Tech Quiz Zilnic
- Întrebări educaționale din programare (Java, Spring Boot, Arhitectură Web, Baze de Date).
- Recompensă instantanee de **+100 AP** pentru răspunsul corect, însoțit de explicație detaliată.
- O singură încercare pe zi calendaristică.

### 4. 🎡 Roata Norocului (Lucky Wheel)
- Minigame interactiv cu animație fizică realistă în CSS3 (rotație decelerată bezier).
- Cost per rotire: **50 AP**. Premii posibile: 25 AP, 50 AP, 100 AP, 200 AP, 500 AP (Jackpot) sau 75 AP.

### 5. 🏆 Clasamentul Comunității (Leaderboard)
- Podium vizual stilizat (Locul 1 👑, Locul 2 🥈, Locul 3 🥉).
- Top 10 cei mai activi cursanți ordonați descrescător după balanța de AP și zile de streak.
- Evidențiere automată pentru profilul utilizatorului autentificat.

### 6. 💖 Sistem de Favorite (Wishlist)
- Buton rapid tip inimă pe fiecare card de produs.
- Secțiune dedicată pentru vizualizarea și gestionarea produselor dorite, sincronizate local.

### 7. 🎟️ Vouchere Digitale Unice
- La finalizarea fiecărei comenzi se generează un cod de voucher digital criptografic (`GT-XXXX-YYYY-ZZZZ`).
- Afișat în istoricul de comenzi cu buton instantaneu de **Copiere în Clipboard**.

### 8. 📱 Mobile-First Responsive Design
- Bară de navigare inferioară dedicată dispozitivelor mobile (ecrane `< 768px`) cu touch target optimizat.
- Badge dinamic cu contor de produse în coș.

### 9. 🏷️ Coduri Promoționale & Reduceri la Checkout
- Motor de validare server-side pentru discount-uri fixe sau procentuale în AP (`GT2026`, `COMMUNITY`, `MICUTU`).
- Verificare prag minim de comandă, dată de expirare și limită maximă de utilizări.

### 10. 🎖️ Sistem de Insigne & Realizări (Badges)
- Insigne de merit deblocate automat la atingerea obiectivelor:
  - `FIRST_ORDER` (🛍️ Primul Pas)
  - `STREAK_3` (🔥 Hot Streak)
  - `STREAK_7` (👑 Generația Legend)
  - `TECH_BRAIN` (🧠 Tech Brain)
  - `LUCKY_SPINNER` (🎡 Lucky Spinner)
  - `BIG_SPENDER` (💎 Tech VIP)
- Vitrină dedicată în profilul utilizatorului afișând progresul și insignele deblocate.

### 11. ⭐ Recenzii Verificate & Rating cu Steluțe
- Utilizatorii pot evalua produsele achiziționate (rating 1-5 stele și recenzie text).
- Calculare dinamică a mediei de evaluare în catalog și afișarea părerilor comunității în modalul de produs.

### 12. ⚡ Ticker Live cu Pulsul Comunității
- Bandă interactivă live la începutul paginii care derulează activitățile recente din comunitate (recenzii lăsate, insigne deblocate, achiziții de recompense).

### 13. 📱 Progressive Web App (PWA) & Offline Shell
- **Instalare ca aplicație nativă:** Compatibilitate cu Android și iOS prin `frontend/manifest.webmanifest`.
- **Service Worker (`frontend/sw.js`):** Resursele statice sunt păstrate pentru încărcare rapidă și pagina offline; API-ul și datele personale nu intră în cache.
- **Banner inteligent de instalare:** Notifică utilizatorii de pe mobil pentru instalare cu 1 singur click.

### 14. 🧾 Chitanțe Digitale de Revendicare & Certificate Vouchere
- Fiecare comandă finalizată dispune de o **Chitanță Digitală Oficială GT** cu serie unică (`GT-REC-XXXXXX`), hash criptografic de securitate, dată decontare și format gata de imprimat / salvat PDF (`@media print`).

### 15. 🔔 Centru de Notificări & Toasts
- Clopoțel interactiv în antet cu contor de notificări necitite, dropdown cu istoricul acțiunilor și alerte flotante de tip toast.

### 16. 🔍 SEO Avansat & Schema.org Rich Snippets
- **Structured Data:** Script JSON-LD cu entitățile `WebSite` (SearchAction), `Store` (Generația Tech), `ItemList`, `FAQPage` (răspunsuri acordeon în Google Search) și `BreadcrumbList`.
- **Social Sharing:** Meta tag-uri complete OpenGraph și Twitter Cards.
- **Indexare:** `sitemap.xml` și `robots.txt` sunt generate la build (`npm run build:frontend`) din catalogul activ.

### 17. 🌙 Mod Întunecat & Mod Luminos (Theme Engine)
- Comutator dinamic cu persistență în stocarea locală (`gt_theme_mode`) și detectare automată a preferinței de sistem (`prefers-color-scheme`).
- Paletă cromatică optimizată pentru programatori (nuanțe profunde de indigo/slate `#090d16` și accente neon `#a855f7`).

### 18. 🔊 Efecte Audio Interactive (Web Audio API)
- Motor audio pur nativ (fără fișiere MP3 externe) bazat pe oscilatoare browser pentru feedback auditiv la:
  - Câștig roată și quiz corect (arpegiu ascendent).
  - Finalizare comandă (acord melodic de succes).
  - Comutare temă și acțiuni rapide (clic discret).
  - Buton dedicat de mute (`🔊`/`🔇`) în antet.

### 19. 🎯 Simulator de Obiective & Calculator AP (Goal Tracker)
- Utilizatorii își pot seta o recompensă țintă în Profil (ex: *Tricou GT* sau *Mentorat 1:1*).
- Bară animată de progres (`0 - 100%`) și calculator inteligent care estimează în câte zile poate fi atins obiectivul prin activitate zilnică.

### 20. 📊 Sondaj Interactiv al Comunității
- Sondaj săptămânal în secțiunea Gamification prin care cursanții votează noile premii dorite în shop, cu afișare animată a procentelor în timp real.

### 21. 🔍 Verificator & Hub de Activare Vouchere
- Instrument de validare a oricărui cod de voucher în secțiunea Istoric.
- Modal de livrare și descărcare a resurselor educaționale (Template CV, Ghid ChatGPT PDF, instrucțiuni activare Udemy, programare mentorat).

### 22. ⚖️ Modul de Comparație Premii (Side-by-Side)
- Tabel comparativ interactiv pentru analizarea simultană a 3 produse (preț, categorie, tip digital/fizic, stoc și recenzii).

### 23. 🎖️ Sistem de Niveluri & Ranguri Gamification (Tiers)
- Sistem progresiv de ranguri bazat pe punctele totale acumulate:
  - **Nivel 1 — Junior Coder (BRONZE, 0 - 999 XP):** Acces catalog, streak & quiz.
  - **Nivel 2 — Tech Explorer (SILVER, 1000 - 2499 XP):** **3% reducere automată** la checkout.
  - **Nivel 3 — Code Artisan (GOLD, 2500 - 4999 XP):** **5% reducere automată** + acces prioritar la mentorat 1:1.
  - **Nivel 4 — Full-Stack Hacker (PLATINUM, 5000 - 9999 XP):** **7% reducere automată** + acces track-uri GT.
  - **Nivel 5 — Tech Architect (DIAMOND, 10000+ XP):** **10% reducere maximă** + invitație VIP Meet & Greet.
- Card dedicat în profil cu bară dinamică de progres, procentaj XP și listă de beneficii.

### 24. 🎁 Program de Recomandare Prieteni (Referrals)
- Fiecare cursant deține un cod unic de recomandare (ex: `GT-ION123`) și un link dedicat de distribuire (`?ref=GT-ION123`).
- **Beneficii reciproce:** Prietenul invitat primește **+200 AP extra** la înregistrare, iar utilizatorul primește **+300 AP** la fiecare înscriere.
- Integrare nativă cu Web Share API pentru distribuire pe WhatsApp, Telegram sau copiere instant în clipboard.

### 25. 📜 Jurnal Tranzacții & Audit Ledger (Puncte AP)
- Registru contabil complet și transparent (`point_transactions`) stocat în PostgreSQL.
- Monitorizează fiecare sursă de câștig (`DAILY_STREAK`, `QUIZ_REWARD`, `LUCKY_WHEEL_WIN`, `WELCOME_BONUS`, `REFERRAL_BONUS`, `QUEST_REWARD`, `GIFT_RECEIVED`) și cheltuială (`ORDER_PAYMENT`, `LUCKY_WHEEL_FEE`, `LOOT_CRATE_FEE`, `GIFT_SENT`).
- Afișează data, ora, descrierea detaliată, variația (+/- AP) și soldul rezultat după operațiune.

### 26. 🎯 Misiuni Zilnice & Provocări (Daily Quests Hub)
- Sistem dinamic de 5 misiuni zilnice reîmprospătate la miezul nopții:
  - ⚡ *Conectare Zilnică* (+30 AP)
  - 🧠 *Minte de Inginer (Quiz)* (+40 AP)
  - 🎡 *Rotește și Câștigă* (+35 AP)
  - 💖 *Explorator de Premii (Wishlist)* (+25 AP)
  - 🎁 *Vânător de Cufere (Mystery Crate)* (+50 AP)
- Urmărire automată pe baza acțiunilor utilizatorului, bară procentuală de progres și buton instant de revendicare cu confeti.

### 27. 🎁 Cufăr Misterios & Deschidere Interactivă (Mystery Loot Crate)
- Modul de unboxing animat (150 AP) cu 6 categorii de drop-uri:
  - `COMMON` (75 AP), `UNCOMMON` (150 AP), `RARE` (300 AP), `EPIC` (600 AP), `LEGENDARY` (1500 AP Mega Jackpot) și `MYTHIC` (Voucher CV Template VIP + 250 AP).
  - Efecte sonore de suspans Web Audio API și cutie 3D cu animație de vibrație și explozie de particule.

### 28. ⚔️ Războiul Track-urilor & Ghilde Comunitare (Track Factions)
- Împărțire în 4 facțiuni oficiale Generația Tech:
  - ☕ **Cavalerii Java** (Backend & Spring Boot)
  - 🐍 **Vrăjitorii Python** (AI & Data Science)
  - ☁️ **Titanii DevOps & Cloud** (Containere & CI/CD)
  - ⚛️ **Maeștrii Frontend** (UI/UX & Mobile)
- Toate punctele câștigate de cursanți se acumulează automat în vistieria ghildei, afișând un clasament săptămânal live.

### 29. 💌 Cadouri & Transfer Direct AP (P2P Gift System)
- Cursanții pot trimite puncte de activitate colegilor ca semn de apreciere, felicitare sau sprijin în proiecte.
- Căutare destinatar după email, ID sau cod de recomandare GT, cu transfer atomic ACID și mesaj personalizat.

### 30. 🚚 Timeline Livrare Comenzi Fizice & Export CSV
- Stepper vizual în Istoric pentru produsele fizice (Tricouri, Mouse, Stickere, Agende): *Înregistrată* ➔ *Ambalată* ➔ *La Curier (AWB FAN-GT-XXXX)* ➔ *Livrată*.
- Export cu un singur clic al întregului jurnal de tranzacții în format `CSV` descărcabil direct din browser.

---

## 🔒 Audit de Securitate & Măsuri Implementate

În cadrul auditului de securitate efectuat asupra platformei, au fost identificate și remediate următoarele vulnerabilități:

| ID | Vulnerabilitate | Severitate | Descriere & Remediere |
|----|----------------|------------|------------------------|
| **SEC-01** | **Price Tampering la Checkout** | 🚨 **Critică** | Clientul trimitea prețul produselor în payload-ul JSON. **Soluție:** Prețul este acum extras exclusiv din baza de date (`reward.getPrice()`), ignorând datele furnizate de client. Cantitățile negative sau zero sunt respinse. |
| **SEC-02** | **Injectare Balanță Puncte (AP)** | 🚨 **Critică** | `/api/user/profile` permitea suprascrierea balanței prin parametrul `activityPoints`. **Soluție:** Câmpul este protejat; punctele pot fi modificate doar prin tranzacții auditate de checkout și gamification. |
| **SEC-03** | **Broken Authentication / JWT** | ⚠️ **Ridicată** | Endpoint-urile critice erau expuse fără validare de rol/sesiune. **Soluție:** `SecurityConfig` autentifică tranzacțiile, iar utilizatorul curent este rezolvat prin `SecurityContextHolder`. |
| **SEC-04** | **Nginx 403 Proxy Whitelist Block** | ⚠️ **Medie** | Nginx bloca rutele noi `/api/gamification/**` și `/api/user/**`. **Soluție:** Configurația vhost Nginx a fost extinsă cu directive sigure de proxy către portul intern `8087`. |
| **SEC-06** | **Race Condition pe Stoc (Checkout)** | ⚠️ **Medie** | Cereri simultane puteau goli stocul sub zero. **Soluție:** Implementat `findByIdForUpdate` cu **Pessimistic Write Lock** (`SELECT FOR UPDATE`). |

---

## 📡 API Reference

Toate rutele de API sunt prefixate cu `/RewardHub/api`. Documentația interactivă Swagger este disponibilă la:  
`https://shop.micutu.com/RewardHub/swagger-ui.html`

### Autentificare & Utilizatori
- `POST /api/auth/register` — Înregistrare cont nou (suportă cod de recomandare `referralCode` pentru +200 AP bonus suplimentar).
- `POST /api/auth/login` — Autentificare; returnează JWT Token.
- `GET /api/user/profile` — Profilul utilizatorului curent (nume, avatar, puncte, streak).
- `POST /api/user/avatar` — Schimbare avatar (URL custom sau SVG predefinit).
- `GET /api/user/tier` — Calculare rang (Bronze - Diamond), nivel de experiență (1-5), discount activ și progres XP.
- `GET /api/user/referrals` — Date program de recomandare (cod propriu, număr prieteni invitați, puncte câștigate).
- `GET /api/user/transactions` — Jurnal tranzacții auditate (decontări comenzi, streak, quiz, rotiri roată).
- `POST /api/user/gift` — Trimite AP cadou unui coleg (`{ "recipient": "...", "amount": 100, "message": "..." }`).
- `GET /api/user/history` — Istoric comenzi și coduri de vouchere generate.

### Misiuni, Cufere & Ghilde
- `GET /api/quests` — Lista misiunilor zilnice active și progresul utilizatorului curent.
- `POST /api/quests/{id}/claim` — Revendicare recompensă misiune finalizată.
- `POST /api/quests/track-favorite` — Înregistrare acțiune de adăugare produs la favorite.
- `POST /api/gamification/open-crate` — Deschidere Mystery Loot Crate (150 AP).
- `GET /api/guilds` — Clasament și statistici facțiuni comunitare.
- `GET /api/guilds/me` — Ghilda utilizatorului curent.
- `POST /api/guilds/select` — Schimbare sau selectare facțiune (`{ "guildId": "JAVA_KNIGHTS" }`).

### Catalog, Recenzii & Comenzi
- `GET /api/rewards` — Lista completă a recompenselor (suportă parametri `category` și `search`).
- `GET /api/rewards/{id}` — Detalii despre o recompensă specifică.
- `GET /api/rewards/{id}/reviews` — Preluare recenzii și media steluțelor pentru o recompensă.
- `POST /api/rewards/{id}/reviews` — Adăugare recenzie și rating (1-5 ⭐) de către un membru autentificat.
- `GET /api/cart` — Preluare coș curent salvat pe server.
- `POST /api/cart/add` — Adăugare produs în coș.
- `POST /api/promo/validate` — Validare cod promoțional și calcul reducere aplicată.
- `POST /api/checkout` — Finalizare comandă (cu suport pentru `promoCode`), deducere atomică de AP, scădere stoc și emitere voucher.

### Gamification & Comunitate
- `GET /api/gamification/status` — Status daily streak, bonus următor și disponibilitate quiz.
- `POST /api/gamification/daily-claim` — Revendicare bonus zilnic de conectare.
- `GET /api/gamification/quiz` — Preluare întrebare tehnică a zilei.
- `POST /api/gamification/quiz/submit` — Trimitere răspuns quiz (`{ "answerIndex": 0 }`).
- `POST /api/gamification/spin-wheel` — Învârtire Roata Norocului (50 AP).
- `GET /api/gamification/leaderboard` — Top 10 utilizatori ordonați după puncte.
- `GET /api/gamification/badges` — Insigne și realizări deblocate de utilizatorul curent.
- `GET /api/community/activity` — Flux de activitate recentă din comunitate (recenzii, realizări).

---

## 🚀 Rulare & Dezvoltare Locală

### Cerințe de Sistem
- **JDK 21** sau mai recent
- **Apache Maven 3.9+**
- **PostgreSQL 15+**

### 1. Clonare Depozit
```bash
git clone https://github.com/Alexandru2984/gtvault.git
cd gtvault
```

### 2. Configurare Bază de Date
Creați baza de date în PostgreSQL:
```sql
CREATE DATABASE gtshop;
CREATE USER gtshop_user WITH ENCRYPTED PASSWORD 'parola_secreta';
ALTER DATABASE gtshop OWNER TO gtshop_user;
```

Setați variabilele de mediu sau editați `src/main/resources/application.properties`:
```bash
export DATABASE_URL=jdbc:postgresql://localhost:5432/gtshop
export DATABASE_USER=gtshop_user
export DATABASE_PASSWORD=parola_secreta
export SERVER_PORT=8087
export JWT_SECRET="$(openssl rand -hex 32)"
```

### 3. Rulare Teste Automate
Suita de teste folosește JUnit și PostgreSQL 18 prin Testcontainers. Docker trebuie să fie disponibil.
```bash
mvn verify
npm ci --ignore-scripts
npm run check:frontend
npm run test:frontend
```

### 4. Pornire Server Local
```bash
mvn spring-boot:run
```
Backendul este disponibil pe `http://127.0.0.1:8087/RewardHub/api`. Pentru verificarea completă în browser, instalează nginx și Chromium prin Playwright, apoi rulează `bash frontend/scripts/browser-check.sh`. Procedura pornește propriul mediu izolat.

---

## 🛠️ Deployment în Producție

Publicarea folosește un release cu JAR și frontend generate împreună, backup restaurabil și migrări Flyway. Urmează pașii verificați și condițiile de revenire din [deploy/README.md](deploy/README.md).

---

## 👤 Autor
- **Dragne Alexandru Mihai** ([@Alexandru2984](https://github.com/Alexandru2984))
  - Email public: `984.alexmihai@proton.me`
