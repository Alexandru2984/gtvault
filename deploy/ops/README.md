# Backup și monitorizare RewardHub

Local update, 30 December 2026. The operations scripts now include AP ledger monitoring and optional email alerts through the existing Resend integration. Production activation requires the owner's push, green CI for the exact revision and installation. Off-site backup delivery remains outside this automation.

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
- Checks run every two minutes for backend availability, public JSON catalog validity, verified backup age (26 hours), backup size and SHA-256, eligible identity email jobs older than five minutes, and AP balance discrepancies. Failed or interrupted backups appear in local status.
- State files include `scheduled-status.json`, `health-status.json`, `operations-installation.json` and `alert-state.json`. Alert state contains fixed failure codes, timestamps and the redacted incident message needed for retries. Recipient addresses, API keys, raw SQL output and provider responses are excluded.

The public probe performs an anonymous GET. Health runs with access to `/etc/gtshop` blocked and uses systemd credentials for the Resend key and optional alert recipient. A failed health check produces a nonzero exit status and a redacted JSON result in the journal.

## AP ledger monitoring and alert delivery

The read-only PostgreSQL check uses the same order-independent balance-end invariant as the admin dashboard (`AP_LEDGER_MISMATCH`). It allows legacy opening balances and equal transaction timestamps. Balances with no recorded transactions are reported separately in the admin API. The query has a five-second statement timeout. This check can detect inconsistent endpoints and multiple unmatched balance ends, with the limitation that balanced disconnected cycles can evade the invariant.

Alerts are disabled until the operator configures a recipient. After two consecutive failed checks, the monitor sends one incident email containing failure codes to the configured address. Each code has a six-hour reminder cooldown. When all checks pass, the monitor sends a recovery message for previously reported incidents. The private state persists the exact pending message before delivery so retries reuse the same Resend idempotency key. A dedicated health lock serializes updates.

The HTTPS transport uses `RewardHub Ops <noreply@micutu.com>`, an eight-second timeout and no redirects. `health-status.json` and the journal record the delivery outcome, including `ALERT_CONFIGURATION_INVALID`, `ALERT_STATE_INVALID` and `ALERT_DELIVERY_FAILED`. Failed delivery is retried on subsequent checks. A successful provider response confirms acceptance; inbox delivery is still subject to the provider.

## Verificări izolate

Python 3.12 sau mai nou, Docker, GnuPG și systemd sunt necesare. Nu există dependențe Python externe. Comenzile folosesc numai date sintetice:

```bash
image=$(python3 -B -c 'import sys; sys.path.insert(0,"deploy/ops"); import operations; print(operations.IMAGE)')
docker pull "$image"
REWARDHUB_OPS_INTEGRATION=1 python3 -B -m unittest discover -s deploy/ops -p 'test_*.py' -v
sudo python3 -B deploy/ops/check_service.py
systemd-analyze verify deploy/ops/gtshop-*.service deploy/ops/gtshop-*.timer
```

The systemd rehearsal copies the tests and synthetic credential fixtures to a temporary directory in `/run`, applies the service restrictions and verifies UID switching through PAM and credential loading. Transient services and uniquely labelled containers are cleaned up. It uses synthetic databases, backup files and mocked email delivery. CI runs the same rehearsal in `Operations recovery checks`.

## Instalare după CI verde

Proprietarul face push. Din contul `micu`, în checkoutul curat `main`, după terminarea workflow-ului:

```bash
sudo python3 -B deploy/ops/install.py ID_RULARE_CI
```

Instalatorul verifică prin `gh api` repository-ul, workflow-ul, ramura, SHA-ul exact, starea finală și succesul tuturor celor patru joburi necesare. Respinge CI de PR, SHA vechi, joburi sărite, anulate sau eșuate și surse locale modificate. Înainte de acest control face numai citiri. Copiază fișierele direct din obiectele Git ale commitului validat.

După control, instalează scriptul și cele patru unități, păstrează cheia existentă sau creează `/etc/gtshop/backup-passphrase` cu `0400 root:root`, rulează prima restaurare verificată și health, apoi activează timerele. Cheia nu este afișată. Nu repornește `gtshop`, nu schimbă JAR-ul, schema sau cheile JWT/MFA. Dacă prima verificare eșuează, instalarea se oprește înainte de activarea noilor timere; consultă jurnalul local.

The installer validates the existing root-only Resend key and creates an empty `/etc/gtshop/ops-alert-to` (0600, root-owned) if needed. To enable alerts after installation, edit the file using `sudoedit /etc/gtshop/ops-alert-to` and enter a single operator email address. An empty file disables delivery. The next health invocation loads the current files automatically. Keep the recipient in the private configuration and verify delivery through the operator's approved incident procedure.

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

For `AP_LEDGER_MISMATCH`, inspect the admin ledger integrity report and the affected transactions under controlled access. Investigate the source of the discrepancy before making any balance adjustment. For delivery errors, check the private recipient configuration, Resend availability and redacted health status.

Off-site copies, off-site decryption-key custody, production alert delivery, RPO/RTO and MTTD remain unverified. Host-wide outages require an external monitor. Timer intervals are configured schedules.
