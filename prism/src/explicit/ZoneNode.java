package explicit;

import java.util.*;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2DoubleMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/**
 * @author Alexandros Evangelidis
 */
public class ZoneNode {

    private final int zoneId;
    private final int depth;
    private Set<Integer> states;
    private final ZoneNode parent;
    private final List<ZoneNode> children;

    private Int2DoubleOpenHashMap localValues;
    private Int2IntOpenHashMap localPolicy;
    private boolean refined;

    private MDP<Double> cachedSubMDP;
    private Int2DoubleOpenHashMap previousBoundaryValues;

    private boolean needsResolving;
    private boolean everSolved;
    private Set<Integer> cachedBoundaryStates = null;
    private boolean boundaryStatesCacheValid = false;

    private double maxBellmanResidual = Double.POSITIVE_INFINITY;
    private Set<Integer> predecessorZones = new HashSet<>();
    private Set<Integer> successorZones = new HashSet<>();

    private int[] stateArray = null;

    private boolean usedQLearning = false;
    private double qLearningConfidence = 0.0;

    public ZoneNode(int zoneId, int depth, Set<Integer> states, ZoneNode parent) {
        this.zoneId = zoneId;
        this.depth = depth;
        this.states = states;
        this.parent = parent;
        this.children = new ArrayList<>();
        this.refined = false;
        this.cachedSubMDP = null;
        this.previousBoundaryValues = new Int2DoubleOpenHashMap();
        this.needsResolving = true;
        this.everSolved = false;
        this.localValues = new Int2DoubleOpenHashMap(states.size());
        this.localPolicy = new Int2IntOpenHashMap(states.size());
    }

    public int getZoneId() {
        return zoneId;
    }

    public int getDepth() {
        return depth;
    }

    public Set<Integer> getStates() {
        if (states == null) {
            throw new IllegalStateException("Zone " + zoneId + " is sealed - use getStateArray() instead");
        }
        return states;
    }

    public ZoneNode getParent() {
        return parent;
    }

    public boolean isLeaf() {
        return children.isEmpty();
    }

    public List<ZoneNode> getChildren() {
        return children;
    }

    public void addChild(ZoneNode child) {
        children.add(child);
    }

    public boolean isRefined() {
        return refined;
    }

    public void setRefined(boolean r) {
        refined = r;
    }

    public Int2DoubleOpenHashMap getLocalValues() {
        return localValues;
    }

    public void setLocalValues(Int2DoubleOpenHashMap vals) {
        this.localValues = vals;
    }

    public int[] getLocalPolicy() {
        if (localPolicy == null) return null;
        int maxState = 0;
        for (int state : localPolicy.keySet()) {
            maxState = Math.max(maxState, state);
        }
        int[] densePolicy = new int[maxState + 1];
        Arrays.fill(densePolicy, -1);
        for (var entry : localPolicy.int2IntEntrySet()) {
            densePolicy[entry.getIntKey()] = entry.getIntValue();
        }
        return densePolicy;
    }

    public Int2IntOpenHashMap getLocalPolicyMap() {
        return localPolicy;
    }

    public void setLocalPolicy(Int2IntOpenHashMap pol) {
        this.localPolicy = pol;
    }

    public MDP<Double> getCachedSubMDP() {
        return cachedSubMDP;
    }

    public void setCachedSubMDP(MDP<Double> subMDP) {
        this.cachedSubMDP = subMDP;
    }

    public Int2DoubleOpenHashMap getPreviousBoundaryValues() {
        return previousBoundaryValues;
    }

    public void setPreviousBoundaryValues(Int2DoubleOpenHashMap boundaryValues) {
        this.previousBoundaryValues.clear();
        this.previousBoundaryValues.putAll(boundaryValues);
    }

    public boolean needsResolving() {
        return needsResolving;
    }

    public void setNeedsResolving(boolean needsResolving) {
        this.needsResolving = needsResolving;
    }

    public boolean wasEverSolved() {
        return everSolved;
    }

    public void setEverSolved(boolean solved) {
        this.everSolved = solved;
    }

    public double getMaxBellmanResidual() {
        return maxBellmanResidual;
    }

    public void setMaxBellmanResidual(double residual) {
        this.maxBellmanResidual = residual;
    }

    public Set<Integer> getPredecessorZones() {
        return predecessorZones;
    }

    public void addPredecessorZone(int zoneId) {
        predecessorZones.add(zoneId);
    }

    public Set<Integer> getSuccessorZones() {
        return successorZones;
    }

    public void addSuccessorZone(int zoneId) {
        successorZones.add(zoneId);
    }

    public void clearPredecessorZones() {
        predecessorZones.clear();
    }

    public void clearSuccessorZones() {
        successorZones.clear();
    }

    public int[] getStateArray() {
        return stateArray;
    }

    public void setStateArray(int[] stateArray) {
        this.stateArray = stateArray;
    }
}
