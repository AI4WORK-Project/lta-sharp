package computation;
import java.util.*;




public class ExpectedStepsCalculator {

    // Class to represent a component in the action
    static class Component {
        String name;
        double successProb; // Probability of success
        double failureProb; // Probability of failure (1 - successProb)
        int maxRetries;     // Maximum number of retries allowed
        int totalAttempts;  // Total number of attempts (maxRetries + 1)

        public Component(String name, double successProb, int maxRetries) {
            this.name = name;
            this.successProb = successProb;
            this.failureProb = 1.0 - successProb;
            this.maxRetries = maxRetries;
            this.totalAttempts = maxRetries + 1;
        }
    }

    // Class to represent the state during computation
    static class State {
        Map<String, Integer> componentStatus;   // 0: not yet succeeded, 1: succeeded
        Map<String, Integer> componentAttempts; // Number of attempts made for each component
        double cumulativeProbability;
        double cumulativeSteps;

        public State(Map<String, Integer> componentStatus, Map<String, Integer> componentAttempts,
                     double cumulativeProbability, double cumulativeSteps) {
            this.componentStatus = componentStatus;
            this.componentAttempts = componentAttempts;
            this.cumulativeProbability = cumulativeProbability;
            this.cumulativeSteps = cumulativeSteps;
        }
    }

    public static double computeExpectedTotalSteps(List<Component> components) {
        double expectedTotalSteps = 0.0;

        // Initialize the initial state
        Map<String, Integer> initialStatus = new HashMap<>();
        Map<String, Integer> initialAttempts = new HashMap<>();
        for (Component c : components) {
            initialStatus.put(c.name, 0);   // 0 indicates not yet succeeded
            initialAttempts.put(c.name, 0); // No attempts made yet
        }

        Queue<State> queue = new LinkedList<>();
        queue.add(new State(initialStatus, initialAttempts, 1.0, 0.0));

        while (!queue.isEmpty()) {
            State currentState = queue.poll();

            // Check if all components have succeeded or retries exhausted
            boolean allSucceededOrExhausted = true;
            List<String> componentsToAttempt = new ArrayList<>();

            for (Component c : components) {
                int status = currentState.componentStatus.get(c.name);
                int attempts = currentState.componentAttempts.get(c.name);

                if (status == 0 && attempts < c.totalAttempts) {
                    allSucceededOrExhausted = false;
                    componentsToAttempt.add(c.name);
                }
            }

            if (allSucceededOrExhausted) {
                // Add the expected steps contribution of this state
                expectedTotalSteps += currentState.cumulativeProbability * currentState.cumulativeSteps;
                continue;
            }

            // Generate possible outcomes based on components to attempt
            List<Outcome> outcomes = generateOutcomes(componentsToAttempt, components);

            // For each possible outcome, compute new states
            for (Outcome outcome : outcomes) {
                double probability = currentState.cumulativeProbability * outcome.probability;
                double steps = currentState.cumulativeSteps + outcome.stepsIncrement;

                Map<String, Integer> newStatus = new HashMap<>(currentState.componentStatus);
                Map<String, Integer> newAttempts = new HashMap<>(currentState.componentAttempts);

                boolean validState = true;

                for (String componentName : componentsToAttempt) {
                    Component c = getComponentByName(components, componentName);
                    int attempts = newAttempts.get(c.name) + 1;

                    if (attempts > c.totalAttempts) {
                        validState = false;
                        break; // Exceeded max retries for this component
                    }
                    newAttempts.put(c.name, attempts);

                    if (outcome.componentOutcomes.get(c.name).equals("Success")) {
                        newStatus.put(c.name, 1);
                    }
                }

                if (validState && probability > 0) {
                    queue.add(new State(newStatus, newAttempts, probability, steps));
                }
            }
        }

        return expectedTotalSteps;
    }

    // Class to represent an outcome
    static class Outcome {
        Map<String, String> componentOutcomes; // "Success" or "Failure" per component
        double probability; // Probability of this outcome
        double stepsIncrement; // Steps increment for this outcome

        public Outcome(Map<String, String> componentOutcomes, double probability, double stepsIncrement) {
            this.componentOutcomes = componentOutcomes;
            this.probability = probability;
            this.stepsIncrement = stepsIncrement;
        }
    }

    // Generate possible outcomes based on components to attempt
    private static List<Outcome> generateOutcomes(List<String> componentsToAttempt, List<Component> components) {
        List<Outcome> outcomes = new ArrayList<>();
        generateOutcomesHelper(componentsToAttempt, 0, new HashMap<>(), 1.0, components, outcomes);
        return outcomes;
    }

    // Helper method to generate outcomes recursively
    private static void generateOutcomesHelper(List<String> components, int index, Map<String, String> currentOutcome,
                                               double currentProbability, List<Component> componentList,
                                               List<Outcome> outcomes) {
        if (index == components.size()) {
            double stepsIncrement = calculateStepsIncrement(currentOutcome);
            outcomes.add(new Outcome(new HashMap<>(currentOutcome), currentProbability, stepsIncrement));
            return;
        }

        String componentName = components.get(index);
        Component c = getComponentByName(componentList, componentName);

        // Success outcome
        currentOutcome.put(componentName, "Success");
        generateOutcomesHelper(components, index + 1, currentOutcome,
                currentProbability * c.successProb, componentList, outcomes);

        // Failure outcome
        currentOutcome.put(componentName, "Failure");
        generateOutcomesHelper(components, index + 1, currentOutcome,
                currentProbability * c.failureProb, componentList, outcomes);

        // Clean up for backtracking
        currentOutcome.remove(componentName);
    }

    // Calculate steps increment based on the outcome
    private static double calculateStepsIncrement(Map<String, String> outcome) {
        int numSuccesses = 0;

        for (String result : outcome.values()) {
            if (result.equals("Success")) {
                numSuccesses++;
            }
        }

        if (numSuccesses == outcome.size()) {
            // All attempting components succeed
            return 6;
        } else if (numSuccesses > 0) {
            // Some components succeed, some fail
            return 5;
        } else {
            // All attempting components fail
            return 4;
        }
    }
    // Helper method to get a component by name
    private static Component getComponentByName(List<Component> components, String name) {
        for (Component c : components) {
            if (c.name.equals(name)) {
                return c;
            }
        }
        return null; // Should not happen if names are consistent
    }

    public static void main(String[] args) {
        // Components for action [c_k]
        Component r1 = new Component("r1", 0.7, 2); // maxRetries = 2
        Component r2 = new Component("r2", 0.8, 2); // maxRetries = 2

        List<Component> components = Arrays.asList(r1, r2);

        double expectedSteps = computeExpectedTotalSteps(components);

        System.out.printf("Expected Total Steps for [c_k]: %.3f\n", expectedSteps);
    }
}
