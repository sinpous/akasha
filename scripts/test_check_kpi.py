#!/usr/bin/env python3
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("check_kpi.py")
VALID_VALUES = {
    "cloud_first_partial_p95_ms": 699,
    "local_first_partial_p95_ms": 1199,
    "cloud_translation_p95_ms": 1999,
    "local_translation_p95_ms": 2999,
    "battery_percent_per_hour": 17.9,
    "flagship_cpu_mean_percent": 34.9,
    "midrange_cpu_mean_percent": 54.9,
    "crash_rate_percent": 0.29,
    "bluetooth_fallback_success_percent": 99.1,
    "weak_network_continuity_percent": 95.1,
}


class KpiGateTest(unittest.TestCase):
    def run_file(self, values):
        with tempfile.NamedTemporaryFile(mode="w", suffix=".json") as target:
            json.dump(values, target)
            target.flush()
            return subprocess.run(
                [sys.executable, SCRIPT, target.name],
                capture_output=True,
                text=True,
                check=False,
            )

    def test_accepts_values_inside_all_limits(self):
        result = self.run_file(VALID_VALUES)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("KPI gate passed\n", result.stdout)

    def test_rejects_values_on_strict_thresholds(self):
        thresholds = {
            "cloud_first_partial_p95_ms": 700,
            "local_first_partial_p95_ms": 1200,
            "cloud_translation_p95_ms": 2000,
            "local_translation_p95_ms": 3000,
            "battery_percent_per_hour": 18,
            "flagship_cpu_mean_percent": 35,
            "midrange_cpu_mean_percent": 55,
            "crash_rate_percent": 0.3,
            "bluetooth_fallback_success_percent": 99,
            "weak_network_continuity_percent": 95,
        }
        for name, threshold in thresholds.items():
            with self.subTest(name=name):
                result = self.run_file({**VALID_VALUES, name: threshold})
                self.assertEqual(1, result.returncode)
                self.assertIn(name, result.stderr)

    def test_rejects_missing_values(self):
        values = dict(VALID_VALUES)
        values.pop("battery_percent_per_hour")
        result = self.run_file(values)
        self.assertEqual(1, result.returncode)
        self.assertIn("missing KPI values: battery_percent_per_hour", result.stderr)

    def test_rejects_non_numeric_and_non_finite_values(self):
        for value in (True, "17", None, float("nan"), float("inf")):
            with self.subTest(value=value):
                result = self.run_file({**VALID_VALUES, "battery_percent_per_hour": value})
                self.assertEqual(1, result.returncode)
                self.assertIn("must be a finite JSON number", result.stderr)

    def test_rejects_values_outside_metric_domains(self):
        for name in VALID_VALUES:
            with self.subTest(name=name, value=-1):
                result = self.run_file({**VALID_VALUES, name: -1})
                self.assertEqual(1, result.returncode)
                self.assertIn("must be non-negative", result.stderr)

        for name in (
            "bluetooth_fallback_success_percent",
            "weak_network_continuity_percent",
        ):
            with self.subTest(name=name, value=100.1):
                result = self.run_file({**VALID_VALUES, name: 100.1})
                self.assertEqual(1, result.returncode)
                self.assertIn("must not exceed 100 percent", result.stderr)

    def test_rejects_non_object_and_malformed_json(self):
        result = self.run_file([])
        self.assertEqual(1, result.returncode)
        self.assertIn("must be a JSON object", result.stderr)

        result = subprocess.run(
            [sys.executable, SCRIPT, "-"],
            input="{",
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(2, result.returncode)
        self.assertIn("invalid KPI input", result.stderr)

    def test_reads_compact_json_from_stdin_for_ci(self):
        result = subprocess.run(
            [sys.executable, SCRIPT, "-"],
            input=json.dumps(VALID_VALUES),
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(0, result.returncode, result.stderr)


if __name__ == "__main__":
    unittest.main()
