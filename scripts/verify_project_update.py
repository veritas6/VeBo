"""Exercise project settings only in a disposable weibo_api35 instance.

Use --read-only-avd only for an emulator started with -read-only -no-snapshot.
Requires the matching Debug app and androidTest APKs installed. No online requests.
"""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree

from verify_emulator_matrix import Adb, HarnessError, find_adb

APP = "com.weiboreopen.app"
OP = "REQUEST_INSTALL_PACKAGES"
TEST = f"{APP}.test/androidx.test.runner.AndroidJUnitRunner"
ROOT = Path(__file__).resolve().parents[1]
APKS = ROOT / "app/build/outputs/apk"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def identity(adb, package, path):
    apk = adb.shell("pm", "path", package).strip()
    if not re.fullmatch(r"package:/data/app/[-a-zA-Z0-9_~=/+.]+/base.apk", apk):
        raise HarnessError("Expected a single base APK")
    sha = digest(path.read_bytes())
    if adb.shell("sha256sum", apk.removeprefix("package:")).split()[0] != sha:
        raise HarnessError(f"Device and local APK differ for {package}")
    return sha


def check_default(adb):
    text = adb.shell("appops", "get", APP, OP)
    if not re.search(r"(?:REQUEST_INSTALL_PACKAGES|Default mode): default\b", text):
        raise HarnessError("Requires the default install-source permission")


def collect(adb, out):
    files = {}
    for name in ("invite", "about", "available", "downloading", "permission",
                 "permission-system", "ready", "installer", "dismissed"):
        for extension in ("png", "xml"):
            filename = f"{name}.{extension}"
            data = adb.read_bytes("exec-out", "run-as", APP, "cat", "cache/project-evidence/" + filename)
            if extension == "xml":
                root = ElementTree.fromstring(data)
                if name == "installer" and not any(
                        node.get("package", "").endswith(".packageinstaller") for node in root.iter("node")):
                    raise HarnessError("No Android installer in final UI")
            elif not data.startswith(b"\x89PNG"):
                raise HarnessError("Missing screenshot")
            (out / filename).write_bytes(data)
            files[filename] = digest(data)
    return files


def run(serial, out):
    adb = Adb(find_adb(), serial)
    if not re.fullmatch("emulator-[0-9]+", serial) or adb.text("emu", "avd", "name").splitlines()[0].strip() != "weibo_api35":
        raise HarnessError("Requires the disposable weibo_api35 emulator")
    check_default(adb)
    result = {
        "apk": identity(adb, APP, APKS / "debug/app-debug.apk"),
        "test": identity(adb, APP + ".test", APKS / "androidTest/debug/app-debug-androidTest.apk"),
    }
    out.mkdir(parents=True, exist_ok=False)
    try:
        command = [*adb.command, "shell", "am", "instrument", "-w", "-r", "-e", "readOnlyFixture", "true",
                   "-e", "class", APP + ".ProjectJourneyTest", TEST]
        with (out / "instrument.log").open("xb") as log:
            subprocess.run(command, check=True, timeout=180, stdout=log, stderr=subprocess.STDOUT)
        report = (out / "instrument.log").read_text(encoding="utf8", errors="replace")
        if "OK (1 test)" not in report or "INSTRUMENTATION_STATUS_CODE: 0" not in report:
            raise HarnessError("ProjectJourneyTest failed. See instrument.log")
        result["download"] = adb.shell("run-as", APP, "sha256sum", "cache/updates/VeBo.apk").split()[0]
        if result["download"] != result["apk"]:
            raise HarnessError("Loopback APK changed in transit")
        result["files"] = collect(adb, out)
    finally:
        # Android kills the target UID on revoke. Restore only after the runner has reported.
        adb.shell("appops", "set", APP, OP, "default")
        check_default(adb)
    result["restored_install_source"] = "default"
    (out / "result.json").write_text(json.dumps(result, indent=2), encoding="utf8")
    print("ProjectJourneyTest passed. APK verified and install-source permission restored.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--read-only-avd", action="store_true", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    arguments = parser.parse_args()
    run(arguments.serial, arguments.output_dir)
