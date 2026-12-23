#
# Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
# Copyright (c) 2025-2026 Oracle and/or its affiliates
#
# Licensed under the MIT License.
#

import math
import os
import re
import subprocess
import sys

from statistics import median_low
from enum import Enum
from dataclasses import dataclass, field

BENCHMARKS = [
    "Bounce",
    "CD",
    "DeltaBlue",
    "Havlak",
    "Json",
    "List",
    "Mandelbrot",
    "NBody",
    "Queens",
    "Permute",
    "Richards",
    "Sieve",
    "Storage",
    "Towers",
]

RE_LOG_LINE = re.compile(
    r"^(?:.*: )?([^\s]+)( [\w\.]+)?: iterations=([0-9]+) "
    + r"runtime: (?P<runtime>(\d+(\.\d*)?|\.\d+)([eE][-+]?\d+)?)"
    + r"(?P<unit>[mu])s"
)

RE_COMPILATION_SUMMARY_LINE = re.compile(
    r"\s*(.+?)\s*:\s*"
    r"count=\s*(\d+),\s*"
    r"sum=\s*(\d+),\s*"
    r"min=\s*(\d+),\s*"
    r"average=\s*([\d.]+),\s*"
    r"max=\s*(\d+),\s*"
    r"maxTarget=(.+)"
)

# Fallback for runners whose `lscpu` does not know the CPU, keyed by (implementer, part).
ARM_CPU_PARTS = {
    ("0x41", "0xd0c"): "Neoverse-N1",
    ("0x41", "0xd40"): "Neoverse-V1",
    ("0x41", "0xd49"): "Neoverse-N2",
    ("0x41", "0xd4f"): "Neoverse-V2",
    ("0x41", "0xd84"): "Neoverse-V3",
}

IS_PEAK = sys.argv[1] == "peak"
WARMUP_ITERATIONS = 50 if IS_PEAK else 6
PEAK_ITERATIONS = 200


def print_summary_with_truffle_compilations(results):
    print(
        '| Benchmark | [Min](# "Smallest value in ms") | [Med](# "Low median in ms") | [Max](# "Largest value in ms") | [:stopwatch:](# "Total time in mm:ss.ss") | [:fire:](# "First Stable Iteration") | [:bulb:](# "Compilations") | [:wastebasket:](# "Invalidations") | [:dna:](# "Splits") | [Nodes](# "Truffle Node Count") | [Tier 1](# "Tier 1: Total Code Size") | [Tier 2](# "Tier 2: Total Code Size") | [Memory](# "Peak RSS in MB") |'  # pylint: disable=line-too-long
    )
    print("|:-- | --:| --:| --:| -- | --:| --:| --:| --:| --:| --:| --:| --:| ")
    sums = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
    for r in results.values():
        r_min = r.min()
        r_median_low = r.median_low()
        r_max = r.max()
        r_time_s = r.time_s()
        print(
            f"| {r.bench_name} | {int(r_min)} | {int(r_median_low)} | {int(r_max)} | {mm_ss(r_time_s)} | {r.first_stable_iteration} | {r.compilations} | {r.invalidations} | {r.splits} | {r.node_count} | {r.t1_code_size} | {r.t2_code_size} | {r.peak_rss} |"
        )
        sums = [
            x + y
            for x, y in zip(
                sums,
                [
                    r_min,
                    r_median_low,
                    r_max,
                    r_time_s,
                    r.first_stable_iteration,
                    r.compilations,
                    r.invalidations,
                    r.splits,
                    r.node_count,
                    r.t1_code_size,
                    r.t2_code_size,
                    r.peak_rss,
                ],
            )
        ]
    print(
        f"| | {int(sums[0])} | {int(sums[1])} | {int(sums[2])} | {mm_ss(sums[3])} | {sums[4]} | {sums[5]} | {sums[6]} | {sums[7]} | {sums[8]} | {sums[9]} | {sums[10]} | {sums[11]} |"
    )


def print_simple_summary(results):
    print(
        '| Benchmark | [Min](# "Smallest value in ms") | [Med](# "Low median in ms") | [Max](# "Largest value in ms") | [:stopwatch:](# "Total time in mm:ss.ss") | [Memory](# "Peak RSS in MB") |'  # pylint: disable=line-too-long
    )
    print("|:-- | --:| --:| --:| -- | --:| ")
    sums = [
        0,
        0,
        0,
        0,
        0,
    ]
    for r in results.values():
        r_min = r.min()
        r_median_low = r.median_low()
        r_max = r.max()
        r_time_s = r.time_s()
        print(
            f"| {r.bench_name} | {int(r_min)} | {int(r_median_low)} | {int(r_max)} | {mm_ss(r_time_s)} | {r.peak_rss} |"
        )
        sums = [
            x + y
            for x, y in zip(
                sums,
                [
                    r_min,
                    r_median_low,
                    r_max,
                    r_time_s,
                    r.peak_rss,
                ],
            )
        ]
    print(
        f"| | {int(sums[0])} | {int(sums[1])} | {int(sums[2])} | {mm_ss(sums[3])} | {sums[4]} |"
    )


def mm_ss(seconds):
    minutes = int(seconds // 60)
    secs = seconds % 60
    return f"{minutes:02}:{secs:05.2f}"


def print_warmup(r):
    print(f"## {'Warmup' if IS_PEAK else 'Details'}")

    print(
        f"""
```mermaid
---
config:
    themeVariables:
        xyChart:
            plotColorPalette: '#1f77b4, #ff7f0e, #2ca02c, #d62728, #9467bd, #8c564b, #e377c2, #7f7f7f, #bcbd22, #17becf'
---
xychart-beta
    title "{'First ' if IS_PEAK else ''}{WARMUP_ITERATIONS} Iterations"
    y-axis "Time (in ms)" {min(min(r[bench_name].warmup_iterations()) for bench_name in BENCHMARKS)} --> {max(max(r[bench_name].warmup_iterations()) for bench_name in BENCHMARKS)}
    """
    )
    for bench_name in BENCHMARKS:
        warmup_values = r[bench_name].warmup_iterations()
        print(f"line [{', '.join([str(x) for x in warmup_values])}]")
    print(
        """
```
        """
    )


def print_steady(r):
    print("## Steady")

    for bench_name in BENCHMARKS:
        peak_values = r[bench_name].peak_iterations()
        num_peak_values = len(peak_values)
        print(
            f"""
```mermaid
---
config:
    xyChart:
        height: 300
    themeVariables:
        xyChart:
            plotColorPalette: '#1f77b4'
---
xychart-beta
    title "{bench_name}"
    x-axis "Last {num_peak_values} Iterations" {PEAK_ITERATIONS} --> {PEAK_ITERATIONS + num_peak_values}
    y-axis "Time (in ms)" {min(peak_values)} --> {max(peak_values)}
    line [{', '.join([str(x) for x in peak_values])}]
```
        """
        )


@dataclass
class Result:
    bench_name: str
    values: list[int] = field(default_factory=list)
    first_stable_iteration: int = -1
    compilations: int = -1
    invalidations: int = -1
    splits: int = -1
    node_count: int = -1
    t1_code_size: int = -1
    t2_code_size: int = -1
    peak_rss: float = -1

    def min(self):
        return min(self.values)

    def median_low(self):
        return median_low(self.values)

    def max(self):
        return max(self.values)

    def time_s(self):
        return round(sum(v / 1000 for v in self.values), 2)

    def warmup_iterations(self):
        return self.values[:WARMUP_ITERATIONS]

    def peak_iterations(self):
        return self.values[PEAK_ITERATIONS:]


class Phase(Enum):
    RUN_TIME = 1
    TRUFFLE_RUNTIME_STATS = 2
    TRUFFLE_AST_STATS = 3
    TRUFFLE_TIER_1 = 4
    TRUFFLE_TIER_2 = 5
    TIME_VERBOSE = 6


def get_result(bench_name):
    log_name = f"{bench_name}.log"
    if not os.path.isfile(log_name):
        return Result(bench_name)
    values = []
    first_stable_iteration = -1
    compilations = -1
    invalidations = -1
    splits = -1
    node_count = -1
    t1_code_size = -1
    t2_code_size = -1
    peak_rss = -1

    with open(log_name, encoding="utf-8") as file:
        iteration = 0
        phase = Phase.RUN_TIME
        for line in file:
            if phase == Phase.RUN_TIME:
                match = RE_LOG_LINE.match(line)
                if match:
                    iteration += 1
                    if bench_name != match.group(1):
                        raise AssertionError(
                            f"Unexpected bench_name (got {bench_name}; expected {match.group(1)})"
                        )
                    time = float(match.group("runtime"))
                    if match.group("unit") == "u":
                        time /= 1000
                    values.append(time)
                elif line.startswith("[engine] opt done"):
                    first_stable_iteration = iteration
                elif line.startswith("[engine] Truffle runtime statistics"):
                    phase = Phase.TRUFFLE_RUNTIME_STATS
                elif "Command being timed" in line:
                    phase = Phase.TIME_VERBOSE
            elif phase == Phase.TRUFFLE_RUNTIME_STATS:
                if "Compilations" in line:
                    compilations = int(line.split(":")[1].strip())
                if "Invalidated" in line:
                    invalidations = int(line.split(":")[1].strip())
                elif "Splits" in line:
                    splits = int(line.split(":")[1].strip())
                elif "AST node statistics" in line:
                    phase = Phase.TRUFFLE_AST_STATS
            elif phase == Phase.TRUFFLE_AST_STATS:
                if "Truffle node count" in line:
                    match = RE_COMPILATION_SUMMARY_LINE.match(line)
                    node_count = int(match.group(3))
                elif "Compilation Tier 1" in line:
                    phase = Phase.TRUFFLE_TIER_1
            elif phase == Phase.TRUFFLE_TIER_1:
                if "Code size" in line:
                    match = RE_COMPILATION_SUMMARY_LINE.match(line)
                    t1_code_size = int(match.group(3))
                elif "Data references" in line:
                    phase = Phase.TRUFFLE_TIER_2
            elif phase == Phase.TRUFFLE_TIER_2:
                if "Code size" in line:
                    match = RE_COMPILATION_SUMMARY_LINE.match(line)
                    t2_code_size = int(match.group(3))
                elif "Data references" in line:
                    phase = Phase.TIME_VERBOSE
            elif phase == Phase.TIME_VERBOSE:
                if "Maximum resident set size (kbytes): " in line:
                    peak_rss = math.ceil(float(line.split(": ")[1]) / 1000)
            else:
                raise ValueError(f"Unexpected phase: {phase}")

    return Result(
        bench_name,
        values,
        first_stable_iteration,
        compilations,
        invalidations,
        splits,
        node_count,
        t1_code_size,
        t2_code_size,
        peak_rss,
    )


def lscpu_fields():
    try:
        output = subprocess.run(
            ["lscpu"], capture_output=True, text=True, check=True, timeout=10
        ).stdout
    except (OSError, subprocess.SubprocessError):
        return {}
    fields = {}
    for line in output.splitlines():
        key, sep, value = line.partition(":")
        if sep:
            fields.setdefault(key.strip(), value.strip())
    return fields


def cpuinfo_field(name):
    try:
        with open("/proc/cpuinfo", encoding="utf-8") as file:
            for line in file:
                key, sep, value = line.partition(":")
                if sep and key.strip() == name:
                    return value.strip()
    except OSError:
        pass
    return None


def print_runner():
    # Hosted runners come with different CPUs, which makes a notable difference for the results.
    lscpu = lscpu_fields()
    cpu_part = cpuinfo_field("CPU part")
    cpu = (
        lscpu.get("Model name")
        or ARM_CPU_PARTS.get((cpuinfo_field("CPU implementer"), cpu_part))
        or lscpu.get("Architecture")
        or "unknown CPU"
    )
    if cpu_part:
        cpu += f" ({cpu_part})"
    parts = [cpu, f"{os.cpu_count()} cores"]
    image = " ".join(
        os.environ[name] for name in ("ImageOS", "ImageVersion") if os.environ.get(name)
    )
    if image:
        parts.append(image)
    print(f"**Runner:** {' · '.join(parts)}\n")


def main():
    results = {}
    has_truffle_compilations = False
    for bench_name in BENCHMARKS:
        result = get_result(bench_name)
        results[bench_name] = result
        has_truffle_compilations |= result.compilations >= 0

    print(f"# {'Peak' if IS_PEAK else 'Interpreter'} Performance Report\n")
    print_runner()
    if has_truffle_compilations:
        print_summary_with_truffle_compilations(results)
    else:
        print_simple_summary(results)
    print_warmup(results)
    if IS_PEAK:
        print_steady(results)

    return 0


if __name__ == "__main__":
    sys.exit(main())
