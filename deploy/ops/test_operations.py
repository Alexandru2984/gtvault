import copy
import datetime as dt
import io
import json
import os
from pathlib import Path
import secrets
import subprocess
import tarfile
import tempfile
import time
import uuid
import unittest
from unittest import mock

import operations as ops
import install as installer

ORIGINAL_SEND = ops.Operations.send


class Fixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="rewardhub-ops-test-")
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.backup = self.base / "backup"
        self.backup.mkdir(mode=0o700)
        self.release = self.base / "release"
        self.release.mkdir()
        (self.release / "backend.jar").write_bytes(b"synthetic application artifact")
        self.key = self.base / "key"
        self.key.write_text(secrets.token_hex(32))
        self.key.chmod(0o600)
        self.settings = ops.Settings(self.backup, self.release, self.key, self.base / "work", {}, [], [], isolated=True)
        self.operations = ops.Operations(self.settings)


class FilesystemTests(Fixture):
    def test_installer_publishes_bytes_atomically_without_following_pending_links(self):
        destination = self.base / "installed.py"
        installer.install(b"verified commit bytes", destination, 0o644)
        self.assertEqual(destination.read_bytes(), b"verified commit bytes")
        self.assertEqual(destination.stat().st_mode & 0o777, 0o644)
        private = self.base / "private"
        private.write_bytes(b"keep private")
        destination.with_name(destination.name + ".next").symlink_to(private)
        with self.assertRaisesRegex(ops.OpsError, "UNSAFE_INSTALL_PATH"):
            installer.install(b"replace", destination, 0o644)
        self.assertEqual(private.read_bytes(), b"keep private")
        self.assertEqual(destination.read_bytes(), b"verified commit bytes")

    def test_cleanup_does_not_touch_another_running_backup(self):
        pending = self.backup / ".scheduled-pending.gpg"
        pending.write_bytes(b"another running job")
        with self.operations.lock(), self.assertRaisesRegex(ops.OpsError, "OPERATIONS_ALREADY_RUNNING"):
            self.operations.cleanup()
        self.assertEqual(pending.read_bytes(), b"another running job")

    def test_archive_links_duplicates_and_traversal_are_rejected(self):
        private = self.base / "private"
        private.write_bytes(b"keep private")
        for kind in ("link", "duplicate", "traversal"):
            archive = self.base / (kind + ".tar")
            name = "../private" if kind == "traversal" else "database.dump"
            expected = {name: ops.sha(private)}
            with tarfile.open(archive, "w:") as bundle:
                body = json.dumps({"files": expected}).encode()
                member = tarfile.TarInfo("manifest.json")
                member.size = len(body)
                bundle.addfile(member, io.BytesIO(body))
                for _ in range(2 if kind == "duplicate" else 1):
                    member = tarfile.TarInfo(name)
                    if kind == "link":
                        member.type = tarfile.SYMTYPE
                        member.linkname = str(private)
                        bundle.addfile(member)
                    else:
                        member.size = private.stat().st_size
                        bundle.addfile(member, io.BytesIO(private.read_bytes()))
            with self.subTest(kind=kind), self.assertRaises(ops.OpsError):
                self.operations.check_archive(archive, expected, self.base)
            self.assertEqual(private.read_bytes(), b"keep private")
            self.assertFalse((self.base / "restored.dump").exists())

    def test_interrupted_backup_is_failed_and_pending_cipher_removed(self):
        status_path = self.backup / "scheduled-status.json"
        ops.atomic_json(status_path, {"lastSuccess": {"filename": "previous"}, "lastAttempt": {"outcome": "running"}})
        pending = self.backup / ".scheduled-pending.gpg"
        pending.write_bytes(b"unfinished ciphertext")
        self.operations.cleanup()
        status = ops.read_json(status_path)
        self.assertEqual(status["lastSuccess"]["filename"], "previous")
        self.assertEqual(status["lastAttempt"]["code"], "BACKUP_INTERRUPTED")
        self.assertFalse(pending.exists())

    def test_installer_requires_all_jobs_and_the_exact_main_commit(self):
        run = {"head_sha": "fixture-sha", "head_branch": "main", "repository": {"full_name": installer.REPOSITORY},
               "event": "push", "path": ".github/workflows/ci.yml", "status": "completed", "conclusion": "success"}
        jobs = {"total_count": len(installer.JOBS), "jobs": [{"name": name, "status": "completed", "conclusion": "success"}
                                                           for name in installer.JOBS]}
        installer.verify_ci(run, jobs, "fixture-sha")
        for field, value in (("head_sha", "old-sha"), ("status", "in_progress"), ("conclusion", "failure"),
                             ("event", "pull_request"), ("path", "other.yml"), ("head_branch", "feature")):
            with self.subTest(field=field), self.assertRaises(ops.OpsError):
                installer.verify_ci(dict(run, **{field: value}), jobs, "fixture-sha")
        for conclusion in ("skipped", "failure", "cancelled", None):
            changed = copy.deepcopy(jobs)
            changed["jobs"][0]["conclusion"] = conclusion
            with self.subTest(conclusion=conclusion), self.assertRaises(ops.OpsError):
                installer.verify_ci(run, changed, "fixture-sha")
        with self.assertRaises(ops.OpsError):
            installer.verify_ci(run, {"jobs": [], "total_count": 0}, "fixture-sha")

    def test_world_readable_backup_directory_and_key_are_rejected(self):
        self.backup.chmod(0o755)
        with self.assertRaisesRegex(ops.OpsError, "UNSAFE_BACKUP_DIRECTORY"):
            ops.Operations(self.settings)
        self.backup.chmod(0o700)
        self.key.chmod(0o644)
        with self.assertRaisesRegex(ops.OpsError, "UNSAFE_KEY_FILE"):
            self.settings.validate()

    def test_symlinks_and_key_inclusion_are_rejected(self):
        (self.release / "leak").symlink_to(self.key)
        with self.assertRaisesRegex(ops.OpsError, "SYMLINK_IN_RELEASE"):
            self.operations.inputs()
        (self.release / "leak").unlink()
        self.settings.files["config/key"] = self.key
        with self.assertRaisesRegex(ops.OpsError, "ENCRYPTION_KEY_IN_ARCHIVE"):
            self.operations.inputs()
        self.settings.files.clear()
        (self.release / "hardlink").hardlink_to(self.key)
        with self.assertRaisesRegex(ops.OpsError, "ENCRYPTION_KEY_IN_ARCHIVE"):
            self.operations.inputs()

    def test_retention_never_deletes_the_owners_rollback_files(self):
        owned = []
        for day in range(1, 11):
            path = self.backup / f"scheduled-202612{day:02d}T010000000000Z.tar.gpg"
            path.write_bytes(b"encrypted fixture")
            owned.append(path)
        preserved = self.backup / "gtshop-predeploy.dump"
        preserved.write_bytes(b"owner rollback")
        unknown = self.backup / "manual-owner.tar.gpg"
        unknown.write_bytes(b"owner archive")
        self.operations.prune()
        self.assertEqual(sum(p.exists() for p in owned), 7)
        self.assertTrue(preserved.exists())
        self.assertTrue(unknown.exists())

    def test_missing_stale_and_corrupted_backups_are_reported(self):
        self.assertIn("VERIFIED_BACKUP_MISSING", self.operations.health(probes=False)["codes"])
        artifact = self.backup / "scheduled-20261201T010000000000Z.tar.gpg"
        artifact.write_bytes(b"encrypted fixture")
        status = {"lastSuccess": {"filename": artifact.name, "bytes": artifact.stat().st_size, "sha256": ops.sha(artifact),
                                  "verifiedAt": (ops.now() - dt.timedelta(hours=27)).isoformat()}}
        ops.atomic_json(self.backup / "scheduled-status.json", status)
        self.assertIn("VERIFIED_BACKUP_STALE", self.operations.health(probes=False)["codes"])
        status["lastSuccess"]["verifiedAt"] = ops.iso()
        ops.atomic_json(self.backup / "scheduled-status.json", status)
        self.assertTrue(self.operations.health(probes=False)["ok"])
        artifact.write_bytes(b"corrupted fixture")
        self.assertFalse(self.operations.health(probes=False)["ok"])

    def test_status_symlink_is_not_followed(self):
        private = self.base / "private"
        private.write_text("keep this")
        (self.backup / "health-status.json.next").symlink_to(private)
        with self.assertRaisesRegex(ops.OpsError, "UNSAFE_STATUS_PATH"):
            self.operations.health(probes=False)
        self.assertEqual(private.read_text(), "keep this")


class AlertTests(Fixture):
    def setUp(self):
        super().setUp()
        self.secret = "re_" + secrets.token_hex(20)
        self.settings.alert_key = self.base / "ops-resend-key"
        self.settings.alert_key.write_text(self.secret + "\n")
        self.settings.alert_to = self.base / "ops-alert-to"
        self.settings.alert_to.write_text("operator@example.test\n")
        self.sent = []
        patcher = mock.patch.object(ops.Operations, "send", lambda _, to, key, subject, text: self.sent.append((to, key, subject, text)))
        patcher.start()
        self.addCleanup(patcher.stop)

    def failing(self, failures, codes=("VERIFIED_BACKUP_MISSING",)):
        return {"checkedAt": ops.iso(), "ok": False, "codes": list(codes), "consecutiveFailures": failures}

    def test_incident_waits_for_two_failures_is_deduplicated_and_recovers_once(self):
        self.assertEqual(self.operations.alert(self.failing(1)), "waiting")
        self.assertEqual(self.operations.alert(self.failing(2)), "sent")
        self.assertEqual(self.operations.alert(self.failing(3)), "deduplicated")
        self.assertEqual(self.operations.alert(self.failing(4, ("VERIFIED_BACKUP_MISSING", "AP_LEDGER_MISMATCH"))), "sent")
        self.assertIn("AP_LEDGER_MISMATCH", self.sent[-1][2])
        self.assertNotIn("VERIFIED_BACKUP_MISSING", self.sent[-1][2])
        ok = {"checkedAt": ops.iso(), "ok": True, "codes": [], "consecutiveFailures": 0}
        self.assertEqual(self.operations.alert(ok), "sent")
        self.assertIn("Recovered", self.sent[-1][2])
        self.assertEqual(self.operations.alert(ok), "idle")
        self.assertEqual(len(self.sent), 3)
        state = (self.backup / "alert-state.json").read_text()
        self.assertNotIn(self.secret, state)
        self.assertNotIn("operator@example.test", state)
        self.assertTrue(all(self.secret not in text and "operator@" not in text for *_, text in self.sent))

    def test_cooldown_expiry_sends_a_reminder(self):
        self.operations.alert(self.failing(2))
        state = ops.read_json(self.backup / "alert-state.json")
        state["notified"]["VERIFIED_BACKUP_MISSING"] = (ops.now() - dt.timedelta(hours=7)).isoformat()
        ops.atomic_json(self.backup / "alert-state.json", state)
        self.assertEqual(self.operations.alert(self.failing(200)), "sent")
        self.assertEqual(len(self.sent), 2)

    def test_empty_recipient_disables_and_invalid_configuration_is_reported(self):
        self.settings.alert_to.write_text("")
        self.assertEqual(self.operations.alert(self.failing(5)), "disabled")
        self.settings.alert_to.write_text("ops@example.test\nBcc: victim@example.test")
        self.assertEqual(self.operations.alert(self.failing(5)), "ALERT_CONFIGURATION_INVALID")
        self.settings.alert_to = None
        self.assertEqual(self.operations.alert(self.failing(5)), "disabled")
        self.assertFalse(self.sent)

    def test_delivery_failure_is_retried_on_the_next_run(self):
        with mock.patch.object(ops.Operations, "send", side_effect=ops.OpsError("ALERT_DELIVERY_FAILED")) as failed:
            self.assertEqual(self.operations.alert(self.failing(2)), "ALERT_DELIVERY_FAILED")
        previous_payload = failed.call_args.args
        state = ops.read_json(self.backup / "alert-state.json")
        self.assertEqual(state["notified"], {})
        self.assertEqual(state["pending"]["subject"], previous_payload[2])
        # A fresh process and a newer health measurement must still send the same payload.
        self.assertEqual(ops.Operations(self.settings).alert(self.failing(3)), "sent")
        self.assertEqual(self.sent, [previous_payload])
        self.assertNotIn("pending", ops.read_json(self.backup / "alert-state.json"))

    def test_recovery_delivery_is_retried_with_the_same_payload(self):
        self.operations.alert(self.failing(2))
        recovered = {"checkedAt": ops.iso(), "ok": True, "codes": [], "consecutiveFailures": 0}
        with mock.patch.object(ops.Operations, "send", side_effect=ops.OpsError("ALERT_DELIVERY_FAILED")) as failed:
            self.assertEqual(self.operations.alert(recovered), "ALERT_DELIVERY_FAILED")
        self.assertEqual(self.operations.alert(dict(recovered, checkedAt=ops.iso())), "sent")
        self.assertEqual(self.sent[-1], failed.call_args.args)
        self.assertEqual(self.operations.alert(recovered), "idle")

    def test_transport_is_https_only_and_never_follows_redirects(self):
        handlers = ops.alert_opener().handlers
        self.assertFalse(any(isinstance(h, ops.urllib.request.HTTPRedirectHandler) for h in handlers))
        self.assertFalse(any(type(h) is ops.urllib.request.HTTPHandler for h in handlers))
        self.settings.alert_url = "http://api.resend.test/emails"
        operations = ops.Operations(self.settings)
        with self.assertRaisesRegex(ops.OpsError, "ALERT_URL_NOT_HTTPS"):
            ORIGINAL_SEND(operations, "operator@example.test", self.secret, "s", "t")


@unittest.skipUnless(os.environ.get("REWARDHUB_OPS_TEST_CREDENTIALS") == "1", "Requires synthetic systemd credentials")
class HealthCredentialsTest(Fixture):
    def test_health_can_load_only_the_synthetic_credentials(self):
        production = ops.production_settings()
        self.settings.alert_key = production.alert_key
        self.settings.alert_to = production.alert_to
        self.assertEqual(self.operations.alert_config(), ("operator@example.test", "synthetic-ops-key-for-test"))
        with mock.patch.object(ops.Operations, "send") as send:
            result = self.operations.health(probes=False)
            self.assertEqual(result["alert"], "waiting")
            self.assertEqual(ops.read_json(self.backup / "health-status.json"), result)
            send.assert_not_called()


@unittest.skipUnless(os.environ.get("REWARDHUB_OPS_INTEGRATION") == "1", "Set REWARDHUB_OPS_INTEGRATION=1 for isolated PostgreSQL checks")
class DatabaseTests(Fixture):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        ops.run(["docker", "image", "inspect", ops.IMAGE])
        cls.container = ops.run(["docker", "run", "-d", "--rm", "--network", "none", "--label", "project=rewardhub-operations-test",
                                 "--label", "rewardhub.test-run=" + os.environ.get("REWARDHUB_OPS_TEST_RUN", uuid.uuid4().hex),
                                 "-e", "POSTGRES_PASSWORD=isolated-operations-test", ops.IMAGE]).decode().strip()
        try:
            for _ in range(60):
                result = subprocess.run(["docker", "exec", cls.container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                if result.returncode == 0:
                    break
                time.sleep(0.5)
            ops.run(["docker", "exec", cls.container, "createdb", "-U", "postgres", "synthetic"])
            cls.psql = ["docker", "exec", "-i", cls.container, "psql", "-U", "postgres", "-d", "synthetic"]
            cls.dump = ["docker", "exec", cls.container, "pg_dump", "-U", "postgres", "-d", "synthetic"]
            ops.run(cls.psql + ["-v", "ON_ERROR_STOP=1", "-c", """
                CREATE TABLE flyway_schema_history(version text,success boolean);
                INSERT INTO flyway_schema_history VALUES ('16',true);
                CREATE TABLE users(id text PRIMARY KEY, balance integer, note text, activity_points integer NOT NULL DEFAULT 0);
                CREATE TABLE point_transactions(user_id text, amount integer, balance_after integer);
                CREATE TABLE auth_email_jobs(created_at timestamptz,expires_at timestamptz);
                """])
        except BaseException:
            ops.run(["docker", "rm", "-f", cls.container])
            raise

    @classmethod
    def tearDownClass(cls):
        ops.run(["docker", "rm", "-f", cls.container])
        super().tearDownClass()

    def setUp(self):
        super().setUp()
        ops.run(self.psql + ["-c", "TRUNCATE users, point_transactions; INSERT INTO users VALUES ('synthetic',100,'synthetic private data',0);"])
        self.settings.psql = self.psql
        self.settings.dump = self.dump

    def test_exported_snapshot_survives_concurrent_writes_and_full_encrypted_restore(self):
        original = ops.run
        wrote = False
        inspected = False
        def concurrent(args, **kwargs):
            nonlocal wrote, inspected
            if args[:len(self.dump)] == self.dump and not wrote:
                wrote = True
                original(self.psql + ["-c", "UPDATE users SET balance=999 WHERE id='synthetic'; INSERT INTO users VALUES ('later',777,'not in snapshot',0);"])
            result = original(args, **kwargs)
            if args[:2] == ["docker", "run"] and "project=rewardhub-restore-check" in args:
                details = json.loads(original(["docker", "inspect", result.decode().strip()]))[0]
                policy = details["HostConfig"]
                self.assertEqual(policy["NetworkMode"], "none")
                self.assertTrue(policy["ReadonlyRootfs"])
                self.assertFalse(policy["Privileged"])
                self.assertFalse(policy["Binds"])
                self.assertEqual(policy["CapDrop"], ["ALL"])
                self.assertEqual(policy["Memory"], 512 * 1024**2)
                self.assertEqual(policy["MemorySwap"], policy["Memory"])
                self.assertLessEqual(policy["NanoCpus"], 10**9)
                self.assertEqual(policy["LogConfig"]["Type"], "none")
                self.assertTrue(all(mount["Type"] == "tmpfs" for mount in details["Mounts"]))
                self.assertIn("size=384m", policy["Tmpfs"]["/var/lib/postgresql"])
                self.assertEqual(details["Config"]["User"], "postgres")
                inspected = True
            return result
        with mock.patch.object(ops, "run", side_effect=concurrent):
            result = self.operations.backup()
        self.assertTrue(wrote)
        self.assertTrue(inspected)
        self.assertTrue(result["restoredWithoutNetwork"])
        self.assertEqual(result["tables"], 4)
        self.assertEqual(result["schemaVersion"], 16)
        artifact = self.backup / result["filename"]
        self.assertEqual(result["sha256"], ops.sha(artifact))
        self.assertEqual(artifact.stat().st_mode & 0o777, 0o600)
        self.assertNotIn(b"synthetic private data", artifact.read_bytes())
        self.assertFalse((self.backup / ".scheduled-pending.gpg").exists())
        self.assertFalse(list(self.settings.work.iterdir()))
        self.assertTrue(self.operations.health(probes=False)["ok"])

    def test_restore_failure_preserves_the_last_verified_backup_and_removes_plaintext(self):
        first = self.operations.backup()
        with mock.patch.object(self.operations, "restore", side_effect=ops.OpsError("ISOLATED_RESTORE_FAILED")):
            with self.assertRaisesRegex(ops.OpsError, "ISOLATED_RESTORE_FAILED"):
                self.operations.backup()
        status = ops.read_json(self.backup / "scheduled-status.json")
        self.assertEqual(status["lastSuccess"], first)
        self.assertEqual(status["lastAttempt"]["outcome"], "failure")
        self.assertTrue((self.backup / first["filename"]).exists())
        self.assertFalse((self.backup / ".scheduled-pending.gpg").exists())
        self.assertFalse(list(self.settings.work.iterdir()))
        self.assertIn("LAST_BACKUP_FAILED", self.operations.health(probes=False)["codes"])

    def test_changed_release_is_not_published_or_restored(self):
        original = ops.run
        def changed(args, **kwargs):
            result = original(args, **kwargs)
            if args[:len(self.dump)] == self.dump:
                (self.release / "backend.jar").write_bytes(b"new release during backup")
            return result
        with mock.patch.object(ops, "run", side_effect=changed), mock.patch.object(self.operations, "restore") as restore:
            with self.assertRaisesRegex(ops.OpsError, "BACKUP_INPUTS_CHANGED"):
                self.operations.backup()
        restore.assert_not_called()
        self.assertFalse(list(self.backup.glob("scheduled-*.gpg")))
        self.assertFalse(list(self.settings.work.iterdir()))

    def test_health_detects_stuck_mail_without_sending_messages(self):
        ops.run(self.psql + ["-c", "INSERT INTO auth_email_jobs VALUES (now()-interval '6 minutes',now()+interval '20 minutes')"])
        self.addCleanup(ops.run, self.psql + ["-c", "TRUNCATE auth_email_jobs"])
        with mock.patch.object(ops.urllib.request, "urlopen") as fetch:
            fetch.return_value.__enter__.return_value.status = 200
            fetch.return_value.__enter__.return_value.read.side_effect = [b'{"status":"UP"}', b'{"rewards":[]}']
            report = self.operations.health()
        self.assertIn("IDENTITY_MAIL_QUEUE_STALE", report["codes"])
        self.assertNotIn("AP_LEDGER_MISMATCH", report["codes"])
        self.assertEqual(fetch.call_count, 2)

    def test_health_detects_an_ap_balance_outside_the_ledger_chain(self):
        # Legacy opening balance (500) is allowed; only the chain end must equal the account balance.
        ops.run(self.psql + ["-c", "UPDATE users SET activity_points=650 WHERE id='synthetic'; "
                             "INSERT INTO point_transactions VALUES ('synthetic',100,600),('synthetic',50,650)"])
        with mock.patch.object(ops.urllib.request, "urlopen") as fetch:
            fetch.return_value.__enter__.return_value.status = 200
            fetch.return_value.__enter__.return_value.read.side_effect = [b'{"status":"UP"}', b'{"rewards":[]}'] * 2
            self.assertNotIn("AP_LEDGER_MISMATCH", self.operations.health()["codes"])
            ops.run(self.psql + ["-c", "UPDATE users SET activity_points=9999 WHERE id='synthetic'"])
            self.assertIn("AP_LEDGER_MISMATCH", self.operations.health()["codes"])

    def test_cleanup_refuses_to_delete_an_unrelated_container(self):
        cid = self.backup / ".restore.cid"
        cid.write_text(self.container)
        with self.assertRaisesRegex(ops.OpsError, "UNSAFE_RESTORE_CONTAINER"):
            ops.cleanup_restore(self.backup)
        self.assertEqual(ops.run(["docker", "inspect", "--format", "{{.State.Running}}", self.container]).strip(), b"true")

    def test_ciphertext_tampering_is_rejected_before_restore(self):
        first = self.operations.backup()
        cipher = self.backup / first["filename"]
        value = bytearray(cipher.read_bytes())
        value[len(value)//2] ^= 0x40
        cipher.write_bytes(value)
        with tempfile.TemporaryDirectory(dir=self.base) as temp:
            directory = Path(temp)
            home = directory / "gnupg"
            try:
                with self.assertRaisesRegex(ops.OpsError, "DECRYPTION_FAILED"):
                    self.operations.crypt(cipher, directory / "out.tar", home, decrypt=True)
            finally:
                subprocess.run(["gpgconf", "--homedir", str(home), "--kill", "gpg-agent"], capture_output=True)


if __name__ == "__main__":
    unittest.main()
