#!/usr/bin/env python3
"""Backupuri RewardHub: snapshot comun, criptare, restaurare izolata si publicare atomica."""
from __future__ import annotations

import argparse
import contextlib
import dataclasses
import datetime as dt
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
import tempfile
import time
import urllib.request
import uuid

UTC = dt.timezone.utc
# Official postgres:18.6-alpine, pinned so a scheduled restore cannot fetch new code.
IMAGE = "postgres@sha256:123b17998ccaf47e53b502e8c6a1e79afd8f579c6f3eec83c563da026f957395"
PREFIX = "scheduled-"
PATTERN = re.compile(r"scheduled-\d{8}T\d{12}Z\.tar\.gpg\Z")
MAX_ARCHIVE_BYTES = 2 * 1024**3
ALERT_FROM = "RewardHub Ops <noreply@micutu.com>"
ALERT_COOLDOWN_SECONDS = 6 * 3600
# Two consecutive failures (about four minutes) before paging, so a single slow probe does not alert.
ALERT_AFTER_FAILURES = 2
RECIPIENT = re.compile(r"[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,180}\.[A-Za-z]{2,24}\Z")
# Same order-independent invariant as AdminDashboardService.LEDGER_DISCREPANCIES_SQL.
LEDGER_SQL = """
    WITH ends AS (
        SELECT user_id, balance_after AS v FROM point_transactions
        EXCEPT ALL
        SELECT user_id, balance_after - amount FROM point_transactions
    ), chain AS (
        SELECT user_id, count(*) AS ends, min(v) AS last_balance FROM ends GROUP BY user_id
    )
    SELECT count(*) FROM users u LEFT JOIN chain c ON c.user_id = u.id
    WHERE EXISTS (SELECT 1 FROM point_transactions t WHERE t.user_id = u.id)
      AND (coalesce(c.ends, 0) > 1
           OR (c.ends = 1 AND u.activity_points <> c.last_balance)
           OR (c.ends IS NULL AND NOT EXISTS (SELECT 1 FROM point_transactions t
                                              WHERE t.user_id = u.id AND t.balance_after = u.activity_points)))
"""


class OpsError(Exception):
    """Numai coduri fixe: nu propagam stderr SQL, destinatari sau credentiale."""


def now() -> dt.datetime:
    return dt.datetime.now(UTC)


def iso() -> str:
    return now().isoformat()


def run(args, *, data=None, output=None, timeout=180, pass_fds=()):
    try:
        result = subprocess.run(args, input=data, stdout=output or subprocess.PIPE,
                                stderr=subprocess.PIPE, timeout=timeout, pass_fds=pass_fds)
    except (OSError, subprocess.TimeoutExpired):
        raise OpsError("COMMAND_UNAVAILABLE_OR_TIMEOUT") from None
    if result.returncode:
        raise OpsError("COMMAND_FAILED")
    return result.stdout


def sha(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def sync_directory(path: Path):
    descriptor = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def atomic_json(path: Path, data: dict):
    temp = path.with_name(path.name + ".next")
    if path.is_symlink() or temp.is_symlink():
        raise OpsError("UNSAFE_STATUS_PATH")
    with temp.open("w") as stream:
        json.dump(data, stream, indent=2)
        stream.write("\n")
        stream.flush()
        os.fsync(stream.fileno())
    temp.chmod(0o600)
    temp.replace(path)
    sync_directory(path.parent)


def read_json(path: Path) -> dict:
    try:
        value = json.loads(path.read_text())
        return value if isinstance(value, dict) else {}
    except (OSError, ValueError):
        return {}


def identifier(value: str) -> str:
    return '"' + value.replace('"', '""') + '"'


def cleanup_restore(directory: Path):
    # Keep the ID outside RuntimeDirectory so it survives a Docker daemon outage.
    cid = directory / ".restore.cid"
    if cid.is_symlink():
        raise OpsError("UNSAFE_RESTORE_ID")
    if not cid.exists():
        return
    container = cid.read_text().strip()
    if not re.fullmatch(r"[a-f0-9]{64}", container):
        raise OpsError("INVALID_RESTORE_ID")
    value = json.loads(run(["docker", "inspect", container]))[0]
    if (value["Config"].get("Labels", {}).get("project") != "rewardhub-restore-check"
            or value["HostConfig"]["NetworkMode"] != "none"):
        raise OpsError("UNSAFE_RESTORE_CONTAINER")
    run(["docker", "rm", "-f", "-v", container])
    cid.unlink()


def alert_opener() -> urllib.request.OpenerDirector:
    """HTTPS only, errors raise, and redirects are not followed (no HTTPRedirectHandler)."""
    opener = urllib.request.OpenerDirector()
    for handler in (urllib.request.HTTPSHandler(), urllib.request.HTTPDefaultErrorHandler(), urllib.request.HTTPErrorProcessor()):
        opener.add_handler(handler)
    return opener


class Psql:
    """O sesiune persistenta pastreaza snapshotul exportat deschis pe durata dumpului."""
    def __init__(self, command: list[str]):
        self.process = subprocess.Popen(command + ["-X", "-qAt", "-v", "ON_ERROR_STOP=1"],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.DEVNULL, text=True)

    def query(self, sql: str) -> str:
        marker = "end_" + uuid.uuid4().hex
        try:
            self.process.stdin.write(sql.rstrip(";\n") + ";\nSELECT '" + marker + "';\n")
            self.process.stdin.flush()
            lines = []
            for line in self.process.stdout:
                value = line.rstrip("\n")
                if value == marker:
                    return "\n".join(lines)
                lines.append(value)
        except (BrokenPipeError, OSError):
            pass
        raise OpsError("DATABASE_QUERY_FAILED")

    def close(self):
        if self.process.poll() is None:
            with contextlib.suppress(BrokenPipeError, OSError):
                self.process.stdin.write("ROLLBACK;\n\\q\n")
                self.process.stdin.flush()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()
        self.process.stdin.close()
        self.process.stdout.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


def inventory(database: Psql) -> dict:
    rows = json.loads(database.query("""
        SELECT coalesce(json_agg(t),'[]') FROM (
          SELECT c.table_name,json_agg(c.column_name ORDER BY c.ordinal_position) AS columns
          FROM information_schema.columns c JOIN information_schema.tables t
            ON c.table_schema=t.table_schema AND c.table_name=t.table_name
          WHERE c.table_schema='public' AND t.table_type='BASE TABLE'
          GROUP BY c.table_name ORDER BY c.table_name
        ) t
    """))
    return {row["table_name"]: row["columns"] for row in rows}


def fingerprints(database: Psql, columns: dict) -> dict:
    result = {}
    for table, names in columns.items():
        fields = ",".join(identifier(name) for name in names)
        value = database.query("SELECT count(*),encode(sha256(convert_to(coalesce(string_agg(h,'' ORDER BY h),''),'UTF8')),'hex') "
                               "FROM (SELECT encode(sha256(convert_to(row_to_json(t)::text,'UTF8')),'hex') h FROM (SELECT " + fields +
                               " FROM public." + identifier(table) + ")t)s")
        count, digest = value.split("|")
        result[table] = {"count": int(count), "digest": digest}
    return result


@dataclasses.dataclass
class Settings:
    backup: Path
    release: Path
    key: Path
    work: Path
    files: dict[str, Path]
    psql: list[str]
    dump: list[str]
    isolated: bool = False
    retention: int = 7
    backend_url: str = "http://127.0.0.1:8087/RewardHub/actuator/health"
    public_url: str = "https://shop.micutu.com/RewardHub/api/rewards"
    alert_key: Path | None = None
    alert_to: Path | None = None
    alert_url: str = "https://api.resend.com/emails"

    def validate(self, *, require_key=True):
        for path in (self.backup, self.work) + ((self.key,) if require_key else ()):
            if path.is_symlink():
                raise OpsError("UNSAFE_PATH")
        if not self.backup.is_dir() or self.backup.stat().st_mode & 0o077:
            raise OpsError("UNSAFE_BACKUP_DIRECTORY")
        if require_key:
            if not self.key.is_file() or self.key.stat().st_mode & 0o077:
                raise OpsError("UNSAFE_KEY_FILE")
            if len(self.key.read_bytes().strip()) < 32:
                raise OpsError("BACKUP_KEY_TOO_SHORT")
        if self.work.exists() and (not self.work.is_dir() or self.work.stat().st_mode & 0o077):
            raise OpsError("UNSAFE_WORK_DIRECTORY")
        if not 2 <= self.retention <= 30:
            raise OpsError("INVALID_RETENTION")
        if not self.isolated:
            if os.geteuid() != 0 or self.backup != Path("/var/backups/gtshop"):
                raise OpsError("PRODUCTION_PATH_REQUIRED")
            for path in (self.backup,) + ((self.key,) if require_key else ()):
                if path.stat().st_uid != 0:
                    raise OpsError("ROOT_OWNERSHIP_REQUIRED")


class Operations:
    def __init__(self, settings: Settings):
        self.settings = settings
        settings.validate(require_key=False)

    @contextlib.contextmanager
    def lock(self, filename=".operations.lock"):
        path = self.settings.backup / filename
        if path.is_symlink():
            raise OpsError("UNSAFE_LOCK_FILE")
        with path.open("a") as lock:
            path.chmod(0o600)
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise OpsError("OPERATIONS_ALREADY_RUNNING") from None
            yield

    def inputs(self) -> dict[str, Path]:
        result = dict(self.settings.files)
        for path in [self.settings.release, *self.settings.release.rglob("*")]:
            if path.is_symlink():
                raise OpsError("SYMLINK_IN_RELEASE")
            if path.is_file():
                result["release/" + str(path.relative_to(self.settings.release))] = path
        for name, path in result.items():
            parts = Path(name).parts
            if name.startswith("/") or ".." in parts or path.is_symlink() or not path.is_file():
                raise OpsError("UNSAFE_ARCHIVE_INPUT")
            if path.samefile(self.settings.key) or Path(name).name == "backup-passphrase":
                raise OpsError("ENCRYPTION_KEY_IN_ARCHIVE")
        return result

    def crypt(self, source: Path, target: Path, home: Path, decrypt=False):
        home.mkdir(mode=0o700, exist_ok=True)
        with self.settings.key.open("rb") as key:
            args = ["gpg", "--no-options", "--homedir", str(home), "--batch", "--yes",
                    "--no-symkey-cache", "--pinentry-mode", "loopback", "--passphrase-fd", str(key.fileno()),
                    "--output", str(target)]
            args += (["--decrypt"] if decrypt else ["--cipher-algo", "AES256", "--s2k-digest-algo", "SHA512",
                                                   "--compress-algo", "none", "--symmetric"])
            try:
                run(args + [str(source)], pass_fds=(key.fileno(),), timeout=180)
            except OpsError:
                raise OpsError("DECRYPTION_FAILED" if decrypt else "ENCRYPTION_FAILED") from None
        target.chmod(0o600)

    def check_archive(self, archive: Path, expected: dict, directory: Path) -> Path:
        dump = directory / "restored.dump"
        with tarfile.open(archive, "r:") as bundle:
            members = bundle.getmembers()
            names = [member.name for member in members]
            if len(names) != len(set(names)) or set(names) != set(expected) | {"manifest.json"}:
                raise OpsError("ARCHIVE_MEMBER_MISMATCH")
            if any(not member.isfile() or member.size > MAX_ARCHIVE_BYTES for member in members):
                raise OpsError("UNSAFE_ARCHIVE_MEMBER")
            if any(member.name.startswith("/") or ".." in Path(member.name).parts for member in members):
                raise OpsError("UNSAFE_ARCHIVE_MEMBER")
            if sum(member.size for member in members) > MAX_ARCHIVE_BYTES:
                raise OpsError("ARCHIVE_TOO_LARGE")
            manifest_member = bundle.getmember("manifest.json")
            if manifest_member.size > 2 * 1024**2:
                raise OpsError("MANIFEST_TOO_LARGE")
            manifest = json.load(bundle.extractfile(manifest_member))
            if manifest.get("files") != expected:
                raise OpsError("MANIFEST_MISMATCH")
            for member in members:
                if member.name == "manifest.json":
                    continue
                digest = hashlib.sha256()
                with bundle.extractfile(member) as stream:
                    with dump.open("wb") if member.name == "database.dump" else contextlib.nullcontext() as out:
                        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                            digest.update(chunk)
                            if out is not None:
                                out.write(chunk)
                if digest.hexdigest() != expected[member.name]:
                    raise OpsError("ARCHIVE_HASH_MISMATCH")
        if not dump.is_file():
            raise OpsError("DATABASE_DUMP_MISSING")
        dump.chmod(0o600)
        return dump

    def restore(self, dump: Path, manifest: dict):
        # Fara retea, mounturi de gazda sau date/credentiale ale altor aplicatii.
        cid = self.settings.backup / ".restore.cid"
        cleanup_restore(self.settings.backup)
        try:
            labels = (["--label", "rewardhub.test-run=" + os.environ.get("REWARDHUB_OPS_TEST_RUN", uuid.uuid4().hex)]
                      if self.settings.isolated else [])
            container = run(["docker", "run", "--pull=never", "-d", "--network", "none", "--cidfile", str(cid),
                         "--label", "project=rewardhub-restore-check", "--user", "postgres",
                         "--cap-drop=ALL", "--security-opt=no-new-privileges", "--memory=512m", "--memory-swap=512m", "--cpus=1",
                         "--read-only", "--log-driver=none",
                         "--tmpfs", "/var/lib/postgresql:rw,noexec,nosuid,nodev,size=384m,uid=70,gid=70,mode=0700",
                         "--tmpfs", "/var/run/postgresql:rw,noexec,nosuid,nodev,size=8m,uid=70,gid=70,mode=0770",
                         "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=16m,mode=1777",
                         "--pids-limit=128", "-e", "POSTGRES_PASSWORD=isolated-restore-check", *labels, IMAGE,
                         "-c", "shared_buffers=32MB", "-c", "max_connections=10"]).decode().strip()
            ready = False
            for _ in range(60):
                result = subprocess.run(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
                if result.returncode == 0:
                    ready = True
                    break
                time.sleep(0.5)
            if not ready:
                raise OpsError("RESTORE_DATABASE_NOT_READY")
            run(["docker", "exec", container, "createdb", "-U", "postgres", "restore_check"])
            with dump.open("rb") as source:
                result = subprocess.run(["docker", "exec", "-i", container, "pg_restore", "-U", "postgres",
                                         "--exit-on-error", "--no-owner", "--no-acl", "-d", "restore_check"],
                                        stdin=source, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)
            if result.returncode:
                raise OpsError("ISOLATED_RESTORE_FAILED")
            with Psql(["docker", "exec", "-i", container, "psql", "-U", "postgres", "-d", "restore_check"]) as database:
                database.query("SET TIME ZONE 'UTC'")
                if inventory(database) != manifest["columns"] or fingerprints(database, manifest["columns"]) != manifest["tables"]:
                    raise OpsError("RESTORED_DATA_MISMATCH")
        finally:
            cleanup_restore(self.settings.backup)

    def cleanup(self):
        with self.lock():
            try:
                cleanup_restore(self.settings.backup)
            finally:
                pending = self.settings.backup / ".scheduled-pending.gpg"
                if pending.is_symlink():
                    raise OpsError("UNSAFE_PENDING_FILE")
                pending.unlink(missing_ok=True)
                status_path = self.settings.backup / "scheduled-status.json"
                status = read_json(status_path)
                if status.get("lastAttempt", {}).get("outcome") == "running":
                    status["lastAttempt"].update(outcome="failure", code="BACKUP_INTERRUPTED")
                    atomic_json(status_path, status)

    def backup(self) -> dict:
        self.settings.validate()
        with self.lock():
            state_path = self.settings.backup / "scheduled-status.json"
            state = read_json(state_path)
            started = iso()
            cipher = self.settings.backup / ".scheduled-pending.gpg"
            if cipher.is_symlink():
                raise OpsError("UNSAFE_PENDING_FILE")
            try:
                state["lastAttempt"] = {"startedAt": started, "outcome": "running"}
                atomic_json(state_path, state)
                cleanup_restore(self.settings.backup)
                self.settings.work.mkdir(mode=0o700, parents=True, exist_ok=True)
                with tempfile.TemporaryDirectory(prefix="gtshop-backup-", dir=self.settings.work) as temp:
                    directory = Path(temp)
                    home = directory / "gnupg"
                    try:
                        inputs = self.inputs()
                        before = {name: sha(path) for name, path in inputs.items()}
                        with Psql(self.settings.psql) as database:
                            database.query("SET statement_timeout='30s'; SET lock_timeout='5s'; SET idle_in_transaction_session_timeout='180s'; SET TIME ZONE 'UTC'; BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY")
                            snapshot = database.query("SELECT pg_export_snapshot()")
                            if not re.fullmatch(r"[A-Fa-f0-9-]+", snapshot):
                                raise OpsError("INVALID_DATABASE_SNAPSHOT")
                            columns = inventory(database)
                            tables = fingerprints(database, columns)
                            schema = database.query("SELECT max(version::int) FROM flyway_schema_history WHERE success")
                            dump = directory / "database.dump"
                            with dump.open("wb") as out:
                                run(self.settings.dump + ["--format=custom", "--no-owner", "--no-acl", "--snapshot=" + snapshot], output=out, timeout=120)
                            database.query("COMMIT")
                        inputs["database.dump"] = dump
                        hashes = {name: sha(path) for name, path in inputs.items()}
                        manifest = {"createdAt": started, "schemaVersion": int(schema), "columns": columns,
                                    "tables": tables, "files": hashes, "format": "rewardhub-backup-v1"}
                        manifest_path = directory / "manifest.json"
                        manifest_path.write_text(json.dumps(manifest))
                        archive = directory / "bundle.tar"
                        with tarfile.open(archive, "w:") as bundle:
                            for name, path in inputs.items():
                                bundle.add(path, arcname=name, recursive=False)
                            bundle.add(manifest_path, arcname="manifest.json", recursive=False)
                        if archive.stat().st_size > MAX_ARCHIVE_BYTES:
                            raise OpsError("ARCHIVE_TOO_LARGE")
                        if self.inputs() != {name: path for name, path in inputs.items() if name != "database.dump"}:
                            raise OpsError("BACKUP_INPUTS_CHANGED")
                        if any(sha(inputs[name]) != digest for name, digest in before.items()):
                            raise OpsError("BACKUP_INPUTS_CHANGED")
                        self.crypt(archive, cipher, home)
                        decrypted = directory / "verified.tar"
                        self.crypt(cipher, decrypted, home, decrypt=True)
                        verified_dump = self.check_archive(decrypted, hashes, directory)
                        self.restore(verified_dump, manifest)
                        filename = PREFIX + now().strftime("%Y%m%dT%H%M%S%fZ") + ".tar.gpg"
                        success = {"createdAt": started, "verifiedAt": iso(), "filename": filename,
                                   "sha256": sha(cipher), "bytes": cipher.stat().st_size,
                                   "tables": len(tables), "schemaVersion": int(schema), "restoredWithoutNetwork": True}
                        with cipher.open("rb") as stream:
                            os.fsync(stream.fileno())
                        cipher.replace(self.settings.backup / filename)
                        sync_directory(self.settings.backup)
                        state.update(lastSuccess=success, lastAttempt={"startedAt": started, "outcome": "success"})
                        atomic_json(state_path, state)
                        self.prune()
                        return success
                    finally:
                        if home.exists():
                            subprocess.run(["gpgconf", "--homedir", str(home), "--kill", "gpg-agent"],
                                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10)
            except Exception as error:
                state["lastAttempt"] = {"startedAt": started, "outcome": "failure",
                                        "code": str(error) if isinstance(error, OpsError) else "BACKUP_FAILED"}
                atomic_json(state_path, state)
                raise OpsError(state["lastAttempt"]["code"]) from None
            finally:
                cipher.unlink(missing_ok=True)

    def prune(self):
        # Nu atingem dumpul de deploy, arhivele proprietarului sau nume necunoscute.
        files = sorted((p for p in self.settings.backup.iterdir() if PATTERN.fullmatch(p.name) and p.is_file() and not p.is_symlink()),
                       key=lambda p: p.name, reverse=True)
        for path in files[self.settings.retention:]:
            path.unlink()

    def health(self, *, probes=True) -> dict:
        codes = []
        status = read_json(self.settings.backup / "scheduled-status.json")
        success = status.get("lastSuccess", {})
        if status.get("lastAttempt", {}).get("outcome") == "failure":
            codes.append("LAST_BACKUP_FAILED")
        if status.get("lastAttempt", {}).get("outcome") == "running":
            try:
                if (now() - dt.datetime.fromisoformat(status["lastAttempt"]["startedAt"])).total_seconds() > 20 * 60:
                    codes.append("BACKUP_INTERRUPTED")
            except (KeyError, ValueError, TypeError):
                codes.append("VERIFIED_BACKUP_STATUS_INVALID")
        filename = success.get("filename", "")
        artifact = self.settings.backup / filename
        if not PATTERN.fullmatch(filename) or artifact.is_symlink() or not artifact.is_file():
            codes.append("VERIFIED_BACKUP_MISSING")
        else:
            try:
                age = (now() - dt.datetime.fromisoformat(success["verifiedAt"])).total_seconds()
                if age < -300 or age > 26 * 3600:
                    codes.append("VERIFIED_BACKUP_STALE")
                if artifact.stat().st_size != success["bytes"]:
                    codes.append("VERIFIED_BACKUP_SIZE_MISMATCH")
                elif sha(artifact) != success["sha256"]:
                    codes.append("VERIFIED_BACKUP_HASH_MISMATCH")
            except (KeyError, ValueError, TypeError):
                codes.append("VERIFIED_BACKUP_STATUS_INVALID")
        if probes:
            for name, url in (("BACKEND", self.settings.backend_url), ("PUBLIC_API", self.settings.public_url)):
                try:
                    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (compatible; RewardHubHealth/1.0)"})
                    with urllib.request.urlopen(request, timeout=8) as response:
                        payload = json.loads(response.read(2 * 1024**2))
                        valid = isinstance(payload, dict) and (payload.get("status") == "UP" if name == "BACKEND"
                                                              else isinstance(payload.get("rewards"), list))
                        if response.status != 200 or not valid:
                            codes.append(name + "_UNAVAILABLE")
                except (OSError, ValueError):
                    codes.append(name + "_UNAVAILABLE")
            try:
                with Psql(self.settings.psql) as database:
                    database.query("SET statement_timeout='5s'; SET default_transaction_read_only=on")
                    value = database.query("SELECT count(*),coalesce(extract(epoch FROM now()-min(created_at)),0)::bigint FROM auth_email_jobs WHERE expires_at>now()")
                    count, age = map(int, value.split("|"))
                    if count and age > 300:
                        codes.append("IDENTITY_MAIL_QUEUE_STALE")
                    try:
                        if int(database.query(LEDGER_SQL)) > 0:
                            codes.append("AP_LEDGER_MISMATCH")
                    except ValueError:
                        codes.append("AP_LEDGER_CHECK_FAILED")
            except (OpsError, ValueError):
                codes.append("DATABASE_UNAVAILABLE")
        previous = read_json(self.settings.backup / "health-status.json")
        failures = previous.get("consecutiveFailures", 0) + 1 if codes else 0
        result = {"checkedAt": iso(), "ok": not codes, "codes": codes, "consecutiveFailures": failures}
        atomic_json(self.settings.backup / "health-status.json", result)
        result["alert"] = self.alert(result)
        atomic_json(self.settings.backup / "health-status.json", result)
        return result

    # ------------------------------------------------------------------ alerts

    def alert_config(self):
        """Recipient and key come from systemd credentials; an empty recipient file disables alerts."""
        paths = (self.settings.alert_key, self.settings.alert_to)
        if any(path is None or path.is_symlink() or not path.is_file() for path in paths):
            return None
        recipient = self.settings.alert_to.read_text(errors="strict").strip()
        key = self.settings.alert_key.read_text(errors="strict").strip()
        if not recipient:
            return None
        if not RECIPIENT.fullmatch(recipient) or not re.fullmatch(r"[A-Za-z0-9_\-]{16,200}", key):
            raise OpsError("ALERT_CONFIGURATION_INVALID")
        return recipient, key

    def send(self, recipient: str, key: str, subject: str, text: str):
        if not self.settings.alert_url.startswith("https://"):
            raise OpsError("ALERT_URL_NOT_HTTPS")
        body = json.dumps({"from": ALERT_FROM, "to": [recipient], "subject": subject, "text": text}).encode()
        request = urllib.request.Request(self.settings.alert_url, data=body, method="POST", headers={
            "Authorization": "Bearer " + key, "Content-Type": "application/json",
            "User-Agent": "RewardHubOps/1.0", "Idempotency-Key": "rewardhub-ops-" + hashlib.sha256(
                (subject + text).encode()).hexdigest()[:48]})
        # No redirect handler: the bearer token must never be replayed to another origin.
        try:
            with alert_opener().open(request, timeout=8) as response:
                if not 200 <= response.status < 300:
                    raise OpsError("ALERT_DELIVERY_FAILED")
        except (OSError, ValueError):
            raise OpsError("ALERT_DELIVERY_FAILED") from None

    def alert(self, result: dict) -> str:
        """Deduplicated incident/recovery mail: one per code per cooldown, one recovery after an incident."""
        state_path = self.settings.backup / "alert-state.json"
        state = read_json(state_path)
        notified = state.get("notified", {})
        if not isinstance(notified, dict):
            return "ALERT_STATE_INVALID"
        notified = {code: when for code, when in notified.items() if isinstance(when, str)}
        try:
            config = self.alert_config()
        except (OSError, UnicodeError, OpsError):
            return "ALERT_CONFIGURATION_INVALID"
        if config is None:
            return "disabled"
        current = now()
        # Persist the exact payload before contacting Resend so an ambiguous timeout
        # can be retried with the same idempotency key.
        pending = state.get("pending")
        if pending is not None:
            if (not isinstance(pending, dict) or not isinstance(pending.get("subject"), str)
                    or not isinstance(pending.get("text"), str) or not isinstance(pending.get("codes"), list)
                    or not all(isinstance(code, str) for code in pending["codes"])):
                return "ALERT_STATE_INVALID"
        elif result["ok"]:
            if not notified:
                return "idle"
            text = ("RewardHub health checks pass again.\n\nRecovered codes: " + ", ".join(sorted(notified))
                    + "\nChecked at: " + result["checkedAt"] + "\n")
            subject = "[RewardHub] Recovered"
            pending = {"subject": subject, "text": text, "codes": []}
        else:
            if result["consecutiveFailures"] < ALERT_AFTER_FAILURES:
                return "waiting"
            due = []
            for code in result["codes"]:
                try:
                    last = dt.datetime.fromisoformat(notified[code])
                    if (current - last).total_seconds() < ALERT_COOLDOWN_SECONDS:
                        continue
                except (KeyError, ValueError, TypeError):
                    pass
                due.append(code)
            if not due:
                return "deduplicated"
            text = ("RewardHub health checks are failing.\n\nCodes: " + ", ".join(result["codes"])
                    + "\nConsecutive failed checks: " + str(result["consecutiveFailures"])
                    + "\nChecked at: " + result["checkedAt"]
                    + "\n\nRunbook: deploy/ops/README.md. Inspect with: sudo journalctl -u gtshop-health.service --since -1h\n")
            subject = "[RewardHub] Incident: " + ", ".join(due)
            pending = {"subject": subject, "text": text, "codes": due}
        atomic_json(state_path, {"notified": notified, "pending": pending})
        recipient, key = config
        try:
            self.send(recipient, key, pending["subject"], pending["text"])
        except OpsError as error:
            return str(error)
        sent_at = iso()
        if pending["codes"]:
            notified.update({code: sent_at for code in pending["codes"]})
        else:
            notified.clear()
        atomic_json(state_path, {"notified": notified, "lastSentAt": sent_at, "lastSubject": pending["subject"]})
        return "sent"


def production_settings() -> Settings:
    release = Path("/opt/gtshop/releases/rewardhub-20261111T023316Z-930f404")
    paths = ["/etc/gtshop/app.env", "/etc/gtshop/resend-api-key", "/etc/systemd/system/gtshop.service",
             "/etc/nginx/sites-available/gtshop", "/etc/nginx/snippets/rewardhub-site.conf",
             "/etc/nginx/conf.d/rewardhub-http.conf"]
    paths += [str(p) for p in Path("/etc/systemd/system/gtshop.service.d").glob("*.conf")]
    paths += ["/usr/local/libexec/gtshop/operations.py"]
    paths += [str(p) for p in Path("/etc/systemd/system").glob("gtshop-backup.*")]
    paths += [str(p) for p in Path("/etc/systemd/system").glob("gtshop-health.*")]
    files = {"config/" + path.lstrip("/"): Path(path) for path in paths}
    files["metadata/operations-installation.json"] = Path("/var/backups/gtshop/operations-installation.json")
    key = Path(os.environ.get("CREDENTIALS_DIRECTORY", "/etc/gtshop")) / "backup-passphrase"
    credentials = os.environ.get("CREDENTIALS_DIRECTORY")
    alert_key = Path(credentials) / "ops-resend-key" if credentials else None
    alert_to = Path(credentials) / "ops-alert-to" if credentials else None
    return Settings(Path("/var/backups/gtshop"), release, key, Path("/run/gtshop-operations"), files,
                    ["runuser", "-u", "postgres", "--", "psql", "-d", "gtshop"],
                    ["runuser", "-u", "postgres", "--", "pg_dump", "-d", "gtshop"],
                    alert_key=alert_key, alert_to=alert_to)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("backup", "health", "cleanup"))
    args = parser.parse_args()
    try:
        if args.action == "cleanup":
            Operations(production_settings()).cleanup()
            return 0
        if args.action == "backup" and not os.environ.get("INVOCATION_ID"):
            raise OpsError("START_BACKUP_WITH_SYSTEMCTL")
        operations = Operations(production_settings())
        if args.action == "backup":
            result = operations.backup()
        else:
            with operations.lock(".health.lock"):
                result = operations.health()
        print(json.dumps(result))
        return 0 if args.action == "backup" or result["ok"] else 1
    except Exception as error:
        print(json.dumps({"ok": False, "code": str(error) if isinstance(error, OpsError) else "OPERATIONS_FAILED"}))
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
