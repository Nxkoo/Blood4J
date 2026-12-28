import importlib.util
import os
from pathlib import Path
import random
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("reverse_bench", Path(__file__).with_name("run.py"))
bench = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bench)


class BenchmarkOracleTest(unittest.TestCase):
    def test_base_and_mutation_oracle_match_brute_force(self):
        def brute_count(data):
            return sum(b != 0 for b in data)

        def brute_sum(data):
            return sum(int.from_bytes(bytes([b]), signed=True) for b in data)

        for data in (bytes([0]), bytes([255, 128, 0, 1]), random.Random(417).randbytes(103)):
            for method, brute in zip(bench.METHODS, (brute_count, brute_sum)):
                self.assertEqual(brute(data), bench.base_results(data)[method])
                at = 314159 % len(data)
                changed = bytearray(data)
                check = 0
                for i in range(35):
                    if i == 15:
                        check = 0
                    changed[at] ^= 1
                    value = brute(changed)
                    changed[at] ^= 1
                    check = (check * 33 + value) % (1 << 64)
                    at = (at + 104729 + (value % 8)) % len(changed)
                self.assertEqual(data, bytes(changed))
                self.assertEqual(check, bench.expected_warm(data, method, brute(data), 15, 20))

    def test_parser_rejects_wrong_or_missing_results(self):
        bench.parse_cold("-2", -2)
        self.assertEqual(123, bench.parse_warm("CHECK 16 NS 123", 16))
        for invalid in ("", "CHECK 19 NS 123", "CHECK 16 NS 0", "CHECK 16 NS -1", "CHECK 16 NS 123\nnoise"):
            with self.assertRaises(RuntimeError):
                bench.parse_warm(invalid, 16)
        with self.assertRaises(RuntimeError):
            bench.parse_cold("2", -2)


class PeakMemoryTest(unittest.TestCase):
    def test_rss_parser_rejects_invalid_or_unreported_values(self):
        self.assertEqual(4096 * 1024, bench.linux_peak("4096\n"))
        for invalid in ("", "0", "NaN", "1.0", "100 MB", "12\n14", "-1"):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                bench.linux_peak(invalid)
        for value in (None, 0, -10, 0.5, True):
            with self.subTest(value=value), self.assertRaises(RuntimeError):
                bench.checked_peak(value)

    def test_reports_explicitly_skipped_or_unavailable_without_fake_samples(self):
        self.assertEqual({"status": "skipped", "reason": "--memory-pairs 0", "passed_output_checks": 0},
                         bench.measure_memory(None, {}, 0, None, None, None))
        with patch.object(bench, "memory_backend", return_value=(None, None, "no monitor")):
            self.assertEqual({"status": "unavailable", "reason": "no monitor", "passed_output_checks": 0},
                             bench.measure_memory(None, {}, 1, None, None, None))

    def test_separate_runner_validates_every_checksum_and_retains_exit_status(self):
        base = {method: 17 for method in bench.METHODS}
        check = {method: 29 for method in bench.METHODS}
        def commands(method, mode, impl):
            return [method, mode, impl]
        def memory_run(command, *_):
            return ("17" if command[1] == "cold" else "CHECK 29 NS 300",
                    0, 4096 if command[2] == "java" else 2048)
        with patch.object(bench, "memory_backend", return_value=("peak_metric", "real API", None)):
            with patch.object(bench, "run_memory", side_effect=memory_run) as run:
                report = bench.measure_memory(None, {}, 2, commands, base, check)
                self.assertEqual("measured", report["status"])
                self.assertEqual(report["passed_output_checks"], 16)
                self.assertEqual(run.call_count, 16)
                for row in report["samples"]:
                    for impl in ("java", "native"):
                        self.assertEqual(row[impl]["exit_code"], 0)
                        self.assertEqual(row[impl]["verified_result" if row["mode"] == "cold"
                                                  else "verified_checksum_u64"], "17" if row["mode"] == "cold" else "29")
                        self.assertNotIn("wall_ns", row[impl])
                for row in report["summary"]:
                    self.assertEqual(row["paired_median_java_over_native"], 2)
                    self.assertEqual(row["native_lower_peak_pairs"], 2)
            with patch.object(bench, "run_memory", return_value=("16", 0, 2048)):
                with self.assertRaisesRegex(RuntimeError, "cold result mismatch"):
                    bench.measure_memory(None, {}, 1, commands, base, check)
            with patch.object(bench, "run_memory", side_effect=lambda command, *_:
                              ("17" if command[1] == "cold" else "CHECK 28 NS 300", 0, 2048)):
                with self.assertRaisesRegex(RuntimeError, "checksum mismatch"):
                    bench.measure_memory(None, {}, 1, commands, base, check)

    def test_real_process_peak_and_exit_failure_when_backend_exists(self):
        with tempfile.TemporaryDirectory() as tmp:
            cwd, env = Path(tmp), os.environ.copy()
            metric, _, reason = bench.memory_backend(cwd, env)
            if metric is None:
                self.skipTest(reason)
            stdout, code, peak = bench.run_memory(
                [sys.executable, "-c", "x=bytearray(2*1048576);x[::4096]=b'x'*(len(x)//4096);print(42)"],
                cwd, env, metric)
            self.assertEqual(("42", 0), (stdout, code))
            self.assertGreater(peak, 0)
            with self.assertRaisesRegex(RuntimeError, "memory run exited 7"):
                bench.run_memory([sys.executable, "-c", "raise SystemExit(7)"], cwd, env, metric)
            with self.assertRaises(subprocess.TimeoutExpired):
                bench.run_memory([sys.executable, "-c", "import time; time.sleep(5)"], cwd, env, metric, timeout=.1)


if __name__ == "__main__":
    unittest.main()
