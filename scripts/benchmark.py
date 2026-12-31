#!/usr/bin/env python3
"""Compare the SAT planner with HSP (PDDL4J A* planner) on the benchmarks.

For each domain (blocksworld, depots, gripper, logistics) and each problem, the
script runs both planners, records the total runtime reported by the planner
(parsing + encoding + searching, in seconds) and the makespan (number of
actions of the plan), and stores everything in results/results.csv.

Then it draws 8 figures (4 domains x 2 metrics) in results/figures/: problems
are on the X axis, ordered from the simplest to the most difficult for HSP
(increasing HSP runtime, problems not solved by HSP at the end), and the two
planners are on the Y axis.

Usage (from the root of the repository, after compiling the planner):

    javac -d classes -cp "lib/*" src/fr/uga/pddl4j/examples/sat/*.java
    python3 scripts/benchmark.py                  # run everything + plots
    python3 scripts/benchmark.py -t 120 -j 2      # timeout 120 s, 2 runs in parallel
    python3 scripts/benchmark.py -d gripper       # a single domain
    python3 scripts/benchmark.py --plot-only      # re-draw from results.csv

Only the Python standard library and matplotlib are needed.
"""

import argparse
import csv
import os
import re
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DOMAINS = ["blocksworld", "depots", "gripper", "logistics"]
PLANNERS = ["HSP", "SAT"]
CLASSPATH_SEP = ";" if os.name == "nt" else ":"
FIELDS = ["domain", "problem", "planner", "solved", "valid", "runtime", "wallclock", "makespan"]

PLAN_LINE = re.compile(r"^\s*\d+:\s*\(")
TOTAL_TIME = re.compile(r"([\d.]+)\s+seconds total time")


def command(planner, domain_file, problem_file, timeout, xmx):
    """Returns the command line running a planner on a problem."""
    if planner == "SAT":
        cp = CLASSPATH_SEP.join([os.path.join(ROOT, "classes"), os.path.join(ROOT, "lib", "*")])
        return ["java", f"-Xmx{xmx}", "-cp", cp, "fr.uga.pddl4j.examples.sat.SAT",
                domain_file, problem_file, "-t", str(timeout)] + (
                # VAL/Validate is a Linux binary: no validation on Windows
                ["--no-validation"] if os.name == "nt"
                else ["-V", os.path.join(ROOT, "VAL", "Validate")])
    cp = os.path.join(ROOT, "lib", "*")
    return ["java", f"-Xmx{xmx}", "-cp", cp, "fr.uga.pddl4j.planners.statespace.HSP",
            domain_file, problem_file, "-t", str(timeout)]


def validate(domain_file, problem_file, actions):
    """Checks a plan (list of '(action args)' strings) with VAL. Returns True if valid."""
    validator = os.path.join(ROOT, "VAL", "Validate")
    if os.name == "nt" or not os.access(validator, os.X_OK):
        return None
    plan_file = os.path.join(ROOT, "results", f"tmp_{os.getpid()}_{time.time_ns()}.plan")
    with open(plan_file, "w") as f:
        f.write("\n".join(actions) + "\n")
    try:
        out = subprocess.run([validator, domain_file, problem_file, plan_file],
                             capture_output=True, text=True, timeout=120).stdout
        return "Plan valid" in out
    except (subprocess.TimeoutExpired, OSError):
        return None
    finally:
        os.remove(plan_file)


def run(planner, domain, problem, timeout, xmx):
    """Runs a planner on a problem and returns a result row (dict)."""
    domain_file = os.path.join(ROOT, "benchmarks", domain, "domain.pddl")
    problem_file = os.path.join(ROOT, "benchmarks", domain, problem + ".pddl")
    row = {"domain": domain, "problem": problem, "planner": planner,
           "solved": False, "valid": "", "runtime": "", "wallclock": "", "makespan": ""}
    start = time.time()
    try:
        out = subprocess.run(command(planner, domain_file, problem_file, timeout, xmx),
                             capture_output=True, text=True, timeout=timeout + 60).stdout
    except subprocess.TimeoutExpired:
        out = ""
    row["wallclock"] = round(time.time() - start, 3)

    actions = [line.split(":", 1)[1].split("[")[0].strip() for line in out.splitlines()
               if PLAN_LINE.match(line)]
    actions = ["(" + " ".join(a.strip("() ").split()) + ")" for a in actions]
    match = TOTAL_TIME.search(out)
    solved = bool(actions) or "found plan" in out
    if solved and match:
        row["solved"] = True
        row["runtime"] = float(match.group(1))
        row["makespan"] = len(actions)
        if planner == "SAT":
            row["valid"] = ("VAL: the plan is VALID" in out) if os.name != "nt" else None
        else:
            row["valid"] = validate(domain_file, problem_file, actions)
    return row


def problems_of(domain):
    """Returns the problems of a domain, sorted by name (p01, p02, ...)."""
    folder = os.path.join(ROOT, "benchmarks", domain)
    return sorted(f[:-5] for f in os.listdir(folder) if f.endswith(".pddl") and f != "domain.pddl")


def run_domain(domain, planner, args, writer, lock):
    """Runs a planner on all the problems of a domain. Stops after
    args.max_failures consecutive failures (problems are numbered by increasing
    size, so the following ones are assumed to fail too)."""
    failures = 0
    for problem in problems_of(domain):
        if failures >= args.max_failures:
            row = {"domain": domain, "problem": problem, "planner": planner, "solved": False,
                   "valid": "", "runtime": "", "wallclock": "skipped", "makespan": ""}
        else:
            row = run(planner, domain, problem, args.timeout, args.xmx)
            failures = 0 if row["solved"] else failures + 1
        with lock:
            writer.writerow(row)
            sys.stdout.write(f"{domain:12s} {problem:4s} {planner:3s} solved={row['solved']!s:5s} "
                             f"valid={row['valid']!s:5s} time={row['runtime']!s:8s} "
                             f"length={row['makespan']}\n")
            sys.stdout.flush()


def benchmark(args):
    """Runs all the planners on all the problems and writes results.csv."""
    import threading
    os.makedirs(os.path.join(ROOT, "results"), exist_ok=True)
    lock = threading.Lock()
    with open(args.csv, "w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=FIELDS)
        writer.writeheader()

        class Flushing:
            def writerow(self, row):
                writer.writerow(row)
                f.flush()

        with ThreadPoolExecutor(max_workers=args.jobs) as pool:
            futures = [pool.submit(run_domain, d, p, args, Flushing(), lock)
                       for d in args.domains for p in PLANNERS]
            for fut in futures:
                fut.result()


def load(csv_file):
    """Loads results.csv: returns {domain: {planner: {problem: row}}}."""
    data = {}
    with open(csv_file) as f:
        for row in csv.DictReader(f):
            row["solved"] = row["solved"] == "True"
            data.setdefault(row["domain"], {}).setdefault(row["planner"], {})[row["problem"]] = row
    return data


def plot(args):
    """Draws the 8 figures (one per domain and per metric)."""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    plt.rcParams.update({"font.size": 12})
    data = load(args.csv)
    out_dir = os.path.join(ROOT, "results", "figures")
    os.makedirs(out_dir, exist_ok=True)
    style = {"HSP": dict(color="#2a6fdb", marker="o"), "SAT": dict(color="#e0812b", marker="s")}

    for domain in [d for d in DOMAINS if d in data]:
        hsp = data[domain].get("HSP", {})
        problems = sorted(problems_of(domain),
                          key=lambda p: (not hsp.get(p, {}).get("solved", False),
                                         float(hsp[p]["runtime"]) if hsp.get(p, {}).get("solved") else 0,
                                         p))
        x = list(range(len(problems)))
        for metric, label in [("runtime", "Total runtime (s, log scale)"),
                              ("makespan", "Makespan (number of actions)")]:
            fig, ax = plt.subplots(figsize=(10.5, 3.4))
            for planner in PLANNERS:
                rows = data[domain].get(planner, {})
                xs, ys, fx = [], [], []
                for i, p in enumerate(problems):
                    r = rows.get(p)
                    if r and r["solved"]:
                        xs.append(i)
                        ys.append(float(r[metric]))
                    else:
                        fx.append(i)
                n = len(xs)
                ax.plot(xs, ys, linestyle="-", linewidth=1.4, markersize=5,
                        label=f"{planner} ({n}/{len(problems)} solved)", **style[planner])
                if metric == "runtime" and fx:
                    ax.scatter(fx, [args.timeout] * len(fx), marker="x", color=style[planner]["color"],
                               s=30, label=f"{planner}: not solved (timeout)")
            if metric == "runtime":
                ax.set_yscale("log")
                ax.axhline(args.timeout, color="grey", linestyle=":", linewidth=1)
            ax.set_xticks(x)
            ax.set_xticklabels(problems, rotation=60, fontsize=9)
            ax.set_xlabel("Problems, ordered from the simplest to the most difficult for HSP")
            ax.set_ylabel(label)
            ax.set_title(f"{domain} - {metric}")
            ax.grid(True, alpha=0.3)
            # legend outside the plot (on the right) so that it never hides a point
            ax.legend(fontsize=10, loc="upper left", bbox_to_anchor=(1.01, 1.0), borderaxespad=0)
            fig.tight_layout()
            for ext in ("png", "pdf"):
                fig.savefig(os.path.join(out_dir, f"{domain}_{metric}.{ext}"), dpi=150)
            plt.close(fig)
    print(f"Figures written in {out_dir}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-t", "--timeout", type=int, default=60, help="timeout per run in seconds (default 60)")
    parser.add_argument("-j", "--jobs", type=int, default=1, help="number of runs in parallel (default 1)")
    parser.add_argument("-d", "--domains", nargs="+", default=DOMAINS, choices=DOMAINS)
    parser.add_argument("--xmx", default="3g", help="maximum Java heap (default 3g)")
    parser.add_argument("--max-failures", type=int, default=3,
                        help="skip the remaining problems of a domain after this number of "
                             "consecutive failures of a planner (default 3)")
    parser.add_argument("--csv", default=os.path.join(ROOT, "results", "results.csv"))
    parser.add_argument("--plot-only", action="store_true", help="only draw the figures from the CSV")
    args = parser.parse_args()
    if not args.plot_only:
        benchmark(args)
    plot(args)


if __name__ == "__main__":
    main()
