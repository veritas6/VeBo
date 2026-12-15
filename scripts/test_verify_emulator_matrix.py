import io
import json
import struct
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import verify_emulator_matrix as harness


class IsolatedLaunchTest(unittest.TestCase):
    def test_scenario_state_requires_isolation_and_valid_version(self):
        from unittest.mock import Mock

        adb = Mock()
        scope = "a" * 32
        for options in ({"message_read_id": scope}, {"dm_read_stage": "initial"},
                        {"dm_read_stage": "dynamic"}, {"dm_read_stage": "long-incoming"},
                        {"pip_diagnostics": True},
                        {"mute_comparison": True},
                        {"fixture_storage_id": scope},
                        {"isolated_loopback": True, "fixture_storage_id": "../bad"},
                        {"reading_bc": True},
                        {"profile_relations": True},
                        {"detail_pages": True},
                        {"reading_time_order": True},
                        {"account_trial": True},
                        {"isolated_loopback": True, "account_trial": True},
                        {"isolated_loopback": True, "account_trial": True, "fixture_storage_id": scope,
                         "package": harness.BENCHMARK_PACKAGE},
                        {"isolated_loopback": True, "reading_time_order": True, "reading_bc": True},
                        {"isolated_loopback": True, "reading_time_order": True, "mute_comparison": True},
                        {"reading_bc": True, "reading_b_calibrated": True},
                        {"isolated_loopback": True, "reading_b_calibrated": True},
                        {"isolated_loopback": True, "message_read_id": "bad"},
                        {"isolated_loopback": True, "dm_read_stage": "bad"}):
            with self.subTest(options=options), self.assertRaises(harness.HarnessError):
                harness.launch(adb, **options)
        adb.shell.assert_not_called()
        adb.shell.return_value = "Status: ok\nTotalTime: 100\nWaitTime: 110\n"
        for stage in ("replacement", "dynamic", "dynamic-replaced", "long-incoming"):
            harness.launch(adb, isolated_loopback=True, message_read_id=scope, dm_read_stage=stage)
            args = adb.shell.call_args.args
            self.assertEqual(scope, args[args.index("fixture_message_read_id") + 1])
            self.assertEqual(stage, args[args.index("fixture_dm_read_stage") + 1])
        harness.launch(adb, isolated_loopback=True, pip_diagnostics=True)
        args = adb.shell.call_args.args
        self.assertEqual("true", args[args.index("pip_diagnostics") + 1])
        harness.launch(adb, isolated_loopback=True, mute_comparison=True)
        args = adb.shell.call_args.args
        self.assertEqual("true", args[args.index("fixture_mute_comparison") + 1])
        harness.launch(adb, isolated_loopback=True, fixture_storage_id=scope)
        args = adb.shell.call_args.args
        self.assertEqual(scope, args[args.index("fixture_storage_id") + 1])
        harness.launch(adb, isolated_loopback=True, reading_bc=True)
        args = adb.shell.call_args.args
        for flag in ("loopback", "isolated_loopback", "fixture_reading_bc", "reading_geometry_once"):
            self.assertEqual("true", args[args.index(flag) + 1])
        self.assertNotIn("fixture_reading_b_calibrated", args)
        harness.launch(adb, isolated_loopback=True, reading_bc=True, reading_b_calibrated=True)
        args = adb.shell.call_args.args
        for flag in ("fixture_reading_bc", "reading_geometry_once", "fixture_reading_b_calibrated"):
            self.assertEqual("true", args[args.index(flag) + 1])
        harness.launch(adb, isolated_loopback=True, profile_relations=True)
        args = adb.shell.call_args.args
        self.assertEqual("true", args[args.index("fixture_profile_relations") + 1])
        harness.launch(adb, isolated_loopback=True, detail_pages=True)
        args = adb.shell.call_args.args
        self.assertEqual("true", args[args.index("fixture_detail_pages") + 1])
        harness.launch(adb, isolated_loopback=True, reading_time_order=True)
        args = adb.shell.call_args.args
        self.assertEqual("true", args[args.index("fixture_reading_time_order") + 1])
        self.assertNotIn("fixture_reading_bc", args)
        self.assertNotIn("reading_geometry_once", args)
        harness.launch(adb, isolated_loopback=True, fixture_storage_id=scope, account_trial=True)
        args = adb.shell.call_args.args
        self.assertEqual("true", args[args.index("fixture_account_trial") + 1])
        self.assertEqual(scope, args[args.index("fixture_storage_id") + 1])


class MetricsTests(unittest.TestCase):
    def test_gfxinfo_prefers_legacy_jank_and_cpu_percentiles_over_other_processes(self):
        output = """** Graphics info for pid 8 [com.weiboreopen.app:aux] **
Total frames rendered: 5
Janky frames: 5 (100%)
** Graphics info for pid 9 [com.weiboreopen.app] **
Total frames rendered: 1,200
Janky frames (legacy): 120 (10.00%)
Janky frames: 31 (2.58%)
50th percentile: 7ms
90th percentile: 12ms
95th percentile: 15.5ms
99th percentile: 23ms
95th gpu percentile: 8ms
"""
        result = harness.parse_gfxinfo(output)
        self.assertEqual(result["total_frames"], 1200)
        self.assertEqual(result["janky_frames"], 31)
        self.assertAlmostEqual(result["jank_pct"], 100 * 31 / 1200)
        self.assertEqual(result["reported_jank_pct"], 2.58)
        self.assertEqual(result["percentiles_ms"], {"p50": 7, "p90": 12, "p95": 15.5, "p99": 23})

    def test_gfxinfo_accepts_localized_labels_and_legacy_only_count(self):
        output = """渲染总帧数：４０
卡顿帧数（旧版）：2（5.00％）
第50百分位：7 毫秒
第90百分位：12 毫秒
第95百分位：15,5 毫秒
第99百分位：22 毫秒
"""
        result = harness.parse_gfxinfo(output)
        self.assertEqual(result["jank_pct"], 5)
        self.assertEqual(result["jank_source"], "legacy")
        self.assertEqual(result["percentiles_ms"], {"p50": 7, "p90": 12, "p95": 15.5, "p99": 22})

    def test_framestats_fallback_excludes_flagged_unfinished_and_repeated_frames(self):
        output = """Total frames rendered: 3
Janky frames: 1
50th percentile: 10ms
---PROFILEDATA---
Flags,IntendedVsync,FrameCompleted,
0,100000000,110000000,
0,120000000,135000000,
0,150000000,174000000,
1,180000000,800000000,
0,190000000,9223372036854775807,
---PROFILEDATA---
---PROFILEDATA---
Flags,IntendedVsync,FrameCompleted,
0,120000000,135000000,
---PROFILEDATA---
"""
        result = harness.parse_gfxinfo(output)
        self.assertEqual(result["framestats_sample_count"], 3)
        self.assertEqual(result["percentiles_ms"], {"p50": 10, "p90": 24, "p95": 24, "p99": 24})
        self.assertEqual(result["percentile_sources"]["p50"], "gfxinfo_summary")
        self.assertEqual(result["percentile_sources"]["p95"], "framestats")

    def test_gfxinfo_rejects_zero_frames_and_missing_percentiles(self):
        for output in (
            "Total frames rendered: 0\nJanky frames: 0 (0%)",
            "Total frames rendered: 10\nJanky frames: 0 (0%)",
        ):
            with self.subTest(output=output), self.assertRaises(harness.HarnessError):
                harness.parse_gfxinfo(output)

    def test_meminfo_reads_summary_in_mib_and_ignores_table_values(self):
        output = """Native Heap 4444 4470 2894
Dalvik Heap 7000 7000 0
App Summary
                      Pss(KB)                       Rss(KB)
                       ------                        ------
           Java Heap:    2048                         4096
         Native Heap:    4096                         8192
            Graphics:       0                            0
           TOTAL PSS:   12345            TOTAL RSS: 123456       TOTAL SWAP PSS: 0
"""
        self.assertEqual(harness.parse_meminfo(output), {
            "total_pss_mib": 12345 / 1024, "native_heap_mib": 4,
            "java_heap_mib": 2, "graphics_mib": 0,
        })

    def test_meminfo_accepts_older_summary_and_rejects_missing_graphics(self):
        output = "Java Heap: 1,024\nNative Heap: 512\nGraphics: 2,048\nTOTAL: 4096 TOTAL SWAP PSS: 0"
        self.assertEqual(harness.parse_meminfo(output)["total_pss_mib"], 4)
        with self.assertRaises(harness.HarnessError):
            harness.parse_meminfo(output.replace("Graphics:", "Unknown:"))

    def test_startup_reads_total_and_wait_only_from_successful_cold_start(self):
        self.assertEqual(harness.parse_startup("Status: ok\nLaunchState: COLD\nTotalTime: 154\nWaitTime: 160\nComplete"), {
            "total_time_ms": 154, "wait_time_ms": 160,
        })
        for status in ("Status: timeout", "Status: ok\nLaunchState: HOT"):
            with self.subTest(status=status), self.assertRaises(harness.HarnessError):
                harness.parse_startup(f"{status}\nTotalTime: 154\nWaitTime: 160")

    def test_benchmark_requires_non_debuggable_primary_abi_profile_compilation(self):
        class PackageAdb:
            def __init__(self, flags, art):
                self.flags = flags
                self.art = art

            def shell(self, *command):
                return self.flags if command[0] == "dumpsys" else self.art

        package = harness.BENCHMARK_PACKAGE
        flags = "    flags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]"
        compiled = "    x86_64: [status=speed-profile] [reason=cmdline] [primary-abi]"
        self.assertEqual(harness.benchmark_compilation(PackageAdb(flags, compiled), package), "speed-profile")
        for invalid_flags, invalid_art in (
            (flags.replace("HAS_CODE", "HAS_CODE DEBUGGABLE"), compiled),
            (flags, compiled.replace("speed-profile", "verify")),
            (flags, compiled.replace("primary-abi", "secondary-abi")),
        ):
            with self.subTest(art=invalid_art, flags=invalid_flags), self.assertRaises(harness.HarnessError):
                harness.benchmark_compilation(PackageAdb(invalid_flags, invalid_art), package)

    def test_batterystats_delta_uses_only_app_uid_and_detects_counter_reset(self):
        before = """9,0,i,uid,10209,com.weiboreopen.app
9,0,l,bt,2,1000,1000,1100,1100,1795527195813
9,10209,l,wua,*walarm*:fixture,3
9,10209,l,pwi,uid,0.340,0,0.326,0
9,10880,l,wua,*walarm*:other,500
"""
        after = before.replace(",1000,1000,", ",1500,1500,").replace("fixture,3", "fixture,5").replace("uid,0.340", "uid,0.345")
        first = harness.parse_batterystats(before)
        last = harness.parse_batterystats(after)
        self.assertEqual(harness.power_delta(first, last), {
            "status": "estimated", "battery_realtime_ms": 500, "uid_wakeup_alarms": 2, "uid_estimated_mah": 0.005,
        })
        reset = harness.parse_batterystats(after.replace("1795527195813", "1795527197313"))
        self.assertEqual(harness.power_delta(first, reset)["status"], "unverified")


class UiAndLogTests(unittest.TestCase):
    def test_bounds_use_actual_width_and_report_only_geometry(self):
        xml = b'''<hierarchy><node package="com.weiboreopen.app" bounds="[0,0][720,100]" />
        <node package="com.weiboreopen.app" bounds="[10,20][721,99]" text="fixture" />
        <node package="android" bounds="[0,0][900,100]" />
        <node package="com.weiboreopen.app" bounds="[-1,0][700,20]" /></hierarchy>'''
        self.assertEqual(harness.inspect_ui(xml, 720)["horizontal_overflows"], [
            {"node": 2, "bounds": [10, 20, 721, 99]},
            {"node": 4, "bounds": [-1, 0, 700, 20]},
        ])
        with self.assertRaises(harness.HarnessError):
            harness.inspect_ui(b'<hierarchy><node package="android" /></hierarchy>', 720)

    def test_log_scan_reports_only_credential_categories_and_known_codec(self):
        log = """11-24 18:45:48.131  42  42 I Example : Cookie: fixture=value
11-24 18:45:48.132  42  42 I Example : SUBP = example; WBPSESS=example
11-24 18:45:48.133  42  42 I Example : "X-XSRF-TOKEN": "example_value"
11-24 18:45:48.134  42  42 I Example : Authorization: Bearer example_value
11-24 18:45:48.135  42  42 I Example : SUB=[REDACTED] XSRF-TOKEN=<masked> "Authorization": "Bearer [REDACTED]"
11-24 18:45:48.136  42  42 I Example : session has Cookie and XSRF metadata
11-24 18:45:48.137  42  42 I WeiboM0 : event=onRenderedFirstFrame decoder=c2.goldfish.h264.decoder hardwareAccelerated=true
11-24 18:45:48.138  88  88 I OtherApp : Cookie: fixture=unrelated
"""
        result = harness.scan_logcat(log, {42})
        self.assertEqual(result["credential_matches"], {
            "authorization": 1, "cookie": 1, "session_cookie": 2, "xsrf_token": 1,
        })
        self.assertEqual(result["video_decoders"], [{
            "name": "c2.goldfish.h264.decoder", "hardware_accelerated": True, "first_frame": True,
        }])
        self.assertNotIn("example", json.dumps(result))
        self.assertEqual(result["crash_signals"], 0)

    def test_benchmark_log_scope_ignores_main_package_and_uses_fixture_uid(self):
        package = harness.BENCHMARK_PACKAGE
        result = harness.scan_logcat(
            "11-24 18:45:48.105  90  90 I am_crash: [0,77,com.weiboreopen.app,0,error]\n"
            f"11-24 18:45:48.106  90  90 I am_anr: [0,78,{package}:worker,0,reason]",
            set(), package,
        )
        self.assertEqual(result["crash_signals"], 0)
        self.assertEqual(result["anr_signals"], 1)
        stats = harness.parse_batterystats(
            "9,0,i,uid,10209,com.weiboreopen.app\n"
            f"9,0,i,uid,10210,{package}\n"
            "9,0,l,bt,1,1000,1000,1100,1100,1795527195813\n"
            "9,10209,l,wua,*walarm*:main,5",
            package,
        )
        self.assertEqual(stats["interval"][0], "10210")
        self.assertEqual(stats["uid_wakeup_alarms"], 0)

    def test_log_scan_resolves_quick_crash_pid_from_activity_manager_events(self):
        log = """11-24 18:45:48.101  90  90 I am_proc_start: [0,77,10300,com.weiboreopen.app,activity,main]
11-24 18:45:48.102  77  77 E AndroidRuntime: FATAL EXCEPTION: main
11-24 18:45:48.103  77  77 E AndroidRuntime: Process: com.weiboreopen.app, PID: 77
11-24 18:45:48.104  77  77 I Example : x-xsrf-token=example
11-24 18:45:48.105  90  90 I am_crash: [0,77,com.weiboreopen.app,0,error]
11-24 18:45:48.106  90  90 I am_anr: [0,77,com.weiboreopen.app,0,reason]
11-24 18:45:48.107  88  88 E AndroidRuntime: FATAL EXCEPTION: main
11-24 18:45:48.108  88  88 E AndroidRuntime: Process: com.weiboreopen.app.other, PID: 88
"""
        result = harness.scan_logcat(log, set())
        self.assertEqual(result["crash_signals"], 2)
        self.assertEqual(result["anr_signals"], 1)
        self.assertEqual(result["credential_matches"], {"xsrf_token": 1})


class FakeAdb:
    def __init__(self, size=None, density=None, night="no", animation=None):
        self.values = {"size": size, "density": density, "night": night, "animation": animation}
        self.failed_restore = False
        self.commands = []
        self.log = "11-24 18:45:48.100  42  42 I App: started"

    def text(self, *command):
        self.commands.append(command)
        return self.log

    def shell(self, *command):
        self.commands.append(command)
        if command == ("date", "+%s.%N"):
            return "1795529166.221088012"
        if command == ("pidof", harness.PACKAGE):
            return "42"
        if command[:1] == ("wm",):
            _, key, *values = command
            initial = {"size": "1080x2400", "density": "420"}[key]
            if not values:
                output = f"Physical {key}: {initial}\n"
                if self.values[key] is not None:
                    output += f"Override {key}: {self.values[key]}\n"
                return output
            if self.failed_restore and key == "size" and values == ["reset"]:
                raise harness.HarnessError("size restore failed")
            self.values[key] = None if values == ["reset"] else values[0]
        if command[:3] == ("cmd", "uimode", "night"):
            if len(command) == 3:
                return f"Night mode: {self.values['night']}"
            self.values["night"] = command[-1]
        if command[:1] == ("settings",):
            operation = command[1]
            if operation == "get":
                return self.values["animation"] or "null"
            self.values["animation"] = command[-1] if operation == "put" else None
        return ""


class RestoreTests(unittest.TestCase):
    def test_capture_error_restores_factory_dimensions_and_effective_defaults(self):
        adb = FakeAdb()
        with self.assertRaisesRegex(RuntimeError, "capture failed"):
            with harness.preserve_display(adb):
                harness.configure_display(adb, "wide", "dark", "motion_reduced")
                raise RuntimeError("capture failed")
        self.assertEqual(adb.values, {"size": None, "density": None, "night": "no", "animation": None})
        self.assertIn(("wm", "size", "reset"), adb.commands)
        self.assertIn(("wm", "density", "reset"), adb.commands)

    def test_preserves_original_overrides_and_nondefault_theme_and_motion(self):
        adb = FakeAdb("1000x2000", "300", "auto", "0.5")
        before = adb.values.copy()
        with harness.preserve_display(adb):
            harness.configure_display(adb, "narrow", "light", "motion_on")
        self.assertEqual(adb.values, before)

    def test_failed_size_reset_still_restores_other_settings_and_reports_failure(self):
        adb = FakeAdb()
        with self.assertRaisesRegex(harness.HarnessError, "restore failed.*wm size"):
            with harness.preserve_display(adb):
                harness.configure_display(adb, "wide", "dark", "motion_reduced")
                adb.failed_restore = True
                raise ValueError("capture failed")
        self.assertEqual(adb.values, {"size": "1800x2200", "density": None, "night": "no", "animation": None})

    def test_reports_failed_restoration_if_shell_succeeds_without_applying_reset(self):
        adb = FakeAdb()
        real_shell = adb.shell
        with self.assertRaisesRegex(harness.HarnessError, "restore failed.*wm size"):
            with harness.preserve_display(adb):
                harness.configure_display(adb, "wide", "dark", "motion_reduced")
                withhold = ("wm", "size", "reset")
                adb.shell = lambda *command: "" if command == withhold else real_shell(*command)


class MatrixFlowTests(unittest.TestCase):
    def test_filtered_matrix_saves_reports_signals_overflow_and_restores_display(self):
        adb = FakeAdb()
        xml = b'<hierarchy><node package="com.weiboreopen.app" bounds="[0,0][721,1600]" /></hierarchy>'
        png = b'\x89PNG\r\n\x1a\n' + struct.pack(">I4sII", 13, b"IHDR", 720, 1600)
        with tempfile.TemporaryDirectory() as directory:
            options = harness.build_parser().parse_args([
                "matrix", "--form", "narrow", "--theme", "dark", "--motion", "motion_reduced",
                "--loopback", "--settle-seconds", "0", "--output-dir", directory,
            ])
            with (
                patch.object(harness, "launch", return_value={}),
                patch.object(harness, "active_ui", return_value=xml),
                patch.object(harness, "screenshot", return_value=png),
                patch("sys.stdout", new_callable=io.StringIO),
            ):
                self.assertEqual(harness.run_matrix(adb, options), 1)
            folder = Path(directory)
            report = json.loads((folder / "matrix_report.json").read_text(encoding="utf-8"))
            self.assertFalse(report["passed"])
            self.assertTrue(report["display_restored"])
            self.assertEqual(report["display_before"], report["display_after"])
            self.assertEqual(report["cases"][0]["horizontal_overflows"], [{"node": 1, "bounds": [0, 0, 721, 1600]}])
            self.assertEqual(report["logs"]["app_log_lines"], 1)
            self.assertEqual(len(report["cases"]), 1)
            self.assertEqual((folder / "narrow_dark_motion_reduced.png").read_bytes(), png)
            self.assertIn("narrow_dark_motion_reduced.png", (folder / "matrix_report.md").read_text(encoding="utf-8"))


    def test_matrix_rejects_credential_matches_without_exposing_values(self):
        adb = FakeAdb()
        adb.log = "11-24 18:45:48.100  42  42 I App: SUB=fixture-credential"
        xml = b'<hierarchy><node package="com.weiboreopen.app" bounds="[0,0][720,1600]" /></hierarchy>'
        png = b'\x89PNG\r\n\x1a\n' + struct.pack(">I4sII", 13, b"IHDR", 720, 1600)
        with tempfile.TemporaryDirectory() as directory:
            options = harness.build_parser().parse_args([
                "matrix", "--form", "narrow", "--theme", "light", "--motion", "motion_on",
                "--loopback", "--settle-seconds", "0", "--output-dir", directory,
            ])
            with (
                patch.object(harness, "launch", return_value={}),
                patch.object(harness, "active_ui", return_value=xml),
                patch.object(harness, "screenshot", return_value=png),
                patch("sys.stdout", new_callable=io.StringIO),
                patch("sys.stderr", new_callable=io.StringIO),
            ):
                self.assertEqual(harness.run_matrix(adb, options), 1)
            output = (Path(directory) / "matrix_report.json").read_text(encoding="utf-8")
        report = json.loads(output)
        self.assertTrue(report["display_restored"])
        self.assertEqual(report["cases"][0]["horizontal_overflows"], [])
        self.assertEqual(report["logs"]["credential_matches"], {"session_cookie": 1})
        self.assertNotIn("fixture-credential", output)


class FakePerfAdb:
    def __init__(self, start_fails=False):
        self.start_fails = start_fails
        self.commands = []
        self.launch_count = 0

    def shell(self, *command):
        self.commands.append(command)
        if command == ("date", "+%s.%N"):
            return "1795529166.221088012\n"
        if command[:2] == ("am", "start"):
            if self.start_fails:
                return "Status: timeout"
            self.launch_count += 1
            total_ms = [150, 500, 200][self.launch_count - 1]
            return f"Status: ok\nTotalTime: {total_ms}\nWaitTime: {total_ms + 7}"
        if command == ("pidof", harness.PACKAGE):
            return f"{40 + self.launch_count}\n"
        if command == ("dumpsys", "gfxinfo", harness.PACKAGE, "framestats"):
            return ("Total frames rendered: 200\nJanky frames: 11 (5.50%)\n"
                    "50th percentile: 8ms\n90th percentile: 13ms\n95th percentile: 17ms\n99th percentile: 23ms")
        if command == ("dumpsys", "meminfo", harness.PACKAGE):
            return "Java Heap: 1024\nNative Heap: 512\nGraphics: 0\nTOTAL PSS: 4096"
        return ""

    def text(self, *command):
        self.commands.append(command)
        if self.start_fails:
            return "11-24 18:45:48.105  90  90 I am_crash: [0,77,com.weiboreopen.app,0,error]"
        return ("11-24 18:45:48.137  43  43 I WeiboM0 : event=onRenderedFirstFrame "
                "decoder=c2.goldfish.h264.decoder hardwareAccelerated=true")


class PerfFlowTests(unittest.TestCase):
    @staticmethod
    def scrollable_ui(label):
        return f'''<hierarchy><node package="com.weiboreopen.app" scrollable="true" bounds="[0,40][720,1550]">
        <node package="com.weiboreopen.app" text="{label}" bounds="[0,100][720,900]" />
        </node></hierarchy>'''.encode()

    def test_perf_samples_real_gesture_sequence_and_fails_both_budgets(self):
        adb = FakePerfAdb()
        with tempfile.TemporaryDirectory() as directory:
            options = harness.build_parser().parse_args([
                "perf", "--rounds", "2", "--settle-seconds", "0", "--fling-interval", "0",
                "--max-jank-pct", "5", "--max-p95-ms", "16.6", "--video-tap", "10", "20",
                "--output-dir", directory,
            ])
            with (
                patch.object(harness, "active_ui", side_effect=[self.scrollable_ui("first"), self.scrollable_ui("second")]),
                patch("sys.stdout", new_callable=io.StringIO),
                patch("sys.stderr", new_callable=io.StringIO),
            ):
                self.assertEqual(harness.run_perf(adb, options), 1)
            report = json.loads((Path(directory) / "perf_report.json").read_text(encoding="utf-8"))
        self.assertEqual(report["startup_summary"], {
            "total_time_ms": {"median": 200, "max": 500}, "wait_time_ms": {"median": 207, "max": 507},
        })
        self.assertEqual(report["memory_before_scroll"], report["memory"])
        self.assertEqual(report["gfxinfo"]["jank_pct"], 5.5)
        self.assertEqual(report["video_evidence"], "first_frame")
        self.assertEqual(report["failures"], ["jank percentage exceeded budget", "p95 frame time exceeded budget"])
        launches = [command for command in adb.commands if command[:2] == ("am", "start")]
        self.assertEqual([command[-3:] for command in launches], [("--ez", "loopback", "true")] * 3)
        reset = adb.commands.index(("dumpsys", "gfxinfo", harness.PACKAGE, "reset"))
        flings = [command for command in adb.commands[reset:] if command[:2] == ("input", "swipe")]
        self.assertEqual(len(flings), 4)
        self.assertEqual(flings[0][3:6:2], flings[1][3:6:2][::-1])

    def test_perf_preserves_crash_evidence_when_the_app_dies_during_launch(self):
        adb = FakePerfAdb(start_fails=True)
        with tempfile.TemporaryDirectory() as directory:
            options = harness.build_parser().parse_args(["perf", "--output-dir", directory])
            with patch("sys.stdout", new_callable=io.StringIO), patch("sys.stderr", new_callable=io.StringIO):
                self.assertEqual(harness.run_perf(adb, options), 1)
            report = json.loads((Path(directory) / "perf_report.json").read_text(encoding="utf-8"))
        self.assertEqual(report["startup_runs"], [])
        self.assertEqual(report["logs"]["crash_signals"], 1)
        self.assertIn("Logcat recorded an app crash or ANR", report["failures"])


if __name__ == "__main__":
    unittest.main()
