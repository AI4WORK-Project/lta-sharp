package computation;

import java.util.ArrayList;
import java.util.List;

public class RetryStepCalculator {
    static class State {
        int numComponents;
        boolean[] succeeded;  // true = already succeeded
        double probability;

        public State(int n, double prob) {
            numComponents = n;
            succeeded = new boolean[n];
            probability = prob;
        }

        public State(boolean[] succ, double prob) {
            numComponents = succ.length;
            succeeded = succ.clone();
            probability = prob;
        }

        public State clone() {
            return new State(succeeded, probability);
        }
    }

    private static double calculateExpectedSteps(int maxRetries, double[] probs) {
        List<State> states = new ArrayList<>();
        states.add(new State(probs.length, 1.0));
        double totalSteps = 0.0;

        // Process each attempt (0 to maxRetries)
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            List<State> nextStates = new ArrayList<>();

            // For each current state
            for (State state : states) {
                // Skip if all components succeeded
                if (allSucceeded(state.succeeded)) continue;

                // Generate all possible outcomes for components still trying
                List<State> outcomes = generateOutcomes(state, probs, attempt == 0);

                // Add steps for each outcome
                for (State outcome : outcomes) {
                    if (attempt == 0) {
                        // First attempt: steps based on total successes
                        int successes = countSuccesses(outcome.succeeded);
                        totalSteps += outcome.probability * getInitialSteps(successes);
                    } else {
                        // Retries: steps only for components that tried
                        int numTrying = countStillTrying(state.succeeded);
                        int newSuccesses = countNewSuccesses(state.succeeded, outcome.succeeded);
                        totalSteps += outcome.probability *
                                (newSuccesses * 3 + (numTrying - newSuccesses) * 2);
                    }
                    nextStates.add(outcome);
                }
            }
            states = nextStates;
        }
        return totalSteps;
    }

    private static List<State> generateOutcomes(State current, double[] probs, boolean isFirst) {
        List<State> outcomes = new ArrayList<>();
        generateOutcomesRecursive(current.clone(), probs, 0, outcomes, isFirst);
        return outcomes;
    }

    private static void generateOutcomesRecursive(State state, double[] probs,
                                                  int index, List<State> outcomes, boolean isFirst) {
        if (index >= state.numComponents) {
            outcomes.add(state);
            return;
        }

        // Skip if component already succeeded
        if (state.succeeded[index] && !isFirst) {
            generateOutcomesRecursive(state, probs, index + 1, outcomes, isFirst);
            return;
        }

        // Success path
        State successState = state.clone();
        successState.succeeded[index] = true;
        successState.probability *= probs[index];
        generateOutcomesRecursive(successState, probs, index + 1, outcomes, isFirst);

        // Failure path
        State failureState = state.clone();
        failureState.succeeded[index] = false;
        failureState.probability *= (1 - probs[index]);
        generateOutcomesRecursive(failureState, probs, index + 1, outcomes, isFirst);
    }

    private static boolean allSucceeded(boolean[] state) {
        for (boolean s : state) if (!s) return false;
        return true;
    }

    private static int countSuccesses(boolean[] state) {
        int count = 0;
        for (boolean s : state) if (s) count++;
        return count;
    }

    private static int countStillTrying(boolean[] state) {
        int count = 0;
        for (boolean s : state) if (!s) count++;
        return count;
    }

    private static int countNewSuccesses(boolean[] oldState, boolean[] newState) {
        int count = 0;
        for (int i = 0; i < oldState.length; i++) {
            if (!oldState[i] && newState[i]) count++;
        }
        return count;
    }

    private static double getInitialSteps(int successes) {
        return 4.0 + successes;  // 4,5,6 based on number of successes
    }

    public static void main(String[] args) {
        double[] probs = {0.7, 0.8};  // Success probabilities
        double expectedSteps = calculateExpectedSteps(2, probs);
        System.out.printf("Expected number of steps: %.3f%n", expectedSteps);


    }
}