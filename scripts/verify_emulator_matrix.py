"""Capture matrix and performance evidence from a loopback-fixture APK over ADB.

The installed APK must honor the loopback intent extra and open a fixture feed.
Use a dedicated emulator with the app appearance set to follow the system.
"""

import argparse
import csv
import itertools
import json
import math
import os
import re
import shutil
import statistics
import struct
import subprocess
import sys
import time
import unicodedata
import uuid
from collections import Counter
from contextlib import contextmanager
from pathlib import Path
from xml.etree import ElementTree

PACKAGE = "com.weiboreopen.app"
BENCHMARK_PACKAGE = f"{PACKAGE}.benchmark"
ACTIVITY_CLASS = f"{PACKAGE}.MainActivity"
FORMS = {"phone": (1080, 2400, 420), "narrow": (720, 1600, 320), "wide": (1800, 2200, 360)}
THEMES = {"light": "no", "dark": "yes"}
MOTIONS = {"motion_on": "1.0", "motion_reduced": "0.0"}
ANIMATOR = "animator_duration_scale"
BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


class HarnessError(Exception):
    """A reportable failure whose message contains no raw device output."""


class DisplayRestoreError(HarnessError):
    """One or more original display settings could not be restored."""


def find_adb():
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        sdk_adb = Path(local_app_data) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
        if sdk_adb.is_file():
            return str(sdk_adb)
    adb = shutil.which("adb")
    if not adb:
        raise HarnessError("ADB was not found in the Android SDK or PATH")
    return adb


class Adb:
    def __init__(self, executable, serial):
        self.command = [executable, "-s", serial]

    def read_bytes(self, *args):
        operation = " ".join(args[:3] if args[0] == "shell" else args[:2])
        try:
            result = subprocess.run([*self.command, *args], capture_output=True, timeout=30)
        except subprocess.TimeoutExpired:
            raise HarnessError(f"ADB {operation} timed out") from None
        except OSError:
            raise HarnessError("could not execute ADB") from None
        if result.returncode:
            raise HarnessError(f"ADB {operation} failed (exit {result.returncode})")
        return result.stdout

    def text(self, *args):
        return self.read_bytes(*args).decode("utf-8", errors="replace")

    def shell(self, *args):
        return self.text("shell", *args)


def parse_wm(output, setting):
    pattern = r"[1-9]\d*x[1-9]\d*" if setting == "size" else r"[1-9]\d*"
    physical = re.search(rf"^Physical {setting}:\s*({pattern})\s*$", output, re.M)
    override = re.search(rf"^Override {setting}:\s*({pattern})\s*$", output, re.M)
    if not physical or ("Override" in output and not override):
        raise HarnessError(f"could not read wm {setting}")
    return physical[1], override[1] if override else None


def read_night(adb):
    output = adb.shell("cmd", "uimode", "night").strip()
    match = re.fullmatch(r"Night mode: (yes|no|auto|custom_(?:schedule|bedtime))", output)
    if not match:
        raise HarnessError("could not read system night mode")
    return match[1]


def read_animation(adb):
    value = adb.shell("settings", "get", "global", ANIMATOR).strip()
    if value == "null":
        return None
    if not re.fullmatch(r"\d+(?:\.\d+)?", value):
        raise HarnessError("could not read system animator scale")
    return value


def read_wm(adb, setting):
    return parse_wm(adb.shell("wm", setting), setting)


def display_settings(adb):
    size, size_override = read_wm(adb, "size")
    density, density_override = read_wm(adb, "density")
    return {"physical_size": size, "size_override": size_override,
            "physical_density_dpi": density, "density_override_dpi": density_override,
            "night_mode": read_night(adb), "animator_duration_scale": read_animation(adb)}


@contextmanager
def preserve_display(adb):
    original = display_settings(adb)
    size, density = original["size_override"], original["density_override_dpi"]
    night, animation = original["night_mode"], original["animator_duration_scale"]
    animation_command = (
        ("settings", "delete", "global", ANIMATOR) if animation is None
        else ("settings", "put", "global", ANIMATOR, animation)
    )
    try:
        yield original
    finally:
        restore = (
            (("wm", "size", size or "reset"), lambda: read_wm(adb, "size")[1], size),
            (("wm", "density", density or "reset"), lambda: read_wm(adb, "density")[1], density),
            (("cmd", "uimode", "night", night), lambda: read_night(adb), night),
            (animation_command, lambda: read_animation(adb), animation),
        )
        failed = []
        for command, readback, expected in restore:
            try:
                adb.shell(*command)
                if readback() != expected:
                    failed.append(" ".join(command[:3]))
            except HarnessError:
                failed.append(" ".join(command[:3]))
        if failed:
            raise DisplayRestoreError(f"display restore failed for {', '.join(failed)}")


def configure_display(adb, form, theme, motion):
    width, height, density = FORMS[form]
    size = f"{width}x{height}"
    adb.shell("wm", "size", size)
    adb.shell("wm", "density", str(density))
    adb.shell("cmd", "uimode", "night", THEMES[theme])
    adb.shell("settings", "put", "global", ANIMATOR, MOTIONS[motion])
    actual_size = read_wm(adb, "size")
    actual_density = read_wm(adb, "density")
    if (actual_size[1] or actual_size[0], actual_density[1] or actual_density[0]) != (size, str(density)):
        raise HarnessError("display size or density did not take effect")
    if read_night(adb) != THEMES[theme] or read_animation(adb) != MOTIONS[motion]:
        raise HarnessError("night mode or animator scale did not take effect")


def parse_startup(output):
    if not re.search(r"^Status:\s*ok\s*$", output, re.M):
        raise HarnessError("MainActivity did not report a successful start")
    launch_state = re.search(r"^LaunchState:[ \t]*(\w+)", output, re.M)
    if launch_state and launch_state[1] != "COLD":
        raise HarnessError("am start did not report a cold launch after force-stop")
    timings = {}
    for label, key in (("TotalTime", "total_time_ms"), ("WaitTime", "wait_time_ms")):
        match = re.search(rf"^{label}:[ \t]*(\d+)[ \t]*\r?$", output, re.M)
        if not match:
            raise HarnessError(f"am start did not provide {label}")
        timings[key] = int(match[1])
    return timings


def launch(adb, package=PACKAGE, isolated_loopback=False, dm_404=False, fail_once=None,
           message_read_id=None, dm_read_stage=None, pip_diagnostics=False, mute_comparison=False,
           fixture_storage_id=None, reading_bc=False, reading_b_calibrated=False, profile_relations=False,
           detail_pages=False, reading_time_order=False, account_trial=False):
    isolated_options = (dm_404, fail_once is not None, message_read_id is not None,
                        dm_read_stage is not None, pip_diagnostics, mute_comparison, fixture_storage_id is not None,
                        reading_bc, reading_b_calibrated, profile_relations, detail_pages, reading_time_order, account_trial)
    if any(isolated_options) and not isolated_loopback:
        raise HarnessError("fixture faults require isolated loopback")
    if account_trial and (fixture_storage_id is None or package != PACKAGE):
        raise HarnessError("account trial requires a dedicated Debug storage scope")
    if reading_b_calibrated and not reading_bc:
        raise HarnessError("calibrated B requires reading B/C fixture")
    if reading_time_order and (reading_bc or mute_comparison):
        raise HarnessError("reading time order requires its own fixture")
    if message_read_id is not None and not re.fullmatch(r"[0-9a-f]{32}", message_read_id):
        raise HarnessError("invalid isolated message read scope")
    if fixture_storage_id is not None and not re.fullmatch(r"[0-9a-f]{32}", fixture_storage_id):
        raise HarnessError("invalid isolated fixture storage scope")
    if dm_read_stage not in (None, "initial", "replacement", "empty", "long-incoming", "dynamic", "dynamic-replaced"):
        raise HarnessError("invalid isolated message read stage")
    args = ["am", "start", "-W", "-n", f"{package}/{ACTIVITY_CLASS}", "--ez", "loopback", "true"]
    if isolated_loopback:
        args.extend(["--ez", "isolated_loopback", "true"])
    if dm_404:
        args.extend(["--ez", "fixture_dm_404", "true"])
    if fail_once is not None:
        args.extend(["--es", "fixture_fail_once", fail_once])
    if message_read_id is not None:
        args.extend(["--es", "fixture_message_read_id", message_read_id])
    if dm_read_stage is not None:
        args.extend(["--es", "fixture_dm_read_stage", dm_read_stage])
    if pip_diagnostics:
        args.extend(["--ez", "pip_diagnostics", "true"])
    if mute_comparison:
        args.extend(["--ez", "fixture_mute_comparison", "true"])
    if fixture_storage_id is not None:
        args.extend(["--es", "fixture_storage_id", fixture_storage_id])
    if reading_bc:
        args.extend(["--ez", "fixture_reading_bc", "true", "--ez", "reading_geometry_once", "true"])
    if reading_b_calibrated:
        args.extend(["--ez", "fixture_reading_b_calibrated", "true"])
    if profile_relations:
        args.extend(["--ez", "fixture_profile_relations", "true"])
    if detail_pages:
        args.extend(["--ez", "fixture_detail_pages", "true"])
    if reading_time_order:
        args.extend(["--ez", "fixture_reading_time_order", "true"])
    if account_trial:
        args.extend(["--ez", "fixture_account_trial", "true"])
    return parse_startup(adb.shell(*args))


def dump_ui(adb):
    remote = f"/data/local/tmp/weibo-matrix-{uuid.uuid4().hex}.xml"
    try:
        adb.shell("uiautomator", "dump", remote)
        return adb.read_bytes("exec-out", "cat", remote)
    finally:
        adb.shell("rm", "-f", remote)


def app_nodes(xml, package=PACKAGE):
    try:
        root = ElementTree.fromstring(xml)
    except ElementTree.ParseError:
        raise HarnessError("UiAutomator returned invalid XML") from None
    nodes = [(index, node) for index, node in enumerate(root.iter("node"), start=1) if node.get("package") == package]
    if not nodes:
        raise HarnessError("UiAutomator did not see the app in the active window")
    return nodes


def inspect_ui(xml, width):
    nodes = app_nodes(xml)
    overflows = []
    for index, node in nodes:
        match = BOUNDS.fullmatch(node.get("bounds", ""))
        if not match:
            raise HarnessError("an app node did not provide valid bounds")
        bounds = [int(coordinate) for coordinate in match.groups()]
        if bounds[0] < 0 or bounds[2] > width:
            overflows.append({"node": index, "bounds": bounds})
    return {"app_node_count": len(nodes), "horizontal_overflows": overflows}


def active_ui(adb, package=PACKAGE):
    for attempt in range(3):
        try:
            xml = dump_ui(adb)
            app_nodes(xml, package)
            return xml
        except HarnessError:
            if attempt == 2:
                raise
            time.sleep(1)


def screenshot(adb):
    return adb.read_bytes("exec-out", "screencap", "-p")


def png_dimensions(png):
    if len(png) < 24 or png[:16] != b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR":
        raise HarnessError("ADB screencap did not return a PNG")
    return struct.unpack(">II", png[16:24])


def write_json(path, report):
    path.write_text(json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8")


def write_matrix_report(directory, report):
    write_json(directory / "matrix_report.json", report)
    rows = [
        "# Emulator matrix", "",
        "| Form | Theme | Motion | Display | Horizontal overflow | Screenshot |",
        "| --- | --- | --- | --- | ---: | --- |",
    ]
    for case in report["cases"]:
        overflow = len(case["horizontal_overflows"])
        png = case["screenshot"]
        rows.append(
            f"| {case['form']} | {case['theme']} | {case['motion']} | "
            f"{case['width_px']} × {case['height_px']} at {case['density_dpi']} dpi | {overflow} | [{png}]({png}) |"
        )
    rows += ["", f"Cases collected: {len(report['cases'])}/{report['expected_cases']}.",
             f"Display restored: {'yes' if report['display_restored'] else 'unverified'}.",
             "UiAutomator exposes node bounds. Inspect the PNGs for text clipped inside a node."]
    if logs := report["logs"]:
        rows += ["", f"App crash signals: {logs['crash_signals']}.", f"App ANR signals: {logs['anr_signals']}.",
                 f"Possible credential matches: {sum(logs['credential_matches'].values())}."]
    if report["error"]:
        rows += ["", f"Collection error: {report['error']}"]
    (directory / "matrix_report.md").write_text("\n".join(rows) + "\n", encoding="utf-8")


def run_matrix(adb, options):
    combinations = list(itertools.product(
        dict.fromkeys(options.form or FORMS),
        dict.fromkeys(options.theme or THEMES),
        dict.fromkeys(options.motion or MOTIONS),
    ))
    output = options.output_dir
    output.mkdir(parents=True, exist_ok=True)
    report = {"device": options.serial, "loopback_requested": True, "expected_cases": len(combinations),
              "cases": [], "display_before": None, "display_after": None, "display_restored": False,
              "logs": None, "error": None}
    pids = set()
    since = None
    try:
        since = logcat_start(adb)
        with preserve_display(adb) as original:
            report["display_before"] = original
            try:
                for form, theme, motion in combinations:
                    adb.shell("am", "force-stop", PACKAGE)
                    configure_display(adb, form, theme, motion)
                    launch(adb)
                    time.sleep(options.settle_seconds)
                    pids.update(app_pids(adb))
                    xml = active_ui(adb)
                    png = screenshot(adb)
                    width, height = png_dimensions(png)
                    if (width, height) != FORMS[form][:2]:
                        raise HarnessError(f"screenshot dimensions did not match requested {form} form")
                    result = inspect_ui(xml, width)
                    name = f"{form}_{theme}_{motion}.png"
                    (output / name).write_bytes(png)
                    report["cases"].append({"form": form, "theme": theme, "motion": motion,
                                            "width_px": width, "height_px": height, "density_dpi": FORMS[form][2],
                                            "screenshot": name, **result})
            finally:
                adb.shell("am", "force-stop", PACKAGE)
    except (HarnessError, OSError) as error:
        report["error"] = str(error) if isinstance(error, HarnessError) else "could not write a screenshot"
    try:
        if report["display_before"] is not None:
            report["display_after"] = display_settings(adb)
            report["display_restored"] = report["display_after"] == report["display_before"]
        if since is not None:
            report["logs"] = collect_app_logs(adb, since, pids)
    except HarnessError as error:
        report["error"] = report["error"] or str(error)
    logs = report["logs"]
    if logs and (logs["crash_signals"] or logs["anr_signals"] or logs["credential_matches"]):
        report["error"] = report["error"] or "Logcat recorded an app crash, ANR or possible credential leak"
    report["passed"] = (report["error"] is None and report["display_restored"] and logs is not None
                        and len(report["cases"]) == report["expected_cases"]
                        and all(not case["horizontal_overflows"] for case in report["cases"]))
    write_matrix_report(output, report)
    print(f"Matrix {len(report['cases'])}/{len(combinations)} cases | {'PASS' if report['passed'] else 'FAIL'} | {output}")
    if report["error"]:
        print(report["error"], file=sys.stderr)
    return 0 if report["passed"] else 1


DISPLAY_NUMBER = r"\d+(?:[.,]\d+)?"
COUNT = r"(?:\d{1,3}(?:,\d{3})+|\d+)"


def decimal_number(value):
    return float(value.replace(",", "."))


def gfx_process(output, package):
    headers = list(re.finditer(r"^\*\* Graphics info for pid \d+ \[([^\]]+)\] \*\*\s*$", output, re.M))
    for index, header in enumerate(headers):
        if header[1] == package:
            end = headers[index + 1].start() if index + 1 < len(headers) else len(output)
            return output[header.end():end]
    if headers:
        raise HarnessError("gfxinfo did not contain the main app process")
    return output


def framestats_durations(output):
    samples = set()
    for section in output.split("---PROFILEDATA---")[1::2]:
        reader = csv.DictReader(section.strip().splitlines())
        for row in reader:
            try:
                flags = int(row["Flags"])
                start = int(row["IntendedVsync"])
                finish = int(row["FrameCompleted"])
            except (KeyError, ValueError, TypeError):
                continue
            if flags == 0 and 0 < start < finish < (2**63 - 1):
                samples.add((start, finish))
    return sorted((finish - start) / 1_000_000 for start, finish in samples)


def parse_gfxinfo(output, package=PACKAGE):
    output = gfx_process(unicodedata.normalize("NFKC", output), package)
    total_label = r"(?:Total frames rendered|渲染总帧数|总渲染帧数|已渲染总帧数)"
    total = re.search(rf"^[ \t]*{total_label}\s*:\s*({COUNT})\s*$", output, re.M | re.I)
    jank_label = r"^[ \t]*(?:Janky frames|卡顿帧数|掉帧数)"
    jank_value = rf"\s*:\s*({COUNT})(?:\s*\(({DISPLAY_NUMBER})\s*%\))?\s*$"
    janky = re.search(jank_label + jank_value, output, re.M | re.I)
    source = "gfxinfo_summary"
    if not janky:
        janky = re.search(jank_label + r"\s*\((?:legacy|旧版|旧)\)" + jank_value, output, re.M | re.I)
        source = "legacy"
    if not total or not janky:
        raise HarnessError("gfxinfo did not provide total and janky frame counts")
    total_frames = int(total[1].replace(",", ""))
    janky_frames = int(janky[1].replace(",", ""))
    if not 0 <= janky_frames <= total_frames or total_frames == 0:
        raise HarnessError("gfxinfo returned zero frames or inconsistent frame counts")
    percentiles = {}
    sources = {}
    samples = framestats_durations(output)
    for number in (50, 90, 95, 99):
        key = f"p{number}"
        label = rf"(?:{number}(?:th)?\s+percentile|第?\s*{number}\s*(?:百分位(?:数)?|%\s*分位数?))"
        summary = re.search(rf"^[ \t]*{label}\s*:\s*({DISPLAY_NUMBER})\s*(?:ms|毫秒)\s*$", output, re.M | re.I)
        if summary:
            percentiles[key] = decimal_number(summary[1])
            sources[key] = "gfxinfo_summary"
        elif samples:
            percentiles[key] = samples[math.ceil(number * len(samples) / 100) - 1]
            sources[key] = "framestats"
        else:
            raise HarnessError(f"gfxinfo did not provide {key} frame time or usable framestats")
    return {"total_frames": total_frames, "janky_frames": janky_frames, "jank_pct": 100 * janky_frames / total_frames,
            "reported_jank_pct": decimal_number(janky[2]) if janky[2] else None, "jank_source": source,
            "percentiles_ms": percentiles, "percentile_sources": sources, "framestats_sample_count": len(samples)}


def parse_meminfo(output):
    fields = {"total_pss_mib": r"TOTAL PSS|TOTAL", "native_heap_mib": "Native Heap",
              "java_heap_mib": "Java Heap", "graphics_mib": "Graphics"}
    values = {}
    for key, label in fields.items():
        match = re.search(rf"^[ \t]*(?:{label}):[ \t]*({COUNT})\b", output, re.M | re.I)
        if not match:
            raise HarnessError(f"meminfo did not provide {key}")
        values[key] = int(match[1].replace(",", "")) / 1024
    return values


def parse_batterystats(output, package=PACKAGE):
    rows = [row for row in csv.reader(output.splitlines()) if len(row) >= 6]
    app_uids = {row[4] for row in rows if row[3] == "uid" and row[5] == package}
    if len(app_uids) != 1:
        raise HarnessError("BatteryStats could not identify one app UID")
    uid = app_uids.pop()
    clock = next((row for row in rows if row[1:4] == ["0", "l", "bt"] and len(row) >= 10), None)
    if clock is None or not all(clock[index].isdecimal() for index in (4, 5, 9)):
        raise HarnessError("BatteryStats did not provide the current battery interval")
    wakeups = 0
    power = None
    for row in rows:
        if row[1:3] != [uid, "l"]:
            continue
        if row[3] == "wua":
            if not row[5].isdecimal():
                raise HarnessError("BatteryStats returned an invalid wakeup alarm count")
            wakeups += int(row[5])
        elif row[3:5] == ["pwi", "uid"]:
            if not re.fullmatch(DISPLAY_NUMBER, row[5]):
                raise HarnessError("BatteryStats returned an invalid UID power estimate")
            power = decimal_number(row[5])
    return {"interval": (uid, clock[4], clock[9]), "battery_realtime_ms": int(clock[5]),
            "uid_wakeup_alarms": wakeups, "uid_estimated_mah": power}


def read_power(adb, package):
    try:
        return parse_batterystats(adb.shell("dumpsys", "batterystats", "-c", package), package)
    except HarnessError:
        return None


def power_delta(before, after):
    if before is None or after is None:
        return {"status": "unverified", "reason": "app BatteryStats unavailable"}
    elapsed = after["battery_realtime_ms"] - before["battery_realtime_ms"]
    wakeups = after["uid_wakeup_alarms"] - before["uid_wakeup_alarms"]
    if before["interval"] != after["interval"] or elapsed < 0 or wakeups < 0:
        return {"status": "unverified", "reason": "BatteryStats interval changed"}
    if elapsed == 0:
        return {"status": "unverified", "reason": "on-battery time did not advance"}
    first, last = before["uid_estimated_mah"], after["uid_estimated_mah"]
    estimate = round(last - first, 6) if first is not None and last is not None and last >= first else None
    return {"status": "estimated" if estimate is not None else "alarms_only", "battery_realtime_ms": elapsed,
            "uid_wakeup_alarms": wakeups, "uid_estimated_mah": estimate}


LOG_LINE = re.compile(r"^\S+\s+\S+\s+(\d+)\s+\d+\s+[VDIWEFS]\s+([^:]+):\s*(.*)$")
CREDENTIAL_VALUE = r'''("[^"\r\n]*"|'[^'\r\n]*'|\[[^\]\r\n]*\]|<[^>\r\n]*>|[^\s;,'"\[\]<>}]+)'''
CREDENTIAL_FIELDS = {
    "authorization": r"authorization",
    "cookie": r"(?:set-)?cookie",
    "session_cookie": r"(?:SUBP?|WBPSESS)",
    "xsrf_token": r"(?:x-)?(?:xsrf(?:[_-]?token)?|csrf[_-]?token)",
}
CREDENTIALS = {
    key: re.compile(rf'''(?<![\w-])(?:{names})["']?\s*[:=]\s*'''
                    + (r"(?:Bearer\s+)?" if key == "authorization" else "")
                    + CREDENTIAL_VALUE, re.I)
    for key, names in CREDENTIAL_FIELDS.items()
}
MASKED = re.compile(r"(?:\*+|redacted|masked|null|none|true|false|bearer|present|absent|empty|<empty>)?", re.I)
CODEC = r"(?:c2|omx)\.[A-Za-z0-9_.-]+"


def credential_counts(message):
    for category, pattern in CREDENTIALS.items():
        for match in pattern.finditer(message):
            value = match[1].strip("\"'[]<> ")
            if category == "cookie" and "=" in value:
                value = value.split("=", 1)[1].strip("\"'[]<> ")
            if category == "authorization":
                value = re.sub(r"^Bearer\s+", "", value, flags=re.I).strip("[]<> ")
            if not MASKED.fullmatch(value):
                yield category


def scan_logcat(output, initial_pids, package=PACKAGE):
    process = re.escape(package) + r"(?::[\w.-]+)?"
    crash_event = re.compile(rf"^\[\s*\d+,\s*\d+,\s*{process}\s*,")
    process_started = re.compile(rf"^\[\s*\d+,\s*(\d+),\s*\d+,\s*{process}\s*,")
    runtime_process = re.compile(rf"^Process:\s*{process},\s*PID:\s*(\d+)\b")
    native_process = re.compile(rf">>>\s+{process}\s+<<<")
    entries = [(int(match[1]), match[2].strip(), match[3]) for line in output.splitlines()
               if (match := LOG_LINE.fullmatch(line))]
    pids = set(initial_pids)
    for _, tag, message in entries:
        if tag in ("am_proc_start", "AndroidRuntime"):
            pattern = process_started if tag == "am_proc_start" else runtime_process
            if match := pattern.match(message):
                pids.add(int(match[1]))
    credentials = Counter()
    decoders = {}
    crash_signals = anr_signals = app_log_lines = 0
    for pid, tag, message in entries:
        app_event = tag in ("am_crash", "am_anr") and crash_event.match(message)
        if app_event:
            crash_signals += tag == "am_crash"
            anr_signals += tag == "am_anr"
        if tag == "DEBUG" and native_process.search(message):
            crash_signals += 1
        if pid not in pids:
            continue
        app_log_lines += 1
        credentials.update(credential_counts(message))
        if (tag == "AndroidRuntime" and message.startswith("FATAL EXCEPTION:")) or (
            tag == "libc" and message.startswith("Fatal signal ")
        ):
            crash_signals += 1
        first_frame = "event=onRenderedFirstFrame" in message
        initialized = tag == "EventLogger" and message.startswith("videoDecoderInitialized ")
        if first_frame or initialized:
            match = re.search(rf"\b({CODEC})\b", message, re.I)
            if match:
                name = match[1]
                decoder = decoders.setdefault(name, {"name": name, "hardware_accelerated": None, "first_frame": False})
                decoder["first_frame"] |= first_frame
                hardware = re.search(r"\bhardwareAccelerated=(true|false)\b", message)
                if hardware:
                    decoder["hardware_accelerated"] = hardware[1] == "true"
    return {"app_log_lines": app_log_lines, "crash_signals": crash_signals, "anr_signals": anr_signals,
            "credential_matches": dict(credentials), "video_decoders": list(decoders.values())}


def logcat_start(adb):
    since = adb.shell("date", "+%s.%N").strip()
    if not re.fullmatch(r"\d+\.\d{9}", since):
        raise HarnessError("could not read the device clock for scoped Logcat collection")
    return since


def app_pids(adb, package=PACKAGE):
    pids = {int(pid) for pid in adb.shell("pidof", package).split() if pid.isdecimal()}
    if not pids:
        raise HarnessError("the app process was unavailable after launch")
    return pids


def collect_app_logs(adb, since, pids, package=PACKAGE):
    logcat = adb.text("logcat", "-d", "-v", "threadtime", "-b", "main", "-b", "system",
                      "-b", "crash", "-b", "events", "-T", since)
    return scan_logcat(logcat, pids, package)


def scroll_viewport(xml, package):
    candidates = []
    for _, node in app_nodes(xml, package):
        match = BOUNDS.fullmatch(node.get("bounds", ""))
        if node.get("scrollable") == "true" and match:
            left, top, right, bottom = map(int, match.groups())
            if right > left and bottom > top:
                candidates.append((left, top, right, bottom))
    if not candidates:
        raise HarnessError("the app window did not expose a scrollable fixture list")
    return max(candidates, key=lambda box: (box[2] - box[0]) * (box[3] - box[1]))


def visible_content(xml, viewport, package):
    left, top, right, bottom = viewport
    entries = []
    for _, node in app_nodes(xml, package):
        label = node.get("text") or node.get("content-desc")
        match = BOUNDS.fullmatch(node.get("bounds", ""))
        if label and match:
            x1, y1, x2, y2 = map(int, match.groups())
            if x1 < right and x2 > left and y1 < bottom and y2 > top:
                entries.append((label, match[0]))
    return entries


def fixture_post_ids(entries):
    return sorted({int(match[1]) for label, _ in entries
                   if (match := re.search(r"模拟性能样本 (\d+)", label))})


def measure_scroll(adb, options):
    package = options.package
    xml = active_ui(adb, package)
    viewport = scroll_viewport(xml, package)
    left, top, right, bottom = viewport
    x = (left + right) // 2
    low = top + (bottom - top) * 4 // 5
    high = top + (bottom - top) // 5

    def fling(start, end):
        adb.shell("input", "swipe", str(x), str(start), str(x), str(end), str(options.swipe_ms))
        time.sleep(options.fling_interval)

    # Verify the fixture actually moves before resetting the frame counters.
    initial = visible_content(xml, viewport, package)
    fling(low, high)
    if initial == visible_content(active_ui(adb, package), viewport, package):
        raise HarnessError("the fixture viewport did not move during the scroll probe")
    fling(high, low)
    adb.shell("dumpsys", "gfxinfo", package, "reset")
    traversal = None
    if package == BENCHMARK_PACKAGE:
        start_ids = fixture_post_ids(initial)
        for _ in range(options.rounds):
            fling(low, high)
        turn_ids = fixture_post_ids(visible_content(active_ui(adb, package), viewport, package))
        for _ in range(options.rounds):
            fling(high, low)
        # The final UI read happens after collecting graphics counters.
        gfx = parse_gfxinfo(adb.shell("dumpsys", "gfxinfo", package, "framestats"), package)
        end_ids = fixture_post_ids(visible_content(active_ui(adb, package), viewport, package))
        if not (start_ids and end_ids and (not turn_ids or max(turn_ids) < min(start_ids))):
            raise HarnessError("benchmark did not traverse from the profile fixture feed through older posts and back")
        traversal = {"starting_post_ids": start_ids, "turnaround_post_ids": turn_ids, "ending_post_ids": end_ids}
        return gfx, traversal
    for _ in range(options.rounds):
        fling(low, high)
        fling(high, low)
    return parse_gfxinfo(adb.shell("dumpsys", "gfxinfo", package, "framestats"), package), traversal


def fixture_video_tap(adb, package, options):
    for _ in range(5):
        xml = active_ui(adb, package)
        viewport = scroll_viewport(xml, package)
        for _, node in app_nodes(xml, package):
            label = node.get("content-desc", "")
            bounds = BOUNDS.fullmatch(node.get("bounds", ""))
            if label.startswith("播放视频") and bounds:
                left, top, right, bottom = map(int, bounds.groups())
                if viewport[1] <= top < bottom <= viewport[3] and bottom - top >= 40:
                    return (left + right) // 2, (top + bottom) // 2
        left, top, right, bottom = viewport
        x = (left + right) // 2
        height = bottom - top
        adb.shell("input", "swipe", str(x), str(top + height * 3 // 4), str(x),
                  str(top + height // 4), "500")
        time.sleep(options.fling_interval)
    raise HarnessError("could not find a visible fixture video tile")


def summarize_startups(samples):
    return {key: {"median": statistics.median(sample[key] for sample in samples),
                  "max": max(sample[key] for sample in samples)}
            for key in ("total_time_ms", "wait_time_ms")} if samples else {}


def print_perf_report(report):
    rows = []
    for key, values in report["startup_summary"].items():
        rows.append((key, f"{values['median']:g} / {values['max']:g}", "median / max"))
    gfx = report["gfxinfo"]
    if gfx:
        rows += [("Rendered frames", str(gfx["total_frames"]), ""), ("Janky frames", str(gfx["janky_frames"]), ""),
                 ("Jank (%)", f"{gfx['jank_pct']:.2f}", report["budgets"]["max_jank_pct"])]
        rows += [(f"{key} (ms)", f"{value:g}", report["budgets"]["max_p95_ms"] if key == "p95" else "")
                 for key, value in gfx["percentiles_ms"].items()]
    if report["memory"] and report["memory_before_scroll"]:
        rows += [(key, f"{report['memory_before_scroll'][key]:.2f} / {value:.2f}", "before / after scroll")
                 for key, value in report["memory"].items()]
    if report["idle_power"] and report["idle_power"]["status"] != "unverified":
        rows.append(("Idle UID wakeup alarms", str(report["idle_power"]["uid_wakeup_alarms"]), "background BatteryStats delta"))
    power = report["power"]
    if power["status"] == "unverified":
        rows.append(("BatteryStats", "unverified", power["reason"]))
    else:
        estimate = power["uid_estimated_mah"]
        rows += [("UID wakeup alarms", str(power["uid_wakeup_alarms"]), "BatteryStats delta"),
                 ("UID estimate (mAh)", f"{estimate:g}" if estimate is not None else "unavailable", "BatteryStats delta")]
    if report["logs"]:
        logs = report["logs"]
        rows += [("Crash signals", str(logs["crash_signals"]), 0), ("ANR signals", str(logs["anr_signals"]), 0),
                 ("Credential matches", str(sum(logs["credential_matches"].values())), 0),
                 ("Video decoder", report["video_evidence"], "")]
    print(f"{'Metric':<24} {'Observed':>18}  {'Budget / detail'}")
    for label, value, budget in rows:
        print(f"{label:<24} {value:>18}  {'' if budget is None else budget}")
    for failure in report["failures"]:
        print(f"FAIL: {failure}", file=sys.stderr)


def benchmark_compilation(adb, package):
    details = adb.shell("dumpsys", "package", package)
    flags = re.search(r"^\s*flags=\[([^\]]+)\]", details, re.M)
    if not flags or "DEBUGGABLE" in flags[1].split():
        raise HarnessError("the installed benchmark must be non-debuggable")
    art = adb.shell("pm", "art", "dump", package)
    if not re.search(r"\[status=speed-profile\].*\[primary-abi\]", art):
        raise HarnessError("ART has not compiled the benchmark APK with a profile")
    return "speed-profile"


def run_perf(adb, options):
    output = options.output_dir
    output.mkdir(parents=True, exist_ok=True)
    package = options.package
    playback_requested = options.video_tap or options.fixture_video
    report = {"device": options.serial, "package": package, "loopback_requested": True,
              "scroll_rounds": options.rounds, "startup_runs": [], "gfxinfo": None, "memory": None,
              "memory_before_scroll": None, "idle_power": None, "logs": None, "video_evidence": "unverified",
              "compilation_filter": None, "scroll_traversal": None, "failures": [],
              "power": {"status": "unverified", "reason": "performance capture incomplete"},
              "budgets": {"max_jank_pct": options.max_jank_pct, "max_p95_ms": options.max_p95_ms}}
    failures = report["failures"]
    pids = set()
    since = None
    try:
        since = logcat_start(adb)
        if package == BENCHMARK_PACKAGE:
            report["compilation_filter"] = benchmark_compilation(adb, package)
        power_before = read_power(adb, package)
        for _ in range(3):
            adb.shell("am", "force-stop", package)
            report["startup_runs"].append(launch(adb, package))
            pids.update(app_pids(adb, package))
            time.sleep(options.settle_seconds)
        report["memory_before_scroll"] = parse_meminfo(adb.shell("dumpsys", "meminfo", package))
        report["gfxinfo"], report["scroll_traversal"] = measure_scroll(adb, options)
        report["memory"] = parse_meminfo(adb.shell("dumpsys", "meminfo", package))
        if playback_requested:
            if package == BENCHMARK_PACKAGE:
                adb.shell("am", "force-stop", package)
                launch(adb, package)
                pids.update(app_pids(adb, package))
                time.sleep(options.settle_seconds)
            tap = options.video_tap or fixture_video_tap(adb, package, options)
            adb.shell("input", "tap", *(str(coordinate) for coordinate in tap))
            time.sleep(options.settle_seconds)
        report["power"] = power_delta(power_before, read_power(adb, package))
        if options.idle_seconds:
            adb.shell("input", "keyevent", "KEYCODE_HOME")
            idle_before = read_power(adb, package)
            time.sleep(options.idle_seconds)
            report["idle_power"] = power_delta(idle_before, read_power(adb, package))
            if report["idle_power"]["status"] == "unverified":
                failures.append("could not verify application UID wakeups during background idle")
            elif report["idle_power"]["uid_wakeup_alarms"]:
                failures.append("the application scheduled a wakeup alarm during background idle")
    except HarnessError as error:
        failures.append(str(error))
    if since is not None:
        try:
            report["logs"] = collect_app_logs(adb, since, pids, package)
        except HarnessError as error:
            failures.append(str(error))
    report["startup_summary"] = summarize_startups(report["startup_runs"])
    if gfx := report["gfxinfo"]:
        if options.max_jank_pct is not None and gfx["jank_pct"] > options.max_jank_pct:
            failures.append("jank percentage exceeded budget")
        if options.max_p95_ms is not None and gfx["percentiles_ms"]["p95"] > options.max_p95_ms:
            failures.append("p95 frame time exceeded budget")
    if logs := report["logs"]:
        if logs["crash_signals"] or logs["anr_signals"]:
            failures.append("Logcat recorded an app crash or ANR")
        if logs["credential_matches"]:
            failures.append("Logcat recorded a possible credential leak")
        if any(decoder["first_frame"] for decoder in logs["video_decoders"]):
            report["video_evidence"] = "first_frame"
        elif logs["video_decoders"]:
            report["video_evidence"] = "decoder_initialized"
        if playback_requested and not any(decoder["first_frame"] and decoder["hardware_accelerated"] is True
                                         for decoder in logs["video_decoders"]):
            failures.append("Logcat did not confirm a hardware-decoded first frame")
    report["passed"] = not failures
    write_json(output / "perf_report.json", report)
    print_perf_report(report)
    print(f"Performance {'PASS' if report['passed'] else 'FAIL'} | {output}")
    return 0 if report["passed"] else 1


def nonnegative_number(value):
    number = float(value)
    if not math.isfinite(number) or number < 0:
        raise argparse.ArgumentTypeError("must be a finite nonnegative number")
    return number


def positive_int(value):
    number = int(value)
    if number <= 0:
        raise argparse.ArgumentTypeError("must be a positive integer")
    return number


def build_parser():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--serial", "--device", default="emulator-5554", help="ADB device serial (default: emulator-5554)")
    common.add_argument("--adb", help="path to the ADB executable")
    common.add_argument("--loopback", action="store_true", default=True,
                        help="pass the loopback intent extra (always enabled)")
    common.add_argument("--settle-seconds", type=nonnegative_number, default=2.0,
                        help="time for fixtures to render after starting or tapping video (default: 2)")

    matrix = commands.add_parser("matrix", parents=[common], help="capture screenshots and UiAutomator bounds")
    matrix.add_argument("--form", action="extend", nargs="+", choices=FORMS, help="limit display forms")
    matrix.add_argument("--theme", action="extend", nargs="+", choices=THEMES, help="limit system themes")
    matrix.add_argument("--motion", action="extend", nargs="+", choices=MOTIONS, help="limit animator scales")
    matrix.add_argument("--output-dir", type=Path, default=Path("artifacts/matrix"))
    matrix.set_defaults(run=run_matrix)

    perf = commands.add_parser("perf", parents=[common], help="capture startup, scrolling, memory and Logcat summaries")
    perf.add_argument("--package", choices=(PACKAGE, BENCHMARK_PACKAGE), default=PACKAGE,
                      help="installed fixture target package")
    perf.add_argument("--rounds", type=positive_int, default=8, help="flings per direction (default: 8)")
    perf.add_argument("--idle-seconds", type=nonnegative_number, default=0,
                      help="background idle interval for the UID wakeup check (default: disabled)")
    perf.add_argument("--swipe-ms", type=positive_int, default=140, help="duration of each fling gesture (default: 140)")
    perf.add_argument("--fling-interval", type=nonnegative_number, default=0.5,
                      help="seconds for the fling to coast (default: 0.5)")
    perf.add_argument("--max-jank-pct", type=nonnegative_number)
    perf.add_argument("--max-p95-ms", type=nonnegative_number)
    playback = perf.add_mutually_exclusive_group()
    playback.add_argument("--video-tap", type=int, nargs=2, metavar=("X", "Y"),
                          help="tap a visible fixture video after frame and memory sampling")
    playback.add_argument("--fixture-video", action="store_true", help="find and play a visible fixture video tile")
    perf.add_argument("--output-dir", type=Path, default=Path("artifacts/perf"))
    perf.set_defaults(run=run_perf)
    return parser


def main(argv=None):
    parser = build_parser()
    options = parser.parse_args(argv)
    try:
        adb = Adb(options.adb or find_adb(), options.serial)
        if adb.text("get-state").strip() != "device":
            raise HarnessError("the ADB device is not ready")
        return options.run(adb, options)
    except HarnessError as error:
        print(f"Error: {error}", file=sys.stderr)
    except OSError:
        print("Error: could not write the report output", file=sys.stderr)
    except KeyboardInterrupt:
        print("Capture interrupted", file=sys.stderr)
        return 130
    return 1


if __name__ == "__main__":
    sys.exit(main())
