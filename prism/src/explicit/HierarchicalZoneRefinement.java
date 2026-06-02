package explicit;
import parser.State;
import parser.Values;
import parser.VarList;
import parser.ast.Expression;
import parser.ast.ExpressionBinaryOp;
import parser.ast.ExpressionIdent;
import parser.ast.ExpressionLabel;
import parser.ast.ExpressionLiteral;
import parser.ast.ModulesFile;
import prism.Pair;
import prism.PrismException;
import prism.PrismLog;
import prism.PrismSettings;
import strat.MDStrategyArray;
import explicit.rewards.MDPRewards;
import explicit.Product;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Phaser;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/**
 * @author Alexandros Evangelidis
 */
public class HierarchicalZoneRefinement {

    private static final int TASK_PENDING = 0;
    private static final int TASK_COMPLETE = 2;
    private static final String EXPORT_DIR_ENV = "SHARP_EXPORT_DIR";
    private static final long TRACE_RANDOM_SEED = 0L;

    private Map<String, Set<String>> cachedAgentCapabilities = null;

    private final ConcurrentHashMap<String, MDP<Double>> subMDPCache = new ConcurrentHashMap<>(128, 0.75f, 8);
    private final AtomicInteger cacheHits = new AtomicInteger(0);
    private final AtomicInteger cacheMisses = new AtomicInteger(0);

    private final ModulesFile modulesFile;
    private final Values constantValues;
    private final VarList varList;
    private final Map<String, Integer> varNameToIndex;
    private final Map<String, Integer> modelConstants;
    private final List<String> taskVariables;
    private final List<String> spatialVariables;
    private final Map<String, Pair<String, String>> agentCoordinates;

    private final int MAXX;
    private final int MAXY;

    private int NUM_STATE_VARIABLES;
    private final Map<String, Integer> taskStatusIndices = new HashMap<>();
    private final Map<String, Integer> agentXIndices = new HashMap<>();
    private final Map<String, Integer> agentYIndices = new HashMap<>();

    private final Map<String, Pair<Integer, Integer>> taskLocations = new HashMap<>();

    private int numTasks = 0;
    private int numAgents = 0;
    private final MDP<Double> globalMDP;

    private final boolean isAsymmetricModel;
    private final int maxDepth;
    private final double refinementThreshold;
    private final int zonesX, zonesY;
    private final AtomicInteger zoneIdGen = new AtomicInteger(0);
    private final MDPRewards<Double> mdpRewards;
    private final boolean min;
    private static final LogLevel logLevel = LogLevel.INFO;
    private final PrismLog mainLog;
    private PrismSettings settings;
    private ExecutorService sharedExecutor;

    private ZoneNode rootNode;

    private boolean arrayContains(int[] sortedArray, int value) {
        return java.util.Arrays.binarySearch(sortedArray, value) >= 0;
    }

    private int[] getStatesAsArray(ZoneNode node) {
        int[] arr = node.getStateArray();
        if (arr != null) return arr;

        Set<Integer> states = node.getStates();
        arr = new int[states.size()];
        int i = 0;
        for (int s : states) arr[i++] = s;
        java.util.Arrays.sort(arr);
        return arr;
    }

    private BitSet globalGoalStates;

    private int globalIterations = 0;
    private int totalVIIterations = 0;
    private int totalNodes = 0;
    private int leafNodes = 0;
    private int actualMaxDepth = 0;
    private final AtomicInteger actualRefinements = new AtomicInteger(0);
    private double resultValue = 0.0;
    private boolean disableRefinementAfterInitialization = false;

    private final boolean usePerformanceOptimizations;
    private final boolean skipInitialRefinement;
    private final boolean useAdaptiveIterations;
    private final int adaptiveMaxIterations;
    private final boolean enableParallelism;

    private int[] optimalPolicy;

    public HierarchicalZoneRefinement(
            MDP<Double> mdp,
            int zonesX,
            int zonesY,
            int maxDepth,
            double refinementThreshold,
            BitSet globalGoalStates,
            MDPRewards<Double> mdpRewards,
            boolean min,
            PrismLog mainLog
    ) throws PrismException {
        this(mdp, null, zonesX, zonesY, maxDepth, refinementThreshold, globalGoalStates, mdpRewards, min, mainLog);
    }

    public HierarchicalZoneRefinement(
            MDP<Double> mdp,
            ModulesFile modulesFile,
            int zonesX,
            int zonesY,
            int maxDepth,
            double refinementThreshold,
            BitSet globalGoalStates,
            PrismLog mainLog
    ) throws PrismException {
        this(mdp, modulesFile, zonesX, zonesY, maxDepth, refinementThreshold, globalGoalStates, null, false, mainLog);
    }

    public HierarchicalZoneRefinement(
            MDP<Double> mdp,
            ModulesFile modulesFile,
            int zonesX,
            int zonesY,
            int maxDepth,
            double refinementThreshold,
            BitSet globalGoalStates,
            MDPRewards<Double> mdpRewards,
            boolean min,
            PrismLog mainLog
    ) throws PrismException {
        this(mdp, modulesFile, null, zonesX, zonesY, maxDepth, refinementThreshold, globalGoalStates, mdpRewards, min, mainLog);
    }

    public HierarchicalZoneRefinement(
            MDP<Double> mdp,
            ModulesFile modulesFile,
            Values constantValues,
            int zonesX,
            int zonesY,
            int maxDepth,
            double refinementThreshold,
            BitSet globalGoalStates,
            MDPRewards<Double> mdpRewards,
            boolean min,
            PrismLog mainLog
    ) throws PrismException {
        this.globalMDP = mdp;
        this.modulesFile = modulesFile;
        this.constantValues = constantValues;
        this.zonesX = zonesX;
        this.zonesY = zonesY;
        this.maxDepth = maxDepth;
        this.refinementThreshold = refinementThreshold;
        this.globalGoalStates = globalGoalStates;
        this.mdpRewards = mdpRewards;
        this.min = min;

        this.isAsymmetricModel = (mdp.getNumStates() > 2000000);
        this.mainLog = mainLog;
        this.varNameToIndex = new HashMap<>();
        this.modelConstants = new HashMap<>();
        this.taskVariables = new ArrayList<>();
        this.spatialVariables = new ArrayList<>();
        this.agentCoordinates = new HashMap<>();
        if (modulesFile != null) {
            this.varList = modulesFile.createVarList();
            for (int i = 0; i < varList.getNumVars(); i++) {
                varNameToIndex.put(varList.getName(i), i);
            }
            extractModelConstants();
            detectModelStructure();
        } else {
            this.varList = null;
            setupHardcodedModelStructure();
        }
        this.MAXX = modelConstants.getOrDefault("MAXX", 14);
        this.MAXY = modelConstants.getOrDefault("MAXY", 19);
        if (modulesFile != null) {
            this.NUM_STATE_VARIABLES = varList.getNumVars();
            extractTaskLocations();
        }
        int idealThreads = Runtime.getRuntime().availableProcessors();
        if (globalMDP.getNumStates() > 500000) {
            idealThreads = Math.max(4, idealThreads / 2);
        }
        this.sharedExecutor = Executors.newFixedThreadPool(idealThreads,
                new ThreadFactory() {
                    private final AtomicInteger threadNumber = new AtomicInteger(1);
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "hierarchical-mdp-worker-" + threadNumber.getAndIncrement());
                        t.setDaemon(true);
                        return t;
                    }
                });
        if (globalGoalStates.isEmpty()) {
            throw new PrismException("No goal states provided for HierarchicalZoneRefinement");
        }
        int numStates = globalMDP.getNumStates();

        this.usePerformanceOptimizations = numStates > 10000;
        this.skipInitialRefinement = numStates > 50000;
        this.useAdaptiveIterations = true;
        this.adaptiveMaxIterations = numStates < 10000 ? 5 : numStates < 100000 ? 10 : numStates < 500000 ? 20 : 30;
        this.enableParallelism = numStates > 50000;
        if (usePerformanceOptimizations) {
            info("Performance optimizations enabled for " + numStates + " states:");
            info(" Skip initial refinement: " + skipInitialRefinement);
            info(" Adaptive iterations: " + adaptiveMaxIterations);
            info(" Parallelism: " + enableParallelism);
        }
    }

    public void setDisableRefinementAfterInitialization(boolean disable) {
        this.disableRefinementAfterInitialization = disable;
    }

    public void setSettings(PrismSettings settings) {
        this.settings = settings;
    }

    private void info(String msg) {
        if (logLevel.ordinal() >= LogLevel.INFO.ordinal()) {
            mainLog.println("[INFO] " + msg);
        }
    }
    private void debug(String msg) {
        if (logLevel.ordinal() >= LogLevel.DEBUG.ordinal()) {
            mainLog.println("[debug] " + msg);
        }
    }
    private void warn(String msg) {
        if (logLevel.ordinal() >= LogLevel.WARNING.ordinal()) {
            mainLog.println("[WARNING] " + msg);
        }
    }
    private void error(String msg) {
        if (logLevel.ordinal() >= LogLevel.ERROR.ordinal()) {
            mainLog.println("[ERROR] " + msg);
        }
    }

    private void extractModelConstants() throws PrismException {
        for (int i = 0; i < modulesFile.getConstantList().size(); i++) {
            String constName = modulesFile.getConstantList().getConstantName(i);
            Expression constExpr = modulesFile.getConstantList().getConstant(i);
            if (constExpr != null) {
                try {
                    Object value;
                    if (constantValues != null) {

                        value = constantValues.getValueOf(constName);
                    } else {

                        value = constExpr.evaluate(modulesFile.getEvaluateContext());
                    }
                    if (value instanceof Integer) {
                        modelConstants.put(constName, (Integer) value);
                    } else if (value instanceof Double) {
                        modelConstants.put(constName, ((Double) value).intValue());
                    }
                } catch (Exception e) {
                }
            }
        }
        info("Extracted " + modelConstants.size() + " constants from model");

        extractGridDimensions();
    }

    private void extractGridDimensions() throws PrismException {

        Integer gridWidth = modelConstants.get("grid_width");
        Integer gridHeight = modelConstants.get("grid_height");

        if (gridWidth == null) gridWidth = modelConstants.get("GRID_WIDTH");
        if (gridHeight == null) gridHeight = modelConstants.get("GRID_HEIGHT");
        if (gridWidth == null) gridWidth = modelConstants.get("WIDTH");
        if (gridHeight == null) gridHeight = modelConstants.get("HEIGHT");
        if (gridWidth == null) gridWidth = modelConstants.get("MAXX");
        if (gridHeight == null) gridHeight = modelConstants.get("MAXY");

        if (gridWidth != null && modelConstants.containsKey("MAXX") && !modelConstants.containsKey("grid_width")) {
            gridWidth = gridWidth + 1;
        }
        if (gridHeight != null && modelConstants.containsKey("MAXY") && !modelConstants.containsKey("grid_height")) {
            gridHeight = gridHeight + 1;
        }

        if (gridWidth != null) {
            modelConstants.put("MAXX", gridWidth - 1);
            info("Extracted grid width: " + gridWidth + " (MAXX = " + (gridWidth - 1) + ")");
        } else {
            warn("Could not extract grid width from model constants, using default MAXX = " + modelConstants.get("MAXX"));
        }
        if (gridHeight != null) {
            modelConstants.put("MAXY", gridHeight - 1);
            info("Extracted grid height: " + gridHeight + " (MAXY = " + (gridHeight - 1) + ")");
        } else {
            warn("Could not extract grid height from model constants, using default MAXY = " + modelConstants.get("MAXY"));
        }
    }

    private void detectModelStructure() throws PrismException {
        int goalIndex = modulesFile.getLabelList().getLabelIndex("goal");
        if (goalIndex >= 0) {
            Expression goalExpr = modulesFile.getLabelList().getLabel(goalIndex);
            if (goalExpr != null) {
                detectTaskVariablesFromExpression(goalExpr);
            }
        }
        for (String varName : varNameToIndex.keySet()) {
            if (varName.matches("(?i)(t|task)\\d+.*status") ||
                    varName.matches("(?i)status.*t\\d+")) {
                if (!taskVariables.contains(varName)) {
                    taskVariables.add(varName);
                }
            }
        }
        detectSpatialVariables();
        detectVariableIndices();
        info("Detected " + taskVariables.size() + " task variables: " + taskVariables);
        info("Detected " + spatialVariables.size() + " spatial variables: " + spatialVariables);
        info("Detected " + agentCoordinates.size() + " agents with coordinates");
    }

    private void detectTaskVariablesFromExpression(Expression expr) {
        if (expr instanceof ExpressionIdent) {
            String varName = ((ExpressionIdent) expr).getName();
            if (varNameToIndex.containsKey(varName) && !taskVariables.contains(varName)) {
                taskVariables.add(varName);
            }
        } else if (expr instanceof ExpressionBinaryOp) {
            detectTaskVariablesFromExpression(((ExpressionBinaryOp) expr).getOperand1());
            detectTaskVariablesFromExpression(((ExpressionBinaryOp) expr).getOperand2());
        }
    }

    private void detectSpatialVariables() {
        Map<String, String> xToY = new HashMap<>();
        for (String varName : varNameToIndex.keySet()) {
            if (varName.matches("x\\d+") || varName.endsWith("_x")) {
                String agentId = varName.replaceAll("[^0-9]", "");
                if (agentId.isEmpty()) agentId = varName.replace("_x", "");
                String yVar = varName.replace("x", "y");
                if (varNameToIndex.containsKey(yVar)) {
                    spatialVariables.add(varName);
                    spatialVariables.add(yVar);
                    agentCoordinates.put("agent" + agentId, new Pair<>(varName, yVar));
                }
            }
        }
    }

    private void detectVariableIndices() {
        Collections.sort(taskVariables);
        for (String varName : taskVariables) {
            Integer index = varNameToIndex.get(varName);
            if (index != null) {
                String taskId = extractTaskId(varName);
                if (taskId != null) {
                    taskStatusIndices.put(taskId, index);
                }
            }
        }
        numTasks = taskStatusIndices.size();
        for (Map.Entry<String, Pair<String, String>> entry : agentCoordinates.entrySet()) {
            String agentId = entry.getKey();
            String xVar = entry.getValue().first;
            String yVar = entry.getValue().second;
            Integer xIndex = varNameToIndex.get(xVar);
            Integer yIndex = varNameToIndex.get(yVar);
            if (xIndex != null && yIndex != null) {
                agentXIndices.put(agentId, xIndex);
                agentYIndices.put(agentId, yIndex);
            }
        }
        numAgents = agentXIndices.size();
        info("Model structure detected:");
        info(" Number of tasks: " + numTasks);
        info(" Number of agents: " + numAgents);
        info(" Task status variables: " + taskStatusIndices);
        info(" Agent X coordinates: " + agentXIndices);
        info(" Agent Y coordinates: " + agentYIndices);
    }

    private String extractTaskId(String varName) {
        if (varName.matches(".*[tT](\\d+).*")) {
            String num = varName.replaceAll(".*[tT](\\d+).*", "$1");
            return "T" + num;
        } else if (varName.matches(".*task(\\d+).*")) {
            String num = varName.replaceAll(".*task(\\d+).*", "$1");
            return "T" + num;
        }
        String digits = varName.replaceAll("[^0-9]", "");
        if (!digits.isEmpty()) {
            return "T" + digits.charAt(0);
        }
        return null;
    }

    private void extractTaskLocations() {
        for (String taskId : taskStatusIndices.keySet()) {

            Integer x = modelConstants.get("TASK_" + taskId + "_LOC_X");
            Integer y = modelConstants.get("TASK_" + taskId + "_LOC_Y");

            if (x == null) {
                String taskNum = taskId.substring(1);
                x = modelConstants.get("TASK" + taskNum + "_LOC_X");
                if (x == null) x = modelConstants.get(taskId + "_X");
                if (x == null) x = modelConstants.get("TASK" + taskNum + "_X");
                if (x == null) x = modelConstants.get("task" + taskNum + "_x");
            }
            if (y == null) {
                String taskNum = taskId.substring(1);
                y = modelConstants.get("TASK" + taskNum + "_LOC_Y");
                if (y == null) y = modelConstants.get(taskId + "_Y");
                if (y == null) y = modelConstants.get("TASK" + taskNum + "_Y");
                if (y == null) y = modelConstants.get("task" + taskNum + "_y");
            }
            if (x != null && y != null) {
                taskLocations.put(taskId, new Pair<>(x, y));
            } else {
                warn("Location not found for " + taskId);
            }
        }
        info("Task locations:");
        for (Map.Entry<String, Pair<Integer, Integer>> entry : taskLocations.entrySet()) {
            Pair<Integer, Integer> loc = entry.getValue();
            info(" " + entry.getKey() + ": (" + loc.first + ", " + loc.second + ")");
        }
    }

    private void setupHardcodedModelStructure() {
        info("Using hardcoded model structure (no ModulesFile provided)");

        if (globalMDP instanceof MDPSimpleWithStatesList) {
            List<State> states = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
            if (!states.isEmpty() && states.get(0).varValues != null) {
                this.NUM_STATE_VARIABLES = states.get(0).varValues.length;
                info("Detected " + NUM_STATE_VARIABLES + " state variables");
            } else {
                this.NUM_STATE_VARIABLES = 7;
            }
        } else {
            this.NUM_STATE_VARIABLES = 7;
        }

        if (NUM_STATE_VARIABLES == 8) {

            taskStatusIndices.put("T1", 0);
            taskStatusIndices.put("T2", 1);
            taskStatusIndices.put("T3", 2);
            taskStatusIndices.put("T4", 3);
            numTasks = 4;

            agentXIndices.put("agent1", 4);
            agentYIndices.put("agent1", 5);
            agentXIndices.put("agent2", 6);
            agentYIndices.put("agent2", 7);

            taskVariables.add("t1_status");
            taskVariables.add("t2_status");
            taskVariables.add("t3_status");
            taskVariables.add("t4_status");
        } else {

            taskStatusIndices.put("T1", 0);
            taskStatusIndices.put("T2", 1);
            taskStatusIndices.put("T3", 2);
            numTasks = 3;

            agentXIndices.put("agent1", 3);
            agentYIndices.put("agent1", 4);
            agentXIndices.put("agent2", 5);
            agentYIndices.put("agent2", 6);

            taskVariables.add("t1_status");
            taskVariables.add("t2_status");
            taskVariables.add("t3_status");
        }
        numAgents = 2;

        spatialVariables.add("x1");
        spatialVariables.add("y1");
        spatialVariables.add("x2");
        spatialVariables.add("y2");
        agentCoordinates.put("agent1", new Pair<>("x1", "y1"));
        agentCoordinates.put("agent2", new Pair<>("x2", "y2"));

        modelConstants.put("PENDING", 0);
        modelConstants.put("COMPLETE", 2);

        if (numTasks == 7) {

            modelConstants.put("MAXX", 29);
            modelConstants.put("MAXY", 13);
            taskLocations.put("T1", new Pair<>(4, 6));
            taskLocations.put("T2", new Pair<>(14, 6));
            taskLocations.put("T3", new Pair<>(24, 6));
            taskLocations.put("T4", new Pair<>(14, 3));
            taskLocations.put("T5", new Pair<>(5, 9));
            taskLocations.put("T6", new Pair<>(25, 9));
            taskLocations.put("T7", new Pair<>(3, 3));
        } else if (numTasks == 4) {

            modelConstants.put("MAXX", 29);
            modelConstants.put("MAXY", 13);
            taskLocations.put("T1", new Pair<>(4, 6));
            taskLocations.put("T2", new Pair<>(14, 6));
            taskLocations.put("T3", new Pair<>(24, 6));
            taskLocations.put("T4", new Pair<>(14, 3));
        } else {

            modelConstants.put("MAXX", 23);
            modelConstants.put("MAXY", 10);
            taskLocations.put("T1", new Pair<>(3, 5));
            taskLocations.put("T2", new Pair<>(11, 5));
            taskLocations.put("T3", new Pair<>(19, 5));
        }
        info("Hardcoded structure initialized:");
        info(" Number of tasks: " + numTasks);
        info(" Number of agents: " + numAgents);
        info(" Task status variables: " + taskStatusIndices);
        info(" Agent X coordinates: " + agentXIndices);
        info(" Agent Y coordinates: " + agentYIndices);
        info(" Task locations: " + taskLocations);
    }

    private String createTaskStateString(State state) {
        StringBuilder taskState = new StringBuilder();
        List<String> sortedTaskIds = new ArrayList<>(taskStatusIndices.keySet());
        Collections.sort(sortedTaskIds);
        for (String taskId : sortedTaskIds) {
            Integer varIndex = taskStatusIndices.get(taskId);
            if (varIndex != null && varIndex < state.varValues.length) {
                taskState.append(state.varValues[varIndex]);
            }
        }
        return taskState.toString();
    }

    private Integer getFirstAgentXIndex() {
        if (agentXIndices.isEmpty()) return null;
        return agentXIndices.get(agentXIndices.keySet().iterator().next());
    }
    private Integer getFirstAgentYIndex() {
        if (agentYIndices.isEmpty()) return null;
        return agentYIndices.get(agentYIndices.keySet().iterator().next());
    }

    public ModelCheckerResult runHierarchicalRefinement() throws PrismException {
        info("Using planner value iteration");
        double[] values = runPlannerValueIteration();
        int[] greedyPolicy = extractGreedyPolicyFromValues(values);

        if (globalGoalStates != null && greedyPolicy != null) {
            for (int s = globalGoalStates.nextSetBit(0); s >= 0; s = globalGoalStates.nextSetBit(s + 1)) {
                if (s < greedyPolicy.length) greedyPolicy[s] = -1;
            }
        }

        ModelCheckerResult res = new ModelCheckerResult();
        res.soln = values;
        res.numIters = 0;
        res.timeTaken = 0;

        if (greedyPolicy == null) {
            warn("Planner produced values but no policy could be extracted.");
            return res;
        }

        try {
            res.strat = new MDStrategyArray<>(globalMDP, greedyPolicy);
        } catch (Exception e) {
            warn("Failed to package strategy after planning: " + e.getMessage());
        }

        this.optimalPolicy = greedyPolicy;

        try {
            simulatePolicyPath(greedyPolicy, 200);
        } catch (Exception e) {
            warn("Failed to simulate sample policy path: " + e.getMessage());
        }

        try {
            String policyFilePath = exportFilePath("optimal_policy_output.csv");
            PolicyTraceExporter.writePolicy(
                    policyFilePath,
                    globalMDP,
                    greedyPolicy,
                    NUM_STATE_VARIABLES,
                    taskStatusIndices,
                    agentXIndices,
                    agentYIndices,
                    mainLog
            );
        } catch (Exception e) {
            warn("Failed to write policy CSV after planning: " + e.getMessage());
        }

        try {
            String traceFilePath = exportFilePath("simulated_trace.csv");
            PolicyTraceExporter.writeSimulatedTrace(
                    traceFilePath,
                    globalMDP,
                    greedyPolicy,
                    findInitialState(),
                    globalGoalStates,
                    taskStatusIndices,
                    agentXIndices,
                    agentYIndices,
                    mainLog,
                    500
            );
        } catch (Exception e) {
            warn("Failed to write simulated trace CSV after planning: " + e.getMessage());
        }

        return res;
    }

    private String exportFilePath(String filename) {
        String exportDir = System.getenv(EXPORT_DIR_ENV);
        if (exportDir == null || exportDir.trim().isEmpty()) {
            return filename;
        }
        return new java.io.File(exportDir.trim(), filename).getPath();
    }

    public void shutdown() {
        if (sharedExecutor != null && !sharedExecutor.isShutdown()) {
            sharedExecutor.shutdown();
            try {
                if (!sharedExecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                    error("Thread pool did not terminate in 30 seconds");
                    sharedExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                sharedExecutor.shutdownNow();
            }
        }
    }

    private int calculateActualMaxDepth(ZoneNode node) {
        if (node.getChildren().isEmpty()) {
            return node.getDepth();
        }
        int maxChildDepth = 0;
        for (ZoneNode child : node.getChildren()) {
            int childDepth = calculateActualMaxDepth(child);
            if (childDepth > maxChildDepth) {
                maxChildDepth = childDepth;
            }
        }
        return maxChildDepth;
    }

    private ZoneNode findZoneContainingState(ZoneNode node, int state) {
        int[] stateArray = node.getStateArray();
        if (stateArray != null) {
            for (int s : stateArray) {
                if (s == state) {
                    return node;
                }
            }
        } else if (arrayContains(getStatesAsArray(node), state)) {
            if (node.getChildren().isEmpty()) {
                return node;
            }
            for (ZoneNode child : node.getChildren()) {
                ZoneNode result = findZoneContainingState(child, state);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    private void refineNodeRecursively(ZoneNode node) throws PrismException {
        if (disableRefinementAfterInitialization) {
            return;
        }
        if (node.getDepth() >= maxDepth) {
            return;
        }
        boolean shouldRefine = checkRefinementTrigger(node);
        if (!shouldRefine) {
            return;
        }
        node.getChildren().clear();
        int nodeDepth = node.getDepth();
        int[] stateArray = getStatesAsArray(node);
        Set<Integer> st = new IntOpenHashSet(stateArray);
        List<Set<Integer>> subPartitions;
        if (nodeDepth == 0) {
            info("Warning: Trying to refine root node - this shouldn't happen");
            return;
        } else {
            int refineFactor = 2;
            subPartitions = partitionSpatially(st, refineFactor, refineFactor);
            info("Spatially refining zone " + node.getZoneId() + " at depth " + nodeDepth +
                    " into " + subPartitions.size() + " sub-zones");
        }
        for (Set<Integer> subset : subPartitions) {
            if (subset.isEmpty()) continue;
            ZoneNode child = new ZoneNode(zoneIdGen.getAndIncrement(), nodeDepth + 1, subset, node);
            node.addChild(child);
            solveSubMDP(child, node);
            refineNodeRecursively(child);
        }
        node.setRefined(true);
        actualRefinements.incrementAndGet();
        propagateUp(node);
    }

    private boolean checkRefinementTriggerProbability(ZoneNode node) {
        Int2DoubleOpenHashMap vals = node.getLocalValues();
        if (vals == null || vals.isEmpty()) return false;

        int[] stateArray = getStatesAsArray(node);
        Set<Integer> states = new IntOpenHashSet(stateArray);
        List<Double> validValues = new ArrayList<>();
        for (int s : states) {
            if (vals.containsKey(s)) {
                validValues.add(vals.get(s));
            }
        }
        if (validValues.isEmpty()) return false;
        double minV = Double.POSITIVE_INFINITY;
        double maxV = Double.NEGATIVE_INFINITY;
        double sum = 0.0;
        int countNearZero = 0;
        int countNearOne = 0;
        for (double d : validValues) {
            if (d < minV) minV = d;
            if (d > maxV) maxV = d;
            sum += d;
            if (d < 0.05) countNearZero++;
            if (d > 0.95) countNearOne++;
        }
        double mean = sum / validValues.size();
        double diff = maxV - minV;
        final double HIGH_VALUE_THRESHOLD = 0.7;
        final double UNCERTAINTY_REGION = 0.4;
        final double MIDPOINT = 0.5;
        int initialState = findInitialState();
        boolean shouldRefine =
                (diff > refinementThreshold) ||
                        (mean > MIDPOINT - UNCERTAINTY_REGION && mean < MIDPOINT + UNCERTAINTY_REGION) ||
                        (states.contains(initialState) && node.getDepth() < maxDepth - 1) ||
                        (countNearZero > 0 && countNearOne > 0);
        return shouldRefine;
    }

    private boolean checkRefinementTriggerReward(ZoneNode node) {
        Int2DoubleOpenHashMap vals = node.getLocalValues();
        if (vals == null || vals.isEmpty()) return false;
        int[] stateArray = getStatesAsArray(node);
        if (stateArray.length == 0) return false;
        Set<Integer> states = new IntOpenHashSet(stateArray);
        double minV = Double.POSITIVE_INFINITY;
        double maxV = Double.NEGATIVE_INFINITY;
        double sum = 0.0;
        int countVeryLow = 0;

        for (int s : states) {
            if (!vals.containsKey(s)) continue;
            double val = vals.get(s);
            if (val < minV) minV = val;
            if (val > maxV) maxV = val;
            sum += val;
            if (val < 1.0) countVeryLow++;
        }
        double mean = sum / states.size();
        double diff = maxV - minV;
        double relativeDiff = diff / (Math.abs(mean) + 1e-6);
        double baseThreshold = refinementThreshold;
        double adaptiveRefinementThreshold = baseThreshold / (1 + node.getDepth());
        int initialState = findInitialState();
        boolean containsInitial = states.contains(initialState);
        boolean shouldRefine;
        if (min) {
            shouldRefine =
                    (relativeDiff > adaptiveRefinementThreshold)
                            || (containsInitial && node.getDepth() < maxDepth - 1)
                            || (countVeryLow > 0 && countVeryLow < states.size());
        } else {
            shouldRefine =
                    (relativeDiff > adaptiveRefinementThreshold)
                            || (containsInitial && node.getDepth() < maxDepth - 1)
                            || (maxV > mean * 1.5);
        }
        return shouldRefine;
    }

    private boolean checkRefinementTrigger(ZoneNode node) {
        boolean isRewardComputation = (mdpRewards != null);
        if (isRewardComputation) {
            return checkRefinementTriggerReward(node);
        } else {
            return checkRefinementTriggerProbability(node);
        }
    }

    private MDP<Double> buildSubMDP(Set<Integer> childStates, ZoneNode parent) throws PrismException {
        if (childStates == null || childStates.isEmpty()) {
            throw new PrismException("Cannot build sub-MDP: childStates set is null or empty");
        }
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            Object mdpClass = (globalMDP != null) ? globalMDP.getClass().getName() : "null";
            throw new PrismException("buildSubMDP requires the global MDP to have a StatesList (e.g., MDPSimpleWithStatesList). Actual type: " + mdpClass);
        }
        List<State> globalStatesList = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
        if (globalStatesList == null) {
            throw new PrismException("buildSubMDP requires the global MDP to have a non-null StatesList.");
        }
        debug("Building subMDP for zone with " + childStates.size() + " states...");
        List<Integer> localList = new ArrayList<>(childStates);
        int subN = localList.size();
        IntOpenHashSet boundaryStateSet = findBoundaryStates(childStates);
        List<Integer> boundaryList = new ArrayList<>(boundaryStateSet);
        int boundaryN = boundaryList.size();
        int totalN = subN + boundaryN;
        debug(" Identified " + boundaryN + " unique boundary states. Total subMDP size = " + totalN);
        MDPSimpleWithStatesList<Double> subMDP = new MDPSimpleWithStatesList<>(totalN);
        Int2IntOpenHashMap globalToSub = new Int2IntOpenHashMap();
        for (int i = 0; i < subN; i++) {
            globalToSub.put(localList.get(i).intValue(), i);
        }
        for (int i = 0; i < boundaryN; i++) {
            globalToSub.put(boundaryList.get(i).intValue(), subN + i);
        }
        debug(" Built global-to-sub index map.");
        int transitionsCopied = 0;
        for (int i = 0; i < subN; i++) {
            int globalS = localList.get(i);
            if (globalMDP.isInitialState(globalS)) {
                subMDP.addInitialState(i);
                debug(" Marking sub-state " + i + " (global " + globalS + ") as initial.");
            }
            List<Integer> globalChoiceIndices = new ArrayList<>();
            int numChoices = globalMDP.getNumChoices(globalS);
            for (int c = 0; c < numChoices; c++) {
                Distribution<Double> newDist = new Distribution<>(subMDP.getEvaluator());
                Iterator<Map.Entry<Integer, Double>> it = globalMDP.getTransitionsIterator(globalS, c);
                if (it != null) {
                    while (it.hasNext()) {
                        Map.Entry<Integer, Double> entry = it.next();
                        int globalNext = entry.getKey();
                        double p = entry.getValue();
                        Integer subNext = globalToSub.get(globalNext);
                        if (subNext != null && p > 0.0) {
                            newDist.add(subNext, p);
                        }
                    }
                }
                if (!newDist.isEmpty()) {
                    int choiceIdx = subMDP.addChoice(i, newDist);
                    transitionsCopied++;
                    globalChoiceIndices.add(c);
                    Object action = globalMDP.getAction(globalS, c);
                    if (action != null) {
                        subMDP.setAction(i, choiceIdx, action);
                    }
                }
            }
            if (!globalChoiceIndices.isEmpty()) {
                int[] mapping = globalChoiceIndices.stream().mapToInt(Integer::intValue).toArray();
                subMDP.storeActionChoiceMapForState(i, mapping);
            }
        }
        debug(" Copied " + transitionsCopied + " transitions originating from local states.");
        int selfLoopsAdded = 0;
        for (int i = 0; i < boundaryN; i++) {
            int localIdx = subN + i;
            Distribution<Double> dist = new Distribution<>(subMDP.getEvaluator());
            dist.add(localIdx, 1.0);
            subMDP.addChoice(localIdx, dist);
            selfLoopsAdded++;
        }
        debug(" Added " + selfLoopsAdded + " self-loops for boundary states.");
        debug(" Building StatesList for subMDP...");
        List<State> subStatesList = new ArrayList<>(totalN);
        int stateListErrors = 0;
        for (int i = 0; i < totalN; i++) {
            int globalIndex;
            boolean isLocal = (i < subN);
            if (isLocal) {
                globalIndex = localList.get(i);
            } else {
                globalIndex = boundaryList.get(i - subN);
            }
            if (globalIndex >= 0 && globalIndex < globalStatesList.size()) {
                State originalState = globalStatesList.get(globalIndex);
                if (originalState != null) {
                    State subState = new State(originalState);
                    subStatesList.add(subState);
                } else {
                    warn(" Null State object found in global list at index: " + globalIndex + " for sub-state " + i);
                    subStatesList.add(new State(7));
                    stateListErrors++;
                }
            } else {
                warn(" Global index " + globalIndex + " out of bounds for global StatesList (size " + globalStatesList.size() + ") needed for sub-state " + i);
                subStatesList.add(new State(7));
                stateListErrors++;
            }
        }
        subMDP.setStatesList(subStatesList);
        if (stateListErrors > 0) {
            warn(" Encountered " + stateListErrors + " errors while building subMDP StatesList.");
        } else {
            debug(" Successfully built StatesList for subMDP.");
        }
        try {
            subMDP.buildGlobalIndexMap(localList, boundaryList);
            debug(" Stored sub-to-global index map in subMDP.");
        } catch (Exception e) {
            error("Failed to store sub-to-global index map in subMDP object: " + e.getMessage());
            throw new PrismException("SubMDP class missing or failed buildGlobalIndexMap");
        }
        debug("Finished building subMDP (Total States: " + subMDP.getNumStates() + ")");
        return subMDP;
    }

    private Int2DoubleOpenHashMap buildBoundaryValMap(MDP<Double> subMDP, ZoneNode rootNode) {
        Int2DoubleOpenHashMap boundaryValMap = new Int2DoubleOpenHashMap();
        boolean isRewardComputation = (mdpRewards != null);
        if (!(subMDP instanceof MDPSimpleWithStatesList)) {
            return boundaryValMap;
        }
        MDPSimpleWithStatesList<Double> typedSubMDP = (MDPSimpleWithStatesList<Double>) subMDP;

        Int2DoubleOpenHashMap sparseGlobalValues;
        synchronized (rootNode) {
            sparseGlobalValues = rootNode.getLocalValues();
            if (sparseGlobalValues == null) {
                sparseGlobalValues = new Int2DoubleOpenHashMap();
            }
        }

        double defaultValue = isRewardComputation ? (min ? 1000.0 : 0.0) : 0.0;

        int subMDPStateCount = subMDP.getNumStates();
        for (int subIdx = 0; subIdx < subMDPStateCount; subIdx++) {

            if (isBoundaryState(subIdx, subMDP)) {
                int globalIdx = typedSubMDP.globalIndexOf(subIdx);
                if (globalIdx >= 0) {

                    boolean isGoal;
                    synchronized (globalGoalStates) {
                        isGoal = globalGoalStates.get(globalIdx);
                    }
                    if (isGoal) {

                        boundaryValMap.put(subIdx, isRewardComputation ? 0.0 : 1.0);
                        if (globalMDP instanceof MDPSimpleWithStatesList) {
                            List<State> states = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
                            if (globalIdx < states.size()) {
                                State state = states.get(globalIdx);
                                if (state.varValues != null && state.varValues.length > 0) {
                                    boolean allTasksComplete = true;
                                    StringBuilder taskStatus = new StringBuilder();
                                    for (String taskId : taskStatusIndices.keySet()) {
                                        Integer statusIndex = taskStatusIndices.get(taskId);
                                        if (statusIndex != null && statusIndex < state.varValues.length) {
                                            int status = (Integer) state.varValues[statusIndex];
                                            taskStatus.append(status);
                                            if (status != TASK_COMPLETE) {
                                                allTasksComplete = false;
                                            }
                                        } else {
                                            allTasksComplete = false;
                                        }
                                    }
                                    if (!allTasksComplete) {
                                        error("WARNING: State " + globalIdx + " marked as goal but has task status " +
                                                taskStatus.toString() + " (should be all COMPLETE)");
                                    }
                                }
                            }
                        }
                    } else {

                        double globalValue = sparseGlobalValues.getOrDefault(globalIdx, defaultValue);
                        boundaryValMap.put(subIdx, globalValue);

                        if (isRewardComputation && min && globalValue < 1.0) {
                            if (globalMDP instanceof MDPSimpleWithStatesList) {
                                List<State> states = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
                                if (globalIdx < states.size()) {
                                    State state = states.get(globalIdx);
                                    if (state.varValues.length >= NUM_STATE_VARIABLES) {
                                        String taskStatusStr = "unknown";
                                        String agentPosStr = "unknown";
                                        try {
                                            StringBuilder taskStatus = new StringBuilder();
                                            List<String> sortedTaskIds = new ArrayList<>(taskStatusIndices.keySet());
                                            Collections.sort(sortedTaskIds);
                                            for (String taskId : sortedTaskIds) {
                                                Integer statusIndex = taskStatusIndices.get(taskId);
                                                if (statusIndex != null && statusIndex < state.varValues.length) {
                                                    int status = (Integer) state.varValues[statusIndex];
                                                    taskStatus.append(status).append(",");
                                                }
                                            }
                                            if (taskStatus.length() > 0) {
                                                taskStatusStr = taskStatus.substring(0, taskStatus.length() - 1);
                                            }
                                            StringBuilder agentPos = new StringBuilder();
                                            List<String> sortedAgentIds = new ArrayList<>(agentXIndices.keySet());
                                            Collections.sort(sortedAgentIds);
                                            for (String agentId : sortedAgentIds) {
                                                Integer xIndex = agentXIndices.get(agentId);
                                                Integer yIndex = agentYIndices.get(agentId);
                                                if (xIndex != null && yIndex != null &&
                                                        xIndex < state.varValues.length && yIndex < state.varValues.length) {
                                                    int x = (Integer) state.varValues[xIndex];
                                                    int y = (Integer) state.varValues[yIndex];
                                                    agentPos.append("[").append(x).append(",").append(y).append("] ");
                                                }
                                            }
                                            agentPosStr = agentPos.toString().trim();
                                        } catch (Exception e) {
                                        }
                                        warn("BOUNDARY DEBUG: Non-goal state " + globalIdx +
                                                " (T:" + taskStatusStr +
                                                " A:" + agentPosStr + ") " +
                                                "has suspiciously low value: " + globalValue);
                                    }
                                }
                            }
                        }

                        if (isRewardComputation && min && Math.abs(globalValue - 1000.0) < 1e-6) {

                            globalValue = 500.0;

                            boundaryValMap.put(subIdx, globalValue);
                        }
                    }
                }
            }
        }
        if (boundaryValMap.size() > 0 && !disableRefinementAfterInitialization) {
            boolean isInitialZone = false;
            if (subMDP instanceof MDPSimpleWithStatesList) {
                MDPSimpleWithStatesList<Double> typed = (MDPSimpleWithStatesList<Double>) subMDP;
                int initialState = findInitialState();
                for (int i = 0; i < subMDP.getNumStates(); i++) {
                    if (typed.globalIndexOf(i) == initialState) {
                        isInitialZone = true;
                        break;
                    }
                }
            }
            if (isInitialZone) {
                info("HIERARCHICAL: Building boundary map for INITIAL STATE'S ZONE");
                info(" Boundary values that will affect paths from initial state:");
            }
            int count = 0;
            info("HIERARCHICAL: Boundary values for this sub-MDP (showing first 10):");
            for (Map.Entry<Integer, Double> entry : boundaryValMap.entrySet()) {
                if (count++ < 10) {
                    info(" SubMDP state " + entry.getKey() + " -> " + String.format("%.8f", entry.getValue()));
                }
            }
            info(" Total boundary states: " + boundaryValMap.size());
        }
        return boundaryValMap;
    }

    private boolean isBoundaryState(int subIdx, MDP<Double> subMDP) {
        MDPSimpleWithStatesList<Double> typedSubMDP =
                (MDPSimpleWithStatesList<Double>) subMDP;
        int numChoices = typedSubMDP.getNumChoices(subIdx);
        if (numChoices == 1) {
            Distribution<Double> dist = typedSubMDP.getChoice(subIdx, 0);
            if (dist.size() == 1 && dist.contains(subIdx)) {
                return true;
            }
        }
        return false;
    }

    private void solveSubMDP(ZoneNode childNode, ZoneNode parentNode) throws PrismException {

        MDP<Double> subMDP = getOrBuildSubMDP(childNode, parentNode);
        Int2DoubleOpenHashMap boundaryValMap = buildBoundaryValMap(subMDP, parentNode);
        ModelCheckerResult subResult = solveSubMDPWithBestAlgorithm(subMDP, boundaryValMap);
        updateZoneValuesFromResult(childNode, subResult, subMDP);
        childNode.setPreviousBoundaryValues(boundaryValMap);
        childNode.setEverSolved(true);
    }

    private void updateZoneValuesFromResult(ZoneNode zoneNode, ModelCheckerResult result, MDP<Double> subMDP) {
        boolean isRewardComputation = (mdpRewards != null);

        Int2DoubleOpenHashMap sparseValues = zoneNode.getLocalValues();
        if (sparseValues == null) {
            sparseValues = new Int2DoubleOpenHashMap(getStatesAsArray(zoneNode).length);
            zoneNode.setLocalValues(sparseValues);
        }

        Int2IntOpenHashMap sparsePolicy = zoneNode.getLocalPolicyMap();
        if (sparsePolicy == null) {
            sparsePolicy = new Int2IntOpenHashMap(getStatesAsArray(zoneNode).length);
            zoneNode.setLocalPolicy(sparsePolicy);
        }

        MDPSimpleWithStatesList<Double> typedSubMDP = (MDPSimpleWithStatesList<Double>) subMDP;
        double[] subValues = result.soln;
        int[] zoneStatesArray = getStatesAsArray(zoneNode);
        Set<Integer> zoneStates = new IntOpenHashSet(zoneStatesArray);

        int[] subPolicy = null;
        if (result.strat instanceof MDStrategyArray<?>) {
            MDStrategyArray<?> stratArray = (MDStrategyArray<?>) result.strat;
            subPolicy = stratArray.getChoicesArray();
        }
        if (subValues != null) {
            int updatedCount = 0;
            int significantValueCount = 0;

            sparseValues.clear();
            sparsePolicy.clear();
            for (int localIdx = 0; localIdx < subValues.length; localIdx++) {
                int globalIdx = typedSubMDP.globalIndexOf(localIdx);
                if (globalIdx >= 0) {

                    if (zoneStates.contains(globalIdx)) {
                        double newVal = subValues[localIdx];

                        sparseValues.put(globalIdx, newVal);
                        updatedCount++;

                        if (subPolicy != null && localIdx < subPolicy.length) {

                            int action = subPolicy[localIdx];
                            if (action >= 0) {
                                sparsePolicy.put(globalIdx, action);
                            }
                        }
                    }
                }
            }
            debug("Updated " + updatedCount + " values in zone " + zoneNode.getZoneId());
        }

        synchronized (globalGoalStates) {
            for (int s = globalGoalStates.nextSetBit(0); s >= 0; s = globalGoalStates.nextSetBit(s + 1)) {
                if (zoneStates.contains(s)) {

                    sparseValues.put(s, isRewardComputation ? 0.0 : 1.0);

                    sparsePolicy.put(s, -1);
                }
            }
        }
    }

    private void propagateUp(ZoneNode node) {
        if (node == null || node.getChildren().isEmpty()) return;

        Int2DoubleOpenHashMap combinedValues = combineChildrenValuesSparse(node);
        Int2IntOpenHashMap combinedPolicy = combineChildrenPoliciesSparse(node);

        node.setLocalValues(combinedValues);
        node.setLocalPolicy(combinedPolicy);

        ensureGoalStatesSparse(node);
        debug("Propagated values and policy up to zone " + node.getZoneId() +
                " at depth " + node.getDepth() + " (" + combinedValues.size() + " states)");
    }

    private void ensureGoalStatesSparse(ZoneNode node) {
        Int2DoubleOpenHashMap values = node.getLocalValues();
        if (values == null) return;
        boolean isRewardComputation = (mdpRewards != null);
        int[] nodeStatesArray = getStatesAsArray(node);
        IntOpenHashSet nodeStates = new IntOpenHashSet(nodeStatesArray);

        for (int s = globalGoalStates.nextSetBit(0); s >= 0; s = globalGoalStates.nextSetBit(s + 1)) {
            if (nodeStates.contains(s)) {

                values.put(s, isRewardComputation ? 0.0 : 1.0);
            }
        }
    }

    private Int2DoubleOpenHashMap combineChildrenValuesSparse(ZoneNode node) {
        boolean isRewardComputation = (mdpRewards != null);

        Int2DoubleOpenHashMap combinedValues = new Int2DoubleOpenHashMap();

        Int2DoubleOpenHashMap nodeValues = node.getLocalValues();
        if (nodeValues != null) {
            combinedValues.putAll(nodeValues);
        }

        for (ZoneNode child : node.getChildren()) {
            Int2DoubleOpenHashMap childValues = child.getLocalValues();
            if (childValues != null) {

                for (var entry : childValues.int2DoubleEntrySet()) {
                    int state = entry.getIntKey();
                    double childValue = entry.getDoubleValue();
                    if (!combinedValues.containsKey(state)) {

                        combinedValues.put(state, childValue);
                    } else {

                        double currentValue = combinedValues.get(state);
                        boolean updateValue = false;
                        if (isRewardComputation) {
                            updateValue = min ? (childValue < currentValue) : (childValue > currentValue);
                        } else {

                            updateValue = childValue > currentValue;
                        }
                        if (updateValue) {
                            combinedValues.put(state, childValue);
                        }
                    }
                }
            }
        }
        return combinedValues;
    }

    private Int2IntOpenHashMap combineChildrenPoliciesSparse(ZoneNode node) {
        boolean isRewardComputation = (mdpRewards != null);

        Int2IntOpenHashMap combinedPolicy = new Int2IntOpenHashMap();

        Int2DoubleOpenHashMap combinedValues = combineChildrenValuesSparse(node);

        for (ZoneNode child : node.getChildren()) {
            Int2DoubleOpenHashMap childValues = child.getLocalValues();
            Int2IntOpenHashMap childPolicy = child.getLocalPolicyMap();
            if (childValues != null && childPolicy != null) {
                for (var entry : childPolicy.int2IntEntrySet()) {
                    int state = entry.getIntKey();
                    int childAction = entry.getIntValue();
                    if (childValues.containsKey(state) && combinedValues.containsKey(state)) {
                        double childValue = childValues.get(state);
                        double combinedValue = combinedValues.get(state);

                        if (Math.abs(childValue - combinedValue) < 1e-9) {
                            combinedPolicy.put(state, childAction);
                        }
                    }
                }
            }
        }
        return combinedPolicy;
    }

    private List<Set<Integer>> partitionByTaskStates(Set<Integer> states) throws PrismException {
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            throw new PrismException("partitionByTaskStates requires MDPSimpleWithStatesList");
        }
        List<State> statesList = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
        if (taskVariables.isEmpty()) {
            info("No task variables detected, using single partition");
            List<Set<Integer>> result = new ArrayList<>();
            result.add(states);
            return result;
        }

        Map<String, Set<Integer>> taskBuckets = new LinkedHashMap<>();
        for (int s : states) {
            if (s < 0 || s >= statesList.size()) continue;
            State currentState = statesList.get(s);
            if (currentState == null || currentState.varValues == null) continue;
            try {
                String key = createTaskStateString(currentState);
                if (!key.isEmpty()) {
                    taskBuckets.computeIfAbsent(key, k -> new HashSet<>()).add(s);
                }
            } catch (Exception e) {
                continue;
            }
        }

        List<Set<Integer>> result = new ArrayList<>();
        List<String> sortedTaskStates = new ArrayList<>(taskBuckets.keySet());
        Collections.sort(sortedTaskStates);
        for (String taskState : sortedTaskStates) {
            Set<Integer> statesInBucket = taskBuckets.get(taskState);
            if (!statesInBucket.isEmpty()) {
                result.add(statesInBucket);
                info("Task state " + taskState + ": " + statesInBucket.size() + " states");
            }
        }
        return result;
    }

    private String createCapabilityAwareKey(State state, Map<String, Set<String>> agentCapabilities) {
        StringBuilder key = new StringBuilder();

        String taskState = createTaskStateString(state);
        key.append(taskState);

        Set<String> pendingTasks = new HashSet<>();
        List<String> sortedTaskIds = new ArrayList<>(taskStatusIndices.keySet());
        Collections.sort(sortedTaskIds);
        for (int i = 0; i < sortedTaskIds.size(); i++) {
            String taskId = sortedTaskIds.get(i);
            Integer varIndex = taskStatusIndices.get(taskId);
            if (varIndex != null && varIndex < state.varValues.length) {
                if ((Integer) state.varValues[varIndex] == TASK_PENDING) {
                    pendingTasks.add(taskId);
                }
            }
        }

        if (pendingTasks.isEmpty()) {
            return key.toString();
        }

        Set<String> relevantAgents = new HashSet<>();
        for (Map.Entry<String, Set<String>> entry : agentCapabilities.entrySet()) {
            String agent = entry.getKey();
            Set<String> capabilities = entry.getValue();

            for (String task : pendingTasks) {
                if (capabilities.contains(task)) {
                    relevantAgents.add(agent);
                    break;
                }
            }
        }

        key.append("_");
        List<String> sortedAgents = new ArrayList<>(relevantAgents);
        Collections.sort(sortedAgents);
        for (String agent : sortedAgents) {

            Integer xIndex = agentXIndices.get(agent);
            Integer yIndex = agentYIndices.get(agent);
            if (xIndex != null && yIndex != null &&
                    xIndex < state.varValues.length && yIndex < state.varValues.length) {
                key.append(agent).append(":");
                key.append(state.varValues[xIndex]).append(",");
                key.append(state.varValues[yIndex]).append(";");
            }
        }
        return key.toString();
    }

    private List<Set<Integer>> partitionSpatially(Set<Integer> states, int gridX, int gridY) throws PrismException {
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            throw new PrismException("partitionSpatially requires MDPSimpleWithStatesList");
        }
        List<State> statesList = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
        int zoneWidth = Math.max(1, (MAXX + 1) / gridX);
        int zoneHeight = Math.max(1, (MAXY + 1) / gridY);
        List<Set<Integer>> spatialBuckets = new ArrayList<>();
        for (int i = 0; i < gridX * gridY; i++) {
            spatialBuckets.add(new HashSet<>());
        }
        for (int s : states) {
            if (s < 0 || s >= statesList.size()) continue;
            State currentState = statesList.get(s);
            if (currentState == null || currentState.varValues == null) continue;
            if (currentState.varValues.length < NUM_STATE_VARIABLES) continue;
            try {
                Integer firstAgentXIndex = getFirstAgentXIndex();
                Integer firstAgentYIndex = getFirstAgentYIndex();
                if (firstAgentXIndex != null && firstAgentYIndex != null &&
                        firstAgentXIndex < currentState.varValues.length && firstAgentYIndex < currentState.varValues.length) {
                    int x1 = (Integer) currentState.varValues[firstAgentXIndex];
                    int y1 = (Integer) currentState.varValues[firstAgentYIndex];
                    int zoneX = Math.min(gridX - 1, x1 / zoneWidth);
                    int zoneY = Math.min(gridY - 1, y1 / zoneHeight);
                    int spatialIndex = zoneX * gridY + zoneY;
                    spatialBuckets.get(spatialIndex).add(s);
                }
            } catch (Exception e) {
                continue;
            }
        }
        List<Set<Integer>> result = new ArrayList<>();
        for (Set<Integer> bucket : spatialBuckets) {
            if (!bucket.isEmpty()) {
                result.add(bucket);
            }
        }
        return result;
    }

    private int findInitialState() {
        for (int s = 0; s < globalMDP.getNumStates(); s++) {
            if (globalMDP.isInitialState(s)) {
                return s;
            }
        }
        return -1;
    }

    private void collectLeafNodes(ZoneNode node, List<ZoneNode> leafNodes) {
        if (node.getChildren().isEmpty()) {
            leafNodes.add(node);
        } else {
            for (ZoneNode child : node.getChildren()) {
                collectLeafNodes(child, leafNodes);
            }
        }
    }

    private int countNodes(ZoneNode node) {
        int count = 1;
        for (ZoneNode child : node.getChildren()) {
            count += countNodes(child);
        }
        return count;
    }

    private int countLeafNodes(ZoneNode node) {
        if (node.getChildren().isEmpty()) {
            return 1;
        }
        int count = 0;
        for (ZoneNode child : node.getChildren()) {
            count += countLeafNodes(child);
        }
        return count;
    }

    private void propagateUpAll(ZoneNode node) {
        for (ZoneNode child : node.getChildren()) {
            propagateUpAll(child);
        }
        if (!node.getChildren().isEmpty()) {
            propagateUp(node);
        }
    }

    public ZoneNode getRootNode() {
        return rootNode;
    }

    private static final double EPSILON = 0.1;
    private static final double INITIAL_STATE_PRIORITY_BOOST = 2.0;
    private static final double HIGH_VALUE_ZONE_BOOST = 1.5;
    private static final double UNCERTAINTY_BOOST_SCALE = 4.0;
    private static final double HIGH_VALUE_THRESHOLD = 0.7;

    public int getGlobalIterations() {
        return globalIterations;
    }
    public int getTotalVIIterations() {
        return totalVIIterations;
    }
    public int getTotalNodes() {
        return totalNodes;
    }
    public int getLeafNodes() {
        return leafNodes;
    }
    public int getActualMaxDepth() {
        return actualMaxDepth;
    }
    public AtomicInteger getActualRefinements() {
        return actualRefinements;
    }
    public double getResultValue() {
        return resultValue;
    }

    private ModelCheckerResult solveSubMDPWithBestAlgorithm(
            MDP<Double> subMDP,
            Int2DoubleOpenHashMap boundaryValues) throws PrismException {
        boolean isRewardComputation = (mdpRewards != null);
        if (isRewardComputation) {
            boolean foundHighReward = false;
            for (int s = 0; s < subMDP.getNumStates(); s++) {
                for (int a = 0; a < subMDP.getNumChoices(s); a++) {
                    double reward = mdpRewards.getTransitionReward(s, a);
                    if (reward > 1.1) {
                        Object actionLabel = subMDP.getAction(s, a);
                        debug("HIGH REWARD DETECTED: State=" + s +
                                ", Action=" + a + " (Label: " + actionLabel + ")" +
                                ", Reward=" + reward);
                        foundHighReward = true;
                    }
                }
            }
            if (!foundHighReward) {
                warn("WARNING: No high-value rewards (>1.1) found in this subMDP. Task costs may be missing!");
            }
        }
        if (isRewardComputation) {
            if (subMDP.getNumStates() > 2000) {
                debug("Using parallel Jacobi for large reward computation (" +
                        subMDP.getNumStates() + " states)");
                return solveRestrictedMDPWithParallelJacobi(
                        subMDP, boundaryValues, mdpRewards, min);
            } else {
                return solveRestrictedMDPWithRewards(
                        subMDP, boundaryValues, mdpRewards, min);
            }
        } else {
            return solveRestrictedMDP(subMDP, boundaryValues);
        }
    }

    public ModelCheckerResult solveRestrictedMDP(MDP<Double> subMDP,
                                                 Int2DoubleOpenHashMap boundaryValMap)
            throws PrismException {
        int n = subMDP.getNumStates();
        double[] localValues = new double[n];
        int[] localPolicy = new int[n];
        BitSet boundary = new BitSet(n);
        BitSet localGoals = new BitSet(n);
        int highValueBoundaries = 0;
        for (Map.Entry<Integer, Double> entry : boundaryValMap.entrySet()) {
            if (entry.getValue() > 0.1) {
                highValueBoundaries++;
            }
        }
        if (highValueBoundaries > 0) {
            for (Map.Entry<Integer, Double> entry : boundaryValMap.entrySet()) {
                if (entry.getValue() > 0.1) {
                }
            }
        }
        for (int s = 0; s < n; s++) {
            localValues[s] = 0;
            localPolicy[s] = 0;
        }
        for (Map.Entry<Integer, Double> entry : boundaryValMap.entrySet()) {
            int s = entry.getKey();
            double val = entry.getValue();
            if (s >= 0 && s < n) {
                localValues[s] = val;
                boundary.set(s);
                if (Math.abs(val - 1.0) < 1e-6) {
                    localGoals.set(s);
                }
            }
        }
        BitSet nonBoundary = new BitSet(n);
        for (int s = 0; s < n; s++) {
            if (!boundary.get(s)) {
                nonBoundary.set(s);
            }
        }
        if (nonBoundary.isEmpty()) {
            ModelCheckerResult result = new ModelCheckerResult();
            result.soln = localValues;
            result.numIters = 0;
            return result;
        }
        MDPSimpleWithStatesList<Double> typedSubMDP = (MDPSimpleWithStatesList<Double>) subMDP;
        final int MAX_ITERS = 1000;
        final double EPSILON = 1e-6;
        int iterations = 0;
        double maxDiff = Double.POSITIVE_INFINITY;
        while (iterations < MAX_ITERS && maxDiff > EPSILON) {
            iterations++;
            maxDiff = 0.0;
            for (int s = nonBoundary.nextSetBit(0); s >= 0; s = nonBoundary.nextSetBit(s + 1)) {
                double oldVal = localValues[s];
                double bestVal = 0.0;
                int bestAction = -1;
                int numChoices = subMDP.getNumChoices(s);
                for (int a = 0; a < numChoices; a++) {
                    double actionVal = 0.0;
                    Iterator<Map.Entry<Integer, Double>> it = subMDP.getTransitionsIterator(s, a);
                    while (it.hasNext()) {
                        Map.Entry<Integer, Double> entry = it.next();
                        int nextState = entry.getKey();
                        double prob = entry.getValue();
                        actionVal += prob * localValues[nextState];
                    }
                    if (bestAction == -1 || actionVal > bestVal) {
                        bestVal = actionVal;
                        bestAction = a;
                    }
                }
                if (bestAction != -1) {
                    localValues[s] = bestVal;
                    localPolicy[s] = bestAction;
                    double diff = Math.abs(bestVal - oldVal);
                    if (diff > maxDiff) {
                        maxDiff = diff;
                    }
                }
            }
            if (iterations % 10 == 0 || iterations == 1 || iterations == 5 || maxDiff < EPSILON) {
                if (iterations == 1 || iterations % 20 == 0 || maxDiff < EPSILON) {
                    int samplesShown = 0;
                    for (int s = nonBoundary.nextSetBit(0); s >= 0 && samplesShown < 5; s = nonBoundary.nextSetBit(s + 1)) {
                        int global = typedSubMDP.globalIndexOf(s);
                        samplesShown++;
                    }
                }
            }
        }
        double minVal = Double.POSITIVE_INFINITY;
        double maxVal = Double.NEGATIVE_INFINITY;
        int highValueStates = 0;
        for (int s = nonBoundary.nextSetBit(0); s >= 0; s = nonBoundary.nextSetBit(s + 1)) {
            if (localValues[s] < minVal) minVal = localValues[s];
            if (localValues[s] > maxVal) maxVal = localValues[s];
            if (localValues[s] > 0.5) highValueStates++;
        }
        if (nonBoundary.isEmpty()) {
        } else {
        }
        ModelCheckerResult result = new ModelCheckerResult();
        result.soln = localValues;
        result.numIters = iterations;
        result.strat = new MDStrategyArray<>(subMDP, localPolicy);
        return result;
    }

    public ModelCheckerResult solveRestrictedMDPWithRewards(
            MDP<Double> subMDP,
            Int2DoubleOpenHashMap boundaryValMap,
            MDPRewards<Double> rewards,
            boolean min) throws PrismException {
        int n = subMDP.getNumStates();
        double[] localValues = new double[n];
        int[] localPolicy = new int[n];
        BitSet boundary = new BitSet(n);
        BitSet localGoals = new BitSet(n);
        debug("solveRestrictedMDPWithRewards: subMDP has " + n + " states, "
                + boundaryValMap.size() + " boundary values, computing "
                + (min ? "min" : "max") + " rewards");
        double defaultValue = min ? 1000.0 : 0.0;
        for (int s = 0; s < n; s++) {
            localValues[s] = defaultValue;
            localPolicy[s] = 0;
        }
        for (Map.Entry<Integer, Double> entry : boundaryValMap.entrySet()) {
            int s = entry.getKey();
            double val = entry.getValue();
            if (s >= 0 && s < n) {
                localValues[s] = val;
                boundary.set(s);
                if (Math.abs(val) < 1e-9) {
                    localGoals.set(s);
                }
            }
        }
        if (subMDP instanceof MDPSimpleWithStatesList) {
            MDPSimpleWithStatesList<Double> typedSubMDP = (MDPSimpleWithStatesList<Double>) subMDP;
            int goalCount = 0;
            for (int s = 0; s < n; s++) {

                if (!boundary.get(s)) {
                    int globalIdx = typedSubMDP.getGlobalStateIndex(s);
                    if (globalIdx >= 0 && globalGoalStates.get(globalIdx)) {

                        localValues[s] = 0.0;
                        boundary.set(s);
                        localGoals.set(s);
                        goalCount++;
                    }
                }
            }
            if (goalCount > 0) {
                debug("Identified and fixed " + goalCount + " goal states with value 0.0");
            }
        }
        BitSet nonBoundary = new BitSet(n);
        for (int s = 0; s < n; s++) {
            if (!boundary.get(s)) {
                nonBoundary.set(s);
            }
        }
        if (nonBoundary.isEmpty()) {
            debug("No non-boundary states to update - returning fixed values");
            ModelCheckerResult result = new ModelCheckerResult();
            result.soln = localValues;
            result.numIters = 0;
            result.strat = new MDStrategyArray<>(subMDP, localPolicy);
            return result;
        }
        MDPRewards<Double> subRewards = rewards != null ? new SubMDPRewards(rewards, subMDP) : null;
        final FlattenedMDP flatMDP = new FlattenedMDP(subMDP, subRewards, this);
        final int MAX_ITERS = 2000;
        final double EPSILON = 1e-7;
        int iterations = 0;
        double maxDiff = Double.POSITIVE_INFINITY;
        while (iterations < MAX_ITERS && maxDiff > EPSILON) {
            iterations++;
            maxDiff = 0.0;
            for (int s = nonBoundary.nextSetBit(0); s >= 0; s = nonBoundary.nextSetBit(s + 1)) {
                double oldVal = localValues[s];
                if (localGoals.get(s)) {
                    if (oldVal != 0.0) {
                        localValues[s] = 0.0;
                    }
                    continue;
                }
                double bestVal = min ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
                int bestAction = -1;
                int numChoices = flatMDP.getNumChoices(s);
                if (numChoices == 0) {
                    if (min) localValues[s] = Double.POSITIVE_INFINITY;
                    continue;
                }
                for (int a = 0; a < numChoices; a++) {
                    double actionVal = flatMDP.performCSRBellmanBackup(s, a, localValues);
                    if ((min && (bestAction == -1 || actionVal < bestVal)) ||
                            (!min && (bestAction == -1 || actionVal > bestVal))) {
                        bestVal = actionVal;
                        bestAction = a;
                    }
                }
                if (bestAction != -1) {
                    localValues[s] = bestVal;
                    localPolicy[s] = bestAction;
                    double diff = Math.abs(bestVal - oldVal);
                    if (diff > maxDiff) {
                        maxDiff = diff;
                    }
                } else if (numChoices > 0) {
                    warn("State " + s + " had choices but no best action found (value remained " + bestVal + ")");
                    if(min) localValues[s] = Double.POSITIVE_INFINITY;
                }
            }
            if (iterations <= 5 || iterations % 100 == 0 || maxDiff < EPSILON) {
                debug(" SingleThread VI Iteration " + iterations + ": maxDiff = " + String.format("%.8g", maxDiff));
            }
        }
        if (iterations >= MAX_ITERS && maxDiff > EPSILON) {
            warn("SingleThread VI reached max iterations (" + MAX_ITERS + ") without full convergence (maxDiff=" + maxDiff + ")");
        } else {
            debug("SingleThread VI converged after " + iterations + " iterations (maxDiff=" + maxDiff + ")");
        }
        ModelCheckerResult result = new ModelCheckerResult();
        result.soln = localValues;
        result.numIters = iterations;
        result.strat = new MDStrategyArray<>(subMDP, localPolicy);
        return result;
    }

    private static class SubMDPRewards implements MDPRewards<Double> {
        private final MDPRewards<Double> globalRewards;
        private final MDPSimpleWithStatesList<Double> subMDP;
        public SubMDPRewards(MDPRewards<Double> globalRewards, MDP<Double> subMDP) {
            this.globalRewards = globalRewards;
            if (!(subMDP instanceof MDPSimpleWithStatesList)) {
                throw new IllegalArgumentException("SubMDP must be MDPSimpleWithStatesList for index mapping");
            }
            this.subMDP = (MDPSimpleWithStatesList<Double>) subMDP;
        }
        @Override
        public Double getStateReward(int s) {
            int globalIndex = subMDP.getGlobalStateIndex(s);
            if (globalIndex >= 0 && globalRewards != null) {
                return globalRewards.getStateReward(globalIndex);
            }
            return 0.0;
        }
        @Override
        public Double getTransitionReward(int s, int a) {
            int globalStateIndex = subMDP.getGlobalStateIndex(s);
            if (globalStateIndex >= 0 && globalRewards != null) {

                int globalChoiceIndex = subMDP.getGlobalChoiceIndex(s, a);
                if (globalChoiceIndex >= 0) {
                    return globalRewards.getTransitionReward(globalStateIndex, globalChoiceIndex);
                }
            }
            return 0.0;
        }
        public MDPRewards<Double> buildFromModel(Model<Double> model) {

            return this;
        }
        @Override
        public MDPRewards<Double> liftFromModel(Product<?> product) {

            return this;
        }
        @Override
        public boolean hasTransitionRewards() {
            return globalRewards != null && globalRewards.hasTransitionRewards();
        }
    }
    private static class FlattenedMDP {

        private final int numStates;
        private final int[] numChoices;

        private final int[][] transitionStarts;

        private final int[][] transitionEnds;

        private final int[] allSuccessors;
        private final double[] allProbabilities;

        private final int[] stateChoiceOffsets;
        private final int[] choiceEdgeOffsets;
        private final int[] csrSuccessors;
        private final double[] csrProbabilities;
        private final double[] choiceRewards;

        private final MDPRewards<Double> rewards;
        private final double[][] precomputedStateActionRewards;
        private final double[] precomputedStateRewards;

        private final HierarchicalZoneRefinement parentChecker;

        private final MDP<Double> originalSubMDP;

        public FlattenedMDP(MDP<Double> mdp, MDPRewards<Double> rewards, HierarchicalZoneRefinement parent) {
            if (mdp == null) {
                throw new IllegalArgumentException("MDP object cannot be null for FlattenedMDP.");
            }

            this.rewards = rewards;
            this.parentChecker = parent;
            this.originalSubMDP = mdp;
            this.numStates = mdp.getNumStates();
            this.numChoices = new int[numStates];
            this.transitionStarts = new int[numStates][];
            this.transitionEnds = new int[numStates][];
            this.precomputedStateActionRewards = new double[numStates][];
            this.precomputedStateRewards = new double[numStates];

            int totalChoices = 0;
            for (int s = 0; s < numStates; s++) {
                try {
                    totalChoices += mdp.getNumChoices(s);
                } catch (Exception e) {

                }
            }
            this.stateChoiceOffsets = new int[numStates + 1];
            this.choiceEdgeOffsets = new int[totalChoices + 1];
            this.choiceRewards = new double[totalChoices];

            int totalTransitions = 0;
            for (int s = 0; s < numStates; s++) {
                int numChoicesS = 0;
                try {
                    numChoicesS = mdp.getNumChoices(s);
                } catch (Exception e) {
                    System.err.println("ERROR getting num choices for state " + s + ": " + e.getMessage());
                    numChoicesS = 0;
                }
                this.numChoices[s] = numChoicesS;
                if (numChoicesS > 0) {
                    this.transitionStarts[s] = new int[numChoicesS];
                    this.transitionEnds[s] = new int[numChoicesS];
                } else {
                    this.transitionStarts[s] = new int[0];
                    this.transitionEnds[s] = new int[0];
                }
                for (int a = 0; a < numChoicesS; a++) {
                    int transCount = 0;
                    try {
                        Iterator<Map.Entry<Integer, Double>> it = mdp.getTransitionsIterator(s, a);
                        if (it != null) {
                            while (it.hasNext()) {
                                it.next();
                                transCount++;
                            }
                        }
                    } catch (Exception e) {
                        System.err.println("ERROR iterating transitions for state " + s + ", action " + a + ": " + e.getMessage());
                    }
                    totalTransitions += transCount;
                }
            }
            this.allSuccessors = new int[totalTransitions];
            this.allProbabilities = new double[totalTransitions];
            this.csrSuccessors = new int[totalTransitions];
            this.csrProbabilities = new double[totalTransitions];
            int currentIndex = 0;
            int choiceIdx = 0;
            int csrEdgeIdx = 0;
            for (int s = 0; s < numStates; s++) {
                this.stateChoiceOffsets[s] = choiceIdx;
                for (int a = 0; a < this.numChoices[s]; a++) {
                    this.transitionStarts[s][a] = currentIndex;
                    this.choiceEdgeOffsets[choiceIdx] = csrEdgeIdx;

                    try {
                        Iterator<Map.Entry<Integer, Double>> it = mdp.getTransitionsIterator(s, a);
                        if (it != null) {
                            while (it.hasNext()) {
                                Map.Entry<Integer, Double> entry = it.next();
                                if (currentIndex < totalTransitions) {
                                    this.allSuccessors[currentIndex] = entry.getKey();
                                    this.allProbabilities[currentIndex] = entry.getValue();

                                    this.csrSuccessors[csrEdgeIdx] = entry.getKey();
                                    this.csrProbabilities[csrEdgeIdx] = entry.getValue();
                                    currentIndex++;
                                    csrEdgeIdx++;
                                } else {
                                    System.err.println("ERROR: Exceeded calculated total transitions while filling arrays at state " + s + ", action " + a);
                                    break;
                                }
                            }
                        }
                    } catch (Exception e) {
                        System.err.println("ERROR filling transitions for state " + s + ", action " + a + ": " + e.getMessage());
                    }
                    this.transitionEnds[s][a] = currentIndex;
                    choiceIdx++;
                }
            }
            if (currentIndex != totalTransitions) {
                System.err.println("[FlattenedMDP Warning] Final index ("+currentIndex+") does not match total counted transitions ("+totalTransitions+").");
            }
            for (int s = 0; s < numStates; s++) {
                int numChoicesS = this.numChoices[s];
                this.precomputedStateActionRewards[s] = new double[numChoicesS];

                if (rewards != null) {
                    try {
                        this.precomputedStateRewards[s] = rewards.getStateReward(s);
                    } catch (Exception e) {
                        this.precomputedStateRewards[s] = 0.0;
                    }
                } else {
                    this.precomputedStateRewards[s] = 0.0;
                }

                for (int a = 0; a < numChoicesS; a++) {

                }
            }
            this.stateChoiceOffsets[numStates] = choiceIdx;
            this.choiceEdgeOffsets[choiceIdx] = csrEdgeIdx;

            choiceIdx = 0;
            for (int s = 0; s < numStates; s++) {
                for (int a = 0; a < this.numChoices[s]; a++) {
                    if (rewards != null) {
                        try {
                            double transitionReward = rewards.getTransitionReward(s, a);
                            this.precomputedStateActionRewards[s][a] = transitionReward;
                            this.choiceRewards[choiceIdx] = transitionReward;
                        } catch (Exception e) {
                            this.precomputedStateActionRewards[s][a] = 0.0;
                            this.choiceRewards[choiceIdx] = 0.0;
                        }
                    } else {
                        this.precomputedStateActionRewards[s][a] = 0.0;
                        this.choiceRewards[choiceIdx] = 0.0;
                    }
                    choiceIdx++;
                }
            }
        }

        public double getImmediateReward(int s, int a) {

            if (s < 0 || s >= numStates || a < 0 || a >= this.numChoices[s]) {
                System.err.println("ERROR: Invalid indices in getImmediateReward s=" + s + " a=" + a);
                return 0.0;
            }

            return this.precomputedStateActionRewards[s][a];
        }

        public double getStateReward(int s) {

            if (s < 0 || s >= numStates) {
                System.err.println("ERROR: Invalid state index in getStateReward s=" + s);
                return 0.0;
            }
            return this.precomputedStateRewards[s];
        }

        public double calculateExpectedValue(int s, int a, double[] values) {

            if (s < 0 || s >= numStates || a < 0 || a >= numChoices[s]) {
                System.err.println("ERROR: Invalid indices in calculateExpectedValue: s=" + s + ", a=" + a);
                return 0.0;
            }
            if (values == null || values.length != numStates) {
                System.err.println("ERROR: Invalid 'values' array passed to calculateExpectedValue (null or wrong size).");
                return 0.0;
            }
            double expectedValueSum = 0.0;

            int start = (transitionStarts[s] != null && a < transitionStarts[s].length) ? transitionStarts[s][a] : -1;
            int end = (transitionEnds[s] != null && a < transitionEnds[s].length) ? transitionEnds[s][a] : -1;

            if (start < 0 || end < 0 || start > end || end > allSuccessors.length) {
                System.err.println("ERROR: Invalid transition indices for state=" + s + ", action=" + a + " (start=" + start + ", end=" + end + ", max=" + allSuccessors.length + ")");
                return 0.0;
            }

            for (int i = start; i < end; i++) {
                int successorState = allSuccessors[i];
                double probability = allProbabilities[i];

                if (successorState < 0 || successorState >= numStates) {
                    System.err.println("ERROR: Invalid successor state index (" + successorState + ") found in transition data for state=" + s + ", action=" + a);
                    continue;
                }
                double successorValue = values[successorState];

                if (successorValue == Double.POSITIVE_INFINITY) {
                    return Double.POSITIVE_INFINITY;
                }

                if (!Double.isNaN(successorValue) && successorValue != Double.NEGATIVE_INFINITY) {

                    expectedValueSum += probability * successorValue;
                }
            }

            if (expectedValueSum == Double.POSITIVE_INFINITY) { return Double.POSITIVE_INFINITY; }
            if (expectedValueSum == Double.NEGATIVE_INFINITY) { return Double.NEGATIVE_INFINITY; }
            if (expectedValueSum > Double.MAX_VALUE / 2) { return Double.POSITIVE_INFINITY; }
            if (expectedValueSum < -Double.MAX_VALUE / 2) { return Double.NEGATIVE_INFINITY; }
            return expectedValueSum;
        }

        public int getNumChoices(int s) {
            if (s >= 0 && s < numStates) {
                return numChoices[s];
            } else {
                System.err.println("ERROR: Invalid state index in getNumChoices: s=" + s);
                return 0;
            }
        }

        public int getNumStates() {
            return numStates;
        }

        public State getState(int s) {

            if (originalSubMDP instanceof MDPSimpleWithStatesList) {
                MDPSimpleWithStatesList<Double> typedMDP = (MDPSimpleWithStatesList<Double>) originalSubMDP;
                List<State> statesList = typedMDP.getStatesList();
                if (statesList != null && s >= 0 && s < statesList.size()) {
                    return statesList.get(s);
                }
            }
            return null;
        }

        public Object getAction(int s, int a) {
            try {
                return originalSubMDP.getAction(s, a);
            } catch (Exception e) {
                return null;
            }
        }

        public double performCSRBellmanBackup(int s, int a, double[] values) {

            int choiceIdx = stateChoiceOffsets[s] + a;

            double stateReward = precomputedStateRewards[s];

            double actionReward = choiceRewards[choiceIdx];

            double expectedValue = 0.0;
            int edgeStart = choiceEdgeOffsets[choiceIdx];
            int edgeEnd = choiceEdgeOffsets[choiceIdx + 1];

            for (int e = edgeStart; e < edgeEnd; e++) {
                int successor = csrSuccessors[e];
                double prob = csrProbabilities[e];
                double succValue = values[successor];

                if (succValue == Double.POSITIVE_INFINITY) {
                    return Double.POSITIVE_INFINITY;
                }

                if (!Double.isNaN(succValue) && succValue != Double.NEGATIVE_INFINITY) {
                    expectedValue += prob * succValue;
                }
            }

            double totalValue = stateReward + actionReward + expectedValue;

            if (totalValue > Double.MAX_VALUE / 2) return Double.POSITIVE_INFINITY;
            if (totalValue < -Double.MAX_VALUE / 2) return Double.NEGATIVE_INFINITY;

            return totalValue;
        }
    }

    public ModelCheckerResult solveRestrictedMDPWithParallelJacobi(
            MDP<Double> subMDP,
            Int2DoubleOpenHashMap boundaryValues,
            MDPRewards<Double> rewards,
            boolean min) throws PrismException {
        int numStates = subMDP.getNumStates();

        double[] currentValues = new double[numStates];
        double[] nextValues = new double[numStates];

        boolean generatePolicy = true;
        int[] policy = generatePolicy ? new int[numStates] : null;

        MDPRewards<Double> subRewards = rewards != null ? new SubMDPRewards(rewards, subMDP) : null;
        final FlattenedMDP flatMDP = new FlattenedMDP(subMDP, subRewards, this);

        final BitSet boundarySet = new BitSet(numStates);
        for (Integer boundaryState : boundaryValues.keySet()) {
            if (boundaryState >= 0 && boundaryState < numStates) {
                boundarySet.set(boundaryState);
            }
        }

        for (int s = 0; s < numStates; s++) {
            if (boundarySet.get(s)) {
                double boundaryVal = boundaryValues.get(s);
                currentValues[s] = boundaryVal;
                nextValues[s] = boundaryVal;
                if (policy != null) {
                    policy[s] = -1;
                }
            } else {

                double defaultVal = min ? 3000 : 0.0;
                currentValues[s] = defaultVal;
                nextValues[s] = defaultVal;
                if (policy != null) {
                    policy[s] = -1;
                }
            }
        }

        if (subMDP instanceof MDPSimpleWithStatesList) {
            MDPSimpleWithStatesList<Double> typedSubMDP = (MDPSimpleWithStatesList<Double>) subMDP;
            int goalCount = 0;
            for (int s = 0; s < numStates; s++) {

                if (!boundarySet.get(s)) {
                    int globalIdx = typedSubMDP.getGlobalStateIndex(s);
                    if (globalIdx >= 0 && globalGoalStates.get(globalIdx)) {

                        currentValues[s] = 0.0;
                        nextValues[s] = 0.0;
                        boundarySet.set(s);
                        if (policy != null) {
                            policy[s] = -1;
                        }
                        goalCount++;
                    }
                }
            }
            if (goalCount > 0) {
                debug("Parallel Jacobi: Identified and fixed " + goalCount + " goal states with value 0.0");
            }
        }

        int numProcessors = Runtime.getRuntime().availableProcessors();

        int availableThreads = Math.min(numProcessors,
                Math.max(1, numStates / 5000));

        int chunkSize = Math.max(5000, numStates / availableThreads);

        int numThreads = Math.min(availableThreads,
                Math.max(1, numStates / 10000));

        if (numStates < 4000 || numThreads <= 1) {

            return solveRestrictedMDPWithRewards(subMDP, boundaryValues, rewards, min);
        }

        ExecutorService executor = this.sharedExecutor;

        final int MAX_ITERATIONS = 5000;
        final double EPSILON = 1e-6;
        double maxDiff = Double.POSITIVE_INFINITY;
        int iterations = 0;

        final Phaser phaser = new Phaser(numThreads + 1);

        final double[] threadMaxDiffs = new double[numThreads];

        final double[][] valueBuffers = {currentValues, nextValues};
        final AtomicInteger currentBufferIndex = new AtomicInteger(0);

        for (int t = 0; t < numThreads; t++) {
            final int threadId = t;
            final int startState = t * chunkSize;
            final int endState = Math.min(startState + chunkSize, numStates);
            executor.submit(() -> {
                try {
                    while (true) {

                        int bufIdx = currentBufferIndex.get();
                        double[] sourceValues = valueBuffers[bufIdx];
                        double[] targetValues = valueBuffers[1 - bufIdx];

                        double localMaxDiff = processLockFreeChunk(
                                flatMDP,
                                sourceValues,
                                targetValues,
                                policy,
                                boundarySet,
                                boundaryValues,
                                min,
                                startState,
                                endState);

                        threadMaxDiffs[threadId] = localMaxDiff;

                        phaser.arriveAndAwaitAdvance();

                        if (phaser.isTerminated()) {
                            break;
                        }
                    }
                } catch (Exception e) {
                    mainLog.println("Phaser worker thread error: " + e.getMessage());
                }
            });
        }

        while (iterations < MAX_ITERATIONS && maxDiff > EPSILON) {

            phaser.arriveAndAwaitAdvance();

            maxDiff = 0.0;
            for (int t = 0; t < numThreads; t++) {
                maxDiff = Math.max(maxDiff, threadMaxDiffs[t]);
            }

            currentBufferIndex.set(1 - currentBufferIndex.get());
            iterations++;

            if (iterations % 100 == 0 || maxDiff < EPSILON) {

            }
        }

        phaser.forceTermination();

        int finalBufferIdx = currentBufferIndex.get();
        if (finalBufferIdx == 1) {
            System.arraycopy(nextValues, 0, currentValues, 0, numStates);
        }

        ModelCheckerResult result = new ModelCheckerResult();
        result.soln = currentValues;
        result.numIters = iterations;

        if (generatePolicy && policy != null) {
            result.strat = new MDStrategyArray<>(subMDP, policy);
        }
        return result;
    }

    private double processLockFreeChunk(
            FlattenedMDP flatMDP,
            double[] sourceValues,
            double[] targetValues,
            int[] policy,
            BitSet boundarySet,
            Int2DoubleOpenHashMap boundaryValues,
            boolean min,
            int startState,
            int endState) {
        double maxDiff = 0.0;

        for (int s = startState; s < endState; s++) {

            if (boundarySet.get(s)) {

                targetValues[s] = boundaryValues.get(s);
                if (policy != null) {
                    policy[s] = -1;
                }
                continue;
            }

            double oldVal = sourceValues[s];
            double bestVal = min ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
            int bestAction = -1;
            int numChoices = flatMDP.getNumChoices(s);

            if (numChoices == 0) {
                bestVal = min ? Double.POSITIVE_INFINITY : oldVal;
                bestAction = -1;
            } else {

                for (int a = 0; a < numChoices; a++) {

                    if (cachedAgentCapabilities != null && !cachedAgentCapabilities.isEmpty()) {

                        Object actionLabel = flatMDP.getAction(s, a);
                        if (actionLabel != null) {
                            String actionStr = actionLabel.toString();

                            String agent = null;
                            if (actionStr.contains("_")) {
                                agent = actionStr.substring(0, actionStr.indexOf("_"));
                            }

                            if (agent != null && cachedAgentCapabilities.containsKey(agent)) {
                                Set<String> agentCaps = cachedAgentCapabilities.get(agent);

                                State currentState = flatMDP.getState(s);
                                if (currentState != null) {

                                    Set<String> nextRequiredTasks = getNextRequiredTasks(currentState);

                                    boolean canDoNextTask = false;
                                    for (String task : nextRequiredTasks) {
                                        if (agentCaps.contains(task)) {
                                            canDoNextTask = true;
                                            break;
                                        }
                                    }

                                    if (!canDoNextTask && !nextRequiredTasks.isEmpty()) {
                                        continue;
                                    }
                                }
                            }
                        }
                    }

                    double actionVal = flatMDP.performCSRBellmanBackup(s, a, sourceValues);

                    if (min) {
                        if (bestAction == -1 || actionVal < bestVal) {
                            bestVal = actionVal;
                            bestAction = a;
                        }
                    } else {
                        if (bestAction == -1 || actionVal > bestVal) {
                            bestVal = actionVal;
                            bestAction = a;
                        }
                    }
                }
            }

            targetValues[s] = bestVal;

            if (policy != null) {
                policy[s] = bestAction;
            }

            double diff = Math.abs(bestVal - oldVal);
            if (diff > maxDiff) {
                maxDiff = diff;
            }
        }
        return maxDiff;
    }

    private IntOpenHashSet findBoundaryStates(Set<Integer> childStates) {
        IntOpenHashSet boundaryStates = new IntOpenHashSet();
        int gridSize = (int) Math.sqrt(globalMDP.getNumStates());
        for (int globalS : childStates) {
            int numChoices = globalMDP.getNumChoices(globalS);
            for (int c = 0; c < numChoices; c++) {
                Iterator<Map.Entry<Integer, Double>> it = globalMDP.getTransitionsIterator(globalS, c);
                while (it.hasNext()) {
                    Map.Entry<Integer, Double> e = it.next();
                    int globalNext = e.getKey();
                    if (!childStates.contains(globalNext)) {
                        boundaryStates.add(globalNext);
                    }
                }
            }
        }
        return boundaryStates;
    }

    private MDP<Double> getOrBuildSubMDP(ZoneNode zone, ZoneNode parentNode) throws PrismException {

        if (zone.getCachedSubMDP() != null) {
            return zone.getCachedSubMDP();
        }

        String cacheKey = createSubMDPCacheKey(zone);

        MDP<Double> subMDP = subMDPCache.computeIfAbsent(cacheKey, k -> {
            try {
                cacheMisses.incrementAndGet();
                debug("Building new sub-MDP for cache key: " + k);

                int[] stateArray = zone.getStateArray();
                if (stateArray == null) {
                    int[] zoneStatesArr = getStatesAsArray(zone);
                    Set<Integer> zoneStatesSet = new IntOpenHashSet(zoneStatesArr);
                    return buildSubMDP(zoneStatesSet, parentNode);
                }
                Set<Integer> stateSet = new HashSet<>();
                for (int s : stateArray) {
                    stateSet.add(s);
                }
                return buildSubMDP(stateSet, parentNode);
            } catch (PrismException e) {
                throw new RuntimeException("Failed to build sub-MDP", e);
            }
        });

        if (subMDPCache.get(cacheKey) == subMDP && cacheMisses.get() > 0) {

            int hits = cacheHits.incrementAndGet();
            int misses = cacheMisses.get();
            if ((hits + misses) % 50 == 0) {
                info("Sub-MDP cache: " + hits + " hits, " + misses + " misses (" +
                        (100 * hits / (hits + misses)) + "% hit rate)");
            }
        }

        zone.setCachedSubMDP(subMDP);
        return subMDP;
    }

    private String createSubMDPCacheKey(ZoneNode zone) throws PrismException {
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {

            return "zone_" + zone.getZoneId();
        }
        List<State> statesList = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();

        int[] stateArray = zone.getStateArray();
        Set<Integer> states;
        if (stateArray != null) {
            states = new HashSet<>();
            for (int s : stateArray) {
                states.add(s);
            }
        } else {
            int[] zoneStatesArr = getStatesAsArray(zone);
            states = new IntOpenHashSet(zoneStatesArr);
        }
        if (states.isEmpty()) {
            return "empty_zone";
        }

        StringBuilder keyBuilder = new StringBuilder();

        int firstState = states.iterator().next();
        State state = statesList.get(firstState);

        String taskState = createTaskStateString(state);
        keyBuilder.append("task:").append(taskState);

        if (cachedAgentCapabilities != null && !cachedAgentCapabilities.isEmpty()) {
            try {
                String capabilityKey = createCapabilityAwareKey(state, cachedAgentCapabilities);
                keyBuilder.append("_cap:").append(capabilityKey);
            } catch (Exception e) {

                keyBuilder.append("_spatial:").append(getZoneSpatialBounds(states));
            }
        } else {

            keyBuilder.append("_spatial:").append(getZoneSpatialBounds(states));
        }
        return keyBuilder.toString();
    }

    private Set<String> getNextRequiredTasks(State state) {
        Set<String> nextTasks = new HashSet<>();
        if (state == null || state.varValues == null) {
            return nextTasks;
        }

        for (Map.Entry<String, Integer> entry : taskStatusIndices.entrySet()) {
            String taskId = entry.getKey();
            Integer statusIndex = entry.getValue();
            if (statusIndex != null && statusIndex < state.varValues.length) {
                Object statusValue = state.varValues[statusIndex];

                if (statusValue instanceof Integer && (Integer)statusValue == 0) {
                    nextTasks.add(taskId);
                }
            }
        }
        return nextTasks;
    }

    private String getZoneSpatialBounds(Set<Integer> states) throws PrismException {
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            return "unknown";
        }
        List<State> statesList = ((MDPSimpleWithStatesList<Double>) globalMDP).getStatesList();
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;

        int sampled = 0;
        for (int s : states) {
            if (sampled++ > 100) break;
            State state = statesList.get(s);

            if (state.varValues.length >= 2) {
                int x = (Integer) state.varValues[0];
                int y = (Integer) state.varValues[1];
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
            }
        }
        return minX + "-" + maxX + "," + minY + "-" + maxY;
    }

    private int[] extractGreedyPolicyFromValues(double[] values) {
        try {
            final FlattenedMDP flat = new FlattenedMDP(globalMDP, mdpRewards, this);
            final int n = flat.getNumStates();
            int[] policy = new int[n];
            Arrays.fill(policy, -1);
            for (int s = 0; s < n; s++) {
                if (globalGoalStates != null && globalGoalStates.get(s)) {
                    policy[s] = -1;
                    continue;
                }
                int choices;
                try {
                    choices = flat.getNumChoices(s);
                } catch (Exception e) {
                    warn("Failed to read choices for state " + s + " while extracting policy: " + e.getMessage());
                    policy[s] = -1;
                    continue;
                }
                if (choices <= 0) {
                    policy[s] = -1;
                    continue;
                }
                double bestVal = min ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
                int bestA = -1;
                for (int a = 0; a < choices; a++) {
                    double q;
                    try {
                        q = flat.performCSRBellmanBackup(s, a, values);
                    } catch (Exception e) {
                        continue;
                    }
                    if (min) {
                        if (bestA == -1 || q < bestVal) { bestVal = q; bestA = a; }
                    } else {
                        if (bestA == -1 || q > bestVal) { bestVal = q; bestA = a; }
                    }
                }
                policy[s] = bestA;
            }
            return policy;
        } catch (Exception e) {
            warn("extractGreedyPolicyFromValues failed: " + e.getMessage());
            return null;
        }
    }

    private void simulatePolicyPath(int[] policy, int maxSteps) {
        info("\n--- Simulating Sample Policy Path ---");
        if (policy == null) {
            warn("Cannot simulate: Policy is null.");
            return;
        }
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            warn("Cannot simulate: MDP type does not support state details or transitions correctly.");
            return;
        }
        MDPSimpleWithStatesList<Double> mdp = (MDPSimpleWithStatesList<Double>) globalMDP;
        List<State> statesList = mdp.getStatesList();
        if (statesList == null) {
            warn("Cannot simulate: StatesList is null.");
            return;
        }
        int initialStateIndex = findInitialState();
        if (initialStateIndex == -1) {
            warn("Cannot find initial state in MDP.");
            return;
        }
        List<Pair<Integer, String>> path = new ArrayList<>();
        int currentStateIndex = initialStateIndex;
        Random random = new Random(TRACE_RANDOM_SEED);
        for (int step = 0; step < maxSteps; step++) {
            boolean isGoal = false;
            if (currentStateIndex < statesList.size()) {
                State s = statesList.get(currentStateIndex);
                if (s != null && s.varValues != null && s.varValues.length >= NUM_STATE_VARIABLES) {
                    try {
                        boolean allComplete = true;
                        for (String taskId : taskStatusIndices.keySet()) {
                            Integer statusIndex = taskStatusIndices.get(taskId);
                            if (statusIndex != null && statusIndex < s.varValues.length) {
                                int status = ((Number)s.varValues[statusIndex]).intValue();
                                if (status != TASK_COMPLETE) {
                                    allComplete = false;
                                    break;
                                }
                            } else {
                                allComplete = false;
                                break;
                            }
                        }
                        if (allComplete) {
                            isGoal = true;
                        }
                    } catch (Exception e) {
                        debug("Failed to inspect goal status during policy simulation at state " + currentStateIndex + ": " + e.getMessage());
                    }
                }
            }
            if (isGoal) {
                info("Goal reached at state " + currentStateIndex + " after " + step + " steps.");
                path.add(new Pair<>(currentStateIndex, "[GOAL_REACHED]"));
                break;
            }
            if (currentStateIndex >= policy.length || currentStateIndex < 0) {
                error("Current state index " + currentStateIndex + " out of policy bounds. Aborting.");
                break;
            }
            int actionIndex = policy[currentStateIndex];
            if (actionIndex < 0) {
                info("Policy indicates no action (goal/terminal/error?) at state " + currentStateIndex + " (ActionIndex=" + actionIndex + "). Stopping simulation.");
                path.add(new Pair<>(currentStateIndex, "[TERMINAL_OR_ERROR]"));
                break;
            }
            String actionLabel = "[Action N/A]";
            try {
                Object labelObj = mdp.getAction(currentStateIndex, actionIndex);
                actionLabel = (labelObj != null) ? labelObj.toString() : "[No Label]";
            } catch (Exception e) {
                warn("Error getting action label for state " + currentStateIndex + ", action " + actionIndex + ": " + e.getMessage());
            }
            path.add(new Pair<>(currentStateIndex, actionLabel));
            Distribution<Double> distribution = null;
            try{
                distribution = mdp.getChoice(currentStateIndex, actionIndex);
            } catch(Exception e) {
                error("Error getting distribution for state "+currentStateIndex+", action "+actionIndex+": "+e.getMessage()+". Aborting.");
                break;
            }
            if (distribution == null || distribution.isEmpty()) {
                error("Empty distribution for state " + currentStateIndex + ", action " + actionIndex + ". Aborting.");
                break;
            }
            double sample = random.nextDouble();
            double cumulativeProb = 0.0;
            int nextStateIndex = -1;
            Iterator<Map.Entry<Integer, Double>> it = distribution.iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, Double> entry = it.next();
                int successor = entry.getKey();
                double prob = entry.getValue();
                cumulativeProb += prob;
                if (sample <= cumulativeProb) {
                    nextStateIndex = successor;
                    break;
                }
            }
            if (nextStateIndex == -1) {
                Iterator<Map.Entry<Integer, Double>> itFallback = distribution.iterator();
                Map.Entry<Integer,Double> lastEntry = null;
                while(itFallback.hasNext()) { lastEntry = itFallback.next(); }
                if (lastEntry != null) {
                    nextStateIndex = lastEntry.getKey();
                    warn("Sampling failed, falling back to last state in distribution: " + nextStateIndex);
                } else {
                    error("Sampling failed and distribution appears empty for state " + currentStateIndex + ", action " + actionIndex + ". Aborting.");
                    break;
                }
            }
            currentStateIndex = nextStateIndex;
            if (step == maxSteps - 1) {
                info("Reached maximum simulation steps (" + maxSteps + "). Goal not reached.");
                path.add(new Pair<>(currentStateIndex, "[MAX_STEPS_REACHED]"));
            }
        }
        info("\n--- Simulated Path Trace ---");
        if (path.isEmpty()) {
            info("(No path generated)");
            return;
        }
        for (int i = 0; i < path.size(); i++) {
            Pair<Integer, String> step = path.get(i);
            int stateIdx = step.getKey();
            String actionTakenLabel = step.getValue();
            String stateDetail = "";
            if (stateIdx >= 0 && stateIdx < statesList.size()) {
                State s = statesList.get(stateIdx);
                if (s != null && s.varValues != null && s.varValues.length >= NUM_STATE_VARIABLES) {
                    try {
                        StringBuilder sb = new StringBuilder("(");
                        List<String> sortedTaskIds = new ArrayList<>(taskStatusIndices.keySet());
                        Collections.sort(sortedTaskIds);
                        for (int j = 0; j < sortedTaskIds.size(); j++) {
                            String taskId = sortedTaskIds.get(j);
                            Integer statusIndex = taskStatusIndices.get(taskId);
                            if (statusIndex != null && statusIndex < s.varValues.length) {
                                sb.append(taskId).append(":").append(s.varValues[statusIndex]);
                            } else {
                                sb.append(taskId).append(":?");
                            }
                            if (j < sortedTaskIds.size() - 1) sb.append(", ");
                        }
                        List<String> sortedAgentIds = new ArrayList<>(agentXIndices.keySet());
                        Collections.sort(sortedAgentIds);
                        for (String agentId : sortedAgentIds) {
                            Integer xIndex = agentXIndices.get(agentId);
                            Integer yIndex = agentYIndices.get(agentId);
                            if (xIndex != null && yIndex != null &&
                                    xIndex < s.varValues.length && yIndex < s.varValues.length) {
                                sb.append(", ").append(agentId).append(":[")
                                        .append(s.varValues[xIndex]).append(",")
                                        .append(s.varValues[yIndex]).append("]");
                            } else {
                                sb.append(", ").append(agentId).append(":[?,?]");
                            }
                        }
                        sb.append(")");
                        stateDetail = sb.toString();
                    } catch (Exception e) { stateDetail = "(Error reading state)";}
                } else { stateDetail = "(Invalid state object)";}
            } else { stateDetail = "(State index out of bounds)";}
            System.out.println(String.format("Step %d: State %d %s -> Action: %s",
                    i, stateIdx, stateDetail, actionTakenLabel));
        }
        info("--- End Simulation ---");
    }

    private double[] runPlannerValueIteration() throws PrismException {
        info("[Planner] Starting value iteration");
        long startTime = System.currentTimeMillis();

        info("[Planner] Flattening global MDP for faster access...");
        final FlattenedMDP flatGlobalMDP = new FlattenedMDP(globalMDP, mdpRewards, this);
        info("[Planner] Global MDP flattened.");

        info("[Planner] Creating fine-grained zone partitions...");
        List<ZoneNode> leafZones = createFineGrainedZones();
        info("[Planner] Created " + leafZones.size() + " zones (target was 50-100)");

        buildSmartZoneConnectivity(leafZones);
        info("[Planner] Zone connectivity built using smart sampling");

        int[] stateToZoneId = createStateToZoneIdMapping(leafZones);
        Map<Integer, ZoneNode> zoneIdToNode = new HashMap<>();
        for (ZoneNode zone : leafZones) {
            zoneIdToNode.put(zone.getZoneId(), zone);
        }

        int n = globalMDP.getNumStates();
        double[] currentValues = new double[n];
        double[] nextValues = new double[n];
        initializeGlobalValues(currentValues, nextValues);

        PriorityQueue<ZoneNode> activeZones = new PriorityQueue<>(
                (z1, z2) -> Double.compare(z2.getMaxBellmanResidual(), z1.getMaxBellmanResidual())
        );

        for (ZoneNode zone : leafZones) {
            zone.setMaxBellmanResidual(Double.POSITIVE_INFINITY);
            activeZones.add(zone);
        }

        int iter = 0;
        final int MAX_ITERATIONS = 2000;
        final double EPSILON = 1e-6;

        boolean isAsymmetric = (globalMDP.getNumStates() > 2000000);
        double RESIDUAL_THRESHOLD = isAsymmetric ? 0.1 : 1.0;
        int zonesProcessed = 0;
        int zonesSkipped = 0;

        final int initialState = findInitialState();
        double lastInitialValue = currentValues[initialState];
        int stableInitialCount = 0;

        ForkJoinPool fjPool = new ForkJoinPool();
        while (!activeZones.isEmpty() && iter < MAX_ITERATIONS) {

            int processorCount = Runtime.getRuntime().availableProcessors();
            int adaptiveBatch;
            if (isAsymmetric) {

                adaptiveBatch = iter < 50 ? processorCount * 3 :
                        iter < 200 ? processorCount * 2 :
                                processorCount + 5;
            } else {
                adaptiveBatch = iter < 50 ? processorCount * 2 :
                        iter < 200 ? processorCount + 10 :
                                processorCount;
            }
            int batchSize = Math.min(adaptiveBatch, activeZones.size());
            if (batchSize == 0) break;
            List<ZoneNode> zoneBatch = new ArrayList<>();
            Set<Integer> batchStates = new HashSet<>();

            int reAddCount = 0;
            while (zoneBatch.size() < batchSize && !activeZones.isEmpty() && reAddCount < activeZones.size() * 2) {
                ZoneNode zone = activeZones.poll();

                if (zone.getMaxBellmanResidual() < RESIDUAL_THRESHOLD) {
                    zonesSkipped++;
                    continue;
                }

                zoneBatch.add(zone);
                zonesProcessed++;

            }

            if (!zoneBatch.isEmpty()) {
                List<CompletableFuture<Double>> futures = new ArrayList<>();

                final double[] currentVals = currentValues;
                final double[] nextVals = nextValues;
                for (ZoneNode zone : zoneBatch) {
                    CompletableFuture<Double> future = CompletableFuture.supplyAsync(() -> {
                        try {

                            return updateZoneValuesOptimized(zone, currentVals, nextVals, flatGlobalMDP);
                        } catch (Exception e) {
                            mainLog.printWarning("Error updating zone " + zone.getZoneId() + ": " + e.getMessage());
                            return 0.0;
                        }
                    }, fjPool);
                    futures.add(future);
                }

                for (int i = 0; i < zoneBatch.size(); i++) {
                    try {
                        ZoneNode zone = zoneBatch.get(i);
                        double maxResidual = futures.get(i).get();
                        zone.setMaxBellmanResidual(maxResidual);

                        if (maxResidual > EPSILON) {

                            if (maxResidual > RESIDUAL_THRESHOLD) {
                                activeZones.add(zone);
                            }

                            double impact = maxResidual * 0.9;
                            for (int predId : zone.getPredecessorZones()) {
                                ZoneNode predZone = zoneIdToNode.get(predId);
                                if (predZone == null) continue;
                                synchronized(predZone) {
                                    if (impact > predZone.getMaxBellmanResidual() * 1.05) {
                                        activeZones.remove(predZone);
                                        predZone.setMaxBellmanResidual(impact);
                                        activeZones.add(predZone);
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        mainLog.printWarning("Error processing zone result: " + e.getMessage());
                    }
                }
            }

            double[] temp = currentValues;
            currentValues = nextValues;
            nextValues = temp;

            if (initialState >= 0) {
                double currentInitialValue = currentValues[initialState];
                double initialDiff = Math.abs(currentInitialValue - lastInitialValue);
                if (initialDiff < EPSILON) {
                    stableInitialCount++;

                    int requiredStable = isAsymmetric ? 5 : 10;
                    if (stableInitialCount > requiredStable) {
                        info("[Planner] Early termination: initial state converged to " + currentInitialValue);
                        break;
                    }
                } else {
                    stableInitialCount = 0;
                }
                lastInitialValue = currentInitialValue;
            }

            if (iter % 10 == 0 || iter < 5) {
                double maxActiveResidual = activeZones.isEmpty() ? 0.0 :
                        activeZones.peek().getMaxBellmanResidual();
                info("[Planner] Iteration " + iter +
                        ": Active zones = " + activeZones.size() +
                        ", Processed = " + zonesProcessed +
                        ", Skipped = " + zonesSkipped +
                        ", Max residual = " + maxActiveResidual +
                        ", Initial value = " + lastInitialValue +
                        ", Batch size = " + zoneBatch.size());
                zonesProcessed = 0;
                zonesSkipped = 0;
            }

            int adaptInterval = isAsymmetric ? 15 : 30;
            double adaptFactor = isAsymmetric ? 5.0 : 3.0;
            if (iter % adaptInterval == 0 && iter > 0) {
                RESIDUAL_THRESHOLD = Math.max(EPSILON, RESIDUAL_THRESHOLD / adaptFactor);
                info("[Planner] Adapting residual threshold to " + RESIDUAL_THRESHOLD);
            }
            iter++;
        }

        fjPool.shutdown();
        try {
            fjPool.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            fjPool.shutdownNow();
        }
        long endTime = System.currentTimeMillis();
        info("[Planner] Converged in " + iter + " iterations, " +
                (endTime - startTime) / 1000.0 + " seconds");
        if (initialState >= 0) {
            info("[Planner] Result: " + currentValues[initialState]);
        }
        return currentValues;
    }

    private void buildSmartZoneConnectivity(List<ZoneNode> zones) throws PrismException {
        info("[Planner] Building zone connectivity graph using sampling...");

        for (ZoneNode zone : zones) {
            zone.clearPredecessorZones();
            zone.clearSuccessorZones();
        }

        int[] stateToZone = new int[globalMDP.getNumStates()];
        Arrays.fill(stateToZone, -1);
        for (ZoneNode zone : zones) {
            int[] zoneStatesArr = getStatesAsArray(zone);
            for (int state : zoneStatesArr) {
                stateToZone[state] = zone.getZoneId();
            }
        }

        Map<Integer, ZoneNode> zoneIdToNode = new HashMap<>();
        for (ZoneNode zone : zones) {
            zoneIdToNode.put(zone.getZoneId(), zone);
        }

        for (ZoneNode zone : zones) {
            Set<Integer> successorZoneIds = new HashSet<>();

            int[] zoneStatesArr = getStatesAsArray(zone);
            int sampleSize = Math.min(50, zoneStatesArr.length);
            int processed = 0;
            int skipRate = Math.max(1, zoneStatesArr.length / sampleSize);
            int index = 0;
            for (int s : zoneStatesArr) {
                if (index++ % skipRate != 0) continue;
                if (processed >= sampleSize) break;
                processed++;

                int numChoices = globalMDP.getNumChoices(s);
                for (int a = 0; a < numChoices; a++) {
                    Iterator<Map.Entry<Integer, Double>> iter = globalMDP.getTransitionsIterator(s, a);
                    while (iter.hasNext()) {
                        int successor = iter.next().getKey();
                        if (successor >= 0 && successor < stateToZone.length) {
                            int succZoneId = stateToZone[successor];
                            if (succZoneId != -1 && succZoneId != zone.getZoneId()) {
                                successorZoneIds.add(succZoneId);
                            }
                        }
                    }
                }
            }

            for (int succId : successorZoneIds) {
                zone.addSuccessorZone(succId);
                ZoneNode successorNode = zoneIdToNode.get(succId);
                if (successorNode != null) {
                    successorNode.addPredecessorZone(zone.getZoneId());
                }
            }
        }

        double avgPred = zones.stream().mapToInt(z -> z.getPredecessorZones().size()).average().orElse(0);
        double avgSucc = zones.stream().mapToInt(z -> z.getSuccessorZones().size()).average().orElse(0);
        info("[Planner] Zone connectivity built: avg predecessors = " + String.format("%.2f", avgPred) +
                ", avg successors = " + String.format("%.2f", avgSucc));
    }

    private double updateZoneValuesOptimized(ZoneNode zone, double[] currentValues, double[] nextValues,
                                             FlattenedMDP flatMDP) throws PrismException {
        double maxResidual = 0.0;

        int[] zoneStatesArr = getStatesAsArray(zone);
        for (int s : zoneStatesArr) {

            if (globalGoalStates.get(s)) {
                nextValues[s] = currentValues[s];
                continue;
            }

            double optimalValue = min ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
            int numChoices = flatMDP.getNumChoices(s);

            if (numChoices == 0) {
                if (min) {
                    optimalValue = Double.POSITIVE_INFINITY;
                } else {
                    optimalValue = 0.0;
                }
            } else {
                for (int a = 0; a < numChoices; a++) {

                    double choiceValue = flatMDP.performCSRBellmanBackup(s, a, currentValues);

                    if (min) {
                        optimalValue = Math.min(optimalValue, choiceValue);
                    } else {
                        optimalValue = Math.max(optimalValue, choiceValue);
                    }
                }
            }

            if (Double.isInfinite(optimalValue)) {
                 if (!min && optimalValue == Double.NEGATIVE_INFINITY) {
                     optimalValue = 0.0;
                 }

            }

            double residual = Math.abs(optimalValue - currentValues[s]);
            maxResidual = Math.max(maxResidual, residual);

            nextValues[s] = optimalValue;
        }
        return maxResidual;
    }

    private List<ZoneNode> createFineGrainedZones() throws PrismException {
        info("[Planner] Creating fine-grained zones with task and spatial partitioning...");

        Set<Integer> allStates = new HashSet<>();
        for (int s = 0; s < globalMDP.getNumStates(); s++) {
            allStates.add(s);
        }
        List<Set<Integer>> taskPartitions = partitionByTaskStates(allStates);
        info("[Planner] Initial task partitions: " + taskPartitions.size());

        List<ZoneNode> zones = new ArrayList<>();
        int zoneId = 0;
        for (Set<Integer> taskPartition : taskPartitions) {
            if (taskPartition.isEmpty()) continue;

            int spatialDivisions = chooseSpatialDivisions(taskPartition.size());

            List<Set<Integer>> spatialPartitions;
            try {
                spatialPartitions = partitionSpatially(
                        taskPartition, spatialDivisions, spatialDivisions);
            } catch (PrismException e) {

                spatialPartitions = new ArrayList<>();
                spatialPartitions.add(taskPartition);
            }

            for (Set<Integer> spatialPartition : spatialPartitions) {
                if (!spatialPartition.isEmpty() && spatialPartition.size() > 500) {

                    ZoneNode zone = new ZoneNode(zoneId++, 0, spatialPartition, null);
                    zones.add(zone);
                }
            }
        }

        int targetMinZones = allStates.size() > 1000000 ? 50 : 20;
        int targetMaxZones = allStates.size() > 1000000 ? 100 : 40;

        int subdivisionAttempts = 0;
        while (zones.size() < targetMinZones && zones.size() > 0 && subdivisionAttempts < 10) {
            subdivisionAttempts++;

            ZoneNode largest = zones.stream()
                    .max((z1, z2) -> Integer.compare(getStatesAsArray(z1).length, getStatesAsArray(z2).length))
                    .orElse(null);
            if (largest == null || getStatesAsArray(largest).length < 1000) break;

            zones.remove(largest);
            List<Set<Integer>> subPartitions;
            try {
                int[] largestStatesArr = getStatesAsArray(largest);
                Set<Integer> largestStatesSet = new IntOpenHashSet(largestStatesArr);
                subPartitions = partitionSpatially(
                        largestStatesSet, 2, 2);
            } catch (PrismException e) {

                zones.add(largest);
                break;
            }
            for (Set<Integer> subPartition : subPartitions) {
                if (!subPartition.isEmpty()) {
                    ZoneNode zone = new ZoneNode(zoneId++, 0, subPartition, null);
                    zones.add(zone);
                }
            }
        }

        int mergeAttempts = 0;
        while (zones.size() > targetMaxZones && zones.size() > 1 && mergeAttempts < 50) {
            mergeAttempts++;

            zones.sort((z1, z2) -> Integer.compare(getStatesAsArray(z1).length, getStatesAsArray(z2).length));
            ZoneNode smallest = zones.get(0);
            zones.remove(0);

            if (!zones.isEmpty()) {
                ZoneNode secondSmallest = zones.get(0);

                secondSmallest.getStates().addAll(smallest.getStates());
            }
        }
        info("[Planner] Final zone count: " + zones.size() +
                ", avg states per zone: " + (allStates.size() / Math.max(1, zones.size())));
        return zones;
    }

    private int chooseSpatialDivisions(int partitionSize) {

        if (partitionSize < 100000) return 1;
        if (partitionSize < 400000) return 2;
        if (partitionSize < 800000) return 3;
        return 4;
    }

    private int[] createStateToZoneIdMapping(List<ZoneNode> zones) {
        int[] mapping = new int[globalMDP.getNumStates()];
        Arrays.fill(mapping, -1);
        for (ZoneNode zone : zones) {
            int[] zoneStatesArr = getStatesAsArray(zone);
            for (int state : zoneStatesArr) {
                mapping[state] = zone.getZoneId();
            }
        }

        int unassigned = 0;
        for (int s = 0; s < mapping.length; s++) {
            if (mapping[s] == -1) {
                unassigned++;
            }
        }
        if (unassigned > 0) {
            info("[Planner] Warning: " + unassigned + " states not assigned to any zone!");

            int initialState = findInitialState();
            if (initialState >= 0 && mapping[initialState] == -1) {
                info("[Planner] Critical: initial state " + initialState + " is not in any zone.");
            }
        }
        return mapping;
    }

    private void initializeGlobalValues(double[] currentValues, double[] nextValues) {
        if (mdpRewards != null) {

            info("[Planner] Initializing values...");

            double initialValue = 1000;
            Arrays.fill(currentValues, initialValue);
            Arrays.fill(nextValues, initialValue);

            for (int s = 0; s < globalMDP.getNumStates(); s++) {
                if (globalGoalStates.get(s)) {
                    currentValues[s] = 0.0;
                    nextValues[s] = 0.0;
                }
            }
        } else {

            Arrays.fill(currentValues, 0.0);
            Arrays.fill(nextValues, 0.0);
            for (int s = 0; s < globalMDP.getNumStates(); s++) {
                if (globalGoalStates.get(s)) {
                    currentValues[s] = 1.0;
                    nextValues[s] = 1.0;
                }
            }
        }
    }

    }
