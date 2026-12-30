#!/usr/bin/env python3
"""Install operations only after successful CI for this exact clean main commit."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess

import operations as ops

REPOSITORY = "Alexandru2984/gtvault"
JOBS = {"Java 21", "Java 25", "Git history secret scan", "Operations recovery checks"}
UNITS = ("gtshop-backup.service", "gtshop-backup.timer", "gtshop-health.service", "gtshop-health.timer")


def verify_ci(run, jobs, revision):
    if not (run.get("head_sha") == revision and run.get("head_branch") == "main"
            and run.get("repository", {}).get("full_name") == REPOSITORY
            and run.get("event") in ("push", "workflow_dispatch")
            and run.get("path") == ".github/workflows/ci.yml"
            and run.get("status") == "completed" and run.get("conclusion") == "success"):
        raise ops.OpsError("CI_RUN_NOT_GREEN_FOR_THIS_COMMIT")
    values = jobs.get("jobs", [])
    if (jobs.get("total_count") != len(values) or {job.get("name") for job in values} != JOBS
            or any(job.get("status") != "completed" or job.get("conclusion") != "success" for job in values)):
        raise ops.OpsError("REQUIRED_CI_JOBS_NOT_GREEN")


def install(content, destination, mode):
    if destination.is_symlink() or destination.with_name(destination.name + ".next").is_symlink():
        raise ops.OpsError("UNSAFE_INSTALL_PATH")
    pending = destination.with_name(destination.name + ".next")
    with pending.open("xb") as stream:
        stream.write(content)
        stream.flush()
        os.fsync(stream.fileno())
    pending.chmod(mode)
    pending.replace(destination)
    ops.sync_directory(destination.parent)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ci_run_id")
    args = parser.parse_args()
    os.umask(0o077)
    try:
        if os.geteuid() != 0 or os.environ.get("SUDO_USER") != "micu":
            raise ops.OpsError("RUN_WITH_SUDO_FROM_OWNER_ACCOUNT")
        if not re.fullmatch(r"[1-9][0-9]{0,15}", args.ci_run_id):
            raise ops.OpsError("INVALID_CI_RUN_ID")
        source = Path(__file__).resolve().parent
        repository = source.parent.parent
        owner = ["runuser", "-u", "micu", "--"]
        git = owner + ["git", "-C", str(repository)]
        revision = ops.run(git + ["rev-parse", "HEAD"]).decode().strip()
        if ops.run(git + ["status", "--porcelain"]).strip():
            raise ops.OpsError("CLEAN_WORKTREE_REQUIRED")
        if ops.run(git + ["branch", "--show-current"]).strip() != b"main":
            raise ops.OpsError("MAIN_BRANCH_REQUIRED")
        api = owner + ["gh", "api", "repos/" + REPOSITORY + "/actions/runs/" + args.ci_run_id]
        run = json.loads(ops.run(api))
        jobs = json.loads(ops.run(api[:-1] + [api[-1] + "/jobs?per_page=100"]))
        verify_ci(run, jobs, revision)
        # All checks above are read-only. No production modification before the CI gate.
        backup = Path("/var/backups/gtshop")
        if not backup.is_dir() or backup.is_symlink() or backup.stat().st_uid or backup.stat().st_mode & 0o077:
            raise ops.OpsError("PRIVATE_EXISTING_BACKUP_DIRECTORY_REQUIRED")
        active = ops.run(["systemctl", "show", "gtshop-backup.service", "--property=ActiveState", "--value"]).strip()
        if active in (b"active", b"activating", b"deactivating", b"reloading"):
            raise ops.OpsError("BACKUP_ALREADY_RUNNING")
        ops.run(["systemd-analyze", "verify", *[str(source / name) for name in UNITS]])
        ops.run(["docker", "pull", ops.IMAGE], timeout=300)
        with ops.Operations(ops.production_settings()).lock():
            if ops.run(git + ["rev-parse", "HEAD"]).decode().strip() != revision or ops.run(git + ["status", "--porcelain"]).strip():
                raise ops.OpsError("SOURCE_CHANGED_DURING_INSTALLATION")
            verified = {name: ops.run(git + ["show", revision + ":deploy/ops/" + name])
                        for name in ("operations.py", *UNITS)}
            key = Path("/etc/gtshop/backup-passphrase")
            if not key.exists():
                descriptor = os.open(key, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o400)
                with os.fdopen(descriptor, "w") as stream:
                    stream.write(secrets.token_urlsafe(48) + "\n")
                    stream.flush()
                    os.fsync(stream.fileno())
            if key.is_symlink() or not key.is_file() or key.stat().st_uid or key.stat().st_mode & 0o077 or len(key.read_bytes().strip()) < 32:
                raise ops.OpsError("PRIVATE_BACKUP_KEY_REQUIRED")
            # Health loads the recipient as a systemd credential. An empty file keeps alerts disabled until
            # the operator writes one address into it; the address is never copied into backups or logs.
            recipient = Path("/etc/gtshop/ops-alert-to")
            if not recipient.exists():
                descriptor = os.open(recipient, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
                os.close(descriptor)
            if recipient.is_symlink() or not recipient.is_file() or recipient.stat().st_uid or recipient.stat().st_mode & 0o077:
                raise ops.OpsError("PRIVATE_ALERT_RECIPIENT_FILE_REQUIRED")
            resend = Path("/etc/gtshop/resend-api-key")
            if resend.is_symlink() or not resend.is_file() or resend.stat().st_uid or resend.stat().st_mode & 0o077:
                raise ops.OpsError("PRIVATE_RESEND_KEY_REQUIRED")
            destination = Path("/usr/local/libexec/gtshop")
            destination.mkdir(mode=0o755, exist_ok=True)
            if destination.is_symlink() or destination.stat().st_uid or destination.stat().st_mode & 0o022:
                raise ops.OpsError("UNSAFE_EXECUTABLE_DIRECTORY")
            install(verified["operations.py"], destination / "operations.py", 0o644)
            for name in UNITS:
                install(verified[name], Path("/etc/systemd/system") / name, 0o644)
            evidence = {"revision": revision, "ciRunId": args.ci_run_id, "ciUrl": run["html_url"],
                        "installedAt": ops.iso(), "status": "installed"}
            ops.atomic_json(backup / "operations-installation.json", evidence)
        ops.run(["systemctl", "daemon-reload"])
        # An initial verified restore is mandatory before enabling either schedule.
        ops.run(["systemctl", "start", "gtshop-backup.service"], timeout=960)
        ops.run(["systemctl", "start", "gtshop-health.service"], timeout=60)
        ops.run(["systemctl", "enable", "--now", "gtshop-backup.timer", "gtshop-health.timer"])
        evidence.update(status="active", verifiedAt=ops.iso())
        ops.atomic_json(backup / "operations-installation.json", evidence)
        print(json.dumps({"ok": True, "revision": revision, "ciRunId": args.ci_run_id}))
        return 0
    except Exception as error:
        print(json.dumps({"ok": False, "code": str(error) if isinstance(error, ops.OpsError) else "INSTALLATION_FAILED"}))
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
