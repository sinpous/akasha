#!/usr/bin/env python3
import json
import math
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
PERCENT_VALUES = {
    "battery_percent_per_hour",
    "flagship_cpu_mean_percent",
    "midrange_cpu_mean_percent",
    "crash_rate_percent",
    "bluetooth_fallback_success_percent",
    "weak_network_continuity_percent",
}


def load_values(path):
    if path == "-":
        return json.load(sys.stdin)
    with open(path, encoding="utf-8") as source:
        return json.load(source)


def validate(values):
    if not isinstance(values, dict):
        return ["KPI document must be a JSON object"]

    problems = []
    missing = sorted(set(LIMITS) - set(values))
    if missing:
        problems.append("missing KPI values: " + ", ".join(missing))

    for name, (limit, direction) in LIMITS.items():
        if name not in values:
            continue
        raw_value = values[name]
        if isinstance(raw_value, bool) or not isinstance(raw_value, (int, float)):
            problems.append(f"{name} must be a finite JSON number")
            continue
        value = float(raw_value)
        if not math.isfinite(value):
            problems.append(f"{name} must be a finite JSON number")
            continue
        if value < 0:
            problems.append(f"{name} must be non-negative")
            continue
        if name in PERCENT_VALUES and value > 100:
            problems.append(f"{name} must not exceed 100 percent")
            continue
        if direction == "max" and value >= limit:
            problems.append(f"{name}={value:g} target < {limit}")
        elif direction == "min" and value <= limit:
            problems.append(f"{name}={value:g} target > {limit}")
    return problems


def main(argv):
    if len(argv) != 2:
        print("usage: check_kpi.py <device-metrics.json|->", file=sys.stderr)
        return 2
    try:
        values = load_values(argv[1])
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        print(f"invalid KPI input: {error}", file=sys.stderr)
        return 2

    problems = validate(values)
    if problems:
        print("KPI gate failed:\n" + "\n".join(problems), file=sys.stderr)
        return 1
    print("KPI gate passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
