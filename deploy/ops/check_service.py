#!/usr/bin/env python3
"""Rehearse checked-in systemd restrictions with synthetic PostgreSQL fixtures."""
import configparser
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import uuid

import operations as ops


def main():
    if os.geteuid() != 0:
        raise SystemExit("Run with sudo: this check creates only transient test units and synthetic fixtures.")
    source = Path(__file__).resolve().parent
    test_run = uuid.uuid4().hex
    with tempfile.TemporaryDirectory(prefix="rewardhub-ops-test-", dir="/run") as temp:
        directory = Path(temp)
        for name in ("operations.py", "install.py", "test_operations.py"):
            shutil.copyfile(source / name, directory / name)
        try:
            for kind in ("backup", "health"):
                config = configparser.ConfigParser(interpolation=None, strict=False)
                config.read(source / ("gtshop-" + kind + ".service"))
                properties = []
                omitted = {"execstart", "execstoppost", "loadcredential", "runtimedirectory",
                           "runtimedirectorymode", "readwritepaths", "standardoutput", "standarderror", "environment"}
                # Preserve actual systemd directive spelling; ConfigParser defaults to lowercase.
                for line in (source / ("gtshop-" + kind + ".service")).read_text().splitlines():
                    if "=" not in line:
                        continue
                    key, value = line.split("=", 1)
                    if key.lower() in config["Service"] and key.lower() not in omitted:
                        properties += ["--property=" + key + "=" + value]
                checks = (["discover", "-s", str(directory), "-p", "test_*.py", "-v"] if kind == "backup"
                          else ["test_operations.FilesystemTests",
                                "test_operations.DatabaseTests.test_health_detects_stuck_mail_without_sending_messages", "-v"])
                service = ["systemd-run", "--quiet", "--wait", "--pipe", "--collect",
                           "--unit=rewardhub-ops-test-" + test_run + "-" + kind, *properties,
                           "--property=ReadWritePaths=" + str(directory),
                           "--property=WorkingDirectory=" + str(directory),
                           "--setenv=REWARDHUB_OPS_INTEGRATION=1", "--setenv=PYTHONDONTWRITEBYTECODE=1",
                           "--setenv=REWARDHUB_OPS_TEST_RUN=" + test_run]
                # Verify setuid through PAM under the production capability policy as well.
                smoke = [arg + "-identity" if arg.startswith("--unit=") else arg for arg in service]
                subprocess.run(smoke + ["/usr/sbin/runuser", "-u", "nobody", "--", "/usr/bin/id", "-u"], check=True, timeout=60)
                subprocess.run(service + ["/usr/bin/python3", "-B", "-m", "unittest", *checks], check=True, timeout=960)
        finally:
            # Only containers tagged by this rehearsal can be removed, even on timeout.
            containers = ops.run(["docker", "ps", "-aq", "--filter", "label=rewardhub.test-run=" + test_run]).decode().split()
            if containers:
                ops.run(["docker", "rm", "-f", "-v", *containers])


if __name__ == "__main__":
    main()
