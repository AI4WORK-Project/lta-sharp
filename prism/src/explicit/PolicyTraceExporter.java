package explicit;

import parser.State;
import prism.PrismLog;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * @author Alexandros Evangelidis
 */
final class PolicyTraceExporter {
    private static final long TRACE_RANDOM_SEED = 0L;

    private PolicyTraceExporter() {}

    static void writePolicy(
            String filename,
            MDP<Double> globalMDP,
            int[] policy,
            int numStateVariables,
            Map<String, Integer> taskStatusIndices,
            Map<String, Integer> agentXIndices,
            Map<String, Integer> agentYIndices,
            PrismLog log
    ) {
        info(log, "Writing optimal policy to file: " + filename);
        if (policy == null) {
            warn(log, "Cannot write policy: provided policy is null.");
            return;
        }
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            warn(log, "Cannot write policy details: Global MDP does not provide a StatesList.");
            return;
        }
        MDPSimpleWithStatesList<Double> mdp = (MDPSimpleWithStatesList<Double>) globalMDP;
        List<State> statesList = mdp.getStatesList();
        if (statesList == null) {
            warn(log, "Cannot write policy details: StatesList is null.");
            return;
        }
        if (!ensureParentDirectory(filename, log)) {
            return;
        }
        try (FileWriter fw = new FileWriter(filename);
             BufferedWriter bw = new BufferedWriter(fw);
             PrintWriter out = new PrintWriter(bw))
        {
            List<String> sortedTaskIds = sortedKeys(taskStatusIndices);
            List<String> sortedAgentIds = sortedKeys(agentXIndices);
            out.println(policyHeader(sortedTaskIds, sortedAgentIds));
            for (int stateIndex = 0; stateIndex < mdp.getNumStates(); stateIndex++) {
                int actionIndex = policy[stateIndex];
                if (actionIndex < 0) continue;
                String stateVarsString = stateVarsAsCsv(
                        stateIndex,
                        statesList,
                        numStateVariables,
                        taskStatusIndices,
                        agentXIndices,
                        agentYIndices,
                        log
                );
                String actionLabel = "N/A";
                try {
                    Object labelObj = mdp.getAction(stateIndex, actionIndex);
                    actionLabel = (labelObj != null) ? labelObj.toString() : "[No Label]";
                } catch (Exception e) {
                    warn(log, "Error getting action label for state " + stateIndex + ", action " + actionIndex + ": " + e.getMessage());
                    actionLabel = "Error";
                }
                out.printf("%d,%s,%d,%s%n", stateIndex, stateVarsString, actionIndex, actionLabel);
            }
            info(log, "Finished writing policy to " + filename);
        } catch (IOException e) {
            error(log, "Failed to write policy file '" + filename + "': " + e.getMessage());
        } catch (Exception e) {
            error(log, "Unexpected error writing policy file: " + e.getMessage());
        }
    }

    static void writeSimulatedTrace(
            String filename,
            MDP<Double> globalMDP,
            int[] policy,
            int initialState,
            BitSet globalGoalStates,
            Map<String, Integer> taskStatusIndices,
            Map<String, Integer> agentXIndices,
            Map<String, Integer> agentYIndices,
            PrismLog log,
            int maxSteps
    ) {
        if (policy == null) {
            warn(log, "Cannot write simulated path: policy is null");
            return;
        }
        if (!(globalMDP instanceof MDPSimpleWithStatesList)) {
            warn(log, "Cannot write simulated path: MDP does not provide state details.");
            return;
        }
        MDPSimpleWithStatesList<Double> mdp = (MDPSimpleWithStatesList<Double>) globalMDP;
        List<State> statesList = mdp.getStatesList();
        if (statesList == null) {
            warn(log, "Cannot write simulated path: statesList is null");
            return;
        }
        if (initialState == -1) {
            warn(log, "Cannot write simulated path: initial state not found");
            return;
        }
        if (!ensureParentDirectory(filename, log)) {
            return;
        }
        try (FileWriter fw = new FileWriter(filename);
             BufferedWriter bw = new BufferedWriter(fw);
             PrintWriter out = new PrintWriter(bw)) {

            List<String> sortedTaskIds = sortedKeys(taskStatusIndices);
            List<String> sortedAgentIds = sortedKeys(agentXIndices);

            StringBuilder header = new StringBuilder("Step,StateID");
            for (String taskId : sortedTaskIds) header.append(",").append(taskId);
            for (String agentId : sortedAgentIds) header.append(",").append(agentId).append("_x,").append(agentId).append("_y");
            header.append(",ActionLabel");
            out.println(header.toString());

            Random random = new Random(TRACE_RANDOM_SEED);
            int currentStateIndex = initialState;
            for (int step = 0; step < maxSteps; step++) {
                StringBuilder row = new StringBuilder();
                row.append(step).append(",").append(currentStateIndex);
                State s = (currentStateIndex >= 0 && currentStateIndex < statesList.size()) ? statesList.get(currentStateIndex) : null;

                for (String taskId : sortedTaskIds) {
                    Integer idx = taskStatusIndices.get(taskId);
                    if (s != null && s.varValues != null && idx != null && idx < s.varValues.length) {
                        row.append(",").append(((Number) s.varValues[idx]).intValue());
                    } else {
                        row.append(",");
                    }
                }

                for (String agentId : sortedAgentIds) {
                    Integer xi = agentXIndices.get(agentId);
                    Integer yi = agentYIndices.get(agentId);
                    if (s != null && s.varValues != null && xi != null && yi != null && xi < s.varValues.length && yi < s.varValues.length) {
                        row.append(",").append(((Number) s.varValues[xi]).intValue());
                        row.append(",").append(((Number) s.varValues[yi]).intValue());
                    } else {
                        row.append(",,");
                    }
                }

                int actionIndex = (currentStateIndex >= 0 && currentStateIndex < policy.length) ? policy[currentStateIndex] : -1;
                String actionLabel = "";
                if (actionIndex >= 0) {
                    Object labelObj = mdp.getAction(currentStateIndex, actionIndex);
                    actionLabel = (labelObj != null) ? labelObj.toString() : "";
                }
                row.append(",").append(actionLabel);
                out.println(row.toString());

                if (actionIndex < 0 || (globalGoalStates != null && globalGoalStates.get(currentStateIndex))) {
                    break;
                }

                Distribution<Double> dist = mdp.getChoice(currentStateIndex, actionIndex);
                if (dist == null || dist.isEmpty()) {
                    break;
                }
                double r = random.nextDouble();
                double acc = 0.0;
                int next = currentStateIndex;
                for (Map.Entry<Integer, Double> e : dist) {
                    acc += e.getValue();
                    if (r <= acc) { next = e.getKey(); break; }
                }
                currentStateIndex = next;
            }
            info(log, "Wrote simulated trace to " + filename);
        } catch (Exception e) {
            error(log, "Failed to write simulated trace '" + filename + "': " + e.getMessage());
        }
    }

    private static String stateVarsAsCsv(
            int stateIndex,
            List<State> statesList,
            int numStateVariables,
            Map<String, Integer> taskStatusIndices,
            Map<String, Integer> agentXIndices,
            Map<String, Integer> agentYIndices,
            PrismLog log
    ) {
        if (stateIndex >= statesList.size()) {
            warn(log, "State index " + stateIndex + " out of bounds for statesList size " + statesList.size());
            return "N/A";
        }
        State currentState = statesList.get(stateIndex);
        if (currentState == null || currentState.varValues == null || currentState.varValues.length < numStateVariables) {
            warn(log, "State object or varValues invalid for state " + stateIndex);
            return "N/A";
        }
        try {
            StringBuilder sb = new StringBuilder();
            for (String taskId : sortedKeys(taskStatusIndices)) {
                Integer statusIndex = taskStatusIndices.get(taskId);
                if (statusIndex != null && statusIndex < currentState.varValues.length) {
                    sb.append(currentState.varValues[statusIndex]).append(",");
                } else {
                    sb.append("?").append(",");
                }
            }
            for (String agentId : sortedKeys(agentXIndices)) {
                Integer xIndex = agentXIndices.get(agentId);
                Integer yIndex = agentYIndices.get(agentId);
                if (xIndex != null && yIndex != null &&
                        xIndex < currentState.varValues.length && yIndex < currentState.varValues.length) {
                    sb.append(currentState.varValues[xIndex]).append(",");
                    sb.append(currentState.varValues[yIndex]).append(",");
                } else {
                    sb.append("?,?,");
                }
            }
            if (sb.length() > 0) {
                return sb.substring(0, sb.length() - 1);
            }
            return "Empty";
        } catch (Exception e) {
            warn(log, "Error extracting state variables for state " + stateIndex + ": " + e.getMessage());
            return "Error";
        }
    }

    private static boolean ensureParentDirectory(String filename, PrismLog log) {
        File file = new File(filename);
        File parentDir = file.getParentFile();
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            error(log, "Failed to create directory: " + parentDir.getAbsolutePath());
            return false;
        }
        return true;
    }

    private static String policyHeader(List<String> sortedTaskIds, List<String> sortedAgentIds) {
        StringBuilder header = new StringBuilder("StateID");
        for (String taskId : sortedTaskIds) {
            header.append(",").append(taskId);
        }
        for (String agentId : sortedAgentIds) {
            header.append(",").append(agentId).append("_x,").append(agentId).append("_y");
        }
        header.append(",OptimalActionIndex,OptimalActionLabel");
        return header.toString();
    }

    private static List<String> sortedKeys(Map<String, Integer> values) {
        List<String> keys = new java.util.ArrayList<>(values.keySet());
        Collections.sort(keys);
        return keys;
    }

    private static void info(PrismLog log, String msg) {
        if (log != null) log.println(msg);
    }

    private static void warn(PrismLog log, String msg) {
        if (log != null) log.printWarning(msg);
    }

    private static void error(PrismLog log, String msg) {
        if (log != null) log.printWarning("[ERROR] " + msg);
    }
}
