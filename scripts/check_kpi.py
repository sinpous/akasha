#!/usr/bin/env python3
import json
import sys

LIMITS = {
    "cloud_first_partial_p95_ms": (700, "max"),
    "local_first_partial_p95_ms": (1200, "max"),
    "cloud_translation_p95_ms": (2000, "max"),
    "local_translation_p95_ms": (3000, "max"),
    "battery_percent_per_hour": (18, "max"),
    "flagship_cpu_mean_percent": (35, "max"),
    "midrange_cpu_mean_percent": (55, "max"),
    "crash_rate_percent": (0.3, "max"),
    "bluetooth_fallback_success_percent": (99, "min"),
    "weak_network_continuity_percent": (95, "min"),
}

if len(sys.argv) != 2:
    raise SystemExit("usage: check_kpi.py <device-metrics.json>")
with open(sys.argv[1], encoding="utf-8") as source:
    values = json.load(source)
missing = sorted(set(LIMITS) - set(values))
if missing:
    raise SystemExit("missing KPI values: " + ", ".join(missing))
failed = []
for name, (limit, direction) in LIMITS.items():
    value = float(values[name])
    if (direction == "max" and value >= limit) or (direction == "min" and value <= limit):
        failed.append(f"{name}={value} target {direction} {limit}")
if failed:
    raise SystemExit("KPI gate failed:\n" + "\n".join(failed))
print("KPI gate passed")
