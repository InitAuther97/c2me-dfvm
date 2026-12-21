package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.graph.value.GraphUtil;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;

import java.util.Arrays;
import java.util.BitSet;
import java.util.function.IntUnaryOperator;

/// HIR variance in each kernel's own formal slots. Column zero represents
/// slot 1, since the packed volume at slot 0 is always uniform. A descriptor's
/// row is its builtin variance, ready for substitution at any invocation.
/// Tracked HIR edits update this object in place. Query masks are copies.
public final class UniformityAnalysis implements Analysis<UniformityAnalysis> {
    public static final int AXIS_X = 1;
    public static final int AXIS_Y = 2;
    public static final int AXIS_Z = 4;
    public static final int ALL_AXES = AXIS_X | AXIS_Y | AXIS_Z;

    private BitSet[] varying = new BitSet[0];

    private UniformityAnalysis(IrGraph graph) {
        rebuild(graph);
    }

    public static UniformityAnalysis build(IrGraph graph) {
        return new UniformityAnalysis(graph);
    }

    static UniformityAnalysis build(GraphContext context) {
        return build(context.getIrGraph());
    }

    private void rebuild(IrGraph graph) {
        if (graph.countPrograms() != 0) throw new IllegalArgumentException("Variance analysis requires HIR");
        int columns = 0;
        for (var node : graph.nodes()) {
            if (node instanceof KernelNode kernel) columns = Math.max(columns, kernel.parameterTypes().size() - 1);
        }
        if (varying.length != columns) varying = Arrays.copyOf(varying, columns);
        for (int i = 0; i < columns; i++) {
            if (varying[i] == null) varying[i] = new BitSet();
            else varying[i].clear();
        }
        if (!GraphUtil.visitHirInOrder(graph, id -> recompute(graph, id))) {
            throw new IllegalArgumentException("Cyclic HIR variance dependencies");
        }
    }

    private boolean recompute(IrGraph graph, int id) {
        final var node = graph.getNode(id);
        boolean changed = false;
        for (int i = 0; i < varying.length; i++) {
            final boolean next = node != null && node.computeVariance(graph, id, i + 1, this);
            if (varying[i].get(id) != next) {
                varying[i].set(id, next);
                changed = true;
            }
        }
        return changed;
    }

    /// Query a formal slot using its signature index, including the volume.
    public boolean variesWith(int id, int slot) {
        return slot > 0 && slot <= varying.length && varying[slot - 1].get(id);
    }

    /// Caller-owned mask. Bits 0, 1, 2 denote X, Y, Z and subsequent bits
    /// distinguish captures even when they project onto the same axes.
    public BitSet variance(int id) {
        final BitSet mask = new BitSet();
        for (int i = 0; i < varying.length; i++) {
            if (varying[i].get(id)) mask.set(i);
        }
        return mask;
    }

    public boolean isUniform(int id) {
        for (BitSet column : varying) {
            if (column.get(id)) return false;
        }
        return true;
    }

    private static int defaultAxes(int slot) {
        return slot <= 3 ? 1 << (slot - 1) : ALL_AXES;
    }

    public int varyingAxes(int id) {
        return varyingAxes(id, UniformityAnalysis::defaultAxes);
    }

    /// Project the stored dependencies into the caller's axes without
    /// walking the expression or reanalyzing any callee.
    public int varyingAxes(int id, IntUnaryOperator argumentAxes) {
        int mask = 0;
        for (int i = 0; i < varying.length; i++) {
            if (varying[i].get(id)) mask |= argumentAxes.applyAsInt(i + 1);
        }
        if ((mask & ~ALL_AXES) != 0) throw new IllegalArgumentException("Invalid axis mask " + mask);
        return mask;
    }

    /// A caller-owned set of graph IDs varying on this axis under the
    /// default projection. Each varying capture contributes to every axis.
    public BitSet varyingNodes(int axis) {
        if (axis != AXIS_X && axis != AXIS_Y && axis != AXIS_Z) {
            throw new IllegalArgumentException("Expected one coordinate axis");
        }
        final BitSet result = new BitSet();
        for (int i = 0; i < varying.length; i++) {
            if ((defaultAxes(i + 1) & axis) != 0) result.or(varying[i]);
        }
        return result;
    }

    @Override
    public void remap(NodeIdMapping mapping) {
        if (!mapping.markRemapped(this)) return;
        for (BitSet column : varying) mapping.remapInPlace(column);
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.controlFlowChanged();
    }

    @Override
    public UniformityAnalysis update(GraphContext context, AnalysisChanges changes) {
        final IrGraph graph = context.getIrGraph();
        if (changes.kernelLayoutChanged()) {
            // Changing the uniform prefix can affect otherwise untouched formals.
            rebuild(graph);
            return this;
        }
        final BitSet pending = changes.copyDirtyNodes();
        while (!pending.isEmpty()) {
            for (int id = pending.nextSetBit(0); id >= 0; id = pending.nextSetBit(id + 1)) {
                pending.clear(id);
                if (!recompute(graph, id) || graph.getNode(id) == null) continue;
                for (int usage : graph.getValue().getUsages(id)) pending.set(usage);
                for (int usage : graph.getAssociation().getUsages(id)) {
                    if (AssociationKind.propagatesSummary(graph, id, usage)) pending.set(usage);
                }
            }
        }
        return this;
    }
}
