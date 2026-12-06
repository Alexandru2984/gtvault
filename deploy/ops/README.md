# Backup și monitorizare RewardHub

Etapă pregătită și verificată local la 6 decembrie 2026. **Neactivată în producție** până când proprietarul face push și CI trece pentru acel commit. Nu există trimitere de alerte, upload extern sau schimbare a serviciului aplicației în această etapă locală.

## Conținut și verificare

Backupul programat include dumpul bazei `gtshop`, release-ul existent, configurația privată JWT/MFA/Resend, unitățile aplicației și ale automatizării, configurația nginx a proiectului și dovada CI a instalării. Nu include cheia de decriptare, rolurile globale PostgreSQL, certificatele TLS sau configurația comună a VPS-ului. Fișierele clasice de revenire din același director rămân separate.

Dumpul și amprentele SHA-256 ale rândurilor folosesc același snapshot PostgreSQL exportat. Scrierile aplicației pot continua; tranzacția de citire are timeouturi, iar dumpul este limitat la două minute. Hashurile fișierelor sunt recitite pentru a refuza o publicare concurentă. Arhiva maximă este de 2 GiB; depășirea limitei sau un timeout înseamnă eșec, nu publicarea unei copii incomplete.

Arhiva este criptată GPG AES-256 cu o cheie aleatorie de 384 biți, trecută prin descriptor, apoi decriptată și verificată integral. Dumpul este restaurat într-un PostgreSQL 18.6 cu imagine fixată prin digest, fără rețea, porturi sau mounturi ale gazdei, sub utilizatorul `postgres`, fără capabilități și cu filesystemul imaginii read-only. Baza temporară folosește un tmpfs de maximum 384 MiB; containerul are 512 MiB de memorie, swap dezactivat, un CPU și niciun driver de log persistent. Scriptul are separat 1 GiB de memorie și 15 minute. Depășirea limitelor refuză backupul; creșterea bazei necesită reevaluarea capacității. Sunt comparate toate tabelele publice, ordinea coloanelor, numărul de rânduri și amprentele lor. Aplicația nu este pornită pe această copie.

Noul fișier devine disponibil numai după restaurare reușită. Un eșec păstrează copia verificată anterior. Containerele și volumele temporare sunt eliminate; ID-ul containerului rămâne în directorul privat dacă Docker nu permite curățarea, pentru reîncercare. Plaintextul temporar folosește un director privat sub `/run/gtshop-operations`, eliminat de Python și de systemd la oprirea unității. Aceste măsuri nu garantează ștergere forensic a blocurilor de disc.

Referințe: [pg_dump și snapshot](https://www.postgresql.org/docs/18/app-pgdump.html), [snapshot exportat](https://www.postgresql.org/docs/18/functions-admin.html#FUNCTIONS-SNAPSHOT-SYNCHRONIZATION), [GPG passphrase-fd](https://www.gnupg.org/documentation/manuals/gnupg/GPG-Esoteric-Options.html), [systemd exec](https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html), [Docker tmpfs](https://docs.docker.com/engine/storage/tmpfs/), [memorie și swap](https://docs.docker.com/engine/containers/resource_constraints/#--memory-swap-details).

## Program și retenție după activare

- Backup zilnic la 02:15 UTC, cu maximum zece minute de decalaj; timerul recuperează o execuție ratată după repornire.
- Șapte arhive programate verificate, direct în `/var/backups/gtshop`, fără directoare noi de backup. Curățarea șterge numai numele `scheduled-<UTC>.tar.gpg`, după verificarea unei copii noi. Un eșec poate prelungi retenția ultimei copii bune.
- Director `0700 root:root`; arhive și stări `0600`. Dumpul și arhivele manuale/de deploy nu sunt șterse de retenția periodică.
- Monitorizare la două minute: backend UP, catalog public JSON valid, backup verificat mai recent de 26 de ore, dimensiune/SHA-256 și job eligibil de email mai vechi de cinci minute. Un backup eșuat sau întrerupt apare în starea locală.
- Stări: `scheduled-status.json`, `health-status.json`, `operations-installation.json`; numai coduri fixe și agregate, fără destinatari, payloaduri, parole sau răspunsuri SQL/provider.

Sonda publică face un GET anonim cu user-agent explicit. Nu încearcă autentificări și nu trimite emailuri de test. Health rulează cu accesul la `/etc/gtshop` blocat. Un exit nenul este vizibil în systemd/journal; această configurație **nu notifică automat operatorul**.

## Verificări izolate

Python 3.12 sau mai nou, Docker, GnuPG și systemd sunt necesare. Nu există dependențe Python externe. Comenzile folosesc numai date sintetice:

```bash
image=$(python3 -B -c 'import sys; sys.path.insert(0,"deploy/ops"); import operations; print(operations.IMAGE)')
docker pull "$image"
REWARDHUB_OPS_INTEGRATION=1 python3 -B -m unittest discover -s deploy/ops -p 'test_*.py' -v
sudo python3 -B deploy/ops/check_service.py
systemd-analyze verify deploy/ops/gtshop-*.service deploy/ops/gtshop-*.timer
```

Repetiția systemd copiază numai codul testelor într-un director temporar din `/run`, folosește restricțiile unităților verificate și verifică schimbarea UID prin PAM. Creează unități tranzitorii și containere etichetate cu un identificator unic, pe care le elimină. Nu citește configurația privată, baza aplicației sau backupurile reale. CI execută aceeași repetiție în jobul `Operations recovery checks`, alături de Java 21/25 și Gitleaks.

## Instalare după CI verde

Proprietarul face push. Din contul `micu`, în checkoutul curat `main`, după terminarea workflow-ului:

```bash
sudo python3 -B deploy/ops/install.py ID_RULARE_CI
```

Instalatorul verifică prin `gh api` repository-ul, workflow-ul, ramura, SHA-ul exact, starea finală și succesul tuturor celor patru joburi necesare. Respinge CI de PR, SHA vechi, joburi sărite, anulate sau eșuate și surse locale modificate. Înainte de acest control face numai citiri. Copiază fișierele direct din obiectele Git ale commitului validat.

După control, instalează scriptul și cele patru unități, păstrează cheia existentă sau creează `/etc/gtshop/backup-passphrase` cu `0400 root:root`, rulează prima restaurare verificată și health, apoi activează timerele. Cheia nu este afișată. Nu repornește `gtshop`, nu schimbă JAR-ul, schema sau cheile JWT/MFA. Dacă prima verificare eșuează, instalarea se oprește înainte de activarea noilor timere; consultă jurnalul local.

Păstrează **separat de VPS**, într-un seif administrat de operator, cheia de decriptare și o copie criptată verificată. Scriptul nu exportă cheia și nu configurează destinații externe. Pierderea VPS-ului împreună cu cheia face arhivele locale inutilizabile. Nu roti cheia fără o procedură care păstrează accesul la arhivele deja create.

Pentru publicările ulterioare ale aplicației, oprește timerul de backup și așteaptă terminarea serviciului înainte de schimbarea bazei/release-ului; reactivează timerul după verificare. Nu actualiza scriptul automatizării în timpul unui backup. Folosește serviciul pentru execuții manuale:

```bash
sudo systemctl start gtshop-backup.service
sudo systemctl start gtshop-health.service
sudo systemctl list-timers gtshop-backup.timer gtshop-health.timer
sudo journalctl -u gtshop-backup.service -u gtshop-health.service --since today --no-pager
```

## Restaurare și incidente

1. Identifică ultima arhivă verificată din starea privată și compară SHA-256 cu evidența păstrată separat. Lucrează ca root într-un director temporar `0700`, cu `umask 077`. Decriptează prin GPG loopback cu cheia citită din descriptor; nu pune valoarea în argumente, environment, chat sau jurnal.
2. Verifică manifestul și SHA-256 ale tuturor intrărilor. Acceptă numai fișiere relative obișnuite, fără duplicate, linkuri, căi absolute sau `..`; nu extrage o arhivă necunoscută direct peste `/`. Funcțiile `crypt`, `check_archive` și `restore` din script pot repeta verificarea într-un mediu izolat.
3. Restaurează întâi într-un PostgreSQL separat, fără rețea. Compară coloanele și amprentele cu manifestul. Testele funcționale folosesc o altă bază, exclusiv sintetică. Nu conecta aplicația la copia cu date reale pentru teste.
4. Pentru recuperarea serviciului, păstrează mentenanța. Reconstituie separat PostgreSQL 18, rolul aplicației cu privilegiile potrivite, TLS și protecția originii nginx. Restaurează fișierele/configurația verificate și dumpul într-o bază nouă; păstrează livrarea emailurilor oprită până la verificarea cozii și decizia operatorului. Secretele JWT/MFA trebuie recuperate consecvent cu datele criptate.
5. Verifică schema, integritatea, health și accesul public înainte de redeschidere. Stabilește efectul revenirii asupra comenzilor și sesiunilor. După reluarea scrierilor, nu restaura automat un dump mai vechi peste activitate nouă. La compromitere, păstrează probele și decide separat revocarea sesiunilor/tokenurilor, rotirea credentialelor și comunicările necesare.

Un eșec de backup nu justifică restaurarea automată a bazei live. Pentru `LAST_BACKUP_FAILED`, `BACKUP_INTERRUPTED` sau backup vechi, verifică spațiul, Docker, cheia și jurnalul; repară cauza și repetă serviciul. Pentru `IDENTITY_MAIL_QUEUE_STALE`, urmează runbookul Resend din [operarea aplicației](../README.md), fără a afișa conținutul cozii.

Rămân neconfirmate copia externă, păstrarea cheii în afara VPS-ului și alertele către operator. Codul unui backup general al VPS-ului a fost găsit, dar programul și o execuție recentă reușită nu au fost demonstrate. Nu îl considera control activ pentru RewardHub fără aceste dovezi. Un monitor pe același VPS nu detectează propria dispariție. RPO/RTO și MTTD nu sunt măsurate; intervalele timerelor sunt configurații, nu garanții de recuperare.
