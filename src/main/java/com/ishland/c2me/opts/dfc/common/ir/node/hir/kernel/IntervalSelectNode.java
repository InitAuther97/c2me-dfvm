package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import it.unimi.dsi.fastutil.floats.FloatImmutableList;
import it.unimi.dsi.fastutil.floats.FloatList;

/// Selects a branch kernel for the current work item. Value operand 0 is the
/// f32 selector. Value operand 1 is the packed volume, followed by the
/// remaining branch arguments. For n thresholds, association operands 0
/// through n are the ordered branch kernels. Select the first threshold
/// strictly greater than the selector, falling back to branch n.
public record IntervalSelectNode(FloatList thresholds) implements KernelCallNode {

    public IntervalSelectNode {
        thresholds = new FloatImmutableList(thresholds);
        float previous = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < thresholds.size(); i++) {
            final float threshold = thresholds.getFloat(i);
            if (Float.isNaN(threshold) || Float.compare(previous, threshold) > 0) {
                throw new IllegalArgumentException("Interval select thresholds must be ordered and non-NaN");
            }
            previous = threshold;
        }
    }

    @Override
    public int parameterSlot(int operand) {
        return operand - 1; // The selector belongs to the caller.
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
        // TODO: dispatch work items to the branch kernels and collect their results.
    }

    @Override
    public IrType initialType() {
        return FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        IrType result = FloatType.TOP;
        final int count = graph.getAssociation().getOperands(id).size();
        for (int slot = 0; slot < count; slot++) {
            final IrType branchType = types.callResult(graph, id, slot);
            if (!branchType.isDetermined()) return FloatType.TOP;
            result = result.meet(branchType);
        }
        return result;
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
    }

    @Override
    public boolean isEqual(IrNode that) {
        return equals(that);
    }

    @Override
    public int hash() {
        return hashCode();
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 1;
    }
}
