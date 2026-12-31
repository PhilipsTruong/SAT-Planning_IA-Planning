# pddl_sat_planner

SAT planner for PDDL4J (AI Planning lab, Exercise 1): the planning problem is
encoded into a CNF formula, solved with SAT4J, and the model is decoded into a
plan. The planner is then compared with HSP (the A* planner of PDDL4J).

- **Author:** TRUONG TRAN PHUC TIN
- **Repository:** https://github.com/PhilipsTruong/SAT-Planning_IA-Planning
- **Report:** [`report/Report_TRUONG-TRAN-PHUC-TIN.pdf`](report/Report_TRUONG-TRAN-PHUC-TIN.pdf)
- **Based on the lab skeleton:** https://github.com/gaspard-quenard/pddl_sat_planner
  (`SAT.java`, `Helpers.java`, `lib/`, `VAL/` and `benchmarks/` come from it; the files
  I created or modified are listed below).

## Source files (`src/fr/uga/pddl4j/examples/sat/`)

- `SAT.java`: the planner (main loop, call to SAT4J, plan validation with VAL).
  Provided, not modified.
- `SATEncoding.java`: the encoding and decoding, **completed** (see below).
- `Helpers.java`: how to access the fluents, actions, initial state and goal of
  a problem, and how to display them.

## Content

- `lib/pddl4j-4.0.0.jar`: PDDL parser / problem instantiation.
- `lib/org.ow2.sat4j.core-2.3.6.jar`: SAT solver (SAT4J).
- `VAL/Validate`: plan validator (Linux binary).
- `benchmarks/`: domains and problems.
- `scripts/benchmark.py`: comparison with HSP.
- `results/`: benchmark results (CSV) and the 8 figures.
- `report/`: the report (PDF).

## Compile

```bash
javac -d classes -cp "lib/*" src/fr/uga/pddl4j/examples/sat/*.java
```

## Run

```bash
java -cp "classes:lib/*" fr.uga.pddl4j.examples.sat.SAT benchmarks/gripper/domain.pddl benchmarks/gripper/p01.pddl -i
```

Options:

- `-i, --info`: display the fluents, actions, initial state and goal of the problem.
- `-t <seconds>`: timeout (default 600).
- `-V, --validator <path>`: path to VAL Validate (default `VAL/Validate`).
- `--no-validation`: do not check the plan with VAL.
- `-h`: help.

At the end, the plan found is checked with VAL: `VAL: the plan is VALID` or
`VAL: the plan is INVALID` (followed by the reason given by VAL).

## Submission (Exercise 1)

### Files created or modified

| File | Status | Content |
|---|---|---|
| `src/fr/uga/pddl4j/examples/sat/SATEncoding.java` | **modified** | All methods completed: numbering of the SAT variables, encoding of the initial state, the goal, the actions (preconditions and effects), the explanatory frame axioms and the mutual exclusion of actions, and decoding of the model into a plan. The code is documented with Javadoc. |
| `scripts/benchmark.py` | created | Comparison script, SAT planner vs HSP, on the 4 benchmarks (total runtime and makespan, plans checked with VAL). Produces `results/results.csv` and the 8 figures. |
| `results/results.csv`, `results/figures/*` | created | My results (60 s timeout). |
| `report/Report_TRUONG-TRAN-PHUC-TIN.pdf` | created | Report: encoding, results table, the 8 figures and analysis (which planner is best). |
| `README.md` | modified | This section. |
| `.gitignore` | modified | Also ignores Python caches and local IDE files. |
| `.gitattributes` | created | Keeps LF line endings for the Python script and marks binary files. |

`SAT.java` and `Helpers.java` were not modified.

### Encoding (summary)

Linear encoding with explanatory frame axioms (Ghallab, Nau & Traverso,
chapter 7), with at most one action per step. With F fluents and A actions,
the variable of fluent `f` at step `t` is `t*F + f + 1`, and the variable of
action `a` at step `t` is `(n+1)*F + t*A + a + 1`. For "at most one action per
step", I use the pairwise encoding from the course (`¬a ∨ ¬b`) when A ≤ 200,
and otherwise Sinz's sequential counter encoding, which is equivalent but uses
3A clauses per step instead of about A²/2. The choice can be forced with
`-Dsat.amo=pairwise` or `-Dsat.amo=sequential`.

### Running

Linux / macOS (classpath separator `:`):

```bash
javac -d classes -cp "lib/*" src/fr/uga/pddl4j/examples/sat/*.java
java -cp "classes:lib/*" fr.uga.pddl4j.examples.sat.SAT benchmarks/gripper/domain.pddl benchmarks/gripper/p01.pddl
```

Windows (classpath separator `;`):

```bat
javac -d classes -cp "lib/*" src/fr/uga/pddl4j/examples/sat/*.java
java -cp "classes;lib/*" fr.uga.pddl4j.examples.sat.SAT benchmarks/gripper/domain.pddl benchmarks/gripper/p01.pddl --no-validation
```

(`VAL/Validate` is a Linux binary: on Windows, use `--no-validation`.)

Comparison with HSP (Python 3 + matplotlib). The script handles paths and the
classpath separator itself, so it runs on both Linux and Windows (on Windows,
plans are not checked with VAL):

```bash
python3 scripts/benchmark.py -t 60 -j 2      # all domains, 2 runs in parallel
python3 scripts/benchmark.py -d gripper -t 30
python3 scripts/benchmark.py --plot-only     # redraw the figures from the CSV
```

### Results (60 s timeout)

| Domain | Problems | Solved by HSP | Solved by SAT |
|---|---|---|---|
| blocksworld | 35 | 24 | 14 |
| depots | 22 | 9 | 2 |
| gripper | 20 | 5 | 3 |
| logistics | 28 | 15 | 10 |

All the plans found are valid according to VAL. HSP is better on all 4
domains: it solves more problems, faster, and its plans are never longer. See
the [report](report/Report_TRUONG-TRAN-PHUC-TIN.pdf) for the figures and the
analysis.
