#!/usr/bin/env python3
import json
import subprocess
import tempfile
import unittest

class KpiGateTest(unittest.TestCase):
    def test_accepts_values_inside_all_limits(self):
        values = {
            "cloud_first_partial_p95_ms": 699, "local_first_partial_p95_ms": 1199,
            "cloud_translation_p95_ms": 1999, "local_translation_p95_ms": 2999,
            "battery_percent_per_hour": 17.9, "flagship_cpu_mean_percent": 34.9,
            "midrange_cpu_mean_percent": 54.9, "crash_rate_percent": 0.29,
            "bluetooth_fallback_success_percent": 99.1, "weak_network_continuity_percent": 95.1,
        }
        with tempfile.NamedTemporaryFile(mode="w", suffix=".json") as target:
            json.dump(values, target); target.flush()
            result = subprocess.run(["scripts/check_kpi.py", target.name], capture_output=True)
        self.assertEqual(0, result.returncode, result.stderr.decode())

if __name__ == "__main__": unittest.main()
