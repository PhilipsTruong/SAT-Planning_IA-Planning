package fr.uga.pddl4j.examples.sat;

import fr.uga.pddl4j.plan.Plan;
import fr.uga.pddl4j.plan.SequentialPlan;
import fr.uga.pddl4j.problem.Problem;
import fr.uga.pddl4j.problem.operator.Action;
import fr.uga.pddl4j.problem.operator.Condition;
import fr.uga.pddl4j.problem.operator.Effect;
import fr.uga.pddl4j.util.BitVector;
import org.sat4j.core.Vec;
import org.sat4j.core.VecInt;
import org.sat4j.specs.IVecInt;

import java.util.ArrayList;
import java.util.List;

/**
 * Encoding of a planning problem into a SAT formula (CNF), and decoding of a
 * model of this formula into a plan.
 *
 * <p>
 * The formula for a plan of maximum size n must be satisfiable if and only if
 * there is a plan of at most n steps. The encoding follows the classical
 * "linear encoding with explanatory frame axioms" of Kautz &amp; Selman (see
 * Ghallab, Nau &amp; Traverso, <i>Automated Planning: Theory and Practice</i>,
 * chapter 7):
 * </p>
 * <ul>
 * <li><b>initial state</b>: every fluent of the initial state is true at step
 * 0, every other fluent is false at step 0 (closed world assumption);</li>
 * <li><b>goal</b>: the positive (resp. negative) goal fluents are true (resp.
 * false) at step n;</li>
 * <li><b>actions</b>: a<sub>t</sub> &rarr; pre(a)<sub>t</sub> &and;
 * add(a)<sub>t+1</sub> &and; &not;del(a)<sub>t+1</sub>;</li>
 * <li><b>explanatory frame axioms</b>: &not;f<sub>t</sub> &and;
 * f<sub>t+1</sub> &rarr; &or;{a<sub>t</sub> | f &isin; add(a)} and
 * f<sub>t</sub> &and; &not;f<sub>t+1</sub> &rarr; &or;{a<sub>t</sub> | f &isin;
 * del(a)};</li>
 * <li><b>complete exclusion axioms</b>: at most one action per step,
 * &not;a<sub>t</sub> &or; &not;b<sub>t</sub>.</li>
 * </ul>
 *
 * <p>
 * A step where no action is true is allowed (the state is then unchanged, as
 * imposed by the frame axioms). Hence, a model of the formula for size n may
 * contain fewer than n actions: the formula is satisfiable iff there exists a
 * plan of <i>at most</i> n actions.
 * </p>
 *
 * <p>
 * <b>Numbering of the SAT variables</b> (F = number of fluents, A = number of
 * actions, n = maximum size of the plan):
 * </p>
 * <ul>
 * <li>fluent f at step t (0 &le; t &le; n): t * F + f + 1;</li>
 * <li>action a at step t (0 &le; t &lt; n): (n + 1) * F + t * A + a + 1;</li>
 * <li>(only with the "sequential counter" at-most-one encoding, see below)
 * auxiliary variable s<sub>t,i</sub> (0 &le; i &lt; A - 1):
 * (n + 1) * F + n * A + t * (A - 1) + i + 1.</li>
 * </ul>
 *
 * <p>
 * <b>At-most-one encoding.</b> The pairwise encoding of the course (one binary
 * clause &not;a &or; &not;b per pair of actions) produces A(A-1)/2 clauses per
 * step, which becomes the bottleneck on large problems (e.g. 2,000 actions give
 * 2 million clauses per step). By default, the pairwise encoding is used when
 * A &le; {@value #PAIRWISE_THRESHOLD}, and the sequential counter encoding of
 * Sinz (2005), which is equivalent but only needs 3A clauses and A - 1
 * auxiliary variables per step, is used otherwise. The choice can be forced with
 * the Java system property <code>-Dsat.amo=pairwise</code> or
 * <code>-Dsat.amo=sequential</code>.
 * </p>
 */
public class SATEncoding {

    /**
     * Maximum number of actions for which the pairwise at-most-one encoding is
     * used by default.
     */
    public static final int PAIRWISE_THRESHOLD = 200;

    /**
     * The problem to encode.
     */
    private final Problem problem;

    /**
     * Number of fluents of the problem.
     */
    private final int nbFluents;

    /**
     * Number of actions of the problem.
     */
    private final int nbActions;

    /**
     * Whether the sequential counter encoding is used for "at most one action
     * per step" (otherwise the pairwise encoding is used).
     */
    private final boolean sequentialAmo;

    /**
     * For each action: indices of its positive preconditions.
     */
    private final int[][] prePos;

    /**
     * For each action: indices of its negative preconditions.
     */
    private final int[][] preNeg;

    /**
     * For each action: indices of its positive effects (add list).
     */
    private final int[][] effPos;

    /**
     * For each action: indices of its negative effects (delete list), without
     * the fluents that are also added by the action (in PDDL, add wins).
     */
    private final int[][] effNeg;

    /**
     * For each fluent: indices of the actions that add it.
     */
    private final int[][] adders;

    /**
     * For each fluent: indices of the actions that delete it.
     */
    private final int[][] deleters;

    /**
     * Creates the encoding of a problem. The preconditions and effects of the
     * actions are pre-computed once, as well as, for each fluent, the actions
     * that add or delete it (used by the frame axioms).
     *
     * @param problem the problem to encode.
     */
    public SATEncoding(Problem problem) {
        this.problem = problem;
        this.nbFluents = problem.getFluents().size();
        this.nbActions = problem.getActions().size();

        final String amo = System.getProperty("sat.amo", "auto");
        if (amo.equalsIgnoreCase("pairwise")) {
            this.sequentialAmo = false;
        } else if (amo.equalsIgnoreCase("sequential")) {
            this.sequentialAmo = true;
        } else {
            this.sequentialAmo = nbActions > PAIRWISE_THRESHOLD;
        }

        this.prePos = new int[nbActions][];
        this.preNeg = new int[nbActions][];
        this.effPos = new int[nbActions][];
        this.effNeg = new int[nbActions][];

        final List<List<Integer>> add = new ArrayList<>();
        final List<List<Integer>> del = new ArrayList<>();
        for (int f = 0; f < nbFluents; f++) {
            add.add(new ArrayList<>());
            del.add(new ArrayList<>());
        }

        for (int a = 0; a < nbActions; a++) {
            final Action action = problem.getActions().get(a);
            final Condition pre = action.getPrecondition();
            final Effect eff = action.getUnconditionalEffect();
            prePos[a] = toArray(pre.getPositiveFluents());
            preNeg[a] = toArray(pre.getNegativeFluents());
            effPos[a] = toArray(eff.getPositiveFluents());
            final BitVector neg = new BitVector(eff.getNegativeFluents());
            neg.andNot(eff.getPositiveFluents());
            effNeg[a] = toArray(neg);
            for (int f : effPos[a]) {
                add.get(f).add(a);
            }
            for (int f : effNeg[a]) {
                del.get(f).add(a);
            }
        }

        this.adders = new int[nbFluents][];
        this.deleters = new int[nbFluents][];
        for (int f = 0; f < nbFluents; f++) {
            adders[f] = add.get(f).stream().mapToInt(Integer::intValue).toArray();
            deleters[f] = del.get(f).stream().mapToInt(Integer::intValue).toArray();
        }
    }

    /**
     * Converts a BitVector into the array of the indices of its bits set to 1.
     *
     * @param bits the BitVector.
     * @return the indices of the bits set to 1.
     */
    private static int[] toArray(BitVector bits) {
        return Helpers.getFluentIndices(bits).stream().mapToInt(Integer::intValue).toArray();
    }

    // ==================================================================================
    // VARIABLES OF THE FORMULA
    // ==================================================================================

    /**
     * Returns the SAT variable representing that the fluent f is true at step t.
     *
     * @param f the index of the fluent.
     * @param t the time step (0 &le; t &le; sizePlan).
     * @return the SAT variable (a strictly positive integer).
     */
    private int fluentVar(int f, int t) {
        return t * nbFluents + f + 1;
    }

    /**
     * Returns the SAT variable representing that the action a is executed at
     * step t (i.e. between the states t and t + 1).
     *
     * @param a        the index of the action.
     * @param t        the time step (0 &le; t &lt; sizePlan).
     * @param sizePlan the maximum size of the plan.
     * @return the SAT variable (a strictly positive integer).
     */
    private int actionVar(int a, int t, int sizePlan) {
        return (sizePlan + 1) * nbFluents + t * nbActions + a + 1;
    }

    /**
     * Returns the auxiliary variable s(t, i) of the sequential counter encoding:
     * s(t, i) is true if one of the actions 0..i is executed at step t.
     *
     * @param i        the index of the counter (0 &le; i &lt; nbActions - 1).
     * @param t        the time step.
     * @param sizePlan the maximum size of the plan.
     * @return the SAT variable.
     */
    private int counterVar(int i, int t, int sizePlan) {
        return (sizePlan + 1) * nbFluents + sizePlan * nbActions + t * (nbActions - 1) + i + 1;
    }

    /**
     * Returns the number of variables of the formula for a plan of maximum size
     * sizePlan (used to initialize the SAT solver).
     *
     * @param sizePlan the maximum size of the plan.
     * @return the number of variables.
     */
    public int getNumberOfVariables(int sizePlan) {
        int nb = (sizePlan + 1) * nbFluents + sizePlan * nbActions;
        if (sequentialAmo && nbActions > 1) {
            nb += sizePlan * (nbActions - 1);
        }
        return nb;
    }

    // ==================================================================================
    // ENCODING
    // ==================================================================================

    /**
     * Adds a clause to the formula.
     *
     * @param clauses  the formula.
     * @param literals the literals of the clause.
     */
    private static void addClause(Vec<IVecInt> clauses, int... literals) {
        clauses.push(new VecInt(literals));
    }

    /**
     * Encodes the initial state: the fluents of the initial state are true at
     * step 0, all the other ones are false (closed world assumption).
     *
     * @param clauses the formula to which the clauses are added.
     */
    private void encodeInitialState(Vec<IVecInt> clauses) {
        final BitVector init = problem.getInitialState().getPositiveFluents();
        for (int f = 0; f < nbFluents; f++) {
            addClause(clauses, init.get(f) ? fluentVar(f, 0) : -fluentVar(f, 0));
        }
    }

    /**
     * Encodes the goal: the positive goal fluents are true and the negative goal
     * fluents are false at the last step. The other fluents are free.
     *
     * @param sizePlan the maximum size of the plan.
     * @param clauses  the formula to which the clauses are added.
     */
    private void encodeGoal(int sizePlan, Vec<IVecInt> clauses) {
        final Condition goal = problem.getGoal();
        for (int f : toArray(goal.getPositiveFluents())) {
            addClause(clauses, fluentVar(f, sizePlan));
        }
        for (int f : toArray(goal.getNegativeFluents())) {
            addClause(clauses, -fluentVar(f, sizePlan));
        }
    }

    /**
     * Encodes the actions: if an action is executed at step t, its preconditions
     * hold at step t and its effects hold at step t + 1. Each implication
     * a &rarr; (l1 &and; ... &and; lk) is written as the k binary clauses
     * (&not;a &or; li).
     *
     * @param sizePlan the maximum size of the plan.
     * @param clauses  the formula to which the clauses are added.
     */
    private void encodeActions(int sizePlan, Vec<IVecInt> clauses) {
        for (int t = 0; t < sizePlan; t++) {
            for (int a = 0; a < nbActions; a++) {
                final int av = actionVar(a, t, sizePlan);
                for (int f : prePos[a]) {
                    addClause(clauses, -av, fluentVar(f, t));
                }
                for (int f : preNeg[a]) {
                    addClause(clauses, -av, -fluentVar(f, t));
                }
                for (int f : effPos[a]) {
                    addClause(clauses, -av, fluentVar(f, t + 1));
                }
                for (int f : effNeg[a]) {
                    addClause(clauses, -av, -fluentVar(f, t + 1));
                }
            }
        }
    }

    /**
     * Encodes the explanatory frame axioms: if a fluent changes its value between
     * two consecutive time steps, an action that can cause this change was
     * executed.
     * <ul>
     * <li>&not;f<sub>t</sub> &and; f<sub>t+1</sub> &rarr; &or;{a<sub>t</sub> | f
     * &isin; add(a)}, i.e. the clause (f<sub>t</sub> &or; &not;f<sub>t+1</sub>
     * &or; a1<sub>t</sub> &or; ...);</li>
     * <li>f<sub>t</sub> &and; &not;f<sub>t+1</sub> &rarr; &or;{a<sub>t</sub> | f
     * &isin; del(a)}, i.e. the clause (&not;f<sub>t</sub> &or; f<sub>t+1</sub>
     * &or; b1<sub>t</sub> &or; ...).</li>
     * </ul>
     *
     * @param sizePlan the maximum size of the plan.
     * @param clauses  the formula to which the clauses are added.
     */
    private void encodeFrameAxioms(int sizePlan, Vec<IVecInt> clauses) {
        for (int t = 0; t < sizePlan; t++) {
            for (int f = 0; f < nbFluents; f++) {
                final int ft = fluentVar(f, t);
                final int ft1 = fluentVar(f, t + 1);

                final int[] becomesTrue = new int[2 + adders[f].length];
                becomesTrue[0] = ft;
                becomesTrue[1] = -ft1;
                for (int i = 0; i < adders[f].length; i++) {
                    becomesTrue[2 + i] = actionVar(adders[f][i], t, sizePlan);
                }
                addClause(clauses, becomesTrue);

                final int[] becomesFalse = new int[2 + deleters[f].length];
                becomesFalse[0] = -ft;
                becomesFalse[1] = ft1;
                for (int i = 0; i < deleters[f].length; i++) {
                    becomesFalse[2 + i] = actionVar(deleters[f][i], t, sizePlan);
                }
                addClause(clauses, becomesFalse);
            }
        }
    }

    /**
     * Encodes the mutual exclusion of the actions: at most one action is executed
     * at each time step. Uses either the pairwise encoding (&not;a<sub>t</sub>
     * &or; &not;b<sub>t</sub> for every pair of actions) or the sequential
     * counter encoding of Sinz (2005), with x<sub>i</sub> the i-th action and
     * s<sub>i</sub> the auxiliary variable "one of x<sub>0</sub>..x<sub>i</sub>
     * is true":
     * <ul>
     * <li>x<sub>i</sub> &rarr; s<sub>i</sub> (for i &lt; A - 1);</li>
     * <li>s<sub>i-1</sub> &rarr; s<sub>i</sub> (for 0 &lt; i &lt; A - 1);</li>
     * <li>x<sub>i</sub> &rarr; &not;s<sub>i-1</sub> (for 0 &lt; i).</li>
     * </ul>
     *
     * @param sizePlan the maximum size of the plan.
     * @param clauses  the formula to which the clauses are added.
     */
    private void encodeActionMutex(int sizePlan, Vec<IVecInt> clauses) {
        if (nbActions <= 1) {
            return;
        }
        for (int t = 0; t < sizePlan; t++) {
            if (sequentialAmo) {
                for (int i = 0; i < nbActions; i++) {
                    final int x = actionVar(i, t, sizePlan);
                    if (i < nbActions - 1) {
                        addClause(clauses, -x, counterVar(i, t, sizePlan));
                    }
                    if (i > 0) {
                        addClause(clauses, -x, -counterVar(i - 1, t, sizePlan));
                        if (i < nbActions - 1) {
                            addClause(clauses, -counterVar(i - 1, t, sizePlan), counterVar(i, t, sizePlan));
                        }
                    }
                }
            } else {
                for (int a = 0; a < nbActions; a++) {
                    final int av = actionVar(a, t, sizePlan);
                    for (int b = a + 1; b < nbActions; b++) {
                        addClause(clauses, -av, -actionVar(b, t, sizePlan));
                    }
                }
            }
        }
    }

    /**
     * Encodes the problem into a CNF formula that is satisfiable if and only if
     * there is a plan of at most sizePlan steps.
     *
     * @param sizePlan the maximum size of the plan.
     * @return the clauses of the formula.
     */
    public Vec<IVecInt> encode(int sizePlan) {
        Vec<IVecInt> clauses = new Vec<>();
        encodeInitialState(clauses);
        encodeGoal(sizePlan, clauses);
        encodeActions(sizePlan, clauses);
        encodeFrameAxioms(sizePlan, clauses);
        encodeActionMutex(sizePlan, clauses);
        return clauses;
    }

    // ==================================================================================
    // DECODING
    // ==================================================================================

    /**
     * Builds the plan from a model of the formula: for each step t (in increasing
     * order), the action whose variable is true at step t (there is at most one)
     * is appended to the plan. Steps without any action (possible when the plan
     * is shorter than sizePlan) are skipped, so that the plan has no gap.
     *
     * @param model    the model returned by the SAT solver.
     * @param sizePlan the maximum size of the plan.
     * @return the plan.
     */
    public Plan decode(int[] model, int sizePlan) {
        Plan plan = new SequentialPlan();
        // The model is not guaranteed to contain all the variables in order:
        // index the true variables first.
        final int nbVars = getNumberOfVariables(sizePlan);
        final boolean[] isTrue = new boolean[nbVars + 1];
        for (int lit : model) {
            if (lit > 0 && lit <= nbVars) {
                isTrue[lit] = true;
            }
        }
        int step = 0;
        for (int t = 0; t < sizePlan; t++) {
            for (int a = 0; a < nbActions; a++) {
                if (isTrue[actionVar(a, t, sizePlan)]) {
                    plan.add(step++, problem.getActions().get(a));
                    break; // at most one action per step
                }
            }
        }
        return plan;
    }
}
