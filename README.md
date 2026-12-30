# RewardHub · Generația Tech

[![Java](https://img.shields.io/badge/Java-21%20%7C%2025-orange.svg?style=flat-square&logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-brightgreen.svg?style=flat-square&logo=springboot)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-blue.svg?style=flat-square&logo=postgresql)](https://www.postgresql.org/)
[![CI](https://img.shields.io/badge/CI-GitHub%20Actions-blueviolet.svg?style=flat-square&logo=githubactions)](https://github.com/Alexandru2984/gtvault/actions)
[![Producție](https://img.shields.io/badge/Producție-shop.micutu.com-success.svg?style=flat-square)](https://shop.micutu.com)

RewardHub este magazinul de recompense al comunității Generația Tech. Membrii câștigă puncte de activitate (AP) din quiz-uri, Tech Wordle, misiuni, streak zilnic și sezoane de clasament. Apoi le transformă în tricouri, cursuri, mentorat, gadgeturi și vouchere digitale.

Documente înrudite:

- [PLAN.md](PLAN.md) — etapele produsului și ce este publicat față de ce este doar local.
- [SECURITY-AUDIT.md](SECURITY-AUDIT.md) — constatările auditului și remedierile.
- [deploy/README.md](deploy/README.md) — publicare, backup, revenire și procedurile de urgență.

## Funcții

**Magazin**

- Catalog cu căutare, categorii, colecții tematice, recomandări explicate („Pentru tine”), sortare și comparație pentru cel mult trei premii.
- Oferte flash imediate sau programate și coduri promo; prețurile sunt calculate pe server.
- Pagini de produs cu recenzii verificate și secțiune de întrebări și răspunsuri.
- Răspunsurile de la membrii care au primit premiul sunt marcate, iar cele ale echipei apar ca oficiale.
- Favorite și obiectiv de economisire cu progres și alerte deduplicate la reduceri (inclusiv oferte programate) și reveniri în stoc.
- Coș pe server, checkout idempotent cu adresă de livrare și istoric de comenzi cu filtre.
- Repetarea comenzilor, anularea eligibilă cu rambursare, vouchere digitale cu instrucțiuni specifice de utilizare și verificator public de vouchere.

**Activitate și comunitate**

- **Arbore de Skilluri (`/trasee`)**: 4 trasee tehnice (Java & Backend, Frontend & Web, Python & AI, DevOps & Cloud) structurate pe 3 trepte secvențiale (`Inițiat` → `Practicant` → `Arhitect`), cu rezumate de studiu, explicații detaliate, matrice pe profil și bonus de măiestrie.
- **Code Bug Hunter**: provocare zilnică de identificare a liniei vulnerabile/eronate și a remedierii corecte în fragmente reale de cod.
- Weekly technical sprints with server-derived progress and a one-time 180 AP reward, architecture labs, downloadable SVG progress certificates and asynchronous Tech Duel challenges with a daily reward cap (V19).
- Quiz notebook explanations include curated learning-resource links.
- Recompensă zilnică cu streak și protecții de streak, quiz zilnic cu caiet de greșeli și Tech Wordle cu istoric și replay.
- Misiuni, cufere, roata norocului, insigne și niveluri.
- Clasamente săptămânale, lunare, generale și după streak.
- Sezoane lunare: top 10 după XP primește 500/300/200/100 AP, cu arhivă publică și podiumuri pe profil.
- Bresle cu provocare săptămânală comună: ținta crește cu numărul de membri activi, iar contribuitorii primesc 150 AP când breasla o atinge.
- Profiluri publice (cu anonimizare automată pentru conturile cu vizibilitate privată), roadmap public al propunerilor de premii cu voturi și filtre pe stadiu, invitații și cadouri AP între membri.
- Notificări în aplicație, cu cinci categorii configurabile.

**Cont și securitate**

- Confirmarea adresei de email cu token de 256 biți + parolă și recuperarea parolei prin coadă criptată AES-GCM (Resend); conturile neconfirmate nu pot acumula sau cheltui AP.
- Sesiuni browser în cookie `__Host-rh-session` (`HttpOnly`, `Secure`, `SameSite=Strict`) + CSRF `__Host-rh-csrf`, revocabile individual pe server, cu limită de inactivitate (15 min) și durată absolută (8 ore) pentru `ADMIN`.
- Verificare în doi pași (TOTP) cu 10 coduri de recuperare, obligatorie pentru administrare, cu revocarea celorlalte sesiuni active la dezactivare sau rotirea codurilor.
- Limitare canonică a autentificării per cont și per sursă (IPv6 grupat pe /64); parolele frecvente sau derivate din email sunt respinse.
- Export GDPR complet al datelor personale și ștergerea contului.

**Administrare**

- Panou cu indicatori, comenzi (status, AWB, anulare), membri (ajustări AP, suspendare) și jurnal de audit.
- Editor de catalog, editor de oferte și coduri promo.
- Targeted in-app announcements with audience preview, guild/tier/email-verification filters, confirmation, history and audit entries.
- Configurable minimum earned XP and active-day requirements for rewards, enforced during pricing and checkout.
- AP ledger balance-end checks and audited order CSV export with a 5,000-order limit and spreadsheet-formula neutralization (V20).
- Secțiunea „Moderare”:
  - răspunsuri oficiale la întrebările fără răspuns;
  - recenziile, întrebările și răspunsurile raportate;
  - propunerile în așteptare.

## Arhitectură

| Componentă | Detalii |
| --- | --- |
| Backend | Java 21 (verificat și pe 25), Spring Boot 4.2.0, Tomcat 11.0.30, Spring Security 7 cu JWS compact și sesiuni revocabile, JdbcTemplate și JPA |
| Database | PostgreSQL 18, Flyway migrations `V1`–`V20`, Hibernate schema validation and per-connection SQL timeouts |
| Frontend | Framework-free ES modules and no CDN (56 JavaScript files in `frontend/`). Static build in `target/frontend/` with 22 pre-rendered pages, JSON-LD, sitemap and robots |
| Securitate web | CSP strict cu nonce fără `unsafe-inline`, `COOP`/`CORP` `same-origin`, `HSTS`, `X-Frame-Options: DENY` și limitare de rată servite de nginx; API sub `/RewardHub/api` |
| Producție | nginx + Cloudflare Tunnel, serviciu systemd izolat, backupuri criptate GPG verificate prin restaurare în container izolat |

## Rulare locală

Cerințe: JDK 21+, Maven 3.9+, Node 24, Docker (pentru teste) și PostgreSQL 18.

```bash
createdb gtshop   # sau CREATE DATABASE gtshop OWNER gtshop_user;
export DATABASE_URL=jdbc:postgresql://localhost:5432/gtshop
export DATABASE_USER=gtshop_user DATABASE_PASSWORD=parola-locala
export JWT_SECRET="$(openssl rand -hex 32)" SERVER_PORT=8087
mvn spring-boot:run
```

API-ul pornește pe `http://127.0.0.1:8087/RewardHub/api`. Cu `API_DOCS_ENABLED=true`, documentația OpenAPI apare la `/RewardHub/swagger-ui.html`.

| Variabilă | Rol |
| --- | --- |
| `JWT_SECRET` | Obligatorie, cel puțin 32 de octeți aleatori. Semnează tokenurile |
| `MFA_SECRET` | Recomandată în producție. Cheie separată pentru criptarea secretelor TOTP; fără ea se derivă din `JWT_SECRET` |
| `GAMES_SECRET`, `CONTENT_DIR` | Ordinea cuvintelor Wordle și conținutul privat al quiz-urilor, ca răspunsurile să nu fie publice în repo |
| `ADMIN_MFA_REQUIRED` | Implicit `true`. Se pune `false` doar în urgențe, conform `deploy/README.md` |
| `CORS_ORIGINS`, `PUBLIC_BASE_URL`, `TRUST_PROXY_HEADERS` | Domeniile acceptate și încrederea în proxy |

## Verificare

```bash
mvn verify                      # teste backend pe PostgreSQL real (Testcontainers) și raport JaCoCo
npm ci --ignore-scripts
npm run lint                    # ESLint: identificatori nedefiniți, importuri nefolosite, cod mort
npm run check:frontend          # sintaxă, căi de module, rute și iconițe PWA
npm run test:frontend           # teste unitare pentru logica din frontend
npm run test:tooling
bash frontend/scripts/browser-check.sh   # Chromium workflows and Firefox/WebKit smoke checks through isolated nginx
```

Verificarea din browser pornește propriul PostgreSQL temporar și backendul din `target/gt-shop-3.0.0.jar`. Construiește frontendul, verifică permisiunile și datele structurate ale paginilor generate, apoi parcurge fluxurile principale la 320–1440 px. CI rulează aceeași suită pe Java 21 și 25. Include și auditul dependențelor Maven/npm și scanarea istoricului Git pentru secrete.

Frontend checks also enforce selected light/dark WCAG AA contrast ratios, compressed asset and font budgets, and CSP-compatible HTML. The [operations runbook](deploy/ops/README.md) covers encrypted backup recovery, AP ledger health and optional deduplicated Resend incident/recovery alerts.

## Publicare

Publicarea se face numai de proprietar, cu un release care conține JAR-ul și frontendul generat împreună. Pașii, backupul înainte de migrare și revenirea sunt descriși în [deploy/README.md](deploy/README.md).

## Autor

Dragne Alexandru Mihai ([@Alexandru2984](https://github.com/Alexandru2984)) · `984.alexmihai@proton.me`
