
package explicit;

import parser.State;
import java.util.*;

/**
 * @author Alexandros Evangelidis
 *
 * MDPSimple subclass that maintains a state list and provides
 * mapping between local and global state indices, AND
 * mapping between local action indices and original global choice indices.
 */
public class MDPSimpleWithStatesList<Value> extends MDPSimple<Value> implements MDPWithMappings<Value> {
    private List<State> myStatesList = null;

    private Map<Integer, Integer> localToGlobalMap;
    private Map<Integer, Integer> globalToLocalMap;
    private Map<Integer, int[]> localActionToGlobalChoiceMap;

    /**
     * Default constructor
     */
    public MDPSimpleWithStatesList() {
        super();
        localToGlobalMap = new HashMap<>();
        globalToLocalMap = new HashMap<>();
        localActionToGlobalChoiceMap = new HashMap<>();
    }

    /**
     * Constructor with initial state count
     */
    public MDPSimpleWithStatesList(int numStates) {
        super(numStates);
        localToGlobalMap = new HashMap<>();
        globalToLocalMap = new HashMap<>();
        localActionToGlobalChoiceMap = new HashMap<>();
    }

    /**
     * Get the first initial state (defaults to 0)
     */
    @Override
    public int getFirstInitialState() {
        Iterable<Integer> initialsIterable = this.getInitialStates();

        if (initialsIterable != null) {
            Iterator<Integer> iterator = initialsIterable.iterator();
            if (iterator.hasNext()) {
                return iterator.next();
            }
        }

        System.err.println("MDPSimpleWithStatesList Warning: No initial state found in subMDP, returning -1.");
        return -1;
    }

    /**
     * Get the list of states
     */
    @Override
    public List<State> getStatesList() {
        return myStatesList;
    }

    /**
     * Set the list of states
     */
    public void setStatesList(List<State> states) {
        this.myStatesList = states;
    }

    /**
     * Build bidirectional mappings between local and global state indices.
     *
     * @param localStates List of global indices for local states (states *within* the zone being modeled)
     * @param boundaryStates List of global indices for boundary states
     */
    public void buildGlobalIndexMap(List<Integer> localStates, List<Integer> boundaryStates) {
        localToGlobalMap.clear();
        globalToLocalMap.clear();

        for (int i = 0; i < localStates.size(); i++) {
            int globalIndex = localStates.get(i);
            localToGlobalMap.put(i, globalIndex);
            globalToLocalMap.put(globalIndex, i);
        }

        for (int i = 0; i < boundaryStates.size(); i++) {
            int localIndex = localStates.size() + i;
            int globalIndex = boundaryStates.get(i);
            localToGlobalMap.put(localIndex, globalIndex);
            globalToLocalMap.put(globalIndex, localIndex);
        }
    }

    /**
     * Get the global state index corresponding to a local state index.
     *
     * @param localIndex The local index in this subMDP
     * @return The corresponding global index, or -1 if not found
     */
    @Override
    public int getGlobalStateIndex(int localIndex) {
        return localToGlobalMap.getOrDefault(localIndex, -1);
    }

    /**
     * Get the local state index corresponding to a global state index.
     *
     * @param globalIndex The global index in the original MDP
     * @return The corresponding local index in this subMDP, or -1 if not found
     */
    public int localIndexOf(int globalIndex) {
        return globalToLocalMap.getOrDefault(globalIndex, -1);
    }

    /**
     * Get the global index corresponding to a local index.
     *
     * @param localIndex The local index in this subMDP
     * @return The corresponding global index, or -1 if not found
     */
    public int globalIndexOf(int localIndex) {
        return localToGlobalMap.getOrDefault(localIndex, -1);
    }

    /**
     * Stores the mapping from local action indices to original global choice indices
     * for a specific local state. Should be called *after* all choices for the
     * state have been added via addChoice().
     *
     * @param localState The local state index.
     * @param globalChoiceIndices An array where the index corresponds to the local
     * action index (0, 1, ...) and the value is the
     * original global choice index for that action.
     * The size must match getNumChoices(localState).
     */
    public void storeActionChoiceMapForState(int localState, int[] globalChoiceIndices) {
        if (globalChoiceIndices == null || globalChoiceIndices.length != getNumChoices(localState)) {
            System.err.println("Warning: Mismatch between provided globalChoiceIndices length ("
                    + (globalChoiceIndices == null ? "null" : globalChoiceIndices.length)
                    + ") and actual number of choices (" + getNumChoices(localState)
                    + ") for local state " + localState);
            return;
        }
        localActionToGlobalChoiceMap.put(localState, globalChoiceIndices);
    }

    /**
     * Retrieves the original global choice index corresponding to a local action
     * in a local state.
     *
     * @param localState       The local state index.
     * @param localActionIndex The local action index (0 to getNumChoices(localState)-1).
     * @return The original global choice index, or -1 if the mapping is not found or invalid.
     */
    @Override
    public int getGlobalChoiceIndex(int localState, int localActionIndex) {
        int[] mapForState = localActionToGlobalChoiceMap.get(localState);
        if (mapForState != null && localActionIndex >= 0 && localActionIndex < mapForState.length) {
            return mapForState[localActionIndex];
        }
        return -1;
    }

}


/**
 * Interface for MDPs that support state and choice mappings.
 */
interface MDPWithMappings<V> extends MDP<V> {
    int getGlobalStateIndex(int localIndex);
    int getGlobalChoiceIndex(int localState, int localActionIndex);

}
