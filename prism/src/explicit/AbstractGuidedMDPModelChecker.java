package explicit;

import java.util.*;

import explicit.rewards.MDPRewards;
import parser.State;
import prism.AccuracyFactory;
import prism.PrismComponent;
import prism.PrismException;
import prism.PrismSettings;
import strat.MDStrategyArray;
import strat.Strategy;

/**
 * @author Alexandros Evangelidis
 */
public class AbstractGuidedMDPModelChecker extends MDPModelChecker {
    private static LogLevel logLevel = LogLevel.NONE;

    public AbstractGuidedMDPModelChecker(PrismComponent parent) throws PrismException {
        super(parent);
    }

    public AbstractGuidedMDPModelChecker(PrismComponent parent, String guarantees, String policy)
            throws PrismException {
        super(parent);
    }

    @Override
    protected ModelCheckerResult computeReachRewardsNumeric(
            MDP<Double> prismBuiltMDP,
            MDPRewards<Double> mdpRewards,
            MDPSolnMethod method,
            BitSet no,
            BitSet yes,
            boolean min,
            double[] init,
            BitSet known,
            int[] strat
    ) throws PrismException
    {
        info("--- Using PRISM's Internal MDP Structure for Hierarchical Refinement ---");

        List<State> originalStatesList = null;
        if (prismBuiltMDP instanceof MDPSimpleWithStatesList) {
            originalStatesList = ((MDPSimpleWithStatesList<Double>) prismBuiltMDP).getStatesList();
        } else if (prismBuiltMDP instanceof explicit.MDPExplicit) {
            originalStatesList = ((explicit.MDPExplicit) prismBuiltMDP).getStatesList();
        }

        if (originalStatesList == null) {
            throw new PrismException("Could not retrieve the StatesList from the MDP built by PRISM. Type: " + prismBuiltMDP.getClass().getName());
        }

        MDP<Double> mdpForRefinement;
        if (!(prismBuiltMDP instanceof MDPSimpleWithStatesList)) {
            info("Converting PRISM MDP to MDPSimpleWithStatesList<Double>...");
            mdpForRefinement = convertToSimple(prismBuiltMDP);
        } else {
            mdpForRefinement = prismBuiltMDP;
        }
        if (!(mdpForRefinement instanceof MDPSimpleWithStatesList)) {
            throw new PrismException("MDP object after potential conversion is not of expected type MDPSimpleWithStatesList.");
        }
        MDPSimpleWithStatesList<Double> finalMDP = (MDPSimpleWithStatesList<Double>) mdpForRefinement;
        finalMDP.setStatesList(originalStatesList);
        info("Using MDP structure directly from PRISM build/conversion. States: " + finalMDP.getNumStates());

        int numZonesX = getSettings().getInteger(PrismSettings.PRISM_REFINEMENT_NUM_ZONES_X);
        int numZonesY = getSettings().getInteger(PrismSettings.PRISM_REFINEMENT_NUM_ZONES_Y);
        int maxDepth = getSettings().getInteger(PrismSettings.PRISM_HIERARCHICAL_REFINEMENT_MAX_DEPTH);
        double refinementThreshold = getSettings().getDouble(PrismSettings.PRISM_HIERARCHICAL_REFINEMENT_REFINEMENT_REWARD_THRESHOLD);

        HierarchicalZoneRefinement hRef = new HierarchicalZoneRefinement(
                    finalMDP,
                    modulesFile,
                    constantValues,
                    numZonesX,
                    numZonesY,
                    maxDepth,
                    refinementThreshold,
                    yes,
                    mdpRewards,
                    min,
                    mainLog
            );
            hRef.setSettings(getSettings());

            info("Running hierarchical approach for rewards...");
            ModelCheckerResult result = hRef.runHierarchicalRefinement();

            info("Hierarchical reward computation finished.");
            try {
                int initState = finalMDP.getFirstInitialState();
                if (initState != -1 && result.soln != null && initState < result.soln.length) {
                    info("Value in initial state (" + initState + "): " + result.soln[initState]);
                } else {
                    info("Could not get value for initial state.");
                }
            } catch (Exception e) {
                warn("Could not determine initial state value after computation.");
            }

            return result;
    }

    public ModelCheckerResult computeReachRewards(MDP<Double> mdp, MDPRewards<Double> mdpRewards, BitSet target, boolean min)
            throws PrismException {
        return computeReachRewards(mdp, mdpRewards, null, target, min, null, null);
    }

    public ModelCheckerResult computeReachRewards(MDP<Double> mdp, MDPRewards<Double> mdpRewards,
                                                  BitSet remain, BitSet target, boolean min, double init[], BitSet known)
            throws PrismException {

        ModelCheckerResult res = null;
        BitSet inf;
        int n;
        long timer, timerProb1, timerEC;
        int strat[] = null;
        timer = System.currentTimeMillis();
        mainLog.println("\nStarting expected reward computation (" + (min ? "min" : "max") + ")...");
        n = mdp.getNumStates();
        if (genStrat) {
            strat = new int[n];
            for (int i = 0; i < n; i++) {
                strat[i] = target.get(i) ? -2 : -1;
            }
        }
        timerProb1 = System.currentTimeMillis();
        inf = new BitSet(n);

        if (min) {
            BitSet cannotReachTarget = prob0(mdp, remain, target, false, strat);
            inf.or(cannotReachTarget);
            mainLog.println("For Rmin, checking for zero-reward ECs...");
            timerEC = System.currentTimeMillis();
            BitSet zeroRewardStates = new BitSet(n);
            for (int s = 0; s < n; s++) {
                if (target.get(s) || inf.get(s)) continue;
                boolean allZero = true;
                int numChoices = mdp.getNumChoices(s);
                for (int c = 0; c < numChoices; c++) {
                    double stateReward = mdpRewards.getStateReward(s);
                    double transReward = mdpRewards.getTransitionReward(s, c);
                    if (stateReward > 0 || transReward > 0) {
                        allZero = false;
                        break;
                    }
                }

                if (allZero) {
                    zeroRewardStates.set(s);
                }
            }
            ECComputer ecComputer = ECComputer.createECComputer(this, mdp);
            ecComputer.computeMECStates(zeroRewardStates);
            List<BitSet> mecs = ecComputer.getMECStates();
            if (mecs.isEmpty()) {
                mainLog.println("No zero-reward end components found, proceeding normally.");
            } else {
                mainLog.println("Found " + mecs.size() + " zero-reward MECs");
                BitSet statesInZeroRewardECs = new BitSet();
                for (BitSet mec : mecs) {
                    statesInZeroRewardECs.or(mec);
                }
                BitSet cannotReachTargetFromECs = prob0(mdp, null, target, false, null);
                for (int s = statesInZeroRewardECs.nextSetBit(0); s >= 0; s = statesInZeroRewardECs.nextSetBit(s + 1)) {
                    if (cannotReachTargetFromECs.get(s)) {
                        inf.set(s);
                    }
                }
            }
            timerEC = System.currentTimeMillis() - timerEC;
            mainLog.println("Zero-reward EC analysis took " + timerEC / 1000.0 + " seconds");
        } else {
            BitSet no = prob0(mdp, remain, target, !min, strat);
            inf.or(no);
        }

        timerProb1 = System.currentTimeMillis() - timerProb1;
        mainLog.println("target=" + target.cardinality() + ", inf=" + inf.cardinality()
                + ", rest=" + (n - (target.cardinality() + inf.cardinality())));
        if (genStrat || mdpSolnMethod == MDPSolnMethod.POLICY_ITERATION) {
            if (min) {
                for (int i = inf.nextSetBit(0); i >= 0; i = inf.nextSetBit(i + 1)) {
                    strat[i] = -2;
                }
            } else {
                for (int i = inf.nextSetBit(0); i >= 0; i = inf.nextSetBit(i + 1)) {
                    int numChoices = mdp.getNumChoices(i);
                    for (int k = 0; k < numChoices; k++) {
                        if (mdp.someSuccessorsInSet(i, k, inf)) {
                            strat[i] = k;
                            break;
                        }
                    }
                }
            }
        }
        if (target.cardinality() + inf.cardinality() < n) {
            res = computeReachRewardsNumeric(mdp, mdpRewards, mdpSolnMethod, inf, target, min, init, known, strat);
        } else {
            res = new ModelCheckerResult();
            res.soln = new double[n];
            for (int i = 0; i < n; i++) {
                res.soln[i] = target.get(i) ? 0.0 : inf.get(i) ? Double.POSITIVE_INFINITY : 0.0;
            }
            res.accuracy = AccuracyFactory.doublesFromQualitative();
        }
        if (genStrat) {
            res.strat = new MDStrategyArray<>(mdp, strat);
        }
        timer = System.currentTimeMillis() - timer;
        mainLog.println("Expected reachability took " + timer / 1000.0 + " seconds.");
        res.timeTaken = timer / 1000.0;
        res.timePre = timerProb1 / 1000.0;

        return res;
    }
    private static class ChoiceData {
        final Object label;
        final Distribution<Double> dist;

        ChoiceData(Object label, Distribution<Double> dist) {
            this.label = label;
            this.dist = dist;
        }
    }
    private void info(String msg) {
        if (logLevel.ordinal() >= LogLevel.INFO.ordinal()) {
            mainLog.println("[INFO] " + msg);
        }
    }
    private void warn(String msg) {
        if (logLevel.ordinal() >= LogLevel.WARNING.ordinal()) {
            mainLog.println("[WARNING] " + msg);
        }
    }
    private static void debug(String msg) {
        if (logLevel.ordinal() >= LogLevel.DEBUG.ordinal()) {
            mainLog.println("[DEBUG] " + msg);
        }
    }
    public static MDPSimpleWithStatesList<Double> convertToSimple(MDP<Double> oldMDP)
            throws PrismException {
        int n = oldMDP.getNumStates();
        MDPSimpleWithStatesList<Double> newMDP = new MDPSimpleWithStatesList<>(n);
        for (int s = 0; s < n; s++) {
            if (oldMDP.isInitialState(s)) {
                newMDP.addInitialState(s);
            }
        }
        for (int s = 0; s < n; s++) {
            int numChoices = oldMDP.getNumChoices(s);
            for (int c = 0; c < numChoices; c++) {
                Distribution<Double> newDist = new Distribution<>(newMDP.getEvaluator());
                Iterator<Map.Entry<Integer, Double>> it = oldMDP.getTransitionsIterator(s, c);
                while (it.hasNext()) {
                    Map.Entry<Integer, Double> e = it.next();
                    if (e.getValue() > 0) {
                        newDist.add(e.getKey(), e.getValue());
                    }
                }
                if (!newDist.isEmpty()) {
                    int choiceIdx = newMDP.addChoice(s, newDist);
                    Object action = oldMDP.getAction(s, c);
                    if (action != null) {
                        newMDP.setAction(s, choiceIdx, action);
                    }
                }
            }
        }
        return newMDP;
    }
}
